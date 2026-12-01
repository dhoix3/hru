package com.shutka.hryu

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.KeyguardManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.util.Log
import kotlin.random.Random

/**
 * Фоновый пульт: слушает сообщения в сообществе VK и выполняет команды.
 *
 * Работает как foreground-сервис: его видно в шторке, он выключается кнопкой
 * «Выключить» и не делает ничего, кроме пранка.
 */
class PultService : Service() {

    companion object {
        const val ACTION_STOP = "com.shutka.hryu.pult.STOP"

        const val PREFS = "hryu_pult"
        const val KEY_RUNNING = "running"
        const val KEY_OWNER = "owner"
        const val KEY_TOKEN = "token"
        const val KEY_GROUP = "group"

        private const val TAG = "HryuPult"
        private const val CH_MAIN = "hryu_pult"
        private const val CH_ALERT = "hryu_alert"
        private const val NOTIF_MAIN = 41
        private const val NOTIF_ALERT = 42

        const val HELP = """🐷 Хрю-пульт на связи.

/oink — хрюкнуть один раз (проверка звука)
/prank — запустить полный пранк на телефоне
/prank тихо — то же самое, но без звука
/loud — громкость на максимум
/quiet — вернуть прежнюю громкость
/status — что сейчас с телефоном
/stop — выключить пульт

Первое сообщение в сообщество становится хозяином пульта: команды от
остальных игнорируются."""

        /** Ключ сообщества: из настроек, иначе зашитый в сборку. */
        fun resolveToken(context: Context): String {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val stored = prefs.getString(KEY_TOKEN, "").orEmpty()
            if (stored.isNotBlank()) return stored
            val baked = BuildConfig.VK_TOKEN
            if (baked.isNotBlank()) prefs.edit().putString(KEY_TOKEN, baked).apply()
            return baked
        }

        /** id сообщества: из настроек, иначе зашитый в сборку. */
        fun resolveGroup(context: Context): Long {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val stored = prefs.getString(KEY_GROUP, "").orEmpty()
            if (stored.isNotBlank()) return stored.toLongOrNull() ?: 0L
            val baked = BuildConfig.VK_GROUP_ID
            if (baked > 0L) prefs.edit().putString(KEY_GROUP, baked.toString()).apply()
            return baked
        }

        fun isEnabled(context: Context): Boolean =
            resolveToken(context).isNotBlank() && resolveGroup(context) > 0L
    }

    @Volatile
    private var running = false

    private var worker: Thread? = null

    private var client: VkClient? = null

    private var player: OinkPlayer? = null

    private val prefs by lazy {
        getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    private val notifications by lazy {
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        // Сервис запускается через startForegroundService, а он требует, чтобы
        // startForeground() был вызван в любом случае: иначе Android убивает
        // приложение через пять секунд.
        val shown = try {
            startForeground(NOTIF_MAIN, buildMain("Подключаюсь к сообществу…"))
            true
        } catch (t: Throwable) {
            Log.w(TAG, "startForeground: " + t.message)
            false
        }

        val token = resolveToken(this)
        val group = resolveGroup(this)
        if (!shown || token.isBlank() || group <= 0L) {
            prefs.edit().putBoolean(KEY_RUNNING, false).apply()
            stopSelf()
            return START_NOT_STICKY
        }

        prefs.edit().putBoolean(KEY_RUNNING, true).apply()

        if (worker == null) {
            val vk = VkClient(token, group)
            client = vk
            running = true
            worker = Thread({ loop() }, "hryu-vk").apply {
                isDaemon = true
                start()
            }

            // Если прошлый запуск упал — сообщаем об этом хозяину пульта.
            Thread { runCatching { reportCrash(vk) } }.apply {
                isDaemon = true
                start()
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        prefs.edit().putBoolean(KEY_RUNNING, false).apply()
        running = false
        worker?.interrupt()
        worker = null
        player?.release()
        player = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------- связь

    private fun loop() {
        val vk = client ?: return
        var longPoll = vk.longPollServer()
        var announced = false

        while (running) {
            if (longPoll == null) {
                updateMain("Нет связи с api.vk.com — проверь интернет")
                sleep(5000L)
                longPoll = vk.longPollServer()
                continue
            }

            val result = vk.poll(longPoll.server, longPoll.key, longPoll.ts, 25)
            if (result == null) {
                // Ключ протух или сеть упала — берём новый сервер.
                sleep(1500L)
                longPoll = vk.longPollServer()
                continue
            }

            if (!announced) {
                announced = true
                Log.i(TAG, "VK long poll подключён")
                updateMain("Пульт на связи, жду команды")
            }

            val (ts, updates) = result
            longPoll = VkClient.LongPoll(longPoll.server, longPoll.key, ts)

            for (update in updates) {
                // Команды из программы-пульта VK присылает как message_reply,
                // а обычные сообщения — как message_new. Нужны оба вида.
                val message = when (update.optString("type")) {
                    "message_new" -> update.optJSONObject("object")?.optJSONObject("message")
                    "message_reply" -> update.optJSONObject("object")
                    else -> null
                } ?: continue
                handleMessage(vk, message)
            }
        }
    }

    private fun handleMessage(vk: VkClient, message: org.json.JSONObject) {
        val text = message.optString("text").trim()
        if (text.isBlank()) return

        val outgoing = message.optInt("out", 0) == 1
        val fromId = message.optLong("from_id")
        val peerId = message.optLong("peer_id")
        val owner = prefs.getLong(KEY_OWNER, 0L)

        // Входящее от пользователя: первый, кто прислал команду, становится хозяином.
        if (!outgoing) {
            if (owner == 0L) {
                if (!text.startsWith("/")) return
                prefs.edit().putLong(KEY_OWNER, fromId).apply()
            } else if (fromId != owner) {
                return
            }
        } else {
            // Исходящее — команда от программы-пульта. Отсекаем свои же ответы:
            // они никогда не начинаются со слэша.
            if (!text.startsWith("/")) return
        }

        val command = text.removePrefix("/").substringBefore(' ').substringBefore('@').lowercase()
        val arg = text.removePrefix("/").substringAfter(' ', "").trim().lowercase()
        Log.i(TAG, "команда: " + command + (if (arg.isNotBlank()) " " + arg else ""))
        val answer = execute(command, arg)

        // На простые действия из пульта не отвечаем: каждое сообщение тратит
        // лимит VK (около 20 в минуту), иначе срабатывает flood control.
        val quiet = command in setOf(
            "oink", "хрю", "loud", "громче", "quiet", "тише"
        )
        val reply = if (outgoing && quiet) null else answer
        if (reply != null) {
            val target = if (peerId > 0) peerId else fromId
            Thread {
                val sent = vk.send(target, reply)
                if (sent) Log.i(TAG, "ответ в VK отправлен") else Log.w(TAG, "ответ не ушёл")
            }.apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun execute(command: String, arg: String = ""): String = try {
        when (command) {
            "start", "help", "помощь" -> HELP

            "oink", "хрю" -> {
                oink()
                "хрю"
            }

            "prank", "пранк" -> {
                val silent = arg.contains("тих") || arg.contains("silent")
                if (!silent) oink()
                launchPrank(silent)
                if (silent) "пранк запущен без звука" else "пранк запущен"
            }

            "loud", "громче" -> {
                VolumeController.max(this)
                "громкость на максимум"
            }

            "quiet", "тише" -> {
                VolumeController.restore(this)
                "громкость возвращена"
            }

            "status", "статус" -> statusText()

            "stop", "выкл" -> {
                Handler(Looper.getMainLooper()).postDelayed({ stopSelf() }, 600L)
                "пульт выключается. Хрю."
            }

            else -> "Не понял «$command». /start — список команд."
        }
    } catch (t: Throwable) {
        Log.w(TAG, "command " + command + ": " + t.message)
        "Не получилось: " + (t.message ?: "ошибка")
    }

    private fun statusText(): String {
        val audio = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val battery = runCatching {
            (getSystemService(Context.BATTERY_SERVICE) as? BatteryManager)
                ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        }.getOrNull() ?: -1

        val volume = runCatching {
            audio?.getStreamVolume(AudioManager.STREAM_MUSIC)
        }.getOrNull() ?: -1

        return buildString {
            appendLine("Телефон: " + (Build.MANUFACTURER + " " + Build.MODEL).trim())
            appendLine("Заряд: " + if (battery >= 0) "$battery%" else "неизвестно")
            appendLine("Громкость: $volume")
            val crash = CrashLog.read(this@PultService)
            if (crash != null) {
                val line = crash.lineSequence().firstOrNull {
                    it.contains("Exception") || it.contains("Error")
                }
                appendLine("Последний сбой: " + (line ?: "был, подробности ниже"))
            }
            append("Пульт: слушаю сообщество")
        }
    }

    /** Пересылает хозяину причину прошлого падения приложения. */
    private fun reportCrash(vk: VkClient) {
        val owner = prefs.getLong(KEY_OWNER, 0L)
        if (owner <= 0L) return
        val text = CrashLog.read(this) ?: return
        if (vk.send(owner, "💥 Прошлый запуск упал:\n" + text.take(900))) {
            CrashLog.clear(this)
        }
    }

    private fun oink() {
        if (player == null) player = OinkPlayer(applicationContext, Random.Default)
        player?.play()
        vibrate(150)
    }

    private fun launchPrank(silent: Boolean = false) {
        val intent = Intent(this, PrankActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK
                    or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    or Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            putExtra(PrankActivity.EXTRA_REMOTE, true)
            if (silent) putExtra(PrankActivity.EXTRA_SILENT, true)
        }

        val power = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val screenOn = power?.isInteractive ?: true
        val locked = (getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)
            ?.isKeyguardLocked == true
        val overlay = Settings.canDrawOverlays(this)

        // «Поверх других приложений» — единственное, что разрешает Android 10+
        // открыть экран из фона без участия человека.
        if (overlay) {
            runCatching { startActivity(intent) }.onFailure {
                Log.w(TAG, "startActivity: " + it.message)
            }
        }

        // На заблокированном или выключенном экране дополнительно показываем
        // полноэкранный вызов: он будит телефон и открывает пранк поверх замка.
        if (!overlay || locked || !screenOn) showPrankAlert(silent)

        vibrate(250)
    }

    private fun vibrate(millis: Long) {
        val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(
                    VibrationEffect.createOneShot(millis, VibrationEffect.DEFAULT_AMPLITUDE)
                )
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(millis)
            }
        }
    }

    // ----------------------------------------------------------- уведомления

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

        val main = NotificationChannel(CH_MAIN, "Хрю-пульт", NotificationManager.IMPORTANCE_LOW)
        main.description = "Уведомление о том, что телефон ждёт команды из VK"
        main.setShowBadge(false)

        val alert = NotificationChannel(CH_ALERT, "Хрю-тревога", NotificationManager.IMPORTANCE_HIGH)
        alert.description = "Запуск пранка, когда экран выключен"

        notifications.createNotificationChannel(main)
        notifications.createNotificationChannel(alert)
    }

    private fun builder(channel: String): Notification.Builder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channel)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

    /** Обновляет текст уже висящего уведомления пульта. */
    private fun updateMain(text: String) {
        runCatching {
            notifications.notify(NOTIF_MAIN, buildMain(text))
        }
    }

    private fun buildMain(text: String): Notification {
        val stop = PendingIntent.getService(
            this,
            2,
            Intent(this, PultService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return builder(CH_MAIN)
            .setSmallIcon(R.drawable.ic_stat_pig)
            .setContentTitle("Хрю-пульт включён")
            .setContentText(text)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stat_pig),
                    "Выключить",
                    stop
                ).build()
            )
            .setOngoing(true)
            .setShowWhen(false)
            .build()
    }

    private fun showPrankAlert(silent: Boolean = false) {
        val open = PendingIntent.getActivity(
            this,
            3,
            Intent(this, PrankActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(PrankActivity.EXTRA_REMOTE, true)
                .apply { if (silent) putExtra(PrankActivity.EXTRA_SILENT, true) },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = builder(CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat_pig)
            .setContentTitle("Хрю-вирус detected")
            .setContentText("Нажми, чтобы открыть пранк")
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setPriority(Notification.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()

        runCatching { notifications.notify(NOTIF_ALERT, notification) }
    }

    private fun sleep(millis: Long) {
        try {
            Thread.sleep(millis)
        } catch (t: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }
}
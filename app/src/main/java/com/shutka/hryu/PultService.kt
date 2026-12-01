package com.shutka.hryu

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import org.json.JSONObject
import kotlin.random.Random

/**
 * Фоновый «пульт»: слушает Telegram-бота через long polling и по команде
 * запускает пранк, хрюкает или выкручивает громкость.
 *
 * Работает как foreground-сервис, поэтому его видно в шторке и его можно
 * выключить одной кнопкой. Никакого скрытого поведения.
 */
class PultService : Service() {

    companion object {
        const val ACTION_STOP = "com.shutka.hryu.pult.STOP"

        const val PREFS = "hryu_pult"
        const val KEY_TOKEN = "token"
        const val KEY_BOT = "bot"
        const val KEY_OWNER = "owner"
        const val KEY_OFFSET = "offset"
        const val KEY_RUNNING = "running"

        @Suppress("unused")
        private const val TAG = "HryuPult"
        private const val CH_MAIN = "hryu_pult"
        private const val CH_ALERT = "hryu_alert"
        private const val NOTIF_MAIN = 41
        private const val NOTIF_ALERT = 42

        const val HELP = """🐷 Хрю-пульт на связи.

/oink — хрюкнуть один раз (проверка звука)
/prank — запустить полный пранк на телефоне
/loud — громкость на максимум
/quiet — вернуть прежнюю громкость
/status — что сейчас с телефоном
/stop — выключить пульт

Этот чат считается хозяином пульта: команды из других чатов игнорируются."""

        /** Токен из настроек, а если их нет — зашитый в сборку. */
        fun resolveToken(context: Context): String {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val stored = prefs.getString(KEY_TOKEN, "").orEmpty()
            if (stored.isNotBlank()) return stored
            val baked = BuildConfig.TELEGRAM_TOKEN
            if (baked.isNotBlank()) {
                prefs.edit().putString(KEY_TOKEN, baked).apply()
            }
            return baked
        }

        fun isEnabled(context: Context): Boolean = resolveToken(context).isNotBlank()
    }

    @Volatile
    private var running = false

    private var worker: Thread? = null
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

        prefs.edit().putBoolean(KEY_RUNNING, true).apply()
        try {
            startForeground(
                NOTIF_MAIN,
                mainNotification("Слушаю Telegram-бота", "Команды: /prank, /oink, /stop")
            )
        } catch (t: Throwable) {
            Log.w(TAG, "startForeground: " + t.message)
            prefs.edit().putBoolean(KEY_RUNNING, false).apply()
            stopSelf()
            return START_NOT_STICKY
        }

        val token = resolveToken(this)
        if (token.isBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!running) {
            running = true
            worker = Thread { poll(token) }.apply {
                name = "hryu-pult"
                isDaemon = true
                start()
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        prefs.edit().putBoolean(KEY_RUNNING, false).apply()
        TelegramApi.cancel()
        worker?.interrupt()
        worker = null
        player?.release()
        player = null
        super.onDestroy()
    }

    // ------------------------------------------------------------- Telegram

    private fun poll(token: String) {
        var offset = prefs.getLong(KEY_OFFSET, 0L)
        var errors = 0

        while (running) {
            val response = TelegramApi.getUpdates(token, offset)
            if (!running) break

            if (response == null) {
                errors++
                if (errors == 3) {
                    updateMain("Нет связи с api.telegram.org — проверь сеть или включи VPN")
                }
                sleep(minOf(30000L, 1500L * errors))
                continue
            }
            if (errors > 0) {
                errors = 0
                updateMain("Слушаю Telegram-бота: /prank, /oink, /stop")
            }

            if (!response.optBoolean("ok")) {
                val code = response.optInt("error_code", 0)
                updateMain(
                    if (code == 401) "Telegram не принял токен бота"
                    else "Telegram ответил ошибкой $code"
                )
                sleep(15000L)
                continue
            }

            val updates = response.optJSONArray("result") ?: continue
            for (i in 0 until updates.length()) {
                val update = updates.optJSONObject(i) ?: continue
                val id = update.optLong("update_id", -1L)
                if (id >= offset) {
                    offset = id + 1
                    prefs.edit().putLong(KEY_OFFSET, offset).apply()
                }
                runCatching { handle(token, update) }
                    .onFailure { Log.w(TAG, "handle: " + it.message) }
            }
        }
    }

    private fun handle(token: String, update: JSONObject) {
        val message = update.optJSONObject("message") ?: return
        val chat = message.optJSONObject("chat") ?: return
        val chatId = chat.optLong("id", 0L)
        if (chatId == 0L) return

        val text = message.optString("text", "").trim()
        if (text.isEmpty()) return

        // Первый, кто написал боту, становится хозяином пульта.
        val owner = prefs.getLong(KEY_OWNER, 0L)
        if (owner != 0L && chatId != owner) {
            TelegramApi.send(token, chatId, "Этот пульт принадлежит другому чату. Команды не приняты.")
            return
        }
        if (owner == 0L) {
            prefs.edit().putLong(KEY_OWNER, chatId).apply()
        }

        val command = text.substringBefore(' ')
            .lowercase()
            .removePrefix("/")
            .substringBefore('@')

        when (command) {
            "", "start", "help", "помощь", "старт" ->
                TelegramApi.send(token, chatId, HELP)

            "oink", "хрю", "хрюкни" -> {
                oink()
                TelegramApi.send(token, chatId, "Хрю! 🐷")
            }

            "prank", "hru", "пранк", "запусти" -> {
                oink()
                launchPrank()
                TelegramApi.send(token, chatId, "Запускаю пранк на телефоне.")
            }

            "loud", "громче", "volume" -> {
                VolumeController.max(this)
                TelegramApi.send(token, chatId, "Громкость медиа — на максимум.")
            }

            "quiet", "тихо" -> {
                VolumeController.restore(this)
                TelegramApi.send(token, chatId, "Вернул прежнюю громкость.")
            }

            "status", "статус" -> TelegramApi.send(token, chatId, statusText(chatId))

            "stop", "off", "выключись" -> {
                TelegramApi.send(
                    token,
                    chatId,
                    "Выключаю пульт. Включить снова — приложение «Хрю-пульт»."
                )
                stopSelf()
            }

            else -> TelegramApi.send(token, chatId, "Не знаю такую команду.\n\n$HELP")
        }
    }

    // -------------------------------------------------------------- действия

    private fun oink() {
        if (player == null) player = OinkPlayer(applicationContext, Random.Default)
        player?.play()
        vibrate(150)
    }

    private fun launchPrank() {
        val intent = Intent(this, PrankActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK
                    or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    or Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            putExtra(PrankActivity.EXTRA_REMOTE, true)
        }

        val started = runCatching {
            startActivity(intent)
            true
        }.getOrElse {
            Log.w(TAG, "startActivity: " + it.message)
            false
        }

        // Android 10+ запрещает тихо открывать активность из фона. Если экран
        // выключен или запуск не удался — показываем полноэкранное уведомление.
        val power = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val screenOn = power?.isInteractive ?: true
        if (!started || !screenOn) showPrankAlert()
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

    private fun statusText(chatId: Long): String {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val volume = runCatching { am?.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull() ?: -1
        val max = runCatching { am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrNull() ?: -1
        val battery = runCatching {
            (getSystemService(Context.BATTERY_SERVICE) as? BatteryManager)
                ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        }.getOrNull() ?: -1

        return buildString {
            appendLine("Пульт: работает")
            appendLine("Чат: $chatId")
            if (volume >= 0) appendLine("Громкость медиа: $volume из $max")
            if (battery >= 0) appendLine("Батарея: $battery%")
            append("Модель: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
        }
    }

    private fun sleep(millis: Long) {
        try {
            Thread.sleep(millis)
        } catch (t: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    // ----------------------------------------------------------- уведомления

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

        val main = NotificationChannel(CH_MAIN, "Хрю-пульт", NotificationManager.IMPORTANCE_LOW)
        main.description = "Уведомление о том, что пульт слушает Telegram-бота"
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
            notifications.notify(
                NOTIF_MAIN,
                mainNotification("Хрю-пульт включён", text)
            )
        }
    }

    private fun mainNotification(title: String, text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            1,
            Intent(this, PultActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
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
            .setContentIntent(open)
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

    private fun showPrankAlert() {
        val open = PendingIntent.getActivity(
            this,
            3,
            Intent(this, PrankActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(PrankActivity.EXTRA_REMOTE, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = builder(CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat_pig)
            .setContentTitle("Хрю-вирус detected")
            .setContentText("Нажми, чтобы открыть пранк")
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .setCategory(Notification.CATEGORY_ALARM)
            .setAutoCancel(true)
            .build()

        val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            notifications.canUseFullScreenIntent()

        if (!allowed) {
            // Полноэкранные уведомления запрещены — хотя бы обычное покажем.
            notifications.notify(NOTIF_ALERT, notification)
            return
        }
        runCatching { notifications.notify(NOTIF_ALERT, notification) }
    }
}

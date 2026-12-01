package com.shutka.hryu

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.random.Random

/**
 * Экран настройки «пульта» — управление пранком через Telegram-бота.
 * Открывается отдельной иконкой «Хрю-пульт», на сам пранк не влияет.
 */
class PultActivity : Activity() {

    private companion object {
        const val REQ_NOTIFICATIONS = 7
        const val BG = 0xFF101218.toInt()
        const val CARD = 0xFF1B1E26.toInt()
        const val TEXT = 0xFFF2F3F7.toInt()
        const val DIM = 0xFF9AA1AE.toInt()
        const val PINK = 0xFFF0679A.toInt()
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }

    private val prefs by lazy {
        getSharedPreferences(PultService.PREFS, Context.MODE_PRIVATE)
    }

    private lateinit var tokenInput: EditText
    private lateinit var status: TextView
    private var testPlayer: OinkPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = BG
        window.navigationBarColor = BG

        val scroll = ScrollView(this).apply { setBackgroundColor(BG) }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(30), dp(22), dp(40))
        }
        scroll.addView(box, ViewGroup.LayoutParams(MATCH, WRAP))

        box.addView(text("🐷 Хрю-пульт", 26f, TEXT, bold = true))
        box.addView(text("Управление пранком из Telegram", 14f, DIM))

        box.addView(
            text(
                "Пульт включается сам при запуске пранка. Эта страница нужна только " +
                    "чтобы вставить токен бота или выдать разрешения. Открывается долгим " +
                    "нажатием на финальном экране «это шутка».",
                13f, DIM
            ).apply { setPadding(0, dp(16), 0, dp(6)) }
        )

        box.addView(
            text(
                "1. В Telegram открой @BotFather\n" +
                    "2. /newbot → имя → получишь токен вида 123456:AA...\n" +
                    "3. Вставь токен ниже, нажми «Сохранить и включить»\n" +
                    "4. Напиши своему боту /start — этот чат станет хозяином пульта",
                13f, DIM
            ).apply { setPadding(0, dp(10), 0, dp(14)) }
        )

        tokenInput = EditText(this).apply {
            hint = "токен бота"
            setText(PultService.resolveToken(this@PultActivity))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setTextColor(TEXT)
            setHintTextColor(0xFF6E7684.toInt())
            setBackgroundColor(CARD)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        box.addView(tokenInput, LinearLayout.LayoutParams(MATCH, WRAP))

        box.addView(button("Сохранить и включить", primary = true) { saveToken() })
        box.addView(button("Выключить пульт") { stopPult() })

        status = text("", 13f, DIM).apply {
            setPadding(0, dp(18), 0, dp(6))
            setLineSpacing(dp(4).toFloat(), 1f)
        }
        box.addView(status)

        val tools = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        tools.addView(button("Уведомления") { askNotifications() }, weight())
        tools.addView(button("Фон") { askBackground() }, weight())
        box.addView(tools, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            box.addView(button("Разрешить всплывающий экран") { askFullScreen() })
        }

        box.addView(text("— проверка —", 12f, DIM).apply { setPadding(0, dp(26), 0, dp(4)) })
        box.addView(button("Хрюкнуть сейчас") { testOink() })
        box.addView(button("Запустить пранк сейчас") { testPrank() })

        box.addView(
            text(
                "Команды бота:\n" +
                    "/oink — хрюкнуть\n" +
                    "/prank — полный пранк на 30 секунд\n" +
                    "/loud — громкость на максимум\n" +
                    "/quiet — вернуть громкость\n" +
                    "/status — состояние телефона\n" +
                    "/stop — выключить пульт\n\n" +
                    "Пульт работает, пока висит уведомление в шторке. " +
                    "Если экран выключен, пранк может прийти всплывающим уведомлением — " +
                    "это ограничение Android, а не баг.",
                12f, 0xFF7C8494.toInt()
            ).apply { setPadding(0, dp(26), 0, 0); setLineSpacing(dp(4).toFloat(), 1f) }
        )

        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        testPlayer?.release()
        testPlayer = null
        super.onDestroy()
    }

    // ------------------------------------------------------------- действия

    private fun saveToken() {
        val token = tokenInput.text.toString().trim()
        if (token.isBlank()) {
            toast("Вставь токен от @BotFather")
            return
        }
        if (!token.contains(":")) {
            toast("Токен должен выглядеть так: 123456:AA...")
            return
        }

        status.text = "Проверяю токен…"
        Thread {
            val bot = TelegramApi.getMe(token)
            runOnUiThread {
                if (bot == null) {
                    status.text = "Токен не подошёл. Проверь, что скопировал его целиком."
                } else {
                    prefs.edit()
                        .putString(PultService.KEY_TOKEN, token)
                        .putString(PultService.KEY_BOT, bot)
                        .apply()
                    startPult()
                    refresh()
                    toast("Готово. Напиши @$bot команду /start")
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun startPult() {
        val intent = Intent(this, PultService::class.java)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            prefs.edit().putBoolean(PultService.KEY_RUNNING, true).apply()
        }.onFailure {
            toast("Не смог включить пульт: " + it.message)
        }
    }

    private fun stopPult() {
        stopService(Intent(this, PultService::class.java))
        prefs.edit().putBoolean(PultService.KEY_RUNNING, false).apply()
        refresh()
    }

    private fun refresh() {
        val token = PultService.resolveToken(this)
        val bot = prefs.getString(PultService.KEY_BOT, "").orEmpty()
        val running = prefs.getBoolean(PultService.KEY_RUNNING, false)
        val owner = prefs.getLong(PultService.KEY_OWNER, 0L)

        val notificationsOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        val backgroundOk = runCatching {
            (getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.isIgnoringBatteryOptimizations(packageName) ?: false
        }.getOrDefault(false)

        status.text = buildString {
            appendLine("Бот: " + if (bot.isNotEmpty()) "@$bot" else "не подключён")
            appendLine("Токен: " + if (token.isEmpty()) "нет" else "сохранён")
            appendLine("Пульт: " + if (running) "включён" else "выключен")
            appendLine("Хозяин: " + if (owner != 0L) owner.toString() else "напиши боту /start")
            append("Уведомления: " + if (notificationsOk) "разрешены" else "запрещены")
            append("  ·  Фон: " + if (backgroundOk) "разрешён" else "ограничен")
        }
    }

    // ----------------------------------------------------------- разрешения

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            toast("На этой версии Android уведомления разрешены по умолчанию")
            return
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            toast("Уведомления уже разрешены")
            return
        }
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATIONS)
    }

    private fun askBackground() {
        val direct = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName")
        )
        runCatching { startActivity(direct) }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                .onFailure { toast("Не удалось открыть настройки батареи") }
        }
    }

    private fun askFullScreen() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                    Uri.parse("package:$packageName")
                )
            )
        }.onFailure { toast("Открой настройки приложения вручную") }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    // -------------------------------------------------------------- проверка

    private fun testOink() {
        VolumeController.max(this)
        if (testPlayer == null) testPlayer = OinkPlayer(applicationContext, Random.Default)
        testPlayer?.play()
        toast("Если не слышно — проверь «Не беспокоить» и что звук не на наушниках")
    }

    private fun testPrank() {
        runCatching {
            startActivity(Intent(this, PrankActivity::class.java))
        }.onFailure { toast("Не удалось открыть пранк") }
    }

    // ---------------------------------------------------------------- виджеты

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setLineSpacing(dp(3).toFloat(), 1f)
        }

    private fun button(
        label: String,
        primary: Boolean = false,
        onClick: () -> Unit
    ): Button = Button(this).apply {
        text = label
        isAllCaps = false
        gravity = Gravity.CENTER
        setTextColor(if (primary) 0xFF14161C.toInt() else TEXT)
        backgroundTintList = ColorStateList.valueOf(if (primary) PINK else CARD)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) }
    }

    private fun weight(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, WRAP, 1f).apply {
            topMargin = dp(10)
            marginEnd = dp(6)
        }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}

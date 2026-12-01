package com.shutka.hryu

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.random.Random

/**
 * Служебный экран пульта: показывает, на связи ли телефон, и выдаёт разрешения.
 * Открывается долгим нажатием на финальном экране пранка, отдельной иконки нет.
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
        box.addView(text("Управление пранком из сообщества VK", 14f, DIM))

        box.addView(
            text(
                "Пульт включается сам при запуске пранка. Напиши сообществу в VK " +
                    "команду /start — этот диалог станет хозяином пульта. Команды из " +
                    "других диалогов игнорируются.",
                13f, DIM
            ).apply { setPadding(0, dp(16), 0, dp(6)) }
        )

        status = text("", 15f, TEXT).apply {
            setPadding(0, dp(14), 0, dp(6))
            setLineSpacing(dp(5).toFloat(), 1f)
        }
        box.addView(status)

        box.addView(button("Хрюкнуть сейчас", primary = true) { testOink() })
        box.addView(button("Запустить пранк сейчас") { testPrank() })
        box.addView(button("Выключить пульт") { stopPult() })

        val tools = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tools.addView(button("Уведомления") { askNotifications() }, weight())
        tools.addView(button("Фон") { askBackground() }, weight())
        box.addView(tools, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })

        box.addView(
            button("Разрешить поверх экрана") { askOverlay() },
            LinearLayout.LayoutParams(MATCH, WRAP)
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            box.addView(button("Разрешить всплывающий экран") { askFullScreen() })
        }

        box.addView(
            text(
                "Если пранк не приходит, а экран телефона выключен — Android запрещает " +
                    "открывать приложение из фона. Нажми всплывающее уведомление «Хрю-вирус " +
                    "detected».\n\n" +
                    "Эта страница открывается долгим нажатием (1,5 сек) на финальном экране " +
                    "«ХРЮ! ЭТО ШУТКА».",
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

    // ------------------------------------------------------------- состояние

    private fun refresh() {
        val prefs = getSharedPreferences(PultService.PREFS, Context.MODE_PRIVATE)
        val running = prefs.getBoolean(PultService.KEY_RUNNING, false)
        val owner = prefs.getLong(PultService.KEY_OWNER, 0L)
        val group = PultService.resolveGroup(this)

        val notificationsOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        val backgroundOk = runCatching {
            (getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.isIgnoringBatteryOptimizations(packageName) ?: false
        }.getOrDefault(false)

        val overlayOk = Settings.canDrawOverlays(this)
        val fullScreenOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            runCatching {
                (getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager)
                    .canUseFullScreenIntent()
            }.getOrDefault(false)

        status.text = buildString {
            appendLine(
                if (group > 0) "Сообщество: vk.com/club$group" else "Сообщество: не задано"
            )
            appendLine("Пульт: " + if (running) "включён, ждёт команды" else "выключен")
            appendLine(
                "Хозяин: " + if (owner > 0) "id$owner" else "не определён — напиши боту /start"
            )
            appendLine("Уведомления: " + if (notificationsOk) "разрешены" else "запрещены")
            appendLine("Фон: " + if (backgroundOk) "разрешён" else "ограничен")
            appendLine("Поверх экрана: " + if (overlayOk) "разрешено" else "нет")
            append("Всплывающий экран: " + if (fullScreenOk) "разрешён" else "нет")
        }
    }

    private fun stopPult() {
        stopService(Intent(this, PultService::class.java))
        getSharedPreferences(PultService.PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(PultService.KEY_RUNNING, false).apply()
        refresh()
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

    private fun askOverlay() {
        if (Settings.canDrawOverlays(this)) {
            toast("Разрешение «поверх экрана» уже есть")
            return
        }
        val direct = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        runCatching { startActivity(direct) }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
                .onFailure { toast("Открой настройки приложения вручную") }
        }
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
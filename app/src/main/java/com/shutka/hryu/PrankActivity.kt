package com.shutka.hryu

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Полноэкранный пранк. Ставит свинку на обои, хрюкает и «зависает» на 30 секунд.
 * В конце сам возвращает старые обои.
 */
class PrankActivity : Activity() {

    companion object {
        /** Пранк запущен удалённо из пульта — можно показать поверх блокировки. */
        const val EXTRA_REMOTE = "com.shutka.hryu.REMOTE"

        /** Отладочный запуск без звука: экран и обои работают, хрюканья нет. */
        const val EXTRA_SILENT = "com.shutka.hryu.SILENT"

        /** Пульт включаем после первого кадра, чтобы пранк успел появиться. */
        private const val PULT_DELAY_MS = 900L
    }

    private var prankView: PrankView? = null
    private var pig: Bitmap? = null
    private var silent = false

    @Volatile
    private var closed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        silent = intent?.getBooleanExtra(EXTRA_SILENT, false) == true

        // Ни один шаг пранка не должен ронять приложение: если что-то пойдёт
        // не так, покажем причину на экране вместо «приложение остановлено».
        try {
            setUp()
        } catch (t: Throwable) {
            CrashLog.step(this, "onCreate: " + t)
            CrashLog.save(this, Thread.currentThread(), t)
            showFailure(t)
        }
    }

    private fun setUp() {
        CrashLog.step(this, "PrankActivity: старт")

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (intent?.getBooleanExtra(EXTRA_REMOTE, false) == true) {
            showOverLockScreen()
        }

        // Хрюканье должно быть слышно, даже если телефон был почти на нуле.
        if (!silent) VolumeController.max(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val size = realScreenSize()
        val bitmap = PigArt.wallpaper(size[0], size[1])
        pig = bitmap
        CrashLog.step(this, "обои нарисованы " + bitmap.width + "x" + bitmap.height)

        val view = PrankView(this, bitmap, silent)
        view.onStartReveal = {
            restoreWallpaperAsync()
            VolumeController.restore(this)
            // Разрешение на уведомления нужно пульту, и лучше просить его в конце,
            // когда пранк уже показан, а не поверх «зависания».
            askNotificationsOnce()
        }
        view.onReplay = {
            if (!silent) VolumeController.max(this)
            prepareWallpaperAsync()
            view.restart()
        }
        view.onExit = { finish() }
        view.onOpenPult = {
            runCatching { startActivity(Intent(this, PultActivity::class.java)) }
        }
        prankView = view

        setContentView(view)
        prepareWallpaperAsync()
        startPultSoon()
        CrashLog.step(this, "пранк показан")
    }

    /** Пульт включается сам, но чуть позже — чтобы не мешать первому кадру. */
    private fun startPultSoon() {
        runCatching {
            window.decorView.postDelayed({ startPult() }, PULT_DELAY_MS)
        }
    }

    private fun startPult() {
        runCatching {
            CrashLog.step(this, "запускаю пульт")
            val intent = Intent(this, PultService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        }.onFailure { CrashLog.step(this, "пульт не запустился: " + it.message) }
    }

    private fun askNotificationsOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) return

        val prefs = getSharedPreferences(PultService.PREFS, MODE_PRIVATE)
        if (prefs.getBoolean("asked_notifications", false)) return
        prefs.edit().putBoolean("asked_notifications", true).apply()
        runCatching { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 9) }
    }

    @Suppress("DEPRECATION")
    private fun showOverLockScreen() {
        window.addFlags(
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                or WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }

        // Если замок без пароля — убираем и «шторку», чтобы пранк был один.
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (keyguard != null && !keyguard.isDeviceSecure) {
            runCatching { keyguard.requestDismissKeyguard(this, null) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        runCatching {
            if (intent.getBooleanExtra(EXTRA_REMOTE, false)) {
                showOverLockScreen()
            }
            // Повторная команда из пульта перезапускает пранк с начала.
            if (!silent) VolumeController.max(this)
            prepareWallpaperAsync()
            prankView?.restart()
        }
    }

    override fun onResume() {
        super.onResume()
        runCatching { goImmersive() }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) runCatching { goImmersive() }
    }

    @Suppress("DEPRECATION")
    private fun goImmersive() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN
            )
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        // Сначала «не пускаем», но 7 тапов по экрану всегда дают выход.
        prankView?.onBackAttempt()
    }

    @Suppress("DEPRECATION")
    private fun realScreenSize(): IntArray {
        val metrics = DisplayMetrics()
        windowManager.defaultDisplay.getRealMetrics(metrics)
        val w = metrics.widthPixels.coerceIn(720, 1440)
        val h = metrics.heightPixels.coerceIn(1280, 2560)
        return intArrayOf(w, h)
    }

    /**
     * Если прошлый запуск оборвался и обои всё ещё «свинка», сначала возвращаем
     * настоящие — иначе приложение сохранит свинку как оригинал и не вернёт её потом.
     */
    private fun prepareWallpaperAsync() {
        val bitmap = pig ?: return
        val app = applicationContext
        Thread {
            runCatching {
                if (WallpaperController.isPending(app)) {
                    WallpaperController.restore(app)
                }
                WallpaperController.apply(app, bitmap)
                // Если экран закрыли, пока обои ещё ставились, — сразу откатываем.
                if (closed) {
                    WallpaperController.restore(app)
                }
            }.onFailure { CrashLog.step(app, "обои: " + it.message) }
        }.apply { isDaemon = true }.start()
    }

    private fun restoreWallpaperAsync() {
        val app = applicationContext
        Thread {
            val ok = runCatching { WallpaperController.restore(app) }.getOrDefault(false)
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    prankView?.setRestoreResult(ok)
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /** Экран с причиной сбоя — лучше, чем молчаливое закрытие приложения. */
    private fun showFailure(error: Throwable) {
        try {
            val text = buildString {
                appendLine("Пранк не запустился")
                appendLine()
                appendLine(error.javaClass.simpleName + ": " + (error.message ?: ""))
                appendLine()
                appendLine(
                    "Телефон: " + Build.MANUFACTURER + " " + Build.MODEL +
                        " / Android " + Build.VERSION.RELEASE
                )
                appendLine()
                append((CrashLog.read(this@PrankActivity) ?: "").take(2500))
            }

            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(0xFF101218.toInt())
                setPadding(dp(18), dp(28), dp(18), dp(28))
            }

            box.addView(
                TextView(this).apply {
                    this.text = text
                    textSize = 12.5f
                    typeface = Typeface.MONOSPACE
                    setTextColor(0xFFF2F3F7.toInt())
                    setTextIsSelectable(true)
                }
            )

            box.addView(
                Button(this).apply {
                    this.text = "Закрыть"
                    setOnClickListener { finish() }
                }
            )

            val scroll = ScrollView(this).apply { setBackgroundColor(0xFF101218.toInt()) }
            scroll.addView(box)
            setContentView(scroll)
        } catch (t: Throwable) {
            runCatching {
                setContentView(
                    TextView(this).apply {
                        text = "Не запустилось: " + (error.message ?: error.javaClass.simpleName)
                    }
                )
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        closed = true
        runCatching { VolumeController.restore(this) }
        runCatching {
            if (WallpaperController.isPending(this)) {
                val app = applicationContext
                Thread {
                    runCatching { WallpaperController.restore(app) }
                }.apply { isDaemon = true }.start()
            }
        }
        super.onDestroy()
    }
}
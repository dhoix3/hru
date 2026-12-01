package com.shutka.hryu

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.View
import android.view.WindowManager

/**
 * Полноэкранный пранк. Ставит свинку на обои, хрюкает и «зависает» на 30 секунд.
 * В конце сам возвращает старые обои.
 */
class PrankActivity : Activity() {

    companion object {
        /** Пранк запущен удалённо из Telegram — можно показать поверх блокировки. */
        const val EXTRA_REMOTE = "com.shutka.hryu.REMOTE"
    }

    private lateinit var prankView: PrankView
    private var pig: Bitmap? = null

    @Volatile
    private var closed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (intent?.getBooleanExtra(EXTRA_REMOTE, false) == true) {
            showOverLockScreen()
        }

        // Хрюканье должно быть слышно, даже если телефон был почти на нуле.
        VolumeController.max(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val size = realScreenSize()
        val bitmap = PigArt.wallpaper(size[0], size[1])
        pig = bitmap

        val view = PrankView(this, bitmap)
        view.onStartReveal = {
            restoreWallpaperAsync()
            VolumeController.restore(this)
        }
        view.onReplay = {
            VolumeController.max(this)
            prepareWallpaperAsync()
            view.restart()
        }
        view.onExit = { finish() }
        prankView = view

        setContentView(view)
        prepareWallpaperAsync()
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
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_REMOTE, false)) {
            showOverLockScreen()
        }
        // Повторная команда из Telegram перезапускает пранк с начала.
        VolumeController.max(this)
        prepareWallpaperAsync()
        prankView.restart()
    }

    override fun onResume() {
        super.onResume()
        goImmersive()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goImmersive()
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
        prankView.onBackAttempt()
    }

    @Suppress("DEPRECATION")
    private fun realScreenSize(): IntArray {
        val metrics = DisplayMetrics()
        windowManager.defaultDisplay.getRealMetrics(metrics)
        val w = metrics.widthPixels.coerceIn(720, 1600)
        val h = metrics.heightPixels.coerceIn(1280, 3200)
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
            if (WallpaperController.isPending(app)) {
                WallpaperController.restore(app)
            }
            WallpaperController.apply(app, bitmap)
            // Если экран закрыли, пока обои ещё ставились, — сразу откатываем.
            if (closed) {
                WallpaperController.restore(app)
            }
        }.apply { isDaemon = true }.start()
    }

    private fun restoreWallpaperAsync() {
        val app = applicationContext
        Thread {
            val ok = WallpaperController.restore(app)
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    prankView.setRestoreResult(ok)
                }
            }
        }.apply { isDaemon = true }.start()
    }

    override fun onDestroy() {
        closed = true
        VolumeController.restore(this)
        if (WallpaperController.isPending(this)) {
            val app = applicationContext
            Thread {
                WallpaperController.restore(app)
            }.apply { isDaemon = true }.start()
        }
        super.onDestroy()
    }
}

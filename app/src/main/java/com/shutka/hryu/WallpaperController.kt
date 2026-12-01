package com.shutka.hryu

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max

/**
 * Ставит свинку на обои и возвращает старые обратно.
 * Разрешение SET_WALLPAPER — обычное, диалог не показывается.
 */
object WallpaperController {

    private const val PREFS = "hryu_wallpaper"
    private const val KEY_PENDING = "pending"
    private const val KEY_HAS_ORIGINAL = "has_original"
    private const val FILE_NAME = "original_wallpaper.png"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isPending(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PENDING, false)

    fun apply(context: Context, pig: Bitmap): Boolean {
        return try {
            val wm = WallpaperManager.getInstance(context)
            val p = prefs(context)
            if (!p.getBoolean(KEY_PENDING, false)) {
                val saved = saveOriginal(context, wm)
                p.edit().putBoolean(KEY_HAS_ORIGINAL, saved).apply()
            }
            wm.setBitmap(pig, null, true, WallpaperManager.FLAG_SYSTEM)
            p.edit().putBoolean(KEY_PENDING, true).apply()
            true
        } catch (t: Throwable) {
            false
        }
    }

    fun restore(context: Context): Boolean {
        val p = prefs(context)
        var restored = false
        try {
            val wm = WallpaperManager.getInstance(context)
            if (p.getBoolean(KEY_HAS_ORIGINAL, false)) {
                val file = File(context.filesDir, FILE_NAME)
                if (file.exists()) {
                    val bmp = BitmapFactory.decodeFile(file.absolutePath)
                    if (bmp != null) {
                        wm.setBitmap(bmp, null, true, WallpaperManager.FLAG_SYSTEM)
                        restored = true
                    }
                }
            }
            if (!restored) {
                // Оригинал прочитать не удалось (например, живые обои) —
                // возвращаем стандартные, чтобы свинка не осталась навсегда.
                wm.clear(WallpaperManager.FLAG_SYSTEM)
                restored = true
            }
        } catch (t: Throwable) {
            restored = false
        }

        if (restored) {
            p.edit().putBoolean(KEY_PENDING, false).putBoolean(KEY_HAS_ORIGINAL, false).apply()
            runCatching { File(context.filesDir, FILE_NAME).delete() }
        }
        return restored
    }

    private fun saveOriginal(context: Context, wm: WallpaperManager): Boolean {
        return try {
            val drawable = wm.drawable ?: return false
            val bmp = drawableToBitmap(drawable)
            FileOutputStream(File(context.filesDir, FILE_NAME)).use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 92, out)
            }
            true
        } catch (t: Throwable) {
            false
        }
    }

    private fun drawableToBitmap(drawable: Drawable): Bitmap {
        if (drawable is BitmapDrawable) {
            val src = drawable.bitmap
            if (src != null && !src.isRecycled) {
                val side = max(src.width, src.height)
                if (side <= 2400) return src
                val scale = 2400f / side
                return Bitmap.createScaledBitmap(
                    src,
                    (src.width * scale).toInt().coerceAtLeast(1),
                    (src.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            }
        }
        val w = drawable.intrinsicWidth.coerceIn(1, 2400)
        val h = drawable.intrinsicHeight.coerceIn(1, 2400)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, w, h)
        drawable.draw(canvas)
        return bmp
    }
}

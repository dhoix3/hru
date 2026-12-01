package com.shutka.hryu

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.min
import kotlin.random.Random

/**
 * Рисует свинку и обои. Всё векторно/кодом, без картинок в assets.
 */
object PigArt {

    private val HEAD = 0xFFF7A8C4.toInt()
    private val HEAD_DARK = 0xFFE98AAE.toInt()
    private val SNOUT = 0xFFE06E99.toInt()
    private val NOSTRIL = 0xFF8E2E52.toInt()
    private val EYE = 0xFF3A2230.toInt()
    private val BLUSH = 0x66FF5E96

    private fun Paint.tint(color: Int, alpha: Int) {
        this.color = color
        this.alpha = Color.alpha(color) * alpha / 255
    }

    fun drawPig(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        rotation: Float = 0f,
        alpha: Int = 255
    ) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.save()
        canvas.rotate(rotation, cx, cy)

        // Уши — два наклонённых овала за головой.
        p.tint(HEAD_DARK, alpha)
        canvas.save()
        canvas.rotate(-26f, cx - r * 0.60f, cy - r * 0.78f)
        canvas.drawOval(
            RectF(
                cx - r * 0.86f, cy - r * 0.78f - r * 0.36f,
                cx - r * 0.34f, cy - r * 0.78f + r * 0.36f
            ), p
        )
        canvas.restore()
        canvas.save()
        canvas.rotate(26f, cx + r * 0.60f, cy - r * 0.78f)
        canvas.drawOval(
            RectF(
                cx + r * 0.34f, cy - r * 0.78f - r * 0.36f,
                cx + r * 0.86f, cy - r * 0.78f + r * 0.36f
            ), p
        )
        canvas.restore()

        // Голова.
        p.tint(HEAD, alpha)
        canvas.drawCircle(cx, cy, r, p)

        // Румянец.
        p.tint(BLUSH, alpha)
        canvas.drawOval(RectF(cx - r * 0.80f, cy + r * 0.14f, cx - r * 0.46f, cy + r * 0.38f), p)
        canvas.drawOval(RectF(cx + r * 0.46f, cy + r * 0.14f, cx + r * 0.80f, cy + r * 0.38f), p)

        // Пятачок и ноздри.
        p.tint(SNOUT, alpha)
        canvas.drawOval(RectF(cx - r * 0.36f, cy + r * 0.16f, cx + r * 0.36f, cy + r * 0.52f), p)
        p.tint(NOSTRIL, alpha)
        canvas.drawOval(RectF(cx - r * 0.16f, cy + r * 0.26f, cx - r * 0.06f, cy + r * 0.43f), p)
        canvas.drawOval(RectF(cx + r * 0.06f, cy + r * 0.26f, cx + r * 0.16f, cy + r * 0.43f), p)

        // Глаза и блики.
        p.tint(EYE, alpha)
        canvas.drawCircle(cx - r * 0.36f, cy - r * 0.14f, r * 0.10f, p)
        canvas.drawCircle(cx + r * 0.36f, cy - r * 0.14f, r * 0.10f, p)
        p.tint(Color.WHITE, alpha)
        canvas.drawCircle(cx - r * 0.39f, cy - r * 0.18f, r * 0.034f, p)
        canvas.drawCircle(cx + r * 0.33f, cy - r * 0.18f, r * 0.034f, p)

        canvas.restore()
    }

    /**
     * Обои: розовый градиент, россыпь свинок, большая свинья и надпись.
     *
     * Рисование обоев — самая тяжёлая операция при запуске, поэтому здесь три
     * попытки: полный размер, уменьшенный и в крайнем случае однотонный фон.
     * Телефон не должен падать из-за нехватки памяти.
     */
    fun wallpaper(width: Int, height: Int): Bitmap {
        return try {
            render(width, height)
        } catch (t: Throwable) {
            android.util.Log.w("HryuPrank", "обои: " + t.message)
            try {
                render(width / 2, height / 2)
            } catch (t2: Throwable) {
                plain()
            }
        }
    }

    private fun plain(): Bitmap =
        Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply {
            eraseColor(0xFFF7A8C4.toInt())
        }

    private fun render(width: Int, height: Int): Bitmap {
        val w = width.coerceIn(360, 1440)
        val h = height.coerceIn(640, 2560)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)

        val bg = Paint()
        bg.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(0xFFFFE6F0.toInt(), 0xFFFBB6D3.toInt(), 0xFFF08FBB.toInt()),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bg)

        val unit = min(w, h).toFloat()
        val rnd = Random(11)

        // Узор из полупрозрачных свинок.
        val cell = unit / 4f
        var y = cell * 0.25f
        while (y < h + cell) {
            var x = cell * 0.25f
            while (x < w + cell) {
                val jx = x + (rnd.nextFloat() - 0.5f) * cell * 0.25f
                val jy = y + (rnd.nextFloat() - 0.5f) * cell * 0.25f
                drawPig(c, jx, jy, cell * 0.21f, (rnd.nextFloat() - 0.5f) * 26f, 48)
                x += cell
            }
            y += cell
        }

        // Светлая аура под главной свиньёй.
        val cx = w / 2f
        val cy = h * 0.42f
        val bigR = unit * 0.26f
        val halo = Paint(Paint.ANTI_ALIAS_FLAG)
        halo.shader = RadialGradient(
            cx, cy, bigR * 1.8f,
            intArrayOf(0xAAFFFFFF.toInt(), 0x00FFFFFF),
            null, Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, bigR * 1.8f, halo)

        drawPig(c, cx, cy, bigR, -6f)

        val tp = Paint(Paint.ANTI_ALIAS_FLAG)
        tp.textAlign = Paint.Align.CENTER

        tp.typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
        tp.textSize = unit * 0.105f
        tp.color = 0xFF8E2E52.toInt()
        tp.setShadowLayer(unit * 0.012f, 0f, unit * 0.005f, 0x66FFFFFF)
        c.drawText("ХРЮ-ХРЮ", cx, h * 0.76f, tp)

        tp.clearShadowLayer()
        tp.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        tp.textSize = unit * 0.036f
        tp.color = 0xCC8E2E52.toInt()
        c.drawText("это не вирус, это свинка", cx, h * 0.81f, tp)

        return bmp
    }
}

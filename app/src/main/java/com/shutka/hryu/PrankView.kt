package com.shutka.hryu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.random.Random

/**
 * Весь экран пранка рисуется здесь вручную: фейковый рабочий стол,
 * диалог «вируса», глитчи и финальный экран «это шутка».
 */
class PrankView(
    context: Context,
    private val wallpaper: Bitmap,
    /** Тихая проверка: всё рисуется как обычно, но хрюканье не включается. */
    private val silent: Boolean = false
) : View(context) {

    var onStartReveal: (() -> Unit)? = null
    var onExit: (() -> Unit)? = null
    var onReplay: (() -> Unit)? = null
    var onOpenPult: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private fun px(v: Float): Float = v * density

    private val rnd = Random(System.nanoTime())
    private val handler = Handler(Looper.getMainLooper())

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val dialogPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val revealPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)

    private val sans = Typeface.create("sans-serif", Typeface.NORMAL)
    private val sansBold = Typeface.create("sans-serif", Typeface.BOLD)
    private val sansMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val sansBlack = Typeface.create("sans-serif-black", Typeface.NORMAL)
    private val mono = Typeface.create("monospace", Typeface.NORMAL)

    private val DARK = 0xFF0E0F13.toInt()
    private val CARD = 0xFF1B1D24.toInt()
    private val WHITE = 0xFFF4F5F8.toInt()
    private val DIM = 0xFF9EA3AF.toInt()
    private val PINK = 0xFFF0679A.toInt()
    private val PINK_SOFT = 0xFFFFC2D8.toInt()
    private val GREEN = 0xFF6BE675.toInt()
    private val RED = 0xFFE5484D.toInt()

    private val btnA = RectF()
    private val btnB = RectF()
    private val dst = RectF()
    private val cardRect = RectF()

    private val vibrator: Vibrator? = getVibrator(context)
    private var player: OinkPlayer? = null

    private var accumulated = 0L
    private var segmentStart = 0L
    private var running = false

    private var revealAt = REVEAL_SECONDS
    private var revealTriggered = false
    private var restoreResult: Boolean? = null

    private var taps = 0
    private var downAt = 0L
    private var joke = ""
    private var jokeUntil = 0f

    private var glitchUntil = 0f
    private var nextGlitch = 3.0f
    private var glitchX = 0f
    private var glitchY = 0f

    private var dialogKey = -1
    private var dialogCache: StaticLayout? = null
    private var revealKey = -1
    private var revealCache: StaticLayout? = null

    init {
        isClickable = true
        isFocusable = true
    }

    // ---------------------------------------------------------------- время

    private fun elapsed(): Float {
        val millis = if (running) {
            accumulated + (SystemClock.uptimeMillis() - segmentStart)
        } else {
            accumulated
        }
        return millis / 1000f
    }

    private fun start() {
        if (running) return
        segmentStart = SystemClock.uptimeMillis()
        running = true
        if (!silent && player == null) {
            player = runCatching { OinkPlayer(context.applicationContext, rnd) }.getOrNull()
        }
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        handler.removeCallbacks(oinkTick)
        handler.postDelayed(oinkTick, 700L)
    }

    private fun stop() {
        if (running) {
            accumulated += SystemClock.uptimeMillis() - segmentStart
            running = false
        }
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(oinkTick)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) start() else stop()
    }

    override fun onDetachedFromWindow() {
        stop()
        player?.release()
        player = null
        super.onDetachedFromWindow()
    }

    fun restart() {
        stop()
        accumulated = 0L
        revealAt = REVEAL_SECONDS
        revealTriggered = false
        restoreResult = null
        revealKey = -1
        taps = 0
        joke = ""
        jokeUntil = 0f
        glitchUntil = 0f
        nextGlitch = 3.0f
        start()
        invalidate()
    }

    fun setRestoreResult(ok: Boolean) {
        restoreResult = ok
        revealKey = -1
        invalidate()
    }

    fun onBackAttempt() {
        buzz(25)
        say("Кнопка «назад» теперь тоже хрюкает.")
    }

    // ---------------------------------------------------------------- звук

    private val oinkTick = object : Runnable {
        override fun run() {
            if (!running) return
            if (elapsed() < revealAt) {
                if (!silent) player?.play()
                buzz(18)
                invalidate()
            }
            handler.postDelayed(this, 420L + rnd.nextLong(880L))
        }
    }

    private fun buzz(millis: Long) {
        val v = vibrator ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(millis, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(millis)
            }
        } catch (t: Throwable) {
            // Вибрация — необязательная роскошь.
        }
    }

    private fun say(message: String) {
        joke = message
        jokeUntil = elapsed() + 2.6f
        invalidate()
    }

    // ---------------------------------------------------------------- кадры

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            val t = elapsed()

            if (t >= revealAt && !revealTriggered) {
                revealTriggered = true
                onStartReveal?.invoke()
            }

            if (t > nextGlitch && t < revealAt - 1f) {
                glitchUntil = t + 0.15f
                nextGlitch = t + 2.2f + rnd.nextFloat() * 3.5f
                glitchX = (rnd.nextFloat() - 0.5f) * px(12f)
                glitchY = (rnd.nextFloat() - 0.5f) * px(8f)
            }

            invalidate()
            handler.postDelayed(this, 33L)
        }
    }

    override fun onDraw(canvas: Canvas) {
        try {
            drawFrame(canvas)
        } catch (t: Throwable) {
            // Ошибка рисования не должна закрывать пранк.
            runCatching { canvas.drawColor(DARK) }
        }
    }

    private fun drawFrame(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        val t = elapsed()
        if (t < BOOT_SECONDS) {
            drawBoot(canvas, t)
            return
        }

        val glitching = t < glitchUntil
        if (glitching) {
            canvas.save()
            canvas.translate(glitchX, glitchY)
        }

        drawHome(canvas)
        if (t < revealAt) {
            drawFrozen(canvas, t)
        } else {
            drawReveal(canvas, t)
        }

        if (glitching) {
            canvas.restore()
            drawGlitch(canvas)
        }
    }

    private fun drawBoot(c: Canvas, t: Float) {
        c.drawColor(DARK)
        val lines = listOf(
            "ANDROID SYSTEM 14",
            "",
            "> проверка целостности...",
            "> сканирование /storage/emulated/0",
            "> проверка обоев...",
            "> ОБНАРУЖЕН ХРЮ-ЧЕРВЬ",
            "> запуск протокола ХРЮ..."
        )
        val shown = ((t / BOOT_SECONDS) * lines.size).toInt().coerceIn(1, lines.size)

        textPaint.typeface = mono
        textPaint.textSize = px(12.5f)
        textPaint.color = GREEN
        textPaint.textAlign = Paint.Align.LEFT

        var y = height * 0.30f
        for (i in 0 until shown) {
            val line = if (i == shown - 1) lines[i] + "█" else lines[i]
            c.drawText(line, px(18f), y, textPaint)
            y += px(19f)
        }
    }

    private fun drawHome(c: Canvas) {
        drawWallpaper(c)
        drawStatusBar(c)
        drawDock(c)
        drawNavBar(c)
    }

    private fun drawWallpaper(c: Canvas) {
        val vw = width.toFloat()
        val vh = height.toFloat()
        val bw = wallpaper.width.toFloat()
        val bh = wallpaper.height.toFloat()
        val scale = max(vw / bw, vh / bh)
        val dw = bw * scale
        val dh = bh * scale
        dst.set((vw - dw) / 2f, (vh - dh) / 2f, (vw + dw) / 2f, (vh + dh) / 2f)
        c.drawBitmap(wallpaper, null, dst, null)
    }

    private fun drawStatusBar(c: Canvas) {
        val barH = px(30f)
        val gradient = Paint()
        gradient.shader = LinearGradient(
            0f, 0f, 0f, barH,
            0x99000000.toInt(), 0x00000000,
            Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, width.toFloat(), barH, gradient)

        textPaint.typeface = sansMedium
        textPaint.textSize = px(13f)
        textPaint.color = Color.WHITE
        textPaint.textAlign = Paint.Align.LEFT
        c.drawText("12:47", px(16f), px(20f), textPaint)

        // Батарейка на 1% — на всякий случай.
        val bw = px(20f)
        val bh = px(10f)
        val bx = width - px(18f) - bw
        val by = px(9f)
        stroke.color = Color.WHITE
        stroke.strokeWidth = px(1.3f)
        c.drawRoundRect(RectF(bx, by, bx + bw, by + bh), px(2f), px(2f), stroke)
        fill.color = RED
        c.drawRect(bx + px(2f), by + px(2f), bx + px(4.5f), by + bh - px(2f), fill)
        c.drawRect(bx + bw + px(1f), by + bh * 0.32f, bx + bw + px(3f), by + bh * 0.68f, fill)

        textPaint.textAlign = Paint.Align.RIGHT
        c.drawText("1%", bx - px(7f), px(20f), textPaint)
    }

    private fun drawDock(c: Canvas) {
        val size = px(46f)
        val gap = px(18f)
        val total = size * 4 + gap * 3
        var x = (width - total) / 2f
        val y = height - px(122f)
        for (i in 0 until 4) {
            fill.color = 0x33FFFFFF
            c.drawRoundRect(RectF(x, y, x + size, y + size), px(14f), px(14f), fill)
            fill.color = 0x22FFFFFF
            c.drawCircle(x + size / 2f, y + size / 2f, size * 0.19f, fill)
            x += size + gap
        }
    }

    private fun drawNavBar(c: Canvas) {
        val y = height - px(30f)
        val s = px(8f)
        stroke.color = 0x55FFFFFF
        stroke.strokeWidth = px(1.6f)

        val triangle = Path()
        triangle.moveTo(width * 0.2f - s, y - s * 0.6f)
        triangle.lineTo(width * 0.2f + s, y - s * 0.6f)
        triangle.lineTo(width * 0.2f, y + s * 0.7f)
        triangle.close()
        c.drawPath(triangle, stroke)

        c.drawCircle(width * 0.5f, y, s * 0.8f, stroke)

        c.drawRoundRect(
            RectF(width * 0.8f - s * 0.7f, y - s * 0.7f, width * 0.8f + s * 0.7f, y + s * 0.7f),
            px(2f), px(2f), stroke
        )
    }

    private fun drawFrozen(c: Canvas, t: Float) {
        val fade = ((t - 1.5f) / 0.5f).coerceIn(0f, 1f)
        if (fade <= 0f) return

        fill.color = Color.argb((115 * fade).toInt(), 0, 0, 0)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)

        drawDialog(c, t)

        if (taps in 1 until TAPS_TO_ESCAPE) {
            textPaint.typeface = mono
            textPaint.textSize = px(11f)
            textPaint.color = Color.argb((130 * fade).toInt(), 255, 255, 255)
            textPaint.textAlign = Paint.Align.LEFT
            c.drawText("выход: $taps/$TAPS_TO_ESCAPE", px(14f), height - px(46f), textPaint)
        }
    }

    private fun drawDialog(c: Canvas, t: Float) {
        if (t < 1.9f) return
        val k = ((t - 1.9f) / 0.35f).coerceIn(0f, 1f)
        if (k <= 0f) return

        val w = width.toFloat()
        val h = height.toFloat()
        val cardW = w * 0.90f
        val pad = px(18f)
        val layout = dialogLayout((cardW - pad * 2f).toInt().coerceAtLeast(1))
        val bodyH = layout.height.toFloat()

        val iconBlock = px(56f)
        val cardH = pad * 2f + iconBlock + px(12f) + bodyH + px(12f) + px(34f) + px(18f) + px(42f)
        val cardX = (w - cardW) / 2f
        val cardY = ((h - cardH) / 2f - px(16f)).coerceAtLeast(px(16f))

        val layer = c.saveLayerAlpha(null, (255 * k).toInt())
        c.save()
        val cxr = cardX + cardW / 2f
        val cyr = cardY + cardH / 2f
        val sc = 0.92f + 0.08f * k
        c.scale(sc, sc, cxr, cyr)

        cardRect.set(cardX, cardY, cardX + cardW, cardY + cardH)
        fill.color = CARD
        c.drawRoundRect(cardRect, px(24f), px(24f), fill)

        var y = cardY + pad

        // Иконка: свинка в розовом круге.
        fill.color = 0x33F0679A
        c.drawCircle(cardX + pad + px(22f), y + px(22f), px(22f), fill)
        PigArt.drawPig(c, cardX + pad + px(22f), y + px(22f), px(15f), -8f)

        textPaint.typeface = sansBold
        textPaint.textSize = px(17f)
        textPaint.color = WHITE
        textPaint.textAlign = Paint.Align.LEFT
        c.drawText("Система", cardX + pad + px(56f), y + px(19f), textPaint)

        textPaint.typeface = sansMedium
        textPaint.textSize = px(11.5f)
        textPaint.color = PINK
        c.drawText("ХРЮ-ЧЕРВЬ 2.0", cardX + pad + px(56f), y + px(39f), textPaint)

        y += iconBlock + px(12f)

        c.save()
        c.translate(cardX + pad, y)
        layout.draw(c)
        c.restore()
        y += bodyH + px(12f)

        val percent = 2 + ((t * 1.7f).toInt() % 4)
        if (joke.isNotEmpty() && t < jokeUntil) {
            textPaint.typeface = sansMedium
            textPaint.textSize = px(12f)
            textPaint.color = PINK_SOFT
            c.drawText(joke, cardX + pad, y + px(12f), textPaint)
        } else {
            textPaint.typeface = sans
            textPaint.textSize = px(12f)
            textPaint.color = DIM
            c.drawText("Попытка удаления: $percent%", cardX + pad, y + px(12f), textPaint)
        }

        val trackTop = y + px(20f)
        val trackW = cardW - pad * 2f
        fill.color = 0xFF2E313A.toInt()
        c.drawRoundRect(
            RectF(cardX + pad, trackTop, cardX + pad + trackW, trackTop + px(5f)),
            px(3f), px(3f), fill
        )
        fill.color = RED
        c.drawRoundRect(
            RectF(cardX + pad, trackTop, cardX + pad + trackW * (0.04f + percent * 0.012f), trackTop + px(5f)),
            px(3f), px(3f), fill
        )

        val buttonsTop = y + px(34f) + px(18f)
        val gap = px(10f)
        val btnW = (cardW - pad * 2f - gap) / 2f
        btnA.set(cardX + pad, buttonsTop, cardX + pad + btnW, buttonsTop + px(42f))
        btnB.set(btnA.right + gap, buttonsTop, btnA.right + gap + btnW, buttonsTop + px(42f))

        drawPill(c, btnA, "Удалить", RED, Color.WHITE, true)
        drawPill(c, btnB, "Смириться", 0xFF434754.toInt(), WHITE, false)

        c.restore()
        c.restoreToCount(layer)
    }

    private fun drawGlitch(c: Canvas) {
        repeat(5) {
            fill.color = Color.argb(45, 255, 90, 140)
            val top = rnd.nextFloat() * height
            val hh = px(1f) + rnd.nextFloat() * px(5f)
            c.drawRect(0f, top, width.toFloat(), top + hh, fill)
        }
        textPaint.typeface = mono
        textPaint.textSize = px(22f)
        textPaint.color = Color.argb(55, 255, 120, 170)
        textPaint.textAlign = Paint.Align.LEFT
        c.drawText("ХРЮ", px(10f), rnd.nextFloat() * height, textPaint)
    }

    private fun drawReveal(c: Canvas, t: Float) {
        val k = ((t - revealAt) / 0.5f).coerceIn(0f, 1f)
        fill.color = Color.argb((242 * k).toInt(), 8, 9, 12)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)

        val w = width.toFloat()
        val h = height.toFloat()
        val cardW = w * 0.88f
        val pad = px(20f)
        val layout = revealLayout((cardW - pad * 2f).toInt().coerceAtLeast(1))
        val pigR = px(42f)
        val btnH = px(48f)
        val cardH = pad * 2f + pigR * 2f + px(16f) + px(36f) + px(14f) + layout.height + px(22f) + btnH
        val cardX = (w - cardW) / 2f
        val cardY = ((h - cardH) / 2f).coerceAtLeast(px(20f))

        val layer = c.saveLayerAlpha(null, (255 * k).toInt())
        c.save()
        val cx = w / 2f
        val cy = cardY + cardH / 2f
        val sc = 0.94f + 0.06f * k
        c.scale(sc, sc, cx, cy)

        cardRect.set(cardX, cardY, cardX + cardW, cardY + cardH)
        fill.color = CARD
        c.drawRoundRect(cardRect, px(26f), px(26f), fill)

        var y = cardY + pad
        PigArt.drawPig(c, cx, y + pigR, pigR, -6f, 255)
        y += pigR * 2f + px(16f)

        textPaint.typeface = sansBlack
        textPaint.textSize = px(22f)
        textPaint.color = WHITE
        textPaint.textAlign = Paint.Align.CENTER
        c.drawText("ХРЮ! ЭТО ШУТКА", cx, y + px(24f), textPaint)
        y += px(36f) + px(14f)

        c.save()
        c.translate(cardX + pad, y)
        layout.draw(c)
        c.restore()
        y += layout.height + px(22f)

        val gap = px(10f)
        val btnW = (cardW - pad * 2f - gap) / 2f
        btnA.set(cardX + pad, y, cardX + pad + btnW, y + btnH)
        btnB.set(btnA.right + gap, y, btnA.right + gap + btnW, y + btnH)

        drawPill(c, btnA, "Закрыть", PINK, 0xFF2A0A18.toInt(), true)
        drawPill(c, btnB, "Ещё раз", PINK, PINK, false)

        c.restore()
        c.restoreToCount(layer)
    }

    private fun drawPill(c: Canvas, r: RectF, label: String, accent: Int, content: Int, filled: Boolean) {
        val radius = r.height() / 2f
        if (filled) {
            fill.color = accent
            c.drawRoundRect(r, radius, radius, fill)
        } else {
            stroke.color = accent
            stroke.strokeWidth = px(1.5f)
            c.drawRoundRect(r, radius, radius, stroke)
        }
        textPaint.typeface = sansMedium
        textPaint.textSize = px(15f)
        textPaint.color = content
        textPaint.textAlign = Paint.Align.CENTER
        val baseline = r.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
        c.drawText(label, r.centerX(), baseline, textPaint)
    }

    // -------------------------------------------------------------- раскладка

    private fun dialogLayout(w: Int): StaticLayout {
        val cached = dialogCache
        if (cached != null && dialogKey == w) return cached

        dialogPaint.typeface = sans
        dialogPaint.textSize = px(14f)
        dialogPaint.color = DIM
        val text = "Найдено 1 337 заражённых файлов.\n" +
            "Обои заменены на свинку 🐷\n" +
            "Уровень хрюканья: 100%\n\n" +
            "Лечение недоступно."
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, dialogPaint, w.coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(px(3f), 1f)
            .setIncludePad(false)
            .build()
        dialogKey = w
        dialogCache = layout
        return layout
    }

    private fun revealLayout(w: Int): StaticLayout {
        val key = w * 3 + when (restoreResult) {
            null -> 0
            true -> 1
            false -> 2
        }
        val cached = revealCache
        if (cached != null && revealKey == key) return cached

        revealPaint.typeface = sans
        revealPaint.textSize = px(14.5f)
        revealPaint.color = DIM
        val status = when (restoreResult) {
            null -> "Возвращаю обои..."
            true -> "Старые обои уже на месте."
            false -> "Обои вернуть не вышло — поставь свои в настройках."
        }
        val text = "Телефон не заражён — это был пранк: я хрюкал, поставил свинку " +
            "на обои и «завис» на 30 секунд.\n\n" +
            "Ничего не удалено и никуда не отправлено.\n\n" + status
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, revealPaint, w.coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(px(3f), 1f)
            .setIncludePad(false)
            .build()
        revealKey = key
        revealCache = layout
        return layout
    }

    // ------------------------------------------------------------------ ввод

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            // Долгое нажатие на финальном экране открывает настройки пульта.
            val long = downAt > 0L && SystemClock.uptimeMillis() - downAt >= 1500L
            downAt = 0L
            if (long && elapsed() >= revealAt) {
                onOpenPult?.invoke()
            }
            return true
        }
        if (event.actionMasked != MotionEvent.ACTION_DOWN) return true

        downAt = SystemClock.uptimeMillis()
        val t = elapsed()

        if (t >= revealAt) {
            if (btnA.contains(event.x, event.y)) {
                buzz(30)
                onExit?.invoke()
                return true
            }
            if (btnB.contains(event.x, event.y)) {
                buzz(30)
                onReplay?.invoke()
                return true
            }
            return true
        }

        if (t >= 1.9f) {
            if (btnA.contains(event.x, event.y)) {
                buzz(25)
                say(if (rnd.nextBoolean()) "Нельзя. Он уже в обоях." else "Отказано. Хрю.")
                return true
            }
            if (btnB.contains(event.x, event.y)) {
                buzz(25)
                say("Мудрое решение. Хрю.")
                return true
            }
        }

        taps++
        buzz(14)
        if (taps >= TAPS_TO_ESCAPE && t > 2f) {
            revealAt = t
            say("Ладно-ладно. Хрю.")
        }
        invalidate()
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private companion object {
        const val BOOT_SECONDS = 1.4f
        const val REVEAL_SECONDS = 30.0f
        const val TAPS_TO_ESCAPE = 7

        @Suppress("DEPRECATION")
        fun getVibrator(context: Context): Vibrator? =
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }
}

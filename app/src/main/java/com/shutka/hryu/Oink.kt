package com.shutka.hryu

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * Хрюканье синтезируется прямо в коде: ни одного аудиофайла в проекте.
 * Звук — это 2-4 коротких «хрюка»: пила + резонанс на форманте + немного шума.
 */
object OinkSynth {

    const val SAMPLE_RATE = 22050

    fun oink(rnd: Random): ShortArray {
        val grunts = 2 + rnd.nextInt(3)
        val gap = ShortArray((SAMPLE_RATE * 0.045f).toInt())
        val parts = ArrayList<ShortArray>(grunts * 2)
        val base = 190f + rnd.nextFloat() * 150f

        var total = 0
        for (i in 0 until grunts) {
            val dur = 0.10f + rnd.nextFloat() * 0.11f
            val f0 = base * (0.88f + rnd.nextFloat() * 0.36f)
            val g = grunt(f0, dur, rnd)
            parts.add(g)
            total += g.size
            if (i < grunts - 1) {
                parts.add(gap)
                total += gap.size
            }
        }

        val out = ShortArray(total)
        var offset = 0
        for (part in parts) {
            System.arraycopy(part, 0, out, offset, part.size)
            offset += part.size
        }

        var peak = 0f
        for (s in out) {
            val v = kotlin.math.abs(s.toInt()).toFloat()
            if (v > peak) peak = v
        }
        if (peak > 0f) {
            val k = 0.82f * 32767f / peak
            for (i in out.indices) {
                out[i] = (out[i] * k).toInt().coerceIn(-32768, 32767).toShort()
            }
        }
        return out
    }

    private fun grunt(f0: Float, duration: Float, rnd: Random): ShortArray {
        val n = (SAMPLE_RATE * duration).toInt().coerceAtLeast(64)
        val out = ShortArray(n)

        var phase = 0.0
        var noiseLp = 0.0
        var x1 = 0.0
        var x2 = 0.0
        var y1 = 0.0
        var y2 = 0.0

        // Простой резонансный band-pass: придаёт звуку «гнусавость» пятачка.
        val formant = 700.0 + rnd.nextDouble() * 700.0
        val q = 5.0
        val w0 = 2.0 * PI * formant / SAMPLE_RATE
        val alpha = sin(w0) / (2.0 * q)
        val b0 = alpha
        val b2 = -alpha
        val a0 = 1.0 + alpha
        val a1 = -2.0 * cos(w0)
        val a2 = 1.0 - alpha

        for (i in 0 until n) {
            val t = i.toDouble() / SAMPLE_RATE
            val u = (t / duration).coerceIn(0.0, 1.0)

            // Тон быстро взлетает и потом сползает вниз — как настоящий «хрю».
            val pitch = if (u < 0.18) 0.80 + 0.40 * (u / 0.18) else 1.20 - 0.50 * ((u - 0.18) / 0.82)
            val f = f0 * pitch * (1.0 + 0.05 * sin(2.0 * PI * 24.0 * t))

            phase += 2.0 * PI * f / SAMPLE_RATE
            phase %= 2.0 * PI

            val saw = sin(phase) * 0.65 + sin(2.0 * phase) * 0.28 + sin(3.0 * phase) * 0.12
            val noise = rnd.nextDouble() * 2.0 - 1.0
            noiseLp = noiseLp * 0.72 + noise * 0.28

            val x = saw + noiseLp * 0.70
            val y = (b0 * x + b2 * x2 - a1 * y1 - a2 * y2) / a0
            x2 = x1
            x1 = x
            y2 = y1
            y1 = y

            val attack = 0.012
            val env = if (t < attack) {
                t / attack
            } else {
                (1.0 - (t - attack) / (duration - attack)).coerceIn(0.0, 1.0).pow(1.6)
            }

            val v = (y * 1.10 + saw * 0.35 + noiseLp * 0.50) * env
            out[i] = (v * 12000.0).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }
}

/** Держит несколько готовых «хрюков» и проигрывает их по кругу. */
class OinkPlayer(private val rnd: Random) {

    private class Voice(val track: AudioTrack) {
        var started = false
    }

    private val voices = ArrayList<Voice>()

    init {
        repeat(4) {
            createTrack()?.let { voices.add(Voice(it)) }
        }
    }

    @Suppress("DEPRECATION")
    private fun createTrack(): AudioTrack? {
        return try {
            val pcm = OinkSynth.oink(rnd)
            val track = AudioTrack(
                AudioManager.STREAM_MUSIC,
                OinkSynth.SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                pcm.size * 2,
                AudioTrack.MODE_STATIC
            )
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                runCatching { track.release() }
                return null
            }
            track.write(pcm, 0, pcm.size)
            track.setVolume(1f)
            track
        } catch (t: Throwable) {
            null
        }
    }

    fun play() {
        val voice = if (voices.isEmpty()) null else voices[rnd.nextInt(voices.size)]
        if (voice == null) return
        try {
            if (!voice.started) {
                voice.track.play()
                voice.started = true
            } else {
                // У статического трека перед повтором нужно перезалить данные.
                if (voice.track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    voice.track.stop()
                }
                voice.track.reloadStaticData()
                voice.track.play()
            }
        } catch (t: Throwable) {
            // Тихо игнорируем: устройство могло уйти в звонок или отобрать аудио.
        }
    }

    fun release() {
        for (voice in voices) {
            runCatching {
                voice.track.stop()
                voice.track.release()
            }
        }
        voices.clear()
    }
}

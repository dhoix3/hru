package com.shutka.hryu

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.SoundPool
import android.os.Build
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

private const val TAG = "HryuPrank"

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

/**
 * Играет «хрю». Основной путь — SoundPool (он создан именно для коротких эффектов
 * и не страдает от перезаписи статического буфера), запасной — AudioTrack в
 * потоковом режиме, если SoundPool почему-то не смог загрузить сэмплы.
 */
class OinkPlayer(private val context: Context, private val rnd: Random) {

    private val attrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    private val soundPool: SoundPool? = try {
        SoundPool.Builder().setMaxStreams(3).setAudioAttributes(attrs).build()
    } catch (t: Throwable) {
        Log.w(TAG, "SoundPool: " + t.message)
        null
    }

    private val poolIds = ArrayList<Int>()
    private val pcm = ArrayList<ShortArray>()
    private val audioManager =
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    @Volatile
    private var released = false

    private var focusRequest: AudioFocusRequest? = null

    init {
        soundPool?.setOnLoadCompleteListener { _, sampleId, status ->
            if (status == 0) {
                synchronized(poolIds) { poolIds.add(sampleId) }
            } else {
                Log.w(TAG, "SoundPool: сэмпл $sampleId не загрузился, код $status")
            }
        }

        // Пять разных «хрюков» — чтобы звук не повторялся один в один.
        repeat(5) { index ->
            val data = OinkSynth.oink(rnd)
            pcm.add(data)
            val id = try {
                soundPool?.load(wavFile(index, data), 1) ?: 0
            } catch (t: Throwable) {
                0
            }
            if (id == 0) Log.w(TAG, "SoundPool не принял сэмпл $index")
        }

        requestFocus()
    }

    fun play() {
        if (released) return
        if (playFromPool()) return
        playFromTrack()
    }

    private fun playFromPool(): Boolean {
        val pool = soundPool ?: return false
        val id = synchronized(poolIds) {
            if (poolIds.isEmpty()) 0 else poolIds[rnd.nextInt(poolIds.size)]
        }
        if (id <= 0) return false
        return try {
            pool.play(id, 1f, 1f, 1, 0, 1f) != 0
        } catch (t: Throwable) {
            Log.w(TAG, "SoundPool.play: " + t.message)
            false
        }
    }

    /** Запасной путь: пишем PCM прямо в потоковом режиме на отдельном потоке. */
    private fun playFromTrack() {
        if (pcm.isEmpty()) return
        val data = pcm[rnd.nextInt(pcm.size)]
        try {
            Thread {
                var track: AudioTrack? = null
                try {
                    track = AudioTrack(
                        attrs,
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(OinkSynth.SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                        data.size * 2,
                        AudioTrack.MODE_STREAM,
                        AudioManager.AUDIO_SESSION_ID_GENERATE
                    )
                    if (track.state != AudioTrack.STATE_INITIALIZED) {
                        Log.w(TAG, "AudioTrack не инициализировался")
                        return@Thread
                    }
                    track.play()
                    track.write(data, 0, data.size)
                    Thread.sleep(data.size * 1000L / OinkSynth.SAMPLE_RATE + 120L)
                    runCatching { track.stop() }
                } catch (t: Throwable) {
                    Log.w(TAG, "AudioTrack: " + t.message)
                } finally {
                    runCatching { track?.release() }
                }
            }.apply { isDaemon = true }.start()
        } catch (t: Throwable) {
            Log.w(TAG, "AudioTrack thread: " + t.message)
        }
    }

    /**
     * Просим аудио-фокус на время хрюканья. Если музыка играет — система
     * приглушит её, а не выключит.
     */
    private fun requestFocus() {
        val am = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs)
                    .build()
                focusRequest = request
                am.requestAudioFocus(request)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        } catch (t: Throwable) {
            Log.w(TAG, "audio focus: " + t.message)
        }
    }

    fun release() {
        if (released) return
        released = true
        runCatching { soundPool?.release() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = focusRequest
            if (request != null) {
                runCatching { audioManager?.abandonAudioFocusRequest(request) }
            }
        }
        focusRequest = null
        runCatching {
            File(context.cacheDir, "").listFiles()
                ?.filter { it.name.startsWith(WAV_PREFIX) }
                ?.forEach { it.delete() }
        }
    }

    /** SoundPool умеет играть только из файла, поэтому кладём PCM в WAV в кеш. */
    private fun wavFile(index: Int, data: ShortArray): String {
        val file = File(context.cacheDir, "$WAV_PREFIX$index.wav")
        FileOutputStream(file).use { it.write(wavBytes(data)) }
        return file.absolutePath
    }

    private fun wavBytes(data: ShortArray): ByteArray {
        val out = ByteArray(44 + data.size * 2)

        fun putInt(pos: Int, v: Int) {
            out[pos] = (v and 0xFF).toByte()
            out[pos + 1] = ((v shr 8) and 0xFF).toByte()
            out[pos + 2] = ((v shr 16) and 0xFF).toByte()
            out[pos + 3] = ((v shr 24) and 0xFF).toByte()
        }

        fun putShort(pos: Int, v: Int) {
            out[pos] = (v and 0xFF).toByte()
            out[pos + 1] = ((v shr 8) and 0xFF).toByte()
        }

        "RIFF".forEachIndexed { i, c -> out[i] = c.code.toByte() }
        putInt(4, 36 + data.size * 2)
        "WAVE".forEachIndexed { i, c -> out[8 + i] = c.code.toByte() }
        "fmt ".forEachIndexed { i, c -> out[12 + i] = c.code.toByte() }
        putInt(16, 16)
        putShort(20, 1)
        putShort(22, 1)
        putInt(24, OinkSynth.SAMPLE_RATE)
        putInt(28, OinkSynth.SAMPLE_RATE * 2)
        putShort(32, 2)
        putShort(34, 16)
        "data".forEachIndexed { i, c -> out[36 + i] = c.code.toByte() }
        putInt(40, data.size * 2)

        var pos = 44
        for (sample in data) {
            out[pos] = (sample.toInt() and 0xFF).toByte()
            out[pos + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()
            pos += 2
        }
        return out
    }

    private companion object {
        const val WAV_PREFIX = "hryu_oink_"
    }
}


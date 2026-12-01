package com.shutka.hryu

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager

/**
 * Выкручивает громкость медиа на максимум, чтобы хрюканье было слышно
 * даже если телефон был почти на нуле. После пранка возвращает как было.
 */
object VolumeController {

    private const val PREFS = "hryu_volume"
    private const val KEY_PENDING = "pending"
    private const val KEY_SAVED = "saved_volume"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun audio(context: Context): AudioManager? =
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    fun max(context: Context) {
        val am = audio(context) ?: return
        val p = prefs(context)

        // Если прошлый пранк оборвался — сначала вернём настоящую громкость,
        // иначе «оригиналом» станет уже выкрученный максимум.
        if (p.getBoolean(KEY_PENDING, false)) {
            restoreSaved(context, am)
        }

        val current = runCatching { am.getStreamVolume(AudioManager.STREAM_MUSIC) }
            .getOrDefault(-1)
        if (current >= 0) {
            p.edit()
                .putInt(KEY_SAVED, current)
                .putBoolean(KEY_PENDING, true)
                .apply()
        }

        val maxIndex = runCatching { am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }
            .getOrDefault(-1)
        if (maxIndex > 0) {
            runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, targetVolume(am, maxIndex), 0) }
        }
    }

    /**
     * На динамике — максимум. В наушниках — 60%: пранк не должен оглушить человека.
     */
    private fun targetVolume(am: AudioManager, maxIndex: Int): Int {
        val headphones = runCatching {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { info ->
                when (info.type) {
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    AudioDeviceInfo.TYPE_USB_HEADSET -> true
                    else -> false
                }
            }
        }.getOrDefault(false)

        return if (headphones) {
            (maxIndex * 0.6f).toInt().coerceAtLeast(1)
        } else {
            maxIndex
        }
    }

    fun restore(context: Context): Boolean {
        val am = audio(context) ?: return false
        return restoreSaved(context, am)
    }

    private fun restoreSaved(context: Context, am: AudioManager): Boolean {
        val p = prefs(context)
        if (!p.getBoolean(KEY_PENDING, false)) return false

        val saved = p.getInt(KEY_SAVED, -1)
        val ok = if (saved >= 0) {
            runCatching {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, saved, 0)
                true
            }.getOrDefault(false)
        } else {
            false
        }

        if (ok) {
            p.edit().putBoolean(KEY_PENDING, false).remove(KEY_SAVED).apply()
        }
        return ok
    }

    /** Просто на случай, если нужно узнать, не осталось ли выкрученной громкости. */
    fun isPending(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PENDING, false)
}

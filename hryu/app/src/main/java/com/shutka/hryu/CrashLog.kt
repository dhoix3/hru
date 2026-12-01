package com.shutka.hryu

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Аварийный журнал. Пишет шаги запуска и текст падения в filesDir, чтобы
 * причину можно было увидеть прямо на экране телефона или получить через
 * пульт. Ничего никуда не отправляется само по себе.
 */
object CrashLog {

    const val CRASH_FILE = "last_crash.txt"
    const val STEPS_FILE = "startup.log"

    private const val MAX_STEPS = 32_000

    private fun file(context: Context, name: String) = File(context.filesDir, name)

    private fun stamp(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    /** Отмечает, какой шаг запуска выполнился. */
    fun step(context: Context, text: String) {
        runCatching {
            val f = file(context, STEPS_FILE)
            if (f.length() > MAX_STEPS) f.delete()
            f.appendText(stamp() + "  " + text + "\n")
        }
    }

    fun steps(context: Context): String =
        runCatching { file(context, STEPS_FILE).takeIf { it.exists() }?.readText().orEmpty() }
            .getOrDefault("")

    fun save(context: Context, thread: Thread, error: Throwable) {
        runCatching {
            val trace = StringWriter()
            PrintWriter(trace).use { error.printStackTrace(it) }

            val text = buildString {
                appendLine("Время: " + stamp())
                appendLine("Поток: " + thread.name)
                appendLine(
                    "Телефон: " + Build.MANUFACTURER + " " + Build.MODEL +
                        " / Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"
                )
                appendLine()
                appendLine("Шаги запуска:")
                append(steps(context).takeLast(3000))
                appendLine()
                appendLine("Ошибка:")
                append(trace.toString())
            }
            file(context, CRASH_FILE).writeText(text)
        }
    }

    fun read(context: Context): String? =
        runCatching { file(context, CRASH_FILE).takeIf { it.exists() }?.readText() }
            .getOrNull()

    fun clear(context: Context) {
        runCatching { file(context, CRASH_FILE).delete() }
    }
}
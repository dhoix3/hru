package com.shutka.hryu

import android.app.Application
import android.content.Context
import android.os.Build

/**
 * Ловит падения приложения: сохраняет причину в файл, пытается переслать её
 * хозяину пульта в VK и только потом отдаёт падение системе.
 */
class HryuApp : Application() {

    override fun onCreate() {
        super.onCreate()

        val previous = Thread.getDefaultUncaughtExceptionHandler()

        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { CrashLog.save(this, thread, error) }
            runCatching { reportToPult(this, error) }
            previous?.uncaughtException(thread, error)
        }

        CrashLog.step(this, "приложение запущено")
    }

    /** Отправляет текст падения хозяину пульта, если он уже известен. */
    private fun reportToPult(context: Context, error: Throwable) {
        val prefs = context.getSharedPreferences(PultService.PREFS, MODE_PRIVATE)
        val owner = prefs.getLong(PultService.KEY_OWNER, 0L)
        if (owner <= 0L) return

        val token = PultService.resolveToken(context)
        val group = PultService.resolveGroup(context)
        if (token.isBlank() || group <= 0L) return

        val text = buildString {
            append("💥 Пранк упал на телефоне\n")
            append(Build.MANUFACTURER + " " + Build.MODEL)
            append(" / Android " + Build.VERSION.RELEASE + "\n")
            append(error.javaClass.simpleName + ": " + (error.message ?: ""))
            append("\n\n")
            append((CrashLog.read(context) ?: "").take(700))
        }

        val job = Thread {
            runCatching { VkClient(token, group).send(owner, text) }
        }
        job.isDaemon = true
        job.start()

        // Даём сообщению шанс уйти до того, как система убьёт процесс.
        runCatching { job.join(4000L) }
    }
}
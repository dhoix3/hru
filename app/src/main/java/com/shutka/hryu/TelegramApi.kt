package com.shutka.hryu

import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Минимальный клиент Telegram Bot API. Сторонние библиотеки не нужны:
 * всё общение — обычные POST-запросы к api.telegram.org.
 */
object TelegramApi {

    private const val TAG = "HryuPult"

    @Volatile
    private var active: HttpURLConnection? = null

    /** Обрывает текущий long-poll, чтобы сервис мог быстро остановиться. */
    fun cancel() {
        runCatching { active?.disconnect() }
        active = null
    }

    fun call(
        token: String,
        method: String,
        params: Map<String, String>,
        readTimeoutMs: Int = 15000
    ): JSONObject? {
        var conn: HttpURLConnection? = null
        return try {
            val body = params.entries.joinToString("&") { (key, value) ->
                enc(key) + "=" + enc(value)
            }
            conn = (URL("https://api.telegram.org/bot$token/$method") as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = readTimeoutMs
                doOutput = true
                useCaches = false
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            }
            active = conn
            val bytes = body.toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (text.isBlank()) null else JSONObject(text)
        } catch (t: Throwable) {
            Log.w(TAG, "$method: " + t.message)
            null
        } finally {
            if (active === conn) active = null
            runCatching { conn?.disconnect() }
        }
    }

    /** Возвращает username бота, если токен рабочий. */
    fun getMe(token: String): String? {
        val result = call(token, "getMe", emptyMap()) ?: return null
        if (!result.optBoolean("ok")) return null
        val username = result.optJSONObject("result")?.optString("username") ?: ""
        return username.takeIf { it.isNotEmpty() }
    }

    fun send(token: String, chatId: Long, text: String) {
        call(
            token,
            "sendMessage",
            mapOf(
                "chat_id" to chatId.toString(),
                "text" to text,
                "disable_web_page_preview" to "true"
            ),
            10000
        )
    }

    /**
     * Long polling: сервер держит запрос до 25 секунд и отдаёт новые сообщения
     * сразу, как только они появились. Так не нужен ни сервер, ни webhook.
     */
    fun getUpdates(token: String, offset: Long): JSONObject? = call(
        token,
        "getUpdates",
        mapOf(
            "offset" to offset.toString(),
            "timeout" to "25",
            "limit" to "10",
            "allowed_updates" to "[\"message\"]"
        ),
        40000
    )

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
}

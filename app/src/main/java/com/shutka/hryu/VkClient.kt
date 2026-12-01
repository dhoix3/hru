package com.shutka.hryu

import android.util.Log
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Минимальный клиент VK API для пульта.
 *
 * Используется ключ сообщества (group token): он умеет читать сообщения через
 * Bots LongPoll и отправлять ответы от имени сообщества. Никаких сторонних
 * библиотек — только HttpURLConnection и org.json из Android.
 */
class VkClient(
    private val token: String,
    private val groupId: Long
) {

    companion object {
        private const val TAG = "HryuVk"
        private const val API = "https://api.vk.com/method/"
        const val VERSION = "5.199"
    }

    /** LongPoll-сервер сообщества: адрес, ключ и текущая метка событий. */
    data class LongPoll(
        val server: String,
        val key: String,
        val ts: String
    )

    /**
     * Вызов метода VK API. Возвращает `response` или null, если сеть/API
     * ответили ошибкой; текст ошибки пишется в лог.
     */
    fun call(method: String, params: Map<String, String>): JSONObject? {
        val body = buildString {
            append("access_token=").append(URLEncoder.encode(token, "UTF-8"))
            append("&v=").append(VERSION)
            for ((name, value) in params) {
                append('&').append(URLEncoder.encode(name, "UTF-8"))
                append('=').append(URLEncoder.encode(value, "UTF-8"))
            }
        }

        val connection = try {
            (URL(API + method).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 12000
                readTimeout = 20000
                setRequestProperty(
                    "Content-Type",
                    "application/x-www-form-urlencoded; charset=UTF-8"
                )
            }
        } catch (t: Throwable) {
            Log.w(TAG, "$method: " + t.message)
            return null
        }

        try {
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.use { s ->
                BufferedReader(InputStreamReader(s, Charsets.UTF_8)).readText()
            }.orEmpty()

            if (text.isBlank()) {
                Log.w(TAG, "$method: пустой ответ, код $code")
                return null
            }

            val json = JSONObject(text)
            if (json.has("error")) {
                val error = json.optJSONObject("error")
                Log.w(
                    TAG,
                    "$method: " + error?.optInt("error_code") + " " + error?.optString("error_msg")
                )
                return null
            }
            return json.optJSONObject("response")
                ?: JSONObject().put("raw", json.opt("response"))
        } catch (t: Throwable) {
            Log.w(TAG, "$method: " + t.message)
            return null
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    fun longPollServer(): LongPoll? {
        val response = call(
            "groups.getLongPollServer",
            mapOf("group_id" to groupId.toString())
        ) ?: return null

        val server = response.optString("server")
        val key = response.optString("key")
        val ts = response.optString("ts")
        if (server.isBlank() || key.isBlank()) return null
        return LongPoll(server, key, ts.ifBlank { "0" })
    }

    /**
     * Ожидание событий. Возвращает пару «новый ts» + список обновлений.
     * null — сеть недоступна.
     */
    fun poll(server: String, key: String, ts: String, wait: Int): Pair<String, List<JSONObject>>? {
        val url = buildString {
            append(server)
            append("?act=a_check&v=").append(VERSION)
            append("&key=").append(URLEncoder.encode(key, "UTF-8"))
            append("&ts=").append(URLEncoder.encode(ts, "UTF-8"))
            append("&wait=").append(wait)
        }

        val connection = try {
            (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12000
                readTimeout = (wait + 15) * 1000
            }
        } catch (t: Throwable) {
            Log.w(TAG, "longpoll: " + t.message)
            return null
        }

        try {
            val text = connection.inputStream.use { s ->
                BufferedReader(InputStreamReader(s, Charsets.UTF_8)).readText()
            }
            val json = JSONObject(text)

            // failed=2 — протух ключ, failed=3 — сменился сервер: переподключимся.
            if (json.has("failed")) {
                Log.w(TAG, "longpoll failed=" + json.optInt("failed"))
                return null
            }

            val nextTs = json.optString("ts", ts)
            val updates = ArrayList<JSONObject>()
            val array = json.optJSONArray("updates")
            if (array != null) {
                for (i in 0 until array.length()) {
                    array.optJSONObject(i)?.let { updates.add(it) }
                }
            }
            return nextTs to updates
        } catch (t: Throwable) {
            Log.w(TAG, "longpoll: " + t.message)
            return null
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    /** Сообщение от имени сообщества. peerId — кому (id пользователя). */
    fun send(peerId: Long, text: String): Boolean {
        val response = call(
            "messages.send",
            mapOf(
                "peer_id" to peerId.toString(),
                "message" to text,
                "random_id" to (System.currentTimeMillis() and 0x7FFFFFFF).toString()
            )
        )
        return response != null
    }
}
package com.autofb.app.core.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

object ApiClient {
    private const val BASE_URL = "https://alialdlfy1-arabic-books.hf.space"

    suspend fun activateCode(code: String, deviceId: String, deviceModel: String): JSONObject {
        val payload = JSONObject().apply {
            put("code", code.trim().uppercase())
            put("device_id", deviceId)
            put("device_model", deviceModel)
        }
        return postJson("$BASE_URL/api/activate", payload)
    }

    suspend fun verifySession(code: String, deviceId: String): JSONObject {
        val payload = JSONObject().apply {
            put("code", code.trim().uppercase())
            put("device_id", deviceId)
        }
        return postJson("$BASE_URL/api/verify", payload)
    }

    suspend fun fetchConfig(): JSONObject = withContext(Dispatchers.IO) {
        try {
            val conn = (URL("$BASE_URL/api/config").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15000
                readTimeout = 15000
            }
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            val text = BufferedReader(InputStreamReader(stream)).use { it.readText() }
            conn.disconnect()
            JSONObject(text)
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", "تعذر الاتصال بالسيرفر.")
        }
    }

    private suspend fun postJson(urlStr: String, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 15000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            val text = BufferedReader(InputStreamReader(stream)).use { it.readText() }
            conn.disconnect()
            JSONObject(text)
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", "تحقق من اتصال الإنترنت وحاول مجدداً.")
        }
    }
}

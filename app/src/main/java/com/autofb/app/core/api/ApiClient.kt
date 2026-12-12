package com.autofb.app.core.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

object ApiClient {
    private const val BASE_URL = "https://alialdlfy1-arabic-books.hf.space"

    // المفتاح السري المشترك للتوقيع الرقمي (يجب أن يطابق السيرفر 100%)
    private const val APP_HMAC_SECRET = "AutoFB_HF_HMAC_2026_SecureGate_v1"

    /**
     * 1. تفعيل رمز الاشتراك لأول مرة (بدون محاولات احتياطية - قفل فوري)
     */
    suspend fun activateCode(
        code: String,
        deviceId: String,
        deviceModel: String,
        localFbIds: List<String> = emptyList()
    ): JSONObject {
        val cleanCode = code.trim().uppercase()
        val payload = JSONObject().apply {
            put("code", cleanCode)
            put("device_id", deviceId)
            put("device_model", deviceModel)
            put("local_fb_ids", JSONArray(localFbIds))
            put("client_ts", System.currentTimeMillis() / 1000L)
        }
        return postSignedJson("$BASE_URL/api/activate", payload, cleanCode, deviceId)
    }

    /**
     * 2. التحقق اللحظي عند فتح التطبيق أو تحديث بيانات الباقة (بدون محاولات احتياطية)
     */
    suspend fun verifySession(
        code: String,
        deviceId: String,
        localFbIds: List<String> = emptyList()
    ): JSONObject {
        val cleanCode = code.trim().uppercase()
        val payload = JSONObject().apply {
            put("code", cleanCode)
            put("device_id", deviceId)
            put("local_fb_ids", JSONArray(localFbIds))
            put("client_ts", System.currentTimeMillis() / 1000L)
        }
        return postSignedJson("$BASE_URL/api/verify", payload, cleanCode, deviceId)
    }

    /**
     * 3. تسجيل أو تبديل حساب فيسبوك عبر السيرفر (السيرفر يفحص المقاعد ورصيد التبديل قبل الحفظ)
     */
    suspend fun bindOrSwapAccount(
        code: String,
        deviceId: String,
        fbUserId: String,
        fbName: String,
        confirmSwap: Boolean
    ): JSONObject {
        val cleanCode = code.trim().uppercase()
        val payload = JSONObject().apply {
            put("code", cleanCode)
            put("device_id", deviceId)
            put("fb_user_id", fbUserId.trim())
            put("fb_name", fbName.trim())
            put("confirm_swap", confirmSwap)
            put("client_ts", System.currentTimeMillis() / 1000L)
        }
        return postSignedJson("$BASE_URL/api/bind_account", payload, cleanCode, deviceId)
    }

    /**
     * 4. طلب إذن تشغيل حملة نشر قبل البدء مباشرة (بدون محاولات احتياطية)
     */
    suspend fun authorizeCampaign(
        code: String,
        deviceId: String,
        activeFbIds: List<String>,
        includesPages: Boolean
    ): JSONObject {
        val cleanCode = code.trim().uppercase()
        val payload = JSONObject().apply {
            put("code", cleanCode)
            put("device_id", deviceId)
            put("active_fb_ids", JSONArray(activeFbIds))
            put("includes_pages", includesPages)
            put("client_ts", System.currentTimeMillis() / 1000L)
        }
        return postSignedJson("$BASE_URL/api/authorize_campaign", payload, cleanCode, deviceId)
    }

    /**
     * 5. الفحص الدوري أثناء سير الحملة الشغالة: يسمح بـ 5 محاولات إعادة اتصال عند ضعف الإنترنت
     */
    suspend fun verifyDuringCampaign(
        code: String,
        deviceId: String,
        activeFbIds: List<String>,
        includesPages: Boolean,
        maxRetries: Int = 5
    ): JSONObject {
        var lastRes = JSONObject()
            .put("ok", false)
            .put("error", "تعذر الاتصال بسيرفر الترخيص.")
            .put("network_error", true)

        for (attempt in 1..maxRetries) {
            val res = authorizeCampaign(code, deviceId, activeFbIds, includesPages)
            if (res.optBoolean("ok", false)) {
                return res
            }
            // إذا كان الرفض صريحاً من السيرفر (انتهاء اشتراك / إيقاف من اللوحة) نوقف الحملة فوراً
            if (!res.optBoolean("network_error", false)) {
                return res
            }
            lastRes = res
            if (attempt < maxRetries) {
                delay(5_000L)
            }
        }
        return lastRes.put(
            "error",
            "انقطع الاتصال بسيرفر الترخيص بعد $maxRetries محاولات. تم إيقاف الحملة لحماية الحساب."
        )
    }

    suspend fun fetchConfig(): JSONObject = withContext(Dispatchers.IO) {
        try {
            val conn = (URL("$BASE_URL/api/config").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 25000
                readTimeout = 25000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "AutoFB-Android/1.0")
                setRequestProperty("Connection", "close")
            }
            val respCode = conn.responseCode
            val stream = if (respCode in 200..299) conn.inputStream else conn.errorStream
            val text = if (stream != null) {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            } else {
                ""
            }
            conn.disconnect()
            if (!text.trim().startsWith("{")) {
                return@withContext JSONObject()
                    .put("ok", false)
                    .put("error", "استجابة غير صالحة من السيرفر (HTTP $respCode)")
                    .put("network_error", true)
            }
            JSONObject(text)
        } catch (e: Exception) {
            val detail = "${e.javaClass.simpleName}: ${e.message ?: "خطأ اتصال"}"
            JSONObject()
                .put("ok", false)
                .put("error", "تعذر الاتصال بالسيرفر ($detail)")
                .put("network_error", true)
        }
    }

    private suspend fun postSignedJson(
        urlStr: String,
        body: JSONObject,
        code: String,
        deviceId: String
    ): JSONObject = withContext(Dispatchers.IO) {
        try {
            val rawBody = body.toString()
            val reqSig = computeHmacSha256(rawBody)

            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 25000
                readTimeout = 25000
                doOutput = true
                useCaches = false
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "AutoFB-Android/1.0")
                setRequestProperty("Connection", "close")
                setRequestProperty("X-App-Signature", reqSig)
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(rawBody) }
            val respCode = conn.responseCode
            val serverHeaderSig = conn.getHeaderField("X-Server-Signature") ?: ""
            val stream = if (respCode in 200..299) conn.inputStream else conn.errorStream
            val text = if (stream != null) {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            } else {
                ""
            }
            conn.disconnect()

            if (!text.trim().startsWith("{")) {
                return@withContext JSONObject()
                    .put("ok", false)
                    .put("error", "استجابة غير متوقعة من السيرفر (HTTP $respCode)")
                    .put("network_error", true)
            }

            val json = JSONObject(text)
            if (!json.optBoolean("ok", false)) {
                return@withContext json.put("network_error", false)
            }

            // فحص التوقيع الرقمي القادم من السيرفر لمنع التزوير أو السيرفر الوهمي
            val serverSig = serverHeaderSig.ifEmpty { json.optString("signature", "") }
            val serverTs = json.optLong("server_ts", 0L)
            val maxAcc = json.optInt("max_accounts", 2)
            val remSwaps = json.optInt("remaining_swaps", 0)
            val pagePost = if (json.optBoolean("page_posting", false)) "1" else "0"

            val nowSec = System.currentTimeMillis() / 1000L
            if (serverTs == 0L || abs(nowSec - serverTs) > 300L) {
                return@withContext JSONObject()
                    .put("ok", false)
                    .put("error", "انتهت صلاحية توقيع السيرفر. تأكد من ضبط وقت وتاريخ الهاتف تلقائياً.")
                    .put("network_error", false)
            }

            val canonical = "$code|$deviceId|$maxAcc|$remSwaps|$pagePost|$serverTs"
            val expectedSig = computeHmacSha256(canonical)

            if (serverSig.isEmpty() || !serverSig.equals(expectedSig, ignoreCase = true)) {
                return@withContext JSONObject()
                    .put("ok", false)
                    .put("error", "فشل التحقق الأمني من توقيع السيرفر!")
                    .put("network_error", false)
            }

            json
        } catch (e: Exception) {
            val detail = "${e.javaClass.simpleName}: ${e.message ?: "خطأ اتصال"}"
            JSONObject()
                .put("ok", false)
                .put("error", "تحقق من اتصال الإنترنت وحاول مجدداً ($detail)")
                .put("network_error", true)
        }
    }

    private fun computeHmacSha256(data: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        val secretKey = SecretKeySpec(APP_HMAC_SECRET.toByteArray(Charsets.UTF_8), "HmacSHA256")
        mac.init(secretKey)
        return mac.doFinal(data.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}

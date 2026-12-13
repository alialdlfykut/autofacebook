package com.autofb.app.core.storage

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

class SessionManager(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("autofb_session_prefs", Context.MODE_PRIVATE)
    private val appContext = context.applicationContext

    companion object {
        // حالة التحقق اللحظية في الذاكرة فقط (تُصفّر عند إغلاق التطبيق لإلزام الفحص عند الفتح)
        @Volatile
        var isVerifiedInMemory: Boolean = false

        @Volatile
        var lastVerifiedAtMs: Long = 0L
    }

    fun getDeviceId(): String {
        var saved = prefs.getString("device_id", "") ?: ""
        if (saved.isEmpty()) {
            saved = Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID)
                ?: "dev_${System.currentTimeMillis()}"
            prefs.edit().putString("device_id", saved).apply()
        }
        return saved
    }

    fun getDeviceModel(): String {
        val manufacturer = Build.MANUFACTURER ?: ""
        val model = Build.MODEL ?: ""
        return if (model.startsWith(manufacturer, ignoreCase = true)) {
            model.trim()
        } else {
            "$manufacturer $model".trim()
        }
    }

    fun applyServerPayload(code: String, res: JSONObject) {
        val cleanCode = res.optString("code", code).trim().uppercase()
        val customerName = res.optString("customer_name", getCustomerName().ifEmpty { "مشترك" })
        val planCode = res.optString("plan_code", res.optString("plan_name", "Pro"))
        val planName = res.optString("plan_name", planCode)
        val maxAcc = res.optInt("max_accounts", 2).coerceAtLeast(1)
        val totalSwaps = res.optInt("total_swaps", maxAcc).coerceAtLeast(0)
        val remainingSwaps = res.optInt("remaining_swaps", 0).coerceAtLeast(0)
        val pagePosting = res.optBoolean("page_posting", false)
        val expiresAt = res.optString("expires_at", "")
        val isTrial = res.optBoolean("is_trial", false)
        val permissionsJson = res.optJSONObject("permissions")?.toString() ?: "{}"

        val adminContact = res.optString("admin_contact", "")
        val plansArr = res.optJSONArray("plans")

        val idsArr = res.optJSONArray("bound_fb_ids") ?: JSONArray()
        val idSet = mutableSetOf<String>()
        for (i in 0 until idsArr.length()) {
            val id = idsArr.optString(i).trim()
            if (id.isNotEmpty()) idSet.add(id)
        }

        val editor = prefs.edit()
            .putString("sub_code", CookieCrypto.encrypt(cleanCode))
            .putString("customer_name", customerName)
            .putString("plan_code", planCode)
            .putString("plan_name", planName)
            .putInt("max_accounts", maxAcc)
            .putInt("total_swaps", totalSwaps)
            .putInt("remaining_swaps", remainingSwaps)
            .putBoolean("page_posting_enabled", pagePosting)
            .putString("expires_at", expiresAt)
            .putBoolean("is_trial", isTrial)
            .putString("permissions", permissionsJson)
            .putStringSet("bound_fb_ids", idSet)

        if (adminContact.isNotEmpty()) {
            editor.putString("admin_contact", adminContact)
        }
        if (plansArr != null) {
            editor.putString("dynamic_plans_json", plansArr.toString())
        }
        editor.apply()

        isVerifiedInMemory = true
        lastVerifiedAtMs = System.currentTimeMillis()
    }

    fun getCode(): String {
        val stored = prefs.getString("sub_code", "") ?: ""
        val plain = CookieCrypto.decryptOrPlaintext(stored)
        if (stored.isNotEmpty() && !CookieCrypto.isEncrypted(stored) && plain.isNotEmpty()) {
            // ترحيل الكود القديم النصي إلى مشفّر
            prefs.edit().putString("sub_code", CookieCrypto.encrypt(plain)).apply()
        }
        return plain
    }

    fun getSubscriptionCode(): String = getCode()

    fun getCustomerName(): String = prefs.getString("customer_name", "") ?: ""

    fun getPlanName(): String = prefs.getString("plan_name", "Pro") ?: "Pro"

    fun getExpiresAt(): String = prefs.getString("expires_at", "") ?: ""

    fun isTrial(): Boolean = prefs.getBoolean("is_trial", false)

    fun getMaxAccounts(): Int = prefs.getInt("max_accounts", 2).coerceAtLeast(1)

    fun getTotalSwaps(): Int = prefs.getInt("total_swaps", 2).coerceAtLeast(0)

    fun getRemainingSwaps(): Int = prefs.getInt("remaining_swaps", 0).coerceAtLeast(0)

    fun isPagePostingEnabled(): Boolean = prefs.getBoolean("page_posting_enabled", false)

    fun getBoundFbIds(): Set<String> = prefs.getStringSet("bound_fb_ids", emptySet()) ?: emptySet()

    fun saveAdminContact(contact: String) {
        prefs.edit().putString("admin_contact", contact.trim()).apply()
    }

    fun getAdminContact(): String = prefs.getString("admin_contact", "") ?: ""

    fun saveDynamicPlansJson(jsonArrayStr: String) {
        prefs.edit().putString("dynamic_plans_json", jsonArrayStr).apply()
    }

    fun getDynamicPlans(): JSONArray {
        return try {
            JSONArray(prefs.getString("dynamic_plans_json", "[]") ?: "[]")
        } catch (_: Exception) {
            JSONArray()
        }
    }

    fun hasPermission(key: String): Boolean {
        if (key == "page_posting" || key == "pages") {
            return isPagePostingEnabled()
        }
        return try {
            val obj = JSONObject(prefs.getString("permissions", "{}") ?: "{}")
            obj.optBoolean(key, true)
        } catch (_: Exception) {
            true
        }
    }

    fun clearInMemoryVerification() {
        isVerifiedInMemory = false
        lastVerifiedAtMs = 0L
    }

    fun clearSession() {
        val devId = getDeviceId()
        val contact = getAdminContact()
        val plans = prefs.getString("dynamic_plans_json", "[]") ?: "[]"
        prefs.edit()
            .clear()
            .putString("device_id", devId)
            .putString("admin_contact", contact)
            .putString("dynamic_plans_json", plans)
            .apply()
        clearInMemoryVerification()
    }

    fun clearActivation() = clearSession()
}

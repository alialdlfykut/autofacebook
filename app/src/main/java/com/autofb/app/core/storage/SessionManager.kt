package com.autofb.app.core.storage

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import org.json.JSONObject

class SessionManager(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("autofb_session_prefs", Context.MODE_PRIVATE)
    private val appContext = context.applicationContext

    companion object {
        const val HARD_MAX_ACCOUNTS = 10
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

    fun saveActivation(
        code: String,
        customerName: String,
        planCode: String,
        maxAccounts: Int,
        expiresAt: String,
        isTrial: Boolean,
        permissionsJson: String
    ) {
        val cappedMax = if (maxAccounts <= 0) HARD_MAX_ACCOUNTS else maxAccounts.coerceAtMost(HARD_MAX_ACCOUNTS)
        prefs.edit()
            .putString("sub_code", code)
            .putString("customer_name", customerName)
            .putString("plan_code", planCode)
            .putInt("max_accounts", cappedMax)
            .putString("expires_at", expiresAt)
            .putBoolean("is_trial", isTrial)
            .putString("permissions", permissionsJson)
            .apply()
    }

    fun getSubscriptionCode(): String = prefs.getString("sub_code", "") ?: ""

    fun getCustomerName(): String = prefs.getString("customer_name", "") ?: ""

    fun getExpiresAt(): String = prefs.getString("expires_at", "") ?: ""

    fun isTrial(): Boolean = prefs.getBoolean("is_trial", false)

    fun getMaxAccounts(): Int {
        val saved = prefs.getInt("max_accounts", HARD_MAX_ACCOUNTS)
        return if (saved <= 0) HARD_MAX_ACCOUNTS else saved.coerceAtMost(HARD_MAX_ACCOUNTS)
    }

    fun hasPermission(key: String): Boolean {
        return try {
            val obj = JSONObject(prefs.getString("permissions", "{}") ?: "{}")
            obj.optBoolean(key, true)
        } catch (_: Exception) {
            true
        }
    }

    fun clearActivation() {
        prefs.edit().clear().apply()
    }
}

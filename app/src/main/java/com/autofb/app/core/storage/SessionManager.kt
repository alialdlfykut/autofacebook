package com.autofb.app.core.storage

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings

class SessionManager(private val context: Context) {
    private val prefs = context.getSharedPreferences("autofb_session", Context.MODE_PRIVATE)

    @SuppressLint("HardwareIds")
    fun getDeviceId(): String {
        return Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            ?: "unknown_device"
    }

    fun getDeviceModel(): String {
        val manufacturer = Build.MANUFACTURER ?: ""
        val model = Build.MODEL ?: "Android"
        return if (model.startsWith(manufacturer, ignoreCase = true)) model else "$manufacturer $model".trim()
    }

    fun saveSession(
        code: String,
        customerName: String,
        maxAccounts: Int,
        expiresAt: String,
        permissionsJson: String
    ) {
        prefs.edit()
            .putString("code", code)
            .putString("customer_name", customerName)
            .putInt("max_accounts", maxAccounts)
            .putString("expires_at", expiresAt)
            .putString("permissions", permissionsJson)
            .apply()
    }

    fun saveAdminContact(contact: String) {
        prefs.edit().putString("admin_contact", contact).apply()
    }

    fun getCode(): String = prefs.getString("code", "") ?: ""
    fun getCustomerName(): String = prefs.getString("customer_name", "مشترك") ?: "مشترك"
    fun getMaxAccounts(): Int = prefs.getInt("max_accounts", 0)
    fun getExpiresAt(): String = prefs.getString("expires_at", "") ?: ""
    fun getPermissions(): String = prefs.getString("permissions", "{}") ?: "{}"
    fun getAdminContact(): String = prefs.getString("admin_contact", "") ?: ""

    fun clearSession() {
        prefs.edit()
            .remove("code")
            .remove("customer_name")
            .remove("max_accounts")
            .remove("expires_at")
            .remove("permissions")
            .apply()
    }
}

package com.autofb.app.ui.splash

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.autofb.app.R
import com.autofb.app.core.api.ApiClient
import com.autofb.app.core.storage.SessionManager
import com.autofb.app.ui.activation.ActivationActivity
import com.autofb.app.ui.dashboard.DashboardActivity
import kotlinx.coroutines.launch

class SplashActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)

        val session = SessionManager(this)
        val tvStatus = findViewById<TextView>(R.id.tvSplashStatus)

        lifecycleScope.launch {
            val cfg = ApiClient.fetchConfig()
            if (cfg.optBoolean("ok", false)) {
                val contact = cfg.optString("admin_contact", "")
                if (contact.isNotEmpty()) session.saveAdminContact(contact)

                val minVer = cfg.optString("min_version", "1.0.0")
                val dlUrl = cfg.optString("download_url", "")
                if (minVer != "1.0.0" && dlUrl.isNotEmpty()) {
                    showForceUpdateDialog(dlUrl)
                    return@launch
                }
            }

            val savedCode = session.getCode()
            if (savedCode.isEmpty()) {
                goToActivation("")
                return@launch
            }

            tvStatus.text = "جاري تأكيد صلاحية الجهاز..."
            val res = ApiClient.verifySession(savedCode, session.getDeviceId())
            if (res.optBoolean("ok", false)) {
                session.saveSession(
                    code = savedCode,
                    customerName = res.optString("customer_name", session.getCustomerName()),
                    maxAccounts = res.optInt("max_accounts", session.getMaxAccounts()),
                    expiresAt = res.optString("expires_at", session.getExpiresAt()),
                    permissionsJson = res.optJSONObject("permissions")?.toString() ?: "{}"
                )
                startActivity(Intent(this@SplashActivity, DashboardActivity::class.java))
                finish()
            } else {
                val reason = res.optString("error", "انتهت الجلسة، يرجى إعادة التفعيل.")
                session.clearSession()
                goToActivation(reason)
            }
        }
    }

    private fun goToActivation(errorMsg: String) {
        val intent = Intent(this, ActivationActivity::class.java).apply {
            if (errorMsg.isNotEmpty()) putExtra("error_msg", errorMsg)
        }
        startActivity(intent)
        finish()
    }

    private fun showForceUpdateDialog(url: String) {
        AlertDialog.Builder(this)
            .setTitle("تحديث إجباري متوفر")
            .setMessage("يرجى تحديث تطبيق اوتو فيسبوك للاستمرار في العمل.")
            .setCancelable(false)
            .setPositiveButton("تحميل التحديث") { _, _ ->
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                finish()
            }
            .show()
    }
}

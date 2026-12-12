package com.autofb.app.ui.splash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.autofb.app.R
import com.autofb.app.core.api.ApiClient
import com.autofb.app.core.storage.LocalDbHelper
import com.autofb.app.core.storage.SessionManager
import com.autofb.app.ui.activation.ActivationActivity
import com.autofb.app.ui.dashboard.DashboardActivity
import kotlinx.coroutines.launch

class SplashActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            setContentView(R.layout.activity_splash)
        } catch (t: Throwable) {
            showCrashDetails("خطأ أثناء رسم واجهة البداية (setContentView)", t)
            return
        }

        try {
            val session = SessionManager(this)
            val db = LocalDbHelper.getInstance(this)
            // تصفير التحقق في الذاكرة عند كل تشغيل لإجبار الفحص اللحظي مع السيرفر
            session.clearInMemoryVerification()

            val tvStatus = findViewById<TextView?>(R.id.tvSplashStatus)

            lifecycleScope.launch {
                try {
                    val cfg = ApiClient.fetchConfig()
                    if (cfg.optBoolean("ok", false)) {
                        val contact = cfg.optString("admin_contact", "")
                        if (contact.isNotEmpty()) session.saveAdminContact(contact)

                        val plansArr = cfg.optJSONArray("plans")
                        if (plansArr != null) {
                            session.saveDynamicPlansJson(plansArr.toString())
                        }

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

                    tvStatus?.text = "جاري تأكيد الترخيص من السيرفر..."
                    val localFbIds = db.getAllAccounts().map { it.fbUserId }
                    val res = ApiClient.verifySession(savedCode, session.getDeviceId(), localFbIds)

                    if (res.optBoolean("ok", false)) {
                        session.applyServerPayload(savedCode, res)
                        startActivity(Intent(this@SplashActivity, DashboardActivity::class.java))
                        finish()
                    } else {
                        val reason = res.optString("error", "تعذر التحقق من الترخيص، يرجى إعادة التفعيل.")
                        if (!res.optBoolean("network_error", false)) {
                            session.clearSession()
                        } else {
                            session.clearInMemoryVerification()
                        }
                        goToActivation(reason)
                    }
                } catch (t: Throwable) {
                    showCrashDetails("خطأ أثناء التحقق أو الانتقال من شاشة البداية", t)
                }
            }
        } catch (t: Throwable) {
            showCrashDetails("خطأ أثناء تهيئة شاشة البداية", t)
        }
    }

    private fun goToActivation(errorMsg: String) {
        try {
            val intent = Intent(this, ActivationActivity::class.java).apply {
                if (errorMsg.isNotEmpty()) putExtra("error_msg", errorMsg)
            }
            startActivity(intent)
            finish()
        } catch (t: Throwable) {
            showCrashDetails("خطأ أثناء فتح شاشة التفعيل", t)
        }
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

    private fun showCrashDetails(title: String, throwable: Throwable) {
        val details = buildString {
            appendLine(title)
            appendLine("--------------------")
            appendLine("${throwable::class.java.name}: ${throwable.message}")
            throwable.cause?.let { c ->
                appendLine("Caused by: ${c::class.java.name}: ${c.message}")
            }
            appendLine()
            appendLine(throwable.stackTraceToString().take(2500))
        }

        val scroll = ScrollView(this)
        val tv = TextView(this).apply {
            text = details
            textSize = 12f
            setPadding(32, 32, 32, 32)
            setTextIsSelectable(true)
        }
        scroll.addView(tv)
        setContentView(scroll)

        runCatching {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("AutoFB_Error", details))
            Toast.makeText(this, "تم نسخ تفاصيل الخطأ تلقائياً، الصقها وأرسلها لي.", Toast.LENGTH_LONG).show()
        }
    }
}

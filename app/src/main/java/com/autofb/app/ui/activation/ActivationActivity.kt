package com.autofb.app.ui.activation

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.autofb.app.R
import com.autofb.app.core.api.ApiClient
import com.autofb.app.core.storage.SessionManager
import com.autofb.app.ui.dashboard.DashboardActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.launch

class ActivationActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_activation)

        val session = SessionManager(this)
        val etCode = findViewById<TextInputEditText>(R.id.etCode)
        val tvError = findViewById<TextView>(R.id.tvError)
        val btnActivate = findViewById<MaterialButton>(R.id.btnActivate)
        val btnContact = findViewById<MaterialButton>(R.id.btnContactAdmin)

        intent.getStringExtra("error_msg")?.let {
            if (it.isNotEmpty()) {
                tvError.text = it
                tvError.visibility = View.VISIBLE
            }
        }

        btnActivate.setOnClickListener {
            val code = etCode.text?.toString()?.trim().orEmpty()
            if (code.isEmpty()) {
                tvError.text = "يرجى إدخال رمز الاشتراك أولاً."
                tvError.visibility = View.VISIBLE
                return@setOnClickListener
            }

            btnActivate.isEnabled = false
            btnActivate.text = "جاري التفعيل..."
            tvError.visibility = View.GONE

            lifecycleScope.launch {
                val res = ApiClient.activateCode(code, session.getDeviceId(), session.getDeviceModel())
                if (res.optBoolean("ok", false)) {
                    session.saveSession(
                        code = res.optString("code", code),
                        customerName = res.optString("customer_name", "مشترك"),
                        maxAccounts = res.optInt("max_accounts", 1),
                        expiresAt = res.optString("expires_at", ""),
                        permissionsJson = res.optJSONObject("permissions")?.toString() ?: "{}"
                    )
                    Toast.makeText(this@ActivationActivity, "تم التفعيل بنجاح!", Toast.LENGTH_SHORT).show()
                    startActivity(Intent(this@ActivationActivity, DashboardActivity::class.java))
                    finish()
                } else {
                    tvError.text = res.optString("error", "فشل التفعيل.")
                    tvError.visibility = View.VISIBLE
                    btnActivate.isEnabled = true
                    btnActivate.text = "تفعيل الاشتراك الآن"
                }
            }
        }

        btnContact.setOnClickListener {
            val contact = session.getAdminContact().trim()
            if (contact.isEmpty()) {
                Toast.makeText(this, "لم يتم تعيين حساب تواصل للإدارة بعد.", Toast.LENGTH_SHORT).show()
            } else {
                val url = if (contact.startsWith("http")) contact else "https://t.me/${contact.removePrefix("@")}"
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
        }
    }
}

package com.autofb.app.ui.activation

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.autofb.app.R
import com.autofb.app.core.api.ApiClient
import com.autofb.app.core.storage.LocalDbHelper
import com.autofb.app.core.storage.SessionManager
import com.autofb.app.core.updater.AppUpdater
import com.autofb.app.ui.dashboard.DashboardActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.launch

class ActivationActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            setContentView(R.layout.activity_activation)
        } catch (t: Throwable) {
            showCrashDetails("خطأ أثناء رسم واجهة التفعيل", t)
            return
        }

        try {
            val session = SessionManager(this)
            val db = LocalDbHelper.getInstance(this)
            val etCode = findViewById<TextInputEditText>(R.id.etCode)
            val tvError = findViewById<TextView>(R.id.tvError)
            val btnActivate = findViewById<MaterialButton>(R.id.btnActivate)
            val btnContact = findViewById<MaterialButton>(R.id.btnContactAdmin)

            if (session.getCode().isNotEmpty()) {
                etCode.setText(session.getCode())
            }

            intent.getStringExtra("error_msg")?.let {
                if (it.isNotEmpty()) {
                    tvError.text = it
                    tvError.visibility = View.VISIBLE
                }
            }

            // إضافة زر عرض الباقات وزر فحص التحديثات أسفل زر التواصل
            (btnContact.parent as? LinearLayout)?.let { parent ->
                val btnPlans = MaterialButton(
                    this,
                    null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply {
                    text = "💎 عرض الباقات والأسعار المتاحة"
                    setTextColor(ContextCompat.getColor(context, R.color.primary))
                    cornerRadius = 28
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = 16 }
                    setOnClickListener {
                        showDynamicPlansDialog(session)
                    }
                }
                parent.addView(btnPlans)

                val btnCheckUpdate = MaterialButton(
                    this,
                    null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply {
                    text = "🔄 فحص التحديثات المتوفرة"
                    setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                    cornerRadius = 28
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = 12 }
                    setOnClickListener {
                        AppUpdater.checkForUpdate(this@ActivationActivity, manual = true)
                    }
                }
                parent.addView(btnCheckUpdate)
            }

            btnActivate.setOnClickListener {
                val code = etCode.text?.toString()?.trim()?.uppercase().orEmpty()
                if (code.isEmpty()) {
                    tvError.text = "يرجى إدخال رمز الاشتراك أولاً."
                    tvError.visibility = View.VISIBLE
                    return@setOnClickListener
                }

                btnActivate.isEnabled = false
                btnActivate.text = "جاري التحقق والتفعيل..."
                tvError.visibility = View.GONE

                lifecycleScope.launch {
                    try {
                        val localFbIds = runCatching { db.getAllAccounts().map { it.fbUserId } }.getOrDefault(emptyList())
                        val res = ApiClient.activateCode(
                            code = code,
                            deviceId = session.getDeviceId(),
                            deviceModel = session.getDeviceModel(),
                            localFbIds = localFbIds
                        )
                        if (res.optBoolean("ok", false)) {
                            session.applyServerPayload(code, res)
                            Toast.makeText(this@ActivationActivity, "✅ تم التفعيل بنجاح!", Toast.LENGTH_SHORT).show()
                            val dashIntent = Intent(this@ActivationActivity, DashboardActivity::class.java)
                            startActivity(dashIntent)
                            finish()
                        } else {
                            tvError.text = res.optString("error", "فشل التفعيل، تحقق من الاتصال وحاول مجدداً.")
                            tvError.visibility = View.VISIBLE
                            btnActivate.isEnabled = true
                            btnActivate.text = "تفعيل الاشتراك الآن"
                        }
                    } catch (t: Throwable) {
                        btnActivate.isEnabled = true
                        btnActivate.text = "تفعيل الاشتراك الآن"
                        showCrashDetails("خطأ أثناء تنفيذ التفعيل أو الانتقال", t)
                    }
                }
            }

            btnContact.setOnClickListener {
                openAdminContact(session)
            }
        } catch (t: Throwable) {
            showCrashDetails("خطأ أثناء تهيئة شاشة التفعيل", t)
        }
    }

    private fun showDynamicPlansDialog(session: SessionManager) {
        val plans = session.getDynamicPlans()
        val sb = StringBuilder()

        if (plans.length() == 0) {
            sb.append("🔹 باقة Pro:\n")
            sb.append("   • 2 حسابات شخصية فقط + 2 رصيد تبديل (الصفحات مقفولة).\n\n")
            sb.append("🔹 باقة Max — السعر: 20,000 د.ع:\n")
            sb.append("   • 4 حسابات + 4 رصيد تبديل + فتح النشر بالصفحات.\n\n")
            sb.append("ℹ️ كل حساب إضافي يمنح معه تلقائياً +1 رصيد تبديل.")
        } else {
            for (i in 0 until plans.length()) {
                val p = plans.getJSONObject(i)
                val name = p.optString("name", "")
                val price = p.optString("price", "")
                val acc = p.optInt("max_accounts", 2)
                val swaps = p.optInt("swaps", 2)
                val pages = if (p.optBoolean("page_posting", false)) "مفعّلة ✅" else "مقفولة ❌"
                sb.append("🔹 باقة $name — السعر: $price\n")
                sb.append("   • الحسابات: $acc | التبديل: $swaps | الصفحات: $pages\n\n")
            }
        }

        AlertDialog.Builder(this)
            .setTitle("💎 الباقات والأسعار المتاحة")
            .setMessage(sb.toString().trim())
            .setPositiveButton("تواصل للاشتراك") { _, _ -> openAdminContact(session) }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun openAdminContact(session: SessionManager) {
        val contact = session.getAdminContact().trim()
        if (contact.isEmpty()) {
            Toast.makeText(this, "لم يتم تعيين حساب تواصل للإدارة بعد.", Toast.LENGTH_SHORT).show()
        } else {
            val url = if (contact.startsWith("http")) contact else "https://t.me/${contact.removePrefix("@")}"
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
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

package com.autofb.app.features.accounts

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.autofb.app.R
import com.autofb.app.core.storage.LocalDbHelper
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

class AccountsActivity : AppCompatActivity() {

    private lateinit var db: LocalDbHelper
    private lateinit var container: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_accounts)

        db = LocalDbHelper(this)
        container = findViewById(R.id.llAccountsContainer)

        findViewById<MaterialButton>(R.id.btnAddAccount).setOnClickListener {
            showLanguageNoticeDialog()
        }
    }

    private fun showLanguageNoticeDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 36, 48, 24)
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val title = TextView(this).apply {
            text = "⚠️ تنبيه مهم قبل إضافة الحساب"
            textSize = 18f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val dialog = AlertDialog.Builder(this).setView(box).create()

        val btnCloseX = TextView(this).apply {
            text = "✕"
            textSize = 20f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.danger))
            setPadding(24, 8, 8, 8)
            setOnClickListener { dialog.dismiss() }
        }

        val msg = TextView(this).apply {
            text = "لضمان عمل النشر التلقائي بدون أي مشاكل:\n\n• إذا كان حسابك في فيسبوك باللغة العربية، اجعل التطبيق باللغة العربية.\n• وإذا كان حسابك في فيسبوك باللغة الإنجليزية، اجعل التطبيق باللغة الإنجليزية."
            textSize = 15f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, 24, 0, 32)
        }

        val btnContinue = MaterialButton(this).apply {
            text = "فهمت • متابعة لتسجيل الدخول"
            cornerRadius = 28
            setOnClickListener {
                dialog.dismiss()
                startActivity(Intent(this@AccountsActivity, FbLoginActivity::class.java))
            }
        }

        headerRow.addView(title)
        headerRow.addView(btnCloseX)
        box.addView(headerRow)
        box.addView(msg)
        box.addView(btnContinue)

        dialog.show()
    }

    override fun onResume() {
        super.onResume()
        renderAccounts()
    }

    private fun renderAccounts() {
        val list = db.getAllAccounts()
        container.removeAllViews()

        if (list.isEmpty()) {
            val empty = TextView(this).apply {
                text = "لا توجد حسابات فيسبوك مضافة بعد.\nاضغط الزر أعلاه لتسجيل الدخول."
                gravity = Gravity.CENTER
                setPadding(0, 60, 0, 0)
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            }
            container.addView(empty)
            return
        }

        for (acc in list) {
            val card = MaterialCardView(this).apply {
                radius = 40f
                cardElevation = 4f
                strokeWidth = 2
                strokeColor = ContextCompat.getColor(context, R.color.card_stroke)
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.card_bg))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 22 }
            }

            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(38, 32, 38, 32)
            }

            val statusBadge = if (acc.status == "active") "🟢 جلسة نشطة" else "🔴 تحتاج إعادة تسجيل دخول"

            val tvName = TextView(this).apply {
                text = "👤 ${acc.fbName}"
                textSize = 17f
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val tvId = TextView(this).apply {
                text = "المعرّف: ${acc.fbUid}  •  $statusBadge"
                textSize = 13f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, 8, 0, 18)
            }

            val actionsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            val btnOpenAccount = MaterialButton(this).apply {
                text = "🌐 فتح الحساب"
                cornerRadius = 28
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    val i = Intent(this@AccountsActivity, FbBrowserActivity::class.java).apply {
                        putExtra("account_id", acc.id)
                        putExtra("target_url", "https://www.facebook.com/")
                    }
                    startActivity(i)
                }
            }

            val btnDel = MaterialButton(this).apply {
                text = "🗑 حذف"
                cornerRadius = 28
                setBackgroundColor(ContextCompat.getColor(context, R.color.danger))
                setTextColor(ContextCompat.getColor(context, R.color.white))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = 14 }
                setOnClickListener {
                    db.deleteAccount(acc.id)
                    renderAccounts()
                }
            }

            actionsRow.addView(btnOpenAccount)
            actionsRow.addView(btnDel)

            box.addView(tvName)
            box.addView(tvId)
            box.addView(actionsRow)
            card.addView(box)
            container.addView(card)
        }
    }
}

package com.autofb.app.features.accounts

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.autofb.app.R
import com.autofb.app.core.storage.LocalDbHelper
import com.autofb.app.core.storage.SessionManager
import com.autofb.app.features.groups.GroupScraperActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

class AccountsActivity : AppCompatActivity() {

    private lateinit var db: LocalDbHelper
    private lateinit var session: SessionManager
    private lateinit var tvLimit: TextView
    private lateinit var container: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_accounts)

        db = LocalDbHelper(this)
        session = SessionManager(this)
        tvLimit = findViewById(R.id.tvAccLimit)
        container = findViewById(R.id.llAccountsContainer)

        findViewById<MaterialButton>(R.id.btnAddAccount).setOnClickListener {
            val current = db.getAllAccounts().size
            val max = session.getMaxAccounts()
            if (current >= max) {
                Toast.makeText(this, "وصلت للحد الأقصى من الحسابات المسموحة في باقتك ($max).", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            startActivity(Intent(this, FbLoginActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        renderAccounts()
    }

    private fun renderAccounts() {
        val accounts = db.getAllAccounts()
        val max = session.getMaxAccounts()
        tvLimit.text = "الحسابات المضافة: ${accounts.size} من أصل $max مسموحة"

        container.removeAllViews()
        if (accounts.isEmpty()) {
            val empty = TextView(this).apply {
                text = "لا توجد حسابات مضافة بعد.\nاضغط الزر بالأعلى لتسجيل الدخول مباشرة."
                gravity = Gravity.CENTER
                setPadding(0, 60, 0, 0)
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            }
            container.addView(empty)
            return
        }

        for (acc in accounts) {
            val card = MaterialCardView(this).apply {
                radius = 40f
                cardElevation = 4f
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.card_bg))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 24 }
            }

            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(40, 36, 40, 36)
            }

            val icon = if (acc.status == "active") "🟢" else "⚠️"
            val tvName = TextView(this).apply {
                text = "$icon${acc.fbName}"
                textSize = 17f
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val tvUid = TextView(this).apply {
                text = "المعرّف: ${acc.fbUid}"
                textSize = 13f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, 8, 0, 20)
            }

            val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

            val btnScrape = MaterialButton(this).apply {
                text = "سحب الكروبات"
                setBackgroundColor(ContextCompat.getColor(context, R.color.primary))
                setTextColor(ContextCompat.getColor(context, R.color.white))
                cornerRadius = 28
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = 16
                }
                setOnClickListener {
                    val i = Intent(this@AccountsActivity, GroupScraperActivity::class.java)
                    i.putExtra("account_id", acc.id)
                    startActivity(i)
                }
            }

            val btnDel = MaterialButton(this).apply {
                text = "حذف"
                setBackgroundColor(ContextCompat.getColor(context, R.color.danger))
                setTextColor(ContextCompat.getColor(context, R.color.white))
                cornerRadius = 28
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                setOnClickListener {
                    AlertDialog.Builder(this@AccountsActivity)
                        .setTitle("حذف الحساب")
                        .setMessage("هل تريد حذف حساب (${acc.fbName}) وكروباته المرتبطة؟")
                        .setPositiveButton("نعم، احذف") { _, _ ->
                            db.deleteAccount(acc.id)
                            renderAccounts()
                        }
                        .setNegativeButton("إلغاء", null)
                        .show()
                }
            }

            btnRow.addView(btnScrape)
            btnRow.addView(btnDel)
            inner.addView(tvName)
            inner.addView(tvUid)
            inner.addView(btnRow)
            card.addView(inner)
            container.addView(card)
        }
    }
}

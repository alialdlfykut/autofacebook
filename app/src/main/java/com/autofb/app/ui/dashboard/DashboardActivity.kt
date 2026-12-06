package com.autofb.app.ui.dashboard

import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.autofb.app.R
import com.autofb.app.core.storage.SessionManager
import com.autofb.app.features.accounts.AccountsActivity
import com.autofb.app.features.groups.GroupsActivity
import com.google.android.material.card.MaterialCardView

class DashboardActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_dashboard)

        val session = SessionManager(this)
        val tvWelcome = findViewById<TextView>(R.id.tvWelcome)
        val tvSubInfo = findViewById<TextView>(R.id.tvSubInfo)

        val name = session.getCustomerName().ifEmpty { "مشترك" }
        val exp = session.getExpiresAt().ifEmpty { "مفتوح" }
        tvWelcome.text = "أهلاً بك، $name 🟢"
        tvSubInfo.text = "الحسابات المسموحة: ${session.getMaxAccounts()} | الانتهاء: $exp\nالكود: ${session.getCode()}"

        findViewById<MaterialCardView>(R.id.cardAccounts).setOnClickListener {
            startActivity(Intent(this, AccountsActivity::class.java))
        }
        findViewById<MaterialCardView>(R.id.cardGroups).setOnClickListener {
            startActivity(Intent(this, GroupsActivity::class.java))
        }
        findViewById<MaterialCardView>(R.id.cardPublish).setOnClickListener {
            Toast.makeText(this, "سيتم تفعيل معالج النشر بالخلفية في الدفعة 3B.", Toast.LENGTH_SHORT).show()
        }
    }
}

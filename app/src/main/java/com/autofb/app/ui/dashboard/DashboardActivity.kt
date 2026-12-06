package com.autofb.app.ui.dashboard

import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.autofb.app.R
import com.autofb.app.core.storage.SessionManager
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

        val soonMsg = "سيتم تفعيل هذا القسم في المرحلة الثالثة (محرك فيسبوك)."
        findViewById<MaterialCardView>(R.id.cardAccounts).setOnClickListener {
            Toast.makeText(this, soonMsg, Toast.LENGTH_SHORT).show()
        }
        findViewById<MaterialCardView>(R.id.cardGroups).setOnClickListener {
            Toast.makeText(this, soonMsg, Toast.LENGTH_SHORT).show()
        }
        findViewById<MaterialCardView>(R.id.cardPublish).setOnClickListener {
            Toast.makeText(this, soonMsg, Toast.LENGTH_SHORT).show()
        }
    }
}

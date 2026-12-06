package com.autofb.app.ui.dashboard

import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.autofb.app.R
import com.autofb.app.core.storage.SessionManager
import com.autofb.app.core.updater.AppUpdater
import com.autofb.app.features.accounts.AccountsActivity
import com.autofb.app.features.campaigns.CampaignsActivity
import com.autofb.app.features.groups.GroupsActivity
import com.autofb.app.features.publish.PublishActivity
import com.autofb.app.features.settings.SettingsActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

class DashboardActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        SettingsActivity.applySavedTheme(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_dashboard)

        // فحص التحديثات التلقائي من السيرفر
        AppUpdater.checkForUpdate(this, manual = false)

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
            startActivity(Intent(this, PublishActivity::class.java))
        }
        findViewById<MaterialCardView>(R.id.cardCampaigns).setOnClickListener {
            startActivity(Intent(this, CampaignsActivity::class.java))
        }

        // تحويل الزر السفلي لفتح شاشة الإعدادات الشاملة (اللغة، الليلي/النهاري، التحديث، البطارية)
        findViewById<MaterialButton>(R.id.btnBatteryOptimize).apply {
            text = "⚙️ الإعدادات والتحديثات"
            setOnClickListener {
                startActivity(Intent(this@DashboardActivity, SettingsActivity::class.java))
            }
        }
    }
}

package com.autofb.app.ui.dashboard

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.autofb.app.R
import com.autofb.app.core.storage.SessionManager
import com.autofb.app.core.updater.AppUpdater
import com.autofb.app.features.accounts.AccountsActivity
import com.autofb.app.features.campaigns.CampaignsActivity
import com.autofb.app.features.groups.GroupsActivity
import com.autofb.app.features.publish.PublishActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

class DashboardActivity : AppCompatActivity() {
    @SuppressLint("BatteryLife")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_dashboard)

        // فحص التحديثات التلقائي من السيرفر
        AppUpdater.checkForUpdate(this)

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
        findViewById<MaterialButton>(R.id.btnBatteryOptimize).setOnClickListener {
            try {
                val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(i)
            } catch (e: Exception) {
                Toast.makeText(this, "يمكنك تفعيل الاستثناء من إعدادات البطارية في الموبايل.", Toast.LENGTH_LONG).show()
            }
        }
    }
}

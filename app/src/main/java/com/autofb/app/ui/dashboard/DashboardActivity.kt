package com.autofb.app.ui.dashboard

import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.autofb.app.R
import com.autofb.app.core.service.PublishForegroundService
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

        val btnSettings = findViewById<MaterialButton>(R.id.btnBatteryOptimize).apply {
            text = "⚙️ الإعدادات والتحديثات"
            setOnClickListener {
                startActivity(Intent(this@DashboardActivity, SettingsActivity::class.java))
            }
        }

        (btnSettings.parent as? LinearLayout)?.let { parentLayout ->
            val btnExitApp = MaterialButton(this).apply {
                text = "🛑 إغلاق البرنامج نهائياً (إيقاف الخلفية)"
                setBackgroundColor(ContextCompat.getColor(context, R.color.danger))
                setTextColor(ContextCompat.getColor(context, R.color.white))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 16 }
                setOnClickListener {
                    AlertDialog.Builder(this@DashboardActivity)
                        .setTitle("🛑 إغلاق البرنامج نهائياً")
                        .setMessage("سيتم إيقاف خدمة النشر بالخلفية وإغلاق التطبيق بالكامل حتى تعيد فتحه يدوياً. هل تريد المتابعة؟")
                        .setPositiveButton("نعم، أغلق نهائياً") { _, _ ->
                            val stopIntent = Intent(this@DashboardActivity, PublishForegroundService::class.java).apply {
                                action = PublishForegroundService.ACTION_SHUTDOWN_APP
                            }
                            startService(stopIntent)
                            finishAffinity()
                        }
                        .setNegativeButton("إلغاء", null)
                        .show()
                }
            }
            parentLayout.addView(btnExitApp)
        }
    }
}

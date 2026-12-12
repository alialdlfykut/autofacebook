package com.autofb.app.ui.dashboard

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.autofb.app.R
import com.autofb.app.core.service.PublishForegroundService
import com.autofb.app.core.storage.LocalDbHelper
import com.autofb.app.core.storage.SessionManager
import com.autofb.app.core.updater.AppUpdater
import com.autofb.app.features.accounts.AccountsActivity
import com.autofb.app.features.campaigns.CampaignsActivity
import com.autofb.app.features.groups.GroupsActivity
import com.autofb.app.features.publish.PublishActivity
import com.autofb.app.features.settings.SettingsActivity
import com.autofb.app.ui.splash.SplashActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

class DashboardActivity : AppCompatActivity() {

    private lateinit var db: LocalDbHelper
    private var tvLiveSummary: TextView? = null
    private var tvSubInfoRef: TextView? = null

    private val notifPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            promptBatteryIfNeededFirstTime()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            if (!SessionManager.isVerifiedInMemory) {
                startActivity(Intent(this, SplashActivity::class.java))
                finish()
                return
            }

            setContentView(R.layout.activity_dashboard)

            db = LocalDbHelper.getInstance(this)
            runCatching { AppUpdater.checkForUpdate(this, manual = false) }

            val session = SessionManager(this)
            val tvWelcome = findViewById<TextView>(R.id.tvWelcome)
            val tvSubInfo = findViewById<TextView>(R.id.tvSubInfo)
            tvSubInfoRef = tvSubInfo

            val name = session.getCustomerName().ifEmpty { "مشترك" }
            tvWelcome.text = "أهلاً بك، $name 🟢"
            updateSubscriptionBanner(session)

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
                text = "⚙️ الإعدادات والنسخ الاحتياطي"
                setOnClickListener {
                    startActivity(Intent(this@DashboardActivity, SettingsActivity::class.java))
                }
            }

            (btnSettings.parent as? LinearLayout)?.let { parentLayout ->
                val summaryView = TextView(this).apply {
                    textSize = 13f
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    setPadding(8, 18, 8, 8)
                }
                tvLiveSummary = summaryView
                parentLayout.addView(summaryView)

                val btnExitApp = MaterialButton(this).apply {
                    text = "🛑 إغلاق البرنامج نهائياً (إيقاف الخلفية)"
                    setBackgroundColor(ContextCompat.getColor(context, R.color.danger))
                    setTextColor(ContextCompat.getColor(context, R.color.white))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = 10 }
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

            requestInitialPermissionsOnce()
        } catch (t: Throwable) {
            showCrashDetails("خطأ أثناء فتح الشاشة الرئيسية (DashboardActivity)", t)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!SessionManager.isVerifiedInMemory) {
            startActivity(Intent(this, SplashActivity::class.java))
            finish()
            return
        }
        updateSubscriptionBanner(SessionManager(this))
        refreshLiveStats()
    }

    private fun updateSubscriptionBanner(session: SessionManager) {
        val exp = session.getExpiresAt().ifEmpty { "مفتوح" }
        val pagesTxt = if (session.isPagePostingEnabled()) "مفعلة ✅" else "مقفولة ❌"
        tvSubInfoRef?.text =
            "الباقة: ${session.getPlanName()} | الحسابات: ${session.getMaxAccounts()} | التبديل: ${session.getRemainingSwaps()}/${session.getTotalSwaps()}\n" +
            "الصفحات: $pagesTxt | الانتهاء: $exp | الكود: ${session.getCode()}"
    }

    private fun refreshLiveStats() {
        runCatching {
            if (!::db.isInitialized) return
            val accCount = db.getAllAccounts().size
            val grpCount = db.getAllGroups().size
            val runningCount = db.getAllCampaigns().count { it.status == "running" }
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            val batOk = pm?.isIgnoringBatteryOptimizations(packageName) == true
            val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            } else true

            tvLiveSummary?.text =
                "الحسابات المحفوظة: $accCount | المجموعات: $grpCount | الحملات الجارية: $runningCount\n" +
                    "الإشعارات: ${if (notifOk) "مفعّلة ✅" else "غير مفعّلة ⚠️"} | البطارية: ${if (batOk) "مستثناة ✅" else "غير مستثناة ⚠️"}"
        }
    }

    private fun requestInitialPermissionsOnce() {
        runCatching {
            val prefs = getSharedPreferences("autofb_first_run_perms", Context.MODE_PRIVATE)
            if (prefs.getBoolean("asked_v1", false)) return
            prefs.edit().putBoolean("asked_v1", true).apply()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
                if (!granted) {
                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    return
                }
            }
            promptBatteryIfNeededFirstTime()
        }
    }

    private fun promptBatteryIfNeededFirstTime() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                AlertDialog.Builder(this)
                    .setTitle("⚡ استثناء تحسين البطارية")
                    .setMessage("لضمان عدم إيقاف النشر في الخلفية والإشعار الحي، يُفضّل استثناء التطبيق من تحسين البطارية الآن.")
                    .setPositiveButton("تفعيل الآن") { _, _ ->
                        runCatching {
                            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = Uri.parse("package:$packageName")
                            })
                        }
                    }
                    .setNegativeButton("لاحقاً", null)
                    .show()
            }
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

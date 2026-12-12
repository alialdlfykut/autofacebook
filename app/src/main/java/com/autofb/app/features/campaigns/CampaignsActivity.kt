package com.autofb.app.features.campaigns

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.autofb.app.R
import com.autofb.app.core.service.PublishForegroundService
import com.autofb.app.core.storage.CampaignItem
import com.autofb.app.core.storage.LocalDbHelper
import com.autofb.app.core.storage.SessionManager
import com.autofb.app.ui.splash.SplashActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

class CampaignsActivity : AppCompatActivity() {

    private lateinit var db: LocalDbHelper
    private lateinit var llCampaignsContainer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            if (!SessionManager.isVerifiedInMemory) {
                startActivity(Intent(this, SplashActivity::class.java))
                finish()
                return
            }

            setContentView(R.layout.activity_campaigns)
            db = LocalDbHelper.getInstance(this)
            llCampaignsContainer = findViewById(R.id.llCampaignsContainer)

            findViewById<MaterialButton>(R.id.btnEmergencyStop).setOnClickListener {
                val stopIntent = Intent(this, PublishForegroundService::class.java).apply {
                    action = PublishForegroundService.ACTION_STOP
                }
                startService(stopIntent)
                Toast.makeText(this, "🛑 تم إرسال أمر الإيقاف الفوري", Toast.LENGTH_SHORT).show()
                llCampaignsContainer.postDelayed({ renderCampaigns() }, 600)
            }

            renderCampaigns()
        } catch (t: Throwable) {
            showCrashDetails("خطأ أثناء فتح قسم الحملات (CampaignsActivity)", t)
        }
    }

    override fun onResume() {
        super.onResume()
        try {
            if (!SessionManager.isVerifiedInMemory) {
                startActivity(Intent(this, SplashActivity::class.java))
                finish()
                return
            }
            if (!::db.isInitialized) db = LocalDbHelper.getInstance(this)
            renderCampaigns()
        } catch (t: Throwable) {
            showCrashDetails("خطأ أثناء تحديث قائمة الحملات", t)
        }
    }

    private fun renderCampaigns() {
        llCampaignsContainer.removeAllViews()
        val campaigns = db.getAllCampaigns()

        if (campaigns.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "لا توجد حملات مسجلة حتى الآن."
                textSize = 15f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                gravity = Gravity.CENTER
                setPadding(24, 60, 24, 24)
            }
            llCampaignsContainer.addView(emptyTv)
            return
        }

        for (camp in campaigns) {
            llCampaignsContainer.addView(buildCampaignCard(camp))
        }
    }

    private fun buildCampaignCard(camp: CampaignItem): MaterialCardView {
        val card = MaterialCardView(this).apply {
            radius = 32f
            cardElevation = 3f
            setCardBackgroundColor(ContextCompat.getColor(context, R.color.card_bg))
            strokeColor = ContextCompat.getColor(context, R.color.card_stroke)
            strokeWidth = 2
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 16 }
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 20, 24, 20)
        }

        val statusBadge = when (camp.status) {
            "running" -> "🟢 جارية الآن"
            "completed" -> "✅ مكتملة"
            "stopped" -> "🛑 متوقفة"
            else -> camp.status
        }

        val tvTitle = TextView(this).apply {
            text = "${camp.title}  —  $statusBadge"
            textSize = 16f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setTypeface(null, android.graphics.Typeface.BOLD)
        }

        val tvStats = TextView(this).apply {
            text = "نجاح: ${camp.successCount}  |  فشل: ${camp.failCount}  |  الفاصل: ${camp.intervalSeconds} ثانية"
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, 8, 0, 12)
        }

        val btnLogs = MaterialButton(this).apply {
            text = "📄 عرض سجل النشر التفصيلي"
            setBackgroundColor(ContextCompat.getColor(context, R.color.brand_primary))
            setTextColor(ContextCompat.getColor(context, R.color.white))
            setOnClickListener {
                startActivity(
                    Intent(this@CampaignsActivity, CampaignDetailsActivity::class.java).apply {
                        putExtra("campaign_id", camp.id)
                        putExtra("campaign_title", camp.title)
                    }
                )
            }
        }

        col.addView(tvTitle)
        col.addView(tvStats)
        col.addView(btnLogs)
        card.addView(col)
        return card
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

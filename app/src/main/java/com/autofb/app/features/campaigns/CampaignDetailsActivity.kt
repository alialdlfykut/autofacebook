package com.autofb.app.features.campaigns

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.autofb.app.R
import com.autofb.app.core.service.PublishForegroundService
import com.autofb.app.core.storage.LocalDbHelper
import com.autofb.app.features.accounts.FbBrowserActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

class CampaignDetailsActivity : AppCompatActivity() {

    private lateinit var db: LocalDbHelper
    private lateinit var listContainer: LinearLayout
    private lateinit var tvHeader: TextView
    private var campaignId: Long = -1L
    private val handler = Handler(Looper.getMainLooper())
    private val refreshRunnable = object : Runnable {
        override fun run() {
            renderDetails()
            handler.postDelayed(this, 5000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = LocalDbHelper(this)
        campaignId = intent.getLongExtra("campaign_id", -1L)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(context, R.color.bg_screen))
            setPadding(32, 32, 32, 32)
        }

        tvHeader = TextView(this).apply {
            textSize = 18f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setPadding(0, 0, 0, 20)
        }
        root.addView(tvHeader)

        val actionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, 20)
        }

        val btnRetryFailed = MaterialButton(this).apply {
            text = "🔄 إعادة الفاشلة"
            setOnClickListener {
                val count = db.retryFailedTasks(campaignId)
                val camp = db.getCampaignById(campaignId)
                if (count > 0 && camp != null && camp.postText.isNotBlank()) {
                    val svc = Intent(this@CampaignDetailsActivity, PublishForegroundService::class.java).apply {
                        action = PublishForegroundService.ACTION_START
                        putExtra(PublishForegroundService.EXTRA_CAMPAIGN_ID, camp.id)
                        putExtra(PublishForegroundService.EXTRA_POST_TEXT, camp.postText)
                        putExtra(PublishForegroundService.EXTRA_INTERVAL_SEC, camp.intervalSeconds)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc) else startService(svc)
                    Toast.makeText(context, "🔄 تمت إعادة جدولة $count مهمة فاشلة.", Toast.LENGTH_SHORT).show()
                    renderDetails()
                } else {
                    Toast.makeText(context, "لا توجد مهام فاشلة لإعادتها.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val btnCopyReport = MaterialButton(this).apply {
            text = "📋 نسخ التقرير"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = 16 }
            setOnClickListener { copyReportToClipboard() }
        }

        actionsRow.addView(btnRetryFailed)
        actionsRow.addView(btnCopyReport)
        root.addView(actionsRow)

        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(this).apply { addView(listContainer) }
        root.addView(scroll)

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        renderDetails()
        handler.postDelayed(refreshRunnable, 5000L)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refreshRunnable)
    }

    private fun renderDetails() {
        val camp = db.getCampaignById(campaignId)
        if (camp == null) {
            finish()
            return
        }
        tvHeader.text = "📋 ${camp.title}\nالإجمالي: ${camp.successCount + camp.failCount} | نجح: ${camp.successCount} ✅ | فشل: ${camp.failCount} ❌"

        val tasks = db.getLogsForCampaign(campaignId)
        listContainer.removeAllViews()

        if (tasks.isEmpty()) {
            listContainer.addView(TextView(this).apply {
                text = "لا توجد تفاصيل مهام."
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            })
            return
        }

        for (t in tasks) {
            val card = MaterialCardView(this).apply {
                radius = 28f
                cardElevation = 2f
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.card_bg))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 18 }
            }

            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(30, 24, 30, 24)
            }

            val status = t.optString("status")
            val statusIcon = when (status) {
                "success" -> "✅ نجح"
                "failed" -> "❌ فشل"
                else -> "⏳ قيد الانتظار"
            }

            val tvName = TextView(this).apply {
                text = "${t.optString("group_name")}  [$statusIcon]"
                textSize = 15f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            }

            val msg = t.optString("message")
            val reasonText = if (msg.isNotBlank()) "السبب/الحالة: $msg" else "بانتظار التنفيذ..."
            val tvNote = TextView(this).apply {
                text = reasonText
                textSize = 13f
                setTextColor(
                    if (status == "failed") ContextCompat.getColor(context, R.color.danger)
                    else ContextCompat.getColor(context, R.color.text_secondary)
                )
                setPadding(0, 8, 0, 12)
            }

            val btnsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            val btnOpenGroup = MaterialButton(this).apply {
                text = "🔗 رابط المجموعة"
                setOnClickListener {
                    val g = db.getAllGroups().firstOrNull { it.name == t.optString("group_name") }
                    if (g != null) openInSessionBrowser(g.url.replace("m.facebook.com", "www.facebook.com"))
                    else Toast.makeText(context, "رابط الكروب غير محفوظ", Toast.LENGTH_SHORT).show()
                }
            }
            btnsRow.addView(btnOpenGroup)


            box.addView(tvName)
            box.addView(tvNote)
            box.addView(btnsRow)
            card.addView(box)
            listContainer.addView(card)
        }
    }

    private fun openInSessionBrowser(url: String) {
        val i = Intent(this, FbBrowserActivity::class.java).apply {
            putExtra("target_url", url)
        }
        startActivity(i)
    }

    private fun copyReportToClipboard() {
        val camp = db.getCampaignById(campaignId) ?: return
        val tasks = db.getLogsForCampaign(campaignId)
        val sb = StringBuilder()
        sb.append("تقرير الحملة: ${camp.title}\n")
        sb.append("الإجمالي: ${camp.successCount + camp.failCount} | نجح: ${camp.successCount} | فشل: ${camp.failCount}\n\n")
        for (t in tasks) {
            sb.append("• ${t.optString("group_name")} [${t.optString("status")}]\n")
            sb.append("  الحساب: ${t.optString("account_name")} | الهوية: ${t.optString("identity_name")}\n")
            sb.append("  الملاحظة: ${t.optString("message")}\n")
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Campaign Report", sb.toString()))
        Toast.makeText(this, "📋 تم نسخ التقرير بالكامل.", Toast.LENGTH_SHORT).show()
    }
}

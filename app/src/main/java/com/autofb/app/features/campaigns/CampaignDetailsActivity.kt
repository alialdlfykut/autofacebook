package com.autofb.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject

class CampaignDetailsActivity : AppCompatActivity() {

    private lateinit var db: LocalDbHelper
    private var campaignId: Int = -1
    private lateinit var tvHeaderTitle: TextView
    private lateinit var tvHeaderCounts: TextView
    private lateinit var containerQueue: LinearLayout
    private lateinit var containerHistory: LinearLayout
    private lateinit var tvQueueTitle: TextView
    private lateinit var tvHistoryTitle: TextView
    private var tvLiveBanner: TextView? = null

    private val handler = Handler(Looper.getMainLooper())
    private var isVisible = false

    private val ticker = object : Runnable {
        override fun run() {
            if (!isVisible) return
            renderDetails()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_campaign_details)

        db = LocalDbHelper(this)
        campaignId = intent.getIntExtra("campaign_id", -1)

        tvHeaderTitle = findViewById(R.id.tvDetailsTitle)
        tvHeaderCounts = findViewById(R.id.tvDetailsCounts)
        containerQueue = findViewById(R.id.containerQueueItems)
        containerHistory = findViewById(R.id.containerHistoryItems)
        tvQueueTitle = findViewById(R.id.tvQueueSectionTitle)
        tvHistoryTitle = findViewById(R.id.tvHistorySectionTitle)

        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }

        // إنشاء شريط العداد التنازلي الحي أعلى قائمة الطابور
        val parentLayout = containerQueue.parent as? LinearLayout
        val idx = parentLayout?.indexOfChild(tvQueueTitle) ?: -1
        if (parentLayout != null && idx >= 0) {
            val banner = TextView(this).apply {
                textSize = 13.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }
            parentLayout.addView(banner, idx)
            tvLiveBanner = banner
        }

        findViewById<Button>(R.id.btnToggleCampaign).setOnClickListener {
            val c = db.getAllCampaigns().find { it.id == campaignId } ?: return@setOnClickListener
            if (c.status == "running") {
                val i = Intent(this, PublishForegroundService::class.java).apply {
                    action = PublishForegroundService.ACTION_STOP_CAMPAIGN
                    putExtra("campaign_id", c.id)
                }
                startService(i)
                Toast.makeText(this, "تم إيقاف الحملة مؤقتاً", Toast.LENGTH_SHORT).show()
            } else {
                db.updateCampaignStatus(c.id, "running")
                val i = Intent(this, PublishForegroundService::class.java).apply {
                    action = PublishForegroundService.ACTION_START_CAMPAIGN
                    putExtra("campaign_id", c.id)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
                Toast.makeText(this, "تم تشغيل الحملة", Toast.LENGTH_SHORT).show()
            }
            handler.postDelayed({ renderDetails() }, 250)
        }

        findViewById<Button>(R.id.btnEditPosts).setOnClickListener {
            showEditRemainingPostsDialog()
        }

        findViewById<Button>(R.id.btnCopyReport).setOnClickListener {
            copyReportToClipboard(onlySuccess = false)
        }

        findViewById<Button>(R.id.btnExportSuccess).setOnClickListener {
            copyReportToClipboard(onlySuccess = true)
        }
    }

    override fun onResume() {
        super.onResume()
        isVisible = true
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    override fun onPause() {
        isVisible = false
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    private fun renderDetails() {
        val c = db.getAllCampaigns().find { it.id == campaignId }
        if (c == null) {
            finish()
            return
        }

        val extra = try { JSONObject(c.extraJson) } catch (_: Exception) { JSONObject() }
        val queue = extra.optJSONArray("queue") ?: JSONArray()
        val history = extra.optJSONArray("history") ?: JSONArray()

        val total = c.sentCount + c.failedCount + queue.length()
        tvHeaderTitle.text = "📋 ${c.title}"
        tvHeaderCounts.text = "الإجمالي: $total  |  نجح: ${c.sentCount} ✅  |  فشل: ${c.failedCount} ❌  |  المتبقي: ${queue.length()} ⏳"

        // تحديث شريط العداد التنازلي الحي بالثواني
        val banner = tvLiveBanner
        if (banner != null) {
            if (c.status == "running") {
                banner.visibility = View.VISIBLE
                val nextPostAtMs = extra.optLong("next_post_at_ms", 0L)
                val chosenWaitSec = extra.optInt("chosen_wait_sec", 0)
                val actionLabel = extra.optString("current_action_label", "")
                val now = System.currentTimeMillis()

                if (nextPostAtMs > now) {
                    val remSec = ((nextPostAtMs - now) / 1000L).toInt().coerceAtLeast(1)
                    val mm = remSec / 60
                    val ss = remSec % 60
                    val chosenInfo = if (chosenWaitSec > 0) " — اختير عشوائياً ($chosenWaitSec ث)" else ""
                    banner.text = "⏳ المنشور التالي بعد: ${String.format("%02d:%02d", mm, ss)} ($remSec ثانية)$chosenInfo"
                    banner.setTextColor(Color.parseColor("#92400E"))
                    banner.setBackgroundColor(Color.parseColor("#FEF3C7"))
                } else if (actionLabel.isNotBlank()) {
                    banner.text = actionLabel
                    banner.setTextColor(Color.parseColor("#065F46"))
                    banner.setBackgroundColor(Color.parseColor("#D1FAE5"))
                } else {
                    banner.text = "⚡ جاري تجهيز المنشور التالي..."
                    banner.setTextColor(Color.parseColor("#1E40AF"))
                    banner.setBackgroundColor(Color.parseColor("#DBEAFE"))
                }
            } else {
                banner.visibility = View.GONE
            }
        }

        // عرض الطابور المتبقي
        tvQueueTitle.text = "⏳ الكروبات المتبقية في الطابور (${queue.length()}):"
        containerQueue.removeAllViews()
        for (i in 0 until queue.length()) {
            val item = queue.optJSONObject(i) ?: continue
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setBackgroundResource(R.drawable.bg_card_rounded)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }

            val btnRemove = Button(this).apply {
                text = "🗑️ حذف"
                setTextColor(Color.WHITE)
                textSize = 12f
                setBackgroundResource(R.drawable.bg_btn_red)
                layoutParams = LinearLayout.LayoutParams(dp(74), dp(36)).apply { marginEnd = dp(10) }
                setOnClickListener {
                    removeQueueItemAt(i)
                }
            }

            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val tvName = TextView(this).apply {
                text = "${i + 1}. ${item.optString("target_name", "")}"
                textSize = 13.5f
                setTextColor(Color.parseColor("#111827"))
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val tvAcc = TextView(this).apply {
                text = "بواسطة: ${item.optString("account_name", "")} (${item.optString("identity_label", "")})"
                textSize = 11.5f
                setTextColor(Color.parseColor("#6B7280"))
            }

            infoCol.addView(tvName)
            infoCol.addView(tvAcc)
            row.addView(btnRemove)
            row.addView(infoCol)
            containerQueue.addView(row)
        }

        // عرض سجل النشر المنفذ
        tvHistoryTitle.text = "📄 سجل النشر المنفّذ (${history.length()}):"
        containerHistory.removeAllViews()
        for (i in history.length() - 1 downTo 0) {
            val h = history.optJSONObject(i) ?: continue
            val ok = h.optBoolean("success", false)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_card_rounded)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }

            val statusTag = if (ok) "[✅ تم النشر]" else "[❌ فشل/توقف]"
            val tvTitle = TextView(this).apply {
                text = "${h.optString("target_name", "")}  $statusTag"
                textSize = 13.5f
                setTextColor(if (ok) Color.parseColor("#065F46") else Color.parseColor("#991B1B"))
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val tvSub = TextView(this).apply {
                text = "الحساب: ${h.optString("account_name", "")} (${h.optString("identity_label", "")})\nالتفاصيل: ${h.optString("detail", "")}"
                textSize = 12f
                setTextColor(Color.parseColor("#374151"))
            }
            card.addView(tvTitle)
            card.addView(tvSub)
            containerHistory.addView(card)
        }
    }

    private fun removeQueueItemAt(index: Int) {
        val c = db.getAllCampaigns().find { it.id == campaignId } ?: return
        val extra = JSONObject(c.extraJson)
        val queue = extra.optJSONArray("queue") ?: return
        if (index in 0 until queue.length()) {
            queue.remove(index)
            extra.put("queue", queue)
            db.updateCampaignProgress(c.id, c.status, c.sentCount, c.failedCount, extra.toString())
            renderDetails()
        }
    }

    private fun showEditRemainingPostsDialog() {
        val c = db.getAllCampaigns().find { it.id == campaignId } ?: return
        val extra = JSONObject(c.extraJson)
        val queue = extra.optJSONArray("queue") ?: JSONArray()
        if (queue.length() == 0) {
            Toast.makeText(this, "لا توجد منشورات متبقية للتعديل", Toast.LENGTH_SHORT).show()
            return
        }

        val currentText = queue.optJSONObject(0)?.optString("post_text", "") ?: ""
        val et = EditText(this).apply {
            setText(currentText)
            minLines = 4
        }

        AlertDialog.Builder(this)
            .setTitle("تعديل نص المنشورات المتبقية")
            .setView(et)
            .setPositiveButton("حفظ التعديل") { _, _ ->
                val newText = et.text.toString().trim()
                for (i in 0 until queue.length()) {
                    queue.optJSONObject(i)?.put("post_text", newText)
                }
                extra.put("queue", queue)
                db.updateCampaignProgress(c.id, c.status, c.sentCount, c.failedCount, extra.toString())
                Toast.makeText(this, "✅ تم تحديث النص لجميع المنشورات المتبقية", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun copyReportToClipboard(onlySuccess: Boolean) {
        val c = db.getAllCampaigns().find { it.id == campaignId } ?: return
        val extra = JSONObject(c.extraJson)
        val history = extra.optJSONArray("history") ?: JSONArray()
        val sb = StringBuilder()
        sb.append("📊 تقرير ${c.title}\n\n")
        for (i in 0 until history.length()) {
            val h = history.optJSONObject(i) ?: continue
            val ok = h.optBoolean("success", false)
            if (onlySuccess && !ok) continue
            sb.append("${if (ok) "✅" else "❌"} ${h.optString("target_name", "")} - ${h.optString("detail", "")}\n")
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("CampaignReport", sb.toString()))
        Toast.makeText(this, "تم نسخ التقرير إلى الحافظة", Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

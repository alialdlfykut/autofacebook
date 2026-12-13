package com.autofb.app

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject

class CampaignsActivity : AppCompatActivity() {

    private lateinit var db: LocalDbHelper
    private lateinit var containerCampaigns: LinearLayout
    private lateinit var tvEmpty: TextView
    private val refreshHandler = Handler(Looper.getMainLooper())
    private var isVisible = false

    private val tickerRunnable = object : Runnable {
        override fun run() {
            if (!isVisible) return
            renderCampaigns()
            refreshHandler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_campaigns)

        db = LocalDbHelper(this)
        containerCampaigns = findViewById(R.id.containerCampaigns)
        tvEmpty = findViewById(R.id.tvEmptyCampaigns)

        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }

        findViewById<Button>(R.id.btnEmergencyStopAll).setOnClickListener {
            val stopIntent = Intent(this, PublishForegroundService::class.java).apply {
                action = PublishForegroundService.ACTION_EMERGENCY_STOP_ALL
            }
            startService(stopIntent)
            Toast.makeText(this, "🚨 تم إيقاف جميع الحملات فوراً", Toast.LENGTH_SHORT).show()
            refreshHandler.postDelayed({ renderCampaigns() }, 300)
        }
    }

    override fun onResume() {
        super.onResume()
        isVisible = true
        refreshHandler.removeCallbacks(tickerRunnable)
        refreshHandler.post(tickerRunnable)
    }

    override fun onPause() {
        isVisible = false
        refreshHandler.removeCallbacks(tickerRunnable)
        super.onPause()
    }

    private fun renderCampaigns() {
        containerCampaigns.removeAllViews()
        val campaigns = db.getAllCampaigns()
        if (campaigns.isEmpty()) {
            tvEmpty.visibility = View.VISIBLE
            return
        }
        tvEmpty.visibility = View.GONE

        for (c in campaigns) {
            val extra = try { JSONObject(c.extraJson) } catch (_: Exception) { JSONObject() }
            val queue = extra.optJSONArray("queue") ?: JSONArray()
            val remaining = queue.length()

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_card_rounded)
                setPadding(dp(14), dp(14), dp(14), dp(14))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(12) }
            }

            val statusLabel = when (c.status) {
                "running" -> "🟢 قيد التشغيل"
                "paused" -> "⏸️ متوقفة مؤقتاً"
                "completed" -> "✅ مكتملة"
                else -> c.status
            }

            val tvHeader = TextView(this).apply {
                text = "${c.title} — $statusLabel"
                textSize = 15f
                setTextColor(Color.parseColor("#111827"))
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            card.addView(tvHeader)

            val minD = c.delayMinSec / 60
            val maxD = c.delayMaxSec / 60
            val intervalText = if (c.delayMinSec < 60) {
                "الفاصل: ${c.delayMinSec}-${c.delayMaxSec} ث"
            } else {
                "الفاصل: $minD-$maxD د"
            }

            val tvStats = TextView(this).apply {
                text = "نجاح: ${c.sentCount} ✅  |  فشل: ${c.failedCount} ❌  |  المتبقي بالطابور: $remaining  |  $intervalText"
                textSize = 12.5f
                setTextColor(Color.parseColor("#374151"))
                setPadding(0, dp(4), 0, dp(6))
            }
            card.addView(tvStats)

            // شريط العداد التنازلي الحي بالثواني أو الحالة المباشرة للنشر
            if (c.status == "running") {
                val nextPostAtMs = extra.optLong("next_post_at_ms", 0L)
                val chosenWaitSec = extra.optInt("chosen_wait_sec", 0)
                val actionLabel = extra.optString("current_action_label", "")
                val now = System.currentTimeMillis()

                val tvLiveCountdown = TextView(this).apply {
                    textSize = 13f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }

                    if (nextPostAtMs > now) {
                        val remSec = ((nextPostAtMs - now) / 1000L).toInt().coerceAtLeast(1)
                        val mm = remSec / 60
                        val ss = remSec % 60
                        val chosenTxt = if (chosenWaitSec > 0) " (اختير عشوائياً: ${chosenWaitSec} ث)" else ""
                        text = "⏳ المنشور التالي بعد: ${String.format("%02d:%02d", mm, ss)} ($remSec ثانية)$chosenTxt"
                        setTextColor(Color.parseColor("#92400E"))
                        setBackgroundColor(Color.parseColor("#FEF3C7"))
                    } else if (actionLabel.isNotBlank()) {
                        text = actionLabel
                        setTextColor(Color.parseColor("#065F46"))
                        setBackgroundColor(Color.parseColor("#D1FAE5"))
                    } else {
                        text = "⚡ جاري تحضير المنشور التالي..."
                        setTextColor(Color.parseColor("#1E40AF"))
                        setBackgroundColor(Color.parseColor("#DBEAFE"))
                    }
                }
                card.addView(tvLiveCountdown)
            }

            // صف الأزرار الأول: تشغيل/إيقاف + حذف
            val row1 = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            }

            val btnToggle = Button(this).apply {
                text = if (c.status == "running") "⏹️ إيقاف" else "▶️ استئناف المتبقي"
                setTextColor(Color.WHITE)
                textSize = 12.5f
                setBackgroundResource(if (c.status == "running") R.drawable.bg_btn_red else R.drawable.bg_btn_green)
                layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(6) }
                setOnClickListener {
                    if (c.status == "running") {
                        val i = Intent(this@CampaignsActivity, PublishForegroundService::class.java).apply {
                            action = PublishForegroundService.ACTION_STOP_CAMPAIGN
                            putExtra("campaign_id", c.id)
                        }
                        startService(i)
                    } else {
                        if (remaining == 0) {
                            Toast.makeText(this@CampaignsActivity, "لا توجد منشورات متبقية في الطابور", Toast.LENGTH_SHORT).show()
                            return@setOnClickListener
                        }
                        db.updateCampaignStatus(c.id, "running")
                        val i = Intent(this@CampaignsActivity, PublishForegroundService::class.java).apply {
                            action = PublishForegroundService.ACTION_START_CAMPAIGN
                            putExtra("campaign_id", c.id)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
                    }
                    refreshHandler.postDelayed({ renderCampaigns() }, 250)
                }
            }

            val btnDelete = Button(this).apply {
                text = "🗑️ حذف"
                setTextColor(Color.WHITE)
                textSize = 12.5f
                setBackgroundResource(R.drawable.bg_btn_red)
                layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
                setOnClickListener {
                    AlertDialog.Builder(this@CampaignsActivity)
                        .setTitle("حذف الحملة")
                        .setMessage("هل تريد حذف هذه الحملة نهائياً؟")
                        .setPositiveButton("حذف") { _, _ ->
                            if (c.status == "running") {
                                val i = Intent(this@CampaignsActivity, PublishForegroundService::class.java).apply {
                                    action = PublishForegroundService.ACTION_STOP_CAMPAIGN
                                    putExtra("campaign_id", c.id)
                                }
                                startService(i)
                            }
                            db.deleteCampaign(c.id)
                            renderCampaigns()
                        }
                        .setNegativeButton("إلغاء", null)
                        .show()
                }
            }

            row1.addView(btnToggle)
            row1.addView(btnDelete)
            card.addView(row1)

            // زر التفاصيل والطابور
            val btnDetails = Button(this).apply {
                text = "📋 تفاصيل الحملة والكروبات المتبقية ($remaining متبقي)"
                setTextColor(Color.WHITE)
                textSize = 13f
                setBackgroundResource(R.drawable.bg_btn_blue)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(42)
                )
                setOnClickListener {
                    val intent = Intent(this@CampaignsActivity, CampaignDetailsActivity::class.java)
                    intent.putExtra("campaign_id", c.id)
                    startActivity(intent)
                }
            }
            card.addView(btnDetails)

            containerCampaigns.addView(card)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

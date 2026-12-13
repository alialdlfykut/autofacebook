package com.autofb.app.features.campaigns

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.autofb.app.R
import com.autofb.app.core.service.PublishForegroundService
import com.autofb.app.core.storage.LocalDbHelper
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

class CampaignsActivity : AppCompatActivity() {

    private lateinit var db: LocalDbHelper
    private lateinit var container: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private val refreshRunnable = object : Runnable {
        override fun run() {
            renderCampaigns()
            handler.postDelayed(this, 5000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_campaigns)

        db = LocalDbHelper(this)
        container = findViewById(R.id.llCampaignsContainer)

        findViewById<MaterialButton>(R.id.btnEmergencyStop).setOnClickListener {
            db.pauseAllCampaigns()
            val stopIntent = Intent(this, PublishForegroundService::class.java).apply {
                action = PublishForegroundService.ACTION_STOP
            }
            startService(stopIntent)
            Toast.makeText(this, "🚨 تم إيقاف جميع الحملات فوراً.", Toast.LENGTH_LONG).show()
            renderCampaigns()
        }
    }

    override fun onResume() {
        super.onResume()
        renderCampaigns()
        handler.postDelayed(refreshRunnable, 5000L)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refreshRunnable)
    }

    private fun renderCampaigns() {
        val list = db.getAllCampaigns()
        container.removeAllViews()

        if (list.isEmpty()) {
            val empty = TextView(this).apply {
                text = "لا توجد حملات بعد."
                gravity = Gravity.CENTER
                setPadding(0, 60, 0, 0)
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            }
            container.addView(empty)
            return
        }

        for (c in list) {
            val card = MaterialCardView(this).apply {
                radius = 36f
                cardElevation = 3f
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.card_bg))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 20 }
                setOnClickListener {
                    startActivity(Intent(this@CampaignsActivity, CampaignDetailsActivity::class.java).apply {
                        putExtra("campaign_id", c.id)
                    })
                }
            }

            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(36, 30, 36, 30)
            }

            val badge = when (c.status) {
                "running" -> "🟢 نشطة"
                "paused" -> "⏸ متوقفة مؤقتاً"
                "completed" -> "✅ مكتملة"
                else -> "🔴 متوقفة"
            }

            val tvTitle = TextView(this).apply {
                text = "${c.title}  [$badge]"
                textSize = 16f
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val tvStats = TextView(this).apply {
                text = "الإجمالي: ${c.successCount + c.failCount} | نجح: ${c.successCount} ✅ | فشل: ${c.failCount} ❌"
                textSize = 13f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, 8, 0, 16)
            }

            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

            val btnDetails = MaterialButton(this).apply {
                text = "📋 التفاصيل"
                setOnClickListener {
                    startActivity(Intent(this@CampaignsActivity, CampaignDetailsActivity::class.java).apply {
                        putExtra("campaign_id", c.id)
                    })
                }
            }
            row.addView(btnDetails)

            if (c.status == "running") {
                val btnPause = MaterialButton(this).apply {
                    text = "⏸ إيقاف"
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = 12 }
                    setOnClickListener {
                        db.updateCampaignStatus(c.id, "paused")
                        startService(Intent(this@CampaignsActivity, PublishForegroundService::class.java).apply {
                            action = PublishForegroundService.ACTION_STOP
                        })
                        renderCampaigns()
                    }
                }
                row.addView(btnPause)
            } else if (c.status == "paused") {
                val btnResume = MaterialButton(this).apply {
                    text = "▶️ استئناف"
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = 12 }
                    setOnClickListener {
                        db.updateCampaignStatus(c.id, "running")
                        val svc = Intent(this@CampaignsActivity, PublishForegroundService::class.java).apply {
                            action = PublishForegroundService.ACTION_START
                            putExtra(PublishForegroundService.EXTRA_CAMPAIGN_ID, c.id)
                            putExtra(PublishForegroundService.EXTRA_POST_TEXT, c.postText)
                            putExtra(PublishForegroundService.EXTRA_INTERVAL_SEC, c.intervalSeconds)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc) else startService(svc)
                        renderCampaigns()
                    }
                }
                row.addView(btnResume)
            }

            val btnDelete = MaterialButton(this).apply {
                text = "🗑"
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = 12 }
                setOnClickListener {
                    db.deleteCampaign(c.id)
                    renderCampaigns()
                }
            }
            row.addView(btnDelete)

            box.addView(tvTitle)
            box.addView(tvStats)
            box.addView(row)
            card.addView(box)
            container.addView(card)
        }
    }
}

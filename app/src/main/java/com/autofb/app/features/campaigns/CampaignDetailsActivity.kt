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
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.autofb.app.R
import com.autofb.app.core.service.PublishForegroundService
import com.autofb.app.core.storage.LocalDbHelper
import com.autofb.app.features.accounts.FbBrowserActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import org.json.JSONArray

class CampaignDetailsActivity : AppCompatActivity() {

    private lateinit var db: LocalDbHelper
    private lateinit var listContainer: LinearLayout
    private lateinit var tvHeader: TextView
    private var campaignId: Long = -1L
    private val handler = Handler(Looper.getMainLooper())
    private val refreshRunnable = object : Runnable {
        override fun run() {
            renderDetails()
            handler.postDelayed(this, 4000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = LocalDbHelper.getInstance(this)
        campaignId = intent.getLongExtra("campaign_id", -1L)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(context, R.color.bg_screen))
            setPadding(28, 28, 28, 28)
        }

        tvHeader = TextView(this).apply {
            textSize = 17f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setPadding(0, 0, 0, 16)
        }
        root.addView(tvHeader)

        val actionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, 16)
        }

        val btnResumeOrRestart = MaterialButton(this).apply {
            text = "▶️ تشغيل / استئناف"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 10
            }
            setOnClickListener {
                val camp = db.getAllCampaigns().find { it.id == campaignId }
                if (camp != null) {
                    db.updateCampaignProgress(camp.id, "running", camp.successCount, camp.failCount)
                    val svc = Intent(this@CampaignDetailsActivity, PublishForegroundService::class.java).apply {
                        action = PublishForegroundService.ACTION_START
                        putExtra(PublishForegroundService.EXTRA_CAMPAIGN_ID, camp.id)
                        putExtra(PublishForegroundService.EXTRA_POST_TEXT, camp.postText)
                        putExtra(PublishForegroundService.EXTRA_INTERVAL_SEC, camp.intervalSeconds)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        ContextCompat.startForegroundService(this@CampaignDetailsActivity, svc)
                    } else {
                        startService(svc)
                    }
                    Toast.makeText(context, "🚀 تم تشغيل الحملة.", Toast.LENGTH_SHORT).show()
                    renderDetails()
                }
            }
        }

        val btnCopyReport = MaterialButton(this).apply {
            text = "📋 نسخ التقرير"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { copyReportToClipboard() }
        }

        actionsRow.addView(btnResumeOrRestart)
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
        handler.postDelayed(refreshRunnable, 4000L)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refreshRunnable)
    }

    private fun getRemainingTasksJson(): JSONArray {
        val extra = db.getRowExtraObject("campaigns", campaignId)
        return extra.optJSONArray("remaining_tasks") ?: JSONArray()
    }

    private fun removeRemainingTaskById(taskId: String) {
        val current = getRemainingTasksJson()
        val updated = JSONArray()
        for (i in 0 until current.length()) {
            val obj = current.optJSONObject(i) ?: continue
            if (obj.optString("task_id") != taskId) {
                updated.put(obj)
            }
        }
        db.setRowExtraField("campaigns", campaignId, "remaining_tasks", updated)
    }

    private fun renderDetails() {
        val camp = db.getAllCampaigns().find { it.id == campaignId }
        if (camp == null) {
            finish()
            return
        }
        val logs = db.getLogsForCampaign(campaignId)
        val remainingArr = getRemainingTasksJson()
        val total = camp.successCount + camp.failCount + remainingArr.length()

        tvHeader.text =
            "📋 ${camp.title}\n" +
            "الإجمالي: $total | نجح: ${camp.successCount} ✅ | فشل: ${camp.failCount} ❌ | المتبقي: ${remainingArr.length()} ⏳"

        val groupsByName = db.getAllGroups().associateBy { it.name }
        listContainer.removeAllViews()

        // ==================== القسم 1: الكروبات المتبقية في الطابور (قابلة للحذف) ====================
        val tvQueueTitle = TextView(this).apply {
            text = "⏳ الكروبات المتبقية في الطابور (${remainingArr.length()}):"
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.primary))
            setPadding(0, 6, 0, 10)
        }
        listContainer.addView(tvQueueTitle)

        if (remainingArr.length() == 0) {
            listContainer.addView(TextView(this).apply {
                text = "لا توجد كروبات متبقية في انتظار النشر."
                textSize = 13f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(8, 4, 8, 16)
            })
        } else {
            for (i in 0 until remainingArr.length()) {
                val taskObj = remainingArr.optJSONObject(i) ?: continue
                val taskId = taskObj.optString("task_id", "")
                val grpName = taskObj.optString("group_name", "كروب")
                val accName = taskObj.optString("account_name", "")
                val idnLabel = taskObj.optString("identity_label", "")

                val qCard = MaterialCardView(this).apply {
                    radius = 24f
                    cardElevation = 2f
                    setCardBackgroundColor(ContextCompat.getColor(context, R.color.card_bg))
                    strokeColor = ContextCompat.getColor(context, R.color.card_stroke)
                    strokeWidth = 2
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = 12 }
                }

                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(22, 16, 22, 16)
                }

                val infoCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = 10
                    }
                }

                infoCol.addView(TextView(this).apply {
                    text = "${i + 1}. $grpName"
                    textSize = 14.5f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                })

                infoCol.addView(TextView(this).apply {
                    text = "بواسطة: $accName ($idnLabel)"
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                })

                val btnRemoveFromQueue = MaterialButton(this).apply {
                    text = "🗑️ حذف"
                    setBackgroundColor(ContextCompat.getColor(context, R.color.danger))
                    setTextColor(ContextCompat.getColor(context, R.color.white))
                    setOnClickListener {
                        AlertDialog.Builder(this@CampaignDetailsActivity)
                            .setTitle("🗑️ إزالة من طابور الحملة")
                            .setMessage("هل تريد حذف ($grpName) من الكروبات المتبقية في هذه الحملة؟")
                            .setPositiveButton("نعم، احذف") { _, _ ->
                                removeRemainingTaskById(taskId)
                                Toast.makeText(context, "✅ تمت إزالة الكروب من الطابور المتبقي", Toast.LENGTH_SHORT).show()
                                renderDetails()
                            }
                            .setNegativeButton("إلغاء", null)
                            .show()
                    }
                }

                row.addView(infoCol)
                row.addView(btnRemoveFromQueue)
                qCard.addView(row)
                listContainer.addView(qCard)
            }
        }

        // ==================== القسم 2: سجل النشر المنفّذ ====================
        val tvLogsTitle = TextView(this).apply {
            text = "📄 سجل النشر المنفّذ (${logs.size}):"
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setPadding(0, 18, 0, 10)
        }
        listContainer.addView(tvLogsTitle)

        if (logs.isEmpty()) {
            listContainer.addView(TextView(this).apply {
                text = "لا توجد سجلات منفّذة بعد."
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, 12, 0, 24)
            })
            return
        }

        for (log in logs) {
            val accountName = log.optString("account_name", "")
            val identityName = log.optString("identity_name", "")
            val groupName = log.optString("group_name", "كروب")
            val status = log.optString("status", "")
            val message = log.optString("message", "")

            val card = MaterialCardView(this).apply {
                radius = 24f
                cardElevation = 2f
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.card_bg))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 14 }
            }

            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(24, 20, 24, 20)
            }

            val statusIcon = when (status) {
                "success" -> "✅ نجح"
                "failed", "account_stopped", "stopped" -> "❌ فشل/توقف"
                else -> "⏳ قيد التنفيذ"
            }

            val tvName = TextView(this).apply {
                text = "$groupName  [$statusIcon]"
                textSize = 14.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            }

            val whoText = if (identityName.isNotBlank()) "الحساب: $accountName ($identityName)\n" else ""
            val reasonText = "${whoText}التفاصيل: ${message.ifBlank { "بانتظار التنفيذ..." }}"
            val tvNote = TextView(this).apply {
                text = reasonText
                textSize = 13f
                setTextColor(
                    if (status != "success") ContextCompat.getColor(context, R.color.danger)
                    else ContextCompat.getColor(context, R.color.text_secondary)
                )
                setPadding(0, 6, 0, 10)
            }

            box.addView(tvName)
            box.addView(tvNote)

            val matchedGroup = groupsByName[groupName]
            if (matchedGroup != null && matchedGroup.url.isNotBlank()) {
                val btnOpenGroup = MaterialButton(this).apply {
                    text = "🔗 فتح المجموعة بالمتصفح"
                    setOnClickListener {
                        openInSessionBrowser(
                            matchedGroup.url
                                .replace("mbasic.facebook.com", "www.facebook.com")
                                .replace("m.facebook.com", "www.facebook.com")
                        )
                    }
                }
                box.addView(btnOpenGroup)
            }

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
        val camp = db.getAllCampaigns().find { it.id == campaignId } ?: return
        val logs = db.getLogsForCampaign(campaignId)
        val remCount = getRemainingTasksJson().length()
        val total = camp.successCount + camp.failCount + remCount
        val sb = StringBuilder()
        sb.append("تقرير الحملة: ${camp.title}\n")
        sb.append("الإجمالي: $total | نجح: ${camp.successCount} | فشل: ${camp.failCount} | متبقي: $remCount\n\n")
        for (log in logs) {
            val acc = log.optString("account_name", "")
            val idn = log.optString("identity_name", "")
            val grp = log.optString("group_name", "")
            val st = log.optString("status", "")
            val msg = log.optString("message", "")
            sb.append("• $grp [$st]\n")
            if (acc.isNotBlank()) sb.append("  الحساب: $acc ($idn)\n")
            sb.append("  التفاصيل: $msg\n")
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Campaign Report", sb.toString()))
        Toast.makeText(this, "📋 تم نسخ التقرير بالكامل.", Toast.LENGTH_SHORT).show()
    }
}

package com.autofb.app.features.campaigns

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import com.autofb.app.R
import com.autofb.app.core.service.PublishForegroundService
import com.autofb.app.core.storage.CampaignItem
import com.autofb.app.core.storage.LocalDbHelper
import com.autofb.app.core.storage.SessionManager
import com.autofb.app.ui.splash.SplashActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import org.json.JSONArray

class CampaignsActivity : AppCompatActivity() {

    private lateinit var db: LocalDbHelper
    private lateinit var llCampaignsContainer: LinearLayout
    private val refreshHandler = Handler(Looper.getMainLooper())
    private val autoRefreshTask = object : Runnable {
        override fun run() {
            runCatching { renderCampaigns() }
            refreshHandler.postDelayed(this, 5000L)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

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

            findViewById<MaterialButton>(R.id.btnEmergencyStop).apply {
                cornerRadius = dp(14)
                backgroundTintList = ColorStateList.valueOf(Color.parseColor("#DC2626"))
                setTextColor(Color.WHITE)
                setOnClickListener {
                    val stopIntent = Intent(this@CampaignsActivity, PublishForegroundService::class.java).apply {
                        action = PublishForegroundService.ACTION_STOP
                    }
                    startService(stopIntent)
                    Toast.makeText(this@CampaignsActivity, "🛑 تم إرسال أمر الإيقاف الفوري لجميع الحملات", Toast.LENGTH_SHORT).show()
                    llCampaignsContainer.postDelayed({ renderCampaigns() }, 500)
                }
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
            refreshHandler.postDelayed(autoRefreshTask, 5000L)
        } catch (t: Throwable) {
            showCrashDetails("خطأ أثناء تحديث قائمة الحملات", t)
        }
    }

    override fun onPause() {
        super.onPause()
        refreshHandler.removeCallbacks(autoRefreshTask)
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

    private fun getRemainingCount(camp: CampaignItem): Int {
        val extra = db.getRowExtraObject("campaigns", camp.id)
        return extra.optJSONArray("remaining_tasks")?.length() ?: 0
    }

    private fun openCampaignDetails(camp: CampaignItem) {
        startActivity(
            Intent(this@CampaignsActivity, CampaignDetailsActivity::class.java).apply {
                putExtra("campaign_id", camp.id)
                putExtra("campaign_title", camp.title)
            }
        )
    }

    private fun styledButton(
        label: String,
        bgHex: String,
        endMarginDp: Int = 0,
        onClick: () -> Unit
    ): MaterialButton {
        return MaterialButton(this).apply {
            text = label
            textSize = 12.5f
            isAllCaps = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            cornerRadius = dp(14)
            insetTop = 0
            insetBottom = 0
            minHeight = dp(42)
            minimumHeight = dp(42)
            backgroundTintList = ColorStateList.valueOf(Color.parseColor(bgHex))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                if (endMarginDp > 0) marginEnd = dp(endMarginDp)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun buildCampaignCard(camp: CampaignItem): MaterialCardView {
        val card = MaterialCardView(this).apply {
            radius = dp(18).toFloat()
            cardElevation = dp(3).toFloat()
            setCardBackgroundColor(ContextCompat.getColor(context, R.color.card_bg))
            strokeColor = ContextCompat.getColor(context, R.color.card_stroke)
            strokeWidth = 2
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
            setOnClickListener { openCampaignDetails(camp) }
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }

        val statusBadge = when (camp.status) {
            "running" -> "🟢 جارية الآن"
            "paused" -> "⏸️ متوقفة مؤقتاً"
            "completed" -> "✅ مكتملة"
            "stopped" -> "🛑 متوقفة"
            else -> camp.status
        }

        val extra = db.getRowExtraObject("campaigns", camp.id)
        val remainingCount = extra.optJSONArray("remaining_tasks")?.length() ?: 0
        val minMins = ((extra.optInt("interval_min_sec", camp.intervalSeconds)) / 60).coerceAtLeast(1)
        val maxMins = ((extra.optInt("interval_max_sec", camp.intervalSeconds)) / 60).coerceAtLeast(minMins)
        val intervalLabel = if (maxMins > minMins) "$minMins–$maxMins د" else "$minMins د"

        val tvTitle = TextView(this).apply {
            text = "${camp.title}  —  $statusBadge"
            textSize = 16f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setTypeface(null, android.graphics.Typeface.BOLD)
            setOnClickListener { openCampaignDetails(camp) }
        }

        val tvStats = TextView(this).apply {
            text = "نجاح: ${camp.successCount} ✅  |  فشل: ${camp.failCount} ❌  |  المتبقي بالطابور: $remainingCount  |  الفاصل: $intervalLabel"
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(6), 0, dp(12))
            setOnClickListener { openCampaignDetails(camp) }
        }

        val controlRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(8))
        }

        if (camp.status == "running") {
            controlRow1.addView(styledButton("⏸️ إيقاف مؤقت", "#D97706", 8) {
                db.updateCampaignProgress(camp.id, "paused", camp.successCount, camp.failCount)
                val svc = Intent(this@CampaignsActivity, PublishForegroundService::class.java).apply {
                    action = PublishForegroundService.ACTION_PAUSE
                    putExtra(PublishForegroundService.EXTRA_CAMPAIGN_ID, camp.id)
                }
                startService(svc)
                Toast.makeText(this, "⏸️ تم إيقاف الحملة مؤقتاً وحفظ الطابور", Toast.LENGTH_SHORT).show()
                renderCampaigns()
            })
        } else {
            val startLabel = if (camp.status == "paused" && remainingCount > 0) "▶️ استئناف المتبقي" else "▶️ تشغيل الحملة"
            controlRow1.addView(styledButton(startLabel, "#16A34A", 8) {
                if (camp.status != "paused" || remainingCount == 0) {
                    db.setRowExtraField("campaigns", camp.id, "remaining_tasks", JSONArray())
                }
                db.updateCampaignProgress(camp.id, "running", camp.successCount, camp.failCount)
                val svc = Intent(this@CampaignsActivity, PublishForegroundService::class.java).apply {
                    action = PublishForegroundService.ACTION_START
                    putExtra(PublishForegroundService.EXTRA_CAMPAIGN_ID, camp.id)
                    putExtra(PublishForegroundService.EXTRA_POST_TEXT, camp.postText)
                    putExtra(PublishForegroundService.EXTRA_INTERVAL_SEC, camp.intervalSeconds)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ContextCompat.startForegroundService(this@CampaignsActivity, svc)
                } else {
                    startService(svc)
                }
                Toast.makeText(this, "🚀 تم تشغيل الحملة", Toast.LENGTH_SHORT).show()
                renderCampaigns()
            })
        }

        controlRow1.addView(styledButton("🛑 إيقاف", "#DC2626") {
            db.updateCampaignProgress(camp.id, "stopped", camp.successCount, camp.failCount)
            val svc = Intent(this@CampaignsActivity, PublishForegroundService::class.java).apply {
                action = PublishForegroundService.ACTION_STOP
                putExtra(PublishForegroundService.EXTRA_CAMPAIGN_ID, camp.id)
            }
            startService(svc)
            Toast.makeText(this, "🛑 تم إيقاف الحملة نهائياً", Toast.LENGTH_SHORT).show()
            renderCampaigns()
        })

        val controlRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(8))
        }

        controlRow2.addView(styledButton("✏️ تعديل", "#0284C7", 8) {
            showEditCampaignDialog(camp)
        })

        controlRow2.addView(styledButton("🗑️ حذف", "#B91C1C") {
            AlertDialog.Builder(this@CampaignsActivity)
                .setTitle("🗑️ حذف الحملة")
                .setMessage("هل تريد حذف الحملة (${camp.title}) وسجلاتها نهائياً؟")
                .setPositiveButton("نعم، احذف") { _, _ ->
                    if (camp.status == "running") {
                        startService(Intent(this@CampaignsActivity, PublishForegroundService::class.java).apply {
                            action = PublishForegroundService.ACTION_STOP
                            putExtra(PublishForegroundService.EXTRA_CAMPAIGN_ID, camp.id)
                        })
                    }
                    deleteCampaignFromDb(camp.id)
                    Toast.makeText(this, "✅ تم حذف الحملة", Toast.LENGTH_SHORT).show()
                    renderCampaigns()
                }
                .setNegativeButton("إلغاء", null)
                .show()
        })

        val btnLogs = MaterialButton(this).apply {
            text = "📋 تفاصيل الحملة والكروبات المتبقية ($remainingCount متبقي)"
            textSize = 13f
            isAllCaps = false
            cornerRadius = dp(14)
            insetTop = 0
            insetBottom = 0
            minHeight = dp(44)
            minimumHeight = dp(44)
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#1877F2"))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(44)
            )
            setOnClickListener { openCampaignDetails(camp) }
        }

        col.addView(tvTitle)
        col.addView(tvStats)
        col.addView(controlRow1)
        col.addView(controlRow2)
        col.addView(btnLogs)
        card.addView(col)
        return card
    }

    private fun showEditCampaignDialog(camp: CampaignItem) {
        val extra = db.getRowExtraObject("campaigns", camp.id)
        val variantsArr = extra.optJSONArray("variants")
        var isAnonChecked = extra.optBoolean("anonymous_post", false)
        val curMinMins = ((extra.optInt("interval_min_sec", camp.intervalSeconds)) / 60).coerceAtLeast(1)
        val curMaxMins = ((extra.optInt("interval_max_sec", camp.intervalSeconds)) / 60).coerceAtLeast(curMinMins)

        val postsList = mutableListOf<String>()
        if (variantsArr != null && variantsArr.length() > 0) {
            for (i in 0 until variantsArr.length()) {
                postsList.add(variantsArr.optString(i, ""))
            }
        }
        if (postsList.isEmpty()) {
            postsList.add(camp.postText)
        }

        var selectedTabIndex = 0

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(8))
        }

        val etTitle = EditText(this).apply {
            hint = "عنوان الحملة"
            setText(camp.title)
        }

        val intervalRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        }

        val etMinsMin = EditText(this).apply {
            hint = "من (دقيقة)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(curMinMins.toString())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }

        val etMinsMax = EditText(this).apply {
            hint = "إلى (دقيقة)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(curMaxMins.toString())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        intervalRow.addView(etMinsMin)
        intervalRow.addView(etMinsMax)

        val anonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F1F5F9"))
                cornerRadius = dp(12).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        anonRow.addView(TextView(this).apply {
            text = "🕵️ النشر كمجهول الهوية (في المجموعات الداعمة)"
            textSize = 13f
            setTextColor(Color.parseColor("#0F172A"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val swAnon = SwitchCompat(this).apply {
            isChecked = isAnonChecked
            setOnCheckedChangeListener { _, checked -> isAnonChecked = checked }
        }
        anonRow.addView(swAnon)

        val tabsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, dp(10), 0, dp(6))
        }
        val tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        tabsScroll.addView(tabsRow)

        val tvPostLabel = TextView(this).apply {
            textSize = 13.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#1877F2"))
            setPadding(0, dp(4), 0, dp(4))
        }

        val etPost = EditText(this).apply {
            hint = "نص المنشور"
            minLines = 4
            gravity = Gravity.TOP
            setText(postsList[0])
        }

        fun rebuildTabs() {
            tabsRow.removeAllViews()
            tvPostLabel.text = "تعديل محتوى: منشور ${selectedTabIndex + 1} من ${postsList.size}"
            for (idx in postsList.indices) {
                val isSelected = idx == selectedTabIndex
                val tabBtn = MaterialButton(this).apply {
                    text = "منشور ${idx + 1}"
                    textSize = 12f
                    isAllCaps = false
                    cornerRadius = dp(12)
                    insetTop = 0
                    insetBottom = 0
                    minHeight = dp(38)
                    minimumHeight = dp(38)
                    backgroundTintList = ColorStateList.valueOf(
                        if (isSelected) Color.parseColor("#1877F2") else Color.parseColor("#E2E8F0")
                    )
                    setTextColor(if (isSelected) Color.WHITE else Color.parseColor("#1E293B"))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        dp(38)
                    ).apply { marginEnd = dp(8) }
                    setOnClickListener {
                        postsList[selectedTabIndex] = etPost.text.toString()
                        selectedTabIndex = idx
                        etPost.setText(postsList[selectedTabIndex])
                        rebuildTabs()
                    }
                }
                tabsRow.addView(tabBtn)
            }

            val btnAddTab = MaterialButton(this).apply {
                text = "+ منشور"
                textSize = 12f
                isAllCaps = false
                cornerRadius = dp(12)
                insetTop = 0
                insetBottom = 0
                minHeight = dp(38)
                minimumHeight = dp(38)
                backgroundTintList = ColorStateList.valueOf(Color.parseColor("#16A34A"))
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(38)
                )
                setOnClickListener {
                    postsList[selectedTabIndex] = etPost.text.toString()
                    postsList.add("")
                    selectedTabIndex = postsList.lastIndex
                    etPost.setText("")
                    rebuildTabs()
                }
            }
            tabsRow.addView(btnAddTab)
        }

        rebuildTabs()

        box.addView(TextView(this).apply { text = "عنوان الحملة:" })
        box.addView(etTitle)
        box.addView(TextView(this).apply {
            text = "الفاصل الزمني العشوائي بين المنشورات (من - إلى دقيقة):"
            setPadding(0, dp(10), 0, 0)
        })
        box.addView(intervalRow)
        box.addView(anonRow)
        box.addView(TextView(this).apply {
            text = "تبويبات المنشورات (${postsList.size}):"
            setPadding(0, dp(12), 0, 0)
        })
        box.addView(tabsScroll)
        box.addView(tvPostLabel)
        box.addView(etPost)

        val outerScroll = ScrollView(this).apply { addView(box) }

        AlertDialog.Builder(this)
            .setTitle("✏️ تعديل الحملة والمنشورات")
            .setView(outerScroll)
            .setPositiveButton("💾 حفظ التعديلات") { _, _ ->
                postsList[selectedTabIndex] = etPost.text.toString()
                val cleanedPosts = postsList.map { it.trim() }.filter { it.isNotEmpty() }
                val finalPosts = cleanedPosts.ifEmpty { listOf(camp.postText) }

                val newTitle = etTitle.text.toString().trim().ifEmpty { camp.title }
                val rMin = etMinsMin.text.toString().trim().toIntOrNull()?.coerceAtLeast(1) ?: 1
                val rMax = etMinsMax.text.toString().trim().toIntOrNull()?.coerceAtLeast(1) ?: rMin
                val newMinSec = (minOf(rMin, rMax) * 60).coerceAtLeast(15)
                val newMaxSec = (maxOf(rMin, rMax) * 60).coerceAtLeast(newMinSec)

                val updatedVariants = JSONArray()
                finalPosts.forEach { updatedVariants.put(it) }
                db.setRowExtraField("campaigns", camp.id, "variants", updatedVariants)
                db.setRowExtraField("campaigns", camp.id, "anonymous_post", isAnonChecked)
                db.setRowExtraField("campaigns", camp.id, "interval_min_sec", newMinSec)
                db.setRowExtraField("campaigns", camp.id, "interval_max_sec", newMaxSec)

                val cv = ContentValues().apply {
                    put("title", newTitle)
                    put("post_text", finalPosts.first())
                    put("interval_seconds", newMinSec)
                }
                db.writableDatabase.update("campaigns", cv, "id = ?", arrayOf(camp.id.toString()))
                Toast.makeText(this, "✅ تم تحديث الحملة وجميع المنشورات (${finalPosts.size})", Toast.LENGTH_SHORT).show()
                renderCampaigns()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun deleteCampaignFromDb(campaignId: Long) {
        val wdb = db.writableDatabase
        wdb.delete("campaign_logs", "campaign_id = ?", arrayOf(campaignId.toString()))
        wdb.delete("campaigns", "id = ?", arrayOf(campaignId.toString()))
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

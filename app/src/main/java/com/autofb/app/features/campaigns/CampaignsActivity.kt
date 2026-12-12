package com.autofb.app.features.campaigns

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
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
                Toast.makeText(this, "🛑 تم إرسال أمر الإيقاف الفوري لجميع الحملات", Toast.LENGTH_SHORT).show()
                llCampaignsContainer.postDelayed({ renderCampaigns() }, 500)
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

    private fun buildCampaignCard(camp: CampaignItem): MaterialCardView {
        val card = MaterialCardView(this).apply {
            radius = 30f
            cardElevation = 3f
            setCardBackgroundColor(ContextCompat.getColor(context, R.color.card_bg))
            strokeColor = ContextCompat.getColor(context, R.color.card_stroke)
            strokeWidth = 2
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 18 }
            setOnClickListener { openCampaignDetails(camp) }
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 20, 24, 20)
        }

        val statusBadge = when (camp.status) {
            "running" -> "🟢 جارية الآن"
            "paused" -> "⏸️ متوقفة مؤقتاً"
            "completed" -> "✅ مكتملة"
            "stopped" -> "🛑 متوقفة"
            else -> camp.status
        }

        val remainingCount = getRemainingCount(camp)
        val mins = (camp.intervalSeconds / 60).coerceAtLeast(1)

        val tvTitle = TextView(this).apply {
            text = "${camp.title}  —  $statusBadge"
            textSize = 16f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setTypeface(null, android.graphics.Typeface.BOLD)
            setOnClickListener { openCampaignDetails(camp) }
        }

        val tvStats = TextView(this).apply {
            text = "نجاح: ${camp.successCount} ✅  |  فشل: ${camp.failCount} ❌  |  المتبقي بالطابور: $remainingCount  |  الفاصل: $mins د"
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, 8, 0, 14)
            setOnClickListener { openCampaignDetails(camp) }
        }

        // صف التحكم 1: (إيقاف مؤقت / تشغيل) + (إيقاف نهائي)
        val controlRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, 8)
        }

        if (camp.status == "running") {
            val btnPause = MaterialButton(this).apply {
                text = "⏸️ إيقاف مؤقت"
                setBackgroundColor(ContextCompat.getColor(context, R.color.warning))
                setTextColor(ContextCompat.getColor(context, R.color.white))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = 8
                }
                setOnClickListener {
                    db.updateCampaignProgress(camp.id, "paused", camp.successCount, camp.failCount)
                    val svc = Intent(this@CampaignsActivity, PublishForegroundService::class.java).apply {
                        action = PublishForegroundService.ACTION_PAUSE
                        putExtra(PublishForegroundService.EXTRA_CAMPAIGN_ID, camp.id)
                    }
                    startService(svc)
                    Toast.makeText(context, "⏸️ تم إيقاف الحملة مؤقتاً وحفظ الطابور", Toast.LENGTH_SHORT).show()
                    renderCampaigns()
                }
            }
            controlRow1.addView(btnPause)
        } else {
            val btnStart = MaterialButton(this).apply {
                text = if (camp.status == "paused" && remainingCount > 0) "▶️ استئناف المتبقي" else "▶️ تشغيل الحملة"
                setBackgroundColor(ContextCompat.getColor(context, R.color.success))
                setTextColor(ContextCompat.getColor(context, R.color.white))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = 8
                }
                setOnClickListener {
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
                    Toast.makeText(context, "🚀 تم تشغيل الحملة", Toast.LENGTH_SHORT).show()
                    renderCampaigns()
                }
            }
            controlRow1.addView(btnStart)
        }

        val btnStop = MaterialButton(this).apply {
            text = "🛑 إيقاف"
            setBackgroundColor(ContextCompat.getColor(context, R.color.danger))
            setTextColor(ContextCompat.getColor(context, R.color.white))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                db.updateCampaignProgress(camp.id, "stopped", camp.successCount, camp.failCount)
                val svc = Intent(this@CampaignsActivity, PublishForegroundService::class.java).apply {
                    action = PublishForegroundService.ACTION_STOP
                    putExtra(PublishForegroundService.EXTRA_CAMPAIGN_ID, camp.id)
                }
                startService(svc)
                Toast.makeText(context, "🛑 تم إيقاف الحملة نهائياً", Toast.LENGTH_SHORT).show()
                renderCampaigns()
            }
        }
        controlRow1.addView(btnStop)

        // صف التحكم 2: (تعديل الحملة) + (حذف الحملة)
        val controlRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, 8)
        }

        val btnEdit = MaterialButton(
            this,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = "✏️ تعديل"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 8
            }
            setOnClickListener { showEditCampaignDialog(camp) }
        }

        val btnDelete = MaterialButton(
            this,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = "🗑️ حذف"
            setTextColor(ContextCompat.getColor(context, R.color.danger))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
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
                        Toast.makeText(context, "✅ تم حذف الحملة", Toast.LENGTH_SHORT).show()
                        renderCampaigns()
                    }
                    .setNegativeButton("إلغاء", null)
                    .show()
            }
        }

        controlRow2.addView(btnEdit)
        controlRow2.addView(btnDelete)

        // زر الدخول لتفاصيل الحملة والطابور المتبقي
        val btnLogs = MaterialButton(this).apply {
            text = "📋 إدارة الكروبات المتبقية والتقرير ($remainingCount متبقي)"
            setBackgroundColor(ContextCompat.getColor(context, R.color.brand_primary))
            setTextColor(ContextCompat.getColor(context, R.color.white))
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
            setPadding(40, 24, 40, 12)
        }

        val etTitle = EditText(this).apply {
            hint = "عنوان الحملة"
            setText(camp.title)
        }
        val etMins = EditText(this).apply {
            hint = "الفاصل الزمني بين المنشورات (بالدقائق)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(((camp.intervalSeconds / 60).coerceAtLeast(1)).toString())
        }

        val tabsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, 12, 0, 8)
        }
        val tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        tabsScroll.addView(tabsRow)

        val tvPostLabel = TextView(this).apply {
            textSize = 13.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.primary))
            setPadding(0, 6, 0, 4)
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
                val tabBtn = MaterialButton(
                    this,
                    null,
                    if (isSelected) com.google.android.material.R.attr.materialButtonStyle
                    else com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply {
                    text = "منشور ${idx + 1}"
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = 8 }
                    setOnClickListener {
                        postsList[selectedTabIndex] = etPost.text.toString()
                        selectedTabIndex = idx
                        etPost.setText(postsList[selectedTabIndex])
                        rebuildTabs()
                    }
                }
                tabsRow.addView(tabBtn)
            }

            val btnAddTab = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "+ منشور"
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
            text = "الفاصل الزمني (بالدقائق):"
            setPadding(0, 12, 0, 0)
        })
        box.addView(etMins)
        box.addView(TextView(this).apply {
            text = "تبويبات المنشورات (${postsList.size}):"
            setPadding(0, 14, 0, 0)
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
                val newMins = etMins.text.toString().trim().toIntOrNull()?.coerceAtLeast(1) ?: 1
                val newSec = (newMins * 60).coerceAtLeast(15)

                val updatedVariants = JSONArray()
                finalPosts.forEach { updatedVariants.put(it) }
                db.setRowExtraField("campaigns", camp.id, "variants", updatedVariants)

                val cv = ContentValues().apply {
                    put("title", newTitle)
                    put("post_text", finalPosts.first())
                    put("interval_seconds", newSec)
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

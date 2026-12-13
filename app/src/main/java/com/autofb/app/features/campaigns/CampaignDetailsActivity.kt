package com.autofb.app.features.campaigns

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfDocument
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
import androidx.core.content.FileProvider
import com.autofb.app.R
import com.autofb.app.core.service.PublishForegroundService
import com.autofb.app.core.storage.CampaignItem
import com.autofb.app.core.storage.LocalDbHelper
import com.autofb.app.features.accounts.FbBrowserActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream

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

    private data class SuccessfulPostExportItem(
        val groupName: String,
        val groupUrl: String,
        val postUrl: String,
        val statusLabel: String,
        val accountInfo: String
    )

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun styledButton(
        label: String,
        bgHex: String,
        endMarginDp: Int = 0,
        weight: Float = 1f,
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
            layoutParams = LinearLayout.LayoutParams(0, dp(42), weight).apply {
                if (endMarginDp > 0) marginEnd = dp(endMarginDp)
            }
            setOnClickListener { onClick() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = LocalDbHelper.getInstance(this)
        campaignId = intent.getLongExtra("campaign_id", -1L)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(context, R.color.bg_screen))
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }

        tvHeader = TextView(this).apply {
            textSize = 16.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setPadding(0, 0, 0, dp(12))
        }
        root.addView(tvHeader)

        val actionsRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(8))
        }

        val btnResumeOrRestart = styledButton("▶️ تشغيل / استئناف", "#1877F2", 8) {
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
                Toast.makeText(this, "🚀 تم تشغيل الحملة.", Toast.LENGTH_SHORT).show()
                renderDetails()
            }
        }

        val btnEditCampaign = styledButton("✏️ تعديل المنشورات", "#0284C7") {
            val camp = db.getAllCampaigns().find { it.id == campaignId } ?: return@styledButton
            showEditCampaignTabsDialog(camp)
        }

        actionsRow1.addView(btnResumeOrRestart)
        actionsRow1.addView(btnEditCampaign)
        root.addView(actionsRow1)

        val actionsRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(12))
        }

        val btnCopyReport = styledButton("📋 نسخ التقرير", "#475569", 8) {
            copyReportToClipboard()
        }

        val btnExportSuccess = styledButton("📤 تصدير الناجح", "#16A34A") {
            showExportFormatDialog()
        }

        actionsRow2.addView(btnCopyReport)
        actionsRow2.addView(btnExportSuccess)
        root.addView(actionsRow2)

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

    private fun extractPostUrlFromMessage(message: String): String {
        val regex = Regex("""https?://[^\s\n]+""")
        return regex.find(message)?.value?.trim() ?: ""
    }

    private fun collectSuccessfulPosts(): List<SuccessfulPostExportItem> {
        val extra = db.getRowExtraObject("campaigns", campaignId)
        val savedArr = extra.optJSONArray("success_posts")
        val groupsByName = db.getAllGroups().associateBy { it.name }
        val result = mutableListOf<SuccessfulPostExportItem>()

        if (savedArr != null && savedArr.length() > 0) {
            for (i in 0 until savedArr.length()) {
                val obj = savedArr.optJSONObject(i) ?: continue
                val gName = obj.optString("group_name", "كروب")
                val gUrl = obj.optString("group_url", groupsByName[gName]?.url ?: "")
                val pUrl = obj.optString("post_url", gUrl).ifBlank { gUrl }
                val pending = obj.optBoolean("pending_approval", false)
                val acc = obj.optString("account_name", "")
                val idn = obj.optString("identity_name", "")
                result.add(
                    SuccessfulPostExportItem(
                        groupName = gName,
                        groupUrl = normalizeBrowserUrl(gUrl),
                        postUrl = normalizeBrowserUrl(pUrl),
                        statusLabel = if (pending) "بانتظار موافقة الأدمن" else "منشور بنجاح",
                        accountInfo = if (idn.isNotBlank()) "$acc ($idn)" else acc
                    )
                )
            }
            return result
        }

        val logs = db.getLogsForCampaign(campaignId)
        for (log in logs.reversed()) {
            if (log.optString("status") == "success") {
                val gName = log.optString("group_name", "كروب")
                val msg = log.optString("message", "")
                val gUrl = normalizeBrowserUrl(groupsByName[gName]?.url ?: "")
                val pUrl = normalizeBrowserUrl(extractPostUrlFromMessage(msg).ifBlank { gUrl })
                val isPending = msg.contains("موافقة")
                val acc = log.optString("account_name", "")
                val idn = log.optString("identity_name", "")
                result.add(
                    SuccessfulPostExportItem(
                        groupName = gName,
                        groupUrl = gUrl,
                        postUrl = pUrl,
                        statusLabel = if (isPending) "بانتظار موافقة الأدمن" else "منشور بنجاح",
                        accountInfo = if (idn.isNotBlank()) "$acc ($idn)" else acc
                    )
                )
            }
        }
        return result
    }

    private fun normalizeBrowserUrl(raw: String): String {
        return raw
            .replace("mbasic.facebook.com", "www.facebook.com")
            .replace("m.facebook.com", "www.facebook.com")
            .trim()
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
        val extra = db.getRowExtraObject("campaigns", campaignId)
        val successPostsArr = extra.optJSONArray("success_posts") ?: JSONArray()

        listContainer.removeAllViews()

        val tvQueueTitle = TextView(this).apply {
            text = "⏳ الكروبات المتبقية في الطابور (${remainingArr.length()}):"
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.primary))
            setPadding(0, dp(4), 0, dp(8))
        }
        listContainer.addView(tvQueueTitle)

        if (remainingArr.length() == 0) {
            listContainer.addView(TextView(this).apply {
                text = "لا توجد كروبات متبقية في انتظار النشر."
                textSize = 13f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(dp(8), dp(4), dp(8), dp(12))
            })
        } else {
            for (i in 0 until remainingArr.length()) {
                val taskObj = remainingArr.optJSONObject(i) ?: continue
                val taskId = taskObj.optString("task_id", "")
                val grpName = taskObj.optString("group_name", "كروب")
                val accName = taskObj.optString("account_name", "")
                val idnLabel = taskObj.optString("identity_label", "")

                val qCard = MaterialCardView(this).apply {
                    radius = dp(16).toFloat()
                    cardElevation = dp(2).toFloat()
                    setCardBackgroundColor(ContextCompat.getColor(context, R.color.card_bg))
                    strokeColor = ContextCompat.getColor(context, R.color.card_stroke)
                    strokeWidth = 2
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(10) }
                }

                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                }

                val infoCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(10)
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
                    textSize = 12f
                    isAllCaps = false
                    cornerRadius = dp(14)
                    insetTop = 0
                    insetBottom = 0
                    minHeight = dp(40)
                    minimumHeight = dp(40)
                    backgroundTintList = ColorStateList.valueOf(Color.parseColor("#DC2626"))
                    setTextColor(Color.WHITE)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        dp(40)
                    )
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

        val tvLogsTitle = TextView(this).apply {
            text = "📄 سجل النشر المنفّذ (${logs.size}):"
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setPadding(0, dp(14), 0, dp(8))
        }
        listContainer.addView(tvLogsTitle)

        if (logs.isEmpty()) {
            listContainer.addView(TextView(this).apply {
                text = "لا توجد سجلات منفّذة بعد."
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, dp(10), 0, dp(20))
            })
            return
        }

        for (log in logs) {
            val accountName = log.optString("account_name", "")
            val identityName = log.optString("identity_name", "")
            val groupName = log.optString("group_name", "كروب")
            val status = log.optString("status", "")
            val message = log.optString("message", "")
            val isSuccess = status == "success"
            val isPendingApproval = isSuccess && message.contains("موافقة")

            val card = MaterialCardView(this).apply {
                radius = dp(16).toFloat()
                cardElevation = dp(2).toFloat()
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.card_bg))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(12) }
            }

            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }

            val statusIcon = when {
                isPendingApproval -> "⏳ بانتظار موافقة الأدمن"
                isSuccess -> "✅ نجح النشر"
                status == "failed" || status == "account_stopped" || status == "stopped" -> "❌ فشل/توقف"
                else -> "⏳ قيد التنفيذ"
            }

            val tvName = TextView(this).apply {
                text = "$groupName  [$statusIcon]"
                textSize = 14.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            }

            val whoText = if (identityName.isNotBlank()) "الحساب: $accountName ($identityName)\n" else ""
            val cleanMsg = message.lines().firstOrNull { !it.startsWith("الرابط:") } ?: message
            val reasonText = "${whoText}التفاصيل: ${cleanMsg.ifBlank { "بانتظار التنفيذ..." }}"
            val tvNote = TextView(this).apply {
                text = reasonText
                textSize = 13f
                setTextColor(
                    if (!isSuccess) ContextCompat.getColor(context, R.color.danger)
                    else ContextCompat.getColor(context, R.color.text_secondary)
                )
                setPadding(0, dp(4), 0, dp(10))
            }

            box.addView(tvName)
            box.addView(tvNote)

            val matchedGroup = groupsByName[groupName]
            var groupUrl = normalizeBrowserUrl(matchedGroup?.url ?: "")
            var postUrl = normalizeBrowserUrl(extractPostUrlFromMessage(message))

            for (idx in 0 until successPostsArr.length()) {
                val sp = successPostsArr.optJSONObject(idx) ?: continue
                if (sp.optString("group_name") == groupName) {
                    if (groupUrl.isBlank()) groupUrl = normalizeBrowserUrl(sp.optString("group_url", ""))
                    if (postUrl.isBlank()) postUrl = normalizeBrowserUrl(sp.optString("post_url", ""))
                }
            }
            if (postUrl.isBlank() && isSuccess) {
                postUrl = groupUrl
            }

            if (groupUrl.isNotBlank() || (isSuccess && postUrl.isNotBlank())) {
                val btnRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                }

                if (groupUrl.isNotBlank()) {
                    val hasPostBtn = isSuccess && postUrl.isNotBlank()
                    val btnViewGroup = styledButton(
                        label = "👥 عرض الكروب",
                        bgHex = "#0284C7",
                        endMarginDp = if (hasPostBtn) 8 else 0
                    ) {
                        openInSessionBrowser(groupUrl)
                    }
                    btnRow.addView(btnViewGroup)
                }

                if (isSuccess && postUrl.isNotBlank()) {
                    val btnViewPost = styledButton(
                        label = "📄 عرض المنشور",
                        bgHex = "#16A34A"
                    ) {
                        openInSessionBrowser(postUrl)
                    }
                    btnRow.addView(btnViewPost)
                }

                box.addView(btnRow)
            }

            card.addView(box)
            listContainer.addView(card)
        }
    }

    private fun showEditCampaignTabsDialog(camp: CampaignItem) {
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

        val container = LinearLayout(this).apply {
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

        val tvActivePostLabel = TextView(this).apply {
            textSize = 13.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#1877F2"))
            setPadding(0, dp(4), 0, dp(4))
        }

        val etPostEditor = EditText(this).apply {
            hint = "اكتب نص المنشور هنا..."
            minLines = 5
            gravity = Gravity.TOP
            setText(postsList[0])
        }

        fun rebuildTabs() {
            tabsRow.removeAllViews()
            tvActivePostLabel.text = "تعديل محتوى: منشور ${selectedTabIndex + 1} من ${postsList.size}"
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
                        postsList[selectedTabIndex] = etPostEditor.text.toString()
                        selectedTabIndex = idx
                        etPostEditor.setText(postsList[selectedTabIndex])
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
                    postsList[selectedTabIndex] = etPostEditor.text.toString()
                    postsList.add("")
                    selectedTabIndex = postsList.lastIndex
                    etPostEditor.setText("")
                    rebuildTabs()
                }
            }
            tabsRow.addView(btnAddTab)
        }

        rebuildTabs()

        container.addView(TextView(this).apply { text = "عنوان الحملة:" })
        container.addView(etTitle)
        container.addView(TextView(this).apply {
            text = "الفاصل الزمني العشوائي بين المنشورات (من - إلى دقيقة):"
            setPadding(0, dp(10), 0, 0)
        })
        container.addView(intervalRow)
        container.addView(anonRow)
        container.addView(TextView(this).apply {
            text = "اختر المنشور المطلوب تعديله:"
            setPadding(0, dp(12), 0, 0)
        })
        container.addView(tabsScroll)
        container.addView(tvActivePostLabel)
        container.addView(etPostEditor)

        val outerScroll = ScrollView(this).apply { addView(container) }

        AlertDialog.Builder(this)
            .setTitle("✏️ تعديل الحملة والمنشورات")
            .setView(outerScroll)
            .setPositiveButton("💾 حفظ التعديلات") { _, _ ->
                postsList[selectedTabIndex] = etPostEditor.text.toString()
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
                Toast.makeText(this, "✅ تم حفظ تعديلات جميع المنشورات (${finalPosts.size} منشور)", Toast.LENGTH_SHORT).show()
                renderDetails()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showExportFormatDialog() {
        val items = collectSuccessfulPosts()
        if (items.isEmpty()) {
            Toast.makeText(this, "⚠️ لا توجد منشورات ناجحة لتصديرها حتى الآن.", Toast.LENGTH_SHORT).show()
            return
        }

        val formats = arrayOf(
            "📊 ملف Excel (CSV منسق)",
            "📕 ملف PDF",
            "📝 ملف نصي (TXT)"
        )

        AlertDialog.Builder(this)
            .setTitle("📤 تصدير المنشورات الناجحة (${items.size})")
            .setItems(formats) { _, which ->
                when (which) {
                    0 -> exportAsExcelCsv(items)
                    1 -> exportAsPdf(items)
                    2 -> exportAsTxt(items)
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun exportAsExcelCsv(items: List<SuccessfulPostExportItem>) {
        runCatching {
            val exportDir = File(cacheDir, "exports").apply { mkdirs() }
            val file = File(exportDir, "successful_posts_campaign_${campaignId}.csv")
            FileOutputStream(file).use { fos ->
                fos.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
                val sb = StringBuilder()
                sb.appendLine("التسلسل,اسم الكروب,رابط المنشور الناجح,الحالة,الحساب / الصفحة")
                items.forEachIndexed { index, item ->
                    val g = item.groupName.replace("\"", "\"\"")
                    val u = item.postUrl.replace("\"", "\"\"")
                    val s = item.statusLabel.replace("\"", "\"\"")
                    val a = item.accountInfo.replace("\"", "\"\"")
                    sb.appendLine("${index + 1},\"$g\",\"$u\",\"$s\",\"$a\"")
                }
                fos.write(sb.toString().toByteArray(Charsets.UTF_8))
            }
            shareExportedFile(file, "text/csv", "تصدير المنشورات الناجحة (Excel)")
        }.onFailure {
            Toast.makeText(this, "تعذر إنشاء ملف Excel: ${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun exportAsTxt(items: List<SuccessfulPostExportItem>) {
        runCatching {
            val camp = db.getAllCampaigns().find { it.id == campaignId }
            val exportDir = File(cacheDir, "exports").apply { mkdirs() }
            val file = File(exportDir, "successful_posts_campaign_${campaignId}.txt")
            val sb = StringBuilder()
            sb.appendLine("تقرير المنشورات الناجحة — ${camp?.title ?: "حملة نشر"}")
            sb.appendLine("العدد الإجمالي للمنشورات الناجحة: ${items.size}")
            sb.appendLine("==========================================")
            items.forEachIndexed { index, item ->
                sb.appendLine("${index + 1}. الكروب: ${item.groupName}")
                sb.appendLine("   رابط المنشور: ${item.postUrl}")
                sb.appendLine("   الحالة: ${item.statusLabel}")
                if (item.accountInfo.isNotBlank()) sb.appendLine("   الحساب: ${item.accountInfo}")
                sb.appendLine("------------------------------------------")
            }
            file.writeText(sb.toString(), Charsets.UTF_8)
            shareExportedFile(file, "text/plain", "تصدير المنشورات الناجحة (TXT)")
        }.onFailure {
            Toast.makeText(this, "تعذر إنشاء ملف TXT: ${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun exportAsPdf(items: List<SuccessfulPostExportItem>) {
        runCatching {
            val camp = db.getAllCampaigns().find { it.id == campaignId }
            val pdf = PdfDocument()
            val paintTitle = Paint().apply {
                textSize = 15f
                isFakeBoldText = true
            }
            val paintBody = Paint().apply {
                textSize = 11f
            }
            val paintLink = Paint().apply {
                textSize = 10f
                color = android.graphics.Color.BLUE
            }

            var pageNum = 1
            var pageInfo = PdfDocument.PageInfo.Builder(595, 842, pageNum).create()
            var page = pdf.startPage(pageInfo)
            var canvas = page.canvas
            var y = 45f

            canvas.drawText("تقرير المنشورات الناجحة: ${camp?.title ?: "حملة نشر"} (${items.size})", 36f, y, paintTitle)
            y += 28f

            items.forEachIndexed { index, item ->
                if (y > 780f) {
                    pdf.finishPage(page)
                    pageNum++
                    pageInfo = PdfDocument.PageInfo.Builder(595, 842, pageNum).create()
                    page = pdf.startPage(pageInfo)
                    canvas = page.canvas
                    y = 45f
                }
                canvas.drawText("${index + 1}. ${item.groupName}  [${item.statusLabel}]", 36f, y, paintBody)
                y += 16f
                canvas.drawText(item.postUrl, 48f, y, paintLink)
                y += 24f
            }

            pdf.finishPage(page)

            val exportDir = File(cacheDir, "exports").apply { mkdirs() }
            val file = File(exportDir, "successful_posts_campaign_${campaignId}.pdf")
            FileOutputStream(file).use { pdf.writeTo(it) }
            pdf.close()

            shareExportedFile(file, "application/pdf", "تصدير المنشورات الناجحة (PDF)")
        }.onFailure {
            Toast.makeText(this, "تعذر إنشاء ملف PDF: ${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun shareExportedFile(file: File, mimeType: String, chooserTitle: String) {
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, chooserTitle)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(shareIntent, chooserTitle))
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

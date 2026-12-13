package com.autofb.app.features.publish

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.autofb.app.R
import com.autofb.app.core.api.ApiClient
import com.autofb.app.core.service.PublishForegroundService
import com.autofb.app.core.storage.FbAccountItem
import com.autofb.app.core.storage.FbGroupItem
import com.autofb.app.core.storage.LocalDbHelper
import com.autofb.app.core.storage.SessionManager
import com.autofb.app.features.accounts.FbLoginActivity
import com.autofb.app.features.campaigns.CampaignsActivity
import com.autofb.app.ui.splash.SplashActivity
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

class PublishActivity : AppCompatActivity() {

    private lateinit var db: LocalDbHelper
    private lateinit var session: SessionManager

    private lateinit var etTitle: EditText
    private lateinit var etPostText: EditText
    private var etLinkUrl: EditText? = null
    private lateinit var etIntervalMin: EditText
    private lateinit var etIntervalMax: EditText
    private lateinit var tvPublishSummary: TextView
    private var llMediaList: LinearLayout? = null
    private lateinit var accountsCardsContainer: LinearLayout
    private var btnLaunchRef: Button? = null

    private var cbAddGroupName: CheckBox? = null
    private var cbAntiSpam: CheckBox? = null
    private var isAnonymousPostEnabled: Boolean = false
    private var btnTabPost1: MaterialButton? = null
    private var btnTabPost2: MaterialButton? = null
    private var btnTabPost3: MaterialButton? = null

    private val postVariants = arrayOf("", "", "")
    private var activeVariantIndex = 0

    private val selectedMediaUris = mutableListOf<String>()
    private val expandedAccountIds = mutableSetOf<Long>()

    private val pickMediaLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
            if (uris.isNotEmpty()) {
                for (u in uris) {
                    try {
                        contentResolver.takePersistableUriPermission(
                            u,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    } catch (_: Exception) { }
                    val str = u.toString()
                    if (!selectedMediaUris.contains(str)) {
                        selectedMediaUris.add(str)
                    }
                }
                renderSelectedMediaList()
                updatePublishSummary()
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

            setContentView(R.layout.activity_publish)

            db = LocalDbHelper.getInstance(this)
            session = SessionManager(this)

            bindViews()
            renderSelectedMediaList()
            updatePublishSummary()
            renderCollapsibleAccountCards()
        } catch (t: Throwable) {
            showCrashDetails("خطأ أثناء فتح قسم النشر (PublishActivity)", t)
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
            if (!::session.isInitialized) session = SessionManager(this)
            updatePublishSummary()
            renderCollapsibleAccountCards()
        } catch (t: Throwable) {
            showCrashDetails("خطأ أثناء تحديث بيانات قسم النشر", t)
        }
    }

    private fun bindViews() {
        etTitle = findViewById<EditText?>(R.id.etCampName)
            ?: EditText(this).apply { hint = "عنوان الحملة (اختياري)" }
        etPostText = findViewById<EditText?>(R.id.etPostText)
            ?: EditText(this).apply { hint = "اكتب نص المنشور هنا..." }
        etLinkUrl = findViewById(R.id.etLinkUrl)
        etIntervalMin = findViewById<EditText?>(R.id.etIntervalMin)
            ?: EditText(this).apply { setText("2") }
        etIntervalMax = findViewById<EditText?>(R.id.etIntervalMax)
            ?: EditText(this).apply { setText("4") }
        tvPublishSummary = findViewById<TextView?>(R.id.tvPublishSummary)
            ?: TextView(this)
        llMediaList = findViewById(R.id.llMediaList)
        cbAddGroupName = findViewById(R.id.cbAddGroupName)
        cbAntiSpam = findViewById(R.id.cbAntiSpam)

        btnTabPost1 = findViewById(R.id.btnTabPost1)
        btnTabPost2 = findViewById(R.id.btnTabPost2)
        btnTabPost3 = findViewById(R.id.btnTabPost3)

        btnTabPost1?.setOnClickListener { switchPostVariant(0) }
        btnTabPost2?.setOnClickListener { switchPostVariant(1) }
        btnTabPost3?.setOnClickListener { switchPostVariant(2) }
        updateTabButtonsStyle()

        val existingContainer = findViewById<LinearLayout?>(R.id.llAccountsSelection)
        val parentForAnonymous = existingContainer?.parent as? ViewGroup
        if (parentForAnonymous != null) {
            val idx = parentForAnonymous.indexOfChild(existingContainer)
            parentForAnonymous.addView(buildAnonymousPostingCard(), idx)
        }

        if (existingContainer != null) {
            accountsCardsContainer = existingContainer
        } else {
            val contentView = findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
            val targetParent = when (contentView) {
                is LinearLayout -> contentView
                is ScrollView -> contentView.getChildAt(0) as? LinearLayout
                else -> null
            }
            accountsCardsContainer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            targetParent?.addView(buildAnonymousPostingCard())
            targetParent?.addView(accountsCardsContainer)
        }

        findViewById<Button?>(R.id.btnPickMedia)?.apply {
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#0284C7"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                pickMediaLauncher.launch(arrayOf("image/*", "video/*"))
            }
        }

        btnLaunchRef = findViewById<Button?>(R.id.btnLaunchCampaign)?.apply {
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#16A34A"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                startSequentialCampaign()
            }
        }
    }

    private fun buildAnonymousPostingCard(): CardView {
        val card = CardView(this).apply {
            radius = dp(16).toFloat()
            cardElevation = dp(2).toFloat()
            useCompatPadding = true
            setCardBackgroundColor(Color.parseColor("#F8FAFC"))
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F1F5F9"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.parseColor("#CBD5E1"))
            }
        }

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10)
            }
        }

        textCol.addView(TextView(this).apply {
            text = "🕵️ النشر كمجهول الهوية (Anonymous)"
            textSize = 14f
            paint.isFakeBoldText = true
            setTextColor(Color.parseColor("#0F172A"))
        })

        textCol.addView(TextView(this).apply {
            text = "يفعّل النشر كمجهول تلقائياً في المجموعات التي تدعم ذلك، وينشر بالحساب في غيرها"
            textSize = 11.5f
            setTextColor(Color.parseColor("#475569"))
            setPadding(0, dp(2), 0, 0)
        })

        val swAnonymous = createCleanPillSwitch(isAnonymousPostEnabled) { checked ->
            isAnonymousPostEnabled = checked
            val msg = if (checked) "✅ تم تفعيل النشر كمجهول الهوية للمجموعات الداعمة" else "تم إيقاف النشر كمجهول الهوية"
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        row.addView(textCol)
        row.addView(swAnonymous)
        card.addView(row)
        return card
    }

    private fun switchPostVariant(newIndex: Int) {
        postVariants[activeVariantIndex] = etPostText.text.toString()
        activeVariantIndex = newIndex
        etPostText.setText(postVariants[activeVariantIndex])
        etPostText.setSelection(etPostText.text.length)
        updateTabButtonsStyle()
    }

    private fun updateTabButtonsStyle() {
        val tabs = listOf(btnTabPost1, btnTabPost2, btnTabPost3)
        for ((idx, btn) in tabs.withIndex()) {
            if (btn == null) continue
            btn.cornerRadius = dp(12)
            if (idx == activeVariantIndex) {
                btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#1877F2"))
                btn.setTextColor(Color.WHITE)
            } else {
                btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#E2E8F0"))
                btn.setTextColor(Color.parseColor("#1E293B"))
            }
        }
    }

    private fun resolveDisplayName(uriStr: String): String {
        return runCatching {
            val uri = Uri.parse(uriStr)
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val name = c.getString(0)
                    if (!name.isNullOrBlank()) return@runCatching name
                }
            }
            uri.lastPathSegment?.substringAfterLast('/') ?: "ملف وسائط"
        }.getOrDefault("ملف وسائط")
    }

    private fun renderSelectedMediaList() {
        val container = llMediaList ?: return
        container.removeAllViews()

        if (selectedMediaUris.isEmpty()) {
            container.visibility = View.GONE
            return
        }

        container.visibility = View.VISIBLE

        for ((index, uriStr) in selectedMediaUris.withIndex()) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.parseColor("#F1F5F9"))
                setPadding(16, 12, 16, 12)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = 10
                }
            }

            val thumb = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(88, 88).apply {
                    marginEnd = 16
                }
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.parseColor("#CBD5E1"))
                runCatching {
                    setImageURI(Uri.parse(uriStr))
                }
            }

            val fileName = resolveDisplayName(uriStr)
            val tvName = TextView(this).apply {
                text = "${index + 1}. $fileName"
                textSize = 13f
                setTextColor(Color.parseColor("#0F172A"))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val btnRemove = MaterialButton(this).apply {
                text = "🗑️ حذف"
                textSize = 12f
                isAllCaps = false
                cornerRadius = dp(12)
                insetTop = 0
                insetBottom = 0
                minHeight = dp(36)
                minimumHeight = dp(36)
                backgroundTintList = ColorStateList.valueOf(Color.parseColor("#DC2626"))
                setTextColor(Color.WHITE)
                setPadding(dp(12), dp(4), dp(12), dp(4))
                setOnClickListener {
                    selectedMediaUris.removeAt(index)
                    renderSelectedMediaList()
                    updatePublishSummary()
                }
            }

            row.addView(thumb)
            row.addView(tvName)
            row.addView(btnRemove)
            container.addView(row)
        }
    }

    private fun updatePublishSummary() {
        val groupsCnt = if (::db.isInitialized) db.getSelectedGroups().size else 0
        val mediaCnt = selectedMediaUris.size
        tvPublishSummary.text = "🎯 الكروبات المحددة: $groupsCnt | 📎 الوسائط: $mediaCnt ملف"
    }

    private fun createCleanPillSwitch(initialChecked: Boolean, onToggle: (Boolean) -> Unit): SwitchCompat {
        return SwitchCompat(this).apply {
            text = ""
            showText = false
            switchMinWidth = (54 * resources.displayMetrics.density).toInt()
            thumbTextPadding = (12 * resources.displayMetrics.density).toInt()
            background = null
            trackTintList = null
            thumbTintList = null
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            runCatching {
                trackDrawable = ContextCompat.getDrawable(this@PublishActivity, R.drawable.bg_toggle_track)
                thumbDrawable = ContextCompat.getDrawable(this@PublishActivity, R.drawable.bg_toggle_thumb)
            }
            isChecked = initialChecked
            setOnCheckedChangeListener { _, checked ->
                onToggle(checked)
            }
        }
    }

    private fun buildAccountActiveSummary(acc: FbAccountItem, isFrozenByPlan: Boolean): Pair<String, Int> {
        if (isFrozenByPlan) {
            return "🔒 مقفل حسب الباقة" to Color.parseColor("#DC2626")
        }
        if (acc.status == "needs_update") {
            return "⚠️ متوقف — يحتاج تحديث" to Color.parseColor("#DC2626")
        }
        val allowPages = session.isPagePostingEnabled()
        val activePagesCount = if (allowPages) acc.pages.count { it.isEnabled } else 0
        return when {
            acc.publishPersonal && activePagesCount > 0 ->
                "الحساب + $activePagesCount صفحات" to Color.parseColor("#16A34A")
            acc.publishPersonal ->
                "الحساب فقط" to Color.parseColor("#16A34A")
            activePagesCount > 0 ->
                "$activePagesCount صفحات فقط" to Color.parseColor("#16A34A")
            else ->
                "متوقف بالكامل" to Color.parseColor("#DC2626")
        }
    }

    private fun renderCollapsibleAccountCards() {
        val accounts = db.getAllAccounts()
        val maxAcc = session.getMaxAccounts()
        val allowPages = session.isPagePostingEnabled()
        accountsCardsContainer.removeAllViews()

        if (accounts.isEmpty()) {
            val tv = TextView(this).apply {
                text = "لا توجد حسابات مضافة. أضف حساباتك من قسم الحسابات أولاً."
                setTextColor(Color.parseColor("#DC2626"))
                setPadding(16, 24, 16, 24)
            }
            accountsCardsContainer.addView(tv)
            return
        }

        for ((index, acc) in accounts.withIndex()) {
            val isFrozenByPlan = index >= maxAcc
            val shownName = if (FbLoginActivity.isInvalidAccountTitle(acc.name)) {
                "حساب فيسبوك (${acc.fbUserId})"
            } else {
                acc.name
            }

            val card = CardView(this).apply {
                radius = 20f
                cardElevation = 3f
                useCompatPadding = true
                setCardBackgroundColor(
                    when {
                        isFrozenByPlan -> Color.parseColor("#FFF1F2")
                        acc.status == "needs_update" -> Color.parseColor("#FEF2F2")
                        else -> Color.WHITE
                    }
                )
            }

            val wrapper = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(24, 18, 24, 18)
            }

            val isExpanded = expandedAccountIds.contains(acc.id)
            val headerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val titleCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            val tvAccTitle = TextView(this).apply {
                text = if (isFrozenByPlan) "🔒 $shownName" else "👤 $shownName"
                textSize = 15f
                setTextColor(Color.parseColor("#0F172A"))
                paint.isFakeBoldText = true
            }
            titleCol.addView(tvAccTitle)

            if (acc.note.isNotEmpty()) {
                val tvAccNote = TextView(this).apply {
                    text = "📝 ${acc.note}"
                    textSize = 12f
                    setTextColor(Color.parseColor("#2563EB"))
                }
                titleCol.addView(tvAccNote)
            }

            val (summaryText, summaryColor) = buildAccountActiveSummary(acc, isFrozenByPlan)
            val tvSummaryBadge = TextView(this).apply {
                text = summaryText
                textSize = 12f
                setTextColor(summaryColor)
                paint.isFakeBoldText = true
                setPadding(12, 4, 12, 4)
            }

            val tvArrow = TextView(this).apply {
                text = if (isExpanded) "▲" else "▼"
                textSize = 14f
                setTextColor(Color.parseColor("#475569"))
                setPadding(12, 0, 4, 0)
            }

            headerRow.addView(titleCol)
            headerRow.addView(tvSummaryBadge)
            headerRow.addView(tvArrow)
            wrapper.addView(headerRow)

            val bodyCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = if (isExpanded) View.VISIBLE else View.GONE
                setPadding(0, 14, 0, 4)
            }

            headerRow.setOnClickListener {
                if (expandedAccountIds.contains(acc.id)) {
                    expandedAccountIds.remove(acc.id)
                    bodyCol.visibility = View.GONE
                    tvArrow.text = "▼"
                } else {
                    expandedAccountIds.add(acc.id)
                    bodyCol.visibility = View.VISIBLE
                    tvArrow.text = "▲"
                }
            }

            if (isFrozenByPlan) {
                val tvFrozen = TextView(this).apply {
                    text = "🔒 هذا الحساب مجمد لتجاوزه حد باقتك (${session.getPlanName()}: $maxAcc حسابات)."
                    textSize = 12.5f
                    setTextColor(Color.parseColor("#DC2626"))
                    setPadding(8, 10, 8, 10)
                }
                bodyCol.addView(tvFrozen)
            } else {
                val personalRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(8, 12, 8, 12)
                    setBackgroundColor(Color.parseColor("#F8FAFC"))
                }
                val tvPersonalLabel = TextView(this).apply {
                    text = "👤 النشر بالحساب الشخصي"
                    textSize = 13.5f
                    setTextColor(Color.parseColor("#1E293B"))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val swPersonal = createCleanPillSwitch(acc.publishPersonal) { checked ->
                    db.setAccountPublishPersonal(acc.id, checked)
                    val refreshed = db.getAccountById(acc.id) ?: acc
                    val (newSum, newCol) = buildAccountActiveSummary(refreshed, false)
                    tvSummaryBadge.text = newSum
                    tvSummaryBadge.setTextColor(newCol)
                }
                swPersonal.isEnabled = acc.status != "needs_update"
                personalRow.addView(tvPersonalLabel)
                personalRow.addView(swPersonal)
                bodyCol.addView(personalRow)

                if (!allowPages) {
                    val tvLockedPages = TextView(this).apply {
                        text = "🔒 النشر بالصفحات مقفول في باقتك الحالية (${session.getPlanName()})"
                        textSize = 12.5f
                        setTextColor(Color.parseColor("#DC2626"))
                        setPadding(16, 12, 16, 8)
                    }
                    bodyCol.addView(tvLockedPages)
                } else if (acc.pages.isEmpty()) {
                    val tvNoPages = TextView(this).apply {
                        text = "لا توجد صفحات مرتبطة بهذا الحساب"
                        textSize = 12f
                        setTextColor(Color.parseColor("#94A3B8"))
                        setPadding(16, 10, 16, 6)
                    }
                    bodyCol.addView(tvNoPages)
                } else {
                    for (page in acc.pages) {
                        val pageRow = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(24, 10, 8, 10)
                        }
                        val tvPageLabel = TextView(this).apply {
                            text = "🚩 ${page.pageName}"
                            textSize = 13.5f
                            setTextColor(Color.parseColor("#334155"))
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        }
                        val swPage = createCleanPillSwitch(page.isEnabled) { checked ->
                            db.setPageEnabled(page.id, checked)
                            val refreshed = db.getAccountById(acc.id) ?: acc
                            val (newSum, newCol) = buildAccountActiveSummary(refreshed, false)
                            tvSummaryBadge.text = newSum
                            tvSummaryBadge.setTextColor(newCol)
                        }
                        swPage.isEnabled = acc.status != "needs_update"
                        pageRow.addView(tvPageLabel)
                        pageRow.addView(swPage)
                        bodyCol.addView(pageRow)
                    }
                }
            }

            wrapper.addView(bodyCol)
            card.addView(wrapper)
            accountsCardsContainer.addView(card)
        }
    }

    private fun buildInitialTasksJson(
        readyAccounts: List<FbAccountItem>,
        groups: List<FbGroupItem>,
        allowPages: Boolean
    ): JSONArray {
        val arr = JSONArray()
        var seq = 1
        for (account in readyAccounts) {
            val cleanAccName = if (FbLoginActivity.isInvalidAccountTitle(account.name)) {
                "حساب فيسبوك (${account.fbUserId})"
            } else {
                account.name
            }
            val identities = mutableListOf<Pair<String, String>>()
            if (account.publishPersonal) {
                identities.add("الحساب الشخصي ($cleanAccName)" to "")
            }
            if (allowPages) {
                for (page in account.pages.filter { it.isEnabled }) {
                    identities.add("صفحة: ${page.pageName}" to page.pageId)
                }
            }
            for ((label, pid) in identities) {
                for (grp in groups) {
                    arr.put(
                        JSONObject().apply {
                            put("task_id", "t_${System.currentTimeMillis()}_${seq++}_${grp.groupId}")
                            put("account_id", account.id)
                            put("fb_user_id", account.fbUserId)
                            put("account_name", cleanAccName)
                            put("identity_label", label)
                            put("page_id", pid)
                            put("group_id", grp.groupId)
                            put("group_name", grp.name)
                            put("group_url", grp.url)
                        }
                    )
                }
            }
        }
        return arr
    }

    private fun startSequentialCampaign() {
        postVariants[activeVariantIndex] = etPostText.text.toString()
        val mainText = postVariants.firstOrNull { it.trim().isNotEmpty() }?.trim() ?: ""
        val linkText = etLinkUrl?.text?.toString()?.trim().orEmpty()
        val finalPostText = buildString {
            if (mainText.isNotEmpty()) append(mainText)
            if (linkText.isNotEmpty()) {
                if (isNotEmpty()) append("\n\n")
                append(linkText)
            }
        }

        if (finalPostText.isEmpty() && selectedMediaUris.isEmpty()) {
            Toast.makeText(this, "اكتب نص المنشور أو اختر صورة/فيديو أولاً", Toast.LENGTH_SHORT).show()
            return
        }

        val groups = db.getSelectedGroups()
        if (groups.isEmpty()) {
            Toast.makeText(this, "حدد كروباً واحداً على الأقل من قسم الكروبات", Toast.LENGTH_SHORT).show()
            return
        }

        val maxAcc = session.getMaxAccounts()
        val allowPages = session.isPagePostingEnabled()

        val readyAccounts = db.getAllAccounts()
            .take(maxAcc)
            .filter { acc ->
                acc.status != "needs_update" &&
                    (acc.publishPersonal || (allowPages && acc.pages.any { it.isEnabled }))
            }

        if (readyAccounts.isEmpty()) {
            Toast.makeText(
                this,
                "فعّل حساباً واحداً أو صفحة مسموحة باللون الأخضر (ON) على الأقل",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val activeIds = readyAccounts.map { it.fbUserId }
        val includesPages = allowPages && readyAccounts.any { acc -> acc.pages.any { it.isEnabled } }

        btnLaunchRef?.isEnabled = false
        btnLaunchRef?.text = "⏳ جاري التحقق من الترخيص..."

        lifecycleScope.launch {
            try {
                val code = session.getCode()
                val authRes = ApiClient.authorizeCampaign(
                    code = code,
                    deviceId = session.getDeviceId(),
                    activeFbIds = activeIds,
                    includesPages = includesPages
                )

                btnLaunchRef?.isEnabled = true
                btnLaunchRef?.text = "🚀 إطلاق الحملة الآن (بالخلفية)"

                if (!authRes.optBoolean("ok", false)) {
                    val err = authRes.optString("error", "رفض السيرفر بدء الحملة.")
                    AlertDialog.Builder(this@PublishActivity)
                        .setTitle("⛔ تعذر بدء الحملة")
                        .setMessage(err)
                        .setPositiveButton("حسناً", null)
                        .show()
                    return@launch
                }

                session.applyServerPayload(code, authRes)

                val rawMin = etIntervalMin.text.toString().trim().toIntOrNull()?.coerceAtLeast(1) ?: 2
                val rawMax = etIntervalMax.text.toString().trim().toIntOrNull()?.coerceAtLeast(1) ?: rawMin
                val minMins = minOf(rawMin, rawMax)
                val maxMins = maxOf(rawMin, rawMax)
                val minSec = (minMins * 60).coerceAtLeast(15)
                val maxSec = (maxMins * 60).coerceAtLeast(minSec)

                val title = etTitle.text.toString().trim().ifEmpty { "حملة نشر (${readyAccounts.size} حسابات)" }

                val initialTasks = buildInitialTasksJson(readyAccounts, groups, allowPages)
                val extraObj = JSONObject().apply {
                    put("remaining_tasks", initialTasks)
                    put("add_group_name", cbAddGroupName?.isChecked ?: false)
                    put("anti_spam", cbAntiSpam?.isChecked ?: true)
                    put("anonymous_post", isAnonymousPostEnabled)
                    put("interval_min_sec", minSec)
                    put("interval_max_sec", maxSec)
                    val variantsJson = JSONArray()
                    postVariants.filter { it.trim().isNotEmpty() }.forEach { variantsJson.put(it.trim()) }
                    put("variants", variantsJson)
                }

                val campaignId = db.insertCampaign(
                    title = title,
                    postText = finalPostText,
                    mediaPaths = selectedMediaUris,
                    intervalSeconds = minSec,
                    extraJson = extraObj.toString()
                )

                if (campaignId <= 0L) {
                    Toast.makeText(this@PublishActivity, "❌ تعذر حفظ الحملة في قاعدة البيانات.", Toast.LENGTH_LONG).show()
                    return@launch
                }

                val svcIntent = Intent(this@PublishActivity, PublishForegroundService::class.java).apply {
                    action = PublishForegroundService.ACTION_START
                    putExtra(PublishForegroundService.EXTRA_CAMPAIGN_ID, campaignId)
                    putExtra(PublishForegroundService.EXTRA_POST_TEXT, finalPostText)
                    putStringArrayListExtra(PublishForegroundService.EXTRA_MEDIA_URIS, ArrayList(selectedMediaUris))
                    putExtra(PublishForegroundService.EXTRA_INTERVAL_SEC, minSec)
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ContextCompat.startForegroundService(this@PublishActivity, svcIntent)
                } else {
                    startService(svcIntent)
                }

                Toast.makeText(
                    this@PublishActivity,
                    "🚀 تم حفظ الحملة وبدأ النشر (${initialTasks.length()} مهمة | فاصل $minMins–$maxMins د)",
                    Toast.LENGTH_LONG
                ).show()

                startActivity(Intent(this@PublishActivity, CampaignsActivity::class.java))
                finish()
            } catch (t: Throwable) {
                btnLaunchRef?.isEnabled = true
                btnLaunchRef?.text = "🚀 إطلاق الحملة الآن (بالخلفية)"
                showCrashDetails("خطأ أثناء إطلاق الحملة", t)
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

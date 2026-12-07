package com.autofb.app.features.publish

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.autofb.app.R
import com.autofb.app.core.service.PublishForegroundService
import com.autofb.app.core.storage.FbAccount
import com.autofb.app.core.storage.LocalDbHelper
import com.autofb.app.core.storage.PostDraft
import com.autofb.app.features.campaigns.CampaignsActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

class PublishActivity : AppCompatActivity() {

    private companion object {
        const val MAX_VIDEO_BYTES = 80L * 1024L * 1024L // 80 ميجابايت
    }

    private val drafts = mutableListOf(
        PostDraft(),
        PostDraft(),
        PostDraft()
    )
    private var currentTab = 0

    private lateinit var activeAccounts: List<FbAccount>
    private val accountCheckMap = mutableMapOf<Long, CheckBox>()
    private val accountLimitMap = mutableMapOf<Long, EditText>()

    private lateinit var etPostText: TextInputEditText
    private lateinit var etLinkUrl: TextInputEditText
    private lateinit var llMediaList: LinearLayout
    private lateinit var spPostAccount: Spinner
    private lateinit var llPostAccountAssign: LinearLayout

    private lateinit var btnTab1: MaterialButton
    private lateinit var btnTab2: MaterialButton
    private lateinit var btnTab3: MaterialButton

    private val pickMediaLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) {
                handlePickedMedia(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_publish)

        val db = LocalDbHelper(this)
        activeAccounts = db.getAllAccounts().filter { it.status == "active" }
        val groups = db.getAllGroups().filter { it.isEnabled }

        etPostText = findViewById(R.id.etPostText)
        etLinkUrl = findViewById(R.id.etLinkUrl)
        llMediaList = findViewById(R.id.llMediaList)
        spPostAccount = findViewById(R.id.spPostAccount)
        llPostAccountAssign = findViewById(R.id.llPostAccountAssign)

        btnTab1 = findViewById(R.id.btnTabPost1)
        btnTab2 = findViewById(R.id.btnTabPost2)
        btnTab3 = findViewById(R.id.btnTabPost3)

        setupTabs()
        setupAccountsUI()
        setupPostAccountSpinner()
        setupOptionsToggles()

        findViewById<MaterialButton>(R.id.btnPickMedia).setOnClickListener {
            pickMediaLauncher.launch(arrayOf("image/*", "video/*"))
        }

        findViewById<TextView>(R.id.tvPublishSummary).text =
            "الحسابات النشطة: ${activeAccounts.size}  |  الكروبات المفعّلة للنشر: ${groups.size}"

        findViewById<MaterialButton>(R.id.btnLaunchCampaign).setOnClickListener {
            saveCurrentTab()

            val selectedAccounts = activeAccounts.filter { accountCheckMap[it.id]?.isChecked == true }
            if (selectedAccounts.isEmpty()) {
                Toast.makeText(this, "اختر حساب فيسبوك واحد على الأقل (✅).", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (groups.isEmpty()) {
                Toast.makeText(this, "أضف أو فعّل كروباً واحداً على الأقل.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            val hasAnyContent = drafts.any {
                it.text.isNotBlank() || it.linkUrl.isNotBlank() || it.mediaPaths.isNotEmpty()
            }
            if (!hasAnyContent) {
                Toast.makeText(this, "اكتب نص المنشور أو أضف رابطاً أو صورة/فيديو.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val name = findViewById<TextInputEditText>(R.id.etCampName).text?.toString()?.trim()
                .orEmpty().ifEmpty { "حملة سريعة" }

            val minInterval = findViewById<TextInputEditText>(R.id.etIntervalMin).text?.toString()
                ?.toIntOrNull()?.coerceAtLeast(1) ?: 2
            val maxInterval = findViewById<TextInputEditText>(R.id.etIntervalMax).text?.toString()
                ?.toIntOrNull()?.coerceAtLeast(minInterval) ?: minInterval
            val batchSize = findViewById<TextInputEditText>(R.id.etBatchSize).text?.toString()
                ?.toIntOrNull()?.coerceAtLeast(1) ?: 5
            val cdEvery = findViewById<TextInputEditText>(R.id.etCooldownEvery).text?.toString()
                ?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val cdMins = findViewById<TextInputEditText>(R.id.etCooldownMins).text?.toString()
                ?.toIntOrNull()?.coerceAtLeast(1) ?: 15

            val switchMode = if (findViewById<RadioButton>(R.id.rbSwitchRandom).isChecked) "random" else "batch"
            val postMode = when {
                findViewById<RadioButton>(R.id.rbPostRandom).isChecked -> "random_all"
                findViewById<RadioButton>(R.id.rbPostPerAccount).isChecked -> "per_account"
                else -> "single"
            }

            val addGroupName = findViewById<CheckBox>(R.id.cbAddGroupName).isChecked
            val groupPrefix = findViewById<TextInputEditText>(R.id.etGroupPrefix).text?.toString()?.trim().orEmpty()
            val antiSpam = findViewById<CheckBox>(R.id.cbAntiSpam).isChecked

            val limits = mutableMapOf<Long, Int>()
            selectedAccounts.forEach { acc ->
                val lim = accountLimitMap[acc.id]?.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                limits[acc.id] = lim
            }

            val postsArr = JSONArray()
            drafts.forEach { d ->
                val obj = JSONObject().apply {
                    put("text", d.text)
                    put("link", d.linkUrl)
                    put("media", d.mediaPaths.joinToString("|"))
                    put("account_id", d.assignedAccountId)
                }
                postsArr.put(obj)
            }

            val firstDraft = drafts.firstOrNull {
                it.text.isNotBlank() || it.linkUrl.isNotBlank() || it.mediaPaths.isNotEmpty()
            } ?: drafts[0]

            db.createCampaignWithTasks(
                name = name,
                postText = firstDraft.text,
                linkUrl = firstDraft.linkUrl,
                mediaUri = firstDraft.mediaPaths.joinToString("|"),
                accounts = selectedAccounts,
                groups = groups,
                batchSize = batchSize,
                intervalMinutes = minInterval,
                cooldownEvery = cdEvery,
                cooldownMinutes = cdMins,
                intervalMaxMinutes = maxInterval,
                accountSwitchMode = switchMode,
                accountLimits = limits,
                postsJson = postsArr.toString(),
                postMode = postMode,
                addGroupName = addGroupName,
                groupPrefix = groupPrefix,
                antiSpam = antiSpam
            )

            val svcIntent = Intent(this, PublishForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svcIntent)
            } else {
                startService(svcIntent)
            }

            Toast.makeText(this, "🚀 تم إطلاق الحملة في الخلفية!", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, CampaignsActivity::class.java))
            finish()
        }
    }

    private fun setupTabs() {
        btnTab1.setOnClickListener { switchTab(0) }
        btnTab2.setOnClickListener { switchTab(1) }
        btnTab3.setOnClickListener { switchTab(2) }
        updateTabButtonsVisual()
    }

    private fun switchTab(newIndex: Int) {
        if (newIndex == currentTab) return
        saveCurrentTab()
        currentTab = newIndex
        loadCurrentTab()
        updateTabButtonsVisual()
    }

    private fun saveCurrentTab() {
        val current = drafts[currentTab]
        val assignedId = if (activeAccounts.isNotEmpty() && spPostAccount.selectedItemPosition in activeAccounts.indices) {
            activeAccounts[spPostAccount.selectedItemPosition].id
        } else 0L

        drafts[currentTab] = current.copy(
            text = etPostText.text?.toString()?.trim().orEmpty(),
            linkUrl = etLinkUrl.text?.toString()?.trim().orEmpty(),
            assignedAccountId = assignedId
        )
    }

    private fun loadCurrentTab() {
        val d = drafts[currentTab]
        etPostText.setText(d.text)
        etLinkUrl.setText(d.linkUrl)
        val accIdx = activeAccounts.indexOfFirst { it.id == d.assignedAccountId }
        if (accIdx >= 0) spPostAccount.setSelection(accIdx)
        renderMediaList()
    }

    private fun updateTabButtonsVisual() {
        val buttons = listOf(btnTab1, btnTab2, btnTab3)
        val activeColor = ContextCompat.getColor(this, R.color.primary)
        val inactiveColor = ContextCompat.getColor(this, R.color.card_bg)
        val white = ContextCompat.getColor(this, R.color.white)
        val textPrimary = ContextCompat.getColor(this, R.color.text_primary)

        buttons.forEachIndexed { idx, btn ->
            if (idx == currentTab) {
                btn.setBackgroundColor(activeColor)
                btn.setTextColor(white)
            } else {
                btn.setBackgroundColor(inactiveColor)
                btn.setTextColor(textPrimary)
            }
        }
    }

    private fun handlePickedMedia(uri: Uri) {
        val mime = contentResolver.getType(uri).orEmpty()
        var displayName = "ملف_${System.currentTimeMillis()}"
        var fileSize = 0L

        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) displayName = cursor.getString(nameIdx) ?: displayName
                if (sizeIdx >= 0) fileSize = cursor.getLong(sizeIdx)
            }
        }

        val isVideo = mime.startsWith("video/") || displayName.lowercase().run {
            endsWith(".mp4") || endsWith(".mov") || endsWith(".mkv") || endsWith(".webm") || endsWith(".3gp")
        }

        if (isVideo && fileSize > MAX_VIDEO_BYTES) {
            Toast.makeText(this, "❌ حجم الفيديو أكبر من 80 ميجابايت! اختر فيديو أصغر.", Toast.LENGTH_LONG).show()
            return
        }

        // نسخ الملف إلى مجلد التطبيق الداخلي لضمان بقاء صلاحية القراءة بالخلفية
        val mediaDir = File(filesDir, "campaign_media").apply { if (!exists()) mkdirs() }
        val safeName = "${System.currentTimeMillis()}_${displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")}"
        val destFile = File(mediaDir, safeName)

        try {
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output)
                }
            }
            if (isVideo && destFile.length() > MAX_VIDEO_BYTES) {
                destFile.delete()
                Toast.makeText(this, "❌ حجم الفيديو أكبر من 80 ميجابايت!", Toast.LENGTH_LONG).show()
                return
            }
            drafts[currentTab].mediaPaths.add(destFile.absolutePath)
            renderMediaList()
        } catch (e: Exception) {
            Toast.makeText(this, "تعذر تجهيز الملف: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun renderMediaList() {
        llMediaList.removeAllViews()
        val paths = drafts[currentTab].mediaPaths
        if (paths.isEmpty()) return

        paths.forEachIndexed { index, path ->
            val fileName = File(path).name.substringAfter("_", File(path).name)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(16, 8, 8, 8)
                setBackgroundColor(ContextCompat.getColor(context, R.color.bg_screen))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 8 }
            }

            val tvName = TextView(this).apply {
                text = "📎 $fileName"
                textSize = 14spToFloat()
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val btnRemove = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "✕"
                setTextColor(ContextCompat.getColor(context, R.color.danger))
                minWidth = 0
                minimumWidth = 0
                setPadding(24, 0, 24, 0)
                setOnClickListener {
                    runCatching { File(path).delete() }
                    paths.removeAt(index)
                    renderMediaList()
                }
            }

            row.addView(tvName)
            row.addView(btnRemove)
            llMediaList.addView(row)
        }
    }

    private fun Int.spToFloat(): Float = this.toFloat()

    private fun setupAccountsUI() {
        val container = findViewById<LinearLayout>(R.id.llAccountsSelection)
        container.removeAllViews()

        if (activeAccounts.isEmpty()) {
            val tv = TextView(this).apply {
                text = "لا توجد حسابات نشطة حالياً."
                setTextColor(ContextCompat.getColor(context, R.color.danger))
            }
            container.addView(tv)
            return
        }

        for (acc in activeAccounts) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 10 }
            }

            val cb = CheckBox(this).apply {
                isChecked = true
                text = "✅ ${acc.fbName}"
                textSize = 15f
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnCheckedChangeListener { _, checked ->
                    text = if (checked) "✅ ${acc.fbName}" else "❌ ${acc.fbName}"
                }
            }

            val etLimit = EditText(this).apply {
                hint = "0"
                setText("0")
                inputType = InputType.TYPE_CLASS_NUMBER
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(160, LinearLayout.LayoutParams.WRAP_CONTENT)
            }

            accountCheckMap[acc.id] = cb
            accountLimitMap[acc.id] = etLimit

            row.addView(cb)
            row.addView(etLimit)
            container.addView(row)
        }
    }

    private fun setupPostAccountSpinner() {
        val names = if (activeAccounts.isNotEmpty()) activeAccounts.map { it.fbName } else listOf("لا يوجد حساب")
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
        spPostAccount.adapter = adapter
    }

    private fun setupOptionsToggles() {
        val tilBatchSize = findViewById<TextInputLayout>(R.id.tilBatchSize)
        findViewById<RadioGroup>(R.id.rgAccountSwitch).setOnCheckedChangeListener { _, checkedId ->
            tilBatchSize.visibility = if (checkedId == R.id.rbSwitchBatch) View.VISIBLE else View.GONE
        }

        findViewById<RadioGroup>(R.id.rgPostMode).setOnCheckedChangeListener { _, checkedId ->
            llPostAccountAssign.visibility = if (checkedId == R.id.rbPostPerAccount) View.VISIBLE else View.GONE
        }

        val tilGroupPrefix = findViewById<TextInputLayout>(R.id.tilGroupPrefix)
        findViewById<CheckBox>(R.id.cbAddGroupName).setOnCheckedChangeListener { _, isChecked ->
            tilGroupPrefix.visibility = if (isChecked) View.VISIBLE else View.GONE
        }
    }
}

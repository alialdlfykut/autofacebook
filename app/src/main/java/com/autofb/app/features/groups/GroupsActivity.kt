package com.autofb.app.features.groups

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.autofb.app.R
import com.autofb.app.core.storage.FbGroupItem
import com.autofb.app.core.storage.LocalDbHelper
import com.autofb.app.core.storage.SessionManager
import com.autofb.app.ui.splash.SplashActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

class GroupsActivity : AppCompatActivity() {

    private lateinit var db: LocalDbHelper
    private lateinit var llGroupsContainer: LinearLayout
    private lateinit var tvGroupsCount: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            if (!SessionManager.isVerifiedInMemory) {
                startActivity(Intent(this, SplashActivity::class.java))
                finish()
                return
            }

            setContentView(R.layout.activity_groups)
            db = LocalDbHelper.getInstance(this)
            llGroupsContainer = findViewById(R.id.llGroupsContainer)
            tvGroupsCount = findViewById(R.id.tvGroupsCount)

            findViewById<MaterialButton>(R.id.btnScrapeFromAcc).setOnClickListener {
                openAccountPickerForScraping()
            }

            findViewById<MaterialButton>(R.id.btnAddLinksManual).setOnClickListener {
                showAddLinksDialog()
            }

            renderGroups()
        } catch (t: Throwable) {
            showCrashDetails("خطأ أثناء فتح قسم المجموعات (GroupsActivity)", t)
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
            renderGroups()
        } catch (t: Throwable) {
            showCrashDetails("خطأ أثناء تحديث قائمة المجموعات", t)
        }
    }

    private fun openAccountPickerForScraping() {
        val accounts = db.getAllAccounts()
        if (accounts.isEmpty()) {
            Toast.makeText(
                this,
                "⚠️ لا توجد حسابات مضافة. أضف حسابك من قسم الحسابات أولاً.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        if (accounts.size == 1) {
            val acc = accounts.first()
            startActivity(
                Intent(this, GroupScraperActivity::class.java).apply {
                    putExtra("account_id", acc.id)
                }
            )
            return
        }

        val labels = accounts.map { acc ->
            val notePart = if (acc.note.isNotBlank()) " (${acc.note})" else ""
            val statusPart = if (acc.status == "needs_update") " [يحتاج تحديث]" else ""
            "👤 ${acc.name}$notePart$statusPart"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("اختر الحساب لسحب كروباته")
            .setItems(labels) { _, which ->
                val chosen = accounts[which]
                startActivity(
                    Intent(this, GroupScraperActivity::class.java).apply {
                        putExtra("account_id", chosen.id)
                    }
                )
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun renderGroups() {
        llGroupsContainer.removeAllViews()
        val groups = db.getAllGroups()
        val selectedCount = groups.count { it.isSelected }
        tvGroupsCount.text = "المحددة للنشر: $selectedCount من أصل ${groups.size} كروب"

        if (groups.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "لا توجد كروبات محفوظة.\nاسحب الكروبات من حسابك أو أضف روابطها يدوياً."
                textSize = 15f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                gravity = Gravity.CENTER
                setPadding(24, 60, 24, 24)
            }
            llGroupsContainer.addView(emptyTv)
            return
        }

        val actionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, 12)
        }
        val btnSelectAll = MaterialButton(this).apply {
            text = "تحديد الكل"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 8
            }
            setOnClickListener {
                groups.forEach { db.setGroupSelected(it.id, true) }
                renderGroups()
            }
        }
        val btnDeselectAll = MaterialButton(this).apply {
            text = "إلغاء الكل"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                groups.forEach { db.setGroupSelected(it.id, false) }
                renderGroups()
            }
        }
        actionBar.addView(btnSelectAll)
        actionBar.addView(btnDeselectAll)
        llGroupsContainer.addView(actionBar)

        for (grp in groups) {
            llGroupsContainer.addView(buildGroupCard(grp))
        }
    }

    private fun buildGroupCard(grp: FbGroupItem): MaterialCardView {
        val card = MaterialCardView(this).apply {
            radius = 28f
            cardElevation = 2f
            setCardBackgroundColor(ContextCompat.getColor(context, R.color.card_bg))
            strokeColor = ContextCompat.getColor(context, R.color.card_stroke)
            strokeWidth = 2
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 14 }
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(20, 16, 20, 16)
        }

        val cb = CheckBox(this).apply {
            isChecked = grp.isSelected
            setOnCheckedChangeListener { _, checked ->
                db.setGroupSelected(grp.id, checked)
                val all = db.getAllGroups()
                tvGroupsCount.text = "المحددة للنشر: ${all.count { it.isSelected }} من أصل ${all.size} كروب"
            }
        }

        val infoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = 12
            }
        }

        val tvName = TextView(this).apply {
            text = grp.name
            textSize = 15f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setTypeface(null, android.graphics.Typeface.BOLD)
        }

        val tvUrl = TextView(this).apply {
            text = grp.url
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        }

        infoCol.addView(tvName)
        infoCol.addView(tvUrl)

        val btnDel = MaterialButton(this).apply {
            text = "حذف"
            setBackgroundColor(ContextCompat.getColor(context, R.color.danger))
            setTextColor(ContextCompat.getColor(context, R.color.white))
            setOnClickListener {
                db.deleteGroup(grp.id)
                renderGroups()
            }
        }

        row.addView(cb)
        row.addView(infoCol)
        row.addView(btnDel)
        card.addView(row)
        return card
    }

    private fun showAddLinksDialog() {
        val input = EditText(this).apply {
            hint = "الصق روابط الكروبات هنا (كل رابط في سطر)"
            minLines = 5
            gravity = Gravity.TOP
            setPadding(28, 28, 28, 28)
        }

        AlertDialog.Builder(this)
            .setTitle("➕ إضافة روابط كروبات")
            .setView(input)
            .setPositiveButton("حفظ الكروبات") { _, _ ->
                val lines = input.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
                var added = 0
                for (line in lines) {
                    val gid = extractGroupId(line)
                    if (gid.isNotEmpty()) {
                        val cleanUrl = if (line.startsWith("http")) {
                            line.replace("mbasic.facebook.com", "www.facebook.com")
                                .replace("m.facebook.com", "www.facebook.com")
                        } else {
                            "https://www.facebook.com/groups/$gid/"
                        }
                        db.insertOrUpdateGroup(gid, "كروب ($gid)", cleanUrl)
                        added++
                    }
                }
                Toast.makeText(this, "تمت إضافة $added كروب بنجاح", Toast.LENGTH_SHORT).show()
                renderGroups()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun extractGroupId(raw: String): String {
        val regex = Regex("""groups/([^/?&#]+)""")
        val m = regex.find(raw)
        if (m != null) return m.groupValues[1]
        if (raw.all { it.isDigit() } && raw.length >= 5) return raw
        return ""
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

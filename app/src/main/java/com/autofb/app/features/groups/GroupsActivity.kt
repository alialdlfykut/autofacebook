package com.autofb.app.features.groups

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.autofb.app.R
import com.autofb.app.core.storage.LocalDbHelper
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.switchmaterial.SwitchMaterial

class GroupsActivity : AppCompatActivity() {

    private lateinit var db: LocalDbHelper
    private lateinit var tvCount: TextView
    private lateinit var container: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_groups)

        db = LocalDbHelper.getInstance(this)
        tvCount = findViewById(R.id.tvGroupsCount)
        container = findViewById(R.id.llGroupsContainer)

        findViewById<MaterialButton>(R.id.btnScrapeFromAcc).setOnClickListener {
            val accs = db.getAllAccounts()
            if (accs.isEmpty()) {
                Toast.makeText(this, "أضف حساب فيسبوك أولاً من قسم إدارة الحسابات.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val names = accs.map { it.name }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("اختر الحساب لسحب كروباته")
                .setItems(names) { _, which ->
                    val i = Intent(this, GroupScraperActivity::class.java)
                    i.putExtra("account_id", accs[which].id)
                    startActivity(i)
                }
                .show()
        }

        findViewById<MaterialButton>(R.id.btnAddLinksManual).setOnClickListener {
            val input = EditText(this).apply {
                hint = "الصق روابط الكروبات هنا (كل رابط بسطر)"
                minLines = 4
            }
            AlertDialog.Builder(this)
                .setTitle("إضافة روابط كروبات يدوياً")
                .setView(input)
                .setPositiveButton("إضافة") { _, _ ->
                    val lines = input.text.toString().lines()
                    var added = 0
                    for (line in lines) {
                        val parsed = parseGroupUrl(line) ?: continue
                        val (slug, cleanUrl) = parsed
                        db.insertOrUpdateGroup(slug, "كروب ($slug)", cleanUrl, "رابط يدوي")
                        added++
                    }
                    Toast.makeText(this, "تمت إضافة $added كروب.", Toast.LENGTH_SHORT).show()
                    renderGroups()
                }
                .setNegativeButton("إلغاء", null)
                .show()
        }
    }

    override fun onResume() {
        super.onResume()
        renderGroups()
    }

    private fun parseGroupUrl(raw: String): Pair<String, String>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val regex = Regex("""facebook\.com/groups/([^/?&#\s]+)""", RegexOption.IGNORE_CASE)
        val match = regex.find(trimmed)
        val slug = match?.groupValues?.getOrNull(1)?.trim()
            ?: trimmed.takeIf { !it.contains(" ") && !it.contains("/") && it.length >= 3 }
            ?: return null
        val bad = setOf("joins", "feed", "discover", "create", "search", "notifications", "category")
        if (slug.lowercase() in bad) return null
        return slug to "https://m.facebook.com/groups/$slug"
    }

    private fun renderGroups() {
        val groups = db.getAllGroups()
        val enabledCnt = groups.count { it.isSelected }
        tvCount.text = "إجمالي الكروبات: ${groups.size} (المفعّلة للنشر: $enabledCnt)"

        container.removeAllViews()
        if (groups.isEmpty()) {
            val empty = TextView(this).apply {
                text = "لا توجد كروبات محفوظة بعد.\nاستخدم زر (سحب من حساب) أو (إضافة روابط)."
                gravity = Gravity.CENTER
                setPadding(0, 60, 0, 0)
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            }
            container.addView(empty)
            return
        }

        for (g in groups) {
            val card = MaterialCardView(this).apply {
                radius = 32f
                cardElevation = 2f
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.card_bg))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 18 }
            }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(32, 24, 24, 24)
            }

            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val tvName = TextView(this).apply {
                text = g.name
                textSize = 15f
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val tvType = TextView(this).apply {
                text = if (g.category == "رابط يدوي") "كروب رابط يدوي" else "كروب حساب (${g.category})"
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            }
            infoCol.addView(tvName)
            infoCol.addView(tvType)

            val sw = SwitchMaterial(this).apply {
                isChecked = g.isSelected
                setOnCheckedChangeListener { _, isChecked ->
                    db.setGroupSelected(g.id, isChecked)
                    val newCnt = db.getAllGroups().count { it.isSelected }
                    tvCount.text = "إجمالي الكروبات: ${groups.size} (المفعّلة للنشر: $newCnt)"
                }
            }

            val btnDel = TextView(this).apply {
                text = "🗑"
                textSize = 18f
                setPadding(24, 12, 12, 12)
                setOnClickListener {
                    db.deleteGroup(g.id)
                    renderGroups()
                }
            }

            row.addView(infoCol)
            row.addView(sw)
            row.addView(btnDel)
            card.addView(row)
            container.addView(card)
        }
    }
}

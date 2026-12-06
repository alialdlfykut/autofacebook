package com.autofb.app.features.settings

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import com.autofb.app.R
import com.autofb.app.core.updater.AppUpdater
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

class SettingsActivity : AppCompatActivity() {

    companion object {
        private const val PREF_NAME = "autofb_ui_prefs"
        private const val KEY_THEME = "theme_mode"

        fun applySavedTheme(context: Context) {
            val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            val mode = prefs.getInt(KEY_THEME, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
            AppCompatDelegate.setDefaultNightMode(mode)
        }
    }

    @SuppressLint("BatteryLife")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val currentVer = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(context, R.color.bg_screen))
            setPadding(36, 36, 36, 36)
        }

        val tvTitle = TextView(this).apply {
            text = "⚙️ الإعدادات والتحديثات"
            textSize = 22f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setPadding(0, 0, 0, 28)
        }
        root.addView(tvTitle)

        // بطاقة المظهر (تطبيق فوري)
        root.addView(buildSectionCard("🌗 المظهر (تطبيق فوري)") { box ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(makeActionBtn("☀️ نهاري") { saveAndApplyTheme(AppCompatDelegate.MODE_NIGHT_NO) })
            row.addView(makeActionBtn("🌙 ليلي", 12) { saveAndApplyTheme(AppCompatDelegate.MODE_NIGHT_YES) })
            row.addView(makeActionBtn("📱 تلقائي", 12) { saveAndApplyTheme(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM) })
            box.addView(row)
        })

        // بطاقة اللغة (تطبيق فوري)
        root.addView(buildSectionCard("🌐 اللغة / Language (تطبيق فوري)") { box ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(makeActionBtn("العربية") {
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("ar"))
            })
            row.addView(makeActionBtn("English", 16) {
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("en"))
            })
            box.addView(row)
        })

        // بطاقة التحديث التلقائي
        root.addView(buildSectionCard("🚀 تحديث التطبيق (الإصدار الحالي: $currentVer)") { box ->
            val btnCheck = MaterialButton(this).apply {
                text = "🔄 فحص التحديثات الآن"
                setOnClickListener {
                    AppUpdater.checkForUpdate(this@SettingsActivity, manual = true)
                }
            }
            box.addView(btnCheck)
        })

        // بطاقة البطارية
        root.addView(buildSectionCard("🔋 استمرار النشر بالخلفية") { box ->
            val btnBat = MaterialButton(this).apply {
                text = "⚡ استثناء من تحسين البطارية"
                setOnClickListener {
                    try {
                        val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                            data = Uri.parse("package:$packageName")
                        }
                        startActivity(i)
                    } catch (_: Exception) {
                        Toast.makeText(context, "يمكنك تفعيل الاستثناء من إعدادات البطارية في الموبايل.", Toast.LENGTH_LONG).show()
                    }
                }
            }
            box.addView(btnBat)
        })

        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)
    }

    private fun saveAndApplyTheme(mode: Int) {
        getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit().putInt(KEY_THEME, mode).apply()
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    private fun makeActionBtn(label: String, marginStartPx: Int = 0, onClick: () -> Unit): MaterialButton {
        return MaterialButton(this).apply {
            text = label
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply { marginStart = marginStartPx }
            setOnClickListener { onClick() }
        }
    }

    private fun buildSectionCard(title: String, contentBuilder: (LinearLayout) -> Unit): MaterialCardView {
        val card = MaterialCardView(this).apply {
            radius = 32f
            cardElevation = 3f
            setCardBackgroundColor(ContextCompat.getColor(context, R.color.card_bg))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 24 }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 28, 32, 28)
        }
        val tv = TextView(this).apply {
            text = title
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setPadding(0, 0, 0, 16)
        }
        box.addView(tv)
        contentBuilder(box)
        card.addView(box)
        return card
    }
}

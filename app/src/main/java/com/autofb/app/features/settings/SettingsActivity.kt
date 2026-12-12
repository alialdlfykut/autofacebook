package com.autofb.app.features.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import com.autofb.app.R
import com.autofb.app.core.storage.BackupManager
import com.autofb.app.core.updater.AppUpdater
import com.google.android.material.button.MaterialButton

class SettingsActivity : AppCompatActivity() {

    companion object {
        private const val PREFS_NAME = "autofb_settings"
        private const val KEY_THEME = "theme_mode"

        fun applySavedTheme(context: Context) {
            runCatching {
                val mode = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getInt(KEY_THEME, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
                AppCompatDelegate.setDefaultNightMode(mode)
            }
        }
    }

    private var waitingBatteryReturn = false
    private var tvBatteryStatus: TextView? = null

    private val restoreLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            runCatching {
                BackupManager.restoreBackupFromUri(this, uri).fold(
                    onSuccess = {
                        Toast.makeText(
                            this,
                            "✅ تمت استعادة قاعدة البيانات بنجاح. أعد فتح التطبيق لتحديث القوائم.",
                            Toast.LENGTH_LONG
                        ).show()
                    },
                    onFailure = { err ->
                        Toast.makeText(this, "❌ فشل الاستعادة: ${err.message}", Toast.LENGTH_LONG).show()
                    }
                )
            }.onFailure { err ->
                Toast.makeText(this, "❌ خطأ في مدير النسخ الاحتياطي: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            setContentView(R.layout.activity_settings)

            findViewById<MaterialButton?>(R.id.btnThemeLight)?.setOnClickListener {
                saveTheme(AppCompatDelegate.MODE_NIGHT_NO)
            }
            findViewById<MaterialButton?>(R.id.btnThemeDark)?.setOnClickListener {
                saveTheme(AppCompatDelegate.MODE_NIGHT_YES)
            }
            findViewById<MaterialButton?>(R.id.btnThemeSystem)?.setOnClickListener {
                saveTheme(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
            }

            val tvVersion = findViewById<TextView?>(R.id.tvCurrentVersion)
            val versionName = runCatching {
                packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0"
            }.getOrDefault("1.0")
            tvVersion?.text = "الإصدار الحالي: $versionName"

            findViewById<MaterialButton?>(R.id.btnCheckUpdate)?.setOnClickListener {
                AppUpdater.checkForUpdate(this, manual = true)
            }

            val btnBattery = findViewById<MaterialButton?>(R.id.btnIgnoreBattery)
            tvBatteryStatus = TextView(this).apply {
                textSize = 13f
                setPadding(4, 10, 4, 4)
            }
            (btnBattery?.parent as? LinearLayout)?.addView(tvBatteryStatus)

            btnBattery?.setOnClickListener {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (pm?.isIgnoringBatteryOptimizations(packageName) == true) {
                    updateBatteryStatusLabel()
                    Toast.makeText(this, "✅ استثناء البطارية مفعّل مسبقاً.", Toast.LENGTH_SHORT).show()
                } else {
                    waitingBatteryReturn = true
                    runCatching {
                        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                            data = Uri.parse("package:$packageName")
                        })
                    }.onFailure {
                        waitingBatteryReturn = false
                        Toast.makeText(this, "تعذر فتح إعدادات البطارية تلقائياً.", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            (btnBattery?.parent as? LinearLayout)?.let { parent ->
                val btnBackup = MaterialButton(this).apply {
                    text = "💾 نسخ احتياطي لقاعدة البيانات"
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = 16 }
                    setOnClickListener {
                        runCatching {
                            BackupManager.exportBackupToDownloads(this@SettingsActivity).fold(
                                onSuccess = { path ->
                                    Toast.makeText(this@SettingsActivity, "✅ تم حفظ النسخة في:\n$path", Toast.LENGTH_LONG).show()
                                },
                                onFailure = { err ->
                                    Toast.makeText(this@SettingsActivity, "❌ فشل النسخ الاحتياطي: ${err.message}", Toast.LENGTH_LONG).show()
                                }
                            )
                        }.onFailure { err ->
                            Toast.makeText(this@SettingsActivity, "❌ خطأ: ${err.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }

                val btnRestore = MaterialButton(this).apply {
                    text = "♻️ استعادة نسخة احتياطية"
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = 10 }
                    setOnClickListener {
                        restoreLauncher.launch(arrayOf("*/*"))
                    }
                }

                parent.addView(btnBackup)
                parent.addView(btnRestore)
            }

            updateBatteryStatusLabel()
        } catch (t: Throwable) {
            showCrashDetails("خطأ أثناء فتح الإعدادات (SettingsActivity)", t)
        }
    }

    override fun onResume() {
        super.onResume()
        runCatching {
            updateBatteryStatusLabel()
            if (waitingBatteryReturn) {
                waitingBatteryReturn = false
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                val enabled = pm?.isIgnoringBatteryOptimizations(packageName) == true
                Toast.makeText(
                    this,
                    if (enabled) "✅ تم تفعيل استثناء تحسين البطارية بنجاح" else "⚠️ لم يتم تفعيل استثناء تحسين البطارية بعد",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun updateBatteryStatusLabel() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val enabled = pm?.isIgnoringBatteryOptimizations(packageName) == true
        tvBatteryStatus?.text = if (enabled) {
            "حالة البطارية: ✅ مستثنى من القيود (لن يتوقف بالخلفية)"
        } else {
            "حالة البطارية: ⚠️ غير مستثنى (اضغط الزر أعلاه لتفعيله)"
        }
        tvBatteryStatus?.setTextColor(
            ContextCompat.getColor(this, if (enabled) R.color.success else R.color.warning)
        )
    }

    private fun saveTheme(mode: Int) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_THEME, mode)
            .apply()
        AppCompatDelegate.setDefaultNightMode(mode)
        Toast.makeText(this, "✅ تم حفظ مظهر التطبيق.", Toast.LENGTH_SHORT).show()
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

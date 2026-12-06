package com.autofb.app.core.updater

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

object AppUpdater {

    private const val CONFIG_URL = "https://alialdlfy1-arabic-books.hf.space/api/config"

    fun checkForUpdate(activity: Activity, manual: Boolean = false) {
        if (manual) {
            Toast.makeText(activity, "⏳ جاري فحص التحديثات...", Toast.LENGTH_SHORT).show()
        }
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val conn = (URL(CONFIG_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 8000
                }
                if (conn.responseCode != 200) {
                    if (manual) withContext(Dispatchers.Main) {
                        Toast.makeText(activity, "تعذر الاتصال بسيرفر التحديثات.", Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }
                val body = conn.inputStream.bufferedReader().readText()
                val json = JSONObject(body)
                if (!json.optBoolean("ok", false)) return@launch

                val latestVer = json.optString("latest_version", "").trim()
                val minVer = json.optString("min_version", "").trim()
                val downloadUrl = json.optString("download_url", "").trim()

                val currentVer = try {
                    activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "1.0.0"
                } catch (_: Exception) {
                    "1.0.0"
                }

                if (latestVer.isNotEmpty() && downloadUrl.isNotEmpty() && compareVersions(latestVer, currentVer) > 0) {
                    val isForced = minVer.isNotEmpty() && compareVersions(minVer, currentVer) > 0
                    withContext(Dispatchers.Main) {
                        if (!activity.isFinishing) {
                            showUpdateDialog(activity, currentVer, latestVer, downloadUrl, isForced)
                        }
                    }
                } else if (manual) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(activity, "✅ تطبيقك محدّث لآخر إصدار ($currentVer).", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (_: Exception) {
                if (manual) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(activity, "فشل فحص التحديثات، تحقق من الإنترنت.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun showUpdateDialog(
        activity: Activity,
        currentVer: String,
        latestVer: String,
        downloadUrl: String,
        isForced: Boolean
    ) {
        val builder = AlertDialog.Builder(activity)
            .setTitle("🚀 يتوفر تحديث جديد ($latestVer)")
            .setMessage(
                "إصدارك الحالي: $currentVer\n" +
                "الإصدار الجديد: $latestVer\n\n" +
                "اضغط (تحديث الآن) لتحميل التحديث وتثبيته مباشرة بدون فقدان حساباتك أو كروباتك."
            )
            .setCancelable(!isForced)
            .setPositiveButton("⬇️ تحديث الآن") { _, _ ->
                downloadAndInstall(activity, downloadUrl)
            }

        if (!isForced) {
            builder.setNegativeButton("لاحقاً", null)
        }
        builder.show()
    }

    private fun downloadAndInstall(activity: Activity, downloadUrl: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(activity, "يرجى تفعيل خيار السماح بتثبيت التطبيقات ثم العودة.", Toast.LENGTH_LONG).show()
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${activity.packageName}")
            }
            activity.startActivity(intent)
            return
        }

        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 40, 60, 40)
        }
        val tvStatus = TextView(activity).apply {
            text = "جاري تحميل التحديث... 0%"
            textSize = 15f
        }
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false
            max = 100
            progress = 0
        }
        layout.addView(tvStatus)
        layout.addView(progressBar)

        val dlg = AlertDialog.Builder(activity)
            .setTitle("⬇️ جاري تحميل التحديث")
            .setView(layout)
            .setCancelable(false)
            .create()
        dlg.show()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val outDir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: activity.cacheDir
                val apkFile = File(outDir, "autofb_update.apk")
                if (apkFile.exists()) apkFile.delete()

                val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 15000
                    readTimeout = 30000
                }
                val totalLen = conn.contentLength
                conn.inputStream.use { input ->
                    FileOutputStream(apkFile).use { output ->
                        val buf = ByteArray(8192)
                        var downloaded = 0L
                        var read: Int
                        while (input.read(buf).also { read = it } != -1) {
                            output.write(buf, 0, read)
                            downloaded += read
                            if (totalLen > 0) {
                                val pct = ((downloaded * 100) / totalLen).toInt().coerceIn(0, 100)
                                withContext(Dispatchers.Main) {
                                    progressBar.progress = pct
                                    tvStatus.text = "جاري تحميل التحديث... $pct%"
                                }
                            }
                        }
                    }
                }

                withContext(Dispatchers.Main) {
                    dlg.dismiss()
                    installApk(activity, apkFile)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    dlg.dismiss()
                    Toast.makeText(activity, "فشل تحميل التحديث: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun installApk(activity: Activity, apkFile: File) {
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activity.startActivity(intent)
    }

    private fun compareVersions(v1: String, v2: String): Int {
        val p1 = v1.split(".").map { it.toIntOrNull() ?: 0 }
        val p2 = v2.split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(p1.size, p2.size)
        for (i in 0 until maxLen) {
            val a = p1.getOrElse(i) { 0 }
            val b = p2.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return 0
    }
}

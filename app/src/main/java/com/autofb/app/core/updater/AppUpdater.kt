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
import com.autofb.app.core.api.ApiClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

object AppUpdater {

    /**
     * فحص التحديثات من داخل الواجهة الرئيسية أو الإعدادات (تلقائي أو يدوي)
     */
    fun checkForUpdate(activity: Activity, manual: Boolean = false) {
        if (manual) {
            Toast.makeText(activity, "⏳ جاري فحص التحديثات...", Toast.LENGTH_SHORT).show()
        }
        CoroutineScope(Dispatchers.Main).launch {
            val json = ApiClient.fetchConfig()
            if (!json.optBoolean("ok", false)) {
                if (manual) {
                    val err = json.optString("error", "تعذر الاتصال بسيرفر التحديثات.")
                    Toast.makeText(activity, err, Toast.LENGTH_LONG).show()
                }
                return@launch
            }

            val latestVer = json.optString("latest_version", "").trim()
            val minVer = json.optString("min_version", "").trim()
            val downloadUrl = json.optString("download_url", "").trim()
            val currentVer = getInstalledVersionName(activity)

            if (latestVer.isNotEmpty() && downloadUrl.isNotEmpty() && compareVersions(latestVer, currentVer) > 0) {
                val isForced = minVer.isNotEmpty() && compareVersions(minVer, currentVer) > 0
                if (!activity.isFinishing) {
                    showUpdateDialog(
                        activity = activity,
                        currentVer = currentVer,
                        latestVer = latestVer,
                        downloadUrl = downloadUrl,
                        isForced = isForced,
                        onDismissedWithoutUpdate = null
                    )
                }
            } else if (manual && !activity.isFinishing) {
                Toast.makeText(activity, "✅ تطبيقك محدّث لآخر إصدار ($currentVer).", Toast.LENGTH_LONG).show()
            }
        }
    }

    /**
     * فحص التحديثات في شاشة البداية (SplashActivity) قبل طلب الكود أو الدخول للتطبيق.
     * يُرجع true إذا كان هناك تحديث قيد التنفيذ/الإجبار ويجب إيقاف الانتقال للشاشة التالية.
     */
    suspend fun handleSplashConfig(activity: Activity, cfg: JSONObject): Boolean {
        val latestVer = cfg.optString("latest_version", "").trim()
        val minVer = cfg.optString("min_version", "").trim()
        val downloadUrl = cfg.optString("download_url", "").trim()
        val currentVer = getInstalledVersionName(activity)

        if (latestVer.isEmpty() || downloadUrl.isEmpty() || compareVersions(latestVer, currentVer) <= 0) {
            return false
        }

        val isForced = minVer.isNotEmpty() && compareVersions(minVer, currentVer) > 0
        val decision = CompletableDeferred<Boolean>()

        withContext(Dispatchers.Main) {
            if (activity.isFinishing) {
                if (!decision.isCompleted) decision.complete(false)
                return@withContext
            }
            showUpdateDialog(
                activity = activity,
                currentVer = currentVer,
                latestVer = latestVer,
                downloadUrl = downloadUrl,
                isForced = isForced,
                onStartUpdate = {
                    if (!decision.isCompleted) decision.complete(true)
                },
                onDismissedWithoutUpdate = {
                    if (!decision.isCompleted) decision.complete(false)
                }
            )
        }

        return decision.await()
    }

    private fun getInstalledVersionName(activity: Activity): String {
        return try {
            activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
        }
    }

    private fun showUpdateDialog(
        activity: Activity,
        currentVer: String,
        latestVer: String,
        downloadUrl: String,
        isForced: Boolean,
        onStartUpdate: (() -> Unit)? = null,
        onDismissedWithoutUpdate: (() -> Unit)? = null
    ) {
        val title = if (isForced) {
            "🚨 تحديث إجباري مطلوب ($latestVer)"
        } else {
            "🚀 يتوفر تحديث جديد ($latestVer)"
        }

        val msg = buildString {
            appendLine("إصدارك الحالي: $currentVer")
            appendLine("الإصدار الجديد: $latestVer")
            appendLine()
            if (isForced) {
                append("هذا التحديث ضروري لمواصلة العمل. اضغط (تحديث الآن) لتحميله وتثبيته مباشرة فوق النسخة الحالية بدون فقدان بياناتك.")
            } else {
                append("اضغط (تحديث الآن) لتحميل التحديث وتثبيته مباشرة فوق النسخة الحالية بدون فقدان حساباتك أو كروباتك.")
            }
        }

        val builder = AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(msg)
            .setCancelable(!isForced)
            .setPositiveButton("⬇️ تحديث الآن") { _, _ ->
                onStartUpdate?.invoke()
                ensurePermissionAndDownload(activity, downloadUrl, isForced, onDismissedWithoutUpdate)
            }

        if (!isForced) {
            builder.setNegativeButton("لاحقاً") { _, _ ->
                onDismissedWithoutUpdate?.invoke()
            }
            builder.setOnCancelListener {
                onDismissedWithoutUpdate?.invoke()
            }
        }

        builder.show()
    }

    private fun ensurePermissionAndDownload(
        activity: Activity,
        downloadUrl: String,
        isForced: Boolean,
        onDismissedWithoutUpdate: (() -> Unit)?
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            val permDialog = AlertDialog.Builder(activity)
                .setTitle("🔐 إذن تثبيت التحديثات")
                .setMessage("يرجى تفعيل خيار (السماح من هذا المصدر) للتطبيق من الإعدادات، ثم الرجوع والضغط على (بدء التحميل الآن).")
                .setCancelable(!isForced)
                .setPositiveButton("⚙️ فتح الإعدادات") { _, _ ->
                    val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                        data = Uri.parse("package:${activity.packageName}")
                    }
                    activity.startActivity(intent)
                    showResumeAfterPermissionDialog(activity, downloadUrl, isForced, onDismissedWithoutUpdate)
                }

            if (!isForced) {
                permDialog.setNegativeButton("لاحقاً") { _, _ ->
                    onDismissedWithoutUpdate?.invoke()
                }
            }
            permDialog.show()
            return
        }

        downloadAndInstall(activity, downloadUrl, isForced, onDismissedWithoutUpdate)
    }

    private fun showResumeAfterPermissionDialog(
        activity: Activity,
        downloadUrl: String,
        isForced: Boolean,
        onDismissedWithoutUpdate: (() -> Unit)?
    ) {
        if (activity.isFinishing) return
        val dlg = AlertDialog.Builder(activity)
            .setTitle("⬇️ جاهز لتحميل التحديث")
            .setMessage("بعد تفعيل إذن التثبيت، اضغط على الزر أدناه لبدء تحميل وتثبيت التحديث فوراً.")
            .setCancelable(!isForced)
            .setPositiveButton("⬇️ بدء التحميل الآن") { _, _ ->
                ensurePermissionAndDownload(activity, downloadUrl, isForced, onDismissedWithoutUpdate)
            }

        if (!isForced) {
            dlg.setNegativeButton("لاحقاً") { _, _ ->
                onDismissedWithoutUpdate?.invoke()
            }
        }
        dlg.show()
    }

    private fun downloadAndInstall(
        activity: Activity,
        downloadUrl: String,
        isForced: Boolean,
        onDismissedWithoutUpdate: (() -> Unit)?
    ) {
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 40, 60, 40)
        }
        val tvStatus = TextView(activity).apply {
            text = "جاري الاتصال وبدء تحميل التحديث..."
            textSize = 15f
            setPadding(0, 0, 0, 20)
        }
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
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

                val conn = openConnectionWithRedirects(downloadUrl)
                val respCode = conn.responseCode
                if (respCode !in 200..299) {
                    throw IllegalStateException("فشل التحميل من الرابط (HTTP $respCode)")
                }

                val totalLen = conn.contentLengthLong
                conn.inputStream.use { input ->
                    FileOutputStream(apkFile).use { output ->
                        val buf = ByteArray(8192)
                        var downloaded = 0L
                        var read: Int
                        while (input.read(buf).also { read = it } != -1) {
                            output.write(buf, 0, read)
                            downloaded += read
                            if (totalLen > 0L) {
                                val pct = ((downloaded * 100L) / totalLen).toInt().coerceIn(0, 100)
                                withContext(Dispatchers.Main) {
                                    progressBar.isIndeterminate = false
                                    progressBar.progress = pct
                                    tvStatus.text = "جاري تحميل التحديث... $pct%"
                                }
                            } else {
                                val kb = downloaded / 1024L
                                withContext(Dispatchers.Main) {
                                    tvStatus.text = "جاري تحميل التحديث... ($kb KB)"
                                }
                            }
                        }
                    }
                }
                conn.disconnect()

                withContext(Dispatchers.Main) {
                    dlg.dismiss()
                    installApk(activity, apkFile)
                    if (isForced && !activity.isFinishing) {
                        AlertDialog.Builder(activity)
                            .setTitle("✅ اكتمل تحميل التحديث")
                            .setMessage("يرجى إتمام تثبيت التحديث من شاشة النظام للاستمرار.")
                            .setCancelable(false)
                            .setPositiveButton("📲 تثبيت التحديث") { _, _ ->
                                installApk(activity, apkFile)
                            }
                            .show()
                    } else {
                        onDismissedWithoutUpdate?.invoke()
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    dlg.dismiss()
                    if (activity.isFinishing) return@withContext
                    val errDlg = AlertDialog.Builder(activity)
                        .setTitle("⚠️ تعذر تحميل التحديث")
                        .setMessage("السبب: ${e.message ?: "خطأ في الاتصال"}")
                        .setCancelable(!isForced)
                        .setPositiveButton("🔄 إعادة المحاولة") { _, _ ->
                            downloadAndInstall(activity, downloadUrl, isForced, onDismissedWithoutUpdate)
                        }
                    if (!isForced) {
                        errDlg.setNegativeButton("متابعة بدون تحديث") { _, _ ->
                            onDismissedWithoutUpdate?.invoke()
                        }
                    }
                    errDlg.show()
                }
            }
        }
    }

    private fun openConnectionWithRedirects(startUrl: String): HttpURLConnection {
        var currentUrl = startUrl
        var redirects = 0
        while (redirects < 6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 25000
                readTimeout = 45000
                setRequestProperty("User-Agent", "AutoFB-Android/1.0")
                setRequestProperty("Accept", "*/*")
            }
            val code = conn.responseCode
            if (code in 301..308) {
                val loc = conn.getHeaderField("Location") ?: break
                conn.disconnect()
                currentUrl = URL(URL(currentUrl), loc).toString()
                redirects++
            } else {
                return conn
            }
        }
        return (URL(currentUrl).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 25000
            readTimeout = 45000
            setRequestProperty("User-Agent", "AutoFB-Android/1.0")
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
        val clean1 = v1.trim().removePrefix("v").removePrefix("V").substringBefore("-")
        val clean2 = v2.trim().removePrefix("v").removePrefix("V").substringBefore("-")
        val p1 = clean1.split(".").map { it.toIntOrNull() ?: 0 }
        val p2 = clean2.split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(p1.size, p2.size)
        for (i in 0 until maxLen) {
            val a = p1.getOrElse(i) { 0 }
            val b = p2.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return 0
    }
}

package com.autofb.app.core.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.app.NotificationCompat
import com.autofb.app.R
import com.autofb.app.core.storage.FbAccountItem
import com.autofb.app.core.storage.FbGroupItem
import com.autofb.app.core.storage.LocalDbHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class PublishForegroundService : Service() {

    companion object {
        const val ACTION_START = "com.autofb.app.ACTION_START_PUBLISH"
        const val ACTION_STOP = "com.autofb.app.ACTION_STOP_PUBLISH"
        const val EXTRA_CAMPAIGN_ID = "campaign_id"
        const val EXTRA_POST_TEXT = "post_text"
        const val EXTRA_MEDIA_URIS = "media_uris"
        const val EXTRA_INTERVAL_SEC = "interval_sec"

        private const val CHANNEL_ID = "autofb_publish_channel"
        private const val NOTIF_ID = 4041
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var workerJob: Job? = null
    private lateinit var db: LocalDbHelper
    private var hiddenWebView: WebView? = null

    private data class IdentityTask(
        val label: String,
        val pageId: String? // null = الحساب الشخصي، غير null = النشر بهوية الصفحة
    )

    private sealed class PostOutcome {
        object Success : PostOutcome()
        data class AccountFatalError(val reason: String) : PostOutcome()
        data class GroupMinorError(val reason: String) : PostOutcome()
    }

    override fun onCreate() {
        super.onCreate()
        db = LocalDbHelper.getInstance(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopEverything("تم إيقاف الحملة يدوياً")
            return START_NOT_STICKY
        }

        val campaignId = intent?.getLongExtra(EXTRA_CAMPAIGN_ID, 0L) ?: 0L
        val postText = intent?.getStringExtra(EXTRA_POST_TEXT) ?: ""
        val intervalSec = intent?.getIntExtra(EXTRA_INTERVAL_SEC, 30) ?: 30

        startForeground(NOTIF_ID, buildNotification("جاري تجهيز طابور النشر المتتابع..."))

        workerJob?.cancel()
        workerJob = serviceScope.launch {
            runSequentialQueue(campaignId, postText, intervalSec)
        }

        return START_NOT_STICKY
    }

    private suspend fun runSequentialQueue(
        campaignId: Long,
        postText: String,
        intervalSec: Int
    ) {
        val groups = withContext(Dispatchers.IO) { db.getSelectedGroups() }
        val accountsQueue = withContext(Dispatchers.IO) {
            db.getAllAccounts().filter { acc ->
                acc.status != "needs_update" && (acc.publishPersonal || acc.pages.any { it.isEnabled })
            }
        }

        var successTotal = 0
        var failTotal = 0

        try {
            for ((accIndex, account) in accountsQueue.withIndex()) {
                // بناء مهام هذا الحساب فقط (الحساب الشخصي إذا ON + الصفحات التي حالتها ON)
                val identities = mutableListOf<IdentityTask>()
                if (account.publishPersonal) {
                    identities.add(IdentityTask(label = "الحساب الشخصي (${account.name})", pageId = null))
                }
                for (page in account.pages.filter { it.isEnabled }) {
                    identities.add(IdentityTask(label = "صفحة: ${page.pageName}", pageId = page.pageId))
                }
                if (identities.isEmpty()) continue

                updateNotification("فتح الحساب (${accIndex + 1}/${accountsQueue.size}): ${account.name}")

                // 1. فتح جلسة هذا الحساب فقط وحقن كوكيزه
                openIsolatedSession(account)

                var accountAborted = false

                // 2. إكمال نشر الحساب الشخصي وصفحاته المفعّلة بالتتابع
                for (identity in identities) {
                    if (accountAborted) break

                    for (group in groups) {
                        if (accountAborted) break

                        updateNotification("${account.name} ➔ ${identity.label} ➔ ${group.name}")
                        val outcome = publishSinglePost(account, identity, group, postText)

                        when (outcome) {
                            is PostOutcome.Success -> {
                                successTotal++
                                withContext(Dispatchers.IO) {
                                    db.addPublishLog(
                                        campaignId,
                                        account.name,
                                        identity.label,
                                        group.name,
                                        "success",
                                        "تم النشر بنجاح"
                                    )
                                    db.updateCampaignProgress(campaignId, "running", successTotal, failTotal)
                                }
                                delay(intervalSec * 1000L)
                            }

                            is PostOutcome.GroupMinorError -> {
                                failTotal++
                                withContext(Dispatchers.IO) {
                                    db.addPublishLog(
                                        campaignId,
                                        account.name,
                                        identity.label,
                                        group.name,
                                        "failed",
                                        outcome.reason
                                    )
                                    db.updateCampaignProgress(campaignId, "running", successTotal, failTotal)
                                }
                                delay(5000L)
                            }

                            is PostOutcome.AccountFatalError -> {
                                // إيقاف فوري لهذا الحساب وصفحاته وطلب تحديثه، ثم الانتقال للتالي
                                failTotal++
                                accountAborted = true
                                withContext(Dispatchers.IO) {
                                    db.markAccountNeedsUpdate(account.id, outcome.reason)
                                    db.addPublishLog(
                                        campaignId,
                                        account.name,
                                        identity.label,
                                        group.name,
                                        "account_stopped",
                                        "⚠️ توقف الحساب ويحتاج تحديث: ${outcome.reason}"
                                    )
                                    db.updateCampaignProgress(campaignId, "running", successTotal, failTotal)
                                }
                                updateNotification("⚠️ توقف (${account.name}) لوجود خطأ/حظر — جاري الانتقال للحساب التالي")
                            }
                        }
                    }
                }

                // 3. إغلاق الحساب الحالي وتصفير الكوكيز تماماً قبل الانتقال للحساب التالي
                closeAndWipeSession()

                if (accIndex < accountsQueue.lastIndex) {
                    updateNotification("تم إغلاق (${account.name}) — تبريد 12 ثانية قبل فتح الحساب التالي...")
                    delay(12_000L)
                }
            }

            withContext(Dispatchers.IO) {
                db.updateCampaignProgress(campaignId, "completed", successTotal, failTotal)
            }
            updateNotification("✅ اكتمل الطابور: نجح $successTotal | فشل $failTotal")
            delay(3000L)
        } catch (_: CancellationException) {
            withContext(Dispatchers.IO) {
                db.updateCampaignProgress(campaignId, "stopped", successTotal, failTotal)
            }
        } finally {
            closeAndWipeSession()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun openIsolatedSession(account: FbAccountItem) {
        closeAndWipeSession()

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        for (part in account.cookies.split(";")) {
            val trimmed = part.trim()
            if (trimmed.contains("=")) {
                cm.setCookie("https://.facebook.com", "$trimmed; Domain=.facebook.com; Path=/")
                cm.setCookie("https://m.facebook.com", "$trimmed; Path=/")
                cm.setCookie("https://mbasic.facebook.com", "$trimmed; Path=/")
            }
        }
        cm.flush()

        hiddenWebView = WebView(applicationContext).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString =
                "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        }
        delay(1200L)
    }

    private suspend fun closeAndWipeSession() {
        try {
            hiddenWebView?.stopLoading()
            hiddenWebView?.loadUrl("about:blank")
            hiddenWebView?.clearHistory()
            hiddenWebView?.clearCache(true)
            hiddenWebView?.destroy()
        } catch (_: Exception) { }
        hiddenWebView = null

        val done = CompletableDeferred<Unit>()
        val cm = CookieManager.getInstance()
        cm.removeAllCookies {
            cm.flush()
            done.complete(Unit)
        }
        withTimeoutOrNull(3000L) { done.await() }
    }

    private suspend fun publishSinglePost(
        account: FbAccountItem,
        identity: IdentityTask,
        group: FbGroupItem,
        postText: String
    ): PostOutcome {
        val wv = hiddenWebView ?: return PostOutcome.AccountFatalError("تعذر تهيئة متصفح الجلسة")
        val targetUrl = if (group.url.startsWith("http")) {
            group.url.replace("www.facebook.com", "mbasic.facebook.com")
                .replace("m.facebook.com", "mbasic.facebook.com")
        } else {
            "https://mbasic.facebook.com/groups/${group.groupId}"
        }

        val pageResult = withTimeoutOrNull(25_000L) {
            val deferred = CompletableDeferred<PostOutcome>()
            var submitted = false

            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    val u = url ?: ""
                    if (u.contains("login.php") || u.contains("checkpoint") || u.contains("recover")) {
                        if (!deferred.isCompleted) {
                            deferred.complete(
                                PostOutcome.AccountFatalError("انتهت صلاحية الجلسة أو الحساب مقيد (Checkpoint)")
                            )
                        }
                        return
                    }

                    if (!submitted) {
                        submitted = true
                        val escapedText = postText
                            .replace("\\", "\\\\")
                            .replace("\"", "\\\"")
                            .replace("\n", "\\n")
                        val pageIdVal = identity.pageId ?: ""

                        Handler(Looper.getMainLooper()).postDelayed({
                            view?.evaluateJavascript(
                                """
                                (function() {
                                    var bodyTxt = (document.body.innerText || '').toLowerCase();
                                    if (bodyTxt.indexOf('تم حظرك') !== -1 || bodyTxt.indexOf('you\'re temporarily blocked') !== -1 ||
                                        bodyTxt.indexOf('account has been locked') !== -1 || bodyTxt.indexOf('تم قفل حسابك') !== -1) {
                                        return 'FATAL_BAN';
                                    }
                                    var ta = document.querySelector('textarea[name="xc_message"], textarea');
                                    var btn = document.querySelector('input[name="view_post"], button[type="submit"]');
                                    if (!ta || !btn) {
                                        return 'NO_BOX';
                                    }
                                    var form = ta.closest('form');
                                    var pid = "$pageIdVal";
                                    if (form && pid.length > 0) {
                                        var avInput = form.querySelector('input[name="av"]');
                                        if (!avInput) {
                                            avInput = document.createElement('input');
                                            avInput.type = 'hidden';
                                            avInput.name = 'av';
                                            form.appendChild(avInput);
                                        }
                                        avInput.value = pid;
                                    }
                                    ta.value = "$escapedText";
                                    btn.click();
                                    return 'SUBMITTED';
                                })();
                                """.trimIndent()
                            ) { evalRes ->
                                val cleanRes = evalRes?.trim('"') ?: ""
                                if (cleanRes == "FATAL_BAN") {
                                    if (!deferred.isCompleted) {
                                        deferred.complete(PostOutcome.AccountFatalError("تم رصد حظر أو تقييد نشر على الحساب"))
                                    }
                                } else if (cleanRes == "NO_BOX") {
                                    if (!deferred.isCompleted) {
                                        deferred.complete(PostOutcome.GroupMinorError("صندوق النشر غير متاح في هذا الكروب"))
                                    }
                                } else {
                                    Handler(Looper.getMainLooper()).postDelayed({
                                        if (!deferred.isCompleted) {
                                            deferred.complete(PostOutcome.Success)
                                        }
                                    }, 3500L)
                                }
                            }
                        }, 1200L)
                    }
                }
            }
            wv.loadUrl(targetUrl)
            deferred.await()
        }

        return pageResult ?: PostOutcome.GroupMinorError("انتهت مهلة تحميل صفحة الكروب")
    }

    private fun stopEverything(reason: String) {
        workerJob?.cancel()
        updateNotification(reason)
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "محرك النشر التلقائي",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("AutoFB — النشر الطابوري")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_app_logo)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}

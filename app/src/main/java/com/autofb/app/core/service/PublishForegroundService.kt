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
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.app.NotificationCompat
import com.autofb.app.R
import com.autofb.app.core.api.ApiClient
import com.autofb.app.core.storage.FbAccountItem
import com.autofb.app.core.storage.FbGroupItem
import com.autofb.app.core.storage.LocalDbHelper
import com.autofb.app.core.storage.SessionManager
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
        const val ACTION_SHUTDOWN_APP = "com.autofb.app.ACTION_SHUTDOWN_APP"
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
    private lateinit var session: SessionManager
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
        session = SessionManager(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || intent?.action == ACTION_SHUTDOWN_APP) {
            session.clearInMemoryVerification()
            stopEverything("تم إيقاف الحملة وإغلاق المحرك")
            return START_NOT_STICKY
        }

        val campaignId = intent?.getLongExtra(EXTRA_CAMPAIGN_ID, 0L) ?: 0L
        val postText = intent?.getStringExtra(EXTRA_POST_TEXT) ?: ""
        val intervalSec = intent?.getIntExtra(EXTRA_INTERVAL_SEC, 30) ?: 30
        if (postText.isBlank()) {
            // يمنع تشغيل الخدمة بدون نص (استئناف/إعادة بدون Extras كانت تنشر فراغاً)
            stopSelf()
            return START_NOT_STICKY
        }

        startForeground(NOTIF_ID, buildNotification("جاري التحقق من الترخيص وتجهيز الطابور..."))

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
        val code = session.getCode()
        val deviceId = session.getDeviceId()
        if (code.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        val groups = withContext(Dispatchers.IO) { db.getSelectedGroups() }
        val maxAcc = session.getMaxAccounts()
        val allowPages = session.isPagePostingEnabled()

        val accountsQueue = withContext(Dispatchers.IO) {
            db.getAllAccounts()
                .filter { acc ->
                    acc.status != "needs_update" &&
                        (acc.publishPersonal || (allowPages && acc.pages.any { it.isEnabled }))
                }
                .take(maxAcc)
        }

        if (accountsQueue.isEmpty() || groups.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        val activeIds = accountsQueue.map { it.fbUserId }
        val includesPages = allowPages && accountsQueue.any { acc -> acc.pages.any { it.isEnabled } }

        // 1. فحص لحظي صارم عند بدء الخدمة (بدون محاولات احتياطية)
        val startAuth = ApiClient.authorizeCampaign(code, deviceId, activeIds, includesPages)
        if (!startAuth.optBoolean("ok", false)) {
            withContext(Dispatchers.IO) {
                db.updateCampaignProgress(campaignId, "stopped", 0, 0)
            }
            updateNotification("⛔ تم إيقاف الحملة: ${startAuth.optString("error", "رفض الترخيص")}")
            delay(3000L)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        session.applyServerPayload(code, startAuth)

        var successTotal = 0
        var failTotal = 0

        try {
            for ((accIndex, account) in accountsQueue.withIndex()) {
                // 2. فحص السيرفر أثناء سير الحملة الشغالة (يسمح بـ 5 محاولات إعادة اتصال عند تقطع الإنترنت)
                if (accIndex > 0) {
                    val midAuth = ApiClient.verifyDuringCampaign(
                        code = code,
                        deviceId = deviceId,
                        activeFbIds = activeIds,
                        includesPages = includesPages,
                        maxRetries = 5
                    )
                    if (!midAuth.optBoolean("ok", false)) {
                        val stopReason = midAuth.optString("error", "تم إيقاف الاشتراك من السيرفر")
                        withContext(Dispatchers.IO) {
                            db.addPublishLog(
                                campaignId,
                                account.name,
                                "نظام الحماية",
                                "-",
                                "stopped",
                                "⛔ $stopReason"
                            )
                            db.updateCampaignProgress(campaignId, "stopped", successTotal, failTotal)
                        }
                        updateNotification("⛔ $stopReason")
                        delay(3000L)
                        break
                    }
                    session.applyServerPayload(code, midAuth)
                }

                // إعادة قراءة صلاحية الصفحات الديناميكية من السيرفر لحظياً
                val currentAllowPages = session.isPagePostingEnabled()

                val identities = mutableListOf<IdentityTask>()
                if (account.publishPersonal) {
                    identities.add(IdentityTask(label = "الحساب الشخصي (${account.name})", pageId = null))
                }
                if (currentAllowPages) {
                    for (page in account.pages.filter { it.isEnabled }) {
                        identities.add(IdentityTask(label = "صفحة: ${page.pageName}", pageId = page.pageId))
                    }
                }
                if (identities.isEmpty()) continue

                updateNotification("فتح الحساب (${accIndex + 1}/${accountsQueue.size}): ${account.name}")

                openIsolatedSession(account)

                var accountAborted = false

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
        if (postText.isBlank()) {
            return PostOutcome.GroupMinorError("نص المنشور فارغ (الوسائط وحدها غير مدعومة بعد)")
        }
        // فيسبوك صار يرد على mbasic أحياناً بصفحة "متصفح غير مدعوم"،
        // فنجرّب المضيفات بالتسلسل: mbasic ثم m ثم www.
        val slug = group.groupId.ifBlank {
            group.url.substringAfter("/groups/").substringBefore("/").substringBefore("?")
        }
        val hostUrls = listOf(
            "https://mbasic.facebook.com/groups/$slug",
            "https://m.facebook.com/groups/$slug",
            "https://www.facebook.com/groups/$slug"
        )
        var hostIndex = 0
        var lastDiag = ""

        // إصلاح جوهري: النسخة القديمة كانت تحسم النتيجة من أول onPageFinished
        // (غالباً صفحة تحويل/وسيطة) فترجع NO_BOX فوراً، وزر الإرسال كان أول
        // زر submit بالصفحة لا زر نموذج النشر نفسه. الآن ننتظر ونعيد الفحص
        // دورياً حتى يظهر صندوق النشر فعلاً أو تنتهي المهلة.
        var submittedOutsideTimeout = false
        val pageResult = withTimeoutOrNull(90_000L) {
            val deferred = CompletableDeferred<PostOutcome>()
            var submitted = false
            var composerLinkTried = false
            var pollScheduled = false
            val handler = Handler(Looper.getMainLooper())
            val quotedText = org.json.JSONObject.quote(postText)
            val pageIdVal = identity.pageId ?: ""

            fun complete(outcome: PostOutcome) {
                if (!deferred.isCompleted) deferred.complete(outcome)
            }

            // سلسلة فحص واحدة فقط: onPageFinished والفحص الاحتياطي كانا
            // يبدآن سلسلتين متوازيتين، فيمكن تنفيذ JS مرتين والضغط على
            // زر النشر مرتين (منشور مكرر).
            lateinit var schedulePoll: (Long) -> Unit

            var pollCount = 0
            fun switchHost(): Boolean {
                if (hostIndex >= hostUrls.lastIndex) return false
                hostIndex++
                wv.settings.userAgentString = if (hostUrls[hostIndex].contains("www.")) {
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
                } else {
                    "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
                }
                composerLinkTried = false
                pollCount = 0
                wv.loadUrl(hostUrls[hostIndex])
                schedulePoll(3000L)
                return true
            }

            fun poll() {
                if (deferred.isCompleted || submitted) return
                pollCount++
                val js = """
                    (function() {
                        var rawBody = document.body ? (document.body.innerText || '') : '';
                        var bodyTxt = rawBody.toLowerCase();
                        if (bodyTxt.indexOf('غير مدعوم') !== -1 || bodyTxt.indexOf('unsupported browser') !== -1 ||
                            bodyTxt.indexOf('browser is not supported') !== -1) {
                            return 'UNSUPPORTED:' + location.href;
                        }
                        var diag = location.href + ' | ' + (document.title || '') + ' | ' +
                            rawBody.replace(/\s+/g, ' ').substring(0, 140);
                        if (bodyTxt.indexOf('تم حظرك') !== -1 || bodyTxt.indexOf("you're temporarily blocked") !== -1 ||
                            bodyTxt.indexOf('account has been locked') !== -1 || bodyTxt.indexOf('تم قفل حسابك') !== -1) {
                            return 'FATAL_BAN';
                        }
                        var ta = document.querySelector('textarea[name="xc_message"]');
                        if (!ta) {
                            var areas = document.querySelectorAll('textarea');
                            for (var i = 0; i < areas.length; i++) {
                                var f = areas[i].closest('form');
                                if (f && (f.querySelector('input[name="view_post"]') ||
                                          (f.getAttribute('action') || '').indexOf('composer') !== -1)) {
                                    ta = areas[i]; break;
                                }
                            }
                        }
                        if (!ta) {
                            var links = document.querySelectorAll('a[href]');
                            for (var j = 0; j < links.length; j++) {
                                var href = links[j].getAttribute('href') || '';
                                var txt = (links[j].innerText || '').trim().toLowerCase();
                                if (href.indexOf('composer') !== -1 ||
                                    ((txt.indexOf('write') !== -1 || txt.indexOf('اكتب') !== -1 ||
                                      txt.indexOf('منشور') !== -1 || txt.indexOf('post') !== -1) &&
                                     href.indexOf('/groups/') !== -1)) {
                                    return 'COMPOSER_LINK:' + links[j].href;
                                }
                            }
                            var ce = document.querySelector('div[contenteditable="true"][role="textbox"], div[contenteditable="true"]');
                            if (ce) {
                                ce.focus();
                                document.execCommand('selectAll', false, null);
                                document.execCommand('insertText', false, $quotedText);
                                ce.dispatchEvent(new Event('input', {bubbles: true}));
                                return 'CE_FILLED';
                            }
                            var clickables = document.querySelectorAll('div[role="button"], span[role="button"], a[href]');
                            for (var k = 0; k < clickables.length; k++) {
                                var ct = (clickables[k].innerText || '').trim().toLowerCase();
                                if (ct.indexOf('اكتب شي') !== -1 || ct.indexOf('write something') !== -1 ||
                                    ct.indexOf('إنشاء منشور') !== -1 || ct.indexOf('create a post') !== -1 ||
                                    ct.indexOf('create post') !== -1) {
                                    clickables[k].click();
                                    return 'WRITE_CLICKED';
                                }
                            }
                            return 'NO_BOX_YET:' + diag;
                        }
                        var form = ta.closest('form');
                        var btn = form ? form.querySelector(
                            'input[name="view_post"], input[type="submit"], button[type="submit"]') : null;
                        if (!btn) return 'NO_BOX_YET:' + diag;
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
                        ta.focus();
                        ta.value = $quotedText;
                        ta.dispatchEvent(new Event('input', {bubbles: true}));
                        ta.dispatchEvent(new Event('change', {bubbles: true}));
                        btn.click();
                        return 'SUBMITTED';
                    })();
                """.trimIndent()
                wv.evaluateJavascript(js) { evalRes ->
                    val cleanRes = evalRes?.trim()?.trim('"') ?: ""
                    when {
                        cleanRes == "FATAL_BAN" ->
                            complete(PostOutcome.AccountFatalError("تم رصد حظر أو تقييد نشر على الحساب"))
                        cleanRes == "SUBMITTED" -> {
                            submitted = true
                            submittedOutsideTimeout = true
                            // لا نعلن نجاحاً فوراً: ننتظر تحميل ما بعد الإرسال
                            // ونفحص إن ظهر حظر/خطأ، وإلا نعتبره مُرسلاً.
                            handler.postDelayed({
                                wv.evaluateJavascript(
                                    "(function(){var t=(document.body?(document.body.innerText||''):'').toLowerCase();" +
                                    "if(t.indexOf('تم حظرك')!==-1||t.indexOf('temporarily blocked')!==-1)return 'FATAL_BAN';" +
                                    "return 'OK:'+location.href;})();"
                                ) { res2 ->
                                    val c2 = res2?.trim()?.trim('"') ?: ""
                                    if (c2 == "FATAL_BAN") {
                                        complete(PostOutcome.AccountFatalError("تم رصد حظر أو تقييد نشر على الحساب"))
                                    } else {
                                        complete(PostOutcome.Success)
                                    }
                                }
                            }, 5000L)
                        }
                        cleanRes.startsWith("UNSUPPORTED:") -> {
                            lastDiag = cleanRes
                            if (!switchHost()) {
                                complete(PostOutcome.GroupMinorError(
                                    "فيسبوك يرفض المتصفح على كل المضيفات (غير مدعوم) — حدّث جلسة الحساب من التطبيق"))
                            }
                        }
                        cleanRes == "CE_FILLED" -> {
                            handler.postDelayed({
                                wv.evaluateJavascript(
                                    "(function(){var bs=document.querySelectorAll('div[role=\"button\"],button');" +
                                    "for(var i=0;i<bs.length;i++){var tx=(bs[i].innerText||'').trim();" +
                                    "if(tx==='نشر'||tx==='Post'||tx==='Publier'){bs[i].click();return 'SUBMITTED';}}" +
                                    "return 'NO_POST_BTN';})();"
                                ) { res3 ->
                                    val c3 = res3?.trim()?.trim('"') ?: ""
                                    if (c3 == "SUBMITTED") {
                                        submitted = true
                                        submittedOutsideTimeout = true
                                        handler.postDelayed({ complete(PostOutcome.Success) }, 5000L)
                                    } else {
                                        lastDiag = "امتلأ صندوق النشر لكن زر النشر غير ظاهر"
                                        schedulePoll(2000L)
                                    }
                                }
                            }, 1500L)
                        }
                        cleanRes == "WRITE_CLICKED" -> schedulePoll(2500L)
                        cleanRes.startsWith("COMPOSER_LINK:") && !composerLinkTried -> {
                            composerLinkTried = true
                            val link = cleanRes.removePrefix("COMPOSER_LINK:")
                            if (link.startsWith("http")) wv.loadUrl(link)
                            schedulePoll(2500L)
                        }
                        else -> {
                            if (cleanRes.startsWith("NO_BOX_YET:")) {
                                lastDiag = cleanRes.removePrefix("NO_BOX_YET:")
                            }
                            // ~16 ثانية بدون صندوق على هذا المضيف: جرّب التالي
                            if (pollCount >= 8 && switchHost()) {
                                // تم التبديل
                            } else {
                                schedulePoll(2000L)
                            }
                        }
                    }
                }
            }

            schedulePoll = { delayMs: Long ->
                if (!pollScheduled && !deferred.isCompleted && !submitted) {
                    pollScheduled = true
                    handler.postDelayed({
                        pollScheduled = false
                        poll()
                    }, delayMs)
                }
            }

            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    val u = url ?: ""
                    if (u.contains("login.php") || u.contains("checkpoint") || u.contains("recover")) {
                        complete(PostOutcome.AccountFatalError("انتهت صلاحية الجلسة أو الحساب مقيد (Checkpoint)"))
                        return
                    }
                    if (!submitted) schedulePoll(1200L)
                }
            }
            wv.loadUrl(hostUrls[0])
            // فحص احتياطي حتى لو تأخر onPageFinished
            schedulePoll(4000L)
            deferred.await()
        }

        if (pageResult == null && submittedOutsideTimeout) {
            // أُرسل النموذج فعلاً لكن انتهت المهلة قبل فحص ما بعد الإرسال:
            // لا نسجّله فشلاً حتى لا تُعاد المحاولة فيتكرر المنشور.
            return PostOutcome.Success
        }
        return pageResult ?: PostOutcome.GroupMinorError(
            "صندوق النشر غير متاح في هذا الكروب (لم يظهر نموذج النشر خلال المهلة — تحقق من العضوية وصلاحية النشر)" +
                if (lastDiag.isNotBlank()) " | تشخيص: $lastDiag" else ""
        )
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

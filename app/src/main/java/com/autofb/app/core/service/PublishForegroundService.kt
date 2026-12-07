package com.autofb.app.core.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.autofb.app.core.storage.CampaignItem
import com.autofb.app.core.storage.CampaignTaskItem
import com.autofb.app.core.storage.FbAccount
import com.autofb.app.core.storage.LocalDbHelper
import com.autofb.app.ui.dashboard.DashboardActivity
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

class PublishForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "autofb_live_publish_channel_v2"
        const val NOTIF_ID = 7077
        const val ACTION_STOP_ALL = "com.autofb.app.ACTION_STOP_ALL"
        const val ACTION_PAUSE_ALL = "com.autofb.app.ACTION_PAUSE_ALL"
        const val ACTION_RESUME_ALL = "com.autofb.app.ACTION_RESUME_ALL"
        const val ACTION_SHUTDOWN_APP = "com.autofb.app.ACTION_SHUTDOWN_APP"

        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }

    private lateinit var db: LocalDbHelper
    private var serviceJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var hiddenWebView: WebView? = null
    private val isShuttingDown = AtomicBoolean(false)
    private var isPausedState = false

    override fun onCreate() {
        super.onCreate()
        db = LocalDbHelper(this)
        createNotificationChannel()
        acquireWakeLock()
        startForeground(
            NOTIF_ID,
            buildLiveNotification("اوتو فيسبوك • النشر بالخلفية", "جاري تهيئة المهام...", 0, 0, 0, 0)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE_ALL -> {
                isPausedState = true
                db.pauseAllCampaigns()
                updateNotification(
                    "⏸ تم إيقاف الحملات مؤقتاً",
                    "اضغط «استئناف» من الإشعار لإكمال النشر",
                    0, 0, 0, 0
                )
                return START_NOT_STICKY
            }
            ACTION_RESUME_ALL -> {
                isPausedState = false
                db.resumeAllPausedCampaigns()
                updateNotification(
                    "▶ جاري استئناف النشر...",
                    "إكمال المهام من نقطة التوقف",
                    0, 0, 0, 0
                )
                if (serviceJob == null || serviceJob?.isActive != true) {
                    startWorkerLoop()
                }
                return START_STICKY
            }
            ACTION_STOP_ALL -> {
                isPausedState = false
                db.pauseAllCampaigns()
                serviceJob?.cancel()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SHUTDOWN_APP -> {
                isShuttingDown.set(true)
                db.pauseAllCampaigns()
                serviceJob?.cancel()
                destroyHiddenWebView()
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                android.os.Process.killProcess(android.os.Process.myPid())
                return START_NOT_STICKY
            }
        }

        isPausedState = false
        if (serviceJob == null || serviceJob?.isActive != true) {
            startWorkerLoop()
        }
        return START_STICKY
    }

    private fun startWorkerLoop() {
        serviceJob = CoroutineScope(Dispatchers.IO).launch {
            var completedInSession = 0

            while (isActive && !isShuttingDown.get()) {
                if (isPausedState) {
                    delay(3000L)
                    continue
                }

                val task = db.getNextPendingTask()
                if (task == null) {
                    updateNotification(
                        "✅ اكتملت جميع الحملات النشطة",
                        "لا توجد مهام قيد الانتظار حالياً",
                        0, 0, 0, 0
                    )
                    delay(8000L)
                    if (db.getNextPendingTask() == null && !isPausedState) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                        break
                    }
                    continue
                }

                val campaign = db.getCampaignById(task.campaignId)
                if (campaign == null || campaign.status != "running") {
                    delay(3000L)
                    continue
                }

                var account = db.getAccountById(task.assignedAccountId)
                if (account == null || account.cookies.isBlank() || account.status != "active") {
                    account = db.getAllAccounts().firstOrNull { it.status == "active" && it.cookies.isNotBlank() }
                }

                val remainingBefore = (campaign.totalTasks - campaign.successCount - campaign.failedCount).coerceAtLeast(1)
                updateNotification(
                    "🚀 ${campaign.name}",
                    "جاري النشر في: ${task.groupName}",
                    campaign.totalTasks,
                    campaign.successCount,
                    remainingBefore,
                    campaign.failedCount
                )

                if (account == null || account.cookies.isBlank()) {
                    db.updateTaskResult(task.id, campaign.id, false, "", "لا يوجد حساب نشط أو جلسة الكوكيز فارغة")
                    refreshCampaignNotification(campaign.id, "فشل: لا يوجد حساب نشط")
                    delay(2000L)
                    continue
                }

                val result = executeDesktopPublishOnMainThread(account, campaign, task)

                if (!result.ok && (result.note.contains("انتهت جلسة") || result.note.contains("Checkpoint"))) {
                    db.markAccountExpired(account.id, result.note)
                }

                db.updateTaskResult(task.id, campaign.id, result.ok, result.postUrl, result.note)
                if (!result.ok) {
                    db.logError(account.fbName, campaign.name, task.groupName, result.note)
                }

                completedInSession++
                refreshCampaignNotification(
                    campaign.id,
                    if (result.ok) "✅ تم النشر في: ${task.groupName}" else "❌ فشل في: ${task.groupName}"
                )

                if (db.getNextPendingTask() == null || isPausedState) continue

                if (campaign.cooldownEvery > 0 && completedInSession % campaign.cooldownEvery == 0) {
                    val coolMins = campaign.cooldownMinutes.coerceAtLeast(1)
                    refreshCampaignNotification(campaign.id, "⏳ استراحة أمان لمدة $coolMins دقيقة...")
                    delay(coolMins * 60_000L)
                } else {
                    val minM = campaign.intervalMinutes.coerceAtLeast(1)
                    val maxM = campaign.intervalMaxMinutes.coerceAtLeast(minM)
                    val chosenMins = if (maxM > minM) Random.nextInt(minM, maxM + 1) else minM
                    refreshCampaignNotification(campaign.id, "⏱ انتظار $chosenMins دقيقة قبل المجموعة التالية...")
                    delay(chosenMins * 60_000L)
                }
            }
        }
    }

    private fun refreshCampaignNotification(campaignId: Long, statusLine: String) {
        val c = db.getCampaignById(campaignId) ?: return
        val remaining = (c.totalTasks - c.successCount - c.failedCount).coerceAtLeast(0)
        updateNotification(
            "📢 ${c.name}",
            statusLine,
            c.totalTasks,
            c.successCount,
            remaining,
            c.failedCount
        )
    }

    private data class PublishOutcome(val ok: Boolean, val postUrl: String, val note: String)

    private fun generateRandomAntiSpamCode(length: Int = 22): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        return (1..length).map { chars[Random.nextInt(chars.length)] }.joinToString("")
    }

    private fun resolvePostContent(campaign: CampaignItem, task: CampaignTaskItem): Triple<String, String, List<String>> {
        if (campaign.postsJson.isNotBlank()) {
            runCatching {
                val arr = JSONArray(campaign.postsJson)
                if (task.postIndex in 0 until arr.length()) {
                    val obj = arr.getJSONObject(task.postIndex)
                    val t = obj.optString("text", "")
                    val l = obj.optString("link", "")
                    val m = obj.optString("media", "")
                    val mediaList = if (m.isNotBlank()) m.split("|").filter { it.isNotBlank() } else emptyList()
                    return Triple(t, l, mediaList)
                }
            }
        }
        val fallbackMedia = if (campaign.mediaUri.isNotBlank()) {
            campaign.mediaUri.split("|").filter { it.isNotBlank() }
        } else emptyList()
        return Triple(campaign.postText, campaign.linkUrl, fallbackMedia)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun executeDesktopPublishOnMainThread(
        account: FbAccount,
        campaign: CampaignItem,
        task: CampaignTaskItem
    ): PublishOutcome = withContext(Dispatchers.Main) {
        val deferred = CompletableDeferred<PublishOutcome>()

        try {
            destroyHiddenWebView()

            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.removeAllCookies(null)
            cm.flush()

            account.cookies.split(";").forEach { raw ->
                val pair = raw.trim()
                if (pair.contains("=")) {
                    cm.setCookie("https://www.facebook.com", "$pair; Domain=.facebook.com; Path=/")
                    cm.setCookie("https://m.facebook.com", "$pair; Domain=.facebook.com; Path=/")
                }
            }
            cm.flush()

            val desktopUrl = task.groupUrl
                .replace("https://m.facebook.com/", "https://www.facebook.com/")
                .replace("http://m.facebook.com/", "https://www.facebook.com/")

            val (rawText, rawLink, mediaRawList) = resolvePostContent(campaign, task)

            // ترتيب المنشور بأسطر منفصلة تماماً:
            // السطر 1: العبارة + (اسم المجموعة)
            // السطر 2: نص المنشور + الرابط
            // السطر 3: سطر عشوائي (22 حرفاً ورقماً) متغير في كل منشور
            val lines = mutableListOf<String>()
            if (campaign.addGroupName) {
                val header = if (campaign.groupPrefix.isNotBlank()) {
                    "${campaign.groupPrefix.trim()} (${task.groupName.trim()})"
                } else {
                    "(${task.groupName.trim()})"
                }
                lines.add(header)
            }
            if (rawText.isNotBlank()) {
                lines.add(rawText.trim())
            }
            if (rawLink.isNotBlank()) {
                lines.add(rawLink.trim())
            }
            if (campaign.antiSpam) {
                lines.add(generateRandomAntiSpamCode(22))
            }
            val fullText = lines.joinToString("\n")

            // تجهيز روابط الصور/الفيديو عبر FileProvider لضمان قبولها في WebView
            val mediaUris: Array<Uri> = mediaRawList.mapNotNull { path ->
                val clean = path.trim()
                val localFile = File(clean)
                when {
                    localFile.exists() -> {
                        runCatching {
                            FileProvider.getUriForFile(
                                this@PublishForegroundService,
                                "${packageName}.fileprovider",
                                localFile
                            )
                        }.getOrElse { Uri.fromFile(localFile) }
                    }
                    clean.startsWith("content://") || clean.startsWith("file://") ->
                        runCatching { Uri.parse(clean) }.getOrNull()
                    else -> null
                }
            }.toTypedArray()

            val hasVideo = mediaRawList.any { p ->
                val lower = p.lowercase()
                lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".mkv") || lower.endsWith(".webm") || lower.endsWith(".3gp")
            }

            val webView = WebView(this@PublishForegroundService)
            hiddenWebView = webView
            cm.setAcceptThirdPartyCookies(webView, true)

            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = true
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = true
                useWideViewPort = true
                loadWithOverviewMode = true
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                userAgentString = DESKTOP_UA
            }

            webView.webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    view: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    if (mediaUris.isNotEmpty()) {
                        filePathCallback?.onReceiveValue(mediaUris)
                    } else {
                        filePathCallback?.onReceiveValue(null)
                    }
                    return true
                }
            }

            var scriptInjected = false

            webView.addJavascriptInterface(object {
                @JavascriptInterface
                fun onDone(ok: Boolean, postUrl: String, note: String) {
                    if (!deferred.isCompleted) {
                        deferred.complete(PublishOutcome(ok, postUrl, note))
                    }
                }
            }, "AndroidBridge")

            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    val currentUrl = url ?: ""
                    if (currentUrl.contains("/login") || currentUrl.contains("checkpoint")) {
                        if (!deferred.isCompleted) {
                            deferred.complete(
                                PublishOutcome(false, "", "انتهت جلسة الحساب أو يطلب تحقق أمان (Checkpoint)")
                            )
                        }
                        return
                    }
                    if (!scriptInjected && currentUrl.contains("/groups/")) {
                        scriptInjected = true
                        val escapedText = JSONObject.quote(fullText)
                        val hasMedia = mediaUris.isNotEmpty()
                        val js = buildDesktopAutoPostJs(escapedText, hasMedia, hasVideo, desktopUrl)
                        view?.evaluateJavascript(js, null)
                    }
                }
            }

            webView.loadUrl(desktopUrl)

            val timeoutMs = if (hasVideo) 300_000L else 120_000L
            withTimeoutOrNull(timeoutMs) {
                deferred.await()
            } ?: PublishOutcome(false, "", "انتهت مهلة تحميل أو نشر الصفحة في الخلفية")
        } catch (e: Exception) {
            PublishOutcome(false, "", "خطأ تقني أثناء النشر: ${e.message}")
        } finally {
            destroyHiddenWebView()
        }
    }

    private fun buildDesktopAutoPostJs(
        escapedText: String,
        hasMedia: Boolean,
        hasVideo: Boolean,
        fallbackGroupUrl: String
    ): String {
        return """
        (function() {
            const POST_TEXT = $escapedText;
            const HAS_MEDIA = $hasMedia;
            const HAS_VIDEO = $hasVideo;
            const GROUP_URL = "$fallbackGroupUrl";
            let finished = false;
            function finish(ok, postUrl, note) {
                if (finished) return;
                finished = true;
                try { AndroidBridge.onDone(ok, postUrl || "", note || ""); } catch(e) {}
            }

            function isVisible(el) {
                if (!el) return false;
                const r = el.getBoundingClientRect();
                return r.width > 0 && r.height > 0;
            }

            function findComposerTrigger() {
                const candidates = Array.from(document.querySelectorAll('[role="button"], div[tabindex="0"], span'));
                for (const el of candidates) {
                    if (!isVisible(el)) continue;
                    const t = (el.innerText || el.getAttribute('aria-label') || '').trim();
                    if (!t) continue;
                    if (
                        t.includes('اكتب شيئاً') || t.includes('اكتب شيئًا') ||
                        t.includes('بم تفكر') || t.includes('إنشاء منشور') ||
                        t.includes('Write something') || t.includes('Create a public post') ||
                        t.includes("What's on your mind")
                    ) {
                        return el.closest('[role="button"]') || el;
                    }
                }
                return null;
            }

            function findEditorBox() {
                const boxes = Array.from(document.querySelectorAll('[role="dialog"] [role="textbox"][contenteditable="true"], [role="textbox"][contenteditable="true"]'));
                for (const b of boxes) {
                    if (isVisible(b)) return b;
                }
                return null;
            }

            // إدخال النص مع الحفاظ الكامل على فواصل الأسطر في محرر فيسبوك
            function insertFormattedText(editor, text) {
                editor.focus();
                try {
                    const dt = new DataTransfer();
                    dt.setData('text/plain', text);
                    const pasteEvent = new ClipboardEvent('paste', {
                        clipboardData: dt,
                        bubbles: true,
                        cancelable: true
                    });
                    editor.dispatchEvent(pasteEvent);
                    if ((editor.innerText || '').trim().length > 0) return;
                } catch(e) {}

                // بديل سطر بسطر في حال لم يستجب حدث اللصق
                const lines = text.split('\n');
                lines.forEach((line, idx) => {
                    try {
                        if (line.length > 0) {
                            document.execCommand('insertText', false, line);
                        }
                        if (idx < lines.length - 1) {
                            document.execCommand('insertParagraph', false, null);
                        }
                    } catch(e) {}
                });
                editor.dispatchEvent(new InputEvent('input', { bubbles: true }));
            }

            function findPostSubmitButton() {
                const scope = document.querySelector('[role="dialog"]') || document;
                const btns = Array.from(scope.querySelectorAll('[role="button"], button'));
                for (const b of btns) {
                    if (!isVisible(b)) continue;
                    const aria = (b.getAttribute('aria-label') || '').trim();
                    const txt = (b.innerText || '').trim();
                    if (
                        aria === 'نشر' || aria === 'Post' || aria === 'إنشاء منشور' ||
                        txt === 'نشر' || txt === 'Post' || txt === 'إنشاء منشور'
                    ) {
                        if (b.getAttribute('aria-disabled') === 'true' || b.disabled) return { btn: b, disabled: true };
                        return { btn: b, disabled: false };
                    }
                }
                return null;
            }

            function isMediaPreviewAttached() {
                const scope = document.querySelector('[role="dialog"]') || document;
                const imgs = Array.from(scope.querySelectorAll('img')).filter(img => {
                    const src = img.src || '';
                    return (src.startsWith('blob:') || src.startsWith('data:image') || src.includes('scontent')) && img.width > 60;
                });
                if (imgs.length > 0) return true;
                const vids = Array.from(scope.querySelectorAll('video'));
                if (vids.length > 0) return true;
                return false;
            }

            function isMediaStillUploading() {
                const scope = document.querySelector('[role="dialog"]') || document;
                const bars = Array.from(scope.querySelectorAll('[role="progressbar"]')).filter(isVisible);
                if (bars.length > 0) return true;
                const txt = (scope.innerText || '');
                if (
                    txt.includes('جاري التحميل') || txt.includes('جاري الرفع') ||
                    txt.includes('جاري المعالجة') || txt.includes('Uploading') ||
                    txt.includes('Processing')
                ) return true;
                return false;
            }

            function handleGroupRulesOrReviewDialog() {
                const dialogs = Array.from(document.querySelectorAll('[role="dialog"]')).filter(isVisible);
                if (dialogs.length === 0) return false;
                const activeDialog = dialogs[dialogs.length - 1];
                const dText = (activeDialog.innerText || '');
                if (
                    dText.includes('قواعد المجموعة') || dText.includes('مراجعة المشاركة') ||
                    dText.includes('توافق على قواعد') || dText.includes('Group rules')
                ) {
                    const checkboxes = Array.from(activeDialog.querySelectorAll('input[type="checkbox"], [role="checkbox"]')).filter(isVisible);
                    for (const cb of checkboxes) {
                        const checked = cb.checked || cb.getAttribute('aria-checked') === 'true';
                        if (!checked) cb.click();
                    }
                    const btns = Array.from(activeDialog.querySelectorAll('[role="button"], button')).filter(isVisible);
                    for (const b of btns) {
                        const label = (b.getAttribute('aria-label') || b.innerText || '').trim();
                        if (label.includes('إرسال') || label.includes('نشر') || label === 'Submit' || label === 'Post') {
                            if (b.getAttribute('aria-disabled') !== 'true' && !b.disabled) {
                                b.click();
                                return true;
                            }
                        }
                    }
                }
                return false;
            }

            function findDialogMediaInput() {
                const dialog = document.querySelector('[role="dialog"]') || document;
                const inputs = Array.from(dialog.querySelectorAll('input[type="file"]'));
                const mediaInput = inputs.find(i => {
                    const acc = (i.getAttribute('accept') || '').toLowerCase();
                    return acc.includes('image') || acc.includes('video');
                });
                return mediaInput || inputs[inputs.length - 1] || null;
            }

            function triggerMediaInput() {
                const dialog = document.querySelector('[role="dialog"]') || document;
                const existing = findDialogMediaInput();
                if (existing) {
                    existing.click();
                    return true;
                }
                const mediaBtns = Array.from(dialog.querySelectorAll('[role="button"]'));
                for (const b of mediaBtns) {
                    const label = (b.getAttribute('aria-label') || b.innerText || '').trim();
                    if (label.includes('صورة/فيديو') || label.includes('Photo/video') || label.includes('صورة')) {
                        b.click();
                        setTimeout(() => {
                            const fi = findDialogMediaInput();
                            if (fi) fi.click();
                        }, 1500);
                        return true;
                    }
                }
                return false;
            }

            function extractPublishedPostUrl() {
                const links = Array.from(document.querySelectorAll('a[href*="/posts/"], a[href*="/permalink/"], a[href*="multi_permalinks="]'));
                for (const a of links) {
                    const href = a.href || '';
                    if (href.includes('/groups/') && (href.includes('/posts/') || href.includes('/permalink/') || href.includes('multi_permalinks='))) {
                        return href.split('?')[0];
                    }
                }
                return GROUP_URL;
            }

            function evaluatePostOutcome() {
                const pageText = document.body ? document.body.innerText : '';
                const dialogStillOpen = Array.from(document.querySelectorAll('[role="dialog"] [role="textbox"]')).some(isVisible);
                const pUrl = extractPublishedPostUrl();

                if (
                    pageText.includes('منشورك في الانتظار') ||
                    pageText.includes('تم إرسال منشورك') ||
                    pageText.includes('pending approval') ||
                    pageText.includes('موافقة المسؤول') ||
                    pageText.includes('بانتظار موافقة')
                ) {
                    finish(true, pUrl, "تم النشر بنجاح");
                    return true;
                }

                if (!dialogStillOpen) {
                    finish(true, pUrl, "تم النشر بنجاح");
                    return true;
                }
                return false;
            }

            let stepTries = 0;
            const interval = setInterval(() => {
                stepTries++;
                if (stepTries > 34) {
                    clearInterval(interval);
                    const bodyTxt = document.body ? document.body.innerText : '';
                    if (bodyTxt.includes('انضمام إلى المجموعة') || bodyTxt.includes('Join group')) {
                        finish(false, "", "الحساب غير منضم لهذه المجموعة");
                    } else {
                        finish(false, "", "مربع النشر غير متاح أو الكروب مقيد النشر");
                    }
                    return;
                }

                let editor = findEditorBox();
                if (!editor) {
                    const trigger = findComposerTrigger();
                    if (trigger) trigger.click();
                    return;
                }

                clearInterval(interval);

                setTimeout(() => {
                    if (POST_TEXT) {
                        insertFormattedText(editor, POST_TEXT);
                    }

                    if (HAS_MEDIA) {
                        setTimeout(() => { triggerMediaInput(); }, 800);
                    }

                    const initialWait = HAS_VIDEO ? 8000 : (HAS_MEDIA ? 5000 : 2500);
                    const maxUploadChecks = HAS_VIDEO ? 160 : 30;
                    let mediaRetried = false;

                    setTimeout(() => {
                        let clickAttempts = 0;
                        const clickTimer = setInterval(() => {
                            clickAttempts++;

                            if (HAS_MEDIA) {
                                if (isMediaStillUploading()) {
                                    if (clickAttempts > maxUploadChecks) {
                                        clearInterval(clickTimer);
                                        finish(false, "", "انتهت مهلة رفع الفيديو/الصورة قبل اكتماله");
                                    }
                                    return;
                                }
                                if (!isMediaPreviewAttached() && clickAttempts < 10) {
                                    if (!mediaRetried && clickAttempts === 4) {
                                        mediaRetried = true;
                                        triggerMediaInput();
                                    }
                                    return;
                                }
                            }

                            const found = findPostSubmitButton();
                            if (found && !found.disabled) {
                                clearInterval(clickTimer);
                                found.btn.click();

                                let postCheckAttempts = 0;
                                const verifyTimer = setInterval(() => {
                                    postCheckAttempts++;
                                    handleGroupRulesOrReviewDialog();

                                    if (evaluatePostOutcome()) {
                                        clearInterval(verifyTimer);
                                        return;
                                    }

                                    if (postCheckAttempts >= 12) {
                                        clearInterval(verifyTimer);
                                        if (!evaluatePostOutcome()) {
                                            finish(false, "", "تعذر إتمام النشر أو لم تُغلق نافذة التأكيد");
                                        }
                                    }
                                }, 1800);
                            } else if (clickAttempts > maxUploadChecks) {
                                clearInterval(clickTimer);
                                finish(false, "", "زر النشر غير مفعل أو لم يكتمل تحميل المرفق");
                            }
                        }, 1500);
                    }, initialWait);
                }, 1500);
            }, 1500);
        })();
        """.trimIndent()
    }

    private fun destroyHiddenWebView() {
        try {
            hiddenWebView?.stopLoading()
            hiddenWebView?.destroy()
            hiddenWebView = null
        } catch (_: Exception) {}
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "متابعة النشر التلقائي المباشرة",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "يعرض عدد المنشورات المنجزة والمتبقية أثناء العمل بالخلفية"
                setShowBadge(true)
                enableVibration(false)
                setSound(null, null)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun updateNotification(
        title: String,
        subtitle: String,
        total: Int,
        success: Int,
        remaining: Int,
        failed: Int
    ) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildLiveNotification(title, subtitle, total, success, remaining, failed))
    }

    private fun buildLiveNotification(
        title: String,
        subtitle: String,
        total: Int,
        success: Int,
        remaining: Int,
        failed: Int
    ): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this, 0, Intent(this, DashboardActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleAction = if (isPausedState) ACTION_RESUME_ALL else ACTION_PAUSE_ALL
        val toggleLabel = if (isPausedState) "▶ استئناف" else "⏸ إيقاف مؤقت"
        val toggleIcon = if (isPausedState) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause

        val toggleIntent = PendingIntent.getService(
            this, 1,
            Intent(this, PublishForegroundService::class.java).apply { action = toggleAction },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val shutdownIntent = PendingIntent.getService(
            this, 2,
            Intent(this, PublishForegroundService::class.java).apply { action = ACTION_SHUTDOWN_APP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val statsLine = if (total > 0) {
            "✅ نُشر: $success | ⏳ المتبقي: $remaining | ❌ فشل: $failed (الإجمالي: $total)"
        } else {
            subtitle
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle(title)
            .setContentText(statsLine)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$subtitle\n$statsLine"))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openAppIntent)
            .addAction(toggleIcon, toggleLabel, toggleIntent)
            .addAction(android.R.drawable.ic_delete, "🛑 إغلاق نهائي", shutdownIntent)

        if (total > 0) {
            builder.setProgress(total, success + failed, false)
        }
        return builder.build()
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AutoFB::PublishWakeLock").apply {
                acquire(6 * 60 * 60 * 1000L)
            }
        } catch (_: Exception) {}
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        serviceJob?.cancel()
        destroyHiddenWebView()
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

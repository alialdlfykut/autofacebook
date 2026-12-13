package com.autofb.app

import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.webkit.*
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.random.Random

class PublishForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "autofb_publish_channel"
        const val NOTIF_ID = 1001
        const val ACTION_START_CAMPAIGN = "START_CAMPAIGN"
        const val ACTION_STOP_CAMPAIGN = "STOP_CAMPAIGN"
        const val ACTION_EMERGENCY_STOP_ALL = "EMERGENCY_STOP_ALL"

        @Volatile
        var isRunning = false
    }

    private lateinit var db: LocalDbHelper
    private val mainHandler = Handler(Looper.getMainLooper())
    private var hiddenWebView: WebView? = null
    private var windowManager: WindowManager? = null
    private var currentCampaignId: Int = -1
    private var shouldAbortCurrent = false

    private var pendingFileCallback: ValueCallback<Array<android.net.Uri>>? = null
    private var pendingImageFile: File? = null

    override fun onCreate() {
        super.onCreate()
        db = LocalDbHelper(this)
        createNotificationChannel()
        setupHiddenWebView()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ""
        when (action) {
            ACTION_EMERGENCY_STOP_ALL -> {
                shouldAbortCurrent = true
                mainHandler.removeCallbacksAndMessages(null)
                db.getAllCampaigns().forEach {
                    if (it.status == "running") {
                        clearCountdownFields(it)
                        db.updateCampaignStatus(it.id, "paused")
                    }
                }
                isRunning = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP_CAMPAIGN -> {
                val cid = intent?.getIntExtra("campaign_id", -1) ?: -1
                if (cid == currentCampaignId) {
                    shouldAbortCurrent = true
                    mainHandler.removeCallbacksAndMessages(null)
                }
                if (cid != -1) {
                    db.getAllCampaigns().find { it.id == cid }?.let { clearCountdownFields(it) }
                    db.updateCampaignStatus(cid, "paused")
                }
                isRunning = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START_CAMPAIGN -> {
                val cid = intent?.getIntExtra("campaign_id", -1) ?: -1
                if (cid != -1) {
                    currentCampaignId = cid
                    shouldAbortCurrent = false
                    isRunning = true
                    startForeground(NOTIF_ID, buildNotification("بدء تشغيل حملة النشر..."))
                    processNextInCampaign(cid)
                }
            }
        }
        return START_STICKY
    }

    private fun clearCountdownFields(campaign: CampaignEntity) {
        try {
            val extra = JSONObject(campaign.extraJson)
            extra.put("next_post_at_ms", 0L)
            extra.put("chosen_wait_sec", 0)
            extra.put("current_action_label", "")
            db.updateCampaignProgress(
                id = campaign.id,
                status = campaign.status,
                sentCount = campaign.sentCount,
                failedCount = campaign.failedCount,
                extraJson = extra.toString()
            )
        } catch (_: Exception) {
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupHiddenWebView() {
        try {
            windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val wv = WebView(applicationContext)
            wv.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                useWideViewPort = true
                loadWithOverviewMode = true
                userAgentString = FbLoginActivity.MOBILE_UA
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            }

            wv.webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<android.net.Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    pendingFileCallback?.onReceiveValue(null)
                    pendingFileCallback = filePathCallback
                    val f = pendingImageFile
                    if (f != null && f.exists()) {
                        val uri = android.net.Uri.fromFile(f)
                        pendingFileCallback?.onReceiveValue(arrayOf(uri))
                        pendingFileCallback = null
                        return true
                    }
                    pendingFileCallback?.onReceiveValue(null)
                    pendingFileCallback = null
                    return true
                }
            }

            val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

            val params = WindowManager.LayoutParams(
                420, 820, layoutType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = -2000
                y = -2000
            }

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || android.provider.Settings.canDrawOverlays(this)) {
                windowManager?.addView(wv, params)
            }
            hiddenWebView = wv
        } catch (_: Exception) {
            hiddenWebView = WebView(applicationContext).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.userAgentString = FbLoginActivity.MOBILE_UA
            }
        }
    }

    private fun processNextInCampaign(campaignId: Int) {
        if (shouldAbortCurrent) return
        val campaign = db.getAllCampaigns().find { it.id == campaignId }
        if (campaign == null || campaign.status != "running") {
            isRunning = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        val extra = JSONObject(campaign.extraJson)
        val queue = extra.optJSONArray("queue") ?: JSONArray()
        val history = extra.optJSONArray("history") ?: JSONArray()

        if (queue.length() == 0) {
            extra.put("next_post_at_ms", 0L)
            extra.put("chosen_wait_sec", 0)
            extra.put("current_action_label", "اكتملت الحملة بالكامل ✅")
            db.updateCampaignProgress(
                id = campaignId,
                status = "completed",
                sentCount = campaign.sentCount,
                failedCount = campaign.failedCount,
                extraJson = extra.toString()
            )
            updateNotification("✅ اكتملت الحملة: نجح ${campaign.sentCount} | فشل ${campaign.failedCount}")
            isRunning = false
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelf()
            return
        }

        val item = queue.getJSONObject(0)
        val targetType = item.optString("target_type", "group")
        val targetUrl = item.optString("target_url", "")
        val targetName = item.optString("target_name", "")
        val accountUid = item.optString("account_uid", "")
        val accountName = item.optString("account_name", "")
        val isPage = item.optBoolean("is_page", false)
        val pageId = item.optString("page_id", "")
        val pageName = item.optString("page_name", "")
        val identityLabel = item.optString("identity_label", accountName)
        val postText = item.optString("post_text", "")
        val imagePath = item.optString("image_path", "")

        extra.put("next_post_at_ms", 0L)
        extra.put("chosen_wait_sec", 0)
        extra.put("current_action_label", "🚀 جاري النشر الآن في: $targetName")
        db.updateCampaignProgress(
            id = campaignId,
            status = "running",
            sentCount = campaign.sentCount,
            failedCount = campaign.failedCount,
            extraJson = extra.toString()
        )

        updateNotification("🚀 جاري النشر في: $targetName ($identityLabel)")

        val account = db.getAllAccounts().find { it.uid == accountUid }
        if (account == null) {
            recordResultAndScheduleNext(
                campaignId, item, false,
                "الحساب غير موجود بقاعدة البيانات",
                campaign.delayMinSec, campaign.delayMaxSec
            )
            return
        }

        executeWebViewPost(
            account = account,
            targetType = targetType,
            targetUrl = targetUrl,
            isPage = isPage,
            pageId = pageId,
            pageName = pageName,
            postText = postText,
            imagePath = imagePath
        ) { success, detail ->
            if (shouldAbortCurrent) return@executeWebViewPost
            recordResultAndScheduleNext(
                campaignId, item, success, detail,
                campaign.delayMinSec, campaign.delayMaxSec
            )
        }
    }

    private fun executeWebViewPost(
        account: AccountEntity,
        targetType: String,
        targetUrl: String,
        isPage: Boolean,
        pageId: String,
        pageName: String,
        postText: String,
        imagePath: String,
        onDone: (Boolean, String) -> Unit
    ) {
        val wv = hiddenWebView
        if (wv == null) {
            onDone(false, "تعذر تهيئة المتصفح الداخلي")
            return
        }

        pendingImageFile = if (imagePath.isNotBlank()) File(imagePath) else null

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(wv, true)
        cm.removeAllCookies {
            val hosts = listOf(
                "https://m.facebook.com",
                "https://www.facebook.com",
                "https://facebook.com"
            )
            account.cookies.split(";").forEach { part ->
                val p = part.trim()
                val eq = p.indexOf('=')
                if (eq > 0) {
                    val k = p.substring(0, eq).trim()
                    val v = p.substring(eq + 1).trim()
                    if (k.isNotBlank() && v.isNotBlank()) {
                        hosts.forEach { host ->
                            cm.setCookie(host, "$k=$v; Path=/; Secure")
                        }
                    }
                }
            }
            cm.flush()

            val check = cm.getCookie("https://m.facebook.com") ?: ""
            if (!check.contains("c_user=") || !check.contains("xs=")) {
                onDone(false, "انتهت جلسة الحساب (يرجى إعادة تسجيل دخول الحساب)")
                return@removeAllCookies
            }

            wv.settings.userAgentString = FbLoginActivity.MOBILE_UA

            val mobileTargetUrl = when {
                targetType == "timeline" -> "https://m.facebook.com/me"
                targetUrl.contains("facebook.com") ->
                    targetUrl.replace("https://www.facebook.com", "https://m.facebook.com")
                        .replace("http://www.facebook.com", "https://m.facebook.com")
                        .replace("https://web.facebook.com", "https://m.facebook.com")
                else -> "https://m.facebook.com/groups/$targetUrl"
            }

            var stepHandled = false
            var timeoutRunnable: Runnable? = null

            fun finishOnce(ok: Boolean, msg: String) {
                if (stepHandled) return
                stepHandled = true
                timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                onDone(ok, msg)
            }

            timeoutRunnable = Runnable {
                finishOnce(false, "انتهت مهلة التحميل (بطء الإنترنت أو قيود من فيسبوك)")
            }
            mainHandler.postDelayed(timeoutRunnable, 45000)

            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (stepHandled) return
                    val cur = url ?: ""
                    if (cur.contains("login.php") || cur.contains("/login/") || cur.contains("checkpoint")) {
                        finishOnce(false, "الجلسة منتهية أو الحساب يطلب تحقق أمني (Checkpoint)")
                        return
                    }

                    mainHandler.postDelayed({
                        if (stepHandled) return@postDelayed
                        runSmartComposerJs(wv, postText, imagePath, isPage, pageName, 0) { ok, msg ->
                            finishOnce(ok, msg)
                        }
                    }, 3200)
                }
            }

            wv.loadUrl(mobileTargetUrl)
        }
    }

    private fun runSmartComposerJs(
        wv: WebView,
        postText: String,
        imagePath: String,
        isPage: Boolean,
        pageName: String,
        retryCount: Int,
        callback: (Boolean, String) -> Unit
    ) {
        val escapedText = JSONObject.quote(postText)
        val escapedPageName = JSONObject.quote(pageName)
        val hasImage = imagePath.isNotBlank() && File(imagePath).exists()

        // الخطوة 1: البحث الشامل عبر TreeWalker عن مربع "اكتب شيئاً..." أو فتح المحرر مباشرة
        val openComposerJs = """
            (function() {
                var bodyTxt = (document.body && document.body.innerText) ? document.body.innerText : '';
                if (bodyTxt.indexOf('تسجيل الدخول إلى فيسبوك') !== -1 || bodyTxt.indexOf('Log into Facebook') !== -1) {
                    return 'NOT_LOGGED_IN';
                }

                // إذا كان مربع الكتابة مفتوحاً بالفعل
                var existingBox = document.querySelector('textarea[name="xc_message"], textarea, div[contenteditable="true"], div[role="textbox"]');
                if (existingBox && existingBox.offsetParent !== null) {
                    return 'BOX_READY';
                }

                // البحث الدقيق في كل العقد النصية بالصفحة عن عبارات فتح صندوق النشر
                var phrases = [
                    'اكتب شيئاً...',
                    'اكتب شيئاً',
                    'بم تفكر؟',
                    'مشاركة فكرة...',
                    'إنشاء منشور',
                    'Write something...',
                    'Write something',
                    "What's on your mind"
                ];

                var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null, false);
                var node;
                while (node = walker.nextNode()) {
                    var val = (node.nodeValue || '').replace(/\s+/g, ' ').trim();
                    if (!val) continue;
                    for (var i = 0; i < phrases.length; i++) {
                        if (val === phrases[i] || val.indexOf(phrases[i]) !== -1) {
                            var el = node.parentElement;
                            if (!el) continue;
                            // الصعود لأقرب عنصر تفاعلي أو حاوية الصندوق
                            var clickable = el.closest('[role="button"], button, a, [tabindex], [data-sigil]') || el;
                            clickable.scrollIntoView({block: 'center'});
                            clickable.click();
                            if (el !== clickable) el.click();
                            return 'OPENED_COMPOSER:' + val;
                        }
                    }
                }

                // محاولة احتياطية عبر أزرار aria-label أو placeholder
                var alt = document.querySelector('[aria-label*="اكتب"], [aria-label*="Write"], [aria-label*="منشور"], [placeholder*="اكتب"], [placeholder*="Write"]');
                if (alt) {
                    alt.click();
                    return 'OPENED_ALT';
                }

                if (bodyTxt.indexOf('انضمام إلى المجموعة') !== -1 || bodyTxt.indexOf('Join group') !== -1) {
                    return 'NEED_JOIN';
                }

                return 'NOT_FOUND';
            })();
        """.trimIndent()

        wv.evaluateJavascript(openComposerJs) { res ->
            val clean = res?.trim()?.removeSurrounding("\"") ?: ""
            when {
                clean == "NOT_LOGGED_IN" -> {
                    callback(false, "الجلسة غير مسجلة الدخول داخل المتصفح الداخلي")
                }
                clean == "NEED_JOIN" -> {
                    callback(false, "الحساب غير منضم لهذا الكروب (يتطلب انضمام أولاً)")
                }
                clean == "NOT_FOUND" -> {
                    if (retryCount < 3) {
                        // تمرير الصفحة قليلاً لتحميل عناصر React الكسولة ثم إعادة المحاولة
                        wv.evaluateJavascript("window.scrollBy(0, 220);") {}
                        mainHandler.postDelayed({
                            runSmartComposerJs(wv, postText, imagePath, isPage, pageName, retryCount + 1, callback)
                        }, 2200)
                    } else {
                        callback(false, "صندوق النشر غير متاح في هذا الكروب (قد يتطلب انضماماً أو موافقة)")
                    }
                }
                else -> {
                    // تم فتح المحرر؛ ننتظر 2.5 ثانية ليكتمل ظهور حقل النص وزر النشر
                    mainHandler.postDelayed({
                        fillAndSubmitPost(wv, escapedText, escapedPageName, isPage, hasImage, 0, callback)
                    }, 2500)
                }
            }
        }
    }

    private fun fillAndSubmitPost(
        wv: WebView,
        escapedText: String,
        escapedPageName: String,
        isPage: Boolean,
        hasImage: Boolean,
        attempt: Int,
        callback: (Boolean, String) -> Unit
    ) {
        val fillJs = """
            (function() {
                var txt = $escapedText;
                var box = document.querySelector('textarea[name="xc_message"], textarea, div[contenteditable="true"], div[role="textbox"]');
                if (!box) return 'NO_INPUT';

                box.focus();
                if (box.tagName === 'TEXTAREA' || box.tagName === 'INPUT') {
                    var nativeSetter = Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype, 'value').set;
                    if (nativeSetter) {
                        nativeSetter.call(box, txt);
                    } else {
                        box.value = txt;
                    }
                    box.dispatchEvent(new Event('input', { bubbles: true }));
                    box.dispatchEvent(new Event('change', { bubbles: true }));
                } else {
                    box.innerText = txt;
                    box.dispatchEvent(new InputEvent('input', { bubbles: true, data: txt, inputType: 'insertText' }));
                }

                if ($hasImage) {
                    var fileInp = document.querySelector('input[type="file"]');
                    if (fileInp) fileInp.click();
                }
                return 'TEXT_FILLED';
            })();
        """.trimIndent()

        wv.evaluateJavascript(fillJs) { fillRes ->
            val state = fillRes?.trim()?.removeSurrounding("\"") ?: ""
            if (state == "NO_INPUT") {
                if (attempt < 3) {
                    mainHandler.postDelayed({
                        fillAndSubmitPost(wv, escapedText, escapedPageName, isPage, hasImage, attempt + 1, callback)
                    }, 1800)
                } else {
                    callback(false, "فُتح الصندوق لكن لم يظهر حقل الكتابة (تحديث واجهة فيسبوك)")
                }
                return@evaluateJavascript
            }

            val waitBeforeClick = if (hasImage) 4000L else 1800L
            mainHandler.postDelayed({
                val submitJs = """
                    (function() {
                        var labels = ['نشر', 'Post', 'مشاركة', 'Share', 'Submit'];
                        // أولاً: أزرار submit الصريحة
                        var submitBtn = document.querySelector('button[type="submit"], input[type="submit"], button[name="view_post"]');
                        if (submitBtn && !submitBtn.disabled) {
                            submitBtn.click();
                            return 'CLICKED_SUBMIT';
                        }

                        // ثانياً: البحث بالنص في الأزرار وعناصر role="button"
                        var candidates = document.querySelectorAll('button, [role="button"], input[type="button"], div[tabindex="0"]');
                        for (var i = 0; i < candidates.length; i++) {
                            var el = candidates[i];
                            var t = (el.innerText || el.value || el.getAttribute('aria-label') || '').trim();
                            if (labels.indexOf(t) !== -1) {
                                if (el.getAttribute('aria-disabled') === 'true' || el.disabled) {
                                    return 'BTN_DISABLED';
                                }
                                el.click();
                                return 'CLICKED:' + t;
                            }
                        }
                        return 'NO_POST_BTN';
                    })();
                """.trimIndent()

                wv.evaluateJavascript(submitJs) { clickRes ->
                    val cState = clickRes?.trim()?.removeSurrounding("\"") ?: ""
                    when {
                        cState == "BTN_DISABLED" -> {
                            callback(false, "زر النشر معطّل (قد يكون النص فارغاً أو الكروب يفرض قيوداً)")
                        }
                        cState == "NO_POST_BTN" -> {
                            callback(false, "تعذر العثور على زر (نشر) بعد كتابة المحتوى")
                        }
                        else -> {
                            mainHandler.postDelayed({
                                callback(true, "تم النشر بنجاح")
                            }, 3500)
                        }
                    }
                }
            }, waitBeforeClick)
        }
    }

    private fun recordResultAndScheduleNext(
        campaignId: Int,
        item: JSONObject,
        success: Boolean,
        detail: String,
        delayMinSec: Int,
        delayMaxSec: Int
    ) {
        val campaign = db.getAllCampaigns().find { it.id == campaignId } ?: return
        val extra = JSONObject(campaign.extraJson)
        val queue = extra.optJSONArray("queue") ?: JSONArray()
        val history = extra.optJSONArray("history") ?: JSONArray()

        if (queue.length() > 0) {
            queue.remove(0)
        }

        val logEntry = JSONObject().apply {
            put("target_name", item.optString("target_name", ""))
            put("target_url", item.optString("target_url", ""))
            put("account_name", item.optString("account_name", ""))
            put("identity_label", item.optString("identity_label", ""))
            put("success", success)
            put("detail", detail)
            put("timestamp", System.currentTimeMillis())
        }
        history.put(logEntry)

        val newSent = campaign.sentCount + if (success) 1 else 0
        val newFailed = campaign.failedCount + if (!success) 1 else 0

        extra.put("queue", queue)
        extra.put("history", history)

        if (queue.length() == 0 || campaign.status != "running" || shouldAbortCurrent) {
            extra.put("next_post_at_ms", 0L)
            extra.put("chosen_wait_sec", 0)
            extra.put("current_action_label", if (queue.length() == 0) "اكتملت الحملة ✅" else "")
            val finalStatus = if (queue.length() == 0) "completed" else campaign.status
            db.updateCampaignProgress(campaignId, finalStatus, newSent, newFailed, extra.toString())
            if (queue.length() == 0) {
                updateNotification("✅ اكتملت الحملة: نجح $newSent | فشل $newFailed")
                isRunning = false
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf()
            }
            return
        }

        // اختيار مدة انتظار عشوائية بالثواني بين الحد الأدنى والأقصى
        val minS = delayMinSec.coerceAtLeast(5)
        val maxS = delayMaxSec.coerceAtLeast(minS)
        val waitSec = if (maxS > minS) Random.nextInt(minS, maxS + 1) else minS
        val nextPostAtMs = System.currentTimeMillis() + (waitSec * 1000L)

        extra.put("next_post_at_ms", nextPostAtMs)
        extra.put("chosen_wait_sec", waitSec)
        extra.put("current_action_label", "")

        db.updateCampaignProgress(campaignId, "running", newSent, newFailed, extra.toString())

        val minPart = waitSec / 60
        val secPart = waitSec % 60
        updateNotification("⏳ المنشور التالي بعد ${String.format("%02d:%02d", minPart, secPart)} | نجح: $newSent")

        mainHandler.postDelayed({
            processNextInCampaign(campaignId)
        }, waitSec * 1000L)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "حملات النشر التلقائي",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, CampaignsActivity::class.java)
        val pi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("AutoFB - النشر التلقائي")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_send)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onDestroy() {
        isRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        try {
            hiddenWebView?.let { windowManager?.removeView(it) }
            hiddenWebView?.destroy()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }
}

package com.autofb.app.core.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.app.NotificationCompat
import com.autofb.app.core.storage.LocalDbHelper
import kotlinx.coroutines.*

class PublishForegroundService : Service() {

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private lateinit var db: LocalDbHelper
    private val mainHandler = Handler(Looper.getMainLooper())
    private var isRunningLoop = false

    companion object {
        const val CHANNEL_ID = "autofb_publish_channel"
        const val NOTIF_ID = 1001
        const val ACTION_STOP_ALL = "com.autofb.app.STOP_ALL"
    }

    override fun onCreate() {
        super.onCreate()
        db = LocalDbHelper(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_ALL) {
            db.pauseAllCampaigns()
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildNotification("اوتو فيسبوك جاهز للنشر", "جاري فحص الحملات النشطة...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        if (!isRunningLoop) {
            isRunningLoop = true
            startPublishingLoop()
        }
        return START_STICKY
    }

    private fun startPublishingLoop() {
        serviceScope.launch {
            var postsSinceCooldown = 0
            while (isActive) {
                val task = db.getNextPendingTask()
                if (task == null) {
                    updateNotification("اكتملت الحملات ✅", "لا توجد مهام نشر متبقية حالياً.")
                    isRunningLoop = false
                    delay(4000)
                    stopSelf()
                    break
                }

                val camp = db.getCampaignById(task.campaignId)
                val acc = db.getAccountById(task.assignedAccountId)
                if (camp == null || camp.status != "running" || acc == null) {
                    db.updateTaskResult(task.id, task.campaignId, false, "", "الحملة متوقفة أو الحساب غير متاح")
                    continue
                }

                updateNotification(
                    "جاري النشر: ${camp.name}",
                    "الكروب: ${task.groupName} (${camp.successCount + camp.failedCount + 1}/${camp.totalTasks})"
                )

                val fullText = buildString {
                    if (camp.postText.isNotBlank()) append(camp.postText.trim())
                    if (camp.linkUrl.isNotBlank()) {
                        if (isNotEmpty()) append("\n")
                        append(camp.linkUrl.trim())
                    }
                }

                val (ok, note) = publishViaHiddenWebView(acc.cookies, task.groupUrl, fullText, camp.mediaUri)
                db.updateTaskResult(task.id, camp.id, ok, task.groupUrl, note)
                if (!ok) {
                    db.logError(acc.fbName, camp.name, task.groupName, note)
                }

                postsSinceCooldown++
                if (camp.cooldownEvery > 0 && postsSinceCooldown >= camp.cooldownEvery) {
                    postsSinceCooldown = 0
                    updateNotification(
                        "استراحة أمان تلقائية ⏸",
                        "الانتظار ${camp.cooldownMinutes} دقيقة لحماية الحساب..."
                    )
                    delay(camp.cooldownMinutes * 60_000L)
                } else {
                    val waitMins = camp.intervalMinutes.coerceAtLeast(1)
                    updateNotification(
                        "انتظار الفاصل الزمني ⏳",
                        "المنشور القادم بعد $waitMins دقيقة..."
                    )
                    delay(waitMins * 60_000L)
                }
            }
        }
    }

    private suspend fun publishViaHiddenWebView(
        cookies: String,
        groupUrl: String,
        textToPost: String,
        mediaUriStr: String
    ): Pair<Boolean, String> = suspendCancellableCoroutine { cont ->
        mainHandler.post {
            try {
                val webView = WebView(applicationContext)
                val cm = CookieManager.getInstance()
                cm.removeAllCookies(null)
                cm.flush()
                cm.setAcceptCookie(true)
                cookies.split(";").forEach { part ->
                    val t = part.trim()
                    if (t.isNotEmpty()) cm.setCookie("https://m.facebook.com", t)
                }
                cm.flush()

                webView.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    allowFileAccess = true
                    allowContentAccess = true
                    userAgentString = "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
                }

                // تمرير الصورة أو الفيديو أو الملف تلقائياً عند فتح نافذة الاختيار داخل فيسبوك
                webView.webChromeClient = object : WebChromeClient() {
                    override fun onShowFileChooser(
                        webView: WebView?,
                        filePathCallback: ValueCallback<Array<Uri>>?,
                        fileChooserParams: FileChooserParams?
                    ): Boolean {
                        if (mediaUriStr.isNotEmpty()) {
                            try {
                                filePathCallback?.onReceiveValue(arrayOf(Uri.parse(mediaUriStr)))
                                return true
                            } catch (_: Exception) {
                            }
                        }
                        filePathCallback?.onReceiveValue(null)
                        return true
                    }
                }

                var finished = false
                fun finishOnce(ok: Boolean, msg: String) {
                    if (finished) return
                    finished = true
                    webView.destroy()
                    if (cont.isActive) cont.resume(Pair(ok, msg)) {}
                }

                val timeoutMs = if (mediaUriStr.isNotEmpty()) 75_000L else 45_000L
                mainHandler.postDelayed({ finishOnce(false, "انتهت مهلة تحميل صفحة الكروب أو رفع المرفق") }, timeoutMs)

                webView.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (finished || view == null) return
                        val u = url.orEmpty().lowercase()
                        if (u.contains("login") || u.contains("checkpoint")) {
                            finishOnce(false, "انتهت جلسة الحساب أو طلب تحقق أمني")
                            return
                        }

                        val escapedText = textToPost
                            .replace("\\", "\\\\")
                            .replace("'", "\\'")
                            .replace("\n", "\\n")

                        mainHandler.postDelayed({
                            val jsClickComposer = """
                                (function() {
                                    var btns = document.querySelectorAll("div[role='button'], button");
                                    for (var i = 0; i < btns.length; i++) {
                                        var t = (btns[i].innerText || '').trim();
                                        if (t.indexOf('اكتب شيئاً') !== -1 || t.indexOf('Write something') !== -1 || t.indexOf('إنشاء منشور') !== -1) {
                                            btns[i].click();
                                            return 'CLICKED';
                                        }
                                    }
                                    return 'NO_COMPOSER';
                                })();
                            """.trimIndent()

                            view.evaluateJavascript(jsClickComposer) { res ->
                                if (!res.contains("CLICKED")) {
                                    finishOnce(false, "مربع النشر غير متاح (الكروب مغلق أو يتطلب انضماماً)")
                                    return@evaluateJavascript
                                }
                                mainHandler.postDelayed({
                                    val hasMedia = mediaUriStr.isNotEmpty()
                                    val waitBeforePostMs = if (hasMedia) 8000 else 1500
                                    val jsFillAndPost = """
                                        (function() {
                                            var box = document.querySelector("textarea, div[role='textbox']");
                                            if (box && '$escapedText'.length > 0) {
                                                box.focus();
                                                if (box.tagName === 'TEXTAREA') {
                                                    box.value = '$escapedText';
                                                    box.dispatchEvent(new Event('input', { bubbles: true }));
                                                } else {
                                                    box.innerText = '$escapedText';
                                                    box.dispatchEvent(new InputEvent('input', { bubbles: true }));
                                                }
                                            }
                                            if (${hasMedia}) {
                                                var fileInp = document.querySelector("input[type='file']");
                                                if (fileInp) {
                                                    fileInp.click();
                                                } else {
                                                    var mediaBtns = document.querySelectorAll("div[role='button'], button");
                                                    for (var m = 0; m < mediaBtns.length; m++) {
                                                        var mt = (mediaBtns[m].innerText || mediaBtns[m].getAttribute('aria-label') || '').trim();
                                                        if (mt.indexOf('صورة') !== -1 || mt.indexOf('Photo') !== -1 || mt.indexOf('فيديو') !== -1) {
                                                            mediaBtns[m].click();
                                                            break;
                                                        }
                                                    }
                                                }
                                            }
                                            setTimeout(function() {
                                                var postBtns = document.querySelectorAll("button, div[role='button']");
                                                for (var j = 0; j < postBtns.length; j++) {
                                                    var lbl = (postBtns[j].innerText || postBtns[j].getAttribute('aria-label') || '').trim();
                                                    if (lbl === 'نشر' || lbl === 'Post') {
                                                        postBtns[j].click();
                                                        break;
                                                    }
                                                }
                                            }, $waitBeforePostMs);
                                            return 'POSTING';
                                        })();
                                    """.trimIndent()

                                    view.evaluateJavascript(jsFillAndPost) { r2 ->
                                        if (!r2.contains("POSTING")) {
                                            finishOnce(false, "تعذر العثور على مربع كتابة المنشور")
                                        } else {
                                            val finalWait = if (hasMedia) 14_000L else 5_000L
                                            mainHandler.postDelayed({
                                                finishOnce(true, "تم إرسال المنشور بنجاح")
                                            }, finalWait)
                                        }
                                    }
                                }, 2500L)
                            }
                        }, 3000L)
                    }
                }
                webView.loadUrl(groupUrl)
            } catch (e: Exception) {
                if (cont.isActive) cont.resume(Pair(false, e.message ?: "خطأ غير متوقع")) {}
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "النشر التلقائي - اوتو فيسبوك",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(title: String, body: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(body)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(title: String, body: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(title, body))
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

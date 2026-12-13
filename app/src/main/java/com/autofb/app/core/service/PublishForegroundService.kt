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
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.app.NotificationCompat
import com.autofb.app.R
import com.autofb.app.core.api.ApiClient
import com.autofb.app.core.storage.CampaignItem
import com.autofb.app.core.storage.FbAccountItem
import com.autofb.app.core.storage.LocalDbHelper
import com.autofb.app.core.storage.SessionManager
import com.autofb.app.features.accounts.FbLoginActivity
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
import org.json.JSONArray
import org.json.JSONObject

class PublishForegroundService : Service() {

    companion object {
        const val ACTION_START = "com.autofb.app.ACTION_START_PUBLISH"
        const val ACTION_PAUSE = "com.autofb.app.ACTION_PAUSE_PUBLISH"
        const val ACTION_STOP = "com.autofb.app.ACTION_STOP_PUBLISH"
        const val ACTION_SHUTDOWN_APP = "com.autofb.app.ACTION_SHUTDOWN_APP"
        const val EXTRA_CAMPAIGN_ID = "campaign_id"
        const val EXTRA_POST_TEXT = "post_text"
        const val EXTRA_MEDIA_URIS = "media_uris"
        const val EXTRA_INTERVAL_SEC = "interval_sec"

        private const val CHANNEL_ID = "autofb_publish_channel"
        private const val NOTIF_ID = 4041
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 13; SM-G991B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var workerJob: Job? = null
    private lateinit var db: LocalDbHelper
    private lateinit var session: SessionManager
    private var hiddenWebView: WebView? = null
    private var activeCampaignId: Long = -1L

    data class QueueTaskItem(
        val taskId: String,
        val accountId: Long,
        val fbUserId: String,
        val accountName: String,
        val identityLabel: String,
        val pageId: String,
        val groupId: String,
        val groupName: String,
        val groupUrl: String,
        val variantIndex: Int = -1
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("task_id", taskId)
            put("account_id", accountId)
            put("fb_user_id", fbUserId)
            put("account_name", accountName)
            put("identity_label", identityLabel)
            put("page_id", pageId)
            put("group_id", groupId)
            put("group_name", groupName)
            put("group_url", groupUrl)
            put("variant_index", variantIndex)
        }

        companion object {
            fun fromJson(obj: JSONObject): QueueTaskItem = QueueTaskItem(
                taskId = obj.optString("task_id", ""),
                accountId = obj.optLong("account_id", 0L),
                fbUserId = obj.optString("fb_user_id", ""),
                accountName = obj.optString("account_name", ""),
                identityLabel = obj.optString("identity_label", ""),
                pageId = obj.optString("page_id", ""),
                groupId = obj.optString("group_id", ""),
                groupName = obj.optString("group_name", ""),
                groupUrl = obj.optString("group_url", ""),
                variantIndex = obj.optInt("variant_index", -1)
            )
        }
    }

    private sealed class PostOutcome {
        data class Success(val postUrl: String, val pendingApproval: Boolean, val postedAnonymously: Boolean) : PostOutcome()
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
        val action = intent?.action ?: ACTION_START
        val incomingCampId = intent?.getLongExtra(EXTRA_CAMPAIGN_ID, -1L) ?: -1L

        if (action == ACTION_SHUTDOWN_APP) {
            session.clearInMemoryVerification()
            workerJob?.cancel()
            updateNotification("تم إيقاف المحرك وإغلاق البرنامج")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        if (action == ACTION_PAUSE) {
            if (incomingCampId > 0L) {
                val camp = db.getAllCampaigns().find { it.id == incomingCampId }
                if (camp != null) {
                    db.updateCampaignProgress(camp.id, "paused", camp.successCount, camp.failCount)
                }
            }
            if (incomingCampId <= 0L || incomingCampId == activeCampaignId) {
                workerJob?.cancel()
                updateNotification("⏸️ تم إيقاف الحملة مؤقتاً")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }

        if (action == ACTION_STOP) {
            if (incomingCampId > 0L) {
                val camp = db.getAllCampaigns().find { it.id == incomingCampId }
                if (camp != null) {
                    db.updateCampaignProgress(camp.id, "stopped", camp.successCount, camp.failCount)
                    db.setRowExtraField("campaigns", camp.id, "remaining_tasks", JSONArray())
                }
                if (incomingCampId == activeCampaignId) {
                    workerJob?.cancel()
                    updateNotification("🛑 تم إيقاف الحملة نهائياً")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            } else {
                db.getAllCampaigns().filter { it.status == "running" || it.status == "paused" }.forEach {
                    db.updateCampaignProgress(it.id, "stopped", it.successCount, it.failCount)
                }
                workerJob?.cancel()
                updateNotification("🛑 تم إيقاف جميع الحملات")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }

        val campaignId = incomingCampId
        activeCampaignId = campaignId
        val fallbackPostText = intent?.getStringExtra(EXTRA_POST_TEXT) ?: ""
        val fallbackIntervalSec = intent?.getIntExtra(EXTRA_INTERVAL_SEC, 30) ?: 30

        startForeground(NOTIF_ID, buildNotification("جاري التحقق من الترخيص وتجهيز طابور النشر..."))

        workerJob?.cancel()
        workerJob = serviceScope.launch {
            runSequentialQueue(campaignId, fallbackPostText, fallbackIntervalSec)
        }

        return START_NOT_STICKY
    }

    private fun resolvePostTextForTask(campaignId: Long, fallbackPostText: String, task: QueueTaskItem, stepCounter: Int): String {
        val extra = db.getRowExtraObject("campaigns", campaignId)
        val variantsArr = extra.optJSONArray("variants")
        var chosen = fallbackPostText
        if (variantsArr != null && variantsArr.length() > 0) {
            val validList = mutableListOf<String>()
            for (i in 0 until variantsArr.length()) {
                val t = variantsArr.optString(i, "").trim()
                if (t.isNotEmpty()) validList.add(t)
            }
            if (validList.isNotEmpty()) {
                chosen = if (task.variantIndex in validList.indices) {
                    validList[task.variantIndex]
                } else {
                    validList[stepCounter % validList.size]
                }
            }
        }
        val addGroupName = extra.optBoolean("add_group_name", false)
        val antiSpam = extra.optBoolean("anti_spam", false)
        return buildString {
            if (addGroupName && task.groupName.isNotBlank()) {
                append(task.groupName.trim()).append("\n\n")
            }
            append(chosen.trim())
            if (antiSpam) {
                val codeTag = (1000..9999).random()
                append("\n\n#$codeTag")
            }
        }
    }

    private suspend fun runSequentialQueue(
        campaignId: Long,
        fallbackPostText: String,
        fallbackIntervalSec: Int
    ) {
        val code = session.getCode()
        val deviceId = session.getDeviceId()
        if (code.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        val initialCamp = withContext(Dispatchers.IO) {
            db.getAllCampaigns().find { it.id == campaignId }
        }
        val activePostText = initialCamp?.postText?.ifBlank { fallbackPostText } ?: fallbackPostText
        val activeIntervalSec = (initialCamp?.intervalSeconds ?: fallbackIntervalSec).coerceAtLeast(10)

        var successTotal = initialCamp?.successCount ?: 0
        var failTotal = initialCamp?.failCount ?: 0

        var remainingTasks = withContext(Dispatchers.IO) {
            loadOrBuildRemainingTasks(campaignId)
        }

        if (remainingTasks.isEmpty()) {
            withContext(Dispatchers.IO) {
                db.updateCampaignProgress(campaignId, "completed", successTotal, failTotal)
            }
            updateNotification("✅ لا توجد مهام متبقية في طابور الحملة")
            delay(2000L)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        val activeIds = remainingTasks.map { it.fbUserId }.distinct()
        val includesPages = remainingTasks.any { it.pageId.isNotEmpty() }

        val startAuth = ApiClient.authorizeCampaign(code, deviceId, activeIds, includesPages)
        if (!startAuth.optBoolean("ok", false)) {
            withContext(Dispatchers.IO) {
                db.updateCampaignProgress(campaignId, "stopped", successTotal, failTotal)
            }
            updateNotification("⛔ تم إيقاف الحملة: ${startAuth.optString("error", "رفض الترخيص")}")
            delay(3000L)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        session.applyServerPayload(code, startAuth)

        withContext(Dispatchers.IO) {
            db.updateCampaignProgress(campaignId, "running", successTotal, failTotal)
        }

        var currentOpenedAccountId = -1L
        var lastServerCheckAtMs = System.currentTimeMillis()
        var stopStatusToPersist = "completed"
        var stepIndex = 0

        try {
            while (true) {
                val liveCamp: CampaignItem? = withContext(Dispatchers.IO) {
                    db.getAllCampaigns().find { it.id == campaignId }
                }
                if (liveCamp == null || liveCamp.status == "stopped") {
                    stopStatusToPersist = "stopped"
                    break
                }
                if (liveCamp.status == "paused") {
                    stopStatusToPersist = "paused"
                    break
                }

                val basePostText = liveCamp.postText.ifBlank { activePostText }
                val currentIntervalSec = liveCamp.intervalSeconds.coerceAtLeast(10)

                remainingTasks = withContext(Dispatchers.IO) {
                    readRemainingTasksFromDb(campaignId)
                }
                if (remainingTasks.isEmpty()) {
                    stopStatusToPersist = "completed"
                    break
                }

                val task = remainingTasks.first()
                val (currentPostText, useAnonymous) = withContext(Dispatchers.IO) {
                    val txt = resolvePostTextForTask(campaignId, basePostText, task, stepIndex++)
                    val anon = db.getRowExtraObject("campaigns", campaignId).optBoolean("anonymous_post", false)
                    txt to anon
                }

                if (System.currentTimeMillis() - lastServerCheckAtMs > 180_000L) {
                    val midAuth = ApiClient.verifyDuringCampaign(
                        code = code,
                        deviceId = deviceId,
                        activeFbIds = remainingTasks.map { it.fbUserId }.distinct(),
                        includesPages = remainingTasks.any { it.pageId.isNotEmpty() },
                        maxRetries = 5
                    )
                    if (!midAuth.optBoolean("ok", false)) {
                        val stopReason = midAuth.optString("error", "تم إيقاف الاشتراك من السيرفر")
                        withContext(Dispatchers.IO) {
                            db.addPublishLog(
                                campaignId,
                                task.accountName,
                                "نظام الحماية",
                                "-",
                                "stopped",
                                "⛔ $stopReason"
                            )
                        }
                        stopStatusToPersist = "stopped"
                        updateNotification("⛔ $stopReason")
                        delay(3000L)
                        break
                    }
                    session.applyServerPayload(code, midAuth)
                    lastServerCheckAtMs = System.currentTimeMillis()
                }

                val account = withContext(Dispatchers.IO) {
                    db.getAccountById(task.accountId) ?: db.getAccountByFbId(task.fbUserId)
                }

                if (account == null || account.status == "needs_update") {
                    withContext(Dispatchers.IO) {
                        removeAccountTasksFromQueue(campaignId, task.accountId)
                    }
                    continue
                }

                val cleanAccName = if (FbLoginActivity.isInvalidAccountTitle(account.name)) {
                    "حساب فيسبوك (${account.fbUserId})"
                } else {
                    account.name
                }

                if (currentOpenedAccountId != account.id) {
                    if (currentOpenedAccountId != -1L) {
                        closeAndWipeSession()
                        updateNotification("تبريد 10 ثوانٍ قبل فتح الحساب التالي ($cleanAccName)...")
                        delay(10_000L)
                    }
                    updateNotification("فتح جلسة الحساب: $cleanAccName (متبقي ${remainingTasks.size} مهام)")
                    openIsolatedSession(account)
                    currentOpenedAccountId = account.id
                }

                updateNotification("$cleanAccName ➔ ${task.groupName} (متبقي ${remainingTasks.size})")
                val outcome = publishSinglePost(account, task, currentPostText, useAnonymous)

                withContext(Dispatchers.IO) {
                    removeTaskFromQueue(campaignId, task.taskId)
                }

                val normalizedGroupUrl = normalizeBrowserUrl(
                    if (task.groupUrl.startsWith("http")) task.groupUrl else "https://www.facebook.com/groups/${task.groupId}/"
                )

                when (outcome) {
                    is PostOutcome.Success -> {
                        successTotal++
                        val finalPostUrl = normalizeBrowserUrl(outcome.postUrl.ifBlank { normalizedGroupUrl })
                        val anonNote = if (outcome.postedAnonymously) " (كمجهول الهوية 🕵️)" else ""
                        val statusMsg = if (outcome.pendingApproval) {
                            "تم إرسال المنشور$anonNote وبانتظار موافقة الأدمن\nالرابط: $finalPostUrl"
                        } else {
                            "تم النشر بنجاح$anonNote\nالرابط: $finalPostUrl"
                        }
                        withContext(Dispatchers.IO) {
                            db.addPublishLog(
                                campaignId,
                                cleanAccName,
                                task.identityLabel,
                                task.groupName,
                                "success",
                                statusMsg
                            )
                            saveSuccessLinkEntry(
                                campaignId = campaignId,
                                groupName = task.groupName,
                                groupUrl = normalizedGroupUrl,
                                postUrl = finalPostUrl,
                                pendingApproval = outcome.pendingApproval,
                                accountName = cleanAccName,
                                identityName = task.identityLabel
                            )
                            db.updateCampaignProgress(campaignId, "running", successTotal, failTotal)
                        }
                        val hasMore = withContext(Dispatchers.IO) {
                            readRemainingTasksFromDb(campaignId).isNotEmpty()
                        }
                        if (hasMore) {
                            updateNotification("✅ نجح النشر في (${task.groupName}) — انتظار ${currentIntervalSec} ثانية...")
                            delay(currentIntervalSec * 1000L)
                        }
                    }

                    is PostOutcome.GroupMinorError -> {
                        failTotal++
                        withContext(Dispatchers.IO) {
                            db.addPublishLog(
                                campaignId,
                                cleanAccName,
                                task.identityLabel,
                                task.groupName,
                                "failed",
                                outcome.reason
                            )
                            db.updateCampaignProgress(campaignId, "running", successTotal, failTotal)
                        }
                        delay(4000L)
                    }

                    is PostOutcome.AccountFatalError -> {
                        failTotal++
                        withContext(Dispatchers.IO) {
                            db.markAccountNeedsUpdate(account.id, outcome.reason)
                            removeAccountTasksFromQueue(campaignId, account.id)
                            db.addPublishLog(
                                campaignId,
                                cleanAccName,
                                task.identityLabel,
                                task.groupName,
                                "account_stopped",
                                "⚠️ توقف الحساب ويحتاج تحديث: ${outcome.reason}"
                            )
                            db.updateCampaignProgress(campaignId, "running", successTotal, failTotal)
                        }
                        closeAndWipeSession()
                        currentOpenedAccountId = -1L
                        updateNotification("⚠️ توقف ($cleanAccName) — جاري الانتقال للحساب التالي")
                        delay(3000L)
                    }
                }
            }

            withContext(Dispatchers.IO) {
                val latest = db.getAllCampaigns().find { it.id == campaignId }
                val finalState = if (latest?.status == "paused") "paused" else stopStatusToPersist
                db.updateCampaignProgress(campaignId, finalState, successTotal, failTotal)
            }

            if (stopStatusToPersist == "completed") {
                updateNotification("✅ اكتملت الحملة: نجح $successTotal | فشل $failTotal")
                delay(3000L)
            }
        } catch (_: CancellationException) {
            withContext(Dispatchers.IO) {
                val latest = db.getAllCampaigns().find { it.id == campaignId }
                val preserveStatus = if (latest?.status == "paused") "paused" else "stopped"
                db.updateCampaignProgress(campaignId, preserveStatus, successTotal, failTotal)
            }
        } finally {
            closeAndWipeSession()
            activeCampaignId = -1L
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun normalizeBrowserUrl(raw: String): String {
        return raw
            .replace("mbasic.facebook.com", "www.facebook.com")
            .replace("m.facebook.com", "www.facebook.com")
            .trim()
    }

    private fun toMobileGroupUrl(raw: String, groupId: String): String {
        if (raw.startsWith("http")) {
            return raw
                .replace("www.facebook.com", "m.facebook.com")
                .replace("mbasic.facebook.com", "m.facebook.com")
        }
        return "https://m.facebook.com/groups/$groupId/"
    }

    private fun saveSuccessLinkEntry(
        campaignId: Long,
        groupName: String,
        groupUrl: String,
        postUrl: String,
        pendingApproval: Boolean,
        accountName: String,
        identityName: String
    ) {
        val extra = db.getRowExtraObject("campaigns", campaignId)
        val arr = extra.optJSONArray("success_posts") ?: JSONArray()
        val entry = JSONObject().apply {
            put("group_name", groupName)
            put("group_url", groupUrl)
            put("post_url", postUrl)
            put("pending_approval", pendingApproval)
            put("account_name", accountName)
            put("identity_name", identityName)
            put("timestamp", System.currentTimeMillis())
        }
        arr.put(entry)
        db.setRowExtraField("campaigns", campaignId, "success_posts", arr)
    }

    private fun loadOrBuildRemainingTasks(campaignId: Long): List<QueueTaskItem> {
        val existing = readRemainingTasksFromDb(campaignId)
        if (existing.isNotEmpty()) return existing

        val groups = db.getSelectedGroups()
        val maxAcc = session.getMaxAccounts()
        val allowPages = session.isPagePostingEnabled()
        val accountsQueue = db.getAllAccounts()
            .take(maxAcc)
            .filter { acc ->
                acc.status != "needs_update" &&
                    (acc.publishPersonal || (allowPages && acc.pages.any { it.isEnabled }))
            }

        val built = mutableListOf<QueueTaskItem>()
        var seq = 1
        for (account in accountsQueue) {
            val cleanAccName = if (FbLoginActivity.isInvalidAccountTitle(account.name)) {
                "حساب فيسبوك (${account.fbUserId})"
            } else {
                account.name
            }
            val identities = mutableListOf<Pair<String, String>>()
            if (account.publishPersonal) {
                identities.add("الحساب الشخصي ($cleanAccName)" to "")
            }
            if (allowPages) {
                for (page in account.pages.filter { it.isEnabled }) {
                    identities.add("صفحة: ${page.pageName}" to page.pageId)
                }
            }
            for ((label, pid) in identities) {
                for (grp in groups) {
                    built.add(
                        QueueTaskItem(
                            taskId = "t_${campaignId}_${seq++}_${grp.groupId}",
                            accountId = account.id,
                            fbUserId = account.fbUserId,
                            accountName = cleanAccName,
                            identityLabel = label,
                            pageId = pid,
                            groupId = grp.groupId,
                            groupName = grp.name,
                            groupUrl = grp.url
                        )
                    )
                }
            }
        }

        saveRemainingTasksToDb(campaignId, built)
        return built
    }

    private fun readRemainingTasksFromDb(campaignId: Long): List<QueueTaskItem> {
        val extra = db.getRowExtraObject("campaigns", campaignId)
        val arr = extra.optJSONArray("remaining_tasks") ?: return emptyList()
        val list = mutableListOf<QueueTaskItem>()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { list.add(QueueTaskItem.fromJson(it)) }
        }
        return list
    }

    private fun saveRemainingTasksToDb(campaignId: Long, tasks: List<QueueTaskItem>) {
        val arr = JSONArray()
        tasks.forEach { arr.put(it.toJson()) }
        db.setRowExtraField("campaigns", campaignId, "remaining_tasks", arr)
    }

    private fun removeTaskFromQueue(campaignId: Long, taskId: String) {
        val updated = readRemainingTasksFromDb(campaignId).filterNot { it.taskId == taskId }
        saveRemainingTasksToDb(campaignId, updated)
    }

    private fun removeAccountTasksFromQueue(campaignId: Long, accountId: Long) {
        val updated = readRemainingTasksFromDb(campaignId).filterNot { it.accountId == accountId }
        saveRemainingTasksToDb(campaignId, updated)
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
                cm.setCookie("https://www.facebook.com", "$trimmed; Domain=.facebook.com; Path=/")
                cm.setCookie("https://m.facebook.com", "$trimmed; Domain=.facebook.com; Path=/")
            }
        }
        cm.flush()

        hiddenWebView = WebView(applicationContext).apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                userAgentString = MOBILE_UA
            }
        }
        hiddenWebView?.let { cm.setAcceptThirdPartyCookies(it, true) }
        delay(1500L)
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
        task: QueueTaskItem,
        postText: String,
        useAnonymous: Boolean
    ): PostOutcome {
        val wv = hiddenWebView ?: return PostOutcome.AccountFatalError("تعذر تهيئة متصفح الجلسة")
        val targetMobileUrl = toMobileGroupUrl(task.groupUrl, task.groupId)

        val pageResult = withTimeoutOrNull(45_000L) {
            val deferred = CompletableDeferred<PostOutcome>()
            var startedPosting = false
            val mainH = Handler(Looper.getMainLooper())

            fun tryOpenComposerWithRetry(view: WebView?, attempt: Int, onOpened: () -> Unit) {
                if (deferred.isCompleted || view == null) return
                view.evaluateJavascript(
                    """
                    (function() {
                        var bodyTxt = (document.body.innerText || '').toLowerCase();
                        if (bodyTxt.indexOf('تم حظرك') !== -1 || bodyTxt.indexOf('you\'re temporarily blocked') !== -1 ||
                            bodyTxt.indexOf('account has been locked') !== -1 || bodyTxt.indexOf('تم قفل حسابك') !== -1) {
                            return 'FATAL_BAN';
                        }

                        var existingBox = document.querySelector('[role="textbox"][contenteditable="true"], textarea[name="xc_message"], textarea');
                        if (existingBox && existingBox.offsetParent !== null) return 'ALREADY_OPEN';

                        var phrases = [
                            'اكتب شيئاً', 'اكتب شيئا', 'اكتب شيء',
                            'بم تفكر', 'إنشاء منشور', 'انشاء منشور',
                            'بدء مناقشة', 'انشر شيئاً', 'اكتب منشوراً',
                            'write something', 'create a public post',
                            'start discussion', 'post something', 'what\'s on your mind'
                        ];

                        var nodes = Array.from(document.querySelectorAll('[role="button"], button, a, div[tabindex="0"], span, div'));
                        for (var i = 0; i < nodes.length; i++) {
                            var el = nodes[i];
                            var txt = (el.innerText || '').trim().toLowerCase();
                            var aria = (el.getAttribute('aria-label') || '').trim().toLowerCase();
                            if (txt.length > 80 && aria.length > 80) continue;
                            for (var p = 0; p < phrases.length; p++) {
                                if ((txt && txt.indexOf(phrases[p]) !== -1) || (aria && aria.indexOf(phrases[p]) !== -1)) {
                                    el.click();
                                    return 'OPENED_COMPOSER';
                                }
                            }
                        }
                        return 'NOT_YET';
                    })();
                    """.trimIndent()
                ) { raw ->
                    val res = raw?.trim('"') ?: ""
                    when (res) {
                        "FATAL_BAN" -> {
                            if (!deferred.isCompleted) {
                                deferred.complete(PostOutcome.AccountFatalError("تم رصد حظر أو تقييد نشر على الحساب"))
                            }
                        }
                        "OPENED_COMPOSER", "ALREADY_OPEN" -> {
                            onOpened()
                        }
                        else -> {
                            if (attempt < 5) {
                                mainH.postDelayed({
                                    tryOpenComposerWithRetry(view, attempt + 1, onOpened)
                                }, 1500L)
                            } else if (!deferred.isCompleted) {
                                deferred.complete(
                                    PostOutcome.GroupMinorError("صندوق النشر غير متاح في هذا الكروب (قد يتطلب انضماماً أو موافقة)")
                                )
                            }
                        }
                    }
                }
            }

            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    val u = url ?: ""
                    if (u.contains("login.php") || u.contains("/login") || u.contains("checkpoint") || u.contains("recover")) {
                        if (!deferred.isCompleted) {
                            deferred.complete(
                                PostOutcome.AccountFatalError("انتهت صلاحية الجلسة أو الحساب مقيد (Checkpoint)")
                            )
                        }
                        return
                    }

                    if (!startedPosting) {
                        startedPosting = true
                        val escapedText = JSONObject.quote(postText)

                        // الخطوة 1: فتح صندوق الكتابة بمرونة مع إعادة المحاولة
                        mainH.postDelayed({
                            tryOpenComposerWithRetry(view, 0) {
                                // الخطوة 2: تفعيل النشر كمجهول الهوية إن كان مطلوباً ومدعوماً في الكروب
                                mainH.postDelayed({
                                    val anonJs = if (useAnonymous) {
                                        """
                                        (function() {
                                            var scope = document.querySelector('[role="dialog"]') || document;
                                            var candidates = Array.from(scope.querySelectorAll('[role="switch"], [role="checkbox"], [role="button"], label, span, div'));
                                            for (var i = 0; i < candidates.length; i++) {
                                                var el = candidates[i];
                                                var txt = (el.innerText || el.getAttribute('aria-label') || '').trim().toLowerCase();
                                                if (txt.indexOf('مجهول') !== -1 || txt.indexOf('anonymous') !== -1) {
                                                    var checked = el.getAttribute('aria-checked');
                                                    if (checked !== 'true') {
                                                        el.click();
                                                    }
                                                    return 'ANON_ENABLED';
                                                }
                                            }
                                            return 'ANON_NOT_SUPPORTED';
                                        })();
                                        """.trimIndent()
                                    } else {
                                        "(function(){ return 'ANON_SKIPPED'; })();"
                                    }

                                    view?.evaluateJavascript(anonJs) { anonRes ->
                                        val anonStatus = anonRes?.trim('"') ?: ""
                                        val wasAnonEnabled = anonStatus == "ANON_ENABLED"

                                        // الخطوة 3: تأكيد نافذة مجهول الهوية إن ظهرت + إدخال النص بمرونة
                                        mainH.postDelayed({
                                            view.evaluateJavascript(
                                                """
                                                (function() {
                                                    // الضغط على زر تأكيد النشر كمجهول (متابعة / Continue) إن ظهر
                                                    var confirmBtns = Array.from(document.querySelectorAll('[role="dialog"] [role="button"], button'));
                                                    for (var c = 0; c < confirmBtns.length; c++) {
                                                        var ct = (confirmBtns[c].innerText || confirmBtns[c].getAttribute('aria-label') || '').trim();
                                                        if (ct === 'متابعة' || ct === 'موافق' || ct === 'Continue' || ct === 'نشر كمجهول الهوية') {
                                                            confirmBtns[c].click();
                                                            break;
                                                        }
                                                    }

                                                    var textToPost = $escapedText;
                                                    var boxes = Array.from(document.querySelectorAll('[role="dialog"] [role="textbox"][contenteditable="true"], [role="textbox"][contenteditable="true"]'));
                                                    var box = boxes.length > 0 ? boxes[boxes.length - 1] : null;
                                                    if (!box) {
                                                        var ta = document.querySelector('textarea[name="xc_message"], textarea');
                                                        if (!ta) return 'NO_EDITOR';
                                                        ta.focus();
                                                        ta.value = textToPost;
                                                        ta.dispatchEvent(new Event('input', { bubbles: true }));
                                                        ta.dispatchEvent(new Event('change', { bubbles: true }));
                                                        return 'TYPED_TEXTAREA';
                                                    }
                                                    box.focus();
                                                    document.execCommand('selectAll', false, null);
                                                    document.execCommand('insertText', false, textToPost);
                                                    box.dispatchEvent(new InputEvent('input', { bubbles: true, data: textToPost, inputType: 'insertText' }));
                                                    return 'TYPED_RICH';
                                                })();
                                                """.trimIndent()
                                            ) { typeRes ->
                                                val cleanType = typeRes?.trim('"') ?: ""
                                                if (cleanType == "NO_EDITOR") {
                                                    if (!deferred.isCompleted) {
                                                        deferred.complete(PostOutcome.GroupMinorError("تعذر فتح محرر الكتابة في الكروب"))
                                                    }
                                                    return@evaluateJavascript
                                                }

                                                // الخطوة 4: الضغط على زر «تم» إن وجد في محرر الموبايل ثم زر «نشر / Post»
                                                mainH.postDelayed({
                                                    view.evaluateJavascript(
                                                        """
                                                        (function() {
                                                            var scope = document.querySelector('[role="dialog"]') || document;
                                                            var btns = Array.from(scope.querySelectorAll('[role="button"], button, input[type="submit"]'));
                                                            for (var k = 0; k < btns.length; k++) {
                                                                var l0 = (btns[k].getAttribute('aria-label') || btns[k].innerText || '').trim();
                                                                if (l0 === 'تم' || l0 === 'Done') {
                                                                    btns[k].click();
                                                                    break;
                                                                }
                                                            }
                                                            var postBtns = Array.from(document.querySelectorAll('[role="button"], button, input[type="submit"]'));
                                                            for (var i = 0; i < postBtns.length; i++) {
                                                                var b = postBtns[i];
                                                                var label = (b.getAttribute('aria-label') || b.innerText || b.value || '').trim();
                                                                if (label === 'نشر' || label === 'Post') {
                                                                    if (b.getAttribute('aria-disabled') === 'true' || b.disabled) {
                                                                        return 'BTN_DISABLED';
                                                                    }
                                                                    b.click();
                                                                    return 'CLICKED_POST';
                                                                }
                                                            }
                                                            return 'NO_POST_BTN';
                                                        })();
                                                        """.trimIndent()
                                                    ) { clickRes ->
                                                        val cleanClick = clickRes?.trim('"') ?: ""
                                                        if (cleanClick == "CLICKED_POST") {
                                                            mainH.postDelayed({
                                                                view.evaluateJavascript(
                                                                    """
                                                                    (function() {
                                                                        var bodyTxt = document.body.innerText || '';
                                                                        var isPending = bodyTxt.indexOf('موافقة المسؤول') !== -1 ||
                                                                                        bodyTxt.indexOf('موافقة المشرف') !== -1 ||
                                                                                        bodyTxt.indexOf('قيد المراجعة') !== -1 ||
                                                                                        bodyTxt.indexOf('pending approval') !== -1 ||
                                                                                        bodyTxt.indexOf('submitted for approval') !== -1;
                                                                        var postUrl = '';
                                                                        if (window.location.href && (window.location.href.indexOf('/posts/') !== -1 || window.location.href.indexOf('/permalink/') !== -1)) {
                                                                            postUrl = window.location.href;
                                                                        }
                                                                        if (!postUrl) {
                                                                            var links = Array.from(document.querySelectorAll('a[href*="/posts/"], a[href*="/permalink/"], a[href*="story_fbid="]'));
                                                                            for (var i = 0; i < links.length; i++) {
                                                                                var h = links[i].href || '';
                                                                                if (h.indexOf('facebook.com') !== -1) {
                                                                                    postUrl = h.split('?')[0];
                                                                                    break;
                                                                                }
                                                                            }
                                                                        }
                                                                        if (!postUrl && isPending) {
                                                                            var base = window.location.href.split('?')[0].replace(/\/+$/, '');
                                                                            if (base.indexOf('/groups/') !== -1) {
                                                                                postUrl = base + '/my_pending_content';
                                                                            }
                                                                        }
                                                                        return JSON.stringify({ pending: isPending, url: postUrl });
                                                                    })();
                                                                    """.trimIndent()
                                                                ) { infoRaw ->
                                                                    var extractedUrl = ""
                                                                    var isPending = false
                                                                    runCatching {
                                                                        val unquoted = JSONObject("{\"v\":$infoRaw}").optString("v", "{}")
                                                                        val obj = JSONObject(unquoted)
                                                                        isPending = obj.optBoolean("pending", false)
                                                                        extractedUrl = obj.optString("url", "")
                                                                    }
                                                                    if (!deferred.isCompleted) {
                                                                        deferred.complete(
                                                                            PostOutcome.Success(
                                                                                postUrl = extractedUrl.ifBlank { normalizeBrowserUrl(targetMobileUrl) },
                                                                                pendingApproval = isPending,
                                                                                postedAnonymously = wasAnonEnabled
                                                                            )
                                                                        )
                                                                    }
                                                                }
                                                            }, 5000L)
                                                        } else {
                                                            if (!deferred.isCompleted) {
                                                                deferred.complete(PostOutcome.GroupMinorError("تعذر الضغط على زر النشر ($cleanClick)"))
                                                            }
                                                        }
                                                    }
                                                }, 2000L)
                                            }
                                        }, if (wasAnonEnabled) 1400L else 600L)
                                    }
                                }, 1800L)
                            }
                        }, 2500L)
                    }
                }
            }
            wv.loadUrl(targetMobileUrl)
            deferred.await()
        }

        return pageResult ?: PostOutcome.GroupMinorError("انتهت مهلة تحميل صفحة الكروب")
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

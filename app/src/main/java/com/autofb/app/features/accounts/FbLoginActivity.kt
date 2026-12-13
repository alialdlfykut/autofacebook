package com.autofb.app.features.accounts

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.autofb.app.R
import com.autofb.app.core.api.ApiClient
import com.autofb.app.core.storage.LocalDbHelper
import com.autofb.app.core.storage.SessionManager
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

class FbLoginActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_MODE = "mode" // "login" | "cookies_verify" | "refresh_pages" | "refresh_account"
        const val EXTRA_RAW_COOKIES = "raw_cookies"
        const val EXTRA_ACCOUNT_ID = "account_id"
        const val EXTRA_NOTE = "account_note"
        const val RESULT_SESSION_EXPIRED = 1002

        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        fun isInvalidAccountTitle(raw: String): Boolean {
            val s = raw.trim().lowercase()
            if (s.length < 2) return true
            val blockedExact = listOf(
                "إدارة الملف الشخصي",
                "ادارة الملف الشخصي",
                "الملف الشخصي",
                "manage profile",
                "profile",
                "facebook",
                "فيسبوك",
                "غير مدعوم",
                "unsupported",
                "log in",
                "تسجيل الدخول",
                "مشاركة فكرة",
                "مشاركة فكرة...",
                "مشاركة فكرة…",
                "share a thought",
                "share a thought...",
                "اكتب شيئاً",
                "اكتب شيئا",
                "بم تفكر",
                "what's on your mind",
                "الإشعارات",
                "notifications",
                "القائمة",
                "menu"
            )
            if (blockedExact.any { s == it }) return true
            val blockedSubstrings = listOf(
                "إدارة الملف الشخصي",
                "ادارة الملف الشخصي",
                "manage profile",
                "مشاركة فكرة",
                "share a thought",
                "اكتب شيئ",
                "بم تفكر",
                "غير مدعوم",
                "unsupported"
            )
            return blockedSubstrings.any { s.contains(it) }
        }
    }

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var tvStatus: TextView
    private lateinit var db: LocalDbHelper
    private lateinit var session: SessionManager

    private var mode: String = "login"
    private var incomingCookies: String = ""
    private var targetAccountId: Long = 0L
    private var initialNote: String = ""

    private var stage: String = "auth" // auth -> profile -> pages -> done
    private var capturedUserId: String = ""
    private var capturedCookies: String = ""
    private var capturedName: String = ""
    private val extractedPages = linkedMapOf<String, String>()
    private val mainHandler = Handler(Looper.getMainLooper())

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_fb_login)

        db = LocalDbHelper.getInstance(this)
        session = SessionManager(this)
        webView = findViewById(R.id.webViewFbLogin)
        progressBar = findViewById(R.id.progressFbLogin)
        tvStatus = findViewById(R.id.tvFbLoginStatus)

        mode = intent.getStringExtra(EXTRA_MODE) ?: "login"
        incomingCookies = intent.getStringExtra(EXTRA_RAW_COOKIES) ?: ""
        targetAccountId = intent.getLongExtra(EXTRA_ACCOUNT_ID, 0L)
        initialNote = intent.getStringExtra(EXTRA_NOTE) ?: ""

        setupWebView()
        clearBrowserCookies {
            when (mode) {
                "cookies_verify", "refresh_pages", "refresh_account" -> {
                    val normalized = normalizeCookiesString(incomingCookies)
                    val uid = extractCookieValue(normalized, "c_user")
                    val xs = extractCookieValue(normalized, "xs")
                    if (uid.isEmpty() || xs.isEmpty()) {
                        if (mode == "refresh_account") {
                            finishWithCleanup(RESULT_SESSION_EXPIRED)
                        } else {
                            Toast.makeText(this, "الكوكيز غير صالحة (يجب أن تحتوي c_user و xs)", Toast.LENGTH_LONG).show()
                            finishWithCleanup(Activity.RESULT_CANCELED)
                        }
                        return@clearBrowserCookies
                    }
                    capturedUserId = uid
                    capturedCookies = normalized
                    injectCookiesAndStartExtraction(normalized)
                }
                else -> {
                    stage = "auth"
                    tvStatus.text = "سجّل الدخول بحساب فيسبوك (سيتم إغلاق الجلسة وحفظها خاملة تلقائياً)"
                    webView.loadUrl("https://www.facebook.com/login.php")
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val ws: WebSettings = webView.settings
        ws.javaScriptEnabled = true
        ws.domStorageEnabled = true
        ws.databaseEnabled = true
        ws.useWideViewPort = true
        ws.loadWithOverviewMode = true
        ws.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        ws.userAgentString = DESKTOP_UA

        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.addJavascriptInterface(ExtractorBridge(), "AndroidFbExtractor")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val currentUrl = url ?: ""
                val rawCookie = CookieManager.getInstance().getCookie("https://www.facebook.com")
                    ?: CookieManager.getInstance().getCookie("https://m.facebook.com")
                    ?: ""

                if (stage == "auth") {
                    val uid = extractCookieValue(rawCookie, "c_user")
                    val xs = extractCookieValue(rawCookie, "xs")
                    if (uid.isNotEmpty() && xs.isNotEmpty() && !currentUrl.contains("login.php") && !currentUrl.contains("/login") && !currentUrl.contains("checkpoint")) {
                        capturedUserId = uid
                        capturedCookies = rawCookie
                        stage = "profile"
                        tvStatus.text = "تم التقاط الجلسة.. جاري استخراج الاسم الحقيقي والصفحات المرتبطة..."
                        webView.loadUrl("https://www.facebook.com/me")
                    } else if (currentUrl.contains("checkpoint")) {
                        tvStatus.text = "⚠️ الحساب يتطلب تأكيد أمان (Checkpoint)، أكمل التحقق للمتابعة"
                    }
                    return
                }

                if (stage == "profile") {
                    if (currentUrl.contains("login.php") || currentUrl.contains("/login") || currentUrl.contains("checkpoint")) {
                        if (mode == "refresh_account") {
                            if (targetAccountId > 0L) {
                                db.markAccountNeedsUpdate(targetAccountId, "انتهت صلاحية الجلسة، يرجى إعادة تسجيل الدخول")
                            }
                            Toast.makeText(this@FbLoginActivity, "⚠️ الجلسة منتهية، يرجى إعادة تسجيل الدخول للحساب", Toast.LENGTH_LONG).show()
                            finishWithCleanup(RESULT_SESSION_EXPIRED)
                        } else {
                            Toast.makeText(this@FbLoginActivity, "الجلسة منتهية أو مقيدة، يرجى تحديث الحساب", Toast.LENGTH_LONG).show()
                            finishWithCleanup(Activity.RESULT_CANCELED)
                        }
                        return
                    }
                    if (rawCookie.contains("c_user=") && rawCookie.contains("xs=")) {
                        capturedCookies = rawCookie
                    }
                    mainHandler.postDelayed({
                        webView.evaluateJavascript(
                            """
                            (function() {
                                function isBad(s) {
                                    if (!s) return true;
                                    var low = s.trim().toLowerCase();
                                    if (low.length < 2 || low.length > 65) return true;
                                    var badList = [
                                        'إدارة الملف الشخصي', 'ادارة الملف الشخصي', 'الملف الشخصي',
                                        'manage profile', 'profile', 'facebook', 'فيسبوك',
                                        'غير مدعوم', 'unsupported', 'الإشعارات', 'notifications',
                                        'القائمة', 'menu', 'مشاركة فكرة', 'مشاركة فكرة...',
                                        'share a thought', 'share a thought...', 'اكتب شيئاً',
                                        'اكتب شيئا', 'بم تفكر', 'what\'s on your mind',
                                        'المنشورات', 'posts', 'حول', 'about', 'الأصدقاء', 'friends',
                                        'الصور', 'photos', 'مقاطع الفيديو', 'videos'
                                    ];
                                    for (var k = 0; k < badList.length; k++) {
                                        if (low === badList[k] ||
                                            low.indexOf('إدارة الملف الشخصي') !== -1 ||
                                            low.indexOf('manage profile') !== -1 ||
                                            low.indexOf('مشاركة فكرة') !== -1 ||
                                            low.indexOf('share a thought') !== -1 ||
                                            low.indexOf('اكتب شيئ') !== -1 ||
                                            low.indexOf('بم تفكر') !== -1) {
                                            return true;
                                        }
                                    }
                                    return false;
                                }

                                var best = '';

                                // 1. فحص عنوان الصفحة (document.title)
                                var t = (document.title || '')
                                    .replace(/\|\s*Facebook/gi, '')
                                    .replace(/-\s*Facebook/gi, '')
                                    .replace(/^\(\d+\)\s*/, '')
                                    .trim();
                                if (!isBad(t)) {
                                    best = t;
                                }

                                // 2. فحص وسوم h1 الرئيسية في البروفايل فقط
                                if (!best) {
                                    var hs = Array.from(document.querySelectorAll('[role="main"] h1, h1'));
                                    for (var i = 0; i < hs.length; i++) {
                                        var txt = (hs[i].innerText || '').trim();
                                        if (!isBad(txt)) {
                                            best = txt;
                                            break;
                                        }
                                    }
                                }

                                // 3. فحص بيانات JSON المضمنة لاسم صاحب الحساب الحالي (CurrentUserInitialData)
                                if (!best) {
                                    var html = document.documentElement ? document.documentElement.innerHTML : '';
                                    var m = html.match(/"CurrentUserInitialData"[\s\S]{0,600}?"NAME"\s*:\s*"([^"\\]+)"/) ||
                                            html.match(/"NAME"\s*:\s*"([^"\\]+)"/);
                                    if (m && m[1]) {
                                        var decoded = m[1];
                                        try { decoded = JSON.parse('"' + m[1] + '"'); } catch (e) {}
                                        if (!isBad(decoded)) {
                                            best = decoded.trim();
                                        }
                                    }
                                }

                                AndroidFbExtractor.onProfileExtracted(best || '');
                            })();
                            """.trimIndent(),
                            null
                        )
                    }, 2500)
                    return
                }

                if (stage == "pages") {
                    mainHandler.postDelayed({
                        webView.evaluateJavascript(
                            """
                            (function() {
                                var results = [];
                                var seen = {};
                                var links = document.querySelectorAll('a[href]');
                                for (var i = 0; i < links.length; i++) {
                                    var href = links[i].getAttribute('href') || '';
                                    var text = (links[i].innerText || '').trim();
                                    if (!text || text.length < 2 || text.length > 70) continue;
                                    var m1 = href.match(/pages\/[^\/\?]+\/(\d{6,})/);
                                    var m2 = href.match(/[?&](?:page_id|id|profile_id)=(\d{6,})/);
                                    var pid = m1 ? m1[1] : (m2 ? m2[1] : '');
                                    if (pid && pid !== '${capturedUserId}' && !seen[pid]) {
                                        var lower = text.toLowerCase();
                                        if (lower.indexOf('إنشاء') === -1 && lower.indexOf('create') === -1 &&
                                            lower.indexOf('دعوة') === -1 && lower.indexOf('invite') === -1 &&
                                            lower.indexOf('تبديل') === -1 && lower.indexOf('switch') === -1 &&
                                            lower.indexOf('غير مدعوم') === -1) {
                                            seen[pid] = true;
                                            results.push({id: pid, name: text});
                                        }
                                    }
                                }
                                AndroidFbExtractor.onPagesExtracted(JSON.stringify(results));
                            })();
                            """.trimIndent(),
                            null
                        )
                    }, 2200)
                }
            }
        }
    }

    private fun injectCookiesAndStartExtraction(cookieHeader: String) {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        val parts = cookieHeader.split(";")
        for (p in parts) {
            val trimmed = p.trim()
            if (trimmed.contains("=")) {
                cm.setCookie("https://.facebook.com", "$trimmed; Domain=.facebook.com; Path=/")
                cm.setCookie("https://www.facebook.com", "$trimmed; Domain=.facebook.com; Path=/")
                cm.setCookie("https://m.facebook.com", "$trimmed; Domain=.facebook.com; Path=/")
            }
        }
        cm.flush()
        stage = "profile"
        tvStatus.text = if (mode == "refresh_account") {
            "جاري فحص الجلسة وتحديث الاسم والصفحات تلقائياً..."
        } else {
            "جاري التحقق من الكوكيز واستخراج الاسم الحقيقي والصفحات..."
        }
        webView.loadUrl("https://www.facebook.com/me")
    }

    inner class ExtractorBridge {
        @JavascriptInterface
        fun onProfileExtracted(name: String) {
            mainHandler.post {
                if (stage != "profile") return@post
                val cleanName = if (isInvalidAccountTitle(name)) {
                    "حساب فيسبوك ($capturedUserId)"
                } else {
                    name.trim()
                }
                capturedName = cleanName
                stage = "pages"
                tvStatus.text = "تم التعرف على: $cleanName — جاري استخراج الصفحات المرتبطة..."
                webView.loadUrl("https://www.facebook.com/pages/?category=your_pages")
            }
        }

        @JavascriptInterface
        fun onPagesExtracted(jsonStr: String) {
            mainHandler.post {
                if (stage != "pages") return@post
                stage = "done"
                try {
                    val arr = JSONArray(jsonStr)
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        val pid = obj.optString("id").trim()
                        val pname = obj.optString("name").trim()
                        if (pid.isNotEmpty() && pname.isNotEmpty()) {
                            extractedPages[pid] = pname
                        }
                    }
                } catch (_: Exception) { }

                verifySeatAndSave()
            }
        }
    }

    private fun verifySeatAndSave() {
        val existingAcc = if (targetAccountId > 0L) db.getAccountById(targetAccountId) else db.getAccountByFbId(capturedUserId)
        val finalNote = if (initialNote.isNotEmpty()) initialNote else (existingAcc?.note ?: "")
        val oldValidName = existingAcc?.name?.takeIf { !isInvalidAccountTitle(it) }
        val finalName = if (!isInvalidAccountTitle(capturedName)) {
            capturedName.trim()
        } else {
            oldValidName ?: "حساب فيسبوك ($capturedUserId)"
        }

        val boundIds = session.getBoundFbIds()
        val isAlreadyBound = boundIds.contains(capturedUserId)
        val isSeatsFull = boundIds.size >= session.getMaxAccounts()

        if (isAlreadyBound) {
            executeServerBind(finalName, finalNote, confirmSwap = false)
            return
        }

        if (isSeatsFull) {
            val remSwaps = session.getRemainingSwaps()
            if (remSwaps <= 0) {
                AlertDialog.Builder(this)
                    .setTitle("⛔ نفد رصيد التبديل")
                    .setMessage("مقاعد باقتك ممتلئة (${session.getMaxAccounts()}) ورصيد التبديل لديك (0). لا يمكن إضافة حساب جديد.")
                    .setCancelable(false)
                    .setPositiveButton("إغلاق") { _, _ ->
                        finishWithCleanup(Activity.RESULT_CANCELED)
                    }
                    .show()
                return
            }

            AlertDialog.Builder(this)
                .setTitle("🔄 تأكيد استهلاك رصيد التبديل")
                .setMessage(
                    "الحساب ($finalName) جديد ومقاعد باقتك ممتلئة.\n" +
                    "سيتم خصم (1) من رصيد التبديل المتبقي لديك ($remSwaps من ${session.getTotalSwaps()}).\n\n" +
                    "هل تريد المتابعة؟"
                )
                .setCancelable(false)
                .setPositiveButton("نعم، استبدل الحساب") { _, _ ->
                    executeServerBind(finalName, finalNote, confirmSwap = true)
                }
                .setNegativeButton("إلغاء") { _, _ ->
                    finishWithCleanup(Activity.RESULT_CANCELED)
                }
                .show()
            return
        }

        executeServerBind(finalName, finalNote, confirmSwap = false)
    }

    private fun executeServerBind(finalName: String, finalNote: String, confirmSwap: Boolean) {
        tvStatus.text = "جاري تثبيت المقعد وتحديث البيانات..."
        progressBar.visibility = View.VISIBLE

        lifecycleScope.launch {
            val code = session.getCode()
            val res = ApiClient.bindOrSwapAccount(
                code = code,
                deviceId = session.getDeviceId(),
                fbUserId = capturedUserId,
                fbName = finalName,
                confirmSwap = confirmSwap
            )

            progressBar.visibility = View.GONE
            if (!res.optBoolean("ok", false)) {
                val errMsg = res.optString("error", "رفض السيرفر ربط الحساب.")
                AlertDialog.Builder(this@FbLoginActivity)
                    .setTitle("⛔ تعذر ربط الحساب")
                    .setMessage(errMsg)
                    .setCancelable(false)
                    .setPositiveButton("حسناً") { _, _ ->
                        finishWithCleanup(Activity.RESULT_CANCELED)
                    }
                    .show()
                return@launch
            }

            session.applyServerPayload(code, res)

            val accId = db.upsertAccount(
                fbUserId = capturedUserId,
                name = finalName,
                cookies = capturedCookies,
                note = finalNote
            )
            db.replaceAccountPages(accId, extractedPages.map { it.key to it.value })

            Toast.makeText(
                this@FbLoginActivity,
                "✅ الجلسة نشطة — تم تحديث ($finalName) مع ${extractedPages.size} صفحة",
                Toast.LENGTH_LONG
            ).show()
            finishWithCleanup(Activity.RESULT_OK)
        }
    }

    private fun clearBrowserCookies(onComplete: () -> Unit) {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies {
            cm.flush()
            onComplete()
        }
    }

    private fun finishWithCleanup(resultCode: Int) {
        try {
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.clearHistory()
            webView.clearCache(true)
        } catch (_: Exception) { }
        clearBrowserCookies {
            setResult(resultCode)
            finish()
        }
    }

    private fun normalizeCookiesString(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("[")) {
            return try {
                val arr = JSONArray(trimmed)
                val pairs = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val obj: JSONObject = arr.getJSONObject(i)
                    val k = obj.optString("name").trim()
                    val v = obj.optString("value").trim()
                    if (k.isNotEmpty()) pairs.add("$k=$v")
                }
                pairs.joinToString("; ")
            } catch (_: Exception) {
                trimmed
            }
        }
        return trimmed
    }

    private fun extractCookieValue(cookieHeader: String, key: String): String {
        val parts = cookieHeader.split(";")
        for (p in parts) {
            val kv = p.trim().split("=", limit = 2)
            if (kv.size == 2 && kv[0].trim() == key) {
                return kv[1].trim()
            }
        }
        return ""
    }

    override fun onDestroy() {
        try {
            webView.destroy()
        } catch (_: Exception) { }
        super.onDestroy()
    }
}

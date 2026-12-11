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
import androidx.appcompat.app.AppCompatActivity
import com.autofb.app.R
import com.autofb.app.core.storage.LocalDbHelper
import org.json.JSONArray
import org.json.JSONObject

class FbLoginActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_MODE = "mode" // "login" | "cookies_verify" | "refresh_pages"
        const val EXTRA_RAW_COOKIES = "raw_cookies"
        const val EXTRA_ACCOUNT_ID = "account_id"
        const val EXTRA_NOTE = "account_note"
    }

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var tvStatus: TextView
    private lateinit var db: LocalDbHelper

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
                "cookies_verify", "refresh_pages" -> {
                    val normalized = normalizeCookiesString(incomingCookies)
                    val uid = extractCookieValue(normalized, "c_user")
                    val xs = extractCookieValue(normalized, "xs")
                    if (uid.isEmpty() || xs.isEmpty()) {
                        Toast.makeText(this, "الكوكيز غير صالحة (يجب أن تحتوي c_user و xs)", Toast.LENGTH_LONG).show()
                        finishWithCleanup(Activity.RESULT_CANCELED)
                        return@clearBrowserCookies
                    }
                    capturedUserId = uid
                    capturedCookies = normalized
                    injectCookiesAndStartExtraction(normalized)
                }
                else -> {
                    stage = "auth"
                    tvStatus.text = "سجّل الدخول بحساب فيسبوك (سيتم إغلاق الجلسة وحفظها خاملة تلقائياً)"
                    webView.loadUrl("https://m.facebook.com/login.php")
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val ws: WebSettings = webView.settings
        ws.javaScriptEnabled = true
        ws.domStorageEnabled = true
        ws.userAgentString =
            "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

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
                val rawCookie = CookieManager.getInstance().getCookie("https://m.facebook.com") ?: ""

                if (stage == "auth") {
                    val uid = extractCookieValue(rawCookie, "c_user")
                    val xs = extractCookieValue(rawCookie, "xs")
                    if (uid.isNotEmpty() && xs.isNotEmpty() && !currentUrl.contains("login.php") && !currentUrl.contains("checkpoint")) {
                        capturedUserId = uid
                        capturedCookies = rawCookie
                        stage = "profile"
                        tvStatus.text = "تم التقاط الجلسة.. جاري استخراج الاسم والصفحات المرتبطة..."
                        webView.loadUrl("https://mbasic.facebook.com/me")
                    } else if (currentUrl.contains("checkpoint")) {
                        tvStatus.text = "⚠️ الحساب يتطلب تأكيد أمان (Checkpoint)، أكمل التحقق للمتابعة"
                    }
                    return
                }

                if (stage == "profile") {
                    if (currentUrl.contains("login.php") || currentUrl.contains("checkpoint")) {
                        Toast.makeText(this@FbLoginActivity, "الجلسة منتهية أو مقيدة، يرجى تحديث الحساب", Toast.LENGTH_LONG).show()
                        finishWithCleanup(Activity.RESULT_CANCELED)
                        return
                    }
                    mainHandler.postDelayed({
                        webView.evaluateJavascript(
                            """
                            (function() {
                                var t = document.title || '';
                                t = t.replace('| Facebook', '').replace('- Facebook', '').trim();
                                var h = document.querySelector('strong, h1, h3');
                                var best = (h && h.innerText && h.innerText.trim().length > 1) ? h.innerText.trim() : t;
                                AndroidFbExtractor.onProfileExtracted(best);
                            })();
                            """.trimIndent(),
                            null
                        )
                    }, 900)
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
                                            lower.indexOf('تبديل') === -1 && lower.indexOf('switch') === -1) {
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
                    }, 1200)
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
                cm.setCookie("https://m.facebook.com", "$trimmed; Path=/")
                cm.setCookie("https://mbasic.facebook.com", "$trimmed; Path=/")
            }
        }
        cm.flush()
        stage = "profile"
        tvStatus.text = "جاري التحقق من الكوكيز واستخراج الاسم والصفحات..."
        webView.loadUrl("https://mbasic.facebook.com/me")
    }

    inner class ExtractorBridge {
        @JavascriptInterface
        fun onProfileExtracted(name: String) {
            mainHandler.post {
                if (stage != "profile") return@post
                val cleanName = name.trim().ifEmpty { "حساب فيسبوك ($capturedUserId)" }
                capturedName = cleanName
                stage = "pages"
                tvStatus.text = "تم التعرف على: $cleanName — جاري استخراج الصفحات المرتبطة..."
                webView.loadUrl("https://mbasic.facebook.com/pages/?category=your_pages")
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

                saveAndCloseCold()
            }
        }
    }

    private fun saveAndCloseCold() {
        val existingAcc = if (targetAccountId > 0L) db.getAccountById(targetAccountId) else db.getAccountByFbId(capturedUserId)
        val finalNote = if (initialNote.isNotEmpty()) initialNote else (existingAcc?.note ?: "")
        val finalName = if (capturedName.isNotEmpty() && capturedName != "Facebook") {
            capturedName
        } else {
            existingAcc?.name ?: "حساب ($capturedUserId)"
        }

        val accId = db.upsertAccount(
            fbUserId = capturedUserId,
            name = finalName,
            cookies = capturedCookies,
            note = finalNote
        )
        db.replaceAccountPages(accId, extractedPages.map { it.key to it.value })

        Toast.makeText(
            this,
            "✅ تم حفظ ($finalName) مع ${extractedPages.size} صفحة في وضع خامل",
            Toast.LENGTH_LONG
        ).show()
        finishWithCleanup(Activity.RESULT_OK)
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

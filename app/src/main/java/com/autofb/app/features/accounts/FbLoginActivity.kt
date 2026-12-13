package com.autofb.app

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.*
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject

class FbLoginActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var tvStatus: TextView
    private lateinit var db: LocalDbHelper

    private var savedDone = false
    private var checkingProfile = false
    private var capturedUid = ""
    private var capturedCookies = ""
    private val mainHandler = Handler(Looper.getMainLooper())

    companion object {
        const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 13; SM-G991B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_fb_login)

        db = LocalDbHelper(this)
        webView = findViewById(R.id.webView)
        progressBar = findViewById(R.id.progressBar)
        tvStatus = findViewById(R.id.tvLoginStatus)

        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)
        cm.removeAllCookies {
            cm.flush()
            mainHandler.post { setupWebView() }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            userAgentString = MOBILE_UA
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                progressBar.progress = newProgress
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                if (url.startsWith("intent://") || url.startsWith("fb://")) return true
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (!checkingProfile) {
                    tvStatus.text = "جاري التحميل... سجّل دخولك إلى فيسبوك"
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val currentUrl = url ?: return
                if (savedDone) return

                val cm = CookieManager.getInstance()
                cm.flush()
                val cookieMobile = cm.getCookie("https://m.facebook.com") ?: ""
                val cookieWww = cm.getCookie("https://www.facebook.com") ?: ""
                val merged = mergeCookies(cookieMobile, cookieWww)

                val uid = extractCookieValue(merged, "c_user")
                val xs = extractCookieValue(merged, "xs")

                if (uid.isNotBlank() && xs.isNotBlank()) {
                    capturedUid = uid
                    capturedCookies = merged

                    if (!checkingProfile) {
                        checkingProfile = true
                        tvStatus.text = "✅ تم تسجيل الدخول! جاري جلب اسم الحساب الحقيقي..."
                        mainHandler.postDelayed({
                            if (!savedDone) {
                                webView.loadUrl("https://m.facebook.com/profile.php")
                            }
                        }, 1000)
                        // مهلة أمان قصوى 12 ثانية حتى لا يتوقف الحفظ أبداً
                        mainHandler.postDelayed({
                            if (!savedDone) {
                                finalizeAccountSave("حساب فيسبوك ($capturedUid)")
                            }
                        }, 12000)
                    } else if (currentUrl.contains("profile.php") || currentUrl.contains("facebook.com")) {
                        mainHandler.postDelayed({
                            extractRealNameFromPage(0)
                        }, 1800)
                    }
                }
            }
        }

        webView.loadUrl("https://m.facebook.com/login.php")
    }

    private fun extractRealNameFromPage(attempt: Int) {
        if (savedDone) return
        val js = """
            (function() {
                var bad = ['facebook','فيسبوك','تسجيل الدخول','log in','home','الصفحة الرئيسية','notifications','الإشعارات','menu','القائمة','profile','الملف الشخصي','error','خطأ','search','بحث'];
                function isValid(t) {
                    if (!t) return false;
                    t = t.replace(/\s+/g, ' ').trim();
                    if (t.length < 2 || t.length > 65) return false;
                    var low = t.toLowerCase();
                    for (var i = 0; i < bad.length; i++) {
                        if (low === bad[i] || low.indexOf('facebook') !== -1 || low.indexOf('فيسبوك') !== -1) return false;
                    }
                    if (/^\d+$/.test(t)) return false;
                    return true;
                }

                // 1) عنوان الصفحة في m.facebook.com/profile.php يكون اسم المستخدم مباشرة
                var docTitle = (document.title || '').split('|')[0].split('-')[0].trim();
                if (isValid(docTitle)) return docTitle;

                // 2) وسم العنوان الرئيسي h1 / h2 / h3 / strong داخل الصفحة
                var headers = document.querySelectorAll('h1, h2, h3, strong, [role="heading"]');
                for (var j = 0; j < headers.length; j++) {
                    var txt = (headers[j].innerText || '').trim();
                    if (isValid(txt)) return txt;
                }

                // 3) وسم og:title
                var og = document.querySelector('meta[property="og:title"]');
                if (og) {
                    var ogVal = (og.getAttribute('content') || '').split('|')[0].trim();
                    if (isValid(ogVal)) return ogVal;
                }
                return '';
            })();
        """.trimIndent()

        webView.evaluateJavascript(js) { raw ->
            if (savedDone) return@evaluateJavascript
            val cleaned = raw?.trim()?.removeSurrounding("\"")?.replace("\\u003C", "<")?.trim() ?: ""
            if (cleaned.isNotBlank() && cleaned != "null") {
                finalizeAccountSave(cleaned)
            } else if (attempt < 3) {
                mainHandler.postDelayed({ extractRealNameFromPage(attempt + 1) }, 1500)
            } else {
                finalizeAccountSave("حساب فيسبوك ($capturedUid)")
            }
        }
    }

    private fun finalizeAccountSave(realName: String) {
        if (savedDone) return
        savedDone = true
        mainHandler.removeCallbacksAndMessages(null)

        val finalName = if (realName.isBlank()) "حساب فيسبوك ($capturedUid)" else realName
        db.upsertAccount(
            uid = capturedUid,
            name = finalName,
            cookies = capturedCookies,
            userAgent = MOBILE_UA
        )

        // تحديث الاسم القديم داخل أي حملة محفوظة في الطابور إذا كان مسجلاً برقم فقط
        updateCampaignQueueAccountName(capturedUid, finalName)

        tvStatus.text = "✅ تم حفظ الحساب: $finalName"
        Toast.makeText(this, "تم حفظ الحساب بنجاح: $finalName", Toast.LENGTH_LONG).show()
        mainHandler.postDelayed({ finish() }, 900)
    }

    private fun updateCampaignQueueAccountName(uid: String, newName: String) {
        try {
            val campaigns = db.getAllCampaigns()
            for (c in campaigns) {
                val extra = JSONObject(c.extraJson)
                val queue = extra.optJSONArray("queue") ?: continue
                var changed = false
                for (i in 0 until queue.length()) {
                    val item = queue.optJSONObject(i) ?: continue
                    if (item.optString("account_uid") == uid) {
                        item.put("account_name", newName)
                        val isPage = item.optBoolean("is_page", false)
                        if (!isPage) {
                            item.put("identity_label", "الحساب الشخصي ($newName)")
                        }
                        changed = true
                    }
                }
                if (changed) {
                    db.updateCampaignProgress(
                        id = c.id,
                        status = c.status,
                        sentCount = c.sentCount,
                        failedCount = c.failedCount,
                        extraJson = extra.toString()
                    )
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun mergeCookies(c1: String, c2: String): String {
        val map = LinkedHashMap<String, String>()
        listOf(c1, c2).forEach { raw ->
            raw.split(";").forEach { part ->
                val p = part.trim()
                val idx = p.indexOf('=')
                if (idx > 0) {
                    val k = p.substring(0, idx).trim()
                    val v = p.substring(idx + 1).trim()
                    if (k.isNotBlank() && v.isNotBlank()) map[k] = v
                }
            }
        }
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun extractCookieValue(cookies: String, key: String): String {
        cookies.split(";").forEach { part ->
            val p = part.trim()
            if (p.startsWith("$key=")) return p.substringAfter("=").trim()
        }
        return ""
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}

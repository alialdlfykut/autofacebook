package com.autofb.app

import android.annotation.SuppressLint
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

class FbBrowserActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var db: LocalDbHelper
    private val mainHandler = Handler(Looper.getMainLooper())

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_fb_browser)

        db = LocalDbHelper(this)
        val accountId = intent.getIntExtra("account_id", -1)
        val targetUrl = intent.getStringExtra("target_url") ?: "https://m.facebook.com/"

        val account = db.getAllAccounts().find { it.id == accountId }
        if (account == null) {
            Toast.makeText(this, "الحساب غير موجود", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        findViewById<TextView>(R.id.tvBrowserTitle).text = "تصفح: ${account.name}"
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.btnRefresh).setOnClickListener { webView.reload() }

        progressBar = findViewById(R.id.progressBar)
        webView = findViewById(R.id.webView)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            userAgentString = FbLoginActivity.MOBILE_UA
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
                val u = request?.url?.toString() ?: return false
                if (u.startsWith("intent://") || u.startsWith("fb://")) return true
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val cm = CookieManager.getInstance()
                cm.flush()
                val latestCookies = cm.getCookie("https://m.facebook.com") ?: ""
                if (latestCookies.contains("c_user=") && latestCookies.contains("xs=")) {
                    db.upsertAccount(
                        uid = account.uid,
                        name = account.name,
                        cookies = latestCookies,
                        userAgent = FbLoginActivity.MOBILE_UA
                    )
                }
            }
        }

        injectCookiesAndLoad(account.cookies, normalizeMobileUrl(targetUrl))
    }

    private fun normalizeMobileUrl(raw: String): String {
        return raw.replace("https://www.facebook.com", "https://m.facebook.com")
            .replace("http://www.facebook.com", "https://m.facebook.com")
            .replace("https://web.facebook.com", "https://m.facebook.com")
    }

    private fun injectCookiesAndLoad(rawCookies: String, urlToLoad: String) {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)

        cm.removeAllCookies {
            val hosts = listOf(
                "https://m.facebook.com",
                "https://www.facebook.com",
                "https://facebook.com"
            )
            rawCookies.split(";").forEach { part ->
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
            if (!check.contains("c_user=")) {
                Toast.makeText(this, "⚠️ الجلسة منتهية، يرجى إعادة تسجيل دخول الحساب", Toast.LENGTH_LONG).show()
            }

            mainHandler.postDelayed({
                webView.loadUrl(urlToLoad)
            }, 350)
        }
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }
}

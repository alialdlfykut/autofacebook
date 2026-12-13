package com.autofb.app.features.accounts

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.autofb.app.R
import com.autofb.app.core.storage.LocalDbHelper
import com.google.android.material.button.MaterialButton

class FbBrowserActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            filePathCallback?.onReceiveValue(uris?.toTypedArray() ?: emptyArray())
            filePathCallback = null
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val db = LocalDbHelper(this)
        val accountId = intent.getLongExtra("account_id", -1L)
        val startUrl = intent.getStringExtra("target_url") ?: "https://www.facebook.com/"
        val account = if (accountId != -1L) db.getAccountById(accountId) else db.getAllAccounts().firstOrNull()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(context, R.color.bg_screen))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(24, 16, 24, 16)
            setBackgroundColor(ContextCompat.getColor(context, R.color.card_bg))
        }

        val tvTitle = TextView(this).apply {
            text = "🌐 ${account?.name ?: "متصفح فيسبوك"}"
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val btnRefresh = MaterialButton(this).apply {
            text = "🔄"
            setOnClickListener { webView.reload() }
        }

        val btnClose = MaterialButton(this).apply {
            text = "✖ إغلاق"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = 12 }
            setOnClickListener { finish() }
        }

        topBar.addView(tvTitle)
        topBar.addView(btnRefresh)
        topBar.addView(btnClose)
        root.addView(topBar)

        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 8)
        }
        root.addView(progressBar)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.removeAllCookies(null)
        cm.flush()

        if (account != null && account.cookies.isNotBlank()) {
            account.cookies.split(";").forEach { rawCookie ->
                val pair = rawCookie.trim()
                if (pair.contains("=")) {
                    cm.setCookie("https://www.facebook.com", "$pair; Domain=.facebook.com; Path=/")
                    cm.setCookie("https://m.facebook.com", "$pair; Domain=.facebook.com; Path=/")
                }
            }
            cm.flush()
        }

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = false
                allowContentAccess = true
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                userAgentString =
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressBar.progress = newProgress
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    this@FbBrowserActivity.filePathCallback?.onReceiveValue(null)
                    this@FbBrowserActivity.filePathCallback = filePathCallback
                    return try {
                        fileChooserLauncher.launch(arrayOf("*/*"))
                        true
                    } catch (_: Exception) {
                        this@FbBrowserActivity.filePathCallback = null
                        false
                    }
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val url = request?.url?.toString() ?: return false
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        view?.loadUrl(url)
                        return true
                    }
                    return true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (account != null) {
                        val latestCookies = CookieManager.getInstance().getCookie("https://www.facebook.com")
                        if (!latestCookies.isNullOrBlank() && latestCookies.contains("c_user=")) {
                            db.upsertAccount(account.fbUserId, account.name, latestCookies, account.note)
                        }
                    }
                }
            }
        }

        cm.setAcceptThirdPartyCookies(webView, true)
        root.addView(webView)
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })

        if (account == null) {
            Toast.makeText(this, "تنبيه: لا يوجد حساب محفوظ، سيتم فتح الصفحة العامة.", Toast.LENGTH_SHORT).show()
        }
        webView.loadUrl(startUrl)
    }

    override fun onDestroy() {
        webView.stopLoading()
        webView.destroy()
        super.onDestroy()
    }
}

package com.autofb.app.features.accounts

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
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

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val db = LocalDbHelper.getInstance(this)
        val accountId = intent.getLongExtra("account_id", -1L)
        val startUrl = intent.getStringExtra("target_url") ?: "https://m.facebook.com/"
        val account = if (accountId != -1L) db.getAccountById(accountId) else db.getAllAccounts().firstOrNull()

        val initialShownName = if (account == null || FbLoginActivity.isInvalidAccountTitle(account.name)) {
            account?.let { "حساب فيسبوك (${it.fbUserId})" } ?: "متصفح فيسبوك"
        } else {
            account.name
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(context, R.color.bg_screen))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setBackgroundColor(ContextCompat.getColor(context, R.color.card_bg))
        }

        val tvTitle = TextView(this).apply {
            text = "🌐 $initialShownName"
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }

        val btnRefresh = MaterialButton(this).apply {
            text = "🔄 تحديث"
            textSize = 12f
            isAllCaps = false
            cornerRadius = dp(12)
            insetTop = 0
            insetBottom = 0
            minHeight = dp(38)
            minimumHeight = dp(38)
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#0284C7"))
            setTextColor(Color.WHITE)
            setOnClickListener { webView.reload() }
        }

        val btnClose = MaterialButton(this).apply {
            text = "✖ إغلاق"
            textSize = 12f
            isAllCaps = false
            cornerRadius = dp(12)
            insetTop = 0
            insetBottom = 0
            minHeight = dp(38)
            minimumHeight = dp(38)
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#DC2626"))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(38)
            ).apply { marginStart = dp(8) }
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
                allowFileAccess = true
                allowContentAccess = true
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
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
                        val latestCookies = CookieManager.getInstance().getCookie("https://m.facebook.com")
                            ?: CookieManager.getInstance().getCookie("https://www.facebook.com")
                        val safeName = if (FbLoginActivity.isInvalidAccountTitle(account.name)) {
                            "حساب فيسبوك (${account.fbUserId})"
                        } else {
                            account.name
                        }
                        if (!latestCookies.isNullOrBlank() && latestCookies.contains("c_user=")) {
                            db.upsertAccount(account.fbUserId, safeName, latestCookies)
                        }
                        if (FbLoginActivity.isInvalidAccountTitle(account.name)) {
                            val pageTitle = (view?.title ?: "")
                                .replace("| Facebook", "", ignoreCase = true)
                                .replace("- Facebook", "", ignoreCase = true)
                                .trim()
                            if (!FbLoginActivity.isInvalidAccountTitle(pageTitle)) {
                                db.upsertAccount(account.fbUserId, pageTitle, latestCookies ?: account.cookies)
                                tvTitle.text = "🌐 $pageTitle"
                            }
                        }
                    }
                }
            }
        }

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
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

        // انتظار اكتمال المسح تماماً قبل حقن كوكيز الحساب ثم فتح الرابط
        cm.removeAllCookies {
            if (account != null && account.cookies.isNotBlank()) {
                account.cookies.split(";").forEach { rawCookie ->
                    val pair = rawCookie.trim()
                    if (pair.contains("=")) {
                        cm.setCookie("https://.facebook.com", "$pair; Domain=.facebook.com; Path=/")
                        cm.setCookie("https://www.facebook.com", "$pair; Domain=.facebook.com; Path=/")
                        cm.setCookie("https://m.facebook.com", "$pair; Domain=.facebook.com; Path=/")
                    }
                }
            } else {
                Toast.makeText(this, "تنبيه: لا يوجد حساب محفوظ، سيتم فتح الصفحة العامة.", Toast.LENGTH_SHORT).show()
            }
            cm.flush()
            webView.postDelayed({
                webView.loadUrl(startUrl)
            }, 350L)
        }
    }

    override fun onDestroy() {
        webView.stopLoading()
        webView.destroy()
        super.onDestroy()
    }
}

package com.autofb.app.features.accounts

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.autofb.app.R
import com.autofb.app.core.storage.LocalDbHelper

class FbLoginActivity : AppCompatActivity() {

    private var saved = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_fb_login)

        val db = LocalDbHelper(this)
        val webView = findViewById<WebView>(R.id.webViewLogin)

        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)
        cm.flush()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            userAgentString = "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (saved) return

                val cookies = cm.getCookie("https://m.facebook.com") ?: ""
                if (cookies.contains("c_user=") && cookies.contains("xs=")) {
                    val uid = cookies.split(";")
                        .map { it.trim() }
                        .firstOrNull { it.startsWith("c_user=") }
                        ?.substringAfter("c_user=")
                        .orEmpty()

                    if (uid.isNotEmpty() && url != null && !url.contains("checkpoint") && !url.contains("login")) {
                        saved = true
                        val title = (view?.title ?: "")
                            .replace("Facebook", "", ignoreCase = true)
                            .replace("فيسبوك", "")
                            .replace("|", "")
                            .trim()
                        val fbName = if (title.length >= 2) title else "حساب $uid"

                        db.upsertAccount(uid, fbName, cookies)
                        Toast.makeText(this@FbLoginActivity, "✅ تم حفظ الحساب بنجاح: $fbName", Toast.LENGTH_LONG).show()
                        finish()
                    }
                }
            }
        }

        webView.loadUrl("https://m.facebook.com/login.php")
    }
}

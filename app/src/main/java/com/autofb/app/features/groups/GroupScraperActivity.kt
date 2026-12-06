package com.autofb.app.features.groups

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.autofb.app.R
import com.autofb.app.core.storage.LocalDbHelper
import org.json.JSONArray

class GroupScraperActivity : AppCompatActivity() {

    private var scraped = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_fb_login)

        val accId = intent.getLongExtra("account_id", -1L)
        val db = LocalDbHelper(this)
        val acc = db.getAccountById(accId)
        if (acc == null) {
            Toast.makeText(this, "الحساب غير موجود.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        findViewById<TextView>(R.id.tvLoginHint).text = "⏳ جاري فتح صفحة كروبات (${acc.fbName}) وسحبها تلقائياً..."
        val webView = findViewById<WebView>(R.id.webViewLogin)

        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)
        cm.flush()
        cm.setAcceptCookie(true)
        acc.cookies.split(";").forEach { part ->
            val trimmed = part.trim()
            if (trimmed.isNotEmpty()) cm.setCookie("https://m.facebook.com", trimmed)
        }
        cm.flush()

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            userAgentString = "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (scraped || view == null) return
                scraped = true

                Handler(Looper.getMainLooper()).postDelayed({
                    val js = """
                        (function() {
                            var out = [];
                            var seen = {};
                            var links = document.querySelectorAll("a[href*='/groups/']");
                            for (var i = 0; i < links.length; i++) {
                                var href = links[i].getAttribute('href') || '';
                                var txt = (links[i].innerText || '').trim().split('\n')[0];
                                if (href.indexOf('/groups/') !== -1 && txt.length >= 2 && !seen[href]) {
                                    seen[href] = true;
                                    out.push({url: href, name: txt});
                                }
                            }
                            return JSON.stringify(out);
                        })();
                    """.trimIndent()

                    view.evaluateJavascript(js) { rawResult ->
                        try {
                            val cleanJson = rawResult.trim().removeSurrounding("\"")
                                .replace("\\\"", "\"")
                                .replace("\\\\", "\\")
                            val arr = JSONArray(cleanJson)
                            var added = 0
                            for (i in 0 until arr.length()) {
                                val obj = arr.getJSONObject(i)
                                var u = obj.optString("url")
                                if (u.startsWith("/")) u = "https://m.facebook.com$u"
                                val n = obj.optString("name")
                                if (db.addGroup(acc.id, u, n, "account")) added++
                            }
                            Toast.makeText(this@GroupScraperActivity, "✅ تم سحب وحفظ $added كروب جديد!", Toast.LENGTH_LONG).show()
                        } catch (e: Exception) {
                            Toast.makeText(this@GroupScraperActivity, "تعذر قراءة الكروبات، تأكد من تسجيل الدخول.", Toast.LENGTH_LONG).show()
                        }
                        finish()
                    }
                }, 3500)
            }
        }

        webView.loadUrl("https://m.facebook.com/groups/?seemore")
    }
}

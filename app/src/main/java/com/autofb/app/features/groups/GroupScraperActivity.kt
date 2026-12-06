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
import com.google.android.material.button.MaterialButton
import org.json.JSONArray

class GroupScraperActivity : AppCompatActivity() {

    private lateinit var db: LocalDbHelper
    private lateinit var webView: WebView
    private lateinit var tvStatus: TextView
    private lateinit var tvCount: TextView

    private val handler = Handler(Looper.getMainLooper())
    private val collectedGroups = linkedMapOf<String, String>() // cleanUrl -> cleanName
    private var accountId: Long = -1L
    private var isScraping = false
    private var finished = false
    private var noNewCount = 0

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_group_scraper)

        db = LocalDbHelper(this)
        accountId = intent.getLongExtra("account_id", -1L)
        val acc = db.getAccountById(accountId)
        if (acc == null) {
            Toast.makeText(this, "الحساب غير موجود.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        tvStatus = findViewById(R.id.tvScraperStatus)
        tvCount = findViewById(R.id.tvFoundCount)
        webView = findViewById(R.id.webViewScraper)

        findViewById<MaterialButton>(R.id.btnFinishScrape).setOnClickListener {
            saveAndExit()
        }

        tvStatus.text = "⏳ جاري فتح كروبات (${acc.fbName}) والتمرير تلقائياً للأسفل..."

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
                if (finished || isScraping) return
                val u = url.orEmpty().lowercase()
                if (u.contains("login") || u.contains("checkpoint")) {
                    tvStatus.text = "⚠️ الجلسة منتهية أو تطلب تحققاً أمنياً!"
                    return
                }
                isScraping = true
                handler.postDelayed({ runScrollAndExtractStep() }, 3500L)
            }
        }

        webView.loadUrl("https://m.facebook.com/groups/joins/")
    }

    private fun runScrollAndExtractStep() {
        if (finished) return

        val jsExtractAndScroll = """
            (function() {
                var badParts = ['joins', 'feed', 'discover', 'create', 'search', 'notifications', 'category', 'posts', 'permalink', 'members', 'events', 'files', 'media'];
                var noisePatterns = [
                    /^آخر نشاط/i, /^نشط/i, /^منذ /i, /^قبل /i, /منشور جديد/i, /منشورات جديدة/i,
                    /^Last active/i, /^Active /i, /new post/i, /member/i, /^Visited/i, /^تمت الزيارة/i,
                    /^مجموعة عامة/i, /^مجموعة خاصة/i, /^Public group/i, /^Private group/i
                ];
                var out = [];
                var links = document.querySelectorAll("a[href*='/groups/']");
                for (var i = 0; i < links.length; i++) {
                    var href = links[i].getAttribute('href') || '';
                    var m = href.match(/\/groups\/([^\/\?&#]+)/);
                    if (!m || !m[1]) continue;
                    var slug = m[1].toLowerCase();
                    if (badParts.indexOf(slug) !== -1) continue;
                    if (href.indexOf('/permalink/') !== -1 || href.indexOf('/posts/') !== -1) continue;

                    var rawText = (links[i].innerText || links[i].getAttribute('aria-label') || '').trim();
                    if (!rawText) continue;
                    var lines = rawText.split('\n').map(function(s){ return s.trim(); }).filter(function(s){ return s.length >= 2; });
                    var cleanName = '';
                    for (var j = 0; j < lines.length; j++) {
                        var line = lines[j];
                        var isNoise = false;
                        for (var k = 0; k < noisePatterns.length; k++) {
                            if (noisePatterns[k].test(line)) { isNoise = true; break; }
                        }
                        if (!isNoise && line !== 'عرض الكل' && line !== 'See all' && line !== 'انضمام' && line !== 'Join') {
                            cleanName = line;
                            break;
                        }
                    }
                    if (cleanName.length >= 2) {
                        out.push({url: 'https://m.facebook.com/groups/' + m[1], name: cleanName});
                    }
                }
                window.scrollBy(0, 1200);
                return JSON.stringify(out);
            })();
        """.trimIndent()

        webView.evaluateJavascript(jsExtractAndScroll) { rawResult ->
            if (finished) return@evaluateJavascript
            val beforeSize = collectedGroups.size
            try {
                val cleanJson = rawResult.trim().removeSurrounding("\"")
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\")
                val arr = JSONArray(cleanJson)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val u = LocalDbHelper.normalizeGroupUrl(obj.optString("url")) ?: continue
                    val n = obj.optString("name").trim()
                    if (n.length >= 2 && !collectedGroups.containsKey(u)) {
                        collectedGroups[u] = n
                    }
                }
            } catch (_: Exception) {
            }

            val afterSize = collectedGroups.size
            tvCount.text = "الكروبات المكتشفة: $afterSize"

            if (afterSize == beforeSize) {
                noNewCount++
            } else {
                noNewCount = 0
            }

            if (noNewCount >= 4) {
                tvStatus.text = "✅ تم الوصول لنهاية القائمة، جاري الحفظ..."
                saveAndExit()
            } else {
                tvStatus.text = "🔄 جاري التمرير التلقائي وسحب الكروبات... ($afterSize كروب)"
                handler.postDelayed({ runScrollAndExtractStep() }, 2200L)
            }
        }
    }

    private fun saveAndExit() {
        if (finished) return
        finished = true
        handler.removeCallbacksAndMessages(null)
        var added = 0
        for ((url, name) in collectedGroups) {
            if (db.addGroup(accountId, url, name, "account")) added++
        }
        Toast.makeText(
            this,
            "✅ تم حفظ $added كروب جديد (إجمالي المكتشف: ${collectedGroups.size})",
            Toast.LENGTH_LONG
        ).show()
        finish()
    }

    override fun onDestroy() {
        finished = true
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}

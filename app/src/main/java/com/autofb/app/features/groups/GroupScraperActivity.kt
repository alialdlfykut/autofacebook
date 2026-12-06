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
    private val collectedGroups = linkedMapOf<String, String>()
    private var accountId: Long = -1L
    private var isScraping = false
    private var finished = false
    private var noNewCount = 0
    private var navTried = false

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

        findViewById<MaterialButton>(R.id.btnStartScroll).setOnClickListener {
            noNewCount = 0
            isScraping = true
            tvStatus.text = "🔄 جاري التمرير التلقائي وسحب الكروبات..."
            handler.removeCallbacksAndMessages(null)
            runScrollAndExtractStep()
        }

        findViewById<MaterialButton>(R.id.btnFinishScrape).setOnClickListener {
            saveAndExit()
        }

        tvStatus.text = "⏳ جاري فتح مجموعات (${acc.fbName})..."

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
                if (finished) return
                val u = url.orEmpty().lowercase()
                if (u.contains("login") || u.contains("checkpoint")) {
                    tvStatus.text = "⚠️ الجلسة منتهية أو تطلب تحققاً أمنياً!"
                    return
                }
                if (!navTried) {
                    navTried = true
                    handler.postDelayed({ tryNavigateToYourGroups() }, 3000L)
                }
            }
        }

        // فتح تبويب المجموعات مباشرة
        webView.loadUrl("https://m.facebook.com/groups/?view=group")
    }

    private fun tryNavigateToYourGroups() {
        if (finished) return
        val jsNav = """
            (function() {
                var all = document.querySelectorAll("a, div[role='tab'], div[role='button'], span");
                // 1) إذا كنا بالرئيسية نضغط تبويب المجموعات
                if (window.location.href.indexOf('/groups') === -1) {
                    for (var i = 0; i < all.length; i++) {
                        var lbl = (all[i].getAttribute('aria-label') || all[i].innerText || '').trim();
                        var href = all[i].getAttribute('href') || '';
                        if (href.indexOf('/groups') !== -1 || lbl === 'المجموعات' || lbl === 'Groups') {
                            all[i].click();
                            return 'CLICKED_GROUPS_TAB';
                        }
                    }
                }
                // 2) داخل المجموعات نضغط تبويب مجموعاتك
                for (var j = 0; j < all.length; j++) {
                    var t = (all[j].innerText || all[j].getAttribute('aria-label') || '').trim();
                    if (t === 'مجموعاتك' || t === 'Your groups' || t === 'المجموعات التي انضممت إليها') {
                        all[j].click();
                        return 'CLICKED_YOUR_GROUPS';
                    }
                }
                return 'READY';
            })();
        """.trimIndent()

        webView.evaluateJavascript(jsNav) { res ->
            if (finished) return@evaluateJavascript
            if (res.contains("CLICKED_GROUPS_TAB")) {
                tvStatus.text = "⏳ تم فتح تبويب المجموعات، جاري فتح (مجموعاتك)..."
                handler.postDelayed({ tryNavigateToYourGroups() }, 3000L)
            } else if (res.contains("CLICKED_YOUR_GROUPS")) {
                tvStatus.text = "🔄 تم فتح (مجموعاتك)، جاري بدء السحب التلقائي..."
                isScraping = true
                handler.postDelayed({ runScrollAndExtractStep() }, 3000L)
            } else {
                tvStatus.text = "🔄 جاري فحص الكروبات... (أو افتح مجموعاتك واضغط ▶️ سحب)"
                isScraping = true
                handler.postDelayed({ runScrollAndExtractStep() }, 2000L)
            }
        }
    }

    private fun runScrollAndExtractStep() {
        if (finished || !isScraping) return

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
                        if (!isNoise && line !== 'عرض الكل' && line !== 'See all' && line !== 'انضمام' && line !== 'Join' && line !== 'مجموعاتك' && line !== 'Your groups') {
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
            tvCount.text = "المكتشف: $afterSize"

            if (afterSize == beforeSize) {
                noNewCount++
            } else {
                noNewCount = 0
            }

            if (noNewCount >= 4) {
                if (afterSize > 0) {
                    tvStatus.text = "✅ انتهت القائمة، جاري حفظ $afterSize كروب..."
                    saveAndExit()
                } else {
                    // لا تغلق الشاشة عند 0 مجموعة — اترك المستخدم يفتح تبويب مجموعاتك ويضغط سحب
                    isScraping = false
                    tvStatus.text = "👆 افتح تبويب (مجموعاتك) في الصفحة ثم اضغط (▶️ سحب)"
                }
            } else {
                tvStatus.text = "🔄 جاري التمرير التلقائي وسحب الكروبات... ($afterSize)"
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

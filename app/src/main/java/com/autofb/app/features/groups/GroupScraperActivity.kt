package com.autofb.app.features.groups

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebSettings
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
    private lateinit var btnStartScroll: MaterialButton

    private val handler = Handler(Looper.getMainLooper())
    private val collectedGroups = linkedMapOf<String, Pair<String, String>>() // slug -> (cleanUrl, originalName)
    private var accountId: Long = -1L
    private var accountCategory: String = "كروبات الحساب"
    private var isScraping = false
    private var finished = false
    private var noNewCount = 0
    private var autoStarted = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_group_scraper)

        db = LocalDbHelper.getInstance(this)
        accountId = intent.getLongExtra("account_id", -1L)

        // إذا لم يُمرّر account_id أو كان غير موجود، نستخدم أول حساب متاح تلقائياً
        val acc = (if (accountId > 0L) db.getAccountById(accountId) else null)
            ?: db.getAllAccounts().firstOrNull()

        if (acc == null) {
            Toast.makeText(this, "⚠️ لا توجد حسابات محفوظة في التطبيق. أضف حساباً أولاً.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        accountId = acc.id
        accountCategory = acc.name

        tvStatus = findViewById(R.id.tvScraperStatus)
        tvCount = findViewById(R.id.tvFoundCount)
        webView = findViewById(R.id.webViewScraper)
        btnStartScroll = findViewById(R.id.btnStartScroll)

        btnStartScroll.setOnClickListener {
            if (isScraping) {
                isScraping = false
                handler.removeCallbacksAndMessages(null)
                btnStartScroll.text = "▶️ سحب"
                tvStatus.text = "⏸ تم إيقاف التمرير (${collectedGroups.size} كروب). اضغط (✅ تم الانتهاء) للحفظ."
            } else {
                startAutoScroll()
            }
        }

        findViewById<MaterialButton>(R.id.btnFinishScrape).setOnClickListener {
            saveAndExit()
        }

        tvStatus.text = "⏳ جاري فتح قائمة مجموعات (${acc.name})..."

        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)
        cm.flush()
        cm.setAcceptCookie(true)
        acc.cookies.split(";").forEach { part ->
            val trimmed = part.trim()
            if (trimmed.contains("=")) {
                cm.setCookie("https://.facebook.com", "$trimmed; Domain=.facebook.com; Path=/")
                cm.setCookie("https://www.facebook.com", "$trimmed; Domain=.facebook.com; Path=/")
                cm.setCookie("https://m.facebook.com", "$trimmed; Domain=.facebook.com; Path=/")
            }
        }
        cm.flush()

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            userAgentString =
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        }
        cm.setAcceptThirdPartyCookies(webView, true)

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (finished) return
                val u = url.orEmpty().lowercase()
                if (u.contains("login.php") || u.contains("/login") || u.contains("checkpoint")) {
                    tvStatus.text = "⚠️ الجلسة منتهية أو تطلب تحققاً أمنياً! حدّث الحساب من قسم الحسابات."
                    return
                }
                if (!autoStarted) {
                    autoStarted = true
                    tvStatus.text = "⏳ تم تحميل الصفحة، جاري بدء السحب التلقائي..."
                    handler.postDelayed({ startAutoScroll() }, 3500L)
                }
            }
        }

        webView.loadUrl("https://www.facebook.com/groups/joins/?nav_source=tab")
    }

    private fun startAutoScroll() {
        if (finished) return
        noNewCount = 0
        isScraping = true
        btnStartScroll.text = "⏸ إيقاف"
        tvStatus.text = "🔄 جاري التمرير التلقائي وسحب الكروبات..."
        handler.removeCallbacksAndMessages(null)
        runScrollAndExtractStep()
    }

    private fun extractSlugAndUrl(rawUrl: String): Pair<String, String>? {
        val regex = Regex("""/groups/([^/?&#\s]+)""", RegexOption.IGNORE_CASE)
        val slug = regex.find(rawUrl)?.groupValues?.getOrNull(1)?.trim() ?: return null
        val bad = setOf(
            "joins", "feed", "discover", "create", "search", "notifications",
            "category", "posts", "permalink", "members", "events", "files", "media"
        )
        if (slug.lowercase() in bad) return null
        return slug to "https://www.facebook.com/groups/$slug/"
    }

    private fun runScrollAndExtractStep() {
        if (finished || !isScraping) return

        val jsExtractAndScroll = """
            (function() {
                var badSlugs = [
                    'joins', 'feed', 'discover', 'create', 'search', 'notifications',
                    'category', 'posts', 'permalink', 'members', 'events', 'files', 'media'
                ];
                var exactBadNames = [
                    'عرض المجموعة', 'view group', 'عرض الكل', 'see all',
                    'انضمام', 'join', 'مجموعاتك', 'your groups',
                    'المجموعات', 'groups', 'اكتشف', 'discover', 'إنشاء مجموعة جديدة',
                    'create new group', 'آخر الأخبار', 'your feed'
                ];
                var noisePatterns = [
                    /^آخر نشاط/i, /^نشط/i, /^منذ /i, /^قبل /i, /منشور جديد/i, /منشورات جديدة/i,
                    /^last active/i, /^active /i, /new post/i, /member/i, /^visited/i, /^تمت الزيارة/i,
                    /^مجموعة عامة/i, /^مجموعة خاصة/i, /^public group/i, /^private group/i,
                    /^\d+\s*\+?$/
                ];

                var out = [];
                var seen = {};
                var links = document.querySelectorAll("a[href*='/groups/']");
                for (var i = 0; i < links.length; i++) {
                    var href = links[i].getAttribute('href') || '';
                    var m = href.match(/\/groups\/([^\/\?&#]+)/);
                    if (!m || !m[1]) continue;
                    var slug = m[1];
                    var slugLower = slug.toLowerCase();
                    if (badSlugs.indexOf(slugLower) !== -1) continue;
                    if (href.indexOf('/permalink/') !== -1 || href.indexOf('/posts/') !== -1 || href.indexOf('/user/') !== -1) continue;

                    var rawText = (links[i].innerText || links[i].getAttribute('aria-label') || '').trim();
                    if (!rawText) continue;

                    var lines = rawText.split('\n')
                        .map(function(s){ return s.trim(); })
                        .filter(function(s){ return s.length >= 2; });

                    var cleanName = '';
                    for (var j = 0; j < lines.length; j++) {
                        var line = lines[j];
                        var lowerLine = line.toLowerCase();
                        if (exactBadNames.indexOf(lowerLine) !== -1) continue;
                        var isNoise = false;
                        for (var k = 0; k < noisePatterns.length; k++) {
                            if (noisePatterns[k].test(line)) { isNoise = true; break; }
                        }
                        if (!isNoise) {
                            cleanName = line;
                            break;
                        }
                    }

                    if (cleanName.length >= 2 && !seen[slugLower]) {
                        seen[slugLower] = true;
                        out.push({
                            url: 'https://www.facebook.com/groups/' + slug + '/',
                            name: cleanName
                        });
                    }
                }

                window.scrollBy(0, 1400);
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
                    val parsed = extractSlugAndUrl(obj.optString("url")) ?: continue
                    val (slug, cleanUrl) = parsed
                    val n = obj.optString("name").trim()
                    if (n.length >= 2 && !collectedGroups.containsKey(slug)) {
                        collectedGroups[slug] = cleanUrl to n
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
                isScraping = false
                btnStartScroll.text = "▶️ سحب"
                tvStatus.text = if (afterSize > 0) {
                    "✅ وصلنا لنهاية القائمة ($afterSize كروب). اضغط (✅ تم الانتهاء) للحفظ."
                } else {
                    "👆 مرّر بيدك لقائمة مجموعاتك ثم اضغط (▶️ سحب)"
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
        isScraping = false
        handler.removeCallbacksAndMessages(null)
        for ((slug, pair) in collectedGroups) {
            val (cleanUrl, name) = pair
            db.insertOrUpdateGroup(slug, name, cleanUrl, accountCategory)
        }
        Toast.makeText(
            this,
            "✅ تم حفظ ${collectedGroups.size} كروب بنجاح",
            Toast.LENGTH_LONG
        ).show()
        finish()
    }

    override fun onDestroy() {
        finished = true
        isScraping = false
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}

package com.autofb.app.features.accounts

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.cardview.widget.CardView
import androidx.lifecycle.lifecycleScope
import com.autofb.app.R
import com.autofb.app.core.api.ApiClient
import com.autofb.app.core.storage.FbAccountItem
import com.autofb.app.core.storage.LocalDbHelper
import com.autofb.app.core.storage.SessionManager
import com.autofb.app.ui.splash.SplashActivity
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch

class AccountsActivity : AppCompatActivity() {

    private lateinit var db: LocalDbHelper
    private lateinit var session: SessionManager
    private lateinit var listContainer: LinearLayout
    private lateinit var tvSubscriptionCard: TextView
    private lateinit var tvCounter: TextView
    private lateinit var btnAddAccount: MaterialButton
    private var pendingRefreshAccount: FbAccountItem? = null

    private val loginLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            if (res.resultCode == Activity.RESULT_OK) {
                pendingRefreshAccount = null
                renderAccountsList()
            } else if (res.resultCode == FbLoginActivity.RESULT_SESSION_EXPIRED) {
                val expiredAcc = pendingRefreshAccount
                pendingRefreshAccount = null
                renderAccountsList()
                if (expiredAcc != null) {
                    onAddAccountClicked(expiredAcc)
                }
            } else {
                pendingRefreshAccount = null
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!SessionManager.isVerifiedInMemory) {
            startActivity(Intent(this, SplashActivity::class.java))
            finish()
            return
        }

        setContentView(R.layout.activity_accounts)

        db = LocalDbHelper.getInstance(this)
        session = SessionManager(this)

        buildDynamicUiIfNeeded()
        renderAccountsList()
    }

    override fun onResume() {
        super.onResume()
        if (!SessionManager.isVerifiedInMemory) {
            startActivity(Intent(this, SplashActivity::class.java))
            finish()
            return
        }
        syncWithServerAndRender()
    }

    private fun syncWithServerAndRender() {
        renderAccountsList()
        lifecycleScope.launch {
            val code = session.getCode()
            if (code.isEmpty()) return@launch
            val localIds = db.getAllAccounts().map { it.fbUserId }
            val res = ApiClient.verifySession(code, session.getDeviceId(), localIds)
            if (res.optBoolean("ok", false)) {
                session.applyServerPayload(code, res)
                renderAccountsList()
            } else if (!res.optBoolean("network_error", false)) {
                session.clearSession()
                startActivity(Intent(this@AccountsActivity, SplashActivity::class.java))
                finish()
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun createStyledActionButton(
        label: String,
        bgHex: String,
        textHex: String = "#FFFFFF",
        weight: Float = 1f,
        endMarginDp: Int = 0,
        enabled: Boolean = true,
        onClick: () -> Unit
    ): MaterialButton {
        return MaterialButton(this).apply {
            text = label
            textSize = 12f
            isAllCaps = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            cornerRadius = dp(14)
            insetTop = 0
            insetBottom = 0
            minHeight = dp(42)
            minimumHeight = dp(42)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            this.isEnabled = enabled
            val finalBg = if (enabled) Color.parseColor(bgHex) else Color.parseColor("#CBD5E1")
            val finalTxt = if (enabled) Color.parseColor(textHex) else Color.parseColor("#64748B")
            backgroundTintList = ColorStateList.valueOf(finalBg)
            setTextColor(finalTxt)
            layoutParams = LinearLayout.LayoutParams(0, dp(42), weight).apply {
                if (endMarginDp > 0) marginEnd = dp(endMarginDp)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun buildDynamicUiIfNeeded() {
        val root = findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as? LinearLayout
        if (root != null) {
            root.removeAllViews()
            root.orientation = LinearLayout.VERTICAL
            root.setPadding(dp(14), dp(14), dp(14), dp(14))

            val policyCard = CardView(this).apply {
                radius = dp(16).toFloat()
                cardElevation = dp(3).toFloat()
                useCompatPadding = true
                setCardBackgroundColor(Color.parseColor("#0F172A"))
            }
            tvSubscriptionCard = TextView(this).apply {
                textSize = 13f
                setTextColor(Color.parseColor("#F8FAFC"))
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }
            policyCard.addView(tvSubscriptionCard)
            root.addView(policyCard)

            val headerCard = CardView(this).apply {
                radius = dp(16).toFloat()
                cardElevation = dp(2).toFloat()
                useCompatPadding = true
                setCardBackgroundColor(Color.WHITE)
            }
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
            }

            tvCounter = TextView(this).apply {
                textSize = 15.5f
                setTextColor(Color.parseColor("#0F172A"))
                paint.isFakeBoldText = true
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(10)
                }
            }

            btnAddAccount = MaterialButton(this).apply {
                text = "➕ إضافة حساب"
                textSize = 13f
                isAllCaps = false
                cornerRadius = dp(14)
                insetTop = 0
                insetBottom = 0
                minHeight = dp(44)
                minimumHeight = dp(44)
                setPadding(dp(16), dp(8), dp(16), dp(8))
                backgroundTintList = ColorStateList.valueOf(Color.parseColor("#1877F2"))
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    dp(44)
                )
                setOnClickListener { onAddAccountClicked() }
            }

            header.addView(tvCounter)
            header.addView(btnAddAccount)
            headerCard.addView(header)
            root.addView(headerCard)

            val subHint = TextView(this).apply {
                text = "💤 جميع الحسابات محفوظة بوضع خامل ولا تُفتح إلا وقت دورها في النشر أو عند التصفح"
                textSize = 12f
                setTextColor(Color.parseColor("#64748B"))
                setPadding(dp(4), dp(4), dp(4), dp(10))
            }
            root.addView(subHint)

            val scroll = ScrollView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            listContainer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            scroll.addView(listContainer)
            root.addView(scroll)
        }
    }

    private fun openAccountBrowser(account: FbAccountItem) {
        if (account.cookies.isBlank()) {
            Toast.makeText(this, "⚠️ لا توجد كوكيز محفوظة لهذا الحساب، حدّث الجلسة أولاً.", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, FbBrowserActivity::class.java).apply {
            putExtra("account_id", account.id)
            putExtra("target_url", "https://m.facebook.com/")
        }
        startActivity(intent)
    }

    private fun onRefreshAccountClicked(account: FbAccountItem) {
        if (account.cookies.isBlank()) {
            onAddAccountClicked(account)
            return
        }
        pendingRefreshAccount = account
        val intent = Intent(this, FbLoginActivity::class.java).apply {
            putExtra(FbLoginActivity.EXTRA_MODE, "refresh_account")
            putExtra(FbLoginActivity.EXTRA_RAW_COOKIES, account.cookies)
            putExtra(FbLoginActivity.EXTRA_ACCOUNT_ID, account.id)
            putExtra(FbLoginActivity.EXTRA_NOTE, account.note)
        }
        loginLauncher.launch(intent)
    }

    private fun showManagePagesDialog(account: FbAccountItem) {
        val currentAcc = db.getAccountById(account.id) ?: account
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(8))
        }

        val allowPages = session.isPagePostingEnabled()
        if (!allowPages) {
            container.addView(TextView(this).apply {
                text = "🔒 النشر بالصفحات مقفول في باقتك الحالية (${session.getPlanName()})."
                textSize = 13f
                setTextColor(Color.parseColor("#DC2626"))
                setPadding(0, 0, 0, dp(10))
            })
        }

        if (currentAcc.pages.isEmpty()) {
            container.addView(TextView(this).apply {
                text = "لا توجد صفحات مستخرجة لهذا الحساب بعد.\nاضغط على (🔄 جلب / تحديث الصفحات) لاستخراجها الآن."
                textSize = 13.5f
                setTextColor(Color.parseColor("#475569"))
                setPadding(0, dp(8), 0, dp(14))
            })
        } else {
            container.addView(TextView(this).apply {
                text = "فعّل أو أوقف الصفحات المطلوب النشر بها من هذا الحساب:"
                textSize = 13f
                setTextColor(Color.parseColor("#334155"))
                setPadding(0, 0, 0, dp(10))
            })

            for (page in currentAcc.pages) {
                val pCard = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#F8FAFC"))
                        cornerRadius = dp(12).toFloat()
                        setStroke(dp(1), Color.parseColor("#CBD5E1"))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                }

                val tvPName = TextView(this).apply {
                    text = "🚩 ${page.pageName}"
                    textSize = 13.5f
                    setTextColor(Color.parseColor("#0F172A"))
                    paint.isFakeBoldText = true
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }

                val sw = SwitchCompat(this).apply {
                    isChecked = page.isEnabled
                    isEnabled = allowPages
                    setOnCheckedChangeListener { _, checked ->
                        db.setPageEnabled(page.id, checked)
                        renderAccountsList()
                    }
                }

                pCard.addView(tvPName)
                pCard.addView(sw)
                container.addView(pCard)
            }
        }

        val scroll = ScrollView(this).apply { addView(container) }

        AlertDialog.Builder(this)
            .setTitle("🚩 إدارة صفحات: ${displayAccountName(currentAcc)}")
            .setView(scroll)
            .setPositiveButton("🔄 جلب / تحديث الصفحات") { _, _ ->
                val intent = Intent(this@AccountsActivity, FbLoginActivity::class.java).apply {
                    putExtra(FbLoginActivity.EXTRA_MODE, "refresh_pages")
                    putExtra(FbLoginActivity.EXTRA_RAW_COOKIES, currentAcc.cookies)
                    putExtra(FbLoginActivity.EXTRA_ACCOUNT_ID, currentAcc.id)
                    putExtra(FbLoginActivity.EXTRA_NOTE, currentAcc.note)
                }
                loginLauncher.launch(intent)
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun displayAccountName(acc: FbAccountItem): String {
        return if (FbLoginActivity.isInvalidAccountTitle(acc.name)) {
            "حساب فيسبوك (${acc.fbUserId})"
        } else {
            acc.name
        }
    }

    private fun onAddAccountClicked(targetAccount: FbAccountItem? = null) {
        val maxAcc = session.getMaxAccounts()
        val currentCount = db.getAccountsCount()
        val remainingSwaps = session.getRemainingSwaps()

        if (targetAccount == null && currentCount >= maxAcc && remainingSwaps <= 0) {
            AlertDialog.Builder(this)
                .setTitle("⛔ اكتمل الحد ونفد رصيد التبديل")
                .setMessage(
                    "لقد وصلت للحد الأقصى في باقتك ($maxAcc حسابات) ورصيد التبديل لديك (0).\n" +
                    "يمكنك فقط تحديث جلسة أحد حساباتك الحالية مجاناً، أو طلب إضافة حسابات من الإدارة."
                )
                .setPositiveButton("حسناً", null)
                .show()
            return
        }

        val options = arrayOf(
            "🔐 تسجيل الدخول بالإيميل وكلمة المرور",
            "🍪 تسجيل الدخول بلصق الكوكيز (JSON أو نصي)"
        )
        val dialogTitle = if (targetAccount != null) {
            "تحديث جلسة: ${displayAccountName(targetAccount)} (مجاني)"
        } else {
            "إضافة حساب فيسبوك (التبديل المتبقي: $remainingSwaps)"
        }

        AlertDialog.Builder(this)
            .setTitle(dialogTitle)
            .setItems(options) { _, which ->
                if (which == 0) {
                    val intent = Intent(this, FbLoginActivity::class.java).apply {
                        putExtra(FbLoginActivity.EXTRA_MODE, "login")
                        if (targetAccount != null) {
                            putExtra(FbLoginActivity.EXTRA_ACCOUNT_ID, targetAccount.id)
                            putExtra(FbLoginActivity.EXTRA_NOTE, targetAccount.note)
                        }
                    }
                    loginLauncher.launch(intent)
                } else {
                    showPasteCookiesDialog(targetAccount)
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showPasteCookiesDialog(targetAccount: FbAccountItem?) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 20, 36, 10)
        }

        val etCookies = EditText(this).apply {
            hint = "الصق الكوكيز هنا (c_user=...; xs=... أو JSON)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 4
            maxLines = 7
        }

        val etNote = EditText(this).apply {
            hint = "ملاحظة / تسمية للحساب (اختياري: مثل عقارات بغداد)"
            setText(targetAccount?.note ?: "")
        }

        box.addView(etCookies)
        box.addView(etNote)

        AlertDialog.Builder(this)
            .setTitle(if (targetAccount != null) "تحديث كوكيز: ${displayAccountName(targetAccount)}" else "إضافة حساب بالكوكيز")
            .setView(box)
            .setPositiveButton("تحقق وحفظ") { _, _ ->
                val raw = etCookies.text.toString().trim()
                val note = etNote.text.toString().trim()
                if (raw.isEmpty()) {
                    Toast.makeText(this, "يرجى لصق الكوكيز أولاً", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val intent = Intent(this, FbLoginActivity::class.java).apply {
                    putExtra(FbLoginActivity.EXTRA_MODE, "cookies_verify")
                    putExtra(FbLoginActivity.EXTRA_RAW_COOKIES, raw)
                    putExtra(FbLoginActivity.EXTRA_NOTE, note)
                    if (targetAccount != null) {
                        putExtra(FbLoginActivity.EXTRA_ACCOUNT_ID, targetAccount.id)
                    }
                }
                loginLauncher.launch(intent)
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showEditNoteDialog(account: FbAccountItem) {
        val et = EditText(this).apply {
            hint = "اكتب ملاحظة أو اسم توضيحي للحساب..."
            setText(account.note)
        }
        AlertDialog.Builder(this)
            .setTitle("ملاحظة الحساب: ${displayAccountName(account)}")
            .setView(et)
            .setPositiveButton("حفظ") { _, _ ->
                db.updateAccountNote(account.id, et.text.toString())
                renderAccountsList()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun renderSubscriptionBanner() {
        val pagesTxt = if (session.isPagePostingEnabled()) "مفعّلة ✅" else "مقفولة ❌"
        val expTxt = if (session.getExpiresAt().isNotEmpty()) " | الانتهاء: ${session.getExpiresAt()}" else ""
        tvSubscriptionCard.text = buildString {
            append("👤 المشترك: ${session.getCustomerName().ifEmpty { "مشترك مفعل" }}\n")
            append("💎 الباقة: ${session.getPlanName()} | الحسابات: ${session.getMaxAccounts()} | الصفحات: $pagesTxt\n")
            append("🔄 رصيد التبديل المتبقي: ${session.getRemainingSwaps()} من ${session.getTotalSwaps()}$expTxt\n\n")
            append("⚠️ تنبيه السياسة: تبديل الحسابات محدود حسب باقتك (${session.getTotalSwaps()} مرات). ")
            append("تعطل الحساب أو حظره من فيسبوك مسؤولية المشترك، وتحديث نفس الحساب لا يستهلك من الرصيد.")
        }
    }

    private fun renderAccountsList() {
        renderSubscriptionBanner()

        val maxAcc = session.getMaxAccounts()
        val accounts = db.getAllAccounts()
        tvCounter.text = "الحسابات المضافة (${accounts.size} / $maxAcc)"
        listContainer.removeAllViews()

        if (accounts.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "لا توجد حسابات مضافة بعد.\nاضغط على (➕ إضافة حساب) للبدء."
                gravity = Gravity.CENTER
                setPadding(20, 80, 20, 80)
                setTextColor(Color.parseColor("#64748B"))
            }
            listContainer.addView(emptyTv)
            return
        }

        for ((index, acc) in accounts.withIndex()) {
            val isFrozenByPlan = index >= maxAcc
            val shownName = displayAccountName(acc)

            val card = CardView(this).apply {
                radius = dp(18).toFloat()
                cardElevation = dp(4).toFloat()
                useCompatPadding = true
                setCardBackgroundColor(
                    when {
                        isFrozenByPlan -> Color.parseColor("#FFF1F2")
                        acc.status == "needs_update" -> Color.parseColor("#FEF2F2")
                        else -> Color.WHITE
                    }
                )
            }

            val body = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }

            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val tvName = TextView(this).apply {
                text = if (isFrozenByPlan) "${index + 1}. 🔒 $shownName" else "${index + 1}. 👤 $shownName"
                textSize = 15.5f
                setTextColor(Color.parseColor("#0F172A"))
                paint.isFakeBoldText = true
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tvStatus = TextView(this).apply {
                when {
                    isFrozenByPlan -> {
                        text = "🔒 مقفل حسب الباقة"
                        setTextColor(Color.parseColor("#DC2626"))
                    }
                    acc.status == "needs_update" -> {
                        text = "⚠️ يحتاج تحديث"
                        setTextColor(Color.parseColor("#DC2626"))
                    }
                    else -> {
                        text = "💤 جاهز (خامل)"
                        setTextColor(Color.parseColor("#16A34A"))
                    }
                }
                textSize = 12f
                paint.isFakeBoldText = true
            }
            topRow.addView(tvName)
            topRow.addView(tvStatus)
            body.addView(topRow)

            val tvNote = TextView(this).apply {
                text = if (acc.note.isNotEmpty()) "📝 ${acc.note}" else "📝 بدون ملاحظة (اضغط ملاحظة لإضافة وصف)"
                textSize = 13f
                setTextColor(if (acc.note.isNotEmpty()) Color.parseColor("#2563EB") else Color.parseColor("#94A3B8"))
                setPadding(0, dp(4), 0, dp(6))
            }
            body.addView(tvNote)

            if (isFrozenByPlan) {
                val tvFrozenHint = TextView(this).apply {
                    text = "هذا الحساب يتجاوز الحد المسموح لباقتك ($maxAcc) ولن يشارك في النشر."
                    textSize = 12f
                    setTextColor(Color.parseColor("#B91C1C"))
                    setPadding(0, dp(2), 0, dp(6))
                }
                body.addView(tvFrozenHint)
            } else if (acc.status == "needs_update" && acc.errorReason.isNotEmpty()) {
                val tvErr = TextView(this).apply {
                    text = "السبب: ${acc.errorReason}"
                    textSize = 12f
                    setTextColor(Color.parseColor("#B91C1C"))
                    setPadding(0, dp(2), 0, dp(6))
                }
                body.addView(tvErr)
            }

            val pagesBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F8FAFC"))
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), Color.parseColor("#E2E8F0"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(4)
                    bottomMargin = dp(12)
                }
            }

            val enabledPagesCnt = acc.pages.count { it.isEnabled }
            val pagesHeaderTxt = if (acc.pages.isEmpty()) {
                "🚩 الصفحات المرتبطة: لا توجد صفحات مستخرجة"
            } else {
                val lockSuffix = if (!session.isPagePostingEnabled()) " [مقفولة حسب الباقة]" else " (مفعّل: $enabledPagesCnt من ${acc.pages.size})"
                "🚩 الصفحات المرتبطة$lockSuffix:"
            }
            pagesBox.addView(TextView(this).apply {
                text = pagesHeaderTxt
                textSize = 12.5f
                paint.isFakeBoldText = true
                setTextColor(Color.parseColor("#334155"))
            })

            if (acc.pages.isNotEmpty()) {
                for (p in acc.pages) {
                    val stateDot = if (p.isEnabled && session.isPagePostingEnabled()) "🟢" else "⚪"
                    pagesBox.addView(TextView(this).apply {
                        text = "   $stateDot ${p.pageName}"
                        textSize = 12.5f
                        setTextColor(if (p.isEnabled) Color.parseColor("#0F172A") else Color.parseColor("#64748B"))
                        setPadding(0, dp(3), 0, 0)
                    })
                }
            }
            body.addView(pagesBox)

            val actionsRow1 = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }

            val btnBrowse = createStyledActionButton(
                label = "🌐 تصفح الحساب",
                bgHex = "#1877F2",
                endMarginDp = 8,
                enabled = !isFrozenByPlan
            ) {
                openAccountBrowser(acc)
            }

            val btnUpdate = createStyledActionButton(
                label = if (acc.status == "needs_update") "🔄 تحديث الجلسة" else "🔄 تحديث",
                bgHex = if (acc.status == "needs_update") "#EA580C" else "#0284C7",
                enabled = !isFrozenByPlan
            ) {
                onRefreshAccountClicked(acc)
            }

            actionsRow1.addView(btnBrowse)
            actionsRow1.addView(btnUpdate)
            body.addView(actionsRow1)

            val actionsRow2 = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            val btnPages = createStyledActionButton(
                label = "🚩 الصفحات (${acc.pages.size})",
                bgHex = "#7C3AED",
                endMarginDp = 8,
                enabled = !isFrozenByPlan
            ) {
                showManagePagesDialog(acc)
            }

            val btnNote = createStyledActionButton(
                label = "✏️ ملاحظة",
                bgHex = "#D97706",
                endMarginDp = 8,
                enabled = true
            ) {
                showEditNoteDialog(acc)
            }

            val btnDelete = createStyledActionButton(
                label = "🗑️ حذف",
                bgHex = "#DC2626",
                enabled = true
            ) {
                AlertDialog.Builder(this@AccountsActivity)
                    .setTitle("حذف الحساب من الجهاز")
                    .setMessage(
                        "تنبيه: حذف ($shownName) يزيله من القائمة المحلية فقط، بينما يبقى مقعده محجوزاً برقم الـ ID القديم على السيرفر.\n" +
                        "إضافة حساب جديد برقم مختلف ستخصم 1 من رصيد التبديل (${session.getRemainingSwaps()}). هل تريد الحذف؟"
                    )
                    .setPositiveButton("حذف") { _, _ ->
                        db.deleteAccount(acc.id)
                        renderAccountsList()
                    }
                    .setNegativeButton("إلغاء", null)
                    .show()
            }

            actionsRow2.addView(btnPages)
            actionsRow2.addView(btnNote)
            actionsRow2.addView(btnDelete)
            body.addView(actionsRow2)

            card.addView(body)
            listContainer.addView(card)
        }
    }
}

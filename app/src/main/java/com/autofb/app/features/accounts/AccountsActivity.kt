package com.autofb.app.features.accounts

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.cardview.widget.CardView
import androidx.lifecycle.lifecycleScope
import com.autofb.app.R
import com.autofb.app.core.api.ApiClient
import com.autofb.app.core.storage.FbAccountItem
import com.autofb.app.core.storage.LocalDbHelper
import com.autofb.app.core.storage.SessionManager
import com.autofb.app.ui.splash.SplashActivity
import kotlinx.coroutines.launch

class AccountsActivity : AppCompatActivity() {

    private lateinit var db: LocalDbHelper
    private lateinit var session: SessionManager
    private lateinit var listContainer: LinearLayout
    private lateinit var tvSubscriptionCard: TextView
    private lateinit var tvCounter: TextView
    private lateinit var btnAddAccount: Button

    private val loginLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            if (res.resultCode == Activity.RESULT_OK) {
                renderAccountsList()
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

    private fun buildDynamicUiIfNeeded() {
        val root = findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as? LinearLayout
        if (root != null) {
            root.removeAllViews()
            root.orientation = LinearLayout.VERTICAL
            root.setPadding(28, 28, 28, 28)

            // بطاقة تفاصيل الاشتراك والتنبيه الصريح أعلى الشاشة
            val policyCard = CardView(this).apply {
                radius = 20f
                cardElevation = 3f
                useCompatPadding = true
                setCardBackgroundColor(Color.parseColor("#0F172A"))
            }
            tvSubscriptionCard = TextView(this).apply {
                textSize = 13f
                setTextColor(Color.parseColor("#F8FAFC"))
                setPadding(24, 20, 24, 20)
            }
            policyCard.addView(tvSubscriptionCard)
            root.addView(policyCard)

            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 14, 0, 8)
            }

            tvCounter = TextView(this).apply {
                textSize = 15.5f
                setTextColor(Color.parseColor("#1E293B"))
                paint.isFakeBoldText = true
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            btnAddAccount = Button(this).apply {
                text = "➕ إضافة حساب"
                setBackgroundColor(Color.parseColor("#1877F2"))
                setTextColor(Color.WHITE)
                setOnClickListener { onAddAccountClicked() }
            }

            header.addView(tvCounter)
            header.addView(btnAddAccount)
            root.addView(header)

            val subHint = TextView(this).apply {
                text = "💤 جميع الحسابات محفوظة بوضع خامل ولا تُفتح إلا وقت دورها في النشر"
                textSize = 12f
                setTextColor(Color.parseColor("#64748B"))
                setPadding(0, 4, 0, 14)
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

    private fun onAddAccountClicked(targetAccount: FbAccountItem? = null) {
        val maxAcc = session.getMaxAccounts()
        val currentCount = db.getAccountsCount()
        val remainingSwaps = session.getRemainingSwaps()

        // إذا كان يضيف حساباً جديداً والمقاعد ممتلئة ورصيد التبديل صفر -> يمنع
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
            "تحديث جلسة: ${targetAccount.name} (مجاني)"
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
            .setTitle(if (targetAccount != null) "تحديث كوكيز: ${targetAccount.name}" else "إضافة حساب بالكوكيز")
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
            .setTitle("ملاحظة الحساب: ${account.name}")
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

            val card = CardView(this).apply {
                radius = 22f
                cardElevation = 4f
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
                setPadding(26, 22, 26, 22)
            }

            // السطر الأول: الاسم الأصلي + الحالة
            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val tvName = TextView(this).apply {
                text = if (isFrozenByPlan) "${index + 1}. 🔒 ${acc.name}" else "${index + 1}. 👤 ${acc.name}"
                textSize = 15f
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

            // السطر الثاني: الملاحظة / التسمية أسفل الاسم الأصلي
            val tvNote = TextView(this).apply {
                text = if (acc.note.isNotEmpty()) "📝 ${acc.note}" else "📝 بدون ملاحظة (اضغط تعديل لإضافة وصف)"
                textSize = 13f
                setTextColor(if (acc.note.isNotEmpty()) Color.parseColor("#2563EB") else Color.parseColor("#94A3B8"))
                setPadding(0, 6, 0, 6)
            }
            body.addView(tvNote)

            if (isFrozenByPlan) {
                val tvFrozenHint = TextView(this).apply {
                    text = "هذا الحساب يتجاوز الحد المسموح لباقتك ($maxAcc) ولن يشارك في النشر."
                    textSize = 12f
                    setTextColor(Color.parseColor("#B91C1C"))
                    setPadding(0, 2, 0, 8)
                }
                body.addView(tvFrozenHint)
            } else if (acc.status == "needs_update" && acc.errorReason.isNotEmpty()) {
                val tvErr = TextView(this).apply {
                    text = "السبب: ${acc.errorReason}"
                    textSize = 12f
                    setTextColor(Color.parseColor("#B91C1C"))
                    setPadding(0, 2, 0, 8)
                }
                body.addView(tvErr)
            }

            // السطر الثالث: الصفحات المرتبطة
            val pagesSummary = if (acc.pages.isEmpty()) {
                "🚩 الصفحات المرتبطة: لا توجد صفحات مستخرجة"
            } else {
                val lockSuffix = if (!session.isPagePostingEnabled()) " [مقفولة حسب الباقة]" else ""
                "🚩 الصفحات (${acc.pages.size})$lockSuffix: " + acc.pages.joinToString("، ") { it.pageName }
            }
            val tvPages = TextView(this).apply {
                text = pagesSummary
                textSize = 12f
                setTextColor(Color.parseColor("#475569"))
                setPadding(0, 4, 0, 12)
            }
            body.addView(tvPages)

            // أزرار التحكم بالبطاقة
            val actionsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            val btnUpdate = Button(this).apply {
                text = if (acc.status == "needs_update") "🔄 تحديث الجلسة الآن" else "🔄 تحديث"
                textSize = 11f
                isEnabled = !isFrozenByPlan
                setBackgroundColor(
                    if (acc.status == "needs_update" && !isFrozenByPlan) Color.parseColor("#DC2626") else Color.parseColor("#E2E8F0")
                )
                setTextColor(if (acc.status == "needs_update" && !isFrozenByPlan) Color.WHITE else Color.parseColor("#1E293B"))
                setOnClickListener { onAddAccountClicked(acc) }
            }

            val btnPages = Button(this).apply {
                text = "🚩 الصفحات"
                textSize = 11f
                isEnabled = !isFrozenByPlan
                setOnClickListener {
                    val intent = Intent(this@AccountsActivity, FbLoginActivity::class.java).apply {
                        putExtra(FbLoginActivity.EXTRA_MODE, "refresh_pages")
                        putExtra(FbLoginActivity.EXTRA_RAW_COOKIES, acc.cookies)
                        putExtra(FbLoginActivity.EXTRA_ACCOUNT_ID, acc.id)
                        putExtra(FbLoginActivity.EXTRA_NOTE, acc.note)
                    }
                    loginLauncher.launch(intent)
                }
            }

            val btnNote = Button(this).apply {
                text = "✏️ ملاحظة"
                textSize = 11f
                setOnClickListener { showEditNoteDialog(acc) }
            }

            val btnDelete = Button(this).apply {
                text = "🗑"
                textSize = 11f
                setTextColor(Color.parseColor("#DC2626"))
                setOnClickListener {
                    AlertDialog.Builder(this@AccountsActivity)
                        .setTitle("حذف الحساب من الجهاز")
                        .setMessage(
                            "تنبيه: حذف (${acc.name}) يزيله من القائمة المحلية فقط، بينما يبقى مقعده محجوزاً برقم الـ ID القديم على السيرفر.\n" +
                            "إضافة حساب جديد برقم مختلف ستخصم 1 من رصيد التبديل (${session.getRemainingSwaps()}). هل تريد الحذف؟"
                        )
                        .setPositiveButton("حذف") { _, _ ->
                            db.deleteAccount(acc.id)
                            renderAccountsList()
                        }
                        .setNegativeButton("إلغاء", null)
                        .show()
                }
            }

            actionsRow.addView(btnUpdate)
            actionsRow.addView(btnPages)
            actionsRow.addView(btnNote)
            actionsRow.addView(btnDelete)
            body.addView(actionsRow)

            card.addView(body)
            listContainer.addView(card)
        }
    }
}

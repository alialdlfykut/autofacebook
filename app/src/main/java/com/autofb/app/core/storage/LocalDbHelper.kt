package com.autofb.app.core.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

data class FbPageItem(
    val id: Long = 0,
    val accountId: Long,
    val pageId: String,
    val pageName: String,
    val isEnabled: Boolean = false
)

data class FbAccountItem(
    val id: Long = 0,
    val fbUserId: String,
    val name: String,
    val note: String = "",
    val cookies: String,
    val status: String = "ready", // ready | needs_update
    val errorReason: String = "",
    val publishPersonal: Boolean = true,
    val pages: List<FbPageItem> = emptyList()
)

data class FbGroupItem(
    val id: Long = 0,
    val groupId: String,
    val name: String,
    val url: String,
    val category: String = "عام",
    val isSelected: Boolean = true
)

data class CampaignItem(
    val id: Long = 0,
    val title: String,
    val postText: String,
    val mediaPaths: String = "[]",
    val intervalSeconds: Int = 30,
    val status: String = "idle",
    val successCount: Int = 0,
    val failCount: Int = 0,
    val createdAt: String = ""
)

class LocalDbHelper(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "autofb_local.db"
        private const val DB_VERSION = 9

        @Volatile
        private var instance: LocalDbHelper? = null

        fun getInstance(context: Context): LocalDbHelper {
            return instance ?: synchronized(this) {
                instance ?: LocalDbHelper(context.applicationContext).also { instance = it }
            }
        }

        /** يحوّل أي رابط كروب إلى صيغة موحّدة، أو null إذا لم يكن رابط كروب. */
        fun normalizeGroupUrl(raw: String): String? {
            val s = raw.trim()
            if (s.isEmpty()) return null
            val slug = Regex("/groups/([^/?&#\\s]+)").find(s)?.groupValues?.get(1)?.trim()
                ?: s.takeIf { it.matches(Regex("[A-Za-z0-9._-]+")) }
                ?: return null
            val bad = setOf("joins", "feed", "discover", "create", "search", "notifications")
            if (slug.lowercase() in bad) return null
            return "https://m.facebook.com/groups/$slug"
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS accounts (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                fb_user_id TEXT UNIQUE NOT NULL,
                name TEXT NOT NULL,
                note TEXT DEFAULT '',
                cookies TEXT NOT NULL,
                status TEXT DEFAULT 'ready',
                error_reason TEXT DEFAULT '',
                publish_personal INTEGER DEFAULT 1
            )
        """)

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS account_pages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                account_id INTEGER NOT NULL,
                page_id TEXT NOT NULL,
                page_name TEXT NOT NULL,
                is_enabled INTEGER DEFAULT 0,
                UNIQUE(account_id, page_id),
                FOREIGN KEY(account_id) REFERENCES accounts(id) ON DELETE CASCADE
            )
        """)

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS groups (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                group_id TEXT UNIQUE NOT NULL,
                name TEXT NOT NULL,
                url TEXT NOT NULL,
                category TEXT DEFAULT 'عام',
                is_selected INTEGER DEFAULT 1
            )
        """)

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS campaigns (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                post_text TEXT NOT NULL,
                media_paths TEXT DEFAULT '[]',
                interval_seconds INTEGER DEFAULT 30,
                status TEXT DEFAULT 'idle',
                success_count INTEGER DEFAULT 0,
                fail_count INTEGER DEFAULT 0,
                created_at TEXT DEFAULT ''
            )
        """)

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS publish_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                campaign_id INTEGER DEFAULT 0,
                account_name TEXT DEFAULT '',
                identity_name TEXT DEFAULT '',
                group_name TEXT DEFAULT '',
                status TEXT DEFAULT '',
                message TEXT DEFAULT '',
                created_at TEXT DEFAULT ''
            )
        """)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        ensureSchema(db)
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // لا ننهار إذا كانت قاعدة الجهاز من نسخة أحدث (مثلاً v8)؛
        // نكمل الأعمدة الناقصة ونحتفظ بالبيانات الموجودة.
        ensureSchema(db)
    }

    private fun ensureSchema(db: SQLiteDatabase) {
        onCreate(db)
        val columns = mapOf(
            "accounts" to listOf(
                "fb_user_id TEXT DEFAULT ''", "name TEXT DEFAULT ''",
                "note TEXT DEFAULT ''", "cookies TEXT DEFAULT ''",
                "status TEXT DEFAULT 'ready'", "error_reason TEXT DEFAULT ''",
                "publish_personal INTEGER DEFAULT 1"
            ),
            "account_pages" to listOf(
                "account_id INTEGER DEFAULT 0", "page_id TEXT DEFAULT ''",
                "page_name TEXT DEFAULT ''", "is_enabled INTEGER DEFAULT 0"
            ),
            "groups" to listOf(
                "group_id TEXT DEFAULT ''", "name TEXT DEFAULT ''",
                "url TEXT DEFAULT ''", "category TEXT DEFAULT 'عام'",
                "is_selected INTEGER DEFAULT 1"
            ),
            "campaigns" to listOf(
                "title TEXT DEFAULT ''", "post_text TEXT DEFAULT ''",
                "media_paths TEXT DEFAULT '[]'", "interval_seconds INTEGER DEFAULT 30",
                "status TEXT DEFAULT 'idle'", "success_count INTEGER DEFAULT 0",
                "fail_count INTEGER DEFAULT 0", "created_at TEXT DEFAULT ''"
            ),
            "publish_logs" to listOf(
                "campaign_id INTEGER DEFAULT 0", "account_name TEXT DEFAULT ''",
                "identity_name TEXT DEFAULT ''", "group_name TEXT DEFAULT ''",
                "status TEXT DEFAULT ''", "message TEXT DEFAULT ''",
                "created_at TEXT DEFAULT ''"
            )
        )
        for ((table, defs) in columns) {
            val existing = mutableSetOf<String>()
            try {
                db.rawQuery("PRAGMA table_info($table)", null).use { cur ->
                    while (cur.moveToNext()) existing.add(cur.getString(1))
                }
            } catch (_: Exception) { }
            for (def in defs) {
                val col = def.substringBefore(' ')
                if (col !in existing) {
                    try { db.execSQL("ALTER TABLE $table ADD COLUMN $def") } catch (_: Exception) { }
                }
            }
        }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    // ==================== Accounts & Pages ====================

    /** يفك الكوكيز المشفّرة، ويرحّل أي كوكيز قديمة نصية إلى مشفّرة فور قراءتها. */
    private fun decryptAndMigrate(accountId: Long, stored: String): String {
        val plain = CookieCrypto.decryptOrPlaintext(stored)
        if (stored.isNotEmpty() && !CookieCrypto.isEncrypted(stored) && plain.isNotEmpty()) {
            try {
                val cv = ContentValues().apply {
                    put("cookies", CookieCrypto.encrypt(plain))
                }
                writableDatabase.update("accounts", cv, "id = ?", arrayOf(accountId.toString()))
            } catch (_: Exception) { }
        }
        return plain
    }

    fun upsertAccount(
        fbUserId: String,
        name: String,
        cookies: String,
        note: String? = null
    ): Long {
        val db = writableDatabase
        val existing = getAccountByFbId(fbUserId)
        val cv = ContentValues().apply {
            put("fb_user_id", fbUserId)
            put("name", name)
            put("cookies", CookieCrypto.encrypt(cookies))
            put("status", "ready")
            put("error_reason", "")
            if (note != null) {
                put("note", note)
            } else if (existing == null) {
                put("note", "")
            }
        }
        return if (existing != null) {
            db.update("accounts", cv, "id = ?", arrayOf(existing.id.toString()))
            existing.id
        } else {
            cv.put("publish_personal", 1)
            db.insert("accounts", null, cv)
        }
    }

    fun updateAccountNote(accountId: Long, note: String) {
        val cv = ContentValues().apply { put("note", note.trim()) }
        writableDatabase.update("accounts", cv, "id = ?", arrayOf(accountId.toString()))
    }

    fun setAccountPublishPersonal(accountId: Long, enabled: Boolean) {
        val cv = ContentValues().apply { put("publish_personal", if (enabled) 1 else 0) }
        writableDatabase.update("accounts", cv, "id = ?", arrayOf(accountId.toString()))
    }

    fun setPageEnabled(pageRowId: Long, enabled: Boolean) {
        val cv = ContentValues().apply { put("is_enabled", if (enabled) 1 else 0) }
        writableDatabase.update("account_pages", cv, "id = ?", arrayOf(pageRowId.toString()))
    }

    fun markAccountNeedsUpdate(accountId: Long, reason: String) {
        val cv = ContentValues().apply {
            put("status", "needs_update")
            put("error_reason", reason)
        }
        writableDatabase.update("accounts", cv, "id = ?", arrayOf(accountId.toString()))
    }

    fun replaceAccountPages(accountId: Long, extractedPages: List<Pair<String, String>>) {
        val db = writableDatabase
        val oldStates = mutableMapOf<String, Boolean>()
        db.rawQuery(
            "SELECT page_id, is_enabled FROM account_pages WHERE account_id = ?",
            arrayOf(accountId.toString())
        ).use { cur ->
            while (cur.moveToNext()) {
                oldStates[cur.getString(0)] = cur.getInt(1) == 1
            }
        }

        db.beginTransaction()
        try {
            db.delete("account_pages", "account_id = ?", arrayOf(accountId.toString()))
            for ((pId, pName) in extractedPages) {
                val cv = ContentValues().apply {
                    put("account_id", accountId)
                    put("page_id", pId)
                    put("page_name", pName)
                    put("is_enabled", if (oldStates[pId] == true) 1 else 0)
                }
                db.insert("account_pages", null, cv)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getPagesForAccount(accountId: Long): List<FbPageItem> {
        val list = mutableListOf<FbPageItem>()
        readableDatabase.rawQuery(
            "SELECT id, account_id, page_id, page_name, is_enabled FROM account_pages WHERE account_id = ? ORDER BY id ASC",
            arrayOf(accountId.toString())
        ).use { cur ->
            while (cur.moveToNext()) {
                list.add(
                    FbPageItem(
                        id = cur.getLong(0),
                        accountId = cur.getLong(1),
                        pageId = cur.getString(2),
                        pageName = cur.getString(3),
                        isEnabled = cur.getInt(4) == 1
                    )
                )
            }
        }
        return list
    }

    fun getAccountByFbId(fbUserId: String): FbAccountItem? {
        readableDatabase.rawQuery(
            "SELECT id, fb_user_id, name, note, cookies, status, error_reason, publish_personal FROM accounts WHERE fb_user_id = ? LIMIT 1",
            arrayOf(fbUserId)
        ).use { cur ->
            if (cur.moveToFirst()) {
                val id = cur.getLong(0)
                return FbAccountItem(
                    id = id,
                    fbUserId = cur.getString(1),
                    name = cur.getString(2),
                    note = cur.getString(3) ?: "",
                    cookies = decryptAndMigrate(cur.getLong(0), cur.getString(4) ?: ""),
                    status = cur.getString(5) ?: "ready",
                    errorReason = cur.getString(6) ?: "",
                    publishPersonal = cur.getInt(7) == 1,
                    pages = getPagesForAccount(id)
                )
            }
        }
        return null
    }

    fun getAccountById(accountId: Long): FbAccountItem? {
        readableDatabase.rawQuery(
            "SELECT id, fb_user_id, name, note, cookies, status, error_reason, publish_personal FROM accounts WHERE id = ? LIMIT 1",
            arrayOf(accountId.toString())
        ).use { cur ->
            if (cur.moveToFirst()) {
                val id = cur.getLong(0)
                return FbAccountItem(
                    id = id,
                    fbUserId = cur.getString(1),
                    name = cur.getString(2),
                    note = cur.getString(3) ?: "",
                    cookies = decryptAndMigrate(cur.getLong(0), cur.getString(4) ?: ""),
                    status = cur.getString(5) ?: "ready",
                    errorReason = cur.getString(6) ?: "",
                    publishPersonal = cur.getInt(7) == 1,
                    pages = getPagesForAccount(id)
                )
            }
        }
        return null
    }

    fun getAllAccounts(): List<FbAccountItem> {
        val list = mutableListOf<FbAccountItem>()
        readableDatabase.rawQuery(
            "SELECT id, fb_user_id, name, note, cookies, status, error_reason, publish_personal FROM accounts ORDER BY id ASC",
            null
        ).use { cur ->
            while (cur.moveToNext()) {
                val id = cur.getLong(0)
                list.add(
                    FbAccountItem(
                        id = id,
                        fbUserId = cur.getString(1),
                        name = cur.getString(2),
                        note = cur.getString(3) ?: "",
                        cookies = decryptAndMigrate(cur.getLong(0), cur.getString(4) ?: ""),
                        status = cur.getString(5) ?: "ready",
                        errorReason = cur.getString(6) ?: "",
                        publishPersonal = cur.getInt(7) == 1,
                        pages = getPagesForAccount(id)
                    )
                )
            }
        }
        return list
    }

    fun getAccountsCount(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM accounts", null).use { cur ->
            return if (cur.moveToFirst()) cur.getInt(0) else 0
        }
    }

    fun deleteAccount(accountId: Long) {
        val db = writableDatabase
        db.delete("account_pages", "account_id = ?", arrayOf(accountId.toString()))
        db.delete("accounts", "id = ?", arrayOf(accountId.toString()))
    }

    // ==================== Groups ====================

    fun insertOrUpdateGroup(groupId: String, name: String, url: String, category: String = "عام") {
        val cv = ContentValues().apply {
            put("group_id", groupId)
            put("name", name)
            put("url", url)
            put("category", category)
        }
        val rows = writableDatabase.update("groups", cv, "group_id = ?", arrayOf(groupId))
        if (rows == 0) {
            cv.put("is_selected", 1)
            writableDatabase.insert("groups", null, cv)
        }
    }

    /** يضيف كروباً من رابط/معرّف. يرجع true فقط إذا كان جديداً. */
    fun addGroup(accountId: Long, rawUrl: String, name: String, sourceType: String): Boolean {
        val url = normalizeGroupUrl(rawUrl) ?: return false
        val slug = url.substringAfterLast("/groups/").substringBefore("?").trim()
        if (slug.isEmpty()) return false
        val existed = getAllGroups().any { it.groupId == slug }
        insertOrUpdateGroup(slug, name.ifBlank { slug }, url, sourceType)
        return !existed
    }

    fun toggleGroup(id: Long, selected: Boolean) = setGroupSelected(id, selected)

    fun getAllGroups(): List<FbGroupItem> {
        val list = mutableListOf<FbGroupItem>()
        readableDatabase.rawQuery(
            "SELECT id, group_id, name, url, category, is_selected FROM groups ORDER BY id DESC",
            null
        ).use { cur ->
            while (cur.moveToNext()) {
                list.add(
                    FbGroupItem(
                        id = cur.getLong(0),
                        groupId = cur.getString(1),
                        name = cur.getString(2),
                        url = cur.getString(3),
                        category = cur.getString(4) ?: "عام",
                        isSelected = cur.getInt(5) == 1
                    )
                )
            }
        }
        return list
    }

    fun getSelectedGroups(): List<FbGroupItem> {
        return getAllGroups().filter { it.isSelected }
    }

    fun setGroupSelected(id: Long, selected: Boolean) {
        val cv = ContentValues().apply { put("is_selected", if (selected) 1 else 0) }
        writableDatabase.update("groups", cv, "id = ?", arrayOf(id.toString()))
    }

    fun deleteGroup(id: Long) {
        writableDatabase.delete("groups", "id = ?", arrayOf(id.toString()))
    }

    // ==================== Campaigns & Logs ====================

    fun insertCampaign(title: String, postText: String, mediaPaths: List<String>, intervalSeconds: Int): Long {
        val arr = JSONArray()
        mediaPaths.forEach { arr.put(it) }
        val cv = ContentValues().apply {
            put("title", title)
            put("post_text", postText)
            put("media_paths", arr.toString())
            put("interval_seconds", intervalSeconds)
            put("status", "running")
            put("created_at", System.currentTimeMillis().toString())
        }
        return writableDatabase.insert("campaigns", null, cv)
    }

    fun getAllCampaigns(): List<CampaignItem> {
        val list = mutableListOf<CampaignItem>()
        readableDatabase.rawQuery(
            "SELECT id, title, post_text, media_paths, interval_seconds, status, success_count, fail_count, created_at FROM campaigns ORDER BY id DESC",
            null
        ).use { cur ->
            while (cur.moveToNext()) {
                list.add(
                    CampaignItem(
                        id = cur.getLong(0),
                        title = cur.getString(1),
                        postText = cur.getString(2),
                        mediaPaths = cur.getString(3) ?: "[]",
                        intervalSeconds = cur.getInt(4),
                        status = cur.getString(5) ?: "idle",
                        successCount = cur.getInt(6),
                        failCount = cur.getInt(7),
                        createdAt = cur.getString(8) ?: ""
                    )
                )
            }
        }
        return list
    }

    fun updateCampaignProgress(campaignId: Long, status: String, success: Int, fail: Int) {
        val cv = ContentValues().apply {
            put("status", status)
            put("success_count", success)
            put("fail_count", fail)
        }
        writableDatabase.update("campaigns", cv, "id = ?", arrayOf(campaignId.toString()))
    }

    fun getCampaignById(campaignId: Long): CampaignItem? =
        getAllCampaigns().firstOrNull { it.id == campaignId }

    fun updateCampaignStatus(campaignId: Long, status: String) {
        val cv = ContentValues().apply { put("status", status) }
        writableDatabase.update("campaigns", cv, "id = ?", arrayOf(campaignId.toString()))
    }

    fun pauseAllCampaigns() {
        val cv = ContentValues().apply { put("status", "paused") }
        writableDatabase.update("campaigns", cv, "status = ?", arrayOf("running"))
    }

    fun deleteCampaign(campaignId: Long) {
        writableDatabase.delete("publish_logs", "campaign_id = ?", arrayOf(campaignId.toString()))
        writableDatabase.delete("campaigns", "id = ?", arrayOf(campaignId.toString()))
    }

    /** عدد محاولات النشر الفاشلة المسجلة لهذه الحملة (لإعادة المحاولة). */
    fun retryFailedTasks(campaignId: Long): Int =
        getLogsForCampaign(campaignId).count { it.optString("status") == "failed" }

    fun addPublishLog(
        campaignId: Long,
        accountName: String,
        identityName: String,
        groupName: String,
        status: String,
        message: String
    ) {
        val cv = ContentValues().apply {
            put("campaign_id", campaignId)
            put("account_name", accountName)
            put("identity_name", identityName)
            put("group_name", groupName)
            put("status", status)
            put("message", message)
            put("created_at", System.currentTimeMillis().toString())
        }
        writableDatabase.insert("publish_logs", null, cv)
    }

    fun getLogsForCampaign(campaignId: Long): List<JSONObject> {
        val list = mutableListOf<JSONObject>()
        readableDatabase.rawQuery(
            "SELECT account_name, identity_name, group_name, status, message, created_at FROM publish_logs WHERE campaign_id = ? ORDER BY id DESC",
            arrayOf(campaignId.toString())
        ).use { cur ->
            while (cur.moveToNext()) {
                list.add(
                    JSONObject().apply {
                        put("account_name", cur.getString(0))
                        put("identity_name", cur.getString(1))
                        put("group_name", cur.getString(2))
                        put("status", cur.getString(3))
                        put("message", cur.getString(4))
                        put("created_at", cur.getString(5))
                    }
                )
            }
        }
        return list
    }
}

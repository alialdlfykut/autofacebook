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
        private const val DB_VERSION = 8

        @Volatile
        private var instance: LocalDbHelper? = null

        fun getInstance(context: Context): LocalDbHelper {
            return instance ?: synchronized(this) {
                instance ?: LocalDbHelper(context.applicationContext).also { instance = it }
            }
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
        // القادمون من النسخ الأحدث: جداولهم بأعمدة مختلفة، نعيد إنشاءها (الحسابات والكروبات تبقى)
        dropIfMissingColumn(db, "campaigns", "success_count")
        dropIfMissingColumn(db, "account_pages", "account_id")
        onCreate(db)
        migrateLegacyAccountsIfNeeded(db)
        migrateLegacyGroupsIfNeeded(db)
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        if (!db.isReadOnly) {
            migrateLegacyAccountsIfNeeded(db)
            migrateLegacyGroupsIfNeeded(db)
        }
    }

    private fun dropIfMissingColumn(db: SQLiteDatabase, table: String, column: String) {
        val cols = getColumnNames(db, table)
        if (cols.isNotEmpty() && column !in cols) db.execSQL("DROP TABLE $table")
    }

    private fun getColumnNames(db: SQLiteDatabase, tableName: String): Set<String> {
        val cols = mutableSetOf<String>()
        try {
            db.rawQuery("PRAGMA table_info($tableName)", null).use { cur ->
                val nameIdx = cur.getColumnIndex("name")
                while (cur.moveToNext()) {
                    if (nameIdx >= 0) cols.add(cur.getString(nameIdx).lowercase())
                }
            }
        } catch (_: Exception) { }
        return cols
    }

    private fun migrateLegacyAccountsIfNeeded(db: SQLiteDatabase) {
        val cols = getColumnNames(db, "accounts")
        if (cols.isEmpty()) return

        if ("fb_user_id" !in cols) {
            try {
                db.execSQL("ALTER TABLE accounts ADD COLUMN fb_user_id TEXT DEFAULT ''")
                if ("fb_uid" in cols) {
                    db.execSQL("UPDATE accounts SET fb_user_id = fb_uid WHERE fb_user_id = '' OR fb_user_id IS NULL")
                }
            } catch (_: Exception) { }
        }
        if ("name" !in cols) {
            try {
                db.execSQL("ALTER TABLE accounts ADD COLUMN name TEXT DEFAULT ''")
                if ("fb_name" in cols) {
                    db.execSQL("UPDATE accounts SET name = fb_name WHERE name = '' OR name IS NULL")
                }
            } catch (_: Exception) { }
        }
        if ("note" !in cols) {
            try { db.execSQL("ALTER TABLE accounts ADD COLUMN note TEXT DEFAULT ''") } catch (_: Exception) { }
        }
        if ("status" !in cols) {
            try { db.execSQL("ALTER TABLE accounts ADD COLUMN status TEXT DEFAULT 'ready'") } catch (_: Exception) { }
        }
        if ("error_reason" !in cols) {
            try { db.execSQL("ALTER TABLE accounts ADD COLUMN error_reason TEXT DEFAULT ''") } catch (_: Exception) { }
        }
        if ("publish_personal" !in cols) {
            try { db.execSQL("ALTER TABLE accounts ADD COLUMN publish_personal INTEGER DEFAULT 1") } catch (_: Exception) { }
        }
    }

    private fun migrateLegacyGroupsIfNeeded(db: SQLiteDatabase) {
        val cols = getColumnNames(db, "groups")
        if (cols.isEmpty()) return

        if ("group_id" !in cols) {
            try { db.execSQL("ALTER TABLE groups ADD COLUMN group_id TEXT DEFAULT ''") } catch (_: Exception) { }
        }
        if ("name" !in cols) {
            try {
                db.execSQL("ALTER TABLE groups ADD COLUMN name TEXT DEFAULT ''")
                if ("group_name" in cols) {
                    db.execSQL("UPDATE groups SET name = group_name WHERE name = '' OR name IS NULL")
                }
            } catch (_: Exception) { }
        }
        if ("category" !in cols) {
            try { db.execSQL("ALTER TABLE groups ADD COLUMN category TEXT DEFAULT 'عام'") } catch (_: Exception) { }
        }
        if ("is_selected" !in cols) {
            try {
                db.execSQL("ALTER TABLE groups ADD COLUMN is_selected INTEGER DEFAULT 1")
                if ("is_enabled" in cols) {
                    db.execSQL("UPDATE groups SET is_selected = is_enabled")
                }
            } catch (_: Exception) { }
        }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    // ==================== Accounts & Pages ====================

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
            put("cookies", cookies)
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
                    fbUserId = cur.getString(1) ?: "",
                    name = cur.getString(2) ?: "",
                    note = cur.getString(3) ?: "",
                    cookies = cur.getString(4) ?: "",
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
                    fbUserId = cur.getString(1) ?: "",
                    name = cur.getString(2) ?: "",
                    note = cur.getString(3) ?: "",
                    cookies = cur.getString(4) ?: "",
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
                        fbUserId = cur.getString(1) ?: "",
                        name = cur.getString(2) ?: "",
                        note = cur.getString(3) ?: "",
                        cookies = cur.getString(4) ?: "",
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
                        groupId = cur.getString(1) ?: "",
                        name = cur.getString(2) ?: "",
                        url = cur.getString(3) ?: "",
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
                        title = cur.getString(1) ?: "",
                        postText = cur.getString(2) ?: "",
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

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
    val isEnabled: Boolean = false,
    val extraJson: String = "{}"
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
    val extraJson: String = "{}",
    val pages: List<FbPageItem> = emptyList()
)

data class FbGroupItem(
    val id: Long = 0,
    val groupId: String,
    val name: String,
    val url: String,
    val category: String = "عام",
    val isSelected: Boolean = true,
    val extraJson: String = "{}"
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
    val createdAt: String = "",
    val extraJson: String = "{}"
)

class LocalDbHelper(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "autofb_local.db"
        private const val DB_VERSION = 7

        /**
         * المخطط المركزي المرن (Single Source of Truth):
         * أي عمود يُضاف هنا مستقبلاً ينشأ تلقائياً في قاعدة بيانات المستخدم عند الفتح بدون الحاجة لرفع DB_VERSION
         * أو كتابة أوامر ALTER TABLE يدوياً، بالإضافة إلى عمود extra_json لتخزين أي خصائص جديدة دون تعديل الجداول.
         */
        private val SCHEMA_DEFINITION: Map<String, Map<String, String>> = linkedMapOf(
            "accounts" to linkedMapOf(
                "fb_user_id" to "TEXT DEFAULT ''",
                "name" to "TEXT DEFAULT ''",
                "note" to "TEXT DEFAULT ''",
                "cookies" to "TEXT DEFAULT ''",
                "status" to "TEXT DEFAULT 'ready'",
                "error_reason" to "TEXT DEFAULT ''",
                "publish_personal" to "INTEGER DEFAULT 1",
                "extra_json" to "TEXT DEFAULT '{}'"
            ),
            "account_pages" to linkedMapOf(
                "account_id" to "INTEGER DEFAULT 0",
                "page_id" to "TEXT DEFAULT ''",
                "page_name" to "TEXT DEFAULT ''",
                "is_enabled" to "INTEGER DEFAULT 0",
                "extra_json" to "TEXT DEFAULT '{}'"
            ),
            "groups" to linkedMapOf(
                "group_id" to "TEXT DEFAULT ''",
                "name" to "TEXT DEFAULT ''",
                "url" to "TEXT DEFAULT ''",
                "category" to "TEXT DEFAULT 'عام'",
                "is_selected" to "INTEGER DEFAULT 1",
                "extra_json" to "TEXT DEFAULT '{}'"
            ),
            "campaigns" to linkedMapOf(
                "title" to "TEXT DEFAULT 'حملة نشر'",
                "post_text" to "TEXT DEFAULT ''",
                "media_paths" to "TEXT DEFAULT '[]'",
                "interval_seconds" to "INTEGER DEFAULT 30",
                "status" to "TEXT DEFAULT 'idle'",
                "success_count" to "INTEGER DEFAULT 0",
                "fail_count" to "INTEGER DEFAULT 0",
                "created_at" to "TEXT DEFAULT ''",
                "extra_json" to "TEXT DEFAULT '{}'"
            ),
            "publish_logs" to linkedMapOf(
                "campaign_id" to "INTEGER DEFAULT 0",
                "account_name" to "TEXT DEFAULT ''",
                "identity_name" to "TEXT DEFAULT ''",
                "group_name" to "TEXT DEFAULT ''",
                "status" to "TEXT DEFAULT ''",
                "message" to "TEXT DEFAULT ''",
                "created_at" to "TEXT DEFAULT ''",
                "extra_json" to "TEXT DEFAULT '{}'"
            )
        )

        private val LEGACY_COLUMN_ALIASES: Map<String, Map<String, String>> = mapOf(
            "accounts" to mapOf(
                "fb_user_id" to "fb_uid",
                "name" to "fb_name"
            ),
            "groups" to mapOf(
                "name" to "group_name",
                "is_selected" to "is_enabled"
            ),
            "campaigns" to mapOf(
                "title" to "name",
                "post_text" to "text"
            )
        )

        @Volatile
        private var instance: LocalDbHelper? = null

        fun getInstance(context: Context): LocalDbHelper {
            return instance ?: synchronized(this) {
                instance ?: LocalDbHelper(context.applicationContext).also { instance = it }
            }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        syncSchemaAutomatically(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        syncSchemaAutomatically(db)
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        if (!db.isReadOnly) {
            syncSchemaAutomatically(db)
        }
    }

    /**
     * محرك المزامنة الذاتية التلقائية للجداول والأعمدة:
     * يفحص كل جدول في SCHEMA_DEFINITION وينشئه أو يضيف أي عمود جديد مفقود تلقائياً.
     */
    private fun syncSchemaAutomatically(db: SQLiteDatabase) {
        for ((tableName, columnsMap) in SCHEMA_DEFINITION) {
            val colsSql = columnsMap.entries.joinToString(", ") { (col, def) -> "$col $def" }
            runCatching {
                db.execSQL("CREATE TABLE IF NOT EXISTS $tableName (id INTEGER PRIMARY KEY AUTOINCREMENT, $colsSql)")
            }

            val existingCols = getExistingColumns(db, tableName)
            val aliases = LEGACY_COLUMN_ALIASES[tableName].orEmpty()

            for ((colName, colDef) in columnsMap) {
                if (colName.lowercase() !in existingCols) {
                    runCatching {
                        db.execSQL("ALTER TABLE $tableName ADD COLUMN $colName $colDef")
                    }
                    val oldAlias = aliases[colName]
                    if (oldAlias != null && oldAlias.lowercase() in existingCols) {
                        runCatching {
                            db.execSQL("UPDATE $tableName SET $colName = $oldAlias WHERE $colName IS NULL OR $colName = ''")
                        }
                    }
                }
            }
        }
    }

    private fun getExistingColumns(db: SQLiteDatabase, tableName: String): Set<String> {
        val cols = mutableSetOf<String>()
        runCatching {
            db.rawQuery("PRAGMA table_info($tableName)", null).use { cur ->
                val nameIdx = cur.getColumnIndex("name")
                while (cur.moveToNext()) {
                    if (nameIdx >= 0) cols.add(cur.getString(nameIdx).lowercase())
                }
            }
        }
        return cols
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    // ==================== Extra JSON Helpers (لتوسعة أي ميزة دون تعديل الجداول) ====================

    fun setRowExtraField(tableName: String, rowId: Long, key: String, value: Any?) {
        if (tableName !in SCHEMA_DEFINITION) return
        val currentJson = readableDatabase.rawQuery(
            "SELECT extra_json FROM $tableName WHERE id = ? LIMIT 1",
            arrayOf(rowId.toString())
        ).use { cur ->
            if (cur.moveToFirst()) cur.getString(0) ?: "{}" else "{}"
        }
        val obj = runCatching { JSONObject(currentJson) }.getOrDefault(JSONObject())
        if (value == null) obj.remove(key) else obj.put(key, value)
        val cv = ContentValues().apply { put("extra_json", obj.toString()) }
        writableDatabase.update(tableName, cv, "id = ?", arrayOf(rowId.toString()))
    }

    fun getRowExtraObject(tableName: String, rowId: Long): JSONObject {
        if (tableName !in SCHEMA_DEFINITION) return JSONObject()
        val raw = readableDatabase.rawQuery(
            "SELECT extra_json FROM $tableName WHERE id = ? LIMIT 1",
            arrayOf(rowId.toString())
        ).use { cur ->
            if (cur.moveToFirst()) cur.getString(0) ?: "{}" else "{}"
        }
        return runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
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
            cv.put("extra_json", "{}")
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
                oldStates[cur.getString(0) ?: ""] = cur.getInt(1) == 1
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
                    put("extra_json", "{}")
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
            "SELECT id, account_id, page_id, page_name, is_enabled, extra_json FROM account_pages WHERE account_id = ? ORDER BY id ASC",
            arrayOf(accountId.toString())
        ).use { cur ->
            while (cur.moveToNext()) {
                list.add(
                    FbPageItem(
                        id = cur.getLong(0),
                        accountId = cur.getLong(1),
                        pageId = cur.getString(2) ?: "",
                        pageName = cur.getString(3) ?: "",
                        isEnabled = cur.getInt(4) == 1,
                        extraJson = cur.getString(5) ?: "{}"
                    )
                )
            }
        }
        return list
    }

    fun getAccountByFbId(fbUserId: String): FbAccountItem? {
        readableDatabase.rawQuery(
            "SELECT id, fb_user_id, name, note, cookies, status, error_reason, publish_personal, extra_json FROM accounts WHERE fb_user_id = ? LIMIT 1",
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
                    extraJson = cur.getString(8) ?: "{}",
                    pages = getPagesForAccount(id)
                )
            }
        }
        return null
    }

    fun getAccountById(accountId: Long): FbAccountItem? {
        readableDatabase.rawQuery(
            "SELECT id, fb_user_id, name, note, cookies, status, error_reason, publish_personal, extra_json FROM accounts WHERE id = ? LIMIT 1",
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
                    extraJson = cur.getString(8) ?: "{}",
                    pages = getPagesForAccount(id)
                )
            }
        }
        return null
    }

    fun getAllAccounts(): List<FbAccountItem> {
        val list = mutableListOf<FbAccountItem>()
        readableDatabase.rawQuery(
            "SELECT id, fb_user_id, name, note, cookies, status, error_reason, publish_personal, extra_json FROM accounts ORDER BY id ASC",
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
                        extraJson = cur.getString(8) ?: "{}",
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
            cv.put("extra_json", "{}")
            writableDatabase.insert("groups", null, cv)
        }
    }

    fun getAllGroups(): List<FbGroupItem> {
        val list = mutableListOf<FbGroupItem>()
        readableDatabase.rawQuery(
            "SELECT id, group_id, name, url, category, is_selected, extra_json FROM groups ORDER BY id DESC",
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
                        isSelected = cur.getInt(5) == 1,
                        extraJson = cur.getString(6) ?: "{}"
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

    fun insertCampaign(
        title: String,
        postText: String,
        mediaPaths: List<String>,
        intervalSeconds: Int,
        extraJson: String = "{}"
    ): Long {
        val arr = JSONArray()
        mediaPaths.forEach { arr.put(it) }
        val cv = ContentValues().apply {
            put("title", title)
            put("post_text", postText)
            put("media_paths", arr.toString())
            put("interval_seconds", intervalSeconds)
            put("status", "running")
            put("created_at", System.currentTimeMillis().toString())
            put("extra_json", extraJson)
        }
        return writableDatabase.insert("campaigns", null, cv)
    }

    fun getAllCampaigns(): List<CampaignItem> {
        val list = mutableListOf<CampaignItem>()
        readableDatabase.rawQuery(
            "SELECT id, title, post_text, media_paths, interval_seconds, status, success_count, fail_count, created_at, extra_json FROM campaigns ORDER BY id DESC",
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
                        createdAt = cur.getString(8) ?: "",
                        extraJson = cur.getString(9) ?: "{}"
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
        message: String,
        extraJson: String = "{}"
    ) {
        val cv = ContentValues().apply {
            put("campaign_id", campaignId)
            put("account_name", accountName)
            put("identity_name", identityName)
            put("group_name", groupName)
            put("status", status)
            put("message", message)
            put("created_at", System.currentTimeMillis().toString())
            put("extra_json", extraJson)
        }
        writableDatabase.insert("publish_logs", null, cv)
    }

    fun getLogsForCampaign(campaignId: Long): List<JSONObject> {
        val list = mutableListOf<JSONObject>()
        readableDatabase.rawQuery(
            "SELECT account_name, identity_name, group_name, status, message, created_at, extra_json FROM publish_logs WHERE campaign_id = ? ORDER BY id DESC",
            arrayOf(campaignId.toString())
        ).use { cur ->
            while (cur.moveToNext()) {
                list.add(
                    JSONObject().apply {
                        put("account_name", cur.getString(0) ?: "")
                        put("identity_name", cur.getString(1) ?: "")
                        put("group_name", cur.getString(2) ?: "")
                        put("status", cur.getString(3) ?: "")
                        put("message", cur.getString(4) ?: "")
                        put("created_at", cur.getString(5) ?: "")
                        put("extra_json", cur.getString(6) ?: "{}")
                    }
                )
            }
        }
        return list
    }
}

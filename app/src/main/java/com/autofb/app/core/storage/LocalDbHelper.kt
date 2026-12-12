package com.autofb.app.core.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

data class FbPageItem(
    val id: Long,
    val accountDbId: Long,
    val pageId: String,
    val pageName: String,
    val isEnabled: Boolean
)

data class FbAccountItem(
    val id: Long,
    val fbUserId: String,
    val name: String,
    val note: String,
    val cookies: String,
    val status: String,
    val errorReason: String,
    val publishPersonal: Boolean,
    val pages: List<FbPageItem> = emptyList()
)

data class FbGroupItem(
    val id: Long,
    val groupId: String,
    val name: String,
    val url: String,
    val category: String,
    val isSelected: Boolean
)

data class CampaignItem(
    val id: Long,
    val title: String,
    val postText: String,
    val mediaPathsJson: String,
    val intervalSeconds: Int,
    val status: String,
    val sentCount: Int,
    val failedCount: Int,
    val totalTarget: Int,
    val extraJson: String,
    val createdAt: Long
) {
    val successCount: Int get() = sentCount
    val failCount: Int get() = failedCount
}

class LocalDbHelper(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "autofb_local.db"
        private const val DB_VERSION = 7

        @Volatile
        private var instance: LocalDbHelper? = null

        var lastDbError: String = ""

        fun getInstance(context: Context): LocalDbHelper {
            return instance ?: synchronized(this) {
                instance ?: LocalDbHelper(context).also { instance = it }
            }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        createTables(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        createTables(db)
        migrateAllTables(db)
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        createTables(db)
        migrateAllTables(db)
    }

    private fun createTables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS accounts (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                fb_user_id TEXT UNIQUE,
                name TEXT,
                note TEXT DEFAULT '',
                cookies TEXT,
                status TEXT DEFAULT 'ready',
                error_reason TEXT DEFAULT '',
                publish_personal INTEGER DEFAULT 1,
                created_at INTEGER DEFAULT 0
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS account_pages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                account_db_id INTEGER DEFAULT 0,
                page_id TEXT DEFAULT '',
                page_name TEXT DEFAULT '',
                is_enabled INTEGER DEFAULT 1
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS groups (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                group_id TEXT UNIQUE,
                name TEXT,
                url TEXT,
                category TEXT DEFAULT 'عام',
                is_selected INTEGER DEFAULT 1
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS campaigns (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT,
                post_text TEXT,
                media_paths TEXT DEFAULT '[]',
                interval_seconds INTEGER DEFAULT 30,
                status TEXT DEFAULT 'running',
                sent_count INTEGER DEFAULT 0,
                failed_count INTEGER DEFAULT 0,
                total_target INTEGER DEFAULT 0,
                extra_json TEXT DEFAULT '{}',
                created_at INTEGER DEFAULT 0
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS campaign_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                campaign_id INTEGER,
                account_name TEXT,
                identity_name TEXT DEFAULT '',
                group_name TEXT,
                status TEXT,
                message TEXT,
                timestamp INTEGER
            )
            """.trimIndent()
        )
    }

    private data class ColumnMeta(
        val name: String,
        val type: String,
        val notNull: Boolean,
        val defaultValue: String?,
        val primaryKey: Boolean
    )

    private fun getTableSchema(db: SQLiteDatabase, table: String): List<ColumnMeta> {
        val list = mutableListOf<ColumnMeta>()
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            val nameIdx = c.getColumnIndex("name")
            val typeIdx = c.getColumnIndex("type")
            val notNullIdx = c.getColumnIndex("notnull")
            val dfltIdx = c.getColumnIndex("dflt_value")
            val pkIdx = c.getColumnIndex("pk")
            while (c.moveToNext()) {
                val colName = if (nameIdx >= 0) c.getString(nameIdx) ?: "" else ""
                if (colName.isNotEmpty()) {
                    list.add(
                        ColumnMeta(
                            name = colName,
                            type = if (typeIdx >= 0) (c.getString(typeIdx) ?: "").uppercase() else "",
                            notNull = if (notNullIdx >= 0) c.getInt(notNullIdx) == 1 else false,
                            defaultValue = if (dfltIdx >= 0) c.getString(dfltIdx) else null,
                            primaryKey = if (pkIdx >= 0) c.getInt(pkIdx) > 0 else false
                        )
                    )
                }
            }
        }
        return list
    }

    private fun getExistingColumns(db: SQLiteDatabase, table: String): Set<String> {
        return getTableSchema(db, table).map { it.name.lowercase() }.toSet()
    }

    private fun ensureColumn(db: SQLiteDatabase, table: String, colName: String, colDef: String) {
        val existing = getExistingColumns(db, table)
        if (!existing.contains(colName.lowercase())) {
            runCatching {
                db.execSQL("ALTER TABLE $table ADD COLUMN $colName $colDef")
            }
        }
    }

    private fun migrateAllTables(db: SQLiteDatabase) {
        ensureColumn(db, "accounts", "fb_user_id", "TEXT")
        ensureColumn(db, "accounts", "name", "TEXT DEFAULT ''")
        ensureColumn(db, "accounts", "note", "TEXT DEFAULT ''")
        ensureColumn(db, "accounts", "cookies", "TEXT DEFAULT ''")
        ensureColumn(db, "accounts", "status", "TEXT DEFAULT 'ready'")
        ensureColumn(db, "accounts", "error_reason", "TEXT DEFAULT ''")
        ensureColumn(db, "accounts", "publish_personal", "INTEGER DEFAULT 1")
        ensureColumn(db, "accounts", "created_at", "INTEGER DEFAULT 0")

        val pageColsBefore = getExistingColumns(db, "account_pages")
        ensureColumn(db, "account_pages", "account_db_id", "INTEGER DEFAULT 0")
        ensureColumn(db, "account_pages", "page_id", "TEXT DEFAULT ''")
        ensureColumn(db, "account_pages", "page_name", "TEXT DEFAULT ''")
        ensureColumn(db, "account_pages", "is_enabled", "INTEGER DEFAULT 1")
        if (pageColsBefore.contains("account_id")) {
            runCatching {
                db.execSQL("UPDATE account_pages SET account_db_id = account_id WHERE account_db_id IS NULL OR account_db_id = 0")
            }
        }

        ensureColumn(db, "groups", "category", "TEXT DEFAULT 'عام'")
        ensureColumn(db, "groups", "is_selected", "INTEGER DEFAULT 1")

        ensureColumn(db, "campaigns", "title", "TEXT DEFAULT ''")
        ensureColumn(db, "campaigns", "post_text", "TEXT DEFAULT ''")
        ensureColumn(db, "campaigns", "media_paths", "TEXT DEFAULT '[]'")
        ensureColumn(db, "campaigns", "interval_seconds", "INTEGER DEFAULT 30")
        ensureColumn(db, "campaigns", "status", "TEXT DEFAULT 'running'")
        ensureColumn(db, "campaigns", "sent_count", "INTEGER DEFAULT 0")
        ensureColumn(db, "campaigns", "failed_count", "INTEGER DEFAULT 0")
        ensureColumn(db, "campaigns", "total_target", "INTEGER DEFAULT 0")
        ensureColumn(db, "campaigns", "extra_json", "TEXT DEFAULT '{}'")
        ensureColumn(db, "campaigns", "created_at", "INTEGER DEFAULT 0")

        ensureColumn(db, "campaign_logs", "account_name", "TEXT DEFAULT ''")
        ensureColumn(db, "campaign_logs", "identity_name", "TEXT DEFAULT ''")
        ensureColumn(db, "campaign_logs", "group_name", "TEXT DEFAULT ''")
        ensureColumn(db, "campaign_logs", "status", "TEXT DEFAULT 'sent'")
        ensureColumn(db, "campaign_logs", "message", "TEXT DEFAULT ''")
        ensureColumn(db, "campaign_logs", "timestamp", "INTEGER DEFAULT 0")
    }

    // ==================== Extra JSON Helpers ====================

    fun getRowExtraObject(table: String, rowId: Long): JSONObject {
        val safeTable = table.filter { it.isLetterOrDigit() || it == '_' }
        if (safeTable.isEmpty()) return JSONObject()
        return runCatching {
            val cols = getExistingColumns(readableDatabase, safeTable)
            if (!cols.contains("extra_json")) return@runCatching JSONObject()
            readableDatabase.rawQuery(
                "SELECT extra_json FROM $safeTable WHERE id = ? LIMIT 1",
                arrayOf(rowId.toString())
            ).use { c ->
                if (c.moveToFirst()) {
                    val raw = c.getString(0) ?: "{}"
                    return@runCatching JSONObject(raw)
                }
            }
            JSONObject()
        }.getOrDefault(JSONObject())
    }

    fun setRowExtraField(table: String, rowId: Long, key: String, value: Any?) {
        val safeTable = table.filter { it.isLetterOrDigit() || it == '_' }
        if (safeTable.isEmpty()) return
        runCatching {
            val db = writableDatabase
            ensureColumn(db, safeTable, "extra_json", "TEXT DEFAULT '{}'")
            val obj = getRowExtraObject(safeTable, rowId)
            if (value == null) {
                obj.remove(key)
            } else {
                obj.put(key, value)
            }
            val cv = ContentValues().apply { put("extra_json", obj.toString()) }
            db.update(safeTable, cv, "id = ?", arrayOf(rowId.toString()))
        }
    }

    // ==================== Accounts & Pages ====================

    fun upsertAccount(
        fbUserId: String,
        name: String,
        cookies: String,
        note: String = "",
        pages: List<Pair<String, String>> = emptyList()
    ): Long {
        val db = writableDatabase
        val existingId = getAccountDbIdByFbUserId(fbUserId)
        val values = ContentValues().apply {
            put("fb_user_id", fbUserId)
            put("name", name)
            put("cookies", cookies)
            if (note.isNotBlank()) put("note", note)
            put("status", "ready")
            put("error_reason", "")
        }

        val accId = if (existingId > 0) {
            db.update("accounts", values, "id = ?", arrayOf(existingId.toString()))
            existingId
        } else {
            values.put("publish_personal", 1)
            values.put("created_at", System.currentTimeMillis())
            db.insert("accounts", null, values)
        }

        if (accId > 0) {
            syncAccountPages(accId, pages)
        }
        return accId
    }

    fun updateAccountById(
        accountId: Long,
        fbUserId: String,
        name: String,
        cookies: String,
        note: String = "",
        pages: List<Pair<String, String>> = emptyList()
    ) {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("fb_user_id", fbUserId)
            put("name", name)
            put("cookies", cookies)
            if (note.isNotBlank()) put("note", note)
            put("status", "ready")
            put("error_reason", "")
        }
        db.update("accounts", values, "id = ?", arrayOf(accountId.toString()))
        syncAccountPages(accountId, pages)
    }

    fun syncAccountPages(accountDbId: Long, pages: List<Pair<String, String>>) {
        val db = writableDatabase
        val pageCols = getExistingColumns(db, "account_pages")
        val existingStates = mutableMapOf<String, Int>()
        db.rawQuery(
            "SELECT page_id, is_enabled FROM account_pages WHERE account_db_id = ?",
            arrayOf(accountDbId.toString())
        ).use { c ->
            while (c.moveToNext()) {
                existingStates[c.getString(0) ?: ""] = c.getInt(1)
            }
        }

        db.delete("account_pages", "account_db_id = ?", arrayOf(accountDbId.toString()))
        for ((pid, pname) in pages) {
            val enabled = existingStates[pid] ?: 1
            val cv = ContentValues().apply {
                put("account_db_id", accountDbId)
                if (pageCols.contains("account_id")) put("account_id", accountDbId)
                put("page_id", pid)
                put("page_name", pname)
                put("is_enabled", enabled)
            }
            db.insert("account_pages", null, cv)
        }
    }

    fun replaceAccountPages(accountDbId: Long, pages: List<Pair<String, String>>) {
        syncAccountPages(accountDbId, pages)
    }

    fun setAccountPublishPersonal(accountId: Long, enabled: Boolean) {
        val cv = ContentValues().apply { put("publish_personal", if (enabled) 1 else 0) }
        writableDatabase.update("accounts", cv, "id = ?", arrayOf(accountId.toString()))
    }

    fun setPageEnabled(pageDbId: Long, enabled: Boolean) {
        val cv = ContentValues().apply { put("is_enabled", if (enabled) 1 else 0) }
        writableDatabase.update("account_pages", cv, "id = ?", arrayOf(pageDbId.toString()))
    }

    fun updateAccountNote(accountId: Long, note: String) {
        val cv = ContentValues().apply { put("note", note.trim()) }
        writableDatabase.update("accounts", cv, "id = ?", arrayOf(accountId.toString()))
    }

    fun markAccountNeedsUpdate(accountId: Long, reason: String) {
        val cv = ContentValues().apply {
            put("status", "needs_update")
            put("error_reason", reason)
        }
        writableDatabase.update("accounts", cv, "id = ?", arrayOf(accountId.toString()))
    }

    fun deleteAccount(accountId: Long) {
        val db = writableDatabase
        db.delete("account_pages", "account_db_id = ?", arrayOf(accountId.toString()))
        db.delete("accounts", "id = ?", arrayOf(accountId.toString()))
    }

    fun getAccountDbIdByFbUserId(fbUserId: String): Long {
        readableDatabase.rawQuery(
            "SELECT id FROM accounts WHERE fb_user_id = ? LIMIT 1",
            arrayOf(fbUserId)
        ).use { c ->
            if (c.moveToFirst()) return c.getLong(0)
        }
        return -1L
    }

    fun getAccountByFbId(fbUserId: String): FbAccountItem? {
        return getAllAccounts().firstOrNull { it.fbUserId == fbUserId }
    }

    fun getAccountsCount(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM accounts", null).use { c ->
            if (c.moveToFirst()) return c.getInt(0)
        }
        return 0
    }

    fun getPagesForAccount(accountDbId: Long): List<FbPageItem> {
        val list = mutableListOf<FbPageItem>()
        migrateAllTables(writableDatabase)
        readableDatabase.rawQuery(
            "SELECT id, account_db_id, page_id, page_name, is_enabled FROM account_pages WHERE account_db_id = ? ORDER BY id ASC",
            arrayOf(accountDbId.toString())
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    FbPageItem(
                        id = c.getLong(0),
                        accountDbId = c.getLong(1),
                        pageId = c.getString(2) ?: "",
                        pageName = c.getString(3) ?: "",
                        isEnabled = c.getInt(4) == 1
                    )
                )
            }
        }
        return list
    }

    fun getAllAccounts(): List<FbAccountItem> {
        val list = mutableListOf<FbAccountItem>()
        val db = readableDatabase
        migrateAllTables(writableDatabase)
        db.rawQuery(
            "SELECT id, fb_user_id, name, note, cookies, status, error_reason, publish_personal FROM accounts ORDER BY id ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                list.add(
                    FbAccountItem(
                        id = id,
                        fbUserId = c.getString(1) ?: "",
                        name = c.getString(2) ?: "حساب فيسبوك",
                        note = c.getString(3) ?: "",
                        cookies = c.getString(4) ?: "",
                        status = c.getString(5) ?: "ready",
                        errorReason = c.getString(6) ?: "",
                        publishPersonal = c.getInt(7) == 1,
                        pages = getPagesForAccount(id)
                    )
                )
            }
        }
        return list
    }

    fun getAccountById(accountId: Long): FbAccountItem? {
        return getAllAccounts().firstOrNull { it.id == accountId }
    }

    // ==================== Groups ====================

    fun insertOrUpdateGroup(groupId: String, name: String, url: String, category: String = "عام") {
        val db = writableDatabase
        val cv = ContentValues().apply {
            put("group_id", groupId)
            put("name", name)
            put("url", url)
            put("category", category)
            put("is_selected", 1)
        }
        val updated = db.update("groups", cv, "group_id = ?", arrayOf(groupId))
        if (updated == 0) {
            db.insert("groups", null, cv)
        }
    }

    fun getAllGroups(): List<FbGroupItem> {
        val list = mutableListOf<FbGroupItem>()
        readableDatabase.rawQuery(
            "SELECT id, group_id, name, url, category, is_selected FROM groups ORDER BY id DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    FbGroupItem(
                        id = c.getLong(0),
                        groupId = c.getString(1) ?: "",
                        name = c.getString(2) ?: "",
                        url = c.getString(3) ?: "",
                        category = c.getString(4) ?: "عام",
                        isSelected = c.getInt(5) == 1
                    )
                )
            }
        }
        return list
    }

    fun getSelectedGroups(): List<FbGroupItem> = getAllGroups().filter { it.isSelected }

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
        val db = writableDatabase
        createTables(db)
        migrateAllTables(db)
        val schema = getTableSchema(db, "campaigns")
        val now = System.currentTimeMillis()
        val mediaJson = JSONArray(mediaPaths).toString()
        val intervalMins = (intervalSeconds / 60).coerceAtLeast(1)

        var totalTasks = 0
        runCatching {
            val obj = JSONObject(extraJson)
            totalTasks = obj.optJSONArray("remaining_tasks")?.length() ?: 0
        }

        val cv = ContentValues()
        for (col in schema) {
            if (col.primaryKey) continue
            val key = col.name
            val lower = key.lowercase()

            when {
                lower in listOf("title", "name", "campaign_name", "campaign_title") ->
                    cv.put(key, title)

                lower in listOf("post_text", "text", "content", "body", "message", "post_content") ->
                    cv.put(key, postText)

                lower in listOf("media_paths", "media_json", "media", "images", "attachments", "media_uris") ->
                    cv.put(key, mediaJson)

                lower in listOf("interval_seconds", "delay_seconds", "wait_seconds") ->
                    cv.put(key, intervalSeconds)

                lower in listOf("interval_min", "interval_minutes", "delay_min", "min_delay", "max_delay") ->
                    cv.put(key, intervalMins)

                lower in listOf("status", "state") ->
                    cv.put(key, "running")

                lower in listOf("sent_count", "success_count", "published_count", "completed_count") ->
                    cv.put(key, 0)

                lower in listOf("failed_count", "fail_count", "error_count") ->
                    cv.put(key, 0)

                lower in listOf("total_target", "total_count", "target_count", "total_posts") ->
                    cv.put(key, totalTasks)

                lower in listOf("extra_json", "meta_json", "config_json", "settings_json", "tasks_json") ->
                    cv.put(key, extraJson)

                lower in listOf("created_at", "updated_at", "timestamp", "start_time") ->
                    cv.put(key, now)

                col.notNull && col.defaultValue == null -> {
                    val t = col.type
                    when {
                        t.contains("INT") -> cv.put(key, 0)
                        t.contains("REAL") || t.contains("FLOA") || t.contains("DOUB") -> cv.put(key, 0.0)
                        lower.endsWith("_json") || lower.contains("list") || lower.contains("array") -> cv.put(key, "[]")
                        else -> cv.put(key, "")
                    }
                }
            }
        }

        return try {
            lastDbError = ""
            db.insertOrThrow("campaigns", null, cv)
        } catch (e: Throwable) {
            lastDbError = e.message ?: e.toString()
            -1L
        }
    }

    fun getAllCampaigns(): List<CampaignItem> {
        val list = mutableListOf<CampaignItem>()
        val db = readableDatabase
        migrateAllTables(writableDatabase)
        db.rawQuery(
            "SELECT id, title, post_text, media_paths, interval_seconds, status, sent_count, failed_count, total_target, extra_json, created_at FROM campaigns ORDER BY id DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    CampaignItem(
                        id = c.getLong(0),
                        title = c.getString(1) ?: "حملة نشر",
                        postText = c.getString(2) ?: "",
                        mediaPathsJson = c.getString(3) ?: "[]",
                        intervalSeconds = c.getInt(4).coerceAtLeast(5),
                        status = c.getString(5) ?: "completed",
                        sentCount = c.getInt(6),
                        failedCount = c.getInt(7),
                        totalTarget = c.getInt(8),
                        extraJson = c.getString(9) ?: "{}",
                        createdAt = c.getLong(10)
                    )
                )
            }
        }
        return list
    }

    fun getCampaignById(campaignId: Long): CampaignItem? {
        return getAllCampaigns().firstOrNull { it.id == campaignId }
    }

    fun updateCampaignStatus(campaignId: Long, status: String) {
        val cv = ContentValues().apply { put("status", status) }
        writableDatabase.update("campaigns", cv, "id = ?", arrayOf(campaignId.toString()))
    }

    fun updateCampaignProgress(
        campaignId: Long,
        status: String,
        successCount: Int,
        failCount: Int
    ) {
        val cv = ContentValues().apply {
            put("status", status)
            put("sent_count", successCount)
            put("failed_count", failCount)
        }
        writableDatabase.update("campaigns", cv, "id = ?", arrayOf(campaignId.toString()))
    }

    fun updateCampaignDetails(
        campaignId: Long,
        title: String,
        postText: String,
        intervalSeconds: Int,
        extraJson: String
    ) {
        val cv = ContentValues().apply {
            put("title", title)
            put("post_text", postText)
            put("interval_seconds", intervalSeconds)
            put("extra_json", extraJson)
        }
        writableDatabase.update("campaigns", cv, "id = ?", arrayOf(campaignId.toString()))
    }

    fun updateCampaignExtra(campaignId: Long, extraJson: String) {
        val cv = ContentValues().apply { put("extra_json", extraJson) }
        writableDatabase.update("campaigns", cv, "id = ?", arrayOf(campaignId.toString()))
    }

    fun incrementCampaignProgress(campaignId: Long, success: Boolean, totalTarget: Int = 0) {
        val db = writableDatabase
        val col = if (success) "sent_count" else "failed_count"
        db.execSQL("UPDATE campaigns SET $col = $col + 1 WHERE id = ?", arrayOf(campaignId))
        if (totalTarget > 0) {
            db.execSQL("UPDATE campaigns SET total_target = ? WHERE id = ?", arrayOf(totalTarget, campaignId))
        }
    }

    fun deleteCampaign(campaignId: Long) {
        val db = writableDatabase
        db.delete("campaign_logs", "campaign_id = ?", arrayOf(campaignId.toString()))
        db.delete("campaigns", "id = ?", arrayOf(campaignId.toString()))
    }

    fun insertCampaignLog(
        campaignId: Long,
        accountName: String,
        groupName: String,
        status: String,
        message: String,
        identityName: String = ""
    ) {
        val db = writableDatabase
        ensureColumn(db, "campaign_logs", "identity_name", "TEXT DEFAULT ''")
        val cv = ContentValues().apply {
            put("campaign_id", campaignId)
            put("account_name", accountName)
            put("identity_name", identityName)
            put("group_name", groupName)
            put("status", status)
            put("message", message)
            put("timestamp", System.currentTimeMillis())
        }
        db.insert("campaign_logs", null, cv)
    }

    fun addPublishLog(
        campaignId: Long,
        accountName: String,
        groupName: String,
        status: String,
        message: String
    ) {
        insertCampaignLog(campaignId, accountName, groupName, status, message, "")
    }

    fun addPublishLog(
        campaignId: Long,
        accountName: String,
        identityName: String,
        groupName: String,
        status: String,
        message: String
    ) {
        insertCampaignLog(campaignId, accountName, groupName, status, message, identityName)
    }

    fun getLogsForCampaign(campaignId: Long): List<JSONObject> {
        val list = mutableListOf<JSONObject>()
        migrateAllTables(writableDatabase)
        readableDatabase.rawQuery(
            "SELECT id, campaign_id, account_name, identity_name, group_name, status, message, timestamp FROM campaign_logs WHERE campaign_id = ? ORDER BY id DESC",
            arrayOf(campaignId.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val obj = JSONObject().apply {
                    put("id", c.getLong(0))
                    put("campaign_id", c.getLong(1))
                    put("account_name", c.getString(2) ?: "")
                    put("identity_name", c.getString(3) ?: "")
                    put("group_name", c.getString(4) ?: "")
                    put("status", c.getString(5) ?: "sent")
                    put("message", c.getString(6) ?: "")
                    put("timestamp", c.getLong(7))
                }
                list.add(obj)
            }
        }
        return list
    }
}

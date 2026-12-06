package com.autofb.app.core.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class FbAccount(
    val id: Long,
    val fbUid: String,
    val fbName: String,
    val cookies: String,
    val status: String,
    val statusReason: String
)

data class FbGroup(
    val id: Long,
    val accountId: Long,
    val groupUrl: String,
    val groupName: String,
    val sourceType: String,
    val isEnabled: Boolean
)

data class CampaignItem(
    val id: Long,
    val name: String,
    val postText: String,
    val linkUrl: String,
    val mediaUri: String,
    val intervalMinutes: Int,
    val cooldownEvery: Int,
    val cooldownMinutes: Int,
    val status: String,
    val totalTasks: Int,
    val successCount: Int,
    val failedCount: Int
)

data class CampaignTaskItem(
    val id: Long,
    val campaignId: Long,
    val assignedAccountId: Long,
    val groupUrl: String,
    val groupName: String
)

data class CampaignTaskDetail(
    val id: Long,
    val groupUrl: String,
    val groupName: String,
    val status: String,
    val postUrl: String,
    val note: String
)

class LocalDbHelper(context: Context) : SQLiteOpenHelper(context, "autofb_local.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS accounts (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                fb_uid TEXT UNIQUE NOT NULL,
                fb_name TEXT NOT NULL,
                cookies TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT 'active',
                status_reason TEXT DEFAULT '',
                created_at INTEGER NOT NULL
            )
        """)

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS groups (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                account_id INTEGER DEFAULT 0,
                group_url TEXT NOT NULL,
                group_name TEXT NOT NULL,
                source_type TEXT NOT NULL DEFAULT 'account',
                is_enabled INTEGER NOT NULL DEFAULT 1,
                created_at INTEGER NOT NULL,
                UNIQUE(group_url, source_type)
            )
        """)

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS campaigns (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                content_type TEXT NOT NULL,
                post_text TEXT DEFAULT '',
                link_url TEXT DEFAULT '',
                media_uri TEXT DEFAULT '',
                account_ids TEXT NOT NULL,
                batch_size INTEGER NOT NULL DEFAULT 5,
                interval_minutes INTEGER NOT NULL DEFAULT 5,
                cooldown_every INTEGER NOT NULL DEFAULT 0,
                cooldown_minutes INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL DEFAULT 'running',
                total_tasks INTEGER NOT NULL DEFAULT 0,
                success_count INTEGER NOT NULL DEFAULT 0,
                failed_count INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL
            )
        """)

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS campaign_tasks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                campaign_id INTEGER NOT NULL,
                assigned_account_id INTEGER NOT NULL,
                group_url TEXT NOT NULL,
                group_name TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT 'pending',
                post_url TEXT DEFAULT '',
                note TEXT DEFAULT '',
                executed_at INTEGER DEFAULT 0
            )
        """)

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS error_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                account_name TEXT DEFAULT '',
                campaign_name TEXT DEFAULT '',
                group_name TEXT DEFAULT '',
                reason TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
        """)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun upsertAccount(fbUid: String, fbName: String, cookies: String) {
        val cv = ContentValues().apply {
            put("fb_uid", fbUid)
            put("fb_name", fbName)
            put("cookies", cookies)
            put("status", "active")
            put("status_reason", "")
            put("created_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("accounts", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getAllAccounts(): List<FbAccount> {
        val list = mutableListOf<FbAccount>()
        readableDatabase.rawQuery("SELECT * FROM accounts ORDER BY id DESC", null).use { c ->
            while (c.moveToNext()) {
                list.add(
                    FbAccount(
                        c.getLong(c.getColumnIndexOrThrow("id")),
                        c.getString(c.getColumnIndexOrThrow("fb_uid")),
                        c.getString(c.getColumnIndexOrThrow("fb_name")),
                        c.getString(c.getColumnIndexOrThrow("cookies")),
                        c.getString(c.getColumnIndexOrThrow("status")),
                        c.getString(c.getColumnIndexOrThrow("status_reason"))
                    )
                )
            }
        }
        return list
    }

    fun getAccountById(id: Long): FbAccount? {
        readableDatabase.rawQuery("SELECT * FROM accounts WHERE id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) {
                return FbAccount(
                    c.getLong(c.getColumnIndexOrThrow("id")),
                    c.getString(c.getColumnIndexOrThrow("fb_uid")),
                    c.getString(c.getColumnIndexOrThrow("fb_name")),
                    c.getString(c.getColumnIndexOrThrow("cookies")),
                    c.getString(c.getColumnIndexOrThrow("status")),
                    c.getString(c.getColumnIndexOrThrow("status_reason"))
                )
            }
        }
        return null
    }

    fun deleteAccount(id: Long) {
        writableDatabase.delete("groups", "account_id = ?", arrayOf(id.toString()))
        writableDatabase.delete("accounts", "id = ?", arrayOf(id.toString()))
    }

    fun addGroup(accountId: Long, url: String, name: String, sourceType: String): Boolean {
        val cleanUrl = normalizeGroupUrl(url) ?: return false
        val cv = ContentValues().apply {
            put("account_id", accountId)
            put("group_url", cleanUrl)
            put("group_name", name.ifBlank { cleanUrl }.take(100))
            put("source_type", sourceType)
            put("is_enabled", 1)
            put("created_at", System.currentTimeMillis())
        }
        return writableDatabase.insertWithOnConflict("groups", null, cv, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    fun getAllGroups(): List<FbGroup> {
        val list = mutableListOf<FbGroup>()
        readableDatabase.rawQuery("SELECT * FROM groups ORDER BY id DESC", null).use { c ->
            while (c.moveToNext()) {
                list.add(
                    FbGroup(
                        c.getLong(c.getColumnIndexOrThrow("id")),
                        c.getLong(c.getColumnIndexOrThrow("account_id")),
                        c.getString(c.getColumnIndexOrThrow("group_url")),
                        c.getString(c.getColumnIndexOrThrow("group_name")),
                        c.getString(c.getColumnIndexOrThrow("source_type")),
                        c.getInt(c.getColumnIndexOrThrow("is_enabled")) == 1
                    )
                )
            }
        }
        return list
    }

    fun toggleGroup(id: Long, enabled: Boolean) {
        val cv = ContentValues().apply { put("is_enabled", if (enabled) 1 else 0) }
        writableDatabase.update("groups", cv, "id = ?", arrayOf(id.toString()))
    }

    fun deleteGroup(id: Long) {
        writableDatabase.delete("groups", "id = ?", arrayOf(id.toString()))
    }

    fun createCampaignWithTasks(
        name: String,
        postText: String,
        linkUrl: String,
        mediaUri: String,
        accounts: List<FbAccount>,
        groups: List<FbGroup>,
        batchSize: Int,
        intervalMinutes: Int,
        cooldownEvery: Int,
        cooldownMinutes: Int
    ): Long {
        val db = writableDatabase
        val accIds = accounts.joinToString(",") { it.id.toString() }
        val ctype = when {
            mediaUri.isNotEmpty() -> "media"
            linkUrl.isNotEmpty() -> "link"
            else -> "text"
        }
        val cv = ContentValues().apply {
            put("name", name)
            put("content_type", ctype)
            put("post_text", postText)
            put("link_url", linkUrl)
            put("media_uri", mediaUri)
            put("account_ids", accIds)
            put("batch_size", batchSize)
            put("interval_minutes", intervalMinutes)
            put("cooldown_every", cooldownEvery)
            put("cooldown_minutes", cooldownMinutes)
            put("status", "running")
            put("total_tasks", groups.size)
            put("created_at", System.currentTimeMillis())
        }
        val campId = db.insert("campaigns", null, cv)

        groups.forEachIndexed { idx, g ->
            val accIdx = (idx / batchSize) % accounts.size
            val assignedAcc = accounts[accIdx].id
            val tcv = ContentValues().apply {
                put("campaign_id", campId)
                put("assigned_account_id", assignedAcc)
                put("group_url", g.groupUrl)
                put("group_name", g.groupName)
                put("status", "pending")
            }
            db.insert("campaign_tasks", null, tcv)
        }
        return campId
    }

    fun getAllCampaigns(): List<CampaignItem> {
        val list = mutableListOf<CampaignItem>()
        readableDatabase.rawQuery("SELECT * FROM campaigns ORDER BY id DESC", null).use { c ->
            while (c.moveToNext()) {
                list.add(
                    CampaignItem(
                        c.getLong(c.getColumnIndexOrThrow("id")),
                        c.getString(c.getColumnIndexOrThrow("name")),
                        c.getString(c.getColumnIndexOrThrow("post_text")),
                        c.getString(c.getColumnIndexOrThrow("link_url")),
                        c.getString(c.getColumnIndexOrThrow("media_uri")) ?: "",
                        c.getInt(c.getColumnIndexOrThrow("interval_minutes")),
                        c.getInt(c.getColumnIndexOrThrow("cooldown_every")),
                        c.getInt(c.getColumnIndexOrThrow("cooldown_minutes")),
                        c.getString(c.getColumnIndexOrThrow("status")),
                        c.getInt(c.getColumnIndexOrThrow("total_tasks")),
                        c.getInt(c.getColumnIndexOrThrow("success_count")),
                        c.getInt(c.getColumnIndexOrThrow("failed_count"))
                    )
                )
            }
        }
        return list
    }

    fun getCampaignById(id: Long): CampaignItem? {
        readableDatabase.rawQuery("SELECT * FROM campaigns WHERE id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) {
                return CampaignItem(
                    c.getLong(c.getColumnIndexOrThrow("id")),
                    c.getString(c.getColumnIndexOrThrow("name")),
                    c.getString(c.getColumnIndexOrThrow("post_text")),
                    c.getString(c.getColumnIndexOrThrow("link_url")),
                    c.getString(c.getColumnIndexOrThrow("media_uri")) ?: "",
                    c.getInt(c.getColumnIndexOrThrow("interval_minutes")),
                    c.getInt(c.getColumnIndexOrThrow("cooldown_every")),
                    c.getInt(c.getColumnIndexOrThrow("cooldown_minutes")),
                    c.getString(c.getColumnIndexOrThrow("status")),
                    c.getInt(c.getColumnIndexOrThrow("total_tasks")),
                    c.getInt(c.getColumnIndexOrThrow("success_count")),
                    c.getInt(c.getColumnIndexOrThrow("failed_count"))
                )
            }
        }
        return null
    }

    fun getTasksForCampaign(campaignId: Long): List<CampaignTaskDetail> {
        val list = mutableListOf<CampaignTaskDetail>()
        readableDatabase.rawQuery(
            "SELECT * FROM campaign_tasks WHERE campaign_id = ? ORDER BY id ASC",
            arrayOf(campaignId.toString())
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    CampaignTaskDetail(
                        c.getLong(c.getColumnIndexOrThrow("id")),
                        c.getString(c.getColumnIndexOrThrow("group_url")),
                        c.getString(c.getColumnIndexOrThrow("group_name")),
                        c.getString(c.getColumnIndexOrThrow("status")),
                        c.getString(c.getColumnIndexOrThrow("post_url")) ?: "",
                        c.getString(c.getColumnIndexOrThrow("note")) ?: ""
                    )
                )
            }
        }
        return list
    }

    fun retryFailedTasks(campaignId: Long): Int {
        val db = writableDatabase
        val cv = ContentValues().apply {
            put("status", "pending")
            put("note", "")
        }
        val updated = db.update(
            "campaign_tasks",
            cv,
            "campaign_id = ? AND status = 'failed'",
            arrayOf(campaignId.toString())
        )
        if (updated > 0) {
            db.execSQL(
                "UPDATE campaigns SET failed_count = MAX(0, failed_count - ?), status = 'running' WHERE id = ?",
                arrayOf(updated, campaignId)
            )
        }
        return updated
    }

    fun deleteCampaign(campaignId: Long) {
        writableDatabase.delete("campaign_tasks", "campaign_id = ?", arrayOf(campaignId.toString()))
        writableDatabase.delete("campaigns", "id = ?", arrayOf(campaignId.toString()))
    }

    fun getNextPendingTask(): CampaignTaskItem? {
        val q = """
            SELECT t.* FROM campaign_tasks t
            INNER JOIN campaigns c ON c.id = t.campaign_id
            WHERE c.status = 'running' AND t.status = 'pending'
            ORDER BY t.id ASC LIMIT 1
        """
        readableDatabase.rawQuery(q, null).use { c ->
            if (c.moveToFirst()) {
                return CampaignTaskItem(
                    c.getLong(c.getColumnIndexOrThrow("id")),
                    c.getLong(c.getColumnIndexOrThrow("campaign_id")),
                    c.getLong(c.getColumnIndexOrThrow("assigned_account_id")),
                    c.getString(c.getColumnIndexOrThrow("group_url")),
                    c.getString(c.getColumnIndexOrThrow("group_name"))
                )
            }
        }
        return null
    }

    fun updateTaskResult(taskId: Long, campaignId: Long, ok: Boolean, postUrl: String, note: String) {
        val db = writableDatabase
        val cv = ContentValues().apply {
            put("status", if (ok) "success" else "failed")
            put("post_url", postUrl)
            put("note", note)
            put("executed_at", System.currentTimeMillis())
        }
        db.update("campaign_tasks", cv, "id = ?", arrayOf(taskId.toString()))

        val col = if (ok) "success_count" else "failed_count"
        db.execSQL("UPDATE campaigns SET $col = $col + 1 WHERE id = ?", arrayOf(campaignId))

        db.rawQuery(
            "SELECT COUNT(*) FROM campaign_tasks WHERE campaign_id = ? AND status = 'pending'",
            arrayOf(campaignId.toString())
        ).use { cur ->
            if (cur.moveToFirst() && cur.getInt(0) == 0) {
                updateCampaignStatus(campaignId, "completed")
            }
        }
    }

    fun updateCampaignStatus(campaignId: Long, status: String) {
        val cv = ContentValues().apply { put("status", status) }
        writableDatabase.update("campaigns", cv, "id = ?", arrayOf(campaignId.toString()))
    }

    fun pauseAllCampaigns() {
        val cv = ContentValues().apply { put("status", "paused") }
        writableDatabase.update("campaigns", cv, "status = 'running'", null)
    }

    fun logError(accountName: String, campaignName: String, groupName: String, reason: String) {
        val cv = ContentValues().apply {
            put("account_name", accountName)
            put("campaign_name", campaignName)
            put("group_name", groupName)
            put("reason", reason)
            put("created_at", System.currentTimeMillis())
        }
        writableDatabase.insert("error_logs", null, cv)
    }

    companion object {
        fun normalizeGroupUrl(raw: String): String? {
            val trimmed = raw.trim()
            if (!trimmed.contains("/groups/")) return null
            val part = trimmed.substringAfter("/groups/").substringBefore("/").substringBefore("?").substringBefore("#")
            if (part.isBlank() || part.lowercase() in listOf("joins", "feed", "discover", "create", "search", "notifications", "category")) return null
            return "https://m.facebook.com/groups/$part"
        }
    }
}

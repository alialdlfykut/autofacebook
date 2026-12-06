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
    val sourceType: String, // "account" or "open_public"
    val isEnabled: Boolean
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

    // --- الحسابات ---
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
                        id = c.getLong(c.getColumnIndexOrThrow("id")),
                        fbUid = c.getString(c.getColumnIndexOrThrow("fb_uid")),
                        fbName = c.getString(c.getColumnIndexOrThrow("fb_name")),
                        cookies = c.getString(c.getColumnIndexOrThrow("cookies")),
                        status = c.getString(c.getColumnIndexOrThrow("status")),
                        statusReason = c.getString(c.getColumnIndexOrThrow("status_reason"))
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
                    id = c.getLong(c.getColumnIndexOrThrow("id")),
                    fbUid = c.getString(c.getColumnIndexOrThrow("fb_uid")),
                    fbName = c.getString(c.getColumnIndexOrThrow("fb_name")),
                    cookies = c.getString(c.getColumnIndexOrThrow("cookies")),
                    status = c.getString(c.getColumnIndexOrThrow("status")),
                    statusReason = c.getString(c.getColumnIndexOrThrow("status_reason"))
                )
            }
        }
        return null
    }

    fun deleteAccount(id: Long) {
        writableDatabase.delete("groups", "account_id = ?", arrayOf(id.toString()))
        writableDatabase.delete("accounts", "id = ?", arrayOf(id.toString()))
    }

    // --- الكروبات ---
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
        val res = writableDatabase.insertWithOnConflict("groups", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        return res != -1L
    }

    fun getAllGroups(): List<FbGroup> {
        val list = mutableListOf<FbGroup>()
        readableDatabase.rawQuery("SELECT * FROM groups ORDER BY id DESC", null).use { c ->
            while (c.moveToNext()) {
                list.add(
                    FbGroup(
                        id = c.getLong(c.getColumnIndexOrThrow("id")),
                        accountId = c.getLong(c.getColumnIndexOrThrow("account_id")),
                        groupUrl = c.getString(c.getColumnIndexOrThrow("group_url")),
                        groupName = c.getString(c.getColumnIndexOrThrow("group_name")),
                        sourceType = c.getString(c.getColumnIndexOrThrow("source_type")),
                        isEnabled = c.getInt(c.getColumnIndexOrThrow("is_enabled")) == 1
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

    companion object {
        fun normalizeGroupUrl(raw: String): String? {
            val trimmed = raw.trim()
            if (!trimmed.contains("/groups/")) return null
            val part = trimmed.substringAfter("/groups/").substringBefore("/").substringBefore("?")
            if (part.isBlank() || part in listOf("joins", "feed", "discover", "create")) return null
            return "https://m.facebook.com/groups/$part"
        }
    }
}

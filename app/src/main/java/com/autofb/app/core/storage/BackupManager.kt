package com.autofb.app.core.storage

import android.content.Context
import android.net.Uri
import android.os.Environment
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object BackupManager {

    private const val DB_NAME = "autofb_local.db"

    fun exportBackupToDownloads(context: Context): Result<String> {
        return try {
            val dbFile = context.getDatabasePath(DB_NAME)
            if (!dbFile.exists()) {
                return Result.failure(IllegalStateException("قاعدة البيانات غير موجودة بعد"))
            }

            // ترحيل أي كوكيز قديمة نصية إلى مشفّرة قبل التصدير، حتى لا
            // تحتوي النسخة الاحتياطية على جلسات فيسبوك صريحة أبداً.
            LocalDbHelper.getInstance(context).getAllAccounts()
            // ضمان تفريغ أي تعديلات معلقة في WAL/Journal قبل النسخ
            LocalDbHelper(context).writableDatabase.rawQuery("PRAGMA wal_checkpoint(FULL)", null)?.close()

            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val outDir = File(downloadsDir, "AutoFacebook_Backups")
            if (!outDir.exists()) outDir.mkdirs()

            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val targetFile = File(outDir, "autofb_backup_$stamp.db")

            FileInputStream(dbFile).use { input ->
                FileOutputStream(targetFile).use { output ->
                    input.copyTo(output)
                    output.flush()
                }
            }
            Result.success(targetFile.absolutePath)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun restoreBackupFromUri(context: Context, uri: Uri): Result<Unit> {
        return try {
            val dbFile = context.getDatabasePath(DB_NAME)
            val parentDir = dbFile.parentFile
            if (parentDir != null && !parentDir.exists()) parentDir.mkdirs()

            // إغلاق اتصالات قاعدة البيانات الحالية بأمان قبل الاستبدال
            runCatching { LocalDbHelper(context).close() }

            // تنظيف ملفات WAL/SHM القديمة إن وجدت لتجنب تعارض البيانات
            File(dbFile.path + "-wal").delete()
            File(dbFile.path + "-shm").delete()
            File(dbFile.path + "-journal").delete()

            val inputStream = context.contentResolver.openInputStream(uri)
                ?: return Result.failure(IllegalStateException("تعذر قراءة ملف النسخة الاحتياطية"))

            val tempFile = File(parentDir, "$DB_NAME.tmp")
            inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                    output.flush()
                }
            }

            if (!tempFile.exists() || tempFile.length() < 100L) {
                tempFile.delete()
                return Result.failure(IllegalStateException("ملف النسخة الاحتياطية فارغ أو غير صالح"))
            }
            // التحقق من ترويسة SQLite قبل استبدال قاعدة البيانات الحالية
            val header = ByteArray(16)
            val read = FileInputStream(tempFile).use { it.read(header) }
            if (read < 16 || !String(header, Charsets.US_ASCII).startsWith("SQLite format 3")) {
                tempFile.delete()
                return Result.failure(IllegalStateException("ملف النسخة الاحتياطية ليس قاعدة بيانات صالحة"))
            }

            if (dbFile.exists()) dbFile.delete()
            if (!tempFile.renameTo(dbFile)) {
                tempFile.copyTo(dbFile, overwrite = true)
                tempFile.delete()
            }

            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

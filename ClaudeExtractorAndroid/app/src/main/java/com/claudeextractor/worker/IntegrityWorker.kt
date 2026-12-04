package com.claudeextractor.worker

import android.content.Context
import androidx.room.Room
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.flow.first
import com.claudeextractor.data.ExtractorDatabase
import com.claudeextractor.data.OperationEntity

class IntegrityWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val db = Room.databaseBuilder(applicationContext, ExtractorDatabase::class.java, "claude_extractor.db")
            .addMigrations(ExtractorDatabase.MIGRATION_1_2, ExtractorDatabase.MIGRATION_2_3, ExtractorDatabase.MIGRATION_3_4).build()
        return try {
            val count = db.conversations().observeAll().first().size
            db.operations().add(OperationEntity(type = "DATABASE_HEALTH_CHECK", detail = "فحص دوري لعدد سجلات قاعدة البيانات: $count محادثة (لا يمثل إثبات سلامة المحتوى)", timestamp = System.currentTimeMillis(), success = true))
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        } finally {
            db.close()
        }
    }
}

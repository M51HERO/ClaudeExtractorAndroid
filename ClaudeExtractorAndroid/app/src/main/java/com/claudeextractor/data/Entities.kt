package com.claudeextractor.data

import androidx.room.*

@Entity(tableName = "conversations", indices = [Index("sourceId", unique = true), Index("folder")])
data class ConversationEntity(
    @PrimaryKey val id: String,
    val sourceId: String,
    val title: String,
    val sourceUrl: String,
    val language: String,
    val importedAt: Long,
    val messageCount: Int,
    val contentHash: String,
    val completeness: String,
    val folder: String = "Inbox"
)

@Entity(tableName = "messages", primaryKeys = ["conversationId", "position"], indices = [Index("conversationId")], foreignKeys = [ForeignKey(entity = ConversationEntity::class, parentColumns = ["id"], childColumns = ["conversationId"], onDelete = ForeignKey.CASCADE)])
data class MessageEntity(
    val conversationId: String,
    val position: Int,
    val role: String,
    val text: String,
    val markdown: String = "",
    val createdAt: String = "",
    val html: String = "",
    val codeBlocksJson: String = "[]",
    val linksJson: String = "[]",
    val sourceIndex: Int = -1
)

@Entity(
    tableName = "attachments",
    primaryKeys = ["conversationId", "messagePosition", "kind", "ordinal"],
    indices = [Index("conversationId")],
    foreignKeys = [ForeignKey(entity = ConversationEntity::class, parentColumns = ["id"], childColumns = ["conversationId"], onDelete = ForeignKey.CASCADE)]
)
data class AttachmentEntity(
    val conversationId: String,
    val messagePosition: Int,
    val kind: String,
    val ordinal: Int,
    val displayName: String,
    val relativePath: String = "",
    val mimeType: String = "application/octet-stream",
    val sizeBytes: Long = 0,
    val sha256: String = "",
    val contentSaved: Boolean = false,
    val sourceReference: String = ""
)

@Entity(tableName = "operations")
data class OperationEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val type: String, val detail: String, val timestamp: Long, val success: Boolean)

@Dao interface ConversationDao {
    @Query("SELECT * FROM conversations ORDER BY importedAt DESC") fun observeAll(): kotlinx.coroutines.flow.Flow<List<ConversationEntity>>
    @Query("SELECT * FROM conversations ORDER BY importedAt DESC") suspend fun allOnce(): List<ConversationEntity>
    @Query("SELECT * FROM conversations WHERE id = :id") suspend fun byId(id: String): ConversationEntity?
    @Query("SELECT * FROM conversations WHERE folder = :folder ORDER BY importedAt DESC") fun inFolder(folder: String): kotlinx.coroutines.flow.Flow<List<ConversationEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertConversation(c: ConversationEntity)
    @Query("DELETE FROM conversations WHERE id = :id") suspend fun deleteConversation(id: String)
    @Query("UPDATE conversations SET folder = :folder WHERE id = :id") suspend fun move(id: String, folder: String)
    @Query("SELECT * FROM messages WHERE conversationId = :id ORDER BY position") suspend fun messages(id: String): List<MessageEntity>
    @Query("SELECT * FROM messages ORDER BY conversationId, position") fun observeAllMessages(): kotlinx.coroutines.flow.Flow<List<MessageEntity>>
    @Query("DELETE FROM messages WHERE conversationId = :id") suspend fun deleteMessages(id: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertMessages(messages: List<MessageEntity>)
    @Query("SELECT COUNT(*) FROM conversations") fun countConversations(): kotlinx.coroutines.flow.Flow<Int>
    @Query("SELECT COUNT(*) FROM messages") fun countMessages(): kotlinx.coroutines.flow.Flow<Int>
}

@Dao interface OperationDao {
    @Query("SELECT * FROM operations ORDER BY timestamp DESC LIMIT 300") fun observe(): kotlinx.coroutines.flow.Flow<List<OperationEntity>>
    @Insert suspend fun add(item: OperationEntity)
}

@Dao interface AttachmentDao {
    @Query("SELECT * FROM attachments WHERE conversationId = :id ORDER BY messagePosition, kind, ordinal")
    suspend fun byConversation(id: String): List<AttachmentEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<AttachmentEntity>)
    @Query("DELETE FROM attachments WHERE conversationId = :id")
    suspend fun deleteForConversation(id: String)
}

@Database(entities = [ConversationEntity::class, MessageEntity::class, AttachmentEntity::class, OperationEntity::class], version = 4, exportSchema = true)
abstract class ExtractorDatabase : RoomDatabase() {
    abstract fun conversations(): ConversationDao
    abstract fun operations(): OperationDao
    abstract fun attachments(): AttachmentDao

    companion object {
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS attachments (conversationId TEXT NOT NULL, messagePosition INTEGER NOT NULL, kind TEXT NOT NULL, ordinal INTEGER NOT NULL, displayName TEXT NOT NULL, relativePath TEXT NOT NULL, mimeType TEXT NOT NULL, sizeBytes INTEGER NOT NULL, sha256 TEXT NOT NULL, contentSaved INTEGER NOT NULL, sourceReference TEXT NOT NULL, PRIMARY KEY(conversationId, messagePosition, kind, ordinal), FOREIGN KEY(conversationId) REFERENCES conversations(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_attachments_conversationId ON attachments(conversationId)")
            }
        }
        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN html TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE messages ADD COLUMN codeBlocksJson TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE messages ADD COLUMN linksJson TEXT NOT NULL DEFAULT '[]'")
            }
        }
        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN sourceIndex INTEGER NOT NULL DEFAULT -1")
            }
        }
    }
}

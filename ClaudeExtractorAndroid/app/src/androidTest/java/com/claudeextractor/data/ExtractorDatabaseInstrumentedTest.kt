package com.claudeextractor.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class ExtractorDatabaseInstrumentedTest {
    private lateinit var db: ExtractorDatabase

    @Before fun createDb() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ExtractorDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun closeDb() { db.close() }

    @Test fun conversationMessagesAndAttachmentMetadataPersistAndCascadeDelete() = runBlocking {
        db.conversations().upsertConversation(
            ConversationEntity("id-1", "id-1", "encrypted-title", "", "ar", 1L, 1, "hash", "unconfirmed")
        )
        db.conversations().insertMessages(listOf(MessageEntity("id-1", 0, "user", "ciphertext", "", "")))
        db.attachments().insertAll(listOf(AttachmentEntity("id-1", 0, "image", 0, "encrypted-name", "a/b.enc", "image/png", 4, "sha", true, "")))
        assertEquals(1, db.conversations().messages("id-1").size)
        assertEquals(1, db.attachments().byConversation("id-1").size)
        db.conversations().deleteConversation("id-1")
        assertEquals(0, db.conversations().countMessages().first())
        assertEquals(0, db.attachments().byConversation("id-1").size)
    }
}

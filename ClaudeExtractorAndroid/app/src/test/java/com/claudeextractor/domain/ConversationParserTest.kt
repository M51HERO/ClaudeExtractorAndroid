package com.claudeextractor.domain

import org.junit.Assert.*
import org.junit.Test

class ConversationParserTest {
    @Test fun parsesOriginalProjectExportShape() {
        val json = """{"meta":{"chat_id":"abc-123","title":"جلسة اختبار","url":"https://claude.ai/chat/abc-123","lang":"ar","completeness":"complete"},"messages":[{"index":1,"role":"user","text":"مرحبا","markdown":"مرحبا","html":"<p>مرحبا</p>"},{"index":2,"role":"assistant","text":"أهلاً","markdown":"أهلاً","html":"<p>أهلاً</p>"}]}"""
        val parsed = ConversationParser.parse(json, "conversation.json")
        assertEquals("abc-123", parsed.sourceId)
        assertEquals("جلسة اختبار", parsed.title)
        assertEquals(2, parsed.messages.size)
        assertEquals("assistant", parsed.messages[1].role)
        assertEquals("unconfirmed", parsed.completeness)
    }

    @Test fun flagsUnrecognizedRolesAndDuplicateMessagesWithoutDroppingThem() {
        val parsed = ConversationParser.parse(
            """{"meta":{"chat_id":"dup"},"messages":[{"role":"user","text":"same"},{"role":"user","text":"same"},{"role":"tool","text":"result"}]}""",
            "dup.json"
        )
        assertEquals(3, parsed.messages.size)
        assertTrue(parsed.warnings.any { it.startsWith("duplicate_message:") })
        assertTrue(parsed.warnings.any { it.startsWith("role_mismatch:") })
        assertEquals("partial", parsed.completeness)
    }

    @Test fun flagsGapsInSourceMessageIndices() {
        val parsed = ConversationParser.parse(
            """{"meta":{"chat_id":"gap"},"messages":[{"index":1,"role":"user","text":"a"},{"index":3,"role":"assistant","text":"b"}]}""",
            "gap.json"
        )
        assertTrue(parsed.warnings.any { it.startsWith("gap:") })
        assertEquals(3, parsed.messages[1].sourceIndex)
        assertEquals("partial", parsed.completeness)
    }


    @Test fun parsesDesktopAttachmentMetadataAndPaths() {
        val parsed = ConversationParser.parse(
            """{"meta":{"chat_id":"att-1"},"messages":[{"index":1,"role":"user","text":"راجع الصورة","attachments":{"images":[{"file":"attachments/pic.png","alt":"مخطط","sha256":"abc","skipped":false}],"files":[{"name":"report.pdf","saved_file":"attachments/report.pdf","sha256":"def","content_saved":true}],"artifacts":[{"title":"Code","content_file":"artifacts/code.txt","content_sha256":"ghi","content_saved":true}]}}]}""",
            "conversation.json"
        )
        val attachments = parsed.messages.single().attachments
        assertEquals(3, attachments.size)
        assertEquals("image", attachments[0].kind)
        assertEquals("attachments/pic.png", attachments[0].relativePath)
        assertTrue(attachments[1].contentSaved)
        assertEquals("artifacts/code.txt", attachments[2].relativePath)
    }

    @Test fun rejectsEmptyMessages() {
        try {
            ConversationParser.parse("""{"meta":{"title":"empty"},"messages":[]}""", "empty.json")
            fail("Expected empty conversation rejection")
        } catch (_: IllegalArgumentException) { }
    }


    @Test fun desktopV2FingerprintMatchesPythonCanonicalAlgorithm() {
        val parsed = ConversationParser.parse(
            """{"meta":{"chat_id":"fp","title":"T","url":"U","lang":"ar","fingerprint_version":2,"content_hash":"cbb8e5b0afede513ebd568eae43db9016f905e3206341573c510368f163536bb"},"messages":[{"role":"user","text":"مرحبا","markdown":"مرحبا","html":"<p>مرحبا</p>","code_blocks":[{"lang":"py","code":"print(1)"}],"links":[{"text":"docs","href":"https://example.com"}],"attachments":{"images":[{"file":"attachments/x.png","alt":"pic","sha256":"abc","skipped":false}],"files":[{"name":"f.pdf","saved_file":"attachments/f.pdf","sha256":"def","content_saved":true}],"artifacts":[{"title":"Code","content_file":"artifacts/code.txt","content_sha256":"ghi","content_saved":true,"content":"print(1)"}]}}]}""",
            "conversation.json"
        )
        assertEquals("cbb8e5b0afede513ebd568eae43db9016f905e3206341573c510368f163536bb",
            Integrity.canonicalHash("T", "U", "ar", parsed.messages))
        assertFalse(parsed.warnings.any { it.startsWith("fingerprint_mismatch:") })
    }

    @Test fun sha256IsStable() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Integrity.sha256("abc".toByteArray()))
    }
}

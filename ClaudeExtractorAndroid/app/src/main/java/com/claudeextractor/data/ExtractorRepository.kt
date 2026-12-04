package com.claudeextractor.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import com.claudeextractor.domain.ConversationParser
import com.claudeextractor.domain.Integrity
import com.claudeextractor.domain.ParsedMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import com.claudeextractor.security.LocalCrypto
import androidx.room.withTransaction
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

class ExtractorRepository(private val db: ExtractorDatabase, private val resolver: ContentResolver, private val attachmentRoot: File) {
    val conversations: Flow<List<ConversationEntity>> = db.conversations().observeAll().map { rows -> rows.map(::decryptConversation) }
    fun search(query: String): Flow<List<ConversationEntity>> = combine(
        db.conversations().observeAll(), db.conversations().observeAllMessages()
    ) { rows, messages ->
        val q = query.trim().lowercase()
        rows.filter { row ->
            if (q.isBlank()) true
            else LocalCrypto.decryptString(row.title).contains(q, ignoreCase = true) || messages.any { m ->
                m.conversationId == row.id && (LocalCrypto.decryptString(m.text).contains(q, true) || LocalCrypto.decryptString(m.markdown).contains(q, true))
            }
        }.map(::decryptConversation)
    }
    val operations: Flow<List<OperationEntity>> = db.operations().observe()
    val conversationCount = db.conversations().countConversations()
    val messageCount = db.conversations().countMessages()

    suspend fun import(uri: Uri): Int {
        val name = displayName(uri)
        val bytes = resolver.openInputStream(uri)?.use { input -> readLimited(input, 250L * 1024 * 1024) } ?: error("تعذرت قراءة الملف")
        val imported = if (name.endsWith(".zip", true)) importZip(bytes) else listOf(importJson(bytes, name))
        log("IMPORT", "استيراد $name: ${imported.size} محادثة", true)
        return imported.size
    }
    private suspend fun importZip(bytes: ByteArray): List<String> {
        val jsonEntries = linkedMapOf<String, ByteArray>()
        val binaryEntries = linkedMapOf<String, ByteArray>()
        var expandedTotal = 0L
        var entriesSeen = 0
        val names = mutableSetOf<String>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                entriesSeen++
                require(entriesSeen <= 2000) { "أرشيف ZIP يحتوي عدداً غير مسموح من الملفات" }
                val normalized = entry.name.replace('\\', '/')
                require(!normalized.startsWith("/") && normalized.split('/').none { it == ".." }) { "مسار غير آمن داخل ZIP" }
                require(names.add(normalized)) { "أرشيف ZIP يحتوي أسماء ملفات مكررة" }
                if (!entry.isDirectory) {
                    val isJson = normalized.endsWith(".json", true)
                    val isAttachment = normalized.startsWith("attachments/", true) || normalized.startsWith("artifacts/", true)
                    if (isJson || isAttachment) {
                        val out = ByteArrayOutputStream(); val buf = ByteArray(8192); var entryBytes = 0L
                        while (true) {
                            val n = zip.read(buf); if (n < 0) break
                            entryBytes += n; expandedTotal += n
                            require(entryBytes <= 100L * 1024 * 1024 && expandedTotal <= 250L * 1024 * 1024) { "محتوى ZIP يتجاوز الحد المسموح بعد فك الضغط" }
                            out.write(buf, 0, n)
                        }
                        if (isJson) jsonEntries[normalized] = out.toByteArray() else binaryEntries[normalized] = out.toByteArray()
                    }
                }
                zip.closeEntry(); entry = zip.nextEntry
            }
        }
        val results = mutableListOf<String>()
        jsonEntries.forEach { (jsonPath, payload) ->
            try {
                results += importJson(payload, jsonPath.substringAfterLast('/'), binaryEntries, jsonPath.substringBeforeLast('/', ""))
            } catch (failure: Exception) {
                log("IMPORT_SKIP", "تجاوز ${jsonPath.substringAfterLast('/')}: ${failure.message ?: "خطأ غير معروف"}", false)
            }
        }
        require(results.isNotEmpty()) { "لم يُعثر داخل ZIP على ملفات JSON صالحة للمحادثات" }
        return results
    }
    suspend fun restoreBackup(uri: Uri, password: CharArray): Int {
        val storedBytes = resolver.openInputStream(uri)?.use { readLimited(it, 250L * 1024 * 1024) } ?: error("تعذرت قراءة النسخة الاحتياطية")
        val encryptedBackup = LocalCrypto.isEncryptedBackup(storedBytes)
        val bytes = if (encryptedBackup) LocalCrypto.decryptBackup(storedBytes, password) else storedBytes
        require(bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4b.toByte()) { "الملف ليس ZIP صالحاً أو أن عبارة المرور غير صحيحة" }
        val payloads = linkedMapOf<String, ByteArray>()
        val attachmentPayloads = linkedMapOf<String, ByteArray>()
        var manifestText: String? = null
        var expandedTotal = 0L
        var entriesSeen = 0
        ZipInputStream(bytes.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                entriesSeen++
                require(entriesSeen <= 2000) { "أرشيف النسخة الاحتياطية يحتوي عدداً غير مسموح من الملفات" }
                require(!entry.name.contains("..") && !entry.name.startsWith("/")) { "مسار غير صالح داخل النسخة الاحتياطية" }
                if (!entry.isDirectory && (entry.name == "backup_manifest.txt" || (entry.name.startsWith("conversations/") && entry.name.endsWith(".json", true)) || entry.name.startsWith("attachments/"))) {
                    val out = ByteArrayOutputStream(); val buf = ByteArray(8192); var entryBytes = 0L
                    while (true) {
                        val n = zip.read(buf); if (n < 0) break
                        entryBytes += n; expandedTotal += n
                        require(entryBytes <= 100L * 1024 * 1024 && expandedTotal <= 250L * 1024 * 1024) { "محتوى النسخة الاحتياطية يتجاوز الحد المسموح" }
                        out.write(buf, 0, n)
                    }
                    if (entry.name == "backup_manifest.txt") manifestText = out.toString("UTF-8")
                    else if (entry.name.startsWith("attachments/")) require(attachmentPayloads.put(entry.name, out.toByteArray()) == null) { "النسخة الاحتياطية تحتوي مرفقات مكررة" }
                    else require(payloads.put(entry.name, out.toByteArray()) == null) { "النسخة الاحتياطية تحتوي ملفات محادثات مكررة" }
                }
                zip.closeEntry(); entry = zip.nextEntry
            }
        }
        require(payloads.isNotEmpty()) { "لم يتم العثور على محادثات قابلة للاستعادة" }
        val expected = mutableMapOf<String, String>()
        manifestText.orEmpty().lineSequence().forEach { line ->
            val parts = line.trim().split(Regex("\\s+"), limit = 2)
            if (parts.size == 2) {
                when {
                    parts[0].matches(Regex("[0-9a-fA-F]{64}")) -> expected[parts[1]] = parts[0].lowercase()
                    parts[1].matches(Regex("[0-9a-fA-F]{64}")) -> expected[parts[0]] = parts[1].lowercase()
                }
            }
        }
        if (expected.isNotEmpty()) {
            val allPayloads = payloads + attachmentPayloads
            require(expected.size == allPayloads.size) { "قائمة سلامة النسخة الاحتياطية لا تطابق عدد الملفات" }
            allPayloads.forEach { (path, payload) ->
                val wanted = expected[path] ?: expected[path.substringAfterLast('/')] ?: error("لا توجد بصمة سلامة للملف $path")
                val actual = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
                require(actual == wanted) { "فشل التحقق من سلامة الملف $path؛ أُوقفت الاستعادة" }
            }
        }
        var restored = 0
        val archiveFiles = attachmentPayloads.mapKeys { it.key }
        payloads.forEach { (path, payload) ->
            try {
                importJson(payload, path.substringAfterLast('/'), archiveFiles, "")
                restored++
            } catch (failure: Exception) {
                log("RESTORE_SKIP", "تجاوز ${path.substringAfterLast('/')}: ${failure.message ?: "خطأ غير معروف"}", false)
            }
        }
        require(restored > 0) { "لم يتم استيراد أي محادثة صالحة" }
        log("RESTORE", "استعادة $restored محادثة${if (expected.isEmpty()) "؛ نسخة قديمة بلا بصمات SHA-256" else " مع التحقق من SHA-256"}${if (encryptedBackup) " · AES-GCM" else " · نسخة قديمة غير مشفرة"}", true)
        return restored
    }

    private suspend fun importJson(bytes: ByteArray, name: String, archiveFiles: Map<String, ByteArray> = emptyMap(), archiveBase: String = ""): String {
        require(bytes.isNotEmpty()) { "الملف فارغ" }
        val parsed = ConversationParser.parse(bytes.toString(Charsets.UTF_8), name)
        val hash = Integrity.canonicalHash(parsed.title, parsed.url, parsed.language, parsed.messages)
        val attachmentWarnings = mutableListOf<String>()
        parsed.messages.forEach { message -> message.attachments.forEach { attachment ->
            val raw = attachment.relativePath.replace('\\', '/')
            val candidates = listOf(if (archiveBase.isBlank()) raw else "$archiveBase/$raw", raw)
            val payload = candidates.firstNotNullOfOrNull { archiveFiles[it] }
                ?: if (attachment.kind == "artifact" && attachment.content.isNotBlank()) attachment.content.toByteArray(Charsets.UTF_8) else null
            if (attachment.contentSaved && payload == null) attachmentWarnings += "missing_attachment:${attachment.displayName}"
            if (payload != null && attachment.sha256.isNotBlank()) {
                val actual = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
                if (!actual.equals(attachment.sha256, true)) attachmentWarnings += "attachment_hash_mismatch:${attachment.displayName}"
            }
        } }
        val effectiveCompleteness = if (attachmentWarnings.isNotEmpty()) "partial" else parsed.completeness
        val id = parsed.sourceId
        val oldAttachmentPaths = db.attachments().byConversation(id).mapNotNull { it.relativePath.takeIf(String::isNotBlank) }
        val createdAttachmentFiles = mutableListOf<File>()
        try {
        db.withTransaction {
            val old = db.conversations().byId(id)
            if (old != null) {
                if (parsed.messages.size < old.messageCount) {
                    error("الاستيراد يحتوي رسائل أقل من النسخة المحفوظة؛ احتُفظ بالنسخة القديمة")
                }
                val previous = db.conversations().messages(id).map {
                    it.copy(text = LocalCrypto.decryptString(it.text), markdown = LocalCrypto.decryptString(it.markdown),
                        html = LocalCrypto.decryptString(it.html), codeBlocksJson = LocalCrypto.decryptString(it.codeBlocksJson),
                        linksJson = LocalCrypto.decryptString(it.linksJson))
                }
                var cursor = 0
                val oldMessagesCovered = previous.all { saved ->
                    val match = (cursor until parsed.messages.size).firstOrNull { index ->
                        val incoming = parsed.messages[index]
                        val incomingBlocks = org.json.JSONArray().apply { incoming.codeBlocks.forEach { put(org.json.JSONObject().put("lang", it.lang).put("code", it.code)) } }.toString()
                        val incomingLinks = org.json.JSONArray().apply { incoming.links.forEach { put(org.json.JSONObject().put("text", it.text).put("href", it.href)) } }.toString()
                        incoming.role == saved.role && incoming.text == saved.text && incoming.markdown == saved.markdown &&
                            incoming.html == saved.html && incomingBlocks == saved.codeBlocksJson && incomingLinks == saved.linksJson
                    }
                    if (match == null) false else { cursor = match + 1; true }
                }
                if (!oldMessagesCovered) {
                    error("محتوى الاستيراد النصي أو المنسق مختلف عن النسخة المحفوظة؛ لم يتم الاستبدال")
                }
                val previousSavedAttachments = db.attachments().byConversation(id).filter { it.contentSaved }
                    .map { it.copy(displayName = LocalCrypto.decryptString(it.displayName)) }
                previousSavedAttachments.forEach { saved ->
                    val stillPresent = parsed.messages.any { message -> message.attachments.any { incoming ->
                        if (incoming.kind != saved.kind || incoming.displayName != saved.displayName) false else {
                            val raw = incoming.relativePath.replace('\\', '/')
                            val candidates = listOf(if (archiveBase.isBlank()) raw else "$archiveBase/$raw", raw)
                            val payload = candidates.firstNotNullOfOrNull { archiveFiles[it] }
                                ?: if (incoming.kind == "artifact" && incoming.content.isNotBlank()) incoming.content.toByteArray(Charsets.UTF_8) else null
                            payload != null && MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) } == saved.sha256
                        }
                    } }
                    if (!stillPresent) error("الاستيراد لا يحتوي مرفقاً محفوظاً سابقاً بالبايتات نفسها (${saved.displayName})؛ احتُفظ بالنسخة القديمة")
                }
            }
            // Commit metadata and ordered messages as one transaction. A process kill cannot leave a mixed copy.
            db.conversations().upsertConversation(ConversationEntity(id, id, LocalCrypto.encryptString(parsed.title), LocalCrypto.encryptString(parsed.url), parsed.language, System.currentTimeMillis(), parsed.messages.size, hash, effectiveCompleteness, old?.folder ?: "Inbox"))
            db.conversations().deleteMessages(id)
            db.conversations().insertMessages(parsed.messages.mapIndexed { i, m ->
                val blocks = org.json.JSONArray().apply { m.codeBlocks.forEach { put(org.json.JSONObject().put("lang", it.lang).put("code", it.code)) } }.toString()
                val links = org.json.JSONArray().apply { m.links.forEach { put(org.json.JSONObject().put("text", it.text).put("href", it.href)) } }.toString()
                MessageEntity(id, i, m.role, LocalCrypto.encryptString(m.text), LocalCrypto.encryptString(m.markdown), m.createdAt,
                    LocalCrypto.encryptString(m.html), LocalCrypto.encryptString(blocks), LocalCrypto.encryptString(links), m.sourceIndex)
            })
            db.attachments().deleteForConversation(id)
            val savedAttachments = mutableListOf<AttachmentEntity>()
            parsed.messages.forEachIndexed { messageIndex, message ->
                message.attachments.forEachIndexed { ordinal, attachment ->
                    val rawPath = attachment.relativePath.replace('\\', '/')
                    val candidates = listOf(if (archiveBase.isBlank()) rawPath else "$archiveBase/$rawPath", rawPath).distinct()
                    val payload = candidates.firstNotNullOfOrNull { archiveFiles[it] }
                        ?: if (attachment.kind == "artifact" && attachment.content.isNotBlank()) attachment.content.toByteArray(Charsets.UTF_8) else null
                    var relativeStoredPath = ""
                    var digest = attachment.sha256
                    var size = 0L
                    var saved = false
                    if (payload != null) {
                        val actual = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
                        if (attachment.sha256.isBlank() || attachment.sha256.equals(actual, true)) {
                            val safeName = File(rawPath.ifBlank { attachment.displayName }).name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(100).ifBlank { "attachment.bin" }
                            val folderId = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8)).take(16).joinToString("") { "%02x".format(it) }
                            val folder = File(attachmentRoot, folderId).apply { mkdirs() }
                            val target = File(folder, "${messageIndex}_${ordinal}_${UUID.randomUUID()}.enc")
                            val temp = File(folder, target.name + ".tmp")
                            FileOutputStream(temp).use { it.write(LocalCrypto.encryptBytes(payload)); it.fd.sync() }
                            check(temp.renameTo(target)) { "تعذر حفظ المرفق ${attachment.displayName}" }
                            createdAttachmentFiles += target
                            check(MessageDigest.getInstance("SHA-256").digest(LocalCrypto.decryptBytes(target.readBytes())).joinToString("") { "%02x".format(it) } == actual) { "فشل التحقق من المرفق ${attachment.displayName}" }
                            relativeStoredPath = target.relativeTo(attachmentRoot).invariantSeparatorsPath
                            digest = actual; size = payload.size.toLong(); saved = true
                        }
                    }
                    savedAttachments += AttachmentEntity(id, messageIndex, attachment.kind, ordinal, LocalCrypto.encryptString(attachment.displayName.ifBlank { "${attachment.kind}-${ordinal + 1}" }), relativeStoredPath, attachment.mimeType, size, digest, saved, LocalCrypto.encryptString(attachment.sourceReference))
                }
            }
            if (savedAttachments.isNotEmpty()) db.attachments().insertAll(savedAttachments)
        }
        } catch (failure: Throwable) {
            createdAttachmentFiles.forEach { runCatching { it.delete() } }
            throw failure
        }
        val retainedPaths = db.attachments().byConversation(id).map { it.relativePath }.toSet()
        (oldAttachmentPaths - retainedPaths).forEach { path -> runCatching { safeAttachmentFile(path).delete() } }
        log("VERIFY", "SHA-256: $hash · ${(parsed.warnings + attachmentWarnings).joinToString("؛ ")}", effectiveCompleteness != "partial")
        return id
    }
    suspend fun messages(id: String): List<MessageEntity> = db.conversations().messages(id).map {
        it.copy(text = LocalCrypto.decryptString(it.text), markdown = LocalCrypto.decryptString(it.markdown), html = LocalCrypto.decryptString(it.html),
            codeBlocksJson = LocalCrypto.decryptString(it.codeBlocksJson), linksJson = LocalCrypto.decryptString(it.linksJson))
    }
    suspend fun attachments(id: String): List<AttachmentEntity> = db.attachments().byConversation(id).map(::decryptAttachment)
    suspend fun attachmentBytes(relativePath: String, expectedSha256: String): ByteArray {
        val file = safeAttachmentFile(relativePath)
        require(file.isFile) { "ملف المرفق غير موجود" }
        val plain = LocalCrypto.decryptBytes(file.readBytes())
        val actual = MessageDigest.getInstance("SHA-256").digest(plain).joinToString("") { "%02x".format(it) }
        require(expectedSha256.isBlank() || actual == expectedSha256) { "فشل التحقق من سلامة المرفق" }
        return plain
    }
    private fun safeAttachmentFile(relativePath: String): File {
        val f = File(attachmentRoot, relativePath).canonicalFile
        require(f.toPath().startsWith(attachmentRoot.canonicalFile.toPath())) { "مسار مرفق غير صالح" }
        return f
    }
    private fun decryptConversation(c: ConversationEntity) = c.copy(title = LocalCrypto.decryptString(c.title), sourceUrl = LocalCrypto.decryptString(c.sourceUrl))
    private fun decryptAttachment(a: AttachmentEntity) = a.copy(displayName = LocalCrypto.decryptString(a.displayName), sourceReference = LocalCrypto.decryptString(a.sourceReference))
    suspend fun move(id: String, folder: String) = db.conversations().move(id, folder)
    suspend fun delete(id: String) { db.conversations().deleteConversation(id); log("DELETE", "حذف محادثة $id", true) }
    suspend fun log(type: String, detail: String, success: Boolean) = db.operations().add(OperationEntity(type = type, detail = detail, timestamp = System.currentTimeMillis(), success = success))
    private fun readLimited(input: java.io.InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream(); val buffer = ByteArray(8192); var total = 0L
        while (true) { val n = input.read(buffer); if (n < 0) break; total += n; require(total <= maxBytes) { "الملف يتجاوز الحد المسموح للاستيراد" }; out.write(buffer, 0, n) }
        return out.toByteArray()
    }
    fun displayName(uri: Uri): String {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) return it.getString(0) }
        return uri.lastPathSegment ?: "import.json"
    }
    suspend fun backupZip(password: CharArray): ByteArray {
        // Snapshot all database rows under one Room transaction, then perform ZIP work outside it.
        val snapshot = db.withTransaction {
            db.conversations().allOnce().map { c ->
                Triple(decryptConversation(c), messages(c.id), attachments(c.id))
            }
        }
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            val entryDigests = mutableListOf<Pair<String, String>>()
            snapshot.forEach { (plainConversation, plainMessages, attachments) ->
                val c = plainConversation
                val payload = com.claudeextractor.domain.Exporters.render("json", plainConversation, plainMessages, attachments).toByteArray()
                val safeEntryId = java.util.UUID.nameUUIDFromBytes(c.id.toByteArray(Charsets.UTF_8)).toString()
                val entryName = "$safeEntryId.json"
                val digest = java.security.MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
                val jsonZipPath = "conversations/$entryName"
                entryDigests += jsonZipPath to digest
                zip.putNextEntry(ZipEntry(jsonZipPath)); zip.write(payload); zip.closeEntry()
                attachments.filter { it.contentSaved && it.relativePath.isNotBlank() }.forEach { attachment ->
                    val bytes = attachmentBytes(attachment.relativePath, attachment.sha256)
                    val path = "attachments/${attachment.relativePath}"
                    val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                    check(hash == attachment.sha256) { "فشل التحقق من المرفق قبل النسخ الاحتياطي: ${attachment.displayName}" }
                    entryDigests += path to hash
                    zip.putNextEntry(ZipEntry(path)); zip.write(bytes); zip.closeEntry()
                }
            }
            val manifest = buildString {
                append("Claude Extractor backup v1\n")
                append("conversations=").append(snapshot.size).append('\n')
                append("format=json\n")
                append("sha256_entries=\n")
                entryDigests.forEach { (name, hash) -> append(hash).append("  ").append(name).append('\n') }
            }
            zip.putNextEntry(ZipEntry("backup_manifest.txt")); zip.write(manifest.toByteArray()); zip.closeEntry()
        }
        require(bytes.size() <= 250L * 1024 * 1024) { "حجم النسخة الاحتياطية يتجاوز الحد المسموح" }
        log("BACKUP", "إنشاء نسخة احتياطية مشفرة AES-256-GCM من ${snapshot.size} محادثة", true)
        return LocalCrypto.encryptBackup(bytes.toByteArray(), password)
    }
}

package com.claudeextractor.domain

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

data class ParsedAttachment(
    val kind: String,
    val displayName: String,
    val relativePath: String = "",
    val mimeType: String = "application/octet-stream",
    val sha256: String = "",
    val contentSaved: Boolean = false,
    val sourceReference: String = "",
    val skipped: Boolean = false,
    val savedFile: String = "",
    val content: String = ""
)
data class ParsedCodeBlock(val lang: String = "", val code: String = "")
data class ParsedLink(val text: String = "", val href: String = "")
data class ParsedMessage(
    val role: String,
    val text: String,
    val markdown: String = "",
    val createdAt: String = "",
    val html: String = "",
    val attachments: List<ParsedAttachment> = emptyList(),
    val codeBlocks: List<ParsedCodeBlock> = emptyList(),
    val links: List<ParsedLink> = emptyList(),
    val sourceIndex: Int = -1
)
data class ParsedConversation(
    val sourceId: String, val title: String, val url: String, val language: String,
    val messages: List<ParsedMessage>, val completeness: String, val warnings: List<String>,
    val sourceFingerprint: String = "", val sourceFingerprintVersion: Int = 0
)

object ConversationParser {
    fun parse(raw: String, fileName: String): ParsedConversation {
        val root = JSONObject(raw.trim())
        val data = root.optJSONObject("conversation") ?: root
        val meta = data.optJSONObject("meta") ?: root.optJSONObject("meta") ?: JSONObject()
        val sourceId = data.optString("uuid").ifBlank { data.optString("id").ifBlank { data.optString("conversation_id").ifBlank { meta.optString("chat_id").ifBlank { UUID.randomUUID().toString() } } } }
        val title = data.optString("title").ifBlank { data.optString("name").ifBlank { meta.optString("title").ifBlank { fileName.substringBeforeLast('.') } } }
        val url = data.optString("url").ifBlank { data.optString("source_url").ifBlank { meta.optString("url") } }
        val rawMessages = data.optJSONArray("messages") ?: data.optJSONArray("chat_messages") ?: root.optJSONArray("messages") ?: JSONArray()
        require(rawMessages.length() > 0) { "لم يتم العثور على رسائل بصيغة معروفة في الملف" }
        val messages = mutableListOf<ParsedMessage>()
        for (i in 0 until rawMessages.length()) {
            val m = rawMessages.optJSONObject(i) ?: continue
            val roleRaw = m.optString("role").ifBlank { m.optString("sender") }.lowercase()
            val role = when { roleRaw.contains("human") || roleRaw.contains("user") -> "user"; roleRaw.contains("assistant") || roleRaw.contains("claude") -> "assistant"; else -> roleRaw.ifBlank { "unknown" } }
            val text = extractText(m)
            val attachments = parseAttachments(m)
            val codeBlocks = parseCodeBlocks(m)
            if (text.isNotBlank() || attachments.isNotEmpty() || codeBlocks.isNotEmpty()) messages += ParsedMessage(
                role, text, m.optString("markdown"), m.optString("created_at"), m.optString("html"), attachments, codeBlocks, parseLinks(m), m.optInt("index", i + 1)
            )
        }
        require(messages.isNotEmpty()) { "الملف لا يحتوي على رسائل نصية قابلة للاستيراد" }
        val warnings = mutableListOf<String>()
        if (messages.first().role != "user") warnings += "first_not_user: أول رسالة ليست من المستخدم؛ لا يمكن إثبات اكتمال السجل"
        if (messages.any { it.role !in setOf("user", "assistant") }) warnings += "role_mismatch: توجد رسائل بأدوار غير معروفة أو غير مدعومة: ${messages.filter { it.role !in setOf("user", "assistant") }.map { it.role }.distinct().joinToString(", ")}"
        if (messages.zipWithNext().any { (a, b) -> a.role == b.role && a.text == b.text && a.markdown == b.markdown }) warnings += "duplicate_message: توجد رسائل متطابقة متجاورة؛ لم تُحذف تلقائياً"
        val rawCount = rawMessages.length()
        if (messages.size != rawCount) warnings += "message_parse_gap: تعذر تحليل ${rawCount - messages.size} عنصر رسالة"
        val indices = (0 until rawMessages.length()).mapNotNull { i -> rawMessages.optJSONObject(i)?.let { obj -> if (obj.has("index")) obj.optInt("index", -1) else null } }.filter { it >= 0 }
        if (indices.isNotEmpty() && indices.zipWithNext().any { (a, b) -> b <= a || b - a > 1 }) warnings += "gap: توجد فجوات أو فهارس رسائل غير مرتبة"
        val language = data.optString("language").ifBlank { meta.optString("lang") }
        val metaCompleteness = meta.optString("completeness")
        val sourceFingerprint = meta.optString("content_hash")
        val sourceFingerprintVersion = meta.optInt("fingerprint_version", 0)
        if (sourceFingerprintVersion == 2 && sourceFingerprint.isNotBlank()) {
            val computed = Integrity.canonicalHash(title, url, language, messages)
            if (!computed.equals(sourceFingerprint, ignoreCase = true)) warnings += "fingerprint_mismatch: بصمة SHA-256 المصدر لا تطابق المحتوى المستورد"
        }
        val sourceWarnings = meta.optJSONArray("warnings")
        val sourceWarningCodes = if (sourceWarnings == null) emptyList() else
            (0 until sourceWarnings.length()).mapNotNull { sourceWarnings.optString(it).takeIf(String::isNotBlank) }
        if (sourceWarningCodes.isNotEmpty()) warnings += "source_warnings: ${sourceWarningCodes.joinToString(", ")}"
        val unconfirmedOnly = setOf("first_not_user", "top_not_confirmed", "first_not_confirmed", "last_not_confirmed")
        val sourceHasPartialWarning = sourceWarningCodes.any { code -> code.substringBefore(":") !in unconfirmedOnly }
        // A selected local file cannot prove the remote history is complete; source completeness is only a claim.
        val hasStructuralProblem = warnings.any { it.startsWith("gap:") || it.startsWith("role_mismatch:") || it.startsWith("message_parse_gap:") || it.startsWith("fingerprint_mismatch:") }
        val completeness = when {
            hasStructuralProblem || sourceHasPartialWarning || metaCompleteness == "partial" -> "partial"
            else -> "unconfirmed"
        }
        if (metaCompleteness == "complete") warnings += "source_claims_complete: الملف المصدر يعلن اكتماله، لكن Android لا يستطيع إعادة إثبات ذلك من الملف وحده"
        return ParsedConversation(sourceId, title, url, language, messages, completeness, warnings, sourceFingerprint, sourceFingerprintVersion)
    }

    private fun parseAttachments(message: JSONObject): List<ParsedAttachment> {
        val root = message.optJSONObject("attachments") ?: return emptyList()
        val result = mutableListOf<ParsedAttachment>()
        fun readArray(key: String, kind: String, nameKey: String, pathKey: String, hashKey: String, savedKey: String) {
            val array = root.optJSONArray(key) ?: return
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val name = item.optString(nameKey)
                val path = item.optString(pathKey)
                result += ParsedAttachment(
                    kind = kind, displayName = name, relativePath = path,
                    mimeType = item.optString("mime_type").ifBlank { item.optString("mime").ifBlank { inferMime(name.ifBlank { path }) } },
                    sha256 = item.optString(hashKey), contentSaved = item.optBoolean(savedKey, path.isNotBlank()),
                    sourceReference = item.optString("source").ifBlank { item.optString("url") },
                    skipped = item.optBoolean("skipped", false), savedFile = item.optString("saved_file"), content = item.optString("content")
                )
            }
        }
        val images = root.optJSONArray("images")
        if (images != null) for (i in 0 until images.length()) {
            val item = images.optJSONObject(i) ?: continue
            val path = item.optString("file")
            result += ParsedAttachment("image", item.optString("alt"), path,
                item.optString("mime_type").ifBlank { inferMime(path.ifBlank { item.optString("alt") }) }, item.optString("sha256"),
                path.isNotBlank() && !item.optBoolean("skipped", false), item.optString("source"),
                item.optBoolean("skipped", false))
        }
        readArray("files", "file", "name", "saved_file", "sha256", "content_saved")
        readArray("artifacts", "artifact", "title", "content_file", "content_sha256", "content_saved")
        return result
    }

    private fun inferMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"; "jpg", "jpeg" -> "image/jpeg"; "gif" -> "image/gif"; "webp" -> "image/webp"; "svg" -> "image/svg+xml"
        "pdf" -> "application/pdf"; "txt" -> "text/plain"; "md" -> "text/markdown"; "html", "htm" -> "text/html"
        "json" -> "application/json"; "zip" -> "application/zip"; "csv" -> "text/csv"
        else -> "application/octet-stream"
    }

    private fun parseCodeBlocks(message: JSONObject): List<ParsedCodeBlock> {
        val array = message.optJSONArray("code_blocks") ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let { item -> ParsedCodeBlock(item.optString("lang"), item.optString("code")) } }
    }

    private fun parseLinks(message: JSONObject): List<ParsedLink> {
        val array = message.optJSONArray("links") ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let { item -> ParsedLink(item.optString("text"), item.optString("href")) } }
    }

    private fun extractText(m: JSONObject): String {
        listOf("text", "content", "message", "markdown").forEach { key ->
            val v = m.opt(key)
            if (v is String && v.isNotBlank()) return v
            if (v is JSONArray) {
                val parts = (0 until v.length()).mapNotNull { idx ->
                    val item = v.opt(idx)
                    when (item) { is String -> item; is JSONObject -> item.optString("text").ifBlank { item.optString("content") }; else -> null }
                }
                if (parts.isNotEmpty()) return parts.joinToString("\n")
            }
        }
        return ""
    }
}

object Integrity {
    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Exact port of the desktop V2 conversation_fingerprint canonical payload. */
    fun canonicalHash(title: String, url: String, lang: String, messages: List<ParsedMessage>): String {
        val payload = JSONObject().apply {
            put("version", 2); put("title", title); put("url", url); put("lang", lang)
            put("messages", JSONArray().apply {
                messages.forEach { m ->
                    val images = m.attachments.filter { it.kind == "image" }
                    val files = m.attachments.filter { it.kind == "file" }
                    val artifacts = m.attachments.filter { it.kind == "artifact" }
                    put(JSONObject().apply {
                        put("role", m.role); put("text", m.text); put("markdown", m.markdown); put("html", m.html)
                        put("code_blocks", JSONArray().apply { m.codeBlocks.forEach { put(JSONObject().put("lang", it.lang).put("code", it.code)) } })
                        put("links", JSONArray().apply { m.links.forEach { put(JSONObject().put("text", it.text).put("href", it.href)) } })
                        put("images", JSONArray().apply { images.forEach { a ->
                            put(JSONObject().put("file", a.relativePath).put("alt", a.displayName).put("sha256", a.sha256)
                                .put("skipped", a.skipped).put("source", if (a.relativePath.isBlank()) a.sourceReference else ""))
                        } })
                        put("files", JSONArray().apply { files.forEach { a ->
                            put(JSONObject().put("name", a.displayName).put("saved_file", a.savedFile.ifBlank { a.relativePath })
                                .put("sha256", a.sha256).put("content_saved", a.contentSaved))
                        } })
                        put("artifacts", JSONArray().apply { artifacts.forEach { a ->
                            put(JSONObject().put("title", a.displayName).put("content_file", a.relativePath)
                                .put("content_sha256", a.sha256).put("content_saved", a.contentSaved).put("content", a.content))
                        } })
                    })
                }
            })
        }
        return sha256(canonicalJson(payload).toByteArray(Charsets.US_ASCII))
    }

    private fun canonicalJson(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(",", "{", "}") { key ->
            quote(key) + ":" + canonicalJson(value.get(key))
        }
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonicalJson(value.get(it)) }
        is String -> quote(value)
        is Boolean, is Number -> value.toString()
        else -> quote(value.toString())
    }

    private fun quote(value: String): String = buildString {
        append('"')
        value.forEach { ch ->
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20 || ch.code > 0x7e) append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
        append('"')
    }
}

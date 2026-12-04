package com.claudeextractor.domain

import com.claudeextractor.data.ConversationEntity
import com.claudeextractor.data.MessageEntity
import com.claudeextractor.data.AttachmentEntity
import org.json.JSONArray
import org.json.JSONObject

object Exporters {
    fun render(format: String, c: ConversationEntity, messages: List<MessageEntity>, attachments: List<AttachmentEntity> = emptyList()): String = when (format.lowercase()) {
        "md", "markdown" -> markdown(c, messages, attachments)
        "html" -> html(c, messages, attachments)
        "txt" -> text(messages, attachments)
        "json" -> json(c, messages, attachments).toString(2)
        else -> error("صيغة تصدير غير مدعومة")
    }
    private fun markdown(c: ConversationEntity, ms: List<MessageEntity>, attachments: List<AttachmentEntity>) = buildString {
        append("# ").append(c.title).append("\n\n")
        append("- Conversation ID: ").append(c.sourceId).append("\n- Messages: ").append(ms.size).append("\n- SHA-256: ").append(c.contentHash).append("\n- Completeness: ").append(c.completeness).append("\n\n---\n\n")
        ms.forEach { message ->
            append(if (message.role == "user") "## أنت" else if (message.role == "assistant") "## Claude" else "## ${message.role}").append("\n\n")
            append(message.markdown.ifBlank { message.text }).append("\n\n")
            val linked = attachments.filter { it.messagePosition == message.position }
            linked.forEach { a -> append("- 📎 ").append(a.displayName).append(if (a.contentSaved) " (محفوظ)" else " (المحتوى غير متاح)").append("\n") }
            append("\n---\n\n")
        }
    }
    private fun text(ms: List<MessageEntity>, attachments: List<AttachmentEntity>) = ms.joinToString("\n\n--------------------\n\n") { m ->
        val names = attachments.filter { it.messagePosition == m.position }.joinToString("\n") { a -> "[${a.kind}] ${a.displayName} — ${if (a.contentSaved) "saved" else "metadata only"}" }
        (if (m.role == "user") "أنت" else if (m.role == "assistant") "Claude" else m.role) + ":\n" + m.text + if (names.isBlank()) "" else "\n" + names
    }
    private fun html(c: ConversationEntity, ms: List<MessageEntity>, attachments: List<AttachmentEntity>): String {
        fun e(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
        return """<!doctype html><html lang="ar"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>${e(c.title)}</title><style>body{font:16px system-ui;max-width:900px;margin:2rem auto;padding:0 1rem;background:#11131a;color:#eee}.msg{padding:1rem;margin:1rem 0;border-radius:12px;background:#20232d;white-space:pre-wrap}.user{border-inline-start:4px solid #9c85ff}.assistant{border-inline-start:4px solid #55b99b}</style><h1>${e(c.title)}</h1><p>${ms.size} رسالة · SHA-256 ${e(c.contentHash)}</p>${ms.joinToString("") { m -> "<section class='msg ${if (m.role == "user") "user" else "assistant"}'><b>${e(m.role)}</b><p>${e(m.markdown.ifBlank { m.text })}</p>${attachments.filter { it.messagePosition == m.position }.joinToString("") { a -> "<small>📎 ${e(a.displayName)} — ${if (a.contentSaved) "saved" else "metadata only"}</small>" }}</section>" }}</html>"""
    }
    private fun json(c: ConversationEntity, ms: List<MessageEntity>, attachments: List<AttachmentEntity>) = JSONObject().apply {
        put("schema_version", 1); put("conversation_id", c.sourceId); put("title", c.title); put("source_url", c.sourceUrl); put("language", c.language); put("content_hash", c.contentHash); put("completeness", c.completeness)
        put("messages", JSONArray().apply { ms.forEach { m ->
            val perMessage = attachments.filter { it.messagePosition == m.position }
            put(JSONObject().put("index", if (m.sourceIndex > 0) m.sourceIndex else m.position + 1).put("role", m.role).put("text", m.text).put("markdown", m.markdown).put("html", m.html).put("code_blocks", JSONArray(m.codeBlocksJson)).put("links", JSONArray(m.linksJson)).put("created_at", m.createdAt).put("position", m.position)
                .put("attachments", JSONObject().apply {
                    listOf("image", "file", "artifact").forEach { kind ->
                        val key = when (kind) { "image" -> "images"; "file" -> "files"; else -> "artifacts" }
                        put(key, JSONArray().apply {
                            perMessage.filter { it.kind == kind }.forEach { a ->
                                put(JSONObject()
                                    .put("alt", if (kind == "image") a.displayName else "")
                                    .put("name", a.displayName).put("title", a.displayName)
                                    .put("file", if (a.contentSaved) "attachments/${a.relativePath}" else "")
                                    .put("saved_file", if (a.contentSaved && kind == "file") "attachments/${a.relativePath}" else "")
                                    .put("content_file", if (a.contentSaved && kind == "artifact") "attachments/${a.relativePath}" else "")
                                    .put("mime_type", a.mimeType).put("sha256", a.sha256)
                                    .put("content_sha256", a.sha256).put("content_saved", a.contentSaved)
                                    .put("skipped", !a.contentSaved).put("source", a.sourceReference))
                            }
                        })
                    }
                }))
        } })
    }
}

package com.kk.ai_image_generator_app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns

import java.io.IOException
import java.net.HttpURLConnection
import java.util.UUID

import org.json.JSONArray
import org.json.JSONObject

internal data class ChatPage<T>(val items: List<T>, val next: String?)

internal data class ChatConversation(val id: String, val title: String)

internal data class ChatContext(val imageMode: Boolean, val generating: Boolean)

internal data class ChatAttachment(val id: String, val name: String, val thumbnail: String?)

internal data class ChatReply(
    val id: String,
    val text: String,
    val status: String,
    val revision: Long,
    val reasoningReceived: Boolean = false
) {
    val pending: Boolean get() = status == "QUEUED" || status == "RUNNING"
}

internal data class ChatTurn(
    val id: String,
    val text: String,
    val attachments: List<ChatAttachment>,
    val reply: ChatReply?,
    val image: ChatImage?,
    val imageVersions: List<ChatImage>
)

internal data class ChatImage(
    val id: String,
    val status: String,
    val prompt: String,
    val rewrittenPrompt: String?,
    val assets: List<String>,
    val base: String?,
    val ratio: String,
    val resolution: String,
    val error: String?
) {
    val complete: Boolean get() = status == "COMPLETED"
    val pending: Boolean get() = !complete && status != "FAILED"

    fun path(variant: String) = path(id, variant)

    companion object {
        fun path(id: String, variant: String) = "/chat/images/$id/$variant"
    }
}

internal class ChatRepository(
    context: Context,
    private val transport: CurtainRepository,
    private val account: Session
) {
    private val resolver = context.contentResolver
    private val preferences = context.getSharedPreferences("curtain", Context.MODE_PRIVATE)
    private val selectedKey = "chat-conversation-" + account.id

    fun selected(): String? = preferences.getString(selectedKey, null)

    fun remember(id: String?) {
        preferences.edit().putString(selectedKey, id).apply()
    }

    fun conversations(cursor: String? = null): ChatPage<ChatConversation> =
        page(json("/chat/conversations" + query("cursor", cursor)), ::conversation)

    fun create(): ChatConversation = conversation(json("/chat/conversations", JSONObject()))

    fun messages(id: String, cursor: String? = null): ChatPage<ChatTurn> =
        page(json("/chat/conversations/$id/messages" + query("before", cursor)), ::turn)

    fun context(id: String): ChatContext {
        val value = json("/chat/conversations/$id/image-context")
        return ChatContext(value.getString("mode") == "image", value.getBoolean("generating"))
    }

    fun mode(id: String, image: Boolean) {
        json("/chat/conversations/$id/image-mode", JSONObject().put("mode", if (image) "image" else "chat"), "PUT")
    }

    fun send(id: String, body: JSONObject): ChatReply =
        submitted(json("/chat/conversations/$id/messages", body))

    fun sendImage(id: String, body: JSONObject): ChatImage =
        image(json("/chat/conversations/$id/images", body))

    fun image(id: String): ChatImage = image(json("/chat/images/$id"))

    fun retry(messageId: String, body: JSONObject): ChatReply =
        submitted(json("/chat/messages/$messageId/replies", body))

    fun stop(replyId: String): ChatReply =
        reply(json("/chat/replies/$replyId/stop", JSONObject()))

    fun events(
        id: String,
        connected: (HttpURLConnection) -> Unit,
        receive: (String, JSONObject) -> Boolean
    ) {
        transport.request("/chat/replies/$id/events", account, prepare = {
            readTimeout = 15000
            setRequestProperty("Accept", "text/event-stream")
            connected(this)
        }) { connection ->
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                var event = ""
                val data = StringBuilder()
                while (!Thread.currentThread().isInterrupted) {
                    val line = reader.readLine() ?: break
                    when {
                        line.startsWith("event:") -> event = line.substringAfter(':').trim()
                        line.startsWith("data:") -> data.append(line.substringAfter(':').trimStart()).append('\n')
                        line.isEmpty() -> {
                            if (data.isNotEmpty() && !receive(event, JSONObject(data.toString()))) break
                            event = ""
                            data.clear()
                        }
                    }
                }
            }
        }
    }

    fun uploadAsset(uri: Uri) = transport.upload(account, uri)

    fun uploadAttachment(uri: Uri): ChatAttachment {
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?: uri.lastPathSegment.orEmpty().substringAfterLast('/').ifBlank { "附件" }
        val filename = name.replace(Regex("[\r\n\"]"), "_")
        val mediaType = resolver.getType(uri) ?: "application/octet-stream"
        val boundary = "curtain-" + UUID.randomUUID()
        return transport.request("/chat/attachments", account, "POST", {
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            setChunkedStreamingMode(32 * 1024)
            val source = resolver.openInputStream(uri) ?: throw IOException("无法读取附件")
            source.use { input ->
                outputStream.use { output ->
                    output.write(("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; " +
                        "filename=\"$filename\"\r\nContent-Type: $mediaType\r\n\r\n").toByteArray())
                    input.copyTo(output)
                    output.write("\r\n--$boundary--\r\n".toByteArray())
                }
            }
        }) { connection ->
            attachment(JSONObject(connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }))
        }
    }

    private fun query(key: String, value: String?) = value?.let { "?$key=" + Uri.encode(it) }.orEmpty()

    private fun json(path: String, body: JSONObject? = null, method: String = if (body == null) "GET" else "POST"): JSONObject =
        transport.jsonRequest(path, account, body, method) { connection ->
            if (connection.responseCode == 204) JSONObject()
            else JSONObject(connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        }

    private fun <T> page(value: JSONObject, parse: (JSONObject) -> T): ChatPage<T> =
        ChatPage(value.getJSONArray("items").objects().map(parse), value.optional("nextCursor"))

    private fun conversation(value: JSONObject) = ChatConversation(value.getString("id"), value.getString("title"))

    private fun turn(value: JSONObject): ChatTurn {
        val active = value.optional("activeReplyId")
        val selected = value.getJSONArray("replies").objects().firstOrNull { it.optString("replyId") == active }
        return ChatTurn(value.getString("id"), value.optString("text"),
            value.getJSONArray("attachments").objects().map(::attachment), selected?.let(::reply),
            value.optJSONObject("image")?.let(::image), value.optJSONArray("imageVersions")?.objects()?.map(::image).orEmpty())
    }

    private fun attachment(value: JSONObject) = ChatAttachment(value.getString("attachmentId"),
        value.getString("filename"), value.optional("thumbnailUrl")?.removePrefix("/api"))

    private fun image(value: JSONObject): ChatImage {
        val assets = value.getJSONArray("assetIds")
        return ChatImage(value.getString("jobId"), value.getString("status"), value.getString("prompt"),
            value.optional("rewrittenPrompt"), List(assets.length()) { assets.getString(it) }, value.optional("baseJobId"),
            value.getString("ratio"), value.getString("resolution"), value.optional("error"))
    }

    private fun JSONObject.optional(key: String) = if (isNull(key)) null else getString(key)

    private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

    private fun submitted(value: JSONObject) = ChatReply(value.getString("replyId"), "", value.getString("status"), 0)

    companion object {
        fun reply(value: JSONObject) = ChatReply(value.getString("replyId"), value.optString("text"),
            value.getString("status"), value.optLong("revision"), value.optBoolean("reasoningReceived"))
    }
}

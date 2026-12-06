package com.ggchat.android.core.backend.mcloud

import com.ggchat.android.core.backend.StreamChunk
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * 把服务端帧归约为正文补丁。WebSocket 回调与 stop() 的串行化由后端负责，
 * 因而这里可以保持纯 Kotlin、同步且容易做单帧/乱序边界测试。
 */
internal class MCloudStreamReducer {
    private val json = Json
    private val emittedContent = StringBuilder()
    private val searchCitations = linkedMapOf<String, String?>()

    var roundId: String? = null
        private set
    var stopped: Boolean = false
        private set
    var finished: Boolean = false
        private set

    /** @return 可立即停止的 roundId；尚未收到 started 或已结束时为 null。 */
    fun stop(): String? {
        if (stopped || finished) return null
        stopped = true
        return roundId
    }

    fun accept(text: String): List<StreamChunk> {
        if (stopped || finished) return emptyList()
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: return emptyList() // 包括独立的“连接成功”文本。

        serviceError(root)?.let { error ->
            finished = true
            return listOf(StreamChunk.Failure(error))
        }
        if (root.string("type") != "res" || root.string("event") != "agent") return emptyList()
        val payload = root["payload"] as? JsonObject ?: return emptyList()

        when (payload.string("phase")) {
            "started" -> {
                payload.string("roundId")?.let { roundId = it }
                val sessionId = payload.string("sessionId")?.takeIf { it.isNotEmpty() }
                    ?: return emptyList()
                return listOf(StreamChunk.Session(sessionId))
            }
            "stopped" -> {
                stopped = true
                return emptyList()
            }
        }

        when (payload.string("stream")) {
            "lifecycle" -> {
                if (payload.string("phase") != "final") return emptyList()
                finished = true
                return listOf(StreamChunk.Done())
            }
            "tool" -> return searchAnnotations(payload)
            "assistant" -> Unit
            else -> return emptyList()
        }

        return when (payload.string("phase")) {
            "update" -> contentBlocks(payload).mapNotNull { block ->
                val delta = (block["deltaContent"] as? JsonObject)?.string("content")
                    ?.takeIf { it.isNotEmpty() }
                    ?: return@mapNotNull null
                emittedContent.append(delta)
                StreamChunk.Content(delta)
            }
            "final" -> {
                val fullContent = contentBlocks(payload)
                    .mapNotNull { it.string("fullContent") }
                    .joinToString(separator = "")
                if (fullContent.isEmpty()) return emptyList()

                // fullContent 是全文而不是增量。只补已经发出的正文后面的后缀；
                // 若服务端全文与已发增量不一致，不重发全文，避免重复正文。
                val sent = emittedContent.toString()
                val suffix = if (fullContent.startsWith(sent)) {
                    fullContent.substring(sent.length)
                } else {
                    ""
                }
                if (suffix.isEmpty()) return emptyList()
                emittedContent.append(suffix)
                listOf(StreamChunk.Content(suffix))
            }
            else -> emptyList()
        }
    }

    /** MCloud 的搜索结果没有正文 span；保留 URL/标题，让现有来源列表和引用角标负责打开链接。 */
    private fun searchAnnotations(payload: JsonObject): List<StreamChunk> {
        if (payload.string("phase") != "final") return emptyList()
        var changed = false
        val blocks = (payload["blocks"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        for (block in blocks) {
            if (block.string("blockType") != "tool" || block.string("toolCode") != "web_search") continue
            val reference = block["reference"] as? JsonObject ?: continue
            val products = reference["productList"] as? JsonObject ?: continue
            val results = products["networkSearchInfoList"] as? JsonArray ?: continue
            for (element in results) {
                val result = element as? JsonObject ?: continue
                val url = result.string("url")?.takeIf { it.isNotBlank() } ?: continue
                val title = result.string("title")?.takeIf { it.isNotBlank() }
                if (searchCitations[url] != title || url !in searchCitations) changed = true
                searchCitations[url] = title
            }
        }
        if (!changed) return emptyList()
        val annotations = buildJsonArray {
            searchCitations.forEach { (url, title) ->
                addJsonObject {
                    putJsonObject("url_citation") {
                        put("url", url)
                        title?.let { put("title", it) }
                    }
                }
            }
        }
        return listOf(StreamChunk.Annotations(annotations.toString()))
    }

    private fun contentBlocks(payload: JsonObject): List<JsonObject> =
        (payload["blocks"] as? JsonArray).orEmpty().mapNotNull { element ->
            (element as? JsonObject)?.takeIf { it.string("blockType") == "content" }
        }

    private fun serviceError(root: JsonObject): String? {
        val payload = root["payload"] as? JsonObject
        val hasError = root["errorCode"] != null || root["errorMessage"] != null ||
            payload?.get("errorCode") != null || payload?.get("errorMessage") != null ||
            root.string("type") == "error"
        if (!hasError) return null

        val message = payload?.string("errorMessage") ?: root.string("errorMessage") ?:
            payload?.string("message") ?: root.string("message")
        val code = payload?.string("errorCode") ?: root.string("errorCode")
        return when {
            !message.isNullOrBlank() -> message
            !code.isNullOrBlank() -> "服务错误（$code）"
            else -> "服务错误"
        }
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}

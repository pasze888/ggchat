package com.ggchat.android.core.backend.mcloud

import com.ggchat.android.core.backend.StreamChunk
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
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
    private val emittedReasoning = StringBuilder()
    private val searchCitations = linkedMapOf<String, String?>()
    private val startedSearchTools = mutableSetOf<String>()
    private val completedSearchTools = mutableSetOf<String>()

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
            "tool" -> return toolChunks(payload)
            "assistant" -> Unit
            else -> return emptyList()
        }

        return when (payload.string("phase")) {
            "update" -> assistantUpdate(payload)
            "final" -> assistantFinal(payload)
            else -> emptyList()
        }
    }

    private fun assistantUpdate(payload: JsonObject): List<StreamChunk> {
        val out = mutableListOf<StreamChunk>()
        blocks(payload).forEach { block ->
            val type = block.string("blockType")
            val deltaBox = block["deltaContent"] as? JsonObject
            val delta = when (type) {
                "reasoning_content", "deep_thinking" ->
                    deltaBox?.string("content") ?: deltaBox?.string("reasoning_content")
                "content" -> deltaBox?.string("content")
                else -> null
            }?.takeIf { it.isNotEmpty() } ?: return@forEach
            when (type) {
                "reasoning_content", "deep_thinking" -> {
                    emittedReasoning.append(delta)
                    out += StreamChunk.Reasoning(delta)
                }
                "content" -> {
                    emittedContent.append(delta)
                    out += StreamChunk.Content(delta)
                }
            }
        }
        return out
    }

    private fun assistantFinal(payload: JsonObject): List<StreamChunk> {
        val out = mutableListOf<StreamChunk>()
        val reasoning = blocks(payload)
            .filter {
                val type = it.string("blockType")
                type == "reasoning_content" || type == "deep_thinking"
            }
            .mapNotNull(::fullText)
            .joinToString("")
        val content = blocks(payload)
            .filter { it.string("blockType") == "content" }
            .mapNotNull(::fullText)
            .joinToString("")
        finalSuffix(reasoning, emittedReasoning).takeIf { it.isNotEmpty() }?.let {
            out += StreamChunk.Reasoning(it)
        }
        finalSuffix(content, emittedContent).takeIf { it.isNotEmpty() }?.let {
            out += StreamChunk.Content(it)
        }
        return out
    }

    /** fullContent 是全文，只补未发后缀；服务端改写前缀时不重复追加全文。 */
    private fun finalSuffix(full: String, emitted: StringBuilder): String {
        if (full.isEmpty()) return ""
        val sent = emitted.toString()
        val suffix = if (full.startsWith(sent)) full.substring(sent.length) else ""
        if (suffix.isNotEmpty()) emitted.append(suffix)
        return suffix
    }

    private fun fullText(block: JsonObject): String? =
        block.string("fullContent") ?: block.string("content") ?:
            (block["deltaContent"] as? JsonObject)?.string("content")

    /** 搜索开始、完成与引用共用同一批工具帧；final 缺少 start 时先补开始事件。 */
    private fun toolChunks(payload: JsonObject): List<StreamChunk> {
        val out = mutableListOf<StreamChunk>()
        val final = payload.string("phase") == "final"
        var citationsChanged = false
        blocks(payload).forEach { block ->
            if (block.string("blockType") != "tool" || block.string("toolCode") != "web_search") return@forEach
            val id = block.string("blockId")?.takeIf { it.isNotBlank() } ?: "web_search"
            if (startedSearchTools.add(id)) out += StreamChunk.ToolEvent(searchStartedJson())
            if (!final || !completedSearchTools.add(id)) return@forEach

            val sources = normalizedSearchResults(block)
            out += StreamChunk.ToolEvent(searchCompletedJson(sources))
            sources.forEach { source ->
                val url = source.string("url") ?: return@forEach
                val title = source.string("title")?.takeIf { it.isNotBlank() }
                if (searchCitations[url] != title || url !in searchCitations) citationsChanged = true
                searchCitations[url] = title
            }
        }
        if (citationsChanged) out += StreamChunk.Annotations(searchAnnotationsJson())
        return out
    }

    private fun normalizedSearchResults(block: JsonObject): List<JsonObject> {
        val reference = block["reference"] as? JsonObject ?: return emptyList()
        val products = reference["productList"] as? JsonObject ?: return emptyList()
        val results = products["networkSearchInfoList"] as? JsonArray ?: return emptyList()
        return results.mapNotNull { element ->
            val result = element as? JsonObject ?: return@mapNotNull null
            val url = result.string("url")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            buildJsonObject {
                put("url", url)
                result.string("title")?.takeIf { it.isNotBlank() }?.let { put("title", it) }
                result.string("siteName")?.let { put("site_name", it) }
                result.string("icon")?.let { put("site_icon", it) }
            }
        }
    }

    private fun searchStartedJson(): String = buildJsonObject {
        put("type", "call_started")
        putJsonObject("call") {
            putJsonObject("action") {
                put("type", "search")
                put("kind", "search")
                // MCloud 不提供实际查询词，不能编造。
                put("queries", JsonArray(emptyList()))
            }
        }
    }.toString()

    private fun searchCompletedJson(sources: List<JsonObject>): String = buildJsonObject {
        put("type", "call_completed")
        putJsonObject("call") {
            put("status", "finished")
            put("sources", JsonArray(sources))
        }
    }.toString()

    /** 来源角标与来源列表共用 URL；MCloud 不提供正文 span，因此不写 start/end index。 */
    private fun searchAnnotationsJson(): String = buildJsonArray {
        searchCitations.forEach { (url, title) ->
            addJsonObject {
                putJsonObject("url_citation") {
                    put("url", url)
                    title?.let { put("title", it) }
                }
            }
        }
    }.toString()

    private fun blocks(payload: JsonObject): List<JsonObject> =
        (payload["blocks"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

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

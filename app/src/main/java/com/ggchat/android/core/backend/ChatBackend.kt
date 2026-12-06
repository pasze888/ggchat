package com.ggchat.android.core.backend

import kotlinx.coroutines.flow.Flow

data class ChatTurn(
    val role: String,
    val content: String,
    /** M431：图片的 data URL（`data:image/jpeg;base64,...`），会以 `image_url` 内容块发给模型。 */
    val imageDataUrls: List<String> = emptyList(),
    /** M432：Files API 的 `file-api-...`，以  内容块引用（图片/文档都走它）。 */
    val fileIds: List<String> = emptyList(),
    /**
     * M508：assistant 轮次要**原样回传**的内容块（JSON 数组字符串）。
     *
     * 只有阅读链接（`read_link`）需要：`signature` 让服务端把网页正文拼回该轮提问末尾
     * （官方文档 `guides/web_tools/#多轮对话`）。为 null 时按 [content] 生成单个 text 块。
     */
    val blocksJson: String? = null,
    /**
     * M539：这一轮检索/打开过的来源（`标题 — URL` 形式的短字符串）。
     *
     * **只给摘要器看**（压缩早期对话时把来源保留进摘要），不进主请求 —— 主请求只认
     * [content] 与 [blocksJson]，不会序列化这个字段。空列表表示这一轮没有联网。
     */
    val sources: List<String> = emptyList(),
)

data class ChatRequest(
    val model: String,
    /**
     * M519：系统提示词（预设）。为 null 时各后端按自己的默认行为生成。
     * 第三方 OpenAI 兼容接口原先**完全没有 system 消息**，导致预设在那条路上不生效。
     */
    val system: String? = null,
    /** M525：采样参数（来自预设）；null = 不发送，用服务端默认。 */
    val temperature: Float? = null,
    val topP: Float? = null,
    val maxTokens: Int? = null,
    val thinking: Boolean,
    val messages: List<ChatTurn>,
    val search: Boolean = false,
    /**
     * M496：是否请求服务端生成会话标题。
     *
     * 官方 公开说明只在**会话还没有标题**时带
     * `title: { enabled: true }`，标题随 `message_delta.delta.title` 下发。
     */
    val wantTitle: Boolean = false,
    /** MCloud 服务端会话 ID；空值或空字符串表示由服务端创建新会话。 */
    val backendSessionId: String? = null,
)

sealed interface StreamChunk {
    data class Reasoning(val text: String) : StreamChunk
    data class Session(val id: String) : StreamChunk
    data class Content(val text: String) : StreamChunk
    data class ToolEvent(val json: String) : StreamChunk
    data class Annotations(val json: String) : StreamChunk
    data class Done(
        val promptTokens: Long = 0,
        val completionTokens: Long = 0,
        /**
         * M505：`message_delta.delta.stop_reason`（`end_turn` / `max_tokens` / `tool_use` / `refusal`）。
         *
         * 官方用 `max_tokens` 判断"回答被输出上限截断"，这类回答（以及用户主动停止的）可以「继续生成」
         * —— 见 公开说明  的 该判断。
         */
        val stopReason: String? = null,
    ) : StreamChunk
    data class Failure(val message: String) : StreamChunk

    /**
     * M508：阅读链接（`deepseek_read_url`）的原始块，**必须原样回传到下一轮**。
     *
     * 官方文档 `guides/web_tools/#多轮对话`：
     * 「阅读链接得到的网页由 `signature` 还原，拼到该轮用户消息的末尾……没有有效的 `signature` 时，
     * 该网页不会拼回，请求仍然正常执行。」
     * 官方 公开说明 该逻辑 也只回传 `kind == read_link` 的工具块，其他工具块不回传。
     *
     * @param useJson `server_tool_use` 块原文（`input.action == "read_link"`）
     * @param resultJson `web_fetch_tool_result` 块原文（含 `signature`）
     */
    data class ReadLink(val useJson: String? = null, val resultJson: String? = null) : StreamChunk

    /**
     * M509：本轮用量（**公开 API 的 `usage`，就是计费用的那份**）。
     *
     * 官方文档 `guides/web_tools/#billing`：最终 `message_delta` 的 `usage` 是整个请求的计费用量。
     * 字段：`input_tokens`（缓存未命中）、`cache_read_input_tokens`（缓存命中）、`output_tokens`、
     * `output_tokens_details.thinking_tokens`、`server_tool_use.web_search_requests/web_fetch_requests`。
     */
    data class Usage(
        val inputTokens: Long = 0,
        val cacheReadTokens: Long = 0,
        val cacheCreationTokens: Long = 0,
        val outputTokens: Long = 0,
        val thinkingTokens: Long = 0,
        val webSearchRequests: Long = 0,
        val webFetchRequests: Long = 0,
    ) : StreamChunk

    /** M496：服务端下发的会话标题（`message_delta.delta.title`）。 */
    data class Title(val text: String) : StreamChunk
}

interface ChatBackend {
    fun chat(request: ChatRequest): Flow<StreamChunk>

    /** 停止当前生成；不支持主动停止的后端无需实现。 */
    fun stop() = Unit
}

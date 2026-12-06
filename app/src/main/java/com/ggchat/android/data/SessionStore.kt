package com.ggchat.android.data

import android.content.Context
import com.ggchat.android.core.model.UsageBreakdown
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * M531：上下文压缩结果。
 * @param summary 模型产出的摘要
 * @param coveredCount 已被摘要覆盖的历史**轮次数**（请求时跳过前 N 条）
 */
@Serializable
data class StoredCompaction(
    val summary: String = "",
    val coveredCount: Int = 0,
    val createdAt: Long = 0L,
    /** M534：true = 这一次是「压缩失败 → 直接丢弃」，不是真的摘要过。 */
    val trimmed: Boolean = false,
)

@Serializable
data class StoredMessage(
    val role: String,
    val text: String = "",
    val thinking: String = "",
    val elapsed: Double? = null,
    val attachments: List<com.ggchat.android.core.model.Attachment> = emptyList(),
    // ---- M418（L2）：官方导出里有、以前我们没存的东西 ----
    /** FINISHED / INCOMPLETE / WIP / FAILED / CONTENT_FILTER / CONTENT_LENGTH_EXCEEDED / TIMEOUT */
    val status: String = "FINISHED",
    val insertedAt: Long? = null,
    val searches: List<StoredSearch> = emptyList(),
    val openedLinks: List<StoredOpenLink> = emptyList(),
    val readLinks: List<StoredReadLink> = emptyList(),
    /** M424：正文引用角标（实时回答才有；官方导出包不含这部分）。 */
    val citations: List<StoredCitation> = emptyList(),
    /** M427：同一轮回答的不同版本（重新生成会追加，不倒删）。空 = 只有上面那份。 */
    val versions: List<StoredVersion> = emptyList(),
    val versionIndex: Int = 0,
    /** M509：这一轮的原始用量（公开 API 的 `usage`，计费用量）。 */
    val usage: StoredUsage? = null,
    /** M509：用量明细（参考版 面板的数据结构，本地按官方价目表算好并冻结）。 */
    val usageBreakdown: UsageBreakdown? = null,
)

/** 一条回答的某个版本（重新生成产生）。 */
@Serializable
data class StoredVersion(
    val text: String = "",
    val thinking: String = "",
    val elapsed: Double? = null,
    val status: String = "FINISHED",
    val searches: List<StoredSearch> = emptyList(),
    val openedLinks: List<StoredOpenLink> = emptyList(),
    val citations: List<StoredCitation> = emptyList(),
    /** M509：原始用量 + 明细（重新生成时每版各存一份）。 */
    val usage: StoredUsage? = null,
    val usageBreakdown: UsageBreakdown? = null,
)

/**
 * M509：一轮请求的用量（公开 API `usage` 的镜像；字段含义见官方文档 billing 一节）。
 */
@Serializable
data class StoredUsage(
    val inputTokens: Long = 0,
    val cacheReadTokens: Long = 0,
    val cacheCreationTokens: Long = 0,
    val outputTokens: Long = 0,
    val thinkingTokens: Long = 0,
    val webSearchRequests: Long = 0,
    val webFetchRequests: Long = 0,
)

/** 正文引用：官方 API 的 `url_citation`，start/end 是正文里的字符偏移。 */
@Serializable
data class StoredCitation(
    val url: String = "",
    val title: String? = null,
    val startIndex: Int? = null,
    val endIndex: Int? = null,
)

/** 搜索步骤（官方 `TOOL_SEARCH`）：查询词 + 可见结果。 */
@Serializable
data class StoredSearch(
    val queries: List<String> = emptyList(),
    val results: List<StoredSearchResult> = emptyList(),
    val status: String? = null,
    /**
     * M506：官方 `TOOL_SEARCH.kind`（`search` / `deep_search` / `deep_image_search` …）。
     *
     * 不落盘时，重开会话拿回来是 null → 深度搜索的胶囊会退回「已阅读 N 个网页」（官方是「已搜索到」）。
     */
    val kind: String? = null,
)

@Serializable
data class StoredSearchResult(
    val url: String = "",
    val title: String = "",
    val snippet: String = "",
    val siteName: String? = null,
    /** 官方导出里的站点图标（`https://cdn.deepseek.com/site-icons/<domain>`）。 */
    val siteIcon: String? = null,
)

/** 边想边搜里打开的页面（官方 `TOOL_OPEN`）。 */
@Serializable
data class StoredOpenLink(
    val status: String? = null,
    val url: String? = null,
    val title: String? = null,
)

/**
 * 阅读链接（官方 `READ_LINK`）：url/title 用于展示，signature 用于服务端恢复正文。
 *
 * M508：多轮对话时要把这两块**原样回传**（官方 公开说明 该逻辑），因此同时存原始 JSON；
 * 没有 `signature` 的按官方规则不回传。
 */
@Serializable
data class StoredReadLink(
    val url: String? = null,
    val title: String? = null,
    val signature: String = "",
    /** `server_tool_use` 块原文（`input.action == "read_link"`）。 */
    val useJson: String? = null,
    /** `web_fetch_tool_result` 块原文（含 `signature`）。 */
    val resultJson: String? = null,
)

@Serializable
data class StoredSession(
    val id: String = UUID.randomUUID().toString(),
    var title: String = "新对话",
    var updatedAt: Long = System.currentTimeMillis(),
    var mode: String = "FAST",
    // 已确认决策：新会话默认双开；旧会话按已存值恢复（按会话记忆）。
    var thinking: Boolean = true,
    var search: Boolean = true,
    var pinned: Boolean = false,
    /** M526：该会话绑定的人设预设；null = 跟随全局当前预设。 */
    var presetId: String? = null,
    /** MCloud 服务端会话；只在 providerId 与当前 MCloud Provider 一致时复用。 */
    var mcloudSessionId: String? = null,
    var mcloudProviderId: String? = null,
    /** M531：早期对话的压缩摘要（见 StoredCompaction）；null = 没压缩过。 */
    var compaction: StoredCompaction? = null,
    val messages: MutableList<StoredMessage> = mutableListOf(),
)

/**
 * 轻量 JSON 持久化：会话与消息落一个文件。
 * 结构简单，后续要换 Room 时只需替换这一层。
 */
class SessionStore(private val context: Context) {

    private val file = File(context.filesDir, "sessions.json")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    /**
     * M632：读会话。
     * - 主文件读不出来时回退 `.bak`（原子写留下的备份）；
     * - 两份都坏时，把坏文件改名为 `sessions.json.corrupt-<时间戳>` 留证，再返回空表
     *   （之前是静默返回空 -> 用户会以为"历史被清了"，且原始数据被下一次保存覆盖掉）。
     */
    fun load(): MutableList<StoredSession> {
        if (!file.exists() && !AtomicJsonFile.backupFileFor(file).exists()) return mutableListOf()
        val text = AtomicJsonFile.readOrBackup(file) ?: return mutableListOf()
        val parsed = runCatching {
            json.decodeFromString(ListSerializer(StoredSession.serializer()), text).toMutableList()
        }.getOrNull()
        if (parsed != null) return parsed
        // 两份都解析失败：留证后返回空表，避免下一次 save 直接盖掉原始文件
        AtomicJsonFile.quarantine(file)
        return mutableListOf()
    }

    /**
     * M632：写会话 —— 原子写（`.tmp` → `fsync` → `rename`，旧文件留 `.bak`）。
     * **必须在后台线程调用**（序列化整表 + 写文件，会话多时是几十毫秒级）。
     */
    fun save(sessions: List<StoredSession>) {
        val text = json.encodeToString(ListSerializer(StoredSession.serializer()), sessions)
        runCatching { AtomicJsonFile.write(file, text) }
    }

    /**
     * 把通话页产生的新消息并进某个会话（官方：通话内容就是该会话里的普通消息，
     * 挂断后回到聊天页能直接看到，见   第 9 行）。
     *
     * 会话不存在时**新建一个**：从 App 直接发起通话（`currentSessionId` 还是 null、或该会话
     * 还没落盘）时，官方那边同样会生成一条会话，不能把通话内容丢掉。
     */
    fun appendMessages(sessionId: String?, title: String, messages: List<StoredMessage>) {
        if (messages.isEmpty()) return
        val list = load()
        val index = if (sessionId.isNullOrBlank()) -1 else list.indexOfFirst { it.id == sessionId }
        if (index >= 0) {
            val session = list[index]
            list[index] = session.copy(
                messages = (session.messages + messages).toMutableList(),
                updatedAt = System.currentTimeMillis(),
                // 通话由独立 DeepSeek 链路产生，旧 MCloud 服务端上下文已经缺回合。
                mcloudSessionId = null,
                mcloudProviderId = null,
            )
        } else {
            list += StoredSession(
                id = sessionId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
                title = title.ifBlank { "语音通话" },
                updatedAt = System.currentTimeMillis(),
                messages = messages.toMutableList(),
            )
        }
        save(list)
        SessionStoreBus.bump()
    }

    /**
     * M417：导入聊天记录——把一批会话并进本地（调用方已把"同 id 已存在"的过滤掉）。
     * 绝不删除、绝不覆盖已有会话。
     */
    fun appendSessions(newOnes: List<StoredSession>) {
        if (newOnes.isEmpty()) return
        val list = load()
        val existing = list.map { it.id }.toHashSet()
        list += newOnes.filter { it.id !in existing }
        save(list)
        SessionStoreBus.bump()
    }
}

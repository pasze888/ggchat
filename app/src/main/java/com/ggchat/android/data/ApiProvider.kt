package com.ggchat.android.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 可选聊天通道：OpenAI 兼容 HTTP/SSE，或 MCloud 私有 WebSocket。
 *
 * - 快速模式 / 专家模式分别绑定模型；
 * - 普通 Provider 保持原有 Key 存储行为；
 * - MCloud token 由 [MCloudTokenStore] 加密保存，Provider JSON 只保存元数据。
 */
/**
 * M475：思考参数风格。不同厂商写法不同，统一在这里选。
 * - [NONE]：不发任何思考参数（多数中转/第三方这样也能返回 reasoning）；
 * - [DEEPSEEK]：`thinking: {type: enabled|disabled}`；
 * - [OPENAI]：`reasoning_effort: medium`（开启时）；
 * - [QWEN]：`enable_thinking: true|false`。
 */
enum class ThinkingStyle(val label: String) {
    NONE("自动（不发参数）"),
    DEEPSEEK("DeepSeek 风格"),
    OPENAI("OpenAI 风格"),
    QWEN("通义风格"),
}

enum class ProviderProtocol { OPENAI, MCLOUD }

data class ApiProvider(
    val id: String,
    val name: String,
    val baseUrl: String,
    val apiKey: String,
    val models: List<String> = emptyList(),
    /** 快速模式用的模型；为空时依次回退到 models[0]。 */
    val fastModel: String? = null,
    /** 专家模式用的模型；为空时回退到 fastModel。 */
    val expertModel: String? = null,
    /** 支持深度思考（reasoning）的模型，决定「深度思考」开关是否可用。 */
    val reasoningModels: Set<String> = emptySet(),
    /** 支持图片输入的模型。 */
    val visionModels: Set<String> = emptySet(),
    /** M474：是否认 DeepSeek 的 `thinking` 对象（第三方接口一般不吃，发了会 400）。 */
    val thinkingSupported: Boolean = false,
    /** M474：是否认 `deepseek_web_search` 这类 server tools。 */
    val serverToolsSupported: Boolean = false,
    /** M475：思考参数风格（自动 = 不发参数，靠模型默认）。 */
    val thinkingStyle: ThinkingStyle = ThinkingStyle.NONE,
    val protocol: ProviderProtocol = ProviderProtocol.OPENAI,
    val deviceId: String = "",
    val lastFetchedAt: Long = 0L,
) {
    val fast: String? get() = fastModel?.takeIf { it.isNotBlank() } ?: models.firstOrNull()
    val expert: String? get() = expertModel?.takeIf { it.isNotBlank() } ?: fast
    fun supportsReasoning(model: String?): Boolean = model != null && model in reasoningModels
    fun supportsVision(model: String?): Boolean = model != null && model in visionModels
}

class ApiProviderStore(context: Context) {

    private val p = context.getSharedPreferences("api_providers", Context.MODE_PRIVATE)
    private val mcloudTokens = MCloudTokenStore(context)
    fun load(): List<ApiProvider> = runCatching {
        val raw = p.getString(KEY, null) ?: return emptyList()
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::decode) }
    }.getOrDefault(emptyList())

    fun save(list: List<ApiProvider>) {
        mcloudTokens.sync(
            list.filter { it.protocol == ProviderProtocol.MCLOUD }.associate { it.id to it.apiKey },
        )
        val arr = JSONArray()
        list.forEach { arr.put(encode(it)) }
        p.edit().putString(KEY, arr.toString()).apply()
    }

    fun upsert(provider: ApiProvider) {
        val list = load().toMutableList()
        val idx = list.indexOfFirst { it.id == provider.id }
        if (idx >= 0) list[idx] = provider else list.add(provider)
        save(list)
    }

    fun delete(id: String) {
        save(load().filterNot { it.id == id })
    }

    /** 当前用于聊天的 Provider；为 null 时用内置 DeepSeek（BuildConfig）。 */
    var activeId: String?
        get() = p.getString(KEY_ACTIVE, null)
        set(v) = p.edit().putString(KEY_ACTIVE, v).apply()

    fun active(): ApiProvider? = activeId?.let { id -> load().firstOrNull { it.id == id } }

    private fun encode(o: ApiProvider): JSONObject = ApiProviderJson.encode(o)

    private fun decode(o: JSONObject): ApiProvider = ApiProviderJson.decode(o, mcloudTokens::read)

    private companion object {
        const val KEY = "providers"
        const val KEY_ACTIVE = "active_id"
    }
}

internal object ApiProviderJson {
    fun encode(o: ApiProvider): JSONObject = JSONObject().apply {
        put("id", o.id)
        put("name", o.name)
        put("baseUrl", o.baseUrl)
        put("apiKey", if (o.protocol == ProviderProtocol.MCLOUD) "" else o.apiKey)
        put("models", JSONArray(o.models))
        put("fastModel", o.fastModel ?: JSONObject.NULL)
        put("expertModel", o.expertModel ?: JSONObject.NULL)
        put("reasoningModels", JSONArray(o.reasoningModels.toList()))
        put("visionModels", JSONArray(o.visionModels.toList()))
        put("thinkingSupported", o.thinkingSupported)
        put("serverToolsSupported", o.serverToolsSupported)
        put("thinkingStyle", o.thinkingStyle.name)
        put("protocol", o.protocol.name)
        put("deviceId", o.deviceId)
        put("lastFetchedAt", o.lastFetchedAt)
    }

    fun decode(o: JSONObject, mcloudToken: (String) -> String): ApiProvider {
        val id = o.optString("id")
        val protocol = runCatching {
            ProviderProtocol.valueOf(o.optString("protocol", ProviderProtocol.OPENAI.name))
        }.getOrDefault(ProviderProtocol.OPENAI)
        return ApiProvider(
            id = id,
            name = o.optString("name"),
            baseUrl = o.optString("baseUrl"),
            apiKey = if (protocol == ProviderProtocol.MCLOUD) mcloudToken(id) else o.optString("apiKey"),
            models = o.optJSONArray("models")?.let { a ->
                (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) }
            }.orEmpty(),
            fastModel = o.optString("fastModel").takeIf { it.isNotBlank() && it != "null" },
            expertModel = o.optString("expertModel").takeIf { it.isNotBlank() && it != "null" },
            reasoningModels = o.optJSONArray("reasoningModels")?.let { a ->
                (0 until a.length()).map { a.optString(it) }.toSet()
            }.orEmpty(),
            visionModels = o.optJSONArray("visionModels")?.let { a ->
                (0 until a.length()).map { a.optString(it) }.toSet()
            }.orEmpty(),
            thinkingSupported = o.optBoolean("thinkingSupported", false),
            serverToolsSupported = o.optBoolean("serverToolsSupported", false),
            thinkingStyle = runCatching { ThinkingStyle.valueOf(o.optString("thinkingStyle", "NONE")) }
                .getOrDefault(ThinkingStyle.NONE),
            protocol = protocol,
            deviceId = o.optString("deviceId"),
            lastFetchedAt = o.optLong("lastFetchedAt", 0L),
        )
    }
}

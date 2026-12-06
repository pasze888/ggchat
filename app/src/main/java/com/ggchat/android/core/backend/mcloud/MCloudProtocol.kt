package com.ggchat.android.core.backend.mcloud

import com.ggchat.android.core.backend.ChatRequest
import com.ggchat.android.core.backend.ChatTurn
import java.util.UUID
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/** MCloud 快速对话的线协议；不依赖 Android，请求构造可直接在 JVM 单测中验证。 */
internal object MCloudProtocol {
    fun webSocketRequest(
        baseUrl: String,
        mobileToken: String,
        deviceId: String,
    ): Request {
        // HttpUrl 只接受 HTTP(S)；newWebSocket 会把 HTTPS 握手升级为 WSS。
        val httpUrl = when {
            baseUrl.startsWith("wss://", ignoreCase = true) -> "https://" + baseUrl.substring(6)
            baseUrl.startsWith("ws://", ignoreCase = true) -> "http://" + baseUrl.substring(5)
            else -> baseUrl
        }
        val url = httpUrl.toHttpUrl().newBuilder()
            .addQueryParameter("sourceChannel", "101")
            .addQueryParameter("token", basicToken(mobileToken))
            .addQueryParameter("deviceId", deviceId)
            .build()
        return Request.Builder()
            .url(url)
            .header("Origin", "https://frontend.mcloud.139.com")
            .header("User-Agent", "MCloudApp/13.4.1 tid/${UUID.randomUUID()}")
            .build()
    }

    fun chatSend(
        request: ChatRequest,
        deviceId: String,
        requestTime: Long = System.currentTimeMillis(),
        tid: String = "h5-${requestTime.toString(36)}-2",
    ): String = buildJsonObject {
        put("type", "req")
        put("header", header(deviceId, tid))
        put("method", "chat.send")
        putJsonObject("params") {
            put("sessionId", request.backendSessionId.orEmpty())
            put("agentType", "lingxi")
            put("agentId", "lingxi")
            put("message", message(request))
            put("quickCommandKey", "")
            put("modelCode", request.model)
            put("requestTime", requestTime)
            putJsonObject("versionInfo") {
                put("h5Version", "3.5.2")
                put("pcVersion", "")
                put("clientType", "1")
                put("clientVersion", "13.4.1")
            }
            putJsonObject("extra") {
                put("enableForceNetworkSearch", request.search)
                put("enableModelThinking", request.thinking)
            }
            put("deviceId", deviceId)
        }
    }.toString()

    fun chatStop(
        roundId: String,
        deviceId: String,
        requestTime: Long = System.currentTimeMillis(),
        tid: String = "h5-stop-$requestTime",
    ): String = buildJsonObject {
        put("type", "req")
        put("header", header(deviceId, tid))
        put("method", "chat.stop")
        putJsonObject("params") {
            putJsonObject("stopInfo") { put("roundId", roundId) }
            put("agentType", "lingxi")
            put("agentId", "lingxi")
        }
    }.toString()

    private fun header(deviceId: String, tid: String): JsonObject = buildJsonObject {
        put("xYunVersion", "v1")
        put("xYunAppChannel", "101")
        put(
            "xYunClientInfo",
            "1||1|13.4.1|Xiaomi|23049RAD8C|$deviceId||android 16|||||",
        )
        put("xYunTid", tid)
    }

    internal fun basicToken(mobileToken: String): String {
        val trimmed = mobileToken.trim()
        val credentials = if (trimmed.regionMatches(0, "Basic ", 0, 6, ignoreCase = true)) {
            trimmed.substring(6).trimStart()
        } else {
            trimmed
        }
        return "Basic $credentials"
    }

    private fun message(request: ChatRequest): String {
        val latestUser = request.messages.lastOrNull { it.role == "user" }?.content.orEmpty()
        if (!request.backendSessionId.isNullOrEmpty()) return latestUser

        val history = request.messages.filter { it.role == "user" || it.role == "assistant" }
        val content = when {
            history.size == 1 && history.single().role == "user" -> history.single().content
            history.isEmpty() -> latestUser
            else -> history.joinToString("\n\n", transform = ::renderTurn)
        }
        // 新建远端会话时，本地压缩只保留在 system 里的摘要必须一并带入；续聊不重复发送。
        val summary = request.system?.trim().orEmpty()
        return if (summary.isEmpty()) content else "$summary\n\n$content"
    }

    private fun renderTurn(turn: ChatTurn): String {
        val role = if (turn.role == "user") "用户" else "助手"
        return "$role：${turn.content}"
    }
}

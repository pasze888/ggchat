package com.ggchat.android.core.backend.mcloud

import com.ggchat.android.core.backend.ChatRequest
import com.ggchat.android.core.backend.ChatTurn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MCloudProtocolTest {
    private val json = Json

    @Test
    fun `handshake authenticates with one Basic prefix and required headers`() {
        val request = MCloudProtocol.webSocketRequest(
            baseUrl = MCloudChatBackend.DEFAULT_ENDPOINT,
            mobileToken = "Basic mobile-token",
            deviceId = "device-1",
        )
        val plain = MCloudProtocol.webSocketRequest(
            baseUrl = MCloudChatBackend.DEFAULT_ENDPOINT,
            mobileToken = "mobile-token",
            deviceId = "device-1",
        )

        assertEquals("/ws/agent/chat", request.url.encodedPath)
        assertEquals("101", request.url.queryParameter("sourceChannel"))
        assertEquals("Basic mobile-token", request.url.queryParameter("token"))
        assertEquals("device-1", request.url.queryParameter("deviceId"))
        assertEquals(request.url.queryParameter("token"), plain.url.queryParameter("token"))
        assertEquals("https://frontend.mcloud.139.com", request.header("Origin"))
        assertTrue(request.header("User-Agent").orEmpty().contains("MCloudApp/13.4.1"))
        assertNull(request.header("Authorization"))
    }

    @Test
    fun `new single-user session preserves message and maps model and extra`() {
        val frame = MCloudProtocol.chatSend(
            request = request(
                messages = listOf(ChatTurn("user", "hello")),
                thinking = true,
                search = false,
            ),
            deviceId = "device-1",
            requestTime = 1796523913769,
            tid = "h5-test",
        )
        val root = json.parseToJsonElement(frame).jsonObject
        val params = root.getValue("params").jsonObject

        assertEquals(setOf("type", "header", "method", "params"), root.keys)
        assertEquals("req", root.getValue("type").jsonPrimitive.content)
        assertEquals("chat.send", root.getValue("method").jsonPrimitive.content)
        assertEquals("h5-test", root.getValue("header").jsonObject.getValue("xYunTid").jsonPrimitive.content)
        assertEquals("", params.getValue("sessionId").jsonPrimitive.content)
        assertEquals("hello", params.getValue("message").jsonPrimitive.content)
        assertEquals("moma_kimi_k3_1_pro", params.getValue("modelCode").jsonPrimitive.content)
        assertEquals(1796523913769, params.getValue("requestTime").jsonPrimitive.long)
        assertEquals("lingxi", params.getValue("agentType").jsonPrimitive.content)
        assertEquals("lingxi", params.getValue("agentId").jsonPrimitive.content)
        assertEquals("", params.getValue("quickCommandKey").jsonPrimitive.content)
        assertEquals("device-1", params.getValue("deviceId").jsonPrimitive.content)
        assertEquals(
            true,
            params.getValue("extra").jsonObject.getValue("enableModelThinking").jsonPrimitive.boolean,
        )
        assertEquals(
            false,
            params.getValue("extra").jsonObject.getValue("enableForceNetworkSearch").jsonPrimitive.boolean,
        )
        assertEquals(
            "13.4.1",
            params.getValue("versionInfo").jsonObject.getValue("clientVersion").jsonPrimitive.content,
        )
    }

    @Test
    fun `continued session sends only latest user turn`() {
        val frame = MCloudProtocol.chatSend(
            request = request(
                messages = listOf(
                    ChatTurn("user", "第一问"),
                    ChatTurn("assistant", "第一答"),
                    ChatTurn("user", "最新问题"),
                    ChatTurn("assistant", "尚未完成的续写前缀"),
                ),
                backendSessionId = "server-session",
            ),
            deviceId = "device-1",
            requestTime = 1,
        )
        val params = json.parseToJsonElement(frame).jsonObject.getValue("params").jsonObject

        assertEquals("server-session", params.getValue("sessionId").jsonPrimitive.content)
        assertEquals("最新问题", params.getValue("message").jsonPrimitive.content)
    }

    @Test
    fun `new session with local history renders user and assistant roles`() {
        val frame = MCloudProtocol.chatSend(
            request = request(
                messages = listOf(
                    ChatTurn("user", "第一问"),
                    ChatTurn("assistant", "第一答"),
                    ChatTurn("user", "追问"),
                ),
                backendSessionId = "",
            ),
            deviceId = "device-1",
            requestTime = 1,
        )
        val params = json.parseToJsonElement(frame).jsonObject.getValue("params").jsonObject

        assertEquals("", params.getValue("sessionId").jsonPrimitive.content)
        assertEquals(
            "用户：第一问\n\n助手：第一答\n\n用户：追问",
            params.getValue("message").jsonPrimitive.content,
        )
    }

    @Test
    fun `new remote session includes compacted summary only once`() {
        val summary = "【此前对话摘要】\n用户喜欢简洁回答"
        val newFrame = MCloudProtocol.chatSend(
            request = request(
                messages = listOf(ChatTurn("user", "继续")),
                backendSessionId = "",
                system = summary,
            ),
            deviceId = "device-1",
            requestTime = 1,
        )
        val continuedFrame = MCloudProtocol.chatSend(
            request = request(
                messages = listOf(ChatTurn("user", "继续")),
                backendSessionId = "server-session",
                system = summary,
            ),
            deviceId = "device-1",
            requestTime = 2,
        )

        assertEquals(
            "$summary\n\n继续",
            json.parseToJsonElement(newFrame).jsonObject.getValue("params").jsonObject
                .getValue("message").jsonPrimitive.content,
        )
        assertEquals(
            "继续",
            json.parseToJsonElement(continuedFrame).jsonObject.getValue("params").jsonObject
                .getValue("message").jsonPrimitive.content,
        )
    }

    @Test
    fun `stop frame carries started round id and lingxi agent`() {
        val frame = MCloudProtocol.chatStop(
            roundId = "round-42",
            deviceId = "device-1",
            requestTime = 1234,
            tid = "h5-stop-test",
        )
        val root = json.parseToJsonElement(frame).jsonObject
        val params = root.getValue("params").jsonObject

        assertEquals(setOf("type", "header", "method", "params"), root.keys)
        assertEquals("chat.stop", root.getValue("method").jsonPrimitive.content)
        assertEquals(
            "round-42",
            params.getValue("stopInfo").jsonObject.getValue("roundId").jsonPrimitive.content,
        )
        assertEquals("lingxi", params.getValue("agentType").jsonPrimitive.content)
        assertEquals("lingxi", params.getValue("agentId").jsonPrimitive.content)
        assertEquals("h5-stop-test", root.getValue("header").jsonObject.getValue("xYunTid").jsonPrimitive.content)
    }

    private fun request(
        messages: List<ChatTurn>,
        thinking: Boolean = false,
        search: Boolean = true,
        backendSessionId: String? = null,
        system: String? = null,
    ) = ChatRequest(
        model = "moma_kimi_k3_1_pro",
        thinking = thinking,
        messages = messages,
        search = search,
        backendSessionId = backendSessionId,
        system = system,
    )
}

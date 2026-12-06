package com.ggchat.android.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiProviderJsonTest {
    @Test
    fun legacyProviderDefaultsToOpenAi() {
        val decoded = ApiProviderJson.decode(
            JSONObject("""{"id":"legacy","name":"Old","baseUrl":"https://example.com/v1","apiKey":"sk-old"}"""),
        ) { error("OpenAI provider must not read MCloud token storage") }

        assertEquals(ProviderProtocol.OPENAI, decoded.protocol)
        assertEquals("sk-old", decoded.apiKey)
        assertTrue(decoded.deviceId.isEmpty())
    }

    @Test
    fun mcloudTokenNeverEntersProviderJson() {
        val secret = "mobile-token-that-must-not-leak"
        val provider = ApiProvider(
            id = "mcloud-1",
            name = "MCloud",
            baseUrl = "wss://ai.yun.139.com/ws/agent/chat",
            apiKey = secret,
            models = listOf("moma_kimi_k3_1_pro"),
            fastModel = "moma_kimi_k3_1_pro",
            protocol = ProviderProtocol.MCLOUD,
            deviceId = "DEVICE-1",
        )

        val encoded = ApiProviderJson.encode(provider)
        assertEquals("", encoded.getString("apiKey"))
        assertFalse(encoded.toString().contains(secret))

        val decoded = ApiProviderJson.decode(encoded) { id ->
            assertEquals("mcloud-1", id)
            "decrypted-token"
        }
        assertEquals(ProviderProtocol.MCLOUD, decoded.protocol)
        assertEquals("decrypted-token", decoded.apiKey)
        assertEquals(provider.baseUrl, decoded.baseUrl)
        assertEquals("DEVICE-1", decoded.deviceId)
        assertEquals(provider.models, decoded.models)
    }

    @Test
    fun unknownProtocolFallsBackWithoutDroppingOpenAiKey() {
        val decoded = ApiProviderJson.decode(
            JSONObject("""{"id":"p","protocol":"FUTURE","apiKey":"sk-future"}"""),
        ) { "" }

        assertEquals(ProviderProtocol.OPENAI, decoded.protocol)
        assertEquals("sk-future", decoded.apiKey)
    }
}

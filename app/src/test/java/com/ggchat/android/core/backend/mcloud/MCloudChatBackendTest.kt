package com.ggchat.android.core.backend.mcloud

import com.ggchat.android.core.backend.ChatRequest
import com.ggchat.android.core.backend.ChatTurn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Test

class MCloudChatBackendTest {
    @Test
    fun `stop before collection completes without connecting`() = runBlocking {
        val backend = MCloudChatBackend(
            baseUrl = "ws://127.0.0.1:9/ws/agent/chat",
            apiKey = "not-a-real-token",
            deviceId = "device-1",
            client = OkHttpClient(),
        )
        backend.stop()

        val chunks = withTimeout(1_000) {
            backend.chat(
                ChatRequest(
                    model = MCloudChatBackend.DEFAULT_MODEL,
                    thinking = false,
                    messages = listOf(ChatTurn("user", "hello")),
                ),
            ).toList()
        }

        assertTrue(chunks.isEmpty())
    }
}

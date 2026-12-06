package com.ggchat.android.data

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 会话持久化格式：`sessions.json` 既是本地存储，也是「导出所有历史对话」(M64) 导出的内容。
 * 这里锁住编解码行为，避免以后改字段时悄悄破坏旧存档或导出文件。
 */
class SessionSerializationTest {

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    @Test
    fun sessionRoundTripsWithMessages() {
        val session = StoredSession(
            id = "s1",
            title = "今天天气",
            updatedAt = 1_700_000_000_000L,
            mode = "EXPERT",
            thinking = false,
            search = false,
            pinned = true,
            mcloudSessionId = "server-session",
            mcloudProviderId = "mcloud-1",
        ).apply {
            messages += StoredMessage(role = "user", text = "你好")
            messages += StoredMessage(role = "assistant", text = "你好呀", thinking = "先打招呼", elapsed = 1.2)
        }

        val encoded = json.encodeToString(StoredSession.serializer(), session)
        val decoded = json.decodeFromString(StoredSession.serializer(), encoded)

        assertEquals(session, decoded)
        assertEquals("server-session", decoded.mcloudSessionId)
        assertEquals("mcloud-1", decoded.mcloudProviderId)
        assertEquals(2, decoded.messages.size)
        assertEquals(1.2, decoded.messages[1].elapsed!!, 0.0001)
    }

    @Test
    fun oldArchiveWithoutNewFieldsFallsBackToDefaults() {
        // 模拟旧版本存档：缺少 thinking / search / pinned 字段
        val legacy = """{"id":"s2","title":"旧会话","updatedAt":1,"mode":"FAST","messages":[]}"""
        val decoded = json.decodeFromString(StoredSession.serializer(), legacy)

        assertEquals("旧会话", decoded.title)
        assertTrue(decoded.thinking)
        assertTrue(decoded.search)
        assertTrue(!decoded.pinned)
        assertNull(decoded.mcloudSessionId)
        assertNull(decoded.mcloudProviderId)
    }

    @Test
    fun exportListRoundTrips() {
        val sessions = listOf(
            StoredSession(id = "a", title = "一"),
            StoredSession(id = "b", title = "二"),
        )
        val encoded = json.encodeToString(ListSerializer(StoredSession.serializer()), sessions)
        val decoded = json.decodeFromString(ListSerializer(StoredSession.serializer()), encoded)
        assertEquals(sessions.map { it.id }, decoded.map { it.id })
    }

    @Test
    fun unknownFieldsAreIgnored() {
        val withExtra = """{"id":"s3","title":"t","updatedAt":1,"mode":"FAST","messages":[],"futureField":42}"""
        val decoded = json.decodeFromString(StoredSession.serializer(), withExtra)
        assertEquals("s3", decoded.id)
    }
}

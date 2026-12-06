package com.ggchat.android.core.backend.mcloud

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MCloudSpeechProtocolTest {
    @Test
    fun `handshake has fixed endpoint eight headers and URL-safe sessionParam`() {
        val sid = "0123456789abcdef0123456789abcdef"
        val request = MCloudSpeechProtocol.webSocketRequest(
            apiKey = "Basic mobile-token",
            clientInfo = "1||1|13.4.1|Maker|Model|device||android 15|||||",
            sid = sid,
        )
        val plain = MCloudSpeechProtocol.webSocketRequest(
            apiKey = "mobile-token",
            clientInfo = "client-info",
            sid = sid,
        )

        assertEquals("voice-njs.yun.139.com", request.url.host)
        assertEquals("/vtAdapter/voiceTransfer/multi", request.url.encodedPath)
        assertEquals(0, request.url.querySize)
        assertNull(request.url.queryParameter("token"))
        assertEquals(8, request.headers.size)
        assertEquals("Basic mobile-token", request.header("authorization"))
        assertEquals(request.header("authorization"), plain.header("authorization"))
        assertEquals(sid, request.header("sid"))
        assertEquals("cn", request.header("transLanguage"))
        assertEquals("assistant", request.header("businessCode"))
        assertEquals("voice_input", request.header("scene"))
        assertEquals("101", request.header("x-yun-app-channel"))
        assertEquals(
            "1||1|13.4.1|Maker|Model|device||android 15|||||",
            request.header("x-yun-client-info"),
        )

        val encoded = request.header("sessionParam").orEmpty()
        assertTrue(encoded.isNotEmpty())
        assertFalse(encoded.any { it == '+' || it == '/' || it == '=' || it == '\n' || it == '\r' })
        assertEquals(
            "{\"format\":\"pcm\",\"strategyParams\":\"0|13.4.1|0|20\"}",
            String(Base64.getUrlDecoder().decode(encoded), Charsets.UTF_8),
        )
        assertTrue(MCloudSpeechProtocol.webSocketRequest("token", "info").header("sid").orEmpty()
            .matches(Regex("[0-9a-f]{32}")))
    }

    @Test
    fun `audio and end frames use little-endian metadata length and copy PCM`() {
        val pcm = byteArrayOf(1, 2, 3, 4, 5)
        val audio = MCloudSpeechProtocol.audioFrame(pcm, 3)
        pcm[0] = 99

        assertFrame(audio, "{\"endFlag\":\"0\"}", byteArrayOf(1, 2, 3))
        assertFrame(MCloudSpeechProtocol.endFrame(), "{\"endFlag\":\"1\"}", byteArrayOf())
    }

    @Test
    fun `progressive replaces preview and sentence appends finalized text`() {
        val reducer = MCloudSpeechProtocol.Reducer()

        assertFalse(reducer.accept(response("progressive", "你")).ended)
        assertEquals("你", reducer.text)
        reducer.accept(response("progressive", "你好"))
        assertEquals("你好", reducer.text)
        reducer.accept(response("sentence", "你好。"))
        assertEquals("你好。", reducer.text)
        reducer.accept(response("progressive", "世"))
        assertEquals("你好。世", reducer.text)
        reducer.accept(response("sentence", "世界"))
        assertEquals("你好。世界", reducer.text)
    }

    @Test
    fun `empty result falls back to ws words for progressive and sentence`() {
        val reducer = MCloudSpeechProtocol.Reducer()
        val progressive = """
            {"errCode":0,"endFlag":0,"content":{"msgtype":"progressive","result":"",
            "ws":[{"cw":[{"w":"你"},{"w":"好"}]},{"cw":[{"w":"呀"}]}]}}
        """.trimIndent()

        reducer.accept(progressive)
        assertEquals("你好呀", reducer.text)

        reducer.accept(progressive.replace("\"progressive\"", "\"sentence\""))
        assertEquals("你好呀", reducer.text)
    }

    @Test
    fun `nonzero errCode is a server error`() {
        val update = MCloudSpeechProtocol.Reducer().accept(
            """{"errCode":4001,"errStr":"bad audio","endFlag":1}""",
        )

        assertNotNull(update.error)
        assertEquals("4001", update.error?.code)
        assertEquals("bad audio", update.error?.message)
        assertTrue(update.ended)
    }

    @Test
    fun `endFlag accepts numeric and string protocol forms`() {
        val reducer = MCloudSpeechProtocol.Reducer()

        assertFalse(reducer.accept(response("progressive", "临时", endFlag = "\"0\"")).ended)
        val update = reducer.accept(response("sentence", "最终", endFlag = "1"))

        assertTrue(update.ended)
        assertEquals("最终", reducer.text)
    }

    private fun response(
        type: String,
        result: String,
        endFlag: String = "0",
    ): String = """{"errCode":"0","endFlag":$endFlag,"content":{"msgtype":"$type","result":"$result"}}"""

    private fun assertFrame(frame: ByteArray, metadata: String, pcm: ByteArray) {
        val metadataBytes = metadata.toByteArray(Charsets.UTF_8)
        val length = ByteBuffer.wrap(frame, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
        assertEquals(metadataBytes.size, length)
        assertEquals(metadata, String(frame, 4, length, Charsets.UTF_8))
        assertArrayEquals(pcm, frame.copyOfRange(4 + length, frame.size))
    }
}

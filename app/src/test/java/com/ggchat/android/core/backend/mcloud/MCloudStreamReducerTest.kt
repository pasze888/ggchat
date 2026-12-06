package com.ggchat.android.core.backend.mcloud

import com.ggchat.android.core.backend.StreamChunk
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MCloudStreamReducerTest {
    @Test
    fun `started deltas final suffix and lifecycle final map without duplication`() {
        val reducer = MCloudStreamReducer()

        assertTrue(reducer.accept("连接成功").isEmpty())
        assertTrue(reducer.accept("""{"type":"hello-ok","connectionId":"c"}""").isEmpty())
        assertEquals(listOf(StreamChunk.Session("session-1")), reducer.accept(started()))
        assertEquals("round-1", reducer.roundId)
        assertTrue(reducer.accept(lifecycle("start")).isEmpty())

        assertEquals(
            listOf(StreamChunk.Content("你")),
            reducer.accept(
                assistant(
                    phase = "update",
                    blocks = buildJsonArray {
                        addJsonObject {
                            put("blockType", "content")
                            putJsonObject("deltaContent") { put("content", "你") }
                        }
                        addJsonObject {
                            put("blockType", "thinking")
                            putJsonObject("deltaContent") { put("content", "不应显示") }
                        }
                    },
                ),
            ),
        )
        assertEquals(
            listOf(StreamChunk.Content("好")),
            reducer.accept(assistant("update", contentBlock(delta = "好"))),
        )
        assertEquals(
            listOf(StreamChunk.Content("！")),
            reducer.accept(assistant("final", contentBlock(full = "你好！"))),
        )
        assertTrue(reducer.accept(assistant("final", contentBlock(full = "你好！"))).isEmpty())
        assertEquals(listOf(StreamChunk.Done()), reducer.accept(lifecycle("final")))
        assertTrue(reducer.accept(assistant("update", contentBlock(delta = "晚到"))).isEmpty())
    }

    @Test
    fun `assistant final alone supplies full content before done`() {
        val reducer = MCloudStreamReducer()
        reducer.accept(started())

        assertEquals(
            listOf(StreamChunk.Content("只有 final 的完整回答")),
            reducer.accept(assistant("final", contentBlock(full = "只有 final 的完整回答"))),
        )
        assertEquals(listOf(StreamChunk.Done()), reducer.accept(lifecycle("final")))
    }

    @Test
    fun `service error maps to failure and terminates stream`() {
        val reducer = MCloudStreamReducer()
        val error = """
            {"type":"res","event":"agent","payload":{
              "errorCode":"01000001","errorMessage":"会话不存在","phase":"final"
            }}
        """.trimIndent()

        assertEquals(listOf(StreamChunk.Failure("会话不存在")), reducer.accept(error))
        assertTrue(reducer.finished)
        assertTrue(reducer.accept(lifecycle("final")).isEmpty())
    }

    @Test
    fun `stop after started discards late update and final content`() {
        val reducer = MCloudStreamReducer()
        reducer.accept(started())

        assertEquals("round-1", reducer.stop())
        assertTrue(reducer.accept(assistant("update", contentBlock(delta = "晚到增量"))).isEmpty())
        assertTrue(reducer.accept(assistant("final", contentBlock(full = "晚到全文"))).isEmpty())
        assertTrue(reducer.accept(lifecycle("final")).isEmpty())
        assertNull(reducer.stop())
    }

    @Test
    fun `stop before started is cancellable without a round id`() {
        val reducer = MCloudStreamReducer()

        assertNull(reducer.stop())
        assertTrue(reducer.accept(started()).isEmpty())
        assertTrue(reducer.accept(assistant("update", contentBlock(delta = "晚到"))).isEmpty())
    }

    @Test
    fun `web search final emits clickable citation urls`() {
        val frame = buildJsonObject {
            put("type", "res")
            put("event", "agent")
            putJsonObject("payload") {
                put("stream", "tool")
                put("phase", "final")
                putJsonArray("blocks") {
                    addJsonObject {
                        put("blockType", "tool")
                        put("toolCode", "web_search")
                        putJsonObject("reference") {
                            putJsonObject("productList") {
                                putJsonArray("networkSearchInfoList") {
                                    addJsonObject {
                                        put("title", "第一个结果")
                                        put("url", "https://example.com/one")
                                    }
                                    addJsonObject {
                                        put("title", "第二个结果")
                                        put("url", "https://example.com/two")
                                    }
                                    addJsonObject {
                                        put("title", "无链接结果")
                                        put("url", "")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }.toString()

        val annotations = MCloudStreamReducer().accept(frame)
            .filterIsInstance<StreamChunk.Annotations>()
        val citations = annotations.flatMap { event ->
            Json.parseToJsonElement(event.json).jsonArray.map { element ->
                element.jsonObject.getValue("url_citation").jsonObject
            }
        }

        assertEquals(
            listOf("https://example.com/one", "https://example.com/two"),
            citations.map { it.getValue("url").jsonPrimitive.content },
        )
        assertEquals("第一个结果", citations[0].getValue("title").jsonPrimitive.content)
    }

    private fun started(): String = buildJsonObject {
        put("type", "res")
        put("event", "agent")
        put("payload", buildJsonObject {
            put("roundId", "round-1")
            put("messageId", "message-1")
            put("sessionId", "session-1")
            put("phase", "started")
        })
    }.toString()

    private fun lifecycle(phase: String): String = buildJsonObject {
        put("type", "res")
        put("event", "agent")
        put("payload", buildJsonObject {
            put("stream", "lifecycle")
            put("phase", phase)
        })
    }.toString()

    private fun contentBlock(delta: String? = null, full: String? = null) = buildJsonArray {
        addJsonObject {
            put("blockType", "content")
            delta?.let { putJsonObject("deltaContent") { put("content", it) } }
            full?.let { put("fullContent", it) }
        }
    }

    private fun assistant(phase: String, blocks: JsonArray): String = buildJsonObject {
        put("type", "res")
        put("event", "agent")
        put("payload", buildJsonObject {
            put("stream", "assistant")
            put("phase", phase)
            put("blocks", blocks)
        })
    }.toString()
}

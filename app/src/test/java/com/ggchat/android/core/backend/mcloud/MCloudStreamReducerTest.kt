package com.ggchat.android.core.backend.mcloud

import com.ggchat.android.core.backend.StreamChunk
import com.ggchat.android.core.backend.openai.StreamPatchBuilder
import com.ggchat.android.core.model.ToolSearchFragment
import com.ggchat.android.core.protocol.ChatStreamReducer
import com.ggchat.android.core.protocol.SseEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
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

    @Test
    fun `reasoning content streams deltas and final suffix`() {
        val reducer = MCloudStreamReducer()

        assertEquals(
            listOf(StreamChunk.Reasoning("先")),
            reducer.accept(assistant("update", reasoningBlock(delta = "先"))),
        )
        assertEquals(
            listOf(StreamChunk.Reasoning("分析")),
            reducer.accept(assistant("update", reasoningBlock(delta = "分析"))),
        )
        assertEquals(
            listOf(StreamChunk.Reasoning("。")),
            reducer.accept(assistant("final", reasoningBlock(full = "先分析。"))),
        )
        assertTrue(reducer.accept(assistant("final", reasoningBlock(full = "先分析。"))).isEmpty())
        assertEquals(
            listOf(StreamChunk.Content("答案")),
            reducer.accept(assistant("update", contentBlock(delta = "答案"))),
        )
    }

    @Test
    fun `search start and final drive the existing tool process ui`() {
        val stream = MCloudStreamReducer()
        val builder = StreamPatchBuilder(false, 0)
        val reducer = ChatStreamReducer()
        reducer.consume(SseEvent(null, builder.start().toString()))

        val startedEvents = stream.accept(searchToolFrame("start"))
        val started = startedEvents.filterIsInstance<StreamChunk.ToolEvent>().single()
        applyToolEvent(started, builder, reducer)
        val running = reducer.message()!!.fragments.filterIsInstance<ToolSearchFragment>().single()
        assertEquals("WIP", running.status)
        assertTrue(running.results.isEmpty())

        val finalEvents = stream.accept(
            searchToolFrame(
                "final",
                buildJsonArray {
                    addJsonObject {
                        put("title", "搜索结果")
                        put("url", "https://example.com/result")
                        put("siteName", "Example")
                        put("icon", "https://example.com/favicon.ico")
                    }
                },
            ),
        )
        val completed = finalEvents.filterIsInstance<StreamChunk.ToolEvent>().single()
        applyToolEvent(completed, builder, reducer)
        val finished = reducer.message()!!.fragments.filterIsInstance<ToolSearchFragment>().single()
        assertEquals("FINISHED", finished.status)
        assertEquals(listOf("https://example.com/result"), finished.results.map { it.url })
        assertEquals("搜索结果", finished.results.single().title)
        assertEquals("Example", finished.results.single().siteName)
        assertTrue(finalEvents.any { it is StreamChunk.Annotations })
    }

    @Test
    fun `search final without a start still creates a completed tool`() {
        val stream = MCloudStreamReducer()
        val builder = StreamPatchBuilder(false, 0)
        val reducer = ChatStreamReducer()
        reducer.consume(SseEvent(null, builder.start().toString()))

        val events = stream.accept(searchToolFrame("final"))
        val toolEvents = events.filterIsInstance<StreamChunk.ToolEvent>()
        assertEquals(listOf("call_started", "call_completed"), toolEvents.map { eventType(it.json) })
        toolEvents.forEach { applyToolEvent(it, builder, reducer) }

        val fragment = reducer.message()!!.fragments.filterIsInstance<ToolSearchFragment>().single()
        assertEquals("FINISHED", fragment.status)
    }

    private fun reasoningBlock(delta: String? = null, full: String? = null) = buildJsonArray {
        addJsonObject {
            put("blockType", "reasoning_content")
            delta?.let { putJsonObject("deltaContent") { put("content", it) } }
            full?.let { put("fullContent", it) }
        }
    }

    private fun searchToolFrame(phase: String, results: JsonArray? = null): String = buildJsonObject {
        put("type", "res")
        put("event", "agent")
        putJsonObject("payload") {
            put("stream", "tool")
            put("phase", phase)
            putJsonArray("blocks") {
                addJsonObject {
                    put("blockId", "search-1")
                    put("blockType", "tool")
                    put("toolCode", "web_search")
                    put("title", if (phase == "start") "网页搜索中…" else "网页搜索")
                    putJsonObject("reference") {
                        putJsonObject("productList") {
                            results?.let { put("networkSearchInfoList", it) }
                        }
                    }
                }
            }
        }
    }.toString()

    private fun eventType(json: String): String =
        (StreamPatchBuilder.parseEvent(json)!!.getValue("type") as JsonPrimitive).contentOrNull.orEmpty()

    private fun applyToolEvent(
        event: StreamChunk.ToolEvent,
        builder: StreamPatchBuilder,
        reducer: ChatStreamReducer,
    ) {
        val parsed = StreamPatchBuilder.parseEvent(event.json)!!
        val patches = when (eventType(event.json)) {
            "call_started" -> builder.toolStarted(parsed)
            "call_completed" -> builder.toolCompleted(parsed)
            else -> emptyList()
        }
        patches.forEach { reducer.consume(SseEvent(null, it.toString())) }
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

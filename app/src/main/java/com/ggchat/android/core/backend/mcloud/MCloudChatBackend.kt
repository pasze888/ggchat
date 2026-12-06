package com.ggchat.android.core.backend.mcloud

import com.ggchat.android.core.backend.ChatBackend
import com.ggchat.android.core.backend.ChatRequest
import com.ggchat.android.core.backend.HttpClients
import com.ggchat.android.core.backend.StreamChunk
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/** MCloud 快速对话（灵犀）的 WebSocket 后端。 */
class MCloudChatBackend(
    private val baseUrl: String = DEFAULT_ENDPOINT,
    private val apiKey: String,
    private val deviceId: String,
    private val client: OkHttpClient = HttpClients.shared,
) : ChatBackend {
    companion object {
        const val DEFAULT_ENDPOINT = "wss://ai.yun.139.com/ws/agent/chat"
        const val DEFAULT_MODEL = "moma_kimi_k3_1_pro"
    }

    @Volatile
    private var activeConnection: ActiveConnection? = null

    @Volatile
    private var stopRequested = false
    override fun chat(request: ChatRequest): Flow<StreamChunk> =
        callbackFlow<StreamChunk> {
            val handshake = MCloudProtocol.webSocketRequest(baseUrl, apiKey, deviceId)
            val connection = ActiveConnection(request, channel)
            activeConnection = connection
            if (stopRequested) connection.stop()
            val socket = try {
                if (connection.isStopped()) null else client.newWebSocket(handshake, connection)
            } catch (error: Throwable) {
                if (activeConnection === connection) activeConnection = null
                throw error
            }
            if (socket != null) connection.attach(socket)
            awaitClose {
                if (activeConnection === connection) activeConnection = null
                connection.dispose()
            }
        }.buffer(capacity = Channel.UNLIMITED)
        .catch { error ->
            // 不把 Throwable.message 或 URL 写入日志/错误帧：OkHttp 的异常可能带鉴权 query。
            emit(StreamChunk.Failure("连接失败（${error::class.java.simpleName}）"))
        }

    override fun stop() {
        stopRequested = true
        activeConnection?.stop()
    }

    private inner class ActiveConnection(
        private val request: ChatRequest,
        private val chunks: SendChannel<StreamChunk>,
    ) : WebSocketListener() {
        private val lock = Any()
        private val reducer = MCloudStreamReducer()
        private var webSocket: WebSocket? = null
        private var stopped = false
        private var terminal = false

        fun isStopped(): Boolean = synchronized(lock) { stopped || terminal }

        fun attach(socket: WebSocket) {
            val shouldCancel = synchronized(lock) {
                webSocket = socket
                stopped || terminal
            }
            if (shouldCancel) socket.cancel()
        }

        fun stop() {
            val socket: WebSocket?
            val roundId: String?
            synchronized(lock) {
                if (stopped || terminal) return
                stopped = true
                roundId = reducer.stop()
                socket = webSocket
            }

            // send 先入队，再 graceful close；不能先 cancel，否则 stop 帧可能根本不出网。
            if (socket != null && roundId != null) {
                socket.send(MCloudProtocol.chatStop(roundId, deviceId))
                socket.close(1000, "stopped")
            } else {
                // started 未到，没有可用于 chat.stop 的 roundId，直接中止握手/连接。
                socket?.cancel()
            }
            chunks.close()
        }

        fun dispose() {
            val socket: WebSocket?
            val wasStopped: Boolean
            synchronized(lock) {
                socket = webSocket
                wasStopped = stopped
            }
            if (wasStopped) socket?.close(1000, "stopped") else socket?.cancel()
        }

        override fun onOpen(webSocket: WebSocket, response: Response) {
            var sendFailed = false
            synchronized(lock) {
                this.webSocket = webSocket
                if (stopped || terminal) return
                sendFailed = !webSocket.send(MCloudProtocol.chatSend(request, deviceId))
                if (sendFailed) terminal = true
            }
            if (sendFailed) {
                chunks.trySend(StreamChunk.Failure("发送请求失败"))
                chunks.close()
                webSocket.cancel()
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val shouldClose: Boolean
            synchronized(lock) {
                if (stopped || terminal) return
                val emitted = reducer.accept(text)
                // 与 stop() 同一临界区：started 已归约时，Session 一定先于 close 入队。
                emitted.forEach { chunks.trySend(it) }
                if (reducer.finished || reducer.stopped) terminal = true
                shouldClose = terminal
            }

            if (shouldClose) {
                chunks.close()
                webSocket.close(1000, null)
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = Unit

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            fail("连接已关闭")
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val message = when (t) {
                is java.net.UnknownHostException -> "网络连接失败，请检查网络后重试"
                is java.io.IOException -> "连接中断（${t::class.java.simpleName}）"
                else -> "连接失败（${t::class.java.simpleName}）"
            }
            fail(message)
        }

        private fun fail(message: String) {
            val shouldNotify = synchronized(lock) {
                if (stopped || terminal) {
                    false
                } else {
                    terminal = true
                    true
                }
            }
            if (shouldNotify) chunks.trySend(StreamChunk.Failure(message))
            chunks.close()
        }
    }
}

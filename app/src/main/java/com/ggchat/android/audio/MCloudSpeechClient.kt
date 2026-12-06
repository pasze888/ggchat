package com.ggchat.android.audio

import android.os.Build
import com.ggchat.android.core.backend.HttpClients
import com.ggchat.android.core.backend.mcloud.MCloudSpeechProtocol
import java.net.UnknownHostException
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/** MCloud 快速对话的流式语音识别客户端。 */
class MCloudSpeechClient(
    private val client: OkHttpClient = HttpClients.shared,
) {
    fun start(apiKey: String, deviceId: String): Session {
        val clientInfo = buildString {
            append("1||1|13.4.1|")
            append(Build.MANUFACTURER)
            append('|')
            append(Build.MODEL)
            append('|')
            append(deviceId)
            append("||android ")
            append(Build.VERSION.RELEASE)
            append("|||||")
        }
        val session = Session()
        val request = MCloudSpeechProtocol.webSocketRequest(apiKey, clientInfo)
        try {
            session.attach(client.newWebSocket(request, session))
        } catch (error: Exception) {
            session.fail(connectionFailure(error))
        }
        return session
    }

    class Session internal constructor() : WebSocketListener() {
        private val lock = Object()
        private val reducer = MCloudSpeechProtocol.Reducer()
        private val pending = ArrayDeque<ByteString>()
        private var socket: WebSocket? = null
        private var opened = false
        private var finishing = false
        private var endSent = false
        private var endDeadlineNanos = 0L
        private var outcome: Result<String>? = null

        /** 可在采集线程调用；[pcm] 的有效部分在返回前已经拷入独立帧。 */
        fun send(pcm: ByteArray, length: Int) {
            val frame = MCloudSpeechProtocol.audioFrame(pcm, length).toByteString()
            var failedSocket: WebSocket? = null
            synchronized(lock) {
                if (outcome != null || finishing) return
                if (!opened) {
                    pending.addLast(frame)
                    return
                }
                if (socket?.send(frame) != true) {
                    failLocked("音频发送失败")
                    failedSocket = socket
                }
            }
            failedSocket?.cancel()
        }

        /** 发送结束帧并阻塞等待最终结果；重复或并发调用共享同一结果。 */
        fun finish(): Result<String> {
            var failedSocket: WebSocket? = null
            val result = synchronized(lock) {
                if (outcome == null && !finishing) {
                    finishing = true
                    if (opened && !sendEndLocked()) failedSocket = socket
                }

                val openDeadline = System.nanoTime() + OPEN_TIMEOUT_NANOS
                while (outcome == null) {
                    val deadline = if (endSent) endDeadlineNanos else openDeadline
                    val remaining = deadline - System.nanoTime()
                    if (remaining <= 0L) {
                        failLocked(if (endSent) "识别超时" else "连接超时")
                        failedSocket = socket
                        break
                    }
                    TimeUnit.NANOSECONDS.timedWait(lock, remaining)
                }
                outcome!!
            }
            failedSocket?.cancel()
            return result
        }

        fun cancel() {
            val cancelledSocket: WebSocket?
            synchronized(lock) {
                if (outcome != null) return
                outcome = Result.failure(CancellationException("识别已取消"))
                pending.clear()
                lock.notifyAll()
                cancelledSocket = socket
            }
            cancelledSocket?.cancel()
        }

        internal fun attach(webSocket: WebSocket) {
            val shouldCancel = synchronized(lock) {
                if (outcome != null) {
                    true
                } else {
                    socket = webSocket
                    false
                }
            }
            if (shouldCancel) webSocket.cancel()
        }

        internal fun fail(message: String) {
            synchronized(lock) {
                if (outcome == null) failLocked(message)
            }
        }

        override fun onOpen(webSocket: WebSocket, response: Response) {
            var shouldCancel = false
            synchronized(lock) {
                if (outcome != null) {
                    shouldCancel = true
                } else {
                    socket = webSocket
                    opened = true
                    while (pending.isNotEmpty()) {
                        if (webSocket.send(pending.first())) {
                            pending.removeFirst()
                        } else {
                            failLocked("音频发送失败")
                            shouldCancel = true
                            break
                        }
                    }
                    if (outcome == null && finishing && !endSent && !sendEndLocked()) {
                        shouldCancel = true
                    }
                }
            }
            if (shouldCancel) webSocket.cancel()
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            var shouldCancel = false
            var shouldClose = false
            synchronized(lock) {
                if (outcome != null) return
                val update = try {
                    reducer.accept(text)
                } catch (_: Exception) {
                    null
                }
                when {
                    update == null -> {
                        failLocked("识别响应格式错误")
                        shouldCancel = true
                    }
                    update.error != null -> {
                        // errStr/Throwable.message 可能带敏感信息，不直接透出。
                        failLocked("识别服务返回错误")
                        shouldCancel = true
                    }
                    update.ended -> {
                        outcome = Result.success(reducer.text)
                        pending.clear()
                        lock.notifyAll()
                        shouldClose = true
                    }
                }
            }
            if (shouldCancel) webSocket.cancel() else if (shouldClose) webSocket.close(1000, null)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            onMessage(webSocket, bytes.utf8())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            fail("连接已关闭")
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            fail(connectionFailure(t))
        }

        private fun sendEndLocked(): Boolean {
            val sent = socket?.send(MCloudSpeechProtocol.endFrame().toByteString()) == true
            if (!sent) {
                failLocked("结束音频发送失败")
                return false
            }
            endSent = true
            endDeadlineNanos = System.nanoTime() + RESULT_TIMEOUT_NANOS
            lock.notifyAll()
            return true
        }

        private fun failLocked(message: String) {
            outcome = Result.failure(Exception(message))
            pending.clear()
            lock.notifyAll()
        }

        private companion object {
            val OPEN_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(20)
            val RESULT_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(1)
        }
    }

    private companion object {
        fun connectionFailure(error: Throwable): String = when (error) {
            is UnknownHostException -> "网络连接失败，请检查网络后重试"
            is java.io.IOException -> "连接中断（${error::class.java.simpleName}）"
            else -> "连接失败（${error::class.java.simpleName}）"
        }
    }
}

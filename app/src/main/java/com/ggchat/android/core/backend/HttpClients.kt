package com.ggchat.android.core.backend

import java.util.concurrent.TimeUnit
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient

/**
 * M529：全局共享的 OkHttpClient。
 *
 * 之前 `AnthropicMessagesBackend` / `OpenAiCompatBackend` 都是**每个实例自己 new 一个 client**，
 * 而后端又是**每次发送消息时新建**（`ChatViewModel.send()` 里），于是每条消息都要：
 * 重新建连接池 → 重新 DNS → TCP 三次握手 → TLS 握手（还可能触发 HTTP/2 协商）。
 * 实测同一句「你好」的「已思考」耗时在 1.35s ~ 10.2s 之间跳（token 数几乎一样），
 * 冷连接/握手抖动是其中一个可观来源。
 *
 * 共享一个 client 后：
 * - 连接池复用（`ConnectionPool(8, 5min)`），HTTP/2 多路复用；
 * - TLS session ticket 复用，省掉完整握手；
 * - 超时策略统一（连接 20s / 读 120s，SSE 需要长读超时）。
 */
object HttpClients {

    val shared: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS) // 不设总超时：SSE / WebSocket 可能长期有数据
            .pingInterval(20, TimeUnit.SECONDS) // WebSocket 保活与断线检测；不影响普通 HTTP 请求
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .retryOnConnectionFailure(true)
            .build()
    }
}

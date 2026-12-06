package com.ggchat.android.core.backend.mcloud

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okio.ByteString.Companion.toByteString

/** MCloud 快速对话按住说话协议；请求、帧和响应归约均可在 JVM 单测中验证。 */
internal object MCloudSpeechProtocol {
    const val DEFAULT_ENDPOINT = "wss://voice-njs.yun.139.com/vtAdapter/voiceTransfer/multi"

    private const val SESSION_PARAMS = "{\"format\":\"pcm\",\"strategyParams\":\"0|13.4.1|0|20\"}"
    private val sessionParam: String by lazy {
        SESSION_PARAMS.toByteArray(Charsets.UTF_8).toByteString().base64Url().trimEnd('=')
    }
    private val audioMetadata = "{\"endFlag\":\"0\"}".toByteArray(Charsets.UTF_8)
    private val endMetadata = "{\"endFlag\":\"1\"}".toByteArray(Charsets.UTF_8)

    fun webSocketRequest(
        apiKey: String,
        clientInfo: String,
        sid: String = newSessionId(),
    ): Request {
        // OkHttp 的 HttpUrl 只接受 HTTP(S)，newWebSocket 会把 HTTPS 握手升级为 WSS。
        val url = DEFAULT_ENDPOINT.replaceFirst("wss://", "https://").toHttpUrl()
        return Request.Builder()
            .url(url)
            .header("authorization", MCloudProtocol.basicToken(apiKey))
            .header("sid", sid)
            .header("transLanguage", "cn")
            .header("businessCode", "assistant")
            .header("scene", "voice_input")
            .header("x-yun-app-channel", "101")
            .header("x-yun-client-info", clientInfo)
            .header("sessionParam", sessionParam)
            .build()
    }

    /** 立即把有效 PCM 拷进独立二进制帧，调用方可安全复用采集缓冲区。 */
    fun audioFrame(pcm: ByteArray, length: Int): ByteArray {
        require(length in 0..pcm.size) { "length must be within pcm" }
        return frame(audioMetadata, pcm, length)
    }

    fun endFrame(): ByteArray = frame(endMetadata, null, 0)

    private fun frame(metadata: ByteArray, pcm: ByteArray?, length: Int): ByteArray {
        val result = ByteArray(4 + metadata.size + length)
        val size = metadata.size
        result[0] = size.toByte()
        result[1] = (size ushr 8).toByte()
        result[2] = (size ushr 16).toByte()
        result[3] = (size ushr 24).toByte()
        metadata.copyInto(result, destinationOffset = 4)
        if (pcm != null && length > 0) {
            System.arraycopy(pcm, 0, result, 4 + size, length)
        }
        return result
    }

    private fun newSessionId(): String = java.util.UUID.randomUUID().toString().replace("-", "")

    /** sentence 落盘、progressive 只替换预览；最终文本始终是两者拼接。 */
    internal class Reducer {
        private val sentences = StringBuilder()
        private var progressive = ""

        val text: String
            get() = sentences.toString() + progressive

        fun accept(message: String): Update {
            val root = Json.parseToJsonElement(message).jsonObject
            val ended = root["endFlag"]?.jsonPrimitive?.let {
                it.booleanOrNull == true || it.content == "1"
            } == true
            val errorCode = root["errCode"]?.jsonPrimitive?.contentOrNull
            if (errorCode != null && errorCode != "0") {
                return Update(
                    ended = ended,
                    error = ServerError(
                        code = errorCode,
                        message = root["errStr"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    ),
                )
            }

            val content = root["content"] as? JsonObject ?: return Update(ended = ended)
            val recognized = content["result"]?.jsonPrimitive?.contentOrNull.orEmpty()
                .ifEmpty { wordText(content["ws"] as? JsonArray) }
            when (content["msgtype"]?.jsonPrimitive?.contentOrNull) {
                "sentence" -> {
                    sentences.append(recognized)
                    progressive = ""
                }
                "progressive" -> progressive = recognized
            }
            return Update(ended = ended)
        }

        private fun wordText(words: JsonArray?): String {
            if (words == null) return ""
            return buildString {
                words.forEach { word ->
                    word.jsonObject["cw"]?.jsonArray?.forEach { candidate ->
                        append(candidate.jsonObject.getValue("w").jsonPrimitive.content)
                    }
                }
            }
        }
    }

    internal data class Update(
        val ended: Boolean,
        val error: ServerError? = null,
    )

    internal data class ServerError(
        val code: String,
        val message: String,
    )
}

package com.ggchat.android.audio

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import kotlin.concurrent.thread
import kotlin.math.max

/** 录 16kHz 单声道 16bit PCM，落成 WAV（ASR 接口要求）。 */
class WavRecorder(private val context: Context) {


    private var record: AudioRecord? = null
    private var worker: Thread? = null
    private var output: File? = null
    @Volatile private var running = false

    /** 实时音量（0..1，RMS 归一化），供录音浮层的声波团驱动。 */
    @Volatile var level: Float = 0f

    /** 实时频谱（[VoiceSpectrumAnalyzer.BAR_COUNT] 根 0..1），供录音浮层的波形驱动。 */
    @Volatile var bars: FloatArray = FloatArray(VoiceSpectrumAnalyzer.BAR_COUNT)

    /** 频谱帧序号；UI 侧比对它决定是否刷新（M319）。 */
    @Volatile var barsVersion: Int = 0

    private val analyzer = VoiceSpectrumAnalyzer()
    private val barsBuffer = FloatArray(VoiceSpectrumAnalyzer.BAR_COUNT)

    /** 是否因到达上限（120s，官方 ASR 的音频时长上限）而自动结束。 */
    @Volatile var timedOut: Boolean = false

    fun start(onPcm: ((ByteArray, Int) -> Unit)? = null): Boolean {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            max(minBuffer, 8192),
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return false
        }

        val file = File(context.cacheDir, "rec_${System.currentTimeMillis()}.wav")
        val stream = FileOutputStream(file)
        writeHeader(stream, 0)
        running = true
        timedOut = false
        val startedAt = System.currentTimeMillis()
        recorder.startRecording()
        record = recorder
        output = file

        worker = thread(name = "wav-recorder") {
            val buffer = ByteArray(4096)
            val samples = ShortArray(buffer.size / 2)
            while (running) {
                if (System.currentTimeMillis() - startedAt >= MAX_DURATION_MS) {
                    timedOut = true
                    break
                }
                val read = recorder.read(buffer, 0, buffer.size)
                if (read > 0) {
                    stream.write(buffer, 0, read)
                    // 回调只在当前调用内持有 buffer；MCloud 流式识别会立即封装成独立二进制帧。
                    onPcm?.invoke(buffer, read)
                    // 官方 axb.a 的输入是音频能量；这里先给 RMS 归一化值
                    var sum = 0.0
                    var i = 0
                    while (i + 1 < read) {
                        val sample = (((buffer[i + 1].toInt() and 0xFF) shl 8) or (buffer[i].toInt() and 0xFF)).toShort()
                        samples[i / 2] = sample
                        sum += sample.toDouble() * sample
                        i += 2
                    }
                    val rms = Math.sqrt(sum / (read / 2).coerceAtLeast(1))
                    level = (rms / 32768.0).toFloat().coerceIn(0f, 1f)
                    // 官方波形是 FFT 频谱（见 VoiceSpectrumAnalyzer）；每帧拷贝一份供 UI 读
                    if (analyzer.analyze(samples, read / 2, barsBuffer)) {
                        bars = barsBuffer.copyOf()
                        barsVersion++
                    }
                }
            }
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
            stream.close()
            patchHeader(file)
            record = null
        }
        return true
    }

    fun stop(): File? {
        running = false
        // M321：主动 stop 一次，让阻塞在 read() 的录音线程立刻返回（原来要等下一次 read 超时，
        // 真机实测松手后白白多 100~150ms）
        runCatching { record?.stop() }
        worker?.join(1500)
        worker = null
        val file = output
        // M321：上传前裁掉首尾静音 + 峰值归一化（真机录音电平只有 -40..-56dBFS，
        // 公共 ASR 端点会返回空；处理后同一批录音全部识别成功，见 ）
        return if (file != null && file.exists() && file.length() > 0) {
            VoiceAudioPostProcessor.process(file)
        } else {
            file
        }
    }

    private fun writeHeader(out: FileOutputStream, dataSize: Int) {
        val header = ByteArray(44)
        fun putInt(offset: Int, value: Int) {
            header[offset] = (value and 0xff).toByte()
            header[offset + 1] = (value shr 8 and 0xff).toByte()
            header[offset + 2] = (value shr 16 and 0xff).toByte()
            header[offset + 3] = (value shr 24 and 0xff).toByte()
        }
        fun putShort(offset: Int, value: Int) {
            header[offset] = (value and 0xff).toByte()
            header[offset + 1] = (value shr 8 and 0xff).toByte()
        }
        "RIFF".toByteArray().copyInto(header, 0)
        putInt(4, 36 + dataSize)
        "WAVE".toByteArray().copyInto(header, 8)
        "fmt ".toByteArray().copyInto(header, 12)
        putInt(16, 16)
        putShort(20, 1)
        putShort(22, 1)
        putInt(24, SAMPLE_RATE)
        putInt(28, SAMPLE_RATE * 2)
        putShort(32, 2)
        putShort(34, 16)
        "data".toByteArray().copyInto(header, 36)
        putInt(40, dataSize)
        out.write(header)
    }

    private fun patchHeader(file: File) {
        val size = (file.length() - 44).toInt().coerceAtLeast(0)
        RandomAccessFile(file, "rw").use { raf ->
            val riff = ByteArray(4)
            riff[0] = ((36 + size) and 0xff).toByte()
            riff[1] = ((36 + size) shr 8 and 0xff).toByte()
            riff[2] = ((36 + size) shr 16 and 0xff).toByte()
            riff[3] = ((36 + size) shr 24 and 0xff).toByte()
            raf.seek(4)
            raf.write(riff)

            val data = ByteArray(4)
            data[0] = (size and 0xff).toByte()
            data[1] = (size shr 8 and 0xff).toByte()
            data[2] = (size shr 16 and 0xff).toByte()
            data[3] = (size shr 24 and 0xff).toByte()
            raf.seek(40)
            raf.write(data)
        }
    }

    companion object {
        /** 官方 ASR 文档：音频最长 120 秒。 */
        const val MAX_DURATION_MS = 120_000L
        const val SAMPLE_RATE = 16000
    }
}

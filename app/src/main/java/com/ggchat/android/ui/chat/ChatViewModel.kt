package com.ggchat.android.ui.chat

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ggchat.android.BuildConfig
import com.ggchat.android.audio.MCloudSpeechClient
import com.ggchat.android.audio.SpeechClient
import com.ggchat.android.audio.TtsStreamPlayer
import com.ggchat.android.audio.VoiceSpectrumAnalyzer
import com.ggchat.android.audio.WavRecorder
import com.ggchat.android.core.backend.ChatBackend
import com.ggchat.android.core.backend.ChatRequest
import com.ggchat.android.core.backend.ChatTurn
import com.ggchat.android.core.backend.StreamChunk
import com.ggchat.android.core.backend.mcloud.MCloudChatBackend
import com.ggchat.android.core.backend.openai.OpenAiCompatBackend
import com.ggchat.android.core.backend.openai.StreamPatchBuilder
import com.ggchat.android.core.model.ChatMessage
import com.ggchat.android.core.model.RequestFragment
import com.ggchat.android.core.model.ResponseFragment
import com.ggchat.android.core.model.Role
import com.ggchat.android.core.model.ThinkFragment
import com.ggchat.android.core.protocol.ChatStreamReducer
import com.ggchat.android.core.protocol.SseEvent
import com.ggchat.android.data.ApiProvider
import com.ggchat.android.data.ProviderProtocol
import com.ggchat.android.data.SessionStore
import com.ggchat.android.data.SettingsStore
import com.ggchat.android.data.StoredMessage
import com.ggchat.android.data.StoredOpenLink
import com.ggchat.android.data.StoredSearch
import com.ggchat.android.data.StoredSearchResult
import com.ggchat.android.data.StoredCompaction
import com.ggchat.android.data.StoredSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlinx.coroutines.withContext

enum class ChatMode(val model: String, val label: String) {
    FAST("deepseek-flash", "快速模式"),
    EXPERT("deepseek-v4-pro", "专家模式");

    companion object {
        fun fromName(name: String): ChatMode = entries.firstOrNull { it.name == name } ?: FAST
    }
}

data class SessionSummary(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val pinned: Boolean = false,
)

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val streaming: ChatMessage? = null,
    val input: String = "",
    val editingIndex: Int? = null,
    /** M441：正在编辑的**回答**下标（编辑结果存成该回答的新版本，不发请求） */
    val editingAnswerIndex: Int? = null,
    val editDraft: String = "",
    val mode: ChatMode = ChatMode.FAST,
    val thinking: Boolean = false,
    val search: Boolean = false,
    val mcloudActive: Boolean = false,
    val sending: Boolean = false,
    val recording: Boolean = false,
    val transcribing: Boolean = false,
    val speaking: Boolean = false,
    /** 朗读已经真正出声（false = 还在加载音频）。 */
    val speechPlaying: Boolean = false,
    /** 正在朗读的消息 id（只有这一条显示播放态示波器）。 */
    val speakingMessageId: Long? = null,
    val error: String? = null,
    val sessions: List<SessionSummary> = emptyList(),
    val currentSessionId: String? = null,
    /** 每次从磁盘重读会话就 +1，聊天页据此滚到底部（M374）。 */
    val refreshToken: Int = 0,
    val drawerOpen: Boolean = false,
    val currentTitle: String = "",
    val attachments: List<com.ggchat.android.core.model.Attachment> = emptyList(),
    /** M532：该会话早期的压缩摘要（null = 没压缩过）；用量面板里可查看。 */
    val compactionSummary: String? = null,
    val compactionCovered: Int = 0,
    /** M534：true = 上一次是"丢弃"而不是"摘要"（压缩失败兜底）。 */
    val compactionTrimmed: Boolean = false,
    /** M536：手动「立即压缩」进行中（按钮置灰 + 转圈）。 */
    val compactionRunning: Boolean = false,
    /**
     * M536：手动压缩的一次性结果说明（「没有可压缩的」「压缩失败」）。
     *
     * 不能只靠 toast：用量面板是 Dialog 窗口，而 `DsToastHost` 在 Activity 窗口里，
     * **toast 会被面板盖住**（实测点了没反应）。所以结果必须写在面板里。
     */
    val compactionNote: String? = null,
    /**
     * M540：上下文用量快照（用量面板里显示「已用约 X / 窗口 Y（Z%）· 预设只带最近 N 条」）。
     *
     * 与官方 footer 那条「上下文已占用 x%」不是同一口径：官方分母是服务端窗口 1,015,808，
     * 我们的分母是设置里可调的窗口（默认 64k），因为压缩就是按这个数触发的。
     */
    val contextWindowTokens: Int = 64_000,
    val contextUsedTokens: Int = 0,
    /** 预设里的「带给模型的历史条数」，0 = 不限（与自动压缩是两套裁剪，面板里要讲清）。 */
    val contextLimitMessages: Int = 0,
)

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val store = SessionStore(application)
    // M478：官方接口的 Key 优先用用户在设置里填的（没填就用内置）
    private val apiKeys = com.ggchat.android.data.ApiKeyStore(application)
    // M473：第三方 OpenAI 兼容接口（快速/专家各绑一个模型）
    private val providers = com.ggchat.android.data.ApiProviderStore(application)
    // M432：Files API（文档/图片上传，拿到 file-id 后再在请求里引用）
    // M653：附件上传也用用户 Key（运行时取，避免 release 空 Key）
    private fun filesApi() = com.ggchat.android.core.backend.openai.FilesApi(
        BuildConfig.API_BASE_URL,
        com.ggchat.android.data.ApiKeyStore(getApplication()).effectiveKey(),
    )
    private val settings = SettingsStore(application)
    private val tonePresets = com.ggchat.android.data.TonePresetStore(application)
    private val recorder = WavRecorder(application)
    /** 录音实时音量（0..1），由 WavRecorder 的 RMS 轮询而来，驱动声波团。 */
    var recLevel by androidx.compose.runtime.mutableStateOf(0f)

    /** 录音实时频谱（M319）：官方波形是 FFT 频谱，45 根 0..1。 */
    var recBars by androidx.compose.runtime.mutableStateOf(FloatArray(VoiceSpectrumAnalyzer.BAR_COUNT))
    private var recBarsVersion = -1
        private set
    private val speech = SpeechClient(
        BuildConfig.API_BASE_URL,
        { com.ggchat.android.data.ApiKeyStore(getApplication()).effectiveKey() },
        application.cacheDir,
    )
    private val mcloudSpeech = MCloudSpeechClient()
    private var mcloudSpeechSession: MCloudSpeechClient.Session? = null
    // M653：语音走用户自己填的 Key（release 包里 BuildConfig.API_KEY 为空）
    private val ttsPlayer = TtsStreamPlayer(
        BuildConfig.API_BASE_URL,
        { com.ggchat.android.data.ApiKeyStore(getApplication()).effectiveKey() },
        application,
    )
    /** M607：MCP 服务器配置（对话内使用工具时读取）。 */
    private val mcpStore = com.ggchat.android.data.McpServerStore(application)
    /** 识别中的协程句柄（M320：中断时取消） */
    private var transcribeJob: kotlinx.coroutines.Job? = null
    /** M680：通知栏实时对话进度（见 startProgressNotify）。 */
    private val progressNotifier by lazy {
        com.ggchat.android.notify.ChatProgressNotifier(getApplication())
    }
    /** M680：进度通知的轮询协程句柄；null = 当前没有在跑。 */
    private var progressJob: kotlinx.coroutines.Job? = null
    /** M680：这一轮开始的墙钟时间（算「用时」，也给通知的 setWhen 用）。 */
    private var progressStartedAt: Long? = null

    private companion object {
        /** M632：落盘合并窗口（毫秒）。太小起不到合并作用，太大会延迟持久化。 */
        const val PERSIST_DEBOUNCE_MS = 300L

        /**
         * M680：进度通知的刷新间隔（毫秒）。
         *
         * 不能跟着每个 token 发通知：`NotificationManager.notify` 是跨进程调用，一轮几千个 token
         * 会把主线程拖出可见的卡顿。800ms 在通知栏里看着就是"在动"，秒表也够细。
         */
        const val PROGRESS_TICK_MS = 800L
    }

    /**
     * M632：会话落盘的"最新快照"通道（CONFLATED：只保留最后一次）。
     * **必须声明在所有可能触发 persist() 的初始化之前** ——
     * 之前放在类尾部，构造期 line 160 调 persist() 时该字段还是 null，直接 NPE 崩溃。
     */
    private val persistChannel = kotlinx.coroutines.channels.Channel<List<StoredSession>>(
        kotlinx.coroutines.channels.Channel.CONFLATED,
    )

    // M652：**回退 M646 的异步加载** —— 那次改动里 init 的替换没生效，`sessionsReady` 永远是 false，
    // 而 persist() 又被它门控 → 会话从头到尾一次都没落过盘（真机表现：聊完切后台/重进就空了）。
    // 宁可首帧多解析一次，也不能丢数据。
    private val sessions: MutableList<StoredSession> = store.load()
    // M590：官方冷启动**进入新对话**。
    // 这里不再恢复最近更新的会话，而是开一个新的空会话；它**先不写进 sessions**（避免侧边栏堆空会话），
    // 发送第一条消息时由 send() 里的 `if (sessions.none { it.id == current.id }) sessions += current` 挂回去再落盘。
    private var current: StoredSession = StoredSession()
    private val history = mutableListOf<ChatTurn>()
    private var nextLocalId = -1L
    private var stopRequested = false
    private var activeBackend: ChatBackend? = null

    private class StopStreamException : RuntimeException("stopped by user")

    /** M622：**正在生成的文本**单独放一个 state —— 只让流式气泡读它，避免每 120ms 让整个 ChatUiState 失效。 */
    var streamingText by mutableStateOf("")

    var state by mutableStateOf(ChatUiState())
        private set

    init {
        // M544：把存量预设里 M493 追加的身份段清掉（只保留官方那一句），只跑一次
        tonePresets.migrateIdentityOnce()
        // M322：清掉历史遗留的空会话（旧版点「+」会不停新建「新对话」，抽屉里堆积一堆空会话），
        // 保留当前会话（哪怕它是空的）与非空会话。
        sessions.removeAll { it.messages.isEmpty() && it.id != current.id }
        if (sessions.isEmpty()) sessions += current
        restore(current)
        refreshSummaries()
        persist()
    }

    // ---------- 会话 ----------

    /**
     * M526：当前会话生效的预设 —— 会话绑定了就用自己的，否则用全局当前预设。
     * 这样「A 会话是猫娘、B 会话是奸商」互不影响，也不会因为切换全局预设改写旧会话。
     */
    fun currentPreset(): com.ggchat.android.data.TonePreset {
        val bound = current.presetId
        if (bound != null) {
            tonePresets.load().firstOrNull { it.id == bound }?.let { return it }
        }
        return tonePresets.active()
    }

    /** 当前会话生效的预设 id（切换面板用来标选中项 —— 按 id 比，不能按名字，用户可能重名）。 */
    fun currentPresetId(): String = currentPreset().id

    /** 当前会话绑定的预设名（供抽屉显示）。 */
    fun currentPresetName(): String = currentPreset().name

    /** 预设列表（供切换面板）。 */
    fun presetChoices(): List<com.ggchat.android.data.TonePreset> = tonePresets.load()

    /**
     * M528：把预设绑定到**任意会话**（侧边栏长按菜单用）。
     * @param sessionId 目标会话；@param presetId null = 跟随全局
     */
    fun bindPreset(sessionId: String, presetId: String?) {
        val target = sessions.firstOrNull { it.id == sessionId } ?: return
        target.presetId = presetId
        persist()
        if (current.id == sessionId) current = target
        val name = presetId?.let { pid -> presetChoices().firstOrNull { it.id == pid }?.name }
        // M540：预设变了 → 「预设只带最近 N 条」也要跟着变
        refreshContextStats()
        com.ggchat.android.ui.components.DsToast.show(
            if (name != null) "该会话预设：$name" else "该会话跟随全局预设",
        )
    }

    /** 把某个预设绑定到当前会话；null = 跟随全局。 */
    fun bindSessionPreset(id: String?) {
        current.presetId = id
        persist()
        refreshContextStats()
        com.ggchat.android.ui.components.DsToast.show(
            id?.let { pid -> presetChoices().firstOrNull { it.id == pid }?.name }?.let { "本会话改用「$it」" }
                ?: "本会话跟随全局预设",
        )
    }


    fun newChat() {
        if (state.sending) return
        // M322：已经在新对话里（当前会话没有任何消息）时，官方只弹「已经在新对话中」，
        // 不再新建（strings.xml: session_already_in_new_toast）。
        if (current.messages.isEmpty() && state.messages.isEmpty() && state.streaming == null) {
            com.ggchat.android.ui.components.DsToast.show("已经在新对话中")
            return
        }
        val session = StoredSession()
        // M525：预设里的开场白 → 新会话的第一条 assistant 消息（用户能编辑/删除，模型也会接着它说）
        val opening = currentPreset().openingText()
        if (opening.isNotBlank()) {
            session.messages += StoredMessage(role = "assistant", text = opening)
        }
        sessions += session
        current = session
        restore(session)
        refreshSummaries()
        persist()
        state = state.copy(drawerOpen = false)
    }

    fun openSession(id: String) {
        if (state.sending) return
        val session = sessions.firstOrNull { it.id == id } ?: return
        current = session
        restore(session)
        state = state.copy(drawerOpen = false)
    }

    fun togglePin(id: String) {
        val session = sessions.firstOrNull { it.id == id } ?: return
        session.pinned = !session.pinned
        refreshSummaries()
        persist()
    }

    fun renameSession(id: String, title: String) {
        val session = sessions.firstOrNull { it.id == id } ?: return
        session.title = title.take(40).ifBlank { "新对话" }
        refreshSummaries()
        persist()
    }

    /** 点用户气泡 / 长按「修改」：进入编辑态。官方语义是**先进入、不删消息**（点 ✕ 能原样退出）。 */
    fun editFrom(index: Int) {
        if (state.sending) return
        if (index !in state.messages.indices) return
        val target = current.messages.getOrNull(index) ?: return
        if (target.role != "user") return
        state = state.copy(editingIndex = index, editDraft = state.input, input = target.text)
    }

    /**
     * M441：编辑 AI 回答 —— 和改用户消息同一套手感：正文进输入框、点 ✕ 取消，
     * 发送时**不发请求**，把改后的文本存成这条回答的一个新版本。
     */
    fun editAnswer(index: Int) {
        if (state.sending) return
        val target = current.messages.getOrNull(index) ?: return
        if (target.role != "assistant") return
        val picked = target.versions.getOrNull(target.versionIndex)
        state = state.copy(
            editingAnswerIndex = index,
            editingIndex = null,
            editDraft = state.input,
            input = picked?.text ?: target.text,
        )
    }

    /** 关掉「修改输入 / 编辑回答」：恢复进编辑态之前输入框里的草稿，消息不动。 */
    fun cancelEdit() {
        if (state.editingIndex == null && state.editingAnswerIndex == null) return
        state = state.copy(
            editingIndex = null,
            editingAnswerIndex = null,
            input = state.editDraft,
            editDraft = "",
        )
    }

    /**
     * M441：把编辑后的文本存成这条回答的**新版本**（思考/搜索/角标沿用当前版本），不请求模型。
     * 存完从存储重建消息列表（和 M439 同一个坑：不重建会丢 versionCount）。
     */
    private fun saveAnswerEdit(index: Int, text: String) {
        val target = current.messages.getOrNull(index) ?: return
        if (target.role != "assistant") return
        val picked = target.versions.getOrNull(target.versionIndex)
        val base = picked ?: com.ggchat.android.data.StoredVersion(
            text = target.text,
            thinking = target.thinking,
            elapsed = target.elapsed,
            status = target.status,
            searches = target.searches,
            openedLinks = target.openedLinks,
            citations = target.citations,
        )
        val prior = target.versions.ifEmpty { listOf(base) }
        val versions = prior + base.copy(text = text)
        current.messages[index] = target.copy(
            text = text,
            versions = versions,
            versionIndex = versions.lastIndex,
        )
        // 本地回答被修改后，MCloud 服务端旧上下文不再代表这份历史。
        invalidateMCloudSession()
        if (state.mcloudActive) {
            // 重建完整历史，而不是只同步末条：MCloud 下次会从这份历史创建新远端会话。
            restore(current)
        } else if (index == current.messages.lastIndex && history.isNotEmpty() && history.last().role == "assistant") {
            history[history.lastIndex] = ChatTurn("assistant", text)
        }
        current.updatedAt = System.currentTimeMillis()
        state = state.copy(
            input = "",
            editDraft = "",
            editingAnswerIndex = null,
            editingIndex = null,
            messages = buildMessages(),
        )
        persist()
    }

    fun deleteSession(id: String) {
        if (state.sending) return
        sessions.removeAll { it.id == id }
        if (current.id == id) {
            current = sessions.maxByOrNull { it.updatedAt } ?: StoredSession().also { sessions += it }
            restore(current)
        }
        refreshSummaries()
        persist()
    }

    fun setDrawerOpen(open: Boolean) {
        state = state.copy(drawerOpen = open)
    }

    // ---------- 输入与设置 ----------

    fun onInputChange(text: String) {
        state = state.copy(input = text)
    }

    fun toggleThinking() {
        state = state.copy(thinking = !state.thinking)
        current.thinking = state.thinking
        persist()
    }

    fun toggleSearch() {
        // M478：第三方下也允许点亮（纯视觉，请求里不会发 DeepSeek 的 tools），点了会有提示说明
        state = state.copy(search = !state.search)
        current.search = state.search
        persist()
    }

    /** M495 调试入口：把「智能搜索」显式置为某状态（真机取证时不用手动点胶囊）。 */
    fun setSearch(enabled: Boolean) {
        if (state.search == enabled) return
        // M646：专家模式（deepseek-v4-pro）服务端不支持 deepseek_web_search。
        // MCloud 使用自己的 extra.enableForceNetworkSearch，不显示这条 DeepSeek 提示。
        if (enabled && state.mode == ChatMode.EXPERT && !state.mcloudActive) {
            com.ggchat.android.ui.components.DsToast.show("专家模式（deepseek-v4-pro）不支持联网搜索，切到快速模式才会真正联网")
        }
        state = state.copy(search = enabled)
        current.search = enabled
        persist()
    }

    fun selectMode(mode: ChatMode) {
        state = state.copy(mode = mode)
        current.mode = mode.name
        persist()
    }

    fun dismissError() {
        state = state.copy(error = null)
    }

    fun reportError(message: String) {
        state = state.copy(error = message)
    }

    fun startRecording(): Boolean {
        // M320：识别中（transcribing）再按麦克风官方是忽略的，不打断当前识别。
        if (state.sending || state.recording || state.transcribing) return state.recording
        val mcloudProvider = providers.active()?.takeIf { it.protocol == ProviderProtocol.MCLOUD }
        if (mcloudProvider != null && mcloudProvider.deviceId.isBlank()) {
            state = state.copy(error = "请在 MCloud 接口设置中填写或重新生成 Device ID")
            return false
        }
        if (mcloudProvider != null && mcloudProvider.apiKey.isBlank()) {
            state = state.copy(error = "还没有配置 MCloud Mobile Token —— 打开「设置 → 第三方接口」完成配置")
            return false
        }
        val session = if (mcloudProvider != null) {
            runCatching { mcloudSpeech.start(mcloudProvider.apiKey, mcloudProvider.deviceId) }.getOrElse {
                state = state.copy(error = "语音服务连接失败，请稍后重试")
                return false
            }
        } else {
            null
        }
        mcloudSpeechSession = session
        val pcmCallback: ((ByteArray, Int) -> Unit)? = session?.let { active ->
            { data, length -> active.send(data, length) }
        }
        val ok = recorder.start(pcmCallback)
        state = state.copy(recording = ok, error = if (ok) null else "无法启动录音")
        if (!ok) {
            session?.cancel()
            mcloudSpeechSession = null
        }
        if (ok) {
            viewModelScope.launch {
                while (state.recording) {
                    recLevel = recorder.level
                    if (recorder.barsVersion != recBarsVersion) {
                        recBarsVersion = recorder.barsVersion
                        recBars = recorder.bars
                    }
                    if (recorder.timedOut) {
                        // 到达 120s 上限：自动收尾并提交识别
                        stopRecordingAndTranscribe()
                        break
                    }
                    kotlinx.coroutines.delay(33)
                }
                recLevel = 0f
                recBars = FloatArray(VoiceSpectrumAnalyzer.BAR_COUNT)
                recBarsVersion = -1
            }
        }
        return ok
    }

    fun cancelRecording() {
        if (!state.recording) return
        recorder.stop()
        mcloudSpeechSession?.cancel()
        mcloudSpeechSession = null
        state = state.copy(recording = false)
    }

    fun stopRecordingAndTranscribe() {
        if (!state.recording) return
        val mcloudSession = mcloudSpeechSession
        val file = recorder.stop()
        state = state.copy(recording = false)
        if (file == null || file.length() < 3200) {
            // 太短（比如按一下就松）：黑色 toast，和语音链路的其它提示保持一致
            mcloudSession?.cancel()
            mcloudSpeechSession = null
            com.ggchat.android.ui.components.DsToast.show("录音太短，请再说一次")
            return
        }
        state = state.copy(transcribing = true)
        transcribeJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                mcloudSession?.finish() ?: speech.transcribe(file)
            }
            result.onSuccess { text ->
                // M308：官方「按住说话」松手后是**自动发送**（识别完直接出气泡），
                // 不是把文字留在输入框等用户再点发送。
                val spoken = text.trim()
                if (spoken.isEmpty()) {
                    // 官方：黑色 toast「未识别到内容」（不是输入栏上的蓝色错误条）
                    state = state.copy(transcribing = false)
                    com.ggchat.android.ui.components.DsToast.show("未识别到内容")
                } else {
                    state = state.copy(transcribing = false, input = spoken)
                    send()
                }
            }.onFailure { error ->
                if (error is kotlinx.coroutines.CancellationException) return@onFailure
                state = state.copy(transcribing = false)
                // 官方三种黑色 toast（交付  / strings.xml）：
                //   连接失败 → 网络异常，请稍后再试；其余识别失败 → 语音识别失败，请重试
                com.ggchat.android.ui.components.DsToast.show(
                    if (error is java.io.IOException) "网络异常，请稍后再试" else "语音识别失败，请重试",
                )
            }
            transcribeJob = null
            if (mcloudSpeechSession === mcloudSession) mcloudSpeechSession = null
        }
    }

    /** M320：来电/切后台等中断（官方  的「被中断」分支）。 */
    fun interruptVoiceInput() {
        when {
            state.recording -> {
                recorder.stop()
                mcloudSpeechSession?.cancel()
                mcloudSpeechSession = null
                state = state.copy(recording = false)
                com.ggchat.android.ui.components.DsToast.show("语音输入中断，请重试")
            }
            state.transcribing -> {
                mcloudSpeechSession?.cancel()
                mcloudSpeechSession = null
                transcribeJob?.cancel()
                transcribeJob = null
                state = state.copy(transcribing = false)
                com.ggchat.android.ui.components.DsToast.show("语音输入中断，请重试")
            }
        }
    }

    fun readAloud(text: String) {
        if (text.isBlank()) return
        val messageId = state.messages.firstOrNull { it.answerText == text }?.messageId
        stopSpeaking()
        state = state.copy(speaking = true, speechPlaying = false, speakingMessageId = messageId)
        // M324：流式播放（公共 TTS 的 PCM 流），首包到达即出声，不再等整段合成完
        // M408: 朗读前先净化（去掉 Markdown 记号与 emoji），否则 ## 标题、星号会被念出来
        val speakable = com.ggchat.android.ui.call.SpeechText.forTts(text).ifBlank { text }
        ttsPlayer.play(
            text = speakable,
            voiceId = if (settings.voiceId == "tide") "tide" else "stella",
            onStart = { viewModelScope.launch { state = state.copy(speechPlaying = true) } },
            onEnd = { viewModelScope.launch { state = state.copy(speaking = false, speechPlaying = false, speakingMessageId = null) } },
            onError = { msg ->
                viewModelScope.launch {
                    state = state.copy(speaking = false, speechPlaying = false, speakingMessageId = null)
                    com.ggchat.android.ui.components.DsToast.show(msg)
                }
            },
        )
    }

    override fun onCleared() {
        mcloudSpeechSession?.cancel()
        mcloudSpeechSession = null
        ttsPlayer.stop()
        // M680：ViewModel 销毁时别把常驻通知留在通知栏里
        progressJob?.cancel()
        runCatching { progressNotifier.cancel() }
        // M632：退出前把最新快照补写一次（放普通后台线程，避免在主线程做大文件序列化）
        val snapshot = sessions.toList()
        Thread { runCatching { store.save(snapshot) } }.apply { isDaemon = true }.start()
        super.onCleared()
    }

    fun stopSpeaking() {
        ttsPlayer.stop()
        if (state.speaking) state = state.copy(speaking = false, speechPlaying = false, speakingMessageId = null)
    }

    // ---------- 发送 ----------

    fun addAttachment(a: com.ggchat.android.core.model.Attachment) {
        if (a.name.isEmpty()) return
        if (providers.active()?.protocol == ProviderProtocol.MCLOUD) {
            state = state.copy(error = "MCloud 快速对话暂不支持附件，请使用纯文本提问")
            return
        }
        val duplicate = state.attachments.any { existing ->
            existing.uri == a.uri || (existing.name == a.name && existing.size == a.size)
        }
        if (duplicate) return
        state = state.copy(attachments = state.attachments + a)
    }

    fun removeAttachment(uri: String) {
        state = state.copy(attachments = state.attachments.filterNot { it.uri == uri })
    }

    /**
     * M615：**调试入口** —— 直接把一句话发出去（供 `adb --es debug_prompt "..."` 自动化验证）。
     * 只在 debug 构建里被调用。
     */
    fun debugSendText(text: String) {
        if (state.sending) return
        state = state.copy(input = text)
        send()
    }

    fun send() {
        val text = state.input.trim()
        // M441：编辑回答态下「发送」= 保存新版本，不发请求、不加消息
        state.editingAnswerIndex?.let { index ->
            if (text.isNotEmpty()) saveAnswerEdit(index, text)
            return
        }
        val attachments = state.attachments
        // M430：允许「只有附件、没有文字」发送（官方也是这样）
        if (state.sending || (text.isEmpty() && attachments.isEmpty())) return

        val provider = providers.active()
        val mcloud = provider?.protocol == ProviderProtocol.MCLOUD
        if (mcloud && attachments.isNotEmpty()) {
            state = state.copy(error = "MCloud 快速对话暂不支持附件，请使用纯文本提问")
            return
        }
        if (mcloud && provider?.deviceId.isNullOrBlank()) {
            state = state.copy(error = "请在 MCloud 接口设置中填写或重新生成 Device ID")
            return
        }
        val missingCredential = provider?.apiKey?.isBlank() ?: apiKeys.effectiveKey().isBlank()
        if (missingCredential) {
            state = state.copy(
                error = when {
                    mcloud -> "还没有配置 MCloud Mobile Token —— 打开「设置 → 第三方接口」完成配置"
                    provider != null -> "当前接口还没有配置 API Key —— 打开「设置 → 第三方接口」完成配置"
                    else -> "还没有配置 API Key —— 打开「设置 → 账号管理」填入 sk- 开头的密钥即可开始对话"
                },
            )
            return
        }
        val mcpEnabled = mcloud && settings.mcpInChat && runCatching {
            mcpStore.load().any { it.enabled }
        }.getOrDefault(false)
        if (mcpEnabled) {
            state = state.copy(error = "MCloud 快速对话暂不支持 MCP，请关闭「在对话中使用 MCP 工具」")
            return
        }

        // M430：短文本类附件直接内联进请求；图片/文档在发送协程里走 Files API
        val requestText = AttachmentPrompt.build(text, attachments) { a -> readTextAttachment(a) }

        // 编辑态下发送：从被编辑的那条消息截断，再用新文本替换（官方「修改输入」语义）
        val editing = state.editingIndex
        if (editing != null) {
            if (editing in current.messages.indices) {
                while (current.messages.size > editing) current.messages.removeAt(current.messages.lastIndex)
                invalidateMCloudSession()
                restore(current)
            }
            state = state.copy(editingIndex = null, editDraft = "")
        }

        // 全删光之后（或任何 current 还不在 sessions 里的情况）先挂进去，否则 persist() 只写 sessions，消息会丢
        if (sessions.none { it.id == current.id }) sessions += current
        current.messages += StoredMessage(role = "user", text = text, attachments = attachments)
        current.updatedAt = System.currentTimeMillis()
        if (current.title == "新对话" || current.title.isBlank()) {
            current.title = (text.ifBlank { attachments.firstOrNull()?.name.orEmpty() }).take(18)
        }
        if (!mcloud || current.mcloudProviderId != provider?.id) invalidateMCloudSession()
        state = state.copy(
            input = "",
            attachments = emptyList(),
            messages = buildMessages(),
            error = null,
            mcloudActive = mcloud,
        )
        persist()
        // M432：附件在发送协程里上传（Files API），拿到 file-api-... 再发请求
        // M607：开启「在对话中使用 MCP 工具」且存在已启用服务器时，这一轮交给 MCP 工具循环（非流式）
        if (settings.mcpInChat && tryMcpTurn(requestText)) return
        stream(requestText, attachments)
    }

    /**
     * M607：用 MCP 工具跑一轮对话（独立于流式主链路）。
     * 返回 true 表示这一轮已被接管（调用方不要再走 stream）。
     */
    private fun tryMcpTurn(prompt: String): Boolean {
        val servers = runCatching { mcpStore.load().filter { it.enabled } }.getOrDefault(emptyList())
        if (servers.isEmpty()) return false
        viewModelScope.launch {
            state = state.copy(sending = true, error = null)
            com.ggchat.android.ui.components.DsToast.show("正在调用 MCP 工具…")
            // M680：这一轮的正文在 streamingText 里，通知走另一条取值路径
            startProgressNotify(fromMcp = true)

            val acc = StringBuilder()
            // M613：**走 state.streaming**（和主链路同一条渲染路径），所以能逐字出
            streamingText = ""
            state = state.copy(streaming = mcpStreaming(""))   // 只建一次占位，后续只更新 streamingText

            val deltas = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
            val painter = launch {
                var last = 0L
                for (piece in deltas) {
                    acc.append(piece)
                    val now = System.currentTimeMillis()
                    if (now - last >= 120) {
                        last = now
                        streamingText = acc.toString()
                    }
                }
                // 收尾时再画一次，避免最后一小段没上屏
                state = state.copy(streaming = mcpStreaming(acc.toString()))
            }

            val result = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val byServer = HashMap<String, List<com.ggchat.android.core.mcp.McpTool>>()
                    servers.forEach { s -> byServer[s.id] = com.ggchat.android.core.mcp.McpClient(s).listTools() }
                    val defs = com.ggchat.android.core.mcp.buildMcpToolDefs(servers, byServer)
                    com.ggchat.android.core.mcp.McpChatRunner(
                        apiBaseUrl = BuildConfig.API_BASE_URL,
                        apiKey = com.ggchat.android.data.ApiKeyStore(getApplication()).effectiveKey(),
                        onTextDelta = { piece -> deltas.trySend(piece) },
                    ).run(
                        prompt = prompt,
                        servers = servers,
                        toolDefs = defs,
                        maxRounds = 16,
                        // M618：带最近 12 条历史（去掉刚追加的这条 user），"继续"才有意义
                        history = current.messages.dropLast(1).takeLast(12).map { it.role to it.text },
                    )
                }
            }
            deltas.close()
            painter.join()

            result.onSuccess { r ->
                val trace = r.calls.joinToString("\n") { c ->
                    "· ${c.toolName}${if (c.isError) "（失败）" else ""}"
                }
                val head = if (trace.isBlank()) "" else "【已调用工具】\n$trace\n\n"
                val capNote = if (r.rounds >= 16) {
                    "\n\n（已达到本轮工具调用上限 16 轮，任务可能还没做完；再发一句「继续」可以让它接着做。）"
                } else {
                    ""
                }
                val answer = head + r.text.ifBlank {
                    acc.toString().ifBlank { "（工具已执行，但没有文字回答）" }
                } + capNote
                current.messages += StoredMessage(role = "assistant", text = answer)
                current.updatedAt = System.currentTimeMillis()
                state = state.copy(sending = false, streaming = null, messages = buildMessages())
                persist()
                // M680：通知收尾（前台只撤，后台留一条「回答完成」）
                finishProgressNotify(answer)
            }.onFailure { e ->
                state = state.copy(
                    sending = false,
                    streaming = null,
                    error = "MCP 工具调用失败：${e.message}",
                )
                cancelProgressNotify()
            }
        }
        return true
    }

    /** M613：构造"生成中"消息（与主链路一样的 fragments 结构，UI 才逐字画）。 */
    private fun mcpStreaming(text: String) = ChatMessage(
        messageId = -1L,
        parentId = null,
        role = Role.ASSISTANT,
        status = "WIP",   // M616：UI 认的是 WIP（见 MessageList L558），写错就画不出"生成中"
        thinkingEnabled = false,
        searchEnabled = false,
        searchTriggered = false,
        accumulatedTokenUsage = 0L,
        conversationMode = null,
        hasPendingFragment = true,
        fragments = listOf(ResponseFragment(0, 1, text, emptyList())),
    )
    /** M432：把附件传到 Files API，返回可引用的 file_id（失败的图片退回 base64）。 */
    private data class UploadResult(
        val fileIds: List<String> = emptyList(),
        val imageDataUrls: List<String> = emptyList(),
        val remoteIds: List<Pair<String, String>> = emptyList(),
    )

    private fun uploadAttachments(
        attachments: List<com.ggchat.android.core.model.Attachment>,
    ): UploadResult {
        val fileIds = mutableListOf<String>()
        val images = mutableListOf<String>()
        val remote = mutableListOf<Pair<String, String>>()
        attachments.forEach { a ->
            val file = localFileFor(a)
            // 文本类附件已经内联进请求，不必再传
            // M641：图片**始终**准备 base64 —— 官方 Anthropic 接口只认 image 内容块，
            // 之前"上传成功就只记 file_id"会让图片彻底丢失（模型读不到图）。
            if (a.isImage) {
                dataUrlFor(a)?.let { images += it }
            }
            if (file != null && !com.ggchat.android.ui.chat.AttachmentPrompt.isTextLike(a) && !a.isImage) {
                val id = a.remoteId ?: filesApi().upload(file, a)
                if (id != null) {
                    fileIds += id
                    remote += a.uri to id
                }
            }
        }
        return UploadResult(fileIds, images, remote)
    }

    private fun persistRemoteIds(ids: List<Pair<String, String>>) {
        val position = current.messages.indexOfLast { it.role == "user" }
        val message = current.messages.getOrNull(position) ?: return
        val map = ids.toMap()
        current.messages[position] = message.copy(
            attachments = message.attachments.map { a -> map[a.uri]?.let { a.copy(remoteId = it) } ?: a },
        )
        persist()
    }

    private fun localFileFor(a: com.ggchat.android.core.model.Attachment): java.io.File? = runCatching {
        val uri = android.net.Uri.parse(a.uri)
        if (uri.scheme == "file") {
            java.io.File(uri.path!!).takeIf { it.exists() }
        } else {
            // content:// 就地落一份缓存再上传
            val dir = java.io.File(getApplication<android.app.Application>().cacheDir, "upload")
                .apply { mkdirs() }
            val out = java.io.File(dir, a.name.replace(Regex("[^\\w.\\u4e00-\\u9fa5-]"), "_"))
            getApplication<android.app.Application>().contentResolver.openInputStream(uri)?.use { input ->
                out.outputStream().use { o -> input.copyTo(o) }
            }
            out.takeIf { it.exists() }
        }
    }.getOrNull()

    /**
     * M431：图片兜底路径 —— data URL（官方「图像理解」）：长边压到 1568px、JPEG 85%。
     * 正常情况下图片走 Files API 的 file_id，只有上传失败才用这里的 base64。
     */
    /**
     * M646：把图片转成 base64 data URL。
     *
     * 两条优化（之前是"整张读进内存 → 再缩放"）：
     * 1. 先 `inJustDecodeBounds` 读尺寸，用 `inSampleSize` **解码时就降采样** —— 4000×3000 的
     *    手机原图不会再解出 48MB 的位图（低内存机型容易 OOM）；
     * 2. 编码后若仍 > 1.5MB，逐步降质量（最低 55）—— 避免请求体过大导致超时/被拒/计费爆炸。
     *
     * 长边上限 1568 与压缩质量 85 沿用原实现（官方客户端同量级）。
     */
    private fun dataUrlFor(a: com.ggchat.android.core.model.Attachment): String? = runCatching {
        val file = localFileFor(a) ?: return@runCatching null
        val maxSide = 1568
        val maxBytes = 1_500_000

        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        file.inputStream().use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = file.inputStream().use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }
            ?: return@runCatching null

        val scale = minOf(1f, maxSide.toFloat() / maxOf(bmp.width, bmp.height))
        val scaled = if (scale < 1f) {
            android.graphics.Bitmap.createScaledBitmap(
                bmp,
                (bmp.width * scale).toInt().coerceAtLeast(1),
                (bmp.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            bmp
        }

        var quality = 85
        var bytes: ByteArray
        while (true) {
            val out = java.io.ByteArrayOutputStream()
            scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality, out)
            bytes = out.toByteArray()
            if (bytes.size <= maxBytes || quality <= 55) break
            quality -= 10
        }
        if (scaled !== bmp) scaled.recycle()
        bmp.recycle()
        "data:image/jpeg;base64," + android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
    }.getOrNull()
    /** 只内联文本类文件，且限制 32KB，避免把请求撑爆。 */
    private fun readTextAttachment(a: com.ggchat.android.core.model.Attachment): String? {
        val textLike = a.mime.startsWith("text/") || a.mime in setOf(
            "application/json", "application/xml", "application/javascript",
        ) || a.name.substringAfterLast('.', "").lowercase() in setOf(
            "txt", "md", "json", "csv", "log", "kt", "java", "py", "js", "ts", "tsx", "jsx",
            "xml", "yml", "yaml", "html", "css", "c", "cpp", "h", "go", "rs", "sh",
        )
        if (!textLike) return null
        return runCatching {
            val uri = android.net.Uri.parse(a.uri)
            val bytes = if (uri.scheme == "file") {
                java.io.File(uri.path!!).readBytes()
            } else {
                getApplication<android.app.Application>().contentResolver
                    .openInputStream(uri)?.use { it.readBytes() } ?: return null
            }
            val capped = if (bytes.size > 32 * 1024) bytes.copyOf(32 * 1024) else bytes
            String(capped, Charsets.UTF_8)
        }.getOrNull()
    }


/**
 * M508：把阅读链接的两块原文拼成 assistant 的 `content` 数组（JSON 字符串）。
 *
 * 官方 公开说明 该逻辑：只回传 `kind == read_link` 的 `server_tool_use` 与
 * `web_fetch_tool_result`，并保留 `signature`；没有签名的一律不回传。
 */
private fun readLinkBlocksJson(links: List<com.ggchat.android.data.StoredReadLink>): String? {
    if (links.isEmpty()) return null
    val blocks = mutableListOf<kotlinx.serialization.json.JsonElement>()
    links.forEach { link ->
        val use = link.useJson ?: return@forEach
        val result = link.resultJson ?: return@forEach
        if (link.signature.isBlank()) return@forEach
        runCatching { kotlinx.serialization.json.Json.parseToJsonElement(use) }.getOrNull()?.let { blocks += it }
        runCatching { kotlinx.serialization.json.Json.parseToJsonElement(result) }.getOrNull()?.let { blocks += it }
    }
    if (blocks.isEmpty()) return null
    return kotlinx.serialization.json.JsonArray(blocks).toString()
}
    /** M427：正在「重新生成」时，被替换的那条回答（收尾时把新内容作为新版本追加回去）。 */
    private var regenerateTarget: StoredMessage? = null

    private fun backendFor(provider: ApiProvider?): ChatBackend = when {
        provider?.protocol == ProviderProtocol.MCLOUD -> MCloudChatBackend(
            baseUrl = provider.baseUrl.ifBlank { MCloudChatBackend.DEFAULT_ENDPOINT },
            apiKey = provider.apiKey,
            deviceId = provider.deviceId,
        )
        provider != null -> OpenAiCompatBackend(
            provider.baseUrl,
            provider.apiKey,
            supportsServerTools = provider.serverToolsSupported,
            thinkingStyle = provider.thinkingStyle,
        )
        settings.officialTone -> com.ggchat.android.core.backend.official.AnthropicMessagesBackend(
            BuildConfig.API_BASE_URL,
            apiKeys.effectiveKey(),
            currentPreset(),
        )
        else -> OpenAiCompatBackend(BuildConfig.API_BASE_URL, apiKeys.effectiveKey())
    }

    private fun invalidateMCloudSession() {
        current.mcloudSessionId = null
        current.mcloudProviderId = null
    }

    /**
     * M505：这条回答能否「继续生成」。
     *
     * 官方规则（公开说明  → 该判断）：
     * - 只有"用户主动停止"或"因输出上限结束（max_tokens）"的回复可以续写，报错回复不行；
     * - 拒绝、客户端工具调用不能续写；
     * - 本轮含服务端工具（搜索 / 打开网页 / 阅读链接）或模板提示不能续写；
     * - 必须是最后一条，且前面有对应的用户提问。
     */
    fun canContinue(): Boolean {
        if (state.sending || state.mcloudActive) return false
        val msg = current.messages.lastOrNull() ?: return false
        if (msg.role != "assistant") return false
        if (msg.status != "INCOMPLETE") return false
        if (msg.text.isBlank()) return false
        // 官方文档：用过 deepseek_web_search / deepseek_read_url 的回复不能续写（服务端返回 400）
        if (msg.searches.isNotEmpty() || msg.openedLinks.isNotEmpty() || msg.readLinks.isNotEmpty()) return false
        val question = current.messages.dropLast(1).lastOrNull { it.role == "user" } ?: return false
        return question.text.isNotBlank() || question.attachments.isNotEmpty()
    }

    /**
     * M505：继续生成 —— 官方机制是 **assistant prefill**：
     * 把本轮提问重新发一次，并在末尾追加一条 `assistant` 消息（内容 = 已经写出来的部分），
     * 服务端会从那里接着写；新内容**追加**到同一条回答后面，不新建消息
     * （公开说明  的 `toRequestMessages` + `types.ts` 注释
     * 「末尾 assistant 自动触发继续生成，无需 prefix 字段」）。
     */
    fun continueReply() {
        if (!canContinue()) return
        val target = current.messages.last()
        val partial = target.text
        val question = current.messages.dropLast(1).last { it.role == "user" }
        val context = current.messages.dropLast(2).map { m ->
            ChatTurn(if (m.role == "user") "user" else "assistant", m.text)
        }

        state = state.copy(sending = true, streaming = null, error = null)
        stopRequested = false
        // M680：续写也是一轮生成，通知照走
        startProgressNotify()
        viewModelScope.launch {
            val provider = providers.active()
            // 与发送一致：第三方接口按该 Provider 的 快速/专家 映射；没配则用当前模式
            val model = provider?.let { if (state.mode == ChatMode.EXPERT) it.expert else it.fast }
                ?: state.mode.model
            val backend = backendFor(provider)

            val builder = StreamPatchBuilder(false, 0)
            val reducer = ChatStreamReducer()
            reducer.consume(SseEvent(null, builder.start().toString()))
            // 把已有正文当作第一段喂进去：界面从"已有内容"开始往后追加（官方也是原地追加同一块）
            builder.content(partial).forEach { reducer.consume(SseEvent(null, it.toString())) }
            state = state.copy(streaming = reducer.message())

            var failure: String? = null
            var stopped = false
            try {
                backend.chat(
                    ChatRequest(
                        model = model,
                        thinking = false,
                        // 上下文 + 本轮提问 + assistant 前缀（prefill）
                        messages = context + ChatTurn("user", question.text.orEmpty()) + ChatTurn("assistant", partial),
                        search = false,
                        wantTitle = false,
                    ),
                ).collect { chunk ->
                    if (stopRequested) throw StopStreamException()
                    when (chunk) {
                        is StreamChunk.Content -> {
                            builder.content(chunk.text).forEach { reducer.consume(SseEvent(null, it.toString())) }
                            state = state.copy(streaming = reducer.message())
                        }
                        is StreamChunk.Done -> {
                            builder.finish(0, 0).forEach { reducer.consume(SseEvent(null, it.toString())) }
                        }
                        is StreamChunk.Usage -> {
                            if (com.ggchat.android.BuildConfig.DEBUG) {
                                android.util.Log.d(
                                    "UsageDbg",
                                    "in=${chunk.inputTokens} cacheRead=${chunk.cacheReadTokens} cacheWrite=${chunk.cacheCreationTokens} " +
                                        "out=${chunk.outputTokens} think=${chunk.thinkingTokens} " +
                                        "search=${chunk.webSearchRequests} fetch=${chunk.webFetchRequests}",
                                )
                            }
                        }
                        is StreamChunk.ReadLink -> {
                            // M508：续写不会带阅读链接（官方：用过联网工具的回复不能续写），忽略
                        }
                        is StreamChunk.Failure -> failure = chunk.message
                        else -> Unit
                    }
                }
            } catch (_: StopStreamException) {
                stopped = true
            }

            // M532：服务端报「上下文过长」→ 自动把窗口降一档，下次请求更早压缩
            failure?.let { msg ->
                if (looksLikeContextOverflow(msg)) {
                    val lower = (settings.contextWindowTokens / 2).coerceAtLeast(16_000)
                    if (lower < settings.contextWindowTokens) {
                        settings.contextWindowTokens = lower
                        com.ggchat.android.ui.components.DsToast.show("上下文超出限制，已把窗口降到 ${lower / 1000}k")
                    }
                }
            }

            val text = reducer.message()?.answerText
            if (failure != null || text.isNullOrBlank()) {
                state = state.copy(sending = false, streaming = null, error = failure ?: "没有收到有效响应")
                cancelProgressNotify()
                return@launch
            }
            // 追加后的整段文本写回同一条回答（不新建消息、不加版本）
            val merged = current.messages.last().copy(
                text = text,
                status = if (stopped) "INCOMPLETE" else "FINISHED",
            )
            current.messages[current.messages.lastIndex] = merged
            current.updatedAt = System.currentTimeMillis()
            state = state.copy(messages = buildMessages(), streaming = null, sending = false)
            refreshSummaries()
            persist()
            // M680：用户自己按了停止 → 不当成「回答完成」
            if (stopped) cancelProgressNotify() else finishProgressNotify(text)
        }
    }



    fun regenerate() {
        if (state.sending) return
        val lastUser = current.messages.lastOrNull { it.role == "user" } ?: return
        if (lastUser.text.isBlank()) return

        // 官方：重新生成不是「删掉旧的」，而是给这一轮回答加一个新版本，底部可以 < 2/2 > 切回旧的
        regenerateTarget = current.messages.lastOrNull { it.role == "assistant" }

        while (current.messages.isNotEmpty() && current.messages.last().role == "assistant") {
            current.messages.removeAt(current.messages.lastIndex)
        }
        if (history.isNotEmpty() && history.last().role == "assistant") history.removeAt(history.lastIndex)
        // stream() 会重新追加本轮 user；先移除旧引用，避免重建 MCloud 会话时重复提问。
        if (history.isNotEmpty() && history.last().role == "user") history.removeAt(history.lastIndex)
        invalidateMCloudSession()

        state = state.copy(messages = buildMessages(), error = null)
        persist()
        stream(lastUser.text)
    }

    /** 切换到某一轮回答的第 [index] 个版本。 */
    fun switchVersion(messageId: Long, index: Int) {
        val position = messageId.toInt()
        val stored = current.messages.getOrNull(position) ?: return
        val versions = stored.versions
        if (stored.role != "assistant" || index !in versions.indices) return
        val version = versions[index]
        current.messages[position] = stored.copy(
            text = version.text,
            thinking = version.thinking,
            elapsed = version.elapsed,
            status = version.status,
            searches = version.searches,
            openedLinks = version.openedLinks,
            versionIndex = index,
        )
        invalidateMCloudSession()
        if (state.mcloudActive) restore(current) else state = state.copy(messages = buildMessages())
        persist()
    }

    /**
     * M431 调试入口：把一张本地图片当附件发出去（`am start ... --es send_image <path>`）。
     * 仅用于真机验证「图片真的进了请求」，正式交互仍走相册/拍照。
     */
    fun debugSendImage(path: String) {
        if (!com.ggchat.android.BuildConfig.DEBUG) return
        val src = java.io.File(path)
        if (!src.exists()) return
        val dir = java.io.File(getApplication<android.app.Application>().filesDir, "attachments/picked")
            .apply { mkdirs() }
        val dest = java.io.File(dir, "debug_${System.currentTimeMillis()}_${src.name}")
        runCatching { src.copyTo(dest, overwrite = true) }.onFailure { return }
        val ext = src.name.substringAfterLast('.', "").lowercase()
        val mime = when (ext) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "pdf" -> "application/pdf"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "txt", "md" -> "text/plain"
            else -> "application/octet-stream"
        }
        state = state.copy(
            input = if (mime.startsWith("image/")) "这张图里是什么？请简短描述。" else "这个文件里讲了什么？请简短总结。",
        )
        addAttachment(
            com.ggchat.android.core.model.Attachment(
                uri = android.net.Uri.fromFile(dest).toString(),
                name = src.name,
                size = dest.length(),
                mime = mime,
            ),
        )
        send()
    }

    /** M435：快捷提示（这是什么/分析一下…）点一下直接发送。 */
    fun sendPrompt(text: String) {
        if (state.sending) return
        state = state.copy(input = text)
        send()
    }

    fun copyTextOf(message: ChatMessage): String = message.answerText

    /** 用户点「停止生成」：保留已生成内容；MCloud 同时立即发送 chat.stop。 */
    fun stopGeneration() {
        if (state.sending) {
            stopRequested = true
            activeBackend?.stop()
        }
    }

    // ---------- M680：通知栏实时对话进度 ----------

    /**
     * 开一轮进度通知（由 stream / continueReply / tryMcpTurn 在把 `sending` 置 true 之后调用）。
     *
     * 只在这个协程里读正文快照：**不碰**流式渲染的热路径，也不跟着每个 chunk 发通知
     * （原因见 [PROGRESS_TICK_MS]）。
     * 收尾由 [finishProgressNotify] / [cancelProgressNotify] 负责，这里循环到 `sending` 变 false 就退出。
     *
     * @param fromMcp MCP 那一轮**不能**从 `state.streaming` 取正文 —— 它只在首尾各画一次占位，
     *   增量都在 `streamingText` 里（见 tryMcpTurn 的 painter）。用参数而不是字段，
     *   免得上一条链路的取值方式漏到下一轮。
     */
    private fun startProgressNotify(fromMcp: Boolean = false) {
        if (!settings.chatProgressNotify) return
        val notifier = progressNotifier
        // 这里**不**因为「暂时没有通知权限」就放弃：Android 13 的权限弹窗正好在这时候弹出来，
        // 用户点了允许之后，下一次 tick 的 update 就能把通知补上（notifier 内部每次都会自检权限）。
        progressJob?.cancel()
        val startedAt = System.currentTimeMillis()
        progressStartedAt = startedAt
        progressJob = viewModelScope.launch {
            notifier.start(progressTitle(), startedAt)
            while (state.sending) {
                val answer = if (fromMcp) streamingText else state.streaming?.answerText.orEmpty()
                val chars = com.ggchat.android.notify.ChatProgressText.charCount(answer)
                val body = com.ggchat.android.notify.ChatProgressText.preview(answer)
                val line = com.ggchat.android.notify.ChatProgressText.progressLine(
                    chars,
                    System.currentTimeMillis() - startedAt,
                )
                notifier.update(
                    title = progressTitle(),
                    // 一个字都还没有（首包没到 / 正在思考）→ 正文直接放带计时的等待文案
                    body = body.ifBlank { line },
                    line = if (chars > 0) line else "",
                    startedAt = startedAt,
                )
                kotlinx.coroutines.delay(PROGRESS_TICK_MS)
            }
        }
    }

    /** 一轮正常收尾：撤常驻通知；App 在后台时留一条「回答完成」（前台不打扰）。 */
    private fun finishProgressNotify(answer: String) {
        val elapsed = progressStartedAt?.let { System.currentTimeMillis() - it } ?: 0L
        progressJob?.cancel()
        progressJob = null
        progressStartedAt = null
        if (!settings.chatProgressNotify) {
            runCatching { progressNotifier.cancel() }
            return
        }
        val chars = com.ggchat.android.notify.ChatProgressText.charCount(answer)
        // 一个字都没生成（失败 / 空响应）就别报「完成」
        if (chars <= 0) {
            runCatching { progressNotifier.cancel() }
            return
        }
        progressNotifier.finish(
            title = progressTitle(),
            body = com.ggchat.android.notify.ChatProgressText.preview(answer),
            line = com.ggchat.android.notify.ChatProgressText.doneLine(chars, elapsed),
        )
    }

    /** 失败 / 被用户停止：常驻通知直接撤掉，不留「完成」。 */
    private fun cancelProgressNotify() {
        progressJob?.cancel()
        progressJob = null
        progressStartedAt = null
        runCatching { progressNotifier.cancel() }
    }

    /** 通知标题 = 会话标题（新会话在首条回答期间还没有服务端标题时用「新对话」）。 */
    private fun progressTitle(): String = current.title.ifBlank { "新对话" }.take(40)

    private fun stream(userText: String, attachments: List<com.ggchat.android.core.model.Attachment> = emptyList()) {
        val mode = ChatMode.fromName(current.mode)
        val thinking = current.thinking
        val search = current.search

        stopRequested = false
        // 官方「已思考（用时 N 秒）」来自服务端 patch；走官方 API 时该字段为空，这里用客户端计时补齐
        val requestStart = System.currentTimeMillis()
        var thinkingSecs: Double? = null
        // M456: post an empty WIP streaming message immediately, so the generating indicator
        // appears the moment send is tapped (it used to stay null until the first chunk).
        state = state.copy(
            sending = true,
            streaming = com.ggchat.android.core.model.ChatMessage(
                messageId = -1L,
                parentId = null,
                role = com.ggchat.android.core.model.Role.ASSISTANT,
                status = "WIP",
                thinkingEnabled = state.thinking,
                searchEnabled = state.search,
                searchTriggered = false,
                accumulatedTokenUsage = 0L,
                conversationMode = null,
                hasPendingFragment = true,
                fragments = emptyList(),
            ),
        )
        // M680：通知栏开始跟着这一轮走（内部自己判断开关/权限）
        startProgressNotify()
        viewModelScope.launch {
            // M432：先把附件传到 Files API（IO 线程），拿到 file_id 再发请求
            var fileIds: List<String> = emptyList()
            var imageDataUrls: List<String> = emptyList()
            if (attachments.isNotEmpty()) {
                val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    uploadAttachments(attachments)
                }
                fileIds = result.fileIds
                imageDataUrls = result.imageDataUrls
                if (result.remoteIds.isNotEmpty()) {
                    persistRemoteIds(result.remoteIds)
                }
            }
            // 官方：图片与文档解析只有 deepseek-flash 支持，带附件时强制走快速模式
            // M473：如果用户在「第三方接口」里选了 Provider，模型按 该 Provider 的 快速/专家 映射取
            val provider = providers.active()
            val mapped = provider?.let { p -> if (mode == ChatMode.EXPERT) p.expert else p.fast }
            val model = when {
                provider?.protocol == ProviderProtocol.MCLOUD -> mapped ?: MCloudChatBackend.DEFAULT_MODEL
                fileIds.isNotEmpty() || imageDataUrls.isNotEmpty() -> provider?.fast ?: ChatMode.FAST.model
                mapped != null -> mapped
                else -> mode.model
            }
            val backend = backendFor(provider)
            val presetNow = currentPreset()
            // M531：早期对话若已压缩，请求里跳过被覆盖的轮次，并把摘要放进 system
            val compaction = current.compaction?.takeIf {
                it.summary.isNotBlank() && it.coveredCount in 0..history.size
            }
            val summarySuffix = compaction?.let {
                "\n\n【此前对话摘要（早期内容已压缩）】\n" + it.summary
            }
            // M525：按预设限制历史条数（0 = 不限制），避免长对话稀释设定
            val afterCompaction = if (compaction != null) history.drop(compaction.coveredCount) else history.toList()
            val limitedHistory = com.ggchat.android.data.ContextLimit.apply(afterCompaction, presetNow.contextMessages)
            // M525：有开场白时历史会以 assistant 开头，Anthropic 兼容接口要求「assistant 必须跟在 user 之后」
            // → 请求里补一条极短的 user 起手（只进请求，不落盘、不显示）
            val historyTurns = if (limitedHistory.isNotEmpty() && limitedHistory.first().role == "assistant") {
                listOf(ChatTurn("user", "（开始）")) + limitedHistory
            } else {
                limitedHistory
            }
            val baseTurns = historyTurns + ChatTurn("user", userText, imageDataUrls, fileIds)
            // M519：把「思考模式」marker 贴到**首轮 user 消息末尾**（官方训练时的注入位置，见 PresetMarkers 注释）
            val turns = com.ggchat.android.data.PresetMarkers.applyToFirstUserTurn(
                baseTurns,
                presetNow.thinkingMode,
            )

            val reducer = ChatStreamReducer()
            val builder = StreamPatchBuilder(thinking, 0)
            reducer.consume(SseEvent(null, builder.start().toString()))

            var failure: String? = null
            var citations: List<com.ggchat.android.core.model.Citation> = emptyList()
            // M505：停止原因（max_tokens = 被输出上限截断）+ 是否用户主动停止 —— 两者都可「继续生成」
            var stopReason: String? = null
            var stoppedByUser = false
            // M509：本轮用量（公开 API 的 usage，就是计费用的那份）
            var usage: StreamChunk.Usage? = null
            // M508：阅读链接的原始块（按 tool_use_id 配对，下一轮原样回传）
            val readLinkUses = linkedMapOf<String, String>()
            val readLinkResults = linkedMapOf<String, String>()

            activeBackend = backend
            if (stopRequested) backend.stop()
            try {
            // M496：官方只在「会话还没有标题」的**首轮**请求自动标题（标题随 message_delta 下发）
            val wantTitle = current.messages.count { it.role == "user" } <= 1
            backend.chat(
                ChatRequest(
                    model = model,
                    // MCloud 没有 system 字段；新建远端会话时只需携带压缩摘要，不注入 DeepSeek 身份预设。
                    system = if (provider?.protocol == ProviderProtocol.MCLOUD) {
                        summarySuffix
                    } else {
                        presetNow.effectiveSystem() + (summarySuffix ?: "")
                    },
                    // M525：采样参数来自预设（null 不发，保持官方默认）
                    temperature = presetNow.temperature,
                    topP = presetNow.topP,
                    maxTokens = presetNow.maxTokens,
                    thinking = thinking,
                    messages = turns,
                    search = search,
                    wantTitle = wantTitle,
                    backendSessionId = current.mcloudSessionId.takeIf {
                        provider?.protocol == ProviderProtocol.MCLOUD && current.mcloudProviderId == provider?.id
                    },
                ),
            )
                .collect { chunk ->
                    // started 的 sessionId 即使用户刚点了停止也要保存，下一次才能续聊。
                    if (stopRequested && chunk !is StreamChunk.Session) throw StopStreamException()
                    when (chunk) {
                        is StreamChunk.Reasoning -> {
                            builder.reasoning(chunk.text).forEach { reducer.consume(SseEvent(null, it.toString())) }
                            state = state.copy(streaming = reducer.message())
                        }
                        is StreamChunk.Content -> {
                            if (thinkingSecs == null) {
                                thinkingSecs = (System.currentTimeMillis() - requestStart) / 1000.0
                            }
                            builder.content(chunk.text).forEach { reducer.consume(SseEvent(null, it.toString())) }
                            state = state.copy(streaming = reducer.message()?.withThinkingElapsed(thinkingSecs))
                        }
                        is StreamChunk.Annotations -> {
                            citations = parseCitations(chunk.json)
                        }
                        is StreamChunk.ToolEvent -> {
                            val event = StreamPatchBuilder.parseEvent(chunk.json)
                            if (event != null) {
                                val kind = (event["type"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                                val patches = when (kind) {
                                    "call_started" -> builder.toolStarted(event)
                                    "call_completed" -> builder.toolCompleted(event)
                                    else -> emptyList()
                                }
                                patches.forEach { reducer.consume(SseEvent(null, it.toString())) }
                                state = state.copy(streaming = reducer.message())
                            }
                        }
                        is StreamChunk.Done -> {
                            stopReason = chunk.stopReason
                            builder.finish(0, 0).forEach { reducer.consume(SseEvent(null, it.toString())) }
                        }
                        is StreamChunk.Title -> {
                            // M496：服务端标题优先（会覆盖发送时用首句截断的占位标题）
                            if (chunk.text.isNotBlank()) {
                                current.title = chunk.text.take(40)
                                current.updatedAt = System.currentTimeMillis()
                                refreshSummaries()
                                persist()
                            }
                        }
                        is StreamChunk.Session -> {
                            if (provider?.protocol == ProviderProtocol.MCLOUD && chunk.id.isNotBlank()) {
                                current.mcloudSessionId = chunk.id
                                current.mcloudProviderId = provider.id
                                persist()
                            }
                        }
                        is StreamChunk.Usage -> {
                            usage = chunk
                            if (com.ggchat.android.BuildConfig.DEBUG) {
                                android.util.Log.d(
                                    "UsageDbg",
                                    "in=${chunk.inputTokens} cacheRead=${chunk.cacheReadTokens} cacheWrite=${chunk.cacheCreationTokens} " +
                                        "out=${chunk.outputTokens} think=${chunk.thinkingTokens} " +
                                        "search=${chunk.webSearchRequests} fetch=${chunk.webFetchRequests}",
                                )
                            }
                        }
                        is StreamChunk.ReadLink -> {
                            chunk.useJson?.let { raw ->
                                val id = runCatching { JSONObject(raw).optString("id") }.getOrDefault("")
                                if (id.isNotEmpty()) readLinkUses[id] = raw
                            }
                            chunk.resultJson?.let { raw ->
                                val id = runCatching { JSONObject(raw).optString("tool_use_id") }.getOrDefault("")
                                if (id.isNotEmpty()) readLinkResults[id] = raw
                            }
                        }
                        is StreamChunk.Failure -> {
                            failure = chunk.message
                            if (provider?.protocol == ProviderProtocol.MCLOUD && chunk.message.contains("会话不存在")) {
                                invalidateMCloudSession()
                                persist()
                            }
                        }
                    }
                }
            } catch (_: StopStreamException) {
                // 用户主动停止：保留已生成内容，下面照常收尾；状态记 INCOMPLETE
                stoppedByUser = true
            } finally {
                if (activeBackend === backend) activeBackend = null
            }
            // MCloud stop 会先关闭 Flow，不一定经过 StopStreamException。
            if (stopRequested) stoppedByUser = true

            val finalMessage = reducer.message()?.withThinkingElapsed(thinkingSecs)
                ?.let { if (citations.isEmpty()) it else it.copy(citations = citations) }
            if (failure != null || finalMessage == null) {
                state = state.copy(sending = false, streaming = null, error = failure ?: "没有收到有效响应")
                cancelProgressNotify()
                return@launch
            }

            val storedSearches = finalMessage.searches.map { search ->
                StoredSearch(
                    queries = search.queries,
                    status = search.status,
                    // M506：kind 落盘 —— 重开会话后深度搜索仍是「已搜索到 N 个网页」（官方 `TOOL_SEARCH.kind`）
                    kind = search.kind,
                    results = search.results.map { r ->
                        StoredSearchResult(
                            url = r.url,
                            title = r.title.orEmpty(),
                            snippet = r.snippet.orEmpty(),
                            siteName = r.siteName,
                            // M426：实时搜索的站点图标以前没落盘，重启/重开就没了底部的彩色小图标
                            siteIcon = r.siteIcon,
                        )
                    },
                )
            }
            val storedOpens = finalMessage.openedLinks.map { open ->
                StoredOpenLink(status = open.status, url = open.result?.url, title = open.result?.title)
            }
            // M424：正文引用不存盘的话，重开会话角标和来源编号就没了
            val storedCitations = finalMessage.citations.map { c ->
                com.ggchat.android.data.StoredCitation(
                    url = c.url,
                    title = c.title,
                    startIndex = c.startIndex,
                    endIndex = c.endIndex,
                )
            }
            val newVersion = com.ggchat.android.data.StoredVersion(
                text = finalMessage.answerText,
                thinking = finalMessage.thinkingText,
                elapsed = finalMessage.fragments.filterIsInstance<ThinkFragment>().firstOrNull()?.elapsedSecs,
                // M505：被输出上限截断 / 用户主动停止的回答记 INCOMPLETE —— 官方正是用这个状态
                // 判断能否「继续生成」（公开说明  的 canContinueReply）
                status = if (stoppedByUser || stopReason == "max_tokens") "INCOMPLETE" else finalMessage.status,
                searches = storedSearches,
                openedLinks = storedOpens,
                citations = storedCitations,
            )
            // M509：把 usage 存下来，并按官方价目表生成面板数据（官方是服务端整包下发，我们本地算）
            val storedUsage = usage?.let {
                com.ggchat.android.data.StoredUsage(
                    inputTokens = it.inputTokens,
                    cacheReadTokens = it.cacheReadTokens,
                    cacheCreationTokens = it.cacheCreationTokens,
                    outputTokens = it.outputTokens,
                    thinkingTokens = it.thinkingTokens,
                    webSearchRequests = it.webSearchRequests,
                    webFetchRequests = it.webFetchRequests,
                )
            }
            // 进度条分子 ≈ 截止本轮的累计输出 token（官方用它自己的 accumulated_token_usage）
            val cumOutput = current.messages.filter { it.role == "assistant" }
                .sumOf { it.usage?.outputTokens ?: 0L } + (usage?.outputTokens ?: 0L)
            val breakdown = usage?.let {
                // M515：第三方 Provider 的计价与官方价目表无关 → 只显示 token，不算钱
                if (provider != null) {
                    com.ggchat.android.core.model.UsageBreakdownFactory.buildTokensOnly(
                        usage = it,
                        cumulativeOutputTokens = cumOutput,
                    )
                } else {
                    com.ggchat.android.core.model.UsageBreakdownFactory.build(
                        usage = it,
                        model = model,
                        cumulativeOutputTokens = cumOutput,
                    )
                }
            }
            // M508：阅读链接按 tool_use_id 配对；没有 signature 的按官方规则不回传（也不落盘）
            val storedReadLinks = readLinkUses.mapNotNull { (id, use) ->
                val result = readLinkResults[id] ?: return@mapNotNull null
                val sig = runCatching { JSONObject(result).optString("signature") }.getOrDefault("")
                if (sig.isBlank()) return@mapNotNull null
                val content = runCatching { JSONObject(result).optJSONObject("content") }.getOrNull()
                val url = runCatching { content?.optString("url") }.getOrNull()?.takeIf { it.isNotBlank() }
                val title = runCatching {
                    content?.optJSONObject("content")?.optString("title")
                }.getOrNull()?.takeIf { it.isNotBlank() }
                com.ggchat.android.data.StoredReadLink(
                    url = url,
                    title = title,
                    signature = sig,
                    useJson = use,
                    resultJson = result,
                )
            }

            val target = regenerateTarget
            regenerateTarget = null
            current.messages += if (target != null) {
                // M427：重新生成 —— 旧回答作为第 1 版保留，新回答是第 2 版
                val prior = target.versions.ifEmpty {
                    listOf(
                        com.ggchat.android.data.StoredVersion(
                            text = target.text,
                            thinking = target.thinking,
                            elapsed = target.elapsed,
                            status = target.status,
                            searches = target.searches,
                            openedLinks = target.openedLinks,
                            citations = target.citations,
                        ),
                    )
                }
                val versions = prior + newVersion
                target.copy(
                    text = newVersion.text,
                    thinking = newVersion.thinking,
                    elapsed = newVersion.elapsed,
                    status = newVersion.status,
                    searches = newVersion.searches,
                    openedLinks = newVersion.openedLinks,
                    citations = newVersion.citations,
                    versions = versions,
                    versionIndex = versions.lastIndex,
                    // M508：阅读链接（含 signature）落盘，供下一轮原样回传
                    readLinks = storedReadLinks,
                    // M509：用量与明细（面板数据本地按官方价目表算好并冻结）
                    usage = storedUsage,
                    usageBreakdown = breakdown,
                )
            } else {
                StoredMessage(
                    role = "assistant",
                    text = newVersion.text,
                    thinking = newVersion.thinking,
                    elapsed = newVersion.elapsed,
                    status = newVersion.status,
                    insertedAt = System.currentTimeMillis(),
                    searches = newVersion.searches,
                    openedLinks = newVersion.openedLinks,
                    citations = newVersion.citations,
                    // M508：阅读链接（含 signature）落盘，供下一轮原样回传
                    readLinks = storedReadLinks,
                    // M509：用量与明细（面板数据本地按官方价目表算好并冻结）
                    usage = storedUsage,
                    usageBreakdown = breakdown,
                )
            }
            current.updatedAt = System.currentTimeMillis()

            history += ChatTurn("user", userText, imageDataUrls, fileIds)
            history += ChatTurn(
                "assistant",
                finalMessage.answerText,
                blocksJson = readLinkBlocksJson(storedReadLinks),
                // M539：这一轮检索/打开过的来源留一份，压缩摘要时用（不进主请求）
                sources = com.ggchat.android.data.CompactionInput.sourcesOf(
                    newVersion.searches,
                    newVersion.openedLinks,
                ),
            )

            // M439：收尾必须从存储重建（buildMessages），不能直接拼流式那条 ChatMessage ——
            // 流式对象没有 versionCount，导致「重新生成」后 < n/m > 版本切换器不显示（用户反馈的回归）
            state = state.copy(
                messages = buildMessages(),
                streaming = null,
                sending = false,
            )
            refreshSummaries()
            // M540：一轮收尾后上下文用量变了，刷新面板用的快照
            refreshContextStats()
            persist()
            // M680：通知收尾。用户按了停止 / 被输出上限截断 → 不算「回答完成」，只撤通知
            val notifyAnswer = finalMessage.answerText
            if (stoppedByUser || stopReason == "max_tokens") {
                cancelProgressNotify()
            } else {
                finishProgressNotify(notifyAnswer)
            }
            // M531：这一轮结束后检查上下文预算，必要时把早期对话压成摘要（失败就静默放弃）
            maybeCompactHistory()
        }
    }

    private fun ChatMessage.withThinkingElapsed(secs: Double?): ChatMessage {
        if (secs == null) return this
        return copy(
            fragments = fragments.map { f ->
                if (f is ThinkFragment && f.elapsedSecs == null) f.copy(elapsedSecs = secs) else f
            },
        )
    }

    // ---------- 内部 ----------

    /**
     * 从磁盘重读会话（通话页挂断后会把本次通话并进同一会话，回到聊天页要能看到）。
     *
     * 两个坑（M374 实测踩到）：
     * 1. `restore()` 只重建 history 与 state，**不会改 `current`**，而 `buildMessages()` 读的是 `current.messages`，
     *    所以必须先 `current = target`，否则界面还是旧内容（重启 App 才看到，因为 init 会按 updatedAt 选最新会话）；
     * 2. 从空会话发起的通话会**新建**一条会话，此时要主动切过去：取"最近更新"的那条，
     *    否则用户在通话里说的话要等重启才能看到。
     */
    fun refreshFromStore() {
        val latest = store.load()
        sessions.clear()
        sessions += latest
        if (latest.isEmpty()) {
            // M420：全删光了必须把内存里的旧会话一起清掉。以前这里直接 return，
            // 于是"删除所有历史对话"之后，下一次 persist() 又把旧列表写回磁盘（用户看到的"点了没反应"）。
            sessions.clear()
            current = StoredSession()
            restore(current)
            refreshSummaries()
            return
        }
        // M590：启动/回前台时，如果当前是一个**还没落盘的空会话**（新对话），不要跳回"最近更新的旧会话"。
        // 官方冷启动就是新对话；这里保持它，直到用户发出第一条消息（send() 会把它挂进 sessions 并落盘）。
        if (current.messages.isEmpty() && history.isEmpty() && latest.none { it.id == current.id }) {
            restore(current)
            refreshSummaries()
            return
        }
        val mine = state.currentSessionId?.let { id -> latest.firstOrNull { it.id == id } }
        val newest = latest.maxByOrNull { it.updatedAt } ?: return
        val target = if (mine == null || newest.updatedAt > mine.updatedAt) newest else mine
        current = target
        restore(target)
        refreshSummaries()
    }

    private fun restore(session: StoredSession) {
        history.clear()
        // M531：按官方 公开说明 的 isUsableReply 语义过滤历史 —— 失败/空的助手消息不进上下文，
        // 末尾没拿到回答的提问也丢掉（否则会和新提问连在一起发出去）。
        val entries = session.messages.map { m ->
            com.ggchat.android.data.HistoryEntry(
                role = m.role,
                text = m.text,
                status = m.status,
                hasBlocks = m.readLinks.isNotEmpty(),
                hasFiles = m.attachments.any { it.remoteId != null },
            )
        }
        for (index in com.ggchat.android.data.HistoryShape.filterIndices(entries)) {
            val message = session.messages[index]
            if (message.role == "user") {
                history += ChatTurn("user", message.text, emptyList(), message.attachments.mapNotNull { it.remoteId })
            } else {
                // M508：重开会话后，历史里的阅读链接也要原样回传（否则网页正文拼不回去）
                // M539：顺带把这一轮的来源带上，只给压缩摘要用
                history += ChatTurn(
                    "assistant",
                    message.text,
                    blocksJson = readLinkBlocksJson(message.readLinks),
                    sources = com.ggchat.android.data.CompactionInput.sourcesOf(
                        message.searches,
                        message.openedLinks,
                    ),
                )
            }
        }
        state = state.copy(
            messages = buildMessages(),
            compactionSummary = session.compaction?.summary?.takeIf { it.isNotBlank() },
            compactionCovered = session.compaction?.coveredCount ?: 0,
            compactionTrimmed = session.compaction?.trimmed ?: false,
            // M536：切会话时清掉上一次手动压缩留下的一次性说明
            compactionNote = null,
            mode = ChatMode.fromName(session.mode),
            thinking = session.thinking,
            search = session.search,
            mcloudActive = providers.active()?.protocol == ProviderProtocol.MCLOUD,
            currentSessionId = session.id,
            currentTitle = session.title,
            input = "",
            error = null,
        )
        // M540：切会话后刷新上下文用量快照（窗口 / 已用 / 预设历史条数）
        refreshContextStats()
    }

    private fun buildMessages(): List<ChatMessage> {
        val result = mutableListOf<ChatMessage>()
        var id = 0L
        for (stored in current.messages) {
            if (stored.role == "user") {
                result += ChatMessage(
                    messageId = id++,
                    parentId = null,
                    role = Role.USER,
                    status = "FINISHED",
                    thinkingEnabled = false,
                    searchEnabled = false,
                    searchTriggered = false,
                    accumulatedTokenUsage = 0,
                    conversationMode = null,
                    hasPendingFragment = false,
                    fragments = listOf(RequestFragment(0, null, stored.text)),
                    attachments = stored.attachments,
                )
            } else {
                // M427：有多个版本时以选中的那一版为准
                val picked = stored.versions.getOrNull(stored.versionIndex)
                val effective = if (picked == null) stored else stored.copy(
                    text = picked.text,
                    thinking = picked.thinking,
                    elapsed = picked.elapsed,
                    status = picked.status,
                    searches = picked.searches,
                    openedLinks = picked.openedLinks,
                    citations = picked.citations,
                )
                val fragments = mutableListOf<com.ggchat.android.core.model.Fragment>()
                if (effective.thinking.isNotBlank()) {
                    fragments += ThinkFragment(0, 1, effective.thinking, effective.elapsed, emptyList())
                }
                // M418：把落盘的搜索步骤/打开网页还原成运行时片段，MessageList 才会画「已搜索 N 个网页」
                for (search in effective.searches) {
                    fragments += com.ggchat.android.core.model.ToolSearchFragment(
                        id = 0,
                        stageId = 1,
                        status = search.status,
                        content = null,
                        queries = search.queries,
                        // M506：还原 kind，否则重开会话后深度搜索的文案会退回普通样式
                        kind = search.kind,
                        results = search.results.map { r ->
                            com.ggchat.android.core.model.SearchResult(
                                url = r.url,
                                title = r.title.takeIf { it.isNotBlank() },
                                snippet = r.snippet.takeIf { it.isNotBlank() },
                                siteName = r.siteName,
                                siteIcon = r.siteIcon,
                                publishedAt = null,
                            )
                        },
                    )
                }
                for (open in effective.openedLinks) {
                    val url = open.url
                    fragments += com.ggchat.android.core.model.ToolOpenFragment(
                        id = 0,
                        stageId = 1,
                        status = open.status,
                        result = url?.let {
                            com.ggchat.android.core.model.SearchResult(
                                url = it,
                                title = open.title,
                                snippet = null,
                                siteName = null,
                                siteIcon = null,
                                publishedAt = null,
                            )
                        },
                    )
                }
                fragments += ResponseFragment(0, 1, effective.text, emptyList())
                result += ChatMessage(
                    messageId = id++,
                    parentId = null,
                    role = Role.ASSISTANT,
                    status = effective.status,
                    thinkingEnabled = effective.thinking.isNotBlank(),
                    searchEnabled = false,
                    searchTriggered = false,
                    accumulatedTokenUsage = 0,
                    conversationMode = null,
                    hasPendingFragment = false,
                    fragments = fragments,
                    citations = effective.citations.map { c ->
                        com.ggchat.android.core.model.Citation(
                            url = c.url,
                            title = c.title,
                            startIndex = c.startIndex,
                            endIndex = c.endIndex,
                        )
                    },
                    versionCount = effective.versions.size,
                    versionIndex = effective.versionIndex,
                    // M509：这一轮的用量明细（有才显示底部「用量」按钮）
                    usageBreakdown = effective.usageBreakdown,
                )
            }
        }
        return result
    }

    private fun parseCitations(json: String): List<com.ggchat.android.core.model.Citation> = runCatching {
        kotlinx.serialization.json.Json.parseToJsonElement(json)
            .let { it as kotlinx.serialization.json.JsonArray }
            .mapNotNull { element ->
                val obj = element as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                val c = obj["url_citation"] as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                com.ggchat.android.core.model.Citation(
                    url = (c["url"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty(),
                    title = (c["title"] as? kotlinx.serialization.json.JsonPrimitive)?.content,
                    startIndex = (c["start_index"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull(),
                    endIndex = (c["end_index"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull(),
                )
            }
    }.getOrElse { emptyList() }

    /** M532：服务端返回的错误是否属于「上下文超长」。 */
    private fun looksLikeContextOverflow(message: String): Boolean {
        val m = message.lowercase()
        return m.contains("context") && (m.contains("length") || m.contains("too long") || m.contains("exceed")) ||
            m.contains("maximum context") || m.contains("too many tokens") || m.contains("input is too long")
    }

    // ---------------- M531：上下文压缩 ----------------

    private var compacting = false

    /** M531 调试：临时把上下文窗口改小，用来在真机上验证压缩链路（0 = 用默认 64k）。 */
    var compactWindowOverride: Int = 0

    /**
     * 压缩指令（参考 Chatbox 的 compaction prompt：只保留可继续对话所需的信息）。
     *
     * M539：**规则只在这里出现一次**。原先末尾那条 user 消息是「请按上述要求，把以上对话压缩成摘要。」，
     * 结果模型把这句指令本身当成待摘要内容写进了摘要（M536 实测：
     * 「用户请求将一段对话压缩为摘要…」）。现在末尾只留 [CompactionInput.META]，
     * 并在下面明确声明「最后一条 user 只是指令」，同时要求保留联网来源。
     */
    private val compactionSystem = """
        你是一个对话摘要器。下面给你一段多轮对话（user / assistant 交替，assistant 正文末尾可能附一行
        〔本轮检索/打开的来源：…〕）。把这段对话压缩成一段简洁摘要，供后续继续对话使用。
        要求：
        1. 保留：用户的目标与偏好、关键事实与设定、已经确认的决定、未完成的事项；
        2. 如果对话里有检索或打开过的网页，把对结论有用的来源（标题或网址）留在摘要里，不要丢；
        3. 不要编造任何未出现的信息，不要加入评价；
        4. 只输出摘要正文，不要寒暄、不要标题、不要解释，也不要复述或引用这些要求；
        5. 使用对话的主要语言，控制在 400 字以内。
        注意：消息列表**最后一条 user 消息只是"请求输出摘要"的指令**，它不属于对话内容，
        不要把它写进摘要，也不要因为它而改变摘要的对象。
    """.trimIndent()

    /**
     * 达到预算阈值时，把「压缩点之前」的早期轮次交给模型总结，结果落盘为该会话的 compaction。
     * 失败时：仅在硬阈值（80%）下才做"丢弃最早对话"的兜底，避免直接 400。
     *
     * M536：`force = true` 是「立即压缩」手动入口（用量面板），不看阈值也不看自动压缩开关，
     * 压到「最后一条 user 之前」（保留最近一问一答）；手动失败不丢历史，只提示。
     */
    private fun maybeCompactHistory(force: Boolean = false) {
        if (state.mcloudActive) {
            if (force) {
                state = state.copy(compactionNote = "MCloud 由服务端管理会话上下文，无需本地压缩")
                com.ggchat.android.ui.components.DsToast.show("MCloud 会话无需本地压缩")
            }
            return
        }
        if (compacting || state.sending) return
        // M532：设置里关掉自动压缩就不动（手动不受这个开关限制）
        if (!force && !settings.autoCompact) return
        val session = current
        val turns = history.toList()
        if (turns.size < 4) {
            if (force) {
                com.ggchat.android.ui.components.DsToast.show("对话还太短，无需压缩")
                state = state.copy(compactionNote = "对话还太短，无需压缩")
            }
            return
        }
        // M532：窗口来自设置（设置页可调），调试旋钮优先
        val window = compactWindowOverride.takeIf { it > 0 }
            ?: settings.contextWindowTokens
        val coveredRaw = (session.compaction?.coveredCount ?: 0).coerceIn(0, turns.size)
        // M540：只看**真正会发出去的量** —— 被摘要覆盖的前缀不再发送，摘要本身也算占用。
        // 旧实现按整段历史算 → 压缩完成后占用"降不下来"，之后每轮都会重新压一次（白花一次摘要请求）。
        val effectiveTokens = turns.drop(coveredRaw).map {
            com.ggchat.android.core.model.ContextBudget.estimateTokens(it.content) + 24
        }
        val summaryTokens = com.ggchat.android.core.model.ContextBudget.estimateTokens(session.compaction?.summary.orEmpty())
        // 实测用量只有在「晚于上次压缩」时，才是对当前请求形状有效的观察
        val lastUsage = current.messages.lastOrNull { it.usage != null }
        val lastUsageAt = lastUsage?.insertedAt ?: 0L
        val measured = if (lastUsage != null && lastUsageAt > (session.compaction?.createdAt ?: 0L)) {
            lastUsage.usage?.inputTokens?.toInt() ?: 0
        } else {
            0
        }
        val plan = com.ggchat.android.core.model.ContextBudget.plan(effectiveTokens, window, measured, summaryTokens)
        if (!force && !plan.needsCompaction) return
        val roles = turns.map { it.role }
        // M535：压缩边界必须落在 **user** 轮次上 —— coveredCount 既是摘要切片的起点，也是主请求丢弃的前缀长度，
        // 两端都必须以 user 开头。根因：`plan.keepFrom` 落在 assistant 上时，旧代码直接拿它当边界 →
        // 下一轮摘要请求变成 [latest_reminder, assistant, …]，服务端直接 400
        // `messages.0: a latest_reminder message must be immediately followed by a user message`
        //。旧数据里的 assistant 边界靠 firstUserIndex 往后对齐，
        // 丢掉的那条 orphan assistant 本来也没有可配对的提问（提问已在摘要里）。
        val start = com.ggchat.android.core.model.ContextBudget.firstUserIndex(roles, coveredRaw, turns.size)
        if (start < 0) {
            if (force) {
                com.ggchat.android.ui.components.DsToast.show("已是最新，无需压缩")
                state = state.copy(compactionNote = "已是最新，无需压缩")
            }
            return
        }
        // 手动：压到最后一个 user 之前（保留最近一问一答）；自动：预算算出的保留区起点
        // 注意 `plan.keepFrom` 是相对 `effectiveTokens` 的下标，要加回被覆盖的前缀才是绝对下标
        val target = if (plan.needsCompaction) coveredRaw + plan.keepFrom
        else com.ggchat.android.core.model.ContextBudget.manualBoundary(roles)
        val desired = target.coerceAtLeast(start + 1)
        val to = com.ggchat.android.core.model.ContextBudget.alignToUserBoundary(roles, desired, start)
        if (to <= start) {
            if (force) {
                com.ggchat.android.ui.components.DsToast.show("已是最新，无需压缩")
                state = state.copy(compactionNote = "已是最新，无需压缩")
            }
            return
        }
        val slice = turns.subList(start, to)
        if (slice.isEmpty()) return
        compacting = true
        state = state.copy(compactionRunning = true, compactionNote = null)
        viewModelScope.launch {
            try {
                var reason: String? = null
                var summary = runCatching { summarizeOnce(slice) }
                    .onFailure { reason = it.message ?: it.toString() }
                    .getOrNull()?.trim()
                if (summary.isNullOrBlank()) {
                    android.util.Log.w(
                        "dsgoog",
                        "compaction summarize failed #1 covered=$start to=$to roles=${slice.map { it.role }}: $reason",
                    )
                    // M535：失败重试一次（根因已修，这里兜住瞬时抖动：5xx / 超时 / 连接被掐）
                    kotlinx.coroutines.delay(800)
                    reason = null
                    summary = runCatching { summarizeOnce(slice) }
                        .onFailure { reason = it.message ?: it.toString() }
                        .getOrNull()?.trim()
                    android.util.Log.i(
                        "dsgoog",
                        "compaction summarize retry summaryLen=${summary?.length ?: -1}: $reason",
                    )
                }
                android.util.Log.i(
                    "dsgoog",
                    "compaction attempt: covered=$start to=$to summaryLen=${summary?.length ?: -1}",
                )
                if (summary.isNullOrBlank()) {
                    // 手动压缩失败**不动历史**（丢弃是不可逆的，只有自动兜底才做）
                    if (plan.hard && !force) {
                        session.compaction = StoredCompaction(
                            summary = session.compaction?.summary.orEmpty(),
                            coveredCount = to,
                            createdAt = System.currentTimeMillis(),
                            trimmed = true,
                        )
                        persist()
                        com.ggchat.android.ui.components.DsToast.show("上下文过长，已丢弃最早的对话")
                    } else if (force) {
                        com.ggchat.android.ui.components.DsToast.show("压缩失败，历史未改动")
                        state = state.copy(compactionNote = "压缩失败，历史未改动")
                    }
                    return@launch
                }
                val merged = buildString {
                    val old = session.compaction?.summary
                    if (!old.isNullOrBlank()) {
                        append(old)
                        append("\n\n")
                    }
                    append(summary)
                }
                session.compaction = StoredCompaction(
                    summary = merged,
                    coveredCount = to,
                    createdAt = System.currentTimeMillis(),
                    trimmed = false,
                )
                persist()
                state = state.copy(compactionSummary = merged, compactionCovered = to, compactionTrimmed = false)
                // M540：压缩后历史变短，用量快照要跟着变
                refreshContextStats()
                com.ggchat.android.ui.components.DsToast.show("早期对话已压缩为摘要")
            } finally {
                compacting = false
                state = state.copy(compactionRunning = false)
            }
        }
    }

    /** M536：用量面板里的「立即压缩」。 */
    fun compactNow() {
        maybeCompactHistory(force = true)
    }

    /**
     * M540：刷新「上下文用量」快照（面板里显示窗口 / 已用 / 预设历史条数）。
     *
     * 口径与压缩决策完全一致：`max(字符估算, 上一轮 usage.inputTokens)`，窗口取设置（调试旋钮优先）。
     * 在 切会话 / 一轮收尾 / 压缩完成 三处调用，保证打开面板时看到的是当前值。
     */
    private fun refreshContextStats() {
        val window = compactWindowOverride.takeIf { it > 0 } ?: settings.contextWindowTokens
        val measured = current.messages.lastOrNull { it.usage != null }?.usage?.inputTokens?.toInt() ?: 0
        // 面板显示的是**真正会发出去的量**：历史去掉已被摘要覆盖的前缀 + system 里的摘要本身
        val covered = (current.compaction?.coveredCount ?: 0).coerceIn(0, history.size)
        val estimate = history.drop(covered).sumOf {
            com.ggchat.android.core.model.ContextBudget.estimateTokens(it.content) + 24
        } + com.ggchat.android.core.model.ContextBudget.estimateTokens(current.compaction?.summary.orEmpty())
        state = state.copy(
            contextWindowTokens = window,
            contextUsedTokens = maxOf(estimate, measured),
            contextLimitMessages = currentPreset().contextMessages,
        )
    }

    /**
     * 用当前通道把若干轮对话压成摘要（不带思考、不带联网）。
     *
     * M535：**失败必须带上服务端原因**。原来只把 `StreamChunk.Content` 收下来，
     * 后端遇到 HTTP 4xx/5xx 是发 `StreamChunk.Failure`（不是抛异常），于是摘要"静默失败"、
     * 日志里只有 `summaryLen=0`，查不出原因。现在把 Failure 的 message 抛出去，
     * 调用方会连原始报错一起打 logcat（tag `dsgoog`）并重试一次。
     */
    private suspend fun summarizeOnce(turns: List<ChatTurn>): String {
        // M539：整形交给 CompactionInput（附来源 / 过滤空正文 / 必须以 user 开头）
        val shaped = com.ggchat.android.data.CompactionInput.render(turns)
        if (shaped.isEmpty()) return ""
        val provider = providers.active()
        val model = provider?.let { if (state.mode == ChatMode.EXPERT) it.expert else it.fast }
            ?: state.mode.model
        val backend = backendFor(provider)
        val request = ChatRequest(
            model = model,
            system = compactionSystem,
            temperature = 0.3f,
            maxTokens = 800,
            thinking = false,
            // M539：末尾只留一句 meta 指令（规则都在 system 里），避免指令被当成对话内容写进摘要
            messages = shaped + ChatTurn("user", com.ggchat.android.data.CompactionInput.META),
            search = false,
            wantTitle = false,
        )
        val sb = StringBuilder()
        var failure: String? = null
        backend.chat(request).collect { chunk ->
            when (chunk) {
                is StreamChunk.Content -> sb.append(chunk.text)
                is StreamChunk.Failure -> failure = chunk.message
                else -> Unit
            }
        }
        failure?.let { error(it) }
        return sb.toString()
    }

    private fun refreshSummaries() {
        state = state.copy(
            currentTitle = current.title,
            sessions = sessions
                .sortedWith(compareByDescending<StoredSession> { it.pinned }.thenByDescending { it.updatedAt })
                .map { SessionSummary(it.id, it.title, it.updatedAt, it.pinned) },
            currentSessionId = current.id,
        )
    }

    /**
     * M632：会话落盘改成**异步 + 合并**。
     *
     * 之前是 `store.save(sessions)` 直接在调用线程（基本都是主线程）上：
     * 序列化整张会话表 + 重写整个 `sessions.json`，而它被 23 处调用
     * （发消息、切思考/搜索/模式、改预设……）。会话越多，每次点击越卡，且随历史线性恶化。
     *
     * 现在：这里只把**最新快照**丢进 `CONFLATED` 通道（不阻塞调用方），
     * 由 IO 线程上的消费者等 300ms 合并连发修改后写一次。
     */
    private fun persist() {
        persistChannel.trySend(sessions.toList())
    }



    init {
        viewModelScope.launch(Dispatchers.IO) {
            for (first in persistChannel) {
                // 合并突发修改：等一小会儿，再取通道里最新的那份
                kotlinx.coroutines.delay(PERSIST_DEBOUNCE_MS)
                var latest = first
                while (true) {
                    val next = persistChannel.tryReceive().getOrNull() ?: break
                    latest = next
                }
                runCatching { store.save(latest) }
            }
        }
    }
}

package com.ggchat.android.ui.chat

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.rememberLottieComposition
import com.ggchat.android.R
import com.ggchat.android.core.model.Attachment
import com.ggchat.android.core.model.Role
import com.ggchat.android.data.SettingsStore
import com.ggchat.android.ui.chat.voice.VoiceInputSpec
import com.ggchat.android.ui.chat.voice.VoiceMaskView
import com.ggchat.android.ui.theme.DsSize
import com.ggchat.android.ui.theme.LocalDsColors
import com.ggchat.android.ui.theme.LocalDsType
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.round

/**
 * 聊天页骨架：顶栏 + 内容（首页空态 / 消息列表）+ 输入区 + 免责。
 *
 * 页面底色 #FFFFFF / #0F0F0F（截图实测），不是 ColorScheme.background(#F9F9FF)。
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(vm: ChatViewModel = viewModel()) {
    val state = vm.state
    val colors = LocalDsColors.current
    val context = LocalContext.current
    val settings = remember { SettingsStore(context) }
    var autoTts by remember { mutableStateOf(settings.readAloudAuto) }
    // M287：官方抽屉 = AnchoredDraggable + 自定义 decay（P2B ）。M3 `DrawerState` 不暴露
    // decay spec / 起手带，所以直接用 foundation 的 state；宽度按官方公式 min(326dp, 屏宽×0.8)。
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val density = LocalDensity.current
    // M296：官方宽度按像素算 —— 288dp × 3.0 = 864px。我们全局密度是 2.75（11/12），
    // 直接写 288dp 只会渲染成 792px（窄了 72px），所以这里显式换算到 px 再转 dp。
    val screenWidthPx = remember(configuration.screenWidthDp) {
        configuration.screenWidthDp * (context.resources.displayMetrics.density)
    }
    val drawerWidth = remember(screenWidthPx, density) {
        val px = minOf(with(density) { 326.dp.toPx() }, screenWidthPx * 0.8f)
        with(density) { px.toDp() }
    }
    val drawerWidthPx = with(density) { drawerWidth.toPx() }
    // M287: state 用 foundation 的 AnchoredDraggable（实验 API）
    @OptIn(ExperimentalFoundationApi::class)
    val drawerState = remember(drawerWidthPx) {
        AnchoredDraggableState<DsDrawerValue>(
            initialValue = DsDrawerValue.Closed,
            // 官方真值：pos = distance * 0.5f，两个方向对称
            positionalThreshold = { distance -> distance * 0.5f },
            // M537：官方  的 326.0f 是 **dp**（`hm3.w()` case 1 → `Density.toPx(326f)`，@3.0 = 978px/s）。
            // M482 曾按 px/s 原值解释（326f），本次同机二分实测推翻了它：
            //   官方：350px 拖动 ~700px/s 不开、~1000px/s 开 → 阈值在 700..1000 之间，978 命中；
            //   旧版 clone（326f）：~500px/s 仍会开、~350px/s 才不开 → 明显过于灵敏（用户体感「容易翻/回弹」）。
            velocityThreshold = { with(density) { 326.dp.toPx() } },
            snapAnimationSpec = spring(dampingRatio = 0.9f, stiffness = 400f),
            // 拖拽甩出：ExponentialDecay(20f, 0.1f)（P2B ，不是默认 1.0）
            decayAnimationSpec = exponentialDecay(frictionMultiplier = 20f, absVelocityThreshold = 0.1f),
        )
    }
    LaunchedEffect(drawerWidthPx) {
        drawerState.updateAnchors(
            DraggableAnchors {
                DsDrawerValue.Closed at 0f
                DsDrawerValue.Open at drawerWidthPx
            },
        )
    }
    val drawerProgress: () -> Float = {
        val o = drawerState.offset
        if (o.isNaN()) 0f else (o / drawerWidthPx).coerceIn(0f, 1f)
    }
    val drawerSpring = spring<Float>(dampingRatio = 0.9f, stiffness = 1500f)
    val scope = rememberCoroutineScope()
    // M320：录音/识别中被切后台（含来电）→ 中断 + 「语音输入中断，请重试」（官方  中断分支）
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> vm.interruptVoiceInput()
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> vm.refreshFromStore()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val clipboard = LocalClipboardManager.current
    var searchOpen by remember { mutableStateOf(false) }
    // M443：从抽屉点搜索时，要先关抽屉再开搜索页——否则「抽屉关闭」的副作用会把 searchOpen 立刻重置成 false
    var pendingSearch by remember { mutableStateOf(false) }

    // M320：官方首次按下「按住说话」且未授权时，顶部弹一张「麦克风权限说明」卡片，
    // 同时拉起系统权限弹窗。
    var permissionCard by remember { mutableStateOf(false) }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionCard = false
        // 官方在弹窗关闭后不再额外提示（取证：拒绝后直接回到语音态，没有 toast）。
        // 授权成功也不自动开录——这次按压已经被系统弹窗打断，等用户重新按住。
        if (granted) Unit
    }

    // M680：通知栏「实时对话进度」的权限（Android 13+ 是运行时权限）。
    // 只问一次：首次发送时弹；拒绝后不再骚扰，设置 → 个性化 里可以再打开（或去系统设置）。
    var notifyAsked by remember { mutableStateOf(settings.notifyPermissionAsked) }
    val notifyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        settings.notifyPermissionAsked = true
        notifyAsked = true
        if (!granted) {
            com.ggchat.android.ui.components.DsToast.show("没有通知权限，进度通知不会显示")
        }
    }
    LaunchedEffect(state.sending) {
        if (!state.sending) return@LaunchedEffect
        if (notifyAsked || !settings.chatProgressNotify) return@LaunchedEffect
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return@LaunchedEffect
        // 先记账再申请：即使用户把弹窗划掉，也不会在下一轮又弹一次
        notifyAsked = true
        settings.notifyPermissionAsked = true
        notifyPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    // M431 调试：`adb shell am start -n com.ggchat.android/.MainActivity --es send_image <path>` 直接发一张图
    // M527：当天首次打开 → 时段问候；之后（含点「+」新建）→「欢迎回来」。与官方 2.10 实测一致。
    val firstLaunchToday = remember {
        val store = com.ggchat.android.data.SettingsStore(context)
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val isFirst = store.lastGreetingDate != today
        if (isFirst) store.lastGreetingDate = today
        isFirst
    }

    // M526：预设快速切换面板
    var showPresetPicker by remember { mutableStateOf(false) }
    var presetTargetId by remember { mutableStateOf<String?>(null) }
    var showCompactionSummary by remember { mutableStateOf(false) }

    // M672：聊天页背景是否全屏（隐藏状态栏）
    val bgStoreForLayout = remember { com.ggchat.android.data.ChatBackgroundStore(context) }
    val immersive = bgStoreForLayout.immersive
    val statusBarHeightDp = remember {
        val res = context.resources
        val id = res.getIdentifier("status_bar_height", "dimen", "android")
        if (id > 0) res.getDimensionPixelSize(id) / res.displayMetrics.density else 24f
    }


    // M526：预设快速切换（只影响本会话，不动全局）
    // M532：上下文压缩摘要
    if (showCompactionSummary) {
        val summary = state.compactionSummary
        if (summary == null) {
            showCompactionSummary = false
        } else {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { showCompactionSummary = false },
                title = { Text("上下文摘要") },
                text = {
                    androidx.compose.foundation.layout.Column(
                        Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            if (state.compactionTrimmed) {
                                "早期 ${state.compactionCovered} 条消息在压缩失败后已被直接丢弃（下面仍是上一次的摘要）。"
                            } else {
                                "早期 ${state.compactionCovered} 条消息已压缩成下面这段，之后每次请求都会带上它。"
                            },
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(summary, fontSize = 13.sp, lineHeight = 20.sp)
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showCompactionSummary = false }) { Text("关闭") }
                },
            )
        }
    }
    if (showPresetPicker) {
        val choices = vm.presetChoices()
        val currentId = vm.currentPresetId()
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showPresetPicker = false },
            title = { androidx.compose.material3.Text("本会话的预设") },
            text = {
                Column {
                    androidx.compose.material3.Text(
                        "只影响这个会话；想改默认就去设置里改。",
                        fontSize = 12.sp,
                        color = LocalDsColors.current.textSecondary,
                    )
                    Spacer(Modifier.height(8.dp))
                    choices.forEach { p ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable {
                                    val tid = presetTargetId
                                    if (tid != null) vm.bindPreset(tid, p.id) else vm.bindSessionPreset(p.id)
                                    showPresetPicker = false
                                }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.Text(
                                p.name,
                                fontSize = 14.sp,
                                color = LocalDsColors.current.textPrimary,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                            )
                            if (p.id == currentId) {
                                androidx.compose.material3.Text("●", fontSize = 12.sp, color = LocalDsColors.current.textSecondary)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { showPresetPicker = false }) {
                    androidx.compose.material3.Text("关闭")
                }
            },
        )
    }

    LaunchedEffect(Unit) {
        val extra = (context as? android.app.Activity)?.intent?.getStringExtra("send_image") ?: (context as? android.app.Activity)?.intent?.getStringExtra("send_file")
        if (extra != null) vm.debugSendImage(extra)

        // M495 调试：`--es send_prompt <text> [--ez send_search true] [--ez new_chat true]`
        val activity = context as? android.app.Activity
        // M531 调试：`--ei compact_window 100` 把上下文窗口调小以验证压缩
        activity?.intent?.getIntExtra("compact_window", 0)?.takeIf { it > 0 }?.let { vm.compactWindowOverride = it }
        val prompt = activity?.intent?.getStringExtra("send_prompt")
        if (prompt != null) {
            // 顺序要紧：newChat() 会用新会话里的开关覆盖当前状态 → 先建会话，再设开关
            if (activity.intent?.getBooleanExtra("new_chat", false) == true) vm.newChat()
                // M615：调试自动发送（仅 debug）：--es debug_prompt "..."
                if (com.ggchat.android.BuildConfig.DEBUG) {
                    activity.intent?.getStringExtra("debug_prompt")?.takeIf { it.isNotBlank() }?.let { p ->
                        activity.intent.removeExtra("debug_prompt")
                        vm.debugSendText(p)
                    }
                }
            if (activity.intent?.getBooleanExtra("send_search", false) == true) vm.setSearch(true)
            // M508 调试：`--es search_mode off` 强制关掉联网（用来走 read_link 而不是深度搜索）
            when (activity.intent?.getStringExtra("search_mode")) {
                "on" -> vm.setSearch(true)
                "off" -> vm.setSearch(false)
            }
            vm.sendPrompt(prompt)
        }
    }

    LaunchedEffect(state.drawerOpen) {
        val target = if (state.drawerOpen) DsDrawerValue.Open else DsDrawerValue.Closed
        drawerState.animateTo(target)
    }
    LaunchedEffect(drawerState.currentValue) {
        if (drawerState.currentValue == DsDrawerValue.Open) {
            if (!state.drawerOpen) vm.setDrawerOpen(true)
        } else {
            if (state.drawerOpen) vm.setDrawerOpen(false)
            if (pendingSearch) {
                pendingSearch = false
                searchOpen = true
            } else {
                searchOpen = false
            }
        }
    }
    // 自动朗读：只在消息数增长且最新一条是已完成的回答时朗读
    var readBaseline by remember { mutableStateOf(state.messages.size) }
    LaunchedEffect(state.messages.size, autoTts) {
        val size = state.messages.size
        if (autoTts && size > readBaseline) {
            state.messages.lastOrNull()?.answerText?.takeIf { it.isNotBlank() }?.let(vm::readAloud)
        }
        readBaseline = size
    }

    // M285：键盘可见性。官方键盘弹起时**不显示**底部免责行（实测：官方键盘态卡片底距键盘顶 31px、
    // 卡片下方没有「回答由 AI 生成」；我们原来把免责行放在 imePadding 里，会跟着输入栏一起被抬起来）。
    val imeVisible = WindowInsets.ime
        .getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0

    // 多选分享模式（官方：点助手「分享」进入整屏多选，证据 re/share-sheet-evidence.md）
    var shareMode by remember { mutableStateOf(false) }
    var shareSelected by remember { mutableStateOf<Set<Int>>(emptySet()) }

    // 附件面板（官方：输入栏「+」展开 拍照/相册/文件，证据 re/r57_attach3.png）
    var attachOpen by remember { mutableStateOf(false) }
    // M449：图片行在根坐标里的矩形，用来把手势从抽屉手里"划出去"
    var attachRowRect by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    // M435：一开始流式（消息已发出）就收起附件面板，和官方发完即收一致
    LaunchedEffect(state.sending) {
        if (state.sending) attachOpen = false
    }
    LaunchedEffect(state.mcloudActive) {
        if (state.mcloudActive) attachOpen = false
    }
    // M317：手指窗口坐标 → shader touch（ idx10/11）+ 取消线判定（M318）
    var recordTouch by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    // M317：录音已持续时长（倒计时用，官方  RecordingLabel 的 remaining 由
    // `startTime + maxDuration - now` 算；这里从浮层出现的时刻起算）
    var recordElapsed by remember { mutableStateOf(0L) }
    // M318：取消线 = 窗口底部 200dp（官方实测 y=1850 @1080×2400）；手指在线上方 → 松手取消
    val windowHeightPx = androidx.compose.ui.platform.LocalView.current.height.toFloat()
    val cancelLineY = VoiceInputSpec.cancelLineY(windowHeightPx, density.density)
    androidx.compose.runtime.LaunchedEffect(state.recording) {
        if (!state.recording) {
            recordElapsed = 0L
            return@LaunchedEffect
        }
        val start = android.os.SystemClock.elapsedRealtime()
        while (true) {
            recordElapsed = android.os.SystemClock.elapsedRealtime() - start
            kotlinx.coroutines.delay(100)
        }
    }

    // 会话搜索页（官方：点抽屉搜索框进入抽屉内搜索态）
    // M216：从搜索结果进入会话时的定位信息（官方会滚到命中处）
    var searchTarget by remember { mutableStateOf<SearchTarget?>(null) }

    // 分享图片预览（官方：生成后先预览，再选择分享/保存）
    var shareImageFile by remember { mutableStateOf<java.io.File?>(null) }

    // 官方：「修改输入」态按返回键先退出编辑态（消息与草稿都保留），不退出会话/页面。
    // 依据  （官方点气泡 = 进编辑态、✕ 退出后消息仍在）。
    androidx.activity.compose.BackHandler(enabled = state.editingIndex != null) { vm.cancelEdit() }

    DsDrawerHost(
        state = drawerState,
        drawerWidth = drawerWidth,
        gesturesEnabled = !state.recording,
        // M449：只有图片行那一条不归抽屉（其余区域照常右滑开侧边栏）
        gestureExclusion = attachRowRect,
        // 官方是推入式：主内容跟着抽屉一起向右移，不是半透明覆盖
        drawerContent = {
            Box(
                modifier = Modifier
                    .width(drawerWidth)
                    .fillMaxHeight()
                    .drawWithContent {
                        drawContent()
                        val p = drawerProgress()
                        // M481/M538：面板右缘只有**一层**渐变带（Fill，alpha = p × 0.06，约 36dp 宽）。
                        // 实测文档说还有一层 `1px Stroke alpha = p×0.7`，但实测官方全开画面在边缘
                        // 一路是 238→255（没有更暗的像素列）—— 我们照文档加了那条线后实测 x=863 出现
                        // 灰度 72，与官方差 183 级，**明显错**，所以按实测只画 Fill。
                        if (p > 0f) {
                            val bandW = 36.dp.toPx()
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    0f to Color.Transparent,
                                    1f to Color.Black.copy(alpha = p * 0.06f),
                                    startX = size.width - bandW,
                                    endX = size.width,
                                ),
                                topLeft = Offset(size.width - bandW, 0f),
                                size = Size(bandW, size.height),
                            )
                        }
                    },
            ) {
                // M442：官方搜索是**整页**（不是抽屉内的半屏）；抽屉里只保留会话列表，
                // 点搜索框直接打开满屏搜索页（见下面的 searchOpen 覆盖层）。
                SessionDrawer(
                    state = state,
                    onOpen = vm::openSession,
                    onRename = vm::renameSession,
                    onDelete = vm::deleteSession,
                    onPin = vm::togglePin,
                    onOpenSettings = {
                        context.startActivity(
                            android.content.Intent(context, com.ggchat.android.ui.settings.SettingsActivity::class.java),
                        )
                    },
                    onPickPresetFor = { id -> presetTargetId = id; showPresetPicker = true },
                    onOpenSearch = {
                        pendingSearch = true
                        vm.setDrawerOpen(false)
                        scope.launch { drawerState.animateTo(DsDrawerValue.Closed) }
                    },
                )
            }
        },
    ) {
        // M317：录音浮层与窗口同尺寸（官方 shader resolution = 1080×2400，wash 顶 0.605×H ≈ y1452），
        // 所以外面再套一层满窗口 Box；浮层画在整个 Column 之上，不用 Popup。
        Box(modifier = Modifier.fillMaxSize()) {
            // M669：整页背景（含顶栏与输入栏区域）—— 输入框卡片浮在上面
            Box(Modifier.fillMaxSize().background(colors.pageBg))
            ChatBackgroundLayer()
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (immersive) Modifier.padding(top = statusBarHeightDp.dp) else Modifier.statusBarsPadding(),
                )
                // M286：官方底部这块不是按「导航栏 inset」留白，而是固定 12dp（附件面板底距窗口 12dp 的
                // 旧实测也是这个值）；原来套 navigationBarsPadding(48px) 会把免责行挤成 36px 高、文字被裁。
                .imePadding()
                .padding(bottom = if (imeVisible) 0.dp else 12.dp)
                .pointerInput(drawerState.currentValue) {
                    // 官方：抽屉打开后点右侧内容区任意位置关闭；用 Initial 抢在 FAB/列表之前
                    if (drawerState.currentValue != DsDrawerValue.Open) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(
                            requireUnconsumed = false,
                            pass = PointerEventPass.Initial,
                        )
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val up = event.changes.firstOrNull {
                                it.id == down.id && it.changedToUp()
                            }
                            if (up != null) {
                                down.consume()
                                up.consume()
                                scope.launch {
                                    drawerState.animateTo(DsDrawerValue.Closed)
                                    vm.setDrawerOpen(false)
                                }
                                break
                            }
                            if (event.changes.any { it.isConsumed }) break
                        }
                    }
                }
        ) {
            if (shareMode) {
                // 官方多选态顶栏只有「○ 全选」——**没有取消按钮**（退出靠底部面板的 ✕，实测 re/r55_s1.xml）
                val allSelected = state.messages.isNotEmpty() && shareSelected.size == state.messages.size
                Row(
                    // M167：官方「全选」复选框 x61、行中心 y173（clone 66 / 163）
                    modifier = Modifier.fillMaxWidth().height(DsSize.settingsTopBarHeight).padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .padding(start = 22.dp, end = 9.dp)
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(if (allSelected) colors.brand else Color.Transparent)
                            .border(1.5.dp, if (allSelected) colors.brand else colors.checkBorder, CircleShape)
                            .clickable {
                                shareSelected = if (allSelected) emptySet() else state.messages.indices.toSet()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (allSelected) Text("✓", fontSize = 12.sp, color = Color.White)
                    }
                    Text(
                        text = "全选",
                        fontSize = 16.sp,
                        color = colors.textPrimary,
                        modifier = Modifier.clickable {
                            shareSelected = if (allSelected) emptySet() else state.messages.indices.toSet()
                        },
                    )
                }
            } else {
                ChatTopBar(
                    title = state.currentTitle,
                    autoTts = autoTts,
                    speaking = state.speaking,
                    speechPlaying = state.speechPlaying,
                    onMenu = { vm.setDrawerOpen(true) },
                    // 官方：点顶栏「打电话」进入语音通话页（re/orig_call.png）
                    onCall = {
                        context.startActivity(
                            android.content.Intent(context, com.ggchat.android.ui.call.CallActivity::class.java)
                                .putExtra(com.ggchat.android.ui.call.CallActivity.EXTRA_TITLE, state.currentTitle)
                                .putExtra(com.ggchat.android.ui.call.CallActivity.EXTRA_SESSION_ID, state.currentSessionId),
                        )
                    },
                    onToggleAutoTts = {
                        // M587：官方**朗读中再点这个按钮会直接停掉当前朗读**；
                        // 我们原来只切开关、不动播放 → 出现"提示已关闭但还在念"。
                        if (state.speaking || state.speechPlaying) vm.stopSpeaking()
                        autoTts = !autoTts
                        settings.readAloudAuto = autoTts
                        // 官方：切换自动朗读会弹 toast「已开启/已关闭自动朗读」（M116 取证）
                        com.ggchat.android.ui.components.DsToast.show(
                            if (autoTts) "已开启自动朗读" else "已关闭自动朗读",
                        )
                    },
                    onNewChat = vm::newChat,
                )
            }

            // M682：进 App 后**静默**查一次更新（24 小时节流、失败不提示、只有真的更新才露横幅）。
            // 以前只有「设置 → 关于 → 检查更新」手动触发（M675），用户根本不知道有新版本。
            var pendingUpdate by remember { mutableStateOf<com.ggchat.android.data.UpdateChecker.Info?>(null) }
            var updateSheetOpen by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                if (!settings.autoCheckUpdate) return@LaunchedEffect
                val now = System.currentTimeMillis()
                if (now - settings.lastUpdateCheckAt < 24L * 60 * 60 * 1000) return@LaunchedEffect
                // 先记时间再请求：失败了也算查过，不会每次切回前台都重试
                settings.lastUpdateCheckAt = now
                com.ggchat.android.data.UpdateChecker.fetchBest().onSuccess { info ->
                    val newer = com.ggchat.android.data.UpdateChecker.isNewer(
                        com.ggchat.android.BuildConfig.VERSION_CODE,
                        info,
                    )
                    if (newer && info.versionCode != settings.skippedUpdateCode) pendingUpdate = info
                }
            }
            pendingUpdate?.let { info ->
                UpdateBanner(
                    text = "发现新版本 ${info.versionName}",
                    onOpen = { updateSheetOpen = true },
                    onSkip = {
                        // 「跳过此版本」：同一个 versionCode 不再提，下个版本照常提示
                        settings.skippedUpdateCode = info.versionCode
                        pendingUpdate = null
                    },
                )
            }
            if (updateSheetOpen) {
                // 把横幅里已经拿到的版本信息带过去，别再打一次网络
                com.ggchat.android.ui.settings.UpdateSheet(
                    onDismiss = { updateSheetOpen = false },
                    known = pendingUpdate,
                )
            }

            // 官方「修改输入」态：会话整体变淡（消息不删）
            Box(modifier = Modifier.weight(1f).alpha(if (state.editingIndex != null) 0.35f else 1f)) {
                val messageListState = androidx.compose.foundation.lazy.rememberLazyListState()
    // 不依赖 ON_RESUME：实测那条路径会被 ViewModel 内存里的旧列表顶掉（见 SessionStoreBus 注释）。
    val storeVersion = com.ggchat.android.data.SessionStoreBus.version
    LaunchedEffect(storeVersion) {
        if (storeVersion > 0) {
            vm.refreshFromStore()
            if (vm.state.messages.isNotEmpty()) {
                messageListState.scrollToItem(vm.state.messages.lastIndex)
            }
        }
    }
    // 从通话页回来（refreshFromStore）后滚到最新一条，通话内容就在末尾
    LaunchedEffect(state.refreshToken) {
        if (state.refreshToken > 0 && state.messages.isNotEmpty()) {
            messageListState.scrollToItem(state.messages.lastIndex)
        }
    }
                val density = androidx.compose.ui.platform.LocalDensity.current
                // M216：从搜索结果进来时，滚到命中消息（官方行为）；M461：官方**没有** ‹n/m› 导航条，已移除
                val activeMatchIndex = searchTarget?.let { t ->
                    t.matchIndices.firstOrNull() ?: t.messageIndex
                }
                // M224：定位时用"上一条只露末尾"的方式保留上文
                androidx.compose.runtime.LaunchedEffect(searchTarget, state.messages.size) {
                    val target = searchTarget ?: return@LaunchedEffect
                    if (state.messages.isEmpty()) return@LaunchedEffect
                    val index = (activeMatchIndex ?: target.messageIndex)
                        .coerceIn(0, state.messages.lastIndex)
                    val gapPx = with(density) { 23.dp.toPx() }
                    if (index > 0) {
                        messageListState.scrollToItem(index - 1)
                        val prev = messageListState.layoutInfo.visibleItemsInfo
                            .firstOrNull { it.index == index - 1 }
                        if (prev != null) {
                            messageListState.scrollToItem(
                                index - 1,
                                scrollOffset = (prev.size - gapPx).toInt().coerceAtLeast(0),
                            )
                        }
                    } else {
                        messageListState.scrollToItem(index)
                    }
                }
                if (state.messages.isEmpty() && state.streaming == null) {
                    // M527：官方空态有两种文案 —— 当天首次打开是「<时段>好，我能帮什么忙吗？」，之后（含点+）是「欢迎回来，想从哪里开始？」
            HomeEmptyState(
                mode = state.mode,
                onSelect = vm::selectMode,
                firstLaunchToday = firstLaunchToday,
                // M663：新手提示 —— 只在"没用过 + 当前会话为空"时出现，点一次或发过消息就永不再显示
            )
                } else {
                    Box(Modifier.fillMaxSize()) {
                        MessageList(
                        state = state,
                        streamingText = { vm.streamingText },   // M622：局部 state，只有流式气泡读
                        onRegenerate = vm::regenerate,
                        onCopy = { message -> clipboard.setText(AnnotatedString(vm.copyTextOf(message))) },
                        onReadAloud = vm::readAloud,
                        onStopSpeak = vm::stopSpeaking,
                        onEditUser = vm::editFrom,
                        onEditAnswer = vm::editAnswer,
                        onSwitchVersion = vm::switchVersion,
                        // M505：继续生成（最后一条被截断/被停止的回答才有按钮）
                        onContinue = vm::continueReply,
                        canContinue = vm.canContinue(),
                        shareMode = shareMode,
                        selected = shareSelected,
                        onToggleSelect = { idx ->
                            shareSelected = if (idx in shareSelected) shareSelected - idx else shareSelected + idx
                        },
                        onShare = { idx ->
                            shareMode = true
                            shareSelected = setOf(idx)
                        },
                        listState = messageListState,
                        searchHighlightIndex = activeMatchIndex,
                        // M536：上下文压缩不再占列表顶部（原来那条永久横条已去掉），
                        // 状态与「立即压缩」入口收进「本轮消耗额度」面板
                        compaction = UsageCompaction(
                            summary = state.compactionSummary,
                            covered = state.compactionCovered,
                            trimmed = state.compactionTrimmed,
                            running = state.compactionRunning,
                            note = state.compactionNote,
                            // M540：窗口 / 已用 / 预设历史条数（口径说明在面板里那行小字）
                            windowTokens = state.contextWindowTokens,
                            usedTokens = state.contextUsedTokens,
                            limitMessages = state.contextLimitMessages,
                            // M545：高级模式才显示「查看摘要 / 立即压缩」；用量行始终显示
                            advanced = settings.advancedMode,
                        ),
                        onCompactNow = vm::compactNow,
                        onShowCompactionSummary = { showCompactionSummary = true },
                    )
                    }
                    // M126：官方「回到底部」浮钮（desc=转至底部，34dp 圆钮，深色实测 #292929/#3C3C3D）
                    val canScroll by remember {
                        derivedStateOf { messageListState.canScrollForward }
                    }
                    if (canScroll) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 22.dp, bottom = 24.dp)
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(colors.scrollBtnBg)
                                .border(1.dp, colors.scrollBtnBorder, CircleShape)
                                .clickable {
                                    val target = state.messages.size +
                                        if (state.streaming != null) 1 else 0
                                    scope.launch {
                                        messageListState.animateScrollToItem(target.coerceAtLeast(0))
                                    }
                                }
                                .semantics { contentDescription = "转至底部" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                painter = painterResource(R.drawable.ic_chevron_down_outline_20),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                colorFilter = ColorFilter.tint(colors.textPrimary),
                            )
                        }
                    }
                }
            }

            state.error?.let { error ->
                Surface(
                    color = colors.chipSelectedBg,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .clickable(onClick = vm::dismissError),
                ) {
                    Text(
                        text = "$error（点击关闭）",
                        fontSize = 12.sp,
                        color = colors.brand,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            if (shareMode) {
                ShareSelectionBar(
                    selectedCount = shareSelected.size,
                    onClose = {
                        shareMode = false
                        shareSelected = emptySet()
                    },
                    onGenerateImage = {
                        val picked = shareSelected.sorted().mapNotNull { state.messages.getOrNull(it) }
                        val blocks = mutableListOf<ShareImage.Block>()
                        var i = 0
                        while (i < picked.size) {
                            val m = picked[i]
                            if (m.role == Role.USER) {
                                val q = m.fragments
                                    .filterIsInstance<com.ggchat.android.core.model.RequestFragment>()
                                    .joinToString("") { it.content }
                                val next = picked.getOrNull(i + 1)
                                if (next != null && next.role == Role.ASSISTANT) {
                                    val think = next.fragments
                                        .filterIsInstance<com.ggchat.android.core.model.ThinkFragment>()
                                        .firstOrNull()
                                    val thinkLabel = think?.elapsedSecs
                                        ?.let { "已思考（用时 ${"%.0f".format(it)} 秒）" }
                                    blocks += ShareImage.Block(q, next.answerText, thinkLabel)
                                    i += 2
                                } else {
                                    blocks += ShareImage.Block(q, "")
                                    i += 1
                                }
                            } else {
                                blocks += ShareImage.Block("", m.answerText)
                                i += 1
                            }
                        }
                        runCatching {
                            val file = ShareImage.render(context, state.currentTitle, blocks)
                            // 官方：先弹预览层（分享 / 保存图片），不直接拉起系统分享
                            shareImageFile = file
                        }.onFailure {
                            com.ggchat.android.ui.components.DsToast.show("生成图片失败：${it.message}")
                        }
                    },
                    onCopyLink = {
                        val text = shareSelected.sorted().joinToString("\n\n") { idx ->
                            val m = state.messages.getOrNull(idx)
                            if (m?.role == Role.USER) m.fragments.filterIsInstance<com.ggchat.android.core.model.RequestFragment>().joinToString("") { it.content } else m?.answerText.orEmpty()
                        }
                        clipboard.setText(AnnotatedString(text))
                        // 官方：点「复制链接」后 toast「分享链接已复制」并**退出多选**回到对话
                        // （官方复制的是服务端生成的 chat.deepseek.com/share/… 链接；clone 无服务端分享服务，复制的是所选对话正文）
                        com.ggchat.android.ui.components.DsToast.show("已复制对话内容")
                        shareMode = false
                        shareSelected = emptySet()
                    },
                    onWeChat = {
                        val text = shareSelected.sorted().joinToString("\n\n") { idx ->
                            val m = state.messages.getOrNull(idx)
                            if (m?.role == Role.USER) m.fragments.filterIsInstance<com.ggchat.android.core.model.RequestFragment>().joinToString("") { it.content } else m?.answerText.orEmpty()
                        }
                        // 官方走微信 SDK（需 AppID + 签名，clone 无法接入）；这里直接投递给微信的 ACTION_SEND
                        val wechat = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(android.content.Intent.EXTRA_TEXT, text)
                            setPackage("com.tencent.mm")
                        }
                        runCatching { context.startActivity(wechat) }.onFailure {
                            com.ggchat.android.ui.components.DsToast.show("未安装微信")
                        }
                    },
                    onMore = {
                        val text = shareSelected.sorted().joinToString("\n\n") { idx ->
                            val m = state.messages.getOrNull(idx)
                            if (m?.role == Role.USER) m.fragments.filterIsInstance<com.ggchat.android.core.model.RequestFragment>().joinToString("") { it.content } else m?.answerText.orEmpty()
                        }
                        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(android.content.Intent.EXTRA_TEXT, text)
                        }
                        context.startActivity(android.content.Intent.createChooser(intent, "分享"))
                    },
                )
            } else {
            // M303：录音时整条输入栏隐形（官方是整块被 wash 替换；alpha=0 仍保留手势宿主）
            // M320：识别中（transcribing）浮层仍在，输入栏同样隐形
            Box(modifier = Modifier.alpha(if (state.recording || state.transcribing) 0f else 1f)) {
            ChatInputBar(
                input = state.input,
                recording = state.recording,
                transcribing = state.transcribing,
                thinking = state.thinking,
                search = state.search,
                streaming = state.streaming != null,
            editing = state.editingIndex != null || state.editingAnswerIndex != null,
            onCancelEdit = vm::cancelEdit,
                onInputChange = vm::onInputChange,
                onToggleThinking = vm::toggleThinking,
                onToggleSearch = vm::toggleSearch,
                onAttach = { uri ->
                    val result = attachFrom(context, uri, vm)
                    // M435：官方选图片后面板保持展开（可以继续挑、直接点快捷提示）；选文件才收起
                    if (result != null && !result.second) attachOpen = false
                    result?.first
                },
                attachments = state.attachments,
                onRemoveAttachment = vm::removeAttachment,
                onAreaBounds = { attachRowRect = it },
                attachOpen = attachOpen,
                supportsAttachments = !state.mcloudActive,
                onToggleAttach = { attachOpen = !attachOpen },
                // M431：图片现在真的能发给模型（deepseek-flash 视觉），只有图片也能发
                onSend = vm::send,
                onSendPrompt = vm::sendPrompt,
                onStop = vm::stopGeneration,
                onMic = {
                    when {
                        state.recording -> vm.stopRecordingAndTranscribe()
                        // M320：识别中再按麦克风=忽略（服务端 状态收到 Pressed 直接返回）
                        state.transcribing -> Unit
                        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                            PackageManager.PERMISSION_GRANTED -> vm.startRecording()
                        else -> {
                            permissionCard = true
                            micPermission.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    }
                },
                // 官方是按住说话：按下开始录音、松手发送、上滑取消（re/r63_official_recording.png）
                onRecordStart = {
                    if (state.transcribing) return@ChatInputBar
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        vm.startRecording()
                    } else {
                        permissionCard = true
                        micPermission.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
                onRecordStop = { vm.stopRecordingAndTranscribe() },
                onRecordCancel = { vm.cancelRecording() },
                onRecordTouch = { x, y -> recordTouch = androidx.compose.ui.geometry.Offset(x, y) },
                cancelLineY = cancelLineY,
            )
            }

            // 免责行：原版在空态也保留同高占位（卡片底 2308px），因此两种状态固定 22dp 行高 + 8dp 下边距
            // M137：附件面板展开时官方隐藏免责行（m137_official_light_panel：面板底距窗口 12dp、无免责行）
            // M159：官方空态/会话态输入卡片底都在 2307px（占位约 13dp）；会话态在该占位内画免责行
            // M165：附件面板展开时官方不留这块占位（面板卡片底 2214px）
            // M286：官方免责行高 ~18dp（文字 12sp 不裁切）、行下再留 12dp 到底；原来 13dp 会把 12sp/22sp
            // 的文字下半截裁掉（现场看到「被白色条遮住」）。
            if (state.recording || state.transcribing) {
                // M318：录音态与「免责行」占位**同高（18dp）**，输入区不发生位移；
                // 否则录音刚开始输入卡会向下跳 30px（11dp），「按住说话」的手势坐标也跟着错位。
                // 免责文字不画（官方录音态也没有），wash 会盖住这块。
                Spacer(Modifier.height(18.dp))
            } else if (imeVisible) {
                // M306：键盘态没有免责行；M285 的卡底-键盘 31px 依赖这里的 7dp。
                Spacer(Modifier.height(7.dp))
            } else {
                Box(
                    modifier = Modifier.fillMaxWidth().height(if (attachOpen) 30.dp else 18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (state.messages.isNotEmpty() || state.streaming != null) {
                        Text(
                            text = "回答由 AI 生成，仅供参考",
                            style = LocalDsType.current.disclaimer,
                            color = colors.disclaimer,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            // M286：12sp 的 CJK 字形比 text box 略高，固定行高里会被裁掉下半截；
                            // 用 unbounded 量一次再居中，字形不会被切。
                            modifier = Modifier
                                // 实测官方文字基线比这个 18dp 行的中心高约 4px，这里校一下（不影响卡片位置）
                                .offset(y = (-1.5).dp)
                                .wrapContentHeight(
                                    Alignment.CenterVertically,
                                    unbounded = true,
                                ),
                        )
                    }
                }
            }
        }

        // 分享图片预览层（官方：生成后先预览，再分享/保存）
        shareImageFile?.let { file ->
            ShareImagePreview(
                file = file,
                onShare = {
                    runCatching {
                        val uri = androidx.core.content.FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            file,
                        )
                        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "image/png"
                            putExtra(android.content.Intent.EXTRA_STREAM, uri)
                            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(android.content.Intent.createChooser(intent, "分享图片"))
                    }.onFailure { com.ggchat.android.ui.components.DsToast.show("分享失败：${it.message}") }
                },
                onClose = { shareImageFile = null },
            )
        }

        // 主 Column 在此结束；下面的录音浮层必须挂在 Column **外面**（满窗口），
        // 否则作为 Column 的 fillMaxSize 子项只会拿到剩余高度（实测被挤到 y=582、高 1785）。
        }
        // M317：录音浮层整块替换输入区（不再用 Popup 叠层）。
        // M320：识别中（松手后到出字前）官方浮层仍在，文案切「识别中」。
        // 尺寸/位置/文案/条纹全部按官方真机取证，见 voice/VoiceMaskView.kt 顶部注释。
        if (state.recording || state.transcribing) {
            VoiceMaskView(
                audioLevel = vm.recLevel,
                bars = vm.recBars,
                cancelActive = state.recording && recordTouch.y < cancelLineY,
                remainingMs = (VoiceInputSpec.MAX_DURATION_MS - recordElapsed).coerceAtLeast(0L),
                touch = recordTouch,
                modifier = Modifier.fillMaxSize(),
                recognizing = state.transcribing,
            )
        }

        // M320：麦克风权限说明卡片。官方在「未授权 + 按住说话」时先弹这张卡（页面顶部、
        // 与系统弹窗同屏），文案取 strings.xml：microphone_permission_title / _description。
        // 几何按真机截图量取（卡左右 17dp、顶 32dp、文字左 19dp、标题 20sp、描述 16sp、圆角 12dp）；
        // 系统弹窗会整体压暗，卡片的真彩/阴影无法精确取证，先按浅灰卡近似。
        if (permissionCard) {
            Box(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 39.dp, start = 17.dp, end = 17.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFF2F2F2))
                        .padding(start = 19.dp, end = 19.dp, top = 11.dp, bottom = 12.dp),
                ) {
                    Text(
                        text = "麦克风权限说明",
                        color = Color(0xFF1A1A1A),
                        fontSize = 20.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                        lineHeight = 26.sp,
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = "请授权该权限以使用语音输入",
                        color = Color(0xFF666666),
                        fontSize = 16.sp,
                        lineHeight = 22.sp,
                    )
                }
            }
        }
        // M442：搜索页是**整页**覆盖层（官方行为）——之前只把抽屉里的搜索页删了、忘了加这层，
        // 导致点搜索只是关掉抽屉、回到会话页。
        if (searchOpen) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.pageBg),
            ) {
                SessionSearchScreen(
                    onBack = { searchOpen = false },
                    onOpen = { target ->
                        searchOpen = false
                        searchTarget = target
                        vm.openSession(target.sessionId)
                    },
                )
            }
        }
        // M453 debug: `--es demo_status 1` renders the three waiting states for screenshot checks.
        if (com.ggchat.android.BuildConfig.DEBUG &&
            (context as? android.app.Activity)?.intent?.getStringExtra("demo_status") != null
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.pageBg)
                    .statusBarsPadding(),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(modifier = Modifier.padding(top = 160.dp)) {
                    MessageStatusIndicator(MessageStatus.ParsingImages)
                    Spacer(Modifier.height(24.dp))
                    MessageStatusIndicator(MessageStatus.ReadingFiles)
                    Spacer(Modifier.height(24.dp))
                    MessageStatusIndicator(MessageStatus.Dots)
                }
            }
        }
        }
    }
}

/**
 * 首页空态：欢迎行 + 模式胶囊。
 *
 * 真值（截图 px ÷ 2.75 = dp）：
 *  - 欢迎行容器 132px=48dp；文字 19sp/28sp（ChatWelcome.kt:251/:298）；
 *    鲸鱼 28dp 方框 43:32 Fit → 75×57px；鲸鱼↔文字 8dp。
 *  - 模式轨道 842×116px=306.18×42.18dp；滑块 443×132px=161.09×48dp；
 *    单段 413×132px=150.18×48dp，段内图标 14dp+5dp+文字 14sp/18sp。
 */
@Composable
private fun HomeEmptyState(
    mode: ChatMode,
    onSelect: (ChatMode) -> Unit,
    firstLaunchToday: Boolean = false,
) {
    val colors = LocalDsColors.current
    val type = LocalDsType.current
    // M242：官方修改版（expert 解锁）首页回到「鲸鱼 + 模式问候同一行 + 模式胶囊」布局；
    // 之前 M156 按未解锁的官方包做过「大 logo + 大问候、隐藏胶囊」，现按用户要求恢复常驻胶囊。
    Column(modifier = Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        // 709 / 719.5：空态可用区 246..1998.5px，内容 132+60+132；目标欢迎行顶 955、滑块顶 1147
        // M527：官方空态问候行 y≈1202（1080×2400）；我们带模式胶囊，整体比官方略低才对齐问候行
        // M633：官方空态问候行中心在 1020/2400 = 42.5% 高度；我们原来是 1202（50.1%）。
        // 由两次实测拟合：content_top≈305px、可分配高度≈1438px → 上下各 1.0 时中心≈1020，正好对齐官方。
        Spacer(Modifier.weight(1f))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .height(DsSize.welcomeRowHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Image(
                painter = painterResource(R.drawable.chat_welcome_logo),
                contentDescription = null,
                modifier = Modifier.size(DsSize.welcomeLogo),
                // color-usage.tsv: primary @ （鲸鱼用 palette primary，不是 accent.b）
                colorFilter = ColorFilter.tint(colors.brandPrimary),
            )
            Spacer(Modifier.width(DsSize.welcomeLogoGap))
            Text(
                // M434：官方老用户进新对话是「欢迎回来，想从哪里开始？」；没有任何历史时才用「使用X模式开始对话」
                // M527：官方 2.10 的空态问候是「<时段>好，我能帮什么忙吗？」（实测 17:22 →「下午好，我能帮什么忙吗？」）。
                // 时段划分暂按常识给（只有 17:22 一条样本，其余时段待截图核对）。
                text = if (firstLaunchToday) com.ggchat.android.ui.chat.WelcomeGreeting.text() else "欢迎回来，想从哪里开始？",
                style = type.welcome,
                // color-usage.tsv: material3:onSurface @
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                // 原版欢迎文本节点高 77px（28sp 行高）；Compose 单行实际只量到字体行高 68px，
                // 显式给 28dp 让文本在 48dp 行内与原版垂直位置一致（墨迹 y 996 左右）。
                modifier = Modifier.height(28.dp),
            )
        }
        Spacer(Modifier.height(DsSize.welcomeGap))
        ModeCapsule(mode, onSelect)
        Spacer(Modifier.weight(1f))
    }
}

/**
 * 模式胶囊（ModelCapsuleTab）。
 *
 * 原版不是「一个大胶囊套两段」：
 *  - 轨道 842×116px，居中，1dp 描边；
 *  - 滑块 443×132px，比轨道高 16px、左右各比段宽 15px，选中段居中；
 *  - 两段各 413×132px，段内图标 14dp + 5dp + 文字 14sp/18sp。
 */
@Composable
private fun ModeCapsule(mode: ChatMode, onSelect: (ChatMode) -> Unit) {
    val colors = LocalDsColors.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val segmentPx = with(density) { DsSize.modeSegmentWidth.toPx() }
    // M243：官方用 Animatable<Float> 承载连续浮点索引，spring(0.9, 700)；
    // 胶囊宽度恒定、纯位移；文字/图标颜色随动画进度交叉淡变。
    val animIndex = remember { Animatable(mode.ordinal.toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    var dragIndex by remember { mutableStateOf(0f) }

    fun cosineEase(f: Float): Float {
        val fl = floor(f)
        return fl + (1f - cos(PI.toFloat() * (f - fl))) / 2f
    }

    // P0-2 实验 2：拖拽中图标/文字是纯 alpha 交叉淡变，
    // α(靠近选中) = clamp(1.397·f − 0.21, 0, 1)，两端各留平台。
    fun selectedAlpha(f: Float): Float = (1.397f * f - 0.21f).coerceIn(0f, 1f)

    fun selectMode(target: ChatMode) {
        if (target == mode) return
        scope.launch {
            animIndex.animateTo(
                targetValue = target.ordinal.toFloat(),
                animationSpec = spring(dampingRatio = 0.9f, stiffness = 700f),
            )
        }
        onSelect(target)
    }

    fun settleDrag(acc: Float, velocityX: Float) {
        // P0-2：松手 = 点击 = 同一个 spring；慢松 round(f)，快甩 ±600px/s 至少翻一格
        val target = when {
            velocityX > 600f -> floor(acc).toInt() + 1
            velocityX < -600f -> floor(acc).toInt()
            else -> round(acc).toInt()
        }.coerceIn(0, 1)
        onSelect(if (target == 0) ChatMode.FAST else ChatMode.EXPERT)
        scope.launch {
            animIndex.snapTo(acc)
            dragging = false
            animIndex.animateTo(
                targetValue = target.toFloat(),
                animationSpec = spring(dampingRatio = 0.9f, stiffness = 700f),
            )
        }
    }

    val positionProgress = if (dragging) cosineEase(dragIndex) else animIndex.value.coerceIn(0f, 1f)
    // 淡变用线性拖拽进度 f，不用位置余弦映射；这是 P0-2 的实测口径
    val colorProgress = if (dragging) dragIndex else animIndex.value.coerceIn(0f, 1f)
    val selected = selectedAlpha(colorProgress)
    val thumbX = DsSize.modeTrackInset - DsSize.modeThumbOverhangX +
        DsSize.modeSegmentWidth * positionProgress
    Box(
        modifier = Modifier
            .width(DsSize.modeRowWidth)
            .height(DsSize.modeRowHeight)
            .pointerInput(mode) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    var started = false
                    var total = 0f
                    var lastX = down.position.x
                    var acc = animIndex.value
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            if (started) {
                                val vx = tracker.calculateVelocity().x
                                change.consume()
                                settleDrag(acc, vx)
                            }
                            break
                        }
                        tracker.addPosition(change.uptimeMillis, change.position)
                        val dx = change.position.x - lastX
                        lastX = change.position.x
                        total += dx
                        // P0-2：起手约 13px 微死区
                        if (!started && abs(total) > 13f) {
                            started = true
                            acc = animIndex.value
                            dragIndex = acc
                            dragging = true
                            scope.launch { animIndex.stop() }
                        }
                        if (started) {
                            change.consume()
                            // P0-2：拖拽中是纯位置映射，不是 spring
                            acc = (acc + dx / segmentPx).coerceIn(0f, 1f)
                            dragIndex = acc
                        }
                    }
                }
            },
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .height(DsSize.modeTrackHeight)
                .clip(CircleShape)
                .background(colors.modeTrack)
                // colors.tsv: #ededed/#292929 @
                .border(1.dp, colors.modeTrackBorder, CircleShape),
        )
        Box(
            modifier = Modifier
                .offset(
                    x = thumbX,
                )
                .width(DsSize.modeThumbWidth)
                .height(DsSize.modeRowHeight)
                .clip(CircleShape)
                // 颜色：图表强调色 / accent.c
                .background(colors.chipSelectedBg)
                // color-usage.tsv: colorSchemeV2.accent.d @
                .border(1.dp, colors.chipSelectedBorder, CircleShape),
        )
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = DsSize.modeTrackInset),
        ) {
            ModeTab(
                lottieRes = R.raw.flash,
                fallbackDrawable = R.drawable.ic_flash_filled_16,
                label = ChatMode.FAST.label,
                active = mode == ChatMode.FAST,
                brandFraction = 1f - selected,
                modifier = Modifier.weight(1f),
            ) { selectMode(ChatMode.FAST) }
            ModeTab(
                lottieRes = R.raw.expert,
                fallbackDrawable = R.drawable.ic_expert_outline_16,
                label = ChatMode.EXPERT.label,
                active = mode == ChatMode.EXPERT,
                brandFraction = selected,
                modifier = Modifier.weight(1f),
            ) { selectMode(ChatMode.EXPERT) }
        }
    }
}

@Composable
private fun ModeTab(
    lottieRes: Int,
    fallbackDrawable: Int,
    label: String,
    active: Boolean,
    brandFraction: Float,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = LocalDsColors.current
    val type = LocalDsType.current
    // 官方选中态是品牌蓝、未选中是正文黑；切换过程中按进度插值
    val color = lerp(colors.textPrimary, colors.brand, brandFraction.coerceIn(0f, 1f))
    val composition by rememberLottieComposition(LottieCompositionSpec.RawRes(lottieRes))
    // P0-1：Lottie 500ms/60fps，每次切换播一次，独立时钟，不等 spring 收敛
    val progress = remember { Animatable(1f) }
    var wasActive by remember { mutableStateOf(active) }
    LaunchedEffect(active) {
        if (active && !wasActive) {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(durationMillis = 500, easing = LinearEasing))
        } else if (!active) {
            progress.snapTo(1f)
        }
        wasActive = active
    }
    Box(
        modifier = modifier
            .fillMaxHeight()
            // 官方胶囊没有可见 ripple；默认 indication 会在 tab 矩形内糊一层深色方块
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            val comp = composition
            if (comp != null) {
                // Lottie 6.4 的 LottieAnimation 没有 colorFilter 参数；用 saveLayer 染色，
                // 保留 Lottie 的缩放/旋转，同时跟随选中色蓝/黑交叉。
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .drawWithContent {
                            drawIntoCanvas { canvas ->
                                val paint = androidx.compose.ui.graphics.Paint().apply {
                                    colorFilter = ColorFilter.tint(
                                        color,
                                        androidx.compose.ui.graphics.BlendMode.SrcIn,
                                    )
                                }
                                canvas.saveLayer(Rect(0f, 0f, size.width, size.height), paint)
                                drawContent()
                                canvas.restore()
                            }
                        },
                ) {
                    LottieAnimation(
                        composition = comp,
                        progress = { progress.value },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            } else {
                Image(
                    painter = painterResource(fallbackDrawable),
                    contentDescription = null,
                    modifier = Modifier.size(DsSize.modeIcon),
                    colorFilter = ColorFilter.tint(color),
                )
            }
            Spacer(Modifier.width(DsSize.modeIconGap))
            Text(label, style = type.capsule, color = color, maxLines = 1, softWrap = false)
        }
    }
}

private fun attachFrom(context: android.content.Context, uri: android.net.Uri, vm: ChatViewModel): Pair<String, Boolean>? {
    val resolver = context.contentResolver
    var name = uri.lastPathSegment ?: "attachment"
    var size = 0L
    runCatching { resolver.query(uri, null, null, null, null) }.getOrNull()?.use { c ->
        val ni = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
        val si = c.getColumnIndex(android.provider.OpenableColumns.SIZE)
        if (c.moveToFirst()) {
            if (ni >= 0) c.getString(ni)?.takeIf { it.isNotBlank() }?.let { name = it }
            if (si >= 0) size = c.getLong(si)
        }
    }
    val mime = resolver.getType(uri) ?: ""
    // M430：content:// 的读权限活不过进程重启，附件必须落到应用私有目录，否则重开会话就变成死链
    // M677：部分 ROM（如 ColorOS 的"文件管理"）对 openInputStream 返回 null / 抛异常，
    // 这里三条路径依次降级；失败时把原因显示在 toast 上（原来的 runCatching 把异常吞了，只能看到"读取失败"）。
    var lastCopyReason = "未知原因"
    val stored = runCatching {
        val dir = java.io.File(context.filesDir, "attachments/picked").apply { mkdirs() }
        val safe = name.replace(Regex("[^\\\\w.\\\\u4e00-\\\\u9fa5-]"), "_").take(60).ifBlank { "attachment" }
        val file = java.io.File(dir, "${System.currentTimeMillis()}_$safe")
        val (ok, why) = copyUriToFile(resolver, uri, file)
        lastCopyReason = why ?: lastCopyReason
        android.util.Log.i("Attach", "copy uri=$uri name=$name mime=$mime ok=$ok why=$why size=${file.length()}")
        if (ok && file.exists() && file.length() > 0) file else null
    }.onFailure {
        lastCopyReason = "${it.javaClass.simpleName}: ${it.message}"
        android.util.Log.w("Attach", "attachFrom failed: uri=$uri name=$name mime=$mime", it)
    }.getOrNull()
    if (stored != null) {
        vm.addAttachment(
            Attachment(
                uri = android.net.Uri.fromFile(stored).toString(),
                name = name,
                size = stored.length().takeIf { it > 0 } ?: size,
                mime = mime,
            ),
        )
        return android.net.Uri.fromFile(stored).toString() to mime.startsWith("image/")
    }
    val hint = when {
        uri.authority == "com.android.providers.media.documents" ->
            "系统「文档/最近」里的这条记录已过期（文件被重命名或移动），请用「文件管理 → 进入文件夹」重新选择"
        mime.startsWith("image/") -> "图片读取失败：$lastCopyReason"
        else -> "附件读取失败：$lastCopyReason"
    }
    Toast.makeText(context, hint, Toast.LENGTH_LONG).show()
    return null
}
/**
 */
private fun copyUriToFile(
    resolver: android.content.ContentResolver,
    uri: android.net.Uri,
    file: java.io.File,
): Pair<Boolean, String?> {
    var reason: String? = null
    // 1) openInputStream
    runCatching {
        resolver.openInputStream(uri)?.use { input ->
            file.outputStream().use { out -> input.copyTo(out) }
        } ?: run { reason = "openInputStream 返回 null" }
    }.onFailure {
        reason = "openInputStream: ${it.javaClass.simpleName}: ${it.message}"
        android.util.Log.w("Attach", "openInputStream failed: $uri", it)
    }
    if (file.exists() && file.length() > 0) return true to null
    // 2) openAssetFileDescriptor
    runCatching {
        resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
            afd.createInputStream().use { input -> file.outputStream().use { out -> input.copyTo(out) } }
        } ?: run { reason = (reason ?: "") + " / openAssetFileDescriptor 返回 null" }
    }.onFailure {
        reason = (reason ?: "") + " / openAssetFileDescriptor: ${it.javaClass.simpleName}"
        android.util.Log.w("Attach", "openAssetFileDescriptor failed: $uri", it)
    }
    if (file.exists() && file.length() > 0) return true to null
    // 3) openFileDescriptor
    runCatching {
        resolver.openFileDescriptor(uri, "r")?.use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).use { input ->
                file.outputStream().use { out -> input.copyTo(out) }
            }
        } ?: run { reason = (reason ?: "") + " / openFileDescriptor 返回 null" }
    }.onFailure {
        reason = (reason ?: "") + " / openFileDescriptor: ${it.javaClass.simpleName}"
        android.util.Log.w("Attach", "openFileDescriptor failed: $uri", it)
    }
    if (file.exists() && file.length() > 0) return true to null
    // 4) MediaStore 兜底：ColorOS「最近/文件管理」常给出
    //    content://com.android.providers.media.documents/document/document%3A<id>，
    //    该 provider 对第三方 App 一律 ENOENT；但同一个 <id> 在 MediaStore.Files 里通常是可读的。
    val mediaId = runCatching {
        if (uri.authority == "com.android.providers.media.documents") {
            uri.lastPathSegment?.substringAfterLast(':')?.toLongOrNull()
        } else {
            null
        }
    }.getOrNull()
    if (mediaId != null) {
        for (volume in listOf("external", "external_primary")) {
            val mediaUri = android.provider.MediaStore.Files.getContentUri(volume, mediaId)
            runCatching {
                resolver.openInputStream(mediaUri)?.use { input ->
                    file.outputStream().use { out -> input.copyTo(out) }
                }
            }.onFailure { android.util.Log.w("Attach", "media open failed: $mediaUri", it) }
            if (file.exists() && file.length() > 0) return true to null
        }
        // 再试按 id 查 DATA 路径直接开文件（共享存储内的文件）
        runCatching {
            resolver.query(
                android.provider.MediaStore.Files.getContentUri("external"),
                arrayOf(android.provider.MediaStore.MediaColumns.DATA),
                "${android.provider.MediaStore.MediaColumns._ID} = ?",
                arrayOf(mediaId.toString()),
                null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    val path = c.getString(0)
                    if (!path.isNullOrBlank()) {
                        java.io.File(path).takeIf { it.isFile }?.copyTo(file, overwrite = true)
                    }
                }
            }
        }.onFailure { android.util.Log.w("Attach", "media data query failed id=$mediaId", it) }
        // 5) 索引过期兜底：ColorOS「文档/最近」里的条目可能是**旧的文件名**（文件后来被重命名）。
        //    做法：拿到 _data 与 _size，若 _data 已不存在，就在同目录里找「同扩展名 + 同大小」的唯一文件。
        runCatching {
            var dataPath: String? = null
            var expectedSize = 0L
            resolver.query(
                android.provider.MediaStore.Files.getContentUri("external"),
                arrayOf(android.provider.MediaStore.MediaColumns.DATA, android.provider.MediaStore.MediaColumns.SIZE),
                "${android.provider.MediaStore.MediaColumns._ID} = ?",
                arrayOf(mediaId.toString()),
                null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    dataPath = c.getString(0)
                    expectedSize = c.getLong(1)
                }
            }
            val old = dataPath?.let { java.io.File(it) }
            if (old != null && expectedSize > 0 && !old.isFile) {
                val dir = old.parentFile
                val ext = old.extension.lowercase()
                val same = dir?.listFiles()?.filter {
                    it.isFile && it.length() == expectedSize && it.extension.lowercase() == ext
                }.orEmpty()
                if (same.size == 1) {
                    android.util.Log.i("Attach", "stale index: ${old.name} -> ${same[0].name}")
                    same[0].copyTo(file, overwrite = true)
                } else {
                    android.util.Log.w("Attach", "stale index: ${old.name} 同目录候选 ${same.size} 个，放弃")
                }
            }
        }.onFailure { android.util.Log.w("Attach", "stale-index fallback failed id=$mediaId", it) }
        if (file.exists() && file.length() > 0) return true to null

        if (file.exists() && file.length() > 0) return true to null
        reason = (reason ?: "") + " / MediaStore id=$mediaId 仍不可读（文件可能在被其它 App 独占的目录）"
    }

    val ok = file.exists() && file.length() > 0
    return ok to if (ok) null else (reason ?: "未知原因")
}


/**
 * M668：聊天区背景层 —— 铺满、居中裁切，上面盖一层可调强度的遮罩保证正文可读。
 * 没设置背景时什么都不画（保持官方默认观感）。
 */
@Composable
private fun ChatBackgroundLayer() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val store = remember { com.ggchat.android.data.ChatBackgroundStore(context) }
    // M669：换图后由 bus 触发重组（否则已打开的聊天页看不到变化）
    val busVersion = com.ggchat.android.data.ChatBackgroundBus.version
    val version = store.version + busVersion
    val hasBg = store.has()
    // M674：按屏幕宽度采样解码（原来整张 2000px 图常驻，约 16MB）
    val bitmap = remember(version, hasBg) {
        if (hasBg) store.decodeForScreen(context.resources.displayMetrics.widthPixels) else null
    }
    if (bitmap == null) return
    val dim = store.dim
    val blurAmount = store.blurAmount
    val immersive = store.immersive
    // M672：沉浸式时系统 insets 会变成 0，但部分 ROM 仍画着时间/电量 → 手动补一段顶部间距
    // 内容区不画进状态栏，所以把状态栏染成**背景图顶部平均色**，并据此切换图标深浅。
    val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
    androidx.compose.runtime.DisposableEffect(bitmap, activity) {
        val win = activity?.window
        val prevColor = win?.statusBarColor
        val controller = win?.let { androidx.core.view.WindowCompat.getInsetsController(it, it.decorView) }
        val prevLight = controller?.isAppearanceLightStatusBars
        // 取顶部 6% 平均色（决定状态栏图标深浅）
        val w = bitmap.width
        val topH = (bitmap.height * 0.06f).toInt().coerceAtLeast(1)
        val stepX = (w / 24).coerceAtLeast(1)
        val stepY = (topH / 6).coerceAtLeast(1)
        var r = 0L; var g = 0L; var b = 0L; var n = 0L
        var yy = 0
        while (yy < topH) {
            var xx = 0
            while (xx < w) {
                val px = bitmap.getPixel(xx, yy)
                r += android.graphics.Color.red(px)
                g += android.graphics.Color.green(px)
                b += android.graphics.Color.blue(px)
                n++
                xx += stepX
            }
            yy += stepY
        }
        if (n > 0) {
            val lum = (0.299 * (r / n) + 0.587 * (g / n) + 0.114 * (b / n)) / 255.0
            controller?.isAppearanceLightStatusBars = lum > 0.5
        }
        // M672：沉浸式 → 整条隐藏状态栏（部分 ROM 会在那里画自己的底色，App 透不上去）
        if (win != null && immersive) {
            win.statusBarColor = android.graphics.Color.TRANSPARENT
            androidx.core.view.WindowInsetsControllerCompat(win, win.decorView)
                .hide(androidx.core.view.WindowInsetsCompat.Type.statusBars())
        }
        onDispose {
            if (win != null && prevColor != null) win.statusBarColor = prevColor
            if (prevLight != null) controller?.isAppearanceLightStatusBars = prevLight
            if (win != null && immersive) {
                androidx.core.view.WindowInsetsControllerCompat(win, win.decorView)
                    .show(androidx.core.view.WindowInsetsCompat.Type.statusBars())
            }
        }
    }
    val dark = LocalDsColors.current.pageBg.luminance() < 0.5f
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
        androidx.compose.foundation.Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .then(
                    // Modifier.blur 只在 Android 12+ 生效，低版本自动退化为不模糊
                    if (blurAmount > 0 && android.os.Build.VERSION.SDK_INT >= 31) {
                        Modifier.blur((blurAmount / 100f * 30f).dp)
                    } else {
                        Modifier
                    },
                ),
        )
        androidx.compose.foundation.layout.Box(
            Modifier
                .fillMaxSize()
                .background(
                    (if (dark) Color.Black else Color.White).copy(alpha = dim / 100f),
                ),
        )
    }
}

/**
 * 启动静默检查发现新版本时，会话页顶部的一条横幅（不打扰、可跳过）。
 *
 * 为什么不用对话框：一进 App 就糊一个「发现新版本」弹窗很烦，尤其用户只是想问一句话。
 * 横幅点一下才进完整的下载/安装流程（复用 [com.ggchat.android.ui.settings.UpdateSheet]）。
 */
@Composable
private fun UpdateBanner(text: String, onOpen: () -> Unit, onSkip: () -> Unit) {
    val colors = LocalDsColors.current
    Surface(
        color = colors.chipSelectedBg,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 2.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpen)
                .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = text, fontSize = 14.sp, color = colors.textPrimary, modifier = Modifier.weight(1f))
            Text(
                text = "查看",
                fontSize = 14.sp,
                color = colors.brand,
                modifier = Modifier
                    .clickable(onClick = onOpen)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
            Text(
                text = "跳过",
                fontSize = 13.sp,
                color = colors.textTertiary,
                modifier = Modifier
                    .clickable(onClick = onSkip)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
    }
}
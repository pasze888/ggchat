package com.ggchat.android.ui.chat

import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.widget.EditText
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.ggchat.android.R
import com.ggchat.android.ui.chat.voice.VoiceRelease
import com.ggchat.android.ui.chat.voice.isInCancelZone
import com.ggchat.android.ui.chat.voice.resolveRelease
import com.ggchat.android.ui.theme.DsSize
import com.ggchat.android.ui.theme.LocalDsColors
import com.ggchat.android.ui.theme.LocalDsType
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.rememberLottieComposition

/**
 * 输入区（首页与会话页共用）。
 *
 * 真值（截图 px ÷ 2.75 = dp）：
 *  - 卡片 1014×293px = 368.73×106.55dp，左右 margin 12dp，圆角 28dp（79px 弧拟合）
 *  - 卡片 1dp 边框 #F0F0F0/#333333；原版阴影宽约 60px、最暗仅 ~5% 黑
 *  - 内边距 start/end 12dp、top 4dp、bottom 6.5dp；字段框 50dp
 *  - 提示语 17sp，palette.c #B9BABB/#7D7F85（墨迹 x83..446、y2069..2111）
 *  - 工具胶囊视觉 32dp（88px），水平 padding 12dp、图标 16dp、图标↔文字 4dp、间距 8.4dp
 *  - 右侧两个 36dp 盒（99px）/ 26dp 图标 / 间距 8dp：圆圈加号、语音；有输入或流式中变发送/停止
 */
@Composable
fun ChatInputBar(
    input: String,
    recording: Boolean,
    transcribing: Boolean,
    thinking: Boolean,
    search: Boolean,
    streaming: Boolean,
    onInputChange: (String) -> Unit,
    onToggleThinking: () -> Unit,
    onToggleSearch: () -> Unit,
    // M445：返回新建附件的 uri（用于「再点一次取消选择」），失败返回 null
    onAttach: (android.net.Uri) -> String?,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onMic: () -> Unit,
    onRecordStart: () -> Unit = {},
    onRecordStop: () -> Unit = {},
    onRecordCancel: () -> Unit = {},
    /** 手指在窗口坐标系里的位置（px），喂给 shader 的 `touch` uniform（ idx10/11）。 */
    onRecordTouch: (Float, Float) -> Unit = { _, _ -> },
    /** 取消线 y（窗口 px）：官方实测 H−200dp；松手时手指在线上方即取消。 */
    cancelLineY: Float = 0f,
    editing: Boolean = false,
    onCancelEdit: () -> Unit = {},
    supportsAttachments: Boolean = true,
    attachOpen: Boolean = false,
    onToggleAttach: () -> Unit = {},
    onPickCamera: () -> Unit = {},
    onPickGallery: () -> Unit = {},
    onPickFile: () -> Unit = {},
    /** M430：已选附件（输入卡上方预览） */
    attachments: List<com.ggchat.android.core.model.Attachment> = emptyList(),
    onRemoveAttachment: (String) -> Unit = {},
    /** M449：图片行的位置（根坐标），供抽屉手势排除 */
    onAreaBounds: (androidx.compose.ui.geometry.Rect?) -> Unit = {},
    /** M435：快捷提示点一下直接发送 */
    onSendPrompt: (String) -> Unit = {},
) {
    val colors = LocalDsColors.current
    // 进入「修改输入」时官方会立刻聚焦并弹键盘
    val fieldRef = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<android.widget.EditText?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(editing) {
        val imm = context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
            as? android.view.inputmethod.InputMethodManager
        if (!editing) return@LaunchedEffect
        // 官方进入「修改输入」当帧就把文字送回输入框并弹键盘
        kotlinx.coroutines.delay(120)
        val v = fieldRef.value ?: return@LaunchedEffect
        v.requestFocus()
        v.post {
            imm?.showSoftInput(v, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }
    val density = LocalDensity.current
    // AndroidView 内的 EditText 走系统密度，需按 Compose 侧缩放后的 sp→px 手动换算（×11/12）
    val pxPerSp = with(density) { 1.sp.toPx() }
    val fieldStartPx = with(density) { DsSize.inputFieldStartPadding.roundToPx() }
    val fieldTopPx = with(density) { DsSize.inputFieldTopPadding.roundToPx() }
    val hintInt = colors.hint.toArgb()
    val textInt = colors.textPrimary.toArgb()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onAttach(uri)
    }
    // M312：键盘弹起时官方卡片会压扁。实测（1080×2400，键盘态）：
    // 官方卡片顶 1262px、我们 1210px → 我们高了 52px ≈ 19dp，从这里的最小高度扣掉。
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    val imeFieldHeight = DsSize.inputFieldHeight
    val hint = when {
        recording -> "正在录音…点击麦克风结束"
        transcribing -> "正在识别…"
        else -> "发消息或按住说话"
    }
    val textPx = remember(pxPerSp) { 17f * pxPerSp }

    // 语音/文字两态（官方 mic 按钮 desc 在「切换至语音」与「按住说话」之间切换）
    var voiceMode by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    // M309：录音开始给一次 CONTEXT_CLICK 触觉（官方  降级后落地为 6）
    val hapticView = androidx.compose.ui.platform.LocalView.current
    val imeController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    // M310：切回文字态后，EditText 是刚重建的，必须等它组合完成再要焦点/弹键盘
    // M527：首次组合时不要弹键盘（官方冷启动不弹，只有用户点输入框/切回文字态才弹）。
    // 原来的写法在 voiceMode 初值 false 时也会执行一次 → 冷启动就弹输入法。
    var voiceSeen by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(voiceMode) {
        if (!voiceSeen) {
            voiceSeen = true
            return@LaunchedEffect
        }
        if (!voiceMode) {
            // 官方：切回文字态会自动弹输入法。Compose 的 show() 在刚重建的 EditText 上常常无效，
            // 这里再用 InputMethodManager 直接对 View 弹一次，并重试一次（窗口/焦点就绪有延迟）。
            repeat(2) { attempt ->
                kotlinx.coroutines.delay(if (attempt == 0) 150 else 350)
                val v = fieldRef.value ?: return@repeat
                v.requestFocus()
                imeController?.show()
                runCatching {
                    val imm = v.context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                        as? android.view.inputmethod.InputMethodManager
                    imm?.showSoftInput(v, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                }
            }
        }
    }

    // 拍照：官方把照片写到应用私有目录再读取，这里用 FileProvider 授权的 cache/camera
    val cameraUri = remember { androidx.compose.runtime.mutableStateOf<android.net.Uri?>(null) }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) cameraUri.value?.let(onAttach)
    }
    // M431：改用 ACTION_GET_CONTENT（GetContent）。系统相册选择器的 picker URI 授权在本机会偶发
    // SecurityException（"Calling uid ... does not have permission to access picker uri"），
    // GetContent 返回带临时读权限的 content://，复制到私有目录后再用更稳。
    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) onAttach(uri)
    }

    // M446：照官方三态权限（xlb.a/b/c）：allow_all / allow_none / allow_selected。
    // SDK≥34 还要看 READ_MEDIA_VISUAL_USER_SELECTED（部分授权）；≥33 用 READ_MEDIA_IMAGES；<33 读外部存储。
    val readImagesPermission = if (android.os.Build.VERSION.SDK_INT >= 33) {
        android.Manifest.permission.READ_MEDIA_IMAGES
    } else {
        android.Manifest.permission.READ_EXTERNAL_STORAGE
    }
    fun photoAccess(): PhotoAccess {
        val images = androidx.core.content.ContextCompat.checkSelfPermission(context, readImagesPermission) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (images) return PhotoAccess.ALL
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            val partial = androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (partial) return PhotoAccess.SELECTED
        }
        return PhotoAccess.NONE
    }
    var photoAccessState by remember { mutableStateOf(photoAccess()) }
    var recentPhotos by remember { mutableStateOf<List<android.net.Uri>>(emptyList()) }
    // M446：无限翻页 —— 官方每页 20 张，滚到尾部再加一页
    var recentLimit by remember { mutableStateOf(PAGE_SIZE) }
    // M445：MediaStore uri → 已加入的附件 uri（再点一次要能取消选择）
    var pickedByMedia by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    // M457 bug: attachments are cleared after a send, but the gallery kept its tick marks,
    // so reopening the panel showed the previously picked photo as still selected.
    androidx.compose.runtime.LaunchedEffect(attachments) {
        if (attachments.isEmpty()) pickedByMedia = emptyMap()
    }
    val recentPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            photoAccessState = photoAccess()
        }
    val morePhotosLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            photoAccessState = photoAccess()
        }
    LaunchedEffect(attachOpen, photoAccessState) {
        if (!attachOpen) return@LaunchedEffect
        if (photoAccessState == PhotoAccess.NONE) {
            recentPermissionLauncher.launch(
                if (android.os.Build.VERSION.SDK_INT >= 34) {
                    arrayOf(readImagesPermission, android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                } else {
                    arrayOf(readImagesPermission)
                },
            )
            return@LaunchedEffect
        }
        recentLimit = PAGE_SIZE
        recentPhotos = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            loadRecentPhotos(context, PAGE_SIZE)
        }
    }
    // 翻页：滚到倒数第 2 张就再取一页
    LaunchedEffect(recentLimit, attachOpen) {
        if (!attachOpen || photoAccessState == PhotoAccess.NONE) return@LaunchedEffect
        val loaded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            loadRecentPhotos(context, recentLimit)
        }
        recentPhotos = loaded
    }

    Column(         modifier = Modifier             .fillMaxWidth()             .onGloballyPositioned { onAreaBounds(it.boundsInRoot()) },     ) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = DsSize.inputCardMargin, end = DsSize.inputCardMargin, top = if (editing) 0.dp else 6.dp, bottom = 3.dp)
            // 原版卡底阴影：宽约 60px、最暗仅 ~5% 黑。平台默认影过深，用低透明度 spot/ambient。
            .shadow(
                elevation = 12.dp,
                shape = RoundedCornerShape(DsSize.inputCardRadius),
                clip = false,
                ambientColor = colors.cardShadow,
                spotColor = colors.cardShadow,
            ),
        shape = RoundedCornerShape(DsSize.inputCardRadius),
        // colors.tsv: #ffffff/#242424 @ （截图 540,2100）
        color = colors.inputCard,
        // colors.tsv: #f0f0f0/#333333 @ （截图 540,2016）
        border = BorderStroke(1.dp, colors.inputCardBorder),
    ) {
        Column {
        // 官方 MessageEditingTip（ChatInputField.kt:482）——**在输入卡内部**、占满卡宽：
        //   `kr1.M(dc8.s(s9a.h(modifier,42f), nw7.b(#F5F5F5), yd9.c(24,24,4,4)), 14,7,9,7)`
        //   调用点 ChatSessionBottomBar.kt:741 外面还有 padding；实测官方灰带左缘 x=44（卡内壁 36），
        //   顶部距卡顶 11px，底部到正文墨迹 57px（正好只剩正文自己的内边距），据此定 3dp/4dp/0dp。
        //   实测官方：灰带 42dp（y1141..1256）、✕ 圆 28dp #E9E9E9、X 墨迹 29px #0F0F0F、标题 #545557。
        if (editing) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    // 实测官方：灰带左缘 x=44（卡内壁 36）→ 水平内缩 3dp；灰带顶距卡顶 4dp；
                    // 灰带底到正文墨迹 57px = 只有正文自己的内边距，所以**下边不留**（留 4dp 会让我们卡高 11px）。
                    .padding(start = 3.dp, end = 3.dp, top = 4.dp),
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomEnd = 4.dp, bottomStart = 4.dp),
                color = colors.surfaceMuted,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .padding(start = 14.dp, top = 7.dp, end = 9.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "修改输入",
                        fontSize = 14.sp,
                        lineHeight = 28.sp,
                        color = colors.textEmphasis,
                        modifier = Modifier.weight(1f),
                    )
                    // 官方：padding(start=8dp) + size(28dp) + CircleShape + 实色圆底
                    Box(
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(colors.tipCloseBg)
                            .clickable(onClick = onCancelEdit),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = painterResource(R.drawable.ic_close_outline_20),
                            contentDescription = "退出修改",
                            modifier = Modifier.size(20.dp),
                            // M450：对勾加深（纯黑，官方就是深到接近黑）
                    colorFilter = ColorFilter.tint(colors.textPrimary),
                        )
                    }
                }
            }
        }
        Column(
            modifier = Modifier.padding(
                start = DsSize.inputCardPanelPaddingH,
                end = DsSize.inputCardPanelPaddingEnd,
                top = DsSize.inputCardPanelPaddingTop,
                bottom = DsSize.inputCardPanelPaddingBottom,
            ),
        ) {
            if (attachments.isNotEmpty()) {
                AttachmentPreviewRow(attachments, onRemoveAttachment)
                // M438：官方快捷提示在**输入卡内部、图片下方**（不在卡外），字号和框都更小
                if (input.isBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp)
                            .horizontalScroll(androidx.compose.foundation.rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf("这是什么", "分析一下", "怎么办", "解释一下").forEach { label ->
                            androidx.compose.material3.Surface(
                                shape = RoundedCornerShape(50),
                                color = colors.surfaceMuted,
                                modifier = Modifier.clickable { onSendPrompt(label) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    androidx.compose.material3.Text(label, fontSize = 13.sp, color = colors.textPrimary)
                                    Spacer(Modifier.width(4.dp))
                                    Image(
                                        painter = painterResource(R.drawable.ic_arrow_right_outline_20),
                                        contentDescription = null,
                                        modifier = Modifier.size(12.dp),
                                        colorFilter = ColorFilter.tint(colors.textSecondary),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            // M317：语音态（官方真机实测 1080×2400 / 2.75）——
            //   卡顶 2016、居中「按住说话」文本框 2061..2121（17sp / lineHeight 22sp）、
            //   分隔线 2153..2155（#F0F0F0，x76..1004）、工具胶囊 2187..2274（与文字态完全同高）。
            //   「按住说话」区 45.8dp = 卡内容顶 2027 → 分隔线 2154；分隔线 1dp + 4.9dp 后正好接回
            //   文字态的 row 起点（文字态：字段 50dp + gap 1.7dp），保证两态卡片等高。
            if (voiceMode) {
                // 手势位置换算到窗口坐标（浮层与窗口同原点）后喂 shader touch
                val boxOrigin = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(45.8.dp)
                        .onGloballyPositioned { boxOrigin.value = it.positionInWindow() }
                        // M318：官方「按住说话」手势——按住期间手指在页面上任意移动都不打断录音，
                        // 只有进入窗口底部 200dp 的取消线以内才切「松手取消」；松手时按最后一次位置判定。
                        .pointerInput(voiceMode) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val downAt = System.currentTimeMillis()
                                onRecordStart()
                                runCatching {
                                    // 官方落地值：HapticFeedbackConstants.CONTEXT_CLICK = 6
                                    hapticView.performHapticFeedback(6)
                                }
                                val origin = boxOrigin.value
                                var lastWx = origin.x + down.position.x
                                var lastWy = origin.y + down.position.y
                                onRecordTouch(lastWx, lastWy)
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull() ?: break
                                    if (!change.pressed) break
                                    lastWx = origin.x + change.position.x
                                    lastWy = origin.y + change.position.y
                                    onRecordTouch(lastWx, lastWy)
                                    // 录音期间吃掉指针事件：避免上滑时被父级滚动手势接管
                                    change.consume()
                                }
                                val heldMs = System.currentTimeMillis() - downAt
                                val release = resolveRelease(heldMs, isInCancelZone(lastWy, cancelLineY))
                                when (release) {
                                    VoiceRelease.Discard -> onRecordCancel()
                                    VoiceRelease.Cancel -> onRecordCancel()
                                    VoiceRelease.Send -> onRecordStop()
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "按住说话",
                        // 官方 voice 态文本节点高 61px = 22sp×2.75、4 字墨迹 184px ≈ 17sp
                        style = androidx.compose.ui.text.TextStyle(fontSize = 17.sp, lineHeight = 22.sp),
                        color = colors.textPrimary,
                    )
                }
                // 分隔线：服务端..1004（卡内壁 36 + 面板 12dp=33 + 7px），1dp #F0F0F0
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.6.dp)
                        .height(1.dp)
                        .background(colors.inputCardBorder),
                )
                Spacer(Modifier.height(4.9.dp))
            } else {
            AndroidView(
                modifier = Modifier.fillMaxWidth().heightIn(min = imeFieldHeight, max = 120.dp),
                factory = { context ->
                    EditText(context).apply {
                        background = null
                        setPadding(fieldStartPx, fieldTopPx, 0, 0)
                        includeFontPadding = false
                        maxLines = 5
                        gravity = Gravity.TOP or Gravity.START
                        setHintTextColor(hintInt)
                        setTextColor(textInt)
                        // M280：以前这里忘了回填 fieldRef，导致「进入修改输入」时拿不到 EditText，
                        // 焦点/键盘永远不弹（M268 记的"Compose 抢焦点"其实是这个）。
                        fieldRef.value = this
                        isFocusable = true
                        isFocusableInTouchMode = true
                        addTextChangedListener(object : TextWatcher {
                            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                            override fun afterTextChanged(s: Editable?) = onInputChange(s?.toString().orEmpty())
                        })
                    }
                },
                update = { view ->
                    view.setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx)
                    view.setPadding(fieldStartPx, fieldTopPx, 0, 0)
                    view.gravity = Gravity.TOP or Gravity.START
                    view.hint = hint
                    view.setHintTextColor(hintInt)
                    view.setTextColor(textInt)
                    if (view.text?.toString() != input) {
                        view.setText(input)
                        view.setSelection(view.text.length)
                    }
                },
            )

            Spacer(Modifier.height(DsSize.inputFieldGap))
            }

            Row(
                modifier = Modifier.height(DsSize.inputRowHeight),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 官方 Lottie：智能搜索经线淡变、深度思考圆点缩放；交给 Lottie 原生播放
                ToolPill(
                    label = "深度思考",
                    active = thinking,
                    onClick = onToggleThinking,
                    lottieRes = R.raw.think,
                    fallbackIconRes = R.drawable.ic_think_outline_16,
                )
                Spacer(Modifier.width(DsSize.toolPillSpacing))
                // M479：和原版一致，界面不做任何「不支持」提示（说明放在设置的第三方接口页）
                ToolPill(
                    label = "智能搜索",
                    active = search,
                    onClick = onToggleSearch,
                    lottieRes = R.raw.globe,
                    fallbackIconRes = R.drawable.ic_search_web,
                )
                Spacer(Modifier.weight(1f))
                if (supportsAttachments) {
                    // M123：官方是**同一颗 ＋ 旋转 45°**（不是换图标）；点开面板转成 ×，再点回正
                    val plusAngle by animateFloatAsState(
                        targetValue = if (attachOpen) 45f else 0f,
                        animationSpec = tween(durationMillis = 200),
                        label = "attachPlus",
                    )
                    Box(
                        modifier = Modifier
                            .size(DsSize.inputActionBox)
                            .clip(CircleShape)
                            .pointerInput(Unit) { detectTapGestures { onToggleAttach() } }
                            .semantics { contentDescription = if (attachOpen) "关闭" else "上传文件" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = painterResource(R.drawable.ic_add_outline_26),
                            contentDescription = null,
                            modifier = Modifier
                                .size(DsSize.inputActionIcon)
                                .rotate(plusAngle),
                            colorFilter = ColorFilter.tint(colors.textPrimary),
                        )
                    }
                    Spacer(Modifier.width(DsSize.inputActionGap))
                }
                // M120：官方生成中保持「麦克风」可见，并在最右侧**追加** 30dp 蓝色圆钮 + 12dp 白方块（停止）
                // 取证：（圆 83×83px、内白块 32×32px、色 #426EFE）
                // M434：官方只要有附件（图片/文件）就出现发送按钮，不需要先打字
                val canSend = input.isNotBlank() || attachments.isNotEmpty()
                if (!canSend || streaming) {
                    // 官方两态按钮 desc：文字态「切换至语音」→ 语音态「切换至文字」（官方 dump 实测）
                    Box(
                        modifier = Modifier
                            .size(DsSize.inputActionBox)
                            .clip(CircleShape)
                            .pointerInput(voiceMode) {
                                // M305：这个按钮只切换两态（文字↔语音），不再负责录音
                                detectTapGestures {
                                    voiceMode = !voiceMode
                                    if (voiceMode) {
                                        // 进语音态：收键盘
                                        fieldRef.value?.clearFocus()
                                        imeController?.hide()
                                    } else {
                                        // 回文字态：弹键盘（官方行为）
                                        fieldRef.value?.requestFocus()
                                        imeController?.show()
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            // M304：语音态时按钮变为「键盘」（点击回文字态），文字态是麦克风
                            painter = painterResource(
                                if (voiceMode) R.drawable.ic_keyboard_outline_26 else R.drawable.ic_voice_outline_26,
                            ),
                            contentDescription = if (voiceMode) "切换至文字" else "切换至语音",
                            modifier = Modifier.size(DsSize.inputActionIcon),
                            // M450：对勾加深（纯黑，官方就是深到接近黑）
                    colorFilter = ColorFilter.tint(colors.textPrimary),
                        )
                    }
                } else {
                    ActionButton(
                        onClick = onSend,
                        label = "发送",
                        icon = R.drawable.ic_send_fill_20,
                        // M285：官方发送圆在深色下是 **#507BF2**（实测 81,123,243）= 官方夜间
                        // `@color/primary`，不是 colorSchemeV2.accent.b(#6799FE)；浅色两边同为 #426EFE。
                        tint = colors.brandPrimary,
                    )
                }
                if (streaming) {
                    Spacer(Modifier.width(DsSize.inputActionGap))
                    StopCircleButton(onStop)
                }
            }
        }
        }
    }

    // 官方附件面板（re/r57_attach3.png）：输入卡下方三张圆角卡片 拍照 / 相册 / 文件
    // M123：展开/收起 ≈230ms（官方同屏 10x 实测 11–12 帧 ≈2.3s）
    AnimatedVisibility(
        visible = attachOpen,
        enter = expandVertically(animationSpec = tween(230), expandFrom = Alignment.Top) +
            fadeIn(animationSpec = tween(230)),
        exit = shrinkVertically(animationSpec = tween(230), shrinkTowards = Alignment.Top) +
            fadeOut(animationSpec = tween(230)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // M445：照官方实测（UploadPanelImageScroller）——横向 LazyRow：
            // 每张 80dp 正方形、16dp 圆角、右上角 20dp 勾选框（溢出 4dp）；末尾一个 80dp 的「+」。
            // 行：top 24dp、contentPadding 左右 20dp、项间无间距。
            if (photoAccessState != PhotoAccess.NONE) {
                val listState = androidx.compose.foundation.lazy.rememberLazyListState()
                // 无限翻页：滚到倒数第 2 张再加一页（官方每页 20 张）
                LaunchedEffect(listState, recentPhotos.size) {
                    snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
                        .collect { last ->
                            if (last >= recentPhotos.size - 2 && recentPhotos.size >= recentLimit) {
                                recentLimit += PAGE_SIZE
                            }
                        }
                }
                androidx.compose.foundation.lazy.LazyRow(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    // 部分授权（Android 14 allow_selected）：官方给「允许访问更多照片」入口
                    if (photoAccessState == PhotoAccess.SELECTED) {
                        item {
                            Box(
                                modifier = Modifier
                                    .size(80.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(colors.attachCardBg)
                                    .clickable { morePhotosLauncher.launch(readImagesPermission) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "允许访问\n更多照片",
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                    color = colors.textSecondary,
                                )
                            }
                        }
                    }
                    items(recentPhotos.size) { index ->
                        val uri = recentPhotos[index]
                        val attachedUri = pickedByMedia[uri.toString()]
                        UploadThumb(
                            uri = uri,
                            selected = attachedUri != null,
                            onClick = {
                                if (attachedUri != null) {
                                    onRemoveAttachment(attachedUri)
                                    pickedByMedia = pickedByMedia - uri.toString()
                                } else {
                                    val created = onAttach(uri)
                                    if (created != null) pickedByMedia = pickedByMedia + (uri.toString() to created)
                                }
                            },
                        )
                    }
                    // 末尾「+」：打开相册
                    item {
                        Box(
                            modifier = Modifier
                                .size(80.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(colors.attachCardBg)
                                .clickable { galleryLauncher.launch("image/*") },
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                painter = painterResource(R.drawable.ic_add_outline_26),
                                contentDescription = "添加图片",
                                modifier = Modifier.size(18.dp),
                                colorFilter = ColorFilter.tint(colors.textSecondary),
                            )
                        }
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AttachCard(
                    label = "拍照",
                    icon = R.drawable.ic_camera_outline_20,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val ctx = context
                        val dir = java.io.File(ctx.cacheDir, "camera").apply { mkdirs() }
                        val file = java.io.File(dir, "photo_${System.currentTimeMillis()}.jpg")
                        val uri = androidx.core.content.FileProvider.getUriForFile(
                            ctx,
                            "${ctx.packageName}.fileprovider",
                            file,
                        )
                        cameraUri.value = uri
                        cameraLauncher.launch(uri)
                    },
                )
                AttachCard(
                    label = "相册",
                    icon = R.drawable.ic_photo_outline_20,
                    modifier = Modifier.weight(1f),
                    onClick = { galleryLauncher.launch("image/*") },
                )
                AttachCard(
                    label = "文件",
                    icon = R.drawable.ic_paperclip_outline_20,
                    modifier = Modifier.weight(1f),
                    onClick = { picker.launch(arrayOf("*/*")) },
                )
            }
            // M446：官方 UploadPanelInfo（提示条）。三态里我们这条只在「模型只做 OCR」时出现，
            // 我们接的 deepseek-flash/v4-pro 都支持视觉，所以当前恒为 null；组件与尺寸按官方做好备用。
            UploadPanelInfo(hint = uploadPanelHint)
        }
    }
    }
}

/** M446：提示条文案。官方只在「模型仅支持 OCR」时给（Instant/Expert Mode: text extraction only）；
 *  我们的模型都支持视觉，所以保持 null（要验证 UI 时可临时改成官方英文串）。 */
private val uploadPanelHint: String? = null

/**
 * M446：官方 UploadPanelInfo —— heightIn(min 40dp)、padding 20/20/20/2、
 * 13dp 图标 + 6dp 间距 + 14sp 文字。
 */
@Composable
private fun UploadPanelInfo(hint: String?) {
    if (hint == null) return
    val colors = LocalDsColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_info_outline_16),
            contentDescription = null,
            modifier = Modifier.size(13.dp),
            colorFilter = ColorFilter.tint(colors.textSecondary),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = hint,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = colors.textSecondary,
        )
    }
}

/** 附件面板里的圆角卡片：图标 + 下方文案。 */
@Composable
private fun AttachCard(
    label: String,
    icon: Int,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = LocalDsColors.current
    Column(
        modifier = modifier
            .height(84.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(colors.attachCardBg)
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Image(
            painter = painterResource(icon),
            contentDescription = null,
            modifier = Modifier.size(26.dp),
            colorFilter = ColorFilter.tint(colors.textPrimary),
        )
        Spacer(Modifier.height(10.dp))
        Text(text = label, fontSize = 14.sp, color = colors.textPrimary)
    }
}

/**
 * 右侧动作按钮：原版 36dp（99px）盒 + 26dp 图标。
 * 不能用 M3 IconButton：它带 48dp 最小交互尺寸，会把 99px 盒撑大。
 */
@Composable
private fun ActionButton(
    onClick: () -> Unit,
    label: String,
    icon: Int,
    tint: Color,
) {
    // M284：官方 ChatInputSendButton是
    // `s9a.j(modifier, 30f)` = 30dp 按钮盒 + 品牌色实心圆；内容用 ic_send_fill_20（16dp 白色箭头）。
    // 我们之前只画了 26dp 蓝色箭头、没有圆底，所以形状不对。
    Box(
        modifier = Modifier
            .size(DsSize.inputActionBox)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(tint),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(icon),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                colorFilter = ColorFilter.tint(Color.White),
            )
        }
    }
}

/**
 * 工具胶囊：文字 14sp（ToolButton.kt:80，letterSpacing 0），视觉高 32dp（截图 2187..2274 = 88px），
 * 水平内边距 12dp、图标 16dp、图标↔文字 4dp、两胶囊间距 8.4dp。
 * 未选中态**无填充**（与输入卡同色），只有 1dp 边框（#EDEDED/#474747）。
 * 选中态：填充 #EDF3FE/#283142 + 1dp 边框 #D3E2FF/#33436B + 文字/图标 accent.b。
 */
/** 官方「停止生成」按钮：30dp 品牌色圆 + 12dp 白色圆角方块（M120 取证 f008.png）。 */
@Composable
private fun StopCircleButton(onStop: () -> Unit) {
    val colors = LocalDsColors.current
    Box(
        modifier = Modifier
            .size(DsSize.inputActionBox)
            .clip(CircleShape)
            .background(colors.brand)
            .clickable(onClick = onStop)
            .semantics { contentDescription = "停止生成" },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(12.dp).background(Color.White, RoundedCornerShape(3.dp)))
    }
}

@Composable
private fun ToolPill(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    lottieRes: Int,
    fallbackIconRes: Int,
    // M182：官方「智能搜索」地球墨迹 42px 高，ic_search_web 同尺寸只有 36px → 单独放大
    iconScale: Float = 1f,
) {
    val colors = LocalDsColors.current
    // 进入「修改输入」时官方会立刻聚焦并弹键盘
    val type = LocalDsType.current
    val contentColor = if (active) colors.brand else colors.textPrimary
    val composition by rememberLottieComposition(LottieCompositionSpec.RawRes(lottieRes))
    val progress = remember { Animatable(0f) }
    LaunchedEffect(active, composition) {
        val duration = composition?.duration?.toInt()?.takeIf { it > 0 } ?: 500
        progress.animateTo(
            targetValue = if (active) 1f else 0f,
            animationSpec = tween(durationMillis = duration, easing = LinearEasing),
        )
    }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // 官方 chip 按压：spring(1.0, 3800) 驱动约 4.2% 黑度叠加，不做 scale
    val press by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = spring(dampingRatio = 1.0f, stiffness = 3800f),
        label = "toolPillPress",
    )
    Surface(
        shape = RoundedCornerShape(percent = 50),
        // 颜色：图表强调色 / accent.c（浅色 #EDF3FE，深色 #333333）
        color = if (active) colors.chipSelectedBg else Color.Transparent,
        // color-usage.tsv: accent.d @  / colors.tsv #ededed @
        border = BorderStroke(1.dp, if (active) colors.chipSelectedBorder else colors.pillBorder),
        modifier = Modifier
            .height(DsSize.toolPillHeight)
            .clip(RoundedCornerShape(percent = 50))
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .drawWithContent {
                drawContent()
                if (press > 0f) {
                    drawRect(Color.Black.copy(alpha = 0.042f * press))
                }
            },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = DsSize.toolPillPaddingH),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(DsSize.toolPillIcon)) {
                val comp = composition
                if (comp != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(scaleX = iconScale, scaleY = iconScale)
                            .drawWithContent {
                                drawIntoCanvas { canvas ->
                                    val paint = Paint().apply {
                                        colorFilter = ColorFilter.tint(contentColor, BlendMode.SrcIn)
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
                        painter = painterResource(fallbackIconRes),
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(scaleX = iconScale, scaleY = iconScale),
                        colorFilter = ColorFilter.tint(contentColor),
                    )
                }
            }
            Spacer(Modifier.width(DsSize.toolPillGap))
            Text(
                text = label,
                style = type.toolPill,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Clip,
            )
        }
    }
}

private fun Color.toArgb(): Int = android.graphics.Color.argb(
    (alpha * 255).toInt(),
    (red * 255).toInt(),
    (green * 255).toInt(),
    (blue * 255).toInt(),
)

/** M430：输入卡上方的已选附件预览（图片缩略图 / 文件名胶囊，都带 ✕ 移除）。 */
@Composable
private fun AttachmentPreviewRow(
    attachments: List<com.ggchat.android.core.model.Attachment>,
    onRemove: (String) -> Unit,
 ) {
    val colors = LocalDsColors.current
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.foundation.layout.Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .horizontalScroll(androidx.compose.foundation.rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        attachments.forEach { a ->
            Box {
                if (a.isImage) {
                    val bmp = androidx.compose.runtime.remember(a.uri) {
                        runCatching {
                            val uri = android.net.Uri.parse(a.uri)
                            if (uri.scheme == "file") {
                                android.graphics.BitmapFactory.decodeFile(uri.path)
                            } else {
                                context.contentResolver.openInputStream(uri)
                                    ?.use { android.graphics.BitmapFactory.decodeStream(it) }
                            }
                        }.getOrNull()
                    }
                    if (bmp != null) {
                        androidx.compose.foundation.Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = a.name,
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            // M434：官方选中图片的预览是 ~88dp 圆角缩略图，之前 56dp 太小
                            modifier = Modifier
                                .size(88.dp)
                                .clip(RoundedCornerShape(12.dp)),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(88.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(colors.surfaceMuted),
                            contentAlignment = Alignment.Center,
                        ) {
                            androidx.compose.material3.Text(a.name.take(4), fontSize = 11.sp, color = colors.textSecondary)
                        }
                    }
                } else {
                    // M433：官方卡片 = 类型图标（40dp）+ 文件名 + 文件大小
                    androidx.compose.material3.Surface(
                        color = colors.surfaceMuted,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.height(64.dp),
                    ) {
                        androidx.compose.foundation.layout.Row(
                            modifier = Modifier.padding(start = 10.dp, end = 28.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Image(
                                painter = painterResource(FileIcons.iconFor(a.name, a.mime)),
                                contentDescription = null,
                                modifier = Modifier.size(40.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                androidx.compose.material3.Text(
                                    text = a.name.take(20),
                                    fontSize = 14.sp,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                )
                                androidx.compose.material3.Text(
                                    text = FileIcons.sizeLabel(a.size),
                                    fontSize = 11.sp,
                                    color = colors.textSecondary,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
                // ✕ 移除
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 6.dp, y = (-6).dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(colors.surface)
                        .clickable { onRemove(a.uri) },
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_close_outline_16),
                        contentDescription = "移除附件",
                        modifier = Modifier.size(12.dp),
                        colorFilter = ColorFilter.tint(colors.textSecondary),
                    )
                }
            }
        }
    }
}

/** M445：相册缩略图（官方 UploadPanelImage：80dp 方图 + 16dp 圆角 + 右上角 20dp 勾选框）。 */
@Composable
private fun UploadThumb(uri: android.net.Uri, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalDsColors.current
    val context = androidx.compose.ui.platform.LocalContext.current
    // M447：缩略图改成**后台解码 + 缩放 + 缓存**。
    // 之前是 remember { decodeStream(原图) }，在主线程解 4000×3000 的截图，滑动就卡。
    var bmp by remember(uri) { mutableStateOf(thumbCache.get(uri.toString())) }
    LaunchedEffect(uri) {
        if (bmp != null) return@LaunchedEffect
        val decoded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            decodeThumbnail(context, uri, 240)
        }
        if (decoded != null) {
            thumbCache.put(uri.toString(), decoded)
            bmp = decoded
        }
    }
    Box(modifier = Modifier.size(80.dp)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(2.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(colors.attachCardBg)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            if (bmp != null) {
                androidx.compose.foundation.Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "相册图片",
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            // M448：选中态图片整体压灰（官方选中就是灰的）；未选中保持原图
            val veil by androidx.compose.animation.animateColorAsState(
                targetValue = if (selected) Color.Black.copy(alpha = 0.30f) else Color.Transparent,
                animationSpec = androidx.compose.animation.core.spring(stiffness = 3800f),
                label = "thumbVeil",
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(16.dp))
                    .background(veil),
            )
        }
        // 勾选框：20dp 圆，右上角向左/向下各内移 6dp（官方 offset -6 / +6，圆有 4dp 溢出图片外）
        // M447：官方是「选中 = 纯白圆 + 深色勾」「未选中 = 灰色内圈 + 白色描边」（用户实测纠正）
        val fill by androidx.compose.animation.animateColorAsState(
            targetValue = if (selected) Color.White else Color.Black.copy(alpha = 0.28f),
            animationSpec = androidx.compose.animation.core.spring(stiffness = 3800f),
            label = "thumbFill",
        )
        val ring by androidx.compose.animation.animateColorAsState(
            targetValue = Color.White,
            animationSpec = androidx.compose.animation.core.spring(stiffness = 3800f),
            label = "thumbRing",
        )
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset(x = (-6).dp, y = 6.dp)
                .size(20.dp)
                .clip(CircleShape)
                .background(fill)
                .border(2.dp, ring, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Image(
                    painter = painterResource(R.drawable.ic_checked_filled_16),
                    contentDescription = "已选择",
                    modifier = Modifier.size(15.dp),
                    // M450：对勾加深（纯黑，官方就是深到接近黑）
                    colorFilter = ColorFilter.tint(androidx.compose.ui.graphics.Color(0xFF111111)),
                )
            }
        }
    }
}

/** 未选中时的 2dp 主题色描边（拆出来只是为了让上面的 then 可读）。 */
private fun loadRecentPhotos(context: android.content.Context, limit: Int): List<android.net.Uri> = runCatching {
    val collection = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val projection = arrayOf(android.provider.MediaStore.Images.Media._ID)
    val out = mutableListOf<android.net.Uri>()
    context.contentResolver.query(
        collection,
        projection,
        null,
        null,
        android.provider.MediaStore.Images.Media.DATE_ADDED + " DESC",
    )?.use { cursor ->
        // M445：官方分页 20，首屏先取 20 张
        while (cursor.moveToNext() && out.size < 20) {
            out += android.net.Uri.withAppendedPath(collection, cursor.getLong(0).toString())
        }
    }
    out
}.getOrDefault(emptyList())

/** M446：官方权限三态（xlb.a / xlb.b / xlb.c）。 */
private enum class PhotoAccess { ALL, NONE, SELECTED }

/** M446：官方 MediaStore 每页 20 张。 */
private const val PAGE_SIZE = 20

/** M447：缩略图内存缓存（滑动时不再反复解原图）。 */
private val thumbCache = android.util.LruCache<String, android.graphics.Bitmap>(64)

/** M447：按目标像素降采样解码（长边约 240px ≈ 80dp@3x），IO 线程调用。 */
private fun decodeThumbnail(
    context: android.content.Context,
    uri: android.net.Uri,
    targetPx: Int,
): android.graphics.Bitmap? = runCatching {
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use {
        android.graphics.BitmapFactory.decodeStream(it, null, bounds)
    }
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= targetPx && bounds.outHeight / (sample * 2) >= targetPx) {
        sample *= 2
    }
    val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
    context.contentResolver.openInputStream(uri)?.use {
        android.graphics.BitmapFactory.decodeStream(it, null, opts)
    }
}.getOrNull()

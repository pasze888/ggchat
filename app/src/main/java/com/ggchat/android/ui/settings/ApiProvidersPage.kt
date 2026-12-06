package com.ggchat.android.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ggchat.android.data.ApiProvider
import com.ggchat.android.data.ApiProviderStore
import com.ggchat.android.data.ProviderProtocol
import com.ggchat.android.data.ThinkingStyle
import com.ggchat.android.core.backend.mcloud.MCloudChatBackend
import com.ggchat.android.ui.components.DsTextField
import com.ggchat.android.ui.theme.LocalDsColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * OpenAI 兼容接口与 MCloud WebSocket 快速对话。
 *
 * 普通接口支持 /models 和双模型映射；MCloud 使用独立编辑器，避免调用不存在的 REST 模型接口。
 */
@Composable
fun ApiProvidersPage(onBack: () -> Unit, onToast: (String) -> Unit) {
    val context = LocalContext.current
    val store = remember { ApiProviderStore(context) }
    val settings = remember { com.ggchat.android.data.SettingsStore(context) }
    var toneEnabled by remember { mutableStateOf(settings.officialTone) }
    var showPresets by remember { mutableStateOf(false) }
    var providers by remember { mutableStateOf(store.load()) }
    var activeId by remember { mutableStateOf(store.activeId) }
    var editing by remember { mutableStateOf<ApiProvider?>(null) }
    val colors = LocalDsColors.current

    if (showPresets) {
        TonePresetPage(onBack = { showPresets = false }, onToast = onToast)
        return
    }
    SettingsSubScaffold(title = "第三方接口", onBack = onBack) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = "支持 OpenAI 兼容格式与 MCloud 快速对话。普通接口可自动读取 /models；" +
                "MCloud 使用 WebSocket，保存后自动启用。",
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = colors.textSecondary,
            modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
        )
        Spacer(Modifier.height(16.dp))
        // M490：API 官方近似模式（不碰 chat.deepseek.com）
        SubSectionLabel("官方风格（API 近似）")
        SubCard {

            SubRow("官方风格预设", "调整身份提示词与日期提醒", chevron = true) {
                showPresets = true
            }
        }
        Spacer(Modifier.height(28.dp))
        SubSectionLabel("当前使用")
        SubCard {
            SubRow(
                title = "DeepSeek 官方接口",
                value = if (activeId == null) "使用中" else "点此切换",
                chevron = false,
            ) {
                store.activeId = null
                activeId = null
                onToast("已切换到 DeepSeek 官方接口")
            }
            providers.forEach { p ->
                SubRow(
                    title = p.name.ifBlank { "未命名接口" },
                    value = if (p.id == activeId) "使用中" else "已配置",
                    chevron = false,
                ) {
                    editing = p
                }
            }
        }
        Spacer(Modifier.height(28.dp))
        SubSectionLabel("添加")
        SubCard {
            SubRow("添加第三方接口", "填地址和 Key，自动拉模型", icon = com.ggchat.android.R.drawable.ic_globe_language_regular) {
                editing = ApiProvider(
                    id = UUID.randomUUID().toString(),
                    name = "",
                    baseUrl = "",
                    apiKey = "",
                    thinkingStyle = ThinkingStyle.NONE,
                )
            }
            SubRow("添加 MCloud 快速对话", "Mobile Token + Device ID，WebSocket 流式对话") {
                editing = ApiProvider(
                    id = UUID.randomUUID().toString(),
                    name = "MCloud",
                    baseUrl = MCloudChatBackend.DEFAULT_ENDPOINT,
                    apiKey = "",
                    models = listOf(MCloudChatBackend.DEFAULT_MODEL),
                    fastModel = MCloudChatBackend.DEFAULT_MODEL,
                    expertModel = MCloudChatBackend.DEFAULT_MODEL,
                    protocol = ProviderProtocol.MCLOUD,
                    deviceId = newMCloudDeviceId(),
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    val target = editing
    if (target != null) {
        ProviderEditor(
            provider = target,
            canDelete = providers.any { it.id == target.id },
            onDismiss = { editing = null },
            onSave = { updated ->
                runCatching { store.upsert(updated) }.onSuccess {
                    // 保存成功后才启用；Keystore 失败不会留下无凭据的活跃配置。
                    store.activeId = updated.id
                    providers = store.load()
                    activeId = updated.id
                    editing = null
                    onToast("已保存并启用")
                }.onFailure {
                    onToast("保存失败：${it.message ?: "无法安全保存凭据"}")
                }
            },
            onDelete = {
                store.delete(target.id)
                if (store.activeId == target.id) store.activeId = null
                providers = store.load()
                activeId = store.activeId
                editing = null
                onToast("已删除")
            },
            onToast = onToast,
        )
    }
}

private val PRESETS = listOf(
    "DeepSeek 官方" to "https://api.deepseek.com/v1",
    "OpenAI" to "https://api.openai.com/v1",
    "OpenRouter" to "https://openrouter.ai/api/v1",
)

@Composable
private fun ProviderEditor(
    provider: ApiProvider,
    canDelete: Boolean,
    onDismiss: () -> Unit,
    onSave: (ApiProvider) -> Unit,
    onDelete: () -> Unit,
    onToast: (String) -> Unit,
) {
    if (provider.protocol == ProviderProtocol.MCLOUD) {
        MCloudProviderEditor(provider, canDelete, onDismiss, onSave, onDelete, onToast)
        return
    }
    val colors = LocalDsColors.current
    var name by remember { mutableStateOf(provider.name) }
    var baseUrl by remember { mutableStateOf(provider.baseUrl) }
    var apiKey by remember { mutableStateOf(provider.apiKey) }
    var models by remember { mutableStateOf(provider.models) }
    var fast by remember { mutableStateOf(provider.fastModel) }
    var expert by remember { mutableStateOf(provider.expertModel) }
    var style by remember { mutableStateOf(provider.thinkingStyle) }
    var status by remember { mutableStateOf("") }
    var statusIsError by remember { mutableStateOf(false) }
    var fetching by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf<String?>(null) } // "fast" / "expert"
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (provider.models.isEmpty() && provider.apiKey.isEmpty()) "添加接口" else "接口设置", fontSize = 17.sp) },
        text = {
            Column(Modifier.heightIn(max = 470.dp).verticalScroll(rememberScrollState())) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PRESETS.forEach { (label, url) ->
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            color = colors.brand,
                            modifier = Modifier
                                .clickable {
                                    baseUrl = url
                                    if (name.isBlank()) name = label
                                }
                                .padding(vertical = 6.dp, horizontal = 2.dp),
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                DsTextField(value = name, onValueChange = { name = it }, placeholder = "名称（如 OpenAI）")
                Spacer(Modifier.height(8.dp))
                DsTextField(value = baseUrl, onValueChange = { baseUrl = it }, placeholder = "Base URL（含 /v1）")
                Spacer(Modifier.height(8.dp))
                DsTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    placeholder = "API Key",
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = {
                            if (fetching) return@TextButton
                            if (baseUrl.isBlank()) {
                                status = "先填 Base URL"
                                statusIsError = true
                                return@TextButton
                            }
                            fetching = true
                            status = "正在拉取…"
                            statusIsError = false
                            scope.launch {
                                val r = withContext(Dispatchers.IO) {
                                    com.ggchat.android.core.backend.openai.ModelListApi.fetch(baseUrl, apiKey)
                                }
                                fetching = false
                                when (r) {
                                    is com.ggchat.android.core.backend.openai.ModelListApi.Result.Ok -> {
                                        models = r.models
                                        if (fast.isNullOrBlank() || fast !in r.models) fast = r.models.firstOrNull()
                                        if (expert.isNullOrBlank() || expert !in r.models) {
                                            expert = r.models.getOrNull(1) ?: fast
                                        }
                                        status = "已获取 ${r.models.size} 个模型"
                                        statusIsError = false
                                    }
                                    is com.ggchat.android.core.backend.openai.ModelListApi.Result.Error -> {
                                        status = "失败：${r.message}"
                                        statusIsError = true
                                    }
                                }
                            }
                        },
                    ) { Text(if (fetching) "拉取中…" else "拉取模型") }
                    Text(
                        status,
                        fontSize = 12.sp,
                        color = if (statusIsError) androidx.compose.ui.graphics.Color(0xFFEF4444) else colors.textSecondary,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(4.dp))
                PickRow("快速模式模型", fast) { picker = "fast" }
                PickRow("专家模式模型", expert) { picker = "expert" }
                Text(
                    "提示：第三方接口没有「智能搜索」——那是 DeepSeek 官方接口的功能。" +
                        "聊天页不会做任何提示，所以点开搜索也不会有联网结果。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(top = 6.dp),
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("思考参数", fontSize = 14.sp, color = colors.textPrimary)
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        Text(style.label, fontSize = 13.sp, color = colors.brand, modifier = Modifier.clickable { menu = true })
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            ThinkingStyle.entries.forEach { s ->
                                DropdownMenuItem(text = { Text(s.label, fontSize = 13.sp) }, onClick = {
                                    style = s
                                    menu = false
                                })
                            }
                        }
                    }
                }
                if (statusIsError && models.isEmpty()) {
                    Text("拉不到可以手动点下面的模型名输入", fontSize = 11.sp, color = colors.textSecondary)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (!baseUrl.startsWith("http")) {
                    onToast("Base URL 要以 http 开头")
                } else {
                    onSave(
                        provider.copy(
                            name = name.ifBlank { "第三方接口" },
                            baseUrl = baseUrl.trim(),
                            apiKey = apiKey.trim(),
                            models = models,
                            fastModel = fast,
                            expertModel = expert,
                            thinkingStyle = style,
                            thinkingSupported = style != ThinkingStyle.NONE,
                            lastFetchedAt = System.currentTimeMillis(),
                        ),
                    )
                }
            }) { Text("保存并启用") }
        },
        dismissButton = {
            Row {
                if (canDelete) {
                    TextButton(onClick = onDelete) { Text("删除") }
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )

    val p = picker
    if (p != null) {
        ModelPickerDialog(
            title = if (p == "fast") "快速模式模型" else "专家模式模型",
            models = models,
            onDismiss = { picker = null },
            onPick = { m ->
                if (p == "fast") fast = m else expert = m
                picker = null
            },
        )
    }
}

@Composable
private fun MCloudProviderEditor(
    provider: ApiProvider,
    canDelete: Boolean,
    onDismiss: () -> Unit,
    onSave: (ApiProvider) -> Unit,
    onDelete: () -> Unit,
    onToast: (String) -> Unit,
) {
    val colors = LocalDsColors.current
    var name by remember { mutableStateOf(provider.name.ifBlank { "MCloud" }) }
    var token by remember { mutableStateOf(provider.apiKey) }
    var deviceId by remember { mutableStateOf(provider.deviceId.ifBlank { newMCloudDeviceId() }) }
    var model by remember { mutableStateOf(provider.fastModel ?: MCloudChatBackend.DEFAULT_MODEL) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("MCloud 快速对话", fontSize = 17.sp) },
        text = {
            Column(Modifier.heightIn(max = 470.dp).verticalScroll(rememberScrollState())) {
                Text(
                    MCloudChatBackend.DEFAULT_ENDPOINT,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = colors.textSecondary,
                )
                Spacer(Modifier.height(10.dp))
                DsTextField(value = name, onValueChange = { name = it }, placeholder = "名称")
                Spacer(Modifier.height(8.dp))
                DsTextField(
                    value = token,
                    onValueChange = { token = it },
                    placeholder = "Mobile Token（可带 Basic 前缀）",
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                )
                Spacer(Modifier.height(8.dp))
                DsTextField(value = deviceId, onValueChange = { deviceId = it }, placeholder = "Device ID")
                TextButton(onClick = { deviceId = newMCloudDeviceId() }) { Text("重新生成 Device ID") }
                DsTextField(value = model, onValueChange = { model = it }, placeholder = "模型代码")
                Text(
                    "Token 使用 Android Keystore 加密保存，不包含在备份中。支持纯文本、服务端续聊、" +
                        "深度思考和智能搜索；暂不支持附件、MCP 与继续生成。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val normalizedToken = token.trim().removePrefix("Basic ").trim()
                val effectiveDeviceId = deviceId.trim().ifBlank { newMCloudDeviceId() }
                val modelCode = model.trim()
                when {
                    normalizedToken.isEmpty() -> onToast("请填写 MCloud Mobile Token")
                    modelCode.isEmpty() -> onToast("请填写模型代码")
                    else -> onSave(
                        provider.copy(
                            name = name.trim().ifBlank { "MCloud" },
                            baseUrl = MCloudChatBackend.DEFAULT_ENDPOINT,
                            apiKey = normalizedToken,
                            models = listOf(modelCode),
                            fastModel = modelCode,
                            expertModel = modelCode,
                            reasoningModels = setOf(modelCode),
                            visionModels = emptySet(),
                            thinkingSupported = false,
                            serverToolsSupported = false,
                            thinkingStyle = ThinkingStyle.NONE,
                            protocol = ProviderProtocol.MCLOUD,
                            deviceId = effectiveDeviceId,
                            lastFetchedAt = 0L,
                        ),
                    )
                }
            }) { Text("保存并启用") }
        },
        dismissButton = {
            Row {
                if (canDelete) TextButton(onClick = onDelete) { Text("删除") }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )
}

private fun newMCloudDeviceId(): String = UUID.randomUUID().toString().replace("-", "").uppercase()

@Composable
private fun PickRow(label: String, value: String?, onClick: () -> Unit) {
    val colors = LocalDsColors.current
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 14.sp, color = colors.textPrimary)
        Text(value ?: "去选择", fontSize = 14.sp, color = colors.brand)
    }
}

/** M475：模型选择弹窗——带搜索 + 手动输入，模型多也不难找。 */
@Composable
private fun ModelPickerDialog(
    title: String,
    models: List<String>,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    val colors = LocalDsColors.current
    var query by remember { mutableStateOf("") }
    var manual by remember { mutableStateOf("") }
    val filtered = remember(query, models) {
        if (query.isBlank()) models else models.filter { it.contains(query, ignoreCase = true) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontSize = 17.sp) },
        text = {
            Column {
                if (models.isNotEmpty()) {
                    DsTextField(value = query, onValueChange = { query = it }, placeholder = "搜索模型")
                    Spacer(Modifier.height(8.dp))
                    Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                        filtered.forEach { m ->
                            Text(
                                text = m,
                                fontSize = 14.sp,
                                color = colors.textPrimary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onPick(m) }
                                    .padding(vertical = 10.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("或手动输入模型 ID", fontSize = 12.sp, color = colors.textSecondary)
                    DsTextField(value = manual, onValueChange = { manual = it }, placeholder = "例如 gpt-4o-mini")
                } else {
                    Text("还没拉到模型，直接填模型 ID：", fontSize = 13.sp, color = colors.textSecondary)
                    Spacer(Modifier.height(8.dp))
                    DsTextField(value = manual, onValueChange = { manual = it }, placeholder = "模型 ID")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val v = manual.trim()
                if (v.isNotEmpty()) onPick(v) else if (filtered.isNotEmpty()) onPick(filtered.first())
            }) { Text("确定") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

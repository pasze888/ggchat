package com.ggchat.android.ui.settings

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Switch
import com.ggchat.android.ui.components.DsSwitch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ggchat.android.data.BackupManager
import com.ggchat.android.ui.theme.LocalDsColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * M647：备份与还原。
 *
 * 设计目标（用户要求）：**可以按项选择备份什么**。
 *
 * - 默认勾选：会话历史 / 预设 / 设置 / MCP 配置；
 * - 默认不勾：API 供应商与密钥（敏感）、附件文件（体积大）；
 * - 产物：`.ggbak`（其实就是 zip，见 `BackupManager`）；
 * - 还原后提示需要重启（SharedPreferences 是进程内缓存，写文件不会立刻反映到运行时）。
 */
@Composable
fun BackupPage(onBack: () -> Unit, onToast: (String) -> Unit) {
    val colors = LocalDsColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var sessions by remember { mutableStateOf(true) }
    var presets by remember { mutableStateOf(true) }
    var settings by remember { mutableStateOf(true) }
    var mcp by remember { mutableStateOf(true) }
    var providers by remember { mutableStateOf(false) }
    var attachments by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    fun selection() = BackupManager.Selection(
        sessions = sessions,
        presets = presets,
        settings = settings,
        mcp = mcp,
        providers = providers,
        attachments = attachments,
    )

    val createDoc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val sel = selection()
        if (sel.isEmpty()) {
            onToast("至少选择一项再导出")
            return@rememberLauncherForActivityResult
        }
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        BackupManager.export(context, out, sel)
                    } ?: error("无法写入所选文件")
                }
            }
            busy = false
            result.onSuccess { count -> onToast("已导出 ${sel.labels().size} 项（$count 个条目）") }
                .onFailure { onToast("导出失败：${it.message}") }
        }
    }

    val openDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        BackupManager.restore(context, input)
                    } ?: error("无法读取所选文件")
                }
            }
            busy = false
            result.onSuccess { r ->
                if (r.restored.isEmpty()) {
                    onToast("备份里没有可还原的内容")
                } else {
                    onToast(
                        "已还原：${r.restored.joinToString("、")}" +
                            if (r.needsRestart) "（重启应用后生效）" else "",
                    )
                }
            }.onFailure { onToast("还原失败：${it.message}") }
        }
    }

    SettingsSubScaffold(title = "备份与还原", onBack = onBack) {
        Spacer(Modifier.height(8.dp))
        SubCard {
            Text(
                "选择要备份的内容",
                fontSize = 13.sp,
                color = colors.textSecondary,
                modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
            )
            CheckRow("会话历史（含消息）", sessions) { sessions = it }
            CheckRow("预设（人设 / 采样参数）", presets) { presets = it }
            CheckRow("应用设置", settings) { settings = it }
            CheckRow("MCP 配置", mcp) { mcp = it }
            CheckRow("API 供应商与密钥 / 平台登录（敏感；不含 MCloud Token）", providers) { providers = it }
            CheckRow("附件文件（体积大）", attachments) { attachments = it }
        }

        Spacer(Modifier.height(28.dp))
        SubCard {
            SubRow("导出备份") {
                if (busy) return@SubRow
                val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
                createDoc.launch("ggchat-backup-$stamp.${BackupManager.EXTENSION}")
            }
            SubRow("从备份还原") {
                if (busy) return@SubRow
                openDoc.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            "说明：备份文件不加密，含密钥时请自行妥善保管。\n" +
                "还原会覆盖同名数据；设置与预设类改动需要重启应用后生效。",
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = colors.textSecondary,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
    }
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val colors = LocalDsColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .padding(start = 16.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(label, fontSize = 15.sp, color = colors.textPrimary)
        }
        DsSwitch(checked = checked, onCheckedChange = onChange)
    }
}

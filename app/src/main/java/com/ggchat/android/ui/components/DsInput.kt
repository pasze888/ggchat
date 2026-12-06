package com.ggchat.android.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ggchat.android.R
import com.ggchat.android.ui.theme.DsComponentType
import com.ggchat.android.ui.theme.LocalDsColors

/** 原版 authv2/AppTextField 的 2.75 版本（placeholder 16/400、8dp 圆角、surfaceMuted）。 */
@Composable
fun DsTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    val colors = LocalDsColors.current
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = colors.surfaceMuted,
        border = BorderStroke(1.dp, colors.borderMuted),
        modifier = modifier.fillMaxWidth(),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            textStyle = DsComponentType.authPlaceholder.copy(color = colors.textPrimary),
            cursorBrush = SolidColor(colors.brand),
            keyboardOptions = keyboardOptions,
            visualTransformation = visualTransformation,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) {
                        Text(placeholder, style = DsComponentType.authPlaceholder, color = colors.textTertiary)
                    }
                    inner()
                }
            },
        )
    }
}

/** 原版 AppCheckbox 的 2.75 版本。 */
@Composable
fun DsCheckbox(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalDsColors.current
    Row(
        modifier = modifier.clickable { onCheckedChange(!checked) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(if (checked) colors.brand else colors.surfaceMuted),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Image(
                    painter = painterResource(R.drawable.ic_checked_filled_16),
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    colorFilter = ColorFilter.tint(Color.White),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(label, style = DsComponentType.onboarding, color = colors.textPrimary)
    }
}

/** 原版 AppBanner 的 2.75 版本。 */
@Composable
fun DsBanner(text: String, modifier: Modifier = Modifier) {
    val colors = LocalDsColors.current
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = colors.accentMuted,
        modifier = modifier.fillMaxWidth(),
    ) {
        Text(
            text = text,
            style = DsComponentType.appAlertDescription,
            color = colors.textPrimary,
            modifier = Modifier.padding(12.dp),
        )
    }
}

/** 原版 AppSnackbarHost 的 2.75 版本。 */
@Composable
fun DsSnackbar(message: String, modifier: Modifier = Modifier) {
    val colors = LocalDsColors.current
    Surface(
        // 官方 toast 实测：深色胶囊、圆角≈13–15dp、内边距 20×14、15sp 白字（用户截图 + re/orig_update_toast.png）
        shape = RoundedCornerShape(14.dp),
        color = colors.toastBg,
        modifier = modifier,
    ) {
        Text(
            text = message,
            // 官方文字宽 280px（7 字）→ 15sp；我们 16sp 时是 301px（用户两张截图逐像素量）
            style = androidx.compose.ui.text.TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
            color = colors.pageBg,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
        )
    }
}

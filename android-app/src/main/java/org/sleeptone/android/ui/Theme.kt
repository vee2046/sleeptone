package org.sleeptone.android.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

// 夜间使用的 App，深色是刚需：睡前在床边看，亮屏刺眼。
val Background = Color(0xFF0E1116)
val Surface = Color(0xFF171B22)
val SurfaceVariant = Color(0xFF212734)
val Primary = Color(0xFF7C9CFF)
val OnBackground = Color(0xFFE6E9EF)
val OnSurfaceVariant = Color(0xFF9AA3B2)
val Outline = Color(0xFF39414F)
val Good = Color(0xFF4ADE80)
val Fair = Color(0xFFFBBF24)
val Poor = Color(0xFFF87171)

private val SleepToneColors = darkColorScheme(
    primary = Primary,
    onPrimary = Color(0xFF0B1020),
    secondary = Good,
    onSecondary = Color(0xFF05210F),
    background = Background,
    onBackground = OnBackground,
    surface = Surface,
    onSurface = OnBackground,
    surfaceVariant = SurfaceVariant,
    onSurfaceVariant = OnSurfaceVariant,
    error = Poor,
    onError = Color(0xFF2A0A0A),
    outline = Outline
)

/**
 * 排版规则：
 * - 正文 15–16 sp，行高 1.6–1.75
 * - 中西文之间留 0.15 em 间距，中文连排才不会挤成一团
 */
private val SleepToneTypography = Typography(
    displayLarge = TextStyle(
        fontSize = 54.sp,
        lineHeight = 58.sp,
        fontWeight = FontWeight.Light,
        letterSpacing = (-0.02).em
    ),
    headlineSmall = TextStyle(
        fontSize = 22.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.05.em
    ),
    titleMedium = TextStyle(
        fontSize = 17.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.1.em
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 27.sp,
        letterSpacing = 0.15.em
    ),
    bodyMedium = TextStyle(
        fontSize = 15.sp,
        lineHeight = 25.sp,
        letterSpacing = 0.15.em
    ),
    bodySmall = TextStyle(
        fontSize = 13.sp,
        lineHeight = 21.sp,
        letterSpacing = 0.15.em
    ),
    labelLarge = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.1.em
    )
)

@Composable
fun SleepToneTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SleepToneColors,
        typography = SleepToneTypography,
        content = content
    )
}

/** BI 等级对应的颜色 */
fun biColor(bi: Int?): Color = when {
    bi == null -> Outline
    bi >= 85 -> Good
    bi >= 70 -> Primary
    bi >= 50 -> Fair
    else -> Poor
}

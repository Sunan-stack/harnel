package com.hermes.mobile.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * 原生页面（启动等待、安装向导、日志）的配色，统一为 DeepSeek 的蓝白风格：
 * 品牌蓝 #4D6BFE 做主色与强调，白/浅蓝灰做背景与面板，深蓝黑做文字。
 */
object HermesColors {
    /** DeepSeek 品牌蓝。 */
    val Brand = Color(0xFF4D6BFE)
    val BrandDeep = Color(0xFF3A55E0)

    /** 页面底色：纯白。 */
    val Background = Color(0xFFFFFFFF)

    val TextPrimary = Color(0xFF1A2130)
    val TextSecondary = Color(0xFF4E5A6E)
    val TextTertiary = Color(0xFF8792A6)
    val TextDisabled = Color(0xFFB4BCCB)
    val TextOnAccent = Color(0xFFFFFFFF)

    val Card = Color(0xFFF7F9FC)
    val Secondary = Color(0xFFEEF2FA)
    val Muted = Color(0xFFE8EDF7)
    val AccentContainer = Color(0xFFE8EEFF)

    val Border = Color(0xFFE3E8F2)
    val BorderStrong = Color(0xFFCBD4E4)
    val Divider = Color(0xFFEDF0F6)

    val Destructive = Color(0xFFE5484D)
    val Success = Color(0xFF12A150)
}

/** 等宽字体：日志、路径、工具参数。 */
val MonoFamily = FontFamily.Monospace

/** 标题与徽章文字：系统无衬线 + 半粗。 */
fun chromeStyle(
    size: TextUnit,
    weight: FontWeight = FontWeight.SemiBold,
    tracking: Double = 0.01,
): TextStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = weight,
    fontSize = size,
    letterSpacing = (size.value * tracking).sp,
)

private val HermesTypography = Typography(
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 22.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 18.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 24.sp,
    ),
    labelLarge = chromeStyle(14.sp),
    labelMedium = chromeStyle(12.sp),
    labelSmall = chromeStyle(11.sp, FontWeight.Medium),
)

private val HermesLight = lightColorScheme(
    primary = HermesColors.Brand,
    onPrimary = HermesColors.TextOnAccent,
    primaryContainer = HermesColors.AccentContainer,
    onPrimaryContainer = HermesColors.TextPrimary,
    secondary = HermesColors.BrandDeep,
    onSecondary = HermesColors.TextOnAccent,
    secondaryContainer = HermesColors.Secondary,
    onSecondaryContainer = HermesColors.TextPrimary,
    background = HermesColors.Background,
    onBackground = HermesColors.TextPrimary,
    surface = HermesColors.Card,
    onSurface = HermesColors.TextPrimary,
    surfaceVariant = HermesColors.Muted,
    onSurfaceVariant = HermesColors.TextSecondary,
    outline = HermesColors.Border,
    outlineVariant = HermesColors.Divider,
    error = HermesColors.Destructive,
    onError = Color.White,
)

@Composable
fun HermesTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = HermesLight,
        typography = HermesTypography,
        content = content,
    )
}

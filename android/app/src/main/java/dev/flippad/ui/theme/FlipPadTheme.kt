package dev.flippad.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object FlipPadColors {
    val BgObsidian = Color(0xFF09090C)
    val SurfaceCharcoal = Color(0xFF121217)
    val SurfaceRaised = Color(0xFF181820)
    val KeycapElevated = Color(0xFF1F1F28)
    val KeycapPressed = Color(0xFF2E1C0B)
    val BorderHairline = Color(0xFF262632)
    val BorderStrong = Color(0xFF403A33)
    val SpecularTop = Color(0x14FFFFFF)

    val FlipperOrange = Color(0xFFFF8C00)
    val FlipperAmber = Color(0xFFFFB347)
    val FlipperDim = Color(0xFF7A4400)
    val FlipperWash = Color(0xFF241506)

    val TextPrimary = Color(0xFFF6F4EE)
    val TextMuted = Color(0xFF9A9792)
    val TextDark = Color(0xFF09090C)

    val StatusGreen = Color(0xFF34E87E)
    val StatusRed = Color(0xFFFF5255)
    val StatusCyan = Color(0xFF38C8F5)
    val StatusYellow = Color(0xFFFFCA47)
    val StatusPink = Color(0xFFFF7CC8)
    val ErrorWash = Color(0xFF281214)
    val OledScrim = Color(0xF5000000)
    val TrackpadDish = Color(0xFF0E0E13)
    val TrackpadGroove = Color(0xFF23232E)
    val EditGridDot = Color(0xFF3B3630)
}

private val FlipPadDarkColorScheme = darkColorScheme(
    primary = FlipPadColors.FlipperOrange,
    onPrimary = FlipPadColors.TextDark,
    primaryContainer = FlipPadColors.FlipperWash,
    onPrimaryContainer = FlipPadColors.FlipperAmber,
    secondary = FlipPadColors.FlipperAmber,
    onSecondary = FlipPadColors.TextDark,
    secondaryContainer = FlipPadColors.KeycapElevated,
    onSecondaryContainer = FlipPadColors.TextPrimary,
    tertiary = FlipPadColors.StatusCyan,
    onTertiary = FlipPadColors.TextDark,
    background = FlipPadColors.BgObsidian,
    onBackground = FlipPadColors.TextPrimary,
    surface = FlipPadColors.SurfaceCharcoal,
    onSurface = FlipPadColors.TextPrimary,
    surfaceVariant = FlipPadColors.KeycapElevated,
    onSurfaceVariant = FlipPadColors.TextMuted,
    outline = FlipPadColors.BorderHairline,
    outlineVariant = FlipPadColors.BorderStrong,
    error = FlipPadColors.StatusRed,
    onError = FlipPadColors.TextPrimary,
)

val FlipPadTypography = Typography(
    titleLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.8.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 13.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.8.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.9.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 17.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 11.sp,
        lineHeight = 14.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 12.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.6.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        fontSize = 10.sp,
        lineHeight = 12.sp,
        letterSpacing = 0.7.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 9.sp,
        lineHeight = 11.sp,
        letterSpacing = 0.5.sp,
    ),
)

private val FlipPadShapes = Shapes(
    extraSmall = RoundedCornerShape(3.dp),
    small = RoundedCornerShape(5.dp),
    medium = RoundedCornerShape(7.dp),
    large = RoundedCornerShape(10.dp),
    extraLarge = RoundedCornerShape(12.dp),
)

@Composable
fun FlipPadTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = FlipPadDarkColorScheme,
        typography = FlipPadTypography,
        shapes = FlipPadShapes,
        content = content,
    )
}

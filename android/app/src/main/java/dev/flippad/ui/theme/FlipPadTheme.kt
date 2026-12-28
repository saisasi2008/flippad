package dev.flippad.ui.theme

import android.animation.ValueAnimator
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flippad.R

/**
 * Self-hosted OFL-1.1 static TTF families (zero external CDN requests, reliable on API 28+).
 */
val HankenGroteskFamily = FontFamily(
    Font(R.font.hanken_grotesk_light, FontWeight.Light),
    Font(R.font.hanken_grotesk_regular, FontWeight.Normal),
    Font(R.font.hanken_grotesk_medium, FontWeight.Medium),
    Font(R.font.hanken_grotesk_semibold, FontWeight.SemiBold),
    Font(R.font.hanken_grotesk_semibold, FontWeight.Bold),
    Font(R.font.hanken_grotesk_semibold, FontWeight.Black),
)

val RedHatMonoFamily = FontFamily(
    Font(R.font.red_hat_mono_regular, FontWeight.Normal),
    Font(R.font.red_hat_mono_medium, FontWeight.Medium),
    Font(R.font.red_hat_mono_medium, FontWeight.SemiBold),
    Font(R.font.red_hat_mono_medium, FontWeight.Bold),
    Font(R.font.red_hat_mono_medium, FontWeight.Black),
)

/**
 * Riotters `meris lvx` anodized instrument palette.
 * Contrast pairs are WCAG 2.1 verified in docs/design-system-meris.md.
 */
object FlipPadColors {
    // Studio Backdrop & Anodized Aluminum Chassis
    val StudioBg = Color(0xFFE8EAE8)
    val StudioBgEdge = Color(0xFFDDE0DD)
    val ChassisTop = Color(0xFFCACCC7)
    val ChassisMid = Color(0xFFC4C6C1)
    val ChassisBot = Color(0xFFBFC1BC)
    val ChassisChannel = Color(0xFF16181A)
    val SpecularTop = Color(0x94FFFFFF)
    val BevelLow = Color(0x3D111214)

    // Modular Ceramic Sub-Panels
    val CeramicHi = Color(0xFFF7F7F5)
    val Ceramic = Color(0xFFF4F4F1)
    val CeramicLo = Color(0xFFF1F1EE)
    val CeramicWell = Color(0xFFE6E7E3)
    val CeramicEdgeHi = Color(0xD9FFFFFF)
    val CeramicEdgeLo = Color(0x1F111214)

    // Recessed OLED Glass Cavity (zero neon borders)
    val OledVoid = Color(0xFF0C0D10)
    val OledBg = Color(0xFF101114)
    val OledSheen = Color(0xFF17181C)
    val OledDotOff = Color(0xFF22252A)
    val OledDotLit = Color(0xFFEFEFE9)
    val OledStroke = Color(0x6EF2F2EE)

    // Ink on Ceramic / Aluminum (WCAG AA/AAA)
    val InkPrimary = Color(0xFF161719)      // 16.28:1 on #F4F4F1
    val InkLabel = Color(0xFF333538)        // 11.16:1 on #F4F4F1
    val InkSecondary = Color(0xFF4E5154)    //  7.25:1 on #F4F4F1
    val InkMuted = Color(0xFF595C5F)        //  6.11:1 on #F4F4F1
    val InkSilkscreen = Color(0xFF4B4E50)   //  7.61:1 on #F4F4F1
    val InkEngraved = Color(0xFF434642)     //  5.27:1 on #BFC1BC
    val HairlineRule = Color(0x6B4B4E50)
    val DetentDotOff = Color(0xFF9A9D99)
    val DetentRingWell = Color(0xFFE2E3DF)
    val KnobChamfer = Color(0xFF232528)

    // Ink on OLED Cavity (WCAG AA/AAA)
    val OledInk = Color(0xFFF2F2EE)          // 16.82:1 on #101114
    val OledInkSecondary = Color(0xFFC5C7C4) // 11.09:1 on #101114
    val OledMicro = Color(0xFF9B9E9D)        //  6.99:1 on #101114
    val OledAmber = Color(0xFFFF844D)        //  7.79:1 on #101114

    // Incandescent Amber-Orange LED Jewel (NEVER use LedAmberCore as text on ceramic!)
    val LedAmberCore = Color(0xFFFF5A1A)     // LED jewel core + OLED peak dot ONLY
    val LedAmberRim = Color(0xFFC93D00)
    val LedAmberSpec = Color(0xFFFFBF75)
    val LedOff = Color(0xFFAEB0AD)
    val LedOffRing = Color(0xFF747775)
    val AmberInkCeramic = Color(0xFFB83800)  //  5.29:1 AA text/badge on #F4F4F1
    val AmberFillCeramic = Color(0xFFB83800) //  5.83:1 with #FFFFFF text
    val AmberWashCeramic = Color(0xFFF6E7DF)

    // Semantic Status (Ceramic & OLED variants)
    val StatusOkCeramic = Color(0xFF126A39)   //  6.06:1 on #F4F4F1
    val StatusOkOled = Color(0xFF4ADE80)      // 10.83:1 on #101114
    val StatusWarnCeramic = Color(0xFF8F4A00) //  6.05:1 on #F4F4F1
    val StatusWarnOled = Color(0xFFFFB84D)    // 10.98:1 on #101114
    val StatusErrCeramic = Color(0xFFB22026)  //  6.09:1 on #F4F4F1
    val StatusErrOled = Color(0xFFFF6B6E)     //  6.81:1 on #101114
    val StatusErrWashCeramic = Color(0xFFF6E5E6)
    val StatusCyanCeramic = Color(0xFF0B627E) //  6.22:1 on #F4F4F1
    val StatusCyanOled = Color(0xFF67D4F5)    // 11.07:1 on #101114

    // Brushed Steel Footswitch & Spun Metal
    val SteelOuter = Color(0xFF1D1F22)
    val SteelBevelHi = Color(0xFFDFE1DD)
    val SteelBevelLo = Color(0xFF9EA19C)
    val SteelCapHi = Color(0xFFECEEEB)
    val SteelCapLo = Color(0xFFCFD2CD)
    val SpunDark = Color(0xFF141619)
    val SpunLobe = Color(0xFF4D5258)
    val SpunLobeHi = Color(0xFF5A6066)
    val SpunNotch = Color(0xFFF4F4F1)

    // Night OLED Dim Mode Scrim (preserved for bedside/dark-room play)
    val OledDimScrim = Color(0xF7050507)
    val OledDimText = Color(0xFFC26438) // >= 4.5:1 on #050507 while preserving warm night dim hue

    // Semantic aliases used inside gamepad widgets (tuned for anodized silver/ceramic canvas)
    val GameXboxA = Color(0xFF126A39)
    val GameXboxB = Color(0xFFB22026)
    val GameXboxX = Color(0xFF0B627E)
    val GameXboxY = Color(0xFF8F4A00)
    val GamePsPink = Color(0xFF9C2F6A)
    val OnAmberFill = Color(0xFFFFFFFF)
    val OnDarkCap = Color(0xFFF4F4F1)
}

object FlipPadMotion {
    val EaseOutMech = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
    val EaseOutSnappy = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
    val EaseLedFall = CubicBezierEasing(0.25f, 0.46f, 0.45f, 0.94f)

    val SwitchPressSpec = tween<Float>(durationMillis = 55, easing = EaseOutSnappy)
    val SwitchReleaseSpec = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMedium,
    )
    val DetentSnapSpec = spring<Float>(
        dampingRatio = 0.88f,
        stiffness = 2600f,
    )
    val LedOnSpec = tween<Float>(durationMillis = 35, easing = EaseOutSnappy)
    val LedOffSpec = tween<Float>(durationMillis = 180, easing = EaseLedFall)
    val OledSwapSpec = tween<Float>(durationMillis = 180, easing = EaseOutMech)
    val SheetInSpec = tween<Float>(durationMillis = 220, easing = EaseOutMech)
    val SheetOutSpec = tween<Float>(durationMillis = 140, easing = EaseOutMech)
}

val LocalReducedMotion = staticCompositionLocalOf { false }

private val FlipPadLightColorScheme = lightColorScheme(
    primary = FlipPadColors.AmberFillCeramic,
    onPrimary = FlipPadColors.OnAmberFill,
    primaryContainer = FlipPadColors.AmberWashCeramic,
    onPrimaryContainer = FlipPadColors.AmberInkCeramic,
    secondary = FlipPadColors.InkPrimary,
    onSecondary = FlipPadColors.OledInk,
    secondaryContainer = FlipPadColors.CeramicWell,
    onSecondaryContainer = FlipPadColors.InkPrimary,
    tertiary = FlipPadColors.StatusCyanCeramic,
    onTertiary = Color.White,
    background = FlipPadColors.StudioBg,
    onBackground = FlipPadColors.InkPrimary,
    surface = FlipPadColors.Ceramic,
    onSurface = FlipPadColors.InkPrimary,
    surfaceVariant = FlipPadColors.CeramicLo,
    onSurfaceVariant = FlipPadColors.InkSecondary,
    outline = FlipPadColors.HairlineRule,
    outlineVariant = FlipPadColors.BevelLow,
    error = FlipPadColors.StatusErrCeramic,
    onError = Color.White,
)

val FlipPadTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = HankenGroteskFamily,
        fontWeight = FontWeight.Light,
        fontSize = 28.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.5).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = HankenGroteskFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 18.sp,
        lineHeight = 22.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = HankenGroteskFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 18.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = HankenGroteskFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.5.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = HankenGroteskFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp,
        lineHeight = 18.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = HankenGroteskFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = RedHatMonoFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.25.sp,
        fontFeatureSettings = "tnum",
    ),
    labelMedium = TextStyle(
        fontFamily = HankenGroteskFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.45.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = RedHatMonoFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 10.5.sp,
        lineHeight = 13.sp,
        letterSpacing = 0.2.sp,
        fontFeatureSettings = "tnum",
    ),
)

private val FlipPadShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(14.dp),
)

@Composable
fun rememberSystemReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            val scale = Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.TRANSITION_ANIMATION_SCALE,
                1f,
            )
            scale == 0f || !ValueAnimator.areAnimatorsEnabled()
        }.getOrDefault(false)
    }
}

@Composable
fun FlipPadTheme(content: @Composable () -> Unit) {
    val reducedMotion = rememberSystemReducedMotion()
    CompositionLocalProvider(LocalReducedMotion provides reducedMotion) {
        MaterialTheme(
            colorScheme = FlipPadLightColorScheme,
            typography = FlipPadTypography,
            shapes = FlipPadShapes,
            content = content,
        )
    }
}

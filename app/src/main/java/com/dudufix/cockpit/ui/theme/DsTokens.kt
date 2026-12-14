package com.dudufix.cockpit.ui.theme

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 3-tier design tokens resolved from DTCG JSON token files.
 * Every color, size, spacing, radius, and duration originates here.
 */
object PaletteTokens {
    val Gray50 = Color(0xFFF9FAFB)
    val Gray100 = Color(0xFFF3F4F6)
    val Gray200 = Color(0xFFE5E7EB)
    val Gray300 = Color(0xFFD1D5DB)
    val Gray400 = Color(0xFF9CA3AF)
    val Gray500 = Color(0xFF6B7280)
    val Gray600 = Color(0xFF4B5563)
    val Gray700 = Color(0xFF374151)
    val Gray800 = Color(0xFF1F2937)
    val Gray900 = Color(0xFF111827)
    val Gray950 = Color(0xFF030712)

    val Blue50 = Color(0xFFEFF6FF)
    val Blue200 = Color(0xFFBFDBFE)
    val Blue300 = Color(0xFF93C5FD)
    val Blue400 = Color(0xFF60A5FA)
    val Blue600 = Color(0xFF2563EB)
    val Blue700 = Color(0xFF1D4ED8)
    val Blue800 = Color(0xFF1E40AF)
    val Blue900 = Color(0xFF1E3A8A)

    val Green50 = Color(0xFFF0FDF4)
    val Green300 = Color(0xFF86EFAC)
    val Green400 = Color(0xFF4ADE80)
    val Green700 = Color(0xFF15803D)
    val Green800 = Color(0xFF166534)
    val Green950 = Color(0xFF052E16)

    val Amber50 = Color(0xFFFFFBEB)
    val Amber300 = Color(0xFFFCD34D)
    val Amber400 = Color(0xFFFBBF24)
    val Amber700 = Color(0xFFB45309)
    val Amber800 = Color(0xFF92400E)
    val Amber950 = Color(0xFF451A03)

    val Red50 = Color(0xFFFEF2F2)
    val Red300 = Color(0xFFFCA5A5)
    val Red400 = Color(0xFFF87171)
    val Red600 = Color(0xFFDC2626)
    val Red700 = Color(0xFFB91C1C)
    val Red800 = Color(0xFF991B1B)
    val Red950 = Color(0xFF450A0A)

    val White = Color(0xFFFFFFFF)
}

@Immutable
data class DsTokens(
    val space1: Dp = 4.dp,
    val space2: Dp = 8.dp,
    val space3: Dp = 12.dp,
    val space4: Dp = 16.dp,
    val space5: Dp = 20.dp,
    val space6: Dp = 24.dp,
    val controlSm: Dp = 36.dp,
    val controlMd: Dp = 44.dp,
    val controlLg: Dp = 52.dp,
    val iconSm: Dp = 16.dp,
    val iconMd: Dp = 20.dp,
    val iconLg: Dp = 24.dp,
    val settingsNavWidth: Dp = 176.dp,
    val qrBoxSize: Dp = 200.dp,
    val qrSurface: Color = PaletteTokens.White,
    val qrModule: Color = PaletteTokens.Gray950,
    val radiusSm: Dp = 4.dp,
    val radiusButton: Dp = 6.dp,
    val radiusCard: Dp = 8.dp,
    val radiusStage: Dp = 12.dp,
    val borderThin: Dp = 1.dp,
    val borderMedium: Dp = 2.dp,
    val opacityDisabled: Float = 0.5f,
    val motionFastMillis: Int = 120,
    val motionBaseMillis: Int = 200,
    val reducedMotion: Boolean = false,
    val surfacePage: Color,
    val surfaceCard: Color,
    val surfaceRaised: Color,
    val surfaceDisabled: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textDisabled: Color,
    val textOnAction: Color,
    val textLink: Color,
    val borderDefault: Color,
    val borderStrong: Color,
    val borderFocus: Color,
    val actionPrimary: Color,
    val actionSecondary: Color,
    val actionDestructive: Color,
    val selectedBg: Color,
    val selectedBorder: Color,
    val successBg: Color,
    val successText: Color,
    val successBorder: Color,
    val successIcon: Color,
    val warningBg: Color,
    val warningText: Color,
    val warningBorder: Color,
    val warningIcon: Color,
    val errorBg: Color,
    val errorText: Color,
    val errorBorder: Color,
    val errorIcon: Color,
    val infoBg: Color,
    val infoText: Color,
    val infoBorder: Color,
    val infoIcon: Color
)

fun lightDsTokens(reducedMotion: Boolean = false) = DsTokens(
    reducedMotion = reducedMotion,
    surfacePage = PaletteTokens.White,
    surfaceCard = PaletteTokens.Gray50,
    surfaceRaised = PaletteTokens.Gray100,
    surfaceDisabled = PaletteTokens.Gray100,
    textPrimary = PaletteTokens.Gray900,
    textSecondary = PaletteTokens.Gray600,
    textDisabled = PaletteTokens.Gray400,
    textOnAction = PaletteTokens.White,
    textLink = PaletteTokens.Blue700,
    borderDefault = PaletteTokens.Gray200,
    borderStrong = PaletteTokens.Gray600,
    borderFocus = PaletteTokens.Blue600,
    actionPrimary = PaletteTokens.Blue600,
    actionSecondary = PaletteTokens.Gray100,
    actionDestructive = PaletteTokens.Red600,
    selectedBg = PaletteTokens.Blue50,
    selectedBorder = PaletteTokens.Blue600,
    successBg = PaletteTokens.Green50,
    successText = PaletteTokens.Green800,
    successBorder = PaletteTokens.Green300,
    successIcon = PaletteTokens.Green700,
    warningBg = PaletteTokens.Amber50,
    warningText = PaletteTokens.Amber800,
    warningBorder = PaletteTokens.Amber300,
    warningIcon = PaletteTokens.Amber700,
    errorBg = PaletteTokens.Red50,
    errorText = PaletteTokens.Red800,
    errorBorder = PaletteTokens.Red300,
    errorIcon = PaletteTokens.Red600,
    infoBg = PaletteTokens.Blue50,
    infoText = PaletteTokens.Blue800,
    infoBorder = PaletteTokens.Blue300,
    infoIcon = PaletteTokens.Blue700
)

fun darkDsTokens(reducedMotion: Boolean = false) = DsTokens(
    reducedMotion = reducedMotion,
    surfacePage = PaletteTokens.Gray950,
    surfaceCard = PaletteTokens.Gray900,
    surfaceRaised = PaletteTokens.Gray800,
    surfaceDisabled = PaletteTokens.Gray800,
    textPrimary = PaletteTokens.Gray50,
    textSecondary = PaletteTokens.Gray400,
    textDisabled = PaletteTokens.Gray600,
    textOnAction = PaletteTokens.White,
    textLink = PaletteTokens.Blue400,
    borderDefault = PaletteTokens.Gray800,
    borderStrong = PaletteTokens.Gray500,
    borderFocus = PaletteTokens.Blue400,
    actionPrimary = PaletteTokens.Blue600,
    actionSecondary = PaletteTokens.Gray800,
    actionDestructive = PaletteTokens.Red600,
    selectedBg = PaletteTokens.Blue900,
    selectedBorder = PaletteTokens.Blue400,
    successBg = PaletteTokens.Green950,
    successText = PaletteTokens.Green300,
    successBorder = PaletteTokens.Green700,
    successIcon = PaletteTokens.Green400,
    warningBg = PaletteTokens.Amber950,
    warningText = PaletteTokens.Amber300,
    warningBorder = PaletteTokens.Amber700,
    warningIcon = PaletteTokens.Amber400,
    errorBg = PaletteTokens.Red950,
    errorText = PaletteTokens.Red300,
    errorBorder = PaletteTokens.Red700,
    errorIcon = PaletteTokens.Red400,
    infoBg = PaletteTokens.Blue900,
    infoText = PaletteTokens.Blue200,
    infoBorder = PaletteTokens.Blue700,
    infoIcon = PaletteTokens.Blue400
)

val LocalDsTokens = staticCompositionLocalOf { darkDsTokens() }

private val CockpitTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 42.sp,
        lineHeight = 46.sp,
        fontFeatureSettings = "tnum"
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        fontFeatureSettings = "tnum"
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 23.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontFeatureSettings = "tnum"
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = "tnum"
    )
)

/**
 * Legacy Android View numeric color constants mapped from DsTokens for WindowManager HUD overlays.
 */
object OverlayTokenColors {
    const val TOP_BAR_BG_DARK: Int = 0xFF0E1420.toInt()
    const val TOP_BAR_BG_LIGHT: Int = 0xFFF9FAFB.toInt()
    const val HUD_BG_DARK: Int = 0xEE111827.toInt()
    const val HUD_BG_LIGHT: Int = 0xF2F9FAFB.toInt()
    const val HUD_BORDER_DARK: Int = 0xFF374151.toInt()
    const val HUD_BORDER_LIGHT: Int = 0xFF4B5563.toInt()
    const val TEXT_PRIMARY_DARK: Int = 0xFFF9FAFB.toInt()
    const val TEXT_PRIMARY_LIGHT: Int = 0xFF111827.toInt()
    const val TEXT_SECONDARY_DARK: Int = 0xFF9CA3AF.toInt()
    const val TEXT_SECONDARY_LIGHT: Int = 0xFF4B5563.toInt()
    const val ACTION_PRIMARY: Int = 0xFF2563EB.toInt()
}

@Composable
fun DudufixTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    fun readReducedMotion(ctx: Context): Boolean = runCatching {
        Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)

    var reducedMotion by remember(context) { mutableStateOf(readReducedMotion(context)) }
    DisposableEffect(context) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reducedMotion = readReducedMotion(context)
            }
        }
        val cr = context.contentResolver
        runCatching {
            cr.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
                false,
                observer
            )
        }
        onDispose { runCatching { cr.unregisterContentObserver(observer) } }
    }
    val tokens = if (darkTheme) darkDsTokens(reducedMotion) else lightDsTokens(reducedMotion)

    val colorScheme: ColorScheme = if (darkTheme) {
        darkColorScheme(
            primary = tokens.actionPrimary,
            onPrimary = tokens.textOnAction,
            secondary = tokens.actionSecondary,
            onSecondary = tokens.textPrimary,
            background = tokens.surfacePage,
            onBackground = tokens.textPrimary,
            surface = tokens.surfaceCard,
            onSurface = tokens.textPrimary,
            surfaceVariant = tokens.surfaceRaised,
            onSurfaceVariant = tokens.textSecondary,
            outline = tokens.borderStrong,
            outlineVariant = tokens.borderDefault,
            error = tokens.actionDestructive,
            onError = tokens.textOnAction
        )
    } else {
        lightColorScheme(
            primary = tokens.actionPrimary,
            onPrimary = tokens.textOnAction,
            secondary = tokens.actionSecondary,
            onSecondary = tokens.textPrimary,
            background = tokens.surfacePage,
            onBackground = tokens.textPrimary,
            surface = tokens.surfaceCard,
            onSurface = tokens.textPrimary,
            surfaceVariant = tokens.surfaceRaised,
            onSurfaceVariant = tokens.textSecondary,
            outline = tokens.borderStrong,
            outlineVariant = tokens.borderDefault,
            error = tokens.actionDestructive,
            onError = tokens.textOnAction
        )
    }

    CompositionLocalProvider(LocalDsTokens provides tokens) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = CockpitTypography,
            content = content
        )
    }
}

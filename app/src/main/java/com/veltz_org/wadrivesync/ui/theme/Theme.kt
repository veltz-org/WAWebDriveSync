package com.veltz_org.wadrivesync.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.veltz_org.wadrivesync.data.model.AppAccentPreset
import com.veltz_org.wadrivesync.data.model.AppBubbleStyle
import com.veltz_org.wadrivesync.data.model.AppDateFormat
import com.veltz_org.wadrivesync.data.model.AppDensity
import com.veltz_org.wadrivesync.data.model.AppFontScale
import com.veltz_org.wadrivesync.data.model.AppThemeMode
import com.veltz_org.wadrivesync.data.model.AppTimeFormat
import com.veltz_org.wadrivesync.data.model.AppearanceConfig
import com.veltz_org.wadrivesync.data.model.AppearanceContrastGuard

val LocalPureBlackOled = staticCompositionLocalOf { false }
val LocalAppDensity = staticCompositionLocalOf { AppDensity.COMFORTABLE }
val LocalAppFontScale = staticCompositionLocalOf { AppFontScale.NORMAL }
val LocalAppBubbleStyle = staticCompositionLocalOf { AppBubbleStyle.ROUNDED }
val LocalAppTimeFormat = staticCompositionLocalOf { AppTimeFormat.HOUR_24 }
val LocalAppDateFormat = staticCompositionLocalOf { AppDateFormat.DMY }
val LocalCustomCardColor = staticCompositionLocalOf<Color?> { null }
val LocalCustomBorderColor = staticCompositionLocalOf<Color?> { null }

private data class CuratedAccentTokens(
    val lightPrimary: Color,
    val lightOnPrimary: Color,
    val lightPrimaryContainer: Color,
    val lightOnPrimaryContainer: Color,
    val lightSecondary: Color,
    val lightSecondaryContainer: Color,
    val lightOnSecondaryContainer: Color,
    val darkPrimary: Color,
    val darkOnPrimary: Color,
    val darkPrimaryContainer: Color,
    val darkOnPrimaryContainer: Color,
    val darkSecondary: Color,
    val darkSecondaryContainer: Color,
    val darkOnSecondaryContainer: Color
)

// Clean neutral Light surfaces (crisp off-white backdrop, pure white cards, zero green/blue tint)
private val CrispLightBackground = Color(0xFFF5F5F7)
private val CrispLightSurface = Color(0xFFFFFFFF)
private val CrispLightSurfaceVariant = Color(0xFFECEEF2)
private val CrispLightOnBackground = Color(0xFF111827)
private val CrispLightOnSurface = Color(0xFF111827)
private val CrispLightOnSurfaceVariant = Color(0xFF5F6368)
private val CrispLightOutline = Color(0xFF9CA3AF)
private val CrispLightOutlineVariant = Color(0xFFE2E5EA)

// Clean neutral Dark surfaces (true neutral charcoal, zero navy/teal tint)
private val StandardDarkBackground = Color(0xFF121212)
private val StandardDarkSurface = Color(0xFF1C1C1E)
private val StandardDarkSurfaceVariant = Color(0xFF262628)
private val StandardDarkOnBackground = Color(0xFFF2F2F7)
private val StandardDarkOnSurface = Color(0xFFF2F2F7)
private val StandardDarkOnSurfaceVariant = Color(0xFF9CA3AF)
private val StandardDarkOutline = Color(0xFF4B5563)
private val StandardDarkOutlineVariant = Color(0xFF2C2C2E)

// Pure Black (OLED) neutral surfaces (pure #000000 canvas, neutral matte dark cards)
private val OledBlackBackground = Color(0xFF000000)
private val OledBlackSurface = Color(0xFF121212)
private val OledBlackSurfaceVariant = Color(0xFF1C1C1E)
private val OledBlackOnBackground = Color(0xFFF2F2F7)
private val OledBlackOnSurface = Color(0xFFF2F2F7)
private val OledBlackOnSurfaceVariant = Color(0xFF9CA3AF)
private val OledBlackOutline = Color(0xFF4B5563)
private val OledBlackOutlineVariant = Color(0x16FFFFFF)

private fun accentTokensFor(preset: AppAccentPreset): CuratedAccentTokens = when (preset) {
    AppAccentPreset.DEFAULT -> CuratedAccentTokens(
        lightPrimary = Color(0xFF1A73E8),
        lightOnPrimary = Color(0xFFFFFFFF),
        lightPrimaryContainer = Color(0xFFE8F0FE),
        lightOnPrimaryContainer = Color(0xFF0B2E6B),
        lightSecondary = Color(0xFF4B5563),
        lightSecondaryContainer = Color(0xFFE8EEF8),
        lightOnSecondaryContainer = Color(0xFF162842),
        darkPrimary = Color(0xFF60A5FA),
        darkOnPrimary = Color(0xFF062958),
        darkPrimaryContainer = Color(0xFF1E3A5F),
        darkOnPrimaryContainer = Color(0xFFDBEAFE),
        darkSecondary = Color(0xFF93C5FD),
        darkSecondaryContainer = Color(0xFF1C2330),
        darkOnSecondaryContainer = Color(0xFFDBEAFE)
    )
    AppAccentPreset.OCEAN -> CuratedAccentTokens(
        lightPrimary = Color(0xFF1A73E8),
        lightOnPrimary = Color(0xFFFFFFFF),
        lightPrimaryContainer = Color(0xFFDBEAFE),
        lightOnPrimaryContainer = Color(0xFF0B2E6B),
        lightSecondary = Color(0xFF3B5578),
        lightSecondaryContainer = Color(0xFFE8EEF8),
        lightOnSecondaryContainer = Color(0xFF162842),
        darkPrimary = Color(0xFF60A5FA),
        darkOnPrimary = Color(0xFF062958),
        darkPrimaryContainer = Color(0xFF1E3A8A),
        darkOnPrimaryContainer = Color(0xFFDBEAFE),
        darkSecondary = Color(0xFF93C5FD),
        darkSecondaryContainer = Color(0xFF1E293B),
        darkOnSecondaryContainer = Color(0xFFDBEAFE)
    )
    AppAccentPreset.INDIGO -> CuratedAccentTokens(
        lightPrimary = Color(0xFF4F46E5),
        lightOnPrimary = Color(0xFFFFFFFF),
        lightPrimaryContainer = Color(0xFFE0E7FF),
        lightOnPrimaryContainer = Color(0xFF1E1B4B),
        lightSecondary = Color(0xFF4B4970),
        lightSecondaryContainer = Color(0xFFECEEFF),
        lightOnSecondaryContainer = Color(0xFF1E1B4B),
        darkPrimary = Color(0xFF818CF8),
        darkOnPrimary = Color(0xFF1E1B4B),
        darkPrimaryContainer = Color(0xFF3730A3),
        darkOnPrimaryContainer = Color(0xFFE0E7FF),
        darkSecondary = Color(0xFFC7D2FE),
        darkSecondaryContainer = Color(0xFF252447),
        darkOnSecondaryContainer = Color(0xFFE0E7FF)
    )
    AppAccentPreset.AMBER -> CuratedAccentTokens(
        lightPrimary = Color(0xFFB45309),
        lightOnPrimary = Color(0xFFFFFFFF),
        lightPrimaryContainer = Color(0xFFFEF3C7),
        lightOnPrimaryContainer = Color(0xFF451A03),
        lightSecondary = Color(0xFF6B4F35),
        lightSecondaryContainer = Color(0xFFF9EFE4),
        lightOnSecondaryContainer = Color(0xFF382310),
        darkPrimary = Color(0xFFFBBF24),
        darkOnPrimary = Color(0xFF451A03),
        darkPrimaryContainer = Color(0xFF78350F),
        darkOnPrimaryContainer = Color(0xFFFEF3C7),
        darkSecondary = Color(0xFFFDE68A),
        darkSecondaryContainer = Color(0xFF382A19),
        darkOnSecondaryContainer = Color(0xFFFEF3C7)
    )
    AppAccentPreset.ROSE -> CuratedAccentTokens(
        lightPrimary = Color(0xFFBE123C),
        lightOnPrimary = Color(0xFFFFFFFF),
        lightPrimaryContainer = Color(0xFFFFE4E6),
        lightOnPrimaryContainer = Color(0xFF4C0519),
        lightSecondary = Color(0xFF6D404B),
        lightSecondaryContainer = Color(0xFFFCE8EC),
        lightOnSecondaryContainer = Color(0xFF3B101B),
        darkPrimary = Color(0xFFFB7185),
        darkOnPrimary = Color(0xFF4C0519),
        darkPrimaryContainer = Color(0xFF881337),
        darkOnPrimaryContainer = Color(0xFFFFE4E6),
        darkSecondary = Color(0xFFFECDD3),
        darkSecondaryContainer = Color(0xFF3B1D26),
        darkOnSecondaryContainer = Color(0xFFFFE4E6)
    )
    AppAccentPreset.WHATSAPP -> CuratedAccentTokens(
        lightPrimary = Color(0xFF00A884),
        lightOnPrimary = Color(0xFFFFFFFF),
        lightPrimaryContainer = Color(0xFFD9FDD3),
        lightOnPrimaryContainer = Color(0xFF111B21),
        lightSecondary = Color(0xFF008069),
        lightSecondaryContainer = Color(0xFFE7FCE3),
        lightOnSecondaryContainer = Color(0xFF111B21),
        darkPrimary = Color(0xFF00A884),
        darkOnPrimary = Color(0xFF111B21),
        darkPrimaryContainer = Color(0xFF005C4B),
        darkOnPrimaryContainer = Color(0xFFE9EDEF),
        darkSecondary = Color(0xFF25D366),
        darkSecondaryContainer = Color(0xFF182229),
        darkOnSecondaryContainer = Color(0xFFE9EDEF)
    )
}

private fun buildLightScheme(tokens: CuratedAccentTokens): ColorScheme = lightColorScheme(
    primary = tokens.lightPrimary,
    onPrimary = tokens.lightOnPrimary,
    primaryContainer = tokens.lightPrimaryContainer,
    onPrimaryContainer = tokens.lightOnPrimaryContainer,
    secondary = tokens.lightSecondary,
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = tokens.lightSecondaryContainer,
    onSecondaryContainer = tokens.lightOnSecondaryContainer,
    background = CrispLightBackground,
    onBackground = CrispLightOnBackground,
    surface = CrispLightSurface,
    onSurface = CrispLightOnSurface,
    surfaceVariant = CrispLightSurfaceVariant,
    onSurfaceVariant = CrispLightOnSurfaceVariant,
    outline = CrispLightOutline,
    outlineVariant = CrispLightOutlineVariant
)

private fun buildDarkScheme(tokens: CuratedAccentTokens, pureBlackOled: Boolean): ColorScheme = darkColorScheme(
    primary = tokens.darkPrimary,
    onPrimary = tokens.darkOnPrimary,
    primaryContainer = tokens.darkPrimaryContainer,
    onPrimaryContainer = tokens.darkOnPrimaryContainer,
    secondary = tokens.darkSecondary,
    onSecondary = Color(0xFF111827),
    secondaryContainer = tokens.darkSecondaryContainer,
    onSecondaryContainer = tokens.darkOnSecondaryContainer,
    background = if (pureBlackOled) OledBlackBackground else StandardDarkBackground,
    onBackground = if (pureBlackOled) OledBlackOnBackground else StandardDarkOnBackground,
    surface = if (pureBlackOled) OledBlackSurface else StandardDarkSurface,
    onSurface = if (pureBlackOled) OledBlackOnSurface else StandardDarkOnSurface,
    surfaceVariant = if (pureBlackOled) OledBlackSurfaceVariant else StandardDarkSurfaceVariant,
    onSurfaceVariant = if (pureBlackOled) OledBlackOnSurfaceVariant else StandardDarkOnSurfaceVariant,
    outline = if (pureBlackOled) OledBlackOutline else StandardDarkOutline,
    outlineVariant = if (pureBlackOled) OledBlackOutlineVariant else StandardDarkOutlineVariant
)

private fun customAccentTokensFor(hex: String?): CuratedAccentTokens? {
    val argb = AppearanceConfig.parseCustomAccentArgb(hex) ?: return null
    val base = Color(argb)
    val lum = base.luminance()
    val lightPrimary = if (lum > 0.42f) lerp(base, Color.Black, 0.34f) else base
    val lightOnPrimary = if (lightPrimary.luminance() > 0.48f) Color(0xFF0F172A) else Color(0xFFFFFFFF)
    val lightPrimaryContainer = lerp(Color(0xFFFFFFFF), base, 0.18f)
    val lightOnPrimaryContainer = lerp(base, Color(0xFF0B1220), 0.62f)
    val lightSecondary = lerp(lightPrimary, Color(0xFF475569), 0.42f)
    val lightSecondaryContainer = lerp(Color(0xFFF8FAFC), base, 0.11f)
    val lightOnSecondaryContainer = lerp(base, Color(0xFF0F172A), 0.70f)

    val darkPrimary = if (lum < 0.34f) lerp(base, Color.White, 0.38f) else base
    val darkOnPrimary = if (darkPrimary.luminance() > 0.44f) Color(0xFF0B1220) else Color(0xFFFFFFFF)
    val darkPrimaryContainer = lerp(Color(0xFF0B1220), base, 0.38f)
    val darkOnPrimaryContainer = lerp(Color(0xFFFFFFFF), base, 0.16f)
    val darkSecondary = lerp(darkPrimary, Color(0xFFCBD5E1), 0.30f)
    val darkSecondaryContainer = lerp(Color(0xFF141B24), base, 0.22f)
    val darkOnSecondaryContainer = lerp(Color(0xFFFFFFFF), base, 0.14f)

    return CuratedAccentTokens(
        lightPrimary = lightPrimary,
        lightOnPrimary = lightOnPrimary,
        lightPrimaryContainer = lightPrimaryContainer,
        lightOnPrimaryContainer = lightOnPrimaryContainer,
        lightSecondary = lightSecondary,
        lightSecondaryContainer = lightSecondaryContainer,
        lightOnSecondaryContainer = lightOnSecondaryContainer,
        darkPrimary = darkPrimary,
        darkOnPrimary = darkOnPrimary,
        darkPrimaryContainer = darkPrimaryContainer,
        darkOnPrimaryContainer = darkOnPrimaryContainer,
        darkSecondary = darkSecondary,
        darkSecondaryContainer = darkSecondaryContainer,
        darkOnSecondaryContainer = darkOnSecondaryContainer
    )
}

private fun shapesForBubbleStyle(style: AppBubbleStyle): Shapes = when (style) {
    AppBubbleStyle.MINIMAL -> Shapes(
        extraSmall = RoundedCornerShape(6.dp),
        small = RoundedCornerShape(8.dp),
        medium = RoundedCornerShape(10.dp),
        large = RoundedCornerShape(14.dp),
        extraLarge = RoundedCornerShape(18.dp)
    )
    AppBubbleStyle.OUTLINED -> Shapes(
        extraSmall = RoundedCornerShape(8.dp),
        small = RoundedCornerShape(10.dp),
        medium = RoundedCornerShape(14.dp),
        large = RoundedCornerShape(18.dp),
        extraLarge = RoundedCornerShape(22.dp)
    )
    AppBubbleStyle.ROUNDED -> Shapes(
        extraSmall = RoundedCornerShape(10.dp),
        small = RoundedCornerShape(12.dp),
        medium = RoundedCornerShape(16.dp),
        large = RoundedCornerShape(22.dp),
        extraLarge = RoundedCornerShape(28.dp)
    )
}

@Composable
fun WADriveSyncTheme(
    themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    accentPreset: AppAccentPreset = AppAccentPreset.DEFAULT,
    pureBlackOled: Boolean = false,
    customAccentHex: String? = null,
    customBackgroundHex: String? = null,
    customCardHex: String? = null,
    customTextHex: String? = null,
    density: AppDensity = AppDensity.COMFORTABLE,
    fontScale: AppFontScale = AppFontScale.NORMAL,
    useSystemFont: Boolean = false,
    bubbleStyle: AppBubbleStyle = AppBubbleStyle.ROUNDED,
    timeFormat: AppTimeFormat = AppTimeFormat.HOUR_24,
    dateFormat: AppDateFormat = AppDateFormat.DMY,
    darkTheme: Boolean = when (themeMode) {
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
    },
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val effectiveOled = darkTheme && pureBlackOled
    val hasSurfaceOrTextOverrides = remember(customBackgroundHex, customCardHex, customTextHex) {
        AppearanceConfig.normalizeCustomAccentHex(customBackgroundHex) != null ||
            AppearanceConfig.normalizeCustomAccentHex(customCardHex) != null ||
            AppearanceConfig.normalizeCustomAccentHex(customTextHex) != null
    }
    val customTokens = remember(customAccentHex) { customAccentTokensFor(customAccentHex) }
    val tokens = customTokens ?: accentTokensFor(accentPreset)

    val baseScheme = remember(customTokens, accentPreset, darkTheme, effectiveOled, context) {
        when {
            customTokens != null -> if (darkTheme) buildDarkScheme(customTokens, effectiveOled) else buildLightScheme(customTokens)
            accentPreset == AppAccentPreset.DEFAULT && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                if (darkTheme) {
                    val dyn = dynamicDarkColorScheme(context)
                    if (effectiveOled) {
                        dyn.copy(
                            background = OledBlackBackground,
                            onBackground = OledBlackOnBackground,
                            surface = OledBlackSurface,
                            onSurface = OledBlackOnSurface,
                            surfaceVariant = OledBlackSurfaceVariant,
                            onSurfaceVariant = OledBlackOnSurfaceVariant,
                            outline = OledBlackOutline,
                            outlineVariant = OledBlackOutlineVariant
                        )
                    } else {
                        dyn.copy(
                            background = StandardDarkBackground,
                            onBackground = StandardDarkOnBackground,
                            surface = StandardDarkSurface,
                            onSurface = StandardDarkOnSurface,
                            surfaceVariant = StandardDarkSurfaceVariant,
                            onSurfaceVariant = StandardDarkOnSurfaceVariant,
                            outline = StandardDarkOutline,
                            outlineVariant = StandardDarkOutlineVariant
                        )
                    }
                } else {
                    val dyn = dynamicLightColorScheme(context)
                    dyn.copy(
                        background = CrispLightBackground,
                        onBackground = CrispLightOnBackground,
                        surface = dyn.surfaceContainerLowest,
                        onSurface = CrispLightOnSurface,
                        surfaceVariant = dyn.surfaceContainerLow,
                        onSurfaceVariant = CrispLightOnSurfaceVariant,
                        outline = CrispLightOutline,
                        outlineVariant = CrispLightOutlineVariant
                    )
                }
            }
            darkTheme -> buildDarkScheme(tokens, effectiveOled)
            else -> buildLightScheme(tokens)
        }
    }

    val runtimePalette = remember(
        hasSurfaceOrTextOverrides,
        customBackgroundHex,
        customCardHex,
        customAccentHex,
        customTextHex,
        darkTheme,
        effectiveOled
    ) {
        if (!hasSurfaceOrTextOverrides) {
            null
        } else {
            AppearanceContrastGuard.resolveRuntimePalette(
                bgHex = customBackgroundHex,
                cardHex = customCardHex,
                accentHex = customAccentHex,
                textHex = customTextHex,
                isDarkBase = darkTheme,
                pureBlackOled = effectiveOled
            )
        }
    }

    val colorScheme = remember(baseScheme, runtimePalette, accentPreset, customTokens, hasSurfaceOrTextOverrides, darkTheme, effectiveOled) {
        when {
            runtimePalette != null -> {
                val bgColor = Color(AppearanceConfig.parseCustomAccentArgb(runtimePalette.bgHex)!!)
                val cardColor = Color(AppearanceConfig.parseCustomAccentArgb(runtimePalette.cardHex)!!)
                val subtleColor = Color(AppearanceConfig.parseCustomAccentArgb(runtimePalette.surfaceSubtleHex)!!)
                val selfCardColor = Color(AppearanceConfig.parseCustomAccentArgb(runtimePalette.selfCardHex)!!)
                val textColor = Color(AppearanceConfig.parseCustomAccentArgb(runtimePalette.textHex)!!)
                val mutedColor = Color(AppearanceConfig.parseCustomAccentArgb(runtimePalette.mutedHex)!!)
                val accentColor = Color(AppearanceConfig.parseCustomAccentArgb(runtimePalette.accentHex)!!)
                val accentTextColor = Color(AppearanceConfig.parseCustomAccentArgb(runtimePalette.accentBtnTextHex)!!)
                val borderColor = Color(AppearanceConfig.parseCustomAccentArgb(runtimePalette.borderHex)!!)
                baseScheme.copy(
                    primary = accentColor,
                    onPrimary = accentTextColor,
                    primaryContainer = selfCardColor,
                    onPrimaryContainer = textColor,
                    secondary = lerp(accentColor, textColor, 0.35f),
                    secondaryContainer = subtleColor,
                    onSecondaryContainer = textColor,
                    background = bgColor,
                    onBackground = textColor,
                    surface = cardColor,
                    onSurface = textColor,
                    surfaceVariant = subtleColor,
                    onSurfaceVariant = mutedColor,
                    outline = borderColor,
                    outlineVariant = borderColor.copy(alpha = 0.72f)
                )
            }
            accentPreset == AppAccentPreset.WHATSAPP && customTokens == null && !hasSurfaceOrTextOverrides -> {
                if (darkTheme) {
                    if (effectiveOled) {
                        baseScheme
                    } else {
                        baseScheme.copy(
                            background = Color(0xFF0B141A),
                            onBackground = Color(0xFFE9EDEF),
                            surface = Color(0xFF202C33),
                            onSurface = Color(0xFFE9EDEF),
                            surfaceVariant = Color(0xFF111B21),
                            onSurfaceVariant = Color(0xFF8696A0),
                            outline = Color(0xFF2A3942),
                            outlineVariant = Color(0xFF222E35)
                        )
                    }
                } else {
                    baseScheme.copy(
                        background = Color(0xFFEFEAE2),
                        onBackground = Color(0xFF111B21),
                        surface = Color(0xFFFFFFFF),
                        onSurface = Color(0xFF111B21),
                        surfaceVariant = Color(0xFFF0F2F5),
                        onSurfaceVariant = Color(0xFF54656F),
                        outline = Color(0xFFD1D7DB),
                        outlineVariant = Color(0xFFE9EDEF)
                    )
                }
            }
            else -> baseScheme
        }
    }

    val resolvedCardColor: Color? = remember(runtimePalette) {
        runtimePalette?.let { Color(AppearanceConfig.parseCustomAccentArgb(it.cardHex)!!) }
    }
    val resolvedBorderColor: Color? = remember(runtimePalette) {
        runtimePalette?.let { Color(AppearanceConfig.parseCustomAccentArgb(it.borderHex)!!) }
    }

    val typography = remember(fontScale, useSystemFont) { buildWADriveSyncTypography(fontScale, useSystemFont) }
    val shapes = remember(bubbleStyle) { shapesForBubbleStyle(bubbleStyle) }
    val lightSystemBars = remember(colorScheme.background) { colorScheme.background.luminance() >= 0.5f }

    val view = LocalView.current
    if (!view.isInEditMode) {
        androidx.compose.runtime.LaunchedEffect(view, lightSystemBars) {
            val window = (view.context as? Activity)?.window ?: return@LaunchedEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = lightSystemBars
            controller.isAppearanceLightNavigationBars = lightSystemBars
        }
    }

    CompositionLocalProvider(
        LocalPureBlackOled provides effectiveOled,
        LocalAppDensity provides density,
        LocalAppFontScale provides fontScale,
        LocalAppBubbleStyle provides bubbleStyle,
        LocalAppTimeFormat provides timeFormat,
        LocalAppDateFormat provides dateFormat,
        LocalCustomCardColor provides resolvedCardColor,
        LocalCustomBorderColor provides resolvedBorderColor
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            shapes = shapes,
            content = content
        )
    }
}

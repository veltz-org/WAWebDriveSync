package com.veltz_org.wadrivesync.data.html

import android.content.Context
import com.veltz_org.wadrivesync.data.media.MediaSyncHelper
import com.veltz_org.wadrivesync.data.model.AppAccentPreset
import com.veltz_org.wadrivesync.data.model.AppBubbleStyle
import com.veltz_org.wadrivesync.data.model.AppDateFormat
import com.veltz_org.wadrivesync.data.model.AppDensity
import com.veltz_org.wadrivesync.data.model.AppFontScale
import com.veltz_org.wadrivesync.data.model.AppThemeMode
import com.veltz_org.wadrivesync.data.model.AppTimeFormat
import com.veltz_org.wadrivesync.data.model.AppearanceConfig
import com.veltz_org.wadrivesync.data.model.AppearanceContrastGuard
import com.veltz_org.wadrivesync.data.model.CallMessageInfo
import com.veltz_org.wadrivesync.data.model.CallParser
import com.veltz_org.wadrivesync.data.model.CallType
import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.data.model.EventData
import com.veltz_org.wadrivesync.data.model.EventParser
import com.veltz_org.wadrivesync.data.model.GroupFilterConfig
import com.veltz_org.wadrivesync.data.model.MediaAttachment
import com.veltz_org.wadrivesync.data.model.MediaCategory
import com.veltz_org.wadrivesync.data.model.PinnedMessageInfo
import com.veltz_org.wadrivesync.data.model.PollData
import com.veltz_org.wadrivesync.data.model.PollParser
import com.veltz_org.wadrivesync.data.model.ReactionFormatter
import com.veltz_org.wadrivesync.data.model.TrackedGroupSummary
import com.veltz_org.wadrivesync.data.model.countMessagesForLocalDate
import com.veltz_org.wadrivesync.service.MessageDeduplicator
import com.veltz_org.wadrivesync.service.NotificationParser
import java.io.ByteArrayOutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone

data class HtmlThemeColors(
    val lightBg: String = "#f5f5f7",
    val lightCard: String = "#ffffff",
    val lightSurfaceSubtle: String = "#eceef2",
    val lightSelfCard: String = "#e8f0fe",
    val lightSelfBorder: String = "#c6dcfb",
    val lightText: String = "#111827",
    val lightMuted: String = "#5f6368",
    val lightAccent: String = "#1a73e8",
    val lightAccentBtn: String = "#1a73e8",
    val lightAccentBtnText: String = "#ffffff",
    val lightAccentSoft: String = "rgba(26, 115, 232, 0.08)",
    val lightAccentBorder: String = "rgba(26, 115, 232, 0.24)",
    val lightAccentTrack: String = "rgba(26, 115, 232, 0.22)",
    val lightBadgeBg: String = "#e8f0fe",
    val lightBadgeText: String = "#174ea6",
    val lightBorder: String = "#e2e5ea",
    val darkBg: String = "#121212",
    val darkCard: String = "#1c1c1e",
    val darkSurfaceSubtle: String = "#262628",
    val darkSelfCard: String = "#1a2b44",
    val darkSelfBorder: String = "#2d425c",
    val darkText: String = "#f2f2f7",
    val darkMuted: String = "#9ca3af",
    val darkAccent: String = "#60a5fa",
    val darkAccentBtn: String = "#2563eb",
    val darkAccentBtnText: String = "#ffffff",
    val darkAccentSoft: String = "rgba(96, 165, 250, 0.12)",
    val darkAccentBorder: String = "rgba(96, 165, 250, 0.28)",
    val darkAccentTrack: String = "rgba(96, 165, 250, 0.26)",
    val darkBadgeBg: String = "#1e293b",
    val darkBadgeText: String = "#93c5fd",
    val darkBorder: String = "#2c2c2e",
    val forcedThemeMode: String? = null,
    val customAccentHex: String? = null,
    val customBackgroundHex: String? = null,
    val customCardHex: String? = null,
    val customTextHex: String? = null,
    val density: AppDensity = AppDensity.COMFORTABLE,
    val fontScale: AppFontScale = AppFontScale.NORMAL,
    val bubbleStyle: AppBubbleStyle = AppBubbleStyle.ROUNDED,
    val timeFormat: AppTimeFormat = AppTimeFormat.HOUR_24,
    val dateFormat: AppDateFormat = AppDateFormat.DMY,
    val showMediaPreviews: Boolean = true,
    val showLinkPreviews: Boolean = true,
    val customArchiveTitle: String = ""
) {
    val effectiveArchiveTitle: String
        get() = AppearanceConfig.sanitizeArchiveTitle(customArchiveTitle)
            .ifBlank { AppearanceConfig.DEFAULT_ARCHIVE_TITLE }

    val rootFontSizePx: String
        get() = when (fontScale) {
            AppFontScale.SMALL -> "14.5px"
            AppFontScale.NORMAL -> "16px"
            AppFontScale.LARGE -> "18px"
        }

    val cardRadiusCss: String
        get() = when (bubbleStyle) {
            AppBubbleStyle.MINIMAL -> "6px"
            AppBubbleStyle.OUTLINED -> "12px"
            AppBubbleStyle.ROUNDED -> "14px"
        }

    val innerRadiusCss: String
        get() = when (bubbleStyle) {
            AppBubbleStyle.MINIMAL -> "5px"
            AppBubbleStyle.OUTLINED -> "10px"
            AppBubbleStyle.ROUNDED -> "12px"
        }

    val borderWidthCss: String
        get() = if (bubbleStyle == AppBubbleStyle.OUTLINED) "1.5px" else "1px"

    val listGapCss: String
        get() = if (density == AppDensity.COMPACT) "4px" else "6px"

    val groupCardPaddingCss: String
        get() = if (density == AppDensity.COMPACT) "9px 12px" else "12px 15px"

    val messageCardPaddingCss: String
        get() = if (density == AppDensity.COMPACT) "5px 8px" else "6px 10px"

    fun withGroupAccent(groupAccentHex: String?): HtmlThemeColors {
        val normalized = AppearanceConfig.normalizeCustomAccentHex(groupAccentHex) ?: return this
        return applyCustomAccentHex(this, normalized)
    }

    companion object {
        private const val PREFS_NAME = "wadrivesync_prefs"
        private const val KEY_APP_THEME_MODE = "app_theme_mode"
        private const val KEY_APP_ACCENT_PRESET = "app_accent_preset"
        private const val KEY_PURE_BLACK_OLED = "pure_black_oled"
        private const val KEY_SYNC_THEME_TO_DRIVE = "sync_theme_to_drive"
        private const val KEY_CUSTOM_ACCENT_HEX = "custom_accent_hex"
        private const val KEY_CUSTOM_BACKGROUND_HEX = "custom_background_hex"
        private const val KEY_CUSTOM_CARD_HEX = "custom_card_hex"
        private const val KEY_CUSTOM_TEXT_HEX = "custom_text_hex"
        private const val KEY_APP_DENSITY = "app_density"
        private const val KEY_APP_FONT_SCALE = "app_font_scale"
        private const val KEY_APP_BUBBLE_STYLE = "app_bubble_style"
        private const val KEY_APP_TIME_FORMAT = "app_time_format"
        private const val KEY_APP_DATE_FORMAT = "app_date_format"
        private const val KEY_SHOW_MEDIA_PREVIEWS = "show_media_previews"
        private const val KEY_SHOW_LINK_PREVIEWS = "show_link_previews"
        private const val KEY_CUSTOM_ARCHIVE_TITLE = "custom_archive_title"

        private fun formatHexRgb(r: Int, g: Int, b: Int): String =
            "#%02x%02x%02x".format(Locale.US, r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))

        private fun blendRgb(r1: Int, g1: Int, b1: Int, r2: Int, g2: Int, b2: Int, t: Double): Triple<Int, Int, Int> {
            val inv = 1.0 - t
            return Triple(
                (r1 * inv + r2 * t).toInt().coerceIn(0, 255),
                (g1 * inv + g2 * t).toInt().coerceIn(0, 255),
                (b1 * inv + b2 * t).toInt().coerceIn(0, 255)
            )
        }

        fun forConfig(config: AppearanceConfig): HtmlThemeColors = forTheme(
            preset = config.accentPreset,
            themeMode = config.themeMode,
            pureBlackOled = config.pureBlackOled,
            customAccentHex = config.resolvedCustomAccentHex,
            customBackgroundHex = config.resolvedCustomBackgroundHex,
            customCardHex = config.resolvedCustomCardHex,
            customTextHex = config.resolvedCustomTextHex,
            density = config.density,
            fontScale = config.fontScale,
            bubbleStyle = config.bubbleStyle,
            timeFormat = config.timeFormat,
            dateFormat = config.dateFormat,
            showMediaPreviews = config.showMediaPreviews,
            showLinkPreviews = config.showLinkPreviews,
            customArchiveTitle = config.customArchiveTitle
        )

        fun forTheme(
            preset: AppAccentPreset = AppAccentPreset.DEFAULT,
            themeMode: AppThemeMode = AppThemeMode.SYSTEM,
            pureBlackOled: Boolean = false,
            customAccentHex: String? = null,
            customBackgroundHex: String? = null,
            customCardHex: String? = null,
            customTextHex: String? = null,
            density: AppDensity = AppDensity.COMFORTABLE,
            fontScale: AppFontScale = AppFontScale.NORMAL,
            bubbleStyle: AppBubbleStyle = AppBubbleStyle.ROUNDED,
            timeFormat: AppTimeFormat = AppTimeFormat.HOUR_24,
            dateFormat: AppDateFormat = AppDateFormat.DMY,
            showMediaPreviews: Boolean = true,
            showLinkPreviews: Boolean = true,
            customArchiveTitle: String = ""
        ): HtmlThemeColors {
            val normalizedCustom = AppearanceConfig.normalizeCustomAccentHex(customAccentHex)
            val normalizedBg = AppearanceConfig.normalizeCustomAccentHex(customBackgroundHex)
            val normalizedCard = AppearanceConfig.normalizeCustomAccentHex(customCardHex)
            val normalizedText = AppearanceConfig.normalizeCustomAccentHex(customTextHex)
            val hasSurfaceOrText = normalizedBg != null || normalizedCard != null || normalizedText != null
            val forced = when (themeMode) {
                AppThemeMode.SYSTEM -> null
                AppThemeMode.DARK -> "dark"
                AppThemeMode.LIGHT -> "light"
            }
            val dBg = if (pureBlackOled) "#000000" else "#121212"
            val dCard = if (pureBlackOled) "#121212" else "#1c1c1e"
            val dSubtle = if (pureBlackOled) "#1c1c1e" else "#262628"
            val dBorder = if (pureBlackOled) "#242426" else "#2c2c2e"
            val lBg = "#f5f5f7"
            val lCard = "#ffffff"
            val lText = "#111827"
            val lMuted = "#5f6368"
            val lBorder = "#e2e5ea"

            val base = when (preset) {
                AppAccentPreset.DEFAULT -> HtmlThemeColors(
                    lightBg = lBg,
                    lightCard = lCard,
                    lightSelfCard = "#e8f0fe",
                    lightSelfBorder = "#c3d9fb",
                    lightText = lText,
                    lightMuted = lMuted,
                    lightAccent = "#1a73e8",
                    lightAccentBtn = "#1a73e8",
                    lightAccentSoft = "rgba(26, 115, 232, 0.08)",
                    lightAccentBorder = "rgba(26, 115, 232, 0.26)",
                    lightAccentTrack = "rgba(26, 115, 232, 0.22)",
                    lightBadgeBg = "#e8f0fe",
                    lightBadgeText = "#174ea6",
                    lightBorder = lBorder,
                    darkBg = dBg,
                    darkCard = dCard,
                    darkSurfaceSubtle = dSubtle,
                    darkSelfCard = if (pureBlackOled) "#111b2d" else "#1b283d",
                    darkSelfBorder = if (pureBlackOled) "#233554" else "#2d4366",
                    darkAccent = "#60a5fa",
                    darkAccentBtn = "#2563eb",
                    darkAccentSoft = "rgba(96, 165, 250, 0.12)",
                    darkAccentBorder = "rgba(96, 165, 250, 0.30)",
                    darkAccentTrack = "rgba(96, 165, 250, 0.26)",
                    darkBadgeBg = "#1e293b",
                    darkBadgeText = "#93c5fd",
                    darkBorder = dBorder,
                    forcedThemeMode = forced
                )
                AppAccentPreset.OCEAN -> HtmlThemeColors(
                    lightBg = lBg,
                    lightCard = lCard,
                    lightSelfCard = "#e0f2fe",
                    lightSelfBorder = "#bae6fd",
                    lightText = lText,
                    lightMuted = lMuted,
                    lightAccent = "#0284c7",
                    lightAccentBtn = "#0284c7",
                    lightAccentSoft = "rgba(2, 132, 199, 0.09)",
                    lightAccentBorder = "rgba(2, 132, 199, 0.26)",
                    lightAccentTrack = "rgba(2, 132, 199, 0.22)",
                    lightBadgeBg = "#e0f2fe",
                    lightBadgeText = "#0369a1",
                    lightBorder = lBorder,
                    darkBg = dBg,
                    darkCard = dCard,
                    darkSurfaceSubtle = dSubtle,
                    darkSelfCard = if (pureBlackOled) "#0c1f2e" else "#132a3d",
                    darkSelfBorder = "#1e4463",
                    darkAccent = "#38bdf8",
                    darkAccentBtn = "#0284c7",
                    darkAccentSoft = "rgba(56, 189, 248, 0.12)",
                    darkAccentBorder = "rgba(56, 189, 248, 0.30)",
                    darkAccentTrack = "rgba(56, 189, 248, 0.26)",
                    darkBadgeBg = "#0f293d",
                    darkBadgeText = "#7dd3fc",
                    darkBorder = dBorder,
                    forcedThemeMode = forced
                )
                AppAccentPreset.INDIGO -> HtmlThemeColors(
                    lightBg = lBg,
                    lightCard = lCard,
                    lightSelfCard = "#eef2ff",
                    lightSelfBorder = "#c7d2fe",
                    lightText = lText,
                    lightMuted = lMuted,
                    lightAccent = "#4f46e5",
                    lightAccentBtn = "#4f46e5",
                    lightAccentSoft = "rgba(79, 70, 229, 0.09)",
                    lightAccentBorder = "rgba(79, 70, 229, 0.26)",
                    lightAccentTrack = "rgba(79, 70, 229, 0.22)",
                    lightBadgeBg = "#e0e7ff",
                    lightBadgeText = "#3730a3",
                    lightBorder = lBorder,
                    darkBg = dBg,
                    darkCard = dCard,
                    darkSurfaceSubtle = dSubtle,
                    darkSelfCard = if (pureBlackOled) "#14162e" else "#1c1f3d",
                    darkSelfBorder = "#31366b",
                    darkAccent = "#818cf8",
                    darkAccentBtn = "#4f46e5",
                    darkAccentSoft = "rgba(129, 140, 248, 0.12)",
                    darkAccentBorder = "rgba(129, 140, 248, 0.30)",
                    darkAccentTrack = "rgba(129, 140, 248, 0.26)",
                    darkBadgeBg = "#1e1b4b",
                    darkBadgeText = "#a5b4fc",
                    darkBorder = dBorder,
                    forcedThemeMode = forced
                )
                AppAccentPreset.AMBER -> HtmlThemeColors(
                    lightBg = lBg,
                    lightCard = lCard,
                    lightSelfCard = "#fef3c7",
                    lightSelfBorder = "#fde68a",
                    lightText = lText,
                    lightMuted = lMuted,
                    lightAccent = "#b45309",
                    lightAccentBtn = "#b45309",
                    lightAccentSoft = "rgba(180, 83, 9, 0.09)",
                    lightAccentBorder = "rgba(180, 83, 9, 0.26)",
                    lightAccentTrack = "rgba(180, 83, 9, 0.22)",
                    lightBadgeBg = "#fef3c7",
                    lightBadgeText = "#92400e",
                    lightBorder = lBorder,
                    darkBg = dBg,
                    darkCard = dCard,
                    darkSurfaceSubtle = dSubtle,
                    darkSelfCard = if (pureBlackOled) "#24190a" else "#2e2110",
                    darkSelfBorder = "#543b1b",
                    darkAccent = "#fbbf24",
                    darkAccentBtn = "#d97706",
                    darkAccentSoft = "rgba(251, 191, 36, 0.12)",
                    darkAccentBorder = "rgba(251, 191, 36, 0.30)",
                    darkAccentTrack = "rgba(251, 191, 36, 0.26)",
                    darkBadgeBg = "#382610",
                    darkBadgeText = "#fcd34d",
                    darkBorder = dBorder,
                    forcedThemeMode = forced
                )
                AppAccentPreset.ROSE -> HtmlThemeColors(
                    lightBg = lBg,
                    lightCard = lCard,
                    lightSelfCard = "#ffe4e6",
                    lightSelfBorder = "#fecdd3",
                    lightText = lText,
                    lightMuted = lMuted,
                    lightAccent = "#be123c",
                    lightAccentBtn = "#be123c",
                    lightAccentSoft = "rgba(190, 18, 60, 0.09)",
                    lightAccentBorder = "rgba(190, 18, 60, 0.26)",
                    lightAccentTrack = "rgba(190, 18, 60, 0.22)",
                    lightBadgeBg = "#ffe4e6",
                    lightBadgeText = "#9f1239",
                    lightBorder = lBorder,
                    darkBg = dBg,
                    darkCard = dCard,
                    darkSurfaceSubtle = dSubtle,
                    darkSelfCard = if (pureBlackOled) "#261018" else "#331722",
                    darkSelfBorder = "#5c263a",
                    darkAccent = "#fb7185",
                    darkAccentBtn = "#e11d48",
                    darkAccentSoft = "rgba(251, 113, 133, 0.12)",
                    darkAccentBorder = "rgba(251, 113, 133, 0.30)",
                    darkAccentTrack = "rgba(251, 113, 133, 0.26)",
                    darkBadgeBg = "#3b1522",
                    darkBadgeText = "#fda4af",
                    darkBorder = dBorder,
                    forcedThemeMode = forced
                )
                AppAccentPreset.WHATSAPP -> HtmlThemeColors(
                    lightBg = "#efeae2",
                    lightCard = "#ffffff",
                    lightSelfCard = "#d9fdd3",
                    lightSelfBorder = "#bfe8b8",
                    lightText = "#111b21",
                    lightMuted = "#54656f",
                    lightAccent = "#00a884",
                    lightAccentBtn = "#008069",
                    lightAccentBtnText = "#ffffff",
                    lightAccentSoft = "rgba(0, 168, 132, 0.11)",
                    lightAccentBorder = "rgba(0, 168, 132, 0.30)",
                    lightAccentTrack = "rgba(0, 168, 132, 0.24)",
                    lightBadgeBg = "#e7fce3",
                    lightBadgeText = "#008069",
                    lightBorder = "#d1d7db",
                    darkBg = if (pureBlackOled) "#000000" else "#0b141a",
                    darkCard = if (pureBlackOled) "#0e1114" else "#202c33",
                    darkSurfaceSubtle = if (pureBlackOled) "#161b20" else "#182229",
                    darkSelfCard = if (pureBlackOled) "#0a2a24" else "#005c4b",
                    darkSelfBorder = if (pureBlackOled) "#134e43" else "#007a64",
                    darkText = "#e9edef",
                    darkMuted = "#8696a0",
                    darkAccent = "#00a884",
                    darkAccentBtn = "#00a884",
                    darkAccentBtnText = "#111b21",
                    darkAccentSoft = "rgba(0, 168, 132, 0.14)",
                    darkAccentBorder = "rgba(0, 168, 132, 0.34)",
                    darkAccentTrack = "rgba(0, 168, 132, 0.28)",
                    darkBadgeBg = "#182229",
                    darkBadgeText = "#25d366",
                    darkBorder = if (pureBlackOled) "#232a30" else "#2a3942",
                    forcedThemeMode = forced
                )
            }
            val withCustom = if (normalizedCustom != null) {
                applyCustomAccentHex(base, normalizedCustom)
            } else {
                base
            }
            val withBubble = if (bubbleStyle == AppBubbleStyle.OUTLINED) {
                withCustom.copy(
                    lightCard = withCustom.lightBg,
                    darkCard = withCustom.darkBg,
                    lightBorder = "#94a3b8",
                    darkBorder = "#475569"
                )
            } else {
                withCustom
            }
            val withMultiCustom = if (hasSurfaceOrText) {
                applyCustomSurfaceAndTextColors(
                    baseColors = withBubble,
                    bgHex = normalizedBg,
                    cardHex = normalizedCard,
                    accentHex = normalizedCustom,
                    textHex = normalizedText,
                    pureBlackOled = pureBlackOled
                )
            } else {
                withBubble
            }
            return withMultiCustom.copy(
                customAccentHex = normalizedCustom,
                customBackgroundHex = normalizedBg,
                customCardHex = normalizedCard,
                customTextHex = normalizedText,
                density = density,
                fontScale = fontScale,
                bubbleStyle = bubbleStyle,
                timeFormat = timeFormat,
                dateFormat = dateFormat,
                showMediaPreviews = showMediaPreviews,
                showLinkPreviews = showLinkPreviews,
                customArchiveTitle = AppearanceConfig.sanitizeArchiveTitle(customArchiveTitle)
            )
        }

        internal fun applyCustomSurfaceAndTextColors(
            baseColors: HtmlThemeColors,
            bgHex: String?,
            cardHex: String?,
            accentHex: String?,
            textHex: String?,
            pureBlackOled: Boolean
        ): HtmlThemeColors {
            val lightPal = AppearanceContrastGuard.resolveRuntimePalette(
                bgHex = bgHex,
                cardHex = cardHex,
                accentHex = accentHex ?: baseColors.lightAccent,
                textHex = textHex,
                isDarkBase = false,
                pureBlackOled = false
            )
            val darkPal = AppearanceContrastGuard.resolveRuntimePalette(
                bgHex = bgHex,
                cardHex = cardHex,
                accentHex = accentHex ?: baseColors.darkAccent,
                textHex = textHex,
                isDarkBase = true,
                pureBlackOled = pureBlackOled
            )
            val (lr, lg, lb) = AppearanceContrastGuard.parseRgb(lightPal.accentHex) ?: Triple(11, 110, 91)
            val (dr, dg, db) = AppearanceContrastGuard.parseRgb(darkPal.accentHex) ?: Triple(86, 216, 188)
            return baseColors.copy(
                lightBg = lightPal.bgHex.lowercase(Locale.US),
                lightCard = lightPal.cardHex.lowercase(Locale.US),
                lightSurfaceSubtle = lightPal.surfaceSubtleHex.lowercase(Locale.US),
                lightSelfCard = lightPal.selfCardHex.lowercase(Locale.US),
                lightSelfBorder = lightPal.selfBorderHex.lowercase(Locale.US),
                lightText = lightPal.textHex.lowercase(Locale.US),
                lightMuted = lightPal.mutedHex.lowercase(Locale.US),
                lightAccent = lightPal.accentHex.lowercase(Locale.US),
                lightAccentBtn = lightPal.accentHex.lowercase(Locale.US),
                lightAccentBtnText = lightPal.accentBtnTextHex.lowercase(Locale.US),
                lightAccentSoft = "rgba($lr, $lg, $lb, 0.12)",
                lightAccentBorder = "rgba($lr, $lg, $lb, 0.34)",
                lightAccentTrack = "rgba($lr, $lg, $lb, 0.24)",
                lightBadgeBg = lightPal.selfCardHex.lowercase(Locale.US),
                lightBadgeText = lightPal.accentHex.lowercase(Locale.US),
                lightBorder = lightPal.borderHex.lowercase(Locale.US),
                darkBg = darkPal.bgHex.lowercase(Locale.US),
                darkCard = darkPal.cardHex.lowercase(Locale.US),
                darkSurfaceSubtle = darkPal.surfaceSubtleHex.lowercase(Locale.US),
                darkSelfCard = darkPal.selfCardHex.lowercase(Locale.US),
                darkSelfBorder = darkPal.selfBorderHex.lowercase(Locale.US),
                darkText = darkPal.textHex.lowercase(Locale.US),
                darkMuted = darkPal.mutedHex.lowercase(Locale.US),
                darkAccent = darkPal.accentHex.lowercase(Locale.US),
                darkAccentBtn = darkPal.accentHex.lowercase(Locale.US),
                darkAccentBtnText = darkPal.accentBtnTextHex.lowercase(Locale.US),
                darkAccentSoft = "rgba($dr, $dg, $db, 0.15)",
                darkAccentBorder = "rgba($dr, $dg, $db, 0.38)",
                darkAccentTrack = "rgba($dr, $dg, $db, 0.28)",
                darkBadgeBg = darkPal.selfCardHex.lowercase(Locale.US),
                darkBadgeText = darkPal.accentHex.lowercase(Locale.US),
                darkBorder = darkPal.borderHex.lowercase(Locale.US)
            )
        }

        internal fun applyCustomAccentHex(baseColors: HtmlThemeColors, normalizedHex: String): HtmlThemeColors {
            val rgb = normalizedHex.substring(1).toInt(16)
            val r = (rgb shr 16) and 0xFF
            val g = (rgb shr 8) and 0xFF
            val b = rgb and 0xFF
            val relLum = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0
            val (lr, lg, lb) = if (relLum > 0.56) blendRgb(r, g, b, 0, 0, 0, 0.30) else Triple(r, g, b)
            val (dr, dg, db) = if (relLum < 0.36) blendRgb(r, g, b, 255, 255, 255, 0.36) else Triple(r, g, b)
            val lAccent = formatHexRgb(lr, lg, lb)
            val dAccent = formatHexRgb(dr, dg, db)
            val (lsr, lsg, lsb) = blendRgb(255, 255, 255, r, g, b, 0.11)
            val (lsbr, lsbg, lsbb) = blendRgb(255, 255, 255, r, g, b, 0.28)
            val (dsr, dsg, dsb) = blendRgb(14, 18, 26, r, g, b, 0.22)
            val (dsbr, dsbg, dsbb) = blendRgb(24, 30, 42, r, g, b, 0.42)
            val lBtnText = if ((0.2126 * lr + 0.7152 * lg + 0.0722 * lb) / 255.0 > 0.58) "#0f172a" else "#ffffff"
            val dBtnText = if ((0.2126 * dr + 0.7152 * dg + 0.0722 * db) / 255.0 > 0.52) "#0b1220" else "#ffffff"
            return baseColors.copy(
                lightSelfCard = formatHexRgb(lsr, lsg, lsb),
                lightSelfBorder = formatHexRgb(lsbr, lsbg, lsbb),
                lightAccent = lAccent,
                lightAccentBtn = lAccent,
                lightAccentBtnText = lBtnText,
                lightAccentSoft = "rgba($lr, $lg, $lb, 0.10)",
                lightAccentBorder = "rgba($lr, $lg, $lb, 0.28)",
                lightAccentTrack = "rgba($lr, $lg, $lb, 0.22)",
                lightBadgeBg = formatHexRgb(lsr, lsg, lsb),
                lightBadgeText = lAccent,
                darkSelfCard = formatHexRgb(dsr, dsg, dsb),
                darkSelfBorder = formatHexRgb(dsbr, dsbg, dsbb),
                darkAccent = dAccent,
                darkAccentBtn = dAccent,
                darkAccentBtnText = dBtnText,
                darkAccentSoft = "rgba($dr, $dg, $db, 0.13)",
                darkAccentBorder = "rgba($dr, $dg, $db, 0.34)",
                darkAccentTrack = "rgba($dr, $dg, $db, 0.28)",
                darkBadgeBg = formatHexRgb(dsr, dsg, dsb),
                darkBadgeText = dAccent,
                customAccentHex = normalizedHex
            )
        }

        fun fromContext(context: Context, forDrive: Boolean = false): HtmlThemeColors {
            return runCatching {
                val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                if (forDrive && !prefs.getBoolean(KEY_SYNC_THEME_TO_DRIVE, true)) {
                    return forTheme(
                        preset = AppAccentPreset.DEFAULT,
                        themeMode = AppThemeMode.SYSTEM,
                        pureBlackOled = false
                    )
                }
                val mode = AppThemeMode.fromPref(prefs.getString(KEY_APP_THEME_MODE, AppThemeMode.SYSTEM.prefValue))
                val parsedPreset = AppAccentPreset.fromPref(prefs.getString(KEY_APP_ACCENT_PRESET, AppAccentPreset.DEFAULT.prefValue))
                val legacyBw = prefs.getBoolean("bw_outlines", false)
                val preset = if (parsedPreset == AppAccentPreset.DEFAULT && legacyBw) {
                    AppAccentPreset.WHATSAPP
                } else {
                    parsedPreset
                }
                val oled = prefs.getBoolean(KEY_PURE_BLACK_OLED, false)
                val customHex = AppearanceConfig.normalizeCustomAccentHex(prefs.getString(KEY_CUSTOM_ACCENT_HEX, null))
                val customBgHex = AppearanceConfig.normalizeCustomAccentHex(prefs.getString(KEY_CUSTOM_BACKGROUND_HEX, null))
                val customCardHex = AppearanceConfig.normalizeCustomAccentHex(prefs.getString(KEY_CUSTOM_CARD_HEX, null))
                val customTextHex = AppearanceConfig.normalizeCustomAccentHex(prefs.getString(KEY_CUSTOM_TEXT_HEX, null))
                val density = AppDensity.fromPref(prefs.getString(KEY_APP_DENSITY, AppDensity.COMFORTABLE.prefValue))
                val fontScale = AppFontScale.fromPref(prefs.getString(KEY_APP_FONT_SCALE, AppFontScale.NORMAL.prefValue))
                val bubbleStyle = AppBubbleStyle.fromPref(prefs.getString(KEY_APP_BUBBLE_STYLE, AppBubbleStyle.ROUNDED.prefValue))
                val timeFormat = AppTimeFormat.fromPref(prefs.getString(KEY_APP_TIME_FORMAT, AppTimeFormat.HOUR_24.prefValue))
                val dateFormat = AppDateFormat.fromPref(prefs.getString(KEY_APP_DATE_FORMAT, AppDateFormat.DMY.prefValue))
                val showMedia = prefs.getBoolean(KEY_SHOW_MEDIA_PREVIEWS, true)
                val showLinks = prefs.getBoolean(KEY_SHOW_LINK_PREVIEWS, true)
                val archiveTitle = AppearanceConfig.sanitizeArchiveTitle(prefs.getString(KEY_CUSTOM_ARCHIVE_TITLE, ""))
                forTheme(
                    preset = preset,
                    themeMode = mode,
                    pureBlackOled = oled,
                    customAccentHex = customHex,
                    customBackgroundHex = customBgHex,
                    customCardHex = customCardHex,
                    customTextHex = customTextHex,
                    density = density,
                    fontScale = fontScale,
                    bubbleStyle = bubbleStyle,
                    timeFormat = timeFormat,
                    dateFormat = dateFormat,
                    showMediaPreviews = showMedia,
                    showLinkPreviews = showLinks,
                    customArchiveTitle = archiveTitle
                )
            }.getOrDefault(HtmlThemeColors())
        }
    }
}

object HtmlGenerator {

    const val MAX_INLINE_IMAGE_THUMBNAILS = 25
    const val MAX_ALBUM_INLINE_IMAGES = 60

    private val timestampFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

    private val dayFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("dd.MM.yy", Locale.US)

    private val dayFormatterMdy: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MM/dd/yy", Locale.US)

    private val timeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm", Locale.US)

    private val timeFormatter12h: DateTimeFormatter =
        DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    private val illegalPathCharsRegex =
        Regex("[/\\\\:*?\"'\\u05F4\\u05F3\\u201C\\u201D\\u201E\\u2033\\u2018\\u2019\\u201A\\u2032<>|\\x00-\\x1F]")

    fun sanitizeFolderName(groupName: String): String {
        val hasValidChars = groupName.replace(illegalPathCharsRegex, "").trim('.', ' ').isNotBlank()
        if (!hasValidChars) return "Unnamed_Group"
        val cleaned = groupName
            .trim()
            .replace(illegalPathCharsRegex, "_")
            .trim('.')
            .trim()
        return if (cleaned.isBlank()) "Unnamed_Group" else cleaned
    }

    fun buildObfuscatedFolderName(whatsappTitle: String): String {
        val norm = NotificationParser.normalizeGroupKey(whatsappTitle).ifBlank { whatsappTitle.trim() }
        val bytes = java.security.MessageDigest.getInstance("SHA-256")
            .digest("WADriveSync:Vault:$norm".toByteArray(java.nio.charset.StandardCharsets.UTF_8))
        val hex = bytes.take(6).joinToString("") { "%02x".format(it) }
        return "vault_$hex"
    }

    private val safeDriveIdRegex = Regex("^[A-Za-z0-9_-]{8,128}$")

    fun sanitizeDriveFileId(rawId: String?): String? {
        val trimmed = rawId?.trim().orEmpty()
        return trimmed.takeIf { it.isNotEmpty() && safeDriveIdRegex.matches(it) }
    }

    fun sanitizeRelativePath(relativePath: String): String {
        return relativePath.replace('\\', '/')
            .split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .joinToString("/")
    }

    fun encodePathSegment(segment: String): String {
        val bytes = segment.toByteArray(StandardCharsets.UTF_8)
        val out = ByteArrayOutputStream(bytes.size)
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            val isUnreserved = (c in 'A'.code..'Z'.code) ||
                (c in 'a'.code..'z'.code) ||
                (c in '0'.code..'9'.code) ||
                c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
            if (isUnreserved) {
                out.write(c)
            } else {
                out.write('%'.code)
                val hex = "%02X".format(Locale.US, c)
                for (ch in hex) {
                    out.write(ch.code)
                }
            }
        }
        return out.toString(StandardCharsets.US_ASCII.name())
    }

    sealed interface LinkTextSegment {
        data class Plain(val text: String) : LinkTextSegment
        data class Url(val url: String, val displayText: String = url) : LinkTextSegment
    }

    private val HTTP_URL_REGEX = Regex("https?://[^\\s<>\"'\\]]+", RegexOption.IGNORE_CASE)
    private val BARE_DOMAIN_URL_REGEX = Regex(
        "(?:www\\.[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+|[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*\\.[A-Za-z]{2,12})(?::\\d{2,5})?(?:[/?#][^\\s<>\"'\\]]*)?",
        RegexOption.IGNORE_CASE
    )
    private val NON_WEB_FILE_EXTENSIONS = setOf(
        "pdf", "png", "jpg", "jpeg", "webp", "gif", "heic", "heif", "bmp", "svg",
        "mp4", "mov", "avi", "mkv", "webm", "3gp",
        "mp3", "ogg", "opus", "wav", "m4a", "aac", "flac",
        "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "rtf",
        "json", "html", "htm", "xml", "zip", "rar", "7z", "tar", "gz",
        "apk", "gs", "kt", "java", "js", "ts", "css", "py", "vcf", "ics", "tmp"
    )
    private val GEO_URI_REGEX = Regex(
        "geo:\\s*(-?\\d{1,2}\\.\\d+)\\s*,\\s*(-?\\d{1,3}\\.\\d+)(?:\\?[^\\s]*)?",
        RegexOption.IGNORE_CASE
    )
    private val COORDS_REGEX = Regex("(-?\\d{1,2}\\.\\d{3,})\\s*,\\s*(-?\\d{1,3}\\.\\d{3,})")
    private val COORDS_ENCODED_REGEX = Regex(
        "(-?\\d{1,2}\\.\\d{3,})(?:\\s*,\\s*|%2C(?:\\+|%20|\\s)*)(-?\\d{1,3}\\.\\d{3,})",
        RegexOption.IGNORE_CASE
    )
    private val MAPS_DATA_PIN_COORDS_REGEX = Regex("!3d(-?\\d{1,2}\\.\\d+)!4d(-?\\d{1,3}\\.\\d+)")
    private val LAT_LNG_QUERY_PAIR_REGEX = Regex(
        "(?:[?&])m?lat=(-?\\d{1,2}\\.\\d+)&m?(?:lng|lon)=(-?\\d{1,3}\\.\\d+)",
        RegexOption.IGNORE_CASE
    )
    private val OSM_HASH_COORDS_REGEX = Regex("#map=\\d+(?:\\.\\d+)?/(-?\\d{1,2}\\.\\d+)/(-?\\d{1,3}\\.\\d+)")
    private val PLACE_LINE_REGEX = Regex(
        "^(?:📍|location\\s*:|live location\\s*:|מיקום(?:\\s+חי)?\\s*:)\\s*(.+)$",
        RegexOption.IGNORE_CASE
    )
    private val STANDALONE_LOCATION_HEADER_LINE_REGEX = Regex(
        "^(?:📍|📌)?\\s*(?:location|shared\\s+location|location\\s+shared|current\\s+location|pinned\\s+location|live\\s+location(?:\\s+(?:until\\s+[^\\n]+|ended|active))?|מיקום(?:\\s+חי(?:\\s+עד\\s+[^\\n]+)?|\\s+משותף|\\s+נוכחי|\\s+מוצמד)?|שיתוף\\s+המיקום\\s+החי\\s+הסתיים)\\s*[:\\-–]?$",
        RegexOption.IGNORE_CASE
    )
    private val MAPS_AT_COORDS_REGEX = Regex("@(-?\\d{1,2}\\.\\d+),(-?\\d{1,3}\\.\\d+)")
    private val MAPS_PLACE_SEGMENT_REGEX = Regex("/maps/place/([^/?@]+)", RegexOption.IGNORE_CASE)
    private val CONTACT_PHONE_CANDIDATE_REGEX = Regex(
        "(?:tel:\\s*)?(?:\\+|00)?\\d[\\d\\s().\\-\\u00A0\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]{6,26}\\d"
    )
    private val DATE_LIKE_NUMBER_REGEX = Regex("^(?:\\d{1,2}[./-]\\d{1,2}[./-]\\d{2,4}|\\d{4}[./-]\\d{1,2}[./-]\\d{1,2})$")
    private val BIDI_AND_BOM_REGEX = Regex("[\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]")
    private val BIDI_ONLY_REGEX = Regex("[\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]")
    private val WHITESPACE_RUN_REGEX = Regex("\\s+")
    private val LINE_BREAK_RUN_REGEX = Regex("[\\r\\n]+")
    private val PIN_ENTITY_OR_GLYPH_REGEX = Regex("(?:📍|📌|&#128205;|&#x1f4cd;|&#128204;|&#x1f4cc;)[\\uFE0E\\uFE0F]*", RegexOption.IGNORE_CASE)
    private val PIN_GLYPH_ONLY_REGEX = Regex("(?:📍|📌)[\\uFE0E\\uFE0F]*")
    private val LOCATION_PREFIX_COLON_REGEX = Regex("^(?:location|live location|מיקום(?:\\s+חי)?|מיקום\\s+משותף)\\s*:\\s*", RegexOption.IGNORE_CASE)
    private val LOCATION_PREFIX_FLEX_REGEX = Regex("^(?:location|live location|מיקום(?:\\s+חי)?|מיקום\\s+משותף)\\s*[:\\-–]?\\s*", RegexOption.IGNORE_CASE)
    private val LOCATION_COMPARE_GLYPH_REGEX = Regex("(?:📍|📌|📷|📸|🎥|📹|🖼(?:️)?|&#128205;|&#x1f4cd;|&#128204;|&#x1f4cc;)[\\uFE0E\\uFE0F]*", RegexOption.IGNORE_CASE)
    private val LOCATION_COMPARE_PREFIX_REGEX = Regex("^(?:location|live location|current location|pinned location|shared location|מיקום(?:\\s+חי)?|מיקום\\s+משותף)\\s*[:\\-–]?\\s*", RegexOption.IGNORE_CASE)
    private val LOCATION_COMPARE_PUNCT_REGEX = Regex("[·•,|/\\-–—()\\[\\]'\".:?!\\u2026\\r\\n]+")
    private val LOCATION_GENERIC_CARD_PREFIX_REGEX = Regex(
        "^(?:📍|📌|&#128205;|&#x1f4cd;|location(?:\\s*[:·\\-]\\s*(?:shared\\s+location|location))?$|live location|location shared|shared\\s+(?:a\\s+)?location|sent\\s+(?:a\\s+|live\\s+)?location|send\\s+(?:a\\s+location|your\\s+current\\s+location)|current location|pinned location|מיקום(?:\\s+חי)?|מיקום\\s+משותף|נשלח\\s+מיקום|שית(?:ף|פה|פת)\\s+מיקום(?:\\s+חי)?|שלח(?:ה)?\\s+מיקום)",
        RegexOption.IGNORE_CASE
    )
    private val NON_DOM_ID_CHAR_REGEX = Regex("[^A-Za-z0-9_-]")
    private val VARIATION_SELECTOR_REGEX = Regex("[\uFE0E\uFE0F]")
    private val UNWRAP_BRACKET_REGEX = Regex("""^\[([^\[\]]+)\]$""")
    private val JUMP_LEADING_MEDIA_GLYPH_REGEX = Regex("^(?:📷|📸|🎥|📹|🎞|🎤|🎙|🎵|🎧|🖼|📄|📑|📎|📊|📍|📞|☎|✨|💬|📅|🗓|👤|📇|👥)\\s*")
    private val QUOTE_MEDIA_PREFIX_REGEX = Regex("""^(?:pdf|document|doc|file|מסמך|קובץ)\s*[·•|\-–—:]\s*""")
    private val QUOTE_MEDIA_SUFFIX_REGEX = Regex("""(?:\s*(?:\(|[·•|\-–—])\s*(?:\d{1,2}:\d{2}(?::\d{2})?|\d+\s+(?:page|pages|עמוד|עמודים|items?)|[\d.,]+\s*(?:bytes?|kb|mb|gb|בייטים|ק"ב|מ"ב)|pdf|docx?|xlsx?|pptx?|txt|csv|rtf|zip|rar|7z|apk|vcf|ics|opus|ogg|mp3|m4a|wav|mp4|mov|webm)\s*\)?)+$""")
    private val QUOTE_TIME_TOKEN_REGEX = Regex("""\(?\b\d{1,2}:\d{2}(?::\d{2})?\b\)?""")
    private val QUOTE_PUNCT_REGEX = Regex("""[·•|\-–—():]+""")
    private val QUOTE_DOC_EXT_REGEX = Regex("""^[^/\\]{1,140}\.(pdf|docx?|xlsx?|pptx?|txt|csv|rtf|zip|rar|7z|apk|vcf|ics)$""")
    private val QUOTE_VOICE_PREFIX_REGEX = Regex("""^(?:voice\s+message|voicemail|voice\s+note|audio|ptt|הודעה\s+קולית|הודעת\s+קול|שמע|אודיו)(?:\b|\s|\().*""")
    private val QUOTE_VIDEO_PREFIX_REGEX = Regex("""^(?:video|video\s+message|gif|סרטון|וידאו|גיף|ג'יף)(?:\b|\s|\().*""")
    private val QUOTE_PHOTO_PREFIX_REGEX = Regex("""^(?:photo|image|picture|pic|screenshot|תמונה)(?:\b|\s|\().*""")
    private val CLOCK_DURATION_EXACT_REGEX = Regex("""^\d{1,2}:\d{2}(?::\d{2})?$""")
    private val SHORT_DURATION_EXACT_REGEX = Regex("^\\d{1,2}:\\d{2}$")
    private val SHORT_DURATION_FIND_REGEX = Regex("""\b(\d{1,2}:\d{2})\b""")
    private val PDF_WORD_REGEX = Regex("""\bpdf\b""")
    private val UNDERSCORE_DASH_SPACE_REGEX = Regex("[_\\-\\s]+")
    private val TRAILING_DUP_INDEX_REGEX = Regex("(?:\\s*\\(\\d+\\)|[_-]\\d+)+$")
    private val STEM_CLEAN_CHARS_REGEX = Regex("[_\\-\\s\"'״׳]+")
    private val TEL_URI_PREFIX_REGEX = Regex("^tel:\\s*", RegexOption.IGNORE_CASE)
    private val CONTACT_PREFIX_REGEX = Regex("^(?:contact|איש\\s+קשר)\\s*[·•:\\-–]\\s*", RegexOption.IGNORE_CASE)
    private val MULTI_CONTACT_REGEX = Regex(
        """(?:\band\s+\d+\s+other\s+contacts?\b|\b\d+\s+contacts\b|ו-?\d+\s+אנשי\s+קשר)""",
        RegexOption.IGNORE_CASE
    )
    private val EXPLICIT_GIF_BODY_REGEX = Regex("^(?:🎥|🎞️?)?\\s*(?:gif|sent\\s+a\\s+gif|gif\\s+omitted|גיף|ג'יף|נשלח\\s+גיף|נשלח\\s+ג'יף)$", RegexOption.IGNORE_CASE)
    private val PREVIEW_LOCATION_PREFIX_REGEX = Regex("^(?:location|shared location)\\s*[:·\\-]?\\s*", RegexOption.IGNORE_CASE)
    private val SURROGATE_AND_DINGBAT_REGEX = Regex("[\\uD83C-\\uDBFF\\uDC00-\\uDFFF\\u2600-\\u27BF\\uFE0F]")
    private val REDUNDANT_DOC_PREFIX_REGEX = Regex("^(?:📄|📎|📑|📁|📋|🗂️?|🗒️?|ð·|ð(?:Ÿ\\S{0,3})?)+")
    private val MULTI_MEDIA_COUNT_PLACEHOLDER_REGEX = Regex(
        "^(?:sent\\s+|שלח(?:ה|ת)?\\s+|נשלח(?:ו|ה)?\\s+)?\\d+\\s+(?:photos?|images?|pictures?|videos?|media|תמונות|סרטונים)(?:\\s*\\(\\d+\\))?$",
        RegexOption.IGNORE_CASE
    )
    private val PIP_LEAK_LINE_REGEX = Regex(
        "^(?:this\\s+)?video\\s+is\\s+playing\\s+in\\s+picture[-\\s]?in[-\\s]?picture\\.?$|^playing\\s+in\\s+picture[-\\s]?in[-\\s]?picture\\.?$|^הסרטון\\s+מתנגן\\s+בתמונה\\s+בתוך\\s+תמונה\\.?$",
        RegexOption.IGNORE_CASE
    )
    private val LIVE_LOCATION_DETECT_REGEX = Regex(
        "(?:\\blive\\s+location\\b|מיקום\\s+חי|שיתוף\\s+המיקום\\s+החי)",
        RegexOption.IGNORE_CASE
    )
    private val LIVE_LOCATION_STATUS_LINE_REGEX = Regex(
        "^(?:📍\\s*)?(?:live\\s+location(?:\\s+(?:until\\s+[^\\n]+|ended))?|מיקום\\s+חי(?:\\s+עד\\s+[^\\n]+)?|שיתוף\\s+המיקום\\s+החי\\s+הסתיים)$",
        RegexOption.IGNORE_CASE
    )

    data class LocationCardInfo(
        val title: String,
        val subtitle: String,
        val mapsUrl: String,
        val geoUri: String?,
        val isLive: Boolean = false,
        val liveStatus: String? = null
    )

    fun stripLeakedPictureInPictureLines(raw: String): String {
        if (raw.isBlank()) return raw
        val lines = raw.lines()
        val kept = lines.filterNot { line ->
            val cleaned = NotificationParser.cleanBiDi(NotificationParser.repairMojibake(line)).trim()
            cleaned.isNotEmpty() && PIP_LEAK_LINE_REGEX.matches(cleaned)
        }
        return if (kept.size == lines.size) raw else kept.joinToString("\n").trim()
    }

    fun isLiveLocationText(rawText: String): Boolean {
        val cleaned = NotificationParser.cleanBiDi(NotificationParser.repairMojibake(rawText)).trim()
        return cleaned.isNotEmpty() && LIVE_LOCATION_DETECT_REGEX.containsMatchIn(cleaned)
    }

    fun extractLiveLocationStatus(rawText: String): String? {
        val cleaned = NotificationParser.cleanBiDi(NotificationParser.repairMojibake(rawText)).trim()
        if (cleaned.isEmpty()) return null
        for (line in cleaned.lines()) {
            val trimmed = line.trim().removePrefix("📍").removePrefix("📌").trim()
            if (trimmed.isEmpty()) continue
            val lower = trimmed.lowercase(Locale.ROOT)
            if (lower == "live location ended" || lower == "שיתוף המיקום החי הסתיים") {
                return trimmed
            }
            if (lower.startsWith("live location until ") || lower.startsWith("מיקום חי עד ")) {
                return trimmed
            }
            if (lower == "live location" || lower == "מיקום חי") {
                return "Live location active"
            }
        }
        return if (LIVE_LOCATION_DETECT_REGEX.containsMatchIn(cleaned)) "Live location" else null
    }
    private val DOC_META_REMAINDER_REGEX = Regex("(?:[,•·\\s-]+|\\(\\s*)(?:\\d+\\s+(?:page|pages|עמוד|עמודים)|(?:page|עמוד)\\s*\\d+|\\d+(?:[.,]\\d+)?\\s*(?:bytes?|b|kb|mb|gb|בייטים|ק\"ב|מ\"ב)|pdf|docx?|xlsx?|pptx?|txt|csv|rtf|zip|rar|7z)(?:\\s*\\))?")

    private fun trimTrailingUrlPunctuation(raw: String): String {
        var end = raw.length
        while (end > 0) {
            val ch = raw[end - 1]
            val shouldTrim = when (ch) {
                '.', ',', ';', ':', '!', '?', '…' -> true
                ')' -> raw.substring(0, end).count { it == '(' } < raw.substring(0, end).count { it == ')' }
                else -> false
            }
            if (!shouldTrim) break
            end--
        }
        return raw.substring(0, end)
    }

    fun splitTextWithLinks(rawText: String): List<LinkTextSegment> {
        if (rawText.isEmpty()) return emptyList()
        val segments = mutableListOf<LinkTextSegment>()

        fun appendPlainWithBareLinks(chunk: String) {
            if (chunk.isEmpty()) return
            var bareCursor = 0
            for (match in BARE_DOMAIN_URL_REGEX.findAll(chunk)) {
                val start = match.range.first
                if (start > 0) {
                    val prev = chunk[start - 1]
                    if (prev == '@' || prev == '.' || prev == '/' || prev == ':' || prev.isLetterOrDigit() || prev == '_') {
                        continue
                    }
                }
                val cleanBare = trimTrailingUrlPunctuation(match.value)
                if (cleanBare.isBlank()) continue
                val hostAndPort = cleanBare.substringBefore('/').substringBefore('?').substringBefore('#')
                val host = hostAndPort.substringBefore(':')
                val tld = host.substringAfterLast('.', "").lowercase(Locale.US)
                if (tld.length < 2 || tld.all { it.isDigit() }) continue
                val hasExplicitPathOrQuery = cleanBare.contains('/') || cleanBare.contains('?')
                if (!host.startsWith("www.", ignoreCase = true) && !hasExplicitPathOrQuery && tld in NON_WEB_FILE_EXTENSIONS) {
                    continue
                }
                if (start < bareCursor) continue
                if (start > bareCursor) {
                    segments.add(LinkTextSegment.Plain(chunk.substring(bareCursor, start)))
                }
                segments.add(LinkTextSegment.Url(url = "https://$cleanBare", displayText = cleanBare))
                bareCursor = start + cleanBare.length
            }
            if (bareCursor < chunk.length) {
                segments.add(LinkTextSegment.Plain(chunk.substring(bareCursor)))
            }
        }

        var cursor = 0
        for (match in HTTP_URL_REGEX.findAll(rawText)) {
            val cleanUrl = trimTrailingUrlPunctuation(match.value)
            if (cleanUrl.length <= "http://".length) continue
            if (match.range.first > cursor) {
                appendPlainWithBareLinks(rawText.substring(cursor, match.range.first))
            }
            segments.add(LinkTextSegment.Url(url = cleanUrl, displayText = cleanUrl))
            cursor = match.range.first + cleanUrl.length
        }
        if (cursor < rawText.length) {
            appendPlainWithBareLinks(rawText.substring(cursor))
        }
        return segments
    }

    private val FORWARD_ACTION_UI_LABELS = setOf(
        "forward",
        "forward to",
        "forward to...",
        "forward to…",
        "send to",
        "send to...",
        "send to…",
        "העבר",
        "העבר...",
        "העבר…",
        "העבר אל",
        "העבר אל...",
        "העבר אל…",
        "העברה",
        "העברה אל",
        "העברה אל...",
        "העברה אל…"
    )

    private val MAP_UI_CHROME_LABELS = setOf(
        "google",
        "© google",
        "google map",
        "google maps",
        "map",
        "map data",
        "imagery",
        "terms of use",
        "marker",
        "map marker",
        "static map",
        "open map",
        "view location",
        "zoom in",
        "zoom out",
        "my location",
        "recenter",
        "recenter map",
        "open this area in google maps",
        "open in navigation",
        "open in google maps",
        "view live location",
        "stop sharing",
        "sharing live location",
        "updated just now",
        "tap to view location",
        "מפה",
        "מפת גוגל",
        "מפת google",
        "מפה של גוגל",
        "נתוני מפה",
        "הצג מפה",
        "פתח במפה",
        "צפייה במיקום החי",
        "הפסקת שיתוף",
        "הפסקת השיתוף",
        "משתף מיקום חי",
        "עודכן כרגע",
        "סמן",
        "המיקום שלי",
        "התקרב",
        "התרחק"
    )

    private val KNOWN_LOCATION_ATTRIBUTION_DOMAINS = setOf(
        "wolt.com",
        "maps.apple.com",
        "foursquare.com",
        "instagram.com",
        "facebook.com",
        "tripadvisor.com",
        "tripadvisor.co.il",
        "yelp.com",
        "easy.co.il",
        "ontopo.com",
        "tabit.co.il",
        "mishloha.co.il",
        "10bis.co.il",
        "rest.co.il",
        "google.com"
    )

    private val LOCATION_ATTRIBUTION_DOMAIN_LINE_REGEX = Regex(
        "^(?:https?://)?(?:www\\.|m\\.)?([a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.(?:com|net|org|io|app|co|me|ai|info|biz|co\\.[a-z]{2}|org\\.[a-z]{2}|gov\\.[a-z]{2}))(?:/[^\\s]*)?$",
        RegexOption.IGNORE_CASE
    )

    private val TRAILING_LOCATION_ATTRIBUTION_REGEX = Regex(
        "(?:[\\s·•,|\\-(]+)(?:https?://)?(?:www\\.|m\\.)?([a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.(?:com|net|org|io|app|co|me|ai|info|biz|co\\.[a-z]{2}|org\\.[a-z]{2}|gov\\.[a-z]{2}))(?:/[^\\s)]*)?[\\s.,;·•|\\-\\])]*$",
        RegexOption.IGNORE_CASE
    )

    fun isLocationAttributionDomainToken(raw: String?): Boolean {
        val cleaned = raw?.trim()?.trim('.', ',', ';', '·', '•', '|', '-', '(', ')', '[', ']') ?: return false
        if (cleaned.isEmpty() || cleaned.contains(' ')) return false
        if (isGoogleMapsUrl(cleaned)) return false
        val match = LOCATION_ATTRIBUTION_DOMAIN_LINE_REGEX.matchEntire(cleaned) ?: return false
        val domain = match.groupValues[1].lowercase(Locale.US)
        if (domain in KNOWN_LOCATION_ATTRIBUTION_DOMAINS) return true
        // Bare domain without scheme inside a location card (e.g. "wolt.com", "maps.apple.com")
        return !cleaned.contains("://") && domain.contains('.')
    }

    fun stripTrailingLocationAttributionDomain(raw: String): String {
        val cleaned = NotificationParser.cleanBiDi(NotificationParser.repairMojibake(raw))
        val nonDomainLines = mutableListOf<String>()
        for (line in cleaned.lines()) {
            var working = line.trim()
            if (working.isEmpty()) continue
            if (isLocationAttributionDomainToken(working)) continue
            while (true) {
                val match = TRAILING_LOCATION_ATTRIBUTION_REGEX.find(working) ?: break
                val matchedToken = match.value
                    .trimStart(' ', '·', '•', ',', '|', '-', '(', '[')
                    .trimEnd(' ', '.', ',', ';', '·', '•', '|', '-', ']', ')')
                if (isGoogleMapsUrl(matchedToken)) break
                val candidateDomain = match.groupValues[1]
                if (!isLocationAttributionDomainToken(candidateDomain)) break
                working = working.substring(0, match.range.first).trimEnd(' ', '·', '•', ',', '|', '-', ';', '(', '[')
            }
            if (working.isNotBlank() && !isLocationAttributionDomainToken(working)) {
                nonDomainLines.add(working)
            }
        }
        return nonDomainLines.joinToString("\n").trim()
    }

    private val LOCATION_PLACEHOLDER_LABELS = setOf(
        "location",
        "location: location",
        "location: shared location",
        "live location",
        "location shared",
        "shared location",
        "shared a location",
        "sent location",
        "sent a location",
        "send a location",
        "send your current location",
        "sent live location",
        "shared live location",
        "current location",
        "pinned location",
        "מיקום",
        "מיקום חי",
        "מיקום זה",
        "נשלח מיקום",
        "שיתף מיקום",
        "שיתפה מיקום",
        "שיתף מיקום חי",
        "שיתפה מיקום חי",
        "שיתפת מיקום",
        "שלח מיקום",
        "שלחה מיקום",
        "מיקום משותף",
        "live location ended",
        "שיתוף המיקום החי הסתיים",
        "today",
        "yesterday",
        "monday",
        "tuesday",
        "wednesday",
        "thursday",
        "friday",
        "saturday",
        "sunday",
        "היום",
        "אתמול",
        "שלשום",
        "יום ראשון",
        "יום שני",
        "יום שלישי",
        "יום רביעי",
        "יום חמישי",
        "יום שישי",
        "יום שבת",
        "שבת"
    )

    private val LOCATION_DATE_OR_TIME_DIVIDER_REGEX = Regex(
        "^(?:\\d{1,2}[./\\-]\\d{1,2}(?:[./\\-]\\d{2,4})?|\\d{4}-\\d{2}-\\d{2}|\\d{1,2}:\\d{2}(?:\\s?[ap]m)?|(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\\s+\\d{1,2}(?:,?\\s+\\d{2,4})?)$",
        RegexOption.IGNORE_CASE
    )

    private fun normalizeLocationUiToken(raw: String): String {
        return NotificationParser.repairMojibake(raw)
            .replace(BIDI_AND_BOM_REGEX, "")
            .replace('\u2026', '.')
            .replace(PIN_ENTITY_OR_GLYPH_REGEX, " ")
            .replace(WHITESPACE_RUN_REGEX, " ")
            .trim()
            .trim('[', ']', '(', ')', '•', '·', '-', ':', '.', ' ')
            .lowercase(Locale.ROOT)
    }

    fun isForwardActionUiLabel(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val rawNorm = NotificationParser.repairMojibake(raw)
            .replace(BIDI_AND_BOM_REGEX, "")
            .replace(WHITESPACE_RUN_REGEX, " ")
            .trim()
            .lowercase(Locale.ROOT)
        if (rawNorm in FORWARD_ACTION_UI_LABELS) return true
        val stripped = normalizeLocationUiToken(raw)
        if (stripped.isBlank()) return false
        if (stripped in FORWARD_ACTION_UI_LABELS ||
            stripped.startsWith("forward to") ||
            stripped.startsWith("send to") ||
            stripped.startsWith("העברה אל") ||
            stripped.startsWith("העבר אל") ||
            stripped.startsWith("העבר")
        ) return true
        return false
    }

    fun isMapUiChromeLabel(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val stripped = normalizeLocationUiToken(raw)
        return stripped.isNotBlank() && stripped in MAP_UI_CHROME_LABELS
    }

    fun isNonAddressLocationUiNoise(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return true
        if (isForwardActionUiLabel(raw) || isMapUiChromeLabel(raw)) return true
        if (isLocationAttributionDomainToken(raw)) return true
        val lines = raw.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }
        if (lines.isEmpty()) return true
        return lines.all { rawLine ->
            if (isLocationAttributionDomainToken(rawLine)) return@all true
            val norm = normalizeLocationUiToken(rawLine)
            norm.isBlank() ||
                norm in LOCATION_PLACEHOLDER_LABELS ||
                norm in MAP_UI_CHROME_LABELS ||
                norm in FORWARD_ACTION_UI_LABELS ||
                LIVE_LOCATION_STATUS_LINE_REGEX.matches(norm) ||
                LOCATION_DATE_OR_TIME_DIVIDER_REGEX.matches(norm) ||
                norm.startsWith("forward to") ||
                norm.startsWith("send to") ||
                norm.startsWith("העברה אל") ||
                norm.startsWith("העבר אל") ||
                norm.startsWith("העבר")
        }
    }

    fun isGoogleMapsUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.US)
        return lower.contains("://maps.google.") ||
            lower.contains("://maps.googleapis.com/maps/api/staticmap") ||
            lower.contains("://www.google.") && lower.contains("/maps") ||
            lower.contains("://google.") && lower.contains("/maps") ||
            lower.contains("://maps.app.goo.gl/") ||
            lower.contains("://goo.gl/maps/") ||
            lower.contains("://waze.com/") ||
            lower.contains("://www.waze.com/") ||
            lower.contains("://ul.waze.com/") ||
            (lower.contains("://maps.apple.com/") && (lower.contains("?") || lower.substringAfter("://maps.apple.com/").isNotBlank())) ||
            lower.contains("://www.openstreetmap.org/") ||
            lower.contains("://openstreetmap.org/") ||
            lower.contains("://osm.org/")
    }

    private fun extractQueryParam(url: String, paramName: String): String? {
        val queryStart = url.indexOf('?')
        if (queryStart < 0) return null
        val queryStr = url.substring(queryStart + 1).substringBefore('#')
        for (pair in queryStr.split('&')) {
            val eqIdx = pair.indexOf('=')
            val key = if (eqIdx >= 0) pair.substring(0, eqIdx) else pair
            if (key.equals(paramName, ignoreCase = true) && eqIdx >= 0) {
                val rawVal = pair.substring(eqIdx + 1)
                val decoded = runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrNull()?.trim()
                if (!decoded.isNullOrBlank()) return decoded
            }
        }
        return null
    }

    private fun isValidCoordinatePair(latStr: String, lngStr: String): Boolean {
        val lat = latStr.toDoubleOrNull() ?: return false
        val lng = lngStr.toDoubleOrNull() ?: return false
        return lat in -90.0..90.0 && lng in -180.0..180.0 && (lat != 0.0 || lng != 0.0)
    }

    /**
     * Extracts the underlying GPS coordinates (`lat,lng`) from any Google Maps URL, `geo:` URI,
     * static map query parameter, `!3d...!4d...` pin payload, `@lat,lng` segment, or raw coordinate pair.
     */
    fun extractCoordinatesPair(raw: String?): String? {
        val input = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
        // 1) Google Maps exact pin data coordinates: !3d<lat>!4d<lng>
        MAPS_DATA_PIN_COORDS_REGEX.find(input)?.let { m ->
            if (isValidCoordinatePair(m.groupValues[1], m.groupValues[2])) {
                return "${m.groupValues[1]},${m.groupValues[2]}"
            }
        }
        // 2) geo:<lat>,<lng> URI (ignoring geo:0,0 placeholder)
        GEO_URI_REGEX.find(input)?.let { m ->
            if (isValidCoordinatePair(m.groupValues[1], m.groupValues[2])) {
                return "${m.groupValues[1]},${m.groupValues[2]}"
            }
        }
        // 3) Query params containing coordinates (ll, q, query, center, destination, sll, markers)
        if (input.contains('?')) {
            for (param in listOf("ll", "q", "query", "center", "destination", "sll", "markers")) {
                val decoded = extractQueryParam(input, param) ?: continue
                COORDS_REGEX.find(decoded)?.let { m ->
                    if (isValidCoordinatePair(m.groupValues[1], m.groupValues[2])) {
                        return "${m.groupValues[1]},${m.groupValues[2]}"
                    }
                }
            }
            LAT_LNG_QUERY_PAIR_REGEX.find(input)?.let { m ->
                if (isValidCoordinatePair(m.groupValues[1], m.groupValues[2])) {
                    return "${m.groupValues[1]},${m.groupValues[2]}"
                }
            }
        }
        // 4) Google Maps @<lat>,<lng> viewport coordinates or OpenStreetMap #map=zoom/lat/lng
        MAPS_AT_COORDS_REGEX.find(input)?.let { m ->
            if (isValidCoordinatePair(m.groupValues[1], m.groupValues[2])) {
                return "${m.groupValues[1]},${m.groupValues[2]}"
            }
        }
        OSM_HASH_COORDS_REGEX.find(input)?.let { m ->
            if (isValidCoordinatePair(m.groupValues[1], m.groupValues[2])) {
                return "${m.groupValues[1]},${m.groupValues[2]}"
            }
        }
        // 5) Raw or URL-encoded coordinate pair (lat,lng or lat%2Clng)
        COORDS_ENCODED_REGEX.find(input)?.let { m ->
            if (isValidCoordinatePair(m.groupValues[1], m.groupValues[2])) {
                return "${m.groupValues[1]},${m.groupValues[2]}"
            }
        }
        return null
    }

    /**
     * Extracts a direct Google Maps / Waze URL from message text so short or deep map URLs
     * (`maps.app.goo.gl/...`, `maps.google.com/...`, `waze.com/...`) are preserved directly.
     */
    fun extractDirectMapsUrl(rawText: String?): String? {
        val cleaned = rawText?.let { NotificationParser.cleanBiDi(NotificationParser.repairMojibake(it)) }
            ?.takeIf { it.isNotBlank() }
            ?: return null
        return splitTextWithLinks(cleaned)
            .filterIsInstance<LinkTextSegment.Url>()
            .map { it.url.trim() }
            .firstOrNull { isGoogleMapsUrl(it) }
    }

    private fun extractLocationFromMapsUrl(url: String, fullText: String): String? {
        val urlCoords = extractCoordinatesPair(url)
        val placeLabel = run {
            var label: String? = null
            for (param in listOf("query", "q", "destination")) {
                val valDecoded = extractQueryParam(url, param)
                if (!valDecoded.isNullOrBlank() &&
                    !isNonAddressLocationUiNoise(valDecoded) &&
                    COORDS_REGEX.matchEntire(valDecoded.trim()) == null
                ) {
                    label = valDecoded
                    break
                }
            }
            if (label == null) {
                MAPS_PLACE_SEGMENT_REGEX.find(url)?.let { m ->
                    val decoded = runCatching {
                        URLDecoder.decode(m.groupValues[1].replace('+', ' '), "UTF-8")
                    }.getOrNull()?.trim()
                    if (!decoded.isNullOrBlank() &&
                        !isNonAddressLocationUiNoise(decoded) &&
                        COORDS_REGEX.matchEntire(decoded) == null
                    ) {
                        label = decoded
                    }
                }
            }
            label
        }

        // Priority 1: Always preserve exact GPS coordinates from the URL (optionally paired with readable place label)
        if (urlCoords != null) {
            return if (!placeLabel.isNullOrBlank() && !placeLabel.contains(urlCoords)) {
                "$placeLabel, $urlCoords"
            } else {
                urlCoords
            }
        }

        // Priority 2: Direct short/deep Maps/Waze link without embedded coordinates -> keep the direct URL intact
        val lower = url.lowercase(Locale.US)
        val isDeepShortLink = lower.contains("maps.app.goo.gl/") ||
            lower.contains("goo.gl/maps/") ||
            lower.contains("g.co/kgs/") ||
            ((lower.contains("waze.com/") || lower.contains("ul.waze.com/")) && url.substringAfter("://").contains('/'))
        if (isDeepShortLink && placeLabel == null) {
            return url
        }

        // Priority 3: Readable query / place segment from URL
        if (!placeLabel.isNullOrBlank()) {
            val textCoords = extractCoordinatesPair(fullText)
            return if (textCoords != null && !placeLabel.contains(textCoords)) "$placeLabel, $textCoords" else placeLabel
        }

        // Priority 4: Coordinates or non-URL hint in message body
        extractCoordinatesPair(fullText)?.let { return it }
        val nonUrlHint = fullText.lines()
            .map { NotificationParser.cleanBiDi(it).replace("📍", "").trim() }
            .firstOrNull { line ->
                line.length >= 2 &&
                    !line.contains("http://", ignoreCase = true) &&
                    !line.contains("https://", ignoreCase = true) &&
                    !isNonAddressLocationUiNoise(line)
            }
        if (nonUrlHint != null) return nonUrlHint
        return if (isDeepShortLink) url else null
    }

    fun extractLocationQueries(rawText: String): List<String> {
        if (rawText.isBlank()) return emptyList()
        val queries = linkedSetOf<String>()
        val cleaned = NotificationParser.cleanBiDi(NotificationParser.repairMojibake(rawText))

        for (segment in splitTextWithLinks(cleaned)) {
            if (segment is LinkTextSegment.Url && isGoogleMapsUrl(segment.url)) {
                extractLocationFromMapsUrl(segment.url, cleaned)
                    ?.trim()
                    ?.takeIf { it.isNotBlank() && !isNonAddressLocationUiNoise(it) }
                    ?.let { queries.add(it) }
            }
        }

        for (match in GEO_URI_REGEX.findAll(cleaned)) {
            val fullUri = match.value
            val lat = match.groupValues[1].toDoubleOrNull() ?: 0.0
            val lng = match.groupValues[2].toDoubleOrNull() ?: 0.0
            val qParam = extractQueryParam(fullUri, "q")
                ?.trim()
                ?.takeIf { it.isNotBlank() && !isNonAddressLocationUiNoise(it) }
            val coords = if (lat != 0.0 || lng != 0.0) "${match.groupValues[1]},${match.groupValues[2]}" else null
            val combined = when {
                coords != null && qParam != null && !qParam.contains(coords) -> "$qParam, $coords"
                coords != null -> coords
                else -> qParam
            }
            combined?.let { queries.add(it) }
        }

        val foundCoords = mutableListOf<String>()
        for (match in COORDS_REGEX.findAll(cleaned)) {
            val lat = match.groupValues[1].toDoubleOrNull()
            val lng = match.groupValues[2].toDoubleOrNull()
            if (lat != null && lng != null && lat in -90.0..90.0 && lng in -180.0..180.0 && (lat != 0.0 || lng != 0.0)) {
                foundCoords.add("${match.groupValues[1]},${match.groupValues[2]}")
            }
        }

        val placeLines = mutableListOf<String>()
        val cleanedLines = cleaned.lines().map { it.trim() }
        val consumedIndices = HashSet<Int>()
        for ((idx, trimmedLine) in cleanedLines.withIndex()) {
            if (idx in consumedIndices) continue
            val match = PLACE_LINE_REGEX.find(trimmedLine)
            val isStandaloneHeader = match == null && STANDALONE_LOCATION_HEADER_LINE_REGEX.matches(trimmedLine)
            if (match == null && !isStandaloneHeader) continue
            var place = if (match != null) {
                match.groupValues[1]
                    .replace(HTTP_URL_REGEX, "")
                    .replace(LOCATION_PREFIX_COLON_REGEX, "")
                    .trim()
            } else {
                ""
            }
            if (place.isNotEmpty() && COORDS_REGEX.matchEntire(place) != null) continue
            val hasExplicitPrefix = !trimmedLine.startsWith("📍")
            val isPlaceholderLeadLine = isStandaloneHeader || isNonAddressLocationUiNoise(place)
            val isAddressCandidateLine: (String) -> Boolean = { next ->
                next.length in 2..140 &&
                    !next.contains("http://", ignoreCase = true) &&
                    !next.contains("https://", ignoreCase = true) &&
                    !PLACE_LINE_REGEX.containsMatchIn(next) &&
                    !isNonAddressLocationUiNoise(next) &&
                    COORDS_REGEX.matchEntire(next) == null &&
                    !next.endsWith("?") &&
                    !next.endsWith("!") &&
                    next.split(WHITESPACE_RUN_REGEX).size <= 16
            }
            if (isPlaceholderLeadLine) {
                // Promote address/place lines stacked right under a "📍 Location" / "📍 Shared Location" line
                val firstPlaceLineIdx = (idx + 1).takeIf { nextIdx ->
                    cleanedLines.getOrNull(nextIdx)?.let(isAddressCandidateLine) == true
                }
                if (firstPlaceLineIdx != null) {
                    var promoted = cleanedLines[firstPlaceLineIdx]
                    consumedIndices.add(firstPlaceLineIdx)
                    val secondAddressIdx = firstPlaceLineIdx + 1
                    val secondAddress = cleanedLines.getOrNull(secondAddressIdx)?.takeIf(isAddressCandidateLine)
                    if (!secondAddress.isNullOrBlank() && !promoted.contains(secondAddress, ignoreCase = true)) {
                        promoted = if (secondAddress.startsWith(promoted, ignoreCase = true)) {
                            secondAddress
                        } else {
                            "$promoted, $secondAddress"
                        }
                        consumedIndices.add(secondAddressIdx)
                        val thirdAddressIdx = firstPlaceLineIdx + 2
                        val thirdAddress = cleanedLines.getOrNull(thirdAddressIdx)?.takeIf(isAddressCandidateLine)
                        if (!thirdAddress.isNullOrBlank() && !promoted.contains(thirdAddress, ignoreCase = true)) {
                            promoted = "$promoted, $thirdAddress"
                            consumedIndices.add(thirdAddressIdx)
                        }
                    }
                    placeLines.add(promoted)
                }
                continue
            }
            val looksConversationalSentence = if (hasExplicitPrefix) {
                false
            } else {
                place.endsWith("!") ||
                    place.endsWith("?") ||
                    place.length > 140 ||
                    (place.split(WHITESPACE_RUN_REGEX).size > 12 &&
                        !place.contains('·') &&
                        !place.contains(','))
            }
            if (place.length >= 2 && !looksConversationalSentence) {
                val nextAddressIdx = idx + 1
                val nextAddressLine = cleanedLines.getOrNull(nextAddressIdx)?.takeIf(isAddressCandidateLine)
                if (!nextAddressLine.isNullOrBlank() && !place.contains(nextAddressLine, ignoreCase = true)) {
                    place = if (nextAddressLine.startsWith(place, ignoreCase = true)) {
                        nextAddressLine
                    } else {
                        "$place, $nextAddressLine"
                    }
                    consumedIndices.add(nextAddressIdx)
                    val thirdAddressIdx = idx + 2
                    val thirdAddressLine = cleanedLines.getOrNull(thirdAddressIdx)?.takeIf(isAddressCandidateLine)
                    if (!thirdAddressLine.isNullOrBlank() && !place.contains(thirdAddressLine, ignoreCase = true)) {
                        place = "$place, $thirdAddressLine"
                        consumedIndices.add(thirdAddressIdx)
                    }
                }
                placeLines.add(place)
            }
        }

        if (placeLines.isNotEmpty()) {
            for (p in placeLines) {
                if (foundCoords.isNotEmpty()) {
                    for (c in foundCoords) {
                        if (!p.contains(c)) {
                            queries.add("$p, $c")
                        } else {
                            queries.add(p)
                        }
                    }
                } else {
                    queries.add(p)
                }
            }
        } else if (queries.isEmpty()) {
            queries.addAll(foundCoords)
        }

        return queries
            .map { stripTrailingLocationAttributionDomain(it).trim() }
            .filter { it.isNotBlank() && !isNonAddressLocationUiNoise(it) }
            .distinctBy { it.lowercase(Locale.ROOT) }
    }

    fun buildGeoLocationUri(coords: String?, placeName: String?): String {
        val cleanCoords = coords?.trim()?.takeIf { it.isNotBlank() }
        val cleanName = placeName?.trim()?.takeIf { it.isNotBlank() && !isNonAddressLocationUiNoise(it) }
        if (cleanCoords != null) {
            val coordMatch = COORDS_REGEX.matchEntire(cleanCoords)
            if (coordMatch != null) {
                val lat = coordMatch.groupValues[1].toDoubleOrNull()
                val lng = coordMatch.groupValues[2].toDoubleOrNull()
                if (lat != null && lng != null && lat in -90.0..90.0 && lng in -180.0..180.0 && (lat != 0.0 || lng != 0.0)) {
                    val c = "${coordMatch.groupValues[1]},${coordMatch.groupValues[2]}"
                    return if (!cleanName.isNullOrBlank()) {
                        val encName = URLEncoder.encode(cleanName, "UTF-8").replace("+", "%20")
                        "geo:$c?q=$c($encName)"
                    } else {
                        "geo:$c?q=$c"
                    }
                }
            }
        }
        if (!cleanName.isNullOrBlank()) {
            val encoded = URLEncoder.encode(cleanName, "UTF-8").replace("+", "%20")
            return "geo:0,0?q=$encoded"
        }
        return ""
    }

    fun buildGeoLocationUri(query: String): String {
        val trimmed = query.trim()
        if (trimmed.isBlank() || isNonAddressLocationUiNoise(trimmed)) return ""
        val coordMatch = COORDS_REGEX.matchEntire(trimmed)
        if (coordMatch != null) {
            val lat = coordMatch.groupValues[1].toDoubleOrNull()
            val lng = coordMatch.groupValues[2].toDoubleOrNull()
            if (lat != null && lng != null && lat in -90.0..90.0 && lng in -180.0..180.0) {
                if (lat == 0.0 && lng == 0.0) return ""
                val coords = "${coordMatch.groupValues[1]},${coordMatch.groupValues[2]}"
                return "geo:$coords?q=$coords"
            }
        }
        val embeddedCoords = COORDS_REGEX.find(trimmed)
        if (embeddedCoords != null) {
            val coords = "${embeddedCoords.groupValues[1]},${embeddedCoords.groupValues[2]}"
            val name = trimmed.replace(embeddedCoords.value, "").trim(',', ' ', '\n')
            return buildGeoLocationUri(coords = coords, placeName = name.takeIf { it.isNotBlank() })
        }
        val encoded = URLEncoder.encode(trimmed, "UTF-8").replace("+", "%20")
        return "geo:0,0?q=$encoded"
    }

    fun buildGeoLocationUriFromUrl(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.startsWith("geo:", ignoreCase = true)) {
            val q = extractQueryParam(trimmed, "q")
            if (!q.isNullOrBlank() && !isNonAddressLocationUiNoise(q)) return trimmed
            val m = GEO_URI_REGEX.find(trimmed) ?: return null
            val lat = m.groupValues[1].toDoubleOrNull() ?: 0.0
            val lng = m.groupValues[2].toDoubleOrNull() ?: 0.0
            return if (lat != 0.0 || lng != 0.0) trimmed else null
        }
        if (!isGoogleMapsUrl(trimmed)) return null
        val extracted = extractLocationFromMapsUrl(trimmed, trimmed)
            ?.takeIf { it.isNotBlank() && it != trimmed && !isNonAddressLocationUiNoise(it) }
            ?: return null
        return buildGeoLocationUri(extracted).takeIf { it.isNotBlank() }
    }

    fun buildGoogleMapsSearchUrl(query: String): String? {
        val trimmed = stripTrailingLocationAttributionDomain(query).trim()
        if (trimmed.isBlank() || isNonAddressLocationUiNoise(trimmed)) return null
        // 1) Prefer exact GPS coordinates -> standard Google Maps Search API universal link
        extractCoordinatesPair(trimmed)?.let { coords ->
            return "https://www.google.com/maps/search/?api=1&query=$coords"
        }
        // 2) Preserve direct short/deep Google Maps / Waze URLs when no coordinates are embedded
        if ((trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true)) &&
            isGoogleMapsUrl(trimmed)
        ) {
            return trimmed
        }
        // 3) Fallback to place/address query via Google Maps Search API universal link
        return "https://www.google.com/maps/search/?api=1&query=${URLEncoder.encode(trimmed, "UTF-8")}"
    }

    fun extractGoogleMapsSearchUrls(rawText: String): List<String> {
        return extractLocationQueries(rawText)
            .mapNotNull(::buildGoogleMapsSearchUrl)
            .distinct()
    }

    private val HTML_MENTION_SPAN_REGEX = Regex(
        "(^|(?<=[\\s(\\[\"',:\\-–]))(@[\\p{L}\\p{N}_+\\-\\u0590-\\u05FF\\u0600-\\u06FF]+(?:\\.[\\p{L}\\p{N}_+\\-]+)*)"
    )

    private fun escapeAndHighlightMentions(
        plainText: String,
        knownMultiWordMentionNames: List<String> = emptyList()
    ): String {
        val sb = StringBuilder()
        var lastIdx = 0
        var idx = 0
        while (idx < plainText.length) {
            val atPos = plainText.indexOf('@', idx)
            if (atPos < 0) break
            val prevOk = atPos == 0 || plainText[atPos - 1].let {
                it.isWhitespace() || it in "([\"',:-–"
            }
            if (!prevOk) {
                idx = atPos + 1
                continue
            }
            var matchedEnd = -1
            val afterAt = plainText.substring(atPos + 1)
            for (name in knownMultiWordMentionNames) {
                if (afterAt.startsWith(name, ignoreCase = true)) {
                    val candidateEnd = atPos + 1 + name.length
                    val nextOk = candidateEnd >= plainText.length || !plainText[candidateEnd].isLetterOrDigit()
                    if (nextOk) {
                        matchedEnd = candidateEnd
                        break
                    }
                }
            }
            if (matchedEnd < 0) {
                val singleMatch = HTML_MENTION_SPAN_REGEX.matchAt(plainText, atPos)
                val tokenGroup = singleMatch?.groups?.get(2)
                if (tokenGroup != null && tokenGroup.range.first == atPos) {
                    matchedEnd = tokenGroup.range.last + 1
                }
            }
            if (matchedEnd > atPos + 1) {
                if (atPos > lastIdx) {
                    sb.append(escapeHtml(plainText.substring(lastIdx, atPos)))
                }
                sb.append("""<span class="wa-mention">${escapeHtml(plainText.substring(atPos, matchedEnd))}</span>""")
                lastIdx = matchedEnd
                idx = matchedEnd
            } else {
                idx = atPos + 1
            }
        }
        if (lastIdx < plainText.length) {
            sb.append(escapeHtml(plainText.substring(lastIdx)))
        }
        return sb.toString().replace("\n", "<br>")
    }

    private fun formatLinkedBodyHtml(
        rawText: String,
        knownMultiWordMentionNames: List<String> = emptyList()
    ): String {
        val segments = splitTextWithLinks(rawText)
        if (segments.isEmpty()) return ""
        val sb = StringBuilder()
        for (segment in segments) {
            when (segment) {
                is LinkTextSegment.Plain -> {
                    sb.append(escapeAndHighlightMentions(segment.text, knownMultiWordMentionNames))
                }
                is LinkTextSegment.Url -> {
                    val escapedHref = escapeHtml(segment.url)
                    val escapedDisplay = escapeHtml(segment.displayText)
                    sb.append("""<a class="msg-link" href="$escapedHref" target="_blank" rel="noopener noreferrer">$escapedDisplay</a>""")
                }
            }
        }
        return sb.toString()
    }

    private val IMAGE_FILE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif", "heic", "heif")
    private val DRIVE_FILE_ID_REGEX = Regex("""(?:/file/d/|[?&]id=)([A-Za-z0-9_-]{8,128})""")

    private fun isImageAttachment(
        att: MediaAttachment,
        rawFileName: String,
        cleanRelPath: String
    ): Boolean {
        if (att.category == MediaCategory.STICKERS) return false
        if (att.category == MediaCategory.IMAGES) return true
        if (att.mimeType?.trim()?.startsWith("image/", ignoreCase = true) == true) return true
        val extFromName = rawFileName.substringAfterLast('.', "").lowercase()
        if (extFromName in IMAGE_FILE_EXTENSIONS) return true
        val extFromPath = cleanRelPath.substringAfterLast('.', "").lowercase()
        return extFromPath in IMAGE_FILE_EXTENSIONS
    }

    private fun extractDriveFileIdFromUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val match = DRIVE_FILE_ID_REGEX.find(url) ?: return null
        return sanitizeDriveFileId(match.groupValues[1])
    }

    private fun resolveInlineImageUri(
        att: MediaAttachment,
        cleanGroupFolder: String,
        pathPrefix: String,
        forDrive: Boolean,
        imageDataUriProvider: ((groupFolderName: String, attachment: MediaAttachment) -> String?)?,
        allowBase64Embed: Boolean = true,
        resolvedDriveHref: String? = null
    ): String? {
        val rawRelPath = sanitizeRelativePath(att.relativePath)
        val rawFileName = att.fileName.trim().ifBlank { rawRelPath.substringAfterLast('/') }
        val cleanRelPath = if (rawRelPath.contains('/')) {
            rawRelPath
        } else {
            "Images/${rawRelPath.ifBlank { rawFileName }}"
        }
        if (allowBase64Embed) {
            val embedded = imageDataUriProvider?.invoke(cleanGroupFolder, att)
                ?.takeIf { it.isNotBlank() }
                ?: att.thumbnailDataUri?.takeIf { it.isNotBlank() }
            if (embedded != null) return embedded
        }
        if (att.category == MediaCategory.STICKERS) {
            return if (!forDrive && imageDataUriProvider != null && cleanRelPath.isNotBlank()) {
                "$pathPrefix${encodeRelativePath(cleanRelPath)}"
            } else {
                null
            }
        }
        if (forDrive) {
            val driveId = sanitizeDriveFileId(att.driveFileId)
                ?: extractDriveFileIdFromUrl(resolvedDriveHref)
            if (driveId != null) {
                return "https://lh3.googleusercontent.com/d/$driveId=w1000"
            }
            return if (cleanRelPath.isNotBlank()) {
                "$pathPrefix${encodeRelativePath(cleanRelPath)}"
            } else {
                null
            }
        }
        return if (cleanRelPath.isNotBlank()) {
            "$pathPrefix${encodeRelativePath(cleanRelPath)}"
        } else {
            null
        }
    }

    private fun renderLocationCardHtml(
        title: String,
        subtitle: String,
        mapsUrl: String?,
        geoUri: String?,
        @Suppress("UNUSED_PARAMETER")
        mapPreviewImageUri: String? = null,
        isLive: Boolean = false
    ): String {
        val subtitleHtml = if (subtitle.isNotBlank() && !subtitle.equals(title, ignoreCase = true)) {
            """<span class="wa-location-subtitle" dir="auto">${escapeHtml(subtitle)}</span>"""
        } else {
            ""
        }
        val liveBadgeHtml = if (isLive) {
            """<span class="wa-location-live-badge">LIVE</span>"""
        } else {
            ""
        }
        val mapSvg = """<svg class="wa-location-grid" viewBox="0 0 300 110" preserveAspectRatio="xMidYMid slice" aria-hidden="true"><rect width="300" height="110" fill="var(--map-bg)"/><rect x="18" y="38" width="48" height="24" rx="5" fill="var(--map-block)"/><rect x="220" y="16" width="54" height="32" rx="5" fill="var(--map-block)"/><path d="M0 54 L300 46 M148 0 L152 110" stroke="var(--map-road-minor)" stroke-width="2" fill="none"/><path d="M0 32 L300 22 M0 74 L300 84 M78 0 L92 110 M212 0 L196 110 M136 0 L144 110" stroke="var(--map-road)" stroke-width="5.5" fill="none" stroke-linecap="round"/></svg>"""
        val previewBannerHtml = """
            <span class="wa-location-map-preview">
                $mapSvg
                $liveBadgeHtml
                <span class="wa-location-pin" aria-hidden="true">
                    <svg viewBox="0 0 24 24" width="22" height="22"><path d="M12 2C8.13 2 5 5.13 5 9c0 5.25 7 13 7 13s7-7.75 7-13c0-3.87-3.13-7-7-7zm0 9.5a2.5 2.5 0 1 1 0-5 2.5 2.5 0 0 1 0 5z" fill="currentColor"/></svg>
                </span>
            </span>
        """.trimIndent()
        val defaultTitle = if (isLive) "Live Location" else "Shared Location"
        val cleanMapsUrl = mapsUrl?.trim()?.takeIf { it.isNotBlank() }
        val footerHtml = """
                <span class="wa-location-footer">
                    <span class="wa-location-meta">
                        <span class="wa-location-title" dir="auto">${escapeHtml(title.ifBlank { defaultTitle })}</span>
                        $subtitleHtml
                    </span>
                    ${if (cleanMapsUrl != null) """<span class="wa-location-cta">Open in Google Maps</span>""" else ""}
                </span>
        """.trimIndent()
        val bodyContent = """
                $previewBannerHtml
                $footerHtml
        """.trimIndent()
        if (cleanMapsUrl == null) {
            return """
                <div class="wa-location-card wa-location-unavailable">
                    $bodyContent
                </div>
            """.trimIndent()
        }
        val escapedHref = escapeHtml(cleanMapsUrl)
        return """
            <a class="wa-location-card" href="$escapedHref" target="_blank" rel="noopener noreferrer">
                $bodyContent
            </a>
        """.trimIndent()
    }

    fun extractLocationCardInfos(rawText: String): List<LocationCardInfo> {
        val cleaned = stripLeakedPictureInPictureLines(
            NotificationParser.stripStrayCameraPrefixFromLocation(rawText)
        )
        if (cleaned.isBlank() || NotificationParser.isGenericMediaPlaceholderOnly(cleaned)) return emptyList()
        val isLive = isLiveLocationText(cleaned)
        val liveStatus = if (isLive) extractLiveLocationStatus(cleaned) else null
        val queries = extractLocationQueries(cleaned)
        val directMsgMapsUrl = extractDirectMapsUrl(cleaned)
        if (queries.isEmpty()) {
            if (isGenericWhatsAppLocationCardText(cleaned) || isLive) {
                return listOf(
                    LocationCardInfo(
                        title = if (isLive) "Live Location" else "Shared Location",
                        subtitle = liveStatus ?: if (directMsgMapsUrl == null) "Address unavailable" else "",
                        mapsUrl = directMsgMapsUrl.orEmpty(),
                        geoUri = null,
                        isLive = isLive,
                        liveStatus = liveStatus
                    )
                )
            }
            return emptyList()
        }
        val specsByTarget = LinkedHashMap<String, LocationCardInfo>()
        val defaultTitle = if (isLive) "Live Location" else "Shared Location"
        queries.forEach { query ->
            val trimmedQ = query.trim()
            val queryIsDirectMapsUrl = (trimmedQ.startsWith("https://", ignoreCase = true) ||
                trimmedQ.startsWith("http://", ignoreCase = true)) && isGoogleMapsUrl(trimmedQ)
            val coords = extractCoordinatesPair(trimmedQ)
                ?: extractCoordinatesPair(directMsgMapsUrl)
            val textWithoutCoords = when {
                queryIsDirectMapsUrl -> ""
                coords != null -> trimmedQ
                    .replace(COORDS_ENCODED_REGEX, "")
                    .replace(GEO_URI_REGEX, "")
                    .trim(',', ' ', '\n')
                else -> trimmedQ
            }
            val (locTitle, baseSubtitle) = when {
                textWithoutCoords.contains('·') && textWithoutCoords.isNotBlank() -> {
                    val head = textWithoutCoords.substringBefore('·').trim()
                    val tail = textWithoutCoords.substringAfter('·').trim()
                    if (head.isNotBlank() && tail.isNotBlank()) head to tail else textWithoutCoords to (coords ?: "")
                }
                textWithoutCoords.isNotBlank() && coords != null -> {
                    val head = textWithoutCoords.substringBefore(',').trim()
                    val tail = textWithoutCoords.substringAfter(',').trim().takeIf { it != head }
                    (if (head.isNotBlank()) head else defaultTitle) to (tail ?: coords)
                }
                textWithoutCoords.contains(',') -> {
                    val head = textWithoutCoords.substringBefore(',').trim()
                    val tail = textWithoutCoords.substringAfter(',').trim()
                    if (head.isNotBlank() && tail.isNotBlank()) head to tail else textWithoutCoords to ""
                }
                textWithoutCoords.isNotBlank() -> textWithoutCoords to (coords ?: "")
                coords != null -> defaultTitle to coords
                else -> defaultTitle to ""
            }
            val locSubtitle = when {
                liveStatus != null && baseSubtitle.isBlank() -> liveStatus
                liveStatus != null && !baseSubtitle.contains(liveStatus, ignoreCase = true) -> "$liveStatus · $baseSubtitle"
                else -> baseSubtitle
            }
            val resolvedDirectUrl = when {
                queryIsDirectMapsUrl -> trimmedQ
                directMsgMapsUrl != null -> directMsgMapsUrl
                else -> null
            }
            val webQuery = when {
                coords != null -> coords
                resolvedDirectUrl != null -> resolvedDirectUrl
                locTitle != defaultTitle && baseSubtitle.isNotBlank() -> "$locTitle, $baseSubtitle"
                locTitle != defaultTitle -> locTitle
                else -> trimmedQ
            }
            val webFallbackUrl = buildGoogleMapsSearchUrl(webQuery) ?: return@forEach
            val navQuery = when {
                locTitle != defaultTitle && baseSubtitle.isNotBlank() && coords == null -> "$locTitle, $baseSubtitle"
                locTitle != defaultTitle -> locTitle
                else -> null
            }
            val geoUri = when {
                coords != null -> buildGeoLocationUri(coords = coords, placeName = navQuery)
                    .takeIf { it.isNotBlank() && it != "geo:0,0" }
                resolvedDirectUrl != null -> null
                else -> buildGeoLocationUri(coords = null, placeName = navQuery)
                    .takeIf { it.isNotBlank() && it != "geo:0,0" }
            }
            val spec = LocationCardInfo(locTitle, locSubtitle, webFallbackUrl, geoUri, isLive = isLive, liveStatus = liveStatus)
            val dedupKey = webFallbackUrl.lowercase(Locale.ROOT)
            val existing = specsByTarget[dedupKey]
            if (existing == null ||
                (existing.title == defaultTitle && spec.title != defaultTitle) ||
                (existing.subtitle.isBlank() && spec.subtitle.isNotBlank() && spec.title != defaultTitle)
            ) {
                specsByTarget[dedupKey] = spec
            }
        }
        return specsByTarget.values.toList()
    }

    fun formatTimestamp(epochMillis: Long, zoneId: ZoneId = ZoneId.systemDefault()): String {
        return Instant.ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .format(timestampFormatter)
    }

    fun formatDayKey(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        dateFormat: AppDateFormat = AppDateFormat.DMY
    ): String {
        val fmt = if (dateFormat == AppDateFormat.MDY) dayFormatterMdy else dayFormatter
        return Instant.ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .format(fmt)
    }

    fun formatTimeOnly(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        timeFormat: AppTimeFormat = AppTimeFormat.HOUR_24
    ): String {
        val fmt = if (timeFormat == AppTimeFormat.HOUR_12) timeFormatter12h else timeFormatter
        return Instant.ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .format(fmt)
    }

    fun escapeHtml(text: String): String {
        val repaired = NotificationParser.repairMojibake(text)
        val sb = StringBuilder(repaired.length + 16)
        var i = 0
        while (i < repaired.length) {
            val cp = repaired.codePointAt(i)
            when (cp) {
                '&'.code -> sb.append("&amp;")
                '<'.code -> sb.append("&lt;")
                '>'.code -> sb.append("&gt;")
                '"'.code -> sb.append("&quot;")
                '\''.code -> sb.append("&#39;")
                0x200E, 0x200F -> Unit
                else -> {
                    if (cp >= 0x10000 || cp in 0x0080..0x00FF) {
                        sb.append("&#").append(cp).append(';')
                    } else {
                        sb.append(repaired[i])
                    }
                }
            }
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    private fun escapeJsonString(value: String): String {
        val sb = StringBuilder(value.length + 8)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\'' -> sb.append("\\u0027")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '<' -> sb.append("\\u003C")
                '>' -> sb.append("\\u003E")
                '&' -> sb.append("\\u0026")
                '\u2028' -> sb.append("\\u2028")
                '\u2029' -> sb.append("\\u2029")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u%04x".format(Locale.US, ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private val UI_SYSTEM_EXACT_TEXTS = setOf(
        "recent chats",
        "frequently contacted",
        "available",
        "online",
        "typing",
        "typing...",
        "recording",
        "recording...",
        "recording audio",
        "recording audio...",
        "in call · tap to return",
        "in call • tap to return",
        "in call - tap to return",
        "tap to return to call",
        "tap to return",
        "return to call",
        "ongoing call",
        "שיחה פעילה",
        "הקש כדי לחזור לשיחה",
        "הקש לחזרה לשיחה",
        "לחץ כדי לחזור לשיחה",
        "forwarded",
        "הועבר",
        "chats",
        "updates",
        "calls",
        "communities",
        "צ'אטים",
        "עדכונים",
        "שיחות",
        "קהילות",
        "צ'אטים אחרונים",
        "אנשי קשר נפוצים",
        "זמין",
        "זמינה",
        "מחובר",
        "מחוברת",
        "מחובר/ת",
        "מקליד",
        "מקלידה",
        "מקליד...",
        "מקליד/ה",
        "מקליט",
        "מקליטה",
        "forward to",
        "forward to...",
        "forward to…",
        "send to...",
        "send to…",
        "העברה אל",
        "google map",
        "google maps",
        "map marker",
        "מפת גוגל",
        "new group",
        "new broadcast",
        "select contact",
        "search...",
        "open in navigation",
        "open in google maps",
        "view contact",
        "save contact",
        "add to contacts",
        "add contact",
        "invite to whatsapp",
        "הצג איש קשר",
        "שמור איש קשר",
        "הוסף לאנשי קשר",
        "הוספה לאנשי קשר",
        "type a message",
        "write a message",
        "write a message...",
        "הקלד הודעה",
        "הקלידו הודעה",
        "כתיבת הודעה",
        "כתוב הודעה",
        "add a caption",
        "add a caption...",
        "add a caption…",
        "הוסף כיתוב",
        "הוספת כיתוב",
        "message",
        "הודעה"
    )

    private val UI_SYSTEM_PREFIXES = listOf(
        "last seen",
        "נראה לאחרונה",
        "tap here for",
        "הקש כאן ל",
        "in call",
        "tap to return",
        "forward to",
        "send to",
        "העברה אל",
        "waiting for this message",
        "ממתין להודעה זו",
        "מחכה להודעה זו"
    )

    private val CALL_BANNER_REGEX = Regex(
        "(?:\\bin\\s+call\\b.*\\btap\\s+to\\s+return\\b|\\btap\\s+to\\s+return(?:\\s+to\\s+call)?\\b|שיחה\\s+פעילה|הקש\\s+(?:כדי\\s+)?לחזור\\s+לשיחה)",
        RegexOption.IGNORE_CASE
    )

    private val MEMBER_LIST_SUFFIX_REGEX = Regex(
        "(?:,|\\.\\.\\.|ועוד)\\s*(?:(?:you|את/ה|אתה|את|אני)(?:\\s*,\\s*\\d+\\s*(?:other|others|אחרים|נוספים))?|\\d+\\s*(?:other|others|אחרים|נוספים))\\s*$",
        RegexOption.IGNORE_CASE
    )

    fun isLeakedUiOrSystemText(raw: String): Boolean {
        val cleaned = NotificationParser.repairMojibake(raw)
            .replace(BIDI_ONLY_REGEX, "")
            .trim()
        if (cleaned.isBlank()) return false
        if (PIP_LEAK_LINE_REGEX.matches(cleaned)) return true
        val lower = cleaned.lowercase()
        if (lower in UI_SYSTEM_EXACT_TEXTS) return true
        if (isForwardActionUiLabel(cleaned)) return true
        if (UI_SYSTEM_PREFIXES.any { lower.startsWith(it) }) return true
        if (CALL_BANNER_REGEX.containsMatchIn(cleaned)) return true
        if (MEMBER_LIST_SUFFIX_REGEX.containsMatchIn(cleaned)) return true

        val lines = cleaned.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isNotEmpty() && lines.all { PIP_LEAK_LINE_REGEX.matches(it) }) {
            return true
        }
        if (lines.size > 1 && lines.any { line ->
                val lLower = line.lowercase()
                lLower in UI_SYSTEM_EXACT_TEXTS ||
                    isForwardActionUiLabel(line) ||
                    UI_SYSTEM_PREFIXES.any { lLower.startsWith(it) } ||
                    CALL_BANNER_REGEX.containsMatchIn(line) ||
                    MEMBER_LIST_SUFFIX_REGEX.containsMatchIn(line)
            }
        ) {
            return true
        }
        return false
    }

    fun isLeakedUiOrSystemMessage(msg: CapturedMessage): Boolean {
        if (CALL_BANNER_REGEX.containsMatchIn(msg.messageText) || CALL_BANNER_REGEX.containsMatchIn(msg.senderName)) {
            return true
        }
        if (msg.attachments.isNotEmpty()) return false
        return isLeakedUiOrSystemText(msg.messageText) || isLeakedUiOrSystemText(msg.senderName)
    }

    fun shouldExcludeMessage(msg: CapturedMessage): Boolean {
        if (isTestMessage(msg) || isLeakedUiOrSystemMessage(msg)) return true
        val trimmedBodyLower = NotificationParser.cleanBiDi(msg.messageText).trim().lowercase(Locale.ROOT)
        if (msg.attachments.isEmpty() && trimmedBodyLower in setOf(
                "retry", "try again", "tap to retry", "נסה שוב", "נסה/י שוב", "waiting for this message"
            )
        ) {
            return true
        }
        if (NotificationParser.isReplyTeaserNoise(msg.senderName) || NotificationParser.isReplyTeaserNoise(msg.messageText)) {
            return true
        }
        if (!NotificationParser.hasMeaningfulContent(msg.messageText, msg.attachments, isDeleted = msg.isDeleted)) {
            return true
        }
        if (msg.attachments.isEmpty() && !msg.isDeleted) {
            if (NotificationParser.isStandalonePhoneNumberGhost(msg.messageText)) return true
            if (NotificationParser.isPartialMediaPreview(msg.messageText)) return true
            if (NotificationParser.isGenericMediaPlaceholderOnly(msg.messageText)) return true
        }
        return false
    }

    fun isTestMessage(msg: CapturedMessage): Boolean {
        val sender = msg.senderName.trimStart('~', ' ').trim()
        val body = msg.messageText.trim()
        return sender.equals("Test Sender", ignoreCase = true) ||
            body.startsWith("Test detection message", ignoreCase = true) ||
            body.equals("Reply from You (own message test)", ignoreCase = true)
    }

    private fun safeMessageDomId(msg: CapturedMessage, overlayPrefix: String, msgIdx: Int): String {
        val safeRaw = msg.id.replace(NON_DOM_ID_CHAR_REGEX, "_").trim('_')
        val suffix = safeRaw.takeIf { it.isNotBlank() } ?: msgIdx.toString()
        return "msg_${overlayPrefix}_$suffix"
    }

    private fun buildMessageDomIds(sortedMessages: List<CapturedMessage>, overlayPrefix: String): List<String> {
        val seen = HashSet<String>(sortedMessages.size)
        return sortedMessages.mapIndexed { idx, msg ->
            val base = safeMessageDomId(msg, overlayPrefix, idx)
            if (seen.add(base)) base else "${base}_$idx"
        }
    }

    private fun normalizeJumpSenderKey(raw: String?): String? {
        val cleaned = raw?.let { NotificationParser.repairMojibake(it) }
            ?.let { NotificationParser.cleanBiDi(it) }
            ?.trim()
            ?.trimStart('~', '@')
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val lower = cleaned.lowercase(Locale.ROOT)
        return if (lower in setOf("you", "me", "את/ה", "אתה", "את", "אני")) "__self__" else lower
    }

    private fun normalizeJumpTextKey(raw: String?): String {
        var cleaned = raw?.let { NotificationParser.repairMojibake(it) }
            ?.let { NotificationParser.cleanBiDi(it) }
            .orEmpty()
            .replace(VARIATION_SELECTOR_REGEX, "")
            .trim()
        val unwrappedBracket = UNWRAP_BRACKET_REGEX.matchEntire(cleaned)?.groupValues?.getOrNull(1)
        if (!unwrappedBracket.isNullOrBlank()) {
            cleaned = unwrappedBracket.trim()
        }
        return cleaned
            .replace(JUMP_LEADING_MEDIA_GLYPH_REGEX, "")
            .replace(WHITESPACE_RUN_REGEX, " ")
            .trim()
            .lowercase(Locale.ROOT)
    }

    private fun stripMediaQuoteMetadata(normalizedText: String): String {
        var cur = normalizedText.trim()
        if (cur.isBlank()) return ""
        cur = cur.replace(QUOTE_MEDIA_PREFIX_REGEX, "").trim()
        cur = cur.replace(QUOTE_MEDIA_SUFFIX_REGEX, "").trim()
        return cur
    }

    private val GENERIC_MEDIA_QUOTE_LABELS = setOf(
        "",
        "photo", "image", "picture", "pic", "screenshot", "photo omitted", "image omitted",
        "sent a photo", "sent an image", "sent a picture", "view once photo", "תמונה", "נשלחה תמונה", "תמונה חד-פעמית",
        "video", "video message", "video omitted", "sent a video", "sent a video message", "view once video", "סרטון", "וידאו", "נשלח סרטון", "סרטון חד-פעמי",
        "gif", "gif omitted", "sent a gif", "גיף", "ג'יף", "נשלח גיף", "נשלח ג'יף",
        "voice message", "voicemail", "voice note", "audio", "audio omitted", "ptt", "sent a voice message", "sent audio",
        "הודעה קולית", "הודעת קול", "שמע", "אודיו", "נשלחה הודעה קולית",
        "pdf", "document", "doc", "file", "document omitted", "sent a document", "sent a file",
        "מסמך", "קובץ", "נשלח מסמך", "נשלח קובץ",
        "sticker", "sticker omitted", "sent a sticker", "מדבקה", "סטיקר"
    )

    private fun isGenericMediaQuoteOnly(normQuery: String, strippedNeedle: String): Boolean {
        val candidate = strippedNeedle.ifBlank { normQuery }
            .replace(QUOTE_TIME_TOKEN_REGEX, " ")
            .replace(QUOTE_PUNCT_REGEX, " ")
            .replace(WHITESPACE_RUN_REGEX, " ")
            .trim()
        return candidate in GENERIC_MEDIA_QUOTE_LABELS
    }

    private fun inferQuoteMediaCategories(normalizedText: String): Set<MediaCategory> {
        val stripped = stripMediaQuoteMetadata(normalizedText)
        val candidates = listOf(normalizedText.trim(), stripped).filter { it.isNotBlank() }.distinct()
        val result = LinkedHashSet<MediaCategory>()
        for (c in candidates) {
            when (c) {
                "photo", "image", "picture", "pic", "screenshot", "photo omitted", "image omitted",
                "sent a photo", "sent an image", "view once photo", "תמונה", "נשלחה תמונה", "תמונה חד-פעמית" ->
                    result.add(MediaCategory.IMAGES)
                "video", "video message", "video omitted", "sent a video", "view once video", "סרטון", "וידאו", "נשלח סרטון",
                "gif", "gif omitted", "sent a gif", "גיף", "ג'יף", "נשלח גיף", "נשלח ג'יף" ->
                    result.add(MediaCategory.VIDEOS)
                "voice message", "voicemail", "voice note", "audio", "audio omitted", "ptt",
                "הודעה קולית", "הודעת קול", "שמע", "אודיו" -> {
                    result.add(MediaCategory.VOICEMAILS)
                    result.add(MediaCategory.AUDIO)
                }
                "pdf", "document", "doc", "file", "document omitted", "sent a document",
                "מסמך", "קובץ", "נשלח מסמך", "נשלח קובץ" ->
                    result.add(MediaCategory.DOCUMENTS)
                "sticker", "sticker omitted", "מדבקה", "סטיקר" ->
                    result.add(MediaCategory.STICKERS)
            }
            if (QUOTE_DOC_EXT_REGEX.matches(c)) {
                result.add(MediaCategory.DOCUMENTS)
            }
            if (QUOTE_VOICE_PREFIX_REGEX.matches(c)) {
                result.add(MediaCategory.VOICEMAILS)
                result.add(MediaCategory.AUDIO)
            }
            if (QUOTE_VIDEO_PREFIX_REGEX.matches(c)) {
                result.add(MediaCategory.VIDEOS)
            }
            if (QUOTE_PHOTO_PREFIX_REGEX.matches(c)) {
                result.add(MediaCategory.IMAGES)
            }
            if (CLOCK_DURATION_EXACT_REGEX.matches(c)) {
                result.add(MediaCategory.VOICEMAILS)
                result.add(MediaCategory.AUDIO)
                result.add(MediaCategory.VIDEOS)
            }
        }
        return result
    }

    private fun inferMessageMediaCategories(msg: CapturedMessage, candBodyNorm: String): Set<MediaCategory> {
        val cats = LinkedHashSet<MediaCategory>()
        for (att in msg.attachments) {
            cats.add(att.category)
        }
        cats.addAll(inferQuoteMediaCategories(candBodyNorm))
        if (candBodyNorm.contains(".pdf") || PDF_WORD_REGEX.containsMatchIn(candBodyNorm)) {
            cats.add(MediaCategory.DOCUMENTS)
        }
        return cats
    }

    private fun findJumpTargetDomId(
        sortedMessages: List<CapturedMessage>,
        domIds: List<String>,
        queryText: String,
        querySender: String? = null,
        groupName: String = "",
        beforeIndex: Int? = null
    ): String? {
        val normQuery = normalizeJumpTextKey(queryText)
        if (normQuery.isBlank()) return null
        val strippedQuery = stripMediaQuoteMetadata(normQuery)
        val truncatedNeedle = normQuery.removeSuffix("...").removeSuffix("…").trim()
        val strippedNeedle = strippedQuery.removeSuffix("...").removeSuffix("…").trim()
        val normQuerySpace = normQuery.replace(UNDERSCORE_DASH_SPACE_REGEX, " ").trim()
        val strippedNeedleSpace = strippedNeedle.replace(UNDERSCORE_DASH_SPACE_REGEX, " ").trim()
        val truncatedNeedleSpace = truncatedNeedle.replace(UNDERSCORE_DASH_SPACE_REGEX, " ").trim()
        val quoteCategories = inferQuoteMediaCategories(normQuery)
        val allowGenericCategoryFallback = isGenericMediaQuoteOnly(normQuery, strippedNeedle)
        val isQueryLocation = strippedQuery in setOf(
            "location", "live location", "current location", "send your current location", "shared location",
            "מיקום", "מיקום נוכחי", "מיקום בזמן אמת", "שליחת המיקום הנוכחי", "מיקום משותף"
        )
        val isQueryPoll = strippedQuery in setOf("poll", "סקר")
        val isQueryContact = strippedQuery in setOf(
            "contact", "contact card", "contacts", "vcard",
            "איש קשר", "אנשי קשר", "כרטיס איש קשר"
        )
        val isQueryEvent = strippedQuery in setOf("event", "אירוע")
        val queryEventTitle = EventParser.parse(queryText)?.title?.let(::normalizeJumpTextKey)
        val normSender = normalizeJumpSenderKey(querySender)
        val normGroup = normalizeJumpSenderKey(groupName)
        // sortedMessages is newest-first (0 = newest, lastIndex = oldest), so older messages live at > beforeIndex
        val searchRange = if (beforeIndex != null) {
            (beforeIndex + 1)..sortedMessages.lastIndex
        } else {
            0..sortedMessages.lastIndex
        }

        fun findBest(enforceSender: Boolean, minScore: Int): Int? {
            var bestIdx: Int? = null
            var bestScore = minScore - 1
            for (idx in searchRange) {
                val cand = sortedMessages[idx]
                if (cand.isDeleted) continue
                if (enforceSender && normSender != null && normSender != normGroup) {
                    val candSenderNorm = if (cand.isFromSelf) "__self__" else normalizeJumpSenderKey(cand.senderName)
                    if (candSenderNorm != normSender) continue
                }
                val rawCleanLines = NotificationParser.cleanBiDi(NotificationParser.repairMojibake(cand.messageText))
                    .lineSequence()
                    .map(::normalizeJumpTextKey)
                    .filter { it.isNotBlank() }
                    .toList()
                val candBodyNorm = normalizeJumpTextKey(cand.messageText)
                val candBodyStripped = stripMediaQuoteMetadata(candBodyNorm)
                val candPreviewNorm = normalizeJumpTextKey(formatRawCardPreviewText(cand))
                val candPreviewStripped = stripMediaQuoteMetadata(candPreviewNorm)
                val pollQuestionNorm = PollParser.parse(cand.messageText)?.question?.let(::normalizeJumpTextKey)
                val eventTitleNorm = EventParser.parse(cand.messageText)?.title?.let(::normalizeJumpTextKey)
                val isCandContact = NotificationParser.isContactCardText(cand.messageText)
                val candContactNorm = if (isCandContact) {
                    normalizeJumpTextKey(NotificationParser.formatContactCardText(cand.messageText))
                        .removePrefix("contact ·").removePrefix("contact:").trim()
                } else {
                    null
                }
                val candLocQueries = extractLocationQueries(cand.messageText).map(::normalizeJumpTextKey).filter { it.isNotBlank() }
                val candAttNames = cand.attachments.map(::attachmentMatchTokens).flatten()
                val candCategories = inferMessageMediaCategories(cand, candBodyNorm)

                val score = when {
                    candBodyNorm == normQuery -> 6
                    strippedNeedle.isNotBlank() && (candBodyStripped == strippedNeedle || candBodyNorm == strippedNeedle) -> 6
                    candPreviewNorm == normQuery || (strippedNeedle.isNotBlank() && candPreviewStripped == strippedNeedle) -> 6
                    pollQuestionNorm != null && (
                        pollQuestionNorm == normQuery ||
                            pollQuestionNorm == truncatedNeedle ||
                            pollQuestionNorm == normQuery.removePrefix("poll:").removePrefix("poll ·").removePrefix("סקר:").trim()
                        ) -> 6
                    eventTitleNorm != null && (
                        eventTitleNorm == normQuery ||
                            eventTitleNorm == truncatedNeedle ||
                            eventTitleNorm == strippedNeedle ||
                            (queryEventTitle != null && eventTitleNorm == queryEventTitle) ||
                            eventTitleNorm == normQuery.removePrefix("event:").removePrefix("event ·").removePrefix("אירוע:").trim()
                        ) -> 6
                    candContactNorm != null && candContactNorm.isNotBlank() && (
                        candContactNorm == normQuery ||
                            candContactNorm == strippedNeedle ||
                            candContactNorm == normQuery.removePrefix("contact ·").removePrefix("contact:").removePrefix("איש קשר:").trim()
                        ) -> 6
                    candAttNames.any { tok ->
                        tok == normQuery ||
                            tok == normQuerySpace ||
                            (strippedNeedle.isNotBlank() && (tok == strippedNeedle || tok == strippedNeedleSpace)) ||
                            tok == truncatedNeedle ||
                            tok == truncatedNeedleSpace
                    } -> 6
                    strippedNeedle.isNotBlank() && candLocQueries.any { q ->
                        q == normQuery || q == strippedNeedle || q.startsWith("$strippedNeedle ") || q.startsWith("$strippedNeedle ·") || q.startsWith("$strippedNeedle,")
                    } -> 6
                    truncatedNeedle.length >= 2 && candBodyNorm == truncatedNeedle -> 5
                    rawCleanLines.any { line ->
                        line == normQuery ||
                            (truncatedNeedle.length >= 2 && line == truncatedNeedle) ||
                            (strippedNeedle.length >= 3 && stripMediaQuoteMetadata(line) == strippedNeedle)
                    } -> 5
                    truncatedNeedle.length >= 4 && (candBodyNorm.startsWith(truncatedNeedle) || candPreviewNorm.startsWith(truncatedNeedle)) -> 5
                    candBodyNorm.length >= 4 && truncatedNeedle.startsWith(candBodyNorm) -> 5
                    strippedNeedle.length >= 3 && (candBodyNorm.startsWith(strippedNeedle) || candBodyStripped.startsWith(strippedNeedle)) -> 4
                    candAttNames.any { tok ->
                        strippedNeedleSpace.length >= 4 && (tok.startsWith(strippedNeedleSpace) || strippedNeedleSpace.startsWith(tok))
                    } -> 4
                    normQuery == "pdf" && (
                        cand.attachments.any { it.category == MediaCategory.DOCUMENTS && it.fileName.lowercase(Locale.ROOT).endsWith(".pdf") } ||
                            candBodyNorm.contains(".pdf")
                        ) -> 4
                    normQuery.length >= 6 && (candBodyNorm.contains(normQuery) || candPreviewNorm.contains(normQuery)) -> 3
                    strippedNeedle.length >= 6 && (candBodyNorm.contains(strippedNeedle) || candPreviewNorm.contains(strippedNeedle)) -> 3
                    allowGenericCategoryFallback && quoteCategories.isNotEmpty() && quoteCategories.any { it in candCategories } -> 2
                    isQueryLocation && NotificationParser.isLocationSignalText(cand.messageText) -> 2
                    isQueryPoll && pollQuestionNorm != null -> 2
                    isQueryContact && isCandContact -> 2
                    isQueryEvent && eventTitleNorm != null -> 2
                    else -> 0
                }
                if (score > bestScore) {
                    bestScore = score
                    bestIdx = idx
                    if (score == 6) break
                }
            }
            return bestIdx
        }

        val hitIdx = findBest(enforceSender = true, minScore = 2)
            ?: findBest(enforceSender = false, minScore = 4)
            ?: return null
        return domIds.getOrNull(hitIdx)
    }

    private fun attachmentMatchTokens(att: MediaAttachment): List<String> {
        val full = normalizeJumpTextKey(att.fileName)
        if (full.isBlank()) return emptyList()
        val stem = full.substringBeforeLast('.', "").trim()
        val fullSpace = full.replace(UNDERSCORE_DASH_SPACE_REGEX, " ").trim()
        val stemSpace = stem.replace(UNDERSCORE_DASH_SPACE_REGEX, " ").trim()
        val baseStem = stem
            .replace(TRAILING_DUP_INDEX_REGEX, "")
            .replace(UNDERSCORE_DASH_SPACE_REGEX, " ")
            .trim()
        return buildList {
            add(full)
            if (fullSpace.isNotBlank()) add(fullSpace)
            if (stem.length >= 2) add(stem)
            if (stemSpace.length >= 2) add(stemSpace)
            if (baseStem.length >= 2) add(baseStem)
        }.distinct()
    }

    private fun renderCallCardHtml(call: CallMessageInfo, isOutgoing: Boolean): String {
        val missedClass = if (call.type.isMissed) " missed" else ""
        val iconSvg = if (call.type.isVideo) {
            """<svg viewBox="0 0 24 24" width="20" height="20" aria-hidden="true"><path d="M17 10.5V7c0-.55-.45-1-1-1H4c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h12c.55 0 1-.45 1-1v-3.5l4 4v-11l-4 4z" fill="currentColor"/></svg>"""
        } else {
            """<svg viewBox="0 0 24 24" width="20" height="20" aria-hidden="true"><path d="M6.62 10.79a15.05 15.05 0 0 0 6.59 6.59l2.2-2.2a1 1 0 0 1 1.01-.24c1.12.37 2.33.57 3.58.57.55 0 1 .45 1 1V20c0 .55-.45 1-1 1-9.39 0-17-7.61-17-17 0-.55.45-1 1-1h3.5c.55 0 1 .45 1 1 0 1.25.2 2.46.57 3.58.11.35.03.74-.25 1.01l-2.2 2.2z" fill="currentColor"/></svg>"""
        }
        val subtitle = call.detail?.takeIf { it.isNotBlank() }
            ?: when {
                call.type.isMissed -> "Missed call"
                isOutgoing -> "Outgoing call"
                else -> "Incoming call"
            }
        return """
            <div class="wa-call-card$missedClass">
                <span class="wa-call-icon">$iconSvg</span>
                <span class="wa-call-meta">
                    <span class="wa-call-title">${escapeHtml(call.type.label)}</span>
                    <span class="wa-call-sub" dir="auto">${escapeHtml(subtitle)}</span>
                </span>
            </div>
        """.trimIndent()
    }

    internal fun defaultRegionalDialCode(): String? {
        if (Locale.getDefault().country.equals("IL", ignoreCase = true)) return "972"
        val tzId = TimeZone.getDefault().id
        return if (tzId == "Asia/Jerusalem" || tzId == "Asia/Tel_Aviv" || tzId == "Israel") "972" else null
    }

    internal fun normalizePhoneForWhatsApp(
        rawPhone: String,
        hintText: String = "",
        defaultCountryDialCode: String? = defaultRegionalDialCode()
    ): String? {
        val cleaned = NotificationParser.cleanBiDi(rawPhone)
            .replace(TEL_URI_PREFIX_REGEX, "")
            .trim()
        if (cleaned.isBlank()) return null
        val hasExplicitPlus = cleaned.startsWith("+")
        val hasExplicit00 = cleaned.startsWith("00")
        val digitsOnly = cleaned.filter { it.isDigit() }
        if (digitsOnly.length < 7 || digitsOnly.length > 16) return null
        val intlStripped = when {
            hasExplicit00 && digitsOnly.length >= 10 -> digitsOnly.removePrefix("00")
            else -> digitsOnly
        }
        val normalized = when {
            // Handle "+972 (0)50-000-0101" / "009720500000101" trunk zero after country code
            intlStripped.startsWith("9720") && intlStripped.length in 12..13 ->
                "972" + intlStripped.substring(4)
            hasExplicitPlus || hasExplicit00 -> intlStripped
            intlStripped.startsWith("972") && intlStripped.length in 11..12 -> intlStripped
            intlStripped.startsWith("05") && intlStripped.length == 10 &&
                (defaultCountryDialCode == "972" || hintText.any { it in '\u0590'..'\u05FF' }) ->
                "972" + intlStripped.substring(1)
            intlStripped.startsWith("0") && !defaultCountryDialCode.isNullOrBlank() && intlStripped.length in 8..10 ->
                defaultCountryDialCode + intlStripped.substring(1)
            else -> intlStripped
        }
        return normalized.takeIf { it.length in 7..15 }
    }

    internal fun buildTelHref(
        rawPhone: String,
        normalizedWhatsAppDigits: String,
        defaultCountryDialCode: String? = defaultRegionalDialCode()
    ): String {
        val cleaned = NotificationParser.cleanBiDi(rawPhone)
            .replace(TEL_URI_PREFIX_REGEX, "")
            .trim()
        val hasCountryPrefix = cleaned.startsWith("+") ||
            cleaned.startsWith("00") ||
            (normalizedWhatsAppDigits.startsWith("972") && normalizedWhatsAppDigits.length in 11..12) ||
            (!defaultCountryDialCode.isNullOrBlank() &&
                normalizedWhatsAppDigits.startsWith(defaultCountryDialCode) &&
                normalizedWhatsAppDigits.length > 9)
        return if (hasCountryPrefix) "tel:+$normalizedWhatsAppDigits" else "tel:$normalizedWhatsAppDigits"
    }

    internal fun buildWhatsAppChatUrl(
        rawPhone: String,
        hintText: String = "",
        defaultCountryDialCode: String? = defaultRegionalDialCode()
    ): String? {
        val digits = normalizePhoneForWhatsApp(rawPhone, hintText, defaultCountryDialCode) ?: return null
        return "https://wa.me/$digits"
    }

    internal fun extractContactPhones(
        rawText: String,
        defaultCountryDialCode: String? = defaultRegionalDialCode()
    ): List<Pair<String, String>> {
        val cleaned = NotificationParser.cleanBiDi(NotificationParser.repairMojibake(rawText))
        val seenDigits = HashSet<String>()
        val result = mutableListOf<Pair<String, String>>()
        for (m in CONTACT_PHONE_CANDIDATE_REGEX.findAll(cleaned)) {
            val rawMatch = NotificationParser.cleanBiDi(m.value)
                .replace(TEL_URI_PREFIX_REGEX, "")
                .trim()
            if (DATE_LIKE_NUMBER_REGEX.matches(rawMatch)) continue
            val digits = normalizePhoneForWhatsApp(rawMatch, cleaned, defaultCountryDialCode) ?: continue
            if (seenDigits.add(digits)) {
                result.add(rawMatch to digits)
            }
        }
        return result
    }

    private val SYNTHETIC_LEADING_EMOJI_STRIP_REGEX = Regex(
        "^(?:📷|📸|🎥|📹|🎞️?|🎤|🎙️?|🎵|🎶|🎧|🖼(?:️)?|📄|📑|📎|📁|📋|📊|🗳️?|📍|📌|📞|☎️?|✨|📅|🗓️?|🕒|👤|📇|👁️?)+\\s*"
    )

    private fun stripSyntheticLeadingEmoji(raw: String): String {
        return raw.replace(SYNTHETIC_LEADING_EMOJI_STRIP_REGEX, "").trim()
    }

    fun stripSyntheticLeadingEmojiForUi(raw: String): String {
        return stripSyntheticLeadingEmoji(stripLeakedPictureInPictureLines(raw))
    }

    private fun renderContactCardHtml(rawText: String): String {
        val cleanLines = NotificationParser.cleanBiDi(NotificationParser.repairMojibake(rawText))
            .lines()
            .map { it.trim() }
            .filter { it.isNotBlank() && !NotificationParser.isContactActionChromeLine(it) }
        val canonical = NotificationParser.formatContactCardText(rawText) ?: "Contact"
        val phones = extractContactPhones(rawText)
        val rawHeadline = cleanLines.firstOrNull()?.let { first ->
            if (first.startsWith("👤") || first.startsWith("📇") || first.startsWith("Contact ·", ignoreCase = true)) first else canonical
        } ?: canonical
        val extraLines = cleanLines.drop(1)
        val cleanedHeadlineRaw = if (phones.isNotEmpty() && extraLines.isEmpty() && rawHeadline.contains('·')) {
            val phoneRawSet = phones.map { it.first.lowercase(Locale.ROOT) }.toSet()
            val phoneDigitsSet = phones.map { it.second }.toSet()
            val parts = rawHeadline.split('·').map { it.trim() }.filter { it.isNotBlank() }
            val nonPhoneParts = parts.filterNot { part ->
                val lowerPart = part.lowercase(Locale.ROOT)
                lowerPart in phoneRawSet ||
                    normalizePhoneForWhatsApp(part, rawHeadline)?.let { it in phoneDigitsSet } == true
            }
            if (nonPhoneParts.isNotEmpty()) nonPhoneParts.joinToString(" · ") else rawHeadline
        } else {
            rawHeadline
        }
        val headline = stripSyntheticLeadingEmoji(cleanedHeadlineRaw)
            .replace(CONTACT_PREFIX_REGEX, "")
            .trim()
            .ifBlank { "Contact" }
        val isMulti = MULTI_CONTACT_REGEX.containsMatchIn(headline)
        val subtitleText = when {
            extraLines.isNotEmpty() -> extraLines.map(::stripSyntheticLeadingEmoji).filter { it.isNotBlank() }.joinToString(" · ")
            phones.isNotEmpty() -> phones.joinToString(" · ") { it.first }
            isMulti -> "Shared contacts"
            else -> "Shared contact"
        }
        val personSvg = """<svg viewBox="0 0 24 24" width="20" height="20" aria-hidden="true"><path d="M12 12c2.76 0 5-2.24 5-5s-2.24-5-5-5-5 2.24-5 5 2.24 5 5 5zm0 2c-3.33 0-10 1.67-10 5v2h20v-2c0-3.33-6.67-5-10-5z" fill="currentColor"/></svg>"""
        val waChatSvg = """<svg viewBox="0 0 24 24" width="15" height="15" aria-hidden="true"><path d="M12 2a10 10 0 0 0-8.66 15l-1.1 4.02a.75.75 0 0 0 .92.92L7.2 20.84A10 10 0 1 0 12 2zm5.18 14.08c-.22.62-1.26 1.18-1.74 1.24-.46.06-1.04.09-1.68-.11-.39-.12-.88-.28-1.52-.56-2.66-1.15-4.4-3.83-4.53-4-.13-.18-1.08-1.44-1.08-2.75 0-1.31.68-1.95.92-2.22.24-.27.53-.33.7-.33h.5c.16 0 .38-.06.59.45.22.53.75 1.83.82 1.96.07.13.11.29.02.46-.09.18-.13.29-.27.45-.13.16-.28.36-.4.48-.13.13-.27.27-.12.53.15.27.67 1.1 1.44 1.79.99.88 1.82 1.16 2.09 1.29.27.13.42.11.58-.07.15-.18.66-.77.84-1.03.18-.27.36-.22.6-.13.24.09 1.54.73 1.8.86.27.13.44.2.51.31.07.11.07.64-.15 1.26z" fill="currentColor"/></svg>"""
        val copySvg = """<svg viewBox="0 0 24 24" width="15" height="15" aria-hidden="true"><path d="M16 1H4c-1.1 0-2 .9-2 2v14h2V3h12V1zm3 4H8c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h11c1.1 0 2-.9 2-2V7c0-1.1-.9-2-2-2zm0 16H8V7h11v14z" fill="currentColor"/></svg>"""
        if (phones.size == 1) {
            val (displayPhone, digits) = phones.first()
            val waUrl = escapeHtml("https://wa.me/$digits")
            val waDeepUri = escapeHtml("whatsapp://send?phone=$digits")
            val safeDisplay = escapeHtml(displayPhone)
            return """
                <div class="wa-contact-card wa-contact-has-actions">
                    <a class="wa-contact-top wa-contact-top-link" href="$waUrl" data-wa-uri="$waDeepUri" data-fallback-url="$waUrl" target="_blank" rel="noopener noreferrer">
                        <span class="wa-contact-avatar" aria-hidden="true">$personSvg</span>
                        <span class="wa-contact-meta">
                            <span class="wa-contact-title" dir="auto">${escapeHtml(headline)}</span>
                            <span class="wa-contact-sub" dir="auto">${escapeHtml(subtitleText)}</span>
                        </span>
                    </a>
                    <div class="wa-contact-actions">
                        <a class="wa-contact-cta" href="$waUrl" data-wa-uri="$waDeepUri" data-fallback-url="$waUrl" target="_blank" rel="noopener noreferrer">$waChatSvg<span>Message on WhatsApp</span></a>
                        <button type="button" class="wa-contact-cta wa-contact-cta-copy" data-copy-text="$safeDisplay" aria-label="Copy phone number $safeDisplay">$copySvg<span>Copy</span></button>
                    </div>
                </div>
            """.trimIndent()
        }
        if (phones.size > 1) {
            val actionsHtml = phones.joinToString("\n") { (displayPhone, digits) ->
                val waUrl = escapeHtml("https://wa.me/$digits")
                val waDeepUri = escapeHtml("whatsapp://send?phone=$digits")
                val safeDisplay = escapeHtml(displayPhone)
                """<a class="wa-contact-cta" href="$waUrl" data-wa-uri="$waDeepUri" data-fallback-url="$waUrl" target="_blank" rel="noopener noreferrer">$waChatSvg<span>WhatsApp $safeDisplay</span></a>
<button type="button" class="wa-contact-cta wa-contact-cta-copy" data-copy-text="$safeDisplay" aria-label="Copy phone number $safeDisplay">$copySvg<span>Copy $safeDisplay</span></button>"""
            }
            return """
                <div class="wa-contact-card wa-contact-has-actions">
                    <div class="wa-contact-top">
                        <span class="wa-contact-avatar" aria-hidden="true">$personSvg</span>
                        <span class="wa-contact-meta">
                            <span class="wa-contact-title" dir="auto">${escapeHtml(headline)}</span>
                            <span class="wa-contact-sub" dir="auto">${escapeHtml(subtitleText)}</span>
                        </span>
                    </div>
                    <div class="wa-contact-actions">
                        $actionsHtml
                    </div>
                </div>
            """.trimIndent()
        }
        val safeHeadline = escapeHtml(headline)
        return """
            <div class="wa-contact-card wa-contact-has-actions">
                <div class="wa-contact-top">
                    <span class="wa-contact-avatar" aria-hidden="true">$personSvg</span>
                    <span class="wa-contact-meta">
                        <span class="wa-contact-title" dir="auto">$safeHeadline</span>
                        <span class="wa-contact-sub" dir="auto">${escapeHtml(subtitleText)}</span>
                    </span>
                </div>
                <div class="wa-contact-actions">
                    <button type="button" class="wa-contact-cta wa-contact-cta-copy" data-copy-text="$safeHeadline" aria-label="Copy contact name $safeHeadline">$copySvg<span>Copy Name</span></button>
                </div>
            </div>
        """.trimIndent()
    }

    private fun renderEventCardHtml(event: EventData): String {
        val clockSvg = """<svg class="wa-inline-icon" viewBox="0 0 24 24" width="14" height="14" aria-hidden="true"><path d="M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20zm.75 5v5.25l4 2.4-.75 1.23L11.25 13V7h1.5z" fill="currentColor"/></svg>"""
        val pinSvg = """<svg class="wa-inline-icon" viewBox="0 0 24 24" width="14" height="14" aria-hidden="true"><path d="M12 2C8.13 2 5 5.13 5 9c0 5.25 7 13 7 13s7-7.75 7-13c0-3.87-3.13-7-7-7zm0 9.5A2.5 2.5 0 1 1 12 6.5a2.5 2.5 0 0 1 0 5z" fill="currentColor"/></svg>"""
        val dateRowHtml = event.dateTime?.takeIf { it.isNotBlank() }?.let { dt ->
            """<div class="wa-event-datetime" dir="auto">$clockSvg ${escapeHtml(dt)}</div>"""
        }.orEmpty()
        val locRowHtml = event.locationOrLink?.takeIf { it.isNotBlank() }?.let { loc ->
            """<div class="wa-event-location" dir="auto">$pinSvg ${formatLinkedBodyHtml(loc)}</div>"""
        }.orEmpty()
        val descRowHtml = event.description?.takeIf { it.isNotBlank() }?.let { desc ->
            """<div class="wa-event-desc" dir="auto">${formatLinkedBodyHtml(desc)}</div>"""
        }.orEmpty()
        return """
            <div class="wa-event-card">
                <div class="wa-event-header">
                    <span class="wa-event-pill">Event</span>
                </div>
                <div class="wa-event-title" dir="auto">${escapeHtml(event.title)}</div>
                $dateRowHtml
                $locRowHtml
                $descRowHtml
            </div>
        """.trimIndent()
    }

    private fun renderPinnedBannerHtml(
        pinned: PinnedMessageInfo?,
        targetDomId: String?
    ): String {
        val info = pinned ?: return ""
        val cleanSnippet = stripSyntheticLeadingEmoji(
            NotificationParser.cleanBiDi(info.messageText)
                .replace(WHITESPACE_RUN_REGEX, " ")
                .trim()
        )
        if (cleanSnippet.isBlank()) return ""
        val cleanSender = info.senderName
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.let { s ->
                if (s.equals("You", ignoreCase = true) || s == "אני" || s == "את/ה") "You"
                else NotificationParser.cleanSenderName(s).ifBlank { s }
            }
        val displayLine = if (cleanSender != null) "$cleanSender: $cleanSnippet" else cleanSnippet
        val clickableClass = if (targetDomId != null) " pinned-clickable" else " pinned-unarchived"
        val jumpAttrs = if (targetDomId != null) {
            """ href="#${escapeHtml(targetDomId)}" data-jump-target="${escapeHtml(targetDomId)}" title="Jump to pinned message""""
        } else {
            """ role="button" tabindex="0" data-unarchived-jump="pin" title="Pinned message was sent before this archive started""""
        }
        val trailingHtml = if (targetDomId != null) {
            """<span class="pinned-chevron" aria-hidden="true"><svg viewBox="0 0 24 24" width="16" height="16"><path d="M10 6L8.59 7.41 13.17 12l-4.58 4.59L10 18l6-6z" fill="currentColor"/></svg></span>"""
        } else {
            """<span class="pinned-unarchived-badge">Pre-archive</span>"""
        }
        val pinSvg = """<svg viewBox="0 0 24 24" width="16" height="16" aria-hidden="true"><path d="M16 12V4h1V2H7v2h1v8l-2 2v2h5.2v6h1.6v-6H18v-2l-2-2z" fill="currentColor"/></svg>"""
        val tagName = if (targetDomId != null) "a" else "div"
        return """
            <$tagName class="pinned-bar$clickableClass"$jumpAttrs>
                <span class="pinned-icon" aria-hidden="true">$pinSvg</span>
                <span class="pinned-content">
                    <span class="pinned-label">Pinned message</span>
                    <span class="pinned-text" dir="auto">${escapeHtml(displayLine)}</span>
                </span>
                $trailingHtml
            </$tagName>
        """.trimIndent()
    }

    private fun renderMessagesListHtml(
        messages: List<CapturedMessage>,
        zoneId: ZoneId,
        pathPrefix: String = "",
        forDrive: Boolean = false,
        groupFolderName: String = "",
        imageDataUriProvider: ((groupFolderName: String, attachment: MediaAttachment) -> String?)? = null,
        overlayPrefix: String = "m",
        closeTargetHash: String = "#_",
        mediaOverlaysOut: StringBuilder? = null,
        driveUrlsByPath: Map<String, String> = emptyMap(),
        alreadyDeduplicated: Boolean = false,
        themeColors: HtmlThemeColors = HtmlThemeColors()
    ): String {
        val dedupedMessages = if (alreadyDeduplicated) {
            messages
        } else {
            MessageDeduplicator.deduplicateStoredMessages(
                messages = messages.filterNot(::shouldExcludeMessage),
                zoneId = zoneId
            )
        }
        // Collapse same-minute truncated-sender duplicates (e.g. "~ Name…" vs "~ Name🦚")
        // and same-minute misattributed Contact vs "You" outgoing duplicates (e.g. "Mom: שכחתי" + "You: שכחתי").
        val cleanedDeduped = collapseSameMinuteSenderConflicts(dedupedMessages)
        // Render newest -> oldest so newest messages appear at the top (scroll down for older)
        val sortedMessages = cleanedDeduped.asReversed()
        if (sortedMessages.isEmpty()) {
            return """
            <div class="empty-state">
                <p>No messages captured for this chat yet.</p>
            </div>
            """.trimIndent()
        }
        val msgDomIds = buildMessageDomIds(sortedMessages, overlayPrefix)
        val knownMultiWordMentionNames = sortedMessages.asSequence()
            .flatMap { m ->
                sequenceOf(m.senderName, m.replyToSender.orEmpty()) + m.mentions.asSequence().map { it.removePrefix("@") }
            }
            .map { raw -> NotificationParser.cleanBiDi(raw).removePrefix("~").trim() }
            .filter { it.contains(' ') && it.length >= 4 }
            .distinct()
            .sortedByDescending { it.length }
            .toList()
        val allImageSlots = mutableListOf<Pair<Int, Int>>()
        val allStickerSlots = mutableListOf<Pair<Int, Int>>()
        sortedMessages.forEachIndexed { msgIdx, msg ->
            msg.attachments.forEachIndexed { attIdx, att ->
                val rawName = att.fileName.trim().ifBlank { att.relativePath.substringAfterLast('/') }
                when {
                    att.category == MediaCategory.STICKERS -> allStickerSlots.add(msgIdx to attIdx)
                    isImageAttachment(att, rawName, sanitizeRelativePath(att.relativePath)) -> allImageSlots.add(msgIdx to attIdx)
                    else -> Unit
                }
            }
        }
        val selectedSlots = mutableListOf<Pair<Int, Int>>()
        var remainingBudget = MAX_INLINE_IMAGE_THUMBNAILS
        val imageSlotsByMsg = allImageSlots.groupBy { it.first }
        for ((_, slots) in imageSlotsByMsg.entries) {
            if (remainingBudget <= 0) break
            // Never split a multi-photo album mid-strip: if an album starts within budget, include all of its photos (up to album cap).
            val toInclude = if (slots.size >= 2) slots.take(MAX_ALBUM_INLINE_IMAGES) else slots.take(remainingBudget)
            selectedSlots.addAll(toInclude)
            remainingBudget -= toInclude.size
        }
        if (remainingBudget > 0) {
            selectedSlots.addAll(allStickerSlots.take(remainingBudget))
        }
        val inlineImageSlotsByMsg = selectedSlots
            .groupBy({ it.first }, { it.second })
            .mapValues { it.value.toSet() }

        val sb = StringBuilder()
        var lastDayKey: String? = null
        sortedMessages.forEachIndexed { msgIdx, msg ->
            val dayKey = formatDayKey(msg.timestamp, zoneId, themeColors.dateFormat)
            val formattedTime = formatTimeOnly(msg.timestamp, zoneId, themeColors.timeFormat)
            val displaySender = NotificationParser.cleanSenderName(msg.senderName, msg.groupName)
                .ifBlank { msg.senderName.trim().ifBlank { "Member" } }
            val isOutgoing = msg.isFromSelf ||
                displaySender.equals("You", ignoreCase = true) ||
                displaySender == "את/ה" ||
                displaySender == "אתה" ||
                displaySender == "את"
            val cardClass = buildList {
                add("message-card")
                if (isOutgoing) add("self")
                if (msg.isEdited) add("edited")
                if (msg.isDeleted) add("deleted")
            }.joinToString(" ")
            val headerMetaHtml = if (msg.isEdited || msg.isDeleted) {
                val badges = buildString {
                    if (msg.isEdited) append("""<span class="edited-badge">Edited</span>""")
                    if (msg.isDeleted) append("""<span class="deleted-badge">Deleted</span>""")
                }
                """<span class="message-meta">$badges<time class="timestamp">$formattedTime</time></span>"""
            } else {
                """<time class="timestamp">$formattedTime</time>"""
            }
            val cleanGroupFolder = groupFolderName.trim('/')
            val candidateBodyForLoc = if (msg.attachments.isNotEmpty()) {
                stripLeadingMediaEmojiWhenAttached(msg.messageText, msg.attachments)
            } else {
                NotificationParser.stripStrayCameraPrefixFromLocation(msg.messageText)
            }
            val isSpecialEventOrContactCard = !msg.isDeleted && (
                EventParser.isEventText(candidateBodyForLoc) ||
                    NotificationParser.isContactCardText(candidateBodyForLoc)
                )
            val candidateLocationQueries = if (!msg.isDeleted &&
                !isSpecialEventOrContactCard &&
                candidateBodyForLoc.isNotBlank() &&
                !NotificationParser.isGenericMediaPlaceholderOnly(candidateBodyForLoc)
            ) {
                extractLocationQueries(candidateBodyForLoc)
            } else {
                emptyList()
            }
            val candidateIsGenericLoc = !msg.isDeleted &&
                !isSpecialEventOrContactCard &&
                candidateLocationQueries.isEmpty() &&
                candidateBodyForLoc.isNotBlank() &&
                isGenericWhatsAppLocationCardText(candidateBodyForLoc)
            val isLocationMessageCard = candidateLocationQueries.isNotEmpty() || candidateIsGenericLoc
            // Never render WhatsApp's low-res map thumbnail inside or below location cards;
            // crisp green SVG map preview is always used instead.
            val suppressedLocationImageIndices = if (isLocationMessageCard) {
                msg.attachments.indices.filter { msg.attachments[it].category == MediaCategory.IMAGES }.toSet()
            } else {
                emptySet()
            }
            val attachmentsToRender = if (suppressedLocationImageIndices.isNotEmpty()) {
                msg.attachments.filterIndexed { idx, _ -> idx !in suppressedLocationImageIndices }
            } else {
                msg.attachments
            }

            val attachmentsHtml = renderAttachmentsHtml(
                attachments = msg.attachments,
                pathPrefix = pathPrefix,
                forDrive = forDrive,
                groupFolderName = groupFolderName,
                imageDataUriProvider = imageDataUriProvider,
                overlayPrefix = "${overlayPrefix}_$msgIdx",
                closeTargetHash = closeTargetHash,
                mediaOverlaysOut = mediaOverlaysOut,
                driveUrlsByPath = driveUrlsByPath,
                inlineImageAttIndices = if (themeColors.showMediaPreviews) {
                    inlineImageSlotsByMsg[msgIdx].orEmpty()
                } else {
                    emptySet()
                },
                showMediaPreviews = themeColors.showMediaPreviews,
                messageText = msg.messageText,
                excludedAttachmentIndices = suppressedLocationImageIndices
            )
            val hasRenderedMedia = attachmentsHtml.isNotBlank() && attachmentsToRender.isNotEmpty()
            val rawBodyForRender = stripLeakedPictureInPictureLines(
                if (hasRenderedMedia || suppressedLocationImageIndices.isNotEmpty()) {
                    stripLeadingMediaEmojiWhenAttached(msg.messageText, msg.attachments)
                } else {
                    NotificationParser.stripStrayCameraPrefixFromLocation(msg.messageText)
                }
            )
            val baseBodyText = if (!msg.isDeleted && msg.attachments.isNotEmpty()) {
                NotificationParser.stripLeadingAvatarInitialLine(
                    body = rawBodyForRender,
                    senderName = displaySender,
                    hasMediaAttachments = true
                )
            } else {
                rawBodyForRender
            }
            val pendingDocMeta = if (!hasRenderedMedia && !msg.isDeleted) {
                com.veltz_org.wadrivesync.data.media.MediaSyncHelper
                    .shouldRenderAsDocumentCardWithoutAttachment(baseBodyText)
            } else {
                null
            }
            val pendingDocHtml = if (pendingDocMeta != null) {
                val badgeLabel = pendingDocMeta.typeBadge
                val metaHtml = pendingDocMeta.sizeOrPages?.let { meta ->
                    """<span class="media-card-meta" dir="auto">${escapeHtml(meta)}</span>"""
                }.orEmpty()
                """
                <div class="media-item">
                    <div class="media-drive-card media-drive-card-pending">
                        <span class="media-card-type">${escapeHtml(badgeLabel)}</span>
                        <span class="media-card-name" dir="auto">${escapeHtml(pendingDocMeta.fileName)}</span>
                        $metaHtml
                        <span class="media-card-pending-badge">Not yet downloaded on phone</span>
                    </div>
                </div>
                """.trimIndent()
            } else {
                ""
            }
            val bodyAfterPendingDoc = if (pendingDocMeta != null) {
                com.veltz_org.wadrivesync.data.media.MediaSyncHelper
                    .extractDocumentCaptionText(baseBodyText, pendingDocMeta)
            } else {
                baseBodyText
            }
            val hideMediaPlaceholderBody = bodyAfterPendingDoc.isBlank() ||
                (!msg.isDeleted && NotificationParser.isGenericMediaPlaceholderOnly(bodyAfterPendingDoc)) ||
                (hasRenderedMedia && isRedundantMediaPlaceholderText(bodyAfterPendingDoc, msg.attachments))
            val locationQueries = if (hideMediaPlaceholderBody || isSpecialEventOrContactCard) {
                emptyList()
            } else {
                extractLocationQueries(bodyAfterPendingDoc)
            }
            val mapsUrls = locationQueries.mapNotNull(::buildGoogleMapsSearchUrl).distinct()
            val isGenericLocationOnly = !isSpecialEventOrContactCard &&
                locationQueries.isEmpty() &&
                !hideMediaPlaceholderBody &&
                isGenericWhatsAppLocationCardText(bodyAfterPendingDoc)
            val strippedLocationBody = stripLeadingPinEmojiWhenLocationAttached(bodyAfterPendingDoc, mapsUrls)
            val displayBodyText = if (locationQueries.isNotEmpty() || isGenericLocationOnly) {
                filterNonRedundantLocationUserText(strippedLocationBody, locationQueries)
            } else {
                strippedLocationBody
            }
            val hidePlaceholderBody = hideMediaPlaceholderBody ||
                isGenericLocationOnly ||
                displayBodyText.isBlank() ||
                (mapsUrls.isNotEmpty() && isRedundantLocationPlaceholderText(displayBodyText))
            val pollData = if (!hidePlaceholderBody && !msg.isDeleted) {
                PollParser.parse(displayBodyText)
            } else {
                null
            }
            val callInfo = if (!hidePlaceholderBody && !msg.isDeleted && pollData == null) {
                CallParser.parse(displayBodyText)
            } else {
                null
            }
            val eventData = if (!hidePlaceholderBody && !msg.isDeleted && pollData == null && callInfo == null) {
                EventParser.parse(displayBodyText)
            } else {
                null
            }
            val isContactCard = !hidePlaceholderBody &&
                !msg.isDeleted &&
                pollData == null &&
                callInfo == null &&
                eventData == null &&
                NotificationParser.isContactCardText(displayBodyText)
            val bodyHtml = when {
                hidePlaceholderBody -> ""
                pollData != null -> renderPollCardHtml(pollData)
                callInfo != null -> renderCallCardHtml(callInfo, isOutgoing)
                eventData != null -> renderEventCardHtml(eventData)
                isContactCard -> renderContactCardHtml(displayBodyText)
                else -> """<div class="message-body" dir="auto">${formatLinkedBodyHtml(stripSyntheticLeadingEmoji(displayBodyText), knownMultiWordMentionNames)}</div>"""
            }
            val directMsgMapsUrl = extractDirectMapsUrl(msg.messageText)
            val isLiveLocMsg = !isSpecialEventOrContactCard && isLiveLocationText(bodyAfterPendingDoc)
            val liveLocStatus = if (isLiveLocMsg) extractLiveLocationStatus(bodyAfterPendingDoc) else null
            val defaultLocTitle = if (isLiveLocMsg) "Live Location" else "Shared Location"
            val mapsHtml = when {
                locationQueries.isNotEmpty() -> {
                    data class RenderedLocSpec(
                        val title: String,
                        val subtitle: String,
                        val mapsUrl: String,
                        val geoUri: String?
                    )
                    val specsByTarget = LinkedHashMap<String, RenderedLocSpec>()
                    locationQueries.forEach { query ->
                        val trimmedQ = query.trim()
                        val queryIsDirectMapsUrl = (trimmedQ.startsWith("https://", ignoreCase = true) ||
                            trimmedQ.startsWith("http://", ignoreCase = true)) && isGoogleMapsUrl(trimmedQ)
                        val coords = extractCoordinatesPair(trimmedQ)
                            ?: extractCoordinatesPair(directMsgMapsUrl)
                        val textWithoutCoords = when {
                            queryIsDirectMapsUrl -> ""
                            coords != null -> trimmedQ
                                .replace(COORDS_ENCODED_REGEX, "")
                                .replace(GEO_URI_REGEX, "")
                                .trim(',', ' ', '\n')
                            else -> trimmedQ
                        }
                        val (locTitle, baseSubtitle) = when {
                            textWithoutCoords.contains('·') && textWithoutCoords.isNotBlank() -> {
                                val head = textWithoutCoords.substringBefore('·').trim()
                                val tail = textWithoutCoords.substringAfter('·').trim()
                                if (head.isNotBlank() && tail.isNotBlank()) {
                                    head to tail
                                } else {
                                    textWithoutCoords to (coords ?: "")
                                }
                            }
                            textWithoutCoords.isNotBlank() && coords != null -> {
                                val head = textWithoutCoords.substringBefore(',').trim()
                                val tail = textWithoutCoords.substringAfter(',').trim().takeIf { it != head }
                                (if (head.isNotBlank()) head else defaultLocTitle) to (tail ?: coords)
                            }
                            textWithoutCoords.contains(',') -> {
                                val head = textWithoutCoords.substringBefore(',').trim()
                                val tail = textWithoutCoords.substringAfter(',').trim()
                                if (head.isNotBlank() && tail.isNotBlank()) head to tail else textWithoutCoords to ""
                            }
                            textWithoutCoords.isNotBlank() -> textWithoutCoords to (coords ?: "")
                            coords != null -> defaultLocTitle to coords
                            else -> defaultLocTitle to ""
                        }
                        val locSubtitle = when {
                            liveLocStatus != null && baseSubtitle.isBlank() -> liveLocStatus
                            liveLocStatus != null && !baseSubtitle.contains(liveLocStatus, ignoreCase = true) -> "$liveLocStatus · $baseSubtitle"
                            else -> baseSubtitle
                        }
                        // Priority: 1) GPS coords -> https://www.google.com/maps?q=<lat>,<lng>
                        //           2) Direct extracted Google Maps/Waze URL
                        //           3) Human-readable address fallback
                        val resolvedDirectUrl = when {
                            queryIsDirectMapsUrl -> trimmedQ
                            directMsgMapsUrl != null -> directMsgMapsUrl
                            else -> null
                        }
                        val webQuery = when {
                            coords != null -> coords
                            resolvedDirectUrl != null -> resolvedDirectUrl
                            locTitle != defaultLocTitle && baseSubtitle.isNotBlank() -> "$locTitle, $baseSubtitle"
                            locTitle != defaultLocTitle -> locTitle
                            else -> trimmedQ
                        }
                        val webFallbackUrl = buildGoogleMapsSearchUrl(webQuery) ?: return@forEach
                        val navQuery = when {
                            locTitle != defaultLocTitle && baseSubtitle.isNotBlank() && coords == null -> "$locTitle, $baseSubtitle"
                            locTitle != defaultLocTitle -> locTitle
                            else -> null
                        }
                        val geoUri = when {
                            coords != null -> buildGeoLocationUri(coords = coords, placeName = navQuery)
                                .takeIf { it.isNotBlank() && it != "geo:0,0" }
                            resolvedDirectUrl != null -> null // Prefer opening direct Maps short/deep URL directly
                            else -> buildGeoLocationUri(coords = null, placeName = navQuery)
                                .takeIf { it.isNotBlank() && it != "geo:0,0" }
                        }
                        val spec = RenderedLocSpec(locTitle, locSubtitle, webFallbackUrl, geoUri)
                        val dedupKey = webFallbackUrl.lowercase(Locale.ROOT)
                        val existing = specsByTarget[dedupKey]
                        // Prefer the spec with a specific place title / richer subtitle when both point to the same Maps URL
                        if (existing == null ||
                            (existing.title == defaultLocTitle && spec.title != defaultLocTitle) ||
                            (existing.subtitle.isBlank() && spec.subtitle.isNotBlank() && spec.title != defaultLocTitle)
                        ) {
                            specsByTarget[dedupKey] = spec
                        }
                    }
                    val cards = specsByTarget.values.map { spec ->
                        if (themeColors.showLinkPreviews) {
                            renderLocationCardHtml(
                                title = spec.title,
                                subtitle = spec.subtitle,
                                mapsUrl = spec.mapsUrl,
                                geoUri = spec.geoUri,
                                mapPreviewImageUri = null,
                                isLive = isLiveLocMsg
                            )
                        } else {
                            val label = if (spec.subtitle.isNotBlank()) "${spec.title} — ${spec.subtitle}" else spec.title
                            """<a class="location-shared-card" href="${escapeHtml(spec.mapsUrl)}" target="_blank" rel="noopener noreferrer">${escapeHtml(label)}</a>"""
                        }
                    }.distinct().joinToString("\n")
                    if (cards.isNotBlank()) """<div class="maps-actions">$cards</div>""" else ""
                }
                isGenericLocationOnly -> {
                    val genericHtml = if (themeColors.showLinkPreviews) {
                        renderLocationCardHtml(
                            title = defaultLocTitle,
                            subtitle = liveLocStatus ?: "Location shared in WhatsApp",
                            mapsUrl = directMsgMapsUrl ?: "https://www.google.com/maps",
                            geoUri = null,
                            mapPreviewImageUri = null,
                            isLive = isLiveLocMsg
                        )
                    } else {
                        val href = escapeHtml(directMsgMapsUrl ?: "https://www.google.com/maps")
                        """<a class="location-shared-card" href="$href" target="_blank" rel="noopener noreferrer">${escapeHtml(defaultLocTitle)}</a>"""
                    }
                    """
                    <div class="maps-actions">
                        $genericHtml
                    </div>
                    """.trimIndent()
                }
                else -> ""
            }
            val senderHue = SenderColorPalette.hueForSender(displaySender)
            val quoteHtml = msg.replyToText?.trim()?.takeIf {
                it.isNotBlank() && !NotificationParser.isBogusContactActionQuote(msg.replyToSender, it)
            }?.let { rawQuoteInput ->
                val rawQuoteText = stripSyntheticLeadingEmoji(
                    NotificationParser.stripPhoneLeaksFromQuoteText(rawQuoteInput)
                ).takeIf { it.isNotBlank() }
                    ?: return@let ""
                val cleanedQuoteSender = msg.replyToSender
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { s ->
                        if (s.equals("You", ignoreCase = true) || s == "אני" || s == "את/ה" || s == "אתה" || s == "את") {
                            "You"
                        } else {
                            NotificationParser.cleanSenderName(s, msg.groupName).ifBlank { s }
                        }
                    }
                val quoteHue = if (cleanedQuoteSender != null) {
                    SenderColorPalette.hueForSender(cleanedQuoteSender)
                } else {
                    senderHue
                }
                val quoteSenderHtml = if (cleanedQuoteSender != null) {
                    """<div class="quote-sender" dir="auto">${escapeHtml(cleanedQuoteSender)}</div>"""
                } else {
                    ""
                }
                val replyTargetDomId = findJumpTargetDomId(
                    sortedMessages = sortedMessages,
                    domIds = msgDomIds,
                    queryText = rawQuoteText,
                    querySender = cleanedQuoteSender,
                    groupName = msg.groupName,
                    beforeIndex = msgIdx
                )
                val quoteClass = if (replyTargetDomId != null) "quote-box quote-jump" else "quote-box"
                if (replyTargetDomId != null) {
                    val escapedTarget = escapeHtml(replyTargetDomId)
                    """
                    <a class="$quoteClass" href="#$escapedTarget" data-jump-target="$escapedTarget" title="Jump to original message" style="--quote-hue: $quoteHue" dir="auto">
                        $quoteSenderHtml
                        <div class="quote-text" dir="auto">${escapeHtml(rawQuoteText).replace("\n", "<br>")}</div>
                    </a>
                    """.trimIndent()
                } else {
                    """
                    <div class="$quoteClass" style="--quote-hue: $quoteHue" data-unarchived-jump="reply" title="Original message was sent before this archive started" dir="auto">
                        $quoteSenderHtml
                        <div class="quote-text" dir="auto">${escapeHtml(rawQuoteText).replace("\n", "<br>")}</div>
                    </div>
                    """.trimIndent()
                }
            }.orEmpty()
            val reactionBadges = ReactionFormatter.parse(msg.reactions)
            val reactionsHtml = if (reactionBadges.isNotEmpty()) {
                val pills = reactionBadges.joinToString("\n") { badge ->
                    """<span class="reaction-pill">${escapeHtml(badge.displayText())}</span>"""
                }
                """
                <div class="reactions-row">
                    $pills
                </div>
                """.trimIndent()
            } else {
                ""
            }
            if (!msg.isDeleted &&
                bodyHtml.isBlank() &&
                mapsHtml.isBlank() &&
                pendingDocHtml.isBlank() &&
                attachmentsHtml.isBlank() &&
                quoteHtml.isBlank()
            ) {
                return@forEachIndexed
            }
            if (dayKey != lastDayKey) {
                lastDayKey = dayKey
                sb.append("""<div class="date-divider"><span>$dayKey</span></div>""").append('\n')
            }
            val hasDocsFilter = !msg.isDeleted && (
                attachmentsToRender.any { it.category == MediaCategory.DOCUMENTS } ||
                    pendingDocMeta != null ||
                    (!hidePlaceholderBody &&
                        MediaSyncHelper.inferHintCategory(displayBodyText) == MediaCategory.DOCUMENTS)
                )
            val hasVoiceFilter = !msg.isDeleted && (
                attachmentsToRender.any {
                    it.category == MediaCategory.VOICEMAILS || it.category == MediaCategory.AUDIO
                } ||
                    (!hidePlaceholderBody &&
                        MediaSyncHelper.inferHintCategory(displayBodyText)?.let {
                            it == MediaCategory.VOICEMAILS || it == MediaCategory.AUDIO
                        } == true)
                )
            val hasLinksFilter = !msg.isDeleted && !hidePlaceholderBody &&
                splitTextWithLinks(displayBodyText).any { it is LinkTextSegment.Url }
            val hasPhotosFilter = !msg.isDeleted && (
                attachmentsToRender.any { it.category == MediaCategory.IMAGES } ||
                    (!isLocationMessageCard &&
                        !hidePlaceholderBody &&
                        !hasDocsFilter &&
                        !hasLinksFilter &&
                        attachmentsToRender.none { it.category == MediaCategory.VIDEOS } &&
                        MediaSyncHelper.inferHintCategory(displayBodyText) == MediaCategory.IMAGES)
                )
            val hasVideosFilter = !msg.isDeleted && (
                attachmentsToRender.any { it.category == MediaCategory.VIDEOS } ||
                    (!isLocationMessageCard &&
                        !hidePlaceholderBody &&
                        MediaSyncHelper.inferHintCategory(displayBodyText) == MediaCategory.VIDEOS)
                )
            val hasStickersFilter = !msg.isDeleted && (
                attachmentsToRender.any { it.category == MediaCategory.STICKERS } ||
                    (!hidePlaceholderBody &&
                        MediaSyncHelper.inferHintCategory(displayBodyText) == MediaCategory.STICKERS)
                )
            val hasLocationsFilter = !msg.isDeleted && (locationQueries.isNotEmpty() || mapsHtml.isNotBlank())
            val hasMentionsFilter = !msg.isDeleted && (
                msg.mentions.isNotEmpty() || NotificationParser.extractMentions(displayBodyText).isNotEmpty()
                )
            val msgFilterCats = buildList {
                if (hasDocsFilter) add("docs")
                if (hasVoiceFilter) add("voice")
                if (hasPhotosFilter) add("photos")
                if (hasVideosFilter) add("videos")
                if (hasStickersFilter) add("stickers")
                if (hasLinksFilter) add("links")
                if (hasLocationsFilter) add("locations")
                if (hasMentionsFilter) add("mentions")
            }.joinToString(" ")
            val filterCatsAttr = if (msgFilterCats.isNotBlank()) """ data-msg-cats="$msgFilterCats"""" else ""
            val msgDomId = msgDomIds[msgIdx]
            val isoDayKey = Instant.ofEpochMilli(msg.timestamp).atZone(zoneId).toLocalDate().toString()
            sb.append(
                """
                <article class="$cardClass" id="${escapeHtml(msgDomId)}" data-day-iso="$isoDayKey" data-msg-ts="${msg.timestamp}"$filterCatsAttr>
                    <div class="message-header">
                        <span class="sender" style="--sender-hue: $senderHue" dir="auto">${escapeHtml(displaySender)}</span>
                        $headerMetaHtml
                    </div>
                    $quoteHtml
                    $bodyHtml
                    $mapsHtml
                    $pendingDocHtml
                    $attachmentsHtml
                    $reactionsHtml
                </article>
                """.trimIndent()
            ).append('\n')
        }
        val rendered = sb.toString().trimEnd()
        return rendered.ifBlank {
            """
            <div class="empty-state">
                <p>No messages captured for this chat yet.</p>
            </div>
            """.trimIndent()
        }
    }

    fun formatCardPreviewText(
        message: CapturedMessage,
        includeDeletedPrefix: Boolean = true
    ): String {
        val preview = formatRawCardPreviewText(message)
        if (!includeDeletedPrefix || !message.isDeleted) return preview
        return when {
            preview.isBlank() -> "Deleted"
            preview.startsWith("Deleted:", ignoreCase = true) -> preview
            else -> "Deleted: $preview"
        }
    }

    private fun formatRawCardPreviewText(message: CapturedMessage): String {
        val rawCleanBody = NotificationParser.cleanBiDi(message.messageText)
            .replace(LINE_BREAK_RUN_REGEX, " ")
            .replace(WHITESPACE_RUN_REGEX, " ")
            .trim()
        val firstAttachment = message.attachments.firstOrNull()
        val locCandidateBody = NotificationParser.stripStrayCameraPrefixFromLocation(rawCleanBody)
        val hasLocationQuery = extractLocationQueries(locCandidateBody).isNotEmpty()
        val isLocationWithImagePreview = firstAttachment?.category == MediaCategory.IMAGES &&
            (hasLocationQuery || isGenericWhatsAppLocationCardText(locCandidateBody))
        val cleanedBody = if (firstAttachment == null || isLocationWithImagePreview) {
            if (hasLocationQuery || isGenericWhatsAppLocationCardText(locCandidateBody)) {
                stripTrailingLocationAttributionDomain(locCandidateBody).ifBlank { locCandidateBody }
            } else {
                locCandidateBody
            }
        } else {
            rawCleanBody
        }
        if (firstAttachment != null && !isLocationWithImagePreview) {
            val isExplicitGif = firstAttachment.category == MediaCategory.VIDEOS &&
                (firstAttachment.mimeType.equals("image/gif", ignoreCase = true) ||
                    firstAttachment.fileName.endsWith(".gif", ignoreCase = true) ||
                    EXPLICIT_GIF_BODY_REGEX.matches(cleanedBody))
            val mediaLabel = when (firstAttachment.category) {
                MediaCategory.IMAGES -> "Photo"
                MediaCategory.VIDEOS -> if (isExplicitGif) "GIF" else "Video"
                MediaCategory.VOICEMAILS -> "Voicemail"
                MediaCategory.AUDIO -> if (firstAttachment.fileName.isNotBlank()) {
                    "Audio: ${firstAttachment.fileName}"
                } else {
                    "Audio"
                }
                MediaCategory.STICKERS -> "Sticker"
                MediaCategory.DOCUMENTS -> firstAttachment.fileName.ifBlank { "Document" }
            }
            val strippedMediaCaption = if (firstAttachment.category == MediaCategory.IMAGES) {
                stripLeadingCameraEmojiWhenImageAttached(cleanedBody, message.attachments)
            } else {
                cleanedBody
            }
            val cleanPreviewSender = NotificationParser.cleanSenderName(message.senderName)
                .ifBlank { message.senderName.trim() }
            val captionForPreview = NotificationParser.stripLeadingAvatarInitialLine(
                body = stripSyntheticLeadingEmoji(strippedMediaCaption),
                senderName = cleanPreviewSender,
                hasMediaAttachments = true
            )
            val isRedundant = captionForPreview.isBlank() ||
                isRedundantMediaPlaceholderText(captionForPreview, message.attachments)
            return if (isRedundant) {
                mediaLabel
            } else {
                "$mediaLabel · $captionForPreview"
            }
        }

        val docHint = MediaSyncHelper.extractDocumentFilenameHint(cleanedBody)
        if (!docHint.isNullOrBlank()) {
            return docHint
        }

        EventParser.parse(message.messageText)?.let { ev ->
            val dtSuffix = ev.dateTime?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
            return "Event · ${ev.title}$dtSuffix"
        }
        PollParser.parse(message.messageText)?.let { poll ->
            return "Poll: ${poll.question}"
        }
        CallParser.parse(message.messageText)?.let { call ->
            return call.formatCanonicalText()
        }
        if (NotificationParser.isContactCardText(message.messageText)) {
            return NotificationParser.formatContactCardText(message.messageText) ?: stripSyntheticLeadingEmoji(cleanedBody)
        }
        if (hasLocationQuery || isGenericWhatsAppLocationCardText(locCandidateBody)) {
            val cleanLoc = stripSyntheticLeadingEmoji(cleanedBody)
                .replace(PREVIEW_LOCATION_PREFIX_REGEX, "")
                .trim()
            return if (cleanLoc.isNotBlank()) "Location: $cleanLoc" else "Shared Location"
        }

        val normalizedPlaceholder = cleanedBody
            .replace(SURROGATE_AND_DINGBAT_REGEX, " ")
            .replace(WHITESPACE_RUN_REGEX, " ")
            .trim()
            .trim('[', ']', '(', ')', '•', '-', ':')
            .trim()
            .lowercase()
        return when (normalizedPlaceholder) {
            "photo", "image", "picture", "sent a photo", "sent an image", "sent a picture",
            "photo omitted", "image omitted", "תמונה", "נשלחה תמונה" -> "Photo"
            "gif", "sent a gif", "gif omitted", "גיף", "ג'יף", "נשלח גיף", "נשלח ג'יף" -> "GIF"
            "video", "sent a video", "video message", "sent a video message",
            "video omitted", "סרטון", "נשלח סרטון" -> "Video"
            "voicemail", "voice message", "voice note", "sent a voice message",
            "audio omitted", "הודעה קולית", "נשלחה הודעה קולית" -> "Voicemail"
            "audio", "sent audio", "שמע" -> "Audio"
            "sticker", "sent a sticker", "sticker omitted", "מדבקה", "סטיקר" -> "Sticker"
            "document", "file", "pdf", "sent a document", "sent a file",
            "document omitted", "קובץ", "נשלח קובץ", "מסמך" -> "Document"
            else -> stripSyntheticLeadingEmoji(cleanedBody)
        }
    }

    private val STICKER_ONLY_TEXT_REGEX = Regex(
        "^(?:sticker|sent\\s+a\\s+sticker|sticker\\s+omitted|מדבקה|סטיקר|נשלחה\\s+מדבקה)$",
        RegexOption.IGNORE_CASE
    )
    private val VIDEO_ONLY_TEXT_REGEX = Regex(
        "^(?:video|videos|gif|sent\\s+a\\s+video|sent\\s+a\\s+gif|video\\s+message|video\\s+omitted|סרטון|סרטונים|נשלח\\s+סרטון)(?:\\s*\\([^)]*\\))?$",
        RegexOption.IGNORE_CASE
    )
    private val AUDIO_ONLY_TEXT_REGEX = Regex(
        "^(?:voice\\s+message|voice\\s+note|voicemail|audio|sent\\s+a\\s+voice\\s+message|audio\\s+omitted|הודעה\\s+קולית|שמע)(?:\\s*\\([^)]*\\))?$",
        RegexOption.IGNORE_CASE
    )
    private val IMAGE_ONLY_TEXT_REGEX = Regex(
        "^(?:photo|photos|image|images|picture|sent\\s+a\\s+photo|photo\\s+omitted|\\d+\\s+photos?|תמונה|תמונות|\\d+\\s+תמונות)$",
        RegexOption.IGNORE_CASE
    )

    fun filterAttachmentsForGroup(
        attachments: List<MediaAttachment>,
        filters: GroupFilterConfig
    ): List<MediaAttachment> {
        if (!filters.hasActiveFilters || attachments.isEmpty()) return attachments
        return attachments.filterNot { filters.blocksCategory(it.category) }
    }

    fun shouldFilterOutMessage(
        message: CapturedMessage,
        filters: GroupFilterConfig
    ): Boolean {
        if (!filters.hasActiveFilters) return false
        val cleanText = NotificationParser.cleanBiDi(message.messageText).trim()
        val lowerText = cleanText.lowercase(Locale.ROOT)
        val lowerSender = NotificationParser.cleanBiDi(message.senderName).trim().lowercase(Locale.ROOT)

        // 1) Blocked keywords (case-insensitive substring match against message text or sender name)
        if (filters.blockedKeywords.isNotEmpty()) {
            for (kw in filters.blockedKeywords) {
                val needle = kw.trim().lowercase(Locale.ROOT)
                if (needle.isNotEmpty() && (lowerText.contains(needle) || lowerSender.contains(needle))) {
                    return true
                }
            }
        }

        // 1b) Blocked senders (exact or trimmed-tilde case-insensitive sender match)
        if (filters.blockedSenders.isNotEmpty()) {
            val cleanSenderCore = lowerSender.trimStart('~', ' ').trim()
            for (blocked in filters.blockedSenders) {
                val targetSender = NotificationParser.cleanBiDi(blocked).trim().trimStart('~', ' ').trim().lowercase(Locale.ROOT)
                if (targetSender.isNotEmpty() && (cleanSenderCore == targetSender || lowerSender == targetSender)) {
                    return true
                }
            }
        }

        // 2) Media-category filters (stickers, videos, audio/voice, images)
        val hadAttachments = message.attachments.isNotEmpty()
        val survivingAttachments = filterAttachmentsForGroup(message.attachments, filters)
        val strippedLeadingIconText = stripSyntheticLeadingEmoji(cleanText).trim()
        val isGenericMediaText = strippedLeadingIconText.isBlank() ||
            NotificationParser.isGenericMediaPlaceholderOnly(cleanText)

        if (filters.excludeStickers) {
            val allStickers = hadAttachments && message.attachments.all { it.category == MediaCategory.STICKERS }
            if (STICKER_ONLY_TEXT_REGEX.matches(strippedLeadingIconText) || (allStickers && isGenericMediaText)) {
                return true
            }
        }
        if (filters.excludeVideos) {
            val allVideos = hadAttachments && message.attachments.all { it.category == MediaCategory.VIDEOS }
            if (VIDEO_ONLY_TEXT_REGEX.matches(strippedLeadingIconText) || (allVideos && isGenericMediaText)) {
                return true
            }
        }
        if (filters.excludeAudio) {
            val allAudio = hadAttachments && message.attachments.all {
                it.category == MediaCategory.AUDIO || it.category == MediaCategory.VOICEMAILS
            }
            if (AUDIO_ONLY_TEXT_REGEX.matches(strippedLeadingIconText) || (allAudio && isGenericMediaText)) {
                return true
            }
        }
        if (filters.excludeImages) {
            val allImages = hadAttachments && message.attachments.all { it.category == MediaCategory.IMAGES }
            if (IMAGE_ONLY_TEXT_REGEX.matches(strippedLeadingIconText) || (allImages && isGenericMediaText)) {
                return true
            }
        }
        if (hadAttachments && survivingAttachments.isEmpty() && isGenericMediaText) {
            return true
        }

        // 3) "Docs & Links Only" preset: keep only messages containing documents, pending document hints, or URL links
        if (filters.onlyDocsAndLinks) {
            val hasDocument = survivingAttachments.any { it.category == MediaCategory.DOCUMENTS } ||
                MediaSyncHelper.shouldRenderAsDocumentCardWithoutAttachment(cleanText) != null
            val hasUrlLink = msgHasUrl(cleanText)
            if (!hasDocument && !hasUrlLink) {
                return true
            }
        }

        return false
    }

    private fun msgHasUrl(text: String): Boolean =
        splitTextWithLinks(text).any { it is LinkTextSegment.Url }

    fun applyGroupFilters(
        messages: List<CapturedMessage>,
        filters: GroupFilterConfig
    ): List<CapturedMessage> {
        if (!filters.hasActiveFilters || messages.isEmpty()) return messages
        val out = ArrayList<CapturedMessage>(messages.size)
        for (msg in messages) {
            if (shouldFilterOutMessage(msg, filters)) continue
            val filteredAtts = filterAttachmentsForGroup(msg.attachments, filters)
            if (filteredAtts.size != msg.attachments.size) {
                out.add(msg.copy(attachments = filteredAtts))
            } else {
                out.add(msg)
            }
        }
        return out
    }

    private data class ResolvedIndexGroup(
        val group: TrackedGroupSummary,
        val effectiveCount: Int,
        val candidateLast: CapturedMessage?,
        val recentTimestampsCsv: String = ""
    )

    fun generateIndexHtml(
        groups: List<TrackedGroupSummary>,
        zoneId: ZoneId = ZoneId.systemDefault(),
        messagesByGroup: Map<String, List<CapturedMessage>> = emptyMap(),
        themeColors: HtmlThemeColors = HtmlThemeColors(),
        forDrive: Boolean = false,
        @Suppress("UNUSED_PARAMETER")
        imageDataUriProvider: ((groupFolderName: String, attachment: MediaAttachment) -> String?)? = null,
        driveUrlsByPath: Map<String, String> = emptyMap(),
        targetDate: LocalDate = LocalDate.now(zoneId)
    ): String {
        val recentCutoffMs = targetDate.minusDays(2).atStartOfDay(zoneId).toInstant().toEpochMilli()
        // Incognito groups still sync to Drive & keep their own messages.html; Drive index.html omits them while local index.html marks them clearly.
        val visibleGroups = if (forDrive) groups.filterNot { it.isIncognito } else groups
        val incognitoCount = if (forDrive) 0 else visibleGroups.count { it.isIncognito }
        val normalizedMessagesByKey = buildNormalizedMessagesMap(messagesByGroup)
        val resolvedGroups = visibleGroups.map { group ->
            val rawMsgs = (
                messagesByGroup[group.whatsappTitle]
                    ?: messagesByGroup[group.displayName]
                    ?: messagesByGroup[group.name]
                    ?: normalizedMessagesByKey[NotificationParser.normalizeGroupKey(group.whatsappTitle)]
                    ?: normalizedMessagesByKey[NotificationParser.normalizeGroupKey(group.displayName)]
                ).orEmpty()
            val filteredRaw = applyGroupFilters(rawMsgs, group.filters)
            val groupMsgs = MessageDeduplicator.deduplicateStoredMessages(
                messages = filteredRaw.filterNot(::shouldExcludeMessage),
                zoneId = zoneId
            )
            val effectiveCount = if (messagesByGroup.isNotEmpty() || rawMsgs.isNotEmpty()) {
                countMessagesForLocalDate(groupMsgs, zoneId = zoneId, targetDate = targetDate)
            } else {
                group.todayMessageCount
            }
            val candidateLast = groupMsgs.lastOrNull()
                ?: group.lastMessage?.takeUnless { shouldExcludeMessage(it) || shouldFilterOutMessage(it, group.filters) }
            val recentTimestampsCsv = if (groupMsgs.isNotEmpty()) {
                groupMsgs
                    .asSequence()
                    .filter { it.timestamp >= recentCutoffMs && it.timestamp > 0L }
                    .map { it.timestamp }
                    .toList()
                    .takeLast(1000)
                    .joinToString(",")
            } else if (group.todayMessageCount <= 1) {
                candidateLast?.timestamp?.takeIf { it > 0L && it >= recentCutoffMs }?.toString().orEmpty()
            } else {
                ""
            }
            ResolvedIndexGroup(
                group = group,
                effectiveCount = effectiveCount,
                candidateLast = candidateLast,
                recentTimestampsCsv = recentTimestampsCsv
            )
        }.withIndex()
            .sortedWith(
                compareBy<IndexedValue<ResolvedIndexGroup>>(
                    { it.value.group.orderIndex },
                    { it.index }
                )
            )
            .map { it.value }
        val distinctIndexColors = if (resolvedGroups.isEmpty()) {
            emptyMap()
        } else {
            SenderColorPalette.assignDistinctAvatarColors(
                orderedGroupNames = resolvedGroups.map { it.group.displayName.ifBlank { it.group.name } },
                customHexByGroup = resolvedGroups.associate { res ->
                    val title = res.group.displayName.ifBlank { res.group.name }
                    title to (res.group.customAccentHex ?: res.group.resolvedAvatarHex)
                }
            )
        }
        val cardsHtml = if (resolvedGroups.isEmpty()) {
            """
            <div class="empty-state">
                <p>No tracked WhatsApp groups or contacts yet.</p>
                <p class="muted">Add a group or contact name inside WADriveSync to start logging.</p>
            </div>
            """.trimIndent()
        } else {
            resolvedGroups.joinToString("\n") { resolved ->
                val group = resolved.group
                val effectiveCount = resolved.effectiveCount
                val candidateLast = resolved.candidateLast
                val encodedFolder = encodePathSegment(group.folderName)
                val relativeMessagesHref = "$encodedFolder/${HtmlStorageWriter.MESSAGES_FILE_NAME}"
                val drivePathKey = "${group.folderName}/${HtmlStorageWriter.MESSAGES_FILE_NAME}"
                val drivePathAttr = escapeHtml(drivePathKey)
                val trimmedDriveLink = group.driveLink.trim().ifBlank {
                    resolveDriveHref(drivePathKey, driveUrlsByPath)
                }
                val (cardHref, targetAttrs) = if (forDrive) {
                    escapeHtml(trimmedDriveLink.ifBlank { "#" }) to """ target="_top" rel="noopener""""
                } else {
                    escapeHtml(relativeMessagesHref) to ""
                }

                val badgeHtml = if (effectiveCount > 0) {
                    """<span class="badge">$effectiveCount today</span>"""
                } else {
                    """<span class="badge" hidden></span>"""
                }
                val incognitoBadgeHtml = if (group.isIncognito) {
                    """<span class="incognito-badge">Incognito</span>"""
                } else {
                    ""
                }
                val incognitoAttr = if (group.isIncognito) """ data-incognito="true"""" else ""
                val lastDayIso = candidateLast?.let {
                    Instant.ofEpochMilli(it.timestamp).atZone(zoneId).toLocalDate().toString()
                }.orEmpty()
                val recentTsAttr = if (resolved.recentTimestampsCsv.isNotBlank()) {
                    """ data-recent-ts="${resolved.recentTimestampsCsv}""""
                } else {
                    ""
                }
                val displayTitle = group.displayName.ifBlank { group.name }
                val avatarColors = distinctIndexColors[displayTitle]
                    ?: SenderColorPalette.avatarColorsForGroup(displayTitle)
                val customGroupAccent = AppearanceConfig.normalizeCustomAccentHex(group.customAccentHex)
                val (avatarBgHex, avatarFgHex) = if (customGroupAccent != null) {
                    val rgb = customGroupAccent.substring(1).toInt(16)
                    val lum = (0.2126 * ((rgb shr 16) and 0xFF) + 0.7152 * ((rgb shr 8) and 0xFF) + 0.0722 * (rgb and 0xFF)) / 255.0
                    customGroupAccent to (if (lum > 0.58) "#0f172a" else "#ffffff")
                } else {
                    avatarColors.backgroundHex to avatarColors.foregroundHex
                }
                val initialText = escapeHtml(MediaSyncHelper.avatarInitialForTitle(displayTitle))
                val avatarHtml =
                    """<span class="group-avatar group-avatar-fallback" style="background-color: $avatarBgHex; color: $avatarFgHex; --avatar-hue: ${avatarColors.hue}" aria-hidden="true">$initialText</span>"""
                val previewHtml = candidateLast?.let { last ->
                    val timeStr = "${formatDayKey(last.timestamp, zoneId, themeColors.dateFormat)} ${formatTimeOnly(last.timestamp, zoneId, themeColors.timeFormat)}"
                    val previewBody = formatCardPreviewText(last)
                    val displaySender = NotificationParser.cleanSenderName(last.senderName)
                        .ifBlank { last.senderName.trim().ifBlank { "Member" } }
                    val senderHue = SenderColorPalette.hueForSender(displaySender)
                    """
                    <div class="preview" dir="auto"><span class="sender" style="--sender-hue: $senderHue">${escapeHtml(displaySender)}:</span> ${escapeHtml(previewBody)}</div>
                    <div class="meta-time">$timeStr</div>
                    """.trimIndent()
                } ?: """<div class="preview muted" dir="auto">No messages captured yet</div>"""

                """
                <a class="group-card" href="$cardHref"$targetAttrs data-drive-path="$drivePathAttr" data-group-folder="${escapeHtml(group.folderName)}" data-last-day="$lastDayIso"$recentTsAttr$incognitoAttr>
                    <div class="group-card-row">
                        $avatarHtml
                        <div class="group-card-content">
                            <div class="card-top">
                                <span class="group-title" dir="auto">${escapeHtml(displayTitle)}</span>
                                $incognitoBadgeHtml
                                $badgeHtml
                            </div>
                            $previewHtml
                        </div>
                    </div>
                </a>
                """.trimIndent()
            }
        }

        val htmlThemeAttr = when (themeColors.forcedThemeMode?.lowercase(Locale.US)) {
            "dark" -> """ data-theme-mode="dark""""
            "light" -> """ data-theme-mode="light""""
            else -> ""
        }

        val drivePreconnectHints = if (forDrive) {
            """
                <link rel="preconnect" href="https://lh3.googleusercontent.com" crossorigin>
                <link rel="dns-prefetch" href="https://drive.google.com">"""
        } else {
            ""
        }

        return """
            <!DOCTYPE html>
            <html lang="en"$htmlThemeAttr>
            <head>
                <meta charset="UTF-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0, viewport-fit=cover">$drivePreconnectHints
                <title>WADriveSync - Tracked Chats</title>
                <style>
                    :root {
                        color-scheme: light dark;
                        --bg: ${themeColors.lightBg};
                        --card: ${themeColors.lightCard};
                        --surface-subtle: ${themeColors.lightSurfaceSubtle};
                        --text: ${themeColors.lightText};
                        --muted: ${themeColors.lightMuted};
                        --accent: ${themeColors.lightAccent};
                        --accent-btn: ${themeColors.lightAccentBtn};
                        --accent-btn-text: ${themeColors.lightAccentBtnText};
                        --accent-soft: ${themeColors.lightAccentSoft};
                        --accent-border: ${themeColors.lightAccentBorder};
                        --badge-bg: ${themeColors.lightBadgeBg};
                        --badge-text: ${themeColors.lightBadgeText};
                        --border: ${themeColors.lightBorder};
                        --border-width: ${themeColors.borderWidthCss};
                        --radius-card: ${themeColors.cardRadiusCss};
                        --radius-inner: ${themeColors.innerRadiusCss};
                        --radius-pill: 999px;
                        --sender-sat: ${SenderColorPalette.LIGHT_SATURATION_PERCENT}%;
                        --sender-light: ${SenderColorPalette.LIGHT_LIGHTNESS_PERCENT}%;
                    }
                    html[data-theme-mode="light"] {
                        color-scheme: light;
                    }
                    @media (prefers-color-scheme: light) {
                        :root {
                            --sender-sat: ${SenderColorPalette.LIGHT_SATURATION_PERCENT}%;
                            --sender-light: ${SenderColorPalette.LIGHT_LIGHTNESS_PERCENT}%;
                        }
                    }
                    @media (prefers-color-scheme: dark) {
                        :root:not([data-theme-mode="light"]) {
                            --bg: ${themeColors.darkBg};
                            --card: ${themeColors.darkCard};
                            --surface-subtle: ${themeColors.darkSurfaceSubtle};
                            --text: ${themeColors.darkText};
                            --muted: ${themeColors.darkMuted};
                            --accent: ${themeColors.darkAccent};
                            --accent-btn: ${themeColors.darkAccentBtn};
                            --accent-btn-text: ${themeColors.darkAccentBtnText};
                            --accent-soft: ${themeColors.darkAccentSoft};
                            --accent-border: ${themeColors.darkAccentBorder};
                            --badge-bg: ${themeColors.darkBadgeBg};
                            --badge-text: ${themeColors.darkBadgeText};
                            --border: ${themeColors.darkBorder};
                            --sender-sat: ${SenderColorPalette.DARK_SATURATION_PERCENT}%;
                            --sender-light: ${SenderColorPalette.DARK_LIGHTNESS_PERCENT}%;
                        }
                    }
                    html[data-theme-mode="dark"] {
                        color-scheme: dark;
                        --bg: ${themeColors.darkBg};
                        --card: ${themeColors.darkCard};
                        --surface-subtle: ${themeColors.darkSurfaceSubtle};
                        --text: ${themeColors.darkText};
                        --muted: ${themeColors.darkMuted};
                        --accent: ${themeColors.darkAccent};
                        --accent-btn: ${themeColors.darkAccentBtn};
                        --accent-btn-text: ${themeColors.darkAccentBtnText};
                        --accent-soft: ${themeColors.darkAccentSoft};
                        --accent-border: ${themeColors.darkAccentBorder};
                        --badge-bg: ${themeColors.darkBadgeBg};
                        --badge-text: ${themeColors.darkBadgeText};
                        --border: ${themeColors.darkBorder};
                        --sender-sat: ${SenderColorPalette.DARK_SATURATION_PERCENT}%;
                        --sender-light: ${SenderColorPalette.DARK_LIGHTNESS_PERCENT}%;
                    }
                    *, *::before, *::after { box-sizing: border-box; }
                    html {
                        font-size: ${themeColors.rootFontSizePx};
                    }
                    html, body {
                        height: 100%;
                        margin: 0;
                        overflow: hidden;
                        overscroll-behavior: none;
                        -webkit-text-size-adjust: 100%;
                        text-size-adjust: 100%;
                        width: 100%;
                        max-width: 100%;
                        box-sizing: border-box;
                    }
                    body {
                        padding: 0;
                        font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Helvetica Neue", Arial, sans-serif, "Apple Color Emoji", "Segoe UI Emoji", "Noto Color Emoji";
                        font-size: 1rem;
                        background: var(--bg);
                        color: var(--text);
                        line-height: 1.45;
                    }
                    .container.index-shell {
                        width: 100%;
                        max-width: 100%;
                        height: 100%;
                        height: 100vh;
                        height: 100dvh;
                        max-height: 100dvh;
                        margin: 0 auto;
                        display: flex;
                        flex-direction: column;
                        overflow: hidden;
                        box-sizing: border-box;
                    }
                    .index-view-shell {
                        display: flex;
                        flex-direction: column;
                        flex: 1 1 auto;
                        min-height: 0;
                        overflow: hidden;
                        width: 100%;
                    }
                    @media (min-width: 820px) and (pointer: fine) {
                        .container.index-shell { max-width: 760px; }
                    }
                    @media (pointer: coarse) and (min-width: 700px) and (max-device-width: 500px) {
                        html { font-size: 34px !important; }
                        .container.index-shell { max-width: 100% !important; width: 100% !important; }
                        header.index-header { padding: 12px 22px !important; }
                        .group-list { padding: 16px 22px 28px 22px !important; }
                        .group-card, .message-card { padding: 20px 24px !important; border-radius: 18px !important; }
                    }
                    header.index-header {
                        flex: 0 0 auto;
                        position: relative;
                        z-index: 20;
                        background: var(--bg);
                        -webkit-transform: translateZ(0);
                        transform: translateZ(0);
                        -webkit-backface-visibility: hidden;
                        backface-visibility: hidden;
                        margin: 0;
                        padding: max(12px, env(safe-area-inset-top)) max(14px, env(safe-area-inset-right)) 12px max(14px, env(safe-area-inset-left));
                        border: none;
                        border: none;
                        touch-action: none;
                    }
                    html.in-app-webview header.index-header,
                    html.in-gas-frame header.index-header {
                        padding-top: 10px !important;
                        border: none;
                    }
                    h1 { margin: 0 0 2px 0; font-size: 1.2rem; font-weight: 700; color: var(--text); letter-spacing: -0.01em; }
                    .subtitle { margin: 0; font-size: 0.82rem; font-weight: 500; color: var(--muted); }
                    .group-list {
                        flex: 1 1 auto;
                        min-height: 0;
                        overflow-y: auto;
                        overflow-x: hidden;
                        -webkit-overflow-scrolling: touch;
                        overscroll-behavior-y: contain;
                        touch-action: pan-y;
                        display: flex;
                        flex-direction: column;
                        gap: ${themeColors.listGapCss};
                        padding: 14px max(14px, env(safe-area-inset-right)) max(28px, env(safe-area-inset-bottom)) max(14px, env(safe-area-inset-left));
                    }
                    .group-card {
                        display: block;
                        width: 100%;
                        text-decoration: none;
                        color: inherit;
                        background: var(--card);
                        border: none;
                        border-radius: var(--radius-card);
                        padding: ${themeColors.groupCardPaddingCss};
                        cursor: pointer;
                        transition: border-color 0.16s ease, background-color 0.16s ease, box-shadow 0.16s ease, transform 0.1s ease;
                    }
                    .group-card:hover { border-color: var(--accent-border); background: var(--surface-subtle); box-shadow: 0 2px 10px var(--accent-soft); }
                    .group-card:active { transform: scale(0.994); }
                    .group-card-row {
                        display: flex;
                        align-items: center;
                        gap: 12px;
                        width: 100%;
                        direction: ltr;
                    }
                    .group-avatar {
                        flex-shrink: 0;
                        width: 44px;
                        height: 44px;
                        border-radius: 50%;
                        overflow: hidden;
                        border: none;
                        box-shadow: none;
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        background-color: hsl(var(--avatar-hue, 214), 64%, 44%);
                        color: #FFFFFF;
                        font-weight: 700;
                        font-size: 1.06rem;
                        line-height: 1;
                        letter-spacing: 0.01em;
                        user-select: none;
                    }
                    .group-card-content {
                        flex: 1;
                        min-width: 0;
                    }
                    .card-top {
                        display: flex;
                        flex-wrap: nowrap;
                        direction: ltr;
                        justify-content: space-between;
                        align-items: center;
                        gap: 10px;
                        margin-bottom: 6px;
                        min-width: 0;
                    }
                    .group-title {
                        flex: 1 1 auto;
                        font-weight: 600;
                        font-size: 1.05rem;
                        unicode-bidi: plaintext;
                        text-align: start;
                        min-width: 0;
                        overflow: hidden;
                        text-overflow: ellipsis;
                        white-space: nowrap;
                    }
                    .badge {
                        flex-shrink: 0;
                        margin-left: auto;
                        white-space: nowrap;
                        background: var(--badge-bg);
                        color: var(--badge-text);
                        font-size: 0.78rem;
                        font-weight: 600;
                        padding: 3px 9px;
                        border-radius: 999px;
                    }
                    .badge[hidden] {
                        display: none !important;
                    }
                    .incognito-badge {
                        flex-shrink: 0;
                        white-space: nowrap;
                        background: var(--surface-subtle);
                        border: none;
                        color: var(--muted);
                        font-size: 0.72rem;
                        font-weight: 600;
                        padding: 2px 8px;
                        border-radius: 999px;
                    }
                    .preview {
                        font-size: 0.92rem;
                        color: var(--text);
                        min-width: 0;
                        overflow: hidden;
                        overflow-wrap: anywhere;
                        word-break: break-word;
                        text-overflow: ellipsis;
                        display: -webkit-box;
                        -webkit-line-clamp: 2;
                        -webkit-box-orient: vertical;
                        unicode-bidi: plaintext;
                    }
                    .sender { font-weight: 600; color: hsl(var(--sender-hue, 214), var(--sender-sat, ${SenderColorPalette.LIGHT_SATURATION_PERCENT}%), var(--sender-light, ${SenderColorPalette.LIGHT_LIGHTNESS_PERCENT}%)); font-size: 0.92rem; unicode-bidi: plaintext; }
                    .meta-time { margin-top: 6px; font-size: 0.78rem; color: var(--muted); }
                    .muted { color: var(--muted); }
                    .location-shared-card {
                        display: inline-flex;
                        align-items: center;
                        gap: 6px;
                        margin-top: 2px;
                        padding: 6px 12px;
                        border-radius: var(--radius-pill);
                        border: none;
                        background: var(--surface-subtle);
                        color: var(--accent);
                        font-size: 0.84rem;
                        font-weight: 600;
                        text-decoration: none;
                        cursor: pointer;
                        transition: border-color 0.16s ease, background 0.16s ease;
                    }
                    .location-shared-card:hover {
                        border-color: var(--accent);
                        background: var(--card);
                    }
                    .location-shared-action {
                        font-size: 0.78rem;
                        opacity: 0.85;
                    }
                    .location-shared-static {
                        color: var(--text);
                        font-weight: 500;
                        cursor: default;
                    }
                    .location-shared-static:hover {
                        background: var(--bg);
                    }
                    .empty-state {
                        background: var(--card);
                        border: none;
                        border-radius: 12px;
                        padding: 24px;
                        text-align: center;
                        color: var(--muted);
                    }
                    *, *::before, *::after { border: none !important; outline: none !important; }
                    .group-card { box-shadow: 0 1px 3px rgba(0, 0, 0, 0.06); }
                    header.index-header { box-shadow: 0 1px 4px rgba(0, 0, 0, 0.06); }
                </style>
            </head>
            <body>
                <div class="container index-shell">
                    <div id="index-view" class="index-view-shell" data-generated-day="$targetDate">
                        <header class="index-header">
                            <h1>${escapeHtml(themeColors.effectiveArchiveTitle)}</h1>
                            <p class="subtitle">${if (incognitoCount > 0) "Static HTML Archive &bull; Local &amp; Drive Viewer ($incognitoCount incognito)" else "Static HTML Archive &bull; Local &amp; Drive Viewer"}</p>
                        </header>
                        <main id="index-scroll" class="group-list">
                            $cardsHtml
                        </main>
                    </div>
                </div>
                <script type="text/javascript">
                    (function() {
                        if (window.WADriveBridge) {
                            document.documentElement.classList.add('in-app-webview');
                        }
                        try {
                            if (window.self !== window.top) {
                                document.documentElement.classList.add('in-gas-frame');
                            }
                        } catch (e) {
                            document.documentElement.classList.add('in-gas-frame');
                        }
                        ${buildLocalFileRewriteJs("                        ")}
                        ${buildTodayCountRefreshJs("                        ")}
                        ${buildScrollGuardJs("                        ")}
                        if (typeof window.__waRefreshTodayCounts === 'function') {
                            window.__waRefreshTodayCounts();
                        }
                        if (typeof window.__waInstallScrollGuard === 'function') {
                            window.__waInstallScrollGuard();
                        }
                        document.addEventListener('click', function(e) {
                            var link = e.target && e.target.closest ? e.target.closest('a.group-card') : null;
                            if (!link) return;
                            var drivePath = link.getAttribute('data-drive-path') || '';
                            if (drivePath && window.WADriveBridge && typeof window.WADriveBridge.openLocalGroup === 'function') {
                                if (window.WADriveBridge.openLocalGroup(drivePath)) {
                                    e.preventDefault();
                                }
                            }
                        }, true);
                    })();
                </script>
            </body>
            </html>
        """.trimIndent()
    }

    fun encodeRelativePath(relativePath: String): String {
        return sanitizeRelativePath(relativePath).split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { encodePathSegment(it) }
    }

    fun buildDriveSearchUrl(fileName: String): String {
        val trimmed = fileName.trim()
        if (trimmed.isBlank() ||
            trimmed.equals("messages", ignoreCase = true) ||
            trimmed.equals("messages.html", ignoreCase = true) ||
            trimmed.equals("index.html", ignoreCase = true)
        ) {
            return "#"
        }
        return "https://drive.google.com/drive/search?q=%22${encodePathSegment(trimmed)}%22"
    }

    private fun normalizeDriveLookupKey(rawPath: String): String {
        val cleaned = NotificationParser.cleanBiDi(rawPath).trim().trimStart('/', '.')
        val nfc = Normalizer.normalize(cleaned, Normalizer.Form.NFC)
        return nfc.replace('\\', '/').replace(Regex("/+"), "/")
    }

    private fun resolveDriveHref(drivePath: String, driveUrlsByPath: Map<String, String>): String {
        if (driveUrlsByPath.isEmpty()) return "#"
        val direct = driveUrlsByPath[drivePath]?.trim().orEmpty()
        if (direct.startsWith("https://drive.google.com/", ignoreCase = true)) {
            return direct
        }
        val normalizedTarget = normalizeDriveLookupKey(drivePath)
        val matched = driveUrlsByPath.entries.firstOrNull { (key, _) ->
            val normalizedKey = normalizeDriveLookupKey(key)
            normalizedKey == normalizedTarget || normalizedKey.equals(normalizedTarget, ignoreCase = true)
        }?.value?.trim().orEmpty()
        return if (matched.startsWith("https://drive.google.com/", ignoreCase = true)) {
            matched
        } else {
            "#"
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun buildNormalizedMessagesMap(
        messagesByGroup: Map<String, List<CapturedMessage>>
    ): Map<String, List<CapturedMessage>> {
        if (messagesByGroup.isEmpty()) return emptyMap()
        val map = LinkedHashMap<String, List<CapturedMessage>>(messagesByGroup.size)
        for ((k, v) in messagesByGroup) {
            val norm = NotificationParser.normalizeGroupKey(k)
            if (norm.isNotBlank() && norm !in map) {
                map[norm] = v
            }
        }
        return map
    }

    private fun renderAttachmentsHtml(
        attachments: List<MediaAttachment>,
        pathPrefix: String = "",
        forDrive: Boolean = false,
        groupFolderName: String = "",
        imageDataUriProvider: ((groupFolderName: String, attachment: MediaAttachment) -> String?)? = null,
        overlayPrefix: String = "m",
        closeTargetHash: String = "#_",
        mediaOverlaysOut: StringBuilder? = null,
        driveUrlsByPath: Map<String, String> = emptyMap(),
        inlineImageAttIndices: Set<Int>? = null,
        showMediaPreviews: Boolean = true,
        messageText: String = "",
        excludedAttachmentIndices: Set<Int> = emptySet()
    ): String {
        if (attachments.isEmpty()) return ""
        val cleanGroupFolder = groupFolderName.trim('/')
        val folderAttr = escapeHtml(cleanGroupFolder)
        val inlineImageEntries = mutableListOf<Pair<String, String>>()
        val otherBlocks = mutableListOf<String>()
        attachments.forEachIndexed { attIdx, att ->
            if (attIdx in excludedAttachmentIndices) return@forEachIndexed
            val rawFileName = att.fileName.trim().ifBlank { att.relativePath.substringAfterLast('/') }
            val safeName = escapeHtml(rawFileName)
            val defaultSubFolder = when (att.category) {
                MediaCategory.IMAGES -> "Images"
                MediaCategory.VIDEOS -> "Videos"
                MediaCategory.VOICEMAILS -> "Voicemails"
                MediaCategory.AUDIO -> "Audio"
                MediaCategory.DOCUMENTS -> "Documents"
                MediaCategory.STICKERS -> "Stickers"
            }
            val rawRelPath = sanitizeRelativePath(att.relativePath)
            val cleanRelPath = if (rawRelPath.contains('/')) {
                rawRelPath
            } else {
                "$defaultSubFolder/${rawRelPath.ifBlank { rawFileName }}"
            }
            val subFolder = cleanRelPath.substringBeforeLast('/', defaultSubFolder)
            val rawDriveFilePath = if (cleanGroupFolder.isNotEmpty()) {
                "$cleanGroupFolder/$cleanRelPath"
            } else {
                cleanRelPath
            }
            val rawDriveFolderPath = if (cleanGroupFolder.isNotEmpty()) {
                "$cleanGroupFolder/$subFolder"
            } else {
                subFolder
            }
            val storedDriveHref = sanitizeDriveFileId(att.driveFileId)
                ?.let { "https://drive.google.com/file/d/$it/view" }
            val openFileHref = if (forDrive) {
                escapeHtml(storedDriveHref ?: resolveDriveHref(rawDriveFilePath, driveUrlsByPath))
            } else {
                escapeHtml("$pathPrefix${encodeRelativePath(cleanRelPath)}")
            }
            val openFolderHref = if (forDrive) {
                escapeHtml(resolveDriveHref(rawDriveFolderPath, driveUrlsByPath))
            } else {
                val encodedSubFolder = encodeRelativePath(subFolder)
                val trailingSlash = if (encodedSubFolder.isNotEmpty()) "/" else ""
                escapeHtml("$pathPrefix$encodedSubFolder$trailingSlash")
            }
            val isImageFile = isImageAttachment(att, rawFileName, cleanRelPath)
            val isSticker = att.category == MediaCategory.STICKERS
            val allowBase64Embed = (isImageFile || isSticker) &&
                showMediaPreviews &&
                (inlineImageAttIndices == null || attIdx in inlineImageAttIndices)
            val renderInlineImage = isImageFile && showMediaPreviews
            val renderInlineSticker = isSticker && allowBase64Embed
            val mediaLinkTargetAttrs = if (forDrive) {
                """ target="_blank" rel="noopener noreferrer""""
            } else {
                ""
            }
            val isVoiceOrAudio = !isImageFile && isVoiceOrAudioAttachment(att, rawFileName, cleanRelPath)
            val effectiveKind = when {
                att.category == MediaCategory.VOICEMAILS ||
                    cleanRelPath.startsWith("Voicemails/", ignoreCase = true) ||
                    rawFileName.endsWith(".opus", ignoreCase = true) ||
                    rawFileName.endsWith(".ogg", ignoreCase = true) -> "voicemails"
                isVoiceOrAudio -> "audio"
                isImageFile -> "images"
                else -> att.category.name.lowercase()
            }
            val mediaKindAttr = """ data-media-kind="$effectiveKind""""
            val resolvedInlineUri = if (renderInlineImage || renderInlineSticker) {
                resolveInlineImageUri(
                    att = att,
                    cleanGroupFolder = cleanGroupFolder,
                    pathPrefix = pathPrefix,
                    forDrive = forDrive,
                    imageDataUriProvider = imageDataUriProvider,
                    allowBase64Embed = allowBase64Embed,
                    resolvedDriveHref = storedDriveHref ?: resolveDriveHref(rawDriveFilePath, driveUrlsByPath)
                )
            } else {
                null
            }
            if (renderInlineSticker && !resolvedInlineUri.isNullOrBlank()) {
                val folderAttribute = if (folderAttr.isNotEmpty()) {
                    """ data-group-folder="$folderAttr""""
                } else {
                    ""
                }
                val driveFileAttr = if (rawDriveFilePath.isNotEmpty()) {
                    """ data-drive-path="${escapeHtml(rawDriveFilePath)}""""
                } else {
                    ""
                }
                val localPathAttr = """ data-local-path="${escapeHtml(cleanRelPath)}""""
                otherBlocks.add(
                    """
                    <div class="media-item media-sticker-item">
                        <a class="media-thumb-link"$driveFileAttr$folderAttribute$localPathAttr$mediaKindAttr href="$openFileHref"$mediaLinkTargetAttrs>
                            <img class="media-thumb-img" src="${escapeHtml(resolvedInlineUri)}" alt="$safeName" loading="lazy" decoding="async"$localPathAttr>
                        </a>
                    </div>
                    """.trimIndent()
                )
            } else if (renderInlineImage) {
                val resolvedThumbUri = resolvedInlineUri
                val folderAttribute = if (folderAttr.isNotEmpty()) {
                    """ data-group-folder="$folderAttr""""
                } else {
                    ""
                }
                val driveFileAttr = if (rawDriveFilePath.isNotEmpty()) {
                    """ data-drive-path="${escapeHtml(rawDriveFilePath)}""""
                } else {
                    ""
                }
                val imgDriveAttr = if (forDrive &&
                    rawDriveFilePath.isNotEmpty() &&
                    resolvedThumbUri?.startsWith("data:") != true &&
                    resolvedThumbUri?.startsWith("https://") != true &&
                    resolvedThumbUri?.startsWith("http://") != true
                ) {
                    """ data-drive-path="${escapeHtml(rawDriveFilePath)}""""
                } else {
                    ""
                }
                val localPathAttr = """ data-local-path="${escapeHtml(cleanRelPath)}""""
                val singleHtml = if (!resolvedThumbUri.isNullOrBlank()) {
                    """
                    <div class="media-item">
                        <a class="media-thumb-link"$driveFileAttr$folderAttribute$localPathAttr$mediaKindAttr href="$openFileHref"$mediaLinkTargetAttrs>
                            <img class="media-thumb-img" src="${escapeHtml(resolvedThumbUri)}" alt="$safeName" loading="lazy" decoding="async"$imgDriveAttr$localPathAttr>
                        </a>
                    </div>
                    """.trimIndent()
                } else {
                    """
                    <div class="media-item">
                        <a class="media-thumb-link media-thumb-fallback"$driveFileAttr$folderAttribute$localPathAttr$mediaKindAttr href="$openFileHref"$mediaLinkTargetAttrs>Photo: $safeName</a>
                    </div>
                    """.trimIndent()
                }
                val slideInnerHtml = if (!resolvedThumbUri.isNullOrBlank()) {
                    """<a class="media-thumb-link"$driveFileAttr$folderAttribute$localPathAttr$mediaKindAttr href="$openFileHref"$mediaLinkTargetAttrs><img class="media-thumb-img" src="${escapeHtml(resolvedThumbUri)}" alt="$safeName" loading="lazy" decoding="async"$imgDriveAttr$localPathAttr></a>"""
                } else {
                    """<a class="media-thumb-link media-thumb-fallback"$driveFileAttr$folderAttribute$localPathAttr$mediaKindAttr href="$openFileHref"$mediaLinkTargetAttrs>Photo: $safeName</a>"""
                }
                inlineImageEntries.add(singleHtml to slideInnerHtml)
            } else if (isVoiceOrAudio) {
                val roleLabel = if (effectiveKind == "voicemails") "Voice message" else "Audio"
                otherBlocks.add(
                    renderVoicemailCardHtml(
                        roleLabel = roleLabel,
                        durationLabel = extractVoicemailDurationLabel(messageText),
                        seedKey = rawFileName,
                        escapedFileHref = openFileHref,
                        escapedLocalFilePath = escapeHtml(cleanRelPath),
                        escapedGroupFolder = folderAttr,
                        escapedDriveFilePath = escapeHtml(rawDriveFilePath),
                        mediaLinkTargetAttrs = mediaLinkTargetAttrs,
                        mediaKindAttr = mediaKindAttr
                    )
                )
            } else {
                val typeLabel = when (att.category) {
                    MediaCategory.IMAGES -> "Image"
                    MediaCategory.DOCUMENTS -> if (rawFileName.endsWith(".pdf", ignoreCase = true)) {
                        "PDF"
                    } else {
                        "Document"
                    }
                    MediaCategory.VIDEOS -> "Video"
                    MediaCategory.VOICEMAILS -> "Voicemail"
                    MediaCategory.AUDIO -> "Audio"
                    MediaCategory.STICKERS -> "Sticker"
                }
                otherBlocks.add(
                    renderDriveMediaCardHtml(
                        typeLabel = typeLabel,
                        escapedFileName = safeName,
                        escapedFileHref = openFileHref,
                        escapedFolderHref = openFolderHref,
                        escapedLocalFilePath = escapeHtml(cleanRelPath),
                        escapedLocalFolderPath = escapeHtml(subFolder),
                        escapedGroupFolder = folderAttr,
                        escapedDriveFilePath = escapeHtml(rawDriveFilePath),
                        escapedDriveFolderPath = escapeHtml(rawDriveFolderPath),
                        mediaLinkTargetAttrs = mediaLinkTargetAttrs,
                        mediaKindAttr = mediaKindAttr
                    )
                )
            }
        }
        val finalBlocks = mutableListOf<String>()
        if (inlineImageEntries.size >= 2) {
            val totalPhotos = inlineImageEntries.size
            val slidesHtml = inlineImageEntries.mapIndexed { idx, (_, linkHtml) ->
                val linkWithBadge = linkHtml.replace("</a>", """<span class="media-album-badge">${idx + 1}/$totalPhotos</span></a>""")
                """
                <div class="media-album-slide" data-album-index="$idx" data-album-total="$totalPhotos">
                    $linkWithBadge
                </div>
                """.trimIndent()
            }.joinToString("\n")
            finalBlocks.add(
                """
                <div class="media-album-wrap">
                    <div class="media-album-header">
                        <span class="media-album-count">$totalPhotos photos</span>
                        <span class="media-album-hint"><svg class="wa-ui-icon" viewBox="0 0 24 24" width="13" height="13" aria-hidden="true"><path d="M6.99 11L3 15l3.99 4v-3H14v-2H6.99v-3zM21 9l-3.99-4v3H10v2h7.01v3L21 9z" fill="currentColor"/></svg><span>Swipe</span></span>
                    </div>
                    <div class="media-album-strip" role="region" aria-label="$totalPhotos photos album" tabindex="0">
                        $slidesHtml
                    </div>
                </div>
                """.trimIndent()
            )
        } else if (inlineImageEntries.size == 1) {
            finalBlocks.add(inlineImageEntries.first().first)
        }
        finalBlocks.addAll(otherBlocks)
        val blocks = finalBlocks.joinToString("\n")
        if (blocks.isBlank()) return ""
        return "<div class=\"media-list\">\n$blocks\n</div>"
    }

    private fun renderDriveMediaCardHtml(
        typeLabel: String,
        escapedFileName: String,
        escapedFileHref: String,
        escapedFolderHref: String,
        escapedLocalFilePath: String,
        escapedLocalFolderPath: String,
        escapedGroupFolder: String = "",
        escapedDriveFilePath: String = "",
        escapedDriveFolderPath: String = "",
        mediaLinkTargetAttrs: String = "",
        mediaKindAttr: String = ""
    ): String {
        val folderAttribute = if (escapedGroupFolder.isNotEmpty()) {
            """ data-group-folder="$escapedGroupFolder""""
        } else {
            ""
        }
        val driveFileAttr = if (escapedDriveFilePath.isNotEmpty()) {
            """ data-drive-path="$escapedDriveFilePath""""
        } else {
            ""
        }
        val driveFolderAttr = if (escapedDriveFolderPath.isNotEmpty()) {
            """ data-drive-path="$escapedDriveFolderPath""""
        } else {
            ""
        }
        return """
            <div class="media-item">
                <div class="media-drive-card">
                    <span class="media-card-type">$typeLabel</span>
                    <span class="media-card-name" dir="auto">$escapedFileName</span>
                    <div class="media-card-actions">
                        <a class="media-btn" href="$escapedFileHref"$mediaLinkTargetAttrs data-local-path="$escapedLocalFilePath"$folderAttribute$driveFileAttr$mediaKindAttr>Open File</a>
                        <a class="media-folder-btn" href="$escapedFolderHref"$mediaLinkTargetAttrs data-local-path="$escapedLocalFolderPath"$folderAttribute$driveFolderAttr>File Location</a>
                    </div>
                </div>
            </div>
        """.trimIndent()
    }

    private fun isVoiceOrAudioAttachment(
        att: MediaAttachment,
        rawFileName: String,
        cleanRelPath: String
    ): Boolean {
        if (att.category == MediaCategory.VOICEMAILS || att.category == MediaCategory.AUDIO) {
            return true
        }
        val lowerName = rawFileName.lowercase(Locale.US)
        val lowerPath = cleanRelPath.lowercase(Locale.US)
        return lowerPath.startsWith("voicemails/") ||
            lowerPath.startsWith("audio/") ||
            lowerName.endsWith(".opus") ||
            lowerName.endsWith(".ogg") ||
            lowerName.endsWith(".m4a") ||
            lowerName.endsWith(".mp3") ||
            lowerName.endsWith(".aac") ||
            lowerName.endsWith(".wav")
    }

    private fun extractVoicemailDurationLabel(rawText: String): String {
        if (rawText.isBlank()) return ""
        val repaired = com.veltz_org.wadrivesync.service.NotificationParser.repairMojibake(rawText)
        return SHORT_DURATION_FIND_REGEX.find(repaired)?.groupValues?.get(1).orEmpty()
    }

    private fun buildVoicemailWaveformBarsHtml(seedKey: String): String {
        val baseHeights = intArrayOf(
            30, 48, 72, 92, 60, 38, 80, 96, 68, 42, 76, 88,
            52, 34, 66, 90, 74, 46, 58, 84, 62, 40, 54, 32
        )
        val shift = kotlin.math.abs(seedKey.hashCode()) % baseHeights.size
        return buildString {
            for (i in baseHeights.indices) {
                val h = baseHeights[(i + shift) % baseHeights.size]
                val cls = if (i < 9) "wa-voice-bar played" else "wa-voice-bar"
                append("""<span class="$cls" style="height:$h%"></span>""")
            }
        }
    }

    private fun renderVoicemailCardHtml(
        roleLabel: String,
        durationLabel: String,
        seedKey: String,
        escapedFileHref: String,
        escapedLocalFilePath: String,
        escapedGroupFolder: String = "",
        escapedDriveFilePath: String = "",
        mediaLinkTargetAttrs: String = "",
        mediaKindAttr: String = ""
    ): String {
        val folderAttribute = if (escapedGroupFolder.isNotEmpty()) {
            """ data-group-folder="$escapedGroupFolder""""
        } else {
            ""
        }
        val driveFileAttr = if (escapedDriveFilePath.isNotEmpty()) {
            """ data-drive-path="$escapedDriveFilePath""""
        } else {
            ""
        }
        val escapedRole = escapeHtml(roleLabel)
        val badgeText = if (durationLabel.isNotBlank()) {
            "${escapeHtml(durationLabel)} &bull; $escapedRole"
        } else {
            escapedRole
        }
        val playSvg = """<svg viewBox="0 0 24 24" width="16" height="16" aria-hidden="true"><path d="M8 5v14l11-7z" fill="currentColor"/></svg>"""
        val waveBarsHtml = buildVoicemailWaveformBarsHtml(seedKey)
        return """
            <div class="media-item">
                <div class="wa-voice-card">
                    <div class="wa-voice-main" dir="ltr">
                        <a class="media-btn wa-voice-play-btn" href="$escapedFileHref"$mediaLinkTargetAttrs data-local-path="$escapedLocalFilePath"$folderAttribute$driveFileAttr$mediaKindAttr data-media-title="$escapedRole" aria-label="Play $escapedRole"><span class="wa-voice-play-icon" aria-hidden="true">$playSvg</span></a>
                        <div class="wa-voice-track">
                            <div class="wa-voice-wave" aria-hidden="true">$waveBarsHtml</div>
                            <div class="wa-voice-meta">
                                <span class="wa-voice-badge">$badgeText</span>
                            </div>
                        </div>
                    </div>
                </div>
            </div>
        """.trimIndent()
    }

    private fun renderPollCardHtml(poll: PollData): String {
        val maxOptionVotes = poll.options.maxOfOrNull { it.votes }?.coerceAtLeast(0) ?: 0
        val checkSvg = """<svg viewBox="0 0 24 24" width="14" height="14" aria-hidden="true"><path d="M9 16.17L4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z" fill="currentColor"/></svg>"""
        val optionsHtml = if (poll.options.isEmpty()) {
            """<div class="wa-poll-empty">Waiting for vote options...</div>"""
        } else {
            poll.options.joinToString("\n") { opt ->
                val pct = if (maxOptionVotes > 0) {
                    kotlin.math.round((opt.votes.coerceAtLeast(0) * 100.0) / maxOptionVotes).toInt().coerceIn(0, 100)
                } else {
                    0
                }
                val optClass = if (opt.isSelected) "wa-poll-option selected" else "wa-poll-option"
                val indicatorHtml = if (opt.isSelected) {
                    """<span class="wa-poll-check" aria-label="Selected">$checkSvg</span>"""
                } else {
                    """<span class="wa-poll-radio" aria-hidden="true"></span>"""
                }
                val votesLabel = if (opt.votes == 1) "1 vote" else "${opt.votes} votes"
                """
                <div class="$optClass">
                    <div class="wa-poll-option-row">
                        <span class="wa-poll-opt-label" dir="auto">$indicatorHtml<span class="wa-poll-opt-text">${escapeHtml(opt.label)}</span></span>
                        <span class="wa-poll-opt-votes">$votesLabel</span>
                    </div>
                    <div class="wa-poll-bar-bg">
                        <div class="wa-poll-bar-fill" style="width:${pct}%"></div>
                    </div>
                </div>
                """.trimIndent()
            }
        }
        val totalLabel = when (poll.totalVotes) {
            0 -> "No votes yet"
            1 -> "1 vote total"
            else -> "${poll.totalVotes} votes total"
        }
        return """
            <div class="wa-poll-card">
                <div class="wa-poll-header">
                    <span class="wa-poll-pill">Poll</span>
                    <span class="wa-poll-total">$totalLabel</span>
                </div>
                <div class="wa-poll-question" dir="auto">${escapeHtml(poll.question)}</div>
                <div class="wa-poll-subtitle">${escapeHtml(poll.subtitle)}</div>
                <div class="wa-poll-options">
                    $optionsHtml
                </div>
            </div>
        """.trimIndent()
    }

    private val LEADING_CAMERA_EMOJI_REGEX = Regex(
        "^(?:📷|📸|🖼|&#128247;|&#x1f4f7;|ð·|ðŸ“·)[\\uFE0E\\uFE0F\\u200E\\u200F\\s]*",
        RegexOption.IGNORE_CASE
    )
    private val LEADING_VIDEO_EMOJI_REGEX = Regex(
        "^(?:🎥|📹|&#127909;|&#x1f3a5;|&#128249;|&#x1f4f9;|ð¥)[\\uFE0E\\uFE0F\\u200E\\u200F\\s]*",
        RegexOption.IGNORE_CASE
    )
    private val LEADING_AUDIO_EMOJI_REGEX = Regex(
        "^(?:🎤|🎙|🎵|&#127908;|&#x1f3a4;|&#127925;|&#x1f3b5;|ð¤|ðµ)[\\uFE0E\\uFE0F\\u200E\\u200F\\s]*",
        RegexOption.IGNORE_CASE
    )
    private val LEADING_DOC_EMOJI_REGEX = Regex(
        "^(?:📄|📎|📑|📁|&#128196;|&#x1f4c4;|&#128206;|&#x1f4ce;)[\\uFE0E\\uFE0F\\u200E\\u200F\\s]*",
        RegexOption.IGNORE_CASE
    )

    private fun stripLeadingPrefixLoop(text: String, regex: Regex): String {
        var current = text.trimStart()
        while (current.isNotEmpty()) {
            val next = current.replace(regex, "").trimStart()
            if (next == current) break
            current = next
        }
        return if (NotificationParser.isStandalonePhoneNumberGhost(current)) "" else current
    }

    fun stripLeadingMediaEmojiWhenAttached(
        rawText: String,
        attachments: List<MediaAttachment>
    ): String {
        val cleaned = NotificationParser.cleanBiDi(rawText)
        if (attachments.isEmpty()) return cleaned
        val categories = attachments.map { it.category }.toSet()
        var current = cleaned.trimStart()
        while (current.isNotEmpty()) {
            var next = current
            if (MediaCategory.IMAGES in categories) {
                next = stripLeadingPrefixLoop(next, LEADING_CAMERA_EMOJI_REGEX)
            }
            if (MediaCategory.VIDEOS in categories) {
                next = stripLeadingPrefixLoop(next, LEADING_VIDEO_EMOJI_REGEX)
            }
            if (MediaCategory.VOICEMAILS in categories || MediaCategory.AUDIO in categories) {
                next = stripLeadingPrefixLoop(next, LEADING_AUDIO_EMOJI_REGEX)
            }
            if (MediaCategory.DOCUMENTS in categories) {
                next = stripLeadingPrefixLoop(next, LEADING_DOC_EMOJI_REGEX)
            }
            if (next == current) break
            current = next
        }
        return if (NotificationParser.isStandalonePhoneNumberGhost(current)) "" else current
    }

    fun stripLeadingCameraEmojiWhenImageAttached(
        rawText: String,
        attachments: List<MediaAttachment>
    ): String {
        val cleaned = NotificationParser.cleanBiDi(rawText)
        if (attachments.none { it.category == MediaCategory.IMAGES }) {
            return cleaned
        }
        return stripLeadingPrefixLoop(cleaned, LEADING_CAMERA_EMOJI_REGEX)
    }

    private val LEADING_PIN_EMOJI_REGEX = Regex(
        "^(?:📍|📌|&#128205;|&#x1f4cd;|&#128204;|&#x1f4cc;|ðŸ“|ðŸ“Œ)[\\uFE0E\\uFE0F\\u200E\\u200F\\s]*",
        RegexOption.IGNORE_CASE
    )

    fun stripLeadingPinEmojiWhenLocationAttached(
        rawText: String,
        mapsUrls: List<String>
    ): String {
        val cleaned = NotificationParser.cleanBiDi(rawText)
        if (mapsUrls.isEmpty()) {
            return cleaned
        }
        var current = cleaned.trimStart()
        while (current.isNotEmpty()) {
            val next = current.replace(LEADING_PIN_EMOJI_REGEX, "").trimStart()
            if (next == current) break
            current = next
        }
        return if (NotificationParser.isStandalonePhoneNumberGhost(current)) "" else current
    }

    fun isRedundantLocationPlaceholderText(rawText: String): Boolean {
        return isNonAddressLocationUiNoise(rawText)
    }

    private fun normalizeLocationComparisonTokens(raw: String): String {
        return NotificationParser.cleanBiDi(NotificationParser.repairMojibake(raw))
            .replace(LOCATION_COMPARE_GLYPH_REGEX, " ")
            .replace(LOCATION_COMPARE_PREFIX_REGEX, " ")
            .replace(LOCATION_COMPARE_PUNCT_REGEX, " ")
            .replace(WHITESPACE_RUN_REGEX, " ")
            .trim()
            .lowercase(Locale.ROOT)
    }

    internal fun filterNonRedundantLocationUserText(
        rawBodyText: String,
        locationQueries: List<String>
    ): String {
        val cleaned = NotificationParser.cleanBiDi(NotificationParser.repairMojibake(rawBodyText)).trim()
        if (cleaned.isBlank() || isNonAddressLocationUiNoise(cleaned)) return ""

        val queryCompareNorms = LinkedHashSet<String>()
        val combinedTokens = LinkedHashSet<String>()
        for (q in locationQueries) {
            val cleanQ = stripTrailingLocationAttributionDomain(q)
            val fullNorm = normalizeLocationComparisonTokens(cleanQ)
            if (fullNorm.isNotBlank()) {
                queryCompareNorms.add(fullNorm)
                combinedTokens.addAll(fullNorm.split(' ').filter { it.isNotBlank() })
            }
            for (part in cleanQ.split('·', '•', ',', '\n')) {
                val pNorm = normalizeLocationComparisonTokens(part)
                if (pNorm.isNotBlank()) queryCompareNorms.add(pNorm)
            }
        }
        val combinedQueryNorm = queryCompareNorms.joinToString(" ")

        fun stripLocationOnlyTokens(rawLine: String): String {
            var working = stripTrailingLocationAttributionDomain(rawLine)
            for (seg in splitTextWithLinks(working)) {
                if (seg is LinkTextSegment.Url &&
                    (isGoogleMapsUrl(seg.url) || isLocationAttributionDomainToken(seg.url))
                ) {
                    working = working.replace(seg.url, " ")
                }
            }
            working = working
                .replace(GEO_URI_REGEX, " ")
                .replace(COORDS_REGEX, " ")
                .replace(LEADING_PIN_EMOJI_REGEX, " ")
                .replace(PIN_GLYPH_ONLY_REGEX, " ")
                .replace(LOCATION_PREFIX_FLEX_REGEX, " ")
                .replace(WHITESPACE_RUN_REGEX, " ")
                .trim(' ', '·', '•', ',', '-', '–', ':')
                .trim()
            return working
        }

        val keptLines = mutableListOf<String>()
        for (line in cleaned.lines()) {
            val trimmedLine = line.trim()
            if (trimmedLine.isBlank() || isNonAddressLocationUiNoise(trimmedLine)) continue
            val remainder = stripLocationOnlyTokens(trimmedLine)
            if (remainder.isBlank() || isNonAddressLocationUiNoise(remainder)) continue
            val lineNorm = normalizeLocationComparisonTokens(remainder)
            if (lineNorm.isBlank()) continue
            val lineWords = lineNorm.split(' ').filter { it.isNotBlank() }
            val matchesExtractedLocation = lineNorm in queryCompareNorms ||
                (queryCompareNorms.any { q ->
                    q.length >= 2 && (q.contains(lineNorm) || (lineNorm.contains(q) && lineWords.size <= q.split(' ').size + 2))
                }) ||
                (combinedTokens.isNotEmpty() && lineWords.isNotEmpty() && lineWords.all { it in combinedTokens })
            if (!matchesExtractedLocation) {
                keptLines.add(trimmedLine)
            }
        }
        val joined = keptLines.joinToString("\n").trim()
        if (joined.isBlank()) return ""
        val joinedNorm = normalizeLocationComparisonTokens(joined)
        if (joinedNorm.isNotBlank() &&
            (joinedNorm == combinedQueryNorm || queryCompareNorms.any { it.contains(joinedNorm) })
        ) {
            return ""
        }
        return joined
    }

    fun isGenericWhatsAppLocationCardText(rawText: String): Boolean {
        val repaired = com.veltz_org.wadrivesync.service.NotificationParser.repairMojibake(rawText)
        val trimmed = repaired
            .replace(BIDI_AND_BOM_REGEX, "")
            .trim()
        if (trimmed.isBlank() || isForwardActionUiLabel(trimmed)) return false
        val hasPinOrExplicitLabel = LOCATION_GENERIC_CARD_PREFIX_REGEX.containsMatchIn(trimmed)
        return hasPinOrExplicitLabel && isNonAddressLocationUiNoise(trimmed)
    }

    internal fun buildTodayCountRefreshJs(indent: String): String {
        val js = """
            function formatLocalIsoDate(d) {
                var y = d.getFullYear();
                var m = d.getMonth() + 1;
                var day = d.getDate();
                return y + '-' + (m < 10 ? '0' + m : String(m)) + '-' + (day < 10 ? '0' + day : String(day));
            }
            function applyTodayBadgeCount(el, count) {
                if (!el) return;
                if (count > 0) {
                    el.textContent = count + ' today';
                    el.hidden = false;
                } else {
                    el.textContent = '';
                    el.hidden = true;
                }
            }
            window.__waRefreshTodayCounts = function() {
                var todayIso = formatLocalIsoDate(new Date());
                var mainScroll = document.getElementById('messages-scroll');
                if (mainScroll) {
                    var countBadge = document.querySelector('.sticky-header .msg-count');
                    if (countBadge) {
                        var cards = mainScroll.querySelectorAll('article.message-card');
                        var todayCount = 0;
                        for (var i = 0; i < cards.length; i++) {
                            var rawTs = cards[i].getAttribute('data-msg-ts');
                            var parsedTs = rawTs ? Number(rawTs) : NaN;
                            if (isFinite(parsedTs) && parsedTs > 0) {
                                if (formatLocalIsoDate(new Date(parsedTs)) === todayIso) {
                                    todayCount++;
                                }
                            } else if ((cards[i].getAttribute('data-day-iso') || '') === todayIso) {
                                todayCount++;
                            }
                        }
                        applyTodayBadgeCount(countBadge, todayCount);
                    }
                }
                var indexView = document.getElementById('index-view');
                if (indexView) {
                    var genDay = (indexView.getAttribute('data-generated-day') || '').trim();
                    var groupCards = indexView.querySelectorAll('a.group-card');
                    for (var j = 0; j < groupCards.length; j++) {
                        var card = groupCards[j];
                        var badge = card.querySelector('.badge');
                        if (!badge) continue;
                        var recentCsv = (card.getAttribute('data-recent-ts') || '').trim();
                        if (recentCsv) {
                            var parts = recentCsv.split(',');
                            var liveCount = 0;
                            for (var k = 0; k < parts.length; k++) {
                                var ts = Number(parts[k]);
                                if (isFinite(ts) && ts > 0 && formatLocalIsoDate(new Date(ts)) === todayIso) {
                                    liveCount++;
                                }
                            }
                            applyTodayBadgeCount(badge, liveCount);
                        } else {
                            var lastDay = (card.getAttribute('data-last-day') || '').trim();
                            if (genDay && genDay !== todayIso && lastDay !== todayIso) {
                                applyTodayBadgeCount(badge, 0);
                            } else {
                                var parsedExisting = parseInt((badge.textContent || '').trim(), 10);
                                applyTodayBadgeCount(badge, isFinite(parsedExisting) && parsedExisting > 0 ? parsedExisting : 0);
                            }
                        }
                    }
                }
            };
            if (!window.__waTodayVisBound) {
                window.__waTodayVisBound = true;
                document.addEventListener('visibilitychange', function() {
                    if (!document.hidden && typeof window.__waRefreshTodayCounts === 'function') {
                        window.__waRefreshTodayCounts();
                    }
                });
            }
        """.trimIndent()
        return js.lines().joinToString("\n") { if (it.isEmpty()) it else "$indent$it" }
    }

    internal fun buildScrollGuardJs(indent: String): String {
        val js = """
            window.__waRestoreScrollTop = function(y) {
                var sc = document.getElementById('messages-scroll') || document.getElementById('index-scroll');
                if (sc && typeof y === 'number' && y >= 0) {
                    sc.scrollTop = y;
                }
            };
            window.__waInstallScrollGuard = function() {
                if (window.__waScrollGuardInstalled) return;
                window.__waScrollGuardInstalled = true;
                var startY = 0;
                var startX = 0;
                function findActiveScroller(target) {
                    var el = target && target.nodeType === 1 ? target : (target ? target.parentElement : null);
                    if (el && typeof el.closest === 'function') {
                        var lbStage = el.closest('#media-lightbox .media-lightbox-stage');
                        if (lbStage) return lbStage;
                        var msgSc = el.closest('#messages-scroll');
                        if (msgSc) return msgSc;
                        var idxSc = el.closest('#index-scroll');
                        if (idxSc) return idxSc;
                    }
                    return null;
                }
                function isFixedChromeTarget(target) {
                    var el = target && target.nodeType === 1 ? target : (target ? target.parentElement : null);
                    if (!el || typeof el.closest !== 'function') return false;
                    if (el.closest('input, textarea, select')) return false;
                    return !!(el.closest('.top-chrome') || el.closest('header.index-header'));
                }
                document.addEventListener('touchstart', function(e) {
                    if (!e.touches || e.touches.length !== 1) return;
                    startY = e.touches[0].clientY;
                    startX = e.touches[0].clientX;
                }, { passive: true });
                document.addEventListener('touchmove', function(e) {
                    if (!e.touches || e.touches.length !== 1) return;
                    var curY = e.touches[0].clientY;
                    var curX = e.touches[0].clientX;
                    var dy = curY - startY;
                    var dx = curX - startX;
                    if (Math.abs(dx) > Math.abs(dy)) {
                        var hEl = e.target && e.target.nodeType === 1 ? e.target : (e.target ? e.target.parentElement : null);
                        var albumStrip = hEl && typeof hEl.closest === 'function' ? hEl.closest('.media-album-strip') : null;
                        if (albumStrip) {
                            var noHOverflow = albumStrip.scrollWidth <= albumStrip.clientWidth + 1;
                            var atLeft = albumStrip.scrollLeft <= 0;
                            var atRight = albumStrip.scrollLeft + albumStrip.clientWidth >= albumStrip.scrollWidth - 1;
                            if (noHOverflow || (dx > 0 && atLeft) || (dx < 0 && atRight)) {
                                if (e.cancelable) e.preventDefault();
                            }
                        }
                        return;
                    }
                    if (isFixedChromeTarget(e.target)) {
                        var tapEl = e.target && e.target.nodeType === 1 ? e.target : (e.target ? e.target.parentElement : null);
                        var isInteractiveTap = !!(tapEl && typeof tapEl.closest === 'function' && tapEl.closest('a, button'));
                        if (isInteractiveTap && Math.abs(dy) < 6 && Math.abs(dx) < 6) {
                            return;
                        }
                        if (e.cancelable) e.preventDefault();
                        return;
                    }
                    var scroller = findActiveScroller(e.target);
                    if (!scroller) {
                        if (e.cancelable) e.preventDefault();
                        return;
                    }
                    var noOverflow = scroller.scrollHeight <= scroller.clientHeight + 1;
                    var atTop = scroller.scrollTop <= 0;
                    var atBottom = scroller.scrollTop + scroller.clientHeight >= scroller.scrollHeight - 1;
                    if (noOverflow || (dy > 0 && atTop) || (dy < 0 && atBottom)) {
                        if (e.cancelable) e.preventDefault();
                    }
                }, { passive: false });
            };
        """.trimIndent()
        return js.lines().joinToString("\n") { if (it.isEmpty()) it else "$indent$it" }
    }

    internal fun buildMessagesInteractiveJs(indent: String): String {
        val js = """
            var activeMediaFilter = 'all';
            function updateSearchToggleIndicator() {
                var toggleBtn = document.getElementById('wa-search-toggle');
                var searchInput = document.getElementById('wa-search-input');
                var query = searchInput ? (searchInput.value || '').trim() : '';
                var hasFilter = activeMediaFilter !== 'all' || query.length > 0;
                if (toggleBtn) {
                    toggleBtn.classList.toggle('has-filter', hasFilter);
                }
            }
            function setSearchDrawerOpen(open, focusInput) {
                var drawer = document.getElementById('wa-filter-bar');
                var toggleBtn = document.getElementById('wa-search-toggle');
                var searchInput = document.getElementById('wa-search-input');
                if (!drawer) return;
                if (!open && searchInput && document.activeElement === searchInput) {
                    try { searchInput.blur(); } catch (e) {}
                }
                drawer.hidden = !open;
                if (toggleBtn) {
                    toggleBtn.setAttribute('aria-expanded', open ? 'true' : 'false');
                    toggleBtn.classList.toggle('is-active', open);
                }
                if (!open) {
                    try {
                        if (window.scrollY !== 0 || window.scrollX !== 0) window.scrollTo(0, 0);
                        document.documentElement.scrollTop = 0;
                        document.body.scrollTop = 0;
                    } catch (e) {}
                }
                if (open && focusInput && searchInput) {
                    setTimeout(function() {
                        try { searchInput.focus(); } catch (e) {}
                    }, 30);
                }
            }
            function applyMessageFilters() {
                var mainEl = document.getElementById('messages-scroll') || document.querySelector('main.messages');
                if (!mainEl) return;
                var searchInput = document.getElementById('wa-search-input');
                var clearBtn = document.getElementById('wa-search-clear');
                var countEl = document.getElementById('wa-filter-count');
                var emptyEl = document.getElementById('wa-filter-empty');
                var query = searchInput ? (searchInput.value || '').trim().toLowerCase() : '';
                if (clearBtn) {
                    clearBtn.hidden = query.length === 0;
                }
                updateSearchToggleIndicator();
                var isFiltering = activeMediaFilter !== 'all' || query.length > 0;
                var children = mainEl.children;
                var currentDivider = null;
                var visibleInDay = 0;
                var totalCards = 0;
                var totalVisible = 0;
                for (var i = 0; i < children.length; i++) {
                    var node = children[i];
                    if (!node || !node.classList) continue;
                    if (node.classList.contains('date-divider')) {
                        if (currentDivider) {
                            currentDivider.style.display = visibleInDay > 0 ? '' : 'none';
                        }
                        currentDivider = node;
                        visibleInDay = 0;
                    } else if (node.classList.contains('message-card')) {
                        totalCards++;
                        var matchesCat = true;
                        if (activeMediaFilter !== 'all') {
                            var cats = (' ' + (node.getAttribute('data-msg-cats') || '') + ' ');
                            matchesCat = cats.indexOf(' ' + activeMediaFilter + ' ') !== -1;
                        }
                        var matchesQuery = true;
                        if (query.length > 0) {
                            var cardText = (node.textContent || node.innerText || '').toLowerCase();
                            matchesQuery = cardText.indexOf(query) !== -1;
                        }
                        var showCard = matchesCat && matchesQuery;
                        node.style.display = showCard ? '' : 'none';
                        if (showCard) {
                            visibleInDay++;
                            totalVisible++;
                        }
                    }
                }
                if (currentDivider) {
                    currentDivider.style.display = visibleInDay > 0 ? '' : 'none';
                }
                if (countEl) {
                    if (isFiltering) {
                        countEl.textContent = totalVisible + (totalVisible === 1 ? ' match' : ' matches');
                        countEl.hidden = false;
                    } else {
                        countEl.textContent = '';
                        countEl.hidden = true;
                    }
                }
                if (emptyEl) {
                    emptyEl.hidden = !(totalCards > 0 && totalVisible === 0);
                }
            }
            function resetMessageFilters() {
                activeMediaFilter = 'all';
                var searchInput = document.getElementById('wa-search-input');
                if (searchInput) searchInput.value = '';
                var chips = document.querySelectorAll('#wa-filter-bar .filter-chip');
                for (var i = 0; i < chips.length; i++) {
                    var isAll = chips[i].getAttribute('data-filter') === 'all';
                    chips[i].classList.toggle('is-active', isAll);
                    chips[i].setAttribute('aria-pressed', isAll ? 'true' : 'false');
                }
                applyMessageFilters();
            }
            function closestEl(node, selector) {
                if (!node) return null;
                var el = node.nodeType === 1 ? node : node.parentElement;
                return (el && typeof el.closest === 'function') ? el.closest(selector) : null;
            }
            function showWaToast(text) {
                if (!text) return;
                var toast = document.getElementById('wa-jump-toast');
                if (!toast) {
                    toast = document.createElement('div');
                    toast.id = 'wa-jump-toast';
                    toast.className = 'wa-jump-toast';
                    toast.setAttribute('role', 'status');
                    toast.setAttribute('aria-live', 'polite');
                    document.body.appendChild(toast);
                }
                toast.textContent = text;
                toast.classList.add('is-visible');
                if (toast._waTimer) clearTimeout(toast._waTimer);
                toast._waTimer = setTimeout(function() {
                    toast.classList.remove('is-visible');
                }, 2800);
            }
            function jumpToMessageById(targetId) {
                if (!targetId) return;
                var targetEl = document.getElementById(targetId);
                if (!targetEl) {
                    showWaToast('Original message was sent before this archive started.');
                    return;
                }
                var layoutChanged = false;
                if (targetEl.style.display === 'none') {
                    resetMessageFilters();
                    layoutChanged = true;
                }
                var drawer = document.getElementById('wa-filter-bar');
                if (drawer && !drawer.hidden) {
                    setSearchDrawerOpen(false, false);
                    layoutChanged = true;
                }
                function runScrollAndHighlight() {
                    var scroller = document.getElementById('messages-scroll');
                    if (scroller && scroller.scrollHeight > scroller.clientHeight + 4) {
                        var scrollerRect = scroller.getBoundingClientRect();
                        var targetRect = targetEl.getBoundingClientRect();
                        var maxScroll = Math.max(0, scroller.scrollHeight - scroller.clientHeight);
                        var desiredTop = scroller.scrollTop + (targetRect.top - scrollerRect.top) - Math.max(24, (scroller.clientHeight - targetEl.offsetHeight) / 2);
                        var nextTop = Math.max(0, Math.min(maxScroll, Math.round(desiredTop)));
                        var startTop = scroller.scrollTop;
                        if (typeof scroller.scrollTo === 'function') {
                            try {
                                scroller.scrollTo({ top: nextTop, behavior: 'smooth' });
                            } catch (_err) {
                                scroller.scrollTop = nextTop;
                            }
                        } else {
                            scroller.scrollTop = nextTop;
                        }
                        if (scroller._waJumpFallbackTimer) {
                            clearTimeout(scroller._waJumpFallbackTimer);
                        }
                        scroller._waJumpFallbackTimer = setTimeout(function() {
                            var curTop = scroller.scrollTop;
                            if (Math.abs(curTop - nextTop) > 48 && Math.abs(curTop - startTop) < 8) {
                                scroller.scrollTop = nextTop;
                            }
                        }, 220);
                    } else if (typeof targetEl.scrollIntoView === 'function') {
                        try {
                            targetEl.scrollIntoView({ behavior: 'smooth', block: 'center' });
                        } catch (_err) {
                            targetEl.scrollIntoView(true);
                        }
                    }
                    targetEl.classList.remove('msg-jump-highlight');
                    void targetEl.offsetWidth;
                    targetEl.classList.add('msg-jump-highlight');
                    if (targetEl._waJumpTimer) {
                        clearTimeout(targetEl._waJumpTimer);
                    }
                    targetEl._waJumpTimer = setTimeout(function() {
                        targetEl.classList.remove('msg-jump-highlight');
                    }, 2400);
                }
                if (layoutChanged && typeof requestAnimationFrame === 'function') {
                    requestAnimationFrame(runScrollAndHighlight);
                } else {
                    runScrollAndHighlight();
                }
            }
            function toggleInlineVoicePlayback(voiceCard, mediaLink) {
                if (!voiceCard || !mediaLink) return false;
                if (!isLocalMode && !window.WADriveBridge) return false;
                var localPath = mediaLink.getAttribute('data-local-path') || '';
                var audioSrc = encodeLocalPathSegments(localPath, false);
                if (!audioSrc) return false;
                var iconEl = voiceCard.querySelector('.wa-voice-play-icon');
                var bars = voiceCard.querySelectorAll('.wa-voice-bar');
                function setBarProgress(ratio) {
                    if (!bars || !bars.length) return;
                    var activeCount = Math.max(1, Math.min(bars.length, Math.round(ratio * bars.length)));
                    for (var b = 0; b < bars.length; b++) {
                        bars[b].classList.toggle('played', b < activeCount);
                    }
                }
                if (voiceCard._waAudio) {
                    var existing = voiceCard._waAudio;
                    if (!existing.paused) {
                        existing.pause();
                        return true;
                    }
                    if (window.__waActiveVoiceAudio && window.__waActiveVoiceAudio !== existing) {
                        try { window.__waActiveVoiceAudio.pause(); } catch (_e) {}
                    }
                    window.__waActiveVoiceAudio = existing;
                    var p = existing.play();
                    if (p && typeof p.catch === 'function') {
                        p.catch(function() {});
                    }
                    return true;
                }
                try {
                    var audio = document.createElement('audio');
                    audio.preload = 'metadata';
                    audio.src = audioSrc;
                    voiceCard._waAudio = audio;
                    var playSvgHtml = '<svg viewBox="0 0 24 24" width="16" height="16" aria-hidden="true"><path d="M8 5v14l11-7z" fill="currentColor"/></svg>';
                    var pauseSvgHtml = '<svg viewBox="0 0 24 24" width="16" height="16" aria-hidden="true"><path d="M6 19h4V5H6v14zm8-14v14h4V5h-4z" fill="currentColor"/></svg>';
                    audio.addEventListener('play', function() {
                        voiceCard.classList.add('is-playing');
                        if (iconEl) iconEl.innerHTML = pauseSvgHtml;
                    });
                    audio.addEventListener('pause', function() {
                        voiceCard.classList.remove('is-playing');
                        if (iconEl) iconEl.innerHTML = playSvgHtml;
                    });
                    audio.addEventListener('ended', function() {
                        voiceCard.classList.remove('is-playing');
                        if (iconEl) iconEl.innerHTML = playSvgHtml;
                        setBarProgress(0.38);
                    });
                    audio.addEventListener('timeupdate', function() {
                        if (audio.duration && isFinite(audio.duration) && audio.duration > 0) {
                            setBarProgress(audio.currentTime / audio.duration);
                        }
                    });
                    audio.addEventListener('error', function() {
                        voiceCard._waAudio = null;
                        voiceCard.classList.remove('is-playing');
                        if (iconEl) iconEl.innerHTML = playSvgHtml;
                        if (window.WADriveBridge && typeof window.WADriveBridge.openLocalMedia === 'function') {
                            var panel = mediaLink.closest ? mediaLink.closest('[data-group-folder]') : null;
                            var folder = (mediaLink.getAttribute('data-group-folder') || '') ||
                                (panel ? panel.getAttribute('data-group-folder') : '');
                            window.WADriveBridge.openLocalMedia(folder || '', localPath, mediaLink.href || '');
                        }
                    });
                    if (window.__waActiveVoiceAudio && window.__waActiveVoiceAudio !== audio) {
                        try { window.__waActiveVoiceAudio.pause(); } catch (_e) {}
                    }
                    window.__waActiveVoiceAudio = audio;
                    var playPromise = audio.play();
                    if (playPromise && typeof playPromise.catch === 'function') {
                        playPromise.catch(function() {
                            voiceCard._waAudio = null;
                        });
                    }
                    return true;
                } catch (_err) {
                    return false;
                }
            }
            window.__waInitMessagesView = function() {
                activeMediaFilter = 'all';
                var toggleBtn = document.getElementById('wa-search-toggle');
                var drawer = document.getElementById('wa-filter-bar');
                var closeBtn = document.getElementById('wa-drawer-close');
                var searchInput = document.getElementById('wa-search-input');
                var clearBtn = document.getElementById('wa-search-clear');
                var chips = document.querySelectorAll('#wa-filter-bar .filter-chip');
                if (drawer) {
                    setSearchDrawerOpen(false, false);
                }
                if (toggleBtn && !toggleBtn._waBound) {
                    toggleBtn._waBound = true;
                    toggleBtn.addEventListener('click', function() {
                        var isHidden = !drawer || drawer.hidden;
                        setSearchDrawerOpen(isHidden, isHidden);
                    });
                }
                if (closeBtn && !closeBtn._waBound) {
                    closeBtn._waBound = true;
                    closeBtn.addEventListener('click', function() {
                        setSearchDrawerOpen(false, false);
                    });
                }
                if (searchInput && !searchInput._waBound) {
                    searchInput._waBound = true;
                    searchInput.addEventListener('input', applyMessageFilters);
                    searchInput.addEventListener('search', applyMessageFilters);
                }
                if (clearBtn && !clearBtn._waBound) {
                    clearBtn._waBound = true;
                    clearBtn.addEventListener('click', function(ev) {
                        if (ev && typeof ev.preventDefault === 'function') ev.preventDefault();
                        if (searchInput) {
                            searchInput.value = '';
                        }
                        applyMessageFilters();
                        var isCoarse = window.matchMedia && window.matchMedia('(pointer: coarse)').matches;
                        if (searchInput && !isCoarse) {
                            try { searchInput.focus(); } catch (e) {}
                        } else {
                            if (searchInput && document.activeElement === searchInput) {
                                try { searchInput.blur(); } catch (e) {}
                            }
                            try {
                                if (window.scrollY !== 0 || window.scrollX !== 0) window.scrollTo(0, 0);
                            } catch (e) {}
                        }
                    });
                }
                for (var i = 0; i < chips.length; i++) {
                    if (chips[i]._waBound) continue;
                    chips[i]._waBound = true;
                    chips[i].addEventListener('click', function() {
                        activeMediaFilter = this.getAttribute('data-filter') || 'all';
                        for (var j = 0; j < chips.length; j++) {
                            var active = chips[j] === this;
                            chips[j].classList.toggle('is-active', active);
                            chips[j].setAttribute('aria-pressed', active ? 'true' : 'false');
                        }
                        applyMessageFilters();
                    });
                }
                updateSearchToggleIndicator();
                var msgScroller = document.getElementById('messages-scroll');
                if (msgScroller) {
                    var scrollToTop = function() {
                        if (window.location && window.location.hash && window.location.hash.length > 1) return;
                        if (window.__waHasExplicitScrollRestore) return;
                        msgScroller.scrollTop = 0;
                    };
                    scrollToTop();
                    if (typeof requestAnimationFrame === 'function') {
                        requestAnimationFrame(scrollToTop);
                    }
                    setTimeout(scrollToTop, 60);
                    setTimeout(scrollToTop, 220);
                }
                if (typeof window.__waRefreshTodayCounts === 'function') {
                    window.__waRefreshTodayCounts();
                }
                if (window.__waMessagesDocListenersBound) return;
                window.__waMessagesDocListenersBound = true;
                document.addEventListener('keydown', function(e) {
                    if (e.key === 'Escape') {
                        var d = document.getElementById('wa-filter-bar');
                        if (d && !d.hidden) {
                            setSearchDrawerOpen(false, false);
                            return;
                        }
                    }
                    if (e.key === 'Enter' || e.key === ' ') {
                        var jumpKeyEl = closestEl(e.target, '[data-jump-target]');
                        if (jumpKeyEl) {
                            e.preventDefault();
                            jumpToMessageById(jumpKeyEl.getAttribute('data-jump-target'));
                            return;
                        }
                        var unarchKeyEl = closestEl(e.target, '[data-unarchived-jump]');
                        if (unarchKeyEl) {
                            e.preventDefault();
                            showWaToast('Original message was sent before this archive started.');
                        }
                    }
                });
                document.addEventListener('click', function(e) {
                    var jumpEl = closestEl(e.target, '[data-jump-target]');
                    var anchorEl = closestEl(e.target, 'a');
                    if (jumpEl && (!anchorEl || anchorEl === jumpEl)) {
                        e.preventDefault();
                        jumpToMessageById(jumpEl.getAttribute('data-jump-target'));
                        return;
                    }
                    var unarchEl = closestEl(e.target, '[data-unarchived-jump]');
                    if (unarchEl && !closestEl(e.target, 'a')) {
                        e.preventDefault();
                        showWaToast('Original message was sent before this archive started.');
                        return;
                    }
                    var backLink = closestEl(e.target, 'a.back-link');
                    if (backLink && window.WADriveBridge && typeof window.WADriveBridge.openLocalIndex === 'function') {
                        if (window.WADriveBridge.openLocalIndex()) {
                            e.preventDefault();
                            return;
                        }
                    }
                    var copyBtn = closestEl(e.target, 'button.wa-contact-cta-copy[data-copy-text]');
                    if (copyBtn) {
                        e.preventDefault();
                        var copyText = copyBtn.getAttribute('data-copy-text') || '';
                        if (copyText) {
                            var finishCopy = function() {
                                showWaToast('Copied ' + copyText);
                                var labelSpan = copyBtn.querySelector('span');
                                if (labelSpan) {
                                    var prevLabel = labelSpan.textContent;
                                    labelSpan.textContent = 'Copied';
                                    setTimeout(function() { labelSpan.textContent = prevLabel; }, 1600);
                                }
                            };
                            if (navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
                                navigator.clipboard.writeText(copyText).then(finishCopy, function() {
                                    var ta = document.createElement('textarea');
                                    ta.value = copyText;
                                    ta.style.position = 'fixed';
                                    ta.style.opacity = '0';
                                    document.body.appendChild(ta);
                                    ta.select();
                                    try { document.execCommand('copy'); } catch (_e) {}
                                    document.body.removeChild(ta);
                                    finishCopy();
                                });
                            } else {
                                var ta = document.createElement('textarea');
                                ta.value = copyText;
                                ta.style.position = 'fixed';
                                ta.style.opacity = '0';
                                document.body.appendChild(ta);
                                ta.select();
                                try { document.execCommand('copy'); } catch (_e) {}
                                document.body.removeChild(ta);
                                finishCopy();
                            }
                        }
                        return;
                    }
                    var waContactLink = closestEl(e.target, 'a[data-wa-uri]');
                    if (waContactLink && window.WADriveBridge && typeof window.WADriveBridge.openWhatsAppContact === 'function') {
                        var waUri = waContactLink.getAttribute('data-wa-uri') || '';
                        var waFallback = waContactLink.getAttribute('data-fallback-url') || waContactLink.getAttribute('href') || '';
                        if (window.WADriveBridge.openWhatsAppContact(waUri, waFallback)) {
                            e.preventDefault();
                            return;
                        }
                    }
                    var voiceCard = closestEl(e.target, '.wa-voice-card');
                    var mediaLink = closestEl(e.target, 'a[data-local-path]');
                    if (!mediaLink && voiceCard && !closestEl(e.target, 'a')) {
                        mediaLink = voiceCard.querySelector('a.wa-voice-play-btn[data-local-path]');
                    }
                    if (voiceCard && mediaLink && mediaLink.classList && mediaLink.classList.contains('wa-voice-play-btn')) {
                        if (toggleInlineVoicePlayback(voiceCard, mediaLink)) {
                            e.preventDefault();
                            return;
                        }
                    }
                    if (mediaLink) {
                        var panel = closestEl(mediaLink, '[data-group-folder]');
                        var folder = (mediaLink.getAttribute('data-group-folder') || '') ||
                            (panel ? panel.getAttribute('data-group-folder') : '');
                        var localPath = mediaLink.getAttribute('data-local-path') || '';
                        if (window.WADriveBridge && typeof window.WADriveBridge.openLocalMedia === 'function') {
                            if (window.WADriveBridge.openLocalMedia(folder || '', localPath, mediaLink.href || '')) {
                                e.preventDefault();
                                return;
                            }
                        } else if (window.WADriveBridge && typeof window.WADriveBridge.onMediaLinkClick === 'function') {
                            window.WADriveBridge.onMediaLinkClick(folder || '', localPath, mediaLink.href || '');
                        }
                    }
                }, true);
            };
        """.trimIndent()
        return js.lines().joinToString("\n") { if (it.isEmpty()) it else "$indent$it" }
    }

    internal fun buildLocalFileRewriteJs(indent: String): String {
        val js = """
            function isDriveOriginOrReferrer() {
                var host = (window.location && window.location.hostname ? window.location.hostname : '').toLowerCase();
                var href = (window.location && window.location.href ? window.location.href : '').toLowerCase();
                var ref = (document.referrer || '').toLowerCase();
                var haystacks = [host, href, ref];
                if (window.location && window.location.ancestorOrigins) {
                    for (var j = 0; j < window.location.ancestorOrigins.length; j++) {
                        haystacks.push(String(window.location.ancestorOrigins[j] || '').toLowerCase());
                    }
                }
                for (var i = 0; i < haystacks.length; i++) {
                    var s = haystacks[i];
                    if (!s) continue;
                    if (s.indexOf('drive.google.com') !== -1 ||
                        s.indexOf('docs.google.com') !== -1 ||
                        s.indexOf('script.google.com') !== -1 ||
                        s.indexOf('script.googleusercontent.com') !== -1 ||
                        s.indexOf('googleusercontent.com') !== -1 ||
                        s.indexOf('drive-usercontent.com') !== -1) {
                        return true;
                    }
                }
                return false;
            }
            var isLocalMode = !window.WADriveBridge && (location.protocol === 'file:' || (location.hostname.indexOf('drive.google.com') === -1 && location.hostname.indexOf('googleusercontent.com') === -1 && !isDriveOriginOrReferrer()));
            function isLocalFileMode() {
                return isLocalMode;
            }
            function encodeLocalPathSegments(rawPath, addTrailingSlash) {
                if (!rawPath) return '';
                var parts = String(rawPath).split('/');
                var encoded = [];
                for (var i = 0; i < parts.length; i++) {
                    var part = parts[i];
                    if (part && part !== '.') {
                        encoded.push(encodeURIComponent(part));
                    }
                }
                var joined = encoded.join('/');
                if (addTrailingSlash && joined && joined.charAt(joined.length - 1) !== '/') {
                    joined += '/';
                }
                return joined;
            }
            function extractDriveIdFromHref(url) {
                if (!url || url === '#') return '';
                var m1 = String(url).match(/\/file\/d\/([a-zA-Z0-9_-]+)/);
                if (m1 && m1[1]) return m1[1];
                var m2 = String(url).match(/[?&]id=([a-zA-Z0-9_-]+)/);
                if (m2 && m2[1]) return m2[1];
                return '';
            }
            function applyThumbFallback(img) {
                if (!img) return;
                var step = parseInt(img.getAttribute('data-fallback-step') || '0', 10) || 0;
                if (isLocalMode || window.WADriveBridge) {
                    if (img.getAttribute('data-fallback-applied') === '1') return;
                    var localPath = img.getAttribute('data-local-path') || '';
                    var fallbackSrc = encodeLocalPathSegments(localPath, false);
                    if (!fallbackSrc) return;
                    img.setAttribute('data-fallback-step', '1');
                    img.setAttribute('data-fallback-applied', '1');
                    img.setAttribute('src', fallbackSrc);
                    return;
                }
                var parentLink = img.closest ? img.closest('a.media-thumb-link') : null;
                var linkHref = parentLink ? (parentLink.getAttribute('data-drive-href') || parentLink.getAttribute('href') || '') : '';
                var fileId = extractDriveIdFromHref(linkHref);
                if (fileId) {
                    if (step === 0) {
                        img.setAttribute('data-fallback-step', '1');
                        img.setAttribute('src', 'https://drive.google.com/thumbnail?id=' + encodeURIComponent(fileId) + '&sz=w1000');
                        return;
                    }
                    if (step === 1) {
                        img.setAttribute('data-fallback-step', '2');
                        img.setAttribute('src', 'https://drive.google.com/uc?export=view&id=' + encodeURIComponent(fileId));
                        return;
                    }
                }
                var embeddedThumb = (img.getAttribute('data-thumb-src') || '').trim();
                if (embeddedThumb && img.getAttribute('src') !== embeddedThumb) {
                    img.setAttribute('data-fallback-step', '3');
                    img.setAttribute('src', embeddedThumb);
                }
            }
            function applyLocalFileMode() {
                var allThumbs = document.querySelectorAll('img.media-thumb-img');
                for (var t = 0; t < allThumbs.length; t++) {
                    var thumbSrc = (allThumbs[t].getAttribute('src') || '').trim();
                    if (thumbSrc && thumbSrc.indexOf('data:') === 0 && !allThumbs[t].getAttribute('data-thumb-src')) {
                        allThumbs[t].setAttribute('data-thumb-src', thumbSrc);
                    }
                }
                var thumbs = document.querySelectorAll('img.media-thumb-img[data-local-path]');
                for (var ti = 0; ti < thumbs.length; ti++) {
                    (function(img) {
                        img.addEventListener('error', function() {
                            applyThumbFallback(img);
                        });
                        var rawSrc = (img.getAttribute('src') || '').trim();
                        if (isLocalMode || window.WADriveBridge) {
                            if (!rawSrc || rawSrc.indexOf('https://') === 0 || (img.complete && img.naturalWidth === 0)) {
                                applyThumbFallback(img);
                            }
                        } else if (!rawSrc || (rawSrc.indexOf('data:') !== 0 && rawSrc.indexOf('https://') !== 0 && rawSrc.indexOf('http://') !== 0)) {
                            var parentLink = img.closest ? img.closest('a.media-thumb-link') : null;
                            var linkHref = parentLink ? (parentLink.getAttribute('data-drive-href') || parentLink.getAttribute('href') || '') : '';
                            var fileId = extractDriveIdFromHref(linkHref);
                            if (fileId) {
                                img.setAttribute('src', 'https://lh3.googleusercontent.com/d/' + encodeURIComponent(fileId) + '=w1000');
                            }
                        }
                    })(thumbs[ti]);
                }
                if (!isLocalMode) return;
                if (window.WADriveBridge) return;
                var backLinks = document.querySelectorAll('a.back-link');
                for (var i = 0; i < backLinks.length; i++) {
                    backLinks[i].setAttribute('href', '../index.html');
                    backLinks[i].removeAttribute('target');
                }
                var groupCards = document.querySelectorAll('a.group-card[data-drive-path]');
                for (var i = 0; i < groupCards.length; i++) {
                    var drivePath = groupCards[i].getAttribute('data-drive-path') || '';
                    var encodedGroupHref = encodeLocalPathSegments(drivePath, false);
                    if (encodedGroupHref) {
                        groupCards[i].setAttribute('href', './' + encodedGroupHref);
                        groupCards[i].removeAttribute('target');
                    }
                }
                var localLinks = document.querySelectorAll('a[data-local-path]');
                for (var i = 0; i < localLinks.length; i++) {
                    var link = localLinks[i];
                    var prevHref = (link.getAttribute('href') || '').trim();
                    if (prevHref && prevHref.indexOf('https://') === 0 && !link.getAttribute('data-drive-href')) {
                        link.setAttribute('data-drive-href', prevHref);
                    }
                    var localPath = link.getAttribute('data-local-path') || '';
                    var isFolder = !!(link.classList && link.classList.contains('media-folder-btn'));
                    var encodedLocalHref = encodeLocalPathSegments(localPath, isFolder);
                    if (encodedLocalHref) {
                        link.setAttribute('href', encodedLocalHref);
                        link.removeAttribute('target');
                    }
                }
            }
            applyLocalFileMode();
        """.trimIndent()
        return js.replace("\n", "\n$indent")
    }

    internal fun buildMediaLightboxJs(indent: String): String {
        val js = """
            (function initMediaLightbox() {
                if (window.__waMediaLightboxInit) return;
                window.__waMediaLightboxInit = true;

                function lbClosest(node, selector) {
                    if (!node) return null;
                    var el = node.nodeType === 1 ? node : node.parentElement;
                    return (el && typeof el.closest === 'function') ? el.closest(selector) : null;
                }

                function getLightboxEls() {
                    return {
                        modal: document.getElementById('media-lightbox'),
                        titleEl: document.getElementById('media-lightbox-title'),
                        stageEl: document.getElementById('media-lightbox-stage'),
                        actionsEl: document.getElementById('media-lightbox-actions')
                    };
                }

                function extractDriveFileId(url) {
                    if (!url || url === '#') return '';
                    var m1 = String(url).match(/\/file\/d\/([a-zA-Z0-9_-]+)/);
                    if (m1 && m1[1]) return m1[1];
                    var m2 = String(url).match(/[?&]id=([a-zA-Z0-9_-]+)/);
                    if (m2 && m2[1]) return m2[1];
                    return '';
                }

                function inferMediaKind(rawKind, localPath) {
                    var k = (rawKind || '').toLowerCase();
                    if (k === 'videos' || k === 'video') return 'video';
                    if (k === 'voicemails' || k === 'audio') return 'audio';
                    if (k === 'images' || k === 'stickers' || k === 'image') return 'image';
                    if (k === 'documents' || k === 'document') return 'document';
                    var p = (localPath || '').toLowerCase();
                    if (/\.(mp4|3gp|mkv|mov|webm)(?:$|[?#])/.test(p)) return 'video';
                    if (/\.(opus|mp3|m4a|aac|ogg|wav)(?:$|[?#])/.test(p)) return 'audio';
                    if (/\.(jpg|jpeg|png|gif|webp)(?:$|[?#])/.test(p)) return 'image';
                    return 'document';
                }

                function clearChildren(el) {
                    if (!el) return;
                    while (el.firstChild) {
                        el.removeChild(el.firstChild);
                    }
                }

                function addActionButton(label, href, openNewTab, isPrimary) {
                    var els = getLightboxEls();
                    if (!els.actionsEl) return;
                    var a = document.createElement('a');
                    a.className = isPrimary ? 'media-lightbox-btn' : 'media-lightbox-btn secondary';
                    a.textContent = label;
                    a.setAttribute('href', href);
                    if (openNewTab) {
                        a.setAttribute('target', '_blank');
                        a.setAttribute('rel', 'noopener noreferrer');
                    }
                    els.actionsEl.appendChild(a);
                }

                var activeAlbumLinks = [];
                var activeAlbumIndex = -1;

                function closeLightbox() {
                    var els = getLightboxEls();
                    activeAlbumLinks = [];
                    activeAlbumIndex = -1;
                    if (!els.modal) return;
                    els.modal.setAttribute('hidden', '');
                    clearChildren(els.stageEl);
                    clearChildren(els.actionsEl);
                }

                function openLightbox(titleText) {
                    var els = getLightboxEls();
                    if (!els.modal || !els.stageEl || !els.actionsEl) return;
                    clearChildren(els.stageEl);
                    clearChildren(els.actionsEl);
                    if (els.titleEl) {
                        els.titleEl.textContent = titleText || 'Media Preview';
                    }
                    els.modal.removeAttribute('hidden');
                }

                function openThumbLinkInLightbox(thumbLink, albumList, albumIdx) {
                    if (!thumbLink) return;
                    activeAlbumLinks = albumList || [];
                    activeAlbumIndex = typeof albumIdx === 'number' ? albumIdx : -1;
                    var thumbImg = thumbLink.querySelector('img.media-thumb-img');
                    var embeddedThumb = thumbImg
                        ? ((thumbImg.getAttribute('data-thumb-src') || thumbImg.getAttribute('src') || '').trim())
                        : '';
                    var localPath = thumbLink.getAttribute('data-local-path') || '';
                    var encodedLocal = encodeLocalPathSegments(localPath, false);
                    var rawHref = thumbLink.getAttribute('data-drive-href') || thumbLink.getAttribute('href') || '';
                    var baseTitle = (thumbImg && thumbImg.getAttribute('alt')) ||
                        (localPath ? localPath.split('/').pop() : 'Photo');
                    var title = (activeAlbumLinks.length > 1 && activeAlbumIndex >= 0)
                        ? ('Photo ' + (activeAlbumIndex + 1) + ' / ' + activeAlbumLinks.length + ' · ' + baseTitle)
                        : baseTitle;
                    if (!isLocalMode && !window.WADriveBridge) {
                        var fileId = extractDriveFileId(rawHref);
                        var driveImgSrc = fileId
                            ? ('https://lh3.googleusercontent.com/d/' + encodeURIComponent(fileId))
                            : '';
                        var driveThumbFallback = fileId
                            ? ('https://drive.google.com/thumbnail?id=' + encodeURIComponent(fileId) + '&sz=w1600')
                            : '';
                        var driveViewHref = fileId
                            ? ('https://drive.google.com/file/d/' + encodeURIComponent(fileId) + '/view')
                            : rawHref;
                        renderImageLightbox(driveImgSrc, driveThumbFallback || embeddedThumb, title, driveViewHref, true, embeddedThumb);
                    } else {
                        renderImageLightbox(encodedLocal, embeddedThumb, title, encodedLocal, false, '');
                    }
                    var els = getLightboxEls();
                    if (els.actionsEl && activeAlbumLinks.length > 1 && activeAlbumIndex >= 0) {
                        var prevBtn = document.createElement('button');
                        prevBtn.type = 'button';
                        prevBtn.className = 'media-lightbox-btn secondary';
                        prevBtn.textContent = 'Prev';
                        prevBtn.disabled = activeAlbumIndex <= 0;
                        prevBtn.addEventListener('click', function() {
                            if (activeAlbumIndex > 0) {
                                openThumbLinkInLightbox(activeAlbumLinks[activeAlbumIndex - 1], activeAlbumLinks, activeAlbumIndex - 1);
                            }
                        });
                        var nextBtn = document.createElement('button');
                        nextBtn.type = 'button';
                        nextBtn.className = 'media-lightbox-btn secondary';
                        nextBtn.textContent = 'Next';
                        nextBtn.disabled = activeAlbumIndex >= activeAlbumLinks.length - 1;
                        nextBtn.addEventListener('click', function() {
                            if (activeAlbumIndex < activeAlbumLinks.length - 1) {
                                openThumbLinkInLightbox(activeAlbumLinks[activeAlbumIndex + 1], activeAlbumLinks, activeAlbumIndex + 1);
                            }
                        });
                        els.actionsEl.insertBefore(nextBtn, els.actionsEl.firstChild);
                        els.actionsEl.insertBefore(prevBtn, els.actionsEl.firstChild);
                    }
                }

                function renderImageLightbox(primarySrc, fallbackSrc, titleText, openHref, openNewTab, tertiaryFallbackSrc) {
                    var els = getLightboxEls();
                    openLightbox(titleText);
                    if (!els.stageEl) return;
                    var resolvedPrimary = primarySrc || fallbackSrc || tertiaryFallbackSrc;
                    if (resolvedPrimary) {
                        var img = document.createElement('img');
                        img.className = 'media-lightbox-img';
                        img.alt = titleText || 'Image preview';
                        img.title = 'Tap to zoom';
                        img.addEventListener('click', function(ev) {
                            ev.stopPropagation();
                            img.classList.toggle('is-zoomed');
                        });
                        img.addEventListener('error', function() {
                            var step = parseInt(img.getAttribute('data-lb-fallback') || '0', 10) || 0;
                            if (step === 0 && fallbackSrc && fallbackSrc !== img.getAttribute('src')) {
                                img.setAttribute('data-lb-fallback', '1');
                                img.setAttribute('src', fallbackSrc);
                            } else if (step <= 1 && tertiaryFallbackSrc && tertiaryFallbackSrc !== img.getAttribute('src')) {
                                img.setAttribute('data-lb-fallback', '2');
                                img.setAttribute('src', tertiaryFallbackSrc);
                            }
                        });
                        img.setAttribute('src', resolvedPrimary);
                        els.stageEl.appendChild(img);
                    } else {
                        var note = document.createElement('div');
                        note.className = 'media-lightbox-doc-note';
                        note.textContent = 'Image preview is not available yet.';
                        els.stageEl.appendChild(note);
                    }
                    if (openHref && openHref !== '#') {
                        addActionButton('Open Original', openHref, openNewTab, true);
                    }
                }

                document.addEventListener('keydown', function(e) {
                    var els = getLightboxEls();
                    if (!els.modal || els.modal.hasAttribute('hidden')) return;
                    if (e.key === 'Escape') {
                        closeLightbox();
                    } else if (e.key === 'ArrowLeft' && activeAlbumLinks.length > 1 && activeAlbumIndex > 0) {
                        e.preventDefault();
                        openThumbLinkInLightbox(activeAlbumLinks[activeAlbumIndex - 1], activeAlbumLinks, activeAlbumIndex - 1);
                    } else if (e.key === 'ArrowRight' && activeAlbumLinks.length > 1 && activeAlbumIndex < activeAlbumLinks.length - 1) {
                        e.preventDefault();
                        openThumbLinkInLightbox(activeAlbumLinks[activeAlbumIndex + 1], activeAlbumLinks, activeAlbumIndex + 1);
                    }
                });

                document.addEventListener('click', function(e) {
                    if (e.defaultPrevented) return;
                    var els = getLightboxEls();
                    if (!els.modal || !els.stageEl || !els.actionsEl) return;
                    var stageEl = els.stageEl;

                    var lbCloser = lbClosest(e.target, '#media-lightbox [data-lightbox-close]');
                    if (lbCloser) {
                        e.preventDefault();
                        closeLightbox();
                        return;
                    }
                    var thumbLink = lbClosest(e.target, 'a.media-thumb-link');
                    if (thumbLink) {
                        e.preventDefault();
                        var strip = lbClosest(thumbLink, '.media-album-strip');
                        var albumLinks = strip ? Array.prototype.slice.call(strip.querySelectorAll('a.media-thumb-link')) : [];
                        var albumIdx = albumLinks.length > 1 ? albumLinks.indexOf(thumbLink) : -1;
                        openThumbLinkInLightbox(thumbLink, albumLinks, albumIdx);
                        return;
                    }

                    var mediaBtn = lbClosest(e.target, 'a.media-btn');
                    if (!mediaBtn) {
                        var clickedVoiceCard = lbClosest(e.target, '.wa-voice-card');
                        if (clickedVoiceCard && !lbClosest(e.target, 'a.media-folder-btn')) {
                            mediaBtn = clickedVoiceCard.querySelector('a.wa-voice-play-btn');
                        }
                    }
                    if (mediaBtn) {
                        e.preventDefault();
                        var card = lbClosest(mediaBtn, '.media-drive-card, .wa-voice-card');
                        var nameEl = card ? card.querySelector('.media-card-name') : null;
                        var localFilePath = mediaBtn.getAttribute('data-local-path') || '';
                        var encodedFileHref = encodeLocalPathSegments(localFilePath, false);
                        var btnHref = mediaBtn.getAttribute('data-drive-href') || mediaBtn.getAttribute('href') || '';
                        var fileTitle = (nameEl && nameEl.textContent) ||
                            mediaBtn.getAttribute('data-media-title') ||
                            (localFilePath ? localFilePath.split('/').pop() : 'File');
                        var kind = inferMediaKind(mediaBtn.getAttribute('data-media-kind'), localFilePath);
                        if (!isLocalMode && !window.WADriveBridge) {
                            var btnFileId = extractDriveFileId(btnHref);
                            if (btnFileId) {
                                var driveViewUrl = 'https://drive.google.com/file/d/' + encodeURIComponent(btnFileId) + '/view';
                                if (kind === 'video' || kind === 'audio') {
                                    openLightbox(fileTitle);
                                    var iframe = document.createElement('iframe');
                                    iframe.className = 'media-lightbox-iframe';
                                    iframe.setAttribute('src', 'https://drive.google.com/file/d/' + encodeURIComponent(btnFileId) + '/preview');
                                    iframe.setAttribute('allow', 'autoplay; fullscreen');
                                    stageEl.appendChild(iframe);
                                    addActionButton('Open Original', driveViewUrl, true, true);
                                    return;
                                }
                                window.open(driveViewUrl, '_blank', 'noopener,noreferrer');
                                return;
                            } else {
                                openLightbox(fileTitle);
                                var pendingNote = document.createElement('div');
                                pendingNote.className = 'media-lightbox-doc-note';
                                pendingNote.textContent = 'File is syncing to Google Drive...';
                                stageEl.appendChild(pendingNote);
                            }
                        } else {
                            if (kind === 'image') {
                                renderImageLightbox(encodedFileHref, '', fileTitle, encodedFileHref, false);
                                return;
                            }
                            openLightbox(fileTitle);
                            if (kind === 'video') {
                                var video = document.createElement('video');
                                video.className = 'media-lightbox-video';
                                video.setAttribute('controls', '');
                                video.setAttribute('playsinline', '');
                                video.setAttribute('webkit-playsinline', '');
                                video.setAttribute('src', encodedFileHref);
                                stageEl.appendChild(video);
                                if (encodedFileHref) {
                                    addActionButton('Open File', encodedFileHref, false, true);
                                }
                            } else if (kind === 'audio') {
                                var audio = document.createElement('audio');
                                audio.className = 'media-lightbox-audio';
                                audio.setAttribute('controls', '');
                                audio.setAttribute('src', encodedFileHref);
                                stageEl.appendChild(audio);
                                if (encodedFileHref) {
                                    addActionButton('Open File', encodedFileHref, false, true);
                                }
                            } else {
                                var docNote = document.createElement('div');
                                docNote.className = 'media-lightbox-doc-note';
                                docNote.textContent = 'Tap Open File to open this document in the Files app.';
                                stageEl.appendChild(docNote);
                                if (encodedFileHref) {
                                    addActionButton('Open File', encodedFileHref, false, true);
                                }
                            }
                        }
                    }
                });
            })();
        """.trimIndent()
        return js.replace("\n", "\n$indent")
    }

    private fun isRedundantMediaPlaceholderText(
        rawText: String,
        attachments: List<MediaAttachment>
    ): Boolean {
        val repairedText = com.veltz_org.wadrivesync.service.NotificationParser.repairMojibake(rawText)
        val cleaned = repairedText
            .replace(BIDI_AND_BOM_REGEX, "")
            .replace(REDUNDANT_DOC_PREFIX_REGEX, " ")
            .replace(SURROGATE_AND_DINGBAT_REGEX, " ")
            .replace(WHITESPACE_RUN_REGEX, " ")
            .trim()
            .trim('[', ']', '(', ')', '•', '·', '-', ':')
            .trim()
        if (cleaned.isBlank()) return true

        val lower = cleaned.lowercase()
        val genericPlaceholders = setOf(
            "photo", "image", "picture", "gif",
            "video", "voicemail", "voice message", "video message",
            "audio", "sticker", "document", "file", "pdf",
            "sent a photo", "sent an image", "sent a picture", "sent a gif",
            "sent a video", "sent a voice message", "sent a video message",
            "sent audio", "sent a sticker", "sent a document", "sent a file",
            "photo omitted", "image omitted", "video omitted",
            "audio omitted", "sticker omitted", "document omitted", "gif omitted",
            "תמונה", "נשלחה תמונה", "סרטון", "נשלח סרטון",
            "גיף", "ג'יף", "נשלח גיף", "נשלח ג'יף",
            "הודעה קולית", "נשלחה הודעה קולית", "שמע",
            "קובץ", "נשלח קובץ", "מסמך", "מדבקה", "סטיקר"
        )
        if (lower in genericPlaceholders) return true
        if (MULTI_MEDIA_COUNT_PLACEHOLDER_REGEX.matches(lower)) {
            return true
        }

        // Voice duration / document page-count / file-size variants like "report.docx (1 page)" or "0:14"
        if (SHORT_DURATION_EXACT_REGEX.matches(cleaned)) return true
        val strippedDocRemainder = lower
            .replace(DOC_META_REMAINDER_REGEX, " ")
            .replace(WHITESPACE_RUN_REGEX, " ")
            .trim('[', ']', '(', ')', '•', '·', '-', ',', ':', ' ')
        val extractedHintLower = com.veltz_org.wadrivesync.data.media.MediaSyncHelper
            .extractDocumentFilenameHint(repairedText)
            ?.lowercase()
        return attachments.any { att ->
            val fileLower = att.fileName.trim().lowercase()
            if (fileLower.isEmpty()) return@any false
            val fileExt = fileLower.substringAfterLast('.', "")
            val attStem = fileLower.substringBeforeLast('.', fileLower)
                .replace(TRAILING_DUP_INDEX_REGEX, "")
                .replace(STEM_CLEAN_CHARS_REGEX, "")
            val hintStem = extractedHintLower?.substringBeforeLast('.', extractedHintLower)
                ?.replace(TRAILING_DUP_INDEX_REGEX, "")
                ?.replace(STEM_CLEAN_CHARS_REGEX, "")
            val sameStemDocument = extractedHintLower != null &&
                fileExt.isNotEmpty() &&
                extractedHintLower.substringAfterLast('.', "") == fileExt &&
                hintStem == attStem
            val remainderStem = strippedDocRemainder
                .substringBeforeLast('.', strippedDocRemainder)
                .replace(TRAILING_DUP_INDEX_REGEX, "")
                .replace(STEM_CLEAN_CHARS_REGEX, "")
            lower == fileLower ||
                lower.startsWith("$fileLower (") ||
                lower.startsWith("$fileLower •") ||
                lower.startsWith("$fileLower ·") ||
                lower.startsWith("$fileLower -") ||
                lower.startsWith("$fileLower,") ||
                strippedDocRemainder == fileLower ||
                (attStem.isNotEmpty() && remainderStem == attStem) ||
                (sameStemDocument && (strippedDocRemainder.isEmpty() || strippedDocRemainder == extractedHintLower || remainderStem == attStem))
        }
    }

    fun generateGroupMessagesHtml(
        groupName: String,
        messages: List<CapturedMessage>,
        zoneId: ZoneId = ZoneId.systemDefault(),
        themeColors: HtmlThemeColors = HtmlThemeColors(),
        forDrive: Boolean = false,
        groupFolderName: String = sanitizeFolderName(groupName),
        imageDataUriProvider: ((groupFolderName: String, attachment: MediaAttachment) -> String?)? = null,
        driveUrlsByPath: Map<String, String> = emptyMap(),
        pinnedMessage: PinnedMessageInfo? = null,
        targetDate: LocalDate = LocalDate.now(zoneId),
        groupFilters: GroupFilterConfig = GroupFilterConfig.NONE,
        isIncognito: Boolean = false
    ): String {
        val sortedMessages = MessageDeduplicator.deduplicateStoredMessages(
            messages = applyGroupFilters(messages, groupFilters).filterNot(::shouldExcludeMessage),
            zoneId = zoneId
        )
        val todayCount = countMessagesForLocalDate(sortedMessages, zoneId = zoneId, targetDate = targetDate)
        val msgCountHtml = if (todayCount > 0) {
            """<span class="msg-count">$todayCount today</span>"""
        } else {
            """<span class="msg-count" hidden></span>"""
        }
        val displayOrderedMessages = sortedMessages
        val displayDomIds = buildMessageDomIds(displayOrderedMessages, "g")
        val pinnedTargetDomId = pinnedMessage?.let { pin ->
            findJumpTargetDomId(
                sortedMessages = displayOrderedMessages,
                domIds = displayDomIds,
                queryText = pin.messageText,
                querySender = pin.senderName,
                groupName = groupName,
                beforeIndex = null
            )
        }
        val pinnedBannerHtml = renderPinnedBannerHtml(pinnedMessage, pinnedTargetDomId)
        val mediaOverlaysBuilder = StringBuilder()
        val messagesHtml = renderMessagesListHtml(
            messages = sortedMessages,
            zoneId = zoneId,
            pathPrefix = "",
            forDrive = forDrive,
            groupFolderName = groupFolderName,
            imageDataUriProvider = imageDataUriProvider,
            overlayPrefix = "g",
            closeTargetHash = "#_",
            mediaOverlaysOut = mediaOverlaysBuilder,
            driveUrlsByPath = driveUrlsByPath,
            alreadyDeduplicated = true,
            themeColors = themeColors
        )
        val mediaOverlaysHtml = mediaOverlaysBuilder.toString().trimEnd()
        val driveIndexHref = resolveDriveHref(HtmlStorageWriter.INDEX_FILE_NAME, driveUrlsByPath)
        val backArrowSvg = """<svg class="wa-ui-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true"><path d="M20 11H7.83l5.59-5.59L12 4l-8 8 8 8 1.41-1.41L7.83 13H20v-2z" fill="currentColor"/></svg>"""
        val headerLeadingHtml = if (forDrive) {
            """<a class="back-link" href="${escapeHtml(driveIndexHref)}" target="_top" rel="noopener" data-drive-path="index.html">$backArrowSvg<span>All Groups</span></a>"""
        } else {
            """<a class="back-link" href="../index.html">$backArrowSvg<span>All Groups</span></a>"""
        }
        val headerDriveBadgeHtml = if (forDrive) """<span class="drive-badge">Drive Archive</span>""" else ""
        val headerIncognitoBadgeHtml = if (isIncognito) """<span class="incognito-badge">Incognito</span>""" else ""
        val incognitoDataAttr = if (isIncognito) """ data-incognito="true"""" else ""
        val htmlThemeAttr = when (themeColors.forcedThemeMode?.lowercase(Locale.US)) {
            "dark" -> """ data-theme-mode="dark""""
            "light" -> """ data-theme-mode="light""""
            else -> ""
        }

        val drivePreconnectHints = if (forDrive) {
            """
                <link rel="preconnect" href="https://lh3.googleusercontent.com" crossorigin>
                <link rel="dns-prefetch" href="https://drive.google.com">"""
        } else {
            ""
        }

        return """
            <!DOCTYPE html>
            <html lang="en"$htmlThemeAttr>
            <head>
                <meta charset="UTF-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0, viewport-fit=cover">$drivePreconnectHints
                <title>${escapeHtml(groupName)} - WADriveSync</title>
                <style>
                    :root {
                        color-scheme: light dark;
                        --bg: ${themeColors.lightBg};
                        --card: ${themeColors.lightCard};
                        --surface-subtle: ${themeColors.lightSurfaceSubtle};
                        --self-card: ${themeColors.lightSelfCard};
                        --self-border: ${themeColors.lightSelfBorder};
                        --text: ${themeColors.lightText};
                        --muted: ${themeColors.lightMuted};
                        --accent: ${themeColors.lightAccent};
                        --accent-btn: ${themeColors.lightAccentBtn};
                        --accent-btn-text: ${themeColors.lightAccentBtnText};
                        --accent-soft: ${themeColors.lightAccentSoft};
                        --accent-border: ${themeColors.lightAccentBorder};
                        --accent-track: ${themeColors.lightAccentTrack};
                        --badge-bg: ${themeColors.lightBadgeBg};
                        --badge-text: ${themeColors.lightBadgeText};
                        --border: ${themeColors.lightBorder};
                        --border-width: ${themeColors.borderWidthCss};
                        --danger: #d93025;
                        --danger-soft: rgba(217, 48, 37, 0.09);
                        --danger-border: none;
                        --map-bg: #eaf1fb;
                        --map-road: #ffffff;
                        --map-road-minor: #d4e2f4;
                        --map-block: #dce8f8;
                        --radius-card: ${themeColors.cardRadiusCss};
                        --radius-inner: ${themeColors.innerRadiusCss};
                        --radius-pill: 999px;
                        --sender-sat: ${SenderColorPalette.LIGHT_SATURATION_PERCENT}%;
                        --sender-light: ${SenderColorPalette.LIGHT_LIGHTNESS_PERCENT}%;
                        --voice-accent: var(--accent-btn);
                        --voice-bg: var(--accent-soft);
                        --voice-border: none;
                        --voice-bar-dim: var(--accent-track);
                    }
                    html[data-theme-mode="light"] {
                        color-scheme: light;
                    }
                    @media (prefers-color-scheme: light) {
                        :root {
                            --sender-sat: ${SenderColorPalette.LIGHT_SATURATION_PERCENT}%;
                            --sender-light: ${SenderColorPalette.LIGHT_LIGHTNESS_PERCENT}%;
                        }
                    }
                    @media (prefers-color-scheme: dark) {
                        :root:not([data-theme-mode="light"]) {
                            --bg: ${themeColors.darkBg};
                            --card: ${themeColors.darkCard};
                            --surface-subtle: ${themeColors.darkSurfaceSubtle};
                            --self-card: ${themeColors.darkSelfCard};
                            --self-border: ${themeColors.darkSelfBorder};
                            --text: ${themeColors.darkText};
                            --muted: ${themeColors.darkMuted};
                            --accent: ${themeColors.darkAccent};
                            --accent-btn: ${themeColors.darkAccentBtn};
                            --accent-btn-text: ${themeColors.darkAccentBtnText};
                            --accent-soft: ${themeColors.darkAccentSoft};
                            --accent-border: ${themeColors.darkAccentBorder};
                            --accent-track: ${themeColors.darkAccentTrack};
                            --badge-bg: ${themeColors.darkBadgeBg};
                            --badge-text: ${themeColors.darkBadgeText};
                            --border: ${themeColors.darkBorder};
                            --danger: #f28b82;
                            --danger-soft: rgba(242, 139, 130, 0.13);
                            --danger-border: none;
                            --map-bg: #111827;
                            --map-road: #243044;
                            --map-road-minor: #1b2536;
                            --map-block: #182233;
                            --sender-sat: ${SenderColorPalette.DARK_SATURATION_PERCENT}%;
                            --sender-light: ${SenderColorPalette.DARK_LIGHTNESS_PERCENT}%;
                            --voice-accent: var(--accent);
                            --voice-bg: var(--accent-soft);
                            --voice-border: none;
                            --voice-bar-dim: var(--accent-track);
                        }
                        html:not([data-theme-mode="light"]) .message-card.self {
                            --surface-subtle: rgba(255, 255, 255, 0.05);
                            --voice-accent: var(--accent);
                            --voice-bg: ${themeColors.darkAccentSoft};
                            --voice-border: ${themeColors.darkAccentBorder};
                            --voice-bar-dim: ${themeColors.darkAccentTrack};
                        }
                    }
                    html[data-theme-mode="dark"] {
                        color-scheme: dark;
                        --bg: ${themeColors.darkBg};
                        --card: ${themeColors.darkCard};
                        --surface-subtle: ${themeColors.darkSurfaceSubtle};
                        --self-card: ${themeColors.darkSelfCard};
                        --self-border: ${themeColors.darkSelfBorder};
                        --text: ${themeColors.darkText};
                        --muted: ${themeColors.darkMuted};
                        --accent: ${themeColors.darkAccent};
                        --accent-btn: ${themeColors.darkAccentBtn};
                        --accent-btn-text: ${themeColors.darkAccentBtnText};
                        --accent-soft: ${themeColors.darkAccentSoft};
                        --accent-border: ${themeColors.darkAccentBorder};
                        --accent-track: ${themeColors.darkAccentTrack};
                        --badge-bg: ${themeColors.darkBadgeBg};
                        --badge-text: ${themeColors.darkBadgeText};
                        --border: ${themeColors.darkBorder};
                        --danger: #f28b82;
                        --danger-soft: rgba(242, 139, 130, 0.13);
                        --danger-border: none;
                        --map-bg: #111827;
                        --map-road: #243044;
                        --map-road-minor: #1b2536;
                        --map-block: #182233;
                        --sender-sat: ${SenderColorPalette.DARK_SATURATION_PERCENT}%;
                        --sender-light: ${SenderColorPalette.DARK_LIGHTNESS_PERCENT}%;
                        --voice-accent: var(--accent);
                        --voice-bg: var(--accent-soft);
                        --voice-border: none;
                        --voice-bar-dim: var(--accent-track);
                    }
                    html[data-theme-mode="dark"] .message-card.self {
                        --surface-subtle: rgba(255, 255, 255, 0.05);
                        --voice-accent: var(--accent);
                        --voice-bg: ${themeColors.darkAccentSoft};
                        --voice-border: ${themeColors.darkAccentBorder};
                        --voice-bar-dim: ${themeColors.darkAccentTrack};
                    }
                    *, *::before, *::after { box-sizing: border-box; }
                    html {
                        font-size: ${themeColors.rootFontSizePx};
                    }
                    html, body {
                        height: 100%;
                        margin: 0;
                        overflow: hidden;
                        overscroll-behavior: none;
                        -webkit-text-size-adjust: 100%;
                        text-size-adjust: 100%;
                        width: 100%;
                        max-width: 100%;
                        box-sizing: border-box;
                    }
                    body {
                        padding: 0;
                        font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Helvetica Neue", Arial, sans-serif, "Apple Color Emoji", "Segoe UI Emoji", "Noto Color Emoji";
                        font-size: 1rem;
                        background: var(--bg);
                        color: var(--text);
                        line-height: 1.5;
                    }
                    .container.chat-shell {
                        width: 100%;
                        max-width: 100%;
                        height: 100%;
                        height: 100vh;
                        height: 100dvh;
                        max-height: 100dvh;
                        margin: 0 auto;
                        display: flex;
                        flex-direction: column;
                        overflow: hidden;
                        box-sizing: border-box;
                    }
                    @media (min-width: 820px) and (pointer: fine) {
                        .container.chat-shell { max-width: 760px; }
                    }
                    @media (pointer: coarse) and (min-width: 700px) and (max-device-width: 500px) {
                        html { font-size: 34px !important; }
                        .container.chat-shell { max-width: 100% !important; width: 100% !important; }
                        .top-chrome { padding: 8px 22px 0 22px !important; }
                        .sticky-header { min-height: 2.6rem !important; gap: 0.45rem !important; padding: 0.25rem 0 0.35rem 0 !important; }
                        .back-link { min-height: 2rem !important; padding: 0.28rem 0.65rem 0.28rem 0.48rem !important; font-size: 0.84rem !important; gap: 0.25rem !important; }
                        .back-link .wa-ui-icon { width: 0.9rem !important; height: 0.9rem !important; }
                        .header-actions { gap: 0.4rem !important; }
                        .msg-count { padding: 0.18rem 0.52rem !important; font-size: 0.76rem !important; }
                        .header-search-btn { width: 2.15rem !important; height: 2.15rem !important; }
                        .header-search-btn svg { width: 1.05rem !important; height: 1.05rem !important; }
                        .header-search-btn.has-filter::after { width: 0.42rem !important; height: 0.42rem !important; top: 0.2rem !important; right: 0.2rem !important; }
                        .filter-toolbar { padding: 0.45rem 0.55rem !important; gap: 0.4rem !important; }
                        .filter-search-input { font-size: 1rem !important; min-height: 2.15rem !important; padding: 0.4rem 2.3rem 0.4rem 0.7rem !important; }
                        .filter-clear-btn { width: 1.45rem !important; height: 1.45rem !important; right: 0.38rem !important; }
                        .filter-clear-btn svg { width: 0.75rem !important; height: 0.75rem !important; }
                        .filter-close-btn { padding: 0.38rem 0.75rem !important; font-size: 0.82rem !important; }
                        .filter-chip { padding: 0.3rem 0.65rem !important; font-size: 0.78rem !important; }
                        .messages { padding: 12px 22px 24px 22px !important; }
                        .group-card, .message-card { padding: 20px 24px !important; border-radius: 18px !important; }
                    }
                    .top-chrome {
                        flex: 0 0 auto;
                        position: relative;
                        z-index: 20;
                        background: var(--bg);
                        -webkit-transform: translateZ(0);
                        transform: translateZ(0);
                        -webkit-backface-visibility: hidden;
                        backface-visibility: hidden;
                        isolation: isolate;
                        border: none;
                        border: none;
                        padding: max(6px, env(safe-area-inset-top)) max(14px, env(safe-area-inset-right)) 0 max(14px, env(safe-area-inset-left));
                        touch-action: none;
                    }
                    html.in-gas-frame .top-chrome,
                    html.in-app-webview .top-chrome {
                        padding-top: 4px !important;
                        border: none;
                    }
                    .sticky-header {
                        position: relative;
                        display: flex;
                        flex-wrap: nowrap;
                        direction: ltr;
                        align-items: center;
                        justify-content: space-between;
                        gap: 8px;
                        width: 100%;
                        min-height: 44px;
                        min-width: 0;
                        overflow: hidden;
                        background: var(--bg);
                        padding: 4px 0 6px 0;
                        margin: 0;
                    }
                    .sticky-header h1, .sticky-header .msg-count {
                        min-width: 0;
                        overflow-wrap: anywhere;
                    }
                    .header-actions {
                        display: inline-flex;
                        align-items: center;
                        gap: 6px;
                        flex: 0 0 auto;
                    }
                    .wa-ui-icon {
                        flex-shrink: 0;
                        vertical-align: middle;
                        display: inline-block;
                    }
                    .back-link {
                        display: inline-flex;
                        align-items: center;
                        gap: 4px;
                        flex: 0 0 auto;
                        min-height: 32px;
                        max-width: 48%;
                        padding: 4px 10px 4px 8px;
                        border-radius: var(--radius-pill, 999px);
                        background: var(--accent-soft);
                        border: none;
                        color: var(--accent);
                        text-decoration: none;
                        font-weight: 600;
                        font-size: 0.84rem;
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                        transition: background-color 0.14s ease, border-color 0.14s ease;
                    }
                    .back-link:hover {
                        background: var(--card);
                        border-color: var(--accent);
                        text-decoration: none;
                    }
                    html.in-app-webview .back-link,
                    html.in-app-webview .sticky-header h1,
                    html.in-app-webview .drive-badge {
                        display: none !important;
                    }
                    html.in-app-webview .sticky-header {
                        justify-content: flex-end;
                        padding-top: 2px !important;
                        padding-bottom: 4px !important;
                    }
                    html.in-app-webview .header-actions {
                        margin-left: auto;
                    }
                    .header-search-btn {
                        flex: 0 0 auto;
                        width: 34px;
                        height: 34px;
                        border-radius: 999px;
                        border: none;
                        background: var(--card);
                        color: var(--text);
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        cursor: pointer;
                        padding: 0;
                        position: relative;
                    }
                    .header-search-btn.is-active {
                        background: var(--accent-btn);
                        border-color: var(--accent-btn);
                        color: var(--accent-btn-text, #ffffff);
                    }
                    .header-search-btn.has-filter::after {
                        content: "";
                        position: absolute;
                        top: 3px;
                        right: 3px;
                        width: 7px;
                        height: 7px;
                        border-radius: 50%;
                        background: var(--accent);
                    }
                    .header-search-btn.is-active.has-filter::after {
                        background: var(--accent-btn-text, #ffffff);
                    }
                    .drive-badge {
                        flex: 0 0 auto;
                        color: var(--muted);
                        font-weight: 600;
                        font-size: 0.78rem;
                        white-space: nowrap;
                    }
                    @media (pointer: coarse), (max-width: 699px) {
                        .drive-badge { display: none; }
                    }
                    h1 {
                        margin: 0;
                        font-size: 1rem;
                        font-weight: 600;
                        overflow: hidden;
                        text-overflow: ellipsis;
                        white-space: nowrap;
                        flex: 1 1 0%;
                        min-width: 0;
                        unicode-bidi: plaintext;
                        text-align: left;
                    }
                    .msg-count {
                        flex: 0 0 auto;
                        padding: 3px 9px;
                        border-radius: var(--radius-pill, 999px);
                        background: var(--card);
                        border: none;
                        font-size: 0.75rem;
                        font-weight: 600;
                        color: var(--muted);
                        white-space: nowrap;
                    }
                    .msg-count[hidden] {
                        display: none !important;
                    }
                    .incognito-badge {
                        flex: 0 0 auto;
                        padding: 3px 9px;
                        border-radius: var(--radius-pill, 999px);
                        background: var(--surface-subtle);
                        border: none;
                        font-size: 0.72rem;
                        font-weight: 600;
                        color: var(--muted);
                        white-space: nowrap;
                    }
                    .messages {
                        flex: 1 1 auto;
                        min-height: 0;
                        overflow-y: auto;
                        overflow-x: hidden;
                        -webkit-overflow-scrolling: touch;
                        overscroll-behavior-y: contain;
                        touch-action: pan-y;
                        display: flex;
                        flex-direction: column;
                        direction: ltr;
                        gap: ${themeColors.listGapCss};
                        padding: 8px max(10px, env(safe-area-inset-right)) max(20px, env(safe-area-inset-bottom)) max(10px, env(safe-area-inset-left));
                    }
                    .date-divider {
                        align-self: center;
                        margin: 4px 0 2px 0;
                    }
                    .date-divider span {
                        display: inline-block;
                        background: var(--card);
                        border: none;
                        color: var(--muted);
                        font-size: 0.68rem;
                        font-weight: 600;
                        padding: 2px 9px;
                        border-radius: 999px;
                    }
                    .message-card {
                        display: flex;
                        flex-direction: column;
                        align-self: flex-start;
                        max-width: 84%;
                        min-width: 0;
                        overflow-wrap: anywhere;
                        scroll-margin-top: 18px;
                        background: var(--card);
                        border: none;
                        border-radius: var(--radius-card);
                        border-top-left-radius: 4px;
                        padding: ${themeColors.messageCardPaddingCss};
                        font-size: 0.86rem;
                        line-height: 1.38;
                    }
                    .message-card:target {
                        box-shadow: 0 4px 16px var(--accent-soft);
                    }
                    .message-card.self {
                        align-self: flex-end;
                        background: var(--self-card);
                        border-color: var(--self-border);
                        border-top-left-radius: var(--radius-card);
                        border-top-right-radius: 4px;
                    }
                    .message-card.deleted {
                        border: none;
                        opacity: 0.78;
                    }
                    .message-header {
                        display: contents;
                    }
                    .message-card .sender {
                        order: 0;
                        margin-bottom: 2px;
                    }
                    .message-card.self .sender {
                        display: none;
                    }
                    .message-meta {
                        order: 99;
                        align-self: flex-end;
                        margin-top: 3px;
                        display: inline-flex;
                        align-items: center;
                        gap: 6px;
                        flex-shrink: 0;
                    }
                    .edited-badge {
                        display: inline-flex;
                        align-items: center;
                        padding: 1px 7px;
                        border-radius: 999px;
                        font-size: 0.68rem;
                        font-weight: 600;
                        line-height: 1.35;
                        white-space: nowrap;
                        background: rgba(127, 127, 127, 0.12);
                        color: var(--muted);
                        border: none;
                    }
                    .deleted-badge {
                        display: inline-flex;
                        align-items: center;
                        padding: 1px 7px;
                        border-radius: 999px;
                        font-size: 0.68rem;
                        font-weight: 600;
                        line-height: 1.35;
                        white-space: nowrap;
                        background: rgba(217, 48, 37, 0.12);
                        color: #b3261e;
                        border: none;
                    }
                    @media (prefers-color-scheme: dark) {
                        html:not([data-theme-mode="light"]) .deleted-badge {
                            background: rgba(242, 139, 130, 0.16);
                            color: #f28b82;
                            border-color: rgba(242, 139, 130, 0.38);
                        }
                    }
                    html[data-theme-mode="dark"] .deleted-badge {
                        background: rgba(242, 139, 130, 0.16);
                        color: #f28b82;
                        border-color: rgba(242, 139, 130, 0.38);
                    }
                    .sender { font-weight: 600; color: hsl(var(--sender-hue, 214), var(--sender-sat, ${SenderColorPalette.LIGHT_SATURATION_PERCENT}%), var(--sender-light, ${SenderColorPalette.LIGHT_LIGHTNESS_PERCENT}%)); font-size: 0.80rem; unicode-bidi: plaintext; }
                    .timestamp { font-size: 0.68rem; color: var(--muted); white-space: nowrap; }
                    .quote-box {
                        display: block;
                        text-decoration: none;
                        color: inherit;
                        border: none; box-shadow: inset 3.5px 0 0 hsl(var(--quote-hue, 214), var(--sender-sat, ${SenderColorPalette.LIGHT_SATURATION_PERCENT}%), var(--sender-light, ${SenderColorPalette.LIGHT_LIGHTNESS_PERCENT}%));
                        background: rgba(127, 127, 127, 0.08);
                        border-radius: 8px;
                        padding: 6px 10px;
                        margin-bottom: 7px;
                        min-width: 0;
                        overflow: hidden;
                    }
                    .quote-box.quote-jump {
                        cursor: pointer;
                        -webkit-tap-highlight-color: rgba(26, 115, 232, 0.18);
                        transition: background-color 0.16s ease, transform 0.1s ease;
                    }
                    .quote-box.quote-jump:hover {
                        background: rgba(127, 127, 127, 0.15);
                    }
                    .quote-box.quote-jump:active {
                        transform: scale(0.992);
                    }
                    @keyframes waJumpFlash {
                        0% {
                            box-shadow: 0 0 0 3px var(--accent), 0 0 20px rgba(26, 115, 232, 0.38);
                            border-color: var(--accent);
                            background-color: var(--accent-soft);
                        }
                        65% {
                            box-shadow: 0 0 0 3px var(--accent), 0 0 14px rgba(26, 115, 232, 0.24);
                            border-color: var(--accent);
                            background-color: var(--accent-soft);
                        }
                        100% {
                            box-shadow: none;
                        }
                    }
                    .message-card.msg-jump-highlight {
                        border-color: var(--accent);
                        animation: waJumpFlash 2.4s ease-out;
                    }
                    .pinned-bar {
                        display: flex;
                        align-items: center;
                        gap: 8px;
                        padding: 6px 10px;
                        margin: 2px 0 6px 0;
                        border-radius: 8px;
                        background: var(--card);
                        border: none;
                        border: none; box-shadow: inset 3.5px 0 0 var(--accent);
                        min-width: 0;
                        text-decoration: none;
                        color: inherit;
                    }
                    .pinned-bar.pinned-clickable {
                        cursor: pointer;
                        -webkit-tap-highlight-color: rgba(26, 115, 232, 0.18);
                        transition: background-color 0.16s ease, border-color 0.16s ease;
                    }
                    .pinned-bar.pinned-clickable:hover {
                        border-color: var(--accent);
                    }
                    .pinned-icon {
                        flex-shrink: 0;
                        font-size: 0.92rem;
                        line-height: 1;
                    }
                    .pinned-content {
                        display: flex;
                        flex-direction: row;
                        align-items: baseline;
                        min-width: 0;
                        flex: 1;
                        gap: 6px;
                    }
                    .pinned-label {
                        flex-shrink: 0;
                        font-size: 0.72rem;
                        font-weight: 700;
                        color: var(--accent);
                        text-transform: uppercase;
                        letter-spacing: 0.02em;
                    }
                    .pinned-text {
                        font-size: 0.84rem;
                        color: var(--text);
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                        unicode-bidi: plaintext;
                        text-align: start;
                        min-width: 0;
                        flex: 1;
                    }
                    .filter-toolbar {
                        display: flex;
                        flex-direction: column;
                        gap: 6px;
                        margin: 2px 0 6px 0;
                        padding: 7px 9px;
                        border-radius: var(--radius-card, 12px);
                        background: var(--card);
                        border: none;
                    }
                    .filter-toolbar[hidden] {
                        display: none !important;
                    }
                    .filter-search-wrap {
                        display: flex;
                        align-items: center;
                        gap: 6px;
                    }
                    .filter-input-box {
                        position: relative;
                        display: flex;
                        align-items: center;
                        flex: 1;
                        min-width: 0;
                    }
                    .filter-search-input {
                        width: 100%;
                        min-height: 40px;
                        padding: 8px 40px 8px 14px;
                        border-radius: 999px;
                        border: none;
                        background: var(--bg);
                        color: var(--text);
                        font-family: inherit;
                        font-size: max(16px, 1rem);
                        line-height: 1.3;
                        -webkit-appearance: none;
                        appearance: none;
                        outline: none;
                    }
                    .filter-search-input::-webkit-search-cancel-button,
                    .filter-search-input::-webkit-search-decoration,
                    .filter-search-input::-webkit-search-results-button,
                    .filter-search-input::-webkit-search-results-decoration {
                        -webkit-appearance: none;
                        appearance: none;
                        display: none;
                    }
                    .filter-search-input:focus {
                        border-color: var(--accent);
                    }
                    .filter-close-btn {
                        flex-shrink: 0;
                        border: none;
                        background: var(--accent-soft);
                        color: var(--accent);
                        border-radius: 999px;
                        padding: 6px 12px;
                        font-family: inherit;
                        font-size: 0.8rem;
                        font-weight: 600;
                        cursor: pointer;
                    }
                    .filter-clear-btn {
                        position: absolute;
                        right: 6px;
                        top: 50%;
                        transform: translateY(-50%);
                        width: 26px;
                        height: 26px;
                        margin: 0;
                        box-sizing: border-box;
                        -webkit-appearance: none;
                        appearance: none;
                        border: none;
                        border-radius: 50%;
                        background: var(--surface-subtle);
                        color: var(--text);
                        font-size: 0.92rem;
                        line-height: 0;
                        cursor: pointer;
                        padding: 0;
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                    }
                    .filter-clear-btn[hidden] {
                        display: none !important;
                    }
                    .filter-chips-row {
                        display: flex;
                        flex-wrap: nowrap;
                        overflow-x: auto;
                        -webkit-overflow-scrolling: touch;
                        scrollbar-width: none;
                        align-items: center;
                        gap: 6px;
                        padding-bottom: 2px;
                    }
                    .filter-chips-row::-webkit-scrollbar {
                        display: none;
                    }
                    .filter-chip {
                        flex: 0 0 auto;
                        white-space: nowrap;
                        border: none;
                        background: var(--bg);
                        color: var(--text);
                        border-radius: 999px;
                        padding: 6px 12px;
                        font-family: inherit;
                        font-size: 0.78rem;
                        font-weight: 600;
                        cursor: pointer;
                        transition: background-color 0.14s ease, color 0.14s ease;
                    }
                    .filter-chip:hover:not(.is-active) {
                        border-color: var(--accent-border);
                        background: var(--accent-soft);
                    }
                    .filter-chip.is-active {
                        background: var(--accent-btn);
                        border-color: var(--accent-btn);
                        color: var(--accent-btn-text, #ffffff);
                    }
                    .filter-count-pill {
                        margin-left: auto;
                        font-size: 0.78rem;
                        font-weight: 600;
                        color: var(--muted);
                    }
                    .filter-count-pill[hidden], #wa-filter-empty[hidden] {
                        display: none !important;
                    }
                    .pinned-chevron {
                        flex-shrink: 0;
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        line-height: 1;
                        color: var(--muted);
                    }
                    .pinned-bar.pinned-unarchived {
                        cursor: pointer;
                        opacity: 0.92;
                    }
                    .pinned-unarchived-badge {
                        flex-shrink: 0;
                        font-size: 0.68rem;
                        font-weight: 600;
                        color: var(--muted);
                        background: var(--bg);
                        border: none;
                        border-radius: 999px;
                        padding: 1px 7px;
                    }
                    .quote-box[data-unarchived-jump] {
                        cursor: pointer;
                    }
                    .wa-jump-toast {
                        position: fixed;
                        left: 50%;
                        bottom: max(18px, env(safe-area-inset-bottom));
                        transform: translate(-50%, 16px);
                        background: rgba(24, 24, 27, 0.94);
                        color: #ffffff;
                        font-size: 0.82rem;
                        font-weight: 600;
                        padding: 9px 16px;
                        border-radius: 999px;
                        box-shadow: 0 6px 20px rgba(0, 0, 0, 0.32);
                        z-index: 9998;
                        opacity: 0;
                        pointer-events: none;
                        transition: opacity 0.18s ease, transform 0.18s ease;
                        max-width: min(92vw, 420px);
                        text-align: center;
                    }
                    .wa-jump-toast.is-visible {
                        opacity: 1;
                        transform: translate(-50%, 0);
                    }
                    .wa-contact-card {
                        display: flex;
                        flex-direction: column;
                        gap: 10px;
                        padding: 11px 13px;
                        border-radius: var(--radius-inner);
                        background: var(--surface-subtle);
                        border: none;
                        min-width: min(230px, 100%);
                        max-width: 100%;
                        color: var(--text);
                        text-decoration: none;
                        transition: border-color 0.16s ease, background-color 0.16s ease, transform 0.1s ease;
                    }
                    .wa-contact-card.wa-contact-has-actions:hover {
                        border-color: var(--accent);
                    }
                    .wa-contact-top {
                        display: flex;
                        align-items: center;
                        gap: 11px;
                        min-width: 0;
                        width: 100%;
                    }
                    a.wa-contact-top-link {
                        color: inherit;
                        text-decoration: none;
                        border-radius: 8px;
                        cursor: pointer;
                    }
                    a.wa-contact-top-link:hover .wa-contact-title {
                        color: var(--accent);
                    }
                    .wa-contact-avatar {
                        width: 38px;
                        height: 38px;
                        border-radius: 50%;
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        flex-shrink: 0;
                        background: var(--badge-bg);
                        color: var(--badge-text);
                        border: none;
                    }
                    .wa-contact-meta {
                        display: flex;
                        flex-direction: column;
                        gap: 2px;
                        min-width: 0;
                        flex: 1;
                    }
                    .wa-contact-title {
                        font-size: 0.93rem;
                        font-weight: 700;
                        color: var(--text);
                        unicode-bidi: plaintext;
                        text-align: start;
                        overflow-wrap: anywhere;
                    }
                    .wa-contact-sub {
                        font-size: 0.80rem;
                        color: var(--muted);
                        unicode-bidi: plaintext;
                        text-align: start;
                        overflow-wrap: anywhere;
                    }
                    .wa-contact-actions {
                        display: flex;
                        flex-wrap: wrap;
                        gap: 6px;
                    }
                    .wa-contact-cta {
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        gap: 6px;
                        padding: 7px 14px;
                        border-radius: var(--radius-pill);
                        background: var(--accent-btn);
                        color: var(--accent-btn-text, #ffffff) !important;
                        border: none;
                        font-size: 0.80rem;
                        font-weight: 600;
                        text-decoration: none;
                        text-align: center;
                        cursor: pointer;
                        flex: 1 1 auto;
                        box-sizing: border-box;
                        transition: opacity 0.15s ease, transform 0.1s ease, border-color 0.15s ease;
                    }
                    .wa-contact-cta:hover {
                        opacity: 0.92;
                    }
                    .wa-contact-cta:active {
                        transform: scale(0.985);
                    }
                    .wa-contact-cta-copy {
                        background: var(--card);
                        color: var(--accent) !important;
                        border: none;
                        flex: 0 1 auto;
                        font-family: inherit;
                    }
                    .wa-contact-cta-copy:hover {
                        border-color: var(--accent);
                        background: var(--accent-soft);
                        opacity: 1;
                    }
                    .wa-inline-icon {
                        display: inline-block;
                        vertical-align: -2px;
                        margin-inline-end: 4px;
                    }
                    .wa-event-card {
                        display: flex;
                        flex-direction: column;
                        gap: 7px;
                        padding: 11px 13px;
                        border-radius: var(--radius-inner);
                        background: var(--surface-subtle);
                        border: none;
                        min-width: min(230px, 100%);
                        max-width: 100%;
                    }
                    .wa-event-header {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                    }
                    .wa-event-pill {
                        display: inline-flex;
                        align-items: center;
                        gap: 4px;
                        padding: 2px 9px;
                        border-radius: var(--radius-pill);
                        background: var(--badge-bg);
                        color: var(--badge-text);
                        font-size: 0.72rem;
                        font-weight: 700;
                        text-transform: uppercase;
                        letter-spacing: 0.04em;
                    }
                    .wa-event-title {
                        font-size: 0.96rem;
                        font-weight: 700;
                        color: var(--text);
                        unicode-bidi: plaintext;
                        text-align: start;
                    }
                    .wa-event-datetime,
                    .wa-event-location,
                    .wa-event-desc {
                        font-size: 0.82rem;
                        color: var(--muted);
                        unicode-bidi: plaintext;
                        text-align: start;
                    }
                    .wa-call-card {
                        display: flex;
                        align-items: center;
                        gap: 11px;
                        padding: 10px 13px;
                        border-radius: var(--radius-inner);
                        background: var(--surface-subtle);
                        border: none;
                        min-width: min(210px, 100%);
                    }
                    .wa-call-card.missed {
                        background: var(--danger-soft);
                        border-color: var(--danger-border);
                    }
                    .wa-call-icon {
                        width: 36px;
                        height: 36px;
                        border-radius: 50%;
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        flex-shrink: 0;
                        background: var(--badge-bg);
                        color: var(--badge-text);
                        border: none;
                    }
                    .wa-call-card.missed .wa-call-icon {
                        background: var(--danger);
                        color: #ffffff;
                        border: none;
                    }
                    .wa-call-meta {
                        display: flex;
                        flex-direction: column;
                        gap: 2px;
                        min-width: 0;
                    }
                    .wa-call-title {
                        font-size: 0.92rem;
                        font-weight: 600;
                        color: var(--text);
                    }
                    .wa-call-sub {
                        font-size: 0.78rem;
                        color: var(--muted);
                        unicode-bidi: plaintext;
                        text-align: start;
                    }
                    .quote-sender {
                        font-size: 0.78rem;
                        font-weight: 700;
                        color: hsl(var(--quote-hue, 214), var(--sender-sat, ${SenderColorPalette.LIGHT_SATURATION_PERCENT}%), var(--sender-light, ${SenderColorPalette.LIGHT_LIGHTNESS_PERCENT}%));
                        margin-bottom: 2px;
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                        unicode-bidi: plaintext;
                        text-align: start;
                    }
                    .quote-text {
                        font-size: 0.84rem;
                        color: var(--muted);
                        display: -webkit-box;
                        -webkit-line-clamp: 3;
                        -webkit-box-orient: vertical;
                        overflow: hidden;
                        text-overflow: ellipsis;
                        overflow-wrap: anywhere;
                        unicode-bidi: plaintext;
                        text-align: start;
                    }
                    .message-body {
                        font-size: 0.96rem;
                        word-wrap: break-word;
                        overflow-wrap: anywhere;
                        unicode-bidi: plaintext;
                        text-align: start;
                    }
                    .message-card.deleted .message-body {
                        color: var(--muted);
                        text-decoration: line-through;
                    }
                    .message-card.deleted .message-body .msg-link {
                        text-decoration: line-through underline;
                    }
                    .msg-link {
                        color: var(--accent);
                        text-decoration: underline;
                        overflow-wrap: anywhere;
                        word-break: break-word;
                    }
                    .wa-mention {
                        display: inline;
                        padding: 0 4px;
                        border-radius: 5px;
                        background: var(--accent-soft);
                        color: var(--accent);
                        font-weight: 600;
                    }
                    .maps-actions {
                        margin-top: 8px;
                        display: flex;
                        flex-wrap: wrap;
                        gap: 8px;
                    }
                    .maps-pill-btn {
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        gap: 6px;
                        padding: 6px 12px;
                        border-radius: 999px;
                        background: var(--bg);
                        color: var(--accent);
                        border: none;
                        font-size: 0.82rem;
                        font-weight: 600;
                        text-decoration: none;
                        white-space: nowrap;
                    }
                    .maps-pill-btn:hover { opacity: 0.9; }
                    .media-thumb-link {
                        display: inline-block;
                        max-width: 100%;
                        text-decoration: none;
                        border-radius: 10px;
                        overflow: hidden;
                    }
                    .media-thumb-img {
                        display: block;
                        width: auto;
                        max-width: 100%;
                        max-height: 480px;
                        height: auto;
                        border-radius: 10px;
                        border: none;
                    }
                    .media-sticker-item .media-thumb-link {
                        border-radius: 12px;
                        background: transparent;
                    }
                    .media-sticker-item .media-thumb-img {
                        max-width: 156px;
                        max-height: 156px;
                        object-fit: contain;
                        border: none;
                        background: transparent;
                    }
                    .media-thumb-fallback {
                        display: inline-flex;
                        align-items: center;
                        padding: 8px 12px;
                        border-radius: 10px;
                        border: none;
                        background: var(--bg);
                        color: var(--accent);
                        font-size: 0.84rem;
                        font-weight: 600;
                    }
                    .reactions-row {
                        display: flex;
                        flex-wrap: wrap;
                        gap: 6px;
                        margin-top: 7px;
                    }
                    .reaction-pill {
                        display: inline-flex;
                        align-items: center;
                        gap: 4px;
                        padding: 2px 8px;
                        border-radius: 999px;
                        background: var(--card);
                        border: none;
                        box-shadow: 0 1px 2px rgba(0, 0, 0, 0.08);
                        font-size: 0.82rem;
                        line-height: 1.3;
                        color: var(--text);
                        white-space: nowrap;
                    }
                    .media-list {
                        margin-top: 8px;
                        display: flex;
                        flex-direction: column;
                        gap: 8px;
                        min-width: 0;
                        max-width: 100%;
                    }
                    .media-album-wrap {
                        display: flex;
                        flex-direction: column;
                        gap: 6px;
                        min-width: 0;
                        max-width: 100%;
                    }
                    .media-album-header {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 8px;
                        font-size: 0.74rem;
                        color: var(--muted);
                        font-weight: 600;
                        padding: 0 2px;
                    }
                    .media-album-hint {
                        display: inline-flex;
                        align-items: center;
                        gap: 4px;
                        font-weight: 500;
                        opacity: 0.85;
                    }
                    .media-album-strip {
                        display: flex;
                        flex-direction: row;
                        flex-wrap: nowrap;
                        gap: 8px;
                        overflow-x: auto;
                        overflow-y: hidden;
                        scroll-snap-type: x mandatory;
                        scroll-padding-inline: 2px;
                        -webkit-overflow-scrolling: touch;
                        overscroll-behavior-x: contain;
                        touch-action: pan-x pan-y;
                        padding: 2px 2px 6px 2px;
                        scrollbar-width: thin;
                    }
                    .media-album-slide {
                        flex: 0 0 78%;
                        max-width: 260px;
                        min-width: 168px;
                        scroll-snap-align: start;
                        scroll-snap-stop: normal;
                        position: relative;
                    }
                    .media-album-slide .media-thumb-link {
                        display: block;
                        position: relative;
                        width: 100%;
                        aspect-ratio: 4 / 3;
                        background: var(--surface-subtle);
                        border-radius: 10px;
                        border: none;
                        overflow: hidden;
                    }
                    .media-album-slide .media-thumb-img {
                        width: 100%;
                        height: 100%;
                        max-height: 240px;
                        object-fit: cover;
                        border: none;
                        border-radius: 0;
                    }
                    .media-album-badge {
                        position: absolute;
                        top: 6px;
                        right: 6px;
                        padding: 2px 7px;
                        border-radius: 999px;
                        background: rgba(15, 23, 42, 0.74);
                        color: #ffffff;
                        font-size: 0.70rem;
                        font-weight: 600;
                        line-height: 1.3;
                        pointer-events: none;
                    }
                    .media-drive-card {
                        display: flex;
                        flex-direction: column;
                        gap: 7px;
                        padding: 11px 13px;
                        border-radius: var(--radius-inner);
                        border: none;
                        background: var(--surface-subtle);
                        color: var(--text);
                        min-width: 0;
                        max-width: 100%;
                    }
                    .media-card-type {
                        display: inline-flex;
                        align-self: flex-start;
                        align-items: center;
                        padding: 2px 9px;
                        border-radius: var(--radius-pill);
                        background: var(--badge-bg);
                        color: var(--badge-text);
                        font-size: 0.72rem;
                        font-weight: 700;
                        text-transform: uppercase;
                        letter-spacing: 0.03em;
                    }
                    .media-card-name {
                        font-size: 0.92rem;
                        font-weight: 600;
                        color: var(--text);
                        overflow-wrap: anywhere;
                        word-break: break-word;
                        unicode-bidi: plaintext;
                    }
                    .media-card-actions {
                        display: flex;
                        flex-wrap: wrap;
                        gap: 8px;
                        margin-top: 2px;
                    }
                    .media-btn,
                    .media-folder-btn {
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        padding: 7px 14px;
                        border-radius: var(--radius-pill);
                        font-size: 0.80rem;
                        font-weight: 600;
                        text-decoration: none;
                        cursor: pointer;
                        white-space: nowrap;
                        transition: opacity 0.15s ease, border-color 0.15s ease;
                    }
                    .media-btn {
                        background: var(--accent-btn);
                        color: var(--accent-btn-text, #ffffff);
                        border: none;
                    }
                    .media-folder-btn {
                        background: var(--card);
                        color: var(--accent);
                        border: none;
                    }
                    .media-btn:hover,
                    .media-folder-btn:hover {
                        opacity: 0.9;
                    }
                    .media-drive-card-pending {
                        border: none;
                        opacity: 0.94;
                    }
                    .media-card-meta {
                        display: block;
                        font-size: 0.78rem;
                        color: var(--muted);
                        margin-top: 2px;
                    }
                    .media-card-pending-badge {
                        display: inline-flex;
                        align-self: flex-start;
                        margin-top: 4px;
                        padding: 2px 9px;
                        border-radius: var(--radius-pill);
                        font-size: 0.72rem;
                        font-weight: 600;
                        background: var(--card);
                        border: none;
                        color: var(--muted);
                    }
                    .wa-voice-card {
                        display: flex;
                        flex-direction: column;
                        gap: 8px;
                        padding: 11px 13px;
                        border-radius: var(--radius-inner);
                        background: var(--surface-subtle);
                        border: none;
                        min-width: min(220px, 100%);
                        width: 100%;
                        max-width: 100%;
                        cursor: pointer;
                        transition: border-color 0.16s ease, background-color 0.16s ease;
                    }
                    .wa-voice-card:hover {
                        border-color: var(--accent);
                        background: var(--accent-soft);
                    }
                    .wa-voice-main {
                        display: flex;
                        align-items: center;
                        gap: 11px;
                        min-width: 0;
                    }
                    .media-btn.wa-voice-play-btn {
                        width: 40px;
                        height: 40px;
                        min-width: 40px;
                        padding: 0;
                        border-radius: 50%;
                        background: var(--accent-btn);
                        border: none;
                        color: var(--accent-btn-text, #ffffff);
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        flex-shrink: 0;
                        box-shadow: 0 1px 3px rgba(0, 0, 0, 0.16);
                    }
                    .wa-voice-play-icon {
                        font-size: 0.95rem;
                        line-height: 1;
                        margin-left: 2px;
                    }
                    .wa-voice-track {
                        display: flex;
                        flex-direction: column;
                        gap: 5px;
                        flex: 1;
                        min-width: 0;
                    }
                    .wa-voice-wave {
                        display: flex;
                        align-items: center;
                        gap: 2.5px;
                        height: 22px;
                        overflow: hidden;
                    }
                    .wa-voice-bar {
                        flex: 1 1 3px;
                        min-width: 2px;
                        max-width: 5px;
                        border-radius: 999px;
                        background: var(--accent-track);
                    }
                    .wa-voice-bar.played {
                        background: var(--accent);
                    }
                    .wa-voice-meta {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 8px;
                        flex-wrap: wrap;
                        min-width: 0;
                    }
                    .wa-voice-badge {
                        display: inline-flex;
                        align-items: center;
                        padding: 2px 8px;
                        border-radius: var(--radius-pill);
                        background: var(--badge-bg);
                        color: var(--badge-text);
                        font-size: 0.72rem;
                        font-weight: 700;
                        white-space: nowrap;
                    }
                    .wa-voice-name {
                        font-size: 0.78rem;
                        font-weight: 500;
                        color: var(--muted);
                        overflow: hidden;
                        text-overflow: ellipsis;
                        white-space: nowrap;
                        max-width: 100%;
                    }
                    .wa-voice-footer {
                        display: flex;
                        align-items: center;
                        justify-content: flex-end;
                        gap: 8px;
                    }
                    .wa-poll-card {
                        --poll-accent: var(--accent);
                        display: flex;
                        flex-direction: column;
                        gap: 10px;
                        padding: 16px 17px 15px 17px;
                        border-radius: var(--radius-inner);
                        background: var(--surface-subtle);
                        border: none;
                        min-width: min(285px, 100%);
                        width: 100%;
                        max-width: 100%;
                    }
                    .wa-poll-header {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 8px;
                    }
                    .wa-poll-pill {
                        display: inline-flex;
                        align-items: center;
                        gap: 4px;
                        padding: 3px 10px;
                        border-radius: var(--radius-pill);
                        background: var(--badge-bg);
                        color: var(--badge-text);
                        font-size: 0.76rem;
                        font-weight: 700;
                        text-transform: uppercase;
                        letter-spacing: 0.04em;
                    }
                    .wa-poll-total {
                        font-size: 0.80rem;
                        color: var(--muted);
                        font-weight: 500;
                    }
                    .wa-poll-question {
                        font-size: 1.08rem;
                        font-weight: 700;
                        color: var(--text);
                        line-height: 1.35;
                        unicode-bidi: plaintext;
                        text-align: start;
                    }
                    .wa-poll-subtitle {
                        font-size: 0.80rem;
                        color: var(--muted);
                        margin-top: -3px;
                    }
                    .wa-poll-options {
                        display: flex;
                        flex-direction: column;
                        gap: 9px;
                    }
                    .wa-poll-option {
                        display: flex;
                        flex-direction: column;
                        gap: 6px;
                        padding: 9px 11px;
                        border-radius: 11px;
                        transition: background-color 0.15s ease;
                    }
                    .wa-poll-option.selected {
                        background: var(--accent-soft);
                    }
                    .wa-poll-option-row {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 8px;
                    }
                    .wa-poll-opt-label {
                        display: inline-flex;
                        align-items: center;
                        gap: 10px;
                        font-size: 0.96rem;
                        font-weight: 500;
                        color: var(--text);
                        unicode-bidi: plaintext;
                        text-align: start;
                        flex: 1;
                        min-width: 0;
                    }
                    .wa-poll-opt-text {
                        min-width: 0;
                        overflow-wrap: anywhere;
                    }
                    .wa-poll-option.selected .wa-poll-opt-label {
                        font-weight: 700;
                    }
                    .wa-poll-radio {
                        width: 22px;
                        height: 22px;
                        min-width: 22px;
                        border-radius: 50%;
                        border: none;
                        opacity: 0.82;
                        box-sizing: border-box;
                        flex-shrink: 0;
                    }
                    .wa-poll-check {
                        width: 22px;
                        height: 22px;
                        min-width: 22px;
                        border-radius: 50%;
                        background: var(--accent-btn);
                        color: var(--accent-btn-text, #ffffff);
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        flex-shrink: 0;
                    }
                    .wa-poll-opt-votes {
                        font-size: 0.82rem;
                        font-weight: 600;
                        color: var(--muted);
                        white-space: nowrap;
                        font-variant-numeric: tabular-nums;
                    }
                    .wa-poll-option.selected .wa-poll-opt-votes {
                        color: var(--poll-accent);
                    }
                    .wa-poll-bar-bg {
                        margin-inline-start: 32px;
                        height: 9px;
                        border-radius: 999px;
                        background: var(--accent-track);
                        overflow: hidden;
                    }
                    .wa-poll-bar-fill {
                        height: 100%;
                        border-radius: 999px;
                        background: var(--accent-btn);
                        transition: width 0.2s ease;
                    }
                    .wa-poll-empty {
                        font-size: 0.86rem;
                        color: var(--muted);
                        font-style: italic;
                    }
                    .wa-location-card {
                        display: flex;
                        flex-direction: column;
                        width: min(100%, 300px);
                        margin-top: 4px;
                        border-radius: var(--radius-inner);
                        border: none;
                        background: var(--surface-subtle);
                        color: var(--text);
                        overflow: hidden;
                        text-decoration: none;
                        cursor: pointer;
                        transition: border-color 0.16s ease, transform 0.1s ease;
                    }
                    .wa-location-live-badge {
                        position: absolute;
                        top: 8px;
                        left: 8px;
                        padding: 2px 8px;
                        border-radius: 999px;
                        background: #dc2626;
                        color: #ffffff;
                        font-size: 0.68rem;
                        font-weight: 800;
                        letter-spacing: 0.05em;
                        box-shadow: 0 2px 6px rgba(0, 0, 0, 0.25);
                    }
                    .wa-location-card:hover {
                        border-color: var(--accent);
                    }
                    .wa-location-card:active {
                        transform: scale(0.992);
                    }
                    .wa-location-map-preview {
                        position: relative;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        width: 100%;
                        height: 108px;
                        background: var(--map-bg);
                        overflow: hidden;
                        border: none;
                    }
                    .wa-location-grid {
                        width: 100%;
                        height: 100%;
                        display: block;
                    }
                    .wa-location-pin {
                        position: absolute;
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        width: 36px;
                        height: 36px;
                        border-radius: 50%;
                        background: var(--accent-btn);
                        color: var(--accent-btn-text, #ffffff);
                        box-shadow: 0 3px 12px rgba(0, 0, 0, 0.30);
                    }
                    .wa-location-footer {
                        display: flex;
                        flex-direction: column;
                        gap: 9px;
                        padding: 11px 13px;
                        background: var(--surface-subtle);
                    }
                    .wa-location-meta {
                        display: flex;
                        flex-direction: column;
                        gap: 3px;
                        min-width: 0;
                        width: 100%;
                    }
                    .wa-location-title {
                        font-size: 0.93rem;
                        font-weight: 700;
                        color: var(--text);
                        word-break: break-word;
                        line-height: 1.3;
                    }
                    .wa-location-subtitle {
                        font-size: 0.80rem;
                        color: var(--muted);
                        word-break: break-word;
                        line-height: 1.25;
                    }
                    .wa-location-cta {
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        gap: 6px;
                        padding: 7px 14px;
                        border-radius: var(--radius-pill);
                        background: var(--accent-btn);
                        color: var(--accent-btn-text, #ffffff) !important;
                        border: none;
                        font-size: 0.80rem;
                        font-weight: 600;
                        text-align: center;
                        width: 100%;
                        box-sizing: border-box;
                    }
                    .location-shared-card {
                        display: inline-flex;
                        align-items: center;
                        gap: 6px;
                        margin-top: 2px;
                        padding: 6px 12px;
                        border-radius: var(--radius-pill);
                        border: none;
                        background: var(--surface-subtle);
                        color: var(--accent);
                        font-size: 0.84rem;
                        font-weight: 600;
                        text-decoration: none;
                        cursor: pointer;
                        transition: border-color 0.16s ease, background 0.16s ease;
                    }
                    .location-shared-card:hover {
                        border-color: var(--accent);
                        background: var(--card);
                    }
                    .location-shared-action {
                        font-size: 0.78rem;
                        opacity: 0.85;
                    }
                    .location-shared-static {
                        color: var(--text);
                        font-weight: 500;
                        cursor: default;
                    }
                    .location-shared-static:hover {
                        background: var(--bg);
                    }
                    .empty-state {
                        background: var(--card);
                        border: none;
                        border-radius: var(--radius-card);
                        padding: 24px;
                        text-align: center;
                        color: var(--muted);
                    }
                    .media-lightbox {
                        position: fixed;
                        inset: 0;
                        z-index: 9999;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        padding: max(14px, env(safe-area-inset-top)) max(14px, env(safe-area-inset-right)) max(18px, env(safe-area-inset-bottom)) max(14px, env(safe-area-inset-left));
                    }
                    .media-lightbox[hidden] {
                        display: none !important;
                    }
                    .media-lightbox-backdrop {
                        position: absolute;
                        inset: 0;
                        background: rgba(0, 0, 0, 0.84);
                    }
                    .media-lightbox-panel {
                        position: relative;
                        z-index: 1;
                        width: min(96vw, 880px);
                        max-height: 92vh;
                        display: flex;
                        flex-direction: column;
                        gap: 10px;
                        background: var(--card);
                        color: var(--text);
                        border: none;
                        border-radius: 14px;
                        padding: 12px;
                        box-shadow: 0 18px 48px rgba(0, 0, 0, 0.45);
                    }
                    .media-lightbox-header {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 10px;
                        min-width: 0;
                    }
                    .media-lightbox-title {
                        font-size: 0.92rem;
                        font-weight: 600;
                        overflow: hidden;
                        text-overflow: ellipsis;
                        white-space: nowrap;
                        flex: 1;
                        min-width: 0;
                    }
                    .media-lightbox-stage {
                        flex: 1;
                        min-height: 160px;
                        max-height: 74vh;
                        display: flex;
                        flex-direction: column;
                        align-items: center;
                        justify-content: center;
                        overflow: auto;
                        background: rgba(0, 0, 0, 0.25);
                        border-radius: 10px;
                        padding: 8px;
                    }
                    .media-lightbox-img {
                        max-width: 100%;
                        max-height: 70vh;
                        object-fit: contain;
                        border-radius: 8px;
                        display: block;
                        cursor: zoom-in;
                        transition: width 0.16s ease;
                    }
                    .media-lightbox-img.is-zoomed {
                        max-width: none;
                        max-height: none;
                        width: 210%;
                        cursor: zoom-out;
                    }
                    .media-lightbox-video {
                        width: 100%;
                        max-height: 70vh;
                        border-radius: 8px;
                        background: #000000;
                    }
                    .media-lightbox-audio {
                        width: 100%;
                        max-width: 460px;
                        margin: 18px 0;
                    }
                    .media-lightbox-iframe {
                        width: 100%;
                        height: min(68vh, 560px);
                        border: none;
                        border-radius: 8px;
                        background: #000000;
                    }
                    .media-lightbox-doc-note {
                        text-align: center;
                        padding: 18px 12px;
                        font-size: 0.92rem;
                        color: var(--text);
                    }
                    .media-lightbox-actions {
                        display: flex;
                        flex-wrap: wrap;
                        justify-content: flex-end;
                        gap: 8px;
                    }
                    .media-lightbox-btn {
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        padding: 8px 16px;
                        border-radius: var(--radius-pill);
                        font-size: 0.86rem;
                        font-weight: 600;
                        text-decoration: none;
                        cursor: pointer;
                        border: none;
                        background: var(--accent-btn);
                        color: var(--accent-btn-text, #ffffff);
                    }
                    .media-lightbox-btn.secondary {
                        background: transparent;
                        color: var(--text);
                        border-color: var(--border);
                    }
                    .media-lightbox-btn:disabled {
                        opacity: 0.42;
                        cursor: default;
                    }
                    *, *::before, *::after { border: none !important; outline: none !important; }
                    .top-chrome { box-shadow: 0 1px 4px rgba(0, 0, 0, 0.06); }
                    .sticky-header { min-height: 52px; padding: 6px 0; }
                    .sticky-header h1 { font-size: 1.05rem; font-weight: 700; letter-spacing: -0.01em; }
                    .messages {
                        padding: 12px max(12px, env(safe-area-inset-right)) max(26px, env(safe-area-inset-bottom)) max(12px, env(safe-area-inset-left));
                        gap: 7px;
                        background-image: radial-gradient(rgba(127, 127, 127, 0.08) 1px, transparent 1px);
                        background-size: 20px 20px;
                    }
                    .message-card {
                        max-width: 82%;
                        padding: 9px 13px 8px 13px;
                        font-size: 0.92rem;
                        line-height: 1.44;
                        border-radius: 18px 18px 18px 5px;
                        box-shadow: 0 1px 3px rgba(0, 0, 0, 0.09);
                    }
                    .message-card.self {
                        border-radius: 18px 18px 5px 18px;
                        box-shadow: 0 1px 4px rgba(0, 0, 0, 0.12);
                    }
                    .message-header { margin-bottom: 3px; gap: 8px; }
                    .reaction-pill { border-radius: 999px; padding: 2px 8px; box-shadow: 0 1px 4px rgba(0, 0, 0, 0.14); }
                    .media-thumb-img { border-radius: 12px; }
                    .date-divider { margin: 8px 0 4px 0; }
                    .date-divider span { padding: 4px 13px; font-size: 0.72rem; box-shadow: 0 1px 3px rgba(0, 0, 0, 0.10); }
                </style>
            </head>
            <body>
                <div class="container chat-shell">
                    <div id="top-chrome" class="top-chrome">
                        <header class="sticky-header">
                            $headerLeadingHtml
                            <h1 dir="auto">${escapeHtml(groupName)}</h1>
                            <div class="header-actions">
                                $headerIncognitoBadgeHtml
                                $headerDriveBadgeHtml
                                $msgCountHtml
                                <button type="button" id="wa-search-toggle" class="header-search-btn" aria-expanded="false" aria-controls="wa-filter-bar" aria-label="Search and filter messages" title="Search &amp; filter">
                                    <svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true"><path d="M15.5 14h-.79l-.28-.27A6.471 6.471 0 0 0 16 9.5 6.5 6.5 0 1 0 9.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19l-4.99-5zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14z" fill="currentColor"/></svg>
                                </button>
                            </div>
                        </header>
                        $pinnedBannerHtml
                        <div class="filter-toolbar" id="wa-filter-bar" role="search" hidden>
                            <div class="filter-search-wrap">
                                <div class="filter-input-box">
                                    <input type="search" id="wa-search-input" class="filter-search-input" placeholder="Search messages, senders, files..." aria-label="Search messages">
                                    <button type="button" id="wa-search-clear" class="filter-clear-btn" aria-label="Clear search" hidden><svg viewBox="0 0 24 24" width="13" height="13" aria-hidden="true"><path d="M19 6.41L17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z" fill="currentColor"/></svg></button>
                                </div>
                                <button type="button" id="wa-drawer-close" class="filter-close-btn" aria-label="Close search">Done</button>
                            </div>
                            <div class="filter-chips-row" role="tablist" aria-label="Filter messages by type">
                                <button type="button" class="filter-chip is-active" data-filter="all" aria-pressed="true">All</button>
                                <button type="button" class="filter-chip" data-filter="photos" aria-pressed="false">Photos</button>
                                <button type="button" class="filter-chip" data-filter="voice" aria-pressed="false">Voice</button>
                                <button type="button" class="filter-chip" data-filter="docs" aria-pressed="false">Files &amp; Docs</button>
                                <button type="button" class="filter-chip" data-filter="links" aria-pressed="false">Links</button>
                                <button type="button" class="filter-chip" data-filter="locations" aria-pressed="false">Locations</button>
                                <button type="button" class="filter-chip" data-filter="mentions" aria-pressed="false">Mentions</button>
                                <span id="wa-filter-count" class="filter-count-pill" hidden></span>
                            </div>
                        </div>
                    </div>
                    <main id="messages-scroll" class="messages" data-wa-newest-first="1" data-group-folder="${escapeHtml(groupFolderName)}" data-generated-day="$targetDate"$incognitoDataAttr>
                        $messagesHtml
                        <div id="wa-filter-empty" class="empty-state" hidden><p>No matching messages found.</p></div>
                    </main>
                </div>
                <div id="media-lightbox" class="media-lightbox" role="dialog" aria-modal="true" hidden>
                    <div class="media-lightbox-backdrop" data-lightbox-close="1"></div>
                    <div class="media-lightbox-panel">
                        <div class="media-lightbox-header">
                            <span id="media-lightbox-title" class="media-lightbox-title" dir="auto">Media Preview</span>
                            <button type="button" id="media-lightbox-close" class="media-lightbox-btn secondary" data-lightbox-close="1">Close</button>
                        </div>
                        <div id="media-lightbox-stage" class="media-lightbox-stage"></div>
                        <div id="media-lightbox-actions" class="media-lightbox-actions"></div>
                    </div>
                </div>
                <script type="text/javascript">
                    (function() {
                        if (window.WADriveBridge) {
                            document.documentElement.classList.add('in-app-webview');
                        }
                        try {
                            if (window.self !== window.top) {
                                document.documentElement.classList.add('in-gas-frame');
                            }
                        } catch (e) {
                            document.documentElement.classList.add('in-gas-frame');
                        }
                        ${buildLocalFileRewriteJs("                        ")}
                        ${buildMediaLightboxJs("                        ")}
                        ${buildTodayCountRefreshJs("                        ")}
                        ${buildScrollGuardJs("                        ")}
                        ${buildMessagesInteractiveJs("                        ")}
                        if (typeof window.__waInitMessagesView === 'function') {
                            window.__waInitMessagesView();
                        }
                        if (typeof window.__waInstallScrollGuard === 'function') {
                            window.__waInstallScrollGuard();
                        }
                    })();
                </script>
            </body>
            </html>
        """.trimIndent()
    }

    private fun collapseSameMinuteSenderConflicts(messages: List<CapturedMessage>): List<CapturedMessage> {
        if (messages.size < 2) return messages
        val out = ArrayList<CapturedMessage>(messages.size)
        for (msg in messages) {
            val normBody = msg.messageText.trim()
            if (normBody.isEmpty() || msg.attachments.isNotEmpty()) {
                out.add(msg)
                continue
            }
            val msgMinute = msg.timestamp / 60_000L
            val msgIsYou = msg.senderName.equals("You", ignoreCase = true)
            val msgSenderBase = msg.senderName.trim().removePrefix("~").trim().trimEnd('…', '.').trim()

            var mergedIdx = -1
            for (i in (out.size - 1) downTo maxOf(0, out.size - 6)) {
                val prev = out[i]
                if (prev.attachments.isNotEmpty()) continue
                if (kotlin.math.abs(prev.timestamp / 60_000L - msgMinute) > 1L) continue
                if (!prev.messageText.trim().equals(normBody, ignoreCase = false)) continue

                val prevIsYou = prev.senderName.equals("You", ignoreCase = true)
                val prevSenderBase = prev.senderName.trim().removePrefix("~").trim().trimEnd('…', '.').trim()

                // Case 1: Same-minute Contact vs "You" duplicate (e.g., "Mom: שכחתי" + "You: שכחתי") -> keep "You"
                if (prevIsYou != msgIsYou) {
                    if (msgIsYou) out[i] = msg
                    mergedIdx = i
                    break
                }
                // Case 2: Same-minute truncated sender duplicate (e.g., "~ 🎨Itay_Ben_Hamo…" vs "~ 🎨Itay_Ben_Hamo🦚")
                if (prevSenderBase.isNotEmpty() && msgSenderBase.isNotEmpty() &&
                    (prevSenderBase.startsWith(msgSenderBase, ignoreCase = true) ||
                        msgSenderBase.startsWith(prevSenderBase, ignoreCase = true))
                ) {
                    if (msg.senderName.length > prev.senderName.length && !msg.senderName.endsWith("…")) {
                        out[i] = msg
                    }
                    mergedIdx = i
                    break
                }
            }
            if (mergedIdx < 0) {
                out.add(msg)
            }
        }
        return out
    }
}

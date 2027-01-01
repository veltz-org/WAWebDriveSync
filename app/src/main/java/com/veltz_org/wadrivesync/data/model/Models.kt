package com.veltz_org.wadrivesync.data.model

import androidx.compose.runtime.Immutable
import java.security.MessageDigest
import java.text.BreakIterator
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

enum class AppThemeMode(val prefValue: String, val label: String) {
    SYSTEM("system", "Device Default"),
    DARK("dark", "Dark"),
    LIGHT("light", "Light");

    companion object {
        fun fromPref(raw: String?): AppThemeMode {
            val trimmed = raw?.trim().orEmpty()
            return entries.firstOrNull { it.prefValue.equals(trimmed, ignoreCase = true) } ?: SYSTEM
        }
    }
}

enum class AppAccentPreset(
    val prefValue: String,
    val label: String,
    val lightSwatchArgb: Long,
    val darkSwatchArgb: Long
) {
    DEFAULT("default", "Default", 0xFF0B6E5BL, 0xFF56D8BCL),
    OCEAN("ocean", "Ocean", 0xFF1A73E8L, 0xFF60A5FAL),
    INDIGO("indigo", "Indigo", 0xFF4F46E5L, 0xFF818CF8L),
    AMBER("amber", "Amber", 0xFFB45309L, 0xFFFBBF24L),
    ROSE("rose", "Rose", 0xFFBE123CL, 0xFFFB7185L),
    WHATSAPP("whatsapp", "WhatsApp", 0xFF00A884L, 0xFF00A884L);

    companion object {
        fun fromPref(raw: String?): AppAccentPreset {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.equals("black_white", ignoreCase = true)) {
                return WHATSAPP
            }
            return entries.firstOrNull { it.prefValue.equals(trimmed, ignoreCase = true) } ?: DEFAULT
        }
    }
}

enum class AppDensity(val prefValue: String, val label: String) {
    COMPACT("compact", "Compact"),
    COMFORTABLE("comfortable", "Comfortable");

    companion object {
        fun fromPref(raw: String?): AppDensity {
            val trimmed = raw?.trim().orEmpty()
            return entries.firstOrNull { it.prefValue.equals(trimmed, ignoreCase = true) } ?: COMFORTABLE
        }
    }
}

enum class AppFontScale(val prefValue: String, val label: String, val scaleFactor: Float) {
    SMALL("small", "Small", 0.92f),
    NORMAL("normal", "Normal", 1.0f),
    LARGE("large", "Large", 1.12f);

    companion object {
        fun fromPref(raw: String?): AppFontScale {
            val trimmed = raw?.trim().orEmpty()
            return entries.firstOrNull { it.prefValue.equals(trimmed, ignoreCase = true) } ?: NORMAL
        }
    }
}

enum class AppBubbleStyle(val prefValue: String, val label: String) {
    ROUNDED("rounded", "Rounded"),
    MINIMAL("minimal", "Minimal"),
    OUTLINED("outlined", "Outlined");

    companion object {
        fun fromPref(raw: String?): AppBubbleStyle {
            val trimmed = raw?.trim().orEmpty()
            return entries.firstOrNull { it.prefValue.equals(trimmed, ignoreCase = true) } ?: ROUNDED
        }
    }
}

enum class AppTimeFormat(val prefValue: String, val label: String) {
    HOUR_24("24h", "24-hour"),
    HOUR_12("12h", "12-hour");

    companion object {
        fun fromPref(raw: String?): AppTimeFormat {
            val trimmed = raw?.trim().orEmpty()
            return entries.firstOrNull { it.prefValue.equals(trimmed, ignoreCase = true) } ?: HOUR_24
        }
    }
}

enum class AppDateFormat(val prefValue: String, val label: String) {
    DMY("dmy", "DD.MM.YY"),
    MDY("mdy", "MM/DD/YY");

    companion object {
        fun fromPref(raw: String?): AppDateFormat {
            val trimmed = raw?.trim().orEmpty()
            return entries.firstOrNull { it.prefValue.equals(trimmed, ignoreCase = true) } ?: DMY
        }
    }
}

@Immutable
data class ColorThemePreset(
    val id: String,
    val label: String,
    val accentHex: String
)

enum class ColorTargetRole(val label: String, val shortLabel: String) {
    BACKGROUND("Background", "BG"),
    CARD("Boxes / Cards", "Boxes"),
    ACCENT("Buttons / Accent", "Accent"),
    TEXT("Text / Highlights", "Text")
}

@Immutable
data class CustomPaletteContrastReport(
    val effectiveBgHex: String,
    val effectiveCardHex: String,
    val effectiveAccentHex: String,
    val effectiveAccentBtnTextHex: String,
    val effectiveTextHex: String,
    val effectiveMutedHex: String,
    val effectiveBorderHex: String,
    val textOnBgRatio: Double,
    val textOnCardRatio: Double,
    val accentOnBgRatio: Double,
    val accentOnCardRatio: Double,
    val blockingReason: String?
) {
    val isReadable: Boolean
        get() = blockingReason == null
}

@Immutable
data class ResolvedCustomPalette(
    val bgHex: String,
    val cardHex: String,
    val surfaceSubtleHex: String,
    val selfCardHex: String,
    val selfBorderHex: String,
    val textHex: String,
    val mutedHex: String,
    val accentHex: String,
    val accentBtnTextHex: String,
    val borderHex: String
)

object AppearanceContrastGuard {
    const val MIN_TEXT_CONTRAST = 4.5
    const val MIN_ACCENT_CONTRAST = 2.5

    fun parseRgb(hex: String?): Triple<Int, Int, Int>? {
        val norm = AppearanceConfig.normalizeCustomAccentHex(hex) ?: return null
        val rgb = norm.substring(1).toIntOrNull(16) ?: return null
        return Triple((rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF)
    }

    fun formatHex(r: Int, g: Int, b: Int): String =
        "#%02X%02X%02X".format(Locale.US, r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))

    fun blendHex(hexA: String, hexB: String, t: Double): String {
        val (r1, g1, b1) = parseRgb(hexA) ?: return hexA
        val (r2, g2, b2) = parseRgb(hexB) ?: return hexB
        val cl = t.coerceIn(0.0, 1.0)
        val inv = 1.0 - cl
        return formatHex(
            (r1 * inv + r2 * cl).toInt(),
            (g1 * inv + g2 * cl).toInt(),
            (b1 * inv + b2 * cl).toInt()
        )
    }

    fun relativeLuminance(hex: String): Double {
        val (r, g, b) = parseRgb(hex) ?: return 0.5
        fun linear(c: Int): Double {
            val v = c / 255.0
            return if (v <= 0.03928) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)
    }

    fun contrastRatio(hexA: String, hexB: String): Double {
        val l1 = relativeLuminance(hexA)
        val l2 = relativeLuminance(hexB)
        val hi = maxOf(l1, l2)
        val lo = minOf(l1, l2)
        return (hi + 0.05) / (lo + 0.05)
    }

    fun rgbToHsv(hex: String): Triple<Float, Float, Float> {
        val (rInt, gInt, bInt) = parseRgb(hex) ?: return Triple(168f, 0.75f, 0.55f)
        val r = rInt / 255f
        val g = gInt / 255f
        val b = bInt / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val delta = max - min
        val hue = when {
            delta < 1e-5f -> 0f
            max == r -> 60f * (((g - b) / delta) % 6f)
            max == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }
        val sat = if (max < 1e-5f) 0f else (delta / max).coerceIn(0f, 1f)
        val value = max.coerceIn(0f, 1f)
        return Triple(hue, sat, value)
    }

    fun hsvToHex(hueDeg: Float, saturation: Float, value: Float): String {
        val h = ((hueDeg % 360f) + 360f) % 360f
        val s = saturation.coerceIn(0f, 1f)
        val v = value.coerceIn(0f, 1f)
        val c = v * s
        val x = c * (1f - kotlin.math.abs((h / 60f) % 2f - 1f))
        val m = v - c
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return formatHex(
            kotlin.math.round((r1 + m) * 255f).toInt(),
            kotlin.math.round((g1 + m) * 255f).toInt(),
            kotlin.math.round((b1 + m) * 255f).toInt()
        )
    }

    private fun bestTextOn(surfaceHex: String): String {
        val darkText = "#0F172A"
        val lightText = "#F8FAFC"
        return if (contrastRatio(darkText, surfaceHex) >= contrastRatio(lightText, surfaceHex)) {
            darkText
        } else {
            lightText
        }
    }

    private fun normalizeNonTextColor(hex: String?, fallback: String): String =
        AppearanceConfig.normalizeCustomAccentHex(hex) ?: fallback

    fun evaluate(
        bgHex: String?,
        cardHex: String?,
        accentHex: String?,
        textHex: String?,
        isDarkBase: Boolean,
        pureBlackOled: Boolean = false
    ): CustomPaletteContrastReport {
        val defaultBg = if (isDarkBase) {
            if (pureBlackOled) "#000000" else "#0F1419"
        } else {
            "#F2F5F9"
        }
        val defaultCard = if (isDarkBase) {
            if (pureBlackOled) "#0B0D12" else "#161C24"
        } else {
            "#FFFFFF"
        }
        val defaultAccent = if (isDarkBase) "#56D8BC" else "#0B6E5B"

        val normBg = AppearanceConfig.normalizeCustomAccentHex(bgHex)
        val normCard = AppearanceConfig.normalizeCustomAccentHex(cardHex)
        val normAccent = AppearanceConfig.normalizeCustomAccentHex(accentHex)
        val normText = AppearanceConfig.normalizeCustomAccentHex(textHex)

        val effBg = normBg ?: defaultBg
        val effCard = normCard ?: when {
            normBg != null -> {
                val bgLum = relativeLuminance(normBg)
                if (bgLum > 0.5) blendHex(normBg, "#FFFFFF", 0.55)
                else blendHex(normBg, "#FFFFFF", 0.14)
            }
            else -> defaultCard
        }

        val effText = normText ?: run {
            if (normBg != null || normCard != null) {
                val bgChoice = bestTextOn(effBg)
                val cardChoice = bestTextOn(effCard)
                if (bgChoice == cardChoice) {
                    bgChoice
                } else {
                    val dark = "#0F172A"
                    val light = "#F8FAFC"
                    val darkMin = minOf(contrastRatio(dark, effBg), contrastRatio(dark, effCard))
                    val lightMin = minOf(contrastRatio(light, effBg), contrastRatio(light, effCard))
                    if (lightMin >= darkMin) light else dark
                }
            } else {
                if (isDarkBase) "#F5F5F7" else "#0F172A"
            }
        }

        val effAccent = normAccent ?: defaultAccent
        val effBtnText = bestTextOn(effAccent)
        val mutedTarget = if (relativeLuminance(effCard) > 0.4) effCard else effBg
        val effMuted = blendHex(effText, mutedTarget, 0.34)
        val effBorder = if (relativeLuminance(effCard) > 0.45) {
            blendHex(effCard, "#0F172A", 0.18)
        } else {
            blendHex(effCard, "#FFFFFF", 0.22)
        }

        val textOnBg = contrastRatio(effText, effBg)
        val textOnCard = contrastRatio(effText, effCard)
        val accentOnBg = contrastRatio(effAccent, effBg)
        val accentOnCard = contrastRatio(effAccent, effCard)

        val reason = when {
            textOnBg < MIN_TEXT_CONTRAST && textOnCard < MIN_TEXT_CONTRAST ->
                "Text is unreadable on both background (${"%.1f".format(Locale.US, textOnBg)}:1) and boxes (${"%.1f".format(Locale.US, textOnCard)}:1). Need 4.5:1+."
            textOnBg < MIN_TEXT_CONTRAST ->
                "Low contrast between text and background (${"%.1f".format(Locale.US, textOnBg)}:1). Need at least 4.5:1."
            textOnCard < MIN_TEXT_CONTRAST ->
                "Low contrast between text and boxes (${"%.1f".format(Locale.US, textOnCard)}:1). Need at least 4.5:1."
            accentOnBg < MIN_ACCENT_CONTRAST && normAccent != null ->
                "Accent/buttons blend into the background (${"%.1f".format(Locale.US, accentOnBg)}:1). Need 2.5:1+."
            accentOnCard < MIN_ACCENT_CONTRAST && normAccent != null ->
                "Accent/buttons blend into boxes (${"%.1f".format(Locale.US, accentOnCard)}:1). Need 2.5:1+."
            else -> null
        }

        return CustomPaletteContrastReport(
            effectiveBgHex = effBg,
            effectiveCardHex = effCard,
            effectiveAccentHex = effAccent,
            effectiveAccentBtnTextHex = effBtnText,
            effectiveTextHex = effText,
            effectiveMutedHex = effMuted,
            effectiveBorderHex = effBorder,
            textOnBgRatio = textOnBg,
            textOnCardRatio = textOnCard,
            accentOnBgRatio = accentOnBg,
            accentOnCardRatio = accentOnCard,
            blockingReason = reason
        )
    }

    /**
     * Adjusts the brightness of [candidateHex] for [role] so it passes contrast rules when needed.
     */
    fun suggestContrastSafeHex(
        role: ColorTargetRole,
        candidateHex: String,
        bgHex: String?,
        cardHex: String?,
        accentHex: String?,
        textHex: String?,
        isDarkBase: Boolean,
        pureBlackOled: Boolean = false
    ): String {
        val norm = normalizeNonTextColor(candidateHex, "#1A73E8")
        val initial = when (role) {
            ColorTargetRole.BACKGROUND -> evaluate(norm, cardHex, accentHex, textHex, isDarkBase, pureBlackOled)
            ColorTargetRole.CARD -> evaluate(bgHex, norm, accentHex, textHex, isDarkBase, pureBlackOled)
            ColorTargetRole.ACCENT -> evaluate(bgHex, cardHex, norm, textHex, isDarkBase, pureBlackOled)
            ColorTargetRole.TEXT -> evaluate(bgHex, cardHex, accentHex, norm, isDarkBase, pureBlackOled)
        }
        if (initial.isReadable) return norm

        val (h, s, _) = rgbToHsv(norm)
        // Search across lightness/value levels and pick closest value to original that passes
        val (_, _, origV) = rgbToHsv(norm)
        var bestHex: String? = null
        var bestDist = Float.MAX_VALUE
        for (step in 0..20) {
            val v = step / 20f
            val probe = hsvToHex(h, s, v)
            val rep = when (role) {
                ColorTargetRole.BACKGROUND -> evaluate(probe, cardHex, accentHex, textHex, isDarkBase, pureBlackOled)
                ColorTargetRole.CARD -> evaluate(bgHex, probe, accentHex, textHex, isDarkBase, pureBlackOled)
                ColorTargetRole.ACCENT -> evaluate(bgHex, cardHex, probe, textHex, isDarkBase, pureBlackOled)
                ColorTargetRole.TEXT -> evaluate(bgHex, cardHex, accentHex, probe, isDarkBase, pureBlackOled)
            }
            if (rep.isReadable) {
                val dist = kotlin.math.abs(v - origV)
                if (dist < bestDist) {
                    bestDist = dist
                    bestHex = probe
                }
            }
        }
        if (bestHex != null) return bestHex

        // Fallback adjusting saturation downward (towards crisp black/white)
        for (satStep in 0..10) {
            val probeSat = (satStep / 10f) * s
            for (step in listOf(0f, 1f, 0.1f, 0.9f, 0.2f, 0.8f)) {
                val probe = hsvToHex(h, probeSat, step)
                val rep = when (role) {
                    ColorTargetRole.BACKGROUND -> evaluate(probe, cardHex, accentHex, textHex, isDarkBase, pureBlackOled)
                    ColorTargetRole.CARD -> evaluate(bgHex, probe, accentHex, textHex, isDarkBase, pureBlackOled)
                    ColorTargetRole.ACCENT -> evaluate(bgHex, cardHex, probe, textHex, isDarkBase, pureBlackOled)
                    ColorTargetRole.TEXT -> evaluate(bgHex, cardHex, accentHex, probe, isDarkBase, pureBlackOled)
                }
                if (rep.isReadable) return probe
            }
        }
        return when (role) {
            ColorTargetRole.TEXT -> bestTextOn(initial.effectiveBgHex)
            ColorTargetRole.ACCENT -> initial.effectiveAccentBtnTextHex
            ColorTargetRole.CARD -> initial.effectiveBgHex
            ColorTargetRole.BACKGROUND -> if (isDarkBase) "#0F1419" else "#F2F5F9"
        }
    }

    /**
     * Always yields readable concrete colors at runtime (guards against stale or incompatible custom combinations).
     */
    fun resolveRuntimePalette(
        bgHex: String?,
        cardHex: String?,
        accentHex: String?,
        textHex: String?,
        isDarkBase: Boolean,
        pureBlackOled: Boolean = false
    ): ResolvedCustomPalette {
        val rawBg = AppearanceConfig.normalizeCustomAccentHex(bgHex)
        val rawCard = AppearanceConfig.normalizeCustomAccentHex(cardHex)
        val rawAccent = AppearanceConfig.normalizeCustomAccentHex(accentHex)
        val rawText = AppearanceConfig.normalizeCustomAccentHex(textHex)

        var rep = evaluate(rawBg, rawCard, rawAccent, rawText, isDarkBase, pureBlackOled)
        var effAccent = rep.effectiveAccentHex
        var effText = rep.effectiveTextHex

        if (rep.accentOnBgRatio < 1.4 && rep.accentOnCardRatio < 1.4) {
            effAccent = suggestContrastSafeHex(
                role = ColorTargetRole.ACCENT,
                candidateHex = effAccent,
                bgHex = rep.effectiveBgHex,
                cardHex = rep.effectiveCardHex,
                accentHex = null,
                textHex = effText,
                isDarkBase = isDarkBase,
                pureBlackOled = pureBlackOled
            )
            rep = evaluate(rep.effectiveBgHex, rep.effectiveCardHex, effAccent, rawText, isDarkBase, pureBlackOled)
        }

        if (rep.textOnBgRatio < MIN_TEXT_CONTRAST || rep.textOnCardRatio < MIN_TEXT_CONTRAST) {
            effText = suggestContrastSafeHex(
                role = ColorTargetRole.TEXT,
                candidateHex = rep.effectiveTextHex,
                bgHex = rep.effectiveBgHex,
                cardHex = rep.effectiveCardHex,
                accentHex = effAccent,
                textHex = null,
                isDarkBase = isDarkBase,
                pureBlackOled = pureBlackOled
            )
            rep = evaluate(rep.effectiveBgHex, rep.effectiveCardHex, effAccent, effText, isDarkBase, pureBlackOled)
        }

        val subtleTarget = if (relativeLuminance(rep.effectiveCardHex) > 0.5) "#0F172A" else "#FFFFFF"
        val surfaceSubtle = blendHex(rep.effectiveCardHex, subtleTarget, 0.08)
        val selfCard = blendHex(rep.effectiveCardHex, effAccent, if (relativeLuminance(rep.effectiveCardHex) > 0.5) 0.14 else 0.24)
        val selfBorder = blendHex(rep.effectiveCardHex, effAccent, if (relativeLuminance(rep.effectiveCardHex) > 0.5) 0.34 else 0.45)

        return ResolvedCustomPalette(
            bgHex = rep.effectiveBgHex,
            cardHex = rep.effectiveCardHex,
            surfaceSubtleHex = surfaceSubtle,
            selfCardHex = selfCard,
            selfBorderHex = selfBorder,
            textHex = rep.effectiveTextHex,
            mutedHex = rep.effectiveMutedHex,
            accentHex = effAccent,
            accentBtnTextHex = bestTextOn(effAccent),
            borderHex = rep.effectiveBorderHex
        )
    }
}

@Immutable
data class AppearanceConfig(
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val accentPreset: AppAccentPreset = AppAccentPreset.DEFAULT,
    val pureBlackOled: Boolean = false,
    val syncThemeToDrive: Boolean = true,
    val customAccentHex: String? = null,
    val customBackgroundHex: String? = null,
    val customCardHex: String? = null,
    val customTextHex: String? = null,
    val density: AppDensity = AppDensity.COMFORTABLE,
    val fontScale: AppFontScale = AppFontScale.NORMAL,
    val useSystemFont: Boolean = false,
    val bubbleStyle: AppBubbleStyle = AppBubbleStyle.ROUNDED,
    val timeFormat: AppTimeFormat = AppTimeFormat.HOUR_24,
    val dateFormat: AppDateFormat = AppDateFormat.DMY,
    val showMediaPreviews: Boolean = true,
    val showLinkPreviews: Boolean = true,
    val customArchiveTitle: String = ""
) {
    val hasAnyCustomColors: Boolean
        get() = resolvedCustomAccentHex != null ||
            resolvedCustomBackgroundHex != null ||
            resolvedCustomCardHex != null ||
            resolvedCustomTextHex != null

    val resolvedCustomAccentHex: String?
        get() = normalizeCustomAccentHex(customAccentHex)

    val resolvedCustomBackgroundHex: String?
        get() = normalizeCustomAccentHex(customBackgroundHex)

    val resolvedCustomCardHex: String?
        get() = normalizeCustomAccentHex(customCardHex)

    val resolvedCustomTextHex: String?
        get() = normalizeCustomAccentHex(customTextHex)

    val effectiveArchiveTitle: String
        get() = sanitizeArchiveTitle(customArchiveTitle).ifBlank { DEFAULT_ARCHIVE_TITLE }

    val hasCustomChanges: Boolean
        get() = this != AppearanceConfig(syncThemeToDrive = syncThemeToDrive)

    fun colorHexForRole(role: ColorTargetRole): String? = when (role) {
        ColorTargetRole.BACKGROUND -> resolvedCustomBackgroundHex
        ColorTargetRole.CARD -> resolvedCustomCardHex
        ColorTargetRole.ACCENT -> resolvedCustomAccentHex
        ColorTargetRole.TEXT -> resolvedCustomTextHex
    }

    fun toSignature(): String = buildString {
        append(themeMode.prefValue)
        append('|').append(accentPreset.prefValue)
        append('|').append(pureBlackOled)
        append('|').append(resolvedCustomAccentHex.orEmpty())
        append('|').append(resolvedCustomBackgroundHex.orEmpty())
        append('|').append(resolvedCustomCardHex.orEmpty())
        append('|').append(resolvedCustomTextHex.orEmpty())
        append('|').append(density.prefValue)
        append('|').append(fontScale.prefValue)
        append('|').append(bubbleStyle.prefValue)
        append('|').append(timeFormat.prefValue)
        append('|').append(dateFormat.prefValue)
        append('|').append(showMediaPreviews)
        append('|').append(showLinkPreviews)
        append('|').append(sanitizeArchiveTitle(customArchiveTitle))
    }

    fun toDriveSignature(): String = if (syncThemeToDrive) toSignature() else DRIVE_THEME_SYNC_DISABLED_SIG

    companion object {
        const val DRIVE_THEME_SYNC_DISABLED_SIG = "drive_theme_sync_off"
        const val DEFAULT_ARCHIVE_TITLE = "WADriveSync Archive"
        const val MAX_ARCHIVE_TITLE_LENGTH = 60
        private val HEX_COLOR_6_REGEX = Regex("^#?\\s*([0-9A-Fa-f]{6})$")
        private val HEX_COLOR_3_REGEX = Regex("^#?\\s*([0-9A-Fa-f]{3})$")
        private val HEX_COLOR_8_REGEX = Regex("^#?\\s*[0-9A-Fa-f]{2}([0-9A-Fa-f]{6})$")
        private val CONTROL_CHARS_REGEX = Regex("[\\x00-\\x1F\\x7F]")

        val CURATED_COLOR_THEMES: List<ColorThemePreset> = listOf(
            ColorThemePreset("sky", "Sky", "#0EA5E9"),
            ColorThemePreset("mint", "Mint", "#10B981"),
            ColorThemePreset("violet", "Violet", "#8B5CF6"),
            ColorThemePreset("magenta", "Magenta", "#EC4899"),
            ColorThemePreset("tangerine", "Tangerine", "#F97316"),
            ColorThemePreset("crimson", "Crimson", "#EF4444"),
            ColorThemePreset("teal", "Teal", "#14B8A6"),
            ColorThemePreset("gold", "Gold", "#EAB308"),
            ColorThemePreset("cobalt", "Cobalt", "#2563EB"),
            ColorThemePreset("berry", "Berry", "#E11D48"),
            ColorThemePreset("olive", "Olive", "#65A30D"),
            ColorThemePreset("indigo_deep", "Deep Indigo", "#4F46E5")
        )

        val CUSTOM_ACCENT_SWATCHES: List<String> = CURATED_COLOR_THEMES.map { it.accentHex }

        /**
         * Flexibly normalizes user-entered hex colors: accepts `#RRGGBB`, `RRGGBB`, `#RGB`,
         * `RGB`, and `#AARRGGBB`/`AARRGGBB` in upper or lowercase with surrounding whitespace,
         * expanding 3-digit shorthand cleanly (`#0af` -> `#00AAFF`) with zero false rejections.
         */
        fun normalizeCustomAccentHex(raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            HEX_COLOR_6_REGEX.matchEntire(trimmed)?.let { m ->
                return "#${m.groupValues[1].uppercase(Locale.US)}"
            }
            HEX_COLOR_3_REGEX.matchEntire(trimmed)?.let { m ->
                val short = m.groupValues[1].uppercase(Locale.US)
                return "#${short[0]}${short[0]}${short[1]}${short[1]}${short[2]}${short[2]}"
            }
            HEX_COLOR_8_REGEX.matchEntire(trimmed)?.let { m ->
                return "#${m.groupValues[1].uppercase(Locale.US)}"
            }
            return null
        }

        fun parseCustomAccentArgb(raw: String?): Long? {
            val normalized = normalizeCustomAccentHex(raw) ?: return null
            val rgb = normalized.substring(1).toLongOrNull(16) ?: return null
            return 0xFF000000L or rgb
        }

        fun sanitizeArchiveTitle(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            return raw.replace(CONTROL_CHARS_REGEX, " ")
                .trim()
                .replace(Regex("\\s+"), " ")
                .take(MAX_ARCHIVE_TITLE_LENGTH)
        }
    }
}

enum class DriveSyncMode(val prefValue: String) {
    MANUAL_ONLY("manual_only"),
    WHEN_CHARGING("when_charging"),
    SCHEDULED_INTERVAL("scheduled_interval"),
    LIVE_ALWAYS("live_always");

    companion object {
        val EVERY_5_MINUTES: DriveSyncMode get() = SCHEDULED_INTERVAL
        val SUPPORTED_INTERVAL_MINUTES: List<Int> = listOf(15, 30, 60, 120)
        const val DEFAULT_INTERVAL_MINUTES: Int = 60

        fun normalizeIntervalMinutes(minutes: Int): Int {
            return if (minutes in SUPPORTED_INTERVAL_MINUTES) minutes else DEFAULT_INTERVAL_MINUTES
        }

        fun fromPref(raw: String?): DriveSyncMode {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.equals("every_5_minutes", ignoreCase = true)) {
                return SCHEDULED_INTERVAL
            }
            if (trimmed.equals("charging_only", ignoreCase = true)) {
                return WHEN_CHARGING
            }
            return entries.firstOrNull { it.prefValue.equals(trimmed, ignoreCase = true) }
                ?: WHEN_CHARGING
        }

        fun resolveEffective(mode: DriveSyncMode, isCharging: Boolean): DriveSyncMode {
            return mode
        }
    }
}

enum class MessageDetectionMode(val prefValue: String) {
    BATTERY_SAVER("battery_saver"),
    PERIODIC_INTERVAL("periodic_interval"),
    INSTANT("instant");

    companion object {
        val SUPPORTED_INTERVAL_MINUTES: List<Int> = listOf(5, 15, 30, 60)
        const val DEFAULT_INTERVAL_MINUTES: Int = 5

        fun normalizeIntervalMinutes(minutes: Int): Int {
            return if (minutes in SUPPORTED_INTERVAL_MINUTES) minutes else DEFAULT_INTERVAL_MINUTES
        }

        fun fromPref(raw: String?): MessageDetectionMode {
            return entries.firstOrNull { it.prefValue.equals(raw?.trim(), ignoreCase = true) }
                ?: BATTERY_SAVER
        }

        fun resolveEffective(mode: MessageDetectionMode, isCharging: Boolean): MessageDetectionMode {
            return mode
        }
    }
}

enum class MediaCategory(val folderName: String) {
    IMAGES("Images"),
    VIDEOS("Videos"),
    VOICEMAILS("Voicemails"),
    AUDIO("Audio"),
    DOCUMENTS("Documents"),
    STICKERS("Stickers");

    companion object {
        val ALL_FOLDER_NAMES: List<String> = entries.map { it.folderName }
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "heic", "heif", "bmp", "avif")

        fun fromFolderName(name: String): MediaCategory? =
            entries.firstOrNull { it.folderName.equals(name, ignoreCase = true) }

        fun isImageFileName(fileName: String?): Boolean {
            val name = fileName?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (name.isEmpty()) return false
            val ext = name.substringAfterLast('.', "")
            if (ext in IMAGE_EXTENSIONS) return true
            if (ext == "webp") {
                return name.startsWith("img-") ||
                    name.startsWith("photo") ||
                    name.startsWith("wa_pic_")
            }
            return false
        }

        fun isRenderableImageAttachment(
            category: MediaCategory,
            mimeType: String?,
            fileName: String?
        ): Boolean {
            if (category == IMAGES) return true
            val mime = mimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (mime.startsWith("image/") && (!mime.contains("webp") || isImageFileName(fileName))) {
                return true
            }
            return isImageFileName(fileName)
        }

        fun fromMimeType(mimeType: String?, fileName: String? = null): MediaCategory {
            val mime = mimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val name = fileName?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val isGenericBinaryMime = mime.isBlank() ||
                mime == "application/octet-stream" ||
                mime == "binary/octet-stream" ||
                mime == "*/*"
            val isExplicitPhotoWebp = name.startsWith("img-") ||
                name.startsWith("photo") ||
                name.startsWith("wa_pic_")
            return when {
                (mime.contains("webp") || (name.endsWith(".webp") && isGenericBinaryMime)) &&
                    !isExplicitPhotoWebp -> STICKERS
                mime.startsWith("image/") -> IMAGES
                mime.startsWith("video/") -> VIDEOS
                mime.contains("opus") || (mime.startsWith("audio/ogg") && (name.startsWith("ptt-") || name.contains("voice"))) -> VOICEMAILS
                mime.startsWith("audio/") -> AUDIO
                // Check explicit media extensions BEFORE generic binary MIME types so
                // e.g. application/octet-stream + IMG-20261115-WA0011.jpg classifies as IMAGES, never DOCUMENTS.
                name.endsWith(".opus") || name.startsWith("ptt-") -> VOICEMAILS
                isImageFileName(name) -> IMAGES
                name.endsWith(".mp4") || name.endsWith(".3gp") || name.endsWith(".mkv") || name.endsWith(".mov") || name.endsWith(".webm") -> VIDEOS
                name.endsWith(".mp3") || name.endsWith(".m4a") || name.endsWith(".aac") || name.endsWith(".ogg") || name.endsWith(".wav") || name.endsWith(".flac") -> AUDIO
                name.endsWith(".webp") -> STICKERS
                !isGenericBinaryMime -> DOCUMENTS
                else -> DOCUMENTS
            }
        }
    }
}

@Immutable
data class MediaAttachment(
    val category: MediaCategory,
    val relativePath: String,
    val mimeType: String? = null,
    val fileName: String,
    val thumbnailDataUri: String? = null,
    val driveFileId: String? = null
)

@Immutable
data class PollOption(
    val label: String,
    val votes: Int = 0,
    val isSelected: Boolean = false
)

@Immutable
data class PollData(
    val question: String,
    val options: List<PollOption> = emptyList(),
    val totalVotes: Int = options.sumOf { it.votes },
    val subtitle: String = PollParser.SUBTITLE_SELECT_ONE_OR_MORE,
    val hasExplicitSubtitle: Boolean = false
)

object PollParser {
    const val SUBTITLE_SELECT_ONE = "Select one"
    const val SUBTITLE_SELECT_ONE_OR_MORE = "Select one or more"

    val POLL_HEADER_PREFIX_REGEX = Regex(
        "^(?:📊|🗳️?|ðŸ“Š|poll\\s*:|סקר\\s*:)\\s*",
        RegexOption.IGNORE_CASE
    )
    private val VOTED_WITH_OPTION_REGEX = Regex(
        "^(?:.+?\\s+)?(?:voted\\s+for|הצביע(?:ה|ו)?\\s+(?:עבור|ל))\\s+[\"“”'״׳].+?[\"“”'״׳]\\s+(?:in(?:\\s+the\\s+poll)?|בסקר|לסקר)\\s*[:\"“”'״׳]?\\s*(.+?)[\"“”'״׳]?\\s*$",
        RegexOption.IGNORE_CASE
    )
    private val VOTED_EXPLICIT_POLL_REGEX = Regex(
        "^(?:.+?\\s+)?(?:voted(?:\\s+for|\\s+in)?|הצביע(?:ה|ו)?)\\s+(?:in\\s+)?(?:the\\s+poll|poll|בסקר|לסקר)\\s*[:\"“”'״׳]?\\s*(.+?)[\"“”'״׳]?\\s*$",
        RegexOption.IGNORE_CASE
    )
    private val VOTED_COLON_OR_EMOJI_REGEX = Regex(
        "^(?:.+?\\s+)?(?:voted\\s+(?:in|for)|הצביע(?:ה|ו)?\\s+(?:ב|ל))\\s*(?::\\s*[\"“”'״׳]?|[\"“”'״׳]\\s*(?:📊|🗳️?)?)\\s*(.+?)[\"“”'״׳]?\\s*$",
        RegexOption.IGNORE_CASE
    )
    private val VOTED_IN_POLL_GENERIC_REGEX = Regex(
        "(?:\\bvoted\\s+(?:in|on)\\s+(?:a\\s+|the\\s+)?poll\\b|הצביע(?:ה|ו)?\\s+(?:ב|ל)סקר)",
        RegexOption.IGNORE_CASE
    )
    private val SELECTED_PREFIX_REGEX = Regex("^(?:✓|✔|☑|\\[x\\])\\s*", RegexOption.IGNORE_CASE)
    private val BULLET_PREFIX_REGEX = Regex("^(?:[•\\-*☐□]|\\[\\s*\\])\\s*")
    private val PAREN_VOTES_SUFFIX_REGEX = Regex(
        "^(.*?)\\s*\\(\\s*(\\d+)\\s*(?:votes?|קולות)?\\s*\\)\\s*$",
        RegexOption.IGNORE_CASE
    )
    private val COLON_VOTES_SUFFIX_REGEX = Regex(
        "^(.*?)\\s*[:\\-–·•]\\s*(\\d+)\\s*(?:votes?|קולות)\\s*$",
        RegexOption.IGNORE_CASE
    )
    private val VOTE_COUNT_TOKEN_REGEX = Regex(
        "^(?:(\\d{1,5})(?:\\s*(?:votes?|קולות|קול|הצבעות|הצבעה))?|(?:קול|הצבעה)\\s+(\\d{1,5}))$",
        RegexOption.IGNORE_CASE
    )
    private val SINGLE_CHOICE_HINT_LINES = setOf(
        "select one",
        "choose one",
        "בחר אפשרות אחת",
        "בחרו אפשרות אחת",
        "בחר תשובה אחת",
        "בחרו תשובה אחת"
    )
    private val MULTI_CHOICE_HINT_LINES = setOf(
        "select one or more",
        "select one or more options",
        "choose one or more",
        "הצבעה לאחת או יותר",
        "הצביעו לאחת או יותר",
        "בחר אפשרות אחת או יותר",
        "בחרו אפשרות אחת או יותר",
        "ניתן לבחור אפשרות אחת או יותר",
        "אפשרות אחת או יותר",
        "ניתן לבחור כמה תשובות"
    )
    private val UI_HINT_LINES = setOf(
        "view votes",
        "see votes",
        "show votes",
        "tap to view votes",
        "no votes yet",
        "no votes",
        "אין הצבעות",
        "אין הצבעות עדיין",
        "עדיין אין הצבעות",
        "הצג הצבעות",
        "הצגת הצבעות",
        "צפייה בהצבעות",
        "select one",
        "select one or more",
        "select one or more options",
        "choose one",
        "choose one or more",
        "tap to vote",
        "בחירת אפשרות",
        "בחר אפשרות",
        "בחרו אפשרות",
        "הצבע לאפשרות",
        "הצביעו לאפשרות",
        "להציג הצבעות",
        "הצג מצביעים",
        "הצגת מצביעים",
        "צפה בהצבעות",
        "הצבעה לאחת או יותר",
        "הצביעו לאחת או יותר",
        "בחר אפשרות אחת",
        "בחרו אפשרות אחת",
        "בחר אפשרות אחת או יותר",
        "בחרו אפשרות אחת או יותר",
        "ניתן לבחור אפשרות אחת או יותר",
        "בחר תשובה אחת",
        "בחרו תשובה אחת",
        "בחר תשובה",
        "בחרו תשובה",
        "אפשרות אחת או יותר",
        "ניתן לבחור כמה תשובות",
        "הקש להצבעה",
        "לחץ להצבעה"
    )
    private val UI_HINT_PATTERN_REGEX = Regex(
        "^(?:(?:select|choose)\\s+one(?:\\s+or\\s+more)?(?:\\s+options?)?|(?:tap\\s+to\\s+)?(?:view|see|show)\\s+votes?(?:\\s*\\(\\d+\\))?|(?:הצג|הצגת|צפייה)\\s+(?:הצבעות|בהצבעות)(?:\\s*\\(\\d+\\))?|(?:הצבעה|בחר|בחרו|הצביעו|ניתן\\s+לבחור)\\s+[^?]*?(?:אחת|אפשרות|תשובה|כמה)(?:\\s+(?:אחת|או\\s+יותר|אפשרויות|תשובות))?)$",
        RegexOption.IGNORE_CASE
    )
    private val BIDI_AND_BOM_STRIP_REGEX = Regex("[\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]")
    private val MULTI_WHITESPACE_REGEX = Regex("\\s+")
    private val TRAILING_ZERO_BADGE_REGEX = Regex("^(.+?\\S)\\s+0$")

    private fun stripBidiAndTrim(raw: String): String {
        return raw.replace(BIDI_AND_BOM_STRIP_REGEX, "").trim()
    }

    private fun normalizeHintKey(raw: String?): String {
        return stripBidiAndTrim(raw.orEmpty())
            .trimEnd('.', '!', '•', '·', ':', '›', '>', '→', '←', ' ')
            .replace(MULTI_WHITESPACE_REGEX, " ")
            .trim()
            .lowercase(Locale.ROOT)
    }

    fun classifySelectionSubtitle(raw: String?): String? {
        val lower = normalizeHintKey(raw)
        if (lower.isBlank() || lower.endsWith("?")) return null
        return when {
            lower in SINGLE_CHOICE_HINT_LINES -> SUBTITLE_SELECT_ONE
            lower in MULTI_CHOICE_HINT_LINES -> SUBTITLE_SELECT_ONE_OR_MORE
            else -> null
        }
    }

    fun isUiHintLine(raw: String?): Boolean {
        val cleaned = stripBidiAndTrim(raw.orEmpty())
            .trimEnd('.', '!', '•', '·', ':', '›', '>', '→', '←', ' ')
            .replace(MULTI_WHITESPACE_REGEX, " ")
            .trim()
        if (cleaned.isBlank() || cleaned.endsWith("?")) return false
        val lower = cleaned.lowercase(Locale.ROOT)
        return lower in UI_HINT_LINES || UI_HINT_PATTERN_REGEX.matches(lower)
    }

    fun parseVoteCountToken(raw: String?): Int? {
        val cleaned = stripBidiAndTrim(raw.orEmpty())
            .trim('•', '·', '(', ')', ' ')
            .replace(MULTI_WHITESPACE_REGEX, " ")
            .trim()
        if (cleaned.isBlank()) return null
        val lower = cleaned.lowercase(Locale.ROOT)
        if (lower == "קול אחד" || lower == "one vote" || lower == "הצבעה אחת") return 1
        val match = VOTE_COUNT_TOKEN_REGEX.find(cleaned) ?: return null
        return (match.groupValues[1].ifBlank { match.groupValues[2] }).toIntOrNull()
    }

    fun isVotedInPollNotification(raw: String?): Boolean {
        val trimmed = stripBidiAndTrim(raw.orEmpty())
        if (trimmed.isBlank()) return false
        return VOTED_IN_POLL_GENERIC_REGEX.containsMatchIn(trimmed) ||
            VOTED_WITH_OPTION_REGEX.matches(trimmed) ||
            VOTED_EXPLICIT_POLL_REGEX.matches(trimmed) ||
            VOTED_COLON_OR_EMOJI_REGEX.matches(trimmed)
    }

    fun extractVotedPollQuestion(raw: String?): String? {
        val trimmed = stripBidiAndTrim(raw.orEmpty())
        if (trimmed.isBlank()) return null
        val match = VOTED_WITH_OPTION_REGEX.find(trimmed)
            ?: VOTED_EXPLICIT_POLL_REGEX.find(trimmed)
            ?: VOTED_COLON_OR_EMOJI_REGEX.find(trimmed)
            ?: return null
        val inner = stripBidiAndTrim(match.groupValues[1])
            .trim('"', '“', '”', '\'', '״', '׳', ' ')
            .replace(POLL_HEADER_PREFIX_REGEX, "")
            .replace(MULTI_WHITESPACE_REGEX, " ")
            .trim()
        if (inner.isBlank() || parseVoteCountToken(inner) != null || isUiHintLine(inner)) {
            return null
        }
        return inner
    }

    fun parse(rawText: String?): PollData? {
        if (rawText.isNullOrBlank()) return null
        val cleaned = rawText.replace("\r\n", "\n")
        val rawLines = cleaned.lines().map { stripBidiAndTrim(it) }.filter { it.isNotBlank() }
        if (rawLines.isEmpty()) return null

        val firstLine = rawLines.first()
        val question = when {
            POLL_HEADER_PREFIX_REGEX.containsMatchIn(firstLine) -> {
                firstLine.replace(POLL_HEADER_PREFIX_REGEX, "")
                    .replace(MULTI_WHITESPACE_REGEX, " ")
                    .trim()
            }
            rawLines.size == 1 -> {
                extractVotedPollQuestion(firstLine)
            }
            else -> null
        }?.takeIf { it.isNotBlank() } ?: return null

        var detectedSubtitle: String? = null
        val options = mutableListOf<PollOption>()
        for (line in rawLines.drop(1)) {
            val matchedSubtitle = classifySelectionSubtitle(line)
            if (matchedSubtitle != null) {
                detectedSubtitle = matchedSubtitle
                continue
            }
            if (isUiHintLine(line)) continue
            var isSelected = false
            var working = line
            if (SELECTED_PREFIX_REGEX.containsMatchIn(working)) {
                isSelected = true
                working = working.replace(SELECTED_PREFIX_REGEX, "").trim()
            } else if (BULLET_PREFIX_REGEX.containsMatchIn(working)) {
                working = working.replace(BULLET_PREFIX_REGEX, "").trim()
            }
            if (working.endsWith("✓") || working.endsWith("✔")) {
                isSelected = true
                working = working.dropLast(1).trim()
            }
            val parenMatch = PAREN_VOTES_SUFFIX_REGEX.find(working)
            val colonMatch = if (parenMatch == null) COLON_VOTES_SUFFIX_REGEX.find(working) else null
            val (label, votes) = when {
                parenMatch != null -> {
                    parenMatch.groupValues[1].trim() to (parenMatch.groupValues[2].toIntOrNull() ?: 0)
                }
                colonMatch != null -> {
                    colonMatch.groupValues[1].trim() to (colonMatch.groupValues[2].toIntOrNull() ?: 0)
                }
                else -> working.trim() to 0
            }
            val cleanLabel = label.trim()
            if (cleanLabel.isNotBlank() && !isUiHintLine(cleanLabel)) {
                options.add(PollOption(label = cleanLabel, votes = votes.coerceAtLeast(0), isSelected = isSelected))
            }
        }

        val totalVotes = options.sumOf { it.votes }
        val deduplicatedOptions = deduplicateOptions(options)
        return PollData(
            question = question,
            options = deduplicatedOptions,
            totalVotes = deduplicatedOptions.sumOf { it.votes }.coerceAtLeast(totalVotes.takeIf { deduplicatedOptions.size == options.size } ?: 0),
            subtitle = detectedSubtitle ?: SUBTITLE_SELECT_ONE_OR_MORE,
            hasExplicitSubtitle = detectedSubtitle != null
        )
    }

    private fun normalizeOptionMatchKey(raw: String): String {
        return stripBidiAndTrim(raw)
            .replace(MULTI_WHITESPACE_REGEX, " ")
            .trim()
            .lowercase(Locale.ROOT)
    }

    internal fun deduplicateOptions(options: List<PollOption>): List<PollOption> {
        if (options.isEmpty()) return options
        val allZeroVotesAndAllSelected = options.size >= 2 && options.all { it.votes == 0 && it.isSelected }
        val sanitized = options.mapNotNull { opt ->
            var label = stripBidiAndTrim(opt.label).replace(MULTI_WHITESPACE_REGEX, " ").trim()
            if (label.isBlank() || isUiHintLine(label)) return@mapNotNull null
            var votes = opt.votes.coerceAtLeast(0)
            // Repair legacy corrupted option labels that absorbed a trailing zero vote badge (e.g. "1 שתיים 0")
            if (votes == 0 && label.any { it.isLetter() }) {
                val trailingZeroMatch = TRAILING_ZERO_BADGE_REGEX.find(label)
                if (trailingZeroMatch != null) {
                    val candidateTrimmed = trailingZeroMatch.groupValues[1].trim()
                    if (candidateTrimmed.any { it.isLetter() }) {
                        label = candidateTrimmed
                    }
                }
            }
            val selected = if (allZeroVotesAndAllSelected || (opt.isSelected && votes == 0)) false else opt.isSelected
            PollOption(label = label, votes = votes, isSelected = selected)
        }.toMutableList()

        // Collapse legacy symmetric duplicate blocks where a row's description (e.g. "Tests ...") duplicated child text ("Test ...")
        if (sanitized.size >= 4 && sanitized.size % 2 == 0) {
            val half = sanitized.size / 2
            val firstHalf = sanitized.subList(0, half)
            val secondHalf = sanitized.subList(half, sanitized.size)
            val isMirrorDuplicate = firstHalf.indices.all { idx ->
                val a = normalizeOptionMatchKey(firstHalf[idx].label)
                val b = normalizeOptionMatchKey(secondHalf[idx].label)
                a == b || a.startsWith(b) || b.startsWith(a)
            }
            if (isMirrorDuplicate) {
                sanitized.subList(half, sanitized.size).clear()
            }
        }

        val merged = LinkedHashMap<String, PollOption>(sanitized.size)
        for (opt in sanitized) {
            val key = normalizeOptionMatchKey(opt.label)
            val prev = merged[key]
            merged[key] = if (prev == null) {
                opt
            } else {
                prev.copy(
                    votes = maxOf(prev.votes, opt.votes),
                    isSelected = prev.isSelected || opt.isSelected
                )
            }
        }
        return merged.values.toList()
    }

    fun formatPollText(
        question: String,
        options: List<PollOption>,
        selectionSubtitle: String? = null
    ): String {
        val cleanQ = stripBidiAndTrim(question).replace(Regex("\\s+"), " ").trim()
        if (cleanQ.isBlank()) return ""
        val subtitleLine = selectionSubtitle?.takeIf { it == SUBTITLE_SELECT_ONE }
        val header = if (subtitleLine != null) "Poll: $cleanQ\n$subtitleLine" else "Poll: $cleanQ"
        if (options.isEmpty()) return header
        val optionLines = options.mapNotNull { opt ->
            val label = stripBidiAndTrim(opt.label).replace(Regex("\\s+"), " ").trim()
            if (label.isBlank()) return@mapNotNull null
            val prefix = if (opt.isSelected) "[x]" else "-"
            "$prefix $label (${opt.votes.coerceAtLeast(0)})"
        }
        return if (optionLines.isEmpty()) {
            header
        } else {
            "$header\n" + optionLines.joinToString("\n")
        }
    }

    private fun sha256Hex(raw: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun computePollKey(
        chat: String,
        sender: String,
        timestampMs: Long,
        question: String
    ): String {
        val cleanChat = stripBidiAndTrim(chat).lowercase(Locale.ROOT)
        val cleanSender = stripBidiAndTrim(sender).lowercase(Locale.ROOT)
        val cleanQuestion = stripBidiAndTrim(question).replace(Regex("\\s+"), " ").trim().lowercase(Locale.ROOT)
        return sha256Hex("$cleanChat|$cleanSender|$timestampMs|POLL|$cleanQuestion")
    }

    fun computePollContentHash(poll: PollData): String {
        val optsSummary = poll.options.joinToString(",") { opt ->
            "${stripBidiAndTrim(opt.label)}:${opt.votes}:${opt.isSelected}"
        }
        val sub = if (poll.hasExplicitSubtitle) poll.subtitle else ""
        return sha256Hex("${stripBidiAndTrim(poll.question)}|$sub|$optsSummary")
    }
}

enum class CallType(
    val icon: String,
    val label: String,
    val isVideo: Boolean,
    val isMissed: Boolean
) {
    VOICE("", "Voice call", isVideo = false, isMissed = false),
    VIDEO("", "Video call", isVideo = true, isMissed = false),
    MISSED_VOICE("", "Missed voice call", isVideo = false, isMissed = true),
    MISSED_VIDEO("", "Missed video call", isVideo = true, isMissed = true)
}

@Immutable
data class CallMessageInfo(
    val type: CallType,
    val detail: String? = null
) {
    fun formatCanonicalText(): String {
        val cleanDetail = detail?.trim()?.takeIf { it.isNotBlank() }
        return if (cleanDetail != null) {
            "${type.label} · $cleanDetail"
        } else {
            type.label
        }
    }
}

object CallParser {
    private val BIDI_REGEX = Regex("[\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]")
    private val LEADING_CALL_ICON_REGEX = Regex("^(?:📞|📹|☎️?|🎥|📲|&#128222;|&#128249;|&#x1f4de;|&#x1f4f9;)[\\uFE0E\\uFE0F\\s]*")
    private val VIDEO_CALL_INDICATOR_REGEX = Regex(
        "(?:video\\s*(?:call|chat)s?|missed\\s+video\\b|outgoing\\s+video\\b|incoming\\s+video\\b|group\\s+video\\b|started\\s+(?:a\\s+)?(?:group\\s+)?video\\b|שיחות?\\s+(?:וי?דאו|ווי?דאו|וידיאו|ווידיאו))",
        RegexOption.IGNORE_CASE
    )
    private val GENERIC_VIDEO_TOKEN_REGEX = Regex(
        "(?:\\bvideo\\b|וידאו|וידיאו|ווידאו|ווידיאו|📹|🎥|&#128249;|&#127909;|&#x1f4f9;|&#x1f3a5;)",
        RegexOption.IGNORE_CASE
    )
    private val EXPLICIT_VOICE_TOKEN_REGEX = Regex(
        "(?:\\b(?:voice|audio)\\b|קולית?|שמע)",
        RegexOption.IGNORE_CASE
    )
    private val MISSED_CALL_HINT_REGEX = Regex(
        "(?:\\bmissed\\b|שלא\\s+נענ(?:תה|ה|ו)|לא\\s+נענ(?:תה|ה|ו)|שפספסת)",
        RegexOption.IGNORE_CASE
    )
    private val MULTI_CALL_PREFIX_REGEX = Regex(
        "^(\\d{1,3})\\s+(.+)$"
    )
    private val INLINE_PAREN_SUFFIX_REGEX = Regex(
        "^(.+?)\\s*\\(([^()]+)\\)\\s*$"
    )
    private val INLINE_DASH_SUFFIX_REGEX = Regex(
        "^(.+?)\\s+[-–—]\\s+(.+)$"
    )
    private val ACTIVE_CALL_BANNER_REGEX = Regex(
        "(?:^|\\b)(?:in\\s+call\\b|tap\\s+to\\s+return(?:\\s+to\\s+call)?\\b|ongoing\\s+call\\b|שיחה\\s+פעילה|הקש\\s+כדי\\s+לחזור\\s+לשיחה\\s*(?:[•·\\-]|$))",
        RegexOption.IGNORE_CASE
    )
    private val CALLBACK_CHROME_TEXTS = setOf(
        "tap to call back",
        "tap to callback",
        "call back",
        "tap to join",
        "join",
        "join call",
        "הקש כדי לחזור לשיחה",
        "הקש לחזרה לשיחה",
        "הקש לחיוג חוזר",
        "חיוג חוזר",
        "לחזרה לשיחה",
        "חזור לשיחה",
        "חזרה לשיחה",
        "הצטרף לשיחה",
        "הצטרפות"
    )
    private val STATUS_TRANSLATIONS: Map<String, String> = mapOf(
        "no answer" to "No answer",
        "not answered" to "No answer",
        "unanswered" to "No answer",
        "ללא מענה" to "No answer",
        "לא נענתה" to "No answer",
        "לא נענה" to "No answer",
        "אין מענה" to "No answer",
        "cancelled" to "Cancelled",
        "canceled" to "Cancelled",
        "בוטלה" to "Cancelled",
        "בוטל" to "Cancelled",
        "declined" to "Declined",
        "נדחתה" to "Declined",
        "נדחה" to "Declined",
        "busy" to "Busy",
        "תפוס" to "Busy",
        "call ended" to "Ended",
        "ended" to "Ended",
        "השיחה הסתיימה" to "Ended"
    )
    private val DURATION_DETAIL_REGEX = Regex(
        "^(?:" +
            "(?:\\d+\\s*(?:hr|hrs|hour|hours|min|mins|minute|minutes|sec|secs|second|seconds)\\b[,\\s]*)+" +
            "|(?:\\d+\\s*(?:שעה|שעות|דקה|דקות|דק'|שניה|שנייה|שניות|שנ')\\b[\\s,ו-]*)+" +
            "|(?:שעה\\s*(?:ו-?\\s*\\d+\\s*דקות?)?)" +
            "|(?:דקה\\s+אחת)" +
            "|\\d{1,2}:\\d{2}(?::\\d{2})?" +
            ")$",
        RegexOption.IGNORE_CASE
    )
    private val CALL_TYPE_BY_HEADER: Map<String, CallType> = mapOf(
        "voice call" to CallType.VOICE,
        "audio call" to CallType.VOICE,
        "group voice call" to CallType.VOICE,
        "group audio call" to CallType.VOICE,
        "outgoing voice call" to CallType.VOICE,
        "incoming voice call" to CallType.VOICE,
        "started a voice call" to CallType.VOICE,
        "started a group voice call" to CallType.VOICE,
        "שיחה קולית" to CallType.VOICE,
        "שיחת שמע" to CallType.VOICE,
        "שיחה קולית קבוצתית" to CallType.VOICE,
        "שיחה קולית יוצאת" to CallType.VOICE,
        "שיחה קולית נכנסת" to CallType.VOICE,
        "התחיל שיחה קולית" to CallType.VOICE,
        "התחילה שיחה קולית" to CallType.VOICE,
        "video call" to CallType.VIDEO,
        "group video call" to CallType.VIDEO,
        "outgoing video call" to CallType.VIDEO,
        "incoming video call" to CallType.VIDEO,
        "started a video call" to CallType.VIDEO,
        "started a group video call" to CallType.VIDEO,
        "שיחת וידאו" to CallType.VIDEO,
        "שיחת וידיאו" to CallType.VIDEO,
        "שיחת וידאו קבוצתית" to CallType.VIDEO,
        "שיחת וידאו יוצאת" to CallType.VIDEO,
        "שיחת וידאו נכנסת" to CallType.VIDEO,
        "התחיל שיחת וידאו" to CallType.VIDEO,
        "התחילה שיחת וידאו" to CallType.VIDEO,
        "missed voice call" to CallType.MISSED_VOICE,
        "missed audio call" to CallType.MISSED_VOICE,
        "missed group voice call" to CallType.MISSED_VOICE,
        "missed group audio call" to CallType.MISSED_VOICE,
        "שיחה קולית שלא נענתה" to CallType.MISSED_VOICE,
        "שיחה קולית שפספסת" to CallType.MISSED_VOICE,
        "שיחת שמע שלא נענתה" to CallType.MISSED_VOICE,
        "missed video call" to CallType.MISSED_VIDEO,
        "missed video calls" to CallType.MISSED_VIDEO,
        "missed group video call" to CallType.MISSED_VIDEO,
        "missed video chat" to CallType.MISSED_VIDEO,
        "video call missed" to CallType.MISSED_VIDEO,
        "שיחת וידאו שלא נענתה" to CallType.MISSED_VIDEO,
        "שיחת וידאו שפספסת" to CallType.MISSED_VIDEO,
        "שיחת וידיאו שלא נענתה" to CallType.MISSED_VIDEO,
        "שיחת וידיאו שפספסת" to CallType.MISSED_VIDEO,
        "שיחות וידאו שלא נענו" to CallType.MISSED_VIDEO,
        "שיחות וידיאו שלא נענו" to CallType.MISSED_VIDEO
    )
    private enum class AmbiguousCallHeaderKind {
        AMBIGUOUS_GENERIC,
        GENERIC_MISSED,
        BARE_CALL
    }
    private val AMBIGUOUS_CALL_HEADERS: Map<String, AmbiguousCallHeaderKind> = mapOf(
        "missed call" to AmbiguousCallHeaderKind.GENERIC_MISSED,
        "missed calls" to AmbiguousCallHeaderKind.GENERIC_MISSED,
        "missed group call" to AmbiguousCallHeaderKind.GENERIC_MISSED,
        "שיחה שלא נענתה" to AmbiguousCallHeaderKind.GENERIC_MISSED,
        "שיחה שפספסת" to AmbiguousCallHeaderKind.GENERIC_MISSED,
        "שיחות שלא נענו" to AmbiguousCallHeaderKind.GENERIC_MISSED,
        "outgoing call" to AmbiguousCallHeaderKind.AMBIGUOUS_GENERIC,
        "incoming call" to AmbiguousCallHeaderKind.AMBIGUOUS_GENERIC,
        "group call" to AmbiguousCallHeaderKind.AMBIGUOUS_GENERIC,
        "started a call" to AmbiguousCallHeaderKind.AMBIGUOUS_GENERIC,
        "started a group call" to AmbiguousCallHeaderKind.AMBIGUOUS_GENERIC,
        "שיחה יוצאת" to AmbiguousCallHeaderKind.AMBIGUOUS_GENERIC,
        "שיחה נכנסת" to AmbiguousCallHeaderKind.AMBIGUOUS_GENERIC,
        "שיחה קבוצתית" to AmbiguousCallHeaderKind.AMBIGUOUS_GENERIC,
        "התחיל שיחה" to AmbiguousCallHeaderKind.AMBIGUOUS_GENERIC,
        "התחילה שיחה" to AmbiguousCallHeaderKind.AMBIGUOUS_GENERIC,
        "call" to AmbiguousCallHeaderKind.BARE_CALL,
        "call ended" to AmbiguousCallHeaderKind.BARE_CALL,
        "שיחה" to AmbiguousCallHeaderKind.BARE_CALL,
        "השיחה הסתיימה" to AmbiguousCallHeaderKind.BARE_CALL
    )
    private val EXPLICIT_CLOCK_TIMESTAMP_REGEX = Regex(
        "^(?:(?:edited\\s+|נערך\\s+)\\d{1,2}:\\d{2}.*|\\d{1,2}:\\d{2}\\s*(?:AM|PM|לפנה\"צ|אחה\"צ|לפנה״צ|אחה״צ))$",
        RegexOption.IGNORE_CASE
    )
    private val TWENTY_FOUR_HOUR_CLOCK_REGEX = Regex("^(?:[01]\\d|2[0-3]):\\d{2}$")
    private val DURATION_MM_SS_REGEX = Regex("^\\d{1,2}:\\d{2}(?::\\d{2})?$")

    private fun cleanToken(raw: String): String =
        raw.replace(BIDI_REGEX, "")
            .replace('\u00A0', ' ')
            .replace('\u202F', ' ')
            .replace(LEADING_CALL_ICON_REGEX, "")
            .replace(Regex("\\s+"), " ")
            .trim()

    fun isActiveOngoingCallBanner(raw: String?): Boolean {
        val cleaned = raw?.let(::cleanToken)?.takeIf { it.isNotBlank() } ?: return false
        return ACTIVE_CALL_BANNER_REGEX.containsMatchIn(cleaned)
    }

    fun isCallbackUiChrome(raw: String?): Boolean {
        val lower = raw?.let(::cleanToken)?.lowercase(Locale.ROOT)?.trimEnd('.', '!', '?') ?: return false
        return lower in CALLBACK_CHROME_TEXTS
    }

    fun isVideoCallResourceId(resId: String?): Boolean {
        val lower = resId?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (lower.isEmpty()) return false
        return lower.contains("video_call") ||
            lower.contains("call_video") ||
            lower.contains("videocall") ||
            lower.contains("video_icon")
    }

    fun isExplicitVideoCallIndicator(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val noBidi = raw.replace(BIDI_REGEX, "")
        if (noBidi.contains("📹") || noBidi.contains("&#128249;") || noBidi.contains("&#x1f4f9;", ignoreCase = true)) {
            return true
        }
        val cleaned = cleanToken(noBidi)
        return VIDEO_CALL_INDICATOR_REGEX.containsMatchIn(cleaned)
    }

    fun containsVideoHintInCallContext(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val cleaned = raw.replace(BIDI_REGEX, "")
        return isExplicitVideoCallIndicator(cleaned) || GENERIC_VIDEO_TOKEN_REGEX.containsMatchIn(cleaned)
    }

    private fun isLikelyClockTimestampSegment(
        cleanedSeg: String,
        hasPrecedingDetail: Boolean,
        hasExplicitDotSeparator: Boolean
    ): Boolean {
        if (EXPLICIT_CLOCK_TIMESTAMP_REGEX.matches(cleanedSeg)) return true
        if (!hasExplicitDotSeparator && TWENTY_FOUR_HOUR_CLOCK_REGEX.matches(cleanedSeg)) return true
        return hasPrecedingDetail && Regex("^\\d{1,2}:\\d{2}$").matches(cleanedSeg)
    }

    private fun parseDetailToken(raw: String): String? {
        val cleaned = cleanToken(raw)
        if (cleaned.isBlank() || isCallbackUiChrome(cleaned) || EXPLICIT_CLOCK_TIMESTAMP_REGEX.matches(cleaned)) {
            return null
        }
        val lower = cleaned.lowercase(Locale.ROOT).trimEnd('.', '!')
        STATUS_TRANSLATIONS[lower]?.let { return it }
        Regex("^(\\d{1,3})\\s+(?:calls?|שיחות)$", RegexOption.IGNORE_CASE).find(cleaned)?.let { m ->
            return "${m.groupValues[1]} calls"
        }
        if (DURATION_DETAIL_REGEX.matches(cleaned) || DURATION_MM_SS_REGEX.matches(cleaned)) {
            return cleaned
        }
        return null
    }

    private fun splitInlineHeaderAndSuffix(rawHeader: String): Pair<String, List<String>> {
        var head = rawHeader.trim()
        val extraSegments = mutableListOf<String>()
        INLINE_PAREN_SUFFIX_REGEX.find(head)?.let { m ->
            val prefix = cleanToken(m.groupValues[1])
            val inner = cleanToken(m.groupValues[2])
            if (prefix.isNotBlank() && inner.isNotBlank()) {
                head = prefix
                extraSegments.addAll(inner.split(',').map(::cleanToken).filter { it.isNotBlank() })
            }
        }
        if (head.contains(',')) {
            val parts = head.split(',').map(::cleanToken).filter { it.isNotBlank() }
            if (parts.size >= 2) {
                head = parts.first()
                extraSegments.addAll(parts.drop(1))
            }
        }
        INLINE_DASH_SUFFIX_REGEX.find(head)?.let { m ->
            val prefix = cleanToken(m.groupValues[1])
            val tail = cleanToken(m.groupValues[2])
            if (prefix.isNotBlank() && tail.isNotBlank() &&
                (isCallbackUiChrome(tail) || parseDetailToken(tail) != null)
            ) {
                head = prefix
                extraSegments.add(tail)
            }
        }
        return head to extraSegments
    }

    private fun resolveHeaderType(
        headToken: String,
        hasVideoHint: Boolean,
        isMissedHint: Boolean,
        allowBareHeader: Boolean
    ): Pair<CallType, String?>? {
        val multiMatch = MULTI_CALL_PREFIX_REGEX.find(headToken)
        val countLabel = multiMatch?.groupValues?.getOrNull(1)?.let { "$it calls" }
        val normalizedHead = (multiMatch?.groupValues?.getOrNull(2) ?: headToken).trim()
        val lowerHead = normalizedHead.lowercase(Locale.ROOT)
        val directType = CALL_TYPE_BY_HEADER[lowerHead]
        val ambiguousKind = AMBIGUOUS_CALL_HEADERS[lowerHead]
        if (directType == null && ambiguousKind == null) return null
        if (ambiguousKind == AmbiguousCallHeaderKind.BARE_CALL && !allowBareHeader) return null

        val explicitVideoInHead = containsVideoHintInCallContext(lowerHead)
        val explicitVoiceInHead = EXPLICIT_VOICE_TOKEN_REGEX.containsMatchIn(lowerHead) && !explicitVideoInHead
        val isVideo = when {
            explicitVideoInHead -> true
            explicitVoiceInHead -> false
            directType != null -> directType.isVideo
            else -> hasVideoHint
        }
        val isMissed = isMissedHint ||
            (directType?.isMissed == true) ||
            ambiguousKind == AmbiguousCallHeaderKind.GENERIC_MISSED ||
            MISSED_CALL_HINT_REGEX.containsMatchIn(lowerHead)
        val resolvedType = when {
            isVideo && isMissed -> CallType.MISSED_VIDEO
            isVideo -> CallType.VIDEO
            isMissed -> CallType.MISSED_VOICE
            else -> CallType.VOICE
        }
        return resolvedType to countLabel
    }

    /**
     * Parses structured WhatsApp call card text (either canonical `"📞 Voice call · 2 min"`,
     * multi-line Accessibility/Notification text like `"Video call\n2 min"` / `"Missed video call"`,
     * or generic `"Missed call"` promoted by [hasVideoHint]).
     * Always prioritizes explicit video indicators ahead of generic call tokens and
     * rejects ongoing sticky active-call banners and normal conversational sentences.
     */
    fun parse(
        rawText: String?,
        hasVideoHint: Boolean = false,
        isMissedHint: Boolean = false
    ): CallMessageInfo? {
        if (rawText.isNullOrBlank()) return null
        if (isActiveOngoingCallBanner(rawText)) return null
        val rawHasVideoEmoji = rawText.replace(BIDI_REGEX, "").contains("📹")
        val rawSegments = rawText
            .replace("\r\n", "\n")
            .split('\n', '·', '•')
            .map(::cleanToken)
            .filter { it.isNotBlank() }
        if (rawSegments.isEmpty()) return null

        val (firstHead, inlineSuffixes) = splitInlineHeaderAndSuffix(rawSegments.first())
        val trailingSegments = buildList {
            addAll(inlineSuffixes)
            for (seg in rawSegments.drop(1)) {
                addAll(seg.split(',').map(::cleanToken).filter { it.isNotBlank() })
            }
        }
        val hasStructuredEvidence = trailingSegments.any { seg ->
            isCallbackUiChrome(seg) || parseDetailToken(seg) != null
        }
        val effectiveVideoHint = hasVideoHint || rawHasVideoEmoji ||
            isExplicitVideoCallIndicator(rawText) ||
            trailingSegments.any { isExplicitVideoCallIndicator(it) }
        val effectiveMissedHint = isMissedHint || trailingSegments.any { seg ->
            MISSED_CALL_HINT_REGEX.containsMatchIn(seg)
        }
        val (resolvedType, countLabel) = resolveHeaderType(
            headToken = firstHead,
            hasVideoHint = effectiveVideoHint,
            isMissedHint = effectiveMissedHint,
            allowBareHeader = effectiveVideoHint || effectiveMissedHint || hasStructuredEvidence
        ) ?: return null

        val hasDotSeparator = rawText.contains('·') || rawText.contains('•')
        var detail: String? = countLabel
        for (seg in trailingSegments) {
            if (isCallbackUiChrome(seg) ||
                isLikelyClockTimestampSegment(
                    cleanedSeg = seg,
                    hasPrecedingDetail = detail != null,
                    hasExplicitDotSeparator = hasDotSeparator
                )
            ) {
                continue
            }
            val parsedDetail = parseDetailToken(seg) ?: return null
            if (detail == null) {
                detail = parsedDetail
            } else if (!detail.contains(parsedDetail, ignoreCase = true)) {
                detail = "$detail, $parsedDetail"
            }
        }
        return CallMessageInfo(type = resolvedType, detail = detail)
    }
}

@Immutable
data class ReactionBadge(
    val emoji: String,
    val count: Int = 1
) {
    fun displayText(): String = if (count > 1) "$emoji $count" else emoji
}

object ReactionFormatter {

    private sealed interface Token {
        data class Emoji(val text: String) : Token
        data class Count(val value: Int) : Token
    }

    private fun isSeparatorOrIgnorable(cluster: String): Boolean {
        if (cluster.isBlank()) return true
        val first = cluster.codePointAt(0)
        return cluster.length == 1 && (first == ','.code || first == '·'.code || first == '•'.code || first == '|'.code)
    }

    private fun isReactionEmojiCluster(cluster: String): Boolean {
        if (cluster.isEmpty()) return false
        var hasKeycap = false
        var hasEmojiCp = false
        var i = 0
        while (i < cluster.length) {
            val cp = cluster.codePointAt(i)
            val charCount = Character.charCount(cp)
            if (cp == 0x20E3) hasKeycap = true
            val type = Character.getType(cp)
            if (cp in 0x1F000..0x1FAFF ||
                cp in 0x2600..0x27BF ||
                cp in 0x2300..0x23FF ||
                cp in 0x2B00..0x2BFF ||
                cp == 0x203C || cp == 0x2049 ||
                cp == 0x2122 || cp == 0x2139 ||
                cp in 0x2194..0x21AA ||
                cp in 0x25AA..0x25FE ||
                cp in 0x2934..0x2935 ||
                cp == 0x3030 || cp == 0x303D ||
                cp == 0x3297 || cp == 0x3299 ||
                (type == Character.OTHER_SYMBOL.toInt() && cp > 0x00FF)
            ) {
                hasEmojiCp = true
            }
            i += charCount
        }
        return hasEmojiCp || hasKeycap
    }

    fun isPureReactionString(raw: String?): Boolean {
        val text = raw?.trim()?.takeIf { it.isNotBlank() } ?: return false
        val tokens = tokenize(text, strict = true) ?: return false
        return tokens.any { it is Token.Emoji }
    }

    fun parse(raw: String?): List<ReactionBadge> {
        val text = raw?.trim()?.takeIf { it.isNotBlank() } ?: return emptyList()
        val tokens = tokenize(text, strict = false) ?: return emptyList()
        if (tokens.none { it is Token.Emoji }) return emptyList()

        val result = mutableListOf<ReactionBadge>()
        var idx = 0
        while (idx < tokens.size) {
            when (val tok = tokens[idx]) {
                is Token.Emoji -> {
                    // Collect consecutive emojis; check if multiple bare emojis share a single trailing total count
                    var endEmojiIdx = idx
                    while (endEmojiIdx + 1 < tokens.size && tokens[endEmojiIdx + 1] is Token.Emoji) {
                        endEmojiIdx++
                    }
                    val emojiRunCount = endEmojiIdx - idx + 1
                    val nextAfterRun = tokens.getOrNull(endEmojiIdx + 1)
                    if (emojiRunCount > 1 && nextAfterRun is Token.Count && endEmojiIdx + 1 == tokens.lastIndex) {
                        val combined = (idx..endEmojiIdx).joinToString(" ") { (tokens[it] as Token.Emoji).text }
                        result.add(ReactionBadge(emoji = combined, count = nextAfterRun.value.coerceAtLeast(1)))
                        idx = tokens.size
                    } else if (emojiRunCount == 1 && nextAfterRun is Token.Count) {
                        result.add(ReactionBadge(emoji = tok.text, count = nextAfterRun.value.coerceAtLeast(1)))
                        idx += 2
                    } else {
                        for (j in idx..endEmojiIdx) {
                            result.add(ReactionBadge(emoji = (tokens[j] as Token.Emoji).text, count = 1))
                        }
                        idx = endEmojiIdx + 1
                    }
                }
                is Token.Count -> {
                    idx++
                }
            }
        }
        return result
    }

    fun normalize(raw: String?): String? {
        val parsed = parse(raw)
        if (parsed.isEmpty()) return null
        return parsed.joinToString(" ") { it.displayText() }.takeIf { it.isNotBlank() }
    }

    private fun tokenize(text: String, strict: Boolean): List<Token>? {
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        val tokens = mutableListOf<Token>()
        val digitBuf = StringBuilder()

        fun flushDigits() {
            if (digitBuf.isNotEmpty()) {
                val n = digitBuf.toString().toIntOrNull()
                digitBuf.setLength(0)
                if (n != null && n in 1..9999) {
                    tokens.add(Token.Count(n))
                } else if (strict) {
                    throw IllegalArgumentException("Out-of-range digit token")
                }
            }
        }

        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val cluster = text.substring(start, end)
            when {
                cluster.length == 1 && cluster[0] in '0'..'9' -> {
                    digitBuf.append(cluster[0])
                }
                isSeparatorOrIgnorable(cluster) -> {
                    flushDigits()
                }
                isReactionEmojiCluster(cluster) -> {
                    flushDigits()
                    tokens.add(Token.Emoji(cluster))
                }
                else -> {
                    flushDigits()
                    if (strict) return null
                }
            }
            start = end
            end = iterator.next()
        }
        return try {
            flushDigits()
            tokens
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

@Immutable
data class EventData(
    val title: String,
    val dateTime: String? = null,
    val locationOrLink: String? = null,
    val description: String? = null
) {
    fun formatCanonicalText(): String {
        val lines = mutableListOf("Event · ${title.trim()}")
        dateTime?.trim()?.takeIf { it.isNotBlank() }?.let { lines.add("When: $it") }
        locationOrLink?.trim()?.takeIf { it.isNotBlank() }?.let { lines.add("Location: $it") }
        description?.trim()?.takeIf { it.isNotBlank() }?.let { lines.add(it) }
        return lines.joinToString("\n")
    }
}

object EventParser {
    private val BIDI_REGEX = Regex("[\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]")
    private val EXPLICIT_EVENT_HEADER_REGEX = Regex(
        "^(?:(?:📅|🗓️?)\\s*(?:event|אירוע)?\\s*(?:[·•:\\-–]\\s*)?|event\\s*[·•:]\\s*|אירוע\\s*[·•:]\\s*|(?:.+?\\s+)?(?:created\\s+an\\s+event|updated\\s+the\\s+event|יצר(?:/ה|ה)?\\s+אירוע|עדכן(?:/ה|ה)?\\s+אירוע)\\s*[:·•\\-–]?\\s*)(.+)$",
        RegexOption.IGNORE_CASE
    )
    private val BARE_EVENT_HEADER_REGEX = Regex(
        "^(?:(?:📅|🗓️?)\\s*(?:event|אירוע)?|event|אירוע)$",
        RegexOption.IGNORE_CASE
    )
    private val EVENT_CHROME_EXACT = setOf(
        "edit event",
        "event details",
        "view event",
        "add to calendar",
        "going",
        "maybe",
        "can't go",
        "cannot go",
        "not going",
        "respond",
        "rsvp",
        "join call",
        "whatsapp call",
        "עריכת אירוע",
        "פרטי האירוע",
        "הצג אירוע",
        "הוספה ליומן",
        "הוסף ליומן",
        "מגיע",
        "מגיעה",
        "מגיע/ה",
        "אולי",
        "לא מגיע",
        "לא מגיעה",
        "לא מגיע/ה"
    )
    private val EVENT_ATTENDEE_COUNT_REGEX = Regex(
        "^(?:\\d+\\s+(?:going|maybe|invited|people\\s+going|משתתפים|מגיעים)|going\\s*·\\s*\\d+)$",
        RegexOption.IGNORE_CASE
    )
    private val DATE_TIME_HINT_REGEX = Regex(
        "(?:\\b(?:today|tomorrow|mon(?:day)?|tue(?:sday)?|wed(?:nesday)?|thu(?:rsday)?|fri(?:day)?|sat(?:urday)?|sun(?:day)?|" +
            "jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:tember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\\b|" +
            "(?:היום|מחר|יום\\s+[א-ש]|בנוב|בדצמ|בינו|בפבר|במרץ|באפר|במאי|ביונ|ביול|באוג|בספט|באוק)|" +
            "\\b\\d{1,2}[:.]\\d{2}(?:\\s*[APap][Mm])?\\b|\\b\\d{1,2}[./-]\\d{1,2}(?:[./-]\\d{2,4})?\\b)",
        RegexOption.IGNORE_CASE
    )

    private val MULTI_WS_REGEX = Regex("\\s+")

    private fun cleanLine(raw: String): String =
        raw.replace(BIDI_REGEX, "").replace(MULTI_WS_REGEX, " ").trim()

    fun isEventChromeLine(raw: String?): Boolean {
        val cleaned = cleanLine(raw.orEmpty())
        if (cleaned.isBlank()) return true
        val lower = cleaned.lowercase(Locale.ROOT)
        return lower in EVENT_CHROME_EXACT || EVENT_ATTENDEE_COUNT_REGEX.matches(cleaned)
    }

    fun isEventText(raw: String?): Boolean = parse(raw) != null

    fun parse(rawText: String?, forceAsEvent: Boolean = false): EventData? {
        if (rawText.isNullOrBlank()) return null
        if (!forceAsEvent &&
            !rawText.contains("event", ignoreCase = true) &&
            !rawText.contains("אירוע") &&
            !rawText.contains("📅") &&
            !rawText.contains("🗓") &&
            !rawText.contains('ð')
        ) {
            return null
        }
        val lines = rawText.replace("\r\n", "\n")
            .lines()
            .map(::cleanLine)
            .filter { it.isNotBlank() && !isEventChromeLine(it) }
        if (lines.isEmpty()) return null

        val first = lines.first()
        var cursor = 1
        val title: String
        val headerMatch = EXPLICIT_EVENT_HEADER_REGEX.matchEntire(first)
        if (headerMatch != null) {
            val inlineTitle = headerMatch.groupValues[1].trim()
            if (inlineTitle.isNotBlank() && !isEventChromeLine(inlineTitle)) {
                title = inlineTitle
            } else if (lines.size >= 2) {
                title = lines[1]
                cursor = 2
            } else {
                return null
            }
        } else if (BARE_EVENT_HEADER_REGEX.matches(first)) {
            if (lines.size < 2) return null
            title = lines[1]
            cursor = 2
        } else if (forceAsEvent) {
            title = first
        } else {
            return null
        }

        if (title.isBlank() || isEventChromeLine(title)) return null

        var dateTime: String? = null
        var locationOrLink: String? = null
        val descLines = mutableListOf<String>()

        for (i in cursor until lines.size) {
            val line = lines[i]
            when {
                line.startsWith("🕒") -> {
                    val v = line.removePrefix("🕒").trim()
                    if (v.isNotBlank() && dateTime == null) dateTime = v
                }
                line.startsWith("When:", ignoreCase = true) -> {
                    val v = line.substringAfter(':').trim()
                    if (v.isNotBlank() && dateTime == null) dateTime = v
                }
                line.startsWith("📍") -> {
                    val v = line.removePrefix("📍").trim()
                    if (v.isNotBlank() && locationOrLink == null) locationOrLink = v
                }
                line.startsWith("Location:", ignoreCase = true) -> {
                    val v = line.substringAfter(':').trim()
                    if (v.isNotBlank() && locationOrLink == null) locationOrLink = v
                }
                dateTime == null && DATE_TIME_HINT_REGEX.containsMatchIn(line) -> {
                    dateTime = line.removePrefix("📅").removePrefix("🗓️").removePrefix("🗓").trim()
                }
                locationOrLink == null && (
                    line.contains("http://", ignoreCase = true) ||
                        line.contains("https://", ignoreCase = true) ||
                        (dateTime != null && i == cursor + 1 && line.length <= 90 && !line.endsWith("."))
                    ) -> {
                    locationOrLink = line
                }
                else -> {
                    descLines.add(line)
                }
            }
        }

        return EventData(
            title = title,
            dateTime = dateTime,
            locationOrLink = locationOrLink,
            description = descLines.joinToString("\n").takeIf { it.isNotBlank() }
        )
    }
}

@Immutable
data class CapturedMessage(
    val id: String,
    val groupName: String,
    val senderName: String,
    val messageText: String,
    val timestamp: Long,
    val sourcePackage: String,
    val isFromSelf: Boolean = false,
    val attachments: List<MediaAttachment> = emptyList(),
    val replyToSender: String? = null,
    val replyToText: String? = null,
    val reactions: String? = null,
    val isEdited: Boolean = false,
    val isDeleted: Boolean = false,
    val deletedAt: Long? = null,
    val occurrenceOrdinal: Int = 1,
    val mentions: List<String> = emptyList(),
    val waMessageId: String? = null
)

@Immutable
data class DeletedMessageTombstone(
    val groupKey: String,
    val messageId: String = "",
    val contentKey: String = "",
    val minuteBucket: Long = 0L,
    val deletedAtMs: Long = System.currentTimeMillis()
)

@Immutable
data class PendingDocumentRecord(
    val messageId: String,
    val groupName: String,
    val fileName: String,
    val extension: String,
    val metadataText: String? = null,
    val timestamp: Long,
    val isFromSelf: Boolean = false
)

enum class TrackedGroupSyncStatus(val label: String) {
    SYNCING("Syncing..."),
    WAITING_FOR_CHARGER("Waiting for charger"),
    PENDING_SYNC("Pending sync"),
    SYNCED("Synced"),
    SYNC_DISABLED("Sync off"),
    LOCAL_ONLY("Local only")
}

fun countMessagesForLocalDate(
    messages: List<CapturedMessage>,
    zoneId: ZoneId = ZoneId.systemDefault(),
    targetDate: LocalDate = LocalDate.now(zoneId)
): Int {
    if (messages.isEmpty()) return 0
    return messages.count { msg ->
        !msg.isDeleted &&
            msg.timestamp > 0L &&
            Instant.ofEpochMilli(msg.timestamp).atZone(zoneId).toLocalDate() == targetDate
    }
}

@Immutable
data class SyncRunSummary(
    val syncedGroups: List<String> = emptyList(),
    val skippedUpToDateGroups: List<String> = emptyList(),
    val disabledGroups: List<String> = emptyList(),
    val failedGroups: List<String> = emptyList(),
    val isFullSmartSync: Boolean = false,
    val deferredByCooldown: Boolean = false,
    val cooldownRemainingSeconds: Int = 0,
    val reason: String = "",
    val completedAtMs: Long = System.currentTimeMillis()
)

@Immutable
data class GroupSyncProgress(
    val groupKey: String,
    val displayName: String,
    val stepLabel: String,
    val fraction: Float,
    val completedItems: Int = 0,
    val totalItems: Int = 0
) {
    val clampedFraction: Float
        get() = fraction.coerceIn(0f, 1f)
}

@Immutable
data class SyncProgressState(
    val isActive: Boolean = false,
    val stepLabel: String = "",
    val currentGroupName: String = "",
    val completedSteps: Int = 0,
    val totalSteps: Int = 0,
    val isManualForce: Boolean = false,
    val overallFractionOverride: Float? = null,
    val groupProgressByKey: Map<String, GroupSyncProgress> = emptyMap()
) {
    val fraction: Float
        get() = overallFractionOverride?.coerceIn(0f, 1f) ?: computeWeightedOverallFraction()

    fun progressForGroup(whatsappTitle: String, displayName: String = whatsappTitle): GroupSyncProgress? {
        if (!isActive || groupProgressByKey.isEmpty()) return null
        groupProgressByKey[whatsappTitle]?.let { return it }
        groupProgressByKey[displayName]?.let { return it }
        val normTitle = whatsappTitle.trim().lowercase()
        val normDisplay = displayName.trim().lowercase()
        return groupProgressByKey.values.firstOrNull { entry ->
            val keyNorm = entry.groupKey.trim().lowercase()
            val dispNorm = entry.displayName.trim().lowercase()
            keyNorm == normTitle || dispNorm == normDisplay || dispNorm == normTitle || keyNorm == normDisplay
        }
    }

    fun withGroupProgress(
        groupKey: String,
        displayName: String,
        stepLabel: String,
        fraction: Float,
        completedItems: Int = 0,
        totalItems: Int = 0
    ): SyncProgressState {
        val updatedMap = HashMap<String, GroupSyncProgress>(groupProgressByKey.size + 1)
        updatedMap.putAll(groupProgressByKey)
        updatedMap[groupKey] = GroupSyncProgress(
            groupKey = groupKey,
            displayName = displayName,
            stepLabel = stepLabel,
            fraction = fraction.coerceIn(0f, 1f),
            completedItems = completedItems,
            totalItems = totalItems
        )
        return copy(
            isActive = true,
            stepLabel = stepLabel,
            currentGroupName = displayName,
            overallFractionOverride = null,
            groupProgressByKey = updatedMap
        )
    }

    fun withOverallStep(
        stepLabel: String,
        currentGroupName: String,
        completedSteps: Int,
        totalSteps: Int,
        overallFractionOverride: Float? = null
    ): SyncProgressState = copy(
        isActive = true,
        stepLabel = stepLabel,
        currentGroupName = currentGroupName,
        completedSteps = completedSteps,
        totalSteps = totalSteps,
        overallFractionOverride = overallFractionOverride
    )

    private fun computeWeightedOverallFraction(): Float {
        val total = totalSteps.coerceAtLeast(1)
        if (groupProgressByKey.isEmpty()) {
            return if (totalSteps > 0) (completedSteps.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
        }
        val groupSum = groupProgressByKey.values.sumOf { it.clampedFraction.toDouble() }.toFloat()
        val effectiveCompleted = maxOf(completedSteps.toFloat(), groupSum)
        return (effectiveCompleted / total.toFloat()).coerceIn(0f, 1f)
    }
}

@Immutable
data class PinnedMessageInfo(
    val messageText: String,
    val senderName: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis()
)

enum class GroupFilterPreset(
    val label: String,
    val description: String
) {
    EVERYTHING("Everything", "Archive all captured messages & media"),
    STUDY_MODE("Study Mode", "Skip stickers & casual voice/audio clutter"),
    DOCS_AND_LINKS("Docs & Links Only", "Keep documents, PDFs, links & key notes")
}

@Immutable
data class GroupFilterConfig(
    val excludeStickers: Boolean = false,
    val excludeVideos: Boolean = false,
    val excludeAudio: Boolean = false,
    val excludeImages: Boolean = false,
    val onlyDocsAndLinks: Boolean = false,
    val blockedKeywords: List<String> = emptyList(),
    val blockedSenders: List<String> = emptyList(),
    val onlyMentionAlerts: Boolean = false
) {
    val hasActiveFilters: Boolean
        get() = excludeStickers ||
            excludeVideos ||
            excludeAudio ||
            excludeImages ||
            onlyDocsAndLinks ||
            onlyMentionAlerts ||
            blockedKeywords.any { it.isNotBlank() } ||
            blockedSenders.any { it.isNotBlank() }

    val activeFilterCount: Int
        get() = (if (excludeStickers) 1 else 0) +
            (if (excludeVideos) 1 else 0) +
            (if (excludeAudio) 1 else 0) +
            (if (excludeImages) 1 else 0) +
            (if (onlyDocsAndLinks) 1 else 0) +
            (if (onlyMentionAlerts) 1 else 0) +
            blockedKeywords.count { it.isNotBlank() } +
            blockedSenders.count { it.isNotBlank() }

    fun activePresetOrNull(): GroupFilterPreset? = when {
        !hasActiveFilters -> GroupFilterPreset.EVERYTHING
        onlyDocsAndLinks && blockedKeywords.isEmpty() && blockedSenders.isEmpty() && !onlyMentionAlerts ->
            GroupFilterPreset.DOCS_AND_LINKS
        excludeStickers && excludeAudio && !excludeVideos && !excludeImages && !onlyDocsAndLinks &&
            blockedKeywords.isEmpty() && blockedSenders.isEmpty() && !onlyMentionAlerts ->
            GroupFilterPreset.STUDY_MODE
        else -> null
    }

    fun applyPreset(preset: GroupFilterPreset): GroupFilterConfig = when (preset) {
        GroupFilterPreset.EVERYTHING -> copy(
            excludeStickers = false,
            excludeVideos = false,
            excludeAudio = false,
            excludeImages = false,
            onlyDocsAndLinks = false
        )
        GroupFilterPreset.STUDY_MODE -> copy(
            excludeStickers = true,
            excludeVideos = false,
            excludeAudio = true,
            excludeImages = false,
            onlyDocsAndLinks = false
        )
        GroupFilterPreset.DOCS_AND_LINKS -> copy(
            excludeStickers = true,
            excludeVideos = true,
            excludeAudio = true,
            excludeImages = true,
            onlyDocsAndLinks = true
        )
    }

    fun blocksCategory(category: MediaCategory): Boolean = when (category) {
        MediaCategory.STICKERS -> excludeStickers || onlyDocsAndLinks
        MediaCategory.VIDEOS -> excludeVideos || onlyDocsAndLinks
        MediaCategory.VOICEMAILS, MediaCategory.AUDIO -> excludeAudio || onlyDocsAndLinks
        MediaCategory.IMAGES -> excludeImages || onlyDocsAndLinks
        MediaCategory.DOCUMENTS -> false
    }

    fun normalized(): GroupFilterConfig = copy(
        blockedKeywords = blockedKeywords
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .take(MAX_BLOCKED_KEYWORDS),
        blockedSenders = blockedSenders
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .take(MAX_BLOCKED_SENDERS)
    )

    companion object {
        const val MAX_BLOCKED_KEYWORDS = 40
        const val MAX_BLOCKED_SENDERS = 40
        val NONE = GroupFilterConfig()

        fun parseKeywordsInput(raw: String): List<String> =
            raw.split(',', '\n', ';')
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinctBy { it.lowercase(Locale.ROOT) }
                .take(MAX_BLOCKED_KEYWORDS)

        fun parseSendersInput(raw: String): List<String> =
            raw.split(',', '\n', ';')
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinctBy { it.lowercase(Locale.ROOT) }
                .take(MAX_BLOCKED_SENDERS)
    }
}

@Immutable
data class TrackedGroupConfig(
    val whatsappTitle: String,
    val displayName: String = whatsappTitle,
    val folderName: String,
    val orderIndex: Int = 0,
    val driveLink: String = "",
    val pinnedMessage: PinnedMessageInfo? = null,
    val alwaysAutoSyncImmediate: Boolean = false,
    val syncEnabled: Boolean = true,
    val avatarDataUri: String? = null,
    val avatarUpdatedAtMs: Long = 0L,
    val lastIconHash: String? = null,
    val isIncognito: Boolean = false,
    val obfuscateFolderName: Boolean = false,
    val filters: GroupFilterConfig = GroupFilterConfig.NONE,
    val customAccentHex: String? = null,
    val resolvedAvatarHex: String? = null,
    val mentionAlertEnabled: Boolean = false,
    val initialHistoryScannedAtMs: Long = 0L,
    val chatJid: String? = null
)

@Immutable
data class TrackedGroupSummary(
    val name: String,
    val folderName: String,
    val messageCount: Int,
    val lastMessage: CapturedMessage?,
    val whatsappTitle: String = name,
    val displayName: String = name,
    val orderIndex: Int = 0,
    val driveLink: String = "",
    val id: String = "group_${whatsappTitle.lowercase()}",
    val syncStatus: TrackedGroupSyncStatus = TrackedGroupSyncStatus.LOCAL_ONLY,
    val alwaysAutoSyncImmediate: Boolean = false,
    val syncEnabled: Boolean = true,
    val todayMessageCount: Int = messageCount,
    val avatarDataUri: String? = null,
    val lastSenderLabel: String = "",
    val lastPreviewText: String = "",
    val lastPreviewTime: String = "",
    val isIncognito: Boolean = false,
    val obfuscateFolderName: Boolean = false,
    val filters: GroupFilterConfig = GroupFilterConfig.NONE,
    val customAccentHex: String? = null,
    val resolvedAvatarHex: String? = null,
    val mentionAlertEnabled: Boolean = false,
    val initialHistoryScannedAtMs: Long = 0L
)

@Immutable
data class MessageUpdateEvent(
    val groupName: String,
    val folderName: String,
    val addedMessages: List<CapturedMessage>,
    val updatedCount: Int,
    val totalGroupMessageCount: Int,
    val latestTimestampMs: Long,
    val emittedAtMs: Long = System.currentTimeMillis()
)

/**
 * Lightweight, non-blocking in-process event bus decoupling instant UI/WebView updates
 * from asynchronous Drive/SAF/GAS network sync.
 */
class LiveMessageEventBus(
    extraBufferCapacity: Int = 64
) {
    private val _events = kotlinx.coroutines.flow.MutableSharedFlow<MessageUpdateEvent>(
        replay = 0,
        extraBufferCapacity = extraBufferCapacity,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST
    )
    val events: kotlinx.coroutines.flow.SharedFlow<MessageUpdateEvent> = _events

    fun emit(event: MessageUpdateEvent): Boolean = _events.tryEmit(event)
}

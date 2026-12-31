package com.veltz_org.wadrivesync.data.html

import com.veltz_org.wadrivesync.service.NotificationParser
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Continuous letter-based HSL color spectrum (0–359° hue) for message sender names.
 *
 * Saturation and lightness are locked per theme for comfortable readability:
 * - Light mode: `hsl(H, 72%, 36%)` against white / light cards
 * - Dark mode: `hsl(H, 75%, 72%)` against dark cards
 */
object SenderColorPalette {

    const val LIGHT_SATURATION_PERCENT = 72
    const val LIGHT_LIGHTNESS_PERCENT = 36
    const val DARK_SATURATION_PERCENT = 75
    const val DARK_LIGHTNESS_PERCENT = 72

    const val AVATAR_MIN_SATURATION_PERCENT = 56
    const val AVATAR_MAX_SATURATION_PERCENT = 76
    const val AVATAR_MIN_LIGHTNESS_PERCENT = 32
    const val AVATAR_MAX_LIGHTNESS_PERCENT = 66

    data class GroupAvatarColors(
        val backgroundArgb: Long,
        val foregroundArgb: Long,
        val backgroundHex: String,
        val foregroundHex: String,
        val hue: Int,
        val saturationPercent: Int,
        val lightnessPercent: Int
    )

    private val LEADING_TILDE_OR_SPACE_REGEX = Regex("^[~@\\s\\u200E\\u200F]+")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    private data class AvatarHslAnchor(
        val hue: Int,
        val saturationPercent: Int,
        val lightnessPercent: Int
    )

    // 24 perceptually distinct, high-clarity anchor colors ordered for maximum visual contrast
    // between consecutive and nearby picks across the full spectrum.
    private val DISTINCT_AVATAR_ANCHORS: List<AvatarHslAnchor> = listOf(
        AvatarHslAnchor(348, 74, 44), // Crimson Rose
        AvatarHslAnchor(205, 76, 44), // Ocean Blue
        AvatarHslAnchor(142, 66, 36), // Emerald Green
        AvatarHslAnchor(24, 76, 52),  // Vivid Orange
        AvatarHslAnchor(266, 68, 56), // Royal Violet
        AvatarHslAnchor(174, 72, 34), // Deep Teal
        AvatarHslAnchor(44, 76, 54),  // Warm Amber (high contrast black/white)
        AvatarHslAnchor(320, 70, 44), // Berry Magenta
        AvatarHslAnchor(222, 74, 50), // Cobalt Blue
        AvatarHslAnchor(88, 66, 42),  // Fresh Lime
        AvatarHslAnchor(292, 64, 46), // Orchid Purple
        AvatarHslAnchor(188, 74, 42), // Cyan-Cerulean
        AvatarHslAnchor(6, 74, 48),   // Coral Red
        AvatarHslAnchor(242, 68, 58), // Soft Indigo
        AvatarHslAnchor(158, 68, 36), // Deep Jade
        AvatarHslAnchor(34, 76, 56),  // Tangerine Gold
        AvatarHslAnchor(334, 72, 48), // Magenta Rose
        AvatarHslAnchor(212, 66, 35), // Navy Azure
        AvatarHslAnchor(120, 58, 40), // Leaf Green
        AvatarHslAnchor(16, 72, 42),  // Terracotta
        AvatarHslAnchor(278, 62, 48), // Rich Plum
        AvatarHslAnchor(196, 74, 56), // Bright Sky Cyan
        AvatarHslAnchor(64, 70, 46),  // Chartreuse
        AvatarHslAnchor(356, 68, 38)  // Burgundy
    )

    private const val MIN_DISTINCT_RGB_DISTANCE = 95.0
    private const val MIN_DISTINCT_HUE_DEGREES = 26

    fun normalizeGroupAvatarKey(rawGroupName: String): String {
        val repaired = NotificationParser.repairMojibake(rawGroupName)
        val cleaned = NotificationParser.cleanBiDi(repaired)
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
            .lowercase(Locale.ROOT)
        return cleaned.ifBlank { "group" }
    }

    internal fun fullNameHash64(normalizedName: String): Long {
        var h = -3750763034362895579L // 64-bit FNV-1a offset basis (0xcbf29ce484222325)
        var i = 0
        var cpIndex = 1L
        while (i < normalizedName.length) {
            val cp = normalizedName.codePointAt(i)
            val mixedCp = cp.toLong() xor (cpIndex * -7046029254386353131L)
            h = (h xor mixedCp) * 1099511628211L
            i += Character.charCount(cp)
            cpIndex++
        }
        // Stafford Mix13 64-bit avalanche finalizer so every character across the full name affects all bits
        h = (h xor (h ushr 30)) * -4658895280553007687L
        h = (h xor (h ushr 27)) * -7723592293110705685L
        h = h xor (h ushr 31)
        return h
    }

    private fun buildGroupAvatarColors(
        hue: Int,
        saturation: Int,
        lightness: Int
    ): GroupAvatarColors {
        val normHue = ((hue % 360) + 360) % 360
        val clampedSat = saturation.coerceIn(AVATAR_MIN_SATURATION_PERCENT, AVATAR_MAX_SATURATION_PERCENT)
        val clampedLight = lightness.coerceIn(AVATAR_MIN_LIGHTNESS_PERCENT, AVATAR_MAX_LIGHTNESS_PERCENT)
        val bgArgb = hslToArgb(normHue, clampedSat, clampedLight)
        val whiteArgb = 0xFFFFFFFFL
        val blackArgb = 0xFF000000L
        val useWhiteText = contrastRatio(whiteArgb, bgArgb) >= contrastRatio(blackArgb, bgArgb)
        val fgArgb = if (useWhiteText) whiteArgb else blackArgb
        val bgHex = String.format(Locale.ROOT, "#%06X", (bgArgb and 0xFFFFFFL).toInt())
        val fgHex = if (useWhiteText) "#FFFFFF" else "#000000"
        return GroupAvatarColors(
            backgroundArgb = bgArgb,
            foregroundArgb = fgArgb,
            backgroundHex = bgHex,
            foregroundHex = fgHex,
            hue = normHue,
            saturationPercent = clampedSat,
            lightnessPercent = clampedLight
        )
    }

    internal fun groupAvatarColorsFromHex(hex: String): GroupAvatarColors? {
        val cleaned = hex.trim()
        val raw = if (cleaned.startsWith("#")) cleaned.substring(1) else cleaned
        if (raw.length != 6) return null
        val rgb = raw.toIntOrNull(16) ?: return null
        val bgArgb = 0xFF000000L or (rgb.toLong() and 0xFFFFFFL)
        val r = (rgb ushr 16) and 0xFF
        val g = (rgb ushr 8) and 0xFF
        val b = rgb and 0xFF
        val rf = r / 255.0
        val gf = g / 255.0
        val bf = b / 255.0
        val maxC = maxOf(rf, gf, bf)
        val minC = minOf(rf, gf, bf)
        val delta = maxC - minC
        val l = (maxC + minC) / 2.0
        val s = if (delta == 0.0) 0.0 else delta / (1.0 - abs(2.0 * l - 1.0))
        val hDeg = when {
            delta == 0.0 -> 0.0
            maxC == rf -> 60.0 * (((gf - bf) / delta) % 6.0)
            maxC == gf -> 60.0 * (((bf - rf) / delta) + 2.0)
            else -> 60.0 * (((rf - gf) / delta) + 4.0)
        }
        val normHue = (((hDeg.roundToInt()) % 360) + 360) % 360
        val whiteArgb = 0xFFFFFFFFL
        val blackArgb = 0xFF000000L
        val useWhiteText = contrastRatio(whiteArgb, bgArgb) >= contrastRatio(blackArgb, bgArgb)
        val fgArgb = if (useWhiteText) whiteArgb else blackArgb
        return GroupAvatarColors(
            backgroundArgb = bgArgb,
            foregroundArgb = fgArgb,
            backgroundHex = String.format(Locale.ROOT, "#%06X", rgb and 0xFFFFFF),
            foregroundHex = if (useWhiteText) "#FFFFFF" else "#000000",
            hue = normHue,
            saturationPercent = (s * 100.0).roundToInt().coerceIn(0, 100),
            lightnessPercent = (l * 100.0).roundToInt().coerceIn(0, 100)
        )
    }

    /**
     * Weighted Redmean RGB perceptual distance (~0..765) between two opaque ARGB colors.
     */
    internal fun perceptualColorDistance(argbA: Long, argbB: Long): Double {
        val r1 = ((argbA ushr 16) and 0xFF).toDouble()
        val g1 = ((argbA ushr 8) and 0xFF).toDouble()
        val b1 = (argbA and 0xFF).toDouble()
        val r2 = ((argbB ushr 16) and 0xFF).toDouble()
        val g2 = ((argbB ushr 8) and 0xFF).toDouble()
        val b2 = (argbB and 0xFF).toDouble()
        val rMean = (r1 + r2) * 0.5
        val dR = r1 - r2
        val dG = g1 - g2
        val dB = b1 - b2
        val distSq = (2.0 + rMean / 256.0) * dR * dR +
            4.0 * dG * dG +
            (2.0 + (255.0 - rMean) / 256.0) * dB * dB
        return kotlin.math.sqrt(distSq)
    }

    private fun circularHueDistance(hueA: Int, hueB: Int): Int {
        val diff = abs(hueA - hueB) % 360
        return minOf(diff, 360 - diff)
    }

    /**
     * Hashes the ENTIRE normalized group name (all characters) to produce a rich, varied
     * avatar background color (saturation clamped to 56..76%, lightness clamped to 32..66%
     * so backgrounds are never pure black or pure white), and automatically picks crisp
     * white (#FFFFFF) or black (#000000) for the letter based on WCAG relative luminance.
     */
    fun avatarColorsForGroup(rawGroupName: String): GroupAvatarColors {
        val key = normalizeGroupAvatarKey(rawGroupName)
        val hash = fullNameHash64(key)
        val hue = ((hash and 0x7FFFFFFFL) % 360L).toInt()
        val satSpan = AVATAR_MAX_SATURATION_PERCENT - AVATAR_MIN_SATURATION_PERCENT + 1
        val lightSpan = AVATAR_MAX_LIGHTNESS_PERCENT - AVATAR_MIN_LIGHTNESS_PERCENT + 1
        val saturation = AVATAR_MIN_SATURATION_PERCENT + (((hash ushr 20) and 0xFFFFL) % satSpan).toInt()
        val lightness = AVATAR_MIN_LIGHTNESS_PERCENT + (((hash ushr 36) and 0xFFFFL) % lightSpan).toInt()
        return buildGroupAvatarColors(hue, saturation, lightness)
    }

    /**
     * Assigns clearly distinct, well-spaced avatar colors across a combined list of groups
     * (e.g. tracked groups followed by recently detected chats), preventing hue and shade
     * collisions while preserving any user-customized hex accents and keeping already-tracked
     * groups ahead of newly detected chats.
     */
    fun assignDistinctAvatarColors(
        orderedGroupNames: List<String>,
        customHexByGroup: Map<String, String?> = emptyMap()
    ): Map<String, GroupAvatarColors> {
        if (orderedGroupNames.isEmpty()) return emptyMap()
        val resultByNormKey = HashMap<String, GroupAvatarColors>(orderedGroupNames.size)
        val customByNormKey = HashMap<String, GroupAvatarColors>(customHexByGroup.size)
        for ((rawName, rawHex) in customHexByGroup) {
            if (!rawHex.isNullOrBlank()) {
                val parsed = groupAvatarColorsFromHex(rawHex)
                if (parsed != null) {
                    val norm = normalizeGroupAvatarKey(rawName)
                    customByNormKey[norm] = parsed
                }
            }
        }

        val usedColors = ArrayList<GroupAvatarColors>(orderedGroupNames.size)
        // Reserve explicit custom colors first so auto-assigned groups avoid colliding with them
        for (groupName in orderedGroupNames) {
            val norm = normalizeGroupAvatarKey(groupName)
            val custom = customByNormKey[norm]
            if (custom != null && !resultByNormKey.containsKey(norm)) {
                resultByNormKey[norm] = custom
                usedColors.add(custom)
            }
        }

        val anchorPalette = DISTINCT_AVATAR_ANCHORS.map { anchor ->
            buildGroupAvatarColors(anchor.hue, anchor.saturationPercent, anchor.lightnessPercent)
        }
        val usedAnchorIndices = HashSet<Int>()

        for (groupName in orderedGroupNames) {
            val norm = normalizeGroupAvatarKey(groupName)
            if (resultByNormKey.containsKey(norm)) continue

            val base = avatarColorsForGroup(groupName)
            val collidesWithUsed = usedColors.any { existing ->
                perceptualColorDistance(base.backgroundArgb, existing.backgroundArgb) < MIN_DISTINCT_RGB_DISTANCE ||
                    circularHueDistance(base.hue, existing.hue) < MIN_DISTINCT_HUE_DEGREES
            }
            val chosen = if (!collidesWithUsed && usedColors.size < anchorPalette.size) {
                base
            } else {
                val hash = fullNameHash64(norm)
                val unusedIndices = anchorPalette.indices.filter { it !in usedAnchorIndices }
                if (unusedIndices.isNotEmpty()) {
                    var bestIdx = unusedIndices.first()
                    var bestScore = -1.0
                    val rot = ((hash and 0x7FFFFFFFL) % anchorPalette.size).toInt()
                    val rotatedUnused = unusedIndices.sortedBy { (it - rot + anchorPalette.size) % anchorPalette.size }
                    for (idx in rotatedUnused) {
                        val candidate = anchorPalette[idx]
                        val score = if (usedColors.isEmpty()) {
                            1000.0
                        } else {
                            var minDist = Double.MAX_VALUE
                            for (used in usedColors) {
                                val d = perceptualColorDistance(candidate.backgroundArgb, used.backgroundArgb) +
                                    circularHueDistance(candidate.hue, used.hue) * 1.4
                                if (d < minDist) minDist = d
                            }
                            minDist
                        }
                        if (score > bestScore + 1.0) {
                            bestScore = score
                            bestIdx = idx
                        }
                    }
                    usedAnchorIndices.add(bestIdx)
                    anchorPalette[bestIdx]
                } else {
                    // >24 groups: generate well-spaced golden-angle candidates maximizing min distance
                    val baseHue = ((hash and 0x7FFFFFFFL) % 360L).toInt()
                    var bestCand = base
                    var bestScore = -1.0
                    val recentWindow = if (usedColors.size > 24) usedColors.takeLast(24) else usedColors
                    for (step in 0 until 12) {
                        val h = ((baseHue + (step * 137.508).roundToInt()) % 360 + 360) % 360
                        val s = 60 + ((step * 7) % 17)
                        val l = 36 + ((step * 11) % 24)
                        val cand = buildGroupAvatarColors(h, s, l)
                        var minDist = Double.MAX_VALUE
                        for (used in recentWindow) {
                            val d = perceptualColorDistance(cand.backgroundArgb, used.backgroundArgb) +
                                circularHueDistance(cand.hue, used.hue) * 1.2
                            if (d < minDist) minDist = d
                        }
                        if (minDist > bestScore) {
                            bestScore = minDist
                            bestCand = cand
                        }
                    }
                    bestCand
                }
            }
            resultByNormKey[norm] = chosen
            usedColors.add(chosen)
        }

        val finalMap = LinkedHashMap<String, GroupAvatarColors>(orderedGroupNames.size)
        for (groupName in orderedGroupNames) {
            val norm = normalizeGroupAvatarKey(groupName)
            finalMap[groupName] = resultByNormKey[norm] ?: avatarColorsForGroup(groupName)
        }
        return finalMap
    }

    fun normalizeSenderKey(rawSenderName: String): String {
        val repaired = NotificationParser.repairMojibake(rawSenderName)
        val cleaned = NotificationParser.cleanBiDi(repaired)
            .replace(LEADING_TILDE_OR_SPACE_REGEX, "")
            .trimEnd(':')
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
            .lowercase(Locale.ROOT)
        return cleaned.ifBlank { "member" }
    }

    /**
     * Derives a deterministic hue in `0..359` from the normalized sender's characters/letters.
     */
    fun hueForSender(rawSenderName: String): Int {
        val key = normalizeSenderKey(rawSenderName)
        var hash = 0x811c9dc5.toInt()
        for (ch in key) {
            hash = hash xor ch.code
            hash *= 0x01000193
        }
        // Final avalanche mix so short names spread cleanly across the 360° wheel.
        hash = hash xor (hash ushr 16)
        hash *= 0x85ebca6b.toInt()
        hash = hash xor (hash ushr 13)
        return (hash and 0x7FFFFFFF) % 360
    }

    fun hslCssForSender(rawSenderName: String, isDarkTheme: Boolean): String {
        val hue = hueForSender(rawSenderName)
        return if (isDarkTheme) {
            "hsl($hue, ${DARK_SATURATION_PERCENT}%, ${DARK_LIGHTNESS_PERCENT}%)"
        } else {
            "hsl($hue, ${LIGHT_SATURATION_PERCENT}%, ${LIGHT_LIGHTNESS_PERCENT}%)"
        }
    }

    fun argbForSender(rawSenderName: String, isDarkTheme: Boolean): Long {
        val hue = hueForSender(rawSenderName)
        return if (isDarkTheme) {
            hslToArgb(hue, DARK_SATURATION_PERCENT, DARK_LIGHTNESS_PERCENT)
        } else {
            hslToArgb(hue, LIGHT_SATURATION_PERCENT, LIGHT_LIGHTNESS_PERCENT)
        }
    }

    fun hexForSender(rawSenderName: String, isDarkTheme: Boolean): String {
        val rgb = (argbForSender(rawSenderName, isDarkTheme) and 0xFFFFFFL).toInt()
        return String.format(Locale.ROOT, "#%06X", rgb)
    }

    fun hslToArgb(hueDegrees: Int, saturationPercent: Int, lightnessPercent: Int): Long {
        val h = ((hueDegrees % 360) + 360) % 360
        val s = (saturationPercent.coerceIn(0, 100)) / 100.0
        val l = (lightnessPercent.coerceIn(0, 100)) / 100.0
        val c = (1.0 - abs(2.0 * l - 1.0)) * s
        val x = c * (1.0 - abs((h / 60.0) % 2.0 - 1.0))
        val m = l - c / 2.0
        val (rPrime, gPrime, bPrime) = when {
            h < 60 -> Triple(c, x, 0.0)
            h < 120 -> Triple(x, c, 0.0)
            h < 180 -> Triple(0.0, c, x)
            h < 240 -> Triple(0.0, x, c)
            h < 300 -> Triple(x, 0.0, c)
            else -> Triple(c, 0.0, x)
        }
        val r = ((rPrime + m) * 255.0).roundToInt().coerceIn(0, 255)
        val g = ((gPrime + m) * 255.0).roundToInt().coerceIn(0, 255)
        val b = ((bPrime + m) * 255.0).roundToInt().coerceIn(0, 255)
        return 0xFF000000L or (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong()
    }

    internal fun relativeLuminance(argb: Long): Double {
        fun linearize(channel8: Int): Double {
            val srgb = channel8 / 255.0
            return if (srgb <= 0.03928) srgb / 12.92 else ((srgb + 0.055) / 1.055).pow(2.4)
        }
        val r = linearize(((argb ushr 16) and 0xFF).toInt())
        val g = linearize(((argb ushr 8) and 0xFF).toInt())
        val b = linearize((argb and 0xFF).toInt())
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    internal fun contrastRatio(foregroundArgb: Long, backgroundArgb: Long): Double {
        val l1 = relativeLuminance(foregroundArgb)
        val l2 = relativeLuminance(backgroundArgb)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    internal fun hslLightness(argb: Long): Double {
        val r = ((argb ushr 16) and 0xFF).toInt() / 255.0
        val g = ((argb ushr 8) and 0xFF).toInt() / 255.0
        val b = (argb and 0xFF).toInt() / 255.0
        return (maxOf(r, g, b) + minOf(r, g, b)) / 2.0
    }
}

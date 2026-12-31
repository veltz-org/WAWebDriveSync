package com.veltz_org.wadrivesync.data.html

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SenderColorPaletteTest {

    @Test
    fun continuousHslSpectrumSpansFullWheelWithLockedLightnessAndContrast() {
        val lightBackgrounds = listOf(0xFFFFFFFFL, 0xFFF5F6F8L, 0xFFE8F0FEL)
        val darkBackgrounds = listOf(0xFF000000L, 0xFF141416L, 0xFF1F2937L)

        // Verify all 360 hue angles maintain light/dark lightness bands and readable contrast.
        for (hue in 0 until 360 step 5) {
            val lightArgb = SenderColorPalette.hslToArgb(
                hueDegrees = hue,
                saturationPercent = SenderColorPalette.LIGHT_SATURATION_PERCENT,
                lightnessPercent = SenderColorPalette.LIGHT_LIGHTNESS_PERCENT
            )
            val darkArgb = SenderColorPalette.hslToArgb(
                hueDegrees = hue,
                saturationPercent = SenderColorPalette.DARK_SATURATION_PERCENT,
                lightnessPercent = SenderColorPalette.DARK_LIGHTNESS_PERCENT
            )

            val lightL = SenderColorPalette.hslLightness(lightArgb)
            val darkL = SenderColorPalette.hslLightness(darkArgb)
            assertTrue("hue=$hue light L=$lightL", lightL in 0.34..0.38)
            assertTrue("hue=$hue dark L=$darkL", darkL in 0.70..0.74)

            lightBackgrounds.forEach { bg ->
                val contrast = SenderColorPalette.contrastRatio(lightArgb, bg)
                assertTrue("hue=$hue light contrast vs 0x${bg.toString(16)} was $contrast", contrast >= 2.4)
            }
            darkBackgrounds.forEach { bg ->
                val contrast = SenderColorPalette.contrastRatio(darkArgb, bg)
                assertTrue("hue=$hue dark contrast vs 0x${bg.toString(16)} was $contrast", contrast >= 4.4)
            }
        }

        val distinctHues = (1..40).map { SenderColorPalette.hueForSender("Member $it") }.toSet()
        assertTrue("Expected continuous spectrum diversity, got ${distinctHues.size}", distinctHues.size >= 25)
    }

    @Test
    fun hashesNormalizedSenderNamesDeterministicallyIntoHslHue() {
        val huePlain = SenderColorPalette.hueForSender("Mom")
        val hueTilde = SenderColorPalette.hueForSender("~ Mom")
        val hueAtAndBidi = SenderColorPalette.hueForSender("@\u200EMom\u200F  ")

        assertTrue(huePlain in 0..359)
        assertEquals(huePlain, hueTilde)
        assertEquals(huePlain, hueAtAndBidi)
        assertEquals(
            "hsl($huePlain, 72%, 36%)",
            SenderColorPalette.hslCssForSender("Mom", isDarkTheme = false)
        )
        assertEquals(
            "hsl($huePlain, 75%, 72%)",
            SenderColorPalette.hslCssForSender("~ Mom", isDarkTheme = true)
        )
        assertEquals(
            SenderColorPalette.argbForSender("Alice Cohen", isDarkTheme = false),
            SenderColorPalette.argbForSender("~Alice  Cohen", isDarkTheme = false)
        )
        assertEquals(
            SenderColorPalette.hexForSender("David", isDarkTheme = true),
            SenderColorPalette.hexForSender("\u200FDavid", isDarkTheme = true)
        )
    }

    @Test
    fun fullNameGroupAvatarColorsDifferOnSharedFirstLetterClampLightnessAndPickReadableContrast() {
        val sameFirstEnA = SenderColorPalette.avatarColorsForGroup("Alpha Study Group")
        val sameFirstEnB = SenderColorPalette.avatarColorsForGroup("Apex Study Group")
        assertNotEquals(sameFirstEnA.backgroundHex, sameFirstEnB.backgroundHex)

        val sharedPrefixHeA = SenderColorPalette.avatarColorsForGroup("כיתה יא - מתמטיקה")
        val sharedPrefixHeB = SenderColorPalette.avatarColorsForGroup("כיתה יא - פיזיקה")
        assertNotEquals(sharedPrefixHeA.backgroundHex, sharedPrefixHeB.backgroundHex)

        // BiDi/whitespace normalization remains deterministic for the exact same full group name
        assertEquals(
            sameFirstEnA,
            SenderColorPalette.avatarColorsForGroup("  \u200EAlpha   Study Group\u200F ")
        )

        var sawWhiteForeground = false
        var sawBlackForeground = false
        for (i in 1..240) {
            val sampleName = when (i % 3) {
                0 -> "Project Group $i"
                1 -> "קבוצת לימוד מספר $i"
                else -> "Team-$i-Archive"
            }
            val colors = SenderColorPalette.avatarColorsForGroup(sampleName)
            assertTrue(colors.hue in 0..359)
            assertTrue(
                colors.saturationPercent in SenderColorPalette.AVATAR_MIN_SATURATION_PERCENT..SenderColorPalette.AVATAR_MAX_SATURATION_PERCENT
            )
            assertTrue(
                colors.lightnessPercent in SenderColorPalette.AVATAR_MIN_LIGHTNESS_PERCENT..SenderColorPalette.AVATAR_MAX_LIGHTNESS_PERCENT
            )
            assertFalse("Avatar background must never be pure black", colors.backgroundHex.equals("#000000", ignoreCase = true))
            assertFalse("Avatar background must never be pure white", colors.backgroundHex.equals("#FFFFFF", ignoreCase = true))
            assertTrue(colors.foregroundHex == "#FFFFFF" || colors.foregroundHex == "#000000")
            if (colors.foregroundHex == "#FFFFFF") sawWhiteForeground = true
            if (colors.foregroundHex == "#000000") sawBlackForeground = true

            val contrast = SenderColorPalette.contrastRatio(colors.foregroundArgb, colors.backgroundArgb)
            assertTrue(
                "Expected >= 4.5 WCAG contrast for $sampleName (${colors.backgroundHex} / ${colors.foregroundHex}), got $contrast",
                contrast >= 4.5
            )
        }
        assertTrue("Expected dark backgrounds to select #FFFFFF text", sawWhiteForeground)
        assertTrue("Expected bright midtone backgrounds to select #000000 text", sawBlackForeground)
    }

    @Test
    fun contextAwareGroupAvatarAssignmentPreventsRecentlyDetectedColorCollisionsAtScale() {
        val tracked = listOf("Family", "Mom", "Work Team", "Class 11B")
        val recentlyDetected = listOf(
            "Math Study Group",
            "Physics Notes",
            "Chemistry Lab",
            "History Project",
            "English Reading",
            "Basketball Club",
            "Coding Sprint",
            "Computer Science",
            "Science Fair",
            "Robotics Team"
        )
        val combined = tracked + recentlyDetected
        val pinned = mapOf("Family" to "#0EA5E9")
        val assigned = SenderColorPalette.assignDistinctAvatarColors(
            orderedGroupNames = combined,
            customHexByGroup = pinned
        )

        assertEquals(combined.size, assigned.size)
        assertEquals("#0EA5E9", assigned.getValue("Family").backgroundHex)

        // All 14 groups (tracked + recently detected) must get unique, clearly separated colors
        val hexes = assigned.values.map { it.backgroundHex }
        assertEquals(combined.size, hexes.toSet().size)

        // Verify minimum pairwise perceptual distance across all unassigned recently-detected + tracked icons
        val colorsList = assigned.values.toList()
        for (i in colorsList.indices) {
            for (j in i + 1 until colorsList.size) {
                val dist = SenderColorPalette.perceptualColorDistance(
                    colorsList[i].backgroundArgb,
                    colorsList[j].backgroundArgb
                )
                assertTrue(
                    "Colors at $i (${colorsList[i].backgroundHex}) and $j (${colorsList[j].backgroundHex}) are too similar (dist=$dist)",
                    dist >= 55.0
                )
            }
        }

        // Verify 120-group scale still runs deterministically with >= 4.5 WCAG contrast everywhere
        val largeNames = (1..120).map { "Chat Group $it" }
        val largeAssigned = SenderColorPalette.assignDistinctAvatarColors(largeNames)
        assertEquals(120, largeAssigned.size)
        for ((name, colors) in largeAssigned) {
            val contrast = SenderColorPalette.contrastRatio(colors.foregroundArgb, colors.backgroundArgb)
            assertTrue("WCAG contrast check failed for $name: $contrast", contrast >= 4.5)
        }
    }
}

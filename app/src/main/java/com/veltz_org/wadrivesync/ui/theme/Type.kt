package com.veltz_org.wadrivesync.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.veltz_org.wadrivesync.R
import com.veltz_org.wadrivesync.data.model.AppFontScale

/**
 * Bundled Plus Jakarta Sans family adopted from AutoSpot's Material 3 Expressive design system.
 * Used as WADriveSync's official app font when [useSystemFont] is false.
 */
val PlusJakartaSans = FontFamily(
    Font(R.font.plus_jakarta_sans_regular, FontWeight.Normal),
    Font(R.font.plus_jakarta_sans_medium, FontWeight.Medium),
    Font(R.font.plus_jakarta_sans_semibold, FontWeight.SemiBold),
    Font(R.font.plus_jakarta_sans_bold, FontWeight.Bold)
)

private fun scaleTextStyle(style: TextStyle, factor: Float, fontFamily: FontFamily): TextStyle {
    val scaledSize = if (factor != 1.0f && style.fontSize != TextUnit.Unspecified) style.fontSize * factor else style.fontSize
    val scaledLine = if (factor != 1.0f && style.lineHeight != TextUnit.Unspecified) style.lineHeight * factor else style.lineHeight
    return style.copy(
        fontFamily = fontFamily,
        fontSize = scaledSize,
        lineHeight = scaledLine
    )
}

internal fun buildWADriveSyncTypography(
    fontScale: AppFontScale,
    useSystemFont: Boolean = false
): Typography {
    // Restored classic WADriveSync system default font (clean Roboto / Hebrew sans-serif)
    val family = if (useSystemFont) FontFamily.Default else FontFamily.Default
    val f = fontScale.scaleFactor
    val defaults = Typography()
    return Typography(
        displayLarge = scaleTextStyle(defaults.displayLarge, f, family),
        displayMedium = scaleTextStyle(defaults.displayMedium, f, family),
        displaySmall = scaleTextStyle(defaults.displaySmall, f, family),
        headlineLarge = scaleTextStyle(
            TextStyle(
                fontFamily = family,
                fontWeight = FontWeight.Bold,
                fontSize = 30.sp,
                lineHeight = 36.sp,
                letterSpacing = (-0.7).sp
            ),
            f,
            family
        ),
        headlineMedium = scaleTextStyle(
            TextStyle(
                fontFamily = family,
                fontWeight = FontWeight.Bold,
                fontSize = 24.sp,
                lineHeight = 30.sp,
                letterSpacing = (-0.5).sp
            ),
            f,
            family
        ),
        headlineSmall = scaleTextStyle(
            TextStyle(
                fontFamily = family,
                fontWeight = FontWeight.Bold,
                fontSize = 21.sp,
                lineHeight = 27.sp,
                letterSpacing = (-0.4).sp
            ),
            f,
            family
        ),
        titleLarge = scaleTextStyle(
            TextStyle(
                fontFamily = family,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp,
                lineHeight = 26.sp,
                letterSpacing = (-0.3).sp
            ),
            f,
            family
        ),
        titleMedium = scaleTextStyle(
            TextStyle(
                fontFamily = family,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                lineHeight = 22.sp,
                letterSpacing = (-0.15).sp
            ),
            f,
            family
        ),
        titleSmall = scaleTextStyle(
            TextStyle(
                fontFamily = family,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                letterSpacing = (-0.1).sp
            ),
            f,
            family
        ),
        bodyLarge = scaleTextStyle(
            TextStyle(
                fontFamily = family,
                fontWeight = FontWeight.Medium,
                fontSize = 15.sp,
                lineHeight = 22.sp
            ),
            f,
            family
        ),
        bodyMedium = scaleTextStyle(
            TextStyle(
                fontFamily = family,
                fontWeight = FontWeight.Normal,
                fontSize = 14.sp,
                lineHeight = 20.sp
            ),
            f,
            family
        ),
        bodySmall = scaleTextStyle(
            TextStyle(
                fontFamily = family,
                fontWeight = FontWeight.Normal,
                fontSize = 12.sp,
                lineHeight = 17.sp
            ),
            f,
            family
        ),
        labelLarge = scaleTextStyle(
            TextStyle(
                fontFamily = family,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                lineHeight = 20.sp
            ),
            f,
            family
        ),
        labelMedium = scaleTextStyle(
            TextStyle(
                fontFamily = family,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp,
                lineHeight = 16.sp
            ),
            f,
            family
        ),
        labelSmall = scaleTextStyle(
            TextStyle(
                fontFamily = family,
                fontWeight = FontWeight.Medium,
                fontSize = 11.sp,
                lineHeight = 14.sp
            ),
            f,
            family
        )
    )
}

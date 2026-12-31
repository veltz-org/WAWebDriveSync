package com.veltz_org.wadrivesync.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.veltz_org.wadrivesync.data.model.AppBubbleStyle
import com.veltz_org.wadrivesync.data.model.AppDensity
import com.veltz_org.wadrivesync.ui.theme.LocalAppBubbleStyle
import com.veltz_org.wadrivesync.ui.theme.LocalAppDensity
import com.veltz_org.wadrivesync.ui.theme.LocalCustomBorderColor
import com.veltz_org.wadrivesync.ui.theme.LocalCustomCardColor
import com.veltz_org.wadrivesync.ui.theme.LocalPureBlackOled

/**
 * Shared design tokens and reusable UI components for WADriveSync.
 * Enforces one consistent visual language (shapes, hairline borders, spacing, typography,
 * and theme-aware semantic colors) across MainScreen, SettingsScreen, SetupWizardScreen,
 * AppsScriptSetupSection, RestrictedSettingsQuickActionsCard, and GroupHistoryScreen.
 */
object AppDesignTokens {
    val CardShape = RoundedCornerShape(18.dp)
    val InnerCardShape = RoundedCornerShape(13.dp)
    val ButtonShape = RoundedCornerShape(13.dp)
    val ChipShape = RoundedCornerShape(10.dp)
    val PillShape = CircleShape

    val ScreenPadding = 14.dp
    val CardPadding = 15.dp
    val InnerCardPadding = 12.dp
    val SectionSpacing = 10.dp
    val ItemSpacing = 8.dp
    val MinButtonHeight = 44.dp
    val CompactButtonHeight = 36.dp
    val ButtonContentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
    val CompactButtonContentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp)

    val SuccessDot = Color(0xFF22C55E)
    val WarningDot = Color(0xFFF59E0B)

    @Composable
    fun isDarkTheme(): Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f

    @Composable
    fun cardShape(): RoundedCornerShape = when (LocalAppBubbleStyle.current) {
        AppBubbleStyle.MINIMAL -> RoundedCornerShape(12.dp)
        AppBubbleStyle.OUTLINED -> RoundedCornerShape(18.dp)
        AppBubbleStyle.ROUNDED -> CardShape
    }

    @Composable
    fun innerCardShape(): RoundedCornerShape = when (LocalAppBubbleStyle.current) {
        AppBubbleStyle.MINIMAL -> RoundedCornerShape(8.dp)
        AppBubbleStyle.OUTLINED -> RoundedCornerShape(12.dp)
        AppBubbleStyle.ROUNDED -> InnerCardShape
    }

    @Composable
    fun effectiveCardPadding(): Dp =
        if (LocalAppDensity.current == AppDensity.COMPACT) 12.dp else 15.dp

    @Composable
    fun effectiveInnerCardPadding(): Dp =
        if (LocalAppDensity.current == AppDensity.COMPACT) 10.dp else 12.dp

    @Composable
    fun effectiveSectionSpacing(): Dp =
        if (LocalAppDensity.current == AppDensity.COMPACT) 8.dp else 10.dp

    @Composable
    fun hasCardOutlines(): Boolean = false

    @Composable
    fun cardContainerColor(): Color {
        val customCard = LocalCustomCardColor.current
        return when {
            customCard != null -> customCard
            LocalPureBlackOled.current -> Color(0xFF0E1015)
            else -> MaterialTheme.colorScheme.surface
        }
    }

    @Composable
    fun innerCardContainerColor(): Color {
        val customCard = LocalCustomCardColor.current
        return when {
            customCard != null -> lerp(customCard, MaterialTheme.colorScheme.onSurface, 0.06f)
            LocalPureBlackOled.current -> Color(0xFF171B23)
            else -> MaterialTheme.colorScheme.surfaceVariant
        }
    }

    @Composable
    fun cardBorderWidth(): Dp = 0.dp

    @Composable
    fun cardBorderColor(): Color = Color.Transparent

    @Composable
    fun optionalCardBorder(borderColor: Color = cardBorderColor()): BorderStroke? = null

    @Composable
    fun flatTextFieldColors(): TextFieldColors = TextFieldDefaults.colors(
        focusedContainerColor = innerCardContainerColor(),
        unfocusedContainerColor = innerCardContainerColor(),
        disabledContainerColor = innerCardContainerColor().copy(alpha = 0.6f),
        errorContainerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.28f),
        focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent,
        disabledIndicatorColor = Color.Transparent,
        errorIndicatorColor = Color.Transparent,
        focusedTextColor = MaterialTheme.colorScheme.onSurface,
        unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
        focusedLabelColor = MaterialTheme.colorScheme.primary,
        unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
        focusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
        unfocusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
        focusedLeadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
        unfocusedLeadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
        focusedTrailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
        unfocusedTrailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant
    )

    @Composable
    fun successColors(): Pair<Color, Color> = if (isDarkTheme()) {
        Color(0xFF102A1B) to Color(0xFF4ADE80)
    } else {
        Color(0xFFDCFCE7) to Color(0xFF15803D)
    }

    @Composable
    fun sheetSurfaceContainerColor(): Color {
        val customCard = LocalCustomCardColor.current
        return when {
            customCard != null -> customCard
            LocalPureBlackOled.current -> Color(0xFF0E1015)
            else -> MaterialTheme.colorScheme.surface
        }
    }

    @Composable
    fun sheetTopBorderColor(): Color = when {
        isDarkTheme() -> MaterialTheme.colorScheme.primary.copy(alpha = 0.24f)
        else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
    }

    @Composable
    fun topBarDividerColor(): Color = when {
        isDarkTheme() -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f)
        else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.52f)
    }

    @Composable
    fun warningColors(): Pair<Color, Color> = if (isDarkTheme()) {
        Color(0xFF3A2A0B) to Color(0xFFFCD34D)
    } else {
        Color(0xFFFEF3C7) to Color(0xFF92400E)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppTopBar(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    backContentDescription: String = "Back",
    actions: @Composable RowScope.() -> Unit = {}
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
    ) {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
                titleContentColor = MaterialTheme.colorScheme.onBackground,
                navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
                actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant
            ),
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = title,
                        style = if (onBack == null) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            },
            navigationIcon = {
                if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = backContentDescription
                        )
                    }
                }
            },
            actions = actions
        )
    }
}

@Composable
fun AppSheetDragHandle() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .width(40.dp)
                .height(4.dp)
                .clip(AppDesignTokens.PillShape)
                .background(
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.42f)
                )
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppModalBottomSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    content: @Composable ColumnScope.() -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = AppDesignTokens.sheetSurfaceContainerColor(),
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp,
        dragHandle = { AppSheetDragHandle() },
        content = content
    )
}

@Composable
fun AppConfirmDialog(
    onDismissRequest: () -> Unit,
    title: String,
    icon: ImageVector? = null,
    iconContainerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    iconContentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    text: @Composable () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        shape = AppDesignTokens.cardShape(),
        containerColor = AppDesignTokens.sheetSurfaceContainerColor(),
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        tonalElevation = 0.dp,
        icon = if (icon != null) {
            {
                AppIconBadge(
                    icon = icon,
                    containerColor = iconContainerColor,
                    contentColor = iconContentColor,
                    size = 40.dp
                )
            }
        } else {
            null
        },
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        },
        text = text,
        confirmButton = confirmButton,
        dismissButton = dismissButton
    )
}

enum class AppBannerTone {
    SUCCESS,
    WARNING,
    ERROR,
    INFO
}

@Composable
fun AppSectionCard(
    modifier: Modifier = Modifier,
    containerColor: Color = AppDesignTokens.cardContainerColor(),
    borderColor: Color = AppDesignTokens.cardBorderColor(),
    contentPadding: PaddingValues = PaddingValues(AppDesignTokens.effectiveCardPadding()),
    verticalSpacing: Dp = if (LocalAppDensity.current == AppDensity.COMPACT) 8.dp else 10.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = AppDesignTokens.cardShape(),
        color = containerColor,
        border = AppDesignTokens.optionalCardBorder(borderColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(verticalSpacing),
            content = content
        )
    }
}

@Composable
fun AppInnerCard(
    modifier: Modifier = Modifier,
    containerColor: Color = AppDesignTokens.innerCardContainerColor(),
    borderColor: Color = AppDesignTokens.cardBorderColor(),
    contentPadding: PaddingValues = PaddingValues(AppDesignTokens.effectiveInnerCardPadding()),
    verticalSpacing: Dp = if (LocalAppDensity.current == AppDensity.COMPACT) 6.dp else 8.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = AppDesignTokens.innerCardShape(),
        color = containerColor,
        border = AppDesignTokens.optionalCardBorder(borderColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(verticalSpacing),
            content = content
        )
    }
}

@Composable
fun AppSectionHeader(
    title: String,
    modifier: Modifier = Modifier
) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier.padding(start = 6.dp, top = 8.dp, bottom = 2.dp)
    )
}

@Composable
fun AppIconBadge(
    icon: ImageVector,
    containerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    size: Dp = 40.dp
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .background(containerColor, AppDesignTokens.InnerCardShape)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
fun AppStatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier
) {
    val pillModifier = modifier
        .widthIn(max = 132.dp)
        .background(containerColor, AppDesignTokens.PillShape)
        .padding(horizontal = 9.dp, vertical = 3.dp)
    Box(
        modifier = pillModifier
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            softWrap = false
        )
    }
}

@Composable
fun AppFeedbackBanner(
    message: String,
    tone: AppBannerTone,
    modifier: Modifier = Modifier
) {
    val (okBg, okFg) = AppDesignTokens.successColors()
    val (warnBg, warnFg) = AppDesignTokens.warningColors()
    val (bgColor, fgColor, icon) = when (tone) {
        AppBannerTone.SUCCESS -> Triple(okBg, okFg, Icons.Default.CheckCircle)
        AppBannerTone.WARNING -> Triple(warnBg, warnFg, Icons.Default.Warning)
        AppBannerTone.ERROR -> Triple(
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
            Icons.Default.ErrorOutline
        )
        AppBannerTone.INFO -> Triple(
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
            MaterialTheme.colorScheme.onSecondaryContainer,
            Icons.Default.Info
        )
    }
    Surface(
        color = bgColor,
        shape = AppDesignTokens.InnerCardShape,
        border = AppDesignTokens.optionalCardBorder(
            fgColor.copy(alpha = 0.22f)
        ),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fgColor,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (tone == AppBannerTone.SUCCESS) FontWeight.SemiBold else FontWeight.Normal,
                color = fgColor
            )
        }
    }
}

@Composable
fun AppNavigationRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badgeText: String? = null,
    badgeContainerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    badgeContentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    iconContainerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    iconContentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    onClick: () -> Unit
) {
    val navVerticalPad = if (LocalAppDensity.current == AppDensity.COMPACT) 8.dp else 10.dp
    val navShape = AppDesignTokens.cardShape()
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(navShape)
            .clickable(onClick = onClick),
        shape = navShape,
        color = AppDesignTokens.cardContainerColor(),
        border = AppDesignTokens.optionalCardBorder()
    ) {
        AppGroupedNavigationRowContent(
            icon = icon,
            title = title,
            subtitle = subtitle,
            badgeText = badgeText,
            badgeContainerColor = badgeContainerColor,
            badgeContentColor = badgeContentColor,
            iconContainerColor = iconContainerColor,
            iconContentColor = iconContentColor,
            verticalPadding = navVerticalPad
        )
    }
}

@Composable
fun AppGroupedNavigationRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badgeText: String? = null,
    badgeContainerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    badgeContentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    iconContainerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    iconContentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        AppGroupedNavigationRowContent(
            icon = icon,
            title = title,
            subtitle = subtitle,
            badgeText = badgeText,
            badgeContainerColor = badgeContainerColor,
            badgeContentColor = badgeContentColor,
            iconContainerColor = iconContainerColor,
            iconContentColor = iconContentColor,
            verticalPadding = if (LocalAppDensity.current == AppDensity.COMPACT) 8.dp else 9.dp
        )
    }
}

@Composable
private fun AppGroupedNavigationRowContent(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badgeText: String? = null,
    badgeContainerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    badgeContentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    iconContainerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    iconContentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    verticalPadding: Dp = 9.dp
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = verticalPadding),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AppIconBadge(
            icon = icon,
            containerColor = iconContainerColor,
            contentColor = iconContentColor,
            size = 36.dp
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (!badgeText.isNullOrBlank()) {
            Spacer(modifier = Modifier.width(6.dp))
            AppStatusPill(
                text = badgeText,
                containerColor = badgeContainerColor,
                contentColor = badgeContentColor
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
fun AppActionBannerCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AppDesignTokens.CardShape)
            .clickable(onClick = onClick),
        shape = AppDesignTokens.CardShape,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.56f),
        border = AppDesignTokens.optionalCardBorder(
            MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppIconBadge(
                icon = icon,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
fun AppStatusBadgeRow(
    label: String,
    badgeText: String,
    badgeContainerColor: Color,
    badgeContentColor: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(8.dp))
        AppStatusPill(
            text = badgeText,
            containerColor = badgeContainerColor,
            contentColor = badgeContentColor
        )
    }
}

@Composable
fun AppSelectableOptionRow(
    selected: Boolean,
    title: String,
    description: String,
    onSelect: () -> Unit
) {
    Surface(
        shape = AppDesignTokens.InnerCardShape,
        color = if (selected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
        } else {
            AppDesignTokens.innerCardContainerColor()
        },
        border = null,
        modifier = Modifier
            .fillMaxWidth()
            .clip(AppDesignTokens.InnerCardShape)
            .selectable(
                selected = selected,
                onClick = onSelect,
                role = Role.RadioButton
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top
        ) {
            RadioButton(
                selected = selected,
                onClick = null,
                modifier = Modifier.padding(top = 2.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun AppSegmentedTabRow(
    labels: List<String>,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    modifier: Modifier = Modifier,
    equalWidth: Boolean = false
) {
    val rowModifier = if (equalWidth) {
        modifier.fillMaxWidth()
    } else {
        modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
    }
    Row(
        modifier = rowModifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        labels.forEachIndexed { idx, label ->
            val isSelected = idx == selectedIndex
            val tabBg = if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                AppDesignTokens.innerCardContainerColor()
            }
            val tabFg = if (isSelected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
            val baseTabMod = if (equalWidth) Modifier.weight(1f) else Modifier
            Box(
                contentAlignment = Alignment.Center,
                modifier = baseTabMod
                    .defaultMinSize(minHeight = 36.dp)
                    .clip(AppDesignTokens.ChipShape)
                    .background(tabBg, AppDesignTokens.ChipShape)
                    .clickable { onSelectIndex(idx) }
                    .padding(horizontal = if (equalWidth) 6.dp else 11.dp, vertical = 7.dp)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    color = tabFg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

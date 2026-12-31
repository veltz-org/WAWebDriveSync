package com.veltz_org.wadrivesync.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.delay
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.veltz_org.wadrivesync.data.html.HtmlGenerator
import com.veltz_org.wadrivesync.data.html.SenderColorPalette
import com.veltz_org.wadrivesync.data.media.MediaSyncHelper
import com.veltz_org.wadrivesync.data.model.AppDensity
import com.veltz_org.wadrivesync.data.model.AppearanceConfig
import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.data.model.DriveSyncMode
import com.veltz_org.wadrivesync.data.model.GroupFilterConfig
import com.veltz_org.wadrivesync.data.model.GroupFilterPreset
import com.veltz_org.wadrivesync.data.model.SyncProgressState
import com.veltz_org.wadrivesync.data.model.TrackedGroupSummary
import com.veltz_org.wadrivesync.data.model.TrackedGroupSyncStatus
import com.veltz_org.wadrivesync.service.NotificationParser
import com.veltz_org.wadrivesync.sync.DriveLinkerScript
import com.veltz_org.wadrivesync.ui.MainUiState
import com.veltz_org.wadrivesync.ui.components.AppConfirmDialog
import com.veltz_org.wadrivesync.ui.components.AppDesignTokens
import com.veltz_org.wadrivesync.ui.components.AppInnerCard
import com.veltz_org.wadrivesync.ui.components.AppModalBottomSheet
import com.veltz_org.wadrivesync.ui.components.AppSectionCard
import com.veltz_org.wadrivesync.ui.components.AppSegmentedTabRow
import com.veltz_org.wadrivesync.ui.components.AppStatusPill
import com.veltz_org.wadrivesync.ui.components.AppTopBar
import com.veltz_org.wadrivesync.ui.theme.LocalAppDensity
import com.veltz_org.wadrivesync.updater.UpdateInfo
import com.veltz_org.wadrivesync.updater.UpdateStatus
import com.veltz_org.wadrivesync.util.PermissionHelper
import kotlin.math.roundToInt

internal fun hasCustomDisplayName(displayName: String, whatsappTitle: String): Boolean {
    val cleanDisplay = displayName.trim()
    val cleanActual = whatsappTitle.trim()
    return cleanDisplay.isNotEmpty() && cleanActual.isNotEmpty() && cleanDisplay != cleanActual
}

internal fun resolveActualDisplayName(whatsappTitle: String): String = whatsappTitle.trim()

internal enum class GroupDeleteAction {
    HISTORY_ONLY,
    ENTIRE_GROUP
}

internal enum class GroupMenuTab(val label: String) {
    ACTIONS("Actions"),
    SETTINGS("Settings"),
    BACKUP_AND_LINKS("Backup & Links")
}

internal enum class AddGroupMenuTab(val label: String) {
    PICK_CHAT("1. Pick Chat"),
    CONFIGURE("2. Configure Group")
}

internal data class GroupAddDraft(
    val whatsappTitle: String = "",
    val displayName: String = "",
    val syncEnabled: Boolean = true,
    val isIncognito: Boolean = false,
    val obfuscateFolderName: Boolean = false,
    val filters: GroupFilterConfig = GroupFilterConfig.NONE,
    val customAccentHex: String? = null,
    val mentionAlertEnabled: Boolean = false
)

internal fun prepareConfigureDraftForSelection(
    rawWhatsappTitle: String,
    existingDraft: GroupAddDraft = GroupAddDraft()
): GroupAddDraft {
    val cleaned = rawWhatsappTitle.trim()
    return existingDraft.copy(
        whatsappTitle = cleaned,
        displayName = cleaned,
        syncEnabled = true,
        isIncognito = false,
        obfuscateFolderName = false,
        filters = GroupFilterConfig.NONE,
        customAccentHex = null,
        mentionAlertEnabled = false
    )
}

internal fun resolveEffectiveDisplayNameForAdd(
    whatsappTitle: String,
    rawDisplayName: String
): String? {
    val cleanTitle = whatsappTitle.trim()
    val cleanDisplay = rawDisplayName.trim()
    return if (cleanDisplay.isNotBlank() && cleanDisplay != cleanTitle) cleanDisplay else null
}

/**
 * Single mutually-exclusive overlay state for MainScreen so two sheets or dialogs
 * can never open on top of each other at the same time.
 */
internal sealed interface ActiveMainOverlay {
    data class GroupMenu(
        val whatsappTitle: String,
        val initialTab: GroupMenuTab = GroupMenuTab.ACTIONS
    ) : ActiveMainOverlay
    data object AddGroupPicker : ActiveMainOverlay
    data object ClearDetectedChatsConfirm : ActiveMainOverlay
    data object UpdateAvailable : ActiveMainOverlay
    data object UpdateDownloading : ActiveMainOverlay
    data object UpdateError : ActiveMainOverlay
}

internal fun filterDetectedChatsForPicker(
    untrackedDetectedChats: List<String>,
    rawQuery: String
): List<String> {
    val q = rawQuery.trim()
    if (q.isEmpty()) return untrackedDetectedChats
    return untrackedDetectedChats.filter { title ->
        title.contains(q, ignoreCase = true)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    uiState: MainUiState,
    listState: LazyListState = rememberLazyListState(),
    onAddGroup: (String, String?, Boolean, GroupFilterConfig, String?, Boolean, Boolean, Boolean) -> Boolean,
    onDismissDetectedChat: (String) -> Unit = {},
    onClearDetectedChats: () -> Unit = {},
    onUpdateGroupSettings: (String, String, String, Boolean?, Boolean?, Boolean?, GroupFilterConfig?, String?, Boolean, Boolean?) -> Boolean,
    onDeleteGroupHistoryOnly: (String) -> Unit,
    onDeleteEntireGroup: (String) -> Unit,
    onMoveGroupUp: (String) -> Unit = {},
    onMoveGroupDown: (String) -> Unit = {},
    onReorderGroups: (List<String>) -> Boolean = { false },
    onRunRetroactiveCleanup: (String, (Int) -> Unit) -> Unit = { _, cb -> cb(0) },
    onSyncGroup: (String) -> Unit = {},
    onOpenGroupHtml: (String) -> Unit,
    onOpenGroupHistory: (String) -> Unit = {},
    onExportGroup: (String) -> Unit = {},
    onImportGroup: (String) -> Unit = {},
    onOpenIndexHtml: () -> Unit,
    onSyncNow: () -> Unit = {},
    onPickFolder: () -> Unit = {},
    onOpenNotificationSettings: () -> Unit = {},
    onOpenAccessibilitySettings: () -> Unit = {},
    onOpenWhatsAppWeb: () -> Unit = {},
    onInstallUpdate: (UpdateInfo) -> Unit,
    onRetryUpdateCheck: () -> Unit = {},
    onDismissUpdateError: () -> Unit = {},
    onOpenSettings: () -> Unit
) {
    val screenContext = LocalContext.current
    val updateStatus = uiState.updateStatus
    val accessibilitySettingEnabled = uiState.isAccessibilitySettingEnabled
    val isDarkTheme = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val trackedGroups = uiState.trackedGroups
    var addDraft by remember { mutableStateOf(GroupAddDraft()) }
    var addMenuTab by remember { mutableStateOf(AddGroupMenuTab.PICK_CHAT) }
    var inputError by remember { mutableStateOf<String?>(null) }
    var isReorderMode by remember { mutableStateOf(false) }
    var activeOverlay by remember { mutableStateOf<ActiveMainOverlay?>(null) }
    val detectedPickerListState = rememberLazyListState()

    LaunchedEffect(trackedGroups.size) {
        if (trackedGroups.size <= 1 && isReorderMode) {
            isReorderMode = false
        }
    }

    val openGroupMenu: (TrackedGroupSummary) -> Unit = remember {
        { selected ->
            if (!isReorderMode) {
                activeOverlay = ActiveMainOverlay.GroupMenu(selected.whatsappTitle)
            }
        }
    }
    val openAddPicker: () -> Unit = remember {
        {
            isReorderMode = false
            inputError = null
            addDraft = GroupAddDraft()
            addMenuTab = AddGroupMenuTab.PICK_CHAT
            activeOverlay = ActiveMainOverlay.AddGroupPicker
        }
    }

    fun resetNewGroupDraft() {
        addDraft = GroupAddDraft()
        addMenuTab = AddGroupMenuTab.PICK_CHAT
        inputError = null
    }

    fun openConfigureForChatTitle(rawTitle: String) {
        val trimmed = rawTitle.trim()
        if (trimmed.isBlank()) {
            inputError = "Enter or pick a WhatsApp group or contact name"
            return
        }
        val targetNorm = NotificationParser.normalizeGroupKey(trimmed)
        val alreadyTracked = trackedGroups.any { existing ->
            NotificationParser.cleanTitle(existing.whatsappTitle).equals(trimmed, ignoreCase = true) ||
                (targetNorm.isNotBlank() && NotificationParser.normalizeGroupKey(existing.whatsappTitle) == targetNorm)
        }
        if (alreadyTracked) {
            inputError = "Already in tracked list"
            return
        }
        inputError = null
        addDraft = prepareConfigureDraftForSelection(trimmed, addDraft)
        addMenuTab = AddGroupMenuTab.CONFIGURE
    }

    fun saveConfiguredNewGroup() {
        val trimmed = addDraft.whatsappTitle.trim()
        if (trimmed.isBlank()) {
            inputError = "Enter or pick a WhatsApp group or contact name"
            addMenuTab = AddGroupMenuTab.PICK_CHAT
            return
        }
        val customDisplay = resolveEffectiveDisplayNameForAdd(trimmed, addDraft.displayName)
        val added = onAddGroup(
            trimmed,
            customDisplay,
            addDraft.isIncognito,
            addDraft.filters.normalized(),
            addDraft.customAccentHex,
            addDraft.syncEnabled,
            addDraft.obfuscateFolderName,
            addDraft.mentionAlertEnabled
        )
        if (added) {
            val label = customDisplay ?: trimmed
            val suffix = buildString {
                if (!addDraft.syncEnabled) append(" · Sync Off")
                if (addDraft.isIncognito) append(" · Incognito")
                if (addDraft.filters.hasActiveFilters) append(" · Filtered")
            }
            resetNewGroupDraft()
            activeOverlay = null
            Toast.makeText(
                screenContext,
                "Added \"$label\"$suffix",
                Toast.LENGTH_SHORT
            ).show()
        } else {
            inputError = "Already in tracked list"
            addMenuTab = AddGroupMenuTab.PICK_CHAT
        }
    }

    when (val overlay = activeOverlay) {
        ActiveMainOverlay.UpdateAvailable -> {
            if (updateStatus is UpdateStatus.Available) {
                val info = updateStatus.updateInfo
                AppConfirmDialog(
                    onDismissRequest = { activeOverlay = null },
                    title = "Update Available (v${info.latestVersionName})",
                    icon = Icons.Default.SystemUpdate,
                    confirmButton = {
                        Button(
                            onClick = {
                                activeOverlay = null
                                onInstallUpdate(info)
                            },
                            shape = AppDesignTokens.ButtonShape
                        ) {
                            Text("Install v${info.latestVersionName}")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { activeOverlay = null }) {
                            Text("Later")
                        }
                    }
                ) {
                    Text(
                        "WADriveSync v${info.latestVersionName} (build ${info.latestBuildNumber}) is available on GitHub Releases. " +
                            "Tap Install v${info.latestVersionName} to download and update in-place."
                    )
                }
            } else {
                activeOverlay = null
            }
        }

        ActiveMainOverlay.UpdateDownloading -> {
            if (updateStatus is UpdateStatus.Downloading) {
                val label = updateStatus.updateInfo?.let { info ->
                    "Downloading WADriveSync v${info.latestVersionName} (build ${info.latestBuildNumber}): ${updateStatus.progressPercent}%"
                } ?: "Downloading update: ${updateStatus.progressPercent}%"
                AppConfirmDialog(
                    onDismissRequest = { activeOverlay = null },
                    title = "Downloading Update",
                    icon = Icons.Default.Download,
                    confirmButton = {
                        TextButton(onClick = { activeOverlay = null }) {
                            Text("Hide")
                        }
                    }
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(label)
                        LinearProgressIndicator(
                            progress = { (updateStatus.progressPercent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            } else {
                activeOverlay = null
            }
        }

        ActiveMainOverlay.UpdateError -> {
            if (updateStatus is UpdateStatus.Error) {
                AppConfirmDialog(
                    onDismissRequest = { activeOverlay = null },
                    title = "Update Error",
                    icon = Icons.Default.Warning,
                    iconContainerColor = MaterialTheme.colorScheme.errorContainer,
                    iconContentColor = MaterialTheme.colorScheme.onErrorContainer,
                    confirmButton = {
                        Button(
                            onClick = {
                                activeOverlay = null
                                onRetryUpdateCheck()
                            },
                            shape = AppDesignTokens.ButtonShape
                        ) {
                            Text("Retry")
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = {
                                activeOverlay = null
                                onDismissUpdateError()
                            }
                        ) {
                            Text("Dismiss")
                        }
                    }
                ) {
                    Text(updateStatus.message)
                }
            } else {
                activeOverlay = null
            }
        }

        is ActiveMainOverlay.GroupMenu -> {
            val pendingMenuGroup = trackedGroups.firstOrNull { it.whatsappTitle == overlay.whatsappTitle }
            if (pendingMenuGroup == null) {
                LaunchedEffect(overlay.whatsappTitle) {
                    activeOverlay = null
                }
            } else {
                var selectedTab by remember(pendingMenuGroup.whatsappTitle) {
                    mutableStateOf(overlay.initialTab)
                }
                var settingsDisplayNameInput by remember(pendingMenuGroup.whatsappTitle) {
                    mutableStateOf(pendingMenuGroup.displayName)
                }
                var settingsDriveLinkInput by remember(pendingMenuGroup.whatsappTitle) {
                    mutableStateOf(pendingMenuGroup.driveLink)
                }
                var settingsIncognito by remember(pendingMenuGroup.whatsappTitle) {
                    mutableStateOf(pendingMenuGroup.isIncognito)
                }
                var settingsObfuscateFolder by remember(pendingMenuGroup.whatsappTitle) {
                    mutableStateOf(pendingMenuGroup.obfuscateFolderName)
                }
                var settingsFilters by remember(pendingMenuGroup.whatsappTitle) {
                    mutableStateOf(pendingMenuGroup.filters)
                }
                var settingsAccentHex by remember(pendingMenuGroup.whatsappTitle) {
                    mutableStateOf(pendingMenuGroup.customAccentHex)
                }
                var settingsMentionAlert by remember(pendingMenuGroup.whatsappTitle) {
                    mutableStateOf(pendingMenuGroup.mentionAlertEnabled)
                }
                var isRunningCleanup by remember(pendingMenuGroup.whatsappTitle) {
                    mutableStateOf(false)
                }
                var pendingInlineDelete by remember(pendingMenuGroup.whatsappTitle) {
                    mutableStateOf<GroupDeleteAction?>(null)
                }
                val isMenuGroupSyncing = pendingMenuGroup.syncStatus == TrackedGroupSyncStatus.SYNCING ||
                    pendingMenuGroup.whatsappTitle in uiState.syncingGroupNames
                val groupWebUrl = remember(uiState.webAppUrl, pendingMenuGroup.folderName) {
                    DriveLinkerScript.buildGroupViewerUrl(uiState.webAppUrl, pendingMenuGroup.folderName)
                }
                val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                val (okBg, okFg) = AppDesignTokens.successColors()
                val (warnBg, warnFg) = AppDesignTokens.warningColors()
                val (statusLabel, statusBg, statusFg) = when {
                    !pendingMenuGroup.syncEnabled -> Triple(
                        "Sync Off",
                        MaterialTheme.colorScheme.surfaceVariant,
                        MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    isMenuGroupSyncing -> Triple(
                        "Syncing...",
                        MaterialTheme.colorScheme.primaryContainer,
                        MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    pendingMenuGroup.syncStatus == TrackedGroupSyncStatus.SYNCED -> Triple("Synced", okBg, okFg)
                    pendingMenuGroup.syncStatus == TrackedGroupSyncStatus.WAITING_FOR_CHARGER -> Triple("On charger", warnBg, warnFg)
                    pendingMenuGroup.syncStatus == TrackedGroupSyncStatus.PENDING_SYNC -> Triple(
                        "Pending",
                        MaterialTheme.colorScheme.secondaryContainer,
                        MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    else -> Triple(
                        "Local",
                        MaterialTheme.colorScheme.surfaceVariant,
                        MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                val isMenuTitleRtl = remember(pendingMenuGroup.displayName) {
                    containsRtlText(pendingMenuGroup.displayName)
                }
                AppModalBottomSheet(
                    onDismissRequest = { activeOverlay = null },
                    sheetState = sheetState
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Compact group header matching TrackedGroupRow design tokens
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            GroupAvatar(
                                displayName = pendingMenuGroup.displayName,
                                isDarkTheme = isDarkTheme,
                                customAccentHex = pendingMenuGroup.customAccentHex,
                                resolvedAvatarHex = pendingMenuGroup.resolvedAvatarHex,
                                size = 42.dp
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = pendingMenuGroup.displayName,
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        textDirection = if (isMenuTitleRtl) TextDirection.Rtl else TextDirection.Ltr
                                    ),
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (pendingMenuGroup.displayName != pendingMenuGroup.whatsappTitle) {
                                    Text(
                                        text = "WhatsApp: ${pendingMenuGroup.whatsappTitle}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                val metaLine = buildString {
                                    append("${pendingMenuGroup.messageCount} messages")
                                    if (pendingMenuGroup.todayMessageCount > 0) {
                                        append(" · ${pendingMenuGroup.todayMessageCount} today")
                                    }
                                    if (pendingMenuGroup.isIncognito) {
                                        append(" · Hidden from index.html")
                                    }
                                }
                                Text(
                                    text = metaLine,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            AppStatusPill(
                                text = statusLabel,
                                containerColor = statusBg,
                                contentColor = statusFg
                            )
                        }

                        // Compact 3-tab segmented switcher (Actions | Settings | Backup & Links)
                        AppSegmentedTabRow(
                            labels = GroupMenuTab.entries.map { it.label },
                            selectedIndex = selectedTab.ordinal,
                            onSelectIndex = { idx ->
                                GroupMenuTab.entries.getOrNull(idx)?.let { tab ->
                                    selectedTab = tab
                                    pendingInlineDelete = null
                                }
                            },
                            equalWidth = true
                        )

                        AnimatedContent(
                            targetState = selectedTab,
                            transitionSpec = {
                                val forward = targetState.ordinal >= initialState.ordinal
                                val enter = slideInHorizontally(tween(190)) { fullWidth ->
                                    if (forward) fullWidth / 6 else -fullWidth / 6
                                } + fadeIn(tween(180))
                                val exit = slideOutHorizontally(tween(150)) { fullWidth ->
                                    if (forward) -fullWidth / 6 else fullWidth / 6
                                } + fadeOut(tween(130))
                                enter togetherWith exit
                            },
                            label = "GroupMenuTabTransition"
                        ) { activeTab ->
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                        when (activeTab) {
                            GroupMenuTab.ACTIONS -> {
                                // Clean 2-button primary row: Open & Messages (all Drive sync controls live in Settings -> Drive & Sync)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = {
                                            val title = pendingMenuGroup.whatsappTitle
                                            activeOverlay = null
                                            onOpenGroupHtml(title)
                                        },
                                        shape = AppDesignTokens.ButtonShape,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.FolderOpen,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Open Archive", style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    FilledTonalButton(
                                        onClick = {
                                            val title = pendingMenuGroup.whatsappTitle
                                            activeOverlay = null
                                            onOpenGroupHistory(title)
                                        },
                                        shape = AppDesignTokens.ButtonShape,
                                        contentPadding = AppDesignTokens.ButtonContentPadding,
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.History,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Messages", style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }

                                // Inline Danger Zone (no stacked AlertDialogs!)
                                AppInnerCard(
                                    borderColor = MaterialTheme.colorScheme.error.copy(alpha = 0.42f),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    verticalSpacing = 8.dp
                                ) {
                                    Text(
                                        text = "Delete History or Remove Group",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                    val confirmAction = pendingInlineDelete
                                    if (confirmAction == null) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            FilledTonalButton(
                                                onClick = { pendingInlineDelete = GroupDeleteAction.HISTORY_ONLY },
                                                shape = AppDesignTokens.ButtonShape,
                                                colors = ButtonDefaults.filledTonalButtonColors(
                                                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                                                    contentColor = MaterialTheme.colorScheme.error
                                                ),
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .defaultMinSize(minHeight = 38.dp)
                                            ) {
                                                Text(
                                                    text = "Clear History",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.error,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            FilledTonalButton(
                                                onClick = { pendingInlineDelete = GroupDeleteAction.ENTIRE_GROUP },
                                                colors = ButtonDefaults.filledTonalButtonColors(
                                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                                                ),
                                                shape = AppDesignTokens.ButtonShape,
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .defaultMinSize(minHeight = 38.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.DeleteOutline,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(15.dp)
                                                )
                                                Spacer(modifier = Modifier.width(5.dp))
                                                Text(
                                                    text = "Remove Group",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    } else {
                                        val confirmDetail = when (confirmAction) {
                                            GroupDeleteAction.HISTORY_ONLY ->
                                                "Clears all captured messages and media for \"${pendingMenuGroup.displayName}\" (local & Drive) while keeping it tracked. This is final."
                                            GroupDeleteAction.ENTIRE_GROUP ->
                                                "Untracks \"${pendingMenuGroup.displayName}\", deletes local files, and moves the Drive folder into \"deleted groups\". This is final."
                                        }
                                        Text(
                                            text = confirmDetail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            FilledTonalButton(
                                                onClick = { pendingInlineDelete = null },
                                                shape = AppDesignTokens.ButtonShape,
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text("Cancel", maxLines = 1)
                                            }
                                            Button(
                                                onClick = {
                                                    val targetTitle = pendingMenuGroup.whatsappTitle
                                                    activeOverlay = null
                                                    when (confirmAction) {
                                                        GroupDeleteAction.HISTORY_ONLY -> onDeleteGroupHistoryOnly(targetTitle)
                                                        GroupDeleteAction.ENTIRE_GROUP -> onDeleteEntireGroup(targetTitle)
                                                    }
                                                },
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = MaterialTheme.colorScheme.error,
                                                    contentColor = MaterialTheme.colorScheme.onError
                                                ),
                                                shape = AppDesignTokens.ButtonShape,
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text(
                                                    text = if (confirmAction == GroupDeleteAction.HISTORY_ONLY) "Confirm Clear" else "Confirm Remove",
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            GroupMenuTab.SETTINGS -> {
                                Text(
                                    text = "WhatsApp title (unchanged): \"${pendingMenuGroup.whatsappTitle}\"",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val actualWhatsappName = resolveActualDisplayName(pendingMenuGroup.whatsappTitle)
                                val hasCustomNickname = hasCustomDisplayName(settingsDisplayNameInput, actualWhatsappName) ||
                                    hasCustomDisplayName(pendingMenuGroup.displayName, actualWhatsappName)
                                TextField(
                                    value = settingsDisplayNameInput,
                                    onValueChange = { settingsDisplayNameInput = it },
                                    label = { Text("Display name (App & HTML)") },
                                    placeholder = { Text("e.g. Family, Study Group, Team Chat") },
                                    singleLine = true,
                                    shape = AppDesignTokens.InnerCardShape,
                                    colors = AppDesignTokens.flatTextFieldColors(),
                                    trailingIcon = if (settingsDisplayNameInput.trim() != actualWhatsappName) {
                                        {
                                            IconButton(
                                                onClick = { settingsDisplayNameInput = actualWhatsappName }
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.RestartAlt,
                                                    contentDescription = "Reset nickname to actual WhatsApp name",
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                    } else {
                                        null
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (hasCustomNickname) {
                                    FilledTonalButton(
                                        onClick = {
                                            settingsDisplayNameInput = actualWhatsappName
                                            if (hasCustomDisplayName(pendingMenuGroup.displayName, actualWhatsappName)) {
                                                onUpdateGroupSettings(
                                                    pendingMenuGroup.whatsappTitle,
                                                    actualWhatsappName,
                                                    settingsDriveLinkInput.trim(),
                                                    null,
                                                    settingsIncognito,
                                                    settingsIncognito && settingsObfuscateFolder,
                                                    settingsFilters.normalized(),
                                                    AppearanceConfig.normalizeCustomAccentHex(settingsAccentHex),
                                                    true,
                                                    settingsMentionAlert
                                                )
                                            }
                                            Toast.makeText(
                                                screenContext,
                                                "Nickname reset to \"$actualWhatsappName\"",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        },
                                        shape = AppDesignTokens.ButtonShape,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 36.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.RestartAlt,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "Reset Nickname to Actual Name",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                TextField(
                                    value = settingsDriveLinkInput,
                                    onValueChange = { settingsDriveLinkInput = it },
                                    label = { Text("Drive Link (optional messages.html URL)") },
                                    placeholder = { Text("https://drive.google.com/file/d/.../view") },
                                    singleLine = true,
                                    shape = AppDesignTokens.InnerCardShape,
                                    colors = AppDesignTokens.flatTextFieldColors(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                val previewDriveFolder = if (settingsIncognito && settingsObfuscateFolder) {
                                    HtmlGenerator.buildObfuscatedFolderName(pendingMenuGroup.whatsappTitle)
                                } else {
                                    HtmlGenerator.sanitizeFolderName(pendingMenuGroup.whatsappTitle)
                                }
                                GroupPrivacyAndFiltersEditor(
                                    isIncognito = settingsIncognito,
                                    onToggleIncognito = { next ->
                                        settingsIncognito = next
                                        if (!next) settingsObfuscateFolder = false
                                    },
                                    obfuscateFolderName = settingsObfuscateFolder,
                                    onToggleObfuscateFolderName = { settingsObfuscateFolder = it },
                                    driveFolderName = previewDriveFolder,
                                    filters = settingsFilters,
                                    onFiltersChange = { settingsFilters = it },
                                    mentionAlertEnabled = settingsMentionAlert,
                                    onToggleMentionAlert = { settingsMentionAlert = it },
                                    customAccentHex = settingsAccentHex,
                                    onAccentHexChange = { settingsAccentHex = it },
                                    autoAvatarPreviewHex = pendingMenuGroup.resolvedAvatarHex,
                                    showRetroactiveCleanup = true,
                                    isRunningCleanup = isRunningCleanup,
                                    onRunRetroactiveCleanup = {
                                        isRunningCleanup = true
                                        onRunRetroactiveCleanup(pendingMenuGroup.whatsappTitle) { removed ->
                                            isRunningCleanup = false
                                            val note = if (removed > 0) {
                                                "Removed $removed filtered message(s)"
                                            } else {
                                                "No existing messages matched active filters"
                                            }
                                            Toast.makeText(screenContext, note, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                )
                                val targetSaveName = settingsDisplayNameInput.trim().ifBlank { pendingMenuGroup.whatsappTitle }
                                val targetSaveLink = settingsDriveLinkInput.trim()
                                val normalizedFilters = settingsFilters.normalized()
                                val normalizedAccent = AppearanceConfig.normalizeCustomAccentHex(settingsAccentHex)
                                val effectiveObfuscateSave = settingsIncognito && settingsObfuscateFolder
                                val hasSettingsChanges = targetSaveName != pendingMenuGroup.displayName ||
                                    targetSaveLink != pendingMenuGroup.driveLink ||
                                    settingsIncognito != pendingMenuGroup.isIncognito ||
                                    effectiveObfuscateSave != pendingMenuGroup.obfuscateFolderName ||
                                    settingsMentionAlert != pendingMenuGroup.mentionAlertEnabled ||
                                    normalizedFilters != pendingMenuGroup.filters.normalized() ||
                                    normalizedAccent != pendingMenuGroup.customAccentHex
                                val canResetSettings = pendingMenuGroup.displayName != pendingMenuGroup.whatsappTitle ||
                                    pendingMenuGroup.driveLink.isNotBlank() ||
                                    pendingMenuGroup.isIncognito ||
                                    pendingMenuGroup.obfuscateFolderName ||
                                    pendingMenuGroup.mentionAlertEnabled ||
                                    pendingMenuGroup.filters.hasActiveFilters ||
                                    pendingMenuGroup.customAccentHex != null ||
                                    hasSettingsChanges
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (canResetSettings) {
                                        FilledTonalButton(
                                            onClick = {
                                                onUpdateGroupSettings(
                                                    pendingMenuGroup.whatsappTitle,
                                                    pendingMenuGroup.whatsappTitle,
                                                    "",
                                                    null,
                                                    false,
                                                    false,
                                                    GroupFilterConfig.NONE,
                                                    null,
                                                    true,
                                                    false
                                                )
                                                settingsDisplayNameInput = pendingMenuGroup.whatsappTitle
                                                settingsDriveLinkInput = ""
                                                settingsIncognito = false
                                                settingsObfuscateFolder = false
                                                settingsMentionAlert = false
                                                settingsFilters = GroupFilterConfig.NONE
                                                settingsAccentHex = null
                                                Toast.makeText(screenContext, "Group settings reset", Toast.LENGTH_SHORT).show()
                                                activeOverlay = null
                                            },
                                            shape = AppDesignTokens.ButtonShape,
                                            modifier = Modifier.defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                                        ) {
                                            Text("Reset")
                                        }
                                    }
                                    Button(
                                        onClick = {
                                            onUpdateGroupSettings(
                                                pendingMenuGroup.whatsappTitle,
                                                targetSaveName,
                                                targetSaveLink,
                                                null,
                                                settingsIncognito,
                                                effectiveObfuscateSave,
                                                normalizedFilters,
                                                normalizedAccent,
                                                true,
                                                settingsMentionAlert
                                            )
                                            Toast.makeText(screenContext, "Group settings saved", Toast.LENGTH_SHORT).show()
                                            activeOverlay = null
                                        },
                                        enabled = hasSettingsChanges,
                                        shape = AppDesignTokens.ButtonShape,
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                                    ) {
                                        Text("Save Changes")
                                    }
                                }
                            }

                            GroupMenuTab.BACKUP_AND_LINKS -> {
                                // Web Viewer Link Card
                                AppInnerCard(
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    verticalSpacing = 8.dp
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Share,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            text = "Web Viewer Link",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    if (groupWebUrl.isNotBlank()) {
                                        Text(
                                            text = groupWebUrl,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            FilledTonalButton(
                                                onClick = {
                                                    val clipboard = screenContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                                    clipboard?.setPrimaryClip(
                                                        ClipData.newPlainText("${pendingMenuGroup.displayName} Web Link", groupWebUrl)
                                                    )
                                                    Toast.makeText(screenContext, "Web viewer link copied", Toast.LENGTH_SHORT).show()
                                                    activeOverlay = null
                                                },
                                                shape = AppDesignTokens.ButtonShape,
                                                contentPadding = AppDesignTokens.ButtonContentPadding,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.ContentCopy,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(15.dp)
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text("Copy Link", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                            FilledTonalButton(
                                                onClick = {
                                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                        type = "text/plain"
                                                        putExtra(Intent.EXTRA_SUBJECT, "${pendingMenuGroup.displayName} - WADriveSync")
                                                        putExtra(Intent.EXTRA_TEXT, groupWebUrl)
                                                    }
                                                    activeOverlay = null
                                                    runCatching {
                                                        screenContext.startActivity(Intent.createChooser(shareIntent, "Share Group Viewer Link"))
                                                    }
                                                },
                                                shape = AppDesignTokens.ButtonShape,
                                                contentPadding = AppDesignTokens.ButtonContentPadding,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Share,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(15.dp)
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text("Share", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                        }
                                    } else {
                                        Text(
                                            text = "Set up Google Apps Script in Settings to generate a direct web viewer link for this group.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }

                                // Group Backup Card
                                AppInnerCard(
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    verticalSpacing = 8.dp
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.UploadFile,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            text = "Group Backup",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    Text(
                                        text = "Export or import this group's captured messages and media archive.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        FilledTonalButton(
                                            onClick = {
                                                val title = pendingMenuGroup.whatsappTitle
                                                activeOverlay = null
                                                onExportGroup(title)
                                            },
                                            shape = AppDesignTokens.ButtonShape,
                                            contentPadding = AppDesignTokens.ButtonContentPadding,
                                            modifier = Modifier
                                                .weight(1f)
                                                .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.UploadFile,
                                                contentDescription = null,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Export", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        FilledTonalButton(
                                            onClick = {
                                                val title = pendingMenuGroup.whatsappTitle
                                                activeOverlay = null
                                                onImportGroup(title)
                                            },
                                            shape = AppDesignTokens.ButtonShape,
                                            contentPadding = AppDesignTokens.ButtonContentPadding,
                                            modifier = Modifier
                                                .weight(1f)
                                                .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Download,
                                                contentDescription = null,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Import", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                            }
                        }
                    }
                }
            }
        }

        ActiveMainOverlay.AddGroupPicker -> {
            val filteredDetected = remember(uiState.untrackedDetectedChats, addDraft.whatsappTitle) {
                if (addMenuTab == AddGroupMenuTab.PICK_CHAT) {
                    filterDetectedChatsForPicker(uiState.untrackedDetectedChats, addDraft.whatsappTitle)
                } else {
                    uiState.untrackedDetectedChats
                }
            }
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            AppModalBottomSheet(
                onDismissRequest = { activeOverlay = null },
                sheetState = sheetState
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .imePadding()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (addMenuTab == AddGroupMenuTab.PICK_CHAT) {
                                    "Add Group or Contact"
                                } else {
                                    "Configure Before Adding"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (addMenuTab == AddGroupMenuTab.PICK_CHAT) {
                                    "Pick a detected chat or enter a name to configure options"
                                } else {
                                    "Set Display Name, Sync, Incognito, Filters & Group Color"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (addMenuTab == AddGroupMenuTab.PICK_CHAT && uiState.untrackedDetectedChats.isNotEmpty()) {
                            TextButton(
                                onClick = { activeOverlay = ActiveMainOverlay.ClearDetectedChatsConfirm },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.defaultMinSize(minHeight = 32.dp)
                            ) {
                                Text("Clear all", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }

                    val activeFilterCount = addDraft.filters.activeFilterCount
                    val configureTabLabel = buildString {
                        append(AddGroupMenuTab.CONFIGURE.label)
                        val countBadges = (if (addDraft.isIncognito) 1 else 0) +
                            (if (!addDraft.syncEnabled) 1 else 0) +
                            activeFilterCount
                        if (countBadges > 0) append(" ($countBadges)")
                    }
                    AppSegmentedTabRow(
                        labels = listOf(AddGroupMenuTab.PICK_CHAT.label, configureTabLabel),
                        selectedIndex = addMenuTab.ordinal,
                        onSelectIndex = { idx ->
                            val targetTab = AddGroupMenuTab.entries.getOrNull(idx) ?: return@AppSegmentedTabRow
                            if (targetTab == AddGroupMenuTab.CONFIGURE && addDraft.whatsappTitle.trim().isNotBlank()) {
                                openConfigureForChatTitle(addDraft.whatsappTitle)
                            } else {
                                addMenuTab = targetTab
                            }
                        },
                        equalWidth = true
                    )

                    AnimatedContent(
                        targetState = addMenuTab,
                        transitionSpec = {
                            val forward = targetState.ordinal >= initialState.ordinal
                            if (forward) {
                                (fadeIn(tween(170)) + slideInHorizontally(tween(200)) { it / 5 })
                                    .togetherWith(fadeOut(tween(140)) + slideOutHorizontally(tween(180)) { -it / 5 })
                            } else {
                                (fadeIn(tween(170)) + slideInHorizontally(tween(200)) { -it / 5 })
                                    .togetherWith(fadeOut(tween(140)) + slideOutHorizontally(tween(180)) { it / 5 })
                            }
                        },
                        label = "add_group_tab_transition"
                    ) { activeAddTab ->
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                    when (activeAddTab) {
                        AddGroupMenuTab.PICK_CHAT -> {
                            AddGroupInputsRow(
                                newGroupInput = addDraft.whatsappTitle,
                                inputError = inputError,
                                onGroupInputChange = {
                                    addDraft = addDraft.copy(whatsappTitle = it)
                                    if (inputError != null) inputError = null
                                },
                                onProceedToConfigure = {
                                    openConfigureForChatTitle(addDraft.whatsappTitle)
                                }
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (addDraft.whatsappTitle.isBlank()) {
                                        "Recently Detected (${uiState.untrackedDetectedChats.size})"
                                    } else {
                                        "Matching Detected (${filteredDetected.size})"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (filteredDetected.size > 1) {
                                    TextButton(
                                        onClick = {
                                            var addedCount = 0
                                            filteredDetected.forEach { title ->
                                                if (onAddGroup(title, null, false, GroupFilterConfig.NONE, null, true, false, false)) {
                                                    addedCount++
                                                }
                                            }
                                            if (addedCount > 0) {
                                                Toast.makeText(
                                                    screenContext,
                                                    "Added $addedCount chat(s)",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                            activeOverlay = null
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.defaultMinSize(minHeight = 30.dp)
                                    ) {
                                        Text(
                                            text = "Add all (${filteredDetected.size})",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                } else if (uiState.untrackedDetectedChats.isNotEmpty()) {
                                    Text(
                                        text = "Tap Add for instant sync",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            if (filteredDetected.isNotEmpty()) {
                                AppInnerCard(
                                    contentPadding = PaddingValues(vertical = 4.dp, horizontal = 8.dp),
                                    verticalSpacing = 0.dp
                                ) {
                                    LazyColumn(
                                        state = detectedPickerListState,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 310.dp),
                                        verticalArrangement = Arrangement.spacedBy(0.dp)
                                    ) {
                                        items(
                                            items = filteredDetected,
                                            key = { it }
                                        ) { suggestedTitle ->
                                            val isRtl = remember(suggestedTitle) { containsRtlText(suggestedTitle) }
                                            val distinctHex = uiState.detectedChatAvatarHex[suggestedTitle]
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(AppDesignTokens.ChipShape)
                                                    .clickable { openConfigureForChatTitle(suggestedTitle) }
                                                    .padding(horizontal = 4.dp, vertical = 7.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                                            ) {
                                                GroupAvatar(
                                                    displayName = suggestedTitle,
                                                    isDarkTheme = isDarkTheme,
                                                    resolvedAvatarHex = distinctHex,
                                                    size = 34.dp
                                                )
                                                Text(
                                                    text = suggestedTitle,
                                                    style = MaterialTheme.typography.bodyMedium.copy(
                                                        textDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr,
                                                        textAlign = if (isRtl) TextAlign.End else TextAlign.Start
                                                    ),
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                Box(
                                                    modifier = Modifier
                                                        .clip(AppDesignTokens.PillShape)
                                                        .background(
                                                            MaterialTheme.colorScheme.primary,
                                                            AppDesignTokens.PillShape
                                                        )
                                                        .clickable {
                                                            val added = onAddGroup(
                                                                suggestedTitle,
                                                                null,
                                                                false,
                                                                GroupFilterConfig.NONE,
                                                                null,
                                                                true,
                                                                false,
                                                                false
                                                            )
                                                            Toast.makeText(
                                                                screenContext,
                                                                if (added) "Tracking \"$suggestedTitle\"" else "\"$suggestedTitle\" already added",
                                                                Toast.LENGTH_SHORT
                                                            ).show()
                                                        }
                                                        .padding(horizontal = 12.dp, vertical = 6.dp)
                                                ) {
                                                    Text(
                                                        text = "+ Add",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = MaterialTheme.colorScheme.onPrimary
                                                    )
                                                }
                                                CompactCardIconAction(
                                                    imageVector = Icons.Default.Close,
                                                    contentDescription = "Dismiss $suggestedTitle",
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    iconSize = 15.dp,
                                                    onClick = { onDismissDetectedChat(suggestedTitle) }
                                                )
                                            }
                                            if (suggestedTitle != filteredDetected.lastOrNull()) {
                                                HorizontalDivider(
                                                    color = AppDesignTokens.cardBorderColor().copy(alpha = 0.45f)
                                                )
                                            }
                                        }
                                    }
                                }
                            } else {
                                AppInnerCard(verticalSpacing = 8.dp) {
                                    Text(
                                        text = if (addDraft.whatsappTitle.isNotBlank()) {
                                            "No detected chat matches \"${addDraft.whatsappTitle.trim()}\". Tap the arrow button above to add it manually."
                                        } else {
                                            "No chats detected yet. Open WhatsApp Web inside the app and scroll your chat list to discover all groups & contacts automatically."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    FilledTonalButton(
                                        onClick = {
                                            activeOverlay = null
                                            onOpenWhatsAppWeb()
                                        },
                                        shape = AppDesignTokens.ButtonShape,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Language,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Open WhatsApp Web")
                                    }
                                }
                            }
                        }

                        AddGroupMenuTab.CONFIGURE -> {
                            val trimmedTitle = addDraft.whatsappTitle.trim()
                            val autoDistinctHex = uiState.detectedChatAvatarHex[trimmedTitle]
                                ?: remember(trimmedTitle, trackedGroups, uiState.untrackedDetectedChats) {
                                    val allExisting = trackedGroups.map { it.whatsappTitle }
                                    val pinned = trackedGroups.associate {
                                        it.whatsappTitle to (it.customAccentHex ?: it.resolvedAvatarHex)
                                    }
                                    if (trimmedTitle.isNotBlank()) {
                                        SenderColorPalette.assignDistinctAvatarColors(
                                            orderedGroupNames = allExisting + trimmedTitle,
                                            customHexByGroup = pinned
                                        )[trimmedTitle]?.backgroundHex
                                    } else {
                                        null
                                    }
                                }
                            val previewName = addDraft.displayName.trim().ifBlank { trimmedTitle.ifBlank { "Group" } }

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f, fill = false)
                                    .heightIn(max = 380.dp)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                // Live preview header card
                                AppInnerCard(
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    verticalSpacing = 6.dp
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        GroupAvatar(
                                            displayName = previewName,
                                            isDarkTheme = isDarkTheme,
                                            customAccentHex = addDraft.customAccentHex,
                                            resolvedAvatarHex = autoDistinctHex,
                                            size = 40.dp
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = previewName,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = if (trimmedTitle.isNotBlank()) {
                                                    "WhatsApp chat: \"$trimmedTitle\""
                                                } else {
                                                    "Enter a WhatsApp chat name on Tab 1 first"
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }

                                    if (trimmedTitle.isBlank()) {
                                        TextField(
                                            value = addDraft.whatsappTitle,
                                            onValueChange = { addDraft = addDraft.copy(whatsappTitle = it) },
                                            label = { Text("Exact WhatsApp Name") },
                                            placeholder = { Text("Enter group or contact name") },
                                            singleLine = true,
                                            shape = AppDesignTokens.InnerCardShape,
                                            colors = AppDesignTokens.flatTextFieldColors(),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }

                                    val addHasCustomNickname = hasCustomDisplayName(addDraft.displayName, trimmedTitle)
                                    TextField(
                                        value = addDraft.displayName,
                                        onValueChange = { addDraft = addDraft.copy(displayName = it) },
                                        label = { Text("Display Name (App & HTML)") },
                                        placeholder = { Text(trimmedTitle.ifBlank { "Optional custom display name" }) },
                                        singleLine = true,
                                        shape = AppDesignTokens.InnerCardShape,
                                        colors = AppDesignTokens.flatTextFieldColors(),
                                        trailingIcon = if (addHasCustomNickname) {
                                            {
                                                IconButton(onClick = { addDraft = addDraft.copy(displayName = trimmedTitle) }) {
                                                    Icon(
                                                        imageVector = Icons.Default.RestartAlt,
                                                        contentDescription = "Reset display name to actual WhatsApp name",
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            }
                                        } else {
                                            null
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    if (addHasCustomNickname) {
                                        TextButton(
                                            onClick = { addDraft = addDraft.copy(displayName = trimmedTitle) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.RestartAlt,
                                                contentDescription = null,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Reset to Actual Name")
                                        }
                                    }
                                }

                                // Explicit Sync / Don't Sync selector
                                val (okBg, okFg) = AppDesignTokens.successColors()
                                AppInnerCard(
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    verticalSpacing = 6.dp
                                ) {
                                    Text(
                                        text = "Google Drive Sync",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = if (addDraft.syncEnabled) {
                                            "Messages & media will upload to Google Drive"
                                        } else {
                                            "Messages stay captured locally only (no Drive uploads)"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        val syncBg = if (addDraft.syncEnabled) okBg else AppDesignTokens.cardContainerColor()
                                        val syncFg = if (addDraft.syncEnabled) okFg else MaterialTheme.colorScheme.onSurfaceVariant
                                        val noSyncBg = if (!addDraft.syncEnabled) MaterialTheme.colorScheme.secondaryContainer else AppDesignTokens.cardContainerColor()
                                        val noSyncFg = if (!addDraft.syncEnabled) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .weight(1f)
                                                .defaultMinSize(minHeight = 38.dp)
                                                .clip(AppDesignTokens.ChipShape)
                                                .background(syncBg, AppDesignTokens.ChipShape)
                                                .clickable { addDraft = addDraft.copy(syncEnabled = true) }
                                                .padding(horizontal = 10.dp, vertical = 7.dp)
                                        ) {
                                            Text(
                                                text = "Sync",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = syncFg
                                            )
                                        }
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .weight(1f)
                                                .defaultMinSize(minHeight = 38.dp)
                                                .clip(AppDesignTokens.ChipShape)
                                                .background(noSyncBg, AppDesignTokens.ChipShape)
                                                .clickable { addDraft = addDraft.copy(syncEnabled = false) }
                                                .padding(horizontal = 10.dp, vertical = 7.dp)
                                        ) {
                                            Text(
                                                text = "Don't Sync",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = noSyncFg
                                            )
                                        }
                                    }
                                }

                                val addPreviewFolder = if (addDraft.isIncognito && addDraft.obfuscateFolderName) {
                                    HtmlGenerator.buildObfuscatedFolderName(trimmedTitle)
                                } else {
                                    HtmlGenerator.sanitizeFolderName(trimmedTitle)
                                }
                                GroupPrivacyAndFiltersEditor(
                                    isIncognito = addDraft.isIncognito,
                                    onToggleIncognito = { next ->
                                        addDraft = addDraft.copy(
                                            isIncognito = next,
                                            obfuscateFolderName = if (next) addDraft.obfuscateFolderName else false
                                        )
                                    },
                                    obfuscateFolderName = addDraft.obfuscateFolderName,
                                    onToggleObfuscateFolderName = {
                                        addDraft = addDraft.copy(obfuscateFolderName = it)
                                    },
                                    driveFolderName = addPreviewFolder.ifBlank { null },
                                    filters = addDraft.filters,
                                    onFiltersChange = { addDraft = addDraft.copy(filters = it) },
                                    mentionAlertEnabled = addDraft.mentionAlertEnabled,
                                    onToggleMentionAlert = {
                                        addDraft = addDraft.copy(mentionAlertEnabled = it)
                                    },
                                    customAccentHex = addDraft.customAccentHex,
                                    onAccentHexChange = { addDraft = addDraft.copy(customAccentHex = it) },
                                    autoAvatarPreviewHex = autoDistinctHex
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = { addMenuTab = AddGroupMenuTab.PICK_CHAT },
                                    shape = AppDesignTokens.ButtonShape,
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                                ) {
                                    Text("Back", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Button(
                                    onClick = { saveConfiguredNewGroup() },
                                    enabled = trimmedTitle.isNotBlank(),
                                    shape = AppDesignTokens.ButtonShape,
                                    modifier = Modifier
                                        .weight(1.4f)
                                        .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                                ) {
                                    Text("Save & Add Group", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                        }
                    }
                }
            }
        }

        ActiveMainOverlay.ClearDetectedChatsConfirm -> {
            AppConfirmDialog(
                onDismissRequest = { activeOverlay = ActiveMainOverlay.AddGroupPicker },
                title = "Clear detected chats?",
                icon = Icons.Default.DeleteOutline,
                iconContainerColor = MaterialTheme.colorScheme.errorContainer,
                iconContentColor = MaterialTheme.colorScheme.onErrorContainer,
                confirmButton = {
                    Button(
                        onClick = {
                            onClearDetectedChats()
                            activeOverlay = ActiveMainOverlay.AddGroupPicker
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        shape = AppDesignTokens.ButtonShape
                    ) {
                        Text("Clear")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { activeOverlay = ActiveMainOverlay.AddGroupPicker }) {
                        Text("Cancel")
                    }
                }
            ) {
                Text("Removes all unadded detected WhatsApp chats from this list.")
            }
        }

        null -> Unit
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = "WADriveSync Web",
                subtitle = if (trackedGroups.isNotEmpty()) "${trackedGroups.size} saved · ${uiState.selectedFolderName ?: "Phone only"}" else null,
                actions = {
                    IconButton(onClick = onOpenWhatsAppWeb) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Language,
                                contentDescription = if (uiState.isWhatsAppWebLinked) "WhatsApp Web (connected)" else "Link WhatsApp Web"
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .size(8.dp)
                                    .background(
                                        if (uiState.isWhatsAppWebLinked) AppDesignTokens.SuccessDot else AppDesignTokens.WarningDot,
                                        CircleShape
                                    )
                            )
                        }
                    }
                    when (updateStatus) {
                        is UpdateStatus.Available -> {
                            IconButton(
                                onClick = {
                                    activeOverlay = ActiveMainOverlay.UpdateAvailable
                                }
                            ) {
                                BadgedBox(
                                    badge = {
                                        Badge(containerColor = MaterialTheme.colorScheme.primary)
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.SystemUpdate,
                                        contentDescription = "Update available: v${updateStatus.updateInfo.latestVersionName}",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                        is UpdateStatus.Downloading -> {
                            TextButton(
                                onClick = { activeOverlay = ActiveMainOverlay.UpdateDownloading },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                CircularProgressIndicator(
                                    progress = { (updateStatus.progressPercent / 100f).coerceIn(0f, 1f) },
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.2.dp
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "${updateStatus.progressPercent}%",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        is UpdateStatus.ReadyToInstall -> {
                            val (_, okFg) = AppDesignTokens.successColors()
                            IconButton(
                                onClick = {
                                    com.veltz_org.wadrivesync.updater.AppUpdater.launchPackageInstaller(
                                        screenContext,
                                        updateStatus.apkFile
                                    )
                                }
                            ) {
                                BadgedBox(
                                    badge = {
                                        Badge(containerColor = AppDesignTokens.SuccessDot)
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.SystemUpdate,
                                        contentDescription = updateStatus.updateInfo?.let {
                                            "Ready to install v${it.latestVersionName}"
                                        } ?: "Install update",
                                        tint = okFg
                                    )
                                }
                            }
                        }
                        is UpdateStatus.Error -> {
                            IconButton(
                                onClick = { activeOverlay = ActiveMainOverlay.UpdateError }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SystemUpdate,
                                    contentDescription = "Update error — tap for details",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        else -> Unit
                    }
                    IconButton(onClick = onOpenSettings) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = if (uiState.appsScriptUpdateAvailable) {
                                    "Settings (Apps Script update available)"
                                } else {
                                    "Settings"
                                }
                            )
                            if (uiState.appsScriptUpdateAvailable) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(8.dp)
                                        .background(MaterialTheme.colorScheme.primary, CircleShape)
                                )
                            }
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        var reorderDraftTitles by remember(trackedGroups, isReorderMode) {
            mutableStateOf(trackedGroups.map { it.whatsappTitle })
        }
        var draggedGroupTitle by remember(isReorderMode) { mutableStateOf<String?>(null) }
        var draggedDeltaY by remember(isReorderMode) { mutableFloatStateOf(0f) }
        val groupsByTitle = remember(trackedGroups) { trackedGroups.associateBy { it.whatsappTitle } }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(AppDesignTokens.effectiveSectionSpacing())
        ) {
            if (!uiState.isWhatsAppWebLinked) {
                item(
                    key = "service_disabled_alert",
                    contentType = "service_disabled_alert"
                ) {
                    WhatsAppWebNotLinkedAlertCard(
                        onLinkClick = onOpenWhatsAppWeb
                    )
                }
            }

            // Slim, clean status pill
            item(
                key = "live_status_card",
                contentType = "live_status_card"
            ) {
                LiveDetectionStatusCard(
                    notificationAccessGranted = uiState.isWhatsAppWebLinked,
                    isListenerConnected = uiState.isWhatsAppWebLinked,
                    driveSyncMode = uiState.driveSyncMode,
                    isCharging = uiState.isCharging,
                    queuedSyncCount = uiState.queuedSyncCount,
                    isSyncingFolder = uiState.isSyncingFolder,
                    syncProgress = uiState.syncProgress,
                    syncCooldownUntilMs = uiState.syncCooldownUntilMs,
                    selectedFolderName = uiState.selectedFolderName,
                    hasEnabledSyncGroups = trackedGroups.any { it.syncEnabled },
                    lastFolderSyncTime = uiState.lastFolderSyncTime,
                    lastSyncedGroupName = uiState.lastSyncedGroupName,
                    lastCapturedMessage = uiState.lastCapturedMessage,
                    whatsAppWebStatusLabel = uiState.whatsAppWebStatusLabel,
                    onOpenWhatsAppWeb = onOpenWhatsAppWeb,
                    onPickFolder = onPickFolder,
                    onSyncNow = onSyncNow
                )
            }

            // Compact action bar: Open All-Groups Archive + Web + Add (opens detected-chats picker sheet)
            item(
                key = "open_index_and_add_bar",
                contentType = "open_index_and_add_bar"
            ) {
                val detectedCount = uiState.untrackedDetectedChats.size
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        onClick = onOpenIndexHtml,
                        shape = AppDesignTokens.ButtonShape,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Description,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Archive",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    FilledTonalButton(
                        onClick = onOpenWhatsAppWeb,
                        shape = AppDesignTokens.ButtonShape,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(
                                    if (uiState.isWhatsAppWebLinked) AppDesignTokens.SuccessDot else AppDesignTokens.WarningDot,
                                    CircleShape
                                )
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (uiState.isWhatsAppWebLinked) "WhatsApp" else "Link Web",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1
                        )
                    }
                    FilledTonalButton(
                        onClick = openAddPicker,
                        shape = AppDesignTokens.ButtonShape,
                        colors = if (detectedCount > 0) {
                            ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            ButtonDefaults.filledTonalButtonColors(
                                containerColor = AppDesignTokens.cardContainerColor(),
                                contentColor = MaterialTheme.colorScheme.onSurface
                            )
                        },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        modifier = Modifier.defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "Add group or contact",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (detectedCount > 0) "Add ($detectedCount)" else "Add",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1
                        )
                    }
                }
            }

            item(
                key = "header_menu",
                contentType = "header_menu"
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (trackedGroups.isNotEmpty()) {
                                "Saved Chats (${trackedGroups.size})"
                            } else {
                                "Saved Chats"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (isReorderMode) {
                            Text(
                                text = "Drag ≡ handle to set order, then tap Done",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (trackedGroups.size > 1) {
                        Spacer(modifier = Modifier.width(8.dp))
                        val reorderBg = if (isReorderMode) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            AppDesignTokens.cardContainerColor()
                        }
                        val reorderFg = if (isReorderMode) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .clip(AppDesignTokens.PillShape)
                                .background(reorderBg, AppDesignTokens.PillShape)
                                .clickable {
                                    if (!isReorderMode) {
                                        activeOverlay = null
                                        isReorderMode = true
                                    } else {
                                        isReorderMode = false
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = if (isReorderMode) Icons.Default.Check else Icons.Default.SwapVert,
                                contentDescription = if (isReorderMode) "Done reordering" else "Reorder groups",
                                tint = reorderFg,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = if (isReorderMode) "Done" else "Reorder",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = reorderFg,
                                maxLines = 1
                            )
                        }
                    } else if (trackedGroups.size == 1) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Hold card for menu",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (trackedGroups.isEmpty()) {
                item(
                    key = "tracked_groups_empty",
                    contentType = "tracked_groups_empty"
                ) {
                    AppSectionCard(verticalSpacing = 10.dp) {
                        Text(
                            text = if (uiState.untrackedDetectedChats.isNotEmpty()) {
                                "No tracked groups yet. ${uiState.untrackedDetectedChats.size} WhatsApp chat(s) detected and ready to pick."
                            } else {
                                "No tracked groups or contacts yet. Tap Add to pick from detected WhatsApp chats or enter a name."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = openAddPicker,
                            shape = AppDesignTokens.ButtonShape,
                            contentPadding = AppDesignTokens.ButtonContentPadding,
                            modifier = Modifier.defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Add Group or Contact")
                        }
                    }
                }
            } else {
                val displayedGroups = if (isReorderMode) {
                    reorderDraftTitles.mapNotNull { groupsByTitle[it] }.ifEmpty { trackedGroups }
                } else {
                    trackedGroups
                }
                val lastGroupIndex = displayedGroups.lastIndex
                itemsIndexed(
                    items = displayedGroups,
                    key = { _, item -> item.id },
                    contentType = { _, _ -> if (isReorderMode) "group_reorder_row" else "group_card" }
                ) { index, group ->
                    if (isReorderMode) {
                        val isDragged = draggedGroupTitle == group.whatsappTitle
                        ReorderGroupRow(
                            position = index + 1,
                            group = group,
                            isDarkTheme = isDarkTheme,
                            isDragged = isDragged,
                            dragOffsetY = if (isDragged) draggedDeltaY else 0f,
                            canMoveUp = index > 0,
                            canMoveDown = index < lastGroupIndex,
                            onMoveGroupUp = {
                                if (index > 0) {
                                    val nextOrder = reorderDraftTitles.toMutableList()
                                    val moved = nextOrder.removeAt(index)
                                    nextOrder.add(index - 1, moved)
                                    reorderDraftTitles = nextOrder
                                    if (!onReorderGroups(nextOrder)) {
                                        onMoveGroupUp(group.whatsappTitle)
                                    }
                                }
                            },
                            onMoveGroupDown = {
                                if (index < reorderDraftTitles.lastIndex) {
                                    val nextOrder = reorderDraftTitles.toMutableList()
                                    val moved = nextOrder.removeAt(index)
                                    nextOrder.add(index + 1, moved)
                                    reorderDraftTitles = nextOrder
                                    if (!onReorderGroups(nextOrder)) {
                                        onMoveGroupDown(group.whatsappTitle)
                                    }
                                }
                            },
                            onDragStart = {
                                draggedGroupTitle = group.whatsappTitle
                                draggedDeltaY = 0f
                            },
                            onDragDelta = { deltaY, stepPx ->
                                draggedDeltaY += deltaY
                                val currentIdx = reorderDraftTitles.indexOf(group.whatsappTitle)
                                if (currentIdx >= 0 && stepPx > 0f) {
                                    val threshold = stepPx * 0.62f
                                    if (draggedDeltaY > threshold && currentIdx < reorderDraftTitles.lastIndex) {
                                        val nextOrder = reorderDraftTitles.toMutableList()
                                        val moved = nextOrder.removeAt(currentIdx)
                                        nextOrder.add(currentIdx + 1, moved)
                                        reorderDraftTitles = nextOrder
                                        draggedDeltaY -= stepPx
                                    } else if (draggedDeltaY < -threshold && currentIdx > 0) {
                                        val nextOrder = reorderDraftTitles.toMutableList()
                                        val moved = nextOrder.removeAt(currentIdx)
                                        nextOrder.add(currentIdx - 1, moved)
                                        reorderDraftTitles = nextOrder
                                        draggedDeltaY += stepPx
                                    }
                                }
                            },
                            onDragEndOrCancel = {
                                val finalOrder = reorderDraftTitles
                                draggedGroupTitle = null
                                draggedDeltaY = 0f
                                onReorderGroups(finalOrder)
                            }
                        )
                    } else {
                        TrackedGroupRow(
                            group = group,
                            isDarkTheme = isDarkTheme,
                            isSyncingGroup = group.syncStatus == TrackedGroupSyncStatus.SYNCING ||
                                group.whatsappTitle in uiState.syncingGroupNames,
                            syncProgress = uiState.syncProgress,
                            onSyncGroup = onSyncGroup,
                            onOpenGroupHtml = onOpenGroupHtml,
                            onOpenGroupMenu = openGroupMenu
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReorderGroupRow(
    position: Int,
    group: TrackedGroupSummary,
    isDarkTheme: Boolean,
    isDragged: Boolean,
    dragOffsetY: Float,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveGroupUp: () -> Unit,
    onMoveGroupDown: () -> Unit,
    onDragStart: () -> Unit,
    onDragDelta: (Float, Float) -> Unit,
    onDragEndOrCancel: () -> Unit
) {
    val isDisplayNameRtl = remember(group.displayName) { containsRtlText(group.displayName) }
    val cardShape = AppDesignTokens.CardShape
    val fallbackStepPx = with(LocalDensity.current) { 74.dp.toPx() }
    var measuredRowHeightPx by remember { mutableFloatStateOf(fallbackStepPx) }
    val rowBg = if (isDragged) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
    } else {
        AppDesignTokens.cardContainerColor()
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .zIndex(if (isDragged) 2f else 0f)
            .offset { IntOffset(0, dragOffsetY.roundToInt()) }
            .onGloballyPositioned { coords ->
                if (coords.size.height > 0) {
                    measuredRowHeightPx = coords.size.height.toFloat() + 12f
                }
            }
            .clip(cardShape)
            .background(rowBg, cardShape)
            .semantics {
                customActions = buildList {
                    if (canMoveUp) add(CustomAccessibilityAction("Move ${group.displayName} up") { onMoveGroupUp(); true })
                    if (canMoveDown) add(CustomAccessibilityAction("Move ${group.displayName} down") { onMoveGroupDown(); true })
                }
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(26.dp)
                .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape)
        ) {
            Text(
                text = position.toString(),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
        }
        GroupAvatar(
            displayName = group.displayName,
            isDarkTheme = isDarkTheme,
            customAccentHex = group.customAccentHex,
            resolvedAvatarHex = group.resolvedAvatarHex,
            size = 36.dp
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = group.displayName,
                style = MaterialTheme.typography.titleSmall.copy(
                    textDirection = if (isDisplayNameRtl) TextDirection.Rtl else TextDirection.Ltr,
                    textAlign = if (isDisplayNameRtl) TextAlign.End else TextAlign.Start
                ),
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
            )
            if (group.displayName != group.whatsappTitle) {
                Text(
                    text = group.whatsappTitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(40.dp)
                .clip(AppDesignTokens.ChipShape)
                .background(
                    if (isDragged) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
                    AppDesignTokens.ChipShape
                )
                .pointerInput(group.whatsappTitle) {
                    detectVerticalDragGestures(
                        onDragStart = { onDragStart() },
                        onDragEnd = { onDragEndOrCancel() },
                        onDragCancel = { onDragEndOrCancel() },
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            onDragDelta(dragAmount, measuredRowHeightPx)
                        }
                    )
                }
        ) {
            Icon(
                imageVector = Icons.Default.DragHandle,
                contentDescription = "Drag to reorder ${group.displayName}",
                tint = if (isDragged) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
private fun AddGroupInputsRow(
    newGroupInput: String,
    inputError: String?,
    onGroupInputChange: (String) -> Unit,
    onProceedToConfigure: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TextField(
                value = newGroupInput,
                onValueChange = onGroupInputChange,
                shape = AppDesignTokens.InnerCardShape,
                colors = AppDesignTokens.flatTextFieldColors(),
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                },
                trailingIcon = if (newGroupInput.isNotEmpty()) {
                    {
                        IconButton(onClick = { onGroupInputChange("") }) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Clear search",
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                } else {
                    null
                },
                placeholder = {
                    Text(
                        text = "Filter detected or type exact name",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    textDirection = TextDirection.Content
                ),
                singleLine = true,
                isError = inputError != null,
                keyboardOptions = KeyboardOptions(
                    imeAction = ImeAction.Next
                ),
                keyboardActions = KeyboardActions(
                    onNext = { onProceedToConfigure() },
                    onDone = { onProceedToConfigure() }
                ),
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = onProceedToConfigure,
                shape = AppDesignTokens.ButtonShape,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                modifier = Modifier.defaultMinSize(minHeight = 52.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "Configure and add",
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        if (inputError != null) {
            Text(
                text = inputError,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun ServiceDisabledAlertCard(
    listenerMissing: Boolean,
    accessibilityMissing: Boolean,
    isXiaomiDevice: Boolean,
    onOpenNotificationSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val missingSummary = when {
        listenerMissing && accessibilityMissing -> "Background Capture & Accessibility Reader were turned off by the system."
        listenerMissing -> "Background Capture (Notification Listener) was turned off by the system."
        else -> "Open-Chats & Media Reader (Accessibility) was turned off by the system."
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AppDesignTokens.cardShape(),
        color = MaterialTheme.colorScheme.errorContainer,
        border = AppDesignTokens.optionalCardBorder(MaterialTheme.colorScheme.error.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Capture Service Stopped",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
            Text(
                text = missingSummary + if (isXiaomiDevice) {
                    " On Xiaomi/HyperOS, enable Autostart and Battery: No restrictions in Settings."
                } else {
                    ""
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (listenerMissing) {
                    Button(
                        onClick = onOpenNotificationSettings,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("Fix Listener", style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (accessibilityMissing) {
                    Button(
                        onClick = onOpenAccessibilitySettings,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("Fix Accessibility", style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (isXiaomiDevice) {
                    FilledTonalButton(
                        onClick = onOpenSettings,
                        shape = AppDesignTokens.ButtonShape,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text("HyperOS Guide", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun WhatsAppWebNotLinkedAlertCard(
    onLinkClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AppDesignTokens.cardShape(),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
        border = AppDesignTokens.optionalCardBorder()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Language,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Link WhatsApp Web",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            Text(
                text = "Sign in to WhatsApp Web right inside this app to discover groups and capture messages cleanly — no Notification Access or Accessibility needed.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Button(
                onClick = onLinkClick,
                shape = AppDesignTokens.ButtonShape,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                modifier = Modifier.defaultMinSize(minHeight = AppDesignTokens.CompactButtonHeight)
            ) {
                Text("Link WhatsApp Web", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

private fun containsRtlText(text: String): Boolean {
    for (ch in text) {
        val code = ch.code
        if (code in 0x0590..0x05FF || code in 0x0600..0x06FF) {
            return true
        }
    }
    return false
}

@Composable
private fun LiveDetectionStatusCard(
    notificationAccessGranted: Boolean,
    isListenerConnected: Boolean,
    driveSyncMode: DriveSyncMode,
    isCharging: Boolean,
    queuedSyncCount: Int,
    isSyncingFolder: Boolean,
    syncProgress: SyncProgressState = SyncProgressState(),
    syncCooldownUntilMs: Long = 0L,
    selectedFolderName: String?,
    hasEnabledSyncGroups: Boolean,
    lastFolderSyncTime: Long,
    lastSyncedGroupName: String?,
    lastCapturedMessage: CapturedMessage?,
    whatsAppWebStatusLabel: String = "",
    onOpenWhatsAppWeb: () -> Unit = {},
    onPickFolder: () -> Unit = {},
    onSyncNow: () -> Unit = {}
) {
    var cooldownRemainingSec by remember(syncCooldownUntilMs) {
        mutableIntStateOf(
            if (syncCooldownUntilMs > 0L) {
                (((syncCooldownUntilMs - System.currentTimeMillis()).coerceAtLeast(0L) + 999L) / 1000L).toInt()
            } else {
                0
            }
        )
    }
    LaunchedEffect(syncCooldownUntilMs) {
        if (syncCooldownUntilMs <= 0L) {
            cooldownRemainingSec = 0
            return@LaunchedEffect
        }
        while (true) {
            val remMs = (syncCooldownUntilMs - System.currentTimeMillis()).coerceAtLeast(0L)
            val remSec = ((remMs + 999L) / 1000L).toInt()
            cooldownRemainingSec = remSec
            if (remSec <= 0) break
            delay(1_000L)
        }
    }
    val isActive = notificationAccessGranted && isListenerConnected
    val statusColor = when {
        isActive -> AppDesignTokens.SuccessDot
        else -> AppDesignTokens.WarningDot
    }
    val statusLabel = when {
        isActive -> "WhatsApp Web Connected"
        else -> "WhatsApp Web Not Linked"
    }
    val hasFolder = !selectedFolderName.isNullOrBlank()
    val modeLabel = when (driveSyncMode) {
        DriveSyncMode.WHEN_CHARGING,
        DriveSyncMode.SCHEDULED_INTERVAL -> if (isCharging) "When Charging · Plugged" else "When Charging"
        DriveSyncMode.LIVE_ALWAYS -> "Live Sync"
        DriveSyncMode.MANUAL_ONLY -> "Manual Only"
    }
    val syncPillText = when {
        isSyncingFolder -> "Syncing to Drive..."
        cooldownRemainingSec > 0 -> "Cooldown · ${cooldownRemainingSec}s"
        queuedSyncCount > 0 -> "$modeLabel · $queuedSyncCount queued"
        else -> modeLabel
    }
    val secondaryLine = remember(lastFolderSyncTime, lastSyncedGroupName, lastCapturedMessage?.timestamp, lastCapturedMessage?.groupName, whatsAppWebStatusLabel) {
        when {
            lastFolderSyncTime > 0L -> {
                val formattedTime = HtmlGenerator.formatTimestamp(lastFolderSyncTime)
                val syncedLabel = lastSyncedGroupName?.takeIf { it.isNotBlank() }
                if (syncedLabel != null) {
                    "Last synced: $syncedLabel · $formattedTime"
                } else {
                    "Last synced: $formattedTime"
                }
            }
            lastCapturedMessage != null -> {
                val formattedTime = HtmlGenerator.formatTimestamp(lastCapturedMessage.timestamp)
                "Last saved locally: ${lastCapturedMessage.groupName} · $formattedTime"
            }
            whatsAppWebStatusLabel.isNotBlank() -> whatsAppWebStatusLabel
            else -> "Ready for saved WhatsApp chats"
        }
    }

    val cardShape = AppDesignTokens.cardShape()
    val cardBorder = if (isSyncingFolder) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    } else {
        AppDesignTokens.cardBorderColor()
    }
    val pillBg = if (isSyncingFolder) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.78f)
    }
    val pillFg = if (isSyncingFolder) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(AppDesignTokens.cardContainerColor(), cardShape)
            .clickable(onClick = onOpenWhatsAppWeb)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(statusColor, CircleShape)
            )
            Text(
                text = statusLabel,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Box(
                modifier = Modifier
                    .background(pillBg, CircleShape)
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text(
                    text = syncPillText,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = pillFg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Text(
            text = secondaryLine,
            style = MaterialTheme.typography.bodySmall.copy(
                textDirection = TextDirection.Content
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (isSyncingFolder || syncProgress.isActive) {
            val targetOverall = syncProgress.fraction.coerceIn(0.02f, 1f)
            val animatedOverall by animateFloatAsState(
                targetValue = targetOverall,
                animationSpec = tween(durationMillis = 200),
                label = "overallSyncProgress"
            )
            val pct = (targetOverall * 100f).roundToInt().coerceIn(0, 100)
            val liveLabel = buildString {
                if (syncProgress.currentGroupName.isNotBlank()) {
                    append(syncProgress.currentGroupName)
                    append(" · ")
                }
                append(syncProgress.stepLabel.ifBlank { "Syncing to Google Drive..." })
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = liveLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "$pct%",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1
                    )
                }
                LinearProgressIndicator(
                    progress = { animatedOverall },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(AppDesignTokens.PillShape)
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                onClick = onPickFolder,
                shape = AppDesignTokens.ButtonShape,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier.weight(1f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.FolderOpen,
                        contentDescription = null,
                        tint = if (hasFolder) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = if (hasFolder) selectedFolderName!! else "Pick Drive Folder",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = if (hasFolder) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (hasFolder) {
                FilledTonalButton(
                    onClick = onSyncNow,
                    enabled = !isSyncingFolder && hasEnabledSyncGroups,
                    shape = AppDesignTokens.ButtonShape,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.defaultMinSize(minHeight = 32.dp)
                ) {
                    if (isSyncingFolder) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(13.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Syncing", style = MaterialTheme.typography.labelMedium)
                    } else {
                        Icon(
                            imageVector = Icons.Default.Sync,
                            contentDescription = "Sync all enabled chats now",
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text("Sync Now", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
internal fun GroupAvatar(
    displayName: String,
    @Suppress("UNUSED_PARAMETER")
    isDarkTheme: Boolean = false,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    customAccentHex: String? = null,
    resolvedAvatarHex: String? = null
) {
    val avatarColors = remember(displayName) {
        SenderColorPalette.avatarColorsForGroup(displayName)
    }
    val effectiveHex = customAccentHex ?: resolvedAvatarHex
    val customArgb = remember(effectiveHex) {
        AppearanceConfig.parseCustomAccentArgb(effectiveHex)
    }
    val bgColor = remember(customArgb, avatarColors) {
        if (customArgb != null) Color(customArgb) else Color(avatarColors.backgroundArgb)
    }
    val fgColor = remember(customArgb, bgColor, avatarColors) {
        if (customArgb != null) {
            if (bgColor.luminance() > 0.56f) Color(0xFF0F172A) else Color.White
        } else {
            Color(avatarColors.foregroundArgb)
        }
    }
    val initial = remember(displayName) {
        MediaSyncHelper.avatarInitialForTitle(displayName)
    }
    Box(
        modifier = modifier
            .size(size)
            .background(bgColor, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = initial,
            style = if (size <= 34.dp) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = fgColor,
            maxLines = 1
        )
    }
}

@Composable
private fun CompactCardIconAction(
    imageVector: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    tint: Color,
    enabled: Boolean = true,
    iconSize: Dp = 16.dp,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Icon(
            imageVector = imageVector,
            contentDescription = contentDescription,
            tint = if (enabled) tint else tint.copy(alpha = 0.32f),
            modifier = Modifier.size(iconSize)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrackedGroupRow(
    group: TrackedGroupSummary,
    isDarkTheme: Boolean,
    isSyncingGroup: Boolean = group.syncStatus == TrackedGroupSyncStatus.SYNCING,
    syncProgress: SyncProgressState = SyncProgressState(),
    onSyncGroup: (String) -> Unit = {},
    onOpenGroupHtml: (String) -> Unit,
    onOpenGroupMenu: (TrackedGroupSummary) -> Unit
) {
    val isDisplayNameRtl = remember(group.displayName) { containsRtlText(group.displayName) }
    val isCompact = LocalAppDensity.current == AppDensity.COMPACT
    val cardShape = AppDesignTokens.cardShape()
    val cardBg = AppDesignTokens.cardContainerColor()
    val cardBorder = AppDesignTokens.cardBorderColor()

    // Flat single-clip Box with clean tonal separation and minimal borders for 120fps scrolling
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(cardBg, cardShape)
            .combinedClickable(
                onClick = { onOpenGroupHtml(group.whatsappTitle) },
                onLongClick = { onOpenGroupMenu(group) }
            )
            .padding(
                horizontal = if (isCompact) 12.dp else 15.dp,
                vertical = if (isCompact) 10.dp else 12.dp
            ),
        verticalArrangement = Arrangement.spacedBy(if (isCompact) 5.dp else 7.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (isCompact) 10.dp else 12.dp)
        ) {
            GroupAvatar(
                displayName = group.displayName,
                isDarkTheme = isDarkTheme,
                customAccentHex = group.customAccentHex,
                resolvedAvatarHex = group.resolvedAvatarHex,
                size = if (isCompact) 38.dp else 44.dp
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = group.displayName,
                        style = MaterialTheme.typography.titleSmall.copy(
                            textDirection = if (isDisplayNameRtl) TextDirection.Rtl else TextDirection.Ltr,
                            textAlign = if (isDisplayNameRtl) TextAlign.End else TextAlign.Start
                        ),
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (group.isIncognito) {
                        Box(
                            modifier = Modifier
                                .background(MaterialTheme.colorScheme.secondaryContainer, AppDesignTokens.PillShape)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "Incognito",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    if (group.filters.hasActiveFilters) {
                        Box(
                            modifier = Modifier
                                .background(MaterialTheme.colorScheme.surfaceVariant, AppDesignTokens.PillShape)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "${group.filters.activeFilterCount}F",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    if (group.todayMessageCount > 0) {
                        Box(
                            modifier = Modifier
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f), AppDesignTokens.PillShape)
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "${group.todayMessageCount} today",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                if (group.displayName != group.whatsappTitle) {
                    val isWaTitleRtl = remember(group.whatsappTitle) { containsRtlText(group.whatsappTitle) }
                    Text(
                        text = "WhatsApp: ${group.whatsappTitle}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            textDirection = if (isWaTitleRtl) TextDirection.Rtl else TextDirection.Ltr,
                            textAlign = if (isWaTitleRtl) TextAlign.End else TextAlign.Start
                        ),
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                val last = group.lastMessage
                if (last != null) {
                    val cardSenderLabel = remember(group.lastSenderLabel, last.senderName) {
                        group.lastSenderLabel.ifBlank { last.senderName.ifBlank { "Member" } }
                    }
                    val senderColor = remember(cardSenderLabel, isDarkTheme) {
                        Color(SenderColorPalette.argbForSender(cardSenderLabel, isDarkTheme))
                    }
                    val previewText = remember(group.lastPreviewText, last.id, last.messageText) {
                        group.lastPreviewText.ifBlank { last.messageText }
                    }
                    val previewTime = group.lastPreviewTime
                    val isPreviewRtl = remember(cardSenderLabel, previewText) {
                        containsRtlText(previewText) || containsRtlText(cardSenderLabel)
                    }
                    val styledPreview = remember(cardSenderLabel, previewText, senderColor) {
                        buildAnnotatedString {
                            withStyle(SpanStyle(color = senderColor, fontWeight = FontWeight.SemiBold)) {
                                append(cardSenderLabel)
                                append(":")
                            }
                            append(" ")
                            append(previewText)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = styledPreview,
                            style = MaterialTheme.typography.bodySmall.copy(
                                textDirection = if (isPreviewRtl) TextDirection.Rtl else TextDirection.Ltr,
                                textAlign = if (isPreviewRtl) TextAlign.End else TextAlign.Start
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (previewTime.isNotEmpty()) {
                            Text(
                                text = previewTime,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                maxLines = 1
                            )
                        }
                    }
                } else {
                    Text(
                        text = "Tap to open archive · Hold for menu",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Clean compact footer row: read-only status + single menu trigger (all sync controls live in Drive & Sync)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val (statusText, statusDotColor) = when (group.syncStatus) {
                TrackedGroupSyncStatus.SYNCING -> "Syncing..." to MaterialTheme.colorScheme.primary
                TrackedGroupSyncStatus.WAITING_FOR_CHARGER -> "On charger" to AppDesignTokens.WarningDot
                TrackedGroupSyncStatus.PENDING_SYNC -> "Pending" to MaterialTheme.colorScheme.secondary
                TrackedGroupSyncStatus.SYNCED -> "Synced" to AppDesignTokens.SuccessDot
                TrackedGroupSyncStatus.SYNC_DISABLED -> "Sync off" to MaterialTheme.colorScheme.outline
                TrackedGroupSyncStatus.LOCAL_ONLY -> "Local" to MaterialTheme.colorScheme.outline
            }
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .background(statusDotColor, CircleShape)
            )
            val statusFooterText = buildString {
                append("$statusText · ${group.messageCount} msgs")
                if (group.messageCount == 0 && group.initialHistoryScannedAtMs == 0L) {
                    append(" · Open chat in WA to backfill")
                }
            }
            Text(
                text = statusFooterText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (isSyncingGroup) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(28.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        strokeWidth = 2.dp
                    )
                }
            } else {
                CompactCardIconAction(
                    imageVector = Icons.Default.Sync,
                    contentDescription = if (group.syncEnabled) {
                        "Sync ${group.displayName} now"
                    } else {
                        "Sync disabled for ${group.displayName}"
                    },
                    enabled = group.syncEnabled,
                    tint = MaterialTheme.colorScheme.primary,
                    iconSize = 18.dp,
                    onClick = { onSyncGroup(group.whatsappTitle) }
                )
            }
            CompactCardIconAction(
                imageVector = Icons.Default.MoreVert,
                contentDescription = "Options for ${group.displayName}",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                iconSize = 18.dp,
                onClick = { onOpenGroupMenu(group) }
            )
        }
        if (isSyncingGroup) {
            val groupProg = syncProgress.progressForGroup(group.whatsappTitle, group.displayName)
            if (groupProg != null) {
                val targetGroupFrac = groupProg.clampedFraction.coerceIn(0.03f, 1f)
                val animatedGroupFrac by animateFloatAsState(
                    targetValue = targetGroupFrac,
                    animationSpec = tween(durationMillis = 180),
                    label = "groupSyncProgress_${group.whatsappTitle}"
                )
                val groupPct = (groupProg.clampedFraction * 100f).roundToInt().coerceIn(0, 100)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = groupProg.stepLabel.ifBlank { "Syncing..." },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "$groupPct%",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1
                        )
                    }
                    LinearProgressIndicator(
                        progress = { animatedGroupFrac },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(AppDesignTokens.PillShape)
                    )
                }
            } else if (syncProgress.isActive && syncProgress.totalSteps > 0) {
                val targetFallback = syncProgress.fraction.coerceIn(0.03f, 1f)
                val animatedFallback by animateFloatAsState(
                    targetValue = targetFallback,
                    animationSpec = tween(durationMillis = 200),
                    label = "groupSyncFallback_${group.whatsappTitle}"
                )
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = syncProgress.stepLabel.ifBlank { "Queued for Drive sync..." },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    LinearProgressIndicator(
                        progress = { animatedFallback },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(AppDesignTokens.PillShape)
                    )
                }
            } else {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(AppDesignTokens.PillShape)
                )
            }
        }
    }
}

@Composable
private fun CompactToggleChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val bg = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        AppDesignTokens.innerCardContainerColor()
    }
    val fg = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val borderColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        AppDesignTokens.cardBorderColor()
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .clip(AppDesignTokens.PillShape)
            .background(bg, AppDesignTokens.PillShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp)
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(13.dp)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
            softWrap = false
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupPrivacyAndFiltersEditor(
    isIncognito: Boolean,
    onToggleIncognito: (Boolean) -> Unit,
    obfuscateFolderName: Boolean = false,
    onToggleObfuscateFolderName: (Boolean) -> Unit = {},
    driveFolderName: String? = null,
    filters: GroupFilterConfig,
    onFiltersChange: (GroupFilterConfig) -> Unit,
    mentionAlertEnabled: Boolean = false,
    onToggleMentionAlert: (Boolean) -> Unit = {},
    customAccentHex: String?,
    onAccentHexChange: (String?) -> Unit,
    autoAvatarPreviewHex: String? = null,
    showRetroactiveCleanup: Boolean = false,
    isRunningCleanup: Boolean = false,
    onRunRetroactiveCleanup: () -> Unit = {}
) {
    val editorContext = LocalContext.current
    var keywordsText by remember(filters.blockedKeywords) {
        mutableStateOf(filters.blockedKeywords.joinToString(", "))
    }
    var blockedSendersText by remember(filters.blockedSenders) {
        mutableStateOf(filters.blockedSenders.joinToString(", "))
    }
    val activePreset = filters.activePresetOrNull()

    // 1. Incognito Mode & Drive folder privacy card
    AppInnerCard(
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        verticalSpacing = 8.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.VisibilityOff,
                contentDescription = null,
                tint = if (isIncognito) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isIncognito) "Incognito — hidden from index.html" else "Incognito Mode",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Still backs up messages & files to Google Drive, but hides this chat from index.html & Web Viewer",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = isIncognito,
                onCheckedChange = onToggleIncognito
            )
        }
        AnimatedVisibility(visible = isIncognito) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                HorizontalDivider(color = AppDesignTokens.cardBorderColor().copy(alpha = 0.5f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = if (obfuscateFolderName) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Obfuscate Drive folder name (vault_<hash>)",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Hides real chat title in Drive folder names",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = obfuscateFolderName,
                        onCheckedChange = onToggleObfuscateFolderName
                    )
                }
            }
        }
        if (!driveFolderName.isNullOrBlank()) {
            Text(
                text = "Drive folder: WADriveSync/$driveFolderName",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }

    // 2. Mute Advisory Notice card (Android Notification Channels instead of WhatsApp Mute)
    AppInnerCard(
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        verticalSpacing = 6.dp
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.NotificationsOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Need Quiet Mode Without Missing Messages?",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Don't mute inside WhatsApp (muted chats stop posting notifications). Silence WhatsApp banners/sounds in Android Settings instead.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        FilledTonalButton(
            onClick = {
                runCatching {
                    editorContext.startActivity(PermissionHelper.buildWhatsAppNotificationSettingsIntent(editorContext))
                }
            },
            shape = AppDesignTokens.ButtonShape,
            contentPadding = AppDesignTokens.CompactButtonContentPadding,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = AppDesignTokens.CompactButtonHeight)
        ) {
            Text("Silence in Android Notification Settings", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }

    // 3. @Mention Alerts card
    AppInnerCard(
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        verticalSpacing = 6.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.NotificationsActive,
                contentDescription = null,
                tint = if (mentionAlertEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "@Mention Priority Alerts",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Trigger an instant local WADriveSync alert when someone @mentions you in this chat",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = mentionAlertEnabled,
                onCheckedChange = onToggleMentionAlert
            )
        }
    }

    // 4. Content Filters card (Presets + Chips + Blocked Keywords + Blocked Senders + Retroactive Cleanup)
    AppInnerCard(
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        verticalSpacing = 8.dp
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.FilterList,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Content Filters",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "1-tap presets or fine-tune media types, keywords & senders (documents always stay)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (filters.hasActiveFilters) {
                TextButton(
                    onClick = {
                        keywordsText = ""
                        blockedSendersText = ""
                        onFiltersChange(GroupFilterConfig.NONE)
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                    modifier = Modifier.defaultMinSize(minHeight = 28.dp)
                ) {
                    Text("Clear", style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        // 1-tap Presets
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            GroupFilterPreset.entries.forEach { preset ->
                CompactToggleChip(
                    label = preset.label,
                    selected = activePreset == preset,
                    onClick = { onFiltersChange(filters.applyPreset(preset)) }
                )
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            CompactToggleChip(
                label = "Block Stickers",
                selected = filters.excludeStickers,
                onClick = { onFiltersChange(filters.copy(excludeStickers = !filters.excludeStickers)) }
            )
            CompactToggleChip(
                label = "Block Videos",
                selected = filters.excludeVideos,
                onClick = { onFiltersChange(filters.copy(excludeVideos = !filters.excludeVideos)) }
            )
            CompactToggleChip(
                label = "Block Audio",
                selected = filters.excludeAudio,
                onClick = { onFiltersChange(filters.copy(excludeAudio = !filters.excludeAudio)) }
            )
            CompactToggleChip(
                label = "Block Images",
                selected = filters.excludeImages,
                onClick = { onFiltersChange(filters.copy(excludeImages = !filters.excludeImages)) }
            )
            CompactToggleChip(
                label = "Docs & Links Only",
                selected = filters.onlyDocsAndLinks,
                onClick = { onFiltersChange(filters.copy(onlyDocsAndLinks = !filters.onlyDocsAndLinks)) }
            )
            CompactToggleChip(
                label = "Mentions Only",
                selected = filters.onlyMentionAlerts,
                onClick = { onFiltersChange(filters.copy(onlyMentionAlerts = !filters.onlyMentionAlerts)) }
            )
        }

        TextField(
            value = keywordsText,
            onValueChange = { raw ->
                keywordsText = raw
                onFiltersChange(filters.copy(blockedKeywords = GroupFilterConfig.parseKeywordsInput(raw)))
            },
            label = { Text("Blocked keywords (comma-separated)") },
            placeholder = { Text("e.g. spam, off-topic, meme") },
            singleLine = true,
            shape = AppDesignTokens.InnerCardShape,
            colors = AppDesignTokens.flatTextFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )

        TextField(
            value = blockedSendersText,
            onValueChange = { raw ->
                blockedSendersText = raw
                onFiltersChange(filters.copy(blockedSenders = GroupFilterConfig.parseSendersInput(raw)))
            },
            label = { Text("Blocked senders (comma-separated)") },
            placeholder = { Text("e.g. Bot, Announcements") },
            singleLine = true,
            shape = AppDesignTokens.InnerCardShape,
            colors = AppDesignTokens.flatTextFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )

        if (showRetroactiveCleanup) {
            FilledTonalButton(
                onClick = onRunRetroactiveCleanup,
                enabled = !isRunningCleanup && filters.hasActiveFilters,
                shape = AppDesignTokens.ButtonShape,
                contentPadding = AppDesignTokens.CompactButtonContentPadding,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = AppDesignTokens.CompactButtonHeight)
            ) {
                if (isRunningCleanup) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Cleaning Archive...")
                } else {
                    Icon(Icons.Default.CleaningServices, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Run Retroactive Cleanup Now", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }

    // 3. Per-Group Accent Color swatches
    AppInnerCard(
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        verticalSpacing = 8.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Group Accent Color",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = when {
                        customAccentHex != null -> "Custom color ($customAccentHex) for app avatar & HTML chat"
                        autoAvatarPreviewHex != null -> "Auto distinct color ($autoAvatarPreviewHex) assigned to avoid collisions"
                        else -> "Using app default distinct avatar color"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (customAccentHex != null) {
                TextButton(
                    onClick = { onAccentHexChange(null) },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                    modifier = Modifier.defaultMinSize(minHeight = 28.dp)
                ) {
                    Text("Default", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val isDefaultSelected = customAccentHex == null
            val autoArgb = AppearanceConfig.parseCustomAccentArgb(autoAvatarPreviewHex)
            val autoBgColor = if (autoArgb != null) Color(autoArgb) else MaterialTheme.colorScheme.surfaceVariant
            val autoCheckTint = if (autoArgb != null) {
                if (autoBgColor.luminance() > 0.58f) Color(0xFF0F172A) else Color.White
            } else {
                MaterialTheme.colorScheme.primary
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(autoBgColor, CircleShape)
                    .clickable { onAccentHexChange(null) }
            ) {
                if (isDefaultSelected) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = "Auto distinct color",
                        tint = autoCheckTint,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
            AppearanceConfig.CUSTOM_ACCENT_SWATCHES.forEach { swatchHex ->
                val argb = AppearanceConfig.parseCustomAccentArgb(swatchHex) ?: return@forEach
                val selected = customAccentHex.equals(swatchHex, ignoreCase = true)
                val color = Color(argb)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(color, CircleShape)
                        .clickable { onAccentHexChange(swatchHex) }
                ) {
                    if (selected) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = "Selected $swatchHex",
                            tint = if (color.luminance() > 0.58f) Color(0xFF0F172A) else Color.White,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }
    }
}

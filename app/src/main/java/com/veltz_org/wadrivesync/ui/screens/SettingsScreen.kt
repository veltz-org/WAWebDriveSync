package com.veltz_org.wadrivesync.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veltz_org.wadrivesync.BuildConfig
import com.veltz_org.wadrivesync.data.html.HtmlGenerator
import com.veltz_org.wadrivesync.data.html.HtmlStorageWriter
import com.veltz_org.wadrivesync.data.html.HtmlThemeColors
import com.veltz_org.wadrivesync.data.model.AppAccentPreset
import com.veltz_org.wadrivesync.data.model.AppBubbleStyle
import com.veltz_org.wadrivesync.data.model.AppDateFormat
import com.veltz_org.wadrivesync.data.model.AppDensity
import com.veltz_org.wadrivesync.data.model.AppFontScale
import com.veltz_org.wadrivesync.data.model.AppThemeMode
import com.veltz_org.wadrivesync.data.model.AppTimeFormat
import com.veltz_org.wadrivesync.data.model.AppearanceConfig
import com.veltz_org.wadrivesync.data.model.AppearanceContrastGuard
import com.veltz_org.wadrivesync.data.model.ColorTargetRole
import com.veltz_org.wadrivesync.data.model.DriveSyncMode
import com.veltz_org.wadrivesync.data.model.SyncProgressState
import com.veltz_org.wadrivesync.data.model.SyncRunSummary
import com.veltz_org.wadrivesync.data.model.TrackedGroupSummary
import kotlinx.coroutines.delay
import com.veltz_org.wadrivesync.data.model.TrackedGroupSyncStatus
import com.veltz_org.wadrivesync.sync.DriveLinkerScript
import com.veltz_org.wadrivesync.ui.ScriptVerificationUiStatus
import com.veltz_org.wadrivesync.ui.SetupWizardUiState
import com.veltz_org.wadrivesync.ui.components.AppActionBannerCard
import com.veltz_org.wadrivesync.ui.components.AppBannerTone
import com.veltz_org.wadrivesync.ui.components.AppConfirmDialog
import com.veltz_org.wadrivesync.ui.components.AppDesignTokens
import com.veltz_org.wadrivesync.ui.components.AppFeedbackBanner
import com.veltz_org.wadrivesync.ui.components.AppGroupedNavigationRow
import com.veltz_org.wadrivesync.ui.components.AppIconBadge
import com.veltz_org.wadrivesync.ui.components.AppInnerCard
import com.veltz_org.wadrivesync.ui.components.AppSectionCard
import com.veltz_org.wadrivesync.ui.components.AppSectionHeader
import com.veltz_org.wadrivesync.ui.components.AppSegmentedTabRow
import com.veltz_org.wadrivesync.ui.components.AppSelectableOptionRow
import com.veltz_org.wadrivesync.ui.components.AppStatusBadgeRow
import com.veltz_org.wadrivesync.ui.components.AppStatusPill
import com.veltz_org.wadrivesync.ui.components.AppTopBar
import com.veltz_org.wadrivesync.ui.components.AppsScriptSetupSection
import com.veltz_org.wadrivesync.ui.components.InteractiveColorWheelPicker
import com.veltz_org.wadrivesync.ui.components.RestrictedSettingsQuickActionsCard
import com.veltz_org.wadrivesync.updater.AppUpdater
import com.veltz_org.wadrivesync.updater.UpdateInfo
import com.veltz_org.wadrivesync.updater.UpdateStatus
import com.veltz_org.wadrivesync.util.AppPermissionState
import com.veltz_org.wadrivesync.util.PermissionHelper
import com.veltz_org.wadrivesync.util.PermissionType

private enum class SettingsSubMenu(val title: String) {
    APPEARANCE("Appearance"),
    DRIVE_AND_SYNC("Drive & Sync"),
    APPS_SCRIPT("Web Viewer (Apps Script)"),
    PERMISSIONS_AND_BATTERY("WhatsApp Web & Battery"),
    BACKUP_AND_LOGS("Backups & Logs"),
    APP_UPDATES("About & Updates")
}

internal enum class GroupSyncFilterMode(val label: String) {
    ALL("All"),
    SYNC_ON("Sync"),
    SYNC_OFF("Don't Sync")
}

internal const val GROUP_SYNC_SEARCH_MIN_GROUPS = 4

internal fun filterGroupsForSyncManager(
    groups: List<TrackedGroupSummary>,
    rawQuery: String,
    filterMode: GroupSyncFilterMode
): List<TrackedGroupSummary> {
    val q = rawQuery.trim()
    return groups.filter { g ->
        val matchesPolicy = when (filterMode) {
            GroupSyncFilterMode.ALL -> true
            GroupSyncFilterMode.SYNC_ON -> g.syncEnabled
            GroupSyncFilterMode.SYNC_OFF -> !g.syncEnabled
        }
        if (!matchesPolicy) return@filter false
        if (q.isEmpty()) true
        else g.displayName.contains(q, ignoreCase = true) || g.whatsappTitle.contains(q, ignoreCase = true)
    }
}

private enum class DriveSyncSubTab(val label: String) {
    OVERVIEW("Overview & Policy"),
    GROUPS("Sync Specific Groups")
}

private enum class CustomizationTab(val label: String) {
    THEME("Themes"),
    STUDIO("Color Studio"),
    LAYOUT("Layout & Archive")
}

private enum class ThemeVisualOption(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark"),
    AMOLED("AMOLED")
}

internal fun shouldShowSetupWizardInSettings(isSetupCompleted: Boolean): Boolean = !isSetupCompleted

internal fun settingsRootSectionOrder(): List<String> = listOf(
    "BACKUP & VIEWER",
    "CAPTURE & DATA",
    "APPEARANCE",
    "APPLICATION"
)

internal fun formatVersionWithStableLabel(versionName: String): String {
    val clean = versionName.trim().removePrefix("v").removePrefix("V").trim()
    if (clean.isBlank()) return "v${BuildConfig.VERSION_NAME}"
    return "v$clean"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    permissions: List<AppPermissionState>,
    outputDirectoryPath: String,
    storageAccessGranted: Boolean,
    selectedFolderName: String?,
    driveLinkerConnected: Boolean,
    lastFolderSyncTime: Long,
    isSyncingFolder: Boolean,
    syncProgress: SyncProgressState = SyncProgressState(),
    syncCooldownUntilMs: Long = 0L,
    lastSyncSummary: SyncRunSummary? = null,
    isXiaomiDevice: Boolean = false,
    currentVersionName: String,
    updateStatus: UpdateStatus,
    githubToken: String,
    webAppUrl: String = DriveLinkerScript.DEFAULT_WEB_APP_URL,
    appsScriptUpdateAvailable: Boolean = false,
    appsScriptStatusLabel: String = if (webAppUrl.isNotBlank()) "Up to date" else "Not connected",
    onMarkAppsScriptUpdateDone: () -> Unit = {},
    isListenerConnected: Boolean,
    isAccessibilityConnected: Boolean,
    isWhatsAppWebLinked: Boolean = false,
    whatsAppWebStatusLabel: String = "Not linked",
    onOpenWhatsAppWeb: () -> Unit = {},
    onScanWhatsAppWebNow: () -> Unit = {},
    onReloadWhatsAppWeb: () -> Unit = {},
    onLogoutWhatsAppWeb: () -> Unit = {},
    driveSyncMode: DriveSyncMode = DriveSyncMode.WHEN_CHARGING,
    isCharging: Boolean = false,
    queuedSyncCount: Int = 0,
    trackedGroupsCount: Int,
    diagnosticEvents: List<String>,
    lastSeenWhatsAppTitle: String?,
    onSaveGithubToken: (String) -> Unit,
    onSaveWebAppUrl: (String) -> Unit = {},
    onVerifyWebAppUrl: (String) -> Unit = {},
    onSelectDriveSyncMode: (DriveSyncMode) -> Unit = {},
    onPermissionClick: (AppPermissionState) -> Unit,
    onOpenMiuiAutostart: () -> Unit = {},
    onOpenMiuiBatterySaver: () -> Unit = {},
    onClearDiagnostics: () -> Unit = {},
    onShareDiagnostics: () -> Unit = {},
    onPickFolder: () -> Unit,
    onSyncNow: () -> Unit,
    onSyncAllNow: () -> Unit = onSyncNow,
    onSyncSelectedGroups: (Set<String>) -> Unit = {},
    onSetGroupSyncEnabled: (String, Boolean) -> Boolean = { _, _ -> false },
    onSetAllGroupsSyncEnabled: (Boolean) -> Unit = {},
    onSetGroupAlwaysAutoSyncImmediate: (String, Boolean) -> Boolean = { _, _ -> false },
    onCheckForUpdates: () -> Unit,
    onInstallUpdate: (UpdateInfo) -> Unit,
    wizardState: SetupWizardUiState = SetupWizardUiState(),
    isSetupCompleted: Boolean = false,
    onRunSetupWizard: () -> Unit = {},
    trackedGroups: List<TrackedGroupSummary> = emptyList(),
    onExportFullBackup: () -> Unit = {},
    onExportSelectedGroups: (Set<String>) -> Unit = {},
    onImportFullBackup: () -> Unit = {},
    appThemeMode: AppThemeMode = AppThemeMode.SYSTEM,
    appAccentPreset: AppAccentPreset = AppAccentPreset.DEFAULT,
    pureBlackOled: Boolean = false,
    syncThemeToDrive: Boolean = true,
    appearanceConfig: AppearanceConfig = AppearanceConfig(
        themeMode = appThemeMode,
        accentPreset = appAccentPreset,
        pureBlackOled = pureBlackOled,
        syncThemeToDrive = syncThemeToDrive
    ),
    onSelectThemeMode: (AppThemeMode) -> Unit = {},
    onSelectAccentPreset: (AppAccentPreset) -> Unit = {},
    onTogglePureBlackOled: (Boolean) -> Unit = {},
    onSelectThemeAndOled: (AppThemeMode, Boolean) -> Unit = { mode, oled ->
        onSelectThemeMode(mode)
        onTogglePureBlackOled(oled)
    },
    onSelectCustomAccentHex: (String?) -> Unit = {},
    onSelectColorThemePreset: (String) -> Unit = { hex -> onSelectCustomAccentHex(hex) },
    onSetCustomColorForRole: (ColorTargetRole, String?) -> Unit = { role, hex ->
        if (role == ColorTargetRole.ACCENT) onSelectCustomAccentHex(hex)
    },
    onClearAllCustomColors: () -> Unit = { onSelectCustomAccentHex(null) },
    onSelectDensity: (AppDensity) -> Unit = {},
    onSelectFontScale: (AppFontScale) -> Unit = {},
    onToggleUseSystemFont: (Boolean) -> Unit = {},
    onSelectBubbleStyle: (AppBubbleStyle) -> Unit = {},
    onSelectTimeFormat: (AppTimeFormat) -> Unit = {},
    onSelectDateFormat: (AppDateFormat) -> Unit = {},
    onToggleShowMediaPreviews: (Boolean) -> Unit = {},
    onToggleShowLinkPreviews: (Boolean) -> Unit = {},
    onUpdateCustomArchiveTitle: (String) -> Unit = {},
    onResetAppearanceToDefaults: () -> Unit = {},
    onToggleSyncThemeToDrive: (Boolean) -> Unit = {},
    onApplyThemeToDriveNow: () -> Unit = {},
    onExitAppearance: (String) -> Unit = {},
    onSetGroupCustomAccentHex: (String, String?) -> Boolean = { _, _ -> false },
    onBack: () -> Unit
) {
    var activeSubMenu by rememberSaveable { mutableStateOf<SettingsSubMenu?>(null) }
    var showTopBarUpdateDialog by remember { mutableStateOf(false) }
    val settingsContext = LocalContext.current

    if (updateStatus is UpdateStatus.Available && showTopBarUpdateDialog) {
        val info = updateStatus.updateInfo
        AppConfirmDialog(
            onDismissRequest = { showTopBarUpdateDialog = false },
            title = "Update Available (${formatVersionWithStableLabel(info.latestVersionName)})",
            icon = Icons.Default.SystemUpdate,
            confirmButton = {
                Button(
                    onClick = {
                        showTopBarUpdateDialog = false
                        onInstallUpdate(info)
                    },
                    shape = AppDesignTokens.ButtonShape
                ) {
                    Text("Install v${info.latestVersionName}")
                }
            },
            dismissButton = {
                TextButton(onClick = { showTopBarUpdateDialog = false }) {
                    Text("Later")
                }
            }
        ) {
            Text(
                "WADriveSync ${formatVersionWithStableLabel(info.latestVersionName)} (build ${info.latestBuildNumber}) is available on GitHub Releases. " +
                    "Tap Install v${info.latestVersionName} to download and update in-place."
            )
        }
    }

    BackHandler(enabled = activeSubMenu != null) {
        activeSubMenu = null
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = activeSubMenu?.title ?: "Settings",
                subtitle = if (activeSubMenu == null) {
                    "${formatVersionWithStableLabel(currentVersionName)} · ${trackedGroups.size} tracked"
                } else {
                    "Settings"
                },
                onBack = {
                    if (activeSubMenu != null) {
                        activeSubMenu = null
                    } else {
                        onBack()
                    }
                },
                actions = {
                    when (updateStatus) {
                        is UpdateStatus.Available -> {
                            IconButton(onClick = { showTopBarUpdateDialog = true }) {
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
                                onClick = { activeSubMenu = SettingsSubMenu.APP_UPDATES },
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
                            val (_, okText) = AppDesignTokens.successColors()
                            IconButton(
                                onClick = {
                                    AppUpdater.launchPackageInstaller(
                                        settingsContext,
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
                                        tint = okText
                                    )
                                }
                            }
                        }
                        else -> Unit
                    }
                }
            )
        }
    ) { innerPadding ->
        AnimatedContent(
            targetState = activeSubMenu,
            transitionSpec = {
                if (targetState == null) {
                    (fadeIn(tween(180)) + slideInHorizontally(tween(210)) { -it / 5 })
                        .togetherWith(fadeOut(tween(140)) + slideOutHorizontally(tween(180)) { it / 5 })
                } else {
                    (fadeIn(tween(180)) + slideInHorizontally(tween(210)) { it / 5 })
                        .togetherWith(fadeOut(tween(140)) + slideOutHorizontally(tween(180)) { -it / 5 })
                }
            },
            label = "settings_submenu_transition"
        ) { targetSubMenu ->
        when (targetSubMenu) {
            null -> SettingsRootMenu(
                innerPadding = innerPadding,
                permissions = permissions,
                selectedFolderName = selectedFolderName,
                isListenerConnected = isListenerConnected,
                driveSyncMode = driveSyncMode,
                queuedSyncCount = queuedSyncCount,
                trackedGroups = trackedGroups,
                updateStatus = updateStatus,
                webAppUrl = webAppUrl,
                appsScriptUpdateAvailable = appsScriptUpdateAvailable,
                appsScriptStatusLabel = appsScriptStatusLabel,
                wizardState = wizardState,
                onSaveWebAppUrl = onSaveWebAppUrl,
                onVerifyWebAppUrl = onVerifyWebAppUrl,
                onSyncRuntimeNow = onSyncNow,
                onMarkAppsScriptUpdateDone = onMarkAppsScriptUpdateDone,
                diagnosticEventsCount = diagnosticEvents.size,
                isSetupCompleted = isSetupCompleted,
                appearanceConfig = appearanceConfig,
                onRunSetupWizard = onRunSetupWizard,
                onSelectSubMenu = { activeSubMenu = it }
            )

            SettingsSubMenu.APPEARANCE -> CustomizationsSubMenu(
                innerPadding = innerPadding,
                config = appearanceConfig,
                hasDriveFolder = !selectedFolderName.isNullOrBlank(),
                isSyncingFolder = isSyncingFolder,
                onSelectThemeMode = onSelectThemeMode,
                onSelectAccentPreset = onSelectAccentPreset,
                onTogglePureBlackOled = onTogglePureBlackOled,
                onSelectThemeAndOled = onSelectThemeAndOled,
                onSelectCustomAccentHex = onSelectCustomAccentHex,
                onSelectColorThemePreset = onSelectColorThemePreset,
                onSetCustomColorForRole = onSetCustomColorForRole,
                onClearAllCustomColors = onClearAllCustomColors,
                onSelectDensity = onSelectDensity,
                onSelectFontScale = onSelectFontScale,
                onToggleUseSystemFont = onToggleUseSystemFont,
                onSelectBubbleStyle = onSelectBubbleStyle,
                onSelectTimeFormat = onSelectTimeFormat,
                onSelectDateFormat = onSelectDateFormat,
                onToggleShowMediaPreviews = onToggleShowMediaPreviews,
                onToggleShowLinkPreviews = onToggleShowLinkPreviews,
                onUpdateCustomArchiveTitle = onUpdateCustomArchiveTitle,
                onResetAppearanceToDefaults = onResetAppearanceToDefaults,
                onToggleSyncThemeToDrive = onToggleSyncThemeToDrive,
                onApplyThemeToDriveNow = onApplyThemeToDriveNow,
                onExitAppearance = onExitAppearance,
                trackedGroups = trackedGroups,
                onSetGroupCustomAccentHex = onSetGroupCustomAccentHex
            )

            SettingsSubMenu.DRIVE_AND_SYNC -> DriveAndSyncSubMenu(
                innerPadding = innerPadding,
                selectedFolderName = selectedFolderName,
                lastFolderSyncTime = lastFolderSyncTime,
                isSyncingFolder = isSyncingFolder,
                syncProgress = syncProgress,
                syncCooldownUntilMs = syncCooldownUntilMs,
                lastSyncSummary = lastSyncSummary,
                driveSyncMode = driveSyncMode,
                isCharging = isCharging,
                queuedSyncCount = queuedSyncCount,
                trackedGroups = trackedGroups,
                onPickFolder = onPickFolder,
                onSyncAllNow = onSyncAllNow,
                onSyncSelectedGroups = onSyncSelectedGroups,
                onSetGroupSyncEnabled = onSetGroupSyncEnabled,
                onSetAllGroupsSyncEnabled = onSetAllGroupsSyncEnabled,
                onSetGroupAlwaysAutoSyncImmediate = onSetGroupAlwaysAutoSyncImmediate,
                onSelectDriveSyncMode = onSelectDriveSyncMode
            )

            SettingsSubMenu.APPS_SCRIPT -> AppsScriptSubMenu(
                innerPadding = innerPadding,
                hasFolder = !selectedFolderName.isNullOrBlank(),
                driveLinkerConnected = driveLinkerConnected,
                webAppUrl = webAppUrl,
                appsScriptUpdateAvailable = appsScriptUpdateAvailable,
                appsScriptStatusLabel = appsScriptStatusLabel,
                wizardState = wizardState,
                onSaveWebAppUrl = onSaveWebAppUrl,
                onVerifyWebAppUrl = onVerifyWebAppUrl,
                onSyncRuntimeNow = onSyncNow,
                onMarkAppsScriptUpdateDone = onMarkAppsScriptUpdateDone
            )

            SettingsSubMenu.PERMISSIONS_AND_BATTERY -> PermissionsAndBatterySubMenu(
                innerPadding = innerPadding,
                permissions = permissions,
                isXiaomiDevice = isXiaomiDevice,
                isWhatsAppWebLinked = isWhatsAppWebLinked,
                whatsAppWebStatusLabel = whatsAppWebStatusLabel,
                onOpenWhatsAppWeb = onOpenWhatsAppWeb,
                onScanWhatsAppWebNow = onScanWhatsAppWebNow,
                onReloadWhatsAppWeb = onReloadWhatsAppWeb,
                onLogoutWhatsAppWeb = onLogoutWhatsAppWeb,
                trackedGroupsCount = trackedGroupsCount,
                isSetupCompleted = isSetupCompleted,
                onRunSetupWizard = onRunSetupWizard,
                onPermissionClick = onPermissionClick,
                onOpenMiuiAutostart = onOpenMiuiAutostart,
                onOpenMiuiBatterySaver = onOpenMiuiBatterySaver
            )

            SettingsSubMenu.BACKUP_AND_LOGS -> BackupAndLogsSubMenu(
                innerPadding = innerPadding,
                outputDirectoryPath = outputDirectoryPath,
                storageAccessGranted = storageAccessGranted,
                trackedGroups = trackedGroups,
                diagnosticEvents = diagnosticEvents,
                lastSeenWhatsAppTitle = lastSeenWhatsAppTitle,
                onExportFullBackup = onExportFullBackup,
                onExportSelectedGroups = onExportSelectedGroups,
                onImportFullBackup = onImportFullBackup,
                onClearDiagnostics = onClearDiagnostics,
                onShareDiagnostics = onShareDiagnostics
            )

            SettingsSubMenu.APP_UPDATES -> AppUpdatesSubMenu(
                innerPadding = innerPadding,
                currentVersionName = currentVersionName,
                updateStatus = updateStatus,
                githubToken = githubToken,
                onSaveGithubToken = onSaveGithubToken,
                onCheckForUpdates = onCheckForUpdates,
                onInstallUpdate = onInstallUpdate
            )
        }
        }
    }
}

@Composable
private fun SettingsRootMenu(
    innerPadding: PaddingValues,
    permissions: List<AppPermissionState>,
    selectedFolderName: String?,
    isListenerConnected: Boolean,
    driveSyncMode: DriveSyncMode,
    queuedSyncCount: Int,
    trackedGroups: List<TrackedGroupSummary>,
    updateStatus: UpdateStatus,
    webAppUrl: String,
    appsScriptUpdateAvailable: Boolean,
    appsScriptStatusLabel: String,
    wizardState: SetupWizardUiState,
    onSaveWebAppUrl: (String) -> Unit,
    onVerifyWebAppUrl: (String) -> Unit,
    onSyncRuntimeNow: () -> Unit,
    onMarkAppsScriptUpdateDone: () -> Unit,
    diagnosticEventsCount: Int,
    isSetupCompleted: Boolean,
    appearanceConfig: AppearanceConfig,
    onRunSetupWizard: () -> Unit,
    onSelectSubMenu: (SettingsSubMenu) -> Unit
) {
    val coreMissing = permissions.count {
        (it.type == PermissionType.NOTIFICATION_ACCESS || it.type == PermissionType.BATTERY_OPTIMIZATION) && !it.isGranted
    }
    val hasFolder = !selectedFolderName.isNullOrBlank()
    val enabledGroupsCount = remember(trackedGroups) { trackedGroups.count { it.syncEnabled } }
    val driveModeLabel = when (driveSyncMode) {
        DriveSyncMode.MANUAL_ONLY -> "Manual Only"
        DriveSyncMode.WHEN_CHARGING,
        DriveSyncMode.SCHEDULED_INTERVAL -> "When Charging"
        DriveSyncMode.LIVE_ALWAYS -> "Live Auto-Sync"
    }
    val driveSubtitle = when {
        !hasFolder -> "Choose backup folder, sync mode & group sync"
        trackedGroups.isNotEmpty() && enabledGroupsCount == 0 -> "$driveModeLabel · All groups set to Don't Sync"
        queuedSyncCount > 0 -> "$driveModeLabel · $enabledGroupsCount/${trackedGroups.size} syncing · $queuedSyncCount pending"
        trackedGroups.isNotEmpty() -> "$driveModeLabel · $enabledGroupsCount/${trackedGroups.size} syncing · $selectedFolderName"
        else -> "$driveModeLabel · $selectedFolderName"
    }
    val permissionsSubtitle = when {
        coreMissing > 0 -> "$coreMissing required permission(s) needed"
        isListenerConnected -> "Capture active · Battery saver on"
        else -> "Notification access & battery rules"
    }
    val backupSubtitle = if (diagnosticEventsCount > 0) {
        "Local archive, backups & $diagnosticEventsCount logs"
    } else {
        "Local archive, backups & event log"
    }
    val updateBadge = when (updateStatus) {
        is UpdateStatus.Available -> formatVersionWithStableLabel(updateStatus.updateInfo.latestVersionName)
        is UpdateStatus.ReadyToInstall -> "Install"
        is UpdateStatus.Downloading -> "${updateStatus.progressPercent}%"
        else -> null
    }
    val updatesSubtitle = when (updateStatus) {
        is UpdateStatus.Available -> "Update ready: ${formatVersionWithStableLabel(updateStatus.updateInfo.latestVersionName)}"
        is UpdateStatus.ReadyToInstall -> "Downloaded — tap to install"
        is UpdateStatus.Downloading -> "Downloading update (${updateStatus.progressPercent}%)"
        else -> "${formatVersionWithStableLabel(BuildConfig.VERSION_NAME)} (build ${BuildConfig.VERSION_CODE})"
    }
    val (okBg, okFg) = AppDesignTokens.successColors()
    val appearanceModeText = when {
        appearanceConfig.themeMode == AppThemeMode.DARK && appearanceConfig.pureBlackOled -> "AMOLED"
        appearanceConfig.themeMode == AppThemeMode.SYSTEM && appearanceConfig.pureBlackOled -> "System (AMOLED)"
        else -> appearanceConfig.themeMode.label
    }
    val matchedCuratedThemeLabel = AppearanceConfig.CURATED_COLOR_THEMES
        .firstOrNull { it.accentHex.equals(appearanceConfig.resolvedCustomAccentHex, ignoreCase = true) }
        ?.label
    val accentBadgeLabel = when {
        appearanceConfig.resolvedCustomBackgroundHex != null ||
            appearanceConfig.resolvedCustomCardHex != null ||
            appearanceConfig.resolvedCustomTextHex != null -> "Custom Palette"
        matchedCuratedThemeLabel != null -> matchedCuratedThemeLabel
        appearanceConfig.resolvedCustomAccentHex != null -> "Custom Accent"
        else -> appearanceConfig.accentPreset.label
    }
    val appearanceSubtitle = buildString {
        append(appearanceModeText)
        append(" · ")
        append(accentBadgeLabel)
        append(" · ")
        append(appearanceConfig.density.label)
        if (appearanceConfig.syncThemeToDrive) append(" · Syncs to Drive")
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (shouldShowSetupWizardInSettings(isSetupCompleted)) {
            AppActionBannerCard(
                icon = Icons.Default.PlayArrow,
                title = "Run Quick Setup Wizard",
                subtitle = "Guided Drive folder, permissions & Apps Script setup",
                onClick = onRunSetupWizard
            )
        }

        // Compact single-row overview strip
        val (warnBg, warnFg) = AppDesignTokens.warningColors()
        val healthOk = coreMissing == 0 && isListenerConnected
        val dotColor = when {
            healthOk && hasFolder -> AppDesignTokens.SuccessDot
            coreMissing == 0 -> AppDesignTokens.WarningDot
            else -> MaterialTheme.colorScheme.error
        }
        AppSectionCard(
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
            verticalSpacing = 6.dp
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(dotColor, CircleShape)
                )
                Text(
                    text = if (hasFolder) "Drive: $selectedFolderName" else "Drive Folder Not Linked",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                AppStatusPill(
                    text = driveModeLabel,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                AppStatusPill(
                    text = if (isListenerConnected) "Capture On" else "Capture Paused",
                    containerColor = if (isListenerConnected) okBg else warnBg,
                    contentColor = if (isListenerConnected) okFg else warnFg
                )
                if (trackedGroups.isNotEmpty()) {
                    AppStatusPill(
                        text = "$enabledGroupsCount/${trackedGroups.size} syncing",
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                if (webAppUrl.isNotBlank()) {
                    AppStatusPill(
                        text = "Viewer Linked",
                        containerColor = okBg,
                        contentColor = okFg
                    )
                }
            }
        }

        // Group 1: Backup & Archive (single borderless surface card with clean dividers)
        AppSectionCard(
            contentPadding = PaddingValues(vertical = 3.dp),
            verticalSpacing = 0.dp
        ) {
            AppGroupedNavigationRow(
                icon = if (hasFolder) Icons.Default.CloudDone else Icons.Default.CloudSync,
                title = SettingsSubMenu.DRIVE_AND_SYNC.title,
                subtitle = driveSubtitle,
                badgeText = when {
                    !hasFolder -> "Setup"
                    trackedGroups.isNotEmpty() -> "$enabledGroupsCount/${trackedGroups.size}"
                    else -> null
                },
                badgeContainerColor = if (!hasFolder) {
                    MaterialTheme.colorScheme.errorContainer
                } else if (enabledGroupsCount > 0) {
                    okBg
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
                badgeContentColor = if (!hasFolder) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else if (enabledGroupsCount > 0) {
                    okFg
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                iconContainerColor = if (hasFolder) okBg else MaterialTheme.colorScheme.primaryContainer,
                iconContentColor = if (hasFolder) okFg else MaterialTheme.colorScheme.onPrimaryContainer,
                onClick = { onSelectSubMenu(SettingsSubMenu.DRIVE_AND_SYNC) }
            )
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f),
                modifier = Modifier.padding(start = 56.dp, end = 12.dp)
            )
            AppGroupedNavigationRow(
                icon = Icons.Default.Link,
                title = SettingsSubMenu.APPS_SCRIPT.title,
                subtitle = if (webAppUrl.isNotBlank()) {
                    "Auto-updating via Drive · Open or copy viewer link"
                } else {
                    "Optional browser viewer for PC & phone"
                },
                badgeText = if (webAppUrl.isNotBlank()) "Auto" else "Setup",
                badgeContainerColor = if (webAppUrl.isNotBlank()) okBg else MaterialTheme.colorScheme.secondaryContainer,
                badgeContentColor = if (webAppUrl.isNotBlank()) okFg else MaterialTheme.colorScheme.onSecondaryContainer,
                iconContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                iconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                onClick = { onSelectSubMenu(SettingsSubMenu.APPS_SCRIPT) }
            )
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f),
                modifier = Modifier.padding(start = 56.dp, end = 12.dp)
            )
            AppGroupedNavigationRow(
                icon = Icons.Default.Storage,
                title = SettingsSubMenu.BACKUP_AND_LOGS.title,
                subtitle = backupSubtitle,
                iconContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
                iconContentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                onClick = { onSelectSubMenu(SettingsSubMenu.BACKUP_AND_LOGS) }
            )
        }

        // Group 2: Device, Customizations & About (fits comfortably on one screen without scrolling)
        AppSectionCard(
            contentPadding = PaddingValues(vertical = 3.dp),
            verticalSpacing = 0.dp
        ) {
            AppGroupedNavigationRow(
                icon = Icons.Default.NotificationsActive,
                title = SettingsSubMenu.PERMISSIONS_AND_BATTERY.title,
                subtitle = permissionsSubtitle,
                badgeText = if (coreMissing > 0) "Action" else "OK",
                badgeContainerColor = if (coreMissing > 0) MaterialTheme.colorScheme.errorContainer else okBg,
                badgeContentColor = if (coreMissing > 0) MaterialTheme.colorScheme.onErrorContainer else okFg,
                iconContainerColor = if (coreMissing > 0) warnBg else okBg,
                iconContentColor = if (coreMissing > 0) warnFg else okFg,
                onClick = { onSelectSubMenu(SettingsSubMenu.PERMISSIONS_AND_BATTERY) }
            )
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f),
                modifier = Modifier.padding(start = 56.dp, end = 12.dp)
            )
            AppGroupedNavigationRow(
                icon = Icons.Default.Palette,
                title = SettingsSubMenu.APPEARANCE.title,
                subtitle = appearanceSubtitle,
                badgeText = accentBadgeLabel,
                badgeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                badgeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                onClick = { onSelectSubMenu(SettingsSubMenu.APPEARANCE) }
            )
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f),
                modifier = Modifier.padding(start = 56.dp, end = 12.dp)
            )
            AppGroupedNavigationRow(
                icon = Icons.Default.SystemUpdate,
                title = SettingsSubMenu.APP_UPDATES.title,
                subtitle = updatesSubtitle,
                badgeText = updateBadge,
                badgeContainerColor = if (updateStatus is UpdateStatus.ReadyToInstall) okBg else MaterialTheme.colorScheme.primaryContainer,
                badgeContentColor = if (updateStatus is UpdateStatus.ReadyToInstall) okFg else MaterialTheme.colorScheme.onPrimaryContainer,
                onClick = { onSelectSubMenu(SettingsSubMenu.APP_UPDATES) }
            )
        }

        Text(
            text = "WADriveSync ${formatVersionWithStableLabel(BuildConfig.VERSION_NAME)} · Apache 2.0 License · Made with AI",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp, bottom = 4.dp)
        )
    }
}

@Composable
private fun CustomizationLivePreviewCard(
    config: AppearanceConfig,
    onReset: () -> Unit
) {
    val isCompact = config.density == AppDensity.COMPACT
    val bubbleShape = AppDesignTokens.innerCardShape()
    val bubblePadH = if (isCompact) 9.dp else 12.dp
    val bubblePadV = if (isCompact) 5.dp else 8.dp
    val sampleTime = if (config.timeFormat == AppTimeFormat.HOUR_12) "2:30 PM" else "14:30"
    val sampleDate = if (config.dateFormat == AppDateFormat.MDY) "11/30/26" else "30.11.26"

    AppSectionCard(
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        verticalSpacing = if (isCompact) 6.dp else 8.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = config.effectiveArchiveTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Live Preview · $sampleDate · ${config.density.label} · ${config.bubbleStyle.label}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (config.hasCustomChanges) {
                TextButton(
                    onClick = onReset,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.RestartAlt,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Reset", style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        // Live contrast viewport showing custom Background + Boxes/Cards + Text + Accent together
        Surface(
            shape = AppDesignTokens.innerCardShape(),
            color = MaterialTheme.colorScheme.background,
            border = AppDesignTokens.optionalCardBorder(),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(if (isCompact) 6.dp else 8.dp)
            ) {
                // Sample incoming message bubble
                Surface(
                    shape = bubbleShape,
                    color = AppDesignTokens.innerCardContainerColor(),
                    border = AppDesignTokens.optionalCardBorder(),
                    modifier = Modifier.fillMaxWidth(0.90f)
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = bubblePadH, vertical = bubblePadV),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Study Group",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = sampleTime,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = "Notes and slides are uploaded for tomorrow.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (config.showMediaPreviews) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier
                                        .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Image,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Text(
                                        text = "Thumbnail preview",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            } else {
                                Text(
                                    text = "Photo link only",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            if (config.showLinkPreviews) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier
                                        .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Link,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Text(
                                        text = "Rich card",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                }
                            }
                        }
                    }
                }

                // Sample outgoing message bubble
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Surface(
                        shape = bubbleShape,
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.78f),
                        border = null,
                        modifier = Modifier.fillMaxWidth(0.74f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = bubblePadH, vertical = bubblePadV),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Got it, thanks!",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = sampleTime,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MihonThemePreviewCard(
    label: String,
    palette: HtmlThemeColors,
    isDarkVisual: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    fun parseHexColor(hex: String, fallback: Color): Color {
        val argb = AppearanceConfig.parseCustomAccentArgb(hex) ?: return fallback
        return Color(argb)
    }
    val bgColor = parseHexColor(if (isDarkVisual) palette.darkBg else palette.lightBg, MaterialTheme.colorScheme.background)
    val cardColor = parseHexColor(if (isDarkVisual) palette.darkCard else palette.lightCard, MaterialTheme.colorScheme.surface)
    val selfBubbleColor = parseHexColor(if (isDarkVisual) palette.darkSelfCard else palette.lightSelfCard, MaterialTheme.colorScheme.primaryContainer)
    val accentColor = parseHexColor(if (isDarkVisual) palette.darkAccent else palette.lightAccent, MaterialTheme.colorScheme.primary)
    val borderColor = parseHexColor(if (isDarkVisual) palette.darkBorder else palette.lightBorder, MaterialTheme.colorScheme.outline)
    val textBarColor = parseHexColor(if (isDarkVisual) palette.darkText else palette.lightText, MaterialTheme.colorScheme.onSurface)
    val mutedBarColor = parseHexColor(if (isDarkVisual) palette.darkMuted else palette.lightMuted, MaterialTheme.colorScheme.onSurfaceVariant)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .width(96.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp)
    ) {
        Box(
            modifier = Modifier
                .width(92.dp)
                .height(132.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(bgColor)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(7.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Mini top bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Box(
                        modifier = Modifier
                            .width(42.dp)
                            .height(6.dp)
                            .clip(AppDesignTokens.PillShape)
                            .background(textBarColor.copy(alpha = 0.82f))
                    )
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .background(accentColor, CircleShape)
                    )
                }

                // Mini chat area (incoming + outgoing bubble)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth(0.84f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(cardColor)
                            .padding(horizontal = 6.dp, vertical = 5.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(24.dp)
                                .height(4.dp)
                                .clip(AppDesignTokens.PillShape)
                                .background(accentColor)
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(AppDesignTokens.PillShape)
                                .background(textBarColor.copy(alpha = 0.65f))
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.68f)
                                .height(4.dp)
                                .clip(AppDesignTokens.PillShape)
                                .background(mutedBarColor.copy(alpha = 0.55f))
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth(0.76f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(selfBubbleColor)
                                .padding(horizontal = 6.dp, vertical = 5.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(AppDesignTokens.PillShape)
                                    .background(textBarColor.copy(alpha = 0.72f))
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.55f)
                                    .height(4.dp)
                                    .clip(AppDesignTokens.PillShape)
                                    .background(accentColor.copy(alpha = 0.85f))
                            )
                        }
                    }
                }

                // Mini bottom pill bar + accent button
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(cardColor)
                        .padding(horizontal = 5.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Box(
                        modifier = Modifier
                            .width(26.dp)
                            .height(5.dp)
                            .clip(AppDesignTokens.PillShape)
                            .background(mutedBarColor.copy(alpha = 0.45f))
                    )
                    Box(
                        modifier = Modifier
                            .width(24.dp)
                            .height(9.dp)
                            .clip(AppDesignTokens.PillShape)
                            .background(accentColor)
                    )
                }
            }

            if (isSelected) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .size(20.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = "Selected $label",
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }

        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomizationsSubMenu(
    innerPadding: PaddingValues,
    config: AppearanceConfig,
    hasDriveFolder: Boolean,
    isSyncingFolder: Boolean,
    onSelectThemeMode: (AppThemeMode) -> Unit,
    onSelectAccentPreset: (AppAccentPreset) -> Unit,
    onTogglePureBlackOled: (Boolean) -> Unit,
    onSelectThemeAndOled: (AppThemeMode, Boolean) -> Unit,
    onSelectCustomAccentHex: (String?) -> Unit,
    onSelectColorThemePreset: (String) -> Unit,
    onSetCustomColorForRole: (ColorTargetRole, String?) -> Unit,
    onClearAllCustomColors: () -> Unit,
    onSelectDensity: (AppDensity) -> Unit,
    onSelectFontScale: (AppFontScale) -> Unit,
    onToggleUseSystemFont: (Boolean) -> Unit,
    onSelectBubbleStyle: (AppBubbleStyle) -> Unit,
    onSelectTimeFormat: (AppTimeFormat) -> Unit,
    onSelectDateFormat: (AppDateFormat) -> Unit,
    onToggleShowMediaPreviews: (Boolean) -> Unit,
    onToggleShowLinkPreviews: (Boolean) -> Unit,
    onUpdateCustomArchiveTitle: (String) -> Unit,
    onResetAppearanceToDefaults: () -> Unit,
    onToggleSyncThemeToDrive: (Boolean) -> Unit,
    onApplyThemeToDriveNow: () -> Unit,
    onExitAppearance: (String) -> Unit,
    trackedGroups: List<TrackedGroupSummary> = emptyList(),
    onSetGroupCustomAccentHex: (String, String?) -> Boolean = { _, _ -> false }
) {
    val context = LocalContext.current
    // Capture the opening Drive customization state once so option taps never trigger syncs and exit
    // only syncs once if the final Drive state changed (or stays at zero syncs when toggle is OFF).
    var sessionBaselineDriveSig by remember {
        mutableStateOf(config.toDriveSignature())
    }
    val latestOnExitAppearance by rememberUpdatedState(onExitAppearance)
    DisposableEffect(Unit) {
        onDispose {
            latestOnExitAppearance(sessionBaselineDriveSig)
        }
    }

    var appearanceTargetIdx by rememberSaveable { mutableIntStateOf(0) }
    var archiveTitleInput by remember(config.customArchiveTitle) {
        mutableStateOf(config.customArchiveTitle)
    }

    val isDarkVisual = AppDesignTokens.isDarkTheme()
    val currentVisualOption = when {
        config.themeMode == AppThemeMode.LIGHT -> ThemeVisualOption.LIGHT
        config.themeMode == AppThemeMode.DARK && config.pureBlackOled -> ThemeVisualOption.AMOLED
        config.themeMode == AppThemeMode.DARK -> ThemeVisualOption.DARK
        else -> ThemeVisualOption.SYSTEM
    }
    val sampleTime = if (config.timeFormat == AppTimeFormat.HOUR_12) "2:30 PM" else "14:30"
    val bubbleCorner = if (config.bubbleStyle == AppBubbleStyle.MINIMAL) 8.dp else 16.dp

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Clean 2-way target switch: App vs Web Viewer (Apps Script)
        item(key = "appearance_target_switch") {
            AppSegmentedTabRow(
                labels = listOf("App", "Web Viewer"),
                selectedIndex = appearanceTargetIdx,
                onSelectIndex = { appearanceTargetIdx = it },
                equalWidth = true
            )
        }

        // 2. Compact WhatsApp-style Live Preview (borderless, updates instantly)
        item(key = "live_preview_card") {
            AppSectionCard(
                contentPadding = PaddingValues(14.dp),
                verticalSpacing = 8.dp
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = config.effectiveArchiveTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = {
                            onResetAppearanceToDefaults()
                            Toast.makeText(context, "Reset to default look", Toast.LENGTH_SHORT).show()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 28.dp)
                    ) {
                        Text("Reset", style = MaterialTheme.typography.labelMedium)
                    }
                }

                // Mini WhatsApp-style incoming + outgoing chat bubbles
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.background)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // Incoming bubble (sender on top, time tucked at bottom-right)
                    Surface(
                        shape = RoundedCornerShape(topStart = 4.dp, topEnd = bubbleCorner, bottomEnd = bubbleCorner, bottomStart = bubbleCorner),
                        color = MaterialTheme.colorScheme.surface,
                        border = null,
                        modifier = Modifier.fillMaxWidth(0.84f)
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Study Group",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Uploaded the math PDF for tomorrow!",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = sampleTime,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.align(Alignment.End)
                            )
                        }
                    }

                    // Outgoing bubble (no redundant "You", time tucked at bottom-right)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Surface(
                            shape = RoundedCornerShape(topStart = bubbleCorner, topEnd = 4.dp, bottomEnd = bubbleCorner, bottomStart = bubbleCorner),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            border = null,
                            modifier = Modifier.fillMaxWidth(0.72f)
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "Got it, looks super clean!",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                Text(
                                    text = sampleTime,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
                                    modifier = Modifier.align(Alignment.End)
                                )
                            }
                        }
                    }
                }
            }
        }

        if (appearanceTargetIdx == 0) {
        // APP APPEARANCE — Simple, fast, zero clutter
        item(key = "card_theme_mode") {
            AppSectionCard(verticalSpacing = 10.dp) {
                Text(
                    text = "Theme",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ThemeVisualOption.entries.forEach { option ->
                        val selected = option == currentVisualOption
                        val tileBg = when (option) {
                            ThemeVisualOption.LIGHT -> Color(0xFFF5F5F7)
                            ThemeVisualOption.DARK -> Color(0xFF1C1C1E)
                            ThemeVisualOption.AMOLED -> Color(0xFF000000)
                            ThemeVisualOption.SYSTEM -> if (isDarkVisual) Color(0xFF1A1A1C) else Color(0xFFECEEF2)
                        }
                        val tileFg = when (option) {
                            ThemeVisualOption.LIGHT -> Color(0xFF111827)
                            ThemeVisualOption.DARK, ThemeVisualOption.AMOLED -> Color(0xFFF2F2F7)
                            ThemeVisualOption.SYSTEM -> if (isDarkVisual) Color(0xFFF2F2F7) else Color(0xFF111827)
                        }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else AppDesignTokens.innerCardContainerColor(),
                            border = null,
                            onClick = {
                                when (option) {
                                    ThemeVisualOption.SYSTEM -> onSelectThemeMode(AppThemeMode.SYSTEM)
                                    ThemeVisualOption.LIGHT -> onSelectThemeAndOled(AppThemeMode.LIGHT, false)
                                    ThemeVisualOption.DARK -> onSelectThemeAndOled(AppThemeMode.DARK, false)
                                    ThemeVisualOption.AMOLED -> onSelectThemeAndOled(AppThemeMode.DARK, true)
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp)
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .background(tileBg)
                                ) {
                                    if (selected) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = null,
                                            tint = if (option == ThemeVisualOption.LIGHT) MaterialTheme.colorScheme.primary else tileFg,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .size(10.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.7f))
                                        )
                                    }
                                }
                                Text(
                                    text = option.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = config.themeMode == AppThemeMode.SYSTEM) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "Pure Black OLED in Dark Mode",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = config.pureBlackOled,
                            onCheckedChange = onTogglePureBlackOled
                        )
                    }
                }
            }
        }

        // 3. Pick Your Color (big tactile color circles — 1-tap instant vibe!)
        item(key = "card_pick_color") {
            AppSectionCard(verticalSpacing = 10.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Accent Color",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (config.hasAnyCustomColors) {
                        TextButton(
                            onClick = onClearAllCustomColors,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 28.dp)
                        ) {
                            Text("Default", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Curated built-in presets + vivid swatches as big 36dp circles
                    val quickPresets = listOf(
                        Triple("Blue", Color(0xFF3B82F6), AppAccentPreset.DEFAULT),
                        Triple("WhatsApp", Color(0xFF25D366), AppAccentPreset.WHATSAPP),
                        Triple("Indigo", Color(0xFF6366F1), AppAccentPreset.INDIGO),
                        Triple("Rose", Color(0xFFF43F5E), AppAccentPreset.ROSE),
                        Triple("Amber", Color(0xFFF59E0B), AppAccentPreset.AMBER)
                    )
                    quickPresets.forEach { (name, col, preset) ->
                        val picked = !config.hasAnyCustomColors && config.accentPreset == preset
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(col, CircleShape)
                                .clickable {
                                    onClearAllCustomColors()
                                    onSelectAccentPreset(preset)
                                }
                        ) {
                            if (picked) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = name,
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                    AppearanceConfig.CUSTOM_ACCENT_SWATCHES.take(10).forEach { hex ->
                        val argb = AppearanceConfig.parseCustomAccentArgb(hex) ?: return@forEach
                        val swatchColor = Color(argb)
                        val isPicked = config.resolvedCustomAccentHex.equals(hex, ignoreCase = true)
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(swatchColor, CircleShape)
                                .clickable {
                                    onSelectCustomAccentHex(if (isPicked) null else hex)
                                }
                        ) {
                            if (isPicked) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = hex,
                                    tint = if (swatchColor.luminance() > 0.58f) Color(0xFF0F172A) else Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Chat Style (Text Size, Density, Corners, Clock — all 1-tap!)
        item(key = "card_quick_style") {
            AppSectionCard(verticalSpacing = 12.dp) {
                Text(
                    text = "Chat Style",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("Text Size", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    AppSegmentedTabRow(
                        labels = AppFontScale.entries.map { it.label },
                        selectedIndex = config.fontScale.ordinal,
                        onSelectIndex = { idx -> AppFontScale.entries.getOrNull(idx)?.let(onSelectFontScale) },
                        equalWidth = true
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("Spacing", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    AppSegmentedTabRow(
                        labels = AppDensity.entries.map { it.label },
                        selectedIndex = config.density.ordinal,
                        onSelectIndex = { idx -> AppDensity.entries.getOrNull(idx)?.let(onSelectDensity) },
                        equalWidth = true
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("Bubble Corners", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val flatBubbleStyles = listOf(AppBubbleStyle.ROUNDED, AppBubbleStyle.MINIMAL)
                    val activeFlatIdx = if (config.bubbleStyle == AppBubbleStyle.MINIMAL) 1 else 0
                    AppSegmentedTabRow(
                        labels = listOf("Rounded", "Sharp"),
                        selectedIndex = activeFlatIdx,
                        onSelectIndex = { idx -> flatBubbleStyles.getOrNull(idx)?.let(onSelectBubbleStyle) },
                        equalWidth = true
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("Clock", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    AppSegmentedTabRow(
                        labels = listOf("24h (14:30)", "12h (2:30 PM)"),
                        selectedIndex = config.timeFormat.ordinal,
                        onSelectIndex = { idx -> AppTimeFormat.entries.getOrNull(idx)?.let(onSelectTimeFormat) },
                        equalWidth = true
                    )
                }
            }
        }

        } else {
        // WEB VIEWER (APPS SCRIPT) APPEARANCE
        item(key = "card_sync_and_previews") {
            AppSectionCard(verticalSpacing = 12.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Match App Theme on Web Viewer",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Updates PC & phone viewer automatically on sync",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = config.syncThemeToDrive,
                        onCheckedChange = onToggleSyncThemeToDrive
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Photo Previews in Archive",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = config.showMediaPreviews,
                        onCheckedChange = onToggleShowMediaPreviews
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Rich Link & Map Cards",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = config.showLinkPreviews,
                        onCheckedChange = onToggleShowLinkPreviews
                    )
                }
                TextField(
                    value = archiveTitleInput,
                    onValueChange = { raw ->
                        val capped = raw.take(AppearanceConfig.MAX_ARCHIVE_TITLE_LENGTH)
                        archiveTitleInput = capped
                        onUpdateCustomArchiveTitle(capped)
                    },
                    label = { Text("Archive Title (optional)") },
                    placeholder = { Text(AppearanceConfig.DEFAULT_ARCHIVE_TITLE) },
                    singleLine = true,
                    shape = AppDesignTokens.InnerCardShape,
                    colors = AppDesignTokens.flatTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        }
    }
}

@Composable
private fun DriveAndSyncSubMenu(
    innerPadding: PaddingValues,
    selectedFolderName: String?,
    lastFolderSyncTime: Long,
    isSyncingFolder: Boolean,
    syncProgress: SyncProgressState,
    syncCooldownUntilMs: Long = 0L,
    lastSyncSummary: SyncRunSummary? = null,
    driveSyncMode: DriveSyncMode,
    isCharging: Boolean,
    queuedSyncCount: Int,
    trackedGroups: List<TrackedGroupSummary>,
    onPickFolder: () -> Unit,
    onSyncAllNow: () -> Unit,
    onSyncSelectedGroups: (Set<String>) -> Unit,
    onSetGroupSyncEnabled: (String, Boolean) -> Boolean,
    onSetAllGroupsSyncEnabled: (Boolean) -> Unit,
    onSetGroupAlwaysAutoSyncImmediate: (String, Boolean) -> Boolean,
    onSelectDriveSyncMode: (DriveSyncMode) -> Unit
) {
    val driveContext = LocalContext.current
    var activeTab by rememberSaveable { mutableStateOf(DriveSyncSubTab.OVERVIEW) }
    var groupSearchQuery by rememberSaveable { mutableStateOf("") }
    var groupFilterMode by rememberSaveable { mutableStateOf(GroupSyncFilterMode.ALL) }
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

    val hasFolder = !selectedFolderName.isNullOrBlank()
    val enabledGroupsCount = remember(trackedGroups) { trackedGroups.count { it.syncEnabled } }
    val disabledGroupsCount = trackedGroups.size - enabledGroupsCount
    val filteredGroups = remember(trackedGroups, groupSearchQuery, groupFilterMode) {
        filterGroupsForSyncManager(trackedGroups, groupSearchQuery, groupFilterMode)
    }
    val effectiveDriveSyncMode = if (driveSyncMode == DriveSyncMode.SCHEDULED_INTERVAL) {
        DriveSyncMode.WHEN_CHARGING
    } else {
        driveSyncMode
    }
    val liveStatusText = when {
        isSyncingFolder -> "Syncing enabled groups to Google Drive..."
        !hasFolder -> "Pick a Google Drive folder to enable cloud backup."
        trackedGroups.isNotEmpty() && enabledGroupsCount == 0 ->
            "All ${trackedGroups.size} group(s) are set to Don't Sync. Local capture continues on phone."
        effectiveDriveSyncMode == DriveSyncMode.MANUAL_ONLY -> if (queuedSyncCount > 0) {
            "Manual Only · $queuedSyncCount pending change(s) saved locally."
        } else {
            "Manual Only · Auto-sync off even while charging."
        }
        effectiveDriveSyncMode == DriveSyncMode.WHEN_CHARGING -> when {
            isCharging && queuedSyncCount > 0 -> "Charging · $queuedSyncCount change(s) queued to upload."
            isCharging -> "Charging · All caught up ($enabledGroupsCount/${trackedGroups.size} syncing)."
            queuedSyncCount > 0 -> "On battery · $queuedSyncCount change(s) waiting for charger."
            else -> "On battery · All caught up ($enabledGroupsCount/${trackedGroups.size} syncing)."
        }
        else -> "Live Auto-Sync · Uploads enabled chats shortly after new messages."
    }
    val (okBg, okFg) = AppDesignTokens.successColors()
    val (warnBg, warnFg) = AppDesignTokens.warningColors()
    val isActiveGoodState = hasFolder && enabledGroupsCount > 0 && (
        isSyncingFolder ||
            (effectiveDriveSyncMode == DriveSyncMode.WHEN_CHARGING && (isCharging || queuedSyncCount == 0)) ||
            effectiveDriveSyncMode == DriveSyncMode.LIVE_ALWAYS
        )

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(AppDesignTokens.effectiveSectionSpacing())
    ) {
        item(key = "drive_sync_tabs") {
            AppSegmentedTabRow(
                labels = listOf(
                    "Folder & Schedule",
                    if (trackedGroups.isNotEmpty()) {
                        "Choose Chats ($enabledGroupsCount/${trackedGroups.size})"
                    } else {
                        "Choose Chats"
                    }
                ),
                selectedIndex = activeTab.ordinal,
                onSelectIndex = { idx ->
                    DriveSyncSubTab.entries.getOrNull(idx)?.let { activeTab = it }
                },
                equalWidth = true
            )
        }

        if (activeTab == DriveSyncSubTab.OVERVIEW) {
            item(key = "card_drive_folder") {
                AppSectionCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        AppIconBadge(
                            icon = if (hasFolder) Icons.Default.CloudDone else Icons.Default.CloudSync,
                            containerColor = if (hasFolder) okBg else MaterialTheme.colorScheme.primaryContainer,
                            contentColor = if (hasFolder) okFg else MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = if (hasFolder) selectedFolderName!! else "No Backup Folder",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = when {
                                    !hasFolder -> "Tap Choose to select a Drive folder"
                                    lastFolderSyncTime > 0 -> "Last synced: ${HtmlGenerator.formatTimestamp(lastFolderSyncTime)}"
                                    else -> "Folder ready for sync"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        FilledTonalButton(
                            onClick = onPickFolder,
                            shape = AppDesignTokens.ButtonShape,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = if (hasFolder) "Change" else "Choose",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    AppFeedbackBanner(
                        message = liveStatusText,
                        tone = when {
                            !hasFolder -> AppBannerTone.WARNING
                            isActiveGoodState -> AppBannerTone.SUCCESS
                            else -> AppBannerTone.INFO
                        }
                    )

                    if (cooldownRemainingSec > 0 && !isSyncingFolder) {
                        AppFeedbackBanner(
                            message = "60s thermal cooldown active (${cooldownRemainingSec}s left). Queued changes will sync automatically when cooldown finishes.",
                            tone = AppBannerTone.INFO
                        )
                    } else if (lastSyncSummary != null && !isSyncingFolder) {
                        val summaryMsg = when {
                            lastSyncSummary.deferredByCooldown -> {
                                val sec = lastSyncSummary.cooldownRemainingSeconds.coerceAtLeast(1)
                                "Sync queued for thermal cooldown (${sec}s remaining)."
                            }
                            lastSyncSummary.syncedGroups.isEmpty() && lastSyncSummary.skippedUpToDateGroups.isNotEmpty() -> {
                                "All ${lastSyncSummary.skippedUpToDateGroups.size} enabled group(s) already up to date (0 uploads needed)."
                            }
                            else -> buildString {
                                append("Last sync: ${lastSyncSummary.syncedGroups.size} synced")
                                if (lastSyncSummary.skippedUpToDateGroups.isNotEmpty()) {
                                    append(" · ${lastSyncSummary.skippedUpToDateGroups.size} up to date (skipped)")
                                }
                                if (lastSyncSummary.failedGroups.isNotEmpty()) {
                                    append(" · ${lastSyncSummary.failedGroups.size} failed")
                                }
                            }
                        }
                        if (summaryMsg.isNotBlank()) {
                            Text(
                                text = summaryMsg,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                        }
                    }

                    if (syncProgress.isActive) {
                        val total = syncProgress.totalSteps.coerceAtLeast(1)
                        val done = syncProgress.completedSteps.coerceIn(0, total)
                        val targetFraction = syncProgress.fraction.coerceIn(0.02f, 1f)
                        val animatedFraction by animateFloatAsState(
                            targetValue = targetFraction,
                            animationSpec = tween(durationMillis = 200),
                            label = "settingsSyncProgress"
                        )
                        val pct = (targetFraction * 100f).roundToInt().coerceIn(0, 100)
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = buildString {
                                        if (syncProgress.currentGroupName.isNotBlank()) {
                                            append("${syncProgress.currentGroupName} · ")
                                        }
                                        append(syncProgress.stepLabel.ifBlank { "Syncing..." })
                                        append(" ($done/$total)")
                                    },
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
                                progress = { animatedFraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(AppDesignTokens.PillShape)
                            )
                        }
                    }

                    if (hasFolder) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val canManualSync = !isSyncingFolder && (trackedGroups.isEmpty() || enabledGroupsCount > 0)
                            Button(
                                onClick = {
                                    if (cooldownRemainingSec > 0) {
                                        Toast.makeText(
                                            driveContext,
                                            "Cooldown active (${cooldownRemainingSec}s left) — sync queued automatically",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                    onSyncAllNow()
                                },
                                enabled = canManualSync,
                                shape = AppDesignTokens.ButtonShape,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                            ) {
                                if (isSyncingFolder) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Syncing...")
                                } else if (cooldownRemainingSec > 0) {
                                    Icon(
                                        imageVector = Icons.Default.Sync,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        "Sync Cooldown · ${cooldownRemainingSec}s",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Sync,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        if (trackedGroups.isNotEmpty()) {
                                            "Sync Everything ($enabledGroupsCount/${trackedGroups.size})"
                                        } else {
                                            "Sync Everything"
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item(key = "section_sync_policy") {
                AppSectionHeader("AUTO-SYNC POLICY")
            }

            item(key = "card_sync_policy") {
                AppSectionCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectableGroup(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AppSelectableOptionRow(
                            selected = effectiveDriveSyncMode == DriveSyncMode.WHEN_CHARGING,
                            title = "When Charging (Default)",
                            description = "Saves messages locally immediately and uploads sync-enabled groups when plugged in with network.",
                            onSelect = { onSelectDriveSyncMode(DriveSyncMode.WHEN_CHARGING) }
                        )
                        AppSelectableOptionRow(
                            selected = effectiveDriveSyncMode == DriveSyncMode.LIVE_ALWAYS,
                            title = "Live Auto-Sync",
                            description = "Uploads sync-enabled chats shortly after new messages on both battery and charger.",
                            onSelect = { onSelectDriveSyncMode(DriveSyncMode.LIVE_ALWAYS) }
                        )
                        AppSelectableOptionRow(
                            selected = effectiveDriveSyncMode == DriveSyncMode.MANUAL_ONLY,
                            title = "Manual Only (Max Battery)",
                            description = "Never auto-uploads, even while charging. Sync anytime here (per-group Instant overrides in Sync Specific Groups still apply).",
                            onSelect = { onSelectDriveSyncMode(DriveSyncMode.MANUAL_ONLY) }
                        )
                    }
                }
            }
        } else {
            // Tab 2: Sync Specific Groups (Sync vs Don't Sync for both auto and manual syncs)
            item(key = "card_group_sync_controls") {
                AppSectionCard(verticalSpacing = 8.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Group Sync Controls",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Choose which groups upload to Drive (auto & manual). Local phone capture always stays on.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        AppStatusPill(
                            text = "$enabledGroupsCount/${trackedGroups.size} Sync",
                            containerColor = if (enabledGroupsCount > 0) okBg else MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = if (enabledGroupsCount > 0) okFg else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (trackedGroups.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = { onSetAllGroupsSyncEnabled(true) },
                                enabled = enabledGroupsCount < trackedGroups.size,
                                shape = AppDesignTokens.ButtonShape,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 36.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CloudDone,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Sync All", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                            }
                            FilledTonalButton(
                                onClick = { onSetAllGroupsSyncEnabled(false) },
                                enabled = enabledGroupsCount > 0,
                                shape = AppDesignTokens.ButtonShape,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 36.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CloudOff,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Don't Sync Any", style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }

                        AppSegmentedTabRow(
                            labels = listOf(
                                "All (${trackedGroups.size})",
                                "Sync ($enabledGroupsCount)",
                                "Don't Sync ($disabledGroupsCount)"
                            ),
                            selectedIndex = groupFilterMode.ordinal,
                            onSelectIndex = { idx ->
                                GroupSyncFilterMode.entries.getOrNull(idx)?.let { groupFilterMode = it }
                            },
                            equalWidth = true
                        )

                        if (trackedGroups.size >= GROUP_SYNC_SEARCH_MIN_GROUPS || groupSearchQuery.isNotBlank()) {
                            TextField(
                                value = groupSearchQuery,
                                onValueChange = { groupSearchQuery = it },
                                placeholder = { Text("Search groups...") },
                                singleLine = true,
                                shape = AppDesignTokens.InnerCardShape,
                                colors = AppDesignTokens.flatTextFieldColors(),
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Search,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                trailingIcon = {
                                    if (groupSearchQuery.isNotEmpty()) {
                                        IconButton(onClick = { groupSearchQuery = "" }) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Clear search",
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            if (trackedGroups.isEmpty()) {
                item(key = "group_sync_empty") {
                    AppSectionCard {
                        Text(
                            text = "No tracked groups yet. Add groups from the home screen, then manage Sync / Don't Sync here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else if (filteredGroups.isEmpty()) {
                item(key = "group_sync_no_match") {
                    AppSectionCard {
                        Text(
                            text = "No groups match your current filter or search.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(filteredGroups, key = { it.id }) { group ->
                    val isRtl = remember(group.displayName) {
                        group.displayName.any { ch ->
                            val dir = Character.getDirectionality(ch)
                            dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT ||
                                dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
                        }
                    }
                    val (statusText, statusDotColor) = when {
                        !group.syncEnabled -> "Don't Sync" to MaterialTheme.colorScheme.outline
                        group.syncStatus == TrackedGroupSyncStatus.SYNCING -> "Syncing..." to MaterialTheme.colorScheme.primary
                        group.syncStatus == TrackedGroupSyncStatus.WAITING_FOR_CHARGER -> "On charger" to AppDesignTokens.WarningDot
                        group.syncStatus == TrackedGroupSyncStatus.PENDING_SYNC -> "Pending" to MaterialTheme.colorScheme.secondary
                        group.syncStatus == TrackedGroupSyncStatus.SYNCED -> "Synced" to AppDesignTokens.SuccessDot
                        else -> "Sync ready" to AppDesignTokens.SuccessDot
                    }
                    AppSectionCard(
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                        verticalSpacing = 7.dp
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            GroupAvatar(
                                displayName = group.displayName,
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
                                        textDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr
                                    ),
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .background(statusDotColor, CircleShape)
                                    )
                                    Text(
                                        text = "$statusText · ${group.messageCount} msgs",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                AppStatusPill(
                                    text = if (group.syncEnabled) "Sync" else "Don't Sync",
                                    containerColor = if (group.syncEnabled) okBg else MaterialTheme.colorScheme.surfaceVariant,
                                    contentColor = if (group.syncEnabled) okFg else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Switch(
                                    checked = group.syncEnabled,
                                    onCheckedChange = { enabled ->
                                        onSetGroupSyncEnabled(group.whatsappTitle, enabled)
                                    }
                                )
                            }
                        }

                        if (group.syncEnabled) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                val instantBg = if (group.alwaysAutoSyncImmediate) {
                                    warnBg
                                } else {
                                    AppDesignTokens.innerCardContainerColor()
                                }
                                val instantFg = if (group.alwaysAutoSyncImmediate) {
                                    warnFg
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier
                                        .clip(AppDesignTokens.PillShape)
                                        .background(instantBg, AppDesignTokens.PillShape)
                                        .clickable {
                                            onSetGroupAlwaysAutoSyncImmediate(
                                                group.whatsappTitle,
                                                !group.alwaysAutoSyncImmediate
                                            )
                                        }
                                        .padding(horizontal = 9.dp, vertical = 4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Bolt,
                                        contentDescription = null,
                                        tint = instantFg,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = if (group.alwaysAutoSyncImmediate) "Instant: On" else "Instant: Off",
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                        fontWeight = if (group.alwaysAutoSyncImmediate) FontWeight.SemiBold else FontWeight.Medium,
                                        color = instantFg,
                                        maxLines = 1
                                    )
                                }
                                Spacer(modifier = Modifier.weight(1f))
                                if (hasFolder) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier
                                            .clip(AppDesignTokens.PillShape)
                                            .background(
                                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                                                AppDesignTokens.PillShape
                                            )
                                            .clickable(enabled = !isSyncingFolder) {
                                                onSyncSelectedGroups(setOf(group.whatsappTitle))
                                            }
                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Sync,
                                            contentDescription = "Sync ${group.displayName} now",
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Text(
                                            text = "Sync Now",
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (hasFolder && enabledGroupsCount > 0) {
                item(key = "btn_sync_enabled_groups_bottom") {
                    Button(
                        onClick = onSyncAllNow,
                        enabled = !isSyncingFolder,
                        shape = AppDesignTokens.ButtonShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                    ) {
                        if (isSyncingFolder) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Syncing...")
                        } else {
                            Icon(
                                imageVector = Icons.Default.Sync,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Sync Enabled Groups Now ($enabledGroupsCount)")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppsScriptSubMenu(
    innerPadding: PaddingValues,
    hasFolder: Boolean,
    driveLinkerConnected: Boolean,
    webAppUrl: String,
    appsScriptUpdateAvailable: Boolean = false,
    appsScriptStatusLabel: String = if (webAppUrl.isNotBlank()) "Up to date" else "Not connected",
    wizardState: SetupWizardUiState,
    onSaveWebAppUrl: (String) -> Unit,
    onVerifyWebAppUrl: (String) -> Unit,
    onSyncRuntimeNow: () -> Unit = {},
    onMarkAppsScriptUpdateDone: () -> Unit = {}
) {
    val context = LocalContext.current
    var webAppUrlInput by remember(webAppUrl) { mutableStateOf(webAppUrl) }
    val savedUrl = webAppUrl.trim()
    val isConnected = savedUrl.isNotBlank()
    var showUrlSetup by remember(isConnected) { mutableStateOf(!isConnected) }
    val (okBg, okFg) = AppDesignTokens.successColors()

    // Automatically push any pending runtime update quietly on open when connected
    LaunchedEffect(isConnected, hasFolder, appsScriptUpdateAvailable) {
        if (isConnected && hasFolder && appsScriptUpdateAvailable) {
            onSyncRuntimeNow()
            onMarkAppsScriptUpdateDone()
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "card_web_viewer_clean") {
            AppSectionCard(verticalSpacing = 12.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AppIconBadge(
                        icon = Icons.Default.Link,
                        containerColor = if (isConnected) okBg else MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = if (isConnected) okFg else MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Web Viewer",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (isConnected) {
                                "Updates automatically via Drive — nothing manual needed"
                            } else {
                                "Connect once to view chats on PC & phone"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    AppStatusPill(
                        text = if (isConnected) "Auto-updating" else "Not set",
                        containerColor = if (isConnected) okBg else MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = if (isConnected) okFg else MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }

                if (isConnected) {
                    AppInnerCard(
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        verticalSpacing = 10.dp
                    ) {
                        Text(
                            text = savedUrl,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(savedUrl)))
                                    }.onFailure {
                                        Toast.makeText(context, "Could not open Web Viewer", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                shape = AppDesignTokens.ButtonShape,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Open Viewer", maxLines = 1)
                            }
                            FilledTonalButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("WADriveSync Web Viewer", savedUrl))
                                    Toast.makeText(context, "Viewer link copied", Toast.LENGTH_SHORT).show()
                                },
                                shape = AppDesignTokens.ButtonShape,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Copy Link", maxLines = 1)
                            }
                        }
                    }
                } else {
                    val trimmedInput = webAppUrlInput.trim()
                    val formatErr = if (trimmedInput.isEmpty()) null else DriveLinkerScript.validateWebAppUrlFormat(trimmedInput)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextField(
                            value = webAppUrlInput,
                            onValueChange = { webAppUrlInput = it },
                            label = { Text("Web Viewer URL (…/exec)") },
                            placeholder = { Text("https://script.google.com/macros/s/…/exec") },
                            singleLine = true,
                            isError = formatErr != null,
                            supportingText = formatErr?.let { err -> { Text(err) } },
                            shape = AppDesignTokens.InnerCardShape,
                            colors = AppDesignTokens.flatTextFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = {
                                if (trimmedInput.isNotBlank() && formatErr == null) {
                                    onSaveWebAppUrl(trimmedInput)
                                    onVerifyWebAppUrl(trimmedInput)
                                    Toast.makeText(context, "Web Viewer connected", Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = trimmedInput.isNotBlank() && formatErr == null,
                            shape = AppDesignTokens.ButtonShape,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Connect Web Viewer", maxLines = 1)
                        }
                        HorizontalDivider(color = AppDesignTokens.cardBorderColor().copy(alpha = 0.5f))
                        Text(
                            text = "First time? Tap below to copy the script and open Apps Script (1. Paste into Code.gs & Save · 2. Deploy → Web app → Anyone · 3. Paste the /exec link above). Updates flow automatically via Google Drive.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FilledTonalButton(
                            onClick = {
                                val script = DriveLinkerScript.loadCanonicalScript(context)
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText(DriveLinkerScript.FILE_NAME, script))
                                Toast.makeText(
                                    context,
                                    "Copied v${DriveLinkerScript.CANONICAL_SCRIPT_VERSION} script — opening Apps Script",
                                    Toast.LENGTH_SHORT
                                ).show()
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(DriveLinkerScript.APPS_SCRIPT_START_URL))
                                    )
                                }
                            },
                            shape = AppDesignTokens.ButtonShape,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Copy Script & Open Apps Script", maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PermissionsAndBatterySubMenu(
    innerPadding: PaddingValues,
    permissions: List<AppPermissionState>,
    isXiaomiDevice: Boolean,
    isWhatsAppWebLinked: Boolean,
    whatsAppWebStatusLabel: String,
    onOpenWhatsAppWeb: () -> Unit,
    onScanWhatsAppWebNow: () -> Unit,
    onReloadWhatsAppWeb: () -> Unit,
    onLogoutWhatsAppWeb: () -> Unit,
    trackedGroupsCount: Int,
    isSetupCompleted: Boolean,
    onRunSetupWizard: () -> Unit,
    onPermissionClick: (AppPermissionState) -> Unit,
    onOpenMiuiAutostart: () -> Unit,
    onOpenMiuiBatterySaver: () -> Unit
) {
    val (okBg, okFg) = AppDesignTokens.successColors()
    val (warnBg, warnFg) = AppDesignTokens.warningColors()
    val requiredTypes = setOf(PermissionType.BATTERY_OPTIMIZATION)
    val corePermissions = permissions.filter { it.type in requiredTypes }
    val optionalPermissions = permissions.filter { it.type !in requiredTypes }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(AppDesignTokens.effectiveSectionSpacing())
    ) {
        item(key = "card_capture_status") {
            AppSectionCard(verticalSpacing = 10.dp) {
                AppStatusBadgeRow(
                    label = "WhatsApp Web Session",
                    badgeText = if (isWhatsAppWebLinked) "Connected" else "Not linked",
                    badgeContainerColor = if (isWhatsAppWebLinked) okBg else warnBg,
                    badgeContentColor = if (isWhatsAppWebLinked) okFg else warnFg
                )
                AppStatusBadgeRow(
                    label = "Tracked Chats",
                    badgeText = trackedGroupsCount.toString(),
                    badgeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    badgeContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Text(
                    text = whatsAppWebStatusLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = onOpenWhatsAppWeb,
                        shape = AppDesignTokens.ButtonShape,
                        contentPadding = AppDesignTokens.CompactButtonContentPadding
                    ) {
                        Text(if (isWhatsAppWebLinked) "Open WhatsApp Web" else "Link WhatsApp Web")
                    }
                    FilledTonalButton(
                        onClick = onScanWhatsAppWebNow,
                        shape = AppDesignTokens.ButtonShape,
                        contentPadding = AppDesignTokens.CompactButtonContentPadding
                    ) {
                        Text("Scan Tracked")
                    }
                    FilledTonalButton(
                        onClick = onReloadWhatsAppWeb,
                        shape = AppDesignTokens.ButtonShape,
                        contentPadding = AppDesignTokens.CompactButtonContentPadding
                    ) {
                        Text("Reload")
                    }
                    TextButton(onClick = onLogoutWhatsAppWeb) {
                        Text("Log Out", color = MaterialTheme.colorScheme.error)
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                Text(
                    text = "Captures messages, quotes, reactions, polls, and inline images directly from the persistent WhatsApp Web session — no Notification Access or Accessibility required.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item(key = "section_required_perms") {
            AppSectionHeader("REQUIRED PERMISSIONS")
        }

        items(
            items = corePermissions,
            key = { "core_${it.type.name}" }
        ) { permission ->
            SettingsPermissionRow(
                permission = permission,
                isCoreRequired = true,
                onClick = { onPermissionClick(permission) }
            )
        }

        item(key = "restricted_settings_helper") {
            RestrictedSettingsQuickActionsCard()
        }

        item(key = "section_optional_perms") {
            AppSectionHeader("OPTIONAL CAPABILITIES")
        }

        items(
            items = optionalPermissions,
            key = { "opt_${it.type.name}" }
        ) { permission ->
            SettingsPermissionRow(
                permission = permission,
                isCoreRequired = false,
                onClick = { onPermissionClick(permission) }
            )
        }

        item(key = "hyperos_background_protection") {
            AppSectionCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AppIconBadge(
                        icon = Icons.Default.Security,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        text = if (isXiaomiDevice) "Xiaomi / HyperOS Background Rules" else "Overnight Background Reliability",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                }
                Text(
                    text = if (isXiaomiDevice) {
                        "1. Enable Autostart in background\n" +
                            "2. Set Battery saver to \"No restrictions\"\n" +
                            "3. Lock WADriveSync in Recents if HyperOS closes it overnight."
                    } else {
                        "Keep Battery Optimization unrestricted so Android never delays Notification Access or Drive syncing."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isXiaomiDevice) {
                        FilledTonalButton(
                            onClick = onOpenMiuiAutostart,
                            shape = AppDesignTokens.ButtonShape,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Text("Autostart", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    FilledTonalButton(
                        onClick = onOpenMiuiBatterySaver,
                        shape = AppDesignTokens.ButtonShape,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Text("Battery Settings", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        if (shouldShowSetupWizardInSettings(isSetupCompleted)) {
            item(key = "action_run_wizard_footer") {
                AppActionBannerCard(
                    icon = Icons.Default.PlayArrow,
                    title = "Re-run Quick Setup Wizard",
                    subtitle = "Step through folder, permissions & script setup",
                    onClick = onRunSetupWizard
                )
            }
        }
    }
}

@Composable
private fun BackupAndLogsSubMenu(
    innerPadding: PaddingValues,
    outputDirectoryPath: String,
    storageAccessGranted: Boolean,
    trackedGroups: List<TrackedGroupSummary>,
    diagnosticEvents: List<String>,
    lastSeenWhatsAppTitle: String?,
    onExportFullBackup: () -> Unit,
    onExportSelectedGroups: (Set<String>) -> Unit,
    onImportFullBackup: () -> Unit,
    onClearDiagnostics: () -> Unit,
    onShareDiagnostics: () -> Unit
) {
    var diagnosticsExpanded by remember { mutableStateOf(false) }
    var showSelectGroupsDialog by remember { mutableStateOf(false) }
    var selectedTitles by remember(trackedGroups) {
        mutableStateOf(trackedGroups.map { it.whatsappTitle }.toSet())
    }
    val (okBg, okFg) = AppDesignTokens.successColors()

    if (showSelectGroupsDialog) {
        AppConfirmDialog(
            onDismissRequest = { showSelectGroupsDialog = false },
            title = "Export Specific Groups",
            icon = Icons.Default.Storage,
            confirmButton = {
                Button(
                    onClick = {
                        val chosen = selectedTitles
                        showSelectGroupsDialog = false
                        if (chosen.isNotEmpty()) {
                            onExportSelectedGroups(chosen)
                        }
                    },
                    enabled = selectedTitles.isNotEmpty(),
                    shape = AppDesignTokens.ButtonShape
                ) {
                    Text("Export (${selectedTitles.size})")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSelectGroupsDialog = false }) {
                    Text("Cancel")
                }
            }
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${selectedTitles.size} of ${trackedGroups.size} selected",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = { selectedTitles = trackedGroups.map { it.whatsappTitle }.toSet() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text("All")
                            }
                            TextButton(
                                onClick = { selectedTitles = emptySet() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text("Clear")
                            }
                        }
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        items(trackedGroups, key = { it.id }) { group ->
                            val checked = group.whatsappTitle in selectedTitles
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selectedTitles = if (checked) {
                                            selectedTitles - group.whatsappTitle
                                        } else {
                                            selectedTitles + group.whatsappTitle
                                        }
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        selectedTitles = if (isChecked) {
                                            selectedTitles + group.whatsappTitle
                                        } else {
                                            selectedTitles - group.whatsappTitle
                                        }
                                    }
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                GroupAvatar(
                                    displayName = group.displayName,
                                    customAccentHex = group.customAccentHex,
                                    resolvedAvatarHex = group.resolvedAvatarHex,
                                    size = 32.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = group.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${group.messageCount} messages",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(AppDesignTokens.effectiveSectionSpacing())
    ) {
        item(key = "card_local_storage") {
            AppSectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AppIconBadge(
                        icon = Icons.Default.FolderOpen,
                        containerColor = okBg,
                        contentColor = okFg
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Local HTML Archive",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "App-Private Encrypted Storage",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    AppStatusPill(
                        text = "Encrypted Private",
                        containerColor = okBg,
                        contentColor = okFg
                    )
                }
                Text(
                    text = "All local HTML archives, media caches, and logs stay encrypted inside app-private storage (zero files written to Documents/WADriveSync/).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item(key = "card_full_backup") {
            AppSectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AppIconBadge(
                        icon = Icons.Default.Storage,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Backup & Restore",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "JSON export & restore for all data or single groups",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    text = "Includes settings, Drive folder, viewer link, sync rules, and message history. Import automatically handles full or single-group backups.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onExportFullBackup,
                        shape = AppDesignTokens.ButtonShape,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                    ) {
                        Text("Export Full", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    FilledTonalButton(
                        onClick = onImportFullBackup,
                        shape = AppDesignTokens.ButtonShape,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                    ) {
                        Text("Import Backup", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (trackedGroups.isNotEmpty()) {
                    FilledTonalButton(
                        onClick = {
                            selectedTitles = trackedGroups.map { it.whatsappTitle }.toSet()
                            showSelectGroupsDialog = true
                        },
                        shape = AppDesignTokens.ButtonShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                    ) {
                        Text("Export Specific Groups...")
                    }
                }
            }
        }

        item(key = "diagnostics_log_collapsible") {
            DiagnosticsLogCard(
                expanded = diagnosticsExpanded,
                lastSeenWhatsAppTitle = lastSeenWhatsAppTitle,
                diagnosticEvents = diagnosticEvents,
                onToggleExpand = { diagnosticsExpanded = !diagnosticsExpanded },
                onClear = onClearDiagnostics,
                onShare = onShareDiagnostics
            )
        }
    }
}

internal fun maskGithubTokenForUi(raw: String): String {
    val clean = raw.trim()
    if (clean.isEmpty()) return ""
    if (clean.length <= 8) return "••••••••"
    return "${clean.take(4)}••••${clean.takeLast(4)}"
}

@Composable
private fun AppUpdatesSubMenu(
    innerPadding: PaddingValues,
    @Suppress("UNUSED_PARAMETER")
    currentVersionName: String,
    updateStatus: UpdateStatus,
    githubToken: String,
    onSaveGithubToken: (String) -> Unit,
    onCheckForUpdates: () -> Unit,
    onInstallUpdate: (UpdateInfo) -> Unit
) {
    var tokenInput by remember(githubToken) { mutableStateOf(githubToken) }
    var showTokenSection by rememberSaveable { mutableStateOf(false) }
    var revealTokenInput by remember { mutableStateOf(false) }
    var tokenFeedbackMessage by remember { mutableStateOf<String?>(null) }
    var tokenFeedbackTone by remember { mutableStateOf(AppBannerTone.INFO) }
    val maskedSavedToken = remember(githubToken) { maskGithubTokenForUi(githubToken) }
    val updatesContext = LocalContext.current
    val (okBg, okFg) = AppDesignTokens.successColors()

    val (pillLabel, pillBg, pillFg) = when (updateStatus) {
        is UpdateStatus.UpToDate -> Triple("Up to Date", okBg, okFg)
        is UpdateStatus.Available -> Triple(
            formatVersionWithStableLabel(updateStatus.updateInfo.latestVersionName),
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer
        )
        is UpdateStatus.Downloading -> Triple(
            "${updateStatus.progressPercent}%",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer
        )
        is UpdateStatus.ReadyToInstall -> Triple("Ready", okBg, okFg)
        is UpdateStatus.Checking -> Triple(
            "Checking",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer
        )
        is UpdateStatus.Error -> Triple(
            "Error",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer
        )
        UpdateStatus.Idle -> Triple(
            formatVersionWithStableLabel(BuildConfig.VERSION_NAME),
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(AppDesignTokens.effectiveSectionSpacing())
    ) {
        item(key = "card_updates") {
            AppSectionCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    AppIconBadge(
                        icon = Icons.Default.SystemUpdate,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "WADriveSync ${formatVersionWithStableLabel(BuildConfig.VERSION_NAME)}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Build ${BuildConfig.VERSION_CODE}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    AppStatusPill(text = pillLabel, containerColor = pillBg, contentColor = pillFg)
                }

                val statusText = when (updateStatus) {
                    is UpdateStatus.Idle -> "Check GitHub Releases for the latest signed APK."
                    is UpdateStatus.Checking -> "Checking GitHub Releases..."
                    is UpdateStatus.UpToDate -> "You are running the latest version (${formatVersionWithStableLabel(updateStatus.currentVersionName)}, build ${BuildConfig.VERSION_CODE})."
                    is UpdateStatus.Available -> "Version ${formatVersionWithStableLabel(updateStatus.updateInfo.latestVersionName)} (build ${updateStatus.updateInfo.latestBuildNumber}) is ready to download."
                    is UpdateStatus.Downloading -> updateStatus.updateInfo?.let { info ->
                        "Downloading ${formatVersionWithStableLabel(info.latestVersionName)} (build ${info.latestBuildNumber}): ${updateStatus.progressPercent}%"
                    } ?: "Downloading update: ${updateStatus.progressPercent}%"
                    is UpdateStatus.ReadyToInstall -> updateStatus.updateInfo?.let { info ->
                        "Downloaded ${formatVersionWithStableLabel(info.latestVersionName)} (build ${info.latestBuildNumber}). Tap below to install."
                    } ?: "APK ready to install."
                    is UpdateStatus.Error -> updateStatus.message
                }
                if (updateStatus is UpdateStatus.Error) {
                    AppFeedbackBanner(message = statusText, tone = AppBannerTone.ERROR)
                } else {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (updateStatus is UpdateStatus.Downloading) {
                    LinearProgressIndicator(
                        progress = { (updateStatus.progressPercent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                when (updateStatus) {
                    is UpdateStatus.Checking -> {
                        Button(
                            onClick = {},
                            enabled = false,
                            shape = AppDesignTokens.ButtonShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Checking...")
                        }
                    }
                    is UpdateStatus.Available -> {
                        Button(
                            onClick = { onInstallUpdate(updateStatus.updateInfo) },
                            shape = AppDesignTokens.ButtonShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                        ) {
                            Text("Download & Install v${updateStatus.updateInfo.latestVersionName}")
                        }
                    }
                    is UpdateStatus.Downloading -> {
                        FilledTonalButton(
                            onClick = {},
                            enabled = false,
                            shape = AppDesignTokens.ButtonShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                        ) {
                            Text("Downloading... ${updateStatus.progressPercent}%")
                        }
                    }
                    is UpdateStatus.ReadyToInstall -> {
                        Button(
                            onClick = {
                                AppUpdater.launchPackageInstaller(
                                    updatesContext,
                                    updateStatus.apkFile
                                )
                            },
                            shape = AppDesignTokens.ButtonShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                        ) {
                            val label = updateStatus.updateInfo?.let { "Install v${it.latestVersionName}" } ?: "Install Update"
                            Text(label)
                        }
                    }
                    else -> {
                        Button(
                            onClick = onCheckForUpdates,
                            shape = AppDesignTokens.ButtonShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                        ) {
                            Text("Check for Updates")
                        }
                    }
                }
            }
        }

        item(key = "card_github_token") {
            AppSectionCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showTokenSection = !showTokenSection },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AppIconBadge(
                        icon = Icons.Default.Key,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "GitHub Access Token",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (githubToken.isNotBlank()) {
                                "Saved ($maskedSavedToken) · Tap to edit"
                            } else {
                                "Optional (for private repo updates)"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        imageVector = if (showTokenSection) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (showTokenSection) "Collapse" else "Expand",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                AnimatedVisibility(visible = showTokenSection) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        HorizontalDivider()
                        TextField(
                            value = tokenInput,
                            onValueChange = {
                                tokenInput = it
                                tokenFeedbackMessage = null
                            },
                            label = { Text("GitHub Token (read-only Contents)") },
                            placeholder = { Text("•••• (read-only token)") },
                            singleLine = true,
                            visualTransformation = if (revealTokenInput) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation('•')
                            },
                            colors = AppDesignTokens.flatTextFieldColors(),
                            trailingIcon = {
                                IconButton(onClick = { revealTokenInput = !revealTokenInput }) {
                                    Icon(
                                        imageVector = if (revealTokenInput) {
                                            Icons.Default.VisibilityOff
                                        } else {
                                            Icons.Default.Visibility
                                        },
                                        contentDescription = if (revealTokenInput) "Hide token" else "Reveal token"
                                    )
                                }
                            },
                            shape = AppDesignTokens.InnerCardShape,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (tokenFeedbackMessage != null) {
                            AppFeedbackBanner(
                                message = tokenFeedbackMessage!!,
                                tone = tokenFeedbackTone
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                        ) {
                            if (githubToken.isNotBlank()) {
                                TextButton(
                                    onClick = {
                                        tokenInput = ""
                                        revealTokenInput = false
                                        tokenFeedbackMessage = "GitHub token cleared"
                                        tokenFeedbackTone = AppBannerTone.INFO
                                        onSaveGithubToken("")
                                    }
                                ) {
                                    Text("Clear")
                                }
                            }
                            FilledTonalButton(
                                onClick = {
                                    val normalized = AppUpdater.normalizeGithubToken(tokenInput).orEmpty()
                                    tokenInput = normalized
                                    revealTokenInput = false
                                    if (normalized.isBlank()) {
                                        tokenFeedbackMessage = "GitHub token cleared"
                                        tokenFeedbackTone = AppBannerTone.INFO
                                        onSaveGithubToken("")
                                    } else if (!normalized.startsWith("ghp_") &&
                                        !normalized.startsWith("github_pat_") &&
                                        !normalized.startsWith("gho_") &&
                                        !normalized.startsWith("ghs_")
                                    ) {
                                        tokenFeedbackMessage = "Saved, though token does not start with ghp_ or github_pat_"
                                        tokenFeedbackTone = AppBannerTone.WARNING
                                        onSaveGithubToken(normalized)
                                    } else {
                                        tokenFeedbackMessage = "GitHub token saved (${maskGithubTokenForUi(normalized)})"
                                        tokenFeedbackTone = AppBannerTone.SUCCESS
                                        onSaveGithubToken(normalized)
                                    }
                                },
                                shape = AppDesignTokens.ButtonShape,
                                contentPadding = AppDesignTokens.ButtonContentPadding,
                                modifier = Modifier.defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                            ) {
                                Text(if (githubToken.isNotBlank()) "Update Token" else "Save Token")
                            }
                        }
                    }
                }
            }
        }

        item(key = "card_about_license") {
            AppSectionCard(verticalSpacing = 8.dp) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    AppIconBadge(
                        icon = Icons.Default.Security,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "About & License",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Open-source · Local-only · Made with AI",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    AppStatusPill(
                        text = "Apache 2.0",
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }

                HorizontalDivider()

                AppInnerCard(
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    verticalSpacing = 4.dp
                ) {
                    Text(
                        text = "Made with AI",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "WADriveSync is designed, coded, and tested with AI assistance.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Text(
                    text = "Copyright 2026 veltz-org. Licensed under the Apache License, Version 2.0. Distributed on an \"AS IS\" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Text(
                    text = "Privacy: Syncs locally via Android Storage Access Framework (SAF) to your own Google Drive folder with no third-party servers, telemetry, or data collection.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private enum class DiagnosticLogFilter(val label: String, val tagToken: String?) {
    ALL("All", null),
    ERRORS("Errors", "[ERROR"),
    CAPTURE("Capture", "[CAPTURE"),
    DROPS("Drops", "[DROP"),
    TRIGGER("Trigger", "[TRIGGER"),
    BATTERY("Battery", "[BATTERY"),
    DRIVE("Drive", "[DRIVE"),
    SERVICE("Service", "[SERVICE")
}

@Composable
private fun DiagnosticsLogCard(
    expanded: Boolean,
    lastSeenWhatsAppTitle: String?,
    diagnosticEvents: List<String>,
    onToggleExpand: () -> Unit,
    onClear: () -> Unit = {},
    onShare: () -> Unit = {}
) {
    val context = LocalContext.current
    val crashCount = remember(diagnosticEvents.size) {
        com.veltz_org.wadrivesync.util.CrashLogger.getCrashEntryCount(context)
    }
    var selectedFilter by remember { mutableStateOf(DiagnosticLogFilter.ALL) }
    val filteredEvents = remember(diagnosticEvents, selectedFilter) {
        val token = selectedFilter.tagToken
        if (token == null) {
            diagnosticEvents
        } else if (selectedFilter == DiagnosticLogFilter.CAPTURE) {
            diagnosticEvents.filter {
                it.contains("[CAPTURE", ignoreCase = true) ||
                    it.contains("[Notif]", ignoreCase = true) ||
                    it.contains("[Access]", ignoreCase = true)
            }
        } else {
            diagnosticEvents.filter { it.contains(token, ignoreCase = true) }
        }
    }

    AppSectionCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpand),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AppIconBadge(
                icon = Icons.Default.History,
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Diagnostics & Event Log",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (expanded) {
                        "Showing ${filteredEvents.size} of ${diagnosticEvents.size} events" +
                            if (crashCount > 0) " · $crashCount crash/error log(s)" else ""
                    } else {
                        "${diagnosticEvents.size} events" +
                            (if (crashCount > 0) " · $crashCount crash/error(s)" else "") +
                            " · Tap to inspect"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (crashCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (expanded) "Collapse" else "Expand",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HorizontalDivider()
                Text(
                    text = "Last Seen Chat: ${lastSeenWhatsAppTitle ?: "None yet"}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DiagnosticLogFilter.entries.forEach { filter ->
                        FilterChip(
                            selected = selectedFilter == filter,
                            onClick = { selectedFilter = filter },
                            shape = AppDesignTokens.ChipShape,
                            border = null,
                            label = { Text(filter.label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            val text = filteredEvents.joinToString("\n")
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("WADriveSync Diagnostics", text))
                            Toast.makeText(context, "Copied ${filteredEvents.size} log entries", Toast.LENGTH_SHORT).show()
                        },
                        enabled = filteredEvents.isNotEmpty(),
                        shape = AppDesignTokens.ButtonShape,
                        contentPadding = AppDesignTokens.CompactButtonContentPadding,
                        modifier = Modifier.defaultMinSize(minHeight = AppDesignTokens.CompactButtonHeight)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Copy All", style = MaterialTheme.typography.labelSmall)
                    }
                    FilledTonalButton(
                        onClick = onShare,
                        enabled = diagnosticEvents.isNotEmpty(),
                        shape = AppDesignTokens.ButtonShape,
                        contentPadding = AppDesignTokens.CompactButtonContentPadding,
                        modifier = Modifier.defaultMinSize(minHeight = AppDesignTokens.CompactButtonHeight)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Export", style = MaterialTheme.typography.labelSmall)
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = onClear,
                        enabled = diagnosticEvents.isNotEmpty(),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Clear",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                if (filteredEvents.isEmpty()) {
                    Text(
                        text = if (diagnosticEvents.isEmpty()) {
                            "No diagnostic events logged yet."
                        } else {
                            "No events matching ${selectedFilter.label}."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Surface(
                        color = AppDesignTokens.innerCardContainerColor(),
                        shape = AppDesignTokens.InnerCardShape,
                        border = AppDesignTokens.optionalCardBorder(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp, max = 320.dp)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            items(
                                count = filteredEvents.size,
                                key = { idx -> "diag_${idx}_${filteredEvents[idx].hashCode()}" }
                            ) { idx ->
                                Text(
                                    text = filteredEvents[idx],
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsPermissionRow(
    permission: AppPermissionState,
    isCoreRequired: Boolean,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val (okBg, okFg) = AppDesignTokens.successColors()
    val icon: ImageVector = when (permission.type) {
        PermissionType.NOTIFICATION_ACCESS -> Icons.Default.NotificationsActive
        PermissionType.ACCESSIBILITY_SERVICE -> Icons.Default.NotificationsActive
        PermissionType.POST_NOTIFICATIONS_PERMISSION -> Icons.Default.NotificationsActive
        PermissionType.STORAGE_ACCESS -> Icons.Default.FolderOpen
        PermissionType.INSTALL_PACKAGES -> Icons.Default.InstallMobile
        PermissionType.BATTERY_OPTIMIZATION -> Icons.Default.BatteryChargingFull
        PermissionType.CONTACTS_ACCESS -> Icons.Default.Contacts
    }

    val badgeBg = when {
        permission.isGranted -> okBg
        isCoreRequired -> MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.secondaryContainer
    }
    val badgeFg = when {
        permission.isGranted -> okFg
        isCoreRequired -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSecondaryContainer
    }
    val badgeLabel = when {
        permission.isGranted -> "Granted"
        isCoreRequired -> "Required — Tap to Allow"
        else -> "Optional — Tap to Enable"
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AppDesignTokens.CardShape)
            .clickable(onClick = onClick),
        shape = AppDesignTokens.CardShape,
        color = AppDesignTokens.cardContainerColor(),
        border = AppDesignTokens.optionalCardBorder()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.Top
        ) {
            AppIconBadge(
                icon = icon,
                containerColor = if (permission.isGranted) okBg else MaterialTheme.colorScheme.primaryContainer,
                contentColor = if (permission.isGranted) okFg else MaterialTheme.colorScheme.onPrimaryContainer
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = permission.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = permission.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Surface(
                    color = badgeBg,
                    shape = AppDesignTokens.PillShape
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                    ) {
                        Icon(
                            imageVector = if (permission.isGranted) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = badgeFg,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = badgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = badgeFg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if ((permission.type == PermissionType.ACCESSIBILITY_SERVICE ||
                        permission.type == PermissionType.NOTIFICATION_ACCESS) &&
                    !permission.isGranted
                ) {
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(top = 4.dp)
                    ) {
                        Button(
                            onClick = onClick,
                            shape = AppDesignTokens.ButtonShape,
                            contentPadding = AppDesignTokens.CompactButtonContentPadding,
                            modifier = Modifier.defaultMinSize(minHeight = AppDesignTokens.CompactButtonHeight)
                        ) {
                            Text("Allow", maxLines = 1)
                        }
                        FilledTonalButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        PermissionHelper.buildAppDetailsSettingsIntent(context)
                                    )
                                }
                            },
                            shape = AppDesignTokens.ButtonShape,
                            contentPadding = AppDesignTokens.CompactButtonContentPadding,
                            modifier = Modifier.defaultMinSize(minHeight = AppDesignTokens.CompactButtonHeight)
                        ) {
                            Text("App Info", maxLines = 1)
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                contentDescription = "Open system settings",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(top = 8.dp)
                    .size(18.dp)
            )
        }
    }
}

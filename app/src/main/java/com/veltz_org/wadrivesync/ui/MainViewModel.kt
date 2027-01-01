package com.veltz_org.wadrivesync.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.veltz_org.wadrivesync.data.html.HtmlGenerator
import com.veltz_org.wadrivesync.data.model.AppAccentPreset
import com.veltz_org.wadrivesync.data.model.AppBubbleStyle
import com.veltz_org.wadrivesync.data.model.AppDateFormat
import com.veltz_org.wadrivesync.data.model.AppDensity
import com.veltz_org.wadrivesync.data.model.AppFontScale
import com.veltz_org.wadrivesync.data.model.AppThemeMode
import com.veltz_org.wadrivesync.data.model.AppTimeFormat
import com.veltz_org.wadrivesync.data.model.AppearanceConfig
import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.data.model.ColorTargetRole
import com.veltz_org.wadrivesync.data.model.DriveSyncMode
import com.veltz_org.wadrivesync.data.model.GroupFilterConfig
import com.veltz_org.wadrivesync.data.model.MessageDetectionMode
import com.veltz_org.wadrivesync.data.model.MessageUpdateEvent
import com.veltz_org.wadrivesync.data.model.SyncProgressState
import com.veltz_org.wadrivesync.data.model.SyncRunSummary
import com.veltz_org.wadrivesync.data.model.TrackedGroupConfig
import com.veltz_org.wadrivesync.data.model.TrackedGroupSummary
import com.veltz_org.wadrivesync.data.model.TrackedGroupSyncStatus
import com.veltz_org.wadrivesync.data.model.countMessagesForLocalDate
import com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository
import com.veltz_org.wadrivesync.service.NotificationParser
import com.veltz_org.wadrivesync.service.WhatsAppNotificationListener
import com.veltz_org.wadrivesync.sync.DriveLinkerScript
import com.veltz_org.wadrivesync.sync.FolderSyncManager
import com.veltz_org.wadrivesync.updater.AppUpdater
import com.veltz_org.wadrivesync.updater.UpdateInfo
import com.veltz_org.wadrivesync.updater.UpdateStatus
import com.veltz_org.wadrivesync.util.AppPermissionState
import com.veltz_org.wadrivesync.util.PermissionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

@Immutable
sealed interface FolderVerificationUiStatus {
    data object Idle : FolderVerificationUiStatus
    data object Checking : FolderVerificationUiStatus
    data class Verified(val folderName: String, val message: String) : FolderVerificationUiStatus
    data class Failed(val message: String) : FolderVerificationUiStatus
}

@Immutable
sealed interface ScriptVerificationUiStatus {
    data object Idle : ScriptVerificationUiStatus
    data object Checking : ScriptVerificationUiStatus
    data class Completed(val result: DriveLinkerScript.ScriptVerificationResult) : ScriptVerificationUiStatus
}

@Immutable
data class SetupWizardUiState(
    val pendingCreateFolderName: String? = null,
    val folderVerification: FolderVerificationUiStatus = FolderVerificationUiStatus.Idle,
    val scriptVerification: ScriptVerificationUiStatus = ScriptVerificationUiStatus.Idle
)

@Immutable
sealed interface AppScreen {
    data object SetupWizard : AppScreen
    data object Main : AppScreen
    data object Settings : AppScreen
    data object WhatsAppWeb : AppScreen
    data class HtmlReader(
        val title: String,
        val file: File,
        val isIncognito: Boolean = false
    ) : AppScreen
    data class GroupHistory(
        val whatsappTitle: String,
        val displayName: String,
        val folderName: String = HtmlGenerator.sanitizeFolderName(whatsappTitle),
        val isIncognito: Boolean = false
    ) : AppScreen
}

@Immutable
data class MainUiState(
    val notificationAccessGranted: Boolean = false,
    val isListenerConnected: Boolean = false,
    val isAccessibilityConnected: Boolean = false,
    val isAccessibilitySettingEnabled: Boolean = false,
    val isWhatsAppWebLinked: Boolean = false,
    val whatsAppWebActiveChat: String? = null,
    val whatsAppWebStatusLabel: String = "Not linked",
    val isXiaomiDevice: Boolean = false,
    val lastCapturedMessage: CapturedMessage? = null,
    val lastNotificationDiagnostic: String? = null,
    val trackedGroups: List<TrackedGroupSummary> = emptyList(),
    val untrackedDetectedChats: List<String> = emptyList(),
    val detectedChatAvatarHex: Map<String, String> = emptyMap(),
    val selectedFolderName: String? = null,
    val isSyncingFolder: Boolean = false,
    val lastFolderSyncTime: Long = 0L,
    val lastSyncedGroupName: String? = null,
    val driveSyncMode: DriveSyncMode = DriveSyncMode.WHEN_CHARGING,
    val isCharging: Boolean = false,
    val queuedSyncCount: Int = 0,
    val webAppUrl: String = DriveLinkerScript.DEFAULT_WEB_APP_URL,
    val appsScriptUpdateAvailable: Boolean = false,
    val updateStatus: UpdateStatus = UpdateStatus.Idle,
    val syncingGroupNames: Set<String> = emptySet(),
    val syncProgress: SyncProgressState = SyncProgressState(),
    val syncCooldownUntilMs: Long = 0L,
    val lastSyncSummary: SyncRunSummary? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val repository = WADriveSyncRepository.getInstance(appContext)

    private val _permissions = MutableStateFlow<List<AppPermissionState>>(emptyList())
    val permissions: StateFlow<List<AppPermissionState>> = _permissions.asStateFlow()

    private val _notificationAccessGranted = MutableStateFlow(false)
    val notificationAccessGranted: StateFlow<Boolean> = _notificationAccessGranted.asStateFlow()

    private val _storageAccessGranted = MutableStateFlow(false)
    val storageAccessGranted: StateFlow<Boolean> = _storageAccessGranted.asStateFlow()

    private val _accessibilitySettingEnabled = MutableStateFlow(false)
    val accessibilitySettingEnabled: StateFlow<Boolean> = _accessibilitySettingEnabled.asStateFlow()

    val isListenerConnected: StateFlow<Boolean> = repository.isListenerConnected
    val isAccessibilityConnected: StateFlow<Boolean> = repository.isAccessibilityConnected
    val isWhatsAppWebLinked: StateFlow<Boolean> = repository.isWhatsAppWebLinked
    val whatsAppWebActiveChat: StateFlow<String?> = repository.whatsAppWebActiveChat
    val whatsAppWebStatusLabel: StateFlow<String> = repository.whatsAppWebStatusLabel
    val trackedGroupTitles: StateFlow<List<String>> = repository.trackedGroups
    val webBridge by lazy { com.veltz_org.wadrivesync.web.WhatsAppWebBridge(repository) }
    val driveSyncMode: StateFlow<DriveSyncMode> = repository.driveSyncMode
    val driveSyncIntervalMinutes: StateFlow<Int> = repository.driveSyncIntervalMinutes
    val messageDetectionMode: StateFlow<MessageDetectionMode> = repository.messageDetectionMode
    val messageDetectionIntervalMinutes: StateFlow<Int> = repository.messageDetectionIntervalMinutes
    val instantMessageDetection: StateFlow<Boolean> = repository.instantMessageDetection
    val isCharging: StateFlow<Boolean> = repository.isCharging
    val queuedSyncCount: StateFlow<Int> = repository.queuedSyncCount
    val lastCapturedMessage: StateFlow<CapturedMessage?> = repository.lastCapturedMessage
    val messageUpdates: SharedFlow<MessageUpdateEvent> = repository.messageUpdates
    val lastNotificationDiagnostic: StateFlow<String?> = repository.lastNotificationDiagnostic
    val diagnosticEvents: StateFlow<List<String>> = repository.diagnosticEvents
    val lastSeenWhatsAppTitle: StateFlow<String?> = repository.lastSeenWhatsAppTitle
    val recentObservedChatTitles: StateFlow<List<String>> = repository.recentObservedChatTitles
    val githubToken: StateFlow<String> = repository.githubToken
    val webAppUrl: StateFlow<String> = repository.webAppUrl
    val appsScriptUpdateAvailable: StateFlow<Boolean> = repository.appsScriptUpdateAvailable
    val appsScriptStatusLabel: StateFlow<String> = repository.appsScriptStatusLabel
    val isSetupCompleted: StateFlow<Boolean> = repository.isSetupCompleted
    val htmlSyncVersion: StateFlow<Int> = repository.htmlSyncVersion
    val appThemeMode: StateFlow<AppThemeMode> = repository.appThemeMode
    val appAccentPreset: StateFlow<AppAccentPreset> = repository.appAccentPreset
    val pureBlackOled: StateFlow<Boolean> = repository.pureBlackOled
    val syncThemeToDrive: StateFlow<Boolean> = repository.syncThemeToDrive
    val appearanceConfig: StateFlow<AppearanceConfig> = repository.appearanceConfig

    val isSyncingFolder: StateFlow<Boolean> = repository.isSyncingFolder
    val syncProgress: StateFlow<SyncProgressState> = repository.syncProgress
    val syncCooldownUntilMs: StateFlow<Long> = repository.syncCooldownUntilMs
    val lastSyncSummary: StateFlow<SyncRunSummary?> = repository.lastSyncSummary
    val dirtySyncGroups: StateFlow<Set<String>> = repository.dirtySyncGroups
    val lastFolderSyncTime: StateFlow<Long> = repository.lastFolderSyncTime
    val lastSyncedGroupName: StateFlow<String?> = repository.lastSyncedGroupName
    val selectedFolderName: StateFlow<String?> = repository.selectedFolderName
    val driveLinkerConnected: StateFlow<Boolean> = repository.driveLinkerConnected

    private val _isAppInForeground = MutableStateFlow(false)
    val isAppInForeground: StateFlow<Boolean> = _isAppInForeground.asStateFlow()

    private val _updateStatus = MutableStateFlow<UpdateStatus>(UpdateStatus.Idle)
    val updateStatus: StateFlow<UpdateStatus> = _updateStatus.asStateFlow()

    private val _setupWizardState = MutableStateFlow(SetupWizardUiState())
    val setupWizardState: StateFlow<SetupWizardUiState> = _setupWizardState.asStateFlow()

    val currentVersionName: String = AppUpdater.getCurrentVersionName(appContext)

    val messagesByGroup: StateFlow<Map<String, List<CapturedMessage>>> = repository.messagesByGroup

    private data class GroupSyncMetaSnapshot(
        val syncingGroups: Set<String>,
        val dirtyGroups: Set<String>,
        val driveSyncMode: DriveSyncMode,
        val isCharging: Boolean,
        val lastFolderSyncTime: Long,
        val currentLocalDate: LocalDate,
        val timeFormat: AppTimeFormat = AppTimeFormat.HOUR_24,
        val dateFormat: AppDateFormat = AppDateFormat.DMY
    )

    private data class CachedGroupMessageStats(
        val sourceListRef: List<CapturedMessage>,
        val filters: GroupFilterConfig,
        val targetDate: LocalDate,
        val messageCount: Int,
        val todayCount: Int,
        val lastMsg: CapturedMessage?
    )

    private val groupMsgStatsCache = java.util.concurrent.ConcurrentHashMap<String, CachedGroupMessageStats>()

    private fun buildGroupSummaries(
        groups: List<String>,
        messagesMap: Map<String, List<CapturedMessage>>,
        configsMap: Map<String, TrackedGroupConfig>,
        selectedFolder: String?,
        syncMeta: GroupSyncMetaSnapshot
    ): List<TrackedGroupSummary> {
        val zoneId = ZoneId.systemDefault()
        val targetDate = syncMeta.currentLocalDate
        val syncingLower = syncMeta.syncingGroups.mapTo(HashSet()) { NotificationParser.cleanTitle(it).lowercase() }
        val dirtyLower = syncMeta.dirtyGroups.mapTo(HashSet()) { NotificationParser.cleanTitle(it).lowercase() }
        val customHexByGroup = groups.associateWith { groupName ->
            AppearanceConfig.normalizeCustomAccentHex(configsMap[groupName]?.customAccentHex)
        }
        val distinctTrackedColors = com.veltz_org.wadrivesync.data.html.SenderColorPalette.assignDistinctAvatarColors(
            orderedGroupNames = groups,
            customHexByGroup = customHexByGroup
        )
        return groups.mapIndexed { index, groupName ->
            val cfg = configsMap[groupName]
            val groupFilters = cfg?.filters ?: GroupFilterConfig.NONE
            val rawList = messagesMap[groupName] ?: run {
                val candidateKeys = listOfNotNull(
                    groupName,
                    cfg?.displayName?.takeIf { it.isNotBlank() },
                    cfg?.folderName?.takeIf { it.isNotBlank() }
                ).map { NotificationParser.normalizeGroupKey(it) }.toSet()
                messagesMap.entries.firstOrNull { (k, _) ->
                    NotificationParser.normalizeGroupKey(k) in candidateKeys
                }?.value.orEmpty()
            }
            val cached = groupMsgStatsCache[groupName]
            val stats = if (cached != null &&
                cached.sourceListRef === rawList &&
                cached.filters == groupFilters &&
                cached.targetDate == targetDate
            ) {
                cached
            } else {
                val filtered = HtmlGenerator.applyGroupFilters(rawList, groupFilters)
                    .filterNot { HtmlGenerator.shouldExcludeMessage(it) }
                val computed = CachedGroupMessageStats(
                    sourceListRef = rawList,
                    filters = groupFilters,
                    targetDate = targetDate,
                    messageCount = filtered.size,
                    todayCount = countMessagesForLocalDate(filtered, zoneId = zoneId, targetDate = targetDate),
                    lastMsg = filtered.maxByOrNull { it.timestamp }
                )
                groupMsgStatsCache[groupName] = computed
                computed
            }
            val messageCount = stats.messageCount
            val todayCount = stats.todayCount
            val lastMsg = stats.lastMsg
            val lastSenderLabel = lastMsg?.let { last ->
                NotificationParser.cleanSenderName(last.senderName).ifBlank { last.senderName }
            }.orEmpty()
            val lastPreviewText = lastMsg?.let { last ->
                HtmlGenerator.formatCardPreviewText(last)
            }.orEmpty()
            val lastPreviewTime = lastMsg?.let { last ->
                val day = HtmlGenerator.formatDayKey(last.timestamp, zoneId, syncMeta.dateFormat)
                val clock = HtmlGenerator.formatTimeOnly(last.timestamp, zoneId, syncMeta.timeFormat)
                "$day $clock"
            }.orEmpty()
            val syncEnabled = cfg?.syncEnabled != false
            val displayName = cfg?.displayName?.takeIf { it.isNotBlank() } ?: groupName
            val folderName = cfg?.folderName?.takeIf { it.isNotBlank() }
                ?: HtmlGenerator.sanitizeFolderName(groupName)
            val cleanKey = NotificationParser.cleanTitle(groupName).lowercase()
            val customAccent = customHexByGroup[groupName]
            val resolvedAvatarHex = customAccent ?: distinctTrackedColors[groupName]?.backgroundHex
            val status = when {
                !syncEnabled -> TrackedGroupSyncStatus.SYNC_DISABLED
                cleanKey in syncingLower || groupName in syncMeta.syncingGroups -> TrackedGroupSyncStatus.SYNCING
                cleanKey in dirtyLower || groupName in syncMeta.dirtyGroups -> {
                    if (syncMeta.driveSyncMode == DriveSyncMode.WHEN_CHARGING && !syncMeta.isCharging) {
                        TrackedGroupSyncStatus.WAITING_FOR_CHARGER
                    } else {
                        TrackedGroupSyncStatus.PENDING_SYNC
                    }
                }
                !selectedFolder.isNullOrBlank() && syncMeta.lastFolderSyncTime > 0L -> TrackedGroupSyncStatus.SYNCED
                else -> TrackedGroupSyncStatus.LOCAL_ONLY
            }
            TrackedGroupSummary(
                name = displayName,
                folderName = folderName,
                messageCount = messageCount,
                lastMessage = lastMsg,
                whatsappTitle = groupName,
                displayName = displayName,
                orderIndex = cfg?.orderIndex ?: index,
                driveLink = cfg?.driveLink.orEmpty(),
                id = "group_${groupName.lowercase()}",
                syncStatus = status,
                alwaysAutoSyncImmediate = cfg?.alwaysAutoSyncImmediate == true,
                syncEnabled = syncEnabled,
                todayMessageCount = todayCount,
                avatarDataUri = null,
                lastSenderLabel = lastSenderLabel,
                lastPreviewText = lastPreviewText,
                lastPreviewTime = lastPreviewTime,
                isIncognito = cfg?.isIncognito == true,
                obfuscateFolderName = cfg?.obfuscateFolderName == true,
                filters = groupFilters,
                customAccentHex = customAccent,
                resolvedAvatarHex = resolvedAvatarHex,
                mentionAlertEnabled = cfg?.mentionAlertEnabled == true,
                initialHistoryScannedAtMs = cfg?.initialHistoryScannedAtMs ?: 0L
            )
        }
    }

    private fun filterUntrackedDetectedChats(
        recentTitles: List<String>,
        trackedTitles: List<String>
    ): List<String> {
        if (recentTitles.isEmpty()) return emptyList()
        return recentTitles.filter { candidate ->
            !NotificationParser.isInvalidChatTitle(candidate) &&
                !NotificationParser.isSystemNotificationTitle(candidate) &&
                NotificationParser.matchTrackedGroup(candidate, trackedTitles) == null
        }
    }

    private val rawSyncStatusFlow = combine(
        repository.syncingGroups,
        repository.dirtySyncGroups,
        driveSyncMode,
        isCharging,
        lastFolderSyncTime
    ) { syncing, dirty, mode, charging, lastSync ->
        GroupSyncMetaSnapshot(
            syncingGroups = syncing,
            dirtyGroups = dirty,
            driveSyncMode = mode,
            isCharging = charging,
            lastFolderSyncTime = lastSync,
            currentLocalDate = repository.currentLocalDate.value
        )
    }

    private val groupSyncMetaFlow = combine(
        rawSyncStatusFlow,
        repository.currentLocalDate,
        repository.appearanceConfig
    ) { snap, localDate, appearance ->
        snap.copy(
            currentLocalDate = localDate,
            timeFormat = appearance.timeFormat,
            dateFormat = appearance.dateFormat
        )
    }

    val groupSummaries: StateFlow<List<TrackedGroupSummary>> = combine(
        repository.trackedGroups,
        repository.messagesByGroup,
        repository.groupConfigs,
        selectedFolderName,
        groupSyncMetaFlow
    ) { groups, messagesMap, configsMap, selectedFolder, syncMeta ->
        buildGroupSummaries(groups, messagesMap, configsMap, selectedFolder, syncMeta)
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    private val statusAndFolderFlow = combine(
        _notificationAccessGranted,
        isListenerConnected,
        isAccessibilityConnected,
        _accessibilitySettingEnabled,
        selectedFolderName
    ) { notifGranted, listenerConn, accessConn, accessSetting, folder ->
        StatusAndFolderSnapshot(notifGranted, listenerConn, accessConn, accessSetting, folder)
    }

    val syncingGroups: StateFlow<Set<String>> = repository.syncingGroups

    private val syncAndListsFlow = combine(
        groupSummaries,
        recentObservedChatTitles,
        isSyncingFolder,
        lastFolderSyncTime,
        updateStatus
    ) { summaries, recentTitles, syncing, lastSync, updStatus ->
        SyncAndListsSnapshot(summaries, recentTitles, syncing, lastSync, updStatus)
    }

    private val syncPolicyFlow = combine(
        driveSyncMode,
        isCharging,
        queuedSyncCount,
        lastSyncedGroupName,
        syncCooldownUntilMs
    ) { mode, charging, queued, lastSyncedGroup, cooldownUntilMs ->
        SyncPolicySnapshot(mode, charging, queued, lastSyncedGroup, cooldownUntilMs)
    }

    private val extrasMainFlow = combine(
        lastCapturedMessage,
        combine(webAppUrl, appsScriptUpdateAvailable) { url, scriptUpd -> url to scriptUpd },
        repository.syncingGroups,
        syncPolicyFlow,
        combine(repository.syncProgress, repository.lastSyncSummary) { progress, summary -> progress to summary }
    ) { lastMsg, (url, scriptUpd), syncingSet, policy, (progress, summary) ->
        ExtrasMainSnapshot(lastMsg, url, scriptUpd, syncingSet, policy, progress, summary)
    }

    private val isXiaomiDeviceCached = PermissionHelper.isXiaomiOrHyperOs()

    private fun computeDetectedChatColors(
        trackedSummaries: List<TrackedGroupSummary>,
        untrackedChats: List<String>
    ): Map<String, String> {
        if (untrackedChats.isEmpty()) return emptyMap()
        val trackedTitles = trackedSummaries.map { it.whatsappTitle }
        val pinnedByTracked = trackedSummaries.associate { summary ->
            summary.whatsappTitle to (summary.customAccentHex ?: summary.resolvedAvatarHex)
        }
        val combined = com.veltz_org.wadrivesync.data.html.SenderColorPalette.assignDistinctAvatarColors(
            orderedGroupNames = trackedTitles + untrackedChats,
            customHexByGroup = pinnedByTracked
        )
        return untrackedChats.associateWith { chat ->
            combined[chat]?.backgroundHex
                ?: com.veltz_org.wadrivesync.data.html.SenderColorPalette.avatarColorsForGroup(chat).backgroundHex
        }
    }

    private val waWebFlow = combine(
        isWhatsAppWebLinked,
        whatsAppWebActiveChat,
        whatsAppWebStatusLabel
    ) { linked, active, label -> Triple(linked, active, label) }

    val mainUiState: StateFlow<MainUiState> = combine(
        statusAndFolderFlow,
        syncAndListsFlow,
        extrasMainFlow,
        waWebFlow
    ) { status, lists, extra, waWeb ->
        val trackedTitles = lists.trackedGroups.map { it.whatsappTitle }
        val untrackedDetected = filterUntrackedDetectedChats(lists.recentObservedChatTitles, trackedTitles)
        MainUiState(
            notificationAccessGranted = status.notificationAccessGranted,
            isListenerConnected = status.isListenerConnected,
            isAccessibilityConnected = status.isAccessibilityConnected,
            isAccessibilitySettingEnabled = status.isAccessibilitySettingEnabled,
            isWhatsAppWebLinked = waWeb.first,
            whatsAppWebActiveChat = waWeb.second,
            whatsAppWebStatusLabel = waWeb.third,
            isXiaomiDevice = isXiaomiDeviceCached,
            lastCapturedMessage = extra.lastCapturedMessage,
            lastNotificationDiagnostic = null,
            trackedGroups = lists.trackedGroups,
            untrackedDetectedChats = untrackedDetected,
            detectedChatAvatarHex = computeDetectedChatColors(lists.trackedGroups, untrackedDetected),
            selectedFolderName = status.selectedFolderName,
            isSyncingFolder = lists.isSyncingFolder,
            lastFolderSyncTime = lists.lastFolderSyncTime,
            lastSyncedGroupName = extra.syncPolicy.lastSyncedGroupName,
            driveSyncMode = extra.syncPolicy.driveSyncMode,
            isCharging = extra.syncPolicy.isCharging,
            queuedSyncCount = extra.syncPolicy.queuedSyncCount,
            webAppUrl = extra.webAppUrl,
            appsScriptUpdateAvailable = extra.appsScriptUpdateAvailable,
            updateStatus = lists.updateStatus,
            syncingGroupNames = extra.syncingGroupNames,
            syncProgress = extra.syncProgress,
            syncCooldownUntilMs = extra.syncPolicy.syncCooldownUntilMs,
            lastSyncSummary = extra.lastSyncSummary
        )
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = run {
                val initialSummaries = groupSummaries.value
                val initialUntracked = filterUntrackedDetectedChats(
                    recentObservedChatTitles.value,
                    repository.trackedGroups.value
                )
                MainUiState(
                    notificationAccessGranted = _notificationAccessGranted.value,
                    isListenerConnected = isListenerConnected.value,
                    isAccessibilityConnected = isAccessibilityConnected.value,
                    isAccessibilitySettingEnabled = _accessibilitySettingEnabled.value,
                    isWhatsAppWebLinked = isWhatsAppWebLinked.value,
                    whatsAppWebActiveChat = whatsAppWebActiveChat.value,
                    whatsAppWebStatusLabel = whatsAppWebStatusLabel.value,
                    isXiaomiDevice = isXiaomiDeviceCached,
                    lastCapturedMessage = lastCapturedMessage.value,
                    lastNotificationDiagnostic = null,
                    trackedGroups = initialSummaries,
                    untrackedDetectedChats = initialUntracked,
                    detectedChatAvatarHex = computeDetectedChatColors(initialSummaries, initialUntracked),
                    selectedFolderName = selectedFolderName.value,
                    isSyncingFolder = isSyncingFolder.value,
                    lastFolderSyncTime = lastFolderSyncTime.value,
                    lastSyncedGroupName = lastSyncedGroupName.value,
                    driveSyncMode = driveSyncMode.value,
                    isCharging = isCharging.value,
                    queuedSyncCount = queuedSyncCount.value,
                    webAppUrl = webAppUrl.value,
                    appsScriptUpdateAvailable = appsScriptUpdateAvailable.value,
                    updateStatus = updateStatus.value,
                    syncingGroupNames = repository.syncingGroups.value,
                    syncProgress = repository.syncProgress.value,
                    syncCooldownUntilMs = repository.syncCooldownUntilMs.value,
                    lastSyncSummary = repository.lastSyncSummary.value
                )
            }
        )

    private data class SyncPolicySnapshot(
        val driveSyncMode: DriveSyncMode,
        val isCharging: Boolean,
        val queuedSyncCount: Int,
        val lastSyncedGroupName: String?,
        val syncCooldownUntilMs: Long = 0L
    )

    private data class StatusAndFolderSnapshot(
        val notificationAccessGranted: Boolean,
        val isListenerConnected: Boolean,
        val isAccessibilityConnected: Boolean,
        val isAccessibilitySettingEnabled: Boolean,
        val selectedFolderName: String?
    )

    private data class SyncAndListsSnapshot(
        val trackedGroups: List<TrackedGroupSummary>,
        val recentObservedChatTitles: List<String>,
        val isSyncingFolder: Boolean,
        val lastFolderSyncTime: Long,
        val updateStatus: UpdateStatus
    )

    private data class ExtrasMainSnapshot(
        val lastCapturedMessage: CapturedMessage?,
        val webAppUrl: String,
        val appsScriptUpdateAvailable: Boolean = false,
        val syncingGroupNames: Set<String>,
        val syncPolicy: SyncPolicySnapshot,
        val syncProgress: SyncProgressState,
        val lastSyncSummary: SyncRunSummary? = null
    )

    private var wizardOpenedManually = false
    @Volatile
    private var lastPermissionRefreshAtMs = 0L

    private val _currentScreen = MutableStateFlow<AppScreen>(
        if (repository.isSetupCompleted.value) AppScreen.Main else AppScreen.SetupWizard
    )
    val currentScreen: StateFlow<AppScreen> = _currentScreen.asStateFlow()

    init {
        refreshPermissions(force = true)
        // Auto-check for updates on launch
        checkForUpdates(silent = true)
        // Quietly check Apps Script runtime/version once per app update & on first launch after Drive folder is connected
        viewModelScope.launch {
            combine(selectedFolderName, webAppUrl) { folder, url -> folder to url }
                .distinctUntilChanged()
                .collect { (folder, url) ->
                    repository.recomputeAppsScriptUpdateBadge()
                    if (!folder.isNullOrBlank() && url.isNotBlank() && repository.shouldRunQuietAppsScriptCheck()) {
                        runQuietAppsScriptUpdateCheck(url)
                    }
                }
        }
        viewModelScope.launch {
            repository.isSetupCompleted.collect { completed ->
                if (completed && _currentScreen.value == AppScreen.SetupWizard && !wizardOpenedManually) {
                    _currentScreen.value = AppScreen.Main
                }
            }
        }
    }

    fun setAppInForeground(inForeground: Boolean) {
        val wasForeground = _isAppInForeground.value
        _isAppInForeground.value = inForeground
        repository.setAppInForeground(inForeground)
        if (inForeground && !wasForeground) {
            refreshPermissions()
        }
    }

    fun refreshPermissions(force: Boolean = false) {
        val nowMs = System.currentTimeMillis()
        if (!force && (nowMs - lastPermissionRefreshAtMs) < 350L) return
        lastPermissionRefreshAtMs = nowMs

        // Run all Binder/PackageManager/Storage checks and repo triggers off the main thread for instant app launch!
        viewModelScope.launch(Dispatchers.IO) {
            val prevNotification = _notificationAccessGranted.value
            val prevStorage = _storageAccessGranted.value
            val prevContacts = _permissions.value
                .firstOrNull { it.type == com.veltz_org.wadrivesync.util.PermissionType.CONTACTS_ACCESS }
                ?.isGranted == true

            val updatedPermissions = PermissionHelper.getRequiredPermissions(appContext)
            _permissions.value = updatedPermissions

            val nowNotification = PermissionHelper.isNotificationListenerEnabled(appContext)
            val nowAccessibility = PermissionHelper.isAccessibilityServiceEnabled(appContext)
            val nowStorage = PermissionHelper.isStorageAccessGranted(appContext)
            val nowContacts = PermissionHelper.isContactsPermissionGranted(appContext)
            _notificationAccessGranted.value = nowNotification
            _accessibilitySettingEnabled.value = nowAccessibility
            _storageAccessGranted.value = nowStorage

            if (!prevContacts && nowContacts) {
                repository.backfillSavedContactsAsync(triggerDriveSync = true)
            }

            if (nowNotification) {
                if (!repository.isListenerConnected.value || !prevNotification) {
                    WhatsAppNotificationListener.requestServiceRebind(appContext)
                }
            } else {
                repository.setListenerConnected(false)
            }
            if (!nowAccessibility) {
                repository.setAccessibilityConnected(false)
            }
            repository.refreshCurrentDateIfNeeded(triggerLocalHtmlRefresh = true)
            repository.getLatestTrackedGroups()
            repository.flushPendingSyncOnAppOpen()
            if (!prevStorage && nowStorage) {
                repository.restoreTrackedGroupsFromDocumentsIfNeeded()
                repository.ensureIndexHtmlUpToDateAsync()
            } else if (nowStorage && repository.trackedGroups.value.isEmpty()) {
                repository.restoreTrackedGroupsFromDocumentsIfNeeded()
            }
        }
    }

    fun startMidnightRolloverWatcher() {
        // Strictly event-driven: date rollovers are handled by ACTION_DATE_CHANGED broadcast and onResume.
        repository.refreshCurrentDateIfNeeded(triggerLocalHtmlRefresh = false)
    }

    fun prepareCreateNewDriveFolder(folderName: String) {
        val clean = folderName.trim().trim('/', '\\').ifBlank { "WADriveSync" }
        _setupWizardState.value = _setupWizardState.value.copy(pendingCreateFolderName = clean)
    }

    fun preparePickExistingDriveFolder() {
        _setupWizardState.value = _setupWizardState.value.copy(pendingCreateFolderName = null)
    }

    fun onFolderSelected(uri: Uri) {
        val subName = _setupWizardState.value.pendingCreateFolderName
        FolderSyncManager.persistTreeUri(appContext, uri, createSubfolderName = subName)
        _setupWizardState.value = _setupWizardState.value.copy(pendingCreateFolderName = null)
        repository.updateSelectedFolder()
        repository.restoreTrackedGroupsFromDocumentsIfNeeded()
        repository.refreshDriveLinkerStatusAsync()
        verifySelectedDriveFolder()
    }

    private fun runQuietAppsScriptUpdateCheck(url: String) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val result = runCatching { DriveLinkerScript.verifyDeployment(url) }.getOrNull() ?: return@launch
            if (result.status == DriveLinkerScript.ScriptVerificationStatus.NETWORK_ERROR) return@launch
            repository.markQuietAppsScriptCheckRan()
            repository.updateAppsScriptCheckState(result.deployedVersion, result.status)
            _setupWizardState.value = _setupWizardState.value.copy(
                scriptVerification = ScriptVerificationUiStatus.Completed(result)
            )
        }
    }

    fun markAppsScriptUpdateDone() {
        repository.markAppsScriptUpdateDone()
    }

    fun verifyAppsScriptUrl(rawUrl: String) {
        val trimmed = rawUrl.trim()
        if (trimmed.isNotBlank() && DriveLinkerScript.validateWebAppUrlFormat(trimmed) == null && trimmed != webAppUrl.value.trim()) {
            repository.setWebAppUrl(trimmed)
        }
        _setupWizardState.value = _setupWizardState.value.copy(
            scriptVerification = ScriptVerificationUiStatus.Checking
        )
        viewModelScope.launch {
            val result = DriveLinkerScript.verifyDeployment(trimmed)
            if (result.isSuccess && trimmed != webAppUrl.value.trim()) {
                repository.setWebAppUrl(trimmed)
            }
            repository.updateAppsScriptCheckState(result.deployedVersion, result.status)
            _setupWizardState.value = _setupWizardState.value.copy(
                scriptVerification = ScriptVerificationUiStatus.Completed(result)
            )
        }
    }

    fun clearScriptVerification() {
        if (_setupWizardState.value.scriptVerification != ScriptVerificationUiStatus.Idle) {
            _setupWizardState.value = _setupWizardState.value.copy(
                scriptVerification = ScriptVerificationUiStatus.Idle
            )
        }
    }

    fun verifySelectedDriveFolder() {
        _setupWizardState.value = _setupWizardState.value.copy(
            folderVerification = FolderVerificationUiStatus.Checking
        )
        viewModelScope.launch {
            val result = FolderSyncManager.verifyAndTestTargetFolder(appContext)
            repository.updateSelectedFolder()
            var detailMsg = result.detailMessage
            if (result.success) {
                val autoTransfer = runCatching {
                    repository.importTransferBackupFromDriveFolderIfPresent(onlyWhenEmpty = true)
                }.getOrNull()
                if (autoTransfer != null) {
                    val restoredUrl = repository.webAppUrl.value.trim()
                    if (restoredUrl.isNotBlank() && DriveLinkerScript.validateWebAppUrlFormat(restoredUrl) == null) {
                        verifyAppsScriptUrl(restoredUrl)
                    }
                    repository.refreshDriveLinkerStatusAsync()
                    checkForUpdates(silent = true)
                    val scriptSuffix = if (restoredUrl.isNotBlank()) " + Apps Script" else ""
                    detailMsg = "${result.detailMessage} Auto-imported ${autoTransfer.groupCount} group(s), ${autoTransfer.messageCount} messages$scriptSuffix!"
                }
            }
            _setupWizardState.value = _setupWizardState.value.copy(
                folderVerification = if (result.success) {
                    FolderVerificationUiStatus.Verified(result.folderName, detailMsg)
                } else {
                    FolderVerificationUiStatus.Failed(detailMsg)
                }
            )
        }
    }

    fun openSetupWizard() {
        wizardOpenedManually = true
        refreshPermissions()
        val hasFolder = !selectedFolderName.value.isNullOrBlank()
        if (hasFolder && _setupWizardState.value.folderVerification is FolderVerificationUiStatus.Idle) {
            verifySelectedDriveFolder()
        }
        _currentScreen.value = AppScreen.SetupWizard
    }

    fun completeSetup() {
        wizardOpenedManually = false
        repository.markSetupCompleted(true)
        _currentScreen.value = AppScreen.Main
    }

    private var screenBeforeWhatsAppWeb: AppScreen = AppScreen.Main

    fun openWhatsAppWeb() {
        val current = _currentScreen.value
        if (current !is AppScreen.WhatsAppWeb) {
            screenBeforeWhatsAppWeb = current
        }
        repository.setActiveHtmlReaderTarget(null)
        _currentScreen.value = AppScreen.WhatsAppWeb
    }

    fun navigateBackFromWhatsAppWeb() {
        _currentScreen.value = if (screenBeforeWhatsAppWeb is AppScreen.WhatsAppWeb) {
            AppScreen.Main
        } else {
            screenBeforeWhatsAppWeb
        }
    }

    fun resetWhatsAppWebStatus() {
        repository.updateWhatsAppWebStatus(false, null)
    }

    fun openSettings() {
        wizardOpenedManually = false
        repository.setActiveHtmlReaderTarget(null)
        refreshPermissions()
        repository.refreshDriveLinkerStatusAsync()
        _currentScreen.value = AppScreen.Settings
    }

    fun navigateBackToMain() {
        wizardOpenedManually = false
        repository.setActiveHtmlReaderTarget(null)
        refreshPermissions()
        _currentScreen.value = AppScreen.Main
    }

    fun openIndexReader() {
        repository.setActiveHtmlReaderTarget("__index__")
        repository.ensureIndexHtmlUpToDateAsync()
        _currentScreen.value = AppScreen.HtmlReader(
            title = "All Groups",
            file = repository.getIndexHtmlFile()
        )
    }

    fun openGroupReader(groupName: String) {
        val cfg = repository.getConfigForGroup(groupName)
        repository.setActiveHtmlReaderTarget(cfg.whatsappTitle)
        repository.ensureGroupHtmlUpToDateAsync(cfg.whatsappTitle)
        _currentScreen.value = AppScreen.HtmlReader(
            title = cfg.displayName,
            file = repository.getGroupMessagesHtmlFile(cfg.whatsappTitle),
            isIncognito = cfg.isIncognito
        )
    }

    fun onHtmlReaderFileNavigated(file: File) {
        repository.updateActiveHtmlReaderFromFile(file)
    }

    fun openGroupHistory(groupName: String) {
        val cfg = repository.getConfigForGroup(groupName)
        repository.setActiveHtmlReaderTarget(null)
        _currentScreen.value = AppScreen.GroupHistory(
            whatsappTitle = cfg.whatsappTitle,
            displayName = cfg.displayName,
            folderName = cfg.folderName,
            isIncognito = cfg.isIncognito
        )
    }

    fun deleteCapturedMessage(groupName: String, messageId: String) {
        repository.deleteCapturedMessage(groupName, messageId)
    }

    fun deleteCapturedMessages(groupName: String, messageIds: Set<String>) {
        repository.deleteCapturedMessages(groupName, messageIds)
    }

    fun moveMessagesToGroup(sourceGroup: String, targetGroup: String, messageIds: Set<String>) {
        repository.moveMessagesToGroup(sourceGroup, targetGroup, messageIds)
    }

    fun getIndexHtmlFile(): File = repository.getIndexHtmlFile()

    fun getOutputDirectoryPath(): String = repository.getOutputDirectoryPath()

    fun addTrackedGroup(
        name: String,
        customDisplayName: String? = null,
        isIncognito: Boolean = false,
        filters: GroupFilterConfig = GroupFilterConfig.NONE,
        customAccentHex: String? = null,
        syncEnabled: Boolean = true,
        obfuscateFolderName: Boolean = false,
        mentionAlertEnabled: Boolean = false
    ): Boolean {
        return repository.addTrackedGroup(
            rawName = name,
            customDisplayName = customDisplayName,
            isIncognito = isIncognito,
            filters = filters,
            customAccentHex = customAccentHex,
            syncEnabled = syncEnabled,
            obfuscateFolderName = obfuscateFolderName,
            mentionAlertEnabled = mentionAlertEnabled
        )
    }

    fun renameTrackedGroupDisplayName(whatsappTitle: String, newDisplayName: String): Boolean {
        return repository.renameTrackedGroupDisplayName(whatsappTitle, newDisplayName)
    }

    fun reorderTrackedGroups(orderedWhatsappTitles: List<String>): Boolean {
        return repository.reorderTrackedGroups(orderedWhatsappTitles)
    }

    fun updateTrackedGroupSettings(
        whatsappTitle: String,
        newDisplayName: String,
        newDriveLink: String,
        alwaysAutoSyncImmediate: Boolean? = null,
        isIncognito: Boolean? = null,
        obfuscateFolderName: Boolean? = null,
        filters: GroupFilterConfig? = null,
        customAccentHex: String? = null,
        updateCustomAccentHex: Boolean = false,
        mentionAlertEnabled: Boolean? = null
    ): Boolean {
        return repository.updateTrackedGroupSettings(
            whatsappTitle = whatsappTitle,
            newDisplayName = newDisplayName,
            newDriveLink = newDriveLink,
            alwaysAutoSyncImmediate = alwaysAutoSyncImmediate,
            isIncognito = isIncognito,
            obfuscateFolderName = obfuscateFolderName,
            filters = filters,
            customAccentHex = customAccentHex,
            updateCustomAccentHex = updateCustomAccentHex,
            mentionAlertEnabled = mentionAlertEnabled
        )
    }

    fun runRetroactiveFilterCleanup(whatsappTitle: String, onCompleted: (Int) -> Unit = {}) {
        viewModelScope.launch {
            val count = repository.runRetroactiveFilterCleanup(whatsappTitle)
            onCompleted(count)
        }
    }

    fun setGroupIncognito(whatsappTitle: String, isIncognito: Boolean): Boolean {
        return repository.setGroupIncognito(whatsappTitle, isIncognito)
    }

    fun setGroupFilters(whatsappTitle: String, filters: GroupFilterConfig): Boolean {
        return repository.setGroupFilters(whatsappTitle, filters)
    }

    fun setGroupCustomAccentHex(whatsappTitle: String, rawHex: String?): Boolean {
        return repository.setGroupCustomAccentHex(whatsappTitle, rawHex)
    }

    fun setGroupSyncEnabled(whatsappTitle: String, enabled: Boolean): Boolean {
        return repository.setGroupSyncEnabled(whatsappTitle, enabled)
    }

    fun setAllGroupsSyncEnabled(enabled: Boolean) {
        repository.setAllGroupsSyncEnabled(enabled)
    }

    fun setGroupAlwaysAutoSyncImmediate(whatsappTitle: String, enabled: Boolean): Boolean {
        return repository.setGroupAlwaysAutoSyncImmediate(whatsappTitle, enabled)
    }

    fun deleteGroupHistoryOnly(name: String) {
        repository.deleteGroupHistoryOnly(name)
    }

    fun deleteEntireGroup(name: String) {
        repository.deleteEntireGroup(name)
    }

    fun removeTrackedGroup(name: String) {
        repository.removeTrackedGroup(name)
    }

    fun moveTrackedGroup(whatsappTitle: String, directionDelta: Int): Boolean {
        return repository.moveTrackedGroup(whatsappTitle, directionDelta)
    }

    fun moveGroupUp(whatsappTitle: String) {
        repository.moveTrackedGroup(whatsappTitle, -1)
    }

    fun moveGroupDown(whatsappTitle: String) {
        repository.moveTrackedGroup(whatsappTitle, 1)
    }

    fun dismissRecentObservedChatTitle(title: String) {
        repository.dismissRecentObservedChatTitle(title)
    }

    fun clearRecentObservedChatTitles() {
        repository.clearRecentObservedChatTitles()
    }

    fun refreshLocalHtmlNow() {
        repository.syncAllHtmlFilesAsync()
    }

    fun syncHtmlFilesNow() {
        repository.syncToDestinationFolderAsync(forceFullSync = false, isManualUserTrigger = true)
    }

    fun syncAllGroupsNow() {
        repository.syncToDestinationFolderAsync(forceFullSync = true, isManualUserTrigger = true)
    }

    fun syncGroupNow(groupName: String) {
        repository.syncSingleGroupAsync(groupName, force = true)
    }

    fun syncSelectedGroups(groupNames: Set<String>) {
        repository.syncSelectedGroupsAsync(groupNames)
    }

    fun clearDiagnosticEvents() {
        repository.clearDiagnosticEvents()
    }

    fun exportDiagnosticsText(): String = repository.exportDiagnosticsText()

    fun exportFullBackupToUri(
        uri: Uri,
        selectedGroupTitles: Set<String>? = null,
        onResult: (Result<com.veltz_org.wadrivesync.data.backup.FullBackupManager.BackupSummary>) -> Unit
    ) {
        viewModelScope.launch {
            val result = runCatching {
                val (json, summary) = repository.exportFullBackupJson(selectedGroupTitles)
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    appContext.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                        out.flush()
                    } ?: error("Could not open destination file for writing")
                }
                summary
            }
            onResult(result)
        }
    }

    fun exportTransferBackupToDriveFolder(
        onResult: (Result<com.veltz_org.wadrivesync.data.backup.FullBackupManager.BackupSummary>) -> Unit
    ) {
        viewModelScope.launch {
            val result = runCatching {
                repository.exportTransferBackupToDriveFolder()
            }
            onResult(result)
        }
    }

    fun importTransferBackupFromDriveFolder(
        onResult: (Result<com.veltz_org.wadrivesync.data.backup.FullBackupManager.BackupSummary>) -> Unit
    ) {
        viewModelScope.launch {
            val result = runCatching {
                repository.importTransferBackupFromDriveFolderIfPresent(onlyWhenEmpty = false)
                    ?: error("No transfer backup (${com.veltz_org.wadrivesync.data.backup.FullBackupManager.TRANSFER_BACKUP_FILE_NAME}) found in the selected Drive folder.")
            }
            if (result.isSuccess) {
                val restoredUrl = repository.webAppUrl.value.trim()
                if (restoredUrl.isNotBlank() && DriveLinkerScript.validateWebAppUrlFormat(restoredUrl) == null) {
                    verifyAppsScriptUrl(restoredUrl)
                }
                repository.refreshDriveLinkerStatusAsync()
                checkForUpdates(silent = true)
            }
            onResult(result)
        }
    }

    fun importFullBackupFromUri(
        uri: Uri,
        targetGroupWhatsappTitle: String? = null,
        onResult: (Result<com.veltz_org.wadrivesync.data.backup.FullBackupManager.BackupSummary>) -> Unit
    ) {
        viewModelScope.launch {
            val result = runCatching {
                val jsonText = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    appContext.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: error("Could not open backup file for reading")
                }
                repository.importFullBackupJson(jsonText, targetGroupWhatsappTitle)
            }
            if (result.isSuccess) {
                val restoredUrl = repository.webAppUrl.value.trim()
                if (restoredUrl.isNotBlank() && DriveLinkerScript.validateWebAppUrlFormat(restoredUrl) == null) {
                    verifyAppsScriptUrl(restoredUrl)
                }
                repository.refreshDriveLinkerStatusAsync()
                checkForUpdates(silent = true)
            }
            onResult(result)
        }
    }

    fun saveGithubToken(token: String) {
        repository.setGithubToken(token)
        if (repository.githubToken.value.isNotBlank()) {
            checkForUpdates(silent = false)
        } else {
            resetUpdateStatus()
        }
    }

    fun saveWebAppUrl(url: String) {
        repository.setWebAppUrl(url)
    }

    fun setDriveSyncMode(mode: DriveSyncMode) {
        repository.setDriveSyncMode(mode)
    }

    fun setDriveSyncIntervalMinutes(minutes: Int) {
        repository.setDriveSyncIntervalMinutes(minutes)
    }

    fun setMessageDetectionMode(mode: MessageDetectionMode) {
        repository.setMessageDetectionMode(mode)
    }

    fun setMessageDetectionIntervalMinutes(minutes: Int) {
        repository.setMessageDetectionIntervalMinutes(minutes)
    }

    fun setInstantMessageDetection(enabled: Boolean) {
        repository.setInstantMessageDetection(enabled)
    }

    fun setAppThemeMode(mode: AppThemeMode) {
        repository.setAppThemeMode(mode)
    }

    fun setAppAccentPreset(preset: AppAccentPreset) {
        repository.setAppAccentPreset(preset)
    }

    fun setPureBlackOled(enabled: Boolean) {
        repository.setPureBlackOled(enabled)
    }

    fun setThemeAndOledMode(mode: AppThemeMode, pureBlackOled: Boolean) {
        repository.setThemeAndOledMode(mode, pureBlackOled)
    }

    fun setCustomAccentHex(rawHex: String?) {
        repository.setCustomAccentHex(rawHex, clearSurfaceAndText = false)
    }

    fun selectColorThemePreset(rawHex: String) {
        repository.setCustomAccentHex(rawHex, clearSurfaceAndText = true)
    }

    fun setCustomColorForRole(role: ColorTargetRole, rawHex: String?) {
        repository.setCustomColorForRole(role, rawHex)
    }

    fun clearAllCustomColors() {
        repository.clearAllCustomColors()
    }

    fun setAppDensity(density: AppDensity) {
        repository.setAppDensity(density)
    }

    fun setAppFontScale(fontScale: AppFontScale) {
        repository.setAppFontScale(fontScale)
    }

    fun setUseSystemFont(enabled: Boolean) {
        repository.setUseSystemFont(enabled)
    }

    fun setAppBubbleStyle(bubbleStyle: AppBubbleStyle) {
        repository.setAppBubbleStyle(bubbleStyle)
    }

    fun setAppTimeFormat(timeFormat: AppTimeFormat) {
        repository.setAppTimeFormat(timeFormat)
    }

    fun setAppDateFormat(dateFormat: AppDateFormat) {
        repository.setAppDateFormat(dateFormat)
    }

    fun setShowMediaPreviews(enabled: Boolean) {
        repository.setShowMediaPreviews(enabled)
    }

    fun setShowLinkPreviews(enabled: Boolean) {
        repository.setShowLinkPreviews(enabled)
    }

    fun setCustomArchiveTitle(rawTitle: String) {
        repository.setCustomArchiveTitle(rawTitle)
    }

    fun resetAppearanceToDefaults() {
        repository.resetAppearanceToDefaults()
    }

    fun setSyncThemeToDrive(enabled: Boolean) {
        repository.setSyncThemeToDrive(enabled)
    }

    fun applyThemeToDriveNow() {
        repository.applyThemeToDriveNow()
    }

    fun commitAppearanceChangesOnExit(initialSessionDriveSignature: String? = null) {
        repository.commitAppearanceChangesOnExit(initialSessionDriveSignature)
    }

    fun checkForUpdates(silent: Boolean = false) {
        viewModelScope.launch {
            if (!silent) _updateStatus.value = UpdateStatus.Checking
            runCatching {
                val info = AppUpdater.checkForUpdates(
                    context = appContext,
                    githubToken = repository.githubToken.value
                )
                if (info.hasUpdate) {
                    _updateStatus.value = UpdateStatus.Available(info)
                } else if (!silent) {
                    _updateStatus.value = UpdateStatus.UpToDate(currentVersionName)
                }
            }.onFailure { e ->
                if (!silent) {
                    _updateStatus.value = UpdateStatus.Error(e.message ?: "Failed to check for updates")
                }
            }
        }
    }

    fun startDownloadAndInstall(updateInfo: UpdateInfo) {
        val downloadUrl = updateInfo.downloadUrl ?: return
        viewModelScope.launch {
            _updateStatus.value = UpdateStatus.Downloading(0, updateInfo)
            runCatching {
                val apkFile = AppUpdater.downloadApk(
                    context = appContext,
                    downloadUrl = downloadUrl,
                    githubToken = repository.githubToken.value,
                    fallbackDownloadUrl = updateInfo.fallbackDownloadUrl,
                    expectedSha256Url = updateInfo.sha256DownloadUrl,
                    fallbackSha256Url = updateInfo.fallbackSha256DownloadUrl
                ) { progress ->
                    _updateStatus.value = UpdateStatus.Downloading(progress, updateInfo)
                }
                _updateStatus.value = UpdateStatus.ReadyToInstall(apkFile, updateInfo)
                AppUpdater.launchPackageInstaller(appContext, apkFile)
            }.onFailure { e ->
                _updateStatus.value = UpdateStatus.Error("Download failed: ${e.message}")
            }
        }
    }

    fun resetUpdateStatus() {
        _updateStatus.value = UpdateStatus.Idle
    }
}

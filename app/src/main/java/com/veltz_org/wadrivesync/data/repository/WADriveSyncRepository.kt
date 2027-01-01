package com.veltz_org.wadrivesync.data.repository

import android.content.BroadcastReceiver
import android.content.Context
import com.veltz_org.wadrivesync.BuildConfig
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Looper
import android.os.Process
import androidx.core.content.ContextCompat
import com.veltz_org.wadrivesync.data.backup.FullBackupManager
import com.veltz_org.wadrivesync.data.html.HtmlGenerator
import com.veltz_org.wadrivesync.data.html.HtmlStorageWriter
import com.veltz_org.wadrivesync.data.media.MediaSyncHelper
import com.veltz_org.wadrivesync.data.model.AppAccentPreset
import com.veltz_org.wadrivesync.data.model.AppBubbleStyle
import com.veltz_org.wadrivesync.data.model.AppDateFormat
import com.veltz_org.wadrivesync.data.model.AppDensity
import com.veltz_org.wadrivesync.data.model.AppFontScale
import com.veltz_org.wadrivesync.data.model.AppThemeMode
import com.veltz_org.wadrivesync.data.model.AppTimeFormat
import com.veltz_org.wadrivesync.data.model.AppearanceConfig
import com.veltz_org.wadrivesync.data.model.ColorTargetRole
import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.data.model.DeletedMessageTombstone
import com.veltz_org.wadrivesync.data.model.DriveSyncMode
import com.veltz_org.wadrivesync.data.model.GroupFilterConfig
import com.veltz_org.wadrivesync.data.model.LiveMessageEventBus
import com.veltz_org.wadrivesync.data.model.MediaAttachment
import com.veltz_org.wadrivesync.data.model.MediaCategory
import com.veltz_org.wadrivesync.data.model.MessageAnomalyReconciler
import com.veltz_org.wadrivesync.data.model.MessageDetectionMode
import com.veltz_org.wadrivesync.data.model.MessageUpdateEvent
import com.veltz_org.wadrivesync.data.model.PendingDocumentRecord
import com.veltz_org.wadrivesync.data.model.PinnedMessageInfo
import com.veltz_org.wadrivesync.data.model.PollParser
import com.veltz_org.wadrivesync.data.model.SyncProgressState
import com.veltz_org.wadrivesync.data.model.SyncRunSummary
import com.veltz_org.wadrivesync.data.model.TrackedGroupConfig
import com.veltz_org.wadrivesync.service.ExtractedMessageCandidate
import com.veltz_org.wadrivesync.service.KeepAliveForegroundService
import com.veltz_org.wadrivesync.service.MessageDeduplicator
import com.veltz_org.wadrivesync.service.NotificationParser
import com.veltz_org.wadrivesync.service.ServiceWatchdogWorker
import com.veltz_org.wadrivesync.service.WhatsAppNotificationListener
import com.veltz_org.wadrivesync.sync.DriveLinkerScript
import com.veltz_org.wadrivesync.sync.FolderSyncManager
import com.veltz_org.wadrivesync.sync.FolderSyncManager.SyncAbortReason
import com.veltz_org.wadrivesync.sync.FolderSyncWorker
import com.veltz_org.wadrivesync.updater.AppUpdater
import com.veltz_org.wadrivesync.util.CrashLogger
import com.veltz_org.wadrivesync.util.PermissionHelper
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

class WADriveSyncRepository private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val storageFile = File(
        com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.getSecureNoBackupDir(appContext),
        STORE_FILE_NAME
    )
    private val diagnosticsFile = File(
        com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.getSecureNoBackupDir(appContext),
        DIAGNOSTICS_FILE_NAME
    )
    private val htmlWriter = HtmlStorageWriter(appContext)
    private val mediaSyncHelper = MediaSyncHelper(appContext)
    private val claimedMediaFiles = linkedSetOf<String>()
    private val tombstonesLock = Any()
    private val deletionTombstones = linkedSetOf<DeletedMessageTombstone>()
    @Volatile
    private var pendingEventsFileKnownEmpty: Boolean = false
    private val coroutineErrorHandler = CoroutineExceptionHandler { ctx, throwable ->
        val threadName = Thread.currentThread().name
        CrashLogger.logHandledError(appContext, "COROUTINE/$threadName", throwable.message ?: throwable::class.java.simpleName, throwable)
        runCatching {
            logDiagnostic(
                category = "ERROR",
                detail = "Unhandled coroutine error ($threadName): ${throwable.message ?: throwable::class.java.simpleName}"
            )
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + coroutineErrorHandler)
    // Bounded low-priority uploader dispatcher keeps slow Drive/SAF uploads from competing with live message capture.
    private val driveSyncDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(
            {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                runnable.run()
            },
            "wad-drive-uploader"
        ).apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }.asCoroutineDispatcher()
    private val driveSyncScope = CoroutineScope(SupervisorJob() + driveSyncDispatcher + coroutineErrorHandler)
    private val writeMutex = Mutex()
    private val folderSyncMutex = Mutex()
    private var syncDebounceJob: Job? = null
    private var pendingQueueWatchdogJob: Job? = null
    private var localWriteDebounceJob: Job? = null
    private val pendingLocalHtmlGroups = linkedSetOf<String>()
    private val dirtyLocalHtmlGroupsSinceRender = HashSet<String>()
    @Volatile
    private var isLocalIndexHtmlStale: Boolean = true
    @Volatile
    private var hasPendingLocalPersist: Boolean = false
    @Volatile
    private var firstPendingLocalWriteAtMs: Long = 0L
    private var reorderSyncJob: Job? = null
    private var unlinkedBackfillJob: Job? = null
    private var pendingMediaReconcileJob: Job? = null
    private val immediateGroupSyncJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()
    private val immediateGroupFirstQueuedAtMs = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private var unlinkedBackfillAttempts: Int = 0
    @Volatile
    private var consecutiveAutoSyncFailures: Int = 0
    @Volatile
    private var autoSyncBackoffUntilMs: Long = 0L
    @Volatile
    private var lastAutoSyncCompletedAtMs: Long = 0L
    private val pendingDocumentsLock = Any()
    private val pendingDocumentsList = mutableListOf<PendingDocumentRecord>()
    private val _pendingDocuments = MutableStateFlow<List<PendingDocumentRecord>>(emptyList())
    val pendingDocuments: StateFlow<List<PendingDocumentRecord>> = _pendingDocuments.asStateFlow()
    private val pollRescanNeededGroups = linkedSetOf<String>()
    @Volatile
    private var lastSyncThermalPaused = false
    private val activeChatHistory = ArrayDeque<MediaSyncHelper.ActiveChatRecord>()
    @Volatile
    private var initialStateLoaded = false

    private val pendingSyncLock = Any()
    private val pendingDirtyGroups = linkedSetOf<String>()
    private val pendingHtmlMigrationGroups = linkedSetOf<String>()
    private var pendingFullSync = false
    private var pendingIndexOnlySync = false
    private var pendingQueuedItemCount = 0
    private var firstPendingSyncQueuedAtMs = 0L

    private val _isSetupCompleted = MutableStateFlow(resolveInitialSetupCompleted())
    val isSetupCompleted: StateFlow<Boolean> = _isSetupCompleted.asStateFlow()

    private val _isListenerConnected = MutableStateFlow(false)
    val isListenerConnected: StateFlow<Boolean> = _isListenerConnected.asStateFlow()

    private val _isAccessibilityConnected = MutableStateFlow(false)
    val isAccessibilityConnected: StateFlow<Boolean> = _isAccessibilityConnected.asStateFlow()

    private val _driveSyncMode = MutableStateFlow(
        normalizeUiDriveSyncMode(
            DriveSyncMode.fromPref(prefs.getString(KEY_DRIVE_SYNC_MODE, DriveSyncMode.WHEN_CHARGING.prefValue))
        )
    )
    val driveSyncMode: StateFlow<DriveSyncMode> = _driveSyncMode.asStateFlow()

    private val _driveSyncIntervalMinutes = MutableStateFlow(
        DriveSyncMode.normalizeIntervalMinutes(
            prefs.getInt(KEY_DRIVE_SYNC_INTERVAL_MINUTES, DriveSyncMode.DEFAULT_INTERVAL_MINUTES)
        )
    )
    val driveSyncIntervalMinutes: StateFlow<Int> = _driveSyncIntervalMinutes.asStateFlow()

    private val _messageDetectionMode = MutableStateFlow(
        MessageDetectionMode.fromPref(
            prefs.getString(KEY_MESSAGE_DETECTION_MODE, MessageDetectionMode.BATTERY_SAVER.prefValue)
        )
    )
    val messageDetectionMode: StateFlow<MessageDetectionMode> = _messageDetectionMode.asStateFlow()

    private val _messageDetectionIntervalMinutes = MutableStateFlow(
        MessageDetectionMode.normalizeIntervalMinutes(
            prefs.getInt(KEY_MESSAGE_DETECTION_INTERVAL_MINUTES, MessageDetectionMode.DEFAULT_INTERVAL_MINUTES)
        )
    )
    val messageDetectionIntervalMinutes: StateFlow<Int> = _messageDetectionIntervalMinutes.asStateFlow()

    private val _instantMessageDetection = MutableStateFlow(
        _messageDetectionMode.value == MessageDetectionMode.INSTANT
    )
    val instantMessageDetection: StateFlow<Boolean> = _instantMessageDetection.asStateFlow()

    private val _isCharging = MutableStateFlow(isDeviceCharging())
    val isCharging: StateFlow<Boolean> = _isCharging.asStateFlow()

    private val _queuedSyncCount = MutableStateFlow(0)
    val queuedSyncCount: StateFlow<Int> = _queuedSyncCount.asStateFlow()

    private val _trackedGroups = MutableStateFlow<List<String>>(emptyList())
    val trackedGroups: StateFlow<List<String>> = _trackedGroups.asStateFlow()

    @Volatile
    private var cachedTrackedGroupIndex = NotificationParser.TrackedGroupIndex.EMPTY
    @Volatile
    private var cachedTrackedGroupConfigsRef: Map<String, TrackedGroupConfig>? = null

    @Volatile
    private var cachedUnenrichedContactMapRef: Map<String, List<CapturedMessage>>? = null

    @Volatile
    private var cachedUnenrichedContactNames: Set<String> = emptySet()

    /**
     * O(1) volatile lookup returning the pre-indexed tracked-group whitelist including
     * unambiguous displayName/folderName aliases so renamed groups always capture reliably.
     * Rebuilds only when `_trackedGroups.value` or `_groupConfigs.value` reference changes.
     */
    fun getTrackedGroupIndex(): NotificationParser.TrackedGroupIndex {
        val current = _trackedGroups.value
        val currentConfigs = _groupConfigs.value
        val cached = cachedTrackedGroupIndex
        if (cached.trackedGroups === current && cachedTrackedGroupConfigsRef === currentConfigs) {
            return cached
        }
        val aliasesByGroup = HashMap<String, List<String>>(current.size)
        for (group in current) {
            val cfg = currentConfigs[group] ?: continue
            val aliases = buildList(2) {
                val disp = cfg.displayName.trim()
                if (disp.isNotBlank() && !disp.equals(group, ignoreCase = true)) {
                    add(disp)
                }
            }
            if (aliases.isNotEmpty()) {
                aliasesByGroup[group] = aliases
            }
        }
        val rebuilt = NotificationParser.TrackedGroupIndex.build(current, aliasesByGroup)
        cachedTrackedGroupIndex = rebuilt
        cachedTrackedGroupConfigsRef = currentConfigs
        return rebuilt
    }

    /**
     * O(1) cached check for whether any stored shared contact card is missing a phone number,
     * keeping passive Accessibility overlay inspection zero-cost in normal operation.
     */
    fun hasUnenrichedContactCards(): Boolean = getUnenrichedContactCardNames().isNotEmpty()

    fun getUnenrichedContactCardNames(): Set<String> {
        val current = _messagesByGroup.value
        if (cachedUnenrichedContactMapRef === current) {
            return cachedUnenrichedContactNames
        }
        val names = LinkedHashSet<String>()
        for (list in current.values) {
            for (msg in list) {
                if (msg.isDeleted) continue
                if (!NotificationParser.isContactCardText(msg.messageText)) continue
                if (HtmlGenerator.extractContactPhones(msg.messageText).isNotEmpty()) continue
                com.veltz_org.wadrivesync.util.ContactsLookupHelper.extractContactDisplayName(msg.messageText)
                    ?.let { names.add(it) }
            }
        }
        val frozen = if (names.isEmpty()) emptySet() else names.toSet()
        cachedUnenrichedContactNames = frozen
        cachedUnenrichedContactMapRef = current
        return frozen
    }

    fun backfillContactCardPhoneByNameAsync(contactName: String, phones: List<String>) {
        val targetNorm = com.veltz_org.wadrivesync.util.ContactsLookupHelper.normalizeContactNameKey(contactName)
        if (targetNorm.isBlank() || phones.isEmpty()) return
        scope.launch {
            val touchedGroups = LinkedHashSet<String>()
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                val currentMap = _messagesByGroup.value
                val updatedMap = LinkedHashMap<String, List<CapturedMessage>>(currentMap.size)
                var changed = false
                for ((groupKey, list) in currentMap) {
                    var groupChanged = false
                    val updatedList = list.map { msg ->
                        if (msg.isDeleted || !NotificationParser.isContactCardText(msg.messageText)) {
                            msg
                        } else if (HtmlGenerator.extractContactPhones(msg.messageText).isNotEmpty()) {
                            msg
                        } else {
                            val cardName = com.veltz_org.wadrivesync.util.ContactsLookupHelper.extractContactDisplayName(msg.messageText)
                            if (cardName != null &&
                                com.veltz_org.wadrivesync.util.ContactsLookupHelper.normalizeContactNameKey(cardName) == targetNorm
                            ) {
                                val base = NotificationParser.formatContactCardText(msg.messageText) ?: msg.messageText
                                val enriched = NotificationParser.mergeContactPhonesIfMissing(base, phones)
                                if (enriched != msg.messageText) {
                                    groupChanged = true
                                    changed = true
                                    msg.copy(messageText = enriched)
                                } else {
                                    msg
                                }
                            } else {
                                msg
                            }
                        }
                    }
                    updatedMap[groupKey] = updatedList
                    if (groupChanged) touchedGroups.add(groupKey)
                }
                if (changed && touchedGroups.isNotEmpty()) {
                    _messagesByGroup.value = updatedMap
                    _lastCapturedMessage.value = updatedMap.values.flatten().maxByOrNull { it.timestamp }
                    scheduleDebouncedLocalFlushLocked(touchedGroups)
                    logDiagnostic(
                        category = "CAPTURE/Contact",
                        detail = "Enriched shared contact \"$contactName\" from View Contact screen across ${touchedGroups.size} group(s)"
                    )
                }
            }
            if (touchedGroups.isNotEmpty()) {
                scheduleDebouncedDestinationSync(touchedGroups)
            }
        }
    }

    private val _groupConfigs = MutableStateFlow<Map<String, TrackedGroupConfig>>(emptyMap())
    val groupConfigs: StateFlow<Map<String, TrackedGroupConfig>> = _groupConfigs.asStateFlow()

    private val _messagesByGroup = MutableStateFlow<Map<String, List<CapturedMessage>>>(emptyMap())
    val messagesByGroup: StateFlow<Map<String, List<CapturedMessage>>> = _messagesByGroup.asStateFlow()

    private val _lastCapturedMessage = MutableStateFlow<CapturedMessage?>(null)
    val lastCapturedMessage: StateFlow<CapturedMessage?> = _lastCapturedMessage.asStateFlow()

    private val liveUpdateBus = LiveMessageEventBus()
    val messageUpdates: SharedFlow<MessageUpdateEvent> = liveUpdateBus.events

    private val _lastNotificationDiagnostic = MutableStateFlow<String?>(null)
    val lastNotificationDiagnostic: StateFlow<String?> = _lastNotificationDiagnostic.asStateFlow()

    private val _diagnosticEvents = MutableStateFlow<List<String>>(emptyList())
    val diagnosticEvents: StateFlow<List<String>> = _diagnosticEvents.asStateFlow()
    private val diagnosticLock = Any()
    private var diagnosticPersistJob: Job? = null

    private val _lastSeenWhatsAppTitle = MutableStateFlow<String?>(null)
    val lastSeenWhatsAppTitle: StateFlow<String?> = _lastSeenWhatsAppTitle.asStateFlow()

    private val _recentObservedChatTitles = MutableStateFlow<List<String>>(emptyList())
    val recentObservedChatTitles: StateFlow<List<String>> = _recentObservedChatTitles.asStateFlow()

    private val _isWhatsAppWebLinked = MutableStateFlow(false)
    val isWhatsAppWebLinked: StateFlow<Boolean> = _isWhatsAppWebLinked.asStateFlow()

    private val _whatsAppWebActiveChat = MutableStateFlow<String?>(null)
    val whatsAppWebActiveChat: StateFlow<String?> = _whatsAppWebActiveChat.asStateFlow()

    private val _whatsAppWebStatusLabel = MutableStateFlow("Not linked")
    val whatsAppWebStatusLabel: StateFlow<String> = _whatsAppWebStatusLabel.asStateFlow()

    fun updateWhatsAppWebStatus(loggedIn: Boolean, activeChat: String?) {
        _isWhatsAppWebLinked.value = loggedIn
        val cleanActive = activeChat?.trim()?.takeIf { it.isNotEmpty() }
        _whatsAppWebActiveChat.value = if (loggedIn) cleanActive else null
        _whatsAppWebStatusLabel.value = when {
            !loggedIn -> "Scan QR or link by phone"
            cleanActive != null -> "Connected · $cleanActive"
            else -> "Connected"
        }
        if (loggedIn) {
            KeepAliveForegroundService.ensureRunningIfNeeded(appContext, "wa_web_linked")
        }
    }

    fun updateWhatsAppWebSyncState(syncing: Boolean, currentGroup: String?, lastSyncMs: Long) {
        if (!_isWhatsAppWebLinked.value) {
            _isWhatsAppWebLinked.value = true
        }
        val cleanGroup = currentGroup?.trim()?.takeIf { it.isNotEmpty() }
        val timeText = java.time.Instant.ofEpochMilli(lastSyncMs)
            .atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.US))
        _whatsAppWebStatusLabel.value = when {
            syncing && cleanGroup != null -> "Syncing $cleanGroup…"
            syncing -> "Syncing tracked chats…"
            cleanGroup != null -> "Synced $cleanGroup · $timeText"
            else -> "Connected · $timeText"
        }
    }

    /**
     * Binds an immutable WhatsApp Chat JID (`@g.us` / `@c.us`) to a tracked group.
     * If a previously bound group was renamed on WhatsApp, updates `whatsappTitle` in place
     * while preserving its Drive `folderName` so sync never breaks or duplicates folders.
     */
    fun bindGroupChatJid(observedTitle: String, chatJid: String) {
        val cleanTitle = NotificationParser.cleanTitle(observedTitle)
        val cleanJid = chatJid.trim()
        if (cleanTitle.isBlank() || cleanJid.isBlank()) return
        scope.launch {
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                val configs = _groupConfigs.value.toMutableMap()
                val byJidEntry = configs.entries.firstOrNull { it.value.chatJid.equals(cleanJid, ignoreCase = true) }
                if (byJidEntry != null) {
                    val existingCfg = byJidEntry.value
                    if (!existingCfg.whatsappTitle.equals(cleanTitle, ignoreCase = true)) {
                        val oldTitle = existingCfg.whatsappTitle
                        val renamedCfg = existingCfg.copy(
                            whatsappTitle = cleanTitle,
                            displayName = if (existingCfg.displayName == oldTitle) cleanTitle else existingCfg.displayName
                        )
                        configs.remove(oldTitle)
                        configs[cleanTitle] = renamedCfg
                        val updatedGroups = _trackedGroups.value.map { if (it == oldTitle) cleanTitle else it }
                        val msgs = _messagesByGroup.value.toMutableMap()
                        val oldMsgs = msgs.remove(oldTitle)
                        if (oldMsgs != null) {
                            msgs[cleanTitle] = oldMsgs.map { it.copy(groupName = cleanTitle) }
                            _messagesByGroup.value = msgs
                        }
                        _trackedGroups.value = updatedGroups
                        _groupConfigs.value = configs
                        saveTrackedGroupsToPrefs(updatedGroups)
                        saveGroupConfigsToPrefs(configs)
                        persistStateToFile(updatedGroups, _messagesByGroup.value, currentConfigsList(updatedGroups))
                    }
                    return@withLock
                }
                val matchedTitle = NotificationParser.matchTrackedGroup(cleanTitle, _trackedGroups.value) ?: return@withLock
                val cfg = configs[matchedTitle] ?: return@withLock
                if (cfg.chatJid.isNullOrBlank()) {
                    configs[matchedTitle] = cfg.copy(chatJid = cleanJid)
                    _groupConfigs.value = configs
                    saveGroupConfigsToPrefs(configs)
                }
            }
        }
    }

    private val _githubToken = MutableStateFlow("")
    val githubToken: StateFlow<String> = _githubToken.asStateFlow()

    private val _webAppUrl = MutableStateFlow(DriveLinkerScript.DEFAULT_WEB_APP_URL)
    val webAppUrl: StateFlow<String> = _webAppUrl.asStateFlow()

    private val _appsScriptUpdateAvailable = MutableStateFlow(false)
    val appsScriptUpdateAvailable: StateFlow<Boolean> = _appsScriptUpdateAvailable.asStateFlow()

    private val _appsScriptStatusLabel = MutableStateFlow("Not connected")
    val appsScriptStatusLabel: StateFlow<String> = _appsScriptStatusLabel.asStateFlow()

    @Volatile
    private var lastObservedDeployedScriptVersion: String? = null
    @Volatile
    private var lastObservedScriptVerificationStatus: DriveLinkerScript.ScriptVerificationStatus? = null

    private val _preferInAppViewer = MutableStateFlow(
        prefs.getBoolean(KEY_PREFER_IN_APP_VIEWER, true)
    )
    val preferInAppViewer: StateFlow<Boolean> = _preferInAppViewer.asStateFlow()

    private val _appThemeMode = MutableStateFlow(
        AppThemeMode.fromPref(prefs.getString(KEY_APP_THEME_MODE, AppThemeMode.SYSTEM.prefValue))
    )
    val appThemeMode: StateFlow<AppThemeMode> = _appThemeMode.asStateFlow()

    private val _appAccentPreset = MutableStateFlow(
        run {
            val rawPreset = prefs.getString(KEY_APP_ACCENT_PRESET, AppAccentPreset.DEFAULT.prefValue)
            val parsed = AppAccentPreset.fromPref(rawPreset)
            val legacyBw = prefs.getBoolean("bw_outlines", false)
            if (rawPreset.equals("black_white", ignoreCase = true) || (parsed == AppAccentPreset.DEFAULT && legacyBw)) {
                prefs.edit()
                    .putString(KEY_APP_ACCENT_PRESET, AppAccentPreset.WHATSAPP.prefValue)
                    .remove("bw_outlines")
                    .apply()
                AppAccentPreset.WHATSAPP
            } else {
                if (prefs.contains("bw_outlines")) {
                    prefs.edit().remove("bw_outlines").apply()
                }
                parsed
            }
        }
    )
    val appAccentPreset: StateFlow<AppAccentPreset> = _appAccentPreset.asStateFlow()

    private val _pureBlackOled = MutableStateFlow(
        prefs.getBoolean(KEY_PURE_BLACK_OLED, false)
    )
    val pureBlackOled: StateFlow<Boolean> = _pureBlackOled.asStateFlow()

    private val _syncThemeToDrive = MutableStateFlow(
        prefs.getBoolean(KEY_SYNC_THEME_TO_DRIVE, true)
    )
    val syncThemeToDrive: StateFlow<Boolean> = _syncThemeToDrive.asStateFlow()

    private val _customAccentHex = MutableStateFlow(
        AppearanceConfig.normalizeCustomAccentHex(prefs.getString(KEY_CUSTOM_ACCENT_HEX, null))
    )
    val customAccentHex: StateFlow<String?> = _customAccentHex.asStateFlow()

    private val _customBackgroundHex = MutableStateFlow(
        AppearanceConfig.normalizeCustomAccentHex(prefs.getString(KEY_CUSTOM_BACKGROUND_HEX, null))
    )
    val customBackgroundHex: StateFlow<String?> = _customBackgroundHex.asStateFlow()

    private val _customCardHex = MutableStateFlow(
        AppearanceConfig.normalizeCustomAccentHex(prefs.getString(KEY_CUSTOM_CARD_HEX, null))
    )
    val customCardHex: StateFlow<String?> = _customCardHex.asStateFlow()

    private val _customTextHex = MutableStateFlow(
        AppearanceConfig.normalizeCustomAccentHex(prefs.getString(KEY_CUSTOM_TEXT_HEX, null))
    )
    val customTextHex: StateFlow<String?> = _customTextHex.asStateFlow()

    private val _appDensity = MutableStateFlow(
        AppDensity.fromPref(prefs.getString(KEY_APP_DENSITY, AppDensity.COMFORTABLE.prefValue))
    )
    val appDensity: StateFlow<AppDensity> = _appDensity.asStateFlow()

    private val _appFontScale = MutableStateFlow(
        AppFontScale.fromPref(prefs.getString(KEY_APP_FONT_SCALE, AppFontScale.NORMAL.prefValue))
    )
    val appFontScale: StateFlow<AppFontScale> = _appFontScale.asStateFlow()

    private val _useSystemFont = MutableStateFlow(
        prefs.getBoolean(KEY_USE_SYSTEM_FONT, false)
    )
    val useSystemFont: StateFlow<Boolean> = _useSystemFont.asStateFlow()

    private val _appBubbleStyle = MutableStateFlow(
        AppBubbleStyle.fromPref(prefs.getString(KEY_APP_BUBBLE_STYLE, AppBubbleStyle.ROUNDED.prefValue))
    )
    val appBubbleStyle: StateFlow<AppBubbleStyle> = _appBubbleStyle.asStateFlow()

    private val _appTimeFormat = MutableStateFlow(
        AppTimeFormat.fromPref(prefs.getString(KEY_APP_TIME_FORMAT, AppTimeFormat.HOUR_24.prefValue))
    )
    val appTimeFormat: StateFlow<AppTimeFormat> = _appTimeFormat.asStateFlow()

    private val _appDateFormat = MutableStateFlow(
        AppDateFormat.fromPref(prefs.getString(KEY_APP_DATE_FORMAT, AppDateFormat.DMY.prefValue))
    )
    val appDateFormat: StateFlow<AppDateFormat> = _appDateFormat.asStateFlow()

    private val _showMediaPreviews = MutableStateFlow(
        prefs.getBoolean(KEY_SHOW_MEDIA_PREVIEWS, true)
    )
    val showMediaPreviews: StateFlow<Boolean> = _showMediaPreviews.asStateFlow()

    private val _showLinkPreviews = MutableStateFlow(
        prefs.getBoolean(KEY_SHOW_LINK_PREVIEWS, true)
    )
    val showLinkPreviews: StateFlow<Boolean> = _showLinkPreviews.asStateFlow()

    private val _customArchiveTitle = MutableStateFlow(
        AppearanceConfig.sanitizeArchiveTitle(prefs.getString(KEY_CUSTOM_ARCHIVE_TITLE, ""))
    )
    val customArchiveTitle: StateFlow<String> = _customArchiveTitle.asStateFlow()

    private val _appearanceConfig = MutableStateFlow(currentAppearanceConfig())
    val appearanceConfig: StateFlow<AppearanceConfig> = _appearanceConfig.asStateFlow()

    @Volatile
    private var lastLocalHtmlAppearanceSig: String = currentAppearanceSignature()

    @Volatile
    private var lastSyncedAppearanceSig: String = prefs.getString(KEY_LAST_SYNCED_APPEARANCE_SIG, null)
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?: currentDriveAppearanceSignature().also { initialSig ->
            prefs.edit().putString(KEY_LAST_SYNCED_APPEARANCE_SIG, initialSig).apply()
        }

    @Volatile
    private var pendingAppearanceOnlySync: Boolean = false

    private var themeLocalRefreshJob: Job? = null

    private val _lastHtmlSyncSucceeded = MutableStateFlow<Boolean?>(null)
    val lastHtmlSyncSucceeded: StateFlow<Boolean?> = _lastHtmlSyncSucceeded.asStateFlow()

    private val _htmlSyncVersion = MutableStateFlow(0)
    val htmlSyncVersion: StateFlow<Int> = _htmlSyncVersion.asStateFlow()

    private val _isSyncingFolder = MutableStateFlow(false)
    val isSyncingFolder: StateFlow<Boolean> = _isSyncingFolder.asStateFlow()

    private val _syncingGroups = MutableStateFlow<Set<String>>(emptySet())
    val syncingGroups: StateFlow<Set<String>> = _syncingGroups.asStateFlow()

    private val _dirtySyncGroups = MutableStateFlow<Set<String>>(emptySet())
    val dirtySyncGroups: StateFlow<Set<String>> = _dirtySyncGroups.asStateFlow()

    private val _syncProgress = MutableStateFlow(SyncProgressState())
    val syncProgress: StateFlow<SyncProgressState> = _syncProgress.asStateFlow()

    private val _lastFolderSyncTime = MutableStateFlow(FolderSyncManager.getLastSyncTime(appContext))
    val lastFolderSyncTime: StateFlow<Long> = _lastFolderSyncTime.asStateFlow()

    private val _lastSyncedGroupName = MutableStateFlow(
        prefs.getString(KEY_LAST_SYNCED_GROUP_NAME, null)?.trim()?.takeIf { it.isNotBlank() }
    )
    val lastSyncedGroupName: StateFlow<String?> = _lastSyncedGroupName.asStateFlow()

    private val _syncCooldownUntilMs = MutableStateFlow(
        clampPersistedCooldownUntilMs(
            persistedUntilMs = prefs.getLong(KEY_SYNC_COOLDOWN_UNTIL_MS, 0L),
            nowMs = System.currentTimeMillis()
        )
    )
    val syncCooldownUntilMs: StateFlow<Long> = _syncCooldownUntilMs.asStateFlow()

    private val _lastSyncSummary = MutableStateFlow<SyncRunSummary?>(null)
    val lastSyncSummary: StateFlow<SyncRunSummary?> = _lastSyncSummary.asStateFlow()

    private val cooldownDeferredLock = Any()
    private var cooldownDeferredJob: Job? = null
    private var cooldownDeferredPendingManual: Boolean = false
    private var cooldownDeferredPendingFull: Boolean = false
    private val lastSyncedGroupSignaturesLock = Any()
    private var lastSyncedGroupSignaturesTreeUri: String? = null
    private val lastSyncedGroupSignatures = LinkedHashMap<String, String>()

    fun getRemainingSyncCooldownMs(nowMs: Long = System.currentTimeMillis()): Long {
        val untilMs = _syncCooldownUntilMs.value
        val remaining = computeRemainingCooldownMs(untilMs, nowMs)
        if (remaining == 0L && untilMs > 0L) {
            _syncCooldownUntilMs.value = 0L
        }
        return remaining
    }

    fun getRemainingSyncCooldownSeconds(nowMs: Long = System.currentTimeMillis()): Int =
        computeRemainingCooldownSeconds(_syncCooldownUntilMs.value, nowMs)

    fun isSyncCooldownActive(nowMs: Long = System.currentTimeMillis()): Boolean =
        getRemainingSyncCooldownMs(nowMs) > 0L

    private fun armHardSyncCooldown(nowMs: Long = System.currentTimeMillis()): Long {
        val untilMs = computeNextCooldownUntilMs(nowMs, HARD_SYNC_COOLDOWN_MS)
        _syncCooldownUntilMs.value = untilMs
        prefs.edit().putLong(KEY_SYNC_COOLDOWN_UNTIL_MS, untilMs).apply()
        return untilMs
    }

    private fun scheduleCooldownDeferredFlush(
        remainingMs: Long,
        isManualTrigger: Boolean,
        forceFull: Boolean
    ) {
        if (remainingMs <= 0L) return
        val shouldRunAfterCooldown = isManualTrigger || canUploadNow(force = false, reason = "cooldownDeferred")
        if (!shouldRunAfterCooldown) {
            rescheduleChargingWorkIfPending()
            return
        }
        synchronized(cooldownDeferredLock) {
            cooldownDeferredPendingManual = cooldownDeferredPendingManual || isManualTrigger
            cooldownDeferredPendingFull = cooldownDeferredPendingFull || forceFull
            if (cooldownDeferredJob?.isActive == true) {
                return
            }
            val delayWaitMs = remainingMs + 250L
            cooldownDeferredJob = driveSyncScope.launch {
                try {
                    delay(delayWaitMs)
                    val (runManual, runFull) = synchronized(cooldownDeferredLock) {
                        val m = cooldownDeferredPendingManual
                        val f = cooldownDeferredPendingFull
                        cooldownDeferredPendingManual = false
                        cooldownDeferredPendingFull = false
                        m to f
                    }
                    if (!hasPendingSyncWork() && !runFull) return@launch
                    if (!runManual && !canUploadNow(force = false, reason = "cooldownExpired")) {
                        rescheduleChargingWorkIfPending()
                        return@launch
                    }
                    if (!isNetworkConnected()) {
                        runCatching { FolderSyncWorker.triggerImmediateSync(appContext, forceFull = runFull, isManual = runManual) }
                        return@launch
                    }
                    syncToDestinationFolderSuspend(
                        forceFullSync = runFull,
                        skipIfCleanAndRecent = false,
                        isManualUserTrigger = runManual
                    )
                } finally {
                    synchronized(cooldownDeferredLock) {
                        cooldownDeferredJob = null
                    }
                }
            }
        }
    }

    private fun handleSyncCooldownGate(
        reason: String,
        dirtyGroupsToPreserve: Collection<String> = emptyList(),
        isFullSmartSync: Boolean = false,
        isManualTrigger: Boolean = false
    ): Boolean {
        val remainingMs = getRemainingSyncCooldownMs()
        if (remainingMs <= 0L) return false
        val remainingSec = ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
        if (dirtyGroupsToPreserve.isNotEmpty() || isFullSmartSync) {
            val enabledToPreserve = filterSyncEnabledGroups(
                candidateGroups = dirtyGroupsToPreserve,
                configs = _groupConfigs.value,
                trackedGroups = _trackedGroups.value
            )
            synchronized(pendingSyncLock) {
                if (isFullSmartSync) pendingFullSync = true
                pendingDirtyGroups.addAll(enabledToPreserve)
                pendingIndexOnlySync = true
                if (pendingQueuedItemCount <= 0) {
                    pendingQueuedItemCount = maxOf(enabledToPreserve.size, 1)
                }
                persistPendingSyncFlagsLocked()
            }
        }
        _lastSyncSummary.value = SyncRunSummary(
            isFullSmartSync = isFullSmartSync,
            deferredByCooldown = true,
            cooldownRemainingSeconds = remainingSec,
            reason = "Cooldown active (${remainingSec}s remaining) — queued cleanly"
        )
        logDiagnostic(
            category = "DRIVE",
            detail = "Sync deferred by 60s hard cooldown (${remainingSec}s remaining, trigger=$reason)",
            deduplicateTopRepeated = true
        )
        scheduleCooldownDeferredFlush(
            remainingMs = remainingMs,
            isManualTrigger = isManualTrigger,
            forceFull = isFullSmartSync
        )
        return true
    }

    private fun loadLastSyncedGroupSignaturesForCurrentTreeLocked(): MutableMap<String, String> {
        val currentTree = FolderSyncManager.getPersistedTreeUri(appContext)?.toString().orEmpty()
        if (currentTree.isBlank()) {
            lastSyncedGroupSignatures.clear()
            lastSyncedGroupSignaturesTreeUri = null
            return lastSyncedGroupSignatures
        }
        if (lastSyncedGroupSignaturesTreeUri == currentTree && lastSyncedGroupSignatures.isNotEmpty()) {
            return lastSyncedGroupSignatures
        }
        lastSyncedGroupSignatures.clear()
        val savedTree = prefs.getString(KEY_LAST_SYNCED_SIGNATURES_TREE_URI, null).orEmpty()
        if (savedTree == currentTree) {
            val rawJson = prefs.getString(KEY_LAST_SYNCED_GROUP_SIGNATURES_JSON, null)
            if (!rawJson.isNullOrBlank()) {
                runCatching {
                    val obj = JSONObject(rawJson)
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = obj.optString(k, "").trim()
                        if (k.isNotBlank() && v.isNotBlank()) {
                            lastSyncedGroupSignatures[k] = v
                        }
                    }
                }
            }
        } else {
            prefs.edit()
                .putString(KEY_LAST_SYNCED_SIGNATURES_TREE_URI, currentTree)
                .remove(KEY_LAST_SYNCED_GROUP_SIGNATURES_JSON)
                .apply()
        }
        lastSyncedGroupSignaturesTreeUri = currentTree
        return lastSyncedGroupSignatures
    }

    private fun persistLastSyncedGroupSignaturesLocked() {
        val currentTree = FolderSyncManager.getPersistedTreeUri(appContext)?.toString().orEmpty()
        if (currentTree.isBlank()) return
        val obj = JSONObject()
        for ((k, v) in lastSyncedGroupSignatures) {
            if (k.isNotBlank() && v.isNotBlank()) {
                obj.put(k, v)
            }
        }
        prefs.edit()
            .putString(KEY_LAST_SYNCED_SIGNATURES_TREE_URI, currentTree)
            .putString(KEY_LAST_SYNCED_GROUP_SIGNATURES_JSON, obj.toString())
            .apply()
    }

    private val chatSyncCursorsLock = Any()
    private val chatSyncCursors = LinkedHashMap<String, ChatSyncCursor>()
    private var chatSyncCursorsTreeUri: String? = null

    private fun loadChatSyncCursorsForCurrentTreeLocked(): LinkedHashMap<String, ChatSyncCursor> {
        val currentTree = FolderSyncManager.getPersistedTreeUri(appContext)?.toString().orEmpty()
        if (currentTree.isBlank()) {
            chatSyncCursors.clear()
            chatSyncCursorsTreeUri = null
            return chatSyncCursors
        }
        if (chatSyncCursorsTreeUri == currentTree && chatSyncCursors.isNotEmpty()) {
            return chatSyncCursors
        }
        chatSyncCursors.clear()
        val savedTree = prefs.getString(KEY_LAST_SYNCED_SIGNATURES_TREE_URI, null).orEmpty()
        if (savedTree == currentTree) {
            val rawJson = prefs.getString(KEY_CHAT_SYNC_CURSORS_JSON, null)
            if (!rawJson.isNullOrBlank()) {
                runCatching {
                    val obj = JSONObject(rawJson)
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val item = obj.optJSONObject(k) ?: continue
                        if (k.isNotBlank()) {
                            chatSyncCursors[k] = ChatSyncCursor(
                                lastSyncedTimestampMs = item.optLong("ts", 0L),
                                lastSyncedContentHash = item.optString("hash", ""),
                                lastSyncedMessageCount = item.optInt("count", 0),
                                lastConfirmedDriveFileId = item.optString("fid", "").takeIf { it.isNotBlank() },
                                lastSyncedAtMs = item.optLong("at", 0L)
                            )
                        }
                    }
                }
            }
        } else {
            prefs.edit().remove(KEY_CHAT_SYNC_CURSORS_JSON).apply()
        }
        chatSyncCursorsTreeUri = currentTree
        return chatSyncCursors
    }

    private fun recordConfirmedChatSyncCursors(
        syncedGroups: Collection<String>,
        messagesByGroup: Map<String, List<CapturedMessage>>,
        folderNamesByGroup: Map<String, String>,
        confirmedFileIdsByDrivePath: Map<String, String>
    ) {
        if (syncedGroups.isEmpty()) return
        val nowMs = System.currentTimeMillis()
        synchronized(chatSyncCursorsLock) {
            val map = loadChatSyncCursorsForCurrentTreeLocked()
            val currentTree = FolderSyncManager.getPersistedTreeUri(appContext)?.toString().orEmpty()
            if (currentTree.isBlank()) return
            for (group in syncedGroups) {
                val msgs = messagesByGroup[group].orEmpty()
                val latestTs = msgs.maxOfOrNull { it.timestamp } ?: 0L
                val safeFolder = folderNamesByGroup[group]?.takeIf { it.isNotBlank() }
                    ?: HtmlGenerator.sanitizeFolderName(group)
                val htmlPath = "$safeFolder/${HtmlStorageWriter.MESSAGES_FILE_NAME}"
                val confirmedFid = confirmedFileIdsByDrivePath[htmlPath] ?: map[group]?.lastConfirmedDriveFileId
                val contentHash = computeChatCursorContentHash(group, msgs)
                map[group] = ChatSyncCursor(
                    lastSyncedTimestampMs = latestTs,
                    lastSyncedContentHash = contentHash,
                    lastSyncedMessageCount = msgs.size,
                    lastConfirmedDriveFileId = confirmedFid,
                    lastSyncedAtMs = nowMs
                )
            }
            val obj = JSONObject()
            for ((k, c) in map) {
                obj.put(
                    k,
                    JSONObject().apply {
                        put("ts", c.lastSyncedTimestampMs)
                        put("hash", c.lastSyncedContentHash)
                        put("count", c.lastSyncedMessageCount)
                        if (!c.lastConfirmedDriveFileId.isNullOrBlank()) put("fid", c.lastConfirmedDriveFileId)
                        put("at", c.lastSyncedAtMs)
                    }
                )
            }
            prefs.edit()
                .putString(KEY_LAST_SYNCED_SIGNATURES_TREE_URI, currentTree)
                .putString(KEY_CHAT_SYNC_CURSORS_JSON, obj.toString())
                .apply()
        }
    }

    fun buildThreeWayReconciliationReport(): ThreeWayReconciliationReport {
        val battery = queryBatteryPowerSnapshot()
        val thermal = MediaSyncHelper.isThermalThrottled(appContext, isCharging = battery.isCharging)
        val dirtySnapshot = synchronized(pendingSyncLock) { pendingDirtyGroups.toSet() }
        val cursorsSnapshot = synchronized(chatSyncCursorsLock) {
            loadChatSyncCursorsForCurrentTreeLocked().toMap()
        }
        return computeThreeWayReconciliation(
            trackedGroups = _trackedGroups.value,
            messagesByGroup = _messagesByGroup.value,
            configs = _groupConfigs.value,
            cursorsByGroup = cursorsSnapshot,
            pendingDirtyGroups = dirtySnapshot,
            batterySnapshot = battery,
            thermalThrottled = thermal,
            appInForeground = appInForeground
        )
    }

    private fun recordSyncedGroupSignatures(
        syncedGroups: Collection<String>,
        signaturesByGroup: Map<String, String>
    ) {
        if (syncedGroups.isEmpty()) return
        synchronized(lastSyncedGroupSignaturesLock) {
            val map = loadLastSyncedGroupSignaturesForCurrentTreeLocked()
            for (g in syncedGroups) {
                val sig = signaturesByGroup[g] ?: continue
                map[g] = sig
            }
            persistLastSyncedGroupSignaturesLocked()
        }
    }

    private fun invalidateSyncedGroupSignatures(groups: Collection<String>) {
        if (groups.isEmpty()) return
        synchronized(lastSyncedGroupSignaturesLock) {
            val map = loadLastSyncedGroupSignaturesForCurrentTreeLocked()
            var changed = false
            for (g in groups) {
                if (map.remove(g) != null) changed = true
                val norm = NotificationParser.normalizeGroupKey(g)
                if (norm.isNotBlank()) {
                    val removed = map.keys.removeAll { NotificationParser.normalizeGroupKey(it) == norm }
                    if (removed) changed = true
                }
            }
            if (changed) {
                persistLastSyncedGroupSignaturesLocked()
            }
        }
    }

    private fun buildCurrentGroupSignatures(
        snapshot: SyncSnapshot,
        appearanceDriveSig: String
    ): Map<String, String> {
        val result = LinkedHashMap<String, String>(snapshot.trackedGroups.size)
        for (groupName in snapshot.trackedGroups) {
            result[groupName] = computeGroupSyncSignature(
                groupName = groupName,
                displayName = snapshot.displayNamesByGroup[groupName] ?: groupName,
                folderName = snapshot.folderNamesByGroup[groupName] ?: HtmlGenerator.sanitizeFolderName(groupName),
                driveLink = snapshot.driveLinksByGroup[groupName].orEmpty(),
                pinnedMessage = snapshot.pinnedMessagesByGroup[groupName],
                isIncognito = snapshot.incognitoByGroup[groupName] == true,
                filters = snapshot.filtersByGroup[groupName] ?: GroupFilterConfig.NONE,
                customAccentHex = snapshot.accentHexByGroup[groupName],
                appearanceDriveSignature = appearanceDriveSig,
                messages = snapshot.messagesByGroup[groupName].orEmpty()
            )
        }
        return result
    }

    private val verifiedGroupByConversationKey = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile
    private var appInForeground: Boolean = false
    @Volatile
    private var activeHtmlReaderTarget: String? = null

    fun isAppInForeground(): Boolean = appInForeground

    fun setAppInForeground(inForeground: Boolean) {
        val wasForeground = appInForeground
        appInForeground = inForeground
        if (inForeground) {
            _isCharging.value = isDeviceCharging()
            if (!wasForeground) {
                drainPendingEventsAndRefreshIfNeededAsync()
            }
        } else {
            // Release decoded thumbnail/avatar bitmap caches immediately when UI is no longer visible.
            runCatching { com.veltz_org.wadrivesync.ui.components.AsyncImageBitmapCache.clear() }
        }
    }

    fun setActiveHtmlReaderTarget(target: String?) {
        activeHtmlReaderTarget = target?.trim()?.takeIf { it.isNotBlank() }
    }

    fun updateActiveHtmlReaderFromFile(file: File) {
        if (file.name.equals(HtmlStorageWriter.INDEX_FILE_NAME, ignoreCase = true)) {
            activeHtmlReaderTarget = "__index__"
            if (!file.exists()) {
                ensureIndexHtmlUpToDateAsync()
            }
            return
        }
        val parentFolder = file.parentFile?.name?.trim().orEmpty()
        if (parentFolder.isBlank()) return
        val matchedConfig = _groupConfigs.value.values.firstOrNull { cfg ->
            cfg.folderName.equals(parentFolder, ignoreCase = true) ||
                HtmlGenerator.sanitizeFolderName(cfg.whatsappTitle).equals(parentFolder, ignoreCase = true)
        }
        val resolvedTarget = matchedConfig?.whatsappTitle ?: parentFolder
        activeHtmlReaderTarget = resolvedTarget
        if (!file.exists()) {
            ensureGroupHtmlUpToDateAsync(resolvedTarget)
        }
    }

    private fun drainPendingEventsAndRefreshIfNeededAsync() {
        scope.launch {
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                if (hasPendingLocalPersist || pendingLocalHtmlGroups.isNotEmpty() || htmlWriter.getPendingEventsFile().exists()) {
                    flushPendingLocalWritesLocked()
                }
            }
        }
    }

    @Volatile
    private var lastWakeCatchUpMs = 0L

    /**
     * Called upon screen wake, unlock, Doze exit, KeepAlive start, or 15-min watchdog tick.
     * Flushes any pending captured events, reconciles missed WhatsApp media/docs, and triggers due Drive syncs.
     */
    fun resumePendingWorkAfterWake(reason: String) {
        val now = System.currentTimeMillis()
        if (now - lastWakeCatchUpMs < 120_000L && !reason.startsWith("watchdog")) {
            return
        }
        val webLinked = _isWhatsAppWebLinked.value
        val hasLocalPending = hasPendingLocalPersist ||
            pendingLocalHtmlGroups.isNotEmpty() ||
            pendingUnattachedMediaMessagesById.isNotEmpty() ||
            pendingMediaHintByMsgId.isNotEmpty() ||
            _queuedSyncCount.value > 0
        if (webLinked && !hasLocalPending) {
            if (pendingEventsFileKnownEmpty) {
                return
            }
            if (!htmlWriter.getPendingEventsFile().exists()) {
                pendingEventsFileKnownEmpty = true
                return
            }
        }
        lastWakeCatchUpMs = now
        scope.launch {
            if (!KeepAliveForegroundService.isCurrentlyRunning()) {
                runCatching { KeepAliveForegroundService.ensureRunningIfNeeded(appContext, reason) }
            }
            var hadPendingLocal = false
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                if (hasPendingLocalPersist || pendingLocalHtmlGroups.isNotEmpty() || htmlWriter.getPendingEventsFile().exists()) {
                    flushPendingLocalWritesLocked()
                    hadPendingLocal = true
                }
                val needsMediaReconcile = hadPendingLocal ||
                    pendingUnattachedMediaMessagesById.isNotEmpty() ||
                    pendingMediaHintByMsgId.isNotEmpty()
                if (needsMediaReconcile && _trackedGroups.value.isNotEmpty()) {
                    runCatching { reconcilePendingDocumentsLocked() }
                    runCatching { reconcileRecentMediaLocked(includeAllUnlinkedMessages = false) }
                }
            }
            if (hadPendingLocal || _queuedSyncCount.value > 0 || hasPendingSyncWork()) {
                val chargingNow = isDeviceCharging()
                _isCharging.value = chargingNow
                if (chargingNow && hasPendingSyncWork() && !_isSyncingFolder.value && canUploadNow(force = false, reason = reason)) {
                    forceFlushPendingSyncQueue(reason)
                } else {
                    scheduleSyncForCurrentMode()
                }
            }
        }
    }

    private val _selectedFolderName = MutableStateFlow(FolderSyncManager.getPersistedFolderName(appContext))
    val selectedFolderName: StateFlow<String?> = _selectedFolderName.asStateFlow()

    private val _driveLinkerConnected = MutableStateFlow(FolderSyncManager.isDriveLinkerConnected(appContext))
    val driveLinkerConnected: StateFlow<Boolean> = _driveLinkerConnected.asStateFlow()

    private val _currentLocalDate = MutableStateFlow(LocalDate.now(ZoneId.systemDefault()))
    val currentLocalDate: StateFlow<LocalDate> = _currentLocalDate.asStateFlow()

    private val pendingMediaHintByMsgId = java.util.concurrent.ConcurrentHashMap<String, MediaCategory>()
    private val expectedMediaCountByMsgId = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val pendingUnattachedMediaMessagesById = java.util.concurrent.ConcurrentHashMap<String, CapturedMessage>()
    private val imageAlbumFollowUpLock = Any()
    private val pendingAlbumFollowUpGroups = LinkedHashSet<String>()
    private var imageAlbumFollowUpJob: Job? = null

    init {
        htmlWriter.groupConfigProvider = { groupName -> getConfigForGroup(groupName) }
        loadPendingSyncFlagsFromPrefs()
        registerPowerStateReceiver()
        registerDateChangeReceiver()
        _recentObservedChatTitles.value = readRecentChatTitlesFromPrefs()
        val initialPrefsGroups = readTrackedGroupsFromPrefs()
        if (initialPrefsGroups.isNotEmpty()) {
            _trackedGroups.value = initialPrefsGroups
        }
        val initialPrefsConfigs = readGroupConfigsFromPrefs()
        if (initialPrefsConfigs.isNotEmpty()) {
            _groupConfigs.value = initialPrefsConfigs
        }
        // Keep cold-start main thread ultra-fast: decrypt KeyStore secrets, diagnostics & message store on Dispatchers.IO!
        scope.launch {
            runCatching {
                val decryptedToken = AppUpdater.normalizeGithubToken(
                    com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.decryptSecretString(
                        prefs.getString(KEY_GITHUB_TOKEN, "")
                    )
                ) ?: ""
                if (decryptedToken.isNotEmpty() && _githubToken.value.isEmpty()) {
                    _githubToken.value = decryptedToken
                }
                val decryptedUrl = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.decryptSecretString(
                    prefs.getString(KEY_WEB_APP_URL, "")
                ).trim().ifBlank { DriveLinkerScript.DEFAULT_WEB_APP_URL }
                if (decryptedUrl != _webAppUrl.value) {
                    _webAppUrl.value = decryptedUrl
                }
                recomputeAppsScriptUpdateBadge()
            }
            loadDiagnosticEventsFromDisk()
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                restoreTrackedGroupsFromDocumentsLocked()
            }
            FolderSyncWorker.cancelLegacyPeriodicWork(appContext)
            KeepAliveForegroundService.ensureRunningIfNeeded(appContext, "repo_init")
            ServiceWatchdogWorker.schedule(appContext)
            if (isBatterySaverDeferring()) {
                FolderSyncWorker.cancelAllNonChargingWork(appContext)
                rescheduleChargingWorkIfPending()
            } else if (hasPendingSyncWork() && canUploadNow(force = false, reason = "repo_init")) {
                forceFlushPendingSyncQueue("repo_init")
            }
        }
    }

    fun markGroupPollRescanNeeded(groupName: String) {
        val norm = NotificationParser.normalizeGroupKey(groupName)
        if (norm.isBlank()) return
        synchronized(pollRescanNeededGroups) {
            pollRescanNeededGroups.add(norm)
        }
    }

    fun peekGroupPollRescanNeeded(groupName: String): Boolean {
        val norm = NotificationParser.normalizeGroupKey(groupName)
        if (norm.isBlank()) return false
        return synchronized(pollRescanNeededGroups) {
            pollRescanNeededGroups.contains(norm)
        }
    }

    fun clearGroupPollRescanNeeded(groupName: String) {
        val norm = NotificationParser.normalizeGroupKey(groupName)
        if (norm.isBlank()) return
        synchronized(pollRescanNeededGroups) {
            pollRescanNeededGroups.remove(norm)
        }
    }

    fun consumeLastSyncThermalPaused(): Boolean {
        val wasPaused = lastSyncThermalPaused
        lastSyncThermalPaused = false
        return wasPaused
    }

    fun ensureMediaObserverStarted() {
        // Purely event-driven battery mode: no persistent background FileObservers.
    }

    fun updateMediaObserverState() {
        // Purely event-driven battery mode: pending documents reconcile strictly on
        // message arrival, charger connect, app open, or manual sync.
    }

    private suspend fun reconcilePendingDocumentsOnce(): Boolean {
        val hasPending = synchronized(pendingDocumentsLock) {
            pendingDocumentsList.isNotEmpty()
        }
        if (!hasPending) return false
        return runCatching {
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                reconcilePendingDocumentsLocked()
            }
        }.getOrDefault(false)
    }

    private fun syncPendingDocumentsStateLocked(
        messagesByGroup: Map<String, List<CapturedMessage>>,
        additionalPrunedIds: Set<String> = emptySet()
    ): Boolean {
        val nowMs = System.currentTimeMillis()
        val maxAgeMs = 30L * 24 * 60 * 60_000L
        val msgById = HashMap<String, Pair<String, CapturedMessage>>()
        for ((groupName, msgs) in messagesByGroup) {
            for (msg in msgs) {
                msgById[msg.id] = groupName to msg
            }
        }
        var changed = false
        synchronized(pendingDocumentsLock) {
            val iterator = pendingDocumentsList.iterator()
            val byId = LinkedHashMap<String, PendingDocumentRecord>()
            while (iterator.hasNext()) {
                val rec = iterator.next()
                val found = msgById[rec.messageId]
                val msg = found?.second
                val shouldKeep = rec.messageId !in additionalPrunedIds &&
                    msg != null &&
                    !msg.isDeleted &&
                    msg.attachments.isEmpty() &&
                    (nowMs - rec.timestamp) <= maxAgeMs &&
                    MediaSyncHelper.shouldRenderAsDocumentCardWithoutAttachment(msg.messageText) != null
                if (!shouldKeep) {
                    changed = true
                } else {
                    byId[rec.messageId] = rec.copy(groupName = found!!.first)
                }
            }
            for ((groupName, msgs) in messagesByGroup) {
                for (msg in msgs) {
                    if (msg.isDeleted || msg.attachments.isNotEmpty()) continue
                    if ((nowMs - msg.timestamp) > maxAgeMs) continue
                    if (msg.id in additionalPrunedIds) continue
                    val meta = MediaSyncHelper.shouldRenderAsDocumentCardWithoutAttachment(msg.messageText) ?: continue
                    val record = PendingDocumentRecord(
                        messageId = msg.id,
                        groupName = groupName,
                        fileName = meta.fileName,
                        extension = MediaSyncHelper.extractDocumentExtension(meta.fileName),
                        metadataText = meta.sizeOrPages,
                        timestamp = msg.timestamp,
                        isFromSelf = msg.isFromSelf
                    )
                    if (byId[msg.id] != record) {
                        byId[msg.id] = record
                        changed = true
                    }
                }
            }
            pendingDocumentsList.clear()
            pendingDocumentsList.addAll(byId.values.sortedByDescending { it.timestamp })
            _pendingDocuments.value = pendingDocumentsList.toList()
        }
        updateMediaObserverState()
        return changed
    }

    private fun reconcilePendingDocumentsLocked(targetGroupsFilter: Set<String>? = null): Boolean {
        val filterLower = targetGroupsFilter?.mapTo(HashSet()) { NotificationParser.normalizeGroupKey(it).ifBlank { it.trim().lowercase() } }
        val pendingSnapshot = synchronized(pendingDocumentsLock) {
            pendingDocumentsList.filter { rec ->
                if (filterLower == null) {
                    true
                } else {
                    val recKey = NotificationParser.normalizeGroupKey(rec.groupName).ifBlank { rec.groupName.trim().lowercase() }
                    recKey in filterLower
                }
            }
        }
        if (pendingSnapshot.isEmpty()) {
            return false
        }
        val currentGroups = getLatestTrackedGroups()
        val currentMap = _messagesByGroup.value.toMutableMap()
        val pendingIds = pendingSnapshot.map { it.messageId }.toHashSet()
        val targetMessages = currentMap.values.flatten().filter { msg ->
            !msg.isDeleted &&
                msg.attachments.isEmpty() &&
                msg.id in pendingIds &&
                MediaSyncHelper.extractDocumentFilenameHint(msg.messageText) != null
        }
        if (targetMessages.isEmpty()) {
            syncPendingDocumentsStateLocked(currentMap)
            return false
        }
        val hints = targetMessages.associate { it.id to MediaCategory.DOCUMENTS }
        val matches = runCatching {
            mediaSyncHelper.scanLocalWhatsAppMediaForMessages(
                messages = targetMessages,
                groupRootDirResolver = {
                    val c = getConfigForGroup(it)
                    htmlWriter.getGroupDirectory(it, c.folderName)
                },
                claimedSourceFiles = claimedMediaFiles,
                hintedCategoryOverrides = hints,
                allRecentMessagesContext = currentMap.values.flatten()
            )
        }.getOrDefault(emptyMap())
        if (matches.isEmpty()) return false

        val touchedGroups = applyMediaMatchesLocked(currentMap, matches)
        if (touchedGroups.isEmpty()) return false

        _messagesByGroup.value = currentMap
        _lastCapturedMessage.value = currentMap.values.flatten().maxByOrNull { it.timestamp }
        syncPendingDocumentsStateLocked(currentMap)
        scheduleDebouncedLocalFlushLocked(touchedGroups)
        markDirtySyncGroups(touchedGroups, fullSync = false, queuedIncrement = matches.size)
        dispatchSyncForTouchedGroups(touchedGroups)
        return true
    }

    private fun recordActiveChatContext(
        groupName: String,
        sourcePackage: String = "com.whatsapp",
        fromSelfReplyOrAccessibility: Boolean,
        timestampMs: Long = System.currentTimeMillis(),
        isTracked: Boolean = true
    ) {
        val cleaned = NotificationParser.cleanTitle(groupName)
        if (cleaned.isBlank()) return
        synchronized(activeChatHistory) {
            activeChatHistory.addLast(
                MediaSyncHelper.ActiveChatRecord(
                    groupName = cleaned,
                    sourcePackage = sourcePackage,
                    observedAtMs = timestampMs,
                    fromSelfReplyOrAccessibility = fromSelfReplyOrAccessibility,
                    isTracked = isTracked
                )
            )
            while (activeChatHistory.size > 30) {
                activeChatHistory.removeFirst()
            }
        }
    }

    fun recordTrackedActiveChat(
        groupName: String,
        sourcePackage: String = "com.whatsapp"
    ) {
        val matched = NotificationParser.matchTrackedGroup(groupName, getLatestTrackedGroups()) ?: return
        val now = System.currentTimeMillis()
        synchronized(activeChatHistory) {
            val last = activeChatHistory.lastOrNull()
            if (last != null &&
                last.isTracked &&
                last.groupName == matched &&
                last.fromSelfReplyOrAccessibility &&
                (now - last.observedAtMs) < 5_000L
            ) {
                return
            }
        }
        recordActiveChatContext(
            groupName = matched,
            sourcePackage = sourcePackage,
            fromSelfReplyOrAccessibility = true,
            timestampMs = now,
            isTracked = true
        )
    }

    fun recordAccessibilityChatLeft(sourcePackage: String = "com.whatsapp") {
        clearLastSeenWhatsAppTitle()
        val now = System.currentTimeMillis()
        synchronized(activeChatHistory) {
            val last = activeChatHistory.lastOrNull()
            if (last != null && !last.isTracked && last.groupName.isEmpty()) {
                activeChatHistory.removeLast()
            }
            activeChatHistory.addLast(
                MediaSyncHelper.ActiveChatRecord(
                    groupName = "",
                    sourcePackage = sourcePackage,
                    observedAtMs = now,
                    fromSelfReplyOrAccessibility = true,
                    isTracked = false
                )
            )
            while (activeChatHistory.size > 30) {
                activeChatHistory.removeFirst()
            }
        }
    }

    fun recordUntrackedActiveChat(
        chatTitle: String,
        sourcePackage: String = "com.whatsapp"
    ) {
        val cleaned = NotificationParser.stripMessageCountSuffix(NotificationParser.cleanTitle(chatTitle))
        if (cleaned.isBlank() || NotificationParser.isInvalidChatTitle(cleaned)) return
        // Store only active chat title metadata (zero message content) to block sent-media cross-contamination
        recordActiveChatContext(
            groupName = cleaned,
            sourcePackage = sourcePackage,
            fromSelfReplyOrAccessibility = true,
            isTracked = false
        )
        setLastSeenWhatsAppTitle(cleaned)
    }

    private fun registerPowerStateReceiver() {
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
                // Intentionally omit ACTION_SCREEN_ON so lock-screen glances never wake the app.
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_USER_UNLOCKED)
                addAction(android.os.PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    val action = intent?.action ?: return
                    if (action == Intent.ACTION_USER_PRESENT ||
                        action == Intent.ACTION_USER_UNLOCKED ||
                        action == android.os.PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED
                    ) {
                        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                        if (action == android.os.PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED &&
                            pm?.isDeviceIdleMode == true
                        ) {
                            return
                        }
                        resumePendingWorkAfterWake("wake:${action.substringAfterLast('.')}")
                        return
                    }
                    val nowCharging = when (action) {
                        Intent.ACTION_POWER_CONNECTED -> true
                        Intent.ACTION_POWER_DISCONNECTED -> false
                        else -> isDeviceCharging()
                    }
                    val wasCharging = _isCharging.value
                    _isCharging.value = nowCharging
                    val mode = _driveSyncMode.value
                    if (nowCharging == wasCharging) {
                        // Even if charging state was already true, a fresh ACTION_POWER_CONNECTED with pending work
                        // should immediately flush instead of silently dropping the trigger.
                        if (nowCharging && action == Intent.ACTION_POWER_CONNECTED &&
                            mode != DriveSyncMode.MANUAL_ONLY &&
                            hasPendingSyncWork() &&
                            !_isSyncingFolder.value
                        ) {
                            consecutiveAutoSyncFailures = 0
                            autoSyncBackoffUntilMs = 0L
                            if (MediaSyncHelper.isThermalThrottled(appContext, isCharging = true)) {
                                lastSyncThermalPaused = true
                                rescheduleChargingWorkIfPending()
                            } else {
                                forceFlushPendingSyncQueue("powerConnectedRepeat")
                            }
                        }
                        return
                    }
                    if (!nowCharging) {
                        when (DriveSyncMode.resolveEffective(mode, isCharging = false)) {
                            DriveSyncMode.MANUAL_ONLY,
                            DriveSyncMode.WHEN_CHARGING,
                            DriveSyncMode.SCHEDULED_INTERVAL -> {
                                syncDebounceJob?.cancel()
                                cancelPendingQueueWatchdog()
                                unlinkedBackfillJob?.cancel()
                                runCatching { FolderSyncWorker.cancelAllNonChargingWork(appContext) }
                                if (mode != DriveSyncMode.MANUAL_ONLY) {
                                    rescheduleChargingWorkIfPending()
                                }
                            }
                            DriveSyncMode.LIVE_ALWAYS -> {
                                if (hasPendingSyncWork()) {
                                    consecutiveAutoSyncFailures = 0
                                    autoSyncBackoffUntilMs = 0L
                                    forceFlushPendingSyncQueue("powerUnplugged")
                                }
                            }
                        }
                    } else {
                        consecutiveAutoSyncFailures = 0
                        autoSyncBackoffUntilMs = 0L
                        if (mode == DriveSyncMode.MANUAL_ONLY) {
                            return
                        }
                        if (MediaSyncHelper.isThermalThrottled(appContext, isCharging = true)) {
                            lastSyncThermalPaused = true
                            rescheduleChargingWorkIfPending()
                        } else if (hasPendingSyncWork()) {
                            if (_pendingDocuments.value.isNotEmpty()) {
                                scope.launch { reconcilePendingDocumentsOnce() }
                            }
                            forceFlushPendingSyncQueue("powerConnected")
                        }
                    }
                }
            }
            ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        _isCharging.value = isDeviceCharging()
    }

    private fun recordLastSyncedGroup(groupLabel: String?) {
        val clean = groupLabel?.let { NotificationParser.stripEmojisForLog(NotificationParser.cleanTitle(it)) }
            ?.takeIf { it.isNotBlank() }
            ?: return
        _lastSyncedGroupName.value = clean
        prefs.edit().putString(KEY_LAST_SYNCED_GROUP_NAME, clean).apply()
    }

    private fun registerDateChangeReceiver() {
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_DATE_CHANGED)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    refreshCurrentDateIfNeeded(triggerLocalHtmlRefresh = true)
                }
            }
            ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
    }

    fun refreshCurrentDateIfNeeded(triggerLocalHtmlRefresh: Boolean = true) {
        val today = LocalDate.now(ZoneId.systemDefault())
        if (today == _currentLocalDate.value) return
        _currentLocalDate.value = today
        if (!triggerLocalHtmlRefresh) return
        scope.launch {
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                flushPendingLocalWritesLocked()
                val groups = _trackedGroups.value
                if (groups.isEmpty()) return@withLock
                val messages = _messagesByGroup.value
                val ok = htmlWriter.writeIndexOnlyHtml(
                    trackedGroups = groups,
                    messagesByGroup = messages,
                    displayNamesByGroup = currentDisplayNamesMap(groups),
                    folderNamesByGroup = currentFolderNamesMap(groups),
                    driveLinksByGroup = currentDriveLinksMap(groups),
                    skipUncachedThumbnails = true,
                    avatarDataUrisByGroup = currentAvatarDataUrisMap(groups)
                )
                if (ok) {
                    _htmlSyncVersion.value = _htmlSyncVersion.value + 1
                    synchronized(pendingSyncLock) {
                        pendingIndexOnlySync = true
                        persistPendingSyncFlagsLocked()
                    }
                }
            }
        }
    }

    private fun loadPendingSyncFlagsFromPrefs() {
        synchronized(pendingSyncLock) {
            // Never carry over legacy automatic full-sync or all-group HTML migration flags into dirty-only builds.
            pendingFullSync = false
            pendingHtmlMigrationGroups.clear()
            pendingIndexOnlySync = prefs.getBoolean(KEY_PENDING_INDEX_ONLY_SYNC, false)
            pendingQueuedItemCount = prefs.getInt(KEY_PENDING_QUEUED_ITEM_COUNT, 0).coerceAtLeast(0)
            val rawDirty = prefs.getString(KEY_PENDING_DIRTY_GROUPS_JSON, null)
            if (!rawDirty.isNullOrBlank()) {
                runCatching {
                    val arr = JSONArray(rawDirty)
                    for (i in 0 until arr.length()) {
                        val name = arr.optString(i).trim()
                        if (name.isNotBlank()) pendingDirtyGroups.add(name)
                    }
                }
            }
            if (prefs.getBoolean(KEY_PENDING_FULL_SYNC, false) ||
                !prefs.getString(KEY_V87_PENDING_HTML_DRIVE_GROUPS_JSON, null).isNullOrBlank()
            ) {
                prefs.edit()
                    .putBoolean(KEY_PENDING_FULL_SYNC, false)
                    .remove(KEY_V87_PENDING_HTML_DRIVE_GROUPS_JSON)
                    .apply()
            }
            refreshQueuedSyncCountLocked()
        }
    }

    private fun refreshQueuedSyncCountLocked() {
        val dirtySnapshot = pendingDirtyGroups.toSet()
        _dirtySyncGroups.value = dirtySnapshot
        val count = when {
            pendingQueuedItemCount > 0 -> pendingQueuedItemCount
            dirtySnapshot.isNotEmpty() -> dirtySnapshot.size
            pendingFullSync || pendingIndexOnlySync -> 1
            else -> 0
        }
        _queuedSyncCount.value = count
    }

    private fun readStringListPref(key: String): MutableList<String> {
        val raw = prefs.getString(key, null) ?: return mutableListOf()
        val list = mutableListOf<String>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val item = arr.optString(i).trim()
                if (item.isNotBlank()) list.add(item)
            }
        }
        return list
    }

    private fun writeStringListPref(key: String, values: Collection<String>) {
        if (values.isEmpty()) {
            prefs.edit().remove(key).apply()
            return
        }
        val arr = JSONArray()
        values.forEach { if (it.isNotBlank()) arr.put(it) }
        prefs.edit().putString(key, arr.toString()).apply()
    }

    private fun queuePendingDriveClearFolder(folderName: String) {
        if (folderName.isBlank()) return
        synchronized(pendingSyncLock) {
            val next = readStringListPref(KEY_PENDING_DRIVE_CLEAR_FOLDERS)
            if (folderName !in next) {
                next.add(folderName)
                writeStringListPref(KEY_PENDING_DRIVE_CLEAR_FOLDERS, next)
            }
        }
    }

    private fun queuePendingDriveArchiveFolder(folderName: String) {
        if (folderName.isBlank()) return
        synchronized(pendingSyncLock) {
            val next = readStringListPref(KEY_PENDING_DRIVE_ARCHIVE_FOLDERS)
            if (folderName !in next) {
                next.add(folderName)
                writeStringListPref(KEY_PENDING_DRIVE_ARCHIVE_FOLDERS, next)
            }
        }
    }

    private fun queuePendingDriveDeleteFiles(folderName: String, relativePaths: Collection<String>) {
        if (folderName.isBlank() || relativePaths.isEmpty()) return
        synchronized(pendingSyncLock) {
            val next = readStringListPref(KEY_PENDING_DRIVE_DELETE_FILES)
            for (rel in relativePaths) {
                if (rel.isNotBlank()) {
                    val token = "$folderName|$rel"
                    if (token !in next) next.add(token)
                }
            }
            writeStringListPref(KEY_PENDING_DRIVE_DELETE_FILES, next)
        }
    }

    private suspend fun executePendingDriveCleanupOpsLocked() {
        val (clearFolders, archiveFolders, deleteTokens) = synchronized(pendingSyncLock) {
            val clearList = readStringListPref(KEY_PENDING_DRIVE_CLEAR_FOLDERS)
            val archiveList = readStringListPref(KEY_PENDING_DRIVE_ARCHIVE_FOLDERS)
            val deleteList = readStringListPref(KEY_PENDING_DRIVE_DELETE_FILES)
            Triple(clearList, archiveList, deleteList)
        }
        val remainingClear = mutableListOf<String>()
        for (folder in clearFolders) {
            val ok = runCatching { FolderSyncManager.clearGroupMediaInDrive(appContext, folder) }.getOrDefault(false)
            if (!ok) remainingClear.add(folder)
        }
        val remainingArchive = mutableListOf<String>()
        for (folder in archiveFolders) {
            val ok = runCatching { FolderSyncManager.archiveGroupFolderToDeletedGroups(appContext, folder) }.getOrDefault(false)
            if (!ok) remainingArchive.add(folder)
        }
        val deleteByFolder = linkedMapOf<String, MutableList<String>>()
        for (token in deleteTokens) {
            val idx = token.indexOf('|')
            if (idx > 0 && idx < token.length - 1) {
                val folder = token.substring(0, idx)
                val rel = token.substring(idx + 1)
                deleteByFolder.getOrPut(folder) { mutableListOf() }.add(rel)
            }
        }
        val remainingDeleteTokens = mutableListOf<String>()
        for ((folder, rels) in deleteByFolder) {
            val ok = runCatching {
                FolderSyncManager.deleteGroupMediaFilesInDrive(appContext, folder, rels)
            }.getOrDefault(false)
            if (!ok) {
                rels.forEach { rel -> remainingDeleteTokens.add("$folder|$rel") }
            }
        }
        if (clearFolders.isNotEmpty() || archiveFolders.isNotEmpty() || deleteTokens.isNotEmpty()) {
            synchronized(pendingSyncLock) {
                writeStringListPref(KEY_PENDING_DRIVE_CLEAR_FOLDERS, remainingClear)
                writeStringListPref(KEY_PENDING_DRIVE_ARCHIVE_FOLDERS, remainingArchive)
                writeStringListPref(KEY_PENDING_DRIVE_DELETE_FILES, remainingDeleteTokens)
            }
        }
    }

    private fun persistPendingSyncFlagsLocked() {
        val arr = JSONArray()
        for (g in pendingDirtyGroups) {
            arr.put(g)
        }
        val htmlMigrationArr = JSONArray()
        for (g in pendingHtmlMigrationGroups) {
            htmlMigrationArr.put(g)
        }
        prefs.edit()
            .putBoolean(KEY_PENDING_FULL_SYNC, pendingFullSync)
            .putBoolean(KEY_PENDING_INDEX_ONLY_SYNC, pendingIndexOnlySync)
            .putInt(KEY_PENDING_QUEUED_ITEM_COUNT, pendingQueuedItemCount)
            .putString(KEY_PENDING_DIRTY_GROUPS_JSON, if (pendingDirtyGroups.isEmpty()) null else arr.toString())
            .putString(
                KEY_V87_PENDING_HTML_DRIVE_GROUPS_JSON,
                if (pendingHtmlMigrationGroups.isEmpty()) null else htmlMigrationArr.toString()
            )
            .apply()
        refreshQueuedSyncCountLocked()
    }

    fun isDeviceChargingNow(): Boolean = isDeviceCharging()

    /**
     * Active sticky-intent BatteryManager query (`ACTION_BATTERY_CHANGED`) inspecting explicit
     * [BatteryManager.BATTERY_STATUS_CHARGING], [BatteryManager.BATTERY_STATUS_FULL],
     * [BatteryManager.EXTRA_PLUGGED], and real measured battery percentage.
     */
    fun queryBatteryPowerSnapshot(): BatteryPowerSnapshot {
        val stickySnapshot = runCatching {
            val batteryIntent = appContext.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            ) ?: return@runCatching null
            val status = batteryIntent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val plugged = batteryIntent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
            val level = batteryIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = batteryIntent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            parseBatteryPowerSnapshot(status = status, plugged = plugged, level = level, scale = scale)
        }.getOrNull()
        if (stickySnapshot != null) return stickySnapshot

        val bmCharging = runCatching {
            val bm = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            bm?.isCharging == true
        }.getOrDefault(false)
        return BatteryPowerSnapshot(
            isCharging = bmCharging,
            isBatteryFull = false,
            isPlugged = bmCharging,
            batteryPercent = -1
        )
    }

    private fun isDeviceCharging(): Boolean = queryBatteryPowerSnapshot().isCharging

    fun isGroupSyncEnabled(groupName: String): Boolean =
        getConfigForGroup(groupName).syncEnabled

    private fun markDirtySyncGroups(
        groups: Collection<String>,
        fullSync: Boolean = false,
        queuedIncrement: Int = 1
    ) {
        val enabledGroups = filterSyncEnabledGroups(
            candidateGroups = groups,
            configs = _groupConfigs.value,
            trackedGroups = _trackedGroups.value
        )
        if (!fullSync && enabledGroups.isEmpty()) {
            return
        }
        synchronized(pendingSyncLock) {
            val wasEmpty = !pendingFullSync &&
                pendingDirtyGroups.isEmpty() &&
                pendingHtmlMigrationGroups.isEmpty() &&
                !pendingIndexOnlySync
            if (fullSync) {
                pendingFullSync = true
            }
            for (g in enabledGroups) {
                if (g.isNotBlank()) {
                    pendingDirtyGroups.add(g)
                }
            }
            if (queuedIncrement > 0) {
                pendingQueuedItemCount += queuedIncrement
            }
            val nowHasPending = pendingFullSync ||
                pendingDirtyGroups.isNotEmpty() ||
                pendingHtmlMigrationGroups.isNotEmpty() ||
                pendingIndexOnlySync
            if (nowHasPending && (wasEmpty || firstPendingSyncQueuedAtMs == 0L)) {
                firstPendingSyncQueuedAtMs = System.currentTimeMillis()
            }
            persistPendingSyncFlagsLocked()
        }
    }

    private fun scheduleDebouncedDestinationSync(touchedGroups: Collection<String>) {
        if (touchedGroups.isEmpty()) return
        val enabledTouched = filterSyncEnabledGroups(
            candidateGroups = touchedGroups,
            configs = _groupConfigs.value,
            trackedGroups = _trackedGroups.value
        )
        if (enabledTouched.isEmpty()) return
        markDirtySyncGroups(enabledTouched, fullSync = false, queuedIncrement = 1)
        unlinkedBackfillAttempts = 0
        unlinkedBackfillJob?.cancel()
        dispatchSyncForTouchedGroups(enabledTouched)
    }

    private fun dispatchSyncForTouchedGroups(touchedGroups: Collection<String>) {
        val enabledTouched = filterSyncEnabledGroups(
            candidateGroups = touchedGroups,
            configs = _groupConfigs.value,
            trackedGroups = _trackedGroups.value
        )
        val immediateGroups = enabledTouched.filter { g ->
            getConfigForGroup(g).alwaysAutoSyncImmediate
        }
        immediateGroups.forEach { g ->
            triggerImmediateScopedGroupSync(g)
        }
        val immediateSet = immediateGroups.toSet()
        val hasDeferredPending = synchronized(pendingSyncLock) {
            pendingFullSync ||
                pendingIndexOnlySync ||
                pendingHtmlMigrationGroups.isNotEmpty() ||
                (pendingDirtyGroups - immediateSet).isNotEmpty()
        }
        if (hasDeferredPending) {
            scheduleSyncForCurrentMode()
        }
    }

    private fun isNetworkConnected(): Boolean {
        return runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return@runCatching true
            val network = cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(true)
    }

    private fun triggerImmediateScopedGroupSync(
        groupName: String,
        delayMs: Long? = null
    ) {
        val canonical = NotificationParser.matchTrackedGroup(groupName, _trackedGroups.value)
            ?: groupName.trim().takeIf { it.isNotBlank() }
            ?: return
        if (!isGroupSyncEnabled(canonical)) {
            immediateGroupSyncJobs[canonical]?.cancel()
            immediateGroupFirstQueuedAtMs.remove(canonical)
            return
        }
        val charging = isDeviceCharging()
        _isCharging.value = charging
        val requestedDelay = delayMs ?: effectiveSyncBurstDebounceMs(charging)
        val maxWait = effectiveSyncMaxWaitMs(charging)
        val nowMs = System.currentTimeMillis()
        val firstQueuedAt = immediateGroupFirstQueuedAtMs.putIfAbsent(canonical, nowMs) ?: nowMs
        val backoffRemainingMs = (autoSyncBackoffUntilMs - nowMs).coerceAtLeast(0L)
        val effectiveDelayMs = computeCooldownDeferredDelayMs(
            requestedDelayMs = computeBoundedSyncDebounceDelayMs(
                requestedDelayMs = requestedDelay,
                firstQueuedAtMs = firstQueuedAt,
                maxWaitMs = maxWait,
                nowMs = nowMs,
                backoffRemainingMs = backoffRemainingMs
            ),
            cooldownUntilMs = _syncCooldownUntilMs.value,
            nowMs = nowMs
        )
        armPendingQueueWatchdog()
        immediateGroupSyncJobs[canonical]?.cancel()
        var launchedJob: Job? = null
        launchedJob = driveSyncScope.launch {
            try {
                if (effectiveDelayMs > 0L) {
                    delay(effectiveDelayMs)
                }
                immediateGroupFirstQueuedAtMs.remove(canonical)
                // Re-verify per-group Sync & Instant policy after debounce so disabling it mid-delay aborts cleanly.
                val latestCfg = getConfigForGroup(canonical)
                if (!latestCfg.syncEnabled) {
                    return@launch
                }
                if (!latestCfg.alwaysAutoSyncImmediate &&
                    !canUploadNow(force = false, reason = "triggerImmediateScopedGroupSync")
                ) {
                    scheduleSyncForCurrentMode()
                    return@launch
                }
                // If offline, let WorkManager's NetworkType.CONNECTED constraint + network reconnect callback flush once online.
                if (!isNetworkConnected()) {
                    markDirtySyncGroups(listOf(canonical), fullSync = false, queuedIncrement = 0)
                    runCatching { FolderSyncWorker.triggerImmediateSync(appContext, forceFull = false, isManual = false) }
                    armPendingQueueWatchdog()
                    return@launch
                }
                syncSingleGroupSuspend(groupName = canonical, force = true, isManualUserTrigger = false)
            } finally {
                immediateGroupFirstQueuedAtMs.remove(canonical)
                launchedJob?.let { immediateGroupSyncJobs.remove(canonical, it) }
            }
        }
        immediateGroupSyncJobs[canonical] = launchedJob
    }

    private fun hasPendingSyncWork(): Boolean = synchronized(pendingSyncLock) {
        pendingFullSync ||
            pendingDirtyGroups.isNotEmpty() ||
            pendingHtmlMigrationGroups.isNotEmpty() ||
            pendingIndexOnlySync
    }

    private fun scheduleSyncForCurrentMode(
        delayMs: Long? = null,
        forceFull: Boolean = false
    ) {
        val charging = isDeviceCharging()
        _isCharging.value = charging
        if (!forceFull && !hasPendingSyncWork()) {
            syncDebounceJob?.cancel()
            cancelPendingQueueWatchdog()
            return
        }
        val requestedDelay = delayMs ?: effectiveSyncBurstDebounceMs(charging)
        val maxWait = effectiveSyncMaxWaitMs(charging)
        val nowMs = System.currentTimeMillis()
        val firstQueuedAt = synchronized(pendingSyncLock) {
            if (firstPendingSyncQueuedAtMs == 0L) {
                firstPendingSyncQueuedAtMs = nowMs
            }
            firstPendingSyncQueuedAtMs
        }
        val backoffRemainingMs = (autoSyncBackoffUntilMs - nowMs).coerceAtLeast(0L)
        val effectiveDelayMs = computeCooldownDeferredDelayMs(
            requestedDelayMs = computeBoundedSyncDebounceDelayMs(
                requestedDelayMs = requestedDelay,
                firstQueuedAtMs = firstQueuedAt,
                maxWaitMs = maxWait,
                nowMs = nowMs,
                backoffRemainingMs = backoffRemainingMs
            ),
            cooldownUntilMs = _syncCooldownUntilMs.value,
            nowMs = nowMs
        )
        val effectiveForceFull = false // Auto-scheduled syncs only upload dirty groups; only explicit "Sync All" uses forceFull.
        when (DriveSyncMode.resolveEffective(_driveSyncMode.value, charging)) {
            DriveSyncMode.MANUAL_ONLY -> {
                syncDebounceJob?.cancel()
                cancelPendingQueueWatchdog()
                unlinkedBackfillJob?.cancel()
                runCatching {
                    FolderSyncWorker.cancelScheduledModeWork(appContext)
                    FolderSyncWorker.cancelAllNonChargingWork(appContext)
                }
            }
            DriveSyncMode.WHEN_CHARGING,
            DriveSyncMode.SCHEDULED_INTERVAL -> {
                if (charging) {
                    if (MediaSyncHelper.isThermalThrottled(appContext, isCharging = true)) {
                        lastSyncThermalPaused = true
                        syncDebounceJob?.cancel()
                        cancelPendingQueueWatchdog()
                        // Pause tight burst uploads while phone cools down; retry gently after 60s.
                        triggerCoalescedImmediateSync(delayMs = THERMAL_COOLDOWN_RETRY_MS, forceFull = effectiveForceFull)
                    } else {
                        runCatching { FolderSyncWorker.cancelScheduledModeWork(appContext) }
                        triggerCoalescedImmediateSync(delayMs = effectiveDelayMs, forceFull = effectiveForceFull)
                        armPendingQueueWatchdog()
                    }
                } else {
                    syncDebounceJob?.cancel()
                    cancelPendingQueueWatchdog()
                    runCatching { FolderSyncWorker.scheduleSyncWhenCharging(appContext, forceFull = effectiveForceFull) }
                }
            }
            DriveSyncMode.LIVE_ALWAYS -> {
                if (MediaSyncHelper.isThermalThrottled(appContext)) {
                    lastSyncThermalPaused = true
                    syncDebounceJob?.cancel()
                    cancelPendingQueueWatchdog()
                    triggerCoalescedImmediateSync(delayMs = THERMAL_COOLDOWN_RETRY_MS, forceFull = effectiveForceFull)
                } else {
                    runCatching { FolderSyncWorker.cancelScheduledModeWork(appContext) }
                    triggerCoalescedImmediateSync(delayMs = effectiveDelayMs, forceFull = effectiveForceFull)
                    armPendingQueueWatchdog()
                }
            }
        }
    }

    fun canUploadNow(force: Boolean, reason: String = "sync"): Boolean {
        val battery = queryBatteryPowerSnapshot()
        val charging = battery.isCharging
        _isCharging.value = charging
        val mode = _driveSyncMode.value
        return if (force) {
            true
        } else if (battery.isLowBattery) {
            false
        } else {
            canAutoUploadGroupNow(
                mode = mode,
                isCharging = charging,
                alwaysAutoSyncImmediate = false,
                isWorkerExecution = reason.startsWith("FolderSyncWorker")
            )
        }
    }

    fun isBatterySaverDeferring(): Boolean {
        val battery = queryBatteryPowerSnapshot()
        val charging = battery.isCharging
        _isCharging.value = charging
        if (battery.isLowBattery) return true
        return shouldDeferDriveSync(_driveSyncMode.value, charging, isManualTrigger = false)
    }

    fun rescheduleChargingWorkIfPending() {
        if (_driveSyncMode.value != DriveSyncMode.WHEN_CHARGING) return
        val hasPending = hasPendingSyncWork()
        if (!hasPending) return
        if (!isDeviceCharging()) {
            runCatching { FolderSyncWorker.scheduleSyncWhenCharging(appContext, forceFull = false) }
        } else {
            val retryDelaySec = if (MediaSyncHelper.isThermalThrottled(appContext, isCharging = true)) 45L else 15L
            runCatching { FolderSyncWorker.scheduleChargingRetry(appContext, delaySeconds = retryDelaySec, forceFull = false) }
        }
    }

    private fun cancelPendingQueueWatchdog() {
        pendingQueueWatchdogJob?.cancel()
        pendingQueueWatchdogJob = null
    }

    /**
     * Purely event-driven battery policy: no repeating in-process watchdog timers or wakeups.
     * Deferred uploads rely strictly on WorkManager constraints (NetworkType.CONNECTED +
     * setRequiresCharging(true) in When Charging mode) and ACTION_POWER_CONNECTED broadcasts.
     */
    private fun armPendingQueueWatchdog() {
        cancelPendingQueueWatchdog()
    }

    private fun forceFlushPendingSyncQueue(reason: String) {
        if (!hasPendingSyncWork()) {
            cancelPendingQueueWatchdog()
            return
        }
        if (FolderSyncManager.getPersistedTreeUri(appContext) == null) return
        if (!canUploadNow(force = false, reason = "forceFlush:$reason")) return
        val remainingCooldownMs = getRemainingSyncCooldownMs()
        if (remainingCooldownMs > 0L) {
            scheduleCooldownDeferredFlush(
                remainingMs = remainingCooldownMs,
                isManualTrigger = false,
                forceFull = false
            )
            return
        }
        syncDebounceJob?.cancel()
        syncDebounceJob = driveSyncScope.launch {
            if (!isNetworkConnected()) {
                runCatching { FolderSyncWorker.triggerImmediateSync(appContext, forceFull = false, isManual = false) }
                return@launch
            }
            val ok = syncToDestinationFolderSuspend(
                forceFullSync = false,
                skipIfCleanAndRecent = false,
                isManualUserTrigger = false
            )
            if (!ok || hasPendingSyncWork()) {
                armPendingQueueWatchdog()
                runCatching { FolderSyncWorker.triggerImmediateSync(appContext, forceFull = false, isManual = false) }
            } else {
                cancelPendingQueueWatchdog()
            }
        }
    }

    fun flushPendingSyncOnAppOpen() {
        val charging = isDeviceCharging()
        _isCharging.value = charging
        if (!hasPendingSyncWork()) {
            cancelPendingQueueWatchdog()
            return
        }
        if (!canUploadNow(force = false, reason = "appOpen")) return
        consecutiveAutoSyncFailures = 0
        autoSyncBackoffUntilMs = 0L
        logDiagnostic(
            category = "DRIVE",
            detail = "App resumed with pending sync items — flushing queue",
            deduplicateTopRepeated = true
        )
        forceFlushPendingSyncQueue("appOpen")
    }

    private fun triggerCoalescedImmediateSync(
        delayMs: Long = SYNC_BURST_DEBOUNCE_MS,
        forceFull: Boolean = false
    ) {
        syncDebounceJob?.cancel()
        syncDebounceJob = driveSyncScope.launch {
            if (delayMs > 0L) {
                delay(delayMs)
            }
            if (!canUploadNow(force = false, reason = "triggerCoalescedImmediateSync")) {
                runCatching { FolderSyncWorker.cancelAllNonChargingWork(appContext) }
                rescheduleChargingWorkIfPending()
                return@launch
            }
            if (!isNetworkConnected()) {
                runCatching { FolderSyncWorker.triggerImmediateSync(appContext, forceFull = forceFull) }
                armPendingQueueWatchdog()
                return@launch
            }
            val ok = syncToDestinationFolderSuspend(
                forceFullSync = forceFull,
                skipIfCleanAndRecent = false,
                isManualUserTrigger = false
            )
            if (!ok || hasPendingSyncWork()) {
                armPendingQueueWatchdog()
                runCatching { FolderSyncWorker.triggerImmediateSync(appContext, forceFull = forceFull) }
            } else {
                cancelPendingQueueWatchdog()
            }
        }
    }

    fun getConfigForGroup(whatsappTitle: String): TrackedGroupConfig {
        val currentIdx = _trackedGroups.value.indexOfFirst {
            NotificationParser.cleanTitle(it).equals(NotificationParser.cleanTitle(whatsappTitle), ignoreCase = true)
        }.coerceAtLeast(0)
        _groupConfigs.value[whatsappTitle]?.let { return it }
        val matched = _groupConfigs.value.entries.firstOrNull {
            NotificationParser.cleanTitle(it.key).equals(NotificationParser.cleanTitle(whatsappTitle), ignoreCase = true)
        }?.value
        if (matched != null) return matched
        return TrackedGroupConfig(
            whatsappTitle = whatsappTitle,
            displayName = whatsappTitle,
            folderName = HtmlGenerator.sanitizeFolderName(whatsappTitle),
            orderIndex = currentIdx
        )
    }

    private fun currentDisplayNamesMap(groups: List<String> = _trackedGroups.value): Map<String, String> =
        groups.associateWith { getConfigForGroup(it).displayName }

    private fun currentFolderNamesMap(groups: List<String> = _trackedGroups.value): Map<String, String> =
        groups.associateWith { getConfigForGroup(it).folderName }

    private fun currentDriveLinksMap(groups: List<String> = _trackedGroups.value): Map<String, String> =
        groups.associateWith { getConfigForGroup(it).driveLink }

    private fun currentPinnedMessagesMap(groups: List<String> = _trackedGroups.value): Map<String, PinnedMessageInfo> =
        buildMap {
            for (g in groups) {
                getConfigForGroup(g).pinnedMessage?.let { put(g, it) }
            }
        }

    private fun currentAvatarDataUrisMap(groups: List<String> = _trackedGroups.value): Map<String, String> =
        emptyMap()

    private fun currentIncognitoMap(groups: List<String> = _trackedGroups.value): Map<String, Boolean> =
        buildMap {
            for (g in groups) {
                if (getConfigForGroup(g).isIncognito) put(g, true)
            }
        }

    private fun currentFiltersMap(groups: List<String> = _trackedGroups.value): Map<String, GroupFilterConfig> =
        buildMap {
            for (g in groups) {
                val f = getConfigForGroup(g).filters
                if (f.hasActiveFilters) put(g, f)
            }
        }

    private fun currentAccentHexMap(groups: List<String> = _trackedGroups.value): Map<String, String?> =
        buildMap {
            for (g in groups) {
                val hex = AppearanceConfig.normalizeCustomAccentHex(getConfigForGroup(g).customAccentHex)
                if (hex != null) put(g, hex)
            }
        }

    fun shouldAttemptGroupAvatarCheck(groupName: String): Boolean = false

    fun shouldRefreshGroupAvatar(groupName: String): Boolean = false

    fun captureGroupAvatarAsync(groupName: String, avatarIcon: android.graphics.drawable.Icon) {
        // Group icon extraction & Drive upload are disabled to save battery;
        // circular initial avatars render cleanly in both the app and index.html.
    }

    fun updateGroupPinnedMessage(groupName: String, pinnedMessage: PinnedMessageInfo?) {
        val canonicalGroup = NotificationParser.matchTrackedGroup(groupName, _trackedGroups.value) ?: return
        val existingCfg = getConfigForGroup(canonicalGroup)
        val normNew = pinnedMessage?.let { pin ->
            pin.copy(
                messageText = NotificationParser.cleanBiDi(pin.messageText).trim(),
                senderName = pin.senderName?.let { NotificationParser.cleanSenderName(it) }?.takeIf { it.isNotBlank() }
            )
        }?.takeIf { it.messageText.isNotBlank() }
        val prev = existingCfg.pinnedMessage
        val samePinned = (prev == null && normNew == null) ||
            (prev != null && normNew != null &&
                prev.messageText == normNew.messageText &&
                prev.senderName == normNew.senderName)
        if (samePinned) return

        val updatedCfg = existingCfg.copy(pinnedMessage = normNew)
        val updatedConfigs = _groupConfigs.value.toMutableMap().apply {
            put(canonicalGroup, updatedCfg)
        }
        _groupConfigs.value = updatedConfigs
        saveGroupConfigsToPrefs(updatedConfigs)

        scope.launch {
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                scheduleDebouncedLocalFlushLocked(listOf(canonicalGroup))
                val cfg = getConfigForGroup(canonicalGroup)
                if (cfg.syncEnabled) {
                    markDirtySyncGroups(listOf(canonicalGroup), fullSync = false)
                    if (cfg.alwaysAutoSyncImmediate) {
                        triggerImmediateScopedGroupSync(canonicalGroup)
                    } else {
                        scheduleSyncForCurrentMode()
                    }
                }
            }
        }
    }

    /**
     * Repairs inverted or tied same-minute timestamps for already-stored messages in [groupName]
     * using verified top-to-bottom visual order observed inside WhatsApp.
     */
    fun repairSameMinuteMessageOrder(
        groupName: String,
        repairedTimestampsById: Map<String, Long>
    ) {
        if (repairedTimestampsById.isEmpty()) return
        val canonicalGroup = NotificationParser.matchTrackedGroup(groupName, _trackedGroups.value) ?: return
        scope.launch {
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                val currentMap = _messagesByGroup.value.toMutableMap()
                val existingList = currentMap[canonicalGroup].orEmpty()
                if (existingList.isEmpty()) return@withLock
                var anyChanged = false
                val updatedList = existingList.map { msg ->
                    val newTs = repairedTimestampsById[msg.id]
                    if (newTs != null && newTs != msg.timestamp && kotlin.math.abs(newTs - msg.timestamp) < 60_000L) {
                        anyChanged = true
                        msg.copy(timestamp = newTs)
                    } else {
                        msg
                    }
                }.sortedBy { it.timestamp }
                if (!anyChanged) return@withLock
                currentMap[canonicalGroup] = updatedList
                _messagesByGroup.value = currentMap
                _lastCapturedMessage.value = currentMap.values.flatten().maxByOrNull { it.timestamp }
                val cfg = getConfigForGroup(canonicalGroup)
                liveUpdateBus.emit(
                    MessageUpdateEvent(
                        groupName = canonicalGroup,
                        folderName = cfg.folderName,
                        addedMessages = emptyList(),
                        updatedCount = repairedTimestampsById.size,
                        totalGroupMessageCount = updatedList.size,
                        latestTimestampMs = updatedList.maxOfOrNull { it.timestamp } ?: System.currentTimeMillis()
                    )
                )
                scheduleDebouncedLocalFlushLocked(listOf(canonicalGroup))
                scheduleDebouncedDestinationSync(listOf(canonicalGroup))
            }
        }
    }

    private fun currentConfigsList(groups: List<String> = _trackedGroups.value): List<TrackedGroupConfig> =
        groups.mapIndexed { idx, g -> getConfigForGroup(g).copy(orderIndex = idx) }

    fun restoreTrackedGroupsFromDocumentsIfNeeded() {
        scope.launch {
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                restoreTrackedGroupsFromDocumentsLocked()
            }
        }
    }

    private fun restoreTrackedGroupsFromDocumentsLocked() {
        val (restoredConfigs, restoredToken) = htmlWriter.loadPersistedGroupConfigsFromDocuments()
        var changed = false
        if (_trackedGroups.value.isEmpty() && restoredConfigs.isNotEmpty()) {
            val orderedRestored = restoredConfigs
                .sortedWith(compareBy { it.orderIndex })
                .mapIndexed { idx, cfg -> cfg.copy(orderIndex = idx) }
            val restoredGroups = orderedRestored.map { it.whatsappTitle }
            _trackedGroups.value = restoredGroups
            _groupConfigs.value = orderedRestored.associateBy { it.whatsappTitle }
            saveTrackedGroupsToPrefs(restoredGroups)
            saveGroupConfigsToPrefs(_groupConfigs.value)
            changed = true
        } else if (restoredConfigs.isNotEmpty()) {
            val merged = _groupConfigs.value.toMutableMap()
            var cfgAdded = false
            for (cfg in restoredConfigs) {
                val existing = merged[cfg.whatsappTitle]
                if (existing == null) {
                    merged[cfg.whatsappTitle] = cfg
                    cfgAdded = true
                } else {
                    val betterDisplay = if (existing.displayName == existing.whatsappTitle && cfg.displayName != cfg.whatsappTitle) {
                        cfg.displayName
                    } else {
                        existing.displayName
                    }
                    val betterDriveLink = if (existing.driveLink.isBlank() && cfg.driveLink.isNotBlank()) {
                        cfg.driveLink
                    } else {
                        existing.driveLink
                    }
                    val betterAvatarUri = if (existing.avatarDataUri.isNullOrBlank() && !cfg.avatarDataUri.isNullOrBlank()) {
                        cfg.avatarDataUri
                    } else {
                        existing.avatarDataUri
                    }
                    val betterAvatarAt = if (existing.avatarDataUri.isNullOrBlank() && !cfg.avatarDataUri.isNullOrBlank()) {
                        cfg.avatarUpdatedAtMs
                    } else {
                        existing.avatarUpdatedAtMs
                    }
                    val betterIconHash = existing.lastIconHash?.takeIf { it.isNotBlank() }
                        ?: cfg.lastIconHash?.takeIf { it.isNotBlank() }
                    if (betterDisplay != existing.displayName ||
                        betterDriveLink != existing.driveLink ||
                        betterAvatarUri != existing.avatarDataUri ||
                        betterIconHash != existing.lastIconHash
                    ) {
                        merged[cfg.whatsappTitle] = existing.copy(
                            displayName = betterDisplay,
                            driveLink = betterDriveLink,
                            avatarDataUri = betterAvatarUri,
                            avatarUpdatedAtMs = betterAvatarAt,
                            lastIconHash = betterIconHash
                        )
                        cfgAdded = true
                    }
                }
            }
            if (cfgAdded) {
                _groupConfigs.value = merged
                saveGroupConfigsToPrefs(merged)
                changed = true
            }
        }

        // Tier 2/3/4 Automatic Group Recovery: if trackedGroups is STILL empty (e.g. after a reinstall or
        // prefs/tracked_groups.json reset), automatically recover groups from:
        //   (2) existing in-memory _messagesByGroup / _groupConfigs keys,
        //   (3) local WADriveSync/<Group>/messages.html folders (private + legacy Documents),
        //   (4) Google Drive SAF destination folder (<Group>/messages.html).
        if (_trackedGroups.value.isEmpty()) {
            val recoveredConfigs = recoverMissingGroupsFromAllSourcesLocked()
            if (recoveredConfigs.isNotEmpty()) {
                val ordered = recoveredConfigs.mapIndexed { idx, cfg -> cfg.copy(orderIndex = idx) }
                val recoveredNames = ordered.map { it.whatsappTitle }
                _trackedGroups.value = recoveredNames
                _groupConfigs.value = ordered.associateBy { it.whatsappTitle }
                saveTrackedGroupsToPrefs(recoveredNames)
                saveGroupConfigsToPrefs(_groupConfigs.value)
                changed = true
                logDiagnostic(
                    category = "RECOVERY",
                    detail = "Auto-recovered ${recoveredNames.size} tracked group(s) from storage/Drive"
                )
            }
        }
        val restoredWebAppUrl = htmlWriter.loadPersistedWebAppUrlFromDocuments()
        val existingWebApp = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage
            .decryptSecretString(prefs.getString(KEY_WEB_APP_URL, ""))
        if (existingWebApp.isBlank() && !restoredWebAppUrl.isNullOrBlank()) {
            val encryptedUrl = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage
                .encryptSecretString(restoredWebAppUrl)
            prefs.edit().putString(KEY_WEB_APP_URL, encryptedUrl).apply()
            _webAppUrl.value = restoredWebAppUrl
            changed = true
        }
        if (_githubToken.value.isBlank() && !restoredToken.isNullOrBlank()) {
            val normalizedToken = AppUpdater.normalizeGithubToken(restoredToken).orEmpty()
            if (normalizedToken.isNotBlank()) {
                val encryptedToken = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage
                    .encryptSecretString(normalizedToken)
                prefs.edit().putString(KEY_GITHUB_TOKEN, encryptedToken).commit()
                _githubToken.value = normalizedToken
                changed = true
            }
        }
        if (changed) {
            persistAndSyncAllAsync()
        }
        val hasFolder = runCatching { FolderSyncManager.getPersistedTreeUri(appContext) != null }.getOrDefault(false)
        if (_trackedGroups.value.isNotEmpty() || hasFolder) {
            markSetupCompletedQuietlyIfNeeded()
        }
    }

    private fun recoverMissingGroupsFromAllSourcesLocked(): List<TrackedGroupConfig> {
        val ignoredFolders = setOf(
            "images", "documents", "voicemails", "videos", "audio", "stickers",
            "group icons", ".avatar_cache", "backups", "logs", "cache"
        )
        val recoveredByLower = LinkedHashMap<String, TrackedGroupConfig>()

        fun addCandidate(rawTitle: String, folderName: String, existingCfg: TrackedGroupConfig? = null) {
            val cleanTitle = NotificationParser.cleanTitle(rawTitle).trim()
            if (cleanTitle.isBlank()) return
            if (cleanTitle.equals("Test Group", ignoreCase = true)) return
            val lower = cleanTitle.lowercase()
            if (lower in ignoredFolders || lower.startsWith(".")) return
            if (lower !in recoveredByLower) {
                recoveredByLower[lower] = existingCfg?.copy(
                    whatsappTitle = cleanTitle,
                    folderName = folderName.ifBlank { HtmlGenerator.sanitizeFolderName(cleanTitle) }
                ) ?: TrackedGroupConfig(
                    whatsappTitle = cleanTitle,
                    displayName = cleanTitle,
                    folderName = folderName.ifBlank { HtmlGenerator.sanitizeFolderName(cleanTitle) },
                    orderIndex = recoveredByLower.size
                )
            }
        }

        // Tier 2: Existing in-memory configs & message map keys
        for ((k, cfg) in _groupConfigs.value) {
            addCandidate(cfg.whatsappTitle.ifBlank { k }, cfg.folderName, cfg)
        }
        for (k in _messagesByGroup.value.keys) {
            addCandidate(k, HtmlGenerator.sanitizeFolderName(k), _groupConfigs.value[k])
        }

        // Tier 3: Local storage directories (private encrypted root + legacy Documents/WADriveSync)
        val localRoots = buildList {
            add(htmlWriter.getRootDirectory())
            runCatching {
                val docs = android.os.Environment.getExternalStoragePublicDirectory(
                    android.os.Environment.DIRECTORY_DOCUMENTS
                )
                if (docs != null) add(File(docs, HtmlStorageWriter.APP_FOLDER_NAME))
            }
        }
        for (rootDir in localRoots) {
            runCatching {
                if (!rootDir.exists() || !rootDir.isDirectory) return@runCatching
                val children = rootDir.listFiles() ?: return@runCatching
                for (child in children) {
                    if (!child.isDirectory) continue
                    val fname = child.name.trim()
                    if (fname.isBlank() || fname.startsWith(".") || fname.lowercase() in ignoredFolders) continue
                    val msgHtml = File(child, HtmlStorageWriter.MESSAGES_FILE_NAME)
                    val hasMediaSub = File(child, "Images").isDirectory ||
                        File(child, "Documents").isDirectory ||
                        File(child, "Voicemails").isDirectory
                    if (!msgHtml.exists() && !hasMediaSub) continue
                    val extractedTitle = if (msgHtml.exists()) {
                        runCatching {
                            val snippet = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage
                                .readEncryptedText(msgHtml)
                                ?.take(6144)
                            extractGroupTitleFromHtmlSnippet(snippet)
                        }.getOrNull()
                    } else null
                    addCandidate(extractedTitle ?: fname, fname)
                }
            }
        }

        // Tier 4: Google Drive / SAF Destination Folder
        runCatching {
            val treeUri = FolderSyncManager.getPersistedTreeUri(appContext) ?: return@runCatching
            val treeDoc = androidx.documentfile.provider.DocumentFile.fromTreeUri(appContext, treeUri)
                ?: return@runCatching
            for (child in treeDoc.listFiles()) {
                if (!child.isDirectory) continue
                val fname = child.name?.trim().orEmpty()
                if (fname.isBlank() || fname.startsWith(".") || fname.lowercase() in ignoredFolders) continue
                val msgFile = child.findFile(HtmlStorageWriter.MESSAGES_FILE_NAME)
                val extractedTitle = if (msgFile != null && msgFile.isFile) {
                    runCatching {
                        appContext.contentResolver.openInputStream(msgFile.uri)?.use { stream ->
                            val buf = ByteArray(6144)
                            val read = stream.read(buf)
                            if (read > 0) {
                                extractGroupTitleFromHtmlSnippet(String(buf, 0, read, Charsets.UTF_8))
                            } else null
                        }
                    }.getOrNull()
                } else null
                addCandidate(extractedTitle ?: fname, fname)
            }
        }

        return recoveredByLower.values.toList()
    }

    private fun extractGroupTitleFromHtmlSnippet(html: String?): String? {
        if (html.isNullOrBlank()) return null
        val h1Match = Regex("<h1[^>]*>(.*?)</h1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.getOrNull(1)
        val titleMatch = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.getOrNull(1)
        val raw = (h1Match ?: titleMatch)?.replace(Regex("<[^>]+>"), "")?.trim() ?: return null
        val decoded = raw
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace(Regex("\\s*[-–—|]\\s*WADriveSync.*$", RegexOption.IGNORE_CASE), "")
            .trim()
        return decoded.takeIf { it.isNotBlank() && !it.equals("WADriveSync", ignoreCase = true) }
    }

    private fun saveTrackedGroupsToPrefs(groups: List<String>) {
        val array = JSONArray()
        groups.forEach { array.put(it) }
        prefs.edit().putString(KEY_TRACKED_GROUPS_JSON, array.toString()).apply()
    }

    private fun saveGroupConfigsToPrefs(configs: Map<String, TrackedGroupConfig>) {
        val array = JSONArray()
        for ((idx, cfg) in configs.values.withIndex()) {
            array.put(
                JSONObject()
                    .put("whatsappTitle", cfg.whatsappTitle)
                    .put("displayName", cfg.displayName)
                    .put("folderName", cfg.folderName)
                    .put("orderIndex", cfg.orderIndex.takeIf { it >= 0 } ?: idx)
                    .put("driveLink", cfg.driveLink)
                    .put("alwaysAutoSyncImmediate", cfg.alwaysAutoSyncImmediate)
                    .put("syncEnabled", cfg.syncEnabled)
                    .put("isIncognito", cfg.isIncognito)
                    .put("obfuscateFolderName", cfg.obfuscateFolderName)
                    .put("mentionAlertEnabled", cfg.mentionAlertEnabled)
                    .put("initialHistoryScannedAtMs", cfg.initialHistoryScannedAtMs)
                    .apply {
                        if (cfg.filters.hasActiveFilters) {
                            put("filters", FullBackupManager.serializeGroupFiltersJson(cfg.filters))
                        }
                        val normAccent = AppearanceConfig.normalizeCustomAccentHex(cfg.customAccentHex)
                        if (normAccent != null) {
                            put("customAccentHex", normAccent)
                        }
                        if (!cfg.avatarDataUri.isNullOrBlank()) {
                            put("avatarDataUri", cfg.avatarDataUri)
                        }
                        if (cfg.avatarUpdatedAtMs > 0L) {
                            put("avatarUpdatedAtMs", cfg.avatarUpdatedAtMs)
                        }
                        if (!cfg.lastIconHash.isNullOrBlank()) {
                            put("lastIconHash", cfg.lastIconHash)
                        }
                        if (!cfg.chatJid.isNullOrBlank()) {
                            put("chatJid", cfg.chatJid)
                        }
                        cfg.pinnedMessage?.let { pin ->
                            put(
                                "pinnedMessage",
                                JSONObject().apply {
                                    put("messageText", pin.messageText)
                                    if (!pin.senderName.isNullOrBlank()) put("senderName", pin.senderName)
                                    put("updatedAtMs", pin.updatedAtMs)
                                }
                            )
                        }
                    }
            )
        }
        prefs.edit().putString(KEY_GROUP_CONFIGS_JSON, array.toString()).apply()
    }

    private fun readGroupConfigsFromPrefs(): Map<String, TrackedGroupConfig> {
        val raw = prefs.getString(KEY_GROUP_CONFIGS_JSON, null) ?: return emptyMap()
        return runCatching {
            val array = JSONArray(raw)
            buildMap {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val waTitle = NotificationParser.cleanTitle(obj.optString("whatsappTitle", ""))
                    if (waTitle.isBlank()) continue
                    val displayName = NotificationParser.cleanBiDi(obj.optString("displayName", waTitle))
                        .ifBlank { waTitle }
                    val folderName = obj.optString("folderName", "").trim()
                        .ifBlank { HtmlGenerator.sanitizeFolderName(waTitle) }
                    val orderIdx = obj.optInt("orderIndex", i)
                    val driveLink = obj.optString("driveLink", "").trim()
                    val alwaysImmediate = obj.optBoolean("alwaysAutoSyncImmediate", false)
                    val syncEnabled = obj.optBoolean("syncEnabled", true)
                    val isIncognito = obj.optBoolean("isIncognito", false)
                    val obfuscateFolderName = obj.optBoolean("obfuscateFolderName", false)
                    val mentionAlertEnabled = obj.optBoolean("mentionAlertEnabled", false)
                    val initialHistoryScannedAtMs = obj.optLong("initialHistoryScannedAtMs", 0L).coerceAtLeast(0L)
                    val filters = FullBackupManager.parseGroupFiltersJson(obj.optJSONObject("filters"))
                    val customAccentHex = AppearanceConfig.normalizeCustomAccentHex(obj.optString("customAccentHex", ""))
                    val avatarUri = obj.optString("avatarDataUri", "").trim()
                        .takeIf { it.startsWith("data:image/") && it.length <= MediaSyncHelper.MAX_GROUP_AVATAR_DATA_URI_LENGTH }
                    val avatarUpdatedAt = obj.optLong("avatarUpdatedAtMs", 0L).coerceAtLeast(0L)
                    val lastIconHash = obj.optString("lastIconHash", "").trim()
                        .takeIf { it.isNotBlank() }
                        ?: MediaSyncHelper.computeDataUriIconHash(avatarUri)
                    val chatJid = obj.optString("chatJid", "").trim().takeIf { it.isNotBlank() }
                    val pinnedMsg = obj.optJSONObject("pinnedMessage")?.let { pObj ->
                        val txt = NotificationParser.cleanBiDi(pObj.optString("messageText", "")).trim()
                        if (txt.isBlank()) null
                        else PinnedMessageInfo(
                            messageText = txt,
                            senderName = pObj.optString("senderName", "").trim().takeIf { it.isNotBlank() },
                            updatedAtMs = pObj.optLong("updatedAtMs", 0L)
                        )
                    }
                    put(
                        waTitle,
                        TrackedGroupConfig(
                            whatsappTitle = waTitle,
                            displayName = displayName,
                            folderName = folderName,
                            orderIndex = orderIdx,
                            driveLink = driveLink,
                            pinnedMessage = pinnedMsg,
                            alwaysAutoSyncImmediate = alwaysImmediate,
                            syncEnabled = syncEnabled,
                            avatarDataUri = avatarUri,
                            avatarUpdatedAtMs = avatarUpdatedAt,
                            lastIconHash = lastIconHash,
                            isIncognito = isIncognito,
                            obfuscateFolderName = obfuscateFolderName,
                            filters = filters,
                            customAccentHex = customAccentHex,
                            mentionAlertEnabled = mentionAlertEnabled,
                            initialHistoryScannedAtMs = initialHistoryScannedAtMs,
                            chatJid = chatJid
                        )
                    )
                }
            }
        }.getOrDefault(emptyMap())
    }

    private fun saveRecentChatTitlesToPrefs(titles: List<String>) {
        val array = JSONArray()
        titles.take(MAX_RECENT_CHAT_TITLES).forEach { array.put(it) }
        prefs.edit().putString(KEY_RECENT_CHAT_TITLES_JSON, array.toString()).apply()
    }

    private fun readRecentChatTitlesFromPrefs(): List<String> {
        val raw = prefs.getString(KEY_RECENT_CHAT_TITLES_JSON, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            var removedInvalid = false
            val cleaned = buildList {
                for (i in 0 until array.length()) {
                    val item = NotificationParser.stripMessageCountSuffix(
                        NotificationParser.cleanTitle(array.optString(i))
                    )
                    if (item.isNotBlank() && !isDisallowedRecentTitle(item)) {
                        add(item)
                    } else if (array.optString(i).isNotBlank()) {
                        removedInvalid = true
                    }
                }
            }
            if (removedInvalid) {
                saveRecentChatTitlesToPrefs(cleaned)
            }
            cleaned
        }.getOrDefault(emptyList())
    }

    private fun isDisallowedRecentTitle(title: String): Boolean {
        return NotificationParser.isInvalidChatTitle(title)
    }

    fun backfillSavedContactsAsync(triggerDriveSync: Boolean = true) {
        if (!com.veltz_org.wadrivesync.util.ContactsLookupHelper.hasReadContactsPermission(appContext)) {
            return
        }
        scope.launch {
            runCatching {
                val upgradedGroups = writeMutex.withLock {
                    ensureInitialStateLoadedLocked()
                    val upgraded = linkedSetOf<String>()
                    val changed = purgeCachedJunkAndDuplicatesLocked(upgradedGroupsOut = upgraded)
                    if (changed && upgraded.isNotEmpty()) {
                        scheduleDebouncedLocalFlushLocked(upgraded)
                        flushPendingLocalWritesLocked()
                    }
                    upgraded
                }
                if (triggerDriveSync && upgradedGroups.isNotEmpty()) {
                    scheduleDebouncedDestinationSync(upgradedGroups)
                }
            }
        }
    }

    private fun resolvePrivacySafeSenderName(rawSender: String?, groupName: String): String {
        val raw = rawSender?.let { NotificationParser.repairMojibake(it) }?.trim().orEmpty()
        if (raw.isBlank()) return ""
        val cleaned = NotificationParser.cleanSenderName(raw, groupName).ifBlank { raw }
        if (!NotificationParser.isStandalonePhoneNumberGhost(cleaned)) {
            return cleaned
        }
        val contactName = com.veltz_org.wadrivesync.util.ContactsLookupHelper.lookupDisplayNameByPhone(
            appContext,
            cleaned
        )
        if (!contactName.isNullOrBlank()) {
            NotificationParser.registerObservedSenderAlias(cleaned, contactName, groupName = groupName)
            return contactName
        }
        return cleaned
    }

    private fun purgeCachedJunkAndDuplicatesLocked(upgradedGroupsOut: MutableSet<String>? = null): Boolean {
        synchronized(diagnosticLock) {
            val currentRecent = _recentObservedChatTitles.value
            val cleanedRecent = currentRecent
                .filterNot(::isDisallowedRecentTitle)
                .map { NotificationParser.stripMessageCountSuffix(NotificationParser.cleanTitle(it)) }
                .filter { it.isNotBlank() && !isDisallowedRecentTitle(it) }
                .distinctBy { NotificationParser.normalizeGroupKey(it).ifBlank { it.lowercase() } }
            if (cleanedRecent != currentRecent) {
                _recentObservedChatTitles.value = cleanedRecent
                saveRecentChatTitlesToPrefs(cleanedRecent)
            }
        }

        val currentMap = _messagesByGroup.value
        val cleanedMap = LinkedHashMap<String, List<CapturedMessage>>(currentMap.size)
        var changed = false
        for ((groupKey, list) in currentMap) {
            val cfg = getConfigForGroup(groupKey)
            val groupDir = htmlWriter.getGroupDirectory(groupKey, cfg.folderName)
            val remappedFiles = runCatching {
                mediaSyncHelper.deduplicateGroupMediaDirectory(groupDir)
            }.getOrDefault(emptyMap())
            val remappedList = list.map { msg ->
                val rawRepairedSender = NotificationParser.repairMojibake(msg.senderName)
                val repairedSender = if (msg.isFromSelf) {
                    rawRepairedSender
                } else {
                    resolvePrivacySafeSenderName(rawRepairedSender, groupKey).ifBlank { rawRepairedSender.trim() }
                }
                val isBogusContactQuote = NotificationParser.isBogusContactActionQuote(msg.replyToSender, msg.replyToText)
                val repairedReplySender = if (isBogusContactQuote) {
                    null
                } else {
                    msg.replyToSender?.let { rawReply ->
                        if (rawReply.equals("You", ignoreCase = true) ||
                            rawReply == "אני" ||
                            rawReply == "את/ה" ||
                            rawReply == "אתה" ||
                            rawReply == "את"
                        ) {
                            "You"
                        } else {
                            resolvePrivacySafeSenderName(rawReply, groupKey).ifBlank { rawReply.trim() }
                        }
                    }
                }
                val repairedReplyText = if (isBogusContactQuote) {
                    null
                } else {
                    msg.replyToText?.let { rawQuote ->
                        NotificationParser.stripPhoneLeaksFromQuoteText(NotificationParser.repairMojibake(rawQuote))
                            .takeIf { it.isNotBlank() }
                    }
                }
                val rawRepairedBody = NotificationParser.repairMojibake(msg.messageText)
                val isRawContactCard = !msg.isDeleted && NotificationParser.isContactCardText(rawRepairedBody)
                val phoneStrippedLeading = if (isRawContactCard) {
                    rawRepairedBody.trim()
                } else {
                    NotificationParser.stripLeadingRawPhoneNumberLine(rawRepairedBody)
                }
                val updatedAtts = if (msg.attachments.isEmpty()) {
                    emptyList()
                } else {
                    msg.attachments.map { att ->
                        val baseAtt = remappedFiles[att.relativePath] ?: att
                        if (baseAtt.category == MediaCategory.IMAGES &&
                            (baseAtt.thumbnailDataUri.isNullOrBlank() || baseAtt.thumbnailDataUri.length > 50_000)
                        ) {
                            val localFile = File(groupDir, baseAtt.relativePath)
                            val recompressed = MediaSyncHelper.encodeCompressedJpegDataUriCached(appContext, localFile)
                            if (!recompressed.isNullOrBlank()) baseAtt.copy(thumbnailDataUri = recompressed) else baseAtt
                        } else {
                            baseAtt
                        }
                    }
                }
                val isMediaOrDocOrLoc = updatedAtts.isNotEmpty() ||
                    MediaSyncHelper.extractDocumentFilenameHint(phoneStrippedLeading) != null ||
                    NotificationParser.isLocationSignalText(phoneStrippedLeading) ||
                    NotificationParser.isGenericMediaPlaceholderOnly(phoneStrippedLeading) ||
                    phoneStrippedLeading.trimStart().startsWith("📷") ||
                    phoneStrippedLeading.trimStart().startsWith("🎥") ||
                    phoneStrippedLeading.trimStart().startsWith("🎤") ||
                    phoneStrippedLeading.trimStart().startsWith("🖼")
                val phoneStrippedBody = if (!isRawContactCard && isMediaOrDocOrLoc) {
                    NotificationParser.stripPhoneLeaksFromMediaText(phoneStrippedLeading)
                } else {
                    phoneStrippedLeading
                }
                val parsedPoll = if (!msg.isDeleted) PollParser.parse(phoneStrippedBody) else null
                val repairedBodyRaw = when {
                    parsedPoll != null -> PollParser.formatPollText(
                        question = parsedPoll.question,
                        options = parsedPoll.options,
                        selectionSubtitle = if (parsedPoll.hasExplicitSubtitle) parsedPoll.subtitle else null
                    )
                    updatedAtts.isNotEmpty() &&
                        NotificationParser.isStandalonePhoneNumberGhost(
                            HtmlGenerator.stripLeadingMediaEmojiWhenAttached(phoneStrippedBody, updatedAtts)
                        ) -> ""
                    else -> {
                        val strippedCamera = NotificationParser.stripStrayCameraPrefixFromLocation(phoneStrippedBody)
                        if (NotificationParser.isLocationSignalText(strippedCamera)) {
                            val strippedDomain = HtmlGenerator.stripTrailingLocationAttributionDomain(strippedCamera)
                                .ifBlank { strippedCamera }
                            val hasUrlOrCoords = HtmlGenerator.extractCoordinatesPair(strippedDomain) != null ||
                                HtmlGenerator.extractDirectMapsUrl(strippedDomain) != null
                            if (!hasUrlOrCoords && HtmlGenerator.isNonAddressLocationUiNoise(strippedDomain)) {
                                "Location: Shared Location"
                            } else {
                                strippedDomain
                            }
                        } else {
                            strippedCamera
                        }
                    }
                }
                val initialCleanedBody = if (!msg.isDeleted) {
                    NotificationParser.stripLeadingAvatarInitialLine(
                        body = repairedBodyRaw,
                        senderName = repairedSender,
                        hasMediaAttachments = updatedAtts.isNotEmpty()
                    )
                } else {
                    repairedBodyRaw
                }
                val repairedBody = if (!msg.isDeleted && NotificationParser.isContactCardText(initialCleanedBody)) {
                    val enriched = com.veltz_org.wadrivesync.util.ContactsLookupHelper.enrichContactCardText(
                        appContext,
                        initialCleanedBody
                    )
                    if (enriched != initialCleanedBody) {
                        upgradedGroupsOut?.add(groupKey)
                    }
                    enriched
                } else {
                    initialCleanedBody
                }
                if (repairedSender != msg.senderName ||
                    repairedReplySender != msg.replyToSender ||
                    repairedReplyText != msg.replyToText ||
                    repairedBody != msg.messageText ||
                    updatedAtts != msg.attachments
                ) {
                    if (repairedSender != msg.senderName ||
                        repairedReplySender != msg.replyToSender ||
                        repairedReplyText != msg.replyToText ||
                        repairedBody != msg.messageText
                    ) {
                        upgradedGroupsOut?.add(groupKey)
                    }
                    msg.copy(
                        senderName = repairedSender,
                        replyToSender = repairedReplySender,
                        replyToText = repairedReplyText,
                        messageText = repairedBody,
                        attachments = updatedAtts
                    )
                } else {
                    msg
                }
            }
            val filtered = remappedList.filterNot { HtmlGenerator.shouldExcludeMessage(it) }
            val deduped = MessageDeduplicator.deduplicateStoredMessages(filtered)
            if (remappedFiles.isNotEmpty() || deduped.size != list.size || deduped != list) {
                changed = true
            }
            cleanedMap[groupKey] = deduped
        }
        val pendingChanged = syncPendingDocumentsStateLocked(cleanedMap)
        if (changed || pendingChanged) {
            val groups = _trackedGroups.value
            _messagesByGroup.value = cleanedMap
            _lastCapturedMessage.value = cleanedMap.values.flatten().maxByOrNull { it.timestamp }
            persistStateToFile(groups, cleanedMap, currentConfigsList(groups))
        }
        return changed || pendingChanged
    }

    private fun readTrackedGroupsFromPrefs(): List<String> {
        val raw = prefs.getString(KEY_TRACKED_GROUPS_JSON, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = NotificationParser.cleanBiDi(array.optString(i))
                    if (item.isNotBlank()) add(item)
                }
            }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun getLatestTrackedGroups(): List<String> {
        val fromPrefs = readTrackedGroupsFromPrefs()
        if (fromPrefs.isNotEmpty()) {
            if (_trackedGroups.value != fromPrefs) {
                _trackedGroups.value = fromPrefs
            }
            return fromPrefs
        }

        // Never run blocking disk reads on the Android Main thread
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return _trackedGroups.value
        }

        if (storageFile.exists()) {
            val fromFile = runCatching {
                val decrypted = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage
                    .readEncryptedText(storageFile) ?: return@runCatching emptyList<String>()
                val root = JSONObject(decrypted)
                val arr = root.optJSONArray("trackedGroups") ?: JSONArray()
                buildList {
                    for (i in 0 until arr.length()) {
                        val name = NotificationParser.cleanBiDi(arr.optString(i))
                        if (name.isNotBlank()) add(name)
                    }
                }
            }.getOrDefault(emptyList())
            if (fromFile.isNotEmpty()) {
                _trackedGroups.value = fromFile
                saveTrackedGroupsToPrefs(fromFile)
                return fromFile
            }
        }

        val (fromDocs, _) = htmlWriter.loadPersistedConfigFromDocuments()
        if (fromDocs.isNotEmpty()) {
            _trackedGroups.value = fromDocs
            saveTrackedGroupsToPrefs(fromDocs)
            return fromDocs
        }

        return _trackedGroups.value
    }

    fun getExistingMessagesForGroup(groupName: String): List<CapturedMessage> {
        val currentMap = _messagesByGroup.value
        currentMap[groupName]?.let { return it }
        val matchedKey = NotificationParser.matchTrackedGroup(groupName, currentMap.keys.toList())
        return if (matchedKey != null) currentMap[matchedKey].orEmpty() else emptyList()
    }

    fun setGithubToken(token: String) {
        val normalized = AppUpdater.normalizeGithubToken(token).orEmpty()
        val stored = runCatching {
            com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.encryptSecretString(normalized)
        }.getOrElse { normalized }
        prefs.edit().putString(KEY_GITHUB_TOKEN, stored).commit()
        _githubToken.value = normalized
        scope.launch {
            writeMutex.withLock {
                htmlWriter.saveTrackedGroupsJson(
                    groups = _trackedGroups.value,
                    githubToken = normalized,
                    groupConfigs = currentConfigsList(),
                    webAppUrl = _webAppUrl.value
                )
            }
        }
    }

    fun setWebAppUrl(url: String) {
        val resolved = url.trim().ifBlank { DriveLinkerScript.DEFAULT_WEB_APP_URL }
        val stored = runCatching {
            com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.encryptSecretString(resolved)
        }.getOrElse { resolved }
        prefs.edit().putString(KEY_WEB_APP_URL, stored).apply()
        _webAppUrl.value = resolved
        if (resolved.isBlank()) {
            lastObservedDeployedScriptVersion = null
            lastObservedScriptVerificationStatus = null
        }
        recomputeAppsScriptUpdateBadge()
        scope.launch {
            writeMutex.withLock {
                htmlWriter.saveTrackedGroupsJson(
                    groups = _trackedGroups.value,
                    githubToken = _githubToken.value.takeIf { it.isNotBlank() },
                    groupConfigs = currentConfigsList(),
                    webAppUrl = resolved
                )
            }
            if (resolved.isNotBlank() && DriveLinkerScript.validateWebAppUrlFormat(resolved) == null) {
                runCatching {
                    val autoRes = DriveLinkerScript.ensureSetupAndRunSync(resolved)
                    logDiagnostic("LINKER", "Auto-setup Apps Script: ${autoRes.message}")
                }
            }
        }
    }

    fun setMessageDetectionMode(mode: MessageDetectionMode) {
        prefs.edit()
            .putString(KEY_MESSAGE_DETECTION_MODE, mode.prefValue)
            .putBoolean(KEY_INSTANT_MESSAGE_DETECTION, mode == MessageDetectionMode.INSTANT)
            .apply()
        _messageDetectionMode.value = mode
        _instantMessageDetection.value = (mode == MessageDetectionMode.INSTANT)
    }

    fun setMessageDetectionIntervalMinutes(minutes: Int) {
        val normalized = MessageDetectionMode.normalizeIntervalMinutes(minutes)
        prefs.edit().putInt(KEY_MESSAGE_DETECTION_INTERVAL_MINUTES, normalized).apply()
        _messageDetectionIntervalMinutes.value = normalized
    }

    fun setInstantMessageDetection(enabled: Boolean) {
        setMessageDetectionMode(if (enabled) MessageDetectionMode.INSTANT else MessageDetectionMode.BATTERY_SAVER)
    }

    fun clearLastSeenWhatsAppTitle() {
        _lastSeenWhatsAppTitle.value = null
    }

    fun cancelActiveChatMediaFollowUp() {
        // No-op: delayed follow-up media polling loops removed to prevent idle battery drain.
    }

    fun setLastSeenWhatsAppTitle(title: String) {
        val firstLine = title.lines().firstOrNull { it.isNotBlank() } ?: return
        val cleaned = NotificationParser.stripMessageCountSuffix(NotificationParser.cleanTitle(firstLine))
        if (cleaned.isBlank() || isDisallowedRecentTitle(cleaned)) return
        _lastSeenWhatsAppTitle.value = cleaned
        // Skip disk writes for already-tracked groups or chats already present in the recent list.
        if (NotificationParser.matchTrackedGroup(cleaned, _trackedGroups.value) != null) return
        val cleanedNorm = NotificationParser.normalizeGroupKey(cleaned)
        synchronized(diagnosticLock) {
            val current = _recentObservedChatTitles.value
            val alreadyKnown = current.any {
                NotificationParser.cleanTitle(it).equals(cleaned, ignoreCase = true) ||
                    (cleanedNorm.isNotBlank() && NotificationParser.normalizeGroupKey(it) == cleanedNorm)
            }
            if (alreadyKnown) return
            val filtered = current.filterNot(::isDisallowedRecentTitle)
            val updated = (listOf(cleaned) + filtered).take(MAX_RECENT_CHAT_TITLES)
            if (updated != _recentObservedChatTitles.value) {
                _recentObservedChatTitles.value = updated
                saveRecentChatTitlesToPrefs(updated)
            }
        }
    }

    fun dismissRecentObservedChatTitle(title: String) {
        val cleaned = NotificationParser.stripMessageCountSuffix(NotificationParser.cleanTitle(title))
        val targetKey = NotificationParser.normalizeGroupKey(cleaned)
        synchronized(diagnosticLock) {
            val current = _recentObservedChatTitles.value
            val updated = current.filterNot { candidate ->
                candidate.equals(title, ignoreCase = true) ||
                    NotificationParser.cleanTitle(candidate).equals(cleaned, ignoreCase = true) ||
                    (targetKey.isNotBlank() && NotificationParser.normalizeGroupKey(candidate) == targetKey)
            }
            if (updated != current) {
                _recentObservedChatTitles.value = updated
                saveRecentChatTitlesToPrefs(updated)
            }
        }
    }

    fun clearRecentObservedChatTitles() {
        synchronized(diagnosticLock) {
            if (_recentObservedChatTitles.value.isNotEmpty()) {
                _recentObservedChatTitles.value = emptyList()
                saveRecentChatTitlesToPrefs(emptyList())
            }
        }
    }

    fun getOutputDirectoryPath(): String = htmlWriter.getRootDirectory().absolutePath

    fun getIndexHtmlFile(): File = htmlWriter.getIndexFile()

    fun getGroupMessagesHtmlFile(groupName: String): File {
        val cfg = getConfigForGroup(groupName)
        return htmlWriter.getGroupMessagesFile(cfg.whatsappTitle, cfg.folderName)
    }

    private fun resolveInitialSetupCompleted(): Boolean {
        if (prefs.getBoolean(KEY_SETUP_COMPLETED, false)) return true
        val hasDriveFolder = runCatching { FolderSyncManager.getPersistedTreeUri(appContext) != null }.getOrDefault(false)
        val hasTrackedGroups = readTrackedGroupsFromPrefs().isNotEmpty()
        val autoComplete = shouldMarkSetupCompletedForExistingUser(
            explicitCompletedFlag = false,
            hasPersistedDriveFolder = hasDriveFolder,
            trackedGroupsCount = if (hasTrackedGroups) 1 else 0
        )
        if (autoComplete) {
            prefs.edit().putBoolean(KEY_SETUP_COMPLETED, true).commit()
        }
        return autoComplete
    }

    private fun markSetupCompletedQuietlyIfNeeded() {
        if (!prefs.getBoolean(KEY_SETUP_COMPLETED, false)) {
            prefs.edit().putBoolean(KEY_SETUP_COMPLETED, true).commit()
        }
        if (!_isSetupCompleted.value) {
            _isSetupCompleted.value = true
            runCatching { KeepAliveForegroundService.ensureRunningIfNeeded(appContext, "setup_auto") }
            runCatching { ServiceWatchdogWorker.schedule(appContext) }
        }
    }

    fun markSetupCompleted(completed: Boolean = true) {
        prefs.edit().putBoolean(KEY_SETUP_COMPLETED, completed).commit()
        _isSetupCompleted.value = completed
        if (completed) {
            runCatching { KeepAliveForegroundService.ensureRunningIfNeeded(appContext, "setup_completed") }
            runCatching { ServiceWatchdogWorker.schedule(appContext) }
            ensureIndexHtmlUpToDateAsync()
            // Never mark every tracked group dirty or force an auto-sync when finishing/skipping setup.
            rescheduleChargingWorkIfPending()
        }
    }

    fun setListenerConnected(connected: Boolean) {
        val prev = _isListenerConnected.value
        _isListenerConnected.value = connected
        if (prev != connected) {
            logDiagnostic(
                category = "SERVICE",
                detail = if (connected) "NotificationListener connected" else "NotificationListener disconnected"
            )
        }
    }

    fun setAccessibilityConnected(connected: Boolean) {
        val prev = _isAccessibilityConnected.value
        _isAccessibilityConnected.value = connected
        if (prev != connected) {
            logDiagnostic(
                category = "SERVICE",
                detail = if (connected) "AccessibilityService connected" else "AccessibilityService disconnected"
            )
        }
    }

    fun shouldRunQuietAppsScriptCheck(): Boolean {
        val hasFolder = !_selectedFolderName.value.isNullOrBlank()
        val url = _webAppUrl.value.trim()
        if (!hasFolder || url.isBlank() || DriveLinkerScript.validateWebAppUrlFormat(url) != null) {
            return false
        }
        val lastCheckedApp = prefs.getString(KEY_LAST_GAS_CHECK_APP_VERSION, "").orEmpty()
        return lastCheckedApp != BuildConfig.VERSION_NAME
    }

    fun markQuietAppsScriptCheckRan() {
        prefs.edit().putString(KEY_LAST_GAS_CHECK_APP_VERSION, BuildConfig.VERSION_NAME).apply()
    }

    fun recordAppsScriptRuntimeSynced(appVersion: String = BuildConfig.VERSION_NAME) {
        prefs.edit()
            .putString(KEY_LAST_SYNCED_GAS_RUNTIME_VERSION, appVersion)
            .putString(KEY_ACK_GAS_UPDATE_SIGNATURE, DriveLinkerScript.bundledRuntimeSignature(appVersion))
            .putString(KEY_LAST_GAS_CHECK_APP_VERSION, appVersion)
            .apply()
        recomputeAppsScriptUpdateBadge()
    }

    fun updateAppsScriptCheckState(
        deployedVersion: String?,
        status: DriveLinkerScript.ScriptVerificationStatus?
    ) {
        if (!deployedVersion.isNullOrBlank()) {
            lastObservedDeployedScriptVersion = deployedVersion
        }
        if (status != null) {
            lastObservedScriptVerificationStatus = status
        }
        if (status == DriveLinkerScript.ScriptVerificationStatus.VERIFIED &&
            !deployedVersion.isNullOrBlank() &&
            DriveLinkerScript.compareScriptVersions(deployedVersion, DriveLinkerScript.CANONICAL_SCRIPT_VERSION) >= 0
        ) {
            prefs.edit()
                .putString(KEY_ACK_GAS_UPDATE_SIGNATURE, DriveLinkerScript.bundledRuntimeSignature())
                .putString(KEY_LAST_SYNCED_GAS_RUNTIME_VERSION, BuildConfig.VERSION_NAME)
                .apply()
        }
        recomputeAppsScriptUpdateBadge()
    }

    fun markAppsScriptUpdateDone() {
        prefs.edit()
            .putString(KEY_ACK_GAS_UPDATE_SIGNATURE, DriveLinkerScript.bundledRuntimeSignature())
            .putString(KEY_LAST_SYNCED_GAS_RUNTIME_VERSION, BuildConfig.VERSION_NAME)
            .putString(KEY_LAST_GAS_CHECK_APP_VERSION, BuildConfig.VERSION_NAME)
            .apply()
        recomputeAppsScriptUpdateBadge()
    }

    fun recomputeAppsScriptUpdateBadge() {
        val decision = DriveLinkerScript.evaluateAppsScriptUpdateStatus(
            webAppUrl = _webAppUrl.value,
            deployedVersion = lastObservedDeployedScriptVersion,
            verificationStatus = lastObservedScriptVerificationStatus,
            lastSyncedRuntimeVersion = prefs.getString(KEY_LAST_SYNCED_GAS_RUNTIME_VERSION, null),
            acknowledgedSignature = prefs.getString(KEY_ACK_GAS_UPDATE_SIGNATURE, null)
        )
        _appsScriptUpdateAvailable.value = decision.updateAvailable
        _appsScriptStatusLabel.value = decision.statusLabel
    }

    fun setDriveSyncMode(mode: DriveSyncMode) {
        val effectiveMode = normalizeUiDriveSyncMode(mode)
        val prev = _driveSyncMode.value
        prefs.edit().putString(KEY_DRIVE_SYNC_MODE, effectiveMode.prefValue).apply()
        _driveSyncMode.value = effectiveMode
        _isCharging.value = isDeviceCharging()
        if (prev != effectiveMode) {
            logDiagnostic(
                category = "BATTERY",
                detail = "Drive sync mode changed: $prev -> $effectiveMode"
            )
            syncDebounceJob?.cancel()
            unlinkedBackfillJob?.cancel()
            runCatching {
                FolderSyncWorker.cancelScheduledModeWork(appContext)
                FolderSyncWorker.cancelAllNonChargingWork(appContext)
            }
            if (hasPendingSyncWork()) {
                scheduleSyncForCurrentMode()
            }
        }
    }

    fun setDriveSyncIntervalMinutes(minutes: Int) {
        val normalized = DriveSyncMode.normalizeIntervalMinutes(minutes)
        prefs.edit().putInt(KEY_DRIVE_SYNC_INTERVAL_MINUTES, normalized).apply()
        _driveSyncIntervalMinutes.value = normalized
    }

    fun currentAppearanceConfig(): AppearanceConfig = AppearanceConfig(
        themeMode = _appThemeMode.value,
        accentPreset = _appAccentPreset.value,
        pureBlackOled = _pureBlackOled.value,
        syncThemeToDrive = _syncThemeToDrive.value,
        customAccentHex = _customAccentHex.value,
        customBackgroundHex = _customBackgroundHex.value,
        customCardHex = _customCardHex.value,
        customTextHex = _customTextHex.value,
        density = _appDensity.value,
        fontScale = _appFontScale.value,
        useSystemFont = _useSystemFont.value,
        bubbleStyle = _appBubbleStyle.value,
        timeFormat = _appTimeFormat.value,
        dateFormat = _appDateFormat.value,
        showMediaPreviews = _showMediaPreviews.value,
        showLinkPreviews = _showLinkPreviews.value,
        customArchiveTitle = _customArchiveTitle.value
    )

    fun currentAppearanceSignature(): String = currentAppearanceConfig().toSignature()

    fun currentDriveAppearanceSignature(): String = currentAppearanceConfig().toDriveSignature()

    private fun refreshAppearanceConfigFlow() {
        _appearanceConfig.value = currentAppearanceConfig()
    }

    fun setAppThemeMode(mode: AppThemeMode) {
        if (_appThemeMode.value == mode) return
        prefs.edit().putString(KEY_APP_THEME_MODE, mode.prefValue).apply()
        _appThemeMode.value = mode
        refreshAppearanceConfigFlow()
        onAppearancePrefUpdatedInMemory()
    }

    fun setAppAccentPreset(preset: AppAccentPreset) {
        val clearCustom = _customAccentHex.value != null ||
            _customBackgroundHex.value != null ||
            _customCardHex.value != null ||
            _customTextHex.value != null
        if (_appAccentPreset.value == preset && !clearCustom) return
        prefs.edit()
            .putString(KEY_APP_ACCENT_PRESET, preset.prefValue)
            .remove(KEY_CUSTOM_ACCENT_HEX)
            .remove(KEY_CUSTOM_BACKGROUND_HEX)
            .remove(KEY_CUSTOM_CARD_HEX)
            .remove(KEY_CUSTOM_TEXT_HEX)
            .apply()
        _appAccentPreset.value = preset
        _customAccentHex.value = null
        _customBackgroundHex.value = null
        _customCardHex.value = null
        _customTextHex.value = null
        refreshAppearanceConfigFlow()
        onAppearancePrefUpdatedInMemory()
    }

    fun setCustomAccentHex(rawHex: String?, clearSurfaceAndText: Boolean = false) {
        val normalized = AppearanceConfig.normalizeCustomAccentHex(rawHex)
        val clearedOther = clearSurfaceAndText && (
            _customBackgroundHex.value != null ||
                _customCardHex.value != null ||
                _customTextHex.value != null
            )
        if (_customAccentHex.value == normalized && !clearedOther) return
        prefs.edit().apply {
            if (normalized == null) remove(KEY_CUSTOM_ACCENT_HEX) else putString(KEY_CUSTOM_ACCENT_HEX, normalized)
            if (clearSurfaceAndText) {
                remove(KEY_CUSTOM_BACKGROUND_HEX)
                remove(KEY_CUSTOM_CARD_HEX)
                remove(KEY_CUSTOM_TEXT_HEX)
            }
        }.apply()
        _customAccentHex.value = normalized
        if (clearSurfaceAndText) {
            _customBackgroundHex.value = null
            _customCardHex.value = null
            _customTextHex.value = null
        }
        refreshAppearanceConfigFlow()
        onAppearancePrefUpdatedInMemory()
    }

    fun setCustomBackgroundHex(rawHex: String?) {
        val normalized = AppearanceConfig.normalizeCustomAccentHex(rawHex)
        if (_customBackgroundHex.value == normalized) return
        prefs.edit().apply {
            if (normalized == null) remove(KEY_CUSTOM_BACKGROUND_HEX) else putString(KEY_CUSTOM_BACKGROUND_HEX, normalized)
        }.apply()
        _customBackgroundHex.value = normalized
        refreshAppearanceConfigFlow()
        onAppearancePrefUpdatedInMemory()
    }

    fun setCustomCardHex(rawHex: String?) {
        val normalized = AppearanceConfig.normalizeCustomAccentHex(rawHex)
        if (_customCardHex.value == normalized) return
        prefs.edit().apply {
            if (normalized == null) remove(KEY_CUSTOM_CARD_HEX) else putString(KEY_CUSTOM_CARD_HEX, normalized)
        }.apply()
        _customCardHex.value = normalized
        refreshAppearanceConfigFlow()
        onAppearancePrefUpdatedInMemory()
    }

    fun setCustomTextHex(rawHex: String?) {
        val normalized = AppearanceConfig.normalizeCustomAccentHex(rawHex)
        if (_customTextHex.value == normalized) return
        prefs.edit().apply {
            if (normalized == null) remove(KEY_CUSTOM_TEXT_HEX) else putString(KEY_CUSTOM_TEXT_HEX, normalized)
        }.apply()
        _customTextHex.value = normalized
        refreshAppearanceConfigFlow()
        onAppearancePrefUpdatedInMemory()
    }

    fun setCustomColorForRole(role: ColorTargetRole, rawHex: String?) {
        when (role) {
            ColorTargetRole.BACKGROUND -> setCustomBackgroundHex(rawHex)
            ColorTargetRole.CARD -> setCustomCardHex(rawHex)
            ColorTargetRole.ACCENT -> setCustomAccentHex(rawHex, clearSurfaceAndText = false)
            ColorTargetRole.TEXT -> setCustomTextHex(rawHex)
        }
    }

    fun clearAllCustomColors() {
        if (_customAccentHex.value == null &&
            _customBackgroundHex.value == null &&
            _customCardHex.value == null &&
            _customTextHex.value == null
        ) return
        prefs.edit()
            .remove(KEY_CUSTOM_ACCENT_HEX)
            .remove(KEY_CUSTOM_BACKGROUND_HEX)
            .remove(KEY_CUSTOM_CARD_HEX)
            .remove(KEY_CUSTOM_TEXT_HEX)
            .apply()
        _customAccentHex.value = null
        _customBackgroundHex.value = null
        _customCardHex.value = null
        _customTextHex.value = null
        refreshAppearanceConfigFlow()
        onAppearancePrefUpdatedInMemory()
    }

    fun setPureBlackOled(enabled: Boolean) {
        if (_pureBlackOled.value == enabled) return
        prefs.edit().putBoolean(KEY_PURE_BLACK_OLED, enabled).apply()
        _pureBlackOled.value = enabled
        refreshAppearanceConfigFlow()
        onAppearancePrefUpdatedInMemory()
    }

    fun setThemeAndOledMode(mode: AppThemeMode, pureBlackOled: Boolean) {
        if (_appThemeMode.value == mode && _pureBlackOled.value == pureBlackOled) return
        prefs.edit()
            .putString(KEY_APP_THEME_MODE, mode.prefValue)
            .putBoolean(KEY_PURE_BLACK_OLED, pureBlackOled)
            .apply()
        _appThemeMode.value = mode
        _pureBlackOled.value = pureBlackOled
        refreshAppearanceConfigFlow()
        onAppearancePrefUpdatedInMemory()
    }

    fun setAppDensity(density: AppDensity) {
        if (_appDensity.value == density) return
        prefs.edit().putString(KEY_APP_DENSITY, density.prefValue).apply()
        _appDensity.value = density
        refreshAppearanceConfigFlow()
        onAppearancePrefUpdatedInMemory()
    }

    fun setAppFontScale(fontScale: AppFontScale) {
        if (_appFontScale.value == fontScale) return
        prefs.edit().putString(KEY_APP_FONT_SCALE, fontScale.prefValue).apply()
        _appFontScale.value = fontScale
        refreshAppearanceConfigFlow()
        onAppearancePrefUpdatedInMemory()
    }

    fun setUseSystemFont(enabled: Boolean) {
        if (_useSystemFont.value == enabled) return
        prefs.edit().putBoolean(KEY_USE_SYSTEM_FONT, enabled).apply()
        _useSystemFont.value = enabled
        refreshAppearanceConfigFlow()
        onAppearancePrefUpdatedInMemory()
    }

    fun setAppBubbleStyle(bubbleStyle: AppBubbleStyle) {
        if (_appBubbleStyle.value == bubbleStyle) return
        prefs.edit().putString(KEY_APP_BUBBLE_STYLE, bubbleStyle.prefValue).apply()
        _appBubbleStyle.value = bubbleStyle
        refreshAppearanceConfigFlow()
        onAppearancePrefUpdatedInMemory()
    }

    fun setAppTimeFormat(timeFormat: AppTimeFormat) {
        if (_appTimeFormat.value == timeFormat) return
        prefs.edit().putString(KEY_APP_TIME_FORMAT, timeFormat.prefValue).apply()
        _appTimeFormat.value = timeFormat
        refreshAppearanceConfigFlow()
        onAppearancePrefUpdatedInMemory()
    }

    fun setAppDateFormat(dateFormat: AppDateFormat) {
        if (_appDateFormat.value == dateFormat) return
        prefs.edit().putString(KEY_APP_DATE_FORMAT, dateFormat.prefValue).apply()
        _appDateFormat.value = dateFormat
        refreshAppearanceConfigFlow()
        onAppearancePrefUpdatedInMemory()
    }

    fun setShowMediaPreviews(enabled: Boolean) {
        if (_showMediaPreviews.value == enabled) return
        prefs.edit().putBoolean(KEY_SHOW_MEDIA_PREVIEWS, enabled).apply()
        _showMediaPreviews.value = enabled
        refreshAppearanceConfigFlow()
        onAppearancePrefUpdatedInMemory()
    }

    fun setShowLinkPreviews(enabled: Boolean) {
        if (_showLinkPreviews.value == enabled) return
        prefs.edit().putBoolean(KEY_SHOW_LINK_PREVIEWS, enabled).apply()
        _showLinkPreviews.value = enabled
        refreshAppearanceConfigFlow()
        onAppearancePrefUpdatedInMemory()
    }

    fun setCustomArchiveTitle(rawTitle: String) {
        val sanitized = AppearanceConfig.sanitizeArchiveTitle(rawTitle)
        if (_customArchiveTitle.value == sanitized) return
        prefs.edit().apply {
            if (sanitized.isBlank()) remove(KEY_CUSTOM_ARCHIVE_TITLE) else putString(KEY_CUSTOM_ARCHIVE_TITLE, sanitized)
        }.apply()
        _customArchiveTitle.value = sanitized
        refreshAppearanceConfigFlow()
        onAppearancePrefUpdatedInMemory()
    }

    fun resetAppearanceToDefaults() {
        val defaults = AppearanceConfig(syncThemeToDrive = _syncThemeToDrive.value)
        prefs.edit()
            .putString(KEY_APP_THEME_MODE, defaults.themeMode.prefValue)
            .putString(KEY_APP_ACCENT_PRESET, defaults.accentPreset.prefValue)
            .putBoolean(KEY_PURE_BLACK_OLED, defaults.pureBlackOled)
            .remove(KEY_CUSTOM_ACCENT_HEX)
            .remove(KEY_CUSTOM_BACKGROUND_HEX)
            .remove(KEY_CUSTOM_CARD_HEX)
            .remove(KEY_CUSTOM_TEXT_HEX)
            .putString(KEY_APP_DENSITY, defaults.density.prefValue)
            .putString(KEY_APP_FONT_SCALE, defaults.fontScale.prefValue)
            .putBoolean(KEY_USE_SYSTEM_FONT, defaults.useSystemFont)
            .putString(KEY_APP_BUBBLE_STYLE, defaults.bubbleStyle.prefValue)
            .putString(KEY_APP_TIME_FORMAT, defaults.timeFormat.prefValue)
            .putString(KEY_APP_DATE_FORMAT, defaults.dateFormat.prefValue)
            .putBoolean(KEY_SHOW_MEDIA_PREVIEWS, defaults.showMediaPreviews)
            .putBoolean(KEY_SHOW_LINK_PREVIEWS, defaults.showLinkPreviews)
            .remove(KEY_CUSTOM_ARCHIVE_TITLE)
            .apply()
        _appThemeMode.value = defaults.themeMode
        _appAccentPreset.value = defaults.accentPreset
        _pureBlackOled.value = defaults.pureBlackOled
        _customAccentHex.value = null
        _customBackgroundHex.value = null
        _customCardHex.value = null
        _customTextHex.value = null
        _appDensity.value = defaults.density
        _appFontScale.value = defaults.fontScale
        _useSystemFont.value = defaults.useSystemFont
        _appBubbleStyle.value = defaults.bubbleStyle
        _appTimeFormat.value = defaults.timeFormat
        _appDateFormat.value = defaults.dateFormat
        _showMediaPreviews.value = defaults.showMediaPreviews
        _showLinkPreviews.value = defaults.showLinkPreviews
        _customArchiveTitle.value = ""
        refreshAppearanceConfigFlow()
        onAppearancePrefUpdatedInMemory()
    }

    fun setSyncThemeToDrive(enabled: Boolean) {
        if (_syncThemeToDrive.value == enabled) return
        prefs.edit().putBoolean(KEY_SYNC_THEME_TO_DRIVE, enabled).apply()
        _syncThemeToDrive.value = enabled
        refreshAppearanceConfigFlow()
        // Updating the toggle inside Appearance never triggers an immediate Drive sync on tap.
    }

    /**
     * Explicit on-demand theme push for the compact "Apply to Drive Now" action when
     * [syncThemeToDrive] is enabled.
     */
    fun applyThemeToDriveNow() {
        val enabledGroups = _trackedGroups.value.filter { isGroupSyncEnabled(it) }
        if (enabledGroups.isNotEmpty()) {
            synchronized(pendingSyncLock) {
                pendingDirtyGroups.addAll(enabledGroups)
                pendingIndexOnlySync = true
                pendingQueuedItemCount = maxOf(pendingQueuedItemCount, enabledGroups.size)
                if (firstPendingSyncQueuedAtMs == 0L) {
                    firstPendingSyncQueuedAtMs = System.currentTimeMillis()
                }
                persistPendingSyncFlagsLocked()
                refreshQueuedSyncCountLocked()
            }
        }
        syncToDestinationFolderAsync(forceFullSync = true, isManualUserTrigger = true)
    }

    /**
     * Appearance taps update in-app Compose StateFlows & prefs immediately with ZERO disk HTML
     * rebuilds and ZERO Drive sync triggers. All local HTML refresh and optional Drive sync are
     * deferred until the user leaves the Appearance screen via [commitAppearanceChangesOnExit].
     */
    private fun onAppearancePrefUpdatedInMemory() {
        val currentSig = currentAppearanceSignature()
        if (currentSig != lastLocalHtmlAppearanceSig) {
            isLocalIndexHtmlStale = true
        }
    }

    /**
     * Called once when leaving the Appearance screen.
     * - When [syncThemeToDrive] is OFF (default), triggers ZERO Drive syncs and ZERO Drive dirty
     *   flags; only refreshes local in-app reader HTML quietly if local appearance changed.
     * - When [syncThemeToDrive] is ON, compares the final Drive theme state against both
     *   [initialSessionDriveSignature] and [lastSyncedAppearanceSig], triggering at most ONE
     *   Drive sync only if the final state actually changed.
     */
    fun commitAppearanceChangesOnExit(initialSessionDriveSignature: String? = null) {
        val finalLocalSig = currentAppearanceSignature()
        val finalDriveSig = currentDriveAppearanceSignature()
        val syncToDrive = _syncThemeToDrive.value
        val enabledGroupsSnapshot = _trackedGroups.value.filter { isGroupSyncEnabled(it) }
        val plan = planAppearanceExitAction(
            finalSignature = finalLocalSig,
            lastLocalHtmlSignature = lastLocalHtmlAppearanceSig,
            lastSyncedSignature = lastSyncedAppearanceSig,
            driveSyncMode = _driveSyncMode.value,
            trackedGroupsCount = enabledGroupsSnapshot.size,
            syncThemeToDrive = syncToDrive,
            initialSessionDriveSignature = initialSessionDriveSignature,
            finalDriveSignature = finalDriveSig
        )

        if (plan.shouldCancelAppearanceOnlySync) {
            synchronized(pendingSyncLock) {
                if (pendingAppearanceOnlySync) {
                    pendingAppearanceOnlySync = false
                    pendingDirtyGroups.clear()
                    pendingIndexOnlySync = false
                    pendingQueuedItemCount = 0
                    firstPendingSyncQueuedAtMs = 0L
                    persistPendingSyncFlagsLocked()
                    refreshQueuedSyncCountLocked()
                }
            }
            syncDebounceJob?.cancel()
        }

        if (plan.shouldQueueDriveSync) {
            synchronized(pendingSyncLock) {
                val queueWasEmpty = !pendingFullSync && pendingDirtyGroups.isEmpty() && !pendingIndexOnlySync
                pendingAppearanceOnlySync = queueWasEmpty
                pendingDirtyGroups.addAll(enabledGroupsSnapshot)
                pendingIndexOnlySync = true
                pendingQueuedItemCount = maxOf(pendingQueuedItemCount, enabledGroupsSnapshot.size)
                if (firstPendingSyncQueuedAtMs == 0L) {
                    firstPendingSyncQueuedAtMs = System.currentTimeMillis()
                }
                persistPendingSyncFlagsLocked()
                refreshQueuedSyncCountLocked()
            }
        }

        if (!plan.shouldRewriteLocalHtml && !plan.shouldTriggerImmediateDriveSync) {
            if (plan.shouldQueueDriveSync && !isDeviceCharging()) {
                rescheduleChargingWorkIfPending()
            }
            return
        }

        themeLocalRefreshJob?.cancel()
        themeLocalRefreshJob = scope.launch {
            if (plan.shouldRewriteLocalHtml) {
                writeMutex.withLock {
                    ensureInitialStateLoadedLocked()
                    val groups = _trackedGroups.value
                    dirtyLocalHtmlGroupsSinceRender.addAll(groups)
                    val ok = runCatching {
                        htmlWriter.writeAllHtml(
                            trackedGroups = groups,
                            messagesByGroup = _messagesByGroup.value,
                            displayNamesByGroup = currentDisplayNamesMap(groups),
                            folderNamesByGroup = currentFolderNamesMap(groups),
                            driveLinksByGroup = currentDriveLinksMap(groups),
                            skipUncachedThumbnails = true,
                            pinnedMessagesByGroup = currentPinnedMessagesMap(groups),
                            avatarDataUrisByGroup = currentAvatarDataUrisMap(groups)
                        )
                    }.getOrDefault(false)
                    _lastHtmlSyncSucceeded.value = ok
                    if (ok) {
                        lastLocalHtmlAppearanceSig = currentAppearanceSignature()
                        isLocalIndexHtmlStale = false
                        dirtyLocalHtmlGroupsSinceRender.clear()
                        _htmlSyncVersion.value = _htmlSyncVersion.value + 1
                    }
                }
            }
            if (plan.shouldTriggerImmediateDriveSync && _syncThemeToDrive.value && currentDriveAppearanceSignature() != lastSyncedAppearanceSig) {
                scheduleSyncForCurrentMode()
            } else if (plan.shouldQueueDriveSync && _syncThemeToDrive.value) {
                if (canUploadNow(force = false, reason = "appearanceExit")) {
                    scheduleSyncForCurrentMode()
                } else {
                    rescheduleChargingWorkIfPending()
                }
            }
        }
    }

    fun setLastNotificationDiagnostic(message: String) {
        _lastNotificationDiagnostic.value = message
    }

    private fun formatDiagnosticTimestamp(timestampMs: Long = System.currentTimeMillis()): String {
        return java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date(timestampMs))
    }

    private fun loadDiagnosticEventsFromDisk() {
        val lines = runCatching {
            if (!diagnosticsFile.exists()) return
            com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.readEncryptedLines(diagnosticsFile)
                .map { NotificationParser.stripEmojisForLog(it.trimEnd()) }
                .filter { it.isNotBlank() && !it.contains("canUploadNow(") }
                .take(MAX_DIAGNOSTIC_EVENTS)
        }.getOrDefault(emptyList())
        if (lines.isNotEmpty()) {
            synchronized(diagnosticLock) {
                _diagnosticEvents.value = lines
                _lastNotificationDiagnostic.value = lines.firstOrNull { !it.contains("[BATTERY]") }
            }
        }
    }

    private fun scheduleDiagnosticPersist() {
        diagnosticPersistJob?.cancel()
        diagnosticPersistJob = scope.launch {
            delay(3_000L)
            val snapshot = synchronized(diagnosticLock) { _diagnosticEvents.value }
            runCatching {
                com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage
                    .writeEncryptedText(diagnosticsFile, snapshot.joinToString("\n"))
            }
        }
    }

    private fun appendFormattedDiagnosticLine(
        formattedLine: String,
        deduplicateTopRepeated: Boolean,
        publishToUserStatus: Boolean = true
    ) {
        synchronized(diagnosticLock) {
            val current = _diagnosticEvents.value.toMutableList()
            if (deduplicateTopRepeated && current.isNotEmpty()) {
                val topWithoutTime = current[0].substringAfter('[').let { "[$it" }
                val newWithoutTime = formattedLine.substringAfter('[').let { "[$it" }
                if (topWithoutTime == newWithoutTime) {
                    current[0] = formattedLine
                    _diagnosticEvents.value = current
                    if (publishToUserStatus) {
                        _lastNotificationDiagnostic.value = formattedLine
                    }
                    scheduleDiagnosticPersist()
                    return
                }
            }
            current.add(0, formattedLine)
            _diagnosticEvents.value = if (current.size > MAX_DIAGNOSTIC_EVENTS) {
                current.take(MAX_DIAGNOSTIC_EVENTS)
            } else {
                current
            }
            if (publishToUserStatus) {
                _lastNotificationDiagnostic.value = formattedLine
            }
        }
        scheduleDiagnosticPersist()
    }

    fun logDiagnostic(
        category: String,
        detail: String,
        target: String? = null,
        deduplicateTopRepeated: Boolean = false
    ) {
        val nowStr = formatDiagnosticTimestamp()
        val safeCat = category.trim().ifBlank { "INFO" }.uppercase()
        val cleanDetail = NotificationParser.stripEmojisForLog(
            NotificationParser.redactSensitiveForLog(
                NotificationParser.cleanBiDi(detail)
            )
        )
            .replace('\n', ' ')
            .replace('\r', ' ')
            .take(260)
        val cleanTarget = target?.let {
            NotificationParser.stripEmojisForLog(
                NotificationParser.redactSensitiveForLog(
                    NotificationParser.cleanBiDi(it)
                )
            )
                .replace('\n', ' ')
                .replace('\r', ' ')
                .take(50)
                .trim()
        }?.takeIf { it.isNotBlank() }
        val formattedLine = if (cleanTarget != null) {
            "$nowStr [$safeCat] \"$cleanTarget\" - $cleanDetail"
        } else {
            "$nowStr [$safeCat] $cleanDetail"
        }
        val showInUserStatus = safeCat != "BATTERY" && !cleanDetail.contains("canUploadNow(")
        appendFormattedDiagnosticLine(
            formattedLine = formattedLine,
            deduplicateTopRepeated = deduplicateTopRepeated,
            publishToUserStatus = showInUserStatus
        )
    }

    fun recordDiagnosticEvent(
        source: String,
        rawTitle: String,
        reason: String,
        deduplicateTopRepeated: Boolean = false
    ) {
        val nowStr = formatDiagnosticTimestamp()
        val safeTitle = NotificationParser.stripEmojisForLog(
            NotificationParser.redactSensitiveForLog(
                NotificationParser.cleanBiDi(rawTitle)
            )
        )
            .replace('\n', ' ')
            .replace('\r', ' ')
            .take(50)
            .ifBlank { "WhatsApp" }
        val safeReason = NotificationParser.stripEmojisForLog(
            NotificationParser.redactSensitiveForLog(reason)
        )
        val cat = when {
            safeReason.startsWith("Skipped", ignoreCase = true) ||
                safeReason.startsWith("Dropped", ignoreCase = true) -> "DROP/$source"
            safeReason.startsWith("Saved", ignoreCase = true) ||
                safeReason.startsWith("Updated", ignoreCase = true) -> "CAPTURE/$source"
            else -> source
        }
        val formattedLine = "$nowStr [$cat] \"$safeTitle\" - $safeReason"
        appendFormattedDiagnosticLine(
            formattedLine = formattedLine,
            deduplicateTopRepeated = deduplicateTopRepeated,
            publishToUserStatus = !cat.startsWith("DROP/")
        )
    }

    fun clearDiagnosticEvents() {
        diagnosticPersistJob?.cancel()
        CrashLogger.clearCrashLog(appContext)
        synchronized(diagnosticLock) {
            _diagnosticEvents.value = emptyList()
            _lastNotificationDiagnostic.value = null
            runCatching {
                if (diagnosticsFile.exists()) diagnosticsFile.delete()
            }
        }
    }

    suspend fun exportFullBackupJson(
        selectedGroupTitles: Set<String>? = null
    ): Pair<String, FullBackupManager.BackupSummary> = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            ensureInitialStateLoadedLocked()
            flushPendingLocalWritesLocked()
            val allGroups = _trackedGroups.value.toList()
            val selectedNorms = selectedGroupTitles?.map { NotificationParser.normalizeGroupKey(it) }?.toSet()
            val groups = if (selectedNorms == null) {
                allGroups
            } else {
                allGroups.filter { NotificationParser.normalizeGroupKey(it) in selectedNorms }
            }
            val isPartial = selectedGroupTitles != null
            val configs = currentConfigsList(groups)
            val messages = _messagesByGroup.value
                .filterKeys { key -> selectedNorms == null || NotificationParser.normalizeGroupKey(key) in selectedNorms }
                .mapValues { it.value.toList() }
            val pendingDocs = synchronized(pendingDocumentsLock) {
                if (selectedNorms == null) {
                    pendingDocumentsList.toList()
                } else {
                    pendingDocumentsList.filter { NotificationParser.normalizeGroupKey(it.groupName) in selectedNorms }
                }
            }
            val nowMs = System.currentTimeMillis()
            val payload = if (isPartial) {
                FullBackupManager.FullBackupPayload(
                    schemaVersion = FullBackupManager.CURRENT_SCHEMA_VERSION,
                    backupType = FullBackupManager.BACKUP_TYPE_GROUPS,
                    exportedAtMs = nowMs,
                    appVersionName = com.veltz_org.wadrivesync.updater.AppUpdater.getCurrentVersionName(appContext),
                    trackedGroups = configs,
                    messagesByGroup = messages,
                    pendingDocuments = pendingDocs
                )
            } else {
                FullBackupManager.FullBackupPayload(
                    schemaVersion = FullBackupManager.CURRENT_SCHEMA_VERSION,
                    backupType = FullBackupManager.BACKUP_TYPE_FULL,
                    exportedAtMs = nowMs,
                    appVersionName = com.veltz_org.wadrivesync.updater.AppUpdater.getCurrentVersionName(appContext),
                    sourceAppId = com.veltz_org.wadrivesync.BuildConfig.APPLICATION_ID,
                    driveSyncMode = _driveSyncMode.value,
                    driveSyncIntervalMinutes = _driveSyncIntervalMinutes.value,
                    messageDetectionMode = _messageDetectionMode.value,
                    messageDetectionIntervalMinutes = _messageDetectionIntervalMinutes.value,
                    preferInAppViewer = _preferInAppViewer.value,
                    appThemeMode = _appThemeMode.value,
                    appAccentPreset = _appAccentPreset.value,
                    pureBlackOled = _pureBlackOled.value,
                    syncThemeToDrive = _syncThemeToDrive.value,
                    customAccentHex = _customAccentHex.value,
                    customBackgroundHex = _customBackgroundHex.value,
                    customCardHex = _customCardHex.value,
                    customTextHex = _customTextHex.value,
                    appDensity = _appDensity.value,
                    appFontScale = _appFontScale.value,
                    appBubbleStyle = _appBubbleStyle.value,
                    appTimeFormat = _appTimeFormat.value,
                    appDateFormat = _appDateFormat.value,
                    showMediaPreviews = _showMediaPreviews.value,
                    showLinkPreviews = _showLinkPreviews.value,
                    customArchiveTitle = _customArchiveTitle.value,
                    webAppUrl = _webAppUrl.value,
                    githubToken = _githubToken.value,
                    isSetupCompleted = _isSetupCompleted.value,
                    selectedFolderName = _selectedFolderName.value,
                    driveSubfolderName = FolderSyncManager.getPersistedSubfolderName(appContext),
                    driveTreeUri = FolderSyncManager.getPersistedTreeUri(appContext)?.toString(),
                    recentObservedChatTitles = _recentObservedChatTitles.value,
                    cachedDriveUrlsJson = FolderSyncManager.exportCachedDriveUrlsJson(appContext),
                    cachedFileHashesJson = FolderSyncManager.exportCachedFileHashesJson(appContext),
                    trackedGroups = configs,
                    messagesByGroup = messages,
                    pendingDocuments = pendingDocs
                )
            }
            val json = FullBackupManager.serializeToJson(payload)
            val totalMessages = messages.values.sumOf { it.size }
            logDiagnostic(
                category = "BACKUP",
                detail = if (isPartial) {
                    "Exported group backup (${configs.size} group(s), $totalMessages messages)"
                } else {
                    "Exported full backup (${configs.size} groups, $totalMessages messages)"
                }
            )
            json to FullBackupManager.BackupSummary(
                groupCount = configs.size,
                messageCount = totalMessages,
                exportedAtMs = nowMs,
                isPartialGroupBackup = isPartial
            )
        }
    }

    suspend fun exportTransferBackupToDriveFolder(): FullBackupManager.BackupSummary = withContext(Dispatchers.IO) {
        val (json, summary) = exportFullBackupJson(selectedGroupTitles = null)
        val ok = FolderSyncManager.saveTransferBackupToSelectedFolder(appContext, json)
        if (!ok) {
            error("Could not write transfer backup to the selected Drive folder. Make sure a folder is selected and writable.")
        }
        summary
    }

    suspend fun importTransferBackupFromDriveFolderIfPresent(
        onlyWhenEmpty: Boolean = false
    ): FullBackupManager.BackupSummary? = withContext(Dispatchers.IO) {
        if (onlyWhenEmpty && _trackedGroups.value.isNotEmpty()) {
            return@withContext null
        }
        val json = FolderSyncManager.readTransferBackupFromSelectedFolder(appContext) ?: return@withContext null
        importFullBackupJson(json, targetGroupWhatsappTitle = null)
    }

    suspend fun importFullBackupJson(
        jsonText: String,
        targetGroupWhatsappTitle: String? = null
    ): FullBackupManager.BackupSummary = withContext(Dispatchers.IO) {
        val payload = FullBackupManager.parseFromJson(jsonText)
        writeMutex.withLock {
            ensureInitialStateLoadedLocked()

            if (payload.backupType == FullBackupManager.BACKUP_TYPE_GROUPS) {
                return@withLock importPartialGroupsLocked(payload, targetGroupWhatsappTitle)
            }

            val restoredSetupCompleted = shouldMarkSetupCompletedForExistingUser(
                explicitCompletedFlag = payload.isSetupCompleted,
                hasPersistedDriveFolder = runCatching { FolderSyncManager.getPersistedTreeUri(appContext) != null }.getOrDefault(false),
                trackedGroupsCount = payload.trackedGroups.size
            )

            val restoredDriveSyncMode = normalizeUiDriveSyncMode(payload.driveSyncMode)
            // 1. Restore settings & preferences
            val effectiveWebAppUrl = payload.webAppUrl.trim().ifBlank { _webAppUrl.value }
            val allowTokenImport = FullBackupManager.shouldImportGithubToken(
                sourceAppId = payload.sourceAppId,
                currentAppId = com.veltz_org.wadrivesync.BuildConfig.APPLICATION_ID
            )
            val effectiveGithubToken = if (allowTokenImport) {
                AppUpdater.normalizeGithubToken(payload.githubToken) ?: _githubToken.value
            } else {
                _githubToken.value
            }
            prefs.edit()
                .putString(KEY_DRIVE_SYNC_MODE, restoredDriveSyncMode.prefValue)
                .putInt(KEY_DRIVE_SYNC_INTERVAL_MINUTES, payload.driveSyncIntervalMinutes)
                .putString(KEY_MESSAGE_DETECTION_MODE, payload.messageDetectionMode.prefValue)
                .putInt(KEY_MESSAGE_DETECTION_INTERVAL_MINUTES, payload.messageDetectionIntervalMinutes)
                .putBoolean(KEY_INSTANT_MESSAGE_DETECTION, payload.messageDetectionMode == MessageDetectionMode.INSTANT)
                .putBoolean(KEY_PREFER_IN_APP_VIEWER, payload.preferInAppViewer)
                .putString(KEY_APP_THEME_MODE, payload.appThemeMode.prefValue)
                .putString(KEY_APP_ACCENT_PRESET, payload.appAccentPreset.prefValue)
                .putBoolean(KEY_PURE_BLACK_OLED, payload.pureBlackOled)
                .putBoolean(KEY_SYNC_THEME_TO_DRIVE, payload.syncThemeToDrive)
                .apply {
                    val customHex = AppearanceConfig.normalizeCustomAccentHex(payload.customAccentHex)
                    if (customHex == null) remove(KEY_CUSTOM_ACCENT_HEX) else putString(KEY_CUSTOM_ACCENT_HEX, customHex)
                    val customBgHex = AppearanceConfig.normalizeCustomAccentHex(payload.customBackgroundHex)
                    if (customBgHex == null) remove(KEY_CUSTOM_BACKGROUND_HEX) else putString(KEY_CUSTOM_BACKGROUND_HEX, customBgHex)
                    val customCardHex = AppearanceConfig.normalizeCustomAccentHex(payload.customCardHex)
                    if (customCardHex == null) remove(KEY_CUSTOM_CARD_HEX) else putString(KEY_CUSTOM_CARD_HEX, customCardHex)
                    val customTextHex = AppearanceConfig.normalizeCustomAccentHex(payload.customTextHex)
                    if (customTextHex == null) remove(KEY_CUSTOM_TEXT_HEX) else putString(KEY_CUSTOM_TEXT_HEX, customTextHex)
                    val safeTitle = AppearanceConfig.sanitizeArchiveTitle(payload.customArchiveTitle)
                    if (safeTitle.isBlank()) remove(KEY_CUSTOM_ARCHIVE_TITLE) else putString(KEY_CUSTOM_ARCHIVE_TITLE, safeTitle)
                }
                .putString(KEY_APP_DENSITY, payload.appDensity.prefValue)
                .putString(KEY_APP_FONT_SCALE, payload.appFontScale.prefValue)
                .putString(KEY_APP_BUBBLE_STYLE, payload.appBubbleStyle.prefValue)
                .putString(KEY_APP_TIME_FORMAT, payload.appTimeFormat.prefValue)
                .putString(KEY_APP_DATE_FORMAT, payload.appDateFormat.prefValue)
                .putBoolean(KEY_SHOW_MEDIA_PREVIEWS, payload.showMediaPreviews)
                .putBoolean(KEY_SHOW_LINK_PREVIEWS, payload.showLinkPreviews)
                .remove("bw_outlines")
                .putString(KEY_WEB_APP_URL, effectiveWebAppUrl)
                .putString(KEY_GITHUB_TOKEN, effectiveGithubToken)
                .putBoolean(KEY_SETUP_COMPLETED, restoredSetupCompleted)
                .commit()

            _driveSyncMode.value = restoredDriveSyncMode
            _driveSyncIntervalMinutes.value = payload.driveSyncIntervalMinutes
            _messageDetectionMode.value = payload.messageDetectionMode
            _messageDetectionIntervalMinutes.value = payload.messageDetectionIntervalMinutes
            _instantMessageDetection.value = payload.messageDetectionMode == MessageDetectionMode.INSTANT
            _preferInAppViewer.value = payload.preferInAppViewer
            _appThemeMode.value = payload.appThemeMode
            _appAccentPreset.value = payload.appAccentPreset
            _pureBlackOled.value = payload.pureBlackOled
            _syncThemeToDrive.value = payload.syncThemeToDrive
            _customAccentHex.value = AppearanceConfig.normalizeCustomAccentHex(payload.customAccentHex)
            _customBackgroundHex.value = AppearanceConfig.normalizeCustomAccentHex(payload.customBackgroundHex)
            _customCardHex.value = AppearanceConfig.normalizeCustomAccentHex(payload.customCardHex)
            _customTextHex.value = AppearanceConfig.normalizeCustomAccentHex(payload.customTextHex)
            _appDensity.value = payload.appDensity
            _appFontScale.value = payload.appFontScale
            _appBubbleStyle.value = payload.appBubbleStyle
            _appTimeFormat.value = payload.appTimeFormat
            _appDateFormat.value = payload.appDateFormat
            _showMediaPreviews.value = payload.showMediaPreviews
            _showLinkPreviews.value = payload.showLinkPreviews
            _customArchiveTitle.value = AppearanceConfig.sanitizeArchiveTitle(payload.customArchiveTitle)
            refreshAppearanceConfigFlow()
            _webAppUrl.value = effectiveWebAppUrl
            _githubToken.value = effectiveGithubToken
            _isSetupCompleted.value = restoredSetupCompleted

            if (payload.recentObservedChatTitles.isNotEmpty()) {
                val mergedTitles = (payload.recentObservedChatTitles + _recentObservedChatTitles.value)
                    .distinct()
                    .take(MAX_RECENT_CHAT_TITLES)
                _recentObservedChatTitles.value = mergedTitles
                saveRecentChatTitlesToPrefs(mergedTitles)
            }

            val restoredFolder = FolderSyncManager.restoreFolderAndCachesFromBackup(
                context = appContext,
                treeUriStr = payload.driveTreeUri,
                folderName = payload.selectedFolderName,
                subfolderName = payload.driveSubfolderName,
                cachedDriveUrlsJson = payload.cachedDriveUrlsJson,
                cachedFileHashesJson = payload.cachedFileHashesJson
            )
            if (restoredFolder) {
                _selectedFolderName.value = FolderSyncManager.getPersistedFolderName(appContext)
            }

            // 2. Restore tracked groups & per-group configs
            val orderedConfigs = payload.trackedGroups
                .sortedBy { it.orderIndex }
                .mapIndexed { idx, cfg -> cfg.copy(orderIndex = idx) }
            val restoredGroupNames = orderedConfigs.map { it.whatsappTitle }
            val restoredConfigMap = orderedConfigs.associateBy { it.whatsappTitle }
            _trackedGroups.value = restoredGroupNames
            _groupConfigs.value = restoredConfigMap
            saveTrackedGroupsToPrefs(restoredGroupNames)
            saveGroupConfigsToPrefs(restoredConfigMap)

            // 3. Restore messages & pending documents
            val restoredMessages = LinkedHashMap<String, List<CapturedMessage>>()
            for ((groupKey, list) in payload.messagesByGroup) {
                restoredMessages[groupKey] = MessageDeduplicator.deduplicateStoredMessages(list)
            }
            _messagesByGroup.value = restoredMessages
            _lastCapturedMessage.value = restoredMessages.values.flatten().maxByOrNull { it.timestamp }
            synchronized(pendingDocumentsLock) {
                pendingDocumentsList.clear()
                pendingDocumentsList.addAll(payload.pendingDocuments)
                _pendingDocuments.value = pendingDocumentsList.toList()
            }

            // 4. Persist to disk & regenerate local HTML archive
            persistStateToFile(restoredGroupNames, restoredMessages, orderedConfigs)
            htmlWriter.saveTrackedGroupsJson(
                groups = restoredGroupNames,
                githubToken = payload.githubToken.takeIf { it.isNotBlank() },
                groupConfigs = orderedConfigs,
                webAppUrl = payload.webAppUrl
            )
            val ok = runCatching {
                htmlWriter.writeAllHtml(
                    trackedGroups = restoredGroupNames,
                    messagesByGroup = restoredMessages,
                    displayNamesByGroup = currentDisplayNamesMap(restoredGroupNames),
                    folderNamesByGroup = currentFolderNamesMap(restoredGroupNames),
                    driveLinksByGroup = currentDriveLinksMap(restoredGroupNames),
                    skipUncachedThumbnails = true,
                    pinnedMessagesByGroup = currentPinnedMessagesMap(restoredGroupNames),
                    avatarDataUrisByGroup = currentAvatarDataUrisMap(restoredGroupNames)
                )
            }.getOrDefault(false)
            _lastHtmlSyncSucceeded.value = ok
            if (ok) {
                _htmlSyncVersion.value = _htmlSyncVersion.value + 1
            }

            val totalMessages = restoredMessages.values.sumOf { it.size }
            logDiagnostic(
                category = "BACKUP",
                detail = "Imported full backup (${orderedConfigs.size} groups, $totalMessages messages)"
            )
            FullBackupManager.BackupSummary(
                groupCount = orderedConfigs.size,
                messageCount = totalMessages,
                exportedAtMs = payload.exportedAtMs,
                isPartialGroupBackup = false
            )
        }
    }

    private fun importPartialGroupsLocked(
        payload: FullBackupManager.FullBackupPayload,
        targetGroupWhatsappTitle: String?
    ): FullBackupManager.BackupSummary {
        val currentGroups = _trackedGroups.value.toMutableList()
        val currentConfigs = _groupConfigs.value.toMutableMap()
        val currentMessages = _messagesByGroup.value.toMutableMap()

        var importedMessageCount = 0
        var importedGroupCount = 0

        val importedGroups = payload.trackedGroups
        for ((idx, rawCfg) in importedGroups.withIndex()) {
            val targetTitle = if (
                importedGroups.size == 1 &&
                !targetGroupWhatsappTitle.isNullOrBlank() &&
                NotificationParser.normalizeGroupKey(rawCfg.whatsappTitle) == NotificationParser.normalizeGroupKey(targetGroupWhatsappTitle)
            ) {
                targetGroupWhatsappTitle
            } else {
                rawCfg.whatsappTitle
            }
            val existingKey = currentGroups.firstOrNull {
                NotificationParser.normalizeGroupKey(it) == NotificationParser.normalizeGroupKey(targetTitle)
            }
            val canonicalTitle = existingKey ?: targetTitle
            if (existingKey == null) {
                currentGroups.add(canonicalTitle)
            }
            val prevCfg = currentConfigs[canonicalTitle]
            val mergedCfg = TrackedGroupConfig(
                whatsappTitle = canonicalTitle,
                displayName = rawCfg.displayName.ifBlank { prevCfg?.displayName ?: canonicalTitle },
                folderName = prevCfg?.folderName?.takeIf { it.isNotBlank() } ?: rawCfg.folderName.ifBlank { canonicalTitle },
                orderIndex = prevCfg?.orderIndex ?: (currentGroups.indexOf(canonicalTitle).takeIf { it >= 0 } ?: idx),
                driveLink = rawCfg.driveLink.ifBlank { prevCfg?.driveLink.orEmpty() },
                pinnedMessage = rawCfg.pinnedMessage ?: prevCfg?.pinnedMessage,
                alwaysAutoSyncImmediate = rawCfg.alwaysAutoSyncImmediate,
                syncEnabled = rawCfg.syncEnabled,
                avatarDataUri = rawCfg.avatarDataUri ?: prevCfg?.avatarDataUri,
                avatarUpdatedAtMs = maxOf(rawCfg.avatarUpdatedAtMs, prevCfg?.avatarUpdatedAtMs ?: 0L),
                lastIconHash = rawCfg.lastIconHash ?: prevCfg?.lastIconHash,
                isIncognito = rawCfg.isIncognito,
                filters = rawCfg.filters.normalized(),
                customAccentHex = AppearanceConfig.normalizeCustomAccentHex(rawCfg.customAccentHex)
                    ?: prevCfg?.customAccentHex
            )
            currentConfigs[canonicalTitle] = mergedCfg

            val importedForGroup = payload.messagesByGroup.entries
                .filter { NotificationParser.normalizeGroupKey(it.key) == NotificationParser.normalizeGroupKey(rawCfg.whatsappTitle) }
                .flatMap { it.value }
                .map { msg -> if (msg.groupName == canonicalTitle) msg else msg.copy(groupName = canonicalTitle) }
            val existingMsgs = currentMessages[canonicalTitle].orEmpty()
            val mergedMsgs = MessageDeduplicator.deduplicateStoredMessages(existingMsgs + importedForGroup)
            currentMessages[canonicalTitle] = mergedMsgs
            importedMessageCount += importedForGroup.size
            importedGroupCount++
        }

        // Also import any messages whose group wasn't in trackedGroups list
        for ((key, list) in payload.messagesByGroup) {
            val matchedGroup = currentGroups.firstOrNull {
                NotificationParser.normalizeGroupKey(it) == NotificationParser.normalizeGroupKey(key)
            }
            if (matchedGroup == null && list.isNotEmpty()) {
                currentGroups.add(key)
                currentConfigs[key] = TrackedGroupConfig(
                    whatsappTitle = key,
                    displayName = key,
                    folderName = key,
                    orderIndex = currentGroups.lastIndex
                )
                val deduped = MessageDeduplicator.deduplicateStoredMessages(list)
                currentMessages[key] = deduped
                importedMessageCount += deduped.size
                importedGroupCount++
            }
        }

        val orderedConfigs = currentGroups.mapIndexed { idx, name ->
            (currentConfigs[name] ?: TrackedGroupConfig(
                whatsappTitle = name,
                displayName = name,
                folderName = name,
                orderIndex = idx
            )).copy(orderIndex = idx)
        }
        val finalConfigMap = orderedConfigs.associateBy { it.whatsappTitle }
        _trackedGroups.value = currentGroups
        _groupConfigs.value = finalConfigMap
        saveTrackedGroupsToPrefs(currentGroups)
        saveGroupConfigsToPrefs(finalConfigMap)

        _messagesByGroup.value = currentMessages
        _lastCapturedMessage.value = currentMessages.values.flatten().maxByOrNull { it.timestamp }
        synchronized(pendingDocumentsLock) {
            val existingIds = pendingDocumentsList.map { it.messageId }.toHashSet()
            payload.pendingDocuments.forEach { doc ->
                if (doc.messageId !in existingIds) {
                    pendingDocumentsList.add(doc)
                    existingIds.add(doc.messageId)
                }
            }
            _pendingDocuments.value = pendingDocumentsList.toList()
        }

        persistStateToFile(currentGroups, currentMessages, orderedConfigs)
        htmlWriter.saveTrackedGroupsJson(
            groups = currentGroups,
            githubToken = _githubToken.value.takeIf { it.isNotBlank() },
            groupConfigs = orderedConfigs,
            webAppUrl = _webAppUrl.value
        )
        val ok = runCatching {
            htmlWriter.writeAllHtml(
                trackedGroups = currentGroups,
                messagesByGroup = currentMessages,
                displayNamesByGroup = currentDisplayNamesMap(currentGroups),
                folderNamesByGroup = currentFolderNamesMap(currentGroups),
                driveLinksByGroup = currentDriveLinksMap(currentGroups),
                skipUncachedThumbnails = true,
                pinnedMessagesByGroup = currentPinnedMessagesMap(currentGroups),
                avatarDataUrisByGroup = currentAvatarDataUrisMap(currentGroups)
            )
        }.getOrDefault(false)
        _lastHtmlSyncSucceeded.value = ok
        if (ok) {
            _htmlSyncVersion.value = _htmlSyncVersion.value + 1
        }
        logDiagnostic(
            category = "BACKUP",
            detail = "Imported group backup ($importedGroupCount group(s), $importedMessageCount messages)"
        )
        return FullBackupManager.BackupSummary(
            groupCount = importedGroupCount,
            messageCount = importedMessageCount,
            exportedAtMs = payload.exportedAtMs,
            isPartialGroupBackup = true
        )
    }

    fun exportDiagnosticsText(): String {
        val events = synchronized(diagnosticLock) { _diagnosticEvents.value }
        val crashLog = CrashLogger.readCrashLogText(appContext)
        return buildString {
            appendLine("=== WADriveSync Diagnostics Export ===")
            appendLine("Generated: ${formatDiagnosticTimestamp()}")
            appendLine("Mode: ${_driveSyncMode.value} | Charging: ${_isCharging.value} | Tracked Groups: ${_trackedGroups.value.size} | Pending Queue: ${_queuedSyncCount.value}")
            appendLine("Listener Connected: ${_isListenerConnected.value} | Accessibility Connected: ${_isAccessibilityConnected.value} | Setup Done: ${_isSetupCompleted.value}")
            appendLine("Events (${events.size}):")
            appendLine()
            for (line in events) {
                appendLine(line)
            }
            if (crashLog.isNotBlank()) {
                appendLine()
                appendLine("=== Crash & Error Log ===")
                appendLine(crashLog.trimEnd())
            }
        }
    }

    fun updateSelectedFolder() {
        _selectedFolderName.value = FolderSyncManager.getPersistedFolderName(appContext)
        _lastFolderSyncTime.value = FolderSyncManager.getLastSyncTime(appContext)
        _driveLinkerConnected.value = FolderSyncManager.isDriveLinkerConnected(appContext)
        refreshDriveLinkerStatusAsync()
        // Never mark every tracked group dirty or force an auto-sync when verifying/picking a folder.
        rescheduleChargingWorkIfPending()
    }

    fun refreshDriveLinkerStatusAsync() {
        scope.launch {
            val connected = runCatching {
                FolderSyncManager.detectDriveLinkerConnected(appContext)
            }.getOrDefault(FolderSyncManager.isDriveLinkerConnected(appContext))
            _driveLinkerConnected.value = connected
        }
    }

    fun addTrackedGroup(
        rawName: String,
        customDisplayName: String? = null,
        isIncognito: Boolean = false,
        filters: GroupFilterConfig = GroupFilterConfig.NONE,
        customAccentHex: String? = null,
        syncEnabled: Boolean = true,
        obfuscateFolderName: Boolean = false,
        mentionAlertEnabled: Boolean = false
    ): Boolean {
        val cleaned = NotificationParser.cleanTitle(rawName)
        if (cleaned.isBlank()) return false

        val existing = _trackedGroups.value
        if (existing.any {
                NotificationParser.cleanTitle(it).equals(cleaned, ignoreCase = true) ||
                    (NotificationParser.normalizeGroupKey(it).isNotBlank() &&
                        NotificationParser.normalizeGroupKey(it) == NotificationParser.normalizeGroupKey(cleaned))
            }
        ) {
            return false
        }

        val cleanedDisplay = customDisplayName
            ?.let { NotificationParser.cleanTitle(it) }
            ?.takeIf { it.isNotBlank() }
            ?: cleaned
        val shouldObfuscate = isIncognito && obfuscateFolderName
        val folderName = if (shouldObfuscate) {
            HtmlGenerator.buildObfuscatedFolderName(cleaned)
        } else {
            HtmlGenerator.sanitizeFolderName(cleaned)
        }
        val newConfig = TrackedGroupConfig(
            whatsappTitle = cleaned,
            displayName = cleanedDisplay,
            folderName = folderName,
            orderIndex = existing.size,
            syncEnabled = syncEnabled,
            isIncognito = isIncognito,
            obfuscateFolderName = shouldObfuscate,
            mentionAlertEnabled = mentionAlertEnabled,
            filters = filters.normalized(),
            customAccentHex = AppearanceConfig.normalizeCustomAccentHex(customAccentHex)
        )

        val updated = existing + cleaned
        val updatedConfigs = LinkedHashMap<String, TrackedGroupConfig>()
        updated.forEachIndexed { idx, g ->
            val cfg = if (g == cleaned) newConfig else getConfigForGroup(g).copy(orderIndex = idx)
            updatedConfigs[g] = cfg
        }
        _trackedGroups.value = updated
        _groupConfigs.value = updatedConfigs
        saveTrackedGroupsToPrefs(updated)
        saveGroupConfigsToPrefs(updatedConfigs)
        updateMediaObserverState()
        persistAndSyncScopedGroupAsync(cleaned)
        return true
    }

    fun getCachedMessages(groupName: String): List<CapturedMessage> {
        val canonical = NotificationParser.matchTrackedGroup(groupName, _trackedGroups.value)
            ?: groupName
        return _messagesByGroup.value[canonical].orEmpty()
    }

    fun needsInitialHistoryScan(groupName: String): Boolean {
        val canonical = NotificationParser.matchTrackedGroup(groupName, _trackedGroups.value) ?: return false
        return getConfigForGroup(canonical).initialHistoryScannedAtMs <= 0L
    }

    fun markInitialHistoryObserved(groupName: String) {
        val canonical = NotificationParser.matchTrackedGroup(groupName, _trackedGroups.value) ?: return
        val currentCfg = getConfigForGroup(canonical)
        if (currentCfg.initialHistoryScannedAtMs > 0L) return
        val now = System.currentTimeMillis()
        val updatedConfigs = _groupConfigs.value.toMutableMap().apply {
            put(canonical, currentCfg.copy(initialHistoryScannedAtMs = now))
        }
        _groupConfigs.value = updatedConfigs
        saveGroupConfigsToPrefs(updatedConfigs)
    }

    fun moveTrackedGroup(whatsappTitle: String, directionDelta: Int): Boolean {
        if (directionDelta == 0) return false
        val currentList = _trackedGroups.value.toMutableList()
        if (currentList.size <= 1) return false
        val currentIdx = currentList.indexOfFirst {
            NotificationParser.cleanTitle(it).equals(NotificationParser.cleanTitle(whatsappTitle), ignoreCase = true)
        }
        if (currentIdx < 0) return false
        val targetIdx = currentIdx + directionDelta
        if (targetIdx !in currentList.indices) return false

        val moved = currentList.removeAt(currentIdx)
        currentList.add(targetIdx, moved)

        val updatedConfigs = LinkedHashMap<String, TrackedGroupConfig>()
        currentList.forEachIndexed { idx, g ->
            updatedConfigs[g] = getConfigForGroup(g).copy(orderIndex = idx)
        }
        _trackedGroups.value = currentList
        _groupConfigs.value = updatedConfigs
        saveTrackedGroupsToPrefs(currentList)
        saveGroupConfigsToPrefs(updatedConfigs)
        persistAndSyncReorderedIndexAsync()
        return true
    }

    fun reorderTrackedGroups(orderedWhatsappTitles: List<String>): Boolean {
        val currentList = _trackedGroups.value
        if (currentList.size <= 1 || orderedWhatsappTitles.size != currentList.size) return false
        val byNorm = currentList.associateBy {
            NotificationParser.normalizeGroupKey(it).ifBlank { NotificationParser.cleanTitle(it).lowercase() }
        }
        val reordered = orderedWhatsappTitles.mapNotNull { candidate ->
            val key = NotificationParser.normalizeGroupKey(candidate).ifBlank { NotificationParser.cleanTitle(candidate).lowercase() }
            byNorm[key]
        }.distinct()
        if (reordered.size != currentList.size || reordered == currentList) return false
        val updatedConfigs = LinkedHashMap<String, TrackedGroupConfig>()
        reordered.forEachIndexed { idx, g ->
            updatedConfigs[g] = getConfigForGroup(g).copy(orderIndex = idx)
        }
        _trackedGroups.value = reordered
        _groupConfigs.value = updatedConfigs
        saveTrackedGroupsToPrefs(reordered)
        saveGroupConfigsToPrefs(updatedConfigs)
        persistAndSyncReorderedIndexAsync()
        return true
    }

    private fun persistAndSyncReorderedIndexAsync() {
        reorderSyncJob?.cancel()
        reorderSyncJob = scope.launch {
            delay(650L)
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                val groups = _trackedGroups.value
                val messages = _messagesByGroup.value
                val configs = currentConfigsList(groups)
                persistStateToFile(groups, messages, configs)
                htmlWriter.saveTrackedGroupsJson(
                    groups = groups,
                    githubToken = _githubToken.value.takeIf { it.isNotBlank() },
                    groupConfigs = configs,
                    webAppUrl = _webAppUrl.value
                )
                val ok = htmlWriter.writeIndexHtml(
                    trackedGroups = groups,
                    messagesByGroup = messages,
                    displayNamesByGroup = currentDisplayNamesMap(groups),
                    folderNamesByGroup = currentFolderNamesMap(groups),
                    driveLinksByGroup = currentDriveLinksMap(groups),
                    avatarDataUrisByGroup = currentAvatarDataUrisMap(groups)
                )
                _lastHtmlSyncSucceeded.value = ok
                if (ok) {
                    _htmlSyncVersion.value = _htmlSyncVersion.value + 1
                }
            }
            synchronized(pendingSyncLock) {
                pendingIndexOnlySync = true
                pendingQueuedItemCount += 1
                persistPendingSyncFlagsLocked()
            }
            if (canUploadNow(force = false, reason = "reorder_index")) {
                val uploaded = syncToDestinationFolderSuspend(
                    forceFullSync = false,
                    skipIfCleanAndRecent = false,
                    isManualUserTrigger = false
                )
                if (!uploaded) {
                    scheduleSyncForCurrentMode()
                }
            } else {
                scheduleSyncForCurrentMode()
            }
        }
    }

    fun renameTrackedGroupDisplayName(whatsappTitle: String, newDisplayName: String): Boolean {
        val currentCfg = getConfigForGroup(whatsappTitle)
        return updateTrackedGroupSettings(
            whatsappTitle = whatsappTitle,
            newDisplayName = newDisplayName,
            newDriveLink = currentCfg.driveLink,
            alwaysAutoSyncImmediate = currentCfg.alwaysAutoSyncImmediate
        )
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
        val cleanedDisplay = NotificationParser.cleanTitle(newDisplayName)
        if (cleanedDisplay.isBlank()) return false
        val cleanedDriveLink = newDriveLink.trim()
        val canonicalTitle = NotificationParser.matchTrackedGroup(whatsappTitle, _trackedGroups.value)
            ?: _trackedGroups.value.firstOrNull {
                NotificationParser.cleanTitle(it).equals(NotificationParser.cleanTitle(whatsappTitle), ignoreCase = true)
            }
            ?: return false

        val currentCfg = getConfigForGroup(canonicalTitle)
        val nextIncognito = isIncognito ?: currentCfg.isIncognito
        val nextObfuscate = if (!nextIncognito) false else (obfuscateFolderName ?: currentCfg.obfuscateFolderName)
        val nextFolderName = if (nextIncognito && nextObfuscate) {
            HtmlGenerator.buildObfuscatedFolderName(canonicalTitle)
        } else {
            HtmlGenerator.sanitizeFolderName(canonicalTitle)
        }
        val oldFolderName = currentCfg.folderName
        val nextAccentHex = if (updateCustomAccentHex) {
            AppearanceConfig.normalizeCustomAccentHex(customAccentHex)
        } else {
            currentCfg.customAccentHex
        }
        val updatedCfg = currentCfg.copy(
            displayName = cleanedDisplay,
            folderName = nextFolderName,
            driveLink = cleanedDriveLink,
            alwaysAutoSyncImmediate = alwaysAutoSyncImmediate ?: currentCfg.alwaysAutoSyncImmediate,
            isIncognito = nextIncognito,
            obfuscateFolderName = nextObfuscate,
            filters = filters?.normalized() ?: currentCfg.filters,
            customAccentHex = nextAccentHex,
            mentionAlertEnabled = mentionAlertEnabled ?: currentCfg.mentionAlertEnabled
        )
        val updatedConfigs = _groupConfigs.value.toMutableMap().apply {
            put(canonicalTitle, updatedCfg)
        }
        _groupConfigs.value = updatedConfigs
        saveGroupConfigsToPrefs(updatedConfigs)
        if (oldFolderName != nextFolderName) {
            runCatching {
                val oldDir = htmlWriter.getGroupDirectory(canonicalTitle, oldFolderName)
                val newDir = htmlWriter.getGroupDirectory(canonicalTitle, nextFolderName)
                if (oldDir.exists() && !newDir.exists()) {
                    oldDir.renameTo(newDir)
                }
            }
            queuePendingDriveArchiveFolder(oldFolderName)
        }
        persistAndSyncScopedGroupAsync(canonicalTitle)
        return true
    }

    suspend fun runRetroactiveFilterCleanup(whatsappTitle: String): Int = withContext(Dispatchers.IO) {
        var removedMessages = 0
        var canonicalTarget: String? = null
        val orphanedRelPaths = mutableListOf<String>()

        writeMutex.withLock {
            ensureInitialStateLoadedLocked()
            val canonical = NotificationParser.matchTrackedGroup(whatsappTitle, _trackedGroups.value)
                ?: _trackedGroups.value.firstOrNull { matchesGroupKey(it, whatsappTitle) }
                ?: return@withLock
            canonicalTarget = canonical
            val cfg = getConfigForGroup(canonical)
            val filters = cfg.filters
            val existing = _messagesByGroup.value[canonical].orEmpty()
            if (existing.isEmpty() || !filters.hasActiveFilters) return@withLock

            val kept = ArrayList<CapturedMessage>(existing.size)
            val keptRelPaths = HashSet<String>()
            val removedOrStrippedAtts = mutableListOf<MediaAttachment>()

            for (msg in existing) {
                if (HtmlGenerator.shouldFilterOutMessage(msg, filters)) {
                    removedMessages++
                    removedOrStrippedAtts.addAll(msg.attachments)
                } else {
                    val filteredAtts = HtmlGenerator.filterAttachmentsForGroup(msg.attachments, filters)
                    val stripped = msg.attachments.filter { it !in filteredAtts }
                    if (stripped.isNotEmpty()) {
                        removedMessages++
                        removedOrStrippedAtts.addAll(stripped)
                        val updatedMsg = msg.copy(attachments = filteredAtts)
                        kept.add(updatedMsg)
                        filteredAtts.forEach { keptRelPaths.add(it.relativePath) }
                    } else {
                        kept.add(msg)
                        msg.attachments.forEach { keptRelPaths.add(it.relativePath) }
                    }
                }
            }
            if (removedMessages == 0) return@withLock

            val groupDir = htmlWriter.getGroupDirectory(canonical, cfg.folderName)
            for (att in removedOrStrippedAtts) {
                if (att.relativePath.isNotBlank() && att.relativePath !in keptRelPaths) {
                    runCatching { File(groupDir, att.relativePath).delete() }
                    orphanedRelPaths.add(att.relativePath)
                }
            }

            val updatedMap = _messagesByGroup.value.toMutableMap().apply { put(canonical, kept) }
            _messagesByGroup.value = updatedMap
            val groups = _trackedGroups.value
            val configs = currentConfigsList(groups)
            persistStateToFile(groups, updatedMap, configs)
            htmlWriter.writeGroupAndIndexHtml(
                groupName = canonical,
                trackedGroups = groups,
                messagesByGroup = updatedMap,
                displayNamesByGroup = currentDisplayNamesMap(groups),
                folderNamesByGroup = currentFolderNamesMap(groups),
                driveLinksByGroup = currentDriveLinksMap(groups),
                pinnedMessage = cfg.pinnedMessage,
                avatarDataUrisByGroup = currentAvatarDataUrisMap(groups),
                incognitoByGroup = currentIncognitoMap(groups),
                filtersByGroup = currentFiltersMap(groups),
                accentHexByGroup = currentAccentHexMap(groups)
            )
            if (isGroupSyncEnabled(canonical)) {
                markDirtySyncGroups(listOf(canonical), fullSync = true, queuedIncrement = 1)
            }
        }
        val target = canonicalTarget
        if (target != null && removedMessages > 0) {
            val cfg = getConfigForGroup(target)
            if (orphanedRelPaths.isNotEmpty()) {
                queuePendingDriveDeleteFiles(cfg.folderName, orphanedRelPaths)
            }
            logDiagnostic("FILTER", "Retroactive cleanup removed $removedMessages item(s)", target = target)
            scheduleSyncForCurrentMode()
        }
        removedMessages
    }

    fun setGroupIncognito(whatsappTitle: String, isIncognito: Boolean): Boolean {
        val canonicalTitle = NotificationParser.matchTrackedGroup(whatsappTitle, _trackedGroups.value)
            ?: _trackedGroups.value.firstOrNull { matchesGroupKey(it, whatsappTitle) }
            ?: return false
        val currentCfg = getConfigForGroup(canonicalTitle)
        if (currentCfg.isIncognito == isIncognito) return true
        return updateTrackedGroupSettings(
            whatsappTitle = canonicalTitle,
            newDisplayName = currentCfg.displayName,
            newDriveLink = currentCfg.driveLink,
            isIncognito = isIncognito
        )
    }

    fun setGroupFilters(whatsappTitle: String, filters: GroupFilterConfig): Boolean {
        val canonicalTitle = NotificationParser.matchTrackedGroup(whatsappTitle, _trackedGroups.value)
            ?: _trackedGroups.value.firstOrNull { matchesGroupKey(it, whatsappTitle) }
            ?: return false
        val currentCfg = getConfigForGroup(canonicalTitle)
        val normalized = filters.normalized()
        if (currentCfg.filters == normalized) return true
        return updateTrackedGroupSettings(
            whatsappTitle = canonicalTitle,
            newDisplayName = currentCfg.displayName,
            newDriveLink = currentCfg.driveLink,
            filters = normalized
        )
    }

    fun setGroupCustomAccentHex(whatsappTitle: String, rawHex: String?): Boolean {
        val canonicalTitle = NotificationParser.matchTrackedGroup(whatsappTitle, _trackedGroups.value)
            ?: _trackedGroups.value.firstOrNull { matchesGroupKey(it, whatsappTitle) }
            ?: return false
        val currentCfg = getConfigForGroup(canonicalTitle)
        val normalized = AppearanceConfig.normalizeCustomAccentHex(rawHex)
        if (currentCfg.customAccentHex == normalized) return true
        return updateTrackedGroupSettings(
            whatsappTitle = canonicalTitle,
            newDisplayName = currentCfg.displayName,
            newDriveLink = currentCfg.driveLink,
            customAccentHex = normalized,
            updateCustomAccentHex = true
        )
    }

    /**
     * Toggles whether a tracked group syncs to Google Drive (both auto and manual syncs).
     * Local message capture on the phone always stays active regardless of Drive sync state.
     */
    fun setGroupSyncEnabled(whatsappTitle: String, enabled: Boolean): Boolean {
        val canonicalTitle = NotificationParser.matchTrackedGroup(whatsappTitle, _trackedGroups.value)
            ?: _trackedGroups.value.firstOrNull { matchesGroupKey(it, whatsappTitle) }
            ?: return false
        val currentCfg = getConfigForGroup(canonicalTitle)
        if (currentCfg.syncEnabled == enabled) return true
        val updatedCfg = currentCfg.copy(syncEnabled = enabled)
        val updatedConfigs = _groupConfigs.value.toMutableMap().apply {
            put(canonicalTitle, updatedCfg)
        }
        _groupConfigs.value = updatedConfigs
        saveGroupConfigsToPrefs(updatedConfigs)
        if (!enabled) {
            immediateGroupSyncJobs[canonicalTitle]?.cancel()
            immediateGroupSyncJobs.remove(canonicalTitle)
            immediateGroupFirstQueuedAtMs.remove(canonicalTitle)
            val targetNorm = NotificationParser.normalizeGroupKey(canonicalTitle).ifBlank { canonicalTitle.lowercase() }
            var nothingLeftPending = false
            synchronized(pendingSyncLock) {
                pendingDirtyGroups.removeAll { existing ->
                    existing == canonicalTitle ||
                        (NotificationParser.normalizeGroupKey(existing).ifBlank { existing.trim().lowercase() } == targetNorm)
                }
                pendingQueuedItemCount = pendingDirtyGroups.size + if (pendingFullSync || pendingIndexOnlySync) 1 else 0
                persistPendingSyncFlagsLocked()
                nothingLeftPending = !pendingFullSync && pendingDirtyGroups.isEmpty() && !pendingIndexOnlySync
            }
            if (nothingLeftPending) {
                syncDebounceJob?.cancel()
                cancelPendingQueueWatchdog()
            }
        } else if (_messagesByGroup.value[canonicalTitle].orEmpty().isNotEmpty()) {
            markDirtySyncGroups(listOf(canonicalTitle), fullSync = false, queuedIncrement = 1)
            rescheduleChargingWorkIfPending()
        }
        persistGroupConfigsQuietlyAsync()
        logDiagnostic(
            category = "DRIVE",
            detail = "Group sync policy updated: ${if (enabled) "Sync" else "Don't Sync"}",
            target = canonicalTitle
        )
        return true
    }

    /**
     * Bulk-updates Drive sync policy (Sync All / Don't Sync Any) for all tracked groups in one atomic step.
     */
    fun setAllGroupsSyncEnabled(enabled: Boolean) {
        val groups = _trackedGroups.value
        if (groups.isEmpty()) return
        val updatedConfigs = _groupConfigs.value.toMutableMap()
        var anyChanged = false
        for (g in groups) {
            val cur = getConfigForGroup(g)
            if (cur.syncEnabled != enabled) {
                updatedConfigs[g] = cur.copy(syncEnabled = enabled)
                anyChanged = true
            }
        }
        if (!anyChanged) return
        _groupConfigs.value = updatedConfigs
        saveGroupConfigsToPrefs(updatedConfigs)
        if (!enabled) {
            immediateGroupSyncJobs.values.forEach { it.cancel() }
            immediateGroupSyncJobs.clear()
            immediateGroupFirstQueuedAtMs.clear()
            synchronized(pendingSyncLock) {
                pendingDirtyGroups.clear()
                pendingFullSync = false
                pendingQueuedItemCount = if (pendingIndexOnlySync) 1 else 0
                persistPendingSyncFlagsLocked()
            }
            syncDebounceJob?.cancel()
            cancelPendingQueueWatchdog()
        } else {
            val nonEmpty = groups.filter { _messagesByGroup.value[it].orEmpty().isNotEmpty() }
            if (nonEmpty.isNotEmpty()) {
                markDirtySyncGroups(nonEmpty, fullSync = false, queuedIncrement = nonEmpty.size)
                rescheduleChargingWorkIfPending()
            }
        }
        persistGroupConfigsQuietlyAsync()
        logDiagnostic(
            category = "DRIVE",
            detail = if (enabled) "Enabled Drive sync for all ${groups.size} group(s)" else "Disabled Drive sync for all ${groups.size} group(s)"
        )
    }

    /**
     * Toggles per-group instant auto-sync directly from Drive & Sync without triggering unnecessary local HTML rewrites.
     */
    fun setGroupAlwaysAutoSyncImmediate(whatsappTitle: String, enabled: Boolean): Boolean {
        val canonicalTitle = NotificationParser.matchTrackedGroup(whatsappTitle, _trackedGroups.value)
            ?: _trackedGroups.value.firstOrNull { matchesGroupKey(it, whatsappTitle) }
            ?: return false
        val currentCfg = getConfigForGroup(canonicalTitle)
        if (currentCfg.alwaysAutoSyncImmediate == enabled) return true
        val updatedCfg = currentCfg.copy(alwaysAutoSyncImmediate = enabled)
        val updatedConfigs = _groupConfigs.value.toMutableMap().apply {
            put(canonicalTitle, updatedCfg)
        }
        _groupConfigs.value = updatedConfigs
        saveGroupConfigsToPrefs(updatedConfigs)
        if (!enabled) {
            immediateGroupSyncJobs[canonicalTitle]?.cancel()
            immediateGroupSyncJobs.remove(canonicalTitle)
            immediateGroupFirstQueuedAtMs.remove(canonicalTitle)
        }
        persistGroupConfigsQuietlyAsync()
        return true
    }

    private fun persistGroupConfigsQuietlyAsync() {
        scope.launch {
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                val groups = _trackedGroups.value
                val messages = _messagesByGroup.value
                val configs = currentConfigsList(groups)
                persistStateToFile(groups, messages, configs)
                htmlWriter.saveTrackedGroupsJson(
                    groups = groups,
                    githubToken = _githubToken.value.takeIf { it.isNotBlank() },
                    groupConfigs = configs,
                    webAppUrl = _webAppUrl.value
                )
            }
        }
    }

    private fun matchesGroupKey(candidate: String, target: String): Boolean {
        if (candidate == target) return true
        val cleanCand = NotificationParser.cleanTitle(candidate)
        val cleanTgt = NotificationParser.cleanTitle(target)
        if (cleanCand.isNotBlank() && cleanCand.equals(cleanTgt, ignoreCase = true)) return true
        val normCand = NotificationParser.normalizeGroupKey(candidate)
        val normTgt = NotificationParser.normalizeGroupKey(target)
        return normCand.isNotBlank() && normCand == normTgt
    }

    fun deleteGroupHistoryOnly(groupName: String) {
        val canonicalTitle = NotificationParser.matchTrackedGroup(groupName, _trackedGroups.value)
            ?: _trackedGroups.value.firstOrNull { matchesGroupKey(it, groupName) }
            ?: groupName
        val cfg = getConfigForGroup(canonicalTitle)
        val updatedMessages = _messagesByGroup.value.toMutableMap().apply {
            val keysToRemove = keys.filter {
                matchesGroupKey(it, groupName) ||
                    matchesGroupKey(it, canonicalTitle) ||
                    matchesGroupKey(it, cfg.whatsappTitle)
            }
            keysToRemove.forEach { remove(it) }
        }
        _messagesByGroup.value = updatedMessages
        _lastCapturedMessage.value = updatedMessages.values
            .flatten()
            .maxByOrNull { it.timestamp }

        scope.launch {
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                htmlWriter.removePendingEvents(
                    groupMatcher = {
                        matchesGroupKey(it, groupName) ||
                            matchesGroupKey(it, canonicalTitle) ||
                            matchesGroupKey(it, cfg.whatsappTitle)
                    }
                )
                val lockedMap = _messagesByGroup.value.toMutableMap()
                val clearedMsgs = mutableListOf<CapturedMessage>()
                val keysToRemove = lockedMap.keys.filter {
                    matchesGroupKey(it, groupName) ||
                        matchesGroupKey(it, canonicalTitle) ||
                        matchesGroupKey(it, cfg.whatsappTitle)
                }
                keysToRemove.forEach { k ->
                    lockedMap.remove(k)?.let { clearedMsgs.addAll(it) }
                }
                if (clearedMsgs.isNotEmpty()) {
                    recordDeletionTombstones(canonicalTitle, clearedMsgs)
                }
                invalidateSyncedGroupSignatures(listOf(canonicalTitle, groupName))
                _messagesByGroup.value = lockedMap
                _lastCapturedMessage.value = lockedMap.values
                    .flatten()
                    .maxByOrNull { it.timestamp }
                htmlWriter.clearGroupHistoryFiles(cfg.whatsappTitle, cfg.folderName)
                val groups = _trackedGroups.value
                val remainingLinkedLower = lockedMap.values.flatten()
                    .flatMap { it.attachments }
                    .mapTo(HashSet()) { it.fileName.trim().lowercase() }
                claimedMediaFiles.removeAll { claimedPath ->
                    val fileName = File(claimedPath.substringBefore('|')).name
                    HtmlGenerator.sanitizeFolderName(fileName).lowercase() !in remainingLinkedLower
                }

                val clearedPinnedConfigs = _groupConfigs.value.toMutableMap().apply {
                    val existing = this[canonicalTitle]
                    if (existing != null && existing.pinnedMessage != null) {
                        this[canonicalTitle] = existing.copy(pinnedMessage = null)
                    }
                }
                _groupConfigs.value = clearedPinnedConfigs
                saveGroupConfigsToPrefs(clearedPinnedConfigs)

                val configs = currentConfigsList(groups)
                persistStateToFile(groups, lockedMap, configs)
                val ok = htmlWriter.writeGroupAndIndexHtml(
                    groupName = canonicalTitle,
                    trackedGroups = groups,
                    messagesByGroup = lockedMap,
                    displayNamesByGroup = currentDisplayNamesMap(groups),
                    folderNamesByGroup = currentFolderNamesMap(groups),
                    driveLinksByGroup = currentDriveLinksMap(groups),
                    pinnedMessage = null,
                    avatarDataUrisByGroup = currentAvatarDataUrisMap(groups)
                )
                _lastHtmlSyncSucceeded.value = ok
                if (ok) {
                    dirtyLocalHtmlGroupsSinceRender.remove(canonicalTitle)
                    isLocalIndexHtmlStale = false
                    _htmlSyncVersion.value = _htmlSyncVersion.value + 1
                }
                liveUpdateBus.emit(
                    MessageUpdateEvent(
                        groupName = canonicalTitle,
                        folderName = cfg.folderName,
                        addedMessages = emptyList(),
                        updatedCount = 1,
                        totalGroupMessageCount = 0,
                        latestTimestampMs = System.currentTimeMillis()
                    )
                )
            }

            queuePendingDriveClearFolder(cfg.folderName)
            val hasDriveFolder = FolderSyncManager.getPersistedTreeUri(appContext) != null
            if (hasDriveFolder && isNetworkConnected()) {
                val ok = syncSingleGroupSuspend(
                    groupName = canonicalTitle,
                    force = true,
                    isManualUserTrigger = true
                )
                if (!ok) {
                    synchronized(pendingSyncLock) {
                        pendingDirtyGroups.add(canonicalTitle)
                        pendingIndexOnlySync = true
                        pendingQueuedItemCount += 1
                        persistPendingSyncFlagsLocked()
                    }
                    scheduleSyncForCurrentMode()
                }
            } else {
                synchronized(pendingSyncLock) {
                    pendingDirtyGroups.add(canonicalTitle)
                    pendingIndexOnlySync = true
                    pendingQueuedItemCount += 1
                    persistPendingSyncFlagsLocked()
                }
                scheduleSyncForCurrentMode()
            }
        }
    }

    private fun recordDeletionTombstones(
        groupName: String,
        messages: Collection<CapturedMessage>,
        deletedAtMs: Long = System.currentTimeMillis()
    ) {
        if (messages.isEmpty()) return
        synchronized(tombstonesLock) {
            for (msg in messages) {
                deletionTombstones.add(buildDeletionTombstone(groupName, msg, deletedAtMs))
            }
            trimDeletionTombstonesLocked()
        }
    }

    private fun clearMatchingTombstonesForGroup(
        groupName: String,
        messages: Collection<CapturedMessage>
    ) {
        if (messages.isEmpty()) return
        val groupKey = normalizeTombstoneGroupKey(groupName)
        if (groupKey.isBlank()) return
        synchronized(tombstonesLock) {
            for (msg in messages) {
                val targetTombstone = buildDeletionTombstone(groupName, msg)
                deletionTombstones.removeIf { existing ->
                    existing.groupKey == groupKey && matchesTombstoneSignature(existing, targetTombstone)
                }
            }
        }
    }

    private fun clearAllTombstonesForGroup(groupName: String) {
        val groupKey = normalizeTombstoneGroupKey(groupName)
        if (groupKey.isBlank()) return
        synchronized(tombstonesLock) {
            deletionTombstones.removeIf { it.groupKey == groupKey }
        }
    }

    private fun snapshotTombstonesForGroup(groupName: String): List<DeletedMessageTombstone> {
        val groupKey = normalizeTombstoneGroupKey(groupName)
        if (groupKey.isBlank()) return emptyList()
        return synchronized(tombstonesLock) {
            deletionTombstones.filter { it.groupKey == groupKey }
        }
    }

    private fun trimDeletionTombstonesLocked(maxEntries: Int = MAX_DELETION_TOMBSTONES) {
        if (deletionTombstones.size <= maxEntries) return
        val excess = deletionTombstones.size - maxEntries
        val it = deletionTombstones.iterator()
        var removed = 0
        while (it.hasNext() && removed < excess) {
            it.next()
            it.remove()
            removed++
        }
    }

    fun deleteCapturedMessage(groupName: String, messageId: String) {
        if (messageId.isBlank()) return
        deleteCapturedMessages(groupName, setOf(messageId))
    }

    fun deleteCapturedMessages(groupName: String, messageIds: Set<String>) {
        val cleanIds = messageIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (cleanIds.isEmpty()) return

        // Optimistically remove from live in-memory StateFlow immediately so GroupHistoryScreen
        // and MainScreen reflect the deletion on the next frame with zero restart needed.
        val optimisticSnapshot = _messagesByGroup.value
        val optimisticDeleted = mutableListOf<CapturedMessage>()
        val optimisticUpdated = optimisticSnapshot.toMutableMap()
        var optimisticMatchedAny = false
        for ((key, list) in optimisticSnapshot) {
            if (matchesGroupKey(key, groupName)) {
                val matched = list.filter { it.id in cleanIds }
                if (matched.isNotEmpty()) {
                    optimisticDeleted.addAll(matched)
                    optimisticUpdated[key] = list.filterNot { it.id in cleanIds }
                    optimisticMatchedAny = true
                }
            }
        }
        if (!optimisticMatchedAny) {
            for ((key, list) in optimisticSnapshot) {
                val matched = list.filter { it.id in cleanIds }
                if (matched.isNotEmpty()) {
                    optimisticDeleted.addAll(matched)
                    optimisticUpdated[key] = list.filterNot { it.id in cleanIds }
                    optimisticMatchedAny = true
                }
            }
        }
        if (optimisticDeleted.isNotEmpty()) {
            // Record in-memory tombstone immediately so concurrent Accessibility/Notif events cannot re-import.
            recordDeletionTombstones(groupName, optimisticDeleted)
        }
        if (optimisticMatchedAny) {
            _messagesByGroup.value = optimisticUpdated
            _lastCapturedMessage.value = optimisticUpdated.values.flatten().maxByOrNull { it.timestamp }
        }

        scope.launch {
            var affectedCfg: TrackedGroupConfig? = null
            var affectedCanonicalTitle: String? = null
            var orphanedRelPaths = emptyList<String>()

            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                val currentGroups = _trackedGroups.value
                val currentMap = _messagesByGroup.value.toMutableMap()
                val lockedDeleted = mutableListOf<CapturedMessage>()
                var resolvedKey: String? = null

                for ((key, list) in currentMap.entries.toList()) {
                    val isKeyMatch = matchesGroupKey(key, groupName)
                    val matched = list.filter { it.id in cleanIds }
                    if (isKeyMatch && resolvedKey == null) {
                        resolvedKey = key
                    }
                    if (matched.isNotEmpty()) {
                        lockedDeleted.addAll(matched)
                        currentMap[key] = list.filterNot { it.id in cleanIds }
                        if (resolvedKey == null) resolvedKey = key
                    }
                }

                val targetMsgs = (optimisticDeleted + lockedDeleted).distinctBy { it.id }
                if (targetMsgs.isEmpty()) return@withLock

                val canonicalKey = resolvedKey
                    ?: targetMsgs.first().groupName.takeIf { it.isNotBlank() }
                    ?: groupName
                val canonicalTitle = NotificationParser.matchTrackedGroup(canonicalKey, currentGroups)
                    ?: NotificationParser.matchTrackedGroup(groupName, currentGroups)
                    ?: canonicalKey
                val cfg = getConfigForGroup(canonicalTitle)
                affectedCfg = cfg
                affectedCanonicalTitle = canonicalTitle

                // Record persisted deletion tombstones so Accessibility/Notification scanners never re-import them.
                recordDeletionTombstones(canonicalTitle, targetMsgs)

                // Purge deleted messages from pending_events.jsonl and in-memory pending media maps.
                for (deleted in targetMsgs) {
                    htmlWriter.removePendingEvents(messageId = deleted.id)
                    pendingUnattachedMediaMessagesById.remove(deleted.id)
                    pendingMediaHintByMsgId.remove(deleted.id)
                    expectedMediaCountByMsgId.remove(deleted.id)
                }

                val remainingGroupList = currentMap.entries
                    .filter { matchesGroupKey(it.key, canonicalTitle) || matchesGroupKey(it.key, canonicalKey) }
                    .flatMap { it.value }
                val remainingGroupPathsLower = remainingGroupList
                    .flatMap { it.attachments }
                    .mapTo(HashSet()) { it.relativePath.trim().lowercase() }
                val groupDir = htmlWriter.getGroupDirectory(cfg.whatsappTitle, cfg.folderName)
                val deletedPaths = linkedSetOf<String>()
                for (deleted in targetMsgs) {
                    for (att in deleted.attachments) {
                        val rel = att.relativePath.trim()
                        if (rel.isNotBlank() && rel.lowercase() !in remainingGroupPathsLower) {
                            runCatching { File(groupDir, rel).delete() }
                            deletedPaths.add(rel)
                        }
                    }
                }
                orphanedRelPaths = deletedPaths.toList()
                if (deletedPaths.isNotEmpty()) {
                    val remainingAllLower = currentMap.values.flatten()
                        .flatMap { it.attachments }
                        .mapTo(HashSet()) { it.fileName.trim().lowercase() }
                    claimedMediaFiles.removeAll { claimedPath ->
                        val fileName = File(claimedPath.substringBefore('|')).name
                        HtmlGenerator.sanitizeFolderName(fileName).lowercase() !in remainingAllLower
                    }
                }

                _messagesByGroup.value = currentMap
                _lastCapturedMessage.value = currentMap.values.flatten().maxByOrNull { it.timestamp }
                syncPendingDocumentsStateLocked(currentMap, additionalPrunedIds = targetMsgs.mapTo(HashSet()) { it.id })
                persistStateToFile(currentGroups, currentMap, currentConfigsList(currentGroups))

                val ok = htmlWriter.writeGroupAndIndexHtml(
                    groupName = canonicalTitle,
                    trackedGroups = currentGroups,
                    messagesByGroup = currentMap,
                    displayNamesByGroup = currentDisplayNamesMap(currentGroups),
                    folderNamesByGroup = currentFolderNamesMap(currentGroups),
                    driveLinksByGroup = currentDriveLinksMap(currentGroups),
                    pinnedMessage = cfg.pinnedMessage,
                    avatarDataUrisByGroup = currentAvatarDataUrisMap(currentGroups)
                )
                _lastHtmlSyncSucceeded.value = ok
                if (ok) {
                    dirtyLocalHtmlGroupsSinceRender.remove(canonicalTitle)
                    isLocalIndexHtmlStale = false
                    _htmlSyncVersion.value = _htmlSyncVersion.value + 1
                }
                liveUpdateBus.emit(
                    MessageUpdateEvent(
                        groupName = canonicalTitle,
                        folderName = cfg.folderName,
                        addedMessages = emptyList(),
                        updatedCount = targetMsgs.size,
                        totalGroupMessageCount = remainingGroupList.size,
                        latestTimestampMs = remainingGroupList.maxOfOrNull { it.timestamp } ?: System.currentTimeMillis()
                    )
                )
            }

            val cfg = affectedCfg ?: return@launch
            val canonicalTitle = affectedCanonicalTitle ?: return@launch
            if (orphanedRelPaths.isNotEmpty()) {
                queuePendingDriveDeleteFiles(cfg.folderName, orphanedRelPaths)
            }
            val hasDriveFolder = FolderSyncManager.getPersistedTreeUri(appContext) != null
            if (hasDriveFolder && isNetworkConnected()) {
                val ok = syncSingleGroupSuspend(
                    groupName = canonicalTitle,
                    force = true,
                    isManualUserTrigger = true
                )
                if (!ok) {
                    synchronized(pendingSyncLock) {
                        pendingDirtyGroups.add(canonicalTitle)
                        pendingIndexOnlySync = true
                        pendingQueuedItemCount += 1
                        persistPendingSyncFlagsLocked()
                    }
                    scheduleSyncForCurrentMode()
                }
            } else {
                synchronized(pendingSyncLock) {
                    pendingDirtyGroups.add(canonicalTitle)
                    pendingIndexOnlySync = true
                    pendingQueuedItemCount += 1
                    persistPendingSyncFlagsLocked()
                }
                scheduleSyncForCurrentMode()
            }
        }
    }

    /**
     * Permanently moves the selected messages from [sourceGroup] to [targetGroup]:
     * removes them from [sourceGroup] (recording persisted source-group tombstones so scanners
     * never re-import them there), inserts them in chronological order into [targetGroup],
     * migrates local attachment files, persists encrypted storage + local HTML for both groups,
     * and triggers Drive sync for both groups.
     */
    fun moveMessagesToGroup(
        sourceGroup: String,
        targetGroup: String,
        messageIds: Set<String>
    ) {
        val cleanIds = messageIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (cleanIds.isEmpty()) return

        val trackedSnapshot = _trackedGroups.value
        val optimisticSource = NotificationParser.matchTrackedGroup(sourceGroup, trackedSnapshot)
            ?: trackedSnapshot.firstOrNull { matchesGroupKey(it, sourceGroup) }
            ?: sourceGroup.trim().takeIf { it.isNotEmpty() }
            ?: return
        val optimisticTarget = NotificationParser.matchTrackedGroup(targetGroup, trackedSnapshot)
            ?: trackedSnapshot.firstOrNull { matchesGroupKey(it, targetGroup) }
            ?: return
        if (matchesGroupKey(optimisticSource, optimisticTarget)) return

        val optimisticMove = applyMoveMessagesToGroupState(
            messagesByGroup = _messagesByGroup.value,
            sourceGroup = optimisticSource,
            targetGroup = optimisticTarget,
            messageIds = cleanIds
        )
        if (optimisticMove.movedOriginalMessages.isNotEmpty()) {
            recordDeletionTombstones(optimisticSource, optimisticMove.movedOriginalMessages)
            clearMatchingTombstonesForGroup(optimisticTarget, optimisticMove.movedTargetMessages)
            _messagesByGroup.value = optimisticMove.updatedMessagesByGroup
            _lastCapturedMessage.value = optimisticMove.updatedMessagesByGroup.values
                .flatten()
                .maxByOrNull { it.timestamp }
        }

        scope.launch {
            var resolvedSourceTitle: String? = null
            var resolvedTargetTitle: String? = null
            var resolvedSourceCfg: TrackedGroupConfig? = null
            var orphanedSourceRelPaths = emptyList<String>()

            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                val currentGroups = _trackedGroups.value
                val canonicalSource = NotificationParser.matchTrackedGroup(sourceGroup, currentGroups)
                    ?: currentGroups.firstOrNull { matchesGroupKey(it, sourceGroup) }
                    ?: optimisticSource
                val canonicalTarget = NotificationParser.matchTrackedGroup(targetGroup, currentGroups)
                    ?: currentGroups.firstOrNull { matchesGroupKey(it, targetGroup) }
                    ?: return@withLock
                if (matchesGroupKey(canonicalSource, canonicalTarget)) return@withLock

                val sourceCfg = getConfigForGroup(canonicalSource)
                val targetCfg = getConfigForGroup(canonicalTarget)
                val sourceDir = htmlWriter.ensureGroupMediaDirectories(canonicalSource, sourceCfg.folderName)
                val targetDir = htmlWriter.ensureGroupMediaDirectories(canonicalTarget, targetCfg.folderName)

                val lockedMove = applyMoveMessagesToGroupState(
                    messagesByGroup = _messagesByGroup.value,
                    sourceGroup = canonicalSource,
                    targetGroup = canonicalTarget,
                    messageIds = cleanIds
                )
                val allOriginalMoved = (optimisticMove.movedOriginalMessages + lockedMove.movedOriginalMessages)
                    .distinctBy { it.id }
                if (allOriginalMoved.isEmpty()) return@withLock

                // Migrate local media files from sourceGroup folder into targetGroup folder.
                val migratedByOldId = HashMap<String, List<MediaAttachment>>(allOriginalMoved.size)
                for (orig in allOriginalMoved) {
                    if (orig.attachments.isEmpty()) continue
                    val migratedAtts = mutableListOf<MediaAttachment>()
                    for (att in orig.attachments) {
                        val cleanRel = HtmlGenerator.sanitizeRelativePath(att.relativePath)
                        if (cleanRel.isBlank()) continue
                        val srcFile = File(sourceDir, cleanRel)
                        val categoryDir = File(targetDir, att.category.folderName).apply { mkdirs() }
                        var destName = HtmlGenerator.sanitizeFolderName(att.fileName).ifBlank { srcFile.name }
                        var destFile = File(categoryDir, destName)
                        if (srcFile.exists() && srcFile.isFile) {
                            if (destFile.exists() && destFile.length() != srcFile.length()) {
                                val dotIdx = destName.lastIndexOf('.')
                                val stem = if (dotIdx > 0) destName.substring(0, dotIdx) else destName
                                val ext = if (dotIdx > 0) destName.substring(dotIdx) else ""
                                destName = "${stem}_moved_${System.currentTimeMillis() % 100000}$ext"
                                destFile = File(categoryDir, destName)
                            }
                            if (!destFile.exists()) {
                                runCatching { srcFile.copyTo(destFile, overwrite = false) }
                            }
                        }
                        val newRel = "${att.category.folderName}/$destName"
                        migratedAtts.add(
                            att.copy(
                                relativePath = newRel,
                                fileName = destName,
                                // Clear Drive file ID so target group sync uploads to target folder cleanly.
                                driveFileId = null
                            )
                        )
                    }
                    migratedByOldId[orig.id] = migratedAtts
                }

                // Rebuild authoritative currentMap with migrated attachments on target messages.
                val currentMap = lockedMove.updatedMessagesByGroup.toMutableMap()
                val sourceKeyMatched = currentMap.keys.firstOrNull { matchesGroupKey(it, canonicalSource) } ?: canonicalSource
                val targetKeyMatched = currentMap.keys.firstOrNull { matchesGroupKey(it, canonicalTarget) } ?: canonicalTarget

                // Ensure optimistic-only moves (already removed from _messagesByGroup before lock) are also reflected in target.
                val targetList = currentMap[targetKeyMatched].orEmpty().toMutableList()
                val existingTargetIds = targetList.mapTo(HashSet()) { it.id }
                val targetIdByOldId = (optimisticMove.oldIdToNewId + lockedMove.oldIdToNewId)
                for (orig in allOriginalMoved) {
                    val mappedTargetId = targetIdByOldId[orig.id]
                    val migratedAtts = migratedByOldId[orig.id]
                    val existingIdx = if (mappedTargetId != null) {
                        targetList.indexOfFirst { it.id == mappedTargetId }
                    } else {
                        -1
                    }
                    if (existingIdx >= 0) {
                        if (migratedAtts != null) {
                            targetList[existingIdx] = targetList[existingIdx].copy(attachments = migratedAtts)
                        }
                    } else {
                        val moved = buildMovedTargetMessage(
                            original = orig,
                            targetGroup = canonicalTarget,
                            existingTargetIds = existingTargetIds
                        ).let { m -> if (migratedAtts != null) m.copy(attachments = migratedAtts) else m }
                        existingTargetIds.add(moved.id)
                        targetList.add(moved)
                    }
                }
                val finalSourceList = currentMap[sourceKeyMatched].orEmpty()
                    .filterNot { it.id in cleanIds }
                    .sortedBy { it.timestamp }
                val finalTargetList = MessageDeduplicator.deduplicateStoredMessages(
                    targetList.sortedBy { it.timestamp }
                )
                currentMap[sourceKeyMatched] = finalSourceList
                currentMap[targetKeyMatched] = finalTargetList

                // Delete orphaned attachment files from source directory if no remaining source message uses them.
                val remainingSourcePathsLower = finalSourceList
                    .flatMap { it.attachments }
                    .mapTo(HashSet()) { it.relativePath.trim().lowercase() }
                val orphaned = linkedSetOf<String>()
                for (orig in allOriginalMoved) {
                    for (att in orig.attachments) {
                        val rel = att.relativePath.trim()
                        if (rel.isNotBlank() && rel.lowercase() !in remainingSourcePathsLower) {
                            runCatching { File(sourceDir, rel).delete() }
                            orphaned.add(rel)
                        }
                    }
                }
                orphanedSourceRelPaths = orphaned.toList()

                // Record source tombstones (prevent re-import into source), clear target tombstones (allow move),
                // and remove source pending_events entries.
                recordDeletionTombstones(canonicalSource, allOriginalMoved)
                val targetTombstoneProbes = allOriginalMoved.map { orig ->
                    orig.copy(id = targetIdByOldId[orig.id] ?: orig.id, groupName = canonicalTarget)
                }
                clearMatchingTombstonesForGroup(canonicalTarget, targetTombstoneProbes)
                for (orig in allOriginalMoved) {
                    htmlWriter.removePendingEvents(messageId = orig.id)
                    pendingUnattachedMediaMessagesById.remove(orig.id)
                    pendingMediaHintByMsgId.remove(orig.id)
                    expectedMediaCountByMsgId.remove(orig.id)
                }

                _messagesByGroup.value = currentMap
                _lastCapturedMessage.value = currentMap.values.flatten().maxByOrNull { it.timestamp }
                syncPendingDocumentsStateLocked(currentMap)
                persistStateToFile(currentGroups, currentMap, currentConfigsList(currentGroups))

                val ok = htmlWriter.writeGroupsAndIndexHtml(
                    groupNames = listOf(canonicalSource, canonicalTarget),
                    trackedGroups = currentGroups,
                    messagesByGroup = currentMap,
                    displayNamesByGroup = currentDisplayNamesMap(currentGroups),
                    folderNamesByGroup = currentFolderNamesMap(currentGroups),
                    driveLinksByGroup = currentDriveLinksMap(currentGroups),
                    pinnedMessagesByGroup = currentPinnedMessagesMap(currentGroups),
                    avatarDataUrisByGroup = currentAvatarDataUrisMap(currentGroups)
                )
                _lastHtmlSyncSucceeded.value = ok
                if (ok) {
                    dirtyLocalHtmlGroupsSinceRender.remove(canonicalSource)
                    dirtyLocalHtmlGroupsSinceRender.remove(canonicalTarget)
                    isLocalIndexHtmlStale = false
                    _htmlSyncVersion.value = _htmlSyncVersion.value + 1
                }

                liveUpdateBus.emit(
                    MessageUpdateEvent(
                        groupName = canonicalSource,
                        folderName = sourceCfg.folderName,
                        addedMessages = emptyList(),
                        updatedCount = allOriginalMoved.size,
                        totalGroupMessageCount = finalSourceList.size,
                        latestTimestampMs = finalSourceList.maxOfOrNull { it.timestamp } ?: System.currentTimeMillis()
                    )
                )
                liveUpdateBus.emit(
                    MessageUpdateEvent(
                        groupName = canonicalTarget,
                        folderName = targetCfg.folderName,
                        addedMessages = emptyList(),
                        updatedCount = allOriginalMoved.size,
                        totalGroupMessageCount = finalTargetList.size,
                        latestTimestampMs = finalTargetList.maxOfOrNull { it.timestamp } ?: System.currentTimeMillis()
                    )
                )

                resolvedSourceTitle = canonicalSource
                resolvedTargetTitle = canonicalTarget
                resolvedSourceCfg = sourceCfg
            }

            val srcTitle = resolvedSourceTitle ?: return@launch
            val tgtTitle = resolvedTargetTitle ?: return@launch
            val srcCfg = resolvedSourceCfg ?: return@launch
            if (orphanedSourceRelPaths.isNotEmpty()) {
                queuePendingDriveDeleteFiles(srcCfg.folderName, orphanedSourceRelPaths)
            }
            val affectedGroups = listOf(srcTitle, tgtTitle)
            val hasDriveFolder = FolderSyncManager.getPersistedTreeUri(appContext) != null
            if (hasDriveFolder && isNetworkConnected()) {
                var allSynced = true
                for (grp in affectedGroups) {
                    if (!isGroupSyncEnabled(grp)) continue
                    val ok = syncSingleGroupSuspend(
                        groupName = grp,
                        force = true,
                        isManualUserTrigger = true
                    )
                    if (!ok) {
                        allSynced = false
                        synchronized(pendingSyncLock) {
                            pendingDirtyGroups.add(grp)
                            pendingIndexOnlySync = true
                            pendingQueuedItemCount += 1
                            persistPendingSyncFlagsLocked()
                        }
                    }
                }
                if (!allSynced) {
                    scheduleSyncForCurrentMode()
                }
            } else {
                val syncable = affectedGroups.filter { isGroupSyncEnabled(it) }
                if (syncable.isNotEmpty()) {
                    synchronized(pendingSyncLock) {
                        pendingDirtyGroups.addAll(syncable)
                        pendingIndexOnlySync = true
                        pendingQueuedItemCount += syncable.size
                        persistPendingSyncFlagsLocked()
                    }
                    scheduleSyncForCurrentMode()
                }
            }
        }
    }

    fun removeTrackedGroup(groupName: String) {
        deleteEntireGroup(groupName)
    }

    fun deleteEntireGroup(groupName: String) {
        val canonicalTitle = NotificationParser.matchTrackedGroup(groupName, _trackedGroups.value)
            ?: _trackedGroups.value.firstOrNull {
                NotificationParser.cleanTitle(it).equals(NotificationParser.cleanTitle(groupName), ignoreCase = true)
            }
            ?: groupName
        val cfgToRemove = getConfigForGroup(canonicalTitle)
        immediateGroupSyncJobs.remove(canonicalTitle)?.cancel()
        immediateGroupSyncJobs.remove(groupName)?.cancel()
        immediateGroupFirstQueuedAtMs.remove(canonicalTitle)
        immediateGroupFirstQueuedAtMs.remove(groupName)
        verifiedGroupByConversationKey.entries.removeIf { entry ->
            entry.value.equals(canonicalTitle, ignoreCase = true) ||
                entry.value.equals(groupName, ignoreCase = true)
        }
        val updatedGroups = _trackedGroups.value.filterNot {
            NotificationParser.cleanTitle(it).equals(NotificationParser.cleanTitle(canonicalTitle), ignoreCase = true)
        }
        val updatedConfigs = LinkedHashMap<String, TrackedGroupConfig>()
        updatedGroups.forEachIndexed { idx, g ->
            val prev = _groupConfigs.value[g] ?: getConfigForGroup(g)
            updatedConfigs[g] = prev.copy(orderIndex = idx)
        }
        val updatedMessages = _messagesByGroup.value.toMutableMap().apply {
            remove(groupName)
            remove(canonicalTitle)
            remove(cfgToRemove.whatsappTitle)
        }
        _trackedGroups.value = updatedGroups
        _groupConfigs.value = updatedConfigs
        saveTrackedGroupsToPrefs(updatedGroups)
        saveGroupConfigsToPrefs(updatedConfigs)
        updateMediaObserverState()
        _messagesByGroup.value = updatedMessages
        _lastCapturedMessage.value = updatedMessages.values
            .flatten()
            .maxByOrNull { it.timestamp }

        scope.launch {
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                htmlWriter.removePendingEvents(
                    groupMatcher = {
                        matchesGroupKey(it, groupName) ||
                            matchesGroupKey(it, canonicalTitle) ||
                            matchesGroupKey(it, cfgToRemove.whatsappTitle)
                    }
                )
                htmlWriter.deleteGroupDirectory(cfgToRemove.whatsappTitle, cfgToRemove.folderName)
                clearAllTombstonesForGroup(canonicalTitle)
                clearAllTombstonesForGroup(groupName)
                invalidateSyncedGroupSignatures(listOf(canonicalTitle, groupName))
                val groups = _trackedGroups.value
                val messages = _messagesByGroup.value
                val remainingLinkedLower = messages.values.flatten()
                    .flatMap { it.attachments }
                    .mapTo(HashSet()) { it.fileName.trim().lowercase() }
                claimedMediaFiles.removeAll { claimedPath ->
                    val fileName = File(claimedPath.substringBefore('|')).name
                    HtmlGenerator.sanitizeFolderName(fileName).lowercase() !in remainingLinkedLower
                }

                val configs = currentConfigsList(groups)
                persistStateToFile(groups, messages, configs)
                htmlWriter.saveTrackedGroupsJson(
                    groups = groups,
                    githubToken = _githubToken.value.takeIf { it.isNotBlank() },
                    groupConfigs = configs,
                    webAppUrl = _webAppUrl.value
                )
                val ok = htmlWriter.writeIndexOnlyHtml(
                    trackedGroups = groups,
                    messagesByGroup = messages,
                    displayNamesByGroup = currentDisplayNamesMap(groups),
                    folderNamesByGroup = currentFolderNamesMap(groups),
                    driveLinksByGroup = currentDriveLinksMap(groups),
                    skipUncachedThumbnails = isBatterySaverDeferring(),
                    avatarDataUrisByGroup = currentAvatarDataUrisMap(groups)
                )
                _lastHtmlSyncSucceeded.value = ok
                if (ok) {
                    isLocalIndexHtmlStale = false
                    _htmlSyncVersion.value = _htmlSyncVersion.value + 1
                }
            }

            queuePendingDriveArchiveFolder(cfgToRemove.folderName)
            synchronized(pendingSyncLock) {
                pendingDirtyGroups.remove(groupName)
                pendingDirtyGroups.remove(canonicalTitle)
                pendingDirtyGroups.remove(cfgToRemove.whatsappTitle)
                pendingHtmlMigrationGroups.remove(groupName)
                pendingHtmlMigrationGroups.remove(canonicalTitle)
                pendingHtmlMigrationGroups.remove(cfgToRemove.whatsappTitle)
                pendingIndexOnlySync = true
                pendingQueuedItemCount += 1
                persistPendingSyncFlagsLocked()
            }
            val hasDriveFolder = FolderSyncManager.getPersistedTreeUri(appContext) != null
            if (hasDriveFolder && isNetworkConnected()) {
                val ok = syncToDestinationFolderSuspend(
                    forceFullSync = false,
                    skipIfCleanAndRecent = false,
                    isManualUserTrigger = true
                )
                if (!ok) {
                    scheduleSyncForCurrentMode()
                }
            } else {
                scheduleSyncForCurrentMode()
            }
        }
    }

    private fun isTestMessage(msg: CapturedMessage): Boolean = HtmlGenerator.shouldExcludeMessage(msg)

    private fun reconcileRecentMediaLocked(
        includeAllUnlinkedMessages: Boolean = true,
        targetGroupsFilter: Set<String>? = null
    ): Boolean {
        val currentGroups = _trackedGroups.value
        if (currentGroups.isEmpty()) return false
        val currentMap = _messagesByGroup.value.toMutableMap()
        val now = System.currentTimeMillis()
        val allStoredMessages = currentMap.values.flatten()
        val alreadyLinkedFileNames = allStoredMessages
            .flatMap { it.attachments }
            .filterNot { MediaSyncHelper.isTemporaryPreviewFileName(it.fileName) }
            .mapTo(HashSet()) { it.fileName.trim() }

        // Prune claimedMediaFiles to only files whose sanitized filename is actually linked to a stored message
        val linkedLower = alreadyLinkedFileNames.mapTo(HashSet()) { it.lowercase() }
        claimedMediaFiles.removeAll { claimedPath ->
            val fileName = File(claimedPath.substringBefore('|')).name
            HtmlGenerator.sanitizeFolderName(fileName).lowercase() !in linkedLower
        }

        val filterKeys = targetGroupsFilter?.mapTo(HashSet()) {
            NotificationParser.normalizeGroupKey(it).ifBlank { it.trim().lowercase() }
        }
        val scopedMessages = if (filterKeys != null) {
            currentMap.entries
                .filter { (k, _) ->
                    val norm = NotificationParser.normalizeGroupKey(k).ifBlank { k.trim().lowercase() }
                    norm in filterKeys
                }
                .flatMap { it.value }
        } else {
            allStoredMessages
        }
        // Strictly reconcile real captured document messages (exact filename) AND confirmed recent
        // image/album messages (strict incoming vs Sent/ isolation + arrival-order barriers).
        val pendingImageUnattached = pendingUnattachedMediaMessagesById.values.filter { msg ->
            if (msg.isDeleted) return@filter false
            if (kotlin.math.abs(now - msg.timestamp) > 15 * 60_000L) return@filter false
            if (filterKeys == null) {
                true
            } else {
                val norm = NotificationParser.normalizeGroupKey(msg.groupName).ifBlank { msg.groupName.trim().lowercase() }
                norm in filterKeys
            }
        }
        val candidatePool = (scopedMessages + pendingImageUnattached).distinctBy { it.id }
        val candidateMessages = candidatePool.filter { msg ->
            if (msg.isDeleted) return@filter false
            val permCount = msg.attachments.count { !MediaSyncHelper.isTemporaryPreviewFileName(it.fileName) }
            val hasDocHint = MediaSyncHelper.extractDocumentFilenameHint(msg.messageText) != null
            if (hasDocHint) {
                return@filter permCount == 0 &&
                    (includeAllUnlinkedMessages || kotlin.math.abs(now - msg.timestamp) <= MediaSyncHelper.MEDIA_PROXIMITY_WINDOW_MS)
            }
            val expectedCount = maxOf(
                expectedMediaCountByMsgId[msg.id] ?: 1,
                MediaSyncHelper.extractExpectedAlbumCountFromText(msg.messageText),
                1
            )
            val hintCat = pendingMediaHintByMsgId[msg.id] ?: mediaSyncHelper.inferHintCategory(msg.messageText)
            val isConfirmedMediaMsg = (hintCat != null && hintCat != MediaCategory.DOCUMENTS) ||
                expectedCount >= 2 ||
                pendingUnattachedMediaMessagesById.containsKey(msg.id) ||
                msg.attachments.any { it.category == MediaCategory.IMAGES }
            if (!isConfirmedMediaMsg) return@filter false
            if (kotlin.math.abs(now - msg.timestamp) > 15 * 60_000L) return@filter false
            val isImg = hintCat == MediaCategory.IMAGES || msg.attachments.any { it.category == MediaCategory.IMAGES }
            permCount == 0 || permCount < expectedCount || (isImg && kotlin.math.abs(now - msg.timestamp) <= MediaSyncHelper.IMAGE_RECONCILE_ACTIVE_BURST_MS)
        }
        if (candidateMessages.isEmpty()) return false

        val hintOverrides = candidateMessages.mapNotNull { msg ->
            val cat = when {
                MediaSyncHelper.extractDocumentFilenameHint(msg.messageText) != null -> MediaCategory.DOCUMENTS
                else -> pendingMediaHintByMsgId[msg.id]
                    ?: mediaSyncHelper.inferHintCategory(msg.messageText)
                    ?: MediaCategory.IMAGES
            }
            msg.id to cat
        }.toMap()
        val expectedCountsForScan = candidateMessages.mapNotNull { msg ->
            val cnt = maxOf(
                expectedMediaCountByMsgId[msg.id] ?: 1,
                MediaSyncHelper.extractExpectedAlbumCountFromText(msg.messageText),
                1
            )
            if (cnt > 1) msg.id to cnt else null
        }.toMap()

        val matches = mediaSyncHelper.scanLocalWhatsAppMediaForMessages(
            messages = candidateMessages,
            groupRootDirResolver = {
                val c = getConfigForGroup(it)
                htmlWriter.getGroupDirectory(it, c.folderName)
            },
            claimedSourceFiles = claimedMediaFiles,
            alreadyLinkedFileNames = alreadyLinkedFileNames,
            hintedCategoryOverrides = hintOverrides,
            expectedMediaCounts = expectedCountsForScan,
            allRecentMessagesContext = scopedMessages
        )
        if (matches.isEmpty()) return false

        val touchedGroups = applyMediaMatchesLocked(currentMap, matches)
        if (touchedGroups.isNotEmpty()) {
            _messagesByGroup.value = currentMap
            _lastCapturedMessage.value = currentMap.values.flatten().maxByOrNull { it.timestamp }
            persistStateToFile(currentGroups, currentMap, currentConfigsList(currentGroups))
            return true
        }
        return false
    }

    private fun reconcileRecentMediaAndCollectGroupsLocked(targetGroupsFilter: Set<String>? = null): Set<String> {
        val currentGroups = getLatestTrackedGroups()
        if (currentGroups.isEmpty()) return emptySet()
        val currentMap = _messagesByGroup.value.toMutableMap()
        val filterKeys = targetGroupsFilter?.mapTo(HashSet()) {
            NotificationParser.normalizeGroupKey(it).ifBlank { it.trim().lowercase() }
        }
        val contextPool = if (filterKeys != null) {
            currentMap.entries
                .filter { (k, _) ->
                    val norm = NotificationParser.normalizeGroupKey(k).ifBlank { k.trim().lowercase() }
                    norm in filterKeys
                }
                .flatMap { it.value }
        } else {
            currentMap.values.flatten()
        }
        val alreadyLinkedFileNames = currentMap.values
            .flatten()
            .flatMap { it.attachments }
            .filterNot { MediaSyncHelper.isTemporaryPreviewFileName(it.fileName) }
            .mapTo(HashSet()) { it.fileName.trim() }
        val nowMs = System.currentTimeMillis()
        val pendingImageUnattached = pendingUnattachedMediaMessagesById.values.filter { msg ->
            if (msg.isDeleted || kotlin.math.abs(nowMs - msg.timestamp) > 15 * 60_000L) return@filter false
            if (filterKeys == null) {
                true
            } else {
                val norm = NotificationParser.normalizeGroupKey(msg.groupName).ifBlank { msg.groupName.trim().lowercase() }
                norm in filterKeys
            }
        }
        val candidates = (contextPool + pendingImageUnattached).distinctBy { it.id }.filter { msg ->
            if (msg.isDeleted) return@filter false
            val hasDoc = MediaSyncHelper.extractDocumentFilenameHint(msg.messageText) != null
            if (hasDoc) {
                return@filter msg.attachments.none { !MediaSyncHelper.isTemporaryPreviewFileName(it.fileName) }
            }
            val expectedCount = maxOf(
                expectedMediaCountByMsgId[msg.id] ?: 1,
                MediaSyncHelper.extractExpectedAlbumCountFromText(msg.messageText),
                1
            )
            val resolvedHintCat = pendingMediaHintByMsgId[msg.id]
                ?: mediaSyncHelper.inferHintCategory(msg.messageText)
            val isConfirmedMedia = (resolvedHintCat != null && resolvedHintCat != MediaCategory.DOCUMENTS) ||
                expectedCount >= 2 ||
                pendingUnattachedMediaMessagesById.containsKey(msg.id) ||
                msg.attachments.any { it.category == MediaCategory.IMAGES }
            if (!isConfirmedMedia || kotlin.math.abs(nowMs - msg.timestamp) > 15 * 60_000L) return@filter false
            val permCount = msg.attachments.count { !MediaSyncHelper.isTemporaryPreviewFileName(it.fileName) }
            val isImg = resolvedHintCat == MediaCategory.IMAGES ||
                msg.attachments.any { it.category == MediaCategory.IMAGES }
            permCount == 0 || permCount < expectedCount || (isImg && kotlin.math.abs(nowMs - msg.timestamp) <= MediaSyncHelper.IMAGE_RECONCILE_ACTIVE_BURST_MS)
        }
        if (candidates.isEmpty()) return emptySet()

        val hintOverrides = candidates.associate { msg ->
            val cat = if (MediaSyncHelper.extractDocumentFilenameHint(msg.messageText) != null) {
                MediaCategory.DOCUMENTS
            } else {
                pendingMediaHintByMsgId[msg.id]
                    ?: mediaSyncHelper.inferHintCategory(msg.messageText)
                    ?: MediaCategory.IMAGES
            }
            msg.id to cat
        }
        val expectedCountsForScan = candidates.mapNotNull { msg ->
            val cnt = maxOf(
                expectedMediaCountByMsgId[msg.id] ?: 1,
                MediaSyncHelper.extractExpectedAlbumCountFromText(msg.messageText),
                1
            )
            if (cnt > 1) msg.id to cnt else null
        }.toMap()

        val matches = mediaSyncHelper.scanLocalWhatsAppMediaForMessages(
            messages = candidates,
            groupRootDirResolver = {
                val c = getConfigForGroup(it)
                htmlWriter.getGroupDirectory(it, c.folderName)
            },
            claimedSourceFiles = claimedMediaFiles,
            alreadyLinkedFileNames = alreadyLinkedFileNames,
            hintedCategoryOverrides = hintOverrides,
            expectedMediaCounts = expectedCountsForScan,
            allRecentMessagesContext = contextPool
        )
        if (matches.isEmpty()) return emptySet()

        val touchedGroups = applyMediaMatchesLocked(currentMap, matches)
        if (touchedGroups.isNotEmpty()) {
            _messagesByGroup.value = currentMap
            _lastCapturedMessage.value = currentMap.values.flatten().maxByOrNull { it.timestamp }
            persistStateToFile(currentGroups, currentMap, currentConfigsList(currentGroups))
        }
        return touchedGroups
    }

    private fun sortAttachmentsChronologically(attachments: List<MediaAttachment>): List<MediaAttachment> {
        if (attachments.size <= 1) return attachments
        return attachments.sortedWith(
            compareBy<MediaAttachment>(
                { it.category.ordinal },
                { MediaSyncHelper.extractMediaFileSequenceNumber(it.fileName) },
                { it.fileName.lowercase() }
            )
        )
    }

    private fun applyMediaMatchesLocked(
        currentMap: MutableMap<String, List<CapturedMessage>>,
        matches: Map<String, List<MediaAttachment>>
    ): Set<String> {
        if (matches.isEmpty()) return emptySet()
        val touchedGroups = linkedSetOf<String>()
        for ((groupName, list) in currentMap.entries) {
            var groupModified = false
            val updatedList = list.map { msg ->
                val added = matches[msg.id].orEmpty()
                if (added.isNotEmpty()) {
                    groupModified = true
                    val cfg = getConfigForGroup(groupName)
                    val groupDir = htmlWriter.getGroupDirectory(groupName, cfg.folderName)
                    // Delete any temporary wa_pic_* / wa_* preview files on disk that are now superseded by real WhatsApp files
                    fun isSupersededTempPreview(oldAtt: MediaAttachment): Boolean =
                        MediaSyncHelper.isTemporaryPreviewFileName(oldAtt.fileName) &&
                            added.any { newAtt ->
                                !MediaSyncHelper.isTemporaryPreviewFileName(newAtt.fileName) &&
                                    (newAtt.category == oldAtt.category ||
                                        (newAtt.category == MediaCategory.STICKERS && oldAtt.category == MediaCategory.IMAGES))
                            }
                    msg.attachments.forEach { oldAtt ->
                        if (isSupersededTempPreview(oldAtt)) {
                            runCatching { File(groupDir, oldAtt.relativePath).delete() }
                        }
                    }
                    val retainedOld = msg.attachments.filterNot(::isSupersededTempPreview)
                    val mergedAttachments = sortAttachmentsChronologically(
                        (retainedOld + added).distinctBy { it.relativePath }
                    )
                    val permCount = mergedAttachments.count { !MediaSyncHelper.isTemporaryPreviewFileName(it.fileName) }
                    val desiredCount = maxOf(
                        expectedMediaCountByMsgId[msg.id] ?: 1,
                        MediaSyncHelper.extractExpectedAlbumCountFromText(msg.messageText),
                        1
                    )
                    if (permCount >= desiredCount) {
                        pendingMediaHintByMsgId.remove(msg.id)
                    }
                    msg.copy(attachments = mergedAttachments)
                } else {
                    msg
                }
            }
            if (groupModified) {
                currentMap[groupName] = MessageDeduplicator.deduplicateStoredMessages(updatedList)
                touchedGroups.add(groupName)
            }
        }
        for ((msgId, added) in matches) {
            val pendingMsg = pendingUnattachedMediaMessagesById.remove(msgId) ?: continue
            if (added.isEmpty()) continue
            val groupName = pendingMsg.groupName
            val existingList = currentMap[groupName].orEmpty()
            val promoted = pendingMsg.copy(
                attachments = sortAttachmentsChronologically((pendingMsg.attachments + added).distinctBy { it.relativePath })
            )
            val permCount = promoted.attachments.count { !MediaSyncHelper.isTemporaryPreviewFileName(it.fileName) }
            val desiredCount = maxOf(
                expectedMediaCountByMsgId[msgId] ?: 1,
                MediaSyncHelper.extractExpectedAlbumCountFromText(promoted.messageText),
                1
            )
            if (permCount >= desiredCount) {
                pendingMediaHintByMsgId.remove(msgId)
            }
            currentMap[groupName] = MessageDeduplicator.deduplicateStoredMessages(existingList + promoted)
            touchedGroups.add(groupName)
        }
        return touchedGroups
    }

    private fun inferHintCategoryFromCandidate(candidate: ExtractedMessageCandidate): MediaCategory? {
        mediaSyncHelper.inferHintCategory(candidate.messageText)?.let { return it }
        val mime = candidate.mediaMimeType?.trim()?.lowercase().orEmpty()
        when {
            mime.contains("webp") -> return MediaCategory.STICKERS
            mime.startsWith("image/") -> return MediaCategory.IMAGES
            mime.startsWith("video/") -> return MediaCategory.VIDEOS
            mime.startsWith("audio/") -> return MediaCategory.VOICEMAILS
            mime == "application/pdf" || mime.startsWith("application/") || mime.startsWith("text/") ->
                return MediaCategory.DOCUMENTS
        }
        if (candidate.hasPictureExtra) return MediaCategory.IMAGES
        return null
    }

    private fun collectOutgoingSentMediaLocked(
        preferredGroup: String? = null,
        sourcePackage: String = "com.whatsapp",
        diagnosticSource: String = "SentMedia"
    ): Set<String> {
        // Never scan local WhatsApp Sent/ or MediaStore folders to inject or synthesize outgoing messages
        // into a chat by timestamp or open-chat guesswork. Attachments are linked strictly to explicit
        // real messages captured inside that exact group.
        return emptySet()
    }

    fun reconcileActiveChatMedia(
        matchedGroup: String,
        sourcePackage: String = "com.whatsapp"
    ) {
        recordActiveChatContext(
            groupName = matchedGroup,
            sourcePackage = sourcePackage,
            fromSelfReplyOrAccessibility = true
        )
        // Run targeted reconciliation when this group has a pending document OR a recent incomplete image/album.
        val canonical = NotificationParser.matchTrackedGroup(matchedGroup, getLatestTrackedGroups()) ?: return
        val hasPendingDocForGroup = synchronized(pendingDocumentsLock) {
            pendingDocumentsList.any { it.groupName.equals(canonical, ignoreCase = true) }
        }
        val nowMs = System.currentTimeMillis()
        val hasPendingImageForGroup = pendingUnattachedMediaMessagesById.values.any {
            it.groupName.equals(canonical, ignoreCase = true) && kotlin.math.abs(nowMs - it.timestamp) <= 15 * 60_000L
        } || _messagesByGroup.value[canonical].orEmpty().any { msg ->
            !msg.isDeleted && kotlin.math.abs(nowMs - msg.timestamp) <= 15 * 60_000L && (
                pendingMediaHintByMsgId[msg.id] == MediaCategory.IMAGES ||
                    ((expectedMediaCountByMsgId[msg.id] ?: MediaSyncHelper.extractExpectedAlbumCountFromText(msg.messageText)) >= 2 &&
                        msg.attachments.count {
                            it.category == MediaCategory.IMAGES && !MediaSyncHelper.isTemporaryPreviewFileName(it.fileName)
                        } < maxOf(
                            expectedMediaCountByMsgId[msg.id] ?: 1,
                            MediaSyncHelper.extractExpectedAlbumCountFromText(msg.messageText)
                        ))
                )
        }
        if (!hasPendingDocForGroup && !hasPendingImageForGroup) return
        scope.launch {
            reconcileActiveChatMediaOnce(canonical, sourcePackage)
        }
    }

    /**
     * Strictly event-driven, coalesced one-shot follow-up for newly arrived WhatsApp images/albums.
     * WhatsApp frequently finishes downloading album JPEGs 1-6 seconds AFTER posting the notification
     * or rendering the bubble. Runs at most twice (2.5s, and 7.5s ONLY if still incomplete) with zero
     * background polling and zero wake-locks.
     */
    private fun scheduleOneShotImageAlbumFollowUp(groupNames: Collection<String>) {
        if (groupNames.isEmpty()) return
        synchronized(imageAlbumFollowUpLock) {
            pendingAlbumFollowUpGroups.addAll(groupNames)
            imageAlbumFollowUpJob?.cancel()
            imageAlbumFollowUpJob = scope.launch {
                val delaysMs = longArrayOf(2_500L, 5_000L, 10_000L, 18_000L)
                for ((passIdx, waitMs) in delaysMs.withIndex()) {
                    delay(waitMs)
                    val targetGroups = synchronized(imageAlbumFollowUpLock) {
                        pendingAlbumFollowUpGroups.toSet()
                    }
                    if (targetGroups.isEmpty()) return@launch
                    var stillNeedsFollowUp = false
                    writeMutex.withLock {
                        ensureInitialStateLoadedLocked()
                        val touched = runCatching {
                            reconcileRecentMediaAndCollectGroupsLocked(targetGroupsFilter = targetGroups)
                        }.getOrDefault(emptySet())
                        if (touched.isNotEmpty()) {
                            val latestMap = _messagesByGroup.value
                            for (grp in touched) {
                                val grpMsgs = latestMap[grp].orEmpty()
                                val grpCfg = getConfigForGroup(grp)
                                liveUpdateBus.emit(
                                    MessageUpdateEvent(
                                        groupName = grp,
                                        folderName = grpCfg.folderName,
                                        addedMessages = emptyList(),
                                        updatedCount = 1,
                                        totalGroupMessageCount = grpMsgs.size,
                                        latestTimestampMs = grpMsgs.maxOfOrNull { it.timestamp } ?: System.currentTimeMillis()
                                    )
                                )
                            }
                            if (isBatterySaverDeferring()) {
                                hasPendingLocalPersist = true
                                isLocalIndexHtmlStale = true
                                pendingLocalHtmlGroups.addAll(touched)
                                dirtyLocalHtmlGroupsSinceRender.addAll(touched)
                            } else {
                                scheduleDebouncedLocalFlushLocked(touched)
                            }
                            markDirtySyncGroups(touched, fullSync = false, queuedIncrement = touched.size)
                            dispatchSyncForTouchedGroups(touched)
                        }
                        if (passIdx < delaysMs.lastIndex) {
                            val nowCheck = System.currentTimeMillis()
                            val latestMap = _messagesByGroup.value
                            // If new images just landed in this pass, allow one more bounded check in case a 5-20+ photo
                            // album is still actively downloading in waves, while still terminating cleanly when idle.
                            val burstStillActivelyLanding = touched.isNotEmpty()
                            stillNeedsFollowUp = burstStillActivelyLanding || pendingUnattachedMediaMessagesById.values.any {
                                it.groupName in targetGroups && kotlin.math.abs(nowCheck - it.timestamp) <= 5 * 60_000L
                            } || targetGroups.any { grp ->
                                latestMap[grp].orEmpty().any { msg ->
                                    if (msg.isDeleted || kotlin.math.abs(nowCheck - msg.timestamp) > 5 * 60_000L) return@any false
                                    val expected = maxOf(
                                        expectedMediaCountByMsgId[msg.id] ?: 1,
                                        MediaSyncHelper.extractExpectedAlbumCountFromText(msg.messageText),
                                        1
                                    )
                                    val permCount = msg.attachments.count {
                                        !MediaSyncHelper.isTemporaryPreviewFileName(it.fileName)
                                    }
                                    val hintCat = pendingMediaHintByMsgId[msg.id]
                                    val hasUnattachedNonDoc = hintCat != null && hintCat != MediaCategory.DOCUMENTS && permCount == 0
                                    hasUnattachedNonDoc || (expected >= 2 && permCount < expected)
                                }
                            }
                        }
                    }
                    if (!stillNeedsFollowUp) {
                        synchronized(imageAlbumFollowUpLock) {
                            pendingAlbumFollowUpGroups.removeAll(targetGroups)
                        }
                        return@launch
                    }
                }
                synchronized(imageAlbumFollowUpLock) {
                    pendingAlbumFollowUpGroups.clear()
                }
            }
        }
    }

    private suspend fun reconcileActiveChatMediaOnce(
        matchedGroup: String,
        sourcePackage: String
    ): Boolean {
        return try {
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                val currentGroups = getLatestTrackedGroups()
                val canonicalGroup = NotificationParser.matchTrackedGroup(matchedGroup, currentGroups)
                    ?: return@withLock false

                val attachedPendingDocs = runCatching {
                    reconcilePendingDocumentsLocked(targetGroupsFilter = setOf(canonicalGroup))
                }.getOrDefault(false)
                val attachedToExisting = runCatching {
                    reconcileRecentMediaLocked(
                        includeAllUnlinkedMessages = false,
                        targetGroupsFilter = setOf(canonicalGroup)
                    )
                }.getOrDefault(false)
                if (attachedToExisting) {
                    syncPendingDocumentsStateLocked(_messagesByGroup.value)
                    scheduleDebouncedLocalFlushLocked(listOf(canonicalGroup))
                    scheduleDebouncedDestinationSync(listOf(canonicalGroup))
                    true
                } else {
                    attachedPendingDocs
                }
            }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Ensures only index.html exists / is updated locally without rebuilding every group's HTML
     * or running full media reconciliation (used when opening the in-app index reader).
     */
    fun ensureIndexHtmlUpToDateAsync() {
        scope.launch {
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                flushPendingLocalWritesLocked()
                if (!isLocalIndexHtmlStale && getIndexHtmlFile().exists()) {
                    return@withLock
                }
                val groups = _trackedGroups.value
                val ok = htmlWriter.writeIndexOnlyHtml(
                    trackedGroups = groups,
                    messagesByGroup = _messagesByGroup.value,
                    displayNamesByGroup = currentDisplayNamesMap(groups),
                    folderNamesByGroup = currentFolderNamesMap(groups),
                    driveLinksByGroup = currentDriveLinksMap(groups),
                    skipUncachedThumbnails = true,
                    avatarDataUrisByGroup = currentAvatarDataUrisMap(groups)
                )
                _lastHtmlSyncSucceeded.value = ok
                if (ok) {
                    isLocalIndexHtmlStale = false
                    _htmlSyncVersion.value = _htmlSyncVersion.value + 1
                }
            }
        }
    }

    /**
     * Ensures only the requested group's messages.html and index.html are written locally,
     * leaving all other groups untouched for minimal battery & CPU usage when opening one group.
     */
    fun ensureGroupHtmlUpToDateAsync(groupName: String) {
        val cleanName = groupName.trim()
        if (cleanName.isBlank()) {
            ensureIndexHtmlUpToDateAsync()
            return
        }
        scope.launch {
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                flushPendingLocalWritesLocked()
                val canonical = NotificationParser.matchTrackedGroup(cleanName, _trackedGroups.value) ?: cleanName
                val groupFileExists = getGroupMessagesHtmlFile(canonical).exists()
                val indexExists = getIndexHtmlFile().exists()
                if (canonical !in dirtyLocalHtmlGroupsSinceRender &&
                    !isLocalIndexHtmlStale &&
                    groupFileExists &&
                    indexExists
                ) {
                    return@withLock
                }
                val groups = _trackedGroups.value
                val ok = htmlWriter.writeGroupAndIndexHtml(
                    groupName = canonical,
                    trackedGroups = groups,
                    messagesByGroup = _messagesByGroup.value,
                    displayNamesByGroup = currentDisplayNamesMap(groups),
                    folderNamesByGroup = currentFolderNamesMap(groups),
                    driveLinksByGroup = currentDriveLinksMap(groups),
                    skipUncachedThumbnails = true,
                    pinnedMessage = getConfigForGroup(canonical).pinnedMessage,
                    avatarDataUrisByGroup = currentAvatarDataUrisMap(groups)
                )
                _lastHtmlSyncSucceeded.value = ok
                if (ok) {
                    isLocalIndexHtmlStale = false
                    dirtyLocalHtmlGroupsSinceRender.remove(canonical)
                    _htmlSyncVersion.value = _htmlSyncVersion.value + 1
                }
            }
        }
    }

    fun syncAllHtmlFilesAsync(includeUncachedThumbnails: Boolean = false) {
        scope.launch {
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                flushPendingLocalWritesLocked()
                purgeCachedJunkAndDuplicatesLocked()
                reconcileRecentMediaLocked()
                val groups = _trackedGroups.value
                val ok = htmlWriter.writeAllHtml(
                    trackedGroups = groups,
                    messagesByGroup = _messagesByGroup.value,
                    displayNamesByGroup = currentDisplayNamesMap(groups),
                    folderNamesByGroup = currentFolderNamesMap(groups),
                    driveLinksByGroup = currentDriveLinksMap(groups),
                    skipUncachedThumbnails = !includeUncachedThumbnails && isBatterySaverDeferring(),
                    pinnedMessagesByGroup = currentPinnedMessagesMap(groups),
                    avatarDataUrisByGroup = currentAvatarDataUrisMap(groups)
                )
                _lastHtmlSyncSucceeded.value = ok
                if (ok) {
                    _htmlSyncVersion.value = _htmlSyncVersion.value + 1
                }
            }
        }
    }

    fun syncToDestinationFolderAsync(
        forceFullSync: Boolean = false,
        isManualUserTrigger: Boolean = false
    ) {
        driveSyncScope.launch {
            syncToDestinationFolderSuspend(
                forceFullSync = forceFullSync,
                skipIfCleanAndRecent = false,
                isManualUserTrigger = isManualUserTrigger
            )
        }
    }

    fun syncSingleGroupAsync(
        groupName: String,
        force: Boolean = true
    ) {
        driveSyncScope.launch {
            syncSingleGroupSuspend(groupName = groupName, force = force)
        }
    }

    fun syncSelectedGroupsAsync(groupNames: Set<String>) {
        if (groupNames.isEmpty()) return
        driveSyncScope.launch {
            syncSelectedGroupsSuspend(groupNames)
        }
    }

    suspend fun syncSelectedGroupsSuspend(groupNames: Set<String>): Boolean = withContext(driveSyncDispatcher) {
        val tracked = _trackedGroups.value
        val targets = filterSyncEnabledGroups(
            candidateGroups = groupNames,
            configs = _groupConfigs.value,
            trackedGroups = tracked
        )
        if (targets.isEmpty()) {
            logDiagnostic(
                category = "DRIVE",
                detail = "Skipped selective sync: no sync-enabled groups in selection"
            )
            return@withContext false
        }
        if (targets.size == 1) {
            return@withContext syncSingleGroupSuspend(targets.first(), force = true, isManualUserTrigger = true)
        }
        if (handleSyncCooldownGate(
                reason = "syncSelectedGroups",
                dirtyGroupsToPreserve = targets,
                isFullSmartSync = false,
                isManualTrigger = true
            )
        ) {
            return@withContext false
        }
        consecutiveAutoSyncFailures = 0
        autoSyncBackoffUntilMs = 0L
        syncDebounceJob?.cancel()
        _syncingGroups.value = _syncingGroups.value + targets
        try {
            folderSyncMutex.withLock {
                if (handleSyncCooldownGate(
                        reason = "syncSelectedGroupsLocked",
                        dirtyGroupsToPreserve = targets,
                        isFullSmartSync = false,
                        isManualTrigger = true
                    )
                ) {
                    return@withLock false
                }
                _isSyncingFolder.value = true
                _syncProgress.value = SyncProgressState(
                    isActive = true,
                    stepLabel = "Scanning local messages & media...",
                    currentGroupName = "",
                    completedSteps = 0,
                    totalSteps = targets.size + 1,
                    isManualForce = true,
                    overallFractionOverride = 0.03f
                )
                logDiagnostic(
                    category = "DRIVE",
                    detail = "Starting selective manual sync (${targets.size} group(s): ${targets.joinToString()})"
                )
                try {
                    executePendingDriveCleanupOpsLocked()
                    val snapshot = writeMutex.withLock {
                        ensureInitialStateLoadedLocked()
                        flushPendingLocalWritesLocked()
                        runCatching { reconcilePendingDocumentsLocked(targetGroupsFilter = targets) }
                        runCatching {
                            reconcileRecentMediaLocked(
                                includeAllUnlinkedMessages = false,
                                targetGroupsFilter = targets
                            )
                        }
                        buildSyncSnapshotLocked()
                    }
                    val enabledDriveGroups = snapshot.trackedGroups.filter { isGroupSyncEnabled(it) }
                    val syncAppearanceSig = currentDriveAppearanceSignature()
                    val currentSigs = buildCurrentGroupSignatures(snapshot, syncAppearanceSig)
                    val syncResult = FolderSyncManager.syncToFolderDetailed(
                        context = appContext,
                        htmlWriter = htmlWriter,
                        trackedGroups = enabledDriveGroups,
                        messagesByGroup = snapshot.messagesByGroup,
                        displayNamesByGroup = snapshot.displayNamesByGroup,
                        folderNamesByGroup = snapshot.folderNamesByGroup,
                        driveLinksByGroup = snapshot.driveLinksByGroup,
                        dirtyGroupsOnly = targets,
                        webAppUrl = _webAppUrl.value,
                        shouldContinue = { true },
                        isManualForce = true,
                        onProgress = { stepLabel, currentGroup, completedSteps, totalSteps ->
                            _syncProgress.update { current ->
                                current.withOverallStep(
                                    stepLabel = stepLabel,
                                    currentGroupName = currentGroup,
                                    completedSteps = completedSteps,
                                    totalSteps = totalSteps,
                                    overallFractionOverride = null
                                )
                            }
                        },
                        onGroupProgress = { groupKey, displayName, stepLabel, fraction, completedItems, totalItems ->
                            _syncProgress.update { current ->
                                current.withGroupProgress(
                                    groupKey = groupKey,
                                    displayName = displayName,
                                    stepLabel = stepLabel,
                                    fraction = fraction,
                                    completedItems = completedItems,
                                    totalItems = totalItems
                                )
                            }
                        },
                        onOverallFraction = { stepLabel, currentGroup, completedSteps, totalSteps, overallFraction ->
                            _syncProgress.update { current ->
                                current.withOverallStep(
                                    stepLabel = stepLabel,
                                    currentGroupName = currentGroup,
                                    completedSteps = completedSteps,
                                    totalSteps = totalSteps,
                                    overallFractionOverride = overallFraction
                                )
                            }
                        },
                        pinnedMessagesByGroup = snapshot.pinnedMessagesByGroup,
                        avatarDataUrisByGroup = snapshot.avatarDataUrisByGroup,
                        incognitoByGroup = snapshot.incognitoByGroup,
                        filtersByGroup = snapshot.filtersByGroup,
                        accentHexByGroup = snapshot.accentHexByGroup
                    )
                    armHardSyncCooldown()
                    if (syncResult.success) {
                        val syncedSet = (syncResult.syncedGroupNames + targets).toList()
                        recordSyncedGroupSignatures(syncedSet, currentSigs)
                        val syncedNorms = syncedSet.map {
                            NotificationParser.normalizeGroupKey(it).ifBlank { it.trim().lowercase() }
                        }.toSet()
                        synchronized(pendingSyncLock) {
                            pendingDirtyGroups.removeAll { existing ->
                                existing in syncResult.syncedGroupNames ||
                                    existing in targets ||
                                    (NotificationParser.normalizeGroupKey(existing).ifBlank { existing.trim().lowercase() } in syncedNorms)
                            }
                            pendingQueuedItemCount = pendingDirtyGroups.size + if (pendingFullSync || pendingIndexOnlySync) 1 else 0
                            persistPendingSyncFlagsLocked()
                            refreshQueuedSyncCountLocked()
                        }
                        if (syncResult.discoveredFileIdsByDrivePath.isNotEmpty()) {
                            applyDiscoveredDriveFileIdsAndUpdateLocalHtml(syncResult.discoveredFileIdsByDrivePath)
                        }
                        val linkerUrl = _webAppUrl.value.trim()
                        if (linkerUrl.isNotBlank()) {
                            scope.launch(Dispatchers.IO) {
                                runCatching {
                                    DriveLinkerScript.triggerPostSyncLinkerIfConfigured(linkerUrl, syncedSet)
                                }
                            }
                        }
                        _lastSyncSummary.value = SyncRunSummary(
                            syncedGroups = syncedSet,
                            skippedUpToDateGroups = emptyList(),
                            isFullSmartSync = false,
                            reason = "Synced ${syncedSet.size} selected group(s)"
                        )
                        recordLastSyncedGroup("${syncResult.syncedGroupNames.size} selected group(s)")
                        logDiagnostic(
                            category = "DRIVE",
                            detail = "Selective sync complete (${syncResult.syncedGroupNames.size} group(s))"
                        )
                    } else {
                        _lastSyncSummary.value = SyncRunSummary(
                            syncedGroups = syncResult.syncedGroupNames.toList(),
                            failedGroups = (targets - syncResult.syncedGroupNames).toList(),
                            isFullSmartSync = false,
                            reason = syncResult.errorMessage ?: "Selective sync failed"
                        )
                        logDiagnostic(
                            category = "DRIVE",
                            detail = "Selective sync failed: ${syncResult.errorMessage ?: "Unknown error"}"
                        )
                    }
                    _lastFolderSyncTime.value = FolderSyncManager.getLastSyncTime(appContext)
                    _driveLinkerConnected.value = FolderSyncManager.isDriveLinkerConnected(appContext)
                    syncResult.success
                } finally {
                    _isSyncingFolder.value = false
                    _syncingGroups.value = emptySet()
                    _syncProgress.value = SyncProgressState()
                }
            }
        } finally {
            _syncingGroups.value = _syncingGroups.value - targets
        }
    }

    private data class SyncSnapshot(
        val trackedGroups: List<String>,
        val messagesByGroup: Map<String, List<CapturedMessage>>,
        val displayNamesByGroup: Map<String, String>,
        val folderNamesByGroup: Map<String, String>,
        val driveLinksByGroup: Map<String, String>,
        val pinnedMessagesByGroup: Map<String, PinnedMessageInfo>,
        val avatarDataUrisByGroup: Map<String, String>,
        val incognitoByGroup: Map<String, Boolean>,
        val filtersByGroup: Map<String, GroupFilterConfig>,
        val accentHexByGroup: Map<String, String?>
    )

    private fun buildSyncSnapshotLocked(): SyncSnapshot {
        val g = _trackedGroups.value.toList()
        return SyncSnapshot(
            trackedGroups = g,
            messagesByGroup = _messagesByGroup.value.mapValues { it.value.toList() },
            displayNamesByGroup = currentDisplayNamesMap(g),
            folderNamesByGroup = currentFolderNamesMap(g),
            driveLinksByGroup = currentDriveLinksMap(g),
            pinnedMessagesByGroup = currentPinnedMessagesMap(g),
            avatarDataUrisByGroup = currentAvatarDataUrisMap(g),
            incognitoByGroup = currentIncognitoMap(g),
            filtersByGroup = currentFiltersMap(g),
            accentHexByGroup = currentAccentHexMap(g)
        )
    }

    suspend fun syncSingleGroupSuspend(
        groupName: String,
        force: Boolean = true,
        isManualUserTrigger: Boolean = force
    ): Boolean = withContext(driveSyncDispatcher) {
        val cleanGroupName = NotificationParser.cleanTitle(groupName).ifBlank { groupName.trim() }
        if (cleanGroupName.isBlank()) return@withContext false
        val canonicalTarget = NotificationParser.matchTrackedGroup(cleanGroupName, _trackedGroups.value) ?: cleanGroupName
        if (!isGroupSyncEnabled(canonicalTarget)) {
            immediateGroupSyncJobs[canonicalTarget]?.cancel()
            synchronized(pendingSyncLock) {
                val targetNorm = NotificationParser.normalizeGroupKey(canonicalTarget).ifBlank { canonicalTarget.lowercase() }
                pendingDirtyGroups.removeAll { existing ->
                    existing == canonicalTarget ||
                        (NotificationParser.normalizeGroupKey(existing).ifBlank { existing.trim().lowercase() } == targetNorm)
                }
                pendingQueuedItemCount = pendingDirtyGroups.size + if (pendingFullSync || pendingIndexOnlySync) 1 else 0
                persistPendingSyncFlagsLocked()
            }
            logDiagnostic(
                category = "DRIVE",
                detail = "Skipped sync (group set to Don't Sync in Drive & Sync)",
                target = canonicalTarget
            )
            return@withContext true
        }
        if (handleSyncCooldownGate(
                reason = "syncSingleGroup:$canonicalTarget",
                dirtyGroupsToPreserve = listOf(canonicalTarget),
                isFullSmartSync = false,
                isManualTrigger = isManualUserTrigger || force
            )
        ) {
            return@withContext false
        }
        if (isManualUserTrigger) {
            consecutiveAutoSyncFailures = 0
            autoSyncBackoffUntilMs = 0L
            syncDebounceJob?.cancel()
            immediateGroupSyncJobs[cleanGroupName]?.cancel()
        }
        val isManual = force || isManualUserTrigger
        if (!isManual && !canUploadNow(force = false, reason = "syncSingleGroup:$cleanGroupName")) {
            markDirtySyncGroups(listOf(cleanGroupName), fullSync = false, queuedIncrement = 1)
            scheduleSyncForCurrentMode()
            return@withContext true
        }
        _syncingGroups.value = _syncingGroups.value + cleanGroupName
        try {
            return@withContext folderSyncMutex.withLock {
                if (handleSyncCooldownGate(
                        reason = "syncSingleGroupLocked:$canonicalTarget",
                        dirtyGroupsToPreserve = listOf(canonicalTarget),
                        isFullSmartSync = false,
                        isManualTrigger = isManual
                    )
                ) {
                    return@withLock false
                }
                if (!isManual && !canUploadNow(force = false, reason = "syncSingleGroupLocked:$cleanGroupName")) {
                    markDirtySyncGroups(listOf(cleanGroupName), fullSync = false, queuedIncrement = 1)
                    scheduleSyncForCurrentMode()
                    return@withLock true
                }
                if (!isManualUserTrigger && MediaSyncHelper.isThermalThrottled(appContext)) {
                    lastSyncThermalPaused = true
                    markDirtySyncGroups(listOf(cleanGroupName), fullSync = false, queuedIncrement = 0)
                    runCatching { FolderSyncWorker.triggerImmediateSync(appContext, forceFull = false, isManual = false) }
                    return@withLock false
                }
                _isSyncingFolder.value = true
                val singleDisplayName = getConfigForGroup(cleanGroupName).displayName.ifBlank { cleanGroupName }
                _syncProgress.value = SyncProgressState(
                    isActive = true,
                    stepLabel = "Scanning $singleDisplayName...",
                    currentGroupName = singleDisplayName,
                    completedSteps = 0,
                    totalSteps = 2,
                    isManualForce = isManualUserTrigger,
                    overallFractionOverride = 0.03f
                ).withGroupProgress(
                    groupKey = cleanGroupName,
                    displayName = singleDisplayName,
                    stepLabel = "Scanning local messages & media...",
                    fraction = 0.05f
                )
                logDiagnostic(
                    category = "DRIVE",
                    detail = "Starting single-group sync (force=$isManual, manual=$isManualUserTrigger)",
                    target = cleanGroupName
                )
                try {
                    executePendingDriveCleanupOpsLocked()
                    val snapshot = writeMutex.withLock {
                        ensureInitialStateLoadedLocked()
                        flushPendingLocalWritesLocked()
                        runCatching { reconcilePendingDocumentsLocked(targetGroupsFilter = setOf(cleanGroupName)) }
                        runCatching {
                            reconcileRecentMediaLocked(
                                includeAllUnlinkedMessages = false,
                                targetGroupsFilter = setOf(cleanGroupName)
                            )
                        }
                        buildSyncSnapshotLocked()
                    }
                    val enabledDriveGroups = snapshot.trackedGroups.filter { isGroupSyncEnabled(it) }
                    val syncAppearanceSig = currentDriveAppearanceSignature()
                    val currentSigs = buildCurrentGroupSignatures(snapshot, syncAppearanceSig)
                    val syncResult = FolderSyncManager.syncToFolderDetailed(
                        context = appContext,
                        htmlWriter = htmlWriter,
                        trackedGroups = enabledDriveGroups,
                        messagesByGroup = snapshot.messagesByGroup,
                        displayNamesByGroup = snapshot.displayNamesByGroup,
                        folderNamesByGroup = snapshot.folderNamesByGroup,
                        driveLinksByGroup = snapshot.driveLinksByGroup,
                        dirtyGroupsOnly = setOf(cleanGroupName),
                        webAppUrl = _webAppUrl.value,
                        shouldContinue = { isManual || !isBatterySaverDeferring() },
                        isManualForce = isManualUserTrigger,
                        onProgress = { stepLabel, currentGroup, completedSteps, totalSteps ->
                            _syncProgress.update { current ->
                                current.withOverallStep(
                                    stepLabel = stepLabel,
                                    currentGroupName = currentGroup,
                                    completedSteps = completedSteps,
                                    totalSteps = totalSteps,
                                    overallFractionOverride = null
                                )
                            }
                        },
                        onGroupProgress = { groupKey, displayName, stepLabel, fraction, completedItems, totalItems ->
                            _syncProgress.update { current ->
                                current.withGroupProgress(
                                    groupKey = groupKey,
                                    displayName = displayName,
                                    stepLabel = stepLabel,
                                    fraction = fraction,
                                    completedItems = completedItems,
                                    totalItems = totalItems
                                )
                            }
                        },
                        onOverallFraction = { stepLabel, currentGroup, completedSteps, totalSteps, overallFraction ->
                            _syncProgress.update { current ->
                                current.withOverallStep(
                                    stepLabel = stepLabel,
                                    currentGroupName = currentGroup,
                                    completedSteps = completedSteps,
                                    totalSteps = totalSteps,
                                    overallFractionOverride = overallFraction
                                )
                            }
                        },
                        pinnedMessagesByGroup = snapshot.pinnedMessagesByGroup,
                        avatarDataUrisByGroup = snapshot.avatarDataUrisByGroup,
                        incognitoByGroup = snapshot.incognitoByGroup,
                        filtersByGroup = snapshot.filtersByGroup,
                        accentHexByGroup = snapshot.accentHexByGroup
                    )
                    lastSyncThermalPaused = syncResult.thermalPaused
                    armHardSyncCooldown()
                    if (syncResult.success) {
                        recordSyncedGroupSignatures(listOf(canonicalTarget), currentSigs)
                        consecutiveAutoSyncFailures = 0
                        autoSyncBackoffUntilMs = 0L
                        if (!isManualUserTrigger) {
                            lastAutoSyncCompletedAtMs = System.currentTimeMillis()
                        }
                        val targetNorm = NotificationParser.normalizeGroupKey(cleanGroupName)
                            .ifBlank { cleanGroupName.lowercase() }
                        var nothingLeftPending = false
                        synchronized(pendingSyncLock) {
                            pendingDirtyGroups.removeAll { existing ->
                                existing == cleanGroupName ||
                                    (NotificationParser.normalizeGroupKey(existing).ifBlank { existing.trim().lowercase() } == targetNorm)
                            }
                            pendingQueuedItemCount = pendingDirtyGroups.size + if (pendingFullSync || pendingIndexOnlySync) 1 else 0
                            persistPendingSyncFlagsLocked()
                            nothingLeftPending = !pendingFullSync && pendingDirtyGroups.isEmpty() && !pendingIndexOnlySync
                        }
                        if (nothingLeftPending) {
                            syncDebounceJob?.cancel()
                        }
                        if (syncResult.discoveredFileIdsByDrivePath.isNotEmpty()) {
                            applyDiscoveredDriveFileIdsAndUpdateLocalHtml(syncResult.discoveredFileIdsByDrivePath)
                        }
                        val linkerUrl = _webAppUrl.value.trim()
                        if (linkerUrl.isNotBlank()) {
                            scope.launch(Dispatchers.IO) {
                                runCatching {
                                    DriveLinkerScript.triggerPostSyncLinkerIfConfigured(linkerUrl, listOf(canonicalTarget))
                                }
                            }
                        }
                        _lastSyncSummary.value = SyncRunSummary(
                            syncedGroups = listOf(canonicalTarget),
                            isFullSmartSync = false,
                            reason = "Synced $singleDisplayName"
                        )
                        recordLastSyncedGroup(getConfigForGroup(cleanGroupName).displayName)
                        logDiagnostic(
                            category = "DRIVE",
                            detail = "Finished single-group sync",
                            target = cleanGroupName
                        )
                    } else {
                        _lastSyncSummary.value = SyncRunSummary(
                            failedGroups = listOf(canonicalTarget),
                            isFullSmartSync = false,
                            reason = syncResult.errorMessage ?: "Single-group sync failed"
                        )
                        if (!isManualUserTrigger && syncResult.abortReason == SyncAbortReason.NONE) {
                            val nextFailures = (consecutiveAutoSyncFailures + 1).coerceAtMost(10)
                            consecutiveAutoSyncFailures = nextFailures
                            autoSyncBackoffUntilMs = System.currentTimeMillis() + computeAutoSyncBackoffMs(nextFailures)
                        }
                        markDirtySyncGroups(listOf(cleanGroupName), fullSync = false, queuedIncrement = 1)
                        val abortDetail = when (syncResult.abortReason) {
                            SyncAbortReason.UNPLUGGED -> "Aborted single-group sync cleanly on unplug"
                            SyncAbortReason.OVERHEAT -> "Paused single-group sync due to device temperature"
                            SyncAbortReason.NONE -> syncResult.errorMessage ?: "Single-group sync failed"
                        }
                        logDiagnostic(
                            category = if (syncResult.abortReason != SyncAbortReason.NONE) "BATTERY" else "DRIVE",
                            detail = abortDetail,
                            target = cleanGroupName
                        )
                    }
                    _lastFolderSyncTime.value = FolderSyncManager.getLastSyncTime(appContext)
                    _driveLinkerConnected.value = FolderSyncManager.isDriveLinkerConnected(appContext)
                    syncResult.success
                } catch (t: Throwable) {
                    if (!isManualUserTrigger) {
                        val nextFailures = (consecutiveAutoSyncFailures + 1).coerceAtMost(10)
                        consecutiveAutoSyncFailures = nextFailures
                        autoSyncBackoffUntilMs = System.currentTimeMillis() + computeAutoSyncBackoffMs(nextFailures)
                    }
                    markDirtySyncGroups(listOf(cleanGroupName), fullSync = false, queuedIncrement = 1)
                    logDiagnostic(
                        category = "DRIVE",
                        detail = "Single-group sync exception: ${t.message ?: t::class.java.simpleName}",
                        target = cleanGroupName
                    )
                    false
                } finally {
                    _isSyncingFolder.value = false
                    _syncProgress.value = SyncProgressState()
                }
            }
        } finally {
            _syncingGroups.value = _syncingGroups.value - cleanGroupName
        }
    }

    private fun restorePendingSyncFlags(
        fullSync: Boolean,
        dirtyGroups: Set<String>,
        htmlMigrationGroups: Set<String> = emptySet(),
        indexOnly: Boolean,
        queuedCount: Int
    ) {
        if (!fullSync && dirtyGroups.isEmpty() && htmlMigrationGroups.isEmpty() && !indexOnly && queuedCount <= 0) return
        synchronized(pendingSyncLock) {
            if (fullSync) pendingFullSync = true
            for (g in dirtyGroups) {
                if (g.isNotBlank()) pendingDirtyGroups.add(g)
            }
            for (g in htmlMigrationGroups) {
                if (g.isNotBlank()) pendingHtmlMigrationGroups.add(g)
            }
            if (indexOnly) pendingIndexOnlySync = true
            if (queuedCount > 0) pendingQueuedItemCount += queuedCount
            val hasAny = pendingFullSync ||
                pendingDirtyGroups.isNotEmpty() ||
                pendingHtmlMigrationGroups.isNotEmpty() ||
                pendingIndexOnlySync
            if (hasAny && firstPendingSyncQueuedAtMs == 0L) {
                firstPendingSyncQueuedAtMs = System.currentTimeMillis()
            }
            persistPendingSyncFlagsLocked()
        }
        if (hasPendingSyncWork()) {
            armPendingQueueWatchdog()
        }
    }

    suspend fun syncToDestinationFolderSuspend(
        forceFullSync: Boolean = false,
        skipIfCleanAndRecent: Boolean = false,
        isManualUserTrigger: Boolean = false
    ): Boolean = withContext(driveSyncDispatcher) {
        if (handleSyncCooldownGate(
                reason = if (forceFullSync) "syncEverything" else "syncQueue",
                dirtyGroupsToPreserve = emptyList(),
                isFullSmartSync = forceFullSync && isManualUserTrigger,
                isManualTrigger = isManualUserTrigger
            )
        ) {
            return@withContext false
        }
        if (isManualUserTrigger) {
            consecutiveAutoSyncFailures = 0
            autoSyncBackoffUntilMs = 0L
            syncDebounceJob?.cancel()
            unlinkedBackfillJob?.cancel()
        }
        if (!isManualUserTrigger && isBatterySaverDeferring()) {
            syncDebounceJob?.cancel()
            unlinkedBackfillJob?.cancel()
            runCatching { FolderSyncWorker.cancelAllNonChargingWork(appContext) }
            rescheduleChargingWorkIfPending()
            return@withContext true
        }
        return@withContext folderSyncMutex.withLock {
            if (handleSyncCooldownGate(
                    reason = if (forceFullSync) "syncEverythingLocked" else "syncQueueLocked",
                    dirtyGroupsToPreserve = emptyList(),
                    isFullSmartSync = forceFullSync && isManualUserTrigger,
                    isManualTrigger = isManualUserTrigger
                )
            ) {
                return@withLock false
            }
            if (!isManualUserTrigger && isBatterySaverDeferring()) {
                syncDebounceJob?.cancel()
                unlinkedBackfillJob?.cancel()
                runCatching { FolderSyncWorker.cancelAllNonChargingWork(appContext) }
                rescheduleChargingWorkIfPending()
                return@withLock true
            }
            if (!isManualUserTrigger && MediaSyncHelper.isThermalThrottled(appContext, isCharging = isDeviceCharging())) {
                lastSyncThermalPaused = true
                return@withLock false
            }
            executePendingDriveCleanupOpsLocked()
            var prevQueuedCount = 0
            val htmlMigrationSnapshot: Set<String> = emptySet()
            val (doFullSync, dirtyGroups, doIndexOnly) = synchronized(pendingSyncLock) {
                // Guarantee automatic syncs (charging/live) NEVER perform a full sync or hijack with unchanged groups.
                val full = forceFullSync && isManualUserTrigger
                val groupsCopy = pendingDirtyGroups.toSet()
                val idxOnly = pendingIndexOnlySync
                prevQueuedCount = pendingQueuedItemCount
                pendingFullSync = false
                pendingDirtyGroups.clear()
                pendingHtmlMigrationGroups.clear()
                pendingIndexOnlySync = false
                pendingQueuedItemCount = 0
                firstPendingSyncQueuedAtMs = 0L
                persistPendingSyncFlagsLocked()
                Triple(full, groupsCopy, idxOnly)
            }

            val filteredDirtyGroups = filterSyncEnabledGroups(
                candidateGroups = dirtyGroups,
                configs = _groupConfigs.value,
                trackedGroups = _trackedGroups.value
            )
            if (!doFullSync && filteredDirtyGroups.isEmpty() && !doIndexOnly) {
                // Never run empty syncs even while charging (including when touched groups are set to Don't Sync)
                cancelPendingQueueWatchdog()
                return@withLock true
            }

            val enabledTrackedPreview = _trackedGroups.value.filter { isGroupSyncEnabled(it) }
            if (doFullSync && enabledTrackedPreview.isEmpty() && _trackedGroups.value.isNotEmpty()) {
                logDiagnostic(
                    category = "DRIVE",
                    detail = "Drive sync skipped: all ${_trackedGroups.value.size} tracked group(s) are set to Don't Sync"
                )
                cancelPendingQueueWatchdog()
                return@withLock true
            }

            val combinedNonFullTargets = filteredDirtyGroups
            val singleDirtyGroup = if (!doFullSync && filteredDirtyGroups.size == 1) {
                filteredDirtyGroups.first()
            } else {
                null
            }
            _isSyncingFolder.value = true
            // Never light up spinners on all 12+ groups before we know which ones actually changed!
            _syncingGroups.value = combinedNonFullTargets
            val initialTotalSteps = (combinedNonFullTargets.size.coerceAtLeast(1)) + 1
            _syncProgress.value = SyncProgressState(
                isActive = true,
                stepLabel = if (doFullSync) "Checking for changes..." else "Scanning local messages & media...",
                currentGroupName = singleDirtyGroup.orEmpty(),
                completedSteps = 0,
                totalSteps = initialTotalSteps,
                isManualForce = isManualUserTrigger,
                overallFractionOverride = 0.03f
            )
            logDiagnostic(
                category = "DRIVE",
                detail = "Sync start (full=$doFullSync, enabled=${enabledTrackedPreview.size}/${_trackedGroups.value.size}, dirty=${filteredDirtyGroups.joinToString().ifBlank { "none" }}, indexOnly=$doIndexOnly, manual=$isManualUserTrigger)"
            )
            try {
                val syncAppearanceSig = currentDriveAppearanceSignature()
                val lastSyncedSigsSnapshot = synchronized(lastSyncedGroupSignaturesLock) {
                    loadLastSyncedGroupSignaturesForCurrentTreeLocked().toMap()
                }
                val cursorsSnapshot = synchronized(chatSyncCursorsLock) {
                    loadChatSyncCursorsForCurrentTreeLocked().toMap()
                }
                val preSnapshot = writeMutex.withLock {
                    ensureInitialStateLoadedLocked()
                    flushPendingLocalWritesLocked()
                    buildSyncSnapshotLocked()
                }
                val batterySnap = queryBatteryPowerSnapshot()
                val thermalNow = MediaSyncHelper.isThermalThrottled(appContext, isCharging = batterySnap.isCharging)
                val threeWayReport = computeThreeWayReconciliation(
                    trackedGroups = preSnapshot.trackedGroups,
                    messagesByGroup = preSnapshot.messagesByGroup,
                    configs = _groupConfigs.value,
                    cursorsByGroup = cursorsSnapshot,
                    pendingDirtyGroups = filteredDirtyGroups,
                    batterySnapshot = batterySnap,
                    thermalThrottled = thermalNow,
                    appInForeground = appInForeground
                )
                val preCurrentSigs = buildCurrentGroupSignatures(preSnapshot, syncAppearanceSig)
                val cursorDivergedGroups = threeWayReport.perChatBreakdowns
                    .filter { it.needsDriveSync && (it.pendingMessagesCount > 0 || it.pendingMediaCount > 0) }
                    .mapTo(LinkedHashSet()) { it.groupName }
                val smartPlan = if (doFullSync) {
                    planSmartSyncEverythingGroups(
                        trackedGroups = preSnapshot.trackedGroups,
                        configs = _groupConfigs.value,
                        messagesByGroup = preSnapshot.messagesByGroup,
                        driveLinksByGroup = preSnapshot.driveLinksByGroup,
                        pendingDirtyGroups = filteredDirtyGroups + cursorDivergedGroups,
                        currentSignaturesByGroup = preCurrentSigs,
                        lastSyncedSignaturesByGroup = lastSyncedSigsSnapshot,
                        driveLinkerConnected = FolderSyncManager.isDriveLinkerConnected(appContext),
                        appearanceChanged = syncAppearanceSig != lastSyncedAppearanceSig
                    )
                } else {
                    null
                }
                val skippedUpToDateGroups = smartPlan?.skippedUpToDateGroups.orEmpty()
                val effectiveTargetGroups: Set<String> = when {
                    smartPlan != null -> smartPlan.groupsToSync.toSet()
                    else -> filteredDirtyGroups
                }
                if (smartPlan != null && effectiveTargetGroups.isEmpty() && !doIndexOnly && syncAppearanceSig == lastSyncedAppearanceSig) {
                    _lastSyncSummary.value = SyncRunSummary(
                        syncedGroups = emptyList(),
                        skippedUpToDateGroups = skippedUpToDateGroups,
                        disabledGroups = smartPlan.disabledGroups,
                        isFullSmartSync = true,
                        reason = "All ${skippedUpToDateGroups.size} enabled group(s) already up-to-date"
                    )
                    logDiagnostic(
                        category = "DRIVE",
                        detail = "Smart Sync Everything: skipped ${skippedUpToDateGroups.size} already up-to-date group(s) (${skippedUpToDateGroups.joinToString()})"
                    )
                    return@withLock true
                }

                // Only reconcile media/documents when actually needed (skip empty scans to keep syncs fast!)
                val hasPendingDocsForTargets = _pendingDocuments.value.isNotEmpty()
                val hasUnattachedMediaForTargets = pendingUnattachedMediaMessagesById.isNotEmpty() ||
                    pendingMediaHintByMsgId.isNotEmpty()
                val snapshot = if (effectiveTargetGroups.isNotEmpty() && (doFullSync || hasPendingDocsForTargets || hasUnattachedMediaForTargets)) {
                    writeMutex.withLock {
                        if (hasPendingDocsForTargets) {
                            runCatching { reconcilePendingDocumentsLocked(targetGroupsFilter = effectiveTargetGroups) }
                        }
                        if ((doFullSync || hasUnattachedMediaForTargets) &&
                            com.veltz_org.wadrivesync.util.PermissionHelper.isStorageAccessGranted(appContext)
                        ) {
                            runCatching {
                                reconcileRecentMediaLocked(
                                    includeAllUnlinkedMessages = false,
                                    targetGroupsFilter = effectiveTargetGroups
                                )
                            }
                        }
                        if (doFullSync) {
                            _syncProgress.update { current ->
                                current.copy(
                                    stepLabel = "Preparing ${effectiveTargetGroups.size} group(s)...",
                                    overallFractionOverride = 0.12f
                                )
                            }
                            val allGroups = _trackedGroups.value
                            val ok = runCatching {
                                htmlWriter.writeGroupsAndIndexHtml(
                                    groupNames = effectiveTargetGroups,
                                    trackedGroups = allGroups,
                                    messagesByGroup = _messagesByGroup.value,
                                    displayNamesByGroup = currentDisplayNamesMap(allGroups),
                                    folderNamesByGroup = currentFolderNamesMap(allGroups),
                                    driveLinksByGroup = currentDriveLinksMap(allGroups),
                                    skipUncachedThumbnails = !isManualUserTrigger && isBatterySaverDeferring(),
                                    pinnedMessagesByGroup = currentPinnedMessagesMap(allGroups),
                                    avatarDataUrisByGroup = currentAvatarDataUrisMap(allGroups)
                                )
                            }.getOrDefault(false)
                            _lastHtmlSyncSucceeded.value = ok
                            if (ok) {
                                lastLocalHtmlAppearanceSig = currentAppearanceSignature()
                                _htmlSyncVersion.value = _htmlSyncVersion.value + 1
                            }
                        }
                        buildSyncSnapshotLocked()
                    }
                } else {
                    preSnapshot
                }
                val groups = snapshot.trackedGroups.filter { isGroupSyncEnabled(it) }
                val disabledGroups = snapshot.trackedGroups.filterNot { isGroupSyncEnabled(it) }
                if (groups.isEmpty() && snapshot.trackedGroups.isNotEmpty()) {
                    _lastSyncSummary.value = SyncRunSummary(
                        disabledGroups = disabledGroups,
                        isFullSmartSync = doFullSync,
                        reason = "All tracked groups are set to Don't Sync"
                    )
                    logDiagnostic(
                        category = "DRIVE",
                        detail = "Drive sync skipped after snapshot: all tracked groups are set to Don't Sync"
                    )
                    return@withLock true
                }
                val currentSigs = buildCurrentGroupSignatures(snapshot, syncAppearanceSig)
                val dirtyGroupFilter: Set<String>? = effectiveTargetGroups
                if (doFullSync) {
                    _syncingGroups.value = effectiveTargetGroups
                    _syncProgress.update { current ->
                        current.copy(
                            stepLabel = if (effectiveTargetGroups.isEmpty()) "Updating archive index..." else "Syncing ${effectiveTargetGroups.size} changed group(s)...",
                            totalSteps = (effectiveTargetGroups.size + 1).coerceAtLeast(1),
                            overallFractionOverride = null
                        )
                    }
                }
                if (smartPlan != null && skippedUpToDateGroups.isNotEmpty()) {
                    logDiagnostic(
                        category = "DRIVE",
                        detail = "Smart Sync Everything plan: syncing ${effectiveTargetGroups.size} changed (${effectiveTargetGroups.joinToString().ifBlank { "index only" }}), skipping ${skippedUpToDateGroups.size} up-to-date (${skippedUpToDateGroups.joinToString()})"
                    )
                }
                val syncResult = FolderSyncManager.syncToFolderDetailed(
                    context = appContext,
                    htmlWriter = htmlWriter,
                    trackedGroups = groups,
                    messagesByGroup = snapshot.messagesByGroup,
                    displayNamesByGroup = snapshot.displayNamesByGroup,
                    folderNamesByGroup = snapshot.folderNamesByGroup,
                    driveLinksByGroup = snapshot.driveLinksByGroup,
                    dirtyGroupsOnly = dirtyGroupFilter,
                    htmlMigrationOnlyGroups = if (doFullSync) emptySet() else htmlMigrationSnapshot,
                    webAppUrl = _webAppUrl.value,
                    shouldContinue = { isManualUserTrigger || !isBatterySaverDeferring() },
                    isManualForce = isManualUserTrigger,
                    skipLocalHtmlRewrite = true,
                    onProgress = { stepLabel, currentGroup, completedSteps, totalSteps ->
                        _syncProgress.update { current ->
                            current.withOverallStep(
                                stepLabel = stepLabel,
                                currentGroupName = currentGroup,
                                completedSteps = completedSteps,
                                totalSteps = totalSteps,
                                overallFractionOverride = null
                            )
                        }
                    },
                    onGroupProgress = { groupKey, displayName, stepLabel, fraction, completedItems, totalItems ->
                        _syncProgress.update { current ->
                            current.withGroupProgress(
                                groupKey = groupKey,
                                displayName = displayName,
                                stepLabel = stepLabel,
                                fraction = fraction,
                                completedItems = completedItems,
                                totalItems = totalItems
                            )
                        }
                    },
                    onOverallFraction = { stepLabel, currentGroup, completedSteps, totalSteps, overallFraction ->
                        _syncProgress.update { current ->
                            current.withOverallStep(
                                stepLabel = stepLabel,
                                currentGroupName = currentGroup,
                                completedSteps = completedSteps,
                                totalSteps = totalSteps,
                                overallFractionOverride = overallFraction
                            )
                        }
                    },
                    pinnedMessagesByGroup = snapshot.pinnedMessagesByGroup,
                    avatarDataUrisByGroup = snapshot.avatarDataUrisByGroup,
                    incognitoByGroup = snapshot.incognitoByGroup,
                    filtersByGroup = snapshot.filtersByGroup,
                    accentHexByGroup = snapshot.accentHexByGroup
                )
                lastSyncThermalPaused = syncResult.thermalPaused
                armHardSyncCooldown()
                if (!syncResult.success) {
                    if (!isManualUserTrigger && syncResult.abortReason == SyncAbortReason.NONE) {
                        val nextFailures = (consecutiveAutoSyncFailures + 1).coerceAtMost(10)
                        consecutiveAutoSyncFailures = nextFailures
                        autoSyncBackoffUntilMs = System.currentTimeMillis() + computeAutoSyncBackoffMs(nextFailures)
                    }
                    if (syncResult.syncedGroupNames.isNotEmpty()) {
                        recordSyncedGroupSignatures(syncResult.syncedGroupNames, currentSigs)
                        recordConfirmedChatSyncCursors(
                            syncedGroups = syncResult.syncedGroupNames,
                            messagesByGroup = snapshot.messagesByGroup,
                            folderNamesByGroup = snapshot.folderNamesByGroup,
                            confirmedFileIdsByDrivePath = syncResult.discoveredFileIdsByDrivePath
                        )
                    }
                    val remaining = (effectiveTargetGroups - syncResult.syncedGroupNames)
                    val remainingHtmlMigration = htmlMigrationSnapshot - syncResult.syncedGroupNames
                    if (doFullSync && syncResult.syncedGroupNames.isNotEmpty() && remaining.isNotEmpty()) {
                        restorePendingSyncFlags(
                            fullSync = false,
                            dirtyGroups = remaining,
                            htmlMigrationGroups = emptySet(),
                            indexOnly = true,
                            queuedCount = remaining.size
                        )
                    } else {
                        restorePendingSyncFlags(
                            fullSync = doFullSync && remaining.isEmpty(),
                            dirtyGroups = remaining,
                            htmlMigrationGroups = remainingHtmlMigration,
                            indexOnly = doIndexOnly,
                            queuedCount = maxOf(prevQueuedCount, remaining.size + remainingHtmlMigration.size)
                        )
                    }
                    val reasonStr = when (syncResult.abortReason) {
                        SyncAbortReason.UNPLUGGED -> "Drive sync aborted cleanly on unplug (remaining=${remaining.size + remainingHtmlMigration.size})"
                        SyncAbortReason.OVERHEAT -> "Drive sync paused by thermal protection (remaining=${remaining.size + remainingHtmlMigration.size})"
                        SyncAbortReason.NONE -> syncResult.errorMessage ?: "Drive sync failed"
                    }
                    _lastSyncSummary.value = SyncRunSummary(
                        syncedGroups = syncResult.syncedGroupNames.toList(),
                        skippedUpToDateGroups = skippedUpToDateGroups,
                        disabledGroups = disabledGroups,
                        failedGroups = remaining.toList(),
                        isFullSmartSync = doFullSync,
                        reason = reasonStr
                    )
                    logDiagnostic(
                        category = if (syncResult.abortReason != SyncAbortReason.NONE) "BATTERY" else "DRIVE",
                        detail = reasonStr
                    )
                } else {
                    consecutiveAutoSyncFailures = 0
                    autoSyncBackoffUntilMs = 0L
                    if (!isManualUserTrigger) {
                        lastAutoSyncCompletedAtMs = System.currentTimeMillis()
                    }
                    if (syncResult.syncedGroupNames.isNotEmpty()) {
                        recordSyncedGroupSignatures(syncResult.syncedGroupNames, currentSigs)
                        recordConfirmedChatSyncCursors(
                            syncedGroups = syncResult.syncedGroupNames,
                            messagesByGroup = snapshot.messagesByGroup,
                            folderNamesByGroup = snapshot.folderNamesByGroup,
                            confirmedFileIdsByDrivePath = syncResult.discoveredFileIdsByDrivePath
                        )
                    }
                    if (syncResult.discoveredFileIdsByDrivePath.isNotEmpty()) {
                        applyDiscoveredDriveFileIdsAndUpdateLocalHtml(syncResult.discoveredFileIdsByDrivePath)
                    }
                    val linkerUrl = _webAppUrl.value.trim()
                    val nonIncognitoSyncedGroups = syncResult.syncedGroupNames.filterNot { getConfigForGroup(it).isIncognito }
                    if (linkerUrl.isNotBlank() && nonIncognitoSyncedGroups.isNotEmpty()) {
                        recordAppsScriptRuntimeSynced()
                        scope.launch(Dispatchers.IO) {
                            runCatching {
                                DriveLinkerScript.triggerPostSyncLinkerIfConfigured(
                                    linkerUrl,
                                    nonIncognitoSyncedGroups
                                )
                            }
                        }
                    }
                    val coveredAllTracked = doFullSync ||
                        groups.isEmpty() ||
                        (syncResult.syncedGroupNames.size + skippedUpToDateGroups.size) >= groups.size
                    if (coveredAllTracked) {
                        lastSyncedAppearanceSig = syncAppearanceSig
                        pendingAppearanceOnlySync = false
                        prefs.edit().putString(KEY_LAST_SYNCED_APPEARANCE_SIG, syncAppearanceSig).apply()
                    }
                    val syncedLabel = when {
                        syncResult.syncedGroupNames.size == 1 -> getConfigForGroup(syncResult.syncedGroupNames.first()).displayName
                        syncResult.syncedGroupNames.size > 1 -> "${syncResult.syncedGroupNames.size} groups"
                        singleDirtyGroup != null -> getConfigForGroup(singleDirtyGroup).displayName
                        doFullSync && skippedUpToDateGroups.isNotEmpty() -> "Up to date"
                        doFullSync -> "All groups"
                        else -> null
                    }
                    recordLastSyncedGroup(syncedLabel)
                    _lastSyncSummary.value = SyncRunSummary(
                        syncedGroups = syncResult.syncedGroupNames.toList(),
                        skippedUpToDateGroups = skippedUpToDateGroups,
                        disabledGroups = disabledGroups,
                        failedGroups = emptyList(),
                        isFullSmartSync = doFullSync,
                        reason = if (skippedUpToDateGroups.isNotEmpty()) {
                            "Synced ${syncResult.syncedGroupNames.size}, skipped ${skippedUpToDateGroups.size} up-to-date"
                        } else {
                            "Synced ${syncResult.syncedGroupNames.size} group(s)"
                        }
                    )
                    logDiagnostic(
                        category = "DRIVE",
                        detail = "Sync complete (synced=${syncResult.syncedGroupNames.size}, skippedUpToDate=${skippedUpToDateGroups.size}, unlinkedPending=${syncResult.hasPendingUnlinkedMedia})"
                    )
                    // Never spin background post-sync backfill timers after a completed sync.
                    unlinkedBackfillAttempts = 0
                    unlinkedBackfillJob?.cancel()
                }
                _lastFolderSyncTime.value = FolderSyncManager.getLastSyncTime(appContext)
                _driveLinkerConnected.value = FolderSyncManager.isDriveLinkerConnected(appContext)
                syncResult.success
            } catch (t: Throwable) {
                restorePendingSyncFlags(doFullSync, filteredDirtyGroups, htmlMigrationSnapshot, doIndexOnly, prevQueuedCount)
                logDiagnostic(
                    category = "DRIVE",
                    detail = "Drive sync exception: ${t.message ?: t::class.java.simpleName}"
                )
                false
            } finally {
                _isSyncingFolder.value = false
                _syncingGroups.value = emptySet()
                _syncProgress.value = SyncProgressState()
            }
        }
    }

    private suspend fun applyDiscoveredDriveFileIdsAndUpdateLocalHtml(
        fileIdsByDrivePath: Map<String, String>
    ) {
        if (fileIdsByDrivePath.isEmpty()) return
        val normalizedIdMap = HashMap<String, String>(fileIdsByDrivePath.size)
        for ((k, v) in fileIdsByDrivePath) {
            if (k.isNotBlank() && v.isNotBlank()) {
                normalizedIdMap[k.trim().replace('\\', '/').trimStart('/')] = v.trim()
            }
        }
        if (normalizedIdMap.isEmpty()) return

        var updatedSnapshot: Triple<List<String>, Map<String, List<CapturedMessage>>, Set<String>>? = null
        writeMutex.withLock {
            ensureInitialStateLoadedLocked()
            val groups = _trackedGroups.value
            val currentMap = _messagesByGroup.value.toMutableMap()
            val touchedGroups = linkedSetOf<String>()
            for (groupName in groups) {
                val safeFolder = getConfigForGroup(groupName).folderName
                val msgs = currentMap[groupName].orEmpty()
                if (msgs.isEmpty()) continue
                var groupChanged = false
                val newMsgs = msgs.map { msg ->
                    if (msg.attachments.isEmpty()) return@map msg
                    var msgChanged = false
                    val newAtts = msg.attachments.map { att ->
                        val cleanRel = att.relativePath.replace('\\', '/').trimStart('/')
                        val drivePath = "$safeFolder/$cleanRel"
                        val foundId = normalizedIdMap[drivePath]
                            ?: normalizedIdMap.entries.firstOrNull { it.key.equals(drivePath, ignoreCase = true) }?.value
                        if (!foundId.isNullOrBlank() && att.driveFileId != foundId) {
                            msgChanged = true
                            att.copy(driveFileId = foundId)
                        } else {
                            att
                        }
                    }
                    if (msgChanged) {
                        groupChanged = true
                        msg.copy(attachments = newAtts)
                    } else {
                        msg
                    }
                }
                if (groupChanged) {
                    currentMap[groupName] = newMsgs
                    touchedGroups.add(groupName)
                }
            }
            if (touchedGroups.isNotEmpty()) {
                _messagesByGroup.value = currentMap
                runCatching {
                    persistStateToFile(groups, currentMap, currentConfigsList(groups))
                }
                updatedSnapshot = Triple(groups, currentMap, touchedGroups)
            }
        }
        updatedSnapshot?.let { (groups, updatedMap, touchedGroups) ->
            val displayNames = currentDisplayNamesMap(groups)
            val folderNames = currentFolderNamesMap(groups)
            val driveLinks = currentDriveLinksMap(groups)
            val avatars = currentAvatarDataUrisMap(groups)
            for (g in touchedGroups) {
                runCatching {
                    htmlWriter.writeGroupAndIndexHtml(
                        groupName = g,
                        trackedGroups = groups,
                        messagesByGroup = updatedMap,
                        displayNamesByGroup = displayNames,
                        folderNamesByGroup = folderNames,
                        driveLinksByGroup = driveLinks,
                        pinnedMessage = getConfigForGroup(g).pinnedMessage,
                        avatarDataUrisByGroup = avatars
                    )
                }
            }
            val syncAppearanceSig = currentDriveAppearanceSignature()
            val refreshedSigs = buildCurrentGroupSignatures(
                snapshot = SyncSnapshot(
                    trackedGroups = groups,
                    messagesByGroup = updatedMap,
                    displayNamesByGroup = displayNames,
                    folderNamesByGroup = folderNames,
                    driveLinksByGroup = driveLinks,
                    pinnedMessagesByGroup = currentPinnedMessagesMap(groups),
                    avatarDataUrisByGroup = avatars,
                    incognitoByGroup = currentIncognitoMap(groups),
                    filtersByGroup = currentFiltersMap(groups),
                    accentHexByGroup = currentAccentHexMap(groups)
                ),
                appearanceDriveSig = syncAppearanceSig
            )
            recordSyncedGroupSignatures(touchedGroups, refreshedSigs)
            _htmlSyncVersion.value = _htmlSyncVersion.value + 1
        }
    }

    fun recordExtractedMessages(
        candidates: List<ExtractedMessageCandidate>,
        pictureBitmap: Bitmap? = null,
        sourceLabel: String = "Notif"
    ) {
        if (candidates.isEmpty()) return
        refreshCurrentDateIfNeeded(triggerLocalHtmlRefresh = false)
        ensureMediaObserverStarted()
        scope.launch {
            val delayedScanTargets = mutableListOf<String>()
            val albumFollowUpGroups = linkedSetOf<String>()
            try {
                writeMutex.withLock {
                    ensureInitialStateLoadedLocked()
                    val currentGroups = getLatestTrackedGroups()
                    val currentMap = _messagesByGroup.value.toMutableMap()
                    val touchedGroups = linkedSetOf<String>()
                    var latestAdded: CapturedMessage? = null
                    val allAccepted = mutableListOf<CapturedMessage>()
                    var totalNewCount = 0

                    val isThermallyThrottled = MediaSyncHelper.isThermalThrottled(appContext)
                    val deferHeavyWorkForBattery = isThermallyThrottled || (
                        !appInForeground &&
                            isBatterySaverDeferring() &&
                            candidates.none { c ->
                                val cfg = getConfigForGroup(c.groupName)
                                cfg.syncEnabled && cfg.alwaysAutoSyncImmediate
                            }
                        )

                    val trackedIndex = getTrackedGroupIndex()
                    val candidatesByGroup = candidates.groupBy { it.groupName }
                    for ((rawGroupName, groupCandidates) in candidatesByGroup) {
                        val canonicalGroup = trackedIndex.match(rawGroupName)
                            ?: NotificationParser.matchTrackedGroup(rawGroupName, currentGroups)
                        if (canonicalGroup == null) {
                            if (!NotificationParser.isInvalidChatTitle(rawGroupName)) {
                                recordDiagnosticEvent(
                                    source = sourceLabel,
                                    rawTitle = rawGroupName,
                                    reason = "Skipped (title=\"$rawGroupName\" not in tracked_groups)",
                                    deduplicateTopRepeated = true
                                )
                            }
                            continue
                        }
                        val groupTombstones = snapshotTombstonesForGroup(canonicalGroup)
                        recordActiveChatContext(
                            groupName = canonicalGroup,
                            sourcePackage = groupCandidates.firstOrNull()?.sourcePackage ?: "com.whatsapp",
                            fromSelfReplyOrAccessibility = groupCandidates.any { it.isFromSelf } || sourceLabel == "Access",
                            timestampMs = groupCandidates.maxOfOrNull { it.timestamp } ?: System.currentTimeMillis()
                        )

                        val normalizedCandidates = groupCandidates.mapNotNull { cand ->
                            // Strict cross-group leakage guard: verify exact conversation identity & JID key
                            val convKey = cand.conversationKey?.takeIf { it.isNotBlank() }
                            val existingBoundGroup = convKey?.let { verifiedGroupByConversationKey[it] }
                            if (!isStrictlyVerifiedCandidateGroup(
                                    canonicalGroup = canonicalGroup,
                                    candidate = cand,
                                    trackedGroups = currentGroups,
                                    existingBoundGroupForConvKey = existingBoundGroup
                                )
                            ) {
                                return@mapNotNull null
                            }
                            if (convKey != null) {
                                if (verifiedGroupByConversationKey.size >= 500 &&
                                    !verifiedGroupByConversationKey.containsKey(convKey)
                                ) {
                                    val evictKey = verifiedGroupByConversationKey.keys().takeIf { it.hasMoreElements() }?.nextElement()
                                    if (evictKey != null) verifiedGroupByConversationKey.remove(evictKey)
                                }
                                verifiedGroupByConversationKey[convKey] = canonicalGroup
                            }
                            val cleanGroup = if (cand.groupName == canonicalGroup) cand.groupName else canonicalGroup
                            val cleanSender = if (cand.isFromSelf) {
                                cand.senderName
                            } else {
                                resolvePrivacySafeSenderName(cand.senderName, canonicalGroup).ifBlank { canonicalGroup }
                            }
                            val isBogusContactQuote = NotificationParser.isBogusContactActionQuote(cand.replyToSender, cand.replyToText)
                            val cleanReplySender = if (isBogusContactQuote) {
                                null
                            } else {
                                cand.replyToSender?.let { rawReply ->
                                    if (rawReply.equals("You", ignoreCase = true) ||
                                        rawReply == "אני" ||
                                        rawReply == "את/ה" ||
                                        rawReply == "אתה" ||
                                        rawReply == "את"
                                    ) {
                                        "You"
                                    } else {
                                        resolvePrivacySafeSenderName(rawReply, canonicalGroup).ifBlank { rawReply }
                                    }
                                }
                            }
                            val cleanReplyText = if (isBogusContactQuote) {
                                null
                            } else {
                                cand.replyToText?.let { rawQuote ->
                                    NotificationParser.stripPhoneLeaksFromQuoteText(rawQuote).takeIf { it.isNotBlank() }
                                }
                            }
                            val enrichedText = if (!deferHeavyWorkForBattery &&
                                !cand.isDeleted &&
                                NotificationParser.isContactCardText(cand.messageText)
                            ) {
                                com.veltz_org.wadrivesync.util.ContactsLookupHelper.enrichContactCardText(
                                    appContext,
                                    cand.messageText
                                )
                            } else {
                                cand.messageText
                            }
                            val resolved = if (cleanGroup == cand.groupName &&
                                cleanSender == cand.senderName &&
                                cleanReplySender == cand.replyToSender &&
                                cleanReplyText == cand.replyToText &&
                                enrichedText == cand.messageText
                            ) {
                                cand
                            } else {
                                cand.copy(
                                    groupName = cleanGroup,
                                    senderName = cleanSender,
                                    replyToSender = cleanReplySender,
                                    replyToText = cleanReplyText,
                                    messageText = enrichedText
                                )
                            }
                            // Permanently deleted or moved-out messages must NEVER be re-imported by scanners.
                            if (groupTombstones.isNotEmpty() &&
                                isCandidateBlockedByTombstones(canonicalGroup, resolved, groupTombstones)
                            ) {
                                return@mapNotNull null
                            }
                            val hasMediaInput = !resolved.mediaUri.isNullOrBlank() ||
                                !resolved.mediaMimeType.isNullOrBlank() ||
                                resolved.hasPictureExtra
                            if (resolved.isDeleted ||
                                resolved.isReactionOnly ||
                                NotificationParser.hasMeaningfulContent(
                                    messageText = resolved.messageText,
                                    hasMediaPayload = hasMediaInput,
                                    isDeleted = resolved.isDeleted
                                )
                            ) {
                                resolved
                            } else {
                                null
                            }
                        }
                        if (normalizedCandidates.isEmpty()) continue
                        val existingForGroup = currentMap[canonicalGroup].orEmpty()
                        val mergeResult = MessageDeduplicator.mergeCandidatesWithExisting(
                            candidates = normalizedCandidates,
                            existingMessages = existingForGroup
                        )
                        var workingExisting = mergeResult.mergedExisting
                        val accepted = mergeResult.newlyInserted
                        var existingChanged = mergeResult.changedExistingCount > 0
                        val cfg = getConfigForGroup(canonicalGroup)
                        val groupDir = htmlWriter.ensureGroupMediaDirectories(canonicalGroup, cfg.folderName)

                        workingExisting = workingExisting.map { existingMsg ->
                            if (existingMsg.isDeleted) {
                                pendingMediaHintByMsgId.remove(existingMsg.id)
                                expectedMediaCountByMsgId.remove(existingMsg.id)
                                return@map existingMsg
                            }
                            val matchedCands = mergeResult.matchedCandidatesByMsgId[existingMsg.id].orEmpty()
                            if (matchedCands.isEmpty()) return@map existingMsg

                            var nextMsg = existingMsg
                            val isLocationMsg = NotificationParser.isLocationSignalText(nextMsg.messageText) &&
                                !NotificationParser.isGenericMediaPlaceholderOnly(nextMsg.messageText)
                            val extractedAll = mutableListOf<MediaAttachment>()
                            for (cand in matchedCands) {
                                val candIsLoc = NotificationParser.isLocationSignalText(cand.messageText) &&
                                    !NotificationParser.isGenericMediaPlaceholderOnly(cand.messageText)
                                if (isLocationMsg || candIsLoc) continue
                                val candHint = inferHintCategoryFromCandidate(cand)
                                if (candHint != null &&
                                    nextMsg.attachments.none { !MediaSyncHelper.isTemporaryPreviewFileName(it.fileName) }
                                ) {
                                    pendingMediaHintByMsgId[nextMsg.id] = candHint
                                }
                                if (!cand.mediaUri.isNullOrBlank() || cand.hasPictureExtra) {
                                    val saved = runCatching {
                                        mediaSyncHelper.extractNotificationMedia(
                                            candidate = cand,
                                            messageId = nextMsg.id,
                                            groupDir = groupDir,
                                            pictureBitmap = if (cand.hasPictureExtra) pictureBitmap else null,
                                            skipThumbnailEncoding = deferHeavyWorkForBattery
                                        )
                                    }.getOrDefault(emptyList())
                                    extractedAll.addAll(saved)
                                }
                            }
                            val freshImageCands = matchedCands.filter {
                                !it.isFromRefiredOrSummaryNotification && inferHintCategoryFromCandidate(it) == MediaCategory.IMAGES
                            }
                            val imageCandCount = freshImageCands.size
                            val candExpectedAlbum = matchedCands.maxOfOrNull { it.expectedAlbumCount } ?: 1
                            val textExpected = MediaSyncHelper.extractExpectedAlbumCountFromText(nextMsg.messageText)
                            if (imageCandCount > 0 || candExpectedAlbum >= 2 || textExpected >= 2) {
                                val prevExpected = expectedMediaCountByMsgId[nextMsg.id] ?: 0
                                val distinctFreshUris = freshImageCands.mapNotNull { it.mediaUri?.takeIf(String::isNotBlank) }.distinct().size
                                val incrementalExpected = if (prevExpected > 0 && freshImageCands.isNotEmpty()) {
                                    prevExpected + maxOf(distinctFreshUris, if (freshImageCands.any { it.hasPictureExtra }) 1 else 0)
                                } else {
                                    imageCandCount
                                }
                                val combinedExpected = maxOf(prevExpected, incrementalExpected, textExpected, candExpectedAlbum).coerceAtMost(100)
                                if (combinedExpected > 1) {
                                    expectedMediaCountByMsgId[nextMsg.id] = combinedExpected
                                }
                                pendingMediaHintByMsgId.putIfAbsent(nextMsg.id, MediaCategory.IMAGES)
                            }
                            if (extractedAll.isNotEmpty()) {
                                val mergedAtts = sortAttachmentsChronologically(
                                    (nextMsg.attachments + extractedAll).distinctBy { it.relativePath }
                                )
                                if (mergedAtts != nextMsg.attachments) {
                                    nextMsg = nextMsg.copy(attachments = mergedAtts)
                                    existingChanged = true
                                }
                            }
                            val permCount = nextMsg.attachments.count { !MediaSyncHelper.isTemporaryPreviewFileName(it.fileName) }
                            val expectedCount = maxOf(
                                expectedMediaCountByMsgId[nextMsg.id] ?: 1,
                                MediaSyncHelper.extractExpectedAlbumCountFromText(nextMsg.messageText),
                                candExpectedAlbum
                            )
                            val needsDocScan = permCount == 0 && MediaSyncHelper.extractDocumentFilenameHint(nextMsg.messageText) != null
                            val needsImageScan = !isLocationMsg && (
                                pendingMediaHintByMsgId[nextMsg.id] == MediaCategory.IMAGES ||
                                    imageCandCount > 0 ||
                                    expectedCount >= 2
                                ) && (permCount == 0 || permCount < expectedCount || imageCandCount > 0)
                            if (needsDocScan || needsImageScan) {
                                delayedScanTargets.add(nextMsg.id)
                            }
                            if (needsImageScan) {
                                albumFollowUpGroups.add(canonicalGroup)
                            }
                            nextMsg
                        }
                        if (existingChanged && accepted.isEmpty()) {
                            val deduped = MessageDeduplicator.deduplicateStoredMessages(workingExisting)
                            val rec = MessageAnomalyReconciler.reconcileGroupMessages(deduped)
                            if (rec.totalRepairs > 0) {
                                logDiagnostic(
                                    category = "ANOMALY",
                                    detail = "Auto-reconciled ${rec.totalRepairs} anomaly(s) (ghosts=${rec.removedReplyGhosts}, ts=${rec.repairedTimestamps}, mentions=${rec.repairedMentions})",
                                    target = canonicalGroup
                                )
                            }
                            currentMap[canonicalGroup] = rec.messages
                            touchedGroups.add(canonicalGroup)
                        } else if (existingChanged) {
                            touchedGroups.add(canonicalGroup)
                        }
                        if (accepted.isNotEmpty()) {
                            totalNewCount += accepted.size
                            val enriched = accepted.map { msg ->
                                if (msg.isDeleted) {
                                    return@map msg
                                }
                                val matchedCands = mergeResult.matchedCandidatesByMsgId[msg.id].orEmpty().ifEmpty {
                                    listOfNotNull(
                                        normalizedCandidates.firstOrNull { cand ->
                                            MessageDeduplicator.createMessageId(
                                                groupName = cand.groupName,
                                                senderName = cand.senderName,
                                                messageText = cand.messageText,
                                                timestamp = cand.timestamp
                                            ) == msg.id
                                        }
                                    )
                                }
                                val msgIsLocation = NotificationParser.isLocationSignalText(msg.messageText) &&
                                    !NotificationParser.isGenericMediaPlaceholderOnly(msg.messageText)
                                val extractedAll = mutableListOf<MediaAttachment>()
                                if (!msgIsLocation) {
                                    for (cand in matchedCands) {
                                        val candIsLoc = NotificationParser.isLocationSignalText(cand.messageText) &&
                                            !NotificationParser.isGenericMediaPlaceholderOnly(cand.messageText)
                                        if (candIsLoc) continue
                                        val saved = runCatching {
                                            mediaSyncHelper.extractNotificationMedia(
                                                candidate = cand,
                                                messageId = msg.id,
                                                groupDir = groupDir,
                                                pictureBitmap = if (cand.hasPictureExtra) pictureBitmap else null,
                                                skipThumbnailEncoding = deferHeavyWorkForBattery
                                            )
                                        }.getOrDefault(emptyList())
                                        extractedAll.addAll(saved)
                                    }
                                }
                                val hintedCategory = if (msgIsLocation) {
                                    null
                                } else {
                                    matchedCands.firstNotNullOfOrNull(::inferHintCategoryFromCandidate)
                                        ?: mediaSyncHelper.inferHintCategory(msg.messageText)
                                }
                                val imageCandCount = matchedCands.count { inferHintCategoryFromCandidate(it) == MediaCategory.IMAGES }
                                val expectedFromText = MediaSyncHelper.extractExpectedAlbumCountFromText(msg.messageText)
                                val expectedFromCands = matchedCands.maxOfOrNull { it.expectedAlbumCount } ?: 1
                                val totalExpected = maxOf(imageCandCount, expectedFromText, expectedFromCands, 1)
                                if (totalExpected > 1) {
                                    expectedMediaCountByMsgId[msg.id] = totalExpected
                                }
                                val withExtracted = if (extractedAll.isNotEmpty()) {
                                    msg.copy(attachments = (msg.attachments + extractedAll).distinctBy { it.relativePath })
                                } else {
                                    msg
                                }
                                val permCount = withExtracted.attachments.count { !MediaSyncHelper.isTemporaryPreviewFileName(it.fileName) }
                                if (hintedCategory != null && (permCount < totalExpected || hintedCategory == MediaCategory.IMAGES)) {
                                    pendingMediaHintByMsgId[msg.id] = hintedCategory
                                }
                                withExtracted
                            }

                            // Strictly scan local storage ONLY for confirmed document messages (exact filename)
                            // and confirmed WhatsApp image/album messages (strict incoming vs Sent/ isolation).
                            val messagesForMediaScan = enriched.filter { msg ->
                                if (msg.isDeleted) return@filter false
                                val hasDocHint = MediaSyncHelper.extractDocumentFilenameHint(msg.messageText) != null
                                if (hasDocHint) {
                                    return@filter msg.attachments.none { !MediaSyncHelper.isTemporaryPreviewFileName(it.fileName) }
                                }
                                val isLoc = NotificationParser.isLocationSignalText(msg.messageText) &&
                                    !NotificationParser.isGenericMediaPlaceholderOnly(msg.messageText)
                                if (isLoc) return@filter false
                                val permCount = msg.attachments.count { !MediaSyncHelper.isTemporaryPreviewFileName(it.fileName) }
                                val desiredCount = maxOf(
                                    expectedMediaCountByMsgId[msg.id] ?: 1,
                                    MediaSyncHelper.extractExpectedAlbumCountFromText(msg.messageText),
                                    1
                                )
                                val resolvedHint = pendingMediaHintByMsgId[msg.id]
                                    ?: mediaSyncHelper.inferHintCategory(msg.messageText)
                                val isConfirmedMedia = (resolvedHint != null && resolvedHint != MediaCategory.DOCUMENTS) ||
                                    desiredCount >= 2 ||
                                    msg.attachments.any { it.category == MediaCategory.IMAGES }
                                isConfirmedMedia && (permCount < desiredCount || resolvedHint == MediaCategory.IMAGES || msg.attachments.any { it.category == MediaCategory.IMAGES })
                            }
                            val localMatches = if (messagesForMediaScan.isNotEmpty()) {
                                val scanHints = messagesForMediaScan.associate { msg ->
                                    val cat = if (MediaSyncHelper.extractDocumentFilenameHint(msg.messageText) != null) {
                                        MediaCategory.DOCUMENTS
                                    } else {
                                        pendingMediaHintByMsgId[msg.id]
                                            ?: mediaSyncHelper.inferHintCategory(msg.messageText)
                                            ?: MediaCategory.IMAGES
                                    }
                                    msg.id to cat
                                }
                                val scanExpected = messagesForMediaScan.mapNotNull { msg ->
                                    val cnt = maxOf(
                                        expectedMediaCountByMsgId[msg.id] ?: 1,
                                        MediaSyncHelper.extractExpectedAlbumCountFromText(msg.messageText),
                                        1
                                    )
                                    if (cnt > 1) msg.id to cnt else null
                                }.toMap()
                                val allGroupsContext = currentMap.values.flatten() + messagesForMediaScan
                                runCatching {
                                    mediaSyncHelper.scanLocalWhatsAppMediaForMessages(
                                        messages = messagesForMediaScan,
                                        groupRootDirResolver = {
                                            val c = getConfigForGroup(it)
                                            htmlWriter.getGroupDirectory(it, c.folderName)
                                        },
                                        claimedSourceFiles = claimedMediaFiles,
                                        hintedCategoryOverrides = scanHints,
                                        expectedMediaCounts = scanExpected,
                                        allRecentMessagesContext = allGroupsContext
                                    )
                                }.getOrDefault(emptyMap())
                            } else {
                                emptyMap()
                            }

                            val finalAccepted = enriched.map { msg ->
                                if (msg.isDeleted) return@map msg
                                val extra = localMatches[msg.id].orEmpty()
                                val updated = if (extra.isNotEmpty()) {
                                    msg.attachments.forEach { oldAtt ->
                                        if (MediaSyncHelper.isTemporaryPreviewFileName(oldAtt.fileName) &&
                                            extra.any { it.category == oldAtt.category && !MediaSyncHelper.isTemporaryPreviewFileName(it.fileName) }
                                        ) {
                                            runCatching { File(groupDir, oldAtt.relativePath).delete() }
                                        }
                                    }
                                    val retainedOld = msg.attachments.filterNot { oldAtt ->
                                        MediaSyncHelper.isTemporaryPreviewFileName(oldAtt.fileName) &&
                                            extra.any { it.category == oldAtt.category && !MediaSyncHelper.isTemporaryPreviewFileName(it.fileName) }
                                    }
                                    msg.copy(attachments = sortAttachmentsChronologically((retainedOld + extra).distinctBy { it.relativePath }))
                                } else {
                                    msg
                                }
                                val permCount = updated.attachments.count { !MediaSyncHelper.isTemporaryPreviewFileName(it.fileName) }
                                val desiredCount = maxOf(
                                    expectedMediaCountByMsgId[msg.id] ?: 1,
                                    MediaSyncHelper.extractExpectedAlbumCountFromText(updated.messageText),
                                    1
                                )
                                val resolvedHint = pendingMediaHintByMsgId[msg.id]
                                    ?: mediaSyncHelper.inferHintCategory(updated.messageText)
                                val isConfirmedImg = resolvedHint == MediaCategory.IMAGES ||
                                    desiredCount >= 2 ||
                                    updated.attachments.any { it.category == MediaCategory.IMAGES }
                                val isUnattachedNonDocMedia = resolvedHint != null &&
                                    resolvedHint != MediaCategory.DOCUMENTS &&
                                    permCount == 0
                                if (permCount >= desiredCount) {
                                    pendingMediaHintByMsgId.remove(msg.id)
                                }
                                if (isUnattachedNonDocMedia || (isConfirmedImg && (permCount == 0 || permCount < desiredCount || updated.attachments.count { it.category == MediaCategory.IMAGES } < 2))) {
                                    // Schedule lightweight one-shot 2.5s/5s follow-up so burst media files
                                    // finishing download in WhatsApp attach cleanly without polling.
                                    albumFollowUpGroups.add(canonicalGroup)
                                }
                                updated
                            }

                            // Park unattached confirmed media/album placeholders so they promote as soon as WhatsApp finishes saving files.
                            for (msg in finalAccepted) {
                                val resolvedHint = pendingMediaHintByMsgId[msg.id]
                                    ?: mediaSyncHelper.inferHintCategory(msg.messageText)
                                if (!msg.isDeleted &&
                                    msg.attachments.isEmpty() &&
                                    NotificationParser.isGenericMediaPlaceholderOnly(msg.messageText) &&
                                    ((resolvedHint != null && resolvedHint != MediaCategory.DOCUMENTS) ||
                                        (expectedMediaCountByMsgId[msg.id] ?: 1) >= 2)
                                ) {
                                    pendingUnattachedMediaMessagesById[msg.id] = msg
                                    pendingMediaHintByMsgId[msg.id] = resolvedHint ?: MediaCategory.IMAGES
                                    albumFollowUpGroups.add(canonicalGroup)
                                }
                            }

                            val nonEmptyAccepted = finalAccepted.filter { msg ->
                                NotificationParser.hasMeaningfulContent(
                                    messageText = msg.messageText,
                                    attachments = msg.attachments,
                                    isDeleted = msg.isDeleted
                                ) && !(msg.attachments.isEmpty() && !msg.isDeleted &&
                                    (NotificationParser.isGenericMediaPlaceholderOnly(msg.messageText) ||
                                        NotificationParser.isStandalonePhoneNumberGhost(msg.messageText)))
                            }
                            if (nonEmptyAccepted.isNotEmpty()) {
                                allAccepted.addAll(nonEmptyAccepted)

                                val merged = MessageDeduplicator.deduplicateStoredMessages(workingExisting + nonEmptyAccepted)
                                val rec = MessageAnomalyReconciler.reconcileGroupMessages(merged)
                                if (rec.totalRepairs > 0) {
                                    logDiagnostic(
                                        category = "ANOMALY",
                                        detail = "Auto-reconciled ${rec.totalRepairs} anomaly(s) (ghosts=${rec.removedReplyGhosts}, ts=${rec.repairedTimestamps}, mentions=${rec.repairedMentions})",
                                        target = canonicalGroup
                                    )
                                }
                                currentMap[canonicalGroup] = rec.messages
                                touchedGroups.add(canonicalGroup)
                                if (cfg.mentionAlertEnabled || cfg.filters.onlyMentionAlerts) {
                                    nonEmptyAccepted.filter { !it.isFromSelf && !it.isDeleted && it.mentions.isNotEmpty() }
                                        .forEach { mentionMsg ->
                                            KeepAliveForegroundService.postMentionAlertIfNeeded(
                                                context = appContext,
                                                groupDisplayName = cfg.displayName,
                                                senderName = mentionMsg.senderName,
                                                previewText = mentionMsg.messageText,
                                                mentions = mentionMsg.mentions
                                            )
                                        }
                                }
                                val groupLatest = nonEmptyAccepted.maxByOrNull { it.timestamp }
                                if (groupLatest != null &&
                                    (latestAdded == null || groupLatest.timestamp >= latestAdded!!.timestamp)
                                ) {
                                    latestAdded = groupLatest
                                }
                                val outCount = nonEmptyAccepted.count { it.isFromSelf }
                                val inCount = nonEmptyAccepted.size - outCount
                                val mediaCount = nonEmptyAccepted.count {
                                    it.attachments.isNotEmpty() || mediaSyncHelper.inferHintCategory(it.messageText) != null
                                }
                                val saveReason = buildString {
                                    append("Saved ${nonEmptyAccepted.size} msg(s) ($inCount in, $outCount out")
                                    if (mediaCount > 0) append(", $mediaCount media")
                                    append(")")
                                }
                                recordDiagnosticEvent(
                                    source = sourceLabel,
                                    rawTitle = canonicalGroup,
                                    reason = saveReason
                                )
                            } else if (existingChanged) {
                                currentMap[canonicalGroup] = MessageDeduplicator.deduplicateStoredMessages(workingExisting)
                            }
                        } else if (existingChanged || delayedScanTargets.isNotEmpty()) {
                            val upgradeIds = delayedScanTargets.toHashSet()
                            val upgradeTargets = currentMap[canonicalGroup].orEmpty().filter { msg ->
                                if (msg.isDeleted || msg.id !in upgradeIds) return@filter false
                                val hasDoc = MediaSyncHelper.extractDocumentFilenameHint(msg.messageText) != null
                                if (hasDoc) {
                                    return@filter msg.attachments.none { !MediaSyncHelper.isTemporaryPreviewFileName(it.fileName) }
                                }
                                pendingMediaHintByMsgId[msg.id] == MediaCategory.IMAGES ||
                                    mediaSyncHelper.inferHintCategory(msg.messageText) == MediaCategory.IMAGES ||
                                    (expectedMediaCountByMsgId[msg.id] ?: 1) >= 2 ||
                                    msg.attachments.any { it.category == MediaCategory.IMAGES }
                            }
                            if (upgradeTargets.isNotEmpty()) {
                                val upHints = upgradeTargets.associate { msg ->
                                    val cat = if (MediaSyncHelper.extractDocumentFilenameHint(msg.messageText) != null) {
                                        MediaCategory.DOCUMENTS
                                    } else {
                                        pendingMediaHintByMsgId[msg.id] ?: MediaCategory.IMAGES
                                    }
                                    msg.id to cat
                                }
                                val upExpected = upgradeTargets.mapNotNull { msg ->
                                    val cnt = maxOf(
                                        expectedMediaCountByMsgId[msg.id] ?: 1,
                                        MediaSyncHelper.extractExpectedAlbumCountFromText(msg.messageText),
                                        1
                                    )
                                    if (cnt > 1) msg.id to cnt else null
                                }.toMap()
                                val immediateMatches = runCatching {
                                    mediaSyncHelper.scanLocalWhatsAppMediaForMessages(
                                        messages = upgradeTargets,
                                        groupRootDirResolver = {
                                            val c = getConfigForGroup(it)
                                            htmlWriter.getGroupDirectory(it, c.folderName)
                                        },
                                        claimedSourceFiles = claimedMediaFiles,
                                        hintedCategoryOverrides = upHints,
                                        expectedMediaCounts = upExpected,
                                        allRecentMessagesContext = currentMap[canonicalGroup].orEmpty()
                                    )
                                }.getOrDefault(emptyMap())
                                if (immediateMatches.isNotEmpty()) {
                                    touchedGroups.addAll(applyMediaMatchesLocked(currentMap, immediateMatches))
                                }
                            }
                            if (existingChanged || touchedGroups.contains(canonicalGroup)) {
                                recordDiagnosticEvent(
                                    source = sourceLabel,
                                    rawTitle = canonicalGroup,
                                    reason = "Updated ${maxOf(mergeResult.changedExistingCount, 1)} msg(s)"
                                )
                            }
                        }
                    }

                    if (touchedGroups.isNotEmpty()) {
                        // Ultra-fast O(1) append to pending_events.jsonl so messages are durable immediately (~0.5ms)
                        if (allAccepted.isNotEmpty()) {
                            htmlWriter.appendPendingEvents(allAccepted)
                            pendingEventsFileKnownEmpty = false
                        }
                        // Zero-polling push update: MainScreen / GroupHistoryScreen / WebView update instantly
                        _messagesByGroup.value = currentMap
                        val overallLatest = currentMap.values.flatten().maxByOrNull { it.timestamp }
                        _lastCapturedMessage.value = overallLatest ?: latestAdded
                        syncPendingDocumentsStateLocked(currentMap)
                        val acceptedByGroup = allAccepted.groupBy { it.groupName }
                        for (grp in touchedGroups) {
                            val grpMsgs = currentMap[grp].orEmpty()
                            val grpCfg = getConfigForGroup(grp)
                            val addedForGroup = acceptedByGroup[grp].orEmpty()
                            liveUpdateBus.emit(
                                MessageUpdateEvent(
                                    groupName = grp,
                                    folderName = grpCfg.folderName,
                                    addedMessages = addedForGroup,
                                    updatedCount = if (addedForGroup.isEmpty()) 1 else 0,
                                    totalGroupMessageCount = grpMsgs.size,
                                    latestTimestampMs = grpMsgs.maxOfOrNull { it.timestamp } ?: System.currentTimeMillis()
                                )
                            )
                        }

                        val activeReader = activeHtmlReaderTarget
                        val isActiveReaderAffected = appInForeground && activeReader != null && (
                            activeReader == "__index__" ||
                                touchedGroups.any { tg ->
                                    tg.equals(activeReader, ignoreCase = true) ||
                                        getConfigForGroup(tg).folderName.equals(activeReader, ignoreCase = true)
                                }
                            )

                        if (deferHeavyWorkForBattery) {
                            // <0.01% battery path: NEVER rewrite full messages_store.json or regenerate HTML
                            // while in the background on battery. Mark pending flags & enqueue ONE coalesced
                            // WorkManager charging job; compaction + HTML run when charging or app opens.
                            hasPendingLocalPersist = true
                            isLocalIndexHtmlStale = true
                            pendingLocalHtmlGroups.addAll(touchedGroups)
                            dirtyLocalHtmlGroupsSinceRender.addAll(touchedGroups)
                        } else if (isActiveReaderAffected) {
                            // User is actively viewing the affected chat or All Groups in the in-app HTML reader:
                            // flush local HTML immediately so WebView refreshes without waiting for Drive sync.
                            hasPendingLocalPersist = true
                            isLocalIndexHtmlStale = true
                            pendingLocalHtmlGroups.addAll(touchedGroups)
                            dirtyLocalHtmlGroupsSinceRender.addAll(touchedGroups)
                            flushPendingLocalWritesLocked()
                        } else {
                            // Coalesce local JSON + HTML disk writes across rapid bursts
                            scheduleDebouncedLocalFlushLocked(touchedGroups)
                        }

                        // Cloud Drive upload remains decoupled and obeys When Charging default
                        scheduleDebouncedDestinationSync(touchedGroups)
                    }
                }
                if (albumFollowUpGroups.isNotEmpty()) {
                    scheduleOneShotImageAlbumFollowUp(albumFollowUpGroups)
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun scheduleDebouncedLocalFlushLocked(touchedGroups: Collection<String>) {
        val nowMs = System.currentTimeMillis()
        val charging = isDeviceCharging()
        val thermalThrottled = MediaSyncHelper.isThermalThrottled(appContext)
        val debounceMs = if (thermalThrottled) LOCAL_WRITE_DEBOUNCE_THERMAL_MS else effectiveLocalWriteDebounceMs(charging)
        val maxWaitMs = if (thermalThrottled) LOCAL_WRITE_MAX_WAIT_THERMAL_MS else effectiveLocalWriteMaxWaitMs(charging)
        hasPendingLocalPersist = true
        isLocalIndexHtmlStale = true
        pendingLocalHtmlGroups.addAll(touchedGroups)
        dirtyLocalHtmlGroupsSinceRender.addAll(touchedGroups)
        if (firstPendingLocalWriteAtMs == 0L) {
            firstPendingLocalWriteAtMs = nowMs
        }
        // Flush immediately if a sustained burst has been buffered for >= maxWaitMs
        if ((nowMs - firstPendingLocalWriteAtMs) >= maxWaitMs) {
            flushPendingLocalWritesLocked()
            return
        }
        localWriteDebounceJob?.cancel()
        localWriteDebounceJob = scope.launch {
            delay(debounceMs)
            writeMutex.withLock {
                flushPendingLocalWritesLocked(cancelPendingJob = false)
            }
        }
    }

    private fun flushPendingLocalWritesLocked(cancelPendingJob: Boolean = true) {
        if (cancelPendingJob) {
            localWriteDebounceJob?.cancel()
        }
        localWriteDebounceJob = null
        if (!hasPendingLocalPersist && pendingLocalHtmlGroups.isEmpty()) return
        val groupsToRender = pendingLocalHtmlGroups.toList()
        pendingLocalHtmlGroups.clear()
        val needPersist = hasPendingLocalPersist
        hasPendingLocalPersist = false
        firstPendingLocalWriteAtMs = 0L

        val currentGroups = _trackedGroups.value
        val currentMap = _messagesByGroup.value
        if (needPersist) {
            val savedOk = runCatching {
                persistStateToFile(currentGroups, currentMap, currentConfigsList(currentGroups))
                true
            }.getOrDefault(false)
            if (savedOk) {
                htmlWriter.clearPendingEvents()
                pendingEventsFileKnownEmpty = true
            }
        }
        if (groupsToRender.isNotEmpty()) {
            // Keep rapid local burst flushes lightweight even while charging; cached thumbnails
            // still render immediately and uncached thumbnails encode during Drive sync.
            val ok = runCatching {
                htmlWriter.writeGroupsAndIndexHtml(
                    groupNames = groupsToRender,
                    trackedGroups = currentGroups,
                    messagesByGroup = currentMap,
                    displayNamesByGroup = currentDisplayNamesMap(currentGroups),
                    folderNamesByGroup = currentFolderNamesMap(currentGroups),
                    driveLinksByGroup = currentDriveLinksMap(currentGroups),
                    skipUncachedThumbnails = true,
                    pinnedMessagesByGroup = currentPinnedMessagesMap(currentGroups),
                    avatarDataUrisByGroup = currentAvatarDataUrisMap(currentGroups)
                )
            }.getOrDefault(false)
            _lastHtmlSyncSucceeded.value = ok
            if (ok) {
                isLocalIndexHtmlStale = false
                dirtyLocalHtmlGroupsSinceRender.removeAll(groupsToRender.toSet())
                _htmlSyncVersion.value = _htmlSyncVersion.value + 1
            }
        }
    }

    private fun persistAndSyncScopedGroupAsync(groupName: String) {
        scope.launch {
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                val groups = _trackedGroups.value
                val messages = _messagesByGroup.value
                val configs = currentConfigsList(groups)
                persistStateToFile(groups, messages, configs)
                htmlWriter.saveTrackedGroupsJson(
                    groups = groups,
                    githubToken = _githubToken.value.takeIf { it.isNotBlank() },
                    groupConfigs = configs,
                    webAppUrl = _webAppUrl.value
                )
                val ok = htmlWriter.writeGroupAndIndexHtml(
                    groupName = groupName,
                    trackedGroups = groups,
                    messagesByGroup = messages,
                    displayNamesByGroup = currentDisplayNamesMap(groups),
                    folderNamesByGroup = currentFolderNamesMap(groups),
                    driveLinksByGroup = currentDriveLinksMap(groups),
                    skipUncachedThumbnails = isBatterySaverDeferring(),
                    pinnedMessage = getConfigForGroup(groupName).pinnedMessage,
                    avatarDataUrisByGroup = currentAvatarDataUrisMap(groups)
                )
                _lastHtmlSyncSucceeded.value = ok
                if (ok) {
                    _htmlSyncVersion.value = _htmlSyncVersion.value + 1
                }
                if (groups.isNotEmpty() && (groupName.isBlank() || isGroupSyncEnabled(groupName))) {
                    synchronized(pendingSyncLock) {
                        if (groupName.isNotBlank() && isGroupSyncEnabled(groupName)) {
                            pendingDirtyGroups.add(groupName)
                        }
                        pendingIndexOnlySync = true
                        pendingQueuedItemCount += 1
                        persistPendingSyncFlagsLocked()
                    }
                    val isGroupImmediate = groupName.isNotBlank() &&
                        isGroupSyncEnabled(groupName) &&
                        getConfigForGroup(groupName).alwaysAutoSyncImmediate
                    if (isGroupImmediate) {
                        triggerImmediateScopedGroupSync(groupName)
                    } else {
                        scheduleSyncForCurrentMode()
                    }
                }
            }
        }
    }

    private fun persistAndSyncAllAsync() {
        scope.launch {
            writeMutex.withLock {
                ensureInitialStateLoadedLocked()
                val groups = _trackedGroups.value
                val messages = _messagesByGroup.value
                val configs = currentConfigsList(groups)
                persistStateToFile(groups, messages, configs)
                htmlWriter.saveTrackedGroupsJson(
                    groups = groups,
                    githubToken = _githubToken.value.takeIf { it.isNotBlank() },
                    groupConfigs = configs,
                    webAppUrl = _webAppUrl.value
                )
                val ok = htmlWriter.writeAllHtml(
                    trackedGroups = groups,
                    messagesByGroup = messages,
                    displayNamesByGroup = currentDisplayNamesMap(groups),
                    folderNamesByGroup = currentFolderNamesMap(groups),
                    driveLinksByGroup = currentDriveLinksMap(groups),
                    skipUncachedThumbnails = isBatterySaverDeferring(),
                    pinnedMessagesByGroup = currentPinnedMessagesMap(groups),
                    avatarDataUrisByGroup = currentAvatarDataUrisMap(groups)
                )
                _lastHtmlSyncSucceeded.value = ok
                if (ok) {
                    _htmlSyncVersion.value = _htmlSyncVersion.value + 1
                }
            }
        }
    }

    private fun persistStateToFile(
        groups: List<String>,
        messagesByGroup: Map<String, List<CapturedMessage>>,
        configs: List<TrackedGroupConfig> = currentConfigsList(groups)
    ) {
        runCatching {
            val root = JSONObject()
            val groupsArray = JSONArray()
            groups.forEach { groupsArray.put(it) }
            root.put("trackedGroups", groupsArray)

            val configsArray = JSONArray()
            for ((idx, cfg) in configs.withIndex()) {
                configsArray.put(
                    JSONObject()
                        .put("whatsappTitle", cfg.whatsappTitle)
                        .put("displayName", cfg.displayName)
                        .put("folderName", cfg.folderName)
                        .put("orderIndex", cfg.orderIndex.takeIf { it >= 0 } ?: idx)
                        .put("driveLink", cfg.driveLink)
                        .put("alwaysAutoSyncImmediate", cfg.alwaysAutoSyncImmediate)
                        .put("syncEnabled", cfg.syncEnabled)
                        .put("isIncognito", cfg.isIncognito)
                        .put("obfuscateFolderName", cfg.obfuscateFolderName)
                        .put("mentionAlertEnabled", cfg.mentionAlertEnabled)
                        .put("initialHistoryScannedAtMs", cfg.initialHistoryScannedAtMs)
                        .apply {
                            if (cfg.filters.hasActiveFilters) {
                                put("filters", FullBackupManager.serializeGroupFiltersJson(cfg.filters))
                            }
                            val normAccent = AppearanceConfig.normalizeCustomAccentHex(cfg.customAccentHex)
                            if (normAccent != null) {
                                put("customAccentHex", normAccent)
                            }
                            if (!cfg.avatarDataUri.isNullOrBlank()) {
                                put("avatarDataUri", cfg.avatarDataUri)
                            }
                            if (cfg.avatarUpdatedAtMs > 0L) {
                                put("avatarUpdatedAtMs", cfg.avatarUpdatedAtMs)
                            }
                            if (!cfg.lastIconHash.isNullOrBlank()) {
                                put("lastIconHash", cfg.lastIconHash)
                            }
                            if (!cfg.chatJid.isNullOrBlank()) {
                                put("chatJid", cfg.chatJid)
                            }
                            cfg.pinnedMessage?.let { pin ->
                                put(
                                    "pinnedMessage",
                                    JSONObject().apply {
                                        put("messageText", pin.messageText)
                                        if (!pin.senderName.isNullOrBlank()) put("senderName", pin.senderName)
                                        put("updatedAtMs", pin.updatedAtMs)
                                    }
                                )
                            }
                        }
                )
            }
            root.put("groupConfigs", configsArray)

            val messagesObj = JSONObject()
            for ((group, messages) in messagesByGroup) {
                val msgArray = JSONArray()
                for (msg in messages) {
                    val attachmentsArray = JSONArray()
                    for (att in msg.attachments) {
                        attachmentsArray.put(
                            JSONObject().apply {
                                put("category", att.category.folderName)
                                put("relativePath", att.relativePath)
                                if (att.mimeType != null) put("mimeType", att.mimeType)
                                put("fileName", att.fileName)
                                if (!att.thumbnailDataUri.isNullOrBlank()) put("thumbnailDataUri", att.thumbnailDataUri)
                                if (!att.driveFileId.isNullOrBlank()) put("driveFileId", att.driveFileId)
                            }
                        )
                    }
                    msgArray.put(
                        JSONObject().apply {
                            put("id", msg.id)
                            put("groupName", msg.groupName)
                            put("senderName", msg.senderName)
                            put("messageText", msg.messageText)
                            put("timestamp", msg.timestamp)
                            put("sourcePackage", msg.sourcePackage)
                            put("isFromSelf", msg.isFromSelf)
                            if (!msg.replyToSender.isNullOrBlank()) put("replyToSender", msg.replyToSender)
                            if (!msg.replyToText.isNullOrBlank()) put("replyToText", msg.replyToText)
                            if (!msg.reactions.isNullOrBlank()) put("reactions", msg.reactions)
                            if (msg.isEdited) put("isEdited", true)
                            if (msg.isDeleted) put("isDeleted", true)
                            if (msg.deletedAt != null) put("deletedAt", msg.deletedAt)
                            if (msg.occurrenceOrdinal > 1) put("occurrenceOrdinal", msg.occurrenceOrdinal)
                            if (!msg.waMessageId.isNullOrBlank()) put("waMessageId", msg.waMessageId)
                            if (msg.mentions.isNotEmpty()) {
                                val mentionsArr = JSONArray()
                                msg.mentions.forEach { mentionsArr.put(it) }
                                put("mentions", mentionsArr)
                            }
                            if (attachmentsArray.length() > 0) {
                                put("attachments", attachmentsArray)
                            }
                        }
                    )
                }
                messagesObj.put(group, msgArray)
            }
            root.put("messagesByGroup", messagesObj)

            trimClaimedMediaFilesLocked()
            pruneStalePendingMediaCachesLocked()

            val claimedArray = JSONArray()
            claimedMediaFiles.toList().takeLast(2000).forEach { claimedArray.put(it) }
            root.put("claimedMediaFiles", claimedArray)

            val tombstonesSnapshot = synchronized(tombstonesLock) {
                trimDeletionTombstonesLocked()
                deletionTombstones.toList()
            }
            if (tombstonesSnapshot.isNotEmpty()) {
                val tombstonesArray = JSONArray()
                for (tomb in tombstonesSnapshot) {
                    tombstonesArray.put(
                        JSONObject().apply {
                            put("groupKey", tomb.groupKey)
                            if (tomb.messageId.isNotBlank()) put("messageId", tomb.messageId)
                            if (tomb.contentKey.isNotBlank()) put("contentKey", tomb.contentKey)
                            if (tomb.minuteBucket > 0L) put("minuteBucket", tomb.minuteBucket)
                            put("deletedAtMs", tomb.deletedAtMs)
                        }
                    )
                }
                root.put("deletionTombstones", tombstonesArray)
            }

            val pendingDocsSnapshot = synchronized(pendingDocumentsLock) {
                pendingDocumentsList.toList()
            }
            val pendingDocsArray = JSONArray()
            for (rec in pendingDocsSnapshot) {
                pendingDocsArray.put(
                    JSONObject().apply {
                        put("messageId", rec.messageId)
                        put("groupName", rec.groupName)
                        put("fileName", rec.fileName)
                        put("extension", rec.extension)
                        if (!rec.metadataText.isNullOrBlank()) put("metadataText", rec.metadataText)
                        put("timestamp", rec.timestamp)
                        put("isFromSelf", rec.isFromSelf)
                    }
                )
            }
            root.put("pending_documents", pendingDocsArray)

            val serialized = root.toString()
            com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.writeEncryptedText(storageFile, serialized)
        }
    }

    private fun trimClaimedMediaFilesLocked(maxEntries: Int = 2_500) {
        if (claimedMediaFiles.size <= maxEntries) return
        val excess = claimedMediaFiles.size - maxEntries
        val iterator = claimedMediaFiles.iterator()
        var removed = 0
        while (iterator.hasNext() && removed < excess) {
            iterator.next()
            iterator.remove()
            removed++
        }
    }

    private fun pruneStalePendingMediaCachesLocked(
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = 24L * 60 * 60_000L,
        maxEntries: Int = 500
    ) {
        val currentMap = _messagesByGroup.value
        val activeUnattachedIds = HashSet<String>()
        for (msgs in currentMap.values) {
            for (msg in msgs) {
                if (!msg.isDeleted && (nowMs - msg.timestamp) <= maxAgeMs) {
                    val expected = expectedMediaCountByMsgId[msg.id] ?: 1
                    if (msg.attachments.size < expected) {
                        activeUnattachedIds.add(msg.id)
                    }
                }
            }
        }
        pendingUnattachedMediaMessagesById.entries.removeIf { entry ->
            (nowMs - entry.value.timestamp) > maxAgeMs
        }
        val keepIds = activeUnattachedIds + pendingUnattachedMediaMessagesById.keys
        pendingMediaHintByMsgId.keys.removeIf { it !in keepIds }
        expectedMediaCountByMsgId.keys.removeIf { it !in keepIds }

        fun <V> capMap(map: java.util.concurrent.ConcurrentHashMap<String, V>) {
            while (map.size > maxEntries) {
                val evictKey = map.keys().takeIf { it.hasMoreElements() }?.nextElement() ?: break
                map.remove(evictKey)
            }
        }
        capMap(pendingUnattachedMediaMessagesById)
        capMap(pendingMediaHintByMsgId)
        capMap(expectedMediaCountByMsgId)
    }

    private fun ensureInitialStateLoadedLocked() {
        if (initialStateLoaded) return
        initialStateLoaded = true
        runCatching {
            com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage
                .migrateLegacyAndSweepPublicStorage(appContext)
        }
        val modifiedOnLoad = loadPersistedStateLocked()
        val firstV43Upgrade = !prefs.getBoolean(KEY_V43_HTML_REGEN_DONE, false)
        val firstV44Upgrade = !prefs.getBoolean(KEY_V44_HTML_REGEN_DONE, false)
        val firstV45Upgrade = !prefs.getBoolean(KEY_V45_HTML_REGEN_DONE, false)
        val firstV46Upgrade = !prefs.getBoolean(KEY_V46_HTML_REGEN_DONE, false)
        val firstV47Upgrade = !prefs.getBoolean(KEY_V47_CLEANUP_REGEN_DONE, false)
        val firstV48Upgrade = !prefs.getBoolean(KEY_V48_HTML_REGEN_DONE, false)
        val firstV49Upgrade = !prefs.getBoolean(KEY_V49_HTML_REGEN_DONE, false)
        val firstV50Upgrade = !prefs.getBoolean(KEY_V50_HTML_REGEN_DONE, false)
        val firstV51Upgrade = !prefs.getBoolean(KEY_V51_HTML_REGEN_DONE, false)
        val firstV52Upgrade = !prefs.getBoolean(KEY_V52_HTML_REGEN_DONE, false)
        val firstV53Upgrade = !prefs.getBoolean(KEY_V53_HTML_REGEN_DONE, false)
        val firstV54Upgrade = !prefs.getBoolean(KEY_V54_HTML_REGEN_DONE, false)
        val firstV55Upgrade = !prefs.getBoolean(KEY_V55_HTML_REGEN_DONE, false)
        val firstV57Upgrade = !prefs.getBoolean(KEY_V57_HTML_REGEN_DONE, false)
        val firstV59Upgrade = !prefs.getBoolean(KEY_V59_HTML_REGEN_DONE, false)
        val firstV66Upgrade = !prefs.getBoolean(KEY_V66_HTML_REGEN_DONE, false)
        val firstV67Upgrade = !prefs.getBoolean(KEY_V67_HTML_REGEN_DONE, false)
        val firstV68Upgrade = !prefs.getBoolean(KEY_V68_HTML_REGEN_DONE, false)
        val firstV69Upgrade = !prefs.getBoolean(KEY_V69_HTML_REGEN_DONE, false)
        val firstV70Upgrade = !prefs.getBoolean(KEY_V70_HTML_REGEN_DONE, false)
        val firstV73Upgrade = !prefs.getBoolean(KEY_V73_HTML_REGEN_DONE, false)
        val firstV75Upgrade = !prefs.getBoolean(KEY_V75_HTML_REGEN_DONE, false)
        val firstV76Upgrade = !prefs.getBoolean(KEY_V76_HTML_REGEN_DONE, false)
        val firstV77Upgrade = !prefs.getBoolean(KEY_V77_HTML_REGEN_DONE, false)
        val firstV81Upgrade = !prefs.getBoolean(KEY_V81_HTML_REGEN_DONE, false)
        val firstV82Upgrade = !prefs.getBoolean(KEY_V82_HTML_REGEN_DONE, false)
        val firstV84Upgrade = !prefs.getBoolean(KEY_V84_HTML_REGEN_DONE, false)
        val firstV85Upgrade = !prefs.getBoolean(KEY_V85_HTML_REGEN_DONE, false)
        val firstV87Upgrade = !prefs.getBoolean(KEY_V87_HTML_REGEN_DONE, false)
        val firstV88Upgrade = !prefs.getBoolean(KEY_V88_HTML_REGEN_DONE, false)
        val firstV89Upgrade = !prefs.getBoolean(KEY_V89_HTML_REGEN_DONE, false)
        val firstV90Upgrade = !prefs.getBoolean(KEY_V90_HTML_REGEN_DONE, false)
        val firstV97Upgrade = !prefs.getBoolean(KEY_V97_CLEANUP_DONE, false)
        val firstV99Upgrade = !prefs.getBoolean(KEY_V99_CLEANUP_DONE, false)
        val firstV102Upgrade = !prefs.getBoolean(KEY_V102_LIVE_SYNC_MIGRATION_DONE, false)
        val firstV103Upgrade = !prefs.getBoolean(KEY_V103_QUOTE_CLEANUP_DONE, false)
        val firstV104Upgrade = !prefs.getBoolean(KEY_V104_CHARGING_DEFAULT_MIGRATION_DONE, false)
        val firstV135Upgrade = !prefs.getBoolean(KEY_V135_ENCRYPTED_HTML_RECOVERY_DONE, false)
        val isUpgradePass = !prefs.getBoolean(KEY_V42_CLEANUP_DONE, false) || firstV43Upgrade || firstV44Upgrade || firstV45Upgrade || firstV46Upgrade || firstV47Upgrade || firstV48Upgrade || firstV49Upgrade || firstV50Upgrade || firstV51Upgrade || firstV52Upgrade || firstV53Upgrade || firstV54Upgrade || firstV55Upgrade || firstV57Upgrade || firstV59Upgrade || firstV66Upgrade || firstV67Upgrade || firstV68Upgrade || firstV69Upgrade || firstV70Upgrade || firstV73Upgrade || firstV75Upgrade || firstV76Upgrade || firstV77Upgrade || firstV81Upgrade || firstV82Upgrade || firstV84Upgrade || firstV85Upgrade || firstV87Upgrade || firstV88Upgrade || firstV89Upgrade || firstV90Upgrade || firstV97Upgrade || firstV99Upgrade || firstV102Upgrade || firstV103Upgrade || firstV104Upgrade || firstV135Upgrade
        if (isUpgradePass) {
            val upgradedContactsOnLoad = linkedSetOf<String>()
            val cleanedAny = runCatching { purgeCachedJunkAndDuplicatesLocked(upgradedGroupsOut = upgradedContactsOnLoad) }.getOrDefault(false)
            prefs.edit()
                .putBoolean(KEY_V42_CLEANUP_DONE, true)
                .putBoolean(KEY_V43_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V44_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V45_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V46_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V47_CLEANUP_REGEN_DONE, true)
                .putBoolean(KEY_V48_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V49_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V50_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V51_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V52_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V53_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V54_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V55_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V57_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V59_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V66_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V67_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V68_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V69_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V70_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V73_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V75_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V76_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V77_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V81_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V82_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V84_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V85_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V87_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V88_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V89_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V90_HTML_REGEN_DONE, true)
                .putBoolean(KEY_V97_CLEANUP_DONE, true)
                .putBoolean(KEY_V99_CLEANUP_DONE, true)
                .putBoolean(KEY_V102_LIVE_SYNC_MIGRATION_DONE, true)
                .putBoolean(KEY_V103_QUOTE_CLEANUP_DONE, true)
                .putBoolean(KEY_V104_CHARGING_DEFAULT_MIGRATION_DONE, true)
                .putBoolean(KEY_V135_ENCRYPTED_HTML_RECOVERY_DONE, true)
                .apply()
            if (firstV82Upgrade) {
                prefs.edit()
                    .putString(KEY_MESSAGE_DETECTION_MODE, MessageDetectionMode.BATTERY_SAVER.prefValue)
                    .putBoolean(KEY_INSTANT_MESSAGE_DETECTION, false)
                    .apply()
                _messageDetectionMode.value = MessageDetectionMode.BATTERY_SAVER
                _instantMessageDetection.value = false
            }
            if (firstV104Upgrade) {
                val rawSavedMode = DriveSyncMode.fromPref(prefs.getString(KEY_DRIVE_SYNC_MODE, DriveSyncMode.WHEN_CHARGING.prefValue))
                if (rawSavedMode != DriveSyncMode.MANUAL_ONLY && rawSavedMode != DriveSyncMode.WHEN_CHARGING) {
                    prefs.edit().putString(KEY_DRIVE_SYNC_MODE, DriveSyncMode.WHEN_CHARGING.prefValue).apply()
                    _driveSyncMode.value = DriveSyncMode.WHEN_CHARGING
                    runCatching { FolderSyncWorker.cancelAllNonChargingWork(appContext) }
                }
            }
            if (firstV85Upgrade || firstV88Upgrade || firstV89Upgrade || firstV90Upgrade || firstV97Upgrade) {
                val rawSavedMode = DriveSyncMode.fromPref(prefs.getString(KEY_DRIVE_SYNC_MODE, DriveSyncMode.WHEN_CHARGING.prefValue))
                if (rawSavedMode == DriveSyncMode.SCHEDULED_INTERVAL) {
                    prefs.edit().putString(KEY_DRIVE_SYNC_MODE, DriveSyncMode.WHEN_CHARGING.prefValue).apply()
                    _driveSyncMode.value = DriveSyncMode.WHEN_CHARGING
                    runCatching { FolderSyncWorker.cancelScheduledModeWork(appContext) }
                }
                val allGroupCount = _trackedGroups.value.size
                synchronized(pendingSyncLock) {
                    // Never trigger automatic "Sync All" or all-group HTML migration queues on app upgrade.
                    pendingFullSync = false
                    pendingHtmlMigrationGroups.clear()
                    if (!shouldMarkAllGroupsDirtyOnUpgradeOrSetup() &&
                        allGroupCount > 1 &&
                        pendingDirtyGroups.size >= allGroupCount
                    ) {
                        pendingDirtyGroups.clear()
                        pendingIndexOnlySync = false
                        pendingQueuedItemCount = 0
                    }
                    persistPendingSyncFlagsLocked()
                    refreshQueuedSyncCountLocked()
                }
                if (!isDeviceCharging() && _driveSyncMode.value != DriveSyncMode.LIVE_ALWAYS) {
                    runCatching { FolderSyncWorker.cancelAllNonChargingWork(appContext) }
                }
            }
            val missingLocalIndex = _trackedGroups.value.isNotEmpty() && !getIndexHtmlFile().exists()
            if (modifiedOnLoad || cleanedAny || firstV104Upgrade || firstV135Upgrade || missingLocalIndex) {
                val groups = _trackedGroups.value
                // Refresh local encrypted HTML files on load/cleanup or v135 Keystore recovery.
                val regenOk = runCatching {
                    htmlWriter.writeAllHtml(
                        trackedGroups = groups,
                        messagesByGroup = _messagesByGroup.value,
                        displayNamesByGroup = currentDisplayNamesMap(groups),
                        folderNamesByGroup = currentFolderNamesMap(groups),
                        driveLinksByGroup = currentDriveLinksMap(groups),
                        skipUncachedThumbnails = true,
                        pinnedMessagesByGroup = currentPinnedMessagesMap(groups),
                        avatarDataUrisByGroup = currentAvatarDataUrisMap(groups)
                    )
                }.getOrDefault(false)
                if (regenOk) {
                    isLocalIndexHtmlStale = false
                    dirtyLocalHtmlGroupsSinceRender.clear()
                    _htmlSyncVersion.value = _htmlSyncVersion.value + 1
                }
                if (firstV135Upgrade && groups.isNotEmpty()) {
                    // Re-queue tracked groups once so any Drive folder missing index.html/messages.html from v1.0.134 heals automatically.
                    synchronized(pendingSyncLock) {
                        pendingDirtyGroups.addAll(groups)
                        pendingIndexOnlySync = false
                        pendingQueuedItemCount = maxOf(pendingQueuedItemCount, pendingDirtyGroups.size)
                        persistPendingSyncFlagsLocked()
                        refreshQueuedSyncCountLocked()
                    }
                }
            }
            if (upgradedContactsOnLoad.isNotEmpty()) {
                synchronized(pendingSyncLock) {
                    pendingDirtyGroups.addAll(upgradedContactsOnLoad)
                    pendingQueuedItemCount = maxOf(pendingQueuedItemCount, pendingDirtyGroups.size)
                    persistPendingSyncFlagsLocked()
                    refreshQueuedSyncCountLocked()
                }
            }
            if (hasPendingSyncWork()) {
                if (canUploadNow(force = false, reason = "startupPendingSync")) {
                    scheduleSyncForCurrentMode()
                } else {
                    rescheduleChargingWorkIfPending()
                }
            }
        }
    }

    private fun loadPersistedStateLocked(): Boolean {
        val prefsGroups = readTrackedGroupsFromPrefs()
        val prefsConfigs = readGroupConfigsFromPrefs()
        if (_trackedGroups.value.isEmpty() && prefsGroups.isNotEmpty()) {
            _trackedGroups.value = prefsGroups
        }
        if (_groupConfigs.value.isEmpty() && prefsConfigs.isNotEmpty()) {
            _groupConfigs.value = prefsConfigs
        }
        val activeStorageFile = when {
            storageFile.exists() -> storageFile
            File(appContext.filesDir, STORE_FILE_NAME).exists() -> File(appContext.filesDir, STORE_FILE_NAME)
            else -> return false
        }
        return runCatching {
            val raw = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.readEncryptedText(activeStorageFile)
                ?: return false
            val root = JSONObject(raw)

            val groupsArray = root.optJSONArray("trackedGroups") ?: JSONArray()
            val loadedGroups = mutableListOf<String>()
            for (i in 0 until groupsArray.length()) {
                val name = NotificationParser.cleanTitle(groupsArray.optString(i))
                if (name.isNotBlank()) {
                    loadedGroups.add(name)
                }
            }

            val loadedConfigs = LinkedHashMap<String, TrackedGroupConfig>(prefsConfigs)
            val configsArray = root.optJSONArray("groupConfigs")
            if (configsArray != null) {
                for (i in 0 until configsArray.length()) {
                    val obj = configsArray.optJSONObject(i) ?: continue
                    val waTitle = NotificationParser.cleanTitle(obj.optString("whatsappTitle", ""))
                    if (waTitle.isBlank()) continue
                    val displayName = NotificationParser.cleanTitle(obj.optString("displayName", waTitle))
                        .ifBlank { waTitle }
                    val folderName = obj.optString("folderName", "").trim()
                        .ifBlank { HtmlGenerator.sanitizeFolderName(waTitle) }
                    val orderIdx = obj.optInt("orderIndex", loadedConfigs[waTitle]?.orderIndex ?: i)
                    val driveLink = obj.optString("driveLink", loadedConfigs[waTitle]?.driveLink.orEmpty()).trim()
                    val alwaysImmediate = obj.optBoolean(
                        "alwaysAutoSyncImmediate",
                        loadedConfigs[waTitle]?.alwaysAutoSyncImmediate ?: false
                    )
                    val syncEnabled = obj.optBoolean(
                        "syncEnabled",
                        loadedConfigs[waTitle]?.syncEnabled ?: true
                    )
                    val isIncognito = obj.optBoolean(
                        "isIncognito",
                        loadedConfigs[waTitle]?.isIncognito ?: false
                    )
                    val obfuscateFolderName = obj.optBoolean(
                        "obfuscateFolderName",
                        loadedConfigs[waTitle]?.obfuscateFolderName ?: false
                    )
                    val mentionAlertEnabled = obj.optBoolean(
                        "mentionAlertEnabled",
                        loadedConfigs[waTitle]?.mentionAlertEnabled ?: false
                    )
                    val initialHistoryScannedAtMs = obj.optLong(
                        "initialHistoryScannedAtMs",
                        loadedConfigs[waTitle]?.initialHistoryScannedAtMs ?: 0L
                    ).coerceAtLeast(loadedConfigs[waTitle]?.initialHistoryScannedAtMs ?: 0L)
                    val filters = obj.optJSONObject("filters")?.let { FullBackupManager.parseGroupFiltersJson(it) }
                        ?: loadedConfigs[waTitle]?.filters
                        ?: GroupFilterConfig.NONE
                    val customAccentHex = AppearanceConfig.normalizeCustomAccentHex(obj.optString("customAccentHex", ""))
                        ?: loadedConfigs[waTitle]?.customAccentHex
                    val avatarUri = obj.optString(
                        "avatarDataUri",
                        loadedConfigs[waTitle]?.avatarDataUri.orEmpty()
                    ).trim().takeIf {
                        it.startsWith("data:image/") && it.length <= MediaSyncHelper.MAX_GROUP_AVATAR_DATA_URI_LENGTH
                    } ?: loadedConfigs[waTitle]?.avatarDataUri
                    val avatarUpdatedAt = obj.optLong(
                        "avatarUpdatedAtMs",
                        loadedConfigs[waTitle]?.avatarUpdatedAtMs ?: 0L
                    ).coerceAtLeast(loadedConfigs[waTitle]?.avatarUpdatedAtMs ?: 0L)
                    val lastIconHash = obj.optString(
                        "lastIconHash",
                        loadedConfigs[waTitle]?.lastIconHash.orEmpty()
                    ).trim().takeIf { it.isNotBlank() }
                        ?: loadedConfigs[waTitle]?.lastIconHash
                        ?: MediaSyncHelper.computeDataUriIconHash(avatarUri)
                    val chatJid = obj.optString(
                        "chatJid",
                        loadedConfigs[waTitle]?.chatJid.orEmpty()
                    ).trim().takeIf { it.isNotBlank() }
                        ?: loadedConfigs[waTitle]?.chatJid
                    val pinnedMsg = obj.optJSONObject("pinnedMessage")?.let { pObj ->
                        val txt = NotificationParser.cleanBiDi(pObj.optString("messageText", "")).trim()
                        if (txt.isBlank()) null
                        else PinnedMessageInfo(
                            messageText = txt,
                            senderName = pObj.optString("senderName", "").trim().takeIf { it.isNotBlank() },
                            updatedAtMs = pObj.optLong("updatedAtMs", 0L)
                        )
                    } ?: loadedConfigs[waTitle]?.pinnedMessage
                    loadedConfigs[waTitle] = TrackedGroupConfig(
                        whatsappTitle = waTitle,
                        displayName = displayName,
                        folderName = folderName,
                        orderIndex = orderIdx,
                        driveLink = driveLink,
                        pinnedMessage = pinnedMsg,
                        alwaysAutoSyncImmediate = alwaysImmediate,
                        syncEnabled = syncEnabled,
                        avatarDataUri = avatarUri,
                        avatarUpdatedAtMs = avatarUpdatedAt,
                        lastIconHash = lastIconHash,
                        isIncognito = isIncognito,
                        obfuscateFolderName = obfuscateFolderName,
                        filters = filters,
                        customAccentHex = customAccentHex,
                        mentionAlertEnabled = mentionAlertEnabled,
                        initialHistoryScannedAtMs = initialHistoryScannedAtMs,
                        chatJid = chatJid
                    )
                }
            }
            loadedGroups.forEachIndexed { idx, g ->
                if (g !in loadedConfigs) {
                    loadedConfigs[g] = TrackedGroupConfig(
                        whatsappTitle = g,
                        displayName = g,
                        folderName = HtmlGenerator.sanitizeFolderName(g),
                        orderIndex = idx
                    )
                }
            }
            if (loadedGroups.size > 1 && loadedConfigs.values.any { it.orderIndex != 0 }) {
                val sortedGroups = loadedGroups
                    .withIndex()
                    .sortedWith(compareBy({ loadedConfigs[it.value]?.orderIndex ?: it.index }, { it.index }))
                    .map { it.value }
                loadedGroups.clear()
                loadedGroups.addAll(sortedGroups)
            }
            loadedGroups.forEachIndexed { idx, g ->
                loadedConfigs[g]?.let { loadedConfigs[g] = it.copy(orderIndex = idx) }
            }

            val claimedArray = root.optJSONArray("claimedMediaFiles")
            if (claimedArray != null) {
                for (i in 0 until claimedArray.length()) {
                    val key = claimedArray.optString(i)
                    if (key.isNotBlank()) {
                        claimedMediaFiles.add(key)
                    }
                }
                trimClaimedMediaFilesLocked()
            }

            val tombstonesArray = root.optJSONArray("deletionTombstones")
            if (tombstonesArray != null) {
                synchronized(tombstonesLock) {
                    for (i in 0 until tombstonesArray.length()) {
                        val tObj = tombstonesArray.optJSONObject(i) ?: continue
                        val gKey = tObj.optString("groupKey", "").trim()
                        if (gKey.isBlank()) continue
                        val mId = tObj.optString("messageId", "").trim()
                        val cKey = tObj.optString("contentKey", "").trim()
                        if (mId.isBlank() && cKey.isBlank()) continue
                        deletionTombstones.add(
                            DeletedMessageTombstone(
                                groupKey = gKey,
                                messageId = mId,
                                contentKey = cKey,
                                minuteBucket = tObj.optLong("minuteBucket", 0L),
                                deletedAtMs = tObj.optLong("deletedAtMs", System.currentTimeMillis())
                            )
                        )
                    }
                    trimDeletionTombstonesLocked()
                }
            }

            val loadedMessages = mutableMapOf<String, List<CapturedMessage>>()
            var removedAnyTestMessages = false
            val messagesObj = root.optJSONObject("messagesByGroup")
            if (messagesObj != null) {
                val keys = messagesObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val msgArray = messagesObj.optJSONArray(key) ?: continue
                    val list = mutableListOf<CapturedMessage>()
                    for (i in 0 until msgArray.length()) {
                        val item = msgArray.optJSONObject(i) ?: continue
                        val attsArray = item.optJSONArray("attachments")
                        val attachments = mutableListOf<MediaAttachment>()
                        if (attsArray != null) {
                            for (j in 0 until attsArray.length()) {
                                val attObj = attsArray.optJSONObject(j) ?: continue
                                val catName = attObj.optString("category")
                                val fileName = attObj.optString("fileName")
                                val relPath = attObj.optString("relativePath")
                                val mime = attObj.optString("mimeType").takeIf { it.isNotBlank() }
                                val rawCat = MediaCategory.fromFolderName(catName)
                                    ?: MediaCategory.fromMimeType(mime, fileName)
                                val cat = if (rawCat == MediaCategory.DOCUMENTS && MediaCategory.isImageFileName(fileName)) {
                                    removedAnyTestMessages = true
                                    MediaCategory.IMAGES
                                } else {
                                    rawCat
                                }
                                val effectiveMime = if (cat == MediaCategory.IMAGES &&
                                    (mime.isNullOrBlank() || mime.equals("application/octet-stream", ignoreCase = true))
                                ) {
                                    MediaSyncHelper.resolveMimeTypeForExtension(
                                        MediaSyncHelper.extractDocumentExtension(fileName)
                                    ) ?: "image/jpeg"
                                } else {
                                    mime
                                }
                                val thumb = attObj.optString("thumbnailDataUri").takeIf { it.isNotBlank() }
                                val driveFileId = attObj.optString("driveFileId", "").trim().takeIf {
                                    attObj.has("driveFileId") && !attObj.isNull("driveFileId") && it.isNotBlank()
                                }
                                if (relPath.isNotBlank() && fileName.isNotBlank()) {
                                    attachments.add(
                                        MediaAttachment(
                                            category = cat,
                                            relativePath = relPath,
                                            mimeType = effectiveMime,
                                            fileName = fileName,
                                            thumbnailDataUri = thumb,
                                            driveFileId = driveFileId
                                        )
                                    )
                                }
                            }
                        }
                        val rawSender = item.optString("senderName")
                        val rawBody = item.optString("messageText")
                        val isSelf = item.optBoolean("isFromSelf", false)
                        val rawRepairedSender = NotificationParser.repairMojibake(rawSender)
                        val repairedSender = if (isSelf) {
                            rawRepairedSender
                        } else {
                            NotificationParser.cleanSenderName(rawRepairedSender).ifBlank { rawRepairedSender.trim() }
                        }
                        val rawBodyWithLeadingPhoneStripped = NotificationParser.stripLeadingRawPhoneNumberLine(
                            NotificationParser.repairMojibake(rawBody)
                        )
                        val isMediaOrDocOrLoc = attachments.isNotEmpty() ||
                            MediaSyncHelper.extractDocumentFilenameHint(rawBodyWithLeadingPhoneStripped) != null ||
                            NotificationParser.isLocationSignalText(rawBodyWithLeadingPhoneStripped) ||
                            NotificationParser.isGenericMediaPlaceholderOnly(rawBodyWithLeadingPhoneStripped) ||
                            rawBodyWithLeadingPhoneStripped.trimStart().startsWith("📷") ||
                            rawBodyWithLeadingPhoneStripped.trimStart().startsWith("🎥") ||
                            rawBodyWithLeadingPhoneStripped.trimStart().startsWith("🎤") ||
                            rawBodyWithLeadingPhoneStripped.trimStart().startsWith("🖼")
                        val cleanedPhoneMediaBody = if (isMediaOrDocOrLoc) {
                            NotificationParser.stripPhoneLeaksFromMediaText(rawBodyWithLeadingPhoneStripped)
                        } else {
                            rawBodyWithLeadingPhoneStripped
                        }
                        val isDeleted = item.optBoolean("isDeleted", false)
                        val parsedPoll = if (!isDeleted) PollParser.parse(cleanedPhoneMediaBody) else null
                        val repairedBody = when {
                            parsedPoll != null -> PollParser.formatPollText(
                                question = parsedPoll.question,
                                options = parsedPoll.options,
                                selectionSubtitle = if (parsedPoll.hasExplicitSubtitle) parsedPoll.subtitle else null
                            )
                            attachments.isNotEmpty() &&
                                NotificationParser.isStandalonePhoneNumberGhost(
                                    HtmlGenerator.stripLeadingMediaEmojiWhenAttached(cleanedPhoneMediaBody, attachments)
                                ) -> ""
                            else -> {
                                val strippedCam = NotificationParser.stripStrayCameraPrefixFromLocation(cleanedPhoneMediaBody)
                                if (NotificationParser.isLocationSignalText(strippedCam)) {
                                    HtmlGenerator.stripTrailingLocationAttributionDomain(strippedCam).ifBlank { strippedCam }
                                } else {
                                    strippedCam
                                }
                            }
                        }
                        val replyToSender = item.optString("replyToSender", "")
                            .takeIf { !item.isNull("replyToSender") && it.isNotBlank() }
                            ?.let { NotificationParser.cleanSenderName(NotificationParser.repairMojibake(it)) }
                            ?.takeIf { it.isNotBlank() }
                        val replyToText = item.optString("replyToText", "")
                            .takeIf { !item.isNull("replyToText") && it.isNotBlank() }
                            ?.let { NotificationParser.cleanBiDi(NotificationParser.repairMojibake(it)) }
                            ?.takeIf { it.isNotBlank() }
                        val reactions = item.optString("reactions", "")
                            .takeIf { !item.isNull("reactions") && it.isNotBlank() }
                            ?.let { NotificationParser.cleanBiDi(it) }
                            ?.takeIf { it.isNotBlank() }
                        if (repairedSender != rawSender || repairedBody != rawBody) {
                            removedAnyTestMessages = true
                        }
                        val isEdited = item.optBoolean("isEdited", false)
                        if (isDeleted && NotificationParser.isDeletedMessagePlaceholder(repairedBody) && attachments.isNotEmpty()) {
                            attachments.clear()
                            removedAnyTestMessages = true
                        }
                        val deletedAt = if (item.has("deletedAt") && !item.isNull("deletedAt")) {
                            item.optLong("deletedAt").takeIf { it > 0L }
                        } else {
                            null
                        }
                        val mentionsList = mutableListOf<String>()
                        val mArr = item.optJSONArray("mentions")
                        if (mArr != null) {
                            for (mi in 0 until mArr.length()) {
                                val mv = mArr.optString(mi, "").trim()
                                if (mv.isNotBlank()) mentionsList.add(mv)
                            }
                        }
                        val msg = CapturedMessage(
                            id = item.optString("id"),
                            groupName = item.optString("groupName", key),
                            senderName = repairedSender,
                            messageText = repairedBody,
                            timestamp = item.optLong("timestamp"),
                            sourcePackage = item.optString("sourcePackage", "com.whatsapp"),
                            isFromSelf = isSelf,
                            attachments = attachments,
                            replyToSender = replyToSender,
                            replyToText = replyToText,
                            reactions = reactions,
                            isEdited = isEdited,
                            isDeleted = isDeleted,
                            deletedAt = deletedAt,
                            occurrenceOrdinal = item.optInt("occurrenceOrdinal", 1).coerceAtLeast(1),
                            mentions = mentionsList.distinct(),
                            waMessageId = item.optString("waMessageId", "").trim().takeIf { it.isNotBlank() }
                        )
                        if (isTestMessage(msg) || HtmlGenerator.shouldExcludeMessage(msg)) {
                            removedAnyTestMessages = true
                        } else {
                            val cleanedInitialBody = if (!msg.isDeleted) {
                                NotificationParser.stripLeadingAvatarInitialLine(
                                    body = msg.messageText,
                                    senderName = msg.senderName,
                                    hasMediaAttachments = msg.attachments.isNotEmpty()
                                )
                            } else {
                                msg.messageText
                            }
                            if (cleanedInitialBody != msg.messageText) {
                                removedAnyTestMessages = true
                                list.add(msg.copy(messageText = cleanedInitialBody))
                            } else {
                                list.add(msg)
                            }
                        }
                    }
                    val dedupedList = MessageDeduplicator.deduplicateStoredMessages(list)
                    val reconciled = MessageAnomalyReconciler.reconcileGroupMessages(dedupedList)
                    if (reconciled.changed || dedupedList.size < list.size) {
                        removedAnyTestMessages = true
                    }
                    loadedMessages[key] = reconciled.messages
                }
            }

            // If "Test Group" only existed from a test simulation and has 0 real messages, remove it
            if (loadedGroups.any { it.equals("Test Group", ignoreCase = true) } &&
                loadedMessages["Test Group"].orEmpty().isEmpty()
            ) {
                loadedGroups.removeAll { it.equals("Test Group", ignoreCase = true) }
                loadedConfigs.remove("Test Group")
                loadedMessages.remove("Test Group")
                htmlWriter.deleteGroupDirectory("Test Group")
                removedAnyTestMessages = true
            }

            if (_trackedGroups.value.isEmpty()) {
                _trackedGroups.value = loadedGroups
                _groupConfigs.value = loadedConfigs
                if (loadedGroups.isNotEmpty()) {
                    saveTrackedGroupsToPrefs(loadedGroups)
                    saveGroupConfigsToPrefs(loadedConfigs)
                }
            } else {
                // Keep live/prefs tracked group order, only fill in any missing config metadata from disk
                val mergedConfigs = _groupConfigs.value.toMutableMap()
                var cfgChanged = false
                for (g in _trackedGroups.value) {
                    if (g !in mergedConfigs && g in loadedConfigs) {
                        mergedConfigs[g] = loadedConfigs[g]!!
                        cfgChanged = true
                    }
                }
                if (cfgChanged) {
                    _groupConfigs.value = mergedConfigs
                    saveGroupConfigsToPrefs(mergedConfigs)
                }
            }
            val replayedPendingEvents = htmlWriter.readPendingEvents()
            var replayedAnyPending = false
            val replayedGroups = linkedSetOf<String>()
            if (replayedPendingEvents.isNotEmpty()) {
                val trackedSnapshot = _trackedGroups.value
                for ((rawGroup, queuedMsgs) in replayedPendingEvents.groupBy { it.groupName }) {
                    val canonical = NotificationParser.matchTrackedGroup(rawGroup, trackedSnapshot) ?: continue
                    val groupTombstones = snapshotTombstonesForGroup(canonical)
                    val nonTombstoned = if (groupTombstones.isEmpty()) {
                        queuedMsgs
                    } else {
                        queuedMsgs.filterNot { isMessageBlockedByTombstones(canonical, it, groupTombstones) }
                    }
                    if (nonTombstoned.isEmpty()) continue
                    val existingList = loadedMessages[canonical].orEmpty()
                    val mergedList = MessageDeduplicator.deduplicateStoredMessages(existingList + nonTombstoned)
                    if (mergedList != existingList) {
                        loadedMessages[canonical] = mergedList
                        replayedAnyPending = true
                        replayedGroups.add(canonical)
                    }
                }
            } else {
                pendingEventsFileKnownEmpty = true
            }
            _messagesByGroup.value = loadedMessages
            _lastCapturedMessage.value = loadedMessages.values.flatten().maxByOrNull { it.timestamp }
            val loadedPendingArray = root.optJSONArray("pending_documents")
            if (loadedPendingArray != null) {
                synchronized(pendingDocumentsLock) {
                    pendingDocumentsList.clear()
                    for (i in 0 until loadedPendingArray.length()) {
                        val obj = loadedPendingArray.optJSONObject(i) ?: continue
                        val msgId = obj.optString("messageId")
                        val fileName = obj.optString("fileName")
                        if (msgId.isNotBlank() && fileName.isNotBlank()) {
                            pendingDocumentsList.add(
                                PendingDocumentRecord(
                                    messageId = msgId,
                                    groupName = obj.optString("groupName"),
                                    fileName = fileName,
                                    extension = obj.optString("extension"),
                                    metadataText = obj.optString("metadataText").takeIf { it.isNotBlank() },
                                    timestamp = obj.optLong("timestamp"),
                                    isFromSelf = obj.optBoolean("isFromSelf", false)
                                )
                            )
                        }
                    }
                }
            }
            if (_trackedGroups.value.isNotEmpty() || runCatching { FolderSyncManager.getPersistedTreeUri(appContext) != null }.getOrDefault(false)) {
                markSetupCompletedQuietlyIfNeeded()
            }
            val pendingRebuilt = syncPendingDocumentsStateLocked(loadedMessages)
            if (removedAnyTestMessages || pendingRebuilt || replayedAnyPending || replayedPendingEvents.isNotEmpty()) {
                persistStateToFile(_trackedGroups.value, loadedMessages, currentConfigsList(_trackedGroups.value))
                htmlWriter.clearPendingEvents()
                pendingEventsFileKnownEmpty = true
                if (replayedGroups.isNotEmpty()) {
                    pendingLocalHtmlGroups.addAll(replayedGroups)
                    dirtyLocalHtmlGroupsSinceRender.addAll(replayedGroups)
                    isLocalIndexHtmlStale = true
                    markDirtySyncGroups(replayedGroups, fullSync = false, queuedIncrement = 0)
                }
            }
            removedAnyTestMessages || pendingRebuilt || replayedAnyPending
        }.getOrDefault(false)
    }

    companion object {
        private const val PREFS_NAME = "wadrivesync_prefs"
        private const val KEY_SETUP_COMPLETED = "setup_completed"
        private const val KEY_GITHUB_TOKEN = "github_token"
        private const val KEY_WEB_APP_URL = "web_app_url"
        private const val KEY_LAST_GAS_CHECK_APP_VERSION = "last_gas_check_app_version"
        private const val KEY_LAST_SYNCED_GAS_RUNTIME_VERSION = "last_synced_gas_runtime_version"
        private const val KEY_ACK_GAS_UPDATE_SIGNATURE = "ack_gas_update_signature"
        private const val KEY_PREFER_IN_APP_VIEWER = "prefer_in_app_viewer"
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
        private const val KEY_USE_SYSTEM_FONT = "use_system_font"
        private const val KEY_APP_BUBBLE_STYLE = "app_bubble_style"
        private const val KEY_APP_TIME_FORMAT = "app_time_format"
        private const val KEY_APP_DATE_FORMAT = "app_date_format"
        private const val KEY_SHOW_MEDIA_PREVIEWS = "show_media_previews"
        private const val KEY_SHOW_LINK_PREVIEWS = "show_link_previews"
        private const val KEY_CUSTOM_ARCHIVE_TITLE = "custom_archive_title"
        private const val KEY_LAST_SYNCED_APPEARANCE_SIG = "last_synced_appearance_sig"
        private const val KEY_DRIVE_SYNC_MODE = "drive_sync_mode"
        private const val KEY_DRIVE_SYNC_INTERVAL_MINUTES = "drive_sync_interval_minutes"
        private const val KEY_MESSAGE_DETECTION_MODE = "message_detection_mode"
        private const val KEY_MESSAGE_DETECTION_INTERVAL_MINUTES = "message_detection_interval_minutes"
        private const val KEY_INSTANT_MESSAGE_DETECTION = "instant_message_detection"
        private const val KEY_PENDING_DIRTY_GROUPS_JSON = "pending_dirty_groups_json"
        private const val KEY_PENDING_FULL_SYNC = "pending_full_sync"
        private const val KEY_PENDING_INDEX_ONLY_SYNC = "pending_index_only_sync"
        private const val KEY_PENDING_QUEUED_ITEM_COUNT = "pending_queued_item_count"
        private const val KEY_TRACKED_GROUPS_JSON = "tracked_groups_json"
        private const val KEY_GROUP_CONFIGS_JSON = "group_configs_json"
        private const val KEY_RECENT_CHAT_TITLES_JSON = "recent_chat_titles_json"
        private const val KEY_V42_CLEANUP_DONE = "v42_cleanup_done"
        private const val KEY_V43_HTML_REGEN_DONE = "v43_html_regen_done"
        private const val KEY_V44_HTML_REGEN_DONE = "v44_html_regen_done"
        private const val KEY_V45_HTML_REGEN_DONE = "v45_html_regen_done"
        private const val KEY_V46_HTML_REGEN_DONE = "v46_html_regen_done"
        private const val KEY_V47_CLEANUP_REGEN_DONE = "v47_cleanup_regen_done"
        private const val KEY_V48_HTML_REGEN_DONE = "v48_html_regen_done"
        private const val KEY_V49_HTML_REGEN_DONE = "v49_html_regen_done"
        private const val KEY_V50_HTML_REGEN_DONE = "v50_html_regen_done"
        private const val KEY_V51_HTML_REGEN_DONE = "v51_html_regen_done"
        private const val KEY_V52_HTML_REGEN_DONE = "v52_html_regen_done"
        private const val KEY_V53_HTML_REGEN_DONE = "v53_html_regen_done"
        private const val KEY_V54_HTML_REGEN_DONE = "v54_html_regen_done"
        private const val KEY_V55_HTML_REGEN_DONE = "v55_html_regen_done"
        private const val KEY_V57_HTML_REGEN_DONE = "v57_html_regen_done"
        private const val KEY_V59_HTML_REGEN_DONE = "v59_html_regen_done"
        private const val KEY_V66_HTML_REGEN_DONE = "v66_html_regen_done"
        private const val KEY_V67_HTML_REGEN_DONE = "v67_html_regen_done"
        private const val KEY_V68_HTML_REGEN_DONE = "v68_html_regen_done"
        private const val KEY_V69_HTML_REGEN_DONE = "v69_html_regen_done"
        private const val KEY_V70_HTML_REGEN_DONE = "v70_html_regen_done"
        private const val KEY_V73_HTML_REGEN_DONE = "v73_html_regen_done"
        private const val KEY_V75_HTML_REGEN_DONE = "v75_html_regen_done"
        private const val KEY_V76_HTML_REGEN_DONE = "v76_html_regen_done"
        private const val KEY_V77_HTML_REGEN_DONE = "v77_html_regen_done"
        private const val KEY_V81_HTML_REGEN_DONE = "v81_html_regen_done"
        private const val KEY_V82_HTML_REGEN_DONE = "v82_html_regen_done"
        private const val KEY_V84_HTML_REGEN_DONE = "v84_html_regen_done"
        private const val KEY_V85_HTML_REGEN_DONE = "v85_html_regen_done"
        private const val KEY_V87_HTML_REGEN_DONE = "v87_html_regen_done"
        private const val KEY_V88_HTML_REGEN_DONE = "v88_html_regen_done"
        private const val KEY_V89_HTML_REGEN_DONE = "v89_html_regen_done"
        private const val KEY_V90_HTML_REGEN_DONE = "v90_html_regen_done"
        private const val KEY_V97_CLEANUP_DONE = "v97_cleanup_done"
        private const val KEY_V99_CLEANUP_DONE = "v99_cleanup_done"
        private const val KEY_V102_LIVE_SYNC_MIGRATION_DONE = "v102_live_sync_migration_done"
        private const val KEY_V103_QUOTE_CLEANUP_DONE = "v103_quote_cleanup_done"
        private const val KEY_V104_CHARGING_DEFAULT_MIGRATION_DONE = "v104_charging_default_migration_done"
        private const val KEY_V135_ENCRYPTED_HTML_RECOVERY_DONE = "v135_encrypted_html_recovery_done"
        private const val KEY_LAST_SYNCED_GROUP_NAME = "last_synced_group_name"
        private const val KEY_SYNC_COOLDOWN_UNTIL_MS = "hard_sync_cooldown_until_ms"
        private const val KEY_LAST_SYNCED_GROUP_SIGNATURES_JSON = "last_synced_group_signatures_json"
        private const val KEY_CHAT_SYNC_CURSORS_JSON = "chat_sync_cursors_json"
        private const val KEY_LAST_SYNCED_SIGNATURES_TREE_URI = "last_synced_signatures_tree_uri"
        const val LOW_BATTERY_DEFER_PERCENT = 15

        data class BatteryPowerSnapshot(
            val isCharging: Boolean,
            val isBatteryFull: Boolean,
            val isPlugged: Boolean,
            val batteryPercent: Int
        ) {
            val isLowBattery: Boolean
                get() = !isCharging && !isPlugged && batteryPercent in 0..LOW_BATTERY_DEFER_PERCENT
        }

        enum class DetectionPowerProfile {
            INSTANT_FOREGROUND_OR_CHARGING,
            BATTERY_SAVER_QUEUED
        }

        data class ChatSyncCursor(
            val lastSyncedTimestampMs: Long = 0L,
            val lastSyncedContentHash: String = "",
            val lastSyncedMessageCount: Int = 0,
            val lastConfirmedDriveFileId: String? = null,
            val lastSyncedAtMs: Long = 0L
        )

        data class ChatPendingBreakdown(
            val groupName: String,
            val pendingMessagesCount: Int,
            val pendingMediaCount: Int,
            val latestLocalTimestampMs: Long,
            val cursorTimestampMs: Long,
            val needsDriveSync: Boolean
        )

        data class ThreeWayReconciliationReport(
            val perChatBreakdowns: List<ChatPendingBreakdown>,
            val totalPendingMessages: Int,
            val totalPendingMedia: Int,
            val chatsNeedingSync: Set<String>,
            val batterySnapshot: BatteryPowerSnapshot,
            val thermalThrottled: Boolean,
            val detectionProfile: DetectionPowerProfile
        )

        internal fun parseBatteryPowerSnapshot(
            status: Int,
            plugged: Int,
            level: Int,
            scale: Int
        ): BatteryPowerSnapshot {
            val isPlugged = plugged != 0
            val isFull = status == BatteryManager.BATTERY_STATUS_FULL
            val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                (isFull && isPlugged) ||
                isPlugged
            val pct = if (level >= 0 && scale > 0) {
                ((level * 100) / scale).coerceIn(0, 100)
            } else {
                -1
            }
            return BatteryPowerSnapshot(
                isCharging = isCharging,
                isBatteryFull = isFull,
                isPlugged = isPlugged,
                batteryPercent = pct
            )
        }

        internal fun resolveEffectiveDetectionProfile(
            appInForeground: Boolean,
            batterySnapshot: BatteryPowerSnapshot,
            thermalThrottled: Boolean
        ): DetectionPowerProfile {
            if (thermalThrottled || batterySnapshot.isLowBattery) {
                return DetectionPowerProfile.BATTERY_SAVER_QUEUED
            }
            return if (appInForeground || batterySnapshot.isCharging) {
                DetectionPowerProfile.INSTANT_FOREGROUND_OR_CHARGING
            } else {
                DetectionPowerProfile.BATTERY_SAVER_QUEUED
            }
        }

        internal fun buildStrictMessageDedupKey(
            groupName: String,
            senderName: String,
            timestampMs: Long,
            contentText: String,
            attachmentCount: Int = 0
        ): String {
            val chatNorm = NotificationParser.normalizeGroupKey(groupName).ifBlank { groupName.trim().lowercase() }
            val senderNorm = NotificationParser.cleanSenderName(senderName, groupName).trim().lowercase()
            val bodyNorm = NotificationParser.cleanBiDi(contentText).trim().replace(Regex("\\s+"), " ").lowercase()
            val raw = "$chatNorm|$senderNorm|${timestampMs / 1_000L}|$bodyNorm|$attachmentCount"
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(raw.toByteArray(java.nio.charset.StandardCharsets.UTF_8))
            return digest.take(12).joinToString("") { "%02x".format(it) }
        }

        internal fun computeChatCursorContentHash(
            groupName: String,
            messages: List<CapturedMessage>
        ): String {
            if (messages.isEmpty()) return "empty"
            val ordered = messages.sortedWith(compareBy<CapturedMessage>({ it.timestamp }, { it.id }))
            val sb = StringBuilder(ordered.size * 32)
            for (msg in ordered) {
                sb.append(
                    buildStrictMessageDedupKey(
                        groupName = groupName,
                        senderName = msg.senderName,
                        timestampMs = msg.timestamp,
                        contentText = msg.messageText,
                        attachmentCount = msg.attachments.size
                    )
                ).append('|')
                for (att in msg.attachments) {
                    sb.append(att.relativePath).append(':').append(att.driveFileId.orEmpty()).append(',')
                }
            }
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(sb.toString().toByteArray(java.nio.charset.StandardCharsets.UTF_8))
            return digest.take(16).joinToString("") { "%02x".format(it) }
        }

        internal fun computeThreeWayReconciliation(
            trackedGroups: List<String>,
            messagesByGroup: Map<String, List<CapturedMessage>>,
            configs: Map<String, TrackedGroupConfig>,
            cursorsByGroup: Map<String, ChatSyncCursor>,
            pendingDirtyGroups: Set<String>,
            batterySnapshot: BatteryPowerSnapshot,
            thermalThrottled: Boolean,
            appInForeground: Boolean
        ): ThreeWayReconciliationReport {
            val breakdowns = ArrayList<ChatPendingBreakdown>(trackedGroups.size)
            val chatsNeedingSync = LinkedHashSet<String>()
            var totalPendingMsgs = 0
            var totalPendingMedia = 0

            for (group in trackedGroups) {
                val cfg = configs[group]
                if (cfg?.syncEnabled == false) continue
                val rawMsgs = messagesByGroup[group].orEmpty()
                // Strict Source-A deduplication preserving every distinct attachment (never dropping >4 image batches)
                val seenKeys = LinkedHashSet<String>(rawMsgs.size)
                val deduped = ArrayList<CapturedMessage>(rawMsgs.size)
                for (m in rawMsgs) {
                    val key = buildStrictMessageDedupKey(
                        groupName = group,
                        senderName = m.senderName,
                        timestampMs = m.timestamp,
                        contentText = m.messageText,
                        attachmentCount = m.attachments.size
                    ) + "|" + m.attachments.joinToString(",") { it.relativePath }
                    if (seenKeys.add(key)) {
                        deduped.add(m)
                    }
                }
                val cursor = cursorsByGroup[group]
                val cursorTs = cursor?.lastSyncedTimestampMs ?: 0L
                val latestTs = deduped.maxOfOrNull { it.timestamp } ?: 0L
                val currentHash = computeChatCursorContentHash(group, deduped)
                val isDirtyFlagged = group in pendingDirtyGroups

                val unsyncedMsgs = if (cursor == null) {
                    deduped
                } else {
                    deduped.filter { msg ->
                        msg.timestamp > cursorTs ||
                            msg.attachments.any { it.driveFileId.isNullOrBlank() }
                    }
                }
                val pendingMedia = deduped.sumOf { msg ->
                    msg.attachments.count { att ->
                        att.relativePath.isNotBlank() && att.driveFileId.isNullOrBlank()
                    }
                }
                val hashDiverged = cursor == null ||
                    cursor.lastSyncedContentHash != currentHash ||
                    cursor.lastSyncedMessageCount != deduped.size
                val pendingMsgsCount = when {
                    unsyncedMsgs.isNotEmpty() -> unsyncedMsgs.size
                    (isDirtyFlagged || hashDiverged) && deduped.isNotEmpty() -> 1
                    else -> 0
                }
                val needsSync = (isDirtyFlagged || pendingMsgsCount > 0 || pendingMedia > 0 || (hashDiverged && deduped.isNotEmpty()))
                if (needsSync) {
                    chatsNeedingSync.add(group)
                }
                totalPendingMsgs += pendingMsgsCount
                totalPendingMedia += pendingMedia
                breakdowns.add(
                    ChatPendingBreakdown(
                        groupName = group,
                        pendingMessagesCount = pendingMsgsCount,
                        pendingMediaCount = pendingMedia,
                        latestLocalTimestampMs = latestTs,
                        cursorTimestampMs = cursorTs,
                        needsDriveSync = needsSync
                    )
                )
            }

            return ThreeWayReconciliationReport(
                perChatBreakdowns = breakdowns,
                totalPendingMessages = totalPendingMsgs,
                totalPendingMedia = totalPendingMedia,
                chatsNeedingSync = chatsNeedingSync,
                batterySnapshot = batterySnapshot,
                thermalThrottled = thermalThrottled,
                detectionProfile = resolveEffectiveDetectionProfile(
                    appInForeground = appInForeground,
                    batterySnapshot = batterySnapshot,
                    thermalThrottled = thermalThrottled
                )
            )
        }
        const val HARD_SYNC_COOLDOWN_MS = 60_000L
        private const val KEY_V87_PENDING_HTML_DRIVE_GROUPS_JSON = "v87_pending_html_drive_groups_json"
        private const val KEY_PENDING_DRIVE_CLEAR_FOLDERS = "pending_drive_clear_folders"
        private const val KEY_PENDING_DRIVE_ARCHIVE_FOLDERS = "pending_drive_archive_folders"
        private const val KEY_PENDING_DRIVE_DELETE_FILES = "pending_drive_delete_files"
        internal const val SYNC_BURST_DEBOUNCE_MS = 750L
        internal const val SYNC_DEBOUNCE_MAX_WAIT_MS = 3_000L
        internal const val SYNC_BURST_DEBOUNCE_BATTERY_MS = 3_500L
        internal const val SYNC_DEBOUNCE_MAX_WAIT_BATTERY_MS = 12_000L
        internal const val PENDING_WATCHDOG_CHARGING_MS = 15_000L
        internal const val PENDING_WATCHDOG_BATTERY_MS = 45_000L
        internal const val MIN_AUTO_SYNC_COOLDOWN_MS = 0L
        internal const val LOCAL_WRITE_DEBOUNCE_MS = 150L
        internal const val LOCAL_WRITE_MAX_WAIT_MS = 500L
        internal const val LOCAL_WRITE_DEBOUNCE_BATTERY_MS = 300L
        internal const val LOCAL_WRITE_MAX_WAIT_BATTERY_MS = 800L
        internal const val LOCAL_WRITE_DEBOUNCE_THERMAL_MS = 8_000L
        internal const val LOCAL_WRITE_MAX_WAIT_THERMAL_MS = 20_000L
        internal const val THERMAL_COOLDOWN_RETRY_MS = 60_000L
        internal const val MAX_DELETION_TOMBSTONES = 5_000
        internal const val TOMBSTONE_MINUTE_TOLERANCE = 2L
        internal const val FILE_OBSERVER_MAX_AGE_MS = 2L * 60 * 60_000L
        internal const val CHARGER_CONNECT_DEBOUNCE_MS = 1_000L
        internal const val GROUP_AVATAR_CHECK_COOLDOWN_MS = 6L * 60 * 60_000L

        internal fun effectiveSyncBurstDebounceMs(isCharging: Boolean): Long =
            if (isCharging) SYNC_BURST_DEBOUNCE_MS else SYNC_BURST_DEBOUNCE_BATTERY_MS

        internal fun effectiveSyncMaxWaitMs(isCharging: Boolean): Long =
            if (isCharging) SYNC_DEBOUNCE_MAX_WAIT_MS else SYNC_DEBOUNCE_MAX_WAIT_BATTERY_MS

        internal fun effectiveLocalWriteDebounceMs(isCharging: Boolean): Long =
            if (isCharging) LOCAL_WRITE_DEBOUNCE_MS else LOCAL_WRITE_DEBOUNCE_BATTERY_MS

        internal fun effectiveLocalWriteMaxWaitMs(isCharging: Boolean): Long =
            if (isCharging) LOCAL_WRITE_MAX_WAIT_MS else LOCAL_WRITE_MAX_WAIT_BATTERY_MS

        internal fun pendingWatchdogTimeoutMs(isCharging: Boolean): Long =
            if (isCharging) PENDING_WATCHDOG_CHARGING_MS else PENDING_WATCHDOG_BATTERY_MS

        /**
         * Max-wait debounce failsafe: coalesces rapid message bursts by [requestedDelayMs] (default 2s),
         * while enforcing a hard [maxWaitMs] (default 8s) ceiling from [firstQueuedAtMs] so continuous
         * chat bursts never starve or delay Drive uploads indefinitely.
         */
        internal fun computeBoundedSyncDebounceDelayMs(
            requestedDelayMs: Long,
            firstQueuedAtMs: Long,
            maxWaitMs: Long = SYNC_DEBOUNCE_MAX_WAIT_MS,
            nowMs: Long,
            backoffRemainingMs: Long = 0L
        ): Long {
            val safeRequested = requestedDelayMs.coerceAtLeast(0L)
            val safeBackoff = backoffRemainingMs.coerceAtLeast(0L)
            if (safeBackoff > 0L) {
                return maxOf(safeRequested, safeBackoff)
            }
            if (firstQueuedAtMs <= 0L || maxWaitMs <= 0L) {
                return safeRequested
            }
            val elapsedMs = (nowMs - firstQueuedAtMs).coerceAtLeast(0L)
            val remainingToMaxWait = (maxWaitMs - elapsedMs).coerceAtLeast(0L)
            return minOf(safeRequested, remainingToMaxWait)
        }

        internal fun computeEffectiveAutoSyncDelayMs(
            requestedDelayMs: Long,
            backoffRemainingMs: Long,
            lastAutoSyncCompletedAtMs: Long,
            nowMs: Long
        ): Long {
            val cooldownRemainingMs = if (MIN_AUTO_SYNC_COOLDOWN_MS > 0L && lastAutoSyncCompletedAtMs > 0L) {
                (MIN_AUTO_SYNC_COOLDOWN_MS - (nowMs - lastAutoSyncCompletedAtMs)).coerceAtLeast(0L)
            } else {
                0L
            }
            return maxOf(
                requestedDelayMs.coerceAtLeast(0L),
                backoffRemainingMs.coerceAtLeast(0L),
                cooldownRemainingMs
            )
        }

        internal fun computeAutoSyncBackoffMs(consecutiveFailures: Int): Long {
            if (consecutiveFailures <= 0) return 0L
            return when (consecutiveFailures) {
                1 -> 60_000L          // 1 minute
                2 -> 3 * 60_000L      // 3 minutes
                3 -> 10 * 60_000L     // 10 minutes
                else -> 30 * 60_000L  // cap at 30 minutes
            }
        }
        private val AUDIO_VIDEO_IMAGE_DOC_EXTENSIONS = setOf(
            "mp3", "m4a", "ogg", "opus", "wav", "aac", "amr", "flac", "3ga",
            "mp4", "mov", "mkv", "avi", "webm", "3gp", "m4v", "gif",
            "jpg", "jpeg", "png", "webp", "heic", "heif"
        )
        private const val MAX_UNLINKED_BACKFILL_ATTEMPTS = 2
        private const val STORE_FILE_NAME = "wadrivesync_store.json"
        private const val DIAGNOSTICS_FILE_NAME = "diagnostics.log"
        private const val MAX_DIAGNOSTIC_EVENTS = 1_000
        private const val MAX_RECENT_CHAT_TITLES = 200

        @Volatile
        private var instance: WADriveSyncRepository? = null

        internal fun shouldDeferDriveSync(
            mode: DriveSyncMode,
            isCharging: Boolean,
            isManualTrigger: Boolean,
            alwaysAutoSyncImmediate: Boolean = false
        ): Boolean {
            if (isManualTrigger || alwaysAutoSyncImmediate) return false
            return when (mode) {
                DriveSyncMode.MANUAL_ONLY -> true
                DriveSyncMode.WHEN_CHARGING -> !isCharging
                DriveSyncMode.SCHEDULED_INTERVAL,
                DriveSyncMode.LIVE_ALWAYS -> false
            }
        }

        internal fun shouldMarkSetupCompletedForExistingUser(
            explicitCompletedFlag: Boolean,
            hasPersistedDriveFolder: Boolean,
            trackedGroupsCount: Int
        ): Boolean = explicitCompletedFlag || hasPersistedDriveFolder || trackedGroupsCount > 0

        internal fun normalizeUiDriveSyncMode(mode: DriveSyncMode): DriveSyncMode =
            if (mode == DriveSyncMode.SCHEDULED_INTERVAL) DriveSyncMode.WHEN_CHARGING else mode

        internal fun shouldMarkAllGroupsDirtyOnUpgradeOrSetup(): Boolean = false

        internal fun shouldTriggerImmediateDriveSyncOnThemeChange(mode: DriveSyncMode): Boolean =
            mode == DriveSyncMode.LIVE_ALWAYS

        internal data class AppearanceExitPlan(
            val shouldRewriteLocalHtml: Boolean,
            val shouldQueueDriveSync: Boolean,
            val shouldTriggerImmediateDriveSync: Boolean,
            val shouldCancelAppearanceOnlySync: Boolean
        )

        internal fun planAppearanceExitAction(
            finalSignature: String,
            lastLocalHtmlSignature: String,
            lastSyncedSignature: String,
            driveSyncMode: DriveSyncMode,
            trackedGroupsCount: Int,
            syncThemeToDrive: Boolean = true,
            initialSessionDriveSignature: String? = null,
            finalDriveSignature: String = if (syncThemeToDrive) finalSignature else AppearanceConfig.DRIVE_THEME_SYNC_DISABLED_SIG
        ): AppearanceExitPlan {
            val localChanged = finalSignature != lastLocalHtmlSignature
            if (!syncThemeToDrive) {
                // Split mode OFF: Android app only — zero Drive syncs, zero Drive dirty flags.
                return AppearanceExitPlan(
                    shouldRewriteLocalHtml = localChanged,
                    shouldQueueDriveSync = false,
                    shouldTriggerImmediateDriveSync = false,
                    shouldCancelAppearanceOnlySync = true
                )
            }
            val sessionChanged = initialSessionDriveSignature == null || finalDriveSignature != initialSessionDriveSignature
            val syncedChanged = finalDriveSignature != lastSyncedSignature
            val queueDrive = sessionChanged && syncedChanged && trackedGroupsCount > 0
            val triggerImmediate = queueDrive && shouldTriggerImmediateDriveSyncOnThemeChange(driveSyncMode)
            val cancelAppearanceOnly = !syncedChanged
            return AppearanceExitPlan(
                shouldRewriteLocalHtml = localChanged,
                shouldQueueDriveSync = queueDrive,
                shouldTriggerImmediateDriveSync = triggerImmediate,
                shouldCancelAppearanceOnlySync = cancelAppearanceOnly
            )
        }

        internal fun planV87HtmlMigrationGroups(
            trackedGroups: List<String>,
            alreadyDone: Boolean
        ): Set<String> {
            // Dirty-only sync invariant: never queue all tracked groups for background upload on upgrade.
            return emptySet()
        }

        internal fun filterSyncEnabledGroups(
            candidateGroups: Collection<String>,
            configs: Map<String, TrackedGroupConfig>,
            trackedGroups: List<String> = emptyList()
        ): Set<String> {
            if (candidateGroups.isEmpty()) return emptySet()
            val result = LinkedHashSet<String>()
            for (raw in candidateGroups) {
                val canonical = NotificationParser.matchTrackedGroup(raw, trackedGroups)
                    ?: raw.trim().takeIf { it.isNotBlank() }
                    ?: continue
                val targetNorm = NotificationParser.normalizeGroupKey(canonical)
                val cfg = configs[canonical]
                    ?: if (targetNorm.isNotBlank()) {
                        configs.entries.firstOrNull {
                            NotificationParser.normalizeGroupKey(it.key) == targetNorm
                        }?.value
                    } else {
                        null
                    }
                if (cfg?.syncEnabled != false) {
                    result.add(canonical)
                }
            }
            return result
        }

        internal fun canAutoUploadGroupNow(
            mode: DriveSyncMode,
            isCharging: Boolean,
            alwaysAutoSyncImmediate: Boolean,
            isWorkerExecution: Boolean = false,
            syncEnabled: Boolean = true
        ): Boolean {
            if (!syncEnabled) return false
            if (alwaysAutoSyncImmediate) return true
            return when (mode) {
                DriveSyncMode.MANUAL_ONLY -> false
                DriveSyncMode.WHEN_CHARGING -> isCharging
                DriveSyncMode.LIVE_ALWAYS -> true
                DriveSyncMode.SCHEDULED_INTERVAL -> isWorkerExecution
            }
        }

        internal fun normalizeTombstoneGroupKey(groupName: String): String {
            return NotificationParser.normalizeGroupKey(groupName)
                .ifBlank { NotificationParser.cleanTitle(groupName).lowercase(java.util.Locale.ROOT) }
        }

        internal fun buildTombstoneContentKey(
            groupName: String,
            senderName: String,
            isFromSelf: Boolean,
            messageText: String
        ): String {
            val senderKey = if (isFromSelf) {
                "__self__"
            } else {
                NotificationParser.cleanSenderName(senderName, groupName)
                    .trimStart('~', ' ')
                    .trim()
                    .lowercase(java.util.Locale.ROOT)
            }
            val bodyKey = MessageDeduplicator.normalizeBodyForDedup(messageText).lowercase(java.util.Locale.ROOT)
            if (bodyKey.isBlank()) return ""
            return "$senderKey|$bodyKey"
        }

        internal fun buildDeletionTombstone(
            groupName: String,
            message: CapturedMessage,
            deletedAtMs: Long = System.currentTimeMillis()
        ): DeletedMessageTombstone {
            return DeletedMessageTombstone(
                groupKey = normalizeTombstoneGroupKey(groupName),
                messageId = message.id.trim(),
                contentKey = buildTombstoneContentKey(
                    groupName = groupName,
                    senderName = message.senderName,
                    isFromSelf = message.isFromSelf,
                    messageText = message.messageText
                ),
                minuteBucket = if (message.timestamp > 0L) message.timestamp / 60_000L else 0L,
                deletedAtMs = deletedAtMs
            )
        }

        internal fun matchesTombstoneSignature(
            existing: DeletedMessageTombstone,
            probe: DeletedMessageTombstone
        ): Boolean {
            if (existing.groupKey != probe.groupKey) return false
            if (existing.messageId.isNotBlank() && probe.messageId.isNotBlank() && existing.messageId == probe.messageId) {
                return true
            }
            if (existing.contentKey.isNotBlank() && probe.contentKey.isNotBlank() && existing.contentKey == probe.contentKey) {
                if (existing.minuteBucket <= 0L || probe.minuteBucket <= 0L) return true
                return kotlin.math.abs(existing.minuteBucket - probe.minuteBucket) <= TOMBSTONE_MINUTE_TOLERANCE
            }
            return false
        }

        internal fun isCandidateBlockedByTombstones(
            groupName: String,
            candidate: ExtractedMessageCandidate,
            tombstones: Collection<DeletedMessageTombstone>
        ): Boolean {
            if (tombstones.isEmpty()) return false
            val groupKey = normalizeTombstoneGroupKey(groupName)
            if (groupKey.isBlank()) return false
            val candId = MessageDeduplicator.createMessageId(
                groupName = groupName,
                senderName = candidate.senderName,
                messageText = candidate.messageText,
                timestamp = candidate.timestamp
            )
            val probe = DeletedMessageTombstone(
                groupKey = groupKey,
                messageId = candId,
                contentKey = buildTombstoneContentKey(
                    groupName = groupName,
                    senderName = candidate.senderName,
                    isFromSelf = candidate.isFromSelf,
                    messageText = candidate.messageText
                ),
                minuteBucket = if (candidate.timestamp > 0L) candidate.timestamp / 60_000L else 0L
            )
            return tombstones.any { matchesTombstoneSignature(it, probe) }
        }

        internal fun isMessageBlockedByTombstones(
            groupName: String,
            message: CapturedMessage,
            tombstones: Collection<DeletedMessageTombstone>
        ): Boolean {
            if (tombstones.isEmpty()) return false
            val probe = buildDeletionTombstone(groupName, message)
            return tombstones.any { matchesTombstoneSignature(it, probe) }
        }

        /**
         * Strict repository-level cross-group contamination gate: ensures candidate conversation
         * metadata and WhatsApp conversation JID bindings unambiguously match [canonicalGroup].
         */
        internal fun isStrictlyVerifiedCandidateGroup(
            canonicalGroup: String,
            candidate: ExtractedMessageCandidate,
            trackedGroups: List<String>,
            existingBoundGroupForConvKey: String?
        ): Boolean {
            if (NotificationParser.matchTrackedGroup(canonicalGroup, trackedGroups) != canonicalGroup) {
                return false
            }
            val verifiedTitle = candidate.verifiedConversationTitle?.takeIf { it.isNotBlank() }
            if (verifiedTitle != null &&
                NotificationParser.matchTrackedGroup(verifiedTitle, listOf(canonicalGroup)) == null
            ) {
                val atMatchesGroup = verifiedTitle.contains('@') &&
                    NotificationParser.matchTrackedGroup(verifiedTitle.substringAfterLast('@').trim(), listOf(canonicalGroup)) == canonicalGroup
                val colonMatchesGroupWithSender = verifiedTitle.contains(':') && run {
                    val left = verifiedTitle.substringBefore(':').trim()
                    val right = verifiedTitle.substringAfter(':').trim()
                    val senderClean = NotificationParser.cleanSenderName(candidate.senderName, canonicalGroup)
                    NotificationParser.matchTrackedGroup(left, listOf(canonicalGroup)) == canonicalGroup &&
                        senderClean.isNotBlank() &&
                        NotificationParser.cleanSenderName(right, canonicalGroup).equals(senderClean, ignoreCase = true)
                }
                if (!atMatchesGroup && !colonMatchesGroupWithSender) {
                    return false
                }
            }
            if (!existingBoundGroupForConvKey.isNullOrBlank() &&
                existingBoundGroupForConvKey != canonicalGroup
            ) {
                // Reject if the conversation JID is already bound to a different active tracked group.
                val boundStillTracked = NotificationParser.matchTrackedGroup(existingBoundGroupForConvKey, trackedGroups) != null
                if (boundStillTracked || verifiedTitle == null) {
                    return false
                }
            }
            return true
        }

        internal data class MoveMessagesResult(
            val updatedMessagesByGroup: Map<String, List<CapturedMessage>>,
            val movedOriginalMessages: List<CapturedMessage>,
            val movedTargetMessages: List<CapturedMessage>,
            val oldIdToNewId: Map<String, String>,
            val sourceTombstones: List<DeletedMessageTombstone>
        )

        internal fun buildMovedTargetMessage(
            original: CapturedMessage,
            targetGroup: String,
            existingTargetIds: Set<String>
        ): CapturedMessage {
            val baseId = MessageDeduplicator.createMessageId(
                groupName = targetGroup,
                senderName = original.senderName,
                messageText = original.messageText,
                timestamp = original.timestamp
            )
            var resolvedId = baseId
            var suffix = 2
            while (resolvedId in existingTargetIds) {
                resolvedId = "${baseId}_m$suffix"
                suffix++
            }
            return original.copy(
                id = resolvedId,
                groupName = targetGroup
            )
        }

        internal fun applyMoveMessagesToGroupState(
            messagesByGroup: Map<String, List<CapturedMessage>>,
            sourceGroup: String,
            targetGroup: String,
            messageIds: Set<String>,
            deletedAtMs: Long = System.currentTimeMillis()
        ): MoveMessagesResult {
            val cleanIds = messageIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            val normSource = normalizeTombstoneGroupKey(sourceGroup)
            val normTarget = normalizeTombstoneGroupKey(targetGroup)
            if (cleanIds.isEmpty() || normSource.isBlank() || normTarget.isBlank() || normSource == normTarget) {
                return MoveMessagesResult(
                    updatedMessagesByGroup = messagesByGroup,
                    movedOriginalMessages = emptyList(),
                    movedTargetMessages = emptyList(),
                    oldIdToNewId = emptyMap(),
                    sourceTombstones = emptyList()
                )
            }
            val updatedMap = messagesByGroup.toMutableMap()
            val sourceKey = updatedMap.keys.firstOrNull { normalizeTombstoneGroupKey(it) == normSource } ?: sourceGroup
            val targetKey = updatedMap.keys.firstOrNull { normalizeTombstoneGroupKey(it) == normTarget } ?: targetGroup
            val sourceList = updatedMap[sourceKey].orEmpty()
            val toMove = sourceList.filter { it.id in cleanIds }.sortedBy { it.timestamp }
            if (toMove.isEmpty()) {
                return MoveMessagesResult(
                    updatedMessagesByGroup = messagesByGroup,
                    movedOriginalMessages = emptyList(),
                    movedTargetMessages = emptyList(),
                    oldIdToNewId = emptyMap(),
                    sourceTombstones = emptyList()
                )
            }
            val remainingSource = sourceList.filterNot { it.id in cleanIds }.sortedBy { it.timestamp }
            val targetExisting = updatedMap[targetKey].orEmpty()
            val targetIds = targetExisting.mapTo(HashSet()) { it.id }
            val movedTargets = mutableListOf<CapturedMessage>()
            val idMap = LinkedHashMap<String, String>(toMove.size)
            val tombstones = mutableListOf<DeletedMessageTombstone>()
            for (orig in toMove) {
                val moved = buildMovedTargetMessage(orig, targetKey, targetIds)
                targetIds.add(moved.id)
                movedTargets.add(moved)
                idMap[orig.id] = moved.id
                tombstones.add(buildDeletionTombstone(sourceKey, orig, deletedAtMs))
            }
            val mergedTarget = MessageDeduplicator.deduplicateStoredMessages(
                (targetExisting + movedTargets).sortedBy { it.timestamp }
            )
            updatedMap[sourceKey] = remainingSource
            updatedMap[targetKey] = mergedTarget
            return MoveMessagesResult(
                updatedMessagesByGroup = updatedMap,
                movedOriginalMessages = toMove,
                movedTargetMessages = movedTargets,
                oldIdToNewId = idMap,
                sourceTombstones = tombstones
            )
        }

        internal fun computeRemainingCooldownMs(
            cooldownUntilMs: Long,
            nowMs: Long
        ): Long = (cooldownUntilMs - nowMs).coerceAtLeast(0L)

        internal fun computeRemainingCooldownSeconds(
            cooldownUntilMs: Long,
            nowMs: Long
        ): Int {
            val remainingMs = computeRemainingCooldownMs(cooldownUntilMs, nowMs)
            return if (remainingMs <= 0L) 0 else ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
        }

        internal fun computeNextCooldownUntilMs(
            nowMs: Long,
            cooldownMs: Long = HARD_SYNC_COOLDOWN_MS
        ): Long = nowMs + cooldownMs.coerceAtLeast(0L)

        internal fun clampPersistedCooldownUntilMs(
            persistedUntilMs: Long,
            nowMs: Long,
            cooldownMs: Long = HARD_SYNC_COOLDOWN_MS
        ): Long {
            if (persistedUntilMs <= nowMs) return 0L
            val maxAllowed = nowMs + cooldownMs
            return minOf(persistedUntilMs, maxAllowed)
        }

        internal fun computeCooldownDeferredDelayMs(
            requestedDelayMs: Long,
            cooldownUntilMs: Long,
            nowMs: Long
        ): Long {
            val remainingCooldown = computeRemainingCooldownMs(cooldownUntilMs, nowMs)
            return maxOf(requestedDelayMs.coerceAtLeast(0L), remainingCooldown)
        }

        internal data class SmartSyncEverythingPlan(
            val groupsToSync: List<String>,
            val skippedUpToDateGroups: List<String>,
            val disabledGroups: List<String>
        )

        internal fun computeGroupSyncSignature(
            groupName: String,
            displayName: String,
            folderName: String,
            driveLink: String,
            pinnedMessage: PinnedMessageInfo?,
            isIncognito: Boolean,
            filters: GroupFilterConfig,
            customAccentHex: String?,
            appearanceDriveSignature: String,
            messages: List<CapturedMessage>
        ): String {
            val sb = StringBuilder(256)
            sb.append(groupName).append('|')
                .append(displayName).append('|')
                .append(folderName).append('|')
                .append(driveLink.trim()).append('|')
                .append(isIncognito).append('|')
                .append(AppearanceConfig.normalizeCustomAccentHex(customAccentHex).orEmpty()).append('|')
                .append(appearanceDriveSignature).append('|')
                .append(pinnedMessage?.senderName.orEmpty()).append(':')
                .append(pinnedMessage?.messageText.orEmpty()).append('|')
                .append(filters.excludeStickers).append(',')
                .append(filters.excludeVideos).append(',')
                .append(filters.excludeAudio).append(',')
                .append(filters.excludeImages).append(',')
                .append(filters.onlyDocsAndLinks).append(',')
                .append(filters.blockedKeywords.joinToString(";")).append(',')
                .append(filters.blockedSenders.joinToString(";")).append('|')
            val ordered = messages.filterNot(HtmlGenerator::shouldExcludeMessage)
                .sortedWith(compareBy<CapturedMessage>({ it.timestamp }, { it.id }))
            sb.append(ordered.size).append('#')
            for (msg in ordered) {
                sb.append(msg.id).append('|')
                    .append(msg.timestamp).append('|')
                    .append(msg.senderName).append('|')
                    .append(msg.messageText).append('|')
                    .append(msg.isFromSelf).append('|')
                    .append(msg.isEdited).append('|')
                    .append(msg.isDeleted).append('|')
                    .append(msg.reactions.orEmpty()).append('|')
                    .append(msg.replyToSender.orEmpty()).append('|')
                    .append(msg.replyToText.orEmpty()).append('|')
                for (att in msg.attachments) {
                    sb.append(att.category.folderName).append(':')
                        .append(att.relativePath).append(':')
                        .append(att.fileName).append(':')
                        .append(att.driveFileId.orEmpty()).append(':')
                        .append(!att.thumbnailDataUri.isNullOrBlank()).append(',')
                }
                sb.append('\n')
            }
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(sb.toString().toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        internal fun planSmartSyncEverythingGroups(
            trackedGroups: List<String>,
            configs: Map<String, TrackedGroupConfig>,
            messagesByGroup: Map<String, List<CapturedMessage>>,
            driveLinksByGroup: Map<String, String>,
            pendingDirtyGroups: Set<String>,
            currentSignaturesByGroup: Map<String, String>,
            lastSyncedSignaturesByGroup: Map<String, String>,
            driveLinkerConnected: Boolean = false,
            appearanceChanged: Boolean = false
        ): SmartSyncEverythingPlan {
            val dirtyNorms = pendingDirtyGroups.map {
                NotificationParser.normalizeGroupKey(it).ifBlank { it.trim().lowercase(java.util.Locale.ROOT) }
            }.toSet()
            val toSync = mutableListOf<String>()
            val skipped = mutableListOf<String>()
            val disabled = mutableListOf<String>()

            for (groupName in trackedGroups) {
                val norm = NotificationParser.normalizeGroupKey(groupName)
                    .ifBlank { groupName.trim().lowercase(java.util.Locale.ROOT) }
                val cfg = configs[groupName]
                    ?: configs.entries.firstOrNull {
                        NotificationParser.normalizeGroupKey(it.key) == norm
                    }?.value
                if (cfg?.syncEnabled == false) {
                    disabled.add(groupName)
                    continue
                }
                val isMarkedDirty = groupName in pendingDirtyGroups || norm in dirtyNorms
                val currentSig = currentSignaturesByGroup[groupName]
                val lastSig = lastSyncedSignaturesByGroup[groupName]
                val groupMsgs = messagesByGroup[groupName].orEmpty()
                // Skip empty 0-message groups unless explicitly marked dirty, so they never trigger useless uploads.
                val signatureDrifted = if (groupMsgs.isEmpty() && !isMarkedDirty && lastSig.isNullOrBlank()) {
                    false
                } else {
                    lastSig.isNullOrBlank() || currentSig == null || currentSig != lastSig
                }
                val hasUnlinkedMedia = driveLinkerConnected && groupMsgs.any { msg ->
                    !msg.isDeleted && msg.attachments.any { it.driveFileId.isNullOrBlank() }
                }
                val missingDriveLink = driveLinkerConnected &&
                    cfg?.isIncognito != true &&
                    groupMsgs.isNotEmpty() &&
                    driveLinksByGroup[groupName].isNullOrBlank()

                if (isMarkedDirty || signatureDrifted || hasUnlinkedMedia || missingDriveLink || appearanceChanged) {
                    toSync.add(groupName)
                } else {
                    skipped.add(groupName)
                }
            }
            return SmartSyncEverythingPlan(
                groupsToSync = toSync,
                skippedUpToDateGroups = skipped,
                disabledGroups = disabled
            )
        }

        fun getInstance(context: Context): WADriveSyncRepository {
            return instance ?: synchronized(this) {
                instance ?: WADriveSyncRepository(context).also { instance = it }
            }
        }
    }
}

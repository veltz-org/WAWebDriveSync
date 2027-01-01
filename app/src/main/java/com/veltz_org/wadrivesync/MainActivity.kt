package com.veltz_org.wadrivesync

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.viewinterop.AndroidView
import com.veltz_org.wadrivesync.data.html.HtmlGenerator
import com.veltz_org.wadrivesync.service.NotificationParser
import com.veltz_org.wadrivesync.ui.AppScreen
import com.veltz_org.wadrivesync.ui.MainViewModel
import com.veltz_org.wadrivesync.ui.screens.GroupHistoryScreen
import com.veltz_org.wadrivesync.ui.screens.HtmlReaderScreen
import com.veltz_org.wadrivesync.ui.screens.MainScreen
import com.veltz_org.wadrivesync.ui.screens.SettingsScreen
import com.veltz_org.wadrivesync.ui.screens.SetupWizardScreen
import com.veltz_org.wadrivesync.ui.screens.WHATSAPP_WEB_URL
import com.veltz_org.wadrivesync.ui.screens.WhatsAppWebChromeOverlay
import com.veltz_org.wadrivesync.ui.screens.createPersistentWhatsAppWebView
import com.veltz_org.wadrivesync.ui.screens.logoutWhatsAppWeb
import com.veltz_org.wadrivesync.ui.screens.pushTrackedGroupsToWebView
import com.veltz_org.wadrivesync.ui.screens.setWhatsAppWebFitZoom
import com.veltz_org.wadrivesync.ui.screens.triggerWhatsAppWebScanNow
import com.veltz_org.wadrivesync.ui.theme.WADriveSyncTheme
import com.veltz_org.wadrivesync.util.AppPermissionState
import com.veltz_org.wadrivesync.util.PermissionHelper
import com.veltz_org.wadrivesync.util.PermissionType

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val viewModel: MainViewModel = viewModel()
            val appearanceConfig by viewModel.appearanceConfig.collectAsStateWithLifecycle()

            WADriveSyncTheme(
                themeMode = appearanceConfig.themeMode,
                accentPreset = appearanceConfig.accentPreset,
                pureBlackOled = appearanceConfig.pureBlackOled,
                customAccentHex = appearanceConfig.resolvedCustomAccentHex,
                customBackgroundHex = appearanceConfig.resolvedCustomBackgroundHex,
                customCardHex = appearanceConfig.resolvedCustomCardHex,
                customTextHex = appearanceConfig.resolvedCustomTextHex,
                density = appearanceConfig.density,
                fontScale = appearanceConfig.fontScale,
                useSystemFont = appearanceConfig.useSystemFont,
                bubbleStyle = appearanceConfig.bubbleStyle,
                timeFormat = appearanceConfig.timeFormat,
                dateFormat = appearanceConfig.dateFormat
            ) {
                val context = LocalContext.current
                val lifecycleOwner = LocalLifecycleOwner.current

                val screen by viewModel.currentScreen.collectAsStateWithLifecycle()
                val isSetupCompleted by viewModel.isSetupCompleted.collectAsStateWithLifecycle()
                val setupWizardState by viewModel.setupWizardState.collectAsStateWithLifecycle()

                // Hoist LazyListState above screen switching so MainScreen preserves scroll position
                val mainListState = rememberLazyListState()

                // Native SAF Document Tree Folder Picker launcher
                val folderPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocumentTree()
                ) { uri ->
                    if (uri != null) {
                        viewModel.onFolderSelected(uri)
                    }
                }

                var pendingExportGroupSelection by remember { mutableStateOf<Set<String>?>(null) }
                var pendingImportTargetGroup by remember { mutableStateOf<String?>(null) }

                val exportBackupLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.CreateDocument("application/json")
                ) { uri ->
                    val selectedGroups = pendingExportGroupSelection
                    pendingExportGroupSelection = null
                    if (uri != null) {
                        viewModel.exportFullBackupToUri(uri, selectedGroups) { result ->
                            result.onSuccess { summary ->
                                val label = if (summary.isPartialGroupBackup) "Group backup" else "Backup"
                                android.widget.Toast.makeText(
                                    context,
                                    "$label exported (${summary.groupCount} group(s), ${summary.messageCount} messages)",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }.onFailure { err ->
                                android.widget.Toast.makeText(
                                    context,
                                    "Backup export failed: ${err.message ?: "Unknown error"}",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                }

                val importBackupLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri ->
                    val targetGroup = pendingImportTargetGroup
                    pendingImportTargetGroup = null
                    if (uri != null) {
                        viewModel.importFullBackupFromUri(uri, targetGroup) { result ->
                            result.onSuccess { summary ->
                                val label = if (summary.isPartialGroupBackup) "Group backup" else "Backup"
                                android.widget.Toast.makeText(
                                    context,
                                    "$label restored (${summary.groupCount} group(s), ${summary.messageCount} messages)",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }.onFailure { err ->
                                android.widget.Toast.makeText(
                                    context,
                                    "Backup import failed: ${err.message ?: "Invalid backup file"}",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                }

                val notificationsPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { granted ->
                    viewModel.refreshPermissions()
                    if (!granted && !PermissionHelper.isPostNotificationsGranted(context)) {
                        runCatching {
                            context.startActivity(PermissionHelper.buildAppNotificationSettingsIntent(context))
                        }
                    }
                }

                val storagePermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { granted ->
                    viewModel.refreshPermissions()
                    if (!granted && !PermissionHelper.isStorageAccessGranted(context)) {
                        runCatching {
                            context.startActivity(
                                PermissionHelper.buildSettingsIntent(
                                    context,
                                    PermissionType.STORAGE_ACCESS
                                )
                            )
                        }
                    }
                }

                val contactsPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { granted ->
                    viewModel.refreshPermissions()
                    if (!granted && !PermissionHelper.isContactsPermissionGranted(context)) {
                        runCatching {
                            context.startActivity(
                                PermissionHelper.buildSettingsIntent(
                                    context,
                                    PermissionType.CONTACTS_ACCESS
                                )
                            )
                        }
                    }
                }

                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_START -> viewModel.setAppInForeground(true)
                            Lifecycle.Event.ON_PAUSE,
                            Lifecycle.Event.ON_STOP -> viewModel.setAppInForeground(false)
                            Lifecycle.Event.ON_RESUME -> {
                                viewModel.setAppInForeground(true)
                                viewModel.refreshPermissions()
                            }
                            else -> Unit
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        viewModel.setAppInForeground(false)
                        lifecycleOwner.lifecycle.removeObserver(observer)
                    }
                }
                LaunchedEffect(viewModel) {
                    viewModel.startMidnightRolloverWatcher()
                }

                fun handlePermissionRequest(permission: AppPermissionState) {
                    if (permission.usesRuntimeDialog && !permission.isGranted) {
                        when (permission.type) {
                            PermissionType.POST_NOTIFICATIONS_PERMISSION -> {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notificationsPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    runCatching {
                                        context.startActivity(PermissionHelper.buildAppNotificationSettingsIntent(context))
                                    }
                                }
                            }
                            PermissionType.CONTACTS_ACCESS -> {
                                contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                            }
                            else -> storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        }
                    } else {
                        runCatching {
                            context.startActivity(
                                PermissionHelper.buildSettingsIntent(context, permission.type)
                            )
                        }
                    }
                }

                val isWhatsAppWebLinked by viewModel.isWhatsAppWebLinked.collectAsStateWithLifecycle()
                val whatsAppWebActiveChat by viewModel.whatsAppWebActiveChat.collectAsStateWithLifecycle()
                val whatsAppWebStatusLabel by viewModel.whatsAppWebStatusLabel.collectAsStateWithLifecycle()
                val trackedGroupTitles by viewModel.trackedGroupTitles.collectAsStateWithLifecycle()
                val observerJs = remember(context) {
                    runCatching {
                        context.assets.open("wa_web_observer.js").bufferedReader().use { it.readText() }
                    }.getOrDefault("")
                }
                var webViewRef by remember { mutableStateOf<WebView?>(null) }
                var webDesktopFit by remember { mutableStateOf(true) }
                var webLoadProgress by remember { mutableStateOf(0) }
                var webLoadError by remember { mutableStateOf<String?>(null) }
                val latestTrackedRef = androidx.compose.runtime.rememberUpdatedState(trackedGroupTitles)
                val isActiveChatTracked = remember(whatsAppWebActiveChat, trackedGroupTitles) {
                    val active = whatsAppWebActiveChat?.trim().orEmpty()
                    active.isNotEmpty() && NotificationParser.matchTrackedGroup(active, trackedGroupTitles) != null
                }

                LaunchedEffect(trackedGroupTitles, webViewRef) {
                    pushTrackedGroupsToWebView(webViewRef, trackedGroupTitles)
                }

                DisposableEffect(lifecycleOwner, webViewRef) {
                    val webLifecycleObserver = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_RESUME -> webViewRef?.onResume()
                            Lifecycle.Event.ON_PAUSE -> webViewRef?.onPause()
                            else -> Unit
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(webLifecycleObserver)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(webLifecycleObserver)
                    }
                }

                DisposableEffect(Unit) {
                    onDispose {
                        webViewRef?.destroy()
                        webViewRef = null
                    }
                }

                val isWebScreenOpen = screen is AppScreen.WhatsAppWeb

                BackHandler(enabled = isWebScreenOpen) {
                    viewModel.navigateBackFromWhatsAppWeb()
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    if (isWebScreenOpen) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background)
                                .navigationBarsPadding()
                        ) {
                            WhatsAppWebChromeOverlay(
                                isLinked = isWhatsAppWebLinked,
                                statusLabel = if (webLoadProgress in 1..99) {
                                    "Loading WhatsApp Web ($webLoadProgress%)…"
                                } else {
                                    whatsAppWebStatusLabel
                                },
                                activeChat = whatsAppWebActiveChat,
                                isActiveChatTracked = isActiveChatTracked,
                                loadProgress = webLoadProgress,
                                loadError = webLoadError,
                                desktopFit = webDesktopFit,
                                onTrackActiveChat = {
                                    val chat = whatsAppWebActiveChat?.trim().orEmpty()
                                    if (chat.isNotEmpty()) {
                                        val added = viewModel.addTrackedGroup(
                                            name = chat,
                                            customDisplayName = null,
                                            isIncognito = false,
                                            filters = com.veltz_org.wadrivesync.data.model.GroupFilterConfig.NONE,
                                            customAccentHex = null,
                                            syncEnabled = true,
                                            obfuscateFolderName = false,
                                            mentionAlertEnabled = false
                                        )
                                        android.widget.Toast.makeText(
                                            context,
                                            if (added) "Tracking \"$chat\"" else "\"$chat\" is already tracked",
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                },
                                onToggleDesktopFit = {
                                    webDesktopFit = !webDesktopFit
                                    setWhatsAppWebFitZoom(webViewRef, webDesktopFit)
                                },
                                onScanTrackedNow = {
                                    triggerWhatsAppWebScanNow(webViewRef)
                                    android.widget.Toast.makeText(
                                        context,
                                        "Scanning tracked chats…",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                },
                                onReload = {
                                    webLoadError = null
                                    com.veltz_org.wadrivesync.ui.screens.loadWhatsAppWeb(webViewRef)
                                },
                                onBack = { viewModel.navigateBackFromWhatsAppWeb() }
                            )
                            AndroidView(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxSize(),
                                factory = { ctx ->
                                    val existing = webViewRef
                                    if (existing != null) {
                                        (existing.parent as? android.view.ViewGroup)?.removeView(existing)
                                        existing.visibility = android.view.View.VISIBLE
                                        existing.onResume()
                                        existing
                                    } else {
                                        createPersistentWhatsAppWebView(
                                            context = ctx,
                                            bridge = viewModel.webBridge,
                                            observerJs = observerJs,
                                            getTrackedTitles = { latestTrackedRef.value },
                                            onProgressChanged = { webLoadProgress = it },
                                            onErrorChanged = { webLoadError = it }
                                        ).also { webViewRef = it }
                                    }
                                },
                                update = { view ->
                                    view.visibility = android.view.View.VISIBLE
                                    view.onResume()
                                }
                            )
                        }
                    } else {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background
                        ) {
                AnimatedContent(
                    targetState = screen,
                    transitionSpec = {
                        val toMain = targetState is AppScreen.Main && initialState !is AppScreen.SetupWizard
                        if (toMain) {
                            (fadeIn(tween(190)) + slideInHorizontally(tween(220)) { -it / 6 })
                                .togetherWith(fadeOut(tween(150)) + slideOutHorizontally(tween(200)) { it / 6 })
                        } else {
                            (fadeIn(tween(190)) + slideInHorizontally(tween(220)) { it / 6 })
                                .togetherWith(fadeOut(tween(150)) + slideOutHorizontally(tween(200)) { -it / 6 })
                        }
                    },
                    label = "app_screen_transition"
                ) { current ->
                    when (current) {
                    is AppScreen.WhatsAppWeb -> Unit
                    is AppScreen.SetupWizard -> {
                        val permissions by viewModel.permissions.collectAsStateWithLifecycle()
                        val selectedFolderName by viewModel.selectedFolderName.collectAsStateWithLifecycle()
                        val webAppUrl by viewModel.webAppUrl.collectAsStateWithLifecycle()
                        BackHandler(enabled = isSetupCompleted) { viewModel.navigateBackToMain() }
                        SetupWizardScreen(
                            permissions = permissions,
                            selectedFolderName = selectedFolderName,
                            webAppUrl = webAppUrl,
                            wizardState = setupWizardState,
                            isWhatsAppWebLinked = isWhatsAppWebLinked,
                            onOpenWhatsAppWeb = viewModel::openWhatsAppWeb,
                            onAllowClick = ::handlePermissionRequest,
                            onPickDriveFolderClick = {
                                viewModel.preparePickExistingDriveFolder()
                                folderPickerLauncher.launch(null)
                            },
                            onSaveWebAppUrl = viewModel::saveWebAppUrl,
                            onVerifyWebAppUrl = viewModel::verifyAppsScriptUrl,
                            onSkipSetup = { viewModel.completeSetup() },
                            onFinishSetup = { viewModel.completeSetup() }
                        )
                    }

                    is AppScreen.Main -> {
                        val mainUiState by viewModel.mainUiState.collectAsStateWithLifecycle()
                        val onExportGroup = remember(viewModel, exportBackupLauncher) {
                            { whatsappTitle: String ->
                                val display = viewModel.groupSummaries.value
                                    .firstOrNull { it.whatsappTitle == whatsappTitle }?.displayName ?: whatsappTitle
                                pendingExportGroupSelection = setOf(whatsappTitle)
                                exportBackupLauncher.launch(
                                    com.veltz_org.wadrivesync.data.backup.FullBackupManager.defaultGroupBackupFileName(display)
                                )
                            }
                        }
                        val onImportGroup = remember(importBackupLauncher) {
                            { whatsappTitle: String ->
                                pendingImportTargetGroup = whatsappTitle
                                importBackupLauncher.launch(arrayOf("application/json", "*/*"))
                            }
                        }
                        val onOpenNotifSettings = remember(context) {
                            {
                                runCatching {
                                    context.startActivity(
                                        PermissionHelper.buildSettingsIntent(
                                            context,
                                            PermissionType.NOTIFICATION_ACCESS
                                        )
                                    )
                                }
                                Unit
                            }
                        }
                        val onOpenAccessSettings = remember(context) {
                            {
                                runCatching {
                                    context.startActivity(
                                        PermissionHelper.buildSettingsIntent(
                                            context,
                                            PermissionType.ACCESSIBILITY_SERVICE
                                        )
                                    )
                                }
                                Unit
                            }
                        }
                        val onRetryUpdate = remember(viewModel) {
                            { viewModel.checkForUpdates(silent = false) }
                        }
                        MainScreen(
                            uiState = mainUiState,
                            listState = mainListState,
                            onAddGroup = viewModel::addTrackedGroup,
                            onDismissDetectedChat = viewModel::dismissRecentObservedChatTitle,
                            onClearDetectedChats = viewModel::clearRecentObservedChatTitles,
                            onUpdateGroupSettings = viewModel::updateTrackedGroupSettings,
                            onDeleteGroupHistoryOnly = viewModel::deleteGroupHistoryOnly,
                            onDeleteEntireGroup = viewModel::deleteEntireGroup,
                            onMoveGroupUp = viewModel::moveGroupUp,
                            onMoveGroupDown = viewModel::moveGroupDown,
                            onReorderGroups = viewModel::reorderTrackedGroups,
                            onRunRetroactiveCleanup = viewModel::runRetroactiveFilterCleanup,
                            onSyncGroup = viewModel::syncGroupNow,
                            onOpenGroupHtml = viewModel::openGroupReader,
                            onOpenGroupHistory = viewModel::openGroupHistory,
                            onExportGroup = onExportGroup,
                            onImportGroup = onImportGroup,
                            onOpenIndexHtml = viewModel::openIndexReader,
                            onSyncNow = viewModel::syncAllGroupsNow,
                            onPickFolder = {
                                viewModel.preparePickExistingDriveFolder()
                                folderPickerLauncher.launch(null)
                            },
                            onOpenNotificationSettings = onOpenNotifSettings,
                            onOpenAccessibilitySettings = onOpenAccessSettings,
                            onOpenWhatsAppWeb = viewModel::openWhatsAppWeb,
                            onInstallUpdate = viewModel::startDownloadAndInstall,
                            onRetryUpdateCheck = onRetryUpdate,
                            onDismissUpdateError = viewModel::resetUpdateStatus,
                            onOpenSettings = viewModel::openSettings
                        )
                    }

                    is AppScreen.GroupHistory -> {
                        val messagesByGroup by viewModel.messagesByGroup.collectAsStateWithLifecycle()
                        val trackedGroups by viewModel.groupSummaries.collectAsStateWithLifecycle()
                        val groupMessages = remember(messagesByGroup, current.whatsappTitle) {
                            messagesByGroup[current.whatsappTitle]
                                ?: run {
                                    val targetNorm = NotificationParser.normalizeGroupKey(current.whatsappTitle)
                                    messagesByGroup.entries.firstOrNull {
                                        NotificationParser.normalizeGroupKey(it.key) == targetNorm
                                    }?.value.orEmpty()
                                }
                        }
                        BackHandler { viewModel.navigateBackToMain() }
                        GroupHistoryScreen(
                            whatsappTitle = current.whatsappTitle,
                            displayName = current.displayName,
                            groupFolderName = current.folderName,
                            isIncognito = current.isIncognito,
                            messages = groupMessages,
                            trackedGroups = trackedGroups,
                            onDeleteMessage = { msgId ->
                                viewModel.deleteCapturedMessage(current.whatsappTitle, msgId)
                            },
                            onDeleteMessages = { msgIds ->
                                viewModel.deleteCapturedMessages(current.whatsappTitle, msgIds)
                            },
                            onMoveMessagesToGroup = { targetGroup, msgIds ->
                                viewModel.moveMessagesToGroup(current.whatsappTitle, targetGroup, msgIds)
                            },
                            onOpenHtml = { viewModel.openGroupReader(current.whatsappTitle) },
                            onBack = viewModel::navigateBackToMain
                        )
                    }

                    is AppScreen.Settings -> {
                        val permissions by viewModel.permissions.collectAsStateWithLifecycle()
                        val storageAccessGranted by viewModel.storageAccessGranted.collectAsStateWithLifecycle()
                        val isListenerConnected by viewModel.isListenerConnected.collectAsStateWithLifecycle()
                        val isAccessibilityConnected by viewModel.isAccessibilityConnected.collectAsStateWithLifecycle()
                        val driveSyncMode by viewModel.driveSyncMode.collectAsStateWithLifecycle()
                        val isCharging by viewModel.isCharging.collectAsStateWithLifecycle()
                        val queuedSyncCount by viewModel.queuedSyncCount.collectAsStateWithLifecycle()
                        val diagnosticEvents by viewModel.diagnosticEvents.collectAsStateWithLifecycle()
                        val lastSeenWhatsAppTitle by viewModel.lastSeenWhatsAppTitle.collectAsStateWithLifecycle()
                        val githubToken by viewModel.githubToken.collectAsStateWithLifecycle()
                        val webAppUrl by viewModel.webAppUrl.collectAsStateWithLifecycle()
                        val trackedGroups by viewModel.groupSummaries.collectAsStateWithLifecycle()
                        val selectedFolderName by viewModel.selectedFolderName.collectAsStateWithLifecycle()
                        val driveLinkerConnected by viewModel.driveLinkerConnected.collectAsStateWithLifecycle()
                        val isSyncingFolder by viewModel.isSyncingFolder.collectAsStateWithLifecycle()
                        val syncProgress by viewModel.syncProgress.collectAsStateWithLifecycle()
                        val syncCooldownUntilMs by viewModel.syncCooldownUntilMs.collectAsStateWithLifecycle()
                        val lastSyncSummary by viewModel.lastSyncSummary.collectAsStateWithLifecycle()
                        val lastFolderSyncTime by viewModel.lastFolderSyncTime.collectAsStateWithLifecycle()
                        val updateStatus by viewModel.updateStatus.collectAsStateWithLifecycle()
                        val appsScriptUpdateAvailable by viewModel.appsScriptUpdateAvailable.collectAsStateWithLifecycle()
                        val appsScriptStatusLabel by viewModel.appsScriptStatusLabel.collectAsStateWithLifecycle()
                        val isXiaomiDevice = remember { PermissionHelper.isXiaomiOrHyperOs() }
                        BackHandler { viewModel.navigateBackToMain() }
                        SettingsScreen(
                            permissions = permissions,
                            outputDirectoryPath = viewModel.getOutputDirectoryPath(),
                            storageAccessGranted = storageAccessGranted,
                            selectedFolderName = selectedFolderName,
                            driveLinkerConnected = driveLinkerConnected,
                            lastFolderSyncTime = lastFolderSyncTime,
                            isSyncingFolder = isSyncingFolder,
                            syncProgress = syncProgress,
                            syncCooldownUntilMs = syncCooldownUntilMs,
                            lastSyncSummary = lastSyncSummary,
                            isXiaomiDevice = isXiaomiDevice,
                            currentVersionName = viewModel.currentVersionName,
                            updateStatus = updateStatus,
                            githubToken = githubToken,
                            webAppUrl = webAppUrl,
                            appsScriptUpdateAvailable = appsScriptUpdateAvailable,
                            appsScriptStatusLabel = appsScriptStatusLabel,
                            onMarkAppsScriptUpdateDone = viewModel::markAppsScriptUpdateDone,
                            isListenerConnected = isListenerConnected,
                            isAccessibilityConnected = isAccessibilityConnected,
                            isWhatsAppWebLinked = isWhatsAppWebLinked,
                            whatsAppWebStatusLabel = whatsAppWebStatusLabel,
                            onOpenWhatsAppWeb = viewModel::openWhatsAppWeb,
                            onScanWhatsAppWebNow = {
                                triggerWhatsAppWebScanNow(webViewRef)
                                android.widget.Toast.makeText(
                                    context,
                                    "Scanning tracked chats…",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            },
                            onReloadWhatsAppWeb = {
                                com.veltz_org.wadrivesync.ui.screens.loadWhatsAppWeb(webViewRef)
                                android.widget.Toast.makeText(
                                    context,
                                    "Reloading WhatsApp Web…",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            },
                            onLogoutWhatsAppWeb = {
                                logoutWhatsAppWeb(webViewRef)
                                viewModel.resetWhatsAppWebStatus()
                                android.widget.Toast.makeText(
                                    context,
                                    "Logged out of WhatsApp Web",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            },
                            driveSyncMode = driveSyncMode,
                            isCharging = isCharging,
                            queuedSyncCount = queuedSyncCount,
                            trackedGroupsCount = trackedGroups.size,
                            diagnosticEvents = diagnosticEvents,
                            lastSeenWhatsAppTitle = lastSeenWhatsAppTitle,
                            onSaveGithubToken = viewModel::saveGithubToken,
                            onSaveWebAppUrl = viewModel::saveWebAppUrl,
                            onVerifyWebAppUrl = viewModel::verifyAppsScriptUrl,
                            onSelectDriveSyncMode = viewModel::setDriveSyncMode,
                            onPermissionClick = ::handlePermissionRequest,
                            onOpenMiuiAutostart = {
                                runCatching {
                                    context.startActivity(PermissionHelper.buildMiuiAutostartIntent(context))
                                }
                            },
                            onOpenMiuiBatterySaver = {
                                runCatching {
                                    context.startActivity(PermissionHelper.buildMiuiBatterySaverIntent(context))
                                }
                            },
                            onClearDiagnostics = viewModel::clearDiagnosticEvents,
                            onShareDiagnostics = {
                                val text = viewModel.exportDiagnosticsText()
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, "WADriveSync Web Diagnostics")
                                    putExtra(Intent.EXTRA_TEXT, text)
                                }
                                runCatching {
                                    context.startActivity(Intent.createChooser(shareIntent, "Export Diagnostics Log"))
                                }
                            },
                            onPickFolder = {
                                viewModel.preparePickExistingDriveFolder()
                                folderPickerLauncher.launch(null)
                            },
                            onSyncNow = viewModel::syncAllGroupsNow,
                            onSyncAllNow = viewModel::syncAllGroupsNow,
                            onSyncSelectedGroups = viewModel::syncSelectedGroups,
                            onSetGroupSyncEnabled = viewModel::setGroupSyncEnabled,
                            onSetAllGroupsSyncEnabled = viewModel::setAllGroupsSyncEnabled,
                            onSetGroupAlwaysAutoSyncImmediate = viewModel::setGroupAlwaysAutoSyncImmediate,
                            onCheckForUpdates = { viewModel.checkForUpdates(silent = false) },
                            onInstallUpdate = viewModel::startDownloadAndInstall,
                            wizardState = setupWizardState,
                            isSetupCompleted = isSetupCompleted,
                            onRunSetupWizard = viewModel::openSetupWizard,
                            trackedGroups = trackedGroups,
                            onExportFullBackup = {
                                pendingExportGroupSelection = null
                                exportBackupLauncher.launch(
                                    com.veltz_org.wadrivesync.data.backup.FullBackupManager.defaultBackupFileName()
                                )
                            },
                            onExportSelectedGroups = { selectedTitles ->
                                pendingExportGroupSelection = selectedTitles
                                val suggestedName = if (selectedTitles.size == 1) {
                                    val title = selectedTitles.first()
                                    val display = trackedGroups.firstOrNull { it.whatsappTitle == title }?.displayName ?: title
                                    com.veltz_org.wadrivesync.data.backup.FullBackupManager.defaultGroupBackupFileName(display)
                                } else {
                                    com.veltz_org.wadrivesync.data.backup.FullBackupManager.defaultSelectedGroupsBackupFileName(selectedTitles.size)
                                }
                                exportBackupLauncher.launch(suggestedName)
                            },
                            onImportFullBackup = {
                                pendingImportTargetGroup = null
                                importBackupLauncher.launch(arrayOf("application/json", "*/*"))
                            },
                            onSaveTransferBackupToDrive = {
                                viewModel.exportTransferBackupToDriveFolder { result ->
                                    result.onSuccess { summary ->
                                        android.widget.Toast.makeText(
                                            context,
                                            "Saved transfer backup to Drive folder (${summary.groupCount} group(s), ${summary.messageCount} messages)",
                                            android.widget.Toast.LENGTH_LONG
                                        ).show()
                                    }.onFailure { err ->
                                        android.widget.Toast.makeText(
                                            context,
                                            err.message ?: "Failed to save transfer backup to Drive folder",
                                            android.widget.Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                            },
                            onImportTransferBackupFromDrive = {
                                viewModel.importTransferBackupFromDriveFolder { result ->
                                    result.onSuccess { summary ->
                                        android.widget.Toast.makeText(
                                            context,
                                            "Imported from Drive folder (${summary.groupCount} group(s), ${summary.messageCount} messages)",
                                            android.widget.Toast.LENGTH_LONG
                                        ).show()
                                    }.onFailure { err ->
                                        android.widget.Toast.makeText(
                                            context,
                                            err.message ?: "No transfer backup found in Drive folder",
                                            android.widget.Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                            },
                            appThemeMode = appearanceConfig.themeMode,
                            appAccentPreset = appearanceConfig.accentPreset,
                            pureBlackOled = appearanceConfig.pureBlackOled,
                            syncThemeToDrive = appearanceConfig.syncThemeToDrive,
                            appearanceConfig = appearanceConfig,
                            onSelectThemeMode = viewModel::setAppThemeMode,
                            onSelectAccentPreset = viewModel::setAppAccentPreset,
                            onTogglePureBlackOled = viewModel::setPureBlackOled,
                            onSelectThemeAndOled = viewModel::setThemeAndOledMode,
                            onSelectCustomAccentHex = viewModel::setCustomAccentHex,
                            onSelectColorThemePreset = viewModel::selectColorThemePreset,
                            onSetCustomColorForRole = viewModel::setCustomColorForRole,
                            onClearAllCustomColors = viewModel::clearAllCustomColors,
                            onSelectDensity = viewModel::setAppDensity,
                            onSelectFontScale = viewModel::setAppFontScale,
                            onToggleUseSystemFont = viewModel::setUseSystemFont,
                            onSelectBubbleStyle = viewModel::setAppBubbleStyle,
                            onSelectTimeFormat = viewModel::setAppTimeFormat,
                            onSelectDateFormat = viewModel::setAppDateFormat,
                            onToggleShowMediaPreviews = viewModel::setShowMediaPreviews,
                            onToggleShowLinkPreviews = viewModel::setShowLinkPreviews,
                            onUpdateCustomArchiveTitle = viewModel::setCustomArchiveTitle,
                            onResetAppearanceToDefaults = viewModel::resetAppearanceToDefaults,
                            onToggleSyncThemeToDrive = viewModel::setSyncThemeToDrive,
                            onApplyThemeToDriveNow = viewModel::applyThemeToDriveNow,
                            onExitAppearance = viewModel::commitAppearanceChangesOnExit,
                            onSetGroupCustomAccentHex = viewModel::setGroupCustomAccentHex,
                            onBack = viewModel::navigateBackToMain
                        )
                    }

                    is AppScreen.HtmlReader -> {
                        val storageAccessGranted by viewModel.storageAccessGranted.collectAsStateWithLifecycle()
                        val htmlSyncVersion by viewModel.htmlSyncVersion.collectAsStateWithLifecycle()
                        val trackedGroups by viewModel.groupSummaries.collectAsStateWithLifecycle()
                        val incognitoFolderNames = remember(trackedGroups) {
                            trackedGroups
                                .filter { it.isIncognito }
                                .flatMap { listOf(it.folderName, HtmlGenerator.sanitizeFolderName(it.whatsappTitle)) }
                                .toSet()
                        }
                        BackHandler { viewModel.navigateBackToMain() }
                        HtmlReaderScreen(
                            initialTitle = current.title,
                            initialFile = current.file,
                            indexFile = viewModel.getIndexHtmlFile(),
                            storageAccessGranted = storageAccessGranted,
                            htmlSyncVersion = htmlSyncVersion,
                            initialIsIncognito = current.isIncognito,
                            incognitoFolderNames = incognitoFolderNames,
                            appThemeMode = appearanceConfig.themeMode,
                            pureBlackOled = appearanceConfig.pureBlackOled,
                            onActiveFileChanged = viewModel::onHtmlReaderFileNavigated,
                            onSyncHtmlNow = viewModel::refreshLocalHtmlNow,
                            onBack = viewModel::navigateBackToMain
                        )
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

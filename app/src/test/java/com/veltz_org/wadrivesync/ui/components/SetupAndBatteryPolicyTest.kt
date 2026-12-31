package com.veltz_org.wadrivesync.ui.components

import com.veltz_org.wadrivesync.data.media.MediaSyncHelper
import com.veltz_org.wadrivesync.data.model.DriveSyncMode
import com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository
import com.veltz_org.wadrivesync.service.NotificationFastFilterResult
import com.veltz_org.wadrivesync.service.NotificationParser
import com.veltz_org.wadrivesync.service.WhatsAppAccessibilityService
import com.veltz_org.wadrivesync.sync.DriveLinkerScript
import com.veltz_org.wadrivesync.sync.FolderSyncManager
import com.veltz_org.wadrivesync.sync.FolderSyncWorker
import com.veltz_org.wadrivesync.ui.screens.SetupWizardStep
import com.veltz_org.wadrivesync.ui.screens.resolveInitialSetupWizardStep
import com.veltz_org.wadrivesync.ui.screens.resolveNextIncompleteWizardStep
import com.veltz_org.wadrivesync.updater.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupAndBatteryPolicyTest {

    @Test
    fun setupCompletionNeverRelaunchesForExistingOrSkippedUsers() {
        // Fresh user without flag, Drive folder, or chats -> show wizard
        assertFalse(
            WADriveSyncRepository.shouldMarkSetupCompletedForExistingUser(
                explicitCompletedFlag = false,
                hasPersistedDriveFolder = false,
                trackedGroupsCount = 0
            )
        )
        // User explicitly completed or skipped wizard -> never auto-show again
        assertTrue(
            WADriveSyncRepository.shouldMarkSetupCompletedForExistingUser(
                explicitCompletedFlag = true,
                hasPersistedDriveFolder = false,
                trackedGroupsCount = 0
            )
        )
        // Updating existing user who already configured Drive folder -> auto-mark complete
        assertTrue(
            WADriveSyncRepository.shouldMarkSetupCompletedForExistingUser(
                explicitCompletedFlag = false,
                hasPersistedDriveFolder = true,
                trackedGroupsCount = 0
            )
        )
        // Updating existing user who already tracks WhatsApp chats -> auto-mark complete
        assertTrue(
            WADriveSyncRepository.shouldMarkSetupCompletedForExistingUser(
                explicitCompletedFlag = false,
                hasPersistedDriveFolder = false,
                trackedGroupsCount = 2
            )
        )
    }

    @Test
    fun driveSyncDeferPolicyRespectsChargingAndGroupOverride() {
        assertTrue(
            WADriveSyncRepository.shouldDeferDriveSync(
                mode = DriveSyncMode.WHEN_CHARGING,
                isCharging = false,
                isManualTrigger = false,
                alwaysAutoSyncImmediate = false
            )
        )
        assertFalse(
            WADriveSyncRepository.shouldDeferDriveSync(
                mode = DriveSyncMode.WHEN_CHARGING,
                isCharging = true,
                isManualTrigger = false,
                alwaysAutoSyncImmediate = false
            )
        )
        assertFalse(
            WADriveSyncRepository.shouldDeferDriveSync(
                mode = DriveSyncMode.MANUAL_ONLY,
                isCharging = false,
                isManualTrigger = false,
                alwaysAutoSyncImmediate = true
            )
        )
    }

    @Test
    fun accessibilityServiceSkipsNonWhatsAppForegroundAppsCleanly() {
        assertFalse(WhatsAppAccessibilityService.shouldSkipForForegroundPackage("com.whatsapp"))
        assertFalse(WhatsAppAccessibilityService.shouldSkipForForegroundPackage("com.whatsapp.w4b"))
        assertFalse(
            WhatsAppAccessibilityService.shouldSkipForForegroundPackage(
                "com.google.android.inputmethod.latin"
            )
        )
        assertFalse(WhatsAppAccessibilityService.shouldSkipForForegroundPackage(null))

        assertTrue(WhatsAppAccessibilityService.shouldSkipForForegroundPackage("com.android.launcher"))
        assertTrue(WhatsAppAccessibilityService.shouldSkipForForegroundPackage("com.veltz_org.wadrivesync"))
        assertTrue(WhatsAppAccessibilityService.shouldSkipForForegroundPackage("com.instagram.android"))
    }

    @Test
    fun zeroOAuthSafAndAppsScriptWebAppValidationAreEnforced() {
        assertNull(
            DriveLinkerScript.validateWebAppUrlFormat(
                "https://script.google.com/macros/s/AKfycbxExampleDeploymentId/exec"
            )
        )
        assertNotNull(DriveLinkerScript.validateWebAppUrlFormat("http://script.google.com/macros/s/abc/exec"))
        assertNotNull(DriveLinkerScript.validateWebAppUrlFormat("https://script.google.com/home/start"))
        assertTrue(DriveLinkerScript.SCRIPT_CONTENT.contains("function doGet"))
        assertTrue(DriveLinkerScript.SCRIPT_CONTENT.contains("function findWADriveSyncRootFolder_"))
    }

    @Test
    fun groupAvatarCachingRespects24HourRefreshAndExtractsInitialsCleanly() {
        val t0 = 1_700_000_000_000L
        val avatar = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQ=="
        assertTrue(MediaSyncHelper.shouldRefreshGroupAvatar(null, 0L, nowMs = t0))
        assertTrue(MediaSyncHelper.shouldRefreshGroupAvatar("", t0, nowMs = t0 + 1_000L))
        assertTrue(MediaSyncHelper.shouldRefreshGroupAvatar(avatar, 0L, nowMs = t0))

        // Within 24h -> never decode or overwrite avatar again
        assertFalse(
            MediaSyncHelper.shouldRefreshGroupAvatar(
                avatar,
                lastUpdatedAtMs = t0,
                nowMs = t0 + MediaSyncHelper.GROUP_AVATAR_REFRESH_INTERVAL_MS - 1_000L
            )
        )
        // After 24h -> eligible for refresh on next notification
        assertTrue(
            MediaSyncHelper.shouldRefreshGroupAvatar(
                avatar,
                lastUpdatedAtMs = t0,
                nowMs = t0 + MediaSyncHelper.GROUP_AVATAR_REFRESH_INTERVAL_MS
            )
        )

        assertEquals("F", MediaSyncHelper.avatarInitialForTitle("Family"))
        assertEquals("ק", MediaSyncHelper.avatarInitialForTitle("קבוצת לימוד"))
        assertEquals("T", MediaSyncHelper.avatarInitialForTitle("Team Lunch"))
        assertEquals("M", MediaSyncHelper.avatarInitialForTitle("~ Mom"))
        assertEquals("?", MediaSyncHelper.avatarInitialForTitle("   "))
    }

    @Test
    fun upgradeAndFolderVerifyNeverQueueAllGroupsAndBatteryPolicyIsStrictlyObeyed() {
        // App upgrades, startup reconciliation, and setup completion must NEVER mark all groups dirty
        assertFalse(WADriveSyncRepository.shouldMarkAllGroupsDirtyOnUpgradeOrSetup())

        // MANUAL_ONLY blocks background auto-uploads unless per-group alwaysAutoSyncImmediate is set
        assertFalse(
            WADriveSyncRepository.canAutoUploadGroupNow(
                mode = DriveSyncMode.MANUAL_ONLY,
                isCharging = true,
                alwaysAutoSyncImmediate = false,
                isWorkerExecution = true
            )
        )
        assertTrue(
            WADriveSyncRepository.canAutoUploadGroupNow(
                mode = DriveSyncMode.MANUAL_ONLY,
                isCharging = false,
                alwaysAutoSyncImmediate = true,
                isWorkerExecution = false
            )
        )

        // WHEN_CHARGING blocks battery auto-uploads except scoped immediate groups
        assertFalse(
            WADriveSyncRepository.canAutoUploadGroupNow(
                mode = DriveSyncMode.WHEN_CHARGING,
                isCharging = false,
                alwaysAutoSyncImmediate = false,
                isWorkerExecution = true
            )
        )
        assertTrue(
            WADriveSyncRepository.canAutoUploadGroupNow(
                mode = DriveSyncMode.WHEN_CHARGING,
                isCharging = true,
                alwaysAutoSyncImmediate = false,
                isWorkerExecution = false
            )
        )

        // SCHEDULED_INTERVAL only uploads during scheduled FolderSyncWorker runs unless scoped immediate is set
        assertFalse(
            WADriveSyncRepository.canAutoUploadGroupNow(
                mode = DriveSyncMode.SCHEDULED_INTERVAL,
                isCharging = false,
                alwaysAutoSyncImmediate = false,
                isWorkerExecution = false
            )
        )
        assertTrue(
            WADriveSyncRepository.canAutoUploadGroupNow(
                mode = DriveSyncMode.SCHEDULED_INTERVAL,
                isCharging = false,
                alwaysAutoSyncImmediate = false,
                isWorkerExecution = true
            )
        )

        // Retry/worker charging constraint obeys WHEN_CHARGING unless explicitly manual
        assertTrue(
            com.veltz_org.wadrivesync.sync.FolderSyncWorker.shouldRequireChargingForRetry(
                mode = DriveSyncMode.WHEN_CHARGING,
                isManual = false
            )
        )
        assertFalse(
            com.veltz_org.wadrivesync.sync.FolderSyncWorker.shouldRequireChargingForRetry(
                mode = DriveSyncMode.WHEN_CHARGING,
                isManual = true
            )
        )
        assertFalse(
            com.veltz_org.wadrivesync.sync.FolderSyncWorker.shouldRequireChargingForRetry(
                mode = DriveSyncMode.LIVE_ALWAYS,
                isManual = false
            )
        )
    }

    @Test
    fun groupIconHashDetectionSkipsUnchangedIconsAndTriggersOnlyOnHashChange() {
        val sampleUriA = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQ=="
        val hashA = MediaSyncHelper.computeDataUriIconHash(sampleUriA)
        assertTrue(!hashA.isNullOrBlank())
        // Deterministic hashing on identical bytes -> zero disk/Drive work
        assertEquals(hashA, MediaSyncHelper.computeDataUriIconHash(sampleUriA))
        assertFalse(MediaSyncHelper.hasGroupIconHashChanged(hashA, hashA!!))

        // Different bytes -> hash changed -> save timestamped copy in Group Icons/ and sync
        val sampleUriB = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAg=="
        val hashB = MediaSyncHelper.computeDataUriIconHash(sampleUriB)!!
        assertTrue(MediaSyncHelper.hasGroupIconHashChanged(hashA, hashB))
        assertTrue(MediaSyncHelper.hasGroupIconHashChanged(null, hashA))
    }

    @Test
    fun appsScriptUrlDefaultsEmptyWithoutPersonalDeploymentIds() {
        assertEquals("", DriveLinkerScript.DEFAULT_WEB_APP_URL)
        assertTrue(DriveLinkerScript.CANONICAL_SCRIPT_VERSION.isNotBlank())
    }

    @Test
    fun v87OneTimeHtmlMigrationNeverAutoQueuesAllTrackedGroupsOnUpgrade() {
        // Dirty-only sync invariant: app upgrades must NEVER auto-queue all tracked groups for Drive upload.
        assertTrue(
            WADriveSyncRepository.planV87HtmlMigrationGroups(
                trackedGroups = listOf("Dad", "Family", "Dad "),
                alreadyDone = false
            ).isEmpty()
        )
        assertTrue(
            WADriveSyncRepository.planV87HtmlMigrationGroups(
                trackedGroups = listOf("Dad", "Family"),
                alreadyDone = true
            ).isEmpty()
        )
        assertTrue(
            WADriveSyncRepository.planV87HtmlMigrationGroups(
                trackedGroups = emptyList(),
                alreadyDone = false
            ).isEmpty()
        )
    }

    @Test
    fun legacyScheduledIntervalNormalizesToWhenChargingAndObeysBatteryPolicy() {
        assertEquals(
            DriveSyncMode.WHEN_CHARGING,
            WADriveSyncRepository.normalizeUiDriveSyncMode(DriveSyncMode.SCHEDULED_INTERVAL)
        )
        assertEquals(
            DriveSyncMode.MANUAL_ONLY,
            WADriveSyncRepository.normalizeUiDriveSyncMode(DriveSyncMode.MANUAL_ONLY)
        )
        assertEquals(
            DriveSyncMode.WHEN_CHARGING,
            WADriveSyncRepository.normalizeUiDriveSyncMode(DriveSyncMode.WHEN_CHARGING)
        )
        assertEquals(
            DriveSyncMode.LIVE_ALWAYS,
            WADriveSyncRepository.normalizeUiDriveSyncMode(DriveSyncMode.LIVE_ALWAYS)
        )
    }

    @Test
    fun autoSyncExponentialBackoffAndAvatarCheckCooldownPreventBatterySpin() {
        assertEquals(0L, WADriveSyncRepository.computeAutoSyncBackoffMs(0))
        assertEquals(60_000L, WADriveSyncRepository.computeAutoSyncBackoffMs(1))
        assertEquals(180_000L, WADriveSyncRepository.computeAutoSyncBackoffMs(2))
        assertEquals(600_000L, WADriveSyncRepository.computeAutoSyncBackoffMs(3))
        assertEquals(1_800_000L, WADriveSyncRepository.computeAutoSyncBackoffMs(4))
        assertEquals(1_800_000L, WADriveSyncRepository.computeAutoSyncBackoffMs(9))
        assertEquals(6L * 60 * 60_000L, WADriveSyncRepository.GROUP_AVATAR_CHECK_COOLDOWN_MS)
        assertEquals(750L, WADriveSyncRepository.SYNC_BURST_DEBOUNCE_MS)
        assertEquals(3_000L, WADriveSyncRepository.SYNC_DEBOUNCE_MAX_WAIT_MS)
        assertEquals(15_000L, WADriveSyncRepository.PENDING_WATCHDOG_CHARGING_MS)
        assertEquals(45_000L, WADriveSyncRepository.PENDING_WATCHDOG_BATTERY_MS)
        assertEquals(150L, WADriveSyncRepository.LOCAL_WRITE_DEBOUNCE_MS)
        assertEquals(500L, WADriveSyncRepository.LOCAL_WRITE_MAX_WAIT_MS)
        assertEquals(2L * 60 * 60_000L, WADriveSyncRepository.FILE_OBSERVER_MAX_AGE_MS)
    }

    @Test
    fun simplifiedSetupWizardResolvesInitialAndAutoAdvanceStepsCleanly() {
        // Brand-new user starts on Step 1 (Drive Folder)
        assertEquals(
            SetupWizardStep.DRIVE_FOLDER,
            resolveInitialSetupWizardStep(hasFolder = false, whatsAppWebLinked = false, batteryGranted = false)
        )
        // User who already picked a folder jumps straight to WhatsApp Web linking
        assertEquals(
            SetupWizardStep.WHATSAPP_WEB,
            resolveInitialSetupWizardStep(hasFolder = true, whatsAppWebLinked = false, batteryGranted = false)
        )
        // User with folder + WhatsApp Web linked jumps straight to Battery
        assertEquals(
            SetupWizardStep.BATTERY,
            resolveInitialSetupWizardStep(hasFolder = true, whatsAppWebLinked = true, batteryGranted = false)
        )
        // User with core steps done but no Apps Script URL yet jumps to Step 4 (Apps Script)
        assertEquals(
            SetupWizardStep.APPS_SCRIPT,
            resolveInitialSetupWizardStep(
                hasFolder = true,
                whatsAppWebLinked = true,
                batteryGranted = true,
                hasWebAppUrl = false
            )
        )
        // Re-running wizard when all 4 steps are already done starts at Step 1 for review
        assertEquals(
            SetupWizardStep.DRIVE_FOLDER,
            resolveInitialSetupWizardStep(
                hasFolder = true,
                whatsAppWebLinked = true,
                batteryGranted = true,
                hasWebAppUrl = true
            )
        )

        // Auto-advance progression through all 4 steps
        assertEquals(
            SetupWizardStep.WHATSAPP_WEB,
            resolveNextIncompleteWizardStep(
                current = SetupWizardStep.DRIVE_FOLDER,
                hasFolder = true,
                whatsAppWebLinked = false,
                batteryGranted = false,
                hasWebAppUrl = false
            )
        )
        assertEquals(
            SetupWizardStep.BATTERY,
            resolveNextIncompleteWizardStep(
                current = SetupWizardStep.WHATSAPP_WEB,
                hasFolder = true,
                whatsAppWebLinked = true,
                batteryGranted = false,
                hasWebAppUrl = false
            )
        )
        assertEquals(
            SetupWizardStep.APPS_SCRIPT,
            resolveNextIncompleteWizardStep(
                current = SetupWizardStep.BATTERY,
                hasFolder = true,
                whatsAppWebLinked = true,
                batteryGranted = true,
                hasWebAppUrl = false
            )
        )
        // All 4 done -> null (ready to finish immediately)
        assertNull(
            resolveNextIncompleteWizardStep(
                current = SetupWizardStep.BATTERY,
                hasFolder = true,
                whatsAppWebLinked = true,
                batteryGranted = true,
                hasWebAppUrl = true
            )
        )
        // If Battery granted while Folder was skipped and Web App URL already set, jumps back to Folder
        assertEquals(
            SetupWizardStep.DRIVE_FOLDER,
            resolveNextIncompleteWizardStep(
                current = SetupWizardStep.BATTERY,
                hasFolder = false,
                whatsAppWebLinked = true,
                batteryGranted = true,
                hasWebAppUrl = true
            )
        )
    }

    @Test
    fun http403PreventionStripsCrossHostAuthAndHandlesRedirectsCleanly() {
        // Token normalization strips accidental Bearer/token prefixes and mobile auto-caps
        assertEquals("ghp_abc123", AppUpdater.normalizeGithubToken("Bearer ghp_abc123"))
        assertEquals("ghp_abc123", AppUpdater.normalizeGithubToken("token Ghp_abc123\n"))
        assertEquals("github_pat_xyz", AppUpdater.normalizeGithubToken("  Github_pat_xyz  "))
        assertNull(AppUpdater.normalizeGithubToken("Bearer   "))

        // API asset requests receive Authorization + octet-stream + GitHub API version
        val apiHeaders = AppUpdater.buildDownloadRequestHeaders(
            targetUrl = "https://api.github.com/repos/veltz-org/WAdrivesync/releases/assets/12345",
            cleanToken = "ghp_secret"
        )
        assertEquals("Bearer ghp_secret", apiHeaders["Authorization"])
        assertEquals("application/octet-stream", apiHeaders["Accept"])
        assertEquals("2022-11-28", apiHeaders["X-GitHub-Api-Version"])
        assertTrue(apiHeaders["User-Agent"].orEmpty().contains("WADriveSync/"))

        // Redirected CDN hosts (S3/Azure/release-assets) NEVER receive Authorization or API headers (prevents 403!)
        val cdnHeaders = AppUpdater.buildDownloadRequestHeaders(
            targetUrl = "https://release-assets.githubusercontent.com/github-production-release-asset/123?sig=abc",
            cleanToken = "ghp_secret"
        )
        assertNull(cdnHeaders["Authorization"])
        assertNull(cdnHeaders["X-GitHub-Api-Version"])
        assertEquals("*/*", cdnHeaders["Accept"])
        assertTrue(cdnHeaders["User-Agent"].orEmpty().contains("WADriveSync/"))

        // Redirect URL resolution supports both absolute and relative Location headers
        assertEquals(
            "https://github.com/veltz-org/WAdrivesync/releases/tag/v1.0.95",
            AppUpdater.resolveRedirectUrl(
                "https://github.com/veltz-org/WAdrivesync/releases/latest",
                "/veltz-org/WAdrivesync/releases/tag/v1.0.95"
            )
        )

        // parseReleasesResponse populates fallbackDownloadUrl when using authenticated API asset URL
        val releaseJson = """
            [{
              "tag_name": "v1.0.95",
              "name": "WADriveSync v1.0.95",
              "draft": false,
              "assets": [{
                "name": "WADriveSync-v1.0.95-build95.apk",
                "url": "https://api.github.com/repos/veltz-org/WAdrivesync/releases/assets/999",
                "browser_download_url": "https://github.com/veltz-org/WAdrivesync/releases/download/v1.0.95/WADriveSync-v1.0.95-build95.apk"
              }]
            }]
        """.trimIndent()
        val parsedAuth = AppUpdater.parseReleasesResponse(
            jsonBody = releaseJson,
            currentBuild = 94,
            currentVersionName = "1.0.94",
            useAuthenticatedAssetUrl = true
        )
        assertTrue(parsedAuth.hasUpdate)
        assertEquals("https://api.github.com/repos/veltz-org/WAdrivesync/releases/assets/999", parsedAuth.downloadUrl)
        assertEquals(
            "https://github.com/veltz-org/WAdrivesync/releases/download/v1.0.95/WADriveSync-v1.0.95-build95.apk",
            parsedAuth.fallbackDownloadUrl
        )

        // Google Apps Script redirect safety: strip cross-host auth and convert POST->GET on 302/303
        assertTrue(FolderSyncManager.shouldStripAuthOnRedirect("script.google.com", "script.googleusercontent.com"))
        assertFalse(FolderSyncManager.shouldStripAuthOnRedirect("script.google.com", "script.google.com"))
        assertTrue(FolderSyncManager.shouldConvertMethodToGetOnRedirect("POST", 302))
        assertTrue(FolderSyncManager.shouldConvertMethodToGetOnRedirect("POST", 303))
        assertFalse(FolderSyncManager.shouldConvertMethodToGetOnRedirect("POST", 307))
    }

    @Test
    fun notificationFastFilterExitsBeforeParsingForNoiseAndUntrackedChats() {
        val tracked = listOf("Family", "קבוצת לימוד")

        // Non-whitelisted app -> exit immediately
        assertEquals(
            NotificationFastFilterResult.SKIP_NON_WHITELISTED_APP,
            NotificationParser.fastFilterRawNotification(
                packageName = "com.instagram.android",
                isOngoing = false,
                category = null,
                isGroupSummary = false,
                rawConversationTitle = "Family",
                rawTitle = "Family",
                rawText = "Hello",
                trackedGroups = tracked
            )
        )

        // Ongoing call / ignored category -> exit immediately
        assertEquals(
            NotificationFastFilterResult.SKIP_ONGOING_OR_CATEGORY,
            NotificationParser.fastFilterRawNotification(
                packageName = "com.whatsapp",
                isOngoing = true,
                category = "msg",
                isGroupSummary = false,
                rawConversationTitle = "Family",
                rawTitle = "Family",
                rawText = "Ongoing voice call",
                trackedGroups = tracked
            )
        )

        // Multi-chat generic bundled summary -> exit immediately
        assertEquals(
            NotificationFastFilterResult.SKIP_SYSTEM_OR_SUMMARY,
            NotificationParser.fastFilterRawNotification(
                packageName = "com.whatsapp",
                isOngoing = false,
                category = "msg",
                isGroupSummary = true,
                rawConversationTitle = null,
                rawTitle = "WhatsApp",
                rawText = "5 messages from 2 chats",
                trackedGroups = tracked
            )
        )

        // System backup notification -> exit immediately
        assertEquals(
            NotificationFastFilterResult.SKIP_SYSTEM_OR_SUMMARY,
            NotificationParser.fastFilterRawNotification(
                packageName = "com.whatsapp",
                isOngoing = false,
                category = null,
                isGroupSummary = false,
                rawConversationTitle = null,
                rawTitle = "Backing up messages",
                rawText = "42%",
                trackedGroups = tracked
            )
        )

        // Empty tracked groups -> exit immediately
        assertEquals(
            NotificationFastFilterResult.SKIP_NO_TRACKED_GROUPS,
            NotificationParser.fastFilterRawNotification(
                packageName = "com.whatsapp",
                isOngoing = false,
                category = "msg",
                isGroupSummary = false,
                rawConversationTitle = "Family",
                rawTitle = "Family",
                rawText = "Hi",
                trackedGroups = emptyList()
            )
        )

        // Untracked chat -> exit immediately without MessagingStyle/Bundle parsing
        assertEquals(
            NotificationFastFilterResult.SKIP_UNTRACKED_CHAT,
            NotificationParser.fastFilterRawNotification(
                packageName = "com.whatsapp",
                isOngoing = false,
                category = "msg",
                isGroupSummary = false,
                rawConversationTitle = "Random Promo Group",
                rawTitle = "Random Promo Group",
                rawText = "Sale!",
                trackedGroups = tracked
            )
        )

        // Tracked group with message count suffix -> PROCEED
        assertEquals(
            NotificationFastFilterResult.PROCEED,
            NotificationParser.fastFilterRawNotification(
                packageName = "com.whatsapp",
                isOngoing = false,
                category = "msg",
                isGroupSummary = false,
                rawConversationTitle = "קבוצת לימוד (3 messages)",
                rawTitle = "קבוצת לימוד",
                rawText = "שלום",
                trackedGroups = tracked
            )
        )

        // Tracked group formatted as "Sender @ Group" -> PROCEED
        assertEquals(
            NotificationFastFilterResult.PROCEED,
            NotificationParser.fastFilterRawNotification(
                packageName = "com.whatsapp.w4b",
                isOngoing = false,
                category = "msg",
                isGroupSummary = false,
                rawConversationTitle = null,
                rawTitle = "Mom @ Family",
                rawText = "Dinner at 7",
                trackedGroups = tracked
            )
        )
    }

    @Test
    fun folderSyncWorkerExponentialBackoffCapsBothNormalAndThermalRetries() {
        assertEquals(30L, FolderSyncWorker.nextRetryDelaySeconds(0, thermalPaused = false))
        assertEquals(120L, FolderSyncWorker.nextRetryDelaySeconds(1, thermalPaused = false))
        assertEquals(600L, FolderSyncWorker.nextRetryDelaySeconds(2, thermalPaused = false))
        assertNull(FolderSyncWorker.nextRetryDelaySeconds(3, thermalPaused = false))

        assertEquals(45L, FolderSyncWorker.nextRetryDelaySeconds(0, thermalPaused = true))
        assertEquals(90L, FolderSyncWorker.nextRetryDelaySeconds(1, thermalPaused = true))
        assertEquals(180L, FolderSyncWorker.nextRetryDelaySeconds(2, thermalPaused = true))
        assertEquals(360L, FolderSyncWorker.nextRetryDelaySeconds(3, thermalPaused = true))
        assertNull(FolderSyncWorker.nextRetryDelaySeconds(4, thermalPaused = true))
    }

    @Test
    fun dualSyncFailsafesEnforceMaxWaitDebounceAndChargingBatteryWatchdogDeadlines() {
        assertEquals(0L, WADriveSyncRepository.MIN_AUTO_SYNC_COOLDOWN_MS)
        assertEquals(1_000L, WADriveSyncRepository.CHARGER_CONNECT_DEBOUNCE_MS)
        assertEquals(15_000L, WADriveSyncRepository.pendingWatchdogTimeoutMs(isCharging = true))
        assertEquals(45_000L, WADriveSyncRepository.pendingWatchdogTimeoutMs(isCharging = false))

        // First queued message -> coalesces by 750ms
        assertEquals(
            750L,
            WADriveSyncRepository.computeBoundedSyncDebounceDelayMs(
                requestedDelayMs = 750L,
                firstQueuedAtMs = 1_000_000L,
                maxWaitMs = 3_000L,
                nowMs = 1_000_000L
            )
        )
        // Sustained burst at +2.6s -> capped to 400ms remaining before hard 3s max-wait deadline
        assertEquals(
            400L,
            WADriveSyncRepository.computeBoundedSyncDebounceDelayMs(
                requestedDelayMs = 750L,
                firstQueuedAtMs = 1_000_000L,
                maxWaitMs = 3_000L,
                nowMs = 1_002_600L
            )
        )
        // Burst reaches/exceeds 3s max-wait -> flushes immediately (0ms delay) even if messages keep arriving
        assertEquals(
            0L,
            WADriveSyncRepository.computeBoundedSyncDebounceDelayMs(
                requestedDelayMs = 750L,
                firstQueuedAtMs = 1_000_000L,
                maxWaitMs = 3_000L,
                nowMs = 1_003_200L
            )
        )
        // Failure backoff still honored when active
        assertEquals(
            60_000L,
            WADriveSyncRepository.computeBoundedSyncDebounceDelayMs(
                requestedDelayMs = 750L,
                firstQueuedAtMs = 1_000_000L,
                maxWaitMs = 3_000L,
                nowMs = 1_004_000L,
                backoffRemainingMs = 60_000L
            )
        )
    }

    @Test
    fun trackedGroupIndexO1FilterWizardAccessPermissionsAndPassiveContactModalBackfill() {
        val index = NotificationParser.TrackedGroupIndex.build(listOf("Mom", "קבוצת לימוד"))
        assertEquals("קבוצת לימוד", index.match("קבוצת לימוד (5 messages)"))
        assertNull(index.match("Spam Promo Group"))
        assertEquals(
            NotificationFastFilterResult.PROCEED,
            NotificationParser.fastFilterRawNotificationWithIndex(
                packageName = "com.whatsapp",
                isOngoing = false,
                category = "msg",
                isGroupSummary = false,
                rawConversationTitle = "קבוצת לימוד (2 messages)",
                rawTitle = "קבוצת לימוד",
                rawText = "שלום",
                trackedIndex = index
            )
        )
        assertEquals(
            NotificationFastFilterResult.SKIP_UNTRACKED_CHAT,
            NotificationParser.fastFilterRawNotificationWithIndex(
                packageName = "com.whatsapp",
                isOngoing = false,
                category = "msg",
                isGroupSummary = false,
                rawConversationTitle = "Untracked Deals",
                rawTitle = "Untracked Deals",
                rawText = "50% off",
                trackedIndex = index
            )
        )

        // 4-step wizard routes through WHATSAPP_WEB step whenever WhatsApp Web is not yet linked
        assertEquals(
            SetupWizardStep.WHATSAPP_WEB,
            resolveInitialSetupWizardStep(
                hasFolder = true,
                whatsAppWebLinked = false,
                batteryGranted = false,
                hasWebAppUrl = false
            )
        )
        assertEquals(
            SetupWizardStep.WHATSAPP_WEB,
            resolveNextIncompleteWizardStep(
                current = SetupWizardStep.DRIVE_FOLDER,
                hasFolder = true,
                whatsAppWebLinked = false,
                batteryGranted = false,
                hasWebAppUrl = false
            )
        )
        assertEquals(
            SetupWizardStep.BATTERY,
            resolveNextIncompleteWizardStep(
                current = SetupWizardStep.WHATSAPP_WEB,
                hasFolder = true,
                whatsAppWebLinked = true,
                batteryGranted = false,
                hasWebAppUrl = false
            )
        )

        // Passive View-Contact modal backfill matches an unenriched contact card and extracts its phone
        val extracted = WhatsAppAccessibilityService.extractContactModalNameAndPhones(
            visibleTexts = listOf("View contact", "איש קשר א מורה למדעים", "+972 50-000-0103", "Mobile", "Message"),
            unenrichedTargetNames = setOf("איש קשר א מורה למדעים", "Contact Alpha")
        )
        assertEquals("איש קשר א מורה למדעים", extracted?.first)
        assertEquals(listOf("+972 50-000-0103"), extracted?.second)
        assertNull(
            WhatsAppAccessibilityService.extractContactModalNameAndPhones(
                visibleTexts = listOf("Unrelated Person", "+972 50-000-0111"),
                unenrichedTargetNames = setOf("איש קשר א מורה למדעים")
            )
        )
    }

    @Test
    fun avatarEdgeBackdropSamplesDarkCircularRimInsteadOfWhite() {
        val size = 64
        val pixels = IntArray(size * size) { 0x00000000 }
        val cx = 31.5f
        val cy = 31.5f
        val outerR = 26f
        val innerGlyphR = 8f
        val darkTeal = 0xFF092C2E.toInt()
        val mintGlyph = 0xFF9FE3DB.toInt()
        for (y in 0 until size) {
            for (x in 0 until size) {
                val dist = kotlin.math.hypot((x - cx).toDouble(), (y - cy).toDouble()).toFloat()
                if (dist <= outerR) {
                    pixels[y * size + x] = if (dist <= innerGlyphR) mintGlyph else darkTeal
                }
            }
        }
        val bounds = MediaSyncHelper.computeOpaqueBounds(pixels, size, size)
        assertTrue("Left padding trimmed", bounds[0] in 4..7)
        assertTrue("Top padding trimmed", bounds[1] in 4..7)
        assertTrue("Right padding trimmed", bounds[2] in 56..59)
        assertTrue("Bottom padding trimmed", bounds[3] in 56..59)

        val backdrop = MediaSyncHelper.computeAvatarEdgeBackdropColor(pixels, size, size, bounds)
        val r = (backdrop ushr 16) and 0xFF
        val g = (backdrop ushr 8) and 0xFF
        val b = backdrop and 0xFF
        assertEquals(0xFF, (backdrop ushr 24) and 0xFF)
        assertTrue("Expected dark rim red channel, got $r", r in 5..20)
        assertTrue("Expected dark rim green channel, got $g", g in 35..55)
        assertTrue("Expected dark rim blue channel, got $b", b in 35..55)
    }

    @Test
    fun v104DefaultModeIsWhenChargingAndStrictlyDefersBackgroundUploadsOnBattery() {
        // Default preference resolves to WHEN_CHARGING (including null, blank, legacy "charging_only", and unknown)
        assertEquals(DriveSyncMode.WHEN_CHARGING, DriveSyncMode.fromPref(null))
        assertEquals(DriveSyncMode.WHEN_CHARGING, DriveSyncMode.fromPref(""))
        assertEquals(DriveSyncMode.WHEN_CHARGING, DriveSyncMode.fromPref("charging_only"))
        assertEquals(DriveSyncMode.WHEN_CHARGING, DriveSyncMode.fromPref("unknown_value"))

        // Event-driven charging mode defers uploads on battery and runs immediately on charger or manual Sync
        assertTrue(
            WADriveSyncRepository.shouldDeferDriveSync(
                mode = DriveSyncMode.WHEN_CHARGING,
                isCharging = false,
                isManualTrigger = false
            )
        )
        assertFalse(
            WADriveSyncRepository.shouldDeferDriveSync(
                mode = DriveSyncMode.WHEN_CHARGING,
                isCharging = true,
                isManualTrigger = false
            )
        )
        assertFalse(
            WADriveSyncRepository.shouldDeferDriveSync(
                mode = DriveSyncMode.WHEN_CHARGING,
                isCharging = false,
                isManualTrigger = true
            )
        )

        // Fast notification filter drops group summaries, missed calls, and media/count summaries before parsing
        val tracked = listOf("Family")
        assertEquals(
            NotificationFastFilterResult.SKIP_SYSTEM_OR_SUMMARY,
            NotificationParser.fastFilterRawNotification(
                packageName = "com.whatsapp",
                isOngoing = false,
                category = null,
                isGroupSummary = true,
                rawConversationTitle = "Family",
                rawTitle = "Family",
                rawText = "Hello",
                trackedGroups = tracked
            )
        )
        assertEquals(
            NotificationFastFilterResult.SKIP_ONGOING_OR_CATEGORY,
            NotificationParser.fastFilterRawNotification(
                packageName = "com.whatsapp",
                isOngoing = false,
                category = "missed_call",
                isGroupSummary = false,
                rawConversationTitle = "Family",
                rawTitle = "Family",
                rawText = "Missed voice call",
                trackedGroups = tracked
            )
        )
        assertEquals(
            NotificationFastFilterResult.SKIP_SYSTEM_OR_SUMMARY,
            NotificationParser.fastFilterRawNotification(
                packageName = "com.whatsapp",
                isOngoing = false,
                category = null,
                isGroupSummary = false,
                rawConversationTitle = null,
                rawTitle = "2 photos • Yesterday",
                rawText = "2 photos • Yesterday",
                trackedGroups = tracked
            )
        )
    }

    @Test
    fun batteryAwareCoalescingAndLiveDeletionPendingPurgeWorkCleanly() {
        // Charging keeps snappy burst coalescing; on battery coalesces longer to cut SAF/disk churn without delaying detection
        assertEquals(750L, WADriveSyncRepository.effectiveSyncBurstDebounceMs(isCharging = true))
        assertEquals(3_500L, WADriveSyncRepository.effectiveSyncBurstDebounceMs(isCharging = false))
        assertEquals(3_000L, WADriveSyncRepository.effectiveSyncMaxWaitMs(isCharging = true))
        assertEquals(12_000L, WADriveSyncRepository.effectiveSyncMaxWaitMs(isCharging = false))
        assertEquals(150L, WADriveSyncRepository.effectiveLocalWriteDebounceMs(isCharging = true))
        assertEquals(300L, WADriveSyncRepository.effectiveLocalWriteDebounceMs(isCharging = false))
        assertEquals(500L, WADriveSyncRepository.effectiveLocalWriteMaxWaitMs(isCharging = true))
        assertEquals(800L, WADriveSyncRepository.effectiveLocalWriteMaxWaitMs(isCharging = false))

        // Live deletion purges specific message IDs or cleared groups from pending_events.jsonl so deleted items never resurrect
        val sampleLines = listOf(
            """{"id":"m-1","groupName":"Family","senderName":"Mom","messageText":"Hi","timestamp":1000}""",
            """{"id":"m-2","groupName":"Family","senderName":"Dad","messageText":"Delete me","timestamp":2000}""",
            """{"id":"m-3","groupName":"Work","senderName":"Boss","messageText":"Keep me","timestamp":3000}"""
        )
        val (afterMsgDelete, removedMsg) = com.veltz_org.wadrivesync.data.html.HtmlStorageWriter.filterPendingEventLines(
            rawLines = sampleLines.asSequence(),
            messageId = "m-2"
        )
        assertTrue(removedMsg)
        assertEquals(2, afterMsgDelete.size)
        assertTrue(afterMsgDelete.none { it.contains("\"m-2\"") })
        assertTrue(afterMsgDelete.any { it.contains("\"m-1\"") })
        assertTrue(afterMsgDelete.any { it.contains("\"m-3\"") })

        val (afterGroupClear, removedGroup) = com.veltz_org.wadrivesync.data.html.HtmlStorageWriter.filterPendingEventLines(
            rawLines = sampleLines.asSequence(),
            groupMatcher = { it.equals("Family", ignoreCase = true) }
        )
        assertTrue(removedGroup)
        assertEquals(1, afterGroupClear.size)
        assertTrue(afterGroupClear.first().contains("\"Work\""))
    }

    @Test
    fun setupWizardIsHiddenInSettingsAfterCompletionAndDriveIconsFolderSyncIsDisabled() {
        // 1. Setup Wizard card is shown in Settings only before completion, hidden afterward
        assertTrue(com.veltz_org.wadrivesync.ui.screens.shouldShowSetupWizardInSettings(isSetupCompleted = false))
        assertFalse(com.veltz_org.wadrivesync.ui.screens.shouldShowSetupWizardInSettings(isSetupCompleted = true))

        // 2. Drive sync media folders NEVER include "Group Icons"
        val syncedFolders = FolderSyncManager.syncMediaFolderNames()
        assertFalse(
            "Group Icons must never be created or synced to Google Drive",
            syncedFolders.any {
                it.equals(com.veltz_org.wadrivesync.data.html.HtmlStorageWriter.GROUP_ICONS_FOLDER_NAME, ignoreCase = true)
            }
        )
        assertEquals(com.veltz_org.wadrivesync.data.model.MediaCategory.ALL_FOLDER_NAMES, syncedFolders)

        // 3. index.html always renders clean circular initial avatars (no distorted bitmap <img>)
        val indexHtml = com.veltz_org.wadrivesync.data.html.HtmlGenerator.generateIndexHtml(
            groups = listOf(
                com.veltz_org.wadrivesync.data.model.TrackedGroupSummary(
                    name = "Team Chat",
                    displayName = "Team Chat",
                    folderName = "Team Chat",
                    messageCount = 2,
                    lastMessage = null,
                    avatarDataUri = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQ=="
                )
            ),
            zoneId = java.time.ZoneOffset.UTC
        )
        assertTrue(indexHtml.contains("class=\"group-avatar group-avatar-fallback\""))
        assertTrue(indexHtml.contains(">T</span>"))
        assertFalse(indexHtml.contains("group-avatar-img"))
    }

    @Test
    fun repoAssetsScriptDocsAndLogRedactionContainZeroPersonalInfo() {
        val repoRoot = listOf(java.io.File("."), java.io.File(".."))
            .firstOrNull { java.io.File(it, "app/src/main/assets/${com.veltz_org.wadrivesync.sync.DriveLinkerScript.FILE_NAME}").exists() }
        assertTrue("Expected repository root to be discoverable for PII regression audit", repoRoot != null)
        val root = repoRoot!!

        val filesToAudit = mutableListOf<java.io.File>()
        listOf("PRIVACY.md", "README.md", "app/src/main/assets/${com.veltz_org.wadrivesync.sync.DriveLinkerScript.FILE_NAME}")
            .map { java.io.File(root, it) }
            .filter { it.exists() && it.isFile }
            .forEach { filesToAudit.add(it) }
        java.io.File(root, "app/src/main/java").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { filesToAudit.add(it) }

        val personalEmailRegex = Regex("""[A-Za-z0-9._%+-]+@(?:gmail|yahoo|outlook|hotmail|icloud)\.com""", RegexOption.IGNORE_CASE)
        val hardcodedExecUrlRegex = Regex("""https://script\.google\.com/macros/s/[A-Za-z0-9_-]{18,}/exec""")
        val hardcodedDriveFolderRegex = Regex("""https://drive\.google\.com/drive/folders/[A-Za-z0-9_-]{18,}""")

        for (file in filesToAudit) {
            val content = file.readText(Charsets.UTF_8)
            assertFalse(
                "Personal email found in ${file.path}",
                personalEmailRegex.containsMatchIn(content)
            )
            assertFalse(
                "Hardcoded Apps Script deployment URL found in ${file.path}",
                hardcodedExecUrlRegex.containsMatchIn(content)
            )
            assertFalse(
                "Hardcoded personal Drive folder URL found in ${file.path}",
                hardcodedDriveFolderRegex.containsMatchIn(content)
            )
        }

        // Sensitive log redaction strips both phone numbers and emails before logging
        val sanitized = NotificationParser.redactSensitiveForLog(
            "Sync error for user.sample@example.org (+972 50-000-0101 / 050-000-0102)"
        )
        assertFalse(sanitized.contains("user.sample@example.org"))
        assertFalse(sanitized.contains("50-000-0101"))
        assertFalse(sanitized.contains("050-000-0102"))
        assertTrue(sanitized.contains("[redacted-email]"))
        assertTrue(sanitized.contains("[redacted-phone]"))
    }

    @Test
    fun appearanceSettingsPositionAndDeferredSyncOnExitPlanAreEnforced() {
        // 1) Appearance section is NOT first in Settings — it sits lower, below Backup & Capture
        val order = com.veltz_org.wadrivesync.ui.screens.settingsRootSectionOrder()
        val backupIdx = order.indexOf("BACKUP & VIEWER")
        val captureIdx = order.indexOf("CAPTURE & DATA")
        val appearanceIdx = order.indexOf("APPEARANCE")
        assertTrue(backupIdx >= 0 && captureIdx > backupIdx)
        assertTrue(appearanceIdx > captureIdx)
        assertTrue(appearanceIdx > 0)

        // 2) Split mode OFF: changing Appearance triggers ZERO Drive syncs or dirty flags (default syncThemeToDrive = true)
        val defaultConfig = com.veltz_org.wadrivesync.data.model.AppearanceConfig()
        assertTrue(defaultConfig.syncThemeToDrive)

        val initialConfig = com.veltz_org.wadrivesync.data.model.AppearanceConfig(
            themeMode = com.veltz_org.wadrivesync.data.model.AppThemeMode.SYSTEM,
            accentPreset = com.veltz_org.wadrivesync.data.model.AppAccentPreset.DEFAULT,
            pureBlackOled = false,
            syncThemeToDrive = false
        )
        val updatedLocalOnlyConfig = com.veltz_org.wadrivesync.data.model.AppearanceConfig(
            themeMode = com.veltz_org.wadrivesync.data.model.AppThemeMode.DARK,
            accentPreset = com.veltz_org.wadrivesync.data.model.AppAccentPreset.WHATSAPP,
            pureBlackOled = true,
            syncThemeToDrive = false
        )
        assertEquals(
            com.veltz_org.wadrivesync.data.model.AppAccentPreset.WHATSAPP,
            updatedLocalOnlyConfig.accentPreset
        )

        val splitOffChangedPlan = WADriveSyncRepository.planAppearanceExitAction(
            finalSignature = updatedLocalOnlyConfig.toSignature(),
            lastLocalHtmlSignature = initialConfig.toSignature(),
            lastSyncedSignature = initialConfig.toDriveSignature(),
            driveSyncMode = DriveSyncMode.LIVE_ALWAYS,
            trackedGroupsCount = 3,
            syncThemeToDrive = false,
            initialSessionDriveSignature = initialConfig.toDriveSignature(),
            finalDriveSignature = updatedLocalOnlyConfig.toDriveSignature()
        )
        assertTrue(splitOffChangedPlan.shouldRewriteLocalHtml)
        assertFalse(splitOffChangedPlan.shouldQueueDriveSync)
        assertFalse(splitOffChangedPlan.shouldTriggerImmediateDriveSync)
        assertTrue(splitOffChangedPlan.shouldCancelAppearanceOnlySync)

        // 3) Split mode ON: unchanged session triggers zero Drive work even if options were toggled back
        val initialDriveOnConfig = initialConfig.copy(syncThemeToDrive = true)
        val updatedDriveOnConfig = updatedLocalOnlyConfig.copy(syncThemeToDrive = true)
        val initialSig = initialDriveOnConfig.toSignature()
        val updatedSig = updatedDriveOnConfig.toSignature()

        val unchangedPlan = WADriveSyncRepository.planAppearanceExitAction(
            finalSignature = initialSig,
            lastLocalHtmlSignature = initialSig,
            lastSyncedSignature = initialSig,
            driveSyncMode = DriveSyncMode.LIVE_ALWAYS,
            trackedGroupsCount = 3,
            syncThemeToDrive = true,
            initialSessionDriveSignature = initialSig,
            finalDriveSignature = initialSig
        )
        assertFalse(unchangedPlan.shouldRewriteLocalHtml)
        assertFalse(unchangedPlan.shouldQueueDriveSync)
        assertFalse(unchangedPlan.shouldTriggerImmediateDriveSync)

        // 4) Split mode ON: changing Appearance and leaving in LIVE_ALWAYS rebuilds HTML once & triggers ONE Drive sync
        val liveChangedPlan = WADriveSyncRepository.planAppearanceExitAction(
            finalSignature = updatedSig,
            lastLocalHtmlSignature = initialSig,
            lastSyncedSignature = initialSig,
            driveSyncMode = DriveSyncMode.LIVE_ALWAYS,
            trackedGroupsCount = 3,
            syncThemeToDrive = true,
            initialSessionDriveSignature = initialSig,
            finalDriveSignature = updatedSig
        )
        assertTrue(liveChangedPlan.shouldRewriteLocalHtml)
        assertTrue(liveChangedPlan.shouldQueueDriveSync)
        assertTrue(liveChangedPlan.shouldTriggerImmediateDriveSync)
        assertFalse(liveChangedPlan.shouldCancelAppearanceOnlySync)

        // 5) Turning Sync Theme to Drive from OFF -> ON triggers ONE Drive sync on exit
        val turnedOnPlan = WADriveSyncRepository.planAppearanceExitAction(
            finalSignature = updatedSig,
            lastLocalHtmlSignature = updatedSig,
            lastSyncedSignature = com.veltz_org.wadrivesync.data.model.AppearanceConfig.DRIVE_THEME_SYNC_DISABLED_SIG,
            driveSyncMode = DriveSyncMode.LIVE_ALWAYS,
            trackedGroupsCount = 3,
            syncThemeToDrive = true,
            initialSessionDriveSignature = com.veltz_org.wadrivesync.data.model.AppearanceConfig.DRIVE_THEME_SYNC_DISABLED_SIG,
            finalDriveSignature = updatedSig
        )
        assertFalse(turnedOnPlan.shouldRewriteLocalHtml)
        assertTrue(turnedOnPlan.shouldQueueDriveSync)
        assertTrue(turnedOnPlan.shouldTriggerImmediateDriveSync)

        // 6) Split mode ON in WHEN_CHARGING / MANUAL_ONLY updates local HTML once, does NOT force immediate Drive upload
        val chargingChangedPlan = WADriveSyncRepository.planAppearanceExitAction(
            finalSignature = updatedSig,
            lastLocalHtmlSignature = initialSig,
            lastSyncedSignature = initialSig,
            driveSyncMode = DriveSyncMode.WHEN_CHARGING,
            trackedGroupsCount = 3,
            syncThemeToDrive = true,
            initialSessionDriveSignature = initialSig,
            finalDriveSignature = updatedSig
        )
        assertTrue(chargingChangedPlan.shouldRewriteLocalHtml)
        assertTrue(chargingChangedPlan.shouldQueueDriveSync)
        assertFalse(chargingChangedPlan.shouldTriggerImmediateDriveSync)

        val manualChangedPlan = WADriveSyncRepository.planAppearanceExitAction(
            finalSignature = updatedSig,
            lastLocalHtmlSignature = initialSig,
            lastSyncedSignature = initialSig,
            driveSyncMode = DriveSyncMode.MANUAL_ONLY,
            trackedGroupsCount = 3,
            syncThemeToDrive = true,
            initialSessionDriveSignature = initialSig,
            finalDriveSignature = updatedSig
        )
        assertTrue(manualChangedPlan.shouldRewriteLocalHtml)
        assertTrue(manualChangedPlan.shouldQueueDriveSync)
        assertFalse(manualChangedPlan.shouldTriggerImmediateDriveSync)

        // 7) Reverting back to lastSyncedSignature before syncing cancels pending appearance-only sync
        val revertedPlan = WADriveSyncRepository.planAppearanceExitAction(
            finalSignature = initialSig,
            lastLocalHtmlSignature = updatedSig,
            lastSyncedSignature = initialSig,
            driveSyncMode = DriveSyncMode.LIVE_ALWAYS,
            trackedGroupsCount = 3,
            syncThemeToDrive = true,
            initialSessionDriveSignature = updatedSig,
            finalDriveSignature = initialSig
        )
        assertTrue(revertedPlan.shouldRewriteLocalHtml)
        assertFalse(revertedPlan.shouldQueueDriveSync)
        assertFalse(revertedPlan.shouldTriggerImmediateDriveSync)
        assertTrue(revertedPlan.shouldCancelAppearanceOnlySync)
    }

    @Test
    fun viewOnceTransitionLinkPreviewDedupAndCrashLoggerFormatWork() {
        val ts = 1_764_430_000_000L
        val existing = listOf(
            com.veltz_org.wadrivesync.data.model.CapturedMessage(
                id = "vo_1",
                groupName = "Mom",
                senderName = "You",
                messageText = "View once video",
                timestamp = ts,
                sourcePackage = "com.whatsapp",
                isFromSelf = true
            ),
            com.veltz_org.wadrivesync.data.model.CapturedMessage(
                id = "lp_1",
                groupName = "Class",
                senderName = "Teacher",
                messageText = "Fundraiser form | https://docs.google.com/spreadsheets/d/abc123",
                timestamp = ts + 10_000L,
                sourcePackage = "com.whatsapp"
            )
        )
        val merged = com.veltz_org.wadrivesync.service.MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(
                com.veltz_org.wadrivesync.service.ExtractedMessageCandidate(
                    groupName = "Mom",
                    senderName = "You",
                    messageText = "View once video (Opened)",
                    timestamp = ts + 5_000L,
                    sourcePackage = "com.whatsapp",
                    isFromSelf = true,
                    hasExactMessageTimestamp = true
                ),
                com.veltz_org.wadrivesync.service.ExtractedMessageCandidate(
                    groupName = "Class",
                    senderName = "Teacher",
                    messageText = "Fundraiser form docs.google.com",
                    timestamp = ts + 10_500L,
                    sourcePackage = "com.whatsapp",
                    hasExactMessageTimestamp = true
                )
            ),
            existingMessages = existing
        )
        assertEquals(0, merged.newlyInserted.size)
        assertEquals("View once video (Opened)", merged.mergedExisting[0].messageText)
        assertTrue(merged.mergedExisting[1].messageText.contains("https://docs.google.com/spreadsheets/d/abc123"))

        val crashFormatted = com.veltz_org.wadrivesync.util.CrashLogger.formatEntry(
            level = "CRASH",
            tag = "main",
            detail = "Test error for user.sample@example.org",
            throwable = IllegalStateException("boom"),
            timestampMs = ts
        )
        assertTrue(crashFormatted.contains("[CRASH]"))
        assertTrue(crashFormatted.contains("IllegalStateException: boom"))
        assertFalse(crashFormatted.contains("user.sample@example.org"))
    }
}

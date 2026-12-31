package com.veltz_org.wadrivesync.sync

import android.os.PowerManager
import com.veltz_org.wadrivesync.data.html.HtmlThemeColors
import com.veltz_org.wadrivesync.data.media.MediaSyncHelper
import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.data.model.DriveSyncMode
import com.veltz_org.wadrivesync.data.model.MessageDetectionMode
import com.veltz_org.wadrivesync.data.model.TrackedGroupSummary
import com.veltz_org.wadrivesync.data.model.countMessagesForLocalDate
import com.veltz_org.wadrivesync.sync.FolderSyncManager.SyncAbortReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class FolderSyncManagerTest {

    @Test
    fun detectsActiveDriveLinksAndExtractsRewrittenUrlsAcrossAttributeOrderings() {
        val unlinkedIndex = """
            <a class="group-card" href="#" target="_top" rel="noopener" data-drive-path="Family/messages.html" data-group-folder="Family">Family</a>
        """.trimIndent()
        assertFalse(FolderSyncManager.hasActiveDriveLinksInIndexHtml(unlinkedIndex))
        assertTrue(FolderSyncManager.extractDriveLinksFromHtml(unlinkedIndex).isEmpty())

        val linkedIndex = """
            <a class="group-card" href="https://drive.google.com/file/d/MSG_ID_1/view" target="_top" rel="noopener" data-drive-path="Tom &amp; Jerry/messages.html">Tom</a>
            <a class="group-card" data-drive-path="Second/messages.html" href='https://drive.google.com/file/d/MSG_ID_2/view'>Second</a>
            <a class="group-card" href="https://drive.google.com/drive/search?q=%22foo%22" data-drive-path="Ignored/messages.html">Ignored</a>
        """.trimIndent()
        assertTrue(FolderSyncManager.hasActiveDriveLinksInIndexHtml(linkedIndex))

        val extracted = FolderSyncManager.extractDriveLinksFromHtml(linkedIndex)
        assertEquals(
            mapOf(
                "Tom & Jerry/messages.html" to "https://drive.google.com/file/d/MSG_ID_1/view",
                "Second/messages.html" to "https://drive.google.com/file/d/MSG_ID_2/view"
            ),
            extracted
        )

        val linkedMessages = """
            <a class="back-link" href="https://drive.google.com/file/d/INDEX_ID/view" target="_top" rel="noopener" data-drive-path="index.html">&larr; All Groups</a>
            <a class="media-btn wa-voice-play-btn" href="https://drive.google.com/file/d/VM_ID/view" data-drive-path="Family/Voicemails/PTT_1.opus">▶</a>
            <a class="media-btn" href="https://drive.google.com/file/d/IMG_ID/view" data-drive-path="Family/Images/IMG_1.jpg">Open File</a>
            <a class="media-folder-btn" data-drive-path="Family/Images" href="https://drive.google.com/drive/folders/FOLDER_ID">File Location</a>
        """.trimIndent()
        val msgExtracted = FolderSyncManager.extractDriveLinksFromHtml(linkedMessages)
        assertEquals("https://drive.google.com/file/d/INDEX_ID/view", msgExtracted["index.html"])
        assertEquals("https://drive.google.com/file/d/VM_ID/view", msgExtracted["Family/Voicemails/PTT_1.opus"])
        assertEquals("https://drive.google.com/file/d/IMG_ID/view", msgExtracted["Family/Images/IMG_1.jpg"])
        assertEquals("https://drive.google.com/drive/folders/FOLDER_ID", msgExtracted["Family/Images"])

        assertEquals(
            "1AbCdEfGhIjKlMnOpQrStUvWxYz12345",
            FolderSyncManager.extractDriveFileIdFromUrl("https://drive.google.com/file/d/1AbCdEfGhIjKlMnOpQrStUvWxYz12345/view")
        )
        assertEquals(
            "1AbCdEfGhIjKlMnOpQrStUvWxYz12345",
            FolderSyncManager.extractDriveFileIdFromDocumentId("acc=1;doc=1AbCdEfGhIjKlMnOpQrStUvWxYz12345")
        )
        assertEquals(null, FolderSyncManager.extractDriveFileIdFromDocumentId("acc=1;doc=encoded=opaqueBlob"))

        val (parsedIds, parsedLinks) = FolderSyncManager.parseWebAppLinksResponse(
            """{"ok":true,"fileIds":{"Mom/Voicemails/vm1.opus":"1AbCdEfGhIjKlMnOpQrStUvWxYz12345"},"links":{"Mom/Voicemails":"https://drive.google.com/drive/folders/FOLDER_99"}}"""
        )
        assertEquals("1AbCdEfGhIjKlMnOpQrStUvWxYz12345", parsedIds["Mom/Voicemails/vm1.opus"])
        assertEquals(
            "https://drive.google.com/file/d/1AbCdEfGhIjKlMnOpQrStUvWxYz12345/view",
            parsedLinks["Mom/Voicemails/vm1.opus"]
        )
        assertEquals("https://drive.google.com/drive/folders/FOLDER_99", parsedLinks["Mom/Voicemails"])

        val (htmlIds, htmlLinks) = FolderSyncManager.parseWebAppLinksResponse("<html><body>Sign in</body></html>")
        assertTrue(htmlIds.isEmpty())
        assertTrue(htmlLinks.isEmpty())

        val appsScript = DriveLinkerScript.SCRIPT_CONTENT
        assertTrue(appsScript.contains("normalizeDriveMatchKey_"))
        assertTrue(appsScript.contains("indexOf('href=\"#\"') !== -1"))
        assertTrue(appsScript.contains("indexOf(\"href='#'\") !== -1"))
        assertTrue(appsScript.contains("PropertiesService.getScriptProperties()"))
        assertTrue(appsScript.contains("getWebAppGroupView"))
        assertTrue(appsScript.contains("getWebAppIndexView"))
        assertTrue(appsScript.contains("getChunkedCache_"))
        assertTrue(appsScript.contains("lastUpdatedMs"))
        val indexRewriteFn = appsScript.substringAfter("function rewriteIndexCardsForWebApp_").substringBefore("function rewriteBackLinksForWebApp_")
        assertFalse(indexRewriteFn.contains("target=\"_top\""))
        assertFalse(appsScript.contains("rewriteTelLinksForIframe_"))
        assertTrue(appsScript.contains("wa_view_v17:"))
        assertTrue(appsScript.contains("UNLINKED_HTML_CACHE_TTL_SEC"))
        assertTrue(appsScript.contains("Drive.Files.list"))
        assertTrue(appsScript.contains("listChildrenForParentsFast_"))
        assertTrue(appsScript.contains("indexTreeFastWithDriveApi_"))
        assertTrue(appsScript.contains("fields: 'nextPageToken,files(id,name,mimeType,parents,modifiedTime)'"))
        assertTrue(appsScript.contains("requestedGroupsRaw"))
        assertTrue(appsScript.contains("overflow-wrap:anywhere"))
        assertTrue(FolderSyncManager.MAX_PARALLEL_GROUP_SYNCS in 3..4)
        assertTrue(FolderSyncManager.MAX_PARALLEL_MEDIA_UPLOADS in 2..4)
        // Incremental sync keeps verified unique-dir cache within 10-min TTL; full sync always refreshes
        assertFalse(
            FolderSyncManager.shouldClearVerifiedUniqueDirCache(
                isFullSync = false,
                nowMs = 1_000_000L,
                lastResetMs = 950_000L
            )
        )
        assertTrue(
            FolderSyncManager.shouldClearVerifiedUniqueDirCache(
                isFullSync = true,
                nowMs = 1_000_000L,
                lastResetMs = 999_000L
            )
        )
        assertTrue(
            FolderSyncManager.shouldClearVerifiedUniqueDirCache(
                isFullSync = false,
                nowMs = 1_000_000L + FolderSyncManager.DIR_VERIFICATION_TTL_MS,
                lastResetMs = 1_000_000L
            )
        )
    }

    @Test
    fun driveSyncModeFromPrefDefaultsAndParsesKnownModes() {
        assertEquals(DriveSyncMode.WHEN_CHARGING, DriveSyncMode.fromPref(null))
        assertEquals(DriveSyncMode.WHEN_CHARGING, DriveSyncMode.fromPref(""))
        assertEquals(DriveSyncMode.WHEN_CHARGING, DriveSyncMode.fromPref("when_charging"))
        assertEquals(DriveSyncMode.WHEN_CHARGING, DriveSyncMode.fromPref("charging_only"))
        assertEquals(DriveSyncMode.EVERY_5_MINUTES, DriveSyncMode.fromPref("every_5_minutes"))
        assertEquals(DriveSyncMode.LIVE_ALWAYS, DriveSyncMode.fromPref("live_always"))
        assertEquals(DriveSyncMode.WHEN_CHARGING, DriveSyncMode.fromPref("unknown_mode"))
    }

    @Test
    fun safRetryFailsafeInvalidatesStaleCacheReResolvesOnceAndRetries() {
        var invalidations = 0
        var attempts = 0
        // 1) Stale cached URI fails first attempt -> clears cache, re-resolves once, succeeds on retry
        val recovered = FolderSyncManager.executeSafWriteWithSingleRetry(
            onInvalidateCache = { invalidations++ },
            attemptWrite = { isRetry ->
                attempts++
                isRetry
            }
        )
        assertTrue(recovered)
        assertEquals(1, invalidations)
        assertEquals(2, attempts)

        // 2) Healthy cached URI succeeds immediately without invalidating or retrying
        invalidations = 0
        attempts = 0
        val immediateOk = FolderSyncManager.executeSafWriteWithSingleRetry(
            onInvalidateCache = { invalidations++ },
            attemptWrite = {
                attempts++
                true
            }
        )
        assertTrue(immediateOk)
        assertEquals(0, invalidations)
        assertEquals(1, attempts)

        // 3) Persistent failure tries at most twice (never infinite loop)
        invalidations = 0
        attempts = 0
        val failed = FolderSyncManager.executeSafWriteWithSingleRetry(
            onInvalidateCache = { invalidations++ },
            attemptWrite = {
                attempts++
                false
            }
        )
        assertFalse(failed)
        assertEquals(1, invalidations)
        assertEquals(2, attempts)
    }

    @Test
    fun retryBackoffScheduleAndThermalGuardThresholdMatchSpec() {
        assertEquals(30L, FolderSyncWorker.nextRetryDelaySeconds(0))
        assertEquals(120L, FolderSyncWorker.nextRetryDelaySeconds(1))
        assertEquals(600L, FolderSyncWorker.nextRetryDelaySeconds(2))
        assertNull(FolderSyncWorker.nextRetryDelaySeconds(3))

        assertFalse(MediaSyncHelper.isThermalStatusThrottled(PowerManager.THERMAL_STATUS_NONE, android.os.Build.VERSION_CODES.Q))
        assertFalse(MediaSyncHelper.isThermalStatusThrottled(PowerManager.THERMAL_STATUS_LIGHT, android.os.Build.VERSION_CODES.Q))
        assertTrue(MediaSyncHelper.isThermalStatusThrottled(PowerManager.THERMAL_STATUS_MODERATE, android.os.Build.VERSION_CODES.Q))
        assertTrue(MediaSyncHelper.isThermalStatusThrottled(PowerManager.THERMAL_STATUS_SEVERE, android.os.Build.VERSION_CODES.Q))
    }

    @Test
    fun syncWhenChargingDefersAllNonManualUploadsWhileUnplugged() {
        val repoCompanion = com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository
        assertTrue(repoCompanion.shouldDeferDriveSync(DriveSyncMode.WHEN_CHARGING, isCharging = false, isManualTrigger = false))
        assertFalse(repoCompanion.shouldDeferDriveSync(DriveSyncMode.WHEN_CHARGING, isCharging = true, isManualTrigger = false))
        assertFalse(repoCompanion.shouldDeferDriveSync(DriveSyncMode.WHEN_CHARGING, isCharging = false, isManualTrigger = true))
        assertFalse(
            repoCompanion.shouldDeferDriveSync(
                DriveSyncMode.WHEN_CHARGING,
                isCharging = false,
                isManualTrigger = false,
                alwaysAutoSyncImmediate = true
            )
        )
        assertFalse(repoCompanion.shouldDeferDriveSync(DriveSyncMode.EVERY_5_MINUTES, isCharging = false, isManualTrigger = false))
        assertFalse(repoCompanion.shouldDeferDriveSync(DriveSyncMode.LIVE_ALWAYS, isCharging = false, isManualTrigger = false))
    }

    @Test
    fun appsScriptCachesResolveLinksJsonEndpointAndRespectsRefreshFlag() {
        val script = DriveLinkerScript.SCRIPT_CONTENT
        assertTrue(script.contains("LINKS_CACHE_PREFIX"))
        assertTrue(script.contains("LINKS_CACHE_TTL_SEC"))
        assertTrue(script.contains("params.refresh === '1'"))
    }

    @Test
    fun modeRespectsUserSettingWithoutSilentChargingOverride() {
        assertEquals(DriveSyncMode.WHEN_CHARGING, DriveSyncMode.resolveEffective(DriveSyncMode.WHEN_CHARGING, isCharging = true))
        assertEquals(DriveSyncMode.SCHEDULED_INTERVAL, DriveSyncMode.resolveEffective(DriveSyncMode.SCHEDULED_INTERVAL, isCharging = true))
        assertEquals(DriveSyncMode.LIVE_ALWAYS, DriveSyncMode.resolveEffective(DriveSyncMode.LIVE_ALWAYS, isCharging = true))
        assertEquals(DriveSyncMode.WHEN_CHARGING, DriveSyncMode.resolveEffective(DriveSyncMode.WHEN_CHARGING, isCharging = false))
        assertEquals(DriveSyncMode.SCHEDULED_INTERVAL, DriveSyncMode.resolveEffective(DriveSyncMode.SCHEDULED_INTERVAL, isCharging = false))
        assertEquals(DriveSyncMode.LIVE_ALWAYS, DriveSyncMode.resolveEffective(DriveSyncMode.LIVE_ALWAYS, isCharging = false))

        assertEquals(MessageDetectionMode.BATTERY_SAVER, MessageDetectionMode.resolveEffective(MessageDetectionMode.BATTERY_SAVER, isCharging = true))
        assertEquals(MessageDetectionMode.PERIODIC_INTERVAL, MessageDetectionMode.resolveEffective(MessageDetectionMode.PERIODIC_INTERVAL, isCharging = true))
        assertEquals(MessageDetectionMode.INSTANT, MessageDetectionMode.resolveEffective(MessageDetectionMode.INSTANT, isCharging = true))
        assertEquals(MessageDetectionMode.BATTERY_SAVER, MessageDetectionMode.resolveEffective(MessageDetectionMode.BATTERY_SAVER, isCharging = false))
        assertEquals(MessageDetectionMode.PERIODIC_INTERVAL, MessageDetectionMode.resolveEffective(MessageDetectionMode.PERIODIC_INTERVAL, isCharging = false))
        assertEquals(MessageDetectionMode.INSTANT, MessageDetectionMode.resolveEffective(MessageDetectionMode.INSTANT, isCharging = false))

        assertFalse(MediaSyncHelper.isBatteryTemperatureThrottled(399))
        assertTrue(MediaSyncHelper.isBatteryTemperatureThrottled(400))
        assertTrue(MediaSyncHelper.isBatteryTemperatureThrottled(435))
        // Normal fast-charging warmth (40-43C / THERMAL_STATUS_MODERATE) must NOT block charging syncs
        assertFalse(
            MediaSyncHelper.isThermalThrottledSignals(
                thermalStatus = PowerManager.THERMAL_STATUS_MODERATE,
                sdkInt = android.os.Build.VERSION_CODES.Q,
                batteryTempTenthsC = 420,
                isCharging = true
            )
        )
        assertTrue(
            MediaSyncHelper.isThermalThrottledSignals(
                thermalStatus = PowerManager.THERMAL_STATUS_SEVERE,
                sdkInt = android.os.Build.VERSION_CODES.Q,
                batteryTempTenthsC = 410,
                isCharging = true
            )
        )
        assertTrue(
            MediaSyncHelper.isThermalThrottledSignals(
                thermalStatus = PowerManager.THERMAL_STATUS_NONE,
                sdkInt = android.os.Build.VERSION_CODES.Q,
                batteryTempTenthsC = 445,
                isCharging = true
            )
        )
        assertEquals(45L, FolderSyncWorker.nextRetryDelaySeconds(0, thermalPaused = true))

        assertTrue(DriveLinkerScript.SCRIPT_CONTENT.contains("in-gas-frame"))
        assertTrue(FolderSyncWorker.shouldRequireChargingForRetry(DriveSyncMode.WHEN_CHARGING, isManual = false))
        assertFalse(FolderSyncWorker.shouldRequireChargingForRetry(DriveSyncMode.WHEN_CHARGING, isManual = true))
        assertFalse(FolderSyncWorker.shouldRequireChargingForRetry(DriveSyncMode.SCHEDULED_INTERVAL, isManual = false))
        assertEquals(listOf(SyncAbortReason.NONE, SyncAbortReason.UNPLUGGED, SyncAbortReason.OVERHEAT), SyncAbortReason.entries)
    }

    @Test
    fun manualOnlyNeverAutoSyncsOnChargerUnlessManualOrPerGroupOverrideAndCountsTodayOnly() {
        val repoCompanion = com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository
        assertEquals(DriveSyncMode.MANUAL_ONLY, DriveSyncMode.fromPref("manual_only"))
        assertEquals(DriveSyncMode.MANUAL_ONLY, DriveSyncMode.resolveEffective(DriveSyncMode.MANUAL_ONLY, isCharging = true))

        // Manual Only blocks auto-sync both on battery AND when charging
        assertTrue(repoCompanion.shouldDeferDriveSync(DriveSyncMode.MANUAL_ONLY, isCharging = false, isManualTrigger = false))
        assertTrue(repoCompanion.shouldDeferDriveSync(DriveSyncMode.MANUAL_ONLY, isCharging = true, isManualTrigger = false))
        // Explicit manual triggers and explicit per-group immediate exceptions bypass the deferral gate
        assertFalse(repoCompanion.shouldDeferDriveSync(DriveSyncMode.MANUAL_ONLY, isCharging = false, isManualTrigger = true))
        assertFalse(
            repoCompanion.shouldDeferDriveSync(
                DriveSyncMode.MANUAL_ONLY,
                isCharging = false,
                isManualTrigger = false,
                alwaysAutoSyncImmediate = true
            )
        )

        val day1Ts = 1_700_000_000_000L
        val day2Ts = day1Ts + 24 * 3_600_000L
        val day2Date = Instant.ofEpochMilli(day2Ts).atZone(ZoneOffset.UTC).toLocalDate()
        val msgs = listOf(
            CapturedMessage("1", "Mom", "Mom", "Hi yesterday", day1Ts, "com.whatsapp"),
            CapturedMessage("2", "Mom", "You", "Hi today", day2Ts, "com.whatsapp", isFromSelf = true)
        )
        assertEquals(1, countMessagesForLocalDate(msgs, zoneId = ZoneOffset.UTC, targetDate = day2Date))
        assertEquals(0, countMessagesForLocalDate(msgs, zoneId = ZoneOffset.UTC, targetDate = day2Date.plusDays(1)))
    }

    @Test
    fun indexSummarySignatureStaysStableWhenUnchangedAndChangesOnPreviewOrderCountOrLinkUpdates() {
        val ts = 1_700_000_000_000L
        val msg = CapturedMessage("m1", "Mom", "Mom", "Hello", ts, "com.whatsapp")
        val baseSummary = TrackedGroupSummary(
            name = "Mom",
            folderName = "Mom",
            messageCount = 10,
            todayMessageCount = 2,
            lastMessage = msg,
            orderIndex = 0
        )
        val theme = HtmlThemeColors()
        val links = mapOf("Mom/messages.html" to "https://drive.google.com/file/d/ID1/view")

        val sigA = FolderSyncManager.computeIndexSummarySignature(listOf(baseSummary), theme, links, "2026-11-23")
        val sigB = FolderSyncManager.computeIndexSummarySignature(listOf(baseSummary), theme, links, "2026-11-23")
        assertEquals(sigA, sigB)

        val sigCountChanged = FolderSyncManager.computeIndexSummarySignature(
            listOf(baseSummary.copy(messageCount = 11, todayMessageCount = 3)),
            theme,
            links,
            "2026-11-23"
        )
        assertNotEquals(sigA, sigCountChanged)

        val sigPreviewChanged = FolderSyncManager.computeIndexSummarySignature(
            listOf(baseSummary.copy(lastMessage = msg.copy(messageText = "Updated text"))),
            theme,
            links,
            "2026-11-23"
        )
        assertNotEquals(sigA, sigPreviewChanged)

        val sigLinkChanged = FolderSyncManager.computeIndexSummarySignature(
            listOf(baseSummary),
            theme,
            mapOf("Mom/messages.html" to "https://drive.google.com/file/d/ID2/view"),
            "2026-11-23"
        )
        assertNotEquals(sigA, sigLinkChanged)

        val sigDayRolled = FolderSyncManager.computeIndexSummarySignature(
            listOf(baseSummary),
            theme,
            links,
            "2026-11-24"
        )
        assertNotEquals(sigA, sigDayRolled)

        val sigThemeChanged = FolderSyncManager.computeIndexSummarySignature(
            listOf(baseSummary),
            HtmlThemeColors.forTheme(
                preset = com.veltz_org.wadrivesync.data.model.AppAccentPreset.INDIGO,
                themeMode = com.veltz_org.wadrivesync.data.model.AppThemeMode.DARK,
                pureBlackOled = true
            ),
            links,
            "2026-11-23"
        )
        assertNotEquals(sigA, sigThemeChanged)
    }

    @Test
    fun referencedMediaFilterIgnoresUnreferencedStrayFilesAndDeletedMessages() {
        val ts = 1_763_600_000_000L
        val messages = listOf(
            CapturedMessage(
                id = "m_active",
                groupName = "Study Group",
                senderName = "Member A",
                messageText = "2 photos",
                timestamp = ts,
                sourcePackage = "com.whatsapp",
                attachments = listOf(
                    com.veltz_org.wadrivesync.data.model.MediaAttachment(
                        category = com.veltz_org.wadrivesync.data.model.MediaCategory.IMAGES,
                        relativePath = "Images/IMG-20261125-WA0001.jpg",
                        fileName = "IMG-20261125-WA0001.jpg"
                    ),
                    com.veltz_org.wadrivesync.data.model.MediaAttachment(
                        category = com.veltz_org.wadrivesync.data.model.MediaCategory.DOCUMENTS,
                        relativePath = "Documents/Syllabus.pdf",
                        fileName = "Syllabus.pdf"
                    )
                )
            ),
            CapturedMessage(
                id = "m_deleted",
                groupName = "Study Group",
                senderName = "Member B",
                messageText = "Deleted photo",
                timestamp = ts + 1_000L,
                sourcePackage = "com.whatsapp",
                isDeleted = true,
                attachments = listOf(
                    com.veltz_org.wadrivesync.data.model.MediaAttachment(
                        category = com.veltz_org.wadrivesync.data.model.MediaCategory.IMAGES,
                        relativePath = "Images/IMG-DELETED-9999.jpg",
                        fileName = "IMG-DELETED-9999.jpg"
                    )
                )
            )
        )

        val referenced = FolderSyncManager.buildReferencedMediaNamesByCategory(messages)
        val imageNames = referenced["images"].orEmpty()
        val docNames = referenced["documents"].orEmpty()

        org.junit.Assert.assertTrue("img-20261125-wa0001.jpg" in imageNames)
        org.junit.Assert.assertTrue("syllabus.pdf" in docNames)
        org.junit.Assert.assertFalse("Deleted message attachment must not be synced", "img-deleted-9999.jpg" in imageNames)
        org.junit.Assert.assertFalse("Random stray local file must be ignored", "random_stray_file.jpg" in imageNames)
        org.junit.Assert.assertTrue("Unused Videos folder must have empty reference set", referenced["videos"].isNullOrEmpty())
    }

    @Test
    fun disallowedDriveSyncFilesAndLegacyPlainTextScriptDetectionProtectRealAppsScriptProjects() {
        // Hard write guard: never allow any .gs / .gs.txt or local-only internal state file to be written to Drive
        assertTrue(FolderSyncManager.isDisallowedDriveSyncFileName("WADriveSync_Linker.gs"))
        assertTrue(FolderSyncManager.isDisallowedDriveSyncFileName("WADriveSync_Linker (1).gs"))
        assertTrue(FolderSyncManager.isDisallowedDriveSyncFileName("WADriveSync_Linker.gs.txt"))
        assertTrue(FolderSyncManager.isDisallowedDriveSyncFileName("Code.gs"))
        assertTrue(FolderSyncManager.isDisallowedDriveSyncFileName("__root_sub__/WADriveSync_Linker.gs"))
        assertTrue(FolderSyncManager.isDisallowedDriveSyncFileName("media:Group/WADriveSync_Linker.gs"))
        assertTrue(FolderSyncManager.isDisallowedDriveSyncFileName("tracked_groups.json"))
        assertTrue(FolderSyncManager.isDisallowedDriveSyncFileName("pending_events.jsonl"))

        // Legitimate archive HTML and media files remain allowed
        assertFalse(FolderSyncManager.isDisallowedDriveSyncFileName("index.html"))
        assertFalse(FolderSyncManager.isDisallowedDriveSyncFileName("Family/messages.html"))
        assertFalse(FolderSyncManager.isDisallowedDriveSyncFileName("Images/IMG-20261201-WA0001.jpg"))
        assertFalse(FolderSyncManager.isDisallowedDriveSyncFileName("Documents/notes.pdf"))
        assertFalse(FolderSyncManager.isDisallowedDriveSyncFileName("Documents/homework.txt"))

        // Legacy plain-text cleanup matcher: matches ONLY plain-text WADriveSync_Linker*.gs files
        assertTrue(FolderSyncManager.isLegacyPlainTextScriptFile("WADriveSync_Linker.gs", "text/plain"))
        assertTrue(FolderSyncManager.isLegacyPlainTextScriptFile("WADriveSync_Linker (1).gs", "application/octet-stream"))
        assertTrue(FolderSyncManager.isLegacyPlainTextScriptFile("WADriveSync_Linker.gs.txt", "text/plain"))
        assertTrue(FolderSyncManager.isLegacyPlainTextScriptFile("wadrivesync_linker.gs", null))

        // Strictly protects native Google Apps Script projects, Google Docs, directories, and unrelated user files
        assertFalse(
            FolderSyncManager.isLegacyPlainTextScriptFile(
                "WADriveSync_Linker.gs",
                "application/vnd.google-apps.script"
            )
        )
        assertFalse(
            FolderSyncManager.isLegacyPlainTextScriptFile(
                "WADriveSync_Linker.gs",
                "application/vnd.google-apps.document"
            )
        )
        assertFalse(
            FolderSyncManager.isLegacyPlainTextScriptFile(
                "WADriveSync_Linker.gs",
                android.provider.DocumentsContract.Document.MIME_TYPE_DIR
            )
        )
        assertFalse(FolderSyncManager.isLegacyPlainTextScriptFile("MyCustomScript.gs", "text/plain"))
        assertFalse(FolderSyncManager.isLegacyPlainTextScriptFile("index.html", "text/html"))

        // Drive & OS temp/sync artifacts must never be uploaded or treated as archive assets
        assertTrue(FolderSyncManager.isDisallowedDriveSyncFileName(".tmp.drivedownload"))
        assertTrue(FolderSyncManager.isDisallowedDriveSyncFileName("Group/.tmp.driveupload"))
        assertTrue(FolderSyncManager.isDisallowedDriveSyncFileName("desktop.ini"))
        assertTrue(FolderSyncManager.isDisallowedDriveSyncFileName(".DS_Store"))
        assertTrue(FolderSyncManager.isDisallowedDriveSyncFileName("Thumbs.db"))
        assertTrue(FolderSyncManager.isDisallowedDriveSyncFileName("Notes.gdoc"))
        assertTrue(FolderSyncManager.isDisallowedDriveSyncFileName("~$" + "draft.docx"))
        assertTrue(FolderSyncManager.isDisallowedDriveSyncFileName("Family/partial.tmp"))
    }

    @Test
    fun selectMatchingSafSubdirsCollectsExactAndNormalizedDuplicateMediaFolders() {
        val candidates = listOf(
            "d1" to "Images",
            "d2" to "images",
            "d3" to "Images ",
            "d4" to "Documents",
            "d5" to "documents",
            "d6" to "Videos"
        )
        val imageMatches = candidates.filter { FolderSyncManager.isMatchingSafSubdirName(it.second, "Images") }
        assertEquals(listOf("d1", "d2", "d3"), imageMatches.map { it.first })
        val docMatches = candidates.filter { FolderSyncManager.isMatchingSafSubdirName(it.second, "Documents") }
        assertEquals(listOf("d4", "d5"), docMatches.map { it.first })
        assertFalse(FolderSyncManager.isMatchingSafSubdirName("Videos", "Images"))
    }

    @Test
    fun threeWayReconciliationBatterySnapshotDriveVerifyAndPrivacyRedactionWorkDeterministically() {
        val repo = com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository

        // 1. Active sticky-intent BatteryPowerSnapshot checks CHARGING, FULL, plugged, and low-battery defer
        val chargingSnap = repo.parseBatteryPowerSnapshot(
            status = android.os.BatteryManager.BATTERY_STATUS_CHARGING,
            plugged = android.os.BatteryManager.BATTERY_PLUGGED_AC,
            level = 42,
            scale = 100
        )
        assertTrue(chargingSnap.isCharging)
        assertFalse(chargingSnap.isLowBattery)
        assertEquals(42, chargingSnap.batteryPercent)

        val fullPluggedSnap = repo.parseBatteryPowerSnapshot(
            status = android.os.BatteryManager.BATTERY_STATUS_FULL,
            plugged = android.os.BatteryManager.BATTERY_PLUGGED_USB,
            level = 100,
            scale = 100
        )
        assertTrue(fullPluggedSnap.isCharging)
        assertTrue(fullPluggedSnap.isBatteryFull)
        assertFalse(fullPluggedSnap.isLowBattery)

        val lowBatterySnap = repo.parseBatteryPowerSnapshot(
            status = android.os.BatteryManager.BATTERY_STATUS_DISCHARGING,
            plugged = 0,
            level = 12,
            scale = 100
        )
        assertFalse(lowBatterySnap.isCharging)
        assertTrue(lowBatterySnap.isLowBattery)
        assertEquals(
            com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository.Companion.DetectionPowerProfile.BATTERY_SAVER_QUEUED,
            repo.resolveEffectiveDetectionProfile(appInForeground = true, batterySnapshot = lowBatterySnap, thermalThrottled = false)
        )
        assertEquals(
            com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository.Companion.DetectionPowerProfile.INSTANT_FOREGROUND_OR_CHARGING,
            repo.resolveEffectiveDetectionProfile(appInForeground = false, batterySnapshot = chargingSnap, thermalThrottled = false)
        )
        assertEquals(
            com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository.Companion.DetectionPowerProfile.BATTERY_SAVER_QUEUED,
            repo.resolveEffectiveDetectionProfile(appInForeground = true, batterySnapshot = chargingSnap, thermalThrottled = true)
        )

        // 2. Three-way reconciliation across multiple chats + >4 images batch (8 images) with zero drops
        val eightImageAttachments = (1..8).map { i ->
            com.veltz_org.wadrivesync.data.model.MediaAttachment(
                relativePath = "Images/IMG-20261221-WA000$i.jpg",
                category = com.veltz_org.wadrivesync.data.model.MediaCategory.IMAGES,
                fileName = "IMG-20261221-WA000$i.jpg",
                driveFileId = null
            )
        }
        val msgMath1 = com.veltz_org.wadrivesync.data.model.CapturedMessage(
            id = "m1",
            groupName = "Math",
            senderName = "Dana",
            messageText = "8 homework photos",
            timestamp = 1_700_000_100_000L,
            sourcePackage = "com.whatsapp",
            attachments = eightImageAttachments
        )
        val msgSynced = com.veltz_org.wadrivesync.data.model.CapturedMessage(
            id = "e1",
            groupName = "English",
            senderName = "Teacher",
            messageText = "Read page 12",
            timestamp = 1_700_000_050_000L,
            sourcePackage = "com.whatsapp"
        )
        val englishCursor = com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository.Companion.ChatSyncCursor(
            lastSyncedTimestampMs = msgSynced.timestamp,
            lastSyncedContentHash = repo.computeChatCursorContentHash("English", listOf(msgSynced)),
            lastSyncedMessageCount = 1,
            lastConfirmedDriveFileId = "confirmed_file_id_1234567890"
        )
        val report = repo.computeThreeWayReconciliation(
            trackedGroups = listOf("Math", "English"),
            messagesByGroup = mapOf("Math" to listOf(msgMath1), "English" to listOf(msgSynced)),
            configs = emptyMap(),
            cursorsByGroup = mapOf("English" to englishCursor),
            pendingDirtyGroups = emptySet(),
            batterySnapshot = chargingSnap,
            thermalThrottled = false,
            appInForeground = true
        )
        assertEquals(setOf("Math"), report.chatsNeedingSync)
        assertEquals(8, report.totalPendingMedia)
        assertEquals(1, report.totalPendingMessages)

        // 3. Drive write byte confirmation & bounded exponential backoff retry
        assertTrue(FolderSyncManager.isConfirmedDriveWriteSize(1024L, 1024L))
        assertFalse(FolderSyncManager.isConfirmedDriveWriteSize(1024L, 512L))
        var attempts = 0
        var invalidations = 0
        val retriedOk = FolderSyncManager.executeSafWriteWithSingleRetry(
            onInvalidateCache = { invalidations++ },
            attemptWrite = {
                attempts++
                attempts == 3
            },
            maxRetries = 2,
            backoffBaseMs = 1L
        )
        assertTrue(retriedOk)
        assertEquals(3, attempts)
        assertEquals(2, invalidations)

        // 4. Privacy redaction masks API keys, PATs, Drive IDs, raw paths, and secret key-values
        val leaked = "Upload /storage/emulated/0/Android/media/com.whatsapp/a.jpg to https://drive.google.com/file/d/1AbCdEfGhIjKlMnOpQrStUvWxYz/view with AIzaSyDummyKeyValue1234567890 password=topsecret"
        val safe = com.veltz_org.wadrivesync.service.NotificationParser.redactSensitiveForLog(leaked)
        assertFalse(safe.contains("/storage/emulated"))
        assertFalse(safe.contains("1AbCdEfGhIjKlMnOpQrStUvWxYz"))
        assertFalse(safe.contains("AIzaSyDummyKeyValue1234567890"))
        assertFalse(safe.contains("topsecret"))
        assertTrue(safe.contains("[redacted-path]"))
        assertTrue(safe.contains("[redacted-id]"))
        assertTrue(safe.contains("[redacted-token]"))
        assertTrue(safe.contains("••••"))
    }

    @Test
    fun liveAuditRegressionFixesDeduplicatePollsHighlightMultiWordMentionsAndClassifyVoiceOutsideDocs() {
        // 1. Duplicate poll cards ("Poll: <q>" + "<q>") collapse into 1 richer card
        val baseTs = 1_766_245_800_000L
        val pollA = com.veltz_org.wadrivesync.data.model.CapturedMessage(
            id = "p1",
            groupName = "פיזיקה",
            senderName = "+972 53-556-9198",
            messageText = "שאלת מסקנה על השיעור היום: האם מדידה של מסה היא דבר פשוט וקל?",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp"
        )
        val pollB = com.veltz_org.wadrivesync.data.model.CapturedMessage(
            id = "p2",
            groupName = "פיזיקה",
            senderName = "+972 53-556-9198",
            messageText = "Poll: שאלת מסקנה על השיעור היום: האם מדידה של מסה היא דבר פשוט וקל?\nכן (5)\nלא (2)",
            timestamp = baseTs + 2_000L,
            sourcePackage = "com.whatsapp"
        )
        val reconciled = com.veltz_org.wadrivesync.data.model.MessageAnomalyReconciler.reconcileGroupMessages(listOf(pollA, pollB))
        assertEquals(1, reconciled.messages.size)
        assertTrue(reconciled.messages.first().messageText.contains("כן (5)"))

        // 1b. Cross-date exact-clock duplicates (e.g. Dec 3 message mis-stamped on Dec 16) collapse to earlier date
        val dec3Msg = com.veltz_org.wadrivesync.data.model.CapturedMessage(
            id = "cd1",
            groupName = "עמט AI",
            senderName = "Maayan",
            messageText = "Here is the full project presentation link for class",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp"
        )
        val dec16Dup = dec3Msg.copy(
            id = "cd2",
            timestamp = baseTs + 13L * 24 * 60 * 60_000L // exact same HH:mm, 13 days later
        )
        val crossDateRec = com.veltz_org.wadrivesync.data.model.MessageAnomalyReconciler.reconcileGroupMessages(listOf(dec3Msg, dec16Dup))
        assertEquals(1, crossDateRec.messages.size)
        assertEquals(baseTs, crossDateRec.messages.first().timestamp)

        // 2. Multi-word @mention highlights the entire contact name instead of splitting after the first word
        val senderMsg = com.veltz_org.wadrivesync.data.model.CapturedMessage(
            id = "u1",
            groupName = "Chat",
            senderName = "שחר יהודה שיש",
            messageText = "היי",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp"
        )
        val mentionMsg = com.veltz_org.wadrivesync.data.model.CapturedMessage(
            id = "u2",
            groupName = "Chat",
            senderName = "אביב",
            messageText = "@שחר יהודה שיש מתי הסרט שלך??",
            timestamp = baseTs + 60_000L,
            sourcePackage = "com.whatsapp"
        )
        // 3. Voice note gets data-msg-cats="voice" and NOT "docs"
        val voiceMsg = com.veltz_org.wadrivesync.data.model.CapturedMessage(
            id = "v1",
            groupName = "Chat",
            senderName = "אביב",
            messageText = "",
            timestamp = baseTs + 120_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                com.veltz_org.wadrivesync.data.model.MediaAttachment(
                    category = com.veltz_org.wadrivesync.data.model.MediaCategory.VOICEMAILS,
                    relativePath = "Voicemails/PTT-20261206-WA0006.opus",
                    mimeType = "audio/ogg",
                    fileName = "PTT-20261206-WA0006.opus"
                )
            )
        )
        val html = com.veltz_org.wadrivesync.data.html.HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Chat",
            messages = listOf(senderMsg, mentionMsg, voiceMsg),
            forDrive = true,
            groupFolderName = "Chat"
        )
        assertTrue(html.contains("""<span class="wa-mention">@שחר יהודה שיש</span>"""))
        assertTrue(html.contains("""data-msg-cats="voice""""))
        assertFalse(html.contains("""id="msg_g_v1"""") && html.substringAfter("""id="msg_g_v1"""").substringBefore(">").contains("docs"))
    }
}

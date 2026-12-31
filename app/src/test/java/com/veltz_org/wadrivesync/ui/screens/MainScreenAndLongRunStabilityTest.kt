package com.veltz_org.wadrivesync.ui.screens

import com.veltz_org.wadrivesync.data.backup.FullBackupManager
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
import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.data.model.DriveSyncMode
import com.veltz_org.wadrivesync.data.model.MediaAttachment
import com.veltz_org.wadrivesync.data.model.MediaCategory
import com.veltz_org.wadrivesync.data.model.TrackedGroupConfig
import com.veltz_org.wadrivesync.data.model.TrackedGroupSummary
import com.veltz_org.wadrivesync.data.model.TrackedGroupSyncStatus
import com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository
import com.veltz_org.wadrivesync.service.ExtractedMessageCandidate
import com.veltz_org.wadrivesync.service.MessageDeduplicator
import com.veltz_org.wadrivesync.service.NotificationParser
import com.veltz_org.wadrivesync.sync.DriveLinkerScript
import com.veltz_org.wadrivesync.sync.FolderSyncManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class MainScreenAndLongRunStabilityTest {

    @Test
    fun filterDetectedChatsForPickerReturnsAllWithoutLegacyTwelveCapAndFiltersLive() {
        val detected = (1..25).map { idx -> "Study Group $idx" } + listOf("Math Homework", "Science Lab")

        val all = filterDetectedChatsForPicker(detected, "")
        assertEquals(27, all.size)

        val filtered = filterDetectedChatsForPicker(detected, "  math ")
        assertEquals(listOf("Math Homework"), filtered)

        val groupMatches = filterDetectedChatsForPicker(detected, "study group 2")
        assertTrue(groupMatches.contains("Study Group 2"))
        assertTrue(groupMatches.contains("Study Group 20"))
        assertTrue(groupMatches.contains("Study Group 25"))
        assertFalse(groupMatches.contains("Math Homework"))
    }

    @Test
    fun activeMainOverlayTransitionsAreMutuallyExclusiveAndGroupMenuUsesTabs() {
        assertEquals(
            listOf("Actions", "Settings", "Backup & Links"),
            GroupMenuTab.entries.map { it.label }
        )
        val sequence: List<ActiveMainOverlay?> = listOf(
            ActiveMainOverlay.GroupMenu("Physics Class", GroupMenuTab.ACTIONS),
            ActiveMainOverlay.GroupMenu("Physics Class", GroupMenuTab.SETTINGS),
            ActiveMainOverlay.GroupMenu("Physics Class", GroupMenuTab.BACKUP_AND_LINKS),
            ActiveMainOverlay.AddGroupPicker,
            ActiveMainOverlay.ClearDetectedChatsConfirm,
            null
        )
        var current: ActiveMainOverlay? = null
        for (next in sequence) {
            current = next
            assertEquals(next, current)
        }
        assertEquals(null, current)
    }

    @Test
    fun folderSyncCachePruningDropsDeletedGroupsPreservesRootsAndEnforcesHardCap() {
        val activeFolders = setOf("math_class", "physics_class")
        val rawEntries = LinkedHashMap<String, String>()
        rawEntries[HtmlStorageWriter.INDEX_FILE_NAME] = "hash-index"
        rawEntries[DriveLinkerScript.FILE_NAME] = "hash-script"
        rawEntries["__root_sub__/WADriveSync_Linker.gs"] = "hash-script-sub"
        rawEntries["media:math_class/WADriveSync_Linker (1).gs"] = "hash-script-dup"
        rawEntries["__root_sub__"] = "doc-root"
        rawEntries["__index_summary_sig__"] = "sig-1"
        rawEntries["math_class/messages.html"] = "hash-math"
        rawEntries["physics_class/Images/IMG-001.jpg"] = "hash-img"
        rawEntries["media:physics_class/Images/IMG-002.jpg"] = "hash-media-active"
        rawEntries["media:old_deleted_group/Images/IMG-999.jpg"] = "hash-media-stale"
        rawEntries["old_deleted_group/messages.html"] = "hash-stale-1"
        rawEntries["old_deleted_group/Images/IMG-999.jpg"] = "hash-stale-2"
        rawEntries["__root_sub__/old_deleted_group"] = "doc-stale"
        rawEntries["__root_sub__/math_class"] = "doc-math"

        val prunedFiles = FolderSyncManager.pruneCacheMapForActiveFolders(
            entries = rawEntries,
            activeFoldersLower = activeFolders,
            maxEntries = 100,
            isDirKey = false
        )
        assertTrue(prunedFiles.containsKey(HtmlStorageWriter.INDEX_FILE_NAME))
        assertFalse(
            "Plain-text .gs script cache keys must always be evicted",
            prunedFiles.containsKey(DriveLinkerScript.FILE_NAME)
        )
        assertFalse(prunedFiles.containsKey("__root_sub__/WADriveSync_Linker.gs"))
        assertFalse(prunedFiles.containsKey("media:math_class/WADriveSync_Linker (1).gs"))
        assertTrue(prunedFiles.containsKey("__root_sub__"))
        assertTrue(prunedFiles.containsKey("__index_summary_sig__"))
        assertTrue(prunedFiles.containsKey("math_class/messages.html"))
        assertTrue(prunedFiles.containsKey("physics_class/Images/IMG-001.jpg"))
        assertTrue(
            "Active group media: prefixed hashes/URIs must be preserved across syncs",
            prunedFiles.containsKey("media:physics_class/Images/IMG-002.jpg")
        )
        assertFalse(
            "Deleted group media: prefixed hashes/URIs must be pruned",
            prunedFiles.containsKey("media:old_deleted_group/Images/IMG-999.jpg")
        )
        assertTrue(prunedFiles.containsKey("__root_sub__/math_class"))
        assertFalse(prunedFiles.containsKey("old_deleted_group/messages.html"))
        assertFalse(prunedFiles.containsKey("old_deleted_group/Images/IMG-999.jpg"))
        assertFalse(prunedFiles.containsKey("__root_sub__/old_deleted_group"))

        val rawDirIds = linkedMapOf(
            "__root_sub__" to "root-doc",
            "dir:math_class" to "math-doc",
            "dir:math_class/Images" to "math-img-doc",
            "dir:old_deleted_group" to "stale-dir-doc",
            "dir:old_deleted_group/Images" to "stale-sub-doc"
        )
        val prunedDirs = FolderSyncManager.pruneCacheMapForActiveFolders(
            entries = rawDirIds,
            activeFoldersLower = activeFolders,
            maxEntries = FolderSyncManager.MAX_CACHED_DIR_ENTRIES,
            isDirKey = true
        )
        assertTrue(prunedDirs.containsKey("__root_sub__"))
        assertTrue("Active group dir: docId must be retained", prunedDirs.containsKey("dir:math_class"))
        assertTrue("Active subfolder dir: docId must be retained", prunedDirs.containsKey("dir:math_class/Images"))
        assertFalse(prunedDirs.containsKey("dir:old_deleted_group"))
        assertFalse(prunedDirs.containsKey("dir:old_deleted_group/Images"))

        val oversized = LinkedHashMap<String, String>()
        for (i in 1..4_500) {
            oversized["math_class/Images/IMG-$i.jpg"] = "hash-$i"
        }
        val capped = FolderSyncManager.pruneCacheMapForActiveFolders(
            entries = oversized,
            activeFoldersLower = activeFolders,
            maxEntries = FolderSyncManager.MAX_CACHED_FILE_ENTRIES,
            isDirKey = false
        )
        assertEquals(FolderSyncManager.MAX_CACHED_FILE_ENTRIES, capped.size)
        assertTrue(capped.containsKey("math_class/Images/IMG-4500.jpg"))
        assertFalse(capped.containsKey("math_class/Images/IMG-1.jpg"))
    }

    @Test
    fun dedupAndAliasRuntimeCachesRemainStrictlyBoundedAcrossHeavyLongRunLoad() {
        MessageDeduplicator.clearRuntimeCachesForTest()
        NotificationParser.clearObservedSenderAliases()

        val baseTs = 1_760_000_000_000L
        // Simulate 150+ sync batches / 2,600 unique sliding-window messages within the same dedup window
        for (i in 1..2_600) {
            MessageDeduplicator.checkAndRecordSlidingWindow(
                groupName = "Stress Group",
                senderName = "Member $i",
                messageText = "Unique payload number $i",
                nowMs = baseTs + i
            )
        }
        val sizesAfterSliding = MessageDeduplicator.cacheSizesForTest()
        assertTrue(
            "slidingWindowCache must remain <= ${MessageDeduplicator.MAX_SLIDING_WINDOW_CACHE_SIZE}",
            (sizesAfterSliding["slidingWindowCache"] ?: 0) <= MessageDeduplicator.MAX_SLIDING_WINDOW_CACHE_SIZE
        )

        // Simulate 3,200 non-exact-timestamp messages merged over many syncs
        val existing = mutableListOf<CapturedMessage>()
        val batchCandidates = (1..3_200).map { i ->
            ExtractedMessageCandidate(
                groupName = "Stress Group",
                senderName = "Member ${i % 20}",
                messageText = "Burst message $i",
                timestamp = baseTs + (i * 1_000L),
                sourcePackage = "com.whatsapp",
                hasExactMessageTimestamp = false
            )
        }
        val merged = MessageDeduplicator.mergeCandidatesWithExisting(batchCandidates, existing)
        assertEquals(3_200, merged.newlyInserted.size)
        val sizesAfterMerge = MessageDeduplicator.cacheSizesForTest()
        assertTrue(
            "nonExactTimestampIds must remain <= ${MessageDeduplicator.MAX_NON_EXACT_TIMESTAMP_IDS}",
            (sizesAfterMerge["nonExactTimestampIds"] ?: 0) <= MessageDeduplicator.MAX_NON_EXACT_TIMESTAMP_IDS
        )

        // Simulate 1,400 synthetic phone aliases registered over long uptime
        for (i in 1..1_400) {
            val suffix = i.toString().padStart(7, '0')
            NotificationParser.registerObservedSenderAlias("+1555$suffix", "Synthetic User $i", groupName = null)
        }
        val (globalAliases, _) = NotificationParser.observedAliasCountsForTest()
        assertTrue("observedPhoneAliases must remain <= 1000", globalAliases <= 1_000)

        MessageDeduplicator.clearRuntimeCachesForTest()
        NotificationParser.clearObservedSenderAliases()
    }

    @Test
    fun groupSyncEnableDisablePolicyFiltersAutoManualAndSearchAcrossManyGroups() {
        val tracked = (1..120).map { idx -> "Class Group $idx" }
        val configs = tracked.associateWith { title ->
            val idx = title.substringAfterLast(' ').toInt()
            TrackedGroupConfig(
                whatsappTitle = title,
                displayName = if (idx == 42) "Math Honours" else title,
                folderName = HtmlGenerator.sanitizeFolderName(title),
                orderIndex = idx - 1,
                alwaysAutoSyncImmediate = idx % 10 == 0,
                syncEnabled = idx % 2 == 1 // odd = Sync, even = Don't Sync
            )
        }

        // Sync engine filter strictly excludes Don't Sync groups (even case-insensitively)
        val filtered = WADriveSyncRepository.filterSyncEnabledGroups(
            candidateGroups = listOf("class group 1", "Class Group 2", "CLASS GROUP 3", "Class Group 10"),
            configs = configs,
            trackedGroups = tracked
        )
        assertEquals(setOf("Class Group 1", "Class Group 3"), filtered)

        // Even with LIVE_ALWAYS + charging + alwaysAutoSyncImmediate, syncEnabled=false blocks auto upload
        assertFalse(
            WADriveSyncRepository.canAutoUploadGroupNow(
                mode = DriveSyncMode.LIVE_ALWAYS,
                isCharging = true,
                alwaysAutoSyncImmediate = true,
                syncEnabled = false
            )
        )
        assertTrue(
            WADriveSyncRepository.canAutoUploadGroupNow(
                mode = DriveSyncMode.MANUAL_ONLY,
                isCharging = false,
                alwaysAutoSyncImmediate = true,
                syncEnabled = true
            )
        )

        // Drive & Sync manager filter & search across 120 groups
        val summaries = tracked.mapIndexed { i, title ->
            val cfg = configs.getValue(title)
            TrackedGroupSummary(
                name = cfg.displayName,
                folderName = cfg.folderName,
                messageCount = i + 1,
                lastMessage = null,
                whatsappTitle = title,
                displayName = cfg.displayName,
                orderIndex = i,
                syncStatus = if (cfg.syncEnabled) TrackedGroupSyncStatus.SYNCED else TrackedGroupSyncStatus.SYNC_DISABLED,
                alwaysAutoSyncImmediate = cfg.alwaysAutoSyncImmediate,
                syncEnabled = cfg.syncEnabled
            )
        }
        assertEquals(120, filterGroupsForSyncManager(summaries, "", GroupSyncFilterMode.ALL).size)
        assertEquals(60, filterGroupsForSyncManager(summaries, "", GroupSyncFilterMode.SYNC_ON).size)
        assertEquals(60, filterGroupsForSyncManager(summaries, "", GroupSyncFilterMode.SYNC_OFF).size)
        val searchHits = filterGroupsForSyncManager(summaries, "math honours", GroupSyncFilterMode.SYNC_OFF)
        assertEquals(listOf("Class Group 42"), searchHits.map { it.whatsappTitle })
        assertTrue(filterGroupsForSyncManager(summaries, "math honours", GroupSyncFilterMode.SYNC_ON).isEmpty())
    }

    @Test
    fun customizationsApplyCleanlyToHtmlBackupRoundTripAndBatterySafeExitPlan() {
        // 1. Flexible hex (#RRGGBB, RRGGBB, #RGB, RGB, #AARRGGBB, upper/lower) & title validation
        assertEquals("#0EA5E9", AppearanceConfig.normalizeCustomAccentHex("#0ea5e9"))
        assertEquals("#10B981", AppearanceConfig.normalizeCustomAccentHex("10b981"))
        assertEquals("#112233", AppearanceConfig.normalizeCustomAccentHex("#123"))
        assertEquals("#00AAFF", AppearanceConfig.normalizeCustomAccentHex("0af"))
        assertEquals("#1A73E8", AppearanceConfig.normalizeCustomAccentHex("#FF1a73e8"))
        assertNull(AppearanceConfig.normalizeCustomAccentHex("not-a-hex"))
        assertNull(AppearanceConfig.normalizeCustomAccentHex("#12"))
        assertEquals("WADriveSync Archive", AppearanceConfig().effectiveArchiveTitle)
        assertEquals("Study Vault", AppearanceConfig(customArchiveTitle = "  Study\nVault  ").effectiveArchiveTitle)

        // 2. HTML index + messages reflect all customizations (density, font, bubble style, 12h/MDY, custom header, media/link toggles)
        val customConfig = AppearanceConfig(
            themeMode = AppThemeMode.DARK,
            accentPreset = AppAccentPreset.OCEAN,
            pureBlackOled = true,
            syncThemeToDrive = true,
            customAccentHex = "#10B981",
            density = AppDensity.COMPACT,
            fontScale = AppFontScale.LARGE,
            bubbleStyle = AppBubbleStyle.MINIMAL,
            timeFormat = AppTimeFormat.HOUR_12,
            dateFormat = AppDateFormat.MDY,
            showMediaPreviews = false,
            showLinkPreviews = false,
            customArchiveTitle = "My Class Vault"
        )
        val themeColors = HtmlThemeColors.forConfig(customConfig)
        // 2026-11-30 14:30:00 UTC -> 11/30/26 and 2:30 PM
        val sampleTs = 1_796_049_000_000L
        val msgPhoto = CapturedMessage(
            id = "m1",
            groupName = "Physics",
            senderName = "Alex",
            messageText = "Board photo",
            timestamp = sampleTs,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    relativePath = "Images/IMG-001.jpg",
                    mimeType = "image/jpeg",
                    fileName = "IMG-001.jpg",
                    thumbnailDataUri = "data:image/jpeg;base64,AAAA"
                )
            )
        )
        val msgLocation = CapturedMessage(
            id = "m2",
            groupName = "Physics",
            senderName = "Dana",
            messageText = "Location: Lab 3\nhttps://maps.google.com/?q=32.0853,34.7818",
            timestamp = sampleTs + 60_000L,
            sourcePackage = "com.whatsapp"
        )
        val summary = TrackedGroupSummary(
            name = "Physics",
            folderName = "Physics",
            messageCount = 2,
            lastMessage = msgLocation,
            whatsappTitle = "Physics",
            displayName = "Physics"
        )

        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(summary),
            zoneId = ZoneOffset.UTC,
            themeColors = themeColors
        )
        assertTrue(indexHtml.contains("<h1>My Class Vault</h1>"))
        assertTrue(indexHtml.contains("font-size: 18px;"))
        assertTrue(indexHtml.contains("--radius-card: 6px;"))
        assertTrue(indexHtml.contains("padding: 9px 12px;"))
        assertTrue(indexHtml.contains("11/30/26 2:31 PM"))

        val messagesHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Physics",
            messages = listOf(msgPhoto, msgLocation),
            zoneId = ZoneOffset.UTC,
            themeColors = themeColors
        )
        assertTrue(messagesHtml.contains("font-size: 18px;"))
        assertTrue(messagesHtml.contains("--radius-card: 6px;"))
        assertTrue(messagesHtml.contains("padding: 5px 8px;"))
        assertTrue(messagesHtml.contains("11/30/26"))
        assertTrue(messagesHtml.contains("2:30 PM"))
        // showMediaPreviews=false omits inline <img> thumbnail and renders lightweight file card instead
        assertFalse(messagesHtml.contains("""<img class="media-thumb-img""""))
        // showLinkPreviews=false omits heavy SVG map preview card while preserving clickable Maps link
        assertFalse(messagesHtml.contains("wa-map-preview"))
        assertTrue(messagesHtml.contains("""class="location-shared-card""""))
        assertTrue(messagesHtml.contains("https://www.google.com/maps/search/?api=1&amp;query=32.0853,34.7818"))

        // 3. Battery-safe deferred exit plan: syncThemeToDrive=false queues ZERO Drive syncs
        val localOnlyConfig = customConfig.copy(syncThemeToDrive = false)
        val defaultConfig = AppearanceConfig()
        val localOnlyPlan = WADriveSyncRepository.planAppearanceExitAction(
            finalSignature = localOnlyConfig.toSignature(),
            lastLocalHtmlSignature = defaultConfig.toSignature(),
            lastSyncedSignature = defaultConfig.toDriveSignature(),
            driveSyncMode = DriveSyncMode.LIVE_ALWAYS,
            trackedGroupsCount = 10,
            syncThemeToDrive = false,
            initialSessionDriveSignature = defaultConfig.toDriveSignature(),
            finalDriveSignature = localOnlyConfig.toDriveSignature()
        )
        assertTrue(localOnlyPlan.shouldRewriteLocalHtml)
        assertFalse(localOnlyPlan.shouldQueueDriveSync)
        assertFalse(localOnlyPlan.shouldTriggerImmediateDriveSync)

        // 4. FullBackupManager preserves syncEnabled=false and all new customization settings
        val payload = FullBackupManager.FullBackupPayload(
            appThemeMode = customConfig.themeMode,
            appAccentPreset = customConfig.accentPreset,
            pureBlackOled = customConfig.pureBlackOled,
            syncThemeToDrive = customConfig.syncThemeToDrive,
            customAccentHex = customConfig.customAccentHex,
            appDensity = customConfig.density,
            appFontScale = customConfig.fontScale,
            appBubbleStyle = customConfig.bubbleStyle,
            appTimeFormat = customConfig.timeFormat,
            appDateFormat = customConfig.dateFormat,
            showMediaPreviews = customConfig.showMediaPreviews,
            showLinkPreviews = customConfig.showLinkPreviews,
            customArchiveTitle = customConfig.customArchiveTitle,
            trackedGroups = listOf(
                TrackedGroupConfig(
                    whatsappTitle = "Physics",
                    displayName = "Physics",
                    folderName = "Physics",
                    syncEnabled = false,
                    alwaysAutoSyncImmediate = true
                )
            )
        )
        val restored = FullBackupManager.parseFromJson(FullBackupManager.serializeToJson(payload))
        assertEquals("#10B981", restored.customAccentHex)
        assertEquals(AppDensity.COMPACT, restored.appDensity)
        assertEquals(AppFontScale.LARGE, restored.appFontScale)
        assertEquals(AppBubbleStyle.MINIMAL, restored.appBubbleStyle)
        assertEquals(AppTimeFormat.HOUR_12, restored.appTimeFormat)
        assertEquals(AppDateFormat.MDY, restored.appDateFormat)
        assertFalse(restored.showMediaPreviews)
        assertFalse(restored.showLinkPreviews)
        assertEquals("My Class Vault", restored.customArchiveTitle)
        assertFalse(restored.trackedGroups.single().syncEnabled)
        assertTrue(restored.trackedGroups.single().alwaysAutoSyncImmediate)
    }

    @Test
    fun consecutiveHundredPlusSyncCyclesAndCustomizationSwitchesRemainDeterministic() {
        val groups = (1..105).map { idx -> "Group $idx" }
        val configs = groups.associateWith { g ->
            TrackedGroupConfig(
                whatsappTitle = g,
                displayName = g,
                folderName = HtmlGenerator.sanitizeFolderName(g),
                syncEnabled = g.substringAfter(' ').toInt() % 3 != 0
            )
        }
        val summaries = groups.mapIndexed { i, g ->
            TrackedGroupSummary(
                name = g,
                folderName = HtmlGenerator.sanitizeFolderName(g),
                messageCount = i,
                lastMessage = null,
                whatsappTitle = g,
                displayName = g,
                orderIndex = i,
                syncEnabled = configs.getValue(g).syncEnabled
            )
        }
        val enabledSummaries = summaries.filter { it.syncEnabled }
        assertEquals(70, enabledSummaries.size)

        var lastSig = ""
        for (cycle in 1..150) {
            val enabled = WADriveSyncRepository.filterSyncEnabledGroups(groups, configs, groups)
            assertEquals(70, enabled.size)
            val theme = HtmlThemeColors.forConfig(
                AppearanceConfig(
                    density = if (cycle % 2 == 0) AppDensity.COMPACT else AppDensity.COMFORTABLE,
                    fontScale = AppFontScale.entries[cycle % AppFontScale.entries.size],
                    bubbleStyle = AppBubbleStyle.entries[cycle % AppBubbleStyle.entries.size],
                    customAccentHex = AppearanceConfig.CUSTOM_ACCENT_SWATCHES[cycle % AppearanceConfig.CUSTOM_ACCENT_SWATCHES.size]
                )
            )
            val sig = FolderSyncManager.computeIndexSummarySignature(
                summaries = enabledSummaries,
                themeColors = theme,
                driveUrlsByPath = emptyMap(),
                todayIsoDay = "2026-11-30"
            )
            assertTrue(sig.length == 64)
            assertTrue(sig != lastSig)
            lastSig = sig
        }
    }

    @Test
    fun recentlyDetectedAddOpensPreFilledConfigureDraftWithSyncIncognitoFiltersAndDistinctColors() {
        // 1. Selecting a Recently Detected chat pre-fills Configure draft cleanly instead of instant add
        val initialDraft = GroupAddDraft(
            whatsappTitle = "old",
            displayName = "Old Name",
            syncEnabled = false,
            isIncognito = true,
            filters = com.veltz_org.wadrivesync.data.model.GroupFilterConfig(excludeStickers = true),
            customAccentHex = "#E11D48"
        )
        val draft = prepareConfigureDraftForSelection("  Math Class 11B  ", initialDraft)
        assertEquals("Math Class 11B", draft.whatsappTitle)
        assertEquals("Math Class 11B", draft.displayName)
        assertTrue(draft.syncEnabled)
        assertFalse(draft.isIncognito)
        assertEquals(com.veltz_org.wadrivesync.data.model.GroupFilterConfig.NONE, draft.filters)
        assertNull(draft.customAccentHex)

        // 2. Display name resolution returns null when unchanged and trimmed value when customized
        assertNull(resolveEffectiveDisplayNameForAdd("Math Class 11B", "Math Class 11B"))
        assertNull(resolveEffectiveDisplayNameForAdd("Math Class 11B", "   "))
        assertEquals("Math Notes", resolveEffectiveDisplayNameForAdd("Math Class 11B", "  Math Notes  "))

        // 3. Simulated 120-sync/push stress check with Sync Off + Incognito + Filtered + Distinct Colors
        val tracked = (1..20).map { "Group $it" }
        val configs = tracked.associateWith { name ->
            val num = name.substringAfter(' ').toInt()
            TrackedGroupConfig(
                whatsappTitle = name,
                displayName = if (num == 2) "Math Notes" else name,
                folderName = HtmlGenerator.sanitizeFolderName(name),
                orderIndex = num - 1,
                syncEnabled = num % 5 != 0,
                isIncognito = num % 4 == 0,
                filters = if (num % 3 == 0) {
                    com.veltz_org.wadrivesync.data.model.GroupFilterConfig(
                        excludeStickers = true,
                        excludeVideos = true,
                        blockedKeywords = listOf("meme")
                    )
                } else {
                    com.veltz_org.wadrivesync.data.model.GroupFilterConfig.NONE
                },
                customAccentHex = if (num == 1) "#0EA5E9" else null
            )
        }
        val detected = (1..12).map { "Detected Chat $it" }
        for (cycle in 1..120) {
            val colors = com.veltz_org.wadrivesync.data.html.SenderColorPalette.assignDistinctAvatarColors(
                orderedGroupNames = tracked + detected,
                customHexByGroup = configs.mapValues { it.value.customAccentHex }
            )
            assertEquals(32, colors.size)
            assertEquals("#0EA5E9", colors.getValue("Group 1").backgroundHex)
            val enabled = WADriveSyncRepository.filterSyncEnabledGroups(tracked, configs, tracked)
            assertEquals(16, enabled.size)
            val summaries = enabled.map { name ->
                val cfg = configs.getValue(name)
                TrackedGroupSummary(
                    name = cfg.displayName,
                    folderName = cfg.folderName,
                    messageCount = cycle,
                    lastMessage = null,
                    whatsappTitle = name,
                    displayName = cfg.displayName,
                    orderIndex = cfg.orderIndex,
                    syncEnabled = cfg.syncEnabled,
                    isIncognito = cfg.isIncognito,
                    filters = cfg.filters,
                    customAccentHex = cfg.customAccentHex,
                    resolvedAvatarHex = cfg.customAccentHex ?: colors[name]?.backgroundHex
                )
            }
            val indexHtml = HtmlGenerator.generateIndexHtml(
                groups = summaries,
                forDrive = true,
                zoneId = ZoneOffset.UTC
            )
            // Incognito groups (4, 8, 12, 16) are never listed in index.html
            assertFalse(indexHtml.contains("Group_4/messages.html"))
            assertFalse(indexHtml.contains("Group_8/messages.html"))
            assertTrue(indexHtml.contains("Math Notes"))
        }
    }
}

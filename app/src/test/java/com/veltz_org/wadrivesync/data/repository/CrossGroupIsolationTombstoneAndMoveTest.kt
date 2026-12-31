package com.veltz_org.wadrivesync.data.repository

import android.os.Build
import android.os.PowerManager
import com.veltz_org.wadrivesync.data.media.MediaSyncHelper
import com.veltz_org.wadrivesync.data.model.AppearanceConfig
import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.data.model.GroupFilterConfig
import com.veltz_org.wadrivesync.data.model.MediaAttachment
import com.veltz_org.wadrivesync.data.model.MediaCategory
import com.veltz_org.wadrivesync.data.model.TrackedGroupConfig
import com.veltz_org.wadrivesync.data.model.countMessagesForLocalDate
import com.veltz_org.wadrivesync.service.ExtractedMessageCandidate
import com.veltz_org.wadrivesync.service.NotificationFastFilterResult
import com.veltz_org.wadrivesync.service.NotificationParser
import com.veltz_org.wadrivesync.service.WhatsAppAccessibilityService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossGroupIsolationTombstoneAndMoveTest {

    @Test
    fun strictExactMatchGroupAttributionRejectsSeparatorAndSubstringBleed() {
        val tracked = listOf("Math", "Family", "Physics Class")
        val index = NotificationParser.TrackedGroupIndex.build(tracked)

        // Exact normalized matches (case, BiDi, trailing unread count) still match cleanly.
        assertEquals("Math", NotificationParser.matchTrackedGroup("Math", tracked))
        assertEquals("Math", NotificationParser.matchTrackedGroup("\u200Fmath (3 messages)\u200E", tracked))
        assertEquals("Math", index.match("Math (5 new messages)"))
        assertEquals("Physics Class", index.match("  Physics   Class "))

        // Loose separator splitting and substring/prefix/suffix variants MUST NEVER bleed across groups.
        val disallowedTitles = listOf(
            "School • Math",
            "Math • Homework",
            "Math | Grade 11",
            "Community · Family",
            "Family — Announcements",
            "Physics Class – Lab",
            "Math Advanced",
            "My Family",
            "Physics"
        )
        for (title in disallowedTitles) {
            assertNull("matchTrackedGroup must reject loose title: $title", NotificationParser.matchTrackedGroup(title, tracked))
            assertNull("TrackedGroupIndex.match must reject loose title: $title", index.match(title))
        }

        // Ambiguous normalized collision between two distinct tracked groups rejects fuzzy fallback.
        val collidingTracked = listOf("Team-A", "Team A")
        val collidingIndex = NotificationParser.TrackedGroupIndex.build(collidingTracked)
        assertEquals("Team-A", NotificationParser.matchTrackedGroup("Team-A", collidingTracked))
        assertEquals("Team A", NotificationParser.matchTrackedGroup("Team A", collidingTracked))
        assertNull(NotificationParser.matchTrackedGroup("Team! A", collidingTracked))
        assertNull(collidingIndex.match("Team! A"))
    }

    @Test
    fun fastFilterRejectsUntrackedConversationEvenWhenSenderMatchesTrackedContact() {
        val index = NotificationParser.TrackedGroupIndex.build(listOf("Alice", "Math Class"))
        val res = NotificationParser.fastFilterRawNotificationWithIndex(
            packageName = "com.whatsapp",
            isOngoing = false,
            category = "msg",
            isGroupSummary = false,
            rawConversationTitle = "Untracked School Parents",
            rawTitle = "Alice",
            rawText = "See you tomorrow",
            trackedIndex = index,
            hasBundledMessages = true
        )
        assertEquals(NotificationFastFilterResult.SKIP_UNTRACKED_CHAT, res)
    }

    @Test
    fun repositoryCrossGroupGateRejectsMismatchedConversationTitleAndBoundJidHijack() {
        val tracked = listOf("Group Alpha", "Group Beta")
        val baseCandidate = ExtractedMessageCandidate(
            groupName = "Group Alpha",
            senderName = "Dana",
            messageText = "Hello everyone",
            timestamp = 1_760_000_000_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true,
            verifiedConversationTitle = "Group Alpha",
            conversationKey = "120363000000001@g.us"
        )

        assertTrue(
            WADriveSyncRepository.isStrictlyVerifiedCandidateGroup(
                canonicalGroup = "Group Alpha",
                candidate = baseCandidate,
                trackedGroups = tracked,
                existingBoundGroupForConvKey = "Group Alpha"
            )
        )

        // Verified conversation title belongs to Group Beta -> strictly reject for Group Alpha.
        assertFalse(
            WADriveSyncRepository.isStrictlyVerifiedCandidateGroup(
                canonicalGroup = "Group Alpha",
                candidate = baseCandidate.copy(verifiedConversationTitle = "Group Beta"),
                trackedGroups = tracked,
                existingBoundGroupForConvKey = null
            )
        )

        // Colon title where right side matches tracked group (e.g. "Untracked: Group Alpha") must NOT pass.
        assertFalse(
            WADriveSyncRepository.isStrictlyVerifiedCandidateGroup(
                canonicalGroup = "Group Alpha",
                candidate = baseCandidate.copy(verifiedConversationTitle = "Untracked: Group Alpha"),
                trackedGroups = tracked,
                existingBoundGroupForConvKey = null
            )
        )

        // Valid "Group: Sender" verified title passes only when left matches group AND right matches sender.
        assertTrue(
            WADriveSyncRepository.isStrictlyVerifiedCandidateGroup(
                canonicalGroup = "Group Alpha",
                candidate = baseCandidate.copy(verifiedConversationTitle = "Group Alpha: Dana"),
                trackedGroups = tracked,
                existingBoundGroupForConvKey = null
            )
        )

        // Conversation JID already bound to active tracked Group Beta -> strictly reject bleed into Group Alpha.
        assertFalse(
            WADriveSyncRepository.isStrictlyVerifiedCandidateGroup(
                canonicalGroup = "Group Alpha",
                candidate = baseCandidate,
                trackedGroups = tracked,
                existingBoundGroupForConvKey = "Group Beta"
            )
        )

        // Untracked canonical group -> strictly reject.
        assertFalse(
            WADriveSyncRepository.isStrictlyVerifiedCandidateGroup(
                canonicalGroup = "Untracked Group",
                candidate = baseCandidate.copy(groupName = "Untracked Group", verifiedConversationTitle = "Untracked Group"),
                trackedGroups = tracked,
                existingBoundGroupForConvKey = null
            )
        )
    }

    @Test
    fun accessibilityHeaderTransitionGuardPreventsCrossGroupBleedDuringSwitch() {
        val settleMs = WhatsAppAccessibilityService.HEADER_TRANSITION_SETTLE_MS

        // 1. Entering Group A from Home defers capture until header stabilizes.
        val enterA = WhatsAppAccessibilityService.evaluateHeaderTransition(
            previous = WhatsAppAccessibilityService.Companion.HeaderTransitionState(),
            observedGroup = "Group A",
            nowMs = 1_000L,
            settleMs = settleMs
        )
        assertFalse(enterA.allowCaptureNow)
        assertEquals("Group A", enterA.nextState.pendingGroup)
        assertNull(enterA.nextState.confirmedGroup)

        // 2. Too early during transition animation -> still blocked.
        val stillSettlingA = WhatsAppAccessibilityService.evaluateHeaderTransition(
            previous = enterA.nextState,
            observedGroup = "Group A",
            nowMs = 1_000L + settleMs - 50L,
            settleMs = settleMs
        )
        assertFalse(stillSettlingA.allowCaptureNow)

        // 3. Settled on Group A -> capture permitted.
        val confirmedA = WhatsAppAccessibilityService.evaluateHeaderTransition(
            previous = stillSettlingA.nextState,
            observedGroup = "Group A",
            nowMs = 1_000L + settleMs,
            settleMs = settleMs
        )
        assertTrue(confirmedA.allowCaptureNow)
        assertEquals("Group A", confirmedA.nextState.confirmedGroup)

        // 4. Subsequent scrolls inside settled Group A capture immediately.
        val scrollInA = WhatsAppAccessibilityService.evaluateHeaderTransition(
            previous = confirmedA.nextState,
            observedGroup = "Group A",
            nowMs = 2_000L,
            settleMs = settleMs
        )
        assertTrue(scrollInA.allowCaptureNow)

        // 5. Switching from Group A -> Group B immediately blocks capture until Group B settles.
        val switchToB = WhatsAppAccessibilityService.evaluateHeaderTransition(
            previous = scrollInA.nextState,
            observedGroup = "Group B",
            nowMs = 2_100L,
            settleMs = settleMs
        )
        assertFalse(switchToB.allowCaptureNow)
        assertNull(switchToB.nextState.confirmedGroup)
        assertEquals("Group B", switchToB.nextState.pendingGroup)

        // 6. Settled on Group B -> capture permitted strictly for Group B.
        val confirmedB = WhatsAppAccessibilityService.evaluateHeaderTransition(
            previous = switchToB.nextState,
            observedGroup = "Group B",
            nowMs = 2_100L + settleMs,
            settleMs = settleMs
        )
        assertTrue(confirmedB.allowCaptureNow)
        assertEquals("Group B", confirmedB.nextState.confirmedGroup)
    }

    @Test
    fun deletionTombstonesBlockScannerReimportWithinGroupWithoutAffectingOtherGroups() {
        val ts = 1_760_001_200_000L // exact minute boundary
        val deletedMsg = CapturedMessage(
            id = "msg-del-1",
            groupName = "Study Group",
            senderName = "Noa",
            messageText = "Homework is due Friday!",
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            isFromSelf = false
        )
        val tombstone = WADriveSyncRepository.buildDeletionTombstone("Study Group", deletedMsg, deletedAtMs = ts + 5_000L)
        val tombstones = listOf(tombstone)

        // Re-scan by Accessibility 1 minute drifted (clock rounding) with same normalized sender & text -> BLOCKED.
        val reimportedA11y = ExtractedMessageCandidate(
            groupName = "Study Group",
            senderName = "~Noa",
            messageText = "  Homework is due Friday! ",
            timestamp = ts + 60_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = false
        )
        assertTrue(WADriveSyncRepository.isCandidateBlockedByTombstones("Study Group", reimportedA11y, tombstones))

        // Pending event replay with exact message ID -> BLOCKED.
        assertTrue(WADriveSyncRepository.isMessageBlockedByTombstones("Study Group", deletedMsg, tombstones))

        // Identical message in a DIFFERENT group -> NOT blocked (tombstones are strictly group-scoped).
        val sameTextOtherGroup = reimportedA11y.copy(groupName = "Other Group")
        assertFalse(WADriveSyncRepository.isCandidateBlockedByTombstones("Other Group", sameTextOtherGroup, tombstones))

        // Same text sent hours later in the same group -> NOT blocked (outside +/- 2 min window).
        val muchLaterMsg = reimportedA11y.copy(timestamp = ts + 3L * 60L * 60_000L)
        assertFalse(WADriveSyncRepository.isCandidateBlockedByTombstones("Study Group", muchLaterMsg, tombstones))
    }

    @Test
    fun moveMessagesToGroupRehomesChronologicallyAndGeneratesSourceTombstones() {
        val m1 = CapturedMessage(
            id = "a1",
            groupName = "Group A",
            senderName = "Dan",
            messageText = "Belongs in A",
            timestamp = 1_760_000_060_000L,
            sourcePackage = "com.whatsapp"
        )
        val m2 = CapturedMessage(
            id = "a2",
            groupName = "Group A",
            senderName = "Maya",
            messageText = "Accidentally captured in A",
            timestamp = 1_760_000_120_000L,
            sourcePackage = "com.whatsapp"
        )
        val m3 = CapturedMessage(
            id = "a3",
            groupName = "Group A",
            senderName = "You",
            messageText = "Follow-up meant for B",
            timestamp = 1_760_000_240_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true
        )
        val bEarlier = CapturedMessage(
            id = "b1",
            groupName = "Group B",
            senderName = "Eli",
            messageText = "First in B",
            timestamp = 1_760_000_030_000L,
            sourcePackage = "com.whatsapp"
        )
        val bMiddle = CapturedMessage(
            id = "b2",
            groupName = "Group B",
            senderName = "Eli",
            messageText = "Middle in B",
            timestamp = 1_760_000_180_000L,
            sourcePackage = "com.whatsapp"
        )

        val initial = mapOf(
            "Group A" to listOf(m1, m2, m3),
            "Group B" to listOf(bEarlier, bMiddle)
        )

        val moved = WADriveSyncRepository.applyMoveMessagesToGroupState(
            messagesByGroup = initial,
            sourceGroup = "Group A",
            targetGroup = "Group B",
            messageIds = setOf("a2", "a3")
        )

        assertEquals(2, moved.movedOriginalMessages.size)
        assertEquals(2, moved.movedTargetMessages.size)
        assertEquals(2, moved.sourceTombstones.size)

        // Source retains only non-moved message.
        val remainingA = moved.updatedMessagesByGroup["Group A"].orEmpty()
        assertEquals(listOf("a1"), remainingA.map { it.id })

        // Target has all 4 messages in strict chronological order with updated groupName.
        val updatedB = moved.updatedMessagesByGroup["Group B"].orEmpty()
        assertEquals(4, updatedB.size)
        assertEquals(
            listOf("First in B", "Accidentally captured in A", "Middle in B", "Follow-up meant for B"),
            updatedB.map { it.messageText }
        )
        assertTrue(updatedB.all { it.groupName == "Group B" })

        // Source tombstones prevent scanners from re-importing moved messages back into Group A.
        val reimportA = ExtractedMessageCandidate(
            groupName = "Group A",
            senderName = "Maya",
            messageText = "Accidentally captured in A",
            timestamp = m2.timestamp,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false
        )
        assertTrue(WADriveSyncRepository.isCandidateBlockedByTombstones("Group A", reimportA, moved.sourceTombstones))
        assertFalse(WADriveSyncRepository.isCandidateBlockedByTombstones("Group B", reimportA.copy(groupName = "Group B"), moved.sourceTombstones))

        // Moving into same group is a safe no-op.
        val noop = WADriveSyncRepository.applyMoveMessagesToGroupState(
            messagesByGroup = initial,
            sourceGroup = "Group A",
            targetGroup = "Group A",
            messageIds = setOf("a1")
        )
        assertTrue(noop.movedOriginalMessages.isEmpty())
        assertEquals(initial, noop.updatedMessagesByGroup)
    }

    @Test
    fun activeThermalProtectionCombinesPowerManagerStatusAndBatteryTemperature() {
        // Cool device (LIGHT + 39.9°C) -> NOT throttled.
        assertFalse(
            MediaSyncHelper.isThermalThrottledSignals(
                thermalStatus = PowerManager.THERMAL_STATUS_LIGHT,
                sdkInt = Build.VERSION_CODES.Q,
                batteryTempTenthsC = 399
            )
        )
        // High battery temperature while charging (40.0°C) throttles even if PowerManager still reports LIGHT.
        assertTrue(
            MediaSyncHelper.isThermalThrottledSignals(
                thermalStatus = PowerManager.THERMAL_STATUS_LIGHT,
                sdkInt = Build.VERSION_CODES.Q,
                batteryTempTenthsC = 400
            )
        )
        // High battery temperature throttles on pre-API-29 devices too.
        assertTrue(
            MediaSyncHelper.isThermalThrottledSignals(
                thermalStatus = PowerManager.THERMAL_STATUS_NONE,
                sdkInt = Build.VERSION_CODES.P,
                batteryTempTenthsC = 415
            )
        )
        // PowerManager MODERATE+ throttles even when battery temp is null/cool.
        assertTrue(
            MediaSyncHelper.isThermalThrottledSignals(
                thermalStatus = PowerManager.THERMAL_STATUS_MODERATE,
                sdkInt = Build.VERSION_CODES.Q,
                batteryTempTenthsC = 360
            )
        )
    }

    @Test
    fun imageAttachmentsWithGenericBinaryMimeClassifyAsImagesNeverDocuments() {
        assertEquals(MediaCategory.IMAGES, MediaCategory.fromMimeType("application/octet-stream", "IMG-20261115-WA0011.jpg"))
        assertEquals(MediaCategory.IMAGES, MediaCategory.fromMimeType("*/*", "photo_01.png"))
        assertEquals(MediaCategory.IMAGES, MediaCategory.fromMimeType(null, "IMG-20261115-WA0011.jpeg"))
        assertEquals(MediaCategory.IMAGES, MediaCategory.fromMimeType("application/octet-stream", "IMG-20261115-WA0012.webp"))
        assertEquals(MediaCategory.IMAGES, MediaCategory.fromMimeType("application/octet-stream", "scan.heic"))
        assertEquals(MediaCategory.STICKERS, MediaCategory.fromMimeType("application/octet-stream", "STK-20261115-WA0001.webp"))
        assertEquals(MediaCategory.DOCUMENTS, MediaCategory.fromMimeType("application/pdf", "homework.pdf"))

        assertTrue(MediaCategory.isRenderableImageAttachment(MediaCategory.DOCUMENTS, "application/octet-stream", "IMG-20261115-WA0011.jpg"))
        assertFalse(MediaCategory.isRenderableImageAttachment(MediaCategory.DOCUMENTS, "application/pdf", "notes.pdf"))
    }

    @Test
    fun todayBadgeCountExcludesDeletedAndInvalidTimestampMessages() {
        val zone = java.time.ZoneOffset.UTC
        val dayTs = java.time.LocalDate.of(2026, 11, 15).atTime(10, 0).toInstant(zone).toEpochMilli()
        val targetDate = java.time.LocalDate.of(2026, 11, 15)
        val messages = listOf(
            CapturedMessage("1", "Group A", "Dan", "Live message", dayTs, "com.whatsapp"),
            CapturedMessage("2", "Group A", "Dan", "Deleted message", dayTs + 1000L, "com.whatsapp", isDeleted = true),
            CapturedMessage("3", "Group A", "Dan", "Zero ts ghost", 0L, "com.whatsapp")
        )
        assertEquals(1, countMessagesForLocalDate(messages, zoneId = zone, targetDate = targetDate))
    }

    @Test
    fun hardSixtySecondSyncCooldownComputesRemainingClampAndDeferredDelayAccurately() {
        assertEquals(60_000L, WADriveSyncRepository.HARD_SYNC_COOLDOWN_MS)
        val now = 1_760_000_000_000L
        val until = WADriveSyncRepository.computeNextCooldownUntilMs(now)
        assertEquals(now + 60_000L, until)

        assertEquals(60_000L, WADriveSyncRepository.computeRemainingCooldownMs(until, now))
        assertEquals(60, WADriveSyncRepository.computeRemainingCooldownSeconds(until, now))
        assertEquals(15_200L, WADriveSyncRepository.computeRemainingCooldownMs(until, now + 44_800L))
        assertEquals(16, WADriveSyncRepository.computeRemainingCooldownSeconds(until, now + 44_800L))
        assertEquals(0L, WADriveSyncRepository.computeRemainingCooldownMs(until, now + 60_000L))
        assertEquals(0, WADriveSyncRepository.computeRemainingCooldownSeconds(until, now + 60_000L))

        // Deferred burst delay must respect remaining cooldown floor even when requestedDelay is smaller.
        assertEquals(40_000L, WADriveSyncRepository.computeCooldownDeferredDelayMs(750L, until, now + 20_000L))
        assertEquals(45_000L, WADriveSyncRepository.computeCooldownDeferredDelayMs(45_000L, until, now + 20_000L))

        // Persisted clock-skew clamping prevents stuck infinite cooldowns.
        assertEquals(now + 60_000L, WADriveSyncRepository.clampPersistedCooldownUntilMs(now + 999_999L, now))
        assertEquals(0L, WADriveSyncRepository.clampPersistedCooldownUntilMs(now - 5_000L, now))
    }

    @Test
    fun smartSyncEverythingSyncsOnlyChangedOrPendingGroupsAndSkipsUpToDateGroups() {
        val tracked = listOf("UpToDateGroup", "DirtyNewMsgGroup", "UnlinkedMediaGroup", "NeverSyncedGroup", "DisabledGroup")
        val configs = mapOf(
            "UpToDateGroup" to TrackedGroupConfig("UpToDateGroup", "UpToDateGroup", "UpToDateGroup", syncEnabled = true),
            "DirtyNewMsgGroup" to TrackedGroupConfig("DirtyNewMsgGroup", "DirtyNewMsgGroup", "DirtyNewMsgGroup", syncEnabled = true),
            "UnlinkedMediaGroup" to TrackedGroupConfig("UnlinkedMediaGroup", "UnlinkedMediaGroup", "UnlinkedMediaGroup", syncEnabled = true),
            "NeverSyncedGroup" to TrackedGroupConfig("NeverSyncedGroup", "NeverSyncedGroup", "NeverSyncedGroup", syncEnabled = true),
            "DisabledGroup" to TrackedGroupConfig("DisabledGroup", "DisabledGroup", "DisabledGroup", syncEnabled = false)
        )
        val appearanceSig = AppearanceConfig().toDriveSignature()
        val msgUpToDate = CapturedMessage(
            id = "u1",
            groupName = "UpToDateGroup",
            senderName = "Dan",
            messageText = "All good",
            timestamp = 1_760_000_000_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(MediaCategory.IMAGES, "Images/IMG-1.jpg", "image/jpeg", "IMG-1.jpg", "data:image/jpeg;base64,AAA", driveFileId = "file-id-1")
            )
        )
        val msgUnlinked = CapturedMessage(
            id = "m1",
            groupName = "UnlinkedMediaGroup",
            senderName = "Maya",
            messageText = "Photo",
            timestamp = 1_760_000_010_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(MediaCategory.IMAGES, "Images/IMG-2.jpg", "image/jpeg", "IMG-2.jpg", null, driveFileId = null)
            )
        )
        val messagesByGroup = mapOf(
            "UpToDateGroup" to listOf(msgUpToDate),
            "DirtyNewMsgGroup" to listOf(msgUpToDate.copy(id = "d1", groupName = "DirtyNewMsgGroup")),
            "UnlinkedMediaGroup" to listOf(msgUnlinked),
            "NeverSyncedGroup" to listOf(msgUpToDate.copy(id = "n1", groupName = "NeverSyncedGroup")),
            "DisabledGroup" to listOf(msgUpToDate.copy(id = "x1", groupName = "DisabledGroup"))
        )
        val driveLinks = mapOf(
            "UpToDateGroup" to "https://drive.google.com/file/d/link-u/view",
            "DirtyNewMsgGroup" to "https://drive.google.com/file/d/link-d/view",
            "UnlinkedMediaGroup" to "https://drive.google.com/file/d/link-m/view",
            "NeverSyncedGroup" to ""
        )
        val currentSigs = tracked.associateWith { g ->
            WADriveSyncRepository.computeGroupSyncSignature(
                groupName = g,
                displayName = g,
                folderName = g,
                driveLink = driveLinks[g].orEmpty(),
                pinnedMessage = null,
                isIncognito = false,
                filters = GroupFilterConfig.NONE,
                customAccentHex = null,
                appearanceDriveSignature = appearanceSig,
                messages = messagesByGroup[g].orEmpty()
            )
        }
        val lastSyncedSigs = mapOf(
            "UpToDateGroup" to currentSigs.getValue("UpToDateGroup"),
            "DirtyNewMsgGroup" to "old-stale-signature",
            "UnlinkedMediaGroup" to currentSigs.getValue("UnlinkedMediaGroup")
            // NeverSyncedGroup intentionally absent
        )

        val plan = WADriveSyncRepository.planSmartSyncEverythingGroups(
            trackedGroups = tracked,
            configs = configs,
            messagesByGroup = messagesByGroup,
            driveLinksByGroup = driveLinks,
            pendingDirtyGroups = emptySet(),
            currentSignaturesByGroup = currentSigs,
            lastSyncedSignaturesByGroup = lastSyncedSigs,
            driveLinkerConnected = true,
            appearanceChanged = false
        )

        assertEquals(listOf("DirtyNewMsgGroup", "UnlinkedMediaGroup", "NeverSyncedGroup"), plan.groupsToSync)
        assertEquals(listOf("UpToDateGroup"), plan.skippedUpToDateGroups)
        assertEquals(listOf("DisabledGroup"), plan.disabledGroups)

        // When appearance changes globally, even UpToDateGroup is included so Drive HTML theme updates.
        val themeChangedPlan = WADriveSyncRepository.planSmartSyncEverythingGroups(
            trackedGroups = tracked,
            configs = configs,
            messagesByGroup = messagesByGroup,
            driveLinksByGroup = driveLinks,
            pendingDirtyGroups = emptySet(),
            currentSignaturesByGroup = currentSigs,
            lastSyncedSignaturesByGroup = lastSyncedSigs,
            driveLinkerConnected = true,
            appearanceChanged = true
        )
        assertTrue(themeChangedPlan.groupsToSync.contains("UpToDateGroup"))
        assertTrue(themeChangedPlan.skippedUpToDateGroups.isEmpty())
    }

    @Test
    fun outgoingRichLinkPreviewInDirectChatIsAttributedToSelfInBothLtrAndRtl() {
        // Explicit delivery checkmarks / read receipts always classify as outgoing.
        assertTrue(WhatsAppAccessibilityService.isDeliveryStatusIndicator("17:13 ✓✓"))
        assertTrue(WhatsAppAccessibilityService.isDeliveryStatusIndicator("נקראה"))
        assertTrue(WhatsAppAccessibilityService.isDeliveryStatusIndicator("", "com.whatsapp:id/read_receipt", "android.widget.ImageView"))

        // Wide outgoing Moovit-style rich link preview in 1-on-1 chat (LTR) without exposed tick icon -> You.
        assertTrue(
            WhatsAppAccessibilityService.shouldMarkBubbleAsSelf(
                leftSpace = 220,
                rightSpace = 36,
                screenWidth = 1080,
                hasDeliveryStatus = false,
                explicitYouSender = false,
                hasIncomingSenderHeader = false,
                allowDirectLinkPreviewEdgeFallback = true,
                isUiRtl = false
            )
        )
        // Incoming link preview in 1-on-1 chat (LTR, anchored left) -> stays incoming (Mom).
        assertFalse(
            WhatsAppAccessibilityService.shouldMarkBubbleAsSelf(
                leftSpace = 36,
                rightSpace = 220,
                screenWidth = 1080,
                hasDeliveryStatus = false,
                explicitYouSender = false,
                hasIncomingSenderHeader = false,
                allowDirectLinkPreviewEdgeFallback = true,
                isUiRtl = false
            )
        )
        // Outgoing link preview in Hebrew RTL 1-on-1 chat (anchored left) -> You.
        assertTrue(
            WhatsAppAccessibilityService.shouldMarkBubbleAsSelf(
                leftSpace = 36,
                rightSpace = 220,
                screenWidth = 1080,
                hasDeliveryStatus = false,
                explicitYouSender = false,
                hasIncomingSenderHeader = false,
                allowDirectLinkPreviewEdgeFallback = true,
                isUiRtl = true
            )
        )
        // Incoming link preview in Hebrew RTL 1-on-1 chat (anchored right) -> stays incoming.
        assertFalse(
            WhatsAppAccessibilityService.shouldMarkBubbleAsSelf(
                leftSpace = 220,
                rightSpace = 36,
                screenWidth = 1080,
                hasDeliveryStatus = false,
                explicitYouSender = false,
                hasIncomingSenderHeader = false,
                allowDirectLinkPreviewEdgeFallback = true,
                isUiRtl = true
            )
        )
    }

    @Test
    fun longEnglishGroupTitlesEllipsizedInToolbarAndDisplayAliasesMatchStrictlyWithoutAmbiguity() {
        val longTitle = "9th grade English with Teacher"
        val tracked = listOf(longTitle, "Math Class", "Family")
        val index = NotificationParser.TrackedGroupIndex.build(
            trackedGroups = tracked,
            aliasesByCanonicalGroup = mapOf(longTitle to listOf("EnglishAlias"))
        )

        // Exact mixed-case, display alias, and ellipsized WhatsApp toolbar headers resolve cleanly.
        assertEquals(longTitle, index.match("9TH GRADE ENGLISH WITH TEACHER"))
        assertEquals(longTitle, index.match("EnglishAlias"))
        assertEquals(longTitle, NotificationParser.matchTrackedGroup("9th grade English with Tea…", tracked))
        assertEquals(longTitle, index.match("9th grade English with Tea..."))

        // Toolbar candidate picker preserves ellipsized :id/conversation_contact_name for tracked long groups.
        val picked = WhatsAppAccessibilityService.pickBestToolbarTitleCandidate(
            candidates = listOf(
                WhatsAppAccessibilityService.ToolbarTitleCandidate(
                    text = "9th grade English with Tea...",
                    top = 80,
                    bottom = 140,
                    left = 120,
                    right = 760,
                    resId = "com.whatsapp:id/conversation_contact_name"
                )
            ),
            trackedGroups = tracked
        )
        assertEquals("9th grade English with Tea...", picked?.text)
        assertEquals(longTitle, index.match(picked?.text))

        // Short (<12 chars) or ambiguous ellipsized prefixes MUST still be rejected.
        assertNull(NotificationParser.matchTrackedGroup("9th grade...", tracked))
        val ambiguousTracked = listOf("9th grade English Section A", "9th grade English Section B")
        assertNull(NotificationParser.matchTrackedGroup("9th grade English Sect…", ambiguousTracked))
    }

    @Test
    fun enrichBodyWithSpannedUrlsUpgradesBareDomainsAndTruncatedHttpUrlsInPlace() {
        val fullReel = "https://www.instagram.com/reel/DeEkVETM8N5/?dmpr=azhrOHRqd2ZwbXl0"
        val bareBody = "Cool reel\nwww.instagram.com"
        val upgradedBare = NotificationParser.enrichBodyWithSpannedUrls(bareBody, listOf(fullReel))
        assertTrue("Bare domain line must be replaced with full reel URL", upgradedBare.contains(fullReel))
        assertFalse("Bare domain line must not remain standalone", upgradedBare.lines().any { it.trim() == "www.instagram.com" })

        val bareHttpBody = "Check this\nhttps://www.instagram.com"
        val upgradedBareHttp = NotificationParser.enrichBodyWithSpannedUrls(bareHttpBody, listOf(fullReel))
        assertTrue("Shorter HTTP prefix must be upgraded to full URL", upgradedBareHttp.contains(fullReel))

        val fullDoc = "https://docs.google.com/document/d/1UB-vsUO1renx5c1obHNGW0kKRCPQtcpEtjqXg9qzAsI/edit?tab=t.0"
        val truncatedDocBody = "Homework:\nhttps://docs.google.com/document/d/1UB-vsUO1renx5c..."
        val upgradedTruncated = NotificationParser.enrichBodyWithSpannedUrls(truncatedDocBody, listOf(fullDoc))
        assertTrue("Ellipsis-truncated HTTP URL must be replaced with full URL", upgradedTruncated.contains(fullDoc))
        assertFalse("Ellipsis-truncated URL must be removed", upgradedTruncated.contains("1UB-vsUO1renx5c..."))

        val fullYoutube = "https://youtu.be/dQw4w9WgXcQ?si=abc123"
        val ytBody = "Video title\nyoutu.be"
        val upgradedYt = NotificationParser.enrichBodyWithSpannedUrls(ytBody, listOf(fullYoutube))
        assertTrue("youtu.be bare domain must upgrade to full video URL", upgradedYt.contains(fullYoutube))

        val alreadyFull = NotificationParser.enrichBodyWithSpannedUrls(fullReel, listOf(fullReel))
        assertEquals("Already-full URL must not be duplicated", fullReel, alreadyFull)
    }
}

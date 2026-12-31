package com.veltz_org.wadrivesync.data.security

import com.veltz_org.wadrivesync.data.html.HtmlGenerator
import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.data.model.GroupFilterConfig
import com.veltz_org.wadrivesync.data.model.GroupFilterPreset
import com.veltz_org.wadrivesync.data.model.MediaAttachment
import com.veltz_org.wadrivesync.data.model.MediaCategory
import com.veltz_org.wadrivesync.data.model.MessageAnomalyReconciler
import com.veltz_org.wadrivesync.service.NotificationParser
import com.veltz_org.wadrivesync.updater.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

class PrivateEncryptedStorageAndReconcilerTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun encryptedFileAndLineAndStreamOperationsHidePlaintextAndDecryptAccurately() {
        val dir = tempFolder.newFolder("private_vault")
        PrivateEncryptedStorage.ensureNoMediaMarker(dir)
        assertTrue(File(dir, ".nomedia").exists())

        val htmlFile = File(dir, "messages.html")
        val secretContent = "<html><body>שלום @Alice check https://example.org/doc.pdf</body></html>"
        PrivateEncryptedStorage.writeEncryptedText(htmlFile, secretContent)

        assertTrue(PrivateEncryptedStorage.isEncryptedFile(htmlFile))
        val rawDiskText = htmlFile.readBytes().toString(StandardCharsets.UTF_8)
        assertFalse("Ciphertext must not expose plaintext", rawDiskText.contains("example.org"))
        assertFalse("Ciphertext must not expose HTML markers", rawDiskText.contains("<body>"))

        assertEquals(secretContent, PrivateEncryptedStorage.readEncryptedText(htmlFile))
        val plainBytes = secretContent.toByteArray(StandardCharsets.UTF_8)
        assertEquals(plainBytes.size.toLong(), PrivateEncryptedStorage.readableLength(htmlFile))

        val streamed = PrivateEncryptedStorage.openReadableStream(htmlFile).use {
            it.readBytes().toString(StandardCharsets.UTF_8)
        }
        assertEquals(secretContent, streamed)

        val expectedDigest = MessageDigest.getInstance("SHA-256")
            .digest(plainBytes)
            .joinToString("") { "%02x".format(it) }
        assertEquals(expectedDigest, PrivateEncryptedStorage.computeReadableSha256(htmlFile))

        // Secret string encryption
        val secretUrl = "https://script.google.com/macros/s/EXAMPLE_DEPLOYMENT_ID/exec"
        val encUrl = PrivateEncryptedStorage.encryptSecretString(secretUrl)
        assertFalse(encUrl.contains("script.google.com"))
        assertEquals(secretUrl, PrivateEncryptedStorage.decryptSecretString(encUrl))

        // Line log append + decrypt
        val logFile = File(dir, "diag.log")
        PrivateEncryptedStorage.appendEncryptedLines(logFile, listOf("line one", "line two"))
        assertFalse(logFile.readText(StandardCharsets.UTF_8).contains("line one"))
        assertEquals(listOf("line one", "line two"), PrivateEncryptedStorage.readEncryptedLines(logFile))
    }

    @Test
    fun anomalyReconcilerCleansReplyGhostsMentionsOrderingAndFlagsIncompleteItems() {
        val baseTs = 1_765_000_000_000L
        val ghost = CapturedMessage(
            id = "ghost_1",
            groupName = "Study",
            senderName = "⤷ You got a reply",
            messageText = "You got a reply",
            timestamp = baseTs + 5000L,
            sourcePackage = "com.whatsapp"
        )
        val hebrewGhost = CapturedMessage(
            id = "ghost_he",
            groupName = "Study",
            senderName = "אנונימי",
            messageText = "קיבלת תגובה",
            timestamp = baseTs + 5500L,
            sourcePackage = "com.whatsapp"
        )
        val leakedReply = CapturedMessage(
            id = "msg_b",
            groupName = "Study",
            senderName = "Dana",
            messageText = "⤷ You got a reply\nHey @Alice @Bob check notes",
            timestamp = baseTs + 2000L,
            sourcePackage = "com.whatsapp",
            occurrenceOrdinal = 2
        )
        val collidingOlder = CapturedMessage(
            id = "msg_a",
            groupName = "Study",
            senderName = "Eli",
            messageText = "First message",
            timestamp = baseTs + 2000L,
            sourcePackage = "com.whatsapp",
            occurrenceOrdinal = 1
        )
        val emptyPoll = CapturedMessage(
            id = "poll_empty",
            groupName = "Study",
            senderName = "Mod",
            messageText = "Poll: When do we meet?",
            timestamp = baseTs + 3000L,
            sourcePackage = "com.whatsapp"
        )

        val result = MessageAnomalyReconciler.reconcileGroupMessages(
            listOf(ghost, hebrewGhost, leakedReply, collidingOlder, emptyPoll)
        )

        assertTrue(result.changed)
        assertEquals(2, result.removedReplyGhosts)
        assertEquals(1, result.repairedBodyPrefixes)
        assertEquals(1, result.repairedMentions)
        assertEquals(1, result.repairedTimestamps)
        assertEquals(listOf("poll_empty"), result.emptyPollIds)

        assertEquals(listOf("msg_a", "msg_b", "poll_empty"), result.messages.map { it.id })
        assertTrue(result.messages[0].timestamp < result.messages[1].timestamp)
        assertEquals("Hey @Alice @Bob check notes", result.messages[1].messageText)
        assertTrue(result.messages[1].mentions.containsAll(listOf("@Alice", "@Bob")))
    }

    @Test
    fun notificationParserEnrichesUrlsExtractsMentionsAndMatchesCommunityTitles() {
        assertTrue(NotificationParser.isReplyTeaserNoise("⤷ You got a reply"))
        assertTrue(NotificationParser.isReplyTeaserNoise("קיבלת תגובה"))
        assertFalse(NotificationParser.isReplyTeaserNoise("Let's meet tomorrow"))

        val enriched = NotificationParser.enrichBodyWithSpannedUrls(
            rawBody = "Watch this tutorial: youtube.com",
            embeddedUrls = listOf("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        )
        assertTrue(enriched.contains("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))

        val mentions = NotificationParser.extractMentions("Ping @Alice and @Bob or mail dev@example.com")
        assertTrue(mentions.contains("@Alice"))
        assertTrue(mentions.contains("@Bob"))
        assertFalse(mentions.any { it.contains("example.com") })

        val tracked = listOf("CS101 Announcements", "Study Group")
        assertEquals(
            "CS101 Announcements",
            NotificationParser.matchTrackedGroup("CS101 Announcements (2 messages)", tracked)
        )
        assertEquals(
            "Study Group",
            NotificationParser.matchTrackedGroup("\u200Fstudy   group\u200E", tracked)
        )
        // Strict exact-match group isolation: never loosely match separator-split composite titles.
        assertNull(NotificationParser.matchTrackedGroup("Engineering Hub • CS101 Announcements", tracked))
        assertNull(NotificationParser.matchTrackedGroup("University | Study Group", tracked))
    }

    @Test
    fun groupPresetsBlockedSendersDocsLinksFilterAndVaultObfuscationWork() {
        val study = GroupFilterConfig.NONE.applyPreset(GroupFilterPreset.STUDY_MODE)
        assertEquals(GroupFilterPreset.STUDY_MODE, study.activePresetOrNull())
        assertTrue(study.excludeStickers)
        assertTrue(study.excludeAudio)
        assertFalse(study.excludeVideos)

        val docsLinks = GroupFilterConfig.NONE.applyPreset(GroupFilterPreset.DOCS_AND_LINKS)
        assertEquals(GroupFilterPreset.DOCS_AND_LINKS, docsLinks.activePresetOrNull())
        assertTrue(docsLinks.onlyDocsAndLinks)

        val plainChitChat = CapturedMessage(
            id = "c1",
            groupName = "CS101",
            senderName = "Chatter",
            messageText = "good morning everyone!",
            timestamp = 1_765_000_000_000L,
            sourcePackage = "com.whatsapp"
        )
        val docMessage = CapturedMessage(
            id = "c2",
            groupName = "CS101",
            senderName = "Prof",
            messageText = "Syllabus.pdf",
            timestamp = 1_765_000_001_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(MediaAttachment(MediaCategory.DOCUMENTS, "Documents/Syllabus.pdf", "application/pdf", "Syllabus.pdf"))
        )
        val urlMessage = CapturedMessage(
            id = "c3",
            groupName = "CS101",
            senderName = "TA",
            messageText = "Lab notes https://cs.example.edu/lab1",
            timestamp = 1_765_000_002_000L,
            sourcePackage = "com.whatsapp"
        )
        assertTrue(HtmlGenerator.shouldFilterOutMessage(plainChitChat, docsLinks))
        assertFalse(HtmlGenerator.shouldFilterOutMessage(docMessage, docsLinks))
        assertFalse(HtmlGenerator.shouldFilterOutMessage(urlMessage, docsLinks))

        val senderFilter = GroupFilterConfig(blockedSenders = listOf("SpamBot"))
        val spamMsg = urlMessage.copy(id = "c4", senderName = "SpamBot")
        assertTrue(HtmlGenerator.shouldFilterOutMessage(spamMsg, senderFilter))
        assertFalse(HtmlGenerator.shouldFilterOutMessage(urlMessage, senderFilter))

        val vault1 = HtmlGenerator.buildObfuscatedFolderName("Secret Chat")
        val vault2 = HtmlGenerator.buildObfuscatedFolderName("Secret Chat")
        assertEquals(vault1, vault2)
        assertTrue(vault1.startsWith("vault_"))
        assertEquals(18, vault1.length) // "vault_" + 12 hex chars
        assertNotEquals("Secret_Chat", vault1)
    }

    @Test
    fun appUpdaterParsesAndVerifiesSha256ChecksumsCleanly() {
        val releaseJson = """
            [{
              "tag_name": "v1.0.134",
              "name": "WADriveSync v1.0.134",
              "draft": false,
              "body": "Release notes",
              "assets": [
                {
                  "name": "WADriveSync-v1.0.134-build134.apk",
                  "url": "https://api.github.com/repos/veltz-org/WAdrivesync/releases/assets/1001",
                  "browser_download_url": "https://github.com/veltz-org/WAdrivesync/releases/download/v1.0.134/WADriveSync-v1.0.134-build134.apk"
                },
                {
                  "name": "WADriveSync-v1.0.134-build134.apk.sha256",
                  "url": "https://api.github.com/repos/veltz-org/WAdrivesync/releases/assets/1002",
                  "browser_download_url": "https://github.com/veltz-org/WAdrivesync/releases/download/v1.0.134/WADriveSync-v1.0.134-build134.apk.sha256"
                }
              ]
            }]
        """.trimIndent()
        val parsed = AppUpdater.parseReleasesResponse(
            jsonBody = releaseJson,
            currentBuild = 133,
            currentVersionName = "1.0.133",
            useAuthenticatedAssetUrl = true
        )
        assertTrue(parsed.hasUpdate)
        assertEquals(134, parsed.latestBuildNumber)
        assertEquals("https://api.github.com/repos/veltz-org/WAdrivesync/releases/assets/1002", parsed.sha256DownloadUrl)
        assertEquals(
            "https://github.com/veltz-org/WAdrivesync/releases/download/v1.0.134/WADriveSync-v1.0.134-build134.apk.sha256",
            parsed.fallbackSha256DownloadUrl
        )

        val tempApk = tempFolder.newFile("sample.apk")
        tempApk.writeText("hello-apk", StandardCharsets.UTF_8)
        val computed = AppUpdater.computeFileSha256(tempApk)
        val shaFileContent = "${computed.uppercase()}  WADriveSync-v1.0.134-build134.apk\n"
        assertEquals(computed, AppUpdater.parseExpectedSha256(shaFileContent))
        assertNull(AppUpdater.parseExpectedSha256("not a hash"))
    }

    @Test
    fun encryptedBytesUseRandomizedUniqueIvsAndRoundTripHtmlWithoutCallerIv() {
        val html = "<!doctype html><html><body><h1>WADriveSync Index</h1><p>שלום עולם</p></body></html>"
        val plainBytes = html.toByteArray(StandardCharsets.UTF_8)
        val enc1 = PrivateEncryptedStorage.encryptBytes(plainBytes)
        val enc2 = PrivateEncryptedStorage.encryptBytes(plainBytes)

        assertTrue(PrivateEncryptedStorage.hasMagicEnvelope(enc1))
        assertTrue(PrivateEncryptedStorage.hasMagicEnvelope(enc2))
        // Each encryption must produce a fresh randomized 12-byte IV -> distinct ciphertexts
        assertFalse("Randomized GCM encryption must produce unique ciphertexts", enc1.contentEquals(enc2))
        assertEquals(html, PrivateEncryptedStorage.decryptBytesIfEnvelope(enc1).toString(StandardCharsets.UTF_8))
        assertEquals(html, PrivateEncryptedStorage.decryptBytesIfEnvelope(enc2).toString(StandardCharsets.UTF_8))
    }

    @Test
    fun trackedGroupIndexEnforcesStrictExactNormalizedMatchWithoutSeparatorBleed() {
        val index = NotificationParser.TrackedGroupIndex.build(
            listOf("CS101 Announcements", "Study Group", "ט3 תלמידים עם מחנכים")
        )
        assertEquals("CS101 Announcements", index.match("CS101 Announcements"))
        assertEquals("CS101 Announcements", index.match("CS101 Announcements (3 messages)"))
        assertEquals("Study Group", index.match("  study group "))
        assertEquals("ט3 תלמידים עם מחנכים", index.match("\u200Fט3 תלמידים עם מחנכים\u200E"))
        assertNull(index.match("Engineering Hub • CS101 Announcements"))
        assertNull(index.match("University | Study Group"))
        assertNull(index.match("בית ספר — ט3 תלמידים עם מחנכים"))
        assertNull(index.match("Unrelated Community • Random Chat"))
    }

    @Test
    fun fullBackupSerializesAndRestoresIncognitoObfuscationMentionAlertAndInitialScanMetadata() {
        val cfg = com.veltz_org.wadrivesync.data.model.TrackedGroupConfig(
            whatsappTitle = "Secret Study",
            displayName = "Secret Study",
            folderName = HtmlGenerator.buildObfuscatedFolderName("Secret Study"),
            orderIndex = 0,
            isIncognito = true,
            obfuscateFolderName = true,
            mentionAlertEnabled = true,
            initialHistoryScannedAtMs = 1_765_000_123_456L
        )
        val msg = CapturedMessage(
            id = "m_mention_1",
            groupName = "Secret Study",
            senderName = "Dana",
            messageText = "Hey @Omer check this",
            timestamp = 1_765_000_200_000L,
            sourcePackage = "com.whatsapp",
            mentions = listOf("@Omer")
        )
        val payload = com.veltz_org.wadrivesync.data.backup.FullBackupManager.FullBackupPayload(
            appVersionName = "1.0.137",
            exportedAtMs = 1_765_000_300_000L,
            trackedGroups = listOf(cfg),
            messagesByGroup = mapOf("Secret Study" to listOf(msg))
        )
        val json = com.veltz_org.wadrivesync.data.backup.FullBackupManager.serializeToJson(payload)
        val restored = com.veltz_org.wadrivesync.data.backup.FullBackupManager.parseFromJson(json)
        assertEquals(1, restored.trackedGroups.size)
        val restoredCfg = restored.trackedGroups.first()
        assertTrue(restoredCfg.isIncognito)
        assertTrue(restoredCfg.obfuscateFolderName)
        assertTrue(restoredCfg.mentionAlertEnabled)
        assertEquals(1_765_000_123_456L, restoredCfg.initialHistoryScannedAtMs)
        val restoredMsg = restored.messagesByGroup["Secret Study"]?.first()
        assertEquals(listOf("@Omer"), restoredMsg?.mentions)
    }

    @Test
    fun v10136DateDividerDedupAlbumDetectionDeletedIsolationAndGasThemeSync() {
        // 1. Reconciler strips leaked "Thursday\n..." / "Thursday ..." date divider & drops misdated duplicate
        val thuTs = java.time.ZonedDateTime.of(2026, 12, 3, 8, 54, 0, 0, java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val sunTs = java.time.ZonedDateTime.of(2026, 12, 6, 8, 54, 0, 0, java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val realThuMsg = CapturedMessage(
            id = "math_thu",
            groupName = "ט'3 -מתמטיקה מוגבר",
            senderName = "~ SC",
            messageText = "חומר למבחן בתאריך ה-23.12.26",
            timestamp = thuTs,
            sourcePackage = "com.whatsapp"
        )
        val leakedDupMsg = CapturedMessage(
            id = "math_sun_dup",
            groupName = "ט'3 -מתמטיקה מוגבר",
            senderName = "~ SC",
            messageText = "Thursday\nחומר למבחן בתאריך ה-23.12.26",
            timestamp = sunTs,
            sourcePackage = "com.whatsapp"
        )
        val rec = MessageAnomalyReconciler.reconcileGroupMessages(listOf(realThuMsg, leakedDupMsg))
        assertTrue(rec.changed)
        assertEquals(listOf("math_thu"), rec.messages.map { it.id })

        // Standalone inline weekday prefix without duplicate still gets stripped cleanly
        val (strippedSpace, didStrip) = MessageAnomalyReconciler.stripLeadingDateDividerPrefix("Thursday חומר למבחן")
        assertTrue(didStrip)
        assertEquals("חומר למבחן", strippedSpace)

        // 2. Accessibility date-divider classifier & HD album helpers
        assertEquals(
            com.veltz_org.wadrivesync.service.WhatsAppAccessibilityService.Companion.DividerKind.PAST,
            com.veltz_org.wadrivesync.service.WhatsAppAccessibilityService.classifyDateDividerKind("Thursday")
        )
        assertEquals(
            com.veltz_org.wadrivesync.service.WhatsAppAccessibilityService.Companion.DividerKind.PAST,
            com.veltz_org.wadrivesync.service.WhatsAppAccessibilityService.classifyDateDividerKind("יום חמישי")
        )
        assertEquals(
            com.veltz_org.wadrivesync.service.WhatsAppAccessibilityService.Companion.DividerKind.TODAY,
            com.veltz_org.wadrivesync.service.WhatsAppAccessibilityService.classifyDateDividerKind("Today")
        )
        assertTrue(com.veltz_org.wadrivesync.service.WhatsAppAccessibilityService.isMediaQualityOrDownloadOverlay("HD"))
        assertTrue(com.veltz_org.wadrivesync.service.WhatsAppAccessibilityService.isAlbumResourceId("com.whatsapp:id/media_grid"))
        assertEquals(
            4,
            com.veltz_org.wadrivesync.service.WhatsAppAccessibilityService.computeDetectedAlbumPhotoCount(
                distinctImageTileCount = 4,
                overflowBadgeText = null,
                textHintCount = 1
            )
        )

        // 3. Ambiguous multi-message notification deletion does NOT falsely delete adjacent live URL message,
        //    and URL-intersection live recovery restores a falsely deleted Drive link even with preview title diffs!
        val zone = java.time.ZoneOffset.UTC
        val t1557 = java.time.ZonedDateTime.of(2026, 12, 3, 15, 57, 10, 0, zone).toInstant().toEpochMilli()
        val t1558 = java.time.ZonedDateTime.of(2026, 12, 3, 15, 58, 12, 0, zone).toInstant().toEpochMilli()
        val t1559 = java.time.ZonedDateTime.of(2026, 12, 3, 15, 59, 5, 0, zone).toInstant().toEpochMilli()
        val msg1557 = CapturedMessage(
            id = "ai_1557",
            groupName = "עמט AI",
            senderName = "יובל מורה לAI",
            messageText = "טיוטה ישנה",
            timestamp = t1557,
            sourcePackage = "com.whatsapp"
        )
        val msg1558 = CapturedMessage(
            id = "ai_1558",
            groupName = "עמט AI",
            senderName = "יובל מורה לAI",
            messageText = "https://drive.google.com/file/d/EXAMPLE_LIVE_URL/view",
            timestamp = t1558,
            sourcePackage = "com.whatsapp"
        )
        val ambiguousDelete = com.veltz_org.wadrivesync.service.ExtractedMessageCandidate(
            groupName = "עמט AI",
            senderName = "יובל מורה לAI",
            messageText = "הודעה זו נמחקה",
            timestamp = t1559,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isDeleted = true
        )
        val afterAmbiguous = com.veltz_org.wadrivesync.service.MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(ambiguousDelete),
            existingMessages = listOf(msg1557, msg1558),
            zoneId = zone
        )
        assertFalse(afterAmbiguous.mergedExisting.first { it.id == "ai_1558" }.isDeleted)

        val falselyDeletedUrl = msg1558.copy(isDeleted = true, deletedAt = t1559)
        val recoveredUrlTs = com.veltz_org.wadrivesync.service.MessageDeduplicator.resolveFalselyDeletedRecoveryTimestamp(
            existingMessages = listOf(falselyDeletedUrl),
            groupName = "עמט AI",
            senderName = "יובל מורה לAI",
            messageText = "Google Drive Link | https://drive.google.com/file/d/EXAMPLE_LIVE_URL/view",
            clockHour = 15,
            clockMinute = 58,
            isFromSelf = false,
            hasMediaCue = false,
            nowMs = t1559 + 60_000L,
            zoneId = zone
        )
        assertEquals(t1558, recoveredUrlTs)

        // 4. GAS script v1.0.137 preserves explicit iframe viewport CSS, custom themes & blank-root fallback
        val gasSrc = com.veltz_org.wadrivesync.sync.DriveLinkerScript.SCRIPT_CONTENT
        assertTrue(gasSrc.contains("var SCRIPT_VERSION = '1.0.169';"))
        assertTrue(gasSrc.contains("wa_view_v17:"))
        assertTrue(gasSrc.contains(".index-view-shell,html.in-gas-frame .chat-view-shell"))
        assertTrue(gasSrc.contains("navigateToView('index', '', false)"))
        assertTrue(gasSrc.contains("var ROOT_WA_FOLDER_ID = '';"))
    }

    @Test
    fun v10137ResetNicknameRealTimeSyncProgressBarsAndFastPreconnectHtml() {
        // 1. Reset Nickname / Display Name helpers accurately distinguish custom nicknames vs actual WhatsApp title
        assertFalse(com.veltz_org.wadrivesync.ui.screens.hasCustomDisplayName("Family Chat", "Family Chat"))
        assertFalse(com.veltz_org.wadrivesync.ui.screens.hasCustomDisplayName("  ", "Family Chat"))
        assertTrue(com.veltz_org.wadrivesync.ui.screens.hasCustomDisplayName("My Fam", "Family Chat"))
        assertEquals("Family Chat", com.veltz_org.wadrivesync.ui.screens.resolveActualDisplayName("  Family Chat  "))

        // 2. Real-time concurrent per-group & weighted overall SyncProgressState
        val initial = com.veltz_org.wadrivesync.data.model.SyncProgressState(
            isActive = true,
            stepLabel = "Preparing...",
            completedSteps = 0,
            totalSteps = 3, // 2 groups + index.html
            overallFractionOverride = 0.04f
        )
        assertEquals(0.04f, initial.fraction, 0.001f)

        val withTwoParallelGroups = initial
            .withGroupProgress(
                groupKey = "Family WA",
                displayName = "My Family",
                stepLabel = "Uploading media 3/6...",
                fraction = 0.50f,
                completedItems = 3,
                totalItems = 6
            )
            .withGroupProgress(
                groupKey = "Math Class",
                displayName = "Math Class",
                stepLabel = "Uploading messages.html...",
                fraction = 0.85f
            )
        // Lookup works by both WhatsApp title and custom Display Name simultaneously
        assertEquals(0.50f, withTwoParallelGroups.progressForGroup("Family WA", "My Family")!!.clampedFraction, 0.001f)
        assertEquals(0.50f, withTwoParallelGroups.progressForGroup("Other", "My Family")!!.clampedFraction, 0.001f)
        assertEquals(0.85f, withTwoParallelGroups.progressForGroup("Math Class", "Math Class")!!.clampedFraction, 0.001f)
        // Overall weighted fraction = (0.50 + 0.85) / 3 = 0.45 (smoothly advancing even before completedSteps increments!)
        assertEquals(0.45f, withTwoParallelGroups.fraction, 0.001f)

        val finalizing = withTwoParallelGroups.withOverallStep(
            stepLabel = "Updating index.html...",
            currentGroupName = "",
            completedSteps = 2,
            totalSteps = 3,
            overallFractionOverride = 0.94f
        )
        assertEquals(0.94f, finalizing.fraction, 0.001f)
        // Per-group entries stay intact during finalization
        assertEquals(2, finalizing.groupProgressByKey.size)

        // 3. Drive HTML includes preconnect/dns-prefetch hints for faster Drive image loading
        val driveIndexHtml = com.veltz_org.wadrivesync.data.html.HtmlGenerator.generateIndexHtml(
            groups = emptyList(),
            forDrive = true,
            zoneId = java.time.ZoneOffset.UTC
        )
        assertTrue(driveIndexHtml.contains("rel=\"preconnect\" href=\"https://lh3.googleusercontent.com\""))
        assertTrue(driveIndexHtml.contains("rel=\"dns-prefetch\" href=\"https://drive.google.com\""))
    }
}

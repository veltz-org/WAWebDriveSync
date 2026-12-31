package com.veltz_org.wadrivesync.service

import android.app.Notification
import com.veltz_org.wadrivesync.data.html.HtmlGenerator
import com.veltz_org.wadrivesync.data.media.MediaSyncHelper
import com.veltz_org.wadrivesync.data.model.CallParser
import com.veltz_org.wadrivesync.data.model.CallType
import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.data.model.MediaAttachment
import com.veltz_org.wadrivesync.data.model.MediaCategory
import com.veltz_org.wadrivesync.data.model.PinnedMessageInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationParserTest {

    private fun basePayload(
        packageName: String = "com.whatsapp",
        postTime: Long = 1_700_000_000_000L,
        flags: Int = 0,
        category: String? = Notification.CATEGORY_MESSAGE,
        isOngoing: Boolean = false,
        isGroupSummary: Boolean = false,
        conversationTitle: String? = null,
        title: String? = null,
        subText: String? = null,
        text: String? = null,
        bigText: String? = null,
        isGroupConversation: Boolean = false,
        styleConversationTitle: String? = null,
        styleMessages: List<ParsedStyleMessage> = emptyList(),
        styleUserName: String? = null,
        hasPictureExtra: Boolean = false,
        textLines: List<String> = emptyList()
    ): NotificationPayload {
        return NotificationPayload(
            packageName = packageName,
            postTime = postTime,
            flags = flags,
            category = category,
            isOngoing = isOngoing,
            isGroupSummary = isGroupSummary,
            conversationTitle = conversationTitle,
            title = title,
            subText = subText,
            text = text,
            bigText = bigText,
            isGroupConversation = isGroupConversation,
            styleConversationTitle = styleConversationTitle,
            styleMessages = styleMessages,
            styleUserName = styleUserName,
            hasPictureExtra = hasPictureExtra,
            textLines = textLines
        )
    }

    @Test
    fun supportsWhatsAppAndWhatsAppBusinessOnly() {
        val tracked = listOf("Family")
        val wa = basePayload(
            packageName = "com.whatsapp",
            styleConversationTitle = "Family",
            styleMessages = listOf(ParsedStyleMessage("Dana", "Hello", 1000L))
        )
        val waBiz = basePayload(
            packageName = "com.whatsapp.w4b",
            styleConversationTitle = "Family",
            styleMessages = listOf(ParsedStyleMessage("Dana", "Order ready", 2000L))
        )
        val other = basePayload(
            packageName = "org.telegram.messenger",
            styleConversationTitle = "Family",
            styleMessages = listOf(ParsedStyleMessage("Dana", "Ignore me", 3000L))
        )

        assertEquals(1, NotificationParser.extractMessages(wa, tracked).size)
        assertEquals(1, NotificationParser.extractMessages(waBiz, tracked).size)
        assertTrue(NotificationParser.extractMessages(other, tracked).isEmpty())
    }

    @Test
    fun strictCaseInsensitiveWhitelistWithBidiAndCountSuffixes() {
        val tracked = listOf("Team Alpha", "משפחה יקרה")

        val caseAndCount = basePayload(
            styleConversationTitle = "\u200Fteam alpha (3 new messages)\u202C",
            isGroupConversation = true,
            styleMessages = listOf(ParsedStyleMessage("Bob", "Shipped!", 1000L))
        )
        val hebrewBidi = basePayload(
            styleConversationTitle = "\u202Bמשפחה יקרה (2 הודעות חדשות)\u202C",
            isGroupConversation = true,
            styleMessages = listOf(ParsedStyleMessage("אמא", "שבת שלום", 2000L))
        )
        val partialNonMatch = basePayload(
            styleConversationTitle = "Team Alpha Dev",
            isGroupConversation = true,
            styleMessages = listOf(ParsedStyleMessage("Bob", "Should not match", 3000L))
        )

        val matched1 = NotificationParser.extractMessages(caseAndCount, tracked)
        assertEquals(1, matched1.size)
        assertEquals("Team Alpha", matched1[0].groupName)
        assertEquals("Bob", matched1[0].senderName)

        val matched2 = NotificationParser.extractMessages(hebrewBidi, tracked)
        assertEquals(1, matched2.size)
        assertEquals("משפחה יקרה", matched2[0].groupName)
        assertEquals("אמא", matched2[0].senderName)
        assertEquals("שבת שלום", matched2[0].messageText)

        assertTrue(NotificationParser.extractMessages(partialNonMatch, tracked).isEmpty())
    }

    @Test
    fun trackedContactDoesNotMatchInsideUntrackedGroup() {
        val tracked = listOf("Alice")
        val payload = basePayload(
            styleConversationTitle = "Random Untracked Group",
            isGroupConversation = true,
            styleMessages = listOf(ParsedStyleMessage("Alice", "Hey everyone", 1000L))
        )
        assertTrue(NotificationParser.extractMessages(payload, tracked).isEmpty())
    }

    @Test
    fun oneOnOneContactMessagingStyleWithNullConversationTitleMatches() {
        val tracked = listOf("Alice")
        val payload = basePayload(
            styleConversationTitle = null,
            title = "Alice",
            isGroupConversation = false,
            styleMessages = listOf(ParsedStyleMessage("Alice", "On my way", 5000L))
        )

        val extracted = NotificationParser.extractMessages(payload, tracked)
        assertEquals(1, extracted.size)
        assertEquals("Alice", extracted[0].groupName)
        assertEquals("Alice", extracted[0].senderName)
        assertEquals("On my way", extracted[0].messageText)
        assertEquals(5000L, extracted[0].timestamp)
    }

    @Test
    fun capturesGroupSummaryWithRealContentAndFiltersSummaryOnlyNoise() {
        val tracked = listOf("Family")

        // FLAG_GROUP_SUMMARY carrying MessagingStyle entries MUST be captured
        val summaryWithMessagingStyle = basePayload(
            flags = Notification.FLAG_GROUP_SUMMARY,
            isGroupSummary = true,
            styleConversationTitle = "Family",
            isGroupConversation = true,
            styleMessages = listOf(ParsedStyleMessage("Mom", "Dinner at 7", 1000L))
        )
        // FLAG_GROUP_SUMMARY carrying EXTRA_BIG_TEXT MUST be captured
        val summaryWithBigText = basePayload(
            flags = Notification.FLAG_GROUP_SUMMARY,
            isGroupSummary = true,
            title = "Family (3 unread)",
            isGroupConversation = true,
            bigText = "Dad: On my way home"
        )
        // Pure summary-only counts / empty summaries / ongoing / call notifications MUST be filtered
        val summaryOnlyCountEn = basePayload(
            flags = Notification.FLAG_GROUP_SUMMARY,
            isGroupSummary = true,
            title = "Family",
            text = "2 new messages"
        )
        val summaryOnlyCountHe = basePayload(
            flags = Notification.FLAG_GROUP_SUMMARY,
            isGroupSummary = true,
            title = "Family",
            text = "4 הודעות חדשות"
        )
        val emptySummary = basePayload(
            flags = Notification.FLAG_GROUP_SUMMARY,
            isGroupSummary = true,
            title = "Family",
            text = null,
            bigText = null
        )
        val ongoing = basePayload(
            isOngoing = true,
            title = "Family",
            text = "Checking for new messages"
        )
        val callCategory = basePayload(
            category = Notification.CATEGORY_CALL,
            title = "Family",
            text = "Incoming voice call"
        )

        // FLAG_GROUP_SUMMARY MUST ALWAYS be strictly rejected even if it carries MessagingStyle or bigText
        assertTrue(NotificationParser.extractMessages(summaryWithMessagingStyle, tracked).isEmpty())
        assertTrue(NotificationParser.extractMessages(summaryWithBigText, tracked).isEmpty())
        assertNull(NotificationParser.extractObservedChatTitle(summaryWithMessagingStyle))
        assertNull(NotificationParser.extractObservedChatTitle(summaryWithBigText))

        // Non-summary notifications with the same MessagingStyle / bigText MUST still be captured
        val nonSummaryWithStyle = summaryWithMessagingStyle.copy(flags = 0, isGroupSummary = false, hasMessagingStyle = true)
        val extractedStyle = NotificationParser.extractMessages(nonSummaryWithStyle, tracked)
        assertEquals(1, extractedStyle.size)
        assertEquals("Mom", extractedStyle[0].senderName)
        assertEquals("Dinner at 7", extractedStyle[0].messageText)

        val nonSummaryWithBigText = summaryWithBigText.copy(flags = 0, isGroupSummary = false, conversationTitle = "Family")
        val extractedBigText = NotificationParser.extractMessages(nonSummaryWithBigText, tracked)
        assertEquals(1, extractedBigText.size)
        assertEquals("Family", extractedBigText[0].groupName)
        assertEquals("Dad", extractedBigText[0].senderName)
        assertEquals("On my way home", extractedBigText[0].messageText)

        assertTrue(NotificationParser.extractMessages(summaryOnlyCountEn, tracked).isEmpty())
        assertTrue(NotificationParser.extractMessages(summaryOnlyCountHe, tracked).isEmpty())
        assertTrue(NotificationParser.extractMessages(emptySummary, tracked).isEmpty())
        assertTrue(NotificationParser.extractMessages(ongoing, tracked).isEmpty())
        assertTrue(NotificationParser.extractMessages(callCategory, tracked).isEmpty())
    }

    @Test
    fun stripsTildeFromUnsavedSendersAndCapturesOwnMessages() {
        val tracked = listOf("Neighborhood")
        val payload = basePayload(
            styleConversationTitle = "Neighborhood (5 הודעות)",
            isGroupConversation = true,
            styleUserName = null,
            styleMessages = listOf(
                ParsedStyleMessage("~User1", "Anyone home?", 1000L, isFromSelf = false),
                ParsedStyleMessage("~+972 50-123-4567", "Yes!", 2000L, isFromSelf = false),
                ParsedStyleMessage(null, "I'll be there soon", 3000L, isFromSelf = true)
            )
        )

        val extracted = NotificationParser.extractMessages(payload, tracked)
        assertEquals(3, extracted.size)
        assertEquals("~ User1", extracted[0].senderName)
        assertEquals(false, extracted[0].isFromSelf)
        assertEquals("~ +972 50-123-4567", extracted[1].senderName)
        assertEquals("You", extracted[2].senderName)
        assertEquals(true, extracted[2].isFromSelf)
        assertEquals("I'll be there soon", extracted[2].messageText)
    }

    @Test
    fun extractsMediaAttachmentUrisWithoutDroppingBlankTextMessages() {
        val tracked = listOf("Family")
        val payload = basePayload(
            styleConversationTitle = "Family",
            isGroupConversation = true,
            styleMessages = listOf(
                ParsedStyleMessage(
                    senderName = "Mom",
                    text = null,
                    timestamp = 4000L,
                    dataUri = "content://com.whatsapp.provider.media/item/123",
                    dataMimeType = "audio/ogg; codecs=opus"
                )
            )
        )

        val extracted = NotificationParser.extractMessages(payload, tracked)
        assertEquals(1, extracted.size)
        assertEquals("Mom", extracted[0].senderName)
        assertEquals("[Voicemail]", extracted[0].messageText)
        assertEquals("content://com.whatsapp.provider.media/item/123", extracted[0].mediaUri)
        assertEquals("audio/ogg; codecs=opus", extracted[0].mediaMimeType)
    }

    @Test
    fun extractsStandardExtrasWithColonAndBigText() {
        val tracked = listOf("Project: Core", "Weekend Trip")

        val colonInGroupName = basePayload(
            title = "Project: Core: David",
            text = "Short preview",
            bigText = "Full detailed message\nwith multiple lines"
        )
        val bodyColonGroup = basePayload(
            title = "Weekend Trip",
            text = "Sarah: Leaving at 8am",
            isGroupConversation = true
        )

        val res1 = NotificationParser.extractMessages(colonInGroupName, tracked)
        assertEquals(1, res1.size)
        assertEquals("Project: Core", res1[0].groupName)
        assertEquals("David", res1[0].senderName)
        assertEquals("Full detailed message\nwith multiple lines", res1[0].messageText)

        val res2 = NotificationParser.extractMessages(bodyColonGroup, tracked)
        assertEquals(1, res2.size)
        assertEquals("Weekend Trip", res2[0].groupName)
        assertEquals("Sarah", res2[0].senderName)
        assertEquals("Leaving at 8am", res2[0].messageText)
    }

    @Test
    fun deduplicatesStackedNotificationsAndDuplicateCallbacks() {
        val tracked = listOf("Family")

        // First notification with 1 message
        val notif1 = basePayload(
            styleConversationTitle = "Family",
            isGroupConversation = true,
            styleMessages = listOf(
                ParsedStyleMessage("Mom", "First", 10_000L)
            )
        )
        val accepted1 = MessageDeduplicator.filterNewMessages(
            candidates = NotificationParser.extractMessages(notif1, tracked),
            existingMessages = emptyList()
        )
        assertEquals(1, accepted1.size)

        // Stacked notification callback containing msg1 + msg2 + duplicate callback
        val notif2 = basePayload(
            styleConversationTitle = "Family",
            isGroupConversation = true,
            styleMessages = listOf(
                ParsedStyleMessage("Mom", "First", 10_000L),
                ParsedStyleMessage("Dad", "Second", 20_000L)
            )
        )
        val accepted2 = MessageDeduplicator.filterNewMessages(
            candidates = NotificationParser.extractMessages(notif2, tracked),
            existingMessages = accepted1
        )
        assertEquals(1, accepted2.size)
        assertEquals("Second", accepted2[0].messageText)

        // Genuine repeated text from same sender with different MessagingStyle timestamp
        val notif3 = basePayload(
            styleConversationTitle = "Family",
            isGroupConversation = true,
            styleMessages = listOf(
                ParsedStyleMessage("Dad", "Second", 25_000L)
            )
        )
        val accepted3 = MessageDeduplicator.filterNewMessages(
            candidates = NotificationParser.extractMessages(notif3, tracked),
            existingMessages = accepted1 + accepted2
        )
        assertEquals(1, accepted3.size)
        assertEquals(25_000L, accepted3[0].timestamp)

        // Standard extras re-post within 60s window with shifted postTime -> deduplicated
        val std1 = basePayload(
            postTime = 100_000L,
            title = "Family: Sister",
            text = "Call me"
        )
        val stdAccepted1 = MessageDeduplicator.filterNewMessages(
            candidates = NotificationParser.extractMessages(std1, tracked),
            existingMessages = emptyList()
        )
        assertEquals(1, stdAccepted1.size)

        val stdRepost = basePayload(
            postTime = 115_000L,
            title = "Family: Sister",
            text = "Call me"
        )
        val stdAccepted2 = MessageDeduplicator.filterNewMessages(
            candidates = NotificationParser.extractMessages(stdRepost, tracked),
            existingMessages = stdAccepted1
        )
        assertTrue(stdAccepted2.isEmpty())
    }

    @Test
    fun extractsInboxStyleTextLinesIncludingOwnMessagesAndTildeSenders() {
        val tracked = listOf("Family")
        // Group summary notification MUST be strictly ignored
        val inboxSummary = basePayload(
            flags = Notification.FLAG_GROUP_SUMMARY,
            isGroupSummary = true,
            title = "Family (3 new messages)",
            text = "3 new messages",
            textLines = listOf(
                "Mom: Are we eating at 7?",
                "You: Yes, almost home",
                "~David: Bringing dessert"
            )
        )
        assertTrue(NotificationParser.extractMessages(inboxSummary, tracked).isEmpty())

        // Non-summary InboxStyle notification for a genuine group conversation still extracts lines
        val nonSummaryInbox = inboxSummary.copy(
            flags = 0,
            isGroupSummary = false,
            isGroupConversation = true,
            conversationTitle = "Family"
        )
        val extracted = NotificationParser.extractMessages(nonSummaryInbox, tracked)
        assertEquals(3, extracted.size)
        assertEquals("Mom", extracted[0].senderName)
        assertEquals(false, extracted[0].isFromSelf)
        assertEquals("You", extracted[1].senderName)
        assertEquals(true, extracted[1].isFromSelf)
        assertEquals("Yes, almost home", extracted[1].messageText)
        assertEquals("~ David", extracted[2].senderName)
        assertEquals(false, extracted[2].isFromSelf)
    }

    @Test
    fun parsesBuildNumbersNumericallyAndMatchesGenericWhatsAppStyleConversationTitle() {
        assertEquals(
            6,
            com.veltz_org.wadrivesync.updater.AppUpdater.parseBuildNumber(
                tagName = "v1.0.6",
                releaseName = "WADriveSync v1.0.6",
                apkAssetName = "WADriveSync-v1.0.6-build6.apk"
            )
        )
        assertEquals(
            12,
            com.veltz_org.wadrivesync.updater.AppUpdater.parseBuildNumber(
                tagName = "1.0.12",
                releaseName = "Release 1.0.12",
                apkAssetName = "app-1.0.12.apk"
            )
        )
        assertTrue(12 > 6)

        val tracked = listOf("Family")
        // Group summaries are always dropped even if they carry generic MessagingStyle
        val summaryGenericConvTitle = basePayload(
            flags = Notification.FLAG_GROUP_SUMMARY,
            isGroupSummary = true,
            styleConversationTitle = "WhatsApp",
            title = "Family (2 messages)",
            isGroupConversation = true,
            styleMessages = listOf(
                ParsedStyleMessage("Mom", "Testing generic style title", 9000L)
            )
        )
        assertTrue(NotificationParser.extractMessages(summaryGenericConvTitle, tracked).isEmpty())

        // Non-summary MessagingStyle with generic "WhatsApp" styleConversationTitle falls back to title
        val nonSummaryGenericConvTitle = summaryGenericConvTitle.copy(
            flags = 0,
            isGroupSummary = false,
            hasMessagingStyle = true
        )
        val extracted = NotificationParser.extractMessages(nonSummaryGenericConvTitle, tracked)
        assertEquals(1, extracted.size)
        assertEquals("Family", extracted[0].groupName)
        assertEquals("Mom", extracted[0].senderName)

        // Also test numeric-only count suffix "(3)" and sender prefix "Family: ~David"
        val numericSuffixAndPrefixedSender = basePayload(
            styleConversationTitle = "Family (3)",
            isGroupConversation = true,
            styleMessages = listOf(
                ParsedStyleMessage("Family: ~David", "Works with (3) suffix!", 9500L)
            )
        )
        val extracted2 = NotificationParser.extractMessages(numericSuffixAndPrefixedSender, tracked)
        assertEquals(1, extracted2.size)
        assertEquals("Family", extracted2[0].groupName)
        assertEquals("~ David", extracted2[0].senderName)
    }

    @Test
    fun cleansBiDiCharactersNormalizesPunctuationAndDeduplicatesAcrossAccessibilityAndNotifications() {
        val rawHebrew = "\u200F\u202Bמשפחה\u00A0יקרה\u202Fמאוד!\u202C\u200E (4 הודעות)"
        assertEquals("משפחה יקרה מאוד!", NotificationParser.stripMessageCountSuffix(NotificationParser.cleanBiDi(rawHebrew)))

        val tracked = listOf("משפחה - יקרה מאוד")
        assertEquals("משפחה - יקרה מאוד", NotificationParser.matchTrackedGroup(rawHebrew, tracked))

        // Media message with dataMimeType only (no text caption, no dataUri) is NOT dropped
        val mediaOnlyPayload = basePayload(
            styleConversationTitle = rawHebrew,
            isGroupConversation = true,
            styleMessages = listOf(
                ParsedStyleMessage(
                    senderName = "\u200F~+972\u00A050-123-4567\u200E",
                    text = "",
                    timestamp = 50_000L,
                    dataUri = null,
                    dataMimeType = "image/jpeg"
                )
            )
        )
        val mediaExtracted = NotificationParser.extractMessages(mediaOnlyPayload, tracked)
        assertEquals(1, mediaExtracted.size)
        assertEquals("משפחה - יקרה מאוד", mediaExtracted[0].groupName)
        assertEquals("~ +972 50-123-4567", mediaExtracted[0].senderName)
        assertEquals("[Image]", mediaExtracted[0].messageText)

        // 15-second deduplication between Accessibility (hasExactMessageTimestamp = false) and Notification
        val fromAccessibility = ExtractedMessageCandidate(
            groupName = "משפחה - יקרה מאוד",
            senderName = "You",
            messageText = "\u200Fאני בדרך\u200E",
            timestamp = 200_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = true
        )
        val fromNotification5sLater = ExtractedMessageCandidate(
            groupName = "משפחה - יקרה מאוד",
            senderName = "You",
            messageText = "אני בדרך",
            timestamp = 205_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true,
            isFromSelf = true
        )
        val firstPass = MessageDeduplicator.filterNewMessages(listOf(fromAccessibility), emptyList())
        assertEquals(1, firstPass.size)
        val secondPass = MessageDeduplicator.filterNewMessages(listOf(fromNotification5sLater), firstPass)
        assertTrue(secondPass.isEmpty())

        // Token normalization
        assertEquals(
            "github_pat_11ABCDEF",
            com.veltz_org.wadrivesync.updater.AppUpdater.normalizeGithubToken("  Github_pat_11ABCDEF \n")
        )
        assertEquals(
            "ghp_99XYZ",
            com.veltz_org.wadrivesync.updater.AppUpdater.normalizeGithubToken(" Ghp_99XYZ ")
        )
    }

    @Test
    fun handlesOneOnOneExtraTitleWithoutBreakingColonInBodyAndAtSyntax() {
        val tracked = listOf("David", "Family ❤️")

        // 1-on-1 chat with EXTRA_TITLE only and colon/URL inside message body
        val dmPayload = basePayload(
            conversationTitle = null,
            title = "\u200EDavid (2 messages)\u202C",
            text = "Link: https://example.com/meet",
            isGroupConversation = false
        )
        val dmExtracted = NotificationParser.extractMessages(dmPayload, tracked)
        assertEquals(1, dmExtracted.size)
        assertEquals("David", dmExtracted[0].groupName)
        assertEquals("David", dmExtracted[0].senderName)
        assertEquals("Link: https://example.com/meet", dmExtracted[0].messageText)

        // Variation selector mismatch (\uFE0F present in one, omitted in the other) and "Sender @ Group" format
        val atPayload = basePayload(
            conversationTitle = null,
            title = "Mom @ Family ❤",
            text = "Arriving in 5 mins",
            isGroupConversation = true
        )
        val atExtracted = NotificationParser.extractMessages(atPayload, tracked)
        assertEquals(1, atExtracted.size)
        assertEquals("Family ❤️", atExtracted[0].groupName)
        assertEquals("Mom", atExtracted[0].senderName)
        assertEquals("Arriving in 5 mins", atExtracted[0].messageText)
    }

    @Test
    fun matchesHebrewQuotesAndGershayimIdentically() {
        val tracked = listOf("תנ\"ך", "קבוצה א' - עמ״ט")
        // ASCII quote vs Hebrew gershayim (\u05F4)
        assertEquals("תנ\"ך", NotificationParser.matchTrackedGroup("תנ״ך (3 הודעות)", tracked))
        assertEquals("תנ\"ך", NotificationParser.matchTrackedGroup("\u200Fתנ\"ך\u200E", tracked))
        assertEquals("תנ\"ך", NotificationParser.matchTrackedGroup("תנך", tracked))

        // Hebrew geresh (\u05F3) vs ASCII apostrophe (')
        assertEquals("קבוצה א' - עמ״ט", NotificationParser.matchTrackedGroup("קבוצה א׳ - עמ\"ט", tracked))
    }

    @Test
    fun rejectsInvalidChatTitlesDeduplicates30MinAndExtractsDocumentHints() {
        // Invalid title filtering (member lists, timestamps, previews, generic WhatsApp)
        assertTrue(NotificationParser.isInvalidChatTitle("Alice, Bob, Charlie"))
        assertTrue(NotificationParser.isInvalidChatTitle("Alex, Sam... You, 16 others"))
        assertTrue(NotificationParser.isInvalidChatTitle("WhatsApp"))
        assertTrue(NotificationParser.isInvalidChatTitle("08:09"))
        assertTrue(NotificationParser.isInvalidChatTitle("15/11/2026"))
        assertTrue(NotificationParser.isInvalidChatTitle("📄 report.docx (1 page)"))
        assertTrue(NotificationParser.isInvalidChatTitle(", Mom"))
        assertTrue(NotificationParser.isInvalidChatTitle("Drive"))
        assertTrue(NotificationParser.isInvalidChatTitle("Mom\nSee you tomorrow"))
        assertTrue(NotificationParser.isInvalidChatTitle("This is a very long preview sentence that is definitely not a valid group chat title at all"))
        assertFalse(NotificationParser.isInvalidChatTitle("Mom"))
        assertFalse(NotificationParser.isInvalidChatTitle("תנ\"ך"))

        val noiseSummaryPayload = basePayload(
            isOngoing = true,
            title = "WhatsApp",
            text = "Checking for new messages"
        )
        assertNull(NotificationParser.extractObservedChatTitle(noiseSummaryPayload))

        val realChatPayload = basePayload(
            styleConversationTitle = "Mom (2 messages)",
            styleMessages = listOf(ParsedStyleMessage("Mom", "Hi", 1000L))
        )
        assertEquals("Mom", NotificationParser.extractObservedChatTitle(realChatPayload))

        // Document filename hint extraction
        assertEquals("quarterly_report.docx", MediaSyncHelper.extractDocumentFilenameHint("quarterly_report.docx (1 page)"))
        assertEquals("quarterly_report.docx", MediaSyncHelper.extractDocumentFilenameHint("quarterly_report.docx(1 page)"))
        assertEquals("quarterly_report.docx", MediaSyncHelper.extractDocumentFilenameHint("quarterly_report.docx\n(1 page)"))
        assertEquals("invoice 2026.pdf", MediaSyncHelper.extractDocumentFilenameHint("📄 invoice 2026.pdf\n2 pages • PDF • 140 KB"))
        assertEquals(
            "תנ\"ך (יחידה 2) סיכום (2).docx",
            MediaSyncHelper.extractDocumentFilenameHint("ð תנ\"ך (יחידה 2) סיכום (2).docx (1 page)")
        )
        assertEquals("📷 Photo", NotificationParser.repairMojibake("ð· Photo"))
        assertEquals("📷 Photo", NotificationParser.repairMojibake("ðŸ“· Photo"))
        assertEquals("😘", NotificationParser.repairMojibake("ðŸ˜˜"))
        assertEquals(MediaCategory.DOCUMENTS, MediaSyncHelper.inferHintCategory("quarterly_report.docx (1 page)"))
        assertEquals(MediaCategory.IMAGES, MediaSyncHelper.inferHintCategory("Sent a photo"))
        assertEquals(MediaCategory.IMAGES, MediaSyncHelper.inferHintCategory("📸 Photo"))
        assertNull(MediaSyncHelper.extractDocumentFilenameHint("Check https://example.com/file.pdf"))

        // 30-minute window + (1 page) / whitespace deduplication
        val notifDocx = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "Mom",
            messageText = "contract.docx (1 page)",
            timestamp = 1_700_035_740_000L, // 08:09
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true
        )
        val existingDocx = MessageDeduplicator.filterNewMessages(listOf(notifDocx), emptyList())
        assertEquals(1, existingDocx.size)

        val accessDocx7MinLater = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "Mom",
            messageText = "📄   contract.docx",
            timestamp = 1_700_035_740_000L + 7 * 60_000L, // 08:16
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false
        )
        assertTrue(MessageDeduplicator.filterNewMessages(listOf(accessDocx7MinLater), existingDocx).isEmpty())

        // Stored message deduplication merges attachments while preserving earlier 08:09 message
        val storedDupWithAtt = CapturedMessage(
            id = "later-dup",
            groupName = "Mom",
            senderName = "Mom",
            messageText = "📄 contract.docx",
            timestamp = 1_700_035_740_000L + 7 * 60_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(MediaCategory.DOCUMENTS, "Documents/contract.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "contract.docx")
            )
        )
        val merged = MessageDeduplicator.deduplicateStoredMessages(existingDocx + storedDupWithAtt)
        assertEquals(1, merged.size)
        assertEquals(1_700_035_740_000L, merged[0].timestamp)
        assertEquals("contract.docx", merged[0].attachments.first().fileName)

        // Deduplicate image placeholder ("📷 Photo" from ~Sender) + "[Image]" with temporary wa_pic_* and real IMG-*
        val photoNotif = CapturedMessage(
            id = "p1",
            groupName = "ט_3 -מתמטיקה מוגבר",
            senderName = "David",
            messageText = "📷 Photo",
            timestamp = 1_700_040_000_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    relativePath = "Images/wa_pic_123456.jpg",
                    mimeType = "image/jpeg",
                    fileName = "wa_pic_123456.jpg",
                    thumbnailDataUri = "data:image/jpeg;base64,SAME_HASH"
                )
            )
        )
        val photoAccess = CapturedMessage(
            id = "p2",
            groupName = "ט_3 -מתמטיקה מוגבר",
            senderName = "~David",
            messageText = "[Image]",
            timestamp = 1_700_040_005_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    relativePath = "Images/IMG-20261115-WA0009.jpg",
                    mimeType = "image/jpeg",
                    fileName = "IMG-20261115-WA0009.jpg",
                    thumbnailDataUri = "data:image/jpeg;base64,SAME_HASH"
                )
            )
        )
        val dedupedPhotos = MessageDeduplicator.deduplicateStoredMessages(listOf(photoNotif, photoAccess))
        assertEquals(1, dedupedPhotos.size)
        assertEquals(1, dedupedPhotos[0].attachments.size)
        assertEquals("IMG-20261115-WA0009.jpg", dedupedPhotos[0].attachments[0].fileName)
    }

    @Test
    fun preventsRoutingUntrackedGroupMessagesToTrackedOneOnOneContactAndStripsAlmBidi() {
        // Tracked 1-on-1 contact "Mom" and tracked group "Family Group"
        val tracked = listOf("Mom", "Family Group")

        // 1. ALM (\u061C), LRM (\u200E), RLM (\u200F) and multiple spaces normalize to exact title equality
        assertEquals("Family Group", NotificationParser.matchTrackedGroup("\u061CFamily   Group\u200F", tracked))
        // Substring must NEVER match
        assertEquals(null, NotificationParser.matchTrackedGroup("Mom's Book Club", tracked))
        assertEquals(null, NotificationParser.matchTrackedGroup("Family Group Extended", tracked))

        // 2. Tracked contact "Mom" sends a message inside an UNTRACKED group ("School Parents"):
        // Even if MessagingStyle.conversationTitle is missing and EXTRA_TITLE is "School Parents: Mom"
        // or "Mom: School Parents" or "Mom @ School Parents" or "School Parents", it MUST NOT match "Mom"!
        val untrackedWithConvTitle = basePayload(
            styleConversationTitle = "School Parents",
            title = "School Parents: Mom",
            isGroupConversation = true,
            styleMessages = listOf(ParsedStyleMessage("Mom", "I will bring cake", 1000L))
        )
        assertTrue(NotificationParser.extractMessages(untrackedWithConvTitle, tracked).isEmpty())

        val untrackedWithoutConvTitleColon1 = basePayload(
            styleConversationTitle = null,
            conversationTitle = null,
            title = "School Parents: Mom",
            isGroupConversation = true,
            styleMessages = listOf(ParsedStyleMessage("Mom", "I will bring cake", 1000L))
        )
        assertTrue(NotificationParser.extractMessages(untrackedWithoutConvTitleColon1, tracked).isEmpty())

        val untrackedWithoutConvTitleColon2 = basePayload(
            styleConversationTitle = null,
            conversationTitle = null,
            title = "Mom: School Parents",
            isGroupConversation = true,
            styleMessages = listOf(ParsedStyleMessage("Mom", "I will bring cake", 1000L))
        )
        assertTrue(NotificationParser.extractMessages(untrackedWithoutConvTitleColon2, tracked).isEmpty())

        val untrackedWithoutConvTitleAt = basePayload(
            styleConversationTitle = null,
            conversationTitle = null,
            title = "Mom @ School Parents",
            isGroupConversation = false,
            styleMessages = listOf(ParsedStyleMessage("Mom", "I will bring cake", 1000L))
        )
        assertTrue(NotificationParser.extractMessages(untrackedWithoutConvTitleAt, tracked).isEmpty())

        val untrackedGroupTitleOnly = basePayload(
            styleConversationTitle = null,
            conversationTitle = null,
            title = "School Parents",
            isGroupConversation = false,
            styleMessages = listOf(ParsedStyleMessage("Mom", "I will bring cake", 1000L))
        )
        assertTrue(NotificationParser.extractMessages(untrackedGroupTitleOnly, tracked).isEmpty())

        // 3. Both "Group: Sender" and "Sender: Group" in EXTRA_TITLE match a tracked group and extract sender
        val senderColonTrackedGroup = basePayload(
            styleConversationTitle = null,
            conversationTitle = null,
            title = "Alice: Family Group",
            isGroupConversation = true,
            styleMessages = listOf(ParsedStyleMessage("Alice", "See you tonight", 2000L))
        )
        val extractedSenderColon = NotificationParser.extractMessages(senderColonTrackedGroup, tracked)
        assertEquals(1, extractedSenderColon.size)
        assertEquals("Family Group", extractedSenderColon[0].groupName)
        assertEquals("Alice", extractedSenderColon[0].senderName)
        assertEquals("See you tonight", extractedSenderColon[0].messageText)
    }

    @Test
    fun extractsDocumentFilenameHintsAcrossPageCountMojibakeAndMultilineVariants() {
        assertEquals(
            "report.docx",
            com.veltz_org.wadrivesync.data.media.MediaSyncHelper.extractDocumentFilenameHint("report.docx (1 page)")
        )
        assertEquals(
            "budget_q4.docx",
            com.veltz_org.wadrivesync.data.media.MediaSyncHelper.extractDocumentFilenameHint("ðŸ“„ budget_q4.docx\n1 page • 24 KB • DOCX")
        )
        assertEquals(
            "סיכום_1.docx",
            com.veltz_org.wadrivesync.data.media.MediaSyncHelper.extractDocumentFilenameHint("ð סיכום_1.docx (1 עמוד)")
        )
        assertEquals(
            "contract.pdf",
            com.veltz_org.wadrivesync.data.media.MediaSyncHelper.extractDocumentFilenameHint("contract.pdf 2 pages")
        )
        assertEquals(
            "notes.docx",
            com.veltz_org.wadrivesync.data.media.MediaSyncHelper.extractDocumentFilenameHint("notes.docx, 3 pages")
        )
    }

    @Test
    fun captionedHebrewPhotoRetainsImageHintAndDedupsWithPlainNotificationCaption() {
        assertEquals(
            com.veltz_org.wadrivesync.data.model.MediaCategory.IMAGES,
            com.veltz_org.wadrivesync.data.media.MediaSyncHelper.inferHintCategory("📷 זה החומר ששלחו בווסטופ")
        )
        assertEquals(
            com.veltz_org.wadrivesync.data.model.MediaCategory.IMAGES,
            com.veltz_org.wadrivesync.data.media.MediaSyncHelper.inferHintCategory("ðŸ“· זה החומר ששלחו בווסטופ")
        )

        val notificationCaption = ExtractedMessageCandidate(
            groupName = "לימודים",
            senderName = "דנה",
            messageText = "זה החומר ששלחו בווסטופ",
            timestamp = 1_700_000_000_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            hasPictureExtra = true
        )
        val firstPass = MessageDeduplicator.filterNewMessages(
            candidates = listOf(notificationCaption),
            existingMessages = emptyList()
        )
        assertEquals(1, firstPass.size)

        val accessibilityCaptionedPhoto = ExtractedMessageCandidate(
            groupName = "לימודים",
            senderName = "דנה",
            messageText = "📷 זה החומר ששלחו בווסטופ",
            timestamp = 1_700_000_004_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true
        )
        val secondPass = MessageDeduplicator.filterNewMessages(
            candidates = listOf(accessibilityCaptionedPhoto),
            existingMessages = firstPass
        )
        assertEquals(0, secondPass.size)
        assertEquals(
            MessageDeduplicator.normalizeDedupKey("לימודים", "דנה", "זה החומר ששלחו בווסטופ"),
            MessageDeduplicator.normalizeDedupKey("לימודים", "דנה", "📷 זה החומר ששלחו בווסטופ")
        )
    }

    @Test
    fun truncatedMessageReplacedInPlaceWhenExpandedArrivesAndTruncatedSkippedAfterExpanded() {
        val ts = 1_700_050_000_000L
        val truncatedNotif = ExtractedMessageCandidate(
            groupName = "קבוצת לימוד - דוגמה",
            senderName = "מחנכת",
            messageText = "שלום לכולם, מחר בבוקר נצא לטיול השנתי בשעה 07:30…",
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true
        )
        val expandedAccess = ExtractedMessageCandidate(
            groupName = "קבוצת לימוד - דוגמה",
            senderName = "מחנכת",
            messageText = "שלום לכולם, מחר בבוקר נצא לטיול השנתי בשעה 07:30 מהכניסה הראשית לבית הספר. נא להביא כובע ומים.",
            timestamp = ts + 8_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false
        )

        val initial = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(truncatedNotif),
            existingMessages = emptyList()
        )
        assertEquals(1, initial.newlyInserted.size)

        val upgraded = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(expandedAccess),
            existingMessages = initial.newlyInserted
        )
        assertEquals(0, upgraded.newlyInserted.size)
        assertEquals(1, upgraded.changedExistingCount)
        assertEquals(1, upgraded.mergedExisting.size)
        assertEquals(expandedAccess.messageText, upgraded.mergedExisting[0].messageText)

        // Subsequent truncated snapshot must be skipped when fuller text already exists
        val lateTruncated = truncatedNotif.copy(timestamp = ts + 15_000L)
        assertTrue(MessageDeduplicator.isDuplicateCandidate(lateTruncated, upgraded.mergedExisting))
        val skippedTruncated = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(lateTruncated),
            existingMessages = upgraded.mergedExisting
        )
        assertEquals(0, skippedTruncated.newlyInserted.size)
        assertEquals(0, skippedTruncated.changedExistingCount)
        assertEquals(expandedAccess.messageText, skippedTruncated.mergedExisting[0].messageText)
    }

    @Test
    fun sameTimestampIdenticalTextDedupsAndPrefersRealSenderOverMisattributedYou() {
        val ts = 1_700_060_000_000L
        val misreadYou = CapturedMessage(
            id = "dup-you",
            groupName = "קבוצת לימוד - דוגמה",
            senderName = "You",
            messageText = "מחר אין שיעור מתמטיקה בשעה הראשונה",
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            isFromSelf = true
        )
        val realMember = CapturedMessage(
            id = "dup-member",
            groupName = "קבוצת לימוד - דוגמה",
            senderName = "דוד לוי",
            messageText = "מחר אין שיעור מתמטיקה בשעה הראשונה",
            timestamp = ts + 12_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = false
        )

        val cleaned = MessageDeduplicator.deduplicateStoredMessages(listOf(misreadYou, realMember))
        assertEquals(1, cleaned.size)
        assertEquals("דוד לוי", cleaned[0].senderName)
        assertFalse(cleaned[0].isFromSelf)
    }

    @Test
    fun accessibilityRightAlignmentHelperNeverMarksIncomingOrLeftAlignedRtlAsSelf() {
        // Incoming left-aligned bubble on 1080px screen must NEVER be marked self
        assertFalse(
            WhatsAppAccessibilityService.shouldMarkBubbleAsSelf(
                leftSpace = 48,
                rightSpace = 420,
                screenWidth = 1080,
                hasDeliveryStatus = false,
                explicitYouSender = false,
                hasIncomingSenderHeader = false
            )
        )
        // Incoming bubble with sender header must NEVER be marked self even near right edge
        assertFalse(
            WhatsAppAccessibilityService.shouldMarkBubbleAsSelf(
                leftSpace = 360,
                rightSpace = 48,
                screenWidth = 1080,
                hasDeliveryStatus = false,
                explicitYouSender = false,
                hasIncomingSenderHeader = true
            )
        )
        // Geometry-only right alignment WITHOUT delivery status or explicit You must NEVER mark as self (prevents Hebrew RTL false "You")
        assertFalse(
            WhatsAppAccessibilityService.shouldMarkBubbleAsSelf(
                leftSpace = 390,
                rightSpace = 48,
                screenWidth = 1080,
                hasDeliveryStatus = false,
                explicitYouSender = false,
                hasIncomingSenderHeader = false
            )
        )
        // Confirmed outgoing bubble with delivery status checkmark (and no incoming header/avatar) -> true
        assertTrue(
            WhatsAppAccessibilityService.shouldMarkBubbleAsSelf(
                leftSpace = 390,
                rightSpace = 48,
                screenWidth = 1080,
                hasDeliveryStatus = true,
                explicitYouSender = false,
                hasIncomingSenderHeader = false,
                hasProfileAvatar = false
            )
        )
        // Row with incoming profile avatar must NEVER be marked self even if delivery flag is set
        assertFalse(
            WhatsAppAccessibilityService.shouldMarkBubbleAsSelf(
                leftSpace = 390,
                rightSpace = 48,
                screenWidth = 1080,
                hasDeliveryStatus = true,
                explicitYouSender = false,
                hasIncomingSenderHeader = false,
                hasProfileAvatar = true
            )
        )
        assertTrue(WhatsAppAccessibilityService.isQuotedReplyResourceId("com.whatsapp:id/quoted_message_holder"))
        assertFalse(WhatsAppAccessibilityService.isQuotedReplyResourceId("com.whatsapp:id/message_text"))
    }

    @Test
    fun stripsLeadingTildeFromUnsavedSenderAcrossNotificationStyles() {
        val stylePayload = basePayload(
            packageName = "com.whatsapp",
            title = "קבוצת לימוד - דוגמה",
            text = "זה החומר",
            conversationTitle = "קבוצת לימוד - דוגמה",
            styleConversationTitle = "קבוצת לימוד - דוגמה",
            isGroupConversation = true,
            postTime = 1_700_100_000_000L,
            styleMessages = listOf(
                ParsedStyleMessage(
                    senderName = "~ יעל כהן",
                    text = "זה החומר ששלחו בווסטופ",
                    timestamp = 1_700_100_000_000L
                )
            )
        )
        val extracted = NotificationParser.extractMessages(stylePayload, listOf("קבוצת לימוד - דוגמה"))
        assertEquals(1, extracted.size)
        assertEquals("~ יעל כהן", extracted[0].senderName)

        val splitPayload = basePayload(
            packageName = "com.whatsapp",
            title = "קבוצת לימוד - דוגמה",
            text = "~ יעל כהן: תודה רבה",
            isGroupConversation = true,
            postTime = 1_700_100_005_000L
        )
        val splitExtracted = NotificationParser.extractMessages(splitPayload, listOf("קבוצת לימוד - דוגמה"))
        assertEquals(1, splitExtracted.size)
        assertEquals("~ יעל כהן", splitExtracted[0].senderName)
        assertEquals("תודה רבה", splitExtracted[0].messageText)
    }

    @Test
    fun captionedPhotoUpgradeUpdatesUnHintedNotificationAndTriggersImageHint() {
        val ts = 1_700_110_000_000L
        val plainNotif = ExtractedMessageCandidate(
            groupName = "קבוצת לימוד - דוגמה",
            senderName = "~ יעל כהן",
            messageText = "זה החומר ששלחו בווסטופ",
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true,
            hasPictureExtra = false
        )
        val first = MessageDeduplicator.mergeCandidatesWithExisting(listOf(plainNotif), emptyList())
        assertEquals(1, first.newlyInserted.size)

        val accessPhotoCaption = ExtractedMessageCandidate(
            groupName = "קבוצת לימוד - דוגמה",
            senderName = "יעל כהן",
            messageText = "📷 זה החומר ששלחו בווסטופ",
            timestamp = ts + 5_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            hasPictureExtra = true
        )
        assertFalse(MessageDeduplicator.isDuplicateCandidate(accessPhotoCaption, first.newlyInserted))
        val upgraded = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(accessPhotoCaption),
            existingMessages = first.newlyInserted
        )
        assertEquals(0, upgraded.newlyInserted.size)
        assertEquals(1, upgraded.changedExistingCount)
        assertEquals("📷 זה החומר ששלחו בווסטופ", upgraded.mergedExisting[0].messageText)
        assertEquals(
            com.veltz_org.wadrivesync.data.model.MediaCategory.IMAGES,
            com.veltz_org.wadrivesync.data.media.MediaSyncHelper.inferHintCategory(upgraded.mergedExisting[0].messageText)
        )
    }

    @Test
    fun reactionFormatterParsesAndNormalizesEmojisAndCountsSafely() {
        assertEquals(
            "👍",
            com.veltz_org.wadrivesync.data.model.ReactionFormatter.normalize("👍 1")
        )
        assertEquals(
            "❤️ 2",
            com.veltz_org.wadrivesync.data.model.ReactionFormatter.normalize("❤️ 2")
        )
        assertEquals(
            "👍 😂 3",
            com.veltz_org.wadrivesync.data.model.ReactionFormatter.normalize("👍 1 😂 3")
        )
        assertTrue(com.veltz_org.wadrivesync.data.model.ReactionFormatter.isPureReactionString("👍"))
        assertTrue(com.veltz_org.wadrivesync.data.model.ReactionFormatter.isPureReactionString("❤️ 2"))
        assertFalse(com.veltz_org.wadrivesync.data.model.ReactionFormatter.isPureReactionString("Hello 👍"))
        assertFalse(com.veltz_org.wadrivesync.data.model.ReactionFormatter.isPureReactionString("123"))
    }

    @Test
    fun editedTimestampPrefixStrippedAndUpdatesBodyReactionsAndQuotesInPlace() {
        assertEquals("08:15", WhatsAppAccessibilityService.stripEditedTimestampPrefix("Edited 08:15"))
        assertEquals("8:15 PM", WhatsAppAccessibilityService.stripEditedTimestampPrefix("edited 8:15 PM"))
        assertEquals("08:15", WhatsAppAccessibilityService.stripEditedTimestampPrefix("נערך 08:15"))
        assertTrue(WhatsAppAccessibilityService.hasEditedTimestampPrefix("Edited 08:15"))
        assertFalse(WhatsAppAccessibilityService.hasEditedTimestampPrefix("08:15"))
        assertTrue(WhatsAppAccessibilityService.isReactionResourceId("com.whatsapp:id/reactions_bubble"))
        assertFalse(WhatsAppAccessibilityService.isReactionResourceId("com.whatsapp:id/message_text"))

        val ts = 1_700_120_000_000L
        val originalNotif = ExtractedMessageCandidate(
            groupName = "Family",
            senderName = "Mom",
            messageText = "Dinner at 7",
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true
        )
        val first = MessageDeduplicator.mergeCandidatesWithExisting(listOf(originalNotif), emptyList())
        assertEquals(1, first.newlyInserted.size)

        // Accessibility captures same message later with quoted reply + initial reaction (same ID/timestamp)
        val withQuoteAndReaction = originalNotif.copy(
            replyToSender = "Dana",
            replyToText = "When are we eating?",
            reactions = "👍"
        )
        assertFalse(MessageDeduplicator.isDuplicateCandidate(withQuoteAndReaction, first.newlyInserted))
        val step2 = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(withQuoteAndReaction),
            existingMessages = first.newlyInserted
        )
        assertEquals(0, step2.newlyInserted.size)
        assertEquals(1, step2.changedExistingCount)
        assertEquals("Dana", step2.mergedExisting[0].replyToSender)
        assertEquals("When are we eating?", step2.mergedExisting[0].replyToText)
        assertEquals("👍", step2.mergedExisting[0].reactions)

        // Mom edits the message ("Edited HH:mm") and reaction count increases -> updates in place without duplicating
        val editedAndReacted = ExtractedMessageCandidate(
            groupName = "Family",
            senderName = "Mom",
            messageText = "Actually dinner at 8!",
            timestamp = ts + 5_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            reactions = "👍 ❤️ 2",
            isEdited = true
        )
        assertFalse(MessageDeduplicator.isDuplicateCandidate(editedAndReacted, step2.mergedExisting))
        val step3 = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(editedAndReacted),
            existingMessages = step2.mergedExisting
        )
        assertEquals(0, step3.newlyInserted.size)
        assertEquals(1, step3.changedExistingCount)
        assertEquals(1, step3.mergedExisting.size)
        assertEquals("Actually dinner at 8!", step3.mergedExisting[0].messageText)
        assertEquals("👍 ❤️ 2", step3.mergedExisting[0].reactions)
        assertEquals("Dana", step3.mergedExisting[0].replyToSender)

        // Subsequent unchanged redraw is cleanly recognized as duplicate
        assertTrue(MessageDeduplicator.isDuplicateCandidate(editedAndReacted, step3.mergedExisting))
    }

    @Test
    fun deduplicatesLeftoverQuotedReplySuffixRowsWithinOneMinuteAndPreservesCleanBody() {
        val ts = 1_700_130_000_000L
        val leakedQuoteRow = CapturedMessage(
            id = "quote-leak-1",
            groupName = "קבוצת לימוד - דוגמה",
            senderName = "יעל כהן",
            messageText = "דנה: מתי יוצאים לטיול?\nיוצאים בשעה שבע וחצי",
            timestamp = ts,
            sourcePackage = "com.whatsapp"
        )
        val cleanReplyRow = CapturedMessage(
            id = "quote-clean-1",
            groupName = "קבוצת לימוד - דוגמה",
            senderName = "יעל כהן",
            messageText = "יוצאים בשעה שבע וחצי",
            timestamp = ts + 18_000L,
            sourcePackage = "com.whatsapp"
        )
        // Unrelated message 5 minutes later that happens to end similarly must NOT merge
        val unrelatedLaterRow = CapturedMessage(
            id = "quote-unrelated-2",
            groupName = "קבוצת לימוד - דוגמה",
            senderName = "יעל כהן",
            messageText = "תזכורת נוספת:\nיוצאים בשעה שבע וחצי",
            timestamp = ts + 5 * 60_000L,
            sourcePackage = "com.whatsapp"
        )

        val cleaned = MessageDeduplicator.deduplicateStoredMessages(
            listOf(leakedQuoteRow, cleanReplyRow, unrelatedLaterRow)
        )
        assertEquals(2, cleaned.size)
        assertEquals("יוצאים בשעה שבע וחצי", cleaned[0].messageText)
        assertEquals("תזכורת נוספת:\nיוצאים בשעה שבע וחצי", cleaned[1].messageText)
    }

    @Test
    fun detectsEnglishAndHebrewDeletedPlaceholdersWithoutFalsePositives() {
        val ts = 1_700_250_000_000L
        val tracked = listOf("Family", "קבוצת עבודה")

        assertTrue(NotificationParser.isDeletedMessagePlaceholder("This message was deleted"))
        assertTrue(NotificationParser.isDeletedMessagePlaceholder("🚫 This message was deleted"))
        assertTrue(NotificationParser.isDeletedMessagePlaceholder("You deleted this message"))
        assertTrue(NotificationParser.isDeletedMessagePlaceholder("הודעה זו נמחקה"))
        assertTrue(NotificationParser.isDeletedMessagePlaceholder("🚫 הודעה זו נמחקה"))
        assertTrue(NotificationParser.isDeletedMessagePlaceholder("מחקת הודעה זו"))
        assertTrue(NotificationParser.isDeletedMessagePlaceholder("מחקת את ההודעה הזו"))
        assertFalse(NotificationParser.isDeletedMessagePlaceholder("Wait why did it say this message was deleted?"))
        assertFalse(NotificationParser.isDeletedMessagePlaceholder("נראה לי שהודעה זו נמחקה בטעות?"))

        val stylePayload = basePayload(
            postTime = ts,
            isGroupConversation = true,
            conversationTitle = "Family",
            styleConversationTitle = "Family",
            styleUserName = "Me",
            styleMessages = listOf(
                ParsedStyleMessage(
                    senderName = "Alice",
                    text = "🚫 This message was deleted",
                    timestamp = ts - 30_000L,
                    isFromSelf = false
                ),
                ParsedStyleMessage(
                    senderName = "You",
                    text = "You deleted this message",
                    timestamp = ts - 10_000L,
                    isFromSelf = true
                )
            )
        )
        val extractedStyle = NotificationParser.extractMessages(stylePayload, tracked)
        assertEquals(2, extractedStyle.size)
        assertTrue(extractedStyle[0].isDeleted)
        assertEquals("Alice", extractedStyle[0].senderName)
        assertFalse(extractedStyle[0].isFromSelf)
        assertTrue(extractedStyle[1].isDeleted)
        assertEquals("You", extractedStyle[1].senderName)
        assertTrue(extractedStyle[1].isFromSelf)

        val hebrewStdPayload = basePayload(
            postTime = ts,
            isGroupConversation = true,
            conversationTitle = "קבוצת עבודה",
            title = "דנה @ קבוצת עבודה",
            text = "הודעה זו נמחקה"
        )
        val extractedHeb = NotificationParser.extractMessages(hebrewStdPayload, tracked)
        assertEquals(1, extractedHeb.size)
        assertTrue(extractedHeb[0].isDeleted)
        assertEquals("דנה", extractedHeb[0].senderName)
    }

    @Test
    fun marksExistingMessagesDeletedAcrossAllTypesWithoutOverwritingAndHandlesUncapturedFallback() {
        val baseTs = 1_700_260_000_000L
        val replyAndMedia = CapturedMessage(
            id = "m-reply-doc",
            groupName = "Work",
            senderName = "Alice",
            messageText = "Attached plan https://maps.google.com/?q=32.0853,34.7818",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.DOCUMENTS,
                    relativePath = "Documents/plan.pdf",
                    mimeType = "application/pdf",
                    fileName = "plan.pdf"
                )
            ),
            replyToSender = "Bob",
            replyToText = "Send the file + map?",
            reactions = "👍 2"
        )
        val standaloneSticker = CapturedMessage(
            id = "m-sticker",
            groupName = "Work",
            senderName = "Work",
            messageText = "✨ Sticker",
            timestamp = baseTs + 120_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.STICKERS,
                    relativePath = "Stickers/STK-01.webp",
                    mimeType = "image/webp",
                    fileName = "STK-01.webp"
                )
            )
        )
        val selfVoice = CapturedMessage(
            id = "m-self-voice",
            groupName = "Work",
            senderName = "You",
            messageText = "🎤 Voicemail",
            timestamp = baseTs + 240_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true,
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.VOICEMAILS,
                    relativePath = "Voicemails/PTT-01.opus",
                    mimeType = "audio/ogg",
                    fileName = "PTT-01.opus"
                )
            )
        )

        val deleteNow = baseTs + 600_000L

        // 1) Notification deletes reply+doc+map using later postTime (fallback to most recent non-deleted from Alice)
        val deleteAliceCand = ExtractedMessageCandidate(
            groupName = "Work",
            senderName = "Alice",
            messageText = "This message was deleted",
            timestamp = baseTs + 15_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = false,
            isDeleted = true
        )
        assertFalse(MessageDeduplicator.isDuplicateCandidate(deleteAliceCand, listOf(replyAndMedia, standaloneSticker, selfVoice)))
        val res1 = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(deleteAliceCand),
            existingMessages = listOf(replyAndMedia, standaloneSticker, selfVoice),
            nowMs = deleteNow
        )
        assertEquals(0, res1.newlyInserted.size)
        assertEquals(1, res1.changedExistingCount)
        val deletedAlice = res1.mergedExisting.first { it.id == "m-reply-doc" }
        assertTrue(deletedAlice.isDeleted)
        assertEquals(deleteNow, deletedAlice.deletedAt)
        assertEquals("Attached plan https://maps.google.com/?q=32.0853,34.7818", deletedAlice.messageText)
        assertEquals("Bob", deletedAlice.replyToSender)
        assertEquals("👍 2", deletedAlice.reactions)
        assertEquals("plan.pdf", deletedAlice.attachments.single().fileName)

        // Idempotent re-scan does not re-mark or cascade
        assertTrue(MessageDeduplicator.isDuplicateCandidate(deleteAliceCand, res1.mergedExisting))

        // 2) Hebrew self delete ("מחקת הודעה זו") matches self voicemail even 3 minutes after original send time
        val deleteSelfCand = ExtractedMessageCandidate(
            groupName = "Work",
            senderName = "You",
            messageText = "מחקת הודעה זו",
            timestamp = baseTs + 420_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = true,
            isDeleted = true
        )
        val res2 = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(deleteSelfCand),
            existingMessages = res1.mergedExisting,
            nowMs = deleteNow + 1_000L
        )
        assertEquals(0, res2.newlyInserted.size)
        assertEquals(1, res2.changedExistingCount)
        val deletedSelf = res2.mergedExisting.first { it.id == "m-self-voice" }
        assertTrue(deletedSelf.isDeleted)
        assertEquals("PTT-01.opus", deletedSelf.attachments.single().fileName)
        assertFalse(res2.mergedExisting.first { it.id == "m-sticker" }.isDeleted)

        // 3) Standalone-media group-fallback sender matches sticker when another member deletes at same minute
        val deleteStickerCand = ExtractedMessageCandidate(
            groupName = "Work",
            senderName = "Dana",
            messageText = "הודעה זו נמחקה",
            timestamp = baseTs + 125_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = false,
            isDeleted = true
        )
        val res3 = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(deleteStickerCand),
            existingMessages = res2.mergedExisting,
            nowMs = deleteNow + 2_000L
        )
        assertEquals(0, res3.newlyInserted.size)
        assertTrue(res3.mergedExisting.first { it.id == "m-sticker" }.isDeleted)

        // 4) Uncaptured message deleted from a new sender -> stored as new message with isDeleted = true
        val uncapturedCand = ExtractedMessageCandidate(
            groupName = "Work",
            senderName = "Noam",
            messageText = "This message was deleted",
            timestamp = baseTs + 500_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true,
            isFromSelf = false,
            isDeleted = true
        )
        val res4 = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(uncapturedCand),
            existingMessages = res3.mergedExisting,
            nowMs = deleteNow + 3_000L
        )
        assertEquals(1, res4.newlyInserted.size)
        assertTrue(res4.newlyInserted.single().isDeleted)
        assertEquals("This message was deleted", res4.newlyInserted.single().messageText)
        assertEquals(deleteNow + 3_000L, res4.newlyInserted.single().deletedAt)
    }

    @Test
    fun ignoresPartialMediaGhostPreviewsGroupsAlbumPhotosAndAssignsMediaStrictlyBySenderAndArrivalOrder() {
        val baseTs = 1_700_310_000_000L
        val tracked = listOf("כיתה יא")

        // 1) Partial intermediate notification like "ש 📷" without real image payload is ignored cleanly
        val ghostPayload = basePayload(
            postTime = baseTs,
            isGroupConversation = true,
            conversationTitle = "כיתה יא",
            styleConversationTitle = "כיתה יא",
            styleMessages = listOf(
                ParsedStyleMessage(senderName = "דנה", text = "ד 📷", timestamp = baseTs, isFromSelf = false)
            )
        )
        assertTrue(NotificationParser.extractMessages(ghostPayload, tracked).isEmpty())

        // 2) Multi-photo album + caption from same sender within a few seconds merges into 1 card
        val albumCandidates = listOf(
            ExtractedMessageCandidate(
                groupName = "כיתה יא",
                senderName = "דנה",
                messageText = "[Image]",
                timestamp = baseTs,
                sourcePackage = "com.whatsapp",
                hasExactMessageTimestamp = true,
                mediaUri = "content://media/1",
                mediaMimeType = "image/jpeg"
            ),
            ExtractedMessageCandidate(
                groupName = "כיתה יא",
                senderName = "דנה",
                messageText = "[Image]",
                timestamp = baseTs + 1_000L,
                sourcePackage = "com.whatsapp",
                hasExactMessageTimestamp = true,
                mediaUri = "content://media/2",
                mediaMimeType = "image/jpeg"
            ),
            ExtractedMessageCandidate(
                groupName = "כיתה יא",
                senderName = "דנה",
                messageText = "חומר למבחן בכימיה",
                timestamp = baseTs + 2_000L,
                sourcePackage = "com.whatsapp",
                hasExactMessageTimestamp = true
            )
        )
        val mergedAlbum = MessageDeduplicator.mergeCandidatesWithExisting(albumCandidates, emptyList())
        assertEquals(1, mergedAlbum.newlyInserted.size)
        val albumCard = mergedAlbum.newlyInserted.single()
        assertEquals("חומר למבחן בכימיה", albumCard.messageText)
        assertEquals(3, mergedAlbum.matchedCandidatesByMsgId[albumCard.id]?.size)

        // 3) Strict MediaStore assignment: delayed 3rd photo from דנה must NEVER attach to תמר לוי
        val nofarMsg = CapturedMessage(
            id = "nofar-1",
            groupName = "כיתה יא",
            senderName = "תמר לוי",
            messageText = "שלחי תמונה של הסיכום", // plain text mentioning "תמונה"
            timestamp = baseTs - 40_000L,
            sourcePackage = "com.whatsapp"
        )
        val nofarOldImageMsg = CapturedMessage(
            id = "nofar-img-old",
            groupName = "כיתה יא",
            senderName = "תמר לוי",
            messageText = "📷 Photo",
            timestamp = baseTs - 20_000L,
            sourcePackage = "com.whatsapp"
        )
        val shakedAlbumMsg = CapturedMessage(
            id = "shaked-album",
            groupName = "כיתה יא",
            senderName = "דנה",
            messageText = "📷 חומר למבחן בכימיה",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp"
        )
        val files = listOf(
            MediaSyncHelper.AssignableMediaCandidate(
                key = "/IMG-1.jpg",
                category = MediaCategory.IMAGES,
                isSentFolder = false,
                isBusiness = false,
                lastModifiedMs = baseTs + 1_000L,
                sanitizedFileName = "IMG-20261116-WA0001.jpg"
            ),
            MediaSyncHelper.AssignableMediaCandidate(
                key = "/IMG-2.jpg",
                category = MediaCategory.IMAGES,
                isSentFolder = false,
                isBusiness = false,
                lastModifiedMs = baseTs + 3_000L,
                sanitizedFileName = "IMG-20261116-WA0002.jpg"
            ),
            MediaSyncHelper.AssignableMediaCandidate(
                key = "/IMG-3.jpg",
                category = MediaCategory.IMAGES,
                isSentFolder = false,
                isBusiness = false,
                lastModifiedMs = baseTs + 7_000L,
                sanitizedFileName = "IMG-20261116-WA0003.jpg"
            )
        )
        val assignments = MediaSyncHelper.assignLocalMediaToMessages(
            messages = listOf(nofarMsg, nofarOldImageMsg, shakedAlbumMsg),
            files = files,
            expectedMediaCounts = mapOf("shaked-album" to 3)
        )
        assertNull(assignments["nofar-1"])
        assertNull(assignments["nofar-img-old"])
        assertEquals(3, assignments["shaked-album"]?.size)
        assertNull(MediaSyncHelper.inferHintCategory("שלחי תמונה של הסיכום"))
    }

    @Test
    fun stripsPhonePrefixUpdatesEditedMessageInPlaceAndMatchesReactionsToNonDeletedMessages() {
        val baseTs = 1_700_320_000_000L
        val tracked = listOf("Team")

        // 1) Strip leading raw phone number line from notification body
        val phonePayload = basePayload(
            postTime = baseTs,
            isGroupConversation = true,
            conversationTitle = "Team",
            styleConversationTitle = "Team",
            styleMessages = listOf(
                ParsedStyleMessage(
                    senderName = "~ Dana",
                    text = "\u202A+972 50-000-0002\u202C\nSee you at 5pm!",
                    timestamp = baseTs,
                    isFromSelf = false
                )
            )
        )
        val extractedPhone = NotificationParser.extractMessages(phonePayload, tracked)
        assertEquals(1, extractedPhone.size)
        assertEquals("See you at 5pm!", extractedPhone[0].messageText)

        val initMerge = MessageDeduplicator.mergeCandidatesWithExisting(extractedPhone, emptyList())
        assertEquals(1, initMerge.newlyInserted.size)

        // 2) Identical sender + exact timestamp edit replaces text in place & marks isEdited = true
        val editedCand = ExtractedMessageCandidate(
            groupName = "Team",
            senderName = "Dana",
            messageText = "See you at 6!",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true,
            isFromSelf = false
        )
        assertFalse(MessageDeduplicator.isDuplicateCandidate(editedCand, initMerge.newlyInserted))
        val editMerge = MessageDeduplicator.mergeCandidatesWithExisting(listOf(editedCand), initMerge.newlyInserted)
        assertEquals(0, editMerge.newlyInserted.size)
        assertEquals(1, editMerge.changedExistingCount)
        assertTrue(editMerge.mergedExisting.single().isEdited)
        assertEquals("See you at 6!", editMerge.mergedExisting.single().messageText)

        // 3) Reaction matching: same-minute deleted message + newer non-deleted message -> attaches ONLY to newer non-deleted
        val deletedOlder = CapturedMessage(
            id = "old-del",
            groupName = "Team",
            senderName = "Bob",
            messageText = "Same text",
            timestamp = baseTs + 10_000L,
            sourcePackage = "com.whatsapp",
            isDeleted = true,
            deletedAt = baseTs + 20_000L
        )
        val activeNewer = CapturedMessage(
            id = "new-active",
            groupName = "Team",
            senderName = "Bob",
            messageText = "Same text",
            timestamp = baseTs + 25_000L,
            sourcePackage = "com.whatsapp"
        )
        val reactNotifPayload = basePayload(
            postTime = baseTs + 40_000L,
            isGroupConversation = true,
            conversationTitle = "Team",
            styleConversationTitle = "Team",
            styleMessages = listOf(
                ParsedStyleMessage(
                    senderName = "Dana",
                    text = "Reacted ❤️ to \"Same text\"",
                    timestamp = baseTs + 40_000L,
                    isFromSelf = false
                )
            )
        )
        val reactCands = NotificationParser.extractMessages(reactNotifPayload, tracked)
        assertEquals(1, reactCands.size)
        assertTrue(reactCands[0].isReactionOnly)
        val reactMerge = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = reactCands,
            existingMessages = listOf(deletedOlder, activeNewer)
        )
        assertEquals(0, reactMerge.newlyInserted.size)
        assertEquals(1, reactMerge.changedExistingCount)
        assertNull(reactMerge.mergedExisting.first { it.id == "old-del" }.reactions)
        assertEquals("❤️", reactMerge.mergedExisting.first { it.id == "new-active" }.reactions)

        // Hebrew reaction notification to a deleted/uncaptured message does not insert a bogus card
        val hebReactionPayload = basePayload(
            postTime = baseTs + 45_000L,
            isGroupConversation = true,
            conversationTitle = "Team",
            styleConversationTitle = "Team",
            styleMessages = listOf(
                ParsedStyleMessage(
                    senderName = "Dana",
                    text = "הגיבה ב-👍 להודעה: \"Nonexistent\"",
                    timestamp = baseTs + 45_000L,
                    isFromSelf = false
                )
            )
        )
        val hebReactCands = NotificationParser.extractMessages(hebReactionPayload, tracked)
        assertEquals(1, hebReactCands.size)
        assertTrue(hebReactCands[0].isReactionOnly)
        val noTargetMerge = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = hebReactCands,
            existingMessages = listOf(deletedOlder)
        )
        assertEquals(0, noTargetMerge.newlyInserted.size)
        assertEquals(0, noTargetMerge.changedExistingCount)
    }

    @Test
    fun deduplicatesPollsExtractsLocationExtrasFiltersPhoneGhostsAndCleansStoredJunk() {
        val t0 = 1_700_500_000_000L
        val tracked = listOf("קבוצת ספורט - שכונה", "Mom", "קבוצת לימוד - דוגמה")

        // 1) Polls deduplicate by group + sender + poll question even 62+ minutes apart and extract option/vote lines
        val pollInitialPayload = basePayload(
            postTime = t0,
            isGroupConversation = true,
            conversationTitle = "קבוצת ספורט - שכונה",
            styleConversationTitle = "קבוצת ספורט - שכונה",
            styleMessages = listOf(
                ParsedStyleMessage(
                    senderName = ".",
                    text = "📊 אימון מחר ב 13:30 במגרש",
                    timestamp = t0,
                    isFromSelf = false
                )
            )
        )
        val pollInitialCands = NotificationParser.extractMessages(pollInitialPayload, tracked)
        assertEquals(1, pollInitialCands.size)
        val initialPollMerge = MessageDeduplicator.mergeCandidatesWithExisting(pollInitialCands, emptyList())
        assertEquals(1, initialPollMerge.newlyInserted.size)

        val pollVoteTime = t0 + 62 * 60_000L
        val pollUpdatePayload = basePayload(
            postTime = pollVoteTime,
            isGroupConversation = true,
            conversationTitle = "קבוצת ספורט - שכונה",
            styleConversationTitle = "קבוצת ספורט - שכונה",
            bigText = "📊 אימון מחר ב 13:30 במגרש\n• מגיע/ה (4)\n• לא מגיע/ה (1)",
            textLines = listOf("• מגיע/ה (4)", "• לא מגיע/ה (1)"),
            styleMessages = listOf(
                ParsedStyleMessage(
                    senderName = ".",
                    text = "📊 אימון מחר ב 13:30 במגרש",
                    timestamp = pollVoteTime,
                    isFromSelf = false
                )
            )
        )
        val pollUpdateCands = NotificationParser.extractMessages(pollUpdatePayload, tracked)
        assertEquals(1, pollUpdateCands.size)
        assertTrue(pollUpdateCands[0].messageText.contains("מגיע/ה (4)"))
        assertFalse(MessageDeduplicator.isDuplicateCandidate(pollUpdateCands[0], initialPollMerge.newlyInserted))
        val pollMerge = MessageDeduplicator.mergeCandidatesWithExisting(pollUpdateCands, initialPollMerge.newlyInserted)
        assertEquals(0, pollMerge.newlyInserted.size)
        assertEquals(1, pollMerge.mergedExisting.size)
        assertFalse(pollMerge.mergedExisting.single().isEdited)
        assertTrue(pollMerge.mergedExisting.single().messageText.contains("מגיע/ה (4)"))

        // 2) Real location notification inspects Notification.extras (bigText/subText/dataUri/extraLocationHint)
        val locationPayload = basePayload(
            postTime = t0 + 10_000L,
            conversationTitle = "Mom",
            styleConversationTitle = "Mom",
            subText = "32.0741, 34.7922",
            styleMessages = listOf(
                ParsedStyleMessage(
                    senderName = "Mom",
                    text = "📍 Location",
                    timestamp = t0 + 10_000L,
                    isFromSelf = false,
                    dataUri = "geo:32.0741,34.7922?q=Azrieli"
                )
            )
        )
        val locCands = NotificationParser.extractMessages(locationPayload, tracked)
        assertEquals(1, locCands.size)
        assertNull(locCands[0].mediaUri)
        assertTrue(HtmlGenerator.extractGoogleMapsSearchUrls(locCands[0].messageText).isNotEmpty())

        // 3) Phone-number-only ghost messages are rejected while genuine phone+explanation messages remain
        val phoneGhostPayload = basePayload(
            postTime = t0 + 20_000L,
            isGroupConversation = true,
            conversationTitle = "קבוצת ספורט - שכונה",
            styleConversationTitle = "קבוצת ספורט - שכונה",
            styleMessages = listOf(
                ParsedStyleMessage(senderName = ".", text = "+972 50-000-0099", timestamp = t0 + 20_000L),
                ParsedStyleMessage(senderName = ".", text = "13:30", timestamp = t0 + 21_000L)
            )
        )
        val phoneCands = NotificationParser.extractMessages(phoneGhostPayload, tracked)
        assertEquals(1, phoneCands.size)
        assertEquals("13:30", phoneCands[0].messageText)

        val genuineTeacherPhonePayload = basePayload(
            postTime = t0 + 30_000L,
            isGroupConversation = true,
            conversationTitle = "קבוצת לימוד - דוגמה",
            styleConversationTitle = "קבוצת לימוד - דוגמה",
            styleMessages = listOf(
                ParsedStyleMessage(
                    senderName = "דנה לוי",
                    text = "0500000005\nמספר הטלפון של המשרד (שלוחה 2).",
                    timestamp = t0 + 30_000L
                )
            )
        )
        val genuinePhoneCands = NotificationParser.extractMessages(genuineTeacherPhonePayload, tracked)
        assertEquals(1, genuinePhoneCands.size)
        assertTrue(genuinePhoneCands[0].messageText.startsWith("0500000005"))

        // 4) Retroactive stored cleanup deduplicates old poll duplicates & split album cards (דנה + תמר לוי)
        val storedPoll1 = CapturedMessage(
            id = "poll-1",
            groupName = "קבוצת ספורט - שכונה",
            senderName = ".",
            messageText = "📊 אימון מחר ב 13:30 במגרש",
            timestamp = t0,
            sourcePackage = "com.whatsapp"
        )
        val storedPoll2 = storedPoll1.copy(id = "poll-2", timestamp = t0 + 62 * 60_000L)
        val cleanedPolls = MessageDeduplicator.deduplicateStoredMessages(listOf(storedPoll1, storedPoll2))
        assertEquals(1, cleanedPolls.size)

        val shakedP1 = CapturedMessage(
            id = "shaked-1",
            groupName = "קבוצת לימוד - דוגמה",
            senderName = "דנה",
            messageText = "[Image]",
            timestamp = t0 + 1_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(MediaAttachment(MediaCategory.IMAGES, "Images/IMG-WA0003.jpg", "image/jpeg", "IMG-WA0003.jpg"))
        )
        val shakedP2 = CapturedMessage(
            id = "shaked-2",
            groupName = "קבוצת לימוד - דוגמה",
            senderName = "דנה",
            messageText = "[Image]",
            timestamp = t0 + 3_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(MediaAttachment(MediaCategory.IMAGES, "Images/IMG-WA0004.jpg", "image/jpeg", "IMG-WA0004.jpg"))
        )
        val shakedCaption = CapturedMessage(
            id = "shaked-cap",
            groupName = "קבוצת לימוד - דוגמה",
            senderName = "דנה",
            messageText = "📷 חומר למבחן בכימיה",
            timestamp = t0 + 5_000L,
            sourcePackage = "com.whatsapp"
        )
        val nofar1 = CapturedMessage(
            id = "nofar-a1",
            groupName = "קבוצת לימוד - דוגמה",
            senderName = "תמר לוי",
            messageText = "השאלות והתשובות למקרה שלא מבינים את הכתב שלו",
            timestamp = t0 + 10_000L,
            sourcePackage = "com.whatsapp",
            reactions = "🙏 2",
            attachments = listOf(MediaAttachment(MediaCategory.IMAGES, "Images/IMG-WA0005.jpg", "image/jpeg", "IMG-WA0005.jpg"))
        )
        val nofar2 = CapturedMessage(
            id = "nofar-a2",
            groupName = "קבוצת לימוד - דוגמה",
            senderName = "תמר לוי",
            messageText = "השאלות והתשובות למקרה שלא מבינים את הכתב שלו",
            timestamp = t0 + 55_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(MediaAttachment(MediaCategory.IMAGES, "Images/IMG-WA0007.jpg", "image/jpeg", "IMG-WA0007.jpg"))
        )
        val cleanedAlbums = MessageDeduplicator.deduplicateStoredMessages(
            listOf(shakedP1, shakedP2, shakedCaption, nofar1, nofar2)
        )
        assertEquals(2, cleanedAlbums.size)
        val shakedMerged = cleanedAlbums.first { it.senderName == "דנה" }
        assertEquals(2, shakedMerged.attachments.size)
        assertEquals("📷 חומר למבחן בכימיה", shakedMerged.messageText)
        val nofarMerged = cleanedAlbums.first { it.senderName == "תמר לוי" }
        assertEquals(2, nofarMerged.attachments.size)
        assertEquals("🙏 2", nofarMerged.reactions)
    }

    @Test
    fun matchesOutgoingSentMediaToActiveYouMessageAccessibilityChatOrMostRecentChat() {
        val baseTs = 1_700_700_000_000L
        val tracked = listOf("Mom", "Class", "Volleyball")

        // 1) Matches existing outgoing "You" placeholder message matching category & timestamp first
        val selfVideoPlaceholder = CapturedMessage(
            id = "you-vid",
            groupName = "Mom",
            senderName = "You",
            messageText = "🎥 Video",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            isFromSelf = true
        )
        val matchedExistingSelf = MediaSyncHelper.matchOutgoingMediaTargetGroup(
            fileCategory = MediaCategory.VIDEOS,
            fileLastModifiedMs = baseTs + 4_000L,
            isSentFolder = true,
            trackedGroups = tracked,
            messagesByGroup = mapOf("Mom" to listOf(selfVideoPlaceholder)),
            activeChatHistory = listOf(
                MediaSyncHelper.ActiveChatRecord(groupName = "Class", observedAtMs = baseTs + 1_000L)
            )
        )
        assertEquals("Mom", matchedExistingSelf)

        // 2) Never guesses a target group from open-chat history when no outgoing placeholder exists
        val noGuessFromActiveChat = MediaSyncHelper.matchOutgoingMediaTargetGroup(
            fileCategory = MediaCategory.IMAGES,
            fileLastModifiedMs = baseTs + 15_000L,
            isSentFolder = true,
            trackedGroups = tracked,
            messagesByGroup = mapOf(
                "Mom" to listOf(CapturedMessage("m1", "Mom", "Mom", "Hi", baseTs - 300_000L, "com.whatsapp"))
            ),
            activeChatHistory = listOf(
                MediaSyncHelper.ActiveChatRecord(groupName = "Class", observedAtMs = baseTs + 10_000L, fromSelfReplyOrAccessibility = true)
            )
        )
        assertNull(noGuessFromActiveChat)

        // 3) Never guesses from unrelated incoming messages or falls back when active chat was untracked
        val noActiveNoSelfGuess = MediaSyncHelper.matchOutgoingMediaTargetGroup(
            fileCategory = MediaCategory.DOCUMENTS,
            fileLastModifiedMs = baseTs + 60_000L,
            isSentFolder = true,
            trackedGroups = tracked,
            messagesByGroup = mapOf(
                "Mom" to listOf(CapturedMessage("m2", "Mom", "Mom", "Older", baseTs - 120_000L, "com.whatsapp")),
                "Volleyball" to listOf(CapturedMessage("v1", "Volleyball", "Coach", "Practice at 18:00", baseTs + 50_000L, "com.whatsapp"))
            ),
            activeChatHistory = emptyList()
        )
        assertNull(noActiveNoSelfGuess)

        val untrackedMostRecent = MediaSyncHelper.matchOutgoingMediaTargetGroup(
            fileCategory = MediaCategory.IMAGES,
            fileLastModifiedMs = baseTs + 45_000L,
            isSentFolder = true,
            trackedGroups = tracked,
            messagesByGroup = mapOf(
                "Mom" to listOf(CapturedMessage("m3", "Mom", "Mom", "Hello", baseTs - 30_000L, "com.whatsapp"))
            ),
            activeChatHistory = listOf(
                MediaSyncHelper.ActiveChatRecord(groupName = "Mom", observedAtMs = baseTs + 10_000L, isTracked = true),
                MediaSyncHelper.ActiveChatRecord(groupName = "Friends Group", observedAtMs = baseTs + 40_000L, isTracked = false)
            ),
            lastSeenWhatsAppTitle = "Friends Group"
        )
        assertNull(untrackedMostRecent)

        // 4) Guards shared Voice Notes folder so an incoming unmatched voicemail is NOT hijacked as self
        val incomingVoicemailPlaceholder = CapturedMessage(
            id = "inc-ptt",
            groupName = "Mom",
            senderName = "Mom",
            messageText = "🎤 Voicemail",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            isFromSelf = false
        )
        val guardedVoiceTarget = MediaSyncHelper.matchOutgoingMediaTargetGroup(
            fileCategory = MediaCategory.VOICEMAILS,
            fileLastModifiedMs = baseTs + 2_000L,
            isSentFolder = false,
            trackedGroups = tracked,
            messagesByGroup = mapOf("Mom" to listOf(incomingVoicemailPlaceholder)),
            activeChatHistory = listOf(
                MediaSyncHelper.ActiveChatRecord(groupName = "Mom", observedAtMs = baseTs + 1_000L)
            )
        )
        assertNull(guardedVoiceTarget)
    }

    @Test
    fun extractsStructuredAccessibilityPollsInLtrAndRtlAndUpdatesVotesInPlaceAcrossSelfAndOthers() {
        // 1) RTL Hebrew poll layout from Accessibility tree where vote counts sit to the left of labels
        val rtlNodes = listOf(
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "אימון מחר?",
                top = 100,
                left = 300,
                centerY = 120,
                resId = "com.whatsapp:id/poll_name"
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "Select one",
                top = 150,
                left = 400,
                centerY = 165
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "4",
                top = 200,
                left = 120,
                centerY = 220
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "מגיע",
                top = 200,
                left = 500,
                centerY = 220,
                isCheckedOrSelected = true
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "1",
                top = 260,
                left = 120,
                centerY = 280
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "לא מגיע",
                top = 260,
                left = 480,
                centerY = 280
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "הצג הצבעות",
                top = 320,
                left = 300,
                centerY = 340
            )
        )
        val parsedRtl = WhatsAppAccessibilityService.buildStructuredPollBodyFromLayout(
            questionCandidates = rtlNodes,
            contentNodes = rtlNodes,
            checkedBandCenterYs = emptyList()
        )
        assertEquals("Poll: אימון מחר?\nSelect one\n[x] מגיע (4)\n- לא מגיע (1)", parsedRtl)

        // 2) Outgoing (You) poll merges in place across vote count changes & voter notifications (even with equal string length)
        val t0 = 1_700_600_000_000L
        val selfPollCand = ExtractedMessageCandidate(
            groupName = "Volleyball",
            senderName = "You",
            messageText = "📊 Lunch spot?\n• Pizza (4)\n• Sushi (1)",
            timestamp = t0,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = true
        )
        val step1 = MessageDeduplicator.mergeCandidatesWithExisting(listOf(selfPollCand), emptyList())
        assertEquals(1, step1.newlyInserted.size)

        // Equal-length vote shift: Pizza (3) / Sushi (2) + selected checkmark
        val voteRescan = selfPollCand.copy(
            messageText = "📊 Lunch spot?\n• Pizza (3)\n✓ Sushi (2)",
            timestamp = t0 + 5 * 60_000L
        )
        assertFalse(MessageDeduplicator.isDuplicateCandidate(voteRescan, step1.newlyInserted))
        val step2 = MessageDeduplicator.mergeCandidatesWithExisting(listOf(voteRescan), step1.newlyInserted)
        assertEquals(0, step2.newlyInserted.size)
        assertEquals(1, step2.mergedExisting.size)
        assertEquals("Poll: Lunch spot?\n- Pizza (3)\n[x] Sushi (2)", step2.mergedExisting.single().messageText)

        // Other member votes in "You" poll via notification -> stays 1 poll owned by You without losing option breakdown
        val voterNotifCand = ExtractedMessageCandidate(
            groupName = "Volleyball",
            senderName = "Alice",
            messageText = "Alice voted in the poll \"Lunch spot?\"",
            timestamp = t0 + 15 * 60_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = false
        )
        val step3 = MessageDeduplicator.mergeCandidatesWithExisting(listOf(voterNotifCand), step2.mergedExisting)
        assertEquals(0, step3.newlyInserted.size)
        assertEquals(1, step3.mergedExisting.size)
        assertTrue(step3.mergedExisting.single().isFromSelf)
        assertEquals("You", step3.mergedExisting.single().senderName)
        assertEquals("Poll: Lunch spot?\n- Pizza (3)\n[x] Sushi (2)", step3.mergedExisting.single().messageText)
    }

    @Test
    fun ignoresPollHelperNoiseLabelsAllowsLiveUnselectAndDropsNumericVotePings() {
        // 1) Even without poll_name resourceId and with Hebrew/English helper labels, extracts the real question
        val obfuscatedNodes = listOf(
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "מה אוכלים הערב?",
                top = 100,
                left = 200,
                centerY = 120
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "Select one or more",
                top = 148,
                left = 200,
                centerY = 162
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "הצבעה לאחת או יותר",
                top = 175,
                left = 200,
                centerY = 188
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "פיצה",
                top = 220,
                left = 300,
                centerY = 238,
                isCheckedOrSelected = true
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "2",
                top = 220,
                left = 100,
                centerY = 238
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "סושי",
                top = 280,
                left = 300,
                centerY = 298,
                isCheckedOrSelected = false
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "1",
                top = 280,
                left = 100,
                centerY = 298
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "הצגת הצבעות",
                top = 340,
                left = 200,
                centerY = 355
            )
        )
        val parsed = WhatsAppAccessibilityService.buildStructuredPollBodyFromLayout(
            questionCandidates = obfuscatedNodes,
            contentNodes = obfuscatedNodes,
            checkedBandCenterYs = emptyList()
        )
        assertEquals("Poll: מה אוכלים הערב?\n[x] פיצה (2)\n- סושי (1)", parsed)

        // Wide poll bubble requires explicit delivery status / outgoing confirmation (never geometry alone)
        assertFalse(
            WhatsAppAccessibilityService.shouldMarkBubbleAsSelf(
                leftSpace = 190,
                rightSpace = 40,
                screenWidth = 1080,
                hasDeliveryStatus = false,
                explicitYouSender = false,
                hasIncomingSenderHeader = false,
                isPollBubble = true
            )
        )
        assertTrue(
            WhatsAppAccessibilityService.shouldMarkBubbleAsSelf(
                leftSpace = 190,
                rightSpace = 40,
                screenWidth = 1080,
                hasDeliveryStatus = true,
                explicitYouSender = false,
                hasIncomingSenderHeader = false,
                isPollBubble = true
            )
        )

        // 2) Live Accessibility unselect (✓ -> •) updates in place AND repairs corrupt helper question
        val t0 = 1_700_700_000_000L
        val corruptPoll = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "You",
            messageText = "📊 Select one or more",
            timestamp = t0,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = true
        )
        val step1 = MessageDeduplicator.mergeCandidatesWithExisting(listOf(corruptPoll), emptyList())
        assertEquals(1, step1.newlyInserted.size)

        val selectedCand = corruptPoll.copy(
            messageText = "📊 Dinner?\n✓ Pizza (1)\n• Sushi (0)",
            timestamp = t0 + 10_000L
        )
        val step2 = MessageDeduplicator.mergeCandidatesWithExisting(listOf(selectedCand), step1.newlyInserted)
        assertEquals(0, step2.newlyInserted.size)
        assertEquals(1, step2.mergedExisting.size)
        assertEquals("Poll: Dinner?\n[x] Pizza (1)\n- Sushi (0)", step2.mergedExisting.single().messageText)

        // Live UI unselect: [x] Pizza (1) -> - Pizza (0)
        val unselectedCand = selectedCand.copy(
            messageText = "Poll: Dinner?\n- Pizza (0)\n- Sushi (0)",
            timestamp = t0 + 15_000L
        )
        assertFalse(MessageDeduplicator.isDuplicateCandidate(unselectedCand, step2.mergedExisting))
        val step3 = MessageDeduplicator.mergeCandidatesWithExisting(listOf(unselectedCand), step2.mergedExisting)
        assertEquals("Poll: Dinner?\n- Pizza (0)\n- Sushi (0)", step3.mergedExisting.single().messageText)

        // 3) Notification "Voted in: \"📊 1\"" NEVER creates a stray message
        val pingPayload = basePayload(
            postTime = t0 + 20_000L,
            title = "Mom",
            text = "Voted in: \"📊 1\"",
            conversationTitle = "Mom",
            styleMessages = listOf(
                ParsedStyleMessage(
                    senderName = "Mom",
                    text = "Voted in: \"📊 1\"",
                    timestamp = t0 + 20_000L,
                    isFromSelf = false
                )
            )
        )
        assertTrue(NotificationParser.extractMessages(pingPayload, setOf("Mom").toList()).isEmpty())
        val rawPingCand = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "Mom",
            messageText = "Voted in: \"📊 1\"",
            timestamp = t0 + 20_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true,
            isFromSelf = false
        )
        assertTrue(MessageDeduplicator.isDuplicateCandidate(rawPingCand, step3.mergedExisting))
        val step4 = MessageDeduplicator.mergeCandidatesWithExisting(listOf(rawPingCand), step3.mergedExisting)
        assertEquals(0, step4.newlyInserted.size)
        assertEquals(1, step4.mergedExisting.size)

        // 4) Other member notification vote preserves user's own ✓ selection even when counts change
        val userSelectedCand = unselectedCand.copy(
            messageText = "📊 Dinner?\n✓ Pizza (1)\n• Sushi (0)",
            timestamp = t0 + 25_000L
        )
        val step5 = MessageDeduplicator.mergeCandidatesWithExisting(listOf(userSelectedCand), step4.mergedExisting)
        val bobNotifUpdate = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "Mom",
            messageText = "📊 Dinner?\n• Pizza (1)\n• Sushi (1)",
            timestamp = t0 + 30_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true,
            isFromSelf = false
        )
        val step6 = MessageDeduplicator.mergeCandidatesWithExisting(listOf(bobNotifUpdate), step5.mergedExisting)
        assertEquals("Poll: Dinner?\n[x] Pizza (1)\n- Sushi (1)", step6.mergedExisting.single().messageText)
    }

    @Test
    fun parsesNumericPollOptionLabelsSeparatelyFromVoteCountsInLtrAndRtlAndWithRowContainers() {
        // Reproduces "2" (1 vote) and "3" (1 vote) previously mangled as "2 1 (0 votes)" / "3 1 (0 votes)"
        val ltrNumericNodes = listOf(
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "Pick a number",
                top = 100,
                left = 200,
                centerY = 120
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "Select one or more",
                top = 148,
                left = 200,
                centerY = 162
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "2",
                top = 220,
                left = 240,
                centerY = 238,
                right = 270,
                isCheckedOrSelected = true,
                rowGroupId = 0,
                checkControlCenterX = 160
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "1",
                top = 220,
                left = 860,
                centerY = 238,
                right = 890,
                rowGroupId = 0,
                checkControlCenterX = 160
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "3",
                top = 290,
                left = 240,
                centerY = 308,
                right = 270,
                isCheckedOrSelected = false,
                rowGroupId = 1,
                checkControlCenterX = 160
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "1",
                top = 290,
                left = 860,
                centerY = 308,
                right = 890,
                rowGroupId = 1,
                checkControlCenterX = 160
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "View votes",
                top = 360,
                left = 240,
                centerY = 378
            )
        )
        val parsedLtr = WhatsAppAccessibilityService.buildStructuredPollBodyFromLayout(
            questionCandidates = ltrNumericNodes,
            contentNodes = ltrNumericNodes,
            checkedBandCenterYs = emptyList(),
            isRtlLayout = false
        )
        assertEquals("Poll: Pick a number\n[x] 2 (1)\n- 3 (1)", parsedLtr)

        val pollData = com.veltz_org.wadrivesync.data.model.PollParser.parse(parsedLtr)!!
        assertEquals(2, pollData.totalVotes)
        assertEquals(2, pollData.options.size)
        assertEquals("2", pollData.options[0].label)
        assertEquals(1, pollData.options[0].votes)
        assertTrue(pollData.options[0].isSelected)
        assertEquals("3", pollData.options[1].label)
        assertEquals(1, pollData.options[1].votes)

        val pollHtml = com.veltz_org.wadrivesync.data.html.HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Mom",
            messages = listOf(
                CapturedMessage(
                    id = "num-poll-1",
                    groupName = "Mom",
                    senderName = "You",
                    messageText = parsedLtr!!,
                    timestamp = 1_700_800_000_000L,
                    sourcePackage = "com.whatsapp",
                    isFromSelf = true
                )
            ),
            zoneId = java.time.ZoneOffset.UTC
        )
        assertTrue(pollHtml.contains(">2 votes total<"))
        assertTrue(pollHtml.contains(">1 vote<"))
        assertTrue(pollHtml.contains("width:100%"))
        assertFalse(pollHtml.contains("No votes yet"))

        // Also verify RTL numeric option layout (vote count on left, option + checkbox on right)
        val rtlNumericNodes = listOf(
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "איזו קומה?",
                top = 100,
                left = 400,
                centerY = 120
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "1",
                top = 200,
                left = 120,
                centerY = 220,
                right = 150
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "2",
                top = 200,
                left = 720,
                centerY = 220,
                right = 760,
                isCheckedOrSelected = true
            )
        )
        val parsedRtl = WhatsAppAccessibilityService.buildStructuredPollBodyFromLayout(
            questionCandidates = rtlNumericNodes,
            contentNodes = rtlNumericNodes,
            checkedBandCenterYs = emptyList(),
            isRtlLayout = true
        )
        assertEquals("Poll: איזו קומה?\n[x] 2 (1)", parsedRtl)
    }

    @Test
    fun collectsPostTraverseLocationHintsAndResolvesCirclePollOptionRows() {
        // Place/address visited before the "Location" badge or with obfuscated resId must still be retained post-traverse
        val preBadgeLocationHints = WhatsAppAccessibilityService.collectPostTraverseLocationHints(
            candidates = listOf(
                WhatsAppAccessibilityService.RawLocationCandidate(raw = "Azrieli Sarona Tower", resId = ""),
                WhatsAppAccessibilityService.RawLocationCandidate(raw = "Derech Menachem Begin 121, Tel Aviv", resId = ""),
                WhatsAppAccessibilityService.RawLocationCandidate(raw = "14:22", resId = "com.whatsapp:id/date"),
                WhatsAppAccessibilityService.RawLocationCandidate(raw = "Location shared", resId = "com.whatsapp:id/location_label"),
                WhatsAppAccessibilityService.RawLocationCandidate(raw = "מיקום משותף", resId = ""),
                WhatsAppAccessibilityService.RawLocationCandidate(raw = "Profile photo", resId = "", includeDescriptionFallback = true)
            ),
            isLocationBubble = true
        )
        assertEquals(
            listOf("Azrieli Sarona Tower", "Derech Menachem Begin 121, Tel Aviv"),
            preBadgeLocationHints
        )

        // Maps URL found on any child triggers post-traverse location extraction even if isLocationBubble was false
        val mapsUrlHints = WhatsAppAccessibilityService.collectPostTraverseLocationHints(
            candidates = listOf(
                WhatsAppAccessibilityService.RawLocationCandidate(raw = "Dizengoff Square", resId = ""),
                WhatsAppAccessibilityService.RawLocationCandidate(
                    raw = "https://maps.google.com/?q=32.0781,34.7736",
                    resId = "com.whatsapp:id/map_thumb",
                    includeDescriptionFallback = true
                )
            ),
            isLocationBubble = false
        )
        assertEquals(
            listOf("Dizengoff Square", "https://maps.google.com/?q=32.0781,34.7736"),
            mapsUrlHints
        )

        // Circle ImageView poll option rows (e.g. option "2" + vote count "1") without CheckBox/isCheckable still resolve checkX
        assertEquals(
            180,
            WhatsAppAccessibilityService.resolvePollOptionContainerCheckX(
                containsPollHeaderOrHint = false,
                hasCheckControl = false,
                foundCheckX = null,
                foundIconX = 180,
                textLeafCount = 2
            )
        )
        // Standard CheckBox row returns checkbox centerX
        assertEquals(
            140,
            WhatsAppAccessibilityService.resolvePollOptionContainerCheckX(
                containsPollHeaderOrHint = false,
                hasCheckControl = true,
                foundCheckX = 140,
                foundIconX = 140,
                textLeafCount = 1
            )
        )
        // Poll header / hint containers are rejected
        assertNull(
            WhatsAppAccessibilityService.resolvePollOptionContainerCheckX(
                containsPollHeaderOrHint = true,
                hasCheckControl = true,
                foundCheckX = 140,
                foundIconX = 180,
                textLeafCount = 2
            )
        )
    }

    @Test
    fun parsesNumericQuestionPollAndSeparatesNumericOptionsFromVotesEvenWhenResIdsObfuscated() {
        val nodes = listOf(
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "1",
                top = 100,
                left = 220,
                centerY = 120
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "Select one or more",
                top = 145,
                left = 220,
                centerY = 160
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "2",
                top = 210,
                left = 220,
                centerY = 230,
                right = 245,
                isCheckedOrSelected = true
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "1",
                top = 260,
                left = 860,
                centerY = 285,
                right = 885
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "3",
                top = 340,
                left = 220,
                centerY = 360,
                right = 245
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "1",
                top = 390,
                left = 860,
                centerY = 415,
                right = 885
            )
        )
        val parsed = WhatsAppAccessibilityService.buildStructuredPollBodyFromLayout(
            questionCandidates = nodes,
            contentNodes = nodes,
            checkedBandCenterYs = emptyList(),
            isRtlLayout = false
        )
        assertEquals("Poll: 1\n[x] 2 (1)\n- 3 (1)", parsed)

        val poll = com.veltz_org.wadrivesync.data.model.PollParser.parse(parsed)!!
        assertEquals("1", poll.question)
        assertEquals(2, poll.totalVotes)
        assertEquals(2, poll.options.size)
        assertEquals("2", poll.options[0].label)
        assertEquals(1, poll.options[0].votes)
        assertEquals("3", poll.options[1].label)
        assertEquals(1, poll.options[1].votes)
    }

    @Test
    fun rejectsMultiOptionPollWrappersAndSeparatesHebrewAndNumericOptionsWithZeroVotes() {
        // Multi-option wrapper holding >3 text leaves or >1 check/subrow must return null
        assertNull(
            WhatsAppAccessibilityService.resolvePollOptionContainerCheckX(
                containsPollHeaderOrHint = false,
                hasCheckControl = true,
                foundCheckX = 140,
                foundIconX = null,
                textLeafCount = 4,
                checkControlCount = 2,
                circleIconCount = 0,
                nestedOptionSubrowCount = 2
            )
        )
        assertNull(
            WhatsAppAccessibilityService.resolvePollOptionContainerCheckX(
                containsPollHeaderOrHint = false,
                hasCheckControl = false,
                foundCheckX = null,
                foundIconX = 180,
                textLeafCount = 4,
                checkControlCount = 0,
                circleIconCount = 2,
                nestedOptionSubrowCount = 2
            )
        )

        // Real Mom poll ("בדיקה" / option 1: "1" [0 votes] / option 2: "שתיים" [0 votes])
        val twoOptionNodes = listOf(
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "בדיקה",
                top = 100,
                left = 420,
                centerY = 120
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "בחרו אפשרות אחת",
                top = 145,
                left = 400,
                centerY = 160
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "1",
                top = 200,
                left = 680,
                centerY = 220,
                right = 710,
                rowGroupId = 0,
                checkControlCenterX = 760
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "0",
                top = 200,
                left = 120,
                centerY = 220,
                right = 150,
                rowGroupId = 0,
                checkControlCenterX = 760
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "שתיים",
                top = 265,
                left = 620,
                centerY = 285,
                right = 710,
                rowGroupId = 1,
                checkControlCenterX = 760
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "0",
                top = 265,
                left = 120,
                centerY = 285,
                right = 150,
                rowGroupId = 1,
                checkControlCenterX = 760
            )
        )
        val parsed = WhatsAppAccessibilityService.buildStructuredPollBodyFromLayout(
            questionCandidates = twoOptionNodes,
            contentNodes = twoOptionNodes,
            checkedBandCenterYs = emptyList(),
            isRtlLayout = true
        )
        assertEquals("Poll: בדיקה\nSelect one\n- 1 (0)\n- שתיים (0)", parsed)

        val poll = com.veltz_org.wadrivesync.data.model.PollParser.parse(parsed)!!
        assertEquals("בדיקה", poll.question)
        assertEquals(2, poll.options.size)
        assertEquals("1", poll.options[0].label)
        assertEquals(0, poll.options[0].votes)
        assertEquals("שתיים", poll.options[1].label)
        assertEquals(0, poll.options[1].votes)

        // Verify replacing an older merged "1 שתיים 0" stored poll with clean per-row Accessibility snapshot
        val brokenStored = CapturedMessage(
            id = "mom-poll-broken",
            groupName = "Mom",
            senderName = "You",
            messageText = "📊 בדיקה\n• 1 שתיים 0 (0)",
            timestamp = 1_700_900_000_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true
        )
        val liveUpdate = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "You",
            messageText = "📊 בדיקה\n✓ 1 (1)\n• שתיים (1)",
            timestamp = 1_700_900_000_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = true
        )
        val merged = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(liveUpdate),
            existingMessages = listOf(brokenStored)
        )
        assertEquals(1, merged.mergedExisting.size)
        assertEquals("Poll: בדיקה\n[x] 1 (1)\n- שתיים (1)", merged.mergedExisting[0].messageText)
    }

    @Test
    fun structuralAccessibilityFallbackPrefersTopTitleIgnoresSubtitlesAndAcceptsObfuscatedComposer() {
        // 1) Explicit :id/conversation_contact_name wins first when present
        val explicitPicked = WhatsAppAccessibilityService.pickBestToolbarTitleCandidate(
            candidates = listOf(
                WhatsAppAccessibilityService.ToolbarTitleCandidate("3", top = 60, bottom = 100, left = 20, right = 60),
                WhatsAppAccessibilityService.ToolbarTitleCandidate("tap here for contact info", top = 160, bottom = 200, left = 180, right = 700),
                WhatsAppAccessibilityService.ToolbarTitleCandidate(
                    "Mom (4 unread)",
                    top = 90,
                    bottom = 145,
                    left = 180,
                    right = 400,
                    resId = "com.whatsapp:id/conversation_contact_name"
                )
            ),
            trackedGroups = listOf("Mom")
        )
        assertEquals("Mom", explicitPicked?.text)

        // 2) Structural fallback with obfuscated resIds ignores unread badge, subtitle, pinned banner, and member list
        val structuralPicked = WhatsAppAccessibilityService.pickBestToolbarTitleCandidate(
            candidates = listOf(
                WhatsAppAccessibilityService.ToolbarTitleCandidate("12", top = 70, bottom = 105, left = 16, right = 64, resId = "com.whatsapp:id/x1"),
                WhatsAppAccessibilityService.ToolbarTitleCandidate("tap here for group info", top = 165, bottom = 200, left = 180, right = 680, resId = "com.whatsapp:id/x2"),
                WhatsAppAccessibilityService.ToolbarTitleCandidate("You, Alice, Bob, Charlie", top = 165, bottom = 200, left = 180, right = 720, resId = "com.whatsapp:id/x3"),
                WhatsAppAccessibilityService.ToolbarTitleCandidate("Pinned message", top = 220, bottom = 260, left = 40, right = 900, resId = "com.whatsapp:id/x4"),
                WhatsAppAccessibilityService.ToolbarTitleCandidate("הקש כאן לפרטי הקבוצה", top = 165, bottom = 200, left = 180, right = 700, resId = "com.whatsapp:id/x5"),
                WhatsAppAccessibilityService.ToolbarTitleCandidate("קבוצת לימוד - דוגמה", top = 85, bottom = 145, left = 180, right = 760, resId = "com.whatsapp:id/obf_title")
            ),
            trackedGroups = listOf("קבוצת לימוד - דוגמה", "Mom")
        )
        assertEquals("קבוצת לימוד - דוגמה", structuralPicked?.text)

        // Rejects generic WhatsApp home screen headers
        assertNull(
            WhatsAppAccessibilityService.pickBestToolbarTitleCandidate(
                candidates = listOf(
                    WhatsAppAccessibilityService.ToolbarTitleCandidate("WhatsApp", top = 80, bottom = 140, left = 40, right = 400),
                    WhatsAppAccessibilityService.ToolbarTitleCandidate("Chats", top = 145, bottom = 190, left = 40, right = 250)
                ),
                trackedGroups = listOf("Mom")
            )
        )

        // 3) Structural composer accepts obfuscated bottom EditText & keyboard-raised Voice Note button, rejects top Search
        assertTrue(
            WhatsAppAccessibilityService.isStructuralComposeControl(
                resId = "com.whatsapp:id/obf_input",
                isVisible = true,
                isInputClass = true,
                rectTop = 1150,
                rectBottom = 1280,
                rectWidth = 650,
                rectHeight = 130,
                screenWidth = 1080,
                screenHeight = 2400,
                rootTop = 0,
                rootBottom = 2400,
                hintText = "Message",
                contentDesc = null
            )
        )
        assertTrue(
            WhatsAppAccessibilityService.isStructuralComposeControl(
                resId = "com.whatsapp:id/obf_mic",
                isVisible = true,
                isInputClass = false,
                rectTop = 2120,
                rectBottom = 2240,
                rectWidth = 120,
                rectHeight = 120,
                screenWidth = 1080,
                screenHeight = 2400,
                rootTop = 0,
                rootBottom = 2400,
                hintText = null,
                contentDesc = "Voice message"
            )
        )
        assertFalse(
            WhatsAppAccessibilityService.isStructuralComposeControl(
                resId = "com.whatsapp:id/search_box",
                isVisible = true,
                isInputClass = true,
                rectTop = 180,
                rectBottom = 290,
                rectWidth = 800,
                rectHeight = 110,
                screenWidth = 1080,
                screenHeight = 2400,
                rootTop = 0,
                rootBottom = 2400,
                hintText = "Search...",
                contentDesc = null
            )
        )

        // 4) Stickers hint inference & targeted Private + 4 newest YYYYWW folder scan
        assertEquals(MediaCategory.STICKERS, MediaSyncHelper.inferHintCategory("🖼 Sticker"))
        assertEquals(MediaCategory.STICKERS, MediaSyncHelper.inferHintCategory("🖼 מדבקה"))
        assertEquals(MediaCategory.STICKERS, MediaSyncHelper.inferHintCategory("🖼 סטיקר"))
        assertEquals(MediaCategory.IMAGES, MediaSyncHelper.inferHintCategory("📷 Photo"))

        val tempRoot = java.nio.file.Files.createTempDirectory("wa_targeted_scan_test").toFile()
        try {
            val nowMs = System.currentTimeMillis()
            val imagesDir = java.io.File(tempRoot, "WhatsApp Images").apply { mkdirs() }
            val privateImages = java.io.File(imagesDir, "Private").apply { mkdirs() }
            val privateImgFile = java.io.File(privateImages, "IMG-PRIVATE-1.jpg").apply {
                writeBytes(byteArrayOf(1, 2, 3))
                setLastModified(nowMs)
            }
            val imgCandidates = mutableListOf<MediaSyncHelper.LocalMediaCandidate>()
            MediaSyncHelper.collectTargetedCategoryFiles(
                categoryDir = imagesDir,
                category = MediaCategory.IMAGES,
                isBusiness = false,
                sentAndVoiceOnly = false,
                minTime = nowMs - 60_000L,
                maxTime = nowMs + 60_000L,
                claimedSourceFiles = emptySet(),
                seenFilePaths = mutableSetOf(),
                out = imgCandidates
            )
            assertEquals(listOf(privateImgFile.name), imgCandidates.map { it.file.name })
            assertFalse(imgCandidates.single().isSentFolder)

            val voiceDir = java.io.File(tempRoot, "WhatsApp Voice Notes").apply { mkdirs() }
            val createdVoiceNames = listOf("202642", "202643", "202644", "202645", "202646").map { week ->
                val wkDir = java.io.File(voiceDir, week).apply { mkdirs() }
                val targetDir = if (week == "202644") java.io.File(wkDir, "sub").apply { mkdirs() } else wkDir
                java.io.File(targetDir, "PTT-$week.opus").apply {
                    writeBytes(byteArrayOf(4, 5, 6))
                    setLastModified(nowMs)
                }.name
            }
            val voiceCandidates = mutableListOf<MediaSyncHelper.LocalMediaCandidate>()
            MediaSyncHelper.collectTargetedCategoryFiles(
                categoryDir = voiceDir,
                category = MediaCategory.VOICEMAILS,
                isBusiness = false,
                sentAndVoiceOnly = true,
                minTime = nowMs - 60_000L,
                maxTime = nowMs + 60_000L,
                claimedSourceFiles = emptySet(),
                seenFilePaths = mutableSetOf(),
                out = voiceCandidates
            )
            val foundNames = voiceCandidates.map { it.file.name }.toSet()
            assertEquals(
                setOf("PTT-202646.opus", "PTT-202645.opus", "PTT-202644.opus", "PTT-202643.opus"),
                foundNames
            )
            assertFalse("PTT-202642.opus" in foundNames)
            assertTrue(createdVoiceNames.size == 5)

            // Also verify waze.com link is extracted from NotificationParser messages
            val wazePayload = basePayload(
                postTime = 1_700_000_000_000L,
                title = "Mom",
                text = "Omw https://waze.com/ul?ll=32.0853,34.7818&navigate=yes",
                conversationTitle = "Mom"
            )
            val wazeMsgs = NotificationParser.extractMessages(wazePayload, listOf("Mom"))
            assertEquals(1, wazeMsgs.size)
            assertTrue(wazeMsgs.single().messageText.contains("https://waze.com/ul?ll=32.0853,34.7818&navigate=yes"))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun detectsOutgoingRightAlignmentCheckmarksBottomRowsAndCompactPollOptions() {
        // 1) Right alignment with 0.12 * screenWidth threshold + checkmarks (ignoring false substrings like "unread")
        assertTrue(
            WhatsAppAccessibilityService.isStrictlyRightAlignedOutgoing(
                leftSpace = 150,
                rightSpace = 40,
                screenWidth = 1080
            )
        )
        assertFalse(
            WhatsAppAccessibilityService.isStrictlyRightAlignedOutgoing(
                leftSpace = 40,
                rightSpace = 400,
                screenWidth = 1080
            )
        )
        assertTrue(WhatsAppAccessibilityService.isDeliveryStatusIndicator("delivered, 6:58 pm"))
        assertTrue(WhatsAppAccessibilityService.isDeliveryStatusIndicator("נשלח"))
        assertTrue(WhatsAppAccessibilityService.isDeliveryStatusIndicator("נקראה"))
        assertTrue(WhatsAppAccessibilityService.isDeliveryStatusIndicator("", "com.whatsapp:id/status", "android.widget.ImageView"))
        assertFalse(WhatsAppAccessibilityService.isDeliveryStatusIndicator("4 unread messages"))
        assertFalse(WhatsAppAccessibilityService.isDeliveryStatusIndicator("present box"))

        // 2) Bottom-most 1-line outgoing "?" bubble (> 86% height) & partially scrolled polls stay inside viewport
        assertTrue(
            WhatsAppAccessibilityService.isRowInChatViewport(
                rowTop = 2075,
                rowBottom = 2195,
                minMessageTop = 336,
                maxMessageBottom = 2248
            )
        )
        assertTrue(
            WhatsAppAccessibilityService.isRowInChatViewport(
                rowTop = 180,
                rowBottom = 760,
                minMessageTop = 336,
                maxMessageBottom = 2248
            )
        )
        assertFalse(
            WhatsAppAccessibilityService.isRowInChatViewport(
                rowTop = 100,
                rowBottom = 320,
                minMessageTop = 336,
                maxMessageBottom = 2248
            )
        )

        // 3) Send button & poll clicks trigger relevant scan even before cached active-chat state settles
        assertTrue(
            WhatsAppAccessibilityService.isRelevantSendOrChatClick(
                eventDesc = "Send",
                eventText = null,
                nodeDesc = null,
                nodeResId = null,
                nodeIsCheckable = false,
                hasActiveTrackedChat = false
            )
        )
        assertTrue(
            WhatsAppAccessibilityService.isRelevantSendOrChatClick(
                eventDesc = "שליחה",
                eventText = null,
                nodeDesc = null,
                nodeResId = null,
                nodeIsCheckable = false,
                hasActiveTrackedChat = false
            )
        )
        assertTrue(
            WhatsAppAccessibilityService.isRelevantSendOrChatClick(
                eventDesc = null,
                eventText = null,
                nodeDesc = null,
                nodeResId = "com.whatsapp:id/poll_option_checkbox",
                nodeIsCheckable = true,
                hasActiveTrackedChat = false
            )
        )
        assertFalse(
            WhatsAppAccessibilityService.isRelevantSendOrChatClick(
                eventDesc = "Search",
                eventText = null,
                nodeDesc = "Search",
                nodeResId = "com.whatsapp:id/menuitem_search",
                nodeIsCheckable = false,
                hasActiveTrackedChat = false
            )
        )

        // 4) Compact vertical spacing (45px between options) without rowGroupId NEVER glues "1 שתיים 0"
        val compactNoGroupIdNodes = listOf(
            WhatsAppAccessibilityService.PollLayoutNode(text = "בדיקה", top = 100, left = 400, centerY = 118),
            WhatsAppAccessibilityService.PollLayoutNode(text = "1", top = 190, left = 680, centerY = 202, right = 710),
            WhatsAppAccessibilityService.PollLayoutNode(text = "0", top = 190, left = 120, centerY = 202, right = 150),
            WhatsAppAccessibilityService.PollLayoutNode(text = "שתיים", top = 235, left = 620, centerY = 247, right = 710),
            WhatsAppAccessibilityService.PollLayoutNode(text = "0", top = 235, left = 120, centerY = 247, right = 150)
        )
        val parsedCompact = WhatsAppAccessibilityService.buildStructuredPollBodyFromLayout(
            questionCandidates = compactNoGroupIdNodes,
            contentNodes = compactNoGroupIdNodes,
            checkedBandCenterYs = emptyList(),
            isRtlLayout = true
        )
        assertEquals("Poll: בדיקה\n- 1 (0)\n- שתיים (0)", parsedCompact)

        // 5) "voted for <opt> in <poll>" notification extracts the poll question cleanly
        assertEquals(
            "Dinner?",
            com.veltz_org.wadrivesync.data.model.PollParser.extractVotedPollQuestion(
                "Mom voted for \"Pizza\" in \"Dinner?\""
            )
        )
        assertEquals(
            "בדיקה",
            com.veltz_org.wadrivesync.data.model.PollParser.extractVotedPollQuestion(
                "אמא הצביעה עבור \"שתיים\" בסקר \"בדיקה\""
            )
        )
        assertEquals(
            "Dessert?",
            com.veltz_org.wadrivesync.data.model.PollParser.extractVotedPollQuestion(
                "Mom voted in \"Dessert?\""
            )
        )
    }

    @Test
    fun evaluatesStructuralOpenChatToolbarComposerBackControlAndSkipDiagnosticsWithoutResIds() {
        // 1) MultiAutoCompleteTextView & MentionableEntry recognized as compose input even with isEditable = false
        assertTrue(WhatsAppAccessibilityService.isMessageInputClassName("android.widget.MultiAutoCompleteTextView", false))
        assertTrue(WhatsAppAccessibilityService.isMessageInputClassName("com.whatsapp.mentions.MentionableEntry", false))
        assertTrue(WhatsAppAccessibilityService.isMessageInputClassName("android.view.View", true))
        assertFalse(WhatsAppAccessibilityService.isMessageInputClassName("android.widget.TextView", false))

        // Bottom 25% hint ("הודעה" / "Message") counts as compose control even with obfuscated resId
        assertTrue(
            WhatsAppAccessibilityService.isStructuralComposeControl(
                resId = "com.whatsapp:id/obf_compose",
                isVisible = true,
                isInputClass = false,
                rectTop = 2120,
                rectBottom = 2230,
                rectWidth = 620,
                rectHeight = 110,
                screenWidth = 1080,
                screenHeight = 2400,
                rootTop = 0,
                rootBottom = 2400,
                hintText = "הודעה",
                contentDesc = null
            )
        )

        // Top toolbar Back button recognized structurally in top 18% near left or right edge
        assertTrue(
            WhatsAppAccessibilityService.isTopToolbarBackControl(
                resId = "com.whatsapp:id/obf_nav",
                contentDesc = "Navigate up",
                rectTop = 90,
                rectBottom = 190,
                rectLeft = 12,
                rectRight = 132,
                rootTop = 0,
                rootLeft = 0,
                rootRight = 1080,
                screenWidth = 1080,
                screenHeight = 2400
            )
        )
        assertTrue(
            WhatsAppAccessibilityService.isTopToolbarBackControl(
                resId = "com.whatsapp:id/rtl_nav",
                contentDesc = "חזרה",
                rectTop = 90,
                rectBottom = 190,
                rectLeft = 950,
                rectRight = 1068,
                rootTop = 0,
                rootLeft = 0,
                rootRight = 1080,
                screenWidth = 1080,
                screenHeight = 2400
            )
        )

        // 2) Open tracked 1-on-1 & group chats detected cleanly even with zero known IDs and a single tab word present
        val openMomEval = WhatsAppAccessibilityService.evaluateOpenChatState(
            toolbarCandidates = listOf(
                WhatsAppAccessibilityService.ToolbarTitleCandidate("WhatsApp", top = 60, bottom = 95, left = 40, right = 240),
                WhatsAppAccessibilityService.ToolbarTitleCandidate("Search", top = 80, bottom = 120, left = 700, right = 820),
                WhatsAppAccessibilityService.ToolbarTitleCandidate("Mom", top = 85, bottom = 145, left = 180, right = 420, resId = "com.whatsapp:id/obf1"),
                WhatsAppAccessibilityService.ToolbarTitleCandidate("online", top = 150, bottom = 185, left = 180, right = 340, resId = "com.whatsapp:id/obf2")
            ),
            trackedGroups = listOf("Mom", "קבוצת לימוד - דוגמה"),
            hasVisibleChatsRow = false,
            hasVisibleSearchInput = false,
            hasForwardHeader = false,
            homeTabsFoundCount = 1,
            hasComposeBarNode = true,
            hasBackButtonInTopToolbar = true,
            hasScrollableMessageList = true,
            preferredTopBandMaxBottom = 384
        )
        assertTrue(openMomEval.isOpenConversation)
        assertEquals("Mom", openMomEval.matchedGroup)
        assertEquals("Mom", openMomEval.observedTitle)
        assertNull(openMomEval.skipDiagnosticReason)

        // Announcement / read-only group with Back button + top toolbar title + RecyclerView still works without input box
        val readOnlyGroupEval = WhatsAppAccessibilityService.evaluateOpenChatState(
            toolbarCandidates = listOf(
                WhatsAppAccessibilityService.ToolbarTitleCandidate("קבוצת לימוד - דוגמה", top = 85, bottom = 145, left = 180, right = 780),
                WhatsAppAccessibilityService.ToolbarTitleCandidate("You, Teacher A, Teacher B", top = 152, bottom = 188, left = 180, right = 720)
            ),
            trackedGroups = listOf("Mom", "קבוצת לימוד - דוגמה"),
            hasVisibleChatsRow = false,
            hasVisibleSearchInput = false,
            hasForwardHeader = false,
            homeTabsFoundCount = 0,
            hasComposeBarNode = false,
            hasBackButtonInTopToolbar = true,
            hasScrollableMessageList = true,
            preferredTopBandMaxBottom = 384
        )
        assertTrue(readOnlyGroupEval.isOpenConversation)
        assertEquals("קבוצת לימוד - דוגמה", readOnlyGroupEval.matchedGroup)

        // 3) Untracked open chat exposes real title in skip diagnostics instead of generic "WhatsApp"
        val untrackedEval = WhatsAppAccessibilityService.evaluateOpenChatState(
            toolbarCandidates = listOf(
                WhatsAppAccessibilityService.ToolbarTitleCandidate("Work Team", top = 85, bottom = 145, left = 180, right = 500)
            ),
            trackedGroups = listOf("Mom"),
            hasVisibleChatsRow = false,
            hasVisibleSearchInput = false,
            hasForwardHeader = false,
            homeTabsFoundCount = 0,
            hasComposeBarNode = true,
            hasBackButtonInTopToolbar = true,
            hasScrollableMessageList = true
        )
        assertTrue(untrackedEval.isOpenConversation)
        assertNull(untrackedEval.matchedGroup)
        assertEquals("Work Team", untrackedEval.observedTitle)
        assertEquals("title=\"Work Team\" not in tracked_groups", untrackedEval.skipDiagnosticReason)

        // 4) Main Chats list & missing input box report exact skip reasons
        val mainListEval = WhatsAppAccessibilityService.evaluateOpenChatState(
            toolbarCandidates = listOf(
                WhatsAppAccessibilityService.ToolbarTitleCandidate("WhatsApp", top = 80, bottom = 140, left = 40, right = 340)
            ),
            trackedGroups = listOf("Mom"),
            hasVisibleChatsRow = true,
            hasVisibleSearchInput = false,
            hasForwardHeader = false,
            homeTabsFoundCount = 4,
            hasComposeBarNode = false,
            hasBackButtonInTopToolbar = false,
            hasScrollableMessageList = true
        )
        assertFalse(mainListEval.isOpenConversation)
        assertEquals("title=\"WhatsApp\" (main list)", mainListEval.skipDiagnosticReason)

        val noInputEval = WhatsAppAccessibilityService.evaluateOpenChatState(
            toolbarCandidates = listOf(
                WhatsAppAccessibilityService.ToolbarTitleCandidate("Mom", top = 85, bottom = 145, left = 180, right = 420)
            ),
            trackedGroups = listOf("Mom"),
            hasVisibleChatsRow = false,
            hasVisibleSearchInput = false,
            hasForwardHeader = false,
            homeTabsFoundCount = 0,
            hasComposeBarNode = false,
            hasBackButtonInTopToolbar = false,
            hasScrollableMessageList = true
        )
        assertFalse(noInputEval.isOpenConversation)
        assertEquals("title=\"Mom\" (no input box found)", noInputEval.skipDiagnosticReason)
    }

    @Test
    fun ignoresNonChatOverlaysWithoutSkipSpamAndNeverDropsRepeatedAccessibilityMessages() {
        // 1) "Create poll", "Search...", "Gallery", etc. are marked as non-chat overlays (no "not in tracked_groups" log)
        assertTrue(WhatsAppAccessibilityService.isNonChatOverlayTitle("Create poll"))
        assertTrue(WhatsAppAccessibilityService.isNonChatOverlayTitle("יצירת סקר"))
        assertTrue(WhatsAppAccessibilityService.isNonChatOverlayTitle("Search..."))
        assertTrue(WhatsAppAccessibilityService.isNonChatOverlayTitle("Gallery"))
        assertFalse(WhatsAppAccessibilityService.isNonChatOverlayTitle("Mom"))
        assertFalse(WhatsAppAccessibilityService.isNonChatOverlayTitle("קבוצת לימוד - דוגמה"))

        val createPollEval = WhatsAppAccessibilityService.evaluateOpenChatState(
            toolbarCandidates = listOf(
                WhatsAppAccessibilityService.ToolbarTitleCandidate("Create poll", top = 85, bottom = 145, left = 180, right = 500)
            ),
            trackedGroups = listOf("Mom"),
            hasVisibleChatsRow = false,
            hasVisibleSearchInput = false,
            hasForwardHeader = false,
            homeTabsFoundCount = 0,
            hasComposeBarNode = true,
            hasBackButtonInTopToolbar = true,
            hasScrollableMessageList = true
        )
        assertFalse(createPollEval.isOpenConversation)
        assertTrue(createPollEval.isNonChatOverlay)
        assertNull(createPollEval.skipDiagnosticReason)

        val searchOverlayEval = WhatsAppAccessibilityService.evaluateOpenChatState(
            toolbarCandidates = listOf(
                WhatsAppAccessibilityService.ToolbarTitleCandidate("Mom", top = 85, bottom = 145, left = 180, right = 420)
            ),
            trackedGroups = listOf("Mom"),
            hasVisibleChatsRow = false,
            hasVisibleSearchInput = true,
            hasForwardHeader = false,
            homeTabsFoundCount = 0,
            hasComposeBarNode = true,
            hasBackButtonInTopToolbar = true,
            hasScrollableMessageList = true
        )
        assertFalse(searchOverlayEval.isOpenConversation)
        assertTrue(searchOverlayEval.isNonChatOverlay)
        assertNull(searchOverlayEval.skipDiagnosticReason)

        // 2) v1.0.64 30-minute cross-source deduplication + phone number stripping from sender headers
        val baseTs = 1_700_037_000_000L
        val alignedMinuteTs = (baseTs / 60_000L) * 60_000L
        val firstOk = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "You",
            messageText = "Ok",
            timestamp = alignedMinuteTs,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = true
        )
        val merge1 = MessageDeduplicator.mergeCandidatesWithExisting(listOf(firstOk), emptyList())
        assertEquals(1, merge1.newlyInserted.size)

        val crossSource8MinLater = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "You",
            messageText = "Ok",
            timestamp = alignedMinuteTs + 8 * 60_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = true
        )
        assertTrue(MessageDeduplicator.isDuplicateCandidate(crossSource8MinLater, merge1.newlyInserted))

        val secondOk35MinLater = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "You",
            messageText = "Ok",
            timestamp = alignedMinuteTs + 35 * 60_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = true
        )
        assertFalse(MessageDeduplicator.isDuplicateCandidate(secondOk35MinLater, merge1.newlyInserted))
        val merge2 = MessageDeduplicator.mergeCandidatesWithExisting(listOf(secondOk35MinLater), merge1.newlyInserted)
        assertEquals(1, merge2.newlyInserted.size)
        val storedAfterTwo = MessageDeduplicator.deduplicateStoredMessages(merge1.newlyInserted + merge2.newlyInserted)
        assertEquals(2, storedAfterTwo.size)

        // Group sender header with inline phone number strips phone number while preserving ~ for non-contacts
        assertEquals("~ יעל כהן", NotificationParser.cleanSenderName("~ יעל כהן +972 50-000-0002"))
        assertEquals("~ יעל כהן", NotificationParser.cleanSenderName("+972 50-000-0002 ~ יעל כהן"))

        // Phone-attributed Accessibility duplicate merges into real contact's message
        val phoneSenderRow = CapturedMessage(
            id = "ph-sender-1",
            groupName = "קבוצת לימוד - דוגמה",
            senderName = "+972 50-000-0002",
            messageText = "היי מה נשמע",
            timestamp = alignedMinuteTs,
            sourcePackage = "com.whatsapp"
        )
        val realNameRow = CapturedMessage(
            id = "real-name-1",
            groupName = "קבוצת לימוד - דוגמה",
            senderName = "יעל כהן",
            messageText = "היי מה נשמע",
            timestamp = alignedMinuteTs + 15_000L,
            sourcePackage = "com.whatsapp"
        )
        val dedupedPhoneSender = MessageDeduplicator.deduplicateStoredMessages(listOf(phoneSenderRow, realNameRow))
        assertEquals(1, dedupedPhoneSender.size)
        assertEquals("יעל כהן", dedupedPhoneSender.single().senderName)
    }

    @Test
    fun capturesPollOptionMatchingQuestionPreservesSelectOneUpdatesActiveVotesDedupesLocationsAndSkipsEmptyCards() {
        // 1) Question "Test" with Option 1 "Test" = 2 votes and Option 2 "Tests" = 1 vote -> captures BOTH options!
        val pollNodes = listOf(
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "Test",
                top = 100,
                left = 200,
                centerY = 120,
                resId = "com.whatsapp:id/poll_name"
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "Select one",
                top = 148,
                left = 200,
                centerY = 162
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "Test",
                top = 210,
                left = 240,
                centerY = 230,
                right = 310,
                isCheckedOrSelected = true,
                rowGroupId = 0,
                checkControlCenterX = 160
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "2",
                top = 210,
                left = 860,
                centerY = 230,
                right = 890,
                rowGroupId = 0,
                checkControlCenterX = 160
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "Tests",
                top = 280,
                left = 240,
                centerY = 300,
                right = 330,
                isCheckedOrSelected = false,
                rowGroupId = 1,
                checkControlCenterX = 160
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "1",
                top = 280,
                left = 860,
                centerY = 300,
                right = 890,
                rowGroupId = 1,
                checkControlCenterX = 160
            ),
            WhatsAppAccessibilityService.PollLayoutNode(
                text = "View votes",
                top = 350,
                left = 300,
                centerY = 370
            )
        )
        val builtPoll = WhatsAppAccessibilityService.buildStructuredPollBodyFromLayout(
            questionCandidates = pollNodes,
            contentNodes = pollNodes,
            checkedBandCenterYs = emptyList(),
            isRtlLayout = false
        )
        assertEquals("Poll: Test\nSelect one\n[x] Test (2)\n- Tests (1)", builtPoll)

        val parsedPoll = com.veltz_org.wadrivesync.data.model.PollParser.parse(builtPoll)!!
        assertEquals("Test", parsedPoll.question)
        assertEquals("Select one", parsedPoll.subtitle)
        assertEquals(3, parsedPoll.totalVotes)
        assertEquals(2, parsedPoll.options.size)
        assertEquals("Test", parsedPoll.options[0].label)
        assertEquals(2, parsedPoll.options[0].votes)
        assertEquals("Tests", parsedPoll.options[1].label)
        assertEquals(1, parsedPoll.options[1].votes)

        // "View votes" click is ignored and voter sheet titles are treated as non-chat overlays
        assertFalse(
            WhatsAppAccessibilityService.isRelevantSendOrChatClick(
                eventDesc = "View votes",
                eventText = null,
                nodeDesc = "View votes",
                nodeResId = "com.whatsapp:id/view_votes",
                nodeIsCheckable = false,
                hasActiveTrackedChat = true
            )
        )
        assertTrue(WhatsAppAccessibilityService.isNonChatOverlayTitle("Poll details"))

        // Active poll vote update (2 days later, even if Accessibility fell back to group sender "Family") updates existing poll
        val t0 = 1_701_000_000_000L
        val initialCand = ExtractedMessageCandidate(
            groupName = "Family",
            senderName = "Alice",
            messageText = "📊 Test\nSelect one\n• Test (1)\n• Tests (1)",
            timestamp = t0,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true,
            isFromSelf = false
        )
        val insertedPoll = MessageDeduplicator.mergeCandidatesWithExisting(listOf(initialCand), emptyList())
        assertEquals(1, insertedPoll.newlyInserted.size)

        val voteUpdateCand = ExtractedMessageCandidate(
            groupName = "Family",
            senderName = "Family",
            messageText = "📊 Test\nSelect one\n✓ Test (2)\n• Tests (1)",
            timestamp = t0 + 48 * 60 * 60_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = false
        )
        assertFalse(MessageDeduplicator.isDuplicateCandidate(voteUpdateCand, insertedPoll.newlyInserted))
        val updatedPoll = MessageDeduplicator.mergeCandidatesWithExisting(listOf(voteUpdateCand), insertedPoll.newlyInserted)
        assertEquals(0, updatedPoll.newlyInserted.size)
        assertEquals(1, updatedPoll.mergedExisting.size)
        assertEquals("Alice", updatedPoll.mergedExisting.single().senderName)
        assertEquals("Poll: Test\nSelect one\n[x] Test (2)\n- Tests (1)", updatedPoll.mergedExisting.single().messageText)

        // 2) Location UI labels ("Forward to...", "Forward to…", "Google Map", "marker") filtered & location pins deduped by (sender, timestamp)
        val filteredLocHints = WhatsAppAccessibilityService.collectPostTraverseLocationHints(
            candidates = listOf(
                WhatsAppAccessibilityService.RawLocationCandidate(raw = "Google Map", resId = "", includeDescriptionFallback = true),
                WhatsAppAccessibilityService.RawLocationCandidate(raw = "marker", resId = "", includeDescriptionFallback = true),
                WhatsAppAccessibilityService.RawLocationCandidate(raw = "Forward to…", resId = "", includeDescriptionFallback = true),
                WhatsAppAccessibilityService.RawLocationCandidate(raw = "Forward to...", resId = "", includeDescriptionFallback = true),
                WhatsAppAccessibilityService.RawLocationCandidate(raw = "Azrieli Center", resId = "")
            ),
            isLocationBubble = true
        )
        assertEquals(listOf("Azrieli Center"), filteredLocHints)

        val locMin = 1_701_000_000_000L
        val locPinCand = ExtractedMessageCandidate(
            groupName = "Family",
            senderName = "Mom",
            messageText = "📍 Location",
            timestamp = locMin,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true
        )
        val locAddressCand = ExtractedMessageCandidate(
            groupName = "Family",
            senderName = "Mom",
            messageText = "📍 Azrieli Center, Tel Aviv",
            timestamp = locMin + 25_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false
        )
        val locMerge = MessageDeduplicator.mergeCandidatesWithExisting(listOf(locPinCand, locAddressCand), emptyList())
        assertEquals(1, locMerge.newlyInserted.size)
        assertEquals("📍 Azrieli Center, Tel Aviv", locMerge.newlyInserted.single().messageText)

        // 3) Empty / BiDi-only / UI-noise candidates never create blank cards
        val junkMerge = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(
                ExtractedMessageCandidate(
                    groupName = "Family",
                    senderName = "Mom",
                    messageText = "\u200E\u200F  ",
                    timestamp = locMin + 60_000L,
                    sourcePackage = "com.whatsapp",
                    hasExactMessageTimestamp = true
                ),
                ExtractedMessageCandidate(
                    groupName = "Family",
                    senderName = "Mom",
                    messageText = "Forward to…",
                    timestamp = locMin + 70_000L,
                    sourcePackage = "com.whatsapp",
                    hasExactMessageTimestamp = true
                ),
                ExtractedMessageCandidate(
                    groupName = "Family",
                    senderName = "Mom",
                    messageText = "Google Map",
                    timestamp = locMin + 80_000L,
                    sourcePackage = "com.whatsapp",
                    hasExactMessageTimestamp = true
                )
            ),
            existingMessages = emptyList()
        )
        assertTrue(junkMerge.newlyInserted.isEmpty())

        // 4) Generic media placeholders ("Sent a photo", "Photo", "Sent a video") without media are detected and upgraded within ±15m
        assertTrue(NotificationParser.isGenericMediaPlaceholderOnly("Sent a photo"))
        assertTrue(NotificationParser.isGenericMediaPlaceholderOnly("Photo"))
        assertTrue(NotificationParser.isGenericMediaPlaceholderOnly("📷 Photo"))
        assertTrue(NotificationParser.isGenericMediaPlaceholderOnly("Sent a video"))
        assertTrue(NotificationParser.isGenericMediaPlaceholderOnly("[Image]"))
        assertFalse(NotificationParser.isGenericMediaPlaceholderOnly("13:30"))
        assertFalse(NotificationParser.isGenericMediaPlaceholderOnly("📷 Look at my new camera!"))
        assertFalse(NotificationParser.isGenericMediaPlaceholderOnly("report.docx (1 page)"))

        val unattachedPhotoNotif = CapturedMessage(
            id = "ph-notif",
            groupName = "Family",
            senderName = "Mom",
            messageText = "Sent a photo",
            timestamp = locMin,
            sourcePackage = "com.whatsapp"
        )
        val attachedPhotoAccess10MinLater = CapturedMessage(
            id = "ph-access",
            groupName = "Family",
            senderName = "Mom",
            messageText = "📷 Photo",
            timestamp = locMin + 10 * 60_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    relativePath = "Images/IMG-20261118-WA0001.jpg",
                    mimeType = "image/jpeg",
                    fileName = "IMG-20261118-WA0001.jpg"
                )
            )
        )
        val mergedMediaUpgrade = MessageDeduplicator.deduplicateStoredMessages(
            listOf(unattachedPhotoNotif, attachedPhotoAccess10MinLater)
        )
        assertEquals(1, mergedMediaUpgrade.size)
        assertEquals(1, mergedMediaUpgrade.single().attachments.size)
        assertEquals("IMG-20261118-WA0001.jpg", mergedMediaUpgrade.single().attachments.single().fileName)

        // 5) Media-icon + phone-number ghosts ("📷 +972 50-000-0003") and leaked phone prefixes
        assertTrue(NotificationParser.isStandalonePhoneNumberGhost("📷 +972 50-000-0003"))
        assertTrue(NotificationParser.isStandalonePhoneNumberGhost("🎥 \u202A+972 50-000-0003\u202C"))
        assertTrue(
            HtmlGenerator.shouldExcludeMessage(
                CapturedMessage(
                    id = "cam-phone-ghost",
                    groupName = "Family",
                    senderName = "רועי",
                    messageText = "📷 +972 50-000-0003",
                    timestamp = locMin,
                    sourcePackage = "com.whatsapp"
                )
            )
        )
        assertEquals(
            "📷 חומר למבחן",
            NotificationParser.stripLeadingRawPhoneNumberLine("📷 +972 50-000-0003\nחומר למבחן")
        )
        assertEquals(
            "שלום כולם",
            NotificationParser.stripLeadingRawPhoneNumberLine("שלום כולם\n+972 50-000-0003")
        )

        // 6) Extensionless document title + metadata line ("2 pages • 145 KB • PDF") extraction and upgrade
        assertEquals(
            "לוח מבחנים.pdf",
            MediaSyncHelper.extractDocumentFilenameHint("לוח מבחנים\n2 pages • 145 KB • PDF")
        )
        assertEquals(
            "Homework_1.docx",
            MediaSyncHelper.extractDocumentFilenameHint("📄 Homework_1\n1 page • 38 KB • DOCX")
        )
        assertTrue(WhatsAppAccessibilityService.looksLikeDocumentOrFilename("2 pages • 145 KB • PDF"))
        assertTrue(WhatsAppAccessibilityService.looksLikeDocumentOrFilename("3 עמודים • 220 KB • PDF"))

        val unattachedDocNotif = CapturedMessage(
            id = "doc-notif",
            groupName = "Family",
            senderName = "Mom",
            messageText = "📄 לוח מבחנים.pdf (2 pages)",
            timestamp = locMin,
            sourcePackage = "com.whatsapp"
        )
        val attachedDocAccess = CapturedMessage(
            id = "doc-access",
            groupName = "Family",
            senderName = "Mom",
            messageText = "📄 לוח מבחנים.pdf",
            timestamp = locMin + 20_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.DOCUMENTS,
                    relativePath = "Documents/לוח מבחנים.pdf",
                    mimeType = "application/pdf",
                    fileName = "לוח מבחנים.pdf"
                )
            )
        )
        val mergedDocUpgrade = MessageDeduplicator.deduplicateStoredMessages(
            listOf(unattachedDocNotif, attachedDocAccess)
        )
        assertEquals(1, mergedDocUpgrade.size)
        assertEquals(1, mergedDocUpgrade.single().attachments.size)
        assertEquals("לוח מבחנים.pdf", mergedDocUpgrade.single().attachments.single().fileName)

        // 7) 3-option settings models (DriveSyncMode & MessageDetectionMode)
        assertEquals(
            com.veltz_org.wadrivesync.data.model.DriveSyncMode.SCHEDULED_INTERVAL,
            com.veltz_org.wadrivesync.data.model.DriveSyncMode.fromPref("every_5_minutes")
        )
        assertEquals(
            com.veltz_org.wadrivesync.data.model.DriveSyncMode.SCHEDULED_INTERVAL,
            com.veltz_org.wadrivesync.data.model.DriveSyncMode.fromPref("scheduled_interval")
        )
        assertEquals(60, com.veltz_org.wadrivesync.data.model.DriveSyncMode.normalizeIntervalMinutes(45))
        assertEquals(30, com.veltz_org.wadrivesync.data.model.DriveSyncMode.normalizeIntervalMinutes(30))
        assertEquals(
            com.veltz_org.wadrivesync.data.model.MessageDetectionMode.PERIODIC_INTERVAL,
            com.veltz_org.wadrivesync.data.model.MessageDetectionMode.fromPref("periodic_interval")
        )
        assertEquals(5, com.veltz_org.wadrivesync.data.model.MessageDetectionMode.normalizeIntervalMinutes(99))
        assertEquals(15, com.veltz_org.wadrivesync.data.model.MessageDetectionMode.normalizeIntervalMinutes(15))
    }

    @Test
    fun expandedDocumentsPendingCardMetadataAliasesProgressPollAnd15MinDedupWorkCleanly() {
        // 1) Expanded document/archive/code/media filename hints + compound extensions
        assertEquals("deploy.tar.gz", MediaSyncHelper.extractDocumentFilenameHint("📄 deploy.tar.gz\n2.4 MB"))
        assertEquals("script.py", MediaSyncHelper.extractDocumentFilenameHint("📄 script.py\n14 KB · PY"))
        assertEquals("app.js", MediaSyncHelper.extractDocumentFilenameHint("📄 app.js\n8 KB · JS"))
        assertEquals("voice.m4a", MediaSyncHelper.extractDocumentFilenameHint("📄 voice.m4a\n1.2 MB"))
        assertEquals("track.mp3", MediaSyncHelper.extractDocumentFilenameHint("📄 track.mp3\n3.5 MB"))
        assertEquals("clip.mov", MediaSyncHelper.extractDocumentFilenameHint("📄 clip.mov\n18 MB"))
        assertEquals("movie.mkv", MediaSyncHelper.extractDocumentFilenameHint("📄 movie.mkv\n42 MB"))
        assertEquals("pic.webp", MediaSyncHelper.extractDocumentFilenameHint("📄 pic.webp\n210 KB"))
        assertEquals("photo.heic", MediaSyncHelper.extractDocumentFilenameHint("📄 photo.heic\n1.8 MB"))
        assertEquals("archive.custom", MediaSyncHelper.extractDocumentFilenameHint("📄 archive.custom\n4.2 MB · CUSTOM"))
        assertEquals("application/gzip", MediaSyncHelper.resolveMimeTypeForExtension("tar.gz"))
        assertEquals("text/x-python", MediaSyncHelper.resolveMimeTypeForExtension("py"))

        val pendingMeta = MediaSyncHelper.shouldRenderAsDocumentCardWithoutAttachment(
            "📄 Quarterly Report.pdf\n12 pages · 2.4 MB · PDF"
        )
        assertNotNull(pendingMeta)
        assertEquals("Quarterly Report.pdf", pendingMeta!!.fileName)
        assertEquals("PDF", pendingMeta.typeBadge)
        assertEquals("pdf", MediaSyncHelper.extractDocumentExtension(pendingMeta.fileName))
        assertEquals("application/pdf", MediaSyncHelper.resolveMimeTypeForExtension("pdf"))
        assertEquals("12 pages • 2.4 MB", pendingMeta.sizeOrPages)
        assertEquals(
            "",
            MediaSyncHelper.extractDocumentCaptionText(
                "📄 Quarterly Report.pdf\n12 pages · 2.4 MB · PDF",
                pendingMeta
            )
        )

        // Quoted-preview metadata inside a plain text reply must NOT generate a pending document card
        assertNull(MediaSyncHelper.shouldRenderAsDocumentCardWithoutAttachment("Sounds good, I read it!"))

        // 2) Poll Method (c): ProgressBar + vote count hint & poll content hash
        assertTrue(com.veltz_org.wadrivesync.data.model.PollParser.isUiHintLine("No votes yet"))
        assertTrue(com.veltz_org.wadrivesync.data.model.PollParser.isUiHintLine("אין הצבעות עדיין"))
        assertTrue(WhatsAppAccessibilityService.POLL_VOTE_COUNT_HINT_REGEX.containsMatchIn("2 votes"))
        assertTrue(WhatsAppAccessibilityService.POLL_VOTE_COUNT_HINT_REGEX.containsMatchIn("3 הצבעות"))
        assertNotNull(
            WhatsAppAccessibilityService.resolvePollOptionContainerCheckX(
                containsPollHeaderOrHint = false,
                hasCheckControl = false,
                foundCheckX = null,
                foundIconX = null,
                textLeafCount = 2,
                checkControlCount = 0,
                circleIconCount = 0,
                nestedOptionSubrowCount = 0,
                hasProgressBar = true,
                hasVoteCountHint = true
            )
        )
        val baseTs = 1_710_000_000_000L
        val pollV1 = com.veltz_org.wadrivesync.data.model.PollParser.parse(
            "📊 Lunch?\nSelect one\n• Pizza — 1 vote\n• Sushi — 0 votes"
        )!!
        val pollV2 = com.veltz_org.wadrivesync.data.model.PollParser.parse(
            "📊 Lunch?\nSelect one\n☑ Pizza — 2 votes\n• Sushi — 0 votes"
        )!!
        assertEquals(
            com.veltz_org.wadrivesync.data.model.PollParser.computePollKey("Family", "Mom", baseTs, pollV1.question),
            com.veltz_org.wadrivesync.data.model.PollParser.computePollKey("Family", "Mom", baseTs, pollV2.question)
        )
        assertFalse(
            com.veltz_org.wadrivesync.data.model.PollParser.computePollKey("Family", "Mom", baseTs, pollV1.question) ==
                com.veltz_org.wadrivesync.data.model.PollParser.computePollKey("Family", "Mom", baseTs + 120_000L, pollV2.question)
        )
        assertFalse(
            com.veltz_org.wadrivesync.data.model.PollParser.computePollContentHash(pollV1) ==
                com.veltz_org.wadrivesync.data.model.PollParser.computePollContentHash(pollV2)
        )
        assertTrue(com.veltz_org.wadrivesync.data.model.PollParser.isVotedInPollNotification("Dana voted in a poll"))

        // 3) Phone alias resolution & phone-leak stripping on media/captions
        try {
            NotificationParser.registerObservedSenderAlias("+972 50-000-0003", "~Dana")
            assertEquals("~ Dana", NotificationParser.cleanSenderName("+972 50-000-0003"))
            assertEquals(
                "📄 homework.pdf",
                NotificationParser.stripPhoneLeaksFromMediaText("📄 +972 50-000-0003\nhomework.pdf")
            )
            assertEquals(
                "📷 Vacation sunset",
                NotificationParser.stripPhoneLeaksFromMediaText("📷 Vacation sunset +972 50-000-0003")
            )
        } finally {
            NotificationParser.clearObservedSenderAliases()
        }

        // 4) +-15 minute dedup window across NotificationListener and AccessibilityService
        val notifDoc = CapturedMessage(
            id = "notif-15m",
            groupName = "Family",
            senderName = "Mom",
            messageText = "Hello world",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp"
        )
        val access10MinLater = CapturedMessage(
            id = "access-10m",
            groupName = "Family",
            senderName = "Mom",
            messageText = "Hello world",
            timestamp = baseTs + 10 * 60_000L,
            sourcePackage = "com.whatsapp"
        )
        val access18MinLater = CapturedMessage(
            id = "access-18m",
            groupName = "Family",
            senderName = "Mom",
            messageText = "Hello world",
            timestamp = baseTs + 18 * 60_000L,
            sourcePackage = "com.whatsapp"
        )
        assertEquals(1, MessageDeduplicator.deduplicateStoredMessages(listOf(notifDoc, access10MinLater)).size)
        assertEquals(2, MessageDeduplicator.deduplicateStoredMessages(listOf(notifDoc, access18MinLater)).size)

        // 5) Consecutive identical messages with distinct occurrenceIndex are both kept; 15-min cross-source with same ordinal still merges
        val hiFirst = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "You",
            messageText = "Hi",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true,
            isFromSelf = true,
            occurrenceIndex = 1
        )
        val hiSecond = hiFirst.copy(timestamp = baseTs + 5_000L, occurrenceIndex = 2)
        val mergedIdentical = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(hiFirst, hiSecond),
            existingMessages = emptyList()
        )
        assertEquals(2, mergedIdentical.newlyInserted.size)

        val repeatFromAccess = hiFirst.copy(
            timestamp = baseTs + 20_000L,
            hasExactMessageTimestamp = false,
            occurrenceIndex = 1
        )
        val crossSourceSameOrdinal = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(repeatFromAccess),
            existingMessages = mergedIdentical.newlyInserted
        )
        assertEquals(0, crossSourceSameOrdinal.newlyInserted.size)

        // 6) Incoming vs outgoing poll self detection & textless MapView coordinate extraction
        assertTrue(
            WhatsAppAccessibilityService.shouldMarkBubbleAsSelf(
                leftSpace = 220,
                rightSpace = 40,
                screenWidth = 1080,
                hasDeliveryStatus = true,
                explicitYouSender = false,
                hasIncomingSenderHeader = false,
                isPollBubble = true
            )
        )
        assertFalse(
            WhatsAppAccessibilityService.shouldMarkBubbleAsSelf(
                leftSpace = 220,
                rightSpace = 40,
                screenWidth = 1080,
                hasDeliveryStatus = false,
                explicitYouSender = false,
                hasIncomingSenderHeader = false,
                isPollBubble = true
            )
        )
        assertFalse(
            WhatsAppAccessibilityService.shouldMarkBubbleAsSelf(
                leftSpace = 40,
                rightSpace = 220,
                screenWidth = 1080,
                hasDeliveryStatus = false,
                explicitYouSender = false,
                hasIncomingSenderHeader = true,
                isPollBubble = true
            )
        )
        val mapDescHints = WhatsAppAccessibilityService.collectPostTraverseLocationHints(
            candidates = listOf(
                WhatsAppAccessibilityService.RawLocationCandidate(
                    raw = "32.0853, 34.7818",
                    resId = "com.whatsapp:id/thumb",
                    includeDescriptionFallback = true
                )
            ),
            isLocationBubble = true
        )
        assertEquals(listOf("32.0853, 34.7818"), mapDescHints)
    }

    @Test
    fun blocksBundledSummariesCrossGroupLeaksExtractsCallsAndPinnedBanners() {
        val trackedWithDmAndGroup = listOf("Mom", "Team Chat")

        // 1) Bundled multi-chat FLAG_GROUP_SUMMARY MUST never leak messages into "Mom" even if Mom appears in styleMessages or textLines
        val bundledSummary = basePayload(
            flags = Notification.FLAG_GROUP_SUMMARY,
            isGroupSummary = true,
            title = "2 new messages from 2 chats",
            text = "2 new messages from 2 chats",
            styleMessages = listOf(
                ParsedStyleMessage("Mom", "Pick up milk", 1_000L),
                ParsedStyleMessage("~ Alex @ Friends Group", "Are you joining?", 2_000L)
            ),
            textLines = listOf(
                "Friends Group @ ~ Alex: Are you joining?",
                "Mom: Pick up milk",
                "Friends Group: Mom: lol"
            )
        )
        assertTrue(NotificationParser.isSummaryOrNoise(bundledSummary))
        assertTrue(NotificationParser.extractMessages(bundledSummary, trackedWithDmAndGroup).isEmpty())

        // 2) Generic "WhatsApp" group summary MUST NOT match cleanedMsgSender "Mom"
        val whatsAppRootBundle = basePayload(
            flags = Notification.FLAG_GROUP_SUMMARY,
            isGroupSummary = true,
            title = "WhatsApp",
            styleMessages = listOf(ParsedStyleMessage("Mom", "Don't forget", 3_000L))
        )
        assertTrue(NotificationParser.extractMessages(whatsAppRootBundle, trackedWithDmAndGroup).isEmpty())

        // 3) Group standard extras ("Mom: Friends Group" with "Alice: hello") must NOT leak into tracked 1-on-1 "Mom"
        val untrackedColonGroup = basePayload(
            isGroupConversation = true,
            title = "Mom: Friends Group",
            text = "Alice: Heading over now",
            styleMessages = emptyList()
        )
        assertTrue(NotificationParser.extractMessages(untrackedColonGroup, trackedWithDmAndGroup).isEmpty())

        // 4) Toolbar picker must choose top untracked header purely by geometry, NOT preferring a lower "Mom" mention
        val pickedTopUntracked = WhatsAppAccessibilityService.pickBestToolbarTitleCandidate(
            candidates = listOf(
                WhatsAppAccessibilityService.ToolbarTitleCandidate("Friends Forever", top = 80, bottom = 140, left = 180, right = 680),
                WhatsAppAccessibilityService.ToolbarTitleCandidate("Mom", top = 115, bottom = 160, left = 180, right = 420)
            ),
            trackedGroups = listOf("Mom"),
            preferredTopBandMaxBottom = 240
        )
        assertEquals("Friends Forever", pickedTopUntracked?.text)

        // 5) Call cards parsing (English + Hebrew, missed & duration, zero emojis) and rejection of ongoing call banners / normal chat text
        val videoCall = CallParser.parse("Video call\n2 min\n9:25 AM")
        assertNotNull(videoCall)
        assertEquals(CallType.VIDEO, videoCall!!.type)
        assertEquals("Video call · 2 min", videoCall.formatCanonicalText())

        val missedVoiceHe = CallParser.parse("שיחה קולית שלא נענתה\nהקש כדי לחזור לשיחה?")
        assertNotNull(missedVoiceHe)
        assertEquals(CallType.MISSED_VOICE, missedVoiceHe!!.type)
        assertEquals("Missed voice call", missedVoiceHe.formatCanonicalText())

        val voiceNoAnswer = CallParser.parse("Voice call\nNo answer\nTap to call back")
        assertNotNull(voiceNoAnswer)
        assertEquals("Voice call · No answer", voiceNoAnswer!!.formatCanonicalText())

        assertNull(CallParser.parse("In call · Tap to return"))
        assertNull(CallParser.parse("שיחה פעילה • הקש כדי לחזור לשיחה"))
        assertNull(CallParser.parse("Let's have a voice call later tonight"))
        assertTrue(CallParser.isActiveOngoingCallBanner("In call · Tap to return"))

        // Missed call system notification is strictly ignored (never logged as message or recent chat)
        val missedCallNotif = basePayload(
            category = Notification.CATEGORY_MISSED_CALL,
            title = "Mom",
            text = "Missed voice call"
        )
        assertTrue(NotificationParser.extractMessages(missedCallNotif, trackedWithDmAndGroup).isEmpty())
        assertNull(NotificationParser.extractObservedChatTitle(missedCallNotif))

        // 6) Pinned banner extraction ignores chrome & location pins and keeps sender + snippet
        val pinnedInfo = WhatsAppAccessibilityService.extractPinnedBannerInfo(
            candidates = listOf(
                WhatsAppAccessibilityService.PinnedBannerTextCandidate("Pinned message", top = 210, bottom = 240, resId = "com.whatsapp:id/pinned_title", hasPinSignal = true),
                WhatsAppAccessibilityService.PinnedBannerTextCandidate("1 of 2", top = 210, bottom = 240, left = 800, hasPinSignal = false),
                WhatsAppAccessibilityService.PinnedBannerTextCandidate("~ Dana: Bring water tomorrow!", top = 245, bottom = 290, resId = "com.whatsapp:id/pinned_message_text", hasPinSignal = true)
            ),
            toolbarBottom = 180,
            maxBannerBottom = 400
        )
        assertEquals(
            PinnedMessageInfo(
                messageText = "Bring water tomorrow!",
                senderName = "~ Dana",
                updatedAtMs = pinnedInfo?.updatedAtMs ?: 0L
            ),
            pinnedInfo
        )
        assertNull(
            WhatsAppAccessibilityService.extractPinnedBannerInfo(
                candidates = listOf(
                    WhatsAppAccessibilityService.PinnedBannerTextCandidate("Pinned location", top = 220, bottom = 270, resId = "com.whatsapp:id/pinned_location")
                ),
                toolbarBottom = 180,
                maxBannerBottom = 400
            )
        )
    }

    @Test
    fun blocksSentMediaLeakAcrossUntrackedChatsExitsAndPlainTextMessagesAndPreservesSameMinuteOrder() {
        val tracked = listOf("Mom", "Volleyball")
        val tBase = 1_700_400_000_000L // exact minute boundary

        // 1) User texted Mom at 16:15, exited Mom (chat-exit boundary), then sent photo in untracked "Alex" at 16:28:
        //    Even with earlier outgoing plain text in Mom, Sent/ photo MUST NOT leak into Mom.
        val momPlainText = CapturedMessage(
            id = "mom-yes",
            groupName = "Mom",
            senderName = "You",
            messageText = "Yes",
            timestamp = tBase + 60_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true
        )
        assertNull(
            MediaSyncHelper.matchOutgoingMediaTargetGroup(
                fileCategory = MediaCategory.IMAGES,
                fileLastModifiedMs = tBase + 14 * 60_000L,
                isSentFolder = true,
                trackedGroups = tracked,
                messagesByGroup = mapOf("Mom" to listOf(momPlainText)),
                activeChatHistory = listOf(
                    MediaSyncHelper.ActiveChatRecord("Mom", "com.whatsapp", tBase + 55_000L, fromSelfReplyOrAccessibility = true, isTracked = true),
                    MediaSyncHelper.ActiveChatRecord("", "com.whatsapp", tBase + 75_000L, fromSelfReplyOrAccessibility = true, isTracked = false)
                ),
                lastSeenWhatsAppTitle = null
            )
        )

        // Even with empty active history and recent plain text in Mom, never guess Sent/ media from text messages
        assertNull(
            MediaSyncHelper.matchOutgoingMediaTargetGroup(
                fileCategory = MediaCategory.IMAGES,
                fileLastModifiedMs = tBase + 5 * 60_000L,
                isSentFolder = true,
                trackedGroups = tracked,
                messagesByGroup = mapOf("Mom" to listOf(momPlainText)),
                activeChatHistory = listOf(
                    MediaSyncHelper.ActiveChatRecord("Alex", "com.whatsapp", tBase + 4 * 60_000L + 50_000L, fromSelfReplyOrAccessibility = true, isTracked = false)
                ),
                lastSeenWhatsAppTitle = "Alex"
            )
        )

        // 2) Never injects local media into Mom purely because Mom was open in Accessibility with only plain text
        assertNull(
            MediaSyncHelper.matchOutgoingMediaTargetGroup(
                fileCategory = MediaCategory.IMAGES,
                fileLastModifiedMs = tBase + 90_000L,
                isSentFolder = true,
                trackedGroups = tracked,
                messagesByGroup = mapOf("Mom" to listOf(momPlainText)),
                activeChatHistory = listOf(
                    MediaSyncHelper.ActiveChatRecord("Mom", "com.whatsapp", tBase + 70_000L, fromSelfReplyOrAccessibility = true, isTracked = true)
                ),
                lastSeenWhatsAppTitle = "Mom"
            )
        )

        // 3) Same-minute visual ordering: Mom's "?" arrives via Notification at 15:37:12.400,
        //    then Accessibility captures "You: Yes" right below it in the same minute 15:37.
        val minuteFloor = 1_700_400_000_000L // xx:xx:00.000
        val momNotificationTs = minuteFloor + 12_400L
        val youReplyTs = WhatsAppAccessibilityService.computeSameMinuteOrderedTimestamp(
            parsedMinuteFloorMs = minuteFloor,
            resolvedOccurrenceInMinute = 1,
            prevVisualTsInMinute = momNotificationTs
        )
        assertTrue(youReplyTs > momNotificationTs)
        assertTrue(youReplyTs < minuteFloor + 60_000L)
        assertEquals(momNotificationTs + 1L, youReplyTs)

        val secondReplyTs = WhatsAppAccessibilityService.computeSameMinuteOrderedTimestamp(
            parsedMinuteFloorMs = minuteFloor,
            resolvedOccurrenceInMinute = 2,
            prevVisualTsInMinute = youReplyTs
        )
        assertEquals(youReplyTs + 1L, secondReplyTs)
    }

    @Test
    fun preventsLocationCameraPrefixAndClearsMapBitmapPictureExtraAndParsesMultilineHints() {
        assertTrue(NotificationParser.isLocationSignalText("📷 📍 Location"))
        assertTrue(NotificationParser.isLocationSignalText("📷 Location"))
        assertFalse(NotificationParser.isLocationSignalText("📷 Photo at the beach location"))
        assertEquals("Location", NotificationParser.stripStrayCameraPrefixFromLocation("📷 📍 Location"))
        assertEquals("Location", NotificationParser.stripStrayCameraPrefixFromLocation("📷 Location"))
        assertEquals("📷 Sunset view", NotificationParser.stripStrayCameraPrefixFromLocation("📷 Sunset view"))

        val notifLocationWithMapBitmap = NotificationParser.extractMessages(
            basePayload(
                packageName = "com.whatsapp",
                postTime = 1_700_500_000_000L,
                title = "Mom",
                text = "📍 Location",
                hasPictureExtra = true
            ).copy(extraLocationHint = "Dizengoff Center\nTel Aviv"),
            trackedGroups = listOf("Mom")
        )
        assertEquals(1, notifLocationWithMapBitmap.size)
        val parsedLoc = notifLocationWithMapBitmap.single()
        assertFalse(parsedLoc.hasPictureExtra)
        assertTrue(parsedLoc.messageText.contains("Dizengoff Center"))

        val multilineHints = WhatsAppAccessibilityService.collectPostTraverseLocationHints(
            candidates = listOf(
                WhatsAppAccessibilityService.RawLocationCandidate(
                    raw = "📍 Location\nAzrieli Center\n132 Menachem Begin Rd, Tel Aviv\nGoogle Map",
                    resId = "com.whatsapp:id/place_info",
                    includeDescriptionFallback = true
                )
            ),
            isLocationBubble = true
        )
        assertEquals(listOf("Azrieli Center\n132 Menachem Begin Rd, Tel Aviv"), multilineHints)

        // Same-minute bare pin + named Nearby Place remain two distinct messages without overwriting or dropping either
        val sameMin = 1_701_200_000_000L
        val firstBareCand = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "You",
            messageText = "📍 Location",
            timestamp = sameMin,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = true,
            occurrenceIndex = 1,
            allowBareLocationUpgrade = false
        )
        val secondNamedCand = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "You",
            messageText = "📍 Samsaxuri · Derech Sheba 84, Ramat Gan, Israel",
            timestamp = sameMin + 1_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = true,
            occurrenceIndex = 2,
            allowBareLocationUpgrade = false
        )
        val mergedDistinct = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(firstBareCand, secondNamedCand),
            existingMessages = emptyList()
        )
        assertEquals(2, mergedDistinct.newlyInserted.size)
        val postDedup = MessageDeduplicator.deduplicateStoredMessages(mergedDistinct.newlyInserted)
        assertEquals(2, postDedup.size)
        assertTrue(postDedup.any { it.messageText == "📍 Location" && it.isFromSelf })
        assertTrue(postDedup.any { it.messageText.contains("Samsaxuri") && it.isFromSelf })

        // Wide outgoing location cards mark You ONLY when confirmed outgoing (delivery status / explicit You / outgoing ID)
        assertFalse(
            WhatsAppAccessibilityService.shouldMarkBubbleAsSelf(
                leftSpace = 100,
                rightSpace = 20,
                screenWidth = 1080,
                hasDeliveryStatus = false,
                explicitYouSender = false,
                hasIncomingSenderHeader = false,
                isLocationBubble = true
            )
        )
        assertTrue(
            WhatsAppAccessibilityService.shouldMarkBubbleAsSelf(
                leftSpace = 100,
                rightSpace = 20,
                screenWidth = 1080,
                hasDeliveryStatus = true,
                explicitYouSender = false,
                hasIncomingSenderHeader = false,
                isLocationBubble = true
            )
        )
    }

    @Test
    fun parsesVideoCallsDistinctFromVoiceCallsAndHandlesHintsAndMissedNotifications() {
        // Explicit English and Hebrew video calls (various separators & counts)
        val vidDuration = CallParser.parse("Video call (2 min)")
        assertEquals(CallType.VIDEO, vidDuration?.type)
        assertEquals("2 min", vidDuration?.detail)

        val missedVidCallback = CallParser.parse("Missed video call, Tap to call back")
        assertEquals(CallType.MISSED_VIDEO, missedVidCallback?.type)
        assertNull(missedVidCallback?.detail)

        val multiMissedVid = CallParser.parse("2 missed video calls")
        assertEquals(CallType.MISSED_VIDEO, multiMissedVid?.type)
        assertEquals("2 calls", multiMissedVid?.detail)
        // Canonical text round-trips cleanly for HtmlGenerator card rendering
        assertEquals(CallType.MISSED_VIDEO, CallParser.parse(multiMissedVid?.formatCanonicalText())?.type)

        val hebrewUnansweredVid = CallParser.parse("שיחת וידאו - ללא מענה")
        assertEquals(CallType.VIDEO, hebrewUnansweredVid?.type)
        assertEquals("No answer", hebrewUnansweredVid?.detail)

        val hebrewMissedVid = CallParser.parse("שיחת וידאו שלא נענתה")
        assertEquals(CallType.MISSED_VIDEO, hebrewMissedVid?.type)
        val hebrewDashMissedVid = CallParser.parse("שיחת וידאו - לא נענתה")
        assertEquals(CallType.MISSED_VIDEO, hebrewDashMissedVid?.type)

        val hebrewVidYod = CallParser.parse("שיחת וידיאו · 1:45")
        assertEquals(CallType.VIDEO, hebrewVidYod?.type)
        assertEquals("1:45", hebrewVidYod?.detail)

        // Generic "Missed call" / "שיחה שלא נענתה" promoted to MISSED_VIDEO when video icon hint exists
        assertEquals(CallType.MISSED_VOICE, CallParser.parse("Missed call")?.type)
        assertEquals(CallType.MISSED_VIDEO, CallParser.parse("Missed call", hasVideoHint = true)?.type)
        assertEquals(CallType.MISSED_VIDEO, CallParser.parse("שיחה שלא נענתה", hasVideoHint = true)?.type)
        assertEquals(CallType.VIDEO, CallParser.parse("Outgoing call", hasVideoHint = true)?.type)

        // Explicit "Voice call" stays VOICE even if unrelated hint flag is passed
        assertEquals(CallType.VOICE, CallParser.parse("Voice call", hasVideoHint = true)?.type)

        // Conversational text & sticky active-call banners remain ignored
        assertNull(CallParser.parse("Let's have a video call tomorrow"))
        assertNull(CallParser.parse("Call"))
        assertNull(CallParser.parse("In call · Tap to return"))

        // Video call canonical text must not misclassify as a Video attachment placeholder
        assertNull(MediaSyncHelper.inferHintCategory("📹 Video call"))
        assertFalse(NotificationParser.isGenericMediaPlaceholderOnly("📹 Video call"))

        // Missed voice/video call system notifications are strictly ignored (never logged as messages or recent chats)
        val swappedMissedVideo = NotificationParser.extractMessages(
            basePayload(
                category = "missed_call",
                title = "Missed video call",
                text = "Mom"
            ),
            trackedGroups = listOf("Mom")
        )
        assertTrue(swappedMissedVideo.isEmpty())

        val extrasPromotedMissed = NotificationParser.extractMessages(
            basePayload(
                category = "missed_call",
                title = "Family",
                text = "Alice: Missed call"
            ).copy(rawExtrasTexts = listOf("Missed video call")),
            trackedGroups = listOf("Family")
        )
        assertTrue(extrasPromotedMissed.isEmpty())
    }

    @Test
    fun parsesContactsViewOnceHebrewGifsAndReactionsToLocationsPollsContacts() {
        // Contacts / vCard notifications and Accessibility helpers (zero app emojis)
        val vcardNotif = NotificationParser.extractMessages(
            basePayload(
                title = "Mom",
                text = "Alice Cohen.vcf",
                styleMessages = listOf(
                    ParsedStyleMessage(
                        senderName = "Mom",
                        text = "Alice Cohen.vcf",
                        timestamp = 1_700_000_005_000L,
                        dataMimeType = "text/x-vcard"
                    )
                )
            ),
            trackedGroups = listOf("Mom")
        )
        assertEquals(1, vcardNotif.size)
        assertEquals("Contact · Alice Cohen", vcardNotif.single().messageText)
        assertFalse(NotificationParser.isGenericMediaPlaceholderOnly(vcardNotif.single().messageText))

        // Normal sentence mentioning "Contact:" without vCard/explicit card header stays untouched
        assertNull(NotificationParser.formatContactCardText("Contact: support@example.com for details"))

        // View Once normalization (English & Hebrew, zero app emojis) and normal-sentence safety
        assertEquals("View once photo", NotificationParser.normalizeViewOnceLabel("תמונה לצפייה חד-פעמית"))
        assertEquals("View once video", NotificationParser.normalizeViewOnceLabel("View once video"))
        assertEquals(
            "View once voice message (Opened)",
            NotificationParser.normalizeViewOnceLabel("View once voice message · Opened")
        )
        assertFalse(NotificationParser.isViewOnceText("Can you send it as a view once photo?"))
        assertFalse(NotificationParser.isGenericMediaPlaceholderOnly("View once photo"))

        // Hebrew GIF placeholder recognition
        assertTrue(NotificationParser.isGenericMediaPlaceholderOnly("גיף"))
        assertTrue(NotificationParser.isGenericMediaPlaceholderOnly("נשלח גיף"))
        assertEquals(MediaCategory.VIDEOS, MediaSyncHelper.inferHintCategory("🎥 GIF"))

        // Reactions to poll, location, contact, and generic message
        val t0 = 1_700_000_010_000L
        val pollMsg = CapturedMessage(
            id = "p1",
            groupName = "Team",
            senderName = "Dan",
            messageText = "📊 Lunch?\n☐ Pizza · 0 votes\n☐ Sushi · 0 votes",
            timestamp = t0,
            sourcePackage = "com.whatsapp"
        )
        val locMsg = CapturedMessage(
            id = "l1",
            groupName = "Team",
            senderName = "Dan",
            messageText = "📍 Azrieli Center, Tel Aviv",
            timestamp = t0 + 10_000L,
            sourcePackage = "com.whatsapp"
        )
        val contactMsg = CapturedMessage(
            id = "c1",
            groupName = "Team",
            senderName = "Dan",
            messageText = "👤 Contact · Alice Cohen",
            timestamp = t0 + 20_000L,
            sourcePackage = "com.whatsapp"
        )

        val pollReact = NotificationParser.extractMessages(
            basePayload(
                conversationTitle = "Team",
                title = "Team: Sara",
                text = "reacted 👍 to your poll"
            ).copy(postTime = t0 + 5_000L),
            trackedGroups = listOf("Team")
        ).single()
        val locReact = NotificationParser.extractMessages(
            basePayload(
                conversationTitle = "Team",
                title = "Team: Sara",
                text = "הגיבה ב-❤️ למיקום"
            ).copy(postTime = t0 + 15_000L),
            trackedGroups = listOf("Team")
        ).single()
        val contactReact = NotificationParser.extractMessages(
            basePayload(
                conversationTitle = "Team",
                title = "Team: Sara",
                text = "reacted 🔥 to your contact card"
            ).copy(postTime = t0 + 25_000L),
            trackedGroups = listOf("Team")
        ).single()

        val merged = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(pollReact, locReact, contactReact),
            existingMessages = listOf(pollMsg, locMsg, contactMsg)
        )
        val byId = merged.mergedExisting.associateBy { it.id }
        assertEquals("👍", byId["p1"]?.reactions)
        assertEquals("❤️", byId["l1"]?.reactions)
        assertEquals("🔥", byId["c1"]?.reactions)
    }

    @Test
    fun mergesSameMinuteNotificationAndAccessibilityLocationsWhileKeepingFullerAddressAndDomainClean() {
        val ts = 1_701_300_000_000L
        // Notification captures full address (with or without pin prefix + attribution domain),
        // then Accessibility card captures shorter place name in same minute -> must merge into ONE message.
        val notifFullNoPin = ExtractedMessageCandidate(
            groupName = "Dad",
            senderName = "Dad",
            messageText = "קפה לדוגמה Main Street 15, Example City wolt.com",
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true,
            isFromSelf = false
        )
        val accessShortPin = ExtractedMessageCandidate(
            groupName = "Dad",
            senderName = "Dad",
            messageText = "📍 קפה לדוגמה",
            timestamp = ts + 5_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = false
        )
        val step1 = MessageDeduplicator.mergeCandidatesWithExisting(listOf(notifFullNoPin), emptyList())
        val step2 = MessageDeduplicator.mergeCandidatesWithExisting(listOf(accessShortPin), step1.mergedExisting + step1.newlyInserted)
        assertEquals(0, step2.newlyInserted.size)
        assertEquals(1, step2.mergedExisting.size)
        val mergedBody = step2.mergedExisting.single().messageText
        assertTrue(mergedBody.startsWith("📍"))
        assertTrue(mergedBody.contains("קפה לדוגמה"))
        assertTrue(mergedBody.contains("Main Street 15"))
        assertFalse(mergedBody.contains("wolt.com"))

        // Reverse order: Accessibility short pin saved first, then notification/sync with fuller address + domain
        val rStep1 = MessageDeduplicator.mergeCandidatesWithExisting(listOf(accessShortPin), emptyList())
        val rStep2 = MessageDeduplicator.mergeCandidatesWithExisting(
            listOf(notifFullNoPin.copy(messageText = "📍 קפה לדוגמה · Main Street 15, Example City · maps.apple.com")),
            rStep1.newlyInserted
        )
        assertEquals(0, rStep2.newlyInserted.size)
        assertEquals(1, rStep2.mergedExisting.size)
        assertTrue(rStep2.mergedExisting.single().messageText.contains("Main Street 15"))
        assertFalse(rStep2.mergedExisting.single().messageText.contains("maps.apple.com"))

        // Legacy stored duplicate pair in same minute deduplicates cleanly into one fuller location
        val dupMsg1 = CapturedMessage(
            id = "d1",
            groupName = "Dad",
            senderName = "Dad",
            messageText = "📍 קפה לדוגמה Main Street 15",
            timestamp = ts,
            sourcePackage = "com.whatsapp"
        )
        val dupMsg2 = CapturedMessage(
            id = "d2",
            groupName = "Dad",
            senderName = "Dad",
            messageText = "📍 קפה לדוגמה",
            timestamp = ts + 3_000L,
            sourcePackage = "com.whatsapp"
        )
        val deduped = MessageDeduplicator.deduplicateStoredMessages(listOf(dupMsg1, dupMsg2))
        assertEquals(1, deduped.size)
        assertTrue(deduped.single().messageText.contains("Main Street 15"))

        // Genuinely different places in the same minute remain TWO separate messages
        val diffPlace = ExtractedMessageCandidate(
            groupName = "Dad",
            senderName = "Dad",
            messageText = "📍 Central Station, Example City",
            timestamp = ts + 8_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = false
        )
        val twoDistinct = MessageDeduplicator.mergeCandidatesWithExisting(listOf(diffPlace), deduped)
        assertEquals(1, twoDistinct.newlyInserted.size)

        // Legacy stored duplicate with stray camera emoji & ellipsis merges cleanly and drops stray camera prefix
        val legacyCamTruncated = CapturedMessage(
            id = "d3",
            groupName = "Dad",
            senderName = "Dad",
            messageText = "📷 קפה לדוגמה…",
            timestamp = ts + 240_000L,
            sourcePackage = "com.whatsapp"
        )
        val legacyFullPin = CapturedMessage(
            id = "d4",
            groupName = "Dad",
            senderName = "Dad",
            messageText = "📍 קפה לדוגמה · Main Street 15 · wolt.com",
            timestamp = ts + 244_000L,
            sourcePackage = "com.whatsapp"
        )
        val mergedLegacyCam = MessageDeduplicator.deduplicateStoredMessages(listOf(legacyCamTruncated, legacyFullPin))
        assertEquals(1, mergedLegacyCam.size)
        val cleanedMergedText = mergedLegacyCam.single().messageText
        assertTrue(cleanedMergedText.startsWith("📍"))
        assertFalse(cleanedMergedText.contains("📷"))
        assertTrue(cleanedMergedText.contains("Main Street 15"))
        assertFalse(cleanedMergedText.contains("wolt.com"))
    }

    @Test
    fun liveUrlMessageNeverFalselyDeletedAndRecoversWhenSeenLiveAgain() {
        val ts = 1_700_800_000_000L
        val urlText = "https://notebooklm.link.google/Limix7eZ7mzR"
        val momLiveUrl = CapturedMessage(
            id = "mom-url-1825",
            groupName = "Mom",
            senderName = "Mom",
            messageText = urlText,
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            isFromSelf = false
        )

        // 1) Accessibility deleted placeholder in a different minute never falls back onto 18:25 live URL
        val accessDeleteOtherMin = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "Mom",
            messageText = "This message was deleted",
            timestamp = ts + 20 * 60_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = false,
            isDeleted = true,
            allowDeletedTimestampFallback = false
        )
        val afterOtherMin = MessageDeduplicator.mergeCandidatesWithExisting(listOf(accessDeleteOtherMin), listOf(momLiveUrl))
        assertFalse(afterOtherMin.mergedExisting.single().isDeleted)

        // 2) Notification deleted placeholder >5 minutes later also never corrupts older live message
        val notifLateDelete = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "Mom",
            messageText = "This message was deleted",
            timestamp = ts + 45 * 60_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true,
            isFromSelf = false,
            isDeleted = true
        )
        val afterLateDelete = MessageDeduplicator.mergeCandidatesWithExisting(listOf(notifLateDelete), listOf(momLiveUrl))
        assertFalse(afterLateDelete.mergedExisting.single().isDeleted)

        // 3) Accessibility deleted placeholder in SAME minute does not delete live URL proven visible on screen
        val slotBodyKey = MessageDeduplicator.normalizeBodyKeyForSlot(urlText)
        val sameMinProtectedDelete = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "Mom",
            messageText = "This message was deleted",
            timestamp = ts + 1_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = false,
            isDeleted = true,
            allowDeletedTimestampFallback = false,
            excludedLiveTextsInSameMinute = setOf(slotBodyKey)
        )
        val afterProtectedSameMin = MessageDeduplicator.mergeCandidatesWithExisting(listOf(sameMinProtectedDelete), listOf(momLiveUrl))
        assertFalse(afterProtectedSameMin.mergedExisting.single().isDeleted)

        // 4) Previously falsely-deleted message (even 2 days old) recovers when seen live in WhatsApp
        val zone = java.time.ZoneOffset.UTC
        val zdt = java.time.Instant.ofEpochMilli(ts).atZone(zone)
        val falselyDeletedStored = momLiveUrl.copy(
            isDeleted = true,
            deletedAt = ts + 3_600_000L
        )
        val twoDaysLater = ts + 2L * 24 * 60 * 60_000L
        val recoveredTs = MessageDeduplicator.resolveFalselyDeletedRecoveryTimestamp(
            existingMessages = listOf(falselyDeletedStored),
            groupName = "Mom",
            senderName = "Mom",
            messageText = urlText,
            clockHour = zdt.hour,
            clockMinute = zdt.minute,
            isFromSelf = false,
            hasMediaCue = false,
            nowMs = twoDaysLater,
            zoneId = zone
        )
        assertEquals(ts, recoveredTs)
        val liveRecoveryCandidate = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "Mom",
            messageText = urlText,
            timestamp = recoveredTs!!,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = false,
            isDeleted = false
        )
        assertFalse(MessageDeduplicator.isDuplicateCandidate(liveRecoveryCandidate, listOf(falselyDeletedStored), zone))
        val recovered = MessageDeduplicator.mergeCandidatesWithExisting(listOf(liveRecoveryCandidate), listOf(falselyDeletedStored), zone)
        assertEquals(0, recovered.newlyInserted.size)
        assertEquals(1, recovered.mergedExisting.size)
        assertFalse(recovered.mergedExisting.single().isDeleted)
        assertNull(recovered.mergedExisting.single().deletedAt)
    }

    @Test
    fun filtersSystemNotificationsFromDetectedChatsAndDistinguishesContactAndEventCardsFromPlainText() {
        val systemTitles = listOf(
            "Backup in progress",
            "Backing up messages",
            "Couldn't complete backup",
            "Couldn’t complete Google Drive backup",
            "Couldn't complete chat backup",
            "Finishing backup",
            "Preparing backup",
            "Waiting for Wi-Fi",
            "Restoring media",
            "Checking for new messages",
            "גיבוי מתבצע",
            "לא ניתן להשלים את הגיבוי"
        )
        for (sysTitle in systemTitles) {
            assertTrue("Expected system title: $sysTitle", NotificationParser.isSystemNotificationTitle(sysTitle))
            assertTrue("Expected invalid chat title: $sysTitle", NotificationParser.isInvalidChatTitle(sysTitle))
            val payload = basePayload(
                title = sysTitle,
                text = "Tap for more info",
                conversationTitle = sysTitle
            )
            assertNull(NotificationParser.extractObservedChatTitle(payload))
        }

        // Plain phone numbers typed in regular text messages are NOT Contact cards
        assertFalse(NotificationParser.isContactCardText("Call me at +972 50-123-4567 tomorrow"))
        assertFalse(NotificationParser.isContactCardText("My number is 052-9876543, text me"))
        assertFalse(NotificationParser.isContactCardText("Reach out to contact support at 03-5551234"))

        // Actual shared WhatsApp contact cards (single or multiple contacts / vCard) ARE Contact cards
        assertTrue(NotificationParser.isContactCardText("👤 Contact · Alice Cohen"))
        assertTrue(NotificationParser.isContactCardText("👤 Alice Cohen and 2 other contacts"))
        assertTrue(NotificationParser.isContactCardText("👤 3 contacts"))
        assertTrue(NotificationParser.isContactCardText("📇 Contact: Dana Levi"))
        assertTrue(NotificationParser.isContactCardText("איש קשר: דניאל כהן"))
        assertEquals(
            "Contact · Alice Cohen and 2 other contacts",
            NotificationParser.formatContactCardText("👤 Alice Cohen and 2 other contacts\nMessage\nView all")
        )

        // WhatsApp Event cards vs plain text mentioning "event" or dates
        val parsedEvent = com.veltz_org.wadrivesync.data.model.EventParser.parse(
            "📅 Team Sprint Review\nTomorrow, 18:00\nZoom / Room 302\nBring Q4 slides"
        )
        assertNotNull(parsedEvent)
        assertEquals("Team Sprint Review", parsedEvent?.title)
        assertEquals("Tomorrow, 18:00", parsedEvent?.dateTime)
        assertEquals("Zoom / Room 302", parsedEvent?.locationOrLink)
        assertEquals("Bring Q4 slides", parsedEvent?.description)

        val unprefixedEventFromBubble = com.veltz_org.wadrivesync.data.model.EventParser.parse(
            "Parent-Teacher Meeting\nMon, 24 Nov at 19:30\nMain Hall\nEdit event",
            forceAsEvent = true
        )
        assertNotNull(unprefixedEventFromBubble)
        assertEquals("Parent-Teacher Meeting", unprefixedEventFromBubble?.title)
        assertEquals("Mon, 24 Nov at 19:30", unprefixedEventFromBubble?.dateTime)
        assertEquals("Main Hall", unprefixedEventFromBubble?.locationOrLink)

        // Conversational sentences mentioning "event" or times must NOT be parsed as Event cards
        assertNull(com.veltz_org.wadrivesync.data.model.EventParser.parse("That was a great event yesterday at 19:00!"))
        assertNull(com.veltz_org.wadrivesync.data.model.EventParser.parse("Are you coming tomorrow at 18:00?"))

        // Event location resource ID must never be misclassified as a GPS/map Location bubble
        assertFalse(WhatsAppAccessibilityService.isLocationResourceId("com.whatsapp:id/event_location"))
        assertFalse(WhatsAppAccessibilityService.isLocationResourceId("com.whatsapp:id/chat_event_location_text"))
        assertTrue(WhatsAppAccessibilityService.isLocationResourceId("com.whatsapp:id/conversation_row_location_map"))

        // Wide Contact & Event cards require strict outgoing confirmation (never geometry alone)
        assertFalse(
            WhatsAppAccessibilityService.shouldMarkBubbleAsSelf(
                leftSpace = 180,
                rightSpace = 36,
                screenWidth = 1080,
                hasDeliveryStatus = false,
                explicitYouSender = false,
                hasIncomingSenderHeader = false,
                isContactBubble = true
            )
        )
        assertTrue(
            WhatsAppAccessibilityService.shouldMarkBubbleAsSelf(
                leftSpace = 180,
                rightSpace = 36,
                screenWidth = 1080,
                hasDeliveryStatus = true,
                explicitYouSender = false,
                hasIncomingSenderHeader = false,
                isContactBubble = true
            )
        )
        assertTrue(
            WhatsAppAccessibilityService.shouldMarkBubbleAsSelf(
                leftSpace = 180,
                rightSpace = 36,
                screenWidth = 1080,
                hasDeliveryStatus = true,
                explicitYouSender = false,
                hasIncomingSenderHeader = false,
                isEventBubble = true
            )
        )

        // MessageDeduplicator merges short Event notification with fuller Accessibility Event card
        val zone = java.time.ZoneId.of("UTC")
        val ts = 1_763_660_000_000L
        val shortEventStored = CapturedMessage(
            id = "evt-1",
            groupName = "Project Team",
            senderName = "Dana",
            messageText = "📅 Team Meeting",
            timestamp = ts,
            sourcePackage = "com.whatsapp"
        )
        val fullEventCandidate = ExtractedMessageCandidate(
            groupName = "Project Team",
            senderName = "Dana",
            messageText = "📅 Team Meeting\nTomorrow, 18:00\nZoom Room 4",
            timestamp = ts + 5_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true
        )
        val eventMerge = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(fullEventCandidate),
            existingMessages = listOf(shortEventStored),
            zoneId = zone
        )
        assertEquals(0, eventMerge.newlyInserted.size)
        assertEquals(1, eventMerge.mergedExisting.size)
        assertTrue(eventMerge.mergedExisting.single().messageText.contains("Tomorrow, 18:00"))
        assertTrue(eventMerge.mergedExisting.single().messageText.contains("Zoom Room 4"))

        // MessageDeduplicator merges generic/short Contact notification with detailed Contact card
        val shortContactStored = CapturedMessage(
            id = "cnt-1",
            groupName = "Family",
            senderName = "Mom",
            messageText = "👤 Contact",
            timestamp = ts,
            sourcePackage = "com.whatsapp"
        )
        val fullContactCandidate = ExtractedMessageCandidate(
            groupName = "Family",
            senderName = "Mom",
            messageText = "👤 Contact · Alice Cohen",
            timestamp = ts + 3_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true
        )
        val contactMerge = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(fullContactCandidate),
            existingMessages = listOf(shortContactStored),
            zoneId = zone
        )
        assertEquals(0, contactMerge.newlyInserted.size)
        assertEquals(1, contactMerge.mergedExisting.size)
        assertEquals("Contact · Alice Cohen", contactMerge.mergedExisting.single().messageText)

        // Duration-suffixed voice placeholder ("🎤 Voicemail (0:23)") merges with bare "🎤 Voicemail"
        val bareVoiceStored = CapturedMessage(
            id = "vc-1",
            groupName = "Family",
            senderName = "Mom",
            messageText = "🎤 Voicemail",
            timestamp = ts,
            sourcePackage = "com.whatsapp"
        )
        val durationVoiceCandidate = ExtractedMessageCandidate(
            groupName = "Family",
            senderName = "Mom",
            messageText = "🎤 Voicemail (0:23)",
            timestamp = ts + 2_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true
        )
        val voiceMerge = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(durationVoiceCandidate),
            existingMessages = listOf(bareVoiceStored),
            zoneId = zone
        )
        assertEquals(0, voiceMerge.newlyInserted.size)
        assertEquals(1, voiceMerge.mergedExisting.size)
        assertEquals("🎤 Voicemail (0:23)", voiceMerge.mergedExisting.single().messageText)
    }

    @Test
    fun deduplicatesYesterdayRefiredMessageStripsAvatarInitialAndPreservesSenderName() {
        val zone = java.time.ZoneId.of("Asia/Jerusalem")
        val yesterdayTs = java.time.ZonedDateTime.of(2026, 11, 21, 18, 46, 0, 0, zone).toInstant().toEpochMilli()
        val todayTs = java.time.ZonedDateTime.of(2026, 11, 22, 8, 34, 0, 0, zone).toInstant().toEpochMilli()
        val group = "קבוצת לימוד א"
        val teacherMsg = "בעיקרון כן, אבל אנחנו חייבים להיות גמישים עם לוח הזמנים של הקבוצה"

        // 1. Yesterday's message re-fired today at 08:34 must deduplicate and keep yesterday's timestamp
        val storedYesterday = CapturedMessage(
            id = "coord-1",
            groupName = group,
            senderName = "רכזת א",
            messageText = teacherMsg,
            timestamp = yesterdayTs,
            sourcePackage = "com.whatsapp"
        )
        val refiredTodayCandidate = ExtractedMessageCandidate(
            groupName = group,
            senderName = "רכזת א",
            messageText = teacherMsg,
            timestamp = todayTs,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromRefiredOrSummaryNotification = true
        )
        val crossDateMerge = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(refiredTodayCandidate),
            existingMessages = listOf(storedYesterday),
            zoneId = zone
        )
        assertEquals(0, crossDateMerge.newlyInserted.size)
        assertEquals(1, crossDateMerge.mergedExisting.size)
        assertEquals(yesterdayTs, crossDateMerge.mergedExisting.single().timestamp)

        // Even a re-fired substantial message with an exact timestamp from today deduplicates across dates
        val refiredExactToday = refiredTodayCandidate.copy(
            hasExactMessageTimestamp = true,
            isFromRefiredOrSummaryNotification = false
        )
        val crossDateSubstantialMerge = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(refiredExactToday),
            existingMessages = listOf(storedYesterday),
            zoneId = zone
        )
        assertEquals(0, crossDateSubstantialMerge.newlyInserted.size)
        assertEquals(yesterdayTs, crossDateSubstantialMerge.mergedExisting.single().timestamp)

        // Short brand-new message ("שלום") sent on a different day IS allowed when not a summary re-fire
        val storedShortYesterday = CapturedMessage(
            id = "member-prev",
            groupName = group,
            senderName = "משתתפת ב",
            messageText = "ברכות",
            timestamp = yesterdayTs,
            sourcePackage = "com.whatsapp"
        )
        val freshShortToday = ExtractedMessageCandidate(
            groupName = group,
            senderName = "משתתפת ב",
            messageText = "ברכות",
            timestamp = todayTs,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true,
            isFromRefiredOrSummaryNotification = false
        )
        val freshShortMerge = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(freshShortToday),
            existingMessages = listOf(storedShortYesterday),
            zoneId = zone
        )
        assertEquals(1, freshShortMerge.newlyInserted.size)

        // 2. Avatar initial line ("נ\nברכות ליום ההולדת") for נציג is stripped cleanly
        assertEquals(
            "ברכות ליום ההולדת",
            NotificationParser.stripLeadingAvatarInitialLine("נ\nברכות ליום ההולדת", "נציג")
        )
        assertEquals(
            "נ",
            NotificationParser.stripLeadingAvatarInitialLine("נ", "נציג")
        )
        assertEquals(
            "א\nברכות ליום ההולדת",
            NotificationParser.stripLeadingAvatarInitialLine("א\nברכות ליום ההולדת", "נציג")
        )
        assertTrue(WhatsAppAccessibilityService.isProfileAvatarResourceId("com.whatsapp:id/contact_photo"))
        assertTrue(WhatsAppAccessibilityService.isProfileAvatarResourceId("com.whatsapp:id/avatar"))
        assertFalse(WhatsAppAccessibilityService.isProfileAvatarResourceId("com.whatsapp:id/message_text"))

        // 3. Missing sender name: avatar description fallback, BiDi colon split, and sender upgrade on merge
        assertEquals(
            "משתתפת ב",
            WhatsAppAccessibilityService.extractSenderFromAvatarDesc("Profile photo of משתתפת ב")
        )
        assertEquals(
            "משתתפת ב",
            WhatsAppAccessibilityService.extractSenderFromAvatarDesc("תמונת פרופיל של משתתפת ב")
        )
        val hebrewColonPayload = basePayload(
            title = group,
            conversationTitle = group,
            isGroupConversation = true,
            text = "משתתפת ב\u200F: ברכות",
            postTime = todayTs + 5 * 60_000L
        )
        val extractedMember = NotificationParser.extractMessages(hebrewColonPayload, listOf(group))
        assertEquals(1, extractedMember.size)
        assertEquals("משתתפת ב", extractedMember.single().senderName)
        assertEquals("ברכות", extractedMember.single().messageText)

        // Missing/fallback sender row upgrades to real sender "משתתפת ב" when merged
        val missingSenderRow = CapturedMessage(
            id = "member-missing",
            groupName = group,
            senderName = "",
            messageText = "ברכות",
            timestamp = todayTs + 5 * 60_000L,
            sourcePackage = "com.whatsapp"
        )
        val memberUpgrade = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = extractedMember,
            existingMessages = listOf(missingSenderRow),
            zoneId = zone
        )
        assertEquals(0, memberUpgrade.newlyInserted.size)
        assertEquals(1, memberUpgrade.mergedExisting.size)
        assertEquals("משתתפת ב", memberUpgrade.mergedExisting.single().senderName)
    }

    @Test
    fun v97PreventsLocalPdfInjectionFalseYouComposePlaceholdersAndRestartDuplicates() {
        val group = "קבוצת פרויקט לדוגמה"
        val zone = java.time.ZoneId.of("Asia/Jerusalem")
        val baseTs = java.time.ZonedDateTime.of(2026, 11, 22, 13, 30, 0, 0, zone).toInstant().toEpochMilli()

        // 1. Local PDF (DOC-20261122-WA0000.pdf) must NEVER be injected into an open chat without an explicit matching document message
        assertNull(
            MediaSyncHelper.matchOutgoingMediaTargetGroup(
                fileCategory = MediaCategory.DOCUMENTS,
                fileLastModifiedMs = baseTs,
                isSentFolder = true,
                trackedGroups = listOf(group),
                messagesByGroup = mapOf(
                    group to listOf(
                        CapturedMessage("m1", group, "You", "📄 Document", baseTs - 2_000L, "com.whatsapp", isFromSelf = true)
                    )
                ),
                activeChatHistory = listOf(
                    MediaSyncHelper.ActiveChatRecord(group, "com.whatsapp", baseTs - 1_000L, fromSelfReplyOrAccessibility = true, isTracked = true)
                ),
                preferredGroup = group,
                lastSeenWhatsAppTitle = group,
                fileName = "DOC-20261122-WA0000.pdf"
            )
        )
        // Only matches a document when a real outgoing message in that exact group explicitly names that exact file
        assertEquals(
            group,
            MediaSyncHelper.matchOutgoingMediaTargetGroup(
                fileCategory = MediaCategory.DOCUMENTS,
                fileLastModifiedMs = baseTs,
                isSentFolder = true,
                trackedGroups = listOf(group),
                messagesByGroup = mapOf(
                    group to listOf(
                        CapturedMessage("m2", group, "You", "📄 DOC-20261122-WA0000.pdf", baseTs - 2_000L, "com.whatsapp", isFromSelf = true)
                    )
                ),
                activeChatHistory = emptyList(),
                fileName = "DOC-20261122-WA0000.pdf"
            )
        )
        // Filename matcher ignores unrelated PDFs and matches exact pending file
        assertFalse(MediaSyncHelper.matchesPendingDocumentFileName("DOC-20261122-WA0000.pdf", "homework.pdf"))
        assertTrue(MediaSyncHelper.matchesPendingDocumentFileName("homework.pdf", "homework.pdf"))
        assertTrue(MediaSyncHelper.matchesPendingDocumentFileName("homework (1).pdf", "homework.pdf"))

        // 2. Compose box placeholders are rejected and standalone avatar initials ("נ", "ב") are stripped
        for (composePlaceholder in listOf("Type a message", "הקלד הודעה", "כתיבת הודעה", "Add a caption")) {
            val placeholderMsg = CapturedMessage("p-$composePlaceholder", group, "You", composePlaceholder, baseTs, "com.whatsapp", isFromSelf = true)
            assertTrue(
                "Expected compose placeholder '$composePlaceholder' to be excluded",
                com.veltz_org.wadrivesync.data.html.HtmlGenerator.shouldExcludeMessage(placeholderMsg)
            )
        }
        assertEquals("ברכות ליום ההולדת", NotificationParser.stripLeadingAvatarInitialLine("נ\nברכות ליום ההולדת", "נציג"))
        assertEquals("שלום לכולם", NotificationParser.stripLeadingAvatarInitialLine("ב\nשלום לכולם", "בן לוי"))
        assertEquals("שלום לכולם", NotificationParser.stripLeadingAvatarInitialLine("ב\nשלום לכולם", ""))

        // 3. Consecutive MessagingStyle messages with missing sender inherit previous real sender instead of falsely becoming "You"
        val stackedMissingSender = basePayload(
            styleConversationTitle = group,
            isGroupConversation = true,
            styleMessages = listOf(
                ParsedStyleMessage("משתתפת ב", "ברכות!", baseTs + 1_000L),
                ParsedStyleMessage("", "שבוע טוב!", baseTs + 2_000L, isFromSelf = false)
            )
        )
        val extractedConsecutive = NotificationParser.extractMessages(stackedMissingSender, listOf(group))
        assertEquals(2, extractedConsecutive.size)
        assertEquals("משתתפת ב", extractedConsecutive[1].senderName)
        assertFalse(extractedConsecutive[1].isFromSelf)

        // 4. Deduplicate Accessibility minute-rounded message against MessagingStyle exact timestamp even across app restarts
        val accessSavedBeforeRestart = CapturedMessage(
            id = "old-access-id",
            groupName = group,
            senderName = "משתתפת ב",
            messageText = "ברכות",
            timestamp = baseTs, // exact minute floor 13:30:00.000
            sourcePackage = "com.whatsapp"
        )
        val notifAfterRestart = ExtractedMessageCandidate(
            groupName = group,
            senderName = "משתתפת ב",
            messageText = "ברכות",
            timestamp = baseTs + 23_450L, // 13:30:23.450 exact MessagingStyle ts
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true
        )
        val restartDedup = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(notifAfterRestart),
            existingMessages = listOf(accessSavedBeforeRestart),
            zoneId = zone
        )
        assertEquals(0, restartDedup.newlyInserted.size)

        // 5. Cross-day Accessibility capture of scrolled-off yesterday message deduplicates cleanly
        val yesterdayTs = baseTs - 20 * 3_600_000L
        val storedYesterday = CapturedMessage(
            id = "yest-1",
            groupName = group,
            senderName = "רכזת",
            messageText = "תודה רבה",
            timestamp = yesterdayTs,
            sourcePackage = "com.whatsapp"
        )
        val todayScrolledAccess = ExtractedMessageCandidate(
            groupName = group,
            senderName = "רכזת",
            messageText = "תודה רבה",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false
        )
        val crossDayAccessDedup = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(todayScrolledAccess),
            existingMessages = listOf(storedYesterday),
            zoneId = zone
        )
        assertEquals(0, crossDayAccessDedup.newlyInserted.size)
    }

    @Test
    fun stripsSingleLetterAvatarOnMediaPreservesContactPhonesEnrichesEmbeddedUrlsAndDedupesSameDayStacks() {
        val zone = java.time.ZoneId.of("Asia/Jerusalem")
        val dayTs = java.time.ZonedDateTime.of(2026, 11, 21, 11, 51, 0, 0, zone).toInstant().toEpochMilli()

        // 1. Single-letter avatar initials on media bubbles are stripped, while standalone text remains intact
        assertEquals("", NotificationParser.stripLeadingAvatarInitialLine("ב", "בן לוי", hasMediaAttachments = true))
        assertEquals("", NotificationParser.stripLeadingAvatarInitialLine("📷 ב", "בן לוי", hasMediaAttachments = true))
        assertEquals("", NotificationParser.stripLeadingAvatarInitialLine("א", "אדם", hasMediaAttachments = true))
        assertEquals("א", NotificationParser.stripLeadingAvatarInitialLine("א", "אדם", hasMediaAttachments = false))
        assertEquals("תמונה יפה", NotificationParser.stripLeadingAvatarInitialLine("ב\nתמונה יפה", "בן לוי", hasMediaAttachments = true))
        assertEquals("ג\nתמונה יפה", NotificationParser.stripLeadingAvatarInitialLine("ג\nתמונה יפה", "בן לוי", hasMediaAttachments = true))

        // 2. Contact card phone lines are preserved and tel:/wa.me embedded URLs attach to contact cards
        val contactCardRaw = "👤 Contact · Contact Alpha\n+972 50-000-0101"
        assertEquals(contactCardRaw, NotificationParser.cleanMessageText(contactCardRaw))

        val payloadContactWithUrl = basePayload(
            styleConversationTitle = "Mom",
            conversationTitle = "Mom",
            isGroupConversation = false,
            styleMessages = listOf(
                ParsedStyleMessage(
                    senderName = "Mom",
                    text = "👤 Contact Alpha",
                    timestamp = dayTs,
                    embeddedUrls = listOf("tel:+972500000101")
                )
            )
        )
        val contactExtracted = NotificationParser.extractMessages(payloadContactWithUrl, listOf("Mom"))
        assertEquals(1, contactExtracted.size)
        assertTrue(contactExtracted.single().messageText.contains("+972500000101"))

        // 3. Embedded Google Maps URL rescues "Sent a location" placeholder
        val payloadLocWithUrl = basePayload(
            styleConversationTitle = "קבוצת לימוד א",
            isGroupConversation = true,
            styleMessages = listOf(
                ParsedStyleMessage(
                    senderName = "חבר ג",
                    text = "Sent a location",
                    timestamp = dayTs + 60_000L,
                    embeddedUrls = listOf("https://maps.google.com/maps?q=32.085312,34.781845")
                )
            )
        )
        val locExtracted = NotificationParser.extractMessages(payloadLocWithUrl, listOf("קבוצת לימוד א"))
        assertEquals(1, locExtracted.size)
        assertTrue(locExtracted.single().messageText.contains("32.085312"))
        assertTrue(locExtracted.single().messageText.contains("34.781845"))

        // 4. Same-day stacked notification re-fires (>15m later) collapse cleanly
        val teamGroup = "קבוצת ספורט לדוגמה"
        val teamText = "בוקר טוב אם מישהו יוכל להביא ציוד נוסף לאימון בערב אעריך את זה מאוד"
        val m1 = CapturedMessage("v1", teamGroup, "~ .", teamText, dayTs, "com.whatsapp")
        val m2 = CapturedMessage("v2", teamGroup, "~ .", teamText, dayTs + 50 * 60_000L, "com.whatsapp")
        val m3 = CapturedMessage("v3", teamGroup, "~ .", teamText, dayTs + 625 * 60_000L, "com.whatsapp")
        val storedDedup = MessageDeduplicator.deduplicateStoredMessages(listOf(m1, m2, m3), zoneId = zone)
        assertEquals(1, storedDedup.size)
        assertEquals(dayTs, storedDedup.single().timestamp)

        // 5. Pinned banner recognizer handles pin_icon resource IDs & standalone "Pinned"/"מוצמד" desc
        assertTrue(WhatsAppAccessibilityService.isPinnedBannerNodeSignal("", "Pinned", "com.whatsapp:id/pin_icon"))
        assertTrue(WhatsAppAccessibilityService.isPinnedBannerNodeSignal("לוח הודעות", "הודעה מוצמדת", "com.whatsapp:id/pinned_bar"))
        assertFalse(WhatsAppAccessibilityService.isPinnedBannerNodeSignal("Pinned location", "", "com.whatsapp:id/pinned_location"))
    }

    @Test
    fun backfillsAndUpgradesOldBareContactAndBareLocationInPlaceAcrossDays() {
        val zone = java.time.ZoneId.of("Asia/Jerusalem")
        val yestContactTs = java.time.ZonedDateTime.of(2026, 11, 21, 22, 8, 0, 0, zone).toInstant().toEpochMilli()
        val yestLocTs = java.time.ZonedDateTime.of(2026, 11, 19, 22, 13, 0, 0, zone).toInstant().toEpochMilli()
        val nowMs = java.time.ZonedDateTime.of(2026, 11, 22, 19, 15, 0, 0, zone).toInstant().toEpochMilli()

        val oldContact = CapturedMessage(
            id = "old_contact_alpha",
            groupName = "Mom",
            senderName = "Mom",
            messageText = "👤 Contact · Contact Alpha",
            timestamp = yestContactTs,
            sourcePackage = "com.whatsapp"
        )
        val oldLocation = CapturedMessage(
            id = "old_loc_mom",
            groupName = "Mom",
            senderName = "Mom",
            messageText = "📍 Shared Location",
            timestamp = yestLocTs,
            sourcePackage = "com.whatsapp"
        )

        val contactAnchorTs = MessageDeduplicator.resolveUpgradableBareRowTimestamp(
            existingMessages = listOf(oldContact, oldLocation),
            groupName = "Mom",
            senderName = "Mom",
            messageText = "👤 Contact · Contact Alpha\n+972 50-000-0101",
            clockHour = 22,
            clockMinute = 8,
            isFromSelf = false,
            nowMs = nowMs,
            zoneId = zone
        )
        assertEquals(yestContactTs, contactAnchorTs)

        val locAnchorTs = MessageDeduplicator.resolveUpgradableBareRowTimestamp(
            existingMessages = listOf(oldContact, oldLocation),
            groupName = "Mom",
            senderName = "Mom",
            messageText = "📍 32.085312, 34.781845",
            clockHour = 22,
            clockMinute = 13,
            isFromSelf = false,
            nowMs = nowMs,
            zoneId = zone
        )
        assertEquals(yestLocTs, locAnchorTs)

        val upgradedContactCand = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "Mom",
            messageText = "👤 Contact · Contact Alpha\n+972 50-000-0101",
            timestamp = contactAnchorTs!!,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false
        )
        val upgradedLocCand = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "Mom",
            messageText = "📍 32.085312, 34.781845",
            timestamp = locAnchorTs!!,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            allowBareLocationUpgrade = true
        )

        val mergeResult = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(upgradedContactCand, upgradedLocCand),
            existingMessages = listOf(oldContact, oldLocation),
            zoneId = zone,
            nowMs = nowMs
        )
        assertEquals(0, mergeResult.newlyInserted.size)
        assertEquals(2, mergeResult.changedExistingCount)
        val mergedContact = mergeResult.mergedExisting.first { it.id == "old_contact_alpha" }
        val mergedLoc = mergeResult.mergedExisting.first { it.id == "old_loc_mom" }
        assertEquals(yestContactTs, mergedContact.timestamp)
        assertEquals("Contact · Contact Alpha\n+972 50-000-0101", mergedContact.messageText)
        assertEquals(yestLocTs, mergedLoc.timestamp)
        assertTrue(mergedLoc.messageText.contains("32.085312, 34.781845"))
    }

    @Test
    fun rejectsMediaCountSummariesAndSystemNonsenseAndPopulatesVerifiedConversationIdentity() {
        val tracked = listOf("Family", "Work")
        val junkNotifications = listOf(
            basePayload(
                flags = Notification.FLAG_GROUP_SUMMARY,
                isGroupSummary = true,
                title = "WhatsApp",
                text = "3 new messages",
                conversationTitle = "Family"
            ),
            basePayload(
                title = "2 photos • Yesterday",
                text = "Tap to view",
                conversationTitle = "2 photos • Yesterday"
            ),
            basePayload(
                title = "3 new messages",
                text = "WhatsApp"
            ),
            basePayload(
                title = "1 video",
                text = "Yesterday"
            ),
            basePayload(
                title = "Checking for new messages",
                text = "WhatsApp",
                isOngoing = true
            ),
            basePayload(
                title = "Backing up messages",
                text = "50% complete",
                isOngoing = true
            ),
            basePayload(
                category = "missed_call",
                title = "Missed voice call",
                text = "Mom"
            ),
            basePayload(
                title = "Missed video call",
                text = "Family"
            ),
            basePayload(
                title = "WhatsApp",
                text = "2 messages from 2 chats"
            )
        )
        junkNotifications.forEach { payload ->
            assertTrue("Expected junk notification to yield 0 messages: $payload", NotificationParser.extractMessages(payload, tracked).isEmpty())
            assertNull("Expected junk notification to never appear in recent chats: $payload", NotificationParser.extractObservedChatTitle(payload))
        }

        // Media count strings are rejected both as chat titles and as message bodies
        assertTrue(NotificationParser.isMediaOrCountSummary("2 photos • Yesterday"))
        assertTrue(NotificationParser.isMediaOrCountSummary("3 new messages"))
        assertTrue(NotificationParser.isMediaOrCountSummary("1 video"))
        assertTrue(NotificationParser.isMediaOrCountSummary("2 תמונות • אתמול"))
        assertTrue(NotificationParser.isInvalidChatTitle("2 photos • Yesterday"))
        assertTrue(NotificationParser.isInvalidChatTitle("Missed voice call"))
        assertTrue(NotificationParser.isInvalidChatTitle("Backing up messages"))

        // Conversation key (sbn.tag / shortcutId) extracts real JIDs and ignores summary tags
        assertEquals("120363012345678901@g.us", NotificationParser.resolveConversationKey("120363012345678901@g.us", null))
        assertEquals("972501234567@s.whatsapp.net", NotificationParser.resolveConversationKey(null, "972501234567@s.whatsapp.net"))
        assertNull(NotificationParser.resolveConversationKey(null, "summary"))
        assertNull(NotificationParser.resolveConversationKey("com.whatsapp", null))

        // Genuine MessagingStyle notification populates verifiedConversationTitle + conversationKey for cross-group protection
        val realGroupPayload = basePayload(
            title = "Family",
            conversationTitle = "Family",
            styleConversationTitle = "Family",
            isGroupConversation = true,
            styleMessages = listOf(ParsedStyleMessage("Mom", "See you at 6", 1_701_000_000_000L))
        ).copy(
            shortcutId = "120363012345678901@g.us",
            hasMessagingStyle = true
        )
        assertEquals("Family", NotificationParser.extractObservedChatTitle(realGroupPayload))
        val extracted = NotificationParser.extractMessages(realGroupPayload, tracked)
        assertEquals(1, extracted.size)
        assertEquals("Family", extracted[0].groupName)
        assertEquals("Family", extracted[0].verifiedConversationTitle)
        assertEquals("120363012345678901@g.us", extracted[0].conversationKey)

        // Emoji stripping for diagnostic logs removes all emojis cleanly
        assertEquals("Saved message for Family", NotificationParser.stripEmojisForLog("✅ Saved 📷 message for Family 🚀"))
    }

    @Test
    fun bundledSummaryFastFilterBidiTitlesAndRapidBackToBackMessagesPreserveEveryRealMessage() {
        val tracked = listOf("קבוצת לימוד", "Family Group")
        val index = NotificationParser.TrackedGroupIndex.build(tracked)

        // 1) Bundled MessagingStyle / EXTRA_TEXT_LINES notification whose summary rawText is "3 new messages"
        // MUST pass fast filter when hasBundledMessages=true, while non-bundled summary text is dropped.
        assertEquals(
            NotificationFastFilterResult.PROCEED,
            NotificationParser.fastFilterRawNotificationWithIndex(
                packageName = "com.whatsapp",
                isOngoing = false,
                category = null,
                isGroupSummary = false,
                rawConversationTitle = null,
                rawTitle = "\u200Fקבוצת לימוד\u202C",
                rawText = "3 new messages",
                trackedIndex = index,
                hasBundledMessages = true
            )
        )
        assertEquals(
            NotificationFastFilterResult.SKIP_SYSTEM_OR_SUMMARY,
            NotificationParser.fastFilterRawNotificationWithIndex(
                packageName = "com.whatsapp",
                isOngoing = false,
                category = null,
                isGroupSummary = false,
                rawConversationTitle = null,
                rawTitle = "קבוצת לימוד",
                rawText = "3 new messages",
                trackedIndex = index,
                hasBundledMessages = false
            )
        )

        // 2) "Sender @ Group" and bidi-wrapped title match tracked index cleanly in fast filter
        assertEquals(
            NotificationFastFilterResult.PROCEED,
            NotificationParser.fastFilterRawNotificationWithIndex(
                packageName = "com.whatsapp",
                isOngoing = false,
                category = null,
                isGroupSummary = false,
                rawConversationTitle = null,
                rawTitle = "Dana @ \u200EFamily Group\u200E",
                rawText = "On my way",
                trackedIndex = index,
                hasBundledMessages = false
            )
        )

        // 3) Rapid back-to-back identical messages (<1500ms apart) in the same MessagingStyle notification
        // get distinct occurrenceIndex and distinct per-message dedup keys; exact re-posts get identical keys.
        val t0 = 1_702_000_000_000L
        val rapidPayload = basePayload(
            title = "Family Group",
            conversationTitle = "Family Group",
            styleConversationTitle = "Family Group",
            isGroupConversation = true,
            postTime = t0 + 400L,
            styleMessages = listOf(
                ParsedStyleMessage("Dana", "ok", t0),
                ParsedStyleMessage("Dana", "ok", t0 + 400L)
            )
        ).copy(hasMessagingStyle = true)

        val extracted = NotificationParser.extractMessages(rapidPayload, tracked)
        assertEquals(2, extracted.size)
        assertEquals(1, extracted[0].occurrenceIndex)
        assertEquals(2, extracted[1].occurrenceIndex)

        val key0 = NotificationParser.buildPerMessageDedupKey(extracted[0])
        val key1 = NotificationParser.buildPerMessageDedupKey(extracted[1])
        assertNotEquals("Rapid back-to-back messages with different timestamps must not collide", key0, key1)

        // Exact OS re-post of the first message produces the identical dedup key
        assertEquals(key0, NotificationParser.buildPerMessageDedupKey(extracted[0].copy()))

        // 4) E2EE waiting-for-message placeholders are excluded from capture and HTML output
        val waitingEn = CapturedMessage(
            id = "wait_en",
            groupName = "Family Group",
            senderName = "~ Kfir",
            messageText = "Waiting for this message. This may take a while.",
            timestamp = t0 + 1_000L,
            sourcePackage = "com.whatsapp"
        )
        val waitingHe = CapturedMessage(
            id = "wait_he",
            groupName = "קבוצת לימוד",
            senderName = "דנה",
            messageText = "ממתין להודעה זו. פעולה זו עשויה להימשך זמן מה.",
            timestamp = t0 + 2_000L,
            sourcePackage = "com.whatsapp"
        )
        assertTrue(HtmlGenerator.shouldExcludeMessage(waitingEn))
        assertTrue(HtmlGenerator.shouldExcludeMessage(waitingHe))

        // 5) Missing reply quote (.quote-box) on a stored message is matched by resolveUpgradableBareRowTimestamp
        val storedWithoutQuote = CapturedMessage(
            id = "msg_no_quote",
            groupName = "קבוצת לימוד",
            senderName = "רכזת א",
            messageText = "תודה חבר",
            timestamp = t0,
            sourcePackage = "com.whatsapp"
        )
        val zdt = java.time.Instant.ofEpochMilli(t0).atZone(java.time.ZoneOffset.UTC)
        val upgradeTs = MessageDeduplicator.resolveUpgradableBareRowTimestamp(
            existingMessages = listOf(storedWithoutQuote),
            groupName = "קבוצת לימוד",
            senderName = "~ רכזת",
            messageText = "תודה חבר",
            clockHour = zdt.hour,
            clockMinute = zdt.minute,
            isFromSelf = false,
            nowMs = t0 + 3600_000L,
            zoneId = java.time.ZoneOffset.UTC,
            replyToText = "הבאתי את הטפסים",
            replyToSender = "חבר"
        )
        assertEquals(t0, upgradeTs)
    }

    @Test
    fun preservesSameMinuteChronologicalOrderRepairsInversionsAndFixesOutgoingNoAnswerCalls() {
        val minuteFloor = 1_763_566_620_000L // exact :00.000 minute boundary (15:37:00)

        // 1) Live accessibility capture in the current clock minute uses real nowMs instead of flooring to :00
        // so an outgoing reply at 15:37:42 never sorts BEFORE an incoming notification at 15:37:31.
        val liveReplyTs = WhatsAppAccessibilityService.computeSameMinuteOrderedTimestamp(
            parsedMinuteFloorMs = minuteFloor,
            resolvedOccurrenceInMinute = 1,
            prevVisualTsInMinute = minuteFloor + 31_000L,
            nowMs = minuteFloor + 42_000L,
            maxExistingTsInMinute = minuteFloor + 31_000L
        )
        assertTrue("Expected outgoing live reply ($liveReplyTs) after incoming :31", liveReplyTs > minuteFloor + 31_000L)
        assertTrue("Expected outgoing live reply within same minute", liveReplyTs <= minuteFloor + 59_999L)

        // 2) Visual order repair fixes existing inverted / tied same-minute timestamps in-place
        val invertedStored = listOf(
            CapturedMessage("m_in", "Mom", "Mom", "?", minuteFloor + 31_000L, "com.whatsapp", isFromSelf = false),
            CapturedMessage("m_out1", "Mom", "You", "Yes", minuteFloor, "com.whatsapp", isFromSelf = true),
            CapturedMessage("m_out2", "Mom", "You", "WhatsApp works too", minuteFloor, "com.whatsapp", isFromSelf = true)
        )
        val repairs = WhatsAppAccessibilityService.computeSameMinuteVisualOrderRepairs(
            minuteFloorMs = minuteFloor,
            visualStoredMessages = invertedStored
        )
        assertEquals(2, repairs.size)
        val tsOut1 = repairs["m_out1"]!!
        val tsOut2 = repairs["m_out2"]!!
        assertTrue("Expected m_out1 ($tsOut1) > m_in (${minuteFloor + 31_000L})", tsOut1 > minuteFloor + 31_000L)
        assertTrue("Expected m_out2 ($tsOut2) > m_out1 ($tsOut1)", tsOut2 > tsOut1)
        assertTrue("Expected repaired timestamps to stay inside 15:37", tsOut2 <= minuteFloor + 59_999L)

        // 3) Consecutive non-exact outgoing messages in same minute never receive identical timestamps
        val burstCandidates = listOf(
            ExtractedMessageCandidate("Mom", "You", "First line", minuteFloor, "com.whatsapp", isFromSelf = true, hasExactMessageTimestamp = false),
            ExtractedMessageCandidate("Mom", "You", "Second line", minuteFloor, "com.whatsapp", isFromSelf = true, hasExactMessageTimestamp = false)
        )
        val burstMerged = MessageDeduplicator.mergeCandidatesWithExisting(burstCandidates, emptyList())
        assertEquals(2, burstMerged.newlyInserted.size)
        assertTrue(
            "Burst messages in same minute must have strictly increasing timestamps",
            burstMerged.newlyInserted[1].timestamp > burstMerged.newlyInserted[0].timestamp
        )

        // 4) Exact notification timestamp upgrades synthetic :00.000 timestamp in the same minute
        val syntheticExisting = CapturedMessage("syn_1", "Mom", "Mom", "Are you home?", minuteFloor, "com.whatsapp", isFromSelf = false)
        val exactNotif = ExtractedMessageCandidate("Mom", "Mom", "Are you home?", minuteFloor + 27_450L, "com.whatsapp", isFromSelf = false, hasExactMessageTimestamp = true)
        val exactUpgrade = MessageDeduplicator.mergeCandidatesWithExisting(listOf(exactNotif), listOf(syntheticExisting))
        assertEquals(0, exactUpgrade.newlyInserted.size)
        assertEquals(1, exactUpgrade.changedExistingCount)
        assertEquals(minuteFloor + 27_450L, exactUpgrade.mergedExisting[0].timestamp)

        // 5) Outgoing "Voice call · No answer" fixes previously misattributed incoming call row
        val misattributedCall = CapturedMessage("call_1", "Mom", "Mom", "Voice call · No answer", minuteFloor + 10_000L, "com.whatsapp", isFromSelf = false)
        val outgoingCallCand = ExtractedMessageCandidate("Mom", "You", "Voice call · No answer", minuteFloor + 10_000L, "com.whatsapp", isFromSelf = true, hasExactMessageTimestamp = false)
        val callUpgrade = MessageDeduplicator.mergeCandidatesWithExisting(listOf(outgoingCallCand), listOf(misattributedCall))
        assertEquals(0, callUpgrade.newlyInserted.size)
        assertEquals(1, callUpgrade.changedExistingCount)
        assertTrue(callUpgrade.mergedExisting[0].isFromSelf)
        assertEquals("You", callUpgrade.mergedExisting[0].senderName)
    }

    @Test
    fun detectsAndMergesMultiImageWhatsAppAlbumsAcrossNotificationAccessibilityAndLocalStorage() {
        val baseTs = 1_763_581_000_000L

        // 1) Accessibility album grid & "+N" overflow badge counting
        assertTrue(WhatsAppAccessibilityService.isAlbumResourceId("com.whatsapp:id/album_thumb_container"))
        assertTrue(WhatsAppAccessibilityService.isAlbumResourceId("com.whatsapp:id/thumb_3"))
        assertFalse(WhatsAppAccessibilityService.isAlbumResourceId("com.whatsapp:id/message_text"))
        assertEquals(4, WhatsAppAccessibilityService.computeDetectedAlbumPhotoCount(4, null, 1))
        assertEquals(6, WhatsAppAccessibilityService.computeDetectedAlbumPhotoCount(4, "+2", 1))
        assertEquals(9, WhatsAppAccessibilityService.computeDetectedAlbumPhotoCount(3, "+5", 1))
        assertEquals(5, MediaSyncHelper.extractExpectedAlbumCountFromText("5 photos"))
        assertEquals(4, MediaSyncHelper.extractExpectedAlbumCountFromText("4 תמונות"))

        // 2) Distinct EXTRA_PICTURE fingerprints produce distinct NotificationListener LRU keys
        val pic1 = ExtractedMessageCandidate(
            groupName = "Family",
            senderName = "Mom",
            messageText = "Photo",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true,
            hasPictureExtra = true,
            pictureFingerprint = "800x600_1111"
        )
        val pic2 = pic1.copy(pictureFingerprint = "800x600_2222")
        assertNotEquals(
            NotificationParser.buildPerMessageDedupKey(pic1),
            NotificationParser.buildPerMessageDedupKey(pic2)
        )

        // 3) 4-photo MessagingStyle album with identical timestamp & distinct dataUris merges into 1 album row
        // and accumulates all 4 candidates in matchedCandidatesByMsgId instead of splitting or dropping photos 2..4.
        val albumPayload = basePayload(
            title = "Family",
            conversationTitle = "Family",
            styleConversationTitle = "Family",
            isGroupConversation = true,
            postTime = baseTs,
            styleMessages = listOf(
                ParsedStyleMessage("Mom", "Photo", baseTs, dataUri = "content://wa/img/1", dataMimeType = "image/jpeg"),
                ParsedStyleMessage("Mom", "Photo", baseTs, dataUri = "content://wa/img/2", dataMimeType = "image/jpeg"),
                ParsedStyleMessage("Mom", "Photo", baseTs, dataUri = "content://wa/img/3", dataMimeType = "image/jpeg"),
                ParsedStyleMessage("Mom", "Photo", baseTs, dataUri = "content://wa/img/4", dataMimeType = "image/jpeg")
            )
        ).copy(hasMessagingStyle = true)
        val extracted = NotificationParser.extractMessages(albumPayload, listOf("Family"))
        assertEquals(4, extracted.size)

        val mergedAlbum = MessageDeduplicator.mergeCandidatesWithExisting(extracted, emptyList())
        assertEquals(1, mergedAlbum.newlyInserted.size)
        val albumMsgId = mergedAlbum.newlyInserted.first().id
        assertEquals(4, mergedAlbum.matchedCandidatesByMsgId[albumMsgId]?.size)

        // 4) Outgoing 4-photo album strictly receives all 4 Sent/ JPEGs and rejects incoming photos
        val outgoingAlbumMsg = CapturedMessage(
            id = "out_alb_1",
            groupName = "Family",
            senderName = "You",
            messageText = "4 photos",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            isFromSelf = true
        )
        val localFiles = listOf(
            MediaSyncHelper.AssignableMediaCandidate("/sent/IMG-WA0001.jpg", MediaCategory.IMAGES, isSentFolder = true, isBusiness = false, lastModifiedMs = baseTs + 500L, sanitizedFileName = "IMG-WA0001.jpg"),
            MediaSyncHelper.AssignableMediaCandidate("/sent/IMG-WA0002.jpg", MediaCategory.IMAGES, isSentFolder = true, isBusiness = false, lastModifiedMs = baseTs + 900L, sanitizedFileName = "IMG-WA0002.jpg"),
            MediaSyncHelper.AssignableMediaCandidate("/sent/IMG-WA0003.jpg", MediaCategory.IMAGES, isSentFolder = true, isBusiness = false, lastModifiedMs = baseTs + 1400L, sanitizedFileName = "IMG-WA0003.jpg"),
            MediaSyncHelper.AssignableMediaCandidate("/sent/IMG-WA0004.jpg", MediaCategory.IMAGES, isSentFolder = true, isBusiness = false, lastModifiedMs = baseTs + 2000L, sanitizedFileName = "IMG-WA0004.jpg"),
            MediaSyncHelper.AssignableMediaCandidate("/recv/IMG-IN9999.jpg", MediaCategory.IMAGES, isSentFolder = false, isBusiness = false, lastModifiedMs = baseTs + 700L, sanitizedFileName = "IMG-IN9999.jpg")
        )
        val assigned = MediaSyncHelper.assignLocalMediaToMessages(
            messages = listOf(outgoingAlbumMsg),
            files = localFiles,
            hintedCategoryOverrides = mapOf(outgoingAlbumMsg.id to MediaCategory.IMAGES),
            expectedMediaCounts = mapOf(outgoingAlbumMsg.id to 4)
        )
        assertEquals(4, assigned[outgoingAlbumMsg.id]?.size)
        assertTrue(assigned[outgoingAlbumMsg.id]!!.all { it.isSentFolder })
    }

    @Test
    fun preservesExactOrderForRapidSameMillisecondMessagingStyleAndMixedMediaBursts() {
        val baseTs = 1_763_610_000_000L

        // 1) Rapid burst of 6 messages sharing the exact same millisecond timestamp (including repeated "ok" & 2 videos)
        val burstPayload = basePayload(
            title = "Team Chat",
            conversationTitle = "Team Chat",
            styleConversationTitle = "Team Chat",
            isGroupConversation = true,
            postTime = baseTs,
            styleMessages = listOf(
                ParsedStyleMessage("Alice", "First update", baseTs),
                ParsedStyleMessage("Alice", "Second update", baseTs),
                ParsedStyleMessage("Bob", "ok", baseTs),
                ParsedStyleMessage("Bob", "ok", baseTs),
                ParsedStyleMessage("Alice", "Video", baseTs, dataMimeType = "video/mp4"),
                ParsedStyleMessage("Alice", "Video", baseTs, dataMimeType = "video/mp4")
            )
        ).copy(hasMessagingStyle = true)

        val extracted = NotificationParser.extractMessages(burstPayload, listOf("Team Chat"))
        assertEquals(6, extracted.size)
        for (i in 1 until extracted.size) {
            assertTrue(
                "Expected monotonic burst timestamps at index $i: ${extracted[i - 1].timestamp} < ${extracted[i].timestamp}",
                extracted[i].timestamp > extracted[i - 1].timestamp
            )
        }
        // Every item in the burst must produce a distinct NotificationListener LRU dedup key
        val dedupKeys = extracted.map(NotificationParser::buildPerMessageDedupKey).toSet()
        assertEquals(6, dedupKeys.size)

        val firstMerge = MessageDeduplicator.mergeCandidatesWithExisting(extracted, emptyList())
        assertEquals(6, firstMerge.newlyInserted.size)
        assertEquals(
            listOf("First update", "Second update", "ok", "ok", "Video", "Video"),
            firstMerge.newlyInserted.map { it.messageText }
        )

        // Re-firing the same notification with 1 appended message must NOT duplicate any of the 6 burst items
        val refiredPayload = burstPayload.copy(
            postTime = baseTs + 2_000L,
            styleMessages = burstPayload.styleMessages + ParsedStyleMessage("Carol", "All received", baseTs + 2_000L)
        )
        val refiredExtracted = NotificationParser.extractMessages(refiredPayload, listOf("Team Chat"))
        val secondMerge = MessageDeduplicator.mergeCandidatesWithExisting(refiredExtracted, firstMerge.newlyInserted)
        assertEquals(1, secondMerge.newlyInserted.size)
        assertEquals("All received", secondMerge.newlyInserted.single().messageText)

        // 2) Same-second 12-photo burst (WA0001..WA0012, plus non-padded WA2 vs WA10) preserves exact numeric sequence
        // while ignoring accidental stray documents in the folder
        val albumMsg = CapturedMessage(
            id = "burst_alb_12",
            groupName = "Team Chat",
            senderName = "Alice",
            messageText = "12 photos",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            isFromSelf = false
        )
        val scrambledBurstFiles = (12 downTo 1).map { seq ->
            val name = "IMG-20261125-WA$seq.jpg"
            MediaSyncHelper.AssignableMediaCandidate(
                key = "/wa/media/$name",
                category = MediaCategory.IMAGES,
                isSentFolder = false,
                isBusiness = false,
                lastModifiedMs = baseTs + 1_000L, // identical 1-second filesystem timestamp
                sanitizedFileName = name
            )
        } + MediaSyncHelper.AssignableMediaCandidate(
            key = "/wa/media/accidental_stray.pdf",
            category = MediaCategory.DOCUMENTS,
            isSentFolder = false,
            isBusiness = false,
            lastModifiedMs = baseTs + 1_000L,
            sanitizedFileName = "accidental_stray.pdf"
        )

        val assignedBurst = MediaSyncHelper.assignLocalMediaToMessages(
            messages = listOf(albumMsg),
            files = scrambledBurstFiles,
            hintedCategoryOverrides = mapOf(albumMsg.id to MediaCategory.IMAGES),
            expectedMediaCounts = mapOf(albumMsg.id to 12)
        )[albumMsg.id].orEmpty()

        assertEquals(12, assignedBurst.size)
        assertEquals(
            (1..12).map { "IMG-20261125-WA$it.jpg" },
            assignedBurst.map { it.sanitizedFileName }
        )
    }

    @Test
    fun albumCountPlaceholderNeverSetsEditedBadgeAndSeparateTextPlusPhotoDoNotMerge() {
        val baseTs = 1_763_700_000_000L

        // 1) "Sent 12 photos" / Hebrew equivalents parse album count & placeholder category accurately
        assertEquals(12, MediaSyncHelper.extractExpectedAlbumCountFromText("Sent 12 photos"))
        assertEquals(13, MediaSyncHelper.extractExpectedAlbumCountFromText("שלח 13 תמונות"))
        assertEquals(4, MediaSyncHelper.extractExpectedAlbumCountFromText("Sent 4 videos"))
        assertTrue(NotificationParser.isGenericMediaPlaceholderOnly("Sent 12 photos"))
        assertTrue(NotificationParser.isGenericMediaPlaceholderOnly("שלח 13 תמונות"))
        assertEquals(MediaCategory.IMAGES, MediaSyncHelper.inferHintCategory("Sent 12 photos"))
        assertEquals(MediaCategory.VIDEOS, MediaSyncHelper.inferHintCategory("Sent 4 videos"))

        // 2) Album notification count update ("Sent 1 photo" -> "Sent 12 photos") with exact same timestamp
        // must NEVER trigger a spurious isEdited = true badge
        val initialAlbum = CapturedMessage(
            id = "alb_edit_check",
            groupName = "Family",
            senderName = "Alex",
            messageText = "Sent a photo",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp"
        )
        val countUpdateCand = ExtractedMessageCandidate(
            groupName = "Family",
            senderName = "Alex",
            messageText = "Sent 12 photos",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true,
            expectedAlbumCount = 12
        )
        val albumUpdateRes = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(countUpdateCand),
            existingMessages = listOf(initialAlbum)
        )
        assertTrue(albumUpdateRes.newlyInserted.isEmpty())
        assertEquals(1, albumUpdateRes.mergedExisting.size)
        assertFalse(albumUpdateRes.mergedExisting.single().isEdited)

        // 3) Separate intro text followed 7s later by a forwarded uncaptioned photo must remain 2 separate messages
        val introText = ExtractedMessageCandidate(
            groupName = "Family",
            senderName = "Alex",
            messageText = "Check out this flyer",
            timestamp = baseTs + 30_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true
        )
        val separatePhoto = ExtractedMessageCandidate(
            groupName = "Family",
            senderName = "Alex",
            messageText = "[Image]",
            timestamp = baseTs + 37_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true,
            mediaMimeType = "image/jpeg",
            mediaUri = "content://media/flyer1"
        )
        val separateRes = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(introText, separatePhoto),
            existingMessages = emptyList()
        )
        assertEquals(2, separateRes.newlyInserted.size)
        assertEquals("Check out this flyer", separateRes.newlyInserted[0].messageText)
        assertEquals("[Image]", separateRes.newlyInserted[1].messageText)

        // 4) LTR "+ 9" and RTL "9 +" album overflow badges both compute 13 total photos (4 grid tiles + 9)
        assertEquals(13, WhatsAppAccessibilityService.computeDetectedAlbumPhotoCount(4, "+ 9", 1))
        assertEquals(13, WhatsAppAccessibilityService.computeDetectedAlbumPhotoCount(4, "9 +", 1))
    }

    @Test
    fun directOneToOneMomChatPreservesAttributionColonBodiesShortRepliesAndMedia() {
        val baseTs = 1_763_820_000_000L

        // 1) In 1-on-1 DM ("Mom"), incoming message from "Mom" must NOT be overwritten by "You" (isFromSelf=true),
        //    and a mistaken "You" entry CAN be repaired to "Mom", while distinct short back-and-forth replies stay separate.
        val momOk = CapturedMessage(
            id = "mom_dm_1",
            groupName = "Mom",
            senderName = "Mom",
            messageText = "ok",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            isFromSelf = false
        )
        val youOk = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "You",
            messageText = "ok",
            timestamp = baseTs + 15_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true,
            hasExactMessageTimestamp = true
        )
        val shortReplyRes = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(youOk),
            existingMessages = listOf(momOk)
        )
        assertEquals("Short back-and-forth 'ok' between Mom and You must stay 2 separate messages", 1, shortReplyRes.newlyInserted.size)
        assertEquals("You", shortReplyRes.newlyInserted.single().senderName)
        assertTrue(shortReplyRes.newlyInserted.single().isFromSelf)

        // 2) Incoming photo from Mom followed by outgoing photo from You in the same minute must NOT merge
        val momPhoto = CapturedMessage(
            id = "mom_photo_1",
            groupName = "Mom",
            senderName = "Mom",
            messageText = "[Image]",
            timestamp = baseTs + 60_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = false
        )
        val youPhoto = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "You",
            messageText = "[Image]",
            timestamp = baseTs + 68_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true,
            hasExactMessageTimestamp = true,
            mediaMimeType = "image/jpeg",
            mediaUri = "content://media/self_mom_1"
        )
        val photoRes = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(youPhoto),
            existingMessages = listOf(momPhoto)
        )
        assertEquals("Outgoing photo to Mom must never merge into Mom's incoming photo", 1, photoRes.newlyInserted.size)
        assertTrue(photoRes.newlyInserted.single().isFromSelf)

        // 3) Outgoing location pin to Mom and incoming location pin from Mom in the same minute stay distinct
        val momLoc = CapturedMessage(
            id = "mom_loc_1",
            groupName = "Mom",
            senderName = "Mom",
            messageText = "https://maps.google.com/?q=32.0853,34.7818",
            timestamp = baseTs + 120_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = false
        )
        val youLoc = ExtractedMessageCandidate(
            groupName = "Mom",
            senderName = "You",
            messageText = "https://maps.google.com/?q=32.0860,34.7820",
            timestamp = baseTs + 135_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true,
            hasExactMessageTimestamp = true
        )
        val locRes = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(youLoc),
            existingMessages = listOf(momLoc)
        )
        assertEquals("Outgoing and incoming locations in Mom DM must stay separate", 1, locRes.newlyInserted.size)

        // 4) Toolbar 1-on-1 DM inference vs Group chat inference
        val dmToolbar = listOf(
            WhatsAppAccessibilityService.ToolbarTitleCandidate("Mom", 60, 120, resId = "com.whatsapp:id/conversation_contact_name"),
            WhatsAppAccessibilityService.ToolbarTitleCandidate("last seen today at 14:20", 120, 160, resId = "com.whatsapp:id/conversation_contact_status")
        )
        assertEquals(true, WhatsAppAccessibilityService.inferDirectOneToOneFromToolbar(dmToolbar, "Mom"))

        val groupToolbar = listOf(
            WhatsAppAccessibilityService.ToolbarTitleCandidate("Family", 60, 120, resId = "com.whatsapp:id/conversation_contact_name"),
            WhatsAppAccessibilityService.ToolbarTitleCandidate("Alex, Mom, You", 120, 160, resId = "com.whatsapp:id/conversation_contact_status")
        )
        assertEquals(false, WhatsAppAccessibilityService.inferDirectOneToOneFromToolbar(groupToolbar, "Family"))

        // 5) Non-sender heuristic filter blocks Forwarded / link preview titles, while delivery icon detection works across non-TextView classes
        assertTrue(WhatsAppAccessibilityService.isNonSenderHeuristicCandidate("Forwarded", "com.whatsapp:id/forwarded"))
        assertTrue(WhatsAppAccessibilityService.isNonSenderHeuristicCandidate("News Headline", "com.whatsapp:id/link_preview_title"))
        assertFalse(WhatsAppAccessibilityService.isNonSenderHeuristicCandidate("Alex", "com.whatsapp:id/name_in_group_tv"))
        assertTrue(WhatsAppAccessibilityService.isDeliveryStatusIndicator("", "com.whatsapp:id/status", "androidx.appcompat.widget.AppCompatImageView"))
        assertTrue(WhatsAppAccessibilityService.isDeliveryStatusIndicator("", "com.whatsapp:id/msg_status", "android.view.View"))
        assertFalse(WhatsAppAccessibilityService.isDeliveryStatusIndicator("", "com.whatsapp:id/conversation_contact_status", "android.widget.TextView"))
    }
}

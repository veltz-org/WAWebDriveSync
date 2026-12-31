package com.veltz_org.wadrivesync.service

import com.veltz_org.wadrivesync.data.html.HtmlGenerator
import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.data.model.LiveMessageEventBus
import com.veltz_org.wadrivesync.data.model.MediaAttachment
import com.veltz_org.wadrivesync.data.model.MediaCategory
import com.veltz_org.wadrivesync.data.model.MessageUpdateEvent
import com.veltz_org.wadrivesync.sync.DriveLinkerScript
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyPipelineAndLiveUpdatesTest {

    private fun basePayload(
        conversationTitle: String? = null,
        styleConversationTitle: String? = null,
        title: String? = null,
        text: String? = null,
        bigText: String? = null,
        isGroupConversation: Boolean = true,
        styleMessages: List<ParsedStyleMessage> = emptyList(),
        textLines: List<String> = emptyList(),
        remoteInputHistory: List<String> = emptyList(),
        postTime: Long = 1_700_100_000_000L
    ) = NotificationPayload(
        packageName = "com.whatsapp",
        postTime = postTime,
        flags = 0,
        category = null,
        isOngoing = false,
        isGroupSummary = false,
        conversationTitle = conversationTitle,
        title = title,
        subText = null,
        text = text,
        bigText = bigText,
        isGroupConversation = isGroupConversation,
        styleConversationTitle = styleConversationTitle,
        styleMessages = styleMessages,
        textLines = textLines,
        hasMessagingStyle = styleMessages.isNotEmpty(),
        remoteInputHistory = remoteInputHistory
    )

    @Test
    fun capturesIncomingQuotedRepliesFromMessagingStyleAndTextLines() {
        val tracked = listOf("Project Team")
        val payload = basePayload(
            styleConversationTitle = "Project Team",
            styleMessages = listOf(
                ParsedStyleMessage(
                    senderName = "Alice",
                    text = "See you at 8pm",
                    timestamp = 1_700_100_010_000L
                ),
                ParsedStyleMessage(
                    senderName = "Bob",
                    text = "Replying to Alice: \"See you at 8pm\"\nSounds great, I'll bring snacks!",
                    timestamp = 1_700_100_020_000L
                ),
                ParsedStyleMessage(
                    senderName = "Dana",
                    text = "I will be there too",
                    timestamp = 1_700_100_030_000L,
                    replyToSender = "Bob",
                    replyToText = "Sounds great, I'll bring snacks!"
                )
            )
        )

        val extracted = NotificationParser.extractMessages(payload, tracked)
        assertEquals(3, extracted.size)

        assertEquals("Alice", extracted[0].senderName)
        assertEquals("See you at 8pm", extracted[0].messageText)

        assertEquals("Bob", extracted[1].senderName)
        assertEquals("Alice", extracted[1].replyToSender)
        assertEquals("See you at 8pm", extracted[1].replyToText)
        assertEquals("Sounds great, I'll bring snacks!", extracted[1].messageText)

        assertEquals("Dana", extracted[2].senderName)
        assertEquals("Bob", extracted[2].replyToSender)
        assertEquals("Sounds great, I'll bring snacks!", extracted[2].replyToText)
        assertEquals("I will be there too", extracted[2].messageText)

        // EXTRA_TEXT_LINES with Hebrew inline quote & self reply
        val linesPayload = basePayload(
            conversationTitle = "Project Team",
            textLines = listOf(
                "דני: משיב ליעל: \"מתי נפגשים?\"\nב-19:00",
                "אתה: מעולה, מגיע!"
            )
        )
        val lineExtracted = NotificationParser.extractMessages(linesPayload, tracked)
        assertEquals(2, lineExtracted.size)
        assertEquals("יעל", lineExtracted[0].replyToSender)
        assertEquals("מתי נפגשים?", lineExtracted[0].replyToText)
        assertEquals("ב-19:00", lineExtracted[0].messageText)
        assertTrue(lineExtracted[1].isFromSelf)
        assertEquals("You", lineExtracted[1].senderName)
        assertEquals("מעולה, מגיע!", lineExtracted[1].messageText)
    }

    @Test
    fun capturesOutgoingRemoteInputRepliesAndDistinguishesSelfFromIncomingInDedupKey() {
        val tracked = listOf("Family")
        val payload = basePayload(
            styleConversationTitle = "Family",
            styleMessages = listOf(
                ParsedStyleMessage(
                    senderName = "Mom",
                    text = "Are you coming for dinner?",
                    timestamp = 1_700_100_000_000L,
                    isFromSelf = false
                )
            ),
            remoteInputHistory = listOf("On my way now!")
        )

        val extracted = NotificationParser.extractMessages(payload, tracked)
        assertEquals(2, extracted.size)
        assertFalse(extracted[0].isFromSelf)
        assertEquals("Mom", extracted[0].senderName)

        assertTrue(extracted[1].isFromSelf)
        assertEquals("You", extracted[1].senderName)
        assertEquals("On my way now!", extracted[1].messageText)

        // Dedup key must never collide between incoming and outgoing identical short replies (e.g. "ok")
        val incomingOk = ExtractedMessageCandidate(
            groupName = "Family",
            senderName = "Mom",
            messageText = "ok",
            timestamp = 1_700_100_050_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = true,
            isFromSelf = false
        )
        val outgoingOk = incomingOk.copy(senderName = "You", isFromSelf = true)
        assertNotEquals(
            NotificationParser.buildPerMessageDedupKey(incomingOk),
            NotificationParser.buildPerMessageDedupKey(outgoingOk)
        )
    }

    @Test
    fun upgradesStoredMessageWithQuotedReplySenderAndFullSnippetWithoutDroppingAsDuplicate() {
        val ts = 1_700_200_000_000L
        val existingNoQuote = CapturedMessage(
            id = MessageDeduplicator.createMessageId("Family", "You", "Count me in!", ts),
            groupName = "Family",
            senderName = "You",
            messageText = "Count me in!",
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            isFromSelf = true,
            replyToSender = "+972 54-123-4567",
            replyToText = "Who wants pizza..."
        )
        val upgradedCandidate = ExtractedMessageCandidate(
            groupName = "Family",
            senderName = "You",
            messageText = "Count me in!",
            timestamp = ts + 5_000L,
            sourcePackage = "com.whatsapp",
            hasExactMessageTimestamp = false,
            isFromSelf = true,
            replyToSender = "Alice",
            replyToText = "Who wants pizza tonight at 8?"
        )

        assertFalse(
            "Candidate upgrading phone replyToSender and truncated replyToText must not be treated as duplicate",
            MessageDeduplicator.isDuplicateCandidate(upgradedCandidate, listOf(existingNoQuote))
        )

        val merged = MessageDeduplicator.mergeCandidatesWithExisting(
            candidates = listOf(upgradedCandidate),
            existingMessages = listOf(existingNoQuote)
        )
        assertEquals(1, merged.changedExistingCount)
        assertTrue(merged.newlyInserted.isEmpty())
        assertEquals("Alice", merged.mergedExisting[0].replyToSender)
        assertEquals("Who wants pizza tonight at 8?", merged.mergedExisting[0].replyToText)
        assertTrue(merged.mergedExisting[0].isFromSelf)
    }

    @Test
    fun htmlGenerationAndGasLinkerPreserveQuotesSelfStylingAndJumpTargets() {
        val baseTs = 1_700_300_000_000L
        val original = CapturedMessage(
            id = "orig_1",
            groupName = "Family",
            senderName = "Alice",
            messageText = "Let's meet at the park at 5",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            isFromSelf = false
        )
        val selfReplyWithMedia = CapturedMessage(
            id = "reply_self_1",
            groupName = "Family",
            senderName = "You",
            messageText = "Here is the map!",
            timestamp = baseTs + 60_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true,
            replyToSender = "Alice",
            replyToText = "Let's meet at the park at 5",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    relativePath = "Images/IMG-20261123-WA0001.jpg",
                    mimeType = "image/jpeg",
                    fileName = "IMG-20261123-WA0001.jpg"
                )
            )
        )

        val html = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(original, selfReplyWithMedia),
            groupFolderName = "Family"
        )

        // Verify self card styling, quote block, and clickable jump-to-message ID
        assertTrue(html.contains("class=\"message-card self\""))
        assertTrue(html.contains("class=\"quote-box quote-jump\""))
        assertTrue(html.contains("<div class=\"quote-sender\" dir=\"auto\">Alice</div>"))
        assertTrue(html.contains("Let&#39;s meet at the park at 5"))

        val jumpTargetMatch = Regex("""data-jump-target="(msg_[^"]+)"""").find(html)
        assertNotNull("Expected data-jump-target on quote-box", jumpTargetMatch)
        val targetDomId = jumpTargetMatch!!.groupValues[1]
        assertTrue(
            "Target message article id=$targetDomId must exist in generated HTML",
            html.contains("""id="$targetDomId"""")
        )

        // Verify GAS script guards quote-jump anchors and preserves reply metadata
        val gas = DriveLinkerScript.SCRIPT_CONTENT
        assertTrue(gas.contains("function syncDriveLinks()"))
        assertTrue(gas.contains("data-jump-target"))
        assertTrue(gas.contains("quote-box"))
        assertTrue(gas.contains("quote-sender"))
        assertTrue(gas.contains("quote-text"))

        // Verify Accessibility quoted-reply resource IDs include new WhatsApp layouts
        assertTrue(WhatsAppAccessibilityService.isQuotedReplyResourceId("com.whatsapp:id/reply_preview"))
        assertTrue(WhatsAppAccessibilityService.isQuotedReplyResourceId("com.whatsapp:id/reply_layout"))
        assertTrue(WhatsAppAccessibilityService.isQuotedReplyResourceId("com.whatsapp:id/quoted_message_holder"))
    }

    @Test
    fun liveMessageEventBusEmitsImmediatelyWithoutWaitingForDriveSync() = runBlocking {
        val bus = LiveMessageEventBus()
        var received: MessageUpdateEvent? = null
        val collector = launch {
            received = bus.events.first()
        }
        // Yield once so collector subscribes before tryEmit
        kotlinx.coroutines.yield()

        val replyMsg = CapturedMessage(
            id = "live_reply_1",
            groupName = "Family",
            senderName = "You",
            messageText = "Instant reply!",
            timestamp = 1_700_400_000_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true,
            replyToSender = "Mom",
            replyToText = "Dinner ready?"
        )
        val emitted = bus.emit(
            MessageUpdateEvent(
                groupName = "Family",
                folderName = "Family",
                addedMessages = listOf(replyMsg),
                updatedCount = 0,
                totalGroupMessageCount = 42,
                latestTimestampMs = replyMsg.timestamp
            )
        )
        collector.join()

        assertTrue(emitted)
        assertNotNull(received)
        assertEquals("Family", received!!.groupName)
        assertEquals(42, received!!.totalGroupMessageCount)
        assertEquals(1, received!!.addedMessages.size)
        assertTrue(received!!.addedMessages[0].isFromSelf)
        assertEquals("Mom", received!!.addedMessages[0].replyToSender)
        assertEquals("Dinner ready?", received!!.addedMessages[0].replyToText)
    }
}

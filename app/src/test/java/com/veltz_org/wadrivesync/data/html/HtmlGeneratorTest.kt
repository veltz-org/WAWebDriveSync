package com.veltz_org.wadrivesync.data.html

import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.data.model.MediaAttachment
import com.veltz_org.wadrivesync.data.model.MediaCategory
import com.veltz_org.wadrivesync.data.model.TrackedGroupSummary
import com.veltz_org.wadrivesync.service.NotificationParser
import com.veltz_org.wadrivesync.sync.DriveLinkerScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class HtmlGeneratorTest {

    @Test
    fun sanitizesFolderNamesAndEncodesPathSegments() {
        assertEquals("Family Chat", HtmlGenerator.sanitizeFolderName("Family Chat"))
        assertEquals("משפחה_עבודה", HtmlGenerator.sanitizeFolderName("משפחה/עבודה"))
        assertEquals("Dev_Team", HtmlGenerator.sanitizeFolderName("..Dev:Team.."))
        assertEquals("Unnamed_Group", HtmlGenerator.sanitizeFolderName("///"))

        assertEquals("Family%20Chat", HtmlGenerator.encodePathSegment("Family Chat"))
        assertEquals("%D7%9E%D7%A9%D7%A4%D7%97%D7%94", HtmlGenerator.encodePathSegment("משפחה"))

        // Security: strip path traversal and invalid Drive IDs
        assertEquals("Images/photo.jpg", HtmlGenerator.sanitizeRelativePath("../../Images/./photo.jpg"))
        assertEquals("Images/photo.jpg", HtmlGenerator.encodeRelativePath("..\\..\\Images\\..\\photo.jpg"))
        assertEquals("1AbCdEfGhIjKlMnOpQrStUvWxYz_09", HtmlGenerator.sanitizeDriveFileId(" 1AbCdEfGhIjKlMnOpQrStUvWxYz_09 "))
        assertEquals(null, HtmlGenerator.sanitizeDriveFileId("bad/id?x=1"))
        assertEquals(null, HtmlGenerator.sanitizeDriveFileId("../etc/passwd"))
    }

    @Test
    fun generatesIndexHtmlWithLinksAndPreviews() {
        val lastMsg = CapturedMessage(
            id = "id1",
            groupName = "Family Chat",
            senderName = "אמא",
            messageText = "נפגשים בערב",
            timestamp = 1_700_000_000_000L,
            sourcePackage = "com.whatsapp"
        )
        val groups = listOf(
            TrackedGroupSummary(
                name = "Family Chat",
                folderName = "Family Chat",
                messageCount = 3,
                lastMessage = lastMsg,
                driveLink = "https://drive.google.com/file/d/family_msgs_123/view"
            ),
            TrackedGroupSummary(
                name = "Work",
                folderName = "Work",
                messageCount = 0,
                lastMessage = null
            )
        )

        val localHtml = HtmlGenerator.generateIndexHtml(groups, ZoneOffset.UTC, forDrive = false)

        // Pure lightweight group hub: zero embedded .chat-panel sections
        assertFalse(localHtml.contains(".chat-panel"))
        assertFalse(localHtml.contains("<section id=\"chat-"))
        assertFalse(localHtml.contains("#chat-0"))
        assertTrue(localHtml.contains("href=\"Family%20Chat/messages.html\""))
        assertTrue(localHtml.contains("href=\"Work/messages.html\""))
        assertTrue(localHtml.contains("data-drive-path=\"Family Chat/messages.html\""))
        assertTrue(localHtml.contains("data-drive-path=\"Work/messages.html\""))
        assertFalse(localHtml.contains("https://drive.google.com/file/d/family_msgs_123/view"))
        assertFalse(localHtml.contains("data-theme="))
        assertTrue(localHtml.contains("width=device-width, initial-scale=1.0, viewport-fit=cover"))
        assertTrue(localHtml.contains("padding: max(12px, env(safe-area-inset-top)) max(14px, env(safe-area-inset-right)) 12px max(14px, env(safe-area-inset-left));"))
        assertTrue(localHtml.contains("padding: 14px max(14px, env(safe-area-inset-right)) max(28px, env(safe-area-inset-bottom)) max(14px, env(safe-area-inset-left));"))
        assertTrue(localHtml.contains("overflow-x: hidden;"))
        assertFalse(localHtml.contains("overflow-x: clip;"))
        assertTrue(localHtml.contains("touch-action: pan-y;"))
        assertTrue(localHtml.contains("-webkit-overflow-scrolling: touch;"))
        assertTrue(localHtml.contains("overscroll-behavior: none;"))
        assertTrue(localHtml.contains("overscroll-behavior-y: contain;"))
        assertTrue(localHtml.contains("id=\"index-scroll\""))
        assertTrue(localHtml.contains("@media (prefers-color-scheme: dark)"))
        assertTrue(localHtml.contains("3 today"))
        assertTrue(localHtml.contains("""<span class="badge" hidden></span>"""))
        assertFalse(localHtml.contains("0 today"))
        assertTrue(localHtml.contains("dir=\"auto\""))
        assertTrue(localHtml.contains("אמא:"))
        assertTrue(localHtml.contains("נפגשים בערב"))
        assertTrue(localHtml.contains("No messages captured yet"))
        assertTrue(localHtml.contains("--bg: #f5f5f7;"))
        assertTrue(localHtml.contains("--bg: #121212;"))

        val driveHtml = HtmlGenerator.generateIndexHtml(groups, ZoneOffset.UTC, forDrive = true)
        assertTrue(driveHtml.contains("href=\"https://drive.google.com/file/d/family_msgs_123/view\""))
        assertTrue(driveHtml.contains("data-drive-path=\"Family Chat/messages.html\""))
        assertFalse(driveHtml.contains("href=\"Work/messages.html\""))
        assertTrue(driveHtml.contains("href=\"#\" target=\"_top\" rel=\"noopener\" data-drive-path=\"Work/messages.html\""))
    }

    @Test
    fun generatesGroupMessagesHtmlWithRtlAutoBackLinkAndEscaping() {
        val messages = listOf(
            CapturedMessage(
                id = "2",
                groupName = "משפחה",
                senderName = "דני",
                messageText = "שלום <script>alert(1)</script>\nשורה 2",
                timestamp = 1_700_000_060_000L,
                sourcePackage = "com.whatsapp"
            ),
            CapturedMessage(
                id = "1",
                groupName = "משפחה",
                senderName = "Dana",
                messageText = "Hello first!",
                timestamp = 1_700_000_000_000L,
                sourcePackage = "com.whatsapp"
            )
        )

        val targetDay = Instant.ofEpochMilli(1_700_000_000_000L).atZone(ZoneOffset.UTC).toLocalDate()
        val html = HtmlGenerator.generateGroupMessagesHtml("משפחה", messages, ZoneOffset.UTC, targetDate = targetDay)

        assertTrue(html.contains("href=\"../index.html\""))
        assertTrue(html.contains("class=\"sticky-header\""))
        assertTrue(html.contains("dir=\"auto\""))
        assertTrue(html.contains("2 today"))
        assertTrue(html.contains("scrollToTop"))
        assertFalse(html.contains("<script>alert(1)</script>"))
        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;<br>שורה 2"))
        // Newest-first: newer ("דני") appears before older ("Hello first!")
        assertTrue(html.indexOf("דני") in 0 until html.indexOf("Hello first!"))
    }

    @Test
    fun rendersPerGroupMediaCategoriesAndSelfStylingInMessagesHtml() {
        val messages = listOf(
            CapturedMessage(
                id = "m1",
                groupName = "Family Chat",
                senderName = "~David",
                messageText = "Check this photo & video",
                timestamp = 1_700_000_000_000L,
                sourcePackage = "com.whatsapp",
                isFromSelf = false,
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.IMAGES,
                        relativePath = "Images/IMG 1.jpg",
                        mimeType = "image/jpeg",
                        fileName = "IMG 1.jpg",
                        thumbnailDataUri = "data:image/jpeg;base64,SU1HMQ=="
                    ),
                    MediaAttachment(
                        category = MediaCategory.VIDEOS,
                        relativePath = "Videos/VID_1.mp4",
                        mimeType = "video/mp4",
                        fileName = "VID_1.mp4"
                    )
                )
            ),
            CapturedMessage(
                id = "m2",
                groupName = "Family Chat",
                senderName = "You",
                messageText = "[Voicemail]",
                timestamp = 1_700_000_010_000L,
                sourcePackage = "com.whatsapp",
                isFromSelf = true,
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.VOICEMAILS,
                        relativePath = "Voicemails/PTT-20261114.opus",
                        mimeType = "audio/ogg",
                        fileName = "PTT-20261114.opus"
                    )
                )
            )
        )

        val html = HtmlGenerator.generateGroupMessagesHtml("Family Chat", messages, ZoneOffset.UTC)

        assertTrue(html.contains(">~ David<"))
        assertTrue(html.contains("Check this photo &amp; video"))
        assertFalse(html.contains("<div class=\"message-body\" dir=\"auto\">[Voicemail]</div>"))
        assertTrue(html.contains("data-group-folder=\"Family Chat\""))
        assertTrue(html.contains("data:image/jpeg;base64,SU1HMQ=="))
        assertTrue(html.contains("<a class=\"media-thumb-link\" data-drive-path=\"Family Chat/Images/IMG 1.jpg\" data-group-folder=\"Family Chat\" data-local-path=\"Images/IMG 1.jpg\" data-media-kind=\"images\" href=\"Images/IMG%201.jpg\">"))
        assertTrue(html.contains("<img class=\"media-thumb-img\" src=\"data:image/jpeg;base64,SU1HMQ==\""))
        assertFalse(html.contains("class=\"media-overlay"))
        assertFalse(html.contains("class=\"overlay-open-drive\""))
        assertFalse(html.contains("Tap to open"))
        assertFalse(html.contains("https://drive.google.com/drive/search"))
        assertFalse(html.contains("data-local-path=\"Images/IMG 1.jpg\" data-group-folder=\"Family Chat\" data-drive-path=\"Family Chat/Images/IMG 1.jpg\">Open File"))
        assertFalse(html.contains("data-drive-path=\"Family Chat/Images\">File Location"))
        assertTrue(html.contains("<a class=\"media-btn\" href=\"Videos/VID_1.mp4\" data-local-path=\"Videos/VID_1.mp4\" data-group-folder=\"Family Chat\" data-drive-path=\"Family Chat/Videos/VID_1.mp4\" data-media-kind=\"videos\">Open File</a>"))
        assertTrue(html.contains("<a class=\"media-folder-btn\" href=\"Videos/\" data-local-path=\"Videos\" data-group-folder=\"Family Chat\" data-drive-path=\"Family Chat/Videos\">File Location</a>"))
        assertTrue(html.contains("class=\"wa-voice-card\""))
        assertTrue(html.contains("<a class=\"media-btn wa-voice-play-btn\" href=\"Voicemails/PTT-20261114.opus\" data-local-path=\"Voicemails/PTT-20261114.opus\" data-group-folder=\"Family Chat\" data-drive-path=\"Family Chat/Voicemails/PTT-20261114.opus\" data-media-kind=\"voicemails\""))
        assertTrue(html.contains("class=\"wa-voice-wave\""))
        assertFalse(html.contains("data-drive-path=\"Family Chat/Voicemails\">File Location"))
        assertTrue(html.contains("unicode-bidi: plaintext;"))
        assertTrue(html.contains("html.in-app-webview .sticky-header"))
        assertTrue(html.contains("html.in-app-webview .back-link"))
        assertTrue(html.contains("display: none !important;"))
        assertTrue(html.contains("class=\"sticky-header\""))
        assertTrue(html.contains("class=\"back-link\" href=\"../index.html\""))
        assertFalse(html.contains("setTimeout(scrollInitialPosition"))
        assertFalse(html.contains("Open in Google Drive"))
        assertFalse(html.contains("<video"))
        assertFalse(html.contains("<audio"))
        assertFalse(html.contains("src=\"Images/"))
        assertTrue(html.contains("class=\"message-card self\""))
    }

    @Test
    fun groupsMessagesByDayWithDdMmYyPillsAndEmbedsSelfContainedJsonInIndexHtml() {
        val day1Ts = 1_700_000_000_000L // 2023-11-14 22:13:20 UTC -> 14.11.23, 22:13
        val day2Ts = 1_700_050_000_000L // 2023-11-15 12:06:40 UTC -> 15.11.23, 12:06

        val m1 = CapturedMessage(
            id = "d1",
            groupName = "Family Chat",
            senderName = "~Mom",
            messageText = "Test </script> escape",
            timestamp = day1Ts,
            sourcePackage = "com.whatsapp",
            isFromSelf = false
        )
        val m2 = CapturedMessage(
            id = "d2",
            groupName = "Family Chat",
            senderName = "You",
            messageText = "Morning!",
            timestamp = day2Ts,
            sourcePackage = "com.whatsapp",
            isFromSelf = true
        )

        val messagesHtml = HtmlGenerator.generateGroupMessagesHtml("Family Chat", listOf(m1, m2), ZoneOffset.UTC)
        assertTrue(messagesHtml.contains("<div class=\"date-divider\"><span>14.11.23</span></div>"))
        assertTrue(messagesHtml.contains("<div class=\"date-divider\"><span>15.11.23</span></div>"))
        assertTrue(messagesHtml.contains("<time class=\"timestamp\">22:13</time>"))
        assertTrue(messagesHtml.contains("<time class=\"timestamp\">12:06</time>"))
        assertTrue(messagesHtml.contains("&lt;/script&gt;"))

        val summaries = listOf(
            TrackedGroupSummary(
                name = "Family Chat",
                folderName = "Family Chat",
                messageCount = 2,
                lastMessage = m2
            )
        )
        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = summaries,
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf("Family Chat" to listOf(m1, m2))
        )
        assertFalse(indexHtml.contains("<section id=\"chat-"))
        assertTrue(indexHtml.contains("href=\"Family%20Chat/messages.html\""))
        assertTrue(indexHtml.contains("data-drive-path=\"Family Chat/messages.html\""))
        assertTrue(indexHtml.contains("15.11.23 12:06"))
        assertFalse(indexHtml.contains("id=\"wa-archive-data\""))
        assertFalse(indexHtml.contains("Test &lt;/script&gt; escape"))
    }

    @Test
    fun generatesDriveHtmlWithMediaCardsNoBase64ThumbnailsAndTestMessageFiltering() {
        val realMsg = CapturedMessage(
            id = "m_real",
            groupName = "Family Chat",
            senderName = "Mom",
            messageText = "Check this out",
            timestamp = 1_700_000_000_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(MediaCategory.IMAGES, "Images/photo.jpg", "image/jpeg", "photo.jpg"),
                MediaAttachment(MediaCategory.VIDEOS, "Videos/clip.mp4", "video/mp4", "clip.mp4"),
                MediaAttachment(MediaCategory.VOICEMAILS, "Voicemails/voice.opus", "audio/ogg", "voice.opus"),
                MediaAttachment(MediaCategory.DOCUMENTS, "Documents/doc.pdf", "application/pdf", "doc.pdf")
            )
        )
        val test1 = CapturedMessage(
            id = "t1",
            groupName = "Family Chat",
            senderName = "~Test Sender",
            messageText = "Hello",
            timestamp = 1_700_000_001_000L,
            sourcePackage = "com.whatsapp"
        )
        val test2 = CapturedMessage(
            id = "t2",
            groupName = "Family Chat",
            senderName = "Someone",
            messageText = "Test detection message #1",
            timestamp = 1_700_000_002_000L,
            sourcePackage = "com.whatsapp"
        )
        val test3 = CapturedMessage(
            id = "t3",
            groupName = "Family Chat",
            senderName = "You",
            messageText = "Reply from You (own message test)",
            timestamp = 1_700_000_003_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true
        )
        val allMsgs = listOf(realMsg, test1, test2, test3)
        val summaries = listOf(
            TrackedGroupSummary(
                name = "Family Chat",
                folderName = "Family Chat",
                messageCount = 4,
                lastMessage = test3,
                driveLink = "https://drive.google.com/file/d/drive_id_999/view"
            )
        )
        val provider: (String, MediaAttachment) -> String? = { _, att ->
            if (att.category == MediaCategory.IMAGES) "data:image/jpeg;base64,QUJD" else null
        }

        val testTargetDay = Instant.ofEpochMilli(realMsg.timestamp).atZone(ZoneOffset.UTC).toLocalDate()
        val driveIndexHtml = HtmlGenerator.generateIndexHtml(
            groups = summaries,
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf("Family Chat" to allMsgs),
            forDrive = true,
            imageDataUriProvider = provider,
            targetDate = testTargetDay
        )
        assertFalse(driveIndexHtml.contains("<section id=\"chat-"))
        assertTrue(driveIndexHtml.contains("href=\"https://drive.google.com/file/d/drive_id_999/view\""))
        assertTrue(driveIndexHtml.contains("data-drive-path=\"Family Chat/messages.html\""))
        assertFalse(driveIndexHtml.contains("data:image/jpeg;base64,QUJD"))
        assertFalse(driveIndexHtml.contains("~Test Sender"))
        assertFalse(driveIndexHtml.contains("Test detection message"))
        assertFalse(driveIndexHtml.contains("own message test"))
        assertTrue(driveIndexHtml.contains("1 today"))
        assertTrue(driveIndexHtml.contains("Check this out"))

        val driveGroupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family Chat",
            messages = allMsgs,
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = "Family Chat",
            imageDataUriProvider = provider,
            targetDate = testTargetDay
        )
        // Mobile Google Drive iframe viewport & CSS rules
        assertTrue(driveIndexHtml.contains("width=device-width, initial-scale=1.0, viewport-fit=cover"))
        assertTrue(driveGroupHtml.contains("width=device-width, initial-scale=1.0, viewport-fit=cover"))
        assertTrue(driveIndexHtml.contains("-webkit-text-size-adjust: 100%"))
        assertTrue(driveGroupHtml.contains("-webkit-text-size-adjust: 100%"))
        assertTrue(driveIndexHtml.contains("overflow-x: hidden;"))
        assertTrue(driveGroupHtml.contains("overflow-y: auto;"))
        assertTrue(driveGroupHtml.contains("overflow-x: hidden;"))
        assertFalse(driveIndexHtml.contains("overflow-x: clip;"))
        assertFalse(driveGroupHtml.contains("overflow-x: clip;"))
        assertTrue(driveIndexHtml.contains("touch-action: pan-y;"))
        assertTrue(driveGroupHtml.contains("touch-action: pan-y;"))
        assertTrue(driveIndexHtml.contains("-webkit-overflow-scrolling: touch;"))
        assertTrue(driveGroupHtml.contains("-webkit-overflow-scrolling: touch;"))
        assertTrue(driveIndexHtml.contains("overscroll-behavior-y: contain;"))
        assertTrue(driveIndexHtml.contains("overscroll-behavior: none;"))
        assertTrue(driveGroupHtml.contains("overscroll-behavior-y: contain;"))

        assertTrue(driveGroupHtml.contains("drive-badge"))
        assertTrue(driveGroupHtml.contains("data-drive-path=\"index.html\""))
        assertFalse(driveGroupHtml.contains("href=\"../index.html\""))
        assertTrue(driveGroupHtml.contains("data-group-folder=\"Family Chat\""))

        // Inline compressed thumbnail for images (no Open File / File Location buttons) and external Drive targets use _blank
        assertTrue(driveGroupHtml.contains("<a class=\"media-thumb-link\" data-drive-path=\"Family Chat/Images/photo.jpg\" data-group-folder=\"Family Chat\" data-local-path=\"Images/photo.jpg\" data-media-kind=\"images\" href=\"#\" target=\"_blank\" rel=\"noopener noreferrer\">"))
        assertTrue(driveGroupHtml.contains("<img class=\"media-thumb-img\" src=\"data:image/jpeg;base64,QUJD\""))
        assertFalse(driveGroupHtml.contains("data-local-path=\"Images/photo.jpg\" data-group-folder=\"Family Chat\" data-drive-path=\"Family Chat/Images/photo.jpg\" data-media-kind=\"images\">Open File"))
        assertFalse(driveGroupHtml.contains("data-drive-path=\"Family Chat/Images\">File Location"))
        assertFalse(driveGroupHtml.contains("class=\"media-overlay"))
        assertFalse(driveGroupHtml.contains("overlay-close"))
        assertFalse(driveGroupHtml.contains("overlay-open-drive"))
        assertFalse(driveGroupHtml.contains("Tap to open"))
        assertFalse(driveGroupHtml.contains("https://drive.google.com/drive/search"))
        assertFalse(driveGroupHtml.contains("src=\"Images/"))
        assertFalse(driveGroupHtml.contains("href=\"Images/"))
        assertFalse(driveGroupHtml.contains("href=\"Documents/"))

        // Video/Document media items keep Open File + File Location pill buttons, while Voicemails use sleek WhatsApp-style voice cards without File Location
        assertTrue(driveGroupHtml.contains("<a class=\"media-btn\" href=\"#\" target=\"_blank\" rel=\"noopener noreferrer\" data-local-path=\"Videos/clip.mp4\" data-group-folder=\"Family Chat\" data-drive-path=\"Family Chat/Videos/clip.mp4\" data-media-kind=\"videos\">Open File</a>"))
        assertTrue(driveGroupHtml.contains("<a class=\"media-folder-btn\" href=\"#\" target=\"_blank\" rel=\"noopener noreferrer\" data-local-path=\"Videos\" data-group-folder=\"Family Chat\" data-drive-path=\"Family Chat/Videos\">File Location</a>"))
        assertTrue(driveGroupHtml.contains("class=\"wa-voice-card\""))
        assertTrue(driveGroupHtml.contains("<a class=\"media-btn wa-voice-play-btn\" href=\"#\" target=\"_blank\" rel=\"noopener noreferrer\" data-local-path=\"Voicemails/voice.opus\" data-group-folder=\"Family Chat\" data-drive-path=\"Family Chat/Voicemails/voice.opus\" data-media-kind=\"voicemails\""))
        assertFalse(driveGroupHtml.contains("data-drive-path=\"Family Chat/Voicemails\">File Location"))
        assertTrue(driveGroupHtml.contains("<a class=\"media-btn\" href=\"#\" target=\"_blank\" rel=\"noopener noreferrer\" data-local-path=\"Documents/doc.pdf\" data-group-folder=\"Family Chat\" data-drive-path=\"Family Chat/Documents/doc.pdf\" data-media-kind=\"documents\">Open File</a>"))
        assertTrue(driveGroupHtml.contains("<a class=\"media-folder-btn\" href=\"#\" target=\"_blank\" rel=\"noopener noreferrer\" data-local-path=\"Documents\" data-group-folder=\"Family Chat\" data-drive-path=\"Family Chat/Documents\">File Location</a>"))

        val localGroupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family Chat",
            messages = allMsgs,
            zoneId = ZoneOffset.UTC,
            forDrive = false,
            groupFolderName = "Family Chat",
            imageDataUriProvider = provider,
            targetDate = testTargetDay
        )
        assertTrue(localGroupHtml.contains("<a class=\"media-thumb-link\" data-drive-path=\"Family Chat/Images/photo.jpg\" data-group-folder=\"Family Chat\" data-local-path=\"Images/photo.jpg\" data-media-kind=\"images\" href=\"Images/photo.jpg\">"))
        assertTrue(localGroupHtml.contains("<a class=\"media-btn\" href=\"Documents/doc.pdf\""))
        assertTrue(localGroupHtml.contains("<a class=\"media-folder-btn\" href=\"Documents/\""))

        assertEquals("#", HtmlGenerator.buildDriveSearchUrl("messages.html"))
        assertEquals("#", HtmlGenerator.buildDriveSearchUrl("messages"))
        assertFalse(driveGroupHtml.contains("Open in Google Drive"))
        assertFalse(driveGroupHtml.contains("<video"))
        assertFalse(driveGroupHtml.contains("<audio"))
        assertFalse(driveGroupHtml.contains("~Test Sender"))
        assertFalse(driveGroupHtml.contains("Test detection message"))
        assertFalse(driveGroupHtml.contains("own message test"))
        assertTrue(driveGroupHtml.contains("1 today"))
    }

    @Test
    fun handlesSpecialCharacterGroupNamesDisplayNameRenamingAndThemeColors() {
        assertEquals("תנ_ך", HtmlGenerator.sanitizeFolderName("תנ\"ך"))
        assertEquals("תנ_ך", HtmlGenerator.sanitizeFolderName("תנ״ך"))

        val msg = CapturedMessage(
            id = "m1",
            groupName = "קבוצת תנ\"ך - כיתה א'",
            senderName = "המורה",
            messageText = "מחר נפגשים לשיעור תנ\"ך",
            timestamp = 1_700_000_000_000L,
            sourcePackage = "com.whatsapp"
        )
        val summary = TrackedGroupSummary(
            name = "תנ\"ך",
            folderName = "קבוצת תנ_ך - כיתה א_",
            messageCount = 1,
            lastMessage = msg,
            whatsappTitle = "קבוצת תנ\"ך - כיתה א'",
            displayName = "תנ\"ך"
        )
        val customTheme = HtmlThemeColors(lightBg = "#112233", darkBg = "#445566")
        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(summary),
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf("קבוצת תנ\"ך - כיתה א'" to listOf(msg)),
            themeColors = customTheme
        )
        assertTrue(indexHtml.contains("תנ&quot;ך"))
        assertTrue(indexHtml.contains("מחר נפגשים לשיעור"))
        assertTrue(indexHtml.contains("--bg: #112233;"))
        assertTrue(indexHtml.contains("--bg: #445566;"))
    }

    @Test
    fun verifiesLeftRightMessageAlignmentAndAutoScrollToBottomInBothHtmlViews() {
        val incoming = CapturedMessage(
            id = "in1",
            groupName = "Family Chat",
            senderName = "Mom",
            messageText = "Incoming on left",
            timestamp = 1_700_000_000_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = false
        )
        val outgoingBySenderName = CapturedMessage(
            id = "out1",
            groupName = "Family Chat",
            senderName = "You",
            messageText = "Outgoing on right",
            timestamp = 1_700_000_060_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = false
        )
        val msgs = listOf(incoming, outgoingBySenderName)
        val summary = TrackedGroupSummary(
            name = "Family Chat",
            folderName = "Family Chat",
            messageCount = 2,
            lastMessage = outgoingBySenderName
        )

        val messagesHtml = HtmlGenerator.generateGroupMessagesHtml("Family Chat", msgs, ZoneOffset.UTC)
        assertTrue(messagesHtml.contains("direction: ltr;"))
        assertTrue(messagesHtml.contains("align-self: flex-start;"))
        assertTrue(messagesHtml.contains("align-self: flex-end;"))
        assertTrue(messagesHtml.contains("align-self: center;"))
        assertTrue(messagesHtml.contains("<div class=\"date-divider\"><span>14.11.23</span></div>"))
        assertTrue(messagesHtml.contains("<article class=\"message-card\""))
        assertTrue(messagesHtml.contains("<article class=\"message-card self\""))
        assertTrue(messagesHtml.contains("scrollToTop"))

        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(summary),
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf("Family Chat" to msgs)
        )
        assertTrue(indexHtml.contains("href=\"Family%20Chat/messages.html\""))
        assertTrue(indexHtml.contains("data-drive-path=\"Family Chat/messages.html\""))
        assertTrue(indexHtml.contains("Outgoing on right"))
        assertFalse(indexHtml.contains(".chat-panel"))
    }

    @Test
    fun filtersLeakedUiSystemAndMemberListMessagesFromHtml() {
        val baseTime = 1_700_000_000_000L
        val messages = listOf(
            CapturedMessage(
                id = "leak-1",
                groupName = "Mom",
                senderName = "Mom",
                messageText = "Recent chats",
                timestamp = baseTime,
                sourcePackage = "com.whatsapp"
            ),
            CapturedMessage(
                id = "leak-2",
                groupName = "Mom",
                senderName = "Available",
                messageText = "Available",
                timestamp = baseTime + 1_000,
                sourcePackage = "com.whatsapp"
            ),
            CapturedMessage(
                id = "leak-3",
                groupName = "Mom",
                senderName = "Mom",
                messageText = "online",
                timestamp = baseTime + 2_000,
                sourcePackage = "com.whatsapp"
            ),
            CapturedMessage(
                id = "leak-4",
                groupName = "Mom",
                senderName = "Mom",
                messageText = "typing...",
                timestamp = baseTime + 3_000,
                sourcePackage = "com.whatsapp"
            ),
            CapturedMessage(
                id = "leak-5",
                groupName = "Mom",
                senderName = "Mom",
                messageText = "מחובר/ת",
                timestamp = baseTime + 4_000,
                sourcePackage = "com.whatsapp"
            ),
            CapturedMessage(
                id = "leak-6",
                groupName = "Mom",
                senderName = "Mom",
                messageText = "מקליד/ה",
                timestamp = baseTime + 5_000,
                sourcePackage = "com.whatsapp"
            ),
            CapturedMessage(
                id = "leak-7",
                groupName = "Mom",
                senderName = "Mom",
                messageText = "Sam, Pat, You",
                timestamp = baseTime + 6_000,
                sourcePackage = "com.whatsapp"
            ),
            CapturedMessage(
                id = "leak-8",
                groupName = "Mom",
                senderName = "Mom",
                messageText = "Alex, Sam, Pat... You, 16 others",
                timestamp = baseTime + 7_000,
                sourcePackage = "com.whatsapp"
            ),
            CapturedMessage(
                id = "real-1",
                groupName = "Mom",
                senderName = "Mom",
                messageText = "On my way home",
                timestamp = baseTime + 8_000,
                sourcePackage = "com.whatsapp"
            ),
            CapturedMessage(
                id = "real-media",
                groupName = "Mom",
                senderName = "You",
                messageText = "",
                timestamp = baseTime + 9_000,
                sourcePackage = "com.whatsapp",
                isFromSelf = true,
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.IMAGES,
                        fileName = "IMG-20261115.jpg",
                        relativePath = "Mom/Images/IMG-20261115.jpg",
                        mimeType = "image/jpeg"
                    )
                )
            )
        )
        val summary = TrackedGroupSummary(
            name = "Mom",
            displayName = "Mom",
            folderName = "Mom",
            messageCount = 2,
            lastMessage = messages.last()
        )

        val testDay = Instant.ofEpochMilli(messages.first().timestamp).atZone(ZoneOffset.UTC).toLocalDate()
        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Mom",
            messages = messages,
            zoneId = ZoneOffset.UTC,
            targetDate = testDay
        )
        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(summary),
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf("Mom" to messages),
            targetDate = testDay
        )

        listOf(groupHtml, indexHtml).forEach { html ->
            assertFalse(html.contains("Recent chats"))
            assertFalse(html.contains(">Available<"))
            assertFalse(html.contains(">online<"))
            assertFalse(html.contains("typing..."))
            assertFalse(html.contains("מחובר/ת"))
            assertFalse(html.contains("מקליד/ה"))
            assertFalse(html.contains("Sam, Pat, You"))
            assertFalse(html.contains("16 others"))
        }
        assertTrue(groupHtml.contains("On my way home"))
        assertTrue(groupHtml.contains("IMG-20261115.jpg"))
        assertTrue(indexHtml.contains("2 today"))
        assertTrue(indexHtml.contains(">Photo<") || indexHtml.contains("Photo"))
        assertFalse(indexHtml.contains("&#128247;"))
    }

    @Test
    fun deduplicatesStoredDuplicatesWithin30MinutesAndRendersAllMediaCategoriesAsDriveLinks() {
        val ts0809 = 1_700_035_740_000L // 2023-11-15 08:09:00 UTC
        val ts0816 = ts0809 + 7 * 60_000L // 08:16:00 UTC

        val m1 = CapturedMessage(
            id = "dup1",
            groupName = "Work",
            senderName = "Dana",
            messageText = "report.docx (1 page)",
            timestamp = ts0809,
            sourcePackage = "com.whatsapp"
        )
        val m2 = CapturedMessage(
            id = "dup2",
            groupName = "Work",
            senderName = "Dana",
            messageText = "📄   report.docx",
            timestamp = ts0816,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.DOCUMENTS,
                    relativePath = "Documents/report.docx",
                    mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    fileName = "report.docx"
                ),
                MediaAttachment(
                    category = MediaCategory.AUDIO,
                    relativePath = "Audio/clip.mp3",
                    mimeType = "audio/mpeg",
                    fileName = "clip.mp3"
                ),
                MediaAttachment(
                    category = MediaCategory.STICKERS,
                    relativePath = "Stickers/stk.webp",
                    mimeType = "image/webp",
                    fileName = "stk.webp"
                )
            )
        )
        val summary = TrackedGroupSummary(
            name = "Work",
            displayName = "Work",
            folderName = "Work",
            messageCount = 2,
            lastMessage = m2
        )

        val workDay = Instant.ofEpochMilli(ts0809).atZone(ZoneOffset.UTC).toLocalDate()
        val groupHtml = HtmlGenerator.generateGroupMessagesHtml("Work", listOf(m1, m2), ZoneOffset.UTC, targetDate = workDay)
        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(summary),
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf("Work" to listOf(m1, m2)),
            targetDate = workDay
        )

        assertTrue(groupHtml.contains("1 today"))
        assertTrue(groupHtml.contains("<time class=\"timestamp\">08:09</time>"))
        assertFalse(groupHtml.contains("<time class=\"timestamp\">08:16</time>"))
        assertFalse(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">report.docx (1 page)</div>"))
        assertTrue(groupHtml.contains("href=\"Documents/report.docx\""))
        assertTrue(groupHtml.contains("href=\"Documents/\""))
        assertTrue(groupHtml.contains("href=\"Audio/clip.mp3\""))
        assertTrue(groupHtml.contains("class=\"wa-voice-card\""))
        assertFalse(groupHtml.contains("href=\"Audio/\""))
        assertTrue(groupHtml.contains("href=\"Stickers/stk.webp\""))
        assertTrue(groupHtml.contains("href=\"Stickers/\""))
        assertTrue(groupHtml.contains("data-drive-path=\"Work/Documents/report.docx\""))
        assertTrue(groupHtml.contains("data-drive-path=\"Work/Documents\""))
        assertTrue(groupHtml.contains("Open File"))
        assertTrue(groupHtml.contains("File Location"))

        assertTrue(indexHtml.contains("1 today"))
        assertTrue(indexHtml.contains("report.docx"))
        assertFalse(indexHtml.contains("&#128196;"))
        assertFalse(indexHtml.contains("(1 page)"))
        assertTrue(indexHtml.contains("data-drive-path=\"Work/messages.html\""))
    }

    @Test
    fun embedsAttachmentThumbnailDataUriDirectlyAndHidesPlaceholderMediaText() {
        val ts = 1_700_060_000_000L
        val messages = listOf(
            CapturedMessage(
                id = "img1",
                groupName = "Photos",
                senderName = "Noa",
                messageText = "📷 Photo",
                timestamp = ts,
                sourcePackage = "com.whatsapp",
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.IMAGES,
                        relativePath = "Images/pic.jpg",
                        mimeType = "image/jpeg",
                        fileName = "pic.jpg",
                        thumbnailDataUri = "data:image/jpeg;base64,VEhVTUI="
                    )
                )
            ),
            CapturedMessage(
                id = "doc1",
                groupName = "Photos",
                senderName = "Noa",
                messageText = "Sent a document",
                timestamp = ts + 5_000L,
                sourcePackage = "com.whatsapp",
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.DOCUMENTS,
                        relativePath = "Documents/contract.pdf",
                        mimeType = "application/pdf",
                        fileName = "contract.pdf"
                    )
                )
            )
        )
        val summary = TrackedGroupSummary(
            name = "Photos",
            displayName = "Photos",
            folderName = "Photos",
            messageCount = 2,
            lastMessage = messages.last()
        )

        val driveIndexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(summary),
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf("Photos" to messages),
            forDrive = true
        )
        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Photos",
            messages = messages,
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = "Photos"
        )

        assertFalse(driveIndexHtml.contains("data:image/"))
        assertFalse(driveIndexHtml.contains("VEhVTUI="))
        assertTrue(groupHtml.contains("<a class=\"media-thumb-link\" data-drive-path=\"Photos/Images/pic.jpg\" data-group-folder=\"Photos\" data-local-path=\"Images/pic.jpg\" data-media-kind=\"images\" href=\"#\" target=\"_blank\" rel=\"noopener noreferrer\">"))
        assertTrue(groupHtml.contains("<img class=\"media-thumb-img\" src=\"data:image/jpeg;base64,VEhVTUI=\""))
        assertFalse(groupHtml.contains("data-local-path=\"Images\""))
        assertTrue(groupHtml.contains("data-local-path=\"Documents/contract.pdf\""))
        assertTrue(groupHtml.contains("data-local-path=\"Documents\""))
        assertTrue(groupHtml.contains("data-drive-path=\"Photos/Images/pic.jpg\""))
        assertFalse(groupHtml.contains("data-drive-path=\"Photos/Images\""))
        assertTrue(groupHtml.contains("data-drive-path=\"Photos/Documents/contract.pdf\""))
        assertTrue(groupHtml.contains("data-drive-path=\"Photos/Documents\""))
        assertTrue(groupHtml.contains(">PDF<"))
        assertFalse(groupHtml.contains("&#128196;"))
        assertTrue(groupHtml.contains("Open File"))
        assertTrue(groupHtml.contains("File Location"))
        assertFalse(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">📷 Photo</div>"))
        assertFalse(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">Sent a document</div>"))

        assertFalse(driveIndexHtml.contains("<section id=\"chat-"))
        assertTrue(driveIndexHtml.contains("data-drive-path=\"Photos/messages.html\""))
        assertTrue(driveIndexHtml.contains("contract.pdf"))
        assertFalse(driveIndexHtml.contains("&#128196;"))
        assertFalse(driveIndexHtml.contains("Sent a document"))
    }

    @Test
    fun alwaysSortsChronologicallyWithOldestAtTopAndNewestAtBottomAndScrollsToBottom() {
        val m1 = CapturedMessage(
            id = "m1",
            groupName = "Family",
            senderName = "Mom",
            messageText = "First chronological message",
            timestamp = 1_700_000_000_000L,
            sourcePackage = "com.whatsapp"
        )
        val m2 = CapturedMessage(
            id = "m2",
            groupName = "Family",
            senderName = "Dad",
            messageText = "Second middle message",
            timestamp = 1_700_000_060_000L,
            sourcePackage = "com.whatsapp"
        )
        val m3 = CapturedMessage(
            id = "m3",
            groupName = "Family",
            senderName = "You",
            messageText = "Third newest message",
            timestamp = 1_700_000_120_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true
        )
        val msgs = listOf(m1, m2, m3)
        val summary = TrackedGroupSummary(
            name = "Family",
            folderName = "Family",
            messageCount = 3,
            lastMessage = m3
        )

        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(summary),
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf("Family" to msgs)
        )
        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = msgs,
            zoneId = ZoneOffset.UTC
        )

        assertFalse(indexHtml.contains("data-sort-order"))
        assertFalse(indexHtml.contains("isNewestFirst"))
        assertFalse(groupHtml.contains("data-sort-order"))
        assertFalse(groupHtml.contains("isNewestFirst"))

        // Newest-first: newest message at top, oldest at bottom inside messages.html
        assertTrue(groupHtml.indexOf("Third newest message") < groupHtml.indexOf("Second middle message"))
        assertTrue(groupHtml.indexOf("Second middle message") < groupHtml.indexOf("First chronological message"))

        // Auto-scrolls to newest messages at top on initial load
        assertTrue(groupHtml.contains("scrollToTop"))

        // index.html is pure hub linking to Family/messages.html and previewing latest message
        assertFalse(indexHtml.contains("<section id=\"chat-"))
        assertTrue(indexHtml.contains("href=\"Family/messages.html\""))
        assertTrue(indexHtml.contains("data-drive-path=\"Family/messages.html\""))
        assertTrue(indexHtml.contains("Third newest message"))
    }

    @Test
    fun respectsCustomGroupOrderRepairsMojibakeAndFiltersCallBannersAndLegacyLeaks() {
        val ts0816 = 1_700_036_160_000L // 08:16 UTC
        val ts0900 = 1_700_038_800_000L // 09:00 UTC

        val momMessages = listOf(
            CapturedMessage(
                id = "call-1",
                groupName = "Mom",
                senderName = "Mom",
                messageText = "In call · Tap to return",
                timestamp = ts0816,
                sourcePackage = "com.whatsapp"
            ),
            CapturedMessage(
                id = "call-2",
                groupName = "Mom",
                senderName = "Mom",
                messageText = "In call Â· Tap to return",
                timestamp = ts0816 + 1_000L,
                sourcePackage = "com.whatsapp"
            ),
            CapturedMessage(
                id = "leak-memberlist",
                groupName = "Mom",
                senderName = "Sarah, Dana, You",
                messageText = "ð· Photo",
                timestamp = ts0816,
                sourcePackage = "com.whatsapp"
            ),
            CapturedMessage(
                id = "leak-typing",
                groupName = "Mom",
                senderName = "typing...",
                messageText = "ð· Photo",
                timestamp = ts0816,
                sourcePackage = "com.whatsapp"
            ),
            CapturedMessage(
                id = "leak-online",
                groupName = "Mom",
                senderName = "online",
                messageText = "מה קורה",
                timestamp = ts0816,
                sourcePackage = "com.whatsapp"
            ),
            CapturedMessage(
                id = "real-mom",
                groupName = "Mom",
                senderName = "Mom",
                messageText = "Good morning ðŸ˜˜",
                timestamp = ts0900,
                sourcePackage = "com.whatsapp"
            )
        )

        val subjectMsg = CapturedMessage(
            id = "sh-1",
            groupName = "תנ\"ך",
            senderName = "המורה",
            messageText = "ð תנ\"ך (יחידה 2) סיכום (2).docx (1 page)",
            timestamp = ts0900,
            sourcePackage = "com.whatsapp"
        )

        val groups = listOf(
            TrackedGroupSummary(
                name = "Mom",
                displayName = "Mom",
                folderName = "Mom",
                messageCount = momMessages.size,
                lastMessage = momMessages.last(),
                whatsappTitle = "Mom",
                orderIndex = 2
            ),
            TrackedGroupSummary(
                name = "תנ\"ך",
                displayName = "תנ\"ך",
                folderName = "תנ_ך",
                messageCount = 1,
                lastMessage = subjectMsg,
                whatsappTitle = "תנ\"ך",
                orderIndex = 0
            )
        )

        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = groups,
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf(
                "Mom" to momMessages,
                "תנ\"ך" to listOf(subjectMsg)
            ),
            forDrive = true
        )

        // Group with orderIndex = 0 ("תנ\"ך") is rendered before orderIndex = 2 ("Mom")
        val menuSection = indexHtml.substringAfter("<div id=\"index-view\">")
        assertTrue(menuSection.indexOf("תנ&quot;ך") < menuSection.indexOf(">Mom<"))
        assertFalse(indexHtml.contains("href=\"%D7%AA%D7%A0_%D7%9A/messages.html\""))
        assertTrue(indexHtml.contains("href=\"#\" target=\"_top\" rel=\"noopener\" data-drive-path=\"תנ_ך/messages.html\""))
        assertFalse(indexHtml.contains("href=\"Mom/messages.html\""))
        assertTrue(indexHtml.contains("href=\"#\" target=\"_top\" rel=\"noopener\" data-drive-path=\"Mom/messages.html\""))
        assertFalse(indexHtml.contains("<section id=\"chat-"))

        val localIndexHtml = HtmlGenerator.generateIndexHtml(
            groups = groups,
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf(
                "Mom" to momMessages,
                "תנ\"ך" to listOf(subjectMsg)
            ),
            forDrive = false
        )
        assertTrue(localIndexHtml.contains("href=\"%D7%AA%D7%A0_%D7%9A/messages.html\""))
        assertTrue(localIndexHtml.contains("href=\"Mom/messages.html\""))

        // Call banners and leaked UI status rows in Mom are excluded (Mom keeps only the 1 real message)
        assertFalse(indexHtml.contains("In call"))
        assertFalse(indexHtml.contains("Tap to return"))
        assertFalse(indexHtml.contains("Sarah, Dana, You"))
        assertFalse(indexHtml.contains(">typing...<"))
        assertFalse(indexHtml.contains(">online<"))

        // Mojibake is repaired, user emojis survive safely, synthetic document emojis are omitted, and document preview strips "(1 page)"
        assertFalse(indexHtml.contains("ðŸ˜˜"))
        assertFalse(indexHtml.contains("ð·"))
        assertTrue(indexHtml.contains("Good morning &#128536;"))
        assertTrue(indexHtml.contains("תנ&quot;ך (יחידה 2) סיכום (2).docx"))
        assertFalse(indexHtml.contains("&#128196;"))
        assertFalse(indexHtml.contains("(1 page)"))
    }

    @Test
    fun driveLinkerScriptContainsExpectedEntryPointAndSafetyGuards() {
        assertEquals("WADriveSync_Linker.gs", DriveLinkerScript.FILE_NAME)
        assertEquals("", DriveLinkerScript.DEFAULT_WEB_APP_URL)
        assertEquals("", DriveLinkerScript.buildGroupViewerUrl(DriveLinkerScript.DEFAULT_WEB_APP_URL, "Mom"))
        val sampleWebAppUrl = "https://script.google.com/macros/s/EXAMPLE_DEPLOYMENT_ID/exec"
        assertEquals(
            "$sampleWebAppUrl?group=Mom",
            DriveLinkerScript.buildGroupViewerUrl(sampleWebAppUrl, "Mom")
        )
        assertTrue(
            DriveLinkerScript.buildGroupViewerUrl(
                sampleWebAppUrl,
                "Family Chat"
            ).endsWith("?group=Family%20Chat")
        )
        val script = DriveLinkerScript.SCRIPT_CONTENT
        assertTrue(script.contains("var ROOT_WA_FOLDER_ID = '';"))
        assertTrue(script.contains("CacheService.getScriptCache()"))
        assertTrue(script.contains("PropertiesService.getScriptProperties()"))
        assertTrue(script.contains("GROUP_MAP_CACHE_TTL_SEC = 21600"))
        assertTrue(script.contains("HTML_PAGE_CACHE_TTL_SEC = 3600"))
        assertTrue(script.contains("google.script.run"))
        assertTrue(script.contains("action === 'links'"))
        assertTrue(script.contains("function doGet(e)"))
        assertTrue(script.contains("HtmlService.XFrameOptionsMode.ALLOWALL"))
        assertTrue(script.contains("params.group"))
        assertTrue(script.contains("function syncDriveLinks()"))
        assertTrue(script.contains("function linkWADriveSyncFiles()"))
        assertTrue(script.contains("function installWADriveSyncTrigger()"))
        assertTrue(script.contains(".everyMinutes(1)"))
        assertTrue(script.contains("data-drive-path"))
        assertTrue(script.contains("deleted groups"))
        assertTrue(script.contains("#media-"))
        assertTrue(script.contains("https://drive.google.com/drive/folders/"))
        assertTrue(script.contains("pathToUrl[groupName]"))
        assertTrue(script.contains("pathToUrl[subRelPath]"))
        assertTrue(script.contains("isTrashed()"))
        assertTrue(script.contains("replace(/^\\/+|\\/+$/g, '')"))
    }

    @Test
    fun hidesRedundantDocxMultilineAndDedupedPlaceholderText() {
        val ts = 1_700_070_000_000L
        val messages = listOf(
            CapturedMessage(
                id = "doc_multi",
                groupName = "Docs",
                senderName = "Noa",
                messageText = "ðŸ“„ annual_report.docx\n1 page • 24 KB • DOCX",
                timestamp = ts,
                sourcePackage = "com.whatsapp",
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.DOCUMENTS,
                        relativePath = "Documents/annual_report_1.docx",
                        mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                        fileName = "annual_report_1.docx"
                    )
                )
            ),
            CapturedMessage(
                id = "doc_hebrew_page",
                groupName = "Docs",
                senderName = "Dan",
                messageText = "syllabus.pdf (1 עמוד)",
                timestamp = ts + 5_000L,
                sourcePackage = "com.whatsapp",
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.DOCUMENTS,
                        relativePath = "Documents/syllabus.pdf",
                        mimeType = "application/pdf",
                        fileName = "syllabus.pdf"
                    )
                )
            )
        )
        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Docs",
            messages = messages,
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = "Docs"
        )
        assertFalse(groupHtml.contains("<div class=\"message-body\""))
        assertTrue(groupHtml.contains("annual_report_1.docx"))
        assertTrue(groupHtml.contains("syllabus.pdf"))
        assertTrue(groupHtml.contains("data-drive-path=\"Docs/Documents\""))
        assertTrue(groupHtml.contains("Open File"))
        assertTrue(groupHtml.contains("File Location"))
    }

    @Test
    fun appliesPerSenderPaletteColorsOnlyToSenderNamesAcrossLightAndDarkModes() {
        val ts = 1_700_080_000_000L
        val m1 = CapturedMessage(
            id = "sc-1",
            groupName = "Project Team",
            senderName = "Alice",
            messageText = "Morning team!",
            timestamp = ts,
            sourcePackage = "com.whatsapp"
        )
        val m2 = CapturedMessage(
            id = "sc-2",
            groupName = "Project Team",
            senderName = "~ Alice",
            messageText = "Updated slides",
            timestamp = ts + 10_000L,
            sourcePackage = "com.whatsapp"
        )
        val expectedHue = SenderColorPalette.hueForSender("Alice")
        val messagesHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Project Team",
            messages = listOf(m1, m2),
            zoneId = ZoneOffset.UTC
        )
        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(
                TrackedGroupSummary(
                    name = "Project Team",
                    folderName = "Project Team",
                    messageCount = 2,
                    lastMessage = m2
                )
            ),
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf("Project Team" to listOf(m1, m2))
        )

        listOf(messagesHtml, indexHtml).forEach { doc ->
            assertTrue(doc.contains("--sender-sat: 72%;"))
            assertTrue(doc.contains("--sender-light: 36%;"))
            assertTrue(doc.contains("--sender-sat: 75%;"))
            assertTrue(doc.contains("--sender-light: 72%;"))
            assertTrue(doc.contains("@media (prefers-color-scheme: light)"))
            assertTrue(doc.contains("@media (prefers-color-scheme: dark)"))
            assertTrue(doc.contains("hsl(var(--sender-hue, 214), var(--sender-sat, 72%), var(--sender-light, 36%))"))
            assertTrue(doc.contains("class=\"sender\" style=\"--sender-hue: $expectedHue\""))
        }
        assertTrue(messagesHtml.contains("<h1 dir=\"auto\">Project Team</h1>"))
        assertFalse(messagesHtml.contains("<h1 class=\"sender"))
        assertTrue(messagesHtml.contains(">~ Alice<"))
        assertTrue(indexHtml.contains(">~ Alice:<"))
        assertTrue(indexHtml.contains("<span class=\"group-title\" dir=\"auto\">Project Team</span>"))
        assertFalse(indexHtml.contains("group-title\" style=\"--sender-hue"))
    }

    @Test
    fun preservesCachedDriveUrlsAcrossDriveHtmlRegeneration() {
        val ts = 1_700_090_000_000L
        val msg = CapturedMessage(
            id = "drv-1",
            groupName = "Family",
            senderName = "Mom",
            messageText = "📷 Photo",
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    relativePath = "Images/IMG_99.jpg",
                    mimeType = "image/jpeg",
                    fileName = "IMG_99.jpg"
                )
            )
        )
        val unlinkedMsg = msg.copy(
            id = "drv-2",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.DOCUMENTS,
                    relativePath = "Documents/Unlinked.pdf",
                    mimeType = "application/pdf",
                    fileName = "Unlinked.pdf"
                )
            )
        )
        val cachedUrls = mapOf(
            "Family/messages.html" to "https://drive.google.com/file/d/MSG_LINK_1/view",
            "index.html" to "https://drive.google.com/file/d/INDEX_LINK_1/view",
            "Family/Images/IMG_99.jpg" to "https://drive.google.com/file/d/IMG_LINK_1/view",
            "Family/Images" to "https://drive.google.com/drive/folders/IMG_FOLDER_1"
        )

        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(
                TrackedGroupSummary(
                    name = "Family",
                    folderName = "Family",
                    messageCount = 2,
                    lastMessage = msg
                ),
                TrackedGroupSummary(
                    name = "Work",
                    folderName = "Work",
                    messageCount = 0,
                    lastMessage = null
                )
            ),
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf("Family" to listOf(msg, unlinkedMsg)),
            forDrive = true,
            driveUrlsByPath = cachedUrls
        )
        assertTrue(indexHtml.contains("href=\"https://drive.google.com/file/d/MSG_LINK_1/view\" target=\"_top\" rel=\"noopener\" data-drive-path=\"Family/messages.html\""))
        assertTrue(indexHtml.contains("href=\"#\" target=\"_top\" rel=\"noopener\" data-drive-path=\"Work/messages.html\""))

        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(msg, unlinkedMsg),
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = "Family",
            driveUrlsByPath = cachedUrls
        )
        assertTrue(groupHtml.contains("class=\"back-link\" href=\"https://drive.google.com/file/d/INDEX_LINK_1/view\" target=\"_top\" rel=\"noopener\" data-drive-path=\"index.html\""))
        assertTrue(groupHtml.contains("data-drive-path=\"Family/Images/IMG_99.jpg\" data-group-folder=\"Family\" data-local-path=\"Images/IMG_99.jpg\" data-media-kind=\"images\" href=\"https://drive.google.com/file/d/IMG_LINK_1/view\" target=\"_blank\" rel=\"noopener noreferrer\""))
        assertTrue(groupHtml.contains("href=\"#\" target=\"_blank\" rel=\"noopener noreferrer\" data-local-path=\"Documents/Unlinked.pdf\" data-group-folder=\"Family\" data-drive-path=\"Family/Documents/Unlinked.pdf\" data-media-kind=\"documents\""))
    }

    @Test
    fun usesIosSafeViewportFontRelativeHeaderAndTargetTopDriveLinks() {
        val ts = 1_700_095_000_000L
        val msg = CapturedMessage(
            id = "ios-1",
            groupName = "קבוצת לימוד - דוגמה",
            senderName = "~ יעל כהן",
            messageText = "זה החומר ששלחו בווסטופ",
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.DOCUMENTS,
                    relativePath = "Documents/plan.docx",
                    mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    fileName = "plan.docx"
                )
            )
        )
        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(
                TrackedGroupSummary(
                    name = "קבוצת לימוד - דוגמה",
                    folderName = "קבוצת לימוד - דוגמה",
                    messageCount = 1,
                    lastMessage = msg
                )
            ),
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf("קבוצת לימוד - דוגמה" to listOf(msg)),
            forDrive = true
        )
        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "קבוצת לימוד - דוגמה",
            messages = listOf(msg),
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = "קבוצת לימוד - דוגמה"
        )

        listOf(indexHtml, groupHtml).forEach { doc ->
            assertFalse(doc.contains("font: -apple-system-body"))
            assertTrue(doc.contains("font-size: 16px;"))
            assertTrue(doc.contains("font-size: 1rem;"))
            assertTrue(doc.contains("env(safe-area-inset-top)"))
            assertTrue(doc.contains("env(safe-area-inset-bottom)"))
            assertTrue(doc.contains("@media (min-width: 820px) and (pointer: fine)"))
            assertTrue(doc.contains("@media (pointer: coarse) and (min-width: 700px) and (max-device-width: 500px)"))
            assertTrue(doc.contains("html { font-size: 34px !important; }"))
            assertTrue(doc.contains("target=\"_top\""))
            assertTrue(doc.contains("~ יעל כהן"))
        }
        assertFalse(groupHtml.contains("position: sticky;"))
        assertTrue(groupHtml.contains(".chat-shell"))
        assertTrue(groupHtml.contains("id=\"messages-scroll\""))
        assertTrue(groupHtml.contains("overscroll-behavior-y: contain;"))
        assertTrue(groupHtml.contains("@media (pointer: coarse), (max-width: 699px)"))
        assertTrue(groupHtml.contains(".drive-badge { display: none; }"))
        assertTrue(groupHtml.contains("scrollToTop"))
        assertFalse(groupHtml.contains("ResizeObserver"))
        assertFalse(groupHtml.contains("overflow-x: clip;"))
        assertTrue(groupHtml.contains("overflow-y: auto;"))
        assertTrue(groupHtml.contains("overflow-x: hidden;"))
        assertTrue(groupHtml.contains("touch-action: pan-y;"))
        assertTrue(groupHtml.contains("-webkit-overflow-scrolling: touch;"))
        assertFalse(groupHtml.contains("<div id=\"_\"></div>"))
        assertTrue(groupHtml.contains("unicode-bidi: plaintext;\n                        text-align: start;") ||
            groupHtml.contains("text-align: start;"))
    }

    @Test
    fun rendersQuotedReplyBoxAndReactionPillsInMessagesHtml() {
        val ts = 1_700_120_000_000L
        val quotedWithReactions = CapturedMessage(
            id = "qr-1",
            groupName = "Family",
            senderName = "Dana",
            messageText = "Sounds great, see you at 7!",
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            replyToSender = "~ Mom",
            replyToText = "Should we meet at the main entrance?",
            reactions = "👍 1 ❤️ 2"
        )
        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(quotedWithReactions),
            zoneId = ZoneOffset.UTC
        )

        val expectedQuoteHue = SenderColorPalette.hueForSender("Mom")
        assertTrue(groupHtml.contains("class=\"quote-box\" style=\"--quote-hue: $expectedQuoteHue\""))
        assertTrue(groupHtml.contains("class=\"quote-sender\" dir=\"auto\">~ Mom</div>"))
        assertTrue(groupHtml.contains("class=\"quote-text\" dir=\"auto\">Should we meet at the main entrance?</div>"))
        assertTrue(groupHtml.contains("box-shadow: inset 3.5px 0 0 hsl(var(--quote-hue"))
        assertTrue(groupHtml.contains("class=\"reactions-row\""))
        assertTrue(groupHtml.contains("<span class=\"reaction-pill\">&#128077;</span>"))
        assertTrue(groupHtml.contains("<span class=\"reaction-pill\">❤️ 2</span>"))
        assertTrue(groupHtml.contains("background: var(--card);"))
    }

    @Test
    fun linkifiesUrlsAndRendersOpenInGoogleMapsPillForMapsAndPins() {
        val ts = 1_700_130_000_000L
        val regularLinkMsg = CapturedMessage(
            id = "lnk-1",
            groupName = "Family",
            senderName = "Dana",
            messageText = "Check this doc: https://example.com/path?a=1&b=2! <script>",
            timestamp = ts,
            sourcePackage = "com.whatsapp"
        )
        val mapsLinkMsg = CapturedMessage(
            id = "lnk-2",
            groupName = "Family",
            senderName = "Noa",
            messageText = "Meet here https://maps.google.com/?q=32.0853,34.7818",
            timestamp = ts + 5_000L,
            sourcePackage = "com.whatsapp"
        )
        val shortMapsMsg = CapturedMessage(
            id = "lnk-3",
            groupName = "Family",
            senderName = "Avi",
            messageText = "📍 Azrieli Center\nhttps://maps.app.goo.gl/AbC123",
            timestamp = ts + 10_000L,
            sourcePackage = "com.whatsapp"
        )
        val pinOnlyMsg = CapturedMessage(
            id = "lnk-4",
            groupName = "Family",
            senderName = "Yael",
            messageText = "📍 31.7683, 35.2137",
            timestamp = ts + 15_000L,
            sourcePackage = "com.whatsapp"
        )

        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(regularLinkMsg, mapsLinkMsg, shortMapsMsg, pinOnlyMsg),
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = "Family"
        )

        assertTrue(groupHtml.contains("""<a class="msg-link" href="https://example.com/path?a=1&amp;b=2" target="_blank" rel="noopener noreferrer">https://example.com/path?a=1&amp;b=2</a>! &lt;script&gt;"""))
        assertTrue(groupHtml.contains("""<a class="msg-link" href="https://maps.google.com/?q=32.0853,34.7818" target="_blank" rel="noopener noreferrer">https://maps.google.com/?q=32.0853,34.7818</a>"""))
        assertTrue(groupHtml.contains("""<a class="wa-location-card" href="https://www.google.com/maps/search/?api=1&amp;query=32.0853,34.7818" target="_blank" rel="noopener noreferrer">"""))
        assertTrue(groupHtml.contains("""<a class="wa-location-card" href="https://maps.app.goo.gl/AbC123" target="_blank" rel="noopener noreferrer">"""))
        assertTrue(groupHtml.contains("""<span class="wa-location-title" dir="auto">Azrieli Center</span>"""))
        assertTrue(groupHtml.contains("""<a class="wa-location-card" href="https://www.google.com/maps/search/?api=1&amp;query=31.7683,35.2137" target="_blank" rel="noopener noreferrer">"""))
        assertFalse(groupHtml.contains("data-geo-uri="))
        assertTrue(groupHtml.contains(">Open in Google Maps</span>"))
    }

    @Test
    fun capsInlineThumbnailsToNewest25AndFallsBackOlderImagesToCompactDriveCards() {
        val baseTs = 1_700_200_000_000L
        val messages = (1..30).map { index ->
            val padded = index.toString().padStart(2, '0')
            CapturedMessage(
                id = "img-msg-$padded",
                groupName = "Photos",
                senderName = "Dana",
                messageText = "",
                timestamp = baseTs + index * 60_000L,
                sourcePackage = "com.whatsapp",
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.IMAGES,
                        relativePath = "Images/img_$padded.jpg",
                        mimeType = "image/jpeg",
                        fileName = "img_$padded.jpg"
                    )
                )
            )
        }
        val provider: (String, MediaAttachment) -> String? = { _, att ->
            "data:image/jpeg;base64,thumb_${att.fileName.removeSuffix(".jpg")}"
        }
        val driveHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Photos",
            messages = messages,
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = "Photos",
            driveUrlsByPath = mapOf(
                "Photos/Images/img_01.jpg" to "https://drive.google.com/file/d/OLD_IMG_01/view"
            ),
            imageDataUriProvider = provider
        )

        assertEquals(25, HtmlGenerator.MAX_INLINE_IMAGE_THUMBNAILS)
        assertTrue(driveHtml.contains("loading=\"lazy\" decoding=\"async\""))
        assertTrue(driveHtml.contains("max-height: 480px;"))
        assertTrue(driveHtml.contains("@media (pointer: coarse), (max-width: 699px)"))
        assertTrue(driveHtml.contains(".drive-badge { display: none; }"))

        // Oldest 5 images omit inline base64 blobs to keep Drive HTML lightweight,
        // while STILL rendering inline <img> thumbnails (Drive URL when known, never generic Open File cards!)
        for (i in 1..5) {
            val padded = i.toString().padStart(2, '0')
            assertFalse(driveHtml.contains("data:image/jpeg;base64,thumb_img_$padded"))
            assertFalse(driveHtml.contains("data-drive-path=\"Photos/Images/img_$padded.jpg\" data-media-kind=\"images\">Open File</a>"))
            assertTrue(driveHtml.contains("<a class=\"media-thumb-link\" data-drive-path=\"Photos/Images/img_$padded.jpg\""))
            assertTrue(driveHtml.contains("<img class=\"media-thumb-img\""))
            assertTrue(driveHtml.contains("alt=\"img_$padded.jpg\""))
        }
        assertTrue(driveHtml.contains("href=\"https://drive.google.com/file/d/OLD_IMG_01/view\" target=\"_blank\" rel=\"noopener noreferrer\""))
        assertTrue(driveHtml.contains("src=\"https://lh3.googleusercontent.com/d/OLD_IMG_01=w1000\""))

        // Newest 25 images render inline base64 thumbnails with lazy loading, async decoding, and target="_blank" rel="noopener noreferrer"
        for (i in 6..30) {
            val padded = i.toString().padStart(2, '0')
            assertTrue(driveHtml.contains("<a class=\"media-thumb-link\" data-drive-path=\"Photos/Images/img_$padded.jpg\" data-group-folder=\"Photos\" data-local-path=\"Images/img_$padded.jpg\" data-media-kind=\"images\" href=\"#\" target=\"_blank\" rel=\"noopener noreferrer\">"))
            assertTrue(driveHtml.contains("<img class=\"media-thumb-img\" src=\"data:image/jpeg;base64,thumb_img_$padded\" alt=\"img_$padded.jpg\" loading=\"lazy\" decoding=\"async\" data-local-path=\"Images/img_$padded.jpg\">"))
        }
    }

    @Test
    fun rendersDeletedMessageStylingBadgeStrikethroughAndIndexDeletedPrefix() {
        val ts = 1_700_270_000_000L
        val deletedIncoming = CapturedMessage(
            id = "del-1",
            groupName = "Family",
            senderName = "Alice",
            messageText = "Meet at https://maps.google.com/?q=32.0853,34.7818",
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.DOCUMENTS,
                    relativePath = "Documents/tickets.pdf",
                    mimeType = "application/pdf",
                    fileName = "tickets.pdf"
                )
            ),
            replyToSender = "Bob",
            replyToText = "Where are we meeting?",
            reactions = "❤️",
            isDeleted = true,
            deletedAt = ts + 120_000L
        )
        val deletedOutgoing = CapturedMessage(
            id = "del-2",
            groupName = "Family",
            senderName = "You",
            messageText = "📷 Photo",
            timestamp = ts + 60_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true,
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    relativePath = "Images/pic.jpg",
                    mimeType = "image/jpeg",
                    fileName = "pic.jpg"
                )
            ),
            isDeleted = true,
            deletedAt = ts + 180_000L
        )

        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(deletedIncoming, deletedOutgoing),
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = "Family"
        )

        assertTrue(groupHtml.contains(".message-card.deleted"))
        assertTrue(groupHtml.contains("border: none;"))
        assertTrue(groupHtml.contains("opacity: 0.78;"))
        assertTrue(groupHtml.contains(".deleted-badge"))
        assertTrue(groupHtml.contains("text-decoration: line-through;"))
        assertTrue(groupHtml.contains("<article class=\"message-card deleted\""))
        assertTrue(groupHtml.contains("<article class=\"message-card self deleted\""))
        assertTrue(groupHtml.contains("<span class=\"deleted-badge\">Deleted</span>"))
        // Original reply, reaction, location card/pin, and attachment links remain visible and intact
        assertTrue(groupHtml.contains("Where are we meeting?"))
        assertTrue(groupHtml.contains("&#10084;&#65039;") || groupHtml.contains("❤"))
        assertTrue(groupHtml.contains("wa-location-card"))
        assertTrue(groupHtml.contains("Open in Google Maps"))
        assertTrue(groupHtml.contains("https://www.google.com/maps/search/?api=1&amp;query=32.0853,34.7818"))
        assertTrue(groupHtml.contains("tickets.pdf"))
        assertTrue(groupHtml.contains("data-drive-path=\"Family/Documents/tickets.pdf\" data-media-kind=\"documents\">Open File</a>"))

        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(
                TrackedGroupSummary(
                    name = "Family",
                    folderName = "Family",
                    messageCount = 2,
                    lastMessage = deletedOutgoing
                )
            ),
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf("Family" to listOf(deletedIncoming, deletedOutgoing)),
            forDrive = true
        )
        assertTrue(indexHtml.contains("Deleted: Photo"))
        assertFalse(indexHtml.contains("&#128247;"))
        assertEquals(
            "Deleted: tickets.pdf · Meet at https://maps.google.com/?q=32.0853,34.7818",
            HtmlGenerator.formatCardPreviewText(deletedIncoming)
        )
        assertEquals(
            "Photo",
            HtmlGenerator.formatCardPreviewText(deletedOutgoing, includeDeletedPrefix = false)
        )
    }

    @Test
    fun stripsCameraEmojiWhenImageAttachedRendersEditedBadgeAndSortsIndexByLatestTimestampDescending() {
        val t1 = 1_700_300_000_000L
        val t2 = 1_700_300_060_000L
        val t3 = 1_700_300_120_000L

        val imgWithCaption = CapturedMessage(
            id = "alb-1",
            groupName = "Class",
            senderName = "Shaked",
            messageText = "📷 חומר למבחן בכימיה",
            timestamp = t1,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    relativePath = "Images/IMG-01.jpg",
                    mimeType = "image/jpeg",
                    fileName = "IMG-01.jpg",
                    thumbnailDataUri = "data:image/jpeg;base64,AAA="
                ),
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    relativePath = "Images/IMG-02.jpg",
                    mimeType = "image/jpeg",
                    fileName = "IMG-02.jpg",
                    thumbnailDataUri = "data:image/jpeg;base64,BBB="
                )
            )
        )
        val imgIconOnly = CapturedMessage(
            id = "alb-2",
            groupName = "Class",
            senderName = "Dana",
            messageText = "📷",
            timestamp = t2,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    relativePath = "Images/IMG-03.jpg",
                    mimeType = "image/jpeg",
                    fileName = "IMG-03.jpg",
                    thumbnailDataUri = "data:image/jpeg;base64,CCC="
                )
            )
        )
        val editedMsg = CapturedMessage(
            id = "edit-1",
            groupName = "Class",
            senderName = "Noam",
            messageText = "Updated exam time: 09:00",
            timestamp = t3,
            sourcePackage = "com.whatsapp",
            isEdited = true
        )

        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Class",
            messages = listOf(imgWithCaption, imgIconOnly, editedMsg),
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = "Class"
        )

        // Image attached -> leading camera emoji stripped from .message-body, and icon-only body omitted completely
        assertTrue(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">חומר למבחן בכימיה</div>"))
        assertFalse(groupHtml.contains(">📷 חומר למבחן בכימיה<"))
        assertFalse(groupHtml.contains(">&#128247; חומר למבחן בכימיה<"))
        assertFalse(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">📷</div>"))
        assertFalse(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">&#128247;</div>"))
        // Both album images appear inside one message card
        assertTrue(groupHtml.contains("IMG-01.jpg"))
        assertTrue(groupHtml.contains("IMG-02.jpg"))
        // Edited message badge rendered next to timestamp
        assertTrue(groupHtml.contains("<article class=\"message-card edited\""))
        assertTrue(groupHtml.contains("<span class=\"edited-badge\">Edited</span>"))
        assertFalse(groupHtml.contains("<div id=\"_\"></div>"))

        // index.html strictly uses the app's custom group orderIndex rather than sorting by latest message timestamp
        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(
                TrackedGroupSummary(name = "ZeroGroup", folderName = "ZeroGroup", messageCount = 0, lastMessage = null, orderIndex = 0),
                TrackedGroupSummary(name = "OlderGroup", folderName = "OlderGroup", messageCount = 1, lastMessage = imgWithCaption, orderIndex = 1),
                TrackedGroupSummary(name = "NewestGroup", folderName = "NewestGroup", messageCount = 1, lastMessage = editedMsg, orderIndex = 2)
            ),
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf(
                "ZeroGroup" to emptyList(),
                "OlderGroup" to listOf(imgWithCaption),
                "NewestGroup" to listOf(editedMsg)
            ),
            forDrive = true
        )
        val zeroPos = indexHtml.indexOf("ZeroGroup")
        val olderPos = indexHtml.indexOf("OlderGroup")
        val newestPos = indexHtml.indexOf("NewestGroup")
        assertTrue(zeroPos in 0 until olderPos)
        assertTrue(olderPos < newestPos)
        // Index preview keeps 1 camera emoji for photo-with-caption snippet without duplicating it
        assertTrue(HtmlGenerator.formatCardPreviewText(imgWithCaption).contains("חומר למבחן בכימיה"))
        assertFalse(HtmlGenerator.formatCardPreviewText(imgWithCaption).contains("📷 Photo · 📷"))
    }

    @Test
    fun localFileModeRewritesLinksAndImageFallbacksWithoutMaximumScaleAndStickyHeader() {
        val ts = 1_700_400_000_000L
        val photoMsg = CapturedMessage(
            id = "loc-file-1",
            groupName = "קבוצת לימוד - דוגמה",
            senderName = "Noam",
            messageText = "📷 Check attached",
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    relativePath = "Images/IMG-20261116.jpg",
                    mimeType = "image/jpeg",
                    fileName = "IMG-20261116.jpg",
                    thumbnailDataUri = "https://drive.google.com/thumbnail?id=thumb123"
                )
            )
        )
        val groupFolder = "קבוצת לימוד - דוגמה"
        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(
                TrackedGroupSummary(
                    name = groupFolder,
                    folderName = groupFolder,
                    messageCount = 1,
                    lastMessage = photoMsg
                )
            ),
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf(groupFolder to listOf(photoMsg)),
            forDrive = true
        )
        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = groupFolder,
            messages = listOf(photoMsg),
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = groupFolder
        )

        for (html in listOf(indexHtml, groupHtml)) {
            assertFalse(html.contains("maximum-scale=1.0"))
            assertTrue(html.contains("width=device-width, initial-scale=1.0, viewport-fit=cover"))
            assertTrue(html.contains("-webkit-overflow-scrolling: touch;"))
            assertTrue(html.contains("function isDriveOriginOrReferrer()"))
            assertTrue(html.contains("drive.google.com"))
            assertTrue(html.contains("docs.google.com"))
            assertTrue(html.contains("googleusercontent.com"))
            assertTrue(html.contains("drive-usercontent.com"))
            assertTrue(html.contains("!window.WADriveBridge"))
            assertTrue(html.contains("location.protocol === 'file:'"))
            assertTrue(html.contains("var isLocalMode ="))
            assertTrue(html.contains("applyLocalFileMode();"))
            assertTrue(html.contains("removeAttribute('target')"))
        }

        // Index rewrites group-card links to relative ./<encoded> paths in local/file mode
        assertTrue(indexHtml.contains("a.group-card[data-drive-path]"))
        assertTrue(indexHtml.contains("groupCards[i].setAttribute('href', './' + encodedGroupHref)"))

        // Messages rewrites back-link, media links, folder links (with trailing /), and img fallback
        assertTrue(groupHtml.contains(".sticky-header"))
        assertFalse(groupHtml.contains("position: sticky;"))
        assertTrue(groupHtml.contains("height: 100dvh;"))
        assertTrue(groupHtml.contains("overflow: hidden;"))
        assertTrue(groupHtml.contains("scrollToTop"))
        assertFalse(groupHtml.contains("overflow-x: clip;"))
        assertTrue(groupHtml.contains("overflow-y: auto;"))
        assertTrue(groupHtml.contains("overflow-x: hidden;"))
        assertTrue(groupHtml.contains("overscroll-behavior-y: contain;"))
        assertTrue(groupHtml.contains("touch-action: pan-y;"))
        assertTrue(groupHtml.contains("backLinks[i].setAttribute('href', '../index.html')"))
        assertTrue(groupHtml.contains("a[data-local-path]"))
        assertTrue(groupHtml.contains("link.classList.contains('media-folder-btn')"))
        assertTrue(groupHtml.contains("<img class=\"media-thumb-img\" src=\"https://drive.google.com/thumbnail?id=thumb123\" alt=\"IMG-20261116.jpg\" loading=\"lazy\" decoding=\"async\" data-local-path=\"Images/IMG-20261116.jpg\">"))
        assertTrue(groupHtml.contains("img.media-thumb-img[data-local-path]"))
        assertTrue(groupHtml.contains("img.getAttribute('data-fallback-applied') === '1'"))
        assertTrue(groupHtml.contains("rawSrc.indexOf('https://') === 0"))
        assertTrue(groupHtml.contains("img.complete && img.naturalWidth === 0"))
    }

    @Test
    fun stripsLeadingPinEmojiAndOmitsRedundantLocationPlaceholderWhenMapsAttached() {
        val ts = 1_700_410_000_000L
        val placeMsg = CapturedMessage(
            id = "loc-msg-1",
            groupName = "Family",
            senderName = "Dana",
            messageText = "📍 Azrieli Center",
            timestamp = ts,
            sourcePackage = "com.whatsapp"
        )
        val coordMsg = CapturedMessage(
            id = "loc-msg-2",
            groupName = "Family",
            senderName = "Dana",
            messageText = "📍 32.0853, 34.7818",
            timestamp = ts + 10_000L,
            sourcePackage = "com.whatsapp"
        )
        val inlineNonMapPinMsg = CapturedMessage(
            id = "loc-msg-3",
            groupName = "Family",
            senderName = "Dana",
            messageText = "Meet 📍 outside the gate",
            timestamp = ts + 20_000L,
            sourcePackage = "com.whatsapp"
        )

        val placeholderLocMsg = CapturedMessage(
            id = "loc-msg-4",
            groupName = "Family",
            senderName = "Dana",
            messageText = "📍 Location",
            timestamp = ts + 30_000L,
            sourcePackage = "com.whatsapp"
        )

        val noteWithPinMsg = CapturedMessage(
            id = "loc-msg-5",
            groupName = "Family",
            senderName = "Dana",
            messageText = "Meet me here at 8\n📍 Azrieli Center",
            timestamp = ts + 40_000L,
            sourcePackage = "com.whatsapp"
        )

        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(placeMsg, coordMsg, inlineNonMapPinMsg, placeholderLocMsg, noteWithPinMsg),
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = "Family"
        )

        // Maps link was extracted, redundant .message-body repeating location/coords/placeholder is hidden,
        // while separate user note ("Meet me here at 8") still renders cleanly in .message-body.
        assertTrue(groupHtml.contains("https://www.google.com/maps/search/?api=1&amp;query=Azrieli%20Center") ||
            groupHtml.contains("https://www.google.com/maps/search/?api=1&amp;query=Azrieli+Center"))
        assertFalse(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">Azrieli Center</div>"))
        assertFalse(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">📍 Azrieli Center</div>"))
        assertFalse(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">&#128205; Azrieli Center</div>"))
        assertTrue(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">Meet me here at 8</div>"))
        assertTrue(groupHtml.contains("32.0853,34.7818"))
        assertFalse(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">📍 32.0853, 34.7818</div>"))
        assertFalse(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">&#128205; 32.0853, 34.7818</div>"))
        assertFalse(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">32.0853, 34.7818</div>"))
        // Generic "📍 Location" without coordinates omits raw &#128205; text and renders a clickable Navigation card without broken geo:0,0?q= or empty geo:0,0
        assertFalse(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">&#128205; Location</div>"))
        assertFalse(groupHtml.contains("geo:0,0?q=\""))
        assertFalse(groupHtml.contains("data-geo-uri="))
        assertFalse(groupHtml.contains("wa-location-card-static"))
        assertTrue(groupHtml.contains("""<a class="wa-location-card" href="https://www.google.com/maps" target="_blank" rel="noopener noreferrer">"""))
        assertTrue(groupHtml.contains("Shared Location"))
        assertTrue(groupHtml.contains("Open in Google Maps"))
        assertFalse(groupHtml.contains("maps://?q="))
        assertFalse(groupHtml.contains("https://waze.com/ul?q="))
        assertTrue(HtmlGenerator.isGenericWhatsAppLocationCardText("📍 Location"))
        assertFalse(HtmlGenerator.isGenericWhatsAppLocationCardText("Meet at that location"))
        // Non-location inline pin without .maps-actions keeps 📍 (HTML-escaped as &#128205;) untouched
        assertTrue(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">Meet &#128205; outside the gate</div>"))

        // Redundant location placeholders are recognized and omitted from .message-body
        assertTrue(HtmlGenerator.isRedundantLocationPlaceholderText("📍"))
        assertTrue(HtmlGenerator.isRedundantLocationPlaceholderText("📍 Location"))
        assertTrue(HtmlGenerator.isRedundantLocationPlaceholderText("Live location"))
        assertTrue(HtmlGenerator.isRedundantLocationPlaceholderText("מיקום"))
        assertTrue(HtmlGenerator.isRedundantLocationPlaceholderText("מיקום חי"))
        assertFalse(HtmlGenerator.isRedundantLocationPlaceholderText("Azrieli Center"))

        // index.html card preview retains 📍 (HTML-escaped as &#128205;)
        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(
                TrackedGroupSummary(
                    name = "Family",
                    folderName = "Family",
                    messageCount = 1,
                    lastMessage = placeMsg
                )
            ),
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf("Family" to listOf(placeMsg)),
            forDrive = true
        )
        assertTrue(indexHtml.contains("Location: Azrieli Center"))
        assertFalse(indexHtml.contains("&#128205;"))
        assertTrue(HtmlGenerator.formatCardPreviewText(placeMsg).contains("Location: Azrieli Center"))
    }

    @Test
    fun oldestMessagesAppearAtTopWithDateDividerAboveEachDaysBlockAndScrollsToBottom() {
        val day1Morning = 1_700_042_400_000L // 2023-11-15 10:00 UTC
        val day1Afternoon = day1Morning + 5 * 3_600_000L // 2023-11-15 15:00 UTC
        val day2Morning = day1Morning + 23 * 3_600_000L // 2023-11-16 09:00 UTC
        val day2Evening = day2Morning + 9 * 3_600_000L // 2023-11-16 18:00 UTC

        val msgs = listOf(
            CapturedMessage("d1-am", "Class", "Alice", "Day 1 morning", day1Morning, "com.whatsapp"),
            CapturedMessage("d1-pm", "Class", "Bob", "Day 1 afternoon", day1Afternoon, "com.whatsapp"),
            CapturedMessage("d2-am", "Class", "Alice", "Day 2 morning", day2Morning, "com.whatsapp"),
            CapturedMessage("d2-pm", "Class", "You", "Day 2 evening", day2Evening, "com.whatsapp", isFromSelf = true)
        )

        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Class",
            messages = msgs,
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = "Class"
        )

        val day1Div = groupHtml.indexOf("<div class=\"date-divider\"><span>15.11.23</span></div>")
        val d1MorningPos = groupHtml.indexOf("Day 1 morning")
        val d1AfternoonPos = groupHtml.indexOf("Day 1 afternoon")
        val day2Div = groupHtml.indexOf("<div class=\"date-divider\"><span>16.11.23</span></div>")
        val d2MorningPos = groupHtml.indexOf("Day 2 morning")
        val d2EveningPos = groupHtml.indexOf("Day 2 evening")

        assertTrue(day2Div in 0 until d2EveningPos)
        assertTrue(d2EveningPos < d2MorningPos)
        assertTrue(d2MorningPos < day1Div)
        assertTrue(day1Div < d1AfternoonPos)
        assertTrue(d1AfternoonPos < d1MorningPos)
        assertTrue(groupHtml.contains("scrollToTop"))
    }

    @Test
    fun strictMediaAndLocationPrefixStrippingPreservesNormalTextEmojisAndExcludesGhosts() {
        val ts = 1_700_510_000_000L
        val normalCameraText = CapturedMessage(
            id = "txt-cam",
            groupName = "Family",
            senderName = "Dana",
            messageText = "📷 Look at my new camera!",
            timestamp = ts,
            sourcePackage = "com.whatsapp"
        )
        val normalVideoText = CapturedMessage(
            id = "txt-vid",
            groupName = "Family",
            senderName = "Dana",
            messageText = "🎥 Movie night tonight",
            timestamp = ts + 5_000L,
            sourcePackage = "com.whatsapp"
        )
        val normalDocText = CapturedMessage(
            id = "txt-doc",
            groupName = "Family",
            senderName = "Dana",
            messageText = "📄 Important note inside text",
            timestamp = ts + 10_000L,
            sourcePackage = "com.whatsapp"
        )
        val normalPinSentence = CapturedMessage(
            id = "txt-pin",
            groupName = "Family",
            senderName = "Dana",
            messageText = "📍 Don't forget our exam on Sunday!",
            timestamp = ts + 15_000L,
            sourcePackage = "com.whatsapp"
        )
        val attachedPhoto = CapturedMessage(
            id = "att-cam",
            groupName = "Family",
            senderName = "Dana",
            messageText = "📷 Sunset view",
            timestamp = ts + 20_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(MediaAttachment(MediaCategory.IMAGES, "Images/sunset.jpg", "image/jpeg", "sunset.jpg"))
        )
        val attachedVideo = CapturedMessage(
            id = "att-vid",
            groupName = "Family",
            senderName = "Dana",
            messageText = "🎥 Match highlight",
            timestamp = ts + 25_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(MediaAttachment(MediaCategory.VIDEOS, "Videos/goal.mp4", "video/mp4", "goal.mp4"))
        )
        val phoneGhost = CapturedMessage(
            id = "ghost-phone",
            groupName = "Family",
            senderName = ".",
            messageText = "+972 50-000-0099",
            timestamp = ts + 30_000L,
            sourcePackage = "com.whatsapp"
        )
        val partialGhost = CapturedMessage(
            id = "ghost-partial",
            groupName = "Family",
            senderName = "דנה",
            messageText = "📷 ד",
            timestamp = ts + 35_000L,
            sourcePackage = "com.whatsapp"
        )

        val testTargetDay = Instant.ofEpochMilli(ts).atZone(ZoneOffset.UTC).toLocalDate()
        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(
                normalCameraText,
                normalVideoText,
                normalDocText,
                normalPinSentence,
                attachedPhoto,
                attachedVideo,
                phoneGhost,
                partialGhost
            ),
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = "Family",
            targetDate = testTargetDay
        )

        // Synthetic media/location leading emojis are stripped cleanly from HTML output (zero app emojis)
        assertTrue(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">Look at my new camera!</div>"))
        assertTrue(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">Movie night tonight</div>"))
        assertTrue(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">Important note inside text</div>"))
        assertTrue(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">Don&#39;t forget our exam on Sunday!</div>"))
        assertFalse(groupHtml.contains("<div class=\"maps-actions\">"))

        // Messages WITH attached media strip the matching leading media prefix
        assertTrue(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">Sunset view</div>"))
        assertFalse(groupHtml.contains(">📷 Sunset view<"))
        assertTrue(groupHtml.contains("<div class=\"message-body\" dir=\"auto\">Match highlight</div>"))
        assertFalse(groupHtml.contains(">🎥 Match highlight<"))

        // Phone-number-only ghosts and partial 1-char album previews are excluded from HTML
        assertFalse(groupHtml.contains("+972 50-000-0099"))
        assertFalse(groupHtml.contains("&#128247; ד"))
        assertTrue(groupHtml.contains("6 today"))
    }

    @Test
    fun rendersInPageLightboxAndPreviewModalForDriveAndIphoneFilesApp() {
        val ts = 1_700_600_000_000L
        val mediaMsgs = listOf(
            CapturedMessage(
                id = "lb-img",
                groupName = "קבוצת לימוד - דוגמה",
                senderName = "Dana",
                messageText = "📷 Look at this photo",
                timestamp = ts,
                sourcePackage = "com.whatsapp",
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.IMAGES,
                        relativePath = "Images/IMG-20261116-WA0003.jpg",
                        mimeType = "image/jpeg",
                        fileName = "IMG-20261116-WA0003.jpg",
                        thumbnailDataUri = "data:image/jpeg;base64,VEhVTUI="
                    )
                )
            ),
            CapturedMessage(
                id = "lb-vid",
                groupName = "קבוצת לימוד - דוגמה",
                senderName = "Dana",
                messageText = "🎥 Practice video",
                timestamp = ts + 10_000L,
                sourcePackage = "com.whatsapp",
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.VIDEOS,
                        relativePath = "Videos/VID-20261116.mp4",
                        mimeType = "video/mp4",
                        fileName = "VID-20261116.mp4"
                    )
                )
            ),
            CapturedMessage(
                id = "lb-aud",
                groupName = "קבוצת לימוד - דוגמה",
                senderName = "Dana",
                messageText = "🎤 Voice note",
                timestamp = ts + 20_000L,
                sourcePackage = "com.whatsapp",
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.VOICEMAILS,
                        relativePath = "Voicemails/PTT-20261116.opus",
                        mimeType = "audio/ogg; codecs=opus",
                        fileName = "PTT-20261116.opus"
                    )
                )
            ),
            CapturedMessage(
                id = "lb-pdf",
                groupName = "קבוצת לימוד - דוגמה",
                senderName = "Dana",
                messageText = "📄 Schedule.pdf",
                timestamp = ts + 30_000L,
                sourcePackage = "com.whatsapp",
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.DOCUMENTS,
                        relativePath = "Documents/Schedule.pdf",
                        mimeType = "application/pdf",
                        fileName = "Schedule.pdf"
                    )
                )
            )
        )
        val groupFolder = "קבוצת לימוד - דוגמה"
        val driveUrls = mapOf(
            "index.html" to "https://drive.google.com/file/d/IDX_ID_1/view",
            "$groupFolder/messages.html" to "https://drive.google.com/file/d/MSG_ID_1/view",
            "$groupFolder/Images/IMG-20261116-WA0003.jpg" to "https://drive.google.com/file/d/IMG_ID_1/view",
            "$groupFolder/Videos/VID-20261116.mp4" to "https://drive.google.com/file/d/VID_ID_1/view",
            "$groupFolder/Videos" to "https://drive.google.com/drive/folders/VID_DIR_1"
        )

        val driveGroupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = groupFolder,
            messages = mediaMsgs,
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = groupFolder,
            driveUrlsByPath = driveUrls
        )
        val localGroupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = groupFolder,
            messages = mediaMsgs,
            zoneId = ZoneOffset.UTC,
            forDrive = false,
            groupFolderName = groupFolder
        )

        // Google Drive HTML: a.back-link keeps target="_top", while all media links use target="_blank" rel="noopener noreferrer"
        assertTrue(driveGroupHtml.contains("""<a class="back-link" href="https://drive.google.com/file/d/IDX_ID_1/view" target="_top" rel="noopener" data-drive-path="index.html">"""))
        assertTrue(driveGroupHtml.contains("""href="https://drive.google.com/file/d/IMG_ID_1/view" target="_blank" rel="noopener noreferrer""""))
        assertTrue(driveGroupHtml.contains("""href="https://drive.google.com/file/d/VID_ID_1/view" target="_blank" rel="noopener noreferrer""""))
        assertTrue(driveGroupHtml.contains("""href="https://drive.google.com/drive/folders/VID_DIR_1" target="_blank" rel="noopener noreferrer""""))
        assertFalse(driveGroupHtml.contains("""class="media-thumb-link"[^>]*target="_top""""))

        // Local HTML: zero target="_top" on back-link or media links
        assertFalse(localGroupHtml.contains("target=\"_top\""))
        assertFalse(localGroupHtml.contains("target=\"_blank\""))

        // In-page fullscreen lightbox & preview modal markup + CSS + Drive/local script handlers
        assertTrue(driveGroupHtml.contains("<div id=\"media-lightbox\" class=\"media-lightbox\" role=\"dialog\" aria-modal=\"true\" hidden>"))
        assertTrue(driveGroupHtml.contains("id=\"media-lightbox-close\""))
        assertTrue(driveGroupHtml.contains("if (window.WADriveBridge) return;"))
        assertTrue(driveGroupHtml.contains("https://lh3.googleusercontent.com/d/"))
        assertTrue(driveGroupHtml.contains("https://drive.google.com/file/d/"))
        assertTrue(driveGroupHtml.contains("Open Original"))
        assertTrue(driveGroupHtml.contains("document.createElement('video')"))
        assertTrue(driveGroupHtml.contains("video.setAttribute('playsinline', '')"))
        assertTrue(driveGroupHtml.contains("video.setAttribute('webkit-playsinline', '')"))
        assertTrue(driveGroupHtml.contains("document.createElement('audio')"))
        assertTrue(driveGroupHtml.contains("e.key === 'Escape'"))
        assertTrue(driveGroupHtml.contains("data-lightbox-close"))
        assertTrue(driveGroupHtml.contains("data-media-kind=\"videos\""))
        assertTrue(driveGroupHtml.contains("data-media-kind=\"voicemails\""))
        assertTrue(driveGroupHtml.contains("data-media-kind=\"documents\""))
    }

    @Test
    fun whatsappStyleVoicemailCardsRenderWaveformAccentModesAndAppsScriptOriginSupport() {
        val ts = 1_700_095_000_000L
        val messages = listOf(
            CapturedMessage(
                id = "vm_incoming",
                groupName = "Mom",
                senderName = "Mom",
                messageText = "Voice message (0:23)",
                timestamp = ts,
                sourcePackage = "com.whatsapp",
                isFromSelf = false,
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.VOICEMAILS,
                        relativePath = "Voicemails/PTT-20261116-WA0001.opus",
                        mimeType = "audio/ogg; codecs=opus",
                        fileName = "PTT-20261116-WA0001.opus"
                    )
                )
            ),
            CapturedMessage(
                id = "vm_self_ogg",
                groupName = "Mom",
                senderName = "You",
                messageText = "הודעה קולית (1:05)",
                timestamp = ts + 60_000L,
                sourcePackage = "com.whatsapp",
                isFromSelf = true,
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.DOCUMENTS,
                        relativePath = "Sent/note.m4a",
                        mimeType = "audio/mp4",
                        fileName = "note.m4a"
                    )
                )
            ),
            CapturedMessage(
                id = "vm_audio_ogg",
                groupName = "Mom",
                senderName = "Dad",
                messageText = "",
                timestamp = ts + 120_000L,
                sourcePackage = "com.whatsapp",
                isFromSelf = false,
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.AUDIO,
                        relativePath = "Audio/memo.ogg",
                        mimeType = "audio/ogg",
                        fileName = "memo.ogg",
                        driveFileId = "DIRECT_OGG_DRIVE_ID"
                    )
                )
            )
        )

        val driveUrls = mapOf(
            "index.html" to "https://drive.google.com/file/d/IDX_ID_2/view",
            "Mom/Voicemails/PTT-20261116-WA0001.opus" to "https://drive.google.com/file/d/VM_ID_1/view",
            "Mom/Voicemails" to "https://drive.google.com/drive/folders/VM_DIR_1"
        )
        val driveHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Mom",
            messages = messages,
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = "Mom",
            driveUrlsByPath = driveUrls
        )
        val localHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Mom",
            messages = messages,
            zoneId = ZoneOffset.UTC,
            forDrive = false,
            groupFolderName = "Mom"
        )

        // WhatsApp-style voicemail structure (circular play button, waveform bars, duration & label, NO File Location / raw path)
        assertTrue(driveHtml.contains("class=\"wa-voice-card\""))
        assertTrue(driveHtml.contains("class=\"media-btn wa-voice-play-btn\""))
        assertTrue(driveHtml.contains("class=\"wa-voice-wave\""))
        assertTrue(driveHtml.contains("class=\"wa-voice-bar played\""))
        assertTrue(driveHtml.contains("0:23 &bull; Voice message"))
        assertTrue(driveHtml.contains("1:05 &bull; Audio"))
        assertFalse(driveHtml.contains(">File Location</a>"))
        assertFalse(driveHtml.contains("class=\"media-folder-btn\""))
        assertFalse(driveHtml.contains("class=\"wa-voice-name"))
        assertTrue(driveHtml.contains("--voice-accent: var(--accent-btn);"))
        assertTrue(driveHtml.contains("--voice-accent: var(--accent);"))
        assertTrue(driveHtml.contains("--surface-subtle:"))
        assertTrue(driveHtml.contains("--map-bg:"))

        // Stored Attachment.driveFileId renders direct Drive URL in href even without driveUrlsByPath entry
        assertTrue(driveHtml.contains("href=\"https://drive.google.com/file/d/DIRECT_OGG_DRIVE_ID/view\" target=\"_blank\" rel=\"noopener noreferrer\""))
        assertTrue(driveHtml.contains("data-drive-path=\"Mom/Audio/memo.ogg\""))

        // Tapping anywhere on .wa-voice-card delegates to .wa-voice-play-btn (both in Drive/Apps Script and Android bridge)
        assertTrue(driveHtml.contains(".wa-voice-card"))
        assertTrue(driveHtml.contains("wa-voice-play-btn"))
        assertTrue(driveHtml.contains(".media-drive-card, .wa-voice-card"))

        // Apps Script origins treated as online/Drive mode (not local file:// mode)
        assertTrue(driveHtml.contains("script.google.com"))
        assertTrue(driveHtml.contains("script.googleusercontent.com"))
        assertTrue(driveHtml.contains("href=\"https://drive.google.com/file/d/VM_ID_1/view\" target=\"_blank\" rel=\"noopener noreferrer\""))
        assertFalse(localHtml.contains("target=\"_blank\""))
        assertTrue(localHtml.contains("href=\"Voicemails/PTT-20261116-WA0001.opus\""))
        assertTrue(localHtml.contains("href=\"Sent/note.m4a\""))
    }

    @Test
    fun rendersWhatsappStylePollCardWithProgressBarsSelectionAndVoteCounts() {
        val ts = 1_700_100_000_000L
        val messages = listOf(
            CapturedMessage(
                id = "poll_inc",
                groupName = "Volleyball",
                senderName = "Coach",
                messageText = "📊 Practice tomorrow?\n✓ Yes (3)\n• No (1)",
                timestamp = ts,
                sourcePackage = "com.whatsapp",
                isFromSelf = false
            ),
            CapturedMessage(
                id = "poll_self",
                groupName = "Volleyball",
                senderName = "You",
                messageText = "📊 הזמנת ציוד\n• כדורים (0)\n✓ רשת (2)",
                timestamp = ts + 60_000L,
                sourcePackage = "com.whatsapp",
                isFromSelf = true
            ),
            CapturedMessage(
                id = "poll_tie",
                groupName = "Volleyball",
                senderName = "Alex",
                messageText = "📊 Team snacks?\n✓ Pizza (2)\n✓ Sushi (2)\n• Salad (1)",
                timestamp = ts + 120_000L,
                sourcePackage = "com.whatsapp",
                isFromSelf = false
            )
        )

        val html = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Volleyball",
            messages = messages,
            zoneId = ZoneOffset.UTC
        )

        assertTrue(html.contains("class=\"wa-poll-card\""))
        assertTrue(html.contains("class=\"wa-poll-question\" dir=\"auto\">Practice tomorrow?</div>"))
        assertTrue(html.contains("class=\"wa-poll-option selected\""))
        assertTrue(html.contains("width:100%"))
        assertTrue(html.contains("width:33%"))
        assertTrue(html.contains("width:50%"))
        assertTrue(html.contains("3 votes"))
        assertTrue(html.contains("1 vote"))
        assertTrue(html.contains("4 votes total"))
        assertTrue(html.contains("5 votes total"))
        assertTrue(html.contains("class=\"wa-poll-question\" dir=\"auto\">הזמנת ציוד</div>"))
        assertTrue(html.contains("width:0%"))
        assertTrue(html.contains("2 votes total"))
    }

    @Test
    fun lightboxRendersSingleCloseButtonAndIndexUsesCustomGroupOrder() {
        val tsOld = 1_700_100_000_000L
        val tsNew = 1_700_200_000_000L
        val msgOld = CapturedMessage(
            id = "idx-old",
            groupName = "Alpha",
            senderName = "Dan",
            messageText = "Old message",
            timestamp = tsOld,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    relativePath = "Images/IMG-01.jpg",
                    mimeType = "image/jpeg",
                    fileName = "IMG-01.jpg",
                    driveFileId = "IMG_ID_1"
                )
            )
        )
        val msgNew = CapturedMessage(
            id = "idx-new",
            groupName = "Beta",
            senderName = "Noa",
            messageText = "Newest message",
            timestamp = tsNew,
            sourcePackage = "com.whatsapp"
        )

        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Alpha",
            messages = listOf(msgOld),
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = "Alpha"
        )

        // Single Close button only (#media-lightbox-close); no duplicate addCloseButton() helper
        assertTrue(groupHtml.contains("id=\"media-lightbox-close\""))
        assertFalse(groupHtml.contains("addCloseButton"))

        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(
                TrackedGroupSummary(name = "EmptyChat", folderName = "EmptyChat", messageCount = 0, lastMessage = null, orderIndex = 0),
                TrackedGroupSummary(name = "Alpha", folderName = "Alpha", messageCount = 1, lastMessage = msgOld, orderIndex = 1),
                TrackedGroupSummary(name = "Beta", folderName = "Beta", messageCount = 1, lastMessage = msgNew, orderIndex = 2)
            ),
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf(
                "EmptyChat" to emptyList(),
                "Alpha" to listOf(msgOld),
                "Beta" to listOf(msgNew)
            ),
            forDrive = true
        )

        val menu = indexHtml.substringAfter("<div id=\"index-view\">")
        val emptyPos = menu.indexOf(">EmptyChat<")
        val alphaPos = menu.indexOf(">Alpha<")
        val betaPos = menu.indexOf(">Beta<")
        assertTrue(emptyPos in 0 until alphaPos)
        assertTrue(alphaPos < betaPos)

        // Changing custom orderIndex (e.g., via up/down arrows) immediately changes rendered order in index.html
        val reorderedHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(
                TrackedGroupSummary(name = "EmptyChat", folderName = "EmptyChat", messageCount = 0, lastMessage = null, orderIndex = 2),
                TrackedGroupSummary(name = "Alpha", folderName = "Alpha", messageCount = 1, lastMessage = msgOld, orderIndex = 0),
                TrackedGroupSummary(name = "Beta", folderName = "Beta", messageCount = 1, lastMessage = msgNew, orderIndex = 1)
            ),
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf(
                "EmptyChat" to emptyList(),
                "Alpha" to listOf(msgOld),
                "Beta" to listOf(msgNew)
            ),
            forDrive = true
        )
        val reorderedMenu = reorderedHtml.substringAfter("<div id=\"index-view\">")
        assertTrue(reorderedMenu.indexOf(">Alpha<") in 0 until reorderedMenu.indexOf(">Beta<"))
        assertTrue(reorderedMenu.indexOf(">Beta<") < reorderedMenu.indexOf(">EmptyChat<"))

        // Exact custom Hebrew chat order arranged in app (with mixed timestamps / empty chats) is preserved
        val customHebrewOrder = listOf(
            "קבוצת לימוד - דוגמה",
            "קבוצה א",
            "קבוצה ב",
            "קבוצה ג",
            "קבוצה ד",
            "קבוצה ה AI",
            "כללי"
        )
        val hebrewGroups = customHebrewOrder.mapIndexed { idx, name ->
            val msg = if (idx % 2 == 0) {
                CapturedMessage(
                    id = "he-$idx",
                    groupName = name,
                    senderName = "Teacher",
                    messageText = "Msg $idx",
                    timestamp = tsOld + (customHebrewOrder.size - idx) * 1000L,
                    sourcePackage = "com.whatsapp"
                )
            } else {
                null
            }
            TrackedGroupSummary(
                name = name,
                folderName = HtmlGenerator.sanitizeFolderName(name),
                messageCount = if (msg == null) 0 else 1,
                lastMessage = msg,
                whatsappTitle = name,
                displayName = name,
                orderIndex = idx
            )
        }
        val hebrewIndexHtml = HtmlGenerator.generateIndexHtml(
            groups = hebrewGroups,
            zoneId = ZoneOffset.UTC,
            messagesByGroup = hebrewGroups.associate { g -> g.name to listOfNotNull(g.lastMessage) },
            forDrive = true
        ).substringAfter("<div id=\"index-view\">")
        val positions = customHebrewOrder.map { name -> hebrewIndexHtml.indexOf(">$name<") }
        assertTrue(positions.all { it >= 0 })
        for (i in 0 until positions.lastIndex) {
            assertTrue("Expected ${customHebrewOrder[i]} before ${customHebrewOrder[i + 1]}", positions[i] < positions[i + 1])
        }
    }

    @Test
    fun rendersClickableLocationSharedCardAndMultiLinePlaceSearchLink() {
        val ts = 1_700_300_000_000L
        val droppedPinMsg = CapturedMessage(
            id = "loc-pin-only",
            groupName = "Family",
            senderName = "Mom",
            messageText = "📍 Location shared",
            timestamp = ts,
            sourcePackage = "com.whatsapp"
        )
        val multiLinePlaceMsg = CapturedMessage(
            id = "loc-place-street",
            groupName = "Family",
            senderName = "Mom",
            messageText = "📍 Azrieli Center\nDerech Menachem Begin 132, Tel Aviv",
            timestamp = ts + 60_000L,
            sourcePackage = "com.whatsapp"
        )

        val html = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(droppedPinMsg, multiLinePlaceMsg),
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = "Family"
        )

        assertFalse(html.contains("geo:0,0?q=\""))
        assertFalse(html.contains("data-geo-uri="))
        assertFalse(html.contains("<div class=\"wa-location-card"))
        assertTrue(html.contains("""<a class="wa-location-card" href="https://www.google.com/maps" target="_blank" rel="noopener noreferrer">"""))
        assertTrue(html.contains("<span class=\"wa-location-map-preview\">"))
        assertTrue(html.contains("Shared Location"))
        assertTrue(html.contains("Open in Google Maps"))
        assertFalse(html.contains("https://maps.google.com\""))
        assertTrue(
            html.contains("https://www.google.com/maps/search/?api=1&amp;query=Azrieli+Center%2C+Derech+Menachem+Begin+132%2C+Tel+Aviv") ||
                html.contains("https://www.google.com/maps/search/?api=1&amp;query=Azrieli%20Center%2C%20Derech%20Menachem%20Begin%20132%2C%20Tel%20Aviv")
        )
        assertTrue(html.contains("<span class=\"wa-location-title\" dir=\"auto\">Azrieli Center</span>"))
        assertTrue(html.contains("<span class=\"wa-location-subtitle\" dir=\"auto\">Derech Menachem Begin 132, Tel Aviv</span>"))

        assertEquals(
            "geo:32.0853,34.7818?q=32.0853,34.7818",
            HtmlGenerator.buildGeoLocationUri("32.0853,34.7818")
        )
        assertEquals(
            "geo:0,0?q=Azrieli%20Center",
            HtmlGenerator.buildGeoLocationUri("Azrieli Center")
        )
        assertEquals(
            "",
            HtmlGenerator.buildGeoLocationUri("")
        )
        assertEquals(
            "",
            HtmlGenerator.buildGeoLocationUri("Forward to...")
        )
        assertEquals(
            "geo:32.0853,34.7818?q=32.0853,34.7818",
            HtmlGenerator.buildGeoLocationUriFromUrl("https://www.google.com/maps/search/?api=1&query=32.0853%2C34.7818")
        )
    }

    @Test
    fun rendersWazeLocationLinksAsClickableGeoCards() {
        val ts = 1_700_300_000_000L
        assertTrue(HtmlGenerator.isGoogleMapsUrl("https://waze.com/ul?ll=32.0853,34.7818&navigate=yes"))
        assertTrue(HtmlGenerator.isGoogleMapsUrl("https://ul.waze.com/ul?ll=31.7683,35.2137"))
        assertEquals(
            "geo:32.0853,34.7818?q=32.0853,34.7818",
            HtmlGenerator.buildGeoLocationUriFromUrl("https://waze.com/ul?ll=32.0853,34.7818&navigate=yes")
        )

        val wazeMsg = CapturedMessage(
            id = "waze-1",
            groupName = "Family",
            senderName = "Mom",
            messageText = "Driving here now https://waze.com/ul?ll=32.0853,34.7818&navigate=yes",
            timestamp = ts,
            sourcePackage = "com.whatsapp"
        )
        val html = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(wazeMsg),
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = "Family"
        )
        assertTrue(
            html.contains(
                """<a class="wa-location-card" href="https://www.google.com/maps/search/?api=1&amp;query=32.0853,34.7818" target="_blank" rel="noopener noreferrer">"""
            )
        )
        assertFalse(html.contains("data-geo-uri="))
        assertTrue(html.contains(">Open in Google Maps</span>"))
    }

    @Test
    fun rendersWhatsAppStyledPollCardWithRadioCheckIndicatorsAndSubtitleWithoutViewVotesFooter() {
        val ts = 1_700_310_000_000L
        val pollMsg = CapturedMessage(
            id = "wa-poll-ui-1",
            groupName = "Mom",
            senderName = "You",
            messageText = "📊 Dinner?\n✓ Pizza (2)\n• Pasta (1)",
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            isFromSelf = true
        )
        val singleChoiceSameNameOptionPoll = CapturedMessage(
            id = "wa-poll-ui-2",
            groupName = "Mom",
            senderName = "You",
            messageText = "📊 Test\nSelect one\n✓ Test (2)\n• Tests (1)",
            timestamp = ts + 60_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true
        )
        val html = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Mom",
            messages = listOf(pollMsg, singleChoiceSameNameOptionPoll),
            zoneId = ZoneOffset.UTC
        )
        assertTrue(html.contains("""<div class="wa-poll-subtitle">Select one or more</div>"""))
        assertTrue(html.contains("""<div class="wa-poll-subtitle">Select one</div>"""))
        assertTrue(html.contains("""<span class="wa-poll-check" aria-label="Selected"><svg"""))
        assertFalse(html.contains("&#10003;"))
        assertTrue(html.contains("""<span class="wa-poll-radio" aria-hidden="true"></span>"""))
        assertTrue(html.contains("""<span class="wa-poll-opt-text">Pizza</span>"""))
        assertTrue(html.contains("""<span class="wa-poll-opt-text">Pasta</span>"""))
        assertTrue(html.contains("""<div class="wa-poll-question" dir="auto">Test</div>"""))
        assertTrue(html.contains("""<span class="wa-poll-opt-text">Test</span>"""))
        assertTrue(html.contains("""<span class="wa-poll-opt-text">Tests</span>"""))
        assertFalse(html.contains("wa-poll-view-votes"))
        assertFalse(html.contains("View votes"))
        assertTrue(html.contains(">3 votes total<"))
        assertTrue(html.contains("width:100%"))
        assertTrue(html.contains("width:50%"))
    }

    @Test
    fun filtersLocationUiNoiseOmitsBrokenLinksAndSkipsEmptyCards() {
        val ts = 1_700_320_000_000L
        val rawPinMsg = CapturedMessage(
            id = "pin-only",
            groupName = "Mom",
            senderName = "Mom",
            messageText = "📍 Location",
            timestamp = ts,
            sourcePackage = "com.whatsapp"
        )
        val forwardUiNoiseMsg = CapturedMessage(
            id = "ui-forward",
            groupName = "Mom",
            senderName = "Mom",
            messageText = "Forward to…",
            timestamp = ts + 10_000L,
            sourcePackage = "com.whatsapp"
        )
        val mapNoiseMsg = CapturedMessage(
            id = "ui-map",
            groupName = "Mom",
            senderName = "Mom",
            messageText = "Google Map\nmarker",
            timestamp = ts + 20_000L,
            sourcePackage = "com.whatsapp"
        )
        val blankBidiMsg = CapturedMessage(
            id = "blank-bidi",
            groupName = "Mom",
            senderName = "GhostSender",
            messageText = "\u200E\u200F   \uFE0F",
            timestamp = ts + 30_000L,
            sourcePackage = "com.whatsapp"
        )
        val unattachedSentPhotoPlaceholder = CapturedMessage(
            id = "sent-photo-no-media",
            groupName = "Mom",
            senderName = "Mom",
            messageText = "Sent a photo",
            timestamp = ts + 40_000L,
            sourcePackage = "com.whatsapp"
        )
        val unattachedSentVideoPlaceholder = CapturedMessage(
            id = "sent-video-no-media",
            groupName = "Mom",
            senderName = "Mom",
            messageText = "Sent a video",
            timestamp = ts + 50_000L,
            sourcePackage = "com.whatsapp"
        )

        assertTrue(HtmlGenerator.extractLocationQueries("📍 Forward to...\nGoogle Map\nmarker").isEmpty())
        assertTrue(HtmlGenerator.extractGoogleMapsSearchUrls("https://maps.google.com/?q=Forward%20to...").isEmpty())

        val testTargetDay = Instant.ofEpochMilli(ts).atZone(ZoneOffset.UTC).toLocalDate()
        val html = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Mom",
            messages = listOf(
                rawPinMsg,
                forwardUiNoiseMsg,
                mapNoiseMsg,
                blankBidiMsg,
                unattachedSentPhotoPlaceholder,
                unattachedSentVideoPlaceholder
            ),
            zoneId = ZoneOffset.UTC,
            targetDate = testTargetDay
        )
        assertTrue(html.contains("""<a class="wa-location-card" href="https://www.google.com/maps" target="_blank" rel="noopener noreferrer">"""))
        assertFalse(html.contains("data-geo-uri="))
        assertFalse(html.contains("wa-location-card-static"))
        assertTrue(html.contains("1 today"))
        assertTrue(html.contains("Open in Google Maps"))
        assertFalse(html.contains("geo:0,0?q="))
        assertFalse(html.contains("Forward to"))
        assertFalse(html.contains(">Google Map<"))
        assertFalse(html.contains("marker"))
        assertFalse(html.contains("GhostSender"))
        assertFalse(html.contains("Sent a photo"))
        assertFalse(html.contains("Sent a video"))
    }

    @Test
    fun generatesPendingDocumentCardBeforeDownloadAndUpgradesToOpenFileCardOnceAttached() {
        val ts = 1_710_000_000_000L
        val undownloadedDoc = CapturedMessage(
            id = "doc-pending-1",
            groupName = "Work",
            senderName = "Dana",
            messageText = "📄 deploy.tar.gz\n12 pages · 2.4 MB · TAR.GZ",
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            attachments = emptyList()
        )
        val pendingHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Work",
            messages = listOf(undownloadedDoc),
            zoneId = ZoneOffset.UTC
        )
        assertTrue(pendingHtml.contains("media-drive-card-pending"))
        assertTrue(pendingHtml.contains("TAR.GZ"))
        assertTrue(pendingHtml.contains("deploy.tar.gz"))
        assertTrue(pendingHtml.contains("12 pages • 2.4 MB"))
        assertTrue(pendingHtml.contains("Not yet downloaded on phone"))
        assertFalse(pendingHtml.contains(">Open File<"))

        val attachedDoc = undownloadedDoc.copy(
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.DOCUMENTS,
                    relativePath = "Documents/deploy.tar.gz",
                    mimeType = "application/gzip",
                    fileName = "deploy.tar.gz"
                )
            )
        )
        val attachedHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Work",
            messages = listOf(attachedDoc),
            zoneId = ZoneOffset.UTC
        )
        assertFalse(attachedHtml.contains("Not yet downloaded on phone"))
        assertTrue(attachedHtml.contains(">Open File<"))
        assertTrue(attachedHtml.contains("deploy.tar.gz"))

        assertTrue(HtmlGenerator.isLeakedUiOrSystemText("Open in Navigation"))
        assertTrue(HtmlGenerator.isMapUiChromeLabel("Open in Navigation"))
        assertTrue(HtmlGenerator.isLeakedUiOrSystemText("Open in Google Maps"))
        assertTrue(HtmlGenerator.isMapUiChromeLabel("Open in Google Maps"))
    }

    @Test
    fun formatsLocationCardWithPlaceNameAddressCoordinatesAndOmitsEmptyGeo() {
        val msg = CapturedMessage(
            id = "loc-hebrew-place",
            groupName = "Family",
            senderName = "Mom",
            messageText = "📍 גן לאומי נחל פולג\nשפיים, ישראל\n32.2612, 34.8456",
            timestamp = 1_700_000_000_000L,
            sourcePackage = "com.whatsapp"
        )
        val html = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(msg),
            zoneId = ZoneOffset.UTC
        )
        assertTrue(html.contains("<span class=\"wa-location-title\" dir=\"auto\">גן לאומי נחל פולג</span>"))
        assertTrue(html.contains("שפיים, ישראל"))
        assertTrue(html.contains("32.2612,34.8456"))
        assertTrue(html.contains("https://www.google.com/maps/search/?api=1&amp;query=32.2612,34.8456"))
        assertFalse(html.contains("<div class=\"message-body\""))
        assertFalse(html.contains("renderIosNavigationChooser"))
        assertFalse(html.contains("Apple Maps"))
        assertTrue(html.contains("Open in Google Maps"))
        assertFalse(html.contains("data-geo-uri="))

        // Hebrew forward variations are detected as noise and omitted
        assertTrue(HtmlGenerator.isForwardActionUiLabel("העבר"))
        assertTrue(HtmlGenerator.isForwardActionUiLabel("העבר אל..."))
        assertTrue(HtmlGenerator.isForwardActionUiLabel("העבר אל…"))
        assertTrue(HtmlGenerator.isForwardActionUiLabel("העברה אל"))
        assertTrue(HtmlGenerator.isNonAddressLocationUiNoise("העבר אל..."))
    }

    @Test
    fun deduplicatesHebrewPollOptionsPromotesLocationBelowLabelAndIncludesGasFrameCss() {
        val rawOptions = listOf(
            com.veltz_org.wadrivesync.data.model.PollOption("1", 0, isSelected = true),
            com.veltz_org.wadrivesync.data.model.PollOption("שתיים", 0, isSelected = true),
            com.veltz_org.wadrivesync.data.model.PollOption("שתיים 0", 0, isSelected = false),
            com.veltz_org.wadrivesync.data.model.PollOption("Test", 0, isSelected = false),
            com.veltz_org.wadrivesync.data.model.PollOption("Test", 0, isSelected = false)
        )
        val cleaned = com.veltz_org.wadrivesync.data.model.PollParser.deduplicateOptions(rawOptions)
        assertEquals(listOf("1", "שתיים", "Test"), cleaned.map { it.label })
        assertTrue(cleaned.none { it.isSelected })

        val stackedLocationMsg = CapturedMessage(
            id = "loc-stacked",
            groupName = "Family",
            senderName = "Mom",
            messageText = "📍 Location\nCafe Landwer\n10 Rothschild Blvd, Tel Aviv\n32.0632, 34.7704",
            timestamp = 1_700_000_000_000L,
            sourcePackage = "com.whatsapp"
        )
        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(stackedLocationMsg),
            zoneId = ZoneOffset.UTC
        )
        assertTrue(groupHtml.contains("<span class=\"wa-location-title\" dir=\"auto\">Cafe Landwer</span>"))
        assertTrue(groupHtml.contains("10 Rothschild Blvd, Tel Aviv"))
        assertTrue(groupHtml.contains("in-gas-frame"))
        assertTrue(groupHtml.contains("in-app-webview"))
    }

    @Test
    fun rendersCallCardsClickableReplyJumpTargetsAndPinnedBannerWithHighlightJs() {
        val baseTs = 1_700_200_000_000L
        val pinnedOriginal = CapturedMessage(
            id = "orig-1",
            groupName = "Team Chat",
            senderName = "~ Dana",
            messageText = "Please submit the permission form by Thursday",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            isFromSelf = false
        )
        val selfReply = CapturedMessage(
            id = "reply-1",
            groupName = "Team Chat",
            senderName = "You",
            messageText = "Submitted!",
            timestamp = baseTs + 30_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true,
            replyToSender = "~ Dana",
            replyToText = "Please submit the permission form by Thursday"
        )
        val outgoingCall = CapturedMessage(
            id = "call-1",
            groupName = "Team Chat",
            senderName = "You",
            messageText = "📹 Video call · 2 min",
            timestamp = baseTs + 60_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true
        )
        val missedVoiceCall = CapturedMessage(
            id = "call-2",
            groupName = "Team Chat",
            senderName = "Mom",
            messageText = "📞 Missed voice call",
            timestamp = baseTs + 90_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = false
        )

        val html = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Team Chat",
            messages = listOf(pinnedOriginal, selfReply, outgoingCall, missedVoiceCall),
            zoneId = ZoneOffset.UTC,
            pinnedMessage = com.veltz_org.wadrivesync.data.model.PinnedMessageInfo(
                messageText = "Please submit the permission form by Thursday",
                senderName = "~ Dana",
                updatedAtMs = baseTs + 5_000L
            )
        )

        // 1) Preserves ~ for non-contacts in rendered sender & quote
        assertTrue(html.contains(">~ Dana<"))
        // 2) Renders pinned banner right below header with jump target linking to pinnedOriginal
        assertTrue(html.contains("class=\"pinned-bar pinned-clickable\""))
        assertTrue(html.contains("data-jump-target=\"msg_g_orig-1\""))
        assertTrue(html.contains("~ Dana: Please submit the permission form by Thursday"))
        // 3) Renders clickable reply quote-box as a native anchor linking to original message ID and highlight keyframes
        assertTrue(html.contains("<a class=\"quote-box quote-jump\" href=\"#msg_g_orig-1\" data-jump-target=\"msg_g_orig-1\""))
        val origDayIso = Instant.ofEpochMilli(baseTs).atZone(ZoneOffset.UTC).toLocalDate().toString()
        assertTrue(html.contains("<article class=\"message-card\" id=\"msg_g_orig-1\" data-day-iso=\"$origDayIso\" data-msg-ts=\"$baseTs\">"))
        assertTrue(html.contains("jumpToMessageById"))
        assertTrue(html.contains("msg-jump-highlight"))
        // 4) Renders dedicated call cards (normal video call + red missed voice call)
        assertTrue(html.contains("<div class=\"wa-call-card\">"))
        assertTrue(html.contains("<span class=\"wa-call-title\">Video call</span>"))
        assertTrue(html.contains("<span class=\"wa-call-sub\" dir=\"auto\">2 min</span>"))
        assertTrue(html.contains("<div class=\"wa-call-card missed\">"))
        assertTrue(html.contains("<span class=\"wa-call-title\">Missed voice call</span>"))
        assertTrue(html.contains("<span class=\"wa-call-sub\" dir=\"auto\">Missed call</span>"))
    }

    @Test
    fun rendersSearchAndMediaFilterToolbarWithCategoryTagsAndLazyThumbnails() {
        val baseTs = 1_700_400_000_000L
        val docMsg = CapturedMessage(
            id = "f-doc",
            groupName = "Class",
            senderName = "~ Teacher",
            messageText = "📄 syllabus.pdf",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.DOCUMENTS,
                    relativePath = "Documents/syllabus.pdf",
                    mimeType = "application/pdf",
                    fileName = "syllabus.pdf"
                )
            )
        )
        val photoMsg = CapturedMessage(
            id = "f-photo",
            groupName = "Class",
            senderName = "You",
            messageText = "📷 Photo",
            timestamp = baseTs + 10_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true,
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    relativePath = "Images/photo.jpg",
                    mimeType = "image/jpeg",
                    fileName = "photo.jpg"
                )
            )
        )
        val linkMsg = CapturedMessage(
            id = "f-link",
            groupName = "Class",
            senderName = "Mom",
            messageText = "Check https://example.com/notes",
            timestamp = baseTs + 20_000L,
            sourcePackage = "com.whatsapp"
        )
        val locMsg = CapturedMessage(
            id = "f-loc",
            groupName = "Class",
            senderName = "Mom",
            messageText = "📍 Habima Square\nTel Aviv",
            timestamp = baseTs + 30_000L,
            sourcePackage = "com.whatsapp"
        )

        val html = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Class",
            messages = listOf(docMsg, photoMsg, linkMsg, locMsg),
            zoneId = ZoneOffset.UTC,
            imageDataUriProvider = { _, att ->
                if (att.fileName == "photo.jpg") "data:image/jpeg;base64,AAA" else null
            }
        )

        val dayIso = Instant.ofEpochMilli(baseTs).atZone(ZoneOffset.UTC).toLocalDate().toString()
        assertTrue(html.contains("""id="wa-search-toggle""""))
        assertTrue(html.contains("""id="wa-filter-bar" role="search" hidden"""))
        assertTrue(html.contains("""id="wa-search-input""""))
        assertTrue(html.contains("""id="wa-drawer-close""""))
        assertTrue(html.contains("""data-filter="all""""))
        assertTrue(html.contains("""data-filter="docs""""))
        assertTrue(html.contains("""data-filter="photos""""))
        assertTrue(html.contains("""data-filter="links""""))
        assertTrue(html.contains("""data-filter="locations""""))
        assertTrue(html.contains("""id="msg_g_f-doc" data-day-iso="$dayIso" data-msg-ts="$baseTs" data-msg-cats="docs""""))
        assertTrue(html.contains("""id="msg_g_f-photo" data-day-iso="$dayIso" data-msg-ts="${baseTs + 10_000L}" data-msg-cats="photos""""))
        assertTrue(html.contains("""id="msg_g_f-link" data-day-iso="$dayIso" data-msg-ts="${baseTs + 20_000L}" data-msg-cats="links""""))
        assertTrue(html.contains("""id="msg_g_f-loc" data-day-iso="$dayIso" data-msg-ts="${baseTs + 30_000L}" data-msg-cats="locations""""))
        assertTrue(html.contains("""loading="lazy" decoding="async""""))
        assertTrue(html.contains("applyMessageFilters"))
        assertTrue(html.contains("resetMessageFilters"))
        assertTrue(html.contains("""id="wa-filter-empty""""))
    }

    @Test
    fun countsOnlyTodayMessagesAcrossMidnightAndCleansStrayCameraLocationPrefixAndLocksViewportChrome() {
        val yesterdayTs = 1_700_000_000_000L // 2023-11-14 UTC
        val todayTs1 = yesterdayTs + 24 * 3_600_000L // 2023-11-15 UTC
        val todayTs2 = todayTs1 + 30_000L
        val todayDate = Instant.ofEpochMilli(todayTs1).atZone(ZoneOffset.UTC).toLocalDate()
        val tomorrowDate = todayDate.plusDays(1)

        val msgs = listOf(
            CapturedMessage("old-1", "Mom", "Mom", "Yesterday hi", yesterdayTs, "com.whatsapp"),
            CapturedMessage("new-1", "Mom", "You", "📷 📍 Location", todayTs1, "com.whatsapp", isFromSelf = true),
            CapturedMessage("new-2", "Mom", "Mom", "Still here today", todayTs2, "com.whatsapp")
        )
        val summary = TrackedGroupSummary(
            name = "Mom",
            folderName = "Mom",
            messageCount = msgs.size,
            lastMessage = msgs.last()
        )

        val groupHtmlToday = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Mom",
            messages = msgs,
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            targetDate = todayDate
        )
        val indexHtmlToday = HtmlGenerator.generateIndexHtml(
            groups = listOf(summary),
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf("Mom" to msgs),
            forDrive = true,
            targetDate = todayDate
        )
        val indexHtmlTomorrow = HtmlGenerator.generateIndexHtml(
            groups = listOf(summary),
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf("Mom" to msgs),
            forDrive = true,
            targetDate = tomorrowDate
        )

        // Daily counts reflect only today's messages and hide cleanly when 0 across midnight
        assertTrue(groupHtmlToday.contains("""<span class="msg-count">2 today</span>"""))
        assertTrue(indexHtmlToday.contains("""<span class="badge">2 today</span>"""))
        assertTrue(indexHtmlTomorrow.contains("""<span class="badge" hidden></span>"""))
        assertFalse(indexHtmlTomorrow.contains("0 today"))
        assertFalse(groupHtmlToday.contains("3 messages"))
        assertFalse(indexHtmlToday.contains("wa-filter-bar"))

        // Legacy "📷 📍 Location" renders cleanly as a Location card without camera icon or raw text body
        assertTrue(groupHtmlToday.contains("""class="wa-location-card""""))
        assertTrue(groupHtmlToday.contains("Shared Location"))
        assertFalse(groupHtmlToday.contains("&#128247;"))
        assertFalse(groupHtmlToday.contains("📷"))

        // Viewport-locked flex shell eliminates position:sticky & shares SPA hooks with DriveLinkerScript
        assertTrue(groupHtmlToday.contains("""<div id="top-chrome" class="top-chrome">"""))
        assertTrue(groupHtmlToday.contains("""<main id="messages-scroll" class="messages""""))
        assertTrue(groupHtmlToday.contains(".filter-toolbar[hidden]"))
        assertFalse(groupHtmlToday.contains("position: sticky;"))

        val script = DriveLinkerScript.SCRIPT_CONTENT
        assertTrue(script.contains("wa_view_v17:"))
        assertTrue(script.contains("#wa-spa-root[data-view-kind=\"group\"]"))
        assertTrue(script.contains("__waInitMessagesView"))
        assertTrue(script.contains("__waRefreshTodayCounts"))
    }

    @Test
    fun rendersNamedNearbyPlaceWithDotSeparatorAsLocationCardAndFilterCategory() {
        val ts = 1_700_600_000_000L
        val barePinMsg = CapturedMessage(
            id = "loc-bare-same-min",
            groupName = "Family",
            senderName = "You",
            messageText = "📍 Location",
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            isFromSelf = true
        )
        val nearbyPlaceMsg = CapturedMessage(
            id = "loc-nearby-same-min",
            groupName = "Family",
            senderName = "You",
            messageText = "📍 Samsaxuri · Derech Sheba 84, Ramat Gan, Israel",
            timestamp = ts + 1_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true
        )
        val html = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(barePinMsg, nearbyPlaceMsg),
            zoneId = ZoneOffset.UTC
        )
        assertTrue(html.contains("""<a class="wa-location-card" href="https://www.google.com/maps" target="_blank" rel="noopener noreferrer">"""))
        assertTrue(
            html.contains("""<a class="wa-location-card" href="https://www.google.com/maps/search/?api=1&amp;query=Samsaxuri%2C+Derech+Sheba+84%2C+Ramat+Gan%2C+Israel"""") ||
                html.contains("""<a class="wa-location-card" href="https://www.google.com/maps/search/?api=1&amp;query=Samsaxuri%2C%20Derech%20Sheba%2084%2C%20Ramat%20Gan%2C%20Israel"""")
        )
        assertTrue(html.contains("""<span class="wa-location-title" dir="auto">Samsaxuri</span>"""))
        assertTrue(html.contains("""<span class="wa-location-subtitle" dir="auto">Derech Sheba 84, Ramat Gan, Israel</span>"""))
        assertTrue(html.contains(">Open in Google Maps</span>"))
        assertTrue(html.contains("""data-msg-cats="locations""""))
    }

    @Test
    fun embedsRealMapThumbnailInsideLocationCardAndRemovesDuplicateBottomThumbnail() {
        val ts = 1_700_650_000_000L
        val dataUri = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/"
        val cafeWithMap = CapturedMessage(
            id = "loc-sample-cafe",
            groupName = "Family",
            senderName = "You",
            messageText = "📍 קפה לדוגמה · רחוב מרכזי 12",
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            isFromSelf = true,
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    relativePath = "Images/wa_loc_cafe.jpg",
                    mimeType = "image/jpeg",
                    fileName = "wa_loc_cafe.jpg",
                    thumbnailDataUri = dataUri
                )
            )
        )
        val fallbackNoMap = CapturedMessage(
            id = "loc-fallback-svg",
            groupName = "Family",
            senderName = "Mom",
            messageText = "📍 Location",
            timestamp = ts + 60_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = false
        )

        val htmlWithProvider = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(cafeWithMap),
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            imageDataUriProvider = { _, att -> att.thumbnailDataUri }
        )
        // Always render crisp green SVG map preview inside .wa-location-card and suppress raw map thumbnails completely
        assertTrue(htmlWithProvider.contains("""<span class="wa-location-map-preview">"""))
        assertTrue(htmlWithProvider.contains("""<svg class="wa-location-grid""""))
        assertFalse(htmlWithProvider.contains("""has-real-map"""))
        assertFalse(htmlWithProvider.contains("""<img class="wa-location-map-img""""))
        assertFalse(htmlWithProvider.contains("""class="media-thumb-link""""))
        assertFalse(htmlWithProvider.contains("""class="media-list""""))
        assertTrue(htmlWithProvider.contains("""data-msg-cats="locations""""))
        assertFalse(htmlWithProvider.contains("""photos locations"""))
        assertFalse(htmlWithProvider.contains("""data-msg-cats="photos""""))
        assertFalse(htmlWithProvider.contains("""class="message-body""""))

        val htmlWithInlineThumbOnly = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(cafeWithMap),
            zoneId = ZoneOffset.UTC
        )
        assertTrue(htmlWithInlineThumbOnly.contains("""<svg class="wa-location-grid""""))
        assertFalse(htmlWithInlineThumbOnly.contains("""<img class="wa-location-map-img""""))
        assertFalse(htmlWithInlineThumbOnly.contains("""class="media-thumb-link""""))

        val htmlFallbackOnly = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(fallbackNoMap),
            zoneId = ZoneOffset.UTC
        )
        assertTrue(htmlFallbackOnly.contains("""<span class="wa-location-map-preview">"""))
        assertTrue(htmlFallbackOnly.contains("""<svg class="wa-location-grid""""))
        assertFalse(htmlFallbackOnly.contains("""<img class="wa-location-map-img""""))

        assertEquals(
            "Location: קפה לדוגמה · רחוב מרכזי 12",
            HtmlGenerator.formatCardPreviewText(cafeWithMap)
        )
    }

    @Test
    fun stripsAttributionDomainsAndHidesRedundantLocationBodyAboveCard() {
        val ts = 1_700_700_000_000L
        val cafeWithDomain = CapturedMessage(
            id = "loc-cafe-wolt",
            groupName = "Dad",
            senderName = "Dad",
            messageText = "📍 קפה לדוגמה\nMain Street 15, Example City\nwolt.com",
            timestamp = ts,
            sourcePackage = "com.whatsapp"
        )
        val appleMapsLoc = CapturedMessage(
            id = "loc-apple-domain",
            groupName = "Dad",
            senderName = "You",
            messageText = "📍 Central Market · Example City · maps.apple.com",
            timestamp = ts + 60_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true
        )
        val noteWithDomainLoc = CapturedMessage(
            id = "loc-note-wolt",
            groupName = "Dad",
            senderName = "Dad",
            messageText = "Order from here for dinner\n📍 קפה לדוגמה · Main Street 15\nwolt.com",
            timestamp = ts + 120_000L,
            sourcePackage = "com.whatsapp"
        )

        val cafeQueries = HtmlGenerator.extractLocationQueries(cafeWithDomain.messageText)
        assertTrue(cafeQueries.isNotEmpty())
        assertFalse(cafeQueries.any { it.contains("wolt.com", ignoreCase = true) })
        val marketUrl = HtmlGenerator.buildGoogleMapsSearchUrl("Central Market, Example City, maps.apple.com").orEmpty()
        assertFalse(marketUrl.contains("maps.apple.com", ignoreCase = true))

        val html = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Dad",
            messages = listOf(cafeWithDomain, appleMapsLoc, noteWithDomainLoc),
            zoneId = ZoneOffset.UTC
        )
        assertFalse(html.contains("wolt.com"))
        assertFalse(html.contains("maps.apple.com"))
        // Redundant location-only .message-body blocks above .wa-location-card are hidden
        assertFalse(html.contains("<div class=\"message-body\" dir=\"auto\">Main Street"))
        assertFalse(html.contains("<div class=\"message-body\" dir=\"auto\">Central Market"))
        // Genuine separate user note stays rendered in .message-body above .wa-location-card
        assertTrue(html.contains("<div class=\"message-body\" dir=\"auto\">Order from here for dinner</div>"))

        // Wrapped domain tokens like (wolt.com) / (maps.apple.com) + long stacked street lines are cleaned & hidden from .message-body
        val wrappedDomainLongAddress = CapturedMessage(
            id = "loc-wrapped-domain",
            groupName = "Dad",
            senderName = "Dad",
            messageText = "📍 קפה לדוגמה\nMain Street 15, Example City, Central District, Country\n(wolt.com)",
            timestamp = ts + 180_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    relativePath = "Images/wa_pic_thumb.jpg",
                    mimeType = "image/jpeg",
                    fileName = "wa_pic_thumb.jpg",
                    thumbnailDataUri = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQ=="
                )
            )
        )
        val wrappedHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Dad",
            messages = listOf(wrappedDomainLongAddress),
            zoneId = ZoneOffset.UTC
        )
        assertFalse(wrappedHtml.contains("wolt.com"))
        assertFalse(wrappedHtml.contains("<div class=\"message-body\""))
        assertFalse(wrappedHtml.contains("wa_pic_thumb.jpg"))
        assertFalse(wrappedHtml.contains("data-msg-cats=\"photos"))
        assertTrue(wrappedHtml.contains("wa-location-grid"))
        assertTrue(wrappedHtml.contains("Central+District"))
    }

    @Test
    fun rendersCleanCircularInitialAvatarsOnLeftSideInIndexHtmlWithoutDistortedImages() {
        val sampleAvatar = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQ=="
        val groups = listOf(
            com.veltz_org.wadrivesync.data.model.TrackedGroupSummary(
                name = "קבוצת לימוד",
                whatsappTitle = "קבוצת לימוד",
                displayName = "קבוצת לימוד",
                folderName = "StudyGroup",
                messageCount = 3,
                lastMessage = null,
                avatarDataUri = sampleAvatar
            ),
            com.veltz_org.wadrivesync.data.model.TrackedGroupSummary(
                name = "Team Lunch",
                whatsappTitle = "Team Lunch",
                displayName = "Team Lunch",
                folderName = "TeamLunch",
                messageCount = 1,
                lastMessage = null,
                avatarDataUri = null
            )
        )
        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = groups,
            zoneId = ZoneOffset.UTC,
            forDrive = false
        )
        assertTrue(indexHtml.contains("""<div class="group-card-row">"""))
        assertFalse("Legacy bitmap avatarDataUri must not render distorted <img>", indexHtml.contains("""<img class="group-avatar-img""""))
        assertTrue(indexHtml.contains("""<span class="group-avatar group-avatar-fallback""""))
        assertTrue(indexHtml.contains(""">ק</span>"""))
        assertTrue(indexHtml.contains(""">T</span>"""))
        assertTrue(indexHtml.indexOf("group-avatar") < indexHtml.indexOf("group-card-content"))
    }

    @Test
    fun rendersVideoCallsDistinctFromVoiceCallsAndHandlesViewOnceContactsStickers() {
        val baseTs = Instant.parse("2026-11-20T14:00:00Z").toEpochMilli()
        val videoCallMsg = CapturedMessage(
            id = "call-v1",
            groupName = "Family",
            senderName = "You",
            messageText = "📹 Video call · 3 min",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            isFromSelf = true
        )
        val missedVideoMsg = CapturedMessage(
            id = "call-v2",
            groupName = "Family",
            senderName = "Mom",
            messageText = "📹 Missed video call",
            timestamp = baseTs + 60_000L,
            sourcePackage = "com.whatsapp"
        )
        val voiceCallMsg = CapturedMessage(
            id = "call-a1",
            groupName = "Family",
            senderName = "Mom",
            messageText = "📞 Voice call · 1 min",
            timestamp = baseTs + 120_000L,
            sourcePackage = "com.whatsapp"
        )
        val viewOnceMsg = CapturedMessage(
            id = "vo1",
            groupName = "Family",
            senderName = "Mom",
            messageText = "📷 View once photo",
            timestamp = baseTs + 180_000L,
            sourcePackage = "com.whatsapp"
        )
        val contactMsg = CapturedMessage(
            id = "ct1",
            groupName = "Family",
            senderName = "Mom",
            messageText = "👤 Contact · Alice Cohen",
            timestamp = baseTs + 240_000L,
            sourcePackage = "com.whatsapp"
        )
        val stickerThumb = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQ=="
        val stickerMsg = CapturedMessage(
            id = "st1",
            groupName = "Family",
            senderName = "Mom",
            messageText = "✨ Sticker",
            timestamp = baseTs + 300_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.STICKERS,
                    relativePath = "Stickers/STK-01.webp",
                    mimeType = "image/webp",
                    fileName = "STK-01.webp",
                    thumbnailDataUri = stickerThumb
                )
            )
        )

        val html = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(videoCallMsg, missedVideoMsg, voiceCallMsg, viewOnceMsg, contactMsg, stickerMsg),
            zoneId = ZoneOffset.UTC
        )
        // Video call renders video camera SVG, distinct missed class, and NO false "photos" category
        assertTrue(html.contains("M17 10.5V7c0-.55"))
        assertTrue(html.contains("M6.62 10.79a15.05"))
        assertTrue(html.contains("""<div class="wa-call-card missed">"""))
        assertTrue(html.contains("""<span class="wa-call-title">Missed video call</span>"""))
        assertTrue(html.contains("""<span class="wa-call-title">Video call</span>"""))
        assertTrue(html.contains("""<span class="wa-call-title">Voice call</span>"""))
        assertFalse(html.contains("data-msg-cats=\"photos\"><div class=\"message-header\">") || html.indexOf("Video call") < 0)

        // View Once & Contact messages remain visible even without file attachments and emit zero app emojis
        assertTrue(html.contains("View once photo"))
        assertFalse(html.contains("&#128247;"))
        assertTrue(html.contains("Alice Cohen"))
        assertFalse(html.contains("&#128100;"))

        // Sticker with thumbnail renders inline image; Hebrew GIF placeholder strips cleanly when video attached
        assertTrue(html.contains("""<img class="media-thumb-img" src="$stickerThumb""""))

        val gifAttachedMsg = CapturedMessage(
            id = "gif1",
            groupName = "Family",
            senderName = "Mom",
            messageText = "גיף",
            timestamp = baseTs + 360_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.VIDEOS,
                    relativePath = "Videos/VID-GIF.mp4",
                    mimeType = "video/mp4",
                    fileName = "VID-GIF.mp4"
                )
            )
        )
        assertEquals("GIF", HtmlGenerator.formatCardPreviewText(gifAttachedMsg))
    }

    @Test
    fun replyQuotesAreClickableForPhotosVideosPdfsVoiceAndShortText() {
        val baseTs = 1_700_850_000_000L
        val photoMsg = CapturedMessage(
            id = "p1",
            groupName = "Mom",
            senderName = "Mom",
            messageText = "",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    relativePath = "Images/IMG-1.jpg",
                    mimeType = "image/jpeg",
                    fileName = "IMG-1.jpg"
                )
            )
        )
        val videoMsg = CapturedMessage(
            id = "v1",
            groupName = "Mom",
            senderName = "Mom",
            messageText = "🎥 Video",
            timestamp = baseTs + 10_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.VIDEOS,
                    relativePath = "Videos/VID-1.mp4",
                    mimeType = "video/mp4",
                    fileName = "VID-1.mp4"
                )
            )
        )
        val pdfMsg = CapturedMessage(
            id = "d1",
            groupName = "Mom",
            senderName = "Mom",
            messageText = "📄 invoice_2026.pdf · 2 pages",
            timestamp = baseTs + 20_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.DOCUMENTS,
                    relativePath = "Documents/invoice_2026.pdf",
                    mimeType = "application/pdf",
                    fileName = "invoice_2026.pdf"
                )
            )
        )
        val voiceMsg = CapturedMessage(
            id = "a1",
            groupName = "Mom",
            senderName = "Mom",
            messageText = "",
            timestamp = baseTs + 30_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.VOICEMAILS,
                    relativePath = "Voicemails/AUD-1.opus",
                    mimeType = "audio/ogg",
                    fileName = "AUD-1.opus"
                )
            )
        )
        val shortMsg = CapturedMessage(
            id = "s1",
            groupName = "Mom",
            senderName = "Mom",
            messageText = "OK",
            timestamp = baseTs + 40_000L,
            sourcePackage = "com.whatsapp"
        )
        val replies = listOf(
            CapturedMessage(id = "r_photo", groupName = "Mom", senderName = "You", messageText = "nice pic", timestamp = baseTs + 50_000L, sourcePackage = "com.whatsapp", isFromSelf = true, replyToSender = "Mom", replyToText = "📷 Photo"),
            CapturedMessage(id = "r_video", groupName = "Mom", senderName = "You", messageText = "cool vid", timestamp = baseTs + 60_000L, sourcePackage = "com.whatsapp", isFromSelf = true, replyToSender = "Mom", replyToText = "Video (0:15)"),
            CapturedMessage(id = "r_pdf_name", groupName = "Mom", senderName = "You", messageText = "got pdf", timestamp = baseTs + 70_000L, sourcePackage = "com.whatsapp", isFromSelf = true, replyToSender = "Mom", replyToText = "invoice_2026.pdf · 2 pages"),
            CapturedMessage(id = "r_pdf_label", groupName = "Mom", senderName = "You", messageText = "thanks", timestamp = baseTs + 80_000L, sourcePackage = "com.whatsapp", isFromSelf = true, replyToSender = "Mom", replyToText = "PDF"),
            CapturedMessage(id = "r_voice", groupName = "Mom", senderName = "You", messageText = "heard it", timestamp = baseTs + 90_000L, sourcePackage = "com.whatsapp", isFromSelf = true, replyToSender = "Mom", replyToText = "Voice message (0:12)"),
            CapturedMessage(id = "r_short", groupName = "Mom", senderName = "You", messageText = "great", timestamp = baseTs + 100_000L, sourcePackage = "com.whatsapp", isFromSelf = true, replyToSender = "Mom", replyToText = "OK")
        )
        val html = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Mom",
            messages = listOf(photoMsg, videoMsg, pdfMsg, voiceMsg, shortMsg) + replies,
            zoneId = ZoneOffset.UTC
        )
        assertTrue(html.contains("""data-jump-target="msg_g_p1""""))
        assertTrue(html.contains("""data-jump-target="msg_g_v1""""))
        assertTrue(html.contains("""data-jump-target="msg_g_d1""""))
        assertTrue(html.contains("""data-jump-target="msg_g_a1""""))
        assertTrue(html.contains("""data-jump-target="msg_g_s1""""))
        assertFalse(html.contains("""class="quote-box" style="""))
        assertTrue(html.contains("scroller.scrollHeight > scroller.clientHeight + 4"))
    }

    @Test
    fun rendersContactAndEventCardsHandlesPreArchivePinsAndRepliesAndResolvesMediaJumps() {
        val baseTs = 1_700_900_000_000L
        val reportPdfMsg = CapturedMessage(
            id = "pdf_archived",
            groupName = "Work",
            senderName = "Dana",
            messageText = "📄 My_Report_2026.pdf",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.DOCUMENTS,
                    relativePath = "Documents/My_Report_2026.pdf",
                    mimeType = "application/pdf",
                    fileName = "My_Report_2026.pdf"
                )
            )
        )
        val contactCardMsg = CapturedMessage(
            id = "contact_card_1",
            groupName = "Work",
            senderName = "Dana",
            messageText = "👤 Contact · Alice Cohen and 2 other contacts\n+972 50-111-2233",
            timestamp = baseTs + 10_000L,
            sourcePackage = "com.whatsapp"
        )
        val plainPhoneTextMsg = CapturedMessage(
            id = "plain_phone_1",
            groupName = "Work",
            senderName = "Dana",
            messageText = "Call me at +972 50-999-8877 when you arrive",
            timestamp = baseTs + 20_000L,
            sourcePackage = "com.whatsapp"
        )
        val eventCardMsg = CapturedMessage(
            id = "event_card_1",
            groupName = "Work",
            senderName = "Dana",
            messageText = "📅 Q4 Launch Review\nTomorrow, 18:00\nBoardroom B\nBring final deck",
            timestamp = baseTs + 30_000L,
            sourcePackage = "com.whatsapp"
        )
        val replyToSpacedPdf = CapturedMessage(
            id = "reply_pdf_spaced",
            groupName = "Work",
            senderName = "You",
            messageText = "Reviewed the PDF",
            timestamp = baseTs + 40_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true,
            replyToSender = "Dana",
            replyToText = "📄 My Report 2026.pdf • 2 pages • 140 KB • PDF"
        )
        val replyToEvent = CapturedMessage(
            id = "reply_event",
            groupName = "Work",
            senderName = "You",
            messageText = "I'll be there",
            timestamp = baseTs + 50_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true,
            replyToSender = "Dana",
            replyToText = "📅 Q4 Launch Review"
        )
        val replyToPreAppPdf = CapturedMessage(
            id = "reply_pre_app_pdf",
            groupName = "Work",
            senderName = "You",
            messageText = "Following up on that older file",
            timestamp = baseTs + 60_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true,
            replyToSender = "Dana",
            replyToText = "📄 old_pre_app_contract_2024.pdf • 5 pages • PDF"
        )

        val htmlWithPreAppPin = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Work",
            messages = listOf(
                reportPdfMsg,
                contactCardMsg,
                plainPhoneTextMsg,
                eventCardMsg,
                replyToSpacedPdf,
                replyToEvent,
                replyToPreAppPdf
            ),
            zoneId = ZoneOffset.UTC,
            pinnedMessage = com.veltz_org.wadrivesync.data.model.PinnedMessageInfo(
                messageText = "📄 pre_install_guidelines.pdf",
                senderName = "Dana",
                updatedAtMs = baseTs
            )
        )

        // Contact card and Event card render with dedicated card classes, no tel:/Call button, while plain phone text stays .message-body
        assertTrue(htmlWithPreAppPin.contains("""class="wa-contact-card wa-contact-has-actions""""))
        assertTrue(htmlWithPreAppPin.contains("https://wa.me/972501112233"))
        assertTrue(htmlWithPreAppPin.contains("""class="wa-contact-cta wa-contact-cta-copy""""))
        assertFalse(htmlWithPreAppPin.contains("tel:"))
        assertFalse(htmlWithPreAppPin.contains("wa-contact-cta-call"))
        assertTrue(htmlWithPreAppPin.contains("Alice Cohen and 2 other contacts"))
        assertTrue(htmlWithPreAppPin.contains("""class="wa-event-card""""))
        assertTrue(htmlWithPreAppPin.contains("Q4 Launch Review"))
        assertTrue(htmlWithPreAppPin.contains("Tomorrow, 18:00"))
        assertTrue(htmlWithPreAppPin.contains("Boardroom B"))
        assertTrue(htmlWithPreAppPin.contains("""<div class="message-body" dir="auto">Call me at +972 50-999-8877 when you arrive</div>"""))

        // Reply to PDF with spaces and trailing "• 2 pages • 140 KB • PDF" jumps to My_Report_2026.pdf
        assertTrue(htmlWithPreAppPin.contains("""data-jump-target="msg_g_pdf_archived""""))
        // Reply to Event card jumps to event_card_1
        assertTrue(htmlWithPreAppPin.contains("""data-jump-target="msg_g_event_card_1""""))

        // Pre-app PDF reply and pre-app pinned PDF do NOT false-match onto My_Report_2026.pdf; they render unarchived indicators
        assertTrue(htmlWithPreAppPin.contains("""class="pinned-bar pinned-unarchived""""))
        assertTrue(htmlWithPreAppPin.contains("""data-unarchived-jump="pin""""))
        assertTrue(htmlWithPreAppPin.contains("""<span class="pinned-unarchived-badge">Pre-archive</span>"""))
        assertTrue(htmlWithPreAppPin.contains("""data-unarchived-jump="reply""""))
        assertTrue(htmlWithPreAppPin.contains("toggleInlineVoicePlayback"))
        assertTrue(htmlWithPreAppPin.contains("function closestEl(node, selector)"))

        // Crisp 192px group avatar target size & version formatting
        assertEquals(192, com.veltz_org.wadrivesync.data.media.MediaSyncHelper.GROUP_AVATAR_SIZE_PX)
        assertEquals("v1.0.82", com.veltz_org.wadrivesync.ui.screens.formatVersionWithStableLabel("1.0.82"))
        assertEquals("v1.0.88", com.veltz_org.wadrivesync.ui.screens.formatVersionWithStableLabel("1.0.88"))
        assertEquals("v1.0.89", com.veltz_org.wadrivesync.ui.screens.formatVersionWithStableLabel("1.0.89"))
    }

    @Test
    fun unifiedViewerStylesClickableWhatsAppContactsAndReliableCoordinateLocations() {
        val ts = 1_700_800_000_000L

        // 1) Phone normalization & wa.me / whatsapp:// URI building
        assertEquals("972501112233", HtmlGenerator.normalizePhoneForWhatsApp("+972 50-111-2233"))
        assertEquals("15552345678", HtmlGenerator.normalizePhoneForWhatsApp("+1 (555) 234-5678"))
        assertEquals("447700900077", HtmlGenerator.normalizePhoneForWhatsApp("0044 7700 900077"))
        assertEquals("972501234567", HtmlGenerator.normalizePhoneForWhatsApp("050-123-4567", hintText = "יוסי כהן"))
        assertEquals("https://wa.me/972501112233", HtmlGenerator.buildWhatsAppChatUrl("+972 50-111-2233"))

        // 2) Reliable coordinate & direct Maps URL extraction (priority: coords -> direct URL -> place name)
        assertEquals(
            "32.0743,34.7921",
            HtmlGenerator.extractCoordinatesPair(
                "https://www.google.com/maps/place/Azrieli+Center/@32.0740,34.7918,17z/data=!3m1!4b1!4m6!3m5!1s0x0!8m2!3d32.0743!4d34.7921"
            )
        )
        assertEquals(
            "32.0853,34.7818",
            HtmlGenerator.extractCoordinatesPair("geo:32.0853,34.7818?q=Azrieli+Center")
        )
        assertEquals(
            "https://www.google.com/maps/search/?api=1&query=32.0853,34.7818",
            HtmlGenerator.buildGoogleMapsSearchUrl("Azrieli Center, 32.0853, 34.7818")
        )
        assertEquals(
            "https://maps.app.goo.gl/abc123XYZ",
            HtmlGenerator.buildGoogleMapsSearchUrl("https://maps.app.goo.gl/abc123XYZ")
        )
        // Trunk-zero & Israeli/international phone normalization
        assertEquals(
            "972500000101",
            HtmlGenerator.normalizePhoneForWhatsApp("+972 (0)50-000-0101", defaultCountryDialCode = null)
        )
        assertEquals(
            "447700900123",
            HtmlGenerator.normalizePhoneForWhatsApp("0044 7700 900123", defaultCountryDialCode = null)
        )
        assertEquals(
            "tel:+972500000101",
            HtmlGenerator.buildTelHref("050-000-0101", "972500000101", defaultCountryDialCode = "972")
        )
        assertEquals(
            "tel:0401234567",
            HtmlGenerator.buildTelHref("040-123-4567", "0401234567", defaultCountryDialCode = null)
        )
        assertTrue(HtmlGenerator.extractContactPhones("Date: 2026-11-22").isEmpty())
        // stripTrailingLocationAttributionDomain never strips Google Maps or Waze URLs
        assertEquals(
            "Meet here https://maps.app.goo.gl/abc123XYZ",
            HtmlGenerator.stripTrailingLocationAttributionDomain("Meet here https://maps.app.goo.gl/abc123XYZ")
        )

        val singleContact = CapturedMessage(
            id = "c_single",
            groupName = "Family",
            senderName = "Dana",
            messageText = "👤 Contact · Noa Levi\n+972 50-111-2233",
            timestamp = ts,
            sourcePackage = "com.whatsapp"
        )
        val multiContact = CapturedMessage(
            id = "c_multi",
            groupName = "Family",
            senderName = "Dana",
            messageText = "👤 Contact · 2 contacts\n+972 52-111-2222\n+972 54-333-4444",
            timestamp = ts + 10_000L,
            sourcePackage = "com.whatsapp"
        )
        val pinUrlLoc = CapturedMessage(
            id = "loc_data_pin",
            groupName = "Family",
            senderName = "Mom",
            messageText = "📍 Azrieli Center\nhttps://www.google.com/maps/place/Azrieli+Center/@32.0740,34.7918,17z/data=!3m1!4b1!4m6!3m5!1s0x0!8m2!3d32.0743!4d34.7921",
            timestamp = ts + 20_000L,
            sourcePackage = "com.whatsapp"
        )
        val shortUrlLoc = CapturedMessage(
            id = "loc_short",
            groupName = "Family",
            senderName = "Mom",
            messageText = "📍 https://maps.app.goo.gl/abc123XYZ",
            timestamp = ts + 30_000L,
            sourcePackage = "com.whatsapp"
        )

        val messagesHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(singleContact, multiContact, pinUrlLoc, shortUrlLoc),
            zoneId = ZoneOffset.UTC
        )
        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(
                TrackedGroupSummary(
                    name = "Family",
                    folderName = "Family",
                    messageCount = 4,
                    lastMessage = shortUrlLoc,
                    whatsappTitle = "Family",
                    displayName = "Family"
                )
            ),
            zoneId = ZoneOffset.UTC
        )

        // Clickable single & multi contact links opening directly in WhatsApp + Copy button (NO Call / tel: button)
        assertTrue(messagesHtml.contains("""<div class="wa-contact-card wa-contact-has-actions">"""))
        assertTrue(messagesHtml.contains("""<a class="wa-contact-top wa-contact-top-link" href="https://wa.me/972501112233" data-wa-uri="whatsapp://send?phone=972501112233" data-fallback-url="https://wa.me/972501112233" target="_blank" rel="noopener noreferrer">"""))
        assertTrue(messagesHtml.contains("""<a class="wa-contact-cta" href="https://wa.me/972501112233" data-wa-uri="whatsapp://send?phone=972501112233" data-fallback-url="https://wa.me/972501112233" target="_blank" rel="noopener noreferrer">"""))
        assertTrue(messagesHtml.contains(">Message on WhatsApp</span>"))
        assertTrue(messagesHtml.contains("""class="wa-contact-cta wa-contact-cta-copy" data-copy-text="+972 50-111-2233""""))
        assertTrue(messagesHtml.contains("""href="https://wa.me/972521112222" data-wa-uri="whatsapp://send?phone=972521112222""""))
        assertTrue(messagesHtml.contains("""data-copy-text="+972 52-111-2222""""))
        assertTrue(messagesHtml.contains("""href="https://wa.me/972543334444" data-wa-uri="whatsapp://send?phone=972543334444""""))
        assertTrue(messagesHtml.contains("""data-copy-text="+972 54-333-4444""""))
        assertFalse(messagesHtml.contains("href=\"tel:"))
        assertFalse(messagesHtml.contains("wa-contact-cta-call"))
        assertTrue(messagesHtml.contains("openWhatsAppContact"))

        // Reliable coordinate & direct Maps URL location cards using universal search API URL (never geo: UI handler)
        assertTrue(messagesHtml.contains("""<a class="wa-location-card" href="https://www.google.com/maps/search/?api=1&amp;query=32.0743,34.7921" target="_blank" rel="noopener noreferrer">"""))
        assertTrue(messagesHtml.contains("""<a class="wa-location-card" href="https://maps.app.goo.gl/abc123XYZ" target="_blank" rel="noopener noreferrer">"""))
        assertFalse(messagesHtml.contains("data-geo-uri="))
        assertFalse(messagesHtml.contains("maps?q=https%3A%2F%2Fmaps.app.goo.gl"))

        // Unified cohesive CSS theme variables across both index.html and messages.html (no legacy mismatched green/mint colors)
        assertTrue(indexHtml.contains("--surface-subtle:"))
        assertTrue(indexHtml.contains("--accent-btn:"))
        assertTrue(messagesHtml.contains("--surface-subtle:"))
        assertTrue(messagesHtml.contains("--accent-btn:"))
        assertTrue(messagesHtml.contains("--map-bg:"))
        assertFalse(messagesHtml.contains("#00a884"))
        assertFalse(messagesHtml.contains("#e8efe5"))
    }

    @Test
    fun filtersComposeMessagePlaceholderSentALocationAndSingleLetterAvatarCaptions() {
        val ts = 1_700_900_000_000L
        val sampleGroup = "קבוצת פרויקט"
        val bareMessagePlaceholder = CapturedMessage(
            id = "compose_msg",
            groupName = sampleGroup,
            senderName = "You",
            messageText = "Message",
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            isFromSelf = true
        )
        val hebrewMessagePlaceholder = CapturedMessage(
            id = "compose_heb",
            groupName = sampleGroup,
            senderName = "You",
            messageText = "הודעה",
            timestamp = ts + 5_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true
        )
        assertTrue(HtmlGenerator.shouldExcludeMessage(bareMessagePlaceholder))
        assertTrue(HtmlGenerator.shouldExcludeMessage(hebrewMessagePlaceholder))

        val sentALocation = CapturedMessage(
            id = "sent_loc",
            groupName = sampleGroup,
            senderName = "חבר ג",
            messageText = "📍 Sent a location",
            timestamp = ts + 10_000L,
            sourcePackage = "com.whatsapp"
        )
        val avatarLeakPhoto = CapturedMessage(
            id = "avatar_photo",
            groupName = sampleGroup,
            senderName = "בן לוי",
            messageText = "📷 ב",
            timestamp = ts + 20_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    fileName = "IMG-20261119-WA0001.jpg",
                    relativePath = "Images/IMG-20261119-WA0001.jpg"
                )
            )
        )
        val realCaptionPhoto = CapturedMessage(
            id = "real_photo",
            groupName = sampleGroup,
            senderName = "אדם",
            messageText = "📷 א\nסיכום שיעור",
            timestamp = ts + 30_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    fileName = "IMG-20261118-WA0002.jpg",
                    relativePath = "Images/IMG-20261118-WA0002.jpg"
                )
            )
        )

        val messagesHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = sampleGroup,
            messages = listOf(bareMessagePlaceholder, hebrewMessagePlaceholder, sentALocation, avatarLeakPhoto, realCaptionPhoto),
            zoneId = ZoneOffset.UTC
        )

        // Compose placeholders must not render
        assertFalse(messagesHtml.contains(">Message<"))
        assertFalse(messagesHtml.contains(">הודעה<"))

        // "Sent a location" must never become ?q=Sent+a+location
        assertFalse(messagesHtml.contains("Sent+a+location"))
        assertFalse(messagesHtml.contains("Sent%20a%20location"))
        assertTrue(messagesHtml.contains("""href="https://www.google.com/maps""""))

        // Single-letter avatar leak on photo is stripped, real multi-char caption preserved
        assertFalse(messagesHtml.contains("""<div class="message-body" dir="auto">ב</div>"""))
        assertTrue(messagesHtml.contains("סיכום שיעור"))

        // DriveLinkerScript includes LockService script lock and duplicate folder traversal guards
        assertTrue(DriveLinkerScript.SCRIPT_CONTENT.contains("LockService.getScriptLock()"))
        assertTrue(DriveLinkerScript.SCRIPT_CONTENT.contains("seenFolderIds"))
        assertTrue(DriveLinkerScript.SCRIPT_CONTENT.contains("lock.releaseLock()"))

        // Enriched contact card renders pressable WhatsApp button linking to wa.me/<phone>
        val enrichedContact = CapturedMessage(
            id = "contact_alpha_enriched",
            groupName = "Mom",
            senderName = "Mom",
            messageText = "👤 Contact · Contact Alpha\n+972 50-000-0101",
            timestamp = ts + 40_000L,
            sourcePackage = "com.whatsapp"
        )
        val momHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Mom",
            messages = listOf(enrichedContact),
            zoneId = ZoneOffset.UTC
        )
        assertTrue(momHtml.contains("""<a class="wa-contact-cta" href="https://wa.me/972500000101" data-wa-uri="whatsapp://send?phone=972500000101" data-fallback-url="https://wa.me/972500000101" target="_blank" rel="noopener noreferrer">"""))
        assertTrue(momHtml.contains("""class="wa-contact-cta wa-contact-cta-copy" data-copy-text="+972 50-000-0101""""))
        assertFalse(momHtml.contains("href=\"tel:"))
        assertFalse(momHtml.contains(">Call</span>"))
        assertTrue(momHtml.contains("Contact Alpha"))
        assertTrue(momHtml.contains(">Message on WhatsApp</span>"))
        assertTrue(momHtml.contains(">Copy</span>"))
        assertTrue(momHtml.contains(".wa-contact-cta:hover"))
    }

    @Test
    fun cleanAvatarAndDefaultIconStylingRemovesWeirdOutlines() {
        val ts = 1_795_200_000_000L
        val msg = CapturedMessage(
            id = "m1",
            groupName = "קבוצת ספורט",
            senderName = "חבר א",
            messageText = "שלום",
            timestamp = ts,
            sourcePackage = "com.whatsapp"
        )
        val summaryWithLegacyIcon = TrackedGroupSummary(
            name = "קבוצת ספורט",
            displayName = "קבוצת ספורט",
            folderName = "SportsGroup",
            messageCount = 1,
            lastMessage = msg,
            avatarDataUri = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/"
        )
        val summaryFallback = TrackedGroupSummary(
            name = "פיזיקה",
            displayName = "פיזיקה",
            folderName = "Physics",
            messageCount = 0,
            lastMessage = null,
            avatarDataUri = null
        )

        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(summaryWithLegacyIcon, summaryFallback),
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf("קבוצת ספורט" to listOf(msg))
        )
        // Always renders crisp circular letter/initial avatars (no distorted scaled bitmap <img>)
        assertFalse(indexHtml.contains("group-avatar-has-img"))
        assertFalse(indexHtml.contains("group-avatar-img"))
        assertFalse(indexHtml.contains("transform: scale(1.08);"))
        assertTrue(indexHtml.contains("class=\"group-avatar group-avatar-fallback\""))
        assertTrue(indexHtml.contains(">ק</span>"))
        assertTrue(indexHtml.contains(">פ</span>"))

        val messagesHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "קבוצת ספורט",
            messages = listOf(msg),
            zoneId = ZoneOffset.UTC
        )
        val contactAvatarCss = messagesHtml.substringAfter(".wa-contact-avatar {").substringBefore("}")
        assertTrue("Contact avatar should have no outline border", contactAvatarCss.contains("border: none;"))
        assertFalse("Contact avatar should not draw accent border ring", contactAvatarCss.contains("var(--accent-border)"))

        val callIconCss = messagesHtml.substringAfter(".wa-call-icon {").substringBefore("}")
        assertTrue("Call icon should have no outline border", callIconCss.contains("border: none;"))
        assertFalse("Call icon should not draw accent border ring", callIconCss.contains("var(--accent-border)"))
    }

    @Test
    fun stripsConcatenatedPhoneScopingAliasesPerGroupAndFiltersWeekdayLocationNoise() {
        NotificationParser.clearObservedSenderAliases()
        try {
            // 1) Concatenated unsaved sender header ("Member Beta+972 50-000-0102") strips phone and learns group-scoped alias
            val studyGroup = "קבוצת לימוד א"
            val otherGroup = "קבוצת פרויקט ב"
            assertEquals(
                "Member Beta",
                NotificationParser.cleanSenderName("Member Beta+972 50-000-0102", studyGroup)
            )
            // Israeli local 050 format resolves to the same canonical key within the same group
            assertEquals(
                "Member Beta",
                NotificationParser.cleanSenderName("050-000-0102", studyGroup)
            )
            assertEquals(
                "Member Beta",
                NotificationParser.cleanSenderName("+972 (0)50-000-0102", studyGroup)
            )
            // Group-scoped isolation: alias learned in studyGroup must NEVER leak into another group
            assertNull(NotificationParser.resolveObservedSenderAlias("+972 50-000-0102", otherGroup))

            // Diagnostic log redaction masks raw phone numbers and emails
            val redacted = NotificationParser.redactSensitiveForLog("Saved Member +972 50-000-0102 and 050-000-0102 user@example.org")
            assertFalse(redacted.contains("50-000-0102"))
            assertFalse(redacted.contains("user@example.org"))
            assertTrue(redacted.contains("[redacted-phone]"))
            assertTrue(redacted.contains("[redacted-email]"))

            // 2) WhatsApp Web GPS URLs (URL-encoded %2C + staticmap) and weekday location noise ("Friday")
            assertEquals(
                "32.085312,34.781845",
                HtmlGenerator.extractCoordinatesPair("https://maps.google.com/maps?q=32.085312%2C34.781845&z=17&hl=en")
            )
            assertEquals(
                "32.08531,34.78184",
                HtmlGenerator.extractCoordinatesPair("https://maps.googleapis.com/maps/api/staticmap?center=32.08531,34.78184&zoom=17")
            )
            assertTrue(HtmlGenerator.isGoogleMapsUrl("https://maps.googleapis.com/maps/api/staticmap?center=32.08531,34.78184"))
            assertTrue(HtmlGenerator.isNonAddressLocationUiNoise("Friday"))
            assertTrue(HtmlGenerator.isNonAddressLocationUiNoise("📍 Friday"))
            assertTrue(HtmlGenerator.isNonAddressLocationUiNoise("יום שישי"))
            assertTrue(HtmlGenerator.isNonAddressLocationUiNoise("Today"))

            val ts = 1_700_950_000_000L
            val memberMsg = CapturedMessage(
                id = "member_1",
                groupName = studyGroup,
                senderName = "Member Beta+972 50-000-0102",
                messageText = "ברכות ליום ההולדת!",
                timestamp = ts,
                sourcePackage = "com.whatsapp"
            )
            val replyToMember = CapturedMessage(
                id = "reply_1",
                groupName = studyGroup,
                senderName = "חבר ב",
                messageText = "תודה רבה",
                timestamp = ts + 60_000L,
                sourcePackage = "com.whatsapp",
                replyToSender = "+972 50-000-0102",
                replyToText = "ברכות ליום ההולדת!"
            )
            val gpsMsg = CapturedMessage(
                id = "gps_1",
                groupName = studyGroup,
                senderName = "חבר ג",
                messageText = "📍 https://maps.google.com/maps?q=32.085312%2C34.781845&z=17&hl=en",
                timestamp = ts + 120_000L,
                sourcePackage = "com.whatsapp"
            )
            val weekdayNoiseLoc = CapturedMessage(
                id = "loc_friday",
                groupName = studyGroup,
                senderName = "You",
                messageText = "📍 Friday",
                timestamp = ts + 180_000L,
                sourcePackage = "com.whatsapp",
                isFromSelf = true
            )

            val html = HtmlGenerator.generateGroupMessagesHtml(
                groupName = studyGroup,
                messages = listOf(memberMsg, replyToMember, gpsMsg, weekdayNoiseLoc),
                zoneId = ZoneOffset.UTC
            )
            assertFalse("Raw phone number must never appear in messages.html", html.contains("50-000-0102"))
            assertTrue(html.contains(">Member Beta</span>"))
            assertTrue(html.contains("""<div class="quote-sender" dir="auto">Member Beta</div>"""))
            assertTrue(html.contains("""href="https://www.google.com/maps/search/?api=1&amp;query=32.085312,34.781845""""))
            assertFalse("Weekday divider must never render as a Google Maps Friday query", html.contains("query=Friday"))

            // 3) Apps Script updates: cache bust v14, no tel: iframe rewrite, header & quote-text phone defense, safe group lookup
            val script = com.veltz_org.wadrivesync.sync.DriveLinkerScript.SCRIPT_CONTENT
            assertTrue(script.contains("wa_view_v17:"))
            assertFalse(script.contains("rewriteTelLinksForIframe_"))
            assertTrue(script.contains("sanitizeRenderedHeaderPhones_"))
            assertTrue(script.contains("quote-text"))
            assertTrue(script.contains("normalizeDriveLooseGroupKey_"))
        } finally {
            NotificationParser.clearObservedSenderAliases()
        }
    }

    @Test
    fun stripsQuoteTextPhoneLeaksDropsBogusContactActionQuotesAndExtractsStaticMapMarkerCoords() {
        // 1) Quoted-reply phone-number leak (`· +972 50-000-0102`) is stripped cleanly from .quote-text
        assertEquals(
            "ברכות ליום ההולדת!",
            NotificationParser.stripPhoneLeaksFromQuoteText("ברכות ליום ההולדת! · +972 50-000-0102")
        )
        assertEquals(
            "נתראה מחר",
            NotificationParser.stripPhoneLeaksFromQuoteText("נתראה מחר\n+972 50-000-0102")
        )
        assertTrue(NotificationParser.isBogusContactActionQuote("Message", "Add"))
        assertTrue(NotificationParser.isBogusContactActionQuote("הודעה", "הוסף לקבוצה"))
        assertFalse(NotificationParser.isBogusContactActionQuote("~ Member Beta", "ברכות ליום ההולדת!"))

        // 2) Staticmap markers= URL and 3-decimal coordinate pairs extract cleanly
        assertEquals(
            "32.085312,34.781845",
            HtmlGenerator.extractCoordinatesPair(
                "https://maps.googleapis.com/maps/api/staticmap?zoom=15&size=300x170&markers=color%3Ared%7C32.085312%2C+34.781845"
            )
        )
        assertEquals(
            "32.085,34.781",
            HtmlGenerator.extractCoordinatesPair("32.085, 34.781")
        )

        val ts = 1_700_980_000_000L
        val studyGroup = "קבוצת לימוד א"
        val originalMember = CapturedMessage(
            id = "orig_member",
            groupName = studyGroup,
            senderName = "~ Member Beta",
            messageText = "ברכות ליום ההולדת!",
            timestamp = ts,
            sourcePackage = "com.whatsapp"
        )
        val replyWithLeakedPhone = CapturedMessage(
            id = "member_reply",
            groupName = studyGroup,
            senderName = "חבר ב",
            messageText = "תודה רבה",
            timestamp = ts + 60_000L,
            sourcePackage = "com.whatsapp",
            replyToSender = "~ Member Beta",
            replyToText = "ברכות ליום ההולדת! · +972 50-000-0102"
        )
        val sharedContactWithBogusQuote = CapturedMessage(
            id = "vcard_contact_a",
            groupName = studyGroup,
            senderName = "חבר ד",
            messageText = "👤 Contact · איש קשר א מורה למדעים\n📞 +972 50-000-0103",
            timestamp = ts + 120_000L,
            sourcePackage = "com.whatsapp",
            replyToSender = "Message",
            replyToText = "Add"
        )

        val html = HtmlGenerator.generateGroupMessagesHtml(
            groupName = studyGroup,
            messages = listOf(originalMember, replyWithLeakedPhone, sharedContactWithBogusQuote),
            zoneId = ZoneOffset.UTC
        )
        // Phone leak scrubbed from .quote-text while replier & quoted author remain distinct
        assertFalse("Leaked phone in quote-text must be stripped", html.contains("50-000-0102"))
        assertTrue(html.contains(">חבר ב</span>"))
        assertTrue(html.contains("""<div class="quote-sender" dir="auto">~ Member Beta</div>"""))
        assertTrue(html.contains("""<a class="quote-box quote-jump" href="#msg_g_orig_member" data-jump-target="msg_g_orig_member""""))

        // Bogus Message :: Add quote omitted; clickable wa.me + Copy contact card actions rendered (NO tel: / Call)
        assertFalse("Bogus contact action quote must not render", html.contains("""<div class="quote-sender" dir="auto">Message</div>"""))
        assertTrue(html.contains("""href="https://wa.me/972500000103""""))
        assertTrue(html.contains("""data-copy-text="+972 50-000-0103""""))
        assertFalse(html.contains("""href="tel:"""))
    }

    @Test
    fun companionHtmlEmitsZeroAppEmojisAndNoCallButtonsAcrossAllCardTypes() {
        val ts = 1_701_000_000_000L
        val messages = listOf(
            CapturedMessage(
                id = "c1",
                groupName = "Family",
                senderName = "Dana",
                messageText = "Contact · Alice Cohen\n+972 50-123-4567",
                timestamp = ts,
                sourcePackage = "com.whatsapp"
            ),
            CapturedMessage(
                id = "l1",
                groupName = "Family",
                senderName = "Dana",
                messageText = "Location: Azrieli Center · 32.0743, 34.7921",
                timestamp = ts + 10_000L,
                sourcePackage = "com.whatsapp"
            ),
            CapturedMessage(
                id = "p1",
                groupName = "Family",
                senderName = "Dana",
                messageText = "Poll: Lunch?\nSelect one\n[x] Pizza (2)\n- Pasta (1)",
                timestamp = ts + 20_000L,
                sourcePackage = "com.whatsapp"
            ),
            CapturedMessage(
                id = "e1",
                groupName = "Family",
                senderName = "Dana",
                messageText = "Event · Sprint Sync\nWhen: Tomorrow 10:00\nLocation: Room 2",
                timestamp = ts + 30_000L,
                sourcePackage = "com.whatsapp"
            ),
            CapturedMessage(
                id = "d1",
                groupName = "Family",
                senderName = "Dana",
                messageText = "Document: agenda.pdf",
                timestamp = ts + 40_000L,
                sourcePackage = "com.whatsapp",
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.DOCUMENTS,
                        relativePath = "Documents/agenda.pdf",
                        mimeType = "application/pdf",
                        fileName = "agenda.pdf"
                    )
                )
            ),
            CapturedMessage(
                id = "v1",
                groupName = "Family",
                senderName = "Dana",
                messageText = "Voicemail",
                timestamp = ts + 50_000L,
                sourcePackage = "com.whatsapp",
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.VOICEMAILS,
                        relativePath = "Voicemails/vm.opus",
                        mimeType = "audio/ogg",
                        fileName = "vm.opus"
                    )
                )
            )
        )
        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = messages,
            zoneId = ZoneOffset.UTC,
            pinnedMessage = com.veltz_org.wadrivesync.data.model.PinnedMessageInfo(
                messageText = "Pinned agenda",
                senderName = "Dana",
                updatedAtMs = ts
            )
        )
        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(
                TrackedGroupSummary(
                    name = "Family",
                    displayName = "Family",
                    folderName = "Family",
                    messageCount = messages.size,
                    lastMessage = messages.last()
                )
            ),
            zoneId = ZoneOffset.UTC,
            messagesByGroup = mapOf("Family" to messages)
        )

        val forbiddenEmojiEntities = listOf(
            "&#128247;", "&#128196;", "&#127909;", "&#127908;", "&#127925;",
            "&#128202;", "&#128204;", "&#128338;", "&#128205;", "&#128197;",
            "&#10024;", "&#10003;", "&#9654;", "&#128100;", "&#128222;", "&#128249;"
        )
        listOf(groupHtml, indexHtml).forEach { html ->
            forbiddenEmojiEntities.forEach { entity ->
                assertFalse("Unexpected emoji entity $entity in generated HTML", html.contains(entity))
            }
            assertFalse("Generated HTML must not emit tel: links", html.contains("href=\"tel:"))
            assertFalse("Generated HTML must not emit Call CTA button", html.contains("wa-contact-cta-call"))
        }
        assertTrue(groupHtml.contains("""class="wa-contact-cta wa-contact-cta-copy" data-copy-text="+972 50-123-4567""""))
        assertTrue(groupHtml.contains("""href="https://wa.me/972501234567""""))
        assertTrue(groupHtml.contains("navigator.clipboard.writeText"))
        // Rescaling safety CSS rules in both index.html and messages.html
        assertTrue(indexHtml.contains("min-width: 0;"))
        assertTrue(indexHtml.contains("overflow-wrap: anywhere;"))
        assertTrue(indexHtml.contains("flex-wrap: nowrap;"))
        assertTrue(indexHtml.contains("margin-left: auto;"))
        assertTrue(groupHtml.contains("min-width: 0;"))
        assertTrue(groupHtml.contains("overflow-wrap: anywhere;"))
    }

    @Test
    fun indexAndMessagesLockScrollHeaderAndComputeDynamicTodayBadgeRightAligned() {
        val zone = ZoneOffset.UTC
        val todayDate = java.time.LocalDate.of(2026, 6, 10)
        val todayTs = todayDate.atTime(10, 15).toInstant(zone).toEpochMilli()
        val yesterdayTs = todayDate.minusDays(1).atTime(18, 0).toInstant(zone).toEpochMilli()
        val hebrewGroup = "קבוצת לימוד לדוגמה"
        val englishGroup = "Quiet Project"
        val msgsByGroup = mapOf(
            hebrewGroup to listOf(
                CapturedMessage("h1", hebrewGroup, "מורה", "שלום לכולם", todayTs, "com.whatsapp"),
                CapturedMessage("h2", hebrewGroup, "תלמיד", "תודה", todayTs + 60_000L, "com.whatsapp")
            ),
            englishGroup to listOf(
                CapturedMessage("e1", englishGroup, "Alex", "Yesterday update", yesterdayTs, "com.whatsapp")
            )
        )
        val summaries = listOf(
            TrackedGroupSummary(
                name = hebrewGroup,
                displayName = hebrewGroup,
                whatsappTitle = hebrewGroup,
                folderName = HtmlGenerator.sanitizeFolderName(hebrewGroup),
                messageCount = 2,
                todayMessageCount = 2,
                lastMessage = msgsByGroup[hebrewGroup]!!.last()
            ),
            TrackedGroupSummary(
                name = englishGroup,
                displayName = englishGroup,
                whatsappTitle = englishGroup,
                folderName = HtmlGenerator.sanitizeFolderName(englishGroup),
                messageCount = 1,
                todayMessageCount = 0,
                lastMessage = msgsByGroup[englishGroup]!!.last()
            )
        )

        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = summaries,
            zoneId = zone,
            messagesByGroup = msgsByGroup,
            targetDate = todayDate
        )
        val groupHtmlWithToday = HtmlGenerator.generateGroupMessagesHtml(
            groupName = hebrewGroup,
            messages = msgsByGroup[hebrewGroup]!!,
            zoneId = zone,
            targetDate = todayDate
        )
        val groupHtmlZeroToday = HtmlGenerator.generateGroupMessagesHtml(
            groupName = englishGroup,
            messages = msgsByGroup[englishGroup]!!,
            zoneId = zone,
            targetDate = todayDate
        )

        // 1. Scroll-up pull-to-dismiss protection + non-scrolling header + dedicated inner scroll container
        assertTrue(indexHtml.contains("overscroll-behavior: none;"))
        assertTrue(indexHtml.contains("class=\"container index-shell\""))
        assertTrue(indexHtml.contains("id=\"index-scroll\""))
        assertTrue(indexHtml.contains("overscroll-behavior-y: contain;"))
        assertTrue(indexHtml.contains("touch-action: none;"))
        assertTrue(indexHtml.contains("window.__waInstallScrollGuard"))
        assertTrue(indexHtml.contains("e.preventDefault()"))

        assertTrue(groupHtmlWithToday.contains("overscroll-behavior: none;"))
        assertTrue(groupHtmlWithToday.contains("id=\"messages-scroll\""))
        assertTrue(groupHtmlWithToday.contains("overscroll-behavior-y: contain;"))
        assertTrue(groupHtmlWithToday.contains("touch-action: none;"))
        assertTrue(groupHtmlWithToday.contains("window.__waInstallScrollGuard"))

        // 2. Right-aligned "today" badge for both Hebrew RTL and English LTR titles
        assertTrue(indexHtml.contains("direction: ltr;"))
        assertTrue(indexHtml.contains("flex-wrap: nowrap;"))
        assertTrue(indexHtml.contains("margin-left: auto;"))
        assertTrue(groupHtmlWithToday.contains("direction: ltr;"))
        assertTrue(groupHtmlWithToday.contains("flex-wrap: nowrap;"))

        // 3. Dynamic epoch timestamps emitted + "0 today" cleanly suppressed via hidden attribute
        assertTrue(indexHtml.contains("""data-recent-ts="$todayTs,${todayTs + 60_000L}""""))
        assertTrue(indexHtml.contains("""<span class="badge">2 today</span>"""))
        assertTrue(indexHtml.contains("""<span class="badge" hidden></span>"""))
        assertFalse(indexHtml.contains("0 today"))

        assertTrue(groupHtmlWithToday.contains("""data-msg-ts="$todayTs""""))
        assertTrue(groupHtmlWithToday.contains("""<span class="msg-count">2 today</span>"""))
        assertTrue(groupHtmlZeroToday.contains("""<span class="msg-count" hidden></span>"""))
        assertFalse(groupHtmlZeroToday.contains("0 today"))
        assertTrue(indexHtml.contains("applyTodayBadgeCount"))
        assertTrue(groupHtmlWithToday.contains("applyTodayBadgeCount"))

        // 4. Canonical Google Apps Script stays in parity with scroll guard, album strip, iPhone tap jump & live today count
        val script = DriveLinkerScript.SCRIPT_CONTENT
        assertEquals("1.0.169", DriveLinkerScript.CANONICAL_SCRIPT_VERSION)
        assertTrue(script.contains("var SCRIPT_VERSION = '1.0.169';"))
        assertTrue(script.contains("__waInstallScrollGuard"))
        assertTrue(script.contains("applyTodayBadgeCount"))
        assertTrue(script.contains("index-scroll"))
        assertTrue(script.contains("isInteractiveTap"))
        assertTrue(script.contains("_waJumpFallbackTimer"))
        assertTrue(script.contains(".media-album-strip"))
        assertTrue(script.contains("openThumbLinkInLightbox"))

        // 5. Safe iPhone tap-to-scroll & highlight CSS/JS rules preserved without altering mobile single-column layout
        assertTrue(groupHtmlWithToday.contains("scroll-margin-top: 18px;"))
        assertTrue(groupHtmlWithToday.contains(".message-card:target"))
        assertTrue(groupHtmlWithToday.contains("background-color: var(--accent-soft);"))
        assertTrue(groupHtmlWithToday.contains("-webkit-tap-highlight-color"))
        assertTrue(groupHtmlWithToday.contains("_waJumpFallbackTimer"))
        assertTrue(groupHtmlWithToday.contains("isInteractiveTap"))
    }

    @Test
    fun rendersMultiImageAlbumAsHorizontalSnapStripWhileKeepingSinglePhotoFlat() {
        val ts = 1_763_580_000_000L
        val albumAttachments = listOf(
            MediaAttachment(MediaCategory.IMAGES, "Images/IMG-20261124-WA0001.jpg", "image/jpeg", "IMG-20261124-WA0001.jpg", "data:image/jpeg;base64,AAA1"),
            MediaAttachment(MediaCategory.IMAGES, "Images/IMG-20261124-WA0002.jpg", "image/jpeg", "IMG-20261124-WA0002.jpg", "data:image/jpeg;base64,AAA2"),
            MediaAttachment(MediaCategory.IMAGES, "Images/IMG-20261124-WA0003.jpg", "image/jpeg", "IMG-20261124-WA0003.jpg", "data:image/jpeg;base64,AAA3")
        )
        val albumMsg = CapturedMessage(
            id = "alb_1",
            groupName = "Family",
            senderName = "Mom",
            messageText = "Trip pics",
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            attachments = albumAttachments
        )
        val singlePhotoMsg = CapturedMessage(
            id = "single_1",
            groupName = "Family",
            senderName = "You",
            messageText = "Photo",
            timestamp = ts + 60_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true,
            attachments = listOf(
                MediaAttachment(MediaCategory.IMAGES, "Images/IMG-20261124-WA0009.jpg", "image/jpeg", "IMG-20261124-WA0009.jpg", "data:image/jpeg;base64,BBB1")
            )
        )

        val albumHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(albumMsg),
            zoneId = ZoneOffset.UTC
        )
        assertTrue(albumHtml.contains("class=\"media-album-wrap\""))
        assertTrue(albumHtml.contains("class=\"media-album-strip\""))
        assertTrue(albumHtml.contains("3 photos"))
        assertTrue(albumHtml.contains("class=\"media-album-badge\">1/3</span>"))
        assertTrue(albumHtml.contains("class=\"media-album-badge\">2/3</span>"))
        assertTrue(albumHtml.contains("class=\"media-album-badge\">3/3</span>"))
        assertTrue(albumHtml.contains("overflow-x: auto;"))
        assertTrue(albumHtml.contains("scroll-snap-type: x mandatory;"))
        assertTrue(albumHtml.contains("touch-action: pan-x pan-y;"))
        assertTrue(albumHtml.contains("-webkit-overflow-scrolling: touch;"))
        assertTrue(albumHtml.contains("overscroll-behavior-x: contain;"))
        assertTrue(albumHtml.contains("openThumbLinkInLightbox"))
        assertTrue(albumHtml.contains("overscroll-behavior: none;"))
        assertTrue(albumHtml.contains("id=\"messages-scroll\""))

        val singleHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(singlePhotoMsg),
            zoneId = ZoneOffset.UTC
        )
        assertFalse(singleHtml.contains("class=\"media-album-wrap\""))
        assertTrue(singleHtml.contains("class=\"media-item\""))
    }

    @Test
    fun curatedThemePresetsModeSwitchOledAndGasIndependenceWorkEndToEnd() {
        val presets = com.veltz_org.wadrivesync.data.model.AppAccentPreset.entries
        assertEquals(
            listOf(
                com.veltz_org.wadrivesync.data.model.AppAccentPreset.DEFAULT,
                com.veltz_org.wadrivesync.data.model.AppAccentPreset.OCEAN,
                com.veltz_org.wadrivesync.data.model.AppAccentPreset.INDIGO,
                com.veltz_org.wadrivesync.data.model.AppAccentPreset.AMBER,
                com.veltz_org.wadrivesync.data.model.AppAccentPreset.ROSE,
                com.veltz_org.wadrivesync.data.model.AppAccentPreset.WHATSAPP
            ),
            presets
        )
        // Legacy black_white migrates cleanly to WHATSAPP; unknown removed "emerald" falls back to DEFAULT
        assertEquals(
            com.veltz_org.wadrivesync.data.model.AppAccentPreset.WHATSAPP,
            com.veltz_org.wadrivesync.data.model.AppAccentPreset.fromPref("black_white")
        )
        assertEquals(
            com.veltz_org.wadrivesync.data.model.AppAccentPreset.DEFAULT,
            com.veltz_org.wadrivesync.data.model.AppAccentPreset.fromPref("emerald")
        )

        val defaultDarkStandard = HtmlThemeColors.forTheme(
            preset = com.veltz_org.wadrivesync.data.model.AppAccentPreset.DEFAULT,
            themeMode = com.veltz_org.wadrivesync.data.model.AppThemeMode.DARK,
            pureBlackOled = false
        )
        val defaultDarkOled = HtmlThemeColors.forTheme(
            preset = com.veltz_org.wadrivesync.data.model.AppAccentPreset.DEFAULT,
            themeMode = com.veltz_org.wadrivesync.data.model.AppThemeMode.DARK,
            pureBlackOled = true
        )
        val indigoLight = HtmlThemeColors.forTheme(
            preset = com.veltz_org.wadrivesync.data.model.AppAccentPreset.INDIGO,
            themeMode = com.veltz_org.wadrivesync.data.model.AppThemeMode.LIGHT,
            pureBlackOled = true // Must be handled cleanly when Light mode is active
        )
        val oceanSystem = HtmlThemeColors.forTheme(
            preset = com.veltz_org.wadrivesync.data.model.AppAccentPreset.OCEAN,
            themeMode = com.veltz_org.wadrivesync.data.model.AppThemeMode.SYSTEM,
            pureBlackOled = false
        )

        assertEquals("dark", defaultDarkOled.forcedThemeMode)
        assertEquals("#000000", defaultDarkOled.darkBg)
        org.junit.Assert.assertNotEquals("#000000", defaultDarkStandard.darkBg)
        assertEquals("light", indigoLight.forcedThemeMode)
        assertEquals("#ffffff", indigoLight.lightCard)
        assertNull(oceanSystem.forcedThemeMode)

        val darkIndexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(
                TrackedGroupSummary(name = "Alpha Project", folderName = "Alpha_Project", messageCount = 1, lastMessage = null),
                TrackedGroupSummary(name = "Apex Project", folderName = "Apex_Project", messageCount = 1, lastMessage = null)
            ),
            themeColors = defaultDarkOled,
            zoneId = ZoneOffset.UTC
        )
        assertTrue(darkIndexHtml.contains("""<html lang="en" data-theme-mode="dark">"""))
        assertTrue(darkIndexHtml.contains("""html[data-theme-mode="dark"]"""))
        assertFalse(darkIndexHtml.contains("""html:not(.in-gas-frame)[data-theme-mode="dark"]"""))

        // Full-name avatar colors in index.html must differ even when both groups start with "A"
        val alphaAvatar = SenderColorPalette.avatarColorsForGroup("Alpha Project")
        val apexAvatar = SenderColorPalette.avatarColorsForGroup("Apex Project")
        org.junit.Assert.assertNotEquals(alphaAvatar.backgroundHex, apexAvatar.backgroundHex)
        assertTrue(darkIndexHtml.contains("background-color: ${alphaAvatar.backgroundHex}; color: ${alphaAvatar.foregroundHex};"))
        assertTrue(darkIndexHtml.contains("background-color: ${apexAvatar.backgroundHex}; color: ${apexAvatar.foregroundHex};"))

        val lightMessagesHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Alpha Project",
            messages = emptyList(),
            themeColors = indigoLight,
            zoneId = ZoneOffset.UTC
        )
        assertTrue(lightMessagesHtml.contains("""<html lang="en" data-theme-mode="light">"""))
        assertTrue(lightMessagesHtml.contains("--accent: #4f46e5;"))
        assertTrue(lightMessagesHtml.contains(""":root:not([data-theme-mode="light"])"""))
        assertFalse(lightMessagesHtml.contains(""":root:not(.in-gas-frame):not([data-theme-mode="light"])"""))

        val systemMessagesHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Alpha Project",
            messages = emptyList(),
            themeColors = oceanSystem,
            zoneId = ZoneOffset.UTC
        )
        assertTrue(systemMessagesHtml.contains("""<html lang="en">"""))
        assertFalse(systemMessagesHtml.contains("""<html lang="en" data-theme-mode="""))

        // Google Apps Script web viewer preserves Drive HTML visual parity (theme mode + media/voice/location widths)
        val gasScript = DriveLinkerScript.SCRIPT_CONTENT
        assertTrue(gasScript.contains("html.in-gas-frame:not([data-theme-mode]){color-scheme:light dark;}"))
        assertTrue(gasScript.contains("themeMode: themeMode"))
        assertTrue(gasScript.contains("var VIEW_CACHE_PREFIX = 'wa_view_v17:';"))
        assertTrue(gasScript.contains("wa-err-card"))
        assertFalse(gasScript.contains("html.in-gas-frame *{box-sizing:border-box;min-width:0;}"))
        assertTrue(gasScript.contains("html.in-gas-frame *{box-sizing:border-box;}"))

        // Theme change Drive sync policy: deferred to next sync unless Live Sync is enabled
        assertTrue(
            com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository.shouldTriggerImmediateDriveSyncOnThemeChange(
                com.veltz_org.wadrivesync.data.model.DriveSyncMode.LIVE_ALWAYS
            )
        )
        assertFalse(
            com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository.shouldTriggerImmediateDriveSyncOnThemeChange(
                com.veltz_org.wadrivesync.data.model.DriveSyncMode.WHEN_CHARGING
            )
        )
        assertFalse(
            com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository.shouldTriggerImmediateDriveSyncOnThemeChange(
                com.veltz_org.wadrivesync.data.model.DriveSyncMode.MANUAL_ONLY
            )
        )
    }

    @Test
    fun whatsappThemeLargerPollsLiveLocationZeroMissingGlyphsAndPipStrippingWork() {
        val waTheme = HtmlThemeColors.forTheme(
            preset = com.veltz_org.wadrivesync.data.model.AppAccentPreset.WHATSAPP,
            themeMode = com.veltz_org.wadrivesync.data.model.AppThemeMode.SYSTEM,
            pureBlackOled = false
        )
        assertEquals("#efeae2", waTheme.lightBg)
        assertEquals("#d9fdd3", waTheme.lightSelfCard)
        assertEquals("#008069", waTheme.lightAccentBtn)
        assertEquals("#ffffff", waTheme.lightAccentBtnText)
        assertEquals("#0b141a", waTheme.darkBg)
        assertEquals("#202c33", waTheme.darkCard)
        assertEquals("#005c4b", waTheme.darkSelfCard)
        assertEquals("#00a884", waTheme.darkAccentBtn)

        val ts = 1_763_720_000_000L
        val pollMsg = CapturedMessage(
            id = "poll_big_1",
            groupName = "Family",
            senderName = "Alex",
            messageText = "Poll: Dinner tonight?\nSelect one\n- Pizza (2)\n- [x] Sushi (3)",
            timestamp = ts,
            sourcePackage = "com.whatsapp"
        )
        val liveLocMsg = CapturedMessage(
            id = "loc_live_1",
            groupName = "Family",
            senderName = "Alex",
            messageText = "Live location until 19:30\n32.0853, 34.7818\nOn my way!",
            timestamp = ts + 10_000L,
            sourcePackage = "com.whatsapp"
        )
        val pipLinkMsg = CapturedMessage(
            id = "pip_link_1",
            groupName = "Family",
            senderName = "Alex",
            messageText = "https://example.com/clip\nThis video is playing in picture-in-picture",
            timestamp = ts + 20_000L,
            sourcePackage = "com.whatsapp"
        )
        val albumMsg = CapturedMessage(
            id = "alb_svg_1",
            groupName = "Family",
            senderName = "Alex",
            messageText = "Sent 2 photos",
            timestamp = ts + 30_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(MediaCategory.IMAGES, "Images/IMG-WA0001.jpg", "image/jpeg", "IMG-WA0001.jpg", "data:image/jpeg;base64,AAA1"),
                MediaAttachment(MediaCategory.IMAGES, "Images/IMG-WA0002.jpg", "image/jpeg", "IMG-WA0002.jpg", "data:image/jpeg;base64,AAA2")
            )
        )

        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(TrackedGroupSummary(name = "Family", folderName = "Family", messageCount = 4, lastMessage = albumMsg)),
            themeColors = waTheme,
            zoneId = ZoneOffset.UTC
        )
        val messagesHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(pollMsg, liveLocMsg, pipLinkMsg, albumMsg),
            themeColors = waTheme,
            pinnedMessage = com.veltz_org.wadrivesync.data.model.PinnedMessageInfo("Dinner tonight?", "Alex", ts),
            zoneId = ZoneOffset.UTC
        )

        // 1) Authentic WhatsApp preset tokens in both index.html and messages.html
        assertTrue(indexHtml.contains("--bg: #efeae2;"))
        assertTrue(indexHtml.contains("--accent-btn: #008069;"))
        assertTrue(indexHtml.contains("--bg: #0b141a;"))
        assertTrue(messagesHtml.contains("--bg: #efeae2;"))
        assertTrue(messagesHtml.contains("--self-card: #d9fdd3;"))
        assertTrue(messagesHtml.contains("--self-card: #005c4b;"))
        assertTrue(messagesHtml.contains("--accent-btn-text: #ffffff;"))
        assertTrue(messagesHtml.contains("--accent-btn-text: #111b21;"))
        assertTrue(messagesHtml.contains("color: var(--accent-btn-text, #ffffff);"))

        // 2) Full cross-platform font-family fallback stack + zero special UI symbol entities that can render as □
        val expectedFontStack = """"Segoe UI", Roboto, "Helvetica Neue", Arial, sans-serif, "Apple Color Emoji", "Segoe UI Emoji", "Noto Color Emoji""""
        assertTrue(indexHtml.contains(expectedFontStack))
        assertTrue(messagesHtml.contains(expectedFontStack))
        assertFalse(messagesHtml.contains("&larr;"))
        assertFalse(messagesHtml.contains("&rarr;"))
        assertFalse(messagesHtml.contains("&rsaquo;"))
        assertFalse(messagesHtml.contains("&times;"))
        assertFalse(indexHtml.contains("&larr;"))
        assertFalse(messagesHtml.contains("— WADriveSync"))
        assertFalse(indexHtml.contains("— Tracked Chats"))

        // 3) Slightly larger poll CSS & improved radio contrast
        assertTrue(messagesHtml.contains("padding: 16px 17px 15px 17px;"))
        assertTrue(messagesHtml.contains("font-size: 1.08rem;"))
        assertTrue(messagesHtml.contains("height: 9px;"))
        assertTrue(messagesHtml.contains("width: 22px;"))

        // 4) Live location renders LIVE badge, expiry status, universal coordinates Maps link, and keeps user caption
        assertTrue(messagesHtml.contains("wa-location-live-badge"))
        assertTrue(messagesHtml.contains("Live location until 19:30"))
        assertTrue(messagesHtml.contains("https://www.google.com/maps/search/?api=1&amp;query=32.0853,34.7818"))
        assertFalse(messagesHtml.contains("data-geo-uri="))
        assertTrue(messagesHtml.contains("On my way!"))
        val extractedLiveCards = HtmlGenerator.extractLocationCardInfos(liveLocMsg.messageText)
        assertEquals(1, extractedLiveCards.size)
        assertTrue(extractedLiveCards.single().isLive)
        assertEquals("geo:32.0853,34.7818?q=32.0853,34.7818", extractedLiveCards.single().geoUri)

        // 5) Picture-in-picture accessibility leak line is stripped without dropping the real URL
        assertTrue(messagesHtml.contains("https://example.com/clip"))
        assertFalse(messagesHtml.contains("playing in picture-in-picture"))
        assertTrue(HtmlGenerator.isLeakedUiOrSystemText("This video is playing in picture-in-picture"))
        assertEquals("https://example.com/clip", HtmlGenerator.stripLeakedPictureInPictureLines(pipLinkMsg.messageText))
    }

    @Test
    fun visualParityAcrossDriveHtmlAndAppsScriptPreservesThemesBubblesCardsAndRtlLtr() {
        val ts = 1_764_000_000_000L
        val customTheme = HtmlThemeColors.forTheme(
            preset = com.veltz_org.wadrivesync.data.model.AppAccentPreset.DEFAULT,
            themeMode = com.veltz_org.wadrivesync.data.model.AppThemeMode.DARK,
            pureBlackOled = true,
            density = com.veltz_org.wadrivesync.data.model.AppDensity.COMPACT,
            fontScale = com.veltz_org.wadrivesync.data.model.AppFontScale.NORMAL,
            bubbleStyle = com.veltz_org.wadrivesync.data.model.AppBubbleStyle.ROUNDED
        )

        val rtlIncoming = CapturedMessage(
            id = "vp_rtl_1",
            groupName = "Study Team",
            senderName = "Alex",
            messageText = "שלום לכולם, נפגשים מחר",
            timestamp = ts,
            sourcePackage = "com.whatsapp"
        )
        val ltrSelfReply = CapturedMessage(
            id = "vp_self_2",
            groupName = "Study Team",
            senderName = "You",
            messageText = "Sounds great, see you then!",
            timestamp = ts + 30_000L,
            sourcePackage = "com.whatsapp",
            isFromSelf = true,
            replyToSender = "Alex",
            replyToText = "שלום לכולם, נפגשים מחר"
        )
        val fivePhotoBurst = CapturedMessage(
            id = "vp_album_3",
            groupName = "Study Team",
            senderName = "Sam",
            messageText = "Board notes",
            timestamp = ts + 60_000L,
            sourcePackage = "com.whatsapp",
            attachments = (1..5).map { i ->
                MediaAttachment(
                    MediaCategory.IMAGES,
                    "Images/IMG-20261130-WA000$i.jpg",
                    "image/jpeg",
                    "IMG-20261130-WA000$i.jpg",
                    "data:image/jpeg;base64,AAA$i"
                )
            }
        )
        val voiceMsg = CapturedMessage(
            id = "vp_voice_4",
            groupName = "Study Team",
            senderName = "Alex",
            messageText = "Voice message (0:24)",
            timestamp = ts + 90_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(MediaCategory.VOICEMAILS, "Voicemails/PTT-20261130-WA0001.opus", "audio/ogg", "PTT-20261130-WA0001.opus")
            )
        )
        val locMsg = CapturedMessage(
            id = "vp_loc_5",
            groupName = "Study Team",
            senderName = "Sam",
            messageText = "https://maps.google.com/?q=32.0853,34.7818",
            timestamp = ts + 120_000L,
            sourcePackage = "com.whatsapp"
        )

        val messages = listOf(rtlIncoming, ltrSelfReply, fivePhotoBurst, voiceMsg, locMsg)
        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(TrackedGroupSummary("Study Team", "Study_Team", messages.size, messages.last())),
            forDrive = true,
            themeColors = customTheme,
            zoneId = ZoneOffset.UTC
        )
        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Study Team",
            messages = messages,
            forDrive = true,
            themeColors = customTheme,
            zoneId = ZoneOffset.UTC
        )

        // 1) Unified theme selectors & zero GAS-exclusion drift in both Drive HTML files
        assertTrue(indexHtml.contains("""<html lang="en" data-theme-mode="dark">"""))
        assertTrue(groupHtml.contains("""<html lang="en" data-theme-mode="dark">"""))
        assertFalse(indexHtml.contains(":not(.in-gas-frame)"))
        assertFalse(groupHtml.contains(":not(.in-gas-frame)"))

        // 2) Full WhatsApp-parity rendering for bubbles, RTL/LTR, quoted jump, 5-photo album, voice card, location card
        assertTrue(groupHtml.contains("""class="message-card""""))
        assertTrue(groupHtml.contains("""class="message-card self""""))
        assertTrue(groupHtml.contains("""dir="auto""""))
        assertTrue(groupHtml.contains("unicode-bidi: plaintext;"))
        assertTrue(groupHtml.contains("data-jump-target="))
        assertTrue(groupHtml.contains("5 photos"))
        assertTrue(groupHtml.contains(">5/5</span>"))
        assertTrue(groupHtml.contains("wa-voice-card"))
        assertTrue(groupHtml.contains("wa-voice-bar"))
        assertTrue(groupHtml.contains("wa-location-card"))

        // 3) Apps Script wrapper preserves exact Drive theme mode & does not crush media/voice/location min-widths
        val gas = DriveLinkerScript.SCRIPT_CONTENT
        assertTrue(gas.contains("html.in-gas-frame *{box-sizing:border-box;}"))
        assertFalse(gas.contains("html.in-gas-frame *{box-sizing:border-box;min-width:0;}"))
        assertTrue(gas.contains("html.in-gas-frame:not([data-theme-mode]){color-scheme:light dark;}"))
        assertTrue(gas.contains("themeMode: themeMode"))
    }

    @Test
    fun incognitoModeContentFiltersAndPerGroupAccentColorsWorkEndToEnd() {
        val ts = 1_763_800_000_000L
        val schoolFilters = com.veltz_org.wadrivesync.data.model.GroupFilterConfig(
            excludeStickers = true,
            excludeVideos = false,
            excludeAudio = false,
            excludeImages = false,
            blockedKeywords = listOf("meme", "offtopic")
        )
        val stickerMsg = CapturedMessage(
            id = "flt_1",
            groupName = "Math Class",
            senderName = "Student A",
            messageText = "Sticker",
            timestamp = ts,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(MediaCategory.STICKERS, "Stickers/STK-001.webp", "image/webp", "STK-001.webp")
            )
        )
        // Must NEVER be guessed/dropped as "spam" automatically — only explicit user filters apply
        val repeatedCharsMsg = CapturedMessage(
            id = "flt_2",
            groupName = "Math Class",
            senderName = "Student B",
            messageText = "hhhhhhhhhhhhhh!!!!",
            timestamp = ts + 5_000L,
            sourcePackage = "com.whatsapp"
        )
        val keywordMsg = CapturedMessage(
            id = "flt_3",
            groupName = "Math Class",
            senderName = "Student C",
            messageText = "Look at this funny meme",
            timestamp = ts + 10_000L,
            sourcePackage = "com.whatsapp"
        )
        val studyDocMsg = CapturedMessage(
            id = "flt_4",
            groupName = "Math Class",
            senderName = "Teacher",
            messageText = "Homework sheet for chapter 5",
            timestamp = ts + 15_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(MediaCategory.DOCUMENTS, "Documents/Chapter5.pdf", "application/pdf", "Chapter5.pdf"),
                MediaAttachment(MediaCategory.STICKERS, "Stickers/STK-002.webp", "image/webp", "STK-002.webp")
            )
        )
        val rawMessages = listOf(stickerMsg, repeatedCharsMsg, keywordMsg, studyDocMsg)
        val filtered = HtmlGenerator.applyGroupFilters(rawMessages, schoolFilters)
        assertEquals(2, filtered.size)
        assertEquals("flt_2", filtered[0].id)
        assertEquals("flt_4", filtered[1].id)
        assertEquals(1, filtered[1].attachments.size)
        assertEquals(MediaCategory.DOCUMENTS, filtered[1].attachments.single().category)

        // 1) Incognito group is omitted from index.html while normal groups remain visible with per-group accent hex
        val visibleGroup = TrackedGroupSummary(
            name = "Family",
            folderName = "Family",
            messageCount = 1,
            lastMessage = studyDocMsg.copy(groupName = "Family"),
            isIncognito = false,
            customAccentHex = "#E11D48"
        )
        val incognitoGroup = TrackedGroupSummary(
            name = "Math Class",
            folderName = "Math_Class",
            messageCount = filtered.size,
            lastMessage = filtered.last(),
            isIncognito = true,
            filters = schoolFilters,
            customAccentHex = "#0EA5E9"
        )
        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(visibleGroup, incognitoGroup),
            forDrive = true,
            zoneId = ZoneOffset.UTC
        )
        assertTrue(indexHtml.contains("Family"))
        assertFalse("Incognito group must be omitted from index.html", indexHtml.contains("Math Class"))
        assertFalse("Incognito folder link must not appear in index.html", indexHtml.contains("Math_Class/messages.html"))
        assertTrue("Per-group custom accent color must tint index avatar", indexHtml.contains("#E11D48"))

        // 2) Incognito group still generates a complete filtered messages.html with its own group accent color
        val groupTheme = HtmlThemeColors.forTheme(
            preset = com.veltz_org.wadrivesync.data.model.AppAccentPreset.DEFAULT,
            themeMode = com.veltz_org.wadrivesync.data.model.AppThemeMode.DARK,
            pureBlackOled = false
        ).withGroupAccent("#0EA5E9")
        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Math Class",
            messages = rawMessages,
            forDrive = true,
            themeColors = groupTheme,
            groupFilters = schoolFilters,
            zoneId = ZoneOffset.UTC
        )
        assertTrue(groupHtml.contains("Homework sheet for chapter 5"))
        assertTrue(groupHtml.contains("Chapter5.pdf"))
        assertFalse(groupHtml.contains("STK-001.webp"))
        assertFalse(groupHtml.contains("STK-002.webp"))
        assertFalse(groupHtml.contains("funny meme"))
        assertTrue(groupHtml.contains("#0EA5E9") || groupHtml.contains("#0ea5e9"))

        // 3) 150-cycle stress test on filter pipeline confirms deterministic, leak-free behavior
        val parsedKeywords = com.veltz_org.wadrivesync.data.model.GroupFilterConfig.parseKeywordsInput(" meme , OffTopic ; meme ")
        assertEquals(listOf("meme", "OffTopic"), parsedKeywords)
        for (cycle in 0 until 150) {
            val res = HtmlGenerator.applyGroupFilters(rawMessages, schoolFilters)
            assertEquals("Cycle $cycle must deterministically keep non-filtered messages", 2, res.size)
        }
    }

    @Test
    fun customColorsEnforceContrastAndRenderAcrossIndexAndMessagesHtml() {
        // 1) HSV <-> RGB round trip & contrast guard blocking unreadable colors
        val hex = com.veltz_org.wadrivesync.data.model.AppearanceContrastGuard.hsvToHex(120f, 0.8f, 0.5f)
        assertEquals('#', hex[0])
        assertEquals(7, hex.length)

        val badReport = com.veltz_org.wadrivesync.data.model.AppearanceContrastGuard.evaluate(
            bgHex = "#101820",
            cardHex = "#16202A",
            accentHex = "#121B24",
            textHex = "#1A242E",
            isDarkBase = true
        )
        assertFalse("Nearly identical dark text on dark bg/card must be blocked", badReport.isReadable)
        assertTrue(badReport.blockingReason?.contains("4.5:1") == true)

        val suggestedText = com.veltz_org.wadrivesync.data.model.AppearanceContrastGuard.suggestContrastSafeHex(
            role = com.veltz_org.wadrivesync.data.model.ColorTargetRole.TEXT,
            candidateHex = "#1A242E",
            bgHex = "#101820",
            cardHex = "#16202A",
            accentHex = "#60A5FA",
            textHex = null,
            isDarkBase = true
        )
        val fixedReport = com.veltz_org.wadrivesync.data.model.AppearanceContrastGuard.evaluate(
            bgHex = "#101820",
            cardHex = "#16202A",
            accentHex = "#60A5FA",
            textHex = suggestedText,
            isDarkBase = true
        )
        assertTrue("Suggested text hex must pass WCAG readability", fixedReport.isReadable)

        // 2) Green background + red boxes/cards produces high-contrast readable HTML tokens across both HTML files
        val customCfg = com.veltz_org.wadrivesync.data.model.AppearanceConfig(
            themeMode = com.veltz_org.wadrivesync.data.model.AppThemeMode.DARK,
            customBackgroundHex = "#166534",
            customCardHex = "#B91C1C",
            customAccentHex = "#FACC15",
            syncThemeToDrive = true
        )
        val colors = HtmlThemeColors.forConfig(customCfg)
        assertEquals("#166534", colors.darkBg)
        assertEquals("#b91c1c", colors.darkCard)
        assertTrue(
            com.veltz_org.wadrivesync.data.model.AppearanceContrastGuard.contrastRatio(colors.darkText, colors.darkBg) >= 4.5
        )
        assertTrue(
            com.veltz_org.wadrivesync.data.model.AppearanceContrastGuard.contrastRatio(colors.darkText, colors.darkCard) >= 4.5
        )

        val sampleMsg = CapturedMessage(
            id = "custom-c-1",
            groupName = "Study Group",
            senderName = "Alex",
            messageText = "Test custom palette card contrast",
            timestamp = 1_700_000_000_000L,
            sourcePackage = "com.whatsapp"
        )
        val idxHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(TrackedGroupSummary(name = "Study Group", folderName = "Study_Group", messageCount = 1, lastMessage = sampleMsg)),
            themeColors = colors,
            forDrive = true,
            zoneId = ZoneOffset.UTC
        )
        val chatHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Study Group",
            messages = listOf(sampleMsg),
            themeColors = colors,
            forDrive = true,
            zoneId = ZoneOffset.UTC
        )
        assertTrue(idxHtml.contains("--bg: #166534;"))
        assertTrue(idxHtml.contains("--card: #b91c1c;"))
        assertTrue(chatHtml.contains("--bg: #166534;"))
        assertTrue(chatHtml.contains("--card: #b91c1c;"))
    }

    @Test
    fun stickersAreNotClassifiedOrRenderedAsPhotosAndIphoneHeaderHasZeroBlurOrSearchOverlap() {
        // 1. WebP sticker MIME classification without "stk" filename prefix
        assertEquals(MediaCategory.STICKERS, MediaCategory.fromMimeType("image/webp", "wa_12345.webp"))
        assertEquals(MediaCategory.STICKERS, MediaCategory.fromMimeType("image/webp", null))
        assertEquals(MediaCategory.IMAGES, MediaCategory.fromMimeType("image/webp", "IMG-20261201-WA0001.webp"))
        assertEquals(MediaCategory.IMAGES, MediaCategory.fromMimeType("image/jpeg", "wa_12345.jpg"))

        // 2. Two thumbnailed stickers render as distinct .media-sticker-item cards, NEVER as "2 photos" album or "photos" filter
        val baseTs = 1_702_500_000_000L
        val thumbA = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQ=="
        val thumbB = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAg=="
        val thumbC = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAw=="
        val stickerPairMsg = CapturedMessage(
            id = "stk-pair-1",
            groupName = "חברים (2026)",
            senderName = "Noa",
            messageText = "✨ Sticker",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(MediaCategory.STICKERS, "Stickers/STK-A.webp", "image/webp", "STK-A.webp", thumbA),
                MediaAttachment(MediaCategory.STICKERS, "Stickers/STK-B.webp", "image/webp", "STK-B.webp", thumbB)
            )
        )
        val photoMsg = CapturedMessage(
            id = "photo-1",
            groupName = "חברים (2026)",
            senderName = "Dana",
            messageText = "Weekend sunset",
            timestamp = baseTs + 90_000L,
            sourcePackage = "com.whatsapp",
            attachments = listOf(
                MediaAttachment(MediaCategory.IMAGES, "Images/IMG-01.jpg", "image/jpeg", "IMG-01.jpg", thumbC)
            )
        )
        val chatHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "חברים (2026)",
            messages = listOf(stickerPairMsg, photoMsg),
            zoneId = ZoneOffset.UTC
        )
        val dayIso = Instant.ofEpochMilli(baseTs).atZone(ZoneOffset.UTC).toLocalDate().toString()
        assertTrue(chatHtml.contains("""class="media-item media-sticker-item""""))
        assertTrue(chatHtml.contains("STK-B.webp"))
        assertFalse(chatHtml.contains("2 photos"))
        assertTrue(chatHtml.contains("""id="msg_g_stk-pair-1" data-day-iso="$dayIso" data-msg-ts="$baseTs" data-msg-cats="stickers""""))
        assertTrue(
            "Expected photo-1 card in HTML:\n${chatHtml.substringAfter("<main", "")}",
            chatHtml.contains("""id="msg_g_photo-1" data-day-iso="$dayIso" data-msg-ts="${baseTs + 90_000L}" data-msg-cats="photos"""")
        )

        // 3. iPhone / iOS header sharp background, flex-wrapped header actions, 16px+ search input, hidden native cancel X, blur on close
        assertFalse(chatHtml.contains("backdrop-filter"))
        assertTrue(chatHtml.contains("""<div class="header-actions">"""))
        assertTrue(chatHtml.contains("font-size: max(16px, 1rem);"))
        assertTrue(chatHtml.contains("::-webkit-search-cancel-button"))
        assertTrue(chatHtml.contains("searchInput.blur()"))
    }

    @Test
    fun linkifiesBareDomainsMarksIncognitoInHtmlAndNormalizesRtlDriveLinks() {
        val ts = 1_702_600_000_000L
        val msg = CapturedMessage(
            id = "bare-link-1",
            groupName = "Family",
            senderName = "Noa",
            messageText = "Check www.example.com/docs or instagram.com/reel/abc and email team@example.org about notes.pdf or v1.0.133",
            timestamp = ts,
            sourcePackage = "com.whatsapp"
        )
        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Family",
            messages = listOf(msg),
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            isIncognito = true
        )
        assertTrue(groupHtml.contains("""<a class="msg-link" href="https://www.example.com/docs" target="_blank" rel="noopener noreferrer">www.example.com/docs</a>"""))
        assertTrue(groupHtml.contains("""<a class="msg-link" href="https://instagram.com/reel/abc" target="_blank" rel="noopener noreferrer">instagram.com/reel/abc</a>"""))
        assertFalse(groupHtml.contains("""href="https://example.org""""))
        assertFalse(groupHtml.contains("""href="https://notes.pdf""""))
        assertFalse(groupHtml.contains("""href="https://1.0.133""""))
        assertTrue(groupHtml.contains("""<span class="incognito-badge">Incognito</span>"""))
        assertTrue(groupHtml.contains("""data-incognito="true""""))

        val rtlTitle = "קבוצת משפחה"
        val rtlFolder = HtmlGenerator.sanitizeFolderName(rtlTitle)
        val inc1 = TrackedGroupSummary(
            name = "Private One",
            displayName = "Private One",
            whatsappTitle = "Private One",
            folderName = "Private_One",
            messageCount = 1,
            lastMessage = null,
            isIncognito = true
        )
        val inc2 = TrackedGroupSummary(
            name = "Private Two",
            displayName = "Private Two",
            whatsappTitle = "Private Two",
            folderName = "Private_Two",
            messageCount = 1,
            lastMessage = null,
            isIncognito = true
        )
        val regular = TrackedGroupSummary(
            name = rtlTitle,
            displayName = rtlTitle,
            whatsappTitle = rtlTitle,
            folderName = rtlFolder,
            messageCount = 1,
            lastMessage = null,
            isIncognito = false
        )

        val localIndexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(regular, inc1, inc2),
            forDrive = false,
            zoneId = ZoneOffset.UTC
        )
        assertTrue(localIndexHtml.contains("Private One"))
        assertTrue(localIndexHtml.contains("Private Two"))
        assertTrue(localIndexHtml.contains("(2 incognito)"))
        assertTrue(localIndexHtml.contains("""<span class="incognito-badge">Incognito</span>"""))

        val nfdKeyWithBidi = "\u200F" + java.text.Normalizer.normalize("$rtlFolder/messages.html", java.text.Normalizer.Form.NFD)
        val driveIndexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(regular, inc1, inc2),
            forDrive = true,
            driveUrlsByPath = mapOf(nfdKeyWithBidi to "https://drive.google.com/file/d/RTL_DRIVE_ID/view"),
            zoneId = ZoneOffset.UTC
        )
        assertFalse(driveIndexHtml.contains("Private One"))
        assertFalse(driveIndexHtml.contains("Private Two"))
        assertTrue(driveIndexHtml.contains("https://drive.google.com/file/d/RTL_DRIVE_ID/view"))
    }

    @Test
    fun inlineImagesBeyondBudgetAndImageExtensionsRenderAsImgWithLightboxAndTodayBadgePreservation() {
        val ts = 1_760_000_000_000L
        val msgs = listOf(
            CapturedMessage(
                id = "img-doc-misclassified",
                groupName = "Archive",
                senderName = "Alice",
                messageText = "IMG-20261115-WA0011.jpg",
                timestamp = ts,
                sourcePackage = "com.whatsapp",
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.DOCUMENTS,
                        relativePath = "Images/IMG-20261115-WA0011.jpg",
                        mimeType = "image/jpeg",
                        fileName = "IMG-20261115-WA0011.jpg",
                        driveFileId = "IMG_FILE_ID_11"
                    )
                )
            ),
            CapturedMessage(
                id = "real-pdf-doc",
                groupName = "Archive",
                senderName = "Bob",
                messageText = "syllabus.pdf",
                timestamp = ts + 60_000L,
                sourcePackage = "com.whatsapp",
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.DOCUMENTS,
                        relativePath = "Documents/syllabus.pdf",
                        mimeType = "application/pdf",
                        fileName = "syllabus.pdf"
                    )
                )
            )
        )

        // Local HTML (HTML Archive Reader): image renders inline <img> even without imageDataUriProvider; PDF keeps Open File card
        val localHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Archive",
            messages = msgs,
            zoneId = ZoneOffset.UTC,
            forDrive = false,
            groupFolderName = "Archive",
            imageDataUriProvider = null
        )
        assertTrue(localHtml.contains("""<img class="media-thumb-img" src="Images/IMG-20261115-WA0011.jpg" alt="IMG-20261115-WA0011.jpg""""))
        assertFalse(localHtml.contains("""data-local-path="Images/IMG-20261115-WA0011.jpg" data-group-folder="Archive" data-drive-path="Archive/Images/IMG-20261115-WA0011.jpg" data-media-kind="images">Open File</a>"""))
        assertTrue(localHtml.contains("""data-local-path="Documents/syllabus.pdf""""))
        assertTrue(localHtml.contains(">Open File</a>"))
        assertTrue(localHtml.contains("img.classList.toggle('is-zoomed')"))

        // Drive HTML: image uses Drive thumbnail URL inline instead of generic IMAGE file card
        val driveHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Archive",
            messages = msgs,
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = "Archive",
            imageDataUriProvider = null
        )
        assertTrue(driveHtml.contains("""<img class="media-thumb-img" src="https://lh3.googleusercontent.com/d/IMG_FILE_ID_11=w1000""""))
        assertTrue(driveHtml.contains("""href="https://drive.google.com/file/d/IMG_FILE_ID_11/view""""))

        // GAS linker script includes inline <img> data-drive-path rewriting
        val gasScript = DriveLinkerScript.SCRIPT_CONTENT
        assertTrue(gasScript.contains("function rewriteInlineImgDriveSrcs_"))
        assertTrue(gasScript.contains("function extractDriveIdFromUrl_"))

        // Index today-count badge is not clobbered by a single candidateLast timestamp when messagesByGroup is empty
        val summaryWith12Today = TrackedGroupSummary(
            name = "Busy Chat",
            displayName = "Busy Chat",
            whatsappTitle = "Busy Chat",
            folderName = "Busy_Chat",
            messageCount = 50,
            lastMessage = msgs.last(),
            todayMessageCount = 12
        )
        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = listOf(summaryWith12Today),
            messagesByGroup = emptyMap(),
            forDrive = false,
            zoneId = ZoneOffset.UTC,
            targetDate = java.time.Instant.ofEpochMilli(ts).atZone(ZoneOffset.UTC).toLocalDate()
        )
        assertTrue(indexHtml.contains("""<span class="badge">12 today</span>"""))
        assertFalse(indexHtml.contains("data-recent-ts="))
    }
}

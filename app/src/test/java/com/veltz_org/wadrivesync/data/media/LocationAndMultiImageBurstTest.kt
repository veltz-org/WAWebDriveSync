package com.veltz_org.wadrivesync.data.media

import com.veltz_org.wadrivesync.data.html.HtmlGenerator
import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.data.model.MediaAttachment
import com.veltz_org.wadrivesync.data.model.MediaCategory
import com.veltz_org.wadrivesync.service.NotificationParser
import com.veltz_org.wadrivesync.service.WhatsAppAccessibilityService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class LocationAndMultiImageBurstTest {

    @Test
    fun liveLocationAndMultilineLocationHeadersAreDetectedAndRenderClickableMapCards() {
        // Live location status strings (English + Hebrew) must be recognized as location signals
        assertTrue(NotificationParser.isLocationSignalText("Live location until 15:30"))
        assertTrue(NotificationParser.isLocationSignalText("Live location ended"))
        assertTrue(NotificationParser.isLocationSignalText("View live location"))
        assertTrue(NotificationParser.isLocationSignalText("מיקום חי עד 15:30"))
        assertTrue(NotificationParser.isLocationSignalText("שיתוף המיקום החי הסתיים"))
        assertTrue(NotificationParser.isLocationSignalText("Location\nAzrieli Center\nTel Aviv"))
        assertTrue(NotificationParser.isLocationSignalText("Live Location\nHerzl St 10, Tel Aviv"))

        // Multi-line Location / Live Location headers without colon must promote stacked place/address lines
        val liveQueries = HtmlGenerator.extractLocationQueries("Live location until 15:30\nAzrieli Center\nTel Aviv")
        assertTrue("Expected non-empty queries for live location without colon", liveQueries.isNotEmpty())
        assertTrue(liveQueries.first().contains("Azrieli Center"))

        val plainMultilineQueries = HtmlGenerator.extractLocationQueries("Location\nDizengoff Square\nTel Aviv")
        assertTrue("Expected non-empty queries for Location newline header", plainMultilineQueries.isNotEmpty())
        assertTrue(plainMultilineQueries.first().contains("Dizengoff Square"))

        // Apple Maps, OpenStreetMap, and URL-encoded %2C coordinates
        assertTrue(HtmlGenerator.isGoogleMapsUrl("https://maps.apple.com/?ll=32.0853,34.7818&q=Tel%20Aviv"))
        assertTrue(HtmlGenerator.isGoogleMapsUrl("https://www.openstreetmap.org/#map=16/32.0853/34.7818"))
        assertEquals(
            "32.0853,34.7818",
            HtmlGenerator.extractCoordinatesPair("https://maps.apple.com/?ll=32.0853,34.7818&q=Tel%20Aviv")
        )
        assertEquals(
            "32.0853,34.7818",
            HtmlGenerator.extractCoordinatesPair("https://www.openstreetmap.org/#map=16/32.0853/34.7818")
        )
        assertTrue(NotificationParser.isLocationSignalText("https://www.google.com/maps?q=32.0853%2C34.7818"))

        // Live-location UI buttons must be treated as UI chrome noise, never as addresses
        assertTrue(HtmlGenerator.isMapUiChromeLabel("View live location"))
        assertTrue(HtmlGenerator.isMapUiChromeLabel("Stop sharing"))
        assertTrue(HtmlGenerator.isMapUiChromeLabel("צפייה במיקום החי"))
        assertTrue(HtmlGenerator.isMapUiChromeLabel("הפסקת השיתוף"))
        assertTrue(HtmlGenerator.isNonAddressLocationUiNoise("View live location"))

        // Verify HTML card renders clickable Google Maps link for multi-line live location without colon
        val html = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Field Trip",
            messages = listOf(
                CapturedMessage(
                    id = "loc-live-1",
                    groupName = "Field Trip",
                    senderName = "Guide",
                    messageText = "Live location until 16:00\nAzrieli Center\nTel Aviv",
                    timestamp = 1_760_000_000_000L,
                    sourcePackage = "com.whatsapp"
                )
            ),
            zoneId = ZoneOffset.UTC
        )
        assertTrue(html.contains("wa-location-card"))
        assertTrue(html.contains("https://www.google.com/maps/search/?api=1&amp;query="))
        assertTrue(html.contains("Azrieli Center"))
    }

    @Test
    fun albumOverflowBadgeParserHandlesLargeAlbumsAndLocalizedVariants() {
        assertEquals(5, WhatsAppAccessibilityService.computeDetectedAlbumPhotoCount(4, "+1", 1))
        assertEquals(10, WhatsAppAccessibilityService.computeDetectedAlbumPhotoCount(4, "+6", 1))
        assertEquals(16, WhatsAppAccessibilityService.computeDetectedAlbumPhotoCount(4, "+12 more", 1))
        assertEquals(20, WhatsAppAccessibilityService.computeDetectedAlbumPhotoCount(4, "+16 photos", 1))
        assertEquals(12, WhatsAppAccessibilityService.computeDetectedAlbumPhotoCount(4, "עוד 8", 1))
        assertEquals(54, WhatsAppAccessibilityService.computeDetectedAlbumPhotoCount(4, "+50", 1))
        assertEquals(100, WhatsAppAccessibilityService.computeDetectedAlbumPhotoCount(4, "+120", 1))
        assertEquals(42, MediaSyncHelper.extractExpectedAlbumCountFromText("42 photos"))
    }

    @Test
    fun multiPassAlbumBurstAttachesAllFifteenImagesBeyondFourInExactOrder() {
        val baseTs = 1_760_000_000_000L
        // Accessibility captured a minute-rounded album row showing 4 visible tiles (before +N was read)
        val initialMsg = CapturedMessage(
            id = "album-15",
            groupName = "Class Photos",
            senderName = "Alice",
            messageText = "4 photos",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            isFromSelf = false
        )

        fun buildCandidate(idx: Int, modOffsetMs: Long): MediaSyncHelper.AssignableMediaCandidate {
            val seq = idx.toString().padStart(4, '0')
            val name = "IMG-20261129-WA$seq.jpg"
            return MediaSyncHelper.AssignableMediaCandidate(
                key = "/wa/Images/$name",
                category = MediaCategory.IMAGES,
                isSentFolder = false,
                isBusiness = false,
                lastModifiedMs = baseTs + modOffsetMs,
                sanitizedFileName = name
            )
        }

        // Pass 1: First 4 photos arrive immediately (t+2s..t+5s)
        val pass1Files = (1..4).map { i -> buildCandidate(i, i * 1_000L + 1_000L) }
        val pass1Assigned = MediaSyncHelper.assignLocalMediaToMessages(
            messages = listOf(initialMsg),
            files = pass1Files,
            hintedCategoryOverrides = mapOf(initialMsg.id to MediaCategory.IMAGES),
            expectedMediaCounts = mapOf(initialMsg.id to 4)
        )[initialMsg.id].orEmpty()
        assertEquals(4, pass1Assigned.size)

        val msgAfterPass1 = initialMsg.copy(
            attachments = pass1Assigned.map { c ->
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    fileName = c.sanitizedFileName,
                    relativePath = "Images/${c.sanitizedFileName}"
                )
            }
        )

        // Pass 2: Photos 5..10 finish downloading 20s..25s after baseTs (previously dropped at #4!)
        val pass2Files = (5..10).map { i -> buildCandidate(i, 15_000L + i * 1_000L) }
        val pass2Assigned = MediaSyncHelper.assignLocalMediaToMessages(
            messages = listOf(msgAfterPass1),
            files = pass2Files,
            alreadyLinkedFileNames = msgAfterPass1.attachments.map { it.fileName }.toSet(),
            hintedCategoryOverrides = mapOf(initialMsg.id to MediaCategory.IMAGES),
            expectedMediaCounts = mapOf(initialMsg.id to 4),
            existingAttachmentMaxLastModifiedMsByMsgId = mapOf(initialMsg.id to (baseTs + 5_000L))
        )[initialMsg.id].orEmpty()
        assertEquals("Pass 2 must attach photos 5..10 without truncating at 4", 6, pass2Assigned.size)

        val msgAfterPass2 = msgAfterPass1.copy(
            attachments = msgAfterPass1.attachments + pass2Assigned.map { c ->
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    fileName = c.sanitizedFileName,
                    relativePath = "Images/${c.sanitizedFileName}"
                )
            }
        )

        // Pass 3: Photos 11..15 finish downloading 50s..68s after baseTs (also past old 60s cap!)
        val pass3Files = (11..15).map { i -> buildCandidate(i, 40_000L + (i - 10) * 5_600L) }
        val pass3Assigned = MediaSyncHelper.assignLocalMediaToMessages(
            messages = listOf(msgAfterPass2),
            files = pass3Files,
            alreadyLinkedFileNames = msgAfterPass2.attachments.map { it.fileName }.toSet(),
            hintedCategoryOverrides = mapOf(initialMsg.id to MediaCategory.IMAGES),
            expectedMediaCounts = mapOf(initialMsg.id to 4),
            existingAttachmentMaxLastModifiedMsByMsgId = mapOf(initialMsg.id to (baseTs + 25_000L))
        )[initialMsg.id].orEmpty()
        assertEquals("Pass 3 must attach photos 11..15", 5, pass3Assigned.size)

        val allNames = (pass1Assigned + pass2Assigned + pass3Assigned).map { it.sanitizedFileName }
        assertEquals(15, allNames.size)
        assertEquals((1..15).map { "IMG-20261129-WA${it.toString().padStart(4, '0')}.jpg" }, allNames)
    }

    @Test
    fun twentyPhotoOutgoingBurstAttachesAllInOrderAndNeverSplitsInHtmlAlbumStrip() {
        val baseTs = 1_760_000_000_000L
        val outgoingAlbum = CapturedMessage(
            id = "out-20",
            groupName = "Trips",
            senderName = "You",
            messageText = "20 photos",
            timestamp = baseTs,
            sourcePackage = "com.whatsapp",
            isFromSelf = true
        )
        val files = (1..20).map { i ->
            val seq = i.toString().padStart(4, '0')
            MediaSyncHelper.AssignableMediaCandidate(
                key = "/wa/Images/Sent/IMG-20261129-WA$seq.jpg",
                category = MediaCategory.IMAGES,
                isSentFolder = true,
                isBusiness = false,
                lastModifiedMs = baseTs + i * 1_500L,
                sanitizedFileName = "IMG-20261129-WA$seq.jpg"
            )
        }
        val assigned = MediaSyncHelper.assignLocalMediaToMessages(
            messages = listOf(outgoingAlbum),
            files = files,
            hintedCategoryOverrides = mapOf(outgoingAlbum.id to MediaCategory.IMAGES),
            expectedMediaCounts = mapOf(outgoingAlbum.id to 20)
        )[outgoingAlbum.id]
        assertNotNull(assigned)
        assertEquals(20, assigned!!.size)
        assertEquals("IMG-20261129-WA0001.jpg", assigned.first().sanitizedFileName)
        assertEquals("IMG-20261129-WA0020.jpg", assigned.last().sanitizedFileName)

        // Render HTML with 12 newer single photos + this 20-photo album (total 32 > 25 budget):
        // The 20-photo album must NEVER split mid-strip!
        val albumWithAtts = outgoingAlbum.copy(
            attachments = assigned.map { c ->
                MediaAttachment(
                    category = MediaCategory.IMAGES,
                    fileName = c.sanitizedFileName,
                    relativePath = "Images/${c.sanitizedFileName}",
                    thumbnailDataUri = "data:image/jpeg;base64,thumb_${c.sanitizedFileName}"
                )
            }
        )
        val newerSingles = (1..12).map { i ->
            CapturedMessage(
                id = "single-$i",
                groupName = "Trips",
                senderName = "Bob",
                messageText = "Photo",
                timestamp = baseTs + 300_000L + i * 10_000L,
                sourcePackage = "com.whatsapp",
                attachments = listOf(
                    MediaAttachment(
                        category = MediaCategory.IMAGES,
                        fileName = "SINGLE_$i.jpg",
                        relativePath = "Images/SINGLE_$i.jpg",
                        thumbnailDataUri = "data:image/jpeg;base64,thumb_single_$i"
                    )
                )
            )
        }
        val html = HtmlGenerator.generateGroupMessagesHtml(
            groupName = "Trips",
            messages = listOf(albumWithAtts) + newerSingles,
            zoneId = ZoneOffset.UTC,
            forDrive = true,
            groupFolderName = "Trips"
        )
        assertTrue(html.contains("<span class=\"media-album-count\">20 photos</span>"))
        assertTrue(html.contains("data-album-index=\"0\" data-album-total=\"20\""))
        assertTrue(html.contains("data-album-index=\"19\" data-album-total=\"20\""))
        assertFalse(html.contains("IMG-20261129-WA0020.jpg</a>\n                </div>\n            </div>"))
    }
}

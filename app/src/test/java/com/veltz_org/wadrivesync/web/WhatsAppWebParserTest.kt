package com.veltz_org.wadrivesync.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class WhatsAppWebParserTest {

    private val zone: ZoneId = ZoneId.of("Asia/Jerusalem")

    @Test
    fun parsePrePlainTextParses24HourIsraelFormat() {
        val parsed = WhatsAppWebParser.parsePrePlainText("[14:32, 30/12/2026] Dana Cohen: ", zone)
        assertNotNull(parsed)
        assertEquals("Dana Cohen", parsed!!.senderName)
        assertTrue(parsed.hasExactTimestamp)
        val expected = LocalDateTime.of(2026, 12, 30, 14, 32).atZone(zone).toInstant().toEpochMilli()
        assertEquals(expected, parsed.timestampMs)
    }

    @Test
    fun parsePrePlainTextParses12HourAmPmFormat() {
        val parsed = WhatsAppWebParser.parsePrePlainText("[2:05 PM, 12/30/2026] Avi: ", zone)
        assertNotNull(parsed)
        assertEquals("Avi", parsed!!.senderName)
        val expected = LocalDateTime.of(2026, 12, 30, 14, 5).atZone(zone).toInstant().toEpochMilli()
        assertEquals(expected, parsed.timestampMs)
    }

    @Test
    fun parsePrePlainTextParsesDotSeparatedDateFormat() {
        val parsed = WhatsAppWebParser.parsePrePlainText("[08:15, 05.01.2026] Noam: ", zone)
        assertNotNull(parsed)
        assertEquals("Noam", parsed!!.senderName)
        val expected = LocalDateTime.of(2026, 1, 5, 8, 15).atZone(zone).toInstant().toEpochMilli()
        assertEquals(expected, parsed.timestampMs)
    }

    @Test
    fun parsePayloadHandlesStatusEvent() {
        val event = WhatsAppWebParser.parsePayload(
            """{"type":"status","loggedIn":true,"activeChat":"CS Study Group"}""",
            zoneId = zone
        )
        assertTrue(event is WebBridgeEvent.Status)
        val status = event as WebBridgeEvent.Status
        assertTrue(status.loggedIn)
        assertEquals("CS Study Group", status.activeChat)
    }

    @Test
    fun parsePayloadHandlesDiscoveredChats() {
        val event = WhatsAppWebParser.parsePayload(
            """{"type":"chats","chats":[{"name":"CS Study","isGroup":true,"unreadCount":3},{"name":"Omer","isGroup":false,"unreadCount":0}]}""",
            zoneId = zone
        )
        assertTrue(event is WebBridgeEvent.DiscoveredChats)
        val chats = (event as WebBridgeEvent.DiscoveredChats).chats
        assertEquals(2, chats.size)
        assertEquals("CS Study", chats[0].name)
        assertTrue(chats[0].isGroup)
        assertEquals(3, chats[0].unreadCount)
        assertEquals("Omer", chats[1].name)
        assertFalse(chats[1].isGroup)
    }

    @Test
    fun parsePayloadMapsMessagesQuotesReactionsEditsAndDeletes() {
        val json = """
            {
              "type": "messages",
              "chatName": "Study Group",
              "messages": [
                {
                  "id": "false_123_AAA",
                  "prePlainText": "[09:10, 30/12/2026] Dana: ",
                  "fromMe": false,
                  "text": "Exam moved to Tuesday",
                  "isEdited": true,
                  "isDeleted": false,
                  "replyToSender": "Avi",
                  "replyToText": "When is the exam?",
                  "reactions": "👍 ❤️"
                },
                {
                  "id": "true_123_BBB",
                  "prePlainText": "[09:12, 30/12/2026] Me: ",
                  "fromMe": true,
                  "text": "",
                  "isDeleted": true
                }
              ]
            }
        """.trimIndent()

        val event = WhatsAppWebParser.parsePayload(json, zoneId = zone)
        assertTrue(event is WebBridgeEvent.CapturedBatch)
        val batch = event as WebBridgeEvent.CapturedBatch
        assertEquals("Study Group", batch.chatName)
        assertEquals(2, batch.candidates.size)

        val first = batch.candidates[0]
        assertEquals("Study Group", first.groupName)
        assertEquals("Dana", first.senderName)
        assertEquals("Exam moved to Tuesday", first.messageText)
        assertEquals("com.whatsapp.web", first.sourcePackage)
        assertTrue(first.hasExactMessageTimestamp)
        assertTrue(first.isEdited)
        assertFalse(first.isFromSelf)
        assertEquals("Avi", first.replyToSender)
        assertEquals("When is the exam?", first.replyToText)
        assertEquals("👍 ❤️", first.reactions)
        assertEquals("Study Group", first.verifiedConversationTitle)
        assertTrue(first.conversationKey!!.startsWith("waweb:"))

        val second = batch.candidates[1]
        assertEquals("You", second.senderName)
        assertTrue(second.isFromSelf)
        assertTrue(second.isDeleted)
    }

    @Test
    fun parsePayloadFormatsPollsAndDocuments() {
        val json = """
            {
              "type": "messages",
              "chatName": "Project Team",
              "messages": [
                {
                  "id": "false_999_POLL",
                  "prePlainText": "[11:00, 30/12/2026] Noam: ",
                  "fromMe": false,
                  "text": "",
                  "pollLines": ["Meeting day?", "Sunday (3)", "Monday (1)"]
                },
                {
                  "id": "false_999_DOC",
                  "prePlainText": "[11:02, 30/12/2026] Maya: ",
                  "fromMe": false,
                  "text": "Here is the PDF",
                  "docName": "slides.pdf"
                }
              ]
            }
        """.trimIndent()
        val batch = WhatsAppWebParser.parsePayload(json, zoneId = zone) as WebBridgeEvent.CapturedBatch
        assertTrue(batch.candidates[0].messageText.contains("Poll: Meeting day?"))
        assertTrue(batch.candidates[0].messageText.contains("Sunday (3)"))
        assertEquals("📄 slides.pdf\nHere is the PDF", batch.candidates[1].messageText)
    }

    @Test
    fun parsePayloadFormatsLocationsContactsAudioVideoGifsStickersAndForwarded() {
        val json = """
            {
              "type": "messages",
              "chatName": "Class Chat",
              "messages": [
                {
                  "id": "m1",
                  "senderName": "Dana",
                  "fromMe": false,
                  "text": "",
                  "locationText": "Tel Aviv (https://maps.google.com/?q=32.08,34.78)"
                },
                {
                  "id": "m2",
                  "senderName": "Avi",
                  "fromMe": false,
                  "text": "",
                  "contactText": "Dr. Cohen",
                  "isForwarded": true
                },
                {
                  "id": "m3",
                  "senderName": "Noa",
                  "fromMe": false,
                  "text": "",
                  "audioLabel": "Voice message (0:42)"
                },
                {
                  "id": "m4",
                  "fromMe": false,
                  "text": "",
                  "mediaKind": "video"
                },
                {
                  "id": "m5",
                  "fromMe": false,
                  "text": "",
                  "mediaKind": "gif"
                },
                {
                  "id": "m6",
                  "fromMe": false,
                  "text": "",
                  "mediaKind": "sticker"
                }
              ]
            }
        """.trimIndent()
        val batch = WhatsAppWebParser.parsePayload(json, zoneId = zone) as WebBridgeEvent.CapturedBatch
        assertEquals(6, batch.candidates.size)
        assertEquals("Dana", batch.candidates[0].senderName)
        assertEquals("📍 Tel Aviv (https://maps.google.com/?q=32.08,34.78)", batch.candidates[0].messageText)
        assertEquals("↪️ Forwarded\n👤 Contact · Dr. Cohen", batch.candidates[1].messageText)
        assertEquals("🎤 Voice message (0:42)", batch.candidates[2].messageText)
        assertEquals("🎥 Video", batch.candidates[3].messageText)
        assertEquals("🎥 GIF", batch.candidates[4].messageText)
        assertEquals("Sticker", batch.candidates[5].messageText)
    }
}

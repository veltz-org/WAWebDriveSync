package com.veltz_org.wadrivesync.web

import com.veltz_org.wadrivesync.service.ExtractedMessageCandidate
import com.veltz_org.wadrivesync.service.NotificationParser
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId

data class WebDiscoveredChat(
    val name: String,
    val isGroup: Boolean = false,
    val unreadCount: Int = 0
)

data class ParsedPrePlainText(
    val senderName: String,
    val timestampMs: Long,
    val hasExactTimestamp: Boolean
)

sealed interface WebBridgeEvent {
    data class Status(val loggedIn: Boolean, val activeChat: String?) : WebBridgeEvent
    data class SyncState(val syncing: Boolean, val currentGroup: String?, val lastSyncMs: Long) : WebBridgeEvent
    data class DiscoveredChats(val chats: List<WebDiscoveredChat>) : WebBridgeEvent
    data class CapturedBatch(
        val chatName: String,
        val candidates: List<ExtractedMessageCandidate>,
        val imageDataUrl: String? = null,
        val chatJid: String? = null
    ) : WebBridgeEvent
}

/**
 * Pure Kotlin parser (zero Android framework dependency) converting payloads from
 * `wa_web_observer.js` into canonical [ExtractedMessageCandidate] records for [WADriveSyncRepository].
 */
object WhatsAppWebParser {

    private val PRE_PLAIN_REGEX = Regex(
        """^\[\s*(\d{1,2}):(\d{2})(?:\s*(AM|PM))?,\s*(\d{1,4})[/.:\-](\d{1,2})[/.:\-](\d{2,4})\s*]\s*(.*?):\s*$""",
        RegexOption.IGNORE_CASE
    )

    fun parsePrePlainText(
        raw: String?,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): ParsedPrePlainText? {
        val cleaned = raw?.trim().orEmpty()
        if (cleaned.isEmpty()) return null
        val match = PRE_PLAIN_REGEX.matchEntire(cleaned) ?: return null

        var hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: return null
        val amPm = match.groupValues[3].uppercase()
        if (amPm == "PM" && hour < 12) hour += 12
        if (amPm == "AM" && hour == 12) hour = 0

        val a = match.groupValues[4].toIntOrNull() ?: return null
        val b = match.groupValues[5].toIntOrNull() ?: return null
        val c = match.groupValues[6].toIntOrNull() ?: return null

        val year: Int
        val month: Int
        val day: Int
        if (a > 31) {
            // YYYY-MM-DD
            year = a
            month = b
            day = c
        } else {
            year = if (c < 100) 2000 + c else c
            if (amPm.isNotEmpty()) {
                // 12-hour locales commonly format MM/DD/YYYY unless first number > 12
                if (a > 12) {
                    day = a
                    month = b
                } else {
                    month = a
                    day = b
                }
            } else {
                // 24-hour locales (including Israel DD/MM/YYYY and DD.MM.YYYY)
                if (b > 12) {
                    month = a
                    day = b
                } else {
                    day = a
                    month = b
                }
            }
        }

        val sender = match.groupValues[7].trim()
        val epochMs = runCatching {
            LocalDateTime.of(
                year,
                month.coerceIn(1, 12),
                day.coerceIn(1, 31),
                hour.coerceIn(0, 23),
                minute.coerceIn(0, 59)
            ).atZone(zoneId).toInstant().toEpochMilli()
        }.getOrNull() ?: return null

        return ParsedPrePlainText(
            senderName = sender,
            timestampMs = epochMs,
            hasExactTimestamp = true
        )
    }

    fun parsePayload(
        rawJson: String,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): WebBridgeEvent? {
        if (rawJson.isBlank()) return null
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        return when (obj.optString("type")) {
            "status" -> {
                val active = obj.optString("activeChat").trim().takeIf { it.isNotEmpty() }
                WebBridgeEvent.Status(
                    loggedIn = obj.optBoolean("loggedIn", false),
                    activeChat = active
                )
            }

            "sync_state" -> {
                val group = obj.optString("currentGroup").trim().takeIf { it.isNotEmpty() }
                val ts = obj.optLong("lastSyncMs", nowMs).takeIf { it > 0L } ?: nowMs
                WebBridgeEvent.SyncState(
                    syncing = obj.optBoolean("syncing", false),
                    currentGroup = group,
                    lastSyncMs = ts
                )
            }

            "chats" -> {
                val arr = obj.optJSONArray("chats") ?: return null
                val list = ArrayList<WebDiscoveredChat>(arr.length())
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val name = item.optString("name").trim()
                    if (name.isEmpty()) continue
                    list.add(
                        WebDiscoveredChat(
                            name = name,
                            isGroup = item.optBoolean("isGroup", false),
                            unreadCount = item.optInt("unreadCount", 0)
                        )
                    )
                }
                WebBridgeEvent.DiscoveredChats(list)
            }

            "messages" -> {
                val chatName = obj.optString("chatName").trim()
                if (chatName.isEmpty()) return null
                val batchChatJid = obj.optString("chatJid").trim().takeIf { it.isNotEmpty() }
                val arr = obj.optJSONArray("messages") ?: return null
                val normKey = NotificationParser.normalizeGroupKey(chatName)
                val convKey = batchChatJid ?: "waweb:$normKey"
                val candidates = ArrayList<ExtractedMessageCandidate>(arr.length())
                var inlineImageUrl: String? = null
                var resolvedJid = batchChatJid

                for (i in 0 until arr.length()) {
                    val m = arr.optJSONObject(i) ?: continue
                    val preParsed = parsePrePlainText(m.optString("prePlainText"), zoneId)
                    val fromMe = m.optBoolean("fromMe", false)
                    val isDeleted = m.optBoolean("isDeleted", false)
                    val isEdited = m.optBoolean("isEdited", false)
                    val rawText = m.optString("text").trim()
                    val docName = m.optString("docName").trim()
                    val locationText = m.optString("locationText").trim()
                    val contactText = m.optString("contactText").trim()
                    val audioLabel = m.optString("audioLabel").trim()
                    val mediaKind = m.optString("mediaKind").trim().lowercase()
                    val isForwarded = m.optBoolean("isForwarded", false)
                    val msgChatJid = m.optString("chatJid").trim().takeIf { it.isNotEmpty() } ?: batchChatJid
                    if (resolvedJid == null && msgChatJid != null) resolvedJid = msgChatJid
                    val waMsgId = m.optString("waMessageId").trim().takeIf { it.isNotEmpty() }
                        ?: m.optString("id").trim().takeIf { it.isNotEmpty() }
                    val pollLines = m.optJSONArray("pollLines")?.toStringList().orEmpty()
                    val imageUrl = m.optString("imageDataUrl").trim().takeIf { it.startsWith("data:image/") }
                    if (imageUrl != null && inlineImageUrl == null) {
                        inlineImageUrl = imageUrl
                    }

                    val bodyText = when {
                        isDeleted -> ""
                        pollLines.isNotEmpty() -> buildString {
                            append("📊 Poll: ")
                            append(pollLines.joinToString("\n"))
                        }
                        docName.isNotEmpty() && rawText.isEmpty() -> "📄 $docName"
                        docName.isNotEmpty() -> "📄 $docName\n$rawText"
                        locationText.isNotEmpty() && rawText.isEmpty() -> "📍 $locationText"
                        locationText.isNotEmpty() -> "📍 $locationText\n$rawText"
                        contactText.isNotEmpty() && rawText.isEmpty() -> "👤 Contact · $contactText"
                        contactText.isNotEmpty() -> "👤 Contact · $contactText\n$rawText"
                        audioLabel.isNotEmpty() && rawText.isEmpty() -> "🎤 $audioLabel"
                        audioLabel.isNotEmpty() -> "🎤 $audioLabel\n$rawText"
                        mediaKind == "video" && rawText.isEmpty() -> "🎥 Video"
                        mediaKind == "gif" && rawText.isEmpty() -> "🎥 GIF"
                        mediaKind == "sticker" && rawText.isEmpty() -> "Sticker"
                        rawText.isEmpty() && imageUrl != null -> "📷 Photo"
                        else -> rawText
                    }
                    val messageText = if (isForwarded && bodyText.isNotEmpty() && !isDeleted) {
                        "↪️ Forwarded\n$bodyText"
                    } else {
                        bodyText
                    }

                    if (messageText.isEmpty() && !isDeleted && imageUrl == null) continue

                    val fallbackSender = m.optString("senderName").trim()
                    val senderName = when {
                        fromMe -> "You"
                        preParsed != null && preParsed.senderName.isNotBlank() -> preParsed.senderName
                        fallbackSender.isNotBlank() -> fallbackSender
                        else -> chatName
                    }
                    val ts = preParsed?.timestampMs
                        ?: m.optLong("timestampMs", 0L).takeIf { it > 0L }
                        ?: nowMs
                    val hasExactTs = preParsed?.hasExactTimestamp == true || m.optLong("timestampMs", 0L) > 0L

                    candidates.add(
                        ExtractedMessageCandidate(
                            groupName = chatName,
                            senderName = senderName,
                            messageText = messageText,
                            timestamp = ts,
                            sourcePackage = "com.whatsapp.web",
                            hasExactMessageTimestamp = hasExactTs,
                            isFromSelf = fromMe,
                            hasPictureExtra = imageUrl != null,
                            replyToSender = m.optString("replyToSender").trim().takeIf { it.isNotEmpty() },
                            replyToText = m.optString("replyToText").trim().takeIf { it.isNotEmpty() },
                            reactions = m.optString("reactions").trim().takeIf { it.isNotEmpty() },
                            isEdited = isEdited,
                            isDeleted = isDeleted,
                            verifiedConversationTitle = chatName,
                            conversationKey = msgChatJid ?: convKey,
                            waMessageId = waMsgId,
                            chatJid = msgChatJid
                        )
                    )
                }
                if (candidates.isEmpty()) return null
                WebBridgeEvent.CapturedBatch(chatName, candidates, inlineImageUrl, resolvedJid)
            }

            else -> null
        }
    }

    private fun JSONArray.toStringList(): List<String> {
        val out = ArrayList<String>(length())
        for (i in 0 until length()) {
            val s = optString(i).trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }
}

package com.veltz_org.wadrivesync.data.model

import com.veltz_org.wadrivesync.data.html.HtmlGenerator
import com.veltz_org.wadrivesync.data.media.MediaSyncHelper
import com.veltz_org.wadrivesync.service.NotificationParser

/**
 * Deterministic anomaly detection & auto-reconciliation engine for captured WhatsApp messages.
 *
 * Scans each group's message stream for:
 *  - `"⤷ You got a reply"` / reply teaser ghost cards or leaked prefixes
 *  - Duplicate/colliding same-millisecond timestamps or chronological inversions
 *  - Missing `@mention` metadata extraction
 *  - Incomplete media albums (`expected > attachments.size`) and empty poll shells
 */
object MessageAnomalyReconciler {

    data class ReconciliationResult(
        val messages: List<CapturedMessage>,
        val changed: Boolean,
        val removedReplyGhosts: Int,
        val repairedTimestamps: Int,
        val repairedBodyPrefixes: Int,
        val repairedMentions: Int,
        val incompleteAlbumIds: List<String>,
        val emptyPollIds: List<String>
    ) {
        val totalRepairs: Int
            get() = removedReplyGhosts + repairedTimestamps + repairedBodyPrefixes + repairedMentions
    }

    private val CHRONO_COMPARATOR = compareBy<CapturedMessage>(
        { it.timestamp },
        { it.occurrenceOrdinal },
        { it.id }
    )

    private val LEADING_DATE_DIVIDER_LINE_REGEX = Regex(
        "^(?:today|yesterday|monday|tuesday|wednesday|thursday|friday|saturday|sunday|" +
            "היום|אתמול|יום\\s+(?:ראשון|שני|שלישי|רביעי|חמישי|שישי|שבת)|" +
            "\\d{1,2}[./-]\\d{1,2}[./-]\\d{2,4}|" +
            "(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\s+\\d{1,2}(?:,?\\s+\\d{2,4})?|" +
            "\\d{1,2}\\s+(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec|בינואר|בפברואר|במרץ|באפריל|במאי|ביוני|ביולי|באוגוסט|בספטמבר|באוקטובר|בנובמבר|בדצמבר)[a-z\\u0590-\\u05FF]*(?:\\s+\\d{2,4})?)$",
        RegexOption.IGNORE_CASE
    )

    private val LEADING_WEEKDAY_SPACE_PREFIX_REGEX = Regex(
        "^(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|yesterday|today)\\s+(?=[\\u0590-\\u05FF\\p{L}\\d])",
        RegexOption.IGNORE_CASE
    )

    internal fun stripLeadingDateDividerPrefix(raw: String): Pair<String, Boolean> {
        if (raw.isBlank()) return raw to false
        val cleaned = NotificationParser.cleanBiDi(raw)
        val lines = cleaned.lines()
        if (lines.size >= 2) {
            val firstTrimmed = lines.first().trim()
            if (firstTrimmed.isNotEmpty() && LEADING_DATE_DIVIDER_LINE_REGEX.matches(firstTrimmed)) {
                val remainder = lines.drop(1).joinToString("\n").trimStart()
                if (remainder.isNotBlank()) {
                    return remainder to true
                }
            }
        }
        val spaceMatch = LEADING_WEEKDAY_SPACE_PREFIX_REGEX.find(cleaned.trimStart())
        if (spaceMatch != null) {
            val remainder = cleaned.trimStart().substring(spaceMatch.range.last + 1).trimStart()
            // Strip inline weekday prefix when immediately followed by non-ASCII (e.g. Hebrew "Thursday חומר למבחן...")
            if (remainder.isNotBlank() && remainder.any { it.code in 0x0590..0x05FF }) {
                return remainder to true
            }
        }
        return raw to false
    }

    fun reconcileGroupMessages(input: List<CapturedMessage>): ReconciliationResult {
        if (input.isEmpty()) {
            return ReconciliationResult(
                messages = emptyList(),
                changed = false,
                removedReplyGhosts = 0,
                repairedTimestamps = 0,
                repairedBodyPrefixes = 0,
                repairedMentions = 0,
                incompleteAlbumIds = emptyList(),
                emptyPollIds = emptyList()
            )
        }

        var changed = false
        var removedReplyGhosts = 0
        var repairedBodyPrefixes = 0
        var repairedMentions = 0
        val cleaned = ArrayList<CapturedMessage>(input.size)
        val strippedDateDividerIds = HashSet<String>()

        for (msg in input) {
            if (NotificationParser.isReplyTeaserNoise(msg.senderName) ||
                NotificationParser.isReplyTeaserNoise(msg.messageText) ||
                HtmlGenerator.shouldExcludeMessage(msg)
            ) {
                removedReplyGhosts++
                changed = true
                continue
            }

            var updated = msg
            if (!msg.isDeleted) {
                val strippedReply = NotificationParser.stripLeadingReplyTeaserLine(msg.messageText)
                if (strippedReply != msg.messageText && strippedReply.isNotBlank()) {
                    updated = updated.copy(messageText = strippedReply)
                    repairedBodyPrefixes++
                    changed = true
                }
                val (strippedDateBody, didStripDate) = stripLeadingDateDividerPrefix(updated.messageText)
                if (didStripDate && strippedDateBody.isNotBlank()) {
                    updated = updated.copy(messageText = strippedDateBody)
                    strippedDateDividerIds.add(updated.id)
                    repairedBodyPrefixes++
                    changed = true
                }
                // Strip broken self-quote artifacts (e.g. split group-invite cards quoting their own body)
                if (!updated.replyToText.isNullOrBlank()) {
                    val normBody = normalizeAlphaNumForEditDedup(updated.messageText)
                    val normQuote = normalizeAlphaNumForEditDedup(updated.replyToText!!)
                    if (normQuote.length >= 6 && normBody.isNotBlank() &&
                        (normBody == normQuote || normBody.contains(normQuote) || normQuote.contains(normBody))
                    ) {
                        updated = updated.copy(replyToText = null, replyToSender = null)
                        repairedBodyPrefixes++
                        changed = true
                    }
                }
                if (updated.mentions.isEmpty() && updated.messageText.contains('@')) {
                    val extractedMentions = NotificationParser.extractMentions(updated.messageText)
                    if (extractedMentions.isNotEmpty()) {
                        updated = updated.copy(mentions = extractedMentions)
                        repairedMentions++
                        changed = true
                    }
                }
            }
            cleaned.add(updated)
        }

        val sorted = cleaned.sortedWith(CHRONO_COMPARATOR).toMutableList()
        if (!changed && sorted != cleaned) {
            changed = true
        }

        // Remove misdated later duplicates (from leaked inline date dividers OR off-screen past-date captures,
        // e.g. Dec 3 messages re-stamped on Dec 16) whenever an authentic earlier non-deleted message has the
        // exact same sender, exact same HH:mm clock time, and exact same normalized body.
        if (sorted.size >= 2) {
            val zone = java.time.ZoneId.systemDefault()
            val toRemoveIndices = HashSet<Int>()
            for (i in sorted.indices) {
                val cur = sorted[i]
                if (cur.isDeleted) continue
                val curZdt = java.time.Instant.ofEpochMilli(cur.timestamp).atZone(zone)
                val curBodyKey = com.veltz_org.wadrivesync.service.MessageDeduplicator.normalizeBodyKeyForSlot(cur.messageText)
                val curSenderKey = com.veltz_org.wadrivesync.service.MessageDeduplicator.normalizeSenderKeyForSlot(cur.senderName)
                if (curBodyKey.isBlank()) continue
                val isDistinctiveCrossDateBody = cur.id in strippedDateDividerIds ||
                    curBodyKey.length >= 12 ||
                    curBodyKey.contains("http")
                if (!isDistinctiveCrossDateBody) continue
                val hasAuthenticEarlier = sorted.indices.any { j ->
                    j < i && j !in toRemoveIndices && !sorted[j].isDeleted && run {
                        val earlier = sorted[j]
                        val ez = java.time.Instant.ofEpochMilli(earlier.timestamp).atZone(zone)
                        (cur.id in strippedDateDividerIds || ez.toLocalDate() != curZdt.toLocalDate()) &&
                            ez.hour == curZdt.hour &&
                            ez.minute == curZdt.minute &&
                            com.veltz_org.wadrivesync.service.MessageDeduplicator.normalizeBodyKeyForSlot(earlier.messageText) == curBodyKey &&
                            (earlier.isFromSelf == cur.isFromSelf &&
                                (cur.isFromSelf || com.veltz_org.wadrivesync.service.MessageDeduplicator.normalizeSenderKeyForSlot(earlier.senderName) == curSenderKey))
                    }
                }
                if (hasAuthenticEarlier) {
                    toRemoveIndices.add(i)
                }
            }
            if (toRemoveIndices.isNotEmpty()) {
                for (idx in toRemoveIndices.sortedDescending()) {
                    sorted.removeAt(idx)
                    removedReplyGhosts++
                }
                changed = true
            }
        }

        // Collapse duplicate PDF/document notification stubs, duplicate call state cards, and rapid edit duplicates.
        if (sorted.size >= 2) {
            val dupIndices = HashSet<Int>()
            for (i in sorted.indices) {
                if (i in dupIndices) continue
                val a = sorted[i]
                if (a.isDeleted) continue
                val aSender = com.veltz_org.wadrivesync.service.MessageDeduplicator.normalizeSenderKeyForSlot(a.senderName)
                val aCall = CallParser.parse(a.messageText)
                val aAlnum = normalizeAlphaNumForEditDedup(a.messageText)

                for (j in (i + 1) until sorted.size) {
                    if (j in dupIndices) continue
                    val b = sorted[j]
                    if (b.isDeleted) continue
                    val dtMs = kotlin.math.abs(b.timestamp - a.timestamp)
                    if (dtMs > 3 * 60_000L) break

                    val bSender = com.veltz_org.wadrivesync.service.MessageDeduplicator.normalizeSenderKeyForSlot(b.senderName)
                    val sameSender = (a.isFromSelf && b.isFromSelf) ||
                        (!a.isFromSelf && !b.isFromSelf && aSender.isNotBlank() && aSender == bSender)

                    // 1. Document/PDF notification stub ("Sent a PDF: <name> (9 pages)") paired with attached document card
                    if (sameSender && a.attachments.isEmpty() && b.attachments.any { it.category == MediaCategory.DOCUMENTS }) {
                        if (isDocStubMatchingAttachments(a.messageText, b.attachments)) {
                            dupIndices.add(i)
                            break
                        }
                    } else if (sameSender && b.attachments.isEmpty() && a.attachments.any { it.category == MediaCategory.DOCUMENTS }) {
                        if (isDocStubMatchingAttachments(b.messageText, a.attachments)) {
                            dupIndices.add(j)
                            continue
                        }
                    }

                    // 2. Call coalescing within 2 minutes (e.g. "Video call / Incoming call" + "Video call / 34 sec",
                    //    or "Voice call / No answer" + "Missed voice call")
                    if (dtMs <= 2 * 60_000L && aCall != null) {
                        val bCall = CallParser.parse(b.messageText)
                        if (bCall != null && aCall.type.name.contains("VIDEO") == bCall.type.name.contains("VIDEO")) {
                            val aRank = callSpecificityRank(a.messageText)
                            val bRank = callSpecificityRank(b.messageText)
                            if (aRank != bRank) {
                                if (aRank < bRank) {
                                    dupIndices.add(i)
                                    break
                                } else {
                                    dupIndices.add(j)
                                    continue
                                }
                            }
                        }
                    }

                    // 3. Rapid edit / trailing-punctuation duplicate within 5 seconds (e.g. "else :" -> "else")
                    val bAlnum = normalizeAlphaNumForEditDedup(b.messageText)
                    if (dtMs <= 5_000L && sameSender && a.attachments.isEmpty() && b.attachments.isEmpty() &&
                        aAlnum.length >= 2 && aAlnum == bAlnum &&
                        a.messageText.trim() != b.messageText.trim()
                    ) {
                        dupIndices.add(i)
                        break
                    }

                    // 3b. Same-minute exact text duplicate cards (e.g. x3/x4 notification + accessibility re-captures)
                    if (dtMs <= 60_000L && sameSender && aAlnum.length >= 6 && aAlnum == bAlnum) {
                        val aRichness = a.attachments.size * 100 +
                            (if (!a.reactions.isNullOrBlank()) 20 else 0) +
                            (if (!a.replyToText.isNullOrBlank()) 10 else 0) +
                            a.messageText.length
                        val bRichness = b.attachments.size * 100 +
                            (if (!b.reactions.isNullOrBlank()) 20 else 0) +
                            (if (!b.replyToText.isNullOrBlank()) 10 else 0) +
                            b.messageText.length
                        if (aRichness < bRichness) {
                            dupIndices.add(i)
                            break
                        } else {
                            dupIndices.add(j)
                            continue
                        }
                    }

                    // 3c. Split group-invite cards within 90 seconds from the same sender
                    //     (e.g. "Group chat invite" + "Join group https://chat.whatsapp.com/..." split across 2-3 cards)
                    if (dtMs <= 90_000L && sameSender && a.attachments.isEmpty() && b.attachments.isEmpty()) {
                        val aLower = NotificationParser.cleanBiDi(a.messageText).lowercase(java.util.Locale.ROOT)
                        val bLower = NotificationParser.cleanBiDi(b.messageText).lowercase(java.util.Locale.ROOT)
                        val aIsInvite = aLower.contains("chat.whatsapp.com/") || aLower.contains("group chat invite") || aLower.contains("join group")
                        val bIsInvite = bLower.contains("chat.whatsapp.com/") || bLower.contains("group chat invite") || bLower.contains("join group")
                        if (aIsInvite && bIsInvite) {
                            val aHasUrl = aLower.contains("chat.whatsapp.com/")
                            val bHasUrl = bLower.contains("chat.whatsapp.com/")
                            if (aHasUrl && !bHasUrl) {
                                dupIndices.add(j)
                                continue
                            } else if (bHasUrl && !aHasUrl) {
                                dupIndices.add(i)
                                break
                            }
                        }
                    }

                    // 4. Duplicate poll cards within 3 minutes (e.g. Accessibility scrape without "Poll: " prefix
                    //    paired with Notification listener card prefixed with "Poll: " / "📊")
                    if (sameSender && a.attachments.isEmpty() && b.attachments.isEmpty()) {
                        val aPoll = PollParser.parse(a.messageText)
                        val bPoll = PollParser.parse(b.messageText)
                        val aNormQ = normalizeAlphaNumForEditDedup(
                            NotificationParser.cleanBiDi(aPoll?.question ?: a.messageText)
                                .replace(PollParser.POLL_HEADER_PREFIX_REGEX, "")
                                .lineSequence()
                                .firstOrNull { it.isNotBlank() }
                                .orEmpty()
                        )
                        val bNormQ = normalizeAlphaNumForEditDedup(
                            NotificationParser.cleanBiDi(bPoll?.question ?: b.messageText)
                                .replace(PollParser.POLL_HEADER_PREFIX_REGEX, "")
                                .lineSequence()
                                .firstOrNull { it.isNotBlank() }
                                .orEmpty()
                        )
                        if ((aPoll != null || bPoll != null) && aNormQ.length >= 6 && aNormQ == bNormQ) {
                            val aScore = (aPoll?.options?.size ?: 0) * 100 + a.messageText.length
                            val bScore = (bPoll?.options?.size ?: 0) * 100 + b.messageText.length
                            if (aScore < bScore) {
                                dupIndices.add(i)
                                break
                            } else {
                                dupIndices.add(j)
                                continue
                            }
                        }
                    }
                }
            }
            if (dupIndices.isNotEmpty()) {
                for (idx in dupIndices.sortedDescending()) {
                    sorted.removeAt(idx)
                    removedReplyGhosts++
                }
                changed = true
            }
        }

        // Cross-date exact-clock-minute (HH:mm) identical URL / long-text duplicate collapse
        // (e.g. 03.12 15:00 real sender link duplicated onto 16.12 15:00 as "You"):
        // keeps the earlier date and real non-"You" sender.
        if (sorted.size >= 2) {
            val zone = java.time.ZoneId.systemDefault()
            val crossDateDupIndices = HashSet<Int>()
            val seenByClockAndBody = HashMap<String, Int>()
            for (i in sorted.indices) {
                val cur = sorted[i]
                if (cur.isDeleted || cur.attachments.isNotEmpty()) continue
                val normBody = normalizeAlphaNumForEditDedup(cur.messageText)
                val hasUrl = cur.messageText.contains("http://", ignoreCase = true) ||
                    cur.messageText.contains("https://", ignoreCase = true)
                if (!hasUrl && normBody.length < 24) continue
                val zdt = java.time.Instant.ofEpochMilli(cur.timestamp).atZone(zone)
                val key = "${zdt.hour}:${zdt.minute}|$normBody"
                val prevIdx = seenByClockAndBody[key]
                if (prevIdx == null) {
                    seenByClockAndBody[key] = i
                } else {
                    val prev = sorted[prevIdx]
                    val prevZdt = java.time.Instant.ofEpochMilli(prev.timestamp).atZone(zone)
                    if (prevZdt.toLocalDate() != zdt.toLocalDate()) {
                        // Prefer non-self real sender; if equal, prefer earlier date (prev)
                        if (prev.isFromSelf && !cur.isFromSelf) {
                            crossDateDupIndices.add(prevIdx)
                            seenByClockAndBody[key] = i
                        } else {
                            crossDateDupIndices.add(i)
                        }
                    }
                }
            }
            if (crossDateDupIndices.isNotEmpty()) {
                for (idx in crossDateDupIndices.sortedDescending()) {
                    sorted.removeAt(idx)
                    removedReplyGhosts++
                }
                changed = true
            }
        }

        // Strict 1-message-per-attachment-filename ownership: prevent the same file (e.g. IMG-20261222-WA0008.jpg)
        // from appearing on two different message cards in the same group.
        val bestOwnerByFileName = HashMap<String, Int>()
        for (i in sorted.indices) {
            val cur = sorted[i]
            if (cur.isDeleted || cur.attachments.isEmpty()) continue
            for (att in cur.attachments) {
                if (MediaSyncHelper.isTemporaryPreviewFileName(att.fileName)) continue
                val key = att.fileName.lowercase(java.util.Locale.ROOT)
                val prevIdx = bestOwnerByFileName[key]
                if (prevIdx == null) {
                    bestOwnerByFileName[key] = i
                } else {
                    val prev = sorted[prevIdx]
                    // Prefer the more specific card (fewer attachments, or newer timestamp when an older album over-grabbed)
                    if (cur.attachments.size < prev.attachments.size ||
                        (cur.attachments.size == prev.attachments.size && cur.timestamp > prev.timestamp)
                    ) {
                        bestOwnerByFileName[key] = i
                    }
                }
            }
        }
        for (i in sorted.indices) {
            val cur = sorted[i]
            if (cur.isDeleted || cur.attachments.isEmpty()) continue
            val filteredAtts = cur.attachments.filter { att ->
                if (MediaSyncHelper.isTemporaryPreviewFileName(att.fileName)) true
                else bestOwnerByFileName[att.fileName.lowercase(java.util.Locale.ROOT)] == i
            }
            if (filteredAtts.size != cur.attachments.size) {
                sorted[i] = cur.copy(attachments = filteredAtts)
                repairedBodyPrefixes++
                changed = true
            }
        }

        var repairedTimestamps = 0
        var prevTs = Long.MIN_VALUE
        for (i in sorted.indices) {
            val cur = sorted[i]
            if (prevTs != Long.MIN_VALUE && cur.timestamp <= prevTs) {
                val bumpedTs = prevTs + 1L
                sorted[i] = cur.copy(timestamp = bumpedTs)
                repairedTimestamps++
                changed = true
                prevTs = bumpedTs
            } else {
                prevTs = cur.timestamp
            }
        }

        val incompleteAlbums = mutableListOf<String>()
        val emptyPolls = mutableListOf<String>()
        for (msg in sorted) {
            if (msg.isDeleted) continue
            val expectedAlbum = MediaSyncHelper.extractExpectedAlbumCountFromText(msg.messageText)
            val permImages = msg.attachments.count {
                it.category == MediaCategory.IMAGES && !MediaSyncHelper.isTemporaryPreviewFileName(it.fileName)
            }
            if (expectedAlbum >= 2 && permImages < expectedAlbum) {
                incompleteAlbums.add(msg.id)
            }
            if (NotificationParser.isPollText(msg.messageText)) {
                val parsedPoll = PollParser.parse(msg.messageText)
                if (parsedPoll == null || parsedPoll.options.isEmpty()) {
                    emptyPolls.add(msg.id)
                }
            }
        }

        return ReconciliationResult(
            messages = sorted,
            changed = changed,
            removedReplyGhosts = removedReplyGhosts,
            repairedTimestamps = repairedTimestamps,
            repairedBodyPrefixes = repairedBodyPrefixes,
            repairedMentions = repairedMentions,
            incompleteAlbumIds = incompleteAlbums,
            emptyPollIds = emptyPolls
        )
    }

    private fun isDocStubMatchingAttachments(stubText: String, attachments: List<MediaAttachment>): Boolean {
        val cleanStub = NotificationParser.cleanBiDi(stubText).trim()
        if (cleanStub.isBlank()) return false
        val lowerStub = cleanStub.lowercase(java.util.Locale.ROOT)
        val looksLikeDocStub = lowerStub.startsWith("sent a pdf") ||
            lowerStub.startsWith("sent a document") ||
            lowerStub.startsWith("📄") ||
            lowerStub.contains(".pdf") ||
            lowerStub.contains("pages)") ||
            lowerStub.contains("עמודים")
        if (!looksLikeDocStub) return false
        val stubNorm = normalizeAlphaNumForEditDedup(cleanStub)
        if (stubNorm.length < 3) return false
        return attachments.any { att ->
            if (att.category != MediaCategory.DOCUMENTS) return@any false
            val stem = att.fileName.substringBeforeLast('.').ifBlank { att.fileName }
            val stemNorm = normalizeAlphaNumForEditDedup(stem)
            stemNorm.length >= 3 && (stubNorm.contains(stemNorm) || stemNorm.contains(stubNorm))
        }
    }

    private fun callSpecificityRank(text: String): Int {
        val lower = NotificationParser.cleanBiDi(text).lowercase(java.util.Locale.ROOT)
        if (Regex("\\d+\\s*(?:sec|min|hr|שנ|דק|שע)|\\d+:\\d+").containsMatchIn(lower)) return 3
        if (lower.contains("missed") || lower.contains("שלא נענתה") || lower.contains("הוחמצה")) return 2
        if (lower.contains("no answer") || lower.contains("אין מענה") ||
            lower.contains("incoming call") || lower.contains("outgoing call") ||
            lower.contains("שיחה נכנסת") || lower.contains("שיחה יוצאת")
        ) return 1
        return 0
    }

    private fun normalizeAlphaNumForEditDedup(raw: String): String {
        val cleaned = NotificationParser.cleanBiDi(raw).lowercase(java.util.Locale.ROOT)
        val sb = StringBuilder(cleaned.length)
        for (ch in cleaned) {
            if (ch.isLetterOrDigit()) sb.append(ch)
        }
        return sb.toString()
    }
}

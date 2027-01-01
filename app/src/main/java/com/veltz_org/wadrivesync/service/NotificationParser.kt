package com.veltz_org.wadrivesync.service

import android.app.Notification
import android.app.Person
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.text.Spanned
import android.text.style.URLSpan
import androidx.core.app.NotificationCompat
import com.veltz_org.wadrivesync.data.html.HtmlGenerator
import com.veltz_org.wadrivesync.data.media.MediaSyncHelper
import com.veltz_org.wadrivesync.data.model.CallParser
import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.data.model.MediaAttachment
import com.veltz_org.wadrivesync.data.model.MediaCategory
import com.veltz_org.wadrivesync.data.model.PollParser
import com.veltz_org.wadrivesync.data.model.ReactionFormatter
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

data class ParsedStyleMessage(
    val senderName: String?,
    val text: String?,
    val timestamp: Long,
    val isFromSelf: Boolean = false,
    val dataUri: String? = null,
    val dataMimeType: String? = null,
    val embeddedUrls: List<String> = emptyList(),
    val replyToSender: String? = null,
    val replyToText: String? = null
)

data class NotificationPayload(
    val packageName: String,
    val postTime: Long,
    val flags: Int,
    val category: String?,
    val isOngoing: Boolean,
    val isGroupSummary: Boolean,
    val conversationTitle: String?,
    val title: String?,
    val subText: String?,
    val text: String?,
    val bigText: String?,
    val isGroupConversation: Boolean,
    val styleConversationTitle: String?,
    val styleMessages: List<ParsedStyleMessage>,
    val styleUserName: String? = null,
    val hasPictureExtra: Boolean = false,
    val textLines: List<String> = emptyList(),
    val extraLocationHint: String? = null,
    val rawExtrasTexts: List<String> = emptyList(),
    val notificationTag: String? = null,
    val shortcutId: String? = null,
    val hasMessagingStyle: Boolean = false,
    val remoteInputHistory: List<String> = emptyList(),
    val standardEmbeddedUrls: List<String> = emptyList()
)

enum class ReactionTargetKind {
    LOCATION,
    POLL,
    CONTACT,
    EVENT,
    ANY_MESSAGE
}

internal enum class NotificationFastFilterResult {
    PROCEED,
    SKIP_NON_WHITELISTED_APP,
    SKIP_ONGOING_OR_CATEGORY,
    SKIP_SYSTEM_OR_SUMMARY,
    SKIP_NO_TRACKED_GROUPS,
    SKIP_UNTRACKED_CHAT
}

data class ExtractedMessageCandidate(
    val groupName: String,
    val senderName: String,
    val messageText: String,
    val timestamp: Long,
    val sourcePackage: String,
    val hasExactMessageTimestamp: Boolean,
    val isFromSelf: Boolean = false,
    val mediaUri: String? = null,
    val mediaMimeType: String? = null,
    val hasPictureExtra: Boolean = false,
    val replyToSender: String? = null,
    val replyToText: String? = null,
    val reactions: String? = null,
    val isEdited: Boolean = false,
    val isDeleted: Boolean = false,
    val isReactionOnly: Boolean = false,
    val reactionTargetText: String? = null,
    val reactionTargetCategory: MediaCategory? = null,
    val reactionTargetKind: ReactionTargetKind? = null,
    val occurrenceIndex: Int = 1,
    val allowBareLocationUpgrade: Boolean = false,
    val allowDeletedTimestampFallback: Boolean = true,
    val excludedLiveTextsInSameMinute: Set<String> = emptySet(),
    val isFromRefiredOrSummaryNotification: Boolean = false,
    val verifiedConversationTitle: String? = null,
    val conversationKey: String? = null,
    val expectedAlbumCount: Int = 1,
    val pictureFingerprint: String? = null,
    val mentions: List<String> = emptyList(),
    val isChatListPreview: Boolean = false,
    val waMessageId: String? = null,
    val chatJid: String? = null
)

data class ParsedReactionNotification(
    val emoji: String,
    val targetText: String?,
    val targetCategory: MediaCategory?,
    val targetKind: ReactionTargetKind? = null
)

object NotificationParser {

    val SUPPORTED_PACKAGES: Set<String> = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b"
    )

    private val IGNORED_CATEGORIES: Set<String> = setOf(
        Notification.CATEGORY_CALL,
        "missed_call",
        Notification.CATEGORY_SERVICE,
        Notification.CATEGORY_PROGRESS,
        Notification.CATEGORY_STATUS,
        Notification.CATEGORY_SYSTEM,
        Notification.CATEGORY_TRANSPORT
    )

    private val NON_CONVERSATION_TAG_TOKENS: Set<String> = setOf(
        "summary",
        "group_summary",
        "whatsapp",
        "missed_call",
        "call",
        "backup",
        "service",
        "status",
        "0"
    )

    private fun isEmojiCodePoint(cp: Int): Boolean {
        return cp in 0x1F000..0x1FAFF ||
            cp in 0x2600..0x27BF ||
            cp in 0x2300..0x23FF ||
            cp in 0x2B00..0x2BFF ||
            cp in 0x25A0..0x25FF ||
            cp in 0x2194..0x21AA ||
            cp == 0x200D ||
            cp == 0xFE0E ||
            cp == 0xFE0F ||
            cp == 0x20E3 ||
            cp == 0x203C ||
            cp == 0x2049 ||
            cp == 0x2139 ||
            cp == 0x3030 ||
            cp == 0x303D ||
            cp == 0x3297 ||
            cp == 0x3299
    }

    fun stripEmojisForLog(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val cp = Character.codePointAt(raw, i)
            val charCount = Character.charCount(cp)
            if (!isEmojiCodePoint(cp)) {
                sb.appendCodePoint(cp)
            }
            i += charCount
        }
        return sb.toString()
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    /**
     * Resolves a stable WhatsApp conversation identity key from Android's `shortcutId` or `sbn.tag`
     * (e.g. `120363...@g.us` for groups or `9725...@s.whatsapp.net` for 1-on-1 chats), ignoring
     * generic summary/system notification tags.
     */
    fun resolveConversationKey(shortcutId: String?, tag: String?): String? {
        val candidates = listOfNotNull(shortcutId?.trim(), tag?.trim())
        for (raw in candidates) {
            if (raw.isBlank()) continue
            val lower = raw.lowercase(Locale.ROOT)
            if (lower in NON_CONVERSATION_TAG_TOKENS || lower in SUPPORTED_PACKAGES || lower == "whatsapp") continue
            if (lower.contains("summary") || lower.contains("backup") || lower.contains("missed_call")) continue
            if (lower.endsWith("@g.us") ||
                lower.endsWith("@s.whatsapp.net") ||
                lower.endsWith("@lid") ||
                lower.endsWith("@c.us") ||
                lower.length >= 6
            ) {
                return lower
            }
        }
        return null
    }

    /**
     * Pre-indexed, immutable O(1) whitelist lookup built whenever trackedGroups changes,
     * eliminating per-notification linear scans and repeated title normalization in onNotificationPosted.
     */
    class TrackedGroupIndex internal constructor(
        val trackedGroups: List<String>,
        private val exactCleanLowerMap: Map<String, String>,
        private val normalizedKeyMap: Map<String, String>,
        private val ambiguousNormalizedKeys: Set<String> = emptySet(),
        private val normalizedEntriesForEllipsis: List<Pair<String, String>> = emptyList()
    ) {
        val isEmpty: Boolean get() = trackedGroups.isEmpty()

        fun match(candidateTitle: String?): String? {
            if (candidateTitle.isNullOrBlank() || isEmpty) return null
            if (candidateTitle.indexOf('\n') >= 0 && candidateTitle.trim().lines().count { it.isNotBlank() } > 1) {
                return null
            }
            val cleaned = cleanTitle(candidateTitle)
            if (cleaned.isBlank()) return null

            exactCleanLowerMap[cleaned.lowercase(Locale.ROOT)]?.let { return it }

            val withoutCount = stripMessageCountSuffix(cleaned)
            if (withoutCount != cleaned && withoutCount.isNotBlank()) {
                exactCleanLowerMap[withoutCount.lowercase(Locale.ROOT)]?.let { return it }
            }

            // Strictly exact normalized match only (never loose substring/separator splitting across groups).
            // If two tracked groups normalize to the same key, reject ambiguous fallback.
            val candidateNormalized = normalizeGroupKey(cleaned)
            if (candidateNormalized.isNotBlank() && candidateNormalized !in ambiguousNormalizedKeys) {
                normalizedKeyMap[candidateNormalized]?.let { return it }
            }

            // Strictly handle WhatsApp toolbar/notification ellipsized long group titles
            // (e.g. "9th grade English with rev…" / "9th grade English with...").
            // Only active when candidate explicitly ends with ellipsis, stripped prefix >= 12 chars,
            // and EXACTLY ONE canonical tracked group matches that prefix.
            val ellipsisBase = stripTrailingEllipsisIfPresent(withoutCount)
            if (ellipsisBase != null) {
                val prefixNorm = normalizeGroupKey(ellipsisBase)
                if (prefixNorm.length >= MIN_ELLIPSIZED_PREFIX_LEN) {
                    val matchedCanonicals = LinkedHashSet<String>(2)
                    for ((entryNorm, canonical) in normalizedEntriesForEllipsis) {
                        if (entryNorm.length > prefixNorm.length && entryNorm.startsWith(prefixNorm)) {
                            matchedCanonicals.add(canonical)
                            if (matchedCanonicals.size > 1) break
                        }
                    }
                    if (matchedCanonicals.size == 1) {
                        return matchedCanonicals.first()
                    }
                }
            }
            return null
        }

        companion object {
            val EMPTY = TrackedGroupIndex(emptyList(), emptyMap(), emptyMap(), emptySet(), emptyList())

            fun build(
                trackedGroups: List<String>,
                aliasesByCanonicalGroup: Map<String, Collection<String>> = emptyMap()
            ): TrackedGroupIndex {
                if (trackedGroups.isEmpty()) return EMPTY
                val exactMap = HashMap<String, String>(trackedGroups.size * 3)
                val ambiguousExact = HashSet<String>()
                val normMap = HashMap<String, String>(trackedGroups.size * 3)
                val ambiguousNorms = HashSet<String>()
                val ellipsisEntries = ArrayList<Pair<String, String>>(trackedGroups.size * 2)

                fun registerKey(label: String, canonical: String, isPrimary: Boolean) {
                    val cleanLower = cleanTitle(label).lowercase(Locale.ROOT)
                    if (cleanLower.isNotBlank()) {
                        val prev = exactMap[cleanLower]
                        if (prev == null) {
                            exactMap[cleanLower] = canonical
                        } else if (prev != canonical) {
                            if (isPrimary) {
                                // Primary whatsappTitle always wins over another group's display alias
                                exactMap[cleanLower] = canonical
                            } else {
                                ambiguousExact.add(cleanLower)
                            }
                        }
                    }
                    val norm = normalizeGroupKey(label)
                    if (norm.isNotBlank()) {
                        val existing = normMap[norm]
                        if (existing == null) {
                            normMap[norm] = canonical
                        } else if (existing != canonical) {
                            ambiguousNorms.add(norm)
                        }
                        ellipsisEntries.add(norm to canonical)
                    }
                }

                // Register primary whatsappTitles first so they always take precedence.
                for (group in trackedGroups) {
                    registerKey(group, group, isPrimary = true)
                }
                // Register unambiguous displayName / alias strings (only when distinct & non-colliding).
                val primaryExactSet = exactMap.keys.toHashSet()
                val primaryNormSet = normMap.keys.toHashSet()
                for (group in trackedGroups) {
                    val aliases = aliasesByCanonicalGroup[group].orEmpty()
                    for (rawAlias in aliases) {
                        val aliasClean = cleanTitle(rawAlias)
                        if (aliasClean.isBlank() || aliasClean.equals(cleanTitle(group), ignoreCase = true)) continue
                        val aliasLower = aliasClean.lowercase(Locale.ROOT)
                        val aliasNorm = normalizeGroupKey(aliasClean)
                        if (aliasLower in primaryExactSet || aliasNorm in primaryNormSet) continue
                        registerKey(aliasClean, group, isPrimary = false)
                    }
                }
                for (amb in ambiguousExact) {
                    if (amb !in primaryExactSet) exactMap.remove(amb)
                }
                return TrackedGroupIndex(
                    trackedGroups = trackedGroups,
                    exactCleanLowerMap = exactMap,
                    normalizedKeyMap = normMap,
                    ambiguousNormalizedKeys = ambiguousNorms,
                    normalizedEntriesForEllipsis = ellipsisEntries.distinct()
                )
            }
        }
    }

    /**
     * Zero-I/O, O(1) in-memory pre-filter evaluated BEFORE MessagingStyle extraction or recursive Bundle inspection.
     * Exits immediately for non-whitelisted apps, ongoing/system/summary notifications, empty tracked lists,
     * and untracked chats.
     */
    internal fun fastFilterRawNotification(
        packageName: String?,
        isOngoing: Boolean,
        category: String?,
        isGroupSummary: Boolean,
        rawConversationTitle: String?,
        rawTitle: String?,
        rawText: String?,
        trackedGroups: List<String>
    ): NotificationFastFilterResult = fastFilterRawNotificationWithIndex(
        packageName = packageName,
        isOngoing = isOngoing,
        category = category,
        isGroupSummary = isGroupSummary,
        rawConversationTitle = rawConversationTitle,
        rawTitle = rawTitle,
        rawText = rawText,
        trackedIndex = TrackedGroupIndex.build(trackedGroups)
    )

    internal fun fastFilterRawNotificationWithIndex(
        packageName: String?,
        isOngoing: Boolean,
        category: String?,
        isGroupSummary: Boolean,
        rawConversationTitle: String?,
        rawTitle: String?,
        rawText: String?,
        trackedIndex: TrackedGroupIndex,
        hasBundledMessages: Boolean = false
    ): NotificationFastFilterResult {
        if (packageName == null || packageName !in SUPPORTED_PACKAGES) {
            return NotificationFastFilterResult.SKIP_NON_WHITELISTED_APP
        }
        if (isOngoing || (category != null && category.lowercase(Locale.ROOT) in IGNORED_CATEGORIES)) {
            return NotificationFastFilterResult.SKIP_ONGOING_OR_CATEGORY
        }
        // Strictly ignore ALL group summary notifications so multi-chat summaries never leak or pollute UI.
        if (isGroupSummary) {
            return NotificationFastFilterResult.SKIP_SYSTEM_OR_SUMMARY
        }
        val topTitle = rawConversationTitle?.takeIf { it.isNotBlank() }
            ?: rawTitle?.takeIf { it.isNotBlank() }
        if (topTitle != null && (
            isSystemNotificationTitle(topTitle) ||
                isMediaOrCountSummary(topTitle) ||
                CallParser.parse(topTitle) != null
            )
        ) {
            return NotificationFastFilterResult.SKIP_SYSTEM_OR_SUMMARY
        }
        if (rawTitle != null && (isSystemNotificationTitle(rawTitle) || CallParser.parse(rawTitle) != null)) {
            return NotificationFastFilterResult.SKIP_SYSTEM_OR_SUMMARY
        }
        val cleanedConv = rawConversationTitle?.lines()?.firstOrNull { it.isNotBlank() }
            ?.let(::cleanTitle)
            ?.takeIf { it.isNotBlank() && !isGenericAppOrSummaryTitle(it) && !isMediaOrCountSummary(it) }
        val cleanedTitle = rawTitle?.lines()?.firstOrNull { it.isNotBlank() }
            ?.let(::cleanTitle)
            ?.takeIf { it.isNotBlank() && !isGenericAppOrSummaryTitle(it) && !isMediaOrCountSummary(it) }
        if (cleanedConv == null && cleanedTitle == null) {
            return NotificationFastFilterResult.SKIP_SYSTEM_OR_SUMMARY
        }
        if (!hasBundledMessages && rawText != null && cleanedConv == null &&
            (isSystemNotificationTitle(rawText) || SUMMARY_BODY_REGEX.matches(cleanBiDi(rawText)))
        ) {
            return NotificationFastFilterResult.SKIP_SYSTEM_OR_SUMMARY
        }
        if (trackedIndex.isEmpty) {
            return NotificationFastFilterResult.SKIP_NO_TRACKED_GROUPS
        }

        val candidateTitles = ArrayList<String>(8)
        fun addTitleVariants(rawClean: String) {
            candidateTitles.add(rawClean)
            if (rawClean.contains('@')) {
                val atIdx = rawClean.lastIndexOf('@')
                if (atIdx > 0) {
                    candidateTitles.add(rawClean.substring(atIdx + 1).trim())
                    candidateTitles.add(rawClean.substring(0, atIdx).trim())
                }
            }
            if (rawClean.contains(':')) {
                val colonIdx = rawClean.indexOf(':')
                if (colonIdx > 0) {
                    candidateTitles.add(rawClean.substring(0, colonIdx).trim())
                    candidateTitles.add(rawClean.substring(colonIdx + 1).trim())
                }
            }
        }
        if (cleanedConv != null) {
            // When an explicit conversationTitle is present, ONLY match against it — never fall back to
            // EXTRA_TITLE (which may hold a sender name in an untracked group that collides with a tracked chat).
            addTitleVariants(cleanedConv)
        } else if (cleanedTitle != null) {
            addTitleVariants(cleanedTitle)
        }

        if (candidateTitles.isNotEmpty()) {
            val matchesTracked = candidateTitles.any { trackedIndex.match(it) != null }
            if (!matchesTracked) {
                return NotificationFastFilterResult.SKIP_UNTRACKED_CHAT
            }
        }
        return NotificationFastFilterResult.PROCEED
    }

    internal fun extractFastObservedChatTitle(
        rawConversationTitle: String?,
        rawTitle: String?,
        isGroupConversation: Boolean = false,
        hasConversationSignal: Boolean = true
    ): String? {
        if (!hasConversationSignal) return null
        val conv = rawConversationTitle?.lines()?.firstOrNull { it.isNotBlank() }
            ?.let { stripMessageCountSuffix(cleanTitle(it)) }
            ?.takeIf { !isInvalidChatTitle(it) }
        if (conv != null) return conv

        val titleLine = rawTitle?.lines()?.firstOrNull { it.isNotBlank() } ?: return null
        val cleaned = cleanTitle(titleLine)
        if (cleaned.isBlank() || isGenericAppOrSummaryTitle(cleaned) || isMediaOrCountSummary(cleaned)) return null
        if (isGroupConversation && !cleaned.contains('@') && !cleaned.contains(':')) {
            // Without EXTRA_CONVERSATION_TITLE in a group conversation, EXTRA_TITLE may be a sender name.
            return null
        }
        val extracted = when {
            cleaned.contains('@') -> {
                val atIdx = cleaned.lastIndexOf('@')
                if (atIdx > 0) stripMessageCountSuffix(cleaned.substring(atIdx + 1).trim())
                else stripMessageCountSuffix(cleaned)
            }
            cleaned.contains(':') -> {
                stripMessageCountSuffix(cleaned.substringBefore(':').trim())
            }
            else -> stripMessageCountSuffix(cleaned)
        }
        return extracted.takeUnless { isInvalidChatTitle(it) }
    }

    private val BIDI_CHARS_REGEX = Regex("[\\u061C\\u200B-\\u200F\\u202A-\\u202E\\u2060\\u2066-\\u2069\\uFEFF]")
    private val VARIATION_SELECTOR_REGEX = Regex("[\\uFE0E\\uFE0F]")
    private val NBSP_REGEX = Regex("[\\u00A0\\u202F]")
    private val DOUBLE_QUOTES_REGEX = Regex("[\\u05F4\\u201C\\u201D\\u201E\\u2033]")
    private val SINGLE_QUOTES_REGEX = Regex("[\\u05F3\\u2018\\u2019\\u201A\\u2032]")
    private val QUOTE_STRIP_REGEX = Regex("[\"'\\u05F4\\u05F3\\u201C\\u201D\\u201E\\u2033\\u2018\\u2019\\u201A\\u2032]")
    private val PUNCT_REGEX = Regex("[^\\p{L}\\p{N}\\s]+")
    private val MULTI_SPACE_REGEX = Regex("\\s+")
    // Strip trailing "(2)", "(2 messages)", "(5 new messages)", "(12 הודעות חדשות)", "(3 unread)", etc.
    private val COUNT_SUFFIX_REGEX = Regex(
        "\\s*\\(\\d+(?:\\s+[^)]+)?\\)$"
    )
    private val SUMMARY_BODY_REGEX = Regex(
        "^(?:" +
            "checking for new messages.*|" +
            "בדיקת הודעות חדשות.*|" +
            "\\d+\\s+(?:new\\s+)?messages?(?:\\s+(?:from|in)\\s+\\d+\\s+(?:chats?|conversations?))?|" +
            "\\d+\\s+הודעות(?:\\s+חדשות)?(?:\\s+מ-?\\d+\\s+צ'אטים)?|" +
            "whatsapp web is currently active.*" +
            ")$",
        RegexOption.IGNORE_CASE
    )

    fun fromStatusBarNotification(sbn: StatusBarNotification): NotificationPayload {
        val notification = sbn.notification
        val extras = notification.extras ?: Bundle.EMPTY

        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        val styleUser = style?.user
        val styleUserName = styleUser?.name?.toString()?.let(::cleanTitle)
            ?.takeIf { it.isNotBlank() && !isGenericAppOrSummaryTitle(it) }

        val styleMessages = if (style != null && (style.messages.isNotEmpty() || style.historicMessages.isNotEmpty())) {
            // Preserve all distinct MessagingStyle entries including multi-photo albums sharing the same second/text
            // (distinct dataUri or repeated image items in style.messages must never be collapsed).
            val liveMessageKeys = HashSet<String>(style.messages.size * 2)
            for (liveMsg in style.messages) {
                liveMessageKeys.add(
                    "${liveMsg.person?.name?.toString().orEmpty()}|${liveMsg.text?.toString().orEmpty()}|${liveMsg.timestamp}|${liveMsg.dataUri?.toString().orEmpty()}|${liveMsg.dataMimeType.orEmpty()}"
                )
            }
            val combinedStyleMsgs = buildList {
                val seenHistoric = HashSet<String>()
                for (hist in style.historicMessages) {
                    val key = "${hist.person?.name?.toString().orEmpty()}|${hist.text?.toString().orEmpty()}|${hist.timestamp}|${hist.dataUri?.toString().orEmpty()}|${hist.dataMimeType.orEmpty()}"
                    if (key !in liveMessageKeys && seenHistoric.add(key)) {
                        add(hist)
                    }
                }
                addAll(style.messages)
            }
            val hasAnyNamedPerson = combinedStyleMsgs.any { it.person != null && !it.person?.name.isNullOrBlank() }
            combinedStyleMsgs.map { msg ->
                val person = msg.person
                val personName = person?.name?.toString()
                val sameKey = !styleUser?.key.isNullOrBlank() && person?.key == styleUser?.key
                val sameName = !styleUserName.isNullOrBlank() &&
                    !personName.isNullOrBlank() &&
                    cleanTitle(personName).equals(styleUserName, ignoreCase = true)
                // Only treat a null person as outgoing "You" when this is a multi-message MessagingStyle
                // thread that has other named incoming Person entries (Android direct-reply convention).
                val isConfirmedNullPersonSelfReply = person == null &&
                    styleUser != null &&
                    combinedStyleMsgs.size > 1 &&
                    hasAnyNamedPerson
                val isSelf = sameKey || sameName || isSelfSenderName(personName) || isConfirmedNullPersonSelfReply

                val msgCharSeq = msg.text
                val embeddedUrls = extractSpannedUrls(msgCharSeq)
                val personUri = runCatching { person?.uri?.trim()?.takeIf { it.isNotBlank() } }.getOrNull()
                val msgExtras = runCatching { msg.extras }.getOrNull()
                val extraReplySender = msgExtras?.let(::extractReplySenderFromBundle)
                val extraReplyText = msgExtras?.let(::extractReplyTextFromBundle)

                ParsedStyleMessage(
                    senderName = personName,
                    text = msgCharSeq?.toString(),
                    timestamp = msg.timestamp,
                    isFromSelf = isSelf,
                    dataUri = msg.dataUri?.toString(),
                    dataMimeType = msg.dataMimeType,
                    embeddedUrls = if (personUri != null && (
                        personUri.startsWith("geo:", ignoreCase = true) ||
                            personUri.startsWith("tel:", ignoreCase = true) ||
                            isLocationUri(personUri)
                        )
                    ) {
                        (embeddedUrls + personUri).distinct()
                    } else {
                        embeddedUrls
                    },
                    replyToSender = extraReplySender,
                    replyToText = extraReplyText
                )
            }
        } else {
            parseRawMessagesExtra(extras, styleUserName)
        }

        val remoteInputHistory = extras.getCharSequenceArray(Notification.EXTRA_REMOTE_INPUT_HISTORY)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotBlank() } }
            ?.asReversed()
            .orEmpty()

        val isGroupConv = style?.isGroupConversation
            ?: extras.getBoolean(NotificationCompat.EXTRA_IS_GROUP_CONVERSATION, false)

        @Suppress("DEPRECATION")
        val hasPicture = extras.containsKey(Notification.EXTRA_PICTURE) &&
            extras.get(Notification.EXTRA_PICTURE) != null

        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.takeIf { line -> line.isNotBlank() } }
            .orEmpty()
        val (extraLocationHint, rawExtrasTexts) = extractBundleInspectionData(
            extras = extras,
            styleUris = (styleMessages.mapNotNull { it.dataUri } + styleMessages.flatMap { it.embeddedUrls }).distinct()
        )

        val textCharSeq = extras.getCharSequence(Notification.EXTRA_TEXT)
        val bigTextCharSeq = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
        val standardUrls = (extractSpannedUrls(textCharSeq) + extractSpannedUrls(bigTextCharSeq)).distinct()
        val notifShortcutId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notification.shortcutId
        } else {
            null
        }
        return NotificationPayload(
            packageName = sbn.packageName,
            postTime = sbn.postTime,
            flags = notification.flags,
            category = notification.category,
            isOngoing = sbn.isOngoing,
            isGroupSummary = NotificationCompat.isGroupSummary(notification) ||
                (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0,
            conversationTitle = extras.getCharSequence(NotificationCompat.EXTRA_CONVERSATION_TITLE)?.toString(),
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            text = textCharSeq?.toString(),
            bigText = bigTextCharSeq?.toString(),
            isGroupConversation = isGroupConv,
            styleConversationTitle = style?.conversationTitle?.toString(),
            styleMessages = styleMessages,
            styleUserName = styleUserName,
            hasPictureExtra = hasPicture,
            textLines = textLines,
            extraLocationHint = extraLocationHint,
            rawExtrasTexts = rawExtrasTexts,
            notificationTag = sbn.tag,
            shortcutId = notifShortcutId,
            hasMessagingStyle = style != null,
            remoteInputHistory = remoteInputHistory,
            standardEmbeddedUrls = standardUrls
        )
    }

    @Suppress("DEPRECATION")
    private fun extractSpannedUrls(cs: CharSequence?): List<String> {
        val spanned = cs as? Spanned ?: return emptyList()
        val spans = runCatching { spanned.getSpans(0, spanned.length, URLSpan::class.java) }.getOrNull()
            ?: return emptyList()
        return spans.mapNotNull { it?.url?.trim()?.takeIf { u -> u.isNotBlank() } }.distinct()
    }

    private fun extractBundleInspectionData(
        extras: Bundle,
        styleUris: List<String>
    ): Pair<String?, List<String>> {
        val collectedTexts = linkedSetOf<String>()
        val candidateLocationStrings = linkedSetOf<String>()
        styleUris.forEach { uri ->
            if (isLocationUri(uri)) {
                candidateLocationStrings.add(uri)
            }
        }

        fun recordUrlCandidate(rawUrl: String, looksLikeLocKey: Boolean) {
            val cleanUrl = rawUrl.trim()
            if (cleanUrl.isBlank()) return
            collectedTexts.add(cleanUrl)
            if (isLocationUri(cleanUrl) || looksLikeLocKey || containsExplicitLocationSignal(cleanUrl)) {
                candidateLocationStrings.add(cleanUrl)
            }
        }

        fun inspectPersonObject(personObj: Any?, looksLikeLocKey: Boolean) {
            if (personObj == null) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && personObj is Person) {
                personObj.name?.toString()?.let(::cleanBiDi)?.takeIf { it.isNotBlank() }?.let {
                    collectedTexts.add(it)
                }
                personObj.uri?.let { uriStr -> recordUrlCandidate(uriStr, looksLikeLocKey) }
            } else if (personObj is androidx.core.app.Person) {
                personObj.name?.toString()?.let(::cleanBiDi)?.takeIf { it.isNotBlank() }?.let {
                    collectedTexts.add(it)
                }
                personObj.uri?.let { uriStr -> recordUrlCandidate(uriStr, looksLikeLocKey) }
            }
        }

        fun inspectCharSequence(cs: CharSequence, looksLikeLocKey: Boolean) {
            val s = cleanBiDi(cs.toString())
            if (s.isNotBlank()) {
                collectedTexts.add(s)
                if (looksLikeLocKey || containsExplicitLocationSignal(s)) {
                    candidateLocationStrings.add(s)
                }
            }
            extractSpannedUrls(cs).forEach { url ->
                recordUrlCandidate(url, looksLikeLocKey)
            }
        }

        @Suppress("DEPRECATION")
        fun visitBundle(bundle: Bundle, depth: Int) {
            if (depth > 2) return
            val keys = runCatching { bundle.keySet() }.getOrNull() ?: return
            var bundleLat: Double? = null
            var bundleLng: Double? = null
            for (key in keys) {
                val value = runCatching { bundle.get(key) }.getOrNull() ?: continue
                val keyLower = key.lowercase(Locale.US)
                val looksLikeLocationKey = keyLower.contains("loc") ||
                    keyLower.contains("lat") ||
                    keyLower.contains("lng") ||
                    keyLower.contains("lon") ||
                    keyLower.contains("addr") ||
                    keyLower.contains("place") ||
                    keyLower.contains("geo") ||
                    keyLower.contains("map")
                when (value) {
                    is android.location.Location -> {
                        if (value.latitude in -90.0..90.0 && value.longitude in -180.0..180.0 &&
                            (value.latitude != 0.0 || value.longitude != 0.0)
                        ) {
                            val coordStr = "${value.latitude},${value.longitude}"
                            collectedTexts.add(coordStr)
                            candidateLocationStrings.add(coordStr)
                        }
                    }
                    is Number -> {
                        val d = value.toDouble()
                        when {
                            keyLower.contains("lat") && d in -90.0..90.0 && d != 0.0 -> bundleLat = d
                            (keyLower.contains("lng") || keyLower.contains("lon")) && d in -180.0..180.0 && d != 0.0 -> bundleLng = d
                        }
                    }
                    is CharSequence -> inspectCharSequence(value, looksLikeLocationKey)
                    is Uri -> recordUrlCandidate(value.toString(), looksLikeLocationKey)
                    is Array<*> -> {
                        for (elem in value) {
                            when (elem) {
                                is CharSequence -> inspectCharSequence(elem, looksLikeLocationKey)
                                is Uri -> recordUrlCandidate(elem.toString(), looksLikeLocationKey)
                                is Bundle -> visitBundle(elem, depth + 1)
                                else -> inspectPersonObject(elem, looksLikeLocationKey)
                            }
                        }
                    }
                    is Iterable<*> -> {
                        for (elem in value) {
                            when (elem) {
                                is CharSequence -> inspectCharSequence(elem, looksLikeLocationKey)
                                is Uri -> recordUrlCandidate(elem.toString(), looksLikeLocationKey)
                                is Bundle -> visitBundle(elem, depth + 1)
                                else -> inspectPersonObject(elem, looksLikeLocationKey)
                            }
                        }
                    }
                    is Bundle -> visitBundle(value, depth + 1)
                    else -> inspectPersonObject(value, looksLikeLocationKey)
                }
            }
            val latVal = bundleLat
            val lngVal = bundleLng
            if (latVal != null && lngVal != null) {
                val coordStr = "$latVal,$lngVal"
                collectedTexts.add(coordStr)
                candidateLocationStrings.add(coordStr)
            }
        }

        runCatching { visitBundle(extras, 0) }
        val locationHint = pickBestLocationDetail(candidateLocationStrings.toList(), excludeSet = emptySet())
        return locationHint to collectedTexts.toList()
    }

    private fun extractReplySenderFromBundle(bundle: Bundle): String? {
        for (key in listOf("reply_to_sender", "quoted_sender", "quoted_author", "reply_sender")) {
            val v = bundle.getCharSequence(key)?.toString()?.trim()
            if (!v.isNullOrBlank()) return v
        }
        return null
    }

    private fun extractReplyTextFromBundle(bundle: Bundle): String? {
        for (key in listOf("reply_to_text", "quoted_text", "quoted_message", "reply_text")) {
            val v = bundle.getCharSequence(key)?.toString()?.trim()
            if (!v.isNullOrBlank()) return v
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun parseRawMessagesExtra(extras: Bundle, fallbackUserName: String?): List<ParsedStyleMessage> {
        val historicParcelables = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            extras.getParcelableArray(Notification.EXTRA_HISTORIC_MESSAGES)?.filterNotNull().orEmpty()
        } else {
            emptyList()
        }
        val currentParcelables = extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.filterNotNull().orEmpty()
        if (historicParcelables.isEmpty() && currentParcelables.isEmpty()) return emptyList()

        @Suppress("DEPRECATION")
        val selfUserName = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                extras.getParcelable(Notification.EXTRA_MESSAGING_PERSON, Person::class.java)?.name?.toString()
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> {
                (extras.getParcelable(Notification.EXTRA_MESSAGING_PERSON) as? Person)?.name?.toString()
            }
            else -> null
        } ?: fallbackUserName

        val allParcelables = historicParcelables + currentParcelables
        val parsedRawSenders = allParcelables.map { item ->
            val bundle = item as? Bundle ?: return@map null
            @Suppress("DEPRECATION")
            val senderPersonName = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                    bundle.getParcelable("sender_person", Person::class.java)?.name?.toString()
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> {
                    (bundle.getParcelable("sender_person") as? Person)?.name?.toString()
                }
                else -> null
            }
            senderPersonName ?: bundle.getCharSequence("sender")?.toString()
        }
        val hasAnyNamedSender = parsedRawSenders.any { !it.isNullOrBlank() }

        fun parseBundleAt(globalIdx: Int, item: Any): ParsedStyleMessage? {
            val bundle = item as? Bundle ?: return null
            val textCharSeq = bundle.getCharSequence("text")
            val text = textCharSeq?.toString()
            val embeddedUrls = extractSpannedUrls(textCharSeq)
            val time = bundle.getLong("time", 0L)
            val dataUri = (bundle.getParcelable("uri") as? Uri)?.toString()
            val dataMime = bundle.getString("type")
            val senderFallback = parsedRawSenders[globalIdx]
            val isConfirmedNullSenderSelfReply = senderFallback == null &&
                !selfUserName.isNullOrBlank() &&
                allParcelables.size > 1 &&
                hasAnyNamedSender
            val isSelf = isConfirmedNullSenderSelfReply ||
                isSelfSenderName(senderFallback) ||
                (!selfUserName.isNullOrBlank() && !senderFallback.isNullOrBlank() &&
                    cleanTitle(senderFallback).equals(cleanTitle(selfUserName), ignoreCase = true))

            return ParsedStyleMessage(
                senderName = senderFallback,
                text = text,
                timestamp = time,
                isFromSelf = isSelf,
                dataUri = dataUri,
                dataMimeType = dataMime,
                embeddedUrls = embeddedUrls,
                replyToSender = extractReplySenderFromBundle(bundle),
                replyToText = extractReplyTextFromBundle(bundle)
            )
        }

        val currentMessages = currentParcelables.mapIndexedNotNull { i, item ->
            parseBundleAt(historicParcelables.size + i, item)
        }
        val liveKeys = HashSet<String>(currentMessages.size * 2)
        for (m in currentMessages) {
            liveKeys.add(
                "${m.senderName.orEmpty()}|${m.text.orEmpty()}|${m.timestamp}|${m.dataUri.orEmpty()}|${m.dataMimeType.orEmpty()}"
            )
        }
        val combined = mutableListOf<ParsedStyleMessage>()
        val seenHistoric = HashSet<String>()
        for ((i, item) in historicParcelables.withIndex()) {
            val parsed = parseBundleAt(i, item) ?: continue
            val key = "${parsed.senderName.orEmpty()}|${parsed.text.orEmpty()}|${parsed.timestamp}|${parsed.dataUri.orEmpty()}|${parsed.dataMimeType.orEmpty()}"
            if (key !in liveKeys && seenHistoric.add(key)) {
                combined.add(parsed)
            }
        }
        combined.addAll(currentMessages)
        return combined
    }

    private val MOJIBAKE_DOC_PREFIX_REGEX = Regex("(?<![\\p{L}])ð(?=\\s+[^\\s])")

    private fun cp1252ByteOf(ch: Char): Int {
        val code = ch.code
        if (code in 0x0080..0x00FF) return code
        return when (code) {
            0x20AC -> 0x80
            0x201A -> 0x82
            0x0192 -> 0x83
            0x201E -> 0x84
            0x2026 -> 0x85
            0x2020 -> 0x86
            0x2021 -> 0x87
            0x02C6 -> 0x88
            0x2030 -> 0x89
            0x0160 -> 0x8A
            0x2039 -> 0x8B
            0x0152 -> 0x8C
            0x017D -> 0x8E
            0x2018 -> 0x91
            0x2019 -> 0x92
            0x201C -> 0x93
            0x201D -> 0x94
            0x2022 -> 0x95
            0x2013 -> 0x96
            0x2014 -> 0x97
            0x02DC -> 0x98
            0x2122 -> 0x99
            0x0161 -> 0x9A
            0x203A -> 0x9B
            0x0153 -> 0x9C
            0x017E -> 0x9E
            0x0178 -> 0x9F
            else -> -1
        }
    }

    private fun isValidUtf8MultiByte(bytes: ByteArray): Boolean {
        if (bytes.size < 2) return false
        var i = 0
        var sawMultiByte = false
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val needed = when {
                b0 in 0xC2..0xDF -> 1
                b0 in 0xE0..0xEF -> 2
                b0 in 0xF0..0xF4 -> 3
                else -> return false
            }
            if (i + needed >= bytes.size) return false
            for (k in 1..needed) {
                val bk = bytes[i + k].toInt() and 0xFF
                if (bk !in 0x80..0xBF) return false
            }
            sawMultiByte = true
            i += needed + 1
        }
        return sawMultiByte
    }

    /**
     * Repairs UTF-8 strings that were misdecoded as ISO-8859-1 / Windows-1252 (e.g. "ðŸ“·" -> "📷",
     * "ðŸ˜˜" -> "😘", or C1-stripped "ð·" -> "📷" / "ð <filename>" -> "📄 <filename>").
     */
    fun repairMojibake(raw: String): String {
        if (raw.isEmpty()) return raw
        var s = raw
        if (s.any { cp1252ByteOf(it) >= 0 }) {
            val sb = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val b = cp1252ByteOf(s[i])
                if (b in 0xC2..0xF4) {
                    var j = i
                    val run = ArrayList<Byte>(8)
                    while (j < s.length) {
                        val bj = cp1252ByteOf(s[j])
                        if (bj < 0) break
                        run.add(bj.toByte())
                        j++
                    }
                    val byteArr = run.toByteArray()
                    if (isValidUtf8MultiByte(byteArr)) {
                        sb.append(String(byteArr, Charsets.UTF_8))
                        i = j
                        continue
                    }
                }
                sb.append(s[i])
                i++
            }
            s = sb.toString()
        }
        if (s.contains('ð')) {
            s = s
                .replace("ð·", "📷")
                .replace("ð¤", "🎤")
                .replace("ð¥", "🎥")
                .replace("ðµ", "🎵")
                .replace("ð¼", "🖼")
                .replace(MOJIBAKE_DOC_PREFIX_REGEX, "📄")
        }
        return s
    }

    /**
     * Strips invisible Unicode BiDi direction markers, normalizes non-breaking spaces,
     * repairs UTF-8/Latin-1 mojibake, and unifies Hebrew gershayim/geresh (״/׳) and smart quotes into standard ASCII quotes ("/').
     */
    fun cleanBiDi(raw: String): String {
        if (raw.isEmpty()) return raw
        var hasHighChar = false
        for (i in 0 until raw.length) {
            if (raw[i].code >= 0x80) {
                hasHighChar = true
                break
            }
        }
        if (!hasHighChar) return raw.trim()
        return repairMojibake(raw)
            .replace(BIDI_CHARS_REGEX, "")
            .replace(NBSP_REGEX, " ")
            .replace(DOUBLE_QUOTES_REGEX, "\"")
            .replace(SINGLE_QUOTES_REGEX, "'")
            .trim()
    }

    fun cleanTitle(raw: String): String {
        return cleanBiDi(raw)
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    private val LEADING_MEDIA_EMOJI_PREFIX_REGEX = Regex(
        "^(?:📄|📎|📑|📁|📋|🗂️?|🗒️?|📷|📸|🎥|📹|🎬|🎤|🎙️?|🎵|🎶|🎧|🖼(?:️)?|✨|ð·|ð¤|ð¥|ðµ|ð¼|ð(?:Ÿ\\S{0,3})?)+\\s*"
    )
    private val LEADING_PHONE_HEADER_LINE_REGEX = Regex(
        "^(?:~?\\s*\\+\\d{1,4}(?:[\\s\\-.()]*\\d){6,14}|~?\\s*(?:\\(\\d{2,4}\\)[\\s\\-.]*|0\\d{1,2}[-\\s.])\\d{3,4}[-\\s.]?\\d{3,4})[\\s\\-.()]*$"
    )
    private val TRAILING_INTL_PHONE_LINE_REGEX = Regex(
        "^~?\\s*\\+\\d{1,4}(?:[\\s\\-.()]*\\d){6,14}[\\s\\-.()]*$"
    )
    private val LEADING_INLINE_INTL_PHONE_PREFIX_REGEX = Regex(
        "^((?:(?:📄|📎|📑|📁|📋|🗂️?|🗒️?|📷|📸|🎥|📹|🎬|🎤|🎙️?|🎵|🎶|🎧|🖼(?:️)?|✨)+[ \\t]*)?)~?[ \\t]*\\+\\d{1,3}[ \\t\\-()]*(?:\\d[ \\t\\-()]*){6,13}(?:[ \\t]*[:·•\\-][ \\t]*|[ \\t]+)(?=[^\\d\\s+\\-()])"
    )
    private val STANDALONE_PHONE_GHOST_REGEX = Regex("^\\+?\\d[\\d\\s\\-()]{6,}$")
    private val POLL_PREFIX_REGEX = PollParser.POLL_HEADER_PREFIX_REGEX
    private val LOCATION_PREFIX_REGEX = Regex(
        "^(?:📍|📌|ðŸ“ |&#128205;|&#x1f4cd;|location\\s*(?::|\\R)|live\\s+location(?:\\s*(?::|\\R)|\\s+(?:until|ended|active|for)\\b)|shared\\s+location\\s*(?::|\\R)|current\\s+location\\s*(?::|\\R)|pinned\\s+location\\s*(?::|\\R)|מיקום(?:\\s+חי|\\s+משותף)?\\s*(?::|\\R)|מיקום\\s+חי\\s+עד\\s+|שיתוף\\s+המיקום\\s+החי)",
        RegexOption.IGNORE_CASE
    )
    private val LOCATION_URL_IN_TEXT_REGEX = Regex(
        "https?://(?:(?:www\\.|maps\\.)?google\\.[^/\\s]+/maps\\S*|maps\\.google\\.[^/\\s]+\\S*|maps\\.googleapis\\.com/maps/api/staticmap\\S*|maps\\.app\\.goo\\.gl/\\S+|goo\\.gl/maps/\\S+|g\\.co/kgs/\\S+|(?:www\\.|ul\\.)?waze\\.com\\S*|maps\\.apple\\.com/\\S+|(?:www\\.)?openstreetmap\\.org/\\S+|osm\\.org/\\S+)|geo:\\s*-?\\d{1,2}\\.\\d+\\s*,\\s*-?\\d{1,3}\\.\\d+(?:\\?[^\\s]*)?",
        RegexOption.IGNORE_CASE
    )
    private val LOCATION_COORDS_IN_TEXT_REGEX = Regex(
        "(-?\\d{1,2}\\.\\d{3,})(?:\\s*,\\s*|%2C(?:\\+|%20|\\s)*)(-?\\d{1,3}\\.\\d{3,})",
        RegexOption.IGNORE_CASE
    )
    private val LOCATION_GENERIC_PLACEHOLDERS = setOf(
        "location", "live location", "live location ended", "live location active",
        "location shared", "shared location", "shared a location",
        "sent location", "sent a location", "send a location", "send your current location",
        "sent live location", "shared live location", "sharing live location", "view live location",
        "current location", "pinned location", "מיקום", "מיקום חי", "מיקום זה", "נשלח מיקום",
        "שיתף מיקום", "שיתפה מיקום", "שיתף מיקום חי", "שיתפה מיקום חי",
        "שיתפת מיקום", "שלח מיקום", "שלחה מיקום", "מיקום משותף", "מיקום נוכחי", "מיקום מוצמד",
        "שיתוף המיקום החי הסתיים", "צפייה במיקום החי", "משתף מיקום חי"
    )
    private val STRAY_CAMERA_LOCATION_PREFIX_REGEX = Regex(
        "^(?:📷|📸|🖼(?:️)?)[\\uFE0E\\uFE0F\\u200E\\u200F\\s]+"
    )
    private val VISUAL_MEDIA_ICON_REGEX = Regex("(?:📷|📸|🎥|📹|🖼(?:️)?|ð·|ðŸ“·|ð¥)")
    private val EDITED_PREFIX_REGEX = Regex(
        "^(?:edited\\s*:|נערך\\s*:|(?:✏️|✏)\\s*(?:edited|נערך)?\\s*[:\\-]?\\s+)(.+)$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val EDITED_SUFFIX_REGEX = Regex(
        "^(.+?)\\s*\\((?:edited|נערך)\\)$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val REACTION_EN_QUOTED_REGEX = Regex(
        "^(?:.+?\\s+)?reacted\\s+(\\S+)\\s+to\\s+(?:your\\s+message|a\\s+message|message)?\\s*:?\\s*[\"“”'״׳](.+)[\"“”'״׳]\\s*$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val REACTION_EN_MEDIA_REGEX = Regex(
        "^(?:.+?\\s+)?reacted\\s+(\\S+)\\s+to\\s+(?:a\\s+|an\\s+|your\\s+)?(view[-\\s]*once\\s+(?:photo|video|voice\\s*message|voice\\s*note|media)|live\\s+location|contact\\s+card|voice\\s*message|voice\\s*note|photo|image|picture|gif|video|audio|document|file|sticker|location|poll|contact|event|message)s?\\b.*$",
        RegexOption.IGNORE_CASE
    )
    private val REACTION_EN_COLON_REGEX = Regex(
        "^(?:.+?\\s+)?reacted\\s+(\\S+)\\s+to\\s*:\\s*(.+)$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val REACTION_HE_QUOTED_REGEX = Regex(
        "^(?:.+?\\s+)?(?:הגיב|הגיבה|הגיב/ה|סימן|סימנה)\\s+(?:ב-?\\s*)?(\\S+)\\s+(?:להודעה(?:\\s+שלך)?|על\\s+ההודעה|על)\\s*:?\\s*[\"“”'״׳](.+)[\"“”'״׳]\\s*$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val REACTION_HE_MEDIA_REGEX = Regex(
        "^(?:.+?\\s+)?(?:הגיב|הגיבה|הגיב/ה|סימן|סימנה)\\s+(?:ב-?\\s*)?(\\S+)\\s+(?:ל|על\\s+ה|על\\s+)(תמונה\\s+לצפייה\\s+חד[-\\s]?פעמית|סרטון\\s+לצפייה\\s+חד[-\\s]?פעמית|הודעה\\s+קולית\\s+לצפייה\\s+חד[-\\s]?פעמית|מיקום\\s+חי|כרטסת\\s+איש\\s+קשר|איש\\s+קשר|הודעה\\s+הקולית|הודעה\\s+קולית|תמונה|סרטון|וידאו|גיף|ג'יף|שמע|קובץ|מסמך|מדבקה|סטיקר|מיקום|סקר|אירוע|הודעה(?:\\s+שלך)?|הודעתך)(?=$|[\\s.,!?:;״\"'()\\-]).*$",
        RegexOption.IGNORE_CASE
    )
    private val REACTION_HE_COLON_REGEX = Regex(
        "^(?:.+?\\s+)?(?:הגיב|הגיבה|הגיב/ה|סימן|סימנה)\\s+(?:ב-?\\s*)?(\\S+)\\s+(?:להודעה(?:\\s+שלך)?|על)\\s*:\\s*(.+)$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    private val INLINE_INTL_PHONE_TOKEN_REGEX = Regex(
        "(?:~?[ \\t]*)?\\+\\d{1,3}[ \\t\\-()]*(?:\\d[ \\t\\-()]*){6,13}"
    )
    private val SENDER_LEADING_SYMBOLS_REGEX = Regex("^[~@\\s]+")
    private val SENDER_WORD_SPLIT_REGEX = Regex("[\\s\\-_]+")
    private val SINGLE_CHAR_MEDIA_PREFIX_REGEX = Regex("^(?:📷|📸|🎥|📹|🎞️?|✨|🖼(?:️)?)\\s*")
    private val MEDIA_TEXT_DELIMITED_PHONE_REGEX = Regex(
        "(?:^|\\s)[•·\\-:\\s]*~?\\+\\d{1,3}[\\s\\-()]*(?:\\d[\\s\\-()]*){6,13}[•·\\-:\\s]*(?=\\s|$)"
    )
    // Strips trailing/leading/delimited phone-number leaks inside quoted-reply text
    // (e.g. "Sample message text · +972 50-000-0102" -> "Sample message text").
    private val QUOTE_TRAILING_PHONE_LEAK_REGEX = Regex(
        "\\s*[·•|\\-]\\s*~?(?:\\+\\d{1,3}[\\s\\-()]*(?:\\d[\\s\\-()]*){6,13}|05\\d[\\s\\-.()]*\\d{3}[\\s\\-.()]*\\d{4})\\s*$"
    )
    private val QUOTE_LEADING_PHONE_LEAK_REGEX = Regex(
        "^\\s*~?(?:\\+\\d{1,3}[\\s\\-()]*(?:\\d[\\s\\-()]*){6,13}|05\\d[\\s\\-.()]*\\d{3}[\\s\\-.()]*\\d{4})\\s*[·•|\\-]\\s*"
    )
    private val QUOTE_INLINE_DELIMITED_INTL_PHONE_REGEX = Regex(
        "\\s*[·•]\\s*~?\\+\\d{1,3}[\\s\\-()]*(?:\\d[\\s\\-()]*){6,13}(?=\\s*(?:[·•]|$))"
    )
    private val URL_PHONE_QUERY_PARAM_REGEX = Regex("(?:^|[?&])phone=([+%0-9]+)", RegexOption.IGNORE_CASE)
    private val PIN_EMOJI_STRIP_REGEX = Regex("(?:📍|📌|&#128205;|&#x1f4cd;)[\\uFE0E\\uFE0F]*", RegexOption.IGNORE_CASE)
    private val CONTACT_EXPLICIT_HEADER_PREFIX_REGEX = Regex(
        "^(?:contact\\s*card|sent\\s+a\\s+contact|sent\\s+\\d+\\s+contacts|כרטסת\\s+איש\\s+קשר|כרטיס\\s+איש\\s+קשר|איש\\s+קשר|אנשי\\s+קשר|נשלח\\s+איש\\s+קשר)\\b",
        RegexOption.IGNORE_CASE
    )
    private val CONTACT_LINE_LABEL_PREFIX_REGEX = Regex(
        "^(?:contact\\s*card|contact|sent\\s+a\\s+contact|כרטסת\\s+איש\\s+קשר|כרטיס\\s+איש\\s+קשר|איש\\s+קשר|נשלח\\s+איש\\s+קשר)\\s*[:·\\-–]?\\s*",
        RegexOption.IGNORE_CASE
    )
    private val MEDIA_PLACEHOLDER_LEADING_EMOJI_REGEX = Regex(
        "^(?:📄|📎|📑|📁|📋|🗂️?|🗒️?|📷|📸|🎥|📹|🎤|🎙️?|🎵|🖼(?:️)?|✨|ð·|ð(?:Ÿ\\S{0,3})?)+"
    )
    private val MEDIA_PLACEHOLDER_TRAILING_DURATION_REGEX = Regex("\\(\\s*\\d{1,2}:\\d{2}\\s*\\)$")
    private val MEDIA_PLACEHOLDER_EMOJI_RANGE_REGEX = Regex("[\\uD83C-\\uDBFF\\uDC00-\\uDFFF\\u2600-\\u27BF\\uFE0F]")
    private val MEDIA_PLACEHOLDER_MULTI_COUNT_REGEX = Regex(
        "^(?:sent\\s+|שלח(?:ה|ת)?\\s+|נשלח(?:ו|ה)?\\s+)?\\d+\\s+(?:photos?|images?|pictures?|videos?|media|תמונות|סרטונים)(?:\\s*\\(\\d+\\))?$",
        RegexOption.IGNORE_CASE
    )
    private val STRAY_PIN_MAP_PREFIX_REGEX = Regex("^(?:📍|📌|🗺️?)\\s*")
    private val GENERIC_LOCATION_PIN_STRIP_REGEX = Regex(
        "(?:📍|📌|ðŸ“ |&#128205;|&#x1f4cd;)[\\uFE0E\\uFE0F]*",
        RegexOption.IGNORE_CASE
    )
    private val LOCATION_DETAIL_LABEL_PREFIX_REGEX = Regex(
        "^(?:📍|📌|ðŸ“ |location\\s*:|live location\\s*:|מיקום(?:\\s+חי)?\\s*:)[\\uFE0E\\uFE0F\\s]*",
        RegexOption.IGNORE_CASE
    )
    private val POLL_OPTION_PAREN_VOTES_REGEX = Regex(".*\\(\\d+(?:\\s*(?:votes?|קולות))?\\)$", RegexOption.IGNORE_CASE)
    private val POLL_OPTION_INLINE_VOTES_REGEX = Regex(".*\\b\\d+\\s+(?:votes?|קולות)\\b.*", RegexOption.IGNORE_CASE)

    private fun doesInitialLetterMatchSender(initial: Char, senderName: String): Boolean {
        val cleanSender = cleanSenderName(senderName)
            .replace(SENDER_LEADING_SYMBOLS_REGEX, "")
            .trim()
        val senderWordInitials = cleanSender
            .split(SENDER_WORD_SPLIT_REGEX)
            .mapNotNull { token -> token.firstOrNull { it.isLetter() } }
        val senderHasNoLetters = senderWordInitials.isEmpty() ||
            isStandalonePhoneNumberGhost(cleanSender) ||
            cleanSender.equals("Unknown", ignoreCase = true) ||
            cleanSender == "לא ידוע"
        return senderHasNoLetters || senderWordInitials.any { initial.equals(it, ignoreCase = true) }
    }

    fun stripLeadingAvatarInitialLine(
        body: String,
        senderName: String,
        hasMediaAttachments: Boolean = false
    ): String {
        val working = cleanBiDi(body).replace("\r\n", "\n").trim()
        if (working.isBlank()) return working
        val lines = working.lines()
        val firstLine = cleanBiDi(lines.first()).trim()
        if (lines.size < 2) {
            if (!hasMediaAttachments) return working
            val singleWithoutMediaIcon = firstLine
                .replace(SINGLE_CHAR_MEDIA_PREFIX_REGEX, "")
                .trim()
            if (singleWithoutMediaIcon.length != 1 || !singleWithoutMediaIcon[0].isLetter()) {
                return working
            }
            return if (doesInitialLetterMatchSender(singleWithoutMediaIcon[0], senderName)) {
                ""
            } else {
                working
            }
        }
        if (firstLine.length != 1 || !firstLine[0].isLetter()) return working
        val remaining = lines.drop(1).joinToString("\n").trim()
        if (remaining.isBlank()) return working
        if (!doesInitialLetterMatchSender(firstLine[0], senderName)) {
            return working
        }
        return remaining
    }

    fun stripLeadingRawPhoneNumberLine(raw: String): String {
        var working = cleanBiDi(raw).replace("\r\n", "\n").trim()
        if (working.isBlank()) return working
        val lines = working.lines().toMutableList()
        if (lines.size >= 2) {
            var preservedIconPrefix = ""
            val filtered = ArrayList<String>(lines.size)
            for (line in lines) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                val iconMatch = LEADING_MEDIA_EMOJI_PREFIX_REGEX.find(trimmed)
                val withoutIcon = trimmed.replace(LEADING_MEDIA_EMOJI_PREFIX_REGEX, "").trim()
                if (LEADING_PHONE_HEADER_LINE_REGEX.matches(withoutIcon) ||
                    TRAILING_INTL_PHONE_LINE_REGEX.matches(withoutIcon)
                ) {
                    if (preservedIconPrefix.isEmpty() && iconMatch != null) {
                        preservedIconPrefix = iconMatch.value.trim()
                    }
                    continue
                }
                filtered.add(trimmed)
            }
            if (filtered.isNotEmpty()) {
                if (preservedIconPrefix.isNotEmpty() && !LEADING_MEDIA_EMOJI_PREFIX_REGEX.containsMatchIn(filtered[0])) {
                    filtered[0] = "$preservedIconPrefix ${filtered[0]}"
                }
                working = filtered.joinToString("\n")
            }
        }
        working = working.replace(LEADING_INLINE_INTL_PHONE_PREFIX_REGEX, "$1").trim()
        return working
    }

    fun stripPhoneLeaksFromMediaText(raw: String): String {
        var cleaned = stripLeadingRawPhoneNumberLine(raw)
        if (cleaned.isBlank()) return cleaned
        cleaned = cleaned
            .replace(MEDIA_TEXT_DELIMITED_PHONE_REGEX, " ")
            .replace(INLINE_INTL_PHONE_TOKEN_REGEX) { match ->
                val start = match.range.first
                val cpBefore = if (start > 0) Character.codePointBefore(cleaned, start) else ' '.code
                if (!Character.isLetterOrDigit(cpBefore)) " " else match.value
            }
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        return if (isStandalonePhoneNumberGhost(cleaned)) "" else cleaned
    }

    /**
     * Strips trailing/leading/delimited participant phone-number leaks from quoted reply text
     * (e.g. "Sample message text · +972 50-000-0102" -> "Sample message text").
     */
    fun stripPhoneLeaksFromQuoteText(rawQuoteText: String): String {
        var cleaned = stripLeadingRawPhoneNumberLine(rawQuoteText)
        if (cleaned.isBlank()) return cleaned
        cleaned = cleaned
            .replace(QUOTE_INLINE_DELIMITED_INTL_PHONE_REGEX, "")
            .replace(QUOTE_TRAILING_PHONE_LEAK_REGEX, "")
            .replace(QUOTE_LEADING_PHONE_LEAK_REGEX, "")
            .lines()
            .map { it.trim() }
            .filterNot { line ->
                line.isBlank() ||
                    LEADING_PHONE_HEADER_LINE_REGEX.matches(line) ||
                    TRAILING_INTL_PHONE_LINE_REGEX.matches(line)
            }
            .joinToString("\n")
            .trim()
        return cleaned
    }

    fun isStandalonePhoneNumberGhost(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val cleaned = cleanBiDi(raw)
            .trim()
            .replace(LEADING_MEDIA_EMOJI_PREFIX_REGEX, "")
            .trim()
            .trimStart('~', '@')
            .trim()
        if (cleaned.isBlank() || cleaned.contains('\n')) return false
        if (!STANDALONE_PHONE_GHOST_REGEX.matches(cleaned)) return false
        val digitCount = cleaned.count { it.isDigit() }
        return digitCount in 7..15
    }

    internal fun isVotedInPollNotification(raw: String?): Boolean =
        PollParser.isVotedInPollNotification(raw)

    fun extractPollQuestion(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        if (!raw.contains("poll", ignoreCase = true) &&
            !raw.contains("voted", ignoreCase = true) &&
            !raw.contains("סקר") &&
            !raw.contains("הצביע") &&
            !raw.contains("📊") &&
            !raw.contains("🗳") &&
            !raw.contains("ð")
        ) {
            return null
        }
        val cleaned = cleanBiDi(raw)
        val firstLine = cleaned.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        if (POLL_PREFIX_REGEX.containsMatchIn(firstLine)) {
            val q = firstLine.replace(POLL_PREFIX_REGEX, "")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
            return q.takeIf { it.isNotBlank() }
        }
        return PollParser.extractVotedPollQuestion(cleaned.trim())
    }

    fun isPollText(raw: String?): Boolean = extractPollQuestion(raw) != null

    fun isLocationUri(uri: String?): Boolean {
        val raw = uri?.trim()?.takeIf { it.isNotBlank() } ?: return false
        return raw.startsWith("geo:", ignoreCase = true) ||
            HtmlGenerator.isGoogleMapsUrl(raw)
    }

    private fun containsExplicitLocationSignal(raw: String): Boolean {
        if (LOCATION_URL_IN_TEXT_REGEX.containsMatchIn(raw)) return true
        val coordMatch = LOCATION_COORDS_IN_TEXT_REGEX.find(raw)
        if (coordMatch != null) {
            val lat = coordMatch.groupValues[1].toDoubleOrNull()
            val lng = coordMatch.groupValues[2].toDoubleOrNull()
            if (lat != null && lng != null && lat in -90.0..90.0 && lng in -180.0..180.0) {
                return true
            }
        }
        return false
    }

    fun stripStrayCameraPrefixFromLocation(raw: String): String {
        val cleaned = cleanBiDi(repairMojibake(raw))
        val trimmedStart = cleaned.trimStart()
        val stripped = trimmedStart.replace(STRAY_CAMERA_LOCATION_PREFIX_REGEX, "").trimStart()
        if (stripped != trimmedStart && stripped.isNotBlank()) {
            val normalizedCandidate = stripped.replace(STRAY_PIN_MAP_PREFIX_REGEX, "").trimStart()
            if (normalizedCandidate.isNotBlank() && (
                isLocationSignalTextWithoutMediaPrefix(stripped) ||
                    isLocationSignalTextWithoutMediaPrefix(normalizedCandidate) ||
                    HtmlGenerator.isGenericWhatsAppLocationCardText(normalizedCandidate)
                )
            ) {
                return normalizedCandidate
            }
        }
        return cleaned
    }

    private fun isLocationSignalTextWithoutMediaPrefix(cleaned: String): Boolean {
        if (LOCATION_PREFIX_REGEX.containsMatchIn(cleaned)) return true
        if (cleaned.lowercase(Locale.US) in LOCATION_GENERIC_PLACEHOLDERS) return true
        return containsExplicitLocationSignal(cleaned)
    }

    fun isLocationSignalText(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val cleaned = cleanBiDi(repairMojibake(raw)).trim()
        if (cleaned.isBlank()) return false
        if (isLocationSignalTextWithoutMediaPrefix(cleaned)) return true
        val withoutStrayCam = cleaned.replace(STRAY_CAMERA_LOCATION_PREFIX_REGEX, "").trimStart()
        return withoutStrayCam != cleaned &&
            withoutStrayCam.isNotBlank() &&
            isLocationSignalTextWithoutMediaPrefix(withoutStrayCam)
    }

    private fun isGenericLocationPlaceholder(line: String): Boolean {
        val norm = cleanBiDi(line)
            .replace(GENERIC_LOCATION_PIN_STRIP_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
            .trim('[', ']', '(', ')', '•', '·', '-', ':')
            .trim()
            .lowercase(Locale.US)
        return norm.isBlank() || norm in LOCATION_GENERIC_PLACEHOLDERS
    }

    private fun pickBestLocationDetail(
        candidates: List<String>,
        excludeSet: Set<String>
    ): String? {
        val cleanEntries = candidates.mapNotNull { raw ->
            HtmlGenerator.stripTrailingLocationAttributionDomain(cleanBiDi(raw))
                .takeIf { it.isNotBlank() }
        }
        for (cleaned in cleanEntries) {
            LOCATION_URL_IN_TEXT_REGEX.find(cleaned)?.value?.let { return it }
            for (coord in LOCATION_COORDS_IN_TEXT_REGEX.findAll(cleaned)) {
                val lat = coord.groupValues[1].toDoubleOrNull()
                val lng = coord.groupValues[2].toDoubleOrNull()
                if (lat != null && lng != null && lat in -90.0..90.0 && lng in -180.0..180.0) {
                    return "${coord.groupValues[1]}, ${coord.groupValues[2]}"
                }
            }
        }
        for (cleaned in cleanEntries) {
            for (line in cleaned.lines()) {
                val trimmed = line.trim()
                if (trimmed.length !in 2..140) continue
                if (trimmed.lowercase(Locale.US) in excludeSet) continue
                if (isGenericLocationPlaceholder(trimmed)) continue
                if (HtmlGenerator.isNonAddressLocationUiNoise(trimmed)) continue
                if (isGenericAppOrSummaryTitle(trimmed) || isPollText(trimmed) || isStandalonePhoneNumberGhost(trimmed)) continue
                val stripped = HtmlGenerator.stripTrailingLocationAttributionDomain(
                    trimmed.replace(LOCATION_DETAIL_LABEL_PREFIX_REGEX, "")
                ).trim()
                if (stripped.length >= 2 &&
                    !isGenericLocationPlaceholder(stripped) &&
                    !HtmlGenerator.isNonAddressLocationUiNoise(stripped) &&
                    stripped.lowercase(Locale.US) !in excludeSet
                ) {
                    return stripped
                }
            }
        }
        return null
    }

    private fun enrichPollTextFromPayload(cleanedBody: String, payload: NotificationPayload?): String {
        if (payload == null) return cleanedBody
        val question = extractPollQuestion(cleanedBody) ?: return cleanedBody
        var best = cleanedBody
        val cleanBig = payload.bigText?.let(::cleanMessageText)?.takeIf { it.isNotBlank() }
        if (cleanBig != null &&
            extractPollQuestion(cleanBig)?.equals(question, ignoreCase = true) == true &&
            cleanBig.length > best.length
        ) {
            best = cleanBig
        }
        val extraLines = buildList {
            if (payload.styleMessages.size <= 1) {
                payload.textLines.forEach { line ->
                    addAll(cleanMessageText(line).lines())
                }
            }
            payload.rawExtrasTexts.forEach { entry ->
                val cleanEntry = cleanMessageText(entry)
                if (cleanEntry.contains(question, ignoreCase = true)) {
                    addAll(cleanEntry.lines())
                }
            }
        }.map { it.trim() }.filter { it.isNotBlank() }

        val existingLower = best.lines().drop(1).map { it.trim().lowercase(Locale.US) }.toMutableSet()
        val appended = mutableListOf<String>()
        for (line in extraLines) {
            val lLower = line.lowercase(Locale.US)
            if (lLower in existingLower) continue
            if (SUMMARY_BODY_REGEX.matches(line)) continue
            if (PollParser.isUiHintLine(line)) continue
            if (extractPollQuestion(line)?.equals(question, ignoreCase = true) == true) continue
            val isExplicitPollOptionLine = line.startsWith("•") ||
                line.startsWith("-") ||
                line.startsWith("✓") ||
                line.startsWith("✔") ||
                line.startsWith("[") ||
                POLL_OPTION_PAREN_VOTES_REGEX.matches(line) ||
                POLL_OPTION_INLINE_VOTES_REGEX.matches(line)
            if (isExplicitPollOptionLine) {
                existingLower.add(lLower)
                appended.add(line)
            }
        }
        return if (appended.isNotEmpty()) {
            best + "\n" + appended.joinToString("\n")
        } else {
            best
        }
    }

    private fun enrichLocationTextFromPayload(
        cleanedBody: String,
        mediaUri: String?,
        matchedGroup: String,
        rawSender: String,
        payload: NotificationPayload?,
        embeddedUrls: List<String> = emptyList()
    ): Pair<String, String?> {
        val nextMediaUri = if (isLocationUri(mediaUri)) null else mediaUri
        val hasEmbeddedLocationUrl = embeddedUrls.any(::isLocationUri)
        val isLocation = isLocationSignalText(cleanedBody) || isLocationUri(mediaUri) || hasEmbeddedLocationUrl
        if (!isLocation) return cleanedBody to nextMediaUri
        val cleanedWithoutDomain = HtmlGenerator.stripTrailingLocationAttributionDomain(cleanedBody)
            .ifBlank { cleanedBody }
        // Only return early if the text already contains exact GPS coordinates or a direct Maps/Waze URL.
        // If it only has a human-readable place name, continue checking notification extras/mediaUri for coordinates/URL!
        val alreadyHasReliableCoordsOrUrl =
            HtmlGenerator.extractCoordinatesPair(cleanedWithoutDomain) != null ||
                HtmlGenerator.extractDirectMapsUrl(cleanedWithoutDomain) != null
        if (alreadyHasReliableCoordsOrUrl) {
            return cleanedWithoutDomain to nextMediaUri
        }
        val alreadyHasPlaceQuery = HtmlGenerator.extractLocationQueries(cleanedWithoutDomain).isNotEmpty()
        val excludeSet = hashSetOf(
            cleanBiDi(matchedGroup).lowercase(Locale.US),
            cleanBiDi(rawSender).lowercase(Locale.US),
            "you",
            "whatsapp"
        )
        val pool = buildList {
            mediaUri?.takeIf(::isLocationUri)?.let { add(it) }
            embeddedUrls.filter(::isLocationUri).forEach { add(it) }
            payload?.extraLocationHint?.takeIf { it.isNotBlank() }?.let { add(it) }
            payload?.bigText?.takeIf { it.isNotBlank() }?.let { add(it) }
            payload?.subText?.takeIf { it.isNotBlank() }?.let { add(it) }
            if (payload != null && payload.styleMessages.size <= 1) {
                addAll(payload.textLines)
            }
            payload?.rawExtrasTexts?.forEach { entry ->
                val cleanEntry = cleanBiDi(entry).replace(MULTI_SPACE_REGEX, " ").trim()
                if (cleanEntry.length in 3..140 &&
                    !SUMMARY_BODY_REGEX.matches(cleanEntry) &&
                    !HtmlGenerator.isLeakedUiOrSystemText(cleanEntry) &&
                    !HtmlGenerator.isNonAddressLocationUiNoise(cleanEntry) &&
                    (containsExplicitLocationSignal(cleanEntry) || !isGenericLocationPlaceholder(cleanEntry))
                ) {
                    add(cleanEntry)
                }
            }
        }
        val detail = pickBestLocationDetail(pool, excludeSet) ?: return cleanedWithoutDomain to nextMediaUri
        // If we already had a readable place name, only append detail when it supplies exact coordinates or a direct Maps URL
        if (alreadyHasPlaceQuery &&
            HtmlGenerator.extractCoordinatesPair(detail) == null &&
            HtmlGenerator.extractDirectMapsUrl(detail) == null
        ) {
            return cleanedWithoutDomain to nextMediaUri
        }
        val isLiveOriginal = HtmlGenerator.isLiveLocationText(cleanedWithoutDomain)
        val liveStatusOriginal = if (isLiveOriginal) HtmlGenerator.extractLiveLocationStatus(cleanedWithoutDomain) else null
        val updatedBody = when {
            cleanedWithoutDomain.isBlank() || isGenericLocationPlaceholder(cleanedWithoutDomain) -> {
                if (isLiveOriginal) {
                    val header = liveStatusOriginal ?: "Live Location"
                    if (detail.contains(header, ignoreCase = true)) detail else "$header\n$detail"
                } else if (detail.startsWith("Location:", ignoreCase = true) || detail.startsWith("📍")) {
                    detail.removePrefix("📍").trim().let {
                        if (it.startsWith("Location:", ignoreCase = true)) it else "Location: $it"
                    }
                } else {
                    "Location: $detail"
                }
            }
            !cleanedWithoutDomain.contains(detail, ignoreCase = true) ->
                "$cleanedWithoutDomain\n$detail"
            else -> cleanedWithoutDomain
        }
        return updatedBody to nextMediaUri
    }

    fun extractPhonesFromUrls(urls: List<String>): List<String> {
        if (urls.isEmpty()) return emptyList()
        val found = linkedSetOf<String>()
        for (rawUrl in urls) {
            val u = rawUrl.trim()
            when {
                u.startsWith("tel:", ignoreCase = true) -> {
                    val phone = u.substringAfter(':').substringBefore('?').trim()
                    if (phone.count { it.isDigit() } in 7..15) found.add(phone)
                }
                u.contains("wa.me/", ignoreCase = true) -> {
                    val digits = u.substringAfter("wa.me/").substringBefore('?').substringBefore('/').filter { it.isDigit() }
                    if (digits.length in 7..15) found.add("+$digits")
                }
                u.contains("api.whatsapp.com/", ignoreCase = true) || u.startsWith("whatsapp://send", ignoreCase = true) -> {
                    val m = URL_PHONE_QUERY_PARAM_REGEX.find(u)
                    val digits = m?.groupValues?.getOrNull(1)?.filter { it.isDigit() }.orEmpty()
                    if (digits.length in 7..15) found.add("+$digits")
                }
            }
        }
        return found.toList()
    }

    fun mergeContactPhonesIfMissing(formattedCardText: String, phoneCandidates: List<String>): String {
        if (phoneCandidates.isEmpty() || HtmlGenerator.extractContactPhones(formattedCardText).isNotEmpty()) {
            return formattedCardText
        }
        val cleanPhones = phoneCandidates.map { it.trim() }.filter { it.count { c -> c.isDigit() } in 7..15 }.distinct()
        if (cleanPhones.isEmpty()) return formattedCardText
        return formattedCardText + "\n" + cleanPhones.joinToString("\n")
    }

    fun cleanMessageText(raw: String, preservePhoneNumbers: Boolean = false): String {
        if (preservePhoneNumbers || isContactCardText(raw)) {
            return cleanBiDi(raw).replace("\r\n", "\n").trim()
        }
        return stripLeadingRawPhoneNumberLine(raw)
    }

    fun hasMeaningfulContent(
        messageText: String?,
        attachments: List<MediaAttachment> = emptyList(),
        hasMediaPayload: Boolean = false,
        isDeleted: Boolean = false
    ): Boolean {
        if (isDeleted) return true
        if (attachments.isNotEmpty() || hasMediaPayload) return true
        val cleaned = cleanBiDi(repairMojibake(messageText.orEmpty()))
            .replace(VARIATION_SELECTOR_REGEX, "")
            .trim()
        if (cleaned.isBlank()) return false
        if (HtmlGenerator.isLeakedUiOrSystemText(cleaned)) return false
        if (HtmlGenerator.isForwardActionUiLabel(cleaned)) return false
        if (isReplyTeaserNoise(cleaned)) return false
        if (PollParser.parse(cleaned) != null) return true
        if (cleaned.startsWith("📊") && extractPollQuestion(cleaned).isNullOrBlank()) return false
        if (isLocationSignalText(cleaned)) {
            if (HtmlGenerator.extractLocationQueries(cleaned).isNotEmpty()) return true
            val strippedPin = cleaned
                .replace(PIN_EMOJI_STRIP_REGEX, "")
                .trim()
            if (HtmlGenerator.isMapUiChromeLabel(strippedPin)) return false
            return true
        }
        return true
    }

    fun isPartialMediaPreview(rawText: String?): Boolean {
        if (rawText.isNullOrBlank()) return false
        val cleaned = cleanBiDi(rawText).replace(MULTI_SPACE_REGEX, " ").trim()
        if (!VISUAL_MEDIA_ICON_REGEX.containsMatchIn(cleaned)) return false
        val remainder = cleaned
            .replace(VISUAL_MEDIA_ICON_REGEX, " ")
            .replace(VARIATION_SELECTOR_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
            .trim('[', ']', '(', ')', '•', '·', '-', ':', '…', '.')
            .trim()
        // Truncated single-character media ghost previews like "ש 📷" or "📷 ש"
        return remainder.length == 1
    }

    private val GENERIC_MEDIA_PLACEHOLDER_LOWER_SET = setOf(
        "photo", "photos", "image", "images", "picture", "pictures", "gif",
        "video", "videos", "voicemail", "voice message", "voice note", "video message",
        "audio", "sticker", "document", "file", "pdf",
        "sent a photo", "sent an image", "sent a picture", "sent a gif",
        "sent a video", "sent a voice message", "sent a voice note", "sent a video message",
        "sent audio", "sent an audio", "sent a sticker", "sent a document", "sent a file",
        "photo omitted", "image omitted", "video omitted",
        "audio omitted", "sticker omitted", "document omitted", "gif omitted",
        "תמונה", "תמונות", "נשלחה תמונה", "שלח תמונה", "שלחה תמונה",
        "סרטון", "סרטונים", "נשלח סרטון", "שלח סרטון", "שלחה סרטון",
        "גיף", "ג'יף", "נשלח גיף", "נשלח ג'יף",
        "הודעה קולית", "נשלחה הודעה קולית", "שלח הודעה קולית", "שלחה הודעה קולית",
        "שמע", "נשלח שמע",
        "קובץ", "נשלח קובץ", "מסמך", "נשלח מסמך",
        "מדבקה", "סטיקר", "נשלחה מדבקה", "נשלח סטיקר"
    )

    private val VIEW_ONCE_PLACEHOLDER_REGEX = Regex(
        "^(?:📷|📸|🎥|📹|🎤|🎙️?|👁️?|🔒)?\\s*(?:" +
            "view[-\\s]*once(?:\\s+(?:photo|image|picture|video|voice\\s*(?:message|note)|audio|media))?(?:\\s*[·\\-:(]?\\s*opened\\)?)?" +
            "|(?:photo|image|video|voice\\s*(?:message|note)|opened)\\s*[·\\-:]\\s*view[-\\s]*once" +
            "|(?:תמונה|סרטון|וידאו|הודעה\\s+קולית|מדיה)?\\s*לצפייה\\s*חד[-\\s]?פעמית(?:\\s*[·\\-:(]?\\s*נפתח\\)?)?" +
            "|נפתח\\s*[·\\-:]\\s*(?:תמונה|סרטון|הודעה\\s+קולית)?\\s*לצפייה\\s*חד[-\\s]?פעמית" +
            ")$",
        RegexOption.IGNORE_CASE
    )
    private val CONTACT_CARD_SIGNAL_REGEX = Regex(
        "^(?:(?:👤|📇)\\s*(?:contact\\b.*|.+)|(?:contact\\s*card|כרטסת\\s+איש\\s+קשר|כרטיס\\s+איש\\s+קשר|איש\\s+קשר|אנשי\\s+קשר)(?:\\s*[:·\\-–]\\s*[^@\\r\\n]{1,60})?|(?:sent\\s+a\\s+contact|sent\\s+\\d+\\s+contacts|נשלח\\s+איש\\s+קשר|נשלחו\\s+\\d+\\s+אנשי\\s+קשר)|\\d+\\s+(?:contacts|אנשי\\s+קשר)|[^@\\r\\n]{1,60}\\s+(?:and\\s+\\d+\\s+other\\s+contacts?|ו-?\\d+\\s+אנשי\\s+קשר\\s+נוספים))$",
        RegexOption.IGNORE_CASE
    )
    private val CONTACT_ACTION_CHROME_REGEX = Regex(
        "^(?:view\\s+contact|view\\s+all|save\\s+contact|save|add\\s+to\\s+contacts?|add\\s+to\\s+group|add\\s+contact|add|invite\\s+to\\s+whatsapp|message|הצג\\s+איש\\s+קשר|הצג\\s+הכל|הצג\\s+הכול|שמור\\s+איש\\s+קשר|שמור|הוסף\\s+לאנשי\\s+קשר|הוספה\\s+לאנשי\\s+קשר|הוסף\\s+לקבוצה|הוסף|הוספה|הזמנה\\s+ל-?whatsapp|שליחת\\s+הודעה|הודעה)$",
        RegexOption.IGNORE_CASE
    )

    fun isContactActionChromeLine(rawLine: String?): Boolean {
        if (rawLine.isNullOrBlank()) return false
        return CONTACT_ACTION_CHROME_REGEX.matches(cleanBiDi(repairMojibake(rawLine)).trim())
    }

    /**
     * Detects bogus quoted replies created from a WhatsApp contact card's bottom action buttons
     * (e.g. replyToSender="Message", replyToText="Add" / "Add to group" / "Save contact").
     */
    fun isBogusContactActionQuote(replySender: String?, replyText: String?): Boolean {
        val cleanText = replyText?.let { cleanBiDi(repairMojibake(it)).trim() }.orEmpty()
        if (cleanText.isBlank()) return false
        val cleanSender = replySender?.let { cleanBiDi(repairMojibake(it)).trim() }.orEmpty()
        return isContactActionChromeLine(cleanText) &&
            (cleanSender.isBlank() || isContactActionChromeLine(cleanSender))
    }

    fun isViewOnceText(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        if (!raw.contains("view", ignoreCase = true) && !raw.contains("חד") && !raw.contains('ð')) {
            return false
        }
        val cleaned = cleanBiDi(repairMojibake(raw)).trim()
        return VIEW_ONCE_PLACEHOLDER_REGEX.matches(cleaned)
    }

    fun isContactCardText(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        if (!raw.contains("contact", ignoreCase = true) &&
            !raw.contains("קשר") &&
            !raw.contains("👤") &&
            !raw.contains("📇") &&
            !raw.contains('ð')
        ) {
            return false
        }
        val cleaned = cleanBiDi(repairMojibake(raw)).trim()
        if (isPollText(cleaned) ||
            isLocationSignalText(cleaned) ||
            CallParser.parse(cleaned) != null ||
            com.veltz_org.wadrivesync.data.model.EventParser.isEventText(cleaned)
        ) {
            return false
        }
        if (cleaned.startsWith("👤 Contact", ignoreCase = true) ||
            cleaned.startsWith("Contact ·", ignoreCase = true) ||
            cleaned.equals("Contact", ignoreCase = true) ||
            cleaned.startsWith("👤") ||
            cleaned.startsWith("📇")
        ) return true
        return CONTACT_CARD_SIGNAL_REGEX.matches(cleaned.lines().firstOrNull()?.trim().orEmpty())
    }

    fun formatContactCardText(raw: String?, forceAsContact: Boolean = false): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = cleanBiDi(repairMojibake(raw)).trim()
        if (isPollText(cleaned) ||
            isLocationSignalText(cleaned) ||
            CallParser.parse(cleaned) != null ||
            com.veltz_org.wadrivesync.data.model.EventParser.isEventText(cleaned)
        ) {
            return null
        }
        val lines = cleaned.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() && !CONTACT_ACTION_CHROME_REGEX.matches(it) }
        val firstLine = lines.firstOrNull().orEmpty()
        val hasExplicitCardHeader = cleaned.startsWith("👤") ||
            cleaned.startsWith("📇") ||
            cleaned.startsWith("Contact ·", ignoreCase = true) ||
            cleaned.equals("Contact", ignoreCase = true) ||
            CONTACT_CARD_SIGNAL_REGEX.matches(firstLine) ||
            CONTACT_EXPLICIT_HEADER_PREFIX_REGEX.containsMatchIn(firstLine)
        if (!forceAsContact && !hasExplicitCardHeader && !firstLine.endsWith(".vcf", ignoreCase = true)) {
            return null
        }
        val strippedParts = lines.map { line ->
            line.removePrefix("👤").removePrefix("📇").trim()
                .replace(CONTACT_LINE_LABEL_PREFIX_REGEX, "")
                .removeSuffix(".vcf")
                .removeSuffix(".VCF")
                .trim()
        }.filter { it.isNotBlank() && !CONTACT_ACTION_CHROME_REGEX.matches(it) }
            .distinct()
        val summary = strippedParts.joinToString(" · ")
        return if (summary.isNotBlank()) "Contact · $summary" else "Contact"
    }

    fun normalizeViewOnceLabel(raw: String?, assumeViewOnceBubble: Boolean = false): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = cleanBiDi(repairMojibake(raw)).trim()
        if (!assumeViewOnceBubble && !isViewOnceText(cleaned)) return null
        val lower = cleaned.lowercase(Locale.ROOT)
        val isOpened = lower.contains("opened") || lower.contains("נפתח")
        val base = when {
            lower.contains("video") || lower.contains("סרטון") || lower.contains("וידאו") -> "View once video"
            lower.contains("voice") || lower.contains("audio") || lower.contains("קולית") -> "View once voice message"
            lower.contains("photo") || lower.contains("image") || lower.contains("תמונה") -> "View once photo"
            else -> "View once media"
        }
        return if (isOpened && !base.contains("Opened")) "$base (Opened)" else base
    }

    private val GENERIC_MEDIA_PLACEHOLDER_ICON_ONLY_REGEX = Regex(
        "^(?:📷|📸|🎥|📹|🎤|🎙️?|🎵|📄|📎|📑|📁|🖼(?:️)?|✨)+$"
    )

    fun isGenericMediaPlaceholderOnly(rawText: String?): Boolean {
        if (rawText.isNullOrBlank()) return false
        val cleaned = cleanBiDi(repairMojibake(rawText))
            .replace(VARIATION_SELECTOR_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        if (cleaned.isBlank()) return false
        if (isDeletedMessagePlaceholder(cleaned)) return false
        if (isPollText(cleaned) || isLocationSignalText(cleaned)) return false
        if (CallParser.parse(cleaned) != null) return false
        if (com.veltz_org.wadrivesync.data.model.EventParser.isEventText(cleaned)) return false
        if (isViewOnceText(cleaned) || isContactCardText(cleaned)) return false
        if (MediaSyncHelper.extractDocumentFilenameHint(cleaned) != null) return false
        if (GENERIC_MEDIA_PLACEHOLDER_ICON_ONLY_REGEX.matches(cleaned)) return true

        val stripped = cleaned
            .replace(MEDIA_PLACEHOLDER_LEADING_EMOJI_REGEX, " ")
            .replace(MEDIA_PLACEHOLDER_TRAILING_DURATION_REGEX, " ")
            .replace(MEDIA_PLACEHOLDER_EMOJI_RANGE_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
            .trim('[', ']', '(', ')', '•', '·', '-', ':')
            .trim()
            .lowercase(Locale.ROOT)
        if (stripped.isBlank()) return false
        if (stripped in GENERIC_MEDIA_PLACEHOLDER_LOWER_SET) return true
        return MEDIA_PLACEHOLDER_MULTI_COUNT_REGEX.matches(stripped)
    }

    fun extractEditedNotificationText(rawText: String): Pair<Boolean, String> {
        val cleaned = cleanMessageText(rawText)
        EDITED_PREFIX_REGEX.find(cleaned)?.let { match ->
            val body = cleanMessageText(match.groupValues[1])
            if (body.isNotBlank()) return true to body
        }
        EDITED_SUFFIX_REGEX.find(cleaned)?.let { match ->
            val body = cleanMessageText(match.groupValues[1])
            if (body.isNotBlank()) return true to body
        }
        return false to cleaned
    }

    fun parseReactionNotification(rawText: String?): ParsedReactionNotification? {
        if (rawText.isNullOrBlank()) return null
        val cleaned = cleanMessageText(rawText)
        fun validateEmoji(rawEmoji: String): String? {
            val t = rawEmoji.trim().trim('"', '\'', '“', '”', ':', ',', '-')
            if (!ReactionFormatter.isPureReactionString(t)) return null
            return ReactionFormatter.normalize(t)
        }

        REACTION_EN_QUOTED_REGEX.find(cleaned)?.let { m ->
            val emoji = validateEmoji(m.groupValues[1]) ?: return@let
            val target = m.groupValues[2].trim().takeIf { it.isNotBlank() } ?: return@let
            return ParsedReactionNotification(emoji = emoji, targetText = target, targetCategory = null)
        }
        REACTION_HE_QUOTED_REGEX.find(cleaned)?.let { m ->
            val emoji = validateEmoji(m.groupValues[1]) ?: return@let
            val target = m.groupValues[2].trim().takeIf { it.isNotBlank() } ?: return@let
            return ParsedReactionNotification(emoji = emoji, targetText = target, targetCategory = null)
        }
        REACTION_EN_MEDIA_REGEX.find(cleaned)?.let { m ->
            val emoji = validateEmoji(m.groupValues[1]) ?: return@let
            val mediaWord = m.groupValues[2].lowercase(Locale.ROOT)
            val kind = when {
                mediaWord.contains("location") -> ReactionTargetKind.LOCATION
                mediaWord == "poll" -> ReactionTargetKind.POLL
                mediaWord.contains("contact") -> ReactionTargetKind.CONTACT
                mediaWord == "event" -> ReactionTargetKind.EVENT
                mediaWord == "message" -> ReactionTargetKind.ANY_MESSAGE
                else -> null
            }
            val cat = when {
                kind != null -> null
                mediaWord.contains("photo") || mediaWord in setOf("image", "picture") -> MediaCategory.IMAGES
                mediaWord.contains("video") || mediaWord == "gif" -> MediaCategory.VIDEOS
                mediaWord.contains("voice") -> MediaCategory.VOICEMAILS
                mediaWord == "audio" -> MediaCategory.AUDIO
                mediaWord == "sticker" -> MediaCategory.STICKERS
                else -> MediaCategory.DOCUMENTS
            }
            return ParsedReactionNotification(emoji = emoji, targetText = null, targetCategory = cat, targetKind = kind)
        }
        REACTION_HE_MEDIA_REGEX.find(cleaned)?.let { m ->
            val emoji = validateEmoji(m.groupValues[1]) ?: return@let
            val mediaWord = m.groupValues[2]
            val kind = when {
                mediaWord.contains("מיקום") -> ReactionTargetKind.LOCATION
                mediaWord == "סקר" -> ReactionTargetKind.POLL
                mediaWord.contains("איש קשר") -> ReactionTargetKind.CONTACT
                mediaWord == "אירוע" -> ReactionTargetKind.EVENT
                mediaWord == "הודעתך" || (mediaWord.startsWith("הודעה") && !mediaWord.contains("קולית")) -> ReactionTargetKind.ANY_MESSAGE
                else -> null
            }
            val cat = when {
                kind != null -> null
                mediaWord.contains("תמונה") -> MediaCategory.IMAGES
                mediaWord.contains("סרטון") || mediaWord == "וידאו" || mediaWord == "גיף" || mediaWord == "ג'יף" -> MediaCategory.VIDEOS
                mediaWord.contains("קולית") -> MediaCategory.VOICEMAILS
                mediaWord == "שמע" -> MediaCategory.AUDIO
                mediaWord == "מדבקה" || mediaWord == "סטיקר" -> MediaCategory.STICKERS
                else -> MediaCategory.DOCUMENTS
            }
            return ParsedReactionNotification(emoji = emoji, targetText = null, targetCategory = cat, targetKind = kind)
        }
        REACTION_EN_COLON_REGEX.find(cleaned)?.let { m ->
            val emoji = validateEmoji(m.groupValues[1]) ?: return@let
            val target = m.groupValues[2].trim().removeSurrounding("\"").trim().takeIf { it.isNotBlank() } ?: return@let
            return ParsedReactionNotification(emoji = emoji, targetText = target, targetCategory = null)
        }
        REACTION_HE_COLON_REGEX.find(cleaned)?.let { m ->
            val emoji = validateEmoji(m.groupValues[1]) ?: return@let
            val target = m.groupValues[2].trim().removeSurrounding("\"").trim().takeIf { it.isNotBlank() } ?: return@let
            return ParsedReactionNotification(emoji = emoji, targetText = target, targetCategory = null)
        }
        return null
    }

    fun stripMessageCountSuffix(title: String): String {
        return title.replace(COUNT_SUFFIX_REGEX, "").trim()
    }

    private const val MIN_ELLIPSIZED_PREFIX_LEN = 12

    internal fun stripTrailingEllipsisIfPresent(cleaned: String): String? {
        val trimmed = cleaned.trimEnd()
        return when {
            trimmed.endsWith("...") -> trimmed.dropLast(3).trimEnd()
            trimmed.endsWith("…") -> trimmed.dropLast(1).trimEnd()
            else -> null
        }?.takeIf { it.isNotBlank() }
    }

    fun normalizeGroupKey(raw: String): String {
        val base = stripMessageCountSuffix(cleanTitle(raw))
            .replace(VARIATION_SELECTOR_REGEX, "")
            .replace(QUOTE_STRIP_REGEX, "")
            .lowercase(Locale.ROOT)
        return base
            .replace(PUNCT_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    fun matchTrackedGroup(candidateTitle: String?, trackedGroups: List<String>): String? {
        if (candidateTitle.isNullOrBlank() || trackedGroups.isEmpty()) return null
        if (candidateTitle.trim().lines().count { it.isNotBlank() } > 1) return null
        val cleaned = cleanTitle(candidateTitle)
        if (cleaned.isBlank()) return null

        trackedGroups.firstOrNull { cleanTitle(it).equals(cleaned, ignoreCase = true) }
            ?.let { return it }

        val withoutCount = stripMessageCountSuffix(cleaned)
        if (withoutCount != cleaned && withoutCount.isNotBlank()) {
            trackedGroups.firstOrNull { cleanTitle(it).equals(withoutCount, ignoreCase = true) }
                ?.let { return it }
        }

        // Strictly exact normalized equality only (never loose substring/separator splitting across groups).
        // Reject if multiple distinct tracked groups normalize to the same key (ambiguous attribution).
        val candidateNormalized = normalizeGroupKey(cleaned)
        if (candidateNormalized.isNotBlank()) {
            val normMatches = trackedGroups.filter { normalizeGroupKey(it) == candidateNormalized }
            if (normMatches.size == 1) {
                return normMatches.first()
            }
        }

        // Strict ellipsized-prefix match for narrow WhatsApp toolbar headers (e.g. "9th grade English with rev…"):
        // requires explicit trailing "..." or "…", >= 12 normalized chars, and a SINGLE unique tracked group match.
        val ellipsisBase = stripTrailingEllipsisIfPresent(withoutCount)
        if (ellipsisBase != null) {
            val prefixNorm = normalizeGroupKey(ellipsisBase)
            if (prefixNorm.length >= MIN_ELLIPSIZED_PREFIX_LEN) {
                val prefixMatches = trackedGroups.filter { grp ->
                    val grpNorm = normalizeGroupKey(grp)
                    grpNorm.length > prefixNorm.length && grpNorm.startsWith(prefixNorm)
                }
                if (prefixMatches.size == 1) {
                    return prefixMatches.first()
                }
            }
        }
        return null
    }

    private fun isMultiChatBundledSummary(payload: NotificationPayload): Boolean {
        val isFlaggedSummary = payload.isGroupSummary || (payload.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        if (!isFlaggedSummary) return false
        val explicitConv = payload.styleConversationTitle?.takeIf { !isGenericAppOrSummaryTitle(it) }
            ?: payload.conversationTitle?.takeIf { !isGenericAppOrSummaryTitle(it) }
        if (explicitConv != null) return false
        val specificTitle = payload.title?.let(::cleanTitle)?.takeIf {
            it.isNotBlank() && !isGenericAppOrSummaryTitle(it)
        }
        return specificTitle == null
    }

    fun isSummaryOrNoise(payload: NotificationPayload): Boolean {
        if (payload.packageName !in SUPPORTED_PACKAGES) return true
        if (payload.isOngoing) return true
        if (payload.category != null && payload.category.lowercase(Locale.ROOT) in IGNORED_CATEGORIES) return true
        // Strictly ignore ALL group summary notifications (FLAG_GROUP_SUMMARY / isGroupSummary)
        if (payload.isGroupSummary || (payload.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return true

        val candidateTopTitle = listOfNotNull(
            payload.styleConversationTitle,
            payload.conversationTitle,
            payload.title
        ).firstOrNull { it.isNotBlank() }
        if (candidateTopTitle != null && (
            isSystemNotificationTitle(candidateTopTitle) ||
                isMediaOrCountSummary(candidateTopTitle) ||
                CallParser.parse(candidateTopTitle) != null
            )
        ) {
            return true
        }
        if (payload.title != null && (
            isSystemNotificationTitle(payload.title) ||
                isMediaOrCountSummary(payload.title) ||
                CallParser.parse(payload.title) != null
            )
        ) {
            return true
        }
        val bodySample = listOfNotNull(payload.text, payload.bigText).firstOrNull { it.isNotBlank() }
        if (bodySample != null &&
            (isSystemNotificationTitle(bodySample) || SUMMARY_BODY_REGEX.matches(cleanBiDi(bodySample))) &&
            payload.styleMessages.isEmpty() &&
            payload.textLines.isEmpty()
        ) {
            return true
        }
        return false
    }

    private val MEDIA_OR_COUNT_SUMMARY_REGEX = Regex(
        "^(?:" +
            "\\d+\\s+(?:new\\s+|unread\\s+)?(?:messages?|photos?|images?|pictures?|videos?|gifs?|stickers?|voice\\s+(?:messages?|notes?)|audio(?:\\s+files?)?|documents?|files?|contacts?|locations?|missed\\s+(?:voice\\s+|video\\s+|group\\s+)?calls?|calls?)(?:\\s*(?:[•·|\\-–—]|from\\s+\\d+\\s+chats?|in\\s+\\d+\\s+chats?).*)?|" +
            "\\d+\\s+(?:הודעות(?:\\s+חדשות)?|תמונות|סרטונים|הודעות\\s+קוליות|מסמכים|קבצים|אנשי\\s+קשר|שיחות(?:\\s+שלא\\s+נענו)?)(?:\\s*(?:[•·|\\-–—]|מ-?\\d+\\s+צ'אטים).*)?|" +
            "(?:photo|photos|image|images|video|videos|gif|sticker|document|audio|voice\\s+message|media|תמונה|תמונות|סרטון|סרטונים|קובץ|מסמך|מדיה)\\s*[•·|\\-–—]\\s*(?:today|yesterday|היום|אתמול|\\d{1,2}:\\d{2}|\\d{1,2}[./-]\\d{1,2}.*)|" +
            ".+\\s+[•·]\\s+(?:today|yesterday|היום|אתמול)$" +
            ")$",
        RegexOption.IGNORE_CASE
    )

    fun isMediaOrCountSummary(raw: String?): Boolean {
        val cleaned = raw?.lines()?.firstOrNull { it.isNotBlank() }
            ?.let(::cleanTitle)
            ?.takeIf { it.isNotBlank() }
            ?: return false
        return MEDIA_OR_COUNT_SUMMARY_REGEX.matches(cleaned) || SUMMARY_BODY_REGEX.matches(cleaned)
    }

    private val SYSTEM_NOTIFICATION_TITLE_REGEX = Regex(
        "^(?:" +
            "backup\\s+in\\s+progress.*|" +
            "backing\\s+up(?:\\s+messages|\\s+media|\\s+chats)?.*|" +
            "finishing\\s+backup.*|" +
            "preparing\\s+backup.*|" +
            "backup\\s+(?:paused|failed|complete|completed).*|" +
            "paused\\s+backup.*|" +
            "chat\\s+backup.*|" +
            "google\\s+drive\\s+backup.*|" +
            "end-to-end\\s+encrypted\\s+backup.*|" +
            "couldn'?t\\s+complete(?:\\s+backup|\\s+google\\s+drive\\s+backup|\\s+restore)?.*|" +
            "could\\s+not\\s+complete(?:\\s+backup|\\s+restore)?.*|" +
            "unable\\s+to\\s+(?:backup|back\\s+up|restore|complete).*|" +
            "waiting\\s+for\\s+(?:wi-?fi|network|connection|this\\s+message).*|" +
            "ממתין\\s+להודעה\\s+זו.*|" +
            "מחכה\\s+להודעה\\s+זו.*|" +
            "restoring\\s+(?:media|messages|chats|backup).*|" +
            "preparing\\s+to\\s+restore.*|" +
            "finishing\\s+restore.*|" +
            "media\\s+restore.*|" +
            "checking\\s+for\\s+new\\s+messages.*|" +
            "you\\s+may\\s+have\\s+new\\s+messages.*|" +
            "(?:\\d+\\s+)?missed\\s+(?:group\\s+)?(?:voice|video|audio)?\\s*calls?.*|" +
            "(?:incoming|ongoing|outgoing)\\s+(?:group\\s+)?(?:voice|video|audio)?\\s*calls?.*|" +
            "whatsapp\\s+(?:voice|video)\\s+call.*|" +
            "whatsapp\\s+web(?:\\s+is\\s+currently\\s+active)?.*|" +
            "whatsapp\\s+desktop.*|" +
            "linked\\s+devices.*|" +
            "logged\\s+out\\s+of.*|" +
            "security\\s+code\\s+changed.*|" +
            "two-step\\s+verification.*|" +
            "storage\\s+(?:almost\\s+full|full).*|" +
            "free\\s+up\\s+space.*|" +
            "sending\\s+(?:media|message|messages|file|video|photo).*|" +
            "downloading\\s+(?:media|messages|document|file).*|" +
            "(?:\\d+\\s+)?שיח(?:ה|ות)\\s*(?:קולית\\s+|וידאו\\s+|וידיאו\\s+)?(?:שלא\\s+נענ(?:תה|ו)|שפספסת|נכנסת|פעילה).*|" +
            "גיבוי\\s+(?:מתבצע|בהמתנה|הושהה|נכשל|צ'אטים).*|" +
            "מגבה\\s+(?:הודעות|מדיה|צ'אטים).*|" +
            "מסיים\\s+גיבוי.*|" +
            "לא\\s+ניתן\\s+(?:היה\\s+)?להשלים.*|" +
            "הגיבוי\\s+(?:נכשל|הושהה|הושלם).*|" +
            "משחזר\\s+(?:מדיה|הודעות).*|" +
            "שחזור\\s+(?:מדיה|הודעות).*|" +
            "בדיקת\\s+הודעות\\s+חדשות.*|" +
            "ייתכן\\s+שיש\\s+לך\\s+הודעות\\s+חדשות.*|" +
            "מכשירים\\s+מקושרים.*|" +
            "אימות\\s+דו-?שלבי.*|" +
            "האחסון\\s+כמעט\\s+מלא.*|" +
            "(?:[⤷↩↪]+\\s*)?(?:you\\s+got\\s+(?:a\\s+)?(?:reply|reaction|new\\s+reply|mention)|קיבלת\\s+(?:תגובה|תשובה|אזכור)|תגובה\\s+חדשה)(?:\\s*[:\\-–·.].*)?" +
            ")$",
        RegexOption.IGNORE_CASE
    )

    private val REPLY_TEASER_LINE_REGEX = Regex(
        "^(?:[⤷↩↪]+\\s*)?(?:you\\s+got\\s+(?:a\\s+)?(?:reply|reaction|new\\s+reply|mention)|קיבלת\\s+(?:תגובה|תשובה|אזכור)|תגובה\\s+חדשה)[.!?:\\s]*$",
        RegexOption.IGNORE_CASE
    )

    private val MENTION_TOKEN_REGEX = Regex(
        "(?:^|(?<=[\\s(\\[\"',:\\-–]))@([\\p{L}\\p{N}_+\\-\\u0590-\\u05FF\\u0600-\\u06FF]+(?:\\.[\\p{L}\\p{N}_+\\-]+)*)"
    )
    private val HTTP_URL_CHECK_REGEX = Regex("https?://[^\\s<>\"'()\\]]+", RegexOption.IGNORE_CASE)
    private val BARE_DOMAIN_PARENS_REGEX = Regex("\\(([a-z0-9-]+\\.[a-z]{2,}(?:\\.[a-z]{2,})?)\\)", RegexOption.IGNORE_CASE)

    fun isReplyTeaserNoise(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val cleaned = cleanBiDi(repairMojibake(raw)).replace(MULTI_SPACE_REGEX, " ").trim()
        if (cleaned.isBlank()) return false
        return REPLY_TEASER_LINE_REGEX.matches(cleaned)
    }

    fun stripLeadingReplyTeaserLine(rawText: String): String {
        val lines = rawText.replace("\r\n", "\n").lines()
        if (lines.isEmpty()) return rawText
        val remaining = lines.dropWhile { line ->
            val trimmed = cleanBiDi(line).trim()
            trimmed.isBlank() || isReplyTeaserNoise(trimmed)
        }
        return remaining.joinToString("\n").trim()
    }

    fun extractMentions(
        rawText: String?,
        embeddedUrls: List<String> = emptyList()
    ): List<String> {
        val result = LinkedHashSet<String>()
        if (!rawText.isNullOrBlank()) {
            val cleaned = cleanBiDi(rawText)
            for (match in MENTION_TOKEN_REGEX.findAll(cleaned)) {
                val token = match.groupValues.getOrNull(1)?.trim()?.trimEnd('.', ',', ':', ';', '!', '?')
                    ?: continue
                if (token.isNotBlank() && !token.equals("whatsapp", ignoreCase = true)) {
                    result.add("@$token")
                }
            }
        }
        for (url in embeddedUrls) {
            if (url.startsWith("whatsapp://mention", ignoreCase = true) ||
                url.contains("mention=", ignoreCase = true)
            ) {
                val parsed = runCatching { Uri.parse(url).getQueryParameter("mention") }.getOrNull()
                    ?.trim()?.trimStart('@')
                if (!parsed.isNullOrBlank()) result.add("@$parsed")
            }
        }
        return result.toList()
    }

    fun enrichBodyWithSpannedUrls(
        rawBody: String,
        embeddedUrls: List<String>,
        isLocation: Boolean = false,
        isVcard: Boolean = false,
        isDeleted: Boolean = false
    ): String {
        if (isDeleted || isLocation || isVcard || embeddedUrls.isEmpty()) return rawBody
        val validHttpUrls = embeddedUrls
            .map { cleanBiDi(it).trim().trimEnd('.', ',', ';') }
            .filter { url ->
                (url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)) &&
                    !url.contains("whatsapp.com/favicon", ignoreCase = true)
            }
            .distinct()
        if (validHttpUrls.isEmpty()) return rawBody

        val existingMatches = HTTP_URL_CHECK_REGEX.findAll(rawBody).toList()
        val existingNorms = existingMatches.map { m ->
            val raw = m.value.trimEnd('/', '.', ',', ';')
            val isTrunc = raw.endsWith("...") || raw.endsWith("…")
            Triple(m.value, raw.removeSuffix("...").removeSuffix("…").trimEnd('/').lowercase(Locale.ROOT), isTrunc)
        }
        val missingOrFullerUrls = validHttpUrls
            .sortedByDescending { it.length }
            .filter { url ->
                val normUrl = url.trimEnd('/', '.', ',', ';').lowercase(Locale.ROOT)
                // Only skip if rawBody ALREADY has an equal-or-longer non-truncated URL covering this one.
                // NEVER discard a full URL just because rawBody has a shorter/bare/truncated prefix!
                existingNorms.none { (_, exNorm, exTrunc) ->
                    !exTrunc && (exNorm == normUrl || exNorm.startsWith(normUrl))
                }
            }
        if (missingOrFullerUrls.isEmpty()) return rawBody

        var working = rawBody
        val appended = mutableListOf<String>()
        for (url in missingOrFullerUrls) {
            val normUrl = url.trimEnd('/', '.', ',', ';').lowercase(Locale.ROOT)
            val host = runCatching {
                java.net.URI(url).host?.lowercase(Locale.ROOT)?.removePrefix("www.")?.removePrefix("m.")
            }.getOrNull()

            // First: if working contains a shorter or ellipsis-truncated HTTP URL that is a prefix of this full URL,
            // upgrade it directly in-place!
            var replacedInPlace = false
            for (m in HTTP_URL_CHECK_REGEX.findAll(working).toList()) {
                val rawExisting = m.value.trimEnd('.', ',', ';')
                val exClean = rawExisting.removeSuffix("...").removeSuffix("…").trimEnd('/').lowercase(Locale.ROOT)
                if (exClean.isNotEmpty() && normUrl.startsWith(exClean) && normUrl.length > exClean.length) {
                    working = working.replaceFirst(m.value, url)
                    replacedInPlace = true
                    break
                }
            }
            if (replacedInPlace) continue

            if (host.isNullOrBlank()) {
                appended.add(url)
                continue
            }
            val updatedLines = working.lines().map { line ->
                val trimmed = line.trim()
                val lowerLine = trimmed.lowercase(Locale.ROOT)
                val cleanBare = lowerLine
                    .removePrefix("🔗")
                    .trim()
                    .removePrefix("https://")
                    .removePrefix("http://")
                    .removePrefix("www.")
                    .removePrefix("m.")
                    .trim('(', ')', '[', ']', ' ', '/')
                val sameDomain = cleanBare == host ||
                    lowerLine == "🔗 ($host)" ||
                    (cleanBare == "youtu.be" && host.contains("youtu")) ||
                    (cleanBare == "youtube.com" && host == "youtu.be")
                if (!replacedInPlace && sameDomain) {
                    replacedInPlace = true
                    url
                } else if (!replacedInPlace && BARE_DOMAIN_PARENS_REGEX.containsMatchIn(trimmed)) {
                    val m = BARE_DOMAIN_PARENS_REGEX.find(trimmed)
                    val matchedDomain = m?.groupValues?.getOrNull(1)?.lowercase(Locale.ROOT)
                        ?.removePrefix("www.")
                        ?.removePrefix("m.")
                    if (matchedDomain == host || (host == "youtu.be" && matchedDomain == "youtube.com") || (host == "youtube.com" && matchedDomain == "youtu.be")) {
                        replacedInPlace = true
                        trimmed.replace(m!!.value, "").trim().let { titlePart ->
                            if (titlePart.isBlank()) url else "$titlePart\n$url"
                        }
                    } else {
                        line
                    }
                } else {
                    line
                }
            }
            if (replacedInPlace) {
                working = updatedLines.joinToString("\n")
            } else {
                appended.add(url)
            }
        }
        return if (appended.isEmpty()) {
            working.trim()
        } else {
            val prefix = working.trimEnd()
            if (prefix.isBlank()) appended.joinToString("\n") else "$prefix\n${appended.joinToString("\n")}"
        }
    }

    fun isSystemNotificationTitle(rawTitle: String?): Boolean {
        val cleaned = rawTitle?.lines()?.firstOrNull { it.isNotBlank() }
            ?.let { stripMessageCountSuffix(cleanTitle(it)) }
            ?.takeIf { it.isNotBlank() }
            ?: return false
        return SYSTEM_NOTIFICATION_TITLE_REGEX.matches(cleaned)
    }

    private val TIME_ONLY_TITLE_REGEX = Regex("^\\d{1,2}:\\d{2}(?:\\s*[AP]M)?$", RegexOption.IGNORE_CASE)
    private val DATE_ONLY_TITLE_REGEX = Regex("^\\d{1,2}[./-]\\d{1,2}(?:[./-]\\d{2,4})?$")
    private val PURE_NUMBER_TITLE_REGEX = Regex("^\\d{1,4}$")
    private val DOC_PREVIEW_TITLE_REGEX = Regex(
        "^.+\\.(?:pdf|docx?|xlsx?|pptx?|txt|csv|rtf|zip|rar|7z|apk)(?:\\s*\\(\\s*\\d+\\s+(?:page|pages|עמוד|עמודים)\\s*\\))?$",
        RegexOption.IGNORE_CASE
    )
    private val NON_CHAT_UI_TITLES = setOf(
        "you",
        "me",
        "אני",
        "את/ה",
        "אתה",
        "את",
        "today",
        "yesterday",
        "היום",
        "אתמול",
        "drive",
        "google drive",
        "my drive",
        "shared with me",
        "starred",
        "recent",
        "search in drive",
        "wadrivesync",
        "settings",
        "files",
        "downloads",
        "search",
        "search...",
        "חיפוש",
        "test group"
    )

    private fun isGenericAppOrSummaryTitle(rawTitle: String?): Boolean {
        val cleaned = rawTitle?.let(::cleanTitle)?.takeIf { it.isNotBlank() } ?: return true
        return cleaned.equals("WhatsApp", ignoreCase = true) ||
            cleaned.equals("WhatsApp Business", ignoreCase = true) ||
            SUMMARY_BODY_REGEX.matches(cleaned)
    }

    fun isInvalidChatTitle(rawTitle: String?): Boolean {
        if (rawTitle.isNullOrBlank()) return true
        if (rawTitle.trim().lines().count { it.isNotBlank() } > 1) return true
        val cleaned = stripMessageCountSuffix(cleanTitle(rawTitle))
        if (cleaned.isBlank()) return true
        if (cleaned.length > 65) return true
        val firstCh = cleaned.first()
        if (firstCh in setOf(',', ';', ':', '.', '!', '?', ')', ']', '}', '-', '/', '\\', '…', '|')) {
            return true
        }
        if (isGenericAppOrSummaryTitle(cleaned)) return true
        if (isSystemNotificationTitle(cleaned)) return true
        if (isMediaOrCountSummary(cleaned)) return true
        if (CallParser.parse(cleaned) != null) return true
        if (isGenericMediaPlaceholderOnly(cleaned)) return true
        if (HtmlGenerator.isLeakedUiOrSystemText(cleaned)) return true

        val lower = cleaned.lowercase()
        if (lower in NON_CHAT_UI_TITLES) return true
        if (TIME_ONLY_TITLE_REGEX.matches(cleaned) ||
            DATE_ONLY_TITLE_REGEX.matches(cleaned) ||
            PURE_NUMBER_TITLE_REGEX.matches(cleaned)
        ) {
            return true
        }
        // Member list indicators (e.g., "Alice, Bob, Charlie..." or multiple commas)
        if (cleaned.count { it == ',' } >= 2) return true
        if (cleaned.contains(',') && cleaned.endsWith("...")) return true
        if (cleaned.endsWith("...") && cleaned.length > 25) return true
        // Message / media preview indicators
        if (lower.startsWith("you:") ||
            lower.startsWith("את/ה:") ||
            lower.startsWith("אתה:") ||
            lower.startsWith("את:") ||
            cleaned.startsWith("📷") ||
            cleaned.startsWith("🎥") ||
            cleaned.startsWith("📹") ||
            cleaned.startsWith("🎤") ||
            cleaned.startsWith("🎙") ||
            cleaned.startsWith("📄") ||
            cleaned.startsWith("📎") ||
            cleaned.startsWith("🖼")
        ) {
            return true
        }
        if (DOC_PREVIEW_TITLE_REGEX.matches(cleaned)) return true
        return false
    }

    fun extractObservedChatTitle(payload: NotificationPayload): String? {
        if (isSummaryOrNoise(payload)) return null
        val convKey = resolveConversationKey(payload.shortcutId, payload.notificationTag)
        val hasExplicitConvTitle = !payload.styleConversationTitle.isNullOrBlank() ||
            !payload.conversationTitle.isNullOrBlank()
        val hasGenuineConversationSignal = payload.hasMessagingStyle ||
            payload.styleMessages.isNotEmpty() ||
            hasExplicitConvTitle ||
            convKey != null
        if (!hasGenuineConversationSignal) return null

        val explicitConvCandidates = listOfNotNull(
            payload.styleConversationTitle,
            payload.conversationTitle
        )
        for (c in explicitConvCandidates) {
            val firstLine = c.lines().firstOrNull { it.isNotBlank() } ?: continue
            val cleaned = stripMessageCountSuffix(cleanTitle(firstLine))
            if (!isInvalidChatTitle(cleaned)) {
                return cleaned
            }
        }

        val rawTitle = payload.title?.lines()?.firstOrNull { it.isNotBlank() } ?: return null
        val cleanedTitle = cleanTitle(rawTitle)
        if (cleanedTitle.isBlank() || isGenericAppOrSummaryTitle(cleanedTitle) || isMediaOrCountSummary(cleanedTitle)) {
            return null
        }

        val extractedFromTitle = when {
            cleanedTitle.contains('@') -> {
                val atIdx = cleanedTitle.lastIndexOf('@')
                if (atIdx > 0) stripMessageCountSuffix(cleanedTitle.substring(atIdx + 1).trim()) else stripMessageCountSuffix(cleanedTitle)
            }
            cleanedTitle.contains(':') -> {
                val knownSender = payload.styleMessages.lastOrNull()?.senderName?.let(::cleanTitle)
                val colonIdx = cleanedTitle.indexOf(':')
                val left = cleanedTitle.substring(0, colonIdx).trim()
                val right = cleanedTitle.substring(colonIdx + 1).trim()
                val candidate = when {
                    knownSender != null && isSameNormalizedName(left, knownSender) && !isSameNormalizedName(right, knownSender) -> right
                    knownSender != null && isSameNormalizedName(right, knownSender) && !isSameNormalizedName(left, knownSender) -> left
                    else -> left
                }
                stripMessageCountSuffix(candidate)
            }
            else -> stripMessageCountSuffix(cleanedTitle)
        }

        if (payload.isGroupConversation) {
            val anySenderMatches = payload.styleMessages.any {
                !it.senderName.isNullOrBlank() && isSameNormalizedName(extractedFromTitle, it.senderName)
            }
            if (anySenderMatches) return null
        }

        return extractedFromTitle.takeUnless { isInvalidChatTitle(it) }
    }

    fun extractMessages(
        payload: NotificationPayload,
        trackedGroups: List<String>
    ): List<ExtractedMessageCandidate> {
        val rawCleaned = extractRawMessages(payload, trackedGroups).map { cand ->
            if (cand.isFromSelf) {
                cand
            } else {
                val cleanedSender = cleanSenderName(cand.senderName, cand.groupName).ifBlank { cand.groupName }
                if (cleanedSender == cand.senderName) cand else cand.copy(senderName = cleanedSender)
            }
        }
        if (rawCleaned.size <= 1) return rawCleaned
        val occurrenceCountByKey = HashMap<String, Int>(rawCleaned.size)
        return rawCleaned.map { cand ->
            if (cand.isDeleted || cand.isReactionOnly) {
                cand
            } else {
                val key = MessageDeduplicator.normalizeDedupKey(cand.groupName, cand.senderName, cand.messageText)
                val nextCount = (occurrenceCountByKey[key] ?: 0) + 1
                occurrenceCountByKey[key] = nextCount
                if (nextCount > 1 && nextCount > cand.occurrenceIndex) {
                    cand.copy(occurrenceIndex = nextCount)
                } else {
                    cand
                }
            }
        }
    }

    /**
     * Precise per-message deduplication key for NotificationListenerService's in-memory LRU cache:
     * (groupKey + sender + messageText + messageTimestamp + occurrenceIndex).
     * Blocks exact OS notification re-posts in O(1) while NEVER dropping rapid back-to-back
     * messages or newly appended items inside a bundled MessagingStyle / InboxStyle notification.
     */
    fun buildPerMessageDedupKey(cand: ExtractedMessageCandidate): String {
        val groupKey = normalizeGroupKey(cand.groupName).ifBlank { cleanTitle(cand.groupName).lowercase(Locale.ROOT) }
        val senderKey = if (cand.isFromSelf) "__self__" else cleanSenderName(cand.senderName, cand.groupName).lowercase(Locale.ROOT)
        val textKey = cleanMessageText(cand.messageText)
        val mediaKey = cand.mediaUri.orEmpty()
        val picFp = cand.pictureFingerprint.orEmpty()
        val albumTag = if (cand.expectedAlbumCount > 1) "alb:${cand.expectedAlbumCount}" else ""
        val replyKey = "${cand.replyToSender.orEmpty()}|${cand.replyToText.orEmpty()}"
        return "$groupKey|$senderKey|${cand.isFromSelf}|$textKey|${cand.timestamp}|${cand.occurrenceIndex}|$mediaKey|$picFp|$albumTag|$replyKey|${cand.isDeleted}|${cand.isReactionOnly}"
    }

    private fun resolveMatchedGroupForRemoteInput(
        payload: NotificationPayload,
        trackedGroups: List<String>,
        alreadyExtracted: List<ExtractedMessageCandidate>
    ): String? {
        alreadyExtracted.firstOrNull()?.groupName?.let { return it }
        val explicitConvTitle = payload.styleConversationTitle?.takeIf { !isGenericAppOrSummaryTitle(it) }
            ?: payload.conversationTitle?.takeIf { !isGenericAppOrSummaryTitle(it) }
        if (explicitConvTitle != null) {
            val cleaned = cleanTitle(explicitConvTitle)
            return matchTrackedGroup(cleaned, trackedGroups)
                ?: findAtSplitGroupMatch(cleaned, trackedGroups)?.first
                ?: findColonSplitHeaderMatch(cleaned, trackedGroups)?.first
        }
        val cleanedTitle = payload.title?.let(::cleanTitle)?.takeIf {
            it.isNotBlank() && !isGenericAppOrSummaryTitle(it)
        } ?: return null
        return when {
            cleanedTitle.contains('@') -> findAtSplitGroupMatch(cleanedTitle, trackedGroups)?.first
            cleanedTitle.contains(':') -> matchTrackedGroup(cleanedTitle, trackedGroups)
                ?: findColonSplitHeaderMatch(cleanedTitle, trackedGroups)?.first
            else -> matchTrackedGroup(cleanedTitle, trackedGroups)
        }
    }

    private fun appendRemoteInputHistoryReplies(
        payload: NotificationPayload,
        trackedGroups: List<String>,
        baseResults: List<ExtractedMessageCandidate>
    ): List<ExtractedMessageCandidate> {
        if (payload.remoteInputHistory.isEmpty()) return baseResults
        val matchedGroup = resolveMatchedGroupForRemoteInput(payload, trackedGroups, baseResults) ?: return baseResults
        val existingSelfTexts = baseResults
            .filter { it.isFromSelf }
            .map { cleanMessageText(it.messageText).lowercase(Locale.ROOT) }
            .toMutableSet()
        val extras = mutableListOf<ExtractedMessageCandidate>()
        val baseTs = (baseResults.maxOfOrNull { it.timestamp } ?: payload.postTime).coerceAtLeast(payload.postTime)
        for ((idx, rawReply) in payload.remoteInputHistory.withIndex()) {
            val cleaned = cleanMessageText(rawReply)
            if (cleaned.isBlank() || SUMMARY_BODY_REGEX.matches(cleaned)) continue
            val normKey = cleaned.lowercase(Locale.ROOT)
            if (normKey in existingSelfTexts) continue
            existingSelfTexts.add(normKey)
            buildExtractedCandidate(
                matchedGroup = matchedGroup,
                rawSender = "You",
                rawBody = cleaned,
                timestamp = baseTs + idx + 1L,
                sourcePackage = payload.packageName,
                hasExactTimestamp = false,
                isFromSelf = true,
                mediaUri = null,
                mediaMimeType = null,
                hasPictureExtra = false,
                allowSelfDeletedInference = true,
                payload = payload
            )?.let { extras.add(it) }
        }
        return if (extras.isEmpty()) baseResults else baseResults + extras
    }

    private fun extractRawMessages(
        payload: NotificationPayload,
        trackedGroups: List<String>
    ): List<ExtractedMessageCandidate> {
        if (trackedGroups.isEmpty() || isSummaryOrNoise(payload)) {
            return emptyList()
        }

        val explicitConvTitle = (payload.styleConversationTitle?.takeIf { !isGenericAppOrSummaryTitle(it) }
            ?: payload.conversationTitle?.takeIf { !isGenericAppOrSummaryTitle(it) })

        if (payload.styleMessages.isNotEmpty()) {
            val fromStyle = extractFromMessagingStyle(payload, trackedGroups)
            if (fromStyle.isNotEmpty()) {
                return appendRemoteInputHistoryReplies(payload, trackedGroups, fromStyle)
            }
            // Strict enforcement: when MessagingStyle is present or an explicit conversationTitle exists,
            // do not fall back to loose standard/line parsing if it did not match a tracked group.
            if (explicitConvTitle != null || payload.isGroupConversation) {
                return appendRemoteInputHistoryReplies(payload, trackedGroups, emptyList())
            }
        }

        if (explicitConvTitle != null &&
            matchTrackedGroup(explicitConvTitle, trackedGroups) == null &&
            findColonSplitHeaderMatch(cleanTitle(explicitConvTitle), trackedGroups) == null &&
            findAtSplitGroupMatch(cleanTitle(explicitConvTitle), trackedGroups) == null
        ) {
            return emptyList()
        }

        val bigTextSummaryOnly = payload.bigText.isNullOrBlank() ||
            SUMMARY_BODY_REGEX.matches(cleanMessageText(payload.bigText))
        if (payload.textLines.isNotEmpty() && (bigTextSummaryOnly || payload.textLines.size > 1)) {
            val fromLines = extractFromTextLines(payload, trackedGroups)
            if (fromLines.isNotEmpty()) {
                return appendRemoteInputHistoryReplies(payload, trackedGroups, fromLines)
            }
        }

        val standard = extractFromStandardExtras(payload, trackedGroups)
        if (standard.isNotEmpty()) {
            return appendRemoteInputHistoryReplies(payload, trackedGroups, standard)
        }

        if (payload.textLines.isNotEmpty()) {
            return appendRemoteInputHistoryReplies(payload, trackedGroups, extractFromTextLines(payload, trackedGroups))
        }

        return appendRemoteInputHistoryReplies(payload, trackedGroups, emptyList())
    }

    private fun isSelfSenderName(rawName: String?): Boolean {
        val cleaned = rawName?.let(::cleanTitle)?.takeIf { it.isNotBlank() } ?: return false
        return cleaned.equals("You", ignoreCase = true) ||
            cleaned.equals("Me", ignoreCase = true) ||
            cleaned == "אני" ||
            cleaned == "את/ה" ||
            cleaned == "אתה" ||
            cleaned == "את" ||
            cleaned.endsWith("(You)", ignoreCase = true)
    }

    private val DELETED_EDGE_NOISE = setOf('[', ']', '(', ')', '•', '·', '-', ':', '"', '\'', '“', '”', '‘', '’')
    private val DELETED_PLACEHOLDER_REGEX = Regex(
        "^(?:" +
            "this message was deleted(?:\\s+(?:by|as)\\b.*)?|" +
            "you deleted this message(?:\\s+(?:as|by)\\b.*)?|" +
            "הודעה זו נמחקה(?:\\s+(?:על ידי|ע[\"״׳']י|בידי)\\b.*)?|" +
            "ההודעה הזו נמחקה(?:\\s+(?:על ידי|ע[\"״׳']י|בידי)\\b.*)?|" +
            "מחקת הודעה זו(?:\\s+כמנהל.*)?|" +
            "מחקת את ההודעה הזו(?:\\s+כמנהל.*)?" +
        ")[.!]?$",
        RegexOption.IGNORE_CASE
    )
    private val SELF_DELETED_PLACEHOLDER_REGEX = Regex(
        "^(?:you deleted this message|מחקת הודעה זו|מחקת את ההודעה הזו)[.!]?$",
        RegexOption.IGNORE_CASE
    )

    private fun normalizeDeletedPlaceholderCandidate(rawText: String?): String {
        if (rawText.isNullOrBlank()) return ""
        val cleaned = cleanBiDi(rawText)
            .replace("\uD83D\uDEAB", "") // 🚫
            .replace("\uD83D\uDDD1", "") // 🗑
            .replace("\u26D4", "")       // ⛔
            .replace("\u274C", "")       // ❌
            .replace(VARIATION_SELECTOR_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        return cleaned.trim { ch -> ch.isWhitespace() || ch in DELETED_EDGE_NOISE }.trim()
    }

    fun isDeletedMessagePlaceholder(rawText: String?): Boolean {
        val norm = normalizeDeletedPlaceholderCandidate(rawText)
        if (norm.isBlank()) return false
        return DELETED_PLACEHOLDER_REGEX.matches(norm)
    }

    fun isSelfDeletedMessagePlaceholder(rawText: String?): Boolean {
        val norm = normalizeDeletedPlaceholderCandidate(rawText)
        if (norm.isBlank()) return false
        return SELF_DELETED_PLACEHOLDER_REGEX.matches(norm)
    }

    private fun isSameNormalizedName(a: String?, b: String?): Boolean {
        if (a.isNullOrBlank() || b.isNullOrBlank()) return false
        val ca = stripMessageCountSuffix(cleanTitle(a))
        val cb = stripMessageCountSuffix(cleanTitle(b))
        if (ca.isBlank() || cb.isBlank()) return false
        if (ca.equals(cb, ignoreCase = true)) return true
        val na = normalizeGroupKey(ca)
        val nb = normalizeGroupKey(cb)
        return na.isNotBlank() && na == nb
    }

    private fun formatSelfSender(rawSender: String?, styleUserName: String?): String = "You"

    private fun buildMediaFallbackText(mimeType: String?, hasPictureExtra: Boolean): String {
        val lowerMime = mimeType?.lowercase(Locale.ROOT).orEmpty()
        if (lowerMime.contains("vcard")) return "Contact"
        if (lowerMime.contains("gif")) return "GIF"
        if (hasPictureExtra) return "[Image]"
        return when (MediaCategory.fromMimeType(mimeType, null)) {
            MediaCategory.IMAGES -> "[Image]"
            MediaCategory.VIDEOS -> "[Video]"
            MediaCategory.VOICEMAILS -> "[Voicemail]"
            MediaCategory.AUDIO -> "[Audio]"
            MediaCategory.STICKERS -> "[Sticker]"
            MediaCategory.DOCUMENTS -> "[Document]"
        }
    }

    private val INLINE_REPLY_PREFIX_REGEX = Regex(
        "^(?:(?:replying\\s+to|replied\\s+to|משיב(?:ה)?\\s+ל|↩\\s*|↪\\s*)([^:\\n]{1,50}?)\\s*:\\s*[\"“”'״׳]?(.+?)[\"“”'״׳]?\\s*\\n+(.+)|>\\s*([^:\\n]{1,50}?)\\s*:\\s*(.+?)\\s*\\n+(.+))$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    internal fun extractInlineReplyMetadata(rawText: String): Triple<String?, String?, String> {
        val normalized = rawText.replace("\r\n", "\n").trim()
        if (!normalized.contains('\n')) return Triple(null, null, rawText)
        val match = INLINE_REPLY_PREFIX_REGEX.matchEntire(normalized) ?: return Triple(null, null, rawText)
        val sender = (match.groupValues[1].ifBlank { match.groupValues[4] }).trim().takeIf { it.isNotBlank() }
        val quote = (match.groupValues[2].ifBlank { match.groupValues[5] }).trim().takeIf { it.isNotBlank() }
        val body = (match.groupValues[3].ifBlank { match.groupValues[6] }).trim()
        if (quote == null || body.isBlank()) return Triple(null, null, rawText)
        return Triple(sender, quote, body)
    }

    private fun buildExtractedCandidate(
        matchedGroup: String,
        rawSender: String,
        rawBody: String,
        timestamp: Long,
        sourcePackage: String,
        hasExactTimestamp: Boolean,
        isFromSelf: Boolean,
        mediaUri: String?,
        mediaMimeType: String?,
        hasPictureExtra: Boolean,
        allowSelfDeletedInference: Boolean,
        payload: NotificationPayload? = null,
        embeddedUrls: List<String> = emptyList(),
        replyToSender: String? = null,
        replyToText: String? = null
    ): ExtractedMessageCandidate? {
        val isExplicitVcard = mediaMimeType?.contains("vcard", ignoreCase = true) == true
        val (inlineReplySender, inlineReplyText, bodyAfterReplyStrip) = if (replyToText.isNullOrBlank()) {
            extractInlineReplyMetadata(rawBody)
        } else {
            Triple(replyToSender, replyToText, rawBody)
        }
        val effectiveReplySender = (replyToSender ?: inlineReplySender)
            ?.let { s -> if (isSelfSenderName(s)) "You" else cleanSenderName(s, matchedGroup).ifBlank { s.trim() } }
            ?.takeIf { it.isNotBlank() }
        val effectiveReplyText = (replyToText ?: inlineReplyText)
            ?.let { stripPhoneLeaksFromQuoteText(cleanMessageText(it)) }
            ?.takeIf { it.isNotBlank() }
        if (isReplyTeaserNoise(rawSender)) return null
        val effectiveUrls = (embeddedUrls + (payload?.standardEmbeddedUrls ?: emptyList())).distinct()
        val rawCleanedBody = cleanMessageText(
            stripLeadingReplyTeaserLine(bodyAfterReplyStrip),
            preservePhoneNumbers = isExplicitVcard
        )
        if (isReplyTeaserNoise(rawCleanedBody)) return null
        if (CallParser.isActiveOngoingCallBanner(rawCleanedBody)) {
            return null
        }
        val isMissedCallCategory = payload?.category?.equals("missed_call", ignoreCase = true) == true
        val extrasVideoCallHint = CallParser.isExplicitVideoCallIndicator(payload?.subText) ||
            payload?.rawExtrasTexts?.any { CallParser.isExplicitVideoCallIndicator(it) } == true
        val parsedCall = CallParser.parse(
            rawText = rawCleanedBody,
            hasVideoHint = extrasVideoCallHint,
            isMissedHint = isMissedCallCategory
        ) ?: if (isMissedCallCategory) {
            payload?.rawExtrasTexts?.firstNotNullOfOrNull {
                CallParser.parse(it, hasVideoHint = extrasVideoCallHint, isMissedHint = true)
            }
        } else {
            null
        }
        val baseCleanedBody = parsedCall?.formatCanonicalText() ?: rawCleanedBody
        val convKey = payload?.let { resolveConversationKey(it.shortcutId, it.notificationTag) }
        val verifiedConvTitle = payload?.let { p ->
            val explicit = p.styleConversationTitle?.takeIf { !isGenericAppOrSummaryTitle(it) }
                ?: p.conversationTitle?.takeIf { !isGenericAppOrSummaryTitle(it) }
            explicit?.let { stripMessageCountSuffix(cleanTitle(it)) }
                ?: extractObservedChatTitle(p)
                ?: matchedGroup
        } ?: matchedGroup
        val parsedReaction = parseReactionNotification(baseCleanedBody)
        if (parsedReaction != null) {
            return ExtractedMessageCandidate(
                groupName = matchedGroup,
                senderName = if (isFromSelf) "You" else rawSender,
                messageText = parsedReaction.targetText.orEmpty(),
                timestamp = timestamp,
                sourcePackage = sourcePackage,
                hasExactMessageTimestamp = hasExactTimestamp,
                isFromSelf = isFromSelf,
                reactions = parsedReaction.emoji,
                isReactionOnly = true,
                reactionTargetText = parsedReaction.targetText,
                reactionTargetCategory = parsedReaction.targetCategory,
                reactionTargetKind = parsedReaction.targetKind,
                verifiedConversationTitle = verifiedConvTitle,
                conversationKey = convKey
            )
        }

        val (locationEnrichedBody, effectiveMediaUri) = enrichLocationTextFromPayload(
            cleanedBody = baseCleanedBody,
            mediaUri = mediaUri,
            matchedGroup = matchedGroup,
            rawSender = rawSender,
            payload = payload,
            embeddedUrls = embeddedUrls
        )
        val cleanedBody = enrichPollTextFromPayload(locationEnrichedBody, payload)
        val isLocationCandidate = isLocationSignalText(cleanedBody) || isLocationUri(mediaUri) || embeddedUrls.any(::isLocationUri)
        val effectiveHasPictureExtra = !isLocationCandidate && hasPictureExtra
        val effectiveMimeType = if (isLocationCandidate) null else mediaMimeType
        val finalCandidateMediaUri = if (isLocationCandidate) null else effectiveMediaUri
        val hasRealMediaPayload = !finalCandidateMediaUri.isNullOrBlank() ||
            !effectiveMimeType.isNullOrBlank() ||
            effectiveHasPictureExtra

        if (isPartialMediaPreview(cleanedBody)) {
            if (!hasRealMediaPayload) {
                return null
            }
            val fallbackBody = buildMediaFallbackText(effectiveMimeType, effectiveHasPictureExtra)
            return ExtractedMessageCandidate(
                groupName = matchedGroup,
                senderName = if (isFromSelf) "You" else rawSender,
                messageText = fallbackBody,
                timestamp = timestamp,
                sourcePackage = sourcePackage,
                hasExactMessageTimestamp = hasExactTimestamp,
                isFromSelf = isFromSelf,
                mediaUri = finalCandidateMediaUri,
                mediaMimeType = effectiveMimeType,
                hasPictureExtra = effectiveHasPictureExtra,
                verifiedConversationTitle = verifiedConvTitle,
                conversationKey = convKey
            )
        }

        val isDeletedMsg = isDeletedMessagePlaceholder(cleanedBody)
        if (!isDeletedMsg && !hasRealMediaPayload && isStandalonePhoneNumberGhost(cleanedBody)) {
            return null
        }
        val resolvedSelf = isFromSelf ||
            (isDeletedMsg && allowSelfDeletedInference && isSelfDeletedMessagePlaceholder(cleanedBody))
        val (isEditedMsg, rawFinalBody) = if (isDeletedMsg) {
            false to cleanedBody
        } else {
            extractEditedNotificationText(cleanedBody)
        }
        val sanitizedFinalBody = if (!isDeletedMsg && isLocationCandidate) {
            stripStrayCameraPrefixFromLocation(rawFinalBody)
        } else if (!isDeletedMsg) {
            stripLeadingAvatarInitialLine(
                body = rawFinalBody,
                senderName = rawSender,
                hasMediaAttachments = hasRealMediaPayload
            )
        } else {
            rawFinalBody
        }
        val parsedEvent = if (!isDeletedMsg && parsedCall == null && !isLocationCandidate && !isPollText(sanitizedFinalBody)) {
            com.veltz_org.wadrivesync.data.model.EventParser.parse(sanitizedFinalBody)
        } else {
            null
        }
        val isVcardMessage = !isDeletedMsg && !isLocationCandidate &&
            (effectiveMimeType?.contains("vcard", ignoreCase = true) == true || isContactCardText(sanitizedFinalBody))
        val urlEnrichedBody = if (!isDeletedMsg && parsedCall == null && parsedEvent == null && !isVcardMessage) {
            enrichBodyWithSpannedUrls(
                rawBody = sanitizedFinalBody,
                embeddedUrls = effectiveUrls,
                isLocation = isLocationCandidate,
                isVcard = false,
                isDeleted = false
            )
        } else {
            sanitizedFinalBody
        }
        val finalBody = when {
            !isDeletedMsg && parsedCall != null -> sanitizedFinalBody
            !isDeletedMsg && parsedEvent != null -> parsedEvent.formatCanonicalText()
            isVcardMessage -> {
                val baseContact = formatContactCardText(
                    sanitizedFinalBody,
                    forceAsContact = effectiveMimeType?.contains("vcard", ignoreCase = true) == true
                ) ?: "Contact"
                mergeContactPhonesIfMissing(baseContact, extractPhonesFromUrls(effectiveUrls))
            }
            !isDeletedMsg && !isLocationCandidate && isViewOnceText(urlEnrichedBody) ->
                normalizeViewOnceLabel(urlEnrichedBody) ?: urlEnrichedBody
            !isDeletedMsg && hasRealMediaPayload -> {
                stripPhoneLeaksFromMediaText(urlEnrichedBody).ifBlank {
                    buildMediaFallbackText(effectiveMimeType, effectiveHasPictureExtra)
                }
            }
            else -> urlEnrichedBody
        }
        val extractedMentions = if (isDeletedMsg) emptyList() else extractMentions(finalBody, effectiveUrls)
        if (!isDeletedMsg && !hasRealMediaPayload && isStandalonePhoneNumberGhost(finalBody)) {
            return null
        }
        if (!isDeletedMsg && !hasRealMediaPayload && isVotedInPollNotification(finalBody) && extractPollQuestion(finalBody) == null) {
            return null
        }
        if (!hasMeaningfulContent(finalBody, hasMediaPayload = hasRealMediaPayload, isDeleted = isDeletedMsg)) {
            return null
        }
        val detectedAlbumCount = if (isDeletedMsg || isLocationCandidate) {
            1
        } else {
            MediaSyncHelper.extractExpectedAlbumCountFromText(finalBody)
        }
        return ExtractedMessageCandidate(
            groupName = matchedGroup,
            senderName = if (resolvedSelf) "You" else rawSender,
            messageText = finalBody,
            timestamp = timestamp,
            sourcePackage = sourcePackage,
            hasExactMessageTimestamp = hasExactTimestamp,
            isFromSelf = resolvedSelf,
            mediaUri = if (isDeletedMsg) null else finalCandidateMediaUri,
            mediaMimeType = if (isDeletedMsg) null else effectiveMimeType,
            hasPictureExtra = !isDeletedMsg && effectiveHasPictureExtra,
            replyToSender = if (isDeletedMsg) null else effectiveReplySender,
            replyToText = if (isDeletedMsg) null else effectiveReplyText,
            isEdited = isEditedMsg,
            isDeleted = isDeletedMsg,
            verifiedConversationTitle = verifiedConvTitle,
            conversationKey = convKey,
            expectedAlbumCount = detectedAlbumCount,
            mentions = extractedMentions
        )
    }

    private fun extractFromMessagingStyle(
        payload: NotificationPayload,
        trackedGroups: List<String>
    ): List<ExtractedMessageCandidate> {
        val explicitConversationTitle = payload.styleConversationTitle?.takeIf { !isGenericAppOrSummaryTitle(it) }
            ?: payload.conversationTitle?.takeIf { !isGenericAppOrSummaryTitle(it) }

        val results = mutableListOf<ExtractedMessageCandidate>()
        val lastResolvedIncomingSenderByGroup = HashMap<String, String>()
        val lastAssignedTsByGroup = HashMap<String, Long>()
        val occurrenceCountByBurstKey = HashMap<String, Int>()
        val lastIdx = payload.styleMessages.lastIndex

        for ((index, styleMsg) in payload.styleMessages.withIndex()) {
            val cleanedText = styleMsg.text?.let(::cleanMessageText).orEmpty()
            val hasMedia = !styleMsg.dataUri.isNullOrBlank() ||
                !styleMsg.dataMimeType.isNullOrBlank() ||
                (payload.hasPictureExtra && index == lastIdx)
            if (!hasMedia && (cleanedText.isBlank() || SUMMARY_BODY_REGEX.matches(cleanedText))) continue

            val messageText = if (cleanedText.isNotBlank() && !SUMMARY_BODY_REGEX.matches(cleanedText)) {
                cleanedText
            } else {
                buildMediaFallbackText(styleMsg.dataMimeType, payload.hasPictureExtra && index == lastIdx)
            }

            val cleanedMsgSender = styleMsg.senderName?.let(::cleanSenderName)?.takeIf {
                it.isNotBlank() && !isGenericAppOrSummaryTitle(it)
            }
            val cleanedNotifTitle = payload.title?.let(::cleanTitle)?.takeIf {
                it.isNotBlank() && !isGenericAppOrSummaryTitle(it)
            }

            var resolvedGroup: String? = null
            var resolvedSenderFromSplit: String? = null

            if (explicitConversationTitle != null) {
                // Group chat (or conversation notification) with explicit conversationTitle:
                // ALWAYS match against conversationTitle first and NEVER fall back to EXTRA_TITLE or senderName.
                val cleanedExplicit = cleanTitle(explicitConversationTitle)
                resolvedGroup = matchTrackedGroup(cleanedExplicit, trackedGroups)
                if (resolvedGroup == null) {
                    val splitMatch = when {
                        cleanedExplicit.contains('@') -> findAtSplitGroupMatch(cleanedExplicit, trackedGroups)
                        cleanedExplicit.contains(':') -> findColonSplitHeaderMatch(
                            cleanedTitle = cleanedExplicit,
                            trackedGroups = trackedGroups,
                            knownSender = cleanedMsgSender
                        )
                        else -> null
                    }
                    if (splitMatch != null) {
                        resolvedGroup = splitMatch.first
                        resolvedSenderFromSplit = splitMatch.second.takeIf { it.isNotBlank() }
                    }
                }
            } else if (payload.isGroupConversation) {
                // Group conversation without explicit conversationTitle:
                // Parse EXTRA_TITLE carefully and NEVER match on the sender name alone.
                if (cleanedNotifTitle != null) {
                    when {
                        cleanedNotifTitle.contains('@') -> {
                            val atMatch = findAtSplitGroupMatch(cleanedNotifTitle, trackedGroups)
                            if (atMatch != null) {
                                resolvedGroup = atMatch.first
                                resolvedSenderFromSplit = atMatch.second.takeIf { it.isNotBlank() }
                            }
                        }
                        cleanedNotifTitle.contains(':') -> {
                            val exactFull = matchTrackedGroup(cleanedNotifTitle, trackedGroups)
                            if (exactFull != null && !isSameNormalizedName(exactFull, cleanedMsgSender)) {
                                resolvedGroup = exactFull
                            } else {
                                val colonMatch = findColonSplitHeaderMatch(
                                    cleanedTitle = cleanedNotifTitle,
                                    trackedGroups = trackedGroups,
                                    knownSender = cleanedMsgSender
                                )
                                if (colonMatch != null) {
                                    resolvedGroup = colonMatch.first
                                    resolvedSenderFromSplit = colonMatch.second.takeIf { it.isNotBlank() }
                                }
                            }
                        }
                        else -> {
                            if (cleanedMsgSender == null || !isSameNormalizedName(cleanedNotifTitle, cleanedMsgSender)) {
                                resolvedGroup = matchTrackedGroup(cleanedNotifTitle, trackedGroups)
                            }
                        }
                    }
                }
            } else {
                // 1-on-1 chat (or legacy notification without conversationTitle):
                // Check EXTRA_TITLE first; never match cleanedMsgSender if EXTRA_TITLE is a different group/chat title.
                if (cleanedNotifTitle != null) {
                    when {
                        cleanedNotifTitle.contains('@') -> {
                            val atMatch = findAtSplitGroupMatch(cleanedNotifTitle, trackedGroups)
                            if (atMatch != null) {
                                resolvedGroup = atMatch.first
                                resolvedSenderFromSplit = atMatch.second.takeIf { it.isNotBlank() }
                            }
                        }
                        cleanedNotifTitle.contains(':') -> {
                            val exactFull = matchTrackedGroup(cleanedNotifTitle, trackedGroups)
                            if (exactFull != null && !isSameNormalizedName(exactFull, cleanedMsgSender)) {
                                resolvedGroup = exactFull
                            } else {
                                val colonMatch = findColonSplitHeaderMatch(
                                    cleanedTitle = cleanedNotifTitle,
                                    trackedGroups = trackedGroups,
                                    knownSender = cleanedMsgSender
                                )
                                if (colonMatch != null) {
                                    resolvedGroup = colonMatch.first
                                    resolvedSenderFromSplit = colonMatch.second.takeIf { it.isNotBlank() }
                                }
                            }
                        }
                        else -> {
                            resolvedGroup = matchTrackedGroup(cleanedNotifTitle, trackedGroups)
                        }
                    }
                } else if (cleanedMsgSender != null &&
                    !styleMsg.isFromSelf &&
                    !payload.isGroupSummary &&
                    (payload.flags and Notification.FLAG_GROUP_SUMMARY) == 0 &&
                    payload.title.isNullOrBlank() &&
                    payload.conversationTitle.isNullOrBlank() &&
                    payload.styleConversationTitle.isNullOrBlank() &&
                    payload.styleMessages.mapNotNull { it.senderName?.trim()?.lowercase() }.distinct().size <= 1
                ) {
                    resolvedGroup = matchTrackedGroup(cleanedMsgSender, trackedGroups)
                }
            }

            val matchedGroup = resolvedGroup ?: continue

            val rawCandidateSender = (resolvedSenderFromSplit ?: styleMsg.senderName)
                ?.let(::cleanTitle)
                ?.takeIf { it.isNotBlank() }
                ?: payload.title?.let(::cleanTitle)?.takeIf {
                    it.isNotBlank() && !stripMessageCountSuffix(it).equals(cleanTitle(matchedGroup), ignoreCase = true)
                }

            val cleanedSenderFromTitle = resolveSenderFromTitle(rawCandidateSender, matchedGroup, payload.subText)
            val isGroupStyleNotif = payload.isGroupConversation ||
                (explicitConversationTitle != null && !isSameNormalizedName(explicitConversationTitle, cleanedMsgSender))
            val (rawSplitSender, finalMsgText) = maybeSplitSenderFromBody(
                isGroup = isGroupStyleNotif,
                currentSender = cleanedSenderFromTitle,
                matchedGroup = matchedGroup,
                body = messageText
            )

            val isSelfMsg = styleMsg.isFromSelf || isSelfSenderName(rawSplitSender)
            val isFallbackSender = rawSplitSender.isBlank() || isSameNormalizedName(rawSplitSender, matchedGroup)
            val splitSender = when {
                isSelfMsg -> rawSplitSender
                !isGroupStyleNotif -> matchedGroup
                !isFallbackSender -> {
                    lastResolvedIncomingSenderByGroup[matchedGroup] = rawSplitSender
                    rawSplitSender
                }
                else -> lastResolvedIncomingSenderByGroup[matchedGroup] ?: rawSplitSender
            }
            if (isSelfMsg) {
                lastResolvedIncomingSenderByGroup.remove(matchedGroup)
            }
            val hasExactTimestamp = styleMsg.timestamp > 0L
            val rawTimestamp = if (hasExactTimestamp) styleMsg.timestamp else payload.postTime
            val prevGroupTs = lastAssignedTsByGroup[matchedGroup]
            val timestamp = if (prevGroupTs != null && rawTimestamp <= prevGroupTs) {
                prevGroupTs + 1L
            } else {
                rawTimestamp
            }
            lastAssignedTsByGroup[matchedGroup] = timestamp
            val allowSelfDeletedInference = resolvedSenderFromSplit == null || isSameNormalizedName(splitSender, matchedGroup)
            val isHistoricalOrSummaryItem = index < lastIdx ||
                payload.isGroupSummary ||
                (payload.flags and Notification.FLAG_GROUP_SUMMARY) != 0

            buildExtractedCandidate(
                matchedGroup = matchedGroup,
                rawSender = splitSender,
                rawBody = finalMsgText,
                timestamp = timestamp,
                sourcePackage = payload.packageName,
                hasExactTimestamp = hasExactTimestamp,
                isFromSelf = isSelfMsg,
                mediaUri = styleMsg.dataUri,
                mediaMimeType = styleMsg.dataMimeType,
                hasPictureExtra = payload.hasPictureExtra && index == lastIdx,
                allowSelfDeletedInference = allowSelfDeletedInference,
                payload = payload,
                embeddedUrls = styleMsg.embeddedUrls,
                replyToSender = styleMsg.replyToSender,
                replyToText = styleMsg.replyToText
            )?.let { cand ->
                val burstOccKey = "${normalizeGroupKey(cand.groupName)}|${cleanTitle(cand.senderName).lowercase()}|${cand.isFromSelf}|${MessageDeduplicator.normalizeBodyForDedup(cand.messageText).lowercase()}|${cand.timestamp / 60_000L}"
                val occIdx = (occurrenceCountByBurstKey[burstOccKey] ?: 0) + 1
                occurrenceCountByBurstKey[burstOccKey] = occIdx
                results.add(
                    cand.copy(
                        occurrenceIndex = occIdx,
                        isFromRefiredOrSummaryNotification = isHistoricalOrSummaryItem
                    )
                )
            }
        }
        return results
    }

    private fun extractFromStandardExtras(
        payload: NotificationPayload,
        trackedGroups: List<String>
    ): List<ExtractedMessageCandidate> {
        val rawBody = payload.bigText?.takeIf { it.isNotBlank() }
            ?: payload.text?.takeIf { it.isNotBlank() }
            ?: if (payload.hasPictureExtra) "[Image]" else return emptyList()

        val cleanedBody = cleanMessageText(rawBody)
        if (!payload.hasPictureExtra && (cleanedBody.isBlank() || SUMMARY_BODY_REGEX.matches(cleanedBody))) {
            return emptyList()
        }
        val finalCandidateBody = if (cleanedBody.isNotBlank() && !SUMMARY_BODY_REGEX.matches(cleanedBody)) {
            cleanedBody
        } else {
            "[Image]"
        }

        val cleanedConvTitle = (payload.styleConversationTitle?.takeIf { !isGenericAppOrSummaryTitle(it) }
            ?: payload.conversationTitle?.takeIf { !isGenericAppOrSummaryTitle(it) })
            ?.let(::cleanTitle)
            ?.takeIf { it.isNotBlank() }
        val cleanedTitle = payload.title?.let(::cleanTitle)?.takeIf {
            it.isNotBlank() && !isGenericAppOrSummaryTitle(it)
        }

        // Case 1: Explicit conversation title extra is present (group chats) — ALWAYS use it first and never fall back to EXTRA_TITLE
        if (cleanedConvTitle != null) {
            val directGroup = matchTrackedGroup(cleanedConvTitle, trackedGroups)
            val splitGroup = if (directGroup == null) {
                when {
                    cleanedConvTitle.contains('@') -> findAtSplitGroupMatch(cleanedConvTitle, trackedGroups)
                    cleanedConvTitle.contains(':') -> findColonSplitHeaderMatch(cleanedConvTitle, trackedGroups)
                    else -> null
                }
            } else {
                null
            }
            val matchedGroup = directGroup ?: splitGroup?.first ?: return emptyList()
            val sender = splitGroup?.second?.takeIf { it.isNotBlank() }
                ?: resolveSenderFromTitle(cleanedTitle, matchedGroup, payload.subText)
            val (finalSender, finalBody) = maybeSplitSenderFromBody(
                isGroup = true,
                currentSender = sender,
                matchedGroup = matchedGroup,
                body = finalCandidateBody
            )
            return listOfNotNull(
                buildExtractedCandidate(
                    matchedGroup = matchedGroup,
                    rawSender = finalSender,
                    rawBody = finalBody,
                    timestamp = payload.postTime,
                    sourcePackage = payload.packageName,
                    hasExactTimestamp = false,
                    isFromSelf = isSelfSenderName(finalSender),
                    mediaUri = null,
                    mediaMimeType = null,
                    hasPictureExtra = payload.hasPictureExtra,
                    allowSelfDeletedInference = splitGroup == null,
                    payload = payload
                )
            )
        }

        // Case 2: No conversation title extra — fall back to EXTRA_TITLE carefully
        if (cleanedTitle != null) {
            if (cleanedTitle.contains('@')) {
                val atMatches = findAtSplitGroupMatch(cleanedTitle, trackedGroups) ?: return emptyList()
                val (matchedGroup, senderPart) = atMatches
                val rawSender = senderPart.ifBlank { matchedGroup }
                return listOfNotNull(
                    buildExtractedCandidate(
                        matchedGroup = matchedGroup,
                        rawSender = rawSender,
                        rawBody = finalCandidateBody,
                        timestamp = payload.postTime,
                        sourcePackage = payload.packageName,
                        hasExactTimestamp = false,
                        isFromSelf = isSelfSenderName(rawSender),
                        mediaUri = null,
                        mediaMimeType = null,
                        hasPictureExtra = payload.hasPictureExtra,
                        allowSelfDeletedInference = senderPart.isBlank(),
                        payload = payload
                    )
                )
            }

            if (cleanedTitle.contains(':')) {
                val directColonTitleMatch = matchTrackedGroup(cleanedTitle, trackedGroups)
                if (directColonTitleMatch != null) {
                    val shouldSplitBody = payload.isGroupConversation || payload.isGroupSummary
                    val (finalSender, finalBody) = maybeSplitSenderFromBody(
                        isGroup = shouldSplitBody,
                        currentSender = directColonTitleMatch,
                        matchedGroup = directColonTitleMatch,
                        body = finalCandidateBody
                    )
                    return listOfNotNull(
                        buildExtractedCandidate(
                            matchedGroup = directColonTitleMatch,
                            rawSender = finalSender,
                            rawBody = finalBody,
                            timestamp = payload.postTime,
                            sourcePackage = payload.packageName,
                            hasExactTimestamp = false,
                            isFromSelf = isSelfSenderName(finalSender),
                            mediaUri = null,
                            mediaMimeType = null,
                            hasPictureExtra = payload.hasPictureExtra,
                            allowSelfDeletedInference = isSameNormalizedName(finalSender, directColonTitleMatch),
                            payload = payload
                        )
                    )
                }

                val bodySenderHint = if (payload.isGroupConversation) {
                    val colonPos = finalCandidateBody.indexOf(": ")
                    if (colonPos in 1..40) {
                        finalCandidateBody.substring(0, colonPos).trim().takeIf { !it.contains('\n') }
                    } else null
                } else null
                val knownSenderHint = payload.subText?.let(::cleanTitle)?.takeIf { it.isNotBlank() }
                    ?: bodySenderHint
                if (payload.isGroupConversation && knownSenderHint.isNullOrBlank()) {
                    val hasCountInTitle = cleanedTitle.split(':').any { seg ->
                        val s = seg.trim()
                        stripMessageCountSuffix(s) != s
                    }
                    if (!hasCountInTitle) return emptyList()
                }
                val colonMatches = findColonSplitHeaderMatch(
                    cleanedTitle = cleanedTitle,
                    trackedGroups = trackedGroups,
                    knownSender = knownSenderHint
                ) ?: return emptyList()
                val (matchedGroup, senderPart) = colonMatches
                val rawSender = senderPart.ifBlank { matchedGroup }
                return listOfNotNull(
                    buildExtractedCandidate(
                        matchedGroup = matchedGroup,
                        rawSender = rawSender,
                        rawBody = finalCandidateBody,
                        timestamp = payload.postTime,
                        sourcePackage = payload.packageName,
                        hasExactTimestamp = false,
                        isFromSelf = isSelfSenderName(rawSender),
                        mediaUri = null,
                        mediaMimeType = null,
                        hasPictureExtra = payload.hasPictureExtra,
                        allowSelfDeletedInference = senderPart.isBlank(),
                        payload = payload
                    )
                )
            }

            val directMatch = matchTrackedGroup(cleanedTitle, trackedGroups)
            if (directMatch != null) {
                val shouldSplitBody = payload.isGroupConversation || payload.isGroupSummary
                val (finalSender, finalBody) = maybeSplitSenderFromBody(
                    isGroup = shouldSplitBody,
                    currentSender = directMatch,
                    matchedGroup = directMatch,
                    body = finalCandidateBody
                )
                return listOfNotNull(
                    buildExtractedCandidate(
                        matchedGroup = directMatch,
                        rawSender = finalSender,
                        rawBody = finalBody,
                        timestamp = payload.postTime,
                        sourcePackage = payload.packageName,
                        hasExactTimestamp = false,
                        isFromSelf = isSelfSenderName(finalSender),
                        mediaUri = null,
                        mediaMimeType = null,
                        hasPictureExtra = payload.hasPictureExtra,
                        allowSelfDeletedInference = isSameNormalizedName(finalSender, directMatch),
                        payload = payload
                    )
                )
            }

            // Missed/incoming call notifications are strictly ignored to prevent noise & misrouting.
        }

        return emptyList()
    }

    private fun extractFromTextLines(
        payload: NotificationPayload,
        trackedGroups: List<String>
    ): List<ExtractedMessageCandidate> {
        val explicitConvTitle = payload.styleConversationTitle?.takeIf { !isGenericAppOrSummaryTitle(it) }
            ?: payload.conversationTitle?.takeIf { !isGenericAppOrSummaryTitle(it) }

        val convGroup = if (explicitConvTitle != null) {
            matchTrackedGroup(explicitConvTitle, trackedGroups)
                ?: findColonSplitHeaderMatch(cleanTitle(explicitConvTitle), trackedGroups)?.first
                ?: findAtSplitGroupMatch(cleanTitle(explicitConvTitle), trackedGroups)?.first
                ?: return emptyList()
        } else {
            val cleanedTitle = payload.title?.let(::cleanTitle)?.takeIf {
                it.isNotBlank() && !isGenericAppOrSummaryTitle(it)
            } ?: return emptyList()
            when {
                cleanedTitle.contains('@') -> findAtSplitGroupMatch(cleanedTitle, trackedGroups)?.first
                cleanedTitle.contains(':') -> matchTrackedGroup(cleanedTitle, trackedGroups)
                    ?: findColonSplitHeaderMatch(cleanedTitle, trackedGroups)?.first
                else -> matchTrackedGroup(cleanedTitle, trackedGroups)
            } ?: return emptyList()
        }

        val results = mutableListOf<ExtractedMessageCandidate>()
        val occurrenceCountByBurstKey = HashMap<String, Int>()
        for ((idx, rawLine) in payload.textLines.withIndex()) {
            val cleanedLine = cleanMessageText(rawLine)
            if (cleanedLine.isBlank() || SUMMARY_BODY_REGEX.matches(cleanedLine)) continue

            val (sender, body) = maybeSplitSenderFromBody(
                isGroup = payload.isGroupConversation || payload.isGroupSummary,
                currentSender = convGroup,
                matchedGroup = convGroup,
                body = cleanedLine
            )
            val matchedGroup = convGroup

            if (body.isBlank() || SUMMARY_BODY_REGEX.matches(body)) continue
            val isSelf = isSelfSenderName(sender)
            val resolvedRawSender = if (isSelf) formatSelfSender(sender, payload.styleUserName) else sender

            buildExtractedCandidate(
                matchedGroup = matchedGroup,
                rawSender = resolvedRawSender,
                rawBody = body,
                timestamp = payload.postTime + idx,
                sourcePackage = payload.packageName,
                hasExactTimestamp = false,
                isFromSelf = isSelf,
                mediaUri = null,
                mediaMimeType = null,
                hasPictureExtra = false,
                allowSelfDeletedInference = isSameNormalizedName(sender, matchedGroup),
                payload = payload
            )?.let { cand ->
                val burstOccKey = "${normalizeGroupKey(cand.groupName)}|${cleanTitle(cand.senderName).lowercase()}|${cand.isFromSelf}|${MessageDeduplicator.normalizeBodyForDedup(cand.messageText).lowercase()}|${cand.timestamp / 60_000L}"
                val occIdx = (occurrenceCountByBurstKey[burstOccKey] ?: 0) + 1
                occurrenceCountByBurstKey[burstOccKey] = occIdx
                results.add(
                    cand.copy(
                        occurrenceIndex = occIdx,
                        isFromRefiredOrSummaryNotification = true
                    )
                )
            }
        }
        return results
    }

    private fun resolveSenderFromTitle(
        cleanedTitle: String?,
        matchedGroup: String,
        subText: String?
    ): String {
        if (cleanedTitle.isNullOrBlank()) {
            return subText?.let(::cleanSenderName)?.takeIf { it.isNotBlank() } ?: matchedGroup
        }
        if (isSameNormalizedName(cleanedTitle, matchedGroup)) {
            return matchedGroup
        }
        val atIndex = cleanedTitle.indexOf('@')
        if (atIndex > 0) {
            val left = cleanSenderName(cleanedTitle.substring(0, atIndex))
            val right = stripMessageCountSuffix(cleanedTitle.substring(atIndex + 1).trim())
            if (isSameNormalizedName(right, matchedGroup) && left.isNotBlank()) {
                return left
            }
        }
        val colonIndex = cleanedTitle.indexOf(':')
        if (colonIndex > 0) {
            val left = stripMessageCountSuffix(cleanSenderName(cleanedTitle.substring(0, colonIndex)))
            val right = stripMessageCountSuffix(cleanSenderName(cleanedTitle.substring(colonIndex + 1)))
            if (isSameNormalizedName(cleanedTitle.substring(0, colonIndex).trim(), matchedGroup) && right.isNotBlank()) {
                return right
            }
            if (isSameNormalizedName(cleanedTitle.substring(colonIndex + 1).trim(), matchedGroup) && left.isNotBlank()) {
                return left
            }
        }
        return cleanSenderName(cleanedTitle).ifBlank { cleanedTitle }
    }

    private val GROUP_BODY_SENDER_COLON_REGEX = Regex("^([^:\\n]{1,55}?)\\s*:\\s+(.+)$", RegexOption.DOT_MATCHES_ALL)

    private fun maybeSplitSenderFromBody(
        isGroup: Boolean,
        currentSender: String,
        matchedGroup: String,
        body: String
    ): Pair<String, String> {
        val currentIsFallback = currentSender.isBlank() ||
            currentSender.equals(matchedGroup, ignoreCase = true) ||
            isSameNormalizedName(currentSender, matchedGroup)
        if (!isGroup || !currentIsFallback) {
            return currentSender to body
        }
        val cleanBody = cleanBiDi(body).trim()
        if (parseReactionNotification(cleanBody) != null ||
            extractEditedNotificationText(cleanBody).first ||
            isVotedInPollNotification(cleanBody) ||
            POLL_PREFIX_REGEX.containsMatchIn(cleanBody)
        ) {
            return currentSender to body
        }
        val colonMatch = GROUP_BODY_SENDER_COLON_REGEX.matchEntire(cleanBody)
        if (colonMatch != null) {
            val rawLeft = colonMatch.groupValues[1].trim()
            val remainingBody = colonMatch.groupValues[2].trim()
            val candidateSender = cleanSenderName(rawLeft)
            if (candidateSender.isNotBlank() &&
                remainingBody.isNotBlank() &&
                !candidateSender.contains('\n') &&
                !rawLeft.startsWith("http", ignoreCase = true) &&
                !isLocationSignalText("$rawLeft: $remainingBody")
            ) {
                return candidateSender to remainingBody
            }
        }
        return currentSender to body
    }

    /**
     * Parses header titles containing ':' ("Group: Sender" or "Sender: Group"),
     * never matching on the sender name alone.
     */
    private fun findColonSplitHeaderMatch(
        cleanedTitle: String,
        trackedGroups: List<String>,
        knownSender: String? = null
    ): Pair<String, String>? {
        var idx = cleanedTitle.lastIndexOf(':')
        while (idx > 0) {
            val leftRaw = cleanedTitle.substring(0, idx).trim()
            val rightRaw = cleanedTitle.substring(idx + 1).trim()
            val leftHasCount = stripMessageCountSuffix(leftRaw) != leftRaw
            val rightHasCount = stripMessageCountSuffix(rightRaw) != rightRaw

            when {
                // Message count suffix "(2 messages)" only ever attaches to the group title, never the sender
                leftHasCount && !rightHasCount -> {
                    if (!isSameNormalizedName(leftRaw, knownSender)) {
                        matchTrackedGroup(leftRaw, trackedGroups)?.let { return it to rightRaw }
                    }
                }
                rightHasCount && !leftHasCount -> {
                    if (!isSameNormalizedName(rightRaw, knownSender)) {
                        matchTrackedGroup(rightRaw, trackedGroups)?.let { return it to leftRaw }
                    }
                }
                !knownSender.isNullOrBlank() -> {
                    val leftIsSender = isSameNormalizedName(leftRaw, knownSender)
                    val rightIsSender = isSameNormalizedName(rightRaw, knownSender)
                    when {
                        leftIsSender && !rightIsSender -> {
                            // "Sender: Group"
                            matchTrackedGroup(rightRaw, trackedGroups)?.let { return it to leftRaw }
                        }
                        rightIsSender && !leftIsSender -> {
                            // "Group: Sender"
                            matchTrackedGroup(leftRaw, trackedGroups)?.let { return it to rightRaw }
                        }
                        !leftIsSender && !rightIsSender -> {
                            if (isStandalonePhoneNumberGhost(knownSender)) {
                                matchTrackedGroup(leftRaw, trackedGroups)?.let { return it to rightRaw }
                                matchTrackedGroup(rightRaw, trackedGroups)?.let { return it to leftRaw }
                            }
                        }
                    }
                }
                else -> {
                    // Check "Group: Sender" first, then "Sender: Group"
                    matchTrackedGroup(leftRaw, trackedGroups)?.let { return it to rightRaw }
                    matchTrackedGroup(rightRaw, trackedGroups)?.let { return it to leftRaw }
                }
            }
            idx = cleanedTitle.lastIndexOf(':', idx - 1)
        }
        return null
    }

    /**
     * Used only for InboxStyle summary textLines ("Group: Message" or "Group: Sender: Message").
     */
    private fun findColonSplitGroupMatch(
        cleanedTitle: String,
        trackedGroups: List<String>
    ): Pair<String, String>? {
        var idx = cleanedTitle.lastIndexOf(':')
        while (idx > 0) {
            val left = cleanedTitle.substring(0, idx).trim()
            val right = cleanedTitle.substring(idx + 1).trim()
            val matched = matchTrackedGroup(left, trackedGroups)
            if (matched != null) {
                return matched to right
            }
            idx = cleanedTitle.lastIndexOf(':', idx - 1)
        }
        return null
    }

    /**
     * Supports WhatsApp "Sender @ Group Name" notification titles.
     */
    private fun findAtSplitGroupMatch(
        cleanedTitle: String,
        trackedGroups: List<String>
    ): Pair<String, String>? {
        var idx = cleanedTitle.indexOf('@')
        while (idx > 0) {
            val left = cleanedTitle.substring(0, idx).trim()
            val right = cleanedTitle.substring(idx + 1).trim()
            val matched = matchTrackedGroup(right, trackedGroups)
            if (matched != null) {
                return matched to left
            }
            idx = cleanedTitle.indexOf('@', idx + 1)
        }
        return null
    }

    /**
     * Supports InboxStyle lines formatted like "Sender @ Group Name: Message".
     */
    private fun findAtLineSplitMatch(
        cleanedLine: String,
        trackedGroups: List<String>
    ): Pair<String, String>? {
        val colonIdx = cleanedLine.indexOf(": ")
        if (colonIdx <= 0) return null
        val prefix = cleanedLine.substring(0, colonIdx).trim()
        val body = cleanedLine.substring(colonIdx + 2).trim()
        val atMatch = findAtSplitGroupMatch(prefix, trackedGroups) ?: return null
        val (matchedGroup, sender) = atMatch
        val combinedRest = if (sender.isNotBlank()) "$sender: $body" else body
        return matchedGroup to combinedRest
    }
    private val LEADING_TILDE_SENDER_REGEX = Regex("^(?:~+\\s*)+")
    // Matches international (+972 50-000-0102 / 00972500000102) even when concatenated directly
    // to a push name without whitespace (e.g. "Member Beta+972 50-000-0102"), plus local 05X numbers.
    private val INLINE_SENDER_PHONE_REGEX = Regex(
        "(?:~?\\s*\\+\\d{1,3}[\\s\\-()]*(?:\\d[\\s\\-()]*){6,13}|(?<![\\p{L}\\d])~?00\\d{1,3}[\\s\\-()]*(?:\\d[\\s\\-()]*){6,13}(?!\\d)|(?<![\\p{L}\\d])~?05\\d[\\s\\-.()]*\\d{3}[\\s\\-.()]*\\d{4}(?!\\d))"
    )
    private val LOG_PHONE_REDACTION_REGEX = Regex(
        "(?:\\+\\d{1,3}[\\s\\-()]*(?:\\d[\\s\\-()]*){6,13}|(?<!\\d)05\\d[\\s\\-.]?\\d{3}[\\s\\-.]?\\d{4}(?!\\d))"
    )
    private val LOG_EMAIL_REDACTION_REGEX = Regex(
        "[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"
    )
    private const val MAX_OBSERVED_PHONE_ALIASES = 1_000
    private const val MAX_OBSERVED_ALIAS_GROUPS = 200
    private const val MAX_OBSERVED_PHONE_ALIASES_PER_GROUP = 400
    private val observedPhoneAliases = ConcurrentHashMap<String, String>()
    private val observedPhoneAliasesByGroup = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()

    internal fun observedAliasCountsForTest(): Pair<Int, Int> =
        observedPhoneAliases.size to observedPhoneAliasesByGroup.size

    fun normalizePhoneKey(
        rawPhone: String?,
        defaultCountryDialCode: String? = com.veltz_org.wadrivesync.data.html.HtmlGenerator.defaultRegionalDialCode()
    ): String? {
        if (rawPhone.isNullOrBlank()) return null
        val cleaned = cleanBiDi(rawPhone).trim().trimStart('~', '@').trim()
        if (!cleaned.startsWith("+") && !isStandalonePhoneNumberGhost(cleaned)) return null
        var digits = cleaned.filter { it.isDigit() }
        if (digits.length !in 7..15) return null
        if (digits.startsWith("00") && digits.length >= 10) {
            digits = digits.drop(2)
        }
        // Unify Israeli trunk-0 format: +972 (0)50-000-0102 -> 972500000102
        if (digits.startsWith("9720") && digits.length in 12..13) {
            digits = "972" + digits.drop(4)
        }
        // Unify local Israeli mobile (05X-XXX-XXXX) and landline (0X-XXX-XXXX) with +972 E.164
        if (digits.startsWith("05") && digits.length == 10) {
            digits = "972" + digits.drop(1)
        } else if (defaultCountryDialCode == "972" && digits.startsWith("0") && digits.length == 9) {
            digits = "972" + digits.drop(1)
        }
        return digits.takeIf { it.length in 7..15 }
    }

    private fun aliasScopeKey(groupName: String?): String? {
        val raw = groupName?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return normalizeGroupKey(raw).ifBlank { raw.lowercase(Locale.ROOT) }
    }

    fun registerObservedSenderAlias(rawPhone: String?, displayName: String?, groupName: String? = null) {
        val phoneKey = normalizePhoneKey(rawPhone) ?: return
        val rawCleaned = cleanTitle(displayName.orEmpty())
        val hadTildePrefix = LEADING_TILDE_SENDER_REGEX.containsMatchIn(rawCleaned)
        val cleanDisplay = rawCleaned
            .replace(LEADING_TILDE_SENDER_REGEX, "")
            .replace(INLINE_SENDER_PHONE_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim('-', '·', '•', ':', ',', ' ')
        if (cleanDisplay.isBlank() || isStandalonePhoneNumberGhost(cleanDisplay) || isSelfSenderName(cleanDisplay)) return
        if (cleanDisplay.any { it.isLetter() }) {
            val formatted = if (hadTildePrefix) "~ $cleanDisplay" else cleanDisplay
            val groupKey = aliasScopeKey(groupName)
            if (groupKey != null) {
                if (observedPhoneAliasesByGroup.size >= MAX_OBSERVED_ALIAS_GROUPS &&
                    !observedPhoneAliasesByGroup.containsKey(groupKey)
                ) {
                    val evictKey = observedPhoneAliasesByGroup.keys().takeIf { it.hasMoreElements() }?.nextElement()
                    if (evictKey != null) observedPhoneAliasesByGroup.remove(evictKey)
                }
                val groupMap = observedPhoneAliasesByGroup.computeIfAbsent(groupKey) { ConcurrentHashMap() }
                if (groupMap.size >= MAX_OBSERVED_PHONE_ALIASES_PER_GROUP && !groupMap.containsKey(phoneKey)) {
                    val evictPhone = groupMap.keys().takeIf { it.hasMoreElements() }?.nextElement()
                    if (evictPhone != null) groupMap.remove(evictPhone)
                }
                groupMap[phoneKey] = formatted
            } else {
                if (observedPhoneAliases.size >= MAX_OBSERVED_PHONE_ALIASES && !observedPhoneAliases.containsKey(phoneKey)) {
                    val evictPhone = observedPhoneAliases.keys().takeIf { it.hasMoreElements() }?.nextElement()
                    if (evictPhone != null) observedPhoneAliases.remove(evictPhone)
                }
                observedPhoneAliases[phoneKey] = formatted
            }
        }
    }

    fun resolveObservedSenderAlias(rawSender: String, groupName: String? = null): String? {
        val phoneKey = normalizePhoneKey(rawSender) ?: return null
        val groupKey = aliasScopeKey(groupName)
        if (groupKey != null) {
            // Strictly scope group aliases so a participant alias from one group never leaks across groups.
            return observedPhoneAliasesByGroup[groupKey]?.get(phoneKey)
                ?: observedPhoneAliases[phoneKey]
        }
        return observedPhoneAliases[phoneKey]
    }

    fun clearObservedSenderAliases() {
        observedPhoneAliases.clear()
        observedPhoneAliasesByGroup.clear()
    }

    fun redactPhoneNumbersForLog(raw: String): String {
        if (raw.isBlank()) return raw
        return raw.replace(LOG_PHONE_REDACTION_REGEX, "[redacted-phone]")
    }

    private val LOG_TOKEN_REDACTION_REGEX = Regex("(?:gh[pou]_[A-Za-z0-9_]{12,}|github_pat_[A-Za-z0-9_]{12,}|AIza[0-9A-Za-z_-]{20,}|Bearer\\s+[A-Za-z0-9._-]{12,})")
    private val LOG_APPS_SCRIPT_EXEC_URL_REDACTION_REGEX = Regex("""https?://script\.google\.com/macros/(?:u/\d+/)?s/[A-Za-z0-9_-]+(?:/(?:exec|dev))?[^\s"']*""", RegexOption.IGNORE_CASE)
    private val LOG_DRIVE_ID_URL_REDACTION_REGEX = Regex("""(/(?:d|folders)/|[?&]id=)[A-Za-z0-9_-]{18,}""")
    private val LOG_LOCAL_PATH_REDACTION_REGEX = Regex("""(?:/storage/emulated/\d+/[^\s"']+|/data/(?:user|data)/[^\s"']+|content://[^\s"']+)""")
    private val LOG_SECRET_KV_REDACTION_REGEX = Regex("""(?i)\b(password|passwd|secret|api[_-]?key|oauth[_-]?token|keystore[_-]?password)\s*([=:])\s*\S+""")

    fun redactSensitiveForLog(raw: String): String {
        if (raw.isBlank()) return raw
        return redactPhoneNumbersForLog(raw)
            .replace(LOG_EMAIL_REDACTION_REGEX, "[redacted-email]")
            .replace(LOG_TOKEN_REDACTION_REGEX, "[redacted-token]")
            .replace(LOG_APPS_SCRIPT_EXEC_URL_REDACTION_REGEX, "[redacted-webapp-url]")
            .replace(LOG_DRIVE_ID_URL_REDACTION_REGEX, "$1[redacted-id]")
            .replace(LOG_LOCAL_PATH_REDACTION_REGEX, "[redacted-path]")
            .replace(LOG_SECRET_KV_REDACTION_REGEX, "$1$2••••")
    }

    fun cleanSenderName(raw: String): String = cleanSenderName(raw, null)

    fun cleanSenderName(raw: String, groupName: String?): String {
        val base = cleanTitle(raw)
        if (base.isBlank()) return base
        val hadTildePrefix = LEADING_TILDE_SENDER_REGEX.containsMatchIn(base)
        if (isStandalonePhoneNumberGhost(base)) {
            val resolved = resolveObservedSenderAlias(base, groupName)
            if (resolved != null) {
                return if (hadTildePrefix && !LEADING_TILDE_SENDER_REGEX.containsMatchIn(resolved)) {
                    "~ $resolved"
                } else {
                    resolved
                }
            }
            if (hadTildePrefix) {
                val innerPhone = base.replace(LEADING_TILDE_SENDER_REGEX, "").trim()
                return if (innerPhone.isNotBlank()) "~ $innerPhone" else base
            }
            return base
        }
        var working = base.replace(LEADING_TILDE_SENDER_REGEX, "").trim()
        val matchedInlinePhone = INLINE_SENDER_PHONE_REGEX.find(working)?.value
        val containsInlineTildeAfterStrip = base.contains('~') && !hadTildePrefix
        val withoutPhone = working.replace(INLINE_SENDER_PHONE_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        val hasTildeInRemainder = hadTildePrefix ||
            (containsInlineTildeAfterStrip && LEADING_TILDE_SENDER_REGEX.containsMatchIn(withoutPhone))
        val stripped = withoutPhone
            .replace(LEADING_TILDE_SENDER_REGEX, "")
            .trim('-', '·', '•', ':', ',')
            .trim()
        return if (stripped.any { it.isLetter() }) {
            val result = if (isSelfSenderName(stripped)) {
                stripped
            } else if (hasTildeInRemainder) {
                "~ $stripped"
            } else {
                stripped
            }
            if (!matchedInlinePhone.isNullOrBlank() && !isSelfSenderName(stripped)) {
                registerObservedSenderAlias(matchedInlinePhone, result, groupName)
            }
            result
        } else {
            if (hadTildePrefix) {
                "~ ${base.replace(LEADING_TILDE_SENDER_REGEX, "").trim()}"
            } else {
                base
            }
        }
    }
}

object MessageDeduplicator {

    const val DEDUP_WINDOW_MS = 15 * 60_000L
    const val CROSS_DATE_DEDUP_WINDOW_MS = 7L * 24 * 60 * 60_000L
    const val ALBUM_BURST_WINDOW_MS = 45_000L
    const val ALBUM_CAPTION_WINDOW_MS = 20_000L
    const val ALBUM_INLINE_CAPTION_WINDOW_MS = 5_000L
    const val ALBUM_REVERSE_RACE_WINDOW_MS = 1_500L
    const val ALBUM_CAPTIONED_DUP_WINDOW_MS = 90_000L
    const val REACTION_MATCH_WINDOW_MS = 7L * 24 * 60 * 60_000L
    const val DELETED_FALLBACK_WINDOW_MS = 5 * 60_000L
    internal const val MAX_NON_EXACT_TIMESTAMP_IDS = 3_000
    internal const val MAX_EVENT_TARGET_CACHE_SIZE = 2_000
    internal const val MAX_SLIDING_WINDOW_CACHE_SIZE = 2_000
    private val nonExactTimestampIds: MutableSet<String> = java.util.Collections.newSetFromMap(
        java.util.Collections.synchronizedMap(
            object : LinkedHashMap<String, Boolean>(256, 0.75f, false) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean {
                    return size > MAX_NON_EXACT_TIMESTAMP_IDS
                }
            }
        )
    )
    private val deleteEventTargetIdsByKey: MutableMap<String, String> = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(256, 0.75f, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean {
                return size > MAX_EVENT_TARGET_CACHE_SIZE
            }
        }
    )
    private val reactionEventTargetIdsByKey: MutableMap<String, String> = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(256, 0.75f, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean {
                return size > MAX_EVENT_TARGET_CACHE_SIZE
            }
        }
    )
    private val slidingWindowCache = object : LinkedHashMap<String, Long>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean {
            return size > MAX_SLIDING_WINDOW_CACHE_SIZE
        }
    }

    internal fun cacheSizesForTest(): Map<String, Int> = mapOf(
        "nonExactTimestampIds" to nonExactTimestampIds.size,
        "deleteEventTargetIdsByKey" to deleteEventTargetIdsByKey.size,
        "reactionEventTargetIdsByKey" to reactionEventTargetIdsByKey.size,
        "slidingWindowCache" to synchronized(slidingWindowCache) { slidingWindowCache.size }
    )

    internal fun clearRuntimeCachesForTest() {
        nonExactTimestampIds.clear()
        deleteEventTargetIdsByKey.clear()
        reactionEventTargetIdsByKey.clear()
        synchronized(slidingWindowCache) { slidingWindowCache.clear() }
    }
    private val hhMmFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
    private val dayFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)

    private val LEADING_MEDIA_ICON_REGEX = Regex("^(?:📄|📎|📑|📁|📷|📸|🎥|📹|🎤|🎙️?|🎵|🖼(?:️)?)\\s*")
    private val TRAILING_PAGE_META_REGEX = Regex("\\s*\\(\\s*\\d+\\s+(?:page|pages|עמוד|עמודים)(?:\\s*[,•·-]\\s*[^)]*)?\\s*\\)", RegexOption.IGNORE_CASE)
    private val TRAILING_SIZE_META_REGEX = Regex("\\s*\\(\\s*\\d+(?:[.,]\\d+)?\\s*(?:bytes?|B|KB|MB|GB|בייטים|ק\"ב|מ\"ב)(?:\\s*[,•·-]\\s*[^)]*)?\\s*\\)", RegexOption.IGNORE_CASE)
    private val BULLET_DOC_META_REGEX = Regex(
        "(?:\\s*[•·]\\s*|\\R+)(?:\\d+\\s+(?:page|pages|עמוד|עמודים)|\\d+(?:[.,]\\d+)?\\s*(?:bytes?|B|KB|MB|GB|בייטים|ק\"ב|מ\"ב)|Not yet downloaded on phone|PDF|DOCX?|XLSX?|PPTX?|TXT|CSV|RTF|ODT|ODS|ODP|MD|PAGES|NUMBERS|KEY|EPUB|ZIP|RAR|7Z|TAR|GZ|TGZ|BZ2|XZ|JSON|XML|HTML?|PY|JS|APK|MP3|M4A|AAC|OGG|OPUS|WAV|MP4|MOV|MKV|WEBM|3GP|WEBP|HEIC).*$",
        RegexOption.IGNORE_CASE
    )
    private val MULTI_WHITESPACE_REGEX = Regex("\\s+")
    private val PLACEHOLDER_EMOJI_STRIP_REGEX = Regex("[\\uD83C-\\uDBFF\\uDC00-\\uDFFF\\u2600-\\u27BF\\uFE0F]")
    private val PLACEHOLDER_DURATION_ONLY_REGEX = Regex("^\\d{1,2}:\\d{2}(?::\\d{2})?$")
    private val PLACEHOLDER_TRAILING_DURATION_REGEX = Regex("\\s*\\(?\\b\\d{1,2}:\\d{2}(?::\\d{2})?\\b\\)?\\s*$")
    private val PLACEHOLDER_MULTI_PHOTOS_REGEX = Regex(
        "^(?:sent\\s+|שלח(?:ה|ת)?\\s+|נשלח(?:ו|ה)?\\s+)?\\d+\\s+(?:photos?|images?|pictures?|תמונות)(?:\\s*\\(\\d+\\))?$",
        RegexOption.IGNORE_CASE
    )
    private val PLACEHOLDER_MULTI_VIDEOS_REGEX = Regex(
        "^(?:sent\\s+|שלח(?:ה|ת)?\\s+|נשלח(?:ו|ה)?\\s+)?\\d+\\s+(?:videos?|סרטונים)(?:\\s*\\(\\d+\\))?$",
        RegexOption.IGNORE_CASE
    )
    private val LOC_DEDUP_ICON_STRIP_REGEX = Regex(
        "(?:📍|📌|📷|📸|🎥|📹|🖼(?:️)?|&#128205;|&#x1f4cd;)[\\uFE0E\\uFE0F]*",
        RegexOption.IGNORE_CASE
    )
    private val LOC_DEDUP_LABEL_PREFIX_REGEX = Regex(
        "^(?:location|live location|current location|pinned location|shared location|מיקום(?:\\s+חי)?|מיקום\\s+משותף)\\s*[:\\-–]?\\s*",
        RegexOption.IGNORE_CASE
    )
    private val LOC_DEDUP_PUNCT_REGEX = Regex("[·•,|/\\-–—()\\[\\]'\".:?!\\u2026\\r\\n]+")
    private val LOC_LEAD_ICON_STRIP_REGEX = Regex("(?:📍|📌|📷|📸|🎥|📹|🖼(?:️)?)[\\uFE0E\\uFE0F]*")
    private val LOC_STREET_NUMBER_REGEX = Regex("\\b\\d{1,5}\\b")
    private val LOC_STRAY_MEDIA_PREFIX_REGEX = Regex("^(?:📷|📸|🎥|📹|🖼(?:️)?)[\\uFE0E\\uFE0F\\s]+")
    private val CONTACT_CARD_LABEL_DOT_PREFIX_REGEX = Regex(
        """^(?:contact|contacts|contact\s*card|איש\s*קשר|אנשי\s*קשר)\s*·\s*""",
        RegexOption.IGNORE_CASE
    )
    private val QUOTE_SUFFIX_NEWLINE_NORM_REGEX = Regex("\\s*\\R+\\s*")

    fun normalizeBodyForDedup(rawText: String): String {
        val cleaned = NotificationParser.cleanBiDi(rawText)
        if (cleaned.isBlank()) return ""
        var needsRegex = false
        var prevSpace = false
        for (i in 0 until cleaned.length) {
            val ch = cleaned[i]
            if (ch.code >= 0x80 || ch == '(' || ch == '\n' || ch == '\r' || ch == '\t') {
                needsRegex = true
                break
            }
            if (ch == ' ') {
                if (prevSpace) {
                    needsRegex = true
                    break
                }
                prevSpace = true
            } else {
                prevSpace = false
            }
        }
        if (!needsRegex) return cleaned
        return cleaned
            .replace(LEADING_MEDIA_ICON_REGEX, "")
            .replace(BULLET_DOC_META_REGEX, "")
            .replace(TRAILING_PAGE_META_REGEX, "")
            .replace(TRAILING_SIZE_META_REGEX, "")
            .replace(MULTI_WHITESPACE_REGEX, " ")
            .trim()
    }

    fun normalizeDedupKey(groupName: String, senderName: String, messageText: String): String {
        val g = NotificationParser.normalizeGroupKey(groupName)
            .ifBlank { NotificationParser.cleanBiDi(groupName).lowercase() }
        val s = NotificationParser.cleanBiDi(senderName).replace(MULTI_WHITESPACE_REGEX, " ").lowercase()
        val t = normalizeBodyForDedup(messageText).lowercase()
        return "$g|$s|$t"
    }

    private fun isSameCalendarDayAndMinute(
        tsA: Long,
        tsB: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Boolean {
        val zA = Instant.ofEpochMilli(tsA).atZone(zoneId)
        val zB = Instant.ofEpochMilli(tsB).atZone(zoneId)
        return zA.format(dayFormatter) == zB.format(dayFormatter) &&
            zA.format(hhMmFormatter) == zB.format(hhMmFormatter)
    }

    private fun isWithinDedupTimeWindow(
        tsA: Long,
        tsB: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Boolean {
        return abs(tsA - tsB) <= DEDUP_WINDOW_MS || isSameCalendarDayAndMinute(tsA, tsB, zoneId)
    }

    private fun isSameNormalizedGroup(groupA: String, groupB: String): Boolean {
        val aClean = NotificationParser.cleanBiDi(groupA)
        val bClean = NotificationParser.cleanBiDi(groupB)
        if (aClean.equals(bClean, ignoreCase = true)) return true
        val aNorm = NotificationParser.normalizeGroupKey(aClean)
        val bNorm = NotificationParser.normalizeGroupKey(bClean)
        return aNorm.isNotBlank() && aNorm == bNorm
    }

    private fun normalizeSenderForDedup(sender: String): String {
        val cleaned = NotificationParser.cleanBiDi(sender)
            .replace(MULTI_WHITESPACE_REGEX, " ")
            .trim()
            .trimStart('~', '@')
            .trimEnd(':')
            .trim()
        val lower = cleaned.lowercase()
        return if (lower in setOf("you", "me", "את/ה", "אתה", "את", "אני")) {
            "you"
        } else {
            lower
        }
    }

    private fun isSameNormalizedSender(senderA: String, senderB: String): Boolean {
        val a = normalizeSenderForDedup(senderA)
        val b = normalizeSenderForDedup(senderB)
        return a.isNotEmpty() && a == b
    }

    private fun isCompatibleSenderOrGroupFallback(
        groupName: String,
        senderA: String,
        senderB: String,
        attsA: List<MediaAttachment>,
        attsB: List<MediaAttachment>
    ): Boolean {
        if (isSameNormalizedSender(senderA, senderB)) return true
        // Standalone media scanner sets senderName = groupName for incoming files; allow merging with the real sender's media bubble
        // ONLY when neither side is "You" (otherwise in 1-on-1 chats like "Mom", incoming "Mom" would collide with outgoing "You"!).
        if (attsA.isNotEmpty() || attsB.isNotEmpty()) {
            if (hasSharedMediaFileOrHash(attsA, attsB)) return true
            val eitherSelf = isSelfSenderLabel(senderA) || isSelfSenderLabel(senderB)
            if (!eitherSelf) {
                val aIsGroup = isSameNormalizedGroup(senderA, groupName)
                val bIsGroup = isSameNormalizedGroup(senderB, groupName)
                if (aIsGroup || bIsGroup) return true
            }
        }
        return false
    }

    private fun hasSharedMediaFileOrHash(
        attsA: List<MediaAttachment>,
        attsB: List<MediaAttachment>
    ): Boolean {
        if (attsA.isEmpty() || attsB.isEmpty()) return false
        val namesA = attsA.mapNotNull { it.fileName.trim().lowercase().takeIf(String::isNotEmpty) }.toSet()
        val namesB = attsB.mapNotNull { it.fileName.trim().lowercase().takeIf(String::isNotEmpty) }.toSet()
        if (namesA.isNotEmpty() && namesA.intersect(namesB).isNotEmpty()) {
            return true
        }
        val thumbsA = attsA.mapNotNull { it.thumbnailDataUri?.takeIf(String::isNotBlank) }.toSet()
        val thumbsB = attsB.mapNotNull { it.thumbnailDataUri?.takeIf(String::isNotBlank) }.toSet()
        return thumbsA.isNotEmpty() && thumbsA.intersect(thumbsB).isNotEmpty()
    }

    private fun inferPlaceholderCategory(rawText: String): com.veltz_org.wadrivesync.data.model.MediaCategory? {
        val rawCleaned = NotificationParser.cleanBiDi(rawText)
            .replace(PLACEHOLDER_EMOJI_STRIP_REGEX, " ")
            .replace(MULTI_WHITESPACE_REGEX, " ")
            .trim()
            .trim('[', ']', '(', ')', '•', '-', ':')
            .trim()
            .lowercase()
        if (rawCleaned.isEmpty()) return null
        if (PLACEHOLDER_DURATION_ONLY_REGEX.matches(rawCleaned)) {
            return com.veltz_org.wadrivesync.data.model.MediaCategory.VOICEMAILS
        }
        val cleaned = rawCleaned
            .replace(PLACEHOLDER_TRAILING_DURATION_REGEX, "")
            .trim()
            .ifEmpty { rawCleaned }
        if (PLACEHOLDER_MULTI_PHOTOS_REGEX.matches(cleaned)) {
            return com.veltz_org.wadrivesync.data.model.MediaCategory.IMAGES
        }
        if (PLACEHOLDER_MULTI_VIDEOS_REGEX.matches(cleaned)) {
            return com.veltz_org.wadrivesync.data.model.MediaCategory.VIDEOS
        }
        return when (cleaned) {
            "photo", "photos", "image", "images", "picture", "pictures", "sent a photo", "sent an image", "sent a picture",
            "photo omitted", "image omitted", "תמונה", "תמונות", "נשלחה תמונה" ->
                com.veltz_org.wadrivesync.data.model.MediaCategory.IMAGES
            "video", "videos", "gif", "sent a video", "sent a gif", "video message", "sent a video message",
            "video omitted", "gif omitted", "סרטון", "סרטונים", "נשלח סרטון" ->
                com.veltz_org.wadrivesync.data.model.MediaCategory.VIDEOS
            "voicemail", "voice message", "voice note", "sent a voice message",
            "audio omitted", "הודעה קולית", "נשלחה הודעה קולית" ->
                com.veltz_org.wadrivesync.data.model.MediaCategory.VOICEMAILS
            "audio", "sent audio", "שמע" ->
                com.veltz_org.wadrivesync.data.model.MediaCategory.AUDIO
            "document", "file", "pdf", "sent a document", "sent a file",
            "document omitted", "קובץ", "נשלח קובץ", "מסמך" ->
                com.veltz_org.wadrivesync.data.model.MediaCategory.DOCUMENTS
            "sticker", "sent a sticker", "sticker omitted", "מדבקה", "סטיקר" ->
                com.veltz_org.wadrivesync.data.model.MediaCategory.STICKERS
            else -> null
        }
    }

    data class MergeResult(
        val mergedExisting: List<CapturedMessage>,
        val newlyInserted: List<CapturedMessage>,
        val changedExistingCount: Int,
        val matchedCandidatesByMsgId: Map<String, List<ExtractedMessageCandidate>> = emptyMap()
    )

    private fun isSelfSenderLabel(sender: String): Boolean =
        normalizeSenderForDedup(sender) == "you"

    private fun hasEllipsisSuffix(normalizedText: String): Boolean =
        normalizedText.endsWith("…") || normalizedText.endsWith("...")

    private fun stripEllipsisSuffix(normalizedText: String): String =
        normalizedText.removeSuffix("…").removeSuffix("...").trimEnd()

    internal fun isTruncatedOrPrefixMatch(textA: String, textB: String): Boolean {
        val normA = normalizeBodyForDedup(textA)
        val normB = normalizeBodyForDedup(textB)
        if (normA.isBlank() || normB.isBlank() || normA.equals(normB, ignoreCase = true)) {
            return false
        }
        if (hasEllipsisSuffix(normA)) {
            val prefix = stripEllipsisSuffix(normA)
            if (prefix.length >= 4 &&
                (normB.startsWith(prefix, ignoreCase = true) ||
                    (prefix.length >= 10 && normB.contains(prefix, ignoreCase = true) && normB.length > prefix.length))
            ) {
                return true
            }
        }
        if (hasEllipsisSuffix(normB)) {
            val prefix = stripEllipsisSuffix(normB)
            if (prefix.length >= 4 &&
                (normA.startsWith(prefix, ignoreCase = true) ||
                    (prefix.length >= 10 && normA.contains(prefix, ignoreCase = true) && normA.length > prefix.length))
            ) {
                return true
            }
        }
        val shorter = if (normA.length <= normB.length) normA else normB
        val longer = if (normA.length <= normB.length) normB else normA
        return shorter.length >= 20 && longer.startsWith(shorter, ignoreCase = true)
    }

    private fun hasLeadingMediaIcon(text: String): Boolean {
        return LEADING_MEDIA_ICON_REGEX.containsMatchIn(NotificationParser.cleanBiDi(text).trim())
    }

    private fun mergePollTexts(
        existingText: String,
        candidateText: String,
        allowSelectionClear: Boolean = false
    ): String {
        val exPoll = PollParser.parse(existingText)
        val candPoll = PollParser.parse(candidateText)
        if (candPoll == null) return existingText
        if (exPoll == null) return candidateText
        val exIsHint = PollParser.isUiHintLine(exPoll.question)
        val candIsHint = PollParser.isUiHintLine(candPoll.question)
        val preferredQuestion = when {
            exIsHint && !candIsHint -> candPoll.question
            candIsHint && !exIsHint -> exPoll.question
            exPoll.question.length >= candPoll.question.length -> exPoll.question
            else -> candPoll.question
        }
        val mergedSubtitle = when {
            candPoll.hasExplicitSubtitle -> candPoll.subtitle
            exPoll.hasExplicitSubtitle -> exPoll.subtitle
            else -> null
        }
        if (candPoll.options.isEmpty()) {
            return if (exPoll.options.isNotEmpty()) {
                PollParser.formatPollText(preferredQuestion, exPoll.options, mergedSubtitle)
            } else {
                PollParser.formatPollText(preferredQuestion, emptyList(), mergedSubtitle)
            }
        }
        if (exPoll.options.isEmpty()) {
            return PollParser.formatPollText(preferredQuestion, candPoll.options, mergedSubtitle)
        }
        // Notifications do not report personal checkmarks: carry forward user's own selection when candPoll has none,
        // whereas live Accessibility snapshots (allowSelectionClear = true) reflect live check/uncheck state directly.
        if (!allowSelectionClear && candPoll.options.none { it.isSelected } && exPoll.options.any { it.isSelected }) {
            val selectedLabels = exPoll.options
                .filter { it.isSelected }
                .map { it.label.lowercase(Locale.ROOT) }
                .toSet()
            val mergedOptions = candPoll.options.map { opt ->
                if (opt.label.lowercase(Locale.ROOT) in selectedLabels) opt.copy(isSelected = true) else opt
            }
            return PollParser.formatPollText(preferredQuestion, mergedOptions, mergedSubtitle)
        }
        return PollParser.formatPollText(preferredQuestion, candPoll.options, mergedSubtitle)
    }

    private val DEDUP_COORD_REGEX = Regex("(-?\\d{1,2}\\.\\d{3,})\\s*,\\s*(-?\\d{1,3}\\.\\d{3,})")

    private fun normalizeLocationPlaceForDedup(raw: String): String {
        return HtmlGenerator.stripTrailingLocationAttributionDomain(NotificationParser.cleanBiDi(raw))
            .replace(LOC_DEDUP_ICON_STRIP_REGEX, " ")
            .replace(LOC_DEDUP_LABEL_PREFIX_REGEX, " ")
            .replace(LOC_DEDUP_PUNCT_REGEX, " ")
            .replace(MULTI_WHITESPACE_REGEX, " ")
            .trim()
            .lowercase(Locale.ROOT)
    }

    private fun extractLeadLocationPlaceName(rawQuery: String): String {
        val clean = HtmlGenerator.stripTrailingLocationAttributionDomain(NotificationParser.cleanBiDi(rawQuery))
            .replace(LOC_LEAD_ICON_STRIP_REGEX, "")
            .trim()
        val head = clean.split('·', '•', ',', '\n').firstOrNull()?.trim().orEmpty()
        return normalizeLocationPlaceForDedup(head.ifBlank { clean })
    }

    private fun locationSpecificityScore(rawText: String): Int {
        val cleanedNoDomain = HtmlGenerator.stripTrailingLocationAttributionDomain(rawText)
        val queries = HtmlGenerator.extractLocationQueries(cleanedNoDomain)
        val hasCoords = queries.any {
            DEDUP_COORD_REGEX.containsMatchIn(it.trim())
        }
        val hasAddressDetail = queries.any { q ->
            val cleanQ = q.trim()
            cleanQ.contains('·') ||
                cleanQ.contains(',') ||
                cleanQ.contains('\n') ||
                (cleanQ.length >= 20 && cleanQ.split(MULTI_WHITESPACE_REGEX).size >= 3) ||
                LOC_STREET_NUMBER_REGEX.containsMatchIn(cleanQ)
        }
        val hasMapsUrl = HtmlGenerator.splitTextWithLinks(cleanedNoDomain)
            .any { it is HtmlGenerator.LinkTextSegment.Url && HtmlGenerator.isGoogleMapsUrl(it.url) }
        return when {
            hasCoords && hasAddressDetail -> 5
            hasCoords || (hasMapsUrl && hasAddressDetail) -> 4
            hasAddressDetail -> 3
            hasMapsUrl || queries.isNotEmpty() || !HtmlGenerator.isNonAddressLocationUiNoise(cleanedNoDomain) -> 2
            else -> {
                val cleaned = NotificationParser.cleanBiDi(cleanedNoDomain).trim()
                if (cleaned.isNotBlank() && !HtmlGenerator.isLeakedUiOrSystemText(cleaned)) 1 else 0
            }
        }
    }

    private fun ensureLocationPinPrefix(text: String): String {
        val noStrayMedia = NotificationParser.stripStrayCameraPrefixFromLocation(text)
            .replace(LOC_STRAY_MEDIA_PREFIX_REGEX, "")
        val clean = HtmlGenerator.stripTrailingLocationAttributionDomain(NotificationParser.cleanBiDi(noStrayMedia)).trim()
        if (clean.isBlank()) return "📍 Location"
        if (clean.lines().any { line ->
                val trimmed = line.trimStart()
                trimmed.startsWith("📍") || trimmed.startsWith("📌")
            }
        ) {
            return clean
        }
        return "📍 $clean"
    }

    internal fun chooseFullerBody(
        existingText: String,
        candidateText: String,
        candidateHasPictureExtra: Boolean = false,
        allowPollSelectionClear: Boolean = false
    ): String {
        if (isSamePoll(existingText, candidateText) ||
            (PollParser.isUiHintLine(NotificationParser.extractPollQuestion(existingText)) &&
                NotificationParser.extractPollQuestion(candidateText) != null)
        ) {
            return mergePollTexts(existingText, candidateText, allowSelectionClear = allowPollSelectionClear)
        }
        if (isSameEventCard(existingText, candidateText)) {
            return mergeEventTexts(existingText, candidateText)
        }
        if (isSameContactCard(existingText, candidateText)) {
            val phonesExisting = HtmlGenerator.extractContactPhones(existingText)
            val phonesCandidate = HtmlGenerator.extractContactPhones(candidateText)
            return when {
                phonesCandidate.isNotEmpty() && phonesExisting.isEmpty() -> {
                    val headline = NotificationParser.formatContactCardText(
                        existingText.lines().firstOrNull().orEmpty()
                    ) ?: NotificationParser.formatContactCardText(candidateText.lines().firstOrNull().orEmpty())
                    if (!headline.isNullOrBlank() && candidateText.contains('\n')) {
                        val phoneLines = candidateText.lines().drop(1).filter { it.isNotBlank() }
                        if (phoneLines.isNotEmpty()) "$headline\n${phoneLines.joinToString("\n")}" else candidateText
                    } else {
                        candidateText
                    }
                }
                phonesExisting.isNotEmpty() && phonesCandidate.isEmpty() -> existingText
                phonesCandidate.size > phonesExisting.size -> candidateText
                phonesExisting.size > phonesCandidate.size -> existingText
                else -> {
                    val fmtExisting = NotificationParser.formatContactCardText(existingText) ?: existingText
                    val fmtCandidate = NotificationParser.formatContactCardText(candidateText) ?: candidateText
                    if (fmtCandidate.length >= fmtExisting.length) fmtCandidate else fmtExisting
                }
            }
        }
        val existingIsLoc = NotificationParser.isLocationSignalText(existingText)
        val candidateIsLoc = NotificationParser.isLocationSignalText(candidateText)
        if ((existingIsLoc && candidateIsLoc) ||
            ((existingIsLoc || candidateIsLoc) && arePlainTextAndLocationSamePlace(
                if (existingIsLoc) existingText else candidateText,
                if (existingIsLoc) candidateText else existingText
            ))
        ) {
            val cleanExisting = HtmlGenerator.stripTrailingLocationAttributionDomain(existingText).ifBlank { existingText }
            val cleanCandidate = HtmlGenerator.stripTrailingLocationAttributionDomain(candidateText).ifBlank { candidateText }
            val existingScore = locationSpecificityScore(cleanExisting)
            val candidateScore = locationSpecificityScore(cleanCandidate)
            val winner = when {
                candidateScore != existingScore -> if (candidateScore > existingScore) cleanCandidate else cleanExisting
                normalizeLocationPlaceForDedup(cleanCandidate).length > normalizeLocationPlaceForDedup(cleanExisting).length -> cleanCandidate
                else -> cleanExisting
            }
            return ensureLocationPinPrefix(winner)
        }
        val normExisting = normalizeBodyForDedup(existingText)
        val normCandidate = normalizeBodyForDedup(candidateText)
        val existingIsPlaceholder = NotificationParser.isGenericMediaPlaceholderOnly(existingText)
        val candidateIsPlaceholder = NotificationParser.isGenericMediaPlaceholderOnly(candidateText)
        if (existingIsPlaceholder && !candidateIsPlaceholder && normCandidate.isNotBlank()) {
            return candidateText
        }
        if (!existingIsPlaceholder && candidateIsPlaceholder && normExisting.isNotBlank()) {
            return existingText
        }
        if (normExisting.contains("http://", ignoreCase = true) || normExisting.contains("https://", ignoreCase = true)) {
            if (!normCandidate.contains("http://", ignoreCase = true) && !normCandidate.contains("https://", ignoreCase = true)) {
                return existingText
            }
        } else if (normCandidate.contains("http://", ignoreCase = true) || normCandidate.contains("https://", ignoreCase = true)) {
            return candidateText
        }
        val voExisting = NotificationParser.normalizeViewOnceLabel(existingText)
        val voCandidate = NotificationParser.normalizeViewOnceLabel(candidateText)
        if (voExisting != null && voCandidate != null) {
            return when {
                voCandidate.contains("(Opened)") && !voExisting.contains("(Opened)") -> voCandidate
                voExisting.contains("(Opened)") && !voCandidate.contains("(Opened)") -> voExisting
                voCandidate.length >= voExisting.length -> voCandidate
                else -> voExisting
            }
        }
        val existingTruncated = hasEllipsisSuffix(normExisting)
        val candidateTruncated = hasEllipsisSuffix(normCandidate)
        val existingHasMediaHint = hasLeadingMediaIcon(existingText) ||
            MediaSyncHelper.inferHintCategory(existingText) != null
        val chosen = when {
            existingTruncated && !candidateTruncated && normCandidate.isNotBlank() -> candidateText
            !existingTruncated && candidateTruncated && normExisting.isNotBlank() -> existingText
            normCandidate.length > normExisting.length -> candidateText
            normExisting.equals(normCandidate, ignoreCase = true) -> {
                when {
                    hasLeadingMediaIcon(candidateText) && !hasLeadingMediaIcon(existingText) -> candidateText
                    !hasLeadingMediaIcon(candidateText) && hasLeadingMediaIcon(existingText) -> existingText
                    MediaSyncHelper.inferHintCategory(candidateText) != null && !existingHasMediaHint -> candidateText
                    candidateText.length > existingText.length -> candidateText
                    else -> existingText
                }
            }
            else -> existingText
        }
        val candidateHasMediaCue = hasLeadingMediaIcon(candidateText) ||
            MediaSyncHelper.inferHintCategory(candidateText) != null ||
            candidateHasPictureExtra
        if (candidateHasMediaCue &&
            chosen == existingText &&
            !existingHasMediaHint &&
            MediaSyncHelper.extractDocumentFilenameHint(chosen) == null &&
            chosen.isNotBlank()
        ) {
            return if (hasLeadingMediaIcon(candidateText)) {
                val iconPrefix = LEADING_MEDIA_ICON_REGEX.find(NotificationParser.cleanBiDi(candidateText).trim())
                    ?.value?.trim() ?: "📷"
                "$iconPrefix $chosen"
            } else if (candidateHasPictureExtra) {
                "📷 $chosen"
            } else {
                chosen
            }
        }
        return chosen
    }

    private fun isGenericPlaceholderSender(sender: String): Boolean {
        val trimmed = NotificationParser.cleanBiDi(sender).trim()
        return trimmed.isBlank() ||
            trimmed.equals("Member", ignoreCase = true) ||
            trimmed.equals("Unknown", ignoreCase = true) ||
            trimmed == "לא ידוע"
    }

    private fun isFallbackOrMissingSender(sender: String, groupName: String): Boolean {
        val trimmed = NotificationParser.cleanBiDi(sender).trim()
        return isGenericPlaceholderSender(trimmed) ||
            isSameNormalizedGroup(trimmed, groupName)
    }

    private fun resolvePreferredSenderAndSelf(
        groupName: String,
        existingSender: String,
        existingIsSelf: Boolean,
        otherSender: String,
        otherIsSelf: Boolean
    ): Pair<String, Boolean> {
        val existingIsPlaceholder = isGenericPlaceholderSender(existingSender)
        val otherIsPlaceholder = isGenericPlaceholderSender(otherSender)
        if (existingIsPlaceholder && !otherIsPlaceholder && otherSender.isNotBlank()) {
            return otherSender to otherIsSelf
        }
        if (!existingIsPlaceholder && otherIsPlaceholder) {
            return existingSender to existingIsSelf
        }
        val existingIsYou = existingIsSelf || isSelfSenderLabel(existingSender)
        val otherIsYou = otherIsSelf || isSelfSenderLabel(otherSender)
        val existingIsGroup = isFallbackOrMissingSender(existingSender, groupName)
        val otherIsGroup = isFallbackOrMissingSender(otherSender, groupName)
        // Only treat sender == groupName as a replaceable group fallback when NEITHER side is "You",
        // so in 1-on-1 chats (e.g. "Mom") an outgoing "You" record can NEVER overwrite incoming "Mom".
        if (!existingIsYou && !otherIsYou) {
            if (existingIsGroup && !otherIsGroup && otherSender.isNotBlank()) {
                return otherSender to false
            }
            if (!existingIsGroup && otherIsGroup) {
                return existingSender to false
            }
            val existingIsPhone = NotificationParser.isStandalonePhoneNumberGhost(existingSender)
            val otherIsPhone = NotificationParser.isStandalonePhoneNumberGhost(otherSender)
            if (existingIsPhone && !otherIsPhone && otherSender.isNotBlank() && !otherIsGroup) {
                return otherSender to otherIsSelf
            }
            if (!existingIsPhone && otherIsPhone && existingSender.isNotBlank() && !existingIsGroup) {
                return existingSender to existingIsSelf
            }
        }
        return when {
            existingIsYou && !otherIsYou && otherSender.isNotBlank() && !otherIsPlaceholder -> otherSender to false
            !existingIsYou && otherIsYou && existingSender.isNotBlank() && !existingIsPlaceholder -> existingSender to false
            else -> existingSender to existingIsSelf
        }
    }

    private fun isCompatibleOrMisattributedSender(
        groupName: String,
        senderA: String,
        senderB: String,
        textA: String,
        textB: String,
        attsA: List<MediaAttachment>,
        attsB: List<MediaAttachment>,
        tsA: Long,
        tsB: Long,
        zoneId: ZoneId
    ): Boolean {
        if (isCompatibleSenderOrGroupFallback(groupName, senderA, senderB, attsA, attsB)) {
            return true
        }
        val aIsGroup = isFallbackOrMissingSender(senderA, groupName)
        val bIsGroup = isFallbackOrMissingSender(senderB, groupName)
        val oneIsGroupFallback = (aIsGroup != bIsGroup) && !isSelfSenderLabel(senderA) && !isSelfSenderLabel(senderB)
        if (oneIsGroupFallback) {
            val normA = normalizeBodyForDedup(textA)
            val normB = normalizeBodyForDedup(textB)
            if ((normA.length >= 2 && normA.equals(normB, ignoreCase = true)) ||
                isTruncatedOrPrefixMatch(textA, textB) ||
                hasSharedMediaFileOrHash(attsA, attsB)
            ) {
                return true
            }
        }
        val aIsPhone = NotificationParser.isStandalonePhoneNumberGhost(senderA)
        val bIsPhone = NotificationParser.isStandalonePhoneNumberGhost(senderB)
        if (aIsPhone != bIsPhone && !isSelfSenderLabel(senderA) && !isSelfSenderLabel(senderB)) {
            val sameMinute = abs(tsA - tsB) <= 60_000L || isSameCalendarDayAndMinute(tsA, tsB, zoneId)
            val normA = normalizeBodyForDedup(textA)
            val normB = normalizeBodyForDedup(textB)
            if (sameMinute && ((normA.length >= 2 && normA.equals(normB, ignoreCase = true)) ||
                    isTruncatedOrPrefixMatch(textA, textB) ||
                    hasSharedMediaFileOrHash(attsA, attsB))
            ) {
                return true
            }
        }
        val oneIsSelf = isSelfSenderLabel(senderA) != isSelfSenderLabel(senderB)
        if (!oneIsSelf) return false
        val sameMinute = abs(tsA - tsB) <= 60_000L || isSameCalendarDayAndMinute(tsA, tsB, zoneId)
        if (!sameMinute) return false
        val normA = normalizeBodyForDedup(textA)
        val normB = normalizeBodyForDedup(textB)
        // In 1-on-1 DM chats (where the incoming sender equals the chat title, e.g. "Mom"),
        // avoid merging short distinct back-and-forth replies like "ok" / "yes" / "כן" sent by both Mom and You.
        val isDirectContactVsSelf = isSameNormalizedGroup(senderA, groupName) || isSameNormalizedGroup(senderB, groupName)
        if (isDirectContactVsSelf) {
            return hasSharedMediaFileOrHash(attsA, attsB) ||
                isTruncatedOrPrefixMatch(textA, textB) ||
                (normA.length >= 12 && normA.equals(normB, ignoreCase = true) && abs(tsA - tsB) <= 15_000L)
        }
        return (normA.length >= 2 && normA.equals(normB, ignoreCase = true)) ||
            isTruncatedOrPrefixMatch(textA, textB) ||
            hasSharedMediaFileOrHash(attsA, attsB)
    }

    private fun isSamePoll(textA: String, textB: String): Boolean {
        val pollA = NotificationParser.extractPollQuestion(textA) ?: return false
        val pollB = NotificationParser.extractPollQuestion(textB) ?: return false
        return pollA.equals(pollB, ignoreCase = true)
    }

    private fun isSameEventCard(textA: String, textB: String): Boolean {
        val eventA = com.veltz_org.wadrivesync.data.model.EventParser.parse(textA) ?: return false
        val eventB = com.veltz_org.wadrivesync.data.model.EventParser.parse(textB) ?: return false
        val titleA = NotificationParser.cleanBiDi(eventA.title).trim()
        val titleB = NotificationParser.cleanBiDi(eventB.title).trim()
        if (titleA.isEmpty() || titleB.isEmpty()) return false
        return titleA.equals(titleB, ignoreCase = true) ||
            (minOf(titleA.length, titleB.length) >= 4 &&
                (titleA.startsWith(titleB, ignoreCase = true) || titleB.startsWith(titleA, ignoreCase = true)))
    }

    private fun mergeEventTexts(existingText: String, candidateText: String): String {
        val eventA = com.veltz_org.wadrivesync.data.model.EventParser.parse(existingText)
        val eventB = com.veltz_org.wadrivesync.data.model.EventParser.parse(candidateText)
        if (eventA == null) return candidateText
        if (eventB == null) return existingText
        val mergedTitle = if (eventB.title.length > eventA.title.length) eventB.title else eventA.title
        val mergedDateTime = when {
            !eventB.dateTime.isNullOrBlank() && (eventA.dateTime.isNullOrBlank() || eventB.dateTime.length > eventA.dateTime.length) -> eventB.dateTime
            else -> eventA.dateTime
        }
        val mergedLocation = when {
            !eventB.locationOrLink.isNullOrBlank() && (eventA.locationOrLink.isNullOrBlank() || eventB.locationOrLink.length > eventA.locationOrLink.length) -> eventB.locationOrLink
            else -> eventA.locationOrLink
        }
        val mergedDescription = when {
            !eventB.description.isNullOrBlank() && (eventA.description.isNullOrBlank() || eventB.description.length > eventA.description.length) -> eventB.description
            else -> eventA.description
        }
        return com.veltz_org.wadrivesync.data.model.EventData(
            title = mergedTitle,
            dateTime = mergedDateTime,
            locationOrLink = mergedLocation,
            description = mergedDescription
        ).formatCanonicalText()
    }

    internal fun isSameContactCard(textA: String, textB: String): Boolean {
        if (!NotificationParser.isContactCardText(textA) || !NotificationParser.isContactCardText(textB)) {
            return false
        }
        val firstLineA = NotificationParser.formatContactCardText(textA.lines().firstOrNull().orEmpty())
            ?: NotificationParser.formatContactCardText(textA)
            ?: return false
        val firstLineB = NotificationParser.formatContactCardText(textB.lines().firstOrNull().orEmpty())
            ?: NotificationParser.formatContactCardText(textB)
            ?: return false
        fun extractComparableName(formattedHeadline: String): String {
            return formattedHeadline
                .removePrefix("👤")
                .removePrefix("📇")
                .trim()
                .replace(CONTACT_CARD_LABEL_DOT_PREFIX_REGEX, "")
                .split('·')
                .map { it.trim() }
                .firstOrNull { seg ->
                    seg.isNotBlank() &&
                        HtmlGenerator.extractContactPhones(seg).isEmpty() &&
                        !NotificationParser.isStandalonePhoneNumberGhost(seg)
                }
                .orEmpty()
        }
        val nameA = extractComparableName(firstLineA)
        val nameB = extractComparableName(firstLineB)
        if (nameA.isEmpty() || nameB.isEmpty()) return false
        val genericLabels = setOf("contact", "contacts", "contact card", "איש קשר", "אנשי קשר", "כרטסת איש קשר")
        if (nameA.lowercase(Locale.ROOT) in genericLabels || nameB.lowercase(Locale.ROOT) in genericLabels) {
            return true
        }
        return nameA.equals(nameB, ignoreCase = true) ||
            (minOf(nameA.length, nameB.length) >= 3 &&
                (nameA.startsWith(nameB, ignoreCase = true) || nameB.startsWith(nameA, ignoreCase = true)))
    }

    private fun canMergeStoredAlbumPair(
        existing: CapturedMessage,
        other: CapturedMessage,
        zoneId: ZoneId
    ): Boolean {
        if (existing.isDeleted || other.isDeleted) return false
        if (!isSameNormalizedGroup(existing.groupName, other.groupName)) return false
        if (!isCompatibleSenderOrGroupFallback(
                groupName = existing.groupName,
                senderA = existing.senderName,
                senderB = other.senderName,
                attsA = existing.attachments,
                attsB = other.attachments
            )
        ) {
            return false
        }
        if (existing.attachments.any { it.category != MediaCategory.IMAGES } ||
            other.attachments.any { it.category != MediaCategory.IMAGES }
        ) {
            return false
        }
        if (hasNonImageMediaSignal(existing.messageText) || hasNonImageMediaSignal(other.messageText)) {
            return false
        }
        val delta = abs(existing.timestamp - other.timestamp)
        val withinBurst = delta <= ALBUM_BURST_WINDOW_MS ||
            (delta < 60_000L && isSameCalendarDayAndMinute(existing.timestamp, other.timestamp, zoneId))
        val exHasImg = existing.attachments.any { it.category == MediaCategory.IMAGES }
        val otherHasImg = other.attachments.any { it.category == MediaCategory.IMAGES }
        val exUncap = isUncaptionedImageText(existing.messageText)
        val otherUncap = isUncaptionedImageText(other.messageText)

        // Case A: burst of uncaptioned album photos in same minute/burst window
        if (exHasImg && otherHasImg && exUncap && otherUncap && withinBurst) {
            return true
        }
        // Case B: uncaptioned photo(s) + standalone "📷 <caption>" card in same minute/burst window
        val exCameraCaption = existing.attachments.isEmpty() && !exUncap && isImageSignalText(existing.messageText)
        val otherCameraCaption = other.attachments.isEmpty() && !otherUncap && isImageSignalText(other.messageText)
        if (((exHasImg && exUncap && otherCameraCaption) || (otherHasImg && otherUncap && exCameraCaption)) && withinBurst) {
            return true
        }
        // Case C: two image cards from same sender within 90s sharing identical non-placeholder caption
        if (exHasImg && otherHasImg && !exUncap && !otherUncap && delta <= ALBUM_CAPTIONED_DUP_WINDOW_MS &&
            inferPlaceholderCategory(existing.messageText) == null &&
            inferPlaceholderCategory(other.messageText) == null
        ) {
            val normA = normalizeBodyForDedup(existing.messageText)
            val normB = normalizeBodyForDedup(other.messageText)
            if (normA.isNotBlank() && normA.equals(normB, ignoreCase = true)) {
                return true
            }
        }
        return false
    }

    private fun isSameBodyOrAttachment(
        textA: String,
        attsA: List<MediaAttachment>,
        textB: String,
        attsB: List<MediaAttachment>
    ): Boolean {
        if (isSamePoll(textA, textB) || isSameEventCard(textA, textB) || isSameContactCard(textA, textB)) {
            return true
        }
        if (hasSharedMediaFileOrHash(attsA, attsB)) {
            return true
        }
        val voA = NotificationParser.normalizeViewOnceLabel(textA)
        val voB = NotificationParser.normalizeViewOnceLabel(textB)
        if (isSameViewOncePair(voA, voB)) {
            return true
        }
        if (isLinkPreviewSubsetMatch(textA, textB)) {
            return true
        }
        val catA = inferPlaceholderCategory(textA)
        val catB = inferPlaceholderCategory(textB)
        if (catA != null && catA == catB) {
            if (attsA.isEmpty() || attsB.isEmpty()) return true
        }
        if (catA != null && attsA.isEmpty() && attsB.any { it.category == catA } && (catB != null || textB.isBlank())) {
            return true
        }
        if (catB != null && attsB.isEmpty() && attsA.any { it.category == catB } && (catA != null || textA.isBlank())) {
            return true
        }

        val normA = normalizeBodyForDedup(textA)
        val normB = normalizeBodyForDedup(textB)
        if (normA.isNotBlank() && normB.isNotBlank()) {
            if (normA.equals(normB, ignoreCase = true)) {
                // If both carry distinct attachment filenames (e.g. same generic "[Document]" or caption), do not merge
                if (attsA.isNotEmpty() && attsB.isNotEmpty()) {
                    return hasSharedMediaFileOrHash(attsA, attsB)
                }
                return true
            }
            if (isTruncatedOrPrefixMatch(textA, textB)) {
                if (attsA.isNotEmpty() && attsB.isNotEmpty()) {
                    return hasSharedMediaFileOrHash(attsA, attsB)
                }
                return true
            }
            // Match when one message is "[Document]" / filename and the other carries the attachment filename
            val maybeDocA = attsB.isNotEmpty() || textA.contains('.')
            val maybeDocB = attsA.isNotEmpty() || textB.contains('.')
            val docHintA = if (maybeDocA) MediaSyncHelper.extractDocumentFilenameHint(textA)?.trim()?.lowercase() else null
            val docHintB = if (maybeDocB) MediaSyncHelper.extractDocumentFilenameHint(textB)?.trim()?.lowercase() else null
            if (!docHintA.isNullOrBlank() && docHintA == docHintB) {
                if (attsA.isNotEmpty() && attsB.isNotEmpty()) {
                    return hasSharedMediaFileOrHash(attsA, attsB)
                }
                return true
            }
            val fileMatchA = attsB.any { att ->
                val f = normalizeBodyForDedup(att.fileName)
                f.isNotBlank() && (normA.equals(f, ignoreCase = true) || normA.contains(f, ignoreCase = true) || docHintA.equals(f, ignoreCase = true))
            }
            val fileMatchB = attsA.any { att ->
                val f = normalizeBodyForDedup(att.fileName)
                f.isNotBlank() && (normB.equals(f, ignoreCase = true) || normB.contains(f, ignoreCase = true) || docHintB.equals(f, ignoreCase = true))
            }
            if (fileMatchA || fileMatchB) return true
        } else if (normA.isBlank() && normB.isBlank() && attsA.isNotEmpty() && attsB.isNotEmpty()) {
            val namesA = attsA.map { it.fileName.lowercase() }.toSet()
            val namesB = attsB.map { it.fileName.lowercase() }.toSet()
            if (namesA.intersect(namesB).isNotEmpty()) return true
        }
        return false
    }

    private fun isSameViewOncePair(voA: String?, voB: String?): Boolean {
        if (voA == null || voB == null) return false
        val baseA = voA.removeSuffix(" (Opened)").trim()
        val baseB = voB.removeSuffix(" (Opened)").trim()
        return baseA.equals(baseB, ignoreCase = true) || baseA == "View once media" || baseB == "View once media"
    }

    private val linkPreviewUrlPattern = Regex("https?://[^\\s<>\"'\\)\\]]+", RegexOption.IGNORE_CASE)

    private fun isLinkPreviewSubsetMatch(textA: String, textB: String): Boolean {
        val hasHttpA = textA.contains("http://", ignoreCase = true) || textA.contains("https://", ignoreCase = true)
        val hasHttpB = textB.contains("http://", ignoreCase = true) || textB.contains("https://", ignoreCase = true)
        if (hasHttpA == hasHttpB) return false
        val urlsA = if (hasHttpA) linkPreviewUrlPattern.findAll(textA).map { it.value }.toList() else emptyList()
        val urlsB = if (hasHttpB) linkPreviewUrlPattern.findAll(textB).map { it.value }.toList() else emptyList()
        if (urlsA.isEmpty() == urlsB.isEmpty()) return false
        val urlMsg = if (urlsA.isNotEmpty()) textA else textB
        val previewMsg = if (urlsA.isNotEmpty()) textB else textA
        val urls = if (urlsA.isNotEmpty()) urlsA else urlsB
        val hosts = urls.mapNotNull { u ->
            runCatching { java.net.URI(u).host?.lowercase(Locale.ROOT)?.removePrefix("www.") }.getOrNull()
        }.filter { it.isNotBlank() }
        if (hosts.isEmpty()) return false
        val cleanPreview = normalizeBodyForDedup(previewMsg).lowercase(Locale.ROOT)
        if (cleanPreview.length < 6) return false
        val hasHost = hosts.any { h -> cleanPreview.contains(h) }
        if (!hasHost) return false
        val cleanUrlMsg = normalizeBodyForDedup(urlMsg).lowercase(Locale.ROOT)
        val previewTokens = cleanPreview.split(Regex("\\s+")).filter { it.length >= 2 }
        if (previewTokens.isEmpty()) return false
        val matchedTokens = previewTokens.count { tok -> cleanUrlMsg.contains(tok) }
        return matchedTokens * 10 >= previewTokens.size * 7
    }

    @Synchronized
    fun checkAndRecordSlidingWindow(
        groupName: String,
        senderName: String,
        messageText: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val key = normalizeDedupKey(groupName, senderName, messageText)
        synchronized(slidingWindowCache) {
            val iterator = slidingWindowCache.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (abs(nowMs - entry.value) > DEDUP_WINDOW_MS) {
                    iterator.remove()
                }
            }
            val previous = slidingWindowCache[key]
            if (previous != null && abs(nowMs - previous) <= DEDUP_WINDOW_MS) {
                return true
            }
            slidingWindowCache[key] = nowMs
            return false
        }
    }

    fun createMessageId(
        groupName: String,
        senderName: String,
        messageText: String,
        timestamp: Long
    ): String {
        val raw = listOf(
            NotificationParser.cleanBiDi(groupName).lowercase(),
            NotificationParser.cleanBiDi(senderName).lowercase(),
            NotificationParser.cleanBiDi(messageText),
            timestamp.toString()
        ).joinToString("|")

        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }

    private fun arePlainTextAndLocationSamePlace(locText: String, plainText: String): Boolean {
        val locQueries = HtmlGenerator.extractLocationQueries(locText)
        if (locQueries.isEmpty()) return false
        if (NotificationParser.isPollText(plainText) ||
            com.veltz_org.wadrivesync.data.model.EventParser.isEventText(plainText) ||
            NotificationParser.isContactCardText(plainText) ||
            NotificationParser.isDeletedMessagePlaceholder(plainText) ||
            CallParser.parse(plainText) != null
        ) {
            return false
        }
        val cleanPlain = HtmlGenerator.stripTrailingLocationAttributionDomain(NotificationParser.cleanBiDi(plainText)).trim()
        if (cleanPlain.isBlank() || cleanPlain.length > 260 || cleanPlain.endsWith("?") || cleanPlain.endsWith("!")) {
            return false
        }
        val plainNorm = normalizeLocationPlaceForDedup(cleanPlain)
        if (plainNorm.length < 3) return false
        val plainHasAddressDetails = cleanPlain.contains(',') ||
            cleanPlain.contains('·') ||
            cleanPlain.contains('\n') ||
            cleanPlain.contains('-') ||
            LOC_STREET_NUMBER_REGEX.containsMatchIn(cleanPlain) ||
            plainNorm.split(' ').size >= 3
        return locQueries.any { rawQ ->
            val qNorm = normalizeLocationPlaceForDedup(rawQ)
            val qLead = extractLeadLocationPlaceName(rawQ)
            when {
                qNorm.length >= 3 && plainNorm == qNorm -> true
                qLead.length >= 3 && plainNorm == qLead -> true
                qLead.length >= 3 && plainNorm.startsWith("$qLead ") && plainHasAddressDetails -> true
                plainNorm.length >= 3 && (qNorm.startsWith("$plainNorm ") || qLead.startsWith("$plainNorm ")) -> true
                else -> false
            }
        }
    }

    private fun areLocationQueriesMatchingOrPrefix(
        queriesA: List<String>,
        queriesB: List<String>
    ): Boolean {
        if (queriesA.isEmpty() || queriesB.isEmpty()) return false
        val normA = queriesA.map(::normalizeLocationPlaceForDedup).filter { it.isNotBlank() }
        val normB = queriesB.map(::normalizeLocationPlaceForDedup).filter { it.isNotBlank() }
        if (normA.isEmpty() || normB.isEmpty()) return false
        if (normA == normB) return true

        val coordsA = queriesA.firstNotNullOfOrNull { DEDUP_COORD_REGEX.find(it) }
        val coordsB = queriesB.firstNotNullOfOrNull { DEDUP_COORD_REGEX.find(it) }
        if (coordsA != null && coordsB != null) {
            val latA = coordsA.groupValues[1].toDoubleOrNull()
            val lngA = coordsA.groupValues[2].toDoubleOrNull()
            val latB = coordsB.groupValues[1].toDoubleOrNull()
            val lngB = coordsB.groupValues[2].toDoubleOrNull()
            if (latA != null && lngA != null && latB != null && lngB != null) {
                if (abs(latA - latB) > 0.002 || abs(lngA - lngB) > 0.002) {
                    return false
                }
            }
        }

        for (rawA in queriesA) {
            val fullA = normalizeLocationPlaceForDedup(rawA)
            val leadA = extractLeadLocationPlaceName(rawA)
            for (rawB in queriesB) {
                val fullB = normalizeLocationPlaceForDedup(rawB)
                val leadB = extractLeadLocationPlaceName(rawB)
                if (fullA == fullB) return true
                if (leadA.length >= 2 && leadA == leadB) return true
                val (shortFull, longFull) = if (fullA.length <= fullB.length) fullA to fullB else fullB to fullA
                if (shortFull.length >= 3 && (longFull.startsWith("$shortFull ") || longFull == shortFull)) {
                    return true
                }
                if (leadA.length >= 3 &&
                    (fullB == leadA || fullB.startsWith("$leadA ") || leadB.startsWith("$leadA "))
                ) {
                    return true
                }
                if (leadB.length >= 3 &&
                    (fullA == leadB || fullA.startsWith("$leadB ") || leadA.startsWith("$leadB "))
                ) {
                    return true
                }
            }
        }
        return false
    }

    private fun isSameLocationPinInWindow(
        groupName: String,
        senderA: String,
        textA: String,
        attsA: List<MediaAttachment>,
        tsA: Long,
        senderB: String,
        textB: String,
        attsB: List<MediaAttachment>,
        tsB: Long,
        zoneId: ZoneId,
        allowBareToNamedUpgrade: Boolean = false
    ): Boolean {
        if (attsA.any { it.category != MediaCategory.IMAGES } || attsB.any { it.category != MediaCategory.IMAGES }) {
            return false
        }
        val isLocA = NotificationParser.isLocationSignalText(textA)
        val isLocB = NotificationParser.isLocationSignalText(textB)
        if (!isLocA && !isLocB) {
            return false
        }
        val eitherSelf = isSelfSenderLabel(senderA) || isSelfSenderLabel(senderB)
        val compatibleSender = isSameNormalizedSender(senderA, senderB) ||
            (!eitherSelf && (isSameNormalizedGroup(senderA, groupName) || isSameNormalizedGroup(senderB, groupName))) ||
            (isSelfSenderLabel(senderA) != isSelfSenderLabel(senderB) &&
                !isSameNormalizedGroup(senderA, groupName) &&
                !isSameNormalizedGroup(senderB, groupName) &&
                (tsA == tsB || isWithinSameClockMinute(tsA, tsB, zoneId)))
        if (!compatibleSender) return false

        if (isLocA != isLocB) {
            if (!isWithinSameClockMinute(tsA, tsB, zoneId)) return false
            val locText = if (isLocA) textA else textB
            val plainText = if (isLocA) textB else textA
            return arePlainTextAndLocationSamePlace(locText, plainText)
        }

        val queriesA = HtmlGenerator.extractLocationQueries(textA)
        val queriesB = HtmlGenerator.extractLocationQueries(textB)
        val isBareVsNamedPair = queriesA.isEmpty() != queriesB.isEmpty()
        if (isBareVsNamedPair && !allowBareToNamedUpgrade) {
            return false
        }
        val queriesMatch = if (queriesA.isNotEmpty() && queriesB.isNotEmpty()) {
            areLocationQueriesMatchingOrPrefix(queriesA, queriesB)
        } else {
            true
        }
        if (!queriesMatch) {
            return false
        }

        val delta = abs(tsA - tsB)
        if (delta <= 5_000L) return true
        val eitherIsClockSlot = (tsA % 60_000L) == 0L || (tsB % 60_000L) == 0L

        if (isWithinSameClockMinute(tsA, tsB, zoneId)) {
            if (isBareVsNamedPair) return allowBareToNamedUpgrade
            if (eitherIsClockSlot) return true
            if (queriesMatch && queriesA.isNotEmpty() && queriesB.isNotEmpty()) return true
            return HtmlGenerator.isNonAddressLocationUiNoise(textA) && HtmlGenerator.isNonAddressLocationUiNoise(textB)
        }
        if (allowBareToNamedUpgrade && isBareVsNamedPair && abs(tsA - tsB) <= CROSS_DATE_DEDUP_WINDOW_MS) {
            val zdtA = Instant.ofEpochMilli(tsA).atZone(zoneId)
            val zdtB = Instant.ofEpochMilli(tsB).atZone(zoneId)
            if (zdtA.hour == zdtB.hour && zdtA.minute == zdtB.minute) {
                return true
            }
        }
        if (!isWithinDedupTimeWindow(tsA, tsB, zoneId)) return false
        if (queriesMatch && queriesA.isNotEmpty() && queriesB.isNotEmpty()) return true
        return allowBareToNamedUpgrade &&
            eitherIsClockSlot &&
            (HtmlGenerator.isNonAddressLocationUiNoise(textA) || HtmlGenerator.isNonAddressLocationUiNoise(textB))
    }

    private fun candidateMatchesExistingRow(
        existing: CapturedMessage,
        candidate: ExtractedMessageCandidate,
        zoneId: ZoneId
    ): Boolean {
        if (!isSameNormalizedGroup(existing.groupName, candidate.groupName)) return false
        val allowBareUpgrade = candidate.allowBareLocationUpgrade ||
            (candidate.occurrenceIndex <= 1 && !candidate.hasExactMessageTimestamp && existing.id !in nonExactTimestampIds)
        if (isSameLocationPinInWindow(
                groupName = existing.groupName,
                senderA = existing.senderName,
                textA = existing.messageText,
                attsA = existing.attachments,
                tsA = existing.timestamp,
                senderB = candidate.senderName,
                textB = candidate.messageText,
                attsB = emptyList(),
                tsB = candidate.timestamp,
                zoneId = zoneId,
                allowBareToNamedUpgrade = allowBareUpgrade
            )
        ) {
            return true
        }
        val sameBody = isSameBodyOrAttachment(
            textA = existing.messageText,
            attsA = existing.attachments,
            textB = candidate.messageText,
            attsB = emptyList()
        )
        if (!sameBody) return false
        val sameSender = isCompatibleOrMisattributedSender(
            groupName = existing.groupName,
            senderA = existing.senderName,
            senderB = candidate.senderName,
            textA = existing.messageText,
            textB = candidate.messageText,
            attsA = existing.attachments,
            attsB = emptyList(),
            tsA = existing.timestamp,
            tsB = candidate.timestamp,
            zoneId = zoneId
        )
        if (!sameSender) return false

        val existingPlaceholderCat = inferPlaceholderCategory(existing.messageText)
        val candidatePlaceholderCat = inferPlaceholderCategory(candidate.messageText)
        val isTruncMatch = isTruncatedOrPrefixMatch(existing.messageText, candidate.messageText) ||
            isSameEventCard(existing.messageText, candidate.messageText) ||
            isSameContactCard(existing.messageText, candidate.messageText) ||
            isSameViewOncePair(
                NotificationParser.normalizeViewOnceLabel(existing.messageText),
                NotificationParser.normalizeViewOnceLabel(candidate.messageText)
            ) ||
            isLinkPreviewSubsetMatch(existing.messageText, candidate.messageText) ||
            (existingPlaceholderCat != null && existingPlaceholderCat == candidatePlaceholderCat &&
                !existing.messageText.equals(candidate.messageText, ignoreCase = true))
        val isMisattributedYou = isSelfSenderLabel(existing.senderName) != isSelfSenderLabel(candidate.senderName)
        if (isCrossDateRefiredMatch(existing, candidate, zoneId)) {
            return true
        }
        val existingTimestampIsNonExact = existing.id in nonExactTimestampIds ||
            (existing.timestamp >= 0L && (existing.timestamp % 60_000L) < 1_000L)
        if (!existing.isDeleted &&
            !candidate.isDeleted &&
            isSameContactCard(existing.messageText, candidate.messageText) &&
            abs(candidate.timestamp - existing.timestamp) <= CROSS_DATE_DEDUP_WINDOW_MS
        ) {
            val exHasPhone = HtmlGenerator.extractContactPhones(existing.messageText).isNotEmpty()
            val candHasPhone = HtmlGenerator.extractContactPhones(candidate.messageText).isNotEmpty()
            if (exHasPhone != candHasPhone) {
                val zdtEx = Instant.ofEpochMilli(existing.timestamp).atZone(zoneId)
                val zdtCand = Instant.ofEpochMilli(candidate.timestamp).atZone(zoneId)
                if (zdtEx.hour == zdtCand.hour && zdtEx.minute == zdtCand.minute) {
                    return true
                }
            }
        }
        return if (!isTruncMatch &&
            !isMisattributedYou &&
            candidate.hasExactMessageTimestamp &&
            !existingTimestampIsNonExact
        ) {
            existing.timestamp == candidate.timestamp
        } else {
            isWithinDedupTimeWindow(existing.timestamp, candidate.timestamp, zoneId)
        }
    }

    private fun isSubstantialTextForCrossDateDedup(normBody: String): Boolean {
        if (normBody.isBlank()) return false
        if (inferPlaceholderCategory(normBody) != null) return false
        if (NotificationParser.isGenericMediaPlaceholderOnly(normBody)) return false
        if (NotificationParser.isDeletedMessagePlaceholder(normBody)) return false
        if (normBody.length >= 12) return true
        return normBody.split(' ').count { it.isNotBlank() } >= 3
    }

    private fun isCrossDateRefiredMatch(
        existing: CapturedMessage,
        candidate: ExtractedMessageCandidate,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Boolean {
        if (existing.isDeleted || candidate.isDeleted || candidate.isReactionOnly) return false
        if (candidate.occurrenceIndex > 1) return false
        if (NotificationParser.isPollText(existing.messageText) || NotificationParser.isPollText(candidate.messageText)) return false
        val delta = candidate.timestamp - existing.timestamp
        // Allow re-fired/summary notifications or scrolled-off Accessibility captures arriving up to 7 days after original
        if (delta < -DEDUP_WINDOW_MS || delta > CROSS_DATE_DEDUP_WINDOW_MS) return false
        val normEx = normalizeBodyForDedup(existing.messageText)
        val normCand = normalizeBodyForDedup(candidate.messageText)
        if (normEx.isBlank() || normCand.isBlank()) return false
        val bodyMatches = normEx.equals(normCand, ignoreCase = true) ||
            isTruncatedOrPrefixMatch(existing.messageText, candidate.messageText)
        if (!bodyMatches) return false
        if (isSubstantialTextForCrossDateDedup(normCand) && isSubstantialTextForCrossDateDedup(normEx)) {
            return true
        }
        if (candidate.isFromRefiredOrSummaryNotification &&
            normCand.length >= 2 &&
            !NotificationParser.isGenericMediaPlaceholderOnly(candidate.messageText)
        ) {
            return true
        }
        // Accessibility captures lack an exact date when the "Yesterday" divider has scrolled off screen;
        // deduplicate against an earlier day's identical (group, sender, normalizedText) message.
        if (!candidate.hasExactMessageTimestamp &&
            normCand.length >= 2 &&
            !NotificationParser.isGenericMediaPlaceholderOnly(candidate.messageText)
        ) {
            val existingDay = Instant.ofEpochMilli(existing.timestamp).atZone(zoneId).toLocalDate()
            val candidateDay = Instant.ofEpochMilli(candidate.timestamp).atZone(zoneId).toLocalDate()
            if (existingDay != candidateDay) {
                return true
            }
        }
        return false
    }

    private fun mergeReactions(existingReactions: String?, candidateReactions: String?): String? {
        val candNorm = ReactionFormatter.normalize(candidateReactions)
            ?: candidateReactions?.trim()?.takeIf { it.isNotBlank() }
        if (candNorm != null) return candNorm
        return ReactionFormatter.normalize(existingReactions)
            ?: existingReactions?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun mergeNotificationSingleReaction(existingReactions: String?, newEmojiRaw: String?): String? {
        val newNorm = ReactionFormatter.normalize(newEmojiRaw)
            ?: newEmojiRaw?.trim()?.takeIf { it.isNotBlank() }
            ?: return ReactionFormatter.normalize(existingReactions) ?: existingReactions?.trim()?.takeIf { it.isNotBlank() }
        val existingBadges = ReactionFormatter.parse(existingReactions)
        if (existingBadges.isEmpty()) return newNorm
        val newBadges = ReactionFormatter.parse(newNorm)
        if (newBadges.isEmpty()) return ReactionFormatter.normalize(existingReactions) ?: newNorm
        val combined = existingBadges.toMutableList()
        for (nb in newBadges) {
            if (combined.none { it.emoji == nb.emoji }) {
                combined.add(nb)
            }
        }
        return combined.joinToString(" ") { it.displayText() }
    }

    private val IMAGE_LEADING_ICON_REGEX = Regex("^(?:📷|📸|🖼(?:️)?|ð·|ðŸ“·)\\s*")
    private val NON_IMAGE_LEADING_ICON_REGEX = Regex("^(?:📄|📎|📑|📁|🎥|📹|🎤|🎙️?|🎵)\\s*")

    private fun isImageSignalText(text: String): Boolean {
        val cleaned = NotificationParser.cleanBiDi(text).trim()
        return inferPlaceholderCategory(cleaned) == MediaCategory.IMAGES ||
            IMAGE_LEADING_ICON_REGEX.containsMatchIn(cleaned)
    }

    private fun isUncaptionedImageText(text: String): Boolean {
        val cleaned = NotificationParser.cleanBiDi(text).trim()
        return cleaned.isBlank() ||
            cleaned == "📷" ||
            inferPlaceholderCategory(cleaned) == MediaCategory.IMAGES
    }

    private fun hasNonImageMediaSignal(text: String): Boolean {
        val cleaned = NotificationParser.cleanBiDi(text).trim()
        val placeholderCat = inferPlaceholderCategory(cleaned)
        if (placeholderCat != null && placeholderCat != MediaCategory.IMAGES) return true
        return NON_IMAGE_LEADING_ICON_REGEX.containsMatchIn(cleaned) ||
            MediaSyncHelper.extractDocumentFilenameHint(cleaned) != null
    }

    private fun isCompatibleStrictSameSender(
        existing: CapturedMessage,
        candidate: ExtractedMessageCandidate
    ): Boolean {
        val existingSelf = existing.isFromSelf || isSelfSenderLabel(existing.senderName)
        val candSelf = candidate.isFromSelf || isSelfSenderLabel(candidate.senderName)
        if (existingSelf || candSelf) return existingSelf && candSelf
        return isSameNormalizedSender(existing.senderName, candidate.senderName)
    }

    private fun isExactTimestampTextEdit(
        existing: CapturedMessage,
        candidate: ExtractedMessageCandidate
    ): Boolean {
        if (existing.isDeleted || candidate.isDeleted || candidate.isReactionOnly) return false
        if (!candidate.hasExactMessageTimestamp || existing.timestamp != candidate.timestamp) return false
        if (existing.id in nonExactTimestampIds) return false
        if (!isSameNormalizedGroup(existing.groupName, candidate.groupName)) return false
        if (!isCompatibleStrictSameSender(existing, candidate)) return false
        if (NotificationParser.isPollText(existing.messageText) || NotificationParser.isPollText(candidate.messageText)) return false
        if (existing.messageText.isBlank() || inferPlaceholderCategory(existing.messageText) != null) return false
        if (candidate.messageText.isBlank() || inferPlaceholderCategory(candidate.messageText) != null) return false
        if (candidate.expectedAlbumCount >= 2 ||
            MediaSyncHelper.extractExpectedAlbumCountFromText(existing.messageText) >= 2 ||
            MediaSyncHelper.extractExpectedAlbumCountFromText(candidate.messageText) >= 2
        ) return false
        if (NotificationParser.isDeletedMessagePlaceholder(candidate.messageText)) return false
        val normEx = normalizeBodyForDedup(existing.messageText)
        val normCand = normalizeBodyForDedup(candidate.messageText)
        if (normEx.isBlank() || normCand.isBlank() || normEx.equals(normCand, ignoreCase = true)) return false
        return !isTruncatedOrPrefixMatch(existing.messageText, candidate.messageText)
    }

    private fun findAlbumMergeRowIndex(
        messages: List<CapturedMessage>,
        candidate: ExtractedMessageCandidate
    ): Int {
        if (messages.isEmpty()) return -1
        if (candidate.isDeleted || candidate.isReactionOnly || candidate.isEdited) return -1
        if (NotificationParser.isDeletedMessagePlaceholder(candidate.messageText)) return -1

        val candPlaceholderCat = inferPlaceholderCategory(candidate.messageText)
        if (candPlaceholderCat != null && candPlaceholderCat != MediaCategory.IMAGES) return -1
        if (hasNonImageMediaSignal(candidate.messageText)) return -1
        val mime = candidate.mediaMimeType?.lowercase().orEmpty()
        if (mime.isNotBlank() && !mime.startsWith("image/")) return -1

        val candHasImage = candidate.hasPictureExtra ||
            mime.startsWith("image/") ||
            isImageSignalText(candidate.messageText)
        val candUncaptioned = isUncaptionedImageText(candidate.messageText)
        val candIsPlainCaption = !candHasImage &&
            candPlaceholderCat == null &&
            candidate.messageText.isNotBlank()

        for (idx in messages.indices.reversed()) {
            val ex = messages[idx]
            if (ex.isDeleted) continue
            if (!isSameNormalizedGroup(ex.groupName, candidate.groupName)) continue
            if (!isCompatibleStrictSameSender(ex, candidate)) continue
            if (ex.attachments.any { it.category != MediaCategory.IMAGES }) continue
            if (hasNonImageMediaSignal(ex.messageText)) continue

            val delta = abs(candidate.timestamp - ex.timestamp)
            val exHasImage = ex.attachments.any { it.category == MediaCategory.IMAGES } ||
                isImageSignalText(ex.messageText)
            val exUncaptioned = isUncaptionedImageText(ex.messageText)

            if (exHasImage && candHasImage && delta <= ALBUM_BURST_WINDOW_MS) {
                val normEx = normalizeBodyForDedup(ex.messageText)
                val normCand = normalizeBodyForDedup(candidate.messageText)
                val compatibleText = exUncaptioned ||
                    candUncaptioned ||
                    normEx.equals(normCand, ignoreCase = true) ||
                    isTruncatedOrPrefixMatch(ex.messageText, candidate.messageText)
                if (compatibleText) return idx
            } else if (exHasImage &&
                exUncaptioned &&
                candIsPlainCaption &&
                delta <= ALBUM_INLINE_CAPTION_WINDOW_MS &&
                candidate.timestamp >= ex.timestamp - 1_000L &&
                ex.replyToText.isNullOrBlank() == candidate.replyToText.isNullOrBlank()
            ) {
                return idx
            } else if (!exHasImage &&
                ex.attachments.isEmpty() &&
                inferPlaceholderCategory(ex.messageText) == null &&
                ex.messageText.isNotBlank() &&
                candHasImage &&
                candUncaptioned &&
                !candidate.hasExactMessageTimestamp &&
                delta <= ALBUM_REVERSE_RACE_WINDOW_MS &&
                ex.replyToText.isNullOrBlank() &&
                candidate.replyToText.isNullOrBlank()
            ) {
                return idx
            }
        }
        return -1
    }

    private fun resolveAlbumMergedBody(
        existingText: String,
        candidateText: String,
        candidateHasPictureExtra: Boolean
    ): String {
        val exUncap = isUncaptionedImageText(existingText)
        val candUncap = isUncaptionedImageText(candidateText)
        return when {
            exUncap && !candUncap && candidateText.isNotBlank() -> NotificationParser.cleanMessageText(candidateText)
            !exUncap && candUncap && existingText.isNotBlank() -> existingText
            else -> chooseFullerBody(existingText, candidateText, candidateHasPictureExtra)
        }
    }

    private fun buildReactionEventKey(candidate: ExtractedMessageCandidate): String {
        val g = NotificationParser.normalizeGroupKey(candidate.groupName)
            .ifBlank { NotificationParser.cleanBiDi(candidate.groupName).lowercase() }
        val s = normalizeSenderForDedup(candidate.senderName)
        val e = ReactionFormatter.normalize(candidate.reactions) ?: candidate.reactions.orEmpty()
        val t = normalizeBodyForDedup(candidate.reactionTargetText.orEmpty()).lowercase()
        val c = candidate.reactionTargetCategory?.folderName.orEmpty()
        return "$g|$s|${candidate.timestamp}|$e|$t|$c"
    }

    private fun findReactionTargetRowIndex(
        messages: List<CapturedMessage>,
        candidate: ExtractedMessageCandidate,
        zoneId: ZoneId
    ): Int {
        if (messages.isEmpty()) return -1
        val eventKey = buildReactionEventKey(candidate)
        val prevTargetId = reactionEventTargetIdsByKey[eventKey]
        if (prevTargetId != null) {
            val prevIdx = messages.indexOfFirst {
                it.id == prevTargetId &&
                    !it.isDeleted &&
                    isSameNormalizedGroup(it.groupName, candidate.groupName)
            }
            if (prevIdx >= 0) return prevIdx
        }

        val targetText = candidate.reactionTargetText?.trim()?.takeIf { it.isNotBlank() }
        val nonDeletedIndices = messages.indices.filter { idx ->
            val ex = messages[idx]
            !ex.isDeleted &&
                isSameNormalizedGroup(ex.groupName, candidate.groupName) &&
                (candidate.timestamp - ex.timestamp) in -2 * 60_000L..REACTION_MATCH_WINDOW_MS
        }
        if (nonDeletedIndices.isEmpty()) return -1

        if (targetText != null) {
            val normTarget = normalizeBodyForDedup(targetText)
            val cleanTarget = NotificationParser.cleanBiDi(targetText).trim()
            val exactMatches = nonDeletedIndices.filter { idx ->
                val ex = messages[idx]
                val normEx = normalizeBodyForDedup(ex.messageText)
                val cleanEx = NotificationParser.cleanBiDi(ex.messageText).trim()
                val eventTitle = com.veltz_org.wadrivesync.data.model.EventParser.parse(ex.messageText)?.title?.trim()
                val pollQuestion = NotificationParser.extractPollQuestion(ex.messageText)?.trim()
                (normTarget.isNotBlank() && normEx.equals(normTarget, ignoreCase = true)) ||
                    cleanEx.equals(cleanTarget, ignoreCase = true) ||
                    (eventTitle != null && eventTitle.equals(cleanTarget, ignoreCase = true)) ||
                    (pollQuestion != null && pollQuestion.equals(cleanTarget, ignoreCase = true))
            }
            if (exactMatches.isNotEmpty()) {
                val sameMin = exactMatches.filter {
                    isWithinSameClockMinute(messages[it].timestamp, candidate.timestamp, zoneId)
                }
                val pool = sameMin.ifEmpty { exactMatches }
                return pool.maxByOrNull { messages[it].timestamp } ?: -1
            }

            val prefixOrContainsMatches = nonDeletedIndices.filter { idx ->
                val ex = messages[idx]
                val normEx = normalizeBodyForDedup(ex.messageText)
                isTruncatedOrPrefixMatch(ex.messageText, targetText) ||
                    (normTarget.length >= 6 && normEx.contains(normTarget, ignoreCase = true))
            }
            if (prefixOrContainsMatches.isNotEmpty()) {
                return prefixOrContainsMatches.maxByOrNull { messages[it].timestamp } ?: -1
            }
            return -1
        }

        val targetCat = candidate.reactionTargetCategory
        if (targetCat != null) {
            val mediaMatches = nonDeletedIndices.filter { idx ->
                val ex = messages[idx]
                ex.attachments.any { it.category == targetCat } ||
                    inferPlaceholderCategory(ex.messageText) == targetCat ||
                    MediaSyncHelper.inferHintCategory(ex.messageText) == targetCat
            }
            if (mediaMatches.isNotEmpty()) {
                return mediaMatches.maxByOrNull { messages[it].timestamp } ?: -1
            }
        }
        val targetKind = candidate.reactionTargetKind
        if (targetKind != null) {
            val kindMatches = when (targetKind) {
                ReactionTargetKind.LOCATION -> nonDeletedIndices.filter { idx ->
                    NotificationParser.isLocationSignalText(messages[idx].messageText)
                }
                ReactionTargetKind.POLL -> nonDeletedIndices.filter { idx ->
                    NotificationParser.isPollText(messages[idx].messageText)
                }
                ReactionTargetKind.CONTACT -> nonDeletedIndices.filter { idx ->
                    NotificationParser.isContactCardText(messages[idx].messageText)
                }
                ReactionTargetKind.EVENT -> nonDeletedIndices.filter { idx ->
                    com.veltz_org.wadrivesync.data.model.EventParser.isEventText(messages[idx].messageText)
                }
                ReactionTargetKind.ANY_MESSAGE -> nonDeletedIndices.filter { idx ->
                    abs(candidate.timestamp - messages[idx].timestamp) <= 10 * 60_000L
                }
            }
            if (kindMatches.isNotEmpty()) {
                return kindMatches.maxByOrNull { messages[it].timestamp } ?: -1
            }
        }
        return -1
    }

    internal fun mergeReplyField(
        existingVal: String?,
        candidateVal: String?,
        isSenderField: Boolean = false
    ): String? {
        val ex = existingVal?.trim()?.takeIf { it.isNotBlank() }
        val cand = candidateVal?.trim()?.takeIf { it.isNotBlank() }
        if (ex == null) return cand
        if (cand == null) return ex
        if (isSenderField) {
            if (NotificationParser.isStandalonePhoneNumberGhost(ex) &&
                !NotificationParser.isStandalonePhoneNumberGhost(cand)
            ) {
                return cand
            }
            return ex
        }
        val exTruncated = ex.endsWith("...") || ex.endsWith("…")
        val candTruncated = cand.endsWith("...") || cand.endsWith("…")
        if (exTruncated && !candTruncated && cand.length >= ex.length) {
            return cand
        }
        if (cand.length > ex.length + 4 && cand.startsWith(ex.removeSuffix("...").removeSuffix("…").trim(), ignoreCase = true)) {
            return cand
        }
        return ex
    }

    private fun isWithinSameClockMinute(tsA: Long, tsB: Long, zoneId: ZoneId): Boolean {
        return abs(tsA - tsB) <= 60_000L || isSameCalendarDayAndMinute(tsA, tsB, zoneId)
    }

    /**
     * Detects leftover pre-v38 quoted-reply duplicates where both messages have the same group/sender
     * and timestamp (+/- 1 min) and one message ends with the other (clean reply without leaked quote header).
     * Returns the cleaner shorter message text, or null if not a leftover quote-suffix duplicate.
     */
    internal fun extractCleanerQuoteSuffixBody(
        textA: String,
        textB: String,
        tsA: Long,
        tsB: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String? {
        if (!isWithinSameClockMinute(tsA, tsB, zoneId)) return null
        val cleanA = NotificationParser.cleanBiDi(textA).trim()
        val cleanB = NotificationParser.cleanBiDi(textB).trim()
        if (cleanA.isBlank() || cleanB.isBlank() || cleanA.equals(cleanB, ignoreCase = true)) {
            return null
        }
        val (longerRaw, shorterRaw) = if (cleanA.length >= cleanB.length) cleanA to cleanB else cleanB to cleanA
        if (shorterRaw.length < 2 || hasEllipsisSuffix(shorterRaw)) {
            return null
        }
        if (NotificationParser.isLocationSignalText(shorterRaw)) {
            return null
        }

        val longLines = longerRaw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val shortCollapsed = shorterRaw.replace(MULTI_WHITESPACE_REGEX, " ").trim()
        val longCollapsed = longerRaw.replace(MULTI_WHITESPACE_REGEX, " ").trim()

        val endsAfterLineBreak = longLines.size >= 2 && (
            longLines.last().equals(shortCollapsed, ignoreCase = true) ||
                longerRaw.replace(QUOTE_SUFFIX_NEWLINE_NORM_REGEX, "\n").endsWith("\n$shorterRaw", ignoreCase = true)
            )
        val endsAfterWordBoundary = longCollapsed.length > shortCollapsed.length + 2 &&
            longCollapsed.endsWith(" $shortCollapsed", ignoreCase = true)
        val normLong = normalizeBodyForDedup(longerRaw)
        val normShort = normalizeBodyForDedup(shorterRaw)
        val endsNormalized = normLong.length > normShort.length + 2 &&
            normShort.length >= 3 &&
            (normLong.endsWith(" $normShort", ignoreCase = true) || normLong.endsWith(normShort, ignoreCase = true))

        return if (endsAfterLineBreak || endsAfterWordBoundary || endsNormalized) {
            shorterRaw
        } else {
            null
        }
    }

    private fun scoreWordOverlap(a: String, b: String): Int {
        val wordsA = normalizeBodyForDedup(a).lowercase().split(' ').filter { it.length >= 2 }.toSet()
        val wordsB = normalizeBodyForDedup(b).lowercase().split(' ').filter { it.length >= 2 }.toSet()
        if (wordsA.isEmpty() || wordsB.isEmpty()) return 0
        return wordsA.count { it in wordsB }
    }

    private fun isCompatiblePollMatch(
        existing: CapturedMessage,
        otherGroup: String,
        otherSender: String,
        otherText: String,
        otherTimestamp: Long,
        otherAtts: List<MediaAttachment>,
        zoneId: ZoneId
    ): Boolean {
        val exQuestion = NotificationParser.extractPollQuestion(existing.messageText)
        val otherQuestion = NotificationParser.extractPollQuestion(otherText)
        val healsCorruptHintQuestion = exQuestion != null &&
            otherQuestion != null &&
            PollParser.isUiHintLine(exQuestion) &&
            !PollParser.isUiHintLine(otherQuestion) &&
            abs(existing.timestamp - otherTimestamp) <= 10 * 60_000L
        if (!isSamePoll(existing.messageText, otherText) && !healsCorruptHintQuestion) return false
        if (isCompatibleSenderOrGroupFallback(
                groupName = existing.groupName,
                senderA = existing.senderName,
                senderB = otherSender,
                attsA = existing.attachments,
                attsB = otherAtts
            ) ||
            isSameNormalizedGroup(existing.senderName, existing.groupName) ||
            isSameNormalizedGroup(otherSender, existing.groupName)
        ) {
            return true
        }
        // Vote notifications ("Alice voted in poll: Lunch?") or same-week Accessibility updates
        // can report the voter instead of the poll author -> merge into the poll on group + question
        val activePollWindow = abs(existing.timestamp - otherTimestamp) <= 7L * 24 * 60 * 60_000L ||
            Instant.ofEpochMilli(existing.timestamp).atZone(zoneId).toLocalDate() ==
            Instant.ofEpochMilli(otherTimestamp).atZone(zoneId).toLocalDate()
        return activePollWindow && (
            NotificationParser.isVotedInPollNotification(otherText) ||
                NotificationParser.isVotedInPollNotification(existing.messageText) ||
                isSelfSenderLabel(existing.senderName) ||
                isSelfSenderLabel(otherSender) ||
                isWithinSameClockMinute(existing.timestamp, otherTimestamp, zoneId)
            )
    }

    private fun findMatchingRowIndex(
        messages: List<CapturedMessage>,
        candidate: ExtractedMessageCandidate,
        zoneId: ZoneId
    ): Int {
        val pollQuestion = NotificationParser.extractPollQuestion(candidate.messageText)
        if (pollQuestion != null) {
            val existingPollIdx = messages.indices.lastOrNull { idx ->
                val ex = messages[idx]
                !ex.isDeleted &&
                    isSameNormalizedGroup(ex.groupName, candidate.groupName) &&
                    isCompatiblePollMatch(
                        existing = ex,
                        otherGroup = candidate.groupName,
                        otherSender = candidate.senderName,
                        otherText = candidate.messageText,
                        otherTimestamp = candidate.timestamp,
                        otherAtts = emptyList(),
                        zoneId = zoneId
                    )
            }
            if (existingPollIdx != null) return existingPollIdx
        }

        if (candidate.hasExactMessageTimestamp) {
            val exactNonDeleted = messages.indices.lastOrNull { idx ->
                !messages[idx].isDeleted &&
                    messages[idx].timestamp == candidate.timestamp &&
                    candidateMatchesExistingRow(messages[idx], candidate, zoneId)
            }
            if (exactNonDeleted != null) return exactNonDeleted
        }

        // When multiple messages share text/sender in the same minute (e.g. a deleted or older row + a newer one),
        // prefer the latest non-deleted row so reactions and updates never land on deleted/stale messages.
        var bestNonDeletedIdx = -1
        var bestNonDeletedScore = Long.MIN_VALUE
        var fallbackDeletedIdx = -1
        for (idx in messages.indices) {
            val ex = messages[idx]
            if (!candidateMatchesExistingRow(ex, candidate, zoneId)) continue
            if (!ex.isDeleted) {
                val exactSenderScore = if (isSameNormalizedSender(ex.senderName, candidate.senderName) ||
                    ((ex.isFromSelf || isSelfSenderLabel(ex.senderName)) && (candidate.isFromSelf || isSelfSenderLabel(candidate.senderName)))
                ) 1_000_000_000_000L else 0L
                val exactTextScore = if (normalizeBodyForDedup(ex.messageText).equals(normalizeBodyForDedup(candidate.messageText), ignoreCase = true)) {
                    500_000_000_000L
                } else {
                    0L
                }
                val score = exactSenderScore + exactTextScore + ex.timestamp + idx
                if (bestNonDeletedIdx < 0 || score > bestNonDeletedScore) {
                    bestNonDeletedScore = score
                    bestNonDeletedIdx = idx
                }
            }
            fallbackDeletedIdx = idx
        }
        if (bestNonDeletedIdx >= 0) return bestNonDeletedIdx
        if (fallbackDeletedIdx >= 0) return fallbackDeletedIdx

        // Edited notification with identical sender + timestamp and updated body text (silent MessagingStyle edit)
        val exactTimestampEditIdx = messages.indices.lastOrNull { idx ->
            isExactTimestampTextEdit(messages[idx], candidate)
        }
        if (exactTimestampEditIdx != null) return exactTimestampEditIdx

        if (candidate.isEdited) {
            // Edited messages reuse the original clock minute ("Edited HH:mm") while rewriting body text
            val sameMinuteSenderIndices = messages.indices.filter { idx ->
                val existing = messages[idx]
                !existing.isDeleted &&
                    isSameNormalizedGroup(existing.groupName, candidate.groupName) &&
                    isWithinSameClockMinute(existing.timestamp, candidate.timestamp, zoneId) &&
                    isCompatibleSenderOrGroupFallback(
                        groupName = existing.groupName,
                        senderA = existing.senderName,
                        senderB = candidate.senderName,
                        attsA = existing.attachments,
                        attsB = emptyList()
                    )
            }
            val editedMatch = when {
                sameMinuteSenderIndices.size == 1 -> sameMinuteSenderIndices.first()
                sameMinuteSenderIndices.size > 1 -> {
                    sameMinuteSenderIndices
                        .map { idx -> idx to scoreWordOverlap(messages[idx].messageText, candidate.messageText) }
                        .filter { it.second > 0 }
                        .maxByOrNull { it.second * 1000L + it.first }
                        ?.first
                        ?: sameMinuteSenderIndices.last()
                }
                else -> -1
            }
            if (editedMatch >= 0) return editedMatch
        }

        return findAlbumMergeRowIndex(messages, candidate)
    }

    private fun buildDeleteEventKey(candidate: ExtractedMessageCandidate): String {
        val g = NotificationParser.normalizeGroupKey(candidate.groupName)
            .ifBlank { NotificationParser.cleanBiDi(candidate.groupName).lowercase() }
        val s = normalizeSenderForDedup(candidate.senderName)
        return "$g|$s|${candidate.timestamp}"
    }

    private fun isCompatibleDeletionSender(
        existing: CapturedMessage,
        candidate: ExtractedMessageCandidate
    ): Boolean {
        val candSelf = candidate.isFromSelf || isSelfSenderLabel(candidate.senderName)
        val existingSelf = existing.isFromSelf || isSelfSenderLabel(existing.senderName)
        if (candSelf) return existingSelf
        if (existingSelf) return false
        if (isSameNormalizedSender(existing.senderName, candidate.senderName)) {
            return true
        }
        // Standalone media scanner sets senderName = groupName for incoming files,
        // and Accessibility may fall back to groupName on a consecutive deleted bubble.
        if (existing.attachments.isNotEmpty() && isSameNormalizedGroup(existing.senderName, existing.groupName)) {
            return true
        }
        if (isSameNormalizedGroup(candidate.senderName, existing.groupName)) {
            return true
        }
        return false
    }

    internal fun normalizeBodyKeyForSlot(text: String): String = normalizeBodyForDedup(text)

    internal fun normalizeSenderKeyForSlot(senderName: String): String = normalizeSenderForDedup(senderName)

    /**
     * Finds an existing stored message mistakenly flagged `isDeleted = true` that matches a
     * live non-deleted bubble currently observed on screen (including older date sections within
     * 7 days), returning its exact stored timestamp so Accessibility recovery never creates a
     * duplicate message on Today's date or leaves a live message stuck in Deleted state.
     */
    @Synchronized
    fun resolveFalselyDeletedRecoveryTimestamp(
        existingMessages: List<CapturedMessage>,
        groupName: String,
        senderName: String,
        messageText: String,
        clockHour: Int,
        clockMinute: Int,
        isFromSelf: Boolean,
        hasMediaCue: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Long? {
        if (existingMessages.isEmpty() || messageText.isBlank()) return null
        if (NotificationParser.isDeletedMessagePlaceholder(messageText)) return null
        val maxLookbackMs = 7L * 24 * 60 * 60_000L
        val effectiveSender = if (isFromSelf) "You" else senderName
        val match = existingMessages.lastOrNull { ex ->
            if (!ex.isDeleted) return@lastOrNull false
            if (nowMs - ex.timestamp !in -5 * 60_000L..maxLookbackMs) return@lastOrNull false
            if (!isSameNormalizedGroup(ex.groupName, groupName)) return@lastOrNull false
            if (NotificationParser.isDeletedMessagePlaceholder(ex.messageText) &&
                (!hasMediaCue || ex.attachments.isEmpty())
            ) {
                return@lastOrNull false
            }
            val exZdt = Instant.ofEpochMilli(ex.timestamp).atZone(zoneId)
            if (exZdt.hour != clockHour || exZdt.minute != clockMinute) return@lastOrNull false
            val senderMatches = isSameNormalizedSender(ex.senderName, effectiveSender) ||
                ((ex.isFromSelf || isSelfSenderLabel(ex.senderName)) && (isFromSelf || isSelfSenderLabel(effectiveSender))) ||
                (ex.attachments.isNotEmpty() && isSameNormalizedGroup(ex.senderName, ex.groupName)) ||
                isSameNormalizedGroup(effectiveSender, ex.groupName)
            if (!senderMatches) return@lastOrNull false
            val exUrls = linkPreviewUrlPattern.findAll(ex.messageText).map { it.value.trimEnd('.', ',', ';', ')', ']', '!').lowercase(Locale.ROOT) }.toSet()
            val liveUrls = linkPreviewUrlPattern.findAll(messageText).map { it.value.trimEnd('.', ',', ';', ')', ']', '!').lowercase(Locale.ROOT) }.toSet()
            val sharesExplicitUrl = exUrls.isNotEmpty() && liveUrls.isNotEmpty() && exUrls.any { it in liveUrls }
            sharesExplicitUrl ||
                isSameBodyOrAttachment(
                    textA = ex.messageText,
                    attsA = ex.attachments,
                    textB = messageText,
                    attsB = emptyList()
                ) || isSamePoll(ex.messageText, messageText) ||
                isSameEventCard(ex.messageText, messageText) ||
                isSameContactCard(ex.messageText, messageText) ||
                areLocationQueriesMatchingOrPrefix(
                    HtmlGenerator.extractLocationQueries(ex.messageText),
                    HtmlGenerator.extractLocationQueries(messageText)
                )
        }
        return match?.timestamp
    }

    /**
     * When scrolling older messages in WhatsApp (same clock HH:mm within 7 days), anchors an
     * enriched Location (coords/place) or Contact (with phone) candidate back to an existing bare
     * stored message so it upgrades the old record in-place instead of inserting a duplicate.
     */
    @Synchronized
    fun resolveUpgradableBareRowTimestamp(
        existingMessages: List<CapturedMessage>,
        groupName: String,
        senderName: String,
        messageText: String,
        clockHour: Int,
        clockMinute: Int,
        isFromSelf: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        replyToText: String? = null,
        replyToSender: String? = null
    ): Long? {
        if (existingMessages.isEmpty() || messageText.isBlank()) return null
        if (NotificationParser.isDeletedMessagePlaceholder(messageText)) return null
        val isRicherLoc = NotificationParser.isLocationSignalText(messageText) &&
            HtmlGenerator.extractLocationQueries(messageText).isNotEmpty() &&
            !HtmlGenerator.isNonAddressLocationUiNoise(messageText)
        val isRicherContact = NotificationParser.isContactCardText(messageText) &&
            HtmlGenerator.extractContactPhones(messageText).isNotEmpty()
        val isRicherReply = !replyToText.isNullOrBlank()
        if (!isRicherLoc && !isRicherContact && !isRicherReply) return null

        val effectiveSender = if (isFromSelf) "You" else senderName
        val normTargetBody = normalizeBodyForDedup(messageText)
        val match = existingMessages.lastOrNull { ex ->
            if (ex.isDeleted) return@lastOrNull false
            if (nowMs - ex.timestamp !in -5 * 60_000L..CROSS_DATE_DEDUP_WINDOW_MS) return@lastOrNull false
            if (!isSameNormalizedGroup(ex.groupName, groupName)) return@lastOrNull false
            val exZdt = Instant.ofEpochMilli(ex.timestamp).atZone(zoneId)
            if (exZdt.hour != clockHour || exZdt.minute != clockMinute) return@lastOrNull false
            val exBodyNorm = normalizeBodyForDedup(ex.messageText)
            val senderMatches = isSameNormalizedSender(ex.senderName, effectiveSender) ||
                ((ex.isFromSelf || isSelfSenderLabel(ex.senderName)) && (isFromSelf || isSelfSenderLabel(effectiveSender))) ||
                isSameNormalizedGroup(ex.senderName, ex.groupName) ||
                isSameNormalizedGroup(effectiveSender, ex.groupName) ||
                (isRicherReply && normTargetBody.length >= 4 && exBodyNorm == normTargetBody && ex.isFromSelf == isFromSelf)
            if (!senderMatches) return@lastOrNull false
            when {
                isRicherLoc -> NotificationParser.isLocationSignalText(ex.messageText) &&
                    HtmlGenerator.extractLocationQueries(ex.messageText).isEmpty()
                isRicherContact -> isSameContactCard(ex.messageText, messageText) &&
                    HtmlGenerator.extractContactPhones(ex.messageText).isEmpty()
                isRicherReply -> normTargetBody.isNotBlank() &&
                    (exBodyNorm == normTargetBody || isTruncatedOrPrefixMatch(ex.messageText, messageText)) && (
                        mergeReplyField(ex.replyToText, replyToText, isSenderField = false) != ex.replyToText ||
                            mergeReplyField(ex.replyToSender, replyToSender, isSenderField = true) != ex.replyToSender
                    )
                else -> false
            }
        }
        return match?.timestamp
    }

    private fun isLiveRecoveryForDeletedRow(
        existing: CapturedMessage,
        candidate: ExtractedMessageCandidate
    ): Boolean {
        if (!existing.isDeleted || candidate.isDeleted || candidate.isReactionOnly) return false
        if (NotificationParser.isDeletedMessagePlaceholder(candidate.messageText)) return false
        val candBody = normalizeBodyForDedup(candidate.messageText)
        if (candBody.isBlank() && !candidate.hasPictureExtra) return false
        return !candidate.hasExactMessageTimestamp ||
            existing.deletedAt == null ||
            candidate.timestamp > existing.deletedAt
    }

    private fun findDeletedTargetRowIndex(
        messages: List<CapturedMessage>,
        candidate: ExtractedMessageCandidate,
        zoneId: ZoneId
    ): Int {
        if (messages.isEmpty()) return -1

        fun isProtectedAsVisibleLiveMessage(ex: CapturedMessage): Boolean {
            if (ex.isDeleted || candidate.excludedLiveTextsInSameMinute.isEmpty()) return false
            val normBody = normalizeBodyForDedup(ex.messageText)
            return normBody.isNotBlank() &&
                !NotificationParser.isDeletedMessagePlaceholder(ex.messageText) &&
                normBody in candidate.excludedLiveTextsInSameMinute
        }

        val eventKey = buildDeleteEventKey(candidate)
        val prevTargetId = deleteEventTargetIdsByKey[eventKey]
        if (prevTargetId != null) {
            val prevIdx = messages.indexOfFirst {
                it.id == prevTargetId &&
                    isSameNormalizedGroup(it.groupName, candidate.groupName) &&
                    it.isDeleted
            }
            if (prevIdx >= 0) return prevIdx
        }

        val sameGroupIndices = messages.indices.filter { idx ->
            isSameNormalizedGroup(messages[idx].groupName, candidate.groupName) &&
                isCompatibleDeletionSender(messages[idx], candidate)
        }
        if (sameGroupIndices.isEmpty()) return -1

        // 1) Strict same calendar day + clock minute or exact timestamp match (Accessibility keeps original bubble HH:mm;
        //    never allow +/-60s bleed across adjacent minutes such as 15:57 -> 15:58).
        val sameMinuteIndices = sameGroupIndices.filter { idx ->
            val ex = messages[idx]
            (candidate.hasExactMessageTimestamp && ex.timestamp == candidate.timestamp) ||
                isSameCalendarDayAndMinute(ex.timestamp, candidate.timestamp, zoneId)
        }
        if (sameMinuteIndices.isNotEmpty()) {
            if (candidate.hasExactMessageTimestamp) {
                val exactRow = sameMinuteIndices.firstOrNull {
                    val ex = messages[it]
                    ex.timestamp == candidate.timestamp && !isProtectedAsVisibleLiveMessage(ex)
                }
                if (exactRow != null) return exactRow
            }

            val nonDeletedMatch = sameMinuteIndices
                .filter { idx ->
                    val ex = messages[idx]
                    !ex.isDeleted && !isProtectedAsVisibleLiveMessage(ex)
                }
                .maxByOrNull { idx ->
                    val ex = messages[idx]
                    val exactSenderBonus = if (isSameNormalizedSender(ex.senderName, candidate.senderName) ||
                        ((ex.isFromSelf || isSelfSenderLabel(ex.senderName)) && (candidate.isFromSelf || isSelfSenderLabel(candidate.senderName)))
                    ) 1_000_000_000L else 0L
                    exactSenderBonus + (ex.timestamp / 1000L)
                }
            if (nonDeletedMatch != null) return nonDeletedMatch

            // Only return an already-deleted row if there was already a matching deleted slot in this minute
            val existingDeletedInMinute = sameMinuteIndices.lastOrNull { messages[it].isDeleted }
            if (existingDeletedInMinute != null) return existingDeletedInMinute
            return -1
        }

        if (!candidate.allowDeletedTimestampFallback || candidate.hasExactMessageTimestamp) {
            return -1
        }

        // 2) Fallback: most recent matching non-deleted message from this sender within 5 minutes
        //    (handles Notification deletion events where Android sets postTime = deletion time, not send time;
        //    tight -15s lower bound prevents a 15:57 deletion from ever bleeding forward onto a 15:58 live message)
        val fallbackCandidates = sameGroupIndices.filter { idx ->
            val ex = messages[idx]
            if (ex.isDeleted || isProtectedAsVisibleLiveMessage(ex)) return@filter false
            val delta = candidate.timestamp - ex.timestamp
            if (delta !in -15_000L..DELETED_FALLBACK_WINDOW_MS) return@filter false
            isSameNormalizedSender(ex.senderName, candidate.senderName) ||
                ((ex.isFromSelf || isSelfSenderLabel(ex.senderName)) && (candidate.isFromSelf || isSelfSenderLabel(candidate.senderName))) ||
                (ex.attachments.isNotEmpty() && isSameNormalizedGroup(ex.senderName, ex.groupName))
        }
        if (fallbackCandidates.isNotEmpty()) {
            // If multiple distinct live messages from the same sender exist across recent minutes and we lack an
            // exact send timestamp (e.g. notification deletion postTime at 15:59 after messages at 15:57 and 15:58),
            // do not blindly mark an adjacent live message as deleted; wait for exact/Accessibility match.
            if (!candidate.hasExactMessageTimestamp && fallbackCandidates.size > 1) {
                val distinctBodies = fallbackCandidates.map { normalizeBodyForDedup(messages[it].messageText) }.distinct()
                if (distinctBodies.size > 1) {
                    return -1
                }
            }
            val atOrBefore = fallbackCandidates.filter { messages[it].timestamp <= candidate.timestamp }
            return if (atOrBefore.isNotEmpty()) {
                atOrBefore.maxByOrNull { messages[it].timestamp } ?: -1
            } else {
                fallbackCandidates.minByOrNull { messages[it].timestamp - candidate.timestamp } ?: -1
            }
        }

        return -1
    }

    @Synchronized
    fun isDuplicateCandidate(
        candidate: ExtractedMessageCandidate,
        existingMessages: List<CapturedMessage>,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Boolean {
        if (existingMessages.isEmpty()) return candidate.isReactionOnly
        if (candidate.isDeleted) {
            val matchIdx = findDeletedTargetRowIndex(existingMessages, candidate, zoneId)
            return matchIdx >= 0 && existingMessages[matchIdx].isDeleted
        }
        if (NotificationParser.isVotedInPollNotification(candidate.messageText) &&
            NotificationParser.extractPollQuestion(candidate.messageText) == null
        ) {
            return true
        }
        if (candidate.isReactionOnly) {
            val targetIdx = findReactionTargetRowIndex(existingMessages, candidate, zoneId)
            if (targetIdx < 0) return true
            val existing = existingMessages[targetIdx]
            val merged = mergeNotificationSingleReaction(existing.reactions, candidate.reactions)
            return merged == existing.reactions
        }
        val id = createMessageId(
            groupName = candidate.groupName,
            senderName = candidate.senderName,
            messageText = candidate.messageText,
            timestamp = candidate.timestamp
        )
        val candNormalizedReactions = ReactionFormatter.normalize(candidate.reactions)
            ?: candidate.reactions?.trim()?.takeIf { it.isNotBlank() }

        val matchIndices = existingMessages.indices.filter { idx ->
            val ex = existingMessages[idx]
            ex.id == id || candidateMatchesExistingRow(ex, candidate, zoneId)
        }
        val matchIdx = matchIndices.lastOrNull() ?: -1
        if (matchIdx < 0) return false

        val isMultiOccurrence = candidate.occurrenceIndex > 1 &&
            !candidate.isEdited &&
            !candidate.isDeleted &&
            NotificationParser.extractPollQuestion(candidate.messageText) == null
        if (isMultiOccurrence) {
            val nonDeletedMatches = matchIndices.count { !existingMessages[it].isDeleted }
            if (candidate.occurrenceIndex > nonDeletedMatches) {
                return false
            }
        }

        val existing = existingMessages[matchIdx]
        if (isLiveRecoveryForDeletedRow(existing, candidate)) {
            return false
        }
        val existingNormalizedReactions = ReactionFormatter.normalize(existing.reactions)
            ?: existing.reactions?.trim()?.takeIf { it.isNotBlank() }

        if ((candidate.isEdited || isExactTimestampTextEdit(existing, candidate)) &&
            !existing.isDeleted &&
            candidate.messageText.isNotBlank() &&
            NotificationParser.cleanBiDi(candidate.messageText).trim() != NotificationParser.cleanBiDi(existing.messageText).trim()
        ) {
            return false
        }
        if (findAlbumMergeRowIndex(listOf(existing), candidate) == 0) {
            val hasNewImagePayload = !candidate.mediaUri.isNullOrBlank() || candidate.hasPictureExtra
            val resolvedBody = resolveAlbumMergedBody(existing.messageText, candidate.messageText, candidate.hasPictureExtra)
            val existingPermImages = existing.attachments.count {
                it.category == MediaCategory.IMAGES && !MediaSyncHelper.isTemporaryPreviewFileName(it.fileName)
            }
            val needsMoreAlbumImages = candidate.expectedAlbumCount >= 2 && existingPermImages < candidate.expectedAlbumCount
            if (hasNewImagePayload || needsMoreAlbumImages || resolvedBody != existing.messageText) {
                return false
            }
        }
        val fuller = chooseFullerBody(
            existingText = existing.messageText,
            candidateText = candidate.messageText,
            candidateHasPictureExtra = candidate.hasPictureExtra,
            allowPollSelectionClear = !candidate.hasExactMessageTimestamp
        )
        if (fuller != existing.messageText) return false
        if (candidate.hasPictureExtra &&
            existing.attachments.none { !MediaSyncHelper.isTemporaryPreviewFileName(it.fileName) }
        ) {
            return false
        }
        if (mergeReplyField(existing.replyToText, candidate.replyToText, isSenderField = false) != existing.replyToText ||
            mergeReplyField(existing.replyToSender, candidate.replyToSender, isSenderField = true) != existing.replyToSender
        ) {
            return false
        }
        if (candNormalizedReactions != null && candNormalizedReactions != existingNormalizedReactions) {
            return false
        }
        if (existing.id == id) return true

        val (preferredSender, _) = resolvePreferredSenderAndSelf(
            groupName = existing.groupName,
            existingSender = existing.senderName,
            existingIsSelf = existing.isFromSelf,
            otherSender = candidate.senderName,
            otherIsSelf = candidate.isFromSelf
        )
        return preferredSender == existing.senderName
    }

    @Synchronized
    fun deduplicateStoredMessages(
        messages: List<CapturedMessage>,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<CapturedMessage> {
        if (messages.size <= 1) return messages.sortedBy { it.timestamp }
        val sorted = messages.sortedBy { it.timestamp }
        val kept = ArrayList<CapturedMessage>(sorted.size)
        val keptSubstantial = ArrayList<Boolean>(sorted.size)
        val keptHasPoll = ArrayList<Boolean>(sorted.size)
        val keptIsLoc = ArrayList<Boolean>(sorted.size)
        val seenIdToIdx = HashMap<String, Int>(sorted.size * 2)
        val seenMediaKeyToIdx = HashMap<String, Int>()
        var windowStart = 0

        fun indexKeptMeta(idx: Int, m: CapturedMessage) {
            val normBody = normalizeBodyForDedup(m.messageText)
            val isSub = isSubstantialTextForCrossDateDedup(normBody)
            val hasPoll = NotificationParser.isPollText(m.messageText) || NotificationParser.extractPollQuestion(m.messageText) != null
            val isLoc = NotificationParser.isLocationSignalText(m.messageText)
            if (idx == keptSubstantial.size) {
                keptSubstantial.add(isSub)
                keptHasPoll.add(hasPoll)
                keptIsLoc.add(isLoc)
            } else {
                keptSubstantial[idx] = isSub
                keptHasPoll[idx] = hasPoll
                keptIsLoc[idx] = isLoc
            }
            seenIdToIdx[m.id] = idx
            for (att in m.attachments) {
                val fn = att.fileName.trim().lowercase(Locale.ROOT)
                if (fn.isNotEmpty() && fn !in seenMediaKeyToIdx) {
                    seenMediaKeyToIdx[fn] = idx
                }
            }
        }

        for (msg in sorted) {
            val cleanedMsgAtts = deduplicateAttachmentList(msg.attachments)
            val normalizedMsg = if (cleanedMsgAtts.size != msg.attachments.size) {
                msg.copy(attachments = cleanedMsgAtts)
            } else {
                msg
            }
            val msgNormBody = normalizeBodyForDedup(normalizedMsg.messageText)
            val msgIsSubstantial = isSubstantialTextForCrossDateDedup(msgNormBody)
            val msgHasPoll = NotificationParser.isPollText(normalizedMsg.messageText) ||
                NotificationParser.extractPollQuestion(normalizedMsg.messageText) != null
            val msgIsLoc = NotificationParser.isLocationSignalText(normalizedMsg.messageText)

            while (windowStart < kept.size &&
                (normalizedMsg.timestamp - kept[windowStart].timestamp) > CROSS_DATE_DEDUP_WINDOW_MS
            ) {
                windowStart++
            }

            var dupIdx = seenIdToIdx[normalizedMsg.id] ?: -1
            if (dupIdx < 0 && normalizedMsg.attachments.isNotEmpty()) {
                for (att in normalizedMsg.attachments) {
                    val fn = att.fileName.trim().lowercase(Locale.ROOT)
                    val candidateIdx = if (fn.isNotEmpty()) seenMediaKeyToIdx[fn] else null
                    if (candidateIdx != null) {
                        val ex = kept[candidateIdx]
                        val sameOrd = ex.occurrenceOrdinal == normalizedMsg.occurrenceOrdinal ||
                            (ex.occurrenceOrdinal <= 1 && normalizedMsg.occurrenceOrdinal <= 1)
                        if (sameOrd &&
                            isSameNormalizedGroup(ex.groupName, normalizedMsg.groupName) &&
                            hasSharedMediaFileOrHash(ex.attachments, normalizedMsg.attachments)
                        ) {
                            dupIdx = candidateIdx
                            break
                        }
                    }
                }
            }
            if (dupIdx < 0) {
                for (idx in windowStart until kept.size) {
                    val existing = kept[idx]
                    val deltaMs = normalizedMsg.timestamp - existing.timestamp
                    val withinWindow = deltaMs <= DEDUP_WINDOW_MS || isSameCalendarDayAndMinute(existing.timestamp, normalizedMsg.timestamp, zoneId)
                    if (!withinWindow &&
                        !keptHasPoll[idx] &&
                        !msgHasPoll &&
                        !keptIsLoc[idx] &&
                        !msgIsLoc &&
                        !(keptSubstantial[idx] && msgIsSubstantial) &&
                        existing.attachments.isEmpty() &&
                        normalizedMsg.attachments.isEmpty()
                    ) {
                        continue
                    }
                    val sameOrLegacyOrdinal = existing.occurrenceOrdinal == normalizedMsg.occurrenceOrdinal ||
                        (existing.occurrenceOrdinal <= 1 && normalizedMsg.occurrenceOrdinal <= 1)
                    val matched = (
                        !existing.isDeleted &&
                            !normalizedMsg.isDeleted &&
                            (keptHasPoll[idx] || msgHasPoll) &&
                            isSameNormalizedGroup(existing.groupName, normalizedMsg.groupName) &&
                            isCompatiblePollMatch(
                                existing = existing,
                                otherGroup = normalizedMsg.groupName,
                                otherSender = normalizedMsg.senderName,
                                otherText = normalizedMsg.messageText,
                                otherTimestamp = normalizedMsg.timestamp,
                                otherAtts = normalizedMsg.attachments,
                                zoneId = zoneId
                            )
                        ) ||
                        (deltaMs <= ALBUM_CAPTIONED_DUP_WINDOW_MS && canMergeStoredAlbumPair(existing, normalizedMsg, zoneId)) || (
                        sameOrLegacyOrdinal &&
                            isSameNormalizedGroup(existing.groupName, normalizedMsg.groupName) &&
                            (
                                hasSharedMediaFileOrHash(existing.attachments, normalizedMsg.attachments) ||
                                    ((keptIsLoc[idx] || msgIsLoc) && isSameLocationPinInWindow(
                                        groupName = existing.groupName,
                                        senderA = existing.senderName,
                                        textA = existing.messageText,
                                        attsA = existing.attachments,
                                        tsA = existing.timestamp,
                                        senderB = normalizedMsg.senderName,
                                        textB = normalizedMsg.messageText,
                                        attsB = normalizedMsg.attachments,
                                        tsB = normalizedMsg.timestamp,
                                        zoneId = zoneId
                                    )) || (
                                    (withinWindow ||
                                        (!existing.isDeleted &&
                                            !normalizedMsg.isDeleted &&
                                            deltaMs <= CROSS_DATE_DEDUP_WINDOW_MS &&
                                            keptSubstantial[idx] &&
                                            msgIsSubstantial)) &&
                                        isCompatibleOrMisattributedSender(
                                            groupName = existing.groupName,
                                            senderA = existing.senderName,
                                            senderB = normalizedMsg.senderName,
                                            textA = existing.messageText,
                                            textB = normalizedMsg.messageText,
                                            attsA = existing.attachments,
                                            attsB = normalizedMsg.attachments,
                                            tsA = existing.timestamp,
                                            tsB = normalizedMsg.timestamp,
                                            zoneId = zoneId
                                        ) &&
                                        (isSameBodyOrAttachment(
                                            textA = existing.messageText,
                                            attsA = existing.attachments,
                                            textB = normalizedMsg.messageText,
                                            attsB = normalizedMsg.attachments
                                        ) || extractCleanerQuoteSuffixBody(
                                            textA = existing.messageText,
                                            textB = normalizedMsg.messageText,
                                            tsA = existing.timestamp,
                                            tsB = normalizedMsg.timestamp,
                                            zoneId = zoneId
                                        ) != null)
                                    )
                                )
                        )
                    if (matched) {
                        dupIdx = idx
                        break
                    }
                }
            }
            if (dupIdx < 0) {
                val newIdx = kept.size
                kept.add(normalizedMsg)
                indexKeptMeta(newIdx, normalizedMsg)
            } else {
                val existing = kept[dupIdx]
                val mergedAtts = deduplicateAttachmentList(existing.attachments + normalizedMsg.attachments)
                val (preferredSender, preferredSelf) = resolvePreferredSenderAndSelf(
                    groupName = existing.groupName,
                    existingSender = existing.senderName,
                    existingIsSelf = existing.isFromSelf,
                    otherSender = normalizedMsg.senderName,
                    otherIsSelf = normalizedMsg.isFromSelf
                )
                val cleanerQuoteSuffix = extractCleanerQuoteSuffixBody(
                    textA = existing.messageText,
                    textB = normalizedMsg.messageText,
                    tsA = existing.timestamp,
                    tsB = normalizedMsg.timestamp,
                    zoneId = zoneId
                )
                val isAlbumMerge = canMergeStoredAlbumPair(existing, normalizedMsg, zoneId)
                val fullerBody = cleanerQuoteSuffix ?: if (isAlbumMerge) {
                    resolveAlbumMergedBody(existing.messageText, normalizedMsg.messageText, false)
                } else {
                    chooseFullerBody(existing.messageText, normalizedMsg.messageText)
                }
                val mergedReplySender = mergeReplyField(existing.replyToSender, normalizedMsg.replyToSender, isSenderField = true)
                val mergedReplyText = mergeReplyField(existing.replyToText, normalizedMsg.replyToText, isSenderField = false)
                val mergedReactions = mergeReactions(existing.reactions, normalizedMsg.reactions)
                val mergedMentions = (existing.mentions + normalizedMsg.mentions).distinct()
                val mergedEdited = existing.isEdited || normalizedMsg.isEdited
                val sameRealNonPlaceholderBody = existing.messageText.isNotBlank() &&
                    normalizedMsg.messageText.isNotBlank() &&
                    !NotificationParser.isDeletedMessagePlaceholder(existing.messageText) &&
                    !NotificationParser.isDeletedMessagePlaceholder(normalizedMsg.messageText) &&
                    normalizeBodyForDedup(existing.messageText).equals(normalizeBodyForDedup(normalizedMsg.messageText), ignoreCase = true)
                val mergedDeleted = if (existing.isDeleted != normalizedMsg.isDeleted && sameRealNonPlaceholderBody) {
                    false
                } else {
                    existing.isDeleted || normalizedMsg.isDeleted
                }
                val mergedDeletedAt = when {
                    !mergedDeleted -> null
                    existing.deletedAt != null && normalizedMsg.deletedAt != null -> minOf(existing.deletedAt, normalizedMsg.deletedAt)
                    else -> existing.deletedAt ?: normalizedMsg.deletedAt
                }
                val finalMergedAtts = if (mergedDeleted && NotificationParser.isDeletedMessagePlaceholder(fullerBody)) {
                    emptyList()
                } else {
                    mergedAtts
                }
                if (finalMergedAtts != existing.attachments ||
                    preferredSender != existing.senderName ||
                    preferredSelf != existing.isFromSelf ||
                    fullerBody != existing.messageText ||
                    mergedReplySender != existing.replyToSender ||
                    mergedReplyText != existing.replyToText ||
                    mergedReactions != existing.reactions ||
                    mergedMentions != existing.mentions ||
                    mergedEdited != existing.isEdited ||
                    mergedDeleted != existing.isDeleted ||
                    mergedDeletedAt != existing.deletedAt
                ) {
                    kept[dupIdx] = existing.copy(
                        senderName = preferredSender,
                        messageText = fullerBody,
                        isFromSelf = preferredSelf,
                        attachments = finalMergedAtts,
                        replyToSender = mergedReplySender,
                        replyToText = mergedReplyText,
                        reactions = mergedReactions,
                        mentions = mergedMentions,
                        isEdited = mergedEdited,
                        isDeleted = mergedDeleted,
                        deletedAt = mergedDeletedAt
                    )
                    indexKeptMeta(dupIdx, kept[dupIdx])
                }
            }
        }
        return kept
    }

    private fun deduplicateAttachmentList(attachments: List<MediaAttachment>): List<MediaAttachment> {
        if (attachments.size <= 1) return attachments
        // If there is a permanent WhatsApp file for a category, drop temporary wa_pic_* / wa_* previews in that category
        val categoriesWithPermanent = attachments
            .filter { !it.fileName.lowercase().startsWith("wa_pic_") && !it.fileName.lowercase().startsWith("wa_") }
            .map { it.category }
            .toSet()
        val filtered = attachments.filter { att ->
            val isTemp = att.fileName.lowercase().startsWith("wa_pic_") || att.fileName.lowercase().startsWith("wa_")
            !(isTemp && att.category in categoriesWithPermanent)
        }
        val result = ArrayList<MediaAttachment>(filtered.size)
        val indexByName = HashMap<String, Int>()
        val seenThumbs = HashSet<String>()
        for (att in filtered) {
            val nameKey = att.fileName.trim().lowercase()
            if (nameKey.isNotEmpty() && nameKey in indexByName) {
                val prevIdx = indexByName[nameKey]!!
                val prev = result[prevIdx]
                if (prev.driveFileId.isNullOrBlank() && !att.driveFileId.isNullOrBlank()) {
                    result[prevIdx] = prev.copy(driveFileId = att.driveFileId)
                }
                continue
            }
            val thumb = att.thumbnailDataUri?.takeIf(String::isNotBlank)
            if (thumb != null && !seenThumbs.add(thumb)) continue
            if (nameKey.isNotEmpty()) {
                indexByName[nameKey] = result.size
            }
            result.add(att)
        }
        return result
    }

    @Synchronized
    fun mergeCandidatesWithExisting(
        candidates: List<ExtractedMessageCandidate>,
        existingMessages: List<CapturedMessage>,
        zoneId: ZoneId = ZoneId.systemDefault(),
        nowMs: Long = System.currentTimeMillis()
    ): MergeResult {
        if (candidates.isEmpty()) {
            return MergeResult(
                mergedExisting = existingMessages,
                newlyInserted = emptyList(),
                changedExistingCount = 0
            )
        }

        val updatedExisting = existingMessages.toMutableList()
        val newlyInserted = mutableListOf<CapturedMessage>()
        val seenIds = existingMessages.mapTo(HashSet()) { it.id }
        val matchedCandidatesByMsgId = LinkedHashMap<String, MutableList<ExtractedMessageCandidate>>()
        var changedExistingCount = 0

        for (candidate in candidates) {
            if (candidate.isDeleted) {
                val eventKey = buildDeleteEventKey(candidate)
                val candWaId = candidate.waMessageId?.trim()?.takeIf { it.isNotBlank() }
                val existingTargetIdx = (if (candWaId != null) {
                    updatedExisting.indexOfFirst { it.waMessageId == candWaId }
                } else -1).takeIf { it >= 0 }
                    ?: findDeletedTargetRowIndex(updatedExisting, candidate, zoneId)
                if (existingTargetIdx >= 0) {
                    val existing = updatedExisting[existingTargetIdx]
                    deleteEventTargetIdsByKey[eventKey] = existing.id
                    val clearedPlaceholderAtts = if (
                        NotificationParser.isDeletedMessagePlaceholder(existing.messageText) &&
                        existing.attachments.isNotEmpty()
                    ) {
                        emptyList()
                    } else {
                        existing.attachments
                    }
                    if (!existing.isDeleted || clearedPlaceholderAtts != existing.attachments) {
                        updatedExisting[existingTargetIdx] = existing.copy(
                            attachments = clearedPlaceholderAtts,
                            isDeleted = true,
                            deletedAt = existing.deletedAt ?: nowMs
                        )
                        changedExistingCount++
                    }
                    continue
                }

                val newTargetIdx = (if (candWaId != null) {
                    newlyInserted.indexOfFirst { it.waMessageId == candWaId }
                } else -1).takeIf { it >= 0 }
                    ?: findDeletedTargetRowIndex(newlyInserted, candidate, zoneId)
                if (newTargetIdx >= 0) {
                    val pending = newlyInserted[newTargetIdx]
                    deleteEventTargetIdsByKey[eventKey] = pending.id
                    val clearedPlaceholderAtts = if (
                        NotificationParser.isDeletedMessagePlaceholder(pending.messageText) &&
                        pending.attachments.isNotEmpty()
                    ) {
                        emptyList()
                    } else {
                        pending.attachments
                    }
                    if (!pending.isDeleted || clearedPlaceholderAtts != pending.attachments) {
                        newlyInserted[newTargetIdx] = pending.copy(
                            attachments = clearedPlaceholderAtts,
                            isDeleted = true,
                            deletedAt = pending.deletedAt ?: nowMs
                        )
                    }
                    continue
                }
            }

            if (candidate.isReactionOnly) {
                val existingReactionIdx = findReactionTargetRowIndex(updatedExisting, candidate, zoneId)
                if (existingReactionIdx >= 0) {
                    val existing = updatedExisting[existingReactionIdx]
                    reactionEventTargetIdsByKey[buildReactionEventKey(candidate)] = existing.id
                    val merged = mergeNotificationSingleReaction(existing.reactions, candidate.reactions)
                    if (merged != existing.reactions) {
                        updatedExisting[existingReactionIdx] = existing.copy(reactions = merged)
                        changedExistingCount++
                    }
                    continue
                }
                val newReactionIdx = findReactionTargetRowIndex(newlyInserted, candidate, zoneId)
                if (newReactionIdx >= 0) {
                    val pending = newlyInserted[newReactionIdx]
                    reactionEventTargetIdsByKey[buildReactionEventKey(candidate)] = pending.id
                    val merged = mergeNotificationSingleReaction(pending.reactions, candidate.reactions)
                    if (merged != pending.reactions) {
                        newlyInserted[newReactionIdx] = pending.copy(reactions = merged)
                    }
                    continue
                }
                // Reaction notification for an uncaptured or deleted message -> do not insert a fake message card
                continue
            }

            val id = createMessageId(
                groupName = candidate.groupName,
                senderName = candidate.senderName,
                messageText = candidate.messageText,
                timestamp = candidate.timestamp
            )
            val candReactionsNorm = ReactionFormatter.normalize(candidate.reactions)
                ?: candidate.reactions?.trim()?.takeIf { it.isNotBlank() }

            val isPollOrEditCand = candidate.isEdited ||
                NotificationParser.extractPollQuestion(candidate.messageText) != null
            val isImageAlbumCandidate = !candidate.isDeleted &&
                !candidate.isReactionOnly &&
                (candidate.hasPictureExtra ||
                    candidate.expectedAlbumCount >= 2 ||
                    candidate.mediaMimeType?.startsWith("image/", ignoreCase = true) == true ||
                    isImageSignalText(candidate.messageText))
            val canMergeIntoAlbumBurst = isImageAlbumCandidate &&
                (findAlbumMergeRowIndex(updatedExisting, candidate) >= 0 ||
                    findAlbumMergeRowIndex(newlyInserted, candidate) >= 0)
            val allowNewOccurrenceInsert = if (!isPollOrEditCand &&
                !canMergeIntoAlbumBurst &&
                !candidate.isDeleted &&
                !candidate.isReactionOnly &&
                candidate.occurrenceIndex > 1
            ) {
                val existingMatchesCount = updatedExisting.count { ex ->
                    !ex.isDeleted && (ex.id == id || candidateMatchesExistingRow(ex, candidate, zoneId))
                }
                val newMatchesCount = newlyInserted.count { ex ->
                    !ex.isDeleted && (ex.id == id || candidateMatchesExistingRow(ex, candidate, zoneId))
                }
                candidate.occurrenceIndex > (existingMatchesCount + newMatchesCount)
            } else {
                false
            }

            val existingIdx = if (allowNewOccurrenceInsert) {
                -1
            } else if (id in seenIds) {
                updatedExisting.indexOfFirst { it.id == id }
                    .takeIf { it >= 0 }
                    ?: findMatchingRowIndex(updatedExisting, candidate, zoneId)
            } else {
                findMatchingRowIndex(updatedExisting, candidate, zoneId)
            }
            if (existingIdx >= 0) {
                val existing = updatedExisting[existingIdx]
                matchedCandidatesByMsgId.getOrPut(existing.id) { mutableListOf() }.add(candidate)
                val isExactEditUpdate = isExactTimestampTextEdit(existing, candidate)
                val isEditUpdate = !existing.isDeleted && (candidate.isEdited || isExactEditUpdate)
                val isAlbumUpdate = findAlbumMergeRowIndex(listOf(existing), candidate) == 0
                val fullerBody = when {
                    isEditUpdate && candidate.messageText.isNotBlank() ->
                        NotificationParser.cleanMessageText(candidate.messageText)
                    isAlbumUpdate ->
                        resolveAlbumMergedBody(existing.messageText, candidate.messageText, candidate.hasPictureExtra)
                    else ->
                        chooseFullerBody(
                            existingText = existing.messageText,
                            candidateText = candidate.messageText,
                            candidateHasPictureExtra = candidate.hasPictureExtra,
                            allowPollSelectionClear = !candidate.hasExactMessageTimestamp
                        )
                }
                val isVoteNotif = NotificationParser.isVotedInPollNotification(candidate.messageText) &&
                    isSamePoll(existing.messageText, candidate.messageText)
                val (preferredSender, preferredSelf) = if (isVoteNotif) {
                    existing.senderName to existing.isFromSelf
                } else {
                    resolvePreferredSenderAndSelf(
                        groupName = existing.groupName,
                        existingSender = existing.senderName,
                        existingIsSelf = existing.isFromSelf,
                        otherSender = candidate.senderName,
                        otherIsSelf = candidate.isFromSelf
                    )
                }
                val mergedReplySender = mergeReplyField(existing.replyToSender, candidate.replyToSender, isSenderField = true)
                val mergedReplyText = mergeReplyField(existing.replyToText, candidate.replyToText, isSenderField = false)
                val mergedReactions = mergeReactions(existing.reactions, candReactionsNorm)
                val mergedMentions = (existing.mentions + candidate.mentions).distinct()
                val nextEdited = existing.isEdited ||
                    (isEditUpdate && normalizeBodyForDedup(fullerBody) != normalizeBodyForDedup(existing.messageText))
                val shouldClearFalseDeleted = isLiveRecoveryForDeletedRow(existing, candidate)
                val nextDeleted = if (shouldClearFalseDeleted) false else existing.isDeleted
                val nextDeletedAt = if (shouldClearFalseDeleted) null else existing.deletedAt
                val existingHasSyntheticTs = existing.id in nonExactTimestampIds ||
                    (existing.timestamp >= 0L && (existing.timestamp % 60_000L) < 1_000L)
                val nextTimestamp = if (!existing.isDeleted &&
                    !candidate.isDeleted &&
                    candidate.hasExactMessageTimestamp &&
                    existingHasSyntheticTs &&
                    candidate.timestamp != existing.timestamp &&
                    isSameCalendarDayAndMinute(existing.timestamp, candidate.timestamp, zoneId)
                ) {
                    nonExactTimestampIds.remove(existing.id)
                    candidate.timestamp
                } else {
                    existing.timestamp
                }
                val callForDirection = CallParser.parse(fullerBody)
                val forceSelfForOutgoingCall = callForDirection != null &&
                    !callForDirection.type.isMissed &&
                    (callForDirection.detail.equals("No answer", ignoreCase = true) ||
                        callForDirection.detail.equals("Cancelled", ignoreCase = true)) &&
                    (existing.isFromSelf || candidate.isFromSelf)
                val resolvedSender = if (forceSelfForOutgoingCall) "You" else preferredSender
                val resolvedSelf = if (forceSelfForOutgoingCall) true else preferredSelf
                if (fullerBody != existing.messageText ||
                    resolvedSender != existing.senderName ||
                    resolvedSelf != existing.isFromSelf ||
                    nextTimestamp != existing.timestamp ||
                    mergedReplySender != existing.replyToSender ||
                    mergedReplyText != existing.replyToText ||
                    mergedReactions != existing.reactions ||
                    mergedMentions != existing.mentions ||
                    nextEdited != existing.isEdited ||
                    nextDeleted != existing.isDeleted ||
                    nextDeletedAt != existing.deletedAt
                ) {
                    updatedExisting[existingIdx] = existing.copy(
                        senderName = resolvedSender,
                        messageText = fullerBody,
                        timestamp = nextTimestamp,
                        isFromSelf = resolvedSelf,
                        replyToSender = mergedReplySender,
                        replyToText = mergedReplyText,
                        reactions = mergedReactions,
                        mentions = mergedMentions,
                        isEdited = nextEdited,
                        isDeleted = nextDeleted,
                        deletedAt = nextDeletedAt
                    )
                    changedExistingCount++
                }
                continue
            }
            val newIdx = if (allowNewOccurrenceInsert) {
                -1
            } else if (id in seenIds) {
                newlyInserted.indexOfFirst { it.id == id }
                    .takeIf { it >= 0 }
                    ?: findMatchingRowIndex(newlyInserted, candidate, zoneId)
            } else {
                findMatchingRowIndex(newlyInserted, candidate, zoneId)
            }
            if (newIdx >= 0) {
                val existing = newlyInserted[newIdx]
                matchedCandidatesByMsgId.getOrPut(existing.id) { mutableListOf() }.add(candidate)
                val isExactEditUpdate = isExactTimestampTextEdit(existing, candidate)
                val isEditUpdate = !existing.isDeleted && (candidate.isEdited || isExactEditUpdate)
                val isAlbumUpdate = findAlbumMergeRowIndex(listOf(existing), candidate) == 0
                val fullerBody = when {
                    isEditUpdate && candidate.messageText.isNotBlank() ->
                        NotificationParser.cleanMessageText(candidate.messageText)
                    isAlbumUpdate ->
                        resolveAlbumMergedBody(existing.messageText, candidate.messageText, candidate.hasPictureExtra)
                    else ->
                        chooseFullerBody(
                            existingText = existing.messageText,
                            candidateText = candidate.messageText,
                            candidateHasPictureExtra = candidate.hasPictureExtra,
                            allowPollSelectionClear = !candidate.hasExactMessageTimestamp
                        )
                }
                val isVoteNotif = NotificationParser.isVotedInPollNotification(candidate.messageText) &&
                    isSamePoll(existing.messageText, candidate.messageText)
                val (preferredSender, preferredSelf) = if (isVoteNotif) {
                    existing.senderName to existing.isFromSelf
                } else {
                    resolvePreferredSenderAndSelf(
                        groupName = existing.groupName,
                        existingSender = existing.senderName,
                        existingIsSelf = existing.isFromSelf,
                        otherSender = candidate.senderName,
                        otherIsSelf = candidate.isFromSelf
                    )
                }
                val mergedReplySender = mergeReplyField(existing.replyToSender, candidate.replyToSender, isSenderField = true)
                val mergedReplyText = mergeReplyField(existing.replyToText, candidate.replyToText, isSenderField = false)
                val mergedReactions = mergeReactions(existing.reactions, candReactionsNorm)
                val mergedMentions = (existing.mentions + candidate.mentions).distinct()
                val nextEdited = existing.isEdited ||
                    (isEditUpdate && normalizeBodyForDedup(fullerBody) != normalizeBodyForDedup(existing.messageText))
                val shouldClearFalseDeleted = isLiveRecoveryForDeletedRow(existing, candidate)
                val nextDeleted = if (shouldClearFalseDeleted) false else existing.isDeleted
                val nextDeletedAt = if (shouldClearFalseDeleted) null else existing.deletedAt
                if (fullerBody != existing.messageText ||
                    preferredSender != existing.senderName ||
                    preferredSelf != existing.isFromSelf ||
                    mergedReplySender != existing.replyToSender ||
                    mergedReplyText != existing.replyToText ||
                    mergedReactions != existing.reactions ||
                    mergedMentions != existing.mentions ||
                    nextEdited != existing.isEdited ||
                    nextDeleted != existing.isDeleted ||
                    nextDeletedAt != existing.deletedAt
                ) {
                    newlyInserted[newIdx] = existing.copy(
                        senderName = preferredSender,
                        messageText = fullerBody,
                        isFromSelf = preferredSelf,
                        replyToSender = mergedReplySender,
                        replyToText = mergedReplyText,
                        reactions = mergedReactions,
                        mentions = mergedMentions,
                        isEdited = nextEdited,
                        isDeleted = nextDeleted,
                        deletedAt = nextDeletedAt
                    )
                }
                continue
            }
            if (id in seenIds && !allowNewOccurrenceInsert) {
                continue
            }

            if (NotificationParser.isVotedInPollNotification(candidate.messageText)) {
                // Never create a standalone message for a vote notification when the poll question is missing or generic
                continue
            }

            val initialBody = if (NotificationParser.isVotedInPollNotification(candidate.messageText)) {
                val votedQ = NotificationParser.extractPollQuestion(candidate.messageText)!!
                "Poll: $votedQ"
            } else {
                candidate.messageText
            }
            if (!NotificationParser.hasMeaningfulContent(
                    messageText = initialBody,
                    hasMediaPayload = !candidate.mediaUri.isNullOrBlank() || candidate.hasPictureExtra,
                    isDeleted = candidate.isDeleted
                )
            ) {
                continue
            }
            var resolvedTimestamp = candidate.timestamp
            if (!candidate.hasExactMessageTimestamp && resolvedTimestamp >= 0L) {
                val minuteFloor = (resolvedTimestamp / 60_000L) * 60_000L
                val minuteCeiling = minuteFloor + 59_999L
                val collidingTs = HashSet<Long>()
                for (ex in updatedExisting) {
                    if (ex.timestamp in minuteFloor..minuteCeiling &&
                        isSameNormalizedGroup(ex.groupName, candidate.groupName)
                    ) {
                        collidingTs.add(ex.timestamp)
                    }
                }
                for (ni in newlyInserted) {
                    if (ni.timestamp in minuteFloor..minuteCeiling &&
                        isSameNormalizedGroup(ni.groupName, candidate.groupName)
                    ) {
                        collidingTs.add(ni.timestamp)
                    }
                }
                while (resolvedTimestamp in collidingTs && resolvedTimestamp < minuteCeiling) {
                    resolvedTimestamp++
                }
            }
            var finalId = if (resolvedTimestamp == candidate.timestamp) {
                id
            } else {
                createMessageId(
                    groupName = candidate.groupName,
                    senderName = candidate.senderName,
                    messageText = initialBody,
                    timestamp = resolvedTimestamp
                )
            }
            if (allowNewOccurrenceInsert && finalId in seenIds) {
                var offset = candidate.occurrenceIndex.coerceAtLeast(1).toLong()
                while (finalId in seenIds && offset < 500L) {
                    resolvedTimestamp = candidate.timestamp + offset
                    finalId = createMessageId(
                        groupName = candidate.groupName,
                        senderName = candidate.senderName,
                        messageText = initialBody,
                        timestamp = resolvedTimestamp
                    )
                    offset++
                }
            }
            if (!candidate.hasExactMessageTimestamp) {
                nonExactTimestampIds.add(finalId)
            }
            val captured = CapturedMessage(
                id = finalId,
                groupName = candidate.groupName,
                senderName = candidate.senderName,
                messageText = initialBody,
                timestamp = resolvedTimestamp,
                sourcePackage = candidate.sourcePackage,
                isFromSelf = candidate.isFromSelf,
                replyToSender = candidate.replyToSender?.trim()?.takeIf { it.isNotBlank() },
                replyToText = candidate.replyToText?.trim()?.takeIf { it.isNotBlank() },
                reactions = candReactionsNorm,
                isEdited = candidate.isEdited,
                isDeleted = candidate.isDeleted,
                deletedAt = if (candidate.isDeleted) nowMs else null,
                occurrenceOrdinal = candidate.occurrenceIndex.coerceAtLeast(1),
                mentions = candidate.mentions,
                waMessageId = candidate.waMessageId?.trim()?.takeIf { it.isNotBlank() }
            )
            matchedCandidatesByMsgId.getOrPut(finalId) { mutableListOf() }.add(candidate)
            if (candidate.isDeleted) {
                deleteEventTargetIdsByKey[buildDeleteEventKey(candidate)] = finalId
            }
            seenIds.add(finalId)
            newlyInserted.add(captured)
        }

        return MergeResult(
            mergedExisting = updatedExisting,
            newlyInserted = newlyInserted,
            changedExistingCount = changedExistingCount,
            matchedCandidatesByMsgId = matchedCandidatesByMsgId
        )
    }

    @Synchronized
    fun filterNewMessages(
        candidates: List<ExtractedMessageCandidate>,
        existingMessages: List<CapturedMessage>
    ): List<CapturedMessage> {
        return mergeCandidatesWithExisting(candidates, existingMessages).newlyInserted
    }
}

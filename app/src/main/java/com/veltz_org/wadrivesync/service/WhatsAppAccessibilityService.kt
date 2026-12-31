package com.veltz_org.wadrivesync.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.PowerManager
import android.util.Log
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.veltz_org.wadrivesync.data.html.HtmlGenerator
import com.veltz_org.wadrivesync.data.model.CallParser
import com.veltz_org.wadrivesync.data.model.MessageDetectionMode
import com.veltz_org.wadrivesync.data.model.PinnedMessageInfo
import com.veltz_org.wadrivesync.data.model.PollOption
import com.veltz_org.wadrivesync.data.model.PollParser
import com.veltz_org.wadrivesync.data.model.ReactionFormatter
import com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure structure- and text-based AccessibilityService for WhatsApp (`com.whatsapp` and
 * `com.whatsapp.w4b`) with ZERO hardcoded view ID dependencies.
 *
 * Detects active chats and outgoing ("You") messages by inspecting `rootInActiveWindow` geometry,
 * header text nodes, delivery status descriptions, and left/right bubble alignment.
 */
class WhatsAppAccessibilityService : AccessibilityService() {

    internal data class PollLayoutNode(
        val text: String,
        val top: Int,
        val left: Int,
        val centerY: Int,
        val resId: String = "",
        val isCheckedOrSelected: Boolean = false,
        val right: Int = left,
        val rowGroupId: Int = -1,
        val checkControlCenterX: Int? = null
    )

    internal data class ToolbarTitleCandidate(
        val text: String,
        val top: Int,
        val bottom: Int,
        val left: Int = 0,
        val right: Int = 0,
        val resId: String = ""
    )

    internal data class PinnedBannerTextCandidate(
        val text: String,
        val desc: String = "",
        val top: Int,
        val bottom: Int,
        val left: Int = 0,
        val resId: String = "",
        val hasPinSignal: Boolean = false
    )

    companion object {
        private const val TAG = "WAAccessibilityService"
        private const val INSTANT_DEBOUNCE_MS = 250L
        private const val SEND_CLICK_DEBOUNCE_MS = 150L
        private const val BATTERY_SAVER_STATE_CHANGE_DEBOUNCE_MS = 300L
        private const val BATTERY_SAVER_CONTENT_CHANGE_DEBOUNCE_MS = 600L
        private const val BATTERY_SAVER_MAX_DEBOUNCE_WAIT_MS = 1_000L
        private const val INSTANT_MAX_DEBOUNCE_WAIT_MS = 750L
        private const val DISPATCH_COOLDOWN_MS = 3_000L
        private const val SCREEN_SIGNATURE_TTL_MS = 60_000L
        private const val ACCESSIBILITY_BACKFILL_WINDOW_MS = 20 * 60 * 60_000L
        internal const val HEADER_TRANSITION_SETTLE_MS = 350L

        internal data class HeaderTransitionState(
            val confirmedGroup: String? = null,
            val pendingGroup: String? = null,
            val transitionStartedAtMs: Long = 0L
        )

        internal data class HeaderTransitionDecision(
            val allowCaptureNow: Boolean,
            val nextState: HeaderTransitionState,
            val settleDelayMs: Long = 0L
        )

        /**
         * Pure active-chat header transition guard ensuring in-flight scroll/content frames during
         * WhatsApp chat switches NEVER bleed messages from a previous group into the newly opened group.
         */
        internal fun evaluateHeaderTransition(
            previous: HeaderTransitionState,
            observedGroup: String?,
            nowMs: Long,
            settleMs: Long = HEADER_TRANSITION_SETTLE_MS
        ): HeaderTransitionDecision {
            if (observedGroup.isNullOrBlank()) {
                return HeaderTransitionDecision(
                    allowCaptureNow = false,
                    nextState = HeaderTransitionState(
                        confirmedGroup = null,
                        pendingGroup = null,
                        transitionStartedAtMs = nowMs
                    )
                )
            }
            if (previous.confirmedGroup == observedGroup) {
                return HeaderTransitionDecision(
                    allowCaptureNow = true,
                    nextState = HeaderTransitionState(
                        confirmedGroup = observedGroup,
                        pendingGroup = null,
                        transitionStartedAtMs = previous.transitionStartedAtMs
                    )
                )
            }
            if (previous.pendingGroup == observedGroup) {
                val elapsed = (nowMs - previous.transitionStartedAtMs).coerceAtLeast(0L)
                if (elapsed >= settleMs) {
                    return HeaderTransitionDecision(
                        allowCaptureNow = true,
                        nextState = HeaderTransitionState(
                            confirmedGroup = observedGroup,
                            pendingGroup = null,
                            transitionStartedAtMs = previous.transitionStartedAtMs
                        )
                    )
                }
                return HeaderTransitionDecision(
                    allowCaptureNow = false,
                    nextState = previous,
                    settleDelayMs = (settleMs - elapsed).coerceAtLeast(100L)
                )
            }
            return HeaderTransitionDecision(
                allowCaptureNow = false,
                nextState = HeaderTransitionState(
                    confirmedGroup = null,
                    pendingGroup = observedGroup,
                    transitionStartedAtMs = nowMs
                ),
                settleDelayMs = settleMs
            )
        }

        private val COMPOSE_PLACEHOLDER_LABELS = setOf(
            "message",
            "type a message",
            "write a message",
            "write a message...",
            "הודעה",
            "הקלד הודעה",
            "הקלידו הודעה",
            "כתיבת הודעה",
            "כתוב הודעה",
            "add a caption",
            "add a caption...",
            "add a caption…",
            "הוסף כיתוב",
            "הוספת כיתוב"
        )

        internal fun isProfileAvatarResourceId(resId: String?): Boolean {
            if (resId.isNullOrBlank()) return false
            val lower = resId.lowercase(Locale.ROOT)
            return lower.contains("avatar") ||
                lower.contains("profile_photo") ||
                lower.contains("contact_photo") ||
                lower.contains("photo_btn") ||
                lower.contains("sender_photo") ||
                lower.contains("initials")
        }

        private val AVATAR_SENDER_EN_PREFIX_REGEX = Regex(
            "^(?:profile\\s+(?:photo|picture|image)\\s+(?:of|for)\\s+)(.+)$",
            RegexOption.IGNORE_CASE
        )
        private val AVATAR_SENDER_EN_SUFFIX_REGEX = Regex(
            "^(.+?)(?:'s|’s)?\\s+profile\\s+(?:photo|picture|image)$",
            RegexOption.IGNORE_CASE
        )
        private val AVATAR_SENDER_HE_REGEX = Regex(
            "^(?:תמונת\\s+ה?פרופיל\\s+של\\s+)(.+)$"
        )

        internal fun extractSenderFromAvatarDesc(rawDesc: String?): String? {
            if (rawDesc.isNullOrBlank()) return null
            val cleaned = NotificationParser.cleanBiDi(rawDesc).trim()
            if (cleaned.isBlank()) return null
            val extracted = AVATAR_SENDER_EN_PREFIX_REGEX.matchEntire(cleaned)?.groupValues?.get(1)
                ?: AVATAR_SENDER_EN_SUFFIX_REGEX.matchEntire(cleaned)?.groupValues?.get(1)
                ?: AVATAR_SENDER_HE_REGEX.matchEntire(cleaned)?.groupValues?.get(1)
                ?: return null
            val candidate = NotificationParser.cleanSenderName(extracted).trim()
            if (candidate.isBlank() || candidate.length > 60) return null
            val lower = candidate.lowercase(Locale.ROOT)
            if (lower in setOf("you", "me", "אני", "group", "קבוצה", "contact", "איש קשר")) return null
            return candidate
        }

        internal fun isWhatsAppPackageName(packageName: String?): Boolean =
            packageName == "com.whatsapp" || packageName == "com.whatsapp.w4b"

        internal fun isTransientOverlayPackageName(pkg: String?): Boolean {
            if (pkg.isNullOrBlank()) return false
            val lower = pkg.lowercase(Locale.ROOT)
            return lower.contains("inputmethod") ||
                lower.contains("keyboard") ||
                lower.contains("gboard") ||
                lower.contains("latin") ||
                lower.contains("swiftkey") ||
                lower.contains("honeyboard")
        }

        internal fun shouldSkipForForegroundPackage(activeWindowPkg: String?): Boolean {
            if (activeWindowPkg.isNullOrBlank()) return false
            return !isWhatsAppPackageName(activeWindowPkg) && !isTransientOverlayPackageName(activeWindowPkg)
        }

        internal data class PollTextNode(
            val text: String,
            val rect: Rect,
            val resId: String = "",
            val isCheckedOrSelected: Boolean = false,
            val rowGroupId: Int = -1,
            val checkControlCenterX: Int? = null
        )

        internal fun buildStructuredPollBody(
            questionCandidates: List<PollTextNode>,
            contentNodes: List<PollTextNode>,
            checkedOptionRects: List<Rect>,
            isRtlLayout: Boolean = false
        ): String? = buildStructuredPollBodyFromLayout(
            questionCandidates = questionCandidates.map {
                PollLayoutNode(
                    text = it.text,
                    top = it.rect.top,
                    left = it.rect.left,
                    centerY = it.rect.centerY(),
                    resId = it.resId,
                    isCheckedOrSelected = it.isCheckedOrSelected,
                    right = it.rect.right,
                    rowGroupId = it.rowGroupId,
                    checkControlCenterX = it.checkControlCenterX
                )
            },
            contentNodes = contentNodes.map {
                PollLayoutNode(
                    text = it.text,
                    top = it.rect.top,
                    left = it.rect.left,
                    centerY = it.rect.centerY(),
                    resId = it.resId,
                    isCheckedOrSelected = it.isCheckedOrSelected,
                    right = it.rect.right,
                    rowGroupId = it.rowGroupId,
                    checkControlCenterX = it.checkControlCenterX
                )
            },
            checkedBandCenterYs = checkedOptionRects.map { it.centerY() },
            isRtlLayout = isRtlLayout
        )

        private fun isExplicitVoteCountResId(resId: String): Boolean {
            if (resId.isBlank()) return false
            val lower = resId.lowercase(Locale.ROOT)
            return lower.contains("vote_count") ||
                lower.contains("votes_count") ||
                lower.contains("poll_option_count") ||
                lower.contains("poll_option_vote") ||
                lower.endsWith(":id/count")
        }

        private fun isExplicitOptionLabelResId(resId: String): Boolean {
            if (resId.isBlank()) return false
            val lower = resId.lowercase(Locale.ROOT)
            return lower.contains("poll_option_text") ||
                lower.contains("option_text") ||
                lower.contains("option_label") ||
                lower.contains("option_title") ||
                lower.contains("poll_option_name")
        }

        internal fun buildStructuredPollBodyFromLayout(
            questionCandidates: List<PollLayoutNode>,
            contentNodes: List<PollLayoutNode>,
            checkedBandCenterYs: List<Int>,
            isRtlLayout: Boolean = false
        ): String? {
            val subtitleNode = contentNodes
                .sortedWith(compareBy<PollLayoutNode> { it.top }.thenBy { it.left })
                .firstOrNull { PollParser.classifySelectionSubtitle(NotificationParser.cleanBiDi(it.text)) != null }
            val selectionSubtitle = subtitleNode?.let {
                PollParser.classifySelectionSubtitle(NotificationParser.cleanBiDi(it.text))
            }
            val cleanedNodes = contentNodes.mapNotNull { node ->
                val cleaned = NotificationParser.cleanBiDi(node.text).trim()
                if (cleaned.isBlank() || PollParser.isUiHintLine(cleaned)) {
                    null
                } else {
                    node.copy(text = cleaned)
                }
            }
            if (cleanedNodes.isEmpty()) return null

            val explicitQuestion = questionCandidates.firstOrNull { n ->
                val lower = n.resId.lowercase(Locale.ROOT)
                (lower.contains("poll_name") ||
                    lower.contains("poll_question") ||
                    lower.contains("poll_title") ||
                    lower.endsWith(":id/poll_header")) &&
                    !PollParser.isUiHintLine(n.text)
            }?.let { n -> n.copy(text = NotificationParser.cleanBiDi(n.text).trim()) }
            val ordered = cleanedNodes.sortedWith(compareBy<PollLayoutNode> { it.top }.thenBy { it.left })
            val questionNode = explicitQuestion
                ?: ordered.firstOrNull {
                    !PollParser.isUiHintLine(it.text) &&
                        it.rowGroupId < 0 &&
                        !isExplicitOptionLabelResId(it.resId) &&
                        (subtitleNode == null || it.centerY < subtitleNode.centerY - 4)
                }
                ?: ordered.firstOrNull {
                    !PollParser.isUiHintLine(it.text) &&
                        it.rowGroupId < 0 &&
                        !isExplicitOptionLabelResId(it.resId)
                }
                ?: ordered.firstOrNull { !PollParser.isUiHintLine(it.text) }
                ?: return null
            val rawQuestion = questionNode.text
                .replace(PollParser.POLL_HEADER_PREFIX_REGEX, "")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
            if (rawQuestion.isBlank() || PollParser.isUiHintLine(rawQuestion)) return null

            var removedQuestion = false
            val remaining = ordered.filter { node ->
                if (!removedQuestion &&
                    node.top == questionNode.top &&
                    node.left == questionNode.left &&
                    node.text == questionNode.text &&
                    node.rowGroupId == questionNode.rowGroupId
                ) {
                    removedQuestion = true
                    false
                } else {
                    node.top >= questionNode.top - 4
                }
            }

            // Group nodes by option row using strict vertical (Y) band clustering with rowGroupId assist
            val rows = mutableListOf<MutableList<PollLayoutNode>>()
            for (node in remaining) {
                val targetRow = rows.firstOrNull { row ->
                    val avgY = row.map { it.centerY }.average()
                    val dy = kotlin.math.abs(node.centerY - avgY)
                    val shareGroupId = node.rowGroupId >= 0 && row.any { it.rowGroupId == node.rowGroupId }

                    if (shareGroupId && dy <= 30.0) {
                        return@firstOrNull true
                    }
                    if (row.any { isExplicitOptionLabelResId(it.resId) } && isExplicitOptionLabelResId(node.resId)) {
                        return@firstOrNull false
                    }
                    if (row.any { isExplicitVoteCountResId(it.resId) } && isExplicitVoteCountResId(node.resId)) {
                        return@firstOrNull false
                    }
                    val nodeIsCountToken = PollParser.parseVoteCountToken(node.text) != null &&
                        !isExplicitOptionLabelResId(node.resId)
                    val hasPeerOnSameLine = remaining.any { other ->
                        other !== node &&
                            kotlin.math.abs(other.centerY - node.centerY) <= 14
                    }
                    when {
                        dy <= 24.0 -> true
                        dy <= 58.0 &&
                            row.size == 1 &&
                            nodeIsCountToken &&
                            !hasPeerOnSameLine -> true
                        else -> false
                    }
                }
                if (targetRow != null) {
                    targetRow.add(node)
                } else {
                    rows.add(mutableListOf(node))
                }
            }

            val options = mutableListOf<PollOption>()
            for (row in rows) {
                var optionLabel: String? = null
                var optionVotes = 0
                var selected = row.any { it.isCheckedOrSelected } || row.any { node ->
                    checkedBandCenterYs.any { chkY ->
                        kotlin.math.abs(chkY - node.centerY) <= 55
                    }
                }

                // Separate the vote-count node from option-label node(s), including numeric options (e.g., "2" with "1" vote)
                val countNode: PollLayoutNode? = when {
                    row.size < 2 -> null
                    row.any { isExplicitVoteCountResId(it.resId) } &&
                        row.any { !isExplicitVoteCountResId(it.resId) } -> {
                        row.firstOrNull { isExplicitVoteCountResId(it.resId) && PollParser.parseVoteCountToken(it.text) != null }
                    }
                    row.any { isExplicitOptionLabelResId(it.resId) } &&
                        row.any { !isExplicitOptionLabelResId(it.resId) && PollParser.parseVoteCountToken(it.text) != null } -> {
                        row.firstOrNull { !isExplicitOptionLabelResId(it.resId) && PollParser.parseVoteCountToken(it.text) != null }
                    }
                    row.any { PollParser.parseVoteCountToken(it.text) != null } &&
                        row.any { PollParser.parseVoteCountToken(it.text) == null } -> {
                        null // handled per-item below so multi-piece labels keep combining cleanly
                    }
                    row.all { PollParser.parseVoteCountToken(it.text) != null } -> {
                        val unitVoteNode = row.firstOrNull { !DIGITS_ONLY_REGEX.matches(it.text.trim()) }
                        if (unitVoteNode != null) {
                            unitVoteNode
                        } else {
                            val checkCenterX = row.firstNotNullOfOrNull { it.checkControlCenterX }
                            when {
                                checkCenterX != null -> row.maxByOrNull { item ->
                                    kotlin.math.abs(((item.left + item.right) / 2) - checkCenterX)
                                }
                                isRtlLayout -> row.minByOrNull { it.left }
                                else -> row.maxByOrNull { it.left }
                            }
                        }
                    }
                    else -> null
                }

                val labelParts = mutableListOf<String>()
                for (item in row) {
                    val countVal = PollParser.parseVoteCountToken(item.text)
                    val isThisCountNode = when {
                        countNode != null -> item === countNode
                        else -> countVal != null &&
                            row.any { it !== item && PollParser.parseVoteCountToken(it.text) == null }
                    }
                    if (isThisCountNode && countVal != null) {
                        optionVotes = countVal
                    } else {
                        var piece = item.text
                        if (piece.startsWith("✓") || piece.startsWith("✔") || piece.startsWith("☑")) {
                            selected = true
                            piece = piece.drop(1).trim()
                        }
                        if (piece.isNotBlank() && !PollParser.isUiHintLine(piece)) {
                            labelParts.add(piece)
                        }
                    }
                }
                if (labelParts.isNotEmpty()) {
                    optionLabel = labelParts.joinToString(" ").trim()
                }
                if (!optionLabel.isNullOrBlank()) {
                    // An option explicitly displaying 0 votes cannot simultaneously be voted/selected by the user
                    val hasExplicitZeroCount = optionVotes == 0 && row.any { PollParser.parseVoteCountToken(it.text) == 0 }
                    val resolvedSelected = if (hasExplicitZeroCount) false else selected
                    options.add(
                        PollOption(
                            label = optionLabel,
                            votes = optionVotes,
                            isSelected = resolvedSelected
                        )
                    )
                }
            }

            return PollParser.formatPollText(rawQuestion, options, selectionSubtitle).takeIf { it.isNotBlank() }
        }

        private val SUPPORTED_PACKAGES = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b"
        )

        private val DELIVERY_STATUS_KEYWORDS = listOf(
            "sent",
            "delivered",
            "read",
            "played",
            "pending",
            "sending",
            "waiting",
            "seen",
            "double check",
            "blue check",
            "checkmark",
            "נשלח",
            "נשלחה",
            "נמסר",
            "נמסרה",
            "נקרא",
            "נקראה",
            "הושמע",
            "הושמעה",
            "ממתין",
            "בהמתנה",
            "בשליחה",
            "וי כחול",
            "שני וי"
        )
        private val DELIVERY_STATUS_REGEX = Regex(
            "(?:^|[\\s,.:;!?\\-–·()✓✔])(?:${DELIVERY_STATUS_KEYWORDS.joinToString("|") { Regex.escape(it) }})(?:$|[\\s,.:;!?\\-–·()✓✔])",
            RegexOption.IGNORE_CASE
        )

        private val GENERIC_HOME_HEADERS = setOf(
            "whatsapp",
            "whatsapp business",
            "chats",
            "updates",
            "communities",
            "calls",
            "צ'אטים",
            "עדכונים",
            "קהילות",
            "שיחות",
            "recent chats",
            "frequently contacted",
            "forward to",
            "forward to...",
            "forward to…",
            "send to...",
            "send to…",
            "העברה אל",
            "google map",
            "google maps",
            "marker",
            "צ'אטים אחרונים",
            "אנשי קשר נפוצים",
            "new group",
            "new broadcast",
            "select contact"
        )

        private val SUBTITLE_PREFIXES = listOf(
            "tap here for",
            "tap for",
            "הקש כאן ל",
            "online",
            "available",
            "זמין",
            "זמינה",
            "מחובר",
            "last seen",
            "נראה לאחרונה",
            "typing",
            "מקליד",
            "recording",
            "מקליט"
        )

        private val DATE_DIVIDER_KEYWORDS = setOf(
            "today",
            "yesterday",
            "היום",
            "אתמול"
        )

        private val PAST_DIVIDER_KEYWORDS = setOf(
            "yesterday",
            "אתמול"
        )
        private val PAST_WEEKDAY_OR_MONTH_DIVIDER_REGEX = Regex(
            "^(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|" +
                "יום\\s+(?:ראשון|שני|שלישי|רביעי|חמישי|שישי|שבת)|" +
                "(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\s+\\d{1,2}(?:,?\\s+\\d{2,4})?|" +
                "\\d{1,2}\\s+(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec|בינואר|בפברואר|במרץ|באפריל|במאי|ביוני|ביולי|באוגוסט|בספטמבר|באוקטובר|בנובמבר|בדצמבר).*)$",
            RegexOption.IGNORE_CASE
        )

        private val NON_BODY_METADATA_TAGS = setOf(
            "edited",
            "נערך",
            "forwarded",
            "הועבר"
        )

        private val TIMESTAMP_ONLY_REGEX = Regex(
            "^(?:[✓✔☑]\\s*)*\\d{1,2}:\\d{2}(?:[\\s\\u00A0\\u2007\\u202F]*(?:[APap][Mm]|לפנה[\"״]צ|אחה[\"״]צ))?(?:\\s*[✓✔☑])*$"
        )
        private val EDITED_TIMESTAMP_PREFIX_REGEX = Regex(
            "^(?:edited|נערך)(?:\\s*[•·:]?\\s+|\\s+)",
            RegexOption.IGNORE_CASE
        )
        private val PURE_NUMBER_REGEX = Regex("^\\d{1,4}$")
        private val AUDIO_DURATION_REGEX = Regex("^\\d{1,2}:\\d{2}$")
        private val CLOCK_IN_DESC_REGEX = Regex("\\b(\\d{1,2}:\\d{2}(?:[\\s\\u00A0\\u2007\\u202F]*[APap][Mm])?)\\b")
        private val ALBUM_OVERFLOW_BADGE_REGEX = Regex(
            "^(?:\\+\\s*(\\d{1,3})(?:\\s*(?:more|photos?|images?|media|items?|תמונות|נוספות))?|(\\d{1,3})\\s*\\+|(?:more|עוד)\\s+(\\d{1,3})|(\\d{1,3})\\s+(?:more|נוספות))$",
            RegexOption.IGNORE_CASE
        )
        private val FILE_SIZE_REGEX = Regex("^\\d+(?:\\.\\d+)?\\s*(?:B|KB|MB|GB|TB|בייטים|ק\"ב|מ\"ב|ג\"ב)$", RegexOption.IGNORE_CASE)
        internal val POLL_VOTE_COUNT_HINT_REGEX = Regex(
            "(?:^|[\\s·•,(])(?:\\d+\\s+(?:votes?|הצבעות|קולות)|no\\s+votes(?:\\s+yet)?|אין\\s+הצבעות(?:\\s+עדיין)?|עדיין\\s+אין\\s+הצבעות|(?:1|אחת)\\s+הצבעה|קול\\s+אחד)(?:$|[\\s·•,)])",
            RegexOption.IGNORE_CASE
        )
        private val UNREAD_DIVIDER_REGEX = Regex("^\\d+\\s+(?:unread messages?|הודעות שלא נקראו)$", RegexOption.IGNORE_CASE)
        private val FULL_DATE_DIVIDER_REGEX = Regex("^\\d{1,2}[./-]\\d{1,2}[./-]\\d{2,4}$")
        private val MULTI_SPACE_REGEX = Regex("\\s+")
        private val DIGITS_ONLY_REGEX = Regex("^\\d+$")
        private val GIF_WORD_REGEX = Regex("\\bgif\\b", RegexOption.IGNORE_CASE)
        private val DOC_PAGES_LINE_REGEX = Regex("^\\d+\\s+(?:page|pages|עמוד|עמודים)(?:\\s*[·•].*)?$", RegexOption.IGNORE_CASE)
        private val LOCATION_HINT_PREFIX_REGEX = Regex(
            "^(?:📍|📌|location\\s+shared|shared(?:\\s+a)?\\s+location|pinned\\s+location|live\\s+location|current\\s+location|location|tap\\s+to\\s+view(?:\\s+location)?|google\\s+maps?|static\\s+map|map\\s+view|map\\s+marker|marker|map|מיקום\\s+משותף|מיקום\\s+חי|מיקום\\s+נוכחי|מיקום\\s+מוצמד|נשלח\\s+מיקום|מיקום|מפת\\s+גוגל|מפה|סמן)\\s*[:\\-–·,.]?\\s*",
            RegexOption.IGNORE_CASE
        )
        private val POSITIVE_SELECTION_DESC_REGEX = Regex("(?:^|[,\\s·])(?:selected|checked|נבחר|נבחרה|סומן|סומנה|הצבעת)(?:$|[,\\s·])")
        private val POLL_DESC_STATE_STRIP_REGEX = Regex(
            "(?:^|[,·|])\\s*(?:not\\s+selected|unselected|unchecked|not\\s+checked|selected|voted|checked|לא\\s+נבחר|לא\\s+סומן|נבחר|סומן)(?=\\s*(?:[,·|]|$))",
            RegexOption.IGNORE_CASE
        )
        private val POLL_DESC_VOTES_SUFFIX_REGEX = Regex(
            "\\s*[,·|]\\s*(?:\\d{1,5}\\s*(?:votes?|קולות?|הצבעות?)|(?:קול\\s+אחד|one\\s+vote))\\s*$",
            RegexOption.IGNORE_CASE
        )
        private val POLL_DESC_EDGE_PUNCT_REGEX = Regex("^\\s*[,·|]+|[,·|]+\\s*$")
        private val INLINE_COORD_PAIR_REGEX = Regex("""-?\d{1,2}\.\d{3,}\s*,\s*-?\d{1,3}\.\d{3,}""")
        private val TRAILING_LINE_ARTIFACT_REGEX = Regex("\\s+[•·,:]+$")
        private val TRAILING_BLOCK_ARTIFACT_REGEX = Regex("(?:\\s+[•·\\-–—,:]+)+$")
        private val CLOCK_CHECKMARKS_REGEX = Regex("[✓✔☑]")
        private val CLOCK_SPACES_REGEX = Regex("[\\s\\u00A0\\u2007\\u202F]+")
        private val CLOCK_AMPM_SPACING_REGEX = Regex("(\\d)\\s*([APap][Mm])$")
        private val HHMM_24_FORMATTER = DateTimeFormatter.ofPattern("H:mm", Locale.US)
        private val HHMM_12_FORMATTER = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

        internal fun hasEditedTimestampPrefix(raw: String): Boolean {
            return EDITED_TIMESTAMP_PREFIX_REGEX.containsMatchIn(NotificationParser.cleanBiDi(raw).trim())
        }

        internal fun stripEditedTimestampPrefix(raw: String): String {
            return NotificationParser.cleanBiDi(raw)
                .trim()
                .replace(EDITED_TIMESTAMP_PREFIX_REGEX, "")
                .trim()
        }

        internal fun isReactionResourceId(resId: String): Boolean {
            if (resId.isBlank()) return false
            val lower = resId.lowercase(Locale.ROOT)
            return lower.contains("reaction") &&
                !lower.contains("message_text") &&
                !lower.contains("caption")
        }

        internal fun isQuotedReplyResourceId(resId: String): Boolean {
            if (resId.isBlank()) return false
            val lower = resId.lowercase(Locale.ROOT)
            return lower.contains("quoted") ||
                lower.contains("reply_holder") ||
                lower.contains("reply_container") ||
                lower.contains("reply_preview") ||
                lower.contains("reply_layout") ||
                lower.contains("reply_box") ||
                lower.contains("reply_root") ||
                lower.contains("reply_content") ||
                lower.contains("reply_quote") ||
                lower.contains(":id/quote")
        }

        internal fun isDeliveryStatusIndicator(
            lowerDesc: String,
            lowerResId: String = "",
            className: String = ""
        ): Boolean {
            val isNonTextIconView = className.contains("ImageView", ignoreCase = true) ||
                (!className.contains("TextView", ignoreCase = true) && !className.contains("EditText", ignoreCase = true))
            if (isNonTextIconView &&
                (lowerResId.endsWith(":id/status") ||
                    lowerResId.endsWith(":id/msg_status") ||
                    lowerResId.endsWith(":id/status_icon") ||
                    lowerResId.endsWith(":id/tick") ||
                    lowerResId.endsWith("_status") ||
                    lowerResId.contains("delivery_status") ||
                    lowerResId.contains("message_status") ||
                    lowerResId.contains("status_indicator") ||
                    lowerResId.contains("read_receipt") ||
                    lowerResId.contains("message_tick")) &&
                !lowerResId.contains("contact_status")
            ) {
                return true
            }
            if (lowerDesc.isBlank()) return false
            if (lowerDesc.contains('✓') || lowerDesc.contains('✔')) return true
            return DELIVERY_STATUS_REGEX.containsMatchIn(lowerDesc)
        }

        internal fun isRowInChatViewport(
            rowTop: Int,
            rowBottom: Int,
            minMessageTop: Int,
            maxMessageBottom: Int
        ): Boolean {
            if (rowBottom <= minMessageTop || rowTop >= maxMessageBottom) return false
            val visibleSpan = minOf(rowBottom, maxMessageBottom) - maxOf(rowTop, minMessageTop - 24)
            return visibleSpan >= 24
        }

        internal fun isRelevantSendOrChatClick(
            eventDesc: String?,
            eventText: String?,
            nodeDesc: String?,
            nodeResId: String?,
            nodeIsCheckable: Boolean,
            hasActiveTrackedChat: Boolean
        ): Boolean {
            val resLower = nodeResId?.lowercase(Locale.ROOT).orEmpty()
            if (resLower.contains("view_votes") ||
                resLower.contains("poll_details") ||
                resLower.contains("poll_voters")
            ) {
                return false
            }
            for (raw in listOf(eventDesc, eventText, nodeDesc)) {
                val lower = raw?.let { NotificationParser.cleanBiDi(it).lowercase(Locale.ROOT).trim() }.orEmpty()
                if (lower in setOf("view votes", "see votes", "show votes", "tap to view votes", "הצג הצבעות", "הצגת הצבעות", "צפייה בהצבעות")) {
                    return false
                }
            }
            if (hasActiveTrackedChat) return true
            if (resLower.endsWith(":id/send") ||
                resLower.endsWith(":id/voice_note_btn") ||
                resLower.contains("poll_option") ||
                nodeIsCheckable
            ) {
                return true
            }
            for (raw in listOf(eventDesc, eventText, nodeDesc)) {
                val lower = raw?.let { NotificationParser.cleanBiDi(it).lowercase(Locale.ROOT).trim() }.orEmpty()
                if (lower.isBlank()) continue
                if (lower == "send" ||
                    lower == "שלח" ||
                    lower == "שליחה" ||
                    lower.contains("send message") ||
                    lower.contains("record voice") ||
                    lower.contains("voice message")
                ) {
                    return true
                }
            }
            return false
        }

        internal fun isStrictlyRightAlignedOutgoing(
            leftSpace: Int,
            rightSpace: Int,
            screenWidth: Int
        ): Boolean {
            return screenWidth > 0 &&
                leftSpace > screenWidth * 0.12f &&
                rightSpace <= screenWidth * 0.18f &&
                rightSpace < leftSpace
        }

        internal fun shouldMarkBubbleAsSelf(
            leftSpace: Int,
            rightSpace: Int,
            screenWidth: Int,
            hasDeliveryStatus: Boolean,
            explicitYouSender: Boolean,
            hasIncomingSenderHeader: Boolean,
            isPollBubble: Boolean = false,
            isCallBubble: Boolean = false,
            isLocationBubble: Boolean = false,
            isContactBubble: Boolean = false,
            isEventBubble: Boolean = false,
            hasProfileAvatar: Boolean = false,
            hasOutgoingResourceId: Boolean = false,
            allowDirectLinkPreviewEdgeFallback: Boolean = false,
            isUiRtl: Boolean = false
        ): Boolean {
            @Suppress("UNUSED_VARIABLE")
            val ignoredLayoutArgs = if (isPollBubble || isCallBubble || isLocationBubble || isContactBubble || isEventBubble) 1 else 0
            // Incoming sender header or profile avatar proves the bubble belongs to another participant.
            if (hasIncomingSenderHeader || hasProfileAvatar) return false
            // Strictly prioritize explicit outgoing confirmation (delivery status icon/desc, explicit "You" header,
            // or outgoing view ID).
            if (hasDeliveryStatus || explicitYouSender || hasOutgoingResourceId) return true
            // Safe layout-direction-aware edge fallback strictly for 1-on-1 rich link-preview bubbles
            // (where WhatsApp sometimes renders the delivery tick via non-accessible compound drawable).
            if (allowDirectLinkPreviewEdgeFallback && screenWidth > 0) {
                val maxFlushEdge = (screenWidth * 0.14f).toInt()
                val minEdgeAsymmetry = (screenWidth * 0.08f).toInt()
                return if (isUiRtl) {
                    leftSpace <= maxFlushEdge && rightSpace >= leftSpace + minEdgeAsymmetry
                } else {
                    rightSpace <= maxFlushEdge && leftSpace >= rightSpace + minEdgeAsymmetry
                }
            }
            return false
        }

        internal fun inferDirectOneToOneFromToolbar(
            toolbarCandidates: List<ToolbarTitleCandidate>,
            observedTitle: String?
        ): Boolean? {
            val cleanTitle = observedTitle?.let { NotificationParser.cleanTitle(it) }?.trim().orEmpty()
            val subtitleCandidates = toolbarCandidates.filter { cand ->
                val txt = NotificationParser.cleanTitle(cand.text).trim()
                txt.isNotBlank() &&
                    !txt.equals(cleanTitle, ignoreCase = true) &&
                    (cand.resId.contains("status", ignoreCase = true) ||
                        cand.resId.contains("subtitle", ignoreCase = true) ||
                        SUBTITLE_PREFIXES.any { txt.startsWith(it, ignoreCase = true) } ||
                        txt.contains(','))
            }
            if (subtitleCandidates.isEmpty()) return null
            for (sub in subtitleCandidates) {
                val lower = NotificationParser.cleanBiDi(sub.text).trim().lowercase(Locale.ROOT)
                if (lower.contains("group info") ||
                    lower.contains("פרטי הקבוצה") ||
                    lower.contains("members") ||
                    lower.contains("חברים") ||
                    lower.contains(',') ||
                    lower.contains("you,") ||
                    lower.contains("את/ה,")
                ) {
                    return false
                }
                if (lower == "online" ||
                    lower == "available" ||
                    lower.startsWith("last seen") ||
                    lower.startsWith("typing") ||
                    lower.startsWith("recording") ||
                    lower.contains("contact info") ||
                    lower.contains("business account") ||
                    lower == "מחובר" ||
                    lower == "מחוברת" ||
                    lower == "זמין" ||
                    lower == "זמינה" ||
                    lower.startsWith("נראה") ||
                    lower.startsWith("נראתה") ||
                    lower.startsWith("מקליד") ||
                    lower.startsWith("מקליט") ||
                    lower.contains("פרטי איש הקשר") ||
                    lower.contains("חשבון עסקי")
                ) {
                    return true
                }
            }
            return null
        }

        internal fun isNonSenderHeuristicCandidate(text: String, resId: String): Boolean {
            val lowerText = NotificationParser.cleanBiDi(text).trim().lowercase(Locale.ROOT)
            val lowerRes = resId.lowercase(Locale.ROOT)
            if (lowerText in NON_BODY_METADATA_TAGS ||
                lowerText == "forwarded many times" ||
                lowerText == "הועבר פעמים רבות" ||
                lowerText == "mentioned all" ||
                lowerText == "mentioned everyone" ||
                lowerText == "@all" ||
                lowerText == "@everyone" ||
                lowerText == "הזכיר את כולם" ||
                lowerText == "תייג את כולם" ||
                lowerText == "@כולם" ||
                lowerText.startsWith("mentioned ") ||
                lowerText.startsWith("forwarded") ||
                lowerText.startsWith("הועבר")
            ) {
                return true
            }
            return lowerRes.contains("forward") ||
                lowerRes.contains("web_page") ||
                lowerRes.contains("link_preview") ||
                lowerRes.contains("snippet") ||
                lowerRes.contains("url") ||
                lowerRes.contains("domain") ||
                lowerRes.contains("title") ||
                lowerRes.contains("description") ||
                lowerRes.contains("caption")
        }

        private val TOOLBAR_BANNER_NON_TITLE_PREFIXES = listOf(
            "pinned",
            "you pinned",
            "הודעה מוצמדת",
            "הצמדת הודעה",
            "מוצמד",
            "in call",
            "tap to return",
            "שיחה פעילה",
            "לחזור לשיחה",
            "end-to-end encrypted",
            "הודעות ושיחות מוצפנות",
            "you, ",
            "את/ה, "
        )

        private val TOOLBAR_BADGE_OR_SYMBOLS_REGEX = Regex("^[\\d+•·.,:\\-–—()\\s]+$")
        private val TOOLBAR_PHONE_LIST_REGEX = Regex("^\\+?\\d[\\d\\s\\-()]{4,},\\s*.+$")
        private val TOOLBAR_NON_CHAT_WORDS = setOf(
            "search",
            "search...",
            "חיפוש",
            "חיפוש...",
            "ask meta ai",
            "ask meta ai or search"
        )

        private val NON_CHAT_OVERLAY_TITLES = setOf(
            "create poll",
            "new poll",
            "edit poll",
            "poll details",
            "poll results",
            "poll votes",
            "view votes",
            "who voted",
            "voters",
            "יצירת סקר",
            "סקר חדש",
            "פרטי הסקר",
            "תוצאות הסקר",
            "פרטי הצבעה",
            "הצבעות בסקר",
            "הצבעות",
            "search",
            "search...",
            "חיפוש",
            "חיפוש...",
            "ask meta ai",
            "ask meta ai or search",
            "send media",
            "gallery",
            "recent",
            "all media",
            "albums",
            "select items",
            "camera",
            "document",
            "documents",
            "browse other docs...",
            "send location",
            "share location",
            "nearby places",
            "select contact",
            "contacts to send",
            "send contacts",
            "select audio",
            "view once",
            "media viewer",
            "add a caption...",
            "גלריה",
            "אחרונים",
            "מדיה",
            "בחר פריטים",
            "מצלמה",
            "מסמכים",
            "מיקום",
            "שלח מיקום",
            "בחר איש קשר",
            "שליחת אנשי קשר",
            "הוסף כיתוב",
            "chat info",
            "group info",
            "contact info",
            "media, links, and docs",
            "starred messages",
            "settings",
            "linked devices",
            "disappearing messages",
            "פרטי קבוצה",
            "פרטי איש קשר",
            "מדיה, קישורים ומסמכים",
            "הודעות מסומנות בכוכב",
            "הגדרות",
            "create event",
            "new event",
            "event details",
            "edit event",
            "יצירת אירוע",
            "אירוע חדש",
            "פרטי האירוע",
            "עריכת אירוע"
        )

        private val NON_CHAT_OVERLAY_PREFIXES = listOf(
            "create poll",
            "new poll",
            "poll results",
            "יצירת סקר",
            "סקר חדש",
            "create event",
            "new event",
            "edit event",
            "יצירת אירוע",
            "אירוע חדש",
            "עריכת אירוע",
            "select items",
            "בחר פריטים",
            "send media",
            "share location",
            "send location",
            "browse other docs",
            "add a caption",
            "הוסף כיתוב"
        )

        private val CONTACT_CARD_BUTTON_LABELS = setOf(
            "view contact",
            "view all",
            "save contact",
            "save",
            "add to contacts",
            "add to group",
            "add contact",
            "add",
            "message",
            "invite to whatsapp",
            "הצג איש קשר",
            "הצג הכל",
            "הצג הכול",
            "שמור איש קשר",
            "שמור",
            "הוסף לאנשי קשר",
            "הוספה לאנשי קשר",
            "הוסף לקבוצה",
            "הוסף",
            "הוספה",
            "הזמנה ל-whatsapp",
            "שליחת הודעה",
            "הודעה"
        )

        private val EVENT_CARD_BUTTON_LABELS = setOf(
            "edit event",
            "event details",
            "view event",
            "add to calendar",
            "עריכת אירוע",
            "פרטי האירוע",
            "הצג אירוע",
            "הוספה ליומן",
            "הוסף ליומן"
        )

        private val ATTACHMENT_PICKER_MENU_LABELS = setOf(
            "document",
            "camera",
            "gallery",
            "audio",
            "location",
            "contact",
            "poll",
            "event",
            "ai images",
            "imagine",
            "מסמך",
            "מצלמה",
            "גלריה",
            "שמע",
            "מיקום",
            "איש קשר",
            "סקר",
            "אירוע"
        )

        internal fun isNonChatOverlayTitle(rawTitle: String?): Boolean {
            if (rawTitle.isNullOrBlank()) return false
            val firstLine = rawTitle.lines().firstOrNull { it.isNotBlank() } ?: return false
            val cleaned = NotificationParser.stripMessageCountSuffix(NotificationParser.cleanTitle(firstLine))
                .lowercase(Locale.ROOT)
                .trim()
            if (cleaned.isBlank()) return false
            return cleaned in NON_CHAT_OVERLAY_TITLES ||
                NON_CHAT_OVERLAY_PREFIXES.any { cleaned.startsWith(it) }
        }

        internal fun isNonChatOverlayResourceId(resId: String): Boolean {
            if (resId.isBlank()) return false
            val lower = resId.lowercase(Locale.ROOT)
            return lower.contains("poll_creator") ||
                lower.contains("create_poll") ||
                lower.contains("poll_details") ||
                lower.contains("poll_votes") ||
                lower.contains("poll_voters") ||
                lower.contains("poll_results") ||
                lower.contains("event_creator") ||
                lower.contains("create_event") ||
                lower.contains("event_details_sheet") ||
                lower.contains("attachment_picker") ||
                lower.contains("attach_menu") ||
                lower.contains("expression_tray") ||
                lower.contains("media_picker") ||
                lower.contains("gallery_picker") ||
                lower.contains("document_picker") ||
                lower.contains("location_picker") ||
                lower.contains("contact_picker") ||
                lower.contains("photo_viewer") ||
                lower.contains("mediaview") ||
                lower.contains("media_view") ||
                lower.contains("image_viewer") ||
                lower.contains("video_viewer")
        }

        private val STRUCTURAL_COMPOSE_DESC_CUES = listOf(
            "voice message",
            "record voice",
            "send",
            "attach",
            "camera",
            "הודעה קולית",
            "הקלט",
            "שלח",
            "שליחה",
            "צרף",
            "מצלמה"
        )

        private val STRUCTURAL_COMPOSE_HINT_CUES = listOf(
            "message",
            "type a message",
            "הודעה",
            "הקלד הודעה",
            "כתיבת הודעה"
        )

        internal data class OpenChatEvaluation(
            val isOpenConversation: Boolean,
            val observedTitle: String?,
            val matchedGroup: String?,
            val rawToolbarTitle: String?,
            val skipDiagnosticReason: String?,
            val pickedHeaderBottom: Int? = null,
            val isNonChatOverlay: Boolean = false
        )

        internal fun isMessageInputClassName(className: String?, isEditable: Boolean): Boolean {
            if (isEditable) return true
            val cls = className.orEmpty()
            return cls.contains("EditText", ignoreCase = true) ||
                cls.contains("AutoCompleteTextView", ignoreCase = true) ||
                cls.contains("MentionableEntry", ignoreCase = true)
        }

        internal fun computeSameMinuteOrderedTimestamp(
            parsedMinuteFloorMs: Long,
            resolvedOccurrenceInMinute: Int,
            prevVisualTsInMinute: Long?,
            nowMs: Long? = null,
            nextVisualStoredTsInMinute: Long? = null,
            maxExistingTsInMinute: Long? = null
        ): Long {
            val minuteCeilingMs = parsedMinuteFloorMs + 59_999L
            val baseClockTs = if (resolvedOccurrenceInMinute > 1) {
                minOf(minuteCeilingMs, parsedMinuteFloorMs + (resolvedOccurrenceInMinute - 1).toLong())
            } else {
                parsedMinuteFloorMs
            }
            val validPrev = prevVisualTsInMinute?.takeIf { it in parsedMinuteFloorMs..minuteCeilingMs }
            val validNext = nextVisualStoredTsInMinute?.takeIf { it in parsedMinuteFloorMs..minuteCeilingMs }
            val validMaxExisting = maxExistingTsInMinute?.takeIf { it in parsedMinuteFloorMs..minuteCeilingMs }

            // If a stored message sits visually BELOW this row in the same minute, keep this row strictly BEFORE it.
            if (validNext != null) {
                val lowerBound = if (validPrev != null) minOf(minuteCeilingMs, validPrev + 1L) else baseClockTs
                val upperBound = (validNext - 1L).coerceAtLeast(parsedMinuteFloorMs)
                return when {
                    lowerBound <= upperBound -> lowerBound
                    validPrev != null -> minOf(minuteCeilingMs, validPrev + 1L)
                    else -> upperBound
                }
            }

            // Otherwise this row is at or after all visible stored rows in this minute.
            var candidate = maxOf(
                baseClockTs,
                validPrev?.let { minOf(minuteCeilingMs, it + 1L) } ?: baseClockTs,
                validMaxExisting?.let { minOf(minuteCeilingMs, it + 1L) } ?: baseClockTs
            )
            // When capturing live in the current clock minute, prefer real current time over minute floor (:00.000)
            // so outgoing messages never jump BEFORE incoming notifications that carried real second precision.
            if (nowMs != null && nowMs in parsedMinuteFloorMs..minuteCeilingMs) {
                candidate = maxOf(candidate, nowMs)
            }
            return candidate.coerceIn(parsedMinuteFloorMs, minuteCeilingMs)
        }

        /**
         * Repairs stored timestamp inversions or identical-timestamp ties among already-stored messages
         * observed visually top-to-bottom within the same clock minute [minuteFloorMs, minuteFloorMs + 59_999L].
         * Returns only IDs whose timestamps must change so exact chronological order is restored.
         */
        internal fun computeSameMinuteVisualOrderRepairs(
            minuteFloorMs: Long,
            visualStoredMessages: List<com.veltz_org.wadrivesync.data.model.CapturedMessage>
        ): Map<String, Long> {
            if (visualStoredMessages.size < 2) return emptyMap()
            val minuteCeilingMs = minuteFloorMs + 59_999L
            val distinctOrdered = visualStoredMessages
                .distinctBy { it.id }
                .filter { it.timestamp in minuteFloorMs..minuteCeilingMs }
            if (distinctOrdered.size < 2) return emptyMap()

            var alreadyStrictlyOrdered = true
            for (i in 0 until distinctOrdered.lastIndex) {
                if (distinctOrdered[i].timestamp >= distinctOrdered[i + 1].timestamp) {
                    alreadyStrictlyOrdered = false
                    break
                }
            }
            if (alreadyStrictlyOrdered) return emptyMap()

            val assigned = LongArray(distinctOrdered.size) { idx -> distinctOrdered[idx].timestamp }
            for (i in 1 until distinctOrdered.size) {
                val prevTs = assigned[i - 1]
                val curTs = assigned[i]
                if (curTs <= prevTs) {
                    assigned[i] = minOf(minuteCeilingMs, prevTs + 1L)
                }
            }
            // If capping at minuteCeilingMs created trailing ties, shift backward while preserving strict order.
            for (i in distinctOrdered.lastIndex - 1 downTo 0) {
                if (assigned[i] >= assigned[i + 1]) {
                    assigned[i] = maxOf(minuteFloorMs, assigned[i + 1] - 1L)
                }
            }
            val repairs = LinkedHashMap<String, Long>()
            for (i in distinctOrdered.indices) {
                val orig = distinctOrdered[i]
                if (assigned[i] != orig.timestamp) {
                    repairs[orig.id] = assigned[i]
                }
            }
            return repairs
        }

        internal fun isAlbumResourceId(resId: String?): Boolean {
            val lower = resId?.lowercase(Locale.ROOT)?.trim().orEmpty()
            if (lower.isEmpty()) return false
            return lower.contains("album") ||
                lower.contains("media_grid") ||
                lower.contains("grid_item") ||
                lower.contains("thumb_0") ||
                lower.contains("thumb_1") ||
                lower.contains("thumb_2") ||
                lower.contains("thumb_3") ||
                lower.contains("thumb_image") ||
                lower.contains("image_holder") ||
                lower.contains("more_media") ||
                lower.contains("more_text") ||
                lower.contains("extra_count") ||
                lower.contains("media_count")
        }

        internal enum class DividerKind { NONE, TODAY, PAST }

        internal fun isDateDividerResourceId(resId: String?): Boolean {
            val lower = resId?.lowercase(Locale.ROOT)?.trim().orEmpty()
            if (lower.isEmpty()) return false
            return lower.contains("date_divider") ||
                lower.contains("conversation_row_date_divider") ||
                lower.endsWith(":id/date_header") ||
                lower.endsWith(":id/divider_text")
        }

        internal fun isMediaQualityOrDownloadOverlay(text: String, resId: String = ""): Boolean {
            val lowerRes = resId.lowercase(Locale.ROOT)
            if (lowerRes.contains("hd_badge") ||
                lowerRes.contains("media_quality") ||
                lowerRes.contains("quality_badge") ||
                lowerRes.endsWith(":id/control_btn") ||
                lowerRes.endsWith(":id/download")
            ) {
                return true
            }
            val clean = NotificationParser.cleanBiDi(text).trim().lowercase(Locale.ROOT)
            return clean == "hd" || clean == "sd" || clean == "download" || clean == "הורד" || clean == "הורדה"
        }

        internal fun classifyDateDividerKind(text: String, resId: String = ""): DividerKind {
            val clean = NotificationParser.cleanBiDi(text).trim()
            if (clean.isEmpty()) return DividerKind.NONE
            val lower = clean.lowercase(Locale.ROOT)
            if (lower == "today" || lower == "היום") return DividerKind.TODAY
            if (lower in PAST_DIVIDER_KEYWORDS ||
                FULL_DATE_DIVIDER_REGEX.matches(clean) ||
                PAST_WEEKDAY_OR_MONTH_DIVIDER_REGEX.matches(clean)
            ) {
                return DividerKind.PAST
            }
            if (isDateDividerResourceId(resId)) {
                return DividerKind.PAST
            }
            return DividerKind.NONE
        }

        internal fun doesDividerImplyPrecedingRowsArePast(kind: DividerKind): Boolean =
            kind == DividerKind.TODAY || kind == DividerKind.PAST

        internal fun computeDetectedAlbumPhotoCount(
            distinctImageTileCount: Int,
            overflowBadgeText: String?,
            textHintCount: Int = 1
        ): Int {
            val cleanOverflow = overflowBadgeText?.let { NotificationParser.cleanBiDi(it).trim() }.orEmpty()
            val overflowMatch = ALBUM_OVERFLOW_BADGE_REGEX.matchEntire(cleanOverflow)
            val extraCount = (1..4).firstNotNullOfOrNull { groupIdx ->
                overflowMatch?.groupValues?.getOrNull(groupIdx)?.takeIf { it.isNotBlank() }?.toIntOrNull()
            } ?: 0
            if (extraCount > 0) {
                val visibleGridTiles = distinctImageTileCount.coerceAtLeast(4)
                return maxOf(visibleGridTiles + extraCount, textHintCount).coerceIn(2, 100)
            }
            return maxOf(distinctImageTileCount, textHintCount, 1).coerceIn(1, 100)
        }

        internal fun isTopToolbarBackControl(
            resId: String,
            contentDesc: String?,
            rectTop: Int,
            rectBottom: Int,
            rectLeft: Int,
            rectRight: Int,
            rootTop: Int,
            rootLeft: Int,
            rootRight: Int,
            screenWidth: Int,
            screenHeight: Int
        ): Boolean {
            if (rectTop < rootTop || rectBottom > rootTop + (screenHeight * 0.18f).toInt()) return false
            if (rectRight <= rootLeft || rectLeft >= rootRight) return false
            val lowerRes = resId.lowercase(Locale.ROOT)
            val lowerDesc = contentDesc?.let { NotificationParser.cleanBiDi(it).lowercase(Locale.ROOT).trim() }.orEmpty()
            val matchesBackCue = lowerDesc.contains("navigate up") ||
                lowerDesc == "back" ||
                lowerDesc.contains("back to") ||
                lowerDesc == "חזרה" ||
                lowerDesc.contains("חזור") ||
                lowerRes.endsWith(":id/back") ||
                lowerRes.endsWith(":id/whatsapp_toolbar_home")
            if (!matchesBackCue) return false
            val edgeBand = (screenWidth * 0.28f).toInt()
            return (rectLeft - rootLeft) <= edgeBand || (rootRight - rectRight) <= edgeBand
        }

        /**
         * Resolves the open-chat toolbar title from visible header text nodes.
         * Prefers `:id/conversation_contact_name`, falling back structurally to the primary
         * `TextView` in the top toolbar (ignoring app headers, search labels, timestamps,
         * subtitles, pinned banners, unread badges, and participant comma lists).
         */
        internal fun pickBestToolbarTitleCandidate(
            candidates: List<ToolbarTitleCandidate>,
            trackedGroups: List<String> = emptyList(),
            preferredTopBandMaxBottom: Int = Int.MAX_VALUE
        ): ToolbarTitleCandidate? {
            fun normalizeCandidate(raw: String, allowEllipsizedTrackedTitle: Boolean = false): String? {
                val firstLine = raw.lines().firstOrNull { it.isNotBlank() } ?: return null
                val cleaned = NotificationParser.stripMessageCountSuffix(
                    NotificationParser.cleanTitle(firstLine)
                )
                if (cleaned.isBlank()) return null
                if (!NotificationParser.isInvalidChatTitle(cleaned)) return cleaned
                // Long group titles ellipsized by WhatsApp's narrow toolbar (e.g. "9th grade English with rev...")
                // fail the generic length>25+"..." guard in isInvalidChatTitle — permit them strictly when
                // they have no comma member list and either come from :id/conversation_contact_name or match a tracked group.
                if (allowEllipsizedTrackedTitle &&
                    !cleaned.contains(',') &&
                    NotificationParser.stripTrailingEllipsisIfPresent(cleaned) != null &&
                    cleaned.length <= 65 &&
                    (trackedGroups.isEmpty() || NotificationParser.matchTrackedGroup(cleaned, trackedGroups) != null)
                ) {
                    return cleaned
                }
                return null
            }

            for (c in candidates) {
                if (!c.resId.endsWith(":id/conversation_contact_name")) continue
                val cleaned = normalizeCandidate(c.text, allowEllipsizedTrackedTitle = true) ?: continue
                return c.copy(text = cleaned)
            }

            val structuralValid = mutableListOf<ToolbarTitleCandidate>()
            for (c in candidates) {
                val cleaned = normalizeCandidate(c.text, allowEllipsizedTrackedTitle = trackedGroups.isNotEmpty()) ?: continue
                val lower = cleaned.lowercase(Locale.ROOT).trim()
                if (lower in GENERIC_HOME_HEADERS ||
                    lower in TOOLBAR_NON_CHAT_WORDS ||
                    lower in NON_CHAT_OVERLAY_TITLES ||
                    NON_CHAT_OVERLAY_PREFIXES.any { lower.startsWith(it) } ||
                    lower == "you" ||
                    lower == "me" ||
                    cleaned == "אני" ||
                    TOOLBAR_BADGE_OR_SYMBOLS_REGEX.matches(cleaned) ||
                    TIMESTAMP_ONLY_REGEX.matches(cleaned) ||
                    UNREAD_DIVIDER_REGEX.matches(cleaned) ||
                    SUBTITLE_PREFIXES.any { lower.startsWith(it) } ||
                    TOOLBAR_BANNER_NON_TITLE_PREFIXES.any { lower.startsWith(it) } ||
                    lower.endsWith(", you") ||
                    lower.endsWith(" and you") ||
                    lower.endsWith("ואת/ה") ||
                    TOOLBAR_PHONE_LIST_REGEX.matches(cleaned)
                ) {
                    continue
                }
                if (cleaned.count { it == ',' } >= 2 || (cleaned.contains(", ") && cleaned.length > 30)) {
                    continue
                }
                structuralValid.add(c.copy(text = cleaned))
            }

            if (structuralValid.isEmpty()) return null
            val minTop = structuralValid.minOf { it.top }
            // Purely geometric selection in top toolbar: never prioritize tracked-group names over actual top header
            return structuralValid.minWithOrNull(
                compareBy<ToolbarTitleCandidate>(
                    { if (it.bottom <= preferredTopBandMaxBottom) 0 else 1 },
                    { if (it.top <= minTop + 28) 0 else 1 },
                    { it.top },
                    { -(it.right - it.left) },
                    { it.text.contains(",") }
                )
            )
        }

        private val PINNED_BANNER_SIGNAL_REGEX = Regex(
            "(?:pinned\\s+(?:message|messages|a\\s+message|by\\b)|you\\s+pinned|הודעה\\s+מוצמדת|הודעות\\s+מוצמדות|הצמדת\\s+הודעה|^pinned$|^pin$|^מוצמד$|^נעיצה$)",
            RegexOption.IGNORE_CASE
        )

        private val PINNED_CHROME_EXACT = setOf(
            "pinned message",
            "pinned messages",
            "pinned",
            "you pinned a message",
            "הודעה מוצמדת",
            "הודעות מוצמדות",
            "מוצמד",
            "unpin",
            "remove",
            "בטל הצמדה",
            "הסר נעיצה",
            "הסרת הצמדה"
        )

        private val PINNED_LABEL_PREFIX_REGEX = Regex(
            "^(?:📌|📍)?\\s*(?:pinned\\s+messages?|you\\s+pinned(?:\\s+a\\s+message)?|הודעה\\s+מוצמדת|הודעות\\s+מוצמדות)\\s*(?:[:\\-–·•]|\\(\\d+(?:/\\d+|\\s+of\\s+\\d+)?\\)|\\d+/\\d+|\\d+\\s+of\\s+\\d+)?\\s*",
            RegexOption.IGNORE_CASE
        )

        private val PINNED_COUNTER_REGEX = Regex("^\\d+\\s*(?:/|of|מתוך)\\s*\\d+$", RegexOption.IGNORE_CASE)

        internal fun isPinnedBannerNodeSignal(text: String, desc: String, resId: String): Boolean {
            val lowerRes = resId.lowercase(Locale.ROOT)
            val combined = "$text\n$desc".lowercase(Locale.ROOT)
            if (combined.contains("pinned location") || combined.contains("מיקום מוצמד")) {
                return false
            }
            if ((lowerRes.contains("pinned_message") ||
                    lowerRes.contains("pinned_banner") ||
                    lowerRes.contains("pin_banner") ||
                    lowerRes.contains("pinned_header") ||
                    lowerRes.contains("pinned_bar") ||
                    lowerRes.contains("pin_bar") ||
                    lowerRes.contains("pin_icon") ||
                    lowerRes.contains("pin_indicator") ||
                    (lowerRes.contains("pinned") && !lowerRes.contains("pinned_location"))) &&
                !lowerRes.contains("avatar") &&
                !lowerRes.contains("map")
            ) {
                return true
            }
            val cleanText = NotificationParser.cleanBiDi(text).trim().lowercase(Locale.ROOT)
            val cleanDesc = NotificationParser.cleanBiDi(desc).trim().lowercase(Locale.ROOT)
            return PINNED_BANNER_SIGNAL_REGEX.containsMatchIn(cleanText) ||
                PINNED_BANNER_SIGNAL_REGEX.containsMatchIn(cleanDesc) ||
                PINNED_BANNER_SIGNAL_REGEX.containsMatchIn(combined)
        }

        internal fun extractPinnedBannerInfo(
            candidates: List<PinnedBannerTextCandidate>,
            toolbarBottom: Int,
            maxBannerBottom: Int
        ): PinnedMessageInfo? {
            if (candidates.isEmpty()) return null
            val inBand = candidates.filter {
                it.top >= toolbarBottom - 10 &&
                    it.bottom <= maxBannerBottom
            }
            val signalNodes = inBand.filter {
                it.hasPinSignal || isPinnedBannerNodeSignal(it.text, it.desc, it.resId)
            }
            if (signalNodes.isEmpty()) return null

            val signalTop = signalNodes.minOf { it.top } - 20
            val signalBottom = signalNodes.maxOf { it.bottom } + 52
            val bannerNodes = inBand
                .filter { it.top >= signalTop && it.bottom <= signalBottom && (it.text.isNotBlank() || it.desc.isNotBlank()) }
                .sortedWith(compareBy<PinnedBannerTextCandidate> { it.top }.thenBy { it.left })

            var extractedSender: String? = null
            var fallbackMediaLabel: String? = null
            val snippetParts = mutableListOf<String>()

            for (node in bannerNodes) {
                val lowerRes = node.resId.lowercase(Locale.ROOT)
                val qDesc = NotificationParser.cleanBiDi(node.desc).lowercase(Locale.ROOT)
                if (qDesc.isNotBlank() && fallbackMediaLabel == null) {
                    fallbackMediaLabel = inferQuotedOrPinnedMediaLabelFromDesc(qDesc, lowerRes)
                }
                var cleaned = NotificationParser.cleanBiDi(node.text)
                    .replace(MULTI_SPACE_REGEX, " ")
                    .trim()
                if (cleaned.isBlank()) continue
                val lower = cleaned.lowercase(Locale.ROOT)
                if (lower in PINNED_CHROME_EXACT ||
                    PINNED_COUNTER_REGEX.matches(cleaned) ||
                    TIMESTAMP_ONLY_REGEX.matches(cleaned) ||
                    SUBTITLE_PREFIXES.any { lower.startsWith(it) } ||
                    lower.startsWith("pinned location") ||
                    lower.startsWith("מיקום מוצמד")
                ) {
                    continue
                }
                cleaned = cleaned.replace(PINNED_LABEL_PREFIX_REGEX, "").trim()
                if (cleaned.isBlank()) continue
                val cleanLower = cleaned.lowercase(Locale.ROOT)
                if (cleanLower in PINNED_CHROME_EXACT || PINNED_COUNTER_REGEX.matches(cleaned)) {
                    continue
                }
                if ((lowerRes.contains("sender") || lowerRes.contains("author") || lowerRes.contains("title")) &&
                    !lowerRes.contains("pinned_message") &&
                    extractedSender == null &&
                    cleaned.length <= 45
                ) {
                    extractedSender = NotificationParser.cleanSenderName(cleaned).ifBlank { cleaned }
                    continue
                }
                if (snippetParts.none { it.equals(cleaned, ignoreCase = true) }) {
                    snippetParts.add(cleaned)
                }
            }

            if (snippetParts.isEmpty() && fallbackMediaLabel != null) {
                snippetParts.add(fallbackMediaLabel)
            }
            if (snippetParts.isEmpty()) return null
            var combinedText = snippetParts.joinToString(" ").trim()
            if (extractedSender == null) {
                val colonIdx = combinedText.indexOf(": ")
                if (colonIdx in 1..40) {
                    val left = combinedText.substring(0, colonIdx).trim()
                    val right = combinedText.substring(colonIdx + 2).trim()
                    if (left.isNotBlank() && right.isNotBlank() && !left.contains("http", ignoreCase = true)) {
                        val normLeft = if (left.equals("You", ignoreCase = true) || left == "אני" || left == "את/ה") {
                            "You"
                        } else {
                            NotificationParser.cleanSenderName(left).ifBlank { left }
                        }
                        extractedSender = normLeft
                        combinedText = right
                    }
                }
            }
            if (AUDIO_DURATION_REGEX.matches(combinedText) && fallbackMediaLabel != null) {
                combinedText = "$fallbackMediaLabel ($combinedText)"
            }
            if (combinedText.isBlank()) return null
            return PinnedMessageInfo(
                messageText = combinedText.take(220),
                senderName = extractedSender
            )
        }

        private fun inferQuotedOrPinnedMediaLabelFromDesc(qDesc: String, lowerRes: String = ""): String? {
            if (qDesc.isBlank() && lowerRes.isBlank()) return null
            return when {
                CallParser.isExplicitVideoCallIndicator(qDesc) -> "Video call"
                NotificationParser.isViewOnceText(qDesc) ->
                    NotificationParser.normalizeViewOnceLabel(qDesc, assumeViewOnceBubble = true)
                qDesc.contains("animated gif") ||
                    GIF_WORD_REGEX.containsMatchIn(qDesc) ||
                    qDesc.contains("גיף") ||
                    qDesc.contains("ג'יף") -> "GIF"
                qDesc.contains("sticker") || qDesc.contains("מדבקה") || qDesc.contains("סטיקר") -> "Sticker"
                qDesc.contains("event") || qDesc.contains("אירוע") || lowerRes.contains("event") -> "Event"
                qDesc.contains("location") || qDesc.contains("מיקום") -> "Location"
                qDesc.contains("contact card") || qDesc.contains("vcard") || qDesc.contains("כרטסת איש קשר") || qDesc.contains("איש קשר") -> "Contact"
                qDesc.contains("poll") || qDesc.contains("סקר") -> "Poll"
                qDesc.contains("photo") || qDesc.contains("image") || qDesc.contains("תמונה") -> "Photo"
                qDesc.contains("video") || qDesc.contains("סרטון") || qDesc.contains("וידאו") -> "Video"
                qDesc.contains("voice") || qDesc.contains("audio") || qDesc.contains("קולית") || qDesc.contains("שמע") -> "Voicemail"
                qDesc.contains("document") || qDesc.contains("pdf") || qDesc.contains("מסמך") || qDesc.contains("קובץ") -> "Document"
                else -> null
            }
        }

        internal fun evaluateOpenChatState(
            toolbarCandidates: List<ToolbarTitleCandidate>,
            trackedGroups: List<String>,
            hasVisibleChatsRow: Boolean,
            hasVisibleSearchInput: Boolean,
            hasForwardHeader: Boolean,
            homeTabsFoundCount: Int,
            hasComposeBarNode: Boolean,
            hasBackButtonInTopToolbar: Boolean,
            hasScrollableMessageList: Boolean,
            preferredTopBandMaxBottom: Int = Int.MAX_VALUE,
            hasNonChatOverlaySignal: Boolean = false
        ): OpenChatEvaluation {
            val topRawCandidate = toolbarCandidates
                .minByOrNull { it.top }
                ?.text
                ?.lines()
                ?.firstOrNull { it.isNotBlank() }
                ?.let { NotificationParser.stripMessageCountSuffix(NotificationParser.cleanTitle(it)) }
                ?.takeIf { it.isNotBlank() }
            val topTitleIsOverlayModal = isNonChatOverlayTitle(topRawCandidate) &&
                NotificationParser.matchTrackedGroup(topRawCandidate.orEmpty(), trackedGroups) == null

            val pickedHeader = pickBestToolbarTitleCandidate(
                candidates = toolbarCandidates,
                trackedGroups = trackedGroups,
                preferredTopBandMaxBottom = preferredTopBandMaxBottom
            )
            val validTitle = pickedHeader?.text?.takeUnless { NotificationParser.isInvalidChatTitle(it) }
            val rawFallbackTitle = validTitle ?: topRawCandidate
            val fallbackLower = rawFallbackTitle?.lowercase(Locale.ROOT)?.trim().orEmpty()
            val isHomeHeaderTitle = validTitle == null && (
                fallbackLower in setOf(
                    "whatsapp",
                    "whatsapp business",
                    "chats",
                    "צ'אטים",
                    "updates",
                    "communities",
                    "calls",
                    "עדכונים",
                    "קהילות",
                    "שיחות"
                )
                )

            return when {
                hasForwardHeader -> OpenChatEvaluation(
                    isOpenConversation = false,
                    observedTitle = null,
                    matchedGroup = null,
                    rawToolbarTitle = rawFallbackTitle ?: "WhatsApp",
                    skipDiagnosticReason = "title=\"${rawFallbackTitle ?: "WhatsApp"}\" (forward screen)"
                )
                hasVisibleChatsRow || homeTabsFoundCount >= 2 ||
                    (isHomeHeaderTitle && !hasComposeBarNode && !hasBackButtonInTopToolbar) -> OpenChatEvaluation(
                    isOpenConversation = false,
                    observedTitle = null,
                    matchedGroup = null,
                    rawToolbarTitle = rawFallbackTitle ?: "WhatsApp",
                    skipDiagnosticReason = "title=\"${rawFallbackTitle ?: "WhatsApp"}\" (main list)"
                )
                hasNonChatOverlaySignal || hasVisibleSearchInput || topTitleIsOverlayModal -> OpenChatEvaluation(
                    isOpenConversation = false,
                    observedTitle = null,
                    matchedGroup = null,
                    rawToolbarTitle = null,
                    skipDiagnosticReason = null,
                    isNonChatOverlay = true
                )
                validTitle == null -> OpenChatEvaluation(
                    isOpenConversation = false,
                    observedTitle = null,
                    matchedGroup = null,
                    rawToolbarTitle = rawFallbackTitle ?: "WhatsApp",
                    skipDiagnosticReason = if (isHomeHeaderTitle) {
                        "title=\"$rawFallbackTitle\" (main list)"
                    } else {
                        "no toolbar title found (${rawFallbackTitle ?: "none"})"
                    }
                )
                !hasComposeBarNode && !hasBackButtonInTopToolbar -> OpenChatEvaluation(
                    isOpenConversation = false,
                    observedTitle = null,
                    matchedGroup = null,
                    rawToolbarTitle = validTitle,
                    skipDiagnosticReason = "title=\"$validTitle\" (no input box found)"
                )
                !hasScrollableMessageList -> OpenChatEvaluation(
                    isOpenConversation = false,
                    observedTitle = null,
                    matchedGroup = null,
                    rawToolbarTitle = validTitle,
                    skipDiagnosticReason = "title=\"$validTitle\" (no message list found)"
                )
                else -> {
                    val matchedGroup = NotificationParser.matchTrackedGroup(validTitle, trackedGroups)
                    OpenChatEvaluation(
                        isOpenConversation = true,
                        observedTitle = matchedGroup ?: validTitle,
                        matchedGroup = matchedGroup,
                        rawToolbarTitle = validTitle,
                        skipDiagnosticReason = if (matchedGroup == null) {
                            "title=\"$validTitle\" not in tracked_groups"
                        } else {
                            null
                        },
                        pickedHeaderBottom = pickedHeader.bottom
                    )
                }
            }
        }

        internal fun isStructuralComposeControl(
            resId: String,
            isVisible: Boolean,
            isInputClass: Boolean,
            rectTop: Int,
            rectBottom: Int,
            rectWidth: Int,
            rectHeight: Int,
            screenWidth: Int,
            screenHeight: Int,
            rootTop: Int,
            rootBottom: Int,
            hintText: String?,
            contentDesc: String?
        ): Boolean {
            if (!isVisible) return false
            if (resId.endsWith(":id/entry") ||
                resId.endsWith(":id/send") ||
                resId.endsWith(":id/voice_note_btn")
            ) {
                return true
            }
            val lowerHint = hintText?.let { NotificationParser.cleanBiDi(it).lowercase(Locale.ROOT) }.orEmpty()
            val lowerDesc = contentDesc?.let { NotificationParser.cleanBiDi(it).lowercase(Locale.ROOT) }.orEmpty()
            val lowerRes = resId.lowercase(Locale.ROOT)
            if (lowerRes.contains("search") || lowerHint.contains("search") || lowerHint.contains("חיפוש")) {
                return false
            }
            if (rectBottom > rootBottom + 16) return false
            val composerBandTop = rootTop + (screenHeight * 0.42f).toInt()
            if (rectTop < composerBandTop) return false

            if (isInputClass &&
                rectWidth >= (screenWidth * 0.25f).toInt() &&
                rectHeight in 20..(screenHeight * 0.40f).toInt()
            ) {
                return true
            }
            val bottomQuarterTop = rootTop + (screenHeight * 0.72f).toInt()
            if (rectTop >= bottomQuarterTop &&
                rectWidth >= (screenWidth * 0.25f).toInt() &&
                STRUCTURAL_COMPOSE_HINT_CUES.any { cue -> lowerHint.contains(cue) }
            ) {
                return true
            }
            return STRUCTURAL_COMPOSE_DESC_CUES.any { cue -> lowerDesc.contains(cue) }
        }

        internal fun looksLikeDocumentOrFilename(text: String): Boolean {
            val trimmed = NotificationParser.cleanBiDi(text).trim()
            if (trimmed.isBlank()) return false
            return com.veltz_org.wadrivesync.data.media.MediaSyncHelper.extractDocumentFilenameHint(trimmed) != null ||
                com.veltz_org.wadrivesync.data.media.MediaSyncHelper.isDocumentMetadataLine(trimmed) ||
                DOC_PAGES_LINE_REGEX.matches(trimmed)
        }

        internal fun isDocumentResourceId(resId: String): Boolean {
            if (resId.isBlank()) return false
            val lower = resId.lowercase(Locale.ROOT)
            return lower.contains("document") ||
                lower.contains("file_type") ||
                lower.contains("page_count") ||
                lower.contains("pdf_")
        }

        internal fun isLocationResourceId(resId: String, includeMapHint: Boolean = false): Boolean {
            if (resId.isBlank()) return false
            val lowerRes = resId.lowercase(Locale.ROOT)
            if (lowerRes.contains("event_") || lowerRes.contains("chat_event")) return false
            return lowerRes.contains("location") ||
                lowerRes.contains("place_") ||
                lowerRes.contains("address") ||
                lowerRes.contains("live_location") ||
                lowerRes.contains("geo_") ||
                lowerRes.contains("coords") ||
                (includeMapHint && (lowerRes.contains("map") || lowerRes.contains("pin_")))
        }

        internal fun extractLocationHintFromRaw(
            raw: String,
            resId: String,
            isLocationBubble: Boolean
        ): String? {
            val isExplicitLocationResId = isLocationResourceId(resId, includeMapHint = false)
            val lines = raw.lines()
            val cleanedParts = mutableListOf<String>()
            for (rawLine in lines) {
                val cleaned = NotificationParser.cleanBiDi(rawLine)
                    .replace(MULTI_SPACE_REGEX, " ")
                    .trim()
                if (cleaned.isBlank()) continue
                if (TIMESTAMP_ONLY_REGEX.matches(cleaned)) continue
                val lower = cleaned.lowercase(Locale.ROOT)
                if (DELIVERY_STATUS_KEYWORDS.any { it == lower } ||
                    lower == "profile photo" ||
                    lower.contains("תמונת פרופיל") ||
                    HtmlGenerator.isLeakedUiOrSystemText(cleaned) ||
                    HtmlGenerator.isNonAddressLocationUiNoise(cleaned)
                ) {
                    continue
                }
                if (HtmlGenerator.extractCoordinatesPair(cleaned) != null ||
                    HtmlGenerator.extractDirectMapsUrl(cleaned) != null
                ) {
                    cleanedParts.add(cleaned)
                    continue
                }
                val stripped = HtmlGenerator.stripTrailingLocationAttributionDomain(
                    cleaned.replace(LOCATION_HINT_PREFIX_REGEX, "")
                ).trim()
                if (stripped.isBlank() || HtmlGenerator.isNonAddressLocationUiNoise(stripped)) {
                    continue
                }
                val sLower = stripped.lowercase(Locale.ROOT)
                if (isExplicitLocationResId ||
                    (isLocationBubble &&
                        stripped.length in 2..140 &&
                        !sLower.contains("tap to") &&
                        !sLower.contains("הקש ל"))
                ) {
                    cleanedParts.add(stripped)
                }
            }
            if (cleanedParts.isEmpty()) return null
            return cleanedParts.distinctBy { it.lowercase(Locale.ROOT) }.joinToString("\n")
        }

        /**
         * Evaluates all collected location text/description candidates once the entire row
         * subtree has been traversed so nodes visited before the "Location" badge are kept.
         */
        internal fun collectPostTraverseLocationHints(
            candidates: List<RawLocationCandidate>,
            isLocationBubble: Boolean
        ): List<String> {
            val effectiveIsLocation = isLocationBubble || candidates.any { c ->
                HtmlGenerator.extractGoogleMapsSearchUrls(c.raw).isNotEmpty() ||
                    isLocationResourceId(c.resId, includeMapHint = false)
            }
            val collected = mutableListOf<String>()
            for (c in candidates) {
                if (effectiveIsLocation || isLocationResourceId(c.resId, includeMapHint = c.includeDescriptionFallback)) {
                    extractLocationHintFromRaw(c.raw, c.resId, effectiveIsLocation)?.let { collected.add(it) }
                }
            }
            return collected
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinctBy { it.lowercase(Locale.ROOT) }
        }

        /**
         * Pure helper for passive View-Contact / Contact-Info backfill: given visible texts on a
         * WhatsApp contact sheet and the set of unenriched shared-contact display names currently
         * awaiting a phone number, returns the matched contact name and extracted phone(s).
         */
        internal fun extractContactModalNameAndPhones(
            visibleTexts: List<String>,
            unenrichedTargetNames: Set<String>
        ): Pair<String, List<String>>? {
            if (visibleTexts.isEmpty() || unenrichedTargetNames.isEmpty()) return null
            val targetByNorm = unenrichedTargetNames.associateBy {
                com.veltz_org.wadrivesync.util.ContactsLookupHelper.normalizeContactNameKey(it)
            }.filterKeys { it.isNotBlank() }
            if (targetByNorm.isEmpty()) return null

            var matchedName: String? = null
            val phones = LinkedHashMap<String, String>()
            for (raw in visibleTexts) {
                val cleaned = NotificationParser.cleanBiDi(raw).trim()
                if (cleaned.isBlank()) continue
                if (matchedName == null) {
                    val norm = com.veltz_org.wadrivesync.util.ContactsLookupHelper.normalizeContactNameKey(cleaned)
                    targetByNorm[norm]?.let { matchedName = it }
                }
                HtmlGenerator.extractContactPhones(cleaned).forEach { (displayPhone, digits) ->
                    if (digits.length in 7..15 && !phones.containsKey(digits)) {
                        phones[digits] = displayPhone
                    }
                }
            }
            val finalName = matchedName ?: return null
            if (phones.isEmpty()) return null
            return finalName to phones.values.take(3)
        }

        internal fun resolvePollOptionContainerCheckX(
            containsPollHeaderOrHint: Boolean,
            hasCheckControl: Boolean,
            foundCheckX: Int?,
            foundIconX: Int?,
            textLeafCount: Int,
            checkControlCount: Int = if (hasCheckControl) 1 else 0,
            circleIconCount: Int = if (foundIconX != null) 1 else 0,
            nestedOptionSubrowCount: Int = 0,
            hasProgressBar: Boolean = false,
            hasVoteCountHint: Boolean = false
        ): Int? {
            if (containsPollHeaderOrHint) return null
            // Never treat a multi-option parent list wrapper as a single option row
            if (checkControlCount > 1 || nestedOptionSubrowCount > 1 || textLeafCount > 3) return null
            if (!hasCheckControl && circleIconCount > 1 && !(hasProgressBar && hasVoteCountHint)) return null
            if (hasCheckControl && textLeafCount >= 1) return foundCheckX ?: -1
            if (hasProgressBar && hasVoteCountHint && textLeafCount in 1..3) return foundCheckX ?: foundIconX ?: -1
            if (foundIconX != null && textLeafCount in 2..3) return foundIconX
            return null
        }
    }

    internal data class RawLocationCandidate(
        val raw: String,
        val resId: String = "",
        val includeDescriptionFallback: Boolean = false
    )

    private data class TextNodeInfo(
        val text: String,
        val rect: Rect,
        val isClickable: Boolean,
        val isExplicitDate: Boolean = false,
        val isSenderHeaderNode: Boolean = false,
        val isBodyNode: Boolean = false,
        val resId: String = "",
        val isCheckedOrSelected: Boolean = false,
        val rowGroupId: Int = -1,
        val checkControlCenterX: Int? = null
    )

    private data class DescNodeInfo(
        val desc: String,
        val rect: Rect,
        val resId: String = "",
        val isProfileAvatar: Boolean = false,
        val isImageView: Boolean = false
    )

    private data class HeaderAnalysis(
        val observedTitle: String?,
        val matchedGroup: String?,
        val headerBottom: Int,
        val chatBottom: Int,
        val isLikelyChatListHome: Boolean,
        val isOpenConversation: Boolean,
        val scrollableListNode: AccessibilityNodeInfo? = null,
        val rawToolbarTitle: String? = null,
        val skipDiagnosticReason: String? = null,
        val isNonChatOverlay: Boolean = false,
        val pinnedMessage: PinnedMessageInfo? = null,
        val isDirectOneToOneHint: Boolean? = null
    )

    private data class RawRowAnalysis(
        val matchedGroup: String,
        val senderName: String,
        val messageText: String,
        val timeLabel: String?,
        val isOutgoing: Boolean,
        val hasDeliveryStatus: Boolean,
        val hasIncomingSenderHeader: Boolean,
        val hasExplicitIncomingSender: Boolean = false,
        val hasProfileAvatar: Boolean = false,
        val hasMediaCue: Boolean,
        val leftSpace: Int,
        val rightSpace: Int,
        val rowTop: Int,
        val replyToSender: String? = null,
        val replyToText: String? = null,
        val reactions: String? = null,
        val isEdited: Boolean = false,
        val isDeleted: Boolean = false,
        val fromPastDateSection: Boolean = false,
        val expectedAlbumCount: Int = 1,
        val mentions: List<String> = emptyList()
    )

    private fun isRealParticipantSender(sender: String?, matchedGroup: String): Boolean {
        val clean = sender?.let { NotificationParser.cleanSenderName(it) }?.trim().orEmpty()
        if (clean.isBlank()) return false
        val lower = clean.lowercase(Locale.ROOT)
        if (lower in setOf("you", "me", "אני", "את/ה", "member", "unknown", "לא ידוע")) return false
        val normSender = NotificationParser.normalizeGroupKey(clean)
        val normGroup = NotificationParser.normalizeGroupKey(matchedGroup)
        if (normSender.isNotBlank() && normSender == normGroup) return false
        return !clean.equals(matchedGroup, ignoreCase = true)
    }

    private fun inferSenderFromExistingMessages(
        row: RawRowAnalysis,
        parsedClockMs: Long?,
        existingMessages: List<com.veltz_org.wadrivesync.data.model.CapturedMessage>,
        matchedGroup: String
    ): String? {
        if (existingMessages.isEmpty()) return null
        val normRowBody = MessageDeduplicator.normalizeBodyKeyForSlot(row.messageText)
        if (normRowBody.isNotBlank()) {
            val textMatch = existingMessages.lastOrNull { ex ->
                !ex.isDeleted &&
                    !ex.isFromSelf &&
                    isRealParticipantSender(ex.senderName, matchedGroup) &&
                    (parsedClockMs == null || kotlin.math.abs(ex.timestamp - parsedClockMs) <= 24 * 60 * 60_000L) &&
                    MessageDeduplicator.normalizeBodyKeyForSlot(ex.messageText).equals(normRowBody, ignoreCase = true)
            }
            if (textMatch != null) {
                return NotificationParser.cleanSenderName(textMatch.senderName).ifBlank { textMatch.senderName }
            }
        }
        if (parsedClockMs != null) {
            // If the first visible bubble on screen is a grouped/consecutive incoming message whose header
            // scrolled off-screen, resolve its sender from the immediately preceding incoming message in the same burst.
            val recentBefore = existingMessages
                .filter { !it.isDeleted && it.timestamp <= parsedClockMs + 60_000L && (parsedClockMs - it.timestamp) <= 5 * 60_000L }
                .maxByOrNull { it.timestamp }
            if (recentBefore != null && !recentBefore.isFromSelf && isRealParticipantSender(recentBefore.senderName, matchedGroup)) {
                return NotificationParser.cleanSenderName(recentBefore.senderName).ifBlank { recentBefore.senderName }
            }
        }
        return null
    }

    private fun resolveRowSenderAndSelf(
        row: RawRowAnalysis,
        lastIncomingSender: String?,
        matchedGroup: String,
        screenWidth: Int,
        existingMessages: List<com.veltz_org.wadrivesync.data.model.CapturedMessage> = emptyList(),
        parsedClockMs: Long? = null,
        isEffectiveDirectChat: Boolean = false
    ): Pair<String, Boolean> {
        @Suppress("UNUSED_VARIABLE")
        val ignoredWidth = screenWidth
        val finalIsOutgoing = if (row.hasIncomingSenderHeader || row.hasProfileAvatar) {
            false
        } else {
            row.isOutgoing ||
                row.hasDeliveryStatus ||
                row.senderName.equals("You", ignoreCase = true) ||
                (row.isDeleted && NotificationParser.isSelfDeletedMessagePlaceholder(row.messageText))
        }
        val preferExistingOverPrevSpeaker = row.senderName.isBlank() &&
            (row.hasProfileAvatar || !row.replyToText.isNullOrBlank() || row.messageText.equals("Sticker", ignoreCase = true))
        val inferredExisting = if (!finalIsOutgoing && !isEffectiveDirectChat && row.senderName.isBlank() && preferExistingOverPrevSpeaker) {
            inferSenderFromExistingMessages(row, parsedClockMs, existingMessages, matchedGroup)
        } else {
            null
        }
        val nearestExistingParticipant = if (!finalIsOutgoing && !isEffectiveDirectChat && row.senderName.isBlank() && lastIncomingSender.isNullOrBlank() && parsedClockMs != null) {
            existingMessages
                .asSequence()
                .filter { !it.isFromSelf && !it.isDeleted && isRealParticipantSender(it.senderName, matchedGroup) }
                .minByOrNull { kotlin.math.abs(it.timestamp - parsedClockMs) }
                ?.takeIf { kotlin.math.abs(it.timestamp - parsedClockMs) <= 5 * 60_000L }
                ?.senderName
        } else {
            null
        }
        val finalSender = when {
            finalIsOutgoing -> "You"
            isEffectiveDirectChat -> matchedGroup
            row.senderName.isNotBlank() -> NotificationParser.cleanSenderName(row.senderName).ifBlank { row.senderName }
            !inferredExisting.isNullOrBlank() -> inferredExisting
            !lastIncomingSender.isNullOrBlank() && !row.hasProfileAvatar -> lastIncomingSender
            !lastIncomingSender.isNullOrBlank() -> inferSenderFromExistingMessages(row, parsedClockMs, existingMessages, matchedGroup) ?: lastIncomingSender
            else -> inferSenderFromExistingMessages(row, parsedClockMs, existingMessages, matchedGroup)
                ?: nearestExistingParticipant
                ?: matchedGroup
        }
        return finalSender to finalIsOutgoing
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var debounceJob: Job? = null
    @Volatile
    private var firstPendingDebounceAtMs: Long = 0L
    @Volatile
    private var scheduledFireAtMs: Long = 0L
    @Volatile
    private var lastObservedComposeText: String = ""
    private val recentDispatchedRows = object : LinkedHashMap<String, Long>(128, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean {
            return size > 500
        }
    }
    private val dispatchLock = Any()
    @Volatile
    private var lastScreenSignature: String? = null
    @Volatile
    private var lastScreenSignatureAtMs: Long = 0L
    @Volatile
    private var lastObservedOpenGroup: String? = null
    @Volatile
    private var headerTransitionState: HeaderTransitionState = HeaderTransitionState()
    @Volatile
    private var lastScreenWasChatListHome: Boolean = false
    @Volatile
    private var lastScreenWasUntrackedChat: Boolean = false
    @Volatile
    private var lastMutedRecheckAtMs: Long = 0L
    @Volatile
    private var forceNextScan: Boolean = false
    private val scanGeneration = AtomicLong(0L)

    private fun clearActiveChatState() {
        scanGeneration.incrementAndGet()
        debounceJob?.cancel()
        debounceJob = null
        firstPendingDebounceAtMs = 0L
        scheduledFireAtMs = 0L
        repository.recordAccessibilityChatLeft()
        repository.cancelActiveChatMediaFollowUp()
        lastScreenSignature = null
        lastScreenSignatureAtMs = 0L
        lastObservedOpenGroup = null
        headerTransitionState = HeaderTransitionState(transitionStartedAtMs = System.currentTimeMillis())
        lastScreenWasChatListHome = false
        lastScreenWasUntrackedChat = false
        lastMutedRecheckAtMs = 0L
        lastObservedComposeText = ""
        forceNextScan = false
    }

    private val repository: WADriveSyncRepository by lazy {
        WADriveSyncRepository.getInstance(applicationContext)
    }

    private fun isWhatsAppPackage(packageName: String?): Boolean = isWhatsAppPackageName(packageName)

    override fun onServiceConnected() {
        super.onServiceConnected()
        repository.setAccessibilityConnected(true)
        KeepAliveForegroundService.clearServiceAlert(applicationContext, isAccessibility = true)
        repository.logDiagnostic(
            category = "SERVICE",
            detail = "Open-Chats & Media Reader (Accessibility) connected",
            deduplicateTopRepeated = true
        )
        repository.ensureMediaObserverStarted()
        repository.getLatestTrackedGroups()
        val activePkg = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
        if (isWhatsAppPackage(activePkg)) {
            scheduleDebouncedInspect(
                pkg = activePkg!!,
                requestedDelayMs = SEND_CLICK_DEBOUNCE_MS,
                maxWaitMs = INSTANT_MAX_DEBOUNCE_WAIT_MS,
                urgent = true
            )
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cancelPendingDebounce()
        clearActiveChatState()
        repository.setAccessibilityConnected(false)
        repository.logDiagnostic(
            category = "SERVICE",
            detail = "Open-Chats & Media Reader (Accessibility) unbound"
        )
        if (!com.veltz_org.wadrivesync.util.PermissionHelper.isAccessibilityServiceEnabled(applicationContext)) {
            KeepAliveForegroundService.postServiceAlertIfNeeded(
                context = applicationContext,
                isAccessibility = true,
                detailText = "Open-Chats & Media Reader (Accessibility) was turned off by Android/HyperOS. Tap to re-enable."
            )
        }
        return super.onUnbind(intent)
    }

    private val powerManager: PowerManager? by lazy {
        getSystemService(Context.POWER_SERVICE) as? PowerManager
    }

    private fun isScreenInteractive(): Boolean = powerManager?.isInteractive != false

    private fun isTransientInputOverlayPackage(pkg: String?): Boolean {
        return pkg.isNullOrBlank() || isTransientOverlayPackageName(pkg)
    }

    private fun cancelPendingDebounce() {
        debounceJob?.cancel()
        debounceJob = null
        firstPendingDebounceAtMs = 0L
        scheduledFireAtMs = 0L
    }

    private fun scheduleDebouncedInspect(
        pkg: String,
        requestedDelayMs: Long,
        maxWaitMs: Long,
        urgent: Boolean = false
    ) {
        if (!isScreenInteractive()) {
            cancelPendingDebounce()
            clearActiveChatState()
            return
        }
        val nowMs = System.currentTimeMillis()
        val thermalAdjustedDelayMs = if (!urgent &&
            com.veltz_org.wadrivesync.data.media.MediaSyncHelper.isThermalThrottled(applicationContext)
        ) {
            minOf(requestedDelayMs * 2L, maxWaitMs * 2L)
        } else {
            requestedDelayMs
        }
        val effectiveMaxWaitMs = if (!urgent && thermalAdjustedDelayMs > maxWaitMs) {
            thermalAdjustedDelayMs
        } else {
            maxWaitMs
        }
        if (urgent || firstPendingDebounceAtMs == 0L || debounceJob?.isActive != true) {
            firstPendingDebounceAtMs = nowMs
        }
        val cappedDeadline = firstPendingDebounceAtMs + effectiveMaxWaitMs
        val desiredFireAt = if (urgent) {
            nowMs + thermalAdjustedDelayMs
        } else {
            minOf(nowMs + thermalAdjustedDelayMs, cappedDeadline)
        }
        // Short-circuit when a non-urgent scan is already queued sooner (zero Binder IPC)
        if (!urgent && debounceJob?.isActive == true && scheduledFireAtMs in 1..desiredFireAt) {
            return
        }
        val effectiveDelay = (desiredFireAt - nowMs).coerceAtLeast(if (urgent) 80L else 100L)
        scheduledFireAtMs = nowMs + effectiveDelay
        debounceJob?.cancel()
        debounceJob = serviceScope.launch {
            try {
                delay(effectiveDelay)
                firstPendingDebounceAtMs = 0L
                scheduledFireAtMs = 0L
                if (!isScreenInteractive()) {
                    clearActiveChatState()
                    return@launch
                }
                inspectActiveChatWindow(pkg)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                firstPendingDebounceAtMs = 0L
                scheduledFireAtMs = 0L
                Log.w(TAG, "Debounced inspect error: ${NotificationParser.redactSensitiveForLog(t.message.orEmpty())}")
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        try {
            val ev = event ?: return
            if (!isScreenInteractive()) {
                cancelPendingDebounce()
                clearActiveChatState()
                return
            }
            val pkg = ev.packageName?.toString()
            if (!isWhatsAppPackage(pkg)) {
                if (!isTransientInputOverlayPackage(pkg)) {
                    cancelPendingDebounce()
                    clearActiveChatState()
                }
                return
            }

            if (!repository.isAccessibilityConnected.value) {
                repository.setAccessibilityConnected(true)
            }

            val eventType = ev.eventType
            if (eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED ||
                eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED
            ) {
                return
            }
            if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                // Hard barrier on window transitions: cancel any queued in-flight scrape/scroll
                // debounce job from the previous screen and force header stabilization before capture.
                scanGeneration.incrementAndGet()
                cancelPendingDebounce()
                lastObservedOpenGroup = null
                headerTransitionState = HeaderTransitionState(transitionStartedAtMs = System.currentTimeMillis())
                lastScreenSignature = null
                lastScreenWasChatListHome = false
                lastScreenWasUntrackedChat = false
                forceNextScan = false
            }
            // Battery-safe throttled check when sitting on WhatsApp's chat list OR inside an untracked chat:
            // Modern WhatsApp uses single-Activity Fragment transitions that do NOT always fire
            // TYPE_WINDOW_STATE_CHANGED, so never permanently mute content/scroll events!
            // Instead, allow a lightweight recheck every 1.2s so switching chats or receiving messages on the
            // chat list ALWAYS unlocks live detection while staying zero-IPC during rapid UI bursts.
            val batterySnapshot = repository.queryBatteryPowerSnapshot()
            val thermalThrottled = com.veltz_org.wadrivesync.data.media.MediaSyncHelper.isThermalThrottled(applicationContext, isCharging = batterySnapshot.isCharging)
            val mutedRecheckIntervalMs = if (thermalThrottled || batterySnapshot.isLowBattery) 3_000L else 1_200L
            if ((eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED ||
                    eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                    eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) &&
                (lastScreenWasChatListHome || lastScreenWasUntrackedChat)
            ) {
                val nowMutedMs = System.currentTimeMillis()
                if ((nowMutedMs - lastMutedRecheckAtMs) < mutedRecheckIntervalMs) {
                    return
                }
                lastMutedRecheckAtMs = nowMutedMs
            }

            val trackedGroupsInMemory = repository.trackedGroups.value
            if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                trackedGroupsInMemory.isEmpty() &&
                repository.getLatestTrackedGroups().isEmpty()
            ) {
                return
            }

            val effectiveMode = MessageDetectionMode.resolveEffective(
                mode = repository.messageDetectionMode.value,
                isCharging = batterySnapshot.isCharging
            )
            val isInstantMode = effectiveMode == MessageDetectionMode.INSTANT &&
                !thermalThrottled &&
                !batterySnapshot.isLowBattery
            val maxWaitMs = if (isInstantMode) INSTANT_MAX_DEBOUNCE_WAIT_MS else BATTERY_SAVER_MAX_DEBOUNCE_WAIT_MS

            if (eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
                val evAfterLen = ev.text?.sumOf { it?.length ?: 0 } ?: -1
                val evBeforeLen = ev.beforeText?.length ?: 0
                if (evAfterLen > 0) {
                    // Typing / appending text — mark non-blank in O(1) without String allocation or ev.source IPC
                    lastObservedComposeText = "1"
                    return
                }
                if (evBeforeLen == 0 && lastObservedComposeText.isEmpty()) {
                    return
                }
                val srcNode = runCatching { ev.source }.getOrNull()
                val resLower = srcNode?.viewIdResourceName?.toString()?.lowercase(Locale.ROOT).orEmpty()
                val isSearchInput = resLower.contains("search")
                val isComposeNode = !isSearchInput && (
                    resLower.endsWith(":id/entry") ||
                        isMessageInputClassName(srcNode?.className?.toString(), srcNode?.isEditable == true)
                    )
                if (isComposeNode) {
                    val hadBefore = evBeforeLen > 0 || lastObservedComposeText.isNotEmpty()
                    val afterTxt = if (evAfterLen > 0) "1" else srcNode?.text?.toString().orEmpty()
                    val wasSubmitted = hadBefore && afterTxt.isBlank()
                    lastObservedComposeText = if (afterTxt.isNotBlank()) "1" else ""
                    if (wasSubmitted) {
                        forceNextScan = true
                        lastScreenSignature = null
                        lastObservedOpenGroup?.let { grp ->
                            repository.logDiagnostic(
                                category = "TRIGGER",
                                detail = "Keyboard/Compose submit - immediate scan",
                                target = grp,
                                deduplicateTopRepeated = true
                            )
                        }
                        scheduleDebouncedInspect(
                            pkg = pkg!!,
                            requestedDelayMs = SEND_CLICK_DEBOUNCE_MS,
                            maxWaitMs = INSTANT_MAX_DEBOUNCE_WAIT_MS,
                            urgent = true
                        )
                    }
                }
                return
            }

            if ((eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                    eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) &&
                effectiveMode == MessageDetectionMode.PERIODIC_INTERVAL &&
                !forceNextScan
            ) {
                val openGrp = lastObservedOpenGroup
                if (openGrp != null && !repository.peekGroupPollRescanNeeded(openGrp)) {
                    val periodicIntervalMs = repository.messageDetectionIntervalMinutes.value.coerceAtLeast(1) * 60_000L
                    if ((System.currentTimeMillis() - lastScreenSignatureAtMs) < periodicIntervalMs) {
                        return
                    }
                }
            }

            var urgentTrigger = false
            val debounceDelayMs = when (eventType) {
                AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                    // Tapping a chat row from the chat list or tapping Back from an untracked chat often uses
                    // a Fragment transition without TYPE_WINDOW_STATE_CHANGED — immediately clear the mute flag
                    // and schedule a fast scan so the newly opened tracked chat is detected right away!
                    if (lastScreenWasChatListHome || lastScreenWasUntrackedChat) {
                        lastScreenWasChatListHome = false
                        lastScreenWasUntrackedChat = false
                        lastScreenSignature = null
                        scheduleDebouncedInspect(
                            pkg = pkg!!,
                            requestedDelayMs = INSTANT_DEBOUNCE_MS,
                            maxWaitMs = INSTANT_MAX_DEBOUNCE_WAIT_MS,
                            urgent = false
                        )
                        return
                    }
                    val srcNode = runCatching { ev.source }.getOrNull()
                    val ancestorChain = buildList(4) {
                        var cur = srcNode
                        var depth = 0
                        while (cur != null && depth < 4) {
                            add(cur)
                            cur = runCatching { cur.parent }.getOrNull()
                            depth++
                        }
                    }
                    val matchedDesc = ancestorChain.firstNotNullOfOrNull { n ->
                        n.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                    }
                    val matchedResId = ancestorChain.firstNotNullOfOrNull { n ->
                        n.viewIdResourceName?.toString()?.takeIf { it.isNotBlank() }
                    }
                    val anyCheckable = ancestorChain.any { it.isCheckable }
                    val evDescStr = ev.contentDescription?.toString()
                    val evTextStr = if (ev.text.isNullOrEmpty()) null else ev.text.joinToString(" ")
                    val isExplicitSendOrVoteClick = isRelevantSendOrChatClick(
                        eventDesc = evDescStr,
                        eventText = evTextStr,
                        nodeDesc = matchedDesc,
                        nodeResId = matchedResId,
                        nodeIsCheckable = anyCheckable,
                        hasActiveTrackedChat = false
                    )
                    val isRelevantClick = isExplicitSendOrVoteClick || (
                        lastObservedOpenGroup != null && isRelevantSendOrChatClick(
                            eventDesc = evDescStr,
                            eventText = evTextStr,
                            nodeDesc = matchedDesc,
                            nodeResId = matchedResId,
                            nodeIsCheckable = anyCheckable,
                            hasActiveTrackedChat = true
                        )
                        )
                    if (!isRelevantClick) return
                    lastScreenWasChatListHome = false
                    if (isExplicitSendOrVoteClick) {
                        forceNextScan = true
                        lastScreenSignature = null
                        urgentTrigger = true
                        SEND_CLICK_DEBOUNCE_MS
                    } else {
                        if (isInstantMode) INSTANT_DEBOUNCE_MS else BATTERY_SAVER_CONTENT_CHANGE_DEBOUNCE_MS
                    }
                }
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ->
                    if (isInstantMode) INSTANT_DEBOUNCE_MS else BATTERY_SAVER_STATE_CHANGE_DEBOUNCE_MS
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                AccessibilityEvent.TYPE_VIEW_SCROLLED ->
                    if (isInstantMode) INSTANT_DEBOUNCE_MS else BATTERY_SAVER_CONTENT_CHANGE_DEBOUNCE_MS
                else -> return
            }

            scheduleDebouncedInspect(
                pkg = pkg!!,
                requestedDelayMs = debounceDelayMs,
                maxWaitMs = maxWaitMs,
                urgent = urgentTrigger
            )
        } catch (t: Throwable) {
            Log.w(TAG, "onAccessibilityEvent error: ${NotificationParser.redactSensitiveForLog(t.message.orEmpty())}")
        }
    }

    private suspend fun inspectActiveChatWindow(packageName: String) {
        if (!isScreenInteractive() || !isWhatsAppPackage(packageName)) return
        // Always fetch a fresh rootInActiveWindow synchronously at the moment of capture (never reuse stale state)
        val preScanGen = scanGeneration.get()
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return
        val preWindowId = root.windowId
        var verifiedPackage = packageName

        try {
            if (!isScreenInteractive()) {
                clearActiveChatState()
                return
            }
            val rootPkg = runCatching { root.packageName?.toString() }.getOrNull()
            if (!isWhatsAppPackage(rootPkg)) {
                clearActiveChatState()
                return
            }
            verifiedPackage = rootPkg!!

            val trackedIndex = repository.getTrackedGroupIndex()
            val trackedGroups = trackedIndex.trackedGroups.ifEmpty { repository.getLatestTrackedGroups() }
            if (trackedGroups.isEmpty()) {
                clearActiveChatState()
                return
            }

            val rootRect = Rect()
            root.getBoundsInScreen(rootRect)
            val screenWidth = rootRect.width().takeIf { it > 0 }
                ?: resources.displayMetrics.widthPixels.coerceAtLeast(1)
            val screenHeight = rootRect.height().takeIf { it > 0 }
                ?: resources.displayMetrics.heightPixels.coerceAtLeast(1)

            val header = analyzeHeaderAndComposer(
                root = root,
                rootRect = rootRect,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                trackedGroups = trackedGroups
            )

            if (header.isNonChatOverlay) {
                // Keep active tracked chat context intact while viewing overlays.
                // Zero-cost passive backfill: ONLY when stored shared contact cards are still missing a phone number,
                // check if the user opened WhatsApp's "View contact" / "Contact info" sheet for one of them.
                if (repository.hasUnenrichedContactCards()) {
                    tryBackfillContactCardFromOverlay(root)
                }
                return
            }

            if (!header.isOpenConversation || header.isLikelyChatListHome) {
                if (header.isLikelyChatListHome && trackedGroups.isNotEmpty()) {
                    inspectVisibleHomeChatListRows(root, root.packageName?.toString() ?: "com.whatsapp", trackedGroups)
                }
                clearActiveChatState()
                lastScreenWasChatListHome = header.isLikelyChatListHome
                return
            }

            val observedTitle = header.observedTitle
            if (observedTitle.isNullOrBlank()) {
                clearActiveChatState()
                return
            }

            val matchedGroup = header.matchedGroup
                ?: header.observedTitle?.let { repository.getTrackedGroupIndex().match(it) }
            if (matchedGroup == null) {
                // Untracked chat: record title for Quick-Add and mute content-change scans until window switches
                lastObservedOpenGroup = null
                headerTransitionState = HeaderTransitionState(transitionStartedAtMs = System.currentTimeMillis())
                lastScreenSignature = null
                lastScreenWasUntrackedChat = true
                forceNextScan = false
                repository.recordUntrackedActiveChat(observedTitle, verifiedPackage)
                return
            }
            lastScreenWasChatListHome = false
            lastScreenWasUntrackedChat = false
            repository.setLastSeenWhatsAppTitle(observedTitle)
            repository.recordTrackedActiveChat(matchedGroup, verifiedPackage)

            // Guard active-chat header transitions: when switching into a new tracked group, wait for
            // WhatsApp's toolbar + RecyclerView to settle before scraping so stale rows from the
            // previous group can NEVER bleed into the newly opened group.
            val transitionNowMs = System.currentTimeMillis()
            val transitionDecision = evaluateHeaderTransition(
                previous = headerTransitionState,
                observedGroup = matchedGroup,
                nowMs = transitionNowMs
            )
            val switchedFromAnotherGroup = lastObservedOpenGroup != null && lastObservedOpenGroup != matchedGroup
            headerTransitionState = transitionDecision.nextState
            if (!transitionDecision.allowCaptureNow) {
                if (switchedFromAnotherGroup) {
                    repository.cancelActiveChatMediaFollowUp()
                }
                lastObservedOpenGroup = null
                lastScreenSignature = null
                scheduleDebouncedInspect(
                    pkg = verifiedPackage,
                    requestedDelayMs = transitionDecision.settleDelayMs,
                    maxWaitMs = maxOf(transitionDecision.settleDelayMs + 250L, BATTERY_SAVER_MAX_DEBOUNCE_WAIT_MS),
                    urgent = false
                )
                return
            }

            val detectionMode = MessageDetectionMode.resolveEffective(
                mode = repository.messageDetectionMode.value,
                isCharging = repository.isCharging.value
            )
            val periodicIntervalMs = repository.messageDetectionIntervalMinutes.value.coerceAtLeast(1) * 60_000L
            val isPeriodicIntervalDue = detectionMode == MessageDetectionMode.PERIODIC_INTERVAL &&
                (System.currentTimeMillis() - lastScreenSignatureAtMs) >= periodicIntervalMs
            val pollRescanNeeded = repository.peekGroupPollRescanNeeded(matchedGroup)
            val forceScan = forceNextScan || isPeriodicIntervalDue || pollRescanNeeded
            forceNextScan = false
            val sameMinuteOrderRepairs = LinkedHashMap<String, Long>()
            val (candidates, screenSig) = extractVisibleMessageCandidatesWithSignature(
                root = root,
                rootRect = rootRect,
                headerBottom = header.headerBottom,
                chatBottom = header.chatBottom,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                matchedGroup = matchedGroup,
                packageName = verifiedPackage,
                preferredListNode = header.scrollableListNode,
                ignoreCachedScreenSignature = forceScan,
                sameMinuteRepairsOut = sameMinuteOrderRepairs,
                isDirectOneToOneHint = header.isDirectOneToOneHint
            )

            if (scanGeneration.get() != preScanGen) {
                return
            }
            val nowMs = System.currentTimeMillis()
            val signatureTtlMs = if (detectionMode == MessageDetectionMode.PERIODIC_INTERVAL) {
                minOf(SCREEN_SIGNATURE_TTL_MS, periodicIntervalMs)
            } else {
                SCREEN_SIGNATURE_TTL_MS
            }
            // Early-exit BEFORE a second rootInActiveWindow Binder IPC when nothing changed on screen
            if (!forceScan &&
                screenSig != null &&
                screenSig == lastScreenSignature &&
                (nowMs - lastScreenSignatureAtMs) < signatureTtlMs &&
                candidates.isEmpty() &&
                sameMinuteOrderRepairs.isEmpty()
            ) {
                lastObservedOpenGroup = matchedGroup
                return
            }

            // Re-read fresh rootInActiveWindow + verify windowId, scanGeneration & toolbar title before committing
            val confirmRoot = runCatching { rootInActiveWindow }.getOrNull() ?: return
            if (confirmRoot.windowId != preWindowId) {
                return
            }
            val confirmPkg = runCatching { confirmRoot.packageName?.toString() }.getOrNull()
            if (!isWhatsAppPackage(confirmPkg)) {
                clearActiveChatState()
                return
            }
            val confirmTitleMatch = confirmToolbarTitleMatchesGroup(
                confirmRoot = confirmRoot,
                pkgName = confirmPkg!!,
                expectedGroup = matchedGroup,
                trackedGroups = trackedGroups,
                screenHeight = screenHeight
            )
            if (!confirmTitleMatch || scanGeneration.get() != preScanGen) {
                return
            }

            repository.updateGroupPinnedMessage(matchedGroup, header.pinnedMessage)

            if (pollRescanNeeded) {
                repository.clearGroupPollRescanNeeded(matchedGroup)
            }
            lastObservedOpenGroup = matchedGroup
            if (screenSig != null) {
                lastScreenSignature = screenSig
                lastScreenSignatureAtMs = nowMs
            }

            if (sameMinuteOrderRepairs.isNotEmpty()) {
                repository.repairSameMinuteMessageOrder(matchedGroup, sameMinuteOrderRepairs)
            }
            val strictlyVerifiedCandidates = candidates.filter { cand ->
                cand.groupName == matchedGroup &&
                    (cand.verifiedConversationTitle == null || cand.verifiedConversationTitle == matchedGroup)
            }
            if (strictlyVerifiedCandidates.isNotEmpty()) {
                repository.recordExtractedMessages(
                    candidates = strictlyVerifiedCandidates,
                    pictureBitmap = null,
                    sourceLabel = "Access"
                )
            }
            if (repository.needsInitialHistoryScan(matchedGroup)) {
                performBoundedInitialHistoryScan(
                    matchedGroup = matchedGroup,
                    pkgName = verifiedPackage,
                    trackedGroups = trackedGroups,
                    preWindowId = preWindowId,
                    preScanGen = preScanGen,
                    headerBottom = header.headerBottom,
                    chatBottom = header.chatBottom,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    isDirectOneToOneHint = header.isDirectOneToOneHint,
                    initialSig = screenSig
                )
            }
            repository.markInitialHistoryObserved(matchedGroup)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to inspect active WhatsApp window: ${NotificationParser.redactSensitiveForLog(t.message.orEmpty())}")
        }
    }

    @Volatile
    private var initialHistoryScanRunningGroup: String? = null

    /**
     * Bounded, interruptible initial history scroll-back (`ACTION_SCROLL_BACKWARD`) triggered once
     * the first time a newly tracked group is opened in WhatsApp. Captures up to 6 older viewports
     * while aborting immediately if the user navigates away, changes windows, or hits the top of chat,
     * then scrolls back down cleanly.
     */
    private suspend fun performBoundedInitialHistoryScan(
        matchedGroup: String,
        pkgName: String,
        trackedGroups: List<String>,
        preWindowId: Int,
        preScanGen: Long,
        headerBottom: Int,
        chatBottom: Int,
        screenWidth: Int,
        screenHeight: Int,
        isDirectOneToOneHint: Boolean?,
        initialSig: String?
    ) {
        if (initialHistoryScanRunningGroup == matchedGroup) return
        initialHistoryScanRunningGroup = matchedGroup
        var pagesScrolledUp = 0
        try {
            var prevSig = initialSig
            val maxPages = 6
            for (step in 1..maxPages) {
                if (!isScreenInteractive() || scanGeneration.get() != preScanGen) break
                val stepRoot = runCatching { rootInActiveWindow }.getOrNull() ?: break
                if (stepRoot.windowId != preWindowId) break
                val stepPkg = runCatching { stepRoot.packageName?.toString() }.getOrNull()
                if (!isWhatsAppPackage(stepPkg)) break
                val stillInChat = confirmToolbarTitleMatchesGroup(
                    confirmRoot = stepRoot,
                    pkgName = stepPkg!!,
                    expectedGroup = matchedGroup,
                    trackedGroups = trackedGroups,
                    screenHeight = screenHeight
                )
                if (!stillInChat) break

                val stepRect = Rect()
                stepRoot.getBoundsInScreen(stepRect)
                val stepHeader = analyzeHeaderAndComposer(
                    root = stepRoot,
                    rootRect = stepRect,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    trackedGroups = trackedGroups
                )
                val scrollNode = stepHeader.scrollableListNode ?: break
                val scrolled = runCatching {
                    scrollNode.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                }.getOrDefault(false)
                if (!scrolled) break
                pagesScrolledUp++

                delay(380L)
                if (!isScreenInteractive() || scanGeneration.get() != preScanGen) break
                val afterRoot = runCatching { rootInActiveWindow }.getOrNull() ?: break
                if (afterRoot.windowId != preWindowId) break
                val afterPkg = runCatching { afterRoot.packageName?.toString() }.getOrNull()
                if (!isWhatsAppPackage(afterPkg)) break
                val afterRect = Rect()
                afterRoot.getBoundsInScreen(afterRect)
                val afterHeader = analyzeHeaderAndComposer(
                    root = afterRoot,
                    rootRect = afterRect,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    trackedGroups = trackedGroups
                )
                if (!afterHeader.isOpenConversation || afterHeader.matchedGroup != matchedGroup) break
                val pageRepairs = LinkedHashMap<String, Long>()
                val (pageCandidates, pageSig) = extractVisibleMessageCandidatesWithSignature(
                    root = afterRoot,
                    rootRect = afterRect,
                    headerBottom = headerBottom,
                    chatBottom = chatBottom,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    matchedGroup = matchedGroup,
                    packageName = pkgName,
                    preferredListNode = afterHeader.scrollableListNode,
                    ignoreCachedScreenSignature = true,
                    sameMinuteRepairsOut = pageRepairs,
                    isDirectOneToOneHint = isDirectOneToOneHint
                )
                if (!isScreenInteractive() || scanGeneration.get() != preScanGen) break
                val postPageRoot = runCatching { rootInActiveWindow }.getOrNull() ?: break
                if (postPageRoot.windowId != preWindowId) break
                val postPagePkg = runCatching { postPageRoot.packageName?.toString() }.getOrNull()
                if (!isWhatsAppPackage(postPagePkg)) break
                val postPageConfirmed = confirmToolbarTitleMatchesGroup(
                    confirmRoot = postPageRoot,
                    pkgName = postPagePkg!!,
                    expectedGroup = matchedGroup,
                    trackedGroups = trackedGroups,
                    screenHeight = screenHeight
                )
                if (!postPageConfirmed || scanGeneration.get() != preScanGen) break
                if (pageRepairs.isNotEmpty()) {
                    repository.repairSameMinuteMessageOrder(matchedGroup, pageRepairs)
                }
                val verifiedPageCandidates = pageCandidates.filter { it.groupName == matchedGroup }
                if (verifiedPageCandidates.isNotEmpty()) {
                    repository.recordExtractedMessages(
                        candidates = verifiedPageCandidates,
                        pictureBitmap = null,
                        sourceLabel = "InitialHistory"
                    )
                }
                if (pageSig != null && pageSig == prevSig) {
                    break
                }
                prevSig = pageSig
            }
            // Gently scroll back toward newest messages so the user lands where they started
            for (back in 1..pagesScrolledUp) {
                if (!isScreenInteractive() || scanGeneration.get() != preScanGen) break
                val backRoot = runCatching { rootInActiveWindow }.getOrNull() ?: break
                if (backRoot.windowId != preWindowId) break
                val backRect = Rect()
                backRoot.getBoundsInScreen(backRect)
                val backHeader = analyzeHeaderAndComposer(
                    root = backRoot,
                    rootRect = backRect,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    trackedGroups = trackedGroups
                )
                val backScroll = backHeader.scrollableListNode ?: break
                if (!runCatching { backScroll.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) }.getOrDefault(false)) {
                    break
                }
                delay(180L)
            }
        } catch (_: Throwable) {
            // Non-fatal: current viewport was already captured above
        } finally {
            if (initialHistoryScanRunningGroup == matchedGroup) {
                initialHistoryScanRunningGroup = null
            }
        }
    }

    @Volatile
    private var lastHomeChatListSignature: String? = null
    @Volatile
    private var lastHomeChatListAtMs: Long = 0L

    /**
     * Fallback multi-device capture when viewing WhatsApp's main Home chat list (e.g. when WhatsApp Web
     * or Desktop suppresses Android push notifications): checks visible `conversations_row_*` entries
     * and dispatches missed today previews cleanly without duplicating already-captured messages.
     */
    private fun inspectVisibleHomeChatListRows(
        root: AccessibilityNodeInfo,
        pkgName: String,
        trackedGroups: List<String>
    ) {
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastHomeChatListAtMs < 1_500L) return
        val contactTitleNodes = runCatching {
            root.findAccessibilityNodeInfosByViewId("$pkgName:id/conversations_row_contact_name")
        }.getOrDefault(emptyList())
        if (contactTitleNodes.isEmpty()) return

        val previewCandidates = mutableListOf<ExtractedMessageCandidate>()
        val sigBuilder = StringBuilder()

        for (titleNode in contactTitleNodes.take(20)) {
            if (!titleNode.isVisibleToUser) continue
            val rawChatTitle = titleNode.text?.toString()?.trim().orEmpty()
            val matchedGroup = NotificationParser.matchTrackedGroup(rawChatTitle, trackedGroups) ?: continue

            var rowContainer: AccessibilityNodeInfo? = titleNode.parent
            var hops = 0
            while (rowContainer != null && hops < 4) {
                val rid = rowContainer.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
                if (rid.contains("contact_row_container") || rid.contains("conversations_row") || rowContainer.childCount >= 3) {
                    break
                }
                rowContainer = rowContainer.parent
                hops++
            }
            val rowRoot = rowContainer ?: continue
            var rawClock: String? = null
            val bodyParts = mutableListOf<String>()

            fun walkChatRow(node: AccessibilityNodeInfo?, depth: Int) {
                if (node == null || depth > 5 || !node.isVisibleToUser) return
                val rid = node.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
                val cls = node.className?.toString().orEmpty()
                if (cls.contains("TextView", ignoreCase = true) || !node.text.isNullOrBlank()) {
                    val txt = node.text?.toString()?.let { NotificationParser.cleanBiDi(it) }?.trim().orEmpty()
                    if (txt.isNotBlank()) {
                        when {
                            rid.endsWith(":id/conversations_row_contact_name") -> Unit
                            rid.endsWith(":id/conversations_row_date") -> rawClock = txt
                            rid.contains("message_count") || rid.contains("unread") -> Unit
                            NotificationParser.isReplyTeaserNoise(txt) -> Unit
                            else -> bodyParts.add(txt)
                        }
                    }
                }
                for (i in 0 until node.childCount) {
                    walkChatRow(node.getChild(i), depth + 1)
                }
            }
            walkChatRow(rowRoot, 0)

            val clockMs = parseTimeLabelNearNow(rawClock, nowMs) ?: continue
            val rawSnippet = bodyParts
                .filterNot { it.equals(rawChatTitle, ignoreCase = true) || it == rawClock }
                .joinToString("\n")
                .trim()
            if (rawSnippet.isBlank()) continue
            val lowerSnip = rawSnippet.lowercase(Locale.ROOT)
            if (lowerSnip == "typing..." || lowerSnip == "recording audio..." ||
                lowerSnip.startsWith("waiting for this message") ||
                NotificationParser.isReplyTeaserNoise(rawSnippet)
            ) {
                continue
            }
            var snippetSender = matchedGroup
            var snippetBody = rawSnippet
            var snippetIsSelf = false
            val colonIdx = rawSnippet.indexOf(':')
            if (colonIdx in 1..40) {
                val leftSender = NotificationParser.cleanSenderName(rawSnippet.substring(0, colonIdx), matchedGroup)
                val rightBody = rawSnippet.substring(colonIdx + 1).trim()
                if (rightBody.isNotBlank()) {
                    val leftLower = leftSender.lowercase(Locale.ROOT)
                    if (leftLower == "you" || leftLower == "me" || leftSender == "אני" || leftSender == "את/ה") {
                        snippetSender = "You"
                        snippetIsSelf = true
                        snippetBody = rightBody
                    } else if (!NotificationParser.isInvalidChatTitle(leftSender)) {
                        snippetSender = leftSender
                        snippetBody = rightBody
                    }
                }
            }
            if (NotificationParser.isReplyTeaserNoise(snippetSender) ||
                NotificationParser.isReplyTeaserNoise(snippetBody)
            ) {
                continue
            }
            sigBuilder.append(matchedGroup).append('|').append(rawClock).append('|').append(snippetBody).append('\n')

            val existing = repository.getCachedMessages(matchedGroup)
            val normBodyPrefix = MessageDeduplicator.normalizeBodyForDedup(snippetBody).removeSuffix("...").removeSuffix("…").trim().lowercase(Locale.ROOT)
            val alreadyCaptured = existing.any { ex ->
                kotlin.math.abs(ex.timestamp - clockMs) <= 3 * 60_000L &&
                    MessageDeduplicator.normalizeBodyForDedup(ex.messageText).lowercase(Locale.ROOT)
                        .let { exNorm ->
                            exNorm == normBodyPrefix ||
                                (normBodyPrefix.length >= 6 && (exNorm.startsWith(normBodyPrefix) || normBodyPrefix.startsWith(exNorm)))
                        }
            }
            if (alreadyCaptured) continue

            val mentions = NotificationParser.extractMentions(snippetBody)
            previewCandidates.add(
                ExtractedMessageCandidate(
                    groupName = matchedGroup,
                    senderName = snippetSender,
                    messageText = snippetBody,
                    timestamp = clockMs,
                    sourcePackage = pkgName,
                    hasExactMessageTimestamp = false,
                    isFromSelf = snippetIsSelf,
                    verifiedConversationTitle = matchedGroup,
                    mentions = mentions,
                    isChatListPreview = true
                )
            )
        }
        val sig = sigBuilder.toString()
        if (sig.isNotBlank() && sig == lastHomeChatListSignature && nowMs - lastHomeChatListAtMs < 10_000L) {
            return
        }
        lastHomeChatListSignature = sig
        lastHomeChatListAtMs = nowMs
        if (previewCandidates.isNotEmpty()) {
            repository.recordExtractedMessages(
                candidates = previewCandidates,
                pictureBitmap = null,
                sourceLabel = "ChatList"
            )
        }
    }

    private fun tryBackfillContactCardFromOverlay(root: AccessibilityNodeInfo) {
        val unenrichedNames = repository.getUnenrichedContactCardNames()
        if (unenrichedNames.isEmpty()) return
        val visibleTexts = ArrayList<String>(32)
        var visited = 0
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 12 || visited >= 120) return
            visited++
            val t = node.text?.toString()?.trim()
            if (!t.isNullOrBlank()) visibleTexts.add(t)
            val d = node.contentDescription?.toString()?.trim()
            if (!d.isNullOrBlank() && d != t) visibleTexts.add(d)
            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
                if (visited >= 120) return
            }
        }
        runCatching { walk(root, 0) }
        val match = extractContactModalNameAndPhones(visibleTexts, unenrichedNames) ?: return
        repository.backfillContactCardPhoneByNameAsync(match.first, match.second)
    }

    private fun confirmToolbarTitleMatchesGroup(
        confirmRoot: AccessibilityNodeInfo,
        pkgName: String,
        expectedGroup: String,
        trackedGroups: List<String>,
        screenHeight: Int
    ): Boolean {
        val idListCandidates = runCatching {
            confirmRoot.findAccessibilityNodeInfosByViewId("$pkgName:id/conversations_row_contact_name")
        }.getOrNull().orEmpty()
        if (idListCandidates.any { n ->
                val r = Rect()
                n.getBoundsInScreen(r)
                r.width() > 0 && r.height() > 0
            }
        ) {
            return false
        }
        val idCandidates = runCatching {
            confirmRoot.findAccessibilityNodeInfosByViewId("$pkgName:id/conversation_contact_name")
        }.getOrNull().orEmpty()
        for (node in idCandidates) {
            val nr = Rect()
            node.getBoundsInScreen(nr)
            if (nr.width() <= 0 || nr.height() <= 0) continue
            val firstLine = node.text?.toString()?.lines()?.firstOrNull { it.isNotBlank() } ?: continue
            val cleaned = NotificationParser.stripMessageCountSuffix(NotificationParser.cleanTitle(firstLine))
            val matchedByIndex = repository.getTrackedGroupIndex().match(cleaned)
                ?: NotificationParser.matchTrackedGroup(cleaned, trackedGroups)
            if (matchedByIndex == expectedGroup) {
                return true
            }
        }
        val rootRect = Rect()
        confirmRoot.getBoundsInScreen(rootRect)
        val maxToolbarY = rootRect.top + (screenHeight * 0.24f).toInt()
        val preferredTopBandBottom = rootRect.top + (screenHeight * 0.16f).toInt()
        val toolbarCandidates = mutableListOf<ToolbarTitleCandidate>()
        var sawDisallowedUi = false
        fun collectToolbar(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || sawDisallowedUi || depth > 40) return
            val rid = node.viewIdResourceName?.toString().orEmpty()
            val nodeClass = node.className?.toString().orEmpty()
            val r = Rect()
            node.getBoundsInScreen(r)
            val isVisibleOnScreen = r.width() > 0 &&
                r.height() > 0 &&
                r.right > rootRect.left &&
                r.left < rootRect.right &&
                r.bottom > rootRect.top &&
                r.top < rootRect.bottom
            if (!isVisibleOnScreen && node !== confirmRoot) return
            if (isVisibleOnScreen && rid.endsWith(":id/conversations_row_contact_name")) {
                sawDisallowedUi = true
                return
            }
            if (nodeClass.contains("RecyclerView") || nodeClass.contains("ListView")) return
            if (r.top > maxToolbarY) return
            val isInputClass = isMessageInputClassName(nodeClass, node.isEditable)
            if (!isInputClass && isVisibleOnScreen && r.bottom <= maxToolbarY) {
                val rawTxt = node.text?.toString().orEmpty()
                if (rawTxt.isNotBlank()) {
                    toolbarCandidates.add(
                        ToolbarTitleCandidate(
                            text = rawTxt,
                            top = r.top,
                            bottom = r.bottom,
                            left = r.left,
                            right = r.right,
                            resId = rid
                        )
                    )
                }
            }
            for (i in 0 until node.childCount) {
                collectToolbar(node.getChild(i), depth + 1)
                if (sawDisallowedUi) return
            }
        }
        collectToolbar(confirmRoot, 0)
        if (sawDisallowedUi) return false
        val picked = pickBestToolbarTitleCandidate(
            candidates = toolbarCandidates,
            trackedGroups = trackedGroups,
            preferredTopBandMaxBottom = preferredTopBandBottom
        ) ?: return false
        val matched = repository.getTrackedGroupIndex().match(picked.text)
            ?: NotificationParser.matchTrackedGroup(picked.text, trackedGroups)
        return matched == expectedGroup
    }

    private fun analyzeHeaderAndComposer(
        root: AccessibilityNodeInfo,
        rootRect: Rect,
        screenWidth: Int,
        screenHeight: Int,
        trackedGroups: List<String>
    ): HeaderAnalysis {
        val minIgnoreToolbarY = rootRect.top + (screenHeight * 0.14f).toInt()
        val preferredTopBandBottom = rootRect.top + (screenHeight * 0.16f).toInt()
        val maxToolbarTitleY = rootRect.top + (screenHeight * 0.22f).toInt()
        val navCheckTopMaxY = rootRect.top + (screenHeight * 0.28f).toInt()
        val navCheckBottomMinY = rootRect.top + (screenHeight * 0.80f).toInt()
        val minComposerTopY = rootRect.top + (screenHeight * 0.25f).toInt()
        val minPinnedCandidateY = rootRect.top + (screenHeight * 0.06f).toInt()
        val maxPinnedCandidateY = rootRect.top + (screenHeight * 0.42f).toInt()

        var hasVisibleChatsRow = false
        var hasVisibleSearchInput = false
        var hasNonChatOverlayRes = false
        var hasForwardHeader = false
        val foundHomeTabs = linkedSetOf<String>()
        var hasComposeBarNode = false
        var hasBackButtonInTopToolbar = false
        var hasScrollableMessageList = false
        var scrollableListNode: AccessibilityNodeInfo? = null
        var scrollableListHeight = 0
        var scrollableListTop: Int? = null
        var composeBarTop: Int? = null
        val toolbarCandidates = mutableListOf<ToolbarTitleCandidate>()
        val pinnedBannerCandidates = mutableListOf<PinnedBannerTextCandidate>()

        val disallowedTabWords = setOf(
            "chats",
            "updates",
            "communities",
            "calls",
            "צ'אטים",
            "עדכונים",
            "קהילות",
            "שיחות"
        )

        fun containsDisallowedListRowPreview(node: AccessibilityNodeInfo?, depth: Int = 0): Boolean {
            if (node == null || depth > 3) return false
            val rid = node.viewIdResourceName?.toString().orEmpty()
            if (rid.endsWith(":id/conversations_row_contact_name") || rid.endsWith(":id/conversations_row_date")) {
                return true
            }
            for (i in 0 until minOf(node.childCount, 3)) {
                if (containsDisallowedListRowPreview(node.getChild(i), depth + 1)) return true
            }
            return false
        }

        fun scan(node: AccessibilityNodeInfo?, depth: Int = 0) {
            if (node == null || depth > 40) return

            val resId = node.viewIdResourceName?.toString().orEmpty()
            if (resId.contains("emoji", ignoreCase = true) ||
                resId.contains("sticker", ignoreCase = true) ||
                resId.contains("keyboard", ignoreCase = true)
            ) {
                return
            }

            val rect = Rect()
            node.getBoundsInScreen(rect)
            val isVisible = rect.width() > 0 &&
                rect.height() > 0 &&
                rect.right > rootRect.left &&
                rect.left < rootRect.right &&
                rect.bottom > rootRect.top &&
                rect.top < rootRect.bottom
            if (!isVisible && node !== root) return

            if (isVisible) {
                if (resId.endsWith(":id/conversations_row_contact_name") ||
                    resId.endsWith(":id/conversations_row_date")
                ) {
                    hasVisibleChatsRow = true
                }
                if (resId.endsWith(":id/search_src_text")) {
                    hasVisibleSearchInput = true
                }
                if (isNonChatOverlayResourceId(resId)) {
                    hasNonChatOverlayRes = true
                }
                if (resId.endsWith(":id/bottom_navigation")) {
                    foundHomeTabs.add("bottom_nav_1")
                    foundHomeTabs.add("bottom_nav_2")
                }
            }

            val nodeClass = node.className?.toString().orEmpty()
            val isInputClass = isMessageInputClassName(nodeClass, node.isEditable)
            if (isVisible && isInputClass) {
                val hintLower = node.hintText?.toString()?.let { NotificationParser.cleanBiDi(it) }?.lowercase().orEmpty()
                val textLower = node.text?.toString()?.let { NotificationParser.cleanBiDi(it) }?.lowercase().orEmpty()
                val isSearchInput = resId.contains("search", ignoreCase = true) ||
                    hintLower.startsWith("search") ||
                    hintLower.startsWith("חיפוש") ||
                    textLower == "search..." ||
                    (rect.top < minComposerTopY && !resId.endsWith(":id/entry"))
                if (isSearchInput) {
                    hasVisibleSearchInput = true
                }
            }

            val isScrollableMsgContainer = nodeClass.contains("RecyclerView") || nodeClass.contains("ListView")

            if (isVisible && isTopToolbarBackControl(
                    resId = resId,
                    contentDesc = node.contentDescription?.toString(),
                    rectTop = rect.top,
                    rectBottom = rect.bottom,
                    rectLeft = rect.left,
                    rectRight = rect.right,
                    rootTop = rootRect.top,
                    rootLeft = rootRect.left,
                    rootRight = rootRect.right,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight
                )
            ) {
                hasBackButtonInTopToolbar = true
            }

            // Open-chat compose bar node (structural bottom input EditText/MultiAutoCompleteTextView, hint, or action controls)
            if (isStructuralComposeControl(
                    resId = resId,
                    isVisible = isVisible,
                    isInputClass = isInputClass,
                    rectTop = rect.top,
                    rectBottom = rect.bottom,
                    rectWidth = rect.width(),
                    rectHeight = rect.height(),
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    rootTop = rootRect.top,
                    rootBottom = rootRect.bottom,
                    hintText = node.hintText?.toString(),
                    contentDesc = node.contentDescription?.toString()
                )
            ) {
                hasComposeBarNode = true
                composeBarTop = minOf(composeBarTop ?: rect.top, rect.top)
            }

            // Collect top toolbar title candidates (explicit ID if present + structural top TextViews)
            if (isVisible &&
                !isInputClass &&
                !isScrollableMsgContainer &&
                rect.top >= rootRect.top &&
                rect.bottom <= maxToolbarTitleY
            ) {
                val rawHeader = node.text?.toString().orEmpty()
                if (rawHeader.isNotBlank()) {
                    toolbarCandidates.add(
                        ToolbarTitleCandidate(
                            text = rawHeader,
                            top = rect.top,
                            bottom = rect.bottom,
                            left = rect.left,
                            right = rect.right,
                            resId = resId
                        )
                    )
                }
            }

            if (isVisible &&
                !isInputClass &&
                !isScrollableMsgContainer &&
                rect.top >= minPinnedCandidateY &&
                rect.bottom <= maxPinnedCandidateY
            ) {
                val rawPinnedTxt = node.text?.toString().orEmpty()
                val rawPinnedDesc = node.contentDescription?.toString().orEmpty()
                val hasPinSig = isPinnedBannerNodeSignal(rawPinnedTxt, rawPinnedDesc, resId)
                if (rawPinnedTxt.isNotBlank() || hasPinSig) {
                    pinnedBannerCandidates.add(
                        PinnedBannerTextCandidate(
                            text = rawPinnedTxt,
                            desc = rawPinnedDesc,
                            top = rect.top,
                            bottom = rect.bottom,
                            left = rect.left,
                            resId = resId,
                            hasPinSignal = hasPinSig
                        )
                    )
                }
            }

            // Check bottom navigation tabs / forward picker headers without letting a single UI word abort an open chat
            if (isVisible && (rect.top <= navCheckTopMaxY || rect.top >= navCheckBottomMinY)) {
                val rawTxt = node.text?.toString()?.let { NotificationParser.cleanBiDi(it) }.orEmpty()
                val rawDesc = node.contentDescription?.toString()?.let { NotificationParser.cleanBiDi(it) }.orEmpty()
                for (candidateUi in listOf(rawTxt, rawDesc)) {
                    if (candidateUi.isBlank() || candidateUi.length > 100) continue
                    val lower = candidateUi.lowercase().trim()
                    if (lower in disallowedTabWords) {
                        foundHomeTabs.add(lower)
                    }
                    if (rect.top <= navCheckTopMaxY && (
                            lower.startsWith("forward to") ||
                                lower.startsWith("send to") ||
                                lower.startsWith("העברה אל") ||
                                lower == "new group" ||
                                lower == "select contact"
                            )
                    ) {
                        hasForwardHeader = true
                    }
                }
            }

            if (isVisible &&
                isScrollableMsgContainer &&
                rect.height() >= (screenHeight * 0.12f).toInt()
            ) {
                hasScrollableMessageList = true
                if (rect.height() >= scrollableListHeight && rect.width() >= (screenWidth * 0.70f).toInt()) {
                    scrollableListNode = node
                    scrollableListHeight = rect.height()
                    scrollableListTop = rect.top
                }
                if (node.childCount > 0 && containsDisallowedListRowPreview(node.getChild(0))) {
                    hasVisibleChatsRow = true
                }
                return
            }

            for (i in 0 until node.childCount) {
                scan(node.getChild(i), depth + 1)
            }
        }

        scan(root, 0)

        val eval = evaluateOpenChatState(
            toolbarCandidates = toolbarCandidates,
            trackedGroups = trackedGroups,
            hasVisibleChatsRow = hasVisibleChatsRow,
            hasVisibleSearchInput = hasVisibleSearchInput,
            hasForwardHeader = hasForwardHeader,
            homeTabsFoundCount = foundHomeTabs.size,
            hasComposeBarNode = hasComposeBarNode,
            hasBackButtonInTopToolbar = hasBackButtonInTopToolbar,
            hasScrollableMessageList = hasScrollableMessageList,
            preferredTopBandMaxBottom = preferredTopBandBottom,
            hasNonChatOverlaySignal = hasNonChatOverlayRes
        )

        val computedHeaderBottom = maxOf(
            eval.pickedHeaderBottom ?: minIgnoreToolbarY,
            minIgnoreToolbarY
        ).coerceAtMost(rootRect.top + (screenHeight * 0.24f).toInt())
        val computedChatBottom = (composeBarTop?.minus(4)
            ?: (rootRect.bottom - (screenHeight * 0.08f).toInt()))
            .coerceAtLeast(computedHeaderBottom + 40)

        val resolvedPinnedMessage = if (eval.isOpenConversation &&
            !eval.isNonChatOverlay &&
            !hasVisibleChatsRow &&
            eval.matchedGroup != null
        ) {
            val toolbarEnd = eval.pickedHeaderBottom ?: computedHeaderBottom
            val maxPinnedBottom = minOf(
                maxPinnedCandidateY,
                scrollableListTop?.let { it + 160 } ?: maxPinnedCandidateY
            )
            extractPinnedBannerInfo(
                candidates = pinnedBannerCandidates,
                toolbarBottom = toolbarEnd,
                maxBannerBottom = maxPinnedBottom
            )
        } else {
            null
        }

        val directOneToOneHint = inferDirectOneToOneFromToolbar(toolbarCandidates, eval.observedTitle)
        return HeaderAnalysis(
            observedTitle = eval.observedTitle,
            matchedGroup = eval.matchedGroup,
            headerBottom = computedHeaderBottom,
            chatBottom = computedChatBottom,
            isLikelyChatListHome = !eval.isOpenConversation && !eval.isNonChatOverlay,
            isOpenConversation = eval.isOpenConversation,
            scrollableListNode = scrollableListNode,
            rawToolbarTitle = eval.rawToolbarTitle,
            skipDiagnosticReason = eval.skipDiagnosticReason,
            isNonChatOverlay = eval.isNonChatOverlay,
            pinnedMessage = resolvedPinnedMessage,
            isDirectOneToOneHint = directOneToOneHint
        )
    }

    private fun extractVisibleMessageCandidates(
        root: AccessibilityNodeInfo,
        rootRect: Rect,
        headerBottom: Int,
        chatBottom: Int,
        screenWidth: Int,
        screenHeight: Int,
        matchedGroup: String,
        packageName: String
    ): List<ExtractedMessageCandidate> = extractVisibleMessageCandidatesWithSignature(
        root = root,
        rootRect = rootRect,
        headerBottom = headerBottom,
        chatBottom = chatBottom,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        matchedGroup = matchedGroup,
        packageName = packageName,
        preferredListNode = null
    ).first

    private fun extractVisibleMessageCandidatesWithSignature(
        root: AccessibilityNodeInfo,
        rootRect: Rect,
        headerBottom: Int,
        chatBottom: Int,
        screenWidth: Int,
        screenHeight: Int,
        matchedGroup: String,
        packageName: String,
        preferredListNode: AccessibilityNodeInfo? = null,
        ignoreCachedScreenSignature: Boolean = false,
        sameMinuteRepairsOut: MutableMap<String, Long>? = null,
        isDirectOneToOneHint: Boolean? = null
    ): Pair<List<ExtractedMessageCandidate>, String?> {
        val minMessageTop = headerBottom
        val maxMessageBottom = minOf(rootRect.bottom - 4, chatBottom)
        if (maxMessageBottom <= minMessageTop) return emptyList<ExtractedMessageCandidate>() to null

        val rowNodes = findMessageRowNodes(
            root = root,
            headerBottom = minMessageTop,
            chatBottom = maxMessageBottom,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            preferredListNode = preferredListNode
        )
        if (rowNodes.isEmpty()) return emptyList<ExtractedMessageCandidate>() to null

        val uiRtl = detectWindowRtlFromTree(root, rootRect, headerBottom, screenWidth)
        val preliminary = mutableListOf<RawRowAnalysis?>()
        var activeDateSectionIsPast = detectFloatingPastDateDivider(root, headerBottom, screenWidth)
        val inspectFailures = mutableListOf<String>()

        // Iterate over ALL visible message rows in the active tracked chat from top to bottom
        for (rowNode in rowNodes) {
            try {
                val rowRect = Rect()
                rowNode.getBoundsInScreen(rowRect)
                if (!isRowInChatViewport(rowRect.top, rowRect.bottom, minMessageTop, maxMessageBottom)) {
                    preliminary.add(null)
                    continue
                }

                val rowAnalysis = inspectSingleRowNode(
                    rowNode = rowNode,
                    rootRect = rootRect,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    matchedGroup = matchedGroup,
                    isUiRtlFallback = uiRtl,
                    minBubbleNodeTop = (headerBottom - 4).coerceAtLeast(rootRect.top),
                    maxBubbleNodeBottom = maxMessageBottom,
                    dropLogOut = inspectFailures,
                    isDirectOneToOneHint = isDirectOneToOneHint
                )
                if (doesDividerImplyPrecedingRowsArePast(rowAnalysis.dividerKind)) {
                    // Any message visually above a TODAY or PAST date divider is strictly from an older date,
                    // never today. Retroactively mark every earlier visible row as past so scrolled history
                    // (e.g. Dec 17 messages above a Dec 19 divider) can never be stamped with today's date.
                    for (prevIdx in preliminary.indices) {
                        val prevRow = preliminary[prevIdx] ?: continue
                        if (prevRow.isDeleted || NotificationParser.isDeletedMessagePlaceholder(prevRow.messageText)) {
                            preliminary[prevIdx] = null
                        } else if (!prevRow.fromPastDateSection) {
                            preliminary[prevIdx] = prevRow.copy(fromPastDateSection = true)
                        }
                    }
                }
                if (rowAnalysis.dividerKind == DividerKind.PAST) {
                    activeDateSectionIsPast = true
                    val pastRow = rowAnalysis.parsedRow
                    if (pastRow != null && !pastRow.isDeleted && !NotificationParser.isDeletedMessagePlaceholder(pastRow.messageText)) {
                        preliminary.add(pastRow.copy(fromPastDateSection = true))
                    } else {
                        preliminary.add(null)
                    }
                    continue
                } else if (rowAnalysis.dividerKind == DividerKind.TODAY) {
                    activeDateSectionIsPast = false
                    preliminary.add(rowAnalysis.parsedRow)
                    continue
                }

                if (activeDateSectionIsPast) {
                    val pastRow = rowAnalysis.parsedRow
                    if (pastRow != null && !pastRow.isDeleted && !NotificationParser.isDeletedMessagePlaceholder(pastRow.messageText)) {
                        preliminary.add(pastRow.copy(fromPastDateSection = true))
                    } else {
                        preliminary.add(null)
                    }
                } else {
                    preliminary.add(rowAnalysis.parsedRow)
                }
            } catch (_: Throwable) {
                preliminary.add(null)
            }
        }

        val rawRows = preliminary.filterNotNull()
        val now = System.currentTimeMillis()
        val rawScreenSignature = "$matchedGroup|${rawRows.size}|" + rawRows.joinToString("\u0001") {
            "${it.timeLabel.orEmpty()}|${it.isOutgoing}|${it.senderName}|${it.messageText}|${it.reactions.orEmpty()}|${it.replyToText.orEmpty()}|${it.isEdited}|${it.isDeleted}"
        }
        if (rawRows.isEmpty() ||
            (!ignoreCachedScreenSignature &&
                rawScreenSignature == lastScreenSignature &&
                (now - lastScreenSignatureAtMs) < SCREEN_SIGNATURE_TTL_MS)
        ) {
            return emptyList<ExtractedMessageCandidate>() to rawScreenSignature
        }

        val existingMessages = repository.getExistingMessagesForGroup(matchedGroup)
        val existingHasOtherParticipants = existingMessages.any { !it.isFromSelf && isRealParticipantSender(it.senderName, matchedGroup) }
        val isEffectiveDirectChat = isDirectOneToOneHint == true ||
            (isDirectOneToOneHint == null &&
                !existingHasOtherParticipants &&
                rawRows.none { it.hasExplicitIncomingSender || it.hasProfileAvatar })
        val existingClockSnapshot = buildExistingClockMap(existingMessages)
        val visibleClockCounts = HashMap<String, Int>()
        val visibleWindowCounts = HashMap<String, Int>()
        val visibleDeletedInMinuteCounts = HashMap<String, Int>()
        val visibleLocationCountSoFarByMinute = HashMap<Long, Int>()
        val visibleBareLocationCountByMinute = HashMap<Long, Int>()
        val rowDiagnosticNotes = mutableListOf<String>()
        inspectFailures.take(3).forEach { rowDiagnosticNotes.add(it) }

        var lastIncomingSender: String? = null
        val results = mutableListOf<ExtractedMessageCandidate>()
        val lastVisualTsByMinute = HashMap<Long, Long>()
        val maxExistingTsByMinute = HashMap<Long, Long>()
        for (ex in existingMessages) {
            if (!ex.isDeleted && ex.timestamp >= 0L) {
                val mf = (ex.timestamp / 60_000L) * 60_000L
                val prev = maxExistingTsByMinute[mf]
                if (prev == null || ex.timestamp > prev) {
                    maxExistingTsByMinute[mf] = ex.timestamp
                }
            }
        }
        val visualStoredByMinute = LinkedHashMap<Long, MutableList<com.veltz_org.wadrivesync.data.model.CapturedMessage>>()
        fun recordVisualStoredMsg(msg: com.veltz_org.wadrivesync.data.model.CapturedMessage?) {
            if (msg == null || msg.isDeleted || msg.timestamp < 0L) return
            val mf = (msg.timestamp / 60_000L) * 60_000L
            val list = visualStoredByMinute.getOrPut(mf) { mutableListOf() }
            if (list.none { it.id == msg.id }) {
                list.add(msg)
            }
        }
        fun recordVisualMinuteTs(minuteStartMs: Long, ts: Long) {
            if (ts in minuteStartMs..(minuteStartMs + 59_999L)) {
                val prev = lastVisualTsByMinute[minuteStartMs]
                if (prev == null || ts > prev) {
                    lastVisualTsByMinute[minuteStartMs] = ts
                }
            }
        }
        val zone = ZoneId.systemDefault()
        val visibleLiveTextCountsBySlot = HashMap<String, MutableMap<String, Int>>()
        var preLastIncomingSender: String? = null
        for (preRow in rawRows) {
            val preParsedClock = if (preRow.fromPastDateSection) null else parseTimeLabelNearNow(preRow.timeLabel, now)
            val (preSender, preIsSelf) = resolveRowSenderAndSelf(
                row = preRow,
                lastIncomingSender = preLastIncomingSender,
                matchedGroup = matchedGroup,
                screenWidth = screenWidth,
                existingMessages = existingMessages,
                parsedClockMs = preParsedClock,
                isEffectiveDirectChat = isEffectiveDirectChat
            )
            if (preIsSelf) {
                preLastIncomingSender = null
            } else if (isRealParticipantSender(preSender, matchedGroup)) {
                preLastIncomingSender = preSender
            }
            if (preRow.fromPastDateSection) continue
            val preClockMs = preParsedClock ?: continue
            if (!preRow.isDeleted &&
                preRow.messageText.isNotBlank() &&
                !NotificationParser.isDeletedMessagePlaceholder(preRow.messageText)
            ) {
                val normBody = MessageDeduplicator.normalizeBodyKeyForSlot(preRow.messageText)
                if (normBody.isNotBlank()) {
                    val slotKey = "$preClockMs|${if (preIsSelf) "__self__" else MessageDeduplicator.normalizeSenderKeyForSlot(preSender)}"
                    val countsMap = visibleLiveTextCountsBySlot.getOrPut(slotKey) { HashMap() }
                    countsMap[normBody] = (countsMap[normBody] ?: 0) + 1
                }
            }
            if (NotificationParser.isLocationSignalText(preRow.messageText) &&
                HtmlGenerator.extractLocationQueries(preRow.messageText).isEmpty()
            ) {
                visibleBareLocationCountByMinute[preClockMs] =
                    (visibleBareLocationCountByMinute[preClockMs] ?: 0) + 1
            }
        }

        for (rawRow in rawRows) {
            val preClockForSender = if (rawRow.fromPastDateSection) null else parseTimeLabelNearNow(rawRow.timeLabel, now)
            val (finalSender, finalIsOutgoing) = resolveRowSenderAndSelf(
                row = rawRow,
                lastIncomingSender = lastIncomingSender,
                matchedGroup = matchedGroup,
                screenWidth = screenWidth,
                existingMessages = existingMessages,
                parsedClockMs = preClockForSender,
                isEffectiveDirectChat = isEffectiveDirectChat
            )
            if (finalIsOutgoing) {
                lastIncomingSender = null
            } else if (isRealParticipantSender(finalSender, matchedGroup)) {
                lastIncomingSender = finalSender
            }
            val postCleanedText = if (!rawRow.isDeleted) {
                NotificationParser.stripLeadingAvatarInitialLine(rawRow.messageText, finalSender)
            } else {
                rawRow.messageText
            }
            val row = if (postCleanedText != rawRow.messageText) {
                rawRow.copy(messageText = postCleanedText)
            } else {
                rawRow
            }
            if (!NotificationParser.hasMeaningfulContent(
                    messageText = row.messageText,
                    hasMediaPayload = row.hasMediaCue,
                    isDeleted = row.isDeleted
                )
            ) {
                continue
            }

            // Parse the bubble's own timestamp (:id/date, e.g. "08:09" or "Edited 08:09")
            val parsedLocalTime = parseClockLocalTime(row.timeLabel)
            val recoveryTimestamp = if (!row.isDeleted && parsedLocalTime != null) {
                MessageDeduplicator.resolveFalselyDeletedRecoveryTimestamp(
                    existingMessages = existingMessages,
                    groupName = matchedGroup,
                    senderName = finalSender,
                    messageText = row.messageText,
                    clockHour = parsedLocalTime.hour,
                    clockMinute = parsedLocalTime.minute,
                    isFromSelf = finalIsOutgoing,
                    hasMediaCue = row.hasMediaCue,
                    nowMs = now,
                    zoneId = zone
                )
            } else {
                null
            }
            val isLiveRecoveryForDeletedRow = recoveryTimestamp != null
            val isRowLocation = NotificationParser.isLocationSignalText(row.messageText)
            val isRowContact = NotificationParser.isContactCardText(row.messageText)
            val hasRowReplyQuote = !row.replyToText.isNullOrBlank()
            val bareUpgradeTimestamp = if (recoveryTimestamp == null &&
                !row.isDeleted &&
                parsedLocalTime != null &&
                (isRowLocation || isRowContact || hasRowReplyQuote)
            ) {
                MessageDeduplicator.resolveUpgradableBareRowTimestamp(
                    existingMessages = existingMessages,
                    groupName = matchedGroup,
                    senderName = finalSender,
                    messageText = row.messageText,
                    clockHour = parsedLocalTime.hour,
                    clockMinute = parsedLocalTime.minute,
                    isFromSelf = finalIsOutgoing,
                    nowMs = now,
                    zoneId = zone,
                    replyToText = row.replyToText,
                    replyToSender = row.replyToSender
                )
            } else {
                null
            }
            val rowPollQuestion = NotificationParser.extractPollQuestion(row.messageText)
            val pastPollUpgradeMatch = if (rowPollQuestion != null && !row.isDeleted) {
                val normRowQ = NotificationParser.cleanBiDi(rowPollQuestion).trim().lowercase(Locale.ROOT)
                val qMatches = existingMessages.filter { ex ->
                    if (ex.isDeleted) return@filter false
                    val exQ = NotificationParser.extractPollQuestion(ex.messageText)
                        ?.let { NotificationParser.cleanBiDi(it).trim().lowercase(Locale.ROOT) }
                    val exactOrPrefixQ = !exQ.isNullOrBlank() && (
                        exQ == normRowQ ||
                            (exQ.length >= 6 && normRowQ.startsWith(exQ)) ||
                            (normRowQ.length >= 6 && exQ.startsWith(normRowQ))
                        )
                    val sameClockStubPoll = parsedLocalTime != null &&
                        NotificationParser.isPollText(ex.messageText) &&
                        (PollParser.parse(ex.messageText)?.options.isNullOrEmpty() ||
                            ex.messageText.contains("Waiting for vote options", ignoreCase = true)) &&
                        Instant.ofEpochMilli(ex.timestamp).atZone(zone).let { z ->
                            z.hour == parsedLocalTime.hour && z.minute == parsedLocalTime.minute
                        }
                    exactOrPrefixQ || sameClockStubPoll
                }
                val match = if (parsedLocalTime != null) {
                    qMatches.lastOrNull { ex ->
                        val exZdt = Instant.ofEpochMilli(ex.timestamp).atZone(zone)
                        exZdt.hour == parsedLocalTime.hour && exZdt.minute == parsedLocalTime.minute
                    } ?: qMatches.lastOrNull()
                } else {
                    qMatches.lastOrNull()
                }
                match?.takeIf { ex ->
                    val oldParsed = PollParser.parse(ex.messageText)
                    val newParsed = PollParser.parse(row.messageText)
                    val oldVotes = oldParsed?.options?.sumOf { it.votes } ?: 0
                    val newVotes = newParsed?.options?.sumOf { it.votes } ?: 0
                    (oldParsed == null && newParsed != null) ||
                        (oldParsed != null && newParsed != null && (
                            newParsed.options.size > oldParsed.options.size ||
                                newVotes > oldVotes ||
                                PollParser.computePollContentHash(oldParsed) != PollParser.computePollContentHash(newParsed)
                            )) ||
                        NotificationParser.cleanBiDi(ex.messageText) != NotificationParser.cleanBiDi(row.messageText)
                }
            } else {
                null
            }
            val pastDeletedUpgradeMatch = if (row.fromPastDateSection && row.isDeleted && parsedLocalTime != null) {
                val cutoff60d = now - 60L * 24L * 60L * 60L * 1000L
                val cleanRowSender = MessageDeduplicator.normalizeSenderKeyForSlot(finalSender)
                existingMessages.lastOrNull { ex ->
                    !ex.isDeleted &&
                        ex.timestamp in cutoff60d..now &&
                        Instant.ofEpochMilli(ex.timestamp).atZone(zone).let { z ->
                            z.hour == parsedLocalTime.hour && z.minute == parsedLocalTime.minute
                        } &&
                        (
                            (finalIsOutgoing && ex.isFromSelf) ||
                                (!finalIsOutgoing && !ex.isFromSelf && (
                                    cleanRowSender.isBlank() ||
                                        MessageDeduplicator.normalizeSenderKeyForSlot(ex.senderName) == cleanRowSender
                                ))
                        )
                }
            } else {
                null
            }
            if (row.fromPastDateSection && !isLiveRecoveryForDeletedRow && bareUpgradeTimestamp == null && pastPollUpgradeMatch == null && pastDeletedUpgradeMatch == null) {
                // Still record visual order of already-stored past messages so inverted same-minute timestamps repair cleanly
                val pastClockStr = row.timeLabel?.takeIf { it.isNotBlank() }
                if (pastClockStr != null && !row.isDeleted) {
                    val pastKey = buildClockDedupKey(finalSender, row.messageText, pastClockStr)
                    val pastMatched = existingClockSnapshot.messagesByKey[pastKey]
                        ?.filterNot { it.isDeleted }
                        ?.maxByOrNull { it.timestamp }
                    recordVisualStoredMsg(pastMatched)
                }
                continue
            }
            val parsedClockMs = recoveryTimestamp ?: bareUpgradeTimestamp ?: pastPollUpgradeMatch?.timestamp ?: pastDeletedUpgradeMatch?.timestamp ?: parseTimeLabelNearNow(row.timeLabel, now)
            if (parsedClockMs == null) {
                if (NotificationParser.isPollText(row.messageText) || NotificationParser.isLocationSignalText(row.messageText)) {
                    rowDiagnosticNotes.add("DROP(noClock ${row.timeLabel.orEmpty()}): ${row.messageText.take(28)}")
                }
                continue
            }
            val isRowEvent = com.veltz_org.wadrivesync.data.model.EventParser.isEventText(row.messageText)
            val matchingStoredPoll = pastPollUpgradeMatch ?: if (rowPollQuestion != null) {
                val questionMatches = existingMessages.filter { ex ->
                    !ex.isDeleted &&
                        NotificationParser.extractPollQuestion(ex.messageText)?.let { exQ ->
                            exQ.equals(rowPollQuestion, ignoreCase = true) ||
                                (PollParser.isUiHintLine(exQ) && kotlin.math.abs(ex.timestamp - parsedClockMs) <= 10 * 60_000L)
                        } == true
                }
                val parsedClockZdt = Instant.ofEpochMilli(parsedClockMs).atZone(zone)
                questionMatches.lastOrNull { ex ->
                    val exZdt = Instant.ofEpochMilli(ex.timestamp).atZone(zone)
                    exZdt.hour == parsedClockZdt.hour && exZdt.minute == parsedClockZdt.minute
                } ?: questionMatches.lastOrNull()
            } else {
                null
            }
            val hasStoredSameMinute = if (row.isDeleted) {
                hasStoredCandidateForDeletionInClockMinute(
                    messages = existingMessages,
                    senderName = finalSender,
                    groupName = matchedGroup,
                    isFromSelf = finalIsOutgoing,
                    timestampMs = parsedClockMs
                )
            } else {
                hasStoredMessageInClockMinute(
                    messages = existingMessages,
                    senderName = finalSender,
                    timestampMs = parsedClockMs
                )
            }
            val locOrdInMinute = if (isRowLocation) {
                val nextLocOrd = (visibleLocationCountSoFarByMinute[parsedClockMs] ?: 0) + 1
                visibleLocationCountSoFarByMinute[parsedClockMs] = nextLocOrd
                nextLocOrd
            } else {
                0
            }
            val isContactPhoneUpgradeForStoredRow = bareUpgradeTimestamp != null && isRowContact
            val isReplyQuoteUpgradeForStoredRow = bareUpgradeTimestamp != null && hasRowReplyQuote
            val isLocationUpgradeForStoredRow = (bareUpgradeTimestamp != null && isRowLocation) ||
                if (isRowLocation && !HtmlGenerator.isNonAddressLocationUiNoise(row.messageText)) {
                val candZdt = Instant.ofEpochMilli(parsedClockMs).atZone(zone)
                val storedBareCountInMinute = existingMessages.count { ex ->
                    !ex.isDeleted &&
                        NotificationParser.isLocationSignalText(ex.messageText) &&
                        HtmlGenerator.extractLocationQueries(ex.messageText).isEmpty() &&
                        run {
                            val exZdt = Instant.ofEpochMilli(ex.timestamp).atZone(zone)
                            exZdt.hour == candZdt.hour &&
                                exZdt.minute == candZdt.minute &&
                                kotlin.math.abs(ex.timestamp - parsedClockMs) <= 36 * 60 * 60_000L
                        }
                }
                val visibleBareCountInMinute = visibleBareLocationCountByMinute[parsedClockMs] ?: 0
                storedBareCountInMinute > visibleBareCountInMinute
            } else {
                false
            }
            val storedPollParsed = matchingStoredPoll?.let { PollParser.parse(it.messageText) }
            val rowPollParsed = if (rowPollQuestion != null) PollParser.parse(row.messageText) else null
            val isPollVoteOrOptionUpdate = matchingStoredPoll != null && (
                (storedPollParsed != null && rowPollParsed != null &&
                    PollParser.computePollContentHash(storedPollParsed) != PollParser.computePollContentHash(rowPollParsed)) ||
                    NotificationParser.cleanBiDi(matchingStoredPoll.messageText) != NotificationParser.cleanBiDi(row.messageText)
                )
            val isUpdateForStoredRow = isLiveRecoveryForDeletedRow ||
                isPollVoteOrOptionUpdate ||
                isLocationUpgradeForStoredRow ||
                isContactPhoneUpgradeForStoredRow ||
                isReplyQuoteUpgradeForStoredRow || (
                hasStoredSameMinute &&
                    (row.isEdited || row.isDeleted || !row.reactions.isNullOrBlank() || !row.replyToText.isNullOrBlank())
                )
            val maxAllowedAgeMs = when {
                isPollVoteOrOptionUpdate -> 60L * 24 * 60 * 60_000L
                isLiveRecoveryForDeletedRow || isLocationUpgradeForStoredRow || isContactPhoneUpgradeForStoredRow || isReplyQuoteUpgradeForStoredRow ->
                    7L * 24 * 60 * 60_000L
                isUpdateForStoredRow -> 36 * 60 * 60_000L
                !row.fromPastDateSection || rowPollQuestion != null || isRowLocation || isRowEvent || isRowContact || finalIsOutgoing -> ACCESSIBILITY_BACKFILL_WINDOW_MS
                else -> 120_000L
            }
            if (now - parsedClockMs > maxAllowedAgeMs) {
                if (rowPollQuestion != null || isRowLocation) {
                    rowDiagnosticNotes.add("DROP(age=${(now - parsedClockMs) / 1000}s>${maxAllowedAgeMs / 1000}s): ${row.messageText.take(28)}")
                }
                continue
            }

            val clockStr = row.timeLabel ?: HtmlGenerator.formatTimeOnly(parsedClockMs)
            val existingKey = buildClockDedupKey(
                sender = finalSender,
                body = row.messageText,
                clockLabel = clockStr
            )
            val windowBodyKey = MessageDeduplicator.normalizeDedupKey(
                groupName = matchedGroup,
                senderName = finalSender,
                messageText = row.messageText
            )
            val visibleOcc = (visibleClockCounts[existingKey] ?: 0) + 1
            visibleClockCounts[existingKey] = visibleOcc
            val visibleWindowOcc = (visibleWindowCounts[windowBodyKey] ?: 0) + 1
            visibleWindowCounts[windowBodyKey] = visibleWindowOcc

            var excludedLiveTextsForDeleted = emptySet<String>()
            if (row.isDeleted) {
                val deleteKey = buildClockDeletedKey(
                    sender = finalSender,
                    isFromSelf = finalIsOutgoing,
                    clockLabel = clockStr,
                    groupName = matchedGroup
                )
                val visibleDeletedOcc = (visibleDeletedInMinuteCounts[deleteKey] ?: 0) + 1
                visibleDeletedInMinuteCounts[deleteKey] = visibleDeletedOcc
                val storedDeletedOcc = countStoredDeletedInClockMinute(
                    messages = existingMessages,
                    senderName = finalSender,
                    groupName = matchedGroup,
                    isFromSelf = finalIsOutgoing,
                    timestampMs = parsedClockMs
                )
                if (visibleDeletedOcc <= storedDeletedOcc) {
                    existingMessages.filter {
                        it.isDeleted && it.timestamp in parsedClockMs..(parsedClockMs + 59_999L)
                    }.maxOfOrNull { it.timestamp }?.let { recordVisualMinuteTs(parsedClockMs, it) }
                    continue
                }
                val slotKey = "$parsedClockMs|${if (finalIsOutgoing) "__self__" else MessageDeduplicator.normalizeSenderKeyForSlot(finalSender)}"
                val visibleSlotCounts = visibleLiveTextCountsBySlot[slotKey].orEmpty()
                if (visibleSlotCounts.isNotEmpty()) {
                    val slotZdt = Instant.ofEpochMilli(parsedClockMs).atZone(zone)
                    val storedSlotCounts = HashMap<String, Int>()
                    for (ex in existingMessages) {
                        if (ex.isDeleted) continue
                        val exSelf = ex.isFromSelf || ex.senderName.equals("You", ignoreCase = true)
                        if (finalIsOutgoing != exSelf) continue
                        if (!finalIsOutgoing &&
                            MessageDeduplicator.normalizeSenderKeyForSlot(ex.senderName) != MessageDeduplicator.normalizeSenderKeyForSlot(finalSender)
                        ) {
                            continue
                        }
                        val exZdt = Instant.ofEpochMilli(ex.timestamp).atZone(zone)
                        if (exZdt.hour == slotZdt.hour &&
                            exZdt.minute == slotZdt.minute &&
                            kotlin.math.abs(ex.timestamp - parsedClockMs) <= 36 * 60 * 60_000L
                        ) {
                            val b = MessageDeduplicator.normalizeBodyKeyForSlot(ex.messageText)
                            if (b.isNotBlank()) {
                                storedSlotCounts[b] = (storedSlotCounts[b] ?: 0) + 1
                            }
                        }
                    }
                    excludedLiveTextsForDeleted = visibleSlotCounts.entries
                        .filter { (bodyKey, visibleCnt) -> visibleCnt >= (storedSlotCounts[bodyKey] ?: 0) }
                        .map { it.key }
                        .toSet()
                }
            } else {
                val savedOcc = existingClockSnapshot.counts[existingKey] ?: 0
                val savedWindowOcc = existingMessages.count { ex ->
                    !ex.isDeleted &&
                        kotlin.math.abs(ex.timestamp - parsedClockMs) <= MessageDeduplicator.DEDUP_WINDOW_MS &&
                        MessageDeduplicator.normalizeDedupKey(ex.groupName, ex.senderName, ex.messageText) == windowBodyKey
                }
                val allowCaptionedMediaUpgrade = row.hasMediaCue &&
                    existingKey in existingClockSnapshot.unattachedWithoutMediaHintKeys
                val matchingStored = existingClockSnapshot.messagesByKey[existingKey].orEmpty()
                val nonDeletedStored = matchingStored.filterNot { it.isDeleted }
                val targetNonDeleted = nonDeletedStored.maxByOrNull { it.timestamp } ?: matchingStoredPoll
                recordVisualStoredMsg(targetNonDeleted)
                val matchedExistingTs = targetNonDeleted?.timestamp
                    ?: matchingStoredPoll?.timestamp
                    ?: matchingStored.maxOfOrNull { it.timestamp }
                matchedExistingTs?.let { recordVisualMinuteTs(parsedClockMs, it) }
                val rowNormReactions = ReactionFormatter.normalize(row.reactions)
                val allowReactionUpgrade = rowNormReactions != null &&
                    targetNonDeleted != null &&
                    ReactionFormatter.normalize(targetNonDeleted.reactions) != rowNormReactions
                val allowReplyUpgrade = targetNonDeleted != null && (
                    MessageDeduplicator.mergeReplyField(
                        targetNonDeleted.replyToText,
                        row.replyToText,
                        isSenderField = false
                    ) != targetNonDeleted.replyToText ||
                        MessageDeduplicator.mergeReplyField(
                            targetNonDeleted.replyToSender,
                            row.replyToSender,
                            isSenderField = true
                        ) != targetNonDeleted.replyToSender
                    )
                if (!isLiveRecoveryForDeletedRow &&
                    visibleOcc <= savedOcc &&
                    visibleWindowOcc <= savedWindowOcc &&
                    !allowCaptionedMediaUpgrade &&
                    !allowReactionUpgrade &&
                    !allowReplyUpgrade &&
                    !isReplyQuoteUpgradeForStoredRow &&
                    !isPollVoteOrOptionUpdate &&
                    !isLocationUpgradeForStoredRow &&
                    !isContactPhoneUpgradeForStoredRow
                ) {
                    continue
                }
            }

            val rowNormReactions = ReactionFormatter.normalize(row.reactions)
            val resolvedWindowOcc = maxOf(visibleOcc, visibleWindowOcc, locOrdInMinute)
            val candidateTimestamp = recoveryTimestamp ?: computeSameMinuteOrderedTimestamp(
                parsedMinuteFloorMs = parsedClockMs,
                resolvedOccurrenceInMinute = resolvedWindowOcc,
                prevVisualTsInMinute = lastVisualTsByMinute[parsedClockMs],
                nowMs = now,
                maxExistingTsInMinute = maxExistingTsByMinute[parsedClockMs]
            )
            recordVisualMinuteTs(parsedClockMs, candidateTimestamp)
            val candidate = ExtractedMessageCandidate(
                groupName = matchedGroup,
                senderName = finalSender,
                messageText = row.messageText,
                timestamp = candidateTimestamp,
                sourcePackage = packageName,
                hasExactMessageTimestamp = false,
                isFromSelf = finalIsOutgoing,
                hasPictureExtra = !row.isDeleted && row.hasMediaCue,
                replyToSender = row.replyToSender,
                replyToText = row.replyToText,
                reactions = rowNormReactions ?: row.reactions,
                isEdited = row.isEdited,
                isDeleted = row.isDeleted,
                occurrenceIndex = resolvedWindowOcc,
                allowBareLocationUpgrade = isLocationUpgradeForStoredRow,
                allowDeletedTimestampFallback = !row.isDeleted,
                excludedLiveTextsInSameMinute = excludedLiveTextsForDeleted,
                verifiedConversationTitle = matchedGroup,
                expectedAlbumCount = row.expectedAlbumCount,
                mentions = row.mentions
            )
            val isAlbumUpgradeForStoredRow = !row.isDeleted &&
                row.expectedAlbumCount >= 2 &&
                existingMessages.any { ex ->
                    !ex.isDeleted &&
                        kotlin.math.abs(ex.timestamp - candidateTimestamp) <= 120_000L &&
                        ex.isFromSelf == finalIsOutgoing &&
                        ex.attachments.count {
                            it.category == com.veltz_org.wadrivesync.data.model.MediaCategory.IMAGES &&
                                !com.veltz_org.wadrivesync.data.media.MediaSyncHelper.isTemporaryPreviewFileName(it.fileName)
                        } < row.expectedAlbumCount
                }

            // Stop cross-source duplicates while allowing multi-occurrence repeats & live poll/location/contact/reply/album updates
            if (!isLiveRecoveryForDeletedRow &&
                !isPollVoteOrOptionUpdate &&
                !isLocationUpgradeForStoredRow &&
                !isContactPhoneUpgradeForStoredRow &&
                !isReplyQuoteUpgradeForStoredRow &&
                !isAlbumUpgradeForStoredRow &&
                MessageDeduplicator.isDuplicateCandidate(candidate, existingMessages)
            ) {
                if (rowPollQuestion != null || isRowLocation) {
                    rowDiagnosticNotes.add("DROP(dedup): ${row.messageText.take(28)}")
                }
                continue
            }

            if (!ignoreCachedScreenSignature &&
                !isLiveRecoveryForDeletedRow &&
                !isPollVoteOrOptionUpdate &&
                !isLocationUpgradeForStoredRow &&
                !isContactPhoneUpgradeForStoredRow &&
                !isAlbumUpgradeForStoredRow
            ) {
                val dispatchKey = "$matchedGroup|$existingKey|$resolvedWindowOcc|${rowNormReactions.orEmpty()}|${row.replyToText.orEmpty()}|${row.isEdited}|${row.isDeleted}|alb:${row.expectedAlbumCount}"
                if (wasRecentlyDispatched(dispatchKey, now)) {
                    continue
                }
            }

            if (rowPollQuestion != null) {
                rowDiagnosticNotes.add("MATCH(poll out=$finalIsOutgoing): $rowPollQuestion")
            } else if (isRowLocation) {
                rowDiagnosticNotes.add("MATCH(loc out=$finalIsOutgoing): ${row.messageText.replace('\n', ' ').take(34)}")
            }
            results.add(candidate)
        }
        if (sameMinuteRepairsOut != null) {
            for ((minuteFloorMs, storedVisualList) in visualStoredByMinute) {
                if (storedVisualList.size >= 2) {
                    sameMinuteRepairsOut.putAll(
                        computeSameMinuteVisualOrderRepairs(minuteFloorMs, storedVisualList)
                    )
                }
            }
        }
        if (rowDiagnosticNotes.isNotEmpty()) {
            repository.logDiagnostic(
                category = "CAPTURE",
                detail = rowDiagnosticNotes.take(4).joinToString(" | "),
                target = matchedGroup,
                deduplicateTopRepeated = true
            )
        }

        return results to rawScreenSignature
    }

    private fun wasRecentlyDispatched(key: String, nowMs: Long): Boolean {
        synchronized(dispatchLock) {
            val it = recentDispatchedRows.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (nowMs - entry.value > DISPATCH_COOLDOWN_MS) {
                    it.remove()
                }
            }
            val prev = recentDispatchedRows[key]
            if (prev != null && (nowMs - prev) <= DISPATCH_COOLDOWN_MS) {
                return true
            }
            recentDispatchedRows[key] = nowMs
            return false
        }
    }

    private fun detectFloatingPastDateDivider(
        root: AccessibilityNodeInfo,
        headerBottom: Int,
        screenWidth: Int
    ): Boolean {
        val maxStickyBottom = headerBottom + 180
        var foundPast = false
        var visited = 0
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || foundPast || depth > 6 || visited > 120) return
            visited++
            val resId = node.viewIdResourceName.orEmpty()
            val text = node.text?.toString()?.trim().orEmpty()
            if (text.isNotEmpty() && isDateDividerResourceId(resId)) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.top >= headerBottom - 24 && rect.bottom <= maxStickyBottom && rect.width() < screenWidth * 0.78f) {
                    if (classifyDateDividerKind(text, resId) == DividerKind.PAST) {
                        foundPast = true
                        return
                    }
                }
            }
            val count = node.childCount
            for (i in 0 until count) {
                val child = node.getChild(i) ?: continue
                try {
                    walk(child, depth + 1)
                } finally {
                    @Suppress("DEPRECATION")
                    runCatching { child.recycle() }
                }
                if (foundPast) return
            }
        }
        walk(root, 0)
        return foundPast
    }

    private fun findMessageRowNodes(
        root: AccessibilityNodeInfo,
        headerBottom: Int,
        chatBottom: Int,
        screenWidth: Int,
        screenHeight: Int,
        preferredListNode: AccessibilityNodeInfo? = null
    ): List<AccessibilityNodeInfo> {
        val messageList = if (preferredListNode != null && preferredListNode.childCount > 0) {
            preferredListNode
        } else {
            val listCandidates = mutableListOf<AccessibilityNodeInfo>()

            fun findScrollable(node: AccessibilityNodeInfo?, depth: Int = 0) {
                if (node == null || depth > 40) return
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val className = node.className?.toString().orEmpty()
                val isListType = node.isScrollable ||
                    className.contains("RecyclerView") ||
                    className.contains("ListView")
                if (isListType &&
                    rect.height() >= screenHeight * 0.25f &&
                    rect.width() >= screenWidth * 0.70f &&
                    rect.top < chatBottom &&
                    rect.bottom > headerBottom
                ) {
                    listCandidates.add(node)
                    return
                }
                for (i in 0 until node.childCount) {
                    findScrollable(node.getChild(i), depth + 1)
                }
            }

            findScrollable(root, 0)

            listCandidates.maxByOrNull { node ->
                val r = Rect()
                node.getBoundsInScreen(r)
                (node.childCount * 1000) + r.height()
            }
        }

        if (messageList != null && messageList.childCount > 0) {
            val rawChildren = (0 until messageList.childCount).mapNotNull { messageList.getChild(it) }
            // Handle single wrapper container inside RecyclerView/ScrollView
            if (rawChildren.size == 1 && rawChildren[0].childCount > 1) {
                val wrapper = rawChildren[0]
                return (0 until wrapper.childCount).mapNotNull { wrapper.getChild(it) }
            }
            return rawChildren
        }

        // Geometric fallback when no explicit scrollable node is flagged
        fun containsComposeInputNode(node: AccessibilityNodeInfo?, depth: Int = 0): Boolean {
            if (node == null || depth > 5) return false
            val cls = node.className?.toString().orEmpty()
            val rid = node.viewIdResourceName?.toString()?.lowercase(Locale.ROOT).orEmpty()
            if (isMessageInputClassName(cls, node.isEditable) ||
                rid.endsWith(":id/entry") ||
                rid.contains("compose_entry") ||
                rid.contains("compose_bar") ||
                rid.contains("input_layout") ||
                rid.endsWith(":id/send") ||
                rid.endsWith(":id/voice_note_btn")
            ) {
                return true
            }
            for (i in 0 until node.childCount) {
                if (containsComposeInputNode(node.getChild(i), depth + 1)) return true
            }
            return false
        }

        val fallbackRows = mutableListOf<AccessibilityNodeInfo>()
        fun collectFallbackRows(node: AccessibilityNodeInfo?) {
            if (node == null) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.top >= headerBottom &&
                rect.bottom <= chatBottom &&
                rect.height() in 24..(screenHeight * 0.88f).toInt() &&
                rect.width() >= screenWidth * 0.20f &&
                node.childCount in 1..25 &&
                !containsComposeInputNode(node) &&
                hasAnyTextDescendant(node)
            ) {
                fallbackRows.add(node)
                return
            }
            for (i in 0 until node.childCount) {
                collectFallbackRows(node.getChild(i))
            }
        }
        collectFallbackRows(root)
        return fallbackRows
    }

    private fun hasAnyTextDescendant(node: AccessibilityNodeInfo): Boolean {
        if (!node.text.isNullOrBlank()) return true
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (hasAnyTextDescendant(child)) return true
        }
        return false
    }

    private fun detectWindowRtlFromTree(
        root: AccessibilityNodeInfo,
        rootRect: Rect,
        headerBottom: Int,
        screenWidth: Int
    ): Boolean {
        var foundBackCenterX: Int? = null

        fun scanToolbar(node: AccessibilityNodeInfo?) {
            if (node == null || foundBackCenterX != null) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.top <= headerBottom) {
                val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
                if (desc.contains("back") || desc.contains("navigate up") || desc.contains("חזרה") || desc.contains("ניווט")) {
                    foundBackCenterX = rect.centerX()
                    return
                }
                for (i in 0 until node.childCount) {
                    scanToolbar(node.getChild(i))
                }
            }
        }

        scanToolbar(root)
        val backX = foundBackCenterX
        if (backX != null) {
            return backX > (rootRect.left + screenWidth / 2)
        }
        return resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
    }

    private data class RowInspectionResult(
        val dividerKind: DividerKind,
        val parsedRow: RawRowAnalysis?
    )

    private fun inspectSingleRowNode(
        rowNode: AccessibilityNodeInfo,
        rootRect: Rect,
        screenWidth: Int,
        screenHeight: Int,
        matchedGroup: String,
        isUiRtlFallback: Boolean,
        minBubbleNodeTop: Int = rootRect.top + (screenHeight * 0.14f).toInt(),
        maxBubbleNodeBottom: Int = rootRect.bottom - 12,
        dropLogOut: MutableList<String>? = null,
        isDirectOneToOneHint: Boolean? = null
    ): RowInspectionResult {
        val textNodes = mutableListOf<TextNodeInfo>()
        val descNodes = mutableListOf<DescNodeInfo>()
        val mediaRects = mutableListOf<Rect>()
        val albumImageTileRects = mutableListOf<Rect>()
        var isAlbumBubble = false
        var hasDeliveryStatus = false
        var hasProfileAvatarNode = false
        var hasOutgoingRowResourceId = false
        var isComposeOrUiChromeRow = false
        var hasMediaCue = false
        var hasSeekBar = false
        var hasPlayControl = false
        var hasLargeImageThumbnail = false
        var isCallOrBannerRow = false
        var isCallCardNode = false
        var nextPollRowGroupId = 0

        fun subtreeContainsPollMarker(node: AccessibilityNodeInfo?): Boolean {
            if (node == null) return false
            var hasDirectPollSignal = false
            var hasProgressOrCheck = false
            var hasVoteCountSignal = false
            fun walk(cur: AccessibilityNodeInfo?, depth: Int) {
                if (cur == null || depth > 18 || hasDirectPollSignal) return
                val rid = cur.viewIdResourceName?.toString()?.lowercase(Locale.ROOT).orEmpty()
                val cls = cur.className?.toString().orEmpty()
                if (rid.contains("poll") ||
                    cur.isCheckable ||
                    cls.contains("CheckBox", ignoreCase = true) ||
                    cls.contains("RadioButton", ignoreCase = true) ||
                    cls.contains("CompoundButton", ignoreCase = true)
                ) {
                    hasDirectPollSignal = true
                    return
                }
                if (cls.contains("ProgressBar", ignoreCase = true)) {
                    hasProgressOrCheck = true
                }
                val txt = cur.text?.toString()?.let { NotificationParser.cleanBiDi(it) }
                if (!txt.isNullOrBlank()) {
                    if (PollParser.isUiHintLine(txt)) {
                        hasDirectPollSignal = true
                        return
                    }
                    if (POLL_VOTE_COUNT_HINT_REGEX.containsMatchIn(txt)) {
                        hasVoteCountSignal = true
                    }
                }
                val desc = cur.contentDescription?.toString()?.let { NotificationParser.cleanBiDi(it) }
                if (!desc.isNullOrBlank()) {
                    if (PollParser.isUiHintLine(desc)) {
                        hasDirectPollSignal = true
                        return
                    }
                    if (POLL_VOTE_COUNT_HINT_REGEX.containsMatchIn(desc)) {
                        hasVoteCountSignal = true
                    }
                }
                if (hasProgressOrCheck && hasVoteCountSignal) return
                for (i in 0 until cur.childCount) {
                    walk(cur.getChild(i), depth + 1)
                    if (hasDirectPollSignal || (hasProgressOrCheck && hasVoteCountSignal)) return
                }
            }
            walk(node, 0)
            return hasDirectPollSignal || (hasProgressOrCheck && hasVoteCountSignal)
        }

        var isPollBubble = subtreeContainsPollMarker(rowNode)
        var isDocumentBubble = false
        var isLocationBubble = false
        var isContactCardBubble = false
        var isEventCardBubble = false
        var isViewOnceBubble = false
        var hasVideoCallIndicator = false
        var detectedDocExtension: String? = null
        val checkedPollOptionRects = mutableListOf<Rect>()
        val pollDescFallbackNodes = mutableListOf<PollTextNode>()
        var detectedMediaLabel: String? = null
        var extractedReplySender: String? = null
        var extractedReplyText: String? = null
        var extractedReactions: String? = null
        var profileAvatarSenderHint: String? = null
        var outerSenderFromQuoteWrapper: String? = null
        var hasEditedTimestampOrTag = false
        val rowExtractedUrls = linkedSetOf<String>()
        val rowExtraLocationSignals = linkedSetOf<String>()

        fun isPositiveSelectionDesc(lowerDesc: String): Boolean {
            if (lowerDesc.isBlank()) return false
            if (lowerDesc.contains("not selected") ||
                lowerDesc.contains("unselected") ||
                lowerDesc.contains("unchecked") ||
                lowerDesc.contains("not checked") ||
                lowerDesc.contains("not voted") ||
                lowerDesc.contains("no votes") ||
                lowerDesc.contains("0 votes") ||
                lowerDesc.contains("0 voted") ||
                lowerDesc.contains("people voted") ||
                lowerDesc.contains("לא נבחר") ||
                lowerDesc.contains("לא סומן") ||
                lowerDesc.contains("לא הצבעת") ||
                lowerDesc.contains("אין הצבעות")
            ) {
                return false
            }
            return lowerDesc == "selected" ||
                lowerDesc == "checked" ||
                lowerDesc == "נבחר" ||
                lowerDesc == "נבחרה" ||
                lowerDesc == "סומן" ||
                lowerDesc == "סומנה" ||
                lowerDesc == "הצבעת" ||
                lowerDesc.contains("you voted") ||
                POSITIVE_SELECTION_DESC_REGEX.containsMatchIn(lowerDesc)
        }

        fun extractOptionFallbackFromDesc(rawDesc: String): String? {
            val cleaned = NotificationParser.cleanBiDi(rawDesc)
                .replace(POLL_DESC_STATE_STRIP_REGEX, "")
                .replace(POLL_DESC_VOTES_SUFFIX_REGEX, "")
                .replace(POLL_DESC_EDGE_PUNCT_REGEX, "")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
            if (cleaned.isBlank() || PollParser.isUiHintLine(cleaned)) return null
            if (PollParser.parseVoteCountToken(cleaned) != null) return null
            return cleaned
        }

        fun isQuotedPreviewSubtree(n: AccessibilityNodeInfo, resId: String, rect: Rect): Boolean {
            if (n == rowNode) return false
            if (isQuotedReplyResourceId(resId)) return true
            if (isPollBubble || isContactCardBubble) return false
            val lowerParentRes = resId.lowercase(Locale.ROOT)
            if (lowerParentRes.contains("contact") ||
                lowerParentRes.contains("vcard") ||
                lowerParentRes.contains("button") ||
                lowerParentRes.contains("action")
            ) {
                return false
            }
            // Visual quoted-reply containers often render a narrow vertical accent bar child next to quoted snippet text
            if (n.childCount in 2..8 && rect.height() in 32..(screenHeight * 0.25f).toInt()) {
                var hasNonQuotePollControl = false
                var hasNarrowBar = false
                val childTexts = mutableListOf<String>()
                for (i in 0 until n.childCount) {
                    val c = n.getChild(i) ?: continue
                    val crId = c.viewIdResourceName?.toString()?.lowercase(Locale.ROOT).orEmpty()
                    val cCls = c.className?.toString().orEmpty()
                    val cTxt = c.text?.toString()?.let { NotificationParser.cleanBiDi(it) }?.trim().orEmpty()
                    if (cTxt.isNotBlank()) childTexts.add(cTxt)
                    val isExplicitQuoteChild = crId.contains("quoted") || crId.contains("reply")
                    if (!isExplicitQuoteChild && (c.isCheckable ||
                        crId.contains("poll") ||
                        crId.contains("contact") ||
                        crId.contains("vcard") ||
                        crId.contains("button") ||
                        crId.contains("action") ||
                        crId.contains("name_in_group") ||
                        crId.endsWith(":id/message_text") ||
                        crId.endsWith(":id/date") ||
                        cCls.contains("Button", ignoreCase = true) ||
                        cCls.contains("CheckBox", ignoreCase = true) ||
                        cCls.contains("RadioButton", ignoreCase = true) ||
                        cCls.contains("ProgressBar", ignoreCase = true))
                    ) {
                        hasNonQuotePollControl = true
                        break
                    }
                    val cr = Rect()
                    c.getBoundsInScreen(cr)
                    if (cr.width() in 1..20 && cr.height() >= 20 && c.text.isNullOrBlank()) {
                        hasNarrowBar = true
                    }
                }
                // Never treat WhatsApp contact card's bottom action bar ("Message | Add" / "View contact") as a quoted reply
                val isContactActionRow = childTexts.isNotEmpty() && childTexts.all {
                    NotificationParser.isContactActionChromeLine(it)
                }
                if (!hasNonQuotePollControl && !isContactActionRow && hasNarrowBar) {
                    return true
                }
            }
            return false
        }

        fun extractQuotedReplyFromNode(quoteRoot: AccessibilityNodeInfo): Pair<String?, String?> {
            return try {
                val explicitSenders = mutableListOf<Pair<Rect, String>>()
                var explicitText: String? = null
                var fallbackMediaLabel: String? = null
                val collectedTexts = mutableListOf<Pair<Rect, String>>()

                fun walkQuote(node: AccessibilityNodeInfo?) {
                    if (node == null) return
                    val qRect = Rect()
                    node.getBoundsInScreen(qRect)
                    if (qRect.width() <= 0 || qRect.height() <= 0) return
                    val qResId = node.viewIdResourceName?.toString()?.lowercase(Locale.ROOT).orEmpty()
                    val qText = node.text?.toString()?.let { NotificationParser.cleanBiDi(it) }?.trim().orEmpty()
                    val qDesc = node.contentDescription?.toString()?.let { NotificationParser.cleanBiDi(it) }?.lowercase(Locale.ROOT).orEmpty()
                    if ((qDesc.isNotBlank() || qResId.isNotBlank()) && fallbackMediaLabel == null) {
                        fallbackMediaLabel = inferQuotedOrPinnedMediaLabelFromDesc(qDesc, qResId)
                    }
                    if (qText.isNotBlank()) {
                        val isOuterBubbleSenderNode = qResId.contains("name_in_group") ||
                            qResId.contains("sender_name") ||
                            qResId.contains("participant_name")
                        val isSenderNode = !isOuterBubbleSenderNode && (
                            qResId.contains("quoted_title") ||
                                qResId.contains("quoted_name") ||
                                qResId.contains("quoted_push_name") ||
                                qResId.contains("push_name") ||
                                qResId.contains("reply_name") ||
                                qResId.endsWith(":id/author")
                            )
                        when {
                            isOuterBubbleSenderNode -> {
                                if (outerSenderFromQuoteWrapper == null && !NotificationParser.isStandalonePhoneNumberGhost(qText)) {
                                    outerSenderFromQuoteWrapper = qText
                                }
                            }
                            isSenderNode -> {
                                explicitSenders.add(qRect to qText)
                            }
                            qResId.contains("quoted_text") || qResId.contains("quoted_message") ||
                                qResId.contains("quoted_sub_text") || qResId.contains("quoted_caption") ||
                                qResId.contains("quoted_bullet") || qResId.contains("reply_text") ||
                                qResId.endsWith(":id/message_text") -> {
                                explicitText = if (explicitText.isNullOrBlank()) qText else "$explicitText $qText"
                                collectedTexts.add(qRect to qText)
                            }
                            else -> {
                                collectedTexts.add(qRect to qText)
                            }
                        }
                    }
                    for (i in 0 until node.childCount) {
                        walkQuote(node.getChild(i))
                    }
                }

                walkQuote(quoteRoot)
                // If an unsaved participant's quote header has both a phone number (`+972 50-...`)
                // and a push name (`~ Member Beta`), prefer the display name, learn the group-scoped
                // alias, and exclude both header tokens from the quoted body.
                val sortedExplicitSenders = explicitSenders
                    .sortedWith(compareBy<Pair<Rect, String>> { it.first.top }.thenBy { it.first.left })
                val headerTopRef = sortedExplicitSenders.firstOrNull()?.first?.top
                val adjacentHeaderNodes = if (headerTopRef != null) {
                    collectedTexts.filter { (rect, txt) ->
                        kotlin.math.abs(rect.top - headerTopRef) <= 65 &&
                            txt.length <= 60 &&
                            !txt.equals(explicitText, ignoreCase = true) &&
                            (NotificationParser.isStandalonePhoneNumberGhost(txt) ||
                                txt.startsWith("~") ||
                                sortedExplicitSenders.any { NotificationParser.isStandalonePhoneNumberGhost(it.second) })
                    }
                } else {
                    emptyList()
                }
                val allHeaderTokens = (sortedExplicitSenders + adjacentHeaderNodes).map { it.second }.distinct()
                val preferredNamedHeader = allHeaderTokens.firstOrNull { !NotificationParser.isStandalonePhoneNumberGhost(it) }
                // Also capture any standalone phone ghost inside collectedTexts (even if slightly outside top band)
                // so unsaved participant phone numbers (e.g. "+972 50-000-0102") are learned as group aliases
                // and NEVER glued onto explicitText with " · ".
                val strayPhoneTokens = collectedTexts.map { it.second }
                    .filter { txt ->
                        !txt.equals(explicitText, ignoreCase = true) &&
                            NotificationParser.isStandalonePhoneNumberGhost(txt)
                    }
                if (preferredNamedHeader != null) {
                    (allHeaderTokens.filter { NotificationParser.isStandalonePhoneNumberGhost(it) } + strayPhoneTokens)
                        .distinct()
                        .forEach { phoneTok ->
                            NotificationParser.registerObservedSenderAlias(phoneTok, preferredNamedHeader, groupName = matchedGroup)
                        }
                }
                val resolvedExplicitSender = preferredNamedHeader ?: allHeaderTokens.firstOrNull()
                val headerTokenSet = (allHeaderTokens + strayPhoneTokens)
                    .map { it.lowercase(Locale.ROOT) }
                    .toSet()

                val distinctSorted = collectedTexts
                    .sortedWith(compareBy<Pair<Rect, String>> { it.first.top }.thenBy { it.first.left })
                    .map { it.second }
                    .filter { txt ->
                        txt.lowercase(Locale.ROOT) !in headerTokenSet &&
                            !(txt.startsWith("~") && !txt.equals(explicitText, ignoreCase = true) && txt.length <= 50)
                    }
                    .distinct()

                val rawSender = resolvedExplicitSender ?: if (distinctSorted.size >= 2) distinctSorted.first() else null
                val bodyCandidates = if (resolvedExplicitSender != null) {
                    distinctSorted
                } else if (distinctSorted.size >= 2) {
                    distinctSorted.drop(1)
                } else {
                    distinctSorted
                }
                var rawBody = when {
                    !explicitText.isNullOrBlank() -> {
                        val extraMeta = bodyCandidates.filter { cand ->
                            !cand.equals(explicitText, ignoreCase = true) &&
                                !NotificationParser.isStandalonePhoneNumberGhost(cand) &&
                                !NotificationParser.isContactActionChromeLine(cand)
                        }
                        if (extraMeta.isNotEmpty()) {
                            val docExt = extraMeta.firstNotNullOfOrNull {
                                com.veltz_org.wadrivesync.data.media.MediaSyncHelper.extractDocumentExtensionFromMetadataLine(it)
                            }
                            val baseTitle = if (!docExt.isNullOrBlank() && !explicitText!!.endsWith(".$docExt", ignoreCase = true)) {
                                "${explicitText!!}.$docExt"
                            } else {
                                explicitText!!
                            }
                            (listOf(baseTitle) + extraMeta).joinToString(" · ")
                        } else {
                            explicitText
                        }
                    }
                    bodyCandidates.isNotEmpty() -> bodyCandidates.joinToString(" ")
                    else -> fallbackMediaLabel
                }
                if (!rawBody.isNullOrBlank() && AUDIO_DURATION_REGEX.matches(rawBody.trim())) {
                    val label = fallbackMediaLabel ?: "Voicemail"
                    rawBody = "$label (${rawBody.trim()})"
                }

                val cleanedSender = rawSender?.trim()?.takeIf { it.isNotBlank() }?.let { raw ->
                    if (raw.equals("You", ignoreCase = true) || raw.equals("Me", ignoreCase = true) || raw == "אני") {
                        "You"
                    } else {
                        NotificationParser.cleanSenderName(raw, matchedGroup).ifBlank { raw }
                    }
                }
                val cleanedBody = rawBody
                    ?.let { NotificationParser.stripPhoneLeaksFromQuoteText(trimTrailingScrapedArtifacts(it)) }
                    ?.takeIf { it.isNotBlank() }
                    ?: if (!cleanedSender.isNullOrBlank()) (fallbackMediaLabel ?: "Media") else null
                if (cleanedBody == null || NotificationParser.isBogusContactActionQuote(cleanedSender, cleanedBody)) {
                    null to null
                } else {
                    cleanedSender to cleanedBody
                }
            } catch (_: Throwable) {
                null to null
            }
        }

        fun extractReactionsFromNode(reactionRoot: AccessibilityNodeInfo): String? {
            return try {
                val pieces = mutableListOf<String>()
                fun walkReaction(node: AccessibilityNodeInfo?) {
                    if (node == null) return
                    val t = node.text?.toString()?.let { NotificationParser.cleanBiDi(it) }?.trim().orEmpty()
                    if (t.isNotBlank()) {
                        pieces.add(t)
                    }
                    for (i in 0 until node.childCount) {
                        walkReaction(node.getChild(i))
                    }
                }
                walkReaction(reactionRoot)
                val fromTexts = pieces.joinToString(" ").trim()
                val normalized = ReactionFormatter.normalize(fromTexts)
                if (normalized != null) {
                    normalized
                } else {
                    val desc = reactionRoot.contentDescription?.toString()?.let { NotificationParser.cleanBiDi(it) }.orEmpty()
                    ReactionFormatter.normalize(desc)
                }
            } catch (_: Throwable) {
                null
            }
        }

        fun detectPollOptionContainerCheckX(optionNode: AccessibilityNodeInfo): Int? {
            var foundCheckX: Int? = null
            var foundIconX: Int? = null
            var hasCheckControl = false
            var hasProgressBar = false
            var hasVoteCountHint = false
            var checkControlCount = 0
            val distinctIconBandYs = mutableListOf<Int>()
            var nestedOptionSubrowCount = 0
            var textLeafCount = 0
            var containsPollHeaderOrHint = false

            fun subtreeLooksLikeOptionSubrow(subNode: AccessibilityNodeInfo): Boolean {
                var subCheck = 0
                var subProgress = 0
                var subVoteHint = 0
                var subIcon = 0
                var subTexts = 0
                fun walkSub(n: AccessibilityNodeInfo?, d: Int) {
                    if (n == null || d > 4) return
                    val rid = n.viewIdResourceName?.toString()?.lowercase(Locale.ROOT).orEmpty()
                    val cls = n.className?.toString().orEmpty()
                    val t = n.text?.toString()?.let { NotificationParser.cleanBiDi(it) }?.trim().orEmpty()
                    if (t.isNotBlank() && !PollParser.isUiHintLine(t)) {
                        subTexts++
                        if (POLL_VOTE_COUNT_HINT_REGEX.containsMatchIn(t)) subVoteHint++
                    }
                    val isChk = n.isCheckable ||
                        cls.contains("CheckBox", ignoreCase = true) ||
                        cls.contains("RadioButton", ignoreCase = true) ||
                        cls.contains("CompoundButton", ignoreCase = true) ||
                        rid.contains("poll_option_checkbox") ||
                        rid.contains("poll_option_check")
                    if (isChk) {
                        subCheck++
                    } else if (cls.contains("ProgressBar", ignoreCase = true)) {
                        subProgress++
                    } else if (t.isBlank() && (cls.contains("ImageView", ignoreCase = true) || cls == "android.view.View")) {
                        val ir = Rect()
                        n.getBoundsInScreen(ir)
                        if (ir.width() in 18..130 && ir.height() in 18..130) subIcon++
                    }
                    for (i in 0 until n.childCount) walkSub(n.getChild(i), d + 1)
                }
                walkSub(subNode, 0)
                return subTexts >= 1 && (subCheck >= 1 || (subProgress >= 1 && subVoteHint >= 1) || subIcon >= 1)
            }

            fun scanOptionChild(node: AccessibilityNodeInfo?, depth: Int) {
                if (node == null || depth > 6 || containsPollHeaderOrHint) return
                val rid = node.viewIdResourceName?.toString()?.lowercase(Locale.ROOT).orEmpty()
                val cls = node.className?.toString().orEmpty()
                if (rid.contains("poll_name") ||
                    rid.contains("poll_question") ||
                    rid.contains("poll_title") ||
                    rid.endsWith(":id/poll_header")
                ) {
                    containsPollHeaderOrHint = true
                    return
                }
                if (depth == 1 && node.childCount >= 2 && subtreeLooksLikeOptionSubrow(node)) {
                    nestedOptionSubrowCount++
                }
                val t = node.text?.toString()?.let { NotificationParser.cleanBiDi(it) }?.trim().orEmpty()
                if (t.isNotBlank()) {
                    if (PollParser.isUiHintLine(t)) {
                        containsPollHeaderOrHint = true
                        return
                    }
                    if (POLL_VOTE_COUNT_HINT_REGEX.containsMatchIn(t)) {
                        hasVoteCountHint = true
                    }
                    textLeafCount++
                }
                val isCheck = node.isCheckable ||
                    cls.contains("CheckBox", ignoreCase = true) ||
                    cls.contains("RadioButton", ignoreCase = true) ||
                    cls.contains("CompoundButton", ignoreCase = true) ||
                    rid.contains("poll_option_checkbox") ||
                    rid.contains("poll_option_check")
                if (isCheck) {
                    hasCheckControl = true
                    checkControlCount++
                    if (foundCheckX == null) {
                        val cr = Rect()
                        node.getBoundsInScreen(cr)
                        if (cr.width() > 0 && cr.height() > 0) {
                            foundCheckX = cr.centerX()
                        }
                    }
                } else if (cls.contains("ProgressBar", ignoreCase = true)) {
                    hasProgressBar = true
                } else if (depth in 1..3 &&
                    t.isBlank() &&
                    (cls.contains("ImageView", ignoreCase = true) || cls == "android.view.View")
                ) {
                    val ir = Rect()
                    node.getBoundsInScreen(ir)
                    if (ir.width() in 18..130 && ir.height() in 18..130) {
                        if (distinctIconBandYs.none { prevY -> kotlin.math.abs(prevY - ir.centerY()) <= 45 }) {
                            distinctIconBandYs.add(ir.centerY())
                        }
                        if (foundIconX == null) {
                            foundIconX = ir.centerX()
                        }
                    }
                }
                for (i in 0 until node.childCount) {
                    scanOptionChild(node.getChild(i), depth + 1)
                }
            }

            scanOptionChild(optionNode, 0)
            return resolvePollOptionContainerCheckX(
                containsPollHeaderOrHint = containsPollHeaderOrHint,
                hasCheckControl = hasCheckControl,
                foundCheckX = foundCheckX,
                foundIconX = foundIconX,
                textLeafCount = textLeafCount,
                checkControlCount = checkControlCount,
                circleIconCount = distinctIconBandYs.size,
                nestedOptionSubrowCount = nestedOptionSubrowCount,
                hasProgressBar = hasProgressBar,
                hasVoteCountHint = hasVoteCountHint
            )
        }

        fun traverse(
            n: AccessibilityNodeInfo?,
            inheritedOptionChecked: Boolean = false,
            inheritedPollRowGroupId: Int = -1,
            inheritedPollCheckCenterX: Int? = null,
            inheritedInsideProfileAvatar: Boolean = false,
            inheritedInsideSenderHeader: Boolean = false
        ) {
            if (n == null || isCallOrBannerRow || isComposeOrUiChromeRow) return
            val rect = Rect()
            n.getBoundsInScreen(rect)
            val visible = rect.width() > 0 && rect.height() > 0
            val className = n.className?.toString().orEmpty()
            val resId = n.viewIdResourceName?.toString().orEmpty()
            val lowerRes = resId.lowercase(Locale.ROOT)
            val rawDescPre = n.contentDescription?.toString()?.let { NotificationParser.cleanBiDi(it) }.orEmpty()
            val lowerDescPre = rawDescPre.lowercase(Locale.ROOT)
            if (lowerRes.contains("outgoing") ||
                lowerRes.contains("from_me") ||
                lowerRes.contains("row_out") ||
                className.contains("Outgoing", ignoreCase = true)
            ) {
                hasOutgoingRowResourceId = true
            }
            val isLinkPreviewNode = lowerRes.contains("web_page") ||
                lowerRes.contains("link_preview") ||
                lowerRes.contains("url_preview") ||
                lowerRes.contains("preview_container") ||
                lowerRes.contains("link_card") ||
                lowerRes.contains("favicon")
            val isNodeProfileAvatar = n !== rowNode &&
                !isLinkPreviewNode &&
                isDirectOneToOneHint != true && (
                isProfileAvatarResourceId(resId) ||
                    lowerDescPre.contains("profile photo") ||
                    lowerDescPre.contains("תמונת פרופיל")
                )
            if (isNodeProfileAvatar) {
                hasProfileAvatarNode = true
                if (profileAvatarSenderHint == null) {
                    profileAvatarSenderHint = extractSenderFromAvatarDesc(rawDescPre)
                }
            }
            val nextInsideProfileAvatar = inheritedInsideProfileAvatar || isNodeProfileAvatar
            val isNodeSenderHeaderContainer = n !== rowNode && (
                lowerRes.contains("name_in_group") ||
                    lowerRes.contains("sender_name") ||
                    lowerRes.contains("push_name") ||
                    lowerRes.contains("participant_name") ||
                    lowerRes.contains("participant_header") ||
                    lowerRes.endsWith(":id/author")
                )
            val nextInsideSenderHeader = inheritedInsideSenderHeader || isNodeSenderHeaderContainer
            if (isMessageInputClassName(className, n.isEditable) ||
                lowerRes.endsWith(":id/entry") ||
                lowerRes.contains("compose_entry") ||
                lowerRes.contains("compose_bar") ||
                lowerRes.contains("input_layout") ||
                lowerRes.endsWith(":id/send") ||
                lowerRes.endsWith(":id/voice_note_btn")
            ) {
                isComposeOrUiChromeRow = true
                return
            }
            if (isQuotedPreviewSubtree(n, resId, rect)) {
                if (extractedReplyText == null) {
                    val (qSender, qBody) = extractQuotedReplyFromNode(n)
                    if (!qBody.isNullOrBlank()) {
                        extractedReplySender = qSender
                        extractedReplyText = qBody
                    }
                }
                return
            }
            if (visible && isReactionResourceId(resId)) {
                if (extractedReactions == null) {
                    extractedReactions = extractReactionsFromNode(n)
                }
                return
            }
            val isCheckControl = className.contains("CheckBox", ignoreCase = true) ||
                className.contains("RadioButton", ignoreCase = true) ||
                className.contains("CompoundButton", ignoreCase = true) ||
                className.contains("Switch", ignoreCase = true) ||
                n.isCheckable ||
                lowerRes.contains("poll_option_checkbox") ||
                lowerRes.contains("poll_option_check")
            if (lowerRes.contains("poll") || isCheckControl) {
                isPollBubble = true
            }
            var nextPollRowGroupIdForChildren = inheritedPollRowGroupId
            var nextPollCheckXForChildren = inheritedPollCheckCenterX
            if (isPollBubble &&
                inheritedPollRowGroupId < 0 &&
                n !== rowNode &&
                visible &&
                n.childCount in 2..12 &&
                rect.height() in 24..(screenHeight * 0.22f).toInt()
            ) {
                val detectedCheckX = detectPollOptionContainerCheckX(n)
                if (detectedCheckX != null) {
                    nextPollRowGroupIdForChildren = nextPollRowGroupId++
                    nextPollCheckXForChildren = detectedCheckX.takeIf { it >= 0 }
                }
            }
            val rawDesc = n.contentDescription?.toString()?.let { NotificationParser.cleanBiDi(it) }.orEmpty()
            val rawTextEarly = n.text?.toString()?.let { NotificationParser.cleanBiDi(it) }.orEmpty()
            val isForwardActionControl = n !== rowNode && (
                lowerRes.endsWith(":id/forward") ||
                    lowerRes.endsWith(":id/forward_btn") ||
                    lowerRes.endsWith(":id/forward_button") ||
                    HtmlGenerator.isForwardActionUiLabel(rawDesc) ||
                    (rawTextEarly.isNotBlank() &&
                        !lowerRes.endsWith(":id/message_text") &&
                        !lowerRes.endsWith(":id/caption") &&
                        HtmlGenerator.isForwardActionUiLabel(rawTextEarly))
                )
            if (isForwardActionControl) {
                return
            }
            val lowerDesc = rawDesc.lowercase(Locale.ROOT)
            val isPositiveDescSelected = isPositiveSelectionDesc(lowerDesc)
            val isOptionContainerChecked = isPollBubble &&
                n !== rowNode &&
                rect.height() in 36..(screenHeight * 0.14f).toInt() &&
                n.isChecked &&
                (nextPollRowGroupIdForChildren >= 0 ||
                    lowerRes.contains("poll_option") ||
                    (0 until n.childCount).any { idx ->
                        val c = n.getChild(idx)
                        c != null && (c.isCheckable ||
                            c.className?.toString()?.contains("CheckBox", ignoreCase = true) == true ||
                            c.className?.toString()?.contains("RadioButton", ignoreCase = true) == true)
                    })
            val nodeChecked = if (isCheckControl) {
                n.isChecked || isPositiveDescSelected
            } else {
                isOptionContainerChecked || (isPositiveDescSelected && rect.height() <= (screenHeight * 0.14f).toInt())
            }
            if (visible && nodeChecked && (isCheckControl || nextPollRowGroupIdForChildren >= 0 || isOptionContainerChecked)) {
                checkedPollOptionRects.add(rect)
            }
            val nextInheritedChecked = (inheritedOptionChecked && nextPollRowGroupIdForChildren >= 0) ||
                (nodeChecked && n !== rowNode && nextPollRowGroupIdForChildren >= 0 && rect.height() <= (screenHeight * 0.14f).toInt())

            if (resId.contains("call_notification", ignoreCase = true) ||
                resId.contains("ongoing_call", ignoreCase = true) ||
                resId.endsWith(":id/call_banner")
            ) {
                isCallOrBannerRow = true
                return
            }
            if (!isPollBubble && (
                    lowerRes.contains("call_log") ||
                        lowerRes.contains("call_bubble") ||
                        lowerRes.contains("call_info") ||
                        lowerRes.contains("call_type") ||
                        lowerRes.contains("call_duration") ||
                        lowerRes.contains("call_title") ||
                        lowerRes.contains("call_icon") ||
                        CallParser.isVideoCallResourceId(lowerRes)
                    )
            ) {
                isCallCardNode = true
                if (CallParser.isVideoCallResourceId(lowerRes)) {
                    hasVideoCallIndicator = true
                }
            }
            if (!isPollBubble && (
                    lowerRes.contains("contact_card") ||
                        lowerRes.contains("contacts_card") ||
                        lowerRes.contains("vcard") ||
                        lowerRes.contains("view_contact") ||
                        lowerRes.contains("add_contact")
                    )
            ) {
                isContactCardBubble = true
                hasMediaCue = false
            }
            if (!isPollBubble && (
                    lowerRes.contains("event_card") ||
                        lowerRes.contains("chat_event") ||
                        lowerRes.contains("event_title") ||
                        lowerRes.contains("event_name") ||
                        lowerRes.contains("event_date") ||
                        lowerRes.contains("event_time") ||
                        lowerRes.contains("event_location") ||
                        lowerRes.contains("event_response")
                    )
            ) {
                isEventCardBubble = true
                hasMediaCue = false
            }
            if (!isPollBubble && lowerRes.contains("view_once")) {
                isViewOnceBubble = true
                hasMediaCue = true
            }

            if (visible && className.contains("SeekBar", ignoreCase = true)) {
                hasSeekBar = true
                hasMediaCue = true
                detectedMediaLabel = detectedMediaLabel ?: "Voicemail"
                mediaRects.add(rect)
            }

            if (!isPollBubble && isAlbumResourceId(resId)) {
                isAlbumBubble = true
            }

            val isStickerNode = !isPollBubble &&
                !isLocationBubble &&
                !isContactCardBubble &&
                !isEventCardBubble &&
                !nextInsideProfileAvatar &&
                (lowerRes.contains("sticker") || className.contains("Sticker", ignoreCase = true))
            if (isStickerNode) {
                hasMediaCue = true
                if (detectedMediaLabel == null || detectedMediaLabel == "Photo") {
                    detectedMediaLabel = "Sticker"
                }
            }

            if (visible &&
                !nextInsideProfileAvatar &&
                !isStickerNode &&
                (className.contains("ImageView", ignoreCase = true) || isAlbumResourceId(resId)) &&
                rect.width() >= (screenWidth * 0.14f).toInt() &&
                rect.height() >= (screenWidth * 0.10f).toInt() &&
                rect.width() < (screenWidth * 0.92f).toInt()
            ) {
                val isDistinctTile = albumImageTileRects.none { existingRect ->
                    kotlin.math.abs(existingRect.centerX() - rect.centerX()) <= 28 &&
                        kotlin.math.abs(existingRect.centerY() - rect.centerY()) <= 28
                }
                if (isDistinctTile) {
                    albumImageTileRects.add(Rect(rect))
                }
                if (rect.width() >= (screenWidth * 0.24f).toInt() &&
                    rect.height() >= (screenWidth * 0.18f).toInt()
                ) {
                    hasLargeImageThumbnail = true
                    mediaRects.add(rect)
                } else if (isAlbumBubble || albumImageTileRects.size >= 2) {
                    hasLargeImageThumbnail = true
                    mediaRects.add(rect)
                }
            }

            if (!isEventCardBubble && !isContactCardBubble &&
                (isLocationResourceId(resId, includeMapHint = true) ||
                    className.contains("MapView", ignoreCase = true))
            ) {
                isLocationBubble = true
                hasMediaCue = false
                detectedMediaLabel = "Location"
                if (visible && className.contains("MapView", ignoreCase = true) && rect.width() < (screenWidth * 0.92f).toInt()) {
                    mediaRects.add(rect)
                }
            }
            if (!isPollBubble && isDocumentResourceId(resId)) {
                isDocumentBubble = true
                hasMediaCue = true
                detectedMediaLabel = "Document"
            }

            val stateDescEarly = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                n.stateDescription?.toString()?.let { NotificationParser.cleanBiDi(it).lowercase(Locale.ROOT) }.orEmpty()
            } else {
                ""
            }
            // Check delivery status ticks/descriptions even if bottom edge is slightly clipped on tall link-preview bubbles.
            if (isDeliveryStatusIndicator(lowerDesc, lowerRes, className) ||
                (stateDescEarly.isNotBlank() && isDeliveryStatusIndicator(stateDescEarly, lowerRes, className))
            ) {
                hasDeliveryStatus = true
            }

            if (visible && rawDesc.isNotBlank()) {
                if (HtmlGenerator.extractCoordinatesPair(rawDesc) != null ||
                    HtmlGenerator.extractDirectMapsUrl(rawDesc) != null
                ) {
                    rowExtraLocationSignals.add(rawDesc)
                }
                val isMapChromeDesc = HtmlGenerator.isMapUiChromeLabel(rawDesc)
                if (isMapChromeDesc) {
                    isLocationBubble = true
                    hasMediaCue = false
                    detectedMediaLabel = "Location"
                    if (rect.width() in 32..(screenWidth * 0.92f).toInt()) {
                        mediaRects.add(rect)
                    }
                } else {
                // Ignore small edge profile avatars when scanning media content descriptions
                val isProfileAvatar = lowerDesc.contains("profile photo") ||
                    lowerDesc.contains("תמונת פרופיל") ||
                    (rect.width() <= 130 && rect.height() <= 130 &&
                        (rect.left - rootRect.left < 60 || rootRect.right - rect.right < 60))
                val isImageView = className.contains("ImageView", ignoreCase = true)

                descNodes.add(
                    DescNodeInfo(
                        desc = rawDesc,
                        rect = rect,
                        resId = resId,
                        isProfileAvatar = isProfileAvatar,
                        isImageView = isImageView
                    )
                )

                if (isPollBubble &&
                    rect.top >= rootRect.top &&
                    rect.bottom <= maxBubbleNodeBottom &&
                    n.text.isNullOrBlank() &&
                    (isCheckControl || lowerRes.contains("poll_option") || lowerRes.contains("option") || nextPollRowGroupIdForChildren >= 0)
                ) {
                    extractOptionFallbackFromDesc(rawDesc)?.let { optionText ->
                        pollDescFallbackNodes.add(
                            PollTextNode(
                                text = optionText,
                                rect = rect,
                                resId = resId,
                                isCheckedOrSelected = nextInheritedChecked || nodeChecked,
                                rowGroupId = nextPollRowGroupIdForChildren,
                                checkControlCenterX = nextPollCheckXForChildren
                            )
                        )
                    }
                }

                if (!isProfileAvatar && (!isPollBubble || isImageView)) {
                    if (lowerDesc == "play" || lowerDesc == "pause" || lowerDesc == "הפעל" || lowerDesc == "השהה") {
                        hasPlayControl = true
                    }
                    when {
                        CallParser.isExplicitVideoCallIndicator(rawDesc) ||
                            (isCallCardNode && CallParser.containsVideoHintInCallContext(rawDesc)) -> {
                            isCallCardNode = true
                            hasVideoCallIndicator = true
                            hasMediaCue = false
                        }
                        lowerDesc.contains("contact card") || lowerDesc.contains("vcard") ||
                            lowerDesc.contains("כרטסת איש קשר") -> {
                            isContactCardBubble = true
                            hasMediaCue = false
                        }
                        lowerDesc.contains("location") || lowerDesc.contains("pinned location") ||
                            lowerDesc.contains("current location") || lowerDesc.contains("live location") ||
                            lowerDesc.contains("מיקום") || lowerDesc.contains("מפה") || lowerDesc.contains("waze") ||
                            HtmlGenerator.extractGoogleMapsSearchUrls(rawDesc).isNotEmpty() ||
                            NotificationParser.isLocationSignalText(rawDesc) -> {
                            isLocationBubble = true
                            hasMediaCue = false
                            detectedMediaLabel = "Location"
                        }
                        NotificationParser.isViewOnceText(rawDesc) ||
                            lowerDesc.contains("view once") ||
                            lowerDesc.contains("לצפייה חד") -> {
                            isViewOnceBubble = true
                            hasMediaCue = true
                            detectedMediaLabel = NotificationParser.normalizeViewOnceLabel(
                                raw = rawDesc,
                                assumeViewOnceBubble = true
                            ) ?: detectedMediaLabel
                        }
                        lowerDesc.contains("voice message") || lowerDesc.contains("הודעה קולית") ||
                            lowerDesc.contains("play voice") || lowerDesc.contains("audio") ||
                            lowerDesc.contains("שמע") -> {
                            if (!isLocationBubble) {
                                hasMediaCue = true
                                detectedMediaLabel = detectedMediaLabel ?: "Voicemail"
                            }
                        }
                        lowerDesc.contains("animated gif") ||
                            GIF_WORD_REGEX.containsMatchIn(lowerDesc) ||
                            lowerDesc.contains("גיף") ||
                            lowerDesc.contains("ג'יף") -> {
                            if (!isLocationBubble) {
                                hasMediaCue = true
                                detectedMediaLabel = "GIF"
                            }
                        }
                        lowerDesc.contains("video") || lowerDesc.contains("סרטון") || lowerDesc.contains("וידאו") -> {
                            if (!isLocationBubble && !isCallCardNode) {
                                hasMediaCue = true
                                detectedMediaLabel = detectedMediaLabel ?: "Video"
                            }
                        }
                        lowerDesc.contains("sticker") || lowerDesc.contains("מדבקה") || lowerDesc.contains("סטיקר") -> {
                            if (!isLocationBubble) {
                                hasMediaCue = true
                                if (detectedMediaLabel == null || detectedMediaLabel == "Photo") {
                                    detectedMediaLabel = "Sticker"
                                }
                            }
                        }
                        lowerDesc.contains("photo") || lowerDesc.contains("image") ||
                            lowerDesc.contains("תמונה") -> {
                            if (!isLocationBubble) {
                                hasMediaCue = true
                                detectedMediaLabel = detectedMediaLabel ?: "Photo"
                            }
                        }
                        lowerDesc.contains("document") || lowerDesc.contains("pdf") ||
                            lowerDesc.contains("קובץ") || lowerDesc.contains("מסמך") -> {
                            if (!isLocationBubble) {
                                isDocumentBubble = true
                                hasMediaCue = true
                                detectedMediaLabel = "Document"
                            }
                        }
                    }
                }
                }
            }

            val rawCharSeq = n.text
            val isQuotedNode = lowerRes.contains("quoted")
            if (!isQuotedNode && rawCharSeq is android.text.Spanned) {
                runCatching {
                    rawCharSeq.getSpans(0, rawCharSeq.length, android.text.style.URLSpan::class.java)
                }.getOrNull()?.forEach { span ->
                    val spanUrl = span?.url?.trim()?.takeIf { it.isNotBlank() } ?: return@forEach
                    rowExtractedUrls.add(spanUrl)
                    if (NotificationParser.isLocationUri(spanUrl)) {
                        rowExtraLocationSignals.add(spanUrl)
                        isLocationBubble = true
                        hasMediaCue = false
                        detectedMediaLabel = "Location"
                    }
                }
            }
            // Capture full HTTP(S) URLs from ANY non-quoted node inside the bubble (even if WhatsApp renames
            // resource IDs or clips the URL below tall Instagram Reel / YouTube Shorts preview cards).
            if (!isQuotedNode) {
                val rawNodeStr = rawCharSeq?.toString()?.let { NotificationParser.cleanBiDi(it) }.orEmpty()
                for (source in listOf(rawNodeStr, rawDescPre)) {
                    if (source.contains("http://", ignoreCase = true) || source.contains("https://", ignoreCase = true)) {
                        for (seg in HtmlGenerator.splitTextWithLinks(source)) {
                            if (seg is HtmlGenerator.LinkTextSegment.Url &&
                                (seg.url.startsWith("https://", ignoreCase = true) || seg.url.startsWith("http://", ignoreCase = true))
                            ) {
                                rowExtractedUrls.add(seg.url)
                            }
                        }
                    }
                }
            }
            if (visible) {
                val stateDescStr = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    n.stateDescription?.toString()?.let { NotificationParser.cleanBiDi(it).trim() }.orEmpty()
                } else {
                    ""
                }
                val tooltipStr = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                    n.tooltipText?.toString()?.let { NotificationParser.cleanBiDi(it).trim() }.orEmpty()
                } else {
                    ""
                }
                for (aux in listOf(stateDescStr, tooltipStr)) {
                    if (aux.isNotBlank()) {
                        if (NotificationParser.isLocationUri(aux) ||
                            HtmlGenerator.extractCoordinatesPair(aux) != null ||
                            HtmlGenerator.extractDirectMapsUrl(aux) != null
                        ) {
                            rowExtraLocationSignals.add(aux)
                            rowExtractedUrls.add(aux)
                        } else if (aux.startsWith("tel:", ignoreCase = true) || aux.contains("wa.me/", ignoreCase = true)) {
                            rowExtractedUrls.add(aux)
                        }
                    }
                }
                runCatching {
                    val extras = n.extras
                    for (ek in extras.keySet()) {
                        @Suppress("DEPRECATION")
                        val ev = extras.get(ek) ?: continue
                        val es = ev.toString().trim()
                        if (es.isNotBlank() && (
                                NotificationParser.isLocationUri(es) ||
                                    HtmlGenerator.extractCoordinatesPair(es) != null ||
                                    es.startsWith("tel:", ignoreCase = true) ||
                                    es.contains("wa.me/", ignoreCase = true)
                            )
                        ) {
                            rowExtractedUrls.add(es)
                            if (NotificationParser.isLocationUri(es) || HtmlGenerator.extractCoordinatesPair(es) != null) {
                                rowExtraLocationSignals.add(es)
                            }
                        }
                    }
                }
            }

            val rawText = rawCharSeq?.toString()?.let { NotificationParser.cleanBiDi(it) }.orEmpty()
            if (visible && rawText.isNotBlank()) {
                if (CallParser.isActiveOngoingCallBanner(rawText)) {
                    isCallOrBannerRow = true
                    return
                }
                val effectiveMinNodeTop = if (isPollBubble) rootRect.top else minBubbleNodeTop
                if (rect.top >= effectiveMinNodeTop && rect.bottom <= maxBubbleNodeBottom) {
                    val isDateNode = lowerRes.endsWith(":id/date")
                    if (isDateNode && (rawText.contains('✓') || rawText.contains('✔'))) {
                        hasDeliveryStatus = true
                    }
                    val strippedClock = stripEditedTimestampPrefix(rawText)
                    val hasEditedClockPrefix = hasEditedTimestampPrefix(rawText) &&
                        (isDateNode || TIMESTAMP_ONLY_REGEX.matches(strippedClock))
                    val rawLower = rawText.trim().lowercase()
                    if (hasEditedClockPrefix || rawLower == "edited" || rawLower == "נערך") {
                        hasEditedTimestampOrTag = true
                    }
                    val nodeText = if (hasEditedClockPrefix) strippedClock else rawText
                    val isSenderHeader = nextInsideSenderHeader ||
                        lowerRes.contains("name_in_group") ||
                        lowerRes.contains("sender_name") ||
                        lowerRes.contains("push_name") ||
                        lowerRes.contains("participant_name") ||
                        lowerRes.endsWith(":id/author") ||
                        (!isContactCardBubble && !isEventCardBubble && lowerRes.endsWith(":id/contact_name"))
                    val isBodyNode = !isSenderHeader && (
                        lowerRes.endsWith(":id/message_text") ||
                            lowerRes.endsWith(":id/caption") ||
                            lowerRes.endsWith(":id/document_title") ||
                            lowerRes.contains("place_") ||
                            lowerRes.contains("contact_name") ||
                            lowerRes.contains("vcard") ||
                            lowerRes.contains("event_title") ||
                            lowerRes.contains("event_name") ||
                            lowerRes.contains("event_date") ||
                            lowerRes.contains("event_time") ||
                            lowerRes.contains("event_location") ||
                            lowerRes.contains("poll_name") ||
                            lowerRes.contains("poll_question") ||
                            lowerRes.contains("poll_title") ||
                            lowerRes.endsWith(":id/poll_header")
                        )
                    val trimmedNodeText = nodeText.trim()
                    val avatarMaxDim = maxOf(180, (screenWidth * 0.18f).toInt())
                    val avatarEdgeMax = maxOf(220, (screenWidth * 0.24f).toInt())
                    val isAvatarInitialBadgeText = nextInsideProfileAvatar || (
                        isDirectOneToOneHint != true &&
                            !isBodyNode &&
                            !isSenderHeader &&
                            !isLinkPreviewNode &&
                            trimmedNodeText.length == 1 &&
                            trimmedNodeText[0].isLetter() &&
                            rect.width() <= avatarMaxDim &&
                            rect.height() <= avatarMaxDim &&
                            (rect.left - rootRect.left <= avatarEdgeMax || rootRect.right - rect.right <= avatarEdgeMax)
                        )
                    if (isAvatarInitialBadgeText) {
                        hasProfileAvatarNode = true
                        return
                    }
                    val isEditableHintPlaceholder = !isBodyNode && (
                        (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
                            !n.hintText.isNullOrBlank() &&
                            rawText.trim().equals(NotificationParser.cleanBiDi(n.hintText.toString()).trim(), ignoreCase = true)) ||
                            rawLower in COMPOSE_PLACEHOLDER_LABELS
                        )
                    if (isEditableHintPlaceholder) {
                        return
                    }
                    if (PollParser.isUiHintLine(rawText) || lowerRes.contains("poll")) {
                        isPollBubble = true
                    }
                    val isContactActionButtonNode = !isPollBubble && !isBodyNode && rawLower in CONTACT_CARD_BUTTON_LABELS
                    if (isContactActionButtonNode) {
                        if (rawLower != "view all" && rawLower != "הצג הכל" && rawLower != "הצג הכול") {
                            isContactCardBubble = true
                            hasMediaCue = false
                        }
                    }
                    val isEventActionButtonNode = !isPollBubble && !isBodyNode && rawLower in EVENT_CARD_BUTTON_LABELS
                    if (isEventActionButtonNode || (!isPollBubble && com.veltz_org.wadrivesync.data.model.EventParser.isEventText(nodeText))) {
                        isEventCardBubble = true
                        hasMediaCue = false
                    }
                    if (!isPollBubble && (lowerRes.contains("view_once") || NotificationParser.isViewOnceText(nodeText))) {
                        isViewOnceBubble = true
                        hasMediaCue = true
                    }
                    if (!isEventCardBubble && !isContactCardBubble &&
                        (HtmlGenerator.extractGoogleMapsSearchUrls(nodeText).isNotEmpty() ||
                            isLocationResourceId(resId, includeMapHint = true) ||
                            NotificationParser.isLocationSignalText(nodeText) ||
                            HtmlGenerator.isGenericWhatsAppLocationCardText(nodeText) ||
                            rawLower == "location" ||
                            rawLower == "location shared" ||
                            rawLower == "shared location" ||
                            rawLower == "pinned location" ||
                            rawLower == "current location" ||
                            rawLower == "live location" ||
                            rawLower.startsWith("live location ") ||
                            rawLower == "view live location" ||
                            rawLower == "stop sharing" ||
                            rawLower == "sharing live location" ||
                            rawLower == "מיקום" ||
                            rawLower == "מיקום חי" ||
                            rawLower.startsWith("מיקום חי ") ||
                            rawLower == "מיקום משותף" ||
                            rawLower == "מיקום מוצמד" ||
                            rawLower == "מיקום נוכחי" ||
                            rawLower == "נשלח מיקום" ||
                            rawLower == "צפייה במיקום החי" ||
                            rawLower == "שיתוף המיקום החי הסתיים" ||
                            rawLower == "הפסקת שיתוף" ||
                            rawLower == "הפסקת השיתוף")
                    ) {
                        isLocationBubble = true
                        hasMediaCue = false
                        detectedMediaLabel = "Location"
                    }
                    val skipMapOrForwardNode = isContactActionButtonNode ||
                        isEventActionButtonNode ||
                        HtmlGenerator.isForwardActionUiLabel(nodeText) || (
                        HtmlGenerator.isMapUiChromeLabel(nodeText) && (
                            isLocationBubble ||
                                detectedMediaLabel == "Location" ||
                                !isBodyNode ||
                                rawLower.contains("google map") ||
                                rawLower == "map marker" ||
                                rawLower == "open in navigation" ||
                                rawLower == "open in google maps"
                            )
                        )
                    if (HtmlGenerator.isMapUiChromeLabel(nodeText) && skipMapOrForwardNode) {
                        isLocationBubble = true
                        hasMediaCue = false
                        detectedMediaLabel = "Location"
                    }
                    if (!skipMapOrForwardNode) {
                        textNodes.add(
                            TextNodeInfo(
                                text = nodeText,
                                rect = rect,
                                isClickable = n.isClickable,
                                isExplicitDate = isDateNode,
                                isSenderHeaderNode = isSenderHeader,
                                isBodyNode = isBodyNode,
                                resId = resId,
                                isCheckedOrSelected = nextInheritedChecked || (n.isChecked && isCheckControl),
                                rowGroupId = nextPollRowGroupIdForChildren,
                                checkControlCenterX = nextPollCheckXForChildren
                            )
                        )
                        val isLikelyVisualPhotoOrAlbum = isAlbumBubble ||
                            albumImageTileRects.size >= 2 ||
                            hasLargeImageThumbnail ||
                            detectedMediaLabel == "Photo" ||
                            detectedMediaLabel == "Video"
                        if (!isPollBubble &&
                            ((FILE_SIZE_REGEX.matches(rawText) && !isLikelyVisualPhotoOrAlbum) ||
                                looksLikeDocumentOrFilename(nodeText) ||
                                isDocumentResourceId(resId))
                        ) {
                            isDocumentBubble = true
                            hasMediaCue = true
                            detectedMediaLabel = "Document"
                        }
                        if (isDocumentBubble && detectedDocExtension == null) {
                            detectedDocExtension = com.veltz_org.wadrivesync.data.media.MediaSyncHelper
                                .extractDocumentExtensionFromMetadataLine(nodeText)
                        }
                    }
                }
            }

            for (i in 0 until n.childCount) {
                traverse(
                    n = n.getChild(i),
                    inheritedOptionChecked = nextInheritedChecked,
                    inheritedPollRowGroupId = nextPollRowGroupIdForChildren,
                    inheritedPollCheckCenterX = nextPollCheckXForChildren,
                    inheritedInsideProfileAvatar = nextInsideProfileAvatar,
                    inheritedInsideSenderHeader = nextInsideSenderHeader
                )
            }
        }

        traverse(rowNode)
        if (isCallOrBannerRow || isComposeOrUiChromeRow) {
            return RowInspectionResult(DividerKind.NONE, null)
        }

        // Safely peel off an unobfuscated or obfuscated bottom reaction pill when other bubble content exists above it
        if (extractedReactions == null) {
            try {
                val reactionIndices = textNodes.indices.filter { idx ->
                    val info = textNodes[idx]
                    !info.isExplicitDate &&
                        !info.isBodyNode &&
                        !info.isSenderHeaderNode &&
                        info.rect.height() in 14..86 &&
                        info.rect.width() <= (screenWidth * 0.48f).toInt() &&
                        ReactionFormatter.isPureReactionString(info.text)
                }
                if (reactionIndices.isNotEmpty()) {
                    val lastReaction = textNodes[reactionIndices.last()]
                    val hasPriorContentAbove = textNodes.indices.any { idx ->
                        idx !in reactionIndices &&
                            !textNodes[idx].isExplicitDate &&
                            !textNodes[idx].isSenderHeaderNode &&
                            !TIMESTAMP_ONLY_REGEX.matches(textNodes[idx].text) &&
                            textNodes[idx].rect.top < lastReaction.rect.top
                    } || hasMediaCue
                    if (hasPriorContentAbove) {
                        val combined = reactionIndices.joinToString(" ") { textNodes[it].text }
                        val normalized = ReactionFormatter.normalize(combined)
                        if (normalized != null) {
                            extractedReactions = normalized
                            for (idx in reactionIndices.asReversed()) {
                                textNodes.removeAt(idx)
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                // Never fail bubble inspection if reaction pill parsing encounters unexpected nodes
            }
        }

        val hasMapImagePlacePattern = hasLargeImageThumbnail &&
            !hasPlayControl &&
            !hasSeekBar &&
            !isDocumentBubble &&
            !isPollBubble &&
            descNodes.any { d ->
                val l = d.desc.lowercase(Locale.ROOT)
                l.contains("google") ||
                    l.contains("map") ||
                    l.contains("nearby") ||
                    l.contains("מפה")
            }
        val hasLocationSignalInCollected = !isEventCardBubble &&
            !isContactCardBubble && (
            isLocationBubble ||
                detectedMediaLabel == "Location" ||
                hasMapImagePlacePattern ||
                descNodes.any { d ->
                    val l = d.desc.lowercase(Locale.ROOT)
                    HtmlGenerator.isMapUiChromeLabel(d.desc) ||
                        isLocationResourceId(d.resId, includeMapHint = true) ||
                        NotificationParser.isLocationSignalText(d.desc) ||
                        l.contains("© google") ||
                        l.startsWith("map data") ||
                        l.contains("location") || l.contains("מיקום") || l.contains("מפה")
                } ||
                textNodes.any { t ->
                    isLocationResourceId(t.resId, includeMapHint = true) ||
                        HtmlGenerator.extractGoogleMapsSearchUrls(t.text).isNotEmpty() ||
                        NotificationParser.isLocationSignalText(t.text) ||
                        HtmlGenerator.isGenericWhatsAppLocationCardText(t.text) ||
                        (hasLargeImageThumbnail && !hasPlayControl && !hasSeekBar && !isDocumentBubble &&
                            INLINE_COORD_PAIR_REGEX.containsMatchIn(t.text))
                }
            )
        if (hasLocationSignalInCollected) {
            isLocationBubble = true
            hasMediaCue = false
            detectedMediaLabel = "Location"
        }

        val rowHasExplicitVideoCallHint = hasVideoCallIndicator ||
            descNodes.any { !it.isProfileAvatar && CallParser.isExplicitVideoCallIndicator(it.desc) } ||
            textNodes.any { CallParser.isExplicitVideoCallIndicator(it.text) }
        val hasPreCallHintedTextOrDesc = textNodes.any { CallParser.parse(it.text, hasVideoHint = rowHasExplicitVideoCallHint) != null } ||
            descNodes.any { !it.isProfileAvatar && CallParser.parse(it.desc, hasVideoHint = rowHasExplicitVideoCallHint) != null }
        val isCallBubbleRow = isCallCardNode || hasPreCallHintedTextOrDesc
        val rowHasVideoCallHint = rowHasExplicitVideoCallHint || (
            isCallBubbleRow && descNodes.any { !it.isProfileAvatar && CallParser.containsVideoHintInCallContext(it.desc) }
        )
        if (isCallBubbleRow) {
            hasMediaCue = false
            if (detectedMediaLabel == "Video") {
                detectedMediaLabel = null
            }
        }

        if (!isCallBubbleRow && !isLocationBubble && !isContactCardBubble && !isEventCardBubble && !hasMediaCue && (hasSeekBar || (hasPlayControl && !hasLargeImageThumbnail))) {
            hasMediaCue = true
            detectedMediaLabel = detectedMediaLabel ?: "Voicemail"
        } else if (!isCallBubbleRow && !isLocationBubble && !isContactCardBubble && !isEventCardBubble && !hasMediaCue && (hasLargeImageThumbnail || isAlbumBubble || albumImageTileRects.size >= 2) && detectedMediaLabel != "Location" && !isDocumentBubble) {
            hasMediaCue = true
            detectedMediaLabel = if (hasPlayControl && !isAlbumBubble && albumImageTileRects.size < 2) "Video" else "Photo"
        }

        // Detect WhatsApp grouped photo albums (2x2 grid tiles + optional "+N" / "N+" / "+N more" overflow badge on the 4th tile).
        // Check both textNodes and non-avatar descNodes, and strip the "+N" overlay badge from message textNodes
        // so it never leaks as a fake standalone message card.
        var albumOverflowBadgeText: String? = null
        if (!isPollBubble && !isLocationBubble && !isCallBubbleRow && !isDocumentBubble && !isContactCardBubble && !isEventCardBubble) {
            val overflowIdx = textNodes.indexOfFirst { tn ->
                val cleanTxt = NotificationParser.cleanBiDi(tn.text).trim()
                val matchesBadge = ALBUM_OVERFLOW_BADGE_REGEX.matches(cleanTxt)
                if (!matchesBadge) return@indexOfFirst false
                val looksLikeAlbumVisual = isAlbumBubble ||
                    isAlbumResourceId(tn.resId) ||
                    albumImageTileRects.isNotEmpty() ||
                    hasLargeImageThumbnail
                val isStandaloneNonBodyBadge = !tn.isBodyNode &&
                    textNodes.count { !it.isExplicitDate && !TIMESTAMP_ONLY_REGEX.matches(it.text) } == 1
                looksLikeAlbumVisual || isStandaloneNonBodyBadge
            }
            if (overflowIdx >= 0) {
                albumOverflowBadgeText = NotificationParser.cleanBiDi(textNodes[overflowIdx].text).trim()
                textNodes.removeAt(overflowIdx)
                isAlbumBubble = true
                if (!hasMediaCue) {
                    hasMediaCue = true
                    detectedMediaLabel = detectedMediaLabel ?: "Photo"
                }
            } else {
                val descBadge = descNodes.firstOrNull { dn ->
                    if (dn.isProfileAvatar) return@firstOrNull false
                    val cleanDesc = NotificationParser.cleanBiDi(dn.desc).trim()
                    ALBUM_OVERFLOW_BADGE_REGEX.matches(cleanDesc) &&
                        (isAlbumBubble || isAlbumResourceId(dn.resId) || albumImageTileRects.isNotEmpty() || hasLargeImageThumbnail)
                }
                if (descBadge != null) {
                    albumOverflowBadgeText = NotificationParser.cleanBiDi(descBadge.desc).trim()
                    isAlbumBubble = true
                    if (!hasMediaCue) {
                        hasMediaCue = true
                        detectedMediaLabel = detectedMediaLabel ?: "Photo"
                    }
                }
            }
        }
        val albumTextHintCount = maxOf(
            textNodes.maxOfOrNull { com.veltz_org.wadrivesync.data.media.MediaSyncHelper.extractExpectedAlbumCountFromText(it.text) } ?: 1,
            descNodes.filterNot { it.isProfileAvatar }.maxOfOrNull {
                com.veltz_org.wadrivesync.data.media.MediaSyncHelper.extractExpectedAlbumCountFromText(it.desc)
            } ?: 1
        )
        val detectedAlbumPhotoCount = if (!isPollBubble && !isLocationBubble && !isCallBubbleRow && !isDocumentBubble &&
            !isContactCardBubble && !isEventCardBubble &&
            (isAlbumBubble || albumImageTileRects.size >= 2 || albumTextHintCount >= 2)
        ) {
            computeDetectedAlbumPhotoCount(
                distinctImageTileCount = albumImageTileRects.size,
                overflowBadgeText = albumOverflowBadgeText,
                textHintCount = albumTextHintCount
            )
        } else {
            1
        }

        if (textNodes.isEmpty() && !hasMediaCue && !isLocationBubble && !isCallBubbleRow && !isContactCardBubble && !isEventCardBubble && !isViewOnceBubble) {
            return RowInspectionResult(DividerKind.NONE, null)
        }
        val pickerLabelHits = textNodes.count { it.text.trim().lowercase(Locale.ROOT) in ATTACHMENT_PICKER_MENU_LABELS }
        if (pickerLabelHits >= 3) {
            return RowInspectionResult(DividerKind.NONE, null)
        }

        var embeddedDividerKind = DividerKind.NONE
        val sortedTextsAll = textNodes.sortedWith(compareBy<TextNodeInfo> { it.rect.top }.thenBy { it.rect.left })
        val embeddedDividerIndices = HashSet<Int>()
        if (sortedTextsAll.size >= 2) {
            val firstTop = sortedTextsAll.first().rect.top
            for (idx in sortedTextsAll.indices) {
                val tn = sortedTextsAll[idx]
                if (tn.isBodyNode || tn.isSenderHeaderNode || tn.isExplicitDate) continue
                val kind = classifyDateDividerKind(tn.text, tn.resId)
                if (kind == DividerKind.NONE) continue
                val isAtRowTop = tn.rect.top <= firstTop + 28
                val tnLeft = (tn.rect.left - rootRect.left).coerceAtLeast(0)
                val tnRight = (rootRect.right - tn.rect.right).coerceAtLeast(0)
                val isHorizontallyCentered = tn.rect.width() < screenWidth * 0.72f &&
                    kotlin.math.abs(tnLeft - tnRight) <= screenWidth * 0.18f
                if (isDateDividerResourceId(tn.resId) || (isAtRowTop && (isHorizontallyCentered || idx == 0))) {
                    embeddedDividerKind = kind
                    embeddedDividerIndices.add(idx)
                }
            }
        }
        val sortedTexts = if (embeddedDividerIndices.isEmpty()) {
            sortedTextsAll
        } else {
            sortedTextsAll.filterIndexed { idx, _ -> idx !in embeddedDividerIndices }
        }

        // Compute tight bounding box of the bubble content (never using full-width row wrapper)
        val bubbleUnionRect = Rect()
        val unionCandidates = (sortedTexts.map { it.rect } + mediaRects + descNodes.filter {
            !it.desc.lowercase().contains("profile photo") && !it.desc.lowercase().contains("תמונת פרופיל")
        }.map { it.rect }).filter { it.width() < screenWidth * 0.92f }

        if (unionCandidates.isNotEmpty()) {
            bubbleUnionRect.set(unionCandidates.first())
            for (r in unionCandidates) bubbleUnionRect.union(r)
        } else {
            rowNode.getBoundsInScreen(bubbleUnionRect)
        }

        val leftSpace = (bubbleUnionRect.left - rootRect.left).coerceAtLeast(0)
        val rightSpace = (rootRect.right - bubbleUnionRect.right).coerceAtLeast(0)
        val isCenteredDivider = sortedTexts.size == 1 &&
            bubbleUnionRect.width() < screenWidth * 0.72f &&
            kotlin.math.abs(leftSpace - rightSpace) <= screenWidth * 0.14f

        if (sortedTexts.size == 1) {
            val single = sortedTexts[0].text
            val lower = single.lowercase()
            val singleDividerKind = classifyDateDividerKind(single, sortedTexts[0].resId)
            if (lower in DATE_DIVIDER_KEYWORDS ||
                UNREAD_DIVIDER_REGEX.matches(single) ||
                FULL_DATE_DIVIDER_REGEX.matches(single) ||
                isDateDividerResourceId(sortedTexts[0].resId) ||
                (isCenteredDivider && singleDividerKind != DividerKind.NONE) ||
                lower.contains("end-to-end encrypted") ||
                lower.contains("מוצפנות מקצה לקצה")
            ) {
                val kind = when {
                    singleDividerKind != DividerKind.NONE -> singleDividerKind
                    isCenteredDivider -> DividerKind.NONE
                    else -> DividerKind.NONE
                }
                return RowInspectionResult(kind, null)
            }
        }

        // Prefer explicit :id/date node inside the bubble container, falling back to embedded :id/date clock, trailing HH:mm text, or desc clock
        val descFallbackClock = descNodes.asReversed().firstNotNullOfOrNull { dn ->
            if (!dn.isProfileAvatar) {
                CLOCK_IN_DESC_REGEX.find(dn.desc)?.groupValues?.get(1)?.takeIf { TIMESTAMP_ONLY_REGEX.matches(it) }
            } else {
                null
            }
        } ?: rowNode.contentDescription?.toString()?.let { rawRowDesc ->
            val cleanedRowDesc = NotificationParser.cleanBiDi(rawRowDesc)
            CLOCK_IN_DESC_REGEX.find(cleanedRowDesc)?.groupValues?.get(1)?.takeIf { TIMESTAMP_ONLY_REGEX.matches(it) }
        }
        val embeddedDateNodeClock = sortedTexts.lastOrNull { it.isExplicitDate }?.let { dt ->
            CLOCK_IN_DESC_REGEX.find(dt.text)?.groupValues?.get(1)?.takeIf { TIMESTAMP_ONLY_REGEX.matches(it) }
        }
        val timeLabel = sortedTexts
            .lastOrNull { it.isExplicitDate && TIMESTAMP_ONLY_REGEX.matches(it.text) }
            ?.text
            ?: embeddedDateNodeClock
            ?: sortedTexts.lastOrNull { TIMESTAMP_ONLY_REGEX.matches(it.text) }?.text
            ?: descFallbackClock
            ?: run {
                if (isPollBubble || detectedMediaLabel == "Location" || hasDeliveryStatus) {
                    val sample = sortedTexts.firstOrNull()?.text.orEmpty().take(24)
                    dropLogOut?.add("DROP(noClock ${detectedMediaLabel ?: if (isPollBubble) "Poll" else "Msg"}): $sample")
                }
                return RowInspectionResult(DividerKind.NONE, null)
            }

        val mediaDurationLabel = if (hasMediaCue && !isDocumentBubble) {
            sortedTexts.firstOrNull { !it.isExplicitDate && AUDIO_DURATION_REGEX.matches(it.text.trim()) }?.text?.trim()
        } else {
            null
        }
        val rawContentTexts = sortedTexts.filter { info ->
            val t = info.text
            val lower = t.lowercase()
            !info.isExplicitDate &&
                !isDateDividerResourceId(info.resId) &&
                !TIMESTAMP_ONLY_REGEX.matches(t) &&
                lower !in DATE_DIVIDER_KEYWORDS &&
                lower !in NON_BODY_METADATA_TAGS &&
                lower !in GENERIC_HOME_HEADERS &&
                !HtmlGenerator.isLeakedUiOrSystemText(t) &&
                !UNREAD_DIVIDER_REGEX.matches(t) &&
                !(hasMediaCue && AUDIO_DURATION_REGEX.matches(t)) &&
                !(!isDocumentBubble && hasMediaCue && FILE_SIZE_REGEX.matches(t)) &&
                !((hasMediaCue || isAlbumBubble || hasLargeImageThumbnail) && !info.isBodyNode && !info.isSenderHeaderNode && isMediaQualityOrDownloadOverlay(t, info.resId)) &&
                !(isContactCardBubble && NotificationParser.isContactActionChromeLine(t)) &&
                !(isEventCardBubble && com.veltz_org.wadrivesync.data.model.EventParser.isEventChromeLine(t))
        }
        // Drop standalone single-letter non-body avatar initial badges (e.g. "נ" or "ב") whenever
        // they sit outside :id/message_text alongside real content or as an orphaned non-body initial.
        val hasAnyMultiCharOrBodyContent = rawContentTexts.any { info ->
            info.isBodyNode || info.text.trim().length > 1
        }
        val contentTexts = rawContentTexts.filterNot { info ->
            val trimmed = info.text.trim()
            !info.isBodyNode &&
                !info.isSenderHeaderNode &&
                trimmed.length == 1 &&
                trimmed[0].isLetter() &&
                (hasAnyMultiCharOrBodyContent || !hasDeliveryStatus)
        }

        @Suppress("UNUSED_VARIABLE")
        val unusedRtlFallback = isUiRtlFallback

        val explicitSenderNode = contentTexts.firstOrNull {
            it.isSenderHeaderNode && !NotificationParser.isStandalonePhoneNumberGhost(it.text)
        } ?: run {
            val phoneExplicit = contentTexts.firstOrNull { it.isSenderHeaderNode }
            if (phoneExplicit != null && NotificationParser.isStandalonePhoneNumberGhost(phoneExplicit.text)) {
                contentTexts.firstOrNull {
                    it !== phoneExplicit &&
                        !it.isBodyNode &&
                        !NotificationParser.isStandalonePhoneNumberGhost(it.text) &&
                        kotlin.math.abs(it.rect.top - phoneExplicit.rect.top) <= 85 &&
                        it.text.length <= 60 &&
                        !it.text.startsWith("http", ignoreCase = true)
                } ?: phoneExplicit
            } else {
                phoneExplicit
            }
        }
        val rawTopNode = contentTexts.firstOrNull()
        val topCandidateNode = if (rawTopNode != null && NotificationParser.isStandalonePhoneNumberGhost(rawTopNode.text)) {
            contentTexts.firstOrNull {
                !it.isBodyNode &&
                    kotlin.math.abs(it.rect.top - rawTopNode.rect.top) <= 85 &&
                    !NotificationParser.isStandalonePhoneNumberGhost(it.text) &&
                    it.text.length <= 60 &&
                    !it.text.startsWith("http", ignoreCase = true)
            } ?: rawTopNode
        } else {
            rawTopNode
        }
        val topCandidate = topCandidateNode?.text
        val isSelfHeaderLabel = { label: String ->
            label.equals("You", ignoreCase = true) ||
                label.equals("Me", ignoreCase = true) ||
                label == "אני" ||
                label == "את/ה" ||
                label == "אתה" ||
                label == "את"
        }

        val isRichLinkPreviewBubble = rowExtractedUrls.isNotEmpty() ||
            contentTexts.any { tn ->
                val lr = tn.resId.lowercase(Locale.ROOT)
                lr.contains("web_page") ||
                    lr.contains("link_preview") ||
                    lr.contains("url_preview") ||
                    lr.contains("link_card") ||
                    tn.text.contains("http://", ignoreCase = true) ||
                    tn.text.contains("https://", ignoreCase = true)
            }
        val hasExplicitIncomingSender = explicitSenderNode != null && !isSelfHeaderLabel(explicitSenderNode.text)
        val hasHeuristicIncomingSender = isDirectOneToOneHint != true &&
            !isPollBubble &&
            !isLocationBubble &&
            !isContactCardBubble &&
            !isEventCardBubble &&
            !isDocumentBubble &&
            !isRichLinkPreviewBubble &&
            detectedMediaLabel != "Location" &&
            !hasExplicitIncomingSender &&
            !hasDeliveryStatus &&
            !hasOutgoingRowResourceId &&
            contentTexts.size >= 2 &&
            topCandidateNode != null &&
            !topCandidateNode.isBodyNode &&
            !isNonSenderHeuristicCandidate(topCandidateNode.text, topCandidateNode.resId) &&
            CallParser.parse(topCandidateNode.text) == null &&
            !PollParser.isUiHintLine(topCandidateNode.text) &&
            !isSelfHeaderLabel(topCandidateNode.text) &&
            !topCandidateNode.text.contains('\n') &&
            topCandidateNode.text.length <= 60 &&
            !topCandidateNode.text.startsWith("http", ignoreCase = true) &&
            !looksLikeDocumentOrFilename(topCandidateNode.text) &&
            !NotificationParser.isLocationSignalText(topCandidateNode.text) &&
            !HtmlGenerator.isMapUiChromeLabel(topCandidateNode.text) &&
            !HtmlGenerator.isNonAddressLocationUiNoise(topCandidateNode.text) &&
            !NotificationParser.isPartialMediaPreview(topCandidateNode.text)

        val hasIncomingSenderHeader = hasExplicitIncomingSender ||
            hasHeuristicIncomingSender ||
            (!hasDeliveryStatus && !outerSenderFromQuoteWrapper.isNullOrBlank()) ||
            (!hasDeliveryStatus && !profileAvatarSenderHint.isNullOrBlank())
        val explicitYouSender = !hasIncomingSenderHeader && !hasProfileAvatarNode && topCandidate != null && isSelfHeaderLabel(topCandidate)
        val prelimOutgoing = shouldMarkBubbleAsSelf(
            leftSpace = leftSpace,
            rightSpace = rightSpace,
            screenWidth = screenWidth,
            hasDeliveryStatus = hasDeliveryStatus,
            explicitYouSender = explicitYouSender,
            hasIncomingSenderHeader = hasIncomingSenderHeader,
            isPollBubble = isPollBubble,
            isCallBubble = isCallBubbleRow,
            isLocationBubble = isLocationBubble,
            isContactBubble = isContactCardBubble,
            isEventBubble = isEventCardBubble,
            hasProfileAvatar = hasProfileAvatarNode,
            hasOutgoingResourceId = hasOutgoingRowResourceId,
            allowDirectLinkPreviewEdgeFallback = isRichLinkPreviewBubble && isDirectOneToOneHint == true,
            isUiRtl = isUiRtlFallback
        )

        fun isSecondaryPhoneHeaderNode(node: TextNodeInfo, headerRefTop: Int?): Boolean {
            if (isContactCardBubble) return false
            if (!NotificationParser.isStandalonePhoneNumberGhost(node.text)) return false
            if (!node.isBodyNode) return true
            return headerRefTop != null && kotlin.math.abs(node.rect.top - headerRefTop) <= 85
        }

        fun isMemberRoleHeaderTagNode(
            node: TextNodeInfo,
            headerRefTop: Int?,
            senderRefNode: TextNodeInfo?
        ): Boolean {
            if (node.isBodyNode || node.isSenderHeaderNode || isPollBubble || isContactCardBubble || isEventCardBubble) {
                return false
            }
            if (senderRefNode != null && node === senderRefNode) return false
            val t = NotificationParser.cleanBiDi(node.text).trim()
            if (t.isBlank()) return false
            if (NotificationParser.isReplyTeaserNoise(t)) return true
            if (t.length <= 42 && !t.contains('\n') && !t.startsWith("http", ignoreCase = true) && headerRefTop != null) {
                val lower = t.lowercase(Locale.ROOT)
                val isRoleKeyword = lower == "admin" || lower == "group admin" || lower == "מנהל" || lower == "מנהל קבוצה"
                val sameTopBandAsSender = senderRefNode != null &&
                    kotlin.math.abs(node.rect.top - headerRefTop) <= 28 &&
                    node.rect.bottom <= senderRefNode.rect.bottom + 24 &&
                    node.rect.top >= senderRefNode.rect.top - 22
                if (isRoleKeyword || sameTopBandAsSender) return true
            }
            return false
        }

        val senderName: String
        val bodyText: String
        val bodyContentNodes: List<TextNodeInfo>
        if (prelimOutgoing) {
            senderName = "You"
            bodyContentNodes = if (explicitYouSender && contentTexts.size > 1) {
                contentTexts.drop(1)
            } else {
                contentTexts
            }.filterNot {
                isSecondaryPhoneHeaderNode(it, rawTopNode?.rect?.top) ||
                    isMemberRoleHeaderTagNode(it, rawTopNode?.rect?.top, null)
            }
            bodyText = bodyContentNodes.joinToString("\n") { it.text }
        } else {
            when {
                hasExplicitIncomingSender -> {
                    val senderNode = explicitSenderNode!!
                    val rawHeader = senderNode.text
                    if (!NotificationParser.isStandalonePhoneNumberGhost(rawHeader)) {
                        contentTexts.filter {
                            it !== senderNode &&
                                isSecondaryPhoneHeaderNode(it, senderNode.rect.top)
                        }.forEach { phoneNode ->
                            NotificationParser.registerObservedSenderAlias(phoneNode.text, rawHeader, groupName = matchedGroup)
                        }
                    }
                    senderName = rawHeader
                    bodyContentNodes = contentTexts.filterNot {
                        it === senderNode ||
                            isSecondaryPhoneHeaderNode(it, senderNode.rect.top) ||
                            isMemberRoleHeaderTagNode(it, senderNode.rect.top, senderNode)
                    }
                    bodyText = bodyContentNodes.joinToString("\n") { it.text }
                }
                hasHeuristicIncomingSender -> {
                    val candidateNode = topCandidateNode!!
                    val rawHeader = candidateNode.text
                    if (!NotificationParser.isStandalonePhoneNumberGhost(rawHeader)) {
                        contentTexts.filter {
                            it !== candidateNode &&
                                isSecondaryPhoneHeaderNode(it, candidateNode.rect.top)
                        }.forEach { phoneNode ->
                            NotificationParser.registerObservedSenderAlias(phoneNode.text, rawHeader, groupName = matchedGroup)
                        }
                    }
                    senderName = rawHeader
                    bodyContentNodes = contentTexts.filterNot {
                        it === candidateNode ||
                            isSecondaryPhoneHeaderNode(it, candidateNode.rect.top) ||
                            isMemberRoleHeaderTagNode(it, candidateNode.rect.top, candidateNode)
                    }
                    bodyText = bodyContentNodes.joinToString("\n") { it.text }
                }
                else -> {
                    senderName = outerSenderFromQuoteWrapper?.takeIf { it.isNotBlank() }
                        ?: profileAvatarSenderHint?.takeIf { it.isNotBlank() }
                        ?: ""
                    bodyContentNodes = contentTexts.filterNot {
                        isSecondaryPhoneHeaderNode(it, rawTopNode?.rect?.top)
                    }
                    bodyText = bodyContentNodes.joinToString("\n") { it.text }
                }
            }
        }

        val structuredPollBody = if (isPollBubble) {
            val pollNodes = bodyContentNodes.map {
                PollTextNode(
                    text = it.text,
                    rect = it.rect,
                    resId = it.resId,
                    isCheckedOrSelected = it.isCheckedOrSelected,
                    rowGroupId = it.rowGroupId,
                    checkControlCenterX = it.checkControlCenterX
                )
            }
            val mergedPollNodes = if (pollDescFallbackNodes.isNotEmpty()) {
                val filteredFallbacks = pollDescFallbackNodes.filter { fb ->
                    val fbLow = fb.rect.top - 18
                    val fbHigh = fb.rect.bottom + 18
                    pollNodes.none { pn ->
                        val isVoteTokenOnly = PollParser.parseVoteCountToken(pn.text) != null
                        !isVoteTokenOnly &&
                            !PollParser.isUiHintLine(pn.text) && (
                            (fb.rowGroupId >= 0 && pn.rowGroupId == fb.rowGroupId) ||
                                pn.rect.centerY() in fbLow..fbHigh ||
                                kotlin.math.abs(pn.rect.centerY() - fb.rect.centerY()) <= 65 ||
                                pn.text.equals(fb.text, ignoreCase = true)
                            )
                    }
                }.distinctBy { fb ->
                    "${fb.rowGroupId}|${NotificationParser.cleanBiDi(fb.text).lowercase(Locale.ROOT)}"
                }
                pollNodes + filteredFallbacks
            } else {
                pollNodes
            }
            buildStructuredPollBody(
                questionCandidates = mergedPollNodes,
                contentNodes = mergedPollNodes,
                checkedOptionRects = checkedPollOptionRects,
                isRtlLayout = isUiRtlFallback
            )
        } else {
            null
        }

        val distinctLocHints = collectPostTraverseLocationHints(
            candidates = buildList {
                for (sig in rowExtraLocationSignals) {
                    add(
                        RawLocationCandidate(
                            raw = sig,
                            resId = "",
                            includeDescriptionFallback = true
                        )
                    )
                }
                for (tn in bodyContentNodes) {
                    add(
                        RawLocationCandidate(
                            raw = tn.text,
                            resId = tn.resId,
                            includeDescriptionFallback = false
                        )
                    )
                }
                for (dn in descNodes) {
                    if (!dn.isProfileAvatar && (!isPollBubble || dn.isImageView)) {
                        add(
                            RawLocationCandidate(
                                raw = dn.desc,
                                resId = dn.resId,
                                includeDescriptionFallback = true
                            )
                        )
                    }
                }
            },
            isLocationBubble = isLocationBubble || detectedMediaLabel == "Location"
        )
        val preserveContactPhones = isContactCardBubble || NotificationParser.isContactCardText(bodyText)
        val preCleanBody = if (preserveContactPhones) {
            trimTrailingScrapedArtifacts(bodyText)
        } else {
            NotificationParser.stripLeadingRawPhoneNumberLine(trimTrailingScrapedArtifacts(bodyText))
        }
        val rawTrimmedBody = HtmlGenerator.stripLeakedPictureInPictureLines(
            NotificationParser.stripLeadingAvatarInitialLine(
                body = preCleanBody,
                senderName = senderName,
                hasMediaAttachments = hasMediaCue || isDocumentBubble
            )
        )
        val trimmedBody = if (!preserveContactPhones && NotificationParser.isStandalonePhoneNumberGhost(rawTrimmedBody)) {
            ""
        } else {
            rawTrimmedBody
        }
        val detectedCallInfo = if (!isPollBubble && !isLocationBubble && !isContactCardBubble && detectedMediaLabel != "Location") {
            CallParser.parse(trimmedBody, hasVideoHint = rowHasVideoCallHint)
                ?: descNodes.firstNotNullOfOrNull { dn ->
                    if (!dn.isProfileAvatar) {
                        val baseDescCall = CallParser.parse(dn.desc, hasVideoHint = rowHasVideoCallHint)
                        if (baseDescCall != null && trimmedBody.isNotBlank()) {
                            CallParser.parse("${baseDescCall.type.label}\n$trimmedBody", hasVideoHint = rowHasVideoCallHint)
                                ?: baseDescCall
                        } else {
                            baseDescCall
                        }
                    } else {
                        null
                    }
                }
                ?: if (isCallCardNode && trimmedBody.isNotBlank()) {
                    CallParser.parse(
                        rawText = trimmedBody,
                        hasVideoHint = rowHasVideoCallHint,
                        isMissedHint = trimmedBody.contains("missed", ignoreCase = true) ||
                            trimmedBody.contains("לא נענתה")
                    )
                } else {
                    null
                }
        } else {
            null
        }
        val combinedViewOnceSource = if (isViewOnceBubble) {
            listOfNotNull(
                detectedMediaLabel,
                trimmedBody.takeIf { it.isNotBlank() },
                descNodes.filter { !it.isProfileAvatar }.joinToString(" ") { it.desc }.takeIf { it.isNotBlank() }
            ).joinToString(" ")
        } else {
            ""
        }
        val finalBody = when {
            structuredPollBody != null -> structuredPollBody
            detectedCallInfo != null -> detectedCallInfo.formatCanonicalText()
            isEventCardBubble || com.veltz_org.wadrivesync.data.model.EventParser.isEventText(trimmedBody) ->
                com.veltz_org.wadrivesync.data.model.EventParser.parse(trimmedBody, forceAsEvent = true)?.formatCanonicalText()
                    ?: "Event · ${trimmedBody.ifBlank { "Event" }}"
            isContactCardBubble || NotificationParser.isContactCardText(trimmedBody) -> {
                val baseContact = NotificationParser.formatContactCardText(trimmedBody, forceAsContact = true) ?: "Contact"
                val mergedWithUrls = NotificationParser.mergeContactPhonesIfMissing(
                    baseContact,
                    NotificationParser.extractPhonesFromUrls(rowExtractedUrls.toList())
                )
                com.veltz_org.wadrivesync.util.ContactsLookupHelper.enrichContactCardText(this, mergedWithUrls)
            }
            isViewOnceBubble ->
                NotificationParser.normalizeViewOnceLabel(combinedViewOnceSource, assumeViewOnceBubble = true) ?: "View once media"
            trimmedBody.isNotBlank() && !HtmlGenerator.isLeakedUiOrSystemText(trimmedBody) -> {
                if (NotificationParser.isPartialMediaPreview(trimmedBody) && !hasMediaCue && !isLocationBubble) {
                    return RowInspectionResult(DividerKind.NONE, null)
                }
                when {
                    !isLocationBubble && NotificationParser.isPartialMediaPreview(trimmedBody) && hasMediaCue ->
                        detectedMediaLabel ?: "Photo"
                    isLocationBubble || detectedMediaLabel == "Location" -> {
                        val isLiveLoc = HtmlGenerator.isLiveLocationText(trimmedBody) ||
                            descNodes.any { !it.isProfileAvatar && HtmlGenerator.isLiveLocationText(it.desc) }
                        val liveStatusLine = HtmlGenerator.extractLiveLocationStatus(trimmedBody)
                            ?: descNodes.firstNotNullOfOrNull {
                                if (!it.isProfileAvatar) HtmlGenerator.extractLiveLocationStatus(it.desc) else null
                            }
                        val cleanLocationLines = trimmedBody.lines()
                            .map { it.trim() }
                            .filter { line ->
                                line.isNotBlank() &&
                                    !HtmlGenerator.isNonAddressLocationUiNoise(line) &&
                                    !HtmlGenerator.isForwardActionUiLabel(line) &&
                                    !HtmlGenerator.isMapUiChromeLabel(line)
                            }
                        val cleanTrimmedLoc = cleanLocationLines.joinToString("\n").trim()
                        val extraHints = distinctLocHints.filter { h -> !cleanTrimmedLoc.contains(h, ignoreCase = true) }
                        val mergedLocText = when {
                            cleanTrimmedLoc.isBlank() || HtmlGenerator.isNonAddressLocationUiNoise(cleanTrimmedLoc) -> {
                                when {
                                    distinctLocHints.isNotEmpty() -> distinctLocHints.joinToString("\n")
                                    isLiveLoc -> liveStatusLine ?: "Live Location"
                                    else -> "Location"
                                }
                            }
                            extraHints.isNotEmpty() ->
                                "$cleanTrimmedLoc\n${extraHints.joinToString("\n")}"
                            else -> cleanTrimmedLoc
                        }
                        val withLivePrefix = if (isLiveLoc && !HtmlGenerator.isLiveLocationText(mergedLocText)) {
                            val statusHeader = liveStatusLine ?: "Live Location"
                            "$statusHeader\n$mergedLocText"
                        } else {
                            mergedLocText
                        }
                        if (!withLivePrefix.startsWith("📍") &&
                            !withLivePrefix.startsWith("Location:", ignoreCase = true) &&
                            !withLivePrefix.startsWith("Live Location", ignoreCase = true) &&
                            HtmlGenerator.extractGoogleMapsSearchUrls(withLivePrefix).isEmpty()
                        ) {
                            "Location: $withLivePrefix"
                        } else {
                            withLivePrefix
                        }
                    }
                    (isDocumentBubble || detectedMediaLabel == "Document") -> {
                        val bodyNoPhone = NotificationParser.stripPhoneLeaksFromMediaText(trimmedBody)
                        val docLines = bodyNoPhone.lines()
                            .map { it.trim() }
                            .filter { it.isNotBlank() }
                        val existingHint = com.veltz_org.wadrivesync.data.media.MediaSyncHelper.extractDocumentFilenameHint(bodyNoPhone)
                        val docTextWithExt = if (existingHint != null) {
                            bodyNoPhone
                        } else {
                            val ext = detectedDocExtension
                                ?: docLines.firstNotNullOfOrNull {
                                    com.veltz_org.wadrivesync.data.media.MediaSyncHelper.extractDocumentExtensionFromMetadataLine(it)
                                }
                            val isMetaOrBadge: (String) -> Boolean = { line ->
                                com.veltz_org.wadrivesync.data.media.MediaSyncHelper.isDocumentMetadataLine(line) ||
                                    FILE_SIZE_REGEX.matches(line) ||
                                    com.veltz_org.wadrivesync.data.media.MediaSyncHelper.extractDocumentExtensionFromMetadataLine(line) == line.lowercase(Locale.ROOT)
                            }
                            val titleLine = docLines.firstOrNull { !isMetaOrBadge(it) }
                            val resolvedTitle = if (!ext.isNullOrBlank() && !titleLine.isNullOrBlank()) {
                                if (titleLine.endsWith(".$ext", ignoreCase = true)) titleLine else "$titleLine.$ext"
                            } else {
                                titleLine ?: bodyNoPhone
                            }
                            val metaLines = docLines.filter { line ->
                                line != titleLine &&
                                    (com.veltz_org.wadrivesync.data.media.MediaSyncHelper.isDocumentMetadataLine(line) ||
                                        FILE_SIZE_REGEX.matches(line))
                            }
                            if (titleLine != null && metaLines.isNotEmpty()) {
                                (listOf(resolvedTitle) + metaLines).joinToString("\n")
                            } else {
                                resolvedTitle
                            }
                        }
                        docTextWithExt.removePrefix("📄").trim()
                    }
                    !isLocationBubble &&
                        hasMediaCue &&
                        detectedMediaLabel == "Photo" &&
                        com.veltz_org.wadrivesync.data.media.MediaSyncHelper.inferHintCategory(trimmedBody) == null -> {
                        val captionNoPhone = NotificationParser.stripPhoneLeaksFromMediaText(trimmedBody)
                        if (captionNoPhone.isBlank()) "Photo" else captionNoPhone
                    }
                    !isLocationBubble && hasMediaCue -> {
                        NotificationParser.stripPhoneLeaksFromMediaText(trimmedBody).ifBlank {
                            detectedMediaLabel ?: "Photo"
                        }
                    }
                    else -> trimmedBody
                }
            }
            isLocationBubble || detectedMediaLabel == "Location" -> {
                val isLiveLoc = descNodes.any { !it.isProfileAvatar && HtmlGenerator.isLiveLocationText(it.desc) }
                val liveStatusLine = descNodes.firstNotNullOfOrNull {
                    if (!it.isProfileAvatar) HtmlGenerator.extractLiveLocationStatus(it.desc) else null
                }
                if (distinctLocHints.isNotEmpty()) {
                    val joinedLoc = distinctLocHints.joinToString("\n")
                    val withLive = if (isLiveLoc && !HtmlGenerator.isLiveLocationText(joinedLoc)) {
                        "${liveStatusLine ?: "Live Location"}\n$joinedLoc"
                    } else {
                        joinedLoc
                    }
                    if (!withLive.startsWith("📍") &&
                        !withLive.startsWith("Location:", ignoreCase = true) &&
                        !withLive.startsWith("Live Location", ignoreCase = true) &&
                        HtmlGenerator.extractGoogleMapsSearchUrls(withLive).isEmpty()
                    ) {
                        "Location: $withLive"
                    } else {
                        withLive
                    }
                } else if (isLiveLoc) {
                    liveStatusLine ?: "Live Location"
                } else {
                    "Location"
                }
            }
            hasMediaCue -> {
                val baseLabel = if (detectedAlbumPhotoCount >= 2 && (detectedMediaLabel == null || detectedMediaLabel == "Photo")) {
                    "$detectedAlbumPhotoCount photos"
                } else {
                    detectedMediaLabel ?: "Photo"
                }
                if (!mediaDurationLabel.isNullOrBlank() &&
                    (baseLabel == "Voicemail" || baseLabel == "Video")
                ) {
                    "$baseLabel ($mediaDurationLabel)"
                } else {
                    baseLabel
                }
            }
            else -> return RowInspectionResult(DividerKind.NONE, null)
        }
        val phoneCleanedBody = if ((hasMediaCue || isDocumentBubble || isLocationBubble || detectedMediaLabel == "Location") && !isPollBubble) {
            NotificationParser.stripPhoneLeaksFromMediaText(finalBody).ifBlank { finalBody }
        } else {
            finalBody
        }
        val normalizedBody = if (isLocationBubble || detectedMediaLabel == "Location") {
            NotificationParser.stripStrayCameraPrefixFromLocation(phoneCleanedBody)
        } else {
            phoneCleanedBody
        }
        val rawResolvedBody = if (isPollBubble && !NotificationParser.isPollText(normalizedBody)) {
            "Poll: $normalizedBody"
        } else {
            normalizedBody
        }
        val resolvedBody = if (!isPollBubble && !isLocationBubble && !isContactCardBubble && !isEventCardBubble && detectedCallInfo == null && !NotificationParser.isDeletedMessagePlaceholder(rawResolvedBody)) {
            NotificationParser.enrichBodyWithSpannedUrls(
                rawBody = NotificationParser.stripLeadingReplyTeaserLine(rawResolvedBody),
                embeddedUrls = rowExtractedUrls.toList()
            )
        } else {
            rawResolvedBody
        }
        val trimmedSender = if (prelimOutgoing) {
            "You"
        } else {
            NotificationParser.cleanSenderName(trimTrailingScrapedArtifacts(senderName), matchedGroup)
        }
        val isDeletedPlaceholder = NotificationParser.isDeletedMessagePlaceholder(resolvedBody)
        val isOutgoingUnansweredCall = detectedCallInfo != null &&
            !detectedCallInfo.type.isMissed &&
            !hasIncomingSenderHeader &&
            (detectedCallInfo.detail.equals("No answer", ignoreCase = true) ||
                detectedCallInfo.detail.equals("Cancelled", ignoreCase = true))
        val effectiveOutgoing = prelimOutgoing ||
            isOutgoingUnansweredCall ||
            (isDeletedPlaceholder && !hasIncomingSenderHeader && NotificationParser.isSelfDeletedMessagePlaceholder(resolvedBody))
        val effectiveSender = if (effectiveOutgoing) "You" else trimmedSender
        if (!isDeletedPlaceholder &&
            (HtmlGenerator.isLeakedUiOrSystemText(resolvedBody) ||
                HtmlGenerator.isLeakedUiOrSystemText(effectiveSender) ||
                NotificationParser.isReplyTeaserNoise(resolvedBody) ||
                NotificationParser.isReplyTeaserNoise(effectiveSender) ||
                (!hasMediaCue && !isLocationBubble && NotificationParser.isStandalonePhoneNumberGhost(resolvedBody)))
        ) {
            return RowInspectionResult(DividerKind.NONE, null)
        }
        val rowMentions = if (isDeletedPlaceholder) {
            emptyList()
        } else {
            NotificationParser.extractMentions(resolvedBody, rowExtractedUrls.toList())
        }

        val finalMediaCue = !isDeletedPlaceholder && !isLocationBubble && (
            hasMediaCue ||
                resolvedBody.startsWith("📷") ||
                resolvedBody.startsWith("🎥") ||
                resolvedBody.startsWith("🎤") ||
                resolvedBody.startsWith("📄")
            )
        if (!NotificationParser.hasMeaningfulContent(
                messageText = resolvedBody,
                hasMediaPayload = finalMediaCue,
                isDeleted = isDeletedPlaceholder
            )
        ) {
            return RowInspectionResult(DividerKind.NONE, null)
        }

        val rowRect = Rect()
        rowNode.getBoundsInScreen(rowRect)

        val cleanedReplySender = extractedReplySender
            ?.let { raw -> NotificationParser.cleanSenderName(trimTrailingScrapedArtifacts(raw), matchedGroup) }
            ?.takeIf { it.isNotBlank() }
        val cleanedReplyText = extractedReplyText
            ?.let { raw -> NotificationParser.stripPhoneLeaksFromQuoteText(trimTrailingScrapedArtifacts(raw)) }
            ?.takeIf { it.isNotBlank() }

        return RowInspectionResult(
            dividerKind = embeddedDividerKind,
            parsedRow = RawRowAnalysis(
                matchedGroup = matchedGroup,
                senderName = effectiveSender,
                messageText = resolvedBody,
                timeLabel = timeLabel,
                isOutgoing = effectiveOutgoing,
                hasDeliveryStatus = hasDeliveryStatus,
                hasIncomingSenderHeader = hasIncomingSenderHeader,
                hasExplicitIncomingSender = hasExplicitIncomingSender,
                hasProfileAvatar = hasProfileAvatarNode,
                hasMediaCue = finalMediaCue,
                leftSpace = leftSpace,
                rightSpace = rightSpace,
                rowTop = rowRect.top,
                replyToSender = cleanedReplySender,
                replyToText = cleanedReplyText,
                reactions = extractedReactions,
                isEdited = hasEditedTimestampOrTag,
                isDeleted = isDeletedPlaceholder,
                fromPastDateSection = embeddedDividerKind == DividerKind.PAST,
                expectedAlbumCount = detectedAlbumPhotoCount,
                mentions = rowMentions
            )
        )
    }

    private fun trimTrailingScrapedArtifacts(raw: String): String {
        val cleaned = NotificationParser.cleanBiDi(raw)
        if (cleaned.isBlank()) return ""
        return cleaned.lines()
            .map { line -> line.trimEnd().replace(TRAILING_LINE_ARTIFACT_REGEX, "").trimEnd() }
            .dropLastWhile { it.isBlank() }
            .joinToString("\n")
            .trim()
            .replace(TRAILING_BLOCK_ARTIFACT_REGEX, "")
            .trimEnd()
    }

    private data class ExistingClockSnapshot(
        val counts: Map<String, Int>,
        val unattachedWithoutMediaHintKeys: Set<String>,
        val messagesByKey: Map<String, List<com.veltz_org.wadrivesync.data.model.CapturedMessage>>
    )

    private fun buildExistingClockMap(messages: List<com.veltz_org.wadrivesync.data.model.CapturedMessage>): ExistingClockSnapshot {
        if (messages.isEmpty()) return ExistingClockSnapshot(emptyMap(), emptySet(), emptyMap())
        val zone = ZoneId.systemDefault()
        val counts = HashMap<String, Int>(messages.size * 3)
        val unattachedWithoutMediaHintKeys = HashSet<String>()
        val messagesByKey = HashMap<String, MutableList<com.veltz_org.wadrivesync.data.model.CapturedMessage>>(messages.size * 3)
        for (msg in messages) {
            val zdt = Instant.ofEpochMilli(msg.timestamp).atZone(zone)
            val hhmm24 = String.format(Locale.US, "%02d:%02d", zdt.hour, zdt.minute)
            val hhmm24Short = String.format(Locale.US, "%d:%02d", zdt.hour, zdt.minute)
            val hour12 = when {
                zdt.hour == 0 -> 12
                zdt.hour > 12 -> zdt.hour - 12
                else -> zdt.hour
            }
            val amPm = if (zdt.hour < 12) "AM" else "PM"
            val hhmm12 = String.format(Locale.US, "%d:%02d %s", hour12, zdt.minute, amPm)
            val needsMediaUpgrade = !msg.isDeleted && msg.attachments.none {
                !com.veltz_org.wadrivesync.data.media.MediaSyncHelper.isTemporaryPreviewFileName(it.fileName)
            }
            for (k in setOf(
                buildClockDedupKey(msg.senderName, msg.messageText, hhmm24),
                buildClockDedupKey(msg.senderName, msg.messageText, hhmm24Short),
                buildClockDedupKey(msg.senderName, msg.messageText, hhmm12)
            )) {
                counts[k] = (counts[k] ?: 0) + 1
                messagesByKey.getOrPut(k) { mutableListOf() }.add(msg)
                if (needsMediaUpgrade) {
                    unattachedWithoutMediaHintKeys.add(k)
                }
            }
        }
        return ExistingClockSnapshot(counts, unattachedWithoutMediaHintKeys, messagesByKey)
    }

    private fun hasStoredMessageInClockMinute(
        messages: List<com.veltz_org.wadrivesync.data.model.CapturedMessage>,
        senderName: String,
        timestampMs: Long
    ): Boolean {
        if (messages.isEmpty()) return false
        val targetSender = NotificationParser.cleanSenderName(senderName).lowercase()
        val zone = ZoneId.systemDefault()
        val targetZdt = Instant.ofEpochMilli(timestampMs).atZone(zone)
        return messages.any { msg ->
            val msgSender = NotificationParser.cleanSenderName(msg.senderName).lowercase()
            if (msgSender != targetSender) return@any false
            val msgZdt = Instant.ofEpochMilli(msg.timestamp).atZone(zone)
            msgZdt.hour == targetZdt.hour &&
                msgZdt.minute == targetZdt.minute &&
                kotlin.math.abs(msg.timestamp - timestampMs) <= 36 * 60 * 60_000L
        }
    }

    private fun matchesDeletionClockCandidate(
        msg: com.veltz_org.wadrivesync.data.model.CapturedMessage,
        senderName: String,
        groupName: String,
        isFromSelf: Boolean
    ): Boolean {
        if (isFromSelf) return msg.isFromSelf || msg.senderName.equals("You", ignoreCase = true)
        if (msg.isFromSelf || msg.senderName.equals("You", ignoreCase = true)) return false
        val targetSender = NotificationParser.cleanSenderName(senderName).lowercase()
        val msgSender = NotificationParser.cleanSenderName(msg.senderName).lowercase()
        if (msgSender == targetSender) return true
        val normGroup = NotificationParser.normalizeGroupKey(groupName)
        val msgSenderNormGroup = NotificationParser.normalizeGroupKey(msg.senderName)
        val candSenderNormGroup = NotificationParser.normalizeGroupKey(senderName)
        return (msg.attachments.isNotEmpty() && msgSenderNormGroup == normGroup && normGroup.isNotBlank()) ||
            (candSenderNormGroup == normGroup && normGroup.isNotBlank())
    }

    private fun hasStoredCandidateForDeletionInClockMinute(
        messages: List<com.veltz_org.wadrivesync.data.model.CapturedMessage>,
        senderName: String,
        groupName: String,
        isFromSelf: Boolean,
        timestampMs: Long
    ): Boolean {
        if (messages.isEmpty()) return false
        val zone = ZoneId.systemDefault()
        val targetZdt = Instant.ofEpochMilli(timestampMs).atZone(zone)
        return messages.any { msg ->
            if (!matchesDeletionClockCandidate(msg, senderName, groupName, isFromSelf)) return@any false
            val msgZdt = Instant.ofEpochMilli(msg.timestamp).atZone(zone)
            msgZdt.hour == targetZdt.hour &&
                msgZdt.minute == targetZdt.minute &&
                kotlin.math.abs(msg.timestamp - timestampMs) <= 36 * 60 * 60_000L
        }
    }

    private fun countStoredDeletedInClockMinute(
        messages: List<com.veltz_org.wadrivesync.data.model.CapturedMessage>,
        senderName: String,
        groupName: String,
        isFromSelf: Boolean,
        timestampMs: Long
    ): Int {
        if (messages.isEmpty()) return 0
        val zone = ZoneId.systemDefault()
        val targetZdt = Instant.ofEpochMilli(timestampMs).atZone(zone)
        return messages.count { msg ->
            if (!msg.isDeleted) return@count false
            if (!matchesDeletionClockCandidate(msg, senderName, groupName, isFromSelf)) return@count false
            val msgZdt = Instant.ofEpochMilli(msg.timestamp).atZone(zone)
            msgZdt.hour == targetZdt.hour &&
                msgZdt.minute == targetZdt.minute &&
                kotlin.math.abs(msg.timestamp - timestampMs) <= 36 * 60 * 60_000L
        }
    }

    private fun buildClockDeletedKey(
        sender: String,
        isFromSelf: Boolean,
        clockLabel: String,
        groupName: String
    ): String {
        val s = if (isFromSelf) {
            "you"
        } else {
            val cleaned = NotificationParser.cleanSenderName(sender).lowercase()
            val normGroup = NotificationParser.normalizeGroupKey(groupName)
            if (NotificationParser.normalizeGroupKey(cleaned) == normGroup) "group:$normGroup" else cleaned
        }
        val c = stripEditedTimestampPrefix(clockLabel).lowercase().replace(" ", "")
        return "$s|$c"
    }

    private fun buildClockDedupKey(sender: String, body: String, clockLabel: String): String {
        val s = NotificationParser.cleanSenderName(sender).lowercase()
        val b = MessageDeduplicator.normalizeBodyForDedup(body).lowercase()
        val c = stripEditedTimestampPrefix(clockLabel).lowercase().replace(" ", "")
        return "$s|$b|$c"
    }

    private fun parseClockLocalTime(timeLabel: String?): LocalTime? {
        if (timeLabel.isNullOrBlank()) return null
        val cleaned = stripEditedTimestampPrefix(timeLabel)
            .replace(CLOCK_CHECKMARKS_REGEX, "")
            .replace("לפנה\"צ", "AM")
            .replace("לפנה״צ", "AM")
            .replace("אחה\"צ", "PM")
            .replace("אחה״צ", "PM")
            .replace(CLOCK_SPACES_REGEX, " ")
            .replace(CLOCK_AMPM_SPACING_REGEX, "$1 $2")
            .trim()
            .uppercase(Locale.US)
        return runCatching {
            if (cleaned.endsWith("AM") || cleaned.endsWith("PM")) {
                LocalTime.parse(cleaned, HHMM_12_FORMATTER)
            } else {
                LocalTime.parse(cleaned, HHMM_24_FORMATTER)
            }
        }.getOrNull()
    }

    private fun parseTimeLabelNearNow(timeLabel: String?, nowMs: Long): Long? {
        val parsedLocalTime = parseClockLocalTime(timeLabel) ?: return null
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        var candidate = today.atTime(parsedLocalTime).atZone(zone).toInstant().toEpochMilli()
        if (candidate - nowMs > 60_000L) {
            candidate = today.minusDays(1).atTime(parsedLocalTime).atZone(zone).toInstant().toEpochMilli()
        }
        return candidate
    }

    override fun onInterrupt() {
        cancelPendingDebounce()
        runCatching {
            repository.logDiagnostic(
                category = "SERVICE",
                detail = "Open-Chats & Media Reader (Accessibility) interrupted by system"
            )
        }
    }

    override fun onDestroy() {
        cancelPendingDebounce()
        serviceScope.cancel()
        repository.setAccessibilityConnected(false)
        runCatching {
            repository.logDiagnostic(
                category = "SERVICE",
                detail = "Open-Chats & Media Reader (Accessibility) destroyed"
            )
            if (!com.veltz_org.wadrivesync.util.PermissionHelper.isAccessibilityServiceEnabled(applicationContext)) {
                KeepAliveForegroundService.postServiceAlertIfNeeded(
                    context = applicationContext,
                    isAccessibility = true,
                    detailText = "Open-Chats & Media Reader (Accessibility) stopped. Tap to re-enable."
                )
            }
        }
        super.onDestroy()
    }
}

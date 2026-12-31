package com.veltz_org.wadrivesync.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

class WhatsAppNotificationListener : NotificationListenerService() {

    private lateinit var repository: WADriveSyncRepository
    private val listenerDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(
            {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                runnable.run()
            },
            "wad-notif-parser"
        ).apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }.asCoroutineDispatcher()
    private val listenerScope = CoroutineScope(SupervisorJob() + listenerDispatcher)

    private val recentNotifLock = Any()
    private val recentMessageKeys = object : LinkedHashMap<String, Long>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean =
            size > MAX_RECENT_MSG_CACHE
    }
    private val seenUntrackedTitles = object : LinkedHashMap<String, Long>(48, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean =
            size > MAX_RECENT_UNTRACKED_CACHE
    }

    override fun onCreate() {
        super.onCreate()
        repository = WADriveSyncRepository.getInstance(applicationContext)
    }

    override fun onDestroy() {
        listenerScope.cancel()
        runCatching { listenerDispatcher.close() }
        super.onDestroy()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isBound = true
        if (!::repository.isInitialized) {
            repository = WADriveSyncRepository.getInstance(applicationContext)
        }
        repository.setListenerConnected(true)
        KeepAliveForegroundService.clearServiceAlert(applicationContext, isAccessibility = false)
        KeepAliveForegroundService.ensureRunningIfNeeded(applicationContext, "listener_connected")
        repository.logDiagnostic(
            category = "SERVICE",
            detail = "Background Capture (NotificationListener) connected",
            deduplicateTopRepeated = true
        )
        listenerScope.launch {
            repository.getLatestTrackedGroups()
            scanActiveNotifications()
        }
    }

    override fun onListenerDisconnected() {
        isBound = false
        super.onListenerDisconnected()
        if (::repository.isInitialized) {
            repository.setListenerConnected(false)
            repository.logDiagnostic(
                category = "SERVICE",
                detail = "Background Capture (NotificationListener) disconnected — requesting rebind"
            )
        }
        runCatching {
            requestRebind(ComponentName(this, WhatsAppNotificationListener::class.java))
        }
        if (!com.veltz_org.wadrivesync.util.PermissionHelper.isNotificationListenerEnabled(applicationContext)) {
            KeepAliveForegroundService.postServiceAlertIfNeeded(
                context = applicationContext,
                isAccessibility = false,
                detailText = "Background Capture (Notification Access) was turned off. Tap to re-enable."
            )
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        if (pkg != "com.whatsapp" && pkg != "com.whatsapp.w4b") return
        if (sbn.isOngoing) return
        val notification = sbn.notification ?: return
        val isGroupSummary = NotificationCompat.isGroupSummary(notification) ||
            (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        if (isGroupSummary) return
        val cat = notification.category?.lowercase()
        if (cat == Notification.CATEGORY_CALL ||
            cat == "missed_call" ||
            cat == Notification.CATEGORY_PROGRESS ||
            cat == Notification.CATEGORY_SERVICE ||
            cat == Notification.CATEGORY_SYSTEM ||
            cat == Notification.CATEGORY_STATUS ||
            cat == Notification.CATEGORY_TRANSPORT
        ) {
            return
        }
        val extras = notification.extras ?: Bundle.EMPTY
        val rawConvTitle = extras.getCharSequence(NotificationCompat.EXTRA_CONVERSATION_TITLE)?.toString()
        val rawTitle = extras.getCharSequence(NotificationCompat.EXTRA_TITLE)?.toString()
        val rawText = extras.getCharSequence(NotificationCompat.EXTRA_TEXT)?.toString()
        val isGroupConv = extras.getBoolean(NotificationCompat.EXTRA_IS_GROUP_CONVERSATION, false)
        val rawShortcutId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) notification.shortcutId else null
        val convKey = NotificationParser.resolveConversationKey(rawShortcutId, sbn.tag)
        val hasMessagingStyleExtra = runCatching {
            extras.containsKey(Notification.EXTRA_MESSAGES) ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && extras.containsKey(Notification.EXTRA_HISTORIC_MESSAGES)) ||
                !extras.getCharSequenceArray(Notification.EXTRA_REMOTE_INPUT_HISTORY).isNullOrEmpty() ||
                extras.getString(Notification.EXTRA_TEMPLATE)?.contains("MessagingStyle", ignoreCase = true) == true
        }.getOrDefault(false)
        val hasTextLines = runCatching {
            !extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).isNullOrEmpty()
        }.getOrDefault(false)
        val hasConversationSignal = hasMessagingStyleExtra || hasTextLines || convKey != null || !rawConvTitle.isNullOrBlank()

        // O(1) in-memory whitelist & noise check BEFORE allocating coroutines, parsing MessagingStyle,
        // or touching disk/Contacts/SAF.
        var preValidatedIndex: NotificationParser.TrackedGroupIndex? = null
        if (::repository.isInitialized) {
            val trackedIndex = repository.getTrackedGroupIndex()
            if (!trackedIndex.isEmpty) {
                val fastCheck = NotificationParser.fastFilterRawNotificationWithIndex(
                    packageName = pkg,
                    isOngoing = false,
                    category = cat,
                    isGroupSummary = false,
                    rawConversationTitle = rawConvTitle,
                    rawTitle = rawTitle,
                    rawText = rawText,
                    trackedIndex = trackedIndex,
                    hasBundledMessages = hasMessagingStyleExtra || hasTextLines
                )
                if (fastCheck != NotificationFastFilterResult.PROCEED) {
                    if (fastCheck == NotificationFastFilterResult.SKIP_UNTRACKED_CHAT && hasConversationSignal) {
                        val quickTitle = NotificationParser.extractFastObservedChatTitle(
                            rawConversationTitle = rawConvTitle,
                            rawTitle = rawTitle,
                            isGroupConversation = isGroupConv,
                            hasConversationSignal = true
                        )
                        if (quickTitle != null && shouldRecordUntrackedTitle(quickTitle, System.currentTimeMillis())) {
                            listenerScope.launch {
                                repository.setLastSeenWhatsAppTitle(quickTitle)
                            }
                        }
                    }
                    return
                }
                preValidatedIndex = trackedIndex
            }
        }

        // Offload MessagingStyle / EXTRA_TEXT_LINES extraction and lightweight queue append off Binder thread.
        // Never use a coarse notification-level fingerprint here so rapid bundled messages are never dropped.
        listenerScope.launch {
            try {
                processStatusBarNotification(sbn, preValidatedTrackedIndex = preValidatedIndex)
            } catch (t: Throwable) {
                android.util.Log.w(
                    "WANotifListener",
                    "Error processing notification: ${NotificationParser.redactSensitiveForLog(t.message.orEmpty())}"
                )
            }
        }
    }

    private fun scanActiveNotifications() {
        runCatching {
            val active = activeNotifications ?: return
            for (sbn in active) {
                val pkg = sbn?.packageName
                if ((pkg != "com.whatsapp" && pkg != "com.whatsapp.w4b") || sbn.isOngoing) continue
                val notif = sbn.notification ?: continue
                val isSummary = NotificationCompat.isGroupSummary(notif) ||
                    (notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0
                if (isSummary) continue
                val cat = notif.category?.lowercase()
                if (cat == Notification.CATEGORY_CALL ||
                    cat == "missed_call" ||
                    cat == Notification.CATEGORY_PROGRESS ||
                    cat == Notification.CATEGORY_SERVICE ||
                    cat == Notification.CATEGORY_SYSTEM ||
                    cat == Notification.CATEGORY_STATUS ||
                    cat == Notification.CATEGORY_TRANSPORT
                ) {
                    continue
                }
                try {
                    processStatusBarNotification(sbn)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun filterUnseenMessagesByLru(
        candidates: List<ExtractedMessageCandidate>,
        nowMs: Long
    ): List<ExtractedMessageCandidate> {
        if (candidates.isEmpty()) return emptyList()
        val fresh = ArrayList<ExtractedMessageCandidate>(candidates.size)
        synchronized(recentNotifLock) {
            for (cand in candidates) {
                val key = NotificationParser.buildPerMessageDedupKey(cand)
                val prevMs = recentMessageKeys[key]
                if (prevMs == null || (nowMs - prevMs) >= DUPLICATE_MSG_TTL_MS) {
                    recentMessageKeys[key] = nowMs
                    fresh.add(cand)
                }
            }
        }
        return fresh
    }

    private fun shouldRecordUntrackedTitle(title: String, nowMs: Long): Boolean {
        val key = title.lowercase()
        synchronized(recentNotifLock) {
            val prevMs = seenUntrackedTitles[key]
            if (prevMs != null && (nowMs - prevMs) < UNTRACKED_TITLE_TTL_MS) {
                return false
            }
            seenUntrackedTitles[key] = nowMs
            return true
        }
    }

    @Suppress("DEPRECATION")
    private fun processStatusBarNotification(
        sbn: StatusBarNotification?,
        preValidatedTrackedIndex: NotificationParser.TrackedGroupIndex? = null
    ) {
        if (sbn == null) return
        val pkg = sbn.packageName
        if (pkg != "com.whatsapp" && pkg != "com.whatsapp.w4b") return
        if (sbn.isOngoing) return

        val notification = sbn.notification ?: return
        val isGroupSummary = NotificationCompat.isGroupSummary(notification) ||
            (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        if (isGroupSummary) return

        if (!::repository.isInitialized) {
            repository = WADriveSyncRepository.getInstance(applicationContext)
        }
        if (!repository.isListenerConnected.value) {
            repository.setListenerConnected(true)
        }

        // Reuse O(1) tracked index when already pre-validated on Binder thread to avoid double Bundle reads & regex work.
        val trackedIndex = preValidatedTrackedIndex ?: repository.getTrackedGroupIndex().let { idx ->
            if (!idx.isEmpty) idx else NotificationParser.TrackedGroupIndex.build(repository.getLatestTrackedGroups())
        }
        val trackedGroups = trackedIndex.trackedGroups

        if (preValidatedTrackedIndex == null) {
            val extras = notification.extras ?: Bundle.EMPTY
            val rawConvTitle = extras.getCharSequence(NotificationCompat.EXTRA_CONVERSATION_TITLE)?.toString()
            val rawTitle = extras.getCharSequence(NotificationCompat.EXTRA_TITLE)?.toString()
            val rawText = extras.getCharSequence(NotificationCompat.EXTRA_TEXT)?.toString()
            val isGroupConv = extras.getBoolean(NotificationCompat.EXTRA_IS_GROUP_CONVERSATION, false)
            val rawShortcutId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) notification.shortcutId else null
            val convKey = NotificationParser.resolveConversationKey(rawShortcutId, sbn.tag)
            val hasMessagingStyleExtra = runCatching {
                extras.containsKey(Notification.EXTRA_MESSAGES) ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && extras.containsKey(Notification.EXTRA_HISTORIC_MESSAGES)) ||
                    !extras.getCharSequenceArray(Notification.EXTRA_REMOTE_INPUT_HISTORY).isNullOrEmpty() ||
                    extras.getString(Notification.EXTRA_TEMPLATE)?.contains("MessagingStyle", ignoreCase = true) == true
            }.getOrDefault(false)
            val hasTextLines = runCatching {
                !extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).isNullOrEmpty()
            }.getOrDefault(false)
            val hasConversationSignal = hasMessagingStyleExtra || hasTextLines || convKey != null || !rawConvTitle.isNullOrBlank()

            val fastResult = NotificationParser.fastFilterRawNotificationWithIndex(
                packageName = pkg,
                isOngoing = sbn.isOngoing,
                category = notification.category,
                isGroupSummary = isGroupSummary,
                rawConversationTitle = rawConvTitle,
                rawTitle = rawTitle,
                rawText = rawText,
                trackedIndex = trackedIndex,
                hasBundledMessages = hasMessagingStyleExtra || hasTextLines
            )

            if (fastResult != NotificationFastFilterResult.PROCEED) {
                if ((fastResult == NotificationFastFilterResult.SKIP_UNTRACKED_CHAT ||
                        fastResult == NotificationFastFilterResult.SKIP_NO_TRACKED_GROUPS) &&
                    hasConversationSignal
                ) {
                    val quickTitle = NotificationParser.extractFastObservedChatTitle(
                        rawConversationTitle = rawConvTitle,
                        rawTitle = rawTitle,
                        isGroupConversation = isGroupConv,
                        hasConversationSignal = true
                    )
                    if (quickTitle != null && shouldRecordUntrackedTitle(quickTitle, System.currentTimeMillis())) {
                        repository.setLastSeenWhatsAppTitle(quickTitle)
                    }
                }
                return
            }
        }

        try {
            val payload = NotificationParser.fromStatusBarNotification(sbn)
            if (NotificationParser.isSummaryOrNoise(payload)) {
                return
            }

            val observedTitle = NotificationParser.extractObservedChatTitle(payload)
            val matchedDirectGroup = observedTitle?.let { trackedIndex.match(it) }
            val hasPollVoteSignal = (listOfNotNull(payload.text, payload.bigText) + payload.textLines)
                .any { com.veltz_org.wadrivesync.data.model.PollParser.isVotedInPollNotification(it) }

            // Strict cross-group isolation: if the notification unambiguously identifies a conversation
            // title that is NOT an enabled tracked group, reject immediately without falling back.
            if (observedTitle != null && matchedDirectGroup == null) {
                if (shouldRecordUntrackedTitle(observedTitle, System.currentTimeMillis())) {
                    repository.setLastSeenWhatsAppTitle(observedTitle)
                }
                return
            }

            val directAliasMatched = observedTitle != null &&
                matchedDirectGroup != null &&
                NotificationParser.matchTrackedGroup(observedTitle, trackedGroups) == null
            val rawExtracted = if (directAliasMatched) {
                NotificationParser.extractMessages(payload, listOf(observedTitle!!)).map { cand ->
                    cand.copy(
                        groupName = matchedDirectGroup!!,
                        verifiedConversationTitle = matchedDirectGroup
                    )
                }
            } else {
                NotificationParser.extractMessages(payload, trackedGroups)
            }
            val extractedAll = rawExtracted
                .filter { cand ->
                    val strictCanonical = trackedIndex.match(cand.groupName)
                    if (strictCanonical == null || strictCanonical != cand.groupName) {
                        return@filter false
                    }
                    if (matchedDirectGroup != null && cand.groupName != matchedDirectGroup) {
                        return@filter false
                    }
                    true
                }
            val targetGroupForAvatar = matchedDirectGroup ?: extractedAll.firstOrNull()?.groupName
            if (targetGroupForAvatar == null && extractedAll.isEmpty()) {
                if (observedTitle != null) {
                    repository.setLastSeenWhatsAppTitle(observedTitle)
                }
                return
            }

            if (hasPollVoteSignal && targetGroupForAvatar != null) {
                repository.markGroupPollRescanNeeded(targetGroupForAvatar)
            }
            val pictureBitmap = if (extractedAll.any { it.hasPictureExtra }) {
                extractPictureBitmap(sbn)
            } else {
                null
            }
            val pictureFp = pictureBitmap?.let(::computeFastBitmapFingerprint)
            val fingerprintedExtracted = if (pictureFp != null) {
                extractedAll.map { cand ->
                    if (cand.hasPictureExtra && cand.pictureFingerprint == null) {
                        cand.copy(pictureFingerprint = pictureFp)
                    } else {
                        cand
                    }
                }
            } else {
                extractedAll
            }
            // Precise per-message LRU dedup blocks OS notification re-posts while preserving rapid bundled messages
            // and multi-photo albums whose EXTRA_PICTURE bitmap or mediaUri changes between notifications.
            val freshExtracted = filterUnseenMessagesByLru(fingerprintedExtracted, System.currentTimeMillis())
            if (freshExtracted.isNotEmpty()) {
                repository.recordExtractedMessages(
                    candidates = freshExtracted,
                    pictureBitmap = if (freshExtracted.any { it.hasPictureExtra }) pictureBitmap else null,
                    sourceLabel = "Notif"
                )
            } else if (hasPollVoteSignal && targetGroupForAvatar != null) {
                repository.recordDiagnosticEvent(
                    source = "Notif",
                    rawTitle = targetGroupForAvatar,
                    reason = "Poll vote detected — scheduled active chat rescan",
                    deduplicateTopRepeated = true
                )
            }
        } catch (t: Throwable) {
            android.util.Log.w(
                "WANotifListener",
                "Notification handling failed safely: ${NotificationParser.redactSensitiveForLog(t.message.orEmpty())}"
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun extractPictureBitmap(sbn: StatusBarNotification): Bitmap? {
        return runCatching {
            val extras = sbn.notification?.extras ?: return@runCatching null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras.getParcelable(Notification.EXTRA_PICTURE, Bitmap::class.java)
            } else {
                extras.getParcelable(Notification.EXTRA_PICTURE) as? Bitmap
            }
        }.getOrNull()
    }

    private fun computeFastBitmapFingerprint(bitmap: Bitmap): String? {
        return runCatching {
            val w = bitmap.width
            val h = bitmap.height
            if (w <= 0 || h <= 0) return@runCatching null
            var hash = (w.toLong() * 31L) xor (h.toLong() * 131L)
            val xs = intArrayOf(w / 6, w / 2, (w * 5) / 6)
            val ys = intArrayOf(h / 6, h / 2, (h * 5) / 6)
            for (y in ys) {
                val cy = y.coerceIn(0, h - 1)
                for (x in xs) {
                    val cx = x.coerceIn(0, w - 1)
                    hash = (hash * 1099511628211L) xor bitmap.getPixel(cx, cy).toLong()
                }
            }
            "${w}x${h}_${java.lang.Long.toHexString(hash)}"
        }.getOrNull()
    }

    companion object {
        private const val MAX_RECENT_MSG_CACHE = 512
        private const val MAX_RECENT_UNTRACKED_CACHE = 32
        private const val DUPLICATE_MSG_TTL_MS = 60_000L
        private const val UNTRACKED_TITLE_TTL_MS = 60_000L
        @Volatile
        private var isBound: Boolean = false

        fun isCurrentlyConnected(): Boolean = isBound

        fun requestServiceRebind(context: Context) {
            runCatching {
                requestRebind(ComponentName(context, WhatsAppNotificationListener::class.java))
            }
        }
    }
}

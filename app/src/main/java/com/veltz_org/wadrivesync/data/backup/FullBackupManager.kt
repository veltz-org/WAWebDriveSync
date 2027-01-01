package com.veltz_org.wadrivesync.data.backup

import com.veltz_org.wadrivesync.data.model.AppAccentPreset
import com.veltz_org.wadrivesync.data.model.AppBubbleStyle
import com.veltz_org.wadrivesync.data.model.AppDateFormat
import com.veltz_org.wadrivesync.data.model.AppDensity
import com.veltz_org.wadrivesync.data.model.AppFontScale
import com.veltz_org.wadrivesync.data.model.AppThemeMode
import com.veltz_org.wadrivesync.data.model.AppTimeFormat
import com.veltz_org.wadrivesync.data.model.AppearanceConfig
import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.data.model.DriveSyncMode
import com.veltz_org.wadrivesync.data.model.GroupFilterConfig
import com.veltz_org.wadrivesync.data.model.MediaAttachment
import com.veltz_org.wadrivesync.data.model.MediaCategory
import com.veltz_org.wadrivesync.data.model.MessageDetectionMode
import com.veltz_org.wadrivesync.data.model.PendingDocumentRecord
import com.veltz_org.wadrivesync.data.model.PinnedMessageInfo
import com.veltz_org.wadrivesync.data.model.TrackedGroupConfig
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object FullBackupManager {

    const val CURRENT_SCHEMA_VERSION = 2
    const val BACKUP_TYPE_FULL = "full"
    const val BACKUP_TYPE_GROUPS = "groups"
    const val TRANSFER_BACKUP_FILE_NAME = "_wa_transfer_backup.json"

    /**
     * Only import a GitHub token from a backup when it came from the same Android application ID
     * (or a legacy backup without `sourceAppId` when the target app is the classic WADriveSync app).
     * Cross-app transfers (e.g. WADriveSync -> WAWebDriveSync) skip the token so public-repo
     * auto-updates never fail with a token scoped to the other repository.
     */
    fun shouldImportGithubToken(sourceAppId: String?, currentAppId: String): Boolean {
        val src = sourceAppId?.trim().orEmpty()
        val cur = currentAppId.trim()
        if (src.isNotEmpty()) {
            return src.equals(cur, ignoreCase = true)
        }
        return cur.equals("com.veltz_org.wadrivesync", ignoreCase = true)
    }

    fun serializeGroupFiltersJson(filters: GroupFilterConfig): JSONObject {
        val norm = filters.normalized()
        return JSONObject().apply {
            put("excludeStickers", norm.excludeStickers)
            put("excludeVideos", norm.excludeVideos)
            put("excludeAudio", norm.excludeAudio)
            put("excludeImages", norm.excludeImages)
            put("onlyDocsAndLinks", norm.onlyDocsAndLinks)
            put("onlyMentionAlerts", norm.onlyMentionAlerts)
            val kwArr = JSONArray()
            norm.blockedKeywords.forEach { kwArr.put(it) }
            put("blockedKeywords", kwArr)
            val senderArr = JSONArray()
            norm.blockedSenders.forEach { senderArr.put(it) }
            put("blockedSenders", senderArr)
        }
    }

    fun parseGroupFiltersJson(obj: JSONObject?): GroupFilterConfig {
        if (obj == null) return GroupFilterConfig.NONE
        val kwList = mutableListOf<String>()
        val kwArr = obj.optJSONArray("blockedKeywords")
        if (kwArr != null) {
            for (i in 0 until kwArr.length()) {
                val kw = kwArr.optString(i, "").trim()
                if (kw.isNotBlank()) kwList.add(kw)
            }
        }
        val senderList = mutableListOf<String>()
        val senderArr = obj.optJSONArray("blockedSenders")
        if (senderArr != null) {
            for (i in 0 until senderArr.length()) {
                val sender = senderArr.optString(i, "").trim()
                if (sender.isNotBlank()) senderList.add(sender)
            }
        }
        return GroupFilterConfig(
            excludeStickers = obj.optBoolean("excludeStickers", false),
            excludeVideos = obj.optBoolean("excludeVideos", false),
            excludeAudio = obj.optBoolean("excludeAudio", false),
            excludeImages = obj.optBoolean("excludeImages", false),
            onlyDocsAndLinks = obj.optBoolean("onlyDocsAndLinks", false),
            blockedKeywords = kwList,
            blockedSenders = senderList,
            onlyMentionAlerts = obj.optBoolean("onlyMentionAlerts", false)
        ).normalized()
    }

    private val SAFE_BACKUP_NAME_REGEX = Regex("[^a-zA-Z0-9._-]+")

    data class FullBackupPayload(
        val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
        val backupType: String = BACKUP_TYPE_FULL,
        val exportedAtMs: Long = System.currentTimeMillis(),
        val appVersionName: String = "",
        val sourceAppId: String = "",
        val driveSyncMode: DriveSyncMode = DriveSyncMode.WHEN_CHARGING,
        val driveSyncIntervalMinutes: Int = DriveSyncMode.DEFAULT_INTERVAL_MINUTES,
        val messageDetectionMode: MessageDetectionMode = MessageDetectionMode.BATTERY_SAVER,
        val messageDetectionIntervalMinutes: Int = MessageDetectionMode.DEFAULT_INTERVAL_MINUTES,
        val preferInAppViewer: Boolean = true,
        val appThemeMode: AppThemeMode = AppThemeMode.SYSTEM,
        val appAccentPreset: AppAccentPreset = AppAccentPreset.DEFAULT,
        val pureBlackOled: Boolean = false,
        val syncThemeToDrive: Boolean = true,
        val customAccentHex: String? = null,
        val customBackgroundHex: String? = null,
        val customCardHex: String? = null,
        val customTextHex: String? = null,
        val appDensity: AppDensity = AppDensity.COMFORTABLE,
        val appFontScale: AppFontScale = AppFontScale.NORMAL,
        val appBubbleStyle: AppBubbleStyle = AppBubbleStyle.ROUNDED,
        val appTimeFormat: AppTimeFormat = AppTimeFormat.HOUR_24,
        val appDateFormat: AppDateFormat = AppDateFormat.DMY,
        val showMediaPreviews: Boolean = true,
        val showLinkPreviews: Boolean = true,
        val customArchiveTitle: String = "",
        val webAppUrl: String = "",
        val githubToken: String = "",
        val isSetupCompleted: Boolean = true,
        val selectedFolderName: String? = null,
        val driveSubfolderName: String? = null,
        val driveTreeUri: String? = null,
        val recentObservedChatTitles: List<String> = emptyList(),
        val cachedDriveUrlsJson: String? = null,
        val cachedFileHashesJson: String? = null,
        val trackedGroups: List<TrackedGroupConfig> = emptyList(),
        val messagesByGroup: Map<String, List<CapturedMessage>> = emptyMap(),
        val pendingDocuments: List<PendingDocumentRecord> = emptyList()
    )

    data class BackupSummary(
        val groupCount: Int,
        val messageCount: Int,
        val exportedAtMs: Long,
        val isPartialGroupBackup: Boolean = false
    )

    fun defaultBackupFileName(
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val stamp = Instant.ofEpochMilli(nowMs)
            .atZone(zoneId)
            .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm", Locale.US))
        return "WADriveSync-Backup-$stamp.json"
    }

    fun defaultGroupBackupFileName(
        groupDisplayName: String,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val stamp = Instant.ofEpochMilli(nowMs)
            .atZone(zoneId)
            .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm", Locale.US))
        val safeName = groupDisplayName.trim()
            .replace(SAFE_BACKUP_NAME_REGEX, "_")
            .trim('_')
            .ifBlank { "Group" }
            .take(36)
        return "WADriveSync-Group-$safeName-$stamp.json"
    }

    fun defaultSelectedGroupsBackupFileName(
        groupCount: Int,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val stamp = Instant.ofEpochMilli(nowMs)
            .atZone(zoneId)
            .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm", Locale.US))
        return "WADriveSync-Groups-$groupCount-$stamp.json"
    }

    fun serializeToJson(payload: FullBackupPayload): String {
        val root = JSONObject()
        root.put("schemaVersion", payload.schemaVersion)
        root.put("backupType", payload.backupType)
        root.put("exportedAtMs", payload.exportedAtMs)
        root.put("appVersionName", payload.appVersionName)
        if (payload.sourceAppId.isNotBlank()) {
            root.put("sourceAppId", payload.sourceAppId)
        }

        if (payload.backupType == BACKUP_TYPE_FULL) {
            val settings = JSONObject().apply {
                put("driveSyncMode", payload.driveSyncMode.prefValue)
                put("driveSyncIntervalMinutes", payload.driveSyncIntervalMinutes)
                put("messageDetectionMode", payload.messageDetectionMode.prefValue)
                put("messageDetectionIntervalMinutes", payload.messageDetectionIntervalMinutes)
                put("preferInAppViewer", payload.preferInAppViewer)
                put("appThemeMode", payload.appThemeMode.prefValue)
                put("appAccentPreset", payload.appAccentPreset.prefValue)
                put("pureBlackOled", payload.pureBlackOled)
                put("syncThemeToDrive", payload.syncThemeToDrive)
                AppearanceConfig.normalizeCustomAccentHex(payload.customAccentHex)?.let {
                    put("customAccentHex", it)
                }
                AppearanceConfig.normalizeCustomAccentHex(payload.customBackgroundHex)?.let {
                    put("customBackgroundHex", it)
                }
                AppearanceConfig.normalizeCustomAccentHex(payload.customCardHex)?.let {
                    put("customCardHex", it)
                }
                AppearanceConfig.normalizeCustomAccentHex(payload.customTextHex)?.let {
                    put("customTextHex", it)
                }
                put("appDensity", payload.appDensity.prefValue)
                put("appFontScale", payload.appFontScale.prefValue)
                put("appBubbleStyle", payload.appBubbleStyle.prefValue)
                put("appTimeFormat", payload.appTimeFormat.prefValue)
                put("appDateFormat", payload.appDateFormat.prefValue)
                put("showMediaPreviews", payload.showMediaPreviews)
                put("showLinkPreviews", payload.showLinkPreviews)
                val safeArchiveTitle = AppearanceConfig.sanitizeArchiveTitle(payload.customArchiveTitle)
                if (safeArchiveTitle.isNotBlank()) {
                    put("customArchiveTitle", safeArchiveTitle)
                }
                put("webAppUrl", payload.webAppUrl)
                put("githubToken", "")
                put("isSetupCompleted", payload.isSetupCompleted)
                if (!payload.selectedFolderName.isNullOrBlank()) {
                    put("selectedFolderName", payload.selectedFolderName)
                }
                if (!payload.driveSubfolderName.isNullOrBlank()) {
                    put("driveSubfolderName", payload.driveSubfolderName)
                }
                if (!payload.driveTreeUri.isNullOrBlank()) {
                    put("driveTreeUri", payload.driveTreeUri)
                }
                if (payload.recentObservedChatTitles.isNotEmpty()) {
                    val titlesArr = JSONArray()
                    payload.recentObservedChatTitles.forEach { titlesArr.put(it) }
                    put("recentObservedChatTitles", titlesArr)
                }
                if (!payload.cachedDriveUrlsJson.isNullOrBlank()) {
                    put("cachedDriveUrlsJson", payload.cachedDriveUrlsJson)
                }
                if (!payload.cachedFileHashesJson.isNullOrBlank()) {
                    put("cachedFileHashesJson", payload.cachedFileHashesJson)
                }
            }
            root.put("settings", settings)
        }

        val groupsArr = JSONArray()
        payload.trackedGroups.forEachIndexed { idx, cfg ->
            val gObj = JSONObject().apply {
                put("whatsappTitle", cfg.whatsappTitle)
                put("displayName", cfg.displayName)
                put("folderName", cfg.folderName)
                put("orderIndex", idx)
                put("driveLink", cfg.driveLink)
                put("alwaysAutoSyncImmediate", cfg.alwaysAutoSyncImmediate)
                put("syncEnabled", cfg.syncEnabled)
                put("isIncognito", cfg.isIncognito)
                put("obfuscateFolderName", cfg.obfuscateFolderName)
                put("mentionAlertEnabled", cfg.mentionAlertEnabled)
                put("initialHistoryScannedAtMs", cfg.initialHistoryScannedAtMs)
                if (!cfg.chatJid.isNullOrBlank()) {
                    put("chatJid", cfg.chatJid)
                }
                if (cfg.filters.hasActiveFilters) {
                    put("filters", serializeGroupFiltersJson(cfg.filters))
                }
                val normGroupAccent = AppearanceConfig.normalizeCustomAccentHex(cfg.customAccentHex)
                if (normGroupAccent != null) {
                    put("customAccentHex", normGroupAccent)
                }
                if (!cfg.avatarDataUri.isNullOrBlank()) {
                    put("avatarDataUri", cfg.avatarDataUri)
                }
                if (cfg.avatarUpdatedAtMs > 0L) {
                    put("avatarUpdatedAtMs", cfg.avatarUpdatedAtMs)
                }
                if (!cfg.lastIconHash.isNullOrBlank()) {
                    put("lastIconHash", cfg.lastIconHash)
                }
                cfg.pinnedMessage?.let { pin ->
                    put(
                        "pinnedMessage",
                        JSONObject().apply {
                            put("messageText", pin.messageText)
                            if (!pin.senderName.isNullOrBlank()) put("senderName", pin.senderName)
                            put("updatedAtMs", pin.updatedAtMs)
                        }
                    )
                }
            }
            groupsArr.put(gObj)
        }
        root.put("trackedGroups", groupsArr)

        val messagesObj = JSONObject()
        for ((groupKey, list) in payload.messagesByGroup) {
            val arr = JSONArray()
            for (msg in list) {
                val item = JSONObject().apply {
                    put("id", msg.id)
                    put("groupName", msg.groupName)
                    put("senderName", msg.senderName)
                    put("messageText", msg.messageText)
                    put("timestamp", msg.timestamp)
                    put("sourcePackage", msg.sourcePackage)
                    put("isFromSelf", msg.isFromSelf)
                    if (!msg.replyToSender.isNullOrBlank()) put("replyToSender", msg.replyToSender)
                    if (!msg.replyToText.isNullOrBlank()) put("replyToText", msg.replyToText)
                    if (!msg.reactions.isNullOrBlank()) put("reactions", msg.reactions)
                    if (msg.isEdited) put("isEdited", true)
                    if (msg.isDeleted) put("isDeleted", true)
                    if (msg.deletedAt != null && msg.deletedAt > 0L) put("deletedAt", msg.deletedAt)
                    if (msg.occurrenceOrdinal > 1) put("occurrenceOrdinal", msg.occurrenceOrdinal)
                    if (!msg.waMessageId.isNullOrBlank()) put("waMessageId", msg.waMessageId)
                    if (msg.mentions.isNotEmpty()) {
                        val mentionArr = JSONArray()
                        msg.mentions.forEach { mentionArr.put(it) }
                        put("mentions", mentionArr)
                    }
                    if (msg.attachments.isNotEmpty()) {
                        val attArr = JSONArray()
                        for (att in msg.attachments) {
                            attArr.put(
                                JSONObject().apply {
                                    put("category", att.category.folderName)
                                    put("relativePath", att.relativePath)
                                    if (!att.mimeType.isNullOrBlank()) put("mimeType", att.mimeType)
                                    put("fileName", att.fileName)
                                    if (!att.thumbnailDataUri.isNullOrBlank()) put("thumbnailDataUri", att.thumbnailDataUri)
                                    if (!att.driveFileId.isNullOrBlank()) put("driveFileId", att.driveFileId)
                                }
                            )
                        }
                        put("attachments", attArr)
                    }
                }
                arr.put(item)
            }
            messagesObj.put(groupKey, arr)
        }
        root.put("messagesByGroup", messagesObj)

        val pendingArr = JSONArray()
        for (doc in payload.pendingDocuments) {
            pendingArr.put(
                JSONObject().apply {
                    put("messageId", doc.messageId)
                    put("groupName", doc.groupName)
                    put("fileName", doc.fileName)
                    put("extension", doc.extension)
                    if (!doc.metadataText.isNullOrBlank()) put("metadataText", doc.metadataText)
                    put("timestamp", doc.timestamp)
                    put("isFromSelf", doc.isFromSelf)
                }
            )
        }
        root.put("pendingDocuments", pendingArr)

        return root.toString(2)
    }

    fun parseFromJson(jsonText: String): FullBackupPayload {
        val trimmed = jsonText.trim()
        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("Backup file is empty")
        }
        val root = runCatching { JSONObject(trimmed) }.getOrElse {
            throw IllegalArgumentException("Invalid JSON backup file: ${it.message}")
        }
        val schemaVersion = root.optInt("schemaVersion", 0)
        if (schemaVersion < 1) {
            throw IllegalArgumentException("Unsupported or unrecognized WADriveSync backup file")
        }
        val rawBackupType = root.optString("backupType", BACKUP_TYPE_FULL).trim().lowercase(Locale.US)
        val backupType = if (rawBackupType == BACKUP_TYPE_GROUPS || rawBackupType == "single_group") {
            BACKUP_TYPE_GROUPS
        } else {
            BACKUP_TYPE_FULL
        }

        val settings = root.optJSONObject("settings") ?: JSONObject()
        val recentTitles = mutableListOf<String>()
        val recentTitlesArr = settings.optJSONArray("recentObservedChatTitles")
        if (recentTitlesArr != null) {
            for (i in 0 until recentTitlesArr.length()) {
                val t = recentTitlesArr.optString(i, "").trim()
                if (t.isNotBlank()) recentTitles.add(t)
            }
        }
        val driveSyncMode = DriveSyncMode.fromPref(settings.optString("driveSyncMode", DriveSyncMode.WHEN_CHARGING.prefValue))
        val driveSyncInterval = DriveSyncMode.normalizeIntervalMinutes(
            settings.optInt("driveSyncIntervalMinutes", DriveSyncMode.DEFAULT_INTERVAL_MINUTES)
        )
        val detectionMode = MessageDetectionMode.fromPref(
            settings.optString("messageDetectionMode", MessageDetectionMode.BATTERY_SAVER.prefValue)
        )
        val detectionInterval = MessageDetectionMode.normalizeIntervalMinutes(
            settings.optInt("messageDetectionIntervalMinutes", MessageDetectionMode.DEFAULT_INTERVAL_MINUTES)
        )
        val appThemeMode = AppThemeMode.fromPref(settings.optString("appThemeMode", AppThemeMode.SYSTEM.prefValue))
        val parsedAccentPreset = AppAccentPreset.fromPref(settings.optString("appAccentPreset", AppAccentPreset.DEFAULT.prefValue))
        val legacyBwOutlines = settings.optBoolean("bwOutlines", false)
        val appAccentPreset = if (parsedAccentPreset == AppAccentPreset.DEFAULT && legacyBwOutlines) {
            AppAccentPreset.WHATSAPP
        } else {
            parsedAccentPreset
        }
        val pureBlackOled = settings.optBoolean("pureBlackOled", false)
        val syncThemeToDrive = settings.optBoolean("syncThemeToDrive", true)
        val customAccentHex = AppearanceConfig.normalizeCustomAccentHex(settings.optString("customAccentHex", ""))
        val customBackgroundHex = AppearanceConfig.normalizeCustomAccentHex(settings.optString("customBackgroundHex", ""))
        val customCardHex = AppearanceConfig.normalizeCustomAccentHex(settings.optString("customCardHex", ""))
        val customTextHex = AppearanceConfig.normalizeCustomAccentHex(settings.optString("customTextHex", ""))
        val appDensity = AppDensity.fromPref(settings.optString("appDensity", AppDensity.COMFORTABLE.prefValue))
        val appFontScale = AppFontScale.fromPref(settings.optString("appFontScale", AppFontScale.NORMAL.prefValue))
        val appBubbleStyle = AppBubbleStyle.fromPref(settings.optString("appBubbleStyle", AppBubbleStyle.ROUNDED.prefValue))
        val appTimeFormat = AppTimeFormat.fromPref(settings.optString("appTimeFormat", AppTimeFormat.HOUR_24.prefValue))
        val appDateFormat = AppDateFormat.fromPref(settings.optString("appDateFormat", AppDateFormat.DMY.prefValue))
        val showMediaPreviews = settings.optBoolean("showMediaPreviews", true)
        val showLinkPreviews = settings.optBoolean("showLinkPreviews", true)
        val customArchiveTitle = AppearanceConfig.sanitizeArchiveTitle(settings.optString("customArchiveTitle", ""))

        val trackedGroups = mutableListOf<TrackedGroupConfig>()
        val groupsArr = root.optJSONArray("trackedGroups")
        if (groupsArr != null) {
            for (i in 0 until groupsArr.length()) {
                val obj = groupsArr.optJSONObject(i) ?: continue
                val waTitle = obj.optString("whatsappTitle", "").trim()
                if (waTitle.isBlank()) continue
                val displayName = obj.optString("displayName", waTitle).trim().ifBlank { waTitle }
                val folderName = obj.optString("folderName", waTitle).trim().ifBlank { waTitle }
                val pinObj = obj.optJSONObject("pinnedMessage")
                val pinned = pinObj?.let { p ->
                    val txt = p.optString("messageText", "").trim()
                    if (txt.isBlank()) null else PinnedMessageInfo(
                        messageText = txt,
                        senderName = p.optString("senderName", "").trim().takeIf { it.isNotBlank() },
                        updatedAtMs = p.optLong("updatedAtMs", System.currentTimeMillis())
                    )
                }
                trackedGroups.add(
                    TrackedGroupConfig(
                        whatsappTitle = waTitle,
                        displayName = displayName,
                        folderName = folderName,
                        orderIndex = obj.optInt("orderIndex", i),
                        driveLink = obj.optString("driveLink", "").trim(),
                        pinnedMessage = pinned,
                        alwaysAutoSyncImmediate = obj.optBoolean("alwaysAutoSyncImmediate", false),
                        syncEnabled = obj.optBoolean("syncEnabled", true),
                        avatarDataUri = obj.optString("avatarDataUri", "").trim()
                            .takeIf { it.startsWith("data:image/") && it.length <= com.veltz_org.wadrivesync.data.media.MediaSyncHelper.MAX_GROUP_AVATAR_DATA_URI_LENGTH },
                        avatarUpdatedAtMs = obj.optLong("avatarUpdatedAtMs", 0L).coerceAtLeast(0L),
                        lastIconHash = obj.optString("lastIconHash", "").trim().takeIf { it.isNotBlank() },
                        isIncognito = obj.optBoolean("isIncognito", false),
                        obfuscateFolderName = obj.optBoolean("obfuscateFolderName", false),
                        filters = parseGroupFiltersJson(obj.optJSONObject("filters")),
                        customAccentHex = AppearanceConfig.normalizeCustomAccentHex(obj.optString("customAccentHex", "")),
                        mentionAlertEnabled = obj.optBoolean("mentionAlertEnabled", false),
                        initialHistoryScannedAtMs = obj.optLong("initialHistoryScannedAtMs", 0L).coerceAtLeast(0L),
                        chatJid = obj.optString("chatJid", "").trim().takeIf { it.isNotBlank() }
                    )
                )
            }
        }

        val messagesByGroup = LinkedHashMap<String, List<CapturedMessage>>()
        val messagesObj = root.optJSONObject("messagesByGroup")
        if (messagesObj != null) {
            val keys = messagesObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val arr = messagesObj.optJSONArray(key) ?: continue
                val list = mutableListOf<CapturedMessage>()
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val atts = mutableListOf<MediaAttachment>()
                    val attArr = item.optJSONArray("attachments")
                    if (attArr != null) {
                        for (j in 0 until attArr.length()) {
                            val aObj = attArr.optJSONObject(j) ?: continue
                            val cat = MediaCategory.fromFolderName(aObj.optString("category", ""))
                                ?: MediaCategory.DOCUMENTS
                            val relPath = aObj.optString("relativePath", "").trim()
                            val fName = aObj.optString("fileName", "").trim()
                            if (relPath.isBlank() || fName.isBlank()) continue
                            atts.add(
                                MediaAttachment(
                                    category = cat,
                                    relativePath = relPath,
                                    mimeType = aObj.optString("mimeType", "").takeIf { it.isNotBlank() },
                                    fileName = fName,
                                    thumbnailDataUri = aObj.optString("thumbnailDataUri", "").takeIf { it.isNotBlank() },
                                    driveFileId = aObj.optString("driveFileId", "").takeIf { it.isNotBlank() }
                                )
                            )
                        }
                    }
                    val deletedAt = if (item.has("deletedAt") && !item.isNull("deletedAt")) {
                        item.optLong("deletedAt").takeIf { it > 0L }
                    } else {
                        null
                    }
                    val mentionsList = mutableListOf<String>()
                    val mentionsArr = item.optJSONArray("mentions")
                    if (mentionsArr != null) {
                        for (mIdx in 0 until mentionsArr.length()) {
                            val mVal = mentionsArr.optString(mIdx, "").trim()
                            if (mVal.isNotBlank()) mentionsList.add(mVal)
                        }
                    }
                    list.add(
                        CapturedMessage(
                            id = item.optString("id", "backup_${key}_$i"),
                            groupName = item.optString("groupName", key),
                            senderName = item.optString("senderName", ""),
                            messageText = item.optString("messageText", ""),
                            timestamp = item.optLong("timestamp", 0L),
                            sourcePackage = item.optString("sourcePackage", "com.whatsapp"),
                            isFromSelf = item.optBoolean("isFromSelf", false),
                            attachments = atts,
                            replyToSender = item.optString("replyToSender", "").takeIf { it.isNotBlank() },
                            replyToText = item.optString("replyToText", "").takeIf { it.isNotBlank() },
                            reactions = item.optString("reactions", "").takeIf { it.isNotBlank() },
                            isEdited = item.optBoolean("isEdited", false),
                            isDeleted = item.optBoolean("isDeleted", false),
                            deletedAt = deletedAt,
                            occurrenceOrdinal = item.optInt("occurrenceOrdinal", 1).coerceAtLeast(1),
                            mentions = mentionsList.distinct(),
                            waMessageId = item.optString("waMessageId", "").trim().takeIf { it.isNotBlank() }
                        )
                    )
                }
                messagesByGroup[key] = list
            }
        }

        val pendingDocuments = mutableListOf<PendingDocumentRecord>()
        val pendingArr = root.optJSONArray("pendingDocuments")
        if (pendingArr != null) {
            for (i in 0 until pendingArr.length()) {
                val dObj = pendingArr.optJSONObject(i) ?: continue
                val msgId = dObj.optString("messageId", "").trim()
                val gName = dObj.optString("groupName", "").trim()
                val fName = dObj.optString("fileName", "").trim()
                if (msgId.isBlank() || gName.isBlank() || fName.isBlank()) continue
                pendingDocuments.add(
                    PendingDocumentRecord(
                        messageId = msgId,
                        groupName = gName,
                        fileName = fName,
                        extension = dObj.optString("extension", ""),
                        metadataText = dObj.optString("metadataText", "").takeIf { it.isNotBlank() },
                        timestamp = dObj.optLong("timestamp", 0L),
                        isFromSelf = dObj.optBoolean("isFromSelf", false)
                    )
                )
            }
        }

        return FullBackupPayload(
            schemaVersion = schemaVersion,
            backupType = backupType,
            exportedAtMs = root.optLong("exportedAtMs", System.currentTimeMillis()),
            appVersionName = root.optString("appVersionName", ""),
            sourceAppId = root.optString("sourceAppId", "").trim(),
            driveSyncMode = driveSyncMode,
            driveSyncIntervalMinutes = driveSyncInterval,
            messageDetectionMode = detectionMode,
            messageDetectionIntervalMinutes = detectionInterval,
            preferInAppViewer = settings.optBoolean("preferInAppViewer", true),
            appThemeMode = appThemeMode,
            appAccentPreset = appAccentPreset,
            pureBlackOled = pureBlackOled,
            syncThemeToDrive = syncThemeToDrive,
            customAccentHex = customAccentHex,
            customBackgroundHex = customBackgroundHex,
            customCardHex = customCardHex,
            customTextHex = customTextHex,
            appDensity = appDensity,
            appFontScale = appFontScale,
            appBubbleStyle = appBubbleStyle,
            appTimeFormat = appTimeFormat,
            appDateFormat = appDateFormat,
            showMediaPreviews = showMediaPreviews,
            showLinkPreviews = showLinkPreviews,
            customArchiveTitle = customArchiveTitle,
            webAppUrl = settings.optString("webAppUrl", "").trim(),
            githubToken = settings.optString("githubToken", "").trim(),
            isSetupCompleted = settings.optBoolean("isSetupCompleted", true),
            selectedFolderName = settings.optString("selectedFolderName", "").takeIf { it.isNotBlank() },
            driveSubfolderName = settings.optString("driveSubfolderName", "").takeIf { it.isNotBlank() },
            driveTreeUri = settings.optString("driveTreeUri", "").takeIf { it.isNotBlank() },
            recentObservedChatTitles = recentTitles,
            cachedDriveUrlsJson = settings.optString("cachedDriveUrlsJson", "").takeIf { it.isNotBlank() },
            cachedFileHashesJson = settings.optString("cachedFileHashesJson", "").takeIf { it.isNotBlank() },
            trackedGroups = trackedGroups.sortedBy { it.orderIndex },
            messagesByGroup = messagesByGroup,
            pendingDocuments = pendingDocuments
        )
    }
}

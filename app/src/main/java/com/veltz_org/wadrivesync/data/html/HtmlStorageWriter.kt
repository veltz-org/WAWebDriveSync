package com.veltz_org.wadrivesync.data.html

import android.content.Context
import android.os.Environment
import com.veltz_org.wadrivesync.data.backup.FullBackupManager
import com.veltz_org.wadrivesync.data.media.MediaSyncHelper
import com.veltz_org.wadrivesync.data.model.AppearanceConfig
import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.data.model.GroupFilterConfig
import com.veltz_org.wadrivesync.data.model.MediaAttachment
import com.veltz_org.wadrivesync.data.model.MediaCategory
import com.veltz_org.wadrivesync.data.model.PinnedMessageInfo
import com.veltz_org.wadrivesync.data.model.TrackedGroupConfig
import com.veltz_org.wadrivesync.data.model.TrackedGroupSummary
import com.veltz_org.wadrivesync.data.model.countMessagesForLocalDate
import com.veltz_org.wadrivesync.service.MessageDeduplicator
import com.veltz_org.wadrivesync.updater.AppUpdater
import com.veltz_org.wadrivesync.util.PermissionHelper
import java.io.File
import java.nio.charset.StandardCharsets
import org.json.JSONArray
import org.json.JSONObject

class HtmlStorageWriter(private val context: Context) {

    @Volatile
    var groupConfigProvider: ((String) -> TrackedGroupConfig?)? = null

    private fun resolveIncognito(groupName: String, explicit: Map<String, Boolean>): Boolean =
        explicit[groupName] ?: (groupConfigProvider?.invoke(groupName)?.isIncognito == true)

    private fun resolveFilters(groupName: String, explicit: Map<String, GroupFilterConfig>): GroupFilterConfig =
        explicit[groupName] ?: (groupConfigProvider?.invoke(groupName)?.filters ?: GroupFilterConfig.NONE)

    private fun resolveAccentHex(groupName: String, explicit: Map<String, String?>): String? =
        if (explicit.containsKey(groupName)) explicit[groupName] else groupConfigProvider?.invoke(groupName)?.customAccentHex

    companion object {
        const val APP_FOLDER_NAME = "WADriveSync"
        const val DISPLAY_RELATIVE_PATH = "App-Private Encrypted Storage"
        const val INDEX_FILE_NAME = "index.html"
        const val MESSAGES_FILE_NAME = "messages.html"
        const val TRACKED_GROUPS_FILE_NAME = "tracked_groups.json"
        const val PENDING_EVENTS_FILE_NAME = "pending_events.jsonl"
        const val GROUP_ICONS_FOLDER_NAME = "Group Icons"
        const val AVATAR_CACHE_DIR_NAME = ".avatar_cache"
        private val ICON_TIMESTAMP_FORMAT = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")

        internal fun filterPendingEventLines(
            rawLines: Sequence<String>,
            messageId: String? = null,
            groupMatcher: ((String) -> Boolean)? = null
        ): Pair<List<String>, Boolean> {
            val keptLines = ArrayList<String>()
            var removedAny = false
            for (rawLine in rawLines) {
                val trimmed = rawLine.trim()
                if (trimmed.isBlank()) continue
                val obj = runCatching { JSONObject(trimmed) }.getOrNull()
                if (obj == null) {
                    keptLines.add(trimmed)
                    continue
                }
                val id = obj.optString("id", "").trim()
                val grp = obj.optString("groupName", "").trim()
                val matchesId = !messageId.isNullOrBlank() && id == messageId
                val matchesGroup = groupMatcher != null && grp.isNotBlank() && groupMatcher(grp)
                if (matchesId || matchesGroup) {
                    removedAny = true
                } else {
                    keptLines.add(trimmed)
                }
            }
            return keptLines to removedAny
        }
    }

    fun getRootDirectory(): File {
        return com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.getPrivateRootDir(context)
    }

    private fun getPrivateStorageRootDirectory(): File =
        com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.getPrivateRootDir(context)

    fun getIndexFile(): File {
        return File(getRootDirectory(), INDEX_FILE_NAME)
    }

    fun getGroupDirectory(groupName: String, customFolderName: String? = null): File {
        val folderName = customFolderName?.takeIf { it.isNotBlank() }
            ?: HtmlGenerator.sanitizeFolderName(groupName)
        return File(getRootDirectory(), folderName)
    }

    fun getGroupMessagesFile(groupName: String, customFolderName: String? = null): File {
        return File(getGroupDirectory(groupName, customFolderName), MESSAGES_FILE_NAME)
    }

    fun ensureGroupMediaDirectories(groupName: String, customFolderName: String? = null): File {
        val groupDir = getGroupDirectory(groupName, customFolderName)
        if (!groupDir.exists()) {
            groupDir.mkdirs()
        }
        for (folderName in MediaCategory.ALL_FOLDER_NAMES) {
            val subDir = File(groupDir, folderName)
            if (!subDir.exists()) {
                subDir.mkdirs()
            }
        }
        com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.ensureGroupNoMediaMarkers(groupDir)
        return groupDir
    }

    fun saveTimestampedGroupIconFile(
        groupName: String,
        customFolderName: String? = null,
        jpegBytes: ByteArray,
        timestampMs: Long = System.currentTimeMillis()
    ): File? {
        // Group icon Drive/local image sync is disabled to save battery;
        // index.html and the Android app render crisp circular letter/initial avatars directly.
        return null
    }

    fun deleteGroupDirectory(groupName: String, customFolderName: String? = null): Boolean {
        val groupDir = getGroupDirectory(groupName, customFolderName)
        if (!groupDir.exists()) return true
        return runCatching {
            groupDir.deleteRecursively()
        }.getOrDefault(false)
    }

    fun clearGroupHistoryFiles(groupName: String, customFolderName: String? = null): Boolean {
        val groupDir = getGroupDirectory(groupName, customFolderName)
        if (!groupDir.exists()) return true
        return runCatching {
            for (folderName in MediaCategory.ALL_FOLDER_NAMES) {
                val subDir = File(groupDir, folderName)
                if (subDir.exists()) {
                    subDir.deleteRecursively()
                }
                subDir.mkdirs()
            }
            true
        }.getOrDefault(false)
    }

    fun writeAllHtml(
        trackedGroups: List<String>,
        messagesByGroup: Map<String, List<CapturedMessage>>,
        displayNamesByGroup: Map<String, String> = emptyMap(),
        folderNamesByGroup: Map<String, String> = emptyMap(),
        driveLinksByGroup: Map<String, String> = emptyMap(),
        skipUncachedThumbnails: Boolean = false,
        pinnedMessagesByGroup: Map<String, PinnedMessageInfo> = emptyMap(),
        avatarDataUrisByGroup: Map<String, String> = emptyMap(),
        incognitoByGroup: Map<String, Boolean> = emptyMap(),
        filtersByGroup: Map<String, GroupFilterConfig> = emptyMap(),
        accentHexByGroup: Map<String, String?> = emptyMap()
    ): Boolean {
        return runCatching {
            val themeColors = HtmlThemeColors.fromContext(context)
            val localProvider = buildLocalImageDataUriProvider(skipUncachedThumbnails = skipUncachedThumbnails)
            if (!writeIndexHtmlWithProvider(
                    trackedGroups = trackedGroups,
                    messagesByGroup = messagesByGroup,
                    displayNamesByGroup = displayNamesByGroup,
                    folderNamesByGroup = folderNamesByGroup,
                    driveLinksByGroup = driveLinksByGroup,
                    themeColors = themeColors,
                    localProvider = localProvider,
                    avatarDataUrisByGroup = avatarDataUrisByGroup,
                    incognitoByGroup = incognitoByGroup,
                    filtersByGroup = filtersByGroup,
                    accentHexByGroup = accentHexByGroup
                )
            ) {
                return false
            }

            for (groupName in trackedGroups) {
                val folderName = folderNamesByGroup[groupName]?.takeIf { it.isNotBlank() }
                    ?: HtmlGenerator.sanitizeFolderName(groupName)
                val displayName = displayNamesByGroup[groupName]?.takeIf { it.isNotBlank() } ?: groupName
                val groupDir = ensureGroupMediaDirectories(groupName, folderName)
                val messages = messagesByGroup[groupName].orEmpty()
                val groupTheme = themeColors.withGroupAccent(resolveAccentHex(groupName, accentHexByGroup))
                val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
                    groupName = displayName,
                    messages = messages,
                    themeColors = groupTheme,
                    groupFolderName = folderName,
                    imageDataUriProvider = localProvider,
                    pinnedMessage = pinnedMessagesByGroup[groupName],
                    groupFilters = resolveFilters(groupName, filtersByGroup),
                    isIncognito = resolveIncognito(groupName, incognitoByGroup)
                )
                writeUtf8File(File(groupDir, MESSAGES_FILE_NAME), groupHtml)
            }
            true
        }.getOrDefault(false)
    }

    fun writeIndexHtml(
        trackedGroups: List<String>,
        messagesByGroup: Map<String, List<CapturedMessage>>,
        displayNamesByGroup: Map<String, String> = emptyMap(),
        folderNamesByGroup: Map<String, String> = emptyMap(),
        driveLinksByGroup: Map<String, String> = emptyMap(),
        skipUncachedThumbnails: Boolean = false,
        avatarDataUrisByGroup: Map<String, String> = emptyMap(),
        incognitoByGroup: Map<String, Boolean> = emptyMap(),
        filtersByGroup: Map<String, GroupFilterConfig> = emptyMap(),
        accentHexByGroup: Map<String, String?> = emptyMap()
    ): Boolean {
        return runCatching {
            writeIndexHtmlWithProvider(
                trackedGroups = trackedGroups,
                messagesByGroup = messagesByGroup,
                displayNamesByGroup = displayNamesByGroup,
                folderNamesByGroup = folderNamesByGroup,
                driveLinksByGroup = driveLinksByGroup,
                themeColors = HtmlThemeColors.fromContext(context),
                localProvider = buildLocalImageDataUriProvider(skipUncachedThumbnails = skipUncachedThumbnails),
                avatarDataUrisByGroup = avatarDataUrisByGroup,
                incognitoByGroup = incognitoByGroup,
                filtersByGroup = filtersByGroup,
                accentHexByGroup = accentHexByGroup
            )
        }.getOrDefault(false)
    }

    fun writeGroupAndIndexHtml(
        groupName: String,
        trackedGroups: List<String>,
        messagesByGroup: Map<String, List<CapturedMessage>>,
        displayNamesByGroup: Map<String, String> = emptyMap(),
        folderNamesByGroup: Map<String, String> = emptyMap(),
        driveLinksByGroup: Map<String, String> = emptyMap(),
        skipUncachedThumbnails: Boolean = false,
        pinnedMessage: PinnedMessageInfo? = null,
        avatarDataUrisByGroup: Map<String, String> = emptyMap(),
        incognitoByGroup: Map<String, Boolean> = emptyMap(),
        filtersByGroup: Map<String, GroupFilterConfig> = emptyMap(),
        accentHexByGroup: Map<String, String?> = emptyMap()
    ): Boolean {
        return writeGroupsAndIndexHtml(
            groupNames = listOf(groupName),
            trackedGroups = trackedGroups,
            messagesByGroup = messagesByGroup,
            displayNamesByGroup = displayNamesByGroup,
            folderNamesByGroup = folderNamesByGroup,
            driveLinksByGroup = driveLinksByGroup,
            skipUncachedThumbnails = skipUncachedThumbnails,
            pinnedMessagesByGroup = pinnedMessage?.let { mapOf(groupName to it) }.orEmpty(),
            avatarDataUrisByGroup = avatarDataUrisByGroup,
            incognitoByGroup = incognitoByGroup,
            filtersByGroup = filtersByGroup,
            accentHexByGroup = accentHexByGroup
        )
    }

    /**
     * Batches HTML generation for one or more dirty groups and writes index.html only ONCE at the end.
     */
    fun writeGroupsAndIndexHtml(
        groupNames: Collection<String>,
        trackedGroups: List<String>,
        messagesByGroup: Map<String, List<CapturedMessage>>,
        displayNamesByGroup: Map<String, String> = emptyMap(),
        folderNamesByGroup: Map<String, String> = emptyMap(),
        driveLinksByGroup: Map<String, String> = emptyMap(),
        skipUncachedThumbnails: Boolean = false,
        pinnedMessagesByGroup: Map<String, PinnedMessageInfo> = emptyMap(),
        avatarDataUrisByGroup: Map<String, String> = emptyMap(),
        incognitoByGroup: Map<String, Boolean> = emptyMap(),
        filtersByGroup: Map<String, GroupFilterConfig> = emptyMap(),
        accentHexByGroup: Map<String, String?> = emptyMap()
    ): Boolean {
        return runCatching {
            val rootDir = getRootDirectory()
            if (!rootDir.exists() && !rootDir.mkdirs()) {
                return false
            }

            val themeColors = HtmlThemeColors.fromContext(context)
            val localProvider = buildLocalImageDataUriProvider(skipUncachedThumbnails = skipUncachedThumbnails)
            for (groupName in groupNames.distinct()) {
                val targetFolderName = folderNamesByGroup[groupName]?.takeIf { it.isNotBlank() }
                    ?: HtmlGenerator.sanitizeFolderName(groupName)
                val targetDisplayName = displayNamesByGroup[groupName]?.takeIf { it.isNotBlank() } ?: groupName
                val groupDir = ensureGroupMediaDirectories(groupName, targetFolderName)
                val groupMessages = messagesByGroup[groupName].orEmpty()
                val groupTheme = themeColors.withGroupAccent(resolveAccentHex(groupName, accentHexByGroup))
                val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
                    groupName = targetDisplayName,
                    messages = groupMessages,
                    themeColors = groupTheme,
                    groupFolderName = targetFolderName,
                    imageDataUriProvider = localProvider,
                    pinnedMessage = pinnedMessagesByGroup[groupName],
                    groupFilters = resolveFilters(groupName, filtersByGroup),
                    isIncognito = resolveIncognito(groupName, incognitoByGroup)
                )
                writeUtf8File(File(groupDir, MESSAGES_FILE_NAME), groupHtml)
            }

            writeIndexHtmlWithProvider(
                trackedGroups = trackedGroups,
                messagesByGroup = messagesByGroup,
                displayNamesByGroup = displayNamesByGroup,
                folderNamesByGroup = folderNamesByGroup,
                driveLinksByGroup = driveLinksByGroup,
                themeColors = themeColors,
                localProvider = localProvider,
                avatarDataUrisByGroup = avatarDataUrisByGroup,
                incognitoByGroup = incognitoByGroup,
                filtersByGroup = filtersByGroup,
                accentHexByGroup = accentHexByGroup
            )
        }.getOrDefault(false)
    }

    fun writeIndexOnlyHtml(
        trackedGroups: List<String>,
        messagesByGroup: Map<String, List<CapturedMessage>>,
        displayNamesByGroup: Map<String, String> = emptyMap(),
        folderNamesByGroup: Map<String, String> = emptyMap(),
        driveLinksByGroup: Map<String, String> = emptyMap(),
        skipUncachedThumbnails: Boolean = true,
        avatarDataUrisByGroup: Map<String, String> = emptyMap(),
        incognitoByGroup: Map<String, Boolean> = emptyMap(),
        filtersByGroup: Map<String, GroupFilterConfig> = emptyMap(),
        accentHexByGroup: Map<String, String?> = emptyMap()
    ): Boolean {
        return runCatching {
            val themeColors = HtmlThemeColors.fromContext(context)
            val localProvider = buildLocalImageDataUriProvider(skipUncachedThumbnails = skipUncachedThumbnails)
            writeIndexHtmlWithProvider(
                trackedGroups = trackedGroups,
                messagesByGroup = messagesByGroup,
                displayNamesByGroup = displayNamesByGroup,
                folderNamesByGroup = folderNamesByGroup,
                driveLinksByGroup = driveLinksByGroup,
                themeColors = themeColors,
                localProvider = localProvider,
                avatarDataUrisByGroup = avatarDataUrisByGroup,
                incognitoByGroup = incognitoByGroup,
                filtersByGroup = filtersByGroup,
                accentHexByGroup = accentHexByGroup
            )
        }.getOrDefault(false)
    }

    private fun writeIndexHtmlWithProvider(
        trackedGroups: List<String>,
        messagesByGroup: Map<String, List<CapturedMessage>>,
        displayNamesByGroup: Map<String, String>,
        folderNamesByGroup: Map<String, String>,
        driveLinksByGroup: Map<String, String>,
        themeColors: HtmlThemeColors,
        localProvider: (String, MediaAttachment) -> String?,
        avatarDataUrisByGroup: Map<String, String> = emptyMap(),
        incognitoByGroup: Map<String, Boolean> = emptyMap(),
        filtersByGroup: Map<String, GroupFilterConfig> = emptyMap(),
        accentHexByGroup: Map<String, String?> = emptyMap()
    ): Boolean {
        val rootDir = getRootDirectory()
        if (!rootDir.exists() && !rootDir.mkdirs()) {
            return false
        }
        val zoneId = java.time.ZoneId.systemDefault()
        val today = java.time.LocalDate.now(zoneId)
        val summaries = trackedGroups.mapIndexed { idx, groupName ->
            val groupFilters = resolveFilters(groupName, filtersByGroup)
            val messages = MessageDeduplicator.deduplicateStoredMessages(
                HtmlGenerator.applyGroupFilters(messagesByGroup[groupName].orEmpty(), groupFilters)
                    .filterNot(HtmlGenerator::shouldExcludeMessage),
                zoneId = zoneId
            )
            val displayName = displayNamesByGroup[groupName]?.takeIf { it.isNotBlank() } ?: groupName
            val folderName = folderNamesByGroup[groupName]?.takeIf { it.isNotBlank() }
                ?: HtmlGenerator.sanitizeFolderName(groupName)
            TrackedGroupSummary(
                name = displayName,
                folderName = folderName,
                messageCount = messages.size,
                lastMessage = messages.lastOrNull(),
                whatsappTitle = groupName,
                displayName = displayName,
                orderIndex = idx,
                driveLink = driveLinksByGroup[groupName]?.trim().orEmpty(),
                todayMessageCount = countMessagesForLocalDate(messages, zoneId = zoneId, targetDate = today),
                avatarDataUri = avatarDataUrisByGroup[groupName]?.takeIf { it.isNotBlank() },
                isIncognito = resolveIncognito(groupName, incognitoByGroup),
                filters = groupFilters,
                customAccentHex = AppearanceConfig.normalizeCustomAccentHex(resolveAccentHex(groupName, accentHexByGroup))
            )
        }
        val indexHtml = HtmlGenerator.generateIndexHtml(
            groups = summaries,
            messagesByGroup = messagesByGroup,
            themeColors = themeColors,
            imageDataUriProvider = localProvider
        )
        writeUtf8File(getIndexFile(), indexHtml)
        return true
    }

    private fun buildLocalImageDataUriProvider(
        skipUncachedThumbnails: Boolean = false
    ): (String, MediaAttachment) -> String? {
        val cache = HashMap<String, String?>()
        return { groupFolderName, attachment ->
            attachment.thumbnailDataUri?.takeIf { it.isNotBlank() && it.length <= 22_000 } ?: run {
                val imgFile = File(getGroupDirectory(groupFolderName, groupFolderName), attachment.relativePath)
                cache.getOrPut(imgFile.absolutePath) {
                    MediaSyncHelper.encodeCompressedJpegDataUriCached(
                        context = context,
                        file = imgFile,
                        allowEncodeIfMissing = !skipUncachedThumbnails
                    )
                }
            }
        }
    }

    fun getTrackedGroupsFile(): File {
        return File(getRootDirectory(), TRACKED_GROUPS_FILE_NAME)
    }

    fun saveTrackedGroupsJson(
        groups: List<String>,
        githubToken: String? = null,
        groupConfigs: List<TrackedGroupConfig> = emptyList(),
        webAppUrl: String? = null
    ): Boolean {
        return runCatching {
            val rootDir = getRootDirectory()
            if (!rootDir.exists() && !rootDir.mkdirs()) {
                return false
            }
            val file = getTrackedGroupsFile()
            val existingRoot = if (file.exists() && (githubToken == null || webAppUrl == null)) {
                runCatching {
                    val decrypted = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.readEncryptedText(file)
                    decrypted?.let { JSONObject(it) }
                }.getOrNull()
            } else {
                null
            }
            val existingToken = if (githubToken == null) {
                existingRoot?.optString("githubToken", "").orEmpty()
            } else {
                githubToken
            }
            val existingWebAppUrl = if (webAppUrl == null) {
                existingRoot?.optString("webAppUrl", "").orEmpty()
            } else {
                webAppUrl
            }
            val array = JSONArray()
            groups.forEach { array.put(it) }
            val json = JSONObject().put("trackedGroups", array)
            if (groupConfigs.isNotEmpty()) {
                val configsArray = JSONArray()
                for ((idx, cfg) in groupConfigs.withIndex()) {
                    configsArray.put(
                        JSONObject()
                            .put("whatsappTitle", cfg.whatsappTitle)
                            .put("displayName", cfg.displayName)
                            .put("folderName", cfg.folderName)
                            .put("orderIndex", cfg.orderIndex.takeIf { it >= 0 } ?: idx)
                            .put("driveLink", cfg.driveLink)
                            .put("alwaysAutoSyncImmediate", cfg.alwaysAutoSyncImmediate)
                            .put("syncEnabled", cfg.syncEnabled)
                            .put("isIncognito", cfg.isIncognito)
                            .put("obfuscateFolderName", cfg.obfuscateFolderName)
                            .put("mentionAlertEnabled", cfg.mentionAlertEnabled)
                            .put("initialHistoryScannedAtMs", cfg.initialHistoryScannedAtMs)
                            .apply {
                                if (cfg.filters.hasActiveFilters) {
                                    put("filters", FullBackupManager.serializeGroupFiltersJson(cfg.filters))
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
                            }
                    )
                }
                json.put("groupConfigs", configsArray)
            }
            val normalizedSaveToken = AppUpdater.normalizeGithubToken(existingToken) ?: existingToken.trim()
            if (normalizedSaveToken.isNotBlank()) {
                json.put("githubToken", normalizedSaveToken)
            }
            if (existingWebAppUrl.isNotBlank()) {
                json.put("webAppUrl", existingWebAppUrl.trim())
            }
            writeUtf8File(file, json.toString(2))
            true
        }.getOrDefault(false)
    }

    fun loadPersistedWebAppUrlFromDocuments(): String? {
        val file = File(getPrivateStorageRootDirectory(), TRACKED_GROUPS_FILE_NAME)
        if (!file.exists()) return null
        return runCatching {
            val text = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.readEncryptedText(file)
                ?: return null
            val root = JSONObject(text)
            root.optString("webAppUrl", "").trim().takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    fun loadTrackedGroupsJson(): List<String> = loadPersistedConfigFromDocuments().first

    fun loadPersistedConfigFromDocuments(): Pair<List<String>, String?> {
        val (configs, token) = loadPersistedGroupConfigsFromDocuments()
        return configs.map { it.whatsappTitle } to token
    }

    fun loadPersistedGroupConfigsFromDocuments(): Pair<List<TrackedGroupConfig>, String?> {
        val file = File(getPrivateStorageRootDirectory(), TRACKED_GROUPS_FILE_NAME)
        if (!file.exists()) return emptyList<TrackedGroupConfig>() to null
        return runCatching {
            val text = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.readEncryptedText(file)
                ?: return emptyList<TrackedGroupConfig>() to null
            val root = JSONObject(text)
            val configsByTitle = linkedMapOf<String, TrackedGroupConfig>()
            val configsArray = root.optJSONArray("groupConfigs")
            if (configsArray != null) {
                for (i in 0 until configsArray.length()) {
                    val obj = configsArray.optJSONObject(i) ?: continue
                    val waTitle = obj.optString("whatsappTitle", "").trim()
                    if (waTitle.isBlank()) continue
                    val displayName = obj.optString("displayName", waTitle).trim().ifBlank { waTitle }
                    val folderName = obj.optString("folderName", "").trim()
                        .ifBlank { HtmlGenerator.sanitizeFolderName(waTitle) }
                    val orderIdx = obj.optInt("orderIndex", i)
                    val driveLink = obj.optString("driveLink", "").trim()
                    val alwaysImmediate = obj.optBoolean("alwaysAutoSyncImmediate", false)
                    val syncEnabled = obj.optBoolean("syncEnabled", true)
                    val isIncognito = obj.optBoolean("isIncognito", false)
                    val obfuscateFolderName = obj.optBoolean("obfuscateFolderName", false)
                    val mentionAlertEnabled = obj.optBoolean("mentionAlertEnabled", false)
                    val initialHistoryScannedAtMs = obj.optLong("initialHistoryScannedAtMs", 0L).coerceAtLeast(0L)
                    val filters = FullBackupManager.parseGroupFiltersJson(obj.optJSONObject("filters"))
                    val customAccentHex = AppearanceConfig.normalizeCustomAccentHex(obj.optString("customAccentHex", ""))
                    val avatarUri = obj.optString("avatarDataUri", "").trim()
                        .takeIf { it.startsWith("data:image/") && it.length <= MediaSyncHelper.MAX_GROUP_AVATAR_DATA_URI_LENGTH }
                    val avatarUpdatedAt = obj.optLong("avatarUpdatedAtMs", 0L).coerceAtLeast(0L)
                    val lastIconHash = obj.optString("lastIconHash", "").trim()
                        .takeIf { it.isNotBlank() }
                        ?: MediaSyncHelper.computeDataUriIconHash(avatarUri)
                    configsByTitle[waTitle] = TrackedGroupConfig(
                        whatsappTitle = waTitle,
                        displayName = displayName,
                        folderName = folderName,
                        orderIndex = orderIdx,
                        driveLink = driveLink,
                        alwaysAutoSyncImmediate = alwaysImmediate,
                        syncEnabled = syncEnabled,
                        avatarDataUri = avatarUri,
                        avatarUpdatedAtMs = avatarUpdatedAt,
                        lastIconHash = lastIconHash,
                        isIncognito = isIncognito,
                        obfuscateFolderName = obfuscateFolderName,
                        filters = filters,
                        mentionAlertEnabled = mentionAlertEnabled,
                        initialHistoryScannedAtMs = initialHistoryScannedAtMs,
                        customAccentHex = customAccentHex
                    )
                }
            }
            val array = root.optJSONArray("trackedGroups")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val name = array.optString(i).trim()
                    if (name.isNotBlank() && name !in configsByTitle) {
                        configsByTitle[name] = TrackedGroupConfig(
                            whatsappTitle = name,
                            displayName = name,
                            folderName = HtmlGenerator.sanitizeFolderName(name),
                            orderIndex = i
                        )
                    }
                }
            }
            val token = root.optString("githubToken", "").trim().takeIf { it.isNotBlank() }
            val orderedConfigs = configsByTitle.values.sortedWith(compareBy { it.orderIndex })
            orderedConfigs to token
        }.getOrDefault(emptyList<TrackedGroupConfig>() to null)
    }

    fun getPendingEventsFile(): File {
        return File(getRootDirectory(), PENDING_EVENTS_FILE_NAME)
    }

    /**
     * Ultra-lightweight O(1) append-only pending queue writer used by NotificationListenerService
     * on battery (<1ms per message, zero full-JSON rewrites, zero HTML generation).
     */
    fun appendPendingEvents(messages: List<CapturedMessage>): Boolean {
        if (messages.isEmpty()) return true
        return runCatching {
            val rootDir = getRootDirectory()
            if (!rootDir.exists() && !rootDir.mkdirs()) {
                return false
            }
            val file = getPendingEventsFile()
            val sb = StringBuilder(messages.size * 192)
            for (msg in messages) {
                val obj = JSONObject()
                    .put("id", msg.id)
                    .put("groupName", msg.groupName)
                    .put("senderName", msg.senderName)
                    .put("messageText", msg.messageText)
                    .put("timestamp", msg.timestamp)
                    .put("sourcePackage", msg.sourcePackage)
                    .put("isFromSelf", msg.isFromSelf)
                    .put("isDeleted", msg.isDeleted)
                    .put("isEdited", msg.isEdited)
                if (!msg.replyToSender.isNullOrBlank()) obj.put("replyToSender", msg.replyToSender)
                if (!msg.replyToText.isNullOrBlank()) obj.put("replyToText", msg.replyToText)
                if (!msg.reactions.isNullOrBlank()) obj.put("reactions", msg.reactions)
                if (msg.deletedAt != null) obj.put("deletedAt", msg.deletedAt)
                if (msg.occurrenceOrdinal != 1) obj.put("occurrenceOrdinal", msg.occurrenceOrdinal)
                if (msg.mentions.isNotEmpty()) {
                    val mArr = org.json.JSONArray()
                    msg.mentions.forEach { mArr.put(it) }
                    obj.put("mentions", mArr)
                }
                if (msg.attachments.isNotEmpty()) {
                    val attArr = JSONArray()
                    for (att in msg.attachments) {
                        val aObj = JSONObject()
                            .put("category", att.category.name)
                            .put("relativePath", att.relativePath)
                            .put("mimeType", att.mimeType)
                            .put("fileName", att.fileName)
                        if (!att.driveFileId.isNullOrBlank()) aObj.put("driveFileId", att.driveFileId)
                        attArr.put(aObj)
                    }
                    obj.put("attachments", attArr)
                }
                sb.append(obj.toString()).append('\n')
            }
            val encryptedLines = sb.toString().lines().filter { it.isNotBlank() }
            com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.appendEncryptedLines(file, encryptedLines)
            true
        }.getOrDefault(false)
    }

    fun readPendingEvents(): List<CapturedMessage> {
        val file = getPendingEventsFile()
        if (!file.exists() || !file.isFile || file.length() <= 0L) return emptyList()
        return runCatching {
            val out = ArrayList<CapturedMessage>()
            val lines = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.readEncryptedLines(file)
            for (rawLine in lines) {
                val trimmed = rawLine.trim()
                if (trimmed.isBlank()) continue
                val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: continue
                val id = obj.optString("id", "").trim()
                val groupName = obj.optString("groupName", "").trim()
                if (id.isBlank() || groupName.isBlank()) continue
                val reactions = obj.optString("reactions", "").trim().takeIf { it.isNotBlank() }
                val deletedAt = if (obj.has("deletedAt") && !obj.isNull("deletedAt")) obj.optLong("deletedAt") else null
                val occurrenceOrdinal = obj.optInt("occurrenceOrdinal", 1).coerceAtLeast(1)
                val mentionsList = mutableListOf<String>()
                val mArr = obj.optJSONArray("mentions")
                if (mArr != null) {
                    for (mi in 0 until mArr.length()) {
                        val mVal = mArr.optString(mi, "").trim()
                        if (mVal.isNotBlank()) mentionsList.add(mVal)
                    }
                }
                val attachments = mutableListOf<MediaAttachment>()
                obj.optJSONArray("attachments")?.let { aArr ->
                    for (i in 0 until aArr.length()) {
                        val aObj = aArr.optJSONObject(i) ?: continue
                        val rel = aObj.optString("relativePath", "").trim()
                        val fn = aObj.optString("fileName", "").trim()
                        if (rel.isBlank() || fn.isBlank()) continue
                        val cat = runCatching {
                            MediaCategory.valueOf(aObj.optString("category", MediaCategory.DOCUMENTS.name))
                        }.getOrDefault(MediaCategory.DOCUMENTS)
                        attachments.add(
                            MediaAttachment(
                                category = cat,
                                relativePath = rel,
                                mimeType = aObj.optString("mimeType", "application/octet-stream"),
                                fileName = fn,
                                driveFileId = aObj.optString("driveFileId", "").trim().takeIf { it.isNotBlank() }
                            )
                        )
                    }
                }
                out.add(
                    CapturedMessage(
                        id = id,
                        groupName = groupName,
                        senderName = obj.optString("senderName", groupName),
                        messageText = obj.optString("messageText", ""),
                        timestamp = obj.optLong("timestamp", 0L),
                        sourcePackage = obj.optString("sourcePackage", "com.whatsapp"),
                        isFromSelf = obj.optBoolean("isFromSelf", false),
                        attachments = attachments,
                        replyToSender = obj.optString("replyToSender", "").trim().takeIf { it.isNotBlank() },
                        replyToText = obj.optString("replyToText", "").trim().takeIf { it.isNotBlank() },
                        reactions = reactions,
                        isEdited = obj.optBoolean("isEdited", false),
                        isDeleted = obj.optBoolean("isDeleted", false),
                        deletedAt = deletedAt,
                        occurrenceOrdinal = occurrenceOrdinal,
                        mentions = mentionsList.distinct()
                    )
                )
            }
            out
        }.getOrDefault(emptyList())
    }

    fun clearPendingEvents() {
        runCatching {
            val file = getPendingEventsFile()
            if (file.exists()) {
                file.delete()
            }
        }
    }

    /**
     * Removes matching entries from pending_events.jsonl so deleted messages or cleared groups
     * can never be resurrected by a subsequent replay or app restart.
     */
    fun removePendingEvents(
        messageId: String? = null,
        groupMatcher: ((String) -> Boolean)? = null
    ): Boolean {
        if (messageId.isNullOrBlank() && groupMatcher == null) return false
        val file = getPendingEventsFile()
        if (!file.exists() || !file.isFile || file.length() <= 0L) return false
        return runCatching {
            val lines = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.readEncryptedLines(file)
            val (keptLines, removedAny) = filterPendingEventLines(
                lines.asSequence(),
                messageId = messageId,
                groupMatcher = groupMatcher
            )
            if (!removedAny) return@runCatching false
            file.delete()
            if (keptLines.isNotEmpty()) {
                com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.appendEncryptedLines(file, keptLines)
            }
            true
        }.getOrDefault(false)
    }

    /**
     * Group avatar bitmap caching is disabled to save battery and avoid distorted crops;
     * circular letter/initial avatars are rendered directly with zero disk I/O.
     */
    fun saveCachedGroupAvatarDataUri(folderName: String, dataUri: String): Boolean = false

    fun loadCachedGroupAvatarDataUri(folderName: String): String? = null

    private fun writeUtf8File(target: File, content: String) {
        val parent = target.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.ensureNoMediaMarker(parent)
        val bytes = content.toByteArray(StandardCharsets.UTF_8)
        if (target.exists() && target.isFile &&
            com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.isEncryptedFile(target)
        ) {
            val existing = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.readEncryptedBytes(target)
            if (existing != null && existing.contentEquals(bytes)) return
        }
        com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.writeEncryptedBytesAtomic(target, bytes)
    }
}

package com.veltz_org.wadrivesync.sync

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import com.veltz_org.wadrivesync.BuildConfig
import com.veltz_org.wadrivesync.data.html.HtmlGenerator
import com.veltz_org.wadrivesync.data.html.HtmlStorageWriter
import com.veltz_org.wadrivesync.data.html.HtmlThemeColors
import com.veltz_org.wadrivesync.data.media.MediaSyncHelper
import com.veltz_org.wadrivesync.data.model.AppearanceConfig
import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.data.model.GroupFilterConfig
import com.veltz_org.wadrivesync.data.model.MediaAttachment
import com.veltz_org.wadrivesync.data.model.MediaCategory
import com.veltz_org.wadrivesync.data.model.PinnedMessageInfo
import com.veltz_org.wadrivesync.data.model.TrackedGroupSummary
import com.veltz_org.wadrivesync.data.model.countMessagesForLocalDate
import com.veltz_org.wadrivesync.service.MessageDeduplicator
import com.veltz_org.wadrivesync.service.NotificationParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

object FolderSyncManager {

    private val MULTI_SPACE_REGEX = Regex("\\s+")
    private val DOC_PARAM_REGEX = Regex("""(?:^|[;&])doc=([^;&]+)""")
    private val JSON_OK_TRUE_REGEX = Regex(""""ok"\s*:\s*true\b""")
    private val JSON_STRING_PAIR_REGEX = Regex(""""((?:\\.|[^"\\])*)"\s*:\s*"((?:\\.|[^"\\])*)"""")
    private val LEGACY_PLAIN_TEXT_SCRIPT_REGEX = Regex(
        """^WADriveSync_Linker(?:\s*\(\d+\))?\.gs(?:\.txt)?$""",
        RegexOption.IGNORE_CASE
    )
    private val DISALLOWED_DRIVE_SYNC_EXT_REGEX = Regex(
        """\.gs(?:\.txt)?$""",
        RegexOption.IGNORE_CASE
    )
    private val LOCAL_ONLY_INTERNAL_FILES = setOf(
        HtmlStorageWriter.TRACKED_GROUPS_FILE_NAME.lowercase(Locale.ROOT),
        HtmlStorageWriter.PENDING_EVENTS_FILE_NAME.lowercase(Locale.ROOT),
        "desktop.ini",
        ".ds_store",
        "thumbs.db",
        "ehthumbs.db",
        ".tmp.drivedownload",
        ".tmp.driveupload"
    )
    private val DISALLOWED_SYNC_ARTIFACT_EXT_REGEX = Regex(
        """(?:\.gs(?:\.txt)?|\.tmp\.drivedownload|\.tmp\.driveupload|\.gdoc|\.gsheet|\.gslides|\.gdraw|\.gmap|\.gscript|\.bak)$""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Returns true for filenames that WADriveSync must never write or sync into Google Drive
     * (any `.gs` / `.gs.txt` Apps Script file, Google Drive/OS temp sync artifacts, plus local-only internal state files).
     */
    internal fun isDisallowedDriveSyncFileName(displayName: String?): Boolean {
        val raw = displayName?.trim().orEmpty()
        if (raw.isEmpty()) return false
        val strippedPrefix = when {
            raw.startsWith("media:", ignoreCase = true) -> raw.substring(6)
            raw.startsWith("dir:", ignoreCase = true) -> raw.substring(4)
            else -> raw
        }
        val leaf = strippedPrefix.replace('\\', '/').substringAfterLast('/').trim()
        if (leaf.isEmpty()) return false
        val lower = leaf.lowercase(Locale.ROOT)
        if (lower in LOCAL_ONLY_INTERNAL_FILES) return true
        if (lower.startsWith("~$") || lower.startsWith(".tmp.drive")) return true
        if (lower.endsWith(".tmp") && !lower.startsWith(".wadrivesync_upload_test_")) return true
        return DISALLOWED_SYNC_ARTIFACT_EXT_REGEX.containsMatchIn(leaf)
    }

    /**
     * Returns true ONLY for legacy plain-text `WADriveSync_Linker*.gs` files left behind by older
     * app versions. Strictly returns false for directories and native Google Workspace / Google
     * Apps Script projects (`application/vnd.google-apps.*`).
     */
    internal fun isLegacyPlainTextScriptFile(displayName: String?, mimeType: String?): Boolean {
        val cleanName = displayName?.trim().orEmpty()
        if (cleanName.isEmpty()) return false
        val cleanMime = mimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (cleanMime == DocumentsContract.Document.MIME_TYPE_DIR.lowercase(Locale.ROOT)) return false
        if (cleanMime.startsWith("application/vnd.google-apps.")) return false
        return LEGACY_PLAIN_TEXT_SCRIPT_REGEX.matches(cleanName)
    }

    private val linkerHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8L, TimeUnit.SECONDS)
            .readTimeout(12L, TimeUnit.SECONDS)
            // Handle Google Apps Script redirects manually so POST->GET 302s and cross-host headers never trigger 403
            .followRedirects(false)
            .followSslRedirects(false)
            .connectionPool(ConnectionPool(4, 2L, TimeUnit.MINUTES))
            .build()
    }

    internal fun syncMediaFolderNames(): List<String> = MediaCategory.ALL_FOLDER_NAMES

    /**
     * Builds a category-folder -> lowercase-filenames map strictly from non-deleted messages'
     * attachments so random/accidental stray files in local or Drive folders are safely ignored.
     */
    internal fun buildReferencedMediaNamesByCategory(
        messages: List<CapturedMessage>
    ): Map<String, Set<String>> {
        if (messages.isEmpty()) return emptyMap()
        val result = HashMap<String, MutableSet<String>>()
        for (msg in messages) {
            if (msg.isDeleted || msg.attachments.isEmpty()) continue
            for (att in msg.attachments) {
                val rel = HtmlGenerator.sanitizeRelativePath(att.relativePath)
                val catFolder = if (rel.contains('/')) {
                    rel.substringBefore('/').trim()
                } else {
                    att.category.folderName
                }
                val filePart = rel.substringAfterLast('/', "").trim()
                val explicitName = att.fileName.trim()
                if (catFolder.isNotEmpty()) {
                    val set = result.getOrPut(catFolder.lowercase(Locale.ROOT)) { HashSet() }
                    if (filePart.isNotEmpty()) set.add(filePart.lowercase(Locale.ROOT))
                    if (explicitName.isNotEmpty()) set.add(explicitName.lowercase(Locale.ROOT))
                }
                val fallbackCatKey = att.category.folderName.lowercase(Locale.ROOT)
                if (fallbackCatKey != catFolder.lowercase(Locale.ROOT)) {
                    val fallbackSet = result.getOrPut(fallbackCatKey) { HashSet() }
                    if (filePart.isNotEmpty()) fallbackSet.add(filePart.lowercase(Locale.ROOT))
                    if (explicitName.isNotEmpty()) fallbackSet.add(explicitName.lowercase(Locale.ROOT))
                }
            }
        }
        return result
    }

    internal fun shouldStripAuthOnRedirect(fromHost: String?, toHost: String?): Boolean {
        if (fromHost.isNullOrBlank() || toHost.isNullOrBlank()) return true
        return !fromHost.equals(toHost, ignoreCase = true)
    }

    internal fun shouldConvertMethodToGetOnRedirect(method: String, statusCode: Int): Boolean {
        if (statusCode == 303) return true
        return method.equals("POST", ignoreCase = true) && (statusCode == 301 || statusCode == 302)
    }

    enum class SyncAbortReason {
        NONE,
        UNPLUGGED,
        OVERHEAT
    }

    data class SyncRunResult(
        val success: Boolean,
        val discoveredFileIdsByDrivePath: Map<String, String> = emptyMap(),
        val resolvedUrlsByDrivePath: Map<String, String> = emptyMap(),
        val hasPendingUnlinkedMedia: Boolean = false,
        val thermalPaused: Boolean = false,
        val abortReason: SyncAbortReason = if (thermalPaused) SyncAbortReason.OVERHEAT else SyncAbortReason.NONE,
        val syncedGroupNames: Set<String> = emptySet(),
        val errorMessage: String? = null
    )

    private const val PREFS_NAME = "wadrivesync_sync_prefs"
    private const val KEY_TREE_URI = "sync_tree_uri"
    private const val KEY_TARGET_SUBFOLDER = "sync_target_subfolder"
    private const val KEY_FOLDER_NAME = "sync_folder_name"
    private const val KEY_LAST_SYNC_TIME = "last_sync_time"
    private const val KEY_CACHED_DRIVE_URLS_JSON = "cached_drive_urls_json"
    private const val KEY_CACHED_URLS_TREE_URI = "cached_urls_tree_uri"
    private const val KEY_CACHED_FILE_HASHES_JSON = "cached_file_hashes_json"
    private const val KEY_CACHED_DOC_URIS_JSON = "cached_doc_uris_json"
    private const val KEY_CACHED_DIR_DOC_IDS_JSON = "cached_dir_doc_ids_json"
    private const val KEY_DRIVE_LINKER_CONNECTED = "drive_linker_connected"
    private const val KEY_LEGACY_GS_CLEANED_TREE_URI = "legacy_gs_cleaned_tree_uri"
    private const val DELETED_GROUPS_FOLDER_NAME = "deleted groups"
    private const val ROOT_SUBFOLDER_DIR_CACHE_KEY = "__root_sub__"
    private const val KEY_INDEX_SUMMARY_SIG = "__index_summary_sig__"
    internal const val MAX_PARALLEL_GROUP_SYNCS = 4
    internal const val MAX_PARALLEL_MEDIA_UPLOADS = 4
    internal const val DIR_VERIFICATION_TTL_MS = 10 * 60_000L
    internal const val SAF_WRITABLE_CACHE_TTL_MS = 5 * 60_000L
    internal const val MAX_CACHED_FILE_ENTRIES = 4_000
    internal const val MAX_CACHED_DIR_ENTRIES = 500
    internal const val MAX_SESSION_DIR_CACHE_ENTRIES = 256
    private const val SAF_WRITE_BUFFER_BYTES = 128 * 1024
    private val syncMutex = Mutex()
    private val safDirKeyLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()
    private fun lockForDirKey(dirCacheKey: String): Any =
        safDirKeyLocks.computeIfAbsent(dirCacheKey) { Any() }
    private val sessionVerifiedUniqueDirKeys: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val sessionWritableVerifiedUntilMs = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val sessionDirCache = java.util.concurrent.ConcurrentHashMap<String, DocumentFile>()
    private val sessionSafDirCache = java.util.concurrent.ConcurrentHashMap<String, SafDirRef>()
    @Volatile
    private var sessionDirCacheTreeUri: String? = null
    @Volatile
    private var lastUniqueDirResetMs: Long = 0L

    internal fun shouldClearVerifiedUniqueDirCache(
        isFullSync: Boolean,
        nowMs: Long,
        lastResetMs: Long
    ): Boolean = isFullSync || lastResetMs <= 0L || (nowMs - lastResetMs) >= DIR_VERIFICATION_TTL_MS

    internal data class SafDirRef(
        val treeUri: Uri,
        val docId: String,
        val uri: Uri
    )

    internal data class SafChildEntry(
        val docId: String,
        val name: String,
        val mimeType: String,
        val size: Long,
        val uri: Uri
    ) {
        val isDirectory: Boolean get() = mimeType == DocumentsContract.Document.MIME_TYPE_DIR
        val isFile: Boolean get() = !isDirectory
    }
    private val ANCHOR_TAG_REGEX = Regex("""<a\b([^>]*)>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val HREF_ATTR_REGEX = Regex("""\bhref\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)
    private val DATA_DRIVE_PATH_ATTR_REGEX = Regex("""\bdata-drive-path\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)
    private val ACTIVE_DRIVE_INDEX_HREF_REGEX = Regex(
        """\bhref\s*=\s*(?:"https://drive\.google\.com/file/d/[^"]+"|'https://drive\.google\.com/file/d/[^']+')""",
        RegexOption.IGNORE_CASE
    )
    private val HTML_ENTITY_REGEX = Regex("""&(amp|quot|lt|gt|#39|apos);""")

    fun getPersistedTreeUri(context: Context): Uri? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val uriStr = prefs.getString(KEY_TREE_URI, null) ?: return null
        return runCatching { Uri.parse(uriStr) }.getOrNull()
    }

    data class FolderVerificationResult(
        val success: Boolean,
        val folderName: String,
        val detailMessage: String
    )

    fun getPersistedSubfolderName(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_TARGET_SUBFOLDER, null)?.trim()?.takeIf { it.isNotBlank() }
    }

    fun getPersistedFolderName(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_FOLDER_NAME, null)
    }

    fun getLastSyncTime(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getLong(KEY_LAST_SYNC_TIME, 0L)
    }

    fun isDriveLinkerConnected(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_TREE_URI, null).isNullOrBlank()) return false
        return prefs.getBoolean(KEY_DRIVE_LINKER_CONNECTED, false)
    }

    fun persistTreeUri(
        context: Context,
        treeUri: Uri,
        createSubfolderName: String? = null
    ) {
        val takeFlags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching {
            context.contentResolver.takePersistableUriPermission(treeUri, takeFlags)
        }

        val baseDoc = DocumentFile.fromTreeUri(context, treeUri)
        val baseName = baseDoc?.name?.trim()?.takeIf { it.isNotBlank() } ?: "Selected Folder"
        val requestedSub = createSubfolderName?.trim()?.trim('/', '\\')
            ?.takeIf { it.isNotBlank() }
        val effectiveSub = requestedSub?.takeUnless { it.equals(baseName, ignoreCase = true) }
        if (effectiveSub != null && baseDoc != null && baseDoc.canWrite()) {
            val existingChild = baseDoc.listFiles().firstOrNull {
                it.isDirectory && it.name?.equals(effectiveSub, ignoreCase = true) == true
            }
            if (existingChild == null) {
                runCatching { baseDoc.createDirectory(effectiveSub) }
            }
        }
        val folderName = if (effectiveSub != null) "$baseName/$effectiveSub" else baseName

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val previousTreeUri = prefs.getString(KEY_TREE_URI, null)
        val previousSub = prefs.getString(KEY_TARGET_SUBFOLDER, null)

        val editor = prefs.edit()
            .putString(KEY_TREE_URI, treeUri.toString())
            .putString(KEY_FOLDER_NAME, folderName)
        if (effectiveSub != null) {
            editor.putString(KEY_TARGET_SUBFOLDER, effectiveSub)
        } else {
            editor.remove(KEY_TARGET_SUBFOLDER)
        }
        if (previousTreeUri != treeUri.toString() || previousSub != effectiveSub) {
            sessionDirCache.clear()
            sessionSafDirCache.clear()
            sessionVerifiedUniqueDirKeys.clear()
            sessionWritableVerifiedUntilMs.clear()
            lastUniqueDirResetMs = 0L
            sessionDirCacheTreeUri = null
            editor
                .remove(KEY_CACHED_DRIVE_URLS_JSON)
                .remove(KEY_CACHED_URLS_TREE_URI)
                .remove(KEY_CACHED_FILE_HASHES_JSON)
                .remove(KEY_CACHED_DOC_URIS_JSON)
                .remove(KEY_CACHED_DIR_DOC_IDS_JSON)
                .remove(KEY_LEGACY_GS_CLEANED_TREE_URI)
                .putBoolean(KEY_DRIVE_LINKER_CONNECTED, false)
        }
        editor.apply()
    }

    private fun resolveRootDocumentFile(
        context: Context,
        createMissingSubfolder: Boolean = false
    ): DocumentFile? {
        val treeUri = getPersistedTreeUri(context) ?: return null
        val baseDoc = DocumentFile.fromTreeUri(context, treeUri) ?: return null
        val subName = getPersistedSubfolderName(context) ?: return baseDoc
        val existingSub = baseDoc.listFiles().firstOrNull {
            it.isDirectory && it.name?.equals(subName, ignoreCase = true) == true
        }
        if (existingSub != null) return existingSub
        if (!createMissingSubfolder || !baseDoc.canWrite()) return null
        return runCatching { baseDoc.createDirectory(subName) }.getOrNull()
    }

    suspend fun verifyAndTestTargetFolder(context: Context): FolderVerificationResult = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val folderLabel = getPersistedFolderName(context) ?: "Selected Folder"
            getPersistedTreeUri(context)
                ?: return@withLock FolderVerificationResult(false, folderLabel, "No Google Drive folder selected yet.")
            val rootDoc = resolveRootDocumentFile(context, createMissingSubfolder = true)
                ?: return@withLock FolderVerificationResult(
                    false,
                    folderLabel,
                    "Selected folder could not be created or opened. Please re-select the folder."
                )
            if (!rootDoc.exists() || !rootDoc.isDirectory) {
                return@withLock FolderVerificationResult(false, folderLabel, "Target folder does not exist or is not a directory.")
            }
            if (!rootDoc.canWrite()) {
                return@withLock FolderVerificationResult(false, folderLabel, "Target folder is read-only. Grant write access or pick another folder.")
            }
            val probeName = ".wadrivesync_upload_test_${System.currentTimeMillis()}.tmp"
            var createdProbe: DocumentFile? = null
            return@withLock try {
                createdProbe = rootDoc.createFile("text/plain", probeName)
                    ?: return@withLock FolderVerificationResult(false, folderLabel, "Failed to create temporary verification file.")
                val payload = "WADriveSync upload check\n".toByteArray(Charsets.UTF_8)
                context.contentResolver.openOutputStream(createdProbe.uri, "wt")?.use { out ->
                    out.write(payload)
                    out.flush()
                } ?: return@withLock FolderVerificationResult(false, folderLabel, "Could not write to temporary verification file.")
                val readBackBytes = context.contentResolver.openInputStream(createdProbe.uri)?.use { input ->
                    input.readBytes().size
                } ?: 0
                if (readBackBytes <= 0) {
                    return@withLock FolderVerificationResult(false, folderLabel, "Upload test wrote 0 bytes.")
                }
                val deleted = runCatching { createdProbe.delete() }.getOrDefault(false)
                val removedLegacyGs = cleanupLegacyPlainTextScriptFilesInSafRootLocked(rootDoc) +
                    cleanupLegacyPlainTextScriptFilesInLocalRoot(context)
                val runtimeSaved = runCatching {
                    val existing = rootDoc.listFiles().firstOrNull {
                        it.isFile && it.name.equals(DriveLinkerScript.GAS_RUNTIME_FILE_NAME, ignoreCase = true)
                    }
                    val target = existing ?: rootDoc.createFile("application/json", DriveLinkerScript.GAS_RUNTIME_FILE_NAME)
                    if (target != null) {
                        val runtimeBytes = DriveLinkerScript.buildGasRuntimeJson().toByteArray(Charsets.UTF_8)
                        context.contentResolver.openOutputStream(target.uri, "wt")?.use { out ->
                            out.write(runtimeBytes)
                            out.flush()
                        }
                        true
                    } else {
                        false
                    }
                }.getOrDefault(false)
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putString(KEY_LEGACY_GS_CLEANED_TREE_URI, getPersistedTreeUri(context)?.toString())
                    .apply()
                val suffix = buildString {
                    append(if (deleted) "and cleaned up" else "successfully")
                    if (runtimeSaved) {
                        append(" · auto-updating Web Viewer runtime saved")
                    }
                    if (removedLegacyGs > 0) {
                        append(" · removed $removedLegacyGs legacy .gs file(s)")
                    }
                    append(".")
                }
                FolderVerificationResult(true, folderLabel, "Folder verified — test upload succeeded $suffix")
            } catch (t: Throwable) {
                FolderVerificationResult(false, folderLabel, "Upload check failed: ${t.message ?: t.javaClass.simpleName}")
            } finally {
                if (createdProbe != null && createdProbe.exists()) {
                    runCatching { createdProbe.delete() }
                }
            }
        }
    }

    private fun cleanupLegacyPlainTextScriptFilesInLocalRoot(
        context: Context,
        htmlWriter: HtmlStorageWriter? = null
    ): Int {
        var deleted = 0
        val candidateDirs = LinkedHashSet<File>()
        if (htmlWriter != null) {
            runCatching { candidateDirs.add(htmlWriter.getRootDirectory()) }
        }
        runCatching {
            @Suppress("DEPRECATION")
            val docsDir = android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_DOCUMENTS
            )
            candidateDirs.add(File(docsDir, HtmlStorageWriter.APP_FOLDER_NAME))
        }
        runCatching {
            candidateDirs.add(File(context.filesDir, HtmlStorageWriter.APP_FOLDER_NAME))
        }
        for (dir in candidateDirs) {
            if (!dir.exists() || !dir.isDirectory) continue
            val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
            for (f in children) {
                if (f.isFile && isLegacyPlainTextScriptFile(f.name, "text/plain")) {
                    if (runCatching { f.delete() }.getOrDefault(false)) {
                        deleted++
                    }
                }
            }
        }
        return deleted
    }

    private fun cleanupLegacyPlainTextScriptFilesInSafRootLocked(rootDoc: DocumentFile): Int {
        var deleted = 0
        runCatching {
            for (child in rootDoc.listFiles()) {
                if (!child.isDirectory && isLegacyPlainTextScriptFile(child.name, child.type)) {
                    if (runCatching { child.delete() }.getOrDefault(false)) {
                        deleted++
                    }
                }
            }
        }
        return deleted
    }

    private fun cleanupLegacyPlainTextScriptFilesInSafRootRef(
        context: Context,
        rootRef: SafDirRef
    ): Int {
        var deleted = 0
        runCatching {
            val children = querySafChildEntries(context, rootRef.treeUri, rootRef.docId).orEmpty()
            for (child in children) {
                if (child.isFile && isLegacyPlainTextScriptFile(child.name, child.mimeType)) {
                    if (runCatching {
                            DocumentsContract.deleteDocument(context.contentResolver, child.uri)
                        }.getOrDefault(false)
                    ) {
                        deleted++
                    }
                }
            }
        }
        return deleted
    }

    fun clearPersistedTreeUri(context: Context) {
        sessionDirCache.clear()
        sessionSafDirCache.clear()
        sessionVerifiedUniqueDirKeys.clear()
        sessionWritableVerifiedUntilMs.clear()
        lastUniqueDirResetMs = 0L
        sessionDirCacheTreeUri = null
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .remove(KEY_TREE_URI)
            .remove(KEY_TARGET_SUBFOLDER)
            .remove(KEY_FOLDER_NAME)
            .remove(KEY_LAST_SYNC_TIME)
            .remove(KEY_CACHED_DRIVE_URLS_JSON)
            .remove(KEY_CACHED_URLS_TREE_URI)
            .remove(KEY_CACHED_FILE_HASHES_JSON)
            .remove(KEY_CACHED_DOC_URIS_JSON)
            .remove(KEY_CACHED_DIR_DOC_IDS_JSON)
            .remove(KEY_LEGACY_GS_CLEANED_TREE_URI)
            .remove(KEY_DRIVE_LINKER_CONNECTED)
            .apply()
    }

    suspend fun syncAllToFolder(
        context: Context,
        htmlWriter: HtmlStorageWriter,
        trackedGroups: List<String>,
        messagesByGroup: Map<String, List<CapturedMessage>>,
        displayNamesByGroup: Map<String, String> = emptyMap(),
        folderNamesByGroup: Map<String, String> = emptyMap(),
        driveLinksByGroup: Map<String, String> = emptyMap(),
        dirtyGroupsOnly: Set<String>? = null,
        webAppUrl: String? = null
    ): Boolean = syncToFolderDetailed(
        context = context,
        htmlWriter = htmlWriter,
        trackedGroups = trackedGroups,
        messagesByGroup = messagesByGroup,
        displayNamesByGroup = displayNamesByGroup,
        folderNamesByGroup = folderNamesByGroup,
        driveLinksByGroup = driveLinksByGroup,
        dirtyGroupsOnly = dirtyGroupsOnly,
        webAppUrl = webAppUrl
    ).success

    suspend fun syncToFolderDetailed(
        context: Context,
        htmlWriter: HtmlStorageWriter,
        trackedGroups: List<String>,
        messagesByGroup: Map<String, List<CapturedMessage>>,
        displayNamesByGroup: Map<String, String> = emptyMap(),
        folderNamesByGroup: Map<String, String> = emptyMap(),
        driveLinksByGroup: Map<String, String> = emptyMap(),
        dirtyGroupsOnly: Set<String>? = null,
        htmlMigrationOnlyGroups: Set<String> = emptySet(),
        webAppUrl: String? = null,
        shouldContinue: () -> Boolean = { true },
        isManualForce: Boolean = false,
        skipLocalHtmlRewrite: Boolean = false,
        onProgress: (stepLabel: String, currentGroupName: String, completedSteps: Int, totalSteps: Int) -> Unit = { _, _, _, _ -> },
        onGroupProgress: (groupKey: String, displayName: String, stepLabel: String, fraction: Float, completedItems: Int, totalItems: Int) -> Unit = { _, _, _, _, _, _ -> },
        onOverallFraction: (stepLabel: String, currentGroupName: String, completedSteps: Int, totalSteps: Int, overallFraction: Float) -> Unit = { _, _, _, _, _ -> },
        pinnedMessagesByGroup: Map<String, PinnedMessageInfo> = emptyMap(),
        avatarDataUrisByGroup: Map<String, String> = emptyMap(),
        incognitoByGroup: Map<String, Boolean> = emptyMap(),
        filtersByGroup: Map<String, GroupFilterConfig> = emptyMap(),
        accentHexByGroup: Map<String, String?> = emptyMap()
    ): SyncRunResult = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val treeUri = getPersistedTreeUri(context)
                ?: return@withLock SyncRunResult(false, errorMessage = "No Drive folder selected")

            val isChargingNow = runCatching {
                val bm = context.getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager
                if (bm?.isCharging == true) {
                    true
                } else {
                    val bi = context.applicationContext.registerReceiver(
                        null,
                        android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)
                    )
                    (bi?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
                }
            }.getOrDefault(false)

            fun resolveAbortReason(): SyncAbortReason {
                if (isManualForce) return SyncAbortReason.NONE
                return when {
                    !shouldContinue() -> SyncAbortReason.UNPLUGGED
                    MediaSyncHelper.isThermalThrottled(context, isCharging = isChargingNow) -> SyncAbortReason.OVERHEAT
                    else -> SyncAbortReason.NONE
                }
            }

            runCatching {
                if (sessionDirCacheTreeUri != treeUri.toString()) {
                    sessionDirCache.clear()
                    sessionSafDirCache.clear()
                    sessionVerifiedUniqueDirKeys.clear()
                    sessionWritableVerifiedUntilMs.clear()
                    lastUniqueDirResetMs = 0L
                    sessionDirCacheTreeUri = treeUri.toString()
                } else {
                    if (sessionDirCache.size > MAX_SESSION_DIR_CACHE_ENTRIES) {
                        sessionDirCache.clear()
                    }
                    if (sessionSafDirCache.size > MAX_SESSION_DIR_CACHE_ENTRIES) {
                        sessionSafDirCache.clear()
                        sessionWritableVerifiedUntilMs.clear()
                    }
                }
                val initialDirDocIds = loadCachedDirDocIds(context, treeUri)
                val initialFileUris = loadCachedFileUris(context, treeUri)
                val cachedDirDocIds = ConcurrentHashMap(initialDirDocIds)
                val cachedFileUris = ConcurrentHashMap(initialFileUris)
                val rootRef = resolveRootSafDir(
                    context = context,
                    treeUri = treeUri,
                    createMissingSubfolder = true,
                    persistedDirDocIds = cachedDirDocIds
                ) ?: return@runCatching SyncRunResult(
                    false,
                    errorMessage = "Unable to open selected Drive folder or folder is read-only"
                )
                val dirtyNorm = dirtyGroupsOnly.orEmpty().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                val migrationNorm = htmlMigrationOnlyGroups.map { it.trim() }.filter { it.isNotEmpty() && it !in dirtyNorm }.toSet()
                val targetGroups = if (dirtyGroupsOnly != null) {
                    val combinedNorm = dirtyNorm + migrationNorm
                    if (combinedNorm.isEmpty()) emptyList() else trackedGroups.filter { it in combinedNorm }
                } else {
                    trackedGroups
                }
                val migrationOnlyTargetSet = if (dirtyGroupsOnly != null) {
                    targetGroups.filter { it in migrationNorm && it !in dirtyNorm }.toSet()
                } else {
                    emptySet()
                }
                val totalSteps = (targetGroups.size + 1).coerceAtLeast(1)
                onProgress("Preparing HTML archive...", "", 0, totalSteps)
                onOverallFraction("Preparing HTML archive...", "", 0, totalSteps, 0.04f)
                for (g in targetGroups) {
                    val gDisp = displayNamesByGroup[g]?.takeIf { it.isNotBlank() } ?: g
                    onGroupProgress(g, gDisp, "Queued for Drive sync...", 0.04f, 0, 0)
                }

                // Update local HTML only for affected groups (or all if full sync) — skip if caller already rendered.
                if (!skipLocalHtmlRewrite) {
                    if (dirtyGroupsOnly == null) {
                        htmlWriter.writeAllHtml(
                            trackedGroups = trackedGroups,
                            messagesByGroup = messagesByGroup,
                            displayNamesByGroup = displayNamesByGroup,
                            folderNamesByGroup = folderNamesByGroup,
                            driveLinksByGroup = driveLinksByGroup,
                            pinnedMessagesByGroup = pinnedMessagesByGroup,
                            avatarDataUrisByGroup = avatarDataUrisByGroup,
                            incognitoByGroup = incognitoByGroup,
                            filtersByGroup = filtersByGroup,
                            accentHexByGroup = accentHexByGroup
                        )
                    } else if (targetGroups.isNotEmpty()) {
                        htmlWriter.writeGroupsAndIndexHtml(
                            groupNames = targetGroups,
                            trackedGroups = trackedGroups,
                            messagesByGroup = messagesByGroup,
                            displayNamesByGroup = displayNamesByGroup,
                            folderNamesByGroup = folderNamesByGroup,
                            driveLinksByGroup = driveLinksByGroup,
                            skipUncachedThumbnails = targetGroups.all { it in migrationOnlyTargetSet },
                            pinnedMessagesByGroup = pinnedMessagesByGroup,
                            avatarDataUrisByGroup = avatarDataUrisByGroup,
                            incognitoByGroup = incognitoByGroup,
                            filtersByGroup = filtersByGroup,
                            accentHexByGroup = accentHexByGroup
                        )
                    } else {
                        htmlWriter.writeIndexOnlyHtml(
                            trackedGroups = trackedGroups,
                            messagesByGroup = messagesByGroup,
                            displayNamesByGroup = displayNamesByGroup,
                            folderNamesByGroup = folderNamesByGroup,
                            driveLinksByGroup = driveLinksByGroup,
                            skipUncachedThumbnails = true,
                            avatarDataUrisByGroup = avatarDataUrisByGroup,
                            incognitoByGroup = incognitoByGroup,
                            filtersByGroup = filtersByGroup,
                            accentHexByGroup = accentHexByGroup
                        )
                    }
                }

                val themeColors = HtmlThemeColors.fromContext(context, forDrive = true)
                val targetGroupSet = targetGroups.toHashSet()
                val filteredMessagesByGroup = messagesByGroup.mapValues { (groupKey, msgs) ->
                    val groupFilters = filtersByGroup[groupKey] ?: GroupFilterConfig.NONE
                    val visible = HtmlGenerator.applyGroupFilters(msgs, groupFilters)
                        .filterNot(HtmlGenerator::shouldExcludeMessage)
                    if (dirtyGroupsOnly == null || groupKey in targetGroupSet) {
                        MessageDeduplicator.deduplicateStoredMessages(visible)
                    } else {
                        visible
                    }
                }
                val localGroupDirsByFolder = targetGroups.associate { group ->
                    val safeFolder = folderNamesByGroup[group]?.takeIf { it.isNotBlank() }
                        ?: HtmlGenerator.sanitizeFolderName(group)
                    safeFolder to htmlWriter.ensureGroupMediaDirectories(group, safeFolder)
                }
                val thumbnailCache = ConcurrentHashMap<String, String>()
                val thumbnailMisses = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
                val imageDataUriProvider: (String, MediaAttachment) -> String? = { groupFolder, attachment ->
                    attachment.thumbnailDataUri?.takeIf { it.isNotBlank() && it.length <= 22_000 } ?: run {
                        val localGroupDir = localGroupDirsByFolder[groupFolder]
                            ?: htmlWriter.ensureGroupMediaDirectories(groupFolder, groupFolder)
                        val cleanRel = HtmlGenerator.sanitizeRelativePath(attachment.relativePath)
                        if (cleanRel.isBlank()) return@run null
                        val imageFile = File(localGroupDir, cleanRel)
                        val rootCanonical = runCatching { localGroupDir.canonicalPath }.getOrNull() ?: return@run null
                        val fileCanonical = runCatching { imageFile.canonicalPath }.getOrNull() ?: return@run null
                        if (!fileCanonical.startsWith(rootCanonical + File.separator)) return@run null
                        val key = fileCanonical
                        thumbnailCache[key] ?: if (key in thumbnailMisses) {
                            null
                        } else {
                            val encoded = MediaSyncHelper.encodeCompressedJpegDataUriCached(context, imageFile)
                            if (encoded != null) {
                                thumbnailCache[key] = encoded
                            } else {
                                thumbnailMisses.add(key)
                            }
                            encoded
                        }
                    }
                }

                val summaries = trackedGroups.mapIndexed { idx, groupName ->
                    val messages = filteredMessagesByGroup[groupName].orEmpty().sortedBy { it.timestamp }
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
                        todayMessageCount = countMessagesForLocalDate(messages),
                        avatarDataUri = avatarDataUrisByGroup[groupName]?.takeIf { it.isNotBlank() },
                        isIncognito = incognitoByGroup[groupName] == true,
                        filters = filtersByGroup[groupName] ?: GroupFilterConfig.NONE,
                        customAccentHex = AppearanceConfig.normalizeCustomAccentHex(accentHexByGroup[groupName])
                    )
                }

                val initialDriveUrls = loadCachedDriveUrls(context, treeUri)
                val syncStartNowMs = System.currentTimeMillis()
                if (shouldClearVerifiedUniqueDirCache(
                        isFullSync = dirtyGroupsOnly == null,
                        nowMs = syncStartNowMs,
                        lastResetMs = lastUniqueDirResetMs
                    )
                ) {
                    sessionVerifiedUniqueDirKeys.clear()
                    lastUniqueDirResetMs = syncStartNowMs
                }
                val initialFileHashes = loadCachedFileHashes(context, treeUri)
                val cachedDriveUrls = ConcurrentHashMap(initialDriveUrls)
                val cachedFileHashes = ConcurrentHashMap(initialFileHashes)
                val discoveredFileIds = ConcurrentHashMap<String, String>()

                // Seed cached URLs from already-persisted MediaAttachment.driveFileId entries
                for (groupName in trackedGroups) {
                    val safeGroupFolder = folderNamesByGroup[groupName]?.takeIf { it.isNotBlank() }
                        ?: HtmlGenerator.sanitizeFolderName(groupName)
                    for (msg in filteredMessagesByGroup[groupName].orEmpty()) {
                        for (att in msg.attachments) {
                            val fid = HtmlGenerator.sanitizeDriveFileId(att.driveFileId) ?: continue
                            val cleanRel = HtmlGenerator.sanitizeRelativePath(att.relativePath)
                            if (cleanRel.isBlank()) continue
                            val drivePath = "$safeGroupFolder/$cleanRel"
                            cachedDriveUrls[drivePath] = "https://drive.google.com/file/d/$fid/view"
                        }
                    }
                }

                if (cachedDriveUrls.isEmpty()) {
                    val existingIndexHtml = findBestMatchingSafFile(
                        context = context,
                        parentRef = rootRef,
                        displayName = HtmlStorageWriter.INDEX_FILE_NAME,
                        cachedFileUris = cachedFileUris,
                        fileCacheKey = HtmlStorageWriter.INDEX_FILE_NAME
                    )?.let { readDocumentTextByUri(context, it.uri) }
                    if (!existingIndexHtml.isNullOrBlank()) {
                        cachedDriveUrls.putAll(extractDriveLinksFromHtml(existingIndexHtml))
                    }
                }

                val processGroups = targetGroups
                var abortReason = resolveAbortReason()
                if (abortReason != SyncAbortReason.NONE) {
                    return@runCatching SyncRunResult(
                        success = false,
                        thermalPaused = abortReason == SyncAbortReason.OVERHEAT,
                        abortReason = abortReason,
                        errorMessage = if (abortReason == SyncAbortReason.UNPLUGGED) "Paused: charger unplugged" else "Paused: overheat protection"
                    )
                }

                val activeRootRefHolder = AtomicReference(rootRef)
                val uploadedNewFilesInGroups = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
                val groupsMissingMediaIds = ConcurrentHashMap<String, String>() // groupName -> safeGroupFolder
                val syncedGroupNames = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
                val hadGroupWriteFailures = AtomicBoolean(false)
                val abortReasonRef = AtomicReference(SyncAbortReason.NONE)
                val completedStepsCounter = AtomicInteger(0)

                // Pre-index root child group directories once for multi-group syncs so parallel workers
                // avoid repeating identical SAF root listings (while still forcing duplicate merge if >1 match).
                if (processGroups.size > 1) {
                    val hasUnverifiedGroupDir = processGroups.any { g ->
                        val sf = folderNamesByGroup[g]?.takeIf { it.isNotBlank() }
                            ?: HtmlGenerator.sanitizeFolderName(g)
                        !sessionVerifiedUniqueDirKeys.contains("dir:$sf")
                    }
                    if (hasUnverifiedGroupDir) {
                        val rootChildren = querySafChildEntries(context, rootRef.treeUri, rootRef.docId)
                            .orEmpty()
                            .filter { it.isDirectory && it.name.isNotBlank() }
                        val byNormKey = rootChildren.groupBy { normalizeFolderMatchKey(it.name) }
                        for (g in processGroups) {
                            val sf = folderNamesByGroup[g]?.takeIf { it.isNotBlank() }
                                ?: HtmlGenerator.sanitizeFolderName(g)
                            val matches = byNormKey[normalizeFolderMatchKey(sf)].orEmpty()
                            if (matches.size == 1) {
                                val only = matches.first()
                                val ref = SafDirRef(rootRef.treeUri, only.docId, only.uri)
                                val cacheKey = "dir:$sf"
                                sessionSafDirCache[cacheKey] = ref
                                cachedDirDocIds[cacheKey] = only.docId
                                sessionVerifiedUniqueDirKeys.add(cacheKey)
                            }
                        }
                    }
                }

                // 1. Rebuild & sync ONLY dirty group folders, messages.html, and media subfolders IN PARALLEL
                //    (up to 4 concurrent tasks on Dispatchers.IO with per-group error isolation).
                val groupSemaphore = Semaphore(MAX_PARALLEL_GROUP_SYNCS)
                coroutineScope {
                    processGroups.map { group ->
                        async(Dispatchers.IO) {
                            groupSemaphore.withPermit {
                                val currentAbort = resolveAbortReason()
                                if (currentAbort != SyncAbortReason.NONE) {
                                    abortReasonRef.compareAndSet(SyncAbortReason.NONE, currentAbort)
                                    return@withPermit
                                }
                                runCatching {
                                    val safeGroupFolder = folderNamesByGroup[group]?.takeIf { it.isNotBlank() }
                                        ?: HtmlGenerator.sanitizeFolderName(group)
                                    val displayName = displayNamesByGroup[group]?.takeIf { it.isNotBlank() } ?: group
                                    onGroupProgress(group, displayName, "Opening Drive folder...", 0.10f, 0, 0)
                                    onProgress("Syncing $displayName...", displayName, completedStepsCounter.get(), totalSteps)

                                    val isHtmlMigrationOnly = group in migrationOnlyTargetSet
                                    val groupDirCacheKey = "dir:$safeGroupFolder"
                                    val activeRoot = activeRootRefHolder.get()
                                    val groupFolderRef = resolveOrCreateSafSubdir(
                                        context = context,
                                        parentRef = activeRoot,
                                        name = safeGroupFolder,
                                        dirCacheKey = groupDirCacheKey,
                                        persistedDirDocIds = cachedDirDocIds,
                                        trustPersistedCache = dirtyGroupsOnly != null && sessionVerifiedUniqueDirKeys.contains(groupDirCacheKey)
                                    )
                                    if (groupFolderRef == null) {
                                        hadGroupWriteFailures.set(true)
                                        return@runCatching
                                    }
                                    onGroupProgress(group, displayName, "Scanning media files...", 0.18f, 0, 0)
                                    val groupMessages = filteredMessagesByGroup[group].orEmpty()
                                    val needsExistingHtmlUrlSeed = cachedDriveUrls.isEmpty() || (
                                        isHtmlMigrationOnly && groupMessages.any { msg ->
                                            msg.attachments.any { att ->
                                                val cleanRel = att.relativePath.replace('\\', '/').trimStart('/')
                                                att.driveFileId.isNullOrBlank() && cachedDriveUrls["$safeGroupFolder/$cleanRel"].isNullOrBlank()
                                            }
                                        }
                                        )
                                    if (needsExistingHtmlUrlSeed) {
                                        val existingMessagesHtml = findBestMatchingSafFile(
                                            context = context,
                                            parentRef = groupFolderRef,
                                            displayName = HtmlStorageWriter.MESSAGES_FILE_NAME,
                                            cachedFileUris = cachedFileUris,
                                            fileCacheKey = "$safeGroupFolder/${HtmlStorageWriter.MESSAGES_FILE_NAME}"
                                        )?.let { readDocumentTextByUri(context, it.uri) }
                                        if (!existingMessagesHtml.isNullOrBlank()) {
                                            val extracted = extractDriveLinksFromHtml(existingMessagesHtml)
                                            cachedDriveUrls.putAll(extracted)
                                            for ((path, url) in extracted) {
                                                extractDriveFileIdFromUrl(url)?.let { fid -> discoveredFileIds[path] = fid }
                                            }
                                        }
                                    }

                                    var totalMediaToProcess = 0
                                    val mediaProcessedCounter = AtomicInteger(0)
                                    if (!isHtmlMigrationOnly) {
                                        val localGroupDir = localGroupDirsByFolder[safeGroupFolder]
                                            ?: htmlWriter.ensureGroupMediaDirectories(group, safeGroupFolder)
                                        val referencedMediaNamesByCategory = buildReferencedMediaNamesByCategory(groupMessages)
                                        val syncAssetFolderNames = syncMediaFolderNames()
                                        val requireUrlCheck = dirtyGroupsOnly == null
                                        val categoryWorkList = ArrayList<Pair<String, List<File>>>()
                                        for (categoryName in syncAssetFolderNames) {
                                            val referencedNamesLower = referencedMediaNamesByCategory[categoryName.lowercase(Locale.ROOT)]
                                                .orEmpty()
                                            if (referencedNamesLower.isEmpty()) continue
                                            val localSubDir = File(localGroupDir, categoryName)
                                            if (!localSubDir.exists() || !localSubDir.isDirectory) continue
                                            val localMediaFiles = localSubDir.listFiles()?.filter { candidateFile ->
                                                candidateFile.isFile &&
                                                    candidateFile.length() > 0L &&
                                                    candidateFile.name.trim().lowercase(Locale.ROOT) in referencedNamesLower
                                            }?.sortedWith(
                                                compareBy<File>(
                                                    { it.lastModified() },
                                                    { MediaSyncHelper.extractMediaFileSequenceNumber(it.name) },
                                                    { it.name.lowercase(Locale.ROOT) }
                                                )
                                            ).orEmpty()
                                            if (localMediaFiles.isEmpty()) continue

                                            val filesNeedingCheck = localMediaFiles.filter { mediaFile ->
                                                val relDrivePath = "$safeGroupFolder/$categoryName/${mediaFile.name}"
                                                val mediaCacheKey = "media:$relDrivePath"
                                                val expectedSig = "${mediaFile.length()}:${mediaFile.lastModified()}"
                                                cachedFileHashes[mediaCacheKey] != expectedSig ||
                                                    (requireUrlCheck && cachedDriveUrls[relDrivePath].isNullOrBlank())
                                            }
                                            if (filesNeedingCheck.isNotEmpty()) {
                                                categoryWorkList.add(categoryName to filesNeedingCheck)
                                            }
                                        }
                                        totalMediaToProcess = categoryWorkList.sumOf { it.second.size }
                                        if (totalMediaToProcess > 0) {
                                            onGroupProgress(
                                                group,
                                                displayName,
                                                "Uploading media 0/$totalMediaToProcess...",
                                                0.22f,
                                                0,
                                                totalMediaToProcess
                                            )
                                        } else {
                                            onGroupProgress(group, displayName, "Media up to date", 0.72f, 0, 0)
                                        }
                                        // Once per session per group: merge any pre-existing duplicate media subfolders (e.g. 2x/3x Images or Voicemails)
                                        // even when no new media files are being uploaded in this sync pass.
                                        if (sessionVerifiedUniqueDirKeys.add("media_subdup:$safeGroupFolder")) {
                                            runCatching {
                                                val groupChildren = querySafChildEntries(context, groupFolderRef.treeUri, groupFolderRef.docId).orEmpty()
                                                val dupSubNames = groupChildren
                                                    .filter { it.isDirectory }
                                                    .groupBy { it.name.trim().lowercase(Locale.ROOT) }
                                                    .filter { it.value.size > 1 }
                                                    .mapNotNull { it.value.firstOrNull()?.name?.trim()?.takeIf { n -> n.isNotBlank() } }
                                                for (dupName in dupSubNames) {
                                                    resolveOrCreateSafSubdir(
                                                        context = context,
                                                        parentRef = groupFolderRef,
                                                        name = dupName,
                                                        dirCacheKey = "dir:$safeGroupFolder/$dupName",
                                                        persistedDirDocIds = cachedDirDocIds,
                                                        forceScanDuplicates = true
                                                    )
                                                }
                                            }
                                        }
                                        for ((categoryName, filesNeedingCheck) in categoryWorkList) {
                                            val subDirKey = "dir:$safeGroupFolder/$categoryName"
                                            val subDirRef = resolveOrCreateSafSubdir(
                                                context = context,
                                                parentRef = groupFolderRef,
                                                name = categoryName,
                                                dirCacheKey = subDirKey,
                                                persistedDirDocIds = cachedDirDocIds,
                                                trustPersistedCache = dirtyGroupsOnly != null && sessionVerifiedUniqueDirKeys.contains(subDirKey)
                                            ) ?: continue

                                            val canResolveMediaFromCacheOnly = dirtyGroupsOnly != null && filesNeedingCheck.all { f ->
                                                !cachedFileUris["media:$safeGroupFolder/$categoryName/${f.name}"].isNullOrBlank()
                                            }
                                            val uniqueExistingEntries = Collections.synchronizedList(ArrayList<SafChildEntry>())
                                            if (!canResolveMediaFromCacheOnly) {
                                                val existingFiles = querySafChildEntries(context, subDirRef.treeUri, subDirRef.docId)
                                                    .orEmpty()
                                                    .filter { it.isFile && it.name.isNotBlank() }
                                                val existingDocsByName = existingFiles.groupBy { it.name.trim().lowercase() }
                                                for ((_, groupMatches) in existingDocsByName) {
                                                    val cacheKey = "media:$safeGroupFolder/$categoryName/${groupMatches.first().name}"
                                                    val cachedUriStr = cachedFileUris[cacheKey]
                                                    val sortedMatches = if (groupMatches.size > 1) {
                                                        groupMatches.sortedWith(
                                                            compareByDescending<SafChildEntry> { it.uri.toString() == cachedUriStr }
                                                                .thenByDescending { it.size }
                                                        )
                                                    } else {
                                                        groupMatches
                                                    }
                                                    val primary = sortedMatches.first()
                                                    uniqueExistingEntries.add(primary)
                                                    cachedFileUris["media:$safeGroupFolder/$categoryName/${primary.name}"] = primary.uri.toString()
                                                    sortedMatches.drop(1).forEach { dup ->
                                                        if (dup.uri != primary.uri) {
                                                            runCatching { DocumentsContract.deleteDocument(context.contentResolver, dup.uri) }
                                                        }
                                                    }
                                                }
                                            }

                                            val docHashCache = ConcurrentHashMap<Uri, String?>()
                                            val burstUploadsInCategory = AtomicInteger(0)
                                            val mediaSemaphore = Semaphore(MAX_PARALLEL_MEDIA_UPLOADS)
                                            coroutineScope {
                                                filesNeedingCheck.map { mediaFile ->
                                                    async(Dispatchers.IO) {
                                                        mediaSemaphore.withPermit {
                                                            if (abortReasonRef.get() != SyncAbortReason.NONE) return@withPermit
                                                            val relDrivePath = "$safeGroupFolder/$categoryName/${mediaFile.name}"
                                                            val mediaCacheKey = "media:$relDrivePath"
                                                            val mediaLen = mediaFile.length()
                                                            val mediaSig = "$mediaLen:${mediaFile.lastModified()}"
                                                            if (cachedFileHashes[mediaCacheKey] == mediaSig &&
                                                                (!requireUrlCheck || !cachedDriveUrls[relDrivePath].isNullOrBlank())
                                                            ) {
                                                                val doneMedia = mediaProcessedCounter.incrementAndGet()
                                                                val mediaFrac = (0.22f + 0.56f * (doneMedia.toFloat() / totalMediaToProcess.coerceAtLeast(1).toFloat())).coerceIn(0.22f, 0.78f)
                                                                onGroupProgress(group, displayName, "Uploading media $doneMedia/$totalMediaToProcess...", mediaFrac, doneMedia, totalMediaToProcess)
                                                                return@withPermit
                                                            }
                                                            val desiredKey = mediaFile.name.trim().lowercase()
                                                            val primaryExisting: SafChildEntry? = if (canResolveMediaFromCacheOnly) {
                                                                cachedFileUris[mediaCacheKey]?.let { uStr ->
                                                                    queryFastFileMetadata(context, Uri.parse(uStr), expectedName = mediaFile.name)
                                                                }.also { hit ->
                                                                    if (hit == null) cachedFileUris.remove(mediaCacheKey)
                                                                }
                                                            } else {
                                                                synchronized(uniqueExistingEntries) {
                                                                    uniqueExistingEntries.firstOrNull {
                                                                        it.name.trim().lowercase() == desiredKey
                                                                    }
                                                                }
                                                            }
                                                            if (primaryExisting != null && primaryExisting.size == mediaLen) {
                                                                cachedFileHashes[mediaCacheKey] = mediaSig
                                                                cachedFileUris[mediaCacheKey] = primaryExisting.uri.toString()
                                                                val fid = extractDriveFileIdFromUri(context, primaryExisting.uri)
                                                                    ?: extractDriveFileIdFromUrl(cachedDriveUrls[relDrivePath])
                                                                if (fid != null) {
                                                                    discoveredFileIds[relDrivePath] = fid
                                                                    cachedDriveUrls[relDrivePath] = "https://drive.google.com/file/d/$fid/view"
                                                                }
                                                                val doneMedia = mediaProcessedCounter.incrementAndGet()
                                                                val mediaFrac = (0.22f + 0.56f * (doneMedia.toFloat() / totalMediaToProcess.coerceAtLeast(1).toFloat())).coerceIn(0.22f, 0.78f)
                                                                onGroupProgress(group, displayName, "Verified media $doneMedia/$totalMediaToProcess", mediaFrac, doneMedia, totalMediaToProcess)
                                                                return@withPermit
                                                            }

                                                            val sameSizeCandidates = if (canResolveMediaFromCacheOnly) {
                                                                emptyList()
                                                            } else {
                                                                synchronized(uniqueExistingEntries) {
                                                                    uniqueExistingEntries.filter { it.size == mediaLen }
                                                                }
                                                            }
                                                            if (sameSizeCandidates.isNotEmpty()) {
                                                                val localSha = MediaSyncHelper.computeFileSha256(mediaFile)
                                                                if (!localSha.isNullOrBlank()) {
                                                                    val matchingDoc = sameSizeCandidates.firstOrNull { cand ->
                                                                        val docSha = docHashCache[cand.uri] ?: computeUriSha256(context, cand.uri).also { computed ->
                                                                            if (computed != null) docHashCache[cand.uri] = computed
                                                                        }
                                                                        docSha == localSha
                                                                    }
                                                                    if (matchingDoc != null) {
                                                                        cachedFileHashes[mediaCacheKey] = mediaSig
                                                                        cachedFileUris[mediaCacheKey] = matchingDoc.uri.toString()
                                                                        val fid = extractDriveFileIdFromUri(context, matchingDoc.uri)
                                                                            ?: extractDriveFileIdFromUrl(cachedDriveUrls[relDrivePath])
                                                                        if (fid != null) {
                                                                            discoveredFileIds[relDrivePath] = fid
                                                                            cachedDriveUrls[relDrivePath] = "https://drive.google.com/file/d/$fid/view"
                                                                        }
                                                                        val doneMedia = mediaProcessedCounter.incrementAndGet()
                                                                        val mediaFrac = (0.22f + 0.56f * (doneMedia.toFloat() / totalMediaToProcess.coerceAtLeast(1).toFloat())).coerceIn(0.22f, 0.78f)
                                                                        onGroupProgress(group, displayName, "Verified media $doneMedia/$totalMediaToProcess", mediaFrac, doneMedia, totalMediaToProcess)
                                                                        return@withPermit
                                                                    }
                                                                }
                                                            }

                                                            val midAbort = resolveAbortReason()
                                                            if (midAbort != SyncAbortReason.NONE) {
                                                                abortReasonRef.compareAndSet(SyncAbortReason.NONE, midAbort)
                                                                return@withPermit
                                                            }
                                                            val mimeType = resolveMimeType(mediaFile)
                                                            val subDirCacheKey = "dir:$safeGroupFolder/$categoryName"
                                                            val resolveFreshSubDir: () -> SafDirRef? = {
                                                                val freshGroup = resolveOrCreateSafSubdir(
                                                                    context = context,
                                                                    parentRef = activeRootRefHolder.get(),
                                                                    name = safeGroupFolder,
                                                                    dirCacheKey = groupDirCacheKey,
                                                                    persistedDirDocIds = cachedDirDocIds
                                                                )
                                                                freshGroup?.let { fg ->
                                                                    resolveOrCreateSafSubdir(
                                                                        context = context,
                                                                        parentRef = fg,
                                                                        name = categoryName,
                                                                        dirCacheKey = subDirCacheKey,
                                                                        persistedDirDocIds = cachedDirDocIds
                                                                    )
                                                                }
                                                            }
                                                            var copiedEntry = copyLocalFileToSafDir(
                                                                context = context,
                                                                parentRef = subDirRef,
                                                                existingUri = primaryExisting?.uri,
                                                                sourceFile = mediaFile,
                                                                mimeType = mimeType,
                                                                fileCacheKey = mediaCacheKey,
                                                                cachedFileUris = cachedFileUris,
                                                                shouldContinue = { resolveAbortReason() == SyncAbortReason.NONE },
                                                                dirCacheKey = subDirCacheKey,
                                                                persistedDirDocIds = cachedDirDocIds,
                                                                resolveFreshParent = resolveFreshSubDir
                                                            )
                                                            // Transient SAF DocumentsProvider hiccups can happen during 5-20+ photo bursts:
                                                            // retry once with a brief backoff instead of silently dropping image #5+.
                                                            if (copiedEntry == null && resolveAbortReason() == SyncAbortReason.NONE) {
                                                                kotlinx.coroutines.delay(350L)
                                                                val retryParent = resolveFreshSubDir() ?: subDirRef
                                                                copiedEntry = copyLocalFileToSafDir(
                                                                    context = context,
                                                                    parentRef = retryParent,
                                                                    existingUri = null,
                                                                    sourceFile = mediaFile,
                                                                    mimeType = mimeType,
                                                                    fileCacheKey = mediaCacheKey,
                                                                    cachedFileUris = cachedFileUris,
                                                                    shouldContinue = { resolveAbortReason() == SyncAbortReason.NONE },
                                                                    dirCacheKey = subDirCacheKey,
                                                                    persistedDirDocIds = cachedDirDocIds,
                                                                    resolveFreshParent = resolveFreshSubDir
                                                                )
                                                            }
                                                            if (copiedEntry != null) {
                                                                cachedFileHashes[mediaCacheKey] = mediaSig
                                                                if (primaryExisting == null && !canResolveMediaFromCacheOnly) {
                                                                    uniqueExistingEntries.add(copiedEntry)
                                                                }
                                                                uploadedNewFilesInGroups.add(group)
                                                                extractDriveFileIdFromUri(context, copiedEntry.uri)?.let { fid ->
                                                                    discoveredFileIds[relDrivePath] = fid
                                                                    cachedDriveUrls[relDrivePath] = "https://drive.google.com/file/d/$fid/view"
                                                                }
                                                                val burstCount = burstUploadsInCategory.incrementAndGet()
                                                                if (burstCount % 6 == 0 && filesNeedingCheck.size > 6) {
                                                                    kotlinx.coroutines.delay(20L)
                                                                }
                                                            } else {
                                                                val failAbort = resolveAbortReason()
                                                                if (failAbort != SyncAbortReason.NONE) {
                                                                    abortReasonRef.compareAndSet(SyncAbortReason.NONE, failAbort)
                                                                } else {
                                                                    // Keep group dirty so failed media files retry on next sync instead of silently dropping.
                                                                    hadGroupWriteFailures.set(true)
                                                                }
                                                            }
                                                            val doneMedia = mediaProcessedCounter.incrementAndGet()
                                                            val mediaFrac = (0.22f + 0.56f * (doneMedia.toFloat() / totalMediaToProcess.coerceAtLeast(1).toFloat())).coerceIn(0.22f, 0.78f)
                                                            onGroupProgress(group, displayName, "Uploading media $doneMedia/$totalMediaToProcess...", mediaFrac, doneMedia, totalMediaToProcess)
                                                        }
                                                    }
                                                }.awaitAll()
                                            }
                                            if (abortReasonRef.get() != SyncAbortReason.NONE) break
                                        }
                                    }

                                    val postMediaAbort = resolveAbortReason()
                                    if (postMediaAbort != SyncAbortReason.NONE) {
                                        abortReasonRef.compareAndSet(SyncAbortReason.NONE, postMediaAbort)
                                        return@runCatching
                                    }

                                    val nowMs = System.currentTimeMillis()
                                    val groupMessagesDrivePath = "$safeGroupFolder/${HtmlStorageWriter.MESSAGES_FILE_NAME}"
                                    val missingGroupHtmlLink = cachedDriveUrls[groupMessagesDrivePath].isNullOrBlank()
                                    val groupHasRecentUnlinkedMedia = !isHtmlMigrationOnly && groupMessages.any { msg ->
                                        (nowMs - msg.timestamp) <= 10 * 60_000L && msg.attachments.any { att ->
                                            val cleanRel = att.relativePath.replace('\\', '/').trimStart('/')
                                            val drivePath = "$safeGroupFolder/$cleanRel"
                                            att.driveFileId.isNullOrBlank() && cachedDriveUrls[drivePath].isNullOrBlank()
                                        }
                                    }
                                    val isGroupIncognito = incognitoByGroup[group] == true
                                    if (!isHtmlMigrationOnly && !isGroupIncognito && (uploadedNewFilesInGroups.contains(group) || groupHasRecentUnlinkedMedia || missingGroupHtmlLink)) {
                                        groupsMissingMediaIds[group] = safeGroupFolder
                                    }

                                    onGroupProgress(group, displayName, "Uploading messages.html...", 0.85f, totalMediaToProcess, totalMediaToProcess)
                                    val groupThemeColors = themeColors.withGroupAccent(accentHexByGroup[group])
                                    val groupHtmlContent = HtmlGenerator.generateGroupMessagesHtml(
                                        groupName = displayName,
                                        messages = groupMessages,
                                        themeColors = groupThemeColors,
                                        forDrive = true,
                                        groupFolderName = safeGroupFolder,
                                        imageDataUriProvider = imageDataUriProvider,
                                        driveUrlsByPath = cachedDriveUrls,
                                        pinnedMessage = pinnedMessagesByGroup[group],
                                        groupFilters = filtersByGroup[group] ?: GroupFilterConfig.NONE,
                                        isIncognito = incognitoByGroup[group] == true
                                    )
                                    val groupHtmlWriteOk = writeOrUpdateSafFile(
                                        context = context,
                                        parentRef = groupFolderRef,
                                        displayName = HtmlStorageWriter.MESSAGES_FILE_NAME,
                                        mimeType = "text/html",
                                        content = groupHtmlContent,
                                        skipIfUnchanged = true,
                                        cachedFileHashes = cachedFileHashes,
                                        cacheKey = groupMessagesDrivePath,
                                        cachedFileUris = cachedFileUris,
                                        dirCacheKey = groupDirCacheKey,
                                        persistedDirDocIds = cachedDirDocIds,
                                        resolveFreshParent = {
                                            resolveOrCreateSafSubdir(
                                                context = context,
                                                parentRef = activeRootRefHolder.get(),
                                                name = safeGroupFolder,
                                                dirCacheKey = groupDirCacheKey,
                                                persistedDirDocIds = cachedDirDocIds
                                            )
                                        }
                                    )
                                    if (groupHtmlWriteOk) {
                                        syncedGroupNames.add(group)
                                        cachedFileUris[groupMessagesDrivePath]?.let { msgUriStr ->
                                            extractDriveFileIdFromUri(context, Uri.parse(msgUriStr))?.let { fid ->
                                                discoveredFileIds[groupMessagesDrivePath] = fid
                                                cachedDriveUrls[groupMessagesDrivePath] = "https://drive.google.com/file/d/$fid/view"
                                            }
                                        }
                                    } else {
                                        hadGroupWriteFailures.set(true)
                                    }
                                    val doneCount = completedStepsCounter.incrementAndGet()
                                    onGroupProgress(group, displayName, if (groupHtmlWriteOk) "Synced" else "Retry queued", 1.0f, totalMediaToProcess, totalMediaToProcess)
                                    onProgress("Updated $displayName", displayName, doneCount, totalSteps)
                                }.onFailure {
                                    hadGroupWriteFailures.set(true)
                                }
                            }
                        }
                    }.awaitAll()
                }
                abortReason = abortReasonRef.get().takeIf { it != SyncAbortReason.NONE } ?: resolveAbortReason()

                // 2. Single-call Apps Script Drive ID resolution (at most ONCE per sync batch, ONLY if a group
                //    folder's messages.html Drive ID or newly uploaded media Drive ID is missing).
                val cleanWebAppUrl = webAppUrl?.trim()?.takeIf {
                    it.startsWith("https://", ignoreCase = true)
                }
                var updatedIndexLinks = false
                if (abortReason == SyncAbortReason.NONE && (isManualForce || shouldContinue()) && !cleanWebAppUrl.isNullOrBlank() && groupsMissingMediaIds.isNotEmpty()) {
                    val linkResolveFrac = ((processGroups.size + 0.35f) / totalSteps.toFloat()).coerceIn(0.08f, 0.94f)
                    onOverallFraction("Resolving Drive links...", processGroups.firstOrNull().orEmpty(), processGroups.size, totalSteps, linkResolveFrac)
                    if (uploadedNewFilesInGroups.isNotEmpty()) {
                        onProgress("Resolving Drive links...", processGroups.firstOrNull().orEmpty(), processGroups.size, totalSteps)
                        delay(150L)
                    }
                    abortReason = resolveAbortReason()
                    if (abortReason == SyncAbortReason.NONE) {
                        val missingFolders = groupsMissingMediaIds.values.distinct()
                        val (remoteIds, remoteLinks) = resolveBatchLinksViaWebApp(
                            webAppUrl = cleanWebAppUrl,
                            groupFolderNames = missingFolders,
                            forceRefresh = uploadedNewFilesInGroups.isNotEmpty() || isManualForce
                        )
                        val groupsNeedingHtmlRewrite = LinkedHashSet<String>()
                        if (remoteIds.isNotEmpty()) {
                            discoveredFileIds.putAll(remoteIds)
                            for ((path, fid) in remoteIds) {
                                val url = "https://drive.google.com/file/d/$fid/view"
                                if (cachedDriveUrls[path] != url) {
                                    cachedDriveUrls[path] = url
                                    if (path.endsWith("/${HtmlStorageWriter.MESSAGES_FILE_NAME}", ignoreCase = true)) {
                                        updatedIndexLinks = true
                                    }
                                    val folderPrefix = path.substringBefore('/')
                                    val folderPrefixNorm = normalizeFolderMatchKey(folderPrefix)
                                    groupsMissingMediaIds.entries.firstOrNull {
                                        normalizeFolderMatchKey(it.value) == folderPrefixNorm
                                    }?.let { matchedEntry ->
                                        groupsNeedingHtmlRewrite.add(matchedEntry.key)
                                        val tail = path.substringAfter('/', "")
                                        if (tail.isNotEmpty()) {
                                            cachedDriveUrls["${matchedEntry.value}/$tail"] = url
                                        }
                                    }
                                }
                            }
                        }
                        if (remoteLinks.isNotEmpty()) {
                            for ((path, url) in remoteLinks) {
                                if (cachedDriveUrls[path] != url) {
                                    cachedDriveUrls[path] = url
                                    if (path.endsWith("/${HtmlStorageWriter.MESSAGES_FILE_NAME}", ignoreCase = true)) {
                                        updatedIndexLinks = true
                                    }
                                    val folderPrefix = path.substringBefore('/')
                                    val folderPrefixNorm = normalizeFolderMatchKey(folderPrefix)
                                    groupsMissingMediaIds.entries.firstOrNull {
                                        normalizeFolderMatchKey(it.value) == folderPrefixNorm
                                    }?.let { matchedEntry ->
                                        groupsNeedingHtmlRewrite.add(matchedEntry.key)
                                        val tail = path.substringAfter('/', "")
                                        if (tail.isNotEmpty()) {
                                            cachedDriveUrls["${matchedEntry.value}/$tail"] = url
                                        }
                                    }
                                }
                            }
                        }
                        if (groupsNeedingHtmlRewrite.isNotEmpty()) {
                            val rewriteFrac = ((processGroups.size + 0.60f) / totalSteps.toFloat()).coerceIn(0.10f, 0.96f)
                            onOverallFraction("Linking media in HTML...", "", processGroups.size, totalSteps, rewriteFrac)
                            coroutineScope {
                                groupsNeedingHtmlRewrite.map { group ->
                                    async(Dispatchers.IO) {
                                        groupSemaphore.withPermit {
                                            runCatching {
                                                val safeGroupFolder = groupsMissingMediaIds[group] ?: return@runCatching
                                                val groupFolderRef = resolveOrCreateSafSubdir(
                                                    context = context,
                                                    parentRef = activeRootRefHolder.get(),
                                                    name = safeGroupFolder,
                                                    dirCacheKey = "dir:$safeGroupFolder",
                                                    persistedDirDocIds = cachedDirDocIds
                                                ) ?: return@runCatching
                                                val displayName = displayNamesByGroup[group]?.takeIf { it.isNotBlank() } ?: group
                                                val groupThemeColors = themeColors.withGroupAccent(accentHexByGroup[group])
                                                val updatedHtml = HtmlGenerator.generateGroupMessagesHtml(
                                                    groupName = displayName,
                                                    messages = filteredMessagesByGroup[group].orEmpty(),
                                                    themeColors = groupThemeColors,
                                                    forDrive = true,
                                                    groupFolderName = safeGroupFolder,
                                                    imageDataUriProvider = imageDataUriProvider,
                                                    driveUrlsByPath = cachedDriveUrls,
                                                    pinnedMessage = pinnedMessagesByGroup[group],
                                                    groupFilters = filtersByGroup[group] ?: GroupFilterConfig.NONE,
                                                    isIncognito = incognitoByGroup[group] == true
                                                )
                                                writeOrUpdateSafFile(
                                                    context = context,
                                                    parentRef = groupFolderRef,
                                                    displayName = HtmlStorageWriter.MESSAGES_FILE_NAME,
                                                    mimeType = "text/html",
                                                    content = updatedHtml,
                                                    skipIfUnchanged = true,
                                                    cachedFileHashes = cachedFileHashes,
                                                    cacheKey = "$safeGroupFolder/${HtmlStorageWriter.MESSAGES_FILE_NAME}",
                                                    cachedFileUris = cachedFileUris
                                                )
                                            }
                                        }
                                    }
                                }.awaitAll()
                            }
                        }
                    }
                }

                // 3. Rebuild & sync lightweight group hub index.html AT MOST ONCE per batch (only if changed).
                val currentIndexSummarySig = computeIndexSummarySignature(
                    summaries = summaries,
                    themeColors = themeColors,
                    driveUrlsByPath = cachedDriveUrls
                )
                val canSkipIndexRebuild = !updatedIndexLinks &&
                    dirtyGroupsOnly != null &&
                    dirtyGroupsOnly.isNotEmpty() &&
                    cachedFileHashes[KEY_INDEX_SUMMARY_SIG] == currentIndexSummarySig &&
                    !cachedFileUris[HtmlStorageWriter.INDEX_FILE_NAME].isNullOrBlank()

                var indexHtmlContent: String? = null
                var indexWriteOk = true
                if (!canSkipIndexRebuild && abortReason == SyncAbortReason.NONE) {
                    val indexFrac = ((processGroups.size + 0.82f) / totalSteps.toFloat()).coerceIn(0.12f, 0.98f)
                    onOverallFraction("Updating index.html...", "", processGroups.size, totalSteps, indexFrac)
                    onProgress("Updating index.html...", "", processGroups.size, totalSteps)
                    val builtIndexHtml = HtmlGenerator.generateIndexHtml(
                        groups = summaries,
                        messagesByGroup = filteredMessagesByGroup,
                        themeColors = themeColors,
                        forDrive = true,
                        imageDataUriProvider = imageDataUriProvider,
                        driveUrlsByPath = cachedDriveUrls
                    )
                    indexHtmlContent = builtIndexHtml
                    indexWriteOk = writeOrUpdateSafFile(
                        context = context,
                        parentRef = activeRootRefHolder.get(),
                        displayName = HtmlStorageWriter.INDEX_FILE_NAME,
                        mimeType = "text/html",
                        content = builtIndexHtml,
                        skipIfUnchanged = true,
                        cachedFileHashes = cachedFileHashes,
                        cacheKey = HtmlStorageWriter.INDEX_FILE_NAME,
                        cachedFileUris = cachedFileUris,
                        dirCacheKey = ROOT_SUBFOLDER_DIR_CACHE_KEY,
                        persistedDirDocIds = cachedDirDocIds,
                        resolveFreshParent = {
                            resolveRootSafDir(
                                context = context,
                                treeUri = treeUri,
                                createMissingSubfolder = true,
                                persistedDirDocIds = cachedDirDocIds
                            )?.also { activeRootRefHolder.set(it) }
                        }
                    )
                    if (indexWriteOk) {
                        cachedFileHashes[KEY_INDEX_SUMMARY_SIG] = currentIndexSummarySig
                    }
                    // Deduplicate any pre-existing duplicate _wa_gas_runtime.json in Drive root once per session
                    if (sessionVerifiedUniqueDirKeys.add("__gas_runtime_dedup__")) {
                        cachedFileUris.remove(DriveLinkerScript.GAS_RUNTIME_FILE_NAME)
                        findBestMatchingSafFile(
                            context = context,
                            parentRef = activeRootRefHolder.get(),
                            displayName = DriveLinkerScript.GAS_RUNTIME_FILE_NAME,
                            cachedFileUris = cachedFileUris,
                            fileCacheKey = DriveLinkerScript.GAS_RUNTIME_FILE_NAME
                        )
                    }
                    // Sync zero-touch GAS runtime bundle so any deployed Web App auto-updates UI/CSS/JS without user interference
                    writeOrUpdateSafFile(
                        context = context,
                        parentRef = activeRootRefHolder.get(),
                        displayName = DriveLinkerScript.GAS_RUNTIME_FILE_NAME,
                        mimeType = "application/json",
                        content = DriveLinkerScript.buildGasRuntimeJson(),
                        skipIfUnchanged = true,
                        cachedFileHashes = cachedFileHashes,
                        cacheKey = DriveLinkerScript.GAS_RUNTIME_FILE_NAME,
                        cachedFileUris = cachedFileUris,
                        dirCacheKey = ROOT_SUBFOLDER_DIR_CACHE_KEY,
                        persistedDirDocIds = cachedDirDocIds
                    )
                }

                // 4. Never write `.gs` files into Google Drive. Evict any legacy `.gs` cache keys and
                //    clean up any leftover plain-text WADriveSync_Linker*.gs files once per tree (or on full sync).
                val hadStaleScriptCacheKey = cachedFileHashes.keys.any { isDisallowedDriveSyncFileName(it) } ||
                    cachedFileUris.keys.any { isDisallowedDriveSyncFileName(it) } ||
                    cachedDriveUrls.keys.any { isDisallowedDriveSyncFileName(it) }
                if (hadStaleScriptCacheKey) {
                    cachedFileHashes.keys.removeAll { isDisallowedDriveSyncFileName(it) }
                    cachedFileUris.keys.removeAll { isDisallowedDriveSyncFileName(it) }
                    cachedDriveUrls.keys.removeAll { isDisallowedDriveSyncFileName(it) }
                }
                val syncPrefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val needsLegacyGsCleanup = abortReason == SyncAbortReason.NONE && (
                    syncPrefs.getString(KEY_LEGACY_GS_CLEANED_TREE_URI, null) != treeUri.toString() ||
                        dirtyGroupsOnly == null ||
                        hadStaleScriptCacheKey
                    )
                if (needsLegacyGsCleanup) {
                    runCatching {
                        cleanupLegacyPlainTextScriptFilesInSafRootRef(context, activeRootRefHolder.get())
                        cleanupLegacyPlainTextScriptFilesInLocalRoot(context, htmlWriter)
                        syncPrefs.edit().putString(KEY_LEGACY_GS_CLEANED_TREE_URI, treeUri.toString()).apply()
                    }
                }

                val hasPendingUnlinkedMedia = uploadedNewFilesInGroups.any { groupName ->
                    val safeGroupFolder = folderNamesByGroup[groupName]?.takeIf { it.isNotBlank() }
                        ?: HtmlGenerator.sanitizeFolderName(groupName)
                    filteredMessagesByGroup[groupName].orEmpty().any { msg ->
                        msg.attachments.any { att ->
                            val cleanRel = att.relativePath.replace('\\', '/').trimStart('/')
                            val drivePath = "$safeGroupFolder/$cleanRel"
                            att.driveFileId.isNullOrBlank() && cachedDriveUrls[drivePath].isNullOrBlank()
                        }
                    }
                }

                val activeFolderSet = summaries.mapTo(HashSet()) { it.folderName.trim().lowercase(Locale.ROOT) }
                val prunedDriveUrls = pruneCacheMapForActiveFolders(
                    entries = cachedDriveUrls,
                    activeFoldersLower = activeFolderSet,
                    maxEntries = MAX_CACHED_FILE_ENTRIES,
                    isDirKey = false
                )
                val prunedFileHashes = pruneCacheMapForActiveFolders(
                    entries = cachedFileHashes,
                    activeFoldersLower = activeFolderSet,
                    maxEntries = MAX_CACHED_FILE_ENTRIES,
                    isDirKey = false
                )
                val prunedFileUris = pruneCacheMapForActiveFolders(
                    entries = cachedFileUris,
                    activeFoldersLower = activeFolderSet,
                    maxEntries = MAX_CACHED_FILE_ENTRIES,
                    isDirKey = false
                )
                val prunedDirDocIds = pruneCacheMapForActiveFolders(
                    entries = cachedDirDocIds,
                    activeFoldersLower = activeFolderSet,
                    maxEntries = MAX_CACHED_DIR_ENTRIES,
                    isDirKey = true
                )
                saveTreeCachesBatchIfChanged(
                    context = context,
                    treeUri = treeUri,
                    initialDriveUrls = initialDriveUrls,
                    finalDriveUrls = prunedDriveUrls,
                    initialFileHashes = initialFileHashes,
                    finalFileHashes = prunedFileHashes,
                    initialFileUris = initialFileUris,
                    finalFileUris = prunedFileUris,
                    initialDirDocIds = initialDirDocIds,
                    finalDirDocIds = prunedDirDocIds
                )
                val linkerConnected = (indexHtmlContent?.let { hasActiveDriveLinksInIndexHtml(it) }
                    ?: isDriveLinkerConnected(context)) || discoveredFileIds.isNotEmpty()
                val allWritesSucceeded = abortReason == SyncAbortReason.NONE && indexWriteOk && !hadGroupWriteFailures.get()
                if (allWritesSucceeded) {
                    onOverallFraction("Drive sync complete", "", totalSteps, totalSteps, 1.0f)
                    onProgress("Drive sync complete", "", totalSteps, totalSteps)
                    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                        .putLong(KEY_LAST_SYNC_TIME, System.currentTimeMillis())
                        .putBoolean(KEY_DRIVE_LINKER_CONNECTED, linkerConnected)
                        .apply()
                }
                SyncRunResult(
                    success = allWritesSucceeded,
                    discoveredFileIdsByDrivePath = discoveredFileIds,
                    resolvedUrlsByDrivePath = cachedDriveUrls,
                    hasPendingUnlinkedMedia = hasPendingUnlinkedMedia || !allWritesSucceeded,
                    thermalPaused = abortReason == SyncAbortReason.OVERHEAT,
                    abortReason = abortReason,
                    syncedGroupNames = syncedGroupNames.toSet(),
                    errorMessage = when {
                        abortReason == SyncAbortReason.UNPLUGGED -> "Aborted: charger unplugged"
                        abortReason == SyncAbortReason.OVERHEAT -> "Paused: thermal overheat protection"
                        !indexWriteOk -> "Failed to write index.html to Drive folder"
                        hadGroupWriteFailures.get() -> "Failed to write one or more group HTML files to Drive folder"
                        else -> null
                    }
                )
            }.getOrElse { err ->
                SyncRunResult(false, errorMessage = err.message ?: "Drive sync error")
            }
        }
    }

    /**
     * Clears media files inside a group's Drive subfolders while preserving the group folder itself
     * (and any external Drive File ID for messages.html).
     */
    suspend fun clearGroupMediaInDrive(
        context: Context,
        folderName: String
    ): Boolean = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val treeUri = getPersistedTreeUri(context) ?: return@withLock false
            val rootDoc = resolveRootDocumentFile(context) ?: return@withLock false
            if (!rootDoc.canWrite()) return@withLock false

            runCatching {
                val matchingGroupDocs = findMatchingSubdirectories(rootDoc, folderName)
                if (matchingGroupDocs.isEmpty()) return@runCatching true

                for (groupDoc in matchingGroupDocs) {
                    for (categoryName in MediaCategory.ALL_FOLDER_NAMES) {
                        val subDirs = findMatchingSubdirectories(groupDoc, categoryName)
                        for (subDir in subDirs) {
                            subDir.listFiles().forEach { child ->
                                if (child.isFile) {
                                    runCatching { child.delete() }
                                }
                            }
                        }
                    }
                }
                true
            }.getOrDefault(false)
        }
    }

    /**
     * Removes specific orphaned media files (given as `<CategoryFolder>/<FileName>`) from a group's
     * Drive folder when individual messages are deleted locally.
     */
    suspend fun deleteGroupMediaFilesInDrive(
        context: Context,
        folderName: String,
        relativePaths: List<String>
    ): Boolean = withContext(Dispatchers.IO) {
        if (relativePaths.isEmpty()) return@withContext true
        syncMutex.withLock {
            val treeUri = getPersistedTreeUri(context) ?: return@withLock false
            val rootDoc = resolveRootDocumentFile(context) ?: return@withLock false
            if (!rootDoc.canWrite()) return@withLock false

            runCatching {
                val matchingGroupDocs = findMatchingSubdirectories(rootDoc, folderName)
                if (matchingGroupDocs.isEmpty()) return@runCatching true

                val targetsByCategory = relativePaths
                    .mapNotNull { rel ->
                        val cleanRel = HtmlGenerator.sanitizeRelativePath(rel)
                        val parts = cleanRel.split('/', limit = 2)
                        if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                            parts[0] to parts[1]
                        } else {
                            null
                        }
                    }
                    .groupBy({ it.first }, { it.second.lowercase() })

                for (groupDoc in matchingGroupDocs) {
                    for ((categoryName, fileNamesLower) in targetsByCategory) {
                        val nameSet = fileNamesLower.toSet()
                        for (subDir in findMatchingSubdirectories(groupDoc, categoryName)) {
                            subDir.listFiles().forEach { child ->
                                val childName = child.name?.trim()?.lowercase()
                                if (child.isFile && childName != null && childName in nameSet) {
                                    runCatching { child.delete() }
                                }
                            }
                        }
                    }
                }
                true
            }.getOrDefault(false)
        }
    }

    /**
     * Moves/archives a deleted group's Drive folder into "<root>/deleted groups/<group>".
     * Tries DocumentsContract.moveDocument first when no name collision exists, then falls back
     * to a recursive copy-then-delete transfer for SAF providers (such as Drive) that disallow moves.
     */
    suspend fun archiveGroupFolderToDeletedGroups(
        context: Context,
        folderName: String
    ): Boolean = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val treeUri = getPersistedTreeUri(context) ?: return@withLock false
            val rootDoc = resolveRootDocumentFile(context) ?: return@withLock false
            if (!rootDoc.canWrite()) return@withLock false

            runCatching {
                val matchingGroupDocs = findMatchingSubdirectories(rootDoc, folderName)
                if (matchingGroupDocs.isEmpty()) return@runCatching true

                if (sessionDirCacheTreeUri != treeUri.toString()) {
                    sessionDirCache.clear()
                    sessionDirCacheTreeUri = treeUri.toString()
                }
                val dirCache = sessionDirCache
                val cachedFileUris = loadCachedFileUris(context, treeUri)
                val deletedGroupsDoc = getOrCreateSubdirectory(
                    parent = rootDoc,
                    name = DELETED_GROUPS_FOLDER_NAME,
                    dirCache = dirCache
                ) ?: return@runCatching false

                var allArchived = true
                for (groupDoc in matchingGroupDocs) {
                    if (groupDoc.uri == deletedGroupsDoc.uri) continue
                    val rawBaseName = groupDoc.name?.trim()?.ifBlank { folderName } ?: folderName
                val existingMatchesInArchive = deletedGroupsDoc.listFiles().filter {
                    it.isDirectory && !it.name.isNullOrBlank() &&
                        normalizeFolderMatchKey(it.name!!) == normalizeFolderMatchKey(rawBaseName)
                }
                // Deduplicate any pre-existing duplicate folders in deleted groups/ (keep newest)
                if (existingMatchesInArchive.size > 1) {
                    val sortedArchiveDups = existingMatchesInArchive.sortedByDescending { it.lastModified() }
                    for (dup in sortedArchiveDups.drop(1)) {
                        runCatching { deleteDocumentRecursively(dup) }
                    }
                }
                val existingInArchive = existingMatchesInArchive.isNotEmpty()
                val targetName = rawBaseName

                    var movedCleanly = false
                    if (!existingInArchive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        val movedUri = runCatching {
                            DocumentsContract.moveDocument(
                                context.contentResolver,
                                groupDoc.uri,
                                rootDoc.uri,
                                deletedGroupsDoc.uri
                            )
                        }.getOrNull()
                        if (movedUri != null) {
                            movedCleanly = true
                        }
                    }

                    if (!movedCleanly) {
                        val targetFolderDoc = getOrCreateSubdirectory(deletedGroupsDoc, targetName, dirCache)
                        if (targetFolderDoc != null && copyDocumentTree(context, groupDoc, targetFolderDoc, dirCache)) {
                            val deletedOld = deleteDocumentRecursively(groupDoc)
                            if (!deletedOld) {
                                allArchived = false
                            }
                        } else {
                            allArchived = false
                        }
                    }
                }
                // Evict only caches belonging to the archived group instead of invalidating unrelated groups
                val prefixDot = "dir:$folderName"
                val normTarget = normalizeFolderMatchKey(folderName)
                sessionDirCache.keys.removeAll { key -> key.contains(folderName, ignoreCase = true) }
                sessionSafDirCache.keys.removeAll { key ->
                    key.equals(prefixDot, ignoreCase = true) ||
                        key.startsWith("$prefixDot/", ignoreCase = true)
                }
                val persistedDirIds = loadCachedDirDocIds(context, treeUri)
                if (persistedDirIds.keys.removeAll { key ->
                        key.equals(prefixDot, ignoreCase = true) ||
                            key.startsWith("$prefixDot/", ignoreCase = true)
                    }
                ) {
                    saveCachedDirDocIds(context, treeUri, persistedDirIds)
                }
                if (cachedFileUris.keys.removeAll { key ->
                        key.startsWith("$folderName/", ignoreCase = true) ||
                            key.startsWith("media:$folderName/", ignoreCase = true) ||
                            normalizeFolderMatchKey(key.substringBefore('/')).equals(normTarget, ignoreCase = true)
                    }
                ) {
                    saveCachedFileUris(context, treeUri, cachedFileUris)
                }
                allArchived
            }.getOrDefault(false)
        }
    }

    private fun copyDocumentTree(
        context: Context,
        sourceDir: DocumentFile,
        destDir: DocumentFile,
        dirCache: MutableMap<String, DocumentFile>
    ): Boolean {
        var allSuccess = true
        for (child in sourceDir.listFiles()) {
            val childName = child.name?.trim()?.takeIf { it.isNotBlank() } ?: continue
            if (child.isDirectory) {
                val subDest = getOrCreateSubdirectory(destDir, childName, dirCache)
                if (subDest == null || !copyDocumentTree(context, child, subDest, dirCache)) {
                    allSuccess = false
                }
            } else if (child.isFile) {
                if (!copyDocumentFileToDirectory(context, child, destDir, childName)) {
                    allSuccess = false
                }
            }
        }
        return allSuccess
    }

    private fun copyDocumentFileToDirectory(
        context: Context,
        sourceFileDoc: DocumentFile,
        destParent: DocumentFile,
        fileName: String
    ): Boolean {
        if (isDisallowedDriveSyncFileName(fileName)) {
            if (isLegacyPlainTextScriptFile(fileName, sourceFileDoc.type)) {
                runCatching { sourceFileDoc.delete() }
            }
            return true
        }
        return runCatching {
            val existing = findBestMatchingFile(destParent, fileName)
            val mimeType = sourceFileDoc.type?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
            val targetDoc = if (existing != null) {
                val overwrote = openTruncatingOutputStream(context, existing.uri)?.use { out ->
                    context.contentResolver.openInputStream(sourceFileDoc.uri)?.use { input ->
                        input.copyTo(out)
                    } ?: return false
                    out.flush()
                    true
                } ?: false
                if (overwrote) return true
                runCatching { existing.delete() }
                destParent.createFile(mimeType, fileName) ?: return false
            } else {
                destParent.createFile(mimeType, fileName) ?: return false
            }

            openTruncatingOutputStream(context, targetDoc.uri)?.use { out ->
                context.contentResolver.openInputStream(sourceFileDoc.uri)?.use { input ->
                    input.copyTo(out)
                } ?: return false
                out.flush()
            } ?: return false
            true
        }.getOrDefault(false)
    }

    private fun deleteDocumentRecursively(doc: DocumentFile): Boolean {
        if (doc.isDirectory) {
            for (child in doc.listFiles()) {
                deleteDocumentRecursively(child)
            }
        }
        return runCatching { doc.delete() }.getOrDefault(false)
    }

    private fun normalizeFolderMatchKey(name: String): String {
        return NotificationParser.cleanBiDi(name)
            .trim()
            .replace(MULTI_SPACE_REGEX, " ")
            .lowercase()
    }

    private fun findMatchingSubdirectories(parent: DocumentFile, name: String): List<DocumentFile> {
        val trimmedName = name.trim()
        val matchKey = normalizeFolderMatchKey(trimmedName)
        val allDirs = parent.listFiles().filter { it.isDirectory && !it.name.isNullOrBlank() }
        val exactMatches = allDirs.filter { it.name!!.trim() == trimmedName }
        if (exactMatches.isNotEmpty()) return exactMatches
        return allDirs.filter { normalizeFolderMatchKey(it.name!!) == matchKey }
    }

    private fun findBestMatchingFile(
        parent: DocumentFile,
        displayName: String,
        context: Context? = null,
        cachedFileUris: MutableMap<String, String>? = null,
        fileCacheKey: String? = null
    ): DocumentFile? {
        val trimmed = displayName.trim()
        if (context != null && cachedFileUris != null && !fileCacheKey.isNullOrBlank()) {
            val cachedUriStr = cachedFileUris[fileCacheKey]
            if (!cachedUriStr.isNullOrBlank()) {
                val cachedDoc = runCatching {
                    DocumentFile.fromSingleUri(context, Uri.parse(cachedUriStr))
                }.getOrNull()
                if (cachedDoc != null &&
                    cachedDoc.exists() &&
                    cachedDoc.isFile &&
                    cachedDoc.name?.trim().equals(trimmed, ignoreCase = true)
                ) {
                    return cachedDoc
                }
                cachedFileUris.remove(fileCacheKey)
            }
        }
        val files = parent.listFiles().filter { it.isFile && !it.name.isNullOrBlank() }
        val exact = files.filter { it.name!!.trim() == trimmed }
        val matches = if (exact.isNotEmpty()) {
            exact
        } else {
            files.filter { it.name!!.trim().equals(trimmed, ignoreCase = true) }
        }
        if (matches.isEmpty()) return null
        matches.drop(1).forEach { dup -> runCatching { dup.delete() } }
        val primary = matches.first()
        if (cachedFileUris != null && !fileCacheKey.isNullOrBlank()) {
            cachedFileUris[fileCacheKey] = primary.uri.toString()
        }
        return primary
    }

    private val subdirCreationLock = Any()

    private fun getOrCreateSubdirectory(
        parent: DocumentFile,
        name: String,
        dirCache: MutableMap<String, DocumentFile>,
        context: Context? = null
    ): DocumentFile? = synchronized(subdirCreationLock) {
        val trimmedName = name.trim()
        val exactCacheKey = "${parent.uri}|exact:$trimmedName"
        val matchKey = normalizeFolderMatchKey(trimmedName)
        val normCacheKey = "${parent.uri}|norm:$matchKey"

        dirCache[exactCacheKey]?.let { cached ->
            if (cached.exists() && cached.isDirectory && cached.canWrite()) return@synchronized cached
            dirCache.remove(exactCacheKey)
            dirCache.remove(normCacheKey)
        }
        dirCache[normCacheKey]?.let { cached ->
            if (cached.exists() && cached.isDirectory && cached.canWrite()) {
                dirCache[exactCacheKey] = cached
                return@synchronized cached
            }
            dirCache.remove(exactCacheKey)
            dirCache.remove(normCacheKey)
        }

        val matchingDirs = findMatchingSubdirectories(parent, trimmedName)
        if (matchingDirs.isNotEmpty()) {
            val ordered = if (matchingDirs.size > 1) {
                matchingDirs.sortedWith(
                    compareByDescending<DocumentFile> { dir ->
                        if (runCatching { dir.findFile(HtmlStorageWriter.MESSAGES_FILE_NAME) != null }.getOrDefault(false)) 1 else 0
                    }.thenByDescending { dir ->
                        runCatching { dir.listFiles().size }.getOrDefault(0)
                    }
                )
            } else {
                matchingDirs
            }
            val primary = ordered.first()
            if (ordered.size > 1) {
                val primaryFiles = runCatching { primary.listFiles().toList() }.getOrDefault(emptyList())
                val seenPrimaryNames = HashSet<String>(primaryFiles.size)
                for (pf in primaryFiles) {
                    if (pf.isDirectory) continue
                    val pName = pf.name?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: continue
                    if (!seenPrimaryNames.add(pName)) {
                        runCatching { pf.delete() }
                    }
                }
                ordered.drop(1).forEach { dup ->
                    val dupFiles = runCatching { dup.listFiles().toList() }.getOrDefault(emptyList())
                    for (child in dupFiles) {
                        if (child.isDirectory) continue
                        val childName = child.name?.trim()?.takeIf { it.isNotBlank() } ?: continue
                        if (isDisallowedDriveSyncFileName(childName)) {
                            if (isLegacyPlainTextScriptFile(childName, child.type)) {
                                runCatching { child.delete() }
                            }
                            continue
                        }
                        val lowerName = childName.lowercase()
                        if (lowerName in seenPrimaryNames) {
                            runCatching { child.delete() }
                        } else if (context != null) {
                            val mime = child.type ?: "application/octet-stream"
                            runCatching {
                                val targetDoc = primary.createFile(mime, childName) ?: return@runCatching false
                                val ok = context.contentResolver.openInputStream(child.uri)?.use { input ->
                                    openTruncatingOutputStream(context, targetDoc.uri)?.use { out ->
                                        input.copyTo(out)
                                        out.flush()
                                        true
                                    } ?: false
                                } ?: false
                                if (ok) {
                                    seenPrimaryNames.add(lowerName)
                                    runCatching { child.delete() }
                                } else {
                                    runCatching { targetDoc.delete() }
                                }
                                ok
                            }
                        }
                    }
                    if (runCatching { dup.listFiles().isEmpty() }.getOrDefault(false)) {
                        runCatching { dup.delete() }
                    }
                }
            }
            dirCache[exactCacheKey] = primary
            dirCache[normCacheKey] = primary
            return@synchronized primary
        }

        val created = parent.createDirectory(trimmedName)
        if (created != null) {
            dirCache[exactCacheKey] = created
            dirCache[normCacheKey] = created
        }
        created
    }

    private fun computeBytesSha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(bytes)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun openTruncatingOutputStream(context: Context, uri: Uri) =
        runCatching { context.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
            ?: runCatching { context.contentResolver.openOutputStream(uri, "rwt") }.getOrNull()
            ?: runCatching { context.contentResolver.openOutputStream(uri, "w") }.getOrNull()
            ?: runCatching { context.contentResolver.openOutputStream(uri) }.getOrNull()

    private fun copyStreamInterruptible(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        shouldContinue: () -> Boolean
    ): Boolean {
        val buf = ByteArray(64 * 1024)
        while (true) {
            if (!shouldContinue()) return false
            val read = input.read(buf)
            if (read < 0) break
            if (read > 0) {
                output.write(buf, 0, read)
            }
        }
        output.flush()
        return shouldContinue()
    }

    private fun resolveMimeType(file: File): String {
        val ext = MediaSyncHelper.extractDocumentExtension(file.name)
            .ifBlank { file.extension.lowercase() }
        MediaSyncHelper.resolveMimeTypeForExtension(ext)?.let { return it }
        val fromMap = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        if (!fromMap.isNullOrBlank()) return fromMap
        return "application/octet-stream"
    }

    suspend fun detectDriveLinkerConnected(context: Context): Boolean = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val treeUri = getPersistedTreeUri(context)
                ?: return@withLock run {
                    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                        .putBoolean(KEY_DRIVE_LINKER_CONNECTED, false)
                        .apply()
                    false
                }
            val rootDoc = resolveRootDocumentFile(context)
                ?: return@withLock isDriveLinkerConnected(context)
            if (!rootDoc.canRead()) {
                return@withLock isDriveLinkerConnected(context)
            }
            val indexDoc = findBestMatchingFile(rootDoc, HtmlStorageWriter.INDEX_FILE_NAME)
            val connected = if (indexDoc == null) {
                false
            } else {
                val indexHtml = readDocumentText(context, indexDoc)
                    ?: return@withLock isDriveLinkerConnected(context)
                val discovered = extractDriveLinksFromHtml(indexHtml)
                if (discovered.isNotEmpty()) {
                    val merged = loadCachedDriveUrls(context, treeUri).toMutableMap()
                    merged.putAll(discovered)
                    saveCachedDriveUrls(context, treeUri, merged)
                }
                hasActiveDriveLinksInIndexHtml(indexHtml)
            }
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_DRIVE_LINKER_CONNECTED, connected)
                .apply()
            connected
        }
    }

    internal fun hasActiveDriveLinksInIndexHtml(indexHtml: String): Boolean {
        if (indexHtml.isBlank()) return false
        return ACTIVE_DRIVE_INDEX_HREF_REGEX.containsMatchIn(indexHtml)
    }

    internal fun extractDriveLinksFromHtml(html: String): Map<String, String> {
        if (html.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        ANCHOR_TAG_REGEX.findAll(html).forEach { match ->
            val attrs = match.groupValues[1]
            val hrefRaw = HREF_ATTR_REGEX.find(attrs)?.let {
                it.groupValues[1].ifEmpty { it.groupValues[2] }
            } ?: return@forEach
            val drivePathRaw = DATA_DRIVE_PATH_ATTR_REGEX.find(attrs)?.let {
                it.groupValues[1].ifEmpty { it.groupValues[2] }
            } ?: return@forEach
            val href = unescapeBasicHtmlEntities(hrefRaw).trim()
            val drivePath = unescapeBasicHtmlEntities(drivePathRaw).trim()
            if (drivePath.isNotEmpty() && isReusableDriveUrl(href)) {
                result[drivePath] = href
            }
        }
        return result
    }

    private val DRIVE_FILE_ID_REGEX = Regex("""^[a-zA-Z0-9_-]{18,64}$""")
    private val DRIVE_URL_FILE_ID_REGEX = Regex("""/file/d/([a-zA-Z0-9_-]+)|[?&]id=([a-zA-Z0-9_-]+)""")

    internal fun extractDriveFileIdFromUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val match = DRIVE_URL_FILE_ID_REGEX.find(url) ?: return null
        return match.groupValues[1].ifBlank { match.groupValues[2] }.takeIf { it.isNotBlank() }
    }

    internal fun extractDriveFileIdFromDocumentId(rawDocId: String?): String? {
        if (rawDocId.isNullOrBlank()) return null
        val trimmed = rawDocId.trim()
        extractDriveFileIdFromUrl(trimmed)?.let { return it }
        if (DRIVE_FILE_ID_REGEX.matches(trimmed)) return trimmed
        val docParamMatch = DOC_PARAM_REGEX.find(trimmed)
        if (docParamMatch != null) {
            val candidate = docParamMatch.groupValues[1].trim()
            if (!candidate.startsWith("encoded", ignoreCase = true) && DRIVE_FILE_ID_REGEX.matches(candidate)) {
                return candidate
            }
        }
        return null
    }

    private fun extractDriveFileIdFromUri(context: Context, uri: Uri): String? {
        val fromUri = extractDriveFileIdFromUrl(uri.toString())
        if (fromUri != null) return fromUri
        val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
        extractDriveFileIdFromDocumentId(docId)?.let { return it }
        // Some SAF providers don't expose raw Drive ID; caller falls back to Web App link lookup
        @Suppress("UNUSED_VARIABLE")
        val unused = context
        return null
    }

    private fun executeAppsScriptRequest(
        initialUrl: String,
        initialMethod: String = "GET",
        requestBody: okhttp3.RequestBody? = null
    ): String? {
        var currentUrl = initialUrl
        var currentMethod = initialMethod
        var currentBody = requestBody
        var redirects = 0
        val userAgent = "WADriveSync/${BuildConfig.VERSION_NAME} (Android)"

        while (redirects <= 8) {
            val reqBuilder = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", userAgent)
                .header("Accept", "application/json, text/plain, */*")
            if (currentMethod.equals("POST", ignoreCase = true) && currentBody != null) {
                reqBuilder.post(currentBody)
            } else {
                reqBuilder.get()
            }
            linkerHttpClient.newCall(reqBuilder.build()).execute().use { response ->
                val code = response.code
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    val location = response.header("Location")?.trim() ?: return null
                    val nextUrl = runCatching {
                        java.net.URL(java.net.URL(currentUrl), location).toString()
                    }.getOrNull() ?: return null
                    if (shouldConvertMethodToGetOnRedirect(currentMethod, code)) {
                        currentMethod = "GET"
                        currentBody = null
                    }
                    currentUrl = nextUrl
                    redirects++
                } else {
                    if (!response.isSuccessful) return null
                    return response.body?.string()
                }
            }
        }
        return null
    }

    /**
     * Resolves Drive file IDs & links in a single fast batch HTTP request to Apps Script
     * (`?action=links&groups=...` or `?action=links&group=...`), called at most once per sync batch.
     */
    private fun resolveBatchLinksViaWebApp(
        webAppUrl: String,
        groupFolderNames: List<String>,
        forceRefresh: Boolean = false
    ): Pair<Map<String, String>, Map<String, String>> {
        val cleanFolders = groupFolderNames.map { it.trim('/') }.filter { it.isNotBlank() }.distinct()
        if (cleanFolders.isEmpty()) return emptyMap<String, String>() to emptyMap()
        return runCatching {
            val base = webAppUrl.trim().substringBefore('?').trimEnd('/')
            val refreshParam = if (forceRefresh) "&refresh=1" else ""
            val endpoint = if (cleanFolders.size == 1) {
                val encodedGroup = URLEncoder.encode(cleanFolders.first(), StandardCharsets.UTF_8.name())
                    .replace("+", "%20")
                "$base?action=links&group=$encodedGroup$refreshParam"
            } else {
                val encodedGroups = URLEncoder.encode(cleanFolders.joinToString(","), StandardCharsets.UTF_8.name())
                    .replace("+", "%20")
                "$base?action=links&groups=$encodedGroups$refreshParam"
            }
            val body = executeAppsScriptRequest(endpoint) ?: return emptyMap<String, String>() to emptyMap()
            parseWebAppLinksResponse(body)
        }.getOrDefault(emptyMap<String, String>() to emptyMap())
    }

    internal fun parseWebAppLinksResponse(rawBody: String?): Pair<Map<String, String>, Map<String, String>> {
        val trimmed = rawBody?.trim().orEmpty()
        if (!trimmed.startsWith("{")) return emptyMap<String, String>() to emptyMap()
        val okFlag = JSON_OK_TRUE_REGEX.containsMatchIn(trimmed)
        if (!okFlag) return emptyMap<String, String>() to emptyMap()

        fun unescapeJsonString(raw: String): String {
            val sb = StringBuilder(raw.length)
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (c == '\\' && i + 1 < raw.length) {
                    when (val next = raw[i + 1]) {
                        '"', '\\', '/' -> { sb.append(next); i += 2 }
                        'n' -> { sb.append('\n'); i += 2 }
                        'r' -> { sb.append('\r'); i += 2 }
                        't' -> { sb.append('\t'); i += 2 }
                        'u' -> if (i + 5 < raw.length) {
                            val hex = raw.substring(i + 2, i + 6).toIntOrNull(16)
                            if (hex != null) {
                                sb.append(hex.toChar())
                                i += 6
                            } else {
                                sb.append(c); i++
                            }
                        } else {
                            sb.append(c); i++
                        }
                        else -> { sb.append(next); i += 2 }
                    }
                } else {
                    sb.append(c)
                    i++
                }
            }
            return sb.toString()
        }

        fun extractObjectEntries(sectionKey: String): Map<String, String> {
            val startRegex = Regex(""""$sectionKey"\s*:\s*\{""")
            val startMatch = startRegex.find(trimmed) ?: return emptyMap()
            var idx = startMatch.range.last + 1
            var inString = false
            var escaped = false
            var depth = 1
            val contentStart = idx
            while (idx < trimmed.length && depth > 0) {
                val ch = trimmed[idx]
                if (escaped) {
                    escaped = false
                } else if (ch == '\\' && inString) {
                    escaped = true
                } else if (ch == '"') {
                    inString = !inString
                } else if (!inString) {
                    if (ch == '{') depth++
                    else if (ch == '}') depth--
                }
                idx++
            }
            if (depth != 0) return emptyMap()
            val body = trimmed.substring(contentStart, (idx - 1).coerceAtLeast(contentStart))
            val result = LinkedHashMap<String, String>()
            for (m in JSON_STRING_PAIR_REGEX.findAll(body)) {
                val k = unescapeJsonString(m.groupValues[1]).trim()
                val v = unescapeJsonString(m.groupValues[2]).trim()
                if (k.isNotBlank() && v.isNotBlank()) {
                    result[k] = v
                }
            }
            return result
        }

        val fileIds = LinkedHashMap<String, String>()
        val links = LinkedHashMap<String, String>()
        for ((path, fid) in extractObjectEntries("fileIds")) {
            if (DRIVE_FILE_ID_REGEX.matches(fid)) {
                fileIds[path] = fid
                links[path] = "https://drive.google.com/file/d/$fid/view"
            }
        }
        for ((path, href) in extractObjectEntries("links")) {
            if (isReusableDriveUrl(href)) {
                links[path] = href
                if (!fileIds.containsKey(path)) {
                    extractDriveFileIdFromUrl(href)?.let { fid -> fileIds[path] = fid }
                }
            }
        }
        return fileIds to links
    }

    private fun isReusableDriveUrl(href: String): Boolean {
        val lower = href.lowercase()
        return lower.startsWith("https://drive.google.com/file/d/") ||
            lower.startsWith("https://drive.google.com/drive/folders/") ||
            lower.startsWith("https://drive.google.com/open?id=")
    }

    private fun unescapeBasicHtmlEntities(value: String): String {
        if (!value.contains('&')) return value
        return HTML_ENTITY_REGEX.replace(value) { match ->
            when (match.groupValues[1]) {
                "amp" -> "&"
                "quot" -> "\""
                "lt" -> "<"
                "gt" -> ">"
                "#39", "apos" -> "'"
                else -> match.value
            }
        }
    }

    private fun readDocumentText(context: Context, doc: DocumentFile): String? {
        return runCatching {
            context.contentResolver.openInputStream(doc.uri)?.use { input ->
                input.readBytes().toString(StandardCharsets.UTF_8)
            }
        }.getOrNull()
    }

    private fun loadCachedDriveUrls(context: Context, treeUri: Uri): Map<String, String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cachedTreeUri = prefs.getString(KEY_CACHED_URLS_TREE_URI, null)
        if (cachedTreeUri != treeUri.toString()) {
            return emptyMap()
        }
        val rawJson = prefs.getString(KEY_CACHED_DRIVE_URLS_JSON, null) ?: return emptyMap()
        return runCatching {
            val json = JSONObject(rawJson)
            val map = LinkedHashMap<String, String>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = json.optString(key, "").trim()
                if (key.isNotBlank() && isReusableDriveUrl(value)) {
                    map[key] = value
                }
            }
            map
        }.getOrDefault(emptyMap())
    }

    internal fun pruneCacheMapForActiveFolders(
        entries: Map<String, String>,
        activeFoldersLower: Set<String>,
        maxEntries: Int,
        isDirKey: Boolean
    ): Map<String, String> {
        val result = LinkedHashMap<String, String>(minOf(entries.size, maxEntries))
        for ((rawKey, rawVal) in entries) {
            val key = rawKey.trim()
            val value = rawVal.trim()
            if (key.isEmpty() || value.isEmpty()) continue
            if (isDisallowedDriveSyncFileName(key)) continue
            if (activeFoldersLower.isNotEmpty() && !shouldRetainTreeCacheKey(key, activeFoldersLower, isDirKey)) {
                continue
            }
            result[key] = value
        }
        if (result.size <= maxEntries) return result
        val keepList = result.entries.toList().takeLast(maxEntries)
        val trimmed = LinkedHashMap<String, String>(keepList.size)
        for (entry in keepList) {
            trimmed[entry.key] = entry.value
        }
        return trimmed
    }

    private fun shouldRetainTreeCacheKey(
        key: String,
        activeFoldersLower: Set<String>,
        isDirKey: Boolean
    ): Boolean {
        val trimmedKey = key.trim()
        if (trimmedKey.isEmpty() || isDisallowedDriveSyncFileName(trimmedKey)) {
            return false
        }
        if (trimmedKey == ROOT_SUBFOLDER_DIR_CACHE_KEY ||
            trimmedKey == KEY_INDEX_SUMMARY_SIG ||
            trimmedKey.equals(HtmlStorageWriter.INDEX_FILE_NAME, ignoreCase = true)
        ) {
            return true
        }
        val strippedPrefix = when {
            trimmedKey.startsWith("media:", ignoreCase = true) -> trimmedKey.substring(6)
            trimmedKey.startsWith("dir:", ignoreCase = true) -> trimmedKey.substring(4)
            else -> trimmedKey
        }
        val normalized = strippedPrefix.replace('\\', '/').trimStart('/')
        if (normalized.isEmpty() || isDisallowedDriveSyncFileName(normalized)) {
            return false
        }
        val slashIdx = normalized.indexOf('/')
        if (slashIdx > 0) {
            val topSegment = normalized.substring(0, slashIdx).lowercase(Locale.ROOT)
            if (topSegment == ROOT_SUBFOLDER_DIR_CACHE_KEY.lowercase(Locale.ROOT)) {
                val remainder = normalized.substring(slashIdx + 1)
                val secondSlash = remainder.indexOf('/')
                val folderSeg = (if (secondSlash > 0) remainder.substring(0, secondSlash) else remainder)
                    .lowercase(Locale.ROOT)
                return folderSeg in activeFoldersLower ||
                    folderSeg == DELETED_GROUPS_FOLDER_NAME ||
                    folderSeg.equals(HtmlStorageWriter.INDEX_FILE_NAME, ignoreCase = true)
            }
            return topSegment in activeFoldersLower || topSegment == DELETED_GROUPS_FOLDER_NAME
        }
        val lower = normalized.lowercase(Locale.ROOT)
        if (isDirKey || trimmedKey.startsWith("dir:", ignoreCase = true)) {
            return lower in activeFoldersLower || lower == DELETED_GROUPS_FOLDER_NAME
        }
        return lower in activeFoldersLower || lower == DELETED_GROUPS_FOLDER_NAME
    }

    private fun saveTreeCachesBatchIfChanged(
        context: Context,
        treeUri: Uri,
        initialDriveUrls: Map<String, String>,
        finalDriveUrls: Map<String, String>,
        initialFileHashes: Map<String, String>,
        finalFileHashes: Map<String, String>,
        initialFileUris: Map<String, String>,
        finalFileUris: Map<String, String>,
        initialDirDocIds: Map<String, String>,
        finalDirDocIds: Map<String, String>
    ) {
        val filteredDriveUrls = finalDriveUrls.filter { (key, value) ->
            key.isNotBlank() && isReusableDriveUrl(value.trim())
        }
        val driveUrlsChanged = filteredDriveUrls != initialDriveUrls
        val fileHashesChanged = finalFileHashes != initialFileHashes
        val fileUrisChanged = finalFileUris != initialFileUris
        val dirDocIdsChanged = finalDirDocIds != initialDirDocIds
        if (!driveUrlsChanged && !fileHashesChanged && !fileUrisChanged && !dirDocIdsChanged) {
            return
        }
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_CACHED_URLS_TREE_URI, treeUri.toString())
        if (driveUrlsChanged) {
            val json = JSONObject()
            filteredDriveUrls.forEach { (k, v) -> json.put(k, v.trim()) }
            editor.putString(KEY_CACHED_DRIVE_URLS_JSON, json.toString())
        }
        if (fileHashesChanged) {
            val json = JSONObject()
            finalFileHashes.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) json.put(k, v.trim()) }
            editor.putString(KEY_CACHED_FILE_HASHES_JSON, json.toString())
        }
        if (fileUrisChanged) {
            val json = JSONObject()
            finalFileUris.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) json.put(k, v.trim()) }
            editor.putString(KEY_CACHED_DOC_URIS_JSON, json.toString())
        }
        if (dirDocIdsChanged) {
            val json = JSONObject()
            finalDirDocIds.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) json.put(k, v.trim()) }
            editor.putString(KEY_CACHED_DIR_DOC_IDS_JSON, json.toString())
        }
        editor.apply()
    }

    private fun saveCachedDriveUrls(
        context: Context,
        treeUri: Uri,
        urlsByDrivePath: Map<String, String>
    ) {
        val filtered = urlsByDrivePath.filter { (key, value) ->
            key.isNotBlank() && isReusableDriveUrl(value.trim())
        }
        val json = JSONObject()
        filtered.forEach { (key, value) ->
            json.put(key, value.trim())
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_CACHED_URLS_TREE_URI, treeUri.toString())
            .putString(KEY_CACHED_DRIVE_URLS_JSON, json.toString())
            .apply()
    }

    private fun loadCachedFileHashes(context: Context, treeUri: Uri): Map<String, String> =
        loadTreeScopedStringMap(context, treeUri, KEY_CACHED_FILE_HASHES_JSON)

    private fun saveCachedFileHashes(
        context: Context,
        treeUri: Uri,
        hashesByRelPath: Map<String, String>
    ) = saveTreeScopedStringMap(context, treeUri, KEY_CACHED_FILE_HASHES_JSON, hashesByRelPath)

    private fun loadCachedFileUris(context: Context, treeUri: Uri): MutableMap<String, String> =
        loadTreeScopedStringMap(context, treeUri, KEY_CACHED_DOC_URIS_JSON).toMutableMap()

    private fun saveCachedFileUris(
        context: Context,
        treeUri: Uri,
        urisByKey: Map<String, String>
    ) = saveTreeScopedStringMap(context, treeUri, KEY_CACHED_DOC_URIS_JSON, urisByKey)

    private fun loadCachedDirDocIds(context: Context, treeUri: Uri): MutableMap<String, String> =
        loadTreeScopedStringMap(context, treeUri, KEY_CACHED_DIR_DOC_IDS_JSON).toMutableMap()

    private fun saveCachedDirDocIds(
        context: Context,
        treeUri: Uri,
        docIdsByKey: Map<String, String>
    ) = saveTreeScopedStringMap(context, treeUri, KEY_CACHED_DIR_DOC_IDS_JSON, docIdsByKey)

    private fun isSafDirectoryWritable(context: Context, ref: SafDirRef): Boolean {
        val nowMs = System.currentTimeMillis()
        val cachedUntil = sessionWritableVerifiedUntilMs[ref.docId]
        if (cachedUntil != null && nowMs < cachedUntil) {
            return true
        }
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_FLAGS
        )
        val writable = runCatching {
            context.contentResolver.query(ref.uri, projection, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use false
                val mime = cursor.getString(0)
                val flags = if (cursor.isNull(1)) 0 else cursor.getInt(1)
                mime == DocumentsContract.Document.MIME_TYPE_DIR &&
                    (flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE) != 0
            } ?: false
        }.getOrDefault(false)
        if (writable) {
            sessionWritableVerifiedUntilMs[ref.docId] = nowMs + SAF_WRITABLE_CACHE_TTL_MS
        } else {
            sessionWritableVerifiedUntilMs.remove(ref.docId)
        }
        return writable
    }

    private fun queryFastFileMetadata(
        context: Context,
        uri: Uri,
        expectedName: String? = null
    ): SafChildEntry? {
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )
        return runCatching {
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val docId = cursor.getString(0).orEmpty().ifBlank {
                    runCatching { DocumentsContract.getDocumentId(uri) }.getOrDefault("")
                }
                val name = cursor.getString(1).orEmpty()
                val mime = cursor.getString(2).orEmpty()
                val size = if (cursor.isNull(3)) -1L else cursor.getLong(3)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR || name.isBlank()) return@use null
                if (!expectedName.isNullOrBlank() && !name.trim().equals(expectedName.trim(), ignoreCase = true)) {
                    return@use null
                }
                SafChildEntry(docId = docId, name = name, mimeType = mime, size = size, uri = uri)
            }
        }.getOrNull()
    }

    private fun querySafChildEntries(
        context: Context,
        treeUri: Uri,
        parentDocId: String
    ): List<SafChildEntry>? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )
        return runCatching {
            val out = ArrayList<SafChildEntry>()
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                while (cursor.moveToNext()) {
                    val docId = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else ""
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                    if (docId.isNotBlank() && name.isNotBlank()) {
                        out.add(
                            SafChildEntry(
                                docId = docId,
                                name = name,
                                mimeType = mime,
                                size = size,
                                uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                            )
                        )
                    }
                }
            }
            out
        }.getOrNull()
    }

    private fun createSafChildDocument(
        context: Context,
        parentRef: SafDirRef,
        mimeType: String,
        displayName: String
    ): SafChildEntry? {
        if (mimeType != DocumentsContract.Document.MIME_TYPE_DIR && isDisallowedDriveSyncFileName(displayName)) {
            return null
        }
        return runCatching {
            val createdUri = DocumentsContract.createDocument(
                context.contentResolver,
                parentRef.uri,
                mimeType,
                displayName
            ) ?: return@runCatching null
            val docId = runCatching { DocumentsContract.getDocumentId(createdUri) }.getOrDefault("")
            SafChildEntry(
                docId = docId,
                name = displayName,
                mimeType = mimeType,
                size = 0L,
                uri = createdUri
            )
        }.getOrNull()
    }

    private fun resolveRootSafDir(
        context: Context,
        treeUri: Uri,
        createMissingSubfolder: Boolean,
        persistedDirDocIds: MutableMap<String, String>
    ): SafDirRef? {
        val baseDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return null
        val baseRef = SafDirRef(
            treeUri = treeUri,
            docId = baseDocId,
            uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, baseDocId)
        )
        val subName = getPersistedSubfolderName(context)
            ?: return baseRef.takeIf { isSafDirectoryWritable(context, it) }
        return resolveOrCreateSafSubdir(
            context = context,
            parentRef = baseRef,
            name = subName,
            dirCacheKey = ROOT_SUBFOLDER_DIR_CACHE_KEY,
            persistedDirDocIds = persistedDirDocIds,
            createIfMissing = createMissingSubfolder
        )
    }

    internal fun isMatchingSafSubdirName(candidateName: String, targetName: String): Boolean {
        val trimmedTarget = targetName.trim()
        val trimmedCandidate = candidateName.trim()
        if (trimmedTarget.isEmpty() || trimmedCandidate.isEmpty()) return false
        return trimmedCandidate == trimmedTarget ||
            normalizeFolderMatchKey(trimmedCandidate) == normalizeFolderMatchKey(trimmedTarget)
    }

    internal fun selectMatchingSafSubdirs(
        allChildren: List<SafChildEntry>,
        targetName: String
    ): List<SafChildEntry> {
        val trimmedName = targetName.trim()
        if (trimmedName.isEmpty()) return emptyList()
        return allChildren.filter { entry ->
            entry.isDirectory && isMatchingSafSubdirName(entry.name, trimmedName)
        }
    }

    private fun resolveOrCreateSafSubdir(
        context: Context,
        parentRef: SafDirRef,
        name: String,
        dirCacheKey: String,
        persistedDirDocIds: MutableMap<String, String>,
        createIfMissing: Boolean = true,
        forceScanDuplicates: Boolean = false,
        trustPersistedCache: Boolean = false
    ): SafDirRef? = synchronized(lockForDirKey(dirCacheKey)) {
        val trimmedName = name.trim()
        val needsDupVerification = forceScanDuplicates || (!trustPersistedCache && !sessionVerifiedUniqueDirKeys.contains(dirCacheKey))
        if (!needsDupVerification) {
            sessionSafDirCache[dirCacheKey]?.let { cached ->
                if (isSafDirectoryWritable(context, cached)) return@synchronized cached
                sessionSafDirCache.remove(dirCacheKey)
            }
            persistedDirDocIds[dirCacheKey]?.let { persistedDocId ->
                val persistedRef = SafDirRef(
                    treeUri = parentRef.treeUri,
                    docId = persistedDocId,
                    uri = DocumentsContract.buildDocumentUriUsingTree(parentRef.treeUri, persistedDocId)
                )
                if (isSafDirectoryWritable(context, persistedRef)) {
                    sessionSafDirCache[dirCacheKey] = persistedRef
                    return@synchronized persistedRef
                }
                persistedDirDocIds.remove(dirCacheKey)
            }
        }

        val allChildren = querySafChildEntries(context, parentRef.treeUri, parentRef.docId)
        if (allChildren == null) {
            // Never create a duplicate subfolder (e.g. duplicate Images/Documents) on a transient SAF query failure!
            sessionSafDirCache[dirCacheKey]?.let { cached ->
                if (isSafDirectoryWritable(context, cached)) return@synchronized cached
            }
            persistedDirDocIds[dirCacheKey]?.let { persistedDocId ->
                val persistedRef = SafDirRef(
                    treeUri = parentRef.treeUri,
                    docId = persistedDocId,
                    uri = DocumentsContract.buildDocumentUriUsingTree(parentRef.treeUri, persistedDocId)
                )
                if (isSafDirectoryWritable(context, persistedRef)) {
                    sessionSafDirCache[dirCacheKey] = persistedRef
                    return@synchronized persistedRef
                }
            }
            return@synchronized null
        }
        val matchKey = normalizeFolderMatchKey(trimmedName)
        val matchingDirs = selectMatchingSafSubdirs(allChildren, trimmedName)
        if (matchingDirs.isNotEmpty()) {
            val ordered = if (matchingDirs.size > 1) {
                val childrenByDocId = matchingDirs.associate { entry ->
                    entry.docId to querySafChildEntries(context, parentRef.treeUri, entry.docId).orEmpty()
                }
                matchingDirs.sortedWith(
                    compareByDescending<SafChildEntry> { entry ->
                        val kids = childrenByDocId[entry.docId].orEmpty()
                        if (kids.any { it.isFile && it.name.equals(HtmlStorageWriter.MESSAGES_FILE_NAME, ignoreCase = true) }) 1 else 0
                    }.thenByDescending { entry ->
                        childrenByDocId[entry.docId]?.size ?: 0
                    }.thenByDescending { entry ->
                        if (entry.name.trim() == trimmedName) 1 else 0
                    }
                )
            } else {
                matchingDirs
            }
            val primaryEntry = ordered.first()
            val primaryRef = SafDirRef(parentRef.treeUri, primaryEntry.docId, primaryEntry.uri)
            if (ordered.size > 1) {
                val primaryChildren = querySafChildEntries(context, parentRef.treeUri, primaryEntry.docId).orEmpty()
                val primaryFiles = primaryChildren.filter { it.isFile && it.name.isNotBlank() }
                val primarySubdirsByNorm = primaryChildren
                    .filter { it.isDirectory && it.name.isNotBlank() }
                    .associateBy { normalizeFolderMatchKey(it.name) }
                    .toMutableMap()
                val seenPrimaryNames = HashSet<String>(primaryFiles.size)
                for (pf in primaryFiles) {
                    val pLower = pf.name.trim().lowercase()
                    if (!seenPrimaryNames.add(pLower)) {
                        runCatching { DocumentsContract.deleteDocument(context.contentResolver, pf.uri) }
                    }
                }
                ordered.drop(1).forEach { dupEntry ->
                    val dupChildren = querySafChildEntries(context, parentRef.treeUri, dupEntry.docId).orEmpty()
                    for (child in dupChildren) {
                        if (child.isDirectory) {
                            // Recursively merge duplicate nested media folders (e.g. duplicate Images/Documents inside duplicate group folder)
                            val subNorm = normalizeFolderMatchKey(child.name)
                            val targetSubEntry = primarySubdirsByNorm[subNorm]
                                ?: createSafChildDocument(
                                    context = context,
                                    parentRef = primaryRef,
                                    mimeType = DocumentsContract.Document.MIME_TYPE_DIR,
                                    displayName = child.name.trim()
                                )?.also { primarySubdirsByNorm[subNorm] = it }
                            if (targetSubEntry != null) {
                                val targetSubRef = SafDirRef(parentRef.treeUri, targetSubEntry.docId, targetSubEntry.uri)
                                val existingTargetSubNames = querySafChildEntries(context, parentRef.treeUri, targetSubRef.docId)
                                    .orEmpty()
                                    .filter { it.isFile && it.name.isNotBlank() }
                                    .mapTo(HashSet()) { it.name.trim().lowercase() }
                                val dupSubFiles = querySafChildEntries(context, parentRef.treeUri, child.docId).orEmpty()
                                for (sf in dupSubFiles) {
                                    if (!sf.isFile) continue
                                    val sfLower = sf.name.trim().lowercase()
                                    if (sfLower in existingTargetSubNames) {
                                        runCatching { DocumentsContract.deleteDocument(context.contentResolver, sf.uri) }
                                    } else {
                                        val moved = createSafChildDocument(
                                            context = context,
                                            parentRef = targetSubRef,
                                            mimeType = sf.mimeType.ifBlank { "application/octet-stream" },
                                            displayName = sf.name.trim()
                                        )
                                        if (moved != null) {
                                            val ok = runCatching {
                                                context.contentResolver.openInputStream(sf.uri)?.use { input ->
                                                    openTruncatingOutputStream(context, moved.uri)?.use { out ->
                                                        input.copyTo(out)
                                                        out.flush()
                                                        true
                                                    } ?: false
                                                } ?: false
                                            }.getOrDefault(false)
                                            if (ok) {
                                                existingTargetSubNames.add(sfLower)
                                                runCatching { DocumentsContract.deleteDocument(context.contentResolver, sf.uri) }
                                            } else {
                                                runCatching { DocumentsContract.deleteDocument(context.contentResolver, moved.uri) }
                                            }
                                        }
                                    }
                                }
                                if (querySafChildEntries(context, parentRef.treeUri, child.docId).orEmpty().isEmpty()) {
                                    runCatching { DocumentsContract.deleteDocument(context.contentResolver, child.uri) }
                                }
                            }
                            continue
                        }
                        if (isDisallowedDriveSyncFileName(child.name)) {
                            if (isLegacyPlainTextScriptFile(child.name, child.mimeType)) {
                                runCatching { DocumentsContract.deleteDocument(context.contentResolver, child.uri) }
                            }
                            continue
                        }
                        val lower = child.name.trim().lowercase()
                        if (lower in seenPrimaryNames) {
                            runCatching { DocumentsContract.deleteDocument(context.contentResolver, child.uri) }
                        } else {
                            val copied = createSafChildDocument(
                                context = context,
                                parentRef = primaryRef,
                                mimeType = child.mimeType.ifBlank { "application/octet-stream" },
                                displayName = child.name.trim()
                            )
                            if (copied != null) {
                                val ok = runCatching {
                                    context.contentResolver.openInputStream(child.uri)?.use { input ->
                                        openTruncatingOutputStream(context, copied.uri)?.use { out ->
                                            input.copyTo(out)
                                            out.flush()
                                            true
                                        } ?: false
                                    } ?: false
                                }.getOrDefault(false)
                                if (ok) {
                                    seenPrimaryNames.add(lower)
                                    runCatching { DocumentsContract.deleteDocument(context.contentResolver, child.uri) }
                                } else {
                                    runCatching { DocumentsContract.deleteDocument(context.contentResolver, copied.uri) }
                                }
                            }
                        }
                    }
                    if (querySafChildEntries(context, parentRef.treeUri, dupEntry.docId).orEmpty().isEmpty()) {
                        runCatching { DocumentsContract.deleteDocument(context.contentResolver, dupEntry.uri) }
                    }
                }
            }
            if (isSafDirectoryWritable(context, primaryRef)) {
                sessionSafDirCache[dirCacheKey] = primaryRef
                persistedDirDocIds[dirCacheKey] = primaryRef.docId
                val remainingMatches = querySafChildEntries(context, parentRef.treeUri, parentRef.docId)
                    .orEmpty()
                    .count { it.isDirectory && normalizeFolderMatchKey(it.name) == matchKey }
                if (remainingMatches <= 1) {
                    sessionVerifiedUniqueDirKeys.add(dirCacheKey)
                }
                return@synchronized primaryRef
            }
        }
        if (!createIfMissing) return@synchronized null
        // Fresh re-check before creating to defend against delayed Drive SAF visibility
        val recheckChildren = querySafChildEntries(context, parentRef.treeUri, parentRef.docId)
            ?: return@synchronized null
        val lateMatch = selectMatchingSafSubdirs(recheckChildren, trimmedName).firstOrNull()
        if (lateMatch != null) {
            val lateRef = SafDirRef(parentRef.treeUri, lateMatch.docId, lateMatch.uri)
            sessionSafDirCache[dirCacheKey] = lateRef
            persistedDirDocIds[dirCacheKey] = lateRef.docId
            sessionVerifiedUniqueDirKeys.add(dirCacheKey)
            return@synchronized lateRef
        }
        val created = createSafChildDocument(
            context = context,
            parentRef = parentRef,
            mimeType = DocumentsContract.Document.MIME_TYPE_DIR,
            displayName = trimmedName
        ) ?: return@synchronized null
        val createdRef = SafDirRef(parentRef.treeUri, created.docId, created.uri)
        sessionSafDirCache[dirCacheKey] = createdRef
        persistedDirDocIds[dirCacheKey] = createdRef.docId
        sessionVerifiedUniqueDirKeys.add(dirCacheKey)
        return@synchronized createdRef
    }

    private fun findBestMatchingSafFile(
        context: Context,
        parentRef: SafDirRef,
        displayName: String,
        cachedFileUris: MutableMap<String, String>,
        fileCacheKey: String
    ): SafChildEntry? {
        val trimmed = displayName.trim()
        cachedFileUris[fileCacheKey]?.let { cachedUriStr ->
            val hit = queryFastFileMetadata(context, Uri.parse(cachedUriStr), expectedName = trimmed)
            if (hit != null) return hit
            cachedFileUris.remove(fileCacheKey)
        }
        val files = querySafChildEntries(context, parentRef.treeUri, parentRef.docId)
            .orEmpty()
            .filter { it.isFile && it.name.isNotBlank() }
        val exact = files.filter { it.name.trim() == trimmed }
        val matches = exact.ifEmpty { files.filter { it.name.trim().equals(trimmed, ignoreCase = true) } }
        if (matches.isEmpty()) return null
        val cachedUriStr = cachedFileUris[fileCacheKey]
        val orderedMatches = if (matches.size > 1) {
            matches.sortedWith(
                compareByDescending<SafChildEntry> { it.uri.toString() == cachedUriStr }
                    .thenByDescending { it.size }
            )
        } else {
            matches
        }
        val primary = orderedMatches.first()
        orderedMatches.drop(1).forEach { dup ->
            if (dup.uri != primary.uri) {
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, dup.uri) }
            }
        }
        cachedFileUris[fileCacheKey] = primary.uri.toString()
        return primary
    }

    private fun readDocumentTextByUri(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()
    }

    private fun computeUriSha256(context: Context, uri: Uri): String? {
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            context.contentResolver.openInputStream(uri)?.buffered()?.use { input ->
                val buffer = ByteArray(8192)
                var read: Int
                while (input.read(buffer).also { read = it } != -1) {
                    if (read > 0) digest.update(buffer, 0, read)
                }
            } ?: return null
            digest.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull()
    }

    /**
     * Pure lightweight fingerprint of everything that affects `index.html` (group order, names,
     * message count, today count, last-message preview/timestamp/sender, avatar hash, Drive link,
     * and theme colors). When unchanged on an incremental dirty-group sync, `index.html` rebuild
     * and SAF upload are skipped completely.
     */
    internal fun computeIndexSummarySignature(
        summaries: List<TrackedGroupSummary>,
        themeColors: HtmlThemeColors,
        driveUrlsByPath: Map<String, String>,
        todayIsoDay: String = java.time.LocalDate.now(java.time.ZoneId.systemDefault()).toString()
    ): String {
        val sb = StringBuilder(summaries.size * 128)
        sb.append("day=").append(todayIsoDay)
            .append("|theme=").append(themeColors.hashCode())
        for (s in summaries) {
            val last = s.lastMessage
            val groupMessagesPath = "${s.folderName}/${HtmlStorageWriter.MESSAGES_FILE_NAME}"
            sb.append('\n')
                .append(s.orderIndex).append('|')
                .append(s.name).append('|')
                .append(s.folderName).append('|')
                .append(s.messageCount).append('|')
                .append(s.todayMessageCount).append('|')
                .append(s.driveLink).append('|')
                .append(s.isIncognito).append('|')
                .append(s.customAccentHex.orEmpty()).append('|')
                .append(driveUrlsByPath[groupMessagesPath].orEmpty()).append('|')
                .append(s.avatarDataUri?.hashCode() ?: 0).append('|')
            if (last != null) {
                sb.append(last.id).append('|')
                    .append(last.timestamp).append('|')
                    .append(last.senderName).append('|')
                    .append(last.messageText).append('|')
                    .append(last.isDeleted).append('|')
                    .append(last.isEdited).append('|')
                    .append(last.attachments.size)
            }
        }
        return computeBytesSha256(sb.toString().toByteArray(StandardCharsets.UTF_8))
    }

    /**
     * Pure idempotent SAF retry failsafe helper with bounded exponential backoff:
     * attempts a write using cached DocumentFile/SAF URIs first; on transient failure,
     * clears stale caches, backs off cleanly, and retries up to [maxRetries] times.
     */
    internal fun executeSafWriteWithSingleRetry(
        onInvalidateCache: () -> Unit,
        attemptWrite: (isRetry: Boolean) -> Boolean,
        maxRetries: Int = 1,
        backoffBaseMs: Long = 0L
    ): Boolean {
        if (attemptWrite(false)) return true
        val retries = maxRetries.coerceIn(1, 3)
        for (attempt in 1..retries) {
            onInvalidateCache()
            if (backoffBaseMs > 0L) {
                val delayMs = (backoffBaseMs * (1L shl (attempt - 1))).coerceAtMost(1_500L)
                runCatching { Thread.sleep(delayMs) }
            }
            if (attemptWrite(true)) return true
        }
        return false
    }

    internal fun isConfirmedDriveWriteSize(expectedBytes: Long, reportedSize: Long?): Boolean {
        if (expectedBytes <= 0L) return true
        if (reportedSize == null || reportedSize < 0L) return true
        return reportedSize >= expectedBytes
    }

    private fun writeOrUpdateSafFile(
        context: Context,
        parentRef: SafDirRef,
        displayName: String,
        mimeType: String,
        content: String,
        skipIfUnchanged: Boolean,
        cachedFileHashes: MutableMap<String, String>,
        cacheKey: String,
        cachedFileUris: MutableMap<String, String>,
        dirCacheKey: String? = null,
        persistedDirDocIds: MutableMap<String, String>? = null,
        resolveFreshParent: (() -> SafDirRef?)? = null
    ): Boolean {
        if (isDisallowedDriveSyncFileName(displayName)) return false
        val bytes = content.toByteArray(StandardCharsets.UTF_8)
        val contentSig by lazy(LazyThreadSafetyMode.NONE) {
            "${bytes.size}:${computeBytesSha256(bytes)}"
        }

        fun tryWriteInto(targetParent: SafDirRef, allowCachedFileUri: Boolean): Boolean {
            return runCatching {
                if (!allowCachedFileUri) {
                    cachedFileUris.remove(cacheKey)
                    cachedFileHashes.remove(cacheKey)
                }
                // Fast zero-IPC skip when local content signature already matches the last uploaded hash
                val cachedUriStr = if (allowCachedFileUri) cachedFileUris[cacheKey] else null
                if (skipIfUnchanged && allowCachedFileUri && !cachedUriStr.isNullOrBlank() && cachedFileHashes[cacheKey] == contentSig) {
                    return true
                }
                // Direct buffered stream write to cached SAF URI (zero DocumentFile.findFile / listFiles / metadata query)
                if (!cachedUriStr.isNullOrBlank()) {
                    val directUri = runCatching { Uri.parse(cachedUriStr) }.getOrNull()
                    if (directUri != null) {
                        val directWrote = runCatching {
                            openTruncatingOutputStream(context, directUri)?.let { rawOut ->
                                BufferedOutputStream(rawOut, SAF_WRITE_BUFFER_BYTES).use { output ->
                                    output.write(bytes)
                                    output.flush()
                                }
                                true
                            } ?: false
                        }.getOrDefault(false)
                        if (directWrote) {
                            cachedFileHashes[cacheKey] = contentSig
                            return true
                        }
                    }
                    // Cached URI became stale (FileNotFoundException / revoked) -> evict and fall back to lookup
                    cachedFileUris.remove(cacheKey)
                }
                val existing = findBestMatchingSafFile(
                    context = context,
                    parentRef = targetParent,
                    displayName = displayName,
                    cachedFileUris = cachedFileUris,
                    fileCacheKey = cacheKey
                )
                if (existing != null) {
                    val wroteInPlace = runCatching {
                        openTruncatingOutputStream(context, existing.uri)?.let { rawOut ->
                            BufferedOutputStream(rawOut, SAF_WRITE_BUFFER_BYTES).use { output ->
                                output.write(bytes)
                                output.flush()
                            }
                            true
                        } ?: false
                    }.getOrDefault(false)
                    if (wroteInPlace) {
                        cachedFileHashes[cacheKey] = contentSig
                        cachedFileUris[cacheKey] = existing.uri.toString()
                        return true
                    }
                    // Never delete existing Drive file before a replacement succeeds (prevents data loss on transient SAF/network errors)
                    cachedFileUris.remove(cacheKey)
                }

                val created = createSafChildDocument(context, targetParent, mimeType, displayName) ?: return false
                val wroteReplacement = runCatching {
                    openTruncatingOutputStream(context, created.uri)?.let { rawOut ->
                        BufferedOutputStream(rawOut, SAF_WRITE_BUFFER_BYTES).use { output ->
                            output.write(bytes)
                            output.flush()
                        }
                        true
                    } ?: false
                }.getOrDefault(false)
                if (!wroteReplacement) {
                    runCatching { DocumentsContract.deleteDocument(context.contentResolver, created.uri) }
                    return false
                }
                if (existing != null && existing.uri != created.uri) {
                    runCatching { DocumentsContract.deleteDocument(context.contentResolver, existing.uri) }
                }
                cachedFileHashes[cacheKey] = contentSig
                cachedFileUris[cacheKey] = created.uri.toString()
                true
            }.getOrDefault(false)
        }

        return executeSafWriteWithSingleRetry(
            onInvalidateCache = {
                cachedFileUris.remove(cacheKey)
                cachedFileHashes.remove(cacheKey)
                if (!dirCacheKey.isNullOrBlank()) {
                    sessionSafDirCache.remove(dirCacheKey)?.let { removed ->
                        sessionWritableVerifiedUntilMs.remove(removed.docId)
                    }
                    persistedDirDocIds?.remove(dirCacheKey)
                }
                sessionWritableVerifiedUntilMs.remove(parentRef.docId)
            },
            attemptWrite = { isRetry ->
                val activeParent = if (isRetry) {
                    resolveFreshParent?.invoke() ?: parentRef
                } else {
                    parentRef
                }
                tryWriteInto(activeParent, allowCachedFileUri = !isRetry)
            }
        )
    }

    private fun copyLocalFileToSafDir(
        context: Context,
        parentRef: SafDirRef,
        existingUri: Uri?,
        sourceFile: File,
        mimeType: String,
        fileCacheKey: String,
        cachedFileUris: MutableMap<String, String>,
        shouldContinue: () -> Boolean = { true },
        dirCacheKey: String? = null,
        persistedDirDocIds: MutableMap<String, String>? = null,
        resolveFreshParent: (() -> SafDirRef?)? = null
    ): SafChildEntry? {
        if (isDisallowedDriveSyncFileName(sourceFile.name)) return null
        var resultEntry: SafChildEntry? = null
        fun tryCopyInto(targetParent: SafDirRef, candidateExistingUri: Uri?): SafChildEntry? {
            return runCatching {
                if (!shouldContinue()) return null
                val targetUri = candidateExistingUri ?: findBestMatchingSafFile(
                    context = context,
                    parentRef = targetParent,
                    displayName = sourceFile.name,
                    cachedFileUris = cachedFileUris,
                    fileCacheKey = fileCacheKey
                )?.uri
                if (targetUri != null) {
                    val wroteInPlace = runCatching {
                        openTruncatingOutputStream(context, targetUri)?.let { rawOut ->
                            BufferedOutputStream(rawOut, SAF_WRITE_BUFFER_BYTES).use { output ->
                                com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.openReadableStream(sourceFile).use { input ->
                                    copyStreamInterruptible(input, output, shouldContinue)
                                }
                            }
                        } ?: false
                    }.getOrDefault(false)
                    if (wroteInPlace) {
                        val expectedBytes = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.readableLength(sourceFile)
                        val verifiedMeta = queryFastFileMetadata(context, targetUri, expectedName = sourceFile.name)
                        if (verifiedMeta != null && !isConfirmedDriveWriteSize(expectedBytes, verifiedMeta.size)) {
                            cachedFileUris.remove(fileCacheKey)
                            return null
                        }
                        cachedFileUris[fileCacheKey] = targetUri.toString()
                        val docId = runCatching { DocumentsContract.getDocumentId(targetUri) }.getOrDefault("")
                        return SafChildEntry(
                            docId,
                            sourceFile.name,
                            mimeType,
                            expectedBytes,
                            targetUri
                        )
                    }
                    if (!shouldContinue()) return null
                    // Never delete existing Drive file before a replacement copy succeeds
                    cachedFileUris.remove(fileCacheKey)
                }

                if (!shouldContinue()) return null
                val created = createSafChildDocument(context, targetParent, mimeType, sourceFile.name)
                    ?: createSafChildDocument(context, targetParent, "application/octet-stream", sourceFile.name)
                    ?: return null
                val copied = openTruncatingOutputStream(context, created.uri)?.let { rawOut ->
                    BufferedOutputStream(rawOut, SAF_WRITE_BUFFER_BYTES).use { output ->
                        com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.openReadableStream(sourceFile).use { input ->
                            copyStreamInterruptible(input, output, shouldContinue)
                        }
                    }
                } ?: false
                if (!copied) {
                    runCatching { DocumentsContract.deleteDocument(context.contentResolver, created.uri) }
                    return null
                }
                val expectedCreatedBytes = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.readableLength(sourceFile)
                val verifiedCreated = queryFastFileMetadata(context, created.uri, expectedName = sourceFile.name)
                if (verifiedCreated != null && !isConfirmedDriveWriteSize(expectedCreatedBytes, verifiedCreated.size)) {
                    runCatching { DocumentsContract.deleteDocument(context.contentResolver, created.uri) }
                    return null
                }
                if (targetUri != null && targetUri != created.uri) {
                    runCatching { DocumentsContract.deleteDocument(context.contentResolver, targetUri) }
                }
                cachedFileUris[fileCacheKey] = created.uri.toString()
                created
            }.getOrNull()
        }

        executeSafWriteWithSingleRetry(
            onInvalidateCache = {
                cachedFileUris.remove(fileCacheKey)
                if (!dirCacheKey.isNullOrBlank()) {
                    sessionSafDirCache.remove(dirCacheKey)?.let { removed ->
                        sessionWritableVerifiedUntilMs.remove(removed.docId)
                    }
                    persistedDirDocIds?.remove(dirCacheKey)
                }
                sessionWritableVerifiedUntilMs.remove(parentRef.docId)
            },
            attemptWrite = { isRetry ->
                if (!shouldContinue()) return@executeSafWriteWithSingleRetry false
                val activeParent = if (isRetry) {
                    resolveFreshParent?.invoke() ?: return@executeSafWriteWithSingleRetry false
                } else {
                    parentRef
                }
                val entry = tryCopyInto(
                    targetParent = activeParent,
                    candidateExistingUri = if (isRetry) null else existingUri
                )
                resultEntry = entry
                entry != null
            },
            maxRetries = 2,
            backoffBaseMs = 140L
        )
        return resultEntry
    }

    private fun loadTreeScopedStringMap(
        context: Context,
        treeUri: Uri,
        prefKey: String
    ): Map<String, String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_CACHED_URLS_TREE_URI, null) != treeUri.toString()) {
            return emptyMap()
        }
        val rawJson = prefs.getString(prefKey, null) ?: return emptyMap()
        return runCatching {
            val json = JSONObject(rawJson)
            val map = LinkedHashMap<String, String>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = json.optString(key, "").trim()
                if (key.isNotBlank() && value.isNotBlank()) {
                    map[key] = value
                }
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun saveTreeScopedStringMap(
        context: Context,
        treeUri: Uri,
        prefKey: String,
        values: Map<String, String>
    ) {
        val json = JSONObject()
        values.forEach { (key, value) ->
            if (key.isNotBlank() && value.isNotBlank()) {
                json.put(key, value.trim())
            }
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_CACHED_URLS_TREE_URI, treeUri.toString())
            .putString(prefKey, json.toString())
            .apply()
    }

    fun exportCachedDriveUrlsJson(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val treeUri = prefs.getString(KEY_TREE_URI, null) ?: return null
        if (prefs.getString(KEY_CACHED_URLS_TREE_URI, null) != treeUri) return null
        return prefs.getString(KEY_CACHED_DRIVE_URLS_JSON, null)?.takeIf { it.isNotBlank() }
    }

    fun exportCachedFileHashesJson(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val treeUri = prefs.getString(KEY_TREE_URI, null) ?: return null
        if (prefs.getString(KEY_CACHED_URLS_TREE_URI, null) != treeUri) return null
        return prefs.getString(KEY_CACHED_FILE_HASHES_JSON, null)?.takeIf { it.isNotBlank() }
    }

    suspend fun saveTransferBackupToSelectedFolder(
        context: Context,
        backupJson: String
    ): Boolean = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val rootDoc = resolveRootDocumentFile(context, createMissingSubfolder = true) ?: return@withLock false
            if (!rootDoc.exists() || !rootDoc.isDirectory || !rootDoc.canWrite()) return@withLock false
            runCatching {
                val existing = rootDoc.listFiles().firstOrNull {
                    it.isFile && it.name.equals(
                        com.veltz_org.wadrivesync.data.backup.FullBackupManager.TRANSFER_BACKUP_FILE_NAME,
                        ignoreCase = true
                    )
                }
                val target = existing ?: rootDoc.createFile(
                    "application/json",
                    com.veltz_org.wadrivesync.data.backup.FullBackupManager.TRANSFER_BACKUP_FILE_NAME
                ) ?: return@withLock false
                val bytes = backupJson.toByteArray(Charsets.UTF_8)
                context.contentResolver.openOutputStream(target.uri, "wt")?.use { out ->
                    out.write(bytes)
                    out.flush()
                } ?: return@withLock false
                true
            }.getOrDefault(false)
        }
    }

    suspend fun readTransferBackupFromSelectedFolder(context: Context): String? = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val rootDoc = resolveRootDocumentFile(context, createMissingSubfolder = false) ?: return@withLock null
            if (!rootDoc.exists() || !rootDoc.isDirectory) return@withLock null
            val file = rootDoc.listFiles().firstOrNull {
                it.isFile && it.name.equals(
                    com.veltz_org.wadrivesync.data.backup.FullBackupManager.TRANSFER_BACKUP_FILE_NAME,
                    ignoreCase = true
                )
            } ?: return@withLock null
            runCatching {
                context.contentResolver.openInputStream(file.uri)
                    ?.bufferedReader(Charsets.UTF_8)
                    ?.use { it.readText() }
                    ?.takeIf { it.isNotBlank() }
            }.getOrNull()
        }
    }

    fun restoreFolderAndCachesFromBackup(
        context: Context,
        treeUriStr: String?,
        folderName: String?,
        subfolderName: String?,
        cachedDriveUrlsJson: String?,
        cachedFileHashesJson: String?
    ): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cleanUriStr = treeUriStr?.trim()?.takeIf { it.isNotBlank() }
        val parsedUri = cleanUriStr?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val canAccessBackupUri = parsedUri != null && runCatching {
            DocumentFile.fromTreeUri(context, parsedUri)?.canWrite() == true
        }.getOrDefault(false)

        if (canAccessBackupUri && cleanUriStr != null) {
            val editor = prefs.edit()
                .putString(KEY_TREE_URI, cleanUriStr)
                .remove(KEY_LEGACY_GS_CLEANED_TREE_URI)
            val cleanFolder = folderName?.trim()?.takeIf { it.isNotBlank() }
            if (cleanFolder != null) {
                editor.putString(KEY_FOLDER_NAME, cleanFolder)
            }
            val cleanSub = subfolderName?.trim()?.takeIf { it.isNotBlank() }
            if (cleanSub != null) {
                editor.putString(KEY_TARGET_SUBFOLDER, cleanSub)
            } else {
                editor.remove(KEY_TARGET_SUBFOLDER)
            }
            if (!cachedDriveUrlsJson.isNullOrBlank()) {
                editor.putString(KEY_CACHED_URLS_TREE_URI, cleanUriStr)
                editor.putString(KEY_CACHED_DRIVE_URLS_JSON, cachedDriveUrlsJson)
            }
            if (!cachedFileHashesJson.isNullOrBlank()) {
                editor.putString(KEY_CACHED_URLS_TREE_URI, cleanUriStr)
                editor.putString(KEY_CACHED_FILE_HASHES_JSON, cachedFileHashesJson)
            }
            editor.apply()
            sessionDirCache.clear()
            sessionSafDirCache.clear()
            sessionVerifiedUniqueDirKeys.clear()
            sessionWritableVerifiedUntilMs.clear()
            lastUniqueDirResetMs = 0L
            sessionDirCacheTreeUri = null
            return true
        }

        val activeTreeUri = prefs.getString(KEY_TREE_URI, null)?.trim()?.takeIf { it.isNotBlank() }
        if (activeTreeUri != null && (!cachedDriveUrlsJson.isNullOrBlank() || !cachedFileHashesJson.isNullOrBlank())) {
            val editor = prefs.edit().putString(KEY_CACHED_URLS_TREE_URI, activeTreeUri)
            if (!cachedDriveUrlsJson.isNullOrBlank()) {
                editor.putString(KEY_CACHED_DRIVE_URLS_JSON, cachedDriveUrlsJson)
            }
            if (!cachedFileHashesJson.isNullOrBlank()) {
                editor.putString(KEY_CACHED_FILE_HASHES_JSON, cachedFileHashesJson)
            }
            editor.apply()
            return true
        }
        return false
    }
}

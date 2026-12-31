package com.veltz_org.wadrivesync.data.media

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.MediaStore
import android.util.Base64
import android.webkit.MimeTypeMap
import com.veltz_org.wadrivesync.data.html.HtmlGenerator
import com.veltz_org.wadrivesync.data.model.CallParser
import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.data.model.MediaAttachment
import com.veltz_org.wadrivesync.data.model.MediaCategory
import com.veltz_org.wadrivesync.service.ExtractedMessageCandidate
import com.veltz_org.wadrivesync.service.NotificationParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.abs

class MediaSyncHelper(private val context: Context) {

    internal data class AssignableMediaCandidate(
        val key: String,
        val category: MediaCategory,
        val isSentFolder: Boolean,
        val isBusiness: Boolean?,
        val lastModifiedMs: Long,
        val sanitizedFileName: String
    )

    internal data class ActiveChatRecord(
        val groupName: String,
        val sourcePackage: String = WHATSAPP_PKG,
        val observedAtMs: Long,
        val fromSelfReplyOrAccessibility: Boolean = true,
        val isTracked: Boolean = true
    )

    companion object {
        private const val WHATSAPP_PKG = "com.whatsapp"
        private const val WHATSAPP_BUSINESS_PKG = "com.whatsapp.w4b"
        private const val LOCAL_MEDIA_WINDOW_MS = 5 * 60_000L
        const val MEDIA_PROXIMITY_WINDOW_MS = 150_000L
        internal const val ALBUM_BURST_MAX_SPAN_MS = 180_000L
        private const val MEDIA_PRE_SLACK_MS = 20_000L
        internal const val ALBUM_BURST_FILE_GAP_MS = 45_000L
        internal const val IMAGE_RECONCILE_ACTIVE_BURST_MS = 180_000L
        private const val IMAGE_RECONCILE_MAX_AGE_MS = 20 * 60_000L
        private const val DOC_FILENAME_SEARCH_WINDOW_MS = 365L * 24 * 60 * 60_000L
        private const val SENT_MEDIA_WINDOW_MS = 15 * 60_000L
        private val ALBUM_COUNT_TEXT_REGEX = Regex(
            "(?:^|\\s|📷|📸|🎥|📹)(?:(?:sent|שלח(?:ה|ת)?|נשלח(?:ו|ה)?)\\s+)?(\\d{1,3})\\s+(?:photos?|images?|pictures?|videos?|תמונות|סרטונים)(?:\\b|$|\\s|\\()",
            RegexOption.IGNORE_CASE
        )
        private val WA_MEDIA_SEQ_NUM_REGEX = Regex(
            "(?:WA|[_\\-(])(\\d{1,7})(?=\\)?\\.[A-Za-z0-9]{2,8}$)",
            RegexOption.IGNORE_CASE
        )

        internal fun extractMediaFileSequenceNumber(fileName: String): Int {
            val match = WA_MEDIA_SEQ_NUM_REGEX.find(fileName.trim()) ?: return Int.MAX_VALUE
            return match.groupValues.getOrNull(1)?.toIntOrNull() ?: Int.MAX_VALUE
        }

        internal val MEDIA_CANDIDATE_CHRONO_COMPARATOR: Comparator<AssignableMediaCandidate> =
            compareBy<AssignableMediaCandidate>(
                { it.lastModifiedMs },
                { extractMediaFileSequenceNumber(it.sanitizedFileName) },
                { it.sanitizedFileName.lowercase(Locale.ROOT) }
            )

        private val CATEGORY_FOLDER_MAPPINGS: List<Pair<String, MediaCategory>> = listOf(
            "WhatsApp Images" to MediaCategory.IMAGES,
            "WhatsApp Video" to MediaCategory.VIDEOS,
            "WhatsApp Voice Notes" to MediaCategory.VOICEMAILS,
            "WhatsApp Audio" to MediaCategory.AUDIO,
            "WhatsApp Documents" to MediaCategory.DOCUMENTS,
            "WhatsApp Stickers" to MediaCategory.STICKERS,
            "WhatsApp Animated Gifs" to MediaCategory.VIDEOS
        )

        private val DOC_CORE_EXTENSIONS = setOf(
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
            "txt", "csv", "rtf", "odt", "ods", "odp", "md",
            "pages", "numbers", "key", "epub",
            "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz",
            "tar.gz", "tar.bz2", "tar.xz",
            "stl", "obj", "3mf", "step", "stp", "gcode",
            "apk", "json", "xml", "html", "htm", "py", "js", "ts", "jsx", "tsx", "java", "kt"
        )
        private val DOC_MEDIA_AS_FILE_EXTENSIONS = setOf(
            "mp3", "m4a", "aac", "flac", "ogg", "opus", "wav",
            "mp4", "mov", "mkv", "avi", "webm", "3gp",
            "webp", "heic", "heif", "jpg", "jpeg", "png", "gif", "svg"
        )
        private val DOC_FILE_EXTENSIONS = DOC_CORE_EXTENSIONS + DOC_MEDIA_AS_FILE_EXTENSIONS
        private val EXT_REGEX_ALTERNATION = (DOC_CORE_EXTENSIONS + DOC_MEDIA_AS_FILE_EXTENSIONS)
            .sortedByDescending { it.length }
            .joinToString("|") { Regex.escape(it) }

        private val DOC_CORE_FILENAME_REGEX = Regex(
            "([^/\\\\\\r\\n:*?<>|@]+\\.(?:${DOC_CORE_EXTENSIONS.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }}))(?=\\s|\\(|\\[|,|•|·|$)",
            RegexOption.IGNORE_CASE
        )
        private val DOC_FILENAME_REGEX = Regex(
            "([^/\\\\\\r\\n:*?<>|@]+\\.(?:$EXT_REGEX_ALTERNATION))(?=\\s|\\(|\\[|,|•|·|$)",
            RegexOption.IGNORE_CASE
        )
        private val GENERIC_FILENAME_WITH_EXT_REGEX = Regex(
            "([^/\\\\\\r\\n:*?<>|@]+\\.([a-zA-Z0-9]{2,10}))(?=\\s|\\(|\\[|,|•|·|$)"
        )
        private val DOC_META_STRIP_REGEX = Regex(
            "[,\\s]*(?:\\(\\s*(?:\\d+\\s+(?:page|pages|עמוד|עמודים)|(?:page|עמוד)\\s*\\d+|\\d+(?:[.,]\\d+)?\\s*(?:bytes?|B|KB|MB|GB|בייטים|ק\"ב|מ\"ב))(?:\\s*[,•·-]\\s*[^)]*)?\\s*\\)|(?:\\d+\\s+(?:page|pages|עמוד|עמודים)|(?:page|עמוד)\\s*\\d+)|\\d+(?:[.,]\\d+)?\\s*(?:bytes?|B|KB|MB|GB|בייטים|ק\"ב|מ\"ב)|[•·]\\s*.*)+$",
            RegexOption.IGNORE_CASE
        )
        private val DOC_PAGE_OR_SIZE_TOKEN_REGEX = Regex(
            "(?:\\b\\d+\\s+(?:page|pages|עמוד|עמודים)\\b|(?:page|עמוד)\\s*\\d+|\\b\\d+(?:[.,]\\d+)?\\s*(?:bytes?|B|KB|MB|GB|בייטים|ק\"ב|מ\"ב)(?:\\b|$))",
            RegexOption.IGNORE_CASE
        )
        private val DOC_EXT_BADGE_TOKEN_REGEX = Regex(
            "(?:^|[\\s•·,\\-()\\[\\]])($EXT_REGEX_ALTERNATION)(?=$|[\\s•·,\\-()\\[\\]])",
            RegexOption.IGNORE_CASE
        )
        private val VISUAL_OR_VOICE_LEADING_PREFIX_REGEX = Regex("^(?:📷|📸|🎥|📹|🎤|🎙️?|ð·|ð¤|ð¥)")
        private val EXPLICIT_DOC_LEADING_PREFIX_REGEX = Regex("^(?:📄|📎|📑|📁|📋|🗂️?|🗒️?|ðŸ“„|ðŸ“Ž|ð(?=\\s)|document\\s*:)", RegexOption.IGNORE_CASE)
        private val DOC_META_PUNCT_ONLY_REGEX = Regex("[•·,\\-()\\[\\]\\s]+")
        private val LINE_BREAKS_REGEX = Regex("[\\r\\n]+")
        private val DOC_LINE_LEADING_PREFIX_REGEX = Regex("^(?:📄|📎|📑|📁|📋|🗂️?|🗒️?|ð·|ð(?:Ÿ\\S{0,3})?|[•·\\-\\s])+")
        private val DOC_PAGES_EXTRACT_REGEX = Regex("\\b(\\d+\\s+(?:page|pages|עמוד|עמודים)|(?:page|עמוד)\\s*\\d+)\\b", RegexOption.IGNORE_CASE)
        private val DOC_SIZE_EXTRACT_REGEX = Regex("\\b(\\d+(?:[.,]\\d+)?\\s*(?:bytes?|B|KB|MB|GB|בייטים|ק\"ב|מ\"ב))(?=\\b|$)", RegexOption.IGNORE_CASE)
        private val DOC_STEM_DUP_SUFFIX_REGEX = Regex("(?:\\s*\\(\\d+\\)|[_-]\\d+)+$")
        private val DOC_STEM_STRIP_CHARS_REGEX = Regex("[_\\-\\s\"'״׳]+")
        private val HINT_EMOJI_STRIP_REGEX = Regex("[\\uD83C-\\uDBFF\\uDC00-\\uDFFF\\u2600-\\u27BF\\uFE0E\\uFE0F]")
        private val HINT_MULTI_SPACE_REGEX = Regex("\\s+")

        data class DocumentCardMetadata(
            val fileName: String,
            val typeBadge: String,
            val sizeOrPages: String? = null
        )

        fun isDocumentMetadataLine(rawLine: String): Boolean {
            val cleaned = NotificationParser.cleanBiDi(NotificationParser.repairMojibake(rawLine)).trim()
            if (cleaned.isBlank() || cleaned.length > 90) return false
            if (DOC_PAGE_OR_SIZE_TOKEN_REGEX.containsMatchIn(cleaned)) {
                val stripped = cleaned
                    .replace(DOC_PAGE_OR_SIZE_TOKEN_REGEX, " ")
                    .replace(DOC_EXT_BADGE_TOKEN_REGEX, " ")
                    .replace(DOC_META_PUNCT_ONLY_REGEX, "")
                if (stripped.isEmpty()) return true
            }
            return false
        }

        fun extractDocumentExtensionFromMetadataLine(rawLine: String): String? {
            val cleaned = NotificationParser.cleanBiDi(NotificationParser.repairMojibake(rawLine)).trim()
            if (cleaned.isBlank()) return null
            if (cleaned.lowercase(Locale.ROOT) in DOC_FILE_EXTENSIONS) {
                return cleaned.lowercase(Locale.ROOT)
            }
            if (!DOC_PAGE_OR_SIZE_TOKEN_REGEX.containsMatchIn(cleaned)) return null
            return DOC_EXT_BADGE_TOKEN_REGEX.findAll(cleaned)
                .lastOrNull()
                ?.groupValues
                ?.getOrNull(1)
                ?.lowercase(Locale.ROOT)
                ?.takeIf { it in DOC_FILE_EXTENSIONS }
        }

        private val LEADING_STICKER_PREFIX_REGEX = Regex(
            "^(?:(?:🖼(?:️)?|✨|💟)\\s*(?:sticker|מדבקה|סטיקר)|ðŸ–¼\\S*\\s*(?:sticker|מדבקה|סטיקר))",
            RegexOption.IGNORE_CASE
        )
        private val LEADING_IMAGE_PREFIX_REGEX = Regex("^(?:📷|📸|🖼(?:️)?|ð·|ðŸ“·)")
        private val LEADING_VIDEO_PREFIX_REGEX = Regex("^(?:🎥|📹|🎬|ð¥)")
        private val LEADING_VOICEMAIL_PREFIX_REGEX = Regex("^(?:🎤|🎙|ð¤)")
        private val LEADING_AUDIO_PREFIX_REGEX = Regex("^(?:🎵|🎶|🎧|ðµ)")
        private val LEADING_DOC_PREFIX_REGEX = Regex("^(?:📄|📎|📑|📁|📋|ð|document\\s*:)", RegexOption.IGNORE_CASE)

        private val EXACT_IMAGE_PLACEHOLDER_REGEX = Regex(
            "^(?:photo|photos|image|images|picture|pictures|sent a photo|sent an image|sent a picture|" +
                "view\\s*once\\s*photo|photo\\s*omitted|image\\s*omitted|תמונה|תמונות|נשלחה תמונה|" +
                "תמונה לצפייה חד[-\\s]?פעמית|" +
                "(?:sent\\s+|שלח(?:ה|ת)?\\s+|נשלח(?:ו|ה)?\\s+)?\\d+\\s+(?:photos?|images?|pictures?|תמונות)(?:\\s*\\(\\d+\\))?)$",
            RegexOption.IGNORE_CASE
        )
        private val EXACT_VIDEO_PLACEHOLDER_REGEX = Regex(
            "^(?:video|videos|gif|sent a video|sent a gif|video message|sent a video message|" +
                "view\\s*once\\s*video|video\\s*omitted|gif\\s*omitted|סרטון|סרטונים|וידאו|נשלח סרטון|" +
                "סרטון לצפייה חד[-\\s]?פעמית|גיף|ג'יף|נשלח גיף|נשלח ג'יף|" +
                "(?:sent\\s+|שלח(?:ה|ת)?\\s+|נשלח(?:ו|ה)?\\s+)?\\d+\\s+(?:videos?|סרטונים)(?:\\s*\\(\\d+\\))?)$",
            RegexOption.IGNORE_CASE
        )
        private val EXACT_VOICEMAIL_PLACEHOLDER_REGEX = Regex(
            "^(?:voicemail|voice\\s*message|voice\\s*note|audio\\s*message|ptt|sent a voice message|" +
                "view\\s*once\\s*voice\\s*(?:message|note)|audio omitted|הודעה\\s*קולית|נשלחה\\s*הודעה\\s*קולית|" +
                "הודעה\\s*קולית\\s*לצפייה\\s*חד[-\\s]?פעמית|הקלטה|\\d{1,2}:\\d{2})$",
            RegexOption.IGNORE_CASE
        )
        private val EXACT_AUDIO_PLACEHOLDER_REGEX = Regex(
            "^(?:audio|sent audio|music|שמע)$",
            RegexOption.IGNORE_CASE
        )
        private val EXACT_DOC_PLACEHOLDER_REGEX = Regex(
            "^(?:document|file|pdf|sent a document|sent a file|document omitted|קובץ|נשלח קובץ|מסמך|" +
                "\\d+\\s+(?:page|pages|עמוד|עמודים))$",
            RegexOption.IGNORE_CASE
        )
        private val EXACT_STICKER_PLACEHOLDER_REGEX = Regex(
            "^(?:sticker|sent a sticker|sticker omitted|מדבקה|סטיקר)$",
            RegexOption.IGNORE_CASE
        )

        private fun isNumericVersionStem(candidate: String): Boolean {
            val stem = candidate.substringBeforeLast('.', "")
            val ext = candidate.substringAfterLast('.', "")
            return stem.isNotBlank() && stem.all { it.isDigit() || it == '.' || it == ',' } &&
                ext.all { it.isDigit() }
        }

        fun extractDocumentFilenameHint(messageText: String): String? {
            val cleaned = NotificationParser.cleanBiDi(NotificationParser.repairMojibake(messageText))
            if (cleaned.isBlank()) return null
            val hasDocLeadingIcon = EXPLICIT_DOC_LEADING_PREFIX_REGEX.containsMatchIn(cleaned.trimStart())
            val hasVisualOrVoiceIcon = VISUAL_OR_VOICE_LEADING_PREFIX_REGEX.containsMatchIn(cleaned.trimStart())
            val hasMetaTokens = DOC_PAGE_OR_SIZE_TOKEN_REGEX.containsMatchIn(cleaned) ||
                cleaned.lines().any { isDocumentMetadataLine(it) }
            if (hasVisualOrVoiceIcon && !hasDocLeadingIcon && !hasMetaTokens) {
                return null
            }
            val collapsedWhole = cleaned
                .replace(LINE_BREAKS_REGEX, " ")
                .replace(DOC_META_STRIP_REGEX, "")
                .trim()
            val linesToScan = buildList {
                addAll(cleaned.lines())
                if (collapsedWhole.isNotBlank()) add(collapsedWhole)
            }
            for (rawLine in linesToScan) {
                val line = rawLine.trim()
                    .replace(DOC_LINE_LEADING_PREFIX_REGEX, "")
                    .trim()
                if (line.isBlank()) continue
                if (line.contains("http://", ignoreCase = true) ||
                    line.contains("https://", ignoreCase = true) ||
                    line.contains("www.", ignoreCase = true)
                ) {
                    continue
                }
                val strippedMeta = line.replace(DOC_META_STRIP_REGEX, "").trim()
                val directCoreMatch = DOC_CORE_FILENAME_REGEX.find(strippedMeta)?.groupValues?.getOrNull(1)?.trim()
                if (!directCoreMatch.isNullOrBlank()) return directCoreMatch

                val lineCoreMatch = DOC_CORE_FILENAME_REGEX.find(line)?.groupValues?.getOrNull(1)?.trim()
                if (!lineCoreMatch.isNullOrBlank()) return lineCoreMatch

                val mediaMatch = DOC_FILENAME_REGEX.find(strippedMeta)?.groupValues?.getOrNull(1)?.trim()
                    ?: DOC_FILENAME_REGEX.find(line)?.groupValues?.getOrNull(1)?.trim()
                if (!mediaMatch.isNullOrBlank() &&
                    (hasDocLeadingIcon || hasMetaTokens || strippedMeta.equals(mediaMatch, ignoreCase = true))
                ) {
                    return mediaMatch
                }

                if (hasDocLeadingIcon || hasMetaTokens) {
                    val genericMatch = GENERIC_FILENAME_WITH_EXT_REGEX.find(strippedMeta)?.groupValues?.getOrNull(1)?.trim()
                        ?: GENERIC_FILENAME_WITH_EXT_REGEX.find(line)?.groupValues?.getOrNull(1)?.trim()
                    if (!genericMatch.isNullOrBlank() && !isNumericVersionStem(genericMatch)) {
                        return genericMatch
                    }
                }
            }
            // Fallback for multi-line WhatsApp document bubbles where line 1 is an extensionless title
            // and another line is document metadata containing the extension badge (e.g. "2 pages • 145 KB • PDF")
            val rawLines = cleaned.lines().map { it.trim() }.filter { it.isNotBlank() }
            if (rawLines.size >= 2) {
                val detectedExt = rawLines.drop(1).firstNotNullOfOrNull { line ->
                    if (isDocumentMetadataLine(line) || line.lowercase(Locale.ROOT) in DOC_FILE_EXTENSIONS) {
                        extractDocumentExtensionFromMetadataLine(line)
                    } else {
                        null
                    }
                }
                if (!detectedExt.isNullOrBlank()) {
                    val rawTitle = rawLines.first()
                        .replace(DOC_LINE_LEADING_PREFIX_REGEX, "")
                        .replace(DOC_META_STRIP_REGEX, "")
                        .trim()
                    if (rawTitle.length in 1..120 &&
                        !isDocumentMetadataLine(rawTitle) &&
                        !rawTitle.contains("http://", ignoreCase = true) &&
                        !rawTitle.contains("https://", ignoreCase = true) &&
                        !NotificationParser.isPollText(rawTitle) &&
                        !NotificationParser.isLocationSignalText(rawTitle)
                    ) {
                        return if (rawTitle.endsWith(".$detectedExt", ignoreCase = true)) {
                            rawTitle
                        } else {
                            "$rawTitle.$detectedExt"
                        }
                    }
                }
            }
            return null
        }

        fun extractDocumentExtension(fileName: String): String {
            val lower = fileName.trim().lowercase(Locale.ROOT)
            for (compound in listOf("tar.gz", "tar.bz2", "tar.xz")) {
                if (lower.endsWith(".$compound")) return compound
            }
            return lower.substringAfterLast('.', "").takeIf { it.isNotBlank() } ?: ""
        }

        fun extractDocumentCardMetadata(messageText: String): DocumentCardMetadata? {
            val fileName = extractDocumentFilenameHint(messageText) ?: return null
            val ext = extractDocumentExtension(fileName)
            val badge = ext.uppercase(Locale.ROOT).ifBlank { "FILE" }
            val cleaned = NotificationParser.cleanBiDi(NotificationParser.repairMojibake(messageText))
            val parts = linkedSetOf<String>()
            for (m in DOC_PAGES_EXTRACT_REGEX.findAll(cleaned)) {
                parts.add(m.value.trim())
            }
            for (m in DOC_SIZE_EXTRACT_REGEX.findAll(cleaned)) {
                parts.add(m.value.trim())
            }
            val sizeOrPages = parts.joinToString(" • ").takeIf { it.isNotBlank() }
            return DocumentCardMetadata(
                fileName = fileName,
                typeBadge = badge,
                sizeOrPages = sizeOrPages
            )
        }

        fun shouldRenderAsDocumentCardWithoutAttachment(messageText: String): DocumentCardMetadata? {
            val cleaned = NotificationParser.cleanBiDi(NotificationParser.repairMojibake(messageText)).trim()
            if (cleaned.isBlank() || NotificationParser.isDeletedMessagePlaceholder(cleaned)) return null
            if (cleaned.contains("http://", ignoreCase = true) || cleaned.contains("https://", ignoreCase = true)) {
                return null
            }
            val meta = extractDocumentCardMetadata(cleaned) ?: return null
            val hasDocIcon = EXPLICIT_DOC_LEADING_PREFIX_REGEX.containsMatchIn(cleaned)
            val hasSizeOrPages = !meta.sizeOrPages.isNullOrBlank() ||
                cleaned.lines().any { isDocumentMetadataLine(it) }
            val strippedLine = cleaned
                .replace(DOC_LINE_LEADING_PREFIX_REGEX, "")
                .replace(DOC_META_STRIP_REGEX, "")
                .trim()
            val isStandaloneFile = strippedLine.equals(meta.fileName, ignoreCase = true)
            return if (hasDocIcon || hasSizeOrPages || isStandaloneFile) meta else null
        }

        fun extractDocumentCaptionText(messageText: String, meta: DocumentCardMetadata): String {
            val cleaned = NotificationParser.cleanBiDi(NotificationParser.repairMojibake(messageText))
            val docExt = extractDocumentExtension(meta.fileName)
            val stemWithoutExt = meta.fileName.substringBeforeLast('.', meta.fileName)
            val lines = cleaned.lines().map { it.trim() }.filter { it.isNotBlank() }
            val extraLines = lines.filterNot { line ->
                val bare = line
                    .replace(DOC_LINE_LEADING_PREFIX_REGEX, "")
                    .replace(DOC_META_STRIP_REGEX, "")
                    .trim()
                val lowerBare = bare.lowercase(Locale.ROOT)
                bare.isBlank() ||
                    bare.equals(meta.fileName, ignoreCase = true) ||
                    bare.equals(stemWithoutExt, ignoreCase = true) ||
                    bare.equals(meta.typeBadge, ignoreCase = true) ||
                    (docExt.isNotBlank() && lowerBare == docExt) ||
                    isDocumentMetadataLine(line) ||
                    extractDocumentFilenameHint(line)?.equals(meta.fileName, ignoreCase = true) == true
            }
            return extraLines.joinToString("\n").trim()
        }

        fun resolveMimeTypeForExtension(ext: String): String? {
            val lower = ext.trim().lowercase(Locale.ROOT)
            if (lower.isBlank()) return null
            val mapped = when (lower) {
                "pdf" -> "application/pdf"
                "doc" -> "application/msword"
                "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                "ppt" -> "application/vnd.ms-powerpoint"
                "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                "xls" -> "application/vnd.ms-excel"
                "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                "odt" -> "application/vnd.oasis.opendocument.text"
                "ods" -> "application/vnd.oasis.opendocument.spreadsheet"
                "odp" -> "application/vnd.oasis.opendocument.presentation"
                "rtf" -> "application/rtf"
                "txt" -> "text/plain"
                "csv" -> "text/csv"
                "md" -> "text/markdown"
                "json" -> "application/json"
                "xml" -> "application/xml"
                "html", "htm" -> "text/html"
                "py" -> "text/x-python"
                "js", "jsx" -> "application/javascript"
                "ts", "tsx" -> "application/typescript"
                "zip" -> "application/zip"
                "rar" -> "application/vnd.rar"
                "7z" -> "application/x-7z-compressed"
                "tar" -> "application/x-tar"
                "gz", "tar.gz", "tgz" -> "application/gzip"
                "bz2", "tar.bz2" -> "application/x-bzip2"
                "xz", "tar.xz" -> "application/x-xz"
                "apk" -> "application/vnd.android.package-archive"
                "mp3" -> "audio/mpeg"
                "m4a", "aac" -> "audio/mp4"
                "ogg", "opus" -> "audio/ogg"
                "wav" -> "audio/wav"
                "flac" -> "audio/flac"
                "mp4" -> "video/mp4"
                "mov" -> "video/quicktime"
                "mkv" -> "video/x-matroska"
                "webm" -> "video/webm"
                "3gp" -> "video/3gpp"
                "webp" -> "image/webp"
                "heic" -> "image/heic"
                "heif" -> "image/heif"
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "gif" -> "image/gif"
                else -> null
            }
            return mapped ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(lower)
        }

        fun isBatteryTemperatureThrottled(extraTemperatureTenthsC: Int): Boolean {
            return extraTemperatureTenthsC >= 400
        }

        private fun normalizeDocumentStemKey(rawNameWithoutExt: String): String {
            return NotificationParser.cleanBiDi(NotificationParser.repairMojibake(rawNameWithoutExt))
                .replace(DOC_STEM_DUP_SUFFIX_REGEX, "")
                .replace(DOC_STEM_STRIP_CHARS_REGEX, "")
                .lowercase()
        }

        private fun normalizeHintPlaceholder(repairedText: String): String {
            return repairedText
                .replace(HINT_EMOJI_STRIP_REGEX, " ")
                .replace(HINT_MULTI_SPACE_REGEX, " ")
                .trim()
                .trim('[', ']', '(', ')', '•', '·', '-', ':')
                .trim()
        }

        fun extractExpectedAlbumCountFromText(messageText: String): Int {
            val repaired = NotificationParser.cleanBiDi(NotificationParser.repairMojibake(messageText))
            val m = ALBUM_COUNT_TEXT_REGEX.find(repaired)
            val parsed = m?.groupValues?.getOrNull(1)?.toIntOrNull()
            return if (parsed != null && parsed in 2..100) parsed else 1
        }

        fun inferHintCategory(messageText: String): MediaCategory? {
            val repaired = NotificationParser.cleanBiDi(NotificationParser.repairMojibake(messageText)).trim()
            if (repaired.isBlank()) return null
            if (NotificationParser.isDeletedMessagePlaceholder(repaired)) return null
            if (CallParser.parse(repaired) != null) return null
            if (extractDocumentFilenameHint(repaired) != null) {
                return MediaCategory.DOCUMENTS
            }
            when {
                LEADING_VOICEMAIL_PREFIX_REGEX.containsMatchIn(repaired) -> return MediaCategory.VOICEMAILS
                LEADING_STICKER_PREFIX_REGEX.containsMatchIn(repaired) -> return MediaCategory.STICKERS
                LEADING_IMAGE_PREFIX_REGEX.containsMatchIn(repaired) -> return MediaCategory.IMAGES
                LEADING_VIDEO_PREFIX_REGEX.containsMatchIn(repaired) -> return MediaCategory.VIDEOS
                LEADING_AUDIO_PREFIX_REGEX.containsMatchIn(repaired) -> return MediaCategory.AUDIO
                LEADING_DOC_PREFIX_REGEX.containsMatchIn(repaired) -> return MediaCategory.DOCUMENTS
            }
            val placeholder = normalizeHintPlaceholder(repaired)
            if (placeholder.isBlank()) return null
            return when {
                EXACT_VOICEMAIL_PLACEHOLDER_REGEX.matches(placeholder) -> MediaCategory.VOICEMAILS
                EXACT_IMAGE_PLACEHOLDER_REGEX.matches(placeholder) -> MediaCategory.IMAGES
                EXACT_VIDEO_PLACEHOLDER_REGEX.matches(placeholder) -> MediaCategory.VIDEOS
                EXACT_STICKER_PLACEHOLDER_REGEX.matches(placeholder) -> MediaCategory.STICKERS
                EXACT_AUDIO_PLACEHOLDER_REGEX.matches(placeholder) -> MediaCategory.AUDIO
                EXACT_DOC_PLACEHOLDER_REGEX.matches(placeholder) -> MediaCategory.DOCUMENTS
                else -> null
            }
        }

        private const val THUMB_CACHE_DIR_NAME = "wa_thumb_cache"
        private const val MAX_THUMB_DIM = 360
        private const val THUMB_JPEG_QUALITY = 52
        const val GROUP_AVATAR_SIZE_PX = 192
        private const val GROUP_AVATAR_JPEG_QUALITY = 88
        const val GROUP_AVATAR_REFRESH_INTERVAL_MS = 24L * 60L * 60L * 1000L
        const val MAX_GROUP_AVATAR_DATA_URI_LENGTH = 48_000

        fun shouldRefreshGroupAvatar(
            existingAvatarDataUri: String?,
            lastUpdatedAtMs: Long,
            nowMs: Long = System.currentTimeMillis()
        ): Boolean {
            if (existingAvatarDataUri.isNullOrBlank()) return true
            if (lastUpdatedAtMs <= 0L) return true
            return (nowMs - lastUpdatedAtMs) >= GROUP_AVATAR_REFRESH_INTERVAL_MS
        }

        fun avatarInitialForTitle(title: String): String {
            val cleaned = NotificationParser.cleanBiDi(title).trim()
            if (cleaned.isEmpty()) return "?"
            var i = 0
            while (i < cleaned.length) {
                val cp = cleaned.codePointAt(i)
                if (Character.isLetterOrDigit(cp)) {
                    return String(Character.toChars(cp)).uppercase(Locale.ROOT)
                }
                i += Character.charCount(cp)
            }
            val firstCp = cleaned.codePointAt(0)
            return String(Character.toChars(firstCp))
        }

        data class EncodedGroupAvatar(
            val dataUri: String,
            val iconHash: String,
            val jpegBytes: ByteArray
        )

        fun computeDataUriIconHash(dataUri: String?): String? {
            val trimmed = dataUri?.trim()?.takeIf { it.startsWith("data:image/") } ?: return null
            val b64 = trimmed.substringAfter("base64,", "").trim()
            if (b64.isBlank()) return null
            return runCatching {
                val decoded = java.util.Base64.getDecoder().decode(b64)
                if (decoded.isEmpty()) null else computeBytesSha256(decoded)
            }.getOrNull()
        }

        fun hasGroupIconHashChanged(previousHash: String?, newHash: String): Boolean {
            if (newHash.isBlank()) return false
            val prev = previousHash?.trim()?.takeIf { it.isNotBlank() } ?: return true
            return !prev.equals(newHash, ignoreCase = true)
        }

        /**
         * Samples opaque pixels near the perimeter of [argbPixels] so circular icons with
         * transparent corners (including WhatsApp's default dark group placeholders) get a
         * matching edge backdrop instead of a stark white halo when encoded to JPEG.
         */
        internal fun computeAvatarEdgeBackdropColor(
            argbPixels: IntArray,
            width: Int,
            height: Int,
            bounds: IntArray = computeOpaqueBounds(argbPixels, width, height)
        ): Int {
            if (argbPixels.isEmpty() || width <= 0 || height <= 0) return 0xFF1E293B.toInt()
            val minX = bounds[0].coerceIn(0, width - 1)
            val minY = bounds[1].coerceIn(0, height - 1)
            val maxX = bounds[2].coerceIn(minX, width - 1)
            val maxY = bounds[3].coerceIn(minY, height - 1)
            val cx = (minX + maxX) / 2f
            val cy = (minY + maxY) / 2f
            val radius = maxOf(1f, minOf(maxX - minX, maxY - minY) / 2f)
            val innerR = radius * 0.72f
            val outerR = radius * 0.94f

            var rSum = 0L
            var gSum = 0L
            var bSum = 0L
            var count = 0L
            val step = maxOf(1, minOf(width, height) / 48)
            var y = minY
            while (y <= maxY) {
                val dy = y - cy
                var x = minX
                while (x <= maxX) {
                    val px = argbPixels[y * width + x]
                    val alpha = (px ushr 24) and 0xFF
                    if (alpha >= 230) {
                        val dx = x - cx
                        val dist = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                        if (dist in innerR..outerR) {
                            rSum += (px ushr 16) and 0xFF
                            gSum += (px ushr 8) and 0xFF
                            bSum += px and 0xFF
                            count++
                        }
                    }
                    x += step
                }
                y += step
            }
            if (count == 0L) {
                for (i in argbPixels.indices step maxOf(1, argbPixels.size / 256)) {
                    val px = argbPixels[i]
                    if (((px ushr 24) and 0xFF) >= 200) {
                        rSum += (px ushr 16) and 0xFF
                        gSum += (px ushr 8) and 0xFF
                        bSum += px and 0xFF
                        count++
                    }
                }
            }
            if (count == 0L) return 0xFF1E293B.toInt()
            val r = (rSum / count).toInt().coerceIn(0, 255)
            val g = (gSum / count).toInt().coerceIn(0, 255)
            val b = (bSum / count).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        internal fun computeOpaqueBounds(argbPixels: IntArray, width: Int, height: Int): IntArray {
            if (argbPixels.isEmpty() || width <= 0 || height <= 0) {
                return intArrayOf(0, 0, maxOf(0, width - 1), maxOf(0, height - 1))
            }
            var minX = width
            var minY = height
            var maxX = -1
            var maxY = -1
            for (y in 0 until height) {
                val rowOff = y * width
                for (x in 0 until width) {
                    if (((argbPixels[rowOff + x] ushr 24) and 0xFF) >= 200) {
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }
            if (maxX < minX || maxY < minY) {
                return intArrayOf(0, 0, width - 1, height - 1)
            }
            return intArrayOf(minX, minY, maxX, maxY)
        }

        fun encodeGroupAvatarIconWithHash(context: Context, icon: Icon): EncodedGroupAvatar? {
            return runCatching {
                val drawable = icon.loadDrawable(context) ?: return@runCatching null
                val rawW = drawable.intrinsicWidth
                val rawH = drawable.intrinsicHeight
                if (rawW == 1 && rawH == 1) return@runCatching null
                val srcW = rawW.takeIf { it > 0 } ?: GROUP_AVATAR_SIZE_PX
                val srcH = rawH.takeIf { it > 0 } ?: GROUP_AVATAR_SIZE_PX
                val targetSize = GROUP_AVATAR_SIZE_PX
                val tempSize = minOf(maxOf(srcW, srcH, targetSize), 384)
                val tempBitmap = Bitmap.createBitmap(tempSize, tempSize, Bitmap.Config.ARGB_8888)
                val outBitmap = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
                try {
                    val tempCanvas = Canvas(tempBitmap)
                    drawable.isFilterBitmap = true
                    val bmpDrawable = drawable as? android.graphics.drawable.BitmapDrawable
                    val srcBitmap = bmpDrawable?.bitmap
                    val paint = android.graphics.Paint(
                        android.graphics.Paint.ANTI_ALIAS_FLAG or
                            android.graphics.Paint.FILTER_BITMAP_FLAG or
                            android.graphics.Paint.DITHER_FLAG
                    )
                    if (srcBitmap != null && !srcBitmap.isRecycled) {
                        val tmpScale = minOf(tempSize.toFloat() / srcW.toFloat(), tempSize.toFloat() / srcH.toFloat())
                        val tmpW = (srcW * tmpScale).toInt().coerceIn(1, tempSize)
                        val tmpH = (srcH * tmpScale).toInt().coerceIn(1, tempSize)
                        val tmpL = (tempSize - tmpW) / 2
                        val tmpT = (tempSize - tmpH) / 2
                        tempCanvas.drawBitmap(srcBitmap, null, android.graphics.Rect(tmpL, tmpT, tmpL + tmpW, tmpT + tmpH), paint)
                    } else {
                        drawable.setBounds(0, 0, tempSize, tempSize)
                        drawable.draw(tempCanvas)
                    }

                    val pixels = IntArray(tempSize * tempSize)
                    tempBitmap.getPixels(pixels, 0, tempSize, 0, 0, tempSize, tempSize)
                    val bounds = computeOpaqueBounds(pixels, tempSize, tempSize)
                    val rimColor = computeAvatarEdgeBackdropColor(pixels, tempSize, tempSize, bounds)

                    val cropW = (bounds[2] - bounds[0] + 1).coerceAtLeast(1)
                    val cropH = (bounds[3] - bounds[1] + 1).coerceAtLeast(1)
                    val srcRect = android.graphics.Rect(bounds[0], bounds[1], bounds[2] + 1, bounds[3] + 1)

                    val canvas = Canvas(outBitmap)
                    // Matching rim backdrop + slight overscan eliminates jagged white outlines around circular icons
                    canvas.drawColor(rimColor)
                    val overscanScale = maxOf(
                        targetSize.toFloat() / cropW.toFloat(),
                        targetSize.toFloat() / cropH.toFloat()
                    ) * 1.04f
                    val drawW = (cropW * overscanScale).toInt().coerceAtLeast(targetSize)
                    val drawH = (cropH * overscanScale).toInt().coerceAtLeast(targetSize)
                    val left = (targetSize - drawW) / 2
                    val top = (targetSize - drawH) / 2
                    val dstRect = android.graphics.Rect(left, top, left + drawW, top + drawH)
                    canvas.drawBitmap(tempBitmap, srcRect, dstRect, paint)

                    ByteArrayOutputStream().use { out ->
                        if (!outBitmap.compress(Bitmap.CompressFormat.JPEG, GROUP_AVATAR_JPEG_QUALITY, out)) {
                            return@runCatching null
                        }
                        val jpegBytes = out.toByteArray()
                        val dataUri = "data:image/jpeg;base64,${Base64.encodeToString(jpegBytes, Base64.NO_WRAP)}"
                        if (dataUri.length > MAX_GROUP_AVATAR_DATA_URI_LENGTH) {
                            return@runCatching null
                        }
                        val iconHash = computeBytesSha256(jpegBytes)
                        EncodedGroupAvatar(
                            dataUri = dataUri,
                            iconHash = iconHash,
                            jpegBytes = jpegBytes
                        )
                    }
                } finally {
                    tempBitmap.recycle()
                    outBitmap.recycle()
                }
            }.getOrNull()
        }

        fun encodeGroupAvatarIconToDataUri(context: Context, icon: Icon): String? =
            encodeGroupAvatarIconWithHash(context, icon)?.dataUri

        fun encodeCompressedJpegDataUri(
            file: File,
            maxDimension: Int = MAX_THUMB_DIM,
            quality: Int = THUMB_JPEG_QUALITY
        ): String? {
            if (!file.exists() || !file.isFile || file.length() <= 0L) return null
            return runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                val rawW = bounds.outWidth
                val rawH = bounds.outHeight
                if (rawW <= 0 || rawH <= 0) return null

                var sampleSize = 1
                while ((rawW / sampleSize) >= maxDimension * 2 || (rawH / sampleSize) >= maxDimension * 2) {
                    sampleSize *= 2
                }

                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null
                val scaled = if (decoded.width > maxDimension || decoded.height > maxDimension) {
                    val ratio = minOf(
                        maxDimension.toFloat() / decoded.width.toFloat(),
                        maxDimension.toFloat() / decoded.height.toFloat()
                    )
                    val targetW = (decoded.width * ratio).toInt().coerceAtLeast(1)
                    val targetH = (decoded.height * ratio).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                        if (it !== decoded) decoded.recycle()
                    }
                } else {
                    decoded
                }

                try {
                    ByteArrayOutputStream().use { out ->
                        if (!scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)) {
                            return null
                        }
                        val base64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                        "data:image/jpeg;base64,$base64"
                    }
                } finally {
                    scaled.recycle()
                }
            }.getOrNull()
        }

        private const val THERMAL_CACHE_TTL_MS = 15_000L
        private const val CHARGING_BATTERY_TEMP_THROTTLE_TENTHS_C = 445
        @Volatile
        private var cachedThermalThrottled: Boolean = false
        @Volatile
        private var cachedThermalThrottledCharging: Boolean = false
        @Volatile
        private var lastThermalCheckAtMs: Long = 0L

        fun isThermalStatusThrottled(status: Int, sdkInt: Int = Build.VERSION.SDK_INT): Boolean {
            return if (sdkInt >= Build.VERSION_CODES.Q) {
                status >= PowerManager.THERMAL_STATUS_MODERATE
            } else {
                false
            }
        }

        fun isThermalStatusThrottledWhileCharging(status: Int, sdkInt: Int = Build.VERSION.SDK_INT): Boolean {
            return if (sdkInt >= Build.VERSION_CODES.Q) {
                status >= PowerManager.THERMAL_STATUS_SEVERE
            } else {
                false
            }
        }

        /**
         * Pure thermal gate combining Android [PowerManager.getCurrentThermalStatus] (API 29+)
         * and [BatteryManager.EXTRA_TEMPERATURE] (in tenths of °C, >= 400 = 40.0°C on battery,
         * >= 445 = 44.5°C while charging so normal fast-charging warmth does not block charging syncs).
         */
        fun isThermalThrottledSignals(
            thermalStatus: Int,
            sdkInt: Int = Build.VERSION.SDK_INT,
            batteryTempTenthsC: Int? = null,
            isCharging: Boolean = false
        ): Boolean {
            if (isCharging) {
                if (isThermalStatusThrottledWhileCharging(thermalStatus, sdkInt)) {
                    return true
                }
                if (batteryTempTenthsC != null && batteryTempTenthsC >= CHARGING_BATTERY_TEMP_THROTTLE_TENTHS_C) {
                    return true
                }
                return false
            }
            if (isThermalStatusThrottled(thermalStatus, sdkInt)) {
                return true
            }
            if (batteryTempTenthsC != null && isBatteryTemperatureThrottled(batteryTempTenthsC)) {
                return true
            }
            return false
        }

        fun isThermalThrottled(context: Context, isCharging: Boolean = false): Boolean {
            val nowMs = System.currentTimeMillis()
            if (lastThermalCheckAtMs > 0L && (nowMs - lastThermalCheckAtMs) < THERMAL_CACHE_TTL_MS) {
                return if (isCharging) cachedThermalThrottledCharging else cachedThermalThrottled
            }
            var thermalStatus = PowerManager.THERMAL_STATUS_NONE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (pm != null) {
                    thermalStatus = runCatching { pm.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
                }
            }
            val batteryTemp = runCatching {
                val batteryIntent = context.applicationContext.registerReceiver(
                    null,
                    android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)
                )
                batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                    ?.takeIf { it != Int.MIN_VALUE }
            }.getOrNull()

            val throttledBattery = isThermalThrottledSignals(
                thermalStatus = thermalStatus,
                sdkInt = Build.VERSION.SDK_INT,
                batteryTempTenthsC = batteryTemp,
                isCharging = false
            )
            val throttledCharging = isThermalThrottledSignals(
                thermalStatus = thermalStatus,
                sdkInt = Build.VERSION.SDK_INT,
                batteryTempTenthsC = batteryTemp,
                isCharging = true
            )
            cachedThermalThrottled = throttledBattery
            cachedThermalThrottledCharging = throttledCharging
            lastThermalCheckAtMs = nowMs
            return if (isCharging) throttledCharging else throttledBattery
        }

        fun encodeCompressedJpegDataUriCached(
            context: Context,
            file: File,
            maxDimension: Int = MAX_THUMB_DIM,
            quality: Int = THUMB_JPEG_QUALITY,
            allowEncodeIfMissing: Boolean = true
        ): String? {
            if (!file.exists() || !file.isFile || file.length() <= 0L) return null
            val cacheDir = File(
                com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.getSecureNoBackupDir(context),
                THUMB_CACHE_DIR_NAME
            )
            val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
            val cacheKeyRaw = "$canonical|${file.length()}|${file.lastModified()}|$maxDimension|$quality"
            val keyHash = computeBytesSha256(cacheKeyRaw.toByteArray(Charsets.UTF_8)).take(32)
            val cacheFile = File(cacheDir, "$keyHash.b64")
            if (cacheFile.exists() && cacheFile.isFile && cacheFile.length() in 32L..150_000L) {
                val cached = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage
                    .readEncryptedText(cacheFile)?.trim()
                if (!cached.isNullOrBlank() && cached.startsWith("data:image/")) {
                    return cached
                }
            }
            if (!allowEncodeIfMissing || isThermalThrottled(context)) return null
            val encoded = encodeCompressedJpegDataUri(file, maxDimension = maxDimension, quality = quality)
                ?: return null
            runCatching {
                if (!cacheDir.exists()) cacheDir.mkdirs()
                com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.writeEncryptedText(cacheFile, encoded)
            }
            return encoded
        }

        /**
         * Fast 64-bit difference perceptual hash (9x8 grayscale dHash) + aspect ratio for detecting
         * WhatsApp HD + standard-res double-saves of the exact same photo (different SHA-256, same image).
         */
        fun computeImagePerceptualHash(file: File): Pair<Long, Float>? {
            return runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                val aspect = bounds.outWidth.toFloat() / bounds.outHeight.toFloat()
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= 36 && bounds.outHeight / (sample * 2) >= 32) {
                    sample *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val raw = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null
                val scaled = try {
                    Bitmap.createScaledBitmap(raw, 9, 8, true)
                } finally {
                    if (!raw.isRecycled) raw.recycle()
                }
                try {
                    val pixels = IntArray(72)
                    scaled.getPixels(pixels, 0, 9, 0, 0, 9, 8)
                    var hash = 0L
                    var bit = 0
                    for (y in 0 until 8) {
                        val rowOffset = y * 9
                        for (x in 0 until 8) {
                            val p1 = pixels[rowOffset + x]
                            val p2 = pixels[rowOffset + x + 1]
                            val l1 = (((p1 shr 16) and 0xFF) * 299 + ((p1 shr 8) and 0xFF) * 587 + (p1 and 0xFF) * 114)
                            val l2 = (((p2 shr 16) and 0xFF) * 299 + ((p2 shr 8) and 0xFF) * 587 + (p2 and 0xFF) * 114)
                            if (l1 > l2) {
                                hash = hash or (1L shl bit)
                            }
                            bit++
                        }
                    }
                    hash to aspect
                } finally {
                    if (!scaled.isRecycled) scaled.recycle()
                }
            }.getOrNull()
        }

        fun arePerceptualImagesDuplicate(a: Pair<Long, Float>, b: Pair<Long, Float>): Boolean {
            val aspectDiff = abs(a.second - b.second) / maxOf(a.second, b.second, 0.01f)
            if (aspectDiff > 0.06f) return false
            return java.lang.Long.bitCount(a.first xor b.first) <= 6
        }

        fun computeFileSha256(file: File): String? {
            if (!file.exists() || !file.isFile || file.length() <= 0L) return null
            return runCatching {
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().buffered().use { input ->
                    val buffer = ByteArray(8192)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        if (read > 0) digest.update(buffer, 0, read)
                    }
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }.getOrNull()
        }

        fun computeBytesSha256(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256")
            return digest.digest(bytes).joinToString("") { "%02x".format(it) }
        }

        fun isTemporaryPreviewFileName(fileName: String): Boolean {
            val lower = fileName.trim().lowercase()
            return lower.startsWith("wa_pic_") || lower.startsWith("wa_")
        }

        internal fun assignLocalMediaToMessages(
            messages: List<CapturedMessage>,
            files: List<AssignableMediaCandidate>,
            alreadyLinkedFileNames: Set<String> = emptySet(),
            hintedCategoryOverrides: Map<String, MediaCategory> = emptyMap(),
            expectedMediaCounts: Map<String, Int> = emptyMap(),
            allRecentMessagesContext: List<CapturedMessage> = messages,
            existingAttachmentMaxLastModifiedMsByMsgId: Map<String, Long> = emptyMap()
        ): Map<String, List<AssignableMediaCandidate>> {
            if (messages.isEmpty() || files.isEmpty()) return emptyMap()
            val assignments = LinkedHashMap<String, MutableList<AssignableMediaCandidate>>()
            val claimedKeys = HashSet<String>()
            val linkedLower = alreadyLinkedFileNames.mapTo(HashSet()) { it.trim().lowercase() }

            val nonDeletedTargets = messages.filterNot { it.isDeleted }
            if (nonDeletedTargets.isEmpty()) return emptyMap()

            fun messageDesiredCount(msg: CapturedMessage): Int {
                val explicit = expectedMediaCounts[msg.id] ?: 1
                val fromText = extractExpectedAlbumCountFromText(msg.messageText)
                return maxOf(explicit, fromText, 1)
            }

            fun messagePermanentCount(msg: CapturedMessage): Int {
                val existingPerm = msg.attachments.count { !isTemporaryPreviewFileName(it.fileName) }
                val newlyAdded = assignments[msg.id]?.size ?: 0
                return existingPerm + newlyAdded
            }

            fun effectiveHintCategory(msg: CapturedMessage): MediaCategory? {
                return hintedCategoryOverrides[msg.id]
                    ?: inferHintCategory(msg.messageText)
                    ?: msg.attachments.firstOrNull { it.category == MediaCategory.IMAGES }?.category
            }

            fun isHintCompatibleWithFile(hintCat: MediaCategory, file: AssignableMediaCandidate): Boolean {
                if (hintCat == file.category) return true
                if (hintCat == MediaCategory.VOICEMAILS && file.category == MediaCategory.AUDIO) return true
                if (hintCat == MediaCategory.STICKERS &&
                    file.category == MediaCategory.IMAGES &&
                    file.sanitizedFileName.endsWith(".webp", ignoreCase = true)
                ) {
                    return true
                }
                return false
            }

            fun isSenderEquivalent(a: CapturedMessage, b: CapturedMessage): Boolean {
                if (a.isFromSelf || b.isFromSelf) return a.isFromSelf && b.isFromSelf
                val sa = NotificationParser.cleanSenderName(a.senderName).lowercase()
                val sb = NotificationParser.cleanSenderName(b.senderName).lowercase()
                return sa.isNotBlank() && sa == sb
            }

            // Sort chronologically ascending with numeric WhatsApp sequence tie-breaking (WA0001..WA0050)
            val filesChronological = files
                .filter { f ->
                    f.sanitizedFileName.lowercase(Locale.ROOT) !in linkedLower
                }
                .sortedWith(MEDIA_CANDIDATE_CHRONO_COMPARATOR)

            val eligibleMediaMessages = nonDeletedTargets.filter { msg ->
                val hintCat = effectiveHintCategory(msg)
                val docHint = extractDocumentFilenameHint(msg.messageText)
                if (docHint == null && hintCat == null && msg.attachments.isEmpty()) return@filter false
                messagePermanentCount(msg) < messageDesiredCount(msg) || hintCat == MediaCategory.IMAGES
            }.sortedBy { it.timestamp }

            val contextMessages = allRecentMessagesContext
                .filterNot { it.isDeleted }
                .sortedBy { it.timestamp }

            for (file in filesChronological) {
                if (file.key in claimedKeys) continue
                if (file.sanitizedFileName.lowercase() in linkedLower) continue
                if (file.category == MediaCategory.DOCUMENTS) {
                    // Documents/PDFs match when the message explicitly signals a document/PDF (e.g. "Sent a PDF",
                    // "9 pages · PDF", "📄", or a matching/truncated filename) and strictly respects Sent/ vs incoming.
                    val matchingDocMsgs = eligibleMediaMessages.filter { msg ->
                        if (msg.isFromSelf != file.isSentFolder) return@filter false
                        val hintCat = effectiveHintCategory(msg)
                        val docHint = extractDocumentFilenameHint(msg.messageText)
                        if (hintCat != MediaCategory.DOCUMENTS && docHint == null) return@filter false
                        if (msg.attachments.any { !isTemporaryPreviewFileName(it.fileName) }) return@filter false
                        if (assignments[msg.id]?.isNotEmpty() == true) return@filter false
                        if (docHint != null) {
                            val hintStem = normalizeDocumentStemKey(File(NotificationParser.cleanBiDi(docHint)).nameWithoutExtension)
                            val fileStem = normalizeDocumentStemKey(File(file.sanitizedFileName).nameWithoutExtension)
                            if (hintStem.length >= 3 && fileStem.length >= 3 &&
                                !fileStem.contains(hintStem) && !hintStem.contains(fileStem)
                            ) {
                                return@filter false
                            }
                        }
                        val delta = file.lastModifiedMs - msg.timestamp
                        delta >= -MEDIA_PRE_SLACK_MS && delta <= SENT_MEDIA_WINDOW_MS
                    }
                    val docWinner = matchingDocMsgs.minWithOrNull(
                        compareBy<CapturedMessage>(
                            { if (extractDocumentFilenameHint(it.messageText) != null) 0 else 1 },
                            { abs(file.lastModifiedMs - it.timestamp) }
                        )
                    )
                    if (docWinner != null) {
                        claimedKeys.add(file.key)
                        linkedLower.add(file.sanitizedFileName.lowercase())
                        assignments.getOrPut(docWinner.id) { mutableListOf() }.add(file)
                    }
                    continue
                }

                val matchingMsgs = eligibleMediaMessages.filter { msg ->
                    val hintCat = effectiveHintCategory(msg) ?: return@filter false
                    if (!isHintCompatibleWithFile(hintCat, file)) return@filter false

                    // Strictly isolate Sent/ outgoing photos/videos/audio/stickers vs incoming files
                    if (file.category != MediaCategory.VOICEMAILS && msg.isFromSelf != file.isSentFolder) {
                        return@filter false
                    }
                    if (msg.sourcePackage == WHATSAPP_BUSINESS_PKG && file.isBusiness == false &&
                        hintedCategoryOverrides[msg.id] == null
                    ) {
                        return@filter false
                    }
                    if (msg.attachments.any { it.fileName.equals(file.sanitizedFileName, ignoreCase = true) }) {
                        return@filter false
                    }
                    if (assignments[msg.id]?.any { it.sanitizedFileName.equals(file.sanitizedFileName, ignoreCase = true) } == true) {
                        return@filter false
                    }

                    val currentCount = messagePermanentCount(msg)
                    val desiredCount = messageDesiredCount(msg)
                    val alreadyHasFile = currentCount > 0
                    val supportsMultiBurst = file.category == MediaCategory.IMAGES ||
                        (file.category == MediaCategory.VIDEOS && desiredCount >= 2)
                    if (alreadyHasFile && !supportsMultiBurst) {
                        return@filter false
                    }

                    // Tight arrival window (-20s..+150s, extended to +180s for multi-photo bursts):
                    // prevents old messages stealing delayed photos from later senders while allowing 5-20+ photo downloads.
                    val delta = file.lastModifiedMs - msg.timestamp
                    val maxDeltaWindow = if (file.category == MediaCategory.IMAGES && (currentCount >= 2 || desiredCount >= 2)) {
                        ALBUM_BURST_MAX_SPAN_MS
                    } else {
                        MEDIA_PROXIMITY_WINDOW_MS
                    }
                    if (delta < -MEDIA_PRE_SLACK_MS || delta > maxDeltaWindow) {
                        return@filter false
                    }
                    if (alreadyHasFile && currentCount >= desiredCount) {
                        val prevFiles = assignments[msg.id].orEmpty()
                        val prevAssignedMax = prevFiles.maxOfOrNull { it.lastModifiedMs } ?: Long.MIN_VALUE
                        val existingPermMax = existingAttachmentMaxLastModifiedMsByMsgId[msg.id] ?: Long.MIN_VALUE
                        val lastFileTs = maxOf(prevAssignedMax, existingPermMax, msg.timestamp)
                        val postDesiredMaxSpan = if (file.category == MediaCategory.IMAGES) ALBUM_BURST_MAX_SPAN_MS else 60_000L
                        if (abs(file.lastModifiedMs - lastFileTs) > ALBUM_BURST_FILE_GAP_MS || delta > postDesiredMaxSpan) {
                            return@filter false
                        }
                    }

                    // Arrival-order barrier: a delayed photo arriving AFTER another newer media wave
                    // in the same direction/category (including a separate-minute photo from the same sender >=45s later)
                    // MUST NEVER reach backwards to an older message.
                    val blockedByNewerWave = contextMessages.any { other ->
                        other.id != msg.id &&
                            other.timestamp > msg.timestamp &&
                            other.timestamp <= file.lastModifiedMs + 10_000L &&
                            (file.category == MediaCategory.VOICEMAILS || other.isFromSelf == file.isSentFolder) &&
                            (effectiveHintCategory(other)?.let { isHintCompatibleWithFile(it, file) } == true ||
                                (other.attachments.any { it.category == file.category } && !isSenderEquivalent(other, msg))) &&
                            (!isSenderEquivalent(other, msg) || messagePermanentCount(other) == 0 || (other.timestamp - msg.timestamp) >= 45_000L)
                    }
                    !blockedByNewerWave
                }

                if (matchingMsgs.isEmpty()) continue

                val winner = matchingMsgs.minWithOrNull(
                    compareBy<CapturedMessage>(
                        { if (effectiveHintCategory(it) == file.category) 0 else 1 },
                        { if (messagePermanentCount(it) < messageDesiredCount(it)) 0 else 1 },
                        { if (it.isFromSelf == file.isSentFolder) 0 else 1 },
                        { if (file.lastModifiedMs >= it.timestamp - 2_000L) 0 else 1 },
                        { abs(file.lastModifiedMs - it.timestamp) },
                        { -it.timestamp }
                    )
                ) ?: continue

                claimedKeys.add(file.key)
                linkedLower.add(file.sanitizedFileName.lowercase())
                assignments.getOrPut(winner.id) { mutableListOf() }.add(file)
            }

            assignments.values.forEach { list ->
                if (list.size > 1) {
                    list.sortWith(MEDIA_CANDIDATE_CHRONO_COMPARATOR)
                }
            }
            return assignments
        }

        internal fun matchOutgoingMediaTargetGroup(
            fileCategory: MediaCategory,
            fileLastModifiedMs: Long,
            isSentFolder: Boolean,
            trackedGroups: List<String>,
            messagesByGroup: Map<String, List<CapturedMessage>>,
            activeChatHistory: List<ActiveChatRecord>,
            preferredGroup: String? = null,
            lastSeenWhatsAppTitle: String? = null,
            fileName: String? = null
        ): String? {
            if (trackedGroups.isEmpty()) return null
            // Never guess or inject local files into a group from activeChatHistory or preferredGroup.
            // Only match when an existing unattached real outgoing message in that exact tracked group
            // explicitly represents that attachment (and for Documents, strictly matches the filename).
            @Suppress("UNUSED_VARIABLE")
            val ignoredHistory = activeChatHistory
            @Suppress("UNUSED_VARIABLE")
            val ignoredPreferred = preferredGroup
            @Suppress("UNUSED_VARIABLE")
            val ignoredLastSeen = lastSeenWhatsAppTitle
            @Suppress("UNUSED_VARIABLE")
            val ignoredSentFolder = isSentFolder

            if (fileCategory == MediaCategory.DOCUMENTS) {
                val cleanFileName = fileName?.trim()?.takeIf { it.isNotBlank() } ?: return null
                val cleanFile = File(cleanFileName)
                val targetClean = NotificationParser.cleanBiDi(cleanFile.name)
                val targetSanitized = HtmlGenerator.sanitizeFolderName(cleanFile.name)
                val targetExt = extractDocumentExtension(targetClean)
                val targetStemKey = normalizeDocumentStemKey(cleanFile.nameWithoutExtension)

                var bestDocGroup: String? = null
                var bestDocDelta = Long.MAX_VALUE
                var fallbackDocGroup: String? = null
                var fallbackDocDelta = Long.MAX_VALUE
                for (group in trackedGroups) {
                    val msgs = messagesByGroup[group].orEmpty()
                    for (msg in msgs) {
                        if (msg.isDeleted || !msg.isFromSelf) continue
                        if (msg.attachments.any { !isTemporaryPreviewFileName(it.fileName) }) continue
                        val delta = abs(fileLastModifiedMs - msg.timestamp)
                        val hint = extractDocumentFilenameHint(msg.messageText)
                        if (hint != null) {
                            val hintClean = NotificationParser.cleanBiDi(hint)
                            val hintSanitized = HtmlGenerator.sanitizeFolderName(hintClean)
                            val hintExt = extractDocumentExtension(hintClean)
                            val hintStemKey = normalizeDocumentStemKey(File(hintClean).nameWithoutExtension)
                            val filenameMatch = targetClean.equals(hintClean, ignoreCase = true) ||
                                targetSanitized.equals(hintSanitized, ignoreCase = true) ||
                                (hintStemKey.length >= 3 && targetStemKey.length >= 3 &&
                                    (hintExt.isBlank() || targetExt.equals(hintExt, ignoreCase = true)) &&
                                    (targetStemKey == hintStemKey || targetStemKey.startsWith(hintStemKey) || hintStemKey.startsWith(targetStemKey)))
                            if (filenameMatch && delta < bestDocDelta) {
                                bestDocDelta = delta
                                bestDocGroup = group
                                continue
                            }
                        }
                        // Fallback for self-sent PDFs/documents that carry real document metadata (pages/size/type)
                        // rather than a bare generic "📄 Document" placeholder
                        val lowerMsg = NotificationParser.cleanBiDi(msg.messageText).lowercase(Locale.ROOT)
                        val hasRichDocMeta = lowerMsg.contains("pages") ||
                            lowerMsg.contains("page") ||
                            lowerMsg.contains("עמודים") ||
                            lowerMsg.contains("עמוד") ||
                            lowerMsg.contains("pdf") ||
                            lowerMsg.contains("docx") ||
                            lowerMsg.contains("xlsx") ||
                            lowerMsg.contains("pptx") ||
                            Regex("\\b\\d+(?:\\.\\d+)?\\s*(?:kb|mb|gb)\\b", RegexOption.IGNORE_CASE).containsMatchIn(lowerMsg)
                        if (delta <= SENT_MEDIA_WINDOW_MS &&
                            hasRichDocMeta &&
                            inferHintCategory(msg.messageText) == MediaCategory.DOCUMENTS &&
                            delta < fallbackDocDelta
                        ) {
                            fallbackDocDelta = delta
                            fallbackDocGroup = group
                        }
                    }
                }
                return bestDocGroup ?: fallbackDocGroup
            }

            var bestSelfGroup: String? = null
            var bestSelfDelta = Long.MAX_VALUE
            for (group in trackedGroups) {
                val msgs = messagesByGroup[group].orEmpty()
                for (msg in msgs) {
                    if (msg.isDeleted || !msg.isFromSelf) continue
                    if (msg.attachments.any { !isTemporaryPreviewFileName(it.fileName) }) continue
                    if (inferHintCategory(msg.messageText) != fileCategory) continue
                    val delta = abs(fileLastModifiedMs - msg.timestamp)
                    if (delta <= 3 * 60_000L && delta < bestSelfDelta) {
                        bestSelfDelta = delta
                        bestSelfGroup = group
                    }
                }
            }
            return bestSelfGroup
        }

        internal fun matchesPendingDocumentFileName(observedPathOrName: String, pendingFileName: String): Boolean {
            val obsFile = File(observedPathOrName.trim())
            val pendFile = File(NotificationParser.cleanBiDi(pendingFileName).trim())
            val obsClean = NotificationParser.cleanBiDi(obsFile.name)
            val pendClean = pendFile.name
            if (obsClean.isBlank() || pendClean.isBlank()) return false
            if (obsClean.equals(pendClean, ignoreCase = true)) return true
            if (HtmlGenerator.sanitizeFolderName(obsClean).equals(HtmlGenerator.sanitizeFolderName(pendClean), ignoreCase = true)) {
                return true
            }
            val obsExt = extractDocumentExtension(obsClean)
            val pendExt = extractDocumentExtension(pendClean)
            if (obsExt.isBlank() || !obsExt.equals(pendExt, ignoreCase = true)) return false
            val obsStem = normalizeDocumentStemKey(obsFile.nameWithoutExtension)
            val pendStem = normalizeDocumentStemKey(pendFile.nameWithoutExtension)
            return obsStem.isNotBlank() && obsStem == pendStem
        }

        internal fun canonicalClaimKey(file: File): String =
            runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)

        internal fun isClaimedFile(file: File, claimedSourceFiles: Set<String>): Boolean {
            val canonical = canonicalClaimKey(file)
            val absPath = file.absolutePath
            if (canonical in claimedSourceFiles || absPath in claimedSourceFiles) return true
            val canonicalLegacyPrefix = "$canonical|"
            val absLegacyPrefix = "$absPath|"
            return claimedSourceFiles.any {
                it.startsWith(canonicalLegacyPrefix) || it.startsWith(absLegacyPrefix)
            }
        }

        /**
         * Targeted, zero-recursion media folder scan: checks the category root, optional `Private/`,
         * `Sent/`, and (for Voice Notes) up to the 4 newest `YYYYWW` subfolders (+1 nested child dir).
         */
        internal fun collectTargetedCategoryFiles(
            categoryDir: File,
            category: MediaCategory,
            isBusiness: Boolean?,
            sentAndVoiceOnly: Boolean,
            minTime: Long,
            maxTime: Long,
            claimedSourceFiles: Set<String>,
            seenFilePaths: MutableSet<String>,
            out: MutableList<LocalMediaCandidate>
        ) {
            fun collectFlatFiles(dir: File, isSent: Boolean) {
                val files = dir.listFiles() ?: return
                for (child in files) {
                    if (!child.isFile) continue
                    val name = child.name
                    if (name.startsWith(".") ||
                        name.equals(".nomedia", ignoreCase = true) ||
                        name.endsWith(".tmp", ignoreCase = true) ||
                        child.length() <= 0L
                    ) {
                        continue
                    }
                    val canonical = canonicalClaimKey(child)
                    if (!seenFilePaths.add(canonical)) continue
                    val mod = child.lastModified()
                    if (mod in minTime..maxTime && !isClaimedFile(child, claimedSourceFiles)) {
                        out.add(LocalMediaCandidate(child, category, isSent, isBusiness))
                    }
                }
            }

            if (!sentAndVoiceOnly || category == MediaCategory.VOICEMAILS) {
                collectFlatFiles(categoryDir, isSent = false)
            }
            if (!sentAndVoiceOnly) {
                val privateDir = File(categoryDir, "Private")
                if (privateDir.exists() && privateDir.isDirectory) {
                    collectFlatFiles(privateDir, isSent = false)
                }
            }
            val sentDir = File(categoryDir, "Sent")
            if (sentDir.exists() && sentDir.isDirectory) {
                collectFlatFiles(sentDir, isSent = true)
            }
            if (category == MediaCategory.VOICEMAILS) {
                val weekDirs = categoryDir.listFiles { child ->
                    child.isDirectory &&
                        !child.name.startsWith(".") &&
                        !child.name.equals("Sent", ignoreCase = true) &&
                        !child.name.equals("Private", ignoreCase = true)
                }?.sortedByDescending { it.name }?.take(4).orEmpty()
                for (weekDir in weekDirs) {
                    collectFlatFiles(weekDir, isSent = false)
                    val nestedDirs = weekDir.listFiles { nested ->
                        nested.isDirectory && !nested.name.startsWith(".")
                    }.orEmpty()
                    for (nestedDir in nestedDirs) {
                        collectFlatFiles(nestedDir, isSent = false)
                    }
                }
            }
        }
    }

    fun ensureGroupMediaDirectories(groupDir: File) {
        if (!groupDir.exists()) {
            groupDir.mkdirs()
        }
        for (folderName in MediaCategory.ALL_FOLDER_NAMES) {
            val subDir = File(groupDir, folderName)
            if (!subDir.exists()) {
                subDir.mkdirs()
            }
        }
    }

    fun extractNotificationMedia(
        candidate: ExtractedMessageCandidate,
        messageId: String,
        groupDir: File,
        pictureBitmap: Bitmap?,
        skipThumbnailEncoding: Boolean = false
    ): List<MediaAttachment> {
        ensureGroupMediaDirectories(groupDir)
        val saved = mutableListOf<MediaAttachment>()

        val hintCat = inferHintCategory(candidate.messageText)
        if (!candidate.mediaUri.isNullOrBlank()) {
            copyFromContentUri(
                uriString = candidate.mediaUri,
                mimeType = candidate.mediaMimeType,
                messageId = messageId,
                groupDir = groupDir,
                skipThumbnailEncoding = skipThumbnailEncoding,
                expectedCategory = hintCat
            )?.let { saved.add(it) }
        }

        val allowBitmapFallback = hintCat == null || hintCat == MediaCategory.IMAGES
        if (allowBitmapFallback &&
            candidate.hasPictureExtra &&
            pictureBitmap != null &&
            saved.none {
                it.category == MediaCategory.IMAGES ||
                    it.category == MediaCategory.STICKERS ||
                    it.category == MediaCategory.VIDEOS
            }
        ) {
            saveBitmap(
                bitmap = pictureBitmap,
                messageId = messageId,
                groupDir = groupDir,
                skipThumbnailEncoding = skipThumbnailEncoding
            )?.let { saved.add(it) }
        }

        return saved
    }

    fun scanLocalWhatsAppMediaForMessages(
        messages: List<CapturedMessage>,
        groupRootDirResolver: (String) -> File,
        claimedSourceFiles: MutableSet<String>,
        alreadyLinkedFileNames: Set<String> = emptySet(),
        hintedCategoryOverrides: Map<String, MediaCategory> = emptyMap(),
        expectedMediaCounts: Map<String, Int> = emptyMap(),
        allRecentMessagesContext: List<CapturedMessage> = messages
    ): Map<String, List<MediaAttachment>> {
        if (messages.isEmpty()) return emptyMap()
        val now = System.currentTimeMillis()
        val result = mutableMapOf<String, MutableList<MediaAttachment>>()
        val linkedNamesLower = alreadyLinkedFileNames.mapTo(HashSet()) { it.trim().lowercase() }

        // 1. Strict filename match ONLY for real messages that explicitly reference a document filename.
        val docMessages = messages
            .filter { msg ->
                !msg.isDeleted &&
                    msg.attachments.none { !isTemporaryPreviewFileName(it.fileName) } &&
                    extractDocumentFilenameHint(msg.messageText) != null
            }
            .sortedByDescending { it.timestamp }

        if (docMessages.isNotEmpty()) {
            val neededCategories = linkedSetOf(MediaCategory.DOCUMENTS)
            for (msg in docMessages) {
                val docHint = extractDocumentFilenameHint(msg.messageText) ?: continue
                val ext = extractDocumentExtension(docHint)
                when (ext) {
                    in setOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav") -> {
                        neededCategories.add(MediaCategory.AUDIO)
                        neededCategories.add(MediaCategory.VOICEMAILS)
                    }
                    in setOf("mp4", "mov", "mkv", "avi", "webm", "3gp") -> {
                        neededCategories.add(MediaCategory.VIDEOS)
                    }
                    in setOf("webp", "heic", "heif", "jpg", "jpeg", "png", "gif", "svg") -> {
                        neededCategories.add(MediaCategory.IMAGES)
                    }
                }
            }

            val maxDocTime = maxOf(docMessages.maxOf { it.timestamp } + MEDIA_PROXIMITY_WINDOW_MS, now + 10_000L)
            val candidatesByCategory = collectRecentWhatsAppFiles(
                sourcePackageFilter = null,
                minTime = 0L,
                maxTime = maxDocTime,
                claimedSourceFiles = emptySet(),
                documentMinTime = 0L,
                allowedCategories = neededCategories
            ).toMutableList()

            val seenPaths = candidatesByCategory.mapTo(HashSet()) { canonicalClaimKey(it.file) }
            val distinctGroups = docMessages.map { it.groupName }.distinct()
            for (gName in distinctGroups) {
                val groupDocsDir = File(groupRootDirResolver(gName), MediaCategory.DOCUMENTS.folderName)
                val existingDocs = groupDocsDir.listFiles()?.filter {
                    it.isFile && it.length() > 0L && !it.name.startsWith(".") && !isTemporaryPreviewFileName(it.name)
                }.orEmpty()
                for (docFile in existingDocs) {
                    val key = canonicalClaimKey(docFile)
                    if (seenPaths.add(key)) {
                        candidatesByCategory.add(
                            LocalMediaCandidate(
                                file = docFile,
                                category = MediaCategory.DOCUMENTS,
                                isSentFolder = false,
                                isBusiness = null
                            )
                        )
                    }
                }
            }

            val newlyClaimed = hashSetOf<String>()
            for (msg in docMessages) {
                val docFilenameHint = extractDocumentFilenameHint(msg.messageText) ?: continue

                val hintClean = NotificationParser.cleanBiDi(docFilenameHint)
                val hintSanitized = HtmlGenerator.sanitizeFolderName(hintClean)
                val hintBase = File(hintClean).nameWithoutExtension
                val hintStemKey = normalizeDocumentStemKey(hintBase)
                val hintExt = extractDocumentExtension(hintClean)
                val filenameMatches = candidatesByCategory
                    .filter { item ->
                        val itemExt = extractDocumentExtension(item.file.name)
                        if (item.category != MediaCategory.DOCUMENTS &&
                            !itemExt.equals(hintExt, ignoreCase = true)
                        ) {
                            return@filter false
                        }
                        val pathKey = canonicalClaimKey(item.file)
                        if (pathKey in newlyClaimed) return@filter false
                        val sanitizedItemName = HtmlGenerator.sanitizeFolderName(item.file.name)
                        val alreadyHasSameFile = msg.attachments.any {
                            it.fileName.equals(sanitizedItemName, ignoreCase = true)
                        }
                        if (alreadyHasSameFile) return@filter false
                        val fileNameClean = NotificationParser.cleanBiDi(item.file.name)
                        val itemStemKey = normalizeDocumentStemKey(item.file.nameWithoutExtension)
                        fileNameClean.equals(hintClean, ignoreCase = true) ||
                            sanitizedItemName.equals(hintSanitized, ignoreCase = true) ||
                            (hintBase.isNotBlank() &&
                                hintExt.isNotBlank() &&
                                itemExt.equals(hintExt, ignoreCase = true) &&
                                hintStemKey.isNotBlank() &&
                                itemStemKey == hintStemKey)
                    }
                    .sortedWith(
                        compareBy<LocalMediaCandidate>(
                            { if (NotificationParser.cleanBiDi(it.file.name).equals(hintClean, ignoreCase = true)) 0 else 1 },
                            { if (HtmlGenerator.sanitizeFolderName(it.file.name).lowercase() in linkedNamesLower) 1 else 0 },
                            { if (msg.isFromSelf == it.isSentFolder) 0 else 1 },
                            { abs(it.lastModifiedMs - msg.timestamp) }
                        )
                    )

                if (filenameMatches.isNotEmpty()) {
                    val bestMatch = filenameMatches.first()
                    val groupDir = groupRootDirResolver(msg.groupName)
                    ensureGroupMediaDirectories(groupDir)
                    val copied = copyCandidateToGroup(bestMatch, MediaCategory.DOCUMENTS, groupDir)
                    if (copied != null) {
                        newlyClaimed.add(canonicalClaimKey(bestMatch.file))
                        linkedNamesLower.add(copied.fileName.trim().lowercase())
                        markClaimed(bestMatch.file, claimedSourceFiles)
                        result.getOrPut(msg.id) { mutableListOf() }.add(copied)
                    }
                }
            }
        }

        // 2. Confirmed WhatsApp media & multi-media burst resolution strictly for real captured media messages
        // (Images, Videos, Voicemails, Audio, Stickers). Never synthesizes fake messages from stray local files.
        val mediaMessages = messages
            .filter { msg ->
                if (msg.isDeleted) return@filter false
                if (extractDocumentFilenameHint(msg.messageText) != null) return@filter false
                if (NotificationParser.isLocationSignalText(msg.messageText) &&
                    !NotificationParser.isGenericMediaPlaceholderOnly(msg.messageText)
                ) {
                    return@filter false
                }
                if (NotificationParser.isPollText(msg.messageText) ||
                    CallParser.parse(msg.messageText) != null ||
                    com.veltz_org.wadrivesync.data.model.EventParser.isEventText(msg.messageText) ||
                    NotificationParser.isContactCardText(msg.messageText)
                ) {
                    return@filter false
                }
                val hintCat = hintedCategoryOverrides[msg.id] ?: inferHintCategory(msg.messageText)
                val expectedCount = maxOf(
                    expectedMediaCounts[msg.id] ?: 1,
                    extractExpectedAlbumCountFromText(msg.messageText),
                    1
                )
                val hasConfirmedMediaSignal = (hintCat != null && hintCat != MediaCategory.DOCUMENTS) ||
                    expectedCount >= 2 ||
                    msg.attachments.any { it.category == MediaCategory.IMAGES }
                if (!hasConfirmedMediaSignal) return@filter false
                if (abs(now - msg.timestamp) > IMAGE_RECONCILE_MAX_AGE_MS) return@filter false

                val permCount = msg.attachments.count { !isTemporaryPreviewFileName(it.fileName) }
                val isImageBurst = hintCat == MediaCategory.IMAGES ||
                    msg.attachments.any { it.category == MediaCategory.IMAGES }
                permCount == 0 ||
                    permCount < expectedCount ||
                    (isImageBurst && abs(now - msg.timestamp) <= IMAGE_RECONCILE_ACTIVE_BURST_MS)
            }
            .sortedBy { it.timestamp }

        if (mediaMessages.isNotEmpty()) {
            val neededCategories = linkedSetOf<MediaCategory>()
            val effectiveOverrides = LinkedHashMap<String, MediaCategory>(hintedCategoryOverrides)
            val existingMaxLastModByMsgId = HashMap<String, Long>(mediaMessages.size)
            for (msg in mediaMessages) {
                val cat = effectiveOverrides[msg.id]
                    ?: inferHintCategory(msg.messageText)
                    ?: msg.attachments.firstOrNull { it.category != MediaCategory.DOCUMENTS }?.category
                    ?: MediaCategory.IMAGES
                effectiveOverrides.putIfAbsent(msg.id, cat)
                neededCategories.add(cat)
                if (cat == MediaCategory.VOICEMAILS) {
                    neededCategories.add(MediaCategory.AUDIO)
                } else if (cat == MediaCategory.STICKERS) {
                    neededCategories.add(MediaCategory.IMAGES)
                }
                if (msg.attachments.isNotEmpty()) {
                    val grpDir = groupRootDirResolver(msg.groupName)
                    var maxMod = Long.MIN_VALUE
                    for (att in msg.attachments) {
                        if (isTemporaryPreviewFileName(att.fileName)) continue
                        val localF = File(grpDir, att.relativePath)
                        if (localF.exists()) {
                            val lm = localF.lastModified()
                            if (lm > maxMod) maxMod = lm
                        }
                    }
                    if (maxMod > 0L) {
                        existingMaxLastModByMsgId[msg.id] = maxMod
                    }
                }
            }
            val minMediaTs = mediaMessages.minOf { it.timestamp } - MEDIA_PRE_SLACK_MS
            val maxMediaTs = maxOf(mediaMessages.maxOf { it.timestamp } + ALBUM_BURST_MAX_SPAN_MS, now + 10_000L)
            val localMediaItems = collectRecentWhatsAppFiles(
                sourcePackageFilter = null,
                minTime = maxOf(0L, minMediaTs),
                maxTime = maxMediaTs,
                claimedSourceFiles = claimedSourceFiles,
                documentMinTime = maxOf(0L, minMediaTs),
                allowedCategories = neededCategories
            ).filter { it.category != MediaCategory.DOCUMENTS }

            if (localMediaItems.isNotEmpty()) {
                val localByKey = LinkedHashMap<String, LocalMediaCandidate>(localMediaItems.size)
                val assignable = ArrayList<AssignableMediaCandidate>(localMediaItems.size)
                for (item in localMediaItems) {
                    val key = canonicalClaimKey(item.file)
                    if (key in localByKey) continue
                    localByKey[key] = item
                    assignable.add(
                        AssignableMediaCandidate(
                            key = key,
                            category = item.category,
                            isSentFolder = item.isSentFolder,
                            isBusiness = item.isBusiness,
                            lastModifiedMs = item.lastModifiedMs,
                            sanitizedFileName = HtmlGenerator.sanitizeFolderName(item.file.name)
                        )
                    )
                }
                val assignedByMsgId = assignLocalMediaToMessages(
                    messages = mediaMessages,
                    files = assignable,
                    alreadyLinkedFileNames = linkedNamesLower,
                    hintedCategoryOverrides = effectiveOverrides,
                    expectedMediaCounts = expectedMediaCounts,
                    allRecentMessagesContext = allRecentMessagesContext,
                    existingAttachmentMaxLastModifiedMsByMsgId = existingMaxLastModByMsgId
                )
                val msgById = mediaMessages.associateBy { it.id }
                for ((msgId, assignedList) in assignedByMsgId) {
                    val msg = msgById[msgId] ?: continue
                    val groupDir = groupRootDirResolver(msg.groupName)
                    ensureGroupMediaDirectories(groupDir)
                    val orderedAssigned = assignedList.sortedWith(MEDIA_CANDIDATE_CHRONO_COMPARATOR)
                    val targetHintCat = effectiveOverrides[msgId]
                    for (cand in orderedAssigned) {
                        val localCand = localByKey[cand.key] ?: continue
                        val targetCategory = when {
                            targetHintCat == MediaCategory.VOICEMAILS && cand.category == MediaCategory.AUDIO ->
                                MediaCategory.VOICEMAILS
                            targetHintCat == MediaCategory.STICKERS && cand.category == MediaCategory.IMAGES ->
                                MediaCategory.STICKERS
                            else -> cand.category
                        }
                        val copied = copyCandidateToGroup(localCand, targetCategory, groupDir) ?: continue
                        markClaimed(localCand.file, claimedSourceFiles)
                        linkedNamesLower.add(copied.fileName.trim().lowercase(Locale.ROOT))
                        result.getOrPut(msgId) { mutableListOf() }.add(copied)
                    }
                }
            }
        }

        return result
    }

    /**
     * Scans WhatsApp's `Sent/` subfolders (Images/Video/Documents/Audio/Gifs/Stickers) and
     * `WhatsApp Voice Notes/<YYYYWW>/` for files modified in the last ~2 minutes while the user
     * has a tracked chat open, copies them to app-private encrypted `WADriveSync/<Group_Name>/<Category>/`,
     * and logs them as outgoing `"You"` media messages deduplicated strictly by source file path.
     */
    internal fun collectNewSentMediaCandidates(
        sourcePackageFilter: String?,
        claimedSourceFiles: Set<String>
    ): List<LocalMediaCandidate> {
        val now = System.currentTimeMillis()
        val minTime = now - SENT_MEDIA_WINDOW_MS
        val maxTime = now + 60_000L
        return collectRecentWhatsAppFiles(
            sourcePackageFilter = sourcePackageFilter?.takeIf { it == WHATSAPP_PKG || it == WHATSAPP_BUSINESS_PKG },
            minTime = minTime,
            maxTime = maxTime,
            claimedSourceFiles = claimedSourceFiles,
            sentAndVoiceOnly = true
        ).filter { candidate ->
            candidate.isSentFolder || candidate.category == MediaCategory.VOICEMAILS
        }.sortedBy { it.lastModifiedMs }
    }

    internal fun buildSentMediaMessage(
        candidate: LocalMediaCandidate,
        groupName: String,
        sourcePackage: String,
        groupDir: File,
        claimedSourceFiles: MutableSet<String>
    ): CapturedMessage? {
        if (isClaimed(candidate.file, claimedSourceFiles)) return null
        ensureGroupMediaDirectories(groupDir)
        val copied = copyCandidateToGroup(candidate, candidate.category, groupDir) ?: return null
        val claimPath = canonicalClaimKey(candidate.file)
        markClaimed(candidate.file, claimedSourceFiles)

        val label = when (candidate.category) {
            MediaCategory.IMAGES -> "Photo"
            MediaCategory.VIDEOS -> "Video"
            MediaCategory.VOICEMAILS -> "Voicemail"
            MediaCategory.AUDIO -> "Audio (${copied.fileName})"
            MediaCategory.DOCUMENTS -> "Document: ${copied.fileName}"
            MediaCategory.STICKERS -> "Sticker"
        }
        val ts = candidate.lastModifiedMs.takeIf { it > 0L } ?: System.currentTimeMillis()
        val msgId = com.veltz_org.wadrivesync.service.MessageDeduplicator.createMessageId(
            groupName = groupName,
            senderName = "You",
            messageText = "sent_media:$claimPath",
            timestamp = ts
        )
        return CapturedMessage(
            id = msgId,
            groupName = groupName,
            senderName = "You",
            messageText = label,
            timestamp = ts,
            sourcePackage = sourcePackage,
            isFromSelf = true,
            attachments = listOf(copied)
        )
    }

    fun collectNewSentMediaForActiveGroup(
        @Suppress("UNUSED_PARAMETER") groupName: String,
        @Suppress("UNUSED_PARAMETER") sourcePackage: String,
        @Suppress("UNUSED_PARAMETER") groupDir: File,
        @Suppress("UNUSED_PARAMETER") claimedSourceFiles: MutableSet<String>
    ): List<CapturedMessage> = emptyList()

    fun collectNewStandaloneMediaForActiveGroup(
        @Suppress("UNUSED_PARAMETER") groupName: String,
        @Suppress("UNUSED_PARAMETER") sourcePackage: String,
        @Suppress("UNUSED_PARAMETER") groupDir: File,
        @Suppress("UNUSED_PARAMETER") claimedSourceFiles: MutableSet<String>
    ): List<CapturedMessage> = emptyList()

    private fun findExistingFileByNameOrHash(
        targetDir: File,
        desiredFileName: String,
        expectedLength: Long,
        expectedSha256: String?
    ): File? {
        if (!targetDir.exists() || !targetDir.isDirectory) return null
        val existingFiles = targetDir.listFiles()?.filter { it.isFile && it.length() > 0L }.orEmpty()
        if (existingFiles.isEmpty()) return null

        // 1. Exact case-insensitive filename match with same byte length
        val nameMatch = existingFiles.firstOrNull {
            it.name.trim().equals(desiredFileName.trim(), ignoreCase = true) &&
                it.length() == expectedLength
        }
        if (nameMatch != null) return nameMatch

        // 2. Same byte size + SHA-256 content hash
        if (!expectedSha256.isNullOrBlank()) {
            val hashMatch = existingFiles.firstOrNull { candidate ->
                candidate.length() == expectedLength &&
                    computeFileSha256(candidate) == expectedSha256
            }
            if (hashMatch != null) return hashMatch
        }
        return null
    }

    fun deduplicateGroupMediaDirectory(groupDir: File): Map<String, MediaAttachment> {
        if (!groupDir.exists() || !groupDir.isDirectory) return emptyMap()
        val remappedByOldRelativePath = LinkedHashMap<String, MediaAttachment>()
        for (category in MediaCategory.entries) {
            val subDir = File(groupDir, category.folderName)
            if (!subDir.exists() || !subDir.isDirectory) continue
            val files = subDir.listFiles()?.filter { it.isFile && it.length() > 0L }.orEmpty()
            if (files.size <= 1) continue

            // Sort so real WhatsApp filenames come before temp wa_pic_* files; for IMAGES, prefer larger HD copies first
            val sorted = files.sortedWith(
                compareBy<File>(
                    { if (isTemporaryPreviewFileName(it.name)) 1 else 0 },
                    { if (category == MediaCategory.IMAGES) -it.length() else 0L },
                    { it.lastModified() },
                    { it.name.lowercase() }
                )
            )
            val keptByHash = LinkedHashMap<String, File>()
            val keptPerceptual = ArrayList<Pair<Pair<Long, Float>, File>>()
            for (file in sorted) {
                val hash = computeFileSha256(file) ?: continue
                val key = "${file.length()}:$hash"
                var existingPrimary = keptByHash[key]
                var pHash: Pair<Long, Float>? = null
                if (existingPrimary == null && category == MediaCategory.IMAGES) {
                    pHash = computeImagePerceptualHash(file)
                    if (pHash != null) {
                        existingPrimary = keptPerceptual.firstOrNull { (keptHash, _) ->
                            arePerceptualImagesDuplicate(keptHash, pHash)
                        }?.second
                    }
                }
                if (existingPrimary == null) {
                    keptByHash[key] = file
                    if (pHash != null) {
                        keptPerceptual.add(pHash to file)
                    }
                } else if (existingPrimary.absolutePath != file.absolutePath) {
                    val oldRelPath = "${category.folderName}/${file.name}"
                    val newRelPath = "${category.folderName}/${existingPrimary.name}"
                    val ext = existingPrimary.extension.lowercase()
                    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                    val thumb = if (category == MediaCategory.IMAGES) {
                        encodeCompressedJpegDataUriCached(context, existingPrimary)
                    } else {
                        null
                    }
                    remappedByOldRelativePath[oldRelPath] = MediaAttachment(
                        category = category,
                        relativePath = newRelPath,
                        mimeType = mime,
                        fileName = existingPrimary.name,
                        thumbnailDataUri = thumb
                    )
                    runCatching { file.delete() }
                }
            }
        }
        return remappedByOldRelativePath
    }

    private fun resolveOrWriteUniqueFile(
        targetDir: File,
        desiredFileName: String,
        bytes: ByteArray
    ): File {
        val sha256 = computeBytesSha256(bytes)
        val existingMatch = findExistingFileByNameOrHash(
            targetDir = targetDir,
            desiredFileName = desiredFileName,
            expectedLength = bytes.size.toLong(),
            expectedSha256 = sha256
        )
        if (existingMatch != null) return existingMatch
        return resolveUniqueTargetFile(targetDir, desiredFileName, bytes.size.toLong(), sha256).also { dest ->
            if (!dest.exists()) {
                FileOutputStream(dest).use { output ->
                    output.write(bytes)
                }
            }
        }
    }

    private fun copyFromContentUri(
        uriString: String,
        mimeType: String?,
        messageId: String,
        groupDir: File,
        skipThumbnailEncoding: Boolean = false,
        expectedCategory: MediaCategory? = null
    ): MediaAttachment? {
        return runCatching {
            val uri = Uri.parse(uriString)
            val resolvedMime = mimeType ?: context.contentResolver.getType(uri)
            val ext = MimeTypeMap.getSingleton()
                .getExtensionFromMimeType(resolvedMime)
                ?.takeIf { it.isNotBlank() }
                ?: defaultExtensionForMime(resolvedMime)

            val fileName = "wa_${messageId.take(12)}.$ext"
            val rawCategory = MediaCategory.fromMimeType(resolvedMime, fileName)
            val category = if (expectedCategory == MediaCategory.STICKERS && rawCategory == MediaCategory.IMAGES) {
                MediaCategory.STICKERS
            } else {
                rawCategory
            }
            val targetDir = File(groupDir, category.folderName).apply { mkdirs() }
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
            if (bytes.isEmpty()) return null

            val targetFile = resolveOrWriteUniqueFile(targetDir, fileName, bytes)

            if (!targetFile.exists() || targetFile.length() == 0L) {
                targetFile.delete()
                return null
            }

            val thumbnail = if (category == MediaCategory.IMAGES && !skipThumbnailEncoding) {
                encodeCompressedJpegDataUriCached(context, targetFile)
            } else {
                null
            }

            MediaAttachment(
                category = category,
                relativePath = "${category.folderName}/${targetFile.name}",
                mimeType = resolvedMime,
                fileName = targetFile.name,
                thumbnailDataUri = thumbnail
            )
        }.getOrNull()
    }

    private fun saveBitmap(
        bitmap: Bitmap,
        messageId: String,
        groupDir: File,
        skipThumbnailEncoding: Boolean = false
    ): MediaAttachment? {
        return runCatching {
            val category = MediaCategory.IMAGES
            val fileName = "wa_pic_${messageId.take(12)}.jpg"
            val targetDir = File(groupDir, category.folderName).apply { mkdirs() }
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
            val bytes = out.toByteArray()
            if (bytes.isEmpty()) return null

            val targetFile = resolveOrWriteUniqueFile(targetDir, fileName, bytes)
            if (!targetFile.exists() || targetFile.length() == 0L) return null
            MediaAttachment(
                category = category,
                relativePath = "${category.folderName}/${targetFile.name}",
                mimeType = "image/jpeg",
                fileName = targetFile.name,
                thumbnailDataUri = if (skipThumbnailEncoding) {
                    null
                } else {
                    encodeCompressedJpegDataUriCached(context, targetFile)
                }
            )
        }.getOrNull()
    }

    private fun copyCandidateToGroup(
        candidate: LocalMediaCandidate,
        category: MediaCategory,
        groupDir: File
    ): MediaAttachment? {
        if (candidate.file.exists() && candidate.file.isFile && candidate.file.length() > 0L) {
            copyLocalFileToGroup(candidate.file, category, groupDir)?.let { return it }
        }
        val contentUri = candidate.contentUri ?: return null
        return runCatching {
            val safeName = HtmlGenerator.sanitizeFolderName(candidate.file.name)
            val targetDir = File(groupDir, category.folderName).apply { mkdirs() }
            val bytes = context.contentResolver.openInputStream(contentUri)?.use { it.readBytes() } ?: return null
            if (bytes.isEmpty()) return null
            val sha256 = computeBytesSha256(bytes)
            val existingMatch = findExistingFileByNameOrHash(
                targetDir = targetDir,
                desiredFileName = safeName,
                expectedLength = bytes.size.toLong(),
                expectedSha256 = sha256
            )
            val targetFile = if (existingMatch != null) {
                if (isTemporaryPreviewFileName(existingMatch.name) && !isTemporaryPreviewFileName(safeName)) {
                    val renamed = File(targetDir, safeName)
                    if (!renamed.exists() && existingMatch.renameTo(renamed)) renamed else existingMatch
                } else {
                    existingMatch
                }
            } else {
                resolveUniqueTargetFile(targetDir, safeName, bytes.size.toLong(), sha256).also { dest ->
                    if (!dest.exists()) {
                        FileOutputStream(dest).use { output ->
                            output.write(bytes)
                        }
                    }
                }
            }
            if (!targetFile.exists() || targetFile.length() == 0L) return null
            val matchedExt = extractDocumentExtension(targetFile.name)
            val mimeType = resolveMimeTypeForExtension(matchedExt)
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(targetFile.extension.lowercase())
                ?: context.contentResolver.getType(contentUri)
                ?: when (category) {
                    MediaCategory.IMAGES -> "image/jpeg"
                    MediaCategory.VIDEOS -> "video/mp4"
                    MediaCategory.VOICEMAILS -> "audio/ogg"
                    MediaCategory.AUDIO -> "audio/mpeg"
                    MediaCategory.STICKERS -> "image/webp"
                    MediaCategory.DOCUMENTS -> "application/octet-stream"
                }
            val thumbnail = if (MediaCategory.isRenderableImageAttachment(category, mimeType, targetFile.name)) {
                encodeCompressedJpegDataUriCached(context, targetFile)
            } else {
                null
            }
            val effectiveCategory = if (category == MediaCategory.DOCUMENTS && MediaCategory.isImageFileName(targetFile.name)) {
                MediaCategory.IMAGES
            } else {
                category
            }
            MediaAttachment(
                category = effectiveCategory,
                relativePath = "${category.folderName}/${targetFile.name}",
                mimeType = mimeType,
                fileName = targetFile.name,
                thumbnailDataUri = thumbnail
            )
        }.getOrNull()
    }

    private fun copyLocalFileToGroup(
        source: File,
        category: MediaCategory,
        groupDir: File
    ): MediaAttachment? {
        return runCatching {
            val safeName = HtmlGenerator.sanitizeFolderName(source.name)
            val targetDir = File(groupDir, category.folderName).apply { mkdirs() }
            val sourceLen = source.length()
            val sourceSha256 = computeFileSha256(source)
            val existingMatch = findExistingFileByNameOrHash(
                targetDir = targetDir,
                desiredFileName = safeName,
                expectedLength = sourceLen,
                expectedSha256 = sourceSha256
            )
            val targetFile = if (existingMatch != null) {
                // If existing match had a temporary wa_pic_* / wa_* name and we now have the real WhatsApp filename, rename it in-place
                if (isTemporaryPreviewFileName(existingMatch.name) && !isTemporaryPreviewFileName(safeName)) {
                    val renamed = File(targetDir, safeName)
                    if (!renamed.exists() && existingMatch.renameTo(renamed)) renamed else existingMatch
                } else {
                    existingMatch
                }
            } else {
                resolveUniqueTargetFile(targetDir, safeName, sourceLen, sourceSha256).also { dest ->
                    if (!dest.exists()) {
                        source.inputStream().use { input ->
                            FileOutputStream(dest).use { output ->
                                input.copyTo(output)
                            }
                        }
                    }
                }
            }
            val matchedExt = extractDocumentExtension(targetFile.name)
            val mimeType = resolveMimeTypeForExtension(matchedExt)
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(targetFile.extension.lowercase())
                ?: when (category) {
                    MediaCategory.IMAGES -> "image/jpeg"
                    MediaCategory.VIDEOS -> "video/mp4"
                    MediaCategory.VOICEMAILS -> "audio/ogg"
                    MediaCategory.AUDIO -> "audio/mpeg"
                    MediaCategory.STICKERS -> "image/webp"
                    MediaCategory.DOCUMENTS -> "application/octet-stream"
                }

            val thumbnail = if (MediaCategory.isRenderableImageAttachment(category, mimeType, targetFile.name)) {
                encodeCompressedJpegDataUriCached(context, targetFile)
            } else {
                null
            }
            val effectiveCategory = if (category == MediaCategory.DOCUMENTS && MediaCategory.isImageFileName(targetFile.name)) {
                MediaCategory.IMAGES
            } else {
                category
            }

            MediaAttachment(
                category = effectiveCategory,
                relativePath = "${category.folderName}/${targetFile.name}",
                mimeType = mimeType,
                fileName = targetFile.name,
                thumbnailDataUri = thumbnail
            )
        }.getOrNull()
    }

    private fun resolveUniqueTargetFile(
        dir: File,
        fileName: String,
        expectedLength: Long,
        expectedSha256: String? = null
    ): File {
        val candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        if (candidate.length() == expectedLength &&
            (expectedSha256 == null || computeFileSha256(candidate) == expectedSha256)
        ) {
            return candidate
        }
        val dotIdx = fileName.lastIndexOf('.')
        val base = if (dotIdx > 0) fileName.substring(0, dotIdx) else fileName
        val ext = if (dotIdx > 0) fileName.substring(dotIdx) else ""
        var counter = 1
        while (true) {
            val next = File(dir, "${base}_$counter$ext")
            if (!next.exists()) return next
            if (next.length() == expectedLength &&
                (expectedSha256 == null || computeFileSha256(next) == expectedSha256)
            ) {
                return next
            }
            counter++
        }
    }

    internal data class LocalMediaCandidate(
        val file: File,
        val category: MediaCategory,
        val isSentFolder: Boolean,
        val isBusiness: Boolean?,
        val lastModifiedMs: Long = file.lastModified(),
        val contentUri: Uri? = null
    )

    private fun getWhatsAppMediaRootCandidates(sourcePackageFilter: String? = null): List<Pair<File, Boolean>> {
        val baseRoots = linkedSetOf<File>()
        Environment.getExternalStorageDirectory()?.let { baseRoots.add(it) }
        baseRoots.add(File("/storage/emulated/0"))
        baseRoots.add(File("/sdcard"))

        val mediaRoots = LinkedHashMap<String, Pair<File, Boolean>>()
        for (extRoot in baseRoots) {
            if (sourcePackageFilter != WHATSAPP_BUSINESS_PKG) {
                listOf(
                    File(extRoot, "Android/media/$WHATSAPP_PKG/WhatsApp/Media"),
                    File(extRoot, "WhatsApp/Media"),
                    File(extRoot, "Android/media/$WHATSAPP_PKG/Media")
                ).forEach { dir ->
                    val key = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
                    mediaRoots.putIfAbsent(key, dir to false)
                }
            }
            if (sourcePackageFilter != WHATSAPP_PKG) {
                listOf(
                    File(extRoot, "Android/media/$WHATSAPP_BUSINESS_PKG/WhatsApp Business/Media"),
                    File(extRoot, "Android/media/$WHATSAPP_BUSINESS_PKG/WhatsApp/Media"),
                    File(extRoot, "WhatsApp Business/Media"),
                    File(extRoot, "Android/media/$WHATSAPP_BUSINESS_PKG/Media")
                ).forEach { dir ->
                    val key = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
                    mediaRoots.putIfAbsent(key, dir to true)
                }
            }
        }
        return mediaRoots.values.toList()
    }

    private fun collectRecentWhatsAppFiles(
        sourcePackageFilter: String?,
        minTime: Long,
        maxTime: Long,
        claimedSourceFiles: Set<String>,
        documentMinTime: Long = minTime,
        allowedCategories: Set<MediaCategory>? = null,
        sentAndVoiceOnly: Boolean = false
    ): List<LocalMediaCandidate> {
        val mediaRoots = getWhatsAppMediaRootCandidates(sourcePackageFilter)

        val collected = mutableListOf<LocalMediaCandidate>()
        val seenFilePaths = hashSetOf<String>()
        for ((mediaRoot, isBusiness) in mediaRoots) {
            if (!mediaRoot.exists() || !mediaRoot.isDirectory) continue
            for ((subFolderName, category) in CATEGORY_FOLDER_MAPPINGS) {
                if (allowedCategories != null && category !in allowedCategories) continue
                val categoryDir = File(mediaRoot, subFolderName)
                if (!categoryDir.exists() || !categoryDir.isDirectory) continue
                val effectiveMinTime = if (category == MediaCategory.DOCUMENTS) documentMinTime else minTime
                scanCategoryFolderTargeted(
                    categoryDir = categoryDir,
                    category = category,
                    isBusiness = isBusiness,
                    sentAndVoiceOnly = sentAndVoiceOnly,
                    minTime = effectiveMinTime,
                    maxTime = maxTime,
                    claimedSourceFiles = claimedSourceFiles,
                    seenFilePaths = seenFilePaths,
                    out = collected
                )
            }
        }
        queryMediaStoreWhatsAppCandidates(
            sourcePackageFilter = sourcePackageFilter,
            minTime = minTime,
            maxTime = maxTime,
            documentMinTime = documentMinTime,
            allowedCategories = allowedCategories,
            claimedSourceFiles = claimedSourceFiles,
            seenFilePaths = seenFilePaths,
            out = collected
        )
        return collected
    }

    private fun queryMediaStoreWhatsAppCandidates(
        sourcePackageFilter: String?,
        minTime: Long,
        maxTime: Long,
        documentMinTime: Long,
        allowedCategories: Set<MediaCategory>?,
        claimedSourceFiles: Set<String>,
        seenFilePaths: MutableSet<String>,
        out: MutableList<LocalMediaCandidate>
    ) {
        val collections = buildList {
            if (allowedCategories == null ||
                MediaCategory.IMAGES in allowedCategories ||
                MediaCategory.STICKERS in allowedCategories
            ) {
                add(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            }
            if (allowedCategories == null || MediaCategory.VIDEOS in allowedCategories) {
                add(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            }
            if (allowedCategories == null ||
                MediaCategory.AUDIO in allowedCategories ||
                MediaCategory.VOICEMAILS in allowedCategories
            ) {
                add(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
            }
            if (allowedCategories == null || MediaCategory.DOCUMENTS in allowedCategories) {
                MediaStore.Files.getContentUri("external")?.let { add(it) }
            }
        }
        if (collections.isEmpty()) return
        @Suppress("DEPRECATION")
        val dataCol = MediaStore.MediaColumns.DATA
        val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.MediaColumns.RELATIVE_PATH
        } else {
            null
        }
        val projection = buildList {
            add(MediaStore.MediaColumns._ID)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            add(MediaStore.MediaColumns.MIME_TYPE)
            add(MediaStore.MediaColumns.DATE_MODIFIED)
            add(MediaStore.MediaColumns.DATE_ADDED)
            add(MediaStore.MediaColumns.SIZE)
            add(dataCol)
            if (relPathCol != null) add(relPathCol)
        }.toTypedArray()

        val selection = if (relPathCol != null) {
            "($relPathCol LIKE ? OR $dataCol LIKE ?)"
        } else {
            "$dataCol LIKE ?"
        }
        val selectionArgs = if (relPathCol != null) {
            arrayOf("%WhatsApp%", "%WhatsApp%")
        } else {
            arrayOf("%WhatsApp%")
        }

        for (collectionUri in collections) {
            runCatching {
                context.contentResolver.query(
                    collectionUri,
                    projection,
                    selection,
                    selectionArgs,
                    "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
                )?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                    val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    val mimeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                    val modIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                    val addIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
                    val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    val dataIdx = cursor.getColumnIndex(dataCol)
                    val relIdx = if (relPathCol != null) cursor.getColumnIndex(relPathCol) else -1

                    var rowsScanned = 0
                    while (rowsScanned < 80 && cursor.moveToNext()) {
                        rowsScanned++
                        val id = if (idIdx >= 0) cursor.getLong(idIdx) else -1L
                        val displayName = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                        val rawDataPath = if (dataIdx >= 0) cursor.getString(dataIdx) else null
                        val relPath = if (relIdx >= 0) cursor.getString(relIdx) else null
                        val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
                        val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L
                        if (size <= 0L && (rawDataPath.isNullOrBlank() || !File(rawDataPath).exists())) continue

                        val resolvedFile = when {
                            !rawDataPath.isNullOrBlank() -> File(rawDataPath)
                            !relPath.isNullOrBlank() && !displayName.isNullOrBlank() ->
                                File(File("/storage/emulated/0", relPath), displayName)
                            else -> continue
                        }
                        val name = resolvedFile.name
                        if (name.startsWith(".") ||
                            name.equals(".nomedia", ignoreCase = true) ||
                            name.endsWith(".tmp", ignoreCase = true)
                        ) {
                            continue
                        }
                        val fullPathStr = "${relPath.orEmpty()}/${resolvedFile.absolutePath}"
                        if (fullPathStr.contains(".Statuses", ignoreCase = true) ||
                            fullPathStr.contains(".Thumbs", ignoreCase = true) ||
                            fullPathStr.contains(".trash", ignoreCase = true) ||
                            fullPathStr.contains("WADriveSync", ignoreCase = true)
                        ) {
                            continue
                        }
                        val isBus = fullPathStr.contains(WHATSAPP_BUSINESS_PKG, ignoreCase = true) ||
                            fullPathStr.contains("WhatsApp Business", ignoreCase = true)
                        if (sourcePackageFilter == WHATSAPP_PKG && isBus) continue
                        if (sourcePackageFilter == WHATSAPP_BUSINESS_PKG && !isBus) continue

                        val normalizedPath = fullPathStr.replace('\\', '/')
                        val isSent = normalizedPath.contains("/Sent/", ignoreCase = true) ||
                            normalizedPath.startsWith("Sent/", ignoreCase = true) ||
                            normalizedPath.endsWith("/Sent", ignoreCase = true)
                        val category = inferWhatsAppCategoryFromPathAndMime(fullPathStr, mime, name)
                        val effectiveMin = if (category == MediaCategory.DOCUMENTS) documentMinTime else minTime

                        val modSec = if (modIdx >= 0) cursor.getLong(modIdx) else 0L
                        val addSec = if (addIdx >= 0) cursor.getLong(addIdx) else 0L
                        val mediaStoreMs = maxOf(modSec, addSec) * 1000L
                        val fileModMs = resolvedFile.lastModified().takeIf { it > 0L } ?: mediaStoreMs
                        if (fileModMs !in effectiveMin..maxTime) continue

                        val canonical = runCatching { resolvedFile.canonicalPath }.getOrDefault(resolvedFile.absolutePath)
                        if (!seenFilePaths.add(canonical)) continue
                        if (isClaimed(resolvedFile, claimedSourceFiles)) continue

                        val itemUri = if (id >= 0L) ContentUris.withAppendedId(collectionUri, id) else null
                        out.add(
                            LocalMediaCandidate(
                                file = resolvedFile,
                                category = category,
                                isSentFolder = isSent,
                                isBusiness = isBus,
                                lastModifiedMs = fileModMs,
                                contentUri = itemUri
                            )
                        )
                    }
                }
            }
        }
    }

    private fun inferWhatsAppCategoryFromPathAndMime(
        path: String,
        mimeType: String?,
        fileName: String
    ): MediaCategory {
        for ((folderName, cat) in CATEGORY_FOLDER_MAPPINGS) {
            if (path.contains(folderName, ignoreCase = true)) {
                return cat
            }
        }
        return MediaCategory.fromMimeType(mimeType, fileName)
    }

    private fun scanCategoryFolderTargeted(
        categoryDir: File,
        category: MediaCategory,
        isBusiness: Boolean,
        sentAndVoiceOnly: Boolean,
        minTime: Long,
        maxTime: Long,
        claimedSourceFiles: Set<String>,
        seenFilePaths: MutableSet<String>,
        out: MutableList<LocalMediaCandidate>
    ) {
        Companion.collectTargetedCategoryFiles(
            categoryDir = categoryDir,
            category = category,
            isBusiness = isBusiness,
            sentAndVoiceOnly = sentAndVoiceOnly,
            minTime = minTime,
            maxTime = maxTime,
            claimedSourceFiles = claimedSourceFiles,
            seenFilePaths = seenFilePaths,
            out = out
        )
    }

    fun inferHintCategory(messageText: String): MediaCategory? =
        Companion.inferHintCategory(messageText)

    private fun canonicalClaimKey(file: File): String =
        Companion.canonicalClaimKey(file)

    private fun isClaimed(file: File, claimedSourceFiles: Set<String>): Boolean =
        Companion.isClaimedFile(file, claimedSourceFiles)

    private fun markClaimed(file: File, claimedSourceFiles: MutableSet<String>) {
        claimedSourceFiles.add(canonicalClaimKey(file))
    }

    fun getWhatsAppDocumentWatchDirectories(
        includeMediaDirs: Boolean = false,
        includeSentSubdir: Boolean = false
    ): List<File> {
        val watchSubFolders = buildList {
            add("WhatsApp Documents")
            if (includeMediaDirs) {
                add("WhatsApp Audio")
                add("WhatsApp Video")
                add("WhatsApp Images")
            }
        }
        val subDirs = if (includeSentSubdir) listOf("Sent", "Private") else listOf("Private")
        val result = LinkedHashMap<String, File>()
        for ((mediaRoot, _) in getWhatsAppMediaRootCandidates(sourcePackageFilter = null)) {
            if (!mediaRoot.exists() || !mediaRoot.isDirectory) continue
            for (folderName in watchSubFolders) {
                val baseDir = File(mediaRoot, folderName)
                if (baseDir.exists() && baseDir.isDirectory) {
                    result.putIfAbsent(canonicalClaimKey(baseDir), baseDir)
                }
                for (sub in subDirs) {
                    val subDir = File(baseDir, sub)
                    if (subDir.exists() && subDir.isDirectory) {
                        result.putIfAbsent(canonicalClaimKey(subDir), subDir)
                    }
                }
            }
        }
        return result.values.toList()
    }

    private fun defaultExtensionForMime(mimeType: String?): String {
        val m = mimeType?.lowercase().orEmpty()
        return when {
            m.contains("png") -> "png"
            m.contains("webp") -> "webp"
            m.contains("gif") -> "gif"
            m.startsWith("image/") -> "jpg"
            m.startsWith("video/") -> "mp4"
            m.contains("opus") || m.contains("ogg") -> "opus"
            m.startsWith("audio/") -> "m4a"
            m.contains("pdf") -> "pdf"
            else -> "bin"
        }
    }
}

package com.veltz_org.wadrivesync.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Immutable
import androidx.core.content.FileProvider
import com.veltz_org.wadrivesync.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

@Immutable
data class UpdateInfo(
    val hasUpdate: Boolean,
    val latestVersionName: String,
    val latestBuildNumber: Int,
    val currentBuildNumber: Int,
    val downloadUrl: String?,
    val releaseNotes: String?,
    val fallbackDownloadUrl: String? = null,
    val sha256DownloadUrl: String? = null,
    val fallbackSha256DownloadUrl: String? = null
)

@Immutable
sealed interface UpdateStatus {
    data object Idle : UpdateStatus
    data object Checking : UpdateStatus
    data class Available(val updateInfo: UpdateInfo) : UpdateStatus
    data class UpToDate(val currentVersionName: String) : UpdateStatus
    data class Downloading(val progressPercent: Int, val updateInfo: UpdateInfo? = null) : UpdateStatus
    data class ReadyToInstall(val apkFile: File, val updateInfo: UpdateInfo? = null) : UpdateStatus
    data class Error(val message: String) : UpdateStatus
}

object AppUpdater {

    const val GITHUB_RELEASES_API = "https://api.github.com/repos/veltz-org/WAWebDriveSync/releases?per_page=10"
    private const val GITHUB_LATEST_WEB_URL = "https://github.com/veltz-org/WAWebDriveSync/releases/latest"
    private const val GITHUB_EXPANDED_ASSETS_PREFIX = "https://github.com/veltz-org/WAWebDriveSync/releases/expanded_assets/"
    private const val GITHUB_API_VERSION = "2022-11-28"
    private const val MAX_REDIRECTS = 10

    private val USER_AGENT: String
        get() = "WADriveSync/${BuildConfig.VERSION_NAME} (Android)"

    fun getCurrentBuildNumber(context: Context): Int = BuildConfig.VERSION_CODE

    fun getCurrentVersionName(context: Context): String = BuildConfig.VERSION_NAME

    fun normalizeGithubToken(raw: String?): String? {
        var trimmed = raw?.trim()?.trim('"', '\'', '`')?.trim()
            ?.takeIf { it.isNotBlank() } ?: return null
        // Strip accidental "Bearer " or "token " prefixes pasted by users
        val lower = trimmed.lowercase()
        trimmed = when {
            lower == "bearer" || lower == "token" -> ""
            lower.startsWith("bearer ") -> trimmed.substring(7).trim()
            lower.startsWith("token ") -> trimmed.substring(6).trim()
            else -> trimmed
        }
        trimmed = trimmed.filterNot { it.isWhitespace() }
            .trim('"', '\'', '`')
        if (trimmed.isBlank()) return null
        return when {
            trimmed.startsWith("Github_pat_") -> "github_pat_" + trimmed.removePrefix("Github_pat_")
            trimmed.startsWith("Ghp_") -> "ghp_" + trimmed.removePrefix("Ghp_")
            else -> trimmed
        }
    }

    internal fun isGithubApiHost(host: String?): Boolean =
        host?.equals("api.github.com", ignoreCase = true) == true

    internal fun isRedirectStatus(status: Int): Boolean =
        status == HttpURLConnection.HTTP_MOVED_PERM ||
            status == HttpURLConnection.HTTP_MOVED_TEMP ||
            status == HttpURLConnection.HTTP_SEE_OTHER ||
            status == 307 ||
            status == 308

    internal fun resolveRedirectUrl(currentUrl: String, locationHeader: String): String {
        val cleanLocation = locationHeader.trim()
        return URL(URL(currentUrl), cleanLocation).toString()
    }

    internal fun buildApiRequestHeaders(cleanToken: String?): Map<String, String> = buildMap {
        put("User-Agent", USER_AGENT)
        put("Accept", "application/vnd.github+json")
        put("X-GitHub-Api-Version", GITHUB_API_VERSION)
        if (!cleanToken.isNullOrBlank()) {
            put("Authorization", "Bearer $cleanToken")
        }
    }

    /**
     * Host-scoped download headers:
     * - Only `api.github.com` receives `Authorization`, `Accept: application/octet-stream`, and `X-GitHub-Api-Version`.
     * - Redirected CDN hosts (`release-assets.githubusercontent.com`, `objects.githubusercontent.com`, S3/Azure)
     *   NEVER receive `Authorization` or GitHub API headers (which cause HTTP 403 Forbidden on pre-signed URLs).
     */
    internal fun buildDownloadRequestHeaders(targetUrl: String, cleanToken: String?): Map<String, String> {
        val host = runCatching { URL(targetUrl).host }.getOrNull()
        val isApiHost = isGithubApiHost(host)
        return buildMap {
            put("User-Agent", USER_AGENT)
            if (isApiHost) {
                put("Accept", "application/octet-stream")
                put("X-GitHub-Api-Version", GITHUB_API_VERSION)
                if (!cleanToken.isNullOrBlank()) {
                    put("Authorization", "Bearer $cleanToken")
                }
            } else {
                put("Accept", "*/*")
            }
        }
    }

    private data class ApiFetchResult(
        val statusCode: Int,
        val body: String,
        val rateLimitRemaining: String?,
        val errorMessage: String?
    )

    private fun fetchGithubApiJson(apiUrl: String, cleanToken: String?): ApiFetchResult {
        var currentUrl = apiUrl
        var redirects = 0
        while (true) {
            val host = runCatching { URL(currentUrl).host }.getOrNull()
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = 12_000
                readTimeout = 12_000
                val headers = if (isGithubApiHost(host)) {
                    buildApiRequestHeaders(cleanToken)
                } else {
                    mapOf("User-Agent" to USER_AGENT, "Accept" to "application/json, */*")
                }
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            try {
                val code = conn.responseCode
                if (isRedirectStatus(code) && redirects < MAX_REDIRECTS) {
                    val location = conn.getHeaderField("Location")
                    if (!location.isNullOrBlank()) {
                        currentUrl = resolveRedirectUrl(currentUrl, location)
                        redirects++
                        continue
                    }
                }
                val rateRemaining = conn.getHeaderField("X-RateLimit-Remaining")
                if (code in 200..299) {
                    val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    return ApiFetchResult(code, body, rateRemaining, null)
                }
                val errBody = runCatching {
                    conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                }.getOrNull().orEmpty()
                val parsedErr = runCatching {
                    JSONObject(errBody).optString("message").trim().takeIf { it.isNotBlank() }
                }.getOrNull()
                return ApiFetchResult(code, "", rateRemaining, parsedErr)
            } finally {
                conn.disconnect()
            }
        }
    }

    /**
     * Public non-API fallback (`github.com/.../releases/latest` redirect + `expanded_assets/<tag>`).
     * Bypasses GitHub's 60 req/hr unauthenticated API 403 rate limit on public repositories.
     */
    private fun checkViaPublicLatestReleaseWeb(currentBuild: Int, currentVersionName: String): UpdateInfo? {
        return runCatching {
            val latestConn = (URL(GITHUB_LATEST_WEB_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*")
            }
            val location = try {
                val code = latestConn.responseCode
                if (!isRedirectStatus(code)) return@runCatching null
                latestConn.getHeaderField("Location")?.trim()
            } finally {
                latestConn.disconnect()
            } ?: return@runCatching null

            val resolvedLocation = resolveRedirectUrl(GITHUB_LATEST_WEB_URL, location)
            if (!resolvedLocation.contains("/releases/tag/")) return@runCatching null
            val tagName = resolvedLocation.substringAfter("/releases/tag/").substringBefore('?').substringBefore('#').trim()
            if (tagName.isBlank()) return@runCatching null

            val assetsConn = (URL("$GITHUB_EXPANDED_ASSETS_PREFIX$tagName").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "text/html,*/*")
            }
            val assetsHtml = try {
                if (assetsConn.responseCode !in 200..299) "" else {
                    assetsConn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                }
            } finally {
                assetsConn.disconnect()
            }

            val apkHref = Regex("""href="([^"]*?/releases/download/[^"]+?\.apk)"""", RegexOption.IGNORE_CASE)
                .find(assetsHtml)?.groupValues?.getOrNull(1)
            val apkUrl = if (!apkHref.isNullOrBlank()) {
                resolveRedirectUrl("https://github.com", apkHref)
            } else {
                val buildGuess = parseBuildNumber(tagName, tagName, "")
                val verClean = extractCleanVersionName(tagName, tagName, buildGuess)
                if (buildGuess > 0) {
                    "https://github.com/veltz-org/WAWebDriveSync/releases/download/$tagName/WAWebDriveSync-v$verClean-build$buildGuess.apk"
                } else {
                    return@runCatching null
                }
            }
            val apkName = apkUrl.substringAfterLast('/')
            val buildNum = parseBuildNumber(tagName, tagName, apkName)
            if (buildNum <= 0) return@runCatching null
            val shaHref = Regex("""href="([^"]*?/releases/download/[^"]+?\.sha256)"""", RegexOption.IGNORE_CASE)
                .find(assetsHtml)?.groupValues?.getOrNull(1)
            val shaUrl = shaHref?.takeIf { it.isNotBlank() }?.let { resolveRedirectUrl("https://github.com", it) }
            val cleanVer = extractCleanVersionName(tagName, tagName, buildNum)
            UpdateInfo(
                hasUpdate = buildNum > currentBuild,
                latestVersionName = cleanVer,
                latestBuildNumber = buildNum,
                currentBuildNumber = currentBuild,
                downloadUrl = apkUrl,
                releaseNotes = null,
                fallbackDownloadUrl = apkUrl,
                sha256DownloadUrl = shaUrl,
                fallbackSha256DownloadUrl = shaUrl
            )
        }.getOrNull()
    }

    suspend fun checkForUpdates(
        context: Context,
        githubToken: String? = null
    ): UpdateInfo = withContext(Dispatchers.IO) {
        val currentBuild = BuildConfig.VERSION_CODE
        val cleanToken = normalizeGithubToken(githubToken)

        var res = fetchGithubApiJson(GITHUB_RELEASES_API, cleanToken)
        var usedAuth = cleanToken != null

        // If an old/expired/mis-scoped token fails with 401/403/404, retry unauthenticated (works because WAWebDriveSync is public)
        if (usedAuth && (res.statusCode == 401 || res.statusCode == 403 || res.statusCode == 404)) {
            val unauthRes = fetchGithubApiJson(GITHUB_RELEASES_API, null)
            if (unauthRes.statusCode in 200..299) {
                res = unauthRes
                usedAuth = false
            }
        }

        if (res.statusCode in 200..299) {
            return@withContext parseReleasesResponse(
                jsonBody = res.body,
                currentBuild = currentBuild,
                currentVersionName = BuildConfig.VERSION_NAME,
                useAuthenticatedAssetUrl = usedAuth
            )
        }

        // If rate-limited (HTTP 403/429), try public non-API GitHub web fallback before failing
        if (res.statusCode == 403 || res.statusCode == 429) {
            checkViaPublicLatestReleaseWeb(currentBuild, BuildConfig.VERSION_NAME)?.let {
                return@withContext it
            }
        }

        val isRateLimit = res.rateLimitRemaining == "0" ||
            res.errorMessage?.contains("rate limit", ignoreCase = true) == true
        val hint = when {
            res.statusCode == 404 -> if (cleanToken == null) {
                "HTTP 404: No published Releases found yet on veltz-org/WAWebDriveSync."
            } else {
                "HTTP 404: No Releases found or token lacks 'Contents: Read-only' access to veltz-org/WAWebDriveSync."
            }
            isRateLimit ->
                "HTTP ${res.statusCode}: GitHub API rate limit reached. Try again shortly or add a read-only GitHub Token in Settings."
            res.statusCode == 401 ->
                "HTTP 401: Invalid or expired GitHub Token. Update or clear the token in Settings."
            res.statusCode == 403 -> {
                val detail = res.errorMessage?.let { " ($it)" }.orEmpty()
                if (cleanToken != null) {
                    "HTTP 403: GitHub Token lacks 'Contents: Read-only' permission for veltz-org/WAWebDriveSync$detail."
                } else {
                    "HTTP 403: GitHub access forbidden$detail."
                }
            }
            else -> "GitHub API returned HTTP ${res.statusCode}"
        }
        throw IllegalStateException(hint)
    }

    internal fun parseReleasesResponse(
        jsonBody: String,
        currentBuild: Int,
        currentVersionName: String,
        useAuthenticatedAssetUrl: Boolean = false
    ): UpdateInfo {
        val trimmed = jsonBody.trim()
        val releasesArray = if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
        } else {
            JSONArray().put(JSONObject(trimmed))
        }

        var bestBuild = -1
        var bestVersionName = currentVersionName
        var bestDownloadUrl: String? = null
        var bestFallbackUrl: String? = null
        var bestSha256Url: String? = null
        var bestFallbackSha256Url: String? = null
        var bestNotes: String? = null

        for (i in 0 until releasesArray.length()) {
            val rel = releasesArray.optJSONObject(i) ?: continue
            if (rel.optBoolean("draft", false)) continue

            val assets = rel.optJSONArray("assets") ?: continue
            var apkUrl: String? = null
            var fallbackBrowserUrl: String? = null
            var sha256Url: String? = null
            var fallbackSha256Url: String? = null
            var apkName = ""
            for (j in 0 until assets.length()) {
                val asset = assets.optJSONObject(j) ?: continue
                val name = asset.optString("name", "")
                val apiUrl = asset.optString("url", "")
                val browserUrl = asset.optString("browser_download_url", "")
                val chosenUrl = if (useAuthenticatedAssetUrl && apiUrl.isNotBlank()) apiUrl else browserUrl
                if (apkUrl == null && name.endsWith(".apk", ignoreCase = true) && chosenUrl.isNotBlank()) {
                    apkUrl = chosenUrl
                    fallbackBrowserUrl = browserUrl.takeIf { it.isNotBlank() && it != chosenUrl }
                    apkName = name
                } else if (sha256Url == null && name.endsWith(".sha256", ignoreCase = true) && chosenUrl.isNotBlank()) {
                    sha256Url = chosenUrl
                    fallbackSha256Url = browserUrl.takeIf { it.isNotBlank() && it != chosenUrl }
                }
            }
            if (apkUrl.isNullOrBlank()) continue

            val tagName = rel.optString("tag_name", "")
            val relName = rel.optString("name", "")
            val buildNum = parseBuildNumber(tagName, relName, apkName)
            if (buildNum > bestBuild) {
                bestBuild = buildNum
                bestDownloadUrl = apkUrl
                bestFallbackUrl = fallbackBrowserUrl
                bestSha256Url = sha256Url
                bestFallbackSha256Url = fallbackSha256Url
                bestNotes = rel.optString("body", "")
                bestVersionName = extractCleanVersionName(tagName, relName, buildNum)
            }
        }

        if (bestBuild <= 0 || bestDownloadUrl.isNullOrBlank()) {
            return UpdateInfo(
                hasUpdate = false,
                latestVersionName = currentVersionName,
                latestBuildNumber = currentBuild,
                currentBuildNumber = currentBuild,
                downloadUrl = null,
                releaseNotes = null,
                fallbackDownloadUrl = null
            )
        }

        val hasUpdate = bestBuild > currentBuild
        return UpdateInfo(
            hasUpdate = hasUpdate,
            latestVersionName = bestVersionName,
            latestBuildNumber = bestBuild,
            currentBuildNumber = currentBuild,
            downloadUrl = bestDownloadUrl,
            releaseNotes = bestNotes,
            fallbackDownloadUrl = bestFallbackUrl,
            sha256DownloadUrl = bestSha256Url,
            fallbackSha256DownloadUrl = bestFallbackSha256Url
        )
    }

    internal fun parseBuildNumber(tagName: String, releaseName: String, apkAssetName: String): Int {
        val buildRegex = Regex("""build[-_]?(\d+)""", RegexOption.IGNORE_CASE)
        buildRegex.find(apkAssetName)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        buildRegex.find(releaseName)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }

        val semverRegex = Regex("""v?\d+\.\d+\.(\d+)""", RegexOption.IGNORE_CASE)
        semverRegex.find(tagName)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        semverRegex.find(releaseName)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        semverRegex.find(apkAssetName)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }

        val trailingInt = tagName.substringAfterLast('.').filter { it.isDigit() }.toIntOrNull()
        return trailingInt ?: 0
    }

    private fun extractCleanVersionName(tagName: String, releaseName: String, buildNum: Int): String {
        val semverRegex = Regex("""v?(\d+\.\d+\.\d+)""", RegexOption.IGNORE_CASE)
        semverRegex.find(tagName)?.groupValues?.getOrNull(1)?.let { return it }
        semverRegex.find(releaseName)?.groupValues?.getOrNull(1)?.let { return it }
        val cleaned = tagName.removePrefix("v").removePrefix("V").trim()
        return cleaned.ifBlank { "1.0.$buildNum" }
    }

    private fun executeApkDownloadAttempt(
        startUrl: String,
        cleanToken: String?,
        apkFile: File,
        onProgress: (Int) -> Unit
    ): Pair<Int, String?> {
        var currentUrl = startUrl
        var redirects = 0
        var finalConn: HttpURLConnection? = null

        try {
            while (true) {
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    // Always handle redirects manually so Authorization & GitHub API headers never leak to CDN/S3/Azure
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    buildDownloadRequestHeaders(currentUrl, cleanToken).forEach { (k, v) ->
                        setRequestProperty(k, v)
                    }
                }
                finalConn = conn
                val status = conn.responseCode
                if (isRedirectStatus(status) && redirects < MAX_REDIRECTS) {
                    val location = conn.getHeaderField("Location")
                    conn.disconnect()
                    finalConn = null
                    if (location.isNullOrBlank()) {
                        return status to "Redirect missing Location header"
                    }
                    currentUrl = resolveRedirectUrl(currentUrl, location)
                    redirects++
                    continue
                }
                if (status !in 200..299) {
                    val errText = runCatching {
                        conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                            ?.take(200)?.trim()
                    }.getOrNull()
                    return status to errText
                }

                val totalBytes = conn.contentLengthLong
                var downloadedBytes = 0L
                if (apkFile.exists()) apkFile.delete()

                conn.inputStream.use { input ->
                    FileOutputStream(apkFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var bytesRead: Int
                        while (input.read(buffer).also { bytesRead = it } != -1) {
                            output.write(buffer, 0, bytesRead)
                            downloadedBytes += bytesRead
                            if (totalBytes > 0L) {
                                val percent = ((downloadedBytes * 100L) / totalBytes).toInt()
                                onProgress(percent.coerceIn(0, 100))
                            }
                        }
                        output.flush()
                    }
                }
                return status to null
            }
        } finally {
            finalConn?.disconnect()
        }
    }

    internal fun parseExpectedSha256(raw: String): String? {
        return Regex("""\b([0-9a-fA-F]{64})\b""")
            .find(raw)
            ?.groupValues
            ?.getOrNull(1)
            ?.lowercase(java.util.Locale.US)
    }

    internal fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(16 * 1024)
        FileInputStream(file).use { input ->
            var read: Int
            while (input.read(buffer).also { read = it } != -1) {
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    suspend fun downloadApk(
        context: Context,
        downloadUrl: String,
        githubToken: String? = null,
        fallbackDownloadUrl: String? = null,
        expectedSha256Url: String? = null,
        fallbackSha256Url: String? = null,
        onProgress: (Int) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, "updates")
        if (!updatesDir.exists()) updatesDir.mkdirs()
        val apkFile = File(updatesDir, "WADriveSync-update.apk")
        if (apkFile.exists()) apkFile.delete()

        val cleanToken = normalizeGithubToken(githubToken)

        var (status, errDetail) = executeApkDownloadAttempt(
            startUrl = downloadUrl,
            cleanToken = cleanToken,
            apkFile = apkFile,
            onProgress = onProgress
        )

        // If an authenticated API asset URL returned 401/403 (e.g. expired token on a public repo),
        // retry via the unauthenticated browser_download_url before failing.
        if ((status == 401 || status == 403) && !fallbackDownloadUrl.isNullOrBlank() && fallbackDownloadUrl != downloadUrl) {
            val fallbackRes = executeApkDownloadAttempt(
                startUrl = fallbackDownloadUrl,
                cleanToken = null,
                apkFile = apkFile,
                onProgress = onProgress
            )
            status = fallbackRes.first
            errDetail = fallbackRes.second
        } else if (status == 403) {
            // One clean retry in case a pre-signed CDN redirect link briefly rejected/expired
            val retryRes = executeApkDownloadAttempt(
                startUrl = downloadUrl,
                cleanToken = cleanToken,
                apkFile = apkFile,
                onProgress = onProgress
            )
            status = retryRes.first
            errDetail = retryRes.second
        }

        if (status !in 200..299) {
            val detailSuffix = errDetail?.takeIf { it.isNotBlank() && !it.startsWith("<") }?.let { " ($it)" }.orEmpty()
            throw IllegalStateException("APK download failed with HTTP $status$detailSuffix")
        }
        if (!apkFile.exists() || apkFile.length() == 0L) {
            throw IllegalStateException("Downloaded APK file is empty")
        }

        val shaUrl = expectedSha256Url?.takeIf { it.isNotBlank() }
        if (shaUrl != null) {
            val checksumFile = File(updatesDir, "WADriveSync-update.apk.sha256")
            if (checksumFile.exists()) checksumFile.delete()
            var (shaStatus, _) = executeApkDownloadAttempt(
                startUrl = shaUrl,
                cleanToken = cleanToken,
                apkFile = checksumFile,
                onProgress = {}
            )
            if ((shaStatus == 401 || shaStatus == 403) && !fallbackSha256Url.isNullOrBlank() && fallbackSha256Url != shaUrl) {
                shaStatus = executeApkDownloadAttempt(
                    startUrl = fallbackSha256Url,
                    cleanToken = null,
                    apkFile = checksumFile,
                    onProgress = {}
                ).first
            }
            val expectedDigest = if (shaStatus in 200..299 && checksumFile.exists()) {
                parseExpectedSha256(runCatching { checksumFile.readText(Charsets.UTF_8) }.getOrDefault(""))
            } else {
                null
            }
            checksumFile.delete()
            if (!expectedDigest.isNullOrBlank()) {
                val actualDigest = computeFileSha256(apkFile)
                if (!actualDigest.equals(expectedDigest, ignoreCase = true)) {
                    apkFile.delete()
                    throw SecurityException("APK SHA-256 verification failed")
                }
            }
        }
        apkFile
    }

    fun launchPackageInstaller(context: Context, apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(permIntent)
            return
        }

        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
    }
}

package com.veltz_org.wadrivesync.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.io.FileInputStream
import androidx.core.content.FileProvider
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.veltz_org.wadrivesync.data.model.AppThemeMode
import com.veltz_org.wadrivesync.ui.components.AppDesignTokens
import com.veltz_org.wadrivesync.ui.components.AppStatusPill
import com.veltz_org.wadrivesync.ui.components.AppTopBar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HtmlReaderScreen(
    initialTitle: String,
    initialFile: File,
    indexFile: File,
    storageAccessGranted: Boolean,
    htmlSyncVersion: Int,
    initialIsIncognito: Boolean = false,
    incognitoFolderNames: Set<String> = emptySet(),
    appThemeMode: AppThemeMode = AppThemeMode.SYSTEM,
    pureBlackOled: Boolean = false,
    onActiveFileChanged: (File) -> Unit = {},
    onSyncHtmlNow: () -> Unit,
    onBack: () -> Unit
) {
    var currentFile by remember(initialFile) { mutableStateOf(initialFile) }
    var currentTitle by remember(initialTitle) { mutableStateOf(initialTitle) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    val loadTracker = remember { HtmlLoadTracker() }
    val ioScope = rememberCoroutineScope()

    LaunchedEffect(currentFile.absolutePath) {
        onActiveFileChanged(currentFile)
    }

    var fileExists by remember(currentFile) { mutableStateOf(true) }
    var autoRegenRequestedForPath by remember(currentFile.absolutePath) { mutableStateOf(false) }
    LaunchedEffect(currentFile, htmlSyncVersion) {
        val existsNow = withContext(Dispatchers.IO) {
            currentFile.exists() && currentFile.length() > 0L
        }
        fileExists = existsNow
        if (!existsNow && !autoRegenRequestedForPath) {
            autoRegenRequestedForPath = true
            onSyncHtmlNow()
        }
    }
    val isShowingIndex = remember(currentFile, indexFile) {
        currentFile.absolutePath == indexFile.absolutePath ||
            currentFile.name.equals("index.html", ignoreCase = true)
    }
    val isCurrentIncognito = remember(currentFile, initialFile, initialIsIncognito, isShowingIndex, incognitoFolderNames) {
        if (isShowingIndex) {
            false
        } else {
            val parentFolder = currentFile.parentFile?.name.orEmpty()
            (parentFolder.isNotBlank() && parentFolder in incognitoFolderNames) ||
                (currentFile.absolutePath == initialFile.absolutePath && initialIsIncognito)
        }
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = currentTitle,
                subtitle = when {
                    isShowingIndex -> "All Groups Index"
                    isCurrentIncognito -> "Incognito · Private Archive"
                    else -> "HTML Archive Reader"
                },
                onBack = onBack,
                actions = {
                    if (isCurrentIncognito) {
                        AppStatusPill(
                            text = "Incognito",
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    if (!isShowingIndex) {
                        TextButton(
                            onClick = {
                                currentFile = indexFile
                                currentTitle = "All Groups"
                                loadUtf8HtmlFileAsync(ioScope, webViewRef, indexFile, loadTracker, forceReload = true)
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Home,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("All Groups")
                        }
                    } else {
                        IconButton(
                            onClick = {
                                currentFile = indexFile
                                currentTitle = "All Groups"
                                loadUtf8HtmlFileAsync(ioScope, webViewRef, indexFile, loadTracker, forceReload = true)
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Home,
                                contentDescription = "All Groups"
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            onSyncHtmlNow()
                            loadUtf8HtmlFileAsync(ioScope, webViewRef, currentFile, loadTracker, forceReload = true)
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Reload HTML"
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (!fileExists) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "HTML file not generated yet: ${currentFile.name}",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Button(
                        onClick = {
                            onSyncHtmlNow()
                            loadUtf8HtmlFileAsync(ioScope, webViewRef, currentFile, loadTracker, forceReload = true)
                        },
                        shape = AppDesignTokens.ButtonShape
                    ) {
                        Text("Generate & Reload")
                    }
                }
            } else {
                HtmlWebView(
                    file = currentFile,
                    htmlSyncVersion = htmlSyncVersion,
                    appThemeMode = appThemeMode,
                    pureBlackOled = pureBlackOled,
                    rootDir = indexFile.parentFile,
                    loadTracker = loadTracker,
                    coroutineScope = ioScope,
                    onWebViewCreated = { webViewRef = it },
                    onUrlNavigated = { url ->
                        val parsedPath = android.net.Uri.parse(url.substringBefore('#').substringBefore('?')).path
                        if (!parsedPath.isNullOrBlank()) {
                            val loaded = File(parsedPath)
                            if (loaded.name.equals("index.html", ignoreCase = true)) {
                                currentFile = indexFile
                                currentTitle = "All Groups"
                            } else if (loaded.extension.equals("html", ignoreCase = true) || loaded.extension.equals("htm", ignoreCase = true)) {
                                currentFile = loaded
                                currentTitle = loaded.parentFile?.name ?: loaded.name
                            }
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

private class HtmlLoadTracker {
    @Volatile var filePath: String? = null
    @Volatile var content: String? = null
    @Volatile var lastModifiedMs: Long = -1L
    @Volatile var fileLengthBytes: Long = -1L
    @Volatile var pendingScrollY: Int = 0
    @Volatile var pendingContainerScrollTop: Int = 0
}

@SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
@Composable
private fun HtmlWebView(
    file: File,
    htmlSyncVersion: Int,
    appThemeMode: AppThemeMode = AppThemeMode.SYSTEM,
    pureBlackOled: Boolean = false,
    rootDir: File?,
    loadTracker: HtmlLoadTracker,
    coroutineScope: CoroutineScope,
    onWebViewCreated: (WebView) -> Unit,
    onUrlNavigated: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val targetUrl = "file://${file.absolutePath}"
    val pendingClick = remember { MediaClickHolder() }
    val currentFileState = androidx.compose.runtime.rememberUpdatedState(file)
    val currentThemeModeState = androidx.compose.runtime.rememberUpdatedState(appThemeMode)
    val appContext = androidx.compose.ui.platform.LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val webViewHolder = remember { arrayOfNulls<WebView>(1) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            val wv = webViewHolder[0] ?: return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    wv.onPause()
                    wv.pauseTimers()
                }
                Lifecycle.Event.ON_RESUME -> {
                    wv.onResume()
                    wv.resumeTimers()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            val wv = webViewHolder[0]
            webViewHolder[0] = null
            if (wv != null) {
                runCatching {
                    wv.stopLoading()
                    wv.destroy()
                }
            }
        }
    }
    val bridge: WADriveBridge = remember(pendingClick, rootDir, coroutineScope) {
        WADriveBridge(
            context = appContext,
            currentHtmlFileProvider = { currentFileState.value },
            rootDir = rootDir,
            holder = pendingClick,
            onOpenLocalHtml = { targetHtmlFile ->
                val webView = webViewHolder[0] ?: return@WADriveBridge
                webView.post {
                    onUrlNavigated("file://${targetHtmlFile.absolutePath}")
                    loadUtf8HtmlFileAsync(coroutineScope, webView, targetHtmlFile, loadTracker, forceReload = true)
                }
            }
        )
    }
    LaunchedEffect(file.absolutePath, htmlSyncVersion) {
        val webView = webViewHolder[0] ?: return@LaunchedEffect
        loadUtf8HtmlFileAsync(coroutineScope, webView, file, loadTracker, forceReload = false)
    }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            val sysDark = (context.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            val isDark = when (appThemeMode) {
                AppThemeMode.SYSTEM -> sysDark
                AppThemeMode.DARK -> true
                AppThemeMode.LIGHT -> false
            }
            val webBg = when {
                isDark && pureBlackOled -> android.graphics.Color.BLACK
                isDark -> android.graphics.Color.parseColor("#0F1419")
                else -> android.graphics.Color.parseColor("#F2F5F9")
            }
            WebView(context).apply {
                webViewHolder[0] = this
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                isVerticalScrollBarEnabled = true
                overScrollMode = View.OVER_SCROLL_NEVER
                setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN,
                        MotionEvent.ACTION_MOVE -> view.parent?.requestDisallowInterceptTouchEvent(true)
                        MotionEvent.ACTION_UP,
                        MotionEvent.ACTION_CANCEL -> view.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                    false
                }
                setBackgroundColor(webBg)
                settings.allowFileAccess = true
                settings.allowContentAccess = true
                @Suppress("DEPRECATION")
                settings.allowFileAccessFromFileURLs = true
                settings.javaScriptEnabled = true
                settings.defaultTextEncodingName = "UTF-8"
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                settings.textZoom = (context.resources.configuration.fontScale * 100f).toInt().coerceIn(50, 250)
                registerWADriveBridge(this, bridge)
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        val reqUri = request?.url ?: return super.shouldInterceptRequest(view, request)
                        if (!reqUri.scheme.equals("file", ignoreCase = true)) {
                            return super.shouldInterceptRequest(view, request)
                        }
                        val rawPath = reqUri.path ?: return super.shouldInterceptRequest(view, request)
                        val baseRoot = rootDir ?: currentFileState.value.parentFile
                        val baseCanonical = baseRoot?.let { runCatching { it.canonicalFile }.getOrNull() }
                            ?: return super.shouldInterceptRequest(view, request)
                        val directFile = File(rawPath)
                        val resolvedFile = when {
                            directFile.isFile && isAllowedMediaFile(directFile, baseCanonical) -> directFile.canonicalFile
                            else -> {
                                val decodedRel = rawPath.substringAfterLast("${File.separator}WADriveSync${File.separator}", "")
                                    .ifBlank { rawPath.substringAfterLast("/WADriveSync/", "") }
                                val candidate = if (decodedRel.isNotBlank()) File(baseCanonical, decodedRel) else null
                                if (candidate != null && candidate.isFile && isAllowedMediaFile(candidate, baseCanonical)) {
                                    candidate.canonicalFile
                                } else {
                                    null
                                }
                            }
                        } ?: return super.shouldInterceptRequest(view, request)

                        return runCatching {
                            val mime = resolveMimeType(resolvedFile)
                            val stream = if (com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.isEncryptedFile(resolvedFile)) {
                                val decrypted = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.readEncryptedBytes(resolvedFile)
                                    ?: return super.shouldInterceptRequest(view, request)
                                ByteArrayInputStream(decrypted)
                            } else {
                                FileInputStream(resolvedFile)
                            }
                            WebResourceResponse(mime, null, stream)
                        }.getOrElse {
                            super.shouldInterceptRequest(view, request)
                        }
                    }

                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val url = request?.url?.toString() ?: return false
                        val ctx = view?.context ?: context
                        val pending = pendingClick.consumeRecent()
                        if (pending != null && pending.localPath.isNotBlank()) {
                            val localTarget = resolveLocalMediaFile(
                                url = url,
                                currentHtmlFile = currentFileState.value,
                                rootDir = rootDir,
                                pendingClick = pending
                            )
                            if (localTarget != null && openLocalMediaWithDefaultApp(ctx, localTarget)) {
                                return true
                            }
                        }
                        if (url.startsWith("https://drive.google.com/drive/search") ||
                            url.substringAfter('#', "").startsWith("media-")
                        ) {
                            val localFile = resolveLocalMediaFile(
                                url = url,
                                currentHtmlFile = currentFileState.value,
                                rootDir = rootDir,
                                pendingClick = pending
                            )
                            if (localFile != null && openLocalMediaWithDefaultApp(ctx, localFile)) {
                                return true
                            }
                        }
                        if (url.startsWith("file://")) {
                            val hasHash = url.contains('#')
                            val parsedPath = Uri.parse(url.substringBefore('#').substringBefore('?')).path
                            val currentPath = currentFileState.value.absolutePath
                            val targetFile = parsedPath?.let { File(it) }
                            val isSameHtmlDocument = targetFile != null &&
                                runCatching { targetFile.canonicalPath == File(currentPath).canonicalPath }.getOrDefault(false)
                            if (hasHash && isSameHtmlDocument) {
                                return true
                            }
                            if (targetFile != null) {
                                val baseRoot = rootDir ?: currentFileState.value.parentFile
                                val baseCanonical = baseRoot?.let { runCatching { it.canonicalFile }.getOrNull() }
                                val targetCanonical = runCatching { targetFile.canonicalFile }.getOrNull()
                                val insideBase = baseCanonical != null && targetCanonical != null &&
                                    (targetCanonical.path == baseCanonical.path ||
                                        targetCanonical.path.startsWith("${baseCanonical.path}${File.separator}"))
                                if (targetFile.exists() && baseCanonical != null && isAllowedMediaFile(targetFile, baseCanonical)) {
                                    if (openLocalMediaWithDefaultApp(ctx, targetFile.canonicalFile)) {
                                        return true
                                    }
                                }
                                if (insideBase &&
                                    (targetFile.extension.equals("html", ignoreCase = true) ||
                                        targetFile.extension.equals("htm", ignoreCase = true))
                                ) {
                                    onUrlNavigated(url)
                                    if (targetFile.exists()) {
                                        loadUtf8HtmlFileAsync(coroutineScope, view, targetFile, loadTracker, forceReload = true)
                                    }
                                    return true
                                }
                            }
                            onUrlNavigated(url)
                            return true
                        }
                        if (url.startsWith("geo:", ignoreCase = true)) {
                            openGeoOrMapsExternal(ctx, url, null)
                            return true
                        }
                        if (url.startsWith("whatsapp:", ignoreCase = true)) {
                            openWhatsAppContactExternal(ctx, url, null)
                            return true
                        }
                        if (url.startsWith("https://") || url.startsWith("http://")) {
                            runCatching {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                ctx.startActivity(intent)
                            }
                            return true
                        }
                        return true
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        val restoreY = loadTracker.pendingScrollY
                        val restoreContainerY = loadTracker.pendingContainerScrollTop
                        loadTracker.pendingScrollY = 0
                        loadTracker.pendingContainerScrollTop = 0
                        val restoreJs = buildString {
                            if (restoreContainerY > 0 || restoreY > 0) {
                                append(" window.__waHasExplicitScrollRestore=true;")
                            }
                            if (restoreContainerY > 0) {
                                append(" (function(){var sc=document.getElementById('messages-scroll')||document.getElementById('index-scroll');if(typeof window.__waRestoreScrollTop==='function'){window.__waRestoreScrollTop($restoreContainerY);}else if(sc){sc.scrollTop=$restoreContainerY;}})();")
                            }
                            if (restoreY > 0) {
                                append(" window.scrollTo(0, $restoreY);")
                            }
                        }
                        val themeJs = when (currentThemeModeState.value) {
                            AppThemeMode.DARK -> "document.documentElement.setAttribute('data-theme-mode','dark');"
                            AppThemeMode.LIGHT -> "document.documentElement.setAttribute('data-theme-mode','light');"
                            AppThemeMode.SYSTEM -> "document.documentElement.removeAttribute('data-theme-mode');"
                        }
                        view?.evaluateJavascript(
                            "document.documentElement.classList.add('in-app-webview');$themeJs$restoreJs",
                            null
                        )
                        if (url != null && url.startsWith("file://")) {
                            onUrlNavigated(url)
                        }
                    }
                }
                onWebViewCreated(this)
                loadUtf8HtmlFileAsync(coroutineScope, this, file, loadTracker, forceReload = true)
            }
        },
        update = { webView ->
            val sysDark = (webView.context.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            val isDark = when (appThemeMode) {
                AppThemeMode.SYSTEM -> sysDark
                AppThemeMode.DARK -> true
                AppThemeMode.LIGHT -> false
            }
            val webBg = when {
                isDark && pureBlackOled -> android.graphics.Color.BLACK
                isDark -> android.graphics.Color.parseColor("#0F1419")
                else -> android.graphics.Color.parseColor("#F2F5F9")
            }
            webView.setBackgroundColor(webBg)
            val themeJs = when (appThemeMode) {
                AppThemeMode.DARK -> "document.documentElement.setAttribute('data-theme-mode','dark');"
                AppThemeMode.LIGHT -> "document.documentElement.setAttribute('data-theme-mode','light');"
                AppThemeMode.SYSTEM -> "document.documentElement.removeAttribute('data-theme-mode');"
            }
            webView.evaluateJavascript(themeJs, null)
            webView.settings.textZoom = (webView.context.resources.configuration.fontScale * 100f).toInt().coerceIn(50, 250)
            if (webView.tag != file.absolutePath &&
                webView.url?.substringBefore('#') != targetUrl.substringBefore('#')
            ) {
                loadUtf8HtmlFileAsync(coroutineScope, webView, file, loadTracker, forceReload = true)
            }
        }
    )
}

private fun registerWADriveBridge(webView: WebView, jsBridge: WADriveBridge) {
    webView.addJavascriptInterface(jsBridge, "WADriveBridge")
}

private fun loadUtf8HtmlFileAsync(
    scope: CoroutineScope,
    webView: WebView?,
    file: File,
    tracker: HtmlLoadTracker? = null,
    forceReload: Boolean = true
) {
    if (webView == null) return
    val targetPath = file.absolutePath
    val fileUrl = "file://$targetPath"
    webView.tag = targetPath
    val isSameFileReload = tracker != null && tracker.filePath == targetPath
    val prevScrollY = if (isSameFileReload) webView.scrollY else 0
    if (isSameFileReload) {
        val activeTracker = tracker!!
        runCatching {
            webView.evaluateJavascript(
                "(function(){var sc=document.getElementById('messages-scroll')||document.getElementById('index-scroll');return sc?Math.round(sc.scrollTop):0;})()"
            ) { rawVal ->
                val parsed = rawVal?.trim()?.trim('"')?.toIntOrNull() ?: 0
                if (parsed > 0) {
                    activeTracker.pendingContainerScrollTop = parsed
                }
            }
        }
    }
    scope.launch(Dispatchers.IO) {
        val currentMod = runCatching { file.lastModified() }.getOrDefault(-1L)
        val currentLen = runCatching { file.length() }.getOrDefault(-1L)
        if (!forceReload &&
            tracker != null &&
            tracker.filePath == targetPath &&
            currentMod > 0L &&
            tracker.lastModifiedMs == currentMod &&
            tracker.fileLengthBytes == currentLen
        ) {
            return@launch
        }
        val html = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.readEncryptedText(file)
        withContext(Dispatchers.Main) {
            if (webView.tag != targetPath) return@withContext
            if (!forceReload &&
                tracker != null &&
                tracker.filePath == targetPath &&
                html != null &&
                tracker.content == html
            ) {
                tracker.lastModifiedMs = currentMod
                tracker.fileLengthBytes = currentLen
                return@withContext
            }
            if (tracker != null) {
                tracker.pendingScrollY = if (isSameFileReload) webView.scrollY.coerceAtLeast(prevScrollY) else 0
                if (!isSameFileReload) {
                    tracker.pendingContainerScrollTop = 0
                }
                tracker.filePath = targetPath
                tracker.content = html
                tracker.lastModifiedMs = currentMod
                tracker.fileLengthBytes = currentLen
            }
            if (html != null) {
                webView.loadDataWithBaseURL(
                    fileUrl,
                    html,
                    "text/html",
                    "UTF-8",
                    fileUrl
                )
            } else {
                // Never fall back to raw webView.loadUrl(fileUrl) on encrypted or missing local files
                // (would render WAES1 ciphertext or ERR_FILE_NOT_FOUND).
                val isEncrypted = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.isEncryptedFile(file)
                val statusMsg = if (isEncrypted) {
                    "Could not decrypt local archive. Tap the reload button above to regenerate it cleanly."
                } else {
                    "Generating archive view…"
                }
                val fallbackHtml = "<!doctype html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>" +
                    "<style>body{font-family:-apple-system,Roboto,sans-serif;display:flex;align-items:center;justify-content:center;min-height:80vh;margin:0;padding:24px;background:#0f1419;color:#e6edf3;text-align:center;}p{max-width:340px;line-height:1.5;opacity:.85;}</style></head>" +
                    "<body><p>$statusMsg</p></body></html>"
                webView.loadDataWithBaseURL(fileUrl, fallbackHtml, "text/html", "UTF-8", fileUrl)
            }
        }
    }
}

private data class PendingMediaClick(
    val groupFolder: String,
    val localPath: String,
    val href: String,
    val timestampMs: Long
)

private class MediaClickHolder {
    @Volatile
    private var latest: PendingMediaClick? = null

    fun record(groupFolder: String, localPath: String, href: String) {
        latest = PendingMediaClick(
            groupFolder = groupFolder,
            localPath = localPath,
            href = href,
            timestampMs = System.currentTimeMillis()
        )
    }

    fun consumeRecent(maxAgeMs: Long = 3_000L): PendingMediaClick? {
        val current = latest ?: return null
        latest = null
        return if (System.currentTimeMillis() - current.timestampMs <= maxAgeMs) current else null
    }
}

private fun openWhatsAppContactExternal(context: Context, waUri: String?, fallbackUrl: String?): Boolean {
    val cleanWa = waUri?.trim()?.takeIf {
        it.startsWith("whatsapp:", ignoreCase = true)
    }
    if (cleanWa != null) {
        val launchedWa = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(cleanWa))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        if (launchedWa) return true
    }
    val cleanFallback = fallbackUrl?.trim()?.takeIf {
        it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
    }
    if (cleanFallback != null) {
        return runCatching {
            val fallbackIntent = Intent(Intent.ACTION_VIEW, Uri.parse(cleanFallback))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(fallbackIntent)
            true
        }.getOrDefault(false)
    }
    return false
}

private fun openGeoOrMapsExternal(context: Context, geoUri: String?, fallbackUrl: String?): Boolean {
    val cleanGeo = geoUri?.trim()?.takeIf {
        it.startsWith("geo:", ignoreCase = true) &&
            it != "geo:0,0" &&
            (!it.startsWith("geo:0,0?") || it.substringAfter("geo:0,0?").isNotBlank())
    }
    if (cleanGeo != null) {
        val launchedGeo = runCatching {
            val geoIntent = Intent(Intent.ACTION_VIEW, Uri.parse(cleanGeo))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(geoIntent)
            true
        }.getOrDefault(false)
        if (launchedGeo) return true
    }
    val cleanFallback = fallbackUrl?.trim()?.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
    if (cleanFallback != null) {
        return runCatching {
            val fallbackIntent = Intent(Intent.ACTION_VIEW, Uri.parse(cleanFallback))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(fallbackIntent)
            true
        }.getOrDefault(false)
    }
    return false
}

private class WADriveBridge(
    private val context: Context,
    private val currentHtmlFileProvider: () -> File,
    private val rootDir: File?,
    private val holder: MediaClickHolder,
    private val onOpenLocalHtml: (File) -> Unit
) {
    @JavascriptInterface
    fun openLocalIndex(): Boolean {
        val baseRoot = rootDir ?: currentHtmlFileProvider().let { cur ->
            if (cur.name.equals("index.html", ignoreCase = true)) cur.parentFile else cur.parentFile?.parentFile
        } ?: return false
        val indexCandidate = File(baseRoot, "index.html")
        if (!indexCandidate.exists() || !indexCandidate.isFile) return false
        onOpenLocalHtml(indexCandidate)
        return true
    }

    @JavascriptInterface
    fun openLocalGroup(drivePath: String?): Boolean {
        val raw = drivePath?.trim()?.replace('\\', '/')?.trimStart('/') ?: return false
        if (raw.isBlank()) return false
        val baseRoot = rootDir ?: currentHtmlFileProvider().parentFile ?: return false
        val baseCanonical = runCatching { baseRoot.canonicalFile }.getOrNull() ?: return false
        val candidate = runCatching { File(baseRoot, raw).canonicalFile }.getOrNull() ?: return false
        if (!candidate.path.startsWith(baseCanonical.path)) return false
        val ext = candidate.extension.lowercase()
        if (ext != "html" && ext != "htm") return false
        onOpenLocalHtml(candidate)
        return true
    }

    @JavascriptInterface
    fun onMediaLinkClick(groupFolder: String?, localPath: String?, href: String?) {
        holder.record(
            groupFolder = groupFolder.orEmpty(),
            localPath = localPath.orEmpty(),
            href = href.orEmpty()
        )
    }

    @JavascriptInterface
    fun openGeoLocation(geoUri: String?, fallbackUrl: String?): Boolean {
        return openGeoOrMapsExternal(context, geoUri, fallbackUrl)
    }

    @JavascriptInterface
    fun openWhatsAppContact(waUri: String?, fallbackUrl: String?): Boolean {
        return openWhatsAppContactExternal(context, waUri, fallbackUrl)
    }

    @JavascriptInterface
    fun openLocalMedia(groupFolder: String?, localPath: String?, href: String?): Boolean {
        val click = PendingMediaClick(
            groupFolder = groupFolder.orEmpty(),
            localPath = localPath.orEmpty(),
            href = href.orEmpty(),
            timestampMs = System.currentTimeMillis()
        )
        holder.record(click.groupFolder, click.localPath, click.href)
        val targetFile = resolveLocalMediaFile(
            url = href.orEmpty(),
            currentHtmlFile = currentHtmlFileProvider(),
            rootDir = rootDir,
            pendingClick = click
        ) ?: return false
        return openLocalMediaWithDefaultApp(context, targetFile)
    }
}

private fun isAllowedMediaFile(file: File, baseCanonical: File): Boolean {
    val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return false
    if (canonical.path != baseCanonical.path &&
        !canonical.path.startsWith("${baseCanonical.path}${File.separator}")
    ) {
        return false
    }
    if (!canonical.exists()) return false
    if (canonical.isDirectory) return true
    if (!canonical.isFile) return false
    val ext = canonical.extension.lowercase()
    return ext != "html" && ext != "htm" && ext != "json"
}

private fun resolveLocalMediaFile(
    url: String,
    currentHtmlFile: File,
    rootDir: File?,
    pendingClick: PendingMediaClick?
): File? {
    val baseRoot = rootDir ?: currentHtmlFile.parentFile ?: return null
    val baseCanonical = runCatching { baseRoot.canonicalFile }.getOrNull() ?: return null

    if (pendingClick != null && pendingClick.localPath.isNotBlank()) {
        val normalizedRel = pendingClick.localPath.replace('\\', '/').trimStart('/')
        val candidates = buildList {
            if (pendingClick.groupFolder.isNotBlank()) {
                add(File(File(baseRoot, pendingClick.groupFolder), normalizedRel))
            }
            currentHtmlFile.parentFile?.let { parent ->
                add(File(parent, normalizedRel))
            }
            add(File(baseRoot, normalizedRel))
        }
        candidates.forEach { candidate ->
            if (isAllowedMediaFile(candidate, baseCanonical)) {
                return candidate.canonicalFile
            }
        }
    }

    val rawQuery = runCatching { Uri.parse(url).getQueryParameter("q") }.getOrNull()
    val exactFileName = rawQuery?.trim()?.trim('"')?.takeIf {
        it.isNotBlank() &&
            !it.equals("messages", ignoreCase = true) &&
            !it.equals("messages.html", ignoreCase = true) &&
            !it.equals("index.html", ignoreCase = true)
    } ?: return null
    val categories = listOf("Images", "Videos", "Voicemails", "Audio", "Documents", "Stickers")

    // Check direct group folder first when viewing a group's messages.html
    currentHtmlFile.parentFile?.let { groupDir ->
        categories.forEach { cat ->
            val candidate = File(File(groupDir, cat), exactFileName)
            if (isAllowedMediaFile(candidate, baseCanonical)) return candidate.canonicalFile
        }
    }

    // Fallback scan across group folders under private WADriveSync/
    baseRoot.listFiles()?.filter { it.isDirectory }?.forEach { groupDir ->
        categories.forEach { cat ->
            val candidate = File(File(groupDir, cat), exactFileName)
            if (isAllowedMediaFile(candidate, baseCanonical)) return candidate.canonicalFile
        }
    }
    return null
}

private fun openLocalMediaWithDefaultApp(context: Context, file: File): Boolean {
    if (file.isDirectory) {
        return openLocalDirectoryWithDefaultApp(context, file)
    }
    if (file.extension.equals("html", ignoreCase = true) ||
        file.extension.equals("htm", ignoreCase = true)
    ) {
        return false
    }
    return runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val mimeType = resolveMimeType(file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is android.app.Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(intent)
        true
    }.getOrElse {
        val ext = file.extension.lowercase()
        val isHandledByInlineLightbox = ext in setOf(
            "jpg", "jpeg", "png", "webp", "gif",
            "mp4", "webm", "mov", "3gp", "mkv",
            "opus", "ogg", "mp3", "m4a", "aac", "wav", "flac"
        )
        if (!isHandledByInlineLightbox) {
            android.widget.Toast.makeText(
                context,
                "No app installed to open ${file.name}",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
        false
    }
}

private fun openLocalDirectoryWithDefaultApp(context: Context, dir: File): Boolean {
    val canonicalPath = runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }
    val extRoot = runCatching {
        android.os.Environment.getExternalStorageDirectory().canonicalPath
    }.getOrNull()?.trimEnd('/')
    val relPath = when {
        extRoot != null && canonicalPath.startsWith("$extRoot/") ->
            canonicalPath.removePrefix("$extRoot/").trimStart('/')
        canonicalPath.startsWith("/storage/emulated/0/") ->
            canonicalPath.removePrefix("/storage/emulated/0/").trimStart('/')
        else -> null
    }
    if (relPath != null) {
        val docUri = android.provider.DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents",
            "primary:$relPath"
        )
        val openedDoc = runCatching {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(
                    docUri,
                    android.provider.DocumentsContract.Document.MIME_TYPE_DIR
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(intent)
            true
        }.getOrElse { false }
        if (openedDoc) return true
    }
    val fallbackUri = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", dir)
    }.getOrNull()
    if (fallbackUri != null) {
        val openedFallback = runCatching {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(fallbackUri, "resource/folder")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(intent)
            true
        }.getOrElse { false }
        if (openedFallback) return true
    }
    android.widget.Toast.makeText(
        context,
        "Folder: ${relPath ?: canonicalPath}",
        android.widget.Toast.LENGTH_LONG
    ).show()
    return true
}

private fun resolveMimeType(file: File): String {
    val ext = file.extension.lowercase()
    return when (ext) {
        "opus", "ogg" -> "audio/ogg"
        "mp3" -> "audio/mpeg"
        "m4a", "aac" -> "audio/mp4"
        "wav" -> "audio/wav"
        "flac" -> "audio/flac"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "3gp" -> "video/3gpp"
        "mkv" -> "video/x-matroska"
        "pdf" -> "application/pdf"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "doc" -> "application/msword"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "xls" -> "application/vnd.ms-excel"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "ppt" -> "application/vnd.ms-powerpoint"
        "csv" -> "text/csv"
        "rtf" -> "application/rtf"
        "txt" -> "text/plain"
        "vcf" -> "text/x-vcard"
        "ics" -> "text/calendar"
        "zip" -> "application/zip"
        "rar" -> "application/vnd.rar"
        "7z" -> "application/x-7z-compressed"
        "apk" -> "application/vnd.android.package-archive"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
    }
}

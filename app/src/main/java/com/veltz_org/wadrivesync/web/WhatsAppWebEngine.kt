package com.veltz_org.wadrivesync.web

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.os.PowerManager
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import com.veltz_org.wadrivesync.data.media.MediaSyncHelper
import com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository
import com.veltz_org.wadrivesync.ui.screens.WHATSAPP_DESKTOP_HEADERS
import com.veltz_org.wadrivesync.ui.screens.WHATSAPP_DESKTOP_USER_AGENT
import com.veltz_org.wadrivesync.ui.screens.WHATSAPP_WEB_URL
import com.veltz_org.wadrivesync.ui.screens.pushTrackedGroupsToWebView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Process-wide singleton owning ONE persistent WhatsApp Web [WebView] shared seamlessly
 * between [com.veltz_org.wadrivesync.service.KeepAliveForegroundService] (headless background
 * syncing) and [com.veltz_org.wadrivesync.MainActivity] (interactive UI).
 *
 * - Persists cookies (`CookieManager.flush()`), `localStorage`, and `IndexedDB` across restarts.
 * - Adapts background scan cadence to battery saver and thermal state (no WakeLocks, no tight loops).
 * - Pauses off-screen CSS animations and periodically prunes stale JS/WebView buffers.
 */
object WhatsAppWebEngine {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var contextWrapper: MutableContextWrapper? = null
    @Volatile
    private var webView: WebView? = null
    @Volatile
    private var bridge: WhatsAppWebBridge? = null
    @Volatile
    private var observerJs: String = ""
    @Volatile
    private var isAttachedToUi: Boolean = false

    private var trackedCollectorJob: Job? = null
    private var backgroundTickerJob: Job? = null
    private var lastCachePruneMs: Long = 0L

    private val _loadProgress = MutableStateFlow(0)
    val loadProgress: StateFlow<Int> = _loadProgress.asStateFlow()

    private val _loadError = MutableStateFlow<String?>(null)
    val loadError: StateFlow<String?> = _loadError.asStateFlow()

    fun ensureStarted(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            getOrCreateWebViewOnMain(appCtx)
        }
    }

    fun attachToActivity(activity: Activity): WebView {
        val appCtx = activity.applicationContext
        val wv = getOrCreateWebViewOnMain(appCtx)
        contextWrapper?.baseContext = activity
        (wv.parent as? ViewGroup)?.removeView(wv)
        wv.visibility = View.VISIBLE
        wv.onResume()
        wv.resumeTimers()
        isAttachedToUi = true
        wv.evaluateJavascript("if(window.__waDriveSetOffscreen){window.__waDriveSetOffscreen(false);}", null)
        return wv
    }

    fun detachFromActivity(appContext: Context) {
        isAttachedToUi = false
        val wv = webView ?: return
        (wv.parent as? ViewGroup)?.removeView(wv)
        contextWrapper?.baseContext = appContext.applicationContext
        wv.evaluateJavascript("if(window.__waDriveSetOffscreen){window.__waDriveSetOffscreen(true);}", null)
        runCatching { CookieManager.getInstance().flush() }
    }

    fun reload() {
        _loadError.value = null
        scope.launch {
            webView?.loadUrl(WHATSAPP_WEB_URL, WHATSAPP_DESKTOP_HEADERS)
        }
    }

    fun scanTrackedNow() {
        scope.launch {
            webView?.evaluateJavascript(
                "if(window.__waDriveScanTrackedNow){window.__waDriveScanTrackedNow();}",
                null
            )
        }
    }

    fun setDesktopFit(desktopFit: Boolean) {
        scope.launch {
            webView?.let { wv ->
                wv.settings.loadWithOverviewMode = desktopFit
                wv.settings.useWideViewPort = true
                wv.setInitialScale(if (desktopFit) 0 else 100)
                wv.requestLayout()
            }
        }
    }

    fun logout(appContext: Context) {
        val repo = WADriveSyncRepository.getInstance(appContext.applicationContext)
        repo.updateWhatsAppWebStatus(loggedIn = false, activeChat = null)
        scope.launch {
            runCatching {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                WebStorage.getInstance().deleteAllData()
            }
            webView?.let { wv ->
                wv.clearCache(true)
                wv.loadUrl(WHATSAPP_WEB_URL, WHATSAPP_DESKTOP_HEADERS)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    private fun getOrCreateWebViewOnMain(appCtx: Context): WebView {
        webView?.let { return it }

        val repo = WADriveSyncRepository.getInstance(appCtx)
        val wrapper = MutableContextWrapper(appCtx)
        contextWrapper = wrapper
        if (observerJs.isBlank()) {
            observerJs = runCatching {
                appCtx.assets.open("wa_web_observer.js").bufferedReader().use { it.readText() }
            }.getOrDefault("")
        }
        val webBridge = WhatsAppWebBridge(repo)
        bridge = webBridge

        val created = WebView(wrapper).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            runCatching {
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            }
            settings.apply {
                javaScriptEnabled = true
                javaScriptCanOpenWindowsAutomatically = true
                domStorageEnabled = true
                databaseEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = false
                textZoom = 100
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                cacheMode = WebSettings.LOAD_DEFAULT
                userAgentString = WHATSAPP_DESKTOP_USER_AGENT
            }
            addJavascriptInterface(webBridge, "WaDriveBridge")
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    super.onProgressChanged(view, newProgress)
                    _loadProgress.value = newProgress.coerceIn(0, 100)
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                    val origin = request?.origin?.toString().orEmpty()
                    if (origin.contains("whatsapp.com", ignoreCase = true)) {
                        request?.grant(request.resources)
                    } else {
                        request?.deny()
                    }
                }
            }
            webViewClient = object : WebViewClient() {
                private fun injectScripts(view: WebView?) {
                    if (view == null) return
                    // Prevent Chromium auto-zoom when tapping chat rows or inputs, and support off-screen animation pause
                    val uxStyleJs = """
                        (function(){
                          if (document.getElementById('__wa_drive_ux_fix')) return;
                          var st = document.createElement('style');
                          st.id = '__wa_drive_ux_fix';
                          st.textContent = 'input,textarea,[contenteditable]{font-size:16px!important;} html.__wa_offscreen *,html.__wa_offscreen *::before,html.__wa_offscreen *::after{animation:none!important;transition:none!important;}';
                          (document.head || document.documentElement).appendChild(st);
                        })();
                    """.trimIndent()
                    view.evaluateJavascript(uxStyleJs, null)
                    if (observerJs.isNotBlank()) {
                        view.evaluateJavascript(observerJs) {
                            pushTrackedGroupsToWebView(view, repo.trackedGroups.value)
                            view.evaluateJavascript(
                                "if(window.__waDriveSetOffscreen){window.__waDriveSetOffscreen(${!isAttachedToUi});}",
                                null
                            )
                        }
                    }
                    runCatching { CookieManager.getInstance().flush() }
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val uri = request?.url ?: return false
                    val host = uri.host.orEmpty().lowercase()
                    if (host == "www.whatsapp.com" || host == "whatsapp.com") {
                        view?.loadUrl(WHATSAPP_WEB_URL, WHATSAPP_DESKTOP_HEADERS)
                        return true
                    }
                    if (host.contains("web.whatsapp.com") || host.contains("whatsapp.net") || host.contains("wa.me")) {
                        return false
                    }
                    return runCatching {
                        appCtx.startActivity(Intent(Intent.ACTION_VIEW, uri).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        })
                        true
                    }.getOrDefault(false)
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    _loadError.value = null
                }

                override fun onPageCommitVisible(view: WebView?, url: String?) {
                    super.onPageCommitVisible(view, url)
                    injectScripts(view)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    injectScripts(view)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        _loadError.value = error?.description?.toString().orEmpty()
                            .ifBlank { "Could not load WhatsApp Web." }
                    }
                }
            }
            loadUrl(WHATSAPP_WEB_URL, WHATSAPP_DESKTOP_HEADERS)
        }

        webView = created
        startTrackedObserver(repo)
        startAdaptiveBackgroundTicker(appCtx)
        return created
    }

    private fun startTrackedObserver(repo: WADriveSyncRepository) {
        trackedCollectorJob?.cancel()
        trackedCollectorJob = scope.launch {
            repo.trackedGroups.collectLatest { titles ->
                pushTrackedGroupsToWebView(webView, titles)
            }
        }
    }

    private fun startAdaptiveBackgroundTicker(appCtx: Context) {
        backgroundTickerJob?.cancel()
        backgroundTickerJob = scope.launch {
            while (isActive) {
                val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val powerSave = pm?.isPowerSaveMode == true
                val thermal = MediaSyncHelper.isThermalThrottled(appCtx)
                val intervalMs = when {
                    thermal || powerSave -> 45_000L
                    isAttachedToUi -> 8_000L
                    else -> 18_000L
                }
                delay(intervalMs)
                val wv = webView ?: continue
                runCatching {
                    wv.evaluateJavascript(
                        "if(window.__waDriveBackgroundTick){window.__waDriveBackgroundTick(${!isAttachedToUi});}",
                        null
                    )
                    val now = System.currentTimeMillis()
                    if (now - lastCachePruneMs > 30 * 60_000L) {
                        lastCachePruneMs = now
                        wv.evaluateJavascript(
                            "if(window.__waDrivePruneMemory){window.__waDrivePruneMemory();}",
                            null
                        )
                        CookieManager.getInstance().flush()
                    }
                }
            }
        }
    }
}

package com.veltz_org.wadrivesync.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veltz_org.wadrivesync.ui.components.AppBannerTone
import com.veltz_org.wadrivesync.ui.components.AppDesignTokens
import com.veltz_org.wadrivesync.ui.components.AppFeedbackBanner
import com.veltz_org.wadrivesync.ui.components.AppTopBar
import com.veltz_org.wadrivesync.web.WhatsAppWebBridge
import org.json.JSONArray

const val WHATSAPP_WEB_URL = "https://web.whatsapp.com/"
const val WHATSAPP_DESKTOP_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"

val WHATSAPP_DESKTOP_HEADERS: Map<String, String> = mapOf(
    "Sec-CH-UA-Mobile" to "?0",
    "Sec-CH-UA-Platform" to "\"Windows\"",
    "Accept-Language" to "en-US,en;q=0.9"
)

fun loadWhatsAppWeb(webView: WebView?) {
    webView?.post {
        webView.loadUrl(WHATSAPP_WEB_URL, WHATSAPP_DESKTOP_HEADERS)
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Suppress("DEPRECATION")
fun createPersistentWhatsAppWebView(
    context: Context,
    bridge: WhatsAppWebBridge,
    observerJs: String,
    getTrackedTitles: () -> List<String>,
    onProgressChanged: (Int) -> Unit = {},
    onErrorChanged: (String?) -> Unit = {},
    onPageLoaded: (WebView) -> Unit = {}
): WebView {
    return WebView(context).apply {
        layoutParams = android.view.ViewGroup.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT
        )
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        settings.apply {
            javaScriptEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = WHATSAPP_DESKTOP_USER_AGENT
        }
        addJavascriptInterface(bridge, "WaDriveBridge")
        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                super.onProgressChanged(view, newProgress)
                onProgressChanged(newProgress.coerceIn(0, 100))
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
            private fun injectObserver(view: WebView?) {
                if (view == null) return
                // Fit the desktop WhatsApp Web canvas to the phone width so the QR / phone-login card is centered and visible
                val viewportFitJs = """
                    (function(){
                      try {
                        var vp = document.querySelector('meta[name="viewport"]');
                        if (!vp) {
                          vp = document.createElement('meta');
                          vp.name = 'viewport';
                          (document.head || document.documentElement).appendChild(vp);
                        }
                        vp.setAttribute('content', 'width=1024, user-scalable=yes');
                      } catch(e) {}
                    })();
                """.trimIndent()
                view.evaluateJavascript(viewportFitJs, null)
                if (observerJs.isNotBlank()) {
                    view.evaluateJavascript(observerJs) {
                        pushTrackedGroupsToWebView(view, getTrackedTitles())
                        onPageLoaded(view)
                    }
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val host = uri.host.orEmpty().lowercase()
                // Never let WhatsApp redirect our desktop WebView to the mobile marketing homepage
                if (host == "www.whatsapp.com" || host == "whatsapp.com") {
                    loadWhatsAppWeb(view)
                    return true
                }
                if (host.contains("web.whatsapp.com") || host.contains("whatsapp.net") || host.contains("wa.me")) {
                    return false
                }
                return runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, uri).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                    true
                }.getOrDefault(false)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                onErrorChanged(null)
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                injectObserver(view)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                injectObserver(view)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    val desc = error?.description?.toString().orEmpty().ifBlank { "Could not load WhatsApp Web." }
                    onErrorChanged(desc)
                }
            }
        }
        loadUrl(WHATSAPP_WEB_URL, WHATSAPP_DESKTOP_HEADERS)
    }
}

fun pushTrackedGroupsToWebView(webView: WebView?, trackedTitles: List<String>) {
    if (webView == null) return
    val json = JSONArray(trackedTitles).toString()
    val quoted = org.json.JSONObject.quote(json)
    webView.post {
        webView.evaluateJavascript(
            "if (window.__waDriveSetTracked) { window.__waDriveSetTracked($quoted); }",
            null
        )
    }
}

fun triggerWhatsAppWebScanNow(webView: WebView?) {
    webView?.post {
        webView.evaluateJavascript(
            "if (window.__waDriveScanTrackedNow) { window.__waDriveScanTrackedNow(); }",
            null
        )
    }
}

fun setWhatsAppWebFitZoom(webView: WebView?, desktopFit: Boolean) {
    webView?.post {
        webView.settings.loadWithOverviewMode = desktopFit
        webView.settings.useWideViewPort = desktopFit
        webView.setInitialScale(if (desktopFit) 0 else 100)
        webView.requestLayout()
    }
}

fun logoutWhatsAppWeb(webView: WebView?) {
    CookieManager.getInstance().removeAllCookies(null)
    CookieManager.getInstance().flush()
    WebStorage.getInstance().deleteAllData()
    webView?.post {
        webView.clearCache(true)
        webView.loadUrl(WHATSAPP_WEB_URL, WHATSAPP_DESKTOP_HEADERS)
    }
}

/**
 * WADriveSync-styled header, loading bar, error retry banner, phone-login hint,
 * and 1-tap "+ Track" pill rendered above the persistent WhatsApp Web WebView.
 */
@Composable
fun WhatsAppWebChromeOverlay(
    isLinked: Boolean,
    statusLabel: String,
    activeChat: String?,
    isActiveChatTracked: Boolean,
    discoveredChats: List<String> = emptyList(),
    trackedGroupTitles: List<String> = emptyList(),
    loadProgress: Int,
    loadError: String?,
    desktopFit: Boolean,
    onTrackActiveChat: () -> Unit,
    onTrackChat: (String) -> Unit = {},
    onToggleDesktopFit: () -> Unit,
    onScanTrackedNow: () -> Unit,
    onReload: () -> Unit,
    onBack: () -> Unit
) {
    var showChatPicker by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        AppTopBar(
            title = "WhatsApp Web",
            subtitle = statusLabel,
            onBack = onBack,
            actions = {
                if (isLinked && discoveredChats.isNotEmpty()) {
                    TextButton(onClick = { showChatPicker = !showChatPicker }) {
                        Text(
                            text = if (showChatPicker) "Hide" else "Chats (${discoveredChats.size})",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                if (isLinked) {
                    IconButton(onClick = onScanTrackedNow) {
                        Icon(
                            imageVector = Icons.Default.Sync,
                            contentDescription = "Scan tracked chats"
                        )
                    }
                }
                IconButton(onClick = onToggleDesktopFit) {
                    Icon(
                        imageVector = if (desktopFit) Icons.Default.PhoneAndroid else Icons.Default.DesktopWindows,
                        contentDescription = if (desktopFit) "Switch to readable zoom" else "Fit desktop view"
                    )
                }
                IconButton(onClick = onReload) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Reload WhatsApp Web"
                    )
                }
            }
        )
        if (loadProgress in 1..99) {
            LinearProgressIndicator(
                progress = { loadProgress / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
            )
        }
        AnimatedVisibility(visible = !loadError.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AppFeedbackBanner(
                    message = loadError ?: "Failed to load WhatsApp Web.",
                    tone = AppBannerTone.ERROR,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onReload) {
                    Text("Retry")
                }
            }
        }
        AnimatedVisibility(visible = isLinked && showChatPicker && discoveredChats.isNotEmpty()) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(discoveredChats.size) { idx ->
                    val chatTitle = discoveredChats[idx]
                    val alreadyTracked = com.veltz_org.wadrivesync.service.NotificationParser.matchTrackedGroup(
                        chatTitle,
                        trackedGroupTitles
                    ) != null
                    val (okBg, okFg) = AppDesignTokens.successColors()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = chatTitle,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        FilledTonalButton(
                            onClick = { onTrackChat(chatTitle) },
                            enabled = !alreadyTracked,
                            shape = AppDesignTokens.PillShape,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            colors = if (alreadyTracked) {
                                ButtonDefaults.filledTonalButtonColors(
                                    disabledContainerColor = okBg,
                                    disabledContentColor = okFg
                                )
                            } else {
                                ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                )
                            }
                        ) {
                            Icon(
                                imageVector = if (alreadyTracked) Icons.Default.Check else Icons.Default.Add,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (alreadyTracked) "Tracking" else "Track",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
        AnimatedVisibility(visible = isLinked && !activeChat.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = activeChat.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                val (okBg, okFg) = AppDesignTokens.successColors()
                FilledTonalButton(
                    onClick = onTrackActiveChat,
                    enabled = !isActiveChatTracked,
                    shape = AppDesignTokens.PillShape,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    colors = if (isActiveChatTracked) {
                        ButtonDefaults.filledTonalButtonColors(
                            disabledContainerColor = okBg,
                            disabledContentColor = okFg
                        )
                    } else {
                        ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                ) {
                    Icon(
                        imageVector = if (isActiveChatTracked) Icons.Default.Check else Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (isActiveChatTracked) "Tracking" else "Track chat",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }
        AnimatedVisibility(visible = !isLinked && loadError.isNullOrBlank()) {
            AppFeedbackBanner(
                message = "Using this same phone? Tap 'Log in with phone number' on WhatsApp Web below — no second camera needed.",
                tone = AppBannerTone.INFO,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
fun WhatsAppWebBackdropSpacer() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {}
}

package com.veltz_org.wadrivesync.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.veltz_org.wadrivesync.ui.components.AppBannerTone
import com.veltz_org.wadrivesync.ui.components.AppFeedbackBanner
import com.veltz_org.wadrivesync.ui.components.AppTopBar
import com.veltz_org.wadrivesync.web.WhatsAppWebBridge
import org.json.JSONArray

const val WHATSAPP_WEB_URL = "https://web.whatsapp.com/"
const val WHATSAPP_DESKTOP_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

@SuppressLint("SetJavaScriptEnabled")
@Suppress("DEPRECATION")
fun createPersistentWhatsAppWebView(
    context: Context,
    bridge: WhatsAppWebBridge,
    observerJs: String,
    getTrackedTitles: () -> List<String>,
    onPageLoaded: (WebView) -> Unit = {}
): WebView {
    return WebView(context).apply {
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = WHATSAPP_DESKTOP_USER_AGENT
        }
        addJavascriptInterface(bridge, "WaDriveBridge")
        webChromeClient = WebChromeClient()
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (view != null && observerJs.isNotBlank()) {
                    view.evaluateJavascript(observerJs) {
                        pushTrackedGroupsToWebView(view, getTrackedTitles())
                        onPageLoaded(view)
                    }
                }
            }
        }
        loadUrl(WHATSAPP_WEB_URL)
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
        webView.loadUrl(WHATSAPP_WEB_URL)
    }
}

/**
 * Exact WADriveSync-styled header & helper banner rendered above the persistent WebView
 * when [AppScreen.WhatsAppWeb] is visible.
 */
@Composable
fun WhatsAppWebChromeOverlay(
    isLinked: Boolean,
    statusLabel: String,
    desktopFit: Boolean,
    onToggleDesktopFit: () -> Unit,
    onScanTrackedNow: () -> Unit,
    onReload: () -> Unit,
    onBack: () -> Unit
) {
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
        AnimatedVisibility(visible = !isLinked) {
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

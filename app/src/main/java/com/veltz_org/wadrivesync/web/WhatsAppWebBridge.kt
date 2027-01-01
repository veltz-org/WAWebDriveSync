package com.veltz_org.wadrivesync.web

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.webkit.JavascriptInterface
import com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Android WebView `@JavascriptInterface` bridge forwarding events from `wa_web_observer.js`
 * directly into [WADriveSyncRepository].
 */
class WhatsAppWebBridge(
    private val repository: WADriveSyncRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @JavascriptInterface
    fun onPayload(rawJson: String) {
        scope.launch {
            runCatching {
                val event = WhatsAppWebParser.parsePayload(rawJson) ?: return@launch
                when (event) {
                    is WebBridgeEvent.Status -> {
                        repository.updateWhatsAppWebStatus(event.loggedIn, event.activeChat)
                    }

                    is WebBridgeEvent.SyncState -> {
                        repository.updateWhatsAppWebSyncState(
                            syncing = event.syncing,
                            currentGroup = event.currentGroup,
                            lastSyncMs = event.lastSyncMs
                        )
                    }

                    is WebBridgeEvent.DiscoveredChats -> {
                        event.chats.forEach { chat ->
                            repository.setLastSeenWhatsAppTitle(chat.name)
                        }
                    }

                    is WebBridgeEvent.CapturedBatch -> {
                        if (!event.chatJid.isNullOrBlank()) {
                            repository.bindGroupChatJid(event.chatName, event.chatJid)
                        }
                        val bitmap = decodeDataUrlBitmap(event.imageDataUrl)
                        repository.recordExtractedMessages(
                            candidates = event.candidates,
                            pictureBitmap = bitmap,
                            sourceLabel = "Web"
                        )
                    }
                }
            }
        }
    }

    private fun decodeDataUrlBitmap(dataUrl: String?): Bitmap? {
        if (dataUrl.isNullOrBlank()) return null
        val commaIdx = dataUrl.indexOf(',')
        if (commaIdx <= 0 || commaIdx >= dataUrl.lastIndex) return null
        return runCatching {
            val b64 = dataUrl.substring(commaIdx + 1)
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }
}

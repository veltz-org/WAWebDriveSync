package com.veltz_org.wadrivesync.ui.components

import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Shared off-main-thread decoded ImageBitmap LruCache for group avatars and inline media thumbnails.
 *
 * UI composables call [getCached] (O(1) memory hit, zero allocation/decode) and fall back to
 * [decodeAndCache] strictly on [Dispatchers.Default], preventing Base64 / BitmapFactory UI-thread
 * jank during 60/120fps scrolling.
 */
object AsyncImageBitmapCache {
    private val cache = LruCache<String, ImageBitmap>(96)

    fun getCached(dataUri: String?): ImageBitmap? {
        val key = dataUri?.trim()?.takeIf { it.startsWith("data:image/") } ?: return null
        return synchronized(cache) { cache.get(key) }
    }

    fun decodeSyncForBackground(dataUri: String?): ImageBitmap? {
        val key = dataUri?.trim()?.takeIf { it.startsWith("data:image/") } ?: return null
        synchronized(cache) { cache.get(key) }?.let { return it }
        val commaIdx = key.indexOf(',')
        if (commaIdx <= 0 || commaIdx >= key.length - 1) return null
        val decoded = runCatching {
            val bytes = Base64.decode(key.substring(commaIdx + 1), Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }.getOrNull() ?: return null
        synchronized(cache) { cache.put(key, decoded) }
        return decoded
    }

    suspend fun decodeAndCache(dataUri: String?): ImageBitmap? {
        val key = dataUri?.trim()?.takeIf { it.startsWith("data:image/") } ?: return null
        synchronized(cache) { cache.get(key) }?.let { return it }
        return withContext(Dispatchers.Default) {
            decodeSyncForBackground(key)
        }
    }

    fun prewarmBatchOnBackground(dataUris: Collection<String?>) {
        for (uri in dataUris) {
            if (!uri.isNullOrBlank() && getCached(uri) == null) {
                decodeSyncForBackground(uri)
            }
        }
    }

    fun clear() {
        synchronized(cache) { cache.evictAll() }
    }
}

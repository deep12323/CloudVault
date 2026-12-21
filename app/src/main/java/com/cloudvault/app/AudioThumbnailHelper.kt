package com.cloudvault.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.ConcurrentHashMap

object AudioThumbnailHelper {
    private const val NEGATIVE_CACHE_THUMB_TTL_MS = 5 * 60 * 1000L
    private const val NEGATIVE_CACHE_LOCAL_TTL_MS = 30 * 1000L

    private val helperScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = ConcurrentHashMap<String, Deferred<Bitmap?>>()
    private val negativeCacheExpiry = ConcurrentHashMap<String, Long>()

    suspend fun getThumbnailBitmap(item: VaultMediaItem): Bitmap? = withContext(Dispatchers.IO) {
        if (item.thumbnailFileId <= 0 && item.fileId <= 0) return@withContext null

        // 1. Check in-memory cache first
        val cached = (if (item.thumbnailFileId > 0) MediaGridAdapter.bitmapCache.get(item.thumbnailFileId) else null)
            ?: (if (item.fileId > 0) MediaGridAdapter.bitmapCache.get(item.fileId) else null)
        if (cached != null) return@withContext cached

        // Deduplicate concurrent fetches for the same track so callers don't stampede TDLib
        val key = "${item.thumbnailFileId}_${item.fileId}"
        inFlight[key]?.let { return@withContext it.await() }

        val task = helperScope.async {
            try {
                fetchThumbnailInternal(item)
            } finally {
                inFlight.remove(key)
            }
        }
        val raced = inFlight.putIfAbsent(key, task)
        if (raced != null) {
            task.cancel()
            return@withContext raced.await()
        }
        task.await()
    }

    private suspend fun fetchThumbnailInternal(item: VaultMediaItem): Bitmap? {
        val now = System.currentTimeMillis()

        // 2. Try TDLib Telegram album cover thumbnail if available (lightweight, few KB)
        if (item.thumbnailFileId > 0) {
            val thumbKey = "thumb_${item.thumbnailFileId}"
            val expiresAt = negativeCacheExpiry[thumbKey] ?: 0L
            if (now >= expiresAt) {
                try {
                    val tdFile = TelegramClient.downloadFileAndWait(item.thumbnailFileId, priority = 16, timeoutMs = 6000L)
                    if (tdFile != null && tdFile.local.path.isNotBlank() && File(tdFile.local.path).exists()) {
                        val decoded = ImageUtils.decodeOrientedBitmap(tdFile.local.path, maxDimension = 512)
                        if (decoded != null) {
                            negativeCacheExpiry.remove(thumbKey)
                            MediaGridAdapter.bitmapCache.put(item.thumbnailFileId, decoded)
                            if (item.fileId > 0) MediaGridAdapter.bitmapCache.put(item.fileId, decoded)
                            return decoded
                        }
                    }
                    negativeCacheExpiry[thumbKey] = now + NEGATIVE_CACHE_THUMB_TTL_MS
                } catch (_: Throwable) {
                    negativeCacheExpiry[thumbKey] = now + NEGATIVE_CACHE_THUMB_TTL_MS
                }
            }
        }

        // 3. Local-only fallback: extract embedded album art ONLY if the audio file is already downloaded on disk.
        // Never open a streaming proxy HTTP request from thumbnail loading, because that cancels active playback
        // and floods TDLib with large DownloadFile requests while scrolling audio lists or queues.
        if (item.fileId > 0) {
            val localKey = "local_${item.fileId}"
            val expiresAt = negativeCacheExpiry[localKey] ?: 0L
            if (now >= expiresAt) {
                val retriever = MediaMetadataRetriever()
                try {
                    val tdFile: TdApi.File? = TelegramClient.sendRequest(TdApi.GetFile(item.fileId))
                    val localPath = tdFile?.local?.path
                    if (tdFile?.local?.isDownloadingCompleted == true && !localPath.isNullOrBlank() && File(localPath).exists()) {
                        retriever.setDataSource(localPath)
                        val pictureBytes = retriever.embeddedPicture
                        if (pictureBytes != null && pictureBytes.isNotEmpty()) {
                            val bmp = BitmapFactory.decodeByteArray(pictureBytes, 0, pictureBytes.size)
                            if (bmp != null) {
                                negativeCacheExpiry.remove(localKey)
                                MediaGridAdapter.bitmapCache.put(item.fileId, bmp)
                                if (item.thumbnailFileId > 0) MediaGridAdapter.bitmapCache.put(item.thumbnailFileId, bmp)
                                return bmp
                            }
                        }
                        negativeCacheExpiry[localKey] = now + NEGATIVE_CACHE_THUMB_TTL_MS
                    } else {
                        negativeCacheExpiry[localKey] = now + NEGATIVE_CACHE_LOCAL_TTL_MS
                    }
                } catch (_: Throwable) {
                    negativeCacheExpiry[localKey] = now + NEGATIVE_CACHE_LOCAL_TTL_MS
                } finally {
                    runCatching { retriever.release() }
                }
            }
        }

        return null
    }
}

package com.hyperdm.app.downloads

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Hard ceiling for the in-memory thumbnail cache. */
private const val MAX_CACHE_BYTES = 16 * 1024 * 1024

/** Longest edge of a cached thumbnail, in pixels. */
private const val THUMBNAIL_MAX_EDGE_PX = 128

/** Frame position used for video posters: one second in, which is rarely a black lead-in. */
private const val VIDEO_FRAME_TIME_US = 1_000_000L

private val VIDEO_EXTENSIONS = setOf(
    "mp4", "m4v", "mkv", "webm", "mov", "avi", "3gp", "ts", "flv", "wmv", "mpeg", "mpg",
)

private val IMAGE_EXTENSIONS = setOf(
    "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif",
)

/**
 * Process-wide, size-bounded cache of download thumbnails.
 *
 * Bounded by bytes rather than entry count so a handful of large posters cannot push the app
 * over its heap budget. Entries are evicted least-recently-used first; nothing here is
 * persisted, so a cold start simply re-decodes.
 */
internal object DownloadThumbnailCache {

    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /** Returns the cached thumbnail for [key], or null when it has not been decoded yet. */
    fun get(key: String): Bitmap? = cache.get(key)

    /** Stores [bitmap] under [key], evicting older entries as needed. */
    fun put(key: String, bitmap: Bitmap) {
        cache.put(key, bitmap)
    }

    /** Drops every entry. Call when the download list is cleared. */
    fun clear() {
        cache.evictAll()
    }
}

/** Cache key for a download's source path or content Uri. */
internal fun cacheKey(pathOrUri: String): String = pathOrUri

/**
 * Decodes a thumbnail for a completed local download, or returns null when the file is not a
 * supported image/video or cannot be read.
 *
 * Always runs on [Dispatchers.IO]; the caller never touches the disk on the main thread.
 */
internal suspend fun loadDownloadThumbnail(
    context: Context,
    pathOrUri: String,
    fileName: String,
): Bitmap? = withContext(Dispatchers.IO) {
    val key = cacheKey(pathOrUri)
    DownloadThumbnailCache.get(key)?.let { return@withContext it }

    val bitmap = try {
        when (thumbnailKindFor(fileName, pathOrUri)) {
            ThumbnailKind.VIDEO -> decodeVideoFrame(context, pathOrUri)
            ThumbnailKind.IMAGE -> decodeImage(context, pathOrUri)
            ThumbnailKind.UNSUPPORTED -> null
        }
    } catch (e: CancellationException) {
        // Never swallow cancellation: the caller's scope is going away, not the file.
        throw e
    } catch (e: Exception) {
        // Unreadable file, revoked Uri or a decoder failure: no poster is a valid outcome.
        null
    } catch (e: OutOfMemoryError) {
        // A poster is never worth crashing the process for.
        null
    }

    if (bitmap == null) return@withContext null

    DownloadThumbnailCache.put(key, bitmap)
    bitmap
}

/**
 * Remembers the thumbnail for a download row.
 *
 * Returns null while the download is still running, when no path is known yet, or when the file
 * has no decodable poster - callers should fall back to a file-type tile in that case.
 */
@Composable
internal fun rememberDownloadThumbnail(
    pathOrUri: String?,
    fileName: String,
    completed: Boolean,
): Bitmap? {
    val appContext = LocalContext.current.applicationContext
    if (!completed || pathOrUri.isNullOrBlank()) return null

    val cached = remember(pathOrUri) { DownloadThumbnailCache.get(cacheKey(pathOrUri)) }
    val thumbnail by produceState<Bitmap?>(initialValue = cached, pathOrUri, fileName) {
        value = loadDownloadThumbnail(appContext, pathOrUri, fileName)
    }
    return thumbnail
}

private enum class ThumbnailKind { VIDEO, IMAGE, UNSUPPORTED }

private fun thumbnailKindFor(fileName: String, pathOrUri: String): ThumbnailKind {
    val extension = extensionOf(fileName).ifEmpty { extensionOf(pathOrUri) }
    return when (extension) {
        in VIDEO_EXTENSIONS -> ThumbnailKind.VIDEO
        in IMAGE_EXTENSIONS -> ThumbnailKind.IMAGE
        else -> ThumbnailKind.UNSUPPORTED
    }
}

private fun extensionOf(value: String): String {
    val withoutQuery = value.substringBefore('?').substringBefore('#')
    val name = withoutQuery.substringAfterLast('/')
    val dot = name.lastIndexOf('.')
    if (dot <= 0 || dot == name.lastIndex) return ""
    return name.substring(dot + 1).lowercase()
}

private fun isContentUri(pathOrUri: String): Boolean =
    pathOrUri.startsWith("content://", ignoreCase = true)

private fun decodeImage(context: Context, pathOrUri: String): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    if (isContentUri(pathOrUri)) {
        val uri = Uri.parse(pathOrUri)
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    } else {
        BitmapFactory.decodeFile(pathOrUri, bounds)
    }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    val options = BitmapFactory.Options().apply {
        inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight)
        inPreferredConfig = Bitmap.Config.RGB_565
    }
    val decoded = if (isContentUri(pathOrUri)) {
        val uri = Uri.parse(pathOrUri)
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    } else {
        BitmapFactory.decodeFile(pathOrUri, options)
    } ?: return null

    return scaleToThumbnail(decoded)
}

private fun decodeVideoFrame(context: Context, pathOrUri: String): Bitmap? {
    val retriever = MediaMetadataRetriever()
    return try {
        if (isContentUri(pathOrUri)) {
            retriever.setDataSource(context, Uri.parse(pathOrUri))
        } else {
            retriever.setDataSource(pathOrUri)
        }
        val frame = retriever.getFrameAtTime(VIDEO_FRAME_TIME_US, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            ?: retriever.frameAtTime
            ?: return null
        scaleToThumbnail(frame)
    } catch (e: CancellationException) {
        // Never swallow cancellation: the caller's scope is going away, not the file.
        throw e
    } catch (e: Exception) {
        // Corrupt container, unsupported codec or a revoked Uri: no poster is a valid outcome.
        null
    } catch (e: OutOfMemoryError) {
        // A poster is never worth crashing the process for.
        null
    } finally {
        runCatching { retriever.release() }
    }
}

/** Power-of-two subsample factor that keeps the longest edge at or above the target size. */
private fun sampleSizeFor(width: Int, height: Int): Int {
    var sample = 1
    var longest = maxOf(width, height)
    while (longest / 2 >= THUMBNAIL_MAX_EDGE_PX) {
        longest /= 2
        sample *= 2
    }
    return sample
}

private fun scaleToThumbnail(source: Bitmap): Bitmap {
    val longest = maxOf(source.width, source.height)
    if (longest <= THUMBNAIL_MAX_EDGE_PX) return source

    val scale = THUMBNAIL_MAX_EDGE_PX.toFloat() / longest
    val width = (source.width * scale).toInt().coerceAtLeast(1)
    val height = (source.height * scale).toInt().coerceAtLeast(1)
    val scaled = Bitmap.createScaledBitmap(source, width, height, true)
    if (scaled !== source) source.recycle()
    return scaled
}

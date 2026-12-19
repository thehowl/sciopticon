package org.siloserver.silo.linux.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.jetbrains.skia.Image as SkiaImage
import org.siloserver.silo.model.catalog.ArtworkRef
import org.siloserver.silo.network.SiloOkHttp
import java.util.concurrent.TimeUnit

object ImageCache {
    private val client = SiloOkHttp.imageClient.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
    private const val MAX_BYTES = 12L * 1024 * 1024
    private const val MAX_PIXELS = 24L * 1024 * 1024
    private val io = Dispatchers.IO.limitedParallelism(4)
    private val cache = LinkedHashMap<String, ImageBitmap>(64, 0.75f, true)
    private val failed = LinkedHashMap<String, Long>()
    private val inFlight = HashMap<String, CompletableDeferred<ImageBitmap?>>()
    private var pixels = 0L

    @Synchronized fun cached(url: String): ImageBitmap? = cache[url]

    @Synchronized fun hasFailed(url: String): Boolean {
        val time = failed[url] ?: return false
        return System.nanoTime() - time < TimeUnit.SECONDS.toNanos(30)
    }

    // Skia keeps decoded images outside the managed heap. Bound the total
    // pixel count as well as the number of entries when browsing large grids.
    @Synchronized private fun record(url: String, result: ImageBitmap?) {
        inFlight.remove(url)
        if (result == null) {
            failed[url] = System.nanoTime()
            if (failed.size > 128) failed.remove(failed.keys.first())
            return
        }
        failed.remove(url)
        cache[url] = result
        pixels += result.width.toLong() * result.height
        while (pixels > MAX_PIXELS || cache.size > 256) {
            val oldest = cache.remove(cache.keys.first()) ?: break
            pixels -= oldest.width.toLong() * oldest.height
        }
    }

    suspend fun load(url: String): ImageBitmap? = withContext(io) {
        // A card and its preview can ask for the same URL in one frame.
        // Waiters suspend without occupying one of the four download slots.
        val result = CompletableDeferred<ImageBitmap?>()
        val pending = synchronized(this@ImageCache) {
            cache[url]?.let { return@withContext it }
            if (hasFailed(url)) return@withContext null
            inFlight.putIfAbsent(url, result)
        }
        if (pending != null) return@withContext pending.await()

        // Finish the blocking download and publish it even if focus has moved.
        val image = runCatching {
            val request = Request.Builder().url(url).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body ?: return@use null
                if (body.contentLength() > MAX_BYTES || body.source().request(MAX_BYTES + 1)) return@use null
                SkiaImage.makeFromEncoded(body.bytes()).use { encoded ->
                    if (encoded.width.toLong() * encoded.height in 1..MAX_PIXELS) encoded.toComposeImageBitmap() else null
                }
            }
        }.getOrNull()
        record(url, image)
        result.complete(image)
        image
    }
}

internal fun String?.artworkRef(thumbhash: String? = null) =
    this?.takeIf { it.isNotBlank() }?.let { ArtworkRef(it, thumbhash) }

/** Leave the text title visible until its own transparent logo is ready. */
@Composable
internal fun titleLogo(url: String?, dwellMillis: Long = 0): ImageBitmap? {
    val logo = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return key(logo) {
        produceState(initialValue = ImageCache.cached(logo)) {
            if (value == null) {
                delay(dwellMillis)
                value = ImageCache.load(logo)
            }
        }.value
    }
}

@Composable
fun RemoteImage(
    url: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    placeholderTint: Color = TvColors.SurfaceElevated,
    fallbackLabel: String? = null,
    thumbhash: String? = null,
    previewUrl: String? = null,
    fallback: (@Composable () -> Unit)? = null,
) {
    val cleaned = url?.trim()?.takeIf { it.isNotEmpty() }
    // Reset immediately when a focus change reuses the same image slot.
    val bitmap by key(cleaned) {
        produceState(initialValue = cleaned?.let { ImageCache.cached(it) }) {
            if (cleaned != null && value == null) value = ImageCache.load(cleaned)
        }
    }
    Box(
        modifier = modifier.background(
            Brush.linearGradient(
                listOf(placeholderTint, TvColors.SurfaceVariant, placeholderTint.copy(alpha = 0.7f))
            )
        ),
        contentAlignment = Alignment.Center,
    ) {
        val hash = thumbhash?.takeIf { bitmap == null && cleaned != null && it.length in 8..128 }
        val image = bitmap ?: previewUrl?.let(ImageCache::cached) ?: hash?.let {
            key(it) {
                produceState(initialValue = ThumbHash.cached(it)) {
                    if (value == null) value = ThumbHash.load(it)
                }.value
            }
        }
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = contentScale,
                modifier = Modifier.matchParentSize(),
            )
        } else if (fallback != null) {
            fallback()
        } else if (!fallbackLabel.isNullOrBlank()) {
            Text(
                fallbackLabel,
                modifier = Modifier.padding(12.dp),
                color = TvColors.SecondaryText,
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

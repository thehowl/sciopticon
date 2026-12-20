package org.siloserver.silo.linux.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.jetbrains.skia.Image
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.playback.DesktopPlaybackSession
import org.siloserver.silo.linux.ui.RemoteImage
import org.siloserver.silo.model.catalog.FileVersion
import org.siloserver.silo.model.catalog.VersionChapter
import org.siloserver.silo.network.SiloOkHttp
import org.siloserver.silo.playback.VideoPart
import org.siloserver.silo.playback.trickplay.TrickplayManifest
import org.siloserver.silo.playback.trickplay.TrickplayPreviews
import org.siloserver.silo.playback.trickplay.TrickplaySheet
import org.siloserver.silo.playback.trickplay.TrickplaySheetSource
import org.siloserver.silo.playback.trickplay.TrickplayTarget
import org.siloserver.silo.playback.trickplay.TrickplayTile
import org.siloserver.silo.playback.trickplay.TrickplayTileDecoder
import java.io.IOException
import kotlin.math.roundToInt

// The sheet URL is already signed. Never pass the playback or account headers.
private object PreviewSheets : TrickplaySheetSource {
    private val http = SiloOkHttp.imageClient
    private const val maxBytes = 16L * 1024 * 1024

    override suspend fun sheet(url: String): TrickplaySheet = withContext(Dispatchers.IO) {
        try {
            http.newCall(Request.Builder().url(url).build()).execute().use { response ->
                val body = response.body
                when {
                    response.code in listOf(401, 403, 404, 410) -> TrickplaySheet.Refused
                    !response.isSuccessful || body == null || body.contentLength() > maxBytes ||
                        body.source().request(maxBytes + 1) -> TrickplaySheet.Failed
                    else -> TrickplaySheet.Loaded(body.bytes())
                }
            }
        } catch (_: IOException) {
            TrickplaySheet.Failed
        } catch (_: IllegalArgumentException) {
            TrickplaySheet.Failed
        }
    }
}

internal data class PreviewTile(val image: ImageBitmap, val origin: IntOffset, val size: IntSize)

// Reuse one decoded sheet while moving across its tiles. The shared player
// owns the bounded cache of encoded sheets and discards late results.
private class Tiles : TrickplayTileDecoder<PreviewTile> {
    private val worker = Dispatchers.Default.limitedParallelism(1)
    private var bytes: ByteArray? = null
    private var bitmap: ImageBitmap? = null

    override suspend fun decode(sheet: ByteArray, tile: TrickplayTile, manifest: TrickplayManifest): PreviewTile? =
        withContext(worker) {
            if (sheet !== bytes) {
                bytes = sheet
                bitmap = runCatching {
                    Image.makeFromEncoded(sheet).use {
                        if (it.width.toLong() * it.height in 1..16L * 1024 * 1024) it.toComposeImageBitmap() else null
                    }
                }.getOrNull()
            }
            val image = bitmap ?: return@withContext null
            val scale = image.width.toDouble() / (manifest.columns * manifest.thumbnailWidth)
            val x = (tile.x * scale).toInt()
            val y = (tile.y * scale).toInt()
            val width = ((tile.x + tile.width) * scale).toInt().coerceAtMost(image.width) - x
            val height = ((tile.y + tile.height) * scale).toInt().coerceAtMost(image.height) - y
            if (width <= 0 || height <= 0) return@withContext null
            PreviewTile(image, IntOffset(x, y), IntSize(width, height))
        }
}

@Composable
internal fun rememberPreviews(app: SiloAppState, session: DesktopPlaybackSession, file: FileVersion?): TrickplayPreviews<PreviewTile>? {
    if (session.audio != null || file == null || !file.trickplayAvailable) return null
    val scope = rememberCoroutineScope()
    val previews = remember(session.contentId, file.fileId) {
        TrickplayPreviews(app.trickplay, PreviewSheets, Tiles(), scope, System::currentTimeMillis)
    }
    DisposableEffect(previews) {
        previews.bind(TrickplayTarget(session.contentId, file.fileId))
        onDispose { previews.bind(null) }
    }
    return previews
}

@Composable
private fun PreviewImage(tile: PreviewTile, modifier: Modifier) {
    Canvas(modifier) {
        drawImage(tile.image, tile.origin, tile.size, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
    }
}

@Composable
internal fun ChapterPreview(number: Int, chapter: VersionChapter, previews: TrickplayPreviews<PreviewTile>?) {
    val modifier = Modifier.size(96.dp, 54.dp).clip(RoundedCornerShape(6.dp))
    val tile = if (chapter.thumbnailUrl.isNullOrBlank() && previews != null) {
        key(previews, chapter.startSeconds) {
            produceState<PreviewTile?>(null) { value = previews.thumbnailAt(chapter.startSeconds) }.value
        }
    } else null
    if (tile != null) PreviewImage(tile, modifier)
    else RemoteImage(chapter.thumbnailUrl, modifier, fallbackLabel = number.toString().padStart(2, '0'),
        thumbhash = chapter.thumbnailThumbhash)
}

@Composable
internal fun SeekPreview(
    app: SiloAppState,
    previews: TrickplayPreviews<PreviewTile>,
    part: VideoPart?,
    positionMs: Long?,
    durationMs: Long,
    modifier: Modifier,
) {
    // The sheet belongs to one file. Its position and clock belong to the whole title.
    val fileMs = positionMs?.let { part?.localMs(it) ?: it }
    SideEffect { previews.show(fileMs?.div(1000.0)) }
    val frame by previews.thumbnail.collectAsState()
    val tile = frame ?: return
    if (positionMs == null) return
    LaunchedEffect(Unit) { app.trace("seek-thumbnail") }
    val progress = if (durationMs > 0) positionMs.toFloat() / durationMs else .5f
    Column(
        modifier.layout { measurable, constraints ->
            val card = measurable.measure(constraints)
            val width = constraints.maxWidth
            val inset = PlayheadRadius.toPx()
            val center = inset + (width - 2 * inset) * progress
            layout(width, card.height) {
                card.place((center - card.width / 2f).roundToInt().coerceIn(0, width - card.width), 0)
            }
        }.clip(RoundedCornerShape(10.dp)).background(Color.Black).padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PreviewImage(tile, Modifier.size(224.dp, 126.dp).clip(RoundedCornerShape(6.dp)))
        Text(formatPlayerTime(positionMs), Modifier.padding(top = 4.dp),
            color = Color.White, style = MaterialTheme.typography.labelLarge)
    }
}

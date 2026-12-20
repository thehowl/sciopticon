package org.siloserver.silo.linux.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.siloserver.silo.linux.app.LocalCards
import org.siloserver.silo.linux.app.LocalStrings
import org.siloserver.silo.linux.ui.overlays.CardOverlayVariant
import org.siloserver.silo.linux.ui.overlays.CardOverlays
import org.siloserver.silo.overlays.OverlayData
import org.siloserver.silo.overlays.CardWatchStatus
import org.siloserver.silo.overlays.EDGE_INSET
import org.siloserver.silo.overlays.POSTER_REFERENCE_WIDTH
import org.siloserver.silo.overlays.WATCH_STATUS_SIZE
import org.siloserver.silo.linux.input.LocalTvInputRegistry
import org.siloserver.silo.linux.input.RegisterTimedTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.model.catalog.ArtworkRef
import org.siloserver.silo.model.catalog.isAudiobookItemType
import org.siloserver.silo.model.catalog.isTvItemType
import org.siloserver.silo.model.catalog.personInitials
import java.io.IOException
import java.util.concurrent.TimeUnit

@Composable
fun SciopticonLogo(modifier: Modifier = Modifier, dimmed: Boolean = false) {
    Image(
        painterResource("wordmark.png"), "Sciopticon",
        modifier.size(126.dp, 42.dp),
        alpha = if (dimmed) 0.72f else 1f,
    )
}

@Composable
fun TvPillButton(
    label: String,
    focused: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    enabled: Boolean = true,
    destructive: Boolean = false,
    compact: Boolean = false,
) {
    val background = when {
        focused -> TvColors.FocusedContainer
        selected -> TvColors.SelectedContainer
        else -> Color.Transparent
    }
    val content = when {
        focused -> TvColors.FocusedContent
        destructive -> TvColors.Error
        enabled -> TvColors.OnSurface
        else -> TvColors.TertiaryText
    }
    Box(
        modifier = modifier
            .clip(TvPillShape)
            .background(background)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = if (compact) 14.dp else 18.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = content,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
        )
    }
}

@Composable
fun TvActionButton(
    label: String,
    focused: Boolean,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    icon: (@Composable (Color) -> Unit)? = null,
    progress: Float? = null,
    onClick: () -> Unit,
) {
    val scale by animateFloatAsState(if (focused) 1.04f else 1f, label = "actionScale")
    val background = when {
        focused -> TvColors.FocusedContainer
        primary -> TvColors.OnSurface.copy(alpha = 0.26f)
        else -> TvColors.SelectedContainer
    }
    val content = when {
        focused -> TvColors.FocusedContent
        enabled -> TvColors.OnSurface
        else -> TvColors.TertiaryText
    }
    Box(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(TvPillShape)
            .background(background)
            .then(if (progress == null) Modifier else Modifier.drawBehind {
                val shade = if (focused) Color.Black.copy(alpha = .23f) else Color.White.copy(alpha = .20f)
                val width = size.width * progress
                val left = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
                drawRect(shade, topLeft = Offset(left, 0f), size = size.copy(width = width))
            })
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) Color.White else TvColors.Outline,
                shape = TvPillShape,
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = if (label.isEmpty()) 12.dp else 26.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            icon?.invoke(content)
            if (label.isNotEmpty()) {
                PromptText(label, color = content, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
    }
}

// Match the soft blue, orange and red lighting of Silo's default artwork.
// Retain the title or episode code so adjacent missing covers are distinct.
@Composable
private fun MissingArtwork(label: String, mark: MediaGlyph? = null) {
    Column(
        Modifier.fillMaxSize().drawWithCache {
            val side = size.maxDimension.coerceAtLeast(1f)
            fun glow(color: Color, center: Offset, radius: Float) =
                Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), center, radius * side)
            val blue = glow(Color(0x2D0034FB), Offset.Zero, .75f)
            val orange = glow(Color(0x25FD7403), Offset(size.width, size.height), .6f)
            val red = glow(Color(0x1DF50B4F), Offset(size.width * .7f, size.height * .3f), .5f)
            onDrawBehind {
                drawRect(Color(0xFF16171C))
                drawRect(blue)
                drawRect(orange)
                drawRect(red)
            }
        }.padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        if (mark != null) MediaIcon(mark, Color.White.copy(alpha = .38f), Modifier.size(36.dp), fill = 0f)
        if (label.isNotBlank()) Text(label, color = TvColors.OnSurface, textAlign = TextAlign.Center,
            style = if (mark != null) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
            maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

// Inset the bar so the focus border can't cover it on bright artwork.
@Composable
private fun BoxScope.WatchProgressBar(fraction: Float?) {
    val fill = fraction?.takeIf { it > 0f }?.coerceAtMost(1f) ?: return
    Box(
        Modifier.align(Alignment.BottomCenter)
            .padding(start = 9.dp, end = 9.dp, bottom = 7.dp)
            .fillMaxWidth().height(6.dp)
            .progressSemantics(fill)
            .background(Color.Black.copy(alpha = .55f), TvPillShape)
            .border(1.dp, Color.Black.copy(alpha = .35f), TvPillShape)
            .padding(1.dp),
    ) {
        Spacer(Modifier.fillMaxWidth(fill).fillMaxHeight().background(Color(0xFFEDEDED), TvPillShape))
    }
}

@Composable
private fun PosterLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.background(Color.Black.copy(alpha = .8f), TvPillShape)
        .padding(horizontal = 8.dp, vertical = 3.dp),
        color = Color.White, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

private fun watchIndicator(status: CardWatchStatus, unit: Dp): (@Composable () -> Unit)? {
    if (status == CardWatchStatus.None) return null
    return { WatchStatus(status, unit) }
}

@Composable
private fun WatchStatus(status: CardWatchStatus, unit: Dp) {
    val diameter = (unit * WATCH_STATUS_SIZE.toFloat()).coerceAtLeast(21.dp)
    val watched = status == CardWatchStatus.Watched
    val background = if (watched) Color(0xFF00BC7D) else TvColors.Scrim
    Box(
        Modifier.padding(unit * EDGE_INSET.toFloat())
            .widthIn(min = diameter).height(diameter)
            .background(background, TvPillShape).border(1.dp, Color.White.copy(alpha = .3f), TvPillShape),
        contentAlignment = Alignment.Center,
    ) {
        if (status is CardWatchStatus.EpisodesLeft) {
            Text(status.count.toString(), modifier = Modifier.padding(horizontal = 6.dp),
                color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, lineHeight = 15.sp, maxLines = 1)
        } else MediaIcon(MediaGlyph.Check, Color.White, Modifier.size(diameter * .66f), "Watched")
    }
}

@Composable
private fun rowWidth(wide: Boolean) = (if (wide) 276.dp else 164.dp) * LocalCards.current.posterSize.posterScale

/** Match the neighboring artwork without suggesting another playable title. */
@Composable
internal fun ExploreAllCard(wide: Boolean, book: Boolean, focused: Boolean, onClick: () -> Unit) {
    val ratio = when {
        wide -> 16f / 9f
        book -> 1f
        else -> 2f / 3f
    }
    val scale by animateFloatAsState(if (!focused) 1f else if (wide) 1.055f else 1.065f, label = "exploreScale")
    Column(
        Modifier.width(rowWidth(wide)).aspectRatio(ratio)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(TvCardShape).background(if (focused) TvColors.SelectedContainer else TvColors.SubtleSurface)
            .border(if (focused) 3.dp else 1.dp, if (focused) Color.White else TvColors.Outline, TvCardShape)
            .clickable(onClick = onClick).padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
    ) {
        MediaIcon(MediaGlyph.ArrowForward, Color.White, Modifier.size(44.dp)
            .background(Color.White.copy(alpha = if (focused) .24f else .14f), TvPillShape).padding(10.dp), fill = 0f)
        Text(LocalStrings.current["rows_exploreAll"], color = TvColors.OnSurface, textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun PosterCard(
    title: String,
    image: ArtworkRef?,
    focused: Boolean,
    modifier: Modifier = Modifier,
    caption: String? = null,
    progress: Float? = null,
    badges: List<String> = emptyList(),
    airTime: String? = null,
    status: CardWatchStatus = CardWatchStatus.None,
    overlays: OverlayData? = null,
    width: Dp = rowWidth(wide = false),
    fallbackLabel: String = title,
    mediaType: String? = null,
    onClick: () -> Unit = {},
) {
    val book = isAudiobookItemType(mediaType)
    val scale by animateFloatAsState(if (focused) 1.065f else 1f, label = "posterScale")
    Column(
        modifier = modifier
            .width(width)
            .graphicsLayer { scaleX = scale; scaleY = scale; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0.5f) }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(if (book) 1f else 2f / 3f)
                .clip(TvCardShape)
                .background(TvColors.SurfaceElevated)
                .border(
                    width = if (focused) 3.dp else 1.dp,
                    color = if (focused) Color.White else TvColors.Outline.copy(alpha = 0.22f),
                    shape = TvCardShape,
                ),
        ) {
            RemoteImage(
                url = image?.url,
                thumbhash = image?.thumbhash,
                contentScale = if (book) ContentScale.Fit else ContentScale.Crop,
                modifier = Modifier.fillMaxSize().padding(if (book) 3.dp else 0.dp),
            ) {
                if (mediaType == "person") MissingArtwork(personInitials(title))
                else MissingArtwork(fallbackLabel, when {
                    isTvItemType(mediaType) -> MediaGlyph.Tv
                    book -> MediaGlyph.Headphones
                    mediaType == "movie" -> MediaGlyph.Film
                    else -> MediaGlyph.Stack
                })
            }
            val indicator = watchIndicator(status, width / POSTER_REFERENCE_WIDTH.toFloat())
            CardOverlays(overlays, modifier = Modifier.padding(top = 24.dp * badges.size),
                hasProgressBar = progress != null && progress > 0f, indicator = indicator.takeIf { badges.isEmpty() })
            if (badges.isNotEmpty()) {
                Column(Modifier.align(Alignment.TopStart).padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    badges.forEach { PosterLabel(it) }
                }
                if (indicator != null) Box(Modifier.align(Alignment.TopEnd)) { indicator() }
            }
            if (airTime != null) PosterLabel(airTime, Modifier.align(Alignment.BottomEnd).padding(8.dp))
            WatchProgressBar(progress)
        }
        Spacer(Modifier.height(7.dp))
        Text(
            text = title,
            color = if (focused) TvColors.OnSurface else TvColors.OnSurface.copy(alpha = 0.94f),
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val second = caption?.takeIf { it.isNotBlank() }
        if (second != null) {
            Text(
                text = second,
                color = TvColors.SecondaryText,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun BackdropCard(
    title: String,
    image: ArtworkRef?,
    focused: Boolean,
    modifier: Modifier = Modifier,
    caption: String? = null,
    progress: Float? = null,
    watched: Boolean = false,
    overlays: OverlayData? = null,
    unavailable: String? = null,
    width: Dp = rowWidth(wide = true),
    fallbackLabel: String = title,
    showPlayIcon: Boolean = false,
    previewUrl: String? = null,
    onClick: () -> Unit = {},
) {
    val scale by animateFloatAsState(if (focused) 1.055f else 1f, label = "backdropScale")
    Column(
        modifier = modifier
            .width(width)
            .graphicsLayer { scaleX = scale; scaleY = scale; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0.5f) }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(TvCardShape)
                .background(TvColors.SurfaceElevated)
                .border(
                    width = if (focused) 3.dp else 1.dp,
                    color = if (focused) Color.White else TvColors.Outline.copy(alpha = 0.22f),
                    shape = TvCardShape,
                ),
        ) {
            RemoteImage(image?.url, Modifier.fillMaxSize(), thumbhash = image?.thumbhash, previewUrl = previewUrl) {
                MissingArtwork(fallbackLabel)
            }
            if (showPlayIcon) {
                MediaIcon(MediaGlyph.Play, Color.White, Modifier.align(Alignment.Center)
                    .background(TvColors.Scrim, TvPillShape).padding(9.dp).size(24.dp))
            }
            if (unavailable != null) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .52f)), contentAlignment = Alignment.Center) {
                    Text(unavailable, color = Color.White, style = MaterialTheme.typography.titleMedium)
                }
            }
            CardOverlays(overlays, variant = CardOverlayVariant.Wide, bottomInset = 10.dp,
                hasProgressBar = progress != null && progress > 0f,
                indicator = if (watched) watchIndicator(CardWatchStatus.Watched, 1.dp) else null)
            WatchProgressBar(progress)
        }
        Spacer(Modifier.height(7.dp))
        Text(
            text = title,
            color = TvColors.OnSurface,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val second = caption?.takeIf { it.isNotBlank() }
        if (second != null) {
            Text(
                text = second,
                color = TvColors.SecondaryText,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun EmptyView(icon: MediaGlyph, title: String, hint: String) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 54.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
    ) {
        MediaIcon(icon, TvColors.SecondaryText, Modifier.size(56.dp), fill = 0f)
        Text(title, style = MaterialTheme.typography.headlineLarge, color = TvColors.OnSurface)
        PromptText(hint, color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyLarge,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
fun LoadingView(label: String = "Loading…") {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
            CircularProgressIndicator(color = Color.White, strokeWidth = 3.dp, modifier = Modifier.size(38.dp))
            PromptText(label, color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
fun MessagePanel(
    title: String,
    message: String? = null,
    actionLabel: String? = null,
    actionFocused: Boolean = true,
    subtitle: String? = null,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(64.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, color = TvColors.OnSurface, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        if (message != null) {
            Spacer(Modifier.height(14.dp))
            Text(
                message,
                color = TvColors.SecondaryText,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
        }
        if (subtitle != null) {
            Spacer(Modifier.height(10.dp))
            Text(subtitle, color = TvColors.TertiaryText, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        }
        if (actionLabel != null) {
            Spacer(Modifier.height(26.dp))
            TvActionButton(label = actionLabel, focused = actionFocused, onClick = {}, primary = true)
        }
    }
}

// Serialize dismissal with the next edit, even when switching fields quickly.
private val steamKeyboard = Mutex()

private suspend fun showSteamKeyboard(rect: Rect) = withContext(Dispatchers.IO) {
    fun send(uri: String) = ProcessBuilder("xdg-open", uri)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()

    // Steam's floating keyboard uses window pixels. Mode 0 dismisses on Enter.
    val url = "steam://open/keyboard?XPosition=${rect.left.toInt()}&YPosition=${rect.top.toInt()}" +
        "&Width=${rect.width.toInt()}&Height=${rect.height.toInt()}&Mode=0"
    try {
        val opening = send(url)
        try {
            awaitCancellation()
        } finally {
            // A slow desktop opener can otherwise outlive the editor.
            if (opening.isAlive) opening.destroy()
            send("steam://close/keyboard").waitFor(1, TimeUnit.SECONDS)
        }
    } catch (_: IOException) {
        // Steam + X and physical keyboards still work without xdg-open.
    }
}

@Composable
fun TvTextEntry(
    title: String,
    subTitle: String? = null,
    initial: String = "",
    masked: Boolean = false,
    revealPassword: Boolean = false,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val steam = !System.getenv("SteamGameId").isNullOrEmpty() || !System.getenv("SteamAppId").isNullOrEmpty()
    val focus = remember { FocusRequester() }
    val window = LocalWindowInfo.current
    var focused by remember { mutableStateOf(false) }
    var bounds by remember { mutableStateOf<Rect?>(null) }
    var field by remember { mutableStateOf(TextFieldValue(initial, TextRange(initial.length))) }
    val controller = LocalTvInputRegistry.current.controller
    var revealed by remember(focused, window.isWindowFocused) { mutableStateOf(false) }
    RegisterTimedTvInput(priority = 100, textEntry = true, onRelease = { action, _ ->
        if (action == TvAction.Options) revealed = false
    }) { action, held ->
        if (held != 0L) return@RegisterTimedTvInput
        when (action) {
            TvAction.Options -> if (revealPassword) revealed = true else onSubmit(field.text)
            TvAction.Select, TvAction.Menu -> onSubmit(field.text)
            TvAction.Back -> onCancel()
            else -> Unit
        }
    }

    // Leave the bottom half of the screen free for Steam's keyboard.
    Box(
        modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.84f)).padding(top = 52.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .width(780.dp)
                .clip(TvPanelShape)
                .background(TvColors.SurfaceVariant)
                .border(1.dp, TvColors.Outline, TvPanelShape)
                .padding(horizontal = 34.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, color = TvColors.OnSurface, style = MaterialTheme.typography.headlineSmall)
            if (!subTitle.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(subTitle, color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(14.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .border(if (focused) 2.dp else 1.dp, if (focused) Color.White else TvColors.Outline, RoundedCornerShape(10.dp))
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                LaunchedEffect(window.isWindowFocused) {
                    if (window.isWindowFocused && !focused) focus.requestFocus()
                }
                if (steam && System.getenv("SCIOPTICON_STEAM_KEYBOARD") != "0") {
                    LaunchedEffect(Unit) {
                        steamKeyboard.withLock {
                            // Only the first focused frame starts a request. Steam's overlay
                            // can take and return window focus during that same edit.
                            val rect = snapshotFlow { if (focused && window.isWindowFocused) bounds else null }
                                .filterNotNull().first()
                            showSteamKeyboard(rect)
                        }
                    }
                }
                BasicTextField(
                    value = field,
                    onValueChange = { next ->
                        if ('\n' !in next.text && '\r' !in next.text) field = next
                    },
                    textStyle = MaterialTheme.typography.titleLarge.copy(color = TvColors.OnSurface),
                    singleLine = true,
                    cursorBrush = SolidColor(Color.White),
                    visualTransformation = if (masked && !revealed) PasswordVisualTransformation() else VisualTransformation.None,
                    modifier = Modifier.fillMaxWidth()
                        .focusRequester(focus)
                        .onFocusChanged { focused = it.isFocused }
                        .onGloballyPositioned { bounds = it.boundsInWindow() }
                        .onPreviewKeyEvent {
                            if (it.type == KeyEventType.KeyDown && (it.key == Key.Enter || it.key == Key.NumPadEnter)) {
                                onSubmit(field.text)
                                true
                            } else false
                        },
                )
            }
            Spacer(Modifier.height(14.dp))
            PromptText(
                text = buildList {
                    if (steam && "Guide" in controller?.icons.orEmpty()) add("{Guide} + {PlayPause} Keyboard")
                    if (revealPassword && controller != null) add("Hold {Options} to show password")
                    add("{Select} Done")
                    add("{Back} Cancel")
                }.joinToString("     ·     "),
                color = TvColors.SecondaryText,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

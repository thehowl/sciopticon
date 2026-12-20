package org.siloserver.silo.linux.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.siloserver.silo.linux.app.LocalStrings
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction

internal class TvOption(
    val label: String,
    val deviceOverride: Boolean = false,
    val adjust: ((Int) -> Unit)? = null,
    val accessory: (@Composable (Color) -> Unit)? = null,
    val enabled: Boolean = true,
    val select: () -> Unit,
) {
    constructor(label: String, select: () -> Unit) : this(label, false, select = select)
}

internal inline fun <T> List<T>.nextEnabled(from: Int, step: Int, enabled: (T) -> Boolean): Int {
    var i = from + step
    while (i in indices) {
        if (enabled(this[i])) return i
        i += step
    }
    return from
}

@Composable
internal fun TvOptionList(
    title: String,
    items: List<TvOption>,
    onBack: () -> Unit,
    hint: String = "{Select} ${LocalStrings.current["detail_picker_select"]}     {Back} ${LocalStrings.current["common_back"]}",
    error: String? = null,
    busy: Boolean = false,
    busyLabel: String = "Saving…",
    focus: MutableIntState = remember { mutableIntStateOf(0) },
    adjust: ((Int) -> Unit)? = null,
    onOptions: ((Int) -> Unit)? = null,
    heading: ((Int) -> String?)? = null,
    preview: (@Composable () -> Unit)? = null,
) {
    var position by focus
    fun focusedIndex() = position.coerceIn(0, items.lastIndex.coerceAtLeast(0))
    fun activate(i: Int) {
        val item = items.getOrNull(i) ?: return
        if (busy || !item.enabled) return
        position = i
        item.select()
    }
    RegisterTvInput { action ->
        val focused = focusedIndex()
        when (action) {
            TvAction.Up -> position = items.nextEnabled(focused, -1) { it.enabled }
            TvAction.Down -> position = items.nextEnabled(focused, 1) { it.enabled }
            TvAction.Left, TvAction.Right -> if (!busy) {
                val change = items.getOrNull(focused)?.adjust ?: adjust
                change?.invoke(if (action == TvAction.Left) -1 else 1)
            }
            TvAction.Select -> activate(focused)
            TvAction.Options -> if (!busy && focused in items.indices) onOptions?.invoke(focused)
            TvAction.Back -> if (!busy) onBack()
            else -> Unit
        }
    }
    OptionPanel(title, if (busy) busyLabel else hint, error, items.map { it.label }, focusedIndex(), ::activate,
        heading, items::get, preview)
}

@Composable
internal fun OptionPanel(
    title: String,
    hint: String,
    error: String?,
    labels: List<String>,
    focused: Int,
    activate: (Int) -> Unit,
    heading: ((Int) -> String?)? = null,
    optionAt: (Int) -> TvOption? = { null },
    preview: (@Composable () -> Unit)? = null,
) {
    val scroll = rememberLazyListState()
    // Docking can move the selected row out of view without changing focus.
    val viewport by remember { derivedStateOf { scroll.layoutInfo.viewportSize } }
    LaunchedEffect(focused, labels.size, viewport) {
        val layout = scroll.layoutInfo
        val row = layout.visibleItemsInfo.firstOrNull { it.index == focused }
        if (row == null || row.offset < 0 || row.offset + row.size > layout.viewportEndOffset - layout.afterContentPadding) {
            scroll.scrollToItem((focused - 3).coerceAtLeast(0))
        }
    }
    Row(
        Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(TvColors.SurfaceElevated, TvColors.Background)))
            .padding(horizontal = 72.dp, vertical = 44.dp),
        horizontalArrangement = Arrangement.spacedBy(56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(.37f), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Text(title, color = TvColors.OnSurface, style = MaterialTheme.typography.displayMedium,
                maxLines = 4, overflow = TextOverflow.Ellipsis)
            preview?.invoke()
            PromptText(hint, color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyLarge,
                maxLines = 7, overflow = TextOverflow.Ellipsis)
            error?.let { Text(it, color = TvColors.Error, maxLines = 5, overflow = TextOverflow.Ellipsis) }
            if (labels.size > 10) Text("${focused + 1} / ${labels.size}",
                color = TvColors.SecondaryText, style = MaterialTheme.typography.labelLarge)
        }
        LazyColumn(Modifier.weight(.63f), state = scroll, contentPadding = PaddingValues(vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)) {
            itemsIndexed(labels) { i, label ->
                val option = optionAt(i)
                val enabled = option?.enabled != false
                val active = enabled && i == focused
                // Keep the heading in the same scroll item, outside the focus order.
                heading?.invoke(i)?.let {
                    Text(it, Modifier.padding(start = 4.dp, top = if (i == 0) 0.dp else 12.dp, bottom = 9.dp),
                        color = TvColors.SecondaryText, style = MaterialTheme.typography.labelLarge)
                }
                Row(
                    Modifier.fillMaxWidth().clip(TvCardShape)
                        .background(if (active) TvColors.FocusedContainer else TvColors.SubtleSurface)
                        .clickable(enabled = enabled) { activate(i) }.padding(horizontal = 22.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val parts = label.split("    ·    ", limit = 2)
                    val color = when {
                        active -> TvColors.FocusedContent
                        enabled -> TvColors.OnSurface
                        else -> TvColors.TertiaryText
                    }
                    Text(parts.first(), Modifier.weight(1f), color = color, style = MaterialTheme.typography.titleMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    option?.accessory?.invoke(color)
                    if (option?.deviceOverride == true) {
                        Text(LocalStrings.current["settings_subtitles_thisDeviceOnly"], Modifier.clip(RoundedCornerShape(5.dp))
                            .background(color.copy(alpha = .12f)).padding(horizontal = 8.dp, vertical = 2.dp),
                            color = color, style = MaterialTheme.typography.labelSmall)
                    }
                    if (parts.size == 2) {
                        // Keep the swatches in place when the selected color name changes.
                        val space = if (option?.accessory != null) 112.dp else 0.dp
                        Text(parts.last(), Modifier.widthIn(min = space, max = 300.dp).padding(start = 16.dp),
                            color = if (active || !enabled) color else TvColors.SecondaryText,
                            style = MaterialTheme.typography.bodyMedium, textAlign = androidx.compose.ui.text.style.TextAlign.End,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

package org.siloserver.silo.linux.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction

internal class TvOption(val label: String, val select: () -> Unit)

@Composable
internal fun TvOptionList(
    title: String,
    items: List<TvOption>,
    onBack: () -> Unit,
    hint: String = "{Select} Select     {Back} Back",
    error: String? = null,
    busy: Boolean = false,
    busyLabel: String = "Saving…",
) {
    var position by remember { mutableStateOf(0) }
    val focused = position.coerceIn(0, items.lastIndex.coerceAtLeast(0))
    val scroll = rememberLazyListState()
    LaunchedEffect(focused, items.size) {
        if (focused >= 0) scroll.scrollToItem((focused - 2).coerceAtLeast(0))
    }
    fun activate(i: Int) {
        if (busy) return
        position = i
        items.getOrNull(i)?.select?.invoke()
    }
    RegisterTvInput { action ->
        when (action) {
            TvAction.Up -> position = (focused - 1).coerceAtLeast(0)
            TvAction.Down -> position = (focused + 1).coerceAtMost(items.lastIndex)
            TvAction.Select -> activate(focused)
            TvAction.Back -> if (!busy) onBack()
            else -> Unit
        }
    }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 120.dp, vertical = 42.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(title, color = TvColors.OnSurface, style = MaterialTheme.typography.displaySmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        PromptText(if (busy) busyLabel else hint, color = TvColors.SecondaryText,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        error?.let { Text(it, color = TvColors.Error, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        LazyColumn(state = scroll, contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            itemsIndexed(items) { i, item ->
                TvPillButton(item.label, i == focused, { activate(i) }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

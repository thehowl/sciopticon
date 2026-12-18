package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.RemoteImage
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.model.profile.AvatarCategory
import org.siloserver.silo.model.profile.AvatarPreset
import org.siloserver.silo.model.profile.farmAvatarPath
import org.siloserver.silo.network.getOrNull

@Composable
internal fun ProfilePicture(
    app: SiloAppState, name: String, avatar: String?, url: String?, size: TextUnit, modifier: Modifier,
) {
    val ref = avatar?.trim().orEmpty()
    val image = when {
        ref.startsWith("preset:") -> farmAvatarPath(ref.removePrefix("preset:"))
        !url.isNullOrBlank() -> url.trim()
        ref.startsWith("upload:") -> null
        else -> ref.takeIf { '/' in it || it.endsWith(".png") || it.endsWith(".jpg") }
    }
    val resolved = image?.let {
        if (it.startsWith("https://") || it.startsWith("http://")) it
        else app.serverRegistry.activeEntry.value?.url?.trimEnd('/')?.plus("/${it.trimStart('/')}")
    }
    val label = ref.takeIf { image == null && it.isNotBlank() && ':' !in it && '/' !in it }
        ?: name.trim().take(1).uppercase().ifBlank { "?" }
    RemoteImage(resolved, modifier.clip(CircleShape)) {
        Text(label, color = TvColors.OnSurface, fontSize = size, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

// Older servers advertise farm presets and serve the images without a catalog endpoint.
private val classicPictures = listOf(
    "Animals" to "cow hen pig sheep horse sheepdog cat duck goat donkey rabbit alpaca",
    "Farmers" to "bea otis june kit dev rosa max malik hana samir lou amina tala luis mei arun",
    "Harvest" to "corn pumpkin apple carrot",
    "Buildings" to "barn silo windmill farmhouse",
    "Machines" to "tractor harvester pickup loader",
).map { (label, names) ->
    AvatarCategory(label.lowercase(), label, names.split(' ').map {
        val id = "farm-$it"
        AvatarPreset(id, it.replaceFirstChar(Char::uppercase), requireNotNull(farmAvatarPath(id)))
    })
}

@Composable
internal fun PicturePicker(app: SiloAppState, selected: String?, cancel: () -> Unit, choose: (String) -> Unit) {
    var categories by remember { mutableStateOf(classicPictures) }
    var browsing by remember { mutableStateOf(false) }
    val preset = selected?.removePrefix("preset:")
    fun initial() = categories.indexOfFirst { group -> group.presets.any { it.id == preset } }.coerceAtLeast(0)
    var page by remember { mutableIntStateOf(initial()) }
    LaunchedEffect(Unit) {
        val catalog = app.profileApi.avatarCatalog("en").getOrNull()
        if (!catalog.isNullOrEmpty() && !browsing) {
            categories = catalog
            page = initial()
        }
        app.trace("profile-pictures:groups=${categories.size}:server=${!catalog.isNullOrEmpty()}")
    }
    val group = categories[page]
    val choices = group.presets
    val columns = 6
    var focus by remember(group) { mutableIntStateOf(choices.indexOfFirst { it.id == preset }.coerceAtLeast(0)) }
    val scroll = rememberLazyGridState()
    LaunchedEffect(group, focus) {
        scroll.scrollToItem((focus / columns - 1).coerceAtLeast(0) * columns)
    }
    RegisterTvInput { action ->
        browsing = true
        when (action) {
            TvAction.Left -> focus = (focus - 1).coerceAtLeast(0)
            TvAction.Right -> focus = (focus + 1).coerceAtMost(choices.lastIndex)
            TvAction.Up -> if (focus >= columns) focus -= columns
            TvAction.Down -> if (focus / columns < choices.lastIndex / columns) focus = (focus + columns).coerceAtMost(choices.lastIndex)
            TvAction.SeekForward -> page = (page + 1) % categories.size
            TvAction.SeekBack -> page = (page + categories.lastIndex) % categories.size
            TvAction.Select -> choose("preset:${choices[focus].id}")
            TvAction.Back -> cancel()
            else -> Unit
        }
    }
    Column(
        Modifier.fillMaxSize().background(TvColors.Background).padding(horizontal = 98.dp, vertical = 42.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Text("Profile picture", color = TvColors.OnSurface, style = MaterialTheme.typography.displaySmall)
        PromptText("{SeekBack}    ${group.label}    {SeekForward}", style = MaterialTheme.typography.titleLarge)
        LazyVerticalGrid(GridCells.Fixed(columns), Modifier.weight(1f), state = scroll,
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(choices, key = { _, picture -> picture.id }) { index, picture ->
                Box(contentAlignment = Alignment.Center) {
                    val border = when {
                        index == focus -> Color.White
                        picture.id == preset -> TvColors.SecondaryText
                        else -> Color.Transparent
                    }
                    ProfilePicture(app, picture.label, "preset:${picture.id}", null, 36.sp,
                        Modifier.size(134.dp).border(4.dp, border, CircleShape).padding(8.dp)
                            .clickable { choose("preset:${picture.id}") })
                }
            }
        }
        val picture = choices[focus]
        Text(picture.label + if (picture.id == preset) "  ·  Selected" else "", color = TvColors.OnSurface,
            style = MaterialTheme.typography.titleLarge)
        PromptText("{Select} Choose     {Back} Cancel", style = MaterialTheme.typography.bodyLarge)
    }
}
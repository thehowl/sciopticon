package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.OptionPanel
import org.siloserver.silo.model.navigation.isEbookLikeLibraryType
import org.siloserver.silo.model.section.ProfileSectionSetting
import org.siloserver.silo.viewmodel.HomeSectionsEditorViewModel

// Keep reader-only rows in their original slots when moving the TV rows.
private fun ProfileSectionSetting.visibleOnTv(types: Map<Int, String>): Boolean {
    val config = this.config ?: return true
    if (isEbookLikeLibraryType((config["media_scope"] as? JsonPrimitive)?.content)) return false
    val libraries = buildList {
        (config["filter_library_id"] as? JsonPrimitive)?.intOrNull?.let { add(it) }
        (config["generated_library_id"] as? JsonPrimitive)?.intOrNull?.let { add(it) }
        (config["filter_library_ids"] as? JsonArray)?.forEach { (it as? JsonPrimitive)?.intOrNull?.let { id -> add(id) } }
    }
    return libraries.isEmpty() || libraries.any { !isEbookLikeLibraryType(types[it]) }
}

@Composable
internal fun HomeRows(app: SiloAppState, onBack: () -> Unit) {
    val editor = remember {
        HomeSectionsEditorViewModel(app.homeLayouts, app.settings) {
            val types = app.libraries.associate { it.id to it.type }
            return@HomeSectionsEditorViewModel { row -> row.visibleOnTv(types) }
        }
    }
    DisposableEffect(editor) {
        editor.load()
        onDispose { editor.viewModelScope.cancel() }
    }
    val state by editor.state.collectAsState()
    val rows = state.rows.filterNot { it.id in state.excludedIds }
    val saving = state.pendingSaves > 0
    val labels = buildList {
        if (state.loadError != null) add("Try again")
        for (row in rows) {
            val title = row.title.ifBlank { row.defaultTitle.ifBlank { row.sectionType.replace('_', ' ') } }
            add("$title    ·    ${if (row.hidden) "Hidden" else "Visible"}")
        }
        state.separateNextUp?.let { add("Next Up    ·    ${if (it) "Separate" else "Combined"}") }
        add("Done")
    }
    var position by remember { mutableIntStateOf(0) }
    val index = position.coerceIn(0, labels.lastIndex)
    LaunchedEffect(state) {
        if (!state.isLoading && !saving) app.trace("home-editor:rows=${rows.size}:hidden=${rows.count { it.hidden }}" +
            ":separate=${state.separateNextUp}:error=${state.loadError != null || state.saveError != null}")
    }
    fun select(i: Int) {
        if (saving || state.isLoading) return
        position = i
        val row = rows.getOrNull(i)
        when {
            i == labels.lastIndex -> onBack()
            state.loadError != null -> editor.load()
            row != null -> editor.setHidden(row.id, !row.hidden)
            else -> editor.toggleNextUp()
        }
    }
    RegisterTvInput { action ->
        when (action) {
            TvAction.Back -> if (!saving) onBack()
            TvAction.Up -> position = (index - 1).coerceAtLeast(0)
            TvAction.Down -> position = (index + 1).coerceAtMost(labels.lastIndex)
            TvAction.Select -> select(index)
            TvAction.SeekBack, TvAction.SeekForward -> {
                val offset = if (action == TvAction.SeekBack) -1 else 1
                if (!saving && index in rows.indices && index + offset in rows.indices) {
                    editor.move(rows[index].id, offset)
                    position = index + offset
                }
            }
            else -> Unit
        }
    }
    val hint = when {
        state.isLoading -> "Loading Home rows…"
        saving -> "Saving…"
        state.loadError != null -> "{Select} Retry     {Back} Back"
        index in rows.indices -> "Changes follow this profile across devices.\n\n{Select} Show or hide\n{SeekBack} Move up     {SeekForward} Move down\n{Back} Done"
        index < labels.lastIndex -> "{Select} Show Next Up separately or combine it with Continue Watching."
        else -> "{Select} Done"
    }
    OptionPanel("Home rows", hint, (state.loadError ?: state.saveError)?.toDisplayString(), labels, index, ::select)
}

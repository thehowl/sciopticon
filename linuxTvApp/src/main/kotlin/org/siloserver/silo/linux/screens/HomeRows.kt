package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import org.siloserver.silo.linux.app.LocalStrings
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.OptionPanel
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.navigation.MediaMode
import org.siloserver.silo.model.navigation.isEbookLikeLibraryType
import org.siloserver.silo.model.navigation.tvMediaModeForLibraryType
import org.siloserver.silo.model.section.ProfileSectionSetting
import org.siloserver.silo.viewmodel.HomeSectionsEditorViewModel
import org.siloserver.silo.viewmodel.SectionPageEditor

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
internal fun HomeRows(app: SiloAppState, homeOnly: Boolean = false, onBack: () -> Unit) {
    val strings = LocalStrings.current
    val profile = app.activeProfile?.id
    val generation by app.mediaActions.memberships.generation.collectAsState()
    key(profile, generation) {
        val model = remember {
            HomeSectionsEditorViewModel(app.homeLayouts, app.settings) {
                val types = app.libraries.associate { it.id to it.type }
                return@HomeSectionsEditorViewModel { row -> row.visibleOnTv(types) }
            }
        }
        val pages = remember { model.pages(profile, generation) }
        DisposableEffect(pages) {
            onDispose {
                pages.cancelReads()
                model.viewModelScope.cancel()
            }
        }
        val focus = remember { mutableIntStateOf(0) }
        var selected by remember { mutableStateOf(if (homeOnly) pages.page(null) else null) }
        val editor = selected
        if (editor == null) {
            val libraries = app.libraries.filter {
                when (tvMediaModeForLibraryType(it.type)) {
                    MediaMode.Video -> true
                    MediaMode.Audio -> app.viewing.showAudio
                    else -> false
                }
            }
            val choices = buildList {
                add(TvOption(strings["topBar_home"]) { selected = pages.page(null) })
                libraries.forEach { library ->
                    add(TvOption(library.name) { selected = pages.page(library.id) })
                }
                if (app.librariesError != null) add(TvOption("Retry libraries", app::loadLibraries))
                add(TvOption(strings["common_back"], onBack))
            }
            LaunchedEffect(libraries, app.librariesLoading) {
                if (!app.librariesLoading) app.trace("row-pages:libraries=${libraries.size}")
            }
            TvOptionList(strings["settings_appearance_customizeRows"], choices, onBack,
                "Choose a page to change its rows. Changes follow this profile across devices.",
                error = app.librariesError, focus = focus,
                heading = { if (it == 1 && libraries.isNotEmpty()) "Libraries" else null })
        } else {
            var closing by remember { mutableStateOf(false) }
            LaunchedEffect(closing) {
                if (closing) {
                    // A rejected change stays on screen until the viewer acknowledges it.
                    selected = pages.finish()
                    if (homeOnly && selected == null) onBack()
                    closing = false
                }
            }
            val title = if (editor.libraryId == null) "Home rows"
                else app.libraries.find { it.id == editor.libraryId }?.name ?: "Library rows"
            RowEditor(app, title, editor, closing) { closing = true }
        }
    }
}

@Composable
private fun RowEditor(app: SiloAppState, title: String, editor: SectionPageEditor, closing: Boolean, onBack: () -> Unit) {
    val strings = LocalStrings.current
    LaunchedEffect(editor) { editor.loadIfNeeded() }
    val state by editor.state.collectAsState()
    val rows = state.rows.filterNot { it.id in state.excludedIds }
    val saving = state.pendingSaves > 0
    val labels = buildList {
        if (state.loadError != null) add(strings["common_tryAgain"])
        for (row in rows) {
            val name = strings.sectionTitle(row.title, row.titleKey, row.titleArgs)
                .ifBlank { row.defaultTitle.ifBlank { row.sectionType.replace('_', ' ') } }
            add("$name    ·    ${if (row.hidden) "Hidden" else "Visible"}")
        }
        state.separateNextUp?.let { add("${strings["home_section_nextUp"]}    ·    ${if (it) "Separate" else "Combined"}") }
        add(strings["common_done"])
    }
    var position by remember { mutableIntStateOf(0) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    fun focusedIndex(): Int {
        val row = rows.indexOfFirst { it.id == selectedId }
        return if (row >= 0) row else position.coerceIn(0, labels.lastIndex)
    }
    fun focus(i: Int) {
        position = i.coerceIn(0, labels.lastIndex)
        selectedId = rows.getOrNull(position)?.id
    }
    LaunchedEffect(state) {
        if (!state.isLoading && !saving) app.trace("home-editor:rows=${rows.size}:hidden=${rows.count { it.hidden }}" +
            ":separate=${state.separateNextUp}:error=${state.loadError != null || state.saveError != null}" +
            ":page=${editor.libraryId ?: "home"}:focus=${focusedIndex()}")
    }
    fun close() {
        if (closing) return
        if (state.saveError != null) editor.dismissSaveError()
        onBack()
    }
    fun canEdit() = !closing && !saving && !state.isLoading && editor.state.value == state
    fun select(i: Int) {
        if (!canEdit()) return
        focus(i)
        val row = rows.getOrNull(i)
        when {
            i == labels.lastIndex -> close()
            state.loadError != null -> editor.load()
            row != null -> editor.setHidden(row.id, !row.hidden)
            else -> editor.toggleNextUp()
        }
    }
    RegisterTvInput { action ->
        val index = focusedIndex()
        when (action) {
            TvAction.Back -> close()
            TvAction.Up -> focus(index - 1)
            TvAction.Down -> focus(index + 1)
            TvAction.Select -> select(index)
            TvAction.SeekBack, TvAction.SeekForward -> {
                val offset = if (action == TvAction.SeekBack) -1 else 1
                if (canEdit() && index in rows.indices && index + offset in rows.indices) {
                    focus(index)
                    editor.move(rows[index].id, offset)
                }
            }
            else -> Unit
        }
    }
    val index = focusedIndex()
    val hint = when {
        state.isLoading -> "Loading rows…"
        saving -> "Saving…"
        state.loadError != null -> "{Select} Retry     {Back} Back"
        index in rows.indices -> buildList {
            add(if (rows[index].hidden) "{Select} Show row" else "{Select} Hide row")
            if (index > 0) add("{SeekBack} Move up")
            if (index < rows.lastIndex) add("{SeekForward} Move down")
            add("{Back} Done")
        }.joinToString("\n")
        index < labels.lastIndex -> "{Select} Show Next Up separately or combine it with Continue Watching."
        rows.isEmpty() -> "There are no rows to customize on this page.\n\n{Back} Done"
        else -> "{Select} Done"
    }
    OptionPanel(title, hint, (state.loadError ?: state.saveError)?.toDisplayString(), labels, index, ::select)
}

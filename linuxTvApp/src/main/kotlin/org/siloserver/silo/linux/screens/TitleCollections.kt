package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.linux.ui.TvTextEntry
import org.siloserver.silo.model.personal.Collection
import org.siloserver.silo.model.personal.UpdateCollectionRequest
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.api.CollectionEditor

private fun Collection.editableBy(app: SiloAppState) =
    collectionType == "manual" && app.activeProfile?.id?.let { it == (creatorProfileId ?: profileId) } == true

@Composable
internal fun EditCollections(app: SiloAppState, id: String?, onDone: () -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val repo = app.collectionRepository
    var editor by remember { mutableStateOf<CollectionEditor<Collection>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf<String?>(if (id == null) "" else null) }
    var deleting by remember { mutableStateOf(false) }
    LaunchedEffect(id) {
        if (id == null) return@LaunchedEffect
        val result = repo.getCollection(id)
        if (result is ApiResult.Success) {
            editor = result.data.takeIf { it.value.editableBy(app) }
            app.trace("collection-edit:allowed=${editor != null}")
        } else error = result.displayError("Couldn't open this collection for editing.")
    }
    val entry = editor
    fun save(action: String, operation: suspend () -> ApiResult<*>) {
        if (saving) return
        saving = true
        error = null
        scope.launch {
            val result = operation()
            saving = false
            if (result is ApiResult.Success) {
                app.trace("collection-edit:$action")
                onDone()
            } else {
                deleting = false
                error = result.displayError()
            }
        }
    }
    if (deleting && entry != null) {
        fun cancel() { deleting = false }
        TvOptionList("Delete ${entry.value.name}?", listOf(
            TvOption("Cancel", ::cancel),
            TvOption("Delete collection") { save("deleted") { repo.deleteCollection(entry.value.id, entry) } },
        ), ::cancel, "The collection will be deleted for everyone who can see it. Titles stay in your library.", busy = saving)
        return
    }
    val options = buildList {
        add(TvOption("Create a collection") { name = "" })
        if (entry != null) {
            add(TvOption("Rename ${entry.value.name}") { name = entry.value.name })
            add(TvOption("Delete ${entry.value.name}") { deleting = true })
        }
        add(TvOption("Back", onBack))
    }
    TvOptionList("Manage collections", options, onBack, error = error, busy = saving)
    name?.let { initial ->
        val rename = entry != null && initial.isNotEmpty()
        TvTextEntry(if (rename) "Rename collection" else "New collection", initial = initial, onSubmit = { value ->
            name = null
            val trimmed = value.trim()
            if (trimmed.isEmpty()) error = "Enter a collection name."
            else if (rename && entry != null) save("renamed") {
                repo.updateCollection(entry.value.id, UpdateCollectionRequest(name = trimmed), entry)
            } else save("created") { repo.createCollection(trimmed, "manual") }
        }, onCancel = { name = null })
    }
}

@Composable
internal fun TitleCollections(
    app: SiloAppState,
    contentId: String,
    title: String,
    onChanged: () -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val repo = app.collectionRepository
    var choices by remember { mutableStateOf<List<Collection>?>(null) }
    var contains by remember { mutableStateOf(emptySet<String>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }

    LaunchedEffect(retry) {
        error = null
        val list = repo.listCollections()
        if (list !is ApiResult.Success) {
            error = list.displayError()
            return@LaunchedEffect
        }
        val membership = app.catalogRepository.getItemCollections(contentId)
        if (membership !is ApiResult.Success) {
            error = membership.displayError()
            return@LaunchedEffect
        }
        contains = membership.data.cards.filter { it.isUserCollection }.map { it.id }.toSet()
        choices = list.data.collections.filter { it.editableBy(app) }
        app.trace("collection-options:count=${choices?.size}:included=${contains.size}")
    }

    suspend fun toggle(collection: Collection) {
        val remove = collection.id in contains
        val result = if (remove) repo.removeItem(collection.id, contentId) else repo.addItem(collection.id, contentId)
        if (result is ApiResult.Success) {
            contains = if (remove) contains - collection.id else contains + collection.id
            app.trace("collection-membership:${!remove}")
            onChanged()
        } else error = result.displayError("Couldn't update this collection.")
    }
    fun save(operation: suspend () -> Unit) {
        if (saving) return
        saving = true
        error = null
        scope.launch {
            try { operation() } finally { saving = false }
        }
    }

    val list = choices
    val options = buildList {
        if (list != null) {
            list.forEach { collection ->
                val action = if (collection.id in contains) "Remove from" else "Add to"
                add(TvOption("$action ${collection.name}") { save { toggle(collection) } })
            }
            add(TvOption("Create a collection and add this title") { creating = true })
        } else if (error != null) add(TvOption("Try again") { retry++ })
        add(TvOption("Back", onBack))
    }
    TvOptionList("My collections", options, onBack, if (list == null && error == null) "Loading collections…" else title,
        error, saving)
    if (creating) TvTextEntry("New collection", onSubmit = { value ->
        creating = false
        if (value.isBlank()) error = "Enter a collection name."
        else save {
            val result = repo.createCollection(value.trim(), "manual")
            if (result is ApiResult.Success) {
                // Keep the new collection available to retry if only adding the title fails.
                choices = choices.orEmpty() + result.data
                toggle(result.data)
            } else error = result.displayError("Couldn't create this collection.")
        }
    }, onCancel = { creating = false })
}

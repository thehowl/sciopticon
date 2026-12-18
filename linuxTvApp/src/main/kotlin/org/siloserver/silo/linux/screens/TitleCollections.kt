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
import org.siloserver.silo.repository.CollectionRepository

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
    var session by remember { mutableStateOf<CollectionRepository.Picker?>(null) }
    var choices by remember { mutableStateOf<List<Collection>?>(null) }
    var unconfirmed by remember { mutableStateOf(emptySet<String>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }

    suspend fun refresh() {
        val picker = session ?: repo.picker(contentId)
        if (picker == null) {
            error = "Choose a profile to edit collections."
            return
        }
        session = picker
        val result = picker.load()
        if (result !is ApiResult.Success) {
            choices = null
            error = if (result is ApiResult.Error && result.code == 403) "This profile can't edit collections."
                else "Couldn't open your collections. Try again."
            return
        }
        choices = result.data
        unconfirmed = result.data.filter { it.contains == null && it.id in unconfirmed }.mapTo(mutableSetOf()) { it.id }
        app.trace("collection-options:count=${result.data.size}:included=${result.data.count { it.contains == true }}")
    }

    LaunchedEffect(retry) {
        error = null
        refresh()
    }

    suspend fun toggle(collection: Collection) {
        val add = collection.contains != true
        val result = session?.setMembership(collection, add) ?: return
        if (result !is ApiResult.Success) {
            // A lost response can mean the change already happened. Reconcile before another edit.
            unconfirmed += collection.id
            refresh()
            val rows = choices ?: return
            if (rows.none { it.id == collection.id && it.contains == add }) {
                error = if (collection.id in unconfirmed) "Check membership before trying again."
                    else "Couldn't confirm this change. Check the collection and try again."
                return
            }
        }
        app.trace("collection-membership:$add")
        onChanged()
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
                if (collection.id in unconfirmed) {
                    add(TvOption("Check membership · ${collection.name}") {
                        save {
                            refresh()
                            if (choices != null && collection.id in unconfirmed) error = "Silo couldn't confirm membership yet."
                        }
                    })
                } else {
                    val action = if (collection.contains == true) "Remove from" else "Add to"
                    add(TvOption("$action ${collection.name}") { save { toggle(collection) } })
                }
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
            val result = session?.create(value.trim()) ?: return@save
            if (result is ApiResult.Success) {
                toggle(result.data.copy(contains = false))
            } else {
                error = "Couldn't confirm creation. Check your collections before trying again."
                refresh()
            }
        }
    }, onCancel = { creating = false })
}

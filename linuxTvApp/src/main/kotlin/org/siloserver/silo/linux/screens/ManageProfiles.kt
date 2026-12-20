package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.LoadingView
import org.siloserver.silo.linux.ui.TvCardShape
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvTextEntry
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.navigation.isEbookLikeLibraryType
import org.siloserver.silo.model.profile.AssignableLibraries
import org.siloserver.silo.model.profile.CreateProfileRequest
import org.siloserver.silo.model.profile.Profile
import org.siloserver.silo.model.profile.ProfileAccessLimits
import org.siloserver.silo.model.profile.ProfilesResponse
import org.siloserver.silo.model.profile.UpdateProfileRequest
import org.siloserver.silo.model.profile.contentRatingOptions
import org.siloserver.silo.model.profile.hasProfileNamed
import org.siloserver.silo.model.profile.householdPrimary
import org.siloserver.silo.model.profile.needsProfileReload
import org.siloserver.silo.model.profile.ratingCeilingCaption
import org.siloserver.silo.model.profile.ratingIsUnderCeiling
import org.siloserver.silo.model.profile.withAccessLimits
import org.siloserver.silo.model.server.ProfileMenuRow
import org.siloserver.silo.model.server.profileMenuRow
import org.siloserver.silo.network.ApiResult

@Composable
internal fun ManageProfiles(app: SiloAppState, add: AppRoute.AddProfile? = null) {
    val addOnly = add != null
    val repo = app.profileRepository
    val session = repo.householdManagement
    val verification by session.reverify.collectAsState()
    var household by remember { mutableStateOf<ProfilesResponse?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableStateOf(0) }
    var editing by remember { mutableStateOf(false) }
    var existing by remember { mutableStateOf<Profile?>(null) }
    DisposableEffect(session) { onDispose { session.end() } }
    LaunchedEffect(revision) {
        val scope = repo.captureIdentityScope()
        val result = repo.householdProfiles()
        if (!repo.identityScopeUnchanged(scope)) return@LaunchedEffect
        if (result !is ApiResult.Success) {
            error = result.displayError()
            return@LaunchedEffect
        }
        // A different device may have filled the household or made the
        // single-viewer shortcut obsolete while the menu was open.
        if (add != null) {
            val current = result.data
            val canAdd = if (add.fromPicker) {
                current.profiles.householdPrimary() != null &&
                    current.maxProfiles?.let { current.profiles.size >= it } != true
            } else profileMenuRow(current.profiles.size, current.maxProfiles) == ProfileMenuRow.AddProfile
            if (!canAdd) {
                app.onProfilesLoaded(current, scope?.accountId)
                if (add.fromPicker) app.back() else app.replace(AppRoute.Profiles)
                return@LaunchedEffect
            }
        }
        val primary = result.data.profiles.householdPrimary()
        if (primary == null) {
            error = "No primary profile found."
            return@LaunchedEffect
        }
        if (!session.isActive.value && !session.beginVerified(primary, scope)) {
            app.back()
            return@LaunchedEffect
        }
        household = result.data
        app.trace("manage-profiles:count=${result.data.profiles.size}")
    }
    fun reload() {
        household = null
        editing = false
        error = null
        revision++
    }
    fun open(profile: Profile?) {
        existing = profile
        editing = true
    }
    val current = household
    when {
        current == null && error != null -> TvOptionList(if (addOnly) "Add profile" else "Manage profiles",
            listOf(TvOption("Retry", ::reload)), { app.back() }, error = error)
        current == null -> {
            LoadingView("Checking household…")
            RegisterTvInput { if (it == TvAction.Back) app.back() }
        }
        addOnly || editing -> ProfileForm(app, current, existing, {
            if (addOnly) app.back() else editing = false
        }) { uncertain ->
            if (!session.isActive.value) {
                app.back()
            } else if (addOnly || (existing != null && existing?.id == app.activeProfile?.id)) {
                app.requireProfileSelection()
            } else {
                app.loadProfiles()
                reload()
                if (uncertain) error = "Check your profiles before trying again. The server didn't confirm the change."
            }
        }
        else -> {
            val atLimit = current.maxProfiles?.let { current.profiles.size >= it } == true
            val options = buildList {
                if (!atLimit) add(TvOption("Add profile") { open(null) })
                current.profiles.forEach { profile ->
                    add(TvOption("Edit ${profile.name}" + if (profile.isPrimary) "    ·    Primary" else "") { open(profile) })
                }
                add(TvOption("Done") { app.back() })
            }
            val hint = if (atLimit) "Profile limit reached. Choose a profile to edit." else "Manage the profiles in your household."
            TvOptionList("Manage profiles", options, { app.back() }, hint, error)
        }
    }
    verification?.let { prompt ->
        key(prompt.errorCount) {
            TvTextEntry("Primary PIN for ${prompt.profile.name}", masked = true,
                subTitle = if (prompt.isVerifying) "Checking…" else prompt.error?.toDisplayString(),
                onSubmit = session::submitPin, onCancel = session::cancelReverify)
        }
    }
}

private val profileRatings = listOf("G", "PG", "PG-13", "R", "NC-17")

@Composable
private fun RatingScale(steps: List<String?>, ceiling: String?) {
    Row(Modifier.fillMaxWidth().clip(TvCardShape), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        steps.forEach { rating ->
            val selected = rating == ceiling
            val background = when {
                selected -> TvColors.FocusedContainer
                rating != null && ratingIsUnderCeiling(rating, ceiling, profileRatings) -> TvColors.OnSurface.copy(alpha = 0.26f)
                else -> TvColors.SubtleSurface
            }
            Text(
                rating ?: "Any",
                Modifier.weight(1f).background(background).padding(vertical = 9.dp),
                color = if (selected) TvColors.FocusedContent else TvColors.OnSurface,
                style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    Text(ratingCeilingCaption(ceiling).toDisplayString(), color = TvColors.SecondaryText,
        style = MaterialTheme.typography.bodyMedium)
}

// Limit the picker to TV media. Keep all assignable IDs when saving changes,
// including reading access assigned on another device.
private val AssignableLibraries.tvLibraries
    get() = (this as? AssignableLibraries.Loaded)?.libraries.orEmpty().filterNot { isEbookLikeLibraryType(it.type) }

private val AssignableLibraries.rowCount: Int
    get() = if (this is AssignableLibraries.Failed) 1 else tvLibraries.size

private const val chooseLibrary = "Allow at least one library."

@Composable
private fun ProfileForm(
    app: SiloAppState,
    household: ProfilesResponse,
    profile: Profile?,
    onBack: () -> Unit,
    onChanged: (uncertain: Boolean) -> Unit,
) {
    val repo = app.profileRepository
    val scope = rememberCoroutineScope()
    val original = remember { profile?.let(ProfileAccessLimits::of) }
    var limits by remember { mutableStateOf(original ?: ProfileAccessLimits()) }
    var name by remember { mutableStateOf(profile?.name.orEmpty()) }
    var avatar by remember { mutableStateOf(profile?.avatar) }
    var picking by remember { mutableStateOf(false) }
    val focus = remember { mutableIntStateOf(0) }
    var pin by remember { mutableStateOf<String?>(null) }
    var libraries by remember { mutableStateOf<AssignableLibraries>(AssignableLibraries.Loading) }
    var attempt by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var editingPin by remember { mutableStateOf<Boolean?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    fun save(delete: Boolean = false) {
        if (busy || !repo.householdManagement.isActive.value) return
        error = when {
            delete -> null
            name.isBlank() -> "Enter a name."
            household.profiles.hasProfileNamed(name, profile?.id) -> "That name is already in use."
            limits.needsLibrary(original, libraries.ids) -> chooseLibrary
            else -> null
        }
        if (error != null) return
        busy = true
        scope.launch {
            val result = when {
                delete -> repo.deleteProfile(requireNotNull(profile).id)
                profile == null -> repo.createProfile(
                    CreateProfileRequest(name.trim(), avatar = avatar?.ifEmpty { null }, pin = pin)
                        .withAccessLimits(limits, household.requestsAllowedSupported))
                else -> repo.updateProfile(profile.id, UpdateProfileRequest(name = name.trim(), pin = pin,
                    avatar = avatar.takeUnless { it == profile.avatar })
                    .withAccessLimits(limits, requireNotNull(original), libraries.ids, household.requestsAllowedSupported))
            }
            busy = false
            confirmDelete = false
            when {
                result is ApiResult.Success -> {
                    app.trace("profile-change:" + when { delete -> "deleted"; profile == null -> "created"; else -> "updated" })
                    onChanged(false)
                }
                result.needsProfileReload() || !repo.householdManagement.isActive.value -> onChanged(true)
                else -> error = result.displayError()
            }
        }
    }
    // Keep an unfamiliar saved rating available if the viewer moves away and back.
    val steps: List<String?> = contentRatingOptions(profileRatings, original?.maxContentRating) + null
    fun ratingIndex() = steps.indexOf(limits.maxContentRating)
    fun chooseRating(index: Int) {
        if (index in steps.indices) limits = limits.withContentRating(steps[index])
    }
    val ratingOption = TvOption("Maximum rating    ·    ${limits.maxContentRating ?: "Any"}") {
        chooseRating((ratingIndex() + 1) % steps.size)
    }
    val saveOption = TvOption("Save") { save() }
    val options = buildList {
        add(TvOption("Name    ·    ${name.ifBlank { "Enter a name" }}") { editingPin = false })
        if (household.farmAvatarsSupported) {
            add(TvOption("Choose picture") { picking = true })
            if (!avatar.isNullOrBlank()) add(TvOption("Use initials") { avatar = ""; focus.intValue = 1 })
        }
        val hasPin = pin?.isNotEmpty() ?: (profile?.hasPin == true)
        add(TvOption(if (hasPin) "Change PIN" else "Set PIN") { editingPin = true })
        if (hasPin) add(TvOption("Remove PIN") { pin = if (profile?.hasPin == true) "" else null })
        add(TvOption("Child profile    ${if (limits.isChild) "Yes" else "No"}") {
            limits = limits.withChild(!limits.isChild)
        })
        add(ratingOption)
        if (household.requestsAllowedSupported) {
            add(TvOption("Requests    ${if (limits.requestsAllowed) "Allowed" else "Blocked"}") {
                limits = limits.withRequestsAllowed(!limits.requestsAllowed)
            })
        }
        add(TvOption("Libraries    ·    ${if (limits.libraryRestrictionsEnabled) "Selected" else "All"}") {
            limits = limits.withLibraryRestrictions(!limits.libraryRestrictionsEnabled)
        })
        if (limits.libraryRestrictionsEnabled) {
            when (val loaded = libraries) {
                is AssignableLibraries.Loaded -> loaded.tvLibraries.forEach { library ->
                    val allowed = library.id in limits.allowedLibraryIds
                    add(TvOption("${library.name}    ·    ${if (allowed) "Allowed" else "Blocked"}") {
                        limits = limits.withLibrary(library.id, !allowed)
                    })
                }
                is AssignableLibraries.Failed -> add(TvOption(if (loaded.retrying) "Loading…" else "Try again") {
                    if (!loaded.retrying) attempt++
                })
                AssignableLibraries.Loading -> Unit
            }
        }
        add(saveOption)
        if (profile != null && !profile.isPrimary) add(TvOption("Delete profile…") { confirmDelete = true })
    }
    val saveIndex by rememberUpdatedState(options.indexOf(saveOption))
    LaunchedEffect(attempt) {
        libraries = libraries.loading()
        val result = AssignableLibraries.from(repo.listAssignableLibraries())
        if (limits.libraryRestrictionsEnabled) {
            // Keep Save and Delete focused as rows arrive. Retry becomes the
            // first library, or returns to Libraries when there are none.
            val delta = result.rowCount - libraries.rowCount
            if (focus.intValue >= saveIndex || (delta < 0 && focus.intValue == saveIndex - 1)) {
                focus.intValue += delta
            }
        }
        libraries = result
    }
    if (picking) {
        PicturePicker(app, avatar, { picking = false }) {
            avatar = it
            picking = false
        }
        return
    }
    if (confirmDelete) {
        TvOptionList("Delete ${profile?.name}?", listOf(
            TvOption("Keep profile") { confirmDelete = false },
            TvOption("Delete profile") { save(delete = true) },
        ), { confirmDelete = false }, "This permanently removes the profile and its viewing history.", busy = busy)
        return
    }
    val libraryStatus = if (limits.libraryRestrictionsEnabled) {
        when (val state = libraries) {
            AssignableLibraries.Loading -> "Loading libraries…"
            is AssignableLibraries.Failed -> state.text.toDisplayString()
            is AssignableLibraries.Loaded -> if (state.tvLibraries.isEmpty()) "No libraries available on TV." else null
        }
    } else null
    fun ratingFocused() = options.getOrNull(focus.intValue) === ratingOption
    val hint = if (ratingFocused()) "{Left} {Right} Adjust    {Select} Next    {Back} Back"
        else "{Select} Select     {Back} Back"
    val formError = error?.takeUnless { it == chooseLibrary && !limits.needsLibrary(original, libraries.ids) }
    TvOptionList(if (profile == null) "Add profile" else "Edit profile", options, onBack, hint, formError,
        busy = busy, focus = focus,
        adjust = { if (ratingFocused()) chooseRating(ratingIndex() + it) },
        preview = {
            ProfilePicture(app, name, avatar, profile?.avatarUrl.takeIf { avatar == profile?.avatar }, 64.sp, Modifier.size(192.dp))
            RatingScale(steps, limits.maxContentRating)
            libraryStatus?.let {
                Text(it, color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        })
    editingPin?.let { isPin ->
        TvTextEntry(if (isPin) "Enter a four-digit PIN" else "Profile name",
            initial = if (isPin) "" else name, masked = isPin, onCancel = { editingPin = null },
            onSubmit = { value ->
                editingPin = null
                error = null
                when {
                    !isPin -> name = value.trim()
                    value.length == 4 && value.all { it in '0'..'9' } -> pin = value
                    else -> error = "Use four digits. The PIN hasn't changed."
                }
            })
    }
}

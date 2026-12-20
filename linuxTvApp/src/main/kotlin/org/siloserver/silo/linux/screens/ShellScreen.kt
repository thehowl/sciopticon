package org.siloserver.silo.linux.screens

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.siloserver.silo.catalog.filter.CatalogFacet
import org.siloserver.silo.catalog.filter.CatalogFilterQueryBuilder
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.LocalSpoilers
import org.siloserver.silo.linux.app.LocalStrings
import org.siloserver.silo.linux.app.LibraryFilter
import org.siloserver.silo.linux.app.SearchArea
import org.siloserver.silo.linux.app.SectionFocus
import org.siloserver.silo.linux.app.SearchKind
import org.siloserver.silo.linux.app.ShellTab
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.app.groupedCount
import org.siloserver.silo.linux.app.titleCount
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.input.RegisterTimedTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.input.VoiceSearch
import org.siloserver.silo.linux.ui.BackdropCard
import org.siloserver.silo.linux.ui.EmptyView
import org.siloserver.silo.linux.ui.LoadingView
import org.siloserver.silo.linux.ui.MediaGlyph
import org.siloserver.silo.linux.ui.MediaIcon
import org.siloserver.silo.linux.ui.PosterCard
import org.siloserver.silo.linux.ui.ImageCache
import org.siloserver.silo.linux.ui.PreviewBackdrop
import org.siloserver.silo.linux.ui.RemoteImage
import org.siloserver.silo.linux.ui.SciopticonLogo
import org.siloserver.silo.linux.ui.TvActionButton
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvTextEntry
import org.siloserver.silo.linux.ui.TvCardShape
import org.siloserver.silo.linux.ui.TvPanelShape
import org.siloserver.silo.linux.ui.TvPillButton
import org.siloserver.silo.linux.ui.artworkRef
import org.siloserver.silo.model.catalog.ArtworkRef
import org.siloserver.silo.model.catalog.BrowseItem
import org.siloserver.silo.model.catalog.parentPoster
import org.siloserver.silo.model.catalog.seriesHeroBackdrop
import org.siloserver.silo.model.catalog.CatalogResponse
import org.siloserver.silo.model.catalog.EpisodeLabel
import org.siloserver.silo.model.catalog.ExternalRatings
import org.siloserver.silo.model.catalog.boxSetCard
import org.siloserver.silo.model.catalog.cardCaption
import org.siloserver.silo.model.catalog.isAudiobookItemType
import org.siloserver.silo.model.catalog.watchedFraction
import org.siloserver.silo.model.navigation.MediaMode
import org.siloserver.silo.model.navigation.isEbookLikeLibraryType
import org.siloserver.silo.model.section.ResolvedSection
import org.siloserver.silo.model.section.SectionItem
import org.siloserver.silo.model.section.episodeCardLabel
import org.siloserver.silo.model.server.ProfileMenuRow
import org.siloserver.silo.model.server.profileMenuRow
import org.siloserver.silo.model.settings.EpisodeSpoilers
import org.siloserver.silo.overlays.CardWatchStatus
import org.siloserver.silo.overlays.OverlayDataExtractor
import org.siloserver.silo.model.section.cappedForRow
import org.siloserver.silo.model.section.offersExploreAll
import org.siloserver.silo.model.section.showsWholeList
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.accountsOn
import org.siloserver.silo.network.apiv2.CatalogContinuationV2
import org.siloserver.silo.network.apiv2.CatalogLettersV2
import org.siloserver.silo.network.apiv2.HistoryContinuationV2
import org.siloserver.silo.network.apiv2.HistoryWatchV2
import org.siloserver.silo.network.map
import org.siloserver.silo.viewmodel.HomeDismissal
import org.siloserver.silo.viewmodel.detailSeed
import org.siloserver.silo.viewmodel.HomeViewModel
import org.siloserver.silo.viewmodel.RecommendationsViewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private sealed interface TopItem {
    data object Search : TopItem
    data class Tab(val tab: ShellTab, val labelKey: String) : TopItem
    data object Profile : TopItem
}

private class ProfileShortcut(val label: String, val key: String = label, val select: () -> Unit)

internal val LocalContentFocused = compositionLocalOf { true }
@Composable
internal fun navigationHint(): String {
    val strings = LocalStrings.current
    return "{Left}{Right} ${strings["library_page_a11ySections"]}      {Select} ${strings["detail_audiobook_open"]}      {Down} ${strings["nav_browse"]}"
}

private fun BrowseItem.hasTitleActions() =
    boxSetCard == null && (type == "movie" || type == "series")

internal class ShellContentInput(private val scope: CoroutineScope) {
    var handler: (TvAction) -> Boolean = { false }
    private var hold: Job? = null
    private var onRelease: ((Boolean) -> Unit)? = null

    // Only defer a tap where holding the same control has its own action.
    fun select(item: BrowseItem, showMenu: (BrowseItem) -> Unit, open: () -> Unit) {
        if (!item.hasTitleActions()) return open()
        select(open, { showMenu(item) })
    }

    fun select(tap: () -> Unit, held: () -> Unit, released: ((Boolean) -> Unit)? = null) {
        onRelease = { cancelled -> if (!cancelled) tap() }
        hold = scope.launch {
            delay(500)
            onRelease = released
            held()
        }
    }

    fun release(cancelled: Boolean) {
        hold?.cancel()
        hold = null
        val action = onRelease
        onRelease = null
        action?.invoke(cancelled)
    }
}

@Composable
fun ShellScreen(appState: SiloAppState, onExit: () -> Unit) {
    val strings = LocalStrings.current
    val topItems = remember(appState.libraries, appState.viewing.showAudio) {
        buildList {
            add(TopItem.Search)
            add(TopItem.Tab(ShellTab.Home, "topBar_home"))
            if (appState.hasMovieLibrary()) add(TopItem.Tab(ShellTab.Movies, "topBar_movies"))
            if (appState.hasShowLibrary()) add(TopItem.Tab(ShellTab.Shows, "topBar_series"))
            if (appState.viewing.showAudio && appState.librariesFor(ShellTab.Audio).isNotEmpty()) {
                add(TopItem.Tab(ShellTab.Audio, "search_filter_audio"))
            }
            add(TopItem.Tab(ShellTab.ForYou, "topBar_forYou"))
            add(TopItem.Tab(ShellTab.Calendar, "topBar_calendar"))
            add(TopItem.Profile)
        }
    }
    val scope = rememberCoroutineScope()
    val shellInput = remember { ShellContentInput(scope) }
    DisposableEffect(appState.accessRevision, appState.libraries) {
        onDispose { shellInput.release(cancelled = true) }
    }
    var topFocused by remember { mutableStateOf(false) }
    val requestsEnabled by appState.requestsFeature.isEnabled.collectAsState()
    val partyEnabled = appState.parties.available
    val unread by appState.notifications.unreadCount.collectAsState()
    val account by appState.serverRegistry.activeAccount.collectAsState()
    val profileRow = profileMenuRow(appState.profiles.size, account?.maxProfiles)
    // A server check can add or remove a shortcut while the menu is open.
    var menuKey by remember { mutableStateOf<String?>(null) }
    val updates = appState.updates
    fun shortcut(key: String, label: String = strings[key], open: () -> Unit) = ProfileShortcut(label, key) {
        appState.profileMenuOpen = false
        open()
    }
    val menuItems = buildList {
        when (profileRow) {
            ProfileMenuRow.SwitchProfile -> add(shortcut("menu_profileMenu_switchProfile") {
                appState.loadProfiles()
                appState.navigate(AppRoute.Profiles)
            })
            ProfileMenuRow.AddProfile -> add(shortcut("profiles_addProfile") { appState.navigate(AppRoute.AddProfile(fromPicker = false)) })
            ProfileMenuRow.None -> Unit
        }
        val settings = strings["menu_settings"] + if (unread > 0) "   ·   $unread unread" else ""
        add(shortcut("menu_settings", settings) { appState.navigate(AppRoute.Settings) })
        if (requestsEnabled) add(shortcut("menu_requests") { appState.navigate(AppRoute.Requests()) })
        add(shortcut("menu_history") {
            val tab = ShellTab.ForYou
            appState.switchSection(tab, personalSections.indexOf("History"))
            appState.selectedTab = tab
            topFocused = false
            appState.trace("tab:ForYou")
        })
        add(shortcut("settings_category_accountServer") { appState.navigate(AppRoute.Accounts) })
        add(shortcut("phone", "Play from phone") { appState.navigate(AppRoute.ReceiveVideo) })
        if (partyEnabled) add(shortcut("menu_profileMenu_watchParty") { appState.navigate(AppRoute.Party()) })
        if (updates.enabled) add(ProfileShortcut(updates.label, "Updates") { updates.activate() })
        add(shortcut("common_signOut", strings["common_signOut"] + "…", appState::signOut))
        add(shortcut("exit", "Exit Sciopticon", onExit))
    }
    fun menuIndex() = menuItems.indexOfFirst { it.key == menuKey }.coerceAtLeast(0)
    val activeProfile = appState.activeProfile
    val test = appState.viewing.autoTest && LocalWindowInfo.current.isWindowFocused && !updates.installing
    LaunchedEffect(activeProfile?.id, test) {
        if (test && activeProfile != null) appState.connectionTests.run(manual = false)
    }

    fun topIndexForTab(tab: ShellTab): Int = topItems.indexOfFirst {
        if (tab == ShellTab.Search) it is TopItem.Search else it is TopItem.Tab && it.tab == tab
    }.coerceAtLeast(0)
    var topIndex by remember(topItems) { mutableStateOf(topIndexForTab(appState.selectedTab)) }

    fun openMenu() {
        menuKey = null
        appState.profileMenuOpen = true
    }

    fun activateTop(index: Int) {
        when (val item = topItems.getOrNull(index)) {
            TopItem.Search -> {
                appState.selectedTab = ShellTab.Search
                appState.searchArea = SearchArea.Field
                topFocused = false
                appState.trace("tab:Search")
            }
            is TopItem.Tab -> {
                appState.selectedTab = item.tab
                topFocused = false
                appState.trace("tab:" + item.tab.name)
            }
            TopItem.Profile -> openMenu()
            null -> Unit
        }
    }

    RegisterTimedTvInput(onRelease = { action, cancelled ->
        if (action == TvAction.Select) shellInput.release(cancelled)
    }) { action, heldMs ->
        if (heldMs > 0 && (action == TvAction.Select || action == TvAction.SeekBack || action == TvAction.SeekForward)) {
            return@RegisterTimedTvInput
        }
        shellInput.release(cancelled = true)
        if (appState.profileMenuOpen) {
            val index = menuIndex()
            when (action) {
                TvAction.Up -> menuKey = menuItems[(index - 1).coerceAtLeast(0)].key
                TvAction.Down -> menuKey = menuItems[(index + 1).coerceAtMost(menuItems.lastIndex)].key
                TvAction.Select -> menuItems[index].select()
                TvAction.Back, TvAction.Menu -> appState.profileMenuOpen = false
                else -> Unit
            }
            return@RegisterTimedTvInput
        }
        if (action == TvAction.SeekBack || action == TvAction.SeekForward) {
            // Search through Calendar are tabs. The last item opens the profile menu.
            val step = if (action == TvAction.SeekForward) 1 else -1
            activateTop((topIndexForTab(appState.selectedTab) + step).mod(topItems.lastIndex))
            return@RegisterTimedTvInput
        }
        if (topFocused) {
            when (action) {
                TvAction.Left -> topIndex = (topIndex - 1).coerceAtLeast(0)
                TvAction.Right -> topIndex = (topIndex + 1).coerceAtMost(topItems.lastIndex)
                TvAction.Select -> activateTop(topIndex)
                TvAction.Options -> if (heldMs == 0L) appState.retryServer()
                TvAction.Down -> topFocused = false
                TvAction.Back -> topFocused = false
                TvAction.Menu -> openMenu()
                else -> Unit
            }
            return@RegisterTimedTvInput
        }
        val consumed = shellInput.handler(action)
        if (consumed) return@RegisterTimedTvInput
        when (action) {
            TvAction.Up -> {
                topFocused = true
                topIndex = topIndexForTab(appState.selectedTab)
            }
            TvAction.Back -> {
                if (appState.selectedTab != ShellTab.Home) {
                    appState.selectedTab = ShellTab.Home
                } else {
                    topFocused = true
                    topIndex = topIndexForTab(ShellTab.Home)
                }
            }
            TvAction.Menu -> openMenu()
            else -> Unit
        }
    }

    Box(Modifier.fillMaxSize().background(TvColors.Background)) {
        Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(76.dp)
                .background(TvColors.Background)
                .graphicsLayer { alpha = if (topFocused || appState.profileMenuOpen) 1f else 0.72f }
                .padding(horizontal = 44.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Leave room for the connection status beside long translated tabs.
            if (!appState.serverOffline) {
                SciopticonLogo(dimmed = !topFocused)
                Spacer(Modifier.width(34.dp))
            }
            topItems.forEachIndexed { index, item ->
                if (item is TopItem.Profile) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        if (appState.serverOffline) {
                            val offline = "Silo ${strings["diagnostics_availability_offline"]}"
                            val status = when {
                                appState.checkingServer -> "Checking Silo…"
                                topFocused -> "$offline   {Options} ${strings["common_retry"]}"
                                else -> offline
                            }
                            PromptText(status, Modifier.padding(end = 10.dp).clip(CircleShape)
                                .background(TvColors.Error.copy(alpha = .14f))
                                .clickable(onClick = appState::retryServer).padding(horizontal = 12.dp, vertical = 7.dp),
                                color = TvColors.Error, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        }
                    }
                    if (unread > 0) {
                        Text(if (unread > 99) "99+" else "$unread",
                            Modifier.background(TvColors.OnSurface, CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
                            color = TvColors.FocusedContent, style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.width(10.dp))
                    }
                    val focused = topFocused && topIndex == index
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(TvColors.SurfaceElevated)
                            .border(
                                if (focused) 3.dp else 1.dp,
                                if (focused) Color.White else TvColors.Outline,
                                CircleShape,
                            )
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                topFocused = true
                                topIndex = index
                                openMenu()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        ProfilePicture(appState, activeProfile?.name.orEmpty(), activeProfile?.avatar,
                            activeProfile?.avatarUrl, 17.sp, Modifier.fillMaxSize().padding(3.dp))
                    }
                } else {
                    val focused = topFocused && topIndex == index
                    val selected = when (item) {
                        TopItem.Search -> appState.selectedTab == ShellTab.Search
                        is TopItem.Tab -> appState.selectedTab == item.tab
                    }
                    val label = strings[if (item is TopItem.Tab) item.labelKey else "topBar_search"]
                    TvPillButton(
                        label = label,
                        focused = focused,
                        selected = selected,
                        compact = appState.serverOffline,
                        onClick = {
                            topFocused = true
                            topIndex = index
                            activateTop(index)
                        },
                        modifier = if (appState.serverOffline) Modifier else Modifier.padding(horizontal = 3.dp),
                    )
                    if (!appState.serverOffline) Spacer(Modifier.width(6.dp))
                }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            CompositionLocalProvider(
                LocalContentFocused provides (!topFocused && !appState.profileMenuOpen)
            ) {
                when (val tab = appState.selectedTab) {
                    ShellTab.Home -> HomeContent(appState, shellInput)
                    ShellTab.Movies, ShellTab.Shows, ShellTab.Audio, ShellTab.ForYou -> key(tab, appState.accessRevision, appState.libraries) {
                        LibraryContent(appState, tab, shellInput)
                    }
                    ShellTab.Calendar -> CalendarContent(appState, shellInput)
                    ShellTab.Search -> SearchContent(appState, shellInput)
                }
            }
        }
        }

        if (appState.profileMenuOpen) {
            ProfileMenuOverlay(
                appState = appState,
                menuItems = menuItems,
                menuIndex = menuIndex(),
                onDismiss = { appState.profileMenuOpen = false },
            )
        }
    }
}

@Composable
private fun ProfileMenuOverlay(
    appState: SiloAppState,
    menuItems: List<ProfileShortcut>,
    menuIndex: Int,
    onDismiss: () -> Unit,
) {
    val profile = appState.activeProfile
    val strings = LocalStrings.current
    val server = appState.serverRegistry.activeEntry.value
    val username = if (server != null && appState.serverRegistry.accountsOn(server.id).size > 1) {
        appState.serverRegistry.activeAccount.value?.username?.takeIf { it.isNotBlank() }
    } else null
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.28f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
    )
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 82.dp, start = 44.dp, end = 44.dp, bottom = 36.dp),
        horizontalAlignment = Alignment.End,
    ) {
        Column(
            modifier = Modifier
                .width(354.dp)
                .clip(TvPanelShape)
                .background(TvColors.SurfaceVariant)
                .border(1.dp, TvColors.Outline, TvPanelShape)
                .padding(18.dp),
            // Leave room for the controller hints at 720p with all shortcuts enabled.
            verticalArrangement = Arrangement.spacedBy(if (menuItems.size >= 10) 5.dp else 7.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(TvColors.SurfaceElevated)
                        .border(1.dp, TvColors.Outline, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    ProfilePicture(appState, profile?.name.orEmpty(), profile?.avatar, profile?.avatarUrl,
                        17.sp, Modifier.fillMaxSize().padding(3.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(profile?.name ?: "Profile", color = TvColors.OnSurface, style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(server?.displayName ?: "Silo", username).joinToString("  ·  "),
                        color = TvColors.SecondaryText, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(2.dp))
            menuItems.forEachIndexed { index, item ->
                val signOut = index == menuItems.lastIndex - 1
                if (signOut) Spacer(Modifier.fillMaxWidth().height(1.dp).background(TvColors.Outline))
                TvPillButton(
                    label = item.label,
                    focused = menuIndex == index,
                    destructive = signOut,
                    onClick = item.select,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            PromptText(
                "{Move} Move  ·  {Select} ${strings["detail_picker_select"]}  ·  {Back} ${strings["player_menu_close"]}",
                color = TvColors.TertiaryText,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            )
        }
    }
}

private val ResolvedSection.lastCard: Int
    get() = when {
        isCollectionRow -> collections.lastIndex
        offersExploreAll -> items.size
        else -> items.lastIndex
    }

private val ResolvedSection.isProgressRow: Boolean
    get() {
        val type = sectionType.lowercase()
        return type.contains("continue") || type.contains("next_up") || type.contains("up_next") ||
            type.contains("progress") || type.contains("resume")
    }

// A progress row normally has one episode per show. When there are several,
// only the exact episode can tell us which card the viewer was on.
private fun ResolvedSection.singleEpisode(seriesId: String?): SectionItem? {
    if (seriesId.isNullOrBlank() || !isProgressRow) return null
    return items.singleOrNull { it.type == "episode" && it.seriesId == seriesId }
}

// Both server ranking and a playback update can move the selected card.
// Keep the nearest slot as a fallback when a row or title actually disappears.
internal fun List<ResolvedSection>.select(row: Int, column: Int, home: Boolean): SectionFocus {
    val section = this[row]
    val last = if (home) section.lastCard else section.items.lastIndex
    val col = column.coerceIn(0, last)
    val item = section.items.getOrNull(col)
    val key = if (section.isCollectionRow) section.collections[col].rowKey else item?.contentId
    val seriesId = item?.seriesId?.takeIf { home && section.singleEpisode(it) == item }
    return SectionFocus(section.id, key, row, col, seriesId)
}

// Horizontal navigation can explicitly select Explore all. Moving to a
// shorter row or losing a title should land on the nearest actual card.
internal fun List<ResolvedSection>.nearestCard(row: Int, column: Int, home: Boolean): SectionFocus {
    val section = this[row]
    val last = if (section.isCollectionRow) section.collections.lastIndex else section.items.lastIndex
    return select(row, minOf(column, last), home)
}

internal fun List<ResolvedSection>.restore(saved: SectionFocus?, home: Boolean): SectionFocus? {
    if (isEmpty()) return null
    if (saved == null) return select(0, 0, home)
    val row = indexOfFirst { it.id == saved.sectionId }
    if (row < 0) return nearestCard(saved.row.coerceAtMost(lastIndex), saved.column, home)
    val section = this[row]
    val match = when {
        section.isCollectionRow -> section.collections.indexOfFirst { it.rowKey == saved.key }
        saved.key == null && home && section.offersExploreAll -> section.items.size
        else -> section.items.indexOfFirst { it.contentId == saved.key }
    }
    if (match >= 0) return select(row, match, home)
    val next = section.singleEpisode(saved.seriesId)
    return nearestCard(row, next?.let(section.items::indexOf) ?: saved.column, home)
}

// Keep the local row distinct for focus, but use the server's original ID
// for Explore all. Both rows keep the original playback dismissal rules.
private const val LISTENING = "\u0000listening:"

private fun ResolvedSection.homeRows(): List<ResolvedSection> {
    if (!isProgressRow) return listOf(this)
    val (books, video) = items.partition { isAudiobookItemType(it.type) }
    if (books.isEmpty()) return listOf(this)
    val complete = showsWholeList
    return buildList {
        if (video.isNotEmpty()) add(copy(items = video, totalCount = if (complete) video.size else totalCount))
        add(copy(id = LISTENING + id, title = "Continue Listening", titleKey = "home.section.continueListening", titleArgs = null,
            items = books, totalCount = if (complete) books.size else totalCount))
    }
}

private fun SiloAppState.explore(section: ResolvedSection, rows: List<ResolvedSection>) {
    val mode = when {
        section.id.startsWith(LISTENING) -> MediaMode.Audio
        rows.any { it.id == LISTENING + section.id } -> MediaMode.Video
        else -> null
    }
    navigate(AppRoute.Shelf.Section(section.id.removePrefix(LISTENING), section.title,
        detailLibrary = section.libraryIdInt, sectionType = section.sectionType, progressMode = mode))
}

internal fun SiloAppState.openHomeCard(item: SectionItem, libraryId: Int?) {
    if (item.type == "episode") openEpisode(item.contentId, libraryId, item.seriesId, item.seasonNumber,
        item.seriesTitle, item.seriesId?.let { detailSeed(item, it) })
    else openDetail(item.contentId, libraryId, item.title, item.type, detailSeed(item, item.contentId))
}

@Composable
private fun HomeContent(appState: SiloAppState, shellInput: ShellContentInput) {
    val viewModel: HomeViewModel = appState.homeViewModel ?: run {
        LoadingView("Loading Home…")
        return
    }
    val state by viewModel.uiState.collectAsState()
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(viewModel, focused) {
        if (!focused) return@LaunchedEffect
        // A tab switch can bring Home back without popping a route. Let the
        // final progress update reach Silo before refreshing the visible rows.
        appState.awaitPlaybackStop()
        viewModel.onShown(refreshOnResume = true)
        try {
            awaitCancellation()
        } finally {
            viewModel.onHidden()
        }
    }
    val strings = LocalStrings.current
    val sections = remember(state.sections, appState.libraries, strings) {
        state.sections.mapNotNull(appState::visibleHomeSection).flatMap { it.homeRows() }
            .map { strings.localized(it.cappedForRow()) }
    }
    val focus = remember(sections, appState.homeFocus) { sections.restore(appState.homeFocus, home = true) }
    val item = focus?.let { sections[it.row].items.getOrNull(it.column) }
    // A replacement episode must not inherit the previous episode's actions.
    var menuOpen by remember(focus?.sectionId, item?.contentId) { mutableStateOf(false) }

    LaunchedEffect(sections) {
        if (focus != null) {
            appState.homeFocus = focus
            appState.trace("home-loaded:rows=" + sections.size + ":items=" + sections.sumOf { it.items.size })
        }
    }
    fun open(row: Int, column: Int) {
        val section = sections[row]
        appState.homeFocus = sections.select(row, column, home = true)
        val item = section.items.getOrNull(column)
        when {
            section.isCollectionRow -> appState.openCollection(section.collections[column])
            item != null -> appState.openHomeCard(item, section.libraryIdInt)
            section.offersExploreAll -> appState.explore(section, sections)
        }
    }

    val editRows = state.error == null && state.hasHiddenRows
    fun activateEmptyHome() {
        if (state.isLoading) return
        if (editRows) appState.navigate(AppRoute.HomeRows) else viewModel.loadSections()
    }

    SideEffect {
        shellInput.handler = handler@{ action ->
            if (focus == null) {
                if (action == TvAction.Select) {
                    activateEmptyHome()
                    return@handler true
                }
                return@handler false
            }
            val row = focus.row
            val col = focus.column
            val section = sections[row]
            when (action) {
                TvAction.Up -> {
                    if (row == 0) return@handler false
                    appState.homeFocus = sections.nearestCard(row - 1, col, home = true)
                }
                TvAction.Down -> if (row < sections.lastIndex) appState.homeFocus = sections.nearestCard(row + 1, col, home = true)
                TvAction.Left -> appState.homeFocus = sections.select(row, col - 1, home = true)
                TvAction.Right -> appState.homeFocus = sections.select(row, col + 1, home = true)
                TvAction.Select -> open(row, col)
                TvAction.Options -> if (item != null) {
                    menuOpen = true
                    appState.trace("home-actions:open")
                }
                TvAction.PlayPause -> if (item != null) {
                    appState.openPlayer(item.contentId, section.libraryIdInt, titleHint = item.title, typeHint = item.type)
                }
                else -> return@handler false
            }
            true
        }
    }

    when {
        state.isLoading && sections.isEmpty() -> LoadingView("Loading Home…")
        sections.isEmpty() -> {
            val error = state.error
            val label = when {
                error != null -> strings["common_tryAgain"]
                editRows -> "Edit Home rows"
                else -> strings["states_refresh"]
            }
            LaunchedEffect(label) { appState.trace("home-empty:action=$label") }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(error?.toDisplayString() ?: "Home is empty", color = TvColors.OnSurface,
                        style = MaterialTheme.typography.headlineSmall)
                    if (error == null) {
                        Text(
                            if (editRows) "Some rows are hidden for this profile. Choose which ones to show."
                            else "Watch something or pick a library above to get started.",
                            color = TvColors.SecondaryText,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                    TvActionButton("{Select} $label", focused = LocalContentFocused.current, primary = true,
                        onClick = ::activateEmptyHome)
                    PromptText("{Up} Navigation", color = TvColors.TertiaryText, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        focus != null -> Column(Modifier.fillMaxSize()) {
            SectionPreview(appState, sections, focus, !menuOpen && LocalContentFocused.current,
                options = strings["detail_more"], onTranslated = viewModel::refresh)
            SectionRows(sections, focus, home = true, highlighted = !menuOpen, open = ::open)
        }
    }
    if (menuOpen && focus != null && item != null) {
        val section = sections[focus.row]
        DisposableEffect(Unit) {
            onDispose { appState.trace("home-actions:closed") }
        }
        val dismiss = if (section.sectionType in HomeDismissal.sectionTypes) HomeDismissal.of(item)?.let {
            CardDismissal(it) {
                // Home handles confirmation, cache updates and refresh in its own scope.
                viewModel.dismissFromHome(item)
                true
            }
        } else null
        CardActions(appState, item.contentId, item.type, item.title, item.userState, { menuOpen = false }, dismiss) { updated ->
            if (updated.played != (item.userState?.played == true)) viewModel.refresh()
        }
    }
}

@Composable
internal fun SectionPreview(
    app: SiloAppState,
    rows: List<ResolvedSection>,
    focus: SectionFocus,
    focused: Boolean,
    options: String,
    header: Boolean = false,
    onTranslated: () -> Unit,
) {
    val section = rows[focus.row]
    val strings = LocalStrings.current
    val item = section.items.getOrNull(focus.column)
    val collection = section.collections.getOrNull(focus.column)
    val title = item?.cardTitle() ?: collection?.title ?: section.title
    val metadata = buildList {
        item?.caption()?.let(::add)
        val duration = item?.durationSeconds ?: 0.0
        val position = item?.positionSeconds ?: 0.0
        if (position > 0 && duration > position) {
            val seconds = duration - position
            add(if (seconds < 60) "${kotlin.math.ceil(seconds).toInt()}s left"
                else "${formatRuntime(kotlin.math.ceil(seconds / 60).toInt())} left")
        } else {
            val runtime = item?.runtime?.takeIf { it > 0 } ?: (duration / 60).toInt()
            if (runtime > 0) add(formatRuntime(runtime))
        }
        item?.contentRating?.takeIf { it.isNotBlank() }?.let(::add)
        if (item != null && item.type != "episode") {
            ExternalRatings.primary(item.ratingImdb, item.ratingTmdb)?.let { add("${it.name} ${it.display}") }
        }
        item?.genres?.firstOrNull { it.isNotBlank() }?.let(::add)
        if (item?.userState?.played == true) add(strings["detail_watched"])
        if (collection != null) add(collection.itemCount.titleCount())
        item?.overlaySummary?.formatSummary()?.let(::add)
    }.joinToString("    ·    ")
    val spoilers = LocalSpoilers.current
    val unwatched = item != null && item.type == "episode" && EpisodeSpoilers.isUnwatched(item)
    val hideText = spoilers.hidesOverview(unwatched)
    val preview = homePreview(app, rows, focus, focused && LocalWindowInfo.current.isWindowFocused,
        translate = section.featured && !hideText, onTranslated = onTranslated)
    val detail = preview.detail
    val credits = remember(detail) { detail?.homeCredits().orEmpty() }
    val logo = preview.logo
    val book = isAudiobookItemType(item?.type)
    val backdrop = item?.seriesHeroBackdrop() ?: detail?.seriesHeroBackdrop()
        ?: item?.backdropUrl?.takeUnless { spoilers.hidesImage(unwatched, item.backdropIsEpisodeStill) }
            ?.artworkRef(item.backdropThumbhash)
        ?: detail?.backdropUrl?.takeUnless { spoilers.hidesImage(unwatched, detail.backdropIsEpisodeStill) }
            ?.artworkRef(detail.backdropThumbhash)
        ?: collection?.backdropUrl.artworkRef(collection?.backdropThumbhash)
    // Keep a framed row poster until the detail artwork is decoded. A cover
    // repeated as a backdrop is still a cover, not a wide image to crop.
    val framed = item != null && item.type != "episode" && item.posterIsEpisodeStill != true
    val detailCover = if (framed) detail?.posterUrl.artworkRef(detail?.posterThumbhash) else null
    val landscape = backdrop?.takeUnless { framed && (it.url == detailCover?.url || it.url == item?.posterUrl) }
    val upgrade = (landscape ?: detailCover)?.takeIf {
        framed && !item?.posterUrl.isNullOrBlank() && it.url != item?.posterUrl && it.url != item?.backdropUrl
    }
    var ready by remember(upgrade) { mutableStateOf(upgrade == null || ImageCache.cached(upgrade.url) != null) }
    var art by remember { mutableStateOf(landscape.takeIf { ready }) }
    // Skip artwork requests for titles passed over while holding the stick.
    LaunchedEffect(landscape, upgrade) {
        if (upgrade == null) delay(180)
        else if (!ready) {
            art = null
            delay(180)
            ready = ImageCache.load(upgrade.url) != null
        }
        art = landscape.takeIf { ready }
    }
    val cover = if (art == null) {
        detailCover?.takeIf { ready } ?: item?.artwork() ?: collection?.posterUrl.artworkRef(collection?.posterThumbhash)
    } else null
    Box(Modifier.fillMaxWidth().height(248.dp)) {
        Crossfade(art, Modifier.matchParentSize(), tween(240), label = "homeBackdrop") { image ->
            if (image != null) {
                Box(Modifier.fillMaxSize()) {
                    PreviewBackdrop(image, Modifier.fillMaxWidth(.65f).fillMaxHeight().align(Alignment.CenterEnd))
                }
            }
        }
        if (cover != null) {
            val width = if (book) 212.dp else 141.dp
            Box(Modifier.align(Alignment.CenterEnd).padding(end = 76.dp).size(width, 212.dp)) {
                // Keep the glow on the card image when a sharper cover arrives.
                if (framed && !item?.posterUrl.isNullOrBlank()) {
                    RemoteImage(item.posterUrl, Modifier.matchParentSize()
                        .blur(36.dp, BlurredEdgeTreatment.Unbounded)
                        .graphicsLayer { scaleX = 1.12f; scaleY = 1.12f; alpha = .5f })
                }
                RemoteImage(cover.url, Modifier.matchParentSize().clip(TvCardShape)
                    .border(1.dp, Color.White.copy(.14f), TvCardShape),
                    contentScale = ContentScale.Fit, thumbhash = cover.thumbhash)
            }
        }
        Column(
            Modifier.align(Alignment.CenterStart).padding(start = 52.dp, end = if (cover != null) 308.dp else 0.dp).width(780.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(Modifier.height(102.dp), contentAlignment = Alignment.CenterStart) {
                if (logo != null) {
                    Image(logo, contentDescription = title, modifier = Modifier.width(520.dp).fillMaxHeight(),
                        alignment = Alignment.CenterStart, contentScale = ContentScale.Fit)
                } else Text(title, style = MaterialTheme.typography.displaySmall, color = TvColors.OnSurface,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (metadata.isNotBlank()) Text(metadata, style = MaterialTheme.typography.bodyMedium,
                color = TvColors.SecondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item != null && !hideText) {
                val updated = detail?.takeIf {
                    !it.overview.isNullOrBlank() && (item.overview.isNullOrBlank() || !item.pendingTranslationLanguage.isNullOrBlank())
                }
                (updated?.overview ?: item.overview)?.takeIf { it.isNotBlank() }?.let {
                    Text(it.markTranslation(updated?.machineTranslatedFields ?: item.machineTranslatedFields),
                        style = MaterialTheme.typography.bodyMedium, color = TvColors.SecondaryText,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (credits.isNotBlank()) Text(credits, style = MaterialTheme.typography.bodySmall,
                color = TvColors.SecondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            PromptText(
                when {
                    !LocalContentFocused.current -> navigationHint()
                    header -> "{Down} ${strings["nav_browse"]}      {PlayPause} ${strings["library_collections"]}      {Options} Next list"
                    item == null -> "{Select} ${strings["detail_audiobook_open"]}"
                    else -> {
                        val action = if (item.type == "episode" || item.type == "season") "detail_episodes_title" else "detail_details"
                        "{Select} ${strings[action]}      {PlayPause} ${strings["common_play"]}      {Options} $options"
                    }
                },
                style = MaterialTheme.typography.labelMedium, color = TvColors.SecondaryText,
            )
        }
    }
}

@Composable
internal fun SectionRows(
    sections: List<ResolvedSection>,
    focus: SectionFocus,
    home: Boolean,
    highlighted: Boolean,
    open: (Int, Int) -> Unit,
) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = focus.row)
    LaunchedEffect(focus.row) { list.animateScrollToItem(focus.row) }
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 10.dp, bottom = 36.dp, start = 44.dp, end = 44.dp),
        verticalArrangement = Arrangement.spacedBy(26.dp),
    ) {
        itemsIndexed(sections, key = { _, section -> section.id }) { rowIndex, section ->
            // Let the last row align under the preview just like every other row.
            val fill = Modifier.fillParentMaxHeight()
            Box {
                if (rowIndex == sections.lastIndex) Spacer(fill)
                SectionRow(section, focus.column.takeIf { focus.row == rowIndex }, home, highlighted) { col ->
                    open(rowIndex, col)
                }
            }
        }
    }
}

@Composable
private fun SectionRow(
    section: ResolvedSection,
    column: Int?,
    home: Boolean,
    highlighted: Boolean,
    open: (Int) -> Unit,
) {
    val offset = ((column ?: 0) - 1).coerceAtLeast(0)
    val rowState = rememberLazyListState(initialFirstVisibleItemIndex = offset)
    val focusedHere = highlighted && LocalContentFocused.current
    val progressRow = section.isProgressRow
    LaunchedEffect(column, section.lastCard) {
        if (column != null) rowState.animateScrollToItem(offset)
    }
    Column(Modifier.fillMaxWidth()) {
        Text(
            text = section.title,
            color = TvColors.OnSurface,
            style = MaterialTheme.typography.headlineMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 9.dp, bottom = 6.dp),
        )
        LazyRow(
            state = rowState,
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            contentPadding = PaddingValues(horizontal = 9.dp, vertical = 11.dp),
        ) {
            if (section.isCollectionRow) {
                itemsIndexed(section.collections, key = { _, card -> card.rowKey }) { i, card ->
                    PosterCard(card.title, card.posterUrl.artworkRef(card.posterThumbhash),
                        focusedHere && column == i,
                        caption = card.itemCount.titleCount(), onClick = { open(i) })
                }
                return@LazyRow
            }
            itemsIndexed(section.items, key = { index, item -> item.contentId + "-" + index }) { colIndex, item ->
                val focused = focusedHere && column == colIndex
                val progress = item.progressFraction()
                val episodeBadge = item.episodeBadge()
                if (progressRow && !isAudiobookItemType(item.type)) {
                    BackdropCard(
                        title = item.cardTitle(),
                        image = item.artwork(wide = true),
                        fallbackLabel = episodeBadge ?: item.title,
                        focused = focused,
                        caption = item.caption(),
                        progress = progress,
                        watched = item.userState?.played == true,
                        overlays = remember(item) { OverlayDataExtractor.fromSectionItem(item) },
                        onClick = { open(colIndex) },
                    )
                } else {
                    PosterCard(
                        title = item.cardTitle(),
                        image = item.artwork(),
                        mediaType = item.type,
                        focused = focused,
                        caption = item.caption(),
                        progress = progress,
                        badges = listOfNotNull(episodeBadge),
                        status = CardWatchStatus.of(item.userState),
                        overlays = remember(item) { OverlayDataExtractor.fromSectionItem(item) },
                        onClick = { open(colIndex) },
                    )
                }
            }
            if (home && section.offersExploreAll) item {
                val focused = focusedHere && column == section.items.size
                val type = section.items.lastOrNull()?.type
                if (progressRow && !isAudiobookItemType(type)) BackdropCard("Explore all", null, focused, onClick = { open(section.items.size) })
                else PosterCard("Explore all", null, focused, mediaType = type,
                    onClick = { open(section.items.size) })
            }
        }
    }
}

private fun HistoryWatchV2.caption(): String {
    val date = runCatching {
        val local = Instant.parse(watchedAt).atZone(ZoneId.systemDefault())
        val pattern = if (local.year == java.time.Year.now().value) "MMM d" else "MMM d, yyyy"
        local.format(DateTimeFormatter.ofPattern(pattern))
    }.getOrNull()
    return listOfNotNull(date, if (completed) "Watched" else "In progress").joinToString(" · ")
}

@Composable
private fun AlphabetRow(selected: Int, focused: Int?, initials: CatalogLettersV2?, choose: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 48.dp, vertical = 4.dp)) {
        alphabet.forEachIndexed { index, text ->
            val active = focused == index && LocalContentFocused.current
            val background = when {
                active -> TvColors.FocusedContainer
                index == selected -> Color.White.copy(alpha = .24f)
                else -> Color.Transparent
            }
            Box(Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(8.dp))
                .background(background).clickable { choose(index) }, contentAlignment = Alignment.Center) {
                val color = when {
                    active -> TvColors.FocusedContent
                    index > 0 && initials != null && initials.position(text) == null -> TvColors.TertiaryText
                    else -> TvColors.OnSurface
                }
                Text(text, color = color, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

private val alphabet = listOf("All", "#") + ('A'..'Z').map { it.toString() }

@Composable
internal fun GridCardActions(app: SiloAppState, item: BrowseItem, close: () -> Unit, changed: (BrowseItem) -> Unit = {}) {
    CardActions(app, item.contentId, item.type, item.title, item.userState, close) { state ->
        val watchedChanged = state.played != (item.userState?.played == true)
        fun BrowseItem.updated() = if (contentId != item.contentId) this else
            copy(userState = state, positionSeconds = if (watchedChanged) 0.0 else positionSeconds)
        // Search results survive tab switches. Keep their badges in sync with library edits.
        app.searchItems = app.searchItems.map { it.updated() }
        changed(item.updated())
    }
}

private val personalSections = listOf("Watchlist", "Favorites", "History", "Discover")
private val personalLabels = listOf("menu_watchlist", "menu_favorites", "menu_history", "requests_hub_discover")

private fun SiloAppState.switchSection(tab: ShellTab, index: Int) {
    if (browseSection[tab] == index) return
    browsePrefix.remove(tab)
    browseJump.remove(tab)
    browseSection[tab] = index
    if (tab == ShellTab.ForYou) discoverFocus = null
    browseReturn.remove(tab)
    browseFocus[tab] = 0
}

@Composable
private fun LibraryContent(appState: SiloAppState, tab: ShellTab, shellInput: ShellContentInput) {
    val strings = LocalStrings.current
    val columns = posterColumns()
    val personal = tab == ShellTab.ForYou
    val choices = remember(appState.libraries, tab) {
        appState.librariesFor(tab)
    }
    val sections = if (personal) personalSections else choices.map { it.name }
    val section = (appState.browseSection[tab] ?: 0).coerceIn(0, sections.lastIndex.coerceAtLeast(0))
    val library = choices.getOrNull(section)
    val source = if (personal) sections[section].lowercase() else null
    val options = remember(tab, library, source) {
        when {
            library != null -> AppRoute.LibraryOptions(library.name, library)
            source == "watchlist" || source == "favorites" -> AppRoute.LibraryOptions(sections[section], null)
            else -> null
        }
    }
    val filter = remember(options, appState.libraries, appState.viewing.showAudio) {
        options?.let { appState.libraryFilter(it.filterId) } ?: LibraryFilter()
    }
    val alphabetical = library != null && filter.sort.field == "title"
    val prefix = appState.browsePrefix[tab].takeIf { alphabetical }
    val jump = appState.browseJump[tab].takeIf { alphabetical && prefix == null }
    val selectedLetter = alphabet.indexOf(prefix).coerceAtLeast(0)
    var letter by remember(tab, section, filter) { mutableStateOf<Int?>(null) }
    val type = when {
        personal -> filter.kind.mediaType
        library?.type == "mixed" -> if (tab == ShellTab.Movies) "movie" else "series"
        else -> null
    }
    val title = if (personal) sections[section] else tab.name
    val discovery = if (source == "discover") remember {
        RecommendationsViewModel(appState.recommendations, memberships = appState.mediaActions.memberships)
    } else null
    var gridMenu by remember(tab, section, prefix) { mutableStateOf<BrowseItem?>(null) }
    var menu by remember(discovery) { mutableStateOf<SectionItem?>(null) }
    DisposableEffect(discovery) { onDispose { discovery?.viewModelScope?.cancel() } }
    val feed = discovery?.uiState?.collectAsState()?.value
    val rows = remember(feed?.sections, strings) {
        feed?.sections.orEmpty().map { row ->
            strings.localized(row.copy(items = row.items.filterNot { isEbookLikeLibraryType(it.type) }))
        }.filter { !it.isCollectionRow && it.items.isNotEmpty() }
    }
    val recommendation = remember(rows, appState.discoverFocus) { rows.restore(appState.discoverFocus, home = false) }
    var header by remember(tab) { mutableStateOf(personal && tab !in appState.browseFocus) }
    var reload by remember(tab) { mutableStateOf(0) }
    var loading by remember(tab, section, prefix) { mutableStateOf(true) }
    var error by remember(tab, section, prefix) { mutableStateOf<String?>(null) }
    var items by remember(tab, section, prefix) { mutableStateOf<List<BrowseItem>>(emptyList()) }
    var continuation by remember(tab, section, prefix) { mutableStateOf<CatalogContinuationV2?>(null) }
    var historyCursor by remember(tab, section) { mutableStateOf<HistoryContinuationV2?>(null) }
    var watches by remember(tab, section) { mutableStateOf(emptyMap<String, HistoryWatchV2>()) }
    // Keep absolute positions across detail pages. The rendered list can
    // start partway through a large library after a letter jump.
    var first by remember(tab, section, filter, prefix) { mutableStateOf(0) }
    var total by remember(tab, section, filter, prefix) { mutableStateOf(0) }
    var windowCursor by remember(tab, section, filter, prefix) { mutableStateOf<String?>(null) }
    var earlierFailed by remember(tab, section, filter, prefix, reload) { mutableStateOf(false) }
    val groups = remember(filter.facets) { CatalogFilterQueryBuilder.buildGroups(filter.facets) }
    val match = filter.facets.takeIf { it.hasActiveFilters }?.let(CatalogFilterQueryBuilder::matchParam)
    var initials by remember(library?.id, type, filter) { mutableStateOf<CatalogLettersV2?>(null) }
    LaunchedEffect(library?.id, type, filter) {
        if (!alphabetical || library == null) return@LaunchedEffect
        val catalog = appState.catalogRepository
        initials = catalog.cachedCatalogLetters(library.id, type, filter.sort.order, groups, match)
        val result = catalog.catalogLetters(library.id, type, filter.sort.order, groups, match)
        if (result is ApiResult.Success) initials = result.data
        appState.trace("library-initials:$title:available=${initials != null}")
    }
    suspend fun load(seek: Int? = null): ApiResult<CatalogResponse> {
        if (source == "history") {
            return appState.personalDataRepository.listHistory(historyCursor).map { page ->
                watches = watches + page.items.associate { it.item.contentId to it.watch }
                historyCursor = page.continuation
                CatalogResponse(items = page.items.map { it.item })
            }
        }
        suspend fun read() = appState.catalogRepository.browse(
            source = source, libraryId = library?.id, mediaType = type, limit = 60,
            continuation = continuation.takeIf { seek == null }, seek = seek, windowCursor = windowCursor,
            namePrefix = prefix, sort = filter.sort.field, order = filter.sort.order,
            queryGroups = groups, match = match, skipTotal = alphabetical,
        )
        val result = read()
        if (seek != null && seek > 0 && windowCursor != null &&
            result is ApiResult.Error && result.code in setOf(400, 409, 410)
        ) {
            // A server can discard a browse window between reads.
            windowCursor = null
            return read()
        }
        return result
    }
    fun focusNow() = (appState.browseFocus[tab] ?: 0) - first
    fun setPosition(position: Int) {
        appState.browseReturn.remove(tab)
        appState.browseFocus[tab] = position
    }
    fun setFocus(index: Int) = setPosition(first + index)
    fun restoreFocus() {
        val restored = appState.browseReturn[tab]?.let { id -> items.indexOfFirst { it.contentId == id } } ?: -1
        when {
            items.isEmpty() -> appState.browseReturn.remove(tab)
            restored >= 0 -> setFocus(restored)
            continuation == null && historyCursor == null -> setFocus(focusNow().coerceAtMost(items.lastIndex.coerceAtLeast(0)))
            focusNow() < items.size - 12 -> appState.browseReturn.remove(tab)
        }
    }
    fun open(index: Int, play: Boolean) {
        val item = items[index]
        appState.browseFocus[tab] = first + index
        appState.browseReturn[tab] = item.contentId
        appState.openCard(item, library?.id, play)
    }
    fun chooseLetter(index: Int) {
        if (index == 0) appState.browsePrefix.remove(tab) else appState.browsePrefix[tab] = alphabet[index]
        appState.browseJump.remove(tab)
        if (index == 0 && first != 0) reload++
        setPosition(0)
        header = false
        letter = null
    }
    fun jumpTo(index: Int) {
        val key = alphabet[index]
        val catalog = initials ?: return
        val position = catalog.position(key)?.takeIf { it in 0 until catalog.total } ?: return
        appState.browsePrefix.remove(tab)
        appState.browseJump[tab] = key
        setPosition(position)
        if (prefix != null || position - first !in items.indices) {
            loading = true
            items = emptyList()
            reload++
        }
        letter = null
        appState.trace("library-jump:$key:position=$position")
    }
    fun switchSection(index: Int) {
        if (index !in sections.indices || section == index) return
        appState.switchSection(tab, index)
    }

    LaunchedEffect(feed) {
        if (feed == null) return@LaunchedEffect
        loading = feed.isLoading
        if (loading) return@LaunchedEffect
        error = feed.error?.toDisplayString()
        if (recommendation != null) appState.discoverFocus = recommendation
        appState.trace("discover:rows=${rows.size}:items=${rows.sumOf { it.items.size }}:ok=${error == null}")
    }
    LaunchedEffect(tab, library?.id, section, filter, prefix, appState.librariesLoading, reload) {
        if (discovery != null) return@LaunchedEffect
        if (!personal && library == null) {
            loading = appState.librariesLoading
            error = appState.librariesError
            return@LaunchedEffect
        }
        loading = true
        error = null
        continuation = null
        historyCursor = null
        watches = emptyMap()
        // Start on a row boundary with room to move up immediately.
        val position = if (jump != null) appState.browseFocus[tab] ?: 0 else 0
        first = if (position < 60) 0 else (position / columns - 3) * columns
        appState.awaitPlaybackStop()
        var result = load(first.takeIf { it > 0 })
        if (first > 0 && result is ApiResult.Success && result.data.items.isEmpty()) {
            // The library may have shrunk since the server built its index.
            first = 0
            setPosition(0)
            appState.browseJump.remove(tab)
            result = load()
        }
        loading = false
        when (result) {
            is ApiResult.Success -> {
                windowCursor = result.data.windowCursor
                total = if (result.data.totalExact == true) result.data.total else 0
                items = result.data.items.filterNot { isEbookLikeLibraryType(it.type) }.distinctBy { it.contentId }
                continuation = result.data.continuation
                restoreFocus()
                appState.trace("library-loaded:$title:count=${items.size}:sort=${filter.sort.name}:prefix=${prefix ?: "all"}:type=${type ?: "all"}")
            }
            else -> error = result.displayError("Couldn't load $title.")
        }
    }

    // Fetch earlier rows as the viewer moves up from a jump. The existing
    // continuation still belongs to the far end of the displayed list.
    val loadEarlier = first > 0 && items.isNotEmpty() && !loading && !earlierFailed && focusNow() < columns * 2
    LaunchedEffect(tab, library?.id, filter, prefix, reload, first, loadEarlier) {
        if (!loadEarlier) return@LaunchedEffect
        val start = (first - 60 / columns * columns).coerceAtLeast(0)
        val page = load(start)
        if (page is ApiResult.Success) {
            val earlier = page.data.items.take(first - start).filterNot { isEbookLikeLibraryType(it.type) }
            val focused = items.getOrNull(focusNow())?.contentId
            items = (earlier + items).distinctBy { it.contentId }
            first = start
            setFocus(items.indexOfFirst { it.contentId == focused }.coerceAtLeast(0))
            appState.trace("library-earlier:$title:start=$first:count=${earlier.size}")
        } else earlierFailed = true
    }

    val loadMore = !loading && error == null && focusNow() >= items.size - 12
    LaunchedEffect(tab, section, filter, prefix, continuation, historyCursor, loadMore) {
        if (!loadMore || (continuation == null && historyCursor == null)) return@LaunchedEffect
        val page = load()
        if (page is ApiResult.Success) {
            items = (items + page.data.items.filterNot { isEbookLikeLibraryType(it.type) }).distinctBy { it.contentId }
            continuation = page.data.continuation
            restoreFocus()
            appState.trace("library-page:$title:count=${items.size}")
        } else error = page.displayError("Couldn't load more titles.")
    }

    val empty = recommendation == null && items.isEmpty()
    fun retry() {
        if (discovery == null) reload++ else discovery.loadRecommendations()
    }
    SideEffect {
        shellInput.handler = handler@{ action ->
            if (personal && action == TvAction.PlayPause && (header || empty)) {
                appState.navigate(AppRoute.Links("Collections"))
                return@handler true
            }
            if (action == TvAction.Options && options != null) {
                appState.navigate(options)
                return@handler true
            }
            if (action == TvAction.Options && recommendation != null && !header) {
                menu = rows[recommendation.row].items[recommendation.column]
                return@handler true
            }
            if (personal && action == TvAction.Options) {
                switchSection((section + 1) % sections.size)
                return@handler true
            }
            if (header && sections.size > 1) {
                when (action) {
                    TvAction.Left -> switchSection(section - 1)
                    TvAction.Right -> switchSection(section + 1)
                    TvAction.Down, TvAction.Select -> {
                        if (alphabetical) {
                            header = false
                            letter = selectedLetter
                        } else if (!empty) header = false else if (error != null) retry()
                    }
                    else -> return@handler false
                }
                return@handler true
            }
            val cursor = letter
            if (cursor != null) {
                when (action) {
                    TvAction.Left -> letter = (cursor - 1).mod(alphabet.size)
                    TvAction.Right -> letter = (cursor + 1).mod(alphabet.size)
                    TvAction.Select -> chooseLetter(cursor)
                    TvAction.PlayPause -> jumpTo(cursor)
                    TvAction.Back -> if (jump != null) return@handler false else letter = null
                    TvAction.Down -> letter = null
                    TvAction.Up -> {
                        letter = null
                        if (sections.size > 1) header = true else return@handler false
                    }
                    else -> return@handler false
                }
                return@handler true
            }
            if (jump != null && action == TvAction.Back) {
                val key = initials?.letterAt(appState.browseFocus[tab] ?: 0) ?: jump
                letter = alphabet.indexOf(key).coerceAtLeast(0)
                return@handler true
            }
            if (alphabetical && action == TvAction.Up && (empty || focusNow() < columns)) {
                if (first > 0 && !empty) earlierFailed = false else letter = selectedLetter
                return@handler true
            }
            if (recommendation != null) {
                val row = recommendation.row
                val col = recommendation.column
                val card = rows[row].items[col]
                when (action) {
                    TvAction.Left -> appState.discoverFocus = rows.select(row, col - 1, home = false)
                    TvAction.Right -> appState.discoverFocus = rows.select(row, col + 1, home = false)
                    TvAction.Up -> if (row == 0) header = true
                        else appState.discoverFocus = rows.select(row - 1, col, home = false)
                    TvAction.Down -> if (row < rows.lastIndex) appState.discoverFocus = rows.select(row + 1, col, home = false)
                    TvAction.Select -> appState.openHomeCard(card, null)
                    TvAction.PlayPause -> appState.openPlayer(card.contentId, null, titleHint = card.title, typeHint = card.type)
                    else -> return@handler false
                }
                return@handler true
            }
            if (empty) {
                if (action == TvAction.Select && !loading) {
                    if (!personal && library == null) appState.loadLibraries() else retry()
                    return@handler true
                }
                if (action == TvAction.Up && sections.size > 1) {
                    header = true
                    return@handler true
                }
                return@handler false
            }
            val index = focusNow().coerceIn(0, items.lastIndex)
            when (action) {
                TvAction.Left -> if (index % columns > 0) setFocus(index - 1)
                TvAction.Right -> if (index < items.lastIndex && index % columns < columns - 1) setFocus(index + 1)
                TvAction.Up -> when {
                    index >= columns -> setFocus(index - columns)
                    sections.size > 1 -> header = true
                    else -> return@handler false
                }
                TvAction.Down -> if (index / columns < items.lastIndex / columns) {
                    setFocus((index + columns).coerceAtMost(items.lastIndex))
                } else if (error != null) {
                    // Clearing the error re-enables paging with the same cursor.
                    error = null
                }
                TvAction.Select -> shellInput.select(items[index], { gridMenu = it }) { open(index, play = false) }
                TvAction.PlayPause -> open(index, play = true)
                else -> return@handler false
            }
            true
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (sections.size > 1) {
            val sectionRow = rememberLazyListState()
            LaunchedEffect(section) { sectionRow.scrollToItem((section - 1).coerceAtLeast(0)) }
            LazyRow(state = sectionRow, contentPadding = PaddingValues(horizontal = 48.dp, vertical = 10.dp)) {
                itemsIndexed(sections) { i, label ->
                    TvPillButton(if (personal) strings[personalLabels[i]] else label, LocalContentFocused.current && header && section == i,
                        { letter = null; header = true; switchSection(i) }, selected = section == i)
                }
            }
        } else {
            Text(strings[when (tab) {
                ShellTab.Movies -> "topBar_movies"
                ShellTab.Shows -> "topBar_series"
                else -> "search_filter_audio"
            }], color = TvColors.OnSurface, style = MaterialTheme.typography.displaySmall,
                modifier = Modifier.padding(horizontal = 48.dp, vertical = 10.dp))
        }
        val hint = "{PlayPause} " + strings[if (header || empty) "library_collections" else "common_play"]
        val actions = if (!header && letter == null && items.getOrNull(focusNow())?.hasTitleActions() == true) {
            "    ·    Hold {Select} ${strings["detail_more_title"]}"
        } else ""
        if (options != null) {
            val info = (listOfNotNull(strings[filter.kind.labelKey].takeIf { filter.kind.mediaType != null }, filter.sort.label(strings)) + filter.facets.selections.map { (facet, values) ->
                "${strings.facetName(facet)}: " + values.joinToString { strings.facetValue(facet, it) }
            }).joinToString("  ·  ")
            val cursor = letter
            val label = when {
                personal -> "$hint    ·    {Options} Sort and filter"
                cursor == 0 -> "{Select} Show all"
                cursor != null -> {
                    val initial = alphabet[cursor]
                    val group = initials?.letters?.firstOrNull { it.letter == initial }
                    when {
                        group != null -> "{Select} Filter   ·   {PlayPause} Jump to $initial   ·   ${group.count.titleCount()}"
                        initials != null -> "No titles under $initial"
                        else -> "{Select} Filter by $initial"
                    }
                }
                tab in appState.browseJump -> "{Back} Initials    ·    {Options} ${strings["filters_title"]}"
                else -> "{Options} ${strings["filters_title"]} / ${strings["library_page_a11ySections"]}"
            }
            Row(Modifier.fillMaxWidth().padding(start = 54.dp, end = 54.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                PromptText(if (LocalContentFocused.current) "$label$actions     ·     $info" else navigationHint(),
                    color = TvColors.SecondaryText,
                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (library != null && !loading && items.isNotEmpty()) {
                    val loaded = first + items.size
                    val count = when {
                        continuation == null -> loaded
                        alphabetical && prefix == null -> initials?.total
                        else -> total
                    }
                    val caption = count?.takeIf { it >= loaded }?.titleCount() ?: "${loaded.groupedCount()}+ titles"
                    Text(caption, color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
                }
            }
        } else if (personal && recommendation == null) {
            PromptText(if (LocalContentFocused.current) "$hint    ·    {Options} Next list$actions" else navigationHint(),
                color = TvColors.SecondaryText, modifier = Modifier.padding(start = 54.dp, bottom = 8.dp))
        }
        if (alphabetical) AlphabetRow(selectedLetter, letter, initials, ::chooseLetter)
        when {
            loading -> LoadingView("Loading $title…")
            recommendation != null -> {
                SectionPreview(appState, rows, recommendation, !header && menu == null && LocalContentFocused.current,
                    options = if (header) "Next list" else strings["detail_more"], header = header, onTranslated = { discovery?.refresh() })
                SectionRows(rows, recommendation, home = false, highlighted = !header && menu == null) { row, col ->
                    header = false
                    appState.discoverFocus = rows.select(row, col, home = false)
                    appState.openHomeCard(rows[row].items[col], null)
                }
            }
            empty -> when {
                error != null -> EmptyView(MediaGlyph.Stack, "Couldn’t load $title", "$error    ·    {Select} Retry")
                prefix != null -> EmptyView(MediaGlyph.Stack, "No titles under $prefix", "{Up} Choose another letter or All")
                filter.facets.hasActiveFilters || filter.kind.mediaType != null ->
                    EmptyView(MediaGlyph.Stack, "No matching titles",
                        if (LocalContentFocused.current) "{Options} Change or reset filters" else "")
                source == "discover" -> EmptyView(MediaGlyph.Compass, "No recommendations yet",
                    "Watch or rate a few titles to get suggestions for this profile.")
                source == "history" -> EmptyView(MediaGlyph.Clock, "No viewing history",
                    "Movies and episodes you watch with this profile will appear here.")
                source == "watchlist" -> EmptyView(MediaGlyph.Bookmark, "Your watchlist is empty",
                    "Select the bookmark on a movie or series to save it for later.")
                source == "favorites" -> EmptyView(MediaGlyph.Heart, "No favorites yet",
                    "Select the heart on a movie or series to add it here.")
                else -> EmptyView(MediaGlyph.Stack, "No titles here yet", "Try another library or switch profiles.")
            }
            else -> {
                error?.let {
                    PromptText("$it    ·    {Down} Retry from the last row", color = TvColors.Error,
                        modifier = Modifier.padding(horizontal = 48.dp))
                }
                if (earlierFailed) {
                    PromptText("Couldn’t load previous titles. {Up} Retry from the first row", color = TvColors.Error,
                        modifier = Modifier.padding(horizontal = 48.dp))
                }
                CatalogGrid(items, focusNow().coerceIn(items.indices), LocalContentFocused.current && !header && letter == null, caption = { item ->
                    watches[item.contentId]?.let { listOfNotNull(item.episodeBadge(), it.caption()).joinToString(" · ") }
                        ?: item.caption()
                }) { index -> open(index, play = false) }
            }
        }
    }
    gridMenu?.let { card ->
        GridCardActions(appState, card, { gridMenu = null }) { updated ->
            val removed = source == "watchlist" && updated.userState?.inWatchlist != true ||
                source == "favorites" && updated.userState?.isFavorite != true
            items = items.mapNotNull { if (it.contentId == card.contentId) updated.takeUnless { removed } else it }
            if (removed) setFocus(focusNow().coerceAtMost(items.lastIndex.coerceAtLeast(0)))
            // The server can hide a finished series or remove a completed movie.
            if (filter.facets.valuesFor(CatalogFacet.WatchStatus).isNotEmpty() ||
                source == "watchlist" && updated.userState?.played != card.userState?.played) reload++
        }
    }
    menu?.let { card ->
        CardActions(appState, card.contentId, card.type, card.title, card.userState,
            close = { menu = null }) { updated ->
            if (updated.notInterested != true) discovery?.refresh()
        }
    }
}

@Composable
private fun SearchContent(appState: SiloAppState, shellInput: ShellContentInput) {
    val strings = LocalStrings.current
    val columns = posterColumns()
    val kinds = appState.searchKinds
    val requestsEnabled by appState.requestsFeature.isEnabled.collectAsState()
    var editing by remember { mutableStateOf(false) }
    val voice = remember { VoiceSearch.configured() }
    var dictating by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    var voiceError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(voiceError) {
        if (voiceError != null) {
            delay(4_000)
            voiceError = null
        }
    }
    var menu by remember(appState.accessRevision) { mutableStateOf<BrowseItem?>(null) }
    val gridState = rememberLazyGridState()
    // Resubmitting unchanged text refreshes all three sources. Paging titles
    // and retrying a failed request lookup must leave the other rows alone.
    var submission by remember { mutableIntStateOf(0) }
    var requestRetry by remember { mutableIntStateOf(0) }
    fun submit(query: String) {
        submission++
        appState.submitSearch(query)
    }
    val people = key(submission, appState.accessRevision) { peopleMatches(appState) }
    val (requests, feedback) = key(submission, requestRetry, appState.accessRevision) { requestMatches(appState, requestsEnabled) }
    val checking = feedback == RequestFeedback.Checking
    val area = appState.searchArea
    val loading = appState.searchLoading
    val results = appState.searchItems
    val rows = buildList {
        add(SearchArea.Field)
        if (results.isNotEmpty()) add(SearchArea.Titles)
        if (!people.isNullOrEmpty()) add(SearchArea.People)
        if (requests.isNotEmpty()) add(SearchArea.Requests)
    }
    fun matches(row: SearchArea) = if (row == SearchArea.People) people.orEmpty() else requests
    fun matchIndex(row: SearchArea) = matches(row).indexOfFirst { it.key == appState.searchMatchKey }.coerceAtLeast(0)
    fun titleIndex() = appState.searchIndex.coerceIn(0, results.lastIndex.coerceAtLeast(0))
    val index = titleIndex()

    // Read loading and rows from the same frame. A fast response can finish
    // between composing empty rows and running this effect.
    LaunchedEffect(area, rows, loading, people == null, checking) {
        if (area in rows || loading || area != appState.searchArea) return@LaunchedEffect
        if (area == SearchArea.People && people == null || area == SearchArea.Requests && checking) return@LaunchedEffect
        if (rows.size > 1 || people != null && !checking) {
            appState.searchArea = rows.getOrNull(1) ?: SearchArea.Field
        }
    }
    LaunchedEffect(index, results.size, columns) {
        if (results.isNotEmpty()) {
            if (index >= results.size - 12) appState.runSearch(more = true)
            gridState.animateScrollToItem(index / columns * columns)
        }
    }
    fun openMatch(match: SearchMatch) {
        appState.searchArea = if (match.route is AppRoute.Requests) SearchArea.Requests else SearchArea.People
        appState.searchMatchKey = match.key
        appState.navigate(match.route)
    }
    fun moveRow(delta: Int) {
        val area = appState.searchArea
        val next = rows.getOrNull(rows.indexOf(area) + delta) ?: return
        appState.searchArea = next
        if (next == SearchArea.Titles && area != SearchArea.Field && titleIndex() / columns != results.lastIndex / columns) {
            appState.searchIndex = results.lastIndex / columns * columns
        }
    }
    if (dictating && voice != null) {
        val focused = LocalWindowInfo.current.isWindowFocused && LocalContentFocused.current
        SideEffect {
            shellInput.handler = { action ->
                if (action == TvAction.Back) dictating = false
                true
            }
        }
        LaunchedEffect(focused) {
            if (focused) {
                val query = voice.recognize(held = { listening }, recorded = { listening = false })
                if (!dictating) return@LaunchedEffect
                when {
                    query == null -> voiceError = "Voice search unavailable. Check your microphone and model."
                    query.isBlank() -> voiceError = "No speech detected. Try again or type a title."
                    else -> submit(query)
                }
            }
            dictating = false
        }
        if (listening) EmptyView(MediaGlyph.Microphone, "Listening…",
            "Up to ${VoiceSearch.MAX_SECONDS} seconds    ·    Release {Select} to search    ·    {Back} Cancel")
        else LoadingView("Recognizing speech…    {Back} Cancel")
        return
    }
    SideEffect {
        shellInput.handler = handler@{ action ->
            if (editing) return@handler false
            voiceError = null
            val area = appState.searchArea
            val index = titleIndex()
            when {
                action == TvAction.PlayPause && appState.searchError != null ->
                    appState.runSearch(more = results.isNotEmpty())
                action == TvAction.PlayPause && feedback == RequestFeedback.Failed -> requestRetry++
                action == TvAction.PlayPause && requestsEnabled ->
                    appState.navigate(AppRoute.Requests(appState.searchQuery, appState.searchKind.mediaType))
                action == TvAction.Options && appState.searchQuery.isNotBlank() ->
                    appState.navigate(AppRoute.Links("People", peopleQuery = appState.searchQuery))
                action == TvAction.Back && area != SearchArea.Field -> appState.searchArea = SearchArea.Field
                action == TvAction.Back && appState.searchQuery.isNotEmpty() -> appState.submitSearch("")
                area == SearchArea.Field -> when (action) {
                    TvAction.Left, TvAction.Right -> {
                        val delta = if (action == TvAction.Left) -1 else 1
                        appState.changeSearchKind(kinds[(kinds.indexOf(appState.searchKind) + delta).mod(kinds.size)])
                    }
                    TvAction.Select -> if (voice == null) editing = true else shellInput.select(
                        tap = { editing = true },
                        held = {
                            listening = true
                            dictating = true
                        },
                        released = { cancelled -> if (cancelled) dictating = false else listening = false },
                    )
                    TvAction.Down -> moveRow(1)
                    else -> return@handler false
                }
                area == SearchArea.Titles -> when (action) {
                    TvAction.Left -> if (index % columns > 0) appState.searchIndex = index - 1
                    TvAction.Right -> if (index < results.lastIndex && index % columns < columns - 1) appState.searchIndex = index + 1
                    TvAction.Up -> if (index >= columns) appState.searchIndex = index - columns else appState.searchArea = SearchArea.Field
                    TvAction.Down -> if (index / columns < results.lastIndex / columns) {
                        appState.searchIndex = (index + columns).coerceAtMost(results.lastIndex)
                    } else moveRow(1)
                    TvAction.Select -> results.getOrNull(index)?.let { item ->
                        shellInput.select(item, { menu = it }) { appState.openCard(item, null) }
                    }
                    else -> return@handler false
                }
                else -> when (action) {
                    TvAction.Up -> moveRow(-1)
                    TvAction.Down -> moveRow(1)
                    TvAction.Left, TvAction.Right -> {
                        val delta = if (action == TvAction.Left) -1 else 1
                        matches(area).getOrNull(matchIndex(area) + delta)?.let { appState.searchMatchKey = it.key }
                    }
                    TvAction.Select -> matches(area).getOrNull(matchIndex(area))?.let(::openMatch)
                    else -> return@handler false
                }
            }
            true
        }
    }

    Box(Modifier.fillMaxSize().padding(start = 48.dp, end = 48.dp, bottom = 10.dp)) {
        Column(Modifier.fillMaxSize()) {
            val fieldFocused = LocalContentFocused.current && area == SearchArea.Field && !editing
            val query = appState.searchQuery
            // Leave room for a full row of large posters above both match rows at 720p.
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Row(
                    Modifier.weight(1f).height(54.dp).clip(RoundedCornerShape(12.dp))
                        .background(TvColors.SubtleSurface)
                        .border(if (fieldFocused) 2.dp else 1.dp, if (fieldFocused) Color.White else TvColors.Outline,
                            RoundedCornerShape(12.dp))
                        .clickable {
                            appState.searchArea = SearchArea.Field
                            editing = true
                        }.padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MediaIcon(MediaGlyph.Search, TvColors.SecondaryText, Modifier.size(24.dp), fill = 0f)
                    Text(
                        text = query.ifBlank { strings["search_placeholder"] }, modifier = Modifier.weight(1f),
                        color = if (query.isBlank()) TvColors.SecondaryText else TvColors.OnSurface,
                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (fieldFocused && voice != null) PromptText("Hold {Select} for voice")
                    if (fieldFocused && query.isNotEmpty()) PromptText("{Back} ${strings["search_clear"]}")
                    if (kinds.size > 1) {
                        val arrows = if (fieldFocused) "{Left}{Right} " else ""
                        PromptText(arrows + strings[appState.searchKind.labelKey], color = TvColors.OnSurface)
                    }
                }
                val count = appState.searchTotal
                val label = when {
                    appState.searchLoading -> strings["search_searching"]
                    appState.searchError != null -> null
                    query.isBlank() -> null
                    results.isEmpty() -> "No matching library titles"
                    appState.searchTotalExact -> if (count == 1) "1 library title" else "${count.groupedCount()} library titles"
                    appState.searchKind == SearchKind.All -> "${results.size.groupedCount()}+ library titles"
                    else -> "About ${count.groupedCount()} library titles"
                }
                if (label != null) Text(label, color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
                if (area == SearchArea.Titles && results.getOrNull(index)?.hasTitleActions() == true) {
                    PromptText("Hold {Select} ${strings["detail_more_title"]}")
                }
                if (LocalContentFocused.current && query.isNotBlank()) PromptText("{Options} ${strings["search_people"]}")
                if (appState.searchError != null) {
                    Text(appState.searchError.orEmpty(), Modifier.widthIn(max = 320.dp), color = TvColors.Error,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    PromptText("{PlayPause} ${strings["common_retry"]}", color = TvColors.Error)
                } else if (feedback == RequestFeedback.Failed) {
                    PromptText("{PlayPause} Retry requests")
                } else if (requestsEnabled) PromptText("{PlayPause} ${strings["menu_requests"]}")
            }
            voiceError?.let { Text(it, color = TvColors.Error) }
            if (query.isBlank()) {
                EmptyView(MediaGlyph.Search, strings["search_library"], "{Select} Type    ·    {Move} Choose a result")
                return@Column
            }
            if (rows.size == 1 && !loading && people != null && !checking && appState.searchError == null) {
                if (feedback == RequestFeedback.Failed) {
                    EmptyView(MediaGlyph.Search, "Couldn't check requests", "{PlayPause} Retry requests    {Select} Edit search")
                } else {
                    val hint = if (feedback == RequestFeedback.Empty) "${feedback.message} " else ""
                    EmptyView(MediaGlyph.Search, strings["library_noMatchesShort"], hint + "Try a different title or name.    {Select} Edit search")
                }
                return@Column
            }
            if (appState.searchItems.isNotEmpty()) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = gridState,
                    modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                    contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 14.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalArrangement = Arrangement.spacedBy(32.dp),
                ) {
                    itemsIndexed(appState.searchItems, key = { _, item -> item.contentId }) { index, item ->
                        val focused = LocalContentFocused.current && area == SearchArea.Titles && appState.searchIndex == index
                        PosterCard(
                            title = item.cardTitle(),
                            image = item.artwork(),
                            mediaType = item.type,
                            focused = focused,
                            caption = item.caption(),
                            status = CardWatchStatus.of(item.userState),
                            progress = item.progressFraction(),
                            overlays = remember(item) { OverlayDataExtractor.fromBrowseItem(item) },
                            onClick = {
                                appState.searchArea = SearchArea.Titles
                                appState.searchIndex = index
                                appState.openCard(item, null)
                            },
                        )
                    }
                }
            }
            SearchMatchRow(SearchArea.People, people.orEmpty(), if (area == SearchArea.People) matchIndex(area) else -1, open = ::openMatch)
            SearchMatchRow(SearchArea.Requests, requests, if (area == SearchArea.Requests) matchIndex(area) else -1, feedback, ::openMatch)
        }
    }

    menu?.let { card -> GridCardActions(appState, card, { menu = null }) }
    if (editing) {
        TvTextEntry(
            title = strings["topBar_search"],
            subTitle = "Search across your libraries",
            initial = appState.searchQuery,
            onSubmit = { value ->
                submit(value)
                editing = false
            },
            onCancel = { editing = false },
        )
    }
}

internal fun SectionItem.progressFraction(): Float? {
    val position = positionSeconds ?: return null
    val duration = durationSeconds ?: return null
    if (duration <= 0.0) return null
    return (position / duration).toFloat().coerceIn(0f, 1f).takeIf { it > 0.005f }
}

internal fun SectionItem.cardTitle() = episodeCardLabel()?.seriesTitle ?: title

internal fun SectionItem.caption() = cardCaption(episodeBadge(), episodeCardLabel()?.episodeTitle, year)

private fun cardCaption(code: String?, episode: String?, year: Int): String? =
    listOfNotNull(code, episode).joinToString(" · ").ifBlank { year.takeIf { it > 0 }?.toString() }

private fun SectionItem.episodeBadge(): String? {
    if (type != "episode") return null
    return EpisodeLabel.englishText(seasonNumber ?: return null, episodeNumber ?: return null, episodeLabels, airDate)
}

@Composable
internal fun SectionItem.artwork(wide: Boolean = false): ArtworkRef? {
    val prefs = LocalSpoilers.current
    val unwatched = type == "episode" && EpisodeSpoilers.isUnwatched(this)
    val poster = posterUrl?.takeUnless { prefs.hidesImage(unwatched, posterIsEpisodeStill) }
        .artworkRef(posterThumbhash) ?: parentPoster()
    val backdrop = backdropUrl?.takeUnless { prefs.hidesImage(unwatched, backdropIsEpisodeStill) }
        .artworkRef(backdropThumbhash) ?: seriesHeroBackdrop()
    return if (wide) backdrop ?: poster else poster ?: backdrop
}

@Composable
internal fun BrowseItem.artwork(): ArtworkRef? {
    val prefs = LocalSpoilers.current
    return posterUrl?.takeUnless { EpisodeSpoilers.hidesBrowseArtwork(this, prefs) }.artworkRef(posterThumbhash)
        ?: seasonPosterUrl.artworkRef(seasonPosterThumbhash)
        ?: seriesPosterUrl.artworkRef(seriesPosterThumbhash)
        ?: backdropUrl?.takeUnless { EpisodeSpoilers.hidesBrowseArtwork(this, prefs, selectBackdrop = true) }
            .artworkRef(backdropThumbhash)
        ?: seriesHeroBackdrop()
}

internal fun BrowseItem.progressFraction(): Float? {
    boxSetCard?.let { return it.watchedFraction }
    val position = positionSeconds ?: return null
    val duration = durationSeconds ?: return null
    if (duration <= 0.0) return null
    return (position / duration).toFloat().coerceIn(0f, 1f).takeIf { it > 0.005f }
}

internal fun BrowseItem.cardTitle() = episodeCardLabel()?.seriesTitle ?: title

private fun BrowseItem.episodeBadge(): String? {
    if (type != "episode") return null
    return EpisodeLabel.englishText(seasonNumber ?: return null, episodeNumber ?: return null, episodeLabels, airDate)
}

internal fun BrowseItem.caption(): String? {
    boxSetCard?.let { return "Box set · ${it.cardCaption().toDisplayString()}" }
    return cardCaption(episodeBadge(), episodeCardLabel()?.episodeTitle, year)
}

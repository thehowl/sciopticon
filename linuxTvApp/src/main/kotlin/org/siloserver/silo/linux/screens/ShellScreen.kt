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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import org.siloserver.silo.catalog.filter.CatalogFilterQueryBuilder
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.LocalSpoilers
import org.siloserver.silo.linux.app.LibraryFilter
import org.siloserver.silo.linux.app.SearchArea
import org.siloserver.silo.linux.app.SearchKind
import org.siloserver.silo.linux.app.ShellTab
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.playback.EpisodeLocation
import org.siloserver.silo.linux.ui.BackdropCard
import org.siloserver.silo.linux.ui.EmptyView
import org.siloserver.silo.linux.ui.LoadingView
import org.siloserver.silo.linux.ui.MediaGlyph
import org.siloserver.silo.linux.ui.PosterCard
import org.siloserver.silo.linux.ui.RemoteImage
import org.siloserver.silo.linux.ui.SciopticonLogo
import org.siloserver.silo.linux.ui.TvActionButton
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvTextEntry
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.linux.ui.TvPanelShape
import org.siloserver.silo.linux.ui.TvPillButton
import org.siloserver.silo.linux.ui.artworkRef
import org.siloserver.silo.linux.ui.titleLogo
import org.siloserver.silo.model.catalog.ArtworkRef
import org.siloserver.silo.model.catalog.BrowseItem
import org.siloserver.silo.model.catalog.parentPoster
import org.siloserver.silo.model.catalog.seriesHeroBackdrop
import org.siloserver.silo.model.catalog.CatalogResponse
import org.siloserver.silo.model.catalog.EpisodeLabel
import org.siloserver.silo.model.catalog.ExternalRatings
import org.siloserver.silo.model.catalog.boxSetCard
import org.siloserver.silo.model.catalog.cardCaption
import org.siloserver.silo.model.catalog.watchedFraction
import org.siloserver.silo.model.navigation.isEbookLikeLibraryType
import org.siloserver.silo.model.section.ResolvedSection
import org.siloserver.silo.model.section.SectionItem
import org.siloserver.silo.model.section.episodeCardLabel
import org.siloserver.silo.model.settings.EpisodeSpoilers
import org.siloserver.silo.overlays.CardWatchStatus
import org.siloserver.silo.overlays.OverlayDataExtractor
import org.siloserver.silo.model.section.cappedForRow
import org.siloserver.silo.model.section.offersExploreAll
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.apiv2.CatalogContinuationV2
import org.siloserver.silo.network.apiv2.HistoryContinuationV2
import org.siloserver.silo.network.apiv2.HistoryWatchV2
import org.siloserver.silo.network.map
import org.siloserver.silo.viewmodel.HomeDismissal
import org.siloserver.silo.viewmodel.HomeViewModel
import org.siloserver.silo.viewmodel.RecommendationsViewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private sealed interface TopItem {
    data object Search : TopItem
    data class Tab(val tab: ShellTab, val label: String) : TopItem
    data object Profile : TopItem
}

internal val LocalContentFocused = compositionLocalOf { true }

internal class ShellContentInput {
    var handler: (TvAction) -> Boolean = { false }
}

@Composable
fun ShellScreen(appState: SiloAppState, onExit: () -> Unit) {
    val topItems = remember(appState.libraries, appState.viewing.showAudio) {
        buildList {
            add(TopItem.Search)
            add(TopItem.Tab(ShellTab.Home, "Home"))
            if (appState.hasMovieLibrary()) add(TopItem.Tab(ShellTab.Movies, "Movies"))
            if (appState.hasShowLibrary()) add(TopItem.Tab(ShellTab.Shows, "Shows"))
            if (appState.viewing.showAudio && appState.librariesFor(ShellTab.Audio).isNotEmpty()) {
                add(TopItem.Tab(ShellTab.Audio, "Audio"))
            }
            add(TopItem.Tab(ShellTab.ForYou, "For You"))
            add(TopItem.Tab(ShellTab.Calendar, "Calendar"))
            add(TopItem.Profile)
        }
    }
    val shellInput = remember { ShellContentInput() }
    var topFocused by remember { mutableStateOf(false) }
    var topIndex by remember { mutableStateOf(1) }
    val requestsEnabled by appState.requestsFeature.isEnabled.collectAsState()
    val partyEnabled = appState.parties.available
    val unread by appState.notifications.unreadCount.collectAsState()
    var menuIndex by remember(requestsEnabled, partyEnabled) { mutableStateOf(0) }
    val updates = appState.updates
    val menuItems = buildList {
        add("Switch profile")
        add(if (unread > 0) "Settings   ·   $unread unread" else "Settings")
        if (requestsEnabled) add("Requests")
        if (partyEnabled) add("Watch Party")
        if (updates.enabled) add(updates.label)
        add("Sign out")
        add("Exit Sciopticon")
    }
    val activeProfile = appState.activeProfile
    val test = appState.viewing.autoTest && LocalWindowInfo.current.isWindowFocused && !updates.installing
    LaunchedEffect(activeProfile?.id, test) {
        if (test && activeProfile != null) appState.connectionTests.run(manual = false)
    }

    fun topIndexForTab(tab: ShellTab): Int = topItems.indexOfFirst {
        if (tab == ShellTab.Search) it is TopItem.Search else it is TopItem.Tab && it.tab == tab
    }.coerceAtLeast(0)

    fun openMenu() {
        menuIndex = 0
        appState.profileMenuOpen = true
    }

    fun selectMenu(index: Int) {
        if (updates.enabled && index == menuItems.lastIndex - 2) {
            updates.activate()
            return
        }
        appState.profileMenuOpen = false
        when (index) {
            0 -> {
                appState.loadProfiles()
                appState.navigate(AppRoute.Profiles)
            }
            1 -> appState.navigate(AppRoute.Settings)
            menuItems.lastIndex -> onExit()
            menuItems.lastIndex - 1 -> appState.signOut()
            else -> if (requestsEnabled && index == 2) appState.navigate(AppRoute.Requests())
                else if (partyEnabled) appState.navigate(AppRoute.Party())
        }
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

    RegisterTvInput { action ->
        if (appState.profileMenuOpen) {
            when (action) {
                TvAction.Up -> menuIndex = (menuIndex - 1).coerceAtLeast(0)
                TvAction.Down -> menuIndex = (menuIndex + 1).coerceAtMost(menuItems.lastIndex)
                TvAction.Select -> selectMenu(menuIndex)
                TvAction.Back, TvAction.Menu -> appState.profileMenuOpen = false
                else -> Unit
            }
            return@RegisterTvInput
        }
        if (action == TvAction.SeekBack || action == TvAction.SeekForward) {
            // Search through Calendar are tabs. The last item opens the profile menu.
            val step = if (action == TvAction.SeekForward) 1 else -1
            activateTop((topIndexForTab(appState.selectedTab) + step).mod(topItems.lastIndex))
            return@RegisterTvInput
        }
        if (topFocused) {
            when (action) {
                TvAction.Left -> topIndex = (topIndex - 1).coerceAtLeast(0)
                TvAction.Right -> topIndex = (topIndex + 1).coerceAtMost(topItems.lastIndex)
                TvAction.Select -> activateTop(topIndex)
                TvAction.Down -> topFocused = false
                TvAction.Back -> topFocused = false
                TvAction.Menu -> openMenu()
                else -> Unit
            }
            return@RegisterTvInput
        }
        val consumed = shellInput.handler(action)
        if (consumed) return@RegisterTvInput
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
            SciopticonLogo(dimmed = !topFocused)
            Spacer(Modifier.width(34.dp))
            topItems.forEachIndexed { index, item ->
                if (item is TopItem.Profile) {
                    Spacer(Modifier.weight(1f))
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
                    val label = if (item is TopItem.Tab) item.label else "Search"
                    TvPillButton(
                        label = label,
                        focused = focused,
                        selected = selected,
                        onClick = {
                            topFocused = true
                            topIndex = index
                            activateTop(index)
                        },
                        modifier = Modifier.padding(horizontal = 3.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            CompositionLocalProvider(
                LocalContentFocused provides (!topFocused && !appState.profileMenuOpen)
            ) {
                when (appState.selectedTab) {
                    ShellTab.Home -> HomeContent(appState, shellInput)
                    ShellTab.Movies -> LibraryContent(appState, ShellTab.Movies, shellInput)
                    ShellTab.Shows -> LibraryContent(appState, ShellTab.Shows, shellInput)
                    ShellTab.Audio -> LibraryContent(appState, ShellTab.Audio, shellInput)
                    ShellTab.ForYou -> LibraryContent(appState, ShellTab.ForYou, shellInput)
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
                menuIndex = menuIndex,
                onSelect = ::selectMenu,
                onDismiss = { appState.profileMenuOpen = false },
            )
        }
    }
}

@Composable
private fun ProfileMenuOverlay(
    appState: SiloAppState,
    menuItems: List<String>,
    menuIndex: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val profile = appState.activeProfile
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
            verticalArrangement = Arrangement.spacedBy(10.dp),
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
                    Text(
                        profile?.name?.take(1)?.uppercase() ?: "?",
                        color = TvColors.OnSurface,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(profile?.name ?: "Profile", color = TvColors.OnSurface, style = MaterialTheme.typography.titleMedium)
                    Text(
                        appState.serverRegistry.activeEntry.value?.displayName ?: "Silo",
                        color = TvColors.SecondaryText,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            menuItems.forEachIndexed { index, item ->
                TvPillButton(
                    label = item,
                    focused = menuIndex == index,
                    onClick = { onSelect(index) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            PromptText(
                "{Move} Move  ·  {Select} Select  ·  {Back} Close",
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

private fun SiloAppState.explore(section: ResolvedSection) {
    navigate(AppRoute.Shelf.Section(section.id, section.title, detailLibrary = section.libraryIdInt))
}

private fun SectionItem.seriesEpisode(): EpisodeLocation? =
    if (type == "episode") EpisodeLocation.from(seriesId, seasonNumber, episodeNumber, contentId) else null

private fun SiloAppState.openHomeCard(item: SectionItem, libraryId: Int?) {
    val episode = item.seriesEpisode()
    if (episode == null) openDetail(item.contentId, libraryId, item.title, item.type)
    else openSeries(episode, libraryId, item.seriesTitle)
}

@Composable
private fun HomeContent(appState: SiloAppState, shellInput: ShellContentInput) {
    val viewModel: HomeViewModel = appState.homeViewModel ?: run {
        LoadingView("Loading Home…")
        return
    }
    val state by viewModel.uiState.collectAsState()
    DisposableEffect(viewModel) {
        viewModel.onShown()
        onDispose { viewModel.onHidden() }
    }
    val sections = remember(state.sections) {
        state.sections.map { section ->
            if (section.isCollectionRow) section.copy(collections = section.collections.filter { it.isOpenable })
            else section.copy(items = section.items.filterNot { isEbookLikeLibraryType(it.type) }).cappedForRow()
        }.filter { it.hasCards }
    }
    val rowListState = rememberLazyListState()
    var menu by remember { mutableStateOf<Pair<ResolvedSection, SectionItem>?>(null) }

    LaunchedEffect(sections) {
        if (sections.isNotEmpty()) {
            appState.trace("home-loaded:rows=" + sections.size + ":items=" + sections.sumOf { it.items.size })
        }
        if (sections.isEmpty()) {
            appState.homeRow = 0
            appState.homeCol = 0
        } else {
            appState.homeRow = appState.homeRow.coerceIn(0, sections.lastIndex)
            appState.homeCol = appState.homeCol.coerceIn(0, sections[appState.homeRow].lastCard)
        }
    }
    LaunchedEffect(appState.homeRow, sections.size) {
        if (sections.isNotEmpty()) {
            rowListState.animateScrollToItem(appState.homeRow.coerceIn(0, sections.lastIndex))
        }
    }

    SideEffect {
        shellInput.handler = handler@{ action ->
            if (sections.isEmpty()) {
                if (action == TvAction.Select) {
                    viewModel.loadSections()
                    return@handler true
                }
                return@handler false
            }
            val rowIndex = appState.homeRow.coerceIn(0, sections.lastIndex)
            val rowItems = sections[rowIndex].items
            val colIndex = appState.homeCol.coerceIn(0, sections[rowIndex].lastCard)
            when (action) {
                TvAction.Up -> {
                    if (rowIndex > 0) {
                        appState.homeRow = rowIndex - 1
                        appState.homeCol = colIndex.coerceAtMost(sections[rowIndex - 1].lastCard)
                        true
                    } else false
                }
                TvAction.Down -> {
                    if (rowIndex < sections.lastIndex) {
                        appState.homeRow = rowIndex + 1
                        appState.homeCol = colIndex.coerceAtMost(sections[rowIndex + 1].lastCard)
                    }
                    true
                }
                TvAction.Left -> {
                    if (colIndex > 0) appState.homeCol = colIndex - 1
                    true
                }
                TvAction.Right -> {
                    if (colIndex < sections[rowIndex].lastCard) appState.homeCol = colIndex + 1
                    true
                }
                TvAction.Select -> {
                    val section = sections[rowIndex]
                    val item = rowItems.getOrNull(colIndex)
                    when {
                        section.isCollectionRow -> appState.openCollection(section.collections[colIndex])
                        item != null -> appState.openHomeCard(item, section.libraryIdInt)
                        section.offersExploreAll -> appState.explore(section)
                    }
                    true
                }
                TvAction.Options -> {
                    rowItems.getOrNull(colIndex)?.let { item ->
                        menu = sections[rowIndex] to item
                        appState.trace("home-actions:open")
                    }
                    true
                }
                TvAction.PlayPause -> {
                    val section = sections[rowIndex]
                    val item = rowItems.getOrNull(colIndex)
                    if (item != null) {
                        appState.openPlayer(
                            contentId = item.contentId,
                            libraryId = section.libraryIdInt,
                            titleHint = item.title,
                            series = item.type == "series",
                        )
                    }
                    true
                }
                else -> false
            }
        }
    }

    when {
        state.isLoading && sections.isEmpty() -> LoadingView("Loading Home…")
        sections.isEmpty() && state.error != null -> {
            Box(Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Text(
                        state.error?.toDisplayString() ?: "Couldn't load Home.",
                        color = TvColors.OnSurface,
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    TvActionButton("Try again", focused = true, primary = true, onClick = { viewModel.refresh() })
                    PromptText("{Select} Retry  ·  {Up} Navigation", color = TvColors.TertiaryText, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        sections.isEmpty() && !state.isLoading -> {
            Box(Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text("Home is empty", color = TvColors.OnSurface, style = MaterialTheme.typography.headlineMedium)
                    Text(
                        if (state.hasHiddenRows) "Show hidden rows in Settings → Home rows."
                        else "Nothing is on your Home rows yet. Watch something or pick a library above.",
                        color = TvColors.SecondaryText,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        }
        else -> Column(Modifier.fillMaxSize()) {
            val current = sections[appState.homeRow.coerceIn(0, sections.lastIndex)]
            HomeSelection(appState, current, appState.homeCol, menu == null && LocalContentFocused.current)
            HomeRailList(sections, appState, rowListState)
        }
    }
    menu?.let { (section, item) ->
        HomeActions(item, section, viewModel) {
            appState.trace("home-actions:closed")
            menu = null
        }
    }
}

@Composable
private fun HomeSelection(app: SiloAppState, section: ResolvedSection, column: Int, focused: Boolean) {
    val item = section.items.getOrNull(column)
    val collection = section.collections.getOrNull(column)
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
            item?.runtime?.takeIf { it > 0 }?.let { add(formatRuntime(it)) }
        }
        item?.contentRating?.takeIf { it.isNotBlank() }?.let(::add)
        if (item != null && item.type != "episode") {
            ExternalRatings.primary(item.ratingImdb, item.ratingTmdb)?.let { add("${it.name} ${it.display}") }
        }
        item?.genres?.firstOrNull { it.isNotBlank() }?.let(::add)
        if (item?.userState?.played == true) add("Watched")
        if (collection != null) add("${collection.itemCount} titles")
    }.joinToString("    ·    ")
    val spoilers = LocalSpoilers.current
    val unwatched = item != null && item.type == "episode" && EpisodeSpoilers.isUnwatched(item)
    val hideText = spoilers.hidesOverview(unwatched)
    val detail = homePreviewDetail(app, item, focused && LocalWindowInfo.current.isWindowFocused,
        translate = section.featured && !hideText)
    val credits = remember(detail) { detail?.homeCredits().orEmpty() }
    val logo = titleLogo((item?.logoUrl ?: detail?.logoUrl).takeIf { app.viewing.titleArt.showTitleArt }, dwellMillis = 180)
    val backdrop = item?.seriesHeroBackdrop() ?: detail?.seriesHeroBackdrop()
        ?: item?.backdropUrl?.takeUnless { spoilers.hidesImage(unwatched, item.backdropIsEpisodeStill) }
            ?.artworkRef(item.backdropThumbhash)
        ?: detail?.backdropUrl?.takeUnless { spoilers.hidesImage(unwatched, detail.backdropIsEpisodeStill) }
            ?.artworkRef(detail.backdropThumbhash)
    val cover = if (backdrop == null) item?.artwork() ?: collection?.posterUrl.artworkRef(collection?.posterThumbhash) else null
    var art by remember { mutableStateOf(backdrop) }
    // Skip artwork requests for titles passed over while holding the stick.
    LaunchedEffect(backdrop) {
        delay(180)
        art = backdrop
    }
    Box(Modifier.fillMaxWidth().height(192.dp)) {
        Crossfade(art, Modifier.matchParentSize(), tween(240), label = "homeBackdrop") { image ->
            if (image != null) {
                Box(Modifier.fillMaxSize()) {
                    RemoteImage(image.url, Modifier.fillMaxWidth(.65f).fillMaxHeight().align(Alignment.CenterEnd),
                        thumbhash = image.thumbhash)
                    Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                        .36f to Color.Black, .61f to Color.Black.copy(alpha = .8f), 1f to Color.Black.copy(alpha = .2f),
                    )).background(Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = .45f), .38f to Color.Transparent, 1f to Color.Black,
                    )))
                }
            }
        }
        if (cover != null && art == null) {
            RemoteImage(cover.url, Modifier.align(Alignment.CenterEnd).padding(end = 76.dp)
                .height(174.dp).width(116.dp).clip(TvPanelShape), thumbhash = cover.thumbhash)
        }
        Column(
            Modifier.align(Alignment.CenterStart).padding(start = 52.dp).width(780.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (logo != null) {
                Image(logo, contentDescription = title, modifier = Modifier.width(420.dp).height(54.dp),
                    alignment = Alignment.CenterStart, contentScale = ContentScale.Fit)
            } else Text(title, style = MaterialTheme.typography.displaySmall, color = TvColors.OnSurface,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (metadata.isNotBlank()) Text(metadata, style = MaterialTheme.typography.bodyMedium,
                color = TvColors.SecondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item != null && !hideText) {
                val updated = detail?.takeIf { !it.overview.isNullOrBlank() && !item.pendingTranslationLanguage.isNullOrBlank() }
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
                    item == null -> "{Select} Open"
                    item.seriesEpisode() != null -> "{Select} Episodes      {PlayPause} Play      {Options} More"
                    else -> "{Select} Details      {PlayPause} Play      {Options} More"
                },
                style = MaterialTheme.typography.labelMedium, color = TvColors.SecondaryText,
            )
        }
    }
}

@Composable
private fun HomeActions(item: SectionItem, section: ResolvedSection, vm: HomeViewModel, close: () -> Unit) {
    var confirm by remember { mutableStateOf<TvOption?>(null) }
    val state = item.userState
    val watched = state?.played == true
    val favorite = state?.isFavorite == true
    val watchlist = state?.inWatchlist == true
    val actions = buildList {
        add(TvOption(if (watchlist) "Remove from Watchlist" else "Add to Watchlist") {
            vm.toggleWatchlist(item.contentId, !watchlist)
            close()
        })
        add(TvOption(if (favorite) "Remove from Favorites" else "Add to Favorites") {
            vm.toggleFavorite(item.contentId, !favorite)
            close()
        })
        val label = if (watched) "Mark unwatched" else "Mark watched"
        add(TvOption(label) {
            confirm = TvOption(label) { vm.setWatched(item.contentId, !watched); close() }
        })
        if (section.sectionType in HomeDismissal.sectionTypes) {
            HomeDismissal.of(item)?.let { dismissal ->
                add(TvOption(dismissal.menuLabel) {
                    confirm = TvOption(dismissal.menuLabel) { vm.dismissFromHome(item); close() }
                })
            }
        }
        add(TvOption("Back", close))
    }
    Box(Modifier.fillMaxSize().background(TvColors.Background)) {
        val pending = confirm
        if (pending == null) {
            TvOptionList(item.title, actions, close)
        } else {
            TvOptionList(item.title, listOf(TvOption("Cancel") { confirm = null }, pending), { confirm = null },
                "${pending.label} for this profile?")
        }
    }
}

@Composable
private fun HomeRailList(
    sections: List<ResolvedSection>,
    appState: SiloAppState,
    rowListState: LazyListState,
) {
    LazyColumn(
        state = rowListState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 10.dp, bottom = 36.dp, start = 44.dp, end = 44.dp),
        verticalArrangement = Arrangement.spacedBy(26.dp),
    ) {
        itemsIndexed(sections, key = { _, section -> section.id }) { rowIndex, section ->
            HomeRow(
                section = section,
                rowIndex = rowIndex,
                appState = appState,
            )
        }
    }
}

@Composable
private fun HomeRow(
    section: ResolvedSection,
    rowIndex: Int,
    appState: SiloAppState,
) {
    val rowState = rememberLazyListState()
    val focusedHere = appState.homeRow == rowIndex
    val progressRow = remember(section.sectionType) {
        val type = section.sectionType.lowercase()
        type.contains("continue") || type.contains("next_up") || type.contains("progress") ||
            type.contains("resume") || type.contains("in_progress")
    }
    LaunchedEffect(focusedHere, appState.homeCol, section.lastCard) {
        if (focusedHere && section.hasCards) {
            rowState.animateScrollToItem((appState.homeCol - 1).coerceAtLeast(0))
        }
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
                        LocalContentFocused.current && focusedHere && appState.homeCol == i,
                        caption = "${card.itemCount} titles", onClick = {
                            appState.homeRow = rowIndex
                            appState.homeCol = i
                            appState.openCollection(card)
                        })
                }
                return@LazyRow
            }
            itemsIndexed(section.items, key = { index, item -> item.contentId + "-" + index }) { colIndex, item ->
                val focused = LocalContentFocused.current && focusedHere && appState.homeCol == colIndex
                val progress = item.progressFraction()
                val episodeBadge = item.episodeBadge()
                val libraryId = section.libraryIdInt
                if (progressRow) {
                    BackdropCard(
                        title = item.cardTitle(),
                        image = item.artwork(wide = true),
                        fallbackLabel = episodeBadge ?: item.title,
                        focused = focused,
                        caption = item.caption(),
                        progress = progress,
                        watched = item.type == "episode" && item.userState?.played == true,
                        overlays = remember(item) { OverlayDataExtractor.fromSectionItem(item) },
                        onClick = {
                            appState.homeRow = rowIndex
                            appState.homeCol = colIndex
                            appState.openHomeCard(item, libraryId)
                        },
                    )
                } else {
                    PosterCard(
                        title = item.cardTitle(),
                        image = item.artwork(),
                        mediaType = item.type,
                        focused = focused,
                        caption = item.caption(),
                        progress = progress,
                        badge = episodeBadge,
                        status = CardWatchStatus.of(item.userState),
                        overlays = remember(item) { OverlayDataExtractor.fromSectionItem(item) },
                        onClick = {
                            appState.homeRow = rowIndex
                            appState.homeCol = colIndex
                            appState.openHomeCard(item, libraryId)
                        },
                    )
                }
            }
            if (section.offersExploreAll) item {
                val focused = LocalContentFocused.current && focusedHere && appState.homeCol == section.items.size
                val open = {
                    appState.homeRow = rowIndex
                    appState.homeCol = section.items.size
                    appState.explore(section)
                }
                if (progressRow) BackdropCard("Explore all", null, focused, onClick = open)
                else PosterCard("Explore all", null, focused, onClick = open)
            }
        }
    }
}

private fun HistoryWatchV2.caption(): String {
    val date = runCatching {
        Instant.parse(watchedAt).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MMM d, yyyy"))
    }.getOrNull()
    return listOfNotNull(date, if (completed) "Watched" else "In progress").joinToString(" · ")
}

@Composable
private fun DiscoverRows(
    rows: List<ResolvedSection>,
    row: Int,
    col: Int,
    focused: Boolean,
    open: (ResolvedSection, Int) -> Unit,
) {
    val list = rememberLazyListState()
    LaunchedEffect(row) { list.animateScrollToItem(row) }
    LazyColumn(
        state = list,
        contentPadding = PaddingValues(start = 44.dp, end = 44.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        itemsIndexed(rows, key = { _, section -> section.id }) { i, section ->
            val cards = rememberLazyListState()
            LaunchedEffect(row, col) {
                if (i == row) cards.animateScrollToItem((col - 1).coerceIn(0, section.items.lastIndex))
            }
            Column {
                Text(section.title, modifier = Modifier.padding(start = 9.dp, bottom = 6.dp),
                    color = TvColors.OnSurface, style = MaterialTheme.typography.headlineMedium)
                LazyRow(state = cards, horizontalArrangement = Arrangement.spacedBy(18.dp),
                    contentPadding = PaddingValues(horizontal = 9.dp, vertical = 11.dp)) {
                    itemsIndexed(section.items) { j, item ->
                        PosterCard(item.cardTitle(), item.artwork(),
                            LocalContentFocused.current && focused && i == row && j == col,
                            mediaType = item.type,
                            caption = item.caption(), progress = item.progressFraction(), badge = item.episodeBadge(),
                            status = CardWatchStatus.of(item.userState),
                            overlays = remember(item) { OverlayDataExtractor.fromSectionItem(item) },
                            onClick = { open(section, j) })
                    }
                }
            }
        }
    }
}

@Composable
private fun AlphabetRow(selected: Int, focused: Int?, choose: (Int) -> Unit) {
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
                Text(text, color = if (active) TvColors.FocusedContent else TvColors.OnSurface,
                    style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

private val alphabet = listOf("All", "#") + ('A'..'Z').map { it.toString() }

@Composable
private fun LibraryContent(appState: SiloAppState, tab: ShellTab, shellInput: ShellContentInput) {
    val columns = posterColumns()
    val personal = tab == ShellTab.ForYou
    val choices = remember(appState.libraries, tab) {
        appState.librariesFor(tab)
    }
    val sections = if (personal) listOf("Watchlist", "Favorites", "History", "Discover") else choices.map { it.name }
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
    val selectedLetter = alphabet.indexOf(prefix).coerceAtLeast(0)
    var letter by remember(tab, section, filter) { mutableStateOf<Int?>(null) }
    val type = when {
        personal -> filter.kind.mediaType
        library?.type == "mixed" -> if (tab == ShellTab.Movies) "movie" else "series"
        else -> null
    }
    val title = if (personal) sections[section] else tab.name
    val discovery = if (source == "discover") remember { RecommendationsViewModel(appState.recommendations) } else null
    DisposableEffect(discovery) { onDispose { discovery?.viewModelScope?.cancel() } }
    val feed = discovery?.uiState?.collectAsState()?.value
    val rows = remember(feed?.sections) {
        feed?.sections.orEmpty().map { row ->
            row.copy(items = row.items.filterNot { isEbookLikeLibraryType(it.type) })
        }.filter { it.items.isNotEmpty() }
    }
    val rowIndex = rows.indexOfFirst { it.id == appState.discoverRow }.coerceAtLeast(0)
    val current = rows.getOrNull(rowIndex)
    var header by remember(tab) { mutableStateOf(personal && tab !in appState.browseFocus) }
    var reload by remember(tab) { mutableStateOf(0) }
    var loading by remember(tab, section, prefix) { mutableStateOf(true) }
    var error by remember(tab, section, prefix) { mutableStateOf<String?>(null) }
    var items by remember(tab, section, prefix) { mutableStateOf<List<BrowseItem>>(emptyList()) }
    var continuation by remember(tab, section, prefix) { mutableStateOf<CatalogContinuationV2?>(null) }
    var historyCursor by remember(tab, section) { mutableStateOf<HistoryContinuationV2?>(null) }
    var watches by remember(tab, section) { mutableStateOf(emptyMap<String, HistoryWatchV2>()) }
    suspend fun load(): ApiResult<CatalogResponse> {
        if (source == "history") {
            return appState.personalDataRepository.listHistory(historyCursor).map { page ->
                watches = watches + page.items.associate { it.item.contentId to it.watch }
                historyCursor = page.continuation
                CatalogResponse(items = page.items.map { it.item })
            }
        }
        return appState.catalogRepository.browse(
            source = source, libraryId = library?.id, mediaType = type, continuation = continuation, limit = 60,
            namePrefix = prefix,
            sort = filter.sort.field, order = filter.sort.order,
            queryGroups = CatalogFilterQueryBuilder.buildGroups(filter.facets),
            match = filter.facets.takeIf { it.hasActiveFilters }?.let(CatalogFilterQueryBuilder::matchParam),
        )
    }
    fun focusNow() = appState.browseFocus[tab] ?: 0
    fun setFocus(index: Int) { appState.browseFocus[tab] = index }
    fun chooseLetter(index: Int) {
        if (index == 0) appState.browsePrefix.remove(tab) else appState.browsePrefix[tab] = alphabet[index]
        setFocus(0)
        header = false
        letter = null
    }
    fun switchSection(index: Int) {
        if (index !in sections.indices || section == index) return
        appState.browsePrefix.remove(tab)
        appState.browseSection[tab] = index
        if (personal) appState.discoverRow = null
        setFocus(0)
    }

    LaunchedEffect(feed) {
        if (feed == null) return@LaunchedEffect
        loading = feed.isLoading
        if (loading) return@LaunchedEffect
        error = feed.error?.toDisplayString()
        setFocus(focusNow().coerceIn(0, current?.items?.lastIndex ?: 0))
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
        val result = load()
        loading = false
        when (result) {
            is ApiResult.Success -> {
                items = result.data.items.filterNot { isEbookLikeLibraryType(it.type) }
                continuation = result.data.continuation
                if (items.isNotEmpty() && continuation == null && historyCursor == null) setFocus(focusNow().coerceIn(0, items.lastIndex))
                appState.trace("library-loaded:$title:count=${items.size}:sort=${filter.sort.name}:prefix=${prefix ?: "all"}:type=${type ?: "all"}")
            }
            else -> error = result.displayError("Couldn't load $title.")
        }
    }

    val loadMore = !loading && focusNow() >= items.size - 12
    LaunchedEffect(tab, section, filter, prefix, continuation, historyCursor, loadMore) {
        if (!loadMore || (continuation == null && historyCursor == null)) return@LaunchedEffect
        val page = load()
        if (page is ApiResult.Success) {
            items = (items + page.data.items.filterNot { isEbookLikeLibraryType(it.type) }).distinctBy { it.contentId }
            continuation = page.data.continuation
            if (continuation == null && historyCursor == null) setFocus(focusNow().coerceAtMost(items.lastIndex.coerceAtLeast(0)))
        } else error = page.displayError("Couldn't load more titles.")
    }

    val empty = current == null && items.isEmpty()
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
                    TvAction.Back, TvAction.Down -> letter = null
                    TvAction.Up -> {
                        letter = null
                        if (sections.size > 1) header = true else return@handler false
                    }
                    else -> return@handler false
                }
                return@handler true
            }
            if (alphabetical && action == TvAction.Up && (empty || focusNow() < columns)) {
                letter = selectedLetter
                return@handler true
            }
            if (current != null) {
                val col = focusNow().coerceIn(0, current.items.lastIndex)
                val card = current.items[col]
                when (action) {
                    TvAction.Left -> setFocus((col - 1).coerceAtLeast(0))
                    TvAction.Right -> setFocus((col + 1).coerceAtMost(current.items.lastIndex))
                    TvAction.Up, TvAction.Down -> {
                        val next = rowIndex + if (action == TvAction.Up) -1 else 1
                        if (next < 0) header = true
                        rows.getOrNull(next)?.let { row ->
                            appState.discoverRow = row.id
                            setFocus(col.coerceAtMost(row.items.lastIndex))
                        }
                    }
                    TvAction.Select -> appState.openHomeCard(card, null)
                    TvAction.PlayPause -> appState.openPlayer(card.contentId, null, titleHint = card.title, series = card.type == "series")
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
            val item = items[index]
            when (action) {
                TvAction.Left -> if (index % columns > 0) setFocus(index - 1)
                TvAction.Right -> if (index < items.lastIndex && index % columns < columns - 1) setFocus(index + 1)
                TvAction.Up -> when {
                    index >= columns -> setFocus(index - columns)
                    sections.size > 1 -> header = true
                    else -> return@handler false
                }
                TvAction.Down -> if (index / columns < items.lastIndex / columns) setFocus((index + columns).coerceAtMost(items.lastIndex))
                TvAction.Select, TvAction.PlayPause -> appState.openCard(item, library?.id, action == TvAction.PlayPause)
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
                    TvPillButton(label, LocalContentFocused.current && header && section == i,
                        { letter = null; header = true; switchSection(i) }, selected = section == i)
                }
            }
        } else {
            Text(title, color = TvColors.OnSurface, style = MaterialTheme.typography.displaySmall,
                modifier = Modifier.padding(horizontal = 48.dp, vertical = 10.dp))
        }
        val hint = if (header || empty) "{PlayPause} Collections" else "{PlayPause} Play"
        if (options != null) {
            val info = (listOfNotNull(filter.kind.label.takeIf { filter.kind.mediaType != null }, filter.sort.label) + filter.facets.selections.map { (facet, values) ->
                "${facet.label}: " + values.joinToString { facetLabel(facet, it) }
            }).joinToString("  ·  ")
            val label = if (personal) "$hint    ·    {Options} Sort and filter" else "{Options} Filters and sections"
            PromptText("$label     ·     $info", color = TvColors.SecondaryText,
                modifier = Modifier.padding(start = 54.dp, bottom = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else if (personal) {
            PromptText("$hint    ·    {Options} Next list", color = TvColors.SecondaryText, modifier = Modifier.padding(start = 54.dp, bottom = 8.dp))
        }
        if (alphabetical) AlphabetRow(selectedLetter, letter, ::chooseLetter)
        when {
            loading -> LoadingView("Loading $title…")
            current != null -> DiscoverRows(rows, rowIndex, focusNow(), !header) { row, col ->
                appState.discoverRow = row.id
                setFocus(col)
                appState.openHomeCard(row.items[col], null)
            }
            empty -> when {
                error != null -> EmptyView(MediaGlyph.Stack, "Couldn’t load $title", "$error    ·    {Select} Retry")
                prefix != null -> EmptyView(MediaGlyph.Stack, "No titles under $prefix", "{Up} Choose another letter or All")
                filter.facets.hasActiveFilters || filter.kind.mediaType != null ->
                    EmptyView(MediaGlyph.Stack, "No matching titles", "{Options} Change or reset filters")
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
                error?.let { Text(it, color = TvColors.Error, modifier = Modifier.padding(horizontal = 48.dp)) }
                CatalogGrid(items, focusNow(), LocalContentFocused.current && !header && letter == null, caption = { item ->
                    watches[item.contentId]?.let { listOfNotNull(item.episodeBadge(), it.caption()).joinToString(" · ") }
                        ?: item.caption()
                }) { index ->
                    setFocus(index)
                    appState.openCard(items[index], library?.id)
                }
            }
        }
    }
}

@Composable
private fun SearchContent(appState: SiloAppState, shellInput: ShellContentInput) {
    val columns = posterColumns()
    val kinds = appState.searchKinds
    val requestsEnabled by appState.requestsFeature.isEnabled.collectAsState()
    var editing by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val people = peopleMatches(appState)
    val requests = requestMatches(appState, requestsEnabled)
    val area = appState.searchArea
    val results = appState.searchItems
    val rows = buildList {
        add(SearchArea.Field)
        if (results.isNotEmpty()) add(SearchArea.Titles)
        if (!people.isNullOrEmpty()) add(SearchArea.People)
        if (!requests.isNullOrEmpty()) add(SearchArea.Requests)
    }
    val matches = if (area == SearchArea.People) people.orEmpty() else requests.orEmpty()
    val matchIndex = matches.indexOfFirst { it.key == appState.searchMatchKey }.coerceAtLeast(0)
    val index = appState.searchIndex.coerceIn(0, results.lastIndex.coerceAtLeast(0))

    // Late matches never take focus from an existing result or from the editor.
    LaunchedEffect(area, rows, appState.searchLoading, people == null, requests == null) {
        if (area in rows || appState.searchLoading) return@LaunchedEffect
        if (area == SearchArea.People && people == null || area == SearchArea.Requests && requests == null) return@LaunchedEffect
        if (rows.size > 1 || people != null && requests != null) {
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
        val next = rows.getOrNull(rows.indexOf(area) + delta) ?: return
        appState.searchArea = next
        if (next == SearchArea.Titles && area != SearchArea.Field && index / columns != results.lastIndex / columns) {
            appState.searchIndex = results.lastIndex / columns * columns
        }
    }
    SideEffect {
        shellInput.handler = handler@{ action ->
            if (editing) return@handler false
            when {
                action == TvAction.PlayPause && appState.searchError != null ->
                    appState.runSearch(more = results.isNotEmpty())
                action == TvAction.PlayPause && requestsEnabled ->
                    appState.navigate(AppRoute.Requests(appState.searchQuery, appState.searchKind.mediaType?.takeIf { it.isRequestType() }))
                action == TvAction.Options && appState.searchQuery.isNotBlank() ->
                    appState.navigate(AppRoute.Links("People", peopleQuery = appState.searchQuery))
                action == TvAction.Back && area != SearchArea.Field -> appState.searchArea = SearchArea.Field
                action == TvAction.Back && appState.searchQuery.isNotEmpty() -> appState.submitSearch("")
                area == SearchArea.Field -> when (action) {
                    TvAction.Left, TvAction.Right -> {
                        val delta = if (action == TvAction.Left) -1 else 1
                        appState.changeSearchKind(kinds[(kinds.indexOf(appState.searchKind) + delta).mod(kinds.size)])
                    }
                    TvAction.Select -> editing = true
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
                    TvAction.Select -> results.getOrNull(index)?.let { appState.openCard(it, null) }
                    else -> return@handler false
                }
                else -> when (action) {
                    TvAction.Up -> moveRow(-1)
                    TvAction.Down -> moveRow(1)
                    TvAction.Left, TvAction.Right -> {
                        val delta = if (action == TvAction.Left) -1 else 1
                        matches.getOrNull(matchIndex + delta)?.let { appState.searchMatchKey = it.key }
                    }
                    TvAction.Select -> matches.getOrNull(matchIndex)?.let(::openMatch)
                    else -> return@handler false
                }
            }
            true
        }
    }

    Box(Modifier.fillMaxSize().padding(start = 48.dp, end = 48.dp, bottom = 16.dp)) {
        Column(Modifier.fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                Text("Search", color = TvColors.OnSurface, style = MaterialTheme.typography.displaySmall)
                if (kinds.size > 1) {
                    val arrows = if (area == SearchArea.Field && !editing) "{Left}{Right} " else ""
                    PromptText(arrows + appState.searchKind.label, color = TvColors.OnSurface)
                }
                if (appState.searchQuery.isNotBlank()) PromptText("{Options} People", color = TvColors.SecondaryText)
                if (requestsEnabled && appState.searchError == null) PromptText("{PlayPause} Requests", color = TvColors.SecondaryText)
            }
            Spacer(Modifier.height(14.dp))
            val fieldFocused = LocalContentFocused.current && area == SearchArea.Field && !editing
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .border(
                        if (fieldFocused) 2.dp else 1.dp,
                        if (fieldFocused) Color.White else TvColors.Outline,
                        RoundedCornerShape(12.dp),
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        appState.searchArea = SearchArea.Field
                        editing = true
                    }
                    .padding(horizontal = 18.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (fieldFocused && appState.searchQuery.isNotEmpty()) {
                    PromptText("{Back} Clear", Modifier.align(Alignment.CenterEnd), color = TvColors.SecondaryText)
                }
                Text(
                    modifier = Modifier.padding(end = if (fieldFocused) 124.dp else 0.dp),
                    text = appState.searchQuery.ifBlank { "Search ${appState.searchKind.label.lowercase()}" },
                    color = if (appState.searchQuery.isBlank()) TvColors.TertiaryText else TvColors.OnSurface,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (appState.searchLoading) {
                    Text("Searching…", color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
                } else if (appState.searchError != null) {
                    PromptText(appState.searchError!! + "   ·   {PlayPause} Retry", color = TvColors.Error, style = MaterialTheme.typography.bodyMedium)
                } else if (appState.searchQuery.isNotBlank()) {
                    val count = appState.searchTotal
                    val label = when {
                        results.isEmpty() -> "No matching library titles"
                        appState.searchTotalExact -> if (count == 1) "1 library title" else "$count library titles"
                        appState.searchKind == SearchKind.All -> "${results.size}+ library titles"
                        else -> "About $count library titles"
                    }
                    Text(label, color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
                } else {
                    PromptText(
                        "{Select} Type    ·    {Move} Choose a result",
                        color = TvColors.TertiaryText,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            if (appState.searchItems.isNotEmpty()) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = gridState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 13.dp, bottom = 30.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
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
            SearchMatchRow(SearchArea.People, people.orEmpty(), if (area == SearchArea.People) matchIndex else -1, ::openMatch)
            SearchMatchRow(SearchArea.Requests, requests.orEmpty(), if (area == SearchArea.Requests) matchIndex else -1, ::openMatch)
        }
    }

    if (editing) {
        TvTextEntry(
            title = "Search",
            subTitle = "Search across your libraries",
            initial = appState.searchQuery,
            onSubmit = { value ->
                appState.submitSearch(value)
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

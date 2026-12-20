package org.siloserver.silo.linux.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.siloserver.silo.catalog.filter.CatalogFacet
import org.siloserver.silo.catalog.filter.CatalogFilterState
import org.koin.core.Koin
import org.siloserver.silo.common.i18n.SharedPlural
import org.siloserver.silo.common.i18n.SharedString
import org.siloserver.silo.common.i18n.UiText
import org.siloserver.silo.domain.MediaActionsCoordinator
import org.siloserver.silo.linux.platform.DesktopCleartextConsent
import org.siloserver.silo.linux.platform.DesktopLanguage
import org.siloserver.silo.linux.platform.AppUpdates
import org.siloserver.silo.linux.playback.EpisodeLocation
import org.siloserver.silo.linux.playback.PhoneLaunch
import org.siloserver.silo.linux.playback.VersionTracks
import org.siloserver.silo.linux.playback.VideoFileChange
import org.siloserver.silo.linux.playback.VideoSelections
import org.siloserver.silo.model.auth.isPasswordChangeRequired
import org.siloserver.silo.model.catalog.BrowseItem
import org.siloserver.silo.model.catalog.CastMember
import org.siloserver.silo.model.catalog.ItemDetail
import org.siloserver.silo.model.catalog.TrailerRailEntry
import org.siloserver.silo.model.catalog.toSearchCard
import org.siloserver.silo.model.feature.RequestsFeatureStore
import org.siloserver.silo.model.navigation.MediaMode
import org.siloserver.silo.model.navigation.tvMediaModeForLibraryType
import org.siloserver.silo.model.navigation.isAudiobookLikeLibraryType
import org.siloserver.silo.model.navigation.isEbookLikeLibraryType
import org.siloserver.silo.model.personal.UserLibrary
import org.siloserver.silo.model.profile.Profile
import org.siloserver.silo.model.profile.ProfilesResponse
import org.siloserver.silo.model.profile.authorizedProfileToken
import org.siloserver.silo.model.request.RequestMediaResult
import org.siloserver.silo.model.section.ResolvedSection
import org.siloserver.silo.model.section.SectionCollectionCard
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.model.server.ServerEntry
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.api.PersonalDataApi
import org.siloserver.silo.network.api.ProfileApi
import org.siloserver.silo.network.apiv2.ApiV2Probe
import org.siloserver.silo.network.apiv2.ApiV2ProbeResult
import org.siloserver.silo.network.apiv2.PlaybackV2Api
import org.siloserver.silo.repository.NotificationsRepository
import org.siloserver.silo.network.ServerRegistry
import org.siloserver.silo.network.StaleProfileReport
import org.siloserver.silo.repository.ServerIdentityRepository
import org.siloserver.silo.network.TokenManager
import org.siloserver.silo.network.requiresApproval
import org.siloserver.silo.network.apiv2.CatalogContinuationV2
import org.siloserver.silo.repository.AccountProfilesRefresher
import org.siloserver.silo.repository.AuthRepository
import org.siloserver.silo.repository.ExternalSignInRepository
import org.siloserver.silo.viewmodel.WatchPartyItem
import org.siloserver.silo.watchtogether.WatchPartyPlaybackContext
import org.siloserver.silo.repository.CONTRACT_PROVEN_BY_V2_RESPONSE
import org.siloserver.silo.repository.CalendarRepository
import org.siloserver.silo.repository.CatalogRepository
import org.siloserver.silo.repository.BOX_SET_SEARCH_GRACE_MILLIS
import org.siloserver.silo.repository.CollectionRepository
import org.siloserver.silo.repository.DeviceLoginRepository
import org.siloserver.silo.repository.PersonalDataRepository
import org.siloserver.silo.repository.PlaybackRepository
import org.siloserver.silo.repository.ProfileCommitResult
import org.siloserver.silo.repository.HiddenLibrariesStore
import org.siloserver.silo.repository.HomeLayoutChanges
import org.siloserver.silo.repository.HomeRealtimeCoordinator
import org.siloserver.silo.repository.ProfileHomeLayoutRepository
import org.siloserver.silo.repository.ProfileRepository
import org.siloserver.silo.repository.ProfileVerificationRecovery
import org.siloserver.silo.repository.SettingsRepository
import org.siloserver.silo.repository.RecommendationRepository
import org.siloserver.silo.repository.RequestsRepository
import org.siloserver.silo.repository.SubtitlesRepository
import org.siloserver.silo.repository.SectionRepository
import org.siloserver.silo.viewmodel.HomeViewModel
import org.siloserver.silo.viewmodel.CalendarViewModel
import org.siloserver.silo.viewmodel.ProgressDismissals

enum class ShellTab(val labelKey: String) {
    Home("topBar_home"), Movies("topBar_movies"), Shows("topBar_series"),
    Music("topBar_music"), Audio("topBar_audiobooks"), ForYou("topBar_forYou"),
    Calendar("topBar_calendar"), Search("topBar_search"),
}

enum class SearchArea { Field, Titles, People, Requests }

enum class SearchKind(val labelKey: String, val mediaType: String?) {
    All("search_filter_all", null), Movies("topBar_movies", "movie"), Series("topBar_series", "series"),
    Audiobooks("search_filter_audiobooks", "audiobook"),
}

data class LibraryFilter(
    val sort: LibrarySort = LibrarySort.Default,
    val facets: CatalogFilterState = CatalogFilterState(),
    val kind: SearchKind = SearchKind.All,
)

data class ShelfLink(val page: AppRoute.Shelf, val poster: String?, val caption: String?, val thumbhash: String? = null)
data class BookIndex(val libraryId: Int, val field: String)
data class CalendarReturn(val calendar: CalendarViewModel, val contentId: String, val index: Int)
internal enum class DetailRow { BoxSet, Collections, Extras, Parts, BookSeries, Narrations, Author, Similar }
internal data class DetailPosterFocus(val row: DetailRow, val key: String)
internal data class SectionFocus(
    val sectionId: String,
    val key: String?,
    val row: Int,
    val column: Int,
    val seriesId: String? = null,
)

sealed interface AppRoute {
    class Links(
        val title: String,
        val cards: List<ShelfLink> = emptyList(),
        val peopleQuery: String? = null,
        val castLookup: Boolean = false,
        val books: BookIndex? = null,
    ) : AppRoute {
        var focus by mutableStateOf(0)
        var collectionGroup by mutableStateOf<String?>(null)
        var returnCollection: String? = null
        var returnPerson: Long? = null
    }
    class LibraryOptions(val title: String, val library: UserLibrary?, val collection: Shelf.Collection? = null) : AppRoute {
        val source = collection?.source ?: if (library == null) title.lowercase() else null
        val filterId = library?.id?.toString() ?: requireNotNull(source)
        var focus by mutableStateOf(0)
        var recommended by mutableStateOf(false)
        internal var rowFocus by mutableStateOf<SectionFocus?>(null)
        internal var dismissals: ProgressDismissals? = null
    }
    class Extras(val libraryId: Int?, val entries: List<TrailerRailEntry>) : AppRoute {
        var focus = 0
    }
    sealed class Shelf(val title: String, val libraryId: Int?) : AppRoute {
        var focus by mutableStateOf(0)
        sealed class Grid(title: String, library: Int?) : Shelf(title, library) {
            var returnContentId: String? = null
        }
        class Section(
            val id: String, title: String, library: Int? = null, val detailLibrary: Int? = library,
            val mediaScope: String? = null,
            val profileItems: List<BrowseItem>? = null,
            val sectionType: String,
            val progressMode: MediaMode? = null,
        ) : Grid(title, library)
        class Collection(
            val id: String, title: String, library: Int?, val personal: Boolean, val mediaScope: String? = null,
        ) : Grid(title, library) {
            val source = if (personal) "user_collection" else "library_collection"
            var filter = LibraryFilter()
        }
        class BoxSet(val id: String, title: String, val library: String) : Shelf(title, library.toIntOrNull()) {
            // Null puts focus on Play, including when returning from the next movie.
            var movieId by mutableStateOf<String?>(null)
        }
        class Person(val id: Long, name: String) : Grid(name, null) {
            var mediaType by mutableStateOf<String?>(null)
            var works: Set<String>? = null
        }
        class Books(val index: BookIndex, name: String) : Grid(name, index.libraryId)
        class Similar(title: String, val items: List<BrowseItem>) : Grid("More like $title", null)
    }
    data object Starting : AppRoute
    data object Returning : AppRoute
    data object ServerSetup : AppRoute
    data class Login(val serverUrl: String, val savedAccountId: String? = null) : AppRoute
    data object SetupAdmin : AppRoute
    data object PasswordChange : AppRoute
    data object Profiles : AppRoute
    data object ManageProfiles : AppRoute
    data class AddProfile(val fromPicker: Boolean) : AppRoute
    data object AddAccount : AppRoute
    data object AddServer : AppRoute
    data object Shell : AppRoute
    data class Detail(
        val contentId: String,
        val libraryId: Int?,
        val titleHint: String? = null,
        val typeHint: String? = null,
        val returnSeason: Int? = null,
        val returnEpisodeId: String? = null,
        val preview: ItemDetail? = null,
        val fromRecommendation: Boolean = false,
        val unavailableSeriesId: String? = null,
    ) : AppRoute {
        // A redirect already fetched the parent. Consume it once, then refresh normally on return.
        internal var resolvedSeries: ItemDetail? = null
        var returnCast: CastMember? = null
        internal var returnPoster: DetailPosterFocus? = null
        var returnBookList: String? = null
        var returnBookMenu = 0
        var returnBookIndex = 0
    }
    data class Player(
        val contentId: String,
        val libraryId: Int?,
        val fileId: Int? = null,
        val startPosition: Double? = null,
        val titleHint: String? = null,
        val typeHint: String? = null,
        val party: WatchPartyPlaybackContext? = null,
        val shuffle: org.siloserver.silo.playback.ShufflePlayback? = null,
        val automaticStarts: Int = 0,
        val versionTracks: VersionTracks? = null,
        val selections: VideoSelections? = null,
        val fileChange: VideoFileChange? = null,
        val phoneLaunch: PhoneLaunch? = null,
        val editionId: String? = null,
    ) : AppRoute
    data object ReceiveVideo : AppRoute
    data class Party(val item: WatchPartyItem? = null) : AppRoute
    data object Experimental : AppRoute
    data object Settings : AppRoute
    data object HomeRows : AppRoute
    data object Accounts : AppRoute
    data class Forget(val server: ServerEntry, val account: AccountEntry?) : AppRoute
    data object Connection : AppRoute
    class Notifications : AppRoute {
        var focusedId: String? = null
    }
    data object PairDevice : AppRoute
    data class Requests(val query: String = "", val mediaType: String? = null, val detail: RequestMediaResult? = null) : AppRoute
}

internal fun Int.groupedCount() = "%,d".format(this)

internal fun Int.titleCount() = if (this == 1) "1 title" else "${groupedCount()} titles"

private fun UiText.Key.textArg(index: Int = 0) = (args[index] as UiText).toDisplayString()

fun UiText.toDisplayString(): String = when (this) {
    is UiText.Raw -> text
    is UiText.Key -> when (key) {
        SharedString.NetworkError, SharedString.NetworkErrorPleaseCheck, SharedString.NetworkErrorDetail -> "Network error. Check your connection."
        SharedString.RequestTimeout -> "The server took too long to respond."
        SharedString.RowLoadFailed -> "Couldn’t load the section."
        SharedString.RowSignedOut -> "Please sign in again."
        SharedString.CollectionsLoadFailed -> "Couldn’t load collections."
        SharedString.CollectionsUngrouped -> "Ungrouped"
        SharedString.ProfileLibrariesFailed -> "Couldn’t load libraries."
        SharedString.ProfileLibrariesFailedReason -> "Couldn’t load libraries. ${(args.first() as UiText).toDisplayString()}"
        SharedString.ProfileCeilingAny -> "Can watch titles of any rating."
        SharedString.ProfileCeiling -> "Can watch titles rated ${args.first()} and below."
        SharedString.RequestUnconfirmedSubmit -> "Couldn't confirm the request. Check its status before trying again."
        SharedString.RequestSubmitFailed -> "Couldn't send the request."
        SharedString.RequestSearchEmpty -> "Enter a title to search for."
        SharedString.RequestSearchFailed -> "Couldn't search for titles. Try again."
        SharedString.RequestUnconfirmedRemove -> "Couldn't confirm removal. Refresh My requests before trying again."
        SharedString.RequestRemoveConflict -> "The request changed. Check its current status."
        SharedString.RequestRemoveFailed -> "Couldn't remove the request."
        SharedString.RequestFollowFailed -> "Couldn't update request notifications."
        SharedString.WatchPartyReconnecting -> "Reconnecting to the party…"
        SharedString.WatchPartyErrorUnreachable -> "Couldn't reach the server. Check your connection and try again."
        SharedString.WatchPartyErrorEnded -> "This Watch Party has ended."
        SharedString.WatchPartyErrorProfileChanged -> "Your profile changed, so that didn't go through."
        SharedString.WatchPartyErrorUnexpectedAnswer -> "The server sent an unexpected answer. Try again."
        SharedString.WatchPartyErrorSignIn -> "Sign in again to use Watch Party."
        SharedString.WatchPartyErrorProfileLocked -> "Unlock this profile to use Watch Party."
        SharedString.WatchPartyErrorHostOnly -> "Only the host can do that."
        SharedString.WatchPartyErrorNotFound -> "That Watch Party wasn't found."
        SharedString.WatchPartyErrorPartyChanged -> "That didn't work because the party changed. Check the room and try again."
        SharedString.WatchPartyErrorNotPlayable -> "That item can't be played in a Watch Party."
        SharedString.WatchPartyErrorRateLimited -> "Too many requests. Wait a moment and try again."
        SharedString.WatchPartyErrorServerUnavailable -> "Watch Party is unavailable on this server right now."
        SharedString.WatchPartyErrorCannotHost -> "This server can't host a Watch Party. Update the server to host one."
        SharedString.WatchPartyErrorCreateUnconfirmed -> "Couldn't confirm the party was created. Try again."
        SharedString.WatchPartyErrorCreate -> "Couldn't create the party. Try again."
        SharedString.WatchPartyErrorAddAfterCreate -> "The party is ready, but ${args.first()} couldn't be added. Add it from the lobby."
        SharedString.WatchPartyErrorCodeInvalid -> "Enter the 8-character party code or paste an invitation link."
        SharedString.WatchPartyErrorAlreadyInParty -> "You're already in a Watch Party. Leave it first to join a different one."
        SharedString.WatchPartyErrorOtherServer -> "This invitation is for a different Silo server. Sign in to that server to join."
        SharedString.WatchPartyErrorJoin -> "Couldn't join. Check the code and try again."
        SharedString.WatchPartyErrorRejoin -> "Couldn't rejoin. The party may have ended."
        SharedString.WatchPartyErrorNoPartyWithCode -> "No Watch Party uses that code."
        SharedString.WatchPartyErrorJoinEnded -> "That Watch Party has ended."
        SharedString.WatchPartyErrorAddTitle -> "Couldn't add ${args.first()}."
        SharedString.WatchPartyErrorStart -> "Couldn't start. Check the room and try again."
        SharedString.WatchPartyErrorMode -> "Couldn't switch modes."
        SharedString.WatchPartyErrorPolicy -> "Couldn't change party settings. Check the room and try again."
        SharedString.WatchPartyErrorSuggestionUnconfirmed -> "Couldn't confirm your suggestion. Try again."
        SharedString.WatchPartyErrorSuggestTitle -> "Couldn't suggest ${args.first()}."
        SharedString.WatchPartyErrorVote -> "Couldn't vote."
        SharedString.WatchPartyErrorRemoveSuggestion -> "Couldn't remove the suggestion."
        SharedString.WatchPartyErrorStartTitle -> "Couldn't start ${args.first()}."
        SharedString.WatchPartyErrorLoadSuggestions -> "Couldn't load suggestions."
        SharedString.WatchPartyErrorSearch -> "Search failed."
        SharedString.HomeSignedOut -> "You are signed out."
        SharedString.PinWrong, SharedString.PinIncorrect -> "Incorrect PIN. Try again."
        SharedString.PinNetworkError -> "Couldn't verify the PIN. Check your connection."
        SharedString.HomeLoadFailed -> "Couldn't load Home."
        SharedString.CalendarLoadFailed -> "Couldn't load the calendar."
        SharedString.CalendarSignedOut -> "Sign in again to see the calendar."
        SharedString.CalendarSeriesPremiere -> "Premiere"
        SharedString.CalendarSeasonPremiere -> "New season"
        SharedString.CalendarFinale -> "Finale"
        SharedString.CalendarDigital -> "Digital"
        SharedString.CalendarPhysical -> "Disc"
        SharedString.ExtraTrailer -> "Trailer"
        SharedString.ExtraTeaser -> "Teaser"
        SharedString.ExtraFeaturette -> "Featurette"
        SharedString.ExtraBehindTheScenes -> "Behind the scenes"
        SharedString.ExtraDeletedScene -> "Deleted scene"
        SharedString.ExtraInterview -> "Interview"
        SharedString.ExtraOther -> "Extra"
        SharedString.PersonBorn -> "Born ${(args[0] as UiText).toDisplayString()}"
        SharedString.PersonDied -> "Died ${(args[0] as UiText).toDisplayString()}"
        SharedString.PersonDiedAge -> "Died ${(args[0] as UiText).toDisplayString()} at ${(args[1] as UiText).toDisplayString()}"
        SharedString.OverlayMultiAudio -> "Multi audio"
        SharedString.OverlaySubtitles -> "Subtitles"
        SharedString.SubtitleSyncPhaseMatching -> "Matching lines to speech…"
        SharedString.SubtitleSyncPhaseAnalyzing -> "Listening to the audio…"
        SharedString.SubtitleSyncPhaseWaiting -> "Waiting to start…"
        SharedString.SubtitleSyncFailureChanged -> "The subtitle changed while it was syncing. Try again."
        SharedString.SubtitleSyncFailureNoAudio -> "This video has no audio Silo can read."
        SharedString.SubtitleSyncFailureBusy -> "The server is busy. Try again in a few minutes."
        SharedString.SubtitleSyncFailureGeneric -> "Sync failed. Try again."
        SharedString.SubtitleSyncStatusSyncing -> "Syncing…"
        SharedString.SubtitleSyncStatusSyncingPercent -> "Syncing… ${textArg()}%"
        SharedString.SubtitleSyncStatusNoMatch -> "Doesn’t match this video"
        SharedString.SubtitleSyncStatusFailed -> "Sync failed"
        SharedString.SubtitleSyncStatusAlreadyInSync -> "Already in sync"
        SharedString.SubtitleSyncStatusOriginal -> "Original timing"
        SharedString.SubtitleSyncStatusSynced -> "Synced ${textArg()}"
        SharedString.SubtitleSyncStatusAdjusted -> "Timing adjusted ${textArg()}"
        SharedString.SubtitleSyncNoteSidecar -> "Matches timing to the audio for everyone. The subtitle file stays unchanged."
        SharedString.SubtitleSyncNoteStored -> "Matches timing to the audio for everyone watching."
        SharedString.SubtitleSyncResultSynced -> "Synced to the audio: ${textArg()}"
        SharedString.SubtitleSyncResultAlreadyMatches -> "Already matches the audio."
        SharedString.SubtitleSyncResultNoMatch -> "Doesn’t match this video’s audio. These subtitles may be for another release."
        SharedString.SubtitleSyncForbidden -> "This server doesn’t allow changing subtitle timing."
        SharedString.SubtitleSyncFormatUnsupported -> "This format can’t be synced."
        SharedString.SubtitleSyncSubtitleChanged -> "The subtitle changed. Try again."
        SharedString.SubtitleSyncResetFailed -> "Couldn’t reset timing."
        SharedString.SubtitleSyncOffsetSeconds -> "${args.first()} s"
        SharedString.SubtitleSyncFrameRate -> "${args[0]}→${args[1]} fps"
        SharedString.SubtitleSyncSpeedFactor -> "×${args.first()} speed"
        SharedString.SubtitleSyncTimingParts -> "${textArg()} · ${textArg(1)}"
        SharedString.SubtitleSyncNoticeSyncing -> "Syncing ${textArg()} subtitles"
        SharedString.SubtitleSyncNoticeSyncingUnnamed -> "Syncing subtitles"
        SharedString.SubtitleSyncNoticeApplying -> "Applying new timing…"
        SharedString.SubtitleSyncNoticeNamedSynced -> "${textArg()} subtitles synced"
        SharedString.SubtitleSyncNoticeSynced -> "Subtitles synced"
        SharedString.SubtitleSyncNoticeAlreadyMatches -> "${textArg()} subtitles already match the audio"
        SharedString.SubtitleSyncNoticeAlreadyMatchesUnnamed -> "Subtitles already match the audio"
        SharedString.SubtitleSyncNoticeNoMatch -> "${textArg()} subtitles don’t match the audio"
        SharedString.SubtitleSyncNoticeNoMatchUnnamed -> "Subtitles don’t match the audio"
        SharedString.SubtitleSyncNoticeNoMatchDetail -> "They’re probably for another release. The timing wasn’t changed."
        SharedString.SubtitleSyncNoticeFailed -> "Couldn’t sync ${textArg()} subtitles"
        SharedString.SubtitleSyncNoticeFailedUnnamed -> "Couldn’t sync subtitles"
        SharedString.SubtitleSyncNoticeTimingUpdated -> "Subtitle timing updated"
        SharedString.OverlayRuntimeHoursMinutes -> "${(args[0] as UiText).toDisplayString()}h ${(args[1] as UiText).toDisplayString()}m"
        SharedString.OverlayRuntimeMinutes -> "${(args[0] as UiText).toDisplayString()}m"
        SharedString.OverlayReturning -> "Returning"
        SharedString.OverlayEnded -> "Ended"
        SharedString.OverlayCancelled -> "Cancelled"
        SharedString.OverlayUpcoming -> "Upcoming"
        SharedString.OverlayCertifiedFresh -> "Certified fresh"
        SharedString.BoxSetYears -> args.joinToString("–") { (it as UiText).toDisplayString() }
        SharedString.BoxSetContinue -> "Continue ${args.first()}"
        SharedString.BoxSetPlay -> "Play ${args.first()}"
        SharedString.BoxSetLoadFailed -> "Couldn't load this box set."
        SharedString.HomeEditorLoadFailed -> "Couldn't load the Home layout."
        SharedString.HomeEditorSaveFailed -> "Couldn't save the Home layout. Check the rows and try again."
        SharedString.SettingSaveFailed -> "Couldn’t save this change. Check the rows and try again."
        SharedString.RecommendationsLoadFailed -> "Couldn't load recommendations. Check your connection."
        else -> key.name.replace(Regex("([a-z])([A-Z])"), "$1 $2")
    }
    is UiText.Res -> args.joinToString(" ") { it.toString() }
    is UiText.Plural -> when (key) {
        SharedPlural.PersonYearsOld -> "Age $count"
        SharedPlural.PersonTitlesOf -> "${(args[1] as UiText).toDisplayString()} of ${count.titleCount()}"
        SharedPlural.TitleCount -> count.titleCount()
        SharedPlural.TitleCountMore -> "${count.groupedCount()}+ titles"
        SharedPlural.BoxSetFilms -> if (count == 1) "1 film" else "$count films"
        SharedPlural.BoxSetWatchedCard -> "${(args.first() as UiText).toDisplayString()} / $count watched"
        SharedPlural.BoxSetWatchedFact -> "${(args.first() as UiText).toDisplayString()} of $count watched"
        else -> key.name.replace(Regex("([a-z])([A-Z])"), "$1 $2")
    }
    is UiText.Number -> value.toInt().toString()
    is UiText.GroupedCount -> value.groupedCount()
    is UiText.CalendarDate -> java.time.LocalDate.of(year, month, day)
        .format(java.time.format.DateTimeFormatter.ofPattern("MMM d, uuuu", java.util.Locale.ENGLISH))
    is UiText.LanguageName -> tag
}

fun ApiResult<*>.displayError(fallback: String = "Something went wrong"): String = when (this) {
    is ApiResult.Success -> ""
    is ApiResult.Error -> text?.toDisplayString() ?: message.ifBlank { detail }.ifBlank { fallback }
    is ApiResult.NetworkError -> {
        val detail = exception.message?.takeIf { it.isNotBlank() }
        if (detail != null) "Can't reach the server: $detail" else "Can't reach the server. Check the address and network."
    }
}

class SiloAppState(
    koin: Koin,
    val scope: CoroutineScope,
    initialServerUrl: String? = System.getenv("SCIOPTICON_SERVER_URL")?.trim()?.takeIf { it.isNotBlank() },
) {
    val preferences: org.siloserver.silo.network.DesktopPreferences = koin.get()
    internal val startup = ProfileStartup(preferences)
    internal val settings: SettingsRepository = koin.get()
    internal val settingsApi: org.siloserver.silo.network.apiv2.SettingsV2Api = koin.get()
    internal val libraryPlayback: org.siloserver.silo.repository.LibraryPlaybackPrefsRepository = koin.get()
    internal val language: DesktopLanguage = koin.get()
    internal val viewing = ViewingSettings(this, settings, koin.get(), koin.get())
    internal val homeLayouts: ProfileHomeLayoutRepository = koin.get()
    private val layoutChanges: HomeLayoutChanges = koin.get()
    internal val shuffles: org.siloserver.silo.model.feature.ShuffleFeatureStore = koin.get()
    internal val ratingSources: org.siloserver.silo.model.feature.RatingSourcesStore = koin.get()
    internal val translations: org.siloserver.silo.repository.MetadataAiRepository = koin.get()
    internal val themeApi: org.siloserver.silo.network.apiv2.ThemeMusicV2Api = koin.get()
    internal val translationFeature: org.siloserver.silo.model.feature.MetadataAiFeatureStore = koin.get()
    internal val trickplay: org.siloserver.silo.playback.trickplay.TrickplayManifestSource = koin.get()
    val cleartextConsent: DesktopCleartextConsent = koin.get()
    val authRepository: AuthRepository = koin.get()
    val externalSignIn: ExternalSignInRepository = koin.get()
    val deviceLogin: DeviceLoginRepository = koin.get()
    val collectionRepository: CollectionRepository = koin.get()
    val profileRepository: ProfileRepository = koin.get()
    internal val accountProfiles: AccountProfilesRefresher = koin.get()
    private val profileRecovery: ProfileVerificationRecovery = koin.get()
    internal val profileApi: ProfileApi = koin.get()
    val catalogRepository: CatalogRepository = koin.get()
    internal val accessChanges: org.siloserver.silo.network.AccessChangeSignals = koin.get()
    val calendarRepository: CalendarRepository = koin.get()
    var calendarReturn: CalendarReturn? = null
    val personalDataRepository: PersonalDataRepository = koin.get()
    private val hiddenLibraries: HiddenLibrariesStore = koin.get()
    val recommendations: RecommendationRepository = koin.get()
    val sectionRepository: SectionRepository = koin.get()
    internal val homeRealtime: HomeRealtimeCoordinator = koin.get()
    val mediaActions: MediaActionsCoordinator = koin.get()
    val notInterested: org.siloserver.silo.repository.NotInterestedActions = koin.get()
    val serverRegistry: ServerRegistry = koin.get()
    val serverIdentity: ServerIdentityRepository = koin.get()
    private val serverProbe: ApiV2Probe = koin.get()
    val tokenManager: TokenManager = koin.get()
    internal val newPlaybackControl = { koin.get<org.siloserver.silo.network.PlaybackRealtimeClient>() }
    val playbackRepository: PlaybackRepository = koin.get()
    val playbackApi: PlaybackV2Api = koin.get()
    internal val connectionTests = org.siloserver.silo.linux.playback.ConnectionTests(this)
    val personalApi: PersonalDataApi = koin.get()
    val notifications: NotificationsRepository = koin.get()
    internal val parties = DesktopParties(koin, scope)
    internal val updates = AppUpdates(scope)
    internal var lastVideoDecoder: String? = null
    val requests: RequestsRepository = koin.get()
    val subtitles: SubtitlesRepository = koin.get()
    val requestsFeature: RequestsFeatureStore = koin.get()

    val initialServerUrl: String? = initialServerUrl

    var route by mutableStateOf<AppRoute>(AppRoute.Starting)
        private set
    private val backStack = mutableStateListOf<AppRoute>()
    internal val canGoBack get() = backStack.isNotEmpty()

    var profiles by mutableStateOf<List<Profile>>(emptyList())
        private set
    var profilesLoading by mutableStateOf(false)
        private set
    var profilesError by mutableStateOf<String?>(null)
        private set
    var activeProfile by mutableStateOf<Profile?>(null)
        private set

    private var librariesJob: Job? = null
    private val retryProbe = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    internal var serverOffline by mutableStateOf(false)
        private set
    internal var checkingServer by mutableStateOf(false)
        private set
    private var foregroundRevision = 0L
    internal var accessRevision by mutableStateOf(0L)
        private set
    var libraries by mutableStateOf<List<UserLibrary>>(emptyList())
        private set
    var librariesError by mutableStateOf<String?>(null)
        private set
    var librariesLoading by mutableStateOf(false)
        private set

    var selectedTab by mutableStateOf(ShellTab.Home)

    var homeViewModel by mutableStateOf<HomeViewModel?>(null)
        private set

    internal var homeFocus by mutableStateOf<SectionFocus?>(null)
    val browseFocus = mutableStateMapOf<ShellTab, Int>()
    val browseReturn = mutableMapOf<ShellTab, String>()
    val browsePrefix = mutableStateMapOf<ShellTab, String>()
    val browseJump = mutableStateMapOf<ShellTab, String>()
    val browseSection = mutableStateMapOf<ShellTab, Int>()
    internal var discoverFocus by mutableStateOf<SectionFocus?>(null)

    private val libraryTabs = listOf(ShellTab.Movies, ShellTab.Shows, ShellTab.Music, ShellTab.Audio)

    private fun librarySelectionKey(tab: ShellTab): String? {
        val server = serverRegistry.activeEntry.value ?: return null
        val account = server.accountId ?: return null
        val viewer = activeProfile?.id ?: return null
        return "selected-library:${server.id}:$account:$viewer:$tab"
    }

    private fun savedLibraryId(tab: ShellTab) =
        librarySelectionKey(tab)?.let { preferences.getString(it)?.toIntOrNull() }

    private fun rememberLibrary(tab: ShellTab, id: Int) {
        val key = librarySelectionKey(tab) ?: return
        preferences.edit().putInt(key, id).apply()
    }

    internal fun switchSection(tab: ShellTab, index: Int) {
        if (browseSection[tab] == index) return
        if (tab == ShellTab.ForYou) discoverFocus = null
        else rememberLibrary(tab, librariesFor(tab).getOrNull(index)?.id ?: return)
        browsePrefix.remove(tab)
        browseJump.remove(tab)
        browseSection[tab] = index
        browseReturn.remove(tab)
        browseFocus[tab] = 0
    }

    private fun filterKey(filterId: String): String {
        val server = serverRegistry.activeEntry.value
        // Existing music filters live under Audio, keyed by their own library ID.
        val tab = if (selectedTab == ShellTab.Music) ShellTab.Audio else selectedTab
        return "library:${server?.id}:${server?.accountId}:${activeProfile?.id}:$filterId:$tab"
    }

    private val sessionFilters = mutableMapOf<String, LibraryFilter>()

    fun preservesFilters(filterId: String) = preferences.getBoolean("${filterKey(filterId)}:preserve", true)

    fun libraryFilter(filterId: String): LibraryFilter {
        val key = filterKey(filterId)
        if (!preservesFilters(filterId)) return sessionFilters[key] ?: LibraryFilter()
        val sort = preferences.getString("$key:sort")
        val saved = preferences.getString("$key:filters")
        val facets = if (saved != null) {
            runCatching { Json.decodeFromString(CatalogFilterState.serializer(), saved) }.getOrDefault(CatalogFilterState())
        } else {
            val old = buildMap {
                preferences.getString("$key:genre")?.let { put(CatalogFacet.Genre, setOf(it)) }
                preferences.getString("$key:rating")?.let { put(CatalogFacet.ContentRating, setOf(it)) }
            }
            CatalogFilterState(selections = old)
        }
        val type = preferences.getString("$key:type")
        return LibraryFilter(
            LibrarySort.restore(sort),
            facets,
            searchKinds.firstOrNull { it.mediaType == type } ?: SearchKind.All,
        )
    }

    fun saveLibraryFilter(filterId: String, filter: LibraryFilter, preserve: Boolean = preservesFilters(filterId)) {
        val changed = filter != libraryFilter(filterId)
        if (!changed && preserve == preservesFilters(filterId)) return
        val key = filterKey(filterId)
        if (preserve) sessionFilters.remove(key) else sessionFilters[key] = filter
        val saved = filter.takeIf { preserve }
        preferences.edit()
            .putBoolean("$key:preserve", preserve)
            .putString("$key:sort", saved?.sort?.takeUnless { it == LibrarySort.Default }?.name)
            .putString("$key:filters", saved?.let { Json.encodeToString(CatalogFilterState.serializer(), it.facets) })
            .putString("$key:type", saved?.kind?.mediaType)
            .putString("$key:genre", null)
            .putString("$key:rating", null)
            .apply()
        if (!changed) return
        browseFocus[selectedTab] = 0
        browsePrefix.remove(selectedTab)
        browseJump.remove(selectedTab)
    }

    var searchQuery by mutableStateOf("")
        private set
    var searchKind by mutableStateOf(SearchKind.All)
        private set
    val searchKinds get() = buildList {
        add(SearchKind.All)
        if (hasMovieLibrary()) add(SearchKind.Movies)
        if (hasShowLibrary()) add(SearchKind.Series)
        if (viewing.showAudio && librariesFor(ShellTab.Audio).isNotEmpty()) add(SearchKind.Audiobooks)
    }

    fun changeSearchKind(kind: SearchKind) {
        if (searchKind == kind) return
        searchKind = kind
        searchIndex = 0
        searchArea = SearchArea.Field
        trace("search-kind:$kind")
        runSearch()
    }

    fun submitSearch(value: String) {
        searchQuery = value.trim().take(200)
        searchIndex = 0
        searchArea = if (searchQuery.isEmpty()) SearchArea.Field else SearchArea.Titles
        trace(if (searchQuery.isEmpty()) "search-cleared" else "search-submitted")
        runSearch()
    }

    fun peopleMediaScopes() = searchKind.mediaType?.let { listOf(it) } ?: buildList {
        if (hasMovieLibrary() || hasShowLibrary()) add("video")
        if (SearchKind.Audiobooks in searchKinds) add("audiobook")
    }

    var searchItems by mutableStateOf<List<BrowseItem>>(emptyList())
    var searchLoading by mutableStateOf(false)
    var searchError by mutableStateOf<String?>(null)
    var searchArea by mutableStateOf(SearchArea.Field)
    var searchMatchKey by mutableStateOf("")
    var searchIndex by mutableStateOf(0)
    var searchTotal by mutableStateOf(0)
    var searchTotalExact by mutableStateOf(true)
    private var searchGeneration = 0
    private var searchCursor: CatalogContinuationV2? = null

    var profileMenuOpen by mutableStateOf(false)
    var pendingPinProfile by mutableStateOf<Profile?>(null)
    internal var verifyingAgain by mutableStateOf(false)
        private set

    private var bootstrapped = false

    fun trace(event: String) {
        if (System.getenv("SCIOPTICON_RIG_TRACE") == "1") System.err.println("[rig] " + event)
    }

    fun bootstrap() {
        if (bootstrapped) return
        bootstrapped = true
        scope.launch {
            tokenManager.sessionExpired.collect {
                // Only the shared session owner can declare a login expired.
                // A late event must not displace a newly selected account.
                val entry = serverRegistry.activeEntry.value ?: return@collect
                if (serverRegistry.activeAccount.value?.needsSignIn != true) return@collect
                clearBrowseState()
                activeProfile = null
                profiles = emptyList()
                profilesLoading = false
                profilesError = null
                backStack.clear()
                replace(signedOutDestination(entry))
            }
        }
        scope.launch {
            if (!serverRegistry.stateLoadFailed) {
                startup.settleFirstLaunch(serverRegistry.accounts.value.any { !it.profileId.isNullOrBlank() } ||
                    !tokenManager.getProfileId().isNullOrBlank())
            }
            val entry = serverRegistry.activeEntry.value
            if (entry == null || cleartextConsent.requiresApproval(entry.url)) {
                route = AppRoute.ServerSetup
                return@launch
            }
            val ask = startup.shouldAsk()
            // Connecting to another server can leave it at sign-in without
            // an active login. Resolve the last viewer before checking tokens.
            if (!ask && !tokenManager.hasTemporaryScope() && tokenManager.getProfileId().isNullOrBlank()) {
                restoreLastAccount()
                if (route != AppRoute.Starting) return@launch
            }
            val token = runCatching { tokenManager.getAccessToken() }.getOrNull()
            if (token.isNullOrBlank()) {
                val destination = signedOutDestination(entry)
                if (destination is AppRoute.Login && destination.savedAccountId == null) {
                    val setup = authRepository.getSetupStatus(entry.url)
                    if (setup is ApiResult.Success && setup.data.needsSetup) {
                        route = AppRoute.SetupAdmin
                        return@launch
                    }
                }
                route = destination
                return@launch
            }
            restoreSession(ask)
        }
    }

    private fun signedOutDestination(server: ServerEntry): AppRoute {
        val active = serverRegistry.activeAccount.value
        if (serverRegistry.accounts.value.any { !it.needsSignIn && it.localAccountId != active?.localAccountId }) {
            return AppRoute.Accounts
        }
        return AppRoute.Login(server.url, active?.takeIf { it.needsSignIn }?.localAccountId)
    }

    private suspend fun restoreSession(ask: Boolean) {
        if (ask) {
            profileRepository.clearProfile()
            trace("profile-prompt:${startup.mode.name}")
            if (serverRegistry.accounts.value.size > 1) {
                route = AppRoute.Accounts
                return
            }
        }
        route = AppRoute.Profiles
        loadProfiles(if (ask) ProfileLoad.SignIn else ProfileLoad.Restore)
    }

    private suspend fun restoreLastAccount() {
        val account = serverRegistry.accounts.value.firstOrNull {
            !it.needsSignIn && startup.profileFor(it.localAccountId) != null
        } ?: return
        if (account.localAccountId == serverRegistry.activeAccountId.value) return
        val profileId = startup.profileFor(account.localAccountId) ?: return
        val cached = account.cachedProfiles.find { it.id == profileId }
        if (cached == null && account.cachedProfiles.isNotEmpty()) return
        if (account.profileId != profileId && cached?.hasPin != false) return
        val server = serverRegistry.entries.value.find { it.id == account.serverId } ?: return
        if (cleartextConsent.requiresApproval(server.url)) return
        val switched = runCatching { authRepository.switchToAccount(server.id, account.localAccountId) }
        currentCoroutineContext().ensureActive()
        if (switched.isFailure || serverRegistry.activeServerId.value != server.id ||
            serverRegistry.activeAccountId.value != account.localAccountId ||
            tokenManager.getAccessToken().isNullOrBlank()) {
            route = AppRoute.Accounts
        }
    }

    fun navigate(route: AppRoute) {
        backStack.add(this.route)
        this.route = route
        trace("navigate:" + route::class.simpleName)
    }

    fun replace(route: AppRoute) {
        this.route = route
        trace("replace:" + route::class.simpleName)
    }

    fun goToShell(tab: ShellTab = ShellTab.Home) {
        selectedTab = tab
        backStack.clear()
        route = AppRoute.Shell
        trace("shell:" + tab.name)
    }

    fun back(): Boolean {
        if (backStack.isNotEmpty()) {
            route = backStack.removeAt(backStack.lastIndex)
            trace("back:" + route::class.simpleName)
            if (route is AppRoute.Shell) registerHomeViewIfNeeded()
            return true
        }
        return false
    }

    /** Called after a successful server probe from the setup screen. */
    suspend fun selectServerForLogin(url: String) {
        authRepository.setServerUrl(url, contract = CONTRACT_PROVEN_BY_V2_RESPONSE)
        clearBrowseState()
        backStack.clear()
        activeProfile = null
        profiles = emptyList()
    }

    suspend fun changeAccount(server: ServerEntry, account: AccountEntry?, signInAgain: Boolean = false): String? {
        if (cleartextConsent.requiresApproval(server.url)) {
            return "Connect to ${server.url} first to approve its HTTP connection."
        }
        val saved = account?.takeIf { signInAgain || it.needsSignIn }
        val login = AppRoute.Login(server.url, saved?.localAccountId)
        // Adding or renewing a valid login on this server can be cancelled
        // without leaving the current viewer. Expired logins need activation
        // so the registry can match the new session to the expired entry.
        if (serverRegistry.activeServerId.value == server.id && (account == null || signInAgain && !account.needsSignIn)) {
            navigate(login)
            return null
        }
        val noViewer = activeProfile == null
        // Never allow Back to reveal the previous household after switching.
        clearBrowseState()
        activeProfile = null
        profiles = emptyList()
        backStack.clear()
        backStack.add(AppRoute.ServerSetup)

        fun selected() = serverRegistry.activeServerId.value == server.id &&
            serverRegistry.activeAccountId.value == account?.localAccountId
        val switching = !selected()
        if (switching) {
            authRepository.switchToAccount(server.id, account?.localAccountId)
            if (!selected()) {
                return "Couldn't open that account. Choose another account or sign in again."
            }
        }
        if (account == null || saved != null || tokenManager.getAccessToken().isNullOrBlank()) {
            backStack.add(AppRoute.Accounts)
            replace(login)
        } else {
            profileRepository.clearProfile()
            onAuthenticated(openSingle = switching || noViewer)
            trace("account-picker:profiles")
        }
        return null
    }

    /** Called after a successful login/setup/signup auth response. */
    fun onAuthenticated(passwordChangeRequired: Boolean = false, openSingle: Boolean = true) {
        clearBrowseState()
        activeProfile = null
        profiles = emptyList()
        backStack.clear()
        if (passwordChangeRequired) {
            route = AppRoute.PasswordChange
            return
        }
        route = AppRoute.Profiles
        trace("authenticated")
        loadProfiles(if (openSingle) ProfileLoad.SignIn else ProfileLoad.Picker)
    }

    fun requireProfileSelection() {
        scope.launch {
            profileRepository.clearProfile()
            onAuthenticated(openSingle = false)
        }
    }

    // The shared recovery clears only the refused profile. Recheck its pending
    // prompt on navigation, including the first screen after leaving playback.
    internal suspend fun watchProfileVerification(screen: AppRoute) {
        profileRecovery.promptChecks.collectLatest { prompt ->
            if (prompt == null || tokenManager.hasTemporaryScope()) return@collectLatest
            if (!profileRecovery.isCurrent(prompt)) {
                profileRecovery.consume(prompt)
                return@collectLatest
            }
            if (route !== screen || profileRecovery.pending.value != prompt) return@collectLatest
            when (screen) {
                is AppRoute.Player -> {
                    trace("profile-verification:deferred")
                    return@collectLatest
                }
                AppRoute.Starting, AppRoute.Returning, AppRoute.ServerSetup, AppRoute.SetupAdmin, is AppRoute.Login,
                AppRoute.PasswordChange, AppRoute.PairDevice, AppRoute.Accounts, AppRoute.AddAccount,
                AppRoute.AddServer, is AppRoute.Forget, AppRoute.ManageProfiles, is AppRoute.AddProfile -> return@collectLatest
                else -> Unit
            }
            profileRecovery.consume(prompt)
            // A refusal from the picker itself must leave a PIN being typed intact.
            val entering = pendingPinProfile.takeIf { screen == AppRoute.Profiles }
            onAuthenticated(openSingle = false)
            pendingPinProfile = entering
            verifyingAgain = true
            trace("profile-verification:picker")
        }
    }

    private var profilesJob: Job? = null
    internal enum class ProfileLoad { Picker, SignIn, Restore, Background }
    private var lastProfileLoad = ProfileLoad.Picker

    internal fun retryProfiles() = loadProfiles(lastProfileLoad)

    fun onProfilesLoaded(household: ProfilesResponse, accountId: String?) {
        profiles = household.profiles
        profilesLoading = false
        profilesError = null
        scope.launch { accountProfiles.recordActive(accountId, household.profiles) }
    }

    internal fun loadProfiles(purpose: ProfileLoad = ProfileLoad.Picker) {
        val background = purpose == ProfileLoad.Background
        if (background && profilesLoading) return
        profilesJob?.cancel()
        if (!background) {
            lastProfileLoad = purpose
            profilesLoading = true
            profilesError = null
        }
        profilesJob = scope.launch {
            val expected = profileRepository.captureIdentityScope()
            if (background && expected?.profileId == null) return@launch
            val result = profileRepository.householdProfiles()
            if (!profileRepository.identityScopeUnchanged(expected)) return@launch
            ensureActive()
            val current = expected?.profileId
            if (expected != null && current != null && expected.credentialGenerationId == null &&
                result is ApiResult.Error && result.code == 404) {
                // A deleted viewer can make the household request itself fail.
                // Confirm absence using this account alone before clearing it.
                val household = profileApi.listProfiles(expected.copy(profileId = null, profileToken = null))
                ensureActive()
                if (!profileRepository.identityScopeUnchanged(expected)) return@launch
                if (household is ApiResult.Success && household.data.profiles.none { it.id == current }) {
                    accessChanges.reportStaleProfile(StaleProfileReport(expected.serverUrl, current, expected.profileToken, expected))
                    return@launch
                }
            }
            if (background && result !is ApiResult.Success) return@launch
            when (result) {
                is ApiResult.Success -> {
                    val saved = if (purpose == ProfileLoad.Restore) {
                        expected?.profileId ?: startup.profileFor(expected?.accountId)
                    } else null
                    val viewers = result.data.profiles
                    val open = when {
                        route != AppRoute.Profiles || expected == null || expected.credentialGenerationId != null -> null
                        saved != null -> viewers.find { it.id == saved && (!it.hasPin ||
                            (expected.profileId == it.id && !expected.profileToken.isNullOrBlank())) }
                        purpose == ProfileLoad.Restore || purpose == ProfileLoad.SignIn ->
                            viewers.singleOrNull()?.takeUnless { it.hasPin }
                        else -> null
                    }
                    if (open != null && open.id != expected?.profileId) {
                        val selected = profileRepository.selectProfile(open.id, expectedScope = expected)
                        ensureActive()
                        if (selected == ProfileCommitResult.ScopeChanged) return@launch
                    }
                    onProfilesLoaded(result.data, expected?.accountId)
                    if (open != null && route == AppRoute.Profiles) profileSelected(open)
                    if (background) profiles.find { it.id == activeProfile?.id }?.let { activeProfile = it }
                }
                is ApiResult.Error -> {
                    if (result.code == 401) {
                        // Profile reads are pinned: a 401 can also mean renewal
                        // was temporarily unavailable. Let an active account
                        // read confirm expiry through sessionExpired.
                        authRepository.getCurrentUser()
                        ensureActive()
                        if (!profileRepository.identityScopeUnchanged(expected)) return@launch
                    }
                    profilesLoading = false
                    if (result.isPasswordChangeRequired()) onAuthenticated(passwordChangeRequired = true)
                    else if (result.code == 401) profilesError = "Couldn't check your login. Try again."
                    else if (result.code >= 500) profilesError = "Silo couldn't load profiles. Try again."
                    else profilesError = result.displayError("Couldn't load profiles.")
                }
                is ApiResult.NetworkError -> {
                    profilesError = "Couldn't reach Silo. Check your connection and try again."
                    profilesLoading = false
                }
            }
        }
    }

    fun selectProfile(
        profile: Profile,
        pin: String? = null,
        onError: (String) -> Unit,
    ): Job {
        return scope.launch {
            val expected = profileRepository.captureIdentityScope()
            var profileToken: String? = null
            if (profile.hasPin) {
                if (pin.isNullOrBlank()) {
                    onError("Enter the profile PIN.")
                    return@launch
                }
                val verify = profileRepository.verifyPin(profile.id, pin)
                // A foreground read can finish after the PIN check. Only
                // commit a viewer who is still in the refreshed household.
                if (profilesLoading) profilesJob?.join()
                ensureActive()
                if (route != AppRoute.Profiles || pendingPinProfile?.id != profile.id) return@launch
                if (profilesError != null) {
                    onError("Couldn't check profiles. Cancel and choose Retry.")
                    return@launch
                }
                if (profiles.none { it.id == profile.id && it.hasPin }) return@launch
                when (verify) {
                    is ApiResult.Success -> {
                        profileToken = verify.data.authorizedProfileToken()
                        if (profileToken == null) {
                            onError("Incorrect PIN. Try again.")
                            return@launch
                        }
                    }
                    is ApiResult.Error -> {
                        onError(verify.displayError("Couldn't verify PIN."))
                        return@launch
                    }
                    is ApiResult.NetworkError -> {
                        onError(verify.displayError("Couldn't reach the server."))
                        return@launch
                    }
                }
                pendingPinProfile = null
            }
            when (profileRepository.selectProfile(profile.id, profileToken, expected)) {
                ProfileCommitResult.Committed -> profileSelected(profiles.find { it.id == profile.id } ?: profile)
                ProfileCommitResult.ScopeChanged -> onError("The session changed. Try again.")
            }
        }
    }

    private fun profileSelected(profile: Profile) {
        if (activeProfile != null && activeProfile?.id != profile.id) clearBrowseState()
        activeProfile = profile
        trace("profile-selected:" + profile.name)
        if (!startup.offerPending) enterShell()
    }

    fun enterShell(tab: ShellTab = ShellTab.Home) {
        val viewer = activeProfile ?: return
        serverRegistry.activeAccountId.value?.let { startup.rememberViewer(it, viewer.id) }
        verifyingAgain = false
        selectedTab = tab
        backStack.clear()
        route = AppRoute.Shell
        trace("shell:entered:" + tab.name)
        viewing.load()
        scope.launch { shuffles.refresh() }
        scope.launch { translationFeature.refresh() }
        parties.refresh()
        registerHomeViewIfNeeded()
        scope.launch {
            requestsFeature.refresh()
            trace("requests-enabled:${requestsFeature.isEnabled.value}")
        }
        loadLibraries()
    }

    private fun registerHomeViewIfNeeded() {
        if (homeViewModel == null) {
            homeViewModel = HomeViewModel(sectionRepository, mediaActions, homeRealtime = homeRealtime, startShown = false,
                homeLayoutChanges = layoutChanges, homeLayouts = homeLayouts,
                hasVisibleCards = { rows -> rows.any { visibleHomeSection(it) != null } })
        }
    }

    internal val browsing get() = when (route) {
        AppRoute.Shell, AppRoute.Settings, is AppRoute.Notifications, is AppRoute.Detail,
        is AppRoute.Shelf, is AppRoute.Links, is AppRoute.LibraryOptions, is AppRoute.Requests, AppRoute.HomeRows -> true
        else -> false
    }

    internal fun windowRestored() {
        if (!startup.returned() || startup.offerPending || parties.session.room.value != null) return
        val viewer = activeProfile ?: return
        // A sole unlocked viewer who is already signed in has no choice to
        // make. Keep their place; normal foreground refresh still runs.
        if (serverRegistry.accounts.value.size == 1 && profiles.singleOrNull()?.let {
                it.id == viewer.id && !it.hasPin
            } == true) return
        backStack.clear()
        replace(AppRoute.Returning)
    }

    internal suspend fun askOnReturn() {
        // The player posts its final progress on disposal. Keep its profile
        // until that stop has had a chance to reach Silo.
        awaitPlaybackStop()
        if (route != AppRoute.Returning) return
        clearBrowseState()
        activeProfile = null
        profiles = emptyList()
        restoreSession(ask = true)
    }

    internal fun returnedToForeground() {
        if (route == AppRoute.Profiles && !(activeProfile != null && startup.offerPending)) {
            // Once the picker is open, a refresh must not apply the lone
            // viewer shortcut again. A failed startup read still needs it.
            if (!profilesLoading) {
                if (profilesError != null) retryProfiles() else loadProfiles()
            }
            return
        }
        if (activeProfile == null || route is AppRoute.Player || route == AppRoute.Returning) return
        scope.launch { requestsFeature.refreshAfterReturnToForeground() }
        if (browsing || route == AppRoute.Experimental || route is AppRoute.Party) {
            parties.refresh()
        }
        if (!browsing) return
        loadProfiles(ProfileLoad.Background)
        loadLibraries(onReturn = true)
        viewing.refreshOnReturn()
    }

    internal fun retryServer() {
        if (serverOffline && !checkingServer) retryProbe.tryEmit(Unit)
    }

    // The focused browser owns this loop. Public discovery never gates playback
    // or replaces an authenticated response from the catalog.
    internal suspend fun watchServer() {
        while (true) {
            val owner = profileRepository.captureIdentityScope() ?: return
            if (owner.profileId != activeProfile?.id || owner.credentialGenerationId != null) return
            checkingServer = true
            val reachable = try {
                serverProbe.probeFresh(owner.serverUrl) is ApiV2ProbeResult.V2
            } finally {
                checkingServer = false
            }
            currentCoroutineContext().ensureActive()
            if (profileRepository.identityScopeUnchanged(owner) && browsing) {
                val reconnected = serverOffline && reachable
                serverOffline = !reachable
                trace("server-reachable:$reachable")
                if (reconnected) {
                    homeViewModel?.refreshFromRealtime()
                    if (profilesJob?.isActive != true) loadProfiles(ProfileLoad.Background)
                    viewing.refreshOnReturn()
                    parties.refresh()
                    scope.launch { requestsFeature.refresh() }
                }
                if (reachable && (reconnected || librariesError != null) && librariesJob?.isActive != true) {
                    loadLibraries(onReturn = true)
                }
            }
            withTimeoutOrNull(if (reachable) 20_000L else 8_000L) { retryProbe.first() }
        }
    }

    internal fun viewerAccessChanged() {
        accessRevision = accessChanges.revision.value
        if (accessRevision != foregroundRevision) {
            loadLibraries()
            parties.refresh()
            scope.launch { requestsFeature.refresh() }
        }
        if (searchQuery.isNotBlank()) runSearch()
    }

    fun loadLibraries(onReturn: Boolean = false) {
        librariesJob?.cancel()
        // Desktop keeps the visible list here, without an offline catalog cache.
        val known = libraries.mapTo(mutableSetOf()) { it.id }
        // A short first response after launch must not evict a saved choice.
        val expected = known.ifEmpty { libraryTabs.mapNotNullTo(mutableSetOf(), ::savedLibraryId) }
        librariesLoading = known.isEmpty()
        librariesJob = scope.launch {
            val checkedAt = accessChanges.connectionTime()
            // Silo still lists libraries the viewer hid on another device.
            if (onReturn) hiddenLibraries.refresh()
            val result = if (expected.isEmpty() && !onReturn) personalDataRepository.listUserLibraries()
                else personalDataRepository.recheckUserLibraries(expected)
            ensureActive()
            librariesLoading = false
            // A successful visibility change still applies to the last good
            // list when Silo can't return the full replacement yet.
            if (result is ApiResult.Success) {
                librariesError = null
                updateLibraries(result.data.sortedBy { it.sortOrder })
            } else {
                librariesError = result.displayError("Couldn't load libraries.")
                updateLibraries(personalDataRepository.withoutHidden(libraries))
            }
            trace("library-tabs:count=${libraries.size}")
            if (onReturn && known != libraries.mapTo(mutableSetOf()) { it.id }) {
                // A fresh probe can find a second change inside the window for
                // duplicate socket reports. The tabs already have its answer.
                accessChanges.reportAccessChanged(checkedAt)
                foregroundRevision = accessChanges.revision.value
            }
        }
    }

    private fun updateLibraries(visible: List<UserLibrary>) {
        val selected = libraryTabs.associateWith { tab -> librariesFor(tab).getOrNull(browseSection[tab] ?: 0)?.id }
        libraries = visible
        for ((tab, current) in selected) {
            val choices = librariesFor(tab)
            if (choices.isEmpty() && selectedTab == tab) selectedTab = ShellTab.Home
            val saved = savedLibraryId(tab)
            val id = current ?: saved ?: continue
            val index = choices.indexOfFirst { it.id == id }
            browseSection[tab] = index.coerceAtLeast(0)
            if (index < 0) {
                if (saved != null && choices.isNotEmpty()) rememberLibrary(tab, choices.first().id)
                browseReturn.remove(tab)
                browseFocus.remove(tab)
                browsePrefix.remove(tab)
                browseJump.remove(tab)
            }
        }
        if (searchKind !in searchKinds) changeSearchKind(SearchKind.All)
    }

    fun librariesFor(tab: ShellTab) = libraries.filter { library ->
        when (tab) {
            ShellTab.Movies -> library.type in listOf("movie", "movies", "video", "mixed")
            ShellTab.Shows -> library.type in listOf("series", "show", "shows", "tv", "mixed")
            ShellTab.Music -> tvMediaModeForLibraryType(library.type) == MediaMode.Audio && !isAudiobookLikeLibraryType(library.type)
            ShellTab.Audio -> isAudiobookLikeLibraryType(library.type)
            else -> false
        }
    }

    // Until the profile's libraries arrive, only personal collections are known to be visible.
    fun showsCollection(card: SectionCollectionCard) = card.isOpenable && (card.isUserCollection ||
        libraries.any { it.id == card.libraryIdInt && tvMediaModeForLibraryType(it.type) != null })

    // The empty state and the rows we draw must agree about reader-only
    // titles and collections outside the profile's visible libraries.
    internal fun visibleHomeSection(section: ResolvedSection): ResolvedSection? {
        val visible = if (section.isCollectionRow) {
            section.copy(collections = section.collections.filter(::showsCollection))
        } else {
            section.copy(items = section.items.filterNot { isEbookLikeLibraryType(it.type) })
        }
        return visible.takeIf { it.hasCards }
    }

    fun hasMovieLibrary() = librariesFor(ShellTab.Movies).isNotEmpty()
    fun hasShowLibrary() = librariesFor(ShellTab.Shows).isNotEmpty()

    fun runSearch(more: Boolean = false) {
        val query = searchQuery.trim()
        val kind = searchKind
        if (more && (searchLoading || searchCursor == null)) return
        if (!more) {
            searchItems = emptyList()
            searchCursor = null
            searchMatchKey = ""
        }
        val generation = ++searchGeneration
        if (query.isEmpty()) {
            searchItems = emptyList()
            searchTotal = 0
            searchError = null
            searchLoading = false
            return
        }
        searchLoading = true
        searchError = null
        scope.launch {
            val sets = if (!more && (kind == SearchKind.All || kind == SearchKind.Movies) && libraries.any { it.boxSetsEnabled }) {
                async { catalogRepository.searchBoxSets(query).map { it.toSearchCard() } }
            } else null
            val result = catalogRepository.browse(query = query, mediaType = kind.mediaType, limit = 60, continuation = searchCursor)
            // Give the optional box sets the same grace period as TV after titles arrive.
            val boxSets = if (sets != null && generation == searchGeneration && result is ApiResult.Success) {
                withTimeoutOrNull(BOX_SET_SEARCH_GRACE_MILLIS) { sets.await() }.orEmpty()
            } else emptyList()
            sets?.cancel()
            if (generation != searchGeneration) return@launch
            searchLoading = false
            when (result) {
                is ApiResult.Success -> {
                    searchCursor = result.data.continuation
                    val visible = result.data.items.filterNot {
                        isEbookLikeLibraryType(it.type) || (!viewing.showAudio && it.type == "audiobook")
                    }
                    searchItems = (searchItems + boxSets + visible).distinctBy { it.contentId }
                    // Totals for an unfiltered query can include hidden books.
                    searchTotalExact = searchCursor == null || kind != SearchKind.All && result.data.totalExact == true
                    searchTotal = if (searchCursor == null || kind == SearchKind.All) searchItems.size else
                        maxOf(searchItems.size, result.data.total + searchItems.count { it.boxSet != null })
                    searchIndex = searchIndex.coerceAtMost((searchItems.size - 1).coerceAtLeast(0))
                    trace("search-results:" + searchItems.size + ":total=" + searchTotal)
                    if (visible.isEmpty() && searchCursor != null) runSearch(more = true)
                }
                else -> {
                    searchError = result.displayError("Search failed.")
                    trace("search-failed")
                }
            }
        }
    }

    fun openDetail(
        contentId: String, libraryId: Int?, titleHint: String? = null, typeHint: String? = null,
        preview: ItemDetail? = null,
        fromRecommendation: Boolean = false,
    ) {
        profileMenuOpen = false
        val current = route as? AppRoute.Detail
        if (current?.contentId == contentId) return
        val nextRecommendation = fromRecommendation && current?.fromRecommendation == true
        val similarShelf = route is AppRoute.Shelf.Similar && (typeHint == "movie" || typeHint == "series")
        if (nextRecommendation || similarShelf) {
            // Keep the latest shelf (including its focus) and the detail that
            // started the chain. Closing a shelf without picking stays local.
            if (similarShelf && backStack.getOrNull(backStack.lastIndex - 1) is AppRoute.Shelf.Similar) {
                backStack.removeAt(backStack.lastIndex) // previous detail
                backStack.removeAt(backStack.lastIndex) // previous shelf
            }
            if ((backStack.lastOrNull() as? AppRoute.Detail)?.contentId == contentId) {
                back()
                return
            }
        }
        trace("open-detail:" + contentId)
        val detail = AppRoute.Detail(contentId, libraryId, titleHint, typeHint, preview = preview, fromRecommendation = fromRecommendation)
        // A chain of recommendations keeps its starting page and the latest pick.
        if (nextRecommendation) replace(detail) else navigate(detail)
    }

    // The catalog can identify a row (including a linked part) without an episode number.
    fun openEpisode(
        contentId: String, libraryId: Int?, seriesId: String?, season: Int?, seriesTitle: String?,
        preview: ItemDetail? = null,
    ) {
        val parent = seriesId?.trim()
        if (parent.isNullOrEmpty() || parent == contentId || season == null || season < 0) {
            openDetail(contentId, libraryId, typeHint = "episode")
            return
        }
        profileMenuOpen = false
        navigate(AppRoute.Detail(parent, libraryId, seriesTitle, "series",
            returnSeason = season, returnEpisodeId = contentId, preview = preview))
    }

    fun openPlayer(
        contentId: String,
        libraryId: Int?,
        fileId: Int? = null,
        startPosition: Double? = null,
        titleHint: String? = null,
        typeHint: String? = null,
        versionTracks: VersionTracks? = null,
        editionId: String? = null,
    ) {
        trace("open-player:" + contentId)
        navigate(AppRoute.Player(contentId, libraryId, fileId, startPosition, titleHint, typeHint,
            versionTracks = versionTracks, editionId = editionId))
    }

    fun rememberPlayingEpisode(episode: EpisodeLocation, successor: EpisodeLocation?) {
        val detail = backStack.lastOrNull() as? AppRoute.Detail ?: return
        val target = when {
            detail.contentId == episode.seriesId -> successor ?: episode
            detail.typeHint.equals("season", ignoreCase = true) -> successor?.takeIf { it.season == episode.season } ?: episode
            else -> return
        }
        backStack[backStack.lastIndex] = detail.copy(returnSeason = target.season, returnEpisodeId = target.contentId)
    }

    var playbackNotice by mutableStateOf<String?>(null)
    private var playbackStop: Job? = null

    fun stopPlayback(sessionId: String, positionSeconds: Double?, itemProgress: Job? = null, summary: Job? = null) {
        playbackStop = scope.launch {
            if (summary != null) withTimeoutOrNull(1_000) { summary.join() }
            val result = playbackRepository.stopPlayback(sessionId, positionSeconds, finalIsPaused = true)
            trace("player-stop:session=$sessionId:acknowledged=${result is ApiResult.Success}")
            itemProgress?.join()
        }
    }

    // Give the final sample a chance to reach the server before reading resume
    // data or starting the next session. A slow server mustn't trap the viewer.
    suspend fun awaitPlaybackStop() {
        withTimeoutOrNull(2_000) { playbackStop?.join() }
    }

    private fun clearBrowseState() {
        // The shell outlives profile and server changes. Do not expose a
        // previous viewer's Home, search history or late library responses.
        profilesJob?.cancel()
        profileMenuOpen = false
        pendingPinProfile = null
        verifyingAgain = false
        requestsFeature.reset()
        viewing.clear()
        connectionTests.clear()
        lastVideoDecoder = null
        shuffles.reset()
        ratingSources.reset()
        translationFeature.reset()
        parties.reset()
        homeViewModel?.viewModelScope?.cancel()
        homeViewModel = null
        calendarReturn?.calendar?.viewModelScope?.cancel()
        calendarReturn = null
        homeFocus = null
        sessionFilters.clear()
        browseFocus.clear()
        browseReturn.clear()
        browsePrefix.clear()
        browseJump.clear()
        browseSection.clear()
        discoverFocus = null
        searchGeneration++
        searchCursor = null
        searchQuery = ""
        searchKind = SearchKind.All
        searchItems = emptyList()
        searchIndex = 0
        searchArea = SearchArea.Field
        searchMatchKey = ""
        searchTotal = 0
        searchError = null
        searchLoading = false
        librariesJob?.cancel()
        serverOffline = false
        libraries = emptyList()
        librariesLoading = false
        librariesError = null
    }

    fun signOut() {
        val server = serverRegistry.activeEntry.value ?: return
        val account = serverRegistry.activeAccount.value ?: return
        navigate(AppRoute.Forget(server, account))
    }

    suspend fun forget(request: AppRoute.Forget, removeServer: Boolean) {
        val server = request.server
        val account = request.account
        val active = serverRegistry.activeServerId.value == server.id
        if (account == null || removeServer) {
            if (account == null) serverRegistry.remove(server.id)
            else check(authRepository.signOutAccount(server.id, account.localAccountId, removeServer = true))
            trace("server-removed:active=$active")
        } else if (!active || serverRegistry.activeAccountId.value != account.localAccountId) {
            check(authRepository.signOutAccount(server.id, account.localAccountId))
            startup.forgetRemovedAccount(serverRegistry.accounts.value)
            trace("account-removed:active=false")
            back()
            return
        } else {
            // Logout also clears credentials locally when the server is offline.
            if (account.needsSignIn) tokenManager.signOutCurrentServer()
            else check(authRepository.logout(authRepository.captureSignOutTarget()))
            trace("account-removed:active=true")
        }
        startup.forgetRemovedAccount(serverRegistry.accounts.value)
        if (!active) {
            back()
            return
        }
        activeProfile = null
        clearBrowseState()
        profiles = emptyList()
        backStack.clear()
        // A promoted server must go through the full switch before any new
        // profile reads. Always let the viewer choose the next account.
        val next = serverRegistry.activeEntry.value
        if (removeServer) {
            if (next != null && !cleartextConsent.requiresApproval(next.url)) {
                authRepository.switchToServer(next.id)
                profileRepository.clearProfile()
            } else tokenManager.switchActiveServer(null)
        }
        val destination = when {
            next == null -> AppRoute.ServerSetup
            removeServer || serverRegistry.accounts.value.isNotEmpty() -> AppRoute.Accounts
            else -> AppRoute.Login(next.url)
        }
        if (destination == AppRoute.Accounts) backStack.add(AppRoute.ServerSetup)
        replace(destination)
    }

    fun showProfileMenu() { profileMenuOpen = true }
    fun hideProfileMenu() { profileMenuOpen = false }
}

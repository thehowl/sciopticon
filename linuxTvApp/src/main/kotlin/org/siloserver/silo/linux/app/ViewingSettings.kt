package org.siloserver.silo.linux.app

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.siloserver.silo.domain.player.BufferingQualityMode
import org.siloserver.silo.domain.player.IntroSkipMode
import org.siloserver.silo.domain.settings.ProfileSettingsController
import org.siloserver.silo.domain.settings.TitleArtController
import org.siloserver.silo.domain.settings.TitleArtPreference
import org.siloserver.silo.linux.playback.VideoSizing
import org.siloserver.silo.linux.ui.DesktopArtworkLayout
import org.siloserver.silo.linux.ui.overlays.CardOverlayUiState
import org.siloserver.silo.model.playback.DefaultResumeRewindSeconds
import org.siloserver.silo.model.settings.AppLanguage
import org.siloserver.silo.model.settings.CardPresentation
import org.siloserver.silo.model.settings.DesktopStrings
import org.siloserver.silo.model.settings.EffectiveSettingValue
import org.siloserver.silo.model.settings.EpisodeSpoilerPrefs
import org.siloserver.silo.model.settings.EpisodeSpoilers
import org.siloserver.silo.model.settings.NextEpisodeMode
import org.siloserver.silo.model.settings.PlaybackSettingsKeys as Keys
import org.siloserver.silo.model.settings.PlaybackSpeedRange
import org.siloserver.silo.model.settings.QualityPresets
import org.siloserver.silo.model.settings.SeekDirection
import org.siloserver.silo.model.settings.SeekIntervalPair
import org.siloserver.silo.model.settings.SeekIntervals
import org.siloserver.silo.model.settings.SeekMedia
import org.siloserver.silo.model.settings.SettingKeys
import org.siloserver.silo.model.settings.SubtitleAppearance
import org.siloserver.silo.model.settings.SubtitleBackgroundStylePreset
import org.siloserver.silo.model.settings.SubtitleBrightness
import org.siloserver.silo.model.settings.ThemeMusicMode
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.api.OverlayConfigResponse
import org.siloserver.silo.repository.SettingsRepository
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal val LocalSpoilers = compositionLocalOf { EpisodeSpoilerPrefs.NONE }
internal val LocalShowAdvisoryAge = compositionLocalOf { false }
internal val LocalCards = compositionLocalOf { CardPresentation.DEFAULT }
internal val LocalStrings = compositionLocalOf { DesktopStrings.forLanguage(null) }

/** The server resolves profile/device precedence. Keep a separate local rewind time per viewer. */
internal class ViewingSettings(
    private val app: SiloAppState,
    private val repo: SettingsRepository,
    private val profileSettings: ProfileSettingsController,
    private val artwork: DesktopArtworkLayout,
) {
    private val keys = listOf(
        Keys.IntroSkipMode, Keys.AutoSkipCredits, Keys.AutoPlayNext, Keys.NextUpPromptSeconds,
        Keys.AudioLanguage, SettingKeys.PLAYBACK_SUBTITLE_LANGUAGE, SettingKeys.PLAYBACK_SUBTITLE_MODE,
        SettingKeys.PLAYBACK_SHOW_FORCED_SUBTITLES, Keys.SubtitleAppearance,
        Keys.PreferredQuality, Keys.MaxBitrateKbps, SettingKeys.CATALOG_METADATA_LANGUAGE,
        SettingKeys.UI_CARD_PRESENTATION, TitleArtController.KEY,
        Keys.PlaybackSpeed, Keys.SleepTimerDefaultMinutes, Keys.SubtitleSyncMs,
    ) + EpisodeSpoilers.KEYS
    private var values by mutableStateOf(emptyMap<String, EffectiveSettingValue>())
    private val badgeKeys = listOf(SettingKeys.UI_CARD_OVERLAYS, SettingKeys.UI_CARD_OVERLAYS_ENABLED)
    private var badgeConfig: OverlayConfigResponse? = null
    var badges by mutableStateOf<CardOverlayUiState?>(null)
        private set
    private var operation: Job? = null
    private var lastForegroundRefresh: TimeMark? = null
    // Buttons repeat faster than a settings round trip. Keep the last choice for
    // each control until the previous write has resolved for this viewer.
    private val pendingPlayback = mutableMapOf<String, JsonPrimitive>()
    var titleArt by mutableStateOf(TitleArtPreference())
        private set
    // Never start writing to other displays until this viewer opts in.
    private var subtitleScopeKey = ""
    private var allowProfileSubtitles by mutableStateOf(false)
    private var contractRevision by mutableStateOf(0)
    val appLanguageSupported get() = contractRevision >= AppLanguage.MIN_CONTRACT_REVISION && supports(AppLanguage.KEY)
    val appLanguage get() = app.language.choice
    val profileTimingSupported get() = contractRevision >= Keys.SubtitleSyncProfileMinRevision && supports(Keys.SubtitleSyncMs)
    private val subtitleKeys get() = buildList {
        add(Keys.SubtitleAppearance)
        if (supports(Keys.SubtitleBrightness)) add(Keys.SubtitleBrightness)
        if (profileTimingSupported) add(Keys.SubtitleSyncMs)
    }
    val profileSubtitles get() = allowProfileSubtitles && supports(Keys.SubtitleAppearance) && subtitleKeys.none(::overridden)

    // Older servers have no profile skip keys. Remember audiobook taps on
    // this device for the current server, account and profile only.
    private val localTaps = mutableStateMapOf<String, Int?>()
    private val localTapChoices = listOf(10, 15, 30, 60)
    private var profileScope = ""

    private var rewindKey = ""
    private var audioTabKey = ""
    private var audioDelayKey = ""
    private var modeKey = ""
    private var autoTestKey = ""
    var autoTest by mutableStateOf(false)
        private set
    var bufferingMode by mutableStateOf(BufferingQualityMode.Default)
        private set
    var audioDelayMs by mutableStateOf(0)
        private set
    // The existing device preference now controls Audiobooks independently of Music.
    var showAudio by mutableStateOf(true)
        private set
    private var limitKey = ""
    private var autoplayKey = ""
    private var localAutoplay by mutableStateOf(false)
    var rewind by mutableStateOf(DefaultResumeRewindSeconds.toInt())
        private set
    var autoplayLimit by mutableStateOf(3)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set

    fun value(key: String) = (values[key]?.value as? JsonPrimitive)?.contentOrNull
    fun suggestions(key: String) = values[key]?.suggestedValues.orEmpty()
    val supportsOpacity get() = (values[Keys.SubtitleAppearance]?.value as? JsonObject)
        ?.containsKey(SubtitleAppearance.TEXT_OPACITY_FIELD) == true
    private fun SubtitleAppearance.withDarkBackground() =
        copy(backgroundStyle = SubtitleBackgroundStylePreset.Box, backgroundColor = "#000000", backgroundOpacity = 75)

    val appearance: SubtitleAppearance get() {
        val setting = values[Keys.SubtitleAppearance]
        val style = SubtitleAppearance.decode(setting?.value?.toString())
        // Give plain text a dark backing on the Deck. Leave saved styles and server policy intact.
        return if (setting == null || setting.source == EffectiveSettingValue.SOURCE_DEFAULT &&
            setting.scope == null && !setting.constrained) {
            style.withDarkBackground()
        } else style
    }
    val brightness get() = SubtitleBrightness.decode(values[Keys.SubtitleBrightness]?.value?.toString())
    private val cardsKey get() = "${SettingKeys.UI_CARD_PRESENTATION}:$profileScope"
    var cards by artwork.cards
        private set
    val cardScope get() = values[SettingKeys.UI_CARD_PRESENTATION]?.scope
    val viewport get() = artwork.viewport
    val resolution get() = QualityPresets.normalizeResolution(value(Keys.PreferredQuality))
    val bitrate get() = value(Keys.MaxBitrateKbps)?.toIntOrNull()?.takeIf { it > 0 }
    fun supports(key: String) = key in values
    val showAdvisoryAge get() = value(SettingKeys.CATALOG_SHOW_ADVISORY_AGE).toBoolean()

    fun tapChoices(key: String) = when {
        supports(key) -> SeekIntervals.CHOICES
        key in localTaps && (values.isNotEmpty() || error != null) -> localTapChoices
        else -> emptyList()
    }

    // Keep ten-second taps in both directions unless the viewer chose an interval.
    fun tapSeconds(key: String): Int {
        val setting = values[key] ?: return localTaps[key] ?: 10
        return setting.takeIf { it.scope == "profile" }?.let { SeekIntervals.decodeOrNull(it.value) } ?: 10
    }

    fun saveTap(key: String, seconds: Int?) {
        if (supports(key)) {
            save(key, seconds?.let { JsonPrimitive(it) })
        } else if (key in localTaps && seconds != null && seconds in localTapChoices) {
            localTaps[key] = seconds
            app.preferences.edit().putInt("$key:$profileScope", seconds).apply()
        }
    }

    val savedAudiobookTaps: Map<String, Int>
        get() = buildMap {
            for (direction in SeekDirection.entries) {
                val key = SeekIntervals.key(SeekMedia.Audiobook, direction)
                val seconds = localTaps[key] ?: continue
                if (this@ViewingSettings.values[key]?.constrained == false && seconds != tapSeconds(key)) put(key, seconds)
            }
        }

    fun importAudiobookTaps() {
        val changes = savedAudiobookTaps
        if (changes.isNotEmpty()) resolve(null, null, tapChanges = changes)
    }

    fun taps(media: SeekMedia) = SeekIntervalPair(
        tapSeconds(SeekIntervals.key(media, SeekDirection.Back)),
        tapSeconds(SeekIntervals.key(media, SeekDirection.Forward)),
    )
    val intro get() = IntroSkipMode.fromWire(value(Keys.IntroSkipMode)) ?: IntroSkipMode.Default
    val skipRecap get() = value(Keys.AutoSkipRecap).toBoolean()
    val skipCredits get() = value(Keys.AutoSkipCredits).toBoolean()
    val themeMusic get() = ThemeMusicMode.from(value(Keys.ThemeMusicEnabled).toBoolean(), value(Keys.ThemeMusicLoop).toBoolean())
    val videoSizing get() = VideoSizing.entries.find { it.wire == value(Keys.VideoGravity) } ?: VideoSizing.Fit
    val videoSpeed get() = PlaybackSpeedRange.normalize(value(Keys.PlaybackSpeed)?.toDoubleOrNull() ?: 1.0)
    val timerMinutes get() = value(Keys.SleepTimerDefaultMinutes)?.toIntOrNull()?.coerceIn(0, 240) ?: 30
    val subtitleDelayMs get() = value(Keys.SubtitleSyncMs)?.toLongOrNull()?.coerceIn(-10000, 10000) ?: 0L
    val nextPrompt get() = value(Keys.NextUpPromptSeconds)?.toIntOrNull()?.coerceIn(0, 120) ?: 30
    // Keep an untouched Sciopticon installation opt-in. Honor an explicit server preference.
    val nextEpisode get() = NextEpisodeMode.from(
        nextUpEnabled = value(Keys.NextUpEnabled)?.toBooleanStrictOrNull() ?: true,
        autoPlayNext = if (values[Keys.AutoPlayNext]?.scope == null) localAutoplay else value(Keys.AutoPlayNext).toBoolean(),
    )
    val autoplay get() = nextEpisode.autoPlayNext
    val showNextUp get() = nextEpisode.nextUpEnabled
    // Keep unrevealed stills off screen until this profile's first read finishes.
    val spoilers get() = if (values.isEmpty() && (busy || error != null)) EpisodeSpoilerPrefs(true, true) else EpisodeSpoilerPrefs(
        hideImages = value(SettingKeys.CATALOG_HIDE_UNWATCHED_EPISODE_IMAGES).toBoolean(),
        hideOverviews = value(SettingKeys.CATALOG_HIDE_UNWATCHED_EPISODE_OVERVIEWS).toBoolean(),
    )

    fun clear() {
        operation?.cancel()
        lastForegroundRefresh = null
        pendingPlayback.clear()
        localTaps.clear()
        allowProfileSubtitles = false
        contractRevision = 0
        operation = null
        values = emptyMap()
        app.language.choice = null
        cards = CardPresentation.DEFAULT
        badgeConfig = null
        badges = null
        bufferingMode = BufferingQualityMode.Default
        titleArt = TitleArtPreference()
        localAutoplay = false
        autoTest = false
        error = null
        busy = false
    }

    fun load() {
        clear()
        val entry = app.serverRegistry.activeEntry.value ?: return
        val profile = app.activeProfile ?: return
        profileScope = "${entry.id}:${entry.accountId}:${profile.id}"
        // Home may request artwork before the server returns this profile's preferences.
        cards = CardPresentation.decodeOrDefault(app.preferences.getString(cardsKey))
        for (direction in SeekDirection.entries) {
            val key = SeekIntervals.key(SeekMedia.Audiobook, direction)
            localTaps[key] = app.preferences.getInt("$key:$profileScope").takeIf { it in localTapChoices }
        }
        subtitleScopeKey = "profile-subtitles:${entry.id}:${entry.accountId}:${profile.id}"
        allowProfileSubtitles = app.preferences.getBoolean(subtitleScopeKey)
        rewindKey = "rewind:${entry.id}:${entry.accountId}:${profile.id}"
        audioTabKey = "audio-tab:${entry.id}:${entry.accountId}:${profile.id}"
        modeKey = "buffering:${entry.id}:${entry.accountId}:${profile.id}"
        autoTestKey = "quick-test:${entry.id}:${entry.accountId}:${profile.id}"
        autoTest = app.preferences.getBoolean(autoTestKey)
        bufferingMode = BufferingQualityMode.fromWire(app.preferences.getString(modeKey)) ?: BufferingQualityMode.Default
        showAudio = app.preferences.getBoolean(audioTabKey, true)
        audioDelayKey = "${Keys.AudioSyncMs}:${entry.id}:${entry.accountId}:${profile.id}"
        audioDelayMs = app.preferences.getInt(audioDelayKey).coerceIn(-5000, 5000)
        rewind = app.preferences.getInt(rewindKey, DefaultResumeRewindSeconds.toInt()).coerceIn(0, 30)
        limitKey = "autoplay-limit:${entry.id}:${entry.accountId}:${profile.id}"
        autoplayLimit = app.preferences.getInt(limitKey, 3)
        autoplayKey = "autoplay:${entry.id}:${profile.id}"
        localAutoplay = app.preferences.getBoolean(autoplayKey)
        refresh()
    }

    fun toggleAutoTest() {
        autoTest = !autoTest
        app.preferences.edit().putBoolean(autoTestKey, autoTest).apply()
        app.trace("connection-auto:$autoTest")
    }

    fun toggleAudioTab() {
        showAudio = !showAudio
        app.preferences.edit().putBoolean(audioTabKey, showAudio).apply()
        if (!showAudio && app.selectedTab == ShellTab.Audio) app.selectedTab = ShellTab.Home
        if (!showAudio && app.searchKind == SearchKind.Audiobooks) app.changeSearchKind(SearchKind.All)
        else if (app.searchQuery.isNotBlank()) app.runSearch()
        app.trace("audio-tab:$showAudio")
    }

    fun setAutoplay(on: Boolean) = setNextEpisode(if (on) NextEpisodeMode.AutoPlay else NextEpisodeMode.Ask)

    fun setNextEpisode(mode: NextEpisodeMode) {
        if (!supports(Keys.AutoPlayNext)) {
            if (busy) return
            localAutoplay = mode.autoPlayNext
            app.preferences.edit().putBoolean(autoplayKey, localAutoplay).apply()
            app.trace("autoplay:$localAutoplay")
            return
        }
        // Set autoplay before opening Up Next so a partial change to Ask
        // can't start a countdown using the previous autoplay value.
        resolve(null, null, deviceChanges = buildMap {
            put(Keys.AutoPlayNext, JsonPrimitive(mode.autoPlayNext))
            if (supports(Keys.NextUpEnabled)) put(Keys.NextUpEnabled, JsonPrimitive(mode.nextUpEnabled))
        })
    }

    fun setThemeMusic(mode: ThemeMusicMode) = resolve(null, null, deviceChanges = mapOf(
        Keys.ThemeMusicLoop to JsonPrimitive(mode.loop),
        Keys.ThemeMusicEnabled to JsonPrimitive(mode.enabled),
    ))

    fun modeOverridden(key: String) = Keys.deviceOverrideGroup(key).any(::overridden)

    fun clearMode(key: String) = resolve(null, null,
        deviceChanges = Keys.deviceOverrideGroup(key).filter(::overridden).associateWith { null })

    fun saveLimit(count: Int) {
        autoplayLimit = count
        app.preferences.edit().putInt(limitKey, count).apply()
        app.trace("autoplay-limit:$count")
    }

    fun saveAudioDelay(ms: Int) {
        audioDelayMs = ms.coerceIn(-5000, 5000)
        app.preferences.edit().putInt(audioDelayKey, audioDelayMs).apply()
    }

    fun saveRewind(seconds: Int) {
        rewind = seconds
        app.preferences.edit().putInt(rewindKey, seconds).apply()
        app.trace("resume-rewind:$seconds")
    }

    fun refresh() = resolve(null, null)

    fun refreshOnReturn() {
        // As on TV, avoid reloading the full settings contract for every brief focus change.
        if (operation?.isActive == true || lastForegroundRefresh?.elapsedNow()?.let { it < 30.seconds } == true) return
        resolve(null, null, background = true)
    }

    fun save(key: String, value: JsonElement?) = resolve(key, value)

    val playbackOverrides get() = Keys.PlaybackResetDeviceSettings.filter(::overridden)
    fun resetPlayback() = resolve(null, null, deviceChanges = playbackOverrides.associateWith { null })

    fun changeSubtitleScope(share: Boolean) {
        if (busy) return
        val changes = buildMap<String, JsonElement?> {
            if (share) {
                for (id in subtitleKeys) if (overridden(id)) put(id, null)
            } else {
                put(Keys.SubtitleAppearance, appearanceValue(appearance))
                if (supports(Keys.SubtitleBrightness)) {
                    put(Keys.SubtitleBrightness, Json.parseToJsonElement(brightness.toJsonString()))
                }
            }
        }
        resolve(null, null, deviceChanges = changes, shareSubtitles = share)
    }

    private fun saveSubtitleScope(share: Boolean) {
        allowProfileSubtitles = share
        app.preferences.edit().putBoolean(subtitleScopeKey, share).apply()
    }

    fun rememberSpeed(speed: Double) {
        rememberPlayback(Keys.PlaybackSpeed, JsonPrimitive(speed))
    }

    fun rememberTimer(minutes: Int) {
        if (minutes > 0) rememberPlayback(Keys.SleepTimerDefaultMinutes, JsonPrimitive(minutes))
    }

    fun rememberSubtitleDelay(ms: Long) = rememberPlayback(Keys.SubtitleSyncMs, JsonPrimitive(ms))

    private fun rememberPlayback(key: String, value: JsonPrimitive) {
        if (!supports(key)) return
        if (busy) pendingPlayback[key] = value else save(key, value)
    }

    // Both Linux video paths render to SDR. Keep the profile's other ranges intact.
    private fun brightnessValue(sdr: Int) = Json.parseToJsonElement(brightness.copy(sdr = sdr).toJsonString())

    fun saveBrightness(sdr: Int) = save(Keys.SubtitleBrightness, brightnessValue(sdr))

    private val defaultStyle = SubtitleAppearance.DEFAULT.withDarkBackground()
    val canResetSubtitleStyle get() = appearance != defaultStyle || brightness.sdr != SubtitleBrightness.DEFAULT.sdr

    fun resetSubtitleStyle() {
        val changes = buildMap {
            if (appearance != defaultStyle) put(Keys.SubtitleAppearance, appearanceValue(defaultStyle))
            if (supports(Keys.SubtitleBrightness) && brightness.sdr != SubtitleBrightness.DEFAULT.sdr) {
                put(Keys.SubtitleBrightness, brightnessValue(SubtitleBrightness.DEFAULT.sdr))
            }
        }
        if (changes.isNotEmpty()) resolve(null, null, styleReset = changes)
    }

    fun saveAppearance(style: SubtitleAppearance) = save(Keys.SubtitleAppearance, appearanceValue(style))

    private fun appearanceValue(style: SubtitleAppearance): JsonObject {
        val wire = Json.parseToJsonElement(style.toJsonString()).jsonObject
        return if (supportsOpacity) wire else JsonObject(wire - SubtitleAppearance.TEXT_OPACITY_FIELD)
    }

    fun saveCards(cards: CardPresentation?, deviceOnly: Boolean) =
        resolve(SettingKeys.UI_CARD_PRESENTATION, cards?.toJsonElement(), tvFamily = !deviceOnly)

    fun saveTitleArt(choice: TitleArtPreference) {
        if (busy || !supports(TitleArtController.KEY)) return
        operation?.cancel()
        busy = true
        error = null
        operation = app.scope.launch {
            try {
                val owner = app.tokenManager.snapshotCurrentScope()
                if (owner?.profileId == null) {
                    error = "Choose a profile to change title art."
                    return@launch
                }
                val controller = TitleArtController(repo)
                val result = if (choice.appliesToAllDevices != titleArt.appliesToAllDevices) {
                    controller.setAppliesToAllDevices(choice.appliesToAllDevices, choice.showTitleArt, owner)
                } else controller.setShowTitleArt(choice.showTitleArt, choice.appliesToAllDevices, owner)
                if (!isActive) return@launch
                when (result) {
                    is TitleArtController.WriteResult.Saved -> titleArt = result.resolved ?: choice
                    is TitleArtController.WriteResult.Failed -> error = "Couldn't save the title art preference."
                }
            } finally {
                if (isActive) busy = false
            }
        }
    }

    private fun resolve(
        key: String?, value: JsonElement?, tvFamily: Boolean = false,
        deviceChanges: Map<String, JsonElement?> = emptyMap(), shareSubtitles: Boolean? = null,
        tapChanges: Map<String, Int> = emptyMap(),
        styleReset: Map<String, JsonElement> = emptyMap(),
        background: Boolean = false,
    ) {
        if (busy) return
        // A foreground recheck never blocks the controls or wins over a later edit.
        operation?.cancel()
        if (!background) {
            busy = true
            error = null
        }
        operation = app.scope.launch {
            try {
                val owner = app.tokenManager.snapshotCurrentScope()
                if (owner?.profileId == null) {
                    if (!background) error = "Choose a profile to change viewing preferences."
                    return@launch
                }
                // Opt out of profile writes immediately, even if saving this device's copy fails.
                if (shareSubtitles == false) saveSubtitleScope(false)
                // Re-read even after a lost response. Retry only the overrides still on this device.
                for ((id, setting) in deviceChanges) {
                    val result = if (setting == null) repo.clearProfileDeviceValue(id, owner)
                    else repo.setProfileDeviceValue(id, setting, owner)
                    if (!isActive) return@launch
                    if (result !is ApiResult.Success) break
                }
                // Keep both writes bound to this profile. A lost response can still
                // mean success, so read both directions back before offering a retry.
                for ((id, seconds) in tapChanges) {
                    repo.setProfileValue(id, JsonPrimitive(seconds), owner)
                    if (!isActive) return@launch
                }
                // Keep both parts of a style reset on the scope shown in the confirmation.
                val shareStyle = styleReset.isNotEmpty() && profileSubtitles
                for ((id, setting) in styleReset) {
                    if (shareStyle) repo.setProfileValue(id, setting, owner)
                    else repo.setProfileDeviceValue(id, setting, owner)
                    if (!isActive) return@launch
                }
                if (key == AppLanguage.KEY && value != null) {
                    // The picker follows the profile. A failed save must leave
                    // this device's language override intact.
                    val saved = repo.setProfileValue(key, value, owner)
                    if (!isActive) return@launch
                    if (saved !is ApiResult.Success) {
                        error = saved.displayError("Couldn't save the app language. Try again.")
                        return@launch
                    }
                    // The override may have changed since we opened the picker.
                    repo.clearProfileDeviceValue(key, owner)
                    if (!isActive) return@launch
                } else if (key == SettingKeys.CATALOG_METADATA_LANGUAGE) {
                    // This write also invalidates cached descriptions in the old language.
                    val result = profileSettings.setMetadataLanguage((value as? JsonPrimitive)?.contentOrNull.orEmpty())
                    if (!isActive) return@launch
                    if (!result.succeeded) {
                        error = "Couldn't save the description language."
                        return@launch
                    }
                    app.homeViewModel?.refresh()
                    if (app.searchQuery.isNotBlank()) app.runSearch()
                } else if (key != null) {
                    val result = when {
                        (key in SeekIntervals.KEYS || key in badgeKeys) && value == null -> repo.clearProfileValue(key, owner)
                        (key in EpisodeSpoilers.KEYS || key in SeekIntervals.KEYS || key in badgeKeys ||
                            key == SettingKeys.CATALOG_SHOW_ADVISORY_AGE ||
                            profileSubtitles && key in subtitleKeys) && value != null ->
                            repo.setProfileValue(key, value, owner)
                        tvFamily && value != null -> repo.setProfileClientValue(key, value, owner)
                        tvFamily -> repo.clearProfileClientValue(key, owner)
                        value != null -> repo.setProfileDeviceValue(key, value, owner)
                        else -> repo.clearProfileDeviceValue(key, owner)
                    }
                    if (!isActive) return@launch
                    if (result !is ApiResult.Success) {
                        error = result.displayError("Couldn't save this preference.")
                        return@launch
                    }
                }
                // Older servers reject the entire batch if they don't know a key.
                val mode = Keys.BufferingQualityMode
                val refresh = key == null && deviceChanges.isEmpty() && shareSubtitles == null &&
                    tapChanges.isEmpty() && styleReset.isEmpty()
                val manifest = if (refresh) app.settingsApi.contractKeys() else null
                if (!isActive) return@launch
                val languageAvailable = if (manifest is ApiResult.Success && AppLanguage.KEY in manifest.data) {
                    when (val caps = repo.contractCapabilities()) {
                        is ApiResult.Success -> AppLanguage.isSupported(caps.data)
                        is ApiResult.Error -> caps.code != 404 && appLanguageSupported
                        is ApiResult.NetworkError -> appLanguageSupported
                    }
                } else appLanguageSupported
                if (!isActive) return@launch
                val extras = (badgeKeys + mode + Keys.SubtitleBrightness + SettingKeys.CATALOG_SHOW_ADVISORY_AGE +
                    Keys.AutoSkipRecap + Keys.NextUpEnabled + Keys.ThemeMusicEnabled + Keys.ThemeMusicLoop +
                    Keys.VideoGravity + AppLanguage.KEY + SeekIntervals.KEYS).filter { id ->
                    (id != AppLanguage.KEY || languageAvailable) &&
                        (if (manifest is ApiResult.Success) id in manifest.data else supports(id))
                }
                val available = mode in extras
                val result = app.settingsApi.effectiveValues(keys + extras, emptyList(), emptyList(), owner)
                if (!isActive) return@launch
                if (result is ApiResult.Success) {
                    if (background) {
                        lastForegroundRefresh = TimeSource.Monotonic.markNow()
                        if (values.isEmpty()) error = null
                    }
                    values = result.data.settings.associateBy { it.key }
                    val presentation = CardPresentation.decodeOrDefault(values[SettingKeys.UI_CARD_PRESENTATION]?.value)
                    if (presentation != cards) {
                        cards = presentation
                        app.preferences.edit().putString(cardsKey, cards.serialize()).apply()
                    }
                    contractRevision = result.data.revision
                    app.language.choice = this@ViewingSettings.value(AppLanguage.KEY)?.takeIf { appLanguageSupported && it.isNotBlank() }
                    if (key == AppLanguage.KEY && (overridden(key) || !appLanguageSupported ||
                            appLanguage != (value as? JsonPrimitive)?.contentOrNull)) {
                        error = "Saved for the profile. Couldn't confirm the language on this device."
                    }
                    if (tapChanges.isNotEmpty()) {
                        val missing = tapChanges.filter { (id, seconds) -> !supports(id) || tapSeconds(id) != seconds }
                        app.trace("audiobook-import:requested=${tapChanges.size}:unconfirmed=${missing.size}")
                        error = when {
                            missing.isEmpty() -> null
                            missing.size > 1 -> "Couldn't confirm either skip interval. Try again."
                            tapChanges.size == 1 -> "Couldn't confirm this skip interval. Try again."
                            SettingKeys.PLAYER_AUDIOBOOK_SKIP_BACK_SECONDS in missing ->
                                "Saved Skip forward. Couldn't confirm Skip back. Try again."
                            else -> "Saved Skip back. Couldn't confirm Skip forward. Try again."
                        }
                    }
                    if (styleReset.isNotEmpty()) {
                        val confirmed = styleReset.all { (id, expected) -> values[id]?.value == expected }
                        app.trace("subtitle-style-reset:profile=$shareStyle:requested=${styleReset.size}:confirmed=$confirmed")
                        if (!confirmed) error = "Some subtitle settings couldn’t be reset. Try again."
                    }
                    if (shareSubtitles != null) {
                        val confirmed = if (shareSubtitles) {
                            supports(Keys.SubtitleAppearance) && deviceChanges.keys.all(::supports) && subtitleKeys.none(::overridden)
                        } else deviceChanges.keys.all(::overridden)
                        if (confirmed && shareSubtitles) saveSubtitleScope(true)
                        if (!confirmed) {
                            error = if (shareSubtitles) "Some subtitle settings couldn’t be reset. Try again."
                            else "Future edits will stay here, but the current style couldn’t be copied in full."
                        }
                        app.trace("subtitle-scope:profile=$profileSubtitles:confirmed=$confirmed")
                    } else if (deviceChanges.values.any { it != null }) {
                        val confirmed = deviceChanges.all { (id, expected) -> overridden(id) && values[id]?.value == expected }
                        app.trace("mode-save:confirmed=$confirmed")
                        if (!confirmed) error = "Couldn't confirm the new setting. Try again."
                        else if (Keys.AutoPlayNext in deviceChanges) app.trace("autoplay:$autoplay")
                    } else if (deviceChanges.isNotEmpty()) {
                        val confirmed = deviceChanges.keys.all { supports(it) && !overridden(it) }
                        app.trace("playback-reset:requested=${deviceChanges.size}:confirmed=$confirmed")
                        if (!confirmed) error = "Some playback settings couldn’t be reset. Try again."
                    }
                    if (available || manifest is ApiResult.Success) {
                        bufferingMode = BufferingQualityMode.fromWire(this@ViewingSettings.value(mode)) ?: BufferingQualityMode.Default
                        app.preferences.edit().putString(modeKey, bufferingMode.wireValue.takeIf { available }).apply()
                    }
                    app.trace("buffering-mode:${bufferingMode.wireValue}:supported=$available")
                    app.trace("playback-defaults:speed=$videoSpeed:timer=$timerMinutes:subtitle_ms=$subtitleDelayMs:sizing=$videoSizing")
                    titleArt = values[TitleArtController.KEY]?.let(TitleArtController.Companion::preferenceOf) ?: TitleArtPreference()
                    app.trace("viewing-settings:count=${values.size}:intro=${intro.wireValue}:credits=$skipCredits" +
                        ":next=$nextPrompt:autoplay=$autoplay:images=${spoilers.hideImages}:overviews=${spoilers.hideOverviews}" +
                        ":resolution=$resolution:bitrate=$bitrate:recap=$skipRecap:next_up=$showNextUp")
                    app.trace("description-language:${this@ViewingSettings.value(SettingKeys.CATALOG_METADATA_LANGUAGE) ?: "library"}")
                    app.trace("cards:${cards.posterSize.raw}:${cardScope ?: "default"}")
                    if (badgeKeys.any(::supports)) {
                        if (refresh || badgeConfig == null) {
                            val config = repo.overlayConfig()
                            if (!isActive) return@launch
                            if (config is ApiResult.Success) badgeConfig = config.data
                        }
                        badges = badgeConfig?.let { CardOverlayUiState(it, values, result.data.revision) }
                        badges?.let { app.trace("badges:enabled=${it.enabled}:preset=${it.prefs.preset.raw}:custom=${it.customLayout}") }
                    } else badges = null
                } else if (!background) error = result.displayError("Couldn't load viewing preferences.")
            } finally {
                if (isActive && !background) {
                    busy = false
                    pendingPlayback.keys.firstOrNull()?.let { next ->
                        save(next, pendingPlayback.remove(next))
                    }
                }
            }
        }
    }

    fun overridden(key: String) = values[key]?.scope == "profile_device"
}

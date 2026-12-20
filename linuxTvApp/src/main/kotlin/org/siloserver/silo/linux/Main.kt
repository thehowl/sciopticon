package org.siloserver.silo.linux

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.delay
import org.koin.core.context.startKoin
import org.siloserver.silo.di.sharedModules
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.LocalCards
import org.siloserver.silo.linux.ui.overlays.LocalCardOverlayUiState
import org.siloserver.silo.linux.app.LocalShowAdvisoryAge
import org.siloserver.silo.linux.app.LocalSpoilers
import org.siloserver.silo.linux.app.LocalStrings
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.cast.rememberVideoRemote
import org.siloserver.silo.linux.input.GamepadReader
import org.siloserver.silo.linux.input.LocalTvInputRegistry
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.input.TvInputRegistry
import org.siloserver.silo.linux.playback.nativePlaybackAvailable
import org.siloserver.silo.linux.playback.rememberThemeMusic
import org.siloserver.silo.linux.platform.DesktopPaths
import org.siloserver.silo.linux.platform.DesktopLanguage
import org.siloserver.silo.linux.platform.followDisplay
import org.siloserver.silo.linux.platform.requestFullscreen
import org.siloserver.silo.linux.platform.packageRoot
import com.sun.jna.NativeLibrary
import org.siloserver.silo.linux.platform.SCIOPTICON_VERSION
import org.siloserver.silo.linux.platform.desktopPlatformModule
import org.siloserver.silo.linux.screens.AccountsScreen
import org.siloserver.silo.linux.screens.ForgetScreen
import org.siloserver.silo.linux.screens.DetailScreen
import org.siloserver.silo.linux.screens.PlaybackNotice
import org.siloserver.silo.linux.screens.HomeRows
import org.siloserver.silo.linux.screens.LibraryOptions
import org.siloserver.silo.linux.screens.LoginScreen
import org.siloserver.silo.linux.screens.ManageProfiles
import org.siloserver.silo.linux.screens.ShelfLinks
import org.siloserver.silo.linux.screens.ShelfScreen
import org.siloserver.silo.linux.screens.PairDeviceScreen
import org.siloserver.silo.linux.screens.ListeningState
import org.siloserver.silo.linux.screens.PlayerScreen
import org.siloserver.silo.linux.screens.ProfilesScreen
import org.siloserver.silo.linux.screens.ReceiveVideoScreen
import org.siloserver.silo.linux.screens.RequestsScreen
import org.siloserver.silo.linux.screens.ServerSetupScreen
import org.siloserver.silo.linux.screens.ExtrasScreen
import org.siloserver.silo.linux.screens.SettingsScreen
import org.siloserver.silo.linux.screens.ExperimentalScreen
import org.siloserver.silo.linux.screens.PartyScreen
import org.siloserver.silo.linux.screens.SoloPlaybackPrompt
import org.siloserver.silo.linux.screens.ConnectionScreen
import org.siloserver.silo.linux.screens.ViewerUpdates
import org.siloserver.silo.linux.screens.NotificationsScreen
import org.siloserver.silo.linux.screens.ShellScreen
import org.siloserver.silo.linux.screens.CreateAccountScreen
import org.siloserver.silo.linux.screens.PasswordChangeScreen
import org.siloserver.silo.linux.ui.DesktopArtworkLayout
import org.siloserver.silo.linux.ui.LoadingView
import org.siloserver.silo.linux.ui.SiloLinuxTheme
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.network.SiloUserAgent
import org.siloserver.silo.network.apiv2.ProblemText
import org.siloserver.silo.repository.ImageCapabilitiesSession
import java.awt.GraphicsEnvironment
import java.awt.KeyboardFocusManager
import java.beans.PropertyChangeListener
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent

fun main() {
    packageRoot?.resolve("resources/player/lib")?.let { dir ->
        NativeLibrary.addSearchPath("secret-1", dir.toString())
    }
    val paths = DesktopPaths.resolve()
    SiloUserAgent.install(
        product = "Sciopticon",
        version = SCIOPTICON_VERSION,
        build = null,
        channel = if (System.getProperty("jpackage.app-path") == null) "dev" else "release",
    )
    val koinApp = startKoin {
        modules(sharedModules() + desktopPlatformModule(paths))
    }
    val artwork = koinApp.koin.get<DesktopArtworkLayout>()
    val language = koinApp.koin.get<DesktopLanguage>()
    ProblemText.localize = { language.strings.problem(it) }
    val fullscreen = when (System.getenv("SCIOPTICON_FULLSCREEN") ?: System.getProperty("silo.fullscreen")) {
        "0" -> false
        "1" -> true
        else -> !System.getenv("SteamGameId").isNullOrEmpty() || !System.getenv("GAMESCOPE_WAYLAND_DISPLAY").isNullOrEmpty() ||
            packageRoot?.resolve("resources/player/mpv")?.toFile()?.canExecute() == true
    }
    val nativeVideo = fullscreen && nativePlaybackAvailable()
    application {
        val inputRegistry = remember { TvInputRegistry() }
        val appScope = rememberCoroutineScope()
        val appState = remember { SiloAppState(koinApp.koin, appScope) }
        val windowState = if (fullscreen) {
            // Start at screen size even on displays without a window manager.
            val screen = remember { GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration.bounds }
            rememberWindowState(
                size = DpSize(screen.width.dp, screen.height.dp),
                position = WindowPosition(screen.x.dp, screen.y.dp),
            )
        } else {
            rememberWindowState(size = DpSize(1280.dp, 800.dp))
        }

        DisposableEffect(Unit) {
            val reader = GamepadReader(inputRegistry)
            // The player HUD leaves focus here. A desktop switch must stop
            // held D-pad repeats.
            val manager = KeyboardFocusManager.getCurrentKeyboardFocusManager()
            val focusListener = PropertyChangeListener {
                appState.trace("input-foreground:${it.newValue != null}")
                if (it.newValue == null) inputRegistry.releaseKeys()
                reader.setForeground(it.newValue != null, it.oldValue as? java.awt.Window) { appState.startup.hidden() }
            }
            manager.addPropertyChangeListener("focusedWindow", focusListener)
            reader.start()
            onDispose {
                manager.removePropertyChangeListener("focusedWindow", focusListener)
                reader.stop()
            }
        }
        LaunchedEffect(Unit) {
            koinApp.koin.get<ImageCapabilitiesSession>().start(appScope)
            appState.bootstrap()
        }

        var closing by remember { mutableStateOf(false) }
        Window(
            onCloseRequest = { closing = true },
            title = "Sciopticon",
            icon = androidx.compose.ui.res.painterResource("icon.png"),
            state = windowState,
            undecorated = fullscreen,
            onPreviewKeyEvent = { event -> handleKeyboard(event, inputRegistry) },
        ) {
            if (closing || appState.updates.exitRequested) {
                // Remove the player first. Its disposal posts the final sample
                // to the app scope, which exitApplication would cancel.
                LaunchedEffect(Unit) {
                    appState.awaitPlaybackStop()
                    // Closing an unanswered prompt must not renew the time
                    // during which the last viewer can open without asking.
                    if (appState.activeProfile != null && appState.route != AppRoute.Returning) {
                        appState.startup.recordExit()
                    }
                    exitApplication()
                }
                return@Window
            }
            if (fullscreen) LaunchedEffect(window) { followDisplay(window) }
            DisposableEffect(window) {
                val listener = object : WindowAdapter() {
                    override fun windowOpened(event: WindowEvent) {
                        if (fullscreen) requestFullscreen(event.window)
                    }

                    override fun windowActivated(event: WindowEvent) {
                        appState.windowRestored()
                        appState.returnedToForeground()
                    }

                    override fun windowIconified(event: WindowEvent) {
                        appState.startup.hidden()
                    }

                    override fun windowDeiconified(event: WindowEvent) {
                        appState.windowRestored()
                    }
                }
                window.addWindowListener(listener)
                onDispose { window.removeWindowListener(listener) }
            }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val density = LocalDensity.current
                val scale = minOf(maxWidth.value / 1280f, maxHeight.value / 720f).coerceAtLeast(0.5f)
                CompositionLocalProvider(
                    LocalTvInputRegistry provides inputRegistry,
                    LocalStrings provides language.strings,
                    LocalSpoilers provides appState.viewing.spoilers,
                    LocalShowAdvisoryAge provides appState.viewing.showAdvisoryAge,
                    LocalCards provides appState.viewing.cards,
                    LocalCardOverlayUiState provides appState.viewing.badges,
                    LocalDensity provides Density(density.density * scale, density.fontScale),
                ) {
                    val pixels = LocalDensity.current.density
                    SideEffect {
                        artwork.viewport = DesktopArtworkLayout.Viewport(constraints.maxWidth, constraints.maxHeight, pixels)
                    }
                    SiloLinuxTheme {
                        SiloLinuxRoot(appState, if (nativeVideo) window else null) { closing = true }
                    }
                }
            }
        }
    }
}

internal fun handleKeyboard(event: KeyEvent, registry: TvInputRegistry): Boolean {
    val down = event.type == KeyEventType.KeyDown
    if (!down && event.type != KeyEventType.KeyUp) return false
    if (down && registry.editingText && event.key != Key.Escape) return false
    val action = when (event.key) {
        Key.DirectionUp -> TvAction.Up
        Key.DirectionDown -> TvAction.Down
        Key.DirectionLeft -> TvAction.Left
        Key.DirectionRight -> TvAction.Right
        Key.Enter, Key.NumPadEnter -> TvAction.Select
        Key.Escape -> TvAction.Back
        Key.Spacebar -> TvAction.PlayPause
        Key.M -> TvAction.Menu
        Key.Y -> TvAction.Options
        Key.PageUp -> TvAction.SeekBack
        Key.PageDown -> TvAction.SeekForward
        else -> return false
    }
    registry.dispatchKey(action, down)
    return down
}

@Composable
private fun SiloLinuxRoot(appState: SiloAppState, playerWindow: java.awt.Window?, onExit: () -> Unit) {
    val music = rememberThemeMusic(appState, playerWindow)
    ViewerUpdates(appState)
    Box(Modifier.fillMaxSize().background(TvColors.Background)) {
        val route = appState.route
        // Keep the approved connection when the waiting screen becomes a player.
        val remote = if (route == AppRoute.ReceiveVideo || route is AppRoute.Player) {
            rememberVideoRemote(appState, useMpv = playerWindow != null)
        } else null
        when (route) {
            AppRoute.Starting -> LoadingView("Starting Sciopticon…")
            AppRoute.Returning -> {
                LoadingView("Checking profiles…")
                LaunchedEffect(Unit) { appState.askOnReturn() }
            }
            AppRoute.ServerSetup, AppRoute.AddServer -> ServerSetupScreen(appState, onExit, adding = route == AppRoute.AddServer)
            is AppRoute.Login -> LoginScreen(appState, route)
            AppRoute.SetupAdmin -> CreateAccountScreen(appState)
            AppRoute.PasswordChange -> PasswordChangeScreen(appState)
            AppRoute.Profiles -> ProfilesScreen(appState)
            AppRoute.ManageProfiles -> ManageProfiles(appState)
            is AppRoute.AddProfile -> ManageProfiles(appState, route)
            AppRoute.Shell -> ShellScreen(appState, onExit)
            is AppRoute.Detail -> key(route) { DetailScreen(appState, route, music, useMpv = playerWindow != null) }
            is AppRoute.Extras -> ExtrasScreen(appState, route)
            AppRoute.ReceiveVideo -> ReceiveVideoScreen(appState, remote)
            is AppRoute.Player -> {
                // Replacing a pick keeps the same server shuffle. Leaving playback releases it.
                DisposableEffect(route.shuffle) {
                    onDispose { route.shuffle?.stopInBackground() }
                }
                // Room playback mounts directly in the lobby. Other launches must first leave it.
                var confirm by remember(route) { mutableStateOf(appState.parties.session.room.value != null) }
                if (confirm) {
                    SoloPlaybackPrompt(appState) { confirm = false }
                } else {
                    val listening = remember { ListeningState(appState) }
                    key(route) { PlayerScreen(appState, route, playerWindow, remote, listening) }
                }
            }
            AppRoute.Settings -> SettingsScreen(appState, useMpv = playerWindow != null)
            AppRoute.HomeRows -> HomeRows(appState, homeOnly = true) { appState.back() }
            AppRoute.Accounts, AppRoute.AddAccount -> AccountsScreen(appState, onExit, adding = route == AppRoute.AddAccount)
            is AppRoute.Forget -> ForgetScreen(appState, route)
            AppRoute.Experimental -> ExperimentalScreen(appState)
            is AppRoute.Party -> PartyScreen(appState, route.item, playerWindow)
            AppRoute.Connection -> ConnectionScreen(appState)
            is AppRoute.Notifications -> NotificationsScreen(appState, route)
            AppRoute.PairDevice -> PairDeviceScreen(appState)
            is AppRoute.Requests -> RequestsScreen(appState, route)
            is AppRoute.LibraryOptions -> LibraryOptions(appState, route)
            is AppRoute.Shelf -> key(route) { ShelfScreen(appState, route) }
            is AppRoute.Links -> ShelfLinks(appState, route)
        }
        appState.playbackNotice?.let { message ->
            LaunchedEffect(message, appState.route) {
                if (appState.route !is AppRoute.Player) delay(5_000)
                appState.playbackNotice = null
            }
            Box(Modifier.align(Alignment.BottomCenter).padding(48.dp)) { PlaybackNotice(message) }
        }
        // Keep the menu and its selection alive so a failed download can be retried.
        if (appState.updates.installing) {
            RegisterTvInput(priority = 100) {}
            Box(Modifier.fillMaxSize().background(TvColors.Background).clickable(enabled = false) {}) {
                LoadingView(appState.updates.label)
            }
        }
    }
}

package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.net.URI
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.ProfileLaunch
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.platform.NearbyServer
import org.siloserver.silo.linux.platform.ServerDiscovery
import org.siloserver.silo.linux.ui.LoadingView
import org.siloserver.silo.linux.ui.MediaGlyph
import org.siloserver.silo.linux.ui.MediaIcon
import org.siloserver.silo.linux.ui.SciopticonLogo
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.linux.ui.TvActionButton
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvTextEntry
import org.siloserver.silo.linux.ui.TvPanelShape
import org.siloserver.silo.linux.ui.TvPillButton
import org.siloserver.silo.linux.ui.TvPillShape
import org.siloserver.silo.model.auth.SignInOptions
import org.siloserver.silo.model.profile.CreateProfileRequest
import org.siloserver.silo.model.profile.Profile
import org.siloserver.silo.model.profile.householdPrimary
import org.siloserver.silo.model.server.CachedProfile
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.apiv2.ApiV2Probe
import org.siloserver.silo.network.apiv2.ApiV2ProbeResult
import org.siloserver.silo.network.canonicalHttpOrigin
import org.siloserver.silo.network.requiresApproval
import org.siloserver.silo.repository.toCached

private fun normalizeServerInput(raw: String): String {
    var value = raw.trim()
    if (value.isEmpty()) return value
    if (!value.contains("://")) value = "https://$value"
    return value.trimEnd('/')
}

@Composable
internal fun OnboardingScaffold(
    title: String,
    subtitle: String? = null,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier.fillMaxSize().background(TvColors.Background).padding(horizontal = 64.dp, vertical = 42.dp),
    ) {
        SciopticonLogo(modifier = Modifier.align(Alignment.TopStart))
        Column(
            modifier = Modifier.align(Alignment.Center).width(780.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, color = TvColors.OnSurface, style = MaterialTheme.typography.displaySmall, textAlign = TextAlign.Center)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    subtitle,
                    color = TvColors.SecondaryText,
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(28.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(TvPanelShape)
                    .background(TvColors.SurfaceVariant)
                    .border(1.dp, TvColors.Outline, TvPanelShape)
                    .padding(horizontal = 38.dp, vertical = 32.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                content()
            }
        }
    }
}

@Composable
internal fun FieldBox(
    label: String,
    value: String,
    placeholder: String,
    focused: Boolean,
    masked: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(label, color = TvColors.SecondaryText, style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(7.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (focused) TvColors.FocusedContainer.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.45f))
                .border(
                    if (focused) 2.dp else 1.dp,
                    if (focused) Color.White else TvColors.Outline,
                    RoundedCornerShape(10.dp),
                )
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            val shown = if (masked) "•".repeat(value.length) else value
            Text(
                text = shown.ifEmpty { placeholder },
                color = if (value.isEmpty()) TvColors.TertiaryText else TvColors.OnSurface,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun ButtonRow(
    labels: List<String>,
    focusedIndex: Int,
    primaryIndex: Int = 0,
    onActivate: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        labels.forEachIndexed { index, label ->
            TvActionButton(
                label = label,
                focused = focusedIndex == index,
                primary = index == primaryIndex,
                onClick = { onActivate(index) },
            )
        }
    }
}

@Composable
private fun NearbyServers(app: SiloAppState, close: () -> Unit, choose: (String) -> Unit) {
    var attempt by remember { mutableStateOf(0) }
    var found by remember(attempt) { mutableStateOf<List<NearbyServer>?>(null) }
    LaunchedEffect(attempt) {
        app.trace("nearby:searching")
        val rows = ServerDiscovery.find()
        found = rows
        app.trace("nearby:count=${rows.size}")
    }
    val hint = when {
        found == null -> "Looking for Silo servers on this network…"
        found.isNullOrEmpty() -> "No servers found. Check your Wi-Fi and server discovery settings, or enter an address manually."
        else -> "Choose a server to review its address. Connect only to a server you recognize."
    }
    val actions = buildList {
        found?.forEach { server ->
            add(TvOption("${server.name}    ·    ${server.url.removePrefix("http://")}") { choose(server.url) })
        }
        if (found != null) add(TvOption("Search again") { attempt++ })
        add(TvOption("Back", close))
    }
    key(attempt, found != null) {
        TvOptionList("Nearby servers", actions, close, hint)
    }
}

@Composable
private fun AddressOptions(uri: URI, automatic: Boolean, close: () -> Unit, apply: (String) -> Unit) {
    val focus = remember { mutableIntStateOf(0) }
    val protocols = listOf("Auto", "HTTP", "HTTPS")
    var protocol by remember { mutableIntStateOf(if (automatic) 0 else protocols.indexOf(uri.scheme.uppercase())) }
    var port by remember { mutableStateOf(uri.port.takeIf { it > 0 }) }
    var editing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val prefix = if (protocol == 0) "" else protocols[protocol].lowercase() + "://"
    val address = "$prefix${uri.host}${port?.let { ":$it" }.orEmpty()}${uri.rawPath}"
    fun cycle(step: Int) { protocol = (protocol + step).mod(protocols.size) }
    val actions = listOf(
        TvOption("Protocol    ·    ${protocols[protocol]}") { cycle(1) },
        TvOption("Port    ·    ${port ?: "Default"}") { editing = true },
        TvOption("Apply") { apply(address) },
        TvOption("Cancel", close),
    )
    val hint = if (protocol == 0) "$address\nAuto tries HTTPS first. HTTP needs your approval." else address
    TvOptionList("Server address", actions, close, hint, error, focus = focus, adjust = {
        if (focus.intValue == 0) cycle(it)
    })
    if (editing) TvTextEntry("Port", "Leave blank for the default port.", port?.toString().orEmpty(),
        onSubmit = { value ->
            val number = value.trim().toIntOrNull()
            if (value.isBlank() || number != null && number in 1..65535) {
                port = number
                error = null
            } else error = "Enter a port between 1 and 65535."
            editing = false
        }, onCancel = { editing = false })
}

@Composable
fun ServerSetupScreen(appState: SiloAppState, onExit: () -> Unit, adding: Boolean) {
    var approval by remember { mutableStateOf<String?>(null) }
    val existing = appState.serverRegistry.activeEntry.value?.url
    var url by remember { mutableStateOf(if (adding) "" else existing ?: appState.initialServerUrl.orEmpty()) }
    var focused by remember { mutableStateOf(if (url.isBlank()) 0 else 1) }
    var editing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appState.trace("server-setup:ready") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val parsed = remember(url) {
        runCatching { URI(normalizeServerInput(url)) }.getOrNull()?.takeIf {
            it.host != null && it.scheme?.lowercase() in listOf("https", "http") &&
                it.userInfo == null && it.query == null && it.fragment == null &&
                (it.port == -1 || it.port in 1..65535)
        }
    }
    fun submit(address: String = url) {
        if (loading) return
        val normalized = normalizeServerInput(address)
        if (normalized.isBlank()) {
            error = "Enter your Silo server address."
            focused = 0
            return
        }
        val origin = canonicalHttpOrigin(normalized)
        if (origin == null || parsed == null) {
            error = "Enter an HTTP or HTTPS address without credentials, query, or fragment."
            focused = 0
            return
        }
        val automatic = "://" !in address
        loading = true
        error = null
        scope.launch {
            if (appState.cleartextConsent.requiresApproval(normalized)) {
                loading = false
                approval = normalized
                return@launch
            }
            when (val result = appState.authRepository.getSetupStatus(normalized)) {
                is ApiResult.Success -> {
                    appState.selectServerForLogin(normalized)
                    loading = false
                    appState.trace("server-connected:" + normalized)
                    if (result.data.needsSetup) {
                        appState.navigate(AppRoute.SetupAdmin)
                    } else {
                        appState.navigate(AppRoute.Login(normalized))
                    }
                }
                is ApiResult.Error -> {
                    // A legacy compatibility listener returns a generic 404. Probe its branding
                    // only on that path, without adding a round trip to successful connections.
                    val compatibility = result.error == ApiV2Probe.JELLYFIN_COMPAT_ENDPOINT_PROBLEM ||
                        (result.code == 404 && appState.authRepository.probeServerContract(normalized)
                            == ApiV2ProbeResult.JellyfinCompatEndpoint)
                    loading = false
                    error = if (compatibility) {
                        appState.trace("server-setup:jellyfin")
                        "This address is for Jellyfin apps. Enter the main Silo server address you use in a browser."
                    } else result.displayError("Couldn't connect to that server.")
                }
                is ApiResult.NetworkError -> {
                    // Never downgrade an explicit URL or a certificate failure.
                    val certError = generateSequence(result.exception) { it.cause }.any {
                        it is java.security.cert.CertificateException || it is javax.net.ssl.SSLPeerUnverifiedException
                    }
                    val fallback = if (automatic && !certError) ServerDiscovery.findHttpOrigin(parsed.host, parsed.port) else null
                    loading = false
                    if (fallback == null) {
                        error = result.displayError("Couldn't reach that server.")
                    } else {
                        approval = fallback + parsed.rawPath
                    }
                }
            }
        }
    }

    val pending = approval
    if (pending != null) {
        var allowHttp by remember { mutableStateOf(false) }
        LaunchedEffect(pending) { appState.trace("http-approval-required") }
        fun decide(approved: Boolean) {
            approval = null
            if (approved) {
                appState.cleartextConsent.approve(checkNotNull(canonicalHttpOrigin(pending)))
                submit(pending)
            } else {
                appState.trace("http-declined")
            }
        }
        RegisterTvInput(priority = 10) { action ->
            when (action) {
                TvAction.Left -> allowHttp = false
                TvAction.Right -> allowHttp = true
                TvAction.Back -> decide(false)
                TvAction.Select -> decide(allowHttp)
                else -> Unit
            }
        }
        OnboardingScaffold(
            title = "Use an unencrypted connection?",
            subtitle = canonicalHttpOrigin(pending),
        ) {
            Text(
                "This server uses HTTP. Other people on the network could see your password and playback activity. " +
                    "Use HTTPS if possible. Sciopticon will remember your choice for this address and port.",
                color = TvColors.SecondaryText,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            ButtonRow(listOf("Cancel", "Allow HTTP"), if (allowHttp) 1 else 0, primaryIndex = -1) { decide(it == 1) }
        }
        return
    }

    val updates = appState.updates
    var menu by remember { mutableStateOf(false) }
    if (menu) {
        TvOptionList("Sciopticon", listOf(
            TvOption(updates.label, updates::activate),
            TvOption("Exit Sciopticon", onExit),
            TvOption("Back") { menu = false },
        ), { menu = false })
        return
    }

    var nearby by remember { mutableStateOf(false) }
    if (nearby) {
        NearbyServers(appState, { nearby = false; appState.trace("nearby:closed") }) { address ->
            url = address
            error = null
            nearby = false
            focused = 1
        }
        return
    }
    var advanced by remember { mutableStateOf(false) }
    if (advanced && parsed != null) {
        AddressOptions(parsed, "://" !in url, { advanced = false }) { address ->
            url = address
            error = null
            advanced = false
            focused = 1
        }
        return
    }
    val buttons = listOf("Edit address", "Connect", "Find servers", "Exit")
    fun activate(index: Int) {
        if (loading) return
        focused = index
        when (index) {
            0 -> editing = true
            1 -> submit()
            2 -> nearby = true
            3 -> onExit()
        }
    }

    RegisterTvInput { action ->
        if (loading) return@RegisterTvInput
        when (action) {
            TvAction.Left -> focused = (focused - 1).coerceAtLeast(0)
            TvAction.Right -> focused = (focused + 1).coerceAtMost(buttons.lastIndex)
            TvAction.Up, TvAction.Down -> focused = if (focused == 0) 1 else 0
            TvAction.Select -> activate(focused)
            TvAction.Back -> if (!appState.back()) focused = buttons.lastIndex
            TvAction.Options -> if (parsed != null) advanced = true
            TvAction.Menu -> if (updates.enabled) menu = true
            else -> Unit
        }
    }

    OnboardingScaffold(
        title = "Connect to Silo",
        subtitle = if (appState.preferences.persistent) {
            "Enter your server address or find a server on this network."
        } else {
            "Can’t open saved data. Check your keyring or file permissions and reopen Sciopticon.\n" +
                "New sign-ins will last only until you exit."
        },
    ) {
        FieldBox(
            label = "Server address",
            value = url,
            placeholder = "media.example.org",
            focused = focused == 0 && !editing,
        )
        if (error != null) {
            Text(error!!, color = TvColors.Error, style = MaterialTheme.typography.bodyMedium)
        }
        if (loading) {
            Text("Connecting…", color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
        }
        ButtonRow(buttons, focused, primaryIndex = 1, onActivate = ::activate)
        PromptText(
            "{Move} Move  ·  {Select} Select  ·  {Back} Back" +
                (if (parsed != null) "  ·  {Options} Protocol and port" else "") +
                (if (updates.enabled) "  ·  {Menu} Updates" else ""),
            color = TvColors.TertiaryText,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
        )
    }

    if (editing) {
        TvTextEntry(
            title = "Server address",
            subTitle = "Enter the address of your Silo server",
            initial = url,
            onSubmit = { value ->
                url = value.trim()
                editing = false
                focused = 1
            },
            onCancel = { editing = false },
        )
    }
}

@Composable
internal fun CreateAccountScreen(appState: SiloAppState, backToLogin: (() -> Unit)? = null) {
    val signup = backToLogin != null
    val submitIndex = if (signup) 4 else 3
    var username by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var focused by remember { mutableStateOf(0) }
    var editingField by remember { mutableStateOf<Int?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun submit() {
        if (loading) return
        error = when {
            username.isBlank() -> "Enter a username."
            '@' !in email -> "Enter an email address."
            password.isBlank() || password.length < 8 -> "Use at least eight characters for your password."
            signup && code.isBlank() -> "Enter the invite code from your server administrator."
            else -> null
        }
        if (error != null) return
        loading = true
        scope.launch {
            val result = if (signup) appState.authRepository.signup(username.trim(), email.trim(), password, code.trim())
                else appState.authRepository.setup(username.trim(), email.trim(), password)
            loading = false
            when (result) {
                is ApiResult.Success -> appState.onAuthenticated(result.data.passwordChangeRequired == true)
                is ApiResult.Error -> error = when {
                    signup && result.code == 409 -> "That username or email is already in use."
                    signup && result.code == 403 -> "Check your invite code or ask for a new one."
                    else -> result.displayError("Couldn't create the account.")
                }
                is ApiResult.NetworkError -> error = "Couldn't reach the server."
            }
        }
    }

    RegisterTvInput { action ->
        when (action) {
            TvAction.Left, TvAction.Up -> focused = (focused - 1).coerceAtLeast(0)
            TvAction.Right, TvAction.Down -> focused = (focused + 1).coerceAtMost(submitIndex)
            TvAction.Select -> if (!loading) {
                if (focused < submitIndex) editingField = focused else submit()
            }
            TvAction.Back -> if (!loading) {
                if (backToLogin != null) backToLogin() else if (!appState.back()) appState.replace(AppRoute.ServerSetup)
            }
            else -> Unit
        }
    }

    OnboardingScaffold(
        title = if (signup) "Create an account" else "Set up your server",
        subtitle = if (signup) "Use the invite code from your server administrator."
            else "Create the first administrator account on this Silo server.",
    ) {
        FieldBox("Username", username, "Pick a username", focused == 0 && editingField == null)
        FieldBox("Email", email, "you@example.com", focused == 1 && editingField == null)
        FieldBox("Password", password, "Choose a strong password", focused == 2 && editingField == null, masked = true)
        if (signup) FieldBox("Invite code", code, "Enter your code", focused == 3 && editingField == null, masked = true)
        if (error != null) Text(error!!, color = TvColors.Error, style = MaterialTheme.typography.bodyMedium)
        if (loading) Text("Creating account…", color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
        ButtonRow(listOf(if (signup) "Create account" else "Create admin account"), focused - submitIndex) { submit() }
    }

    if (editingField != null) {
        val fieldIndex = editingField!!
        val (title, subtitle, initial, masked) = when (fieldIndex) {
            0 -> Quad("Username", null, username, false)
            1 -> Quad("Email", null, email, false)
            2 -> Quad("Password", "At least 8 characters", password, true)
            else -> Quad("Invite code", null, code, true)
        }
        TvTextEntry(
            title = title,
            subTitle = subtitle,
            initial = initial,
            masked = masked,
            revealPassword = fieldIndex == 2,
            onSubmit = { value ->
                when (fieldIndex) {
                    0 -> username = value.trim()
                    1 -> email = value.trim()
                    2 -> password = value
                    else -> code = value.trim()
                }
                editingField = null
                focused = fieldIndex + 1
            },
            onCancel = { editingField = null },
        )
    }
}

private data class Quad(val a: String, val b: String?, val c: String, val d: Boolean)

@Composable
fun LoginScreen(appState: SiloAppState, route: AppRoute.Login) {
    val serverUrl = route.serverUrl
    var options by remember(serverUrl) { mutableStateOf(SignInOptions.PasswordOnly) }
    var signupEnabled by remember(serverUrl) { mutableStateOf(false) }
    var signup by remember(serverUrl) { mutableStateOf(false) }
    var useCode by remember(serverUrl) { mutableStateOf(false) }
    var username by remember(route) {
        val registry = appState.serverRegistry
        val saved = registry.accounts.value.find {
            it.localAccountId == route.savedAccountId && it.serverId == registry.activeServerId.value
        }
        mutableStateOf(saved?.username.orEmpty())
    }
    var password by remember(route) { mutableStateOf("") }
    var focused by remember(route) { mutableStateOf(if (username.isBlank()) 0 else 1) }
    var editingField by remember { mutableStateOf<Int?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var discoveryFailed by remember(serverUrl) { mutableStateOf(false) }
    var attempt by remember(serverUrl) { mutableStateOf(0) }
    LaunchedEffect(serverUrl) {
        val result = appState.authRepository.getSignupStatus(serverUrl)
        signupEnabled = result is ApiResult.Success && result.data.enabled
        appState.trace("signup-enabled:$signupEnabled")
    }
    LaunchedEffect(serverUrl, attempt) {
        val listed = appState.externalSignIn.signInOptions(serverUrl)
        if (listed == null) {
            discoveryFailed = true
            return@LaunchedEffect
        }
        if (appState.serverRegistry.activeEntry.value?.url?.trimEnd('/') != serverUrl.trimEnd('/')) return@LaunchedEffect
        options = listed
        if (!listed.showPasswordForm) {
            editingField = null
            username = ""
            password = ""
            focused = 0
        }
        appState.trace("sign-in-options:password=${listed.showPasswordForm}:network=${listed.networkProvider != null}")
    }
    if (signup) {
        CreateAccountScreen(appState) { signup = false }
        return
    }
    if (useCode) {
        CodeSignIn(appState, serverUrl) { useCode = false; focused = 0 }
        return
    }

    val savedAccounts = appState.serverRegistry.accounts.value.isNotEmpty()
    val network = options.networkProvider
    val credentials = options.showPasswordForm
    val fields = if (credentials) 2 else 0
    val buttons = buildList {
        if (credentials) add("Sign in")
        add("Use a code")
        if (signupEnabled) add("Create account")
        if (discoveryFailed) add("Retry sign-in options")
        if (network != null) {
            add(network.networkIdentity?.label?.let { "Continue as $it" } ?: "Use ${network.displayName}")
        }
        add(if (savedAccounts) "Accounts" else "Change server")
    }
    val last = fields + buttons.lastIndex

    fun submit(networkPath: String? = null) {
        if (networkPath == null && (username.isBlank() || password.isBlank())) {
            error = "Enter your username and password."
            return
        }
        loading = true
        error = null
        scope.launch {
            val result = if (networkPath == null) appState.authRepository.login(username.trim(), password)
            else appState.authRepository.signInWith { base ->
                if (base.trimEnd('/') != serverUrl.trimEnd('/')) ApiResult.Error(0, "identity_changed", "Server changed.")
                else appState.externalSignIn.signInWithNetworkIdentity(base, networkPath)
            }
            loading = false
            when (result) {
                is ApiResult.Success -> {
                    appState.trace(if (networkPath == null) "login-success:" + username.trim() else "network-sign-in:committed")
                    appState.onAuthenticated(result.data.passwordChangeRequired == true)
                }
                is ApiResult.Error -> error = result.displayError("Sign in failed.")
                is ApiResult.NetworkError -> error = "Couldn't reach the server."
            }
        }
    }

    fun activate(index: Int) {
        if (loading) return
        focused = index
        when {
            index < fields -> editingField = index
            credentials && index == fields -> submit()
            index == last -> appState.navigate(if (savedAccounts) AppRoute.Accounts else AppRoute.ServerSetup)
            signupEnabled && index - fields == buttons.indexOf("Create account") -> {
                password = ""
                signup = true
                appState.trace("signup-form")
            }
            discoveryFailed && index == last - 1 -> {
                focused = 0
                discoveryFailed = false
                attempt++
            }
            network != null && index == last - 1 -> network.networkSignInPath?.let { submit(it) }
            else -> useCode = true
        }
    }
    RegisterTvInput { action ->
        when (action) {
            TvAction.Left, TvAction.Up -> focused = (focused - 1).coerceAtLeast(0)
            TvAction.Right, TvAction.Down -> focused = (focused + 1).coerceAtMost(last)
            TvAction.Select -> activate(focused)
            TvAction.Back -> if (!loading && !appState.back()) activate(last)
            else -> Unit
        }
    }

    OnboardingScaffold(
        title = if (route.savedAccountId != null) "Sign in again" else "Sign in",
        subtitle = if (appState.preferences.persistent) serverUrl else "$serverUrl\nSaved data unavailable. Sign-in lasts until you exit.",
    ) {
        if (credentials) {
            val label = options.directoryProvider?.displayName?.let { "Username   ·   $it" } ?: "Username"
            FieldBox(label, username, "Username", focused == 0 && editingField == null)
            FieldBox("Password", password, "Password", focused == 1 && editingField == null, masked = true)
        }
        if (options.oauthProviders.isNotEmpty() || !credentials) {
            val provider = options.oauthProviders.firstOrNull()?.displayName ?: "your account"
            Text("Use a code to sign in with $provider on another device.", color = TvColors.SecondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (error != null) Text(error!!, color = TvColors.Error, style = MaterialTheme.typography.bodyMedium)
        if (loading) Text("Signing in…", color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
        if (network != null || discoveryFailed) {
            val providerIndex = last - 1
            ButtonRow(buttons.take(buttons.size - 2), focused - fields) { activate(it + fields) }
            TvActionButton(buttons[buttons.lastIndex - 1], focused == providerIndex, Modifier.fillMaxWidth()) {
                activate(providerIndex)
            }
            ButtonRow(listOf(buttons.last()), focused - last, primaryIndex = -1) { activate(last) }
        } else {
            ButtonRow(buttons, focused - fields) { activate(it + fields) }
        }
    }

    if (editingField != null) {
        val isPassword = editingField == 1
        TvTextEntry(
            title = if (isPassword) "Password" else "Username",
            initial = if (isPassword) password else username,
            masked = isPassword,
            revealPassword = isPassword,
            onSubmit = { value ->
                if (isPassword) password = value else username = value.trim()
                editingField = null
                focused = if (isPassword) 2 else 1
            },
            onCancel = { editingField = null },
        )
    }
}

@Composable
private fun ProfileTile(
    appState: SiloAppState,
    profile: CachedProfile,
    isFocused: Boolean,
    onOverflow: (Boolean) -> Unit = {},
) {
    val focusedScale by androidx.compose.animation.core.animateFloatAsState(
        if (isFocused) 1.06f else 1f, label = "profileScale",
    )
    Column(
        modifier = Modifier
            .width(172.dp)
            .padding(vertical = 6.dp)
            .graphicsLayer {
                scaleX = focusedScale
                scaleY = focusedScale
                transformOrigin = TransformOrigin(0.5f, 0.5f)
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier.size(116.dp).background(TvColors.SurfaceElevated, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            ProfilePicture(
                appState, profile.name, profile.avatar, profile.avatarUrl, 42.sp,
                Modifier.fillMaxSize().border(
                    if (isFocused) 4.dp else 2.dp,
                    if (isFocused) Color.White else TvColors.Outline,
                    CircleShape,
                ).padding(5.dp),
            )
            if (profile.hasPin) {
                Box(
                    Modifier.align(Alignment.BottomEnd).size(34.dp)
                        .background(TvColors.SurfaceElevated, CircleShape)
                        .border(2.dp, Color.Black, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    MediaIcon(MediaGlyph.Lock, TvColors.OnSurface, Modifier.size(20.dp), "PIN required", fill = 0f)
                }
            }
            if (profile.isChild) {
                Text(
                    "Kids", style = MaterialTheme.typography.labelMedium, color = TvColors.FocusedContent,
                    modifier = Modifier.align(Alignment.TopEnd).background(TvColors.FocusedContainer, TvPillShape)
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            profile.name,
            color = if (isFocused) Color.White else TvColors.OnSurface,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            textAlign = TextAlign.Center,
            onTextLayout = { onOverflow(it.hasVisualOverflow) },
            overflow = TextOverflow.Ellipsis,
        )
        if (profile.isPrimary) {
            Text("Primary", color = TvColors.TertiaryText, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun RememberProfile(app: SiloAppState, profile: Profile) {
    val scope = rememberCoroutineScope()
    var rememberSelected by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    fun answer(automatic: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            val current = app.profileRepository.getActiveProfileId()
            if (current != profile.id || app.activeProfile != profile || app.route != AppRoute.Profiles) return@launch
            val mode = if (automatic) ProfileLaunch.Automatic else ProfileLaunch.EveryTime
            if (app.startup.choose(mode)) {
                app.trace("profile-launch:$mode")
                app.enterShell()
            } else {
                error = true
                busy = false
            }
        }
    }
    RegisterTvInput { action ->
        when (action) {
            TvAction.Left -> rememberSelected = false
            TvAction.Right -> rememberSelected = true
            TvAction.Back -> answer(false)
            TvAction.Select -> answer(rememberSelected)
            else -> Unit
        }
    }
    LaunchedEffect(Unit) { app.trace("profile-offer") }
    OnboardingScaffold("Remember this profile?", app.serverRegistry.activeEntry.value?.displayName) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ProfilePicture(app, profile.name, profile.avatar, profile.avatarUrl, 42.sp,
                Modifier.size(112.dp).background(TvColors.SurfaceElevated, CircleShape))
            Text(profile.name, color = TvColors.OnSurface, style = MaterialTheme.typography.headlineSmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            Text("Remember opens the last profile on this device without asking for its PIN.\n" +
                "You can change this in Settings → Display and startup.",
                color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            if (error) Text("Couldn't save the startup preference. Try again.", color = TvColors.Error)
        }
        ButtonRow(listOf(ProfileLaunch.EveryTime.label, "Remember"), if (rememberSelected) 1 else 0, primaryIndex = 1) { answer(it == 1) }
    }
}

@Composable
fun ProfilesScreen(appState: SiloAppState) {
    val chosen = appState.activeProfile
    if (chosen != null && appState.startup.offerPending) {
        RememberProfile(appState, chosen)
        return
    }
    val loading = appState.profilesLoading
    val error = appState.profilesError
    val account by appState.serverRegistry.activeAccount.collectAsState()
    val signedIn = account?.username?.takeIf { it.isNotBlank() }?.let { "Signed in as $it" }
    // Saved tiles are a preview only. A successful response is required
    // before picking a viewer or changing the household.
    val profiles = if (error == null) appState.profiles else emptyList()
    var actionError by remember { mutableStateOf<String?>(null) }
    var selecting by remember { mutableStateOf(false) }
    val columns = profiles.size.coerceIn(1, 5)
    // Keep the viewer across reordering and Retry. Footer actions follow
    // the grid, so their indices are relative to the end of the list.
    var viewerId by remember { mutableStateOf<String?>(null) }
    var button by remember(profiles.isEmpty()) { mutableIntStateOf(if (profiles.isEmpty()) 0 else -1) }
    fun lastViewer() = profiles.indexOfFirst { it.id == viewerId }.coerceAtLeast(0)
    fun focusIndex() = if (button >= 0) profiles.size + button else lastViewer()
    val clippedNames = remember(profiles) { mutableStateMapOf<String, Boolean>() }
    val footer = listOf("Manage profiles", "Accounts", "Add…", "Sign out")
    val totalItems = if (profiles.isEmpty()) 3 else profiles.size + footer.size
    val pinProfile = appState.pendingPinProfile
    val scope = rememberCoroutineScope()
    var creating by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }

    if (adding) {
        val atLimit = account?.maxProfiles?.let { profiles.size >= it } == true
        val choices = buildList {
            if (!atLimit && profiles.householdPrimary() != null) {
                add(TvOption("Add a profile    ·    On this account") {
                    appState.navigate(AppRoute.AddProfile(fromPicker = true))
                })
            }
            add(TvOption("Add an account    ·    On a saved server") { appState.navigate(AppRoute.AddAccount) })
            add(TvOption("Add a server    ·    Connect to another Silo") { appState.navigate(AppRoute.AddServer) })
        }
        TvOptionList("Add", choices, { adding = false },
            if (atLimit) "This account has reached its profile limit." else "What would you like to add?")
        return
    }

    fun activate(index: Int) {
        if (selecting || loading || appState.profilesLoading || appState.profilesError != error ||
            (error == null && appState.profiles != profiles)) return
        if (profiles.isEmpty() && index == 0) {
            if (error == null) creating = true else appState.retryProfiles()
            return
        }
        if (index >= profiles.size) {
            when (index - profiles.size) {
                0 -> appState.navigate(AppRoute.ManageProfiles)
                1 -> appState.navigate(AppRoute.Accounts)
                2 -> if (profiles.isEmpty()) appState.signOut() else adding = true
                else -> appState.signOut()
            }
            return
        }
        val profile = profiles[index]
        if (profile.hasPin) {
            appState.pendingPinProfile = profile
            actionError = null
            return
        }
        selecting = true
        actionError = null
        appState.selectProfile(
            profile = profile,
            onError = { message -> selecting = false; actionError = message },
        )
    }

    RegisterTvInput { action ->
        if (appState.pendingPinProfile != null || selecting || appState.activeProfile != chosen) return@RegisterTvInput
        // A direction and selection can arrive before Compose draws another frame.
        val focused = focusIndex()
        var next = focused
        when (action) {
            TvAction.Left -> next = (focused - 1).coerceAtLeast(0)
            TvAction.Right -> next = (focused + 1).coerceAtMost(totalItems - 1)
            TvAction.Up -> when {
                profiles.isEmpty() -> next = (focused - 1).coerceAtLeast(0)
                focused >= profiles.size -> next = lastViewer()
                focused >= columns -> next -= columns
            }
            TvAction.Down -> when {
                profiles.isEmpty() -> next = (focused + 1).coerceAtMost(totalItems - 1)
                focused / columns < profiles.lastIndex / columns ->
                    next = (focused + columns).coerceAtMost(profiles.lastIndex)
                focused in profiles.indices -> next = profiles.size
            }
            TvAction.Select -> activate(focused)
            TvAction.Options -> if (!loading && profiles.isNotEmpty()) adding = true
            TvAction.Back -> if (!appState.back()) appState.navigate(AppRoute.Accounts)
            else -> Unit
        }
        if (next != focused) {
            button = if (next in profiles.indices) -1 else next - profiles.size
            profiles.getOrNull(next)?.let { viewerId = it.id }
            actionError = null
        }
    }

    LaunchedEffect(profiles, loading, pinProfile) {
        if (!loading && profiles.isNotEmpty() && pinProfile == null) {
            viewerId = profiles[lastViewer()].id
            appState.trace("profile-picker:count=${profiles.size}")
        }
    }
    val focused = focusIndex()
    Box(Modifier.fillMaxSize().background(TvColors.Background).padding(horizontal = 56.dp, vertical = 40.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SciopticonLogo()
            Text(
                text = appState.serverRegistry.activeEntry.value?.displayName ?: "",
                color = TvColors.SecondaryText,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        when {
            loading && profiles.isEmpty() -> LoadingView("Loading profiles…")
            profiles.isEmpty() -> Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                val saved = account?.takeIf { error != null && !it.needsSignIn }?.cachedProfiles.orEmpty()
                if (saved.isNotEmpty()) {
                    Text("Saved profiles", color = TvColors.OnSurface, style = MaterialTheme.typography.displaySmall)
                    if (signedIn != null) Text(signedIn, color = TvColors.SecondaryText,
                        style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        saved.take(5).forEach { ProfileTile(appState, it, isFocused = false) }
                    }
                    if (saved.size > 5) Text("And ${saved.size - 5} more", color = TvColors.SecondaryText)
                }
                Text(
                    error ?: actionError ?: if (selecting) "Creating profile…" else "Create your first profile",
                    color = TvColors.OnSurface,
                    style = if (saved.isEmpty()) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    TvActionButton(if (error == null) "Add profile" else "Retry", focused = focused == 0, primary = true) { activate(0) }
                    TvActionButton("Accounts", focused = focused == 1) { activate(1) }
                    TvActionButton("Sign out", focused = focused == 2) { activate(2) }
                }
            }
            else -> Column(
                modifier = Modifier.align(Alignment.Center).fillMaxWidth(0.82f),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val selected = profiles.getOrNull(focused)
                Text("Who's watching?", color = TvColors.OnSurface, style = MaterialTheme.typography.displaySmall)
                Spacer(Modifier.height(10.dp))
                val description = when {
                    selecting -> "Loading profile…"
                    selected != null && clippedNames[selected.id] == true -> selected.name
                    appState.verifyingAgain -> "Silo needs you to choose a profile again."
                    else -> signedIn ?: "Choose a profile to continue"
                }
                Text(
                    actionError ?: description,
                    textAlign = TextAlign.Center,
                    color = if (actionError == null) TvColors.SecondaryText else TvColors.Error,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(if (profiles.size > columns) 14.dp else 34.dp))
                // Keep two complete rows and the account actions on screen at 720p.
                val rows = profiles.chunked(columns)
                val firstRow = (focused.coerceAtMost(profiles.lastIndex) / columns - 1).coerceAtLeast(0)
                val endRow = minOf(firstRow + 2, rows.size)
                for (row in firstRow until endRow) {
                    if (row > firstRow) Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        rows[row].forEachIndexed { column, profile ->
                            ProfileTile(
                                appState, profile.toCached(), focused == row * columns + column && pinProfile == null,
                                onOverflow = { clippedNames[profile.id] = it },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    footer.forEachIndexed { index, label ->
                        val i = profiles.size + index
                        TvPillButton(label, focused == i, onClick = { button = index; activate(i) })
                    }
                }
                Spacer(Modifier.height(16.dp))
                val range = if (rows.size > 2) {
                    "   ·   ${firstRow * columns + 1}–${minOf(endRow * columns, profiles.size)} of ${profiles.size}"
                } else ""
                PromptText(
                    "{Move} Move  ·  {Select} Select  ·  {Options} Add$range",
                    color = TvColors.TertiaryText,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }

    if (creating) {
        TvTextEntry("Name your profile", onSubmit = { value ->
            creating = false
            if (value.isBlank()) {
                actionError = "Enter a profile name."
            } else {
                actionError = null
                selecting = true
                scope.launch {
                    val repo = appState.profileRepository
                    val owner = repo.captureIdentityScope()
                    val result = repo.createProfile(CreateProfileRequest(value.trim()))
                    selecting = false
                    if (!repo.identityScopeUnchanged(owner)) return@launch
                    if (result !is ApiResult.Success) actionError = result.displayError("Couldn't create profile.")
                    else appState.trace("first-profile-created")
                    // A timed-out create may still have reached the server.
                    appState.loadProfiles(SiloAppState.ProfileLoad.SignIn)
                }
            }
        }, onCancel = { creating = false })
    }
    if (pinProfile != null) {
        var checking by remember { mutableStateOf<Job?>(null) }
        var attempt by remember { mutableIntStateOf(0) }
        fun cancelPin() {
            checking?.cancel()
            selecting = false
            actionError = null
            appState.pendingPinProfile = null
        }
        LaunchedEffect(profiles, loading, error) {
            if (loading || error != null || appState.pendingPinProfile == null) return@LaunchedEffect
            val updated = profiles.find { it.id == pinProfile.id && it.hasPin }
            if (updated == null) cancelPin() else appState.pendingPinProfile = updated
        }
        ProfilePinPad(appState, pinProfile, "Enter your four-digit PIN.", actionError, attempt,
            onSubmit = { pin ->
                selecting = true
                actionError = null
                checking = appState.selectProfile(pinProfile, pin) { message ->
                    selecting = false
                    actionError = message
                    attempt++
                }
            },
            onCancel = ::cancelPin,
        )
    }
}

package org.siloserver.silo.linux.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.TvActionButton
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvTextEntry
import org.siloserver.silo.model.auth.DeviceCodeFormat
import org.siloserver.silo.repository.DeviceSignInMachine
import org.siloserver.silo.repository.DeviceSignInState
import org.siloserver.silo.viewmodel.DevicePairingError
import org.siloserver.silo.viewmodel.DevicePairingViewModel
import java.net.URI

@Composable
internal fun CodeSignIn(app: SiloAppState, serverUrl: String, onBack: () -> Unit) {
    val machine = remember(serverUrl) {
        DeviceSignInMachine(app.deviceLogin, serverUrl, "Sciopticon", "linux")
    }
    val state by machine.state.collectAsState()
    var retry by remember { mutableStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    DisposableEffect(machine) { onDispose { machine.abandon(app.scope) } }

    LaunchedEffect(machine, retry) {
        failed = false
        try {
            // Bind an approval to the server and account that asked for it.
            val expected = app.tokenManager.captureAccountSessionExpectation()
            if (expected == null || expected.serverUrl.trimEnd('/') != serverUrl.trimEnd('/')) {
                failed = true
                return@LaunchedEffect
            }
            machine.run()
            val approval = (machine.state.value as? DeviceSignInState.Approved)?.response ?: return@LaunchedEffect
            app.tokenManager.replaceAccountSession(
                expectedIdentity = expected,
                accessToken = requireNotNull(approval.accessToken),
                refreshToken = requireNotNull(approval.refreshToken),
                expiresIn = approval.expiresIn ?: 0L,
                account = app.authRepository.accountSignIn(expected.serverId, approval.user),
            )
            app.authRepository.onSessionCommitted()
            if (app.tokenManager.captureAccountSessionExpectation()?.generation == expected.generation + 1) {
                app.trace("device-sign-in:committed")
                app.onAuthenticated(approval.user?.passwordChangeRequired == true)
            } else failed = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }

    val session = when (val current = state) {
        is DeviceSignInState.ShowingCode -> current.session
        is DeviceSignInState.TooManyRequests -> current.session
        is DeviceSignInState.Unreachable -> current.session
        else -> null
    }
    LaunchedEffect(session) { if (session != null) app.trace("device-sign-in:code-ready") }
    val message = if (failed) "Couldn't complete sign-in." else when (val current = state) {
        DeviceSignInState.GettingCode -> "Getting a sign-in code…"
        is DeviceSignInState.ShowingCode -> when {
            current.opened -> "Check the device details and approve on your other screen."
            current.renewed -> "Your previous code expired. Use this new code."
            else -> "Scan the QR code or visit this address and enter the code."
        }
        is DeviceSignInState.Approved -> "Signing in…"
        DeviceSignInState.Denied -> "Sign-in declined."
        DeviceSignInState.Paused -> "Sign-in paused. Request a new code to continue."
        is DeviceSignInState.Unreachable -> "Can't reach the server. Retrying…"
        is DeviceSignInState.TooManyRequests -> "Too many attempts. Retrying…"
        DeviceSignInState.NoDeviceSignIn -> "This server does not support sign-in codes."
        DeviceSignInState.UpdateRequired -> "Update Sciopticon or the server to sign in with a code."
        DeviceSignInState.Failed -> "Couldn't get a sign-in code."
    }
    val saving = state is DeviceSignInState.Approved && !failed
    val canRetry = failed || (machine.isSettled && !saving && state != DeviceSignInState.NoDeviceSignIn)
    fun activate() {
        if (saving) return
        if (!canRetry) return onBack()
        machine.abandon(app.scope)
        machine.restart()
        retry++
    }
    RegisterTvInput { action ->
        when (action) {
            TvAction.Back -> if (!saving) onBack()
            TvAction.Select -> activate()
            else -> Unit
        }
    }
    OnboardingScaffold("Sign in with another device", serverUrl) {
        Text(message, color = TvColors.OnSurface, style = MaterialTheme.typography.titleMedium)
        if (session != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                SignInQr(session.verificationUriComplete)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(DeviceCodeFormat.activateText(session.verificationUri, session.verificationUriComplete),
                        color = TvColors.SecondaryText, style = MaterialTheme.typography.titleLarge)
                    Text(DeviceCodeFormat.display(session.userCode), color = TvColors.OnSurface,
                        style = MaterialTheme.typography.displayMedium)
                    if (session.matchCode.isNotBlank()) {
                        Text("Match: ${session.matchCode}", color = TvColors.OnSurface)
                    }
                }
            }
        }
        if (!saving) TvActionButton(if (canRetry) "Try again" else "Use password", focused = true, onClick = ::activate)
        PromptText("{Back} Back to sign-in", color = TvColors.SecondaryText)
    }
}

@Composable
private fun SignInQr(url: String) {
    val matrix = remember(url) {
        runCatching {
            val uri = URI(url)
            require(uri.scheme in listOf("https", "http") && uri.host != null && uri.userInfo == null)
            QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 0, 0,
                mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.Q))
        }.getOrNull()
    } ?: return
    Canvas(Modifier.size(232.dp).background(Color.White)) {
        // Integer modules and a white quiet zone keep the code scannable.
        val unit = (size.minDimension / matrix.width).toInt().toFloat()
        val margin = ((size.minDimension - unit * matrix.width) / 2).toInt()
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            if (matrix[x, y]) drawRect(Color.Black, Offset(margin + x * unit, margin + y * unit), Size(unit, unit))
        }
    }
}

@Composable
internal fun PairDeviceScreen(app: SiloAppState) {
    val vm = remember { DevicePairingViewModel(app.deviceLogin, null, null) }
    DisposableEffect(vm) { onDispose { vm.viewModelScope.cancel() } }
    val state by vm.uiState.collectAsState()
    val lookup = state.lookup
    val complete = state.completedStatus
    var editing by remember { mutableStateOf(false) }
    var index by remember(lookup, complete) { mutableStateOf(0) }
    val choices = when {
        complete != null -> listOf("Done")
        lookup != null -> listOf("Back", "Decline", "Approve")
        else -> listOf("Enter code", "Back")
    }
    fun activate(i: Int) {
        if (state.isLoading || state.isSubmitting) return
        when {
            complete != null -> app.back()
            lookup == null && i == 0 -> editing = true
            lookup != null && i == 2 -> if (state.canApprove) vm.approve()
            lookup != null && i == 1 -> if (state.canDecide) vm.deny()
            else -> app.back()
        }
    }
    RegisterTvInput { action ->
        when (action) {
            TvAction.Left -> index = (index - 1).coerceAtLeast(0)
            TvAction.Right -> index = (index + 1).coerceAtMost(choices.lastIndex)
            TvAction.Select -> activate(index)
            TvAction.Back -> app.back()
            else -> Unit
        }
    }
    LaunchedEffect(lookup, complete) {
        if (complete != null) app.trace("pairing:decision=$complete")
        else if (lookup != null) app.trace("pairing:lookup")
    }
    OnboardingScaffold("Pair a device", app.serverRegistry.activeEntry.value?.url) {
        when {
            complete != null -> Text("Device request: $complete", color = TvColors.OnSurface)
            lookup != null -> {
                Text(lookup.deviceName ?: "Unknown device", style = MaterialTheme.typography.headlineMedium, color = TvColors.OnSurface)
                Text(listOfNotNull(lookup.devicePlatform, lookup.ipAddressHint, lookup.serverName).joinToString("  ·  "),
                    color = TvColors.SecondaryText)
                Text(DeviceCodeFormat.display(lookup.userCode ?: state.code), style = MaterialTheme.typography.displaySmall,
                    color = TvColors.OnSurface)
                lookup.matchCode?.let { Text("Match: $it", color = TvColors.OnSurface) }
                Text("Only approve if you recognize this device and its code. It will sign in with your account.",
                    color = TvColors.SecondaryText)
            }
            state.isLoading -> Text("Checking code…", color = TvColors.SecondaryText)
            else -> Text("Enter the code shown on the device you want to sign in.", color = TvColors.OnSurface)
        }
        state.error?.let { error ->
            val message = when (error) {
                DevicePairingError.SignInFirst -> "Sign in again before pairing."
                DevicePairingError.Network, DevicePairingError.ProviderUnavailable -> "Can't reach the sign-in service."
                is DevicePairingError.Server -> error.message ?: "Couldn't pair the device."
                else -> "Check the code or get a new one on the other device."
            }
            Text(message, color = TvColors.Error)
        }
        ButtonRow(choices, index, onActivate = ::activate)
    }
    if (editing) TvTextEntry("Device code", initial = state.code, onCancel = { editing = false }, onSubmit = {
        editing = false
        vm.onCodeChanged(it)
        vm.lookup()
    })
}

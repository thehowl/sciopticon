package org.siloserver.silo.linux.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.cast.DiscoveryStatus
import org.siloserver.silo.linux.cast.Phone
import org.siloserver.silo.linux.cast.VideoRemote
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.TvActionButton
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvPanelShape

@Composable
internal fun ReceiveVideoScreen(app: SiloAppState, remote: VideoRemote?) {
    val server = app.serverRegistry.activeEntry.value
    val phone = remote?.connected
    val message = when {
        remote == null -> "Choose a profile to play from your phone."
        !remote.enabled -> "Remote Control is off. Turn it on in Settings to let your phone find Sciopticon."
        !remote.available -> "Leave Watch Party before starting a video from your phone."
        remote.opening -> "Starting video…"
        phone != null -> "Connected to ${phone.name}. Choose a movie or episode in Silo on your phone."
        remote.status == DiscoveryStatus.On ->
            "Open Silo on your phone using the same network and profile. In Remote Control, choose Sciopticon. Approve the connection here."
        remote.status == DiscoveryStatus.NoNetwork -> "Connect to the same network as your phone."
        remote.status == DiscoveryStatus.Retrying -> "Couldn’t start discovery. Trying again in a few seconds."
        remote.status == DiscoveryStatus.Unavailable -> "Couldn’t start discovery. Go back and try again."
        else -> "Starting Remote Control…"
    }
    RegisterTvInput { if (it == TvAction.Back || it == TvAction.Select) app.back() }
    OnboardingScaffold("Play from phone", listOfNotNull(app.activeProfile?.name, server?.displayName).joinToString("   ·   ")) {
        Text(message, color = TvColors.OnSurface, style = MaterialTheme.typography.titleLarge)
        TvActionButton(if (phone == null) "{Back} Return to browsing" else "{Back} Disconnect", focused = true) { app.back() }
    }
    remote?.pending?.let { request -> RemoteApproval(request) { remote.answer(request, it) } }
}

@Composable
internal fun RemoteApproval(phone: Phone, answer: (Boolean) -> Unit) {
    var allow by remember(phone) { mutableStateOf(false) }
    RegisterTvInput(priority = 100) {
        when (it) {
            TvAction.Left -> allow = false
            TvAction.Right -> allow = true
            TvAction.Select -> answer(allow)
            TvAction.Back -> answer(false)
            else -> Unit
        }
    }
    Box(
        Modifier.fillMaxSize().background(TvColors.Scrim)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.width(510.dp).background(TvColors.SurfaceElevated, TvPanelShape).padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Remote Control", color = TvColors.OnSurface, style = MaterialTheme.typography.headlineMedium)
            Text("${phone.name} wants to start and control videos.", maxLines = 3, overflow = TextOverflow.Ellipsis,
                color = TvColors.OnSurface, style = MaterialTheme.typography.titleLarge)
            Text("Allow only if you just requested this on your phone.", color = TvColors.SecondaryText)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                TvActionButton("Decline", focused = !allow) { answer(false) }
                TvActionButton("Allow", focused = allow) { answer(true) }
            }
        }
    }
}

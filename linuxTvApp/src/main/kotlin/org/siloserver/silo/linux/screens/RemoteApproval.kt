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
import org.siloserver.silo.linux.cast.Phone
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.TvActionButton
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvPanelShape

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
            Text("${phone.name} wants to control playback.", maxLines = 3, overflow = TextOverflow.Ellipsis,
                color = TvColors.OnSurface, style = MaterialTheme.typography.titleLarge)
            Text("Allow only if you just requested this on your phone.", color = TvColors.SecondaryText)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                TvActionButton("Decline", focused = !allow) { answer(false) }
                TvActionButton("Allow", focused = allow) { answer(true) }
            }
        }
    }
}

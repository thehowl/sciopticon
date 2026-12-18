package org.siloserver.silo.linux.screens

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvTextEntry
import org.siloserver.silo.model.auth.PasswordChangeError
import org.siloserver.silo.viewmodel.PasswordChangePhase
import org.siloserver.silo.viewmodel.PasswordChangeViewModel

@Composable
internal fun PasswordChangeScreen(app: SiloAppState) {
    val model = remember { PasswordChangeViewModel(app.authRepository) }
    DisposableEffect(model) { onDispose { model.viewModelScope.cancel() } }
    val state by model.uiState.collectAsState()
    LaunchedEffect(state.finished) {
        if (state.finished) app.onAuthenticated() else app.trace("password-change:required")
    }
    val form = state.phase == PasswordChangePhase.Editing || state.phase == PasswordChangePhase.Saving
    val labels = listOf("Temporary password", "New password", "Confirm new password")
    val values = listOf(state.currentPassword, state.newPassword, state.confirmation)
    val submit = if (form) labels.size else 0
    var focus by remember(form) { mutableStateOf(0) }
    var editing by remember(form) { mutableStateOf<Int?>(null) }
    fun activate(i: Int) {
        if (state.isBusy || state.finished) return
        when {
            i < submit -> editing = i
            i > submit -> app.signOut()
            form -> model.save()
            state.phase is PasswordChangePhase.Unconfirmed -> model.confirmChange()
            else -> model.retryRefresh()
        }
    }
    RegisterTvInput { action ->
        when (action) {
            TvAction.Up, TvAction.Left -> focus = (focus - 1).coerceAtLeast(0)
            TvAction.Down, TvAction.Right -> focus = (focus + 1).coerceAtMost(submit + 1)
            TvAction.Select -> activate(focus)
            TvAction.Back -> focus = submit + 1
            else -> Unit
        }
    }
    val subtitle = when (state.phase) {
        is PasswordChangePhase.RefreshFailed -> "Password changed. Try again to finish signing in."
        is PasswordChangePhase.Unconfirmed -> "Check whether the server saved your new password."
        else -> "Replace your temporary password to continue. Use at least ${state.requirements.minimumLength} characters."
    }
    OnboardingScaffold("Choose a new password", subtitle) {
        if (form) labels.forEachIndexed { index, label ->
            FieldBox(label, values[index], label, focus == index && editing == null, masked = true)
        }
        if (state.isBusy) Text("Please wait…", color = TvColors.SecondaryText)
        else state.error?.let { Text(it.message(), color = TvColors.Error) }
        ButtonRow(listOf(if (form) "Save password" else "Try again", "Sign out"), focus - submit) { activate(it + submit) }
    }
    editing?.let { i ->
        TvTextEntry(labels[i], initial = values[i], masked = true, revealPassword = true, onSubmit = { value ->
            when (i) {
                0 -> model.onCurrentPasswordChanged(value)
                1 -> model.onNewPasswordChanged(value)
                else -> model.onConfirmationChanged(value)
            }
            editing = null
            focus = i + 1
        }, onCancel = { editing = null })
    }
}

private fun PasswordChangeError.message(): String = when (this) {
    PasswordChangeError.EmptyTemporary -> "Enter the temporary password."
    PasswordChangeError.WrongTemporary -> "The temporary password was incorrect."
    PasswordChangeError.EmptyNew -> "Choose a new password."
    PasswordChangeError.Mismatch -> "The new passwords don't match."
    is PasswordChangeError.TooShort -> "Use at least $minimum characters."
    PasswordChangeError.TooLong -> "The new password is too long."
    is PasswordChangeError.Rejected -> server ?: "The server rejected this password."
    PasswordChangeError.RateLimited -> "Too many attempts. Try again later."
    PasswordChangeError.NoSiloPassword, PasswordChangeError.SessionCannotChange -> "Sign out and check with your administrator."
    PasswordChangeError.NotChanged -> "The password hasn't changed. Try again."
    is PasswordChangeError.Failed -> "Couldn't change the password. Check your connection and try again."
}

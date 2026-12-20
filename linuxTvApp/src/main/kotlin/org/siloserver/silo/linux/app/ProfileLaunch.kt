package org.siloserver.silo.linux.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.network.DesktopPreferences

internal enum class ProfileLaunch(val label: String, val hours: Int? = null) {
    Automatic("Open last profile"),
    EveryTime("Ask every time"),
    AfterOneHour("Ask after 1 hour", 1),
    AfterTwelveHours("Ask after 12 hours", 12),
}

/** Steam overlays and the on-screen keyboard take focus without ending a viewing session. */
internal class ProfileStartup(private val preferences: DesktopPreferences) {
    private val setting = "profile-launch"
    private val offer = "profile-launch-offer"
    private val lastExit = "profile-last-exit"
    private val lastAccount = "last-viewer-account"
    private val lastProfile = "last-viewer-profile"
    var offerPending = preferences.getBoolean(offer)
        private set
    var mode by mutableStateOf(ProfileLaunch.entries.firstOrNull { it.name == preferences.getString(setting) }
        ?: ProfileLaunch.Automatic)
        private set

    fun settleFirstLaunch(hasRememberedProfile: Boolean) {
        if (preferences.contains(setting)) return
        // Upgrades keep opening the saved viewer. A new installation asks
        // until someone answers, even if the app closes during the offer.
        offerPending = !hasRememberedProfile
        if (offerPending) mode = ProfileLaunch.EveryTime
        preferences.edit().putString(setting, mode.name).putBoolean(offer, offerPending).apply()
    }

    fun choose(next: ProfileLaunch): Boolean {
        if (!preferences.edit().putString(setting, next.name).remove(offer).remove(lastExit).commit()) return false
        offerPending = false
        mode = next
        return true
    }

    // The local account UUID belongs to one login on one server. PIN proof
    // stays in that login's credential store and is never copied here.
    fun rememberViewer(accountId: String, profileId: String) {
        if (profileFor(accountId) == profileId) return
        preferences.edit().putString(lastAccount, accountId).putString(lastProfile, profileId).apply()
    }

    fun profileFor(accountId: String?): String? =
        preferences.getString(lastProfile)?.takeIf { accountId != null && preferences.getString(lastAccount) == accountId }

    fun forgetRemovedAccount(accounts: List<AccountEntry>) {
        val saved = preferences.getString(lastAccount) ?: return
        if (accounts.none { it.localAccountId == saved }) preferences.edit().remove(lastAccount).remove(lastProfile).apply()
    }

    private var hidden = false
    private var playing = false
    private var awaySince: Long? = null

    private fun due(since: Long, now: Long): Boolean {
        val hours = mode.hours ?: return mode == ProfileLaunch.EveryTime
        return now - since !in 0L until hours * 3_600_000L
    }

    fun shouldAsk(now: Long = System.currentTimeMillis()): Boolean {
        if (mode.hours == null) return mode == ProfileLaunch.EveryTime
        val since = preferences.getLong(lastExit)
        // If the process is killed before a clean exit, ask on next launch.
        preferences.edit().remove(lastExit).apply()
        return since == 0L || due(since, now)
    }

    fun hidden(now: Long = System.currentTimeMillis()) {
        hidden = true
        if (!playing && awaySince == null) awaySince = now
    }

    // A sleep timer can pause a book while the window is still hidden.
    fun playback(active: Boolean, now: Long = System.currentTimeMillis()) {
        playing = active
        if (hidden) awaySince = if (active) null else awaySince ?: now
    }

    fun returned(now: Long = System.currentTimeMillis()): Boolean {
        hidden = false
        val since = awaySince ?: return false
        awaySince = null
        return due(since, now)
    }

    fun recordExit(now: Long = System.currentTimeMillis()) {
        if (mode.hours != null) preferences.edit().putLong(lastExit, awaySince ?: now).apply()
    }
}

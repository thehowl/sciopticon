package org.siloserver.silo.linux.ui

import androidx.compose.runtime.mutableStateOf
import org.siloserver.silo.model.settings.CardPosterSize
import org.siloserver.silo.model.settings.CardPresentation
import org.siloserver.silo.network.ArtworkWidths
import org.siloserver.silo.repository.ArtworkLayout
import org.siloserver.silo.repository.ArtworkSurface
import kotlin.math.ceil
import kotlin.math.roundToInt

internal val CardPosterSize.gridColumns: Int get() = when (this) {
    CardPosterSize.Compact -> 7
    CardPosterSize.Standard -> 6
    CardPosterSize.Large -> 5
}

/** Sizes for new catalog reads. A display change leaves the current page and player alone. */
internal class DesktopArtworkLayout : ArtworkLayout {
    data class Viewport(val width: Int, val height: Int, val density: Float)

    @Volatile
    var viewport = Viewport(1280, 720, 1f)

    // Home starts loading before the first composition of the selected profile.
    val cards = mutableStateOf(CardPresentation.DEFAULT)

    override suspend fun cardScale() = cards.value.posterSize.posterScale

    override fun widths(surface: ArtworkSurface, cardScale: Float): ArtworkWidths {
        val (width, height, density) = viewport
        fun px(dp: Float) = (dp * density).roundToInt()
        // The full-screen detail image crops a 16:9 backdrop. Ask for the same
        // width on Home and For You so opening a title can reuse that image.
        val backdrop = maxOf(width, (height * 16f / 9f).roundToInt())
        return when (surface) {
            ArtworkSurface.HOME, ArtworkSurface.DISCOVER ->
                ArtworkWidths(poster = px(164f * cardScale), backdrop = backdrop, logo = px(520f))
            ArtworkSurface.DETAIL ->
                ArtworkWidths(backdrop = backdrop, logo = px(640f), photo = px(72f))
            ArtworkSurface.EPISODES, ArtworkSurface.SEASON_EPISODES -> ArtworkWidths(still = px(246f))
            ArtworkSurface.BROWSE, ArtworkSurface.SIMILAR -> {
                // Grid margins and gaps are fixed; the poster preference changes column count.
                val columns = cards.value.posterSize.gridColumns
                val available = width - 2 * px(48f) - (columns - 1) * px(18f)
                ArtworkWidths(poster = ceil(available.toFloat() / columns).toInt().coerceAtLeast(1))
            }
        }
    }
}

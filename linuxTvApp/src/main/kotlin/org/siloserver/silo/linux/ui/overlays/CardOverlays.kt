package org.siloserver.silo.linux.ui.overlays

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import org.siloserver.silo.linux.app.LocalCards
import org.siloserver.silo.overlays.CardOverlayPrefs
import org.siloserver.silo.overlays.EDGE_GAP
import org.siloserver.silo.overlays.EDGE_INSET
import org.siloserver.silo.overlays.MAX_BADGES_PER_CORNER
import org.siloserver.silo.overlays.MAX_BADGES_PER_RAIL
import org.siloserver.silo.overlays.OverlayData
import org.siloserver.silo.overlays.OverlayLayout
import org.siloserver.silo.overlays.OverlayPosition
import org.siloserver.silo.overlays.OverlayPreset
import org.siloserver.silo.overlays.OverlayPresets
import org.siloserver.silo.overlays.OverlayRegistry
import org.siloserver.silo.overlays.PresetId
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Card layout variant: how the badge layer is sized and inset. */
enum class CardOverlayVariant {
    /**
     * A poster card. Every length scales with the card's width against the
     * 185-unit reference, and the top row keeps the top-right corner clear
     * for the watch indicator.
     */
    Poster,

    /**
     * Backdrop card (continue watching, episode stills): reference lengths
     * times `scale` and the poster-size setting, extra bottom room.
     */
    Wide,

    /** Large backdrop (detail-page hero, featured carousel). */
    Hero,
}

/**
 * The enabled overlay badges for an item where the profile's prefs place
 * them: the top-left corner, a rail centred on each side edge, and the two
 * bottom corners. Fills the artwork box it is placed in, over the image and
 * under any focus chrome, and never takes touches or focus. Draws nothing,
 * and costs no layout, when there is no watch status or metadata.
 *
 * The rules are the web's (`web/src/components/overlays/CardOverlays.tsx`,
 * `docs/architecture/card-overlays.md` in silo-server):
 *
 * - A corner draws at most three badges and a rail four, counted after
 *   badges without a value are skipped; the rest are dropped.
 * - Top badges share the available width with the watch indicator.
 * - A filled badge on a rail is a tab, flush against the card edge.
 * - The bottom corners share the bottom edge row by row ([OverlayLayoutMath.bottomRows]).
 * - The band preset draws each edge's badges as one strip of marks over a
 *   scrim ([OverlayLayoutMath.bandVisibleCount]).
 * - Positions are places on the artwork, so the layer lays out left to
 *   right in every language.
 *
 * The host provides [data] and the profile preferences. Uploaded
 * images resolve through [LocalCardOverlayUiState].
 *
 * Every length is its reference length times one [OverlayScale]: the card's
 * scale (a poster's width against 185 units, a wide card's poster-size
 * setting) times the system text size, held to 1-1.35x. The status corner
 * uses the same scale, so the two always match.
 *
 * @param scale reference-unit multiplier for [CardOverlayVariant.Wide] and
 *   [CardOverlayVariant.Hero], applied before the [OverlayScale]; posters
 *   measure their width instead.
 * @param bottomInset overrides a wide or hero card's bottom inset (before
 *   scaling) for cards that draw only a thin progress bar along the bottom.
 * @param hasProgressBar set by hosts that draw a watch-progress bar along
 *   the artwork's bottom edge: the bottom badges rise clear of it.
 * @param cardWidth the poster artwork box's width, when the host knows it
 *   exactly. Posters then scale from it without measuring first (a
 *   subcomposition per card); left null, the layer measures itself. Pass it
 *   only when the layout cannot give the box another width, or the badges
 *   are drawn at the wrong scale.
 */
@Composable
internal fun BoxScope.CardOverlays(
    data: OverlayData?,
    modifier: Modifier = Modifier,
    variant: CardOverlayVariant = CardOverlayVariant.Poster,
    scale: Float = 1f,
    bottomInset: Dp? = null,
    hasProgressBar: Boolean = false,
    cardWidth: Dp? = null,
    indicator: (@Composable () -> Unit)? = null,
) {
    val uiState = LocalCardOverlayUiState.current
    if (uiState?.enabled != true || data == null) return IndicatorOnly(indicator)
    val prefs = uiState.prefs
    val preset = remember(prefs.preset, prefs.style) { OverlayPresets.resolved(prefs) }
    // Resolved once per item and prefs: this runs for every card in grids
    // and TV rails, which recompose often.
    val badges = remember(data, prefs, preset, uiState) {
        ResolvedOverlays.resolve(data, prefs, preset, uiState::imageUrl)
    }
    if (badges.isEmpty) return IndicatorOnly(indicator)

    val fontScale = LocalDensity.current.fontScale
    val posterSize = LocalCards.current.posterSize
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        val density = LocalDensity.current
        // Pixels per reference unit at the card's overlay scale.
        fun unitFor(cardWidthPx: Float, base: Float = 1f): Float = base * density.density *
            OverlayScale.value(OverlayScale.cardScale(variant, cardWidthPx / density.density, posterSize), fontScale)
        if (variant == CardOverlayVariant.Poster && cardWidth != null && cardWidth.isSpecified && cardWidth > 0.dp) {
            Box(modifier = modifier.fillMaxSize()) {
                val unit = unitFor(with(density) { cardWidth.toPx() })
                OverlayLayer(badges, preset, unit, density, variant, scale, bottomInset, hasProgressBar, indicator)
            }
        } else if (variant == CardOverlayVariant.Poster) {
            BoxWithConstraints(modifier = modifier.fillMaxSize()) {
                val unit = if (constraints.hasBoundedWidth && constraints.maxWidth > 0) {
                    unitFor(constraints.maxWidth.toFloat())
                } else {
                    scale.coerceAtLeast(MIN_SCALE) * density.density * OverlayScale.textFactor(fontScale)
                }
                OverlayLayer(badges, preset, unit, density, variant, scale, bottomInset, hasProgressBar, indicator)
            }
        } else {
            // Wide and hero cards use fixed reference lengths, so nothing
            // depends on the measured width at composition time.
            Box(modifier = modifier.fillMaxSize()) {
                val unit = unitFor(cardWidthPx = 0f, base = scale.coerceAtLeast(MIN_SCALE))
                OverlayLayer(badges, preset, unit, density, variant, scale, bottomInset, hasProgressBar, indicator)
            }
        }
    }
}

@Composable
private fun BoxScope.IndicatorOnly(indicator: (@Composable () -> Unit)?) {
    // Metadata uses physical corners even when text runs right to left.
    if (indicator != null) Box(Modifier.align(AbsoluteAlignment.TopRight)) { indicator() }
}

private const val MIN_SCALE = 0.1f

/** The share of the card's width a rail's badges may take (web `max-w-[60%]`). */
private const val RAIL_MAX_WIDTH = 0.6f

/** The band scrim: rgb(0 0 0 / 0.85), rgb(0 0 0 / 0.6) at 55%, transparent. */
private val BandScrimStops = arrayOf(
    0f to Color.Black.copy(alpha = 0.85f),
    0.55f to Color.Black.copy(alpha = 0.6f),
    1f to Color.Transparent,
)

/** The divider between band marks: 1px wide, white at 40%. */
private val BandDividerColor = Color.White.copy(alpha = 0.4f)

/** Each position's badges, capped, in the viewer's order. */
@Immutable
internal class ResolvedOverlays(
    val topLeft: List<ResolvedBadge>,
    val bottomLeft: List<ResolvedBadge>,
    val bottomRight: List<ResolvedBadge>,
    val leftRail: List<ResolvedBadge>,
    val rightRail: List<ResolvedBadge>,
) {
    val isEmpty: Boolean
        get() = topLeft.isEmpty() && bottomLeft.isEmpty() && bottomRight.isEmpty() &&
            leftRail.isEmpty() && rightRail.isEmpty()

    companion object {
        fun resolve(
            data: OverlayData,
            prefs: CardOverlayPrefs,
            preset: OverlayPreset,
            imageUrl: (String) -> String?,
        ): ResolvedOverlays {
            fun at(position: OverlayPosition, limit: Int): List<ResolvedBadge> {
                val defs = OverlayRegistry.enabled(position, prefs)
                if (defs.isEmpty()) return emptyList()
                val out = ArrayList<ResolvedBadge>(min(defs.size, limit))
                for (def in defs) {
                    ResolvedBadge.resolve(def, data, prefs, preset, imageUrl)?.let(out::add)
                    if (out.size == limit) break
                }
                return out
            }
            return ResolvedOverlays(
                topLeft = at(OverlayPosition.TopLeft, MAX_BADGES_PER_CORNER),
                bottomLeft = at(OverlayPosition.BottomLeft, MAX_BADGES_PER_CORNER),
                bottomRight = at(OverlayPosition.BottomRight, MAX_BADGES_PER_CORNER),
                leftRail = at(OverlayPosition.LeftEdge, MAX_BADGES_PER_RAIL),
                rightRail = at(OverlayPosition.RightEdge, MAX_BADGES_PER_RAIL),
            )
        }
    }
}

/** The layer's insets and gaps in pixels. */
@Immutable
private data class OverlayInsets(
    val side: Int,
    val top: Int,
    /** From the bottom edge, including the progress-bar lift. */
    val bottom: Int,
    /** Web `EDGE_INSET` at this card's scale, for the band strips' inner padding. */
    val edge: Int,
    val edgeGap: Int,
)

private fun overlayInsets(
    unit: Float,
    density: Density,
    variant: CardOverlayVariant,
    scale: Float,
    bottomInset: Dp?,
    hasProgressBar: Boolean,
): OverlayInsets {
    val edge = (EDGE_INSET * unit).roundToInt()
    // Clear the fixed bar (7.dp inset, 6.dp height and a gap) even on compact cards.
    fun aboveProgress(bottom: Int): Int =
        if (hasProgressBar) maxOf(bottom + edge, with(density) { 14.dp.roundToPx() }) else bottom
    if (variant == CardOverlayVariant.Poster) {
        return OverlayInsets(
            side = edge,
            top = edge,
            bottom = aboveProgress(edge),
            edge = edge,
            edgeGap = (EDGE_GAP * unit).roundToInt(),
        )
    }
    // Wide and hero cards keep their existing insets, at the overlay scale:
    // a title block or progress treatment usually sits along the bottom of
    // the image.
    fun Dp.px(): Int = (value * unit).roundToInt()
    val side = (if (variant == CardOverlayVariant.Hero) 16.dp else 8.dp).px()
    // The bottom inset never drops below its size at the caller's scale, so
    // a compact card's badges still clear a progress bar that keeps its size.
    val bottomDp = bottomInset ?: if (variant == CardOverlayVariant.Hero) 16.dp else 24.dp
    val bottom = max(bottomDp.px(), with(density) { (bottomDp * scale.coerceAtLeast(MIN_SCALE)).roundToPx() })
    return OverlayInsets(
        side = side,
        top = side,
        bottom = aboveProgress(bottom),
        edge = side,
        edgeGap = (EDGE_GAP * unit).roundToInt(),
    )
}

@Composable
private fun BoxScope.OverlayLayer(
    badges: ResolvedOverlays,
    preset: OverlayPreset,
    unit: Float,
    density: Density,
    variant: CardOverlayVariant,
    scale: Float,
    bottomInset: Dp?,
    hasProgressBar: Boolean,
    indicator: (@Composable () -> Unit)?,
) {
    val metrics = remember(preset, unit, density) { OverlayMetrics(preset, unit, density) }
    val insets = remember(unit, density, variant, scale, bottomInset, hasProgressBar) {
        overlayInsets(unit, density, variant, scale, bottomInset, hasProgressBar)
    }
    val band = preset.layout == OverlayLayout.Band
    // A filled badge on a rail sits flush against the edge as a tab; a
    // transparent one (minimal, band) keeps the corner inset.
    val flushRails = !band && preset.id != PresetId.Minimal
    val railInset = if (flushRails) 0 else insets.side

    if (badges.topLeft.isEmpty()) {
        IndicatorOnly(indicator)
    } else if (band) {
        BandStrip(
            marks = badges.topLeft,
            metrics = metrics,
            top = true,
            paddingLeft = insets.side,
            paddingRight = insets.side,
            paddingTop = insets.top,
            paddingBottom = insets.edge * 3,
            modifier = Modifier.align(Alignment.TopCenter),
            watch = indicator,
        )
    } else {
        EdgeStack(badges.topLeft, metrics, StackPlacement.TopLeft, insets.side, insets.top,
            rail = null, watch = indicator)
    }
    if (badges.leftRail.isNotEmpty()) {
        EdgeStack(
            badges.leftRail, metrics, StackPlacement.LeftRail, railInset, 0,
            rail = if (flushRails) OverlayRail.Left else null,
        )
    }
    if (badges.rightRail.isNotEmpty()) {
        EdgeStack(
            badges.rightRail, metrics, StackPlacement.RightRail, railInset, 0,
            rail = if (flushRails) OverlayRail.Right else null,
        )
    }
    if (badges.bottomLeft.isNotEmpty() || badges.bottomRight.isNotEmpty()) {
        if (band) {
            // One centred strip for the whole bottom edge, left corner first.
            val marks = remember(badges) { badges.bottomLeft + badges.bottomRight }
            BandStrip(
                marks = marks,
                metrics = metrics,
                top = false,
                paddingLeft = insets.side,
                paddingRight = insets.side,
                paddingTop = insets.edge * 3,
                paddingBottom = insets.bottom,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        } else {
            BottomRows(badges.bottomLeft, badges.bottomRight, metrics, insets)
        }
    }
}

// Keep whole format fields and scores. If even the shortest line cannot
// fit beside the measured watch indicator, start below it.
private fun Measurable.needsMoreRoom(badge: ResolvedBadge, available: Int): Boolean =
    (badge.formatLines.size > 1 || badge.score != null) && minIntrinsicWidth(Constraints.Infinity) > available

private enum class StackPlacement { TopLeft, LeftRail, RightRail }

/**
 * One position's badges, stacked `stackGap` apart (web `BadgeStack`), placed
 * on the layer: the top-left corner beside [watch],
 * or a rail centred vertically, [start] from its edge and
 * at most 60% of the card wide.
 */
@Composable
private fun EdgeStack(
    badges: List<ResolvedBadge>,
    metrics: OverlayMetrics,
    placement: StackPlacement,
    start: Int,
    top: Int,
    rail: OverlayRail?,
    watch: (@Composable () -> Unit)? = null,
) {
    Layout(
        content = {
            for (badge in badges) key(badge.id) { OverlayBadge(badge, metrics, rail) }
            watch?.invoke()
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val indicator = if (watch != null) measurables.last().measure(Constraints(maxWidth = width)) else null
        val available = when (placement) {
            StackPlacement.TopLeft -> width - start * 2
            else -> min((width * RAIL_MAX_WIDTH).toInt(), width - start)
        }.coerceAtLeast(0)
        val beside = (width - start - (indicator?.width ?: 0)).coerceAtLeast(0)
        val rows = ArrayList<Placeable>(badges.size)
        val offsets = IntArray(badges.size)
        var y = top
        for (index in badges.indices) {
            val child = measurables[index]
            if (indicator != null && y < indicator.height && child.needsMoreRoom(badges[index], beside)) {
                y = indicator.height
            }
            val space = if (indicator != null && y < indicator.height) beside else available
            val row = child.measure(Constraints(maxWidth = space))
            rows.add(row)
            offsets[index] = y
            y += row.height + metrics.stackGap
        }
        layout(width, height) {
            val offset = if (placement == StackPlacement.TopLeft) 0 else (height - y + metrics.stackGap) / 2
            rows.forEachIndexed { index, row ->
                val x = if (placement == StackPlacement.RightRail) width - start - row.width else start
                row.place(x, offset + offsets[index])
            }
            indicator?.place(width - indicator.width, 0)
        }
    }
}

/**
 * The two bottom corners, one row per level from the bottom (web
 * `BottomRows`); see [OverlayLayoutMath.bottomRows] for the wrap rule.
 */
@Composable
private fun BottomRows(
    left: List<ResolvedBadge>,
    right: List<ResolvedBadge>,
    metrics: OverlayMetrics,
    insets: OverlayInsets,
) {
    Layout(
        content = {
            for (badge in left) key(badge.id) { OverlayBadge(badge, metrics) }
            for (badge in right) key(badge.id) { OverlayBadge(badge, metrics) }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val available = (width - insets.side * 2).coerceAtLeast(0)
        val childConstraints = Constraints(maxWidth = available)
        val leftCount = left.size
        val rightCount = right.size
        val placeables = Array(measurables.size) { measurables[it].measure(childConstraints) }
        val leftWidths = IntArray(leftCount) { placeables[it].width }
        val leftHeights = IntArray(leftCount) { placeables[it].height }
        val rightWidths = IntArray(rightCount) { placeables[leftCount + it].width }
        val rightHeights = IntArray(rightCount) { placeables[leftCount + it].height }
        val leftX = IntArray(leftCount)
        val leftY = IntArray(leftCount)
        val rightX = IntArray(rightCount)
        val rightY = IntArray(rightCount)
        val blockHeight = OverlayLayoutMath.bottomRows(
            leftWidths, leftHeights, rightWidths, rightHeights,
            available = available,
            gap = insets.edgeGap,
            stackGap = metrics.stackGap,
            leftX = leftX, leftY = leftY, rightX = rightX, rightY = rightY,
        )
        val top = height - insets.bottom - blockHeight
        layout(width, height) {
            for (i in 0 until leftCount) placeables[i].place(insets.side + leftX[i], top + leftY[i])
            for (i in 0 until rightCount) placeables[leftCount + i].place(insets.side + rightX[i], top + rightY[i])
        }
    }
}

/**
 * An edge's badges as one row of marks over a scrim, the full card width
 * (web band layout and `BandMarks`). The top strip starts its row at the
 * left padding; the bottom strip centres it. Marks are `stackGap` apart with
 * a 1px divider before every mark but the first; the row shows the marks
 * that fit whole and drops the rest, and only a first mark too wide on its
 * own truncates.
 */
@Composable
private fun BandStrip(
    marks: List<ResolvedBadge>,
    metrics: OverlayMetrics,
    top: Boolean,
    paddingLeft: Int,
    paddingRight: Int,
    paddingTop: Int,
    paddingBottom: Int,
    modifier: Modifier,
    watch: (@Composable () -> Unit)? = null,
) {
    val density = LocalDensity.current
    val dividerWidth = with(density) { 1.dp.roundToPx() }.coerceAtLeast(1)
    // `0.9em` of the badge font size.
    val dividerHeight = (metrics.fontPx * 0.9f).roundToInt()
    Layout(
        content = {
            marks.forEachIndexed { index, badge ->
                key(badge.id) {
                    if (index > 0) Box(Modifier.background(BandDividerColor))
                    OverlayBadge(badge, metrics)
                }
            }
            watch?.invoke()
        },
        modifier = modifier.drawWithCache {
            val brush = if (top) {
                Brush.verticalGradient(*BandScrimStops)
            } else {
                Brush.verticalGradient(*BandScrimStops, startY = size.height, endY = 0f)
            }
            onDrawBehind { drawRect(brush) }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val indicator = if (watch != null) measurables.last().measure(Constraints(maxWidth = width)) else null
        val beside = (width - paddingLeft - (indicator?.width ?: paddingRight)).coerceAtLeast(0)
        val below = indicator != null && measurables.first().needsMoreRoom(marks.first(), beside)
        val rowTop = if (below) indicator.height else paddingTop
        val available = if (below) (width - paddingLeft - paddingRight).coerceAtLeast(0) else beside
        val gap = metrics.stackGap
        // Children: mark 0, then a divider and a mark for each further mark.
        val markConstraints = Constraints(maxWidth = available)
        val markPlaceables = arrayOfNulls<Placeable>(marks.size)
        val markWidths = IntArray(marks.size)
        for (index in marks.indices) {
            val childIndex = if (index == 0) 0 else index * 2
            val placeable = measurables[childIndex].measure(markConstraints)
            markPlaceables[index] = placeable
            markWidths[index] = placeable.width
        }
        val count = OverlayLayoutMath.bandVisibleCount(markWidths, available, gap, dividerWidth)
        val dividerConstraints = Constraints.fixed(dividerWidth, dividerHeight)
        val dividers = arrayOfNulls<Placeable>(count)
        var rowWidth = 0
        var rowHeight = 0
        for (index in 0 until count) {
            val mark = markPlaceables[index]!!
            if (index > 0) {
                val divider = measurables[index * 2 - 1].measure(dividerConstraints)
                dividers[index] = divider
                rowWidth += gap + divider.width + gap
                rowHeight = max(rowHeight, divider.height)
            }
            rowWidth += mark.width
            rowHeight = max(rowHeight, mark.height)
        }
        val stripHeight = max(rowTop + rowHeight, indicator?.height ?: 0) + paddingBottom
        val startX = if (top) paddingLeft else paddingLeft + max(0, (available - rowWidth) / 2)
        layout(width, stripHeight) {
            indicator?.place(width - indicator.width, 0)
            var x = startX
            for (index in 0 until count) {
                dividers[index]?.let { divider ->
                    x += gap
                    divider.place(x, rowTop + (rowHeight - divider.height) / 2)
                    x += divider.width + gap
                }
                val mark = markPlaceables[index]!!
                mark.place(x, rowTop + (rowHeight - mark.height) / 2)
                x += mark.width
            }
        }
    }
}

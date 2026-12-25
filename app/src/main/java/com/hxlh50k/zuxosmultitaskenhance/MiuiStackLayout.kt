package com.hxlh50k.zuxosmultitaskenhance

import kotlin.math.pow

/**
 * Pure HyperOS / MiuiHome stacked recents layout math (inspired by MiuiHome's
 * TaskStackViewsAlgorithmStack and HyperGestures' HgStackLayout), adapted for
 * tablet portrait and landscape aspect ratios while keeping RecentsView's native
 * PagedView scrolling, fling, snap, and dismiss physics completely intact.
 */
internal class MiuiStackLayout(
    val pageSize: Float,
    val windowWidth: Float,
    cardLeft: Float,
    val cardWidth: Float,
    val olderToLeft: Boolean,
    taskCount: Int,
    isLandscape: Boolean
) {
    val naturalCentre: Float
    val focusEdge: Float
    private val newerEdge: Float
    private val offEdge: Float
    private val olderEdge1: Float
    private val olderEdge2: Float
    private val olderEdge3: Float

    init {
        val naturalEdgePx = if (olderToLeft) cardLeft else windowWidth - cardLeft - cardWidth
        naturalCentre = naturalEdgePx + cardWidth * 0.5f
        val naturalFocusEdge = if (windowWidth > 0f) naturalEdgePx / windowWidth else 0f
        val cardRatio = if (windowWidth > 0f) cardWidth / windowWidth else 0.6f

        // Keep the focused card strictly anchored at ZUXOS's natural task position so
        // swipe-up entry and tap-to-launch transitions align pixel-for-pixel with zero shift.
        focusEdge = naturalFocusEdge

        // One page newer peeks cleanly from the right edge on top of the focused card (MIUI style).
        newerEdge = focusEdge + cardRatio * if (isLandscape) 0.88f else 0.80f
        offEdge = 1.05f

        // Older cards tuck cleanly behind the focused card on the older side (left in LTR).
        // Match MiuiHome DECK_DEPTH = 2: 2 clean peeking cards behind focus, deeper cards tucked cleanly behind card 2.
        val peek1 = if (isLandscape) 0.130f else 0.145f
        val peek2 = if (isLandscape) 0.058f else 0.058f

        val minEdge1 = if (isLandscape) 0.085f else 0.050f
        val minEdge2 = if (isLandscape) 0.035f else 0.012f

        olderEdge1 = (focusEdge - peek1).coerceAtLeast(minEdge1).coerceAtMost(focusEdge)
        olderEdge2 = (olderEdge1 - peek2).coerceAtLeast(minEdge2).coerceAtMost(olderEdge1)
        olderEdge3 = olderEdge2
    }

    /**
     * Card depth in pages from focus:
     * 0 = focused, +1/+2/+3 = older cards tucked behind, -1/-2 = newer cards on top.
     */
    fun depth(stripOffsetPx: Float): Float {
        if (pageSize <= 0f) return 0f
        return (if (olderToLeft) -stripOffsetPx else stripOffsetPx) / pageSize
    }

    /**
     * Older-side card edge as a fraction of windowWidth.
     */
    fun edge(depth: Float): Float = when {
        depth <= -2f -> offEdge + (-2f - depth) * (offEdge - newerEdge)
        depth <= -1f -> lerp(newerEdge, offEdge, -1f - depth)
        depth <= 0f -> lerp(focusEdge, newerEdge, -depth)
        depth <= 1f -> lerp(focusEdge, olderEdge1, depth)
        depth <= 2f -> lerp(olderEdge1, olderEdge2, depth - 1f)
        depth <= 3f -> lerp(olderEdge2, olderEdge3, depth - 2f)
        else -> olderEdge3
    }

    /**
     * Card scale relative to focused card (focused & newer stay solid 1.0f like MiuiHome).
     */
    fun scale(depth: Float): Float = when {
        depth <= 0f -> 1f
        depth <= 1f -> lerp(1f, 0.945f, depth)
        depth <= 2f -> lerp(0.945f, 0.890f, depth - 1f)
        depth <= 3f -> lerp(0.890f, 0.845f, depth - 2f)
        else -> 0.845f
    }

    /**
     * Delta translationX from the card's actual natural strip place ([naturalDepth])
     * to its target deck place ([visualDepth]). Keeping the two separate ensures
     * depth-space reflow offsets move the card purely along the deck curve.
     */
    fun translationX(naturalDepth: Float, visualDepth: Float = naturalDepth): Float {
        val deckCentre = edge(visualDepth) * windowWidth + scale(visualDepth) * cardWidth * 0.5f
        val natural = naturalCentre - naturalDepth * pageSize
        val olderDelta = deckCentre - natural
        return if (olderToLeft) olderDelta else -olderDelta
    }

    /**
     * Visible unscaled strip width exposed past the next newer card on top of this one.
     * Used to clip the older card's header cleanly at the newer card's edge.
     */
    fun headerStripPx(depth: Float): Float {
        val strip = (edge(depth - 1f) - edge(depth)) * windowWidth / scale(depth)
        return strip.coerceAtLeast(0f)
    }

    /**
     * MiuiHome's ease-out depth dim curve: MAX_DIM * (1 - (1 - t)^2.5).
     */
    fun dim(depth: Float): Float {
        if (depth <= 0f) return 0f
        val t = (depth / DIM_DEPTH).coerceIn(0f, 1f)
        return MAX_DIM * (1f - (1f - t).pow(DIM_EXPONENT))
    }

    /**
     * Smooth card alpha dissolve past the 2 visible deck cards so deeper cards emerge cleanly without extra slivers.
     */
    fun cardAlpha(depth: Float): Float = when {
        depth <= -1.9f -> 0f
        depth < -1.35f -> ((depth + 1.9f) / 0.55f).coerceIn(0f, 1f)
        depth >= 2.55f -> 0f
        depth > 2.0f -> (1f - (depth - 2.0f) / 0.55f).coerceIn(0f, 1f)
        else -> 1f
    }

    companion object {
        const val VISIBLE_NEWER = 2
        const val VISIBLE_BEHIND = 3
        private const val MAX_DIM = 0.30f
        private const val DIM_EXPONENT = 2.5f
        private const val DIM_DEPTH = 2.5f

        private fun lerp(from: Float, to: Float, t: Float): Float = from + (to - from) * t
    }
}

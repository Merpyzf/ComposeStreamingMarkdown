package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import kotlin.math.max
import kotlin.math.min

/** Geometry read by the motion loop. Exactness is explicit so fallbacks cannot masquerade as truth. */
@Immutable
data class ScrollViewportSnapshot(
    val distanceToEndPx: Float,
    val viewportExtentPx: Float,
    val isDistanceExact: Boolean,
)

@Stable
interface ScrollViewportMutationScope {
    fun snapshot(): ScrollViewportSnapshot

    fun scrollBy(pixels: Float): Float
}

/** Vertical viewport boundary used by the reusable follow controller integration. */
@Stable
interface ScrollViewportAdapter {
    val interactionSource: InteractionSource

    fun snapshot(): ScrollViewportSnapshot

    fun distanceToEndPx(): Float = snapshot().distanceToEndPx

    suspend fun mutateScroll(
        priority: MutatePriority,
        block: suspend ScrollViewportMutationScope.() -> Unit,
    )

    /** Moves a far target close enough for the final user-visible animation. */
    suspend fun prepositionNearEnd(priority: MutatePriority)

    suspend fun snapToEnd(priority: MutatePriority)
}

@Stable
private class ScrollStateViewportAdapter(
    private val state: ScrollState,
) : ScrollViewportAdapter {
    override val interactionSource: InteractionSource
        get() = state.interactionSource

    override fun snapshot(): ScrollViewportSnapshot = ScrollViewportSnapshot(
        distanceToEndPx = (state.maxValue - state.value).coerceAtLeast(0).toFloat(),
        viewportExtentPx = state.viewportSize.coerceAtLeast(1).toFloat(),
        isDistanceExact = true,
    )

    override suspend fun mutateScroll(
        priority: MutatePriority,
        block: suspend ScrollViewportMutationScope.() -> Unit,
    ) {
        state.scroll(priority) {
            val scrollScope = this
            block(
                object : ScrollViewportMutationScope {
                    override fun snapshot(): ScrollViewportSnapshot = this@ScrollStateViewportAdapter.snapshot()

                    override fun scrollBy(pixels: Float): Float = scrollScope.scrollBy(pixels)
                },
            )
        }
    }

    override suspend fun prepositionNearEnd(priority: MutatePriority) {
        state.scroll(priority) {
            val geometry = snapshot()
            scrollBy((geometry.distanceToEndPx - geometry.viewportExtentPx).coerceAtLeast(0f))
        }
    }

    override suspend fun snapToEnd(priority: MutatePriority) {
        state.scroll(priority) { scrollBy((state.maxValue - state.value).toFloat()) }
    }
}

@Stable
private class LazyListViewportAdapter(
    private val state: LazyListState,
    private val endAnchorState: ScrollEndAnchorState?,
) : ScrollViewportAdapter {
    private var cachedEndItemSizePx = 1f

    override val interactionSource: InteractionSource
        get() = state.interactionSource

    override fun snapshot(): ScrollViewportSnapshot {
        val info = state.layoutInfo
        val viewportExtent = info.viewportSize.height.coerceAtLeast(1).toFloat()
        if (info.totalItemsCount == 0) {
            return ScrollViewportSnapshot(0f, viewportExtent, isDistanceExact = true)
        }

        val visible = info.visibleItemsInfo
        val lastVisibleItem = visible.lastOrNull()
        // A retained/deactivated lazy node can temporarily keep its last global coordinates.
        // The logical end anchor is trustworthy only while the list's final item is measured.
        if (lastVisibleItem?.index == info.totalItemsCount - 1) {
            endAnchorState?.snapshot(afterContentPaddingPx = info.afterContentPadding.toFloat())?.let {
                return it.copy(viewportExtentPx = viewportExtent)
            }
        }
        val last = visible.lastOrNull()
            ?: return ScrollViewportSnapshot(
                distanceToEndPx = min(cachedEndItemSizePx, viewportExtent),
                viewportExtentPx = viewportExtent,
                isDistanceExact = false,
            )
        cachedEndItemSizePx = max(cachedEndItemSizePx, last.size.toFloat())
        val visibleTail = (
            last.offset + last.size + info.afterContentPadding - info.viewportEndOffset
            ).coerceAtLeast(0).toFloat()

        if (last.index == info.totalItemsCount - 1) {
            return ScrollViewportSnapshot(
                distanceToEndPx = visibleTail,
                viewportExtentPx = viewportExtent,
                isDistanceExact = true,
            )
        }

        // Unseen lazy items cannot be measured. Advance by at most one viewport and remeasure on
        // the next frame; never multiply an average item height into a giant synthetic jump.
        return ScrollViewportSnapshot(
            distanceToEndPx = min(
                max(visibleTail, min(cachedEndItemSizePx, viewportExtent)),
                viewportExtent,
            ),
            viewportExtentPx = viewportExtent,
            isDistanceExact = false,
        )
    }

    override suspend fun mutateScroll(
        priority: MutatePriority,
        block: suspend ScrollViewportMutationScope.() -> Unit,
    ) {
        state.scroll(priority) {
            val scrollScope = this
            block(
                object : ScrollViewportMutationScope {
                    override fun snapshot(): ScrollViewportSnapshot = this@LazyListViewportAdapter.snapshot()

                    override fun scrollBy(pixels: Float): Float = scrollScope.scrollBy(pixels)
                },
            )
        }
    }

    override suspend fun prepositionNearEnd(priority: MutatePriority) {
        if (state.layoutInfo.totalItemsCount == 0) return
        val geometry = snapshot()
        if (geometry.isDistanceExact) {
            state.scroll(priority) {
                scrollBy((geometry.distanceToEndPx - geometry.viewportExtentPx).coerceAtLeast(0f))
            }
            return
        }
        val lastIndex = (state.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
        state.scrollToItem(lastIndex)
        val measuredNearEnd = snapshot()
        if (measuredNearEnd.isDistanceExact) {
            state.scroll(priority) {
                scrollBy(
                    (measuredNearEnd.distanceToEndPx - measuredNearEnd.viewportExtentPx)
                        .coerceAtLeast(0f),
                )
            }
        }
    }

    override suspend fun snapToEnd(priority: MutatePriority) {
        if (state.layoutInfo.totalItemsCount == 0) return
        val lastIndex = (state.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
        state.scrollToItem(lastIndex)
        state.scroll(priority) {
            repeat(MaxSnapCorrectionPasses) {
                val remaining = snapshot().distanceToEndPx
                if (remaining <= SnapEpsilonPx) return@scroll
                if (scrollBy(remaining) <= SnapEpsilonPx) return@scroll
            }
        }
    }

    private companion object {
        const val MaxSnapCorrectionPasses = 4
        const val SnapEpsilonPx = 0.01f
    }
}

@Composable
fun rememberScrollViewportAdapter(state: ScrollState): ScrollViewportAdapter =
    remember(state) { ScrollStateViewportAdapter(state) }

@Composable
fun rememberScrollViewportAdapter(
    state: LazyListState,
    endAnchorState: ScrollEndAnchorState? = null,
): ScrollViewportAdapter = remember(state, endAnchorState) {
    LazyListViewportAdapter(state, endAnchorState)
}

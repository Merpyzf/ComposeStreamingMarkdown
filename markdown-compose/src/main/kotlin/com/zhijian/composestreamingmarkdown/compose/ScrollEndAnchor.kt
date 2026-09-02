package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import kotlin.math.max

/**
 * Exact geometry shared by a scroll viewport and the logical end of its streaming content.
 *
 * The state intentionally stores primitive layout coordinates instead of Compose state. Reading it
 * from a frame loop therefore does not invalidate composition or layout.
 */
@Stable
class ScrollEndAnchorState {
    private var viewportTopPx = 0f
    private var viewportBottomPx = 0f
    private var endAnchorBottomPx = 0f
    private var hasViewport = false
    private var hasEndAnchor = false

    internal fun updateViewport(topPx: Float, bottomPx: Float) {
        viewportTopPx = topPx
        viewportBottomPx = bottomPx
        hasViewport = bottomPx > topPx
    }

    internal fun updateEndAnchor(bottomPx: Float) {
        endAnchorBottomPx = bottomPx
        hasEndAnchor = true
    }

    /** Clears measurements when the host replaces the viewport or its logical end. */
    fun clear() {
        hasViewport = false
        hasEndAnchor = false
    }

    internal fun clearViewport() {
        hasViewport = false
    }

    internal fun clearEndAnchor() {
        hasEndAnchor = false
    }

    internal fun snapshot(afterContentPaddingPx: Float = 0f): ScrollViewportSnapshot? {
        if (!hasViewport || !hasEndAnchor) return null
        return ScrollViewportSnapshot(
            distanceToEndPx = max(
                0f,
                endAnchorBottomPx + afterContentPaddingPx - viewportBottomPx,
            ),
            viewportExtentPx = (viewportBottomPx - viewportTopPx).coerceAtLeast(1f),
            isDistanceExact = true,
        )
    }
}

@Composable
fun rememberScrollEndAnchorState(): ScrollEndAnchorState = remember { ScrollEndAnchorState() }

/** Marks the visible vertical viewport used by [StreamingFollowEffect]. */
fun Modifier.streamingScrollViewport(state: ScrollEndAnchorState): Modifier =
    this then ScrollAnchorElement(state, ScrollAnchorKind.Viewport)

/** Marks the logical bottom of the content that passive follow should track. */
fun Modifier.streamingScrollEndAnchor(state: ScrollEndAnchorState): Modifier =
    this then ScrollAnchorElement(state, ScrollAnchorKind.End)

private enum class ScrollAnchorKind {
    Viewport,
    End,
}

private class ScrollAnchorElement(
    private val state: ScrollEndAnchorState,
    private val kind: ScrollAnchorKind,
) : ModifierNodeElement<ScrollAnchorNode>() {
    override fun create(): ScrollAnchorNode = ScrollAnchorNode(state, kind)

    override fun update(node: ScrollAnchorNode) {
        node.update(state, kind)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = if (kind == ScrollAnchorKind.Viewport) {
            "streamingScrollViewport"
        } else {
            "streamingScrollEndAnchor"
        }
    }

    override fun equals(other: Any?): Boolean =
        other is ScrollAnchorElement && other.state === state && other.kind == kind

    override fun hashCode(): Int = 31 * System.identityHashCode(state) + kind.hashCode()
}

private class ScrollAnchorNode(
    private var state: ScrollEndAnchorState,
    private var kind: ScrollAnchorKind,
) : Modifier.Node(), GlobalPositionAwareModifierNode {
    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        val top = coordinates.positionInRoot().y
        when (kind) {
            ScrollAnchorKind.Viewport ->
                state.updateViewport(topPx = top, bottomPx = top + coordinates.size.height)

            ScrollAnchorKind.End -> state.updateEndAnchor(top + coordinates.size.height)
        }
    }

    override fun onDetach() {
        clearMeasurement()
    }

    fun update(newState: ScrollEndAnchorState, newKind: ScrollAnchorKind) {
        if (state === newState && kind == newKind) return
        clearMeasurement()
        state = newState
        kind = newKind
    }

    private fun clearMeasurement() {
        when (kind) {
            ScrollAnchorKind.Viewport -> state.clearViewport()
            ScrollAnchorKind.End -> state.clearEndAnchor()
        }
    }
}

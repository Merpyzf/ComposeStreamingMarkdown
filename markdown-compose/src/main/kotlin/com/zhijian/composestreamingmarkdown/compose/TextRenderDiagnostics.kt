package com.zhijian.composestreamingmarkdown.compose

import android.os.Trace
import androidx.compose.runtime.Immutable
import com.zhijian.composestreamingmarkdown.core.BlockId

/** Backend identifier used only by diagnostics and repeatable benchmarks. */
enum class TextRenderBackendId {
    DrawPhase,
    RecordedDrawPhase,
    ExactMaskDrawPhase,
    InlineObjectDrawPhase,
    TextViewAlphaSpan,
    DynamicLayout,
}

enum class TextRenderDiagnosticEvent {
    Composition,
    Layout,
    Draw,
    FullLayoutRebuild,
    IncrementalReflow,
    Release,
}

/**
 * Structured evidence emitted only when a [TextRenderObserver] is installed.
 *
 * Product behavior must never depend on these values. Keeping the payload immutable makes it safe
 * for benchmark collectors to aggregate samples off the rendering callback.
 */
@Immutable
data class TextRenderDiagnosticSample(
    val blockId: BlockId,
    val contentVersion: Long,
    val backend: TextRenderBackendId,
    val event: TextRenderDiagnosticEvent,
    val textLength: Int,
    val activeRangeCount: Int = 0,
    val textDrawPasses: Int = 0,
    val displayListRecordPasses: Int = 0,
    val displayListReplayPasses: Int = 0,
    val maskPathPasses: Int = 0,
    val fullLayoutRebuilds: Int = 0,
    val incrementalReflows: Int = 0,
    val heightChangeCount: Int = 0,
    val revealSpanStructureChanges: Int = 0,
    val offscreenAreaPx: Long = 0,
    val layoutWidthPx: Int = 0,
    val layoutHeightPx: Int = 0,
    val lineCount: Int = 0,
    val firstBaselinePx: Float = 0f,
    val lastBaselinePx: Float = 0f,
    val lastLineBottomPx: Float = 0f,
    val lastLineAscentPx: Float = 0f,
    val lastLineDescentPx: Float = 0f,
    val durationNanos: Long = 0,
)

internal object TextRenderTrace {
    const val ComposeMeasure = "CSM/TextMeasure"
    const val PlatformReflow = "CSM/TextReflow"
    const val TextDraw = "CSM/TextDraw"
    const val RevealMask = "CSM/RevealMask"

    inline fun <T> section(name: String, block: () -> T): T {
        Trace.beginSection(name)
        return try {
            block()
        } finally {
            Trace.endSection()
        }
    }
}

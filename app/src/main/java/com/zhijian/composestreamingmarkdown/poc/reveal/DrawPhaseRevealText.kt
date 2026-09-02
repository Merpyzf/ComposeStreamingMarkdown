package com.zhijian.composestreamingmarkdown.poc.reveal

import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import java.util.concurrent.atomic.AtomicInteger

internal data class PocRenderCounterSnapshot(
    val compositionCount: Int,
    val layoutCount: Int,
    val drawCount: Int
)

internal class PocRenderCounters {
    private val compositions = AtomicInteger()
    private val layouts = AtomicInteger()
    private val draws = AtomicInteger()

    fun onComposition() {
        compositions.incrementAndGet()
    }

    fun onLayout() {
        layouts.incrementAndGet()
    }

    fun onDraw() {
        draws.incrementAndGet()
    }

    fun snapshot(): PocRenderCounterSnapshot = PocRenderCounterSnapshot(
        compositionCount = compositions.get(),
        layoutCount = layouts.get(),
        drawCount = draws.get()
    )
}

private data class PocTextLayoutSnapshot(
    val plan: PocRevealPlan,
    val result: TextLayoutResult
)

@Composable
internal fun DrawPhaseRevealText(
    plan: PocRevealPlan,
    playTimeMillis: () -> Float,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    counters: PocRenderCounters? = null,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null
) {
    var layoutSnapshot by remember { mutableStateOf<PocTextLayoutSnapshot?>(null) }

    SideEffect {
        counters?.onComposition()
    }

    BasicText(
        text = plan.text,
        modifier = modifier.drawWithCache {
            val latestSnapshot = layoutSnapshot
            if (!plan.isAnimated) {
                onDrawWithContent {
                    counters?.onDraw()
                    drawContent()
                }
            } else if (latestSnapshot == null) {
                onDrawWithContent {
                    counters?.onDraw()
                }
            } else {
                val snapshotMatchesCurrentText =
                    latestSnapshot.result.layoutInput.text.text == plan.text
                val planToDraw = if (snapshotMatchesCurrentText) plan else latestSnapshot.plan
                val layoutToDraw = latestSnapshot.result
                val rangePaths = planToDraw.ranges.map { range ->
                    layoutToDraw.getPathForRange(range.start, range.end)
                }
                val allRevealRangesPath = Path().apply {
                    rangePaths.forEach(::addPath)
                }

                onDrawWithContent {
                    counters?.onDraw()
                    val currentPlayTime = playTimeMillis()

                    if (planToDraw.isAnimated) {
                        clipPath(allRevealRangesPath, clipOp = ClipOp.Difference) {
                            drawText(layoutToDraw)
                        }

                        planToDraw.ranges.zip(rangePaths).forEach { (range, path) ->
                            val alpha = range.alphaAt(currentPlayTime)
                            if (alpha > 0f) {
                                clipPath(path) {
                                    drawText(layoutToDraw, alpha = alpha)
                                }
                            }
                        }
                    } else {
                        drawText(layoutToDraw)
                    }
                }
            }
        },
        style = style,
        onTextLayout = { result ->
            layoutSnapshot = PocTextLayoutSnapshot(plan = plan, result = result)
            counters?.onLayout()
            onTextLayout?.invoke(result)
        }
    )
}

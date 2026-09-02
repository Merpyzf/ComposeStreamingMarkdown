package com.zhijian.composestreamingmarkdown.math.katex

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.zhijian.composestreamingmarkdown.compose.InlineMathBaselineDiagnosticSample
import com.zhijian.composestreamingmarkdown.compose.MarkdownMotionSpec
import com.zhijian.composestreamingmarkdown.compose.MarkdownResourceObserver
import com.zhijian.composestreamingmarkdown.compose.MarkdownResourceRenderers
import com.zhijian.composestreamingmarkdown.compose.StreamingMarkdownDocument
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.DocumentDiffer
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.InlineEmbeddedContent
import com.zhijian.composestreamingmarkdown.core.InlineKind
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownDocumentState
import com.zhijian.composestreamingmarkdown.core.MarkdownInline
import com.zhijian.composestreamingmarkdown.core.MarkdownMathDelimiter
import com.zhijian.composestreamingmarkdown.core.MotionPlanner
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KaTeXInlineBaselineTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun realKatexArtifactsStayInsideTheirLineAndMeetTheOnePixelBaselineGate() {
        val fixtures = listOf(
            Fixture("x^2", "Latin ", 1f, LayoutDirection.Ltr, false),
            Fixture("\\frac{a+b}{c}", "中文公式 ", 1.3f, LayoutDirection.Ltr, true),
            Fixture("\\int_0^1 x^2 dx", "RTL العربية ", 2f, LayoutDirection.Rtl, false),
            Fixture("\\sum_{i=0}^{n} i", "高公式 ", 1f, LayoutDirection.Rtl, true),
        )
        val renderer = KaTeXMarkdownMathRenderer(ApplicationProvider.getApplicationContext())
        val observer = Observer()
        var fixtureIndex by mutableIntStateOf(0)
        try {
            composeRule.setContent {
                val fixture = fixtures[fixtureIndex]
                val platformDensity = LocalDensity.current
                CompositionLocalProvider(
                    LocalDensity provides Density(platformDensity.density, fixture.fontScale),
                    LocalLayoutDirection provides fixture.layoutDirection,
                ) {
                    StreamingMarkdownDocument(
                        state = state(
                            sessionId = "real-katex-baseline-$fixtureIndex",
                            fixture = fixture,
                        ),
                        motionSpec = MarkdownMotionSpec.None,
                        textStyle = TextStyle(
                            fontSize = 17.sp,
                            lineHeight = 30.sp,
                            color = if (fixture.darkTheme) Color.White else Color.Black,
                        ),
                        resourceRenderers = MarkdownResourceRenderers(
                            mathRenderer = renderer,
                            observer = observer,
                        ),
                    )
                }
            }

            fixtures.indices.forEach { index ->
                if (index > 0) {
                    composeRule.runOnIdle {
                        observer.samples.clear()
                        fixtureIndex = index
                    }
                }
                // API 26's first WebView process startup can consume most of the renderer's page
                // and render timeout envelopes before Compose receives the artifact. This is a
                // functional gate, not the Pixel 3a cold-start performance gate.
                composeRule.waitUntil(timeoutMillis = 10_000) {
                    observer.samples.any { sample ->
                        sample.isArtifact &&
                            sample.requestId.owner.sessionId == "real-katex-baseline-$index"
                    }
                }
                val sample = observer.samples.last { sample ->
                    sample.isArtifact &&
                        sample.requestId.owner.sessionId == "real-katex-baseline-$index"
                }
                assertTrue(
                    "fixture=${fixtures[index]} baselineError=${sample.baselineErrorPx} sample=$sample",
                    sample.baselineErrorPx <= 1f,
                )
                assertTrue("fixture=${fixtures[index]} sample=$sample", sample.isInsideLineBounds)
            }
        } finally {
            renderer.close()
        }
    }

    private fun state(sessionId: String, fixture: Fixture): MarkdownDocumentState {
        val prefix = fixture.prefix
        val suffix = " trailing text"
        val latex = fixture.latex
        val mathSourceStart = prefix.length
        val mathSourceEnd = mathSourceStart + latex.length + 2
        val sourceLength = mathSourceEnd + suffix.length
        val content = InlineContent.of(
            listOf(
                MarkdownInline(
                    sourceRange = SourceRange(0, prefix.length),
                    renderedRange = RenderedRange(0, prefix.length),
                    text = prefix,
                ),
                MarkdownInline(
                    sourceRange = SourceRange(mathSourceStart, mathSourceEnd),
                    renderedRange = RenderedRange(prefix.length, prefix.length + 1),
                    text = "\uFFFC",
                    kind = InlineKind.Math,
                    semanticRange = RenderedRange(prefix.length, prefix.length + latex.length),
                    semanticText = latex,
                    embeddedContent = InlineEmbeddedContent.Math(
                        latex = latex,
                        expressionSourceRange = SourceRange(mathSourceStart + 1, mathSourceEnd - 1),
                        delimiter = MarkdownMathDelimiter.DollarInline,
                    ),
                ),
                MarkdownInline(
                    sourceRange = SourceRange(mathSourceEnd, sourceLength),
                    renderedRange = RenderedRange(
                        prefix.length + 1,
                        prefix.length + 1 + suffix.length,
                    ),
                    text = suffix,
                    semanticRange = RenderedRange(
                        prefix.length + latex.length,
                        prefix.length + latex.length + suffix.length,
                    ),
                    semanticText = suffix,
                ),
            ),
        )
        val document = MarkdownDocument.of(
            listOf(
                ParagraphBlock(
                    id = BlockId("real-inline-math"),
                    sourceRange = SourceRange(0, sourceLength),
                    content = content,
                ),
            ),
            sourceLength,
        )
        val diff = DocumentDiffer().diff(MarkdownDocument.Empty, document)
        return MarkdownDocumentState(
            sessionId = sessionId,
            revision = 1,
            documentRevision = 1,
            source = " ".repeat(sourceLength),
            document = diff.document,
            diff = diff,
            motionPlan = MotionPlanner().plan(1, diff),
            phase = StreamingSessionPhase.Completed,
        )
    }

    private data class Fixture(
        val latex: String,
        val prefix: String,
        val fontScale: Float,
        val layoutDirection: LayoutDirection,
        val darkTheme: Boolean,
    )

    private class Observer : MarkdownResourceObserver {
        val samples = CopyOnWriteArrayList<InlineMathBaselineDiagnosticSample>()

        override fun onInlineMathBaseline(sample: InlineMathBaselineDiagnosticSample) {
            samples += sample
        }
    }
}

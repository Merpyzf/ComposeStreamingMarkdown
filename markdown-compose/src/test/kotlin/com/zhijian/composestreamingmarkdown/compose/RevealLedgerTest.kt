package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.animation.core.LinearEasing
import com.zhijian.composestreamingmarkdown.core.DocumentDiffer
import com.zhijian.composestreamingmarkdown.core.HeadingBlock
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownSourceMutation
import com.zhijian.composestreamingmarkdown.core.MotionPlanningContext
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import com.zhijian.composestreamingmarkdown.core.MotionIntent
import com.zhijian.composestreamingmarkdown.core.MotionPlan
import com.zhijian.composestreamingmarkdown.core.MotionPlanner
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import com.zhijian.composestreamingmarkdown.core.RevealSegment
import com.zhijian.composestreamingmarkdown.core.SourceRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RevealLedgerTest {
    private val spec = MarkdownMotionSpec()

    @Test
    fun `Swift easing keeps the audited polynomial values`() {
        assertEquals(0f, SwiftParagraphEasing.transform(0f), 0.00001f)
        assertEquals(0.1984375f, SwiftParagraphEasing.transform(0.25f), 0.00001f)
        assertEquals(0.5375f, SwiftParagraphEasing.transform(0.5f), 0.00001f)
        assertEquals(1f, SwiftParagraphEasing.transform(1f), 0.00001f)
    }

    @Test
    fun `overflow Hermite remains monotonic at the accepted tangent bounds`() {
        listOf(0f, 1.5f, 3f).forEach { tangent ->
            val easing = MonotonicHermiteEaseOut(tangent)
            val values = (0..100).map { step -> easing.transform(step / 100f) }

            assertEquals(0f, values.first(), 0.00001f)
            assertEquals(1f, values.last(), 0.00001f)
            values.zipWithNext().forEach { (before, after) ->
                assertTrue("Hermite regressed for tangent $tangent", after >= before)
                assertTrue("Hermite overshot for tangent $tangent", after <= 1f)
            }
        }
    }

    @Test
    fun `new block reveals for five hundred milliseconds`() {
        val ledger = RevealLedger()
        val inserted = transitionState(initialComposeState(), "Hello", revision = 1)
        val id = inserted.document.blocks.single().id

        ledger.apply(inserted, nowMillis = 1_000, motionSpec = spec)

        assertEquals(0f, ledger.frame(id, 5, 1_000).blockAlpha, 0.00001f)
        assertFalse(ledger.frame(id, 5, 1_250).isFullyVisible)
        assertTrue(ledger.frame(id, 5, 1_500).isFullyVisible)
    }

    @Test
    fun `settling a selection region leaves unrelated block motion untouched`() {
        val ledger = RevealLedger()
        val first = transitionState(initialComposeState(), "Hello", revision = 1)
        val firstId = first.document.blocks.single().id
        val secondId = com.zhijian.composestreamingmarkdown.core.BlockId("other")
        val state = first.copy(
            motionPlan = MotionPlan(
                revision = 1,
                intents = listOf(
                    MotionIntent.BlockEnter(
                        blockId = firstId,
                        contentVersion = 0,
                        renderedRange = RenderedRange(0, 5),
                    ),
                    MotionIntent.BlockEnter(
                        blockId = secondId,
                        contentVersion = 0,
                        renderedRange = RenderedRange(0, 5),
                    ),
                ),
            ),
        )
        ledger.apply(state, nowMillis = 0, motionSpec = spec)

        ledger.settle(setOf(firstId))

        assertTrue(ledger.frame(firstId, 5, 0).isFullyVisible)
        assertFalse(ledger.frame(secondId, 5, 0).isFullyVisible)
    }

    @Test
    fun `append never interrupts the original block entrance`() {
        val ledger = RevealLedger()
        val inserted = transitionState(initialComposeState(), "A", revision = 1)
        val firstAppend = transitionState(inserted, "AB", revision = 2)
        val secondAppend = transitionState(firstAppend, "ABC", revision = 3)
        val id = inserted.document.blocks.single().id

        ledger.apply(inserted, nowMillis = 0, motionSpec = spec)
        ledger.apply(firstAppend, nowMillis = 64, motionSpec = spec)
        assertEquals(
            SwiftUIKitEaseInOut.transform(64f / 500f),
            ledger.frame(id, 2, 64).blockAlpha,
            0.00001f,
        )

        ledger.apply(secondAppend, nowMillis = 128, motionSpec = spec)
        assertEquals(
            SwiftUIKitEaseInOut.transform(128f / 500f),
            ledger.frame(id, 3, 128).blockAlpha,
            0.00001f,
        )
        assertEquals(
            SwiftUIKitEaseInOut.transform(0.5f),
            ledger.frame(id, 3, 250).blockAlpha,
            0.00001f,
        )
        assertEquals(1f, ledger.frame(id, 3, 500).blockAlpha, 0.00001f)
    }

    @Test
    fun `reusable draw frame exactly matches the reference frame`() {
        val ledger = RevealLedger()
        val inserted = transitionState(initialComposeState(), "One", revision = 1)
        val appended = transitionState(inserted, "One two words", revision = 2)
        val id = inserted.document.blocks.single().id
        ledger.apply(inserted, nowMillis = 0, motionSpec = spec)
        ledger.apply(appended, nowMillis = 64, motionSpec = spec)
        val reusable = MutableBlockRevealFrame(initialCapacity = 1)

        listOf(64L, 100L, 250L, 500L, 664L).forEach { nowMillis ->
            val expected = ledger.frame(id, appended.source.length, nowMillis)
            val actual = ledger.populateFrame(
                blockId = id,
                textLength = appended.source.length,
                nowMillis = nowMillis,
                destination = reusable,
            )

            assertEquals(expected.blockAlpha, actual.blockAlpha, 0.00001f)
            assertEquals(expected.structureProgress, actual.structureProgress, 0.00001f)
            assertEquals(
                expected.blockAlpha,
                ledger.blockAlphaAt(id, nowMillis),
                0.00001f,
            )
            assertEquals(
                expected.structureProgress,
                ledger.structureProgressAt(id, nowMillis),
                0.00001f,
            )
            assertEquals(expected.ranges.size, actual.rangeCount)
            expected.ranges.forEachIndexed { index, expectedRange ->
                assertEquals(expectedRange.range.start, actual.startAt(index))
                assertEquals(expectedRange.range.endExclusive, actual.endAt(index))
                assertEquals(expectedRange.alpha, actual.alphaAt(index), 0.00001f)
            }
        }
    }

    @Test
    fun `Complete publishes immediately and never extends the existing reveal deadline`() {
        val ledger = RevealLedger()
        val inserted = transitionState(initialComposeState(), "A", revision = 1)
        val appended = transitionState(inserted, "AB", revision = 2)
        val completed = appended.copy(phase = StreamingSessionPhase.Completed)

        ledger.apply(inserted, nowMillis = 0, motionSpec = spec)
        ledger.apply(appended, nowMillis = 600, motionSpec = spec)
        val tailAtComplete = ledger.remainingVisualTailMillis(600)
        assertTrue(tailAtComplete in 500L until 600L)

        ledger.apply(completed, nowMillis = 601, motionSpec = spec)
        assertEquals(tailAtComplete - 1L, ledger.remainingVisualTailMillis(601))
        assertTrue(ledger.hasActiveAnimations(600L + tailAtComplete - 1L))
        assertFalse(ledger.hasActiveAnimations(600L + tailAtComplete))
        assertEquals(0L, ledger.remainingVisualTailMillis(600L + tailAtComplete))
    }

    @Test
    fun `full fidelity stagger remains bounded by duration plus start window`() {
        val fullFidelitySpec = spec.copy(
            performancePolicy = spec.performancePolicy.copy(
                mode = RevealPerformanceMode.FullFidelity,
            ),
        )
        val ledger = RevealLedger()
        val inserted = transitionState(initialComposeState(), "A", revision = 1)
        val appended = transitionState(
            inserted,
            "A one two three four five six seven eight nine ten",
            revision = 2,
        )

        ledger.apply(inserted, nowMillis = 0, motionSpec = fullFidelitySpec)
        ledger.apply(appended, nowMillis = 600, motionSpec = fullFidelitySpec)

        assertTrue(ledger.remainingVisualTailMillis(600) >= 500L)
        assertTrue(ledger.remainingVisualTailMillis(600) < 600L)
        assertFalse(ledger.hasActiveAnimations(1_200))
    }

    @Test
    fun `adaptive overflow preserves alpha continuity and bounds regular append batches`() {
        val ledger = RevealLedger()
        var state = transitionState(initialComposeState(), "A", revision = 1)
        val id = state.document.blocks.single().id
        ledger.apply(state, nowMillis = 0, motionSpec = spec)

        repeat(5) { index ->
            state = transitionState(
                previous = state,
                text = state.source + ('B'.code + index).toChar(),
                revision = index + 2L,
            )
            ledger.apply(state, nowMillis = 600L + index * 16L, motionSpec = spec)
        }
        val firstRange = RenderedRange(1, 2)
        val overflowTime = 680L
        val alphaBefore = ledger.frame(id, state.source.length, overflowTime)
            .ranges.single { it.range == firstRange }
            .alpha

        state = transitionState(
            previous = state,
            text = state.source + "G",
            revision = 7,
        )
        ledger.apply(state, nowMillis = overflowTime, motionSpec = spec)

        val alphaAfter = ledger.frame(id, state.source.length, overflowTime)
            .ranges.single { it.range == firstRange }
            .alpha
        assertEquals(alphaBefore, alphaAfter, 0.00001f)
        assertEquals(5, ledger.activeAppendBatchCount(id, overflowTime))
        assertTrue(
            ledger.frame(id, state.source.length, overflowTime + 40)
                .ranges.single { it.range == firstRange }
                .alpha >= alphaAfter,
        )
        assertTrue(
            ledger.frame(id, state.source.length, overflowTime + 80)
                .ranges.none { it.range == firstRange },
        )
    }

    @Test
    fun `adaptive overflow preserves Swift alpha velocity and completes in eighty milliseconds`() {
        val ledger = RevealLedger()
        var state = transitionState(initialComposeState(), "A", revision = 1)
        val id = state.document.blocks.single().id
        ledger.apply(state, nowMillis = 0, motionSpec = spec)

        repeat(5) { index ->
            state = transitionState(
                previous = state,
                text = state.source + ('B'.code + index).toChar(),
                revision = index + 2L,
            )
            ledger.apply(state, nowMillis = 600L + index * 16L, motionSpec = spec)
        }
        val firstRange = RenderedRange(1, 2)
        val overflowTime = 680L
        val beforeFrame = ledger.frame(id, state.source.length, overflowTime)
        val alphaAtHandoff = beforeFrame.ranges.single { it.range == firstRange }.alpha
        val sourceFraction = (overflowTime - 601L) / 500f
        val sourceVelocity = SwiftParagraphEasing.derivative(sourceFraction) / 500f
        val normalizedTangent = sourceVelocity * 80f / (1f - alphaAtHandoff)

        state = transitionState(
            previous = state,
            text = state.source + "G",
            revision = 7,
        )
        ledger.apply(state, nowMillis = overflowTime, motionSpec = spec)

        val alphaAfterHandoff = ledger.frame(id, state.source.length, overflowTime)
            .ranges.single { it.range == firstRange }
            .alpha
        val alphaOneMillisecondLater = ledger.frame(id, state.source.length, overflowTime + 1)
            .ranges.single { it.range == firstRange }
            .alpha
        val expectedOneMillisecondLater = alphaAfterHandoff +
            (1f - alphaAfterHandoff) *
            MonotonicHermiteEaseOut(normalizedTangent).transform(1f / 80f)

        assertEquals(alphaAtHandoff, alphaAfterHandoff, 0.00001f)
        assertEquals(expectedOneMillisecondLater, alphaOneMillisecondLater, 0.00001f)
        val derivativeStep = 0.0001f
        val sampledInitialTangent =
            MonotonicHermiteEaseOut(normalizedTangent).transform(derivativeStep) / derivativeStep
        assertEquals(normalizedTangent, sampledInitialTangent, 0.001f)
        val alphaHistory = (0L..80L).map { offset ->
            ledger.frame(id, state.source.length, overflowTime + offset)
                .ranges.singleOrNull { it.range == firstRange }
                ?.alpha
                ?: 1f
        }
        alphaHistory.zipWithNext().forEach { (before, after) ->
            assertTrue("Overflow alpha regressed from $before to $after", after >= before)
            assertTrue("Overflow alpha exceeded one: $after", after <= 1f)
        }
        assertTrue(
            ledger.frame(id, state.source.length, overflowTime + 79)
                .ranges.any { it.range == firstRange },
        )
        assertTrue(
            ledger.frame(id, state.source.length, overflowTime + 80)
                .ranges.none { it.range == firstRange },
        )
    }

    @Test
    fun `adaptive overflow keeps the original curve inside the completion budget`() {
        val ledger = RevealLedger()
        var state = transitionState(initialComposeState(), "A", revision = 1)
        val id = state.document.blocks.single().id
        ledger.apply(state, nowMillis = 0, motionSpec = spec)

        repeat(5) { index ->
            state = transitionState(
                previous = state,
                text = state.source + ('B'.code + index).toChar(),
                revision = index + 2L,
            )
            ledger.apply(state, nowMillis = 100L + index * 80L, motionSpec = spec)
        }
        val firstRange = RenderedRange(1, 2)
        val overflowTime = 530L
        val expectedAtForty = ledger.frame(id, state.source.length, overflowTime + 40)
            .ranges.single { it.range == firstRange }
            .alpha

        state = transitionState(
            previous = state,
            text = state.source + "G",
            revision = 7,
        )
        ledger.apply(state, nowMillis = overflowTime, motionSpec = spec)

        assertEquals(5, ledger.activeAppendBatchCount(id, overflowTime))
        assertEquals(
            expectedAtForty,
            ledger.frame(id, state.source.length, overflowTime + 40)
                .ranges.single { it.range == firstRange }
                .alpha,
            0.00001f,
        )
        assertTrue(
            ledger.frame(id, state.source.length, 601)
                .ranges.none { it.range == firstRange },
        )
    }

    @Test
    fun `adaptive overflow falls back to Product easing for a custom append curve`() {
        val customSpec = spec.copy(
            textAppend = spec.textAppend.copy(easing = LinearEasing),
        )
        val ledger = RevealLedger()
        var state = transitionState(initialComposeState(), "A", revision = 1)
        val id = state.document.blocks.single().id
        ledger.apply(state, nowMillis = 0, motionSpec = customSpec)

        repeat(5) { index ->
            state = transitionState(
                previous = state,
                text = state.source + ('B'.code + index).toChar(),
                revision = index + 2L,
            )
            ledger.apply(state, nowMillis = 600L + index * 16L, motionSpec = customSpec)
        }
        val firstRange = RenderedRange(1, 2)
        val overflowTime = 680L
        val alphaAtHandoff = ledger.frame(id, state.source.length, overflowTime)
            .ranges.single { it.range == firstRange }
            .alpha

        state = transitionState(state, state.source + "G", revision = 7)
        ledger.apply(state, nowMillis = overflowTime, motionSpec = customSpec)

        val expectedHalfway = alphaAtHandoff +
            (1f - alphaAtHandoff) * ProductEaseOut.transform(0.5f)
        assertEquals(
            expectedHalfway,
            ledger.frame(id, state.source.length, overflowTime + 40)
                .ranges.single { it.range == firstRange }
                .alpha,
            0.00001f,
        )
    }

    @Test
    fun `full fidelity never compresses concurrent append batches`() {
        val fullFidelitySpec = spec.copy(
            performancePolicy = spec.performancePolicy.copy(
                mode = RevealPerformanceMode.FullFidelity,
            ),
        )
        val ledger = RevealLedger()
        var state = transitionState(initialComposeState(), "A", revision = 1)
        val id = state.document.blocks.single().id
        ledger.apply(state, nowMillis = 0, motionSpec = fullFidelitySpec)

        repeat(6) { index ->
            state = transitionState(
                previous = state,
                text = state.source + ('B'.code + index).toChar(),
                revision = index + 2L,
            )
            ledger.apply(state, nowMillis = 600L + index * 16L, motionSpec = fullFidelitySpec)
        }

        assertEquals(6, ledger.activeAppendBatchCount(id, 680))
        assertEquals(
            SwiftParagraphEasing.transform((720L - 601L) / 500f),
            ledger.frame(id, state.source.length, 720)
                .ranges.single { it.range == RenderedRange(1, 2) }
                .alpha,
            0.00001f,
        )
    }

    @Test
    fun `structure settle publishes a bounded draw-only progress timeline`() {
        val ledger = RevealLedger()
        val previous = transitionState(initialComposeState(), "Title", revision = 1)
        val previousBlock = previous.document.blocks.single()
        val parsed = MarkdownDocument.of(
            blocks = listOf(
                HeadingBlock(
                    id = previousBlock.id,
                    sourceRange = SourceRange(0, 5),
                    level = 1,
                    content = InlineContent.plain("Title"),
                ),
            ),
            sourceLength = 5,
        )
        val diff = DocumentDiffer().diff(previous.document, parsed)
        val replacement = previous.copy(
            revision = 2,
            documentRevision = 2,
            document = diff.document,
            diff = diff,
            motionPlan = MotionPlanner().plan(
                revision = 2,
                diff = diff,
                context = MotionPlanningContext(
                    sourceMutation = MarkdownSourceMutation.Append(SourceRange(4, 5)),
                ),
            ),
        )

        ledger.apply(previous, nowMillis = 0, motionSpec = spec)
        ledger.apply(replacement, nowMillis = 600, motionSpec = spec)

        assertEquals(0f, ledger.frame(previousBlock.id, 5, 600).structureProgress, 0.00001f)
        assertEquals(
            ledger.frame(previousBlock.id, 5, 680).structureProgress,
            ledger.structureProgressAt(previousBlock.id, 680),
            0.00001f,
        )
        assertTrue(ledger.frame(previousBlock.id, 5, 680).structureProgress in 0f..1f)
        assertEquals(1f, ledger.frame(previousBlock.id, 5, 760).structureProgress, 0.00001f)
    }

    @Test
    fun `structure settle does not interrupt an in-flight block entrance`() {
        val ledger = RevealLedger()
        val previous = transitionState(initialComposeState(), "Title", revision = 1)
        val previousBlock = previous.document.blocks.single()
        val parsed = MarkdownDocument.of(
            blocks = listOf(
                HeadingBlock(
                    id = previousBlock.id,
                    sourceRange = SourceRange(0, 7),
                    level = 1,
                    content = InlineContent.plain("Title"),
                ),
            ),
            sourceLength = 7,
        )
        val diff = DocumentDiffer().diff(previous.document, parsed)
        val replacement = previous.copy(
            revision = 2,
            documentRevision = 2,
            document = diff.document,
            diff = diff,
            motionPlan = MotionPlanner().plan(
                revision = 2,
                diff = diff,
                context = MotionPlanningContext(
                    sourceMutation = MarkdownSourceMutation.Append(SourceRange(5, 7)),
                ),
            ),
        )

        ledger.apply(previous, nowMillis = 0, motionSpec = spec)
        ledger.apply(replacement, nowMillis = 100, motionSpec = spec)

        val frame = ledger.frame(previousBlock.id, 5, 100)
        assertEquals(
            SwiftUIKitEaseInOut.transform(100f / 500f),
            frame.blockAlpha,
            0.00001f,
        )
        assertEquals(0f, frame.structureProgress, 0.00001f)
    }

    @Test
    fun `append then structure settle never restarts or darkens block entrance`() {
        val ledger = RevealLedger()
        val inserted = transitionState(initialComposeState(), "T", revision = 1)
        val appended = transitionState(inserted, "Title", revision = 2)
        val block = appended.document.blocks.single()
        val heading = MarkdownDocument.of(
            blocks = listOf(
                HeadingBlock(
                    id = block.id,
                    sourceRange = SourceRange(0, 7),
                    level = 1,
                    content = InlineContent.plain("Title"),
                ),
            ),
            sourceLength = 7,
        )
        val diff = DocumentDiffer().diff(appended.document, heading)
        val replacement = appended.copy(
            revision = 3,
            documentRevision = 3,
            document = diff.document,
            diff = diff,
            motionPlan = MotionPlanner().plan(
                revision = 3,
                diff = diff,
                context = MotionPlanningContext(
                    sourceMutation = MarkdownSourceMutation.Append(SourceRange(5, 7)),
                ),
            ),
        )

        ledger.apply(inserted, nowMillis = 0, motionSpec = spec)
        ledger.apply(appended, nowMillis = 64, motionSpec = spec)
        val beforeRewrite = ledger.frame(block.id, 5, 127)
        ledger.apply(replacement, nowMillis = 128, motionSpec = spec)
        val afterRewrite = ledger.frame(block.id, 5, 128)

        assertTrue(afterRewrite.ranges.isEmpty())
        assertEquals(
            SwiftUIKitEaseInOut.transform(128f / 500f),
            afterRewrite.blockAlpha,
            0.00001f,
        )
        assertTrue(afterRewrite.blockAlpha >= beforeRewrite.blockAlpha)
        assertEquals(0f, afterRewrite.structureProgress, 0.00001f)
        assertTrue(ledger.frame(block.id, 5, 250).blockAlpha >= afterRewrite.blockAlpha)
    }

    @Test
    fun `append keeps old prefix stable and starts every suffix segment inside the window`() {
        val ledger = RevealLedger()
        val inserted = transitionState(initialComposeState(), "Hello", revision = 1)
        val appended = transitionState(inserted, "Hello, brave world!", revision = 2)
        val id = appended.document.blocks.single().id

        ledger.apply(inserted, nowMillis = 0, motionSpec = spec)
        ledger.apply(appended, nowMillis = 600, motionSpec = spec)

        val firstFrame = ledger.frame(id, appended.source.length, 600)
        assertEquals(1f, firstFrame.blockAlpha, 0.00001f)
        assertTrue(firstFrame.ranges.isNotEmpty())
        assertTrue(firstFrame.ranges.all { it.range.start >= "Hello".length })
        assertTrue(ledger.frame(id, appended.source.length, 700).ranges.all { it.alpha > 0f })
        assertTrue(ledger.frame(id, appended.source.length, 1_200).isFullyVisible)
    }

    @Test
    fun `append alpha is monotonic at the formal timeline checkpoints`() {
        val ledger = RevealLedger()
        val inserted = transitionState(initialComposeState(), "Prefix", revision = 1)
        val appended = transitionState(inserted, "Prefix one two three.", revision = 2)
        val id = appended.document.blocks.single().id

        ledger.apply(inserted, nowMillis = 0, motionSpec = spec)
        ledger.apply(appended, nowMillis = 600, motionSpec = spec)

        val initialRanges = ledger.frame(id, appended.source.length, 600).ranges.map { it.range }
        assertTrue(initialRanges.isNotEmpty())
        val alphaHistory = initialRanges.associateWith { mutableListOf<Float>() }
        listOf(600L, 650L, 700L, 850L, 1_100L, 1_200L).forEach { checkpoint ->
            val active = ledger.frame(id, appended.source.length, checkpoint)
                .ranges.associate { it.range to it.alpha }
            initialRanges.forEach { range -> alphaHistory.getValue(range) += active[range] ?: 1f }
        }

        alphaHistory.values.forEach { history ->
            assertEquals(0f, history.first(), 0.00001f)
            history.zipWithNext().forEach { (before, after) ->
                assertTrue("Reveal alpha regressed from $before to $after", after >= before)
            }
            assertEquals(1f, history.last(), 0.00001f)
        }
        assertTrue(ledger.frame(id, appended.source.length, 1_200).isFullyVisible)
    }

    @Test
    fun `continuous revisions retain unfinished ranges and same revision never replays`() {
        val ledger = RevealLedger()
        val first = transitionState(initialComposeState(), "A", revision = 1)
        val second = transitionState(first, "A one", revision = 2)
        val third = transitionState(second, "A one two", revision = 3)
        val id = third.document.blocks.single().id

        ledger.apply(first, nowMillis = 0, motionSpec = spec)
        ledger.apply(second, nowMillis = 600, motionSpec = spec)
        val rangesAfterSecond = ledger.frame(id, second.source.length, 650).ranges.size
        ledger.apply(third, nowMillis = 650, motionSpec = spec)
        val rangesAfterThird = ledger.frame(id, third.source.length, 650).ranges.size
        ledger.apply(third, nowMillis = 700, motionSpec = spec)

        assertTrue(rangesAfterThird > rangesAfterSecond)
        assertEquals(rangesAfterThird, ledger.frame(id, third.source.length, 650).ranges.size)
    }

    @Test
    fun `offscreen time passage completes without replay`() {
        val ledger = RevealLedger()
        val state = transitionState(initialComposeState(), "Hello", revision = 1)
        val id = state.document.blocks.single().id

        ledger.apply(state, nowMillis = 100, motionSpec = spec)
        assertTrue(ledger.frame(id, 5, 10_000).isFullyVisible)
        ledger.apply(state, nowMillis = 10_000, motionSpec = spec)
        assertTrue(ledger.frame(id, 5, 10_000).isFullyVisible)
    }

    @Test
    fun `cancel and zero duration scale settle current and future ranges`() {
        val ledger = RevealLedger()
        val state = transitionState(initialComposeState(), "partial", revision = 1)
        val id = state.document.blocks.single().id
        ledger.apply(state, nowMillis = 0, motionSpec = spec)

        ledger.apply(
            state.copy(phase = StreamingSessionPhase.Cancelled),
            nowMillis = 50,
            motionSpec = spec,
        )
        assertTrue(ledger.frame(id, state.source.length, 50).isFullyVisible)

        val nextLedger = RevealLedger()
        nextLedger.apply(state, nowMillis = 0, motionSpec = spec, motionDurationScale = 0f)
        assertTrue(nextLedger.frame(id, state.source.length, 0).isFullyVisible)
    }

    @Test
    fun `overlapping reveal ranges are rejected instead of composited ambiguously`() {
        val ledger = RevealLedger()
        val inserted = transitionState(initialComposeState(), "Prefix", revision = 1)
        val appended = transitionState(inserted, "Prefix overlap", revision = 2)
        val block = appended.document.blocks.single()
        val invalid = appended.copy(
            motionPlan = MotionPlan(
                revision = 2,
                intents = listOf(
                    MotionIntent.TextAppend(
                        blockId = block.id,
                        contentVersion = block.contentVersion,
                        segments = listOf(
                            RevealSegment(RenderedRange(6, 10), 0, 2),
                            RevealSegment(RenderedRange(9, 14), 1, 2),
                        ),
                    ),
                ),
            ),
        )

        ledger.apply(inserted, nowMillis = 0, motionSpec = spec)
        assertThrows(IllegalArgumentException::class.java) {
            ledger.apply(invalid, nowMillis = 600, motionSpec = spec)
        }
    }

    @Test
    fun `adaptive quality switches only after projected range count exceeds thirty two`() {
        fun stateWithSegments(segmentCount: Int) = run {
            val inserted = transitionState(initialComposeState(), "P", revision = 1)
            val appended = transitionState(
                inserted,
                "P" + "x".repeat(segmentCount),
                revision = 2,
            )
            val block = appended.document.blocks.single()
            inserted to appended.copy(
                motionPlan = MotionPlan(
                    revision = 2,
                    intents = listOf(
                        MotionIntent.TextAppend(
                            blockId = block.id,
                            contentVersion = block.contentVersion,
                            segments = List(segmentCount) { index ->
                                RevealSegment(
                                    renderedRange = RenderedRange(index + 1, index + 2),
                                    sequenceIndex = index,
                                    sequenceSize = segmentCount,
                                )
                            },
                        ),
                    ),
                ),
            )
        }

        val (inserted32, appended32) = stateWithSegments(32)
        val ledger32 = RevealLedger().apply {
            apply(inserted32, nowMillis = 0, motionSpec = spec)
            apply(appended32, nowMillis = 600, motionSpec = spec)
        }
        assertEquals(
            32,
            ledger32.frame(
                appended32.document.blocks.single().id,
                appended32.source.length,
                600,
            ).ranges.size,
        )

        val (inserted33, appended33) = stateWithSegments(33)
        val ledger33 = RevealLedger().apply {
            apply(inserted33, nowMillis = 0, motionSpec = spec)
            apply(appended33, nowMillis = 600, motionSpec = spec)
        }
        assertEquals(
            1,
            ledger33.frame(
                appended33.document.blocks.single().id,
                appended33.source.length,
                600,
            ).ranges.size,
        )
    }

    @Test
    fun `adaptive quality switches exactly at ten thousand and stays downgraded`() {
        val ledger = RevealLedger()
        val inserted = transitionState(
            initialComposeState(),
            "a".repeat(9_986),
            revision = 1,
        )
        val threshold = transitionState(
            inserted,
            inserted.source + " one two three",
            revision = 2,
        )
        val id = threshold.document.blocks.single().id

        ledger.apply(inserted, nowMillis = 0, motionSpec = spec)
        ledger.apply(threshold, nowMillis = 600, motionSpec = spec)
        assertEquals(10_000, threshold.source.length)
        assertEquals(1, ledger.frame(id, threshold.source.length, 600).ranges.size)

        val next = transitionState(threshold, threshold.source + " x y z", revision = 3)
        ledger.apply(next, nowMillis = 650, motionSpec = spec)
        assertEquals(2, ledger.frame(id, next.source.length, 650).ranges.size)
    }

    @Test
    fun `adaptive batch timeline stays bounded across ten and thirty thousand characters`() {
        val ledger = RevealLedger()
        var state = transitionState(
            initialComposeState(),
            "a".repeat(9_986),
            revision = 1,
        )
        ledger.apply(state, nowMillis = 0, motionSpec = spec)

        state = transitionState(state, state.source + " one two three", revision = 2)
        ledger.apply(state, nowMillis = 600, motionSpec = spec)
        repeat(20) { index ->
            state = transitionState(state, state.source + " x", revision = 3L + index)
            ledger.apply(state, nowMillis = 600L + index, motionSpec = spec)
        }
        val id = state.document.blocks.single().id
        assertEquals(5, ledger.activeAppendBatchCount(id, 620))
        assertEquals(5, ledger.frame(id, state.source.length, 700).ranges.size)

        state = transitionState(
            state,
            state.source + "z".repeat(30_000 - state.source.length),
            revision = 23,
        )
        ledger.apply(state, nowMillis = 701, motionSpec = spec)
        assertEquals(30_000, state.source.length)
        assertEquals(5, ledger.activeAppendBatchCount(id, 701))
        assertEquals(5, ledger.frame(id, state.source.length, 781).ranges.size)
    }

    @Test
    fun `lightweight batches the first suffix while full fidelity preserves every segment`() {
        val inserted = transitionState(initialComposeState(), "Prefix", revision = 1)
        val appended = transitionState(
            inserted,
            "Prefix one two three four",
            revision = 2,
        )
        val id = appended.document.blocks.single().id

        val lightweight = RevealLedger().apply {
            val lightweightSpec = spec.copy(
                performancePolicy = RevealPerformancePolicy(
                    mode = RevealPerformanceMode.Lightweight,
                ),
            )
            apply(inserted, nowMillis = 0, motionSpec = lightweightSpec)
            apply(appended, nowMillis = 600, motionSpec = lightweightSpec)
        }
        assertEquals(1, lightweight.frame(id, appended.source.length, 600).ranges.size)

        val fullFidelity = RevealLedger().apply {
            val fullSpec = spec.copy(
                performancePolicy = RevealPerformancePolicy(
                    mode = RevealPerformanceMode.FullFidelity,
                    fullFidelityActiveRangeLimit = 1,
                ),
            )
            apply(inserted, nowMillis = 0, motionSpec = fullSpec)
            apply(appended, nowMillis = 600, motionSpec = fullSpec)
        }
        assertTrue(fullFidelity.frame(id, appended.source.length, 600).ranges.size > 1)
    }

    @Test
    fun `settling animation preserves a block's one way quality downgrade`() {
        val inserted = transitionState(initialComposeState(), "P", revision = 1)
        val downgraded = transitionState(
            inserted,
            "P" + "x".repeat(33),
            revision = 2,
        ).let { state ->
            val block = state.document.blocks.single()
            state.copy(
                motionPlan = MotionPlan(
                    revision = 2,
                    intents = listOf(
                        MotionIntent.TextAppend(
                            blockId = block.id,
                            contentVersion = block.contentVersion,
                            segments = List(33) { index ->
                                RevealSegment(
                                    renderedRange = RenderedRange(index + 1, index + 2),
                                    sequenceIndex = index,
                                    sequenceSize = 33,
                                )
                            },
                        ),
                    ),
                ),
            )
        }
        val ledger = RevealLedger().apply {
            apply(inserted, nowMillis = 0, motionSpec = spec)
            apply(downgraded, nowMillis = 600, motionSpec = spec)
        }
        ledger.settleAll()

        val suffixStart = downgraded.source.length
        val next = transitionState(
            downgraded,
            downgraded.source + "abcd",
            revision = 3,
        ).let { state ->
            val block = state.document.blocks.single()
            state.copy(
                motionPlan = MotionPlan(
                    revision = 3,
                    intents = listOf(
                        MotionIntent.TextAppend(
                            blockId = block.id,
                            contentVersion = block.contentVersion,
                            segments = listOf(
                                RevealSegment(RenderedRange(suffixStart, suffixStart + 2), 0, 2),
                                RevealSegment(RenderedRange(suffixStart + 2, suffixStart + 4), 1, 2),
                            ),
                        ),
                    ),
                ),
            )
        }
        ledger.apply(next, nowMillis = 700, motionSpec = spec)

        assertEquals(
            1,
            ledger.frame(next.document.blocks.single().id, next.source.length, 700).ranges.size,
        )
    }
}

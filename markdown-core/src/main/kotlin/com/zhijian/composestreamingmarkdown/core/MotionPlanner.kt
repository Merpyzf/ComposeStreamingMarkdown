package com.zhijian.composestreamingmarkdown.core

import java.text.BreakIterator
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

sealed interface MotionIntent {
    val blockId: BlockId
    val contentVersion: Long

    data class BlockEnter(
        override val blockId: BlockId,
        override val contentVersion: Long,
        val renderedRange: RenderedRange,
    ) : MotionIntent

    data class TextAppend(
        override val blockId: BlockId,
        override val contentVersion: Long,
        val segments: List<RevealSegment>,
    ) : MotionIntent

    /** Softens a tail block's visual chrome after append-driven structural reinterpretation. */
    data class StructureSettle(
        override val blockId: BlockId,
        override val contentVersion: Long,
        val reason: ReplacementReason,
    ) : MotionIntent
}

/** Transport context needed to distinguish streaming tail reinterpretation from arbitrary edits. */
data class MotionPlanningContext(
    val sourceMutation: MarkdownSourceMutation = MarkdownSourceMutation.Reparse,
    val isComplete: Boolean = false,
)
data class RevealSegment(
    val renderedRange: RenderedRange,
    val sequenceIndex: Int,
    val sequenceSize: Int,
) {
    init {
        require(sequenceSize > 0) { "sequenceSize must be positive" }
        require(sequenceIndex in 0 until sequenceSize) { "sequenceIndex must be in sequence" }
        require(renderedRange.length > 0) { "Reveal segments must not be empty" }
    }
}

data class MotionPlan(
    val revision: Long,
    val intents: List<MotionIntent>,
) {
    companion object {
        fun empty(revision: Long) = MotionPlan(revision, emptyList())
    }
}

/** Produces semantic motion intents without depending on Compose clocks or easing. */
class MotionPlanner(
    private val locale: Locale = Locale.getDefault(),
) {
    fun plan(
        revision: Long,
        diff: DocumentDiff,
        context: MotionPlanningContext = MotionPlanningContext(),
    ): MotionPlan {
        val intents = diff.changes.mapNotNull { change ->
            when (change) {
                is BlockChange.Inserted -> {
                    val textLength = change.current.renderedText.length
                    if (!change.current.supportsBlockEnter) null else MotionIntent.BlockEnter(
                        blockId = change.blockId,
                        contentVersion = change.current.contentVersion,
                        renderedRange = RenderedRange(0, textLength),
                    )
                }

                is BlockChange.AppendedText -> {
                    val ranges = splitLocalizedSegments(
                        text = change.current.renderedText,
                        range = change.appendedRange,
                    )
                    MotionIntent.TextAppend(
                        blockId = change.blockId,
                        contentVersion = change.current.contentVersion,
                        segments = ranges.mapIndexed { index, range ->
                            RevealSegment(range, index, ranges.size)
                        },
                    )
                }

                is BlockChange.Replaced -> change.takeIf {
                    context.allowsStructureSettle() &&
                        it.reason.allowsStructureSettle() &&
                        it.touchesDocumentTail(diff)
                }?.let {
                    MotionIntent.StructureSettle(
                        blockId = it.blockId,
                        contentVersion = it.current.contentVersion,
                        reason = it.reason,
                    )
                }

                is BlockChange.Removed,
                is BlockChange.Unchanged,
                -> null
            }
        }
        return MotionPlan(revision, intents)
    }

    private fun MotionPlanningContext.allowsStructureSettle(): Boolean =
        sourceMutation is MarkdownSourceMutation.Append || isComplete

    private fun ReplacementReason.allowsStructureSettle(): Boolean = when (this) {
        ReplacementReason.DifferentType,
        ReplacementReason.PrefixStructureChanged,
        ReplacementReason.BlockMetadataChanged,
        ReplacementReason.ContainerStructureChanged,
        -> true

        ReplacementReason.Shortened,
        ReplacementReason.NonPrefixText,
        -> false
    }

    private fun BlockChange.Replaced.touchesDocumentTail(diff: DocumentDiff): Boolean {
        val previousTailId = diff.previous.allBlocks().lastOrNull()?.id
        val currentTailId = diff.document.allBlocks().lastOrNull()?.id
        return blockId == previousTailId ||
            blockId == currentTailId ||
            previous.sourceRange.endExclusive >= diff.previous.sourceLength ||
            current.sourceRange.endExclusive >= diff.document.sourceLength
    }

    private fun splitLocalizedSegments(text: String, range: RenderedRange): List<RenderedRange> {
        val iterator = BreakIterator.getWordInstance(locale).apply { setText(text) }
        val words = mutableListOf<RenderedRange>()
        var boundaryStart = iterator.first()
        var boundaryEnd = iterator.next()
        while (boundaryEnd != BreakIterator.DONE) {
            val start = max(range.start, boundaryStart)
            val end = min(range.endExclusive, boundaryEnd)
            if (start < end && containsWordCharacter(text, start, end)) {
                words += RenderedRange(start, end)
            }
            boundaryStart = boundaryEnd
            boundaryEnd = iterator.next()
        }

        if (words.isEmpty()) return listOf(range)

        val segments = mutableListOf<RenderedRange>()
        var cursor = range.start
        words.forEach { word ->
            if (cursor < word.start) segments += RenderedRange(cursor, word.start)
            segments += word
            cursor = word.endExclusive
        }
        if (cursor < range.endExclusive) segments += RenderedRange(cursor, range.endExclusive)
        return segments
    }

    private fun containsWordCharacter(text: String, start: Int, end: Int): Boolean {
        var index = start
        while (index < end) {
            val codePoint = text.codePointAt(index)
            if (Character.isLetterOrDigit(codePoint)) return true
            index += Character.charCount(codePoint)
        }
        return false
    }
}

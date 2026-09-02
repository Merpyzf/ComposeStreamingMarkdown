package com.zhijian.composestreamingmarkdown.core

import java.text.BreakIterator
import java.util.Locale
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionPlannerTest {
    private val differ = DocumentDiffer(Locale.US)
    private val planner = MotionPlanner(Locale.US)

    @Test
    fun `inserted paragraph uses one whole-block intent`() {
        val diff = differ.diff(MarkdownDocument.Empty, paragraphDocument("Hello"))

        val intent = planner.plan(1, diff).intents.single() as MotionIntent.BlockEnter

        assertEquals(RenderedRange(0, 5), intent.renderedRange)
    }

    @Test
    fun `inserted thematic break uses chrome-only block enter intent`() {
        val document = MarkdownDocument.of(
            blocks = listOf(
                ThematicBreakBlock(
                    id = BlockId("break-0"),
                    sourceRange = SourceRange(0, 3),
                ),
            ),
            sourceLength = 3,
        )
        val diff = differ.diff(MarkdownDocument.Empty, document)

        val intent = planner.plan(1, diff).intents.single() as MotionIntent.BlockEnter

        assertEquals(RenderedRange(0, 0), intent.renderedRange)
    }

    @Test
    fun `appended suffix preserves words punctuation and whitespace as ordered segments`() {
        val previous = paragraphDocument("Hello")
        val current = paragraphDocument("Hello, brave world!")
        val diff = differ.diff(previous, current)

        val intent = planner.plan(2, diff).intents.single() as MotionIntent.TextAppend

        assertEquals(5, intent.segments.first().renderedRange.start)
        assertEquals(current.blocks.single().renderedText.length, intent.segments.last().renderedRange.endExclusive)
        assertTrue(intent.segments.size > 1)
        assertEquals(
            RenderedRange(5, current.blocks.single().renderedText.length),
            RenderedRange(
                intent.segments.first().renderedRange.start,
                intent.segments.last().renderedRange.endExclusive,
            ),
        )
        intent.segments.zipWithNext().forEach { (left, right) ->
            assertEquals(left.renderedRange.endExclusive, right.renderedRange.start)
        }
        intent.segments.forEachIndexed { index, segment ->
            assertEquals(index, segment.sequenceIndex)
            assertEquals(intent.segments.size, segment.sequenceSize)
        }
    }

    @Test
    fun `replacement has no reveal intent`() {
        val diff = differ.diff(paragraphDocument("before"), paragraphDocument("after!!"))

        assertTrue(planner.plan(2, diff).intents.isEmpty())
    }

    @Test
    fun `appending a list item enters only the new text leaf without structure settle`() {
        fun document(itemCount: Int): MarkdownDocument {
            val items = (0 until itemCount).map { index ->
                val text = "item $index"
                val paragraph = ParagraphBlock(
                    id = BlockId("list/item/$index/text"),
                    sourceRange = SourceRange(index * 16 + 2, index * 16 + 2 + text.length),
                    content = InlineContent.plain(text, index * 16 + 2),
                )
                ListItemBlock(
                    id = BlockId("list/item/$index"),
                    sourceRange = SourceRange(index * 16, index * 16 + 2 + text.length),
                    sourceMarker = "-",
                    childBlocks = persistentListOf(paragraph),
                )
            }
            return MarkdownDocument.of(
                listOf(
                    ListBlock(
                        id = BlockId("list"),
                        sourceRange = SourceRange(0, itemCount * 16),
                        listKind = MarkdownListKind.Unordered,
                        items = items.toPersistentList(),
                    ),
                ),
                sourceLength = itemCount * 16,
            )
        }
        val previous = differ.diff(MarkdownDocument.Empty, document(1)).document
        val diff = differ.diff(previous, document(2))

        val plan = planner.plan(
            revision = 2,
            diff = diff,
            context = MotionPlanningContext(
                sourceMutation = MarkdownSourceMutation.Append(SourceRange(16, 32)),
            ),
        )

        assertEquals(1, plan.intents.size)
        assertEquals(BlockId("list/item/1/text"), plan.intents.single().blockId)
        assertTrue(plan.intents.single() is MotionIntent.BlockEnter)
        assertTrue(plan.intents.none { it is MotionIntent.StructureSettle })
    }

    @Test
    fun `append-driven tail type reinterpretation emits structure settle`() {
        val previous = paragraphDocument("Title")
        val current = MarkdownDocument.of(
            blocks = listOf(
                HeadingBlock(
                    id = previous.blocks.single().id,
                    sourceRange = SourceRange(0, 7),
                    level = 1,
                    content = InlineContent.plain("Title"),
                ),
            ),
            sourceLength = 7,
        )
        val diff = differ.diff(previous, current)

        val intent = planner.plan(
            revision = 2,
            diff = diff,
            context = MotionPlanningContext(
                sourceMutation = MarkdownSourceMutation.Append(SourceRange(5, 7)),
            ),
        ).intents.single() as MotionIntent.StructureSettle

        assertEquals(ReplacementReason.DifferentType, intent.reason)
        assertEquals(current.blocks.single().id, intent.blockId)
    }

    @Test
    fun `snapshot replacement never emits structure settle`() {
        val previous = paragraphDocument("Title")
        val current = MarkdownDocument.of(
            blocks = listOf(
                HeadingBlock(
                    id = previous.blocks.single().id,
                    sourceRange = SourceRange(0, 7),
                    level = 1,
                    content = InlineContent.plain("Title"),
                ),
            ),
            sourceLength = 7,
        )
        val diff = differ.diff(previous, current)

        val plan = planner.plan(
            revision = 2,
            diff = diff,
            context = MotionPlanningContext(sourceMutation = MarkdownSourceMutation.Replace),
        )

        assertTrue(plan.intents.isEmpty())
    }

    @Test
    fun `append-driven reinterpretation outside the document tail never settles`() {
        val previous = MarkdownDocument.of(
            blocks = listOf(
                ParagraphBlock(
                    id = BlockId("first"),
                    sourceRange = SourceRange(0, 5),
                    content = InlineContent.plain("Title"),
                ),
                ParagraphBlock(
                    id = BlockId("tail"),
                    sourceRange = SourceRange(7, 11),
                    content = InlineContent.plain("Tail"),
                ),
            ),
            sourceLength = 11,
        )
        val current = MarkdownDocument.of(
            blocks = listOf(
                HeadingBlock(
                    id = BlockId("first"),
                    sourceRange = SourceRange(0, 5),
                    level = 1,
                    content = InlineContent.plain("Title"),
                ),
                previous.blocks.last(),
            ),
            sourceLength = 12,
        )
        val diff = differ.diff(previous, current)

        val plan = planner.plan(
            revision = 2,
            diff = diff,
            context = MotionPlanningContext(
                sourceMutation = MarkdownSourceMutation.Append(SourceRange(11, 12)),
            ),
        )

        assertTrue(plan.intents.isEmpty())
    }

    @Test
    fun `complete can settle canonical tail reinterpretation`() {
        val previous = paragraphDocument("Title")
        val current = MarkdownDocument.of(
            blocks = listOf(
                HeadingBlock(
                    id = previous.blocks.single().id,
                    sourceRange = SourceRange(0, 5),
                    level = 1,
                    content = InlineContent.plain("Title"),
                ),
            ),
            sourceLength = 5,
        )
        val diff = differ.diff(previous, current)

        val intent = planner.plan(
            revision = 2,
            diff = diff,
            context = MotionPlanningContext(
                sourceMutation = MarkdownSourceMutation.Reparse,
                isComplete = true,
            ),
        ).intents.single()

        assertTrue(intent is MotionIntent.StructureSettle)
    }

    @Test
    fun `localized segments preserve UTF-16 grapheme boundaries across CJK emoji combining and RTL`() {
        val prefix = "Prefix "
        val text = prefix + "中文 👍🏽 e\u0301 مرحبا"
        val diff = differ.diff(paragraphDocument(prefix), paragraphDocument(text))

        val intent = planner.plan(2, diff).intents.single() as MotionIntent.TextAppend
        val characterIterator = BreakIterator.getCharacterInstance(Locale.US).apply { setText(text) }

        assertEquals(prefix.length, intent.segments.first().renderedRange.start)
        assertEquals(text.length, intent.segments.last().renderedRange.endExclusive)
        intent.segments.forEach { segment ->
            assertTrue(characterIterator.isBoundary(segment.renderedRange.start))
            assertTrue(characterIterator.isBoundary(segment.renderedRange.endExclusive))
            assertTrue(
                !splitsSurrogatePair(text, segment.renderedRange.start) &&
                    !splitsSurrogatePair(text, segment.renderedRange.endExclusive),
            )
        }
    }

    private fun splitsSurrogatePair(text: String, offset: Int): Boolean =
        offset in 1 until text.length &&
            text[offset].isLowSurrogate() &&
            text[offset - 1].isHighSurrogate()
}

package com.zhijian.composestreamingmarkdown.parser.commonmark

import com.zhijian.composestreamingmarkdown.core.BlockQuoteBlock
import com.zhijian.composestreamingmarkdown.core.CodeBlock
import com.zhijian.composestreamingmarkdown.core.DocumentDiffer
import com.zhijian.composestreamingmarkdown.core.HeadingBlock
import com.zhijian.composestreamingmarkdown.core.InlineTextBlock
import com.zhijian.composestreamingmarkdown.core.InlineKind
import com.zhijian.composestreamingmarkdown.core.ImageBlock
import com.zhijian.composestreamingmarkdown.core.ListBlock
import com.zhijian.composestreamingmarkdown.core.MathBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownParseLimits
import com.zhijian.composestreamingmarkdown.core.MarkdownParseFinalization
import com.zhijian.composestreamingmarkdown.core.MarkdownParseRequest
import com.zhijian.composestreamingmarkdown.core.MarkdownParserFactory
import com.zhijian.composestreamingmarkdown.core.MarkdownSourceMutation
import com.zhijian.composestreamingmarkdown.core.StreamingMarkdownSafetyPolicy
import com.zhijian.composestreamingmarkdown.core.MotionIntent
import com.zhijian.composestreamingmarkdown.core.MotionPlanner
import com.zhijian.composestreamingmarkdown.core.MotionPlanningContext
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.ParseConfidence
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.TaskListState
import com.zhijian.composestreamingmarkdown.core.TableBlock
import com.zhijian.composestreamingmarkdown.core.ThematicBreakBlock
import com.zhijian.composestreamingmarkdown.core.UnsupportedBlock
import com.zhijian.composestreamingmarkdown.parser.JetBrainsMarkdownParserFactory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CommonMarkMarkdownParserTest {
    @Test
    fun `canonical fallback converts the supported block and inline set`() = runTest {
        val source = """
            # Heading *em* **strong** ~~strike~~ `code` [link](https://example.com)

            - [x] first
              - nested
            3. ordered

            > quoted **text**

            ---

            ```kotlin
            val answer = 42
            ```
        """.trimIndent()
        val document = parse(source)

        val heading = document.blocks[0] as HeadingBlock
        assertEquals("Heading em strong strike code link", heading.renderedText)
        assertTrue(heading.content.nodes.any { it.styles.isEmphasis && it.text == "em" })
        assertTrue(heading.content.nodes.any { it.styles.isStrong && it.text == "strong" })
        assertTrue(heading.content.nodes.any { it.styles.isStrikethrough && it.text == "strike" })
        assertTrue(heading.content.nodes.any { it.kind == InlineKind.Code && it.text == "code" })
        assertTrue(heading.content.nodes.any { it.styles.link?.destination == "https://example.com" })

        val unordered = document.blocks[1] as ListBlock
        assertEquals(TaskListState.Checked, unordered.items.single().taskState)
        assertEquals("-", unordered.items.single().sourceMarker)
        assertTrue(unordered.items.single().childBlocks[1] is ListBlock)
        val ordered = document.blocks[2] as ListBlock
        assertEquals("3.", ordered.items.single().sourceMarker)
        assertTrue(document.blocks[3] is BlockQuoteBlock)
        assertTrue(document.blocks[4] is ThematicBreakBlock)
        val code = document.blocks[5] as CodeBlock
        assertEquals("kotlin", code.language)
        assertEquals("val answer = 42", code.code)
        assertEquals(source.length, document.sourceLength)
    }

    @Test
    fun `oversized code and link nodes fall back without discarding sibling blocks`() = runTest {
        val source = "```\n12345\n```\n\n[link](12345)\n\nkept"
        val document = CommonMarkMarkdownParserFactory().createSession().use { parser ->
            parser.parse(
                request(
                    source = source,
                    complete = true,
                    safetyPolicy = StreamingMarkdownSafetyPolicy(
                        maxCodeBlockUtf16Units = 4,
                        maxLinkDestinationUtf16Units = 4,
                    ),
                ),
            )
        }

        val codeFallback = document.blocks[0] as UnsupportedBlock
        val linkFallback = document.blocks[1] as UnsupportedBlock
        assertEquals("```\n12345\n```", codeFallback.fallbackText)
        assertEquals("[link](12345)", linkFallback.fallbackText)
        assertEquals("kept", document.blocks[2].renderedText)
    }

    @Test
    fun `hostile container depth is rejected before commonmark parsing`() = runTest {
        val source = "> > > leaf"
        val document = CommonMarkMarkdownParserFactory().createSession().use { parser ->
            parser.parse(
                request(
                    source = source,
                    complete = true,
                    safetyPolicy = StreamingMarkdownSafetyPolicy(maxContainerDepth = 2),
                ),
            )
        }

        val fallback = document.blocks.single() as UnsupportedBlock
        assertEquals(source, fallback.fallbackText)
        assertEquals("safety_containerdepth", fallback.syntaxName)
    }

    @Test
    fun `every request is canonical while IDs stay stable across append`() = runTest {
        val parser = CommonMarkMarkdownParserFactory().createSession()
        val first = parser.parse(request("plain"))
        val second = parser.parse(
            request(
                source = "plain append",
                revision = 2,
                mutation = MarkdownSourceMutation.Append(SourceRange(5, 12)),
            ),
        )

        assertEquals(first.blocks.single().id, second.blocks.single().id)
        assertEquals(ParseConfidence.Canonical, second.blocks.single().confidence)
        assertEquals("plain append", second.blocks.single().renderedText)
        parser.close()
    }

    @Test
    fun `stable prefix block instance is reused across full parse requests`() = runTest {
        val parser = CommonMarkMarkdownParserFactory().createSession()
        val firstSource = "Stable paragraph\n\nTail"
        val first = parser.parse(request(firstSource))
        val secondSource = "$firstSource appended"
        val second = parser.parse(
            request(
                source = secondSource,
                revision = 2,
                mutation = MarkdownSourceMutation.Append(
                    SourceRange(firstSource.length, secondSource.length),
                ),
            ),
        )

        assertSame(first.blocks.first(), second.blocks.first())
        assertEquals("Tail appended", second.blocks.last().renderedText)
        parser.close()
    }

    @Test
    fun `streaming tail infers one emphasis layer and complete restores literal markers`() = runTest {
        val parser = CommonMarkMarkdownParserFactory().createSession()
        val source = "Answer: **still streaming"
        val streaming = parser.parse(request(source))
        val streamingParagraph = streaming.blocks.single() as ParagraphBlock

        assertEquals("Answer: still streaming", streamingParagraph.renderedText)
        assertEquals(ParseConfidence.SpeculativeTail, streamingParagraph.confidence)
        assertTrue(streamingParagraph.content.nodes.any {
            it.styles.isStrong && it.text == "still streaming"
        })

        val completed = parser.parse(
            request(
                source = source,
                revision = 2,
                mutation = MarkdownSourceMutation.Reparse,
                complete = true,
            ),
        ).blocks.single() as ParagraphBlock
        assertEquals("Answer: **still streaming", completed.renderedText)
        assertEquals(ParseConfidence.Canonical, completed.confidence)
        parser.close()
    }

    @Test
    fun `soft hard breaks and html preserve readable content while image is typed`() = runTest {
        val source = "soft\nnext  \nhard\\\nlast"
        val paragraph = parse(source).blocks.single() as ParagraphBlock
        assertEquals("soft\nnext\nhard\nlast", paragraph.renderedText)
        assertEquals(1, paragraph.content.nodes.count { it.kind == InlineKind.SoftBreak })
        assertEquals(2, paragraph.content.nodes.count { it.kind == InlineKind.HardBreak })

        val fallbacks = parse("<section>html</section>\n\n![alt](image.png)")
        assertTrue(fallbacks.blocks.first() is UnsupportedBlock)
        val image = fallbacks.blocks.last() as ImageBlock
        assertEquals("image.png", image.image.destination)
        assertEquals("alt", image.semanticText)
    }

    @Test
    fun `tables images and math produce the same typed model`() = runTest {
        val source = """
            | A | B |
            |:--|--:|
            | 1 | 2 |

            Inline ${'$'}x^2${'$'} value.

            ${'$'}${'$'}
            y = mx + b
            ${'$'}${'$'}
        """.trimIndent()

        val document = parse(source)

        val table = document.blocks[0] as TableBlock
        assertEquals(2, table.columnCount)
        assertEquals(2, table.rows.size)
        assertEquals(listOf("A", "B"), table.rows.first().cells.map { it.renderedText })
        val paragraph = document.blocks[1] as ParagraphBlock
        assertEquals("Inline \uFFFC value.", paragraph.renderedText)
        assertEquals("Inline x^2 value.", paragraph.semanticText)
        val math = document.blocks[2] as MathBlock
        assertEquals("y = mx + b", math.latex)
    }

    @Test
    fun `complete separator row publishes the canonical table in the same revision`() = runTest {
        val parser = CommonMarkMarkdownParserFactory().createSession()
        val prefix = "| A | B |\n"
        val raw = parser.parse(request(prefix))
        val canonicalSource = "${prefix}|---|---|"
        val canonical = parser.parse(
            request(
                source = canonicalSource,
                revision = 2,
                mutation = MarkdownSourceMutation.Append(
                    SourceRange(prefix.length, canonicalSource.length),
                ),
            ),
        )

        assertTrue(raw.blocks.single() is ParagraphBlock)
        assertTrue(canonical.blocks.single() is TableBlock)
        assertEquals(raw.blocks.single().id, canonical.blocks.single().id)
        parser.close()
    }

    @Test
    fun `committed table stays typed while an appended body row is incomplete`() = runTest {
        val parser = CommonMarkMarkdownParserFactory().createSession()
        var source = "| A | B |\n|---|---|"
        val committed = parser.parse(request(source)).blocks.single() as TableBlock
        val header = committed.rows.single()

        listOf("\n|", " one", " | tw", "o |").forEachIndexed { index, suffix ->
            val previousLength = source.length
            source += suffix
            val streaming = parser.parse(
                request(
                    source = source,
                    revision = index + 2L,
                    mutation = MarkdownSourceMutation.Append(
                        SourceRange(previousLength, source.length),
                    ),
                ),
            )
            val table = streaming.blocks.single() as TableBlock
            assertEquals(1, table.rows.size)
            assertSame(header, table.rows.single())
            assertTrue("one" !in table.semanticText)
        }

        val previousLength = source.length
        source += "\n"
        val completedRow = parser.parse(
            request(
                source = source,
                revision = 6,
                mutation = MarkdownSourceMutation.Append(
                    SourceRange(previousLength, source.length),
                ),
            ),
        ).blocks.single() as TableBlock

        assertEquals(2, completedRow.rows.size)
        assertSame(header, completedRow.rows.first())
        assertEquals(listOf("one", "two"), completedRow.rows.last().cells.map { it.renderedText })
        parser.close()
    }

    @Test
    fun `strict prefix snapshots preserve committed table and terminal requests flush final row`() = runTest {
        listOf(
            MarkdownParseFinalization.Complete,
            MarkdownParseFinalization.Cancel,
        ).forEach { finalization ->
            val parser = CommonMarkMarkdownParserFactory().createSession()
            val committedSource = "| A | B |\n|---|---|"
            parser.parse(request(committedSource))
            val partialSource = "$committedSource\n| 一 | مرحبا"
            val partial = parser.parse(
                request(
                    source = partialSource,
                    revision = 2,
                    mutation = MarkdownSourceMutation.Replace,
                ),
            ).blocks.single() as TableBlock

            assertEquals(1, partial.rows.size)

            val finalSource = "$partialSource |"
            val finalized = parser.parse(
                request(
                    source = finalSource,
                    revision = 3,
                    mutation = MarkdownSourceMutation.Replace,
                    finalization = finalization,
                ),
            ).blocks.single() as TableBlock

            assertEquals(2, finalized.rows.size)
            assertEquals(listOf("一", "مرحبا"), finalized.rows.last().cells.map { it.renderedText })
            parser.close()
        }
    }

    @Test
    fun `both parsers keep committed tables monotonic across the chunk matrix`() = runTest {
        val source = """
            Intro

            | 能力 | 示例 | 说明 |
            |---|---|---|
            | 表格 | `a\|b` | 中文 |
            | 转义 | a\|b | مرحبا |

            Following
        """.trimIndent()
        val factories: List<MarkdownParserFactory> = listOf(
            JetBrainsMarkdownParserFactory(),
            CommonMarkMarkdownParserFactory(),
        )

        factories.forEach { factory ->
            listOf(1, 3, 16, 48).forEach { chunkSize ->
                val parser = factory.createSession()
                var previousLength = 0
                var revision = 0L
                var tableId: com.zhijian.composestreamingmarkdown.core.BlockId? = null
                var maximumVisibleRows = 0
                source.chunked(chunkSize).forEach { chunk ->
                    val nextLength = previousLength + chunk.length
                    revision += 1
                    val document = parser.parse(
                        request(
                            source = source.substring(0, nextLength),
                            revision = revision,
                            mutation = if (previousLength == 0) {
                                MarkdownSourceMutation.Initial
                            } else {
                                MarkdownSourceMutation.Append(
                                    SourceRange(previousLength, nextLength),
                                )
                            },
                        ),
                    )
                    document.allBlocks().filterIsInstance<TableBlock>().lastOrNull()?.let { table ->
                        if (tableId == null) tableId = table.id
                        assertTrue(table.rows.size >= maximumVisibleRows)
                        maximumVisibleRows = table.rows.size
                    }
                    tableId?.let { committedId ->
                        assertTrue(
                            document.allBlocks().first { it.id == committedId } is TableBlock,
                        )
                    }
                    previousLength = nextLength
                }

                val completed = parser.parse(
                    request(
                        source = source,
                        revision = revision + 1,
                        mutation = MarkdownSourceMutation.Reparse,
                        finalization = MarkdownParseFinalization.Complete,
                    ),
                )
                parser.close()
                val canonical = factory.createSession().use { fresh ->
                    fresh.parse(
                        request(
                            source = source,
                            finalization = MarkdownParseFinalization.Complete,
                        ),
                    )
                }

                assertEquals(canonical, completed)
                val table = completed.allBlocks().filterIsInstance<TableBlock>().single()
                assertEquals(3, table.rows.size)
                assertEquals("a|b", table.rows[1].cells[1].semanticText)
            }
        }
    }

    @Test
    fun `both parsers stabilize nested and consecutive tables with permissive row shapes`() =
        runTest {
            val source = """
                > | Quoted | Value |
                > |---|---|
                > | code | `a\|b` |
                > | empty |  |

                | Plain | Value |
                |---|---|
                | no trailing pipe | accepted
                | escaped | a\|b |

                Done
            """.trimIndent()
            val factories: List<MarkdownParserFactory> = listOf(
                JetBrainsMarkdownParserFactory(),
                CommonMarkMarkdownParserFactory(),
            )

            factories.forEach { factory ->
                val parser = factory.createSession()
                var accumulated = ""
                var revision = 0L
                val committedIds = linkedSetOf<com.zhijian.composestreamingmarkdown.core.BlockId>()
                val maximumRows = mutableMapOf<com.zhijian.composestreamingmarkdown.core.BlockId, Int>()

                source.forEach { character ->
                    val previousLength = accumulated.length
                    accumulated += character
                    revision += 1
                    val document = parser.parse(
                        request(
                            source = accumulated,
                            revision = revision,
                            mutation = if (previousLength == 0) {
                                MarkdownSourceMutation.Initial
                            } else {
                                MarkdownSourceMutation.Append(
                                    SourceRange(previousLength, accumulated.length),
                                )
                            },
                        ),
                    )
                    val currentTables = document.allBlocks().filterIsInstance<TableBlock>().toList()
                    currentTables.forEach { table ->
                        committedIds += table.id
                        val oldMaximum = maximumRows[table.id] ?: 0
                        assertTrue(table.rows.size >= oldMaximum)
                        maximumRows[table.id] = table.rows.size
                    }
                    committedIds.forEach { id ->
                        val anchored = document.allBlocks().firstOrNull { it.id == id }
                        if (anchored != null) assertTrue(anchored is TableBlock)
                    }
                }

                val completed = parser.parse(
                    request(
                        source = source,
                        revision = revision + 1,
                        mutation = MarkdownSourceMutation.Reparse,
                        finalization = MarkdownParseFinalization.Complete,
                    ),
                )
                parser.close()

                val tables = completed.allBlocks().filterIsInstance<TableBlock>().toList()
                assertEquals(2, tables.size)
                assertEquals(listOf(3, 3), tables.map { it.rows.size })
                assertEquals("a|b", tables.first().rows[1].cells[1].semanticText)
                assertEquals("", tables.first().rows[2].cells[1].semanticText)
                assertEquals("accepted", tables.last().rows[1].cells[1].semanticText)
                assertEquals("a|b", tables.last().rows[2].cells[1].semanticText)
                assertEquals("Done", completed.blocks.last().semanticText)
            }
        }

    @Test
    fun `table structure settles once and historical cells never reenter`() = runTest {
        listOf<MarkdownParserFactory>(
            JetBrainsMarkdownParserFactory(),
            CommonMarkMarkdownParserFactory(),
        ).forEach { factory ->
            val source = "| A | B |\n|---|---|\n| one | two |\n| three | four |\n"
            val parser = factory.createSession()
            val differ = DocumentDiffer()
            val planner = MotionPlanner()
            var previous = com.zhijian.composestreamingmarkdown.core.MarkdownDocument.Empty
            var previousLength = 0
            var revision = 0L
            var tableId: com.zhijian.composestreamingmarkdown.core.BlockId? = null
            val seenCellIds = mutableSetOf<com.zhijian.composestreamingmarkdown.core.BlockId>()
            var tableStructureSettles = 0

            source.forEach { character ->
                val currentSource = source.substring(0, previousLength) + character
                revision += 1
                val parsed = parser.parse(
                    request(
                        source = currentSource,
                        revision = revision,
                        mutation = if (previousLength == 0) {
                            MarkdownSourceMutation.Initial
                        } else {
                            MarkdownSourceMutation.Append(
                                SourceRange(previousLength, currentSource.length),
                            )
                        },
                    ),
                )
                val diff = differ.diff(previous, parsed)
                val motion = planner.plan(
                    revision = revision,
                    diff = diff,
                    context = MotionPlanningContext(
                        sourceMutation = if (previousLength == 0) {
                            MarkdownSourceMutation.Initial
                        } else {
                            MarkdownSourceMutation.Append(
                                SourceRange(previousLength, currentSource.length),
                            )
                        },
                    ),
                )
                parsed.allBlocks().filterIsInstance<TableBlock>().singleOrNull()?.let { table ->
                    if (tableId == null) tableId = table.id
                    tableStructureSettles += motion.intents.count { intent ->
                        intent is MotionIntent.StructureSettle && intent.blockId == tableId
                    }
                    val reentered = motion.intents.filterIsInstance<MotionIntent.BlockEnter>()
                        .map(MotionIntent.BlockEnter::blockId)
                        .filter { it in seenCellIds }
                    assertTrue(reentered.isEmpty())
                    seenCellIds += table.rows.flatMap { row -> row.cells.map { it.id } }
                }
                previous = diff.document
                previousLength = currentSource.length
            }
            parser.close()

            assertEquals(1, tableStructureSettles)
            assertTrue(seenCellIds.isNotEmpty())
        }
    }

    @Test
    fun `oversized tables and math preserve their complete source as fallback`() = runTest {
        val tableSource = "| A | B |\n|---|---|\n| 1 | 2 |"
        val table = CommonMarkMarkdownParserFactory(
            limits = MarkdownParseLimits(maxTableCells = 3),
        ).createSession().use { parser ->
            parser.parse(request(tableSource, complete = true))
        }
        val tableFallback = table.blocks.single() as UnsupportedBlock
        assertEquals(tableSource, tableFallback.renderedText)

        val mathSource = "${'$'}${'$'}abcdef${'$'}${'$'}"
        val math = CommonMarkMarkdownParserFactory(
            limits = MarkdownParseLimits(maxMathExpressionLength = 3),
        ).createSession().use { parser ->
            parser.parse(request(mathSource, complete = true))
        }
        val mathFallback = math.blocks.single() as UnsupportedBlock
        assertEquals(mathSource, mathFallback.renderedText)
    }

    @Test
    fun `character streaming long tail content converges with a fresh complete parse`() = runTest {
        val source = """
            | A | B |
            |---|---:|
            | one | ${'$'}x^2${'$'} |

            ![diagram](https://images.example.com/a.png)

            ${'$'}${'$'}y = mx + b${'$'}${'$'}
        """.trimIndent()
        val parser = CommonMarkMarkdownParserFactory().createSession()
        var streamed = com.zhijian.composestreamingmarkdown.core.MarkdownDocument.Empty
        source.indices.forEach { index ->
            val end = index + 1
            streamed = parser.parse(
                request(
                    source = source.substring(0, end),
                    revision = end.toLong(),
                    mutation = if (index == 0) {
                        MarkdownSourceMutation.Initial
                    } else {
                        MarkdownSourceMutation.Append(SourceRange(index, end))
                    },
                ),
            )
        }
        val completed = parser.parse(
            request(
                source = source,
                revision = source.length + 1L,
                mutation = MarkdownSourceMutation.Reparse,
                complete = true,
            ),
        )
        parser.close()

        val canonical = parse(source)
        assertEquals(canonical, completed)
        assertEquals(source.length, streamed.sourceLength)
    }

    @Test
    fun `mixed image keeps order and exposes readable alt fallback`() = runTest {
        val paragraph = parse("before ![diagram](image.png) after")
            .blocks.single() as ParagraphBlock

        assertEquals("before diagram after", paragraph.renderedText)
    }

    @Test
    fun `empty link target and language-less fence remain readable`() = runTest {
        val document = parse("[label]()\n\n```\nplain\n```")
        val paragraph = document.blocks.first() as ParagraphBlock
        val code = document.blocks.last() as CodeBlock

        assertEquals("label", paragraph.renderedText)
        assertTrue(paragraph.content.nodes.none { it.styles.link != null })
        assertEquals(null, code.language)
        assertEquals("plain", code.code)
    }

    @Test
    fun `fifty thousand plain characters parse without losing source`() = runTest {
        val sentence = "Streaming Markdown keeps stable blocks readable. "
        val source = buildString(50_100) {
            while (length < 50_000) append(sentence)
        }.take(50_000)

        val document = parse(source)

        assertEquals(source, document.blocks.single().renderedText)
        assertEquals(source.length, document.sourceLength)
    }

    @Test
    fun `canonical supported semantics align with the primary parser`() = runTest {
        val source = """
            ## Heading *em* **strong** ~~strike~~ `code` [link](https://example.com)

            soft
            hard\
            end

            - [x] first
              - nested
            3. ordered

            > quoted **text**

            ---

            ```kotlin
            val answer = 42
            ```
        """.trimIndent()
        val commonMark = parse(source)
        val jetBrains = JetBrainsMarkdownParserFactory().createSession().use { parser ->
            parser.parse(request(source, complete = true))
        }

        assertEquals(
            jetBrains.blocks.flatMap(::semanticSignature),
            commonMark.blocks.flatMap(::semanticSignature),
        )
    }

    private suspend fun parse(source: String) =
        CommonMarkMarkdownParserFactory().createSession().use { parser ->
            parser.parse(request(source, complete = true))
        }

    private fun request(
        source: String,
        revision: Long = 1,
        mutation: MarkdownSourceMutation = MarkdownSourceMutation.Initial,
        complete: Boolean = false,
        finalization: MarkdownParseFinalization = MarkdownParseFinalization.None,
        safetyPolicy: StreamingMarkdownSafetyPolicy = StreamingMarkdownSafetyPolicy(),
    ) = MarkdownParseRequest(
        sessionId = "commonmark-test",
        revision = revision,
        source = source,
        mutation = mutation,
        finalization = if (complete) {
            MarkdownParseFinalization.Complete
        } else {
            finalization
        },
        safetyPolicy = safetyPolicy,
    )

    private fun semanticSignature(block: com.zhijian.composestreamingmarkdown.core.MarkdownBlock): List<String> {
        val attributes = when (block) {
            is HeadingBlock -> "level=${block.level}"
            is ListBlock -> "kind=${block.listKind};start=${block.startNumber}"
            is com.zhijian.composestreamingmarkdown.core.ListItemBlock ->
                "task=${block.taskState}"
            is CodeBlock -> "language=${block.language};fenced=${block.isFenced}"
            else -> ""
        }
        val inline = (block as? InlineTextBlock)?.content?.nodes
            ?.joinToString(separator = "|") { node ->
                "${node.kind}:${node.styles.isStrong}:${node.styles.isEmphasis}:" +
                    "${node.styles.isStrikethrough}:${node.styles.isCode}:" +
                    "${node.styles.link?.destination}:${node.text}"
            }
            .orEmpty()
        return listOf("${block.type.value}:${block.renderedText}:$attributes:$inline") +
            block.childBlocks.flatMap(::semanticSignature)
    }
}

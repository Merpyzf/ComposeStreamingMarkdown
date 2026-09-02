package com.zhijian.composestreamingmarkdown.parser

import com.zhijian.composestreamingmarkdown.core.BlockQuoteBlock
import com.zhijian.composestreamingmarkdown.core.CodeBlock
import com.zhijian.composestreamingmarkdown.core.BlockChange
import com.zhijian.composestreamingmarkdown.core.DocumentDiffer
import com.zhijian.composestreamingmarkdown.core.HeadingBlock
import com.zhijian.composestreamingmarkdown.core.InlineTextBlock
import com.zhijian.composestreamingmarkdown.core.InlineKind
import com.zhijian.composestreamingmarkdown.core.ImageBlock
import com.zhijian.composestreamingmarkdown.core.ListBlock
import com.zhijian.composestreamingmarkdown.core.MathBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownParseLimits
import com.zhijian.composestreamingmarkdown.core.MarkdownParseFinalization
import com.zhijian.composestreamingmarkdown.core.MarkdownParseRequest
import com.zhijian.composestreamingmarkdown.core.MarkdownSourceMutation
import com.zhijian.composestreamingmarkdown.core.StreamingMarkdownSafetyPolicy
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.ParseConfidence
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.TaskListState
import com.zhijian.composestreamingmarkdown.core.TableBlock
import com.zhijian.composestreamingmarkdown.core.ThematicBreakBlock
import com.zhijian.composestreamingmarkdown.core.UnsupportedBlock
import java.text.BreakIterator
import java.util.Locale
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class JetBrainsMarkdownParserTest {
    @Test
    fun `complete parse converts the streaming core block and inline set`() = runTest {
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

        val document = parseComplete(source)

        val heading = document.blocks[0] as HeadingBlock
        assertEquals(1, heading.level)
        assertEquals("Heading em strong strike code link", heading.renderedText)
        assertTrue(heading.content.nodes.any { it.styles.isEmphasis && it.text == "em" })
        assertTrue(heading.content.nodes.any { it.styles.isStrong && it.text == "strong" })
        assertTrue(heading.content.nodes.any { it.styles.isStrikethrough && it.text == "strike" })
        assertTrue(heading.content.nodes.any { it.kind == InlineKind.Code && it.text == "code" })
        assertTrue(
            heading.content.nodes.any {
                it.styles.link?.destination == "https://example.com" && it.text == "link"
            },
        )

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
    fun `fenced code nested in a loose list removes container indentation`() = runTest {
        val source = """
            - item

              ```swift
              let answer = 42
              ```
        """.trimIndent()

        val document = parseComplete(source)
        val code = document.allBlocks().filterIsInstance<CodeBlock>().single()

        assertEquals("let answer = 42", code.code)
    }

    @Test
    fun `oversized code and link nodes fall back without discarding sibling blocks`() = runTest {
        val source = "```\n12345\n```\n\n[link](12345)\n\nkept"
        val document = JetBrainsMarkdownParserFactory().createSession().use { parser ->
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
    fun `hostile container depth is rejected before third party parsing`() = runTest {
        val source = "> > > leaf"
        val document = JetBrainsMarkdownParserFactory().createSession().use { parser ->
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
    fun `controlled tail speculation styles only one unclosed emphasis delimiter`() = runTest {
        val parser = JetBrainsMarkdownParserFactory().createSession()
        val source = "Answer: **still streaming"

        val streaming = parser.parse(
            request(source, mutation = MarkdownSourceMutation.Initial, complete = false),
        )
        val paragraph = streaming.blocks.single() as ParagraphBlock

        assertEquals("Answer: still streaming", paragraph.renderedText)
        assertEquals(ParseConfidence.SpeculativeTail, paragraph.confidence)
        assertTrue(paragraph.content.nodes.any { it.styles.isStrong && it.text == "still streaming" })

        val completed = parser.parse(
            request(
                source,
                revision = 2,
                mutation = MarkdownSourceMutation.Reparse,
                complete = true,
            ),
        )
        val completedParagraph = completed.blocks.single() as ParagraphBlock
        assertEquals("Answer: **still streaming", completedParagraph.renderedText)
        assertEquals(ParseConfidence.Canonical, completedParagraph.confidence)
        parser.close()
    }

    @Test
    fun `strict append closes speculative strong text without changing block identity`() = runTest {
        val parser = JetBrainsMarkdownParserFactory().createSession()
        val firstSource = "Hello **wor"
        val first = parser.parse(request(firstSource))
        val finalSource = "Hello **world**"
        val second = parser.parse(
            request(
                finalSource,
                revision = 2,
                mutation = MarkdownSourceMutation.Append(
                    SourceRange(firstSource.length, finalSource.length),
                ),
            ),
        )

        val firstBlock = first.blocks.single() as ParagraphBlock
        val secondBlock = second.blocks.single() as ParagraphBlock
        assertEquals(firstBlock.id, secondBlock.id)
        assertEquals("Hello world", secondBlock.renderedText)
        assertEquals(ParseConfidence.Canonical, secondBlock.confidence)
        assertTrue(secondBlock.content.nodes.any { it.styles.isStrong && it.text == "world" })
        parser.close()
    }

    @Test
    fun `stable prefix block is reused while only unstable tail is transformed`() = runTest {
        val parser = JetBrainsMarkdownParserFactory().createSession()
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
    fun `append remains incremental when intermediate dispatched revisions were conflated`() = runTest {
        val parser = JetBrainsMarkdownParserFactory().createSession()
        val firstSource = "Stable paragraph\n\nTail"
        val first = parser.parse(request(firstSource))
        val skippedSource = "$firstSource is"
        val latestSource = "$skippedSource still streaming"
        val latest = parser.parse(
            request(
                source = latestSource,
                revision = 3,
                mutation = MarkdownSourceMutation.Append(
                    SourceRange(skippedSource.length, latestSource.length),
                ),
            ),
        )

        assertSame(first.blocks.first(), latest.blocks.first())
        assertEquals("Tail is still streaming", latest.blocks.last().renderedText)
        parser.close()
    }

    @Test
    fun `soft and hard breaks render as stable newline characters`() = runTest {
        val source = "soft\nnext  \nhard\\\nlast"
        val paragraph = parseComplete(source).blocks.single() as ParagraphBlock

        assertEquals("soft\nnext\nhard\nlast", paragraph.renderedText)
        assertTrue(paragraph.content.nodes.any { it.kind == InlineKind.SoftBreak })
        assertEquals(2, paragraph.content.nodes.count { it.kind == InlineKind.HardBreak })
    }

    @Test
    fun `tables and standalone images are typed while html remains readable`() = runTest {
        val source = """
            | A | B |
            |---|---|
            | 1 | 2 |

            <section>html</section>

            ![alt](image.png)
        """.trimIndent()
        val document = parseComplete(source)

        val table = document.blocks.first() as TableBlock
        assertEquals(2, table.columnCount)
        assertEquals(2, table.rows.size)
        assertEquals(listOf("A", "B"), table.rows.first().cells.map { it.renderedText })
        assertTrue(document.blocks.any { it is UnsupportedBlock && "html" in it.renderedText })
        val image = document.blocks.last() as ImageBlock
        assertEquals("image.png", image.image.destination)
        assertEquals("alt", image.semanticText)
    }

    @Test
    fun `complete separator row publishes the canonical table in the same revision`() = runTest {
        val parser = JetBrainsMarkdownParserFactory().createSession()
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
        val parser = JetBrainsMarkdownParserFactory().createSession()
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
            val parser = JetBrainsMarkdownParserFactory().createSession()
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
    fun `mixed image keeps order and exposes readable alt fallback`() = runTest {
        val paragraph = parseComplete("before ![diagram](image.png) after")
            .blocks.single() as ParagraphBlock

        assertEquals("before diagram after", paragraph.renderedText)
    }

    @Test
    fun `inline and block math keep separate layout and semantic text`() = runTest {
        val source = "Inline ${'$'}x^2${'$'} value.\n\n${'$'}${'$'}\ny = mx + b\n${'$'}${'$'}"

        val document = parseComplete(source)

        val paragraph = document.blocks[0] as ParagraphBlock
        assertEquals("Inline \uFFFC value.", paragraph.renderedText)
        assertEquals("Inline x^2 value.", paragraph.semanticText)
        assertTrue(paragraph.content.nodes.any { it.kind == InlineKind.Math })
        val block = document.blocks[1] as MathBlock
        assertEquals("y = mx + b", block.latex)
    }

    @Test
    fun `oversized tables and math preserve their complete source as fallback`() = runTest {
        val tableSource = "| A | B |\n|---|---|\n| 1 | 2 |"
        val table = JetBrainsMarkdownParserFactory(
            config = JetBrainsMarkdownParserConfig(
                limits = MarkdownParseLimits(maxTableCells = 3),
            ),
        ).createSession().use { parser ->
            parser.parse(request(tableSource, complete = true))
        }
        val tableFallback = table.blocks.single() as UnsupportedBlock
        assertEquals(tableSource, tableFallback.renderedText)

        val mathSource = "${'$'}${'$'}abcdef${'$'}${'$'}"
        val math = JetBrainsMarkdownParserFactory(
            config = JetBrainsMarkdownParserConfig(
                limits = MarkdownParseLimits(maxMathExpressionLength = 3),
            ),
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
        val parser = JetBrainsMarkdownParserFactory().createSession()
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

        val canonical = parseComplete(source)
        assertEquals(canonical, completed)
        assertEquals(source.length, streamed.sourceLength)
    }

    @Test
    fun `escaped delimiters and intraword underscores are never speculated`() = runTest {
        val parser = JetBrainsMarkdownParserFactory().createSession()
        val escaped = parser.parse(request("\\*literal"))
        val intraword = parser.parse(
            request(
                "foo_bar",
                revision = 2,
                mutation = MarkdownSourceMutation.Replace,
            ),
        )

        assertFalse((escaped.blocks.single() as ParagraphBlock).content.nodes.any {
            it.styles.isEmphasis
        })
        assertFalse((intraword.blocks.single() as ParagraphBlock).content.nodes.any {
            it.styles.isEmphasis
        })
        parser.close()
    }

    @Test
    fun `grapheme streamed document converges exactly with complete canonical parse`() = runTest {
        val source = """
            # 标题 👋🏽

            Paragraph **bold é** and [链接](https://example.com).

            - [x] 完成
              - nested مرحبا

            > quote

            ```kotlin
            val emoji = "👨‍👩‍👧‍👦"
            ```
        """.trimIndent()
        val parser = JetBrainsMarkdownParserFactory().createSession()
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(source) }
        var previousBoundary = iterator.first()
        var boundary = iterator.next()
        var accumulated = ""
        var revision = 0L
        var streamed = com.zhijian.composestreamingmarkdown.core.MarkdownDocument.Empty

        while (boundary != BreakIterator.DONE) {
            val previousLength = accumulated.length
            accumulated += source.substring(previousBoundary, boundary)
            revision += 1
            streamed = parser.parse(
                request(
                    source = accumulated,
                    revision = revision,
                    mutation = if (previousLength == 0) {
                        MarkdownSourceMutation.Initial
                    } else {
                        MarkdownSourceMutation.Append(SourceRange(previousLength, accumulated.length))
                    },
                ),
            )
            previousBoundary = boundary
            boundary = iterator.next()
        }

        val completed = parser.parse(
            request(
                source = source,
                revision = revision + 1,
                mutation = MarkdownSourceMutation.Reparse,
                complete = true,
            ),
        )

        assertEquals(completed, streamed)
        completed.allBlocks().filterIsInstance<InlineTextBlock>().forEach { block ->
            val renderedBoundaries = BreakIterator.getCharacterInstance(Locale.ROOT).apply {
                setText(block.renderedText)
            }
            block.content.nodes.forEach { node ->
                assertTrue(renderedBoundaries.isBoundary(node.renderedRange.start))
                assertTrue(renderedBoundaries.isBoundary(node.renderedRange.endExclusive))
                assertFalse(splitsSurrogatePair(source, node.sourceRange.start))
                assertFalse(splitsSurrogatePair(source, node.sourceRange.endExclusive))
            }
        }
        parser.close()
    }

    @Test
    fun `fenced code containing blank lines never disappears before complete`() = runTest {
        val source = """
            Intro

            ```kotlin
            val first = 1

            val second = 2
            ```

            The paragraph after the fence must stay outside the code block.
        """.trimIndent()

        listOf(1, 3, 16, 48).forEach { chunkSize ->
            val (streamed, completed) = streamAndComplete(
                source = source,
                chunkSize = chunkSize,
                onRevision = monotonicBlockAssertion<CodeBlock>(),
            )

            assertEquals(completed, streamed)
            assertEquals(1, streamed.allBlocks().filterIsInstance<CodeBlock>().count())
            assertEquals(
                "val first = 1\n\nval second = 2",
                streamed.allBlocks().filterIsInstance<CodeBlock>().single().code,
            )
            assertEquals(
                "The paragraph after the fence must stay outside the code block.",
                streamed.blocks.last().renderedText,
            )
            assertTerminalHasNoStructuralMutation(streamed, completed)
        }
    }

    @Test
    fun `blank line structural corpus is canonical before complete`() = runTest {
        val fixtures = listOf(
            """
                Before

                    first

                    second

                After
            """.trimIndent(),
            """
                - first

                - second

                Outside
            """.trimIndent(),
            """
                3. first

                4. second

                Outside
            """.trimIndent(),
            """
                - first paragraph

                  second paragraph

                  > nested quote

                  ![nested image](https://example.com/image.png)

                  ---

                  ```kotlin
                  val first = 1

                  val second = 2
                  ```

                Outside
            """.trimIndent(),
            """
                - outer
                  - inner

                    ```kotlin
                    val nested = true
                    ```

                    trailing child

                Outside
            """.trimIndent(),
        )

        fixtures.forEach { source ->
            listOf(1, 3, 16, 48).forEach { chunkSize ->
                val (streamed, completed) = streamAndComplete(
                    source = source,
                    chunkSize = chunkSize,
                )
                assertEquals(
                    "chunkSize=$chunkSize source=$source",
                    completed,
                    streamed,
                )
                assertTerminalHasNoStructuralMutation(streamed, completed)
            }
        }
    }

    @Test
    fun `nested loose list stays canonical at every structural revision`() = runTest {
        val source = """
            - first paragraph

              second paragraph

              > nested quote

              ![nested image](https://example.com/image.png)

              ---

              ```kotlin
              val first = 1

              val second = 2
              ```

            Outside
        """.trimIndent()
        val parser = JetBrainsMarkdownParserFactory().createSession()
        var previousLength = 0
        var revision = 0L
        source.chunked(3).forEach { chunk ->
            val nextLength = previousLength + chunk.length
            revision += 1
            val prefix = source.substring(0, nextLength)
            val streamed = parser.parse(
                request(
                    source = prefix,
                    revision = revision,
                    mutation = if (previousLength == 0) {
                        MarkdownSourceMutation.Initial
                    } else {
                        MarkdownSourceMutation.Append(SourceRange(previousLength, nextLength))
                    },
                ),
            )
            assertEquals(
                "revision=$revision prefix=${prefix.replace("\n", "\\n")}",
                parseComplete(prefix),
                streamed,
            )
            previousLength = nextLength
        }
        parser.close()
    }

    @Test
    fun `closed structural matrix is canonical before complete`() = runTest {
        val fixtures = listOf(
            """
                ```kotlin
                val first = 1

                val second = 2
                ```

                Outside
            """.trimIndent(),
            """
                ~~~~text
                first

                second
                ~~~~

                Outside
            """.trimIndent(),
            """
                ````
                embedded ``` marker

                still code
                ````

                Outside
            """.trimIndent(),
            """
                ```kotlin
                intentionally unclosed

                still code
            """.trimIndent(),
            """
                    indented first

                    indented second

                Outside
            """.trimIndent(),
            """
                - first paragraph

                  second paragraph

                  > nested quote

                  | A | B |
                  |---|---|
                  | one | two |

                  ![alt](https://example.com/image.png)

                  ---

                  ```kotlin
                  val first = 1

                  val second = 2
                  ```

                      nested indented code

                - second item

                Outside
            """.trimIndent(),
            """
                7. ordered first

                   ordered continuation

                8. ordered second

                Outside
            """.trimIndent(),
            """
                - level one
                  - level two
                    - level three

                      nested continuation

                Outside
            """.trimIndent(),
            """
                # ATX heading

                Setext heading
                --------------

                > quote
                >
                > second paragraph

                Outside
            """.trimIndent(),
            """
                | A | B |
                |---|---|
                | 中文 👨‍👩‍👧‍👦 | مرحبا é |

                After table
            """.trimIndent(),
            """
                ![block image](https://example.com/image.png)

                ${'$'}${'$'}
                E = mc^2
                ${'$'}${'$'}

                Inline ${'$'}x + y${'$'} math.
            """.trimIndent(),
            """
                [reference]: https://example.com "title"

                A [linked value][reference].

                <custom-element>readable html fallback</custom-element>
            """.trimIndent(),
        )

        fixtures.forEach { source ->
            listOf(1, 3, 16, 48).forEach { chunkSize ->
                val (streamed, completed) = streamAndComplete(source, chunkSize)
                assertEquals(
                    "chunkSize=$chunkSize source=$source",
                    completed,
                    streamed,
                )
                assertTerminalHasNoStructuralMutation(streamed, completed)
            }
        }
    }

    @Test
    fun `loose list keeps one identity and descendants never escape to the root`() = runTest {
        val source = """
            - first

            - second

              | A | B |
              |---|---|
              | one | two |

              ```kotlin
              val value = 1

              println(value)
              ```

              final child

            Outside
        """.trimIndent()
        var committedListId: com.zhijian.composestreamingmarkdown.core.BlockId? = null

        val (streamed, completed) = streamAndComplete(
            source = source,
            chunkSize = 1,
            onRevision = { document ->
                document.allBlocks().filterIsInstance<ListBlock>().firstOrNull()?.let { list ->
                    if (committedListId == null) committedListId = list.id
                    assertTrue(document.allBlocks().any { it.id == committedListId && it is ListBlock })
                }
                if (committedListId != null) {
                    document.blocks.drop(1).forEach { block ->
                        assertFalse(
                            "Indented list descendant escaped to the document root: $block",
                            source.lineIndentAt(block.sourceRange.start) > 0,
                        )
                    }
                }
            },
        )

        assertEquals(completed, streamed)
        assertEquals(1, streamed.blocks.filterIsInstance<ListBlock>().size)
        assertEquals(committedListId, streamed.blocks.filterIsInstance<ListBlock>().single().id)
    }

    private suspend fun parseComplete(source: String) =
        JetBrainsMarkdownParserFactory().createSession().use { parser ->
            parser.parse(request(source, complete = true))
        }

    private suspend fun streamAndComplete(
        source: String,
        chunkSize: Int,
        onRevision: (MarkdownDocument) -> Unit = {},
    ): Pair<MarkdownDocument, MarkdownDocument> {
        val parser = JetBrainsMarkdownParserFactory().createSession()
        var previousLength = 0
        var revision = 0L
        var streamed = MarkdownDocument.Empty
        source.chunked(chunkSize).forEach { chunk ->
            val nextLength = previousLength + chunk.length
            revision += 1
            streamed = parser.parse(
                request(
                    source = source.substring(0, nextLength),
                    revision = revision,
                    mutation = if (previousLength == 0) {
                        MarkdownSourceMutation.Initial
                    } else {
                        MarkdownSourceMutation.Append(SourceRange(previousLength, nextLength))
                    },
                ),
            )
            onRevision(streamed)
            previousLength = nextLength
        }
        val completed = parser.parse(
            request(
                source = source,
                revision = revision + 1,
                mutation = MarkdownSourceMutation.Reparse,
                complete = true,
            ),
        )
        parser.close()
        return streamed to completed
    }

    private inline fun <reified T : com.zhijian.composestreamingmarkdown.core.MarkdownBlock>
        monotonicBlockAssertion(): (MarkdownDocument) -> Unit {
        var committedId: com.zhijian.composestreamingmarkdown.core.BlockId? = null
        return { document ->
            document.allBlocks().filterIsInstance<T>().firstOrNull()?.let { block ->
                if (committedId == null) committedId = block.id
            }
            committedId?.let { id ->
                assertTrue(
                    "Committed ${T::class.simpleName} $id disappeared during strict append",
                    document.allBlocks().any { it.id == id && it is T },
                )
            }
        }
    }

    private fun String.lineIndentAt(offset: Int): Int {
        val start = lastIndexOf('\n', (offset - 1).coerceAtLeast(0)).let { it + 1 }
        var cursor = start
        while (cursor < length && (this[cursor] == ' ' || this[cursor] == '\t')) cursor += 1
        return cursor - start
    }

    private fun assertTerminalHasNoStructuralMutation(
        streamed: MarkdownDocument,
        completed: MarkdownDocument,
    ) {
        val previous = DocumentDiffer().diff(MarkdownDocument.Empty, streamed).document
        val terminal = DocumentDiffer().diff(previous, completed)
        assertTrue(terminal.changes.all { it is BlockChange.Unchanged })
    }

    private fun request(
        source: String,
        revision: Long = 1,
        mutation: MarkdownSourceMutation = MarkdownSourceMutation.Initial,
        complete: Boolean = false,
        finalization: MarkdownParseFinalization = MarkdownParseFinalization.None,
        safetyPolicy: StreamingMarkdownSafetyPolicy = StreamingMarkdownSafetyPolicy(),
    ) = MarkdownParseRequest(
        sessionId = "test-session",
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

    private fun splitsSurrogatePair(text: String, offset: Int): Boolean =
        offset in 1 until text.length &&
            text[offset].isLowSurrogate() &&
            text[offset - 1].isHighSurrogate()
}

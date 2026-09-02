package com.zhijian.composestreamingmarkdown.sample

import androidx.compose.ui.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.zhijian.composestreamingmarkdown.compose.CodeHighlightPalette
import com.zhijian.composestreamingmarkdown.compose.HighlightsCodeHighlighterFactory
import com.zhijian.composestreamingmarkdown.core.MarkdownParseRequest
import com.zhijian.composestreamingmarkdown.core.MarkdownParserFactory
import com.zhijian.composestreamingmarkdown.core.MarkdownSourceMutation
import com.zhijian.composestreamingmarkdown.parser.JetBrainsMarkdownParserFactory
import com.zhijian.composestreamingmarkdown.parser.commonmark.CommonMarkMarkdownParserFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MarkdownDependencyCompatibilityTest {
    @Test
    fun parserAdaptersAndHighlightsRunOnTheDeviceApi() = runBlocking {
        val source = """
            # Device **compatibility**

            - [x] parser

            ```kotlin
            val answer = 42
            ```
        """.trimIndent()

        listOf<MarkdownParserFactory>(
            JetBrainsMarkdownParserFactory(),
            CommonMarkMarkdownParserFactory(),
        ).forEach { factory ->
            val document = factory.createSession().use { parser ->
                parser.parse(
                    MarkdownParseRequest(
                        sessionId = "api26-smoke",
                        revision = 1,
                        source = source,
                        mutation = MarkdownSourceMutation.Initial,
                        finalization = com.zhijian.composestreamingmarkdown.core.MarkdownParseFinalization.Complete,
                    ),
                )
            }
            assertEquals(source.length, document.sourceLength)
            assertEquals("Device compatibility", document.blocks.first().renderedText)
            assertEquals("val answer = 42", document.blocks.last().renderedText)
        }

        val palette = CodeHighlightPalette(
            code = Color.White,
            keyword = Color.Blue,
            string = Color.Green,
            literal = Color.Magenta,
            comment = Color.Gray,
            metadata = Color.Cyan,
            multilineComment = Color.DarkGray,
            punctuation = Color.Yellow,
            mark = Color.Red,
        )
        val spans = HighlightsCodeHighlighterFactory()
            .create(language = "kotlin", palette = palette)
            .highlight("val answer = 42")
        assertTrue(spans.isNotEmpty())
    }
}

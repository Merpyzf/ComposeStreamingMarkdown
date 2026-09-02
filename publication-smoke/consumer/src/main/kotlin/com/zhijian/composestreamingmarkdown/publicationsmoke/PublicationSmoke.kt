package com.zhijian.composestreamingmarkdown.publicationsmoke

import androidx.compose.runtime.Composable
import com.zhijian.composestreamingmarkdown.compose.StreamingMarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownDocumentState
import com.zhijian.composestreamingmarkdown.core.StreamingMarkdownSession
import com.zhijian.composestreamingmarkdown.image.coil.CoilMarkdownImageLoader
import com.zhijian.composestreamingmarkdown.math.katex.KaTeXMarkdownMathRenderer
import com.zhijian.composestreamingmarkdown.parser.JetBrainsMarkdownParserFactory
import com.zhijian.composestreamingmarkdown.parser.commonmark.CommonMarkMarkdownParserFactory
import com.zhijian.composestreamingmarkdown.parser.extensions.MarkdownMathScanner

/** Compile-only proof that every published module exposes its expected public surface. */
object PublicationSmoke {
    val publishedTypes = listOf(
        StreamingMarkdownSession::class,
        MarkdownMathScanner::class,
        JetBrainsMarkdownParserFactory::class,
        CommonMarkMarkdownParserFactory::class,
        CoilMarkdownImageLoader::class,
        KaTeXMarkdownMathRenderer::class,
    )

    @Composable
    fun Render(state: MarkdownDocumentState) {
        StreamingMarkdownDocument(state = state)
    }
}

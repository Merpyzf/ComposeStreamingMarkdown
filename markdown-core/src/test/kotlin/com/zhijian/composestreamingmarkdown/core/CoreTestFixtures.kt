package com.zhijian.composestreamingmarkdown.core

internal fun paragraphDocument(
    text: String,
    id: String = "paragraph-0",
    styles: InlineStyleSet = InlineStyleSet(),
): MarkdownDocument {
    if (text.isEmpty()) return MarkdownDocument.Empty
    val inline = MarkdownInline(
        sourceRange = SourceRange(0, text.length),
        renderedRange = RenderedRange(0, text.length),
        text = text,
        styles = styles,
    )
    return MarkdownDocument.of(
        blocks = listOf(
            ParagraphBlock(
                id = BlockId(id),
                sourceRange = SourceRange(0, text.length),
                content = InlineContent.of(listOf(inline)),
            ),
        ),
        sourceLength = text.length,
    )
}

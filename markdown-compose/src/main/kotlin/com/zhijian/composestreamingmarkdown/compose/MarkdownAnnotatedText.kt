package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.InlineEmbeddedContent
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.RenderedRange

@Immutable
internal data class MarkdownInlineObject(
    val id: String,
    val range: RenderedRange,
    val content: InlineEmbeddedContent,
)

@Immutable
internal data class MarkdownAnnotatedContent(
    val text: AnnotatedString,
    val inlineObjects: List<MarkdownInlineObject>,
)

/** Shares one annotated payload between table premeasurement and the actual text renderer. */
internal class MarkdownAnnotatedContentCache {
    private data class Entry(
        val content: InlineContent,
        val annotated: MarkdownAnnotatedContent,
    )

    private val entries = HashMap<BlockId, Entry>()

    fun resolve(
        blockId: BlockId,
        content: InlineContent,
        theme: MarkdownTheme,
        interactionHandler: MarkdownInteractionHandler,
    ): MarkdownAnnotatedContent {
        entries[blockId]?.takeIf { it.content === content }?.let { return it.annotated }
        return buildMarkdownAnnotatedContent(content, theme, interactionHandler).also { annotated ->
            entries[blockId] = Entry(content, annotated)
        }
    }

    fun retain(activeBlockIds: Set<BlockId>) {
        entries.keys.retainAll(activeBlockIds)
    }
}

internal fun buildMarkdownAnnotatedString(
    content: InlineContent,
    theme: MarkdownTheme,
    interactionHandler: MarkdownInteractionHandler,
): AnnotatedString = buildMarkdownAnnotatedContent(content, theme, interactionHandler).text

internal fun buildMarkdownAnnotatedContent(
    content: InlineContent,
    theme: MarkdownTheme,
    interactionHandler: MarkdownInteractionHandler,
): MarkdownAnnotatedContent {
    if (content.nodes.all { node ->
            val styles = node.styles
            node.embeddedContent == null &&
                !styles.isStrong &&
                !styles.isEmphasis &&
                !styles.isStrikethrough &&
                !styles.isCode &&
                styles.link == null
        }
    ) {
        return MarkdownAnnotatedContent(
            text = AnnotatedString(content.renderedText),
            inlineObjects = emptyList(),
        )
    }
    val objects = mutableListOf<MarkdownInlineObject>()
    val annotated = buildAnnotatedString {
        content.nodes.forEachIndexed { index, node ->
            val embedded = node.embeddedContent
            if (embedded == null) {
                append(node.text)
            } else {
                val id = "inline-${node.sourceRange.start}-${node.sourceRange.endExclusive}-$index"
                appendInlineContent(id, node.text)
                objects += MarkdownInlineObject(id, node.renderedRange, embedded)
            }
        }
        content.nodes.forEach { node ->
            val styles = node.styles
            if (
                styles.isStrong ||
                styles.isEmphasis ||
                styles.isStrikethrough ||
                styles.isCode
            ) {
                val spanStyle = SpanStyle(
                    fontWeight = if (styles.isStrong) theme.strongWeight else null,
                    fontStyle = if (styles.isEmphasis) theme.emphasisStyle else null,
                    textDecoration = if (styles.isStrikethrough) {
                        TextDecoration.LineThrough
                    } else {
                        null
                    },
                    fontFamily = if (styles.isCode) theme.inlineCodeFontFamily else null,
                    color = if (styles.isCode) {
                        theme.inlineCodeColor
                    } else {
                        androidx.compose.ui.graphics.Color.Unspecified
                    },
                    background = if (styles.isCode) {
                        theme.inlineCodeBackground
                    } else {
                        androidx.compose.ui.graphics.Color.Unspecified
                    },
                )
                addStyle(spanStyle, node.renderedRange.start, node.renderedRange.endExclusive)
            }
            styles.link?.let { link ->
                addLink(
                    clickable = LinkAnnotation.Clickable(
                        tag = link.destination,
                        styles = TextLinkStyles(
                            style = SpanStyle(
                                color = theme.linkColor,
                                textDecoration = theme.linkDecoration,
                            ),
                        ),
                        linkInteractionListener = LinkInteractionListener {
                            interactionHandler.onLinkClick(link)
                        },
                    ),
                    start = node.renderedRange.start,
                    end = node.renderedRange.endExclusive,
                )
            }
        }
    }
    check(annotated.text == content.renderedText) {
        "Inline annotation construction changed the canonical layout text"
    }
    return MarkdownAnnotatedContent(annotated, objects)
}

internal fun buildCodeAnnotatedString(
    code: String,
    highlights: List<CodeHighlightSpan>,
    theme: MarkdownTheme,
): AnnotatedString = buildAnnotatedString {
    append(code)
    addStyle(
        SpanStyle(
            color = theme.codeBlockContentColor,
            fontFamily = theme.codeFontFamily,
        ),
        0,
        code.length,
    )
    highlights.forEach { highlight ->
        val start = highlight.range.start.coerceIn(0, code.length)
        val end = highlight.range.endExclusive.coerceIn(start, code.length)
        if (start < end) {
            addStyle(
                SpanStyle(
                    color = highlight.color ?: androidx.compose.ui.graphics.Color.Unspecified,
                    fontWeight = if (highlight.isBold) FontWeight.Bold else null,
                ),
                start,
                end,
            )
        }
    }
}

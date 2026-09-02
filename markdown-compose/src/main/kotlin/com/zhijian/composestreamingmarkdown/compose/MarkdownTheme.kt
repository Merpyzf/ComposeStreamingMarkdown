package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.MarkdownLink
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

@Immutable
data class HeadingScale(
    val h1: Float = 1.75f,
    val h2: Float = 1.50f,
    val h3: Float = 1.25f,
    val h4: Float = 1.125f,
    val h5: Float = 1.0f,
    val h6: Float = 0.875f,
) {
    init {
        require(listOf(h1, h2, h3, h4, h5, h6).all { it.isFinite() && it > 0f }) {
            "Heading scales must be finite and positive"
        }
    }

    fun forLevel(level: Int): Float = when (level) {
        1 -> h1
        2 -> h2
        3 -> h3
        4 -> h4
        5 -> h5
        6 -> h6
        else -> error("Heading level must be in 1..6")
    }
}

@Immutable
data class MarkdownTheme(
    val headingScale: HeadingScale = HeadingScale(),
    val headingWeight: FontWeight = FontWeight.SemiBold,
    val headingLineHeightMultiplier: Float = 1.25f,
    val headingLineBreak: LineBreak = LineBreak.Heading,
    val strongWeight: FontWeight = FontWeight.Bold,
    val emphasisStyle: FontStyle = FontStyle.Italic,
    val inlineCodeFontFamily: FontFamily = FontFamily.Monospace,
    val codeFontFamily: FontFamily = FontFamily.Monospace,
    val linkColor: Color = Color(0xFF2563EB),
    val linkDecoration: TextDecoration = TextDecoration.Underline,
    val inlineCodeColor: Color = Color.Unspecified,
    val inlineCodeBackground: Color = Color(0x14000000),
    val quoteBarColor: Color = Color(0x4D64748B),
    val quoteContentColor: Color = Color.Unspecified,
    val codeBlockBackground: Color = Color(0x0F000000),
    val codeBlockContentColor: Color = Color.Unspecified,
    val thematicBreakColor: Color = Color(0x3364748B),
    val tableBorderColor: Color = Color(0x3364748B),
    val tableHeaderBackground: Color = Color(0x0F64748B),
    val tableCellBackground: Color = Color.Transparent,
    val imagePlaceholderBackground: Color = Color(0x0F64748B),
    val resourceErrorColor: Color = Color(0xFFB91C1C),
    val blockSpacing: Dp = 8.dp,
    val headingTopSpacing: Dp = 12.dp,
    val headingBottomSpacing: Dp = 4.dp,
    val listMarkerMinWidth: Dp = 24.dp,
    val listMarkerGap: Dp = 8.dp,
    val unorderedListMarkers: ImmutableList<String> = persistentListOf("•", "◦", "▪"),
    val orderedListSuffix: String = ".",
    val checkedTaskMarker: String = "☑",
    val uncheckedTaskMarker: String = "☐",
    val quoteBarWidth: Dp = 3.dp,
    val quoteContentSpacing: Dp = 12.dp,
    val codeBlockPadding: Dp = 12.dp,
    val codeBlockCornerRadius: Dp = 8.dp,
    val blockChromeTextScale: Float = 0.875f,
    val blockActionTextScale: Float = 1f,
    val blockActionBackground: Color = Color(0x1464748B),
    val blockActionHorizontalPadding: Dp = 10.dp,
    val blockActionVerticalPadding: Dp = 6.dp,
    val blockActionCornerRadius: Dp = 6.dp,
    val blockActionOuterSpacing: Dp = 4.dp,
    val tableCellMinWidth: Dp = 80.dp,
    val tableCellMaxWidth: Dp = 240.dp,
    val tableCellHorizontalPadding: Dp = 12.dp,
    val tableCellVerticalPadding: Dp = 8.dp,
    val imageMaxHeight: Dp = 420.dp,
    val resourceCornerRadius: Dp = 8.dp,
    val codeHighlightPalette: CodeHighlightPalette = DefaultCodeHighlightPalette,
) {
    init {
        require(headingLineHeightMultiplier.isFinite() && headingLineHeightMultiplier > 0f) {
            "Heading line-height multiplier must be finite and positive"
        }
        require(listMarkerMinWidth >= 0.dp) { "List marker minimum width must be non-negative" }
        require(listMarkerGap >= 0.dp) { "List marker gap must be non-negative" }
        require(unorderedListMarkers.isNotEmpty() && unorderedListMarkers.all(String::isNotBlank)) {
            "Unordered list markers must contain at least one visible marker"
        }
        require(orderedListSuffix.isNotEmpty()) { "Ordered list suffix must not be empty" }
        require(checkedTaskMarker.isNotBlank()) { "Checked task marker must not be blank" }
        require(uncheckedTaskMarker.isNotBlank()) { "Unchecked task marker must not be blank" }
        require(blockChromeTextScale.isFinite() && blockChromeTextScale > 0f) {
            "Block chrome text scale must be finite and positive"
        }
        require(blockActionTextScale.isFinite() && blockActionTextScale > 0f) {
            "Block action text scale must be finite and positive"
        }
        require(blockActionHorizontalPadding >= 0.dp && blockActionVerticalPadding >= 0.dp) {
            "Block action padding must be non-negative"
        }
        require(blockActionCornerRadius >= 0.dp) {
            "Block action corner radius must be non-negative"
        }
        require(blockActionOuterSpacing >= 0.dp) {
            "Block action outer spacing must be non-negative"
        }
        require(tableCellMinWidth > 0.dp) { "Table cell minimum width must be positive" }
        require(tableCellMaxWidth >= tableCellMinWidth) {
            "Table cell maximum width must not be smaller than the minimum"
        }
        require(tableCellHorizontalPadding >= 0.dp && tableCellVerticalPadding >= 0.dp) {
            "Table cell padding must be non-negative"
        }
        require(imageMaxHeight > 0.dp) { "Image maximum height must be positive" }
    }
}

internal fun MarkdownTheme.blockChromeTextStyle(base: TextStyle): TextStyle = base.copy(
    fontSize = if (base.fontSize.isSpecified) {
        base.fontSize * blockChromeTextScale
    } else {
        base.fontSize
    },
    lineHeight = if (base.lineHeight.isSpecified) {
        base.lineHeight * blockChromeTextScale
    } else {
        base.lineHeight
    },
)

internal fun MarkdownTheme.blockActionTextStyle(base: TextStyle): TextStyle {
    val chrome = blockChromeTextStyle(base)
    return chrome.copy(
        fontSize = if (chrome.fontSize.isSpecified) {
            chrome.fontSize * blockActionTextScale
        } else {
            chrome.fontSize
        },
        lineHeight = if (chrome.lineHeight.isSpecified) {
            chrome.lineHeight * blockActionTextScale
        } else {
            chrome.lineHeight
        },
    )
}

@Stable
interface MarkdownInteractionHandler {
    fun onLinkClick(link: MarkdownLink) = Unit

    fun onCodeCopied(blockId: BlockId, code: String) = Unit

    /**
     * Reports a user click on an allowed image using its current presentation state.
     *
     * The library never opens a viewer or URI. Navigation, destination validation, image caching,
     * zooming, saving, and sharing remain host responsibilities.
     */
    fun onImageClick(event: MarkdownImageClickEvent) = Unit

    fun onTableCopyRequested(blockId: BlockId, payload: MarkdownTableCopyPayload) = Unit

    data object None : MarkdownInteractionHandler
}

internal fun MarkdownTheme.headingStyle(base: TextStyle, level: Int): TextStyle {
    val baseSize = base.fontSize
    val headingSize = if (baseSize.isSpecified) {
        baseSize * headingScale.forLevel(level)
    } else {
        baseSize
    }
    return base.copy(
        fontSize = headingSize,
        lineHeight = if (headingSize.isSpecified) {
            headingSize * headingLineHeightMultiplier
        } else {
            base.lineHeight
        },
        fontWeight = headingWeight,
        lineBreak = headingLineBreak,
    )
}

val DefaultCodeHighlightPalette = CodeHighlightPalette(
    code = Color(0xFF1F2937),
    keyword = Color(0xFF9D174D),
    string = Color(0xFF047857),
    literal = Color(0xFF1D4ED8),
    comment = Color(0xFF6B7280),
    metadata = Color(0xFF7C3AED),
    multilineComment = Color(0xFF6B7280),
    punctuation = Color(0xFFB45309),
    mark = Color(0xFF1F2937),
)

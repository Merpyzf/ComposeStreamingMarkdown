package com.zhijian.composestreamingmarkdown.core

/**
 * Every mutation accepted by [StreamingMarkdownSession].
 *
 * Append and ReplaceSnapshot only describe transport semantics. Parsing and rendering always use
 * the session's canonical source, so a conflated parse request can never drop source characters.
 */
sealed interface MarkdownUpdate {
    data class Append(val text: String) : MarkdownUpdate

    data class ReplaceSnapshot(val text: String) : MarkdownUpdate

    data object Complete : MarkdownUpdate

    data object Cancel : MarkdownUpdate

    data object Reset : MarkdownUpdate
}

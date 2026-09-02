package com.zhijian.composestreamingmarkdown.core

/** Describes how the canonical source changed since the previous parser request. */
sealed interface MarkdownSourceMutation {
    data object Initial : MarkdownSourceMutation

    data class Append(val range: SourceRange) : MarkdownSourceMutation

    data object Replace : MarkdownSourceMutation
    data object Reparse : MarkdownSourceMutation
}

/** Explains why a parser request must settle any speculative streaming tail. */
enum class MarkdownParseFinalization {
    None,
    Complete,
    Cancel,
}

/** Immutable input to one parser-session revision. */
data class MarkdownParseRequest(
    val sessionId: String,
    val revision: Long,
    val source: String,
    val mutation: MarkdownSourceMutation,
    val finalization: MarkdownParseFinalization = MarkdownParseFinalization.None,
    val safetyPolicy: StreamingMarkdownSafetyPolicy = StreamingMarkdownSafetyPolicy(),
) {
    val isComplete: Boolean
        get() = finalization == MarkdownParseFinalization.Complete

    val shouldCanonicalizeTail: Boolean
        get() = finalization != MarkdownParseFinalization.None
}

/** Creates a parser session whose mutable incremental state is never shared across streams. */
fun interface MarkdownParserFactory {
    fun createSession(): MarkdownParserSession
}

/**
 * Session-confined parser boundary. Implementations may keep incremental AST state, but every
 * returned [MarkdownDocument] must be deeply immutable and detached from that state.
 */
interface MarkdownParserSession : AutoCloseable {
    suspend fun parse(request: MarkdownParseRequest): MarkdownDocument

    override fun close() = Unit
}

/** Compatibility adapter for stateless parsers and small host-provided test parsers. */
fun interface MarkdownDocumentParser {
    suspend fun parse(source: String, revision: Long): MarkdownDocument
}

fun MarkdownDocumentParser.asParserFactory(): MarkdownParserFactory = MarkdownParserFactory {
    val parser = this
    object : MarkdownParserSession {
        override suspend fun parse(request: MarkdownParseRequest): MarkdownDocument =
            parser.parse(request.source, request.revision)
    }
}

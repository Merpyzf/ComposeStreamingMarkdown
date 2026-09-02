package com.zhijian.composestreamingmarkdown.core

import java.util.ArrayDeque

/** Bounded production defaults for untrusted, model-generated Markdown input. */
data class StreamingMarkdownSafetyPolicy(
    val maxSourceUtf16Units: Int = 65_536,
    val maxLineUtf16Units: Int = 16_384,
    val maxContainerDepth: Int = 32,
    val maxBlocks: Int = 4_096,
    val maxInlineNodes: Int = 16_384,
    val maxCodeBlockUtf16Units: Int = 32_768,
    val maxLinkDestinationUtf16Units: Int = 8_192,
    val maxImages: Int = 128,
) {
    init {
        require(maxSourceUtf16Units > 0) { "maxSourceUtf16Units must be positive" }
        require(maxLineUtf16Units > 0) { "maxLineUtf16Units must be positive" }
        require(maxContainerDepth > 0) { "maxContainerDepth must be positive" }
        require(maxBlocks > 0) { "maxBlocks must be positive" }
        require(maxInlineNodes > 0) { "maxInlineNodes must be positive" }
        require(maxCodeBlockUtf16Units > 0) {
            "maxCodeBlockUtf16Units must be positive"
        }
        require(maxLinkDestinationUtf16Units > 0) {
            "maxLinkDestinationUtf16Units must be positive"
        }
        require(maxImages > 0) { "maxImages must be positive" }
    }
}

enum class MarkdownLimitKind {
    SourceUtf16Units,
    LineUtf16Units,
    ContainerDepth,
    BlockCount,
    InlineNodeCount,
    CodeBlockUtf16Units,
    LinkDestinationUtf16Units,
    ImageCount,
}

enum class MarkdownParserFailureCategory {
    InvalidInput,
    InvalidRange,
    InvalidState,
    ParserImplementation,
}

sealed interface StreamingMarkdownFailure {
    data class LimitExceeded(
        val kind: MarkdownLimitKind,
        val limit: Int,
        val actual: Int,
    ) : StreamingMarkdownFailure

    data class ParserFailed(
        val category: MarkdownParserFailureCategory,
        val cause: Throwable,
    ) : StreamingMarkdownFailure
}

data class MarkdownSafetyViolation(
    val kind: MarkdownLimitKind,
    val limit: Int,
    val actual: Int,
    val sourceRange: SourceRange,
)

enum class MarkdownStabilityEventKind {
    InputRejected,
    ParserFailed,
    ReadableFallback,
}

/**
 * Low-cardinality stability evidence. It intentionally contains neither source text nor URLs,
 * code, alt text, LaTeX, parser messages, or exception messages.
 */
data class MarkdownStabilitySignal(
    val event: MarkdownStabilityEventKind,
    val revision: Long,
    val phase: StreamingSessionPhase,
    val limitKind: MarkdownLimitKind? = null,
    val parserFailureCategory: MarkdownParserFailureCategory? = null,
    val sourceLengthBucket: Int,
    val blockCountBucket: Int = 0,
    val inlineNodeCountBucket: Int = 0,
    val maximumDepthBucket: Int = 0,
    val structuralFingerprint: String = EmptyStructuralFingerprint,
)

data class MarkdownDocumentSafetyStats(
    val blockCount: Int,
    val inlineNodeCount: Int,
    val imageCount: Int,
    val maximumDepth: Int,
    val structuralFingerprint: String,
)

/** Performs a single linear source scan before an untrusted parser sees the input. */
fun inspectMarkdownSourceSafety(
    source: String,
    policy: StreamingMarkdownSafetyPolicy,
): MarkdownSafetyViolation? {
    if (source.length > policy.maxSourceUtf16Units) {
        return MarkdownSafetyViolation(
            kind = MarkdownLimitKind.SourceUtf16Units,
            limit = policy.maxSourceUtf16Units,
            actual = source.length,
            sourceRange = SourceRange(0, source.length),
        )
    }

    var lineStart = 0
    while (lineStart <= source.length) {
        val lineEnd = source.indexOf('\n', lineStart).let { index ->
            if (index == -1) source.length else index
        }
        val contentEnd = if (lineEnd > lineStart && source[lineEnd - 1] == '\r') {
            lineEnd - 1
        } else {
            lineEnd
        }
        val lineLength = contentEnd - lineStart
        if (lineLength > policy.maxLineUtf16Units) {
            return MarkdownSafetyViolation(
                kind = MarkdownLimitKind.LineUtf16Units,
                limit = policy.maxLineUtf16Units,
                actual = lineLength,
                sourceRange = SourceRange(lineStart, contentEnd),
            )
        }

        val depth = estimateContainerDepth(source, lineStart, contentEnd)
        if (depth > policy.maxContainerDepth) {
            return MarkdownSafetyViolation(
                kind = MarkdownLimitKind.ContainerDepth,
                limit = policy.maxContainerDepth,
                actual = depth,
                sourceRange = SourceRange(lineStart, contentEnd),
            )
        }
        if (lineEnd == source.length) break
        lineStart = lineEnd + 1
    }
    return null
}

/** Applies post-parse budgets without recursively walking a potentially hostile tree. */
fun enforceMarkdownDocumentSafety(
    source: String,
    document: MarkdownDocument,
    policy: StreamingMarkdownSafetyPolicy,
): MarkdownDocument {
    val violation = document.firstSafetyViolation(policy)
    return if (violation == null) document else markdownSafetyFallbackDocument(source, violation)
}

/** Validates immutable documents supplied by parsers or directly by a host. */
fun MarkdownDocument.firstSafetyViolation(
    policy: StreamingMarkdownSafetyPolicy,
): MarkdownSafetyViolation? {
    val aggregateViolation = when {
        index.blockCount > policy.maxBlocks -> MarkdownSafetyViolation(
            MarkdownLimitKind.BlockCount,
            policy.maxBlocks,
            index.blockCount,
            SourceRange(0, sourceLength),
        )

        index.inlineNodeCount > policy.maxInlineNodes -> MarkdownSafetyViolation(
            MarkdownLimitKind.InlineNodeCount,
            policy.maxInlineNodes,
            index.inlineNodeCount,
            SourceRange(0, sourceLength),
        )

        index.imageCount > policy.maxImages -> MarkdownSafetyViolation(
            MarkdownLimitKind.ImageCount,
            policy.maxImages,
            index.imageCount,
            SourceRange(0, sourceLength),
        )

        index.maximumDepth > policy.maxContainerDepth -> MarkdownSafetyViolation(
            MarkdownLimitKind.ContainerDepth,
            policy.maxContainerDepth,
            index.maximumDepth,
            SourceRange(0, sourceLength),
        )

        else -> null
    }
    if (aggregateViolation != null) return aggregateViolation

    // Preserve the public contract's first violation in document/inline order. The index removes
    // recursive traversal without changing which kind, actual value, or source range is reported.
    for (block in index.blocksInDocumentOrder) {
        if (block is CodeBlock && block.code.length > policy.maxCodeBlockUtf16Units) {
            return MarkdownSafetyViolation(
                MarkdownLimitKind.CodeBlockUtf16Units,
                policy.maxCodeBlockUtf16Units,
                block.code.length,
                block.sourceRange,
            )
        }
        if (block is InlineTextBlock) {
            for (inline in block.content.nodes) {
                val destinationLength = inline.styles.link?.destination?.length ?: continue
                if (destinationLength > policy.maxLinkDestinationUtf16Units) {
                    return MarkdownSafetyViolation(
                        MarkdownLimitKind.LinkDestinationUtf16Units,
                        policy.maxLinkDestinationUtf16Units,
                        destinationLength,
                        inline.sourceRange,
                    )
                }
            }
        }
    }
    return null
}

fun MarkdownDocument.safetyStats(): MarkdownDocumentSafetyStats = index.safetyStats()

fun markdownSafetyFallbackDocument(
    source: String,
    violation: MarkdownSafetyViolation,
): MarkdownDocument = MarkdownDocument.of(
    blocks = if (source.isEmpty()) {
        emptyList()
    } else {
        listOf(
            UnsupportedBlock(
                id = BlockId("safety/0:0"),
                sourceRange = SourceRange(0, source.length),
                fallbackText = source,
                syntaxName = "safety_${violation.kind.name.lowercase()}",
            ),
        )
    },
    sourceLength = source.length,
)

fun sizeBucket(value: Int): Int = when {
    value <= 0 -> 0
    value <= 16 -> 16
    value <= 64 -> 64
    value <= 256 -> 256
    value <= 1_024 -> 1_024
    value <= 4_096 -> 4_096
    value <= 16_384 -> 16_384
    value <= 65_536 -> 65_536
    else -> Int.MAX_VALUE
}

fun classifyParserFailure(failure: Throwable): MarkdownParserFailureCategory = when (failure) {
    is IllegalArgumentException -> MarkdownParserFailureCategory.InvalidInput
    is IndexOutOfBoundsException -> MarkdownParserFailureCategory.InvalidRange
    is IllegalStateException -> MarkdownParserFailureCategory.InvalidState
    else -> MarkdownParserFailureCategory.ParserImplementation
}

private fun estimateContainerDepth(source: String, start: Int, end: Int): Int {
    var index = start
    var indentation = 0
    while (index < end && source[index] == ' ') {
        indentation += 1
        index += 1
    }
    var depth = indentation / 2
    while (index < end) {
        while (index < end && source[index] == ' ') index += 1
        if (index < end && source[index] == '>') {
            depth += 1
            index += 1
            continue
        }
        val markerEnd = markdownListMarkerEnd(source, index, end)
        if (markerEnd != null) {
            depth += 1
            index = markerEnd
            continue
        }
        break
    }
    return depth
}

private fun markdownListMarkerEnd(source: String, start: Int, end: Int): Int? {
    if (start >= end) return null
    if (source[start] == '-' || source[start] == '+' || source[start] == '*') {
        return (start + 1).takeIf { it == end || source[it].isWhitespace() }
    }
    var index = start
    while (index < end && source[index].isDigit() && index - start < 9) index += 1
    if (index == start || index >= end || (source[index] != '.' && source[index] != ')')) {
        return null
    }
    return (index + 1).takeIf { it == end || source[it].isWhitespace() }
}

private const val EmptyStructuralFingerprint =
    "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

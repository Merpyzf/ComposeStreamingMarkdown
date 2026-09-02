package com.zhijian.composestreamingmarkdown.parser

import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.BlockQuoteBlock
import com.zhijian.composestreamingmarkdown.core.CodeBlock
import com.zhijian.composestreamingmarkdown.core.HeadingBlock
import com.zhijian.composestreamingmarkdown.core.ImageBlock
import com.zhijian.composestreamingmarkdown.core.ListBlock
import com.zhijian.composestreamingmarkdown.core.ListItemBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownParseRequest
import com.zhijian.composestreamingmarkdown.core.MarkdownSourceMutation
import com.zhijian.composestreamingmarkdown.core.MathBlock
import com.zhijian.composestreamingmarkdown.core.TableBlock
import com.zhijian.composestreamingmarkdown.core.TableRowBlock
import com.zhijian.composestreamingmarkdown.core.depthFirst as markdownDepthFirst

internal enum class StructuralConsistencyReason {
    Fence,
    IndentedCode,
    LooseList,
    NestedContainer,
    Terminal,
}

/** Low-cardinality parser evidence. No source text or block identity is retained here. */
internal data class JetBrainsStructuralConsistencyMetrics(
    val structuralChecks: Long = 0,
    val correctiveRebuilds: Long = 0,
    val fenceChecks: Long = 0,
    val indentedCodeChecks: Long = 0,
    val looseListChecks: Long = 0,
    val nestedContainerChecks: Long = 0,
    val terminalChecks: Long = 0,
    val windowChecks: Long = 0,
    val fullCanonicalChecks: Long = 0,
    val unexpectedTerminalCorrections: Long = 0,
    val totalCanonicalCheckNanos: Long = 0,
    val maxCanonicalCheckNanos: Long = 0,
    val maxCheckedSourceLength: Int = 0,
    val maxWindowCheckNanos: Long = 0,
    val maxWindowCheckedSourceLength: Int = 0,
)

internal data class StructuralConsistencyResult(
    val document: MarkdownDocument,
    val rebuildStreamingState: Boolean,
    val correctionWindowStart: Int? = null,
    val validatedWindowStart: Int? = null,
)

/**
 * Protects structures for which JetBrains Markdown's stable-tail boundary can become stronger than
 * the CommonMark block grammar. The guard never mutates a third-party AST. At a structural
 * checkpoint it compares the detached incremental model with a canonical parse and atomically
 * substitutes the canonical model before UI publication when their structure differs.
 */
internal class JetBrainsStructuralConsistencyGuard(
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private var sessionId: String? = null
    private var previousSource: String = ""
    private var previousDocument: MarkdownDocument? = null

    var metrics: JetBrainsStructuralConsistencyMetrics = JetBrainsStructuralConsistencyMetrics()
        private set

    fun stabilize(
        request: MarkdownParseRequest,
        incremental: MarkdownDocument,
        canonicalParse: () -> MarkdownDocument,
        canonicalWindowParse: ((Int) -> MarkdownDocument)? = null,
    ): StructuralConsistencyResult {
        require(incremental.sourceLength == request.source.length) {
            "Incremental document must represent the complete canonical source"
        }

        val appendCompatible = request.isAppendCompatibleWith(sessionId, previousSource)
        if (sessionId != request.sessionId || !appendCompatible) {
            previousDocument = null
            if (sessionId != request.sessionId) metrics = JetBrainsStructuralConsistencyMetrics()
        }

        if (request.shouldCanonicalizeTail) {
            val previous = previousDocument
            val unexpectedCorrection = previousSource == request.source &&
                previous != null &&
                !previous.structurallyEquivalentTo(incremental)
            metrics = metrics.recordCheck(
                reason = StructuralConsistencyReason.Terminal,
                elapsedNanos = 0,
                sourceLength = request.source.length,
                corrective = false,
                unexpectedTerminalCorrection = unexpectedCorrection,
                usedWindow = false,
                usedFullCanonical = false,
            )
            remember(request, incremental)
            return StructuralConsistencyResult(incremental, rebuildStreamingState = false)
        }

        val reason = checkpointReason(
            request = request,
            incremental = incremental,
            appendCompatible = appendCompatible,
        )
        if (reason == null) {
            remember(request, incremental)
            return StructuralConsistencyResult(incremental, rebuildStreamingState = false)
        }

        val windowStart = canonicalWindowParse?.let {
            checkpointWindowStart(reason, request, incremental)
        } ?: 0
        val startedAt = nanoTime()
        val probe = if (windowStart == 0) {
            canonicalParse()
        } else {
            checkNotNull(canonicalWindowParse)(windowStart)
        }
        val probeDiffers = if (windowStart == 0) {
            !incremental.structurallyEquivalentTo(probe)
        } else {
            !incremental.structurallyEquivalentToWindow(probe, windowStart)
        }
        val localCorrection = if (windowStart > 0 && probeDiffers) {
            incremental.replaceCanonicalTail(
                canonicalWindow = probe,
                windowStart = windowStart,
                fullSourceLength = request.source.length,
            )
        } else {
            null
        }
        val fullCanonical = when {
            windowStart == 0 -> probe
            probeDiffers && localCorrection == null -> canonicalParse()
            else -> null
        }
        val correction = localCorrection ?: fullCanonical
        val differs = correction != null &&
            !incremental.structurallyEquivalentTo(correction)
        val elapsed = (nanoTime() - startedAt).coerceAtLeast(0)
        metrics = metrics.recordCheck(
            reason = reason,
            elapsedNanos = elapsed,
            sourceLength = if (fullCanonical != null) {
                request.source.length
            } else {
                request.source.length - windowStart
            },
            corrective = differs,
            unexpectedTerminalCorrection = false,
            usedWindow = windowStart > 0,
            usedFullCanonical = fullCanonical != null,
            windowSourceLength = request.source.length - windowStart,
        )
        val published = if (differs) checkNotNull(correction) else incremental
        remember(request, published)
        return StructuralConsistencyResult(
            document = published,
            rebuildStreamingState = differs,
            correctionWindowStart = when {
                !differs -> null
                localCorrection != null -> windowStart
                else -> 0
            },
            validatedWindowStart = windowStart.takeIf {
                it > 0 && fullCanonical == null
            },
        )
    }

    fun reset() {
        sessionId = null
        previousSource = ""
        previousDocument = null
        metrics = JetBrainsStructuralConsistencyMetrics()
    }

    private fun checkpointReason(
        request: MarkdownParseRequest,
        incremental: MarkdownDocument,
        appendCompatible: Boolean,
    ): StructuralConsistencyReason? {
        if (!appendCompatible) {
            return incremental.highestRiskReason() ?: request.source.highestRiskReason()
        }

        val previous = previousDocument
        previous?.monotonicRegressionReason(incremental, request.source)?.let { return it }
        incremental.suspiciousRootEscapeReason(
            source = request.source,
            mutationBoundary = previousSource.length,
        )?.let { return it }

        val startsContentAfterBlank = request.source.startedContentAfterBlankLine(previousSource.length)
        val activeReason = previous?.highestRiskReason() ?: incremental.highestRiskReason()
        val activeStructureStart = activeReason?.let { reason ->
            previous?.tailStructuralRootStart(reason)
                ?: incremental.tailStructuralRootStart(reason)
        }
        val completedBlankLine = request.source.completedBlankLineSince(previousSource.length)
        val newFenceCandidate = request.source.newFenceCandidateLineStart(previousSource)
        val reachedFenceBody = activeReason == StructuralConsistencyReason.Fence &&
            activeStructureStart != null &&
            request.source.firstLineBoundaryWasAppended(
                lineStart = activeStructureStart,
                previousSource = previousSource,
            )
        if (
            activeReason != null &&
            (startsContentAfterBlank || completedBlankLine || reachedFenceBody)
        ) {
            return activeReason
        }

        if (newFenceCandidate != null) {
            return StructuralConsistencyReason.Fence
        }
        return null
    }

    private fun remember(request: MarkdownParseRequest, document: MarkdownDocument) {
        sessionId = request.sessionId
        previousSource = request.source
        previousDocument = document
    }

    private fun checkpointWindowStart(
        reason: StructuralConsistencyReason,
        request: MarkdownParseRequest,
        incremental: MarkdownDocument,
    ): Int {
        if (previousDocument == null) return 0
        val candidates = buildList {
            previousDocument?.tailStructuralRootStart(reason)?.let(::add)
            incremental.tailStructuralRootStart(reason)?.let(::add)
            incremental.suspiciousRootEscapeWindowStart(
                source = request.source,
                mutationBoundary = previousSource.length,
            )?.let(::add)
            if (reason == StructuralConsistencyReason.Fence) {
                request.source.newFenceCandidateLineStart(previousSource)?.let(::add)
            }
        }
        return candidates.minOrNull()?.coerceIn(0, request.source.length) ?: 0
    }
}

private fun JetBrainsStructuralConsistencyMetrics.recordCheck(
    reason: StructuralConsistencyReason,
    elapsedNanos: Long,
    sourceLength: Int,
    corrective: Boolean,
    unexpectedTerminalCorrection: Boolean,
    usedWindow: Boolean,
    usedFullCanonical: Boolean,
    windowSourceLength: Int = 0,
): JetBrainsStructuralConsistencyMetrics = copy(
    structuralChecks = structuralChecks + 1,
    correctiveRebuilds = correctiveRebuilds + if (corrective) 1 else 0,
    fenceChecks = fenceChecks + if (reason == StructuralConsistencyReason.Fence) 1 else 0,
    indentedCodeChecks = indentedCodeChecks +
        if (reason == StructuralConsistencyReason.IndentedCode) 1 else 0,
    looseListChecks = looseListChecks + if (reason == StructuralConsistencyReason.LooseList) 1 else 0,
    nestedContainerChecks = nestedContainerChecks +
        if (reason == StructuralConsistencyReason.NestedContainer) 1 else 0,
    terminalChecks = terminalChecks + if (reason == StructuralConsistencyReason.Terminal) 1 else 0,
    windowChecks = windowChecks + if (usedWindow) 1 else 0,
    fullCanonicalChecks = fullCanonicalChecks + if (usedFullCanonical) 1 else 0,
    unexpectedTerminalCorrections = unexpectedTerminalCorrections +
        if (unexpectedTerminalCorrection) 1 else 0,
    totalCanonicalCheckNanos = totalCanonicalCheckNanos + elapsedNanos,
    maxCanonicalCheckNanos = maxOf(maxCanonicalCheckNanos, elapsedNanos),
    maxCheckedSourceLength = maxOf(maxCheckedSourceLength, sourceLength),
    maxWindowCheckNanos = if (usedWindow && !usedFullCanonical) {
        maxOf(maxWindowCheckNanos, elapsedNanos)
    } else {
        maxWindowCheckNanos
    },
    maxWindowCheckedSourceLength = if (usedWindow) {
        maxOf(maxWindowCheckedSourceLength, windowSourceLength)
    } else {
        maxWindowCheckedSourceLength
    },
)

private fun MarkdownParseRequest.isAppendCompatibleWith(
    previousSessionId: String?,
    previousSource: String,
): Boolean {
    if (sessionId != previousSessionId) return false
    return when (val change = mutation) {
        MarkdownSourceMutation.Initial -> previousSource.isEmpty()
        is MarkdownSourceMutation.Append ->
            change.range.start >= previousSource.length &&
                change.range.endExclusive == source.length &&
                source.startsWith(previousSource)

        MarkdownSourceMutation.Reparse -> source == previousSource
        MarkdownSourceMutation.Replace ->
            source.length >= previousSource.length && source.startsWith(previousSource)
    }
}

private fun MarkdownDocument.highestRiskReason(): StructuralConsistencyReason? =
    blocks.lastOrNull()?.structuralRiskReason()

private fun String.highestRiskReason(): StructuralConsistencyReason? {
    val lines = lineSequence().toList()
    var openFence: Pair<Char, Int>? = null
    lines.forEach { line ->
        val trimmed = line.trimStart()
        val run = trimmed.takeWhile { it == '`' || it == '~' }
        if (run.length >= 3 && run.all { it == run.first() }) {
            val current = openFence
            if (current == null) {
                openFence = run.first() to run.length
            } else if (run.first() == current.first && run.length >= current.second) {
                openFence = null
            }
        }
    }
    if (openFence != null) return StructuralConsistencyReason.Fence
    if (lines.any { it.startsWith("    ") || it.startsWith('\t') }) {
        return StructuralConsistencyReason.IndentedCode
    }
    if (lines.any(String::isListMarkerLine)) return StructuralConsistencyReason.LooseList
    if (lines.any { it.trimStart().startsWith('>') }) {
        return StructuralConsistencyReason.NestedContainer
    }
    return null
}

private fun String.isListMarkerLine(): Boolean {
    val trimmed = trimStart()
    if (trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ ")) return true
    val digits = trimmed.takeWhile(Char::isDigit)
    return digits.isNotEmpty() && trimmed.drop(digits.length).let {
        it.startsWith(". ") || it.startsWith(") ")
    }
}

private fun MarkdownDocument.monotonicRegressionReason(
    candidate: MarkdownDocument,
    source: String,
): StructuralConsistencyReason? {
    // Strict appends can only reclassify the rightmost, still-active root. Earlier roots have
    // already crossed a canonical checkpoint and are owned by the immutable prefix. Scanning the
    // complete document here made every 50K tail update O(document size), despite parsing only a
    // small suffix.
    val oldTailRoot = blocks.lastOrNull()
        ?: return candidate.suspiciousRootEscapeReason(source, sourceLength)
    val tailReason = oldTailRoot.structuralRiskReason()
        ?: return candidate.suspiciousRootEscapeReason(source, sourceLength)
    if (oldTailRoot is TableBlock) {
        return candidate.suspiciousRootEscapeReason(source, sourceLength)
    }
    val candidateById = candidate.blocks
        .tailRootsFrom(oldTailRoot.sourceRange.start)
        .asSequence()
        .flatMap { it.markdownDepthFirst() }
        .associateBy(MarkdownBlock::id)
    oldTailRoot.markdownDepthFirst().forEach { old ->
        val reason = old.structuralRiskReason() ?: return@forEach
        if (old is TableBlock) return@forEach
        val current = candidateById[old.id]
        if (current == null || current.type != old.type) return reason
    }
    // Preserve the root-level reason even when a third-party AST drops every nested risk node.
    val currentRoot = candidateById[oldTailRoot.id]
    if (currentRoot == null || currentRoot.type != oldTailRoot.type) return tailReason
    return candidate.suspiciousRootEscapeReason(source, sourceLength)
}

private fun MarkdownDocument.suspiciousRootEscapeReason(
    source: String,
    mutationBoundary: Int = 0,
): StructuralConsistencyReason? {
    val tail = blocks.tailRootsForEscapeAudit(mutationBoundary)
    tail.forEachIndexed { index, block ->
        if (block.sourceRange.start > 0 && source.lineIndentAt(block.sourceRange.start) > 0) {
            val preceding = tail.getOrNull(index - 1)
            if (preceding is ListBlock || preceding is BlockQuoteBlock) {
                return StructuralConsistencyReason.NestedContainer
            }
        }
    }
    tail.zipWithNext().forEach { (previous, current) ->
        if (
            previous is ListBlock && current is ListBlock &&
            previous.listKind == current.listKind
        ) {
            return StructuralConsistencyReason.LooseList
        }
        if (
            previous is CodeBlock && current is CodeBlock &&
            previous.isFenced == current.isFenced
        ) {
            return if (current.isFenced) {
                StructuralConsistencyReason.Fence
            } else {
                StructuralConsistencyReason.IndentedCode
            }
        }
    }
    return null
}

private fun MarkdownDocument.suspiciousRootEscapeWindowStart(
    source: String,
    mutationBoundary: Int = 0,
): Int? {
    val tail = blocks.tailRootsForEscapeAudit(mutationBoundary)
    tail.forEachIndexed { index, block ->
        if (block.sourceRange.start > 0 && source.lineIndentAt(block.sourceRange.start) > 0) {
            val preceding = tail.getOrNull(index - 1)
            if (preceding is ListBlock || preceding is BlockQuoteBlock) {
                return preceding.sourceRange.start
            }
        }
    }
    tail.zipWithNext().forEach { (previous, current) ->
        if (
            previous is ListBlock && current is ListBlock &&
                previous.listKind == current.listKind ||
            previous is CodeBlock && current is CodeBlock &&
            previous.isFenced == current.isFenced
        ) {
            return previous.sourceRange.start
        }
    }
    return null
}

private fun MarkdownBlock.structuralRiskReason(): StructuralConsistencyReason? {
    childBlocks.lastOrNull()?.structuralRiskReason()?.let { return it }
    return when (this) {
        is CodeBlock -> if (isFenced) {
            StructuralConsistencyReason.Fence
        } else {
            StructuralConsistencyReason.IndentedCode
        }

        is ListBlock,
        is ListItemBlock,
        -> StructuralConsistencyReason.LooseList

        is BlockQuoteBlock -> StructuralConsistencyReason.NestedContainer
        else -> null
    }
}

private data class StructuralNode(
    val id: BlockId,
    val parentId: BlockId?,
    val type: String,
    val sourceStart: Int,
    val metadata: String,
)

private fun MarkdownDocument.structurallyEquivalentTo(other: MarkdownDocument): Boolean =
    structuralNodes() == other.structuralNodes()

private fun MarkdownDocument.structurallyEquivalentToWindow(
    canonicalWindow: MarkdownDocument,
    windowStart: Int,
): Boolean {
    val candidateRoots = blocks.tailRootsFrom(windowStart)
    if (candidateRoots.any { it.sourceRange.start < windowStart }) return false
    return candidateRoots.map { it.structuralShape(windowStart) } ==
        canonicalWindow.blocks.map { it.structuralShape(0) }
}

private fun List<MarkdownBlock>.tailRootsFrom(sourceStart: Int): List<MarkdownBlock> {
    var first = size
    while (first > 0 && this[first - 1].sourceRange.endExclusive > sourceStart) first -= 1
    return subList(first, size)
}

private fun List<MarkdownBlock>.tailRootsForEscapeAudit(
    mutationBoundary: Int,
): List<MarkdownBlock> {
    var first = size
    while (
        first > 0 &&
        this[first - 1].sourceRange.endExclusive > mutationBoundary
    ) {
        first -= 1
    }
    // Include the stable root immediately before the mutation so an escaped list/quote child can
    // still be related back to its parent, regardless of how many roots arrived in one chunk.
    if (first > 0) first -= 1
    return subList(first, size)
}

private data class StructuralShape(
    val type: String,
    val relativeSourceStart: Int,
    val metadata: String,
    val children: List<StructuralShape>,
)

private fun MarkdownBlock.structuralShape(offset: Int): StructuralShape = StructuralShape(
    type = type.value,
    relativeSourceStart = sourceRange.start - offset,
    metadata = structuralMetadata(),
    children = childBlocks.map { it.structuralShape(offset) },
)

private fun MarkdownDocument.tailStructuralRootStart(
    reason: StructuralConsistencyReason,
): Int? = blocks.asReversed().firstOrNull { it.containsStructuralRisk(reason) }?.sourceRange?.start

private fun MarkdownBlock.containsStructuralRisk(reason: StructuralConsistencyReason): Boolean {
    val matches = when (reason) {
        StructuralConsistencyReason.Fence -> this is CodeBlock && isFenced
        StructuralConsistencyReason.IndentedCode -> this is CodeBlock && !isFenced
        StructuralConsistencyReason.LooseList -> this is ListBlock || this is ListItemBlock
        StructuralConsistencyReason.NestedContainer -> this is BlockQuoteBlock
        StructuralConsistencyReason.Terminal -> false
    }
    return matches || childBlocks.any { it.containsStructuralRisk(reason) }
}

private fun MarkdownDocument.structuralNodes(): List<StructuralNode> = buildList {
    fun append(block: MarkdownBlock, parentId: BlockId?) {
        add(
            StructuralNode(
                id = block.id,
                parentId = parentId,
                type = block.type.value,
                sourceStart = block.sourceRange.start,
                metadata = block.structuralMetadata(),
            ),
        )
        block.childBlocks.forEach { append(it, block.id) }
    }
    blocks.forEach { append(it, null) }
}

private fun MarkdownBlock.structuralMetadata(): String = when (this) {
    is HeadingBlock -> "level=$level"
    is ListBlock -> "kind=$listKind;start=$startNumber"
    is ListItemBlock -> "task=$taskState"
    is CodeBlock -> "fenced=$isFenced;language=${language.orEmpty()}"
    is TableBlock -> "alignments=${alignments.joinToString()}"
    is TableRowBlock -> "header=$isHeader"
    is ImageBlock -> "destination=${image.destination};title=${image.title.orEmpty()}"
    is MathBlock -> "delimiter=$delimiter"
    else -> ""
}

private fun String.startedContentAfterBlankLine(appendedStart: Int): Boolean {
    if (appendedStart >= length) return false
    val appended = substring(appendedStart)
    val firstContent = appended.indexOfFirst { !it.isWhitespace() }
    if (firstContent < 0) return false
    val absolute = appendedStart + firstContent
    val lineStart = maxOf(lastIndexOf('\n', absolute - 1), lastIndexOf('\r', absolute - 1)) + 1
    if (
        appendedStart > lineStart &&
        substring(lineStart, appendedStart).any { !it.isWhitespace() }
    ) {
        return false
    }
    if (lineStart == 0) return false
    var currentDelimiterStart = lineStart - 1
    if (
        this[currentDelimiterStart] == '\n' &&
        currentDelimiterStart > 0 &&
        this[currentDelimiterStart - 1] == '\r'
    ) {
        currentDelimiterStart -= 1
    }
    val previousLineEnd = currentDelimiterStart
    val previousLineStart = maxOf(
        lastIndexOf('\n', previousLineEnd - 1),
        lastIndexOf('\r', previousLineEnd - 1),
    ) + 1
    return substring(previousLineStart, previousLineEnd).isBlank()
}

private fun String.newFenceCandidateLineStart(previousSource: String): Int? {
    if (previousSource.length >= length) return null
    var lineStart = maxOf(previousSource.lastIndexOf('\n'), previousSource.lastIndexOf('\r')) + 1
    var candidate: Int? = null
    while (lineStart < length) {
        val lineEnd = indexOfAny(charArrayOf('\n', '\r'), lineStart)
            .let { if (it < 0) length else it }
        var markerStart = lineStart
        while (markerStart < lineEnd && this[markerStart].isWhitespace()) markerStart += 1
        val marker = getOrNull(markerStart)
        if (marker == '`' || marker == '~') {
            var markerEnd = markerStart
            while (markerEnd < lineEnd && this[markerEnd] == marker) markerEnd += 1
            if (markerEnd - markerStart >= 3 && markerStart + 2 >= previousSource.length) {
                candidate = lineStart
            }
        }
        if (lineEnd == length) break
        lineStart = lineEnd + 1
        if (this[lineEnd] == '\r' && getOrNull(lineStart) == '\n') lineStart += 1
    }
    return candidate
}

private fun String.completedBlankLineSince(previousLength: Int): Boolean {
    var delimiter = indexOfAny(charArrayOf('\n', '\r'), previousLength.coerceAtLeast(0))
    while (delimiter >= 0) {
        val lineStart = maxOf(
            lastIndexOf('\n', delimiter - 1),
            lastIndexOf('\r', delimiter - 1),
        ) + 1
        if (substring(lineStart, delimiter).isBlank()) return true
        delimiter = indexOfAny(charArrayOf('\n', '\r'), delimiter + 1)
    }
    return false
}

private fun String.firstLineBoundaryWasAppended(
    lineStart: Int,
    previousSource: String,
): Boolean {
    if (lineStart !in 0..previousSource.length) return false
    val previousBoundary = previousSource.indexOfAny(charArrayOf('\n', '\r'), lineStart)
    if (previousBoundary >= 0) return false
    return indexOfAny(charArrayOf('\n', '\r'), lineStart) >= previousSource.length
}

private fun String.lineIndentAt(offset: Int): Int {
    val safeOffset = offset.coerceIn(0, length)
    val lineStart = maxOf(
        lastIndexOf('\n', (safeOffset - 1).coerceAtLeast(0)),
        lastIndexOf('\r', (safeOffset - 1).coerceAtLeast(0)),
    ) + 1
    var cursor = lineStart
    while (cursor < length && (this[cursor] == ' ' || this[cursor] == '\t')) cursor += 1
    return cursor - lineStart
}

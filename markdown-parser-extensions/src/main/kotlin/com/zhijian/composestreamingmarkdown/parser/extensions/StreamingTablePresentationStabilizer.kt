package com.zhijian.composestreamingmarkdown.parser.extensions

import com.zhijian.composestreamingmarkdown.core.MarkdownBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownParseRequest
import com.zhijian.composestreamingmarkdown.core.MarkdownSourceMutation
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.TableBlock
import com.zhijian.composestreamingmarkdown.core.TableCellBlock
import com.zhijian.composestreamingmarkdown.core.TableRowBlock
import kotlinx.collections.immutable.toPersistentList

/** Low-cardinality evidence for parser and device acceptance tests. */
data class StreamingTablePresentationMetrics(
    val committedTables: Long = 0,
    val hiddenTailRevisions: Long = 0,
    val preventedTypeRegressions: Long = 0,
    val committedBodyRows: Long = 0,
    val terminalFlushes: Long = 0,
)

/**
 * Keeps the rightmost canonical GFM table structurally monotonic while its physical tail line is
 * incomplete. This is session-confined mutable parser state; returned documents remain deeply
 * immutable and contain no third-party AST objects.
 *
 * Before a parser has produced a canonical [TableBlock], pipe text remains readable. After that
 * commit, an unterminated physical row is intentionally hidden until a line break or terminal
 * request arrives. The canonical source and parser revision continue to advance during that
 * bounded presentation hold.
 */
class StreamingTablePresentationStabilizer {
    private var sessionId: String? = null
    private var previousSource: String = ""
    private var currentOpenLineStart: Int? = null
    private var committed: CommittedTable? = null

    var metrics: StreamingTablePresentationMetrics = StreamingTablePresentationMetrics()
        private set

    fun stabilize(
        request: MarkdownParseRequest,
        parsed: MarkdownDocument,
    ): MarkdownDocument {
        require(parsed.sourceLength == request.source.length) {
            "Parsed document must represent the complete canonical source"
        }

        val previousLength = previousSource.length
        val isAppendCompatible = request.isAppendCompatibleWith(sessionId, previousSource)
        if (sessionId != request.sessionId || !isAppendCompatible) {
            committed = null
        }

        val openLineStart = if (isAppendCompatible) {
            request.source.unterminatedLineStartAfter(
                appendedStart = previousLength,
                previousOpenLineStart = currentOpenLineStart,
            )
        } else {
            request.source.unterminatedLineStart()
        }
        currentOpenLineStart = openLineStart

        if (request.shouldCanonicalizeTail) {
            if (committed != null) {
                metrics = metrics.copy(terminalFlushes = metrics.terminalFlushes + 1)
            }
            rememberRequest(request)
            committed = null
            return parsed
        }

        val parsedTailTable = parsed.rightmostActiveTable(request.source, openLineStart)
        val current = committed

        val stabilized = when {
            current == null && parsedTailTable != null -> {
                val snapshot = normalizeCandidate(
                    source = request.source,
                    candidate = parsedTailTable,
                    openLineStart = openLineStart,
                    previous = null,
                )
                committed = CommittedTable(snapshot)
                val hiddenStart = snapshot.hiddenStart(openLineStart)
                metrics = metrics.copy(
                    committedTables = metrics.committedTables + 1,
                    hiddenTailRevisions = metrics.hiddenTailRevisions +
                        if (hiddenStart == null) 0 else 1,
                )
                parsed.rewriteCommittedTable(snapshot, hiddenStart = hiddenStart)
            }

            current != null -> stabilizeCommitted(
                request = request,
                parsed = parsed,
                parsedTailTable = parsedTailTable,
                openLineStart = openLineStart,
                current = current,
            )

            else -> parsed
        }

        rememberRequest(request)
        return stabilized
    }

    fun reset() {
        sessionId = null
        previousSource = ""
        currentOpenLineStart = null
        committed = null
        metrics = StreamingTablePresentationMetrics()
    }

    private fun stabilizeCommitted(
        request: MarkdownParseRequest,
        parsed: MarkdownDocument,
        parsedTailTable: TableBlock?,
        openLineStart: Int?,
        current: CommittedTable,
    ): MarkdownDocument {
        val canonicalCommittedTable = parsed.allBlocks()
            .filterIsInstance<TableBlock>()
            .firstOrNull { it.id == current.snapshot.id }
        if (
            parsedTailTable == null &&
            (
                canonicalCommittedTable != null ||
                    current.snapshot.hasDefinitiveClosure(request.source, openLineStart)
            )
        ) {
            committed = null
            return parsed
        }

        if (parsedTailTable != null && parsedTailTable.id != current.snapshot.id) {
            val snapshot = normalizeCandidate(
                source = request.source,
                candidate = parsedTailTable,
                openLineStart = openLineStart,
                previous = null,
            )
            committed = CommittedTable(snapshot)
            metrics = metrics.copy(committedTables = metrics.committedTables + 1)
            return parsed.rewriteCommittedTable(
                snapshot,
                hiddenStart = snapshot.hiddenStart(openLineStart),
            )
        }

        val candidate = parsedTailTable?.takeIf { it.id == current.snapshot.id }
        val snapshot = if (candidate == null) {
            current.snapshot
        } else {
            normalizeCandidate(
                source = request.source,
                candidate = candidate,
                openLineStart = openLineStart,
                previous = current.snapshot,
            )
        }

        if (snapshot.rows.size > current.snapshot.rows.size) {
            metrics = metrics.copy(
                committedBodyRows = metrics.committedBodyRows +
                    (snapshot.rows.size - current.snapshot.rows.size),
            )
        }
        committed = CommittedTable(snapshot)

        val hiddenStart = snapshot.hiddenStart(openLineStart)
        val blockAtAnchor = parsed.allBlocks().firstOrNull { it.id == snapshot.id }
        val preventedRegression = blockAtAnchor != null && blockAtAnchor !is TableBlock
        if (preventedRegression) {
            metrics = metrics.copy(
                preventedTypeRegressions = metrics.preventedTypeRegressions + 1,
            )
        }
        if (hiddenStart != null) {
            metrics = metrics.copy(hiddenTailRevisions = metrics.hiddenTailRevisions + 1)
        }
        return parsed.rewriteCommittedTable(snapshot, hiddenStart)
    }

    private fun normalizeCandidate(
        source: String,
        candidate: TableBlock,
        openLineStart: Int?,
        previous: TableBlock?,
    ): TableBlock {
        val visibleRows = if (openLineStart == null || candidate.rows.size == 1) {
            candidate.rows
        } else {
            candidate.rows.filter { row ->
                row.isHeader || row.sourceRange.endExclusive <= openLineStart
            }.toPersistentList()
        }
        val trimmed = if (visibleRows.size == candidate.rows.size) {
            candidate
        } else {
            val endExclusive = openLineStart
                ?.coerceIn(candidate.sourceRange.start + 1, source.length)
                ?: candidate.sourceRange.endExclusive
            candidate.copy(
                sourceRange = SourceRange(candidate.sourceRange.start, endExclusive),
                rows = visibleRows,
                sourceMarkdown = source.substring(candidate.sourceRange.start, endExclusive),
            )
        }

        if (previous == null) return trimmed
        if (
            previous.alignments != trimmed.alignments ||
            trimmed.rows.size < previous.rows.size ||
            !trimmed.rows.indices.take(previous.rows.size).all { index ->
                trimmed.rows[index].id == previous.rows[index].id
            }
        ) {
            return previous
        }
        if (trimmed.rows.size == previous.rows.size) return previous

        val previousRows = previous.rows.associateBy(TableRowBlock::id)
        val reusedRows = trimmed.rows.map { row ->
            previousRows[row.id]?.let { old -> reuseRow(old, row) } ?: row
        }.toPersistentList()
        return trimmed.copy(rows = reusedRows)
    }

    private fun reuseRow(previous: TableRowBlock, candidate: TableRowBlock): TableRowBlock {
        if (previous.isHeader != candidate.isHeader) return candidate
        val previousCells = previous.cells.associateBy(TableCellBlock::id)
        val reusedCells = candidate.cells.map { cell ->
            previousCells[cell.id]?.takeIf { it == cell } ?: cell
        }.toPersistentList()
        return if (
            previous.sourceRange == candidate.sourceRange &&
            previous.confidence == candidate.confidence &&
            previous.cells.size == reusedCells.size &&
            previous.cells.indices.all { previous.cells[it] === reusedCells[it] }
        ) {
            previous
        } else {
            candidate.copy(cells = reusedCells)
        }
    }

    private fun rememberRequest(request: MarkdownParseRequest) {
        sessionId = request.sessionId
        previousSource = request.source
    }

    private data class CommittedTable(val snapshot: TableBlock)
}

private fun MarkdownParseRequest.isAppendCompatibleWith(
    previousSessionId: String?,
    previousSource: String,
): Boolean {
    if (sessionId != previousSessionId) return false
    return when (val change = mutation) {
        MarkdownSourceMutation.Initial -> previousSource.isEmpty()
        is MarkdownSourceMutation.Append ->
            change.range.start == previousSource.length &&
                change.range.endExclusive == source.length

        MarkdownSourceMutation.Reparse -> source == previousSource
        // ReplaceSnapshot is permitted to remain on the append path only when it is a strict
        // prefix extension. This is the one mutation that must validate the existing prefix.
        MarkdownSourceMutation.Replace ->
            source.length >= previousSource.length && source.startsWith(previousSource)
    }
}

private fun TableBlock.hiddenStart(openLineStart: Int?): Int? = openLineStart?.takeIf { start ->
    start >= sourceRange.endExclusive
}

private fun String.unterminatedLineStart(): Int? {
    if (isEmpty() || last() == '\n' || last() == '\r') return null
    return maxOf(lastIndexOf('\n'), lastIndexOf('\r')) + 1
}

private fun String.unterminatedLineStartAfter(
    appendedStart: Int,
    previousOpenLineStart: Int?,
): Int? {
    if (appendedStart == length) return previousOpenLineStart
    var lineStart = previousOpenLineStart ?: appendedStart
    for (index in appendedStart until length) {
        if (this[index] == '\n' || this[index] == '\r') lineStart = index + 1
    }
    return if (last() == '\n' || last() == '\r') null else lineStart
}

private fun MarkdownDocument.rightmostActiveTable(
    source: String,
    openLineStart: Int?,
): TableBlock? = allBlocks()
    .filterIsInstance<TableBlock>()
    .filter { table -> table.isActiveAtSourceTail(source, openLineStart) }
    .maxByOrNull { table -> table.sourceRange.start }

private fun TableBlock.isActiveAtSourceTail(source: String, openLineStart: Int?): Boolean {
    val boundary = (openLineStart ?: source.length).coerceAtLeast(sourceRange.endExclusive)
    if (boundary > source.length || sourceRange.endExclusive > source.length) return false
    val between = source.substring(sourceRange.endExclusive, boundary)
    return between.isBlank() && !source.containsBlankPhysicalLineAfter(sourceRange.endExclusive, boundary)
}

private fun TableBlock.hasDefinitiveClosure(source: String, openLineStart: Int?): Boolean {
    val boundary = (openLineStart ?: source.length).coerceAtLeast(sourceRange.endExclusive)
    if (boundary > source.length || sourceRange.endExclusive > source.length) return true
    return source.containsBlankPhysicalLineAfter(sourceRange.endExclusive, boundary)
}

private fun String.containsBlankPhysicalLineAfter(start: Int, endExclusive: Int): Boolean {
    val contextualStart = if (
        start > 0 && (this[start - 1] == '\n' || this[start - 1] == '\r')
    ) {
        start - 1
    } else {
        start
    }
    return substring(contextualStart, endExclusive).containsBlankPhysicalLine()
}

private fun String.containsBlankPhysicalLine(): Boolean {
    var index = 0
    while (index < length) {
        if (this[index] != '\n' && this[index] != '\r') {
            index += 1
            continue
        }
        if (this[index] == '\r' && getOrNull(index + 1) == '\n') index += 1
        var next = index + 1
        while (next < length && (this[next] == ' ' || this[next] == '\t')) next += 1
        if (next < length && (this[next] == '\n' || this[next] == '\r')) return true
        index = next
    }
    return false
}

private fun MarkdownDocument.rewriteCommittedTable(
    snapshot: TableBlock,
    hiddenStart: Int?,
): MarkdownDocument {
    var replaced = false

    fun rewrite(block: MarkdownBlock): MarkdownBlock? {
        if (block.id == snapshot.id) {
            replaced = true
            return snapshot
        }
        if (hiddenStart != null && block.sourceRange.start >= hiddenStart) return null
        if (block.childBlocks.isEmpty()) return block

        val rewrittenChildren = block.childBlocks.mapNotNull(::rewrite).toPersistentList()
        return if (
            rewrittenChildren.size == block.childBlocks.size &&
            rewrittenChildren.indices.all { block.childBlocks[it] === rewrittenChildren[it] }
        ) {
            block
        } else {
            block.withChildBlocks(rewrittenChildren)
        }
    }

    val rewritten = blocks.mapNotNull(::rewrite).toMutableList()
    if (!replaced) {
        val overlappingIndex = rewritten.indexOfFirst { block ->
            snapshot.sourceRange.start in block.sourceRange.start until
                block.sourceRange.endExclusive.coerceAtLeast(block.sourceRange.start + 1)
        }
        if (overlappingIndex >= 0) {
            rewritten[overlappingIndex] = snapshot
        } else {
            val insertionIndex = rewritten.indexOfFirst {
                it.sourceRange.start > snapshot.sourceRange.start
            }.let { if (it < 0) rewritten.size else it }
            rewritten.add(insertionIndex, snapshot)
        }
    }
    return MarkdownDocument.of(rewritten, sourceLength)
}

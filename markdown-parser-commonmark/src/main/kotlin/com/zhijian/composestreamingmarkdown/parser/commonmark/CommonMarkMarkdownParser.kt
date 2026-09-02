package com.zhijian.composestreamingmarkdown.parser.commonmark

import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.MarkdownParseFeatures
import com.zhijian.composestreamingmarkdown.core.MarkdownParseLimits
import com.zhijian.composestreamingmarkdown.core.MarkdownParseRequest
import com.zhijian.composestreamingmarkdown.core.MarkdownParserFactory
import com.zhijian.composestreamingmarkdown.core.MarkdownParserSession
import com.zhijian.composestreamingmarkdown.core.MarkdownSourceMutation
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.UnsupportedBlock
import com.zhijian.composestreamingmarkdown.core.enforceMarkdownDocumentSafety
import com.zhijian.composestreamingmarkdown.core.inspectMarkdownSourceSafety
import com.zhijian.composestreamingmarkdown.core.markdownSafetyFallbackDocument
import com.zhijian.composestreamingmarkdown.parser.extensions.MarkdownMathScanner
import com.zhijian.composestreamingmarkdown.parser.extensions.StreamingTablePresentationStabilizer
import org.commonmark.Extension
import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser

/**
 * Explicit canonical fallback for environments where JetBrains Markdown cannot satisfy a gate.
 *
 * commonmark-java does not expose incremental parsing. Every request is therefore canonical and
 * independent; callers select this factory deliberately and never switch parsers within a session.
 */
class CommonMarkMarkdownParserFactory(
    private val features: MarkdownParseFeatures = MarkdownParseFeatures(),
    private val limits: MarkdownParseLimits = MarkdownParseLimits(),
) : MarkdownParserFactory {
    override fun createSession(): MarkdownParserSession =
        CommonMarkMarkdownParserSession(features, limits)
}

private class CommonMarkMarkdownParserSession(
    private val features: MarkdownParseFeatures,
    private val limits: MarkdownParseLimits,
) : MarkdownParserSession {
    private val extensions: List<Extension> = buildList {
        add(AutolinkExtension.create())
        add(StrikethroughExtension.builder().requireTwoTildes(true).build())
        add(TaskListItemsExtension.create())
        if (features.tables) add(TablesExtension.builder().maxCells(limits.maxTableCells).build())
    }
    private val parser = Parser.builder()
        .extensions(extensions)
        .includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES)
        .build()
    private val converter = CommonMarkAstConverter()
    private val mathScanner = MarkdownMathScanner(features.math, limits)
    private val tableStabilizer = StreamingTablePresentationStabilizer()
    private var currentSessionId: String? = null
    private var currentSourceLength: Int = 0
    private var previousMathSourceWasCandidateFree: Boolean = false

    override suspend fun parse(request: MarkdownParseRequest): MarkdownDocument {
        inspectMarkdownSourceSafety(request.source, request.safetyPolicy)?.let { violation ->
            return markdownSafetyFallbackDocument(request.source, violation)
        }
        val mutation = request.mutation
        val canScanOnlyAppendedMath = !request.shouldCanonicalizeTail &&
            currentSessionId == request.sessionId &&
            previousMathSourceWasCandidateFree &&
            mutation is MarkdownSourceMutation.Append &&
            mutation.range.start == currentSourceLength &&
            mutation.range.endExclusive == request.source.length
        val math = if (canScanOnlyAppendedMath) {
            mathScanner.scanAppendAfterCandidateFreePrefix(
                source = request.source,
                appendedStart = (mutation as MarkdownSourceMutation.Append).range.start,
            )
        } else {
            mathScanner.scan(request.source)
        }
        currentSessionId = request.sessionId
        currentSourceLength = request.source.length
        previousMathSourceWasCandidateFree = !math.hasPotentialDelimiter
        val root = try {
            parser.parse(math.parsingSource)
        } catch (error: IllegalArgumentException) {
            if (!error.isCommonMarkTableCellLimit()) throw error
            return tableStabilizer.stabilize(
                request,
                MarkdownDocument.of(
                    blocks = listOf(
                        UnsupportedBlock(
                            id = BlockId("b/0:0"),
                            sourceRange = SourceRange(0, request.source.length),
                            fallbackText = request.source,
                            syntaxName = "gfm_table_limit_exceeded",
                        ),
                    ),
                    sourceLength = request.source.length,
                ),
            )
        }
        val canonical = converter.convert(
            source = request.source,
            root = root,
            features = features,
            limits = limits,
            math = math,
            safetyPolicy = request.safetyPolicy,
        )
        val parsed = if (request.shouldCanonicalizeTail) {
            canonical
        } else {
            CommonMarkControlledTailSpeculator.transform(canonical, request.source)
        }
        return enforceMarkdownDocumentSafety(
            source = request.source,
            document = tableStabilizer.stabilize(request, parsed),
            policy = request.safetyPolicy,
        )
    }

    override fun close() {
        currentSessionId = null
        currentSourceLength = 0
        previousMathSourceWasCandidateFree = false
        tableStabilizer.reset()
    }
}

private fun IllegalArgumentException.isCommonMarkTableCellLimit(): Boolean =
    message?.contains("maximum number of cells reached", ignoreCase = true) == true

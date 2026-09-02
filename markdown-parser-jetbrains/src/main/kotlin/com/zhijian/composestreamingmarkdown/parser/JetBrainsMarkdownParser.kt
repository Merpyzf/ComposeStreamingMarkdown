package com.zhijian.composestreamingmarkdown.parser

import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownParseFeatures
import com.zhijian.composestreamingmarkdown.core.MarkdownParseLimits
import com.zhijian.composestreamingmarkdown.core.MarkdownParseRequest
import com.zhijian.composestreamingmarkdown.core.MarkdownParserFactory
import com.zhijian.composestreamingmarkdown.core.MarkdownParserSession
import com.zhijian.composestreamingmarkdown.core.MarkdownSourceMutation
import com.zhijian.composestreamingmarkdown.core.enforceMarkdownDocumentSafety
import com.zhijian.composestreamingmarkdown.core.inspectMarkdownSourceSafety
import com.zhijian.composestreamingmarkdown.core.markdownSafetyFallbackDocument
import com.zhijian.composestreamingmarkdown.parser.extensions.MarkdownMathScanner
import com.zhijian.composestreamingmarkdown.parser.extensions.StreamingTablePresentationStabilizer
import java.util.IdentityHashMap
import kotlin.coroutines.coroutineContext
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.EmptyStreamingMarkdownFile
import org.intellij.markdown.parser.MarkdownParser
import org.intellij.markdown.parser.StreamingMarkdownFile

enum class IncompleteMarkdownPolicy {
    Literal,
    ControlledInline,
}

data class JetBrainsMarkdownParserConfig(
    val incompleteMarkdownPolicy: IncompleteMarkdownPolicy =
        IncompleteMarkdownPolicy.ControlledInline,
    val features: MarkdownParseFeatures = MarkdownParseFeatures(),
    val limits: MarkdownParseLimits = MarkdownParseLimits(),
    val structuralDiagnostics: JetBrainsStructuralDiagnostics? = null,
)

fun interface JetBrainsStructuralDiagnostics {
    fun onSnapshot(snapshot: JetBrainsStructuralDiagnosticSnapshot)
}

data class JetBrainsStructuralDiagnosticSnapshot(
    val structuralChecks: Long,
    val correctiveRebuilds: Long,
    val windowChecks: Long,
    val fullCanonicalChecks: Long,
    val unexpectedTerminalCorrections: Long,
    val maxCanonicalCheckNanos: Long,
    val maxCheckedSourceLength: Int,
    val maxWindowCheckNanos: Long,
    val maxWindowCheckedSourceLength: Int,
    val activeStreamingWindowLength: Int,
    val parserSamples: Long,
    val totalMathScanNanos: Long,
    val maxMathScanNanos: Long,
    val totalIncrementalConversionNanos: Long,
    val maxIncrementalConversionNanos: Long,
    val totalStructuralGuardNanos: Long,
    val maxStructuralGuardNanos: Long,
    val totalTableStabilizerNanos: Long,
    val maxTableStabilizerNanos: Long,
)

/** Production parser factory backed by JetBrains Markdown's append-only unstable-tail parser. */
class JetBrainsMarkdownParserFactory(
    private val config: JetBrainsMarkdownParserConfig = JetBrainsMarkdownParserConfig(),
) : MarkdownParserFactory {
    override fun createSession(): MarkdownParserSession = JetBrainsMarkdownParserSession(config)
}

private class JetBrainsMarkdownParserSession(
    private val config: JetBrainsMarkdownParserConfig,
) : MarkdownParserSession {
    private val flavour = GFMFlavourDescriptor()
    private val cancellationToken = CoroutineCancellationToken()
    private val astConverter = JetBrainsMarkdownAstConverter()
    private val mathScanner = MarkdownMathScanner(config.features.math, config.limits)
    private val structuralConsistencyGuard = JetBrainsStructuralConsistencyGuard()
    private val tableStabilizer = StreamingTablePresentationStabilizer()
    private val stableBlockCache = IdentityHashMap<ASTNode, com.zhijian.composestreamingmarkdown.core.MarkdownBlock>()
    private var streamingFile: StreamingMarkdownFile = newStreamingFile()
    private var streamingSourceOffset: Int = 0
    private var streamingPrefixBlocks: PersistentList<com.zhijian.composestreamingmarkdown.core.MarkdownBlock> =
        persistentListOf()
    private var currentSessionId: String? = null
    private var currentParsingSource: String = ""
    private var previousMathSourceWasCandidateFree: Boolean = false
    private var requiresRebuild: Boolean = false
    private var parserTimingMetrics = JetBrainsParserTimingMetrics()

    override suspend fun parse(request: MarkdownParseRequest): MarkdownDocument {
        inspectMarkdownSourceSafety(request.source, request.safetyPolicy)?.let { violation ->
            return markdownSafetyFallbackDocument(request.source, violation)
        }
        val job = coroutineContext[Job]
        return cancellationToken.withJob(job) {
            try {
                val mutation = request.mutation
                val canScanOnlyAppendedMath = !request.shouldCanonicalizeTail &&
                    currentSessionId == request.sessionId &&
                    !requiresRebuild &&
                    previousMathSourceWasCandidateFree &&
                    mutation is MarkdownSourceMutation.Append &&
                    mutation.range.start >= currentParsingSource.length &&
                    mutation.range.endExclusive == request.source.length &&
                    request.source.startsWith(currentParsingSource)
                val mathStartedAt = System.nanoTime()
                val math = if (canScanOnlyAppendedMath) {
                    mathScanner.scanAppendAfterCandidateFreePrefix(
                        source = request.source,
                        appendedStart = currentParsingSource.length,
                    )
                } else {
                    mathScanner.scan(request.source)
                }
                parserTimingMetrics = parserTimingMetrics.recordMathScan(
                    System.nanoTime() - mathStartedAt,
                )
                previousMathSourceWasCandidateFree = !math.hasPotentialDelimiter
                val conversionStartedAt = System.nanoTime()
                val parsed = if (request.shouldCanonicalizeTail) {
                    canonicalParse(request, math)
                } else {
                    updateStreamingFile(request, math.parsingSource)
                    convertStreamingDocument(request)
                }
                parserTimingMetrics = parserTimingMetrics.recordConversion(
                    System.nanoTime() - conversionStartedAt,
                )
                val guardStartedAt = System.nanoTime()
                val guarded = structuralConsistencyGuard.stabilize(
                    request = request,
                    incremental = parsed,
                    canonicalParse = { canonicalParse(request, math) },
                    canonicalWindowParse = { startOffset ->
                        canonicalWindowParse(request, startOffset)
                    },
                )
                parserTimingMetrics = parserTimingMetrics.recordStructuralGuard(
                    System.nanoTime() - guardStartedAt,
                )
                val tableStartedAt = System.nanoTime()
                val stabilized = tableStabilizer.stabilize(request, guarded.document)
                parserTimingMetrics = parserTimingMetrics.recordTableStabilizer(
                    System.nanoTime() - tableStartedAt,
                )
                val nextStreamingWindowStart = guarded.correctionWindowStart
                    ?: guarded.validatedWindowStart?.takeIf { it > streamingSourceOffset }
                if (guarded.rebuildStreamingState || nextStreamingWindowStart != null) {
                    rebuildCanonicalWindow(
                        source = math.parsingSource,
                        windowStart = nextStreamingWindowStart ?: 0,
                        document = stabilized,
                    )
                }
                config.structuralDiagnostics?.onSnapshot(
                    structuralConsistencyGuard.metrics.toDiagnosticSnapshot(
                        activeStreamingWindowLength =
                            currentParsingSource.length - streamingSourceOffset,
                        parserTimingMetrics = parserTimingMetrics,
                    ),
                )
                enforceMarkdownDocumentSafety(
                    source = request.source,
                    document = stabilized,
                    policy = request.safetyPolicy,
                )
            } catch (cancelled: CancellationException) {
                requiresRebuild = true
                throw cancelled
            }
        }
    }

    private fun canonicalParse(
        request: MarkdownParseRequest,
        math: com.zhijian.composestreamingmarkdown.parser.extensions.MarkdownMathScanResult,
    ): MarkdownDocument {
        val tree = newParser().buildMarkdownTreeFromString(math.parsingSource)
        return astConverter.convert(
            source = request.source,
            topLevelNodes = tree.children,
            stableNodes = emptySet(),
            stableCache = null,
            allowSpeculation = !request.shouldCanonicalizeTail &&
                config.incompleteMarkdownPolicy == IncompleteMarkdownPolicy.ControlledInline,
            features = config.features,
            limits = config.limits,
            math = math,
            safetyPolicy = request.safetyPolicy,
        )
    }

    private fun canonicalWindowParse(
        request: MarkdownParseRequest,
        startOffset: Int,
    ): MarkdownDocument {
        val source = request.source.substring(startOffset)
        val math = MarkdownMathScanner(config.features.math, config.limits).scan(source)
        val tree = newParser().buildMarkdownTreeFromString(math.parsingSource)
        return astConverter.convert(
            source = source,
            topLevelNodes = tree.children,
            stableNodes = emptySet(),
            stableCache = null,
            allowSpeculation = config.incompleteMarkdownPolicy ==
                IncompleteMarkdownPolicy.ControlledInline,
            features = config.features,
            limits = config.limits,
            math = math,
            safetyPolicy = request.safetyPolicy,
        )
    }

    private fun convertStreamingDocument(request: MarkdownParseRequest): MarkdownDocument {
        val localSource = request.source.substring(streamingSourceOffset)
        val localMath = MarkdownMathScanner(config.features.math, config.limits).scan(localSource)
        val stableNodes = streamingFile.stableChildren
        val stableIdentitySet = java.util.Collections.newSetFromMap(
            IdentityHashMap<ASTNode, Boolean>(),
        ).apply { addAll(stableNodes) }
        val localDocument = astConverter.convert(
            source = localSource,
            topLevelNodes = streamingFile.children,
            stableNodes = stableIdentitySet,
            stableCache = stableBlockCache,
            allowSpeculation = config.incompleteMarkdownPolicy ==
                IncompleteMarkdownPolicy.ControlledInline,
            unstableStartOffset = streamingFile.unstableTail.minOfOrNull { it.startOffset },
            features = config.features,
            limits = config.limits,
            math = localMath,
            safetyPolicy = request.safetyPolicy,
        )
        if (streamingSourceOffset == 0) return localDocument
        val rebased = localDocument.rebaseCanonicalWindow(
            sourceOffset = streamingSourceOffset,
            fullSourceLength = request.source.length,
        )
        return MarkdownDocument.of(
            streamingPrefixBlocks + rebased.blocks,
            request.source.length,
        )
    }

    private fun updateStreamingFile(request: MarkdownParseRequest, parsingSource: String) {
        val sessionChanged = currentSessionId != request.sessionId
        val mutation = request.mutation
        val canAppend = !sessionChanged && !requiresRebuild &&
            mutation is MarkdownSourceMutation.Append &&
            currentParsingSource.length <= mutation.range.start &&
            mutation.range.endExclusive == parsingSource.length &&
            parsingSource.startsWith(currentParsingSource)

        when {
            canAppend -> {
                val range = (mutation as MarkdownSourceMutation.Append).range
                streamingFile.append(
                    parsingSource.subSequence(currentParsingSource.length, range.endExclusive),
                )
            }

            !sessionChanged && !requiresRebuild &&
                mutation == MarkdownSourceMutation.Reparse &&
                parsingSource == currentParsingSource -> Unit

            else -> rebuild(parsingSource)
        }

        currentSessionId = request.sessionId
        currentParsingSource = parsingSource
        requiresRebuild = false
    }

    private fun rebuild(source: String) {
        stableBlockCache.clear()
        streamingFile = newStreamingFile()
        streamingSourceOffset = 0
        streamingPrefixBlocks = persistentListOf()
        if (source.isNotEmpty()) streamingFile.append(source)
        currentParsingSource = source
    }

    private fun rebuildCanonicalWindow(
        source: String,
        windowStart: Int,
        document: MarkdownDocument,
    ) {
        val safeWindowStart = windowStart.takeIf { candidate ->
            candidate in 1..source.length &&
                document.blocks.none { block ->
                    block.sourceRange.start < candidate &&
                        block.sourceRange.endExclusive > candidate
                }
        } ?: run {
            rebuild(source)
            return
        }
        stableBlockCache.clear()
        streamingFile = newStreamingFile()
        streamingSourceOffset = safeWindowStart
        streamingPrefixBlocks = document.blocks
            .filter { it.sourceRange.endExclusive <= safeWindowStart }
            .toPersistentList()
        streamingFile.append(source.subSequence(safeWindowStart, source.length))
        currentParsingSource = source
        requiresRebuild = false
    }

    private fun newStreamingFile(): StreamingMarkdownFile =
        EmptyStreamingMarkdownFile(flavour, cancellationToken)

    private fun newParser(): MarkdownParser = MarkdownParser(
        flavour = flavour,
        assertionsEnabled = false,
        cancellationToken = cancellationToken,
    )

    override fun close() {
        stableBlockCache.clear()
        streamingSourceOffset = 0
        streamingPrefixBlocks = persistentListOf()
        currentSessionId = null
        currentParsingSource = ""
        previousMathSourceWasCandidateFree = false
        structuralConsistencyGuard.reset()
        tableStabilizer.reset()
        parserTimingMetrics = JetBrainsParserTimingMetrics()
        requiresRebuild = true
    }
}

private fun JetBrainsStructuralConsistencyMetrics.toDiagnosticSnapshot(
    activeStreamingWindowLength: Int,
    parserTimingMetrics: JetBrainsParserTimingMetrics,
): JetBrainsStructuralDiagnosticSnapshot = JetBrainsStructuralDiagnosticSnapshot(
    structuralChecks = structuralChecks,
    correctiveRebuilds = correctiveRebuilds,
    windowChecks = windowChecks,
    fullCanonicalChecks = fullCanonicalChecks,
    unexpectedTerminalCorrections = unexpectedTerminalCorrections,
    maxCanonicalCheckNanos = maxCanonicalCheckNanos,
    maxCheckedSourceLength = maxCheckedSourceLength,
    maxWindowCheckNanos = maxWindowCheckNanos,
    maxWindowCheckedSourceLength = maxWindowCheckedSourceLength,
    activeStreamingWindowLength = activeStreamingWindowLength,
    parserSamples = parserTimingMetrics.samples,
    totalMathScanNanos = parserTimingMetrics.totalMathScanNanos,
    maxMathScanNanos = parserTimingMetrics.maxMathScanNanos,
    totalIncrementalConversionNanos = parserTimingMetrics.totalIncrementalConversionNanos,
    maxIncrementalConversionNanos = parserTimingMetrics.maxIncrementalConversionNanos,
    totalStructuralGuardNanos = parserTimingMetrics.totalStructuralGuardNanos,
    maxStructuralGuardNanos = parserTimingMetrics.maxStructuralGuardNanos,
    totalTableStabilizerNanos = parserTimingMetrics.totalTableStabilizerNanos,
    maxTableStabilizerNanos = parserTimingMetrics.maxTableStabilizerNanos,
)

private data class JetBrainsParserTimingMetrics(
    val samples: Long = 0,
    val totalMathScanNanos: Long = 0,
    val maxMathScanNanos: Long = 0,
    val totalIncrementalConversionNanos: Long = 0,
    val maxIncrementalConversionNanos: Long = 0,
    val totalStructuralGuardNanos: Long = 0,
    val maxStructuralGuardNanos: Long = 0,
    val totalTableStabilizerNanos: Long = 0,
    val maxTableStabilizerNanos: Long = 0,
) {
    fun recordMathScan(elapsedNanos: Long): JetBrainsParserTimingMetrics = copy(
        samples = samples + 1,
        totalMathScanNanos = totalMathScanNanos + elapsedNanos,
        maxMathScanNanos = maxOf(maxMathScanNanos, elapsedNanos),
    )

    fun recordConversion(elapsedNanos: Long): JetBrainsParserTimingMetrics = copy(
        totalIncrementalConversionNanos = totalIncrementalConversionNanos + elapsedNanos,
        maxIncrementalConversionNanos = maxOf(maxIncrementalConversionNanos, elapsedNanos),
    )

    fun recordStructuralGuard(elapsedNanos: Long): JetBrainsParserTimingMetrics = copy(
        totalStructuralGuardNanos = totalStructuralGuardNanos + elapsedNanos,
        maxStructuralGuardNanos = maxOf(maxStructuralGuardNanos, elapsedNanos),
    )

    fun recordTableStabilizer(elapsedNanos: Long): JetBrainsParserTimingMetrics = copy(
        totalTableStabilizerNanos = totalTableStabilizerNanos + elapsedNanos,
        maxTableStabilizerNanos = maxOf(maxTableStabilizerNanos, elapsedNanos),
    )
}

private class CoroutineCancellationToken : CancellationToken {
    @Volatile
    private var job: Job? = null

    fun <T> withJob(job: Job?, block: () -> T): T {
        this.job = job
        return try {
            block()
        } finally {
            this.job = null
        }
    }

    override fun checkCancelled() {
        job?.ensureActive()
    }
}

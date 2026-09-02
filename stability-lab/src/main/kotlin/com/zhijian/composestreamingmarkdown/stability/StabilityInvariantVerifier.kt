package com.zhijian.composestreamingmarkdown.stability

import com.zhijian.composestreamingmarkdown.core.CodeBlock
import com.zhijian.composestreamingmarkdown.core.HeadingBlock
import com.zhijian.composestreamingmarkdown.core.InlineTextBlock
import com.zhijian.composestreamingmarkdown.core.ListBlock
import com.zhijian.composestreamingmarkdown.core.ListItemBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownParseFinalization
import com.zhijian.composestreamingmarkdown.core.MarkdownParseRequest
import com.zhijian.composestreamingmarkdown.core.MarkdownParserFactory
import com.zhijian.composestreamingmarkdown.core.MarkdownPlainTextSerializer
import com.zhijian.composestreamingmarkdown.core.MarkdownSourceMutation
import com.zhijian.composestreamingmarkdown.core.MarkdownUpdate
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.StreamingMarkdownSafetyPolicy
import com.zhijian.composestreamingmarkdown.core.StreamingMarkdownSession
import com.zhijian.composestreamingmarkdown.core.StreamingMarkdownSessionConfig
import com.zhijian.composestreamingmarkdown.core.StreamingPresentationCadencePolicy
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import com.zhijian.composestreamingmarkdown.core.TableBlock
import com.zhijian.composestreamingmarkdown.core.UnsupportedBlock
import com.zhijian.composestreamingmarkdown.parser.JetBrainsMarkdownParserFactory
import com.zhijian.composestreamingmarkdown.parser.commonmark.CommonMarkMarkdownParserFactory
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope

class StabilityInvariantVerifier(
    private val mutator: DeterministicMarkdownMutator = DeterministicMarkdownMutator(),
    private val safetyPolicy: StreamingMarkdownSafetyPolicy = StreamingMarkdownSafetyPolicy(),
) {
    suspend fun verify(
        case: StabilityCorpusCase,
        plan: StreamingReplayPlan,
    ): List<StabilityVerificationFailure> {
        val source = mutator.mutateSource(case.markdown, plan)
        val failures = mutableListOf<StabilityVerificationFailure>()
        val results = mutableMapOf<StabilityParserKind, VerificationResult>()
        parserFactories.forEach { (kind, factory) ->
            val result = runCatching { verifyParser(case.id, source, plan, factory) }
                .getOrElse {
                    failures += failure(case, plan, StabilityFailureCategory.ParserFailure, kind)
                    return@forEach
                }
            results[kind] = result
            failures += result.failures.map { category -> failure(case, plan, category, kind) }
        }

        if (case.supportsCrossParserComparison(plan)) {
            val primary = results[StabilityParserKind.JetBrains]?.terminalDocument
            val fallback = results[StabilityParserKind.CommonMark]?.terminalDocument
            if (primary != null && fallback != null &&
                !primary.isPublicSubsetEquivalentTo(fallback)
            ) {
                failures += failure(
                    case,
                    plan,
                    StabilityFailureCategory.PublicSubsetParserMismatch,
                    parser = null,
                )
            }
        }
        return failures
    }

    private suspend fun verifyParser(
        caseId: String,
        source: String,
        plan: StreamingReplayPlan,
        parserFactory: MarkdownParserFactory,
    ): VerificationResult = coroutineScope {
        val static = parseStatic(parserFactory, source)
        val sessionSequence = AtomicInteger(0)
        val session = newSession(parserFactory, this, sessionSequence)
        val chunks = mutator.chunks(source, plan)
        val failures = mutableSetOf<StabilityFailureCategory>()
        var cumulative = ""
        var lastRevision = 0L
        chunks.forEachIndexed { index, chunk ->
            cumulative += chunk
            val revision = when (plan.transport) {
                ReplayTransport.Append -> session.submit(MarkdownUpdate.Append(chunk))
                ReplayTransport.PrefixSnapshot -> session.submit(
                    MarkdownUpdate.ReplaceSnapshot(cumulative),
                )

                ReplayTransport.NonPrefixReplace -> {
                    if (index > 0 && index % 7 == 0) {
                        val replacement = if (cumulative.last() == '!') '?' else '!'
                        session.submit(
                            MarkdownUpdate.ReplaceSnapshot(cumulative.dropLast(1) + replacement),
                        )
                    }
                    session.submit(MarkdownUpdate.ReplaceSnapshot(cumulative))
                }
            }
            if (revision < lastRevision) failures += StabilityFailureCategory.StaleRevision
            lastRevision = revision
            if (index == chunks.lastIndex / 2) {
                applyMidStreamLifecycle(session, plan, cumulative)
                lastRevision = session.inputState.value.revision
            }
        }

        when (plan.finalization) {
            ReplayFinalization.Complete -> session.submit(MarkdownUpdate.Complete)
            ReplayFinalization.Cancel -> session.submit(MarkdownUpdate.Cancel)
            ReplayFinalization.Reset -> session.submit(MarkdownUpdate.Reset)
            ReplayFinalization.CompleteThenReset -> {
                val revision = session.submit(MarkdownUpdate.Complete)
                session.awaitRendered(revision)
                session.submit(MarkdownUpdate.Reset)
            }

            ReplayFinalization.SessionSwitch -> {
                session.submit(MarkdownUpdate.Reset)
                session.submit(MarkdownUpdate.ReplaceSnapshot(source))
                session.submit(MarkdownUpdate.Complete)
            }
        }

        val terminalState = when (plan.finalization) {
            ReplayFinalization.Reset,
            ReplayFinalization.CompleteThenReset,
            -> session.state.value
            else -> session.awaitTerminal()
        }
        if (session.metrics.value.maximumWaitingRequests > 1) {
            failures += StabilityFailureCategory.StaleRevision
        }

        val terminalDocument = terminalState.document
        if (plan.finalization == ReplayFinalization.Reset ||
            plan.finalization == ReplayFinalization.CompleteThenReset
        ) {
            if (terminalState.phase != StreamingSessionPhase.Idle || terminalDocument.blocks.isNotEmpty()) {
                failures += StabilityFailureCategory.StaleRevision
            }
        } else {
            if (terminalState.source != source) failures += StabilityFailureCategory.CharacterLoss
            failures += terminalDocument.invariantFailures(source)
            if (!terminalDocument.isStreamingEquivalentTo(static)) {
                failures += StabilityFailureCategory.StreamStaticMismatch
            }
        }
        session.close()
        VerificationResult(
            terminalDocument = if (terminalState.phase == StreamingSessionPhase.Idle) static else terminalDocument,
            failures = failures,
        )
    }

    private suspend fun parseStatic(
        parserFactory: MarkdownParserFactory,
        source: String,
    ): MarkdownDocument = parserFactory.createSession().use { parser ->
        parser.parse(
            MarkdownParseRequest(
                sessionId = "static",
                revision = 1,
                source = source,
                mutation = MarkdownSourceMutation.Reparse,
                finalization = MarkdownParseFinalization.Complete,
                safetyPolicy = safetyPolicy,
            ),
        )
    }

    private fun newSession(
        parserFactory: MarkdownParserFactory,
        scope: CoroutineScope,
        sequence: AtomicInteger,
    ): StreamingMarkdownSession = StreamingMarkdownSession(
        parserFactory = parserFactory,
        parentScope = scope,
        config = StreamingMarkdownSessionConfig(
            presentationCadence = StreamingPresentationCadencePolicy.Fixed(0),
            safetyPolicy = safetyPolicy,
        ),
        sessionIdFactory = { "replay-${sequence.incrementAndGet()}" },
    )

    private suspend fun applyMidStreamLifecycle(
        session: StreamingMarkdownSession,
        plan: StreamingReplayPlan,
        cumulative: String,
    ) {
        plan.lifecycleSteps.forEach { step ->
            when (step) {
                ReplayLifecycleStep.ResetMidStream,
                ReplayLifecycleStep.SessionSwitchMidStream,
                -> {
                    session.submit(MarkdownUpdate.Reset)
                    session.submit(MarkdownUpdate.ReplaceSnapshot(cumulative))
                }

                ReplayLifecycleStep.CancelMidStream -> {
                    session.submit(MarkdownUpdate.Cancel)
                    session.awaitTerminal()
                    session.submit(MarkdownUpdate.Reset)
                    session.submit(MarkdownUpdate.ReplaceSnapshot(cumulative))
                }

                ReplayLifecycleStep.None,
                ReplayLifecycleStep.SelectWhileStreaming,
                ReplayLifecycleStep.BackgroundAndResume,
                -> Unit
            }
        }
    }

    private fun MarkdownDocument.invariantFailures(source: String): Set<StabilityFailureCategory> {
        val failures = mutableSetOf<StabilityFailureCategory>()
        if (sourceLength != source.length) failures += StabilityFailureCategory.SourceLengthMismatch
        val ids = mutableSetOf<String>()
        allBlocks().forEach { block ->
            if (!ids.add(block.id.value)) failures += StabilityFailureCategory.DuplicateBlockId
            if (block.sourceRange.start < 0 ||
                block.sourceRange.endExclusive < block.sourceRange.start ||
                block.sourceRange.endExclusive > source.length
            ) {
                failures += StabilityFailureCategory.InvalidUtf16Range
            }
            if (block is InlineTextBlock) {
                block.content.nodes.forEach { inline ->
                    if (inline.sourceRange.endExclusive > source.length ||
                        inline.renderedRange.endExclusive > block.renderedText.length ||
                        inline.semanticRange.endExclusive > block.semanticText.length
                    ) {
                        failures += StabilityFailureCategory.InvalidUtf16Range
                    }
                }
            }
            if (block is UnsupportedBlock &&
                block.sourceRange.endExclusive <= source.length &&
                block.fallbackText != source.substring(
                    block.sourceRange.start,
                    block.sourceRange.endExclusive,
                )
            ) {
                failures += StabilityFailureCategory.UnsupportedFallbackMismatch
            }
        }
        return failures
    }

    private fun MarkdownDocument.isStreamingEquivalentTo(other: MarkdownDocument): Boolean =
        streamingSignature() == other.streamingSignature() &&
            MarkdownPlainTextSerializer.serialize(this) == MarkdownPlainTextSerializer.serialize(other)

    private fun MarkdownDocument.isPublicSubsetEquivalentTo(other: MarkdownDocument): Boolean =
        publicSubsetSignature() == other.publicSubsetSignature() &&
            MarkdownPlainTextSerializer.serialize(this) == MarkdownPlainTextSerializer.serialize(other)

    private fun MarkdownDocument.streamingSignature(): String = allBlocks().joinToString("\n") { block ->
        val metadata = when (block) {
            is HeadingBlock -> "h=${block.level}"
            is ListBlock -> "list=${block.listKind}:${block.startNumber}"
            is ListItemBlock -> "item=${block.taskState}"
            is CodeBlock -> "code=${block.language}:${block.isFenced}"
            is TableBlock -> "table=${block.columnCount}:${block.rows.size}"
            is UnsupportedBlock -> "fallback=${block.syntaxName}"
            else -> ""
        }
        "${block.type.value}|${block.id.value}|${block.sourceRange.start}:" +
            "${block.sourceRange.endExclusive}|${block.semanticText}|$metadata"
    }.sha256()

    private fun MarkdownDocument.publicSubsetSignature(): String =
        allBlocks().joinToString("\n") { block ->
            val metadata = when (block) {
                is HeadingBlock -> "h=${block.level}"
                is ListBlock -> "list=${block.listKind}:${block.startNumber}"
                is ListItemBlock -> "item=${block.taskState}"
                is CodeBlock -> "code=${block.language}:${block.isFenced}"
                is TableBlock -> "table=${block.columnCount}:${block.rows.size}"
                is UnsupportedBlock -> "fallback=${block.syntaxName}"
                else -> ""
            }
            "${block.type.value}|${block.semanticText}|$metadata"
        }.sha256()

    private fun StabilityCorpusCase.supportsCrossParserComparison(
        plan: StreamingReplayPlan,
    ): Boolean =
        StabilityTag.CommonMark in tags &&
            StabilityTag.Ambiguous !in tags &&
            StabilityTag.InvalidSyntax !in tags &&
            plan.sourceMutation == ReplaySourceMutation.Identity

    private fun failure(
        case: StabilityCorpusCase,
        plan: StreamingReplayPlan,
        category: StabilityFailureCategory,
        parser: StabilityParserKind?,
    ) = StabilityVerificationFailure(
        caseId = case.id,
        replayPlanId = plan.id,
        category = category,
        parser = parser,
    )

    private data class VerificationResult(
        val terminalDocument: MarkdownDocument,
        val failures: Set<StabilityFailureCategory>,
    )

    private companion object {
        val parserFactories = listOf(
            StabilityParserKind.JetBrains to JetBrainsMarkdownParserFactory(),
            StabilityParserKind.CommonMark to CommonMarkMarkdownParserFactory(),
        )
    }
}

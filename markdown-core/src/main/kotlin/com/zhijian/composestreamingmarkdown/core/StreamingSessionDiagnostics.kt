package com.zhijian.composestreamingmarkdown.core

/** Fixed, low-cardinality work categories used by release traces and repeatable benchmarks. */
enum class StreamingSessionWorkStage {
    SourceUpdate,
    Parse,
    Diff,
}

data class StreamingSessionDiagnosticSample(
    val stage: StreamingSessionWorkStage,
    val revision: Long,
    val durationNanos: Long,
)

/**
 * Optional diagnostics hook. Product behavior must not depend on this observer.
 *
 * Start and finish callbacks may occur on different threads, so platform integrations should use
 * asynchronous trace sections rather than thread-local synchronous sections.
 */
interface StreamingSessionDiagnostics {
    fun onStageStarted(stage: StreamingSessionWorkStage, revision: Long) = Unit
    fun onStageFinished(sample: StreamingSessionDiagnosticSample) = Unit
    fun onStabilitySignal(signal: MarkdownStabilitySignal) = Unit
}

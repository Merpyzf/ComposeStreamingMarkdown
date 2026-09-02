package com.zhijian.composestreamingmarkdown.stability

class StabilityFailureMinimizer(
    private val verifier: StabilityInvariantVerifier = StabilityInvariantVerifier(),
) {
    suspend fun minimize(
        original: StabilityCorpusCase,
        originalPlan: StreamingReplayPlan,
    ): MinimizedStabilityFailure {
        val originalFailures = verifier.verify(original, originalPlan)
        require(originalFailures.isNotEmpty()) { "The requested case does not currently fail" }
        val target = originalFailures.first().fingerprint()
        var markdown = original.markdown
        var plan = originalPlan

        markdown = minimizeParts(markdown, target, plan) { source ->
            source.split(Regex("\\n[ \\t]*\\n"))
        }
        markdown = minimizeParts(markdown, target, plan) { source -> source.lines() }
        markdown = shortenLines(markdown, target, plan)
        plan = simplifyPlan(markdown, target, plan)

        val minimized = original.copy(
            id = "regression-${markdown.sha256().take(16)}",
            sourceSha256 = markdown.sha256(),
            markdown = markdown,
            origin = StabilityCaseOrigin.MinimizedRegression,
        )
        repeat(3) {
            require(verifier.verify(minimized, plan).any { it.fingerprint() == target }) {
                "Minimized failure is not reproducible"
            }
        }
        return MinimizedStabilityFailure(minimized, plan, target)
    }

    private suspend fun minimizeParts(
        source: String,
        target: FailureFingerprint,
        plan: StreamingReplayPlan,
        split: (String) -> List<String>,
    ): String {
        var parts = split(source)
        if (parts.size <= 1) return source
        var granularity = 2
        while (parts.size >= 2) {
            val chunkSize = ((parts.size + granularity - 1) / granularity).coerceAtLeast(1)
            var reduced = false
            var start = 0
            while (start < parts.size) {
                val candidateParts = parts.toMutableList().apply {
                    subList(start, (start + chunkSize).coerceAtMost(size)).clear()
                }
                val candidate = candidateParts.joinToString("\n\n").ifEmpty { " " }
                if (failsAs(candidate, plan, target)) {
                    parts = candidateParts
                    reduced = true
                    granularity = (granularity - 1).coerceAtLeast(2)
                    break
                }
                start += chunkSize
            }
            if (!reduced) {
                if (granularity >= parts.size) break
                granularity = (granularity * 2).coerceAtMost(parts.size)
            }
        }
        return parts.joinToString("\n\n").ifEmpty { " " }
    }

    private suspend fun shortenLines(
        source: String,
        target: FailureFingerprint,
        plan: StreamingReplayPlan,
    ): String {
        val lines = source.lines().toMutableList()
        for (index in lines.indices) {
            var current = lines[index]
            while (current.length > 1) {
                val candidateLine = current.take((current.length + 1) / 2)
                val candidate = lines.toMutableList().also { it[index] = candidateLine }
                    .joinToString("\n")
                if (!failsAs(candidate, plan, target)) break
                current = candidateLine
                lines[index] = current
            }
        }
        return lines.joinToString("\n")
    }

    private suspend fun simplifyPlan(
        source: String,
        target: FailureFingerprint,
        original: StreamingReplayPlan,
    ): StreamingReplayPlan {
        val candidates = listOf(
            original.copy(lifecycleSteps = listOf(ReplayLifecycleStep.None)),
            original.copy(chunking = ReplayChunking.Fixed48),
            original.copy(transport = ReplayTransport.Append),
            original.copy(cadenceMillis = 0),
            original.copy(finalization = ReplayFinalization.Complete),
        )
        var plan = original
        candidates.forEach { candidate ->
            val combined = candidate.copy(
                lifecycleSteps = if (candidate.lifecycleSteps != original.lifecycleSteps) {
                    candidate.lifecycleSteps
                } else {
                    plan.lifecycleSteps
                },
                chunking = if (candidate.chunking != original.chunking) candidate.chunking else plan.chunking,
                transport = if (candidate.transport != original.transport) candidate.transport else plan.transport,
                cadenceMillis = if (candidate.cadenceMillis != original.cadenceMillis) {
                    candidate.cadenceMillis
                } else {
                    plan.cadenceMillis
                },
                finalization = if (candidate.finalization != original.finalization) {
                    candidate.finalization
                } else {
                    plan.finalization
                },
            )
            if (failsAs(source, combined, target)) plan = combined
        }
        return plan
    }

    private suspend fun failsAs(
        markdown: String,
        plan: StreamingReplayPlan,
        target: FailureFingerprint,
    ): Boolean {
        if (markdown.length > 65_536 || !markdown.hasValidUtf16()) return false
        val candidate = StabilityCorpusCase(
            id = "candidate-${markdown.sha256().take(16)}",
            sourceSha256 = markdown.sha256(),
            markdown = markdown,
            tags = setOf(StabilityTag.Ambiguous),
            validity = StabilityCaseValidity.Mixed,
            origin = StabilityCaseOrigin.MinimizedRegression,
        )
        return verifier.verify(candidate, plan).any { it.fingerprint() == target }
    }
}

data class MinimizedStabilityFailure(
    val case: StabilityCorpusCase,
    val replayPlan: StreamingReplayPlan,
    val fingerprint: FailureFingerprint,
)

data class FailureFingerprint(
    val category: StabilityFailureCategory,
    val parser: StabilityParserKind?,
)

private fun StabilityVerificationFailure.fingerprint() = FailureFingerprint(category, parser)

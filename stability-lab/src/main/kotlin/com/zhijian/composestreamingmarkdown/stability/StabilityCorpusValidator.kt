package com.zhijian.composestreamingmarkdown.stability

import com.zhijian.composestreamingmarkdown.core.StreamingMarkdownSafetyPolicy

data class CorpusValidationIssue(
    val caseId: String,
    val category: CorpusValidationCategory,
)

enum class CorpusValidationCategory {
    DuplicateId,
    DuplicateSource,
    InvalidUtf16,
    EmptySource,
    SourceLimitExceeded,
    InvalidChecksum,
}

class StabilityCorpusValidator(
    private val safetyPolicy: StreamingMarkdownSafetyPolicy = StreamingMarkdownSafetyPolicy(),
) {
    fun validate(cases: List<StabilityCorpusCase>): List<CorpusValidationIssue> {
        val issues = mutableListOf<CorpusValidationIssue>()
        val ids = mutableSetOf<String>()
        val hashes = mutableSetOf<String>()
        cases.forEach { case ->
            if (!ids.add(case.id)) issues += issue(case, CorpusValidationCategory.DuplicateId)
            if (!hashes.add(case.sourceSha256)) {
                issues += issue(case, CorpusValidationCategory.DuplicateSource)
            }
            if (case.markdown.isEmpty()) issues += issue(case, CorpusValidationCategory.EmptySource)
            if (!case.markdown.hasValidUtf16()) {
                issues += issue(case, CorpusValidationCategory.InvalidUtf16)
            }
            if (case.markdown.length > safetyPolicy.maxSourceUtf16Units) {
                issues += issue(case, CorpusValidationCategory.SourceLimitExceeded)
            }
            if (case.sourceSha256 != case.markdown.sha256()) {
                issues += issue(case, CorpusValidationCategory.InvalidChecksum)
            }
        }
        return issues
    }

    private fun issue(case: StabilityCorpusCase, category: CorpusValidationCategory) =
        CorpusValidationIssue(caseId = case.id, category = category)
}

internal fun String.hasValidUtf16(): Boolean {
    var index = 0
    while (index < length) {
        val value = this[index]
        when {
            value.isHighSurrogate() -> {
                if (index + 1 >= length || !this[index + 1].isLowSurrogate()) return false
                index += 2
            }

            value.isLowSurrogate() -> return false
            else -> index += 1
        }
    }
    return true
}

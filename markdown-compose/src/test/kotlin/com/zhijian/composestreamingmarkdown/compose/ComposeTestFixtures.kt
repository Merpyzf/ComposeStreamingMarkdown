package com.zhijian.composestreamingmarkdown.compose

import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.DocumentDiffer
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownDocumentState
import com.zhijian.composestreamingmarkdown.core.MotionPlan
import com.zhijian.composestreamingmarkdown.core.MotionPlanner
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase

internal fun composeParagraphDocument(text: String): MarkdownDocument = if (text.isEmpty()) {
    MarkdownDocument.Empty
} else {
    MarkdownDocument.of(
        blocks = listOf(
            ParagraphBlock(
                id = BlockId("paragraph-0"),
                sourceRange = SourceRange(0, text.length),
                content = InlineContent.plain(text),
            ),
        ),
        sourceLength = text.length,
    )
}
internal fun initialComposeState(): MarkdownDocumentState = MarkdownDocumentState(
    sessionId = "session",
    revision = 0,
    documentRevision = 0,
    source = "",
    document = MarkdownDocument.Empty,
    diff = null,
    motionPlan = MotionPlan.empty(0),
    phase = StreamingSessionPhase.Idle,
)

internal fun transitionState(
    previous: MarkdownDocumentState,
    text: String,
    revision: Long,
    phase: StreamingSessionPhase = StreamingSessionPhase.Streaming,
): MarkdownDocumentState {
    val diff = DocumentDiffer().diff(previous.document, composeParagraphDocument(text))
    return previous.copy(
        revision = revision,
        documentRevision = revision,
        source = text,
        document = diff.document,
        diff = diff,
        motionPlan = MotionPlanner().plan(revision, diff),
        phase = phase,
    )
}

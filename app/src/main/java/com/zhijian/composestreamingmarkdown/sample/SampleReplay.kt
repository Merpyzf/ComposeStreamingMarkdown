package com.zhijian.composestreamingmarkdown.sample

import com.zhijian.composestreamingmarkdown.core.MarkdownUpdate
import com.zhijian.composestreamingmarkdown.compose.StreamingFollowState
import java.text.BreakIterator
import java.util.Locale

internal enum class SamplePlaybackMode {
    Static,
    Streaming,
}

internal enum class SamplePlaybackState {
    Idle,
    Playing,
    Paused,
    Completed,
}

internal enum class SampleUpdateTransport {
    Append,
    ReplaceSnapshot,
}

internal data class SampleReplayProfile(
    val intervalMillis: Long,
    val graphemesPerChunk: Int,
    val flushAtNewline: Boolean,
    val transport: SampleUpdateTransport,
) {
    init {
        require(intervalMillis >= 0) { "intervalMillis must be non-negative" }
        require(graphemesPerChunk > 0) { "graphemesPerChunk must be positive" }
    }

    fun update(accumulated: String, chunk: String): MarkdownUpdate = when (transport) {
        SampleUpdateTransport.Append -> MarkdownUpdate.Append(chunk)
        SampleUpdateTransport.ReplaceSnapshot -> MarkdownUpdate.ReplaceSnapshot(accumulated)
    }
}

internal enum class SampleReplaySpeed(
    val profile: SampleReplayProfile,
) {
    Slow(SampleReplayProfile(160, 8, true, SampleUpdateTransport.Append)),
    Normal(SampleReplayProfile(48, 18, true, SampleUpdateTransport.Append)),
    Fast(SampleReplayProfile(12, 64, true, SampleUpdateTransport.Append)),
    ;

    companion object {
        fun fromExternalValue(value: String?): SampleReplaySpeed? =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
    }
}

internal fun streamGraphemeChunks(
    text: String,
    targetGraphemeCount: Int,
    flushAtNewline: Boolean,
): List<String> {
    require(targetGraphemeCount > 0) { "targetGraphemeCount must be positive" }
    val iterator = BreakIterator.getCharacterInstance(Locale.getDefault()).apply { setText(text) }
    val result = mutableListOf<String>()
    var chunkStart = 0
    var graphemeCount = 0
    var boundary = iterator.next()
    while (boundary != BreakIterator.DONE) {
        graphemeCount += 1
        val reachedNewline = flushAtNewline && boundary > 0 && text[boundary - 1] == '\n'
        if (graphemeCount >= targetGraphemeCount || reachedNewline) {
            result += text.substring(chunkStart, boundary)
            chunkStart = boundary
            graphemeCount = 0
        }
        boundary = iterator.next()
    }
    if (chunkStart < text.length) result += text.substring(chunkStart)
    return result
}

internal fun nextReturnToLatestAreaVisibility(
    currentlyVisible: Boolean,
    followState: StreamingFollowState,
): Boolean = when (followState) {
    is StreamingFollowState.PausedByUser,
    StreamingFollowState.ReturningToLatest,
    -> true
    is StreamingFollowState.UserInteracting -> currentlyVisible
    StreamingFollowState.Following,
    StreamingFollowState.Disabled,
    -> false
}

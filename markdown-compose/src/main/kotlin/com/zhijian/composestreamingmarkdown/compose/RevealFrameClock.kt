package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue

@Stable
class RevealFrameClock internal constructor(initialTimeMillis: Long) {
    var nowMillis by mutableLongStateOf(initialTimeMillis)
        internal set

    /** Advances exactly once for each Compose frame callback, independently of millisecond time. */
    var frameEpoch by mutableLongStateOf(0L)
        internal set

    var durationScale by mutableFloatStateOf(1f)
        internal set
}

fun interface RevealTimeSource {
    fun nowMillis(): Long

    /** Maps a Compose frame timestamp into the same monotonic timebase as [nowMillis]. */
    fun frameTimeMillis(frameTimeNanos: Long): Long = nowMillis()
}

object SystemRevealTimeSource : RevealTimeSource {
    override fun nowMillis(): Long = System.nanoTime() / 1_000_000L

    override fun frameTimeMillis(frameTimeNanos: Long): Long = frameTimeNanos / 1_000_000L
}

package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.runtime.Stable
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow

sealed interface StreamingFollowState {
    data object Following : StreamingFollowState

    data class UserInteracting(
        val originWasFollowing: Boolean,
        val hasUnseenContent: Boolean,
    ) : StreamingFollowState

    data class PausedByUser(val hasUnseenContent: Boolean) : StreamingFollowState

    data object ReturningToLatest : StreamingFollowState

    data object Disabled : StreamingFollowState
}

internal sealed interface StreamingFollowCommand {
    data object PassiveFollow : StreamingFollowCommand
    data object StopProgrammaticScroll : StreamingFollowCommand
    data object ReturnToLatest : StreamingFollowCommand
    data object FinalFlush : StreamingFollowCommand
}

/**
 * Scroll ownership state machine for streaming conversation UIs.
 *
 * Geometry changes alone cannot resume following. A paused controller only resumes after a
 * user-driven scroll ends inside the resume threshold or after an explicit ReturnToLatest action.
 */
@Stable
class StreamingFollowController(
    enabled: Boolean = true,
    initiallyAtEnd: Boolean = true,
) {
    private val _state = MutableStateFlow<StreamingFollowState>(
        when {
            !enabled -> StreamingFollowState.Disabled
            initiallyAtEnd -> StreamingFollowState.Following
            else -> StreamingFollowState.PausedByUser(hasUnseenContent = false)
        },
    )
    // Ownership-changing commands must never be overwritten by a later passive target update.
    private val commandChannel = Channel<StreamingFollowCommand>(Channel.UNLIMITED)
    private val passiveCommandPending = AtomicBoolean(false)
    private var lastContentVersion: Long = Long.MIN_VALUE
    private var lastGeometryVersion: Long = Long.MIN_VALUE

    val state: StateFlow<StreamingFollowState> = _state.asStateFlow()
    internal val commands: Flow<StreamingFollowCommand> = commandChannel.receiveAsFlow().onEach { command ->
        if (command == StreamingFollowCommand.PassiveFollow) passiveCommandPending.set(false)
    }

    fun setEnabled(enabled: Boolean, isAtEnd: Boolean) {
        if (!enabled) {
            _state.value = StreamingFollowState.Disabled
            commandChannel.trySend(StreamingFollowCommand.StopProgrammaticScroll)
            return
        }
        if (_state.value is StreamingFollowState.Disabled) {
            _state.value = if (isAtEnd) {
                StreamingFollowState.Following
            } else {
                StreamingFollowState.PausedByUser(hasUnseenContent = false)
            }
        }
    }

    fun onUserScrollStart() {
        val current = _state.value
        if (current is StreamingFollowState.Disabled || current is StreamingFollowState.UserInteracting) return
        val unseen = when (current) {
            is StreamingFollowState.PausedByUser -> current.hasUnseenContent
            is StreamingFollowState.UserInteracting -> current.hasUnseenContent
            else -> false
        }
        _state.value = StreamingFollowState.UserInteracting(
            originWasFollowing = current is StreamingFollowState.Following,
            hasUnseenContent = unseen,
        )
        commandChannel.trySend(StreamingFollowCommand.StopProgrammaticScroll)
    }

    /** Text selection is an explicit reading takeover and must stop passive scrolling. */
    fun onTextSelectionStart() {
        val current = _state.value
        if (current is StreamingFollowState.Disabled) return
        val unseen = when (current) {
            is StreamingFollowState.PausedByUser -> current.hasUnseenContent
            is StreamingFollowState.UserInteracting -> current.hasUnseenContent
            else -> false
        }
        _state.value = StreamingFollowState.PausedByUser(hasUnseenContent = unseen)
        commandChannel.trySend(StreamingFollowCommand.StopProgrammaticScroll)
    }

    fun onUserScrollEnd(
        distanceToEndPx: Float,
        resumeThresholdPx: Float,
        pauseThresholdPx: Float,
    ) {
        require(resumeThresholdPx >= 0f) { "resumeThresholdPx must be non-negative" }
        require(pauseThresholdPx > resumeThresholdPx) {
            "pauseThresholdPx must be greater than resumeThresholdPx"
        }
        val current = _state.value as? StreamingFollowState.UserInteracting ?: return
        val next = when {
            distanceToEndPx <= resumeThresholdPx -> StreamingFollowState.Following
            distanceToEndPx >= pauseThresholdPx ->
                StreamingFollowState.PausedByUser(current.hasUnseenContent)

            current.originWasFollowing -> StreamingFollowState.Following
            else -> StreamingFollowState.PausedByUser(current.hasUnseenContent)
        }
        _state.value = next
        if (
            next is StreamingFollowState.Following &&
            (current.hasUnseenContent || distanceToEndPx > 0f)
        ) {
            sendFinalFlush()
        }
    }

    fun onContentChanged(contentVersion: Long) {
        if (contentVersion == lastContentVersion) return
        lastContentVersion = contentVersion
        when (val current = _state.value) {
            StreamingFollowState.Following -> Unit

            is StreamingFollowState.PausedByUser ->
                _state.value = current.copy(hasUnseenContent = true)

            is StreamingFollowState.UserInteracting ->
                _state.value = current.copy(hasUnseenContent = true)

            StreamingFollowState.ReturningToLatest,
            StreamingFollowState.Disabled,
            -> Unit
        }
    }

    /** Retargets a follower after passive layout changes without creating an unread-content badge. */
    fun onContentGeometryChanged(geometryVersion: Long) {
        if (geometryVersion == lastGeometryVersion) return
        lastGeometryVersion = geometryVersion
        if (_state.value is StreamingFollowState.Following) {
            requestPassiveFollow()
        }
    }

    fun returnToLatest() {
        if (_state.value is StreamingFollowState.Disabled) return
        _state.value = StreamingFollowState.ReturningToLatest
        commandChannel.trySend(StreamingFollowCommand.ReturnToLatest)
    }

    fun onReturnToLatestFinished(distanceToEndPx: Float, resumeThresholdPx: Float) {
        if (_state.value !is StreamingFollowState.ReturningToLatest) return
        if (distanceToEndPx <= resumeThresholdPx) {
            _state.value = StreamingFollowState.Following
        } else {
            commandChannel.trySend(StreamingFollowCommand.ReturnToLatest)
        }
    }

    fun onGenerationComplete() {
        if (_state.value is StreamingFollowState.Following) {
            sendFinalFlush()
        }
    }

    fun reset(enabled: Boolean = true, initiallyAtEnd: Boolean = true) {
        lastContentVersion = Long.MIN_VALUE
        lastGeometryVersion = Long.MIN_VALUE
        _state.value = when {
            !enabled -> StreamingFollowState.Disabled
            initiallyAtEnd -> StreamingFollowState.Following
            else -> StreamingFollowState.PausedByUser(hasUnseenContent = false)
        }
        commandChannel.trySend(StreamingFollowCommand.StopProgrammaticScroll)
    }

    private fun requestPassiveFollow() {
        if (!passiveCommandPending.compareAndSet(false, true)) return
        if (commandChannel.trySend(StreamingFollowCommand.PassiveFollow).isFailure) {
            passiveCommandPending.set(false)
        }
    }

    private fun sendFinalFlush() {
        commandChannel.trySend(StreamingFollowCommand.FinalFlush)
    }

    val hasUnseenContent: Boolean
        get() = when (val current = _state.value) {
            is StreamingFollowState.PausedByUser -> current.hasUnseenContent
            is StreamingFollowState.UserInteracting -> current.hasUnseenContent
            else -> false
        }
}

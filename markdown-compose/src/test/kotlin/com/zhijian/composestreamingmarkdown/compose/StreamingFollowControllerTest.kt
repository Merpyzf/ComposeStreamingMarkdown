package com.zhijian.composestreamingmarkdown.compose

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamingFollowControllerTest {
    @Test
    fun `content passively follows until user takes ownership`() = runTest {
        val controller = StreamingFollowController()
        val passive = async { controller.commands.first() }
        runCurrent()

        controller.onContentChanged(1)
        controller.onContentGeometryChanged(1)
        assertEquals(StreamingFollowCommand.PassiveFollow, passive.await())

        val stop = async { controller.commands.first() }
        runCurrent()
        controller.onUserScrollStart()
        assertEquals(StreamingFollowCommand.StopProgrammaticScroll, stop.await())
        assertTrue(controller.state.value is StreamingFollowState.UserInteracting)

        controller.onUserScrollEnd(
            distanceToEndPx = 100f,
            resumeThresholdPx = 24f,
            pauseThresholdPx = 48f,
        )
        assertEquals(
            StreamingFollowState.PausedByUser(hasUnseenContent = false),
            controller.state.value,
        )
    }

    @Test
    fun `paused content never resumes from geometry alone and records unseen content`() {
        val controller = StreamingFollowController(initiallyAtEnd = false)

        controller.onContentChanged(1)
        controller.onContentChanged(2)

        assertEquals(
            StreamingFollowState.PausedByUser(hasUnseenContent = true),
            controller.state.value,
        )
        assertTrue(controller.hasUnseenContent)
    }

    @Test
    fun `second user scroll to bottom resumes and flushes unseen content`() = runTest {
        val controller = StreamingFollowController(initiallyAtEnd = false)
        controller.onContentChanged(1)
        controller.onUserScrollStart()
        controller.onUserScrollEnd(8f, resumeThresholdPx = 24f, pauseThresholdPx = 48f)

        assertEquals(StreamingFollowState.Following, controller.state.value)
        assertFalse(controller.hasUnseenContent)
        assertEquals(StreamingFollowCommand.StopProgrammaticScroll, controller.commands.first())
        assertEquals(StreamingFollowCommand.FinalFlush, controller.commands.first())
    }

    @Test
    fun `hysteresis preserves the state from which interaction began`() {
        val following = StreamingFollowController(initiallyAtEnd = true)
        following.onUserScrollStart()
        following.onUserScrollEnd(32f, resumeThresholdPx = 24f, pauseThresholdPx = 48f)
        assertEquals(StreamingFollowState.Following, following.state.value)

        val paused = StreamingFollowController(initiallyAtEnd = false)
        paused.onUserScrollStart()
        paused.onUserScrollEnd(32f, resumeThresholdPx = 24f, pauseThresholdPx = 48f)
        assertTrue(paused.state.value is StreamingFollowState.PausedByUser)
    }

    @Test
    fun `completion flushes following but never pulls a paused reader`() = runTest {
        val following = StreamingFollowController()
        following.onGenerationComplete()
        assertEquals(StreamingFollowCommand.FinalFlush, following.commands.first())

        val paused = StreamingFollowController(initiallyAtEnd = false)
        paused.onGenerationComplete()
        assertTrue(paused.state.value is StreamingFollowState.PausedByUser)
    }

    @Test
    fun `explicit return retries until the viewport reaches the resume threshold`() = runTest {
        val controller = StreamingFollowController(initiallyAtEnd = false)

        controller.returnToLatest()
        assertEquals(StreamingFollowState.ReturningToLatest, controller.state.value)
        assertEquals(StreamingFollowCommand.ReturnToLatest, controller.commands.first())

        controller.onReturnToLatestFinished(distanceToEndPx = 40f, resumeThresholdPx = 24f)
        assertEquals(StreamingFollowCommand.ReturnToLatest, controller.commands.first())
        assertEquals(StreamingFollowState.ReturningToLatest, controller.state.value)

        controller.onReturnToLatestFinished(distanceToEndPx = 8f, resumeThresholdPx = 24f)
        assertEquals(StreamingFollowState.Following, controller.state.value)
    }

    @Test
    fun `passive targets are conflated while one command is waiting for the effect`() = runTest {
        val controller = StreamingFollowController()
        val commands = controller.commands.produceIn(this)

        controller.onContentChanged(1)
        controller.onContentChanged(2)
        controller.onContentGeometryChanged(1)
        controller.onContentGeometryChanged(2)
        runCurrent()

        assertEquals(StreamingFollowCommand.PassiveFollow, commands.receive())
        assertTrue(commands.tryReceive().isFailure)

        controller.onContentChanged(3)
        controller.onContentGeometryChanged(3)
        runCurrent()
        assertEquals(StreamingFollowCommand.PassiveFollow, commands.receive())
        commands.cancel()
    }

    @Test
    fun `content changes only mark unread while geometry wakes passive motion`() = runTest {
        val controller = StreamingFollowController()
        val commands = controller.commands.produceIn(this)

        controller.onContentChanged(1)
        runCurrent()
        assertTrue(commands.tryReceive().isFailure)

        controller.onContentGeometryChanged(1)
        controller.onGenerationComplete()
        runCurrent()

        assertEquals(StreamingFollowCommand.PassiveFollow, commands.receive())
        assertEquals(StreamingFollowCommand.FinalFlush, commands.receive())
        commands.cancel()
    }

    @Test
    fun `text selection takes reading ownership and never auto resumes`() = runTest {
        val controller = StreamingFollowController()
        val commands = controller.commands.produceIn(this)

        controller.onTextSelectionStart()
        runCurrent()

        assertEquals(
            StreamingFollowState.PausedByUser(hasUnseenContent = false),
            controller.state.value,
        )
        assertEquals(StreamingFollowCommand.StopProgrammaticScroll, commands.receive())

        controller.onContentChanged(1)
        controller.onContentGeometryChanged(1)
        runCurrent()
        assertEquals(
            StreamingFollowState.PausedByUser(hasUnseenContent = true),
            controller.state.value,
        )
        assertTrue(commands.tryReceive().isFailure)
        commands.cancel()
    }
}

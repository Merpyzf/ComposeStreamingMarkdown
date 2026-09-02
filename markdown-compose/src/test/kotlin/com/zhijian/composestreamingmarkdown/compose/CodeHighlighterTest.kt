package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.animation.core.LinearEasing
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeHighlighterTest {
    @Test
    fun `highlights use valid end-exclusive UTF-16 ranges`() = runTest {
        val code = "val answer = \"ok\""
        val session = HighlightsCodeHighlighterFactory().create(
            language = "kotlin",
            palette = DefaultCodeHighlightPalette,
        )

        val spans = session.highlight(code)

        assertTrue(spans.isNotEmpty())
        spans.forEach { span ->
            assertTrue(span.range.start in 0 until code.length)
            assertTrue(span.range.endExclusive in 1..code.length)
            assertTrue(span.range.start < span.range.endExclusive)
            assertTrue(code.substring(span.range.start, span.range.endExclusive).isNotEmpty())
        }
        assertTrue(
            spans.any { span ->
                code.substring(span.range.start, span.range.endExclusive) == "val"
            },
        )
    }

    @Test
    fun `unknown language remains plain`() = runTest {
        val session = HighlightsCodeHighlighterFactory().create(
            language = "made-up-language",
            palette = DefaultCodeHighlightPalette,
        )

        assertEquals(emptyList<CodeHighlightSpan>(), session.highlight("some code"))
    }

    @Test
    fun `cache preserves old prefix colors only for a strict append`() {
        val cache = CodeHighlightCache()
        val oldKey = CodeHighlightCacheKey(
            sessionId = "session",
            blockId = BlockId("code"),
            contentVersion = 1,
            language = "kotlin",
            palette = DefaultCodeHighlightPalette,
        )
        val span = CodeHighlightSpan(RenderedRange(0, 3), Color.Red)
        cache.synchronize("session", setOf(oldKey.blockId))
        cache.put(oldKey, "val", listOf(span))
        val nextKey = oldKey.copy(contentVersion = 2)

        assertEquals(
            listOf(span),
            cache.visibleFor(nextKey, "val answer", TextContentUpdate.Append(RenderedRange(3, 10))),
        )
        assertTrue(
            cache.visibleFor(nextKey, "fun answer", TextContentUpdate.Replace).isEmpty(),
        )
    }

    @Test
    fun `cache never exposes an entry from a previous session before synchronization`() {
        val cache = CodeHighlightCache()
        val oldKey = CodeHighlightCacheKey(
            sessionId = "session-a",
            blockId = BlockId("shared-code"),
            contentVersion = 1,
            language = "kotlin",
            palette = DefaultCodeHighlightPalette,
        )
        val span = CodeHighlightSpan(RenderedRange(0, 3), Color.Red)
        cache.synchronize("session-a", setOf(oldKey.blockId))
        cache.put(oldKey, "val", listOf(span))
        val newSessionKey = oldKey.copy(sessionId = "session-b")

        assertTrue(cache.visibleFor(newSessionKey, "val", TextContentUpdate.Initial).isEmpty())
        assertTrue(!cache.hasExact(newSessionKey, "val"))
    }

    @Test
    fun `stale asynchronous result cannot replace the current code revision`() {
        assertTrue(
            isCurrentCodeHighlightRequest(
                requestedVersion = 2,
                requestedCode = "val old = 1",
                currentVersion = 2,
                currentCode = "val old = 1",
            ),
        )
        assertTrue(
            !isCurrentCodeHighlightRequest(
                requestedVersion = 2,
                requestedCode = "val old = 1",
                currentVersion = 3,
                currentCode = "val current = 2",
            ),
        )
    }

    @Test
    fun `highlight transition never changes text and settles to the latest style`() = runTest {
        val initial = AnnotatedString("val answer = 42")
        val highlighted = AnnotatedString.Builder(initial).apply {
            addStyle(
                androidx.compose.ui.text.SpanStyle(color = Color.Blue),
                start = 0,
                end = 3,
            )
        }.toAnnotatedString()
        val state = CodeHighlightTransitionState(initial)

        withContext(AdvancingFrameClock()) {
            state.transitionTo(
                value = highlighted,
                durationMillis = 120,
                easing = LinearEasing,
                animated = true,
            )
        }

        assertEquals(initial.text, state.foreground.text)
        assertEquals(highlighted, state.foreground)
        assertEquals(null, state.previous)
        assertEquals(1f, state.progress.value, 0.0001f)
    }

    @Test
    fun `disabled highlight motion commits without a visual queue`() = runTest {
        val state = CodeHighlightTransitionState(AnnotatedString("old"))
        val latest = AnnotatedString("new")

        state.transitionTo(
            value = latest,
            durationMillis = 120,
            easing = LinearEasing,
            animated = false,
        )

        assertEquals(latest, state.foreground)
        assertEquals(null, state.previous)
    }

    private class AdvancingFrameClock : MonotonicFrameClock {
        private var frameNanos = 0L

        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
            frameNanos += 16_666_667L
            return onFrame(frameNanos)
        }
    }
}

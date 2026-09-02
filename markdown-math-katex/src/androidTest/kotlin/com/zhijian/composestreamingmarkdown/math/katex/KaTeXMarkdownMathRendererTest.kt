package com.zhijian.composestreamingmarkdown.math.katex

import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.zhijian.composestreamingmarkdown.compose.MathRenderRequest
import com.zhijian.composestreamingmarkdown.compose.MathRenderResult
import com.zhijian.composestreamingmarkdown.compose.MarkdownResourceOwner
import com.zhijian.composestreamingmarkdown.compose.MarkdownResourceRequestId
import com.zhijian.composestreamingmarkdown.compose.MarkdownResourceScopeId
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.MarkdownMathDisplayMode
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KaTeXMarkdownMathRendererTest {
    @Test
    fun offlineRendererProducesBitmapAndCachesEquivalentRequest() = runBlocking {
        val renderer = KaTeXMarkdownMathRenderer(
            ApplicationProvider.getApplicationContext(),
        )
        try {
            val request = request("x^2 + y^2 = z^2")

            val first = renderer.render(request) as MathRenderResult.Success
            val second = renderer.render(request) as MathRenderResult.Success

            assertTrue(first.artifact.widthPx > 0)
            assertTrue(first.artifact.heightPx > 0)
            assertTrue(first.artifact.baselinePx > 0f)
            assertTrue(first.artifact.baselinePx < first.artifact.heightPx.toFloat())
            val pixels = first.artifact.image.toPixelMap()
            assertTrue(
                (0 until pixels.height).any { y ->
                    (0 until pixels.width).any { x -> pixels[x, y].alpha > 0.03f }
                },
            )
            assertEquals(request.latex, first.artifact.accessibilityText)
            assertTrue(first.artifact === second.artifact)
        } finally {
            renderer.close()
        }
    }

    @Test
    fun invalidKatexFallsBackWithoutHtmlArtifact() = runBlocking {
        val renderer = KaTeXMarkdownMathRenderer(
            ApplicationProvider.getApplicationContext(),
        )
        try {
            assertTrue(renderer.render(request("\\notARealCommand{")) is MathRenderResult.Failure)
        } finally {
            renderer.close()
        }
    }

    @Test
    fun requestCancellationIsIsolatedByScopeAndCannotPolluteTheNextFormula() = runBlocking {
        val renderer = KaTeXMarkdownMathRenderer(
            ApplicationProvider.getApplicationContext(),
        )
        try {
            val sharedBlockId = BlockId("shared-math")
            val cancelledRequest = request(
                latex = "\\sum_{i=0}^{800} \\frac{x_i^2}{i + 1}",
                scopeId = "scope-a",
                sessionId = "session-a",
                blockId = sharedBlockId,
            )
            val survivingRequest = request(
                latex = "\\int_0^1 x^3 \\, dx",
                scopeId = "scope-b",
                sessionId = "session-b",
                blockId = sharedBlockId,
            )
            val cancelled = async { renderer.render(cancelledRequest) }
            val surviving = async { renderer.render(survivingRequest) }
            waitUntil { renderer.diagnostics().activeRequests >= 2 }

            renderer.cancel(cancelledRequest.requestId)

            val cancelledResult = runCatching { cancelled.await() }
            val survivingResult = surviving.await()
            assertTrue(cancelledResult.exceptionOrNull() is CancellationException)
            assertTrue(survivingResult is MathRenderResult.Success)
            assertEquals(
                survivingRequest.latex,
                (survivingResult as MathRenderResult.Success).artifact.accessibilityText,
            )
            waitUntil {
                val diagnostics = renderer.diagnostics()
                diagnostics.activeRequests == 0 && diagnostics.waitingRequests == 0 &&
                    diagnostics.webViewInstances in 1..2
            }
            assertTrue(renderer.diagnostics().cancellationCount >= 1)
        } finally {
            renderer.close()
        }
    }

    @Test
    fun memoryCacheCanBeClearedWithoutInvalidatingAnAlreadyReturnedArtifact() = runBlocking {
        val renderer = KaTeXMarkdownMathRenderer(
            ApplicationProvider.getApplicationContext(),
        )
        try {
            val first = renderer.render(request("\\frac{a}{b}")) as MathRenderResult.Success
            assertTrue(renderer.diagnostics().cacheEntries >= 1)

            renderer.clearMemoryCache()

            assertEquals(0, renderer.diagnostics().cacheEntries)
            assertEquals(0, renderer.diagnostics().cacheBytes)
            assertTrue(first.artifact.widthPx > 0)
            assertTrue(first.artifact.image.width > 0)
            assertTrue(renderer.render(request("\\frac{a}{b}")) is MathRenderResult.Success)
        } finally {
            renderer.close()
        }
    }

    @Test
    fun repeatedSessionReuseKeepsWebViewsCacheAndManagedMemoryBounded() = runBlocking {
        assumeTrue(Build.MODEL.contains("Pixel 3a", ignoreCase = true))
        val renderer = KaTeXMarkdownMathRenderer(
            ApplicationProvider.getApplicationContext(),
        )
        try {
            val formulas = listOf("x^2", "\\frac{a}{b}", "\\int_0^1 x dx", "e^{i\\pi}+1=0")
            formulas.forEach { latex ->
                assertTrue(renderer.render(request(latex)) is MathRenderResult.Success)
            }
            forceGc()
            val baselineBytes = usedManagedHeapBytes()

            repeat(20) { sessionIndex ->
                val cycleRequests = formulas.mapIndexed { formulaIndex, latex ->
                    request(
                        latex = latex,
                        scopeId = "scope-$sessionIndex",
                        sessionId = "session-$sessionIndex",
                        generation = formulaIndex.toLong(),
                    )
                }
                cycleRequests.forEach { cycleRequest ->
                    val result = renderer.render(
                        cycleRequest,
                    )
                    assertTrue(result is MathRenderResult.Success)
                }
                // Mirrors a presentation Reset: request ownership ends while the shared renderer
                // and its bounded cache remain alive for the next session.
                cycleRequests.forEach { cycleRequest ->
                    renderer.cancel(cycleRequest.requestId)
                }
            }
            forceGc()
            val retainedBytes = (usedManagedHeapBytes() - baselineBytes).coerceAtLeast(0L)
            val diagnostics = renderer.diagnostics()
            println("CSM_KATEX_MEMORY retainedBytes=$retainedBytes diagnostics=$diagnostics")

            assertTrue("retained=$retainedBytes", retainedBytes <= 5L * 1024 * 1024)
            assertEquals(0, diagnostics.activeRequests)
            assertEquals(0, diagnostics.waitingRequests)
            assertTrue(diagnostics.webViewInstances in 1..2)
            assertTrue(diagnostics.cacheEntries <= 128)
            assertTrue(diagnostics.cacheBytes <= 16 * 1024 * 1024)
        } finally {
            renderer.close()
        }
    }

    @Test
    fun pixel3aColdAndPrewarmedRenderingStayInsideTheDeclaredEnvelope() = runBlocking {
        assumeTrue(Build.MODEL.contains("Pixel 3a", ignoreCase = true))
        val renderer = KaTeXMarkdownMathRenderer(
            ApplicationProvider.getApplicationContext(),
        )
        try {
            val coldMillis = elapsedMillis {
                assertTrue(renderer.render(request("\\int_0^1 x^2 \\, dx")) is MathRenderResult.Success)
            }
            val warmMillis = (1..10).map { index ->
                elapsedMillis {
                    assertTrue(
                        renderer.render(request("x_{$index}^2 + y_{$index}^2"))
                            is MathRenderResult.Success,
                    )
                }
            }
            val warmP95 = warmMillis.sorted()[
                (ceil(warmMillis.size * 0.95).toInt() - 1).coerceAtLeast(0)
            ]
            println("CSM_KATEX_PERF coldMs=$coldMillis warmMs=$warmMillis warmP95Ms=$warmP95")

            assertTrue("cold=$coldMillis ms", coldMillis <= 1_000L)
            assertTrue("warmP95=$warmP95 ms", warmP95 <= 100L)
        } finally {
            renderer.close()
        }
    }

    private fun request(
        latex: String,
        scopeId: String = "test-scope",
        sessionId: String = "test-session",
        blockId: BlockId = BlockId("math-test"),
        generation: Long = 0L,
    ) = MathRenderRequest(
        requestId = MarkdownResourceRequestId(
            owner = MarkdownResourceOwner(
                scopeId = MarkdownResourceScopeId(scopeId),
                sessionId = sessionId,
                blockId = blockId,
                localId = latex,
            ),
            generation = generation,
        ),
        contentVersion = 1,
        latex = latex,
        displayMode = MarkdownMathDisplayMode.Inline,
        maxWidthPx = 1080,
        textSizePx = 48f,
        foreground = Color.Black,
        darkTheme = false,
    )

    private suspend fun elapsedMillis(block: suspend () -> Unit): Long {
        val started = SystemClock.elapsedRealtimeNanos()
        block()
        return (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000L
    }

    private suspend fun waitUntil(
        timeoutMillis: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Timed out waiting for renderer state" }
            delay(8)
        }
    }

    private suspend fun forceGc() {
        repeat(3) {
            Runtime.getRuntime().gc()
            System.runFinalization()
            delay(50)
        }
    }

    private fun usedManagedHeapBytes(): Long =
        Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
}

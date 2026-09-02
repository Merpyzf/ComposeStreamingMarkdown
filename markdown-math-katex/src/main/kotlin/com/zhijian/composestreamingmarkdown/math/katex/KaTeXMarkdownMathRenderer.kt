package com.zhijian.composestreamingmarkdown.math.katex

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.ui.graphics.asImageBitmap
import androidx.webkit.WebViewAssetLoader
import com.zhijian.composestreamingmarkdown.compose.MathRenderArtifact
import com.zhijian.composestreamingmarkdown.compose.MathRenderRequest
import com.zhijian.composestreamingmarkdown.compose.MathRenderResult
import com.zhijian.composestreamingmarkdown.compose.MarkdownMathRenderer
import com.zhijian.composestreamingmarkdown.compose.MarkdownMathRendererDiagnostics
import com.zhijian.composestreamingmarkdown.compose.MarkdownResourceOwner
import com.zhijian.composestreamingmarkdown.compose.MarkdownResourceRequestId
import com.zhijian.composestreamingmarkdown.compose.MarkdownResourceScopeId
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.MarkdownMathDisplayMode
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Offline KaTeX renderer backed by a bounded two-WebView pool.
 *
 * It never installs a JavaScript bridge. Every expression is passed as a JSON value to repository
 * code loaded from WebViewAssetLoader, then captured into an immutable bitmap artifact.
 */
class KaTeXMarkdownMathRenderer(
    context: Context,
    private val poolSize: Int = 2,
    private val maxCacheEntries: Int = 128,
    private val maxCacheBytes: Int = 16 * 1024 * 1024,
) : MarkdownMathRenderer, AutoCloseable {
    private val appContext = context.applicationContext
    private val pool = Channel<KaTeXSlot>(capacity = poolSize)
    private val initializationMutex = Mutex()
    private val cache = ArtifactCache(maxCacheEntries, maxCacheBytes)
    private val activeJobs = ConcurrentHashMap<MarkdownResourceRequestId, MutableSet<Job>>()
    private val lifecycleScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val waitingRequests = AtomicInteger(0)
    private val liveSlots = AtomicInteger(0)
    private val replacementCount = AtomicLong(0L)
    private val cancellationCount = AtomicLong(0L)
    private val discardedResultCount = AtomicLong(0L)
    private var initialized = false
    private var secondarySlotReady = false
    private var secondaryWarmupJob: Job? = null
    private var closed = false

    init {
        require(poolSize in 1..2) { "KaTeX WebView pool must contain one or two instances" }
        require(maxCacheEntries > 0 && maxCacheBytes > 0)
    }

    override suspend fun render(request: MathRenderRequest): MathRenderResult {
        if (closed) return MathRenderResult.Failure("renderer_closed")
        val job = currentCoroutineContext()[Job]
        val requestJobs = job?.let { register(request.requestId, it) }
        val key = KaTeXCacheKey(request)
        return try {
            cache[key]?.let { return MathRenderResult.Success(it) }
            withContext(Dispatchers.Main.immediate) {
                check(!closed) { "KaTeX renderer is closed" }
                ensureInitialized()
                renderWithRetry(request, key, allowRetry = true).also {
                    scheduleSecondarySlotInitialization()
                }
            }
        } catch (cancelled: CancellationException) {
            cancellationCount.incrementAndGet()
            throw cancelled
        } catch (error: Throwable) {
            MathRenderResult.Failure(error.message ?: error.javaClass.simpleName)
        } finally {
            if (job != null && requestJobs != null) {
                unregister(request.requestId, requestJobs, job)
            }
        }
    }

    private fun register(
        requestId: MarkdownResourceRequestId,
        job: Job,
    ): MutableSet<Job> =
        activeJobs.computeIfAbsent(requestId) { ConcurrentHashMap.newKeySet() }
            .also { it += job }

    private fun unregister(
        requestId: MarkdownResourceRequestId,
        jobs: MutableSet<Job>,
        job: Job,
    ) {
        jobs -= job
        if (jobs.isEmpty()) activeJobs.remove(requestId, jobs)
    }

    private suspend fun renderWithRetry(
        request: MathRenderRequest,
        key: KaTeXCacheKey,
        allowRetry: Boolean,
    ): MathRenderResult {
        val slot = acquireSlot()
        var reusable = true
        return try {
            val artifact = slot.render(request)
            // Cancellation may race with the JavaScript callback. Never publish or cache a result
            // after this concrete request has been superseded by another generation.
            currentCoroutineContext().ensureActive()
            cache.put(key, artifact)
            MathRenderResult.Success(artifact)
        } catch (timeout: TimeoutCancellationException) {
            reusable = false
            destroyTrackedSlot(slot)
            scheduleSlotReplacement()
            if (allowRetry && !closed) {
                renderWithRetry(request, key, allowRetry = false)
            } else {
                MathRenderResult.Failure(timeout.message ?: "KaTeX render timed out")
            }
        } catch (cancelled: CancellationException) {
            // evaluateJavascript itself cannot be interrupted safely. A cancelled slot may still
            // receive the old callback, so it must never return to the shared pool.
            reusable = false
            destroyTrackedSlot(slot)
            scheduleSlotReplacement()
            throw cancelled
        } catch (error: Throwable) {
            reusable = !slot.broken
            if (slot.broken) {
                destroyTrackedSlot(slot)
                scheduleSlotReplacement()
                if (allowRetry && !closed) {
                    renderWithRetry(request, key, allowRetry = false)
                } else {
                    MathRenderResult.Failure(error.message ?: error.javaClass.simpleName)
                }
            } else {
                MathRenderResult.Failure(error.message ?: error.javaClass.simpleName)
            }
        } finally {
            if (reusable) {
                if (closed || pool.trySend(slot).isFailure) destroyTrackedSlot(slot)
            }
        }
    }

    private suspend fun acquireSlot(): KaTeXSlot {
        waitingRequests.incrementAndGet()
        return try {
            pool.receive()
        } finally {
            waitingRequests.decrementAndGet()
        }
    }

    private suspend fun ensureInitialized() {
        if (initialized) return
        initializationMutex.withLock {
            if (initialized) return
            pool.send(createTrackedSlot())
            initialized = true
        }
    }

    private fun scheduleSecondarySlotInitialization() {
        if (poolSize == 1 || secondarySlotReady || closed) return
        secondaryWarmupJob?.cancel()
        secondaryWarmupJob = lifecycleScope.launch {
            // Do not make Chromium page loading or JIT warm-up compete with a burst of formulas.
            // The already-hot first slot remains available; pool expansion happens only after the
            // resource pipeline has been quiet for one second.
            delay(SECONDARY_SLOT_WARMUP_IDLE_MILLIS)
            initializationMutex.withLock {
                while (!closed && liveSlots.get() < poolSize) {
                    var pendingSlot: KaTeXSlot? = null
                    try {
                        val slot = createTrackedSlot()
                        pendingSlot = slot
                        slot.warmUp()
                        if (!closed) {
                            pool.send(slot)
                            pendingSlot = null
                            secondarySlotReady = liveSlots.get() >= poolSize
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        // One ready slot remains available. A failed optional warm-up must not make
                        // the renderer unavailable or delay the formula already shown to the user.
                    } finally {
                        pendingSlot?.let(::destroyTrackedSlot)
                    }
                }
            }
        }
    }

    private suspend fun createTrackedSlot(): KaTeXSlot {
        val slot = KaTeXSlot(
            context = appContext,
            onDiscardedResult = discardedResultCount::incrementAndGet,
        )
        return try {
            slot.awaitReady()
            liveSlots.incrementAndGet()
            slot
        } catch (error: Throwable) {
            slot.destroy()
            throw error
        }
    }

    private fun destroyTrackedSlot(slot: KaTeXSlot) {
        if (slot.destroy()) liveSlots.decrementAndGet()
    }

    private fun scheduleSlotReplacement() {
        if (closed || !initialized) return
        lifecycleScope.launch {
            initializationMutex.withLock {
                val targetSize = if (secondarySlotReady) poolSize else 1
                while (!closed && liveSlots.get() < targetSize) {
                    var replacement: KaTeXSlot? = null
                    try {
                        replacement = createTrackedSlot()
                        pool.send(replacement)
                        replacement = null
                        replacementCount.incrementAndGet()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        return@withLock
                    } finally {
                        replacement?.let(::destroyTrackedSlot)
                    }
                }
            }
        }
    }

    override fun cancel(requestId: MarkdownResourceRequestId) {
        activeJobs.remove(requestId)?.toList()?.forEach(Job::cancel)
    }

    override fun clearMemoryCache() {
        cache.clear()
    }

    override fun diagnostics(): MarkdownMathRendererDiagnostics {
        val cacheSnapshot = cache.snapshot()
        return MarkdownMathRendererDiagnostics(
            activeRequests = activeJobs.values.sumOf { it.size },
            waitingRequests = waitingRequests.get(),
            webViewInstances = liveSlots.get(),
            replacementCount = replacementCount.get(),
            cancellationCount = cancellationCount.get(),
            discardedResultCount = discardedResultCount.get(),
            cacheEntries = cacheSnapshot.first,
            cacheBytes = cacheSnapshot.second,
        )
    }

    override fun close() {
        if (closed) return
        closed = true
        secondaryWarmupJob?.cancel()
        activeJobs.values.flatMap { it.toList() }.forEach(Job::cancel)
        activeJobs.clear()
        cache.clear()
        lifecycleScope.cancel()
        val slots = mutableListOf<KaTeXSlot>()
        while (true) {
            val slot = pool.tryReceive().getOrNull() ?: break
            slots += slot
        }
        val destroyAll = { slots.forEach(::destroyTrackedSlot) }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            destroyAll()
        } else {
            Handler(Looper.getMainLooper()).post(destroyAll)
        }
    }
}

private class KaTeXSlot(
    context: Context,
    private val onDiscardedResult: () -> Unit,
) {
    private val ready = CompletableDeferred<Unit>()
    private var destroyed = false
    private val assetLoader = WebViewAssetLoader.Builder()
        .setDomain(APP_ASSET_HOST)
        .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
        .build()

    var broken: Boolean = false
        private set

    private val webView = WebView(context).apply {
        setBackgroundColor(Color.TRANSPARENT)
        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        settings.javaScriptEnabled = true
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.blockNetworkLoads = true
        settings.domStorageEnabled = false
        settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
        setDownloadListener { _, _, _, _, _ -> }
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ) = assetLoader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean = !request.url.isLocalAssetUrl()

            override fun onPageFinished(view: WebView, url: String) {
                if (url.startsWith(APP_ASSET_ORIGIN) && !ready.isCompleted) ready.complete(Unit)
            }

            override fun onRenderProcessGone(
                view: WebView,
                detail: RenderProcessGoneDetail,
            ): Boolean {
                broken = true
                if (!ready.isCompleted) ready.completeExceptionally(
                    IllegalStateException("KaTeX renderer process exited"),
                )
                return true
            }
        }
        loadUrl(KATEX_PAGE)
    }

    suspend fun awaitReady() {
        withTimeout(PAGE_TIMEOUT_MILLIS) { ready.await() }
        val readyValue = evaluate("window.csmReady === true")
        check(readyValue == "true") { "KaTeX page did not initialize" }
    }

    suspend fun render(request: MathRenderRequest): MathRenderArtifact {
        check(!broken) { "KaTeX renderer process is unavailable" }
        val payload = JSONObject().apply {
            put("latex", request.latex)
            put("displayMode", request.displayMode.name == "Block")
            put("textSizePx", request.textSizePx.coerceIn(1f, 512f))
            put("color", request.foreground.toCssColor())
        }.toString()
        val encoded = JSONObject.quote(payload)
        evaluate(
            "window.csmResult=null;" +
                "window.csmRender(JSON.parse($encoded))" +
                ".then(function(v){window.csmResult=JSON.stringify(v);})" +
                ".catch(function(e){window.csmResult=JSON.stringify({ok:false,error:String(e)});});",
        )
        val result = withTimeout(RENDER_TIMEOUT_MILLIS) {
            while (true) {
                val value = evaluate("window.csmResult")
                val decoded = JSONTokener(value).nextValue()
                if (decoded is String) return@withTimeout JSONObject(decoded)
                delay(POLL_MILLIS)
            }
            error("unreachable")
        }
        check(result.optBoolean("ok")) { result.optString("error", "KaTeX render failed") }
        val width = result.getInt("width")
        val height = result.getInt("height")
        check(width in 1..MAX_TILE_WIDTH_PX) { "KaTeX width exceeds safe tile limit" }
        check(height > 0 && width.toLong() * height <= MAX_ARTIFACT_AREA_PX) {
            "KaTeX artifact exceeds safe area limit"
        }

        webView.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        webView.layout(0, 0, width, height)
        webView.invalidate()
        // Fonts are ready and the DOM has crossed a requestAnimationFrame boundary. Chromium only
        // needs one Android display interval after the final physical capture size is installed.
        delay(CAPTURE_SETTLE_MILLIS)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        drawCurrentDocument(bitmap)
        check(bitmap.hasVisibleContent()) { "KaTeX produced an empty visual artifact" }
        return MathRenderArtifact(
            image = bitmap.asImageBitmap(),
            widthPx = width,
            heightPx = height,
            baselinePx = result.optDouble("baseline", height * 0.8).toFloat(),
            accessibilityText = request.latex,
        )
    }

    suspend fun warmUp() {
        render(
            MathRenderRequest(
                requestId = MarkdownResourceRequestId(
                    owner = MarkdownResourceOwner(
                        scopeId = MarkdownResourceScopeId("__katex_pool__"),
                        sessionId = "__katex_pool__",
                        blockId = BlockId("__katex_pool_warmup__"),
                        localId = "warmup",
                    ),
                    generation = 0L,
                ),
                contentVersion = 0,
                latex = "x",
                displayMode = MarkdownMathDisplayMode.Inline,
                maxWidthPx = 128,
                textSizePx = 16f,
                foreground = androidx.compose.ui.graphics.Color.Black,
                darkTheme = false,
            ),
        )
    }

    @Suppress("DEPRECATION")
    private fun drawCurrentDocument(bitmap: Bitmap) {
        // An unattached WebView does not have a window-backed compositor. capturePicture keeps the
        // renderer pool invisible while still snapshotting the fully laid-out local document.
        val picture = webView.capturePicture()
        check(picture.width > 0 && picture.height > 0) { "KaTeX document has no drawable size" }
        val canvas = Canvas(bitmap)
        canvas.scale(
            bitmap.width.toFloat() / picture.width,
            bitmap.height.toFloat() / picture.height,
        )
        picture.draw(canvas)
    }

    private suspend fun evaluate(script: String): String =
        kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            webView.evaluateJavascript(script) { value ->
                if (continuation.isActive) {
                    continuation.resume(value) { _, _, _ -> }
                } else {
                    onDiscardedResult()
                }
            }
        }

    @Synchronized
    fun destroy(): Boolean {
        if (destroyed) return false
        destroyed = true
        broken = true
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.clearHistory()
        webView.removeAllViews()
        webView.destroy()
        return true
    }
}

private data class KaTeXCacheKey(
    val latex: String,
    val displayMode: String,
    val maxWidthPx: Int,
    val textSizeBits: Int,
    val color: ULong,
    val darkTheme: Boolean,
) {
    constructor(request: MathRenderRequest) : this(
        latex = request.latex,
        displayMode = request.displayMode.name,
        maxWidthPx = request.maxWidthPx,
        textSizeBits = request.textSizePx.toBits(),
        color = request.foreground.value,
        darkTheme = request.darkTheme,
    )
}

private class ArtifactCache(
    private val maxEntries: Int,
    private val maxBytes: Int,
) {
    private val values = LinkedHashMap<KaTeXCacheKey, MathRenderArtifact>(16, 0.75f, true)
    private var bytes = 0

    @Synchronized
    operator fun get(key: KaTeXCacheKey): MathRenderArtifact? = values[key]

    @Synchronized
    fun put(key: KaTeXCacheKey, value: MathRenderArtifact) {
        values.put(key, value)?.let { bytes -= it.byteCount() }
        bytes += value.byteCount()
        while (values.size > maxEntries || bytes > maxBytes) {
            val eldest = values.entries.iterator().next()
            bytes -= eldest.value.byteCount()
            values.remove(eldest.key)
        }
    }

    @Synchronized
    fun clear() {
        values.clear()
        bytes = 0
    }

    @Synchronized
    fun snapshot(): Pair<Int, Int> = values.size to bytes
}

private fun MathRenderArtifact.byteCount(): Int = widthPx * heightPx * 4

private fun Bitmap.hasVisibleContent(): Boolean {
    val row = IntArray(width)
    var visiblePixels = 0
    for (y in 0 until height) {
        getPixels(row, 0, width, 0, y, width, 1)
        for (pixel in row) {
            if (android.graphics.Color.alpha(pixel) > 8) {
                visiblePixels++
                if (visiblePixels >= MIN_VISIBLE_PIXELS) return true
            }
        }
    }
    return false
}

private fun androidx.compose.ui.graphics.Color.toCssColor(): String {
    val red = (red * 255).toInt().coerceIn(0, 255)
    val green = (green * 255).toInt().coerceIn(0, 255)
    val blue = (blue * 255).toInt().coerceIn(0, 255)
    val alpha = alpha.coerceIn(0f, 1f)
    return "rgba($red,$green,$blue,$alpha)"
}

private fun Uri.isLocalAssetUrl(): Boolean =
    scheme == "https" && host == APP_ASSET_HOST

private const val APP_ASSET_HOST = "appassets.androidplatform.net"
private const val APP_ASSET_ORIGIN = "https://$APP_ASSET_HOST/"
private const val KATEX_PAGE = "${APP_ASSET_ORIGIN}assets/katex/index.html"
private const val PAGE_TIMEOUT_MILLIS = 5_000L
private const val RENDER_TIMEOUT_MILLIS = 2_000L
private const val POLL_MILLIS = 8L
private const val CAPTURE_SETTLE_MILLIS = 16L
private const val SECONDARY_SLOT_WARMUP_IDLE_MILLIS = 1_000L
private const val MAX_TILE_WIDTH_PX = 2_048
private const val MAX_ARTIFACT_AREA_PX = 4_000_000L
private const val MIN_VISIBLE_PIXELS = 8

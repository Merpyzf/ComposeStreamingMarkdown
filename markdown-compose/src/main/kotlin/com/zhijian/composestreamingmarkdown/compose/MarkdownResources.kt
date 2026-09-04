package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.MarkdownImage
import com.zhijian.composestreamingmarkdown.core.MarkdownMathDisplayMode
import java.net.URI

sealed interface MarkdownImagePolicy {
    fun allows(destination: String): Boolean

    data object Disabled : MarkdownImagePolicy {
        override fun allows(destination: String): Boolean = false
    }

    /**
     * Allows remote images from any valid HTTP or HTTPS host.
     *
     * This deliberately rejects local and opaque URI schemes. Integrations must still apply this
     * policy to every redirected request; `createMarkdownPrivateImageLoader` in the optional
     * `markdown-image-coil` module does so automatically.
     */
    data object HttpAndHttps : MarkdownImagePolicy {
        override fun allows(destination: String): Boolean = runCatching {
            val uri = URI(destination)
            (uri.scheme.equals("https", ignoreCase = true) ||
                uri.scheme.equals("http", ignoreCase = true)) &&
                !uri.host.isNullOrBlank()
        }.getOrDefault(false)
    }

    @Immutable
    data class HttpsAllowlist(val hosts: Set<String>) : MarkdownImagePolicy {
        init {
            require(hosts.isNotEmpty()) { "An image host allowlist must not be empty" }
            require(hosts.all { it.isNotBlank() && '/' !in it && ':' !in it }) {
                "Image allowlist entries must be host names"
            }
        }

        override fun allows(destination: String): Boolean = runCatching {
            val uri = URI(destination)
            uri.scheme.equals("https", ignoreCase = true) &&
                !uri.host.isNullOrBlank() &&
                hosts.any { allowed -> uri.host.equals(allowed, ignoreCase = true) }
        }.getOrDefault(false)
    }
}

sealed interface MarkdownImageLoadState {
    data object Loading : MarkdownImageLoadState

    @Immutable
    data class Success(
        val aspectRatio: Float?,
        val decodedWidthPx: Int? = null,
        val decodedHeightPx: Int? = null,
    ) : MarkdownImageLoadState {
        init {
            require(aspectRatio == null || aspectRatio.isFinite() && aspectRatio > 0f)
            require((decodedWidthPx == null) == (decodedHeightPx == null)) {
                "Decoded image dimensions must both be present or both be absent"
            }
            require(decodedWidthPx == null || decodedWidthPx > 0) {
                "Decoded image width must be positive"
            }
            require(decodedHeightPx == null || decodedHeightPx > 0) {
                "Decoded image height must be positive"
            }
        }
    }

    @Immutable
    data class Error(val reason: String? = null) : MarkdownImageLoadState
}

/** Coarse image availability captured at the instant a host-visible image is clicked. */
enum class MarkdownImageClickState {
    Loading,
    Ready,
    Error,
}

/**
 * Host-owned image interaction event.
 *
 * The event deliberately contains source metadata rather than a decoded bitmap, painter, Coil
 * request, or navigation type. Hosts can route it to any viewer and reuse their own image loader.
 */
@Immutable
data class MarkdownImageClickEvent(
    val blockId: BlockId,
    val contentVersion: Long,
    val image: MarkdownImage,
    val state: MarkdownImageClickState,
)

/** Identifies one independent Markdown presentation that may share resource backends. */
@Immutable
@JvmInline
value class MarkdownResourceScopeId(val value: String) {
    init {
        require(value.isNotBlank()) { "Resource scope ID must not be blank" }
    }
}

/** Stable ownership boundary for one block or inline resource inside a presentation session. */
@Immutable
data class MarkdownResourceOwner(
    val scopeId: MarkdownResourceScopeId,
    val sessionId: String,
    val blockId: BlockId,
    val localId: String,
) {
    init {
        require(sessionId.isNotBlank()) { "Resource session ID must not be blank" }
        require(localId.isNotBlank()) { "Resource local ID must not be blank" }
    }
}

/** One concrete asynchronous attempt for a [MarkdownResourceOwner]. */
@Immutable
data class MarkdownResourceRequestId(
    val owner: MarkdownResourceOwner,
    val generation: Long,
) {
    init {
        require(generation >= 0L) { "Resource request generation must be non-negative" }
    }
}

/** Controls whether image decode metadata may change the surrounding Markdown geometry. */
sealed interface MarkdownImageGeometryPolicy {
    /** Uses the real ratio once, without cropping or repeatedly retargeting the layout. */
    data object IntrinsicRatioOnce : MarkdownImageGeometryPolicy

    /** Keeps one fixed frame for hosts that prefer absolute geometry stability. */
    @Immutable
    data class StableFrame(val aspectRatio: Float = 16f / 9f) : MarkdownImageGeometryPolicy {
        init {
            require(aspectRatio.isFinite() && aspectRatio > 0f) {
                "Stable image frame ratio must be positive and finite"
            }
        }
    }
}

@Immutable
data class MarkdownImageRequest(
    val requestId: MarkdownResourceRequestId,
    val contentVersion: Long,
    val image: MarkdownImage,
    val targetWidthPx: Int,
    val targetHeightPx: Int,
    val crossfadeMillis: Int,
) {
    init {
        require(targetWidthPx > 0 && targetHeightPx > 0) {
            "Image target dimensions must be positive"
        }
        require(crossfadeMillis >= 0) { "Image crossfade duration must be non-negative" }
    }

    val blockId: BlockId
        get() = requestId.owner.blockId
}

/** Optional bridge implemented by image integrations such as markdown-image-coil. */
@Stable
interface MarkdownImageLoader {
    @Composable
    fun Render(
        request: MarkdownImageRequest,
        modifier: Modifier,
        contentDescription: String?,
        onStateChanged: (MarkdownImageLoadState) -> Unit,
    )

    /** Cancels backend work for a request. Composition-scoped loaders may keep the default no-op. */
    fun cancel(requestId: MarkdownResourceRequestId) = Unit
}

@Immutable
data class MathRenderRequest(
    val requestId: MarkdownResourceRequestId,
    val contentVersion: Long,
    val latex: String,
    val displayMode: MarkdownMathDisplayMode,
    val maxWidthPx: Int,
    val textSizePx: Float,
    val foreground: Color,
    val darkTheme: Boolean,
) {
    val blockId: BlockId
        get() = requestId.owner.blockId
}

@Immutable
data class MathRenderArtifact(
    val image: ImageBitmap,
    val widthPx: Int,
    val heightPx: Int,
    val baselinePx: Float,
    val accessibilityText: String,
) {
    init {
        require(widthPx > 0 && heightPx > 0) { "Math artifact dimensions must be positive" }
        require(baselinePx.isFinite() && baselinePx in 0f..heightPx.toFloat()) {
            "Math artifact baseline must be inside its bounds"
        }
        require(accessibilityText.isNotBlank()) { "Math accessibility text must not be blank" }
    }
}

sealed interface MathRenderResult {
    @Immutable
    data class Success(val artifact: MathRenderArtifact) : MathRenderResult

    @Immutable
    data class Failure(val reason: String) : MathRenderResult
}

/** Low-cardinality renderer state intended for tests, benchmarks, and leak diagnostics. */
@Immutable
data class MarkdownMathRendererDiagnostics(
    val activeRequests: Int = 0,
    val waitingRequests: Int = 0,
    val webViewInstances: Int = 0,
    val replacementCount: Long = 0,
    val cancellationCount: Long = 0,
    val discardedResultCount: Long = 0,
    val cacheEntries: Int = 0,
    val cacheBytes: Int = 0,
)

/** Asynchronous and latest-wins; callers always render LaTeX while awaiting the result. */
@Stable
interface MarkdownMathRenderer {
    suspend fun render(request: MathRenderRequest): MathRenderResult

    fun cancel(requestId: MarkdownResourceRequestId) = Unit

    /** Drops reusable artifacts without closing shared renderer infrastructure. */
    fun clearMemoryCache() = Unit

    fun diagnostics(): MarkdownMathRendererDiagnostics = MarkdownMathRendererDiagnostics()
}

/** Exact placement evidence for one inline math object. */
@Immutable
data class InlineMathBaselineDiagnosticSample(
    val requestId: MarkdownResourceRequestId,
    val isArtifact: Boolean,
    val parentLineBaselinePx: Float,
    val placeholderTopPx: Float,
    val visualTranslationYPx: Float,
    val artifactBaselinePx: Float,
    val visualTopPx: Float,
    val visualBottomPx: Float,
    val lineTopPx: Float,
    val lineBottomPx: Float,
) {
    val baselineErrorPx: Float
        get() = kotlin.math.abs(
            placeholderTopPx + visualTranslationYPx + artifactBaselinePx -
                parentLineBaselinePx,
        )

    val isInsideLineBounds: Boolean
        get() = visualTopPx >= lineTopPx - 1f && visualBottomPx <= lineBottomPx + 1f
}

@Stable
interface MarkdownResourceObserver {
    fun onInlineMathBaseline(sample: InlineMathBaselineDiagnosticSample) = Unit
}

@Immutable
data class MarkdownResourceRenderers(
    val imageLoader: MarkdownImageLoader? = null,
    val imagePolicy: MarkdownImagePolicy = MarkdownImagePolicy.Disabled,
    val imageGeometryPolicy: MarkdownImageGeometryPolicy =
        MarkdownImageGeometryPolicy.IntrinsicRatioOnce,
    val mathRenderer: MarkdownMathRenderer? = null,
    val observer: MarkdownResourceObserver? = null,
) {
    companion object {
        val None = MarkdownResourceRenderers()
    }
}

@Immutable
data class MarkdownTableCopyPayload(
    val markdown: String,
    val tsv: String,
)

package com.zhijian.composestreamingmarkdown.image.coil

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Size
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.svg.SvgDecoder
import com.zhijian.composestreamingmarkdown.compose.MarkdownImageLoadState
import com.zhijian.composestreamingmarkdown.compose.MarkdownImageLoader
import com.zhijian.composestreamingmarkdown.compose.MarkdownImagePolicy
import com.zhijian.composestreamingmarkdown.compose.MarkdownImageRequest
import com.zhijian.composestreamingmarkdown.compose.MarkdownResourceRequestId
import java.io.IOException
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

/**
 * Coil adapter that always uses the host-provided loader and never touches Coil's singleton.
 * The adapter validates the initial URL. A host-provided loader is responsible for applying the
 * same [policy] to redirects; [createMarkdownPrivateImageLoader] does this automatically.
 */
class CoilMarkdownImageLoader(
    private val imageLoader: ImageLoader,
    private val policy: MarkdownImagePolicy,
) : MarkdownImageLoader {
    @Composable
    override fun Render(
        request: MarkdownImageRequest,
        modifier: Modifier,
        contentDescription: String?,
        onStateChanged: (MarkdownImageLoadState) -> Unit,
    ) {
        if (!policy.allows(request.image.destination)) {
            LaunchedEffect(request.image.destination) {
                onStateChanged(MarkdownImageLoadState.Error("blocked_by_policy"))
            }
            return
        }
        val context = androidx.compose.ui.platform.LocalContext.current
        val imageRequest = remember(
            context,
            request.requestId,
            request.image.destination,
            request.targetWidthPx,
            request.targetHeightPx,
            request.crossfadeMillis,
        ) {
            ImageRequest.Builder(context)
                .data(request.image.destination)
                .size(Size(request.targetWidthPx, request.targetHeightPx))
                .crossfade(request.crossfadeMillis)
                .build()
        }
        AsyncImage(
            model = imageRequest,
            imageLoader = imageLoader,
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = ContentScale.Fit,
            onState = { state ->
                onStateChanged(
                    when (state) {
                        is AsyncImagePainter.State.Success -> {
                            val width = state.result.image.width
                            val height = state.result.image.height
                            MarkdownImageLoadState.Success(
                                aspectRatio = if (width > 0 && height > 0) {
                                    width.toFloat() / height
                                } else {
                                    null
                                },
                                decodedWidthPx = width.takeIf { it > 0 },
                                decodedHeightPx = height.takeIf { it > 0 },
                            )
                        }
                        is AsyncImagePainter.State.Error ->
                            MarkdownImageLoadState.Error(state.result.throwable.message)
                        else -> MarkdownImageLoadState.Loading
                    },
                )
            },
        )
    }

    override fun cancel(requestId: MarkdownResourceRequestId) {
        // AsyncImage owns a composition-scoped cancellable painter. Removing or replacing the
        // keyed Render call releases that painter; custom loaders can use this hook directly.
    }
}

/**
 * Convenience private loader whose initial request and every HTTP redirect must satisfy [policy].
 * Ownership and shutdown remain with the caller.
 */
fun createMarkdownPrivateImageLoader(
    context: Context,
    policy: MarkdownImagePolicy,
): ImageLoader {
    val callFactory = OkHttpClient.Builder()
        .addNetworkInterceptor(MarkdownImagePolicyInterceptor(policy))
        .build()
    return ImageLoader.Builder(context.applicationContext)
        .components {
            add(OkHttpNetworkFetcherFactory(callFactory))
            add(SvgDecoder.Factory())
        }
        .build()
}

internal class MarkdownImagePolicyInterceptor(
    private val policy: MarkdownImagePolicy,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val destination = chain.request().url.toString()
        if (!policy.allows(destination)) {
            throw IOException("Image request blocked by MarkdownImagePolicy")
        }
        return chain.proceed(chain.request())
    }
}

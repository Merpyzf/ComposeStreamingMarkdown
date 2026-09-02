package com.zhijian.composestreamingmarkdown

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.widget.TextView
import androidx.compose.ui.graphics.Color
import com.zhijian.composestreamingmarkdown.compose.CodeHighlightPalette
import com.zhijian.composestreamingmarkdown.compose.HighlightsCodeHighlighterFactory
import com.zhijian.composestreamingmarkdown.compose.MarkdownResourceLifecycleState
import com.zhijian.composestreamingmarkdown.compose.MarkdownResourceOwner
import com.zhijian.composestreamingmarkdown.compose.MarkdownResourceRequestId
import com.zhijian.composestreamingmarkdown.compose.MarkdownResourceScopeId
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.MarkdownParseRequest
import com.zhijian.composestreamingmarkdown.core.MarkdownParserFactory
import com.zhijian.composestreamingmarkdown.core.MarkdownSourceMutation
import com.zhijian.composestreamingmarkdown.parser.JetBrainsMarkdownParserFactory
import com.zhijian.composestreamingmarkdown.parser.commonmark.CommonMarkMarkdownParserFactory
import com.zhijian.composestreamingmarkdown.math.katex.KaTeXMarkdownMathRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Runtime-only shrinker smoke entry point; this source set is absent from normal app variants. */
class R8SmokeActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val result = TextView(this).apply { text = "R8_SMOKE_RUNNING" }
        setContentView(result)
        scope.launch {
            result.text = runCatching {
                withContext(Dispatchers.Default) { verifyDependencies(applicationContext) }
            }
                .fold(
                    onSuccess = { "R8_SMOKE_OK" },
                    onFailure = { failure -> "R8_SMOKE_FAILED:${failure.javaClass.simpleName}" },
                )
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

private suspend fun verifyDependencies(context: Context) {
    val source = "# R8 **parser**\n\n```kotlin\nval answer = 42\n```"
    listOf<MarkdownParserFactory>(
        JetBrainsMarkdownParserFactory(),
        CommonMarkMarkdownParserFactory(),
    ).forEach { factory ->
        val document = factory.createSession().use { parser ->
            parser.parse(
                MarkdownParseRequest(
                    sessionId = "r8-smoke",
                    revision = 1,
                    source = source,
                    mutation = MarkdownSourceMutation.Initial,
                    finalization = com.zhijian.composestreamingmarkdown.core.MarkdownParseFinalization.Complete,
                ),
            )
        }
        check(document.sourceLength == source.length)
        check(document.blocks.first().renderedText == "R8 parser")
        check(document.blocks.last().renderedText == "val answer = 42")
    }

    val palette = CodeHighlightPalette(
        code = Color.White,
        keyword = Color.Blue,
        string = Color.Green,
        literal = Color.Magenta,
        comment = Color.Gray,
        metadata = Color.Cyan,
        multilineComment = Color.DarkGray,
        punctuation = Color.Yellow,
        mark = Color.Red,
    )
    check(
        HighlightsCodeHighlighterFactory()
            .create("kotlin", palette)
            .highlight("val answer = 42")
            .isNotEmpty(),
    )

    val scopeId = MarkdownResourceScopeId("r8-resource-scope")
    val requestId = MarkdownResourceRequestId(
        owner = MarkdownResourceOwner(
            scopeId = scopeId,
            sessionId = "r8-resource-session",
            blockId = BlockId("r8-resource-block"),
            localId = "inline-math",
        ),
        generation = 1L,
    )
    check(requestId.owner.scopeId == scopeId)
    check(MarkdownResourceLifecycleState(scopeId).diagnostics().activeRequests == 0)
    KaTeXMarkdownMathRenderer(context).use { renderer ->
        renderer.clearMemoryCache()
        check(renderer.diagnostics().webViewInstances == 0)
    }
}

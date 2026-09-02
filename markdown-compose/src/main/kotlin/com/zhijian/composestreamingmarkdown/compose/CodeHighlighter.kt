package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import dev.snipme.highlights.Highlights
import dev.snipme.highlights.model.BoldHighlight
import dev.snipme.highlights.model.ColorHighlight
import dev.snipme.highlights.model.SyntaxLanguage
import dev.snipme.highlights.model.SyntaxTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

@Immutable
data class CodeHighlightPalette(
    val code: Color,
    val keyword: Color,
    val string: Color,
    val literal: Color,
    val comment: Color,
    val metadata: Color,
    val multilineComment: Color,
    val punctuation: Color,
    val mark: Color,
)

@Immutable
data class CodeHighlightSpan(
    val range: RenderedRange,
    val color: Color? = null,
    val isBold: Boolean = false,
)

@Stable
class CodeHighlightCache {
    private val entries = mutableStateMapOf<CodeHighlightCacheKey, CodeHighlightCacheEntry>()
    private var sessionId: String? = null

    internal fun synchronize(documentSessionId: String, activeBlockIds: Set<BlockId>) {
        if (sessionId != documentSessionId) {
            entries.clear()
            sessionId = documentSessionId
        }
        entries.keys.removeAll { key -> key.blockId !in activeBlockIds }
    }

    internal fun visibleFor(
        key: CodeHighlightCacheKey,
        code: String,
        update: TextContentUpdate,
    ): List<CodeHighlightSpan> {
        entries[key]?.takeIf { it.code == code }?.let { return it.spans }
        if (update !is TextContentUpdate.Append) return emptyList()
        return entries.entries.firstOrNull { (candidateKey, entry) ->
            candidateKey.sessionId == key.sessionId &&
                candidateKey.blockId == key.blockId &&
                candidateKey.language == key.language &&
                candidateKey.palette == key.palette &&
                code.startsWith(entry.code)
        }?.value?.spans.orEmpty()
    }

    internal fun hasExact(key: CodeHighlightCacheKey, code: String): Boolean =
        entries[key]?.code == code

    internal fun put(
        key: CodeHighlightCacheKey,
        code: String,
        spans: List<CodeHighlightSpan>,
    ) {
        entries.keys.removeAll { existing ->
            existing.sessionId == key.sessionId && existing.blockId == key.blockId
        }
        entries[key] = CodeHighlightCacheEntry(code, spans.toList())
    }

    fun clear() {
        entries.clear()
        sessionId = null
    }
}

@Composable
fun rememberCodeHighlightCache(): CodeHighlightCache = remember { CodeHighlightCache() }

@Immutable
internal data class CodeHighlightCacheKey(
    val sessionId: String,
    val blockId: BlockId,
    val contentVersion: Long,
    val language: String?,
    val palette: CodeHighlightPalette,
)

@Immutable
private data class CodeHighlightCacheEntry(
    val code: String,
    val spans: List<CodeHighlightSpan>,
)

fun interface CodeHighlighterFactory {
    fun create(language: String?, palette: CodeHighlightPalette): CodeHighlighterSession
}

fun interface CodeHighlighterSession {
    suspend fun highlight(code: String): List<CodeHighlightSpan>
}

object DefaultCodeHighlighterFactory : CodeHighlighterFactory {
    private val delegate = HighlightsCodeHighlighterFactory()

    override fun create(
        language: String?,
        palette: CodeHighlightPalette,
    ): CodeHighlighterSession = delegate.create(language, palette)
}

/** Pure Kotlin built-in highlighter. Unknown languages deliberately remain plain monospace text. */
class HighlightsCodeHighlighterFactory(
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : CodeHighlighterFactory {
    override fun create(
        language: String?,
        palette: CodeHighlightPalette,
    ): CodeHighlighterSession {
        val syntaxLanguage = language.toSyntaxLanguage() ?: return CodeHighlighterSession { emptyList() }
        val engine = Highlights.Builder()
            .language(syntaxLanguage)
            .theme(palette.toSyntaxTheme())
            .build()
        val engineMutex = Mutex()
        return CodeHighlighterSession { code ->
            withContext(dispatcher) {
                engineMutex.withLock {
                    coroutineContext.ensureActive()
                    engine.setCode(code)
                    engine.getHighlights().mapNotNull { highlight ->
                        val start = highlight.location.start.coerceIn(0, code.length)
                        val end = highlight.location.end.coerceIn(start, code.length)
                        if (start == end) return@mapNotNull null
                        when (highlight) {
                            is ColorHighlight -> CodeHighlightSpan(
                                range = RenderedRange(start, end),
                                color = Color(
                                    0xFF000000L or
                                        (highlight.rgb.toLong() and 0x00FFFFFFL),
                                ),
                            )
                            is BoldHighlight -> CodeHighlightSpan(
                                range = RenderedRange(start, end),
                                isBold = true,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun String?.toSyntaxLanguage(): SyntaxLanguage? = when (this?.trim()?.lowercase()) {
    "kt", "kts", "kotlin" -> SyntaxLanguage.KOTLIN
    "java" -> SyntaxLanguage.JAVA
    "swift" -> SyntaxLanguage.SWIFT
    "js", "jsx", "javascript" -> SyntaxLanguage.JAVASCRIPT
    "ts", "tsx", "typescript" -> SyntaxLanguage.TYPESCRIPT
    "py", "python" -> SyntaxLanguage.PYTHON
    "sh", "bash", "shell", "zsh" -> SyntaxLanguage.SHELL
    "c" -> SyntaxLanguage.C
    "cc", "cpp", "c++", "cxx" -> SyntaxLanguage.CPP
    "cs", "c#", "csharp" -> SyntaxLanguage.CSHARP
    "dart" -> SyntaxLanguage.DART
    "rs", "rust" -> SyntaxLanguage.RUST
    "go", "golang" -> SyntaxLanguage.GO
    "php" -> SyntaxLanguage.PHP
    "rb", "ruby" -> SyntaxLanguage.RUBY
    "pl", "perl" -> SyntaxLanguage.PERL
    "coffee", "coffeescript" -> SyntaxLanguage.COFFEESCRIPT
    else -> null
}

private fun CodeHighlightPalette.toSyntaxTheme(): SyntaxTheme = SyntaxTheme(
    key = "ComposeStreamingMarkdown",
    code = code.rgb(),
    keyword = keyword.rgb(),
    string = string.rgb(),
    literal = literal.rgb(),
    comment = comment.rgb(),
    metadata = metadata.rgb(),
    multilineComment = multilineComment.rgb(),
    punctuation = punctuation.rgb(),
    mark = mark.rgb(),
)

private fun Color.rgb(): Int = toArgb() and 0x00FFFFFF

package com.zhijian.composestreamingmarkdown.benchmark

import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.zhijian.composestreamingmarkdown.compose.MarkdownFullTextSelectionContent
import com.zhijian.composestreamingmarkdown.compose.MarkdownInitialSelection
import com.zhijian.composestreamingmarkdown.compose.MarkdownSelectionSnapshot
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import com.zhijian.composestreamingmarkdown.ui.theme.ComposeStreamingMarkdownTheme
import java.io.File

/** Release-like host for the 50K fixed-revision full-text selection gate. */
class TextSelectionBenchmarkActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val refreshRateMonitor = configureBenchmarkRefreshRate(
            BenchmarkRefreshMode.fromWireName(intent.getStringExtra(BenchmarkRefreshModeExtra)),
        )
        val backend = intent.getStringExtra(ExtraSelectionBackend) ?: BackendTextView
        setContent {
            ComposeStreamingMarkdownTheme {
                TextSelectionBenchmarkScreen(
                    backend = backend,
                    refreshRateMonitor = refreshRateMonitor,
                ) { json ->
                    File(requireNotNull(getExternalFilesDir(null)), ResultFileName).writeText(json)
                }
            }
        }
    }
}

@Composable
private fun TextSelectionBenchmarkScreen(
    backend: String,
    refreshRateMonitor: BenchmarkRefreshRateMonitor,
    writeResult: (String) -> Unit,
) {
    val text = remember {
        buildString(TargetCharacters) {
            while (length < TargetCharacters) append("Compose 流式选择 مرحبا 😀 selection. ")
            setLength(TargetCharacters)
        }
    }
    val snapshot = remember(text) {
        MarkdownSelectionSnapshot(
            sessionId = "selection-benchmark",
            documentRevision = 1,
            phase = StreamingSessionPhase.Completed,
            plainText = text,
            markdownSource = text,
        )
    }
    var isReady by remember { mutableStateOf(false) }
    var isRunning by remember { mutableStateOf(false) }
    var resultText by remember { mutableStateOf<String?>(null) }
    var startedAtNanos by remember { mutableLongStateOf(0L) }
    var resultWritten by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        withFrameNanos { }
        withFrameNanos { }
        isReady = true
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(
            enabled = isReady && !isRunning,
            onClick = {
                resultWritten = false
                resultText = null
                startedAtNanos = SystemClock.elapsedRealtimeNanos()
                refreshRateMonitor.start()
                isRunning = true
            },
        ) {
            Text(if (isReady && !isRunning) StartButtonText else "Running")
        }
        resultText?.let { Text(it) }
        if (isRunning) {
            val contentModifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .onGloballyPositioned {
                    if (resultWritten) return@onGloballyPositioned
                    val elapsedMillis =
                        (SystemClock.elapsedRealtimeNanos() - startedAtNanos) / 1_000_000.0
                    val refreshRate = refreshRateMonitor.stopAndSnapshot()
                    val json = buildString {
                        append('{')
                        append("\"scenario\":\"50k-full-text-selection\",")
                        append("\"fullTextSelection\":true,")
                        append("\"backend\":\"").append(backend).append("\",")
                        append("\"characters\":").append(TargetCharacters).append(',')
                        append("\"firstLayoutMs\":").append(elapsedMillis).append(',')
                        refreshRate.appendJsonFields(this)
                        append("\"qualificationSchemaVersion\":2")
                        append('}')
                    }
                    resultWritten = true
                    writeResult(json)
                    resultText = "RESULT 50k-full-text-selection"
                }
            if (backend == BackendComposeReference) {
                ComposeFullTextSelectionCandidate(
                    text = snapshot.plainText,
                    modifier = contentModifier,
                    textStyle = MaterialTheme.typography.bodyLarge,
                )
            } else {
                MarkdownFullTextSelectionContent(
                    snapshot = snapshot,
                    modifier = contentModifier,
                    textStyle = MaterialTheme.typography.bodyLarge,
                    initialSelection = MarkdownInitialSelection.FirstParagraph,
                )
            }
        }
    }
}

@Composable
private fun ComposeFullTextSelectionCandidate(
    text: String,
    modifier: Modifier,
    textStyle: TextStyle,
) {
    val selectionState = rememberSelectionState()
    LaunchedEffect(text, selectionState) {
        val firstParagraphEnd = text.indexOf("\n\n").let { if (it < 0) text.length else it }
        if (firstParagraphEnd > 0) selectionState.select(TextRange(0, firstParagraphEnd))
    }
    SelectionContainer(
        state = selectionState,
        modifier = modifier,
    ) {
        BasicText(text = text, style = textStyle)
    }
}

private const val TargetCharacters = 50_000
private const val StartButtonText = "Start text selection benchmark"
private const val ResultFileName = "benchmark-result.json"
private const val ExtraSelectionBackend = "selectionBackend"
private const val BackendTextView = "textview"
private const val BackendComposeReference = "compose-reference"

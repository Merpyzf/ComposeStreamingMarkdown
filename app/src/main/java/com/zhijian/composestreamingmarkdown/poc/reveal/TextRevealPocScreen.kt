package com.zhijian.composestreamingmarkdown.poc.reveal

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

internal class PocRevealPlaybackState(initialPlayTimeMillis: Float = TOTAL_PLAY_TIME_MILLIS) {
    var playTimeMillis by mutableFloatStateOf(initialPlayTimeMillis)
        private set

    fun seek(value: Float) {
        playTimeMillis = value.coerceIn(0f, TOTAL_PLAY_TIME_MILLIS)
    }

    suspend fun play() {
        animate(
            initialValue = 0f,
            targetValue = TOTAL_PLAY_TIME_MILLIS,
            animationSpec = tween(
                durationMillis = TOTAL_PLAY_TIME_MILLIS.toInt(),
                easing = LinearEasing
            )
        ) { value, _ ->
            playTimeMillis = value
        }
    }

    companion object {
        const val TOTAL_PLAY_TIME_MILLIS = 600f
    }
}

private enum class PocRevealScenario(val label: String) {
    NEW_PARAGRAPH("新段落"),
    APPEND_SUFFIX("追加后缀"),
    REPLACE("替换"),
    SHORTEN("缩短")
}

private enum class PocExperience(val label: String) {
    SINGLE_UPDATE("单次行为"),
    LONG_STREAM("长文本生成")
}

private data class PocTextSample(
    val label: String,
    val locale: Locale,
    val base: String,
    val suffix: String,
    val replacement: String
)

private val pocTextSamples = listOf(
    PocTextSample(
        label = "Latin",
        locale = Locale.US,
        base = "Compose lays out the final paragraph immediately",
        suffix = " while only the appended words fade into view.",
        replacement = "Replacement content appears without an append animation."
    ),
    PocTextSample(
        label = "CJK",
        locale = Locale.SIMPLIFIED_CHINESE,
        base = "Compose 会立即确定最终文本布局",
        suffix = "，只有新追加的文字逐步渐显。",
        replacement = "替换内容不播放追加动画。"
    ),
    PocTextSample(
        label = "Emoji",
        locale = Locale.US,
        base = "Streaming Markdown stays readable 👋🏽",
        suffix = " while emoji 🚀 and punctuation fade safely!",
        replacement = "Emoji replacement ✅ is immediately visible."
    ),
    PocTextSample(
        label = "组合字符",
        locale = Locale.US,
        base = "Café uses composed and decomposed accents",
        suffix = " such as e\u0301 without invalid UTF-16 ranges.",
        replacement = "Combining marks remain valid."
    ),
    PocTextSample(
        label = "RTL",
        locale = Locale.forLanguageTag("ar"),
        base = "يظهر النص القديم بالكامل",
        suffix = " بينما يتلاشى النص الجديد تدريجياً.",
        replacement = "يظهر النص البديل فوراً."
    ),
    PocTextSample(
        label = "多行",
        locale = Locale.SIMPLIFIED_CHINESE,
        base = "第一行保持可见。\n第二行使用最终布局",
        suffix = "，追加内容不会逐帧改变换行。",
        replacement = "替换后的多行内容\n直接显示最终状态。"
    )
)

@Composable
internal fun TextRevealPocScreen(modifier: Modifier = Modifier) {
    var experience by remember { mutableStateOf(PocExperience.SINGLE_UPDATE) }
    var scenario by remember { mutableStateOf(PocRevealScenario.NEW_PARAGRAPH) }
    var sample by remember { mutableStateOf(pocTextSamples.first()) }
    var animationEnabled by remember { mutableStateOf(true) }
    var playRequest by remember { mutableIntStateOf(0) }
    val playbackState = remember { PocRevealPlaybackState() }

    val previousText: String
    val currentText: String
    when (scenario) {
        PocRevealScenario.NEW_PARAGRAPH -> {
            previousText = ""
            currentText = sample.base + sample.suffix
        }

        PocRevealScenario.APPEND_SUFFIX -> {
            previousText = sample.base
            currentText = sample.base + sample.suffix
        }

        PocRevealScenario.REPLACE -> {
            previousText = sample.base
            currentText = sample.replacement
        }

        PocRevealScenario.SHORTEN -> {
            previousText = sample.base + sample.suffix
            currentText = sample.base
        }
    }

    val plan = remember(previousText, currentText, animationEnabled, sample.locale) {
        PocRevealPlanner.plan(
            previousText = previousText,
            currentText = currentText,
            animationEnabled = animationEnabled,
            locale = sample.locale
        )
    }
    val playTimeProvider = remember(playbackState) {
        { playbackState.playTimeMillis }
    }

    LaunchedEffect(plan) {
        playbackState.seek(if (plan.isAnimated) 0f else PocRevealPlaybackState.TOTAL_PLAY_TIME_MILLIS)
    }
    LaunchedEffect(playRequest) {
        if (playRequest > 0 && plan.isAnimated) {
            playbackState.play()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "Compose 文本渐显 PoC",
            style = MaterialTheme.typography.headlineSmall
        )
        Text(
            text = "最终文本先完成布局；播放进度只在 draw phase 读取。",
            style = MaterialTheme.typography.bodyMedium
        )

        ChipRow(
            title = "实验模式",
            values = PocExperience.entries,
            selected = experience,
            label = { it.label },
            onSelected = { experience = it }
        )

        when (experience) {
            PocExperience.SINGLE_UPDATE -> {
                ChipRow(
                    title = "场景",
                    values = PocRevealScenario.entries,
                    selected = scenario,
                    label = { it.label },
                    onSelected = { scenario = it }
                )
                ChipRow(
                    title = "样本",
                    values = pocTextSamples,
                    selected = sample,
                    label = { it.label },
                    onSelected = { sample = it }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("启用动画")
                    Switch(
                        checked = animationEnabled,
                        onCheckedChange = { animationEnabled = it }
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.medium
                        )
                        .padding(20.dp)
                ) {
                    SelectionContainer {
                        DrawPhaseRevealText(
                            plan = plan,
                            playTimeMillis = playTimeProvider,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag(REVEAL_TEXT_TEST_TAG),
                            style = TextStyle(
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 20.sp,
                                lineHeight = 28.sp,
                                textDirection = TextDirection.ContentOrRtl
                            )
                        )
                    }
                }

                PlaybackControls(
                    playbackState = playbackState,
                    canPlay = plan.isAnimated,
                    onPlay = { playRequest += 1 }
                )

                Text(
                    text = "Mode: ${plan.mode} · Groups: ${plan.ranges.size}",
                    style = MaterialTheme.typography.labelMedium
                )
            }

            PocExperience.LONG_STREAM -> LongTextStreamingPoc()
        }
        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun PlaybackControls(
    playbackState: PocRevealPlaybackState,
    canPlay: Boolean,
    onPlay: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("时间：${playbackState.playTimeMillis.toInt()} ms")
        Slider(
            value = playbackState.playTimeMillis,
            onValueChange = playbackState::seek,
            valueRange = 0f..PocRevealPlaybackState.TOTAL_PLAY_TIME_MILLIS,
            modifier = Modifier.testTag(REVEAL_TIMELINE_TEST_TAG)
        )
        Row {
            Button(onClick = onPlay, enabled = canPlay) {
                Text("自动播放")
            }
            Spacer(modifier = Modifier.width(12.dp))
            Button(onClick = { playbackState.seek(0f) }, enabled = canPlay) {
                Text("回到 0 ms")
            }
        }
    }
}

@Composable
private fun <T> ChipRow(
    title: String,
    values: List<T>,
    selected: T,
    label: (T) -> String,
    onSelected: (T) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            values.forEach { value ->
                FilterChip(
                    selected = value == selected,
                    onClick = { onSelected(value) },
                    label = { Text(label(value)) }
                )
            }
        }
    }
}

internal const val REVEAL_TEXT_TEST_TAG = "reveal-text"
internal const val REVEAL_TIMELINE_TEST_TAG = "reveal-timeline"

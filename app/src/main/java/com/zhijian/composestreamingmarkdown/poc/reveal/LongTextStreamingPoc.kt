package com.zhijian.composestreamingmarkdown.poc.reveal

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal enum class PocStreamingStatus {
    IDLE,
    GENERATING,
    PAUSED,
    COMPLETED
}

internal enum class PocStreamingSpeed(
    val label: String,
    val intervalMillis: Long
) {
    SLOW("慢速", 180L),
    NORMAL("标准", 72L),
    FAST("快速", 24L)
}

internal fun interface PocStreamingTickSource {
    suspend fun awaitNext(intervalMillis: Long)
}

private val DelayStreamingTickSource = PocStreamingTickSource { intervalMillis ->
    delay(intervalMillis)
}

internal class PocStreamingFrameClock {
    var playTimeMillis by mutableFloatStateOf(0f)
        private set

    fun reset() {
        playTimeMillis = 0f
    }

    suspend fun runFrames() {
        var previousFrameNanos = withFrameNanos { it }
        while (coroutineContext.isActive) {
            withFrameNanos { frameNanos ->
                val deltaMillis = (frameNanos - previousFrameNanos) / 1_000_000f
                playTimeMillis += deltaMillis.coerceAtLeast(0f)
                previousFrameNanos = frameNanos
            }
        }
    }
}

@Composable
internal fun LongTextStreamingPoc(
    modifier: Modifier = Modifier,
    sourceText: String = POC_LONG_TEXT_SOURCE,
    locale: Locale = Locale.SIMPLIFIED_CHINESE,
    targetChunkLength: Int = PocLongTextChunker.DEFAULT_TARGET_UTF16_LENGTH,
    initialSpeed: PocStreamingSpeed = PocStreamingSpeed.NORMAL,
    tickSource: PocStreamingTickSource = DelayStreamingTickSource
) {
    val chunks = remember(sourceText, locale, targetChunkLength) {
        PocLongTextChunker.chunk(
            text = sourceText,
            locale = locale,
            targetUtf16Length = targetChunkLength
        )
    }
    var status by remember(sourceText) { mutableStateOf(PocStreamingStatus.IDLE) }
    var speed by remember { mutableStateOf(initialSpeed) }
    var nextChunkIndex by remember(sourceText) { mutableIntStateOf(0) }
    var timeline by remember(sourceText) { mutableStateOf(PocStreamingRevealTimeline()) }
    var animationEnabled by remember { mutableStateOf(true) }
    var autoFollow by remember { mutableStateOf(true) }
    var unseenChunkCount by remember { mutableIntStateOf(0) }
    var followSuspendedByDrag by remember { mutableStateOf(false) }
    val streamScrollState = rememberScrollState()
    val coroutineScope = rememberCoroutineScope()
    val frameClock = remember { PocStreamingFrameClock() }
    val isDragged by streamScrollState.interactionSource.collectIsDraggedAsState()
    val latestThresholdPx = with(LocalDensity.current) { LATEST_THRESHOLD.roundToPx() }
    val isAtLatest by remember(streamScrollState, latestThresholdPx) {
        derivedStateOf {
            streamScrollState.maxValue - streamScrollState.value <= latestThresholdPx
        }
    }
    val progress = if (sourceText.isEmpty()) {
        1f
    } else {
        timeline.text.length.toFloat() / sourceText.length
    }
    val revealPlan = remember(timeline) { timeline.asRevealPlan() }
    val playTimeProvider = remember(frameClock) {
        { frameClock.playTimeMillis }
    }

    val shouldRunFrameClock = animationEnabled && timeline.hasActiveRanges
    LaunchedEffect(shouldRunFrameClock) {
        if (shouldRunFrameClock) {
            frameClock.runFrames()
        }
    }

    LaunchedEffect(status, speed, chunks, animationEnabled, tickSource) {
        if (status != PocStreamingStatus.GENERATING) return@LaunchedEffect
        while (nextChunkIndex < chunks.size) {
            tickSource.awaitNext(speed.intervalMillis)
            val chunk = chunks[nextChunkIndex]
            timeline = timeline.append(
                suffix = chunk,
                nowMillis = frameClock.playTimeMillis,
                animationEnabled = animationEnabled,
                locale = locale
            )
            nextChunkIndex += 1
            if (!autoFollow) {
                unseenChunkCount += 1
            }
        }
        status = PocStreamingStatus.COMPLETED
    }

    LaunchedEffect(timeline.revision, timeline.completionTimeMillis) {
        val completionTime = timeline.completionTimeMillis ?: return@LaunchedEffect
        val remainingMillis = completionTime - frameClock.playTimeMillis
        delay(ceil(remainingMillis.coerceAtLeast(0f) + SETTLE_FRAME_ALLOWANCE_MILLIS).toLong())
        timeline = timeline.settle(frameClock.playTimeMillis)
    }

    LaunchedEffect(isDragged) {
        if (isDragged && autoFollow) {
            followSuspendedByDrag = true
            autoFollow = false
        } else if (!isDragged && followSuspendedByDrag) {
            if (isAtLatest) {
                autoFollow = true
                unseenChunkCount = 0
            }
            followSuspendedByDrag = false
        }
    }

    LaunchedEffect(autoFollow, isDragged) {
        if (!autoFollow || isDragged) return@LaunchedEffect
        snapshotFlow { streamScrollState.maxValue }
            .distinctUntilChanged()
            .collectLatest { latest ->
                streamScrollState.scrollTo(latest)
                unseenChunkCount = 0
            }
    }

    fun restartGeneration() {
        status = PocStreamingStatus.IDLE
        nextChunkIndex = 0
        timeline = PocStreamingRevealTimeline()
        frameClock.reset()
        unseenChunkCount = 0
        autoFollow = true
        coroutineScope.launch {
            streamScrollState.scrollTo(0)
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "长文本持续生成",
            style = MaterialTheme.typography.titleLarge
        )
        Text(
            text = "模拟模型按小片段追加；重叠中的渐显批次会保持原进度。上滑阅读时自动跟随会让路。",
            style = MaterialTheme.typography.bodyMedium
        )

        StreamingStatusCard(
            status = status,
            isFinishingReveal = status == PocStreamingStatus.COMPLETED && timeline.hasActiveRanges,
            progress = progress,
            emittedCharacters = timeline.text.length,
            totalCharacters = sourceText.length,
            emittedChunks = nextChunkIndex,
            totalChunks = chunks.size,
            activeRanges = timeline.activeRanges.size
        )

        Text("生成速度", style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PocStreamingSpeed.entries.forEach { value ->
                FilterChip(
                    selected = speed == value,
                    onClick = { speed = value },
                    label = { Text("${value.label} · ${value.intervalMillis}ms") }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("文本渐显")
            Switch(
                checked = animationEnabled,
                onCheckedChange = { enabled ->
                    animationEnabled = enabled
                    if (!enabled) {
                        timeline = timeline.revealImmediately()
                    }
                },
                modifier = Modifier.testTag(LONG_STREAM_ANIMATION_SWITCH_TAG)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("自动跟随最新内容")
            Switch(
                checked = autoFollow,
                onCheckedChange = { enabled ->
                    autoFollow = enabled
                    if (enabled) {
                        unseenChunkCount = 0
                    }
                },
                modifier = Modifier.testTag(LONG_STREAM_AUTO_FOLLOW_SWITCH_TAG)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FilledTonalButton(
                onClick = {
                    when (status) {
                        PocStreamingStatus.IDLE,
                        PocStreamingStatus.PAUSED -> status = PocStreamingStatus.GENERATING

                        PocStreamingStatus.GENERATING -> status = PocStreamingStatus.PAUSED
                        PocStreamingStatus.COMPLETED -> {
                            restartGeneration()
                            status = PocStreamingStatus.GENERATING
                        }
                    }
                },
                modifier = Modifier.testTag(LONG_STREAM_PRIMARY_ACTION_TAG)
            ) {
                Text(
                    when (status) {
                        PocStreamingStatus.IDLE -> "开始生成"
                        PocStreamingStatus.GENERATING -> "暂停"
                        PocStreamingStatus.PAUSED -> "继续"
                        PocStreamingStatus.COMPLETED -> "重新生成"
                    }
                )
            }
            OutlinedButton(
                onClick = ::restartGeneration,
                enabled = status != PocStreamingStatus.IDLE || timeline.text.isNotEmpty(),
                modifier = Modifier.testTag(LONG_STREAM_RESET_TAG)
            ) {
                Text("重置")
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(LONG_TEXT_VIEWPORT_HEIGHT)
                .background(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.medium
                )
                .testTag(LONG_STREAM_VIEWPORT_TAG)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(streamScrollState)
                    .padding(18.dp)
            ) {
                if (timeline.text.isEmpty()) {
                    Text(
                        text = "点击“开始生成”查看长文本持续追加效果。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        style = MaterialTheme.typography.bodyLarge
                    )
                } else {
                    SelectionContainer {
                        DrawPhaseRevealText(
                            plan = revealPlan,
                            playTimeMillis = playTimeProvider,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag(LONG_STREAM_TEXT_TAG),
                            style = TextStyle(
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 18.sp,
                                lineHeight = 27.sp,
                                textDirection = TextDirection.ContentOrRtl
                            )
                        )
                    }
                    Spacer(modifier = Modifier.height(LATEST_BUTTON_CLEARANCE))
                }
            }

            if (!autoFollow && !isAtLatest) {
                FilledTonalButton(
                    onClick = {
                        followSuspendedByDrag = false
                        unseenChunkCount = 0
                        coroutineScope.launch {
                            streamScrollState.scrollTo(streamScrollState.maxValue)
                            autoFollow = true
                        }
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(12.dp)
                        .testTag(LONG_STREAM_JUMP_TO_LATEST_TAG)
                ) {
                    val suffix = if (unseenChunkCount > 0) " · +$unseenChunkCount 片段" else ""
                    Text("回到最新$suffix")
                }
            }
        }
    }
}

@Composable
private fun StreamingStatusCard(
    status: PocStreamingStatus,
    isFinishingReveal: Boolean,
    progress: Float,
    emittedCharacters: Int,
    totalCharacters: Int,
    emittedChunks: Int,
    totalChunks: Int,
    activeRanges: Int
) {
    val label = when {
        isFinishingReveal -> "正在完成渐显"
        status == PocStreamingStatus.IDLE -> "等待开始"
        status == PocStreamingStatus.GENERATING -> "正在生成"
        status == PocStreamingStatus.PAUSED -> "已暂停"
        else -> "已完成"
    }
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(LONG_STREAM_STATUS_TAG)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(label, style = MaterialTheme.typography.titleSmall)
                Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
            }
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "$emittedCharacters / $totalCharacters 字符 · " +
                    "$emittedChunks / $totalChunks 片段 · $activeRanges 个活跃范围",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

internal val POC_LONG_TEXT_SOURCE = """
    当模型开始生成一段较长的回答时，用户最先感知到的并不是 Markdown 语法是否完整，而是内容是否稳定、节奏是否自然，以及阅读位置会不会被界面打断。这个演示会持续追加多个小片段，用来观察文本增长、渐显和滚动之间的协作关系。

    第一部分关注最终布局。每次收到新片段后，Compose 会立即使用当前完整文本完成排版，因此已经出现的行不会因为逐字打字机效果而反复改变宽度。只有刚追加的范围参与透明度动画，旧内容始终保持可读。即使多个片段在五百毫秒内连续到达，它们也会保留各自的开始时间，不会在下一批内容到来时突然跳到完全不透明。

    第二部分关注阅读控制。默认情况下，视口会跟随最新内容，适合用户等待回答完成的场景。如果用户主动向上滚动查看前文，自动跟随会立即暂停，避免界面把阅读位置强行拉回底部。此后新内容仍会继续生成，底部按钮会提示累计的新片段数量；用户可以在合适的时候一键回到最新位置。

    第三部分覆盖多语言边界。中文分句、English words, punctuation, emoji 👋🏽🚀、分解组合字符 é，以及阿拉伯语片段 مرحباً بالعالم 都会进入同一条 UTF-16 范围链路。分块过程不会切开扩展字符簇，渐显范围也必须保持有序且互不重叠。

    第四部分模拟更接近真实回答的段落结构。生成过程可能包含换行、较长句子和短暂暂停，用户仍应看到连续而克制的视觉反馈。暂停只停止新的内容追加，已经开始的渐显会自然完成；关闭动画则立即显示当前最终文本，后续片段也直接出现。重置操作会同时清空文本、进度、未读片段和滚动位置。

    最后需要强调，这个页面仍然是隔离的 UI/UX PoC。它使用确定性的本地文本和延时来模拟模型输出，不代表正式的网络流式协议、解析调度或背压策略。后续实现真正的 StreamingMarkdownSession 时，可以复用这里验证过的交互规则，但输入累积、过期解析取消、文档 diff 和稳定 Block 重组必须由核心架构独立负责。
""".trimIndent()

internal const val LONG_STREAM_PRIMARY_ACTION_TAG = "long-stream-primary-action"
internal const val LONG_STREAM_RESET_TAG = "long-stream-reset"
internal const val LONG_STREAM_TEXT_TAG = "long-stream-text"
internal const val LONG_STREAM_STATUS_TAG = "long-stream-status"
internal const val LONG_STREAM_VIEWPORT_TAG = "long-stream-viewport"
internal const val LONG_STREAM_JUMP_TO_LATEST_TAG = "long-stream-jump-latest"
internal const val LONG_STREAM_ANIMATION_SWITCH_TAG = "long-stream-animation-switch"
internal const val LONG_STREAM_AUTO_FOLLOW_SWITCH_TAG = "long-stream-auto-follow-switch"

private val LATEST_THRESHOLD = 48.dp
private val LONG_TEXT_VIEWPORT_HEIGHT = 420.dp
private val LATEST_BUTTON_CLEARANCE = 64.dp
private const val SETTLE_FRAME_ALLOWANCE_MILLIS = 34f

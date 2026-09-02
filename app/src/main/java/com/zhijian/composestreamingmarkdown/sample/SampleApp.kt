package com.zhijian.composestreamingmarkdown.sample

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zhijian.composestreamingmarkdown.R
import com.zhijian.composestreamingmarkdown.compose.FollowMotionSpec
import com.zhijian.composestreamingmarkdown.compose.CodeHighlightPalette
import com.zhijian.composestreamingmarkdown.compose.MarkdownGeometryState
import com.zhijian.composestreamingmarkdown.compose.MarkdownImageClickEvent
import com.zhijian.composestreamingmarkdown.compose.MarkdownImagePolicy
import com.zhijian.composestreamingmarkdown.compose.MarkdownInteractionHandler
import com.zhijian.composestreamingmarkdown.compose.MarkdownMotionSpec
import com.zhijian.composestreamingmarkdown.compose.MarkdownPresentationEvent
import com.zhijian.composestreamingmarkdown.compose.MarkdownResourceLifecycleState
import com.zhijian.composestreamingmarkdown.compose.MarkdownResourceRenderers
import com.zhijian.composestreamingmarkdown.compose.MarkdownTextSelectionConfig
import com.zhijian.composestreamingmarkdown.compose.MarkdownTextSelectionState
import com.zhijian.composestreamingmarkdown.compose.MarkdownTheme
import com.zhijian.composestreamingmarkdown.compose.RevealLedger
import com.zhijian.composestreamingmarkdown.compose.ScrollViewportAdapter
import com.zhijian.composestreamingmarkdown.compose.StreamingFollowController
import com.zhijian.composestreamingmarkdown.compose.StreamingFollowEffect
import com.zhijian.composestreamingmarkdown.compose.StreamingFollowState
import com.zhijian.composestreamingmarkdown.compose.StreamingGeometryEffect
import com.zhijian.composestreamingmarkdown.compose.StreamingMarkdownDocument
import com.zhijian.composestreamingmarkdown.compose.StreamingTextSelectionFollowEffect
import com.zhijian.composestreamingmarkdown.compose.markdownGeometryViewport
import com.zhijian.composestreamingmarkdown.compose.rememberMarkdownGeometryState
import com.zhijian.composestreamingmarkdown.compose.rememberMarkdownResourceLifecycleState
import com.zhijian.composestreamingmarkdown.compose.rememberMarkdownTextSelectionState
import com.zhijian.composestreamingmarkdown.compose.rememberRevealLedger
import com.zhijian.composestreamingmarkdown.compose.rememberScrollViewportAdapter
import com.zhijian.composestreamingmarkdown.core.BlockChange
import com.zhijian.composestreamingmarkdown.core.MarkdownLink
import com.zhijian.composestreamingmarkdown.core.MarkdownUpdate
import com.zhijian.composestreamingmarkdown.core.StreamingMarkdownSession
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import com.zhijian.composestreamingmarkdown.image.coil.CoilMarkdownImageLoader
import com.zhijian.composestreamingmarkdown.image.coil.createMarkdownPrivateImageLoader
import com.zhijian.composestreamingmarkdown.math.katex.KaTeXMarkdownMathRenderer
import com.zhijian.composestreamingmarkdown.parser.JetBrainsMarkdownParserFactory
import java.net.URI
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
internal fun SampleApp(
    initialDemoId: String? = null,
    autoPlayInitialDemo: Boolean = false,
    initialReplaySpeed: SampleReplaySpeed? = null,
) {
    var selectedDemo by remember(initialDemoId) {
        mutableStateOf(SampleCatalog.find(initialDemoId))
    }
    var shouldAutoPlay by remember(initialDemoId, autoPlayInitialDemo) {
        mutableStateOf(autoPlayInitialDemo)
    }

    BackHandler(enabled = selectedDemo != null) {
        selectedDemo = null
        shouldAutoPlay = false
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        val demo = selectedDemo
        if (demo == null) {
            SampleCatalogScreen(
                onOpenDemo = {
                    selectedDemo = it
                    shouldAutoPlay = true
                },
            )
        } else {
            key(demo.demoId) {
                SampleDetailScreen(
                    demo = demo,
                    autoPlay = shouldAutoPlay,
                    initialReplaySpeed = initialReplaySpeed,
                    onBack = {
                        selectedDemo = null
                        shouldAutoPlay = false
                    },
                )
            }
        }
    }
}

@Composable
private fun SampleCatalogScreen(
    onOpenDemo: (SampleDemo) -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag(SAMPLE_CATALOG_TAG),
        contentPadding = PaddingValues(start = 24.dp, top = 36.dp, end = 24.dp, bottom = 40.dp),
    ) {
        item(key = "catalog-intro") {
            Text(
                text = stringResource(R.string.sample_catalog_eyebrow),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.sample_catalog_title),
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.sample_catalog_intro),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(44.dp))
        }

        SampleCategory.entries.forEach { category ->
            item(key = "category-${category.name}") {
                Text(
                    text = stringResource(category.titleRes),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            items(
                items = SampleCatalog.demos.filter { it.category == category },
                key = SampleDemo::demoId,
            ) { demo ->
                SampleCatalogRow(demo = demo, onClick = { onOpenDemo(demo) })
            }
            item(key = "category-space-${category.name}") { Spacer(Modifier.height(34.dp)) }
        }
    }
}

@Composable
private fun SampleCatalogRow(
    demo: SampleDemo,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("$SAMPLE_DEMO_ROW_PREFIX${demo.demoId}")
            .padding(vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(demo.titleRes),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(5.dp))
            Text(
                text = stringResource(demo.summaryRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(20.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Stable
private class SampleRuntime(
    val session: StreamingMarkdownSession,
    val scrollState: ScrollState,
    val viewport: ScrollViewportAdapter,
    val followController: StreamingFollowController,
    val revealLedger: RevealLedger,
    val geometryState: MarkdownGeometryState,
    val resourceLifecycleState: MarkdownResourceLifecycleState,
    val textSelectionState: MarkdownTextSelectionState,
) {
    var presentationSequence by mutableLongStateOf(0)
    var lastPresentedRevision by mutableLongStateOf(-1)
    var completionNotifiedRevision by mutableLongStateOf(-1)

    fun clearPresentationState() {
        presentationSequence = 0
        lastPresentedRevision = -1
        completionNotifiedRevision = -1
        revealLedger.clear()
        geometryState.clear()
        textSelectionState.clearSelection()
    }
}

@Composable
private fun rememberSampleRuntime(): SampleRuntime {
    val scope = rememberCoroutineScope()
    val session = remember(scope) {
        StreamingMarkdownSession(
            parserFactory = JetBrainsMarkdownParserFactory(),
            parentScope = scope,
        )
    }
    val scrollState = rememberScrollState()
    val viewport = rememberScrollViewportAdapter(scrollState)
    val followController = remember { StreamingFollowController() }
    val revealLedger = rememberRevealLedger()
    val geometryState = rememberMarkdownGeometryState()
    val resourceLifecycleState = rememberMarkdownResourceLifecycleState()
    val textSelectionState = rememberMarkdownTextSelectionState()
    val runtime = remember(
        session,
        scrollState,
        viewport,
        followController,
        revealLedger,
        geometryState,
        resourceLifecycleState,
        textSelectionState,
    ) {
        SampleRuntime(
            session = session,
            scrollState = scrollState,
            viewport = viewport,
            followController = followController,
            revealLedger = revealLedger,
            geometryState = geometryState,
            resourceLifecycleState = resourceLifecycleState,
            textSelectionState = textSelectionState,
        )
    }
    DisposableEffect(runtime) {
        onDispose { runtime.session.close() }
    }
    return runtime
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun SampleDetailScreen(
    demo: SampleDemo,
    autoPlay: Boolean,
    initialReplaySpeed: SampleReplaySpeed?,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val languageTag = LocalConfiguration.current.locales.toLanguageTags()
    val content = remember(demo.demoId, languageTag) {
        expandFixture(readRawText(context, demo.fixtureRes), demo.minimumCharacters)
    }
    val runtime = rememberSampleRuntime()
    val documentState by runtime.session.state.collectAsState()
    val inputState by runtime.session.inputState.collectAsState()
    val followState by runtime.followController.state.collectAsState()
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf(if (autoPlay) SamplePlaybackMode.Streaming else SamplePlaybackMode.Static) }
    var playbackState by remember { mutableStateOf(SamplePlaybackState.Idle) }
    var speed by remember(demo.demoId, initialReplaySpeed) {
        mutableStateOf(initialReplaySpeed ?: speedForProfile(demo.replayProfile))
    }
    var revealEnabled by remember { mutableStateOf(true) }
    var followEnabled by remember { mutableStateOf(true) }
    var scrollMotionEnabled by remember { mutableStateOf(true) }
    var showSettings by remember { mutableStateOf(false) }
    var generationJob by remember { mutableStateOf<Job?>(null) }
    var chunkIndex by remember { mutableIntStateOf(0) }
    var accumulated by remember { mutableStateOf("") }

    val imagePolicy = remember { MarkdownImagePolicy.HttpsAllowlist(setOf("images.unsplash.com")) }
    val privateImageLoader = remember(context, imagePolicy) {
        createMarkdownPrivateImageLoader(context, imagePolicy)
    }
    val imageLoader = remember(privateImageLoader, imagePolicy) {
        CoilMarkdownImageLoader(privateImageLoader, imagePolicy)
    }
    val mathRenderer = remember(context) { KaTeXMarkdownMathRenderer(context) }
    val resourceRenderers = remember(imageLoader, imagePolicy, mathRenderer) {
        MarkdownResourceRenderers(
            imageLoader = imageLoader,
            imagePolicy = imagePolicy,
            mathRenderer = mathRenderer,
        )
    }
    val uriHandler = LocalUriHandler.current
    val interactionHandler = remember(uriHandler) {
        object : MarkdownInteractionHandler {
            override fun onLinkClick(link: MarkdownLink) {
                val scheme = runCatching { URI(link.destination).scheme }.getOrNull()
                if (scheme.equals("https", true) || scheme.equals("http", true)) {
                    uriHandler.openUri(link.destination)
                }
            }

            override fun onImageClick(event: MarkdownImageClickEvent) = Unit
        }
    }
    DisposableEffect(privateImageLoader, mathRenderer) {
        onDispose {
            generationJob?.cancel()
            privateImageLoader.shutdown()
            mathRenderer.close()
        }
    }

    val markdownTheme = MarkdownTheme(
        linkColor = MaterialTheme.colorScheme.onSurface,
        inlineCodeBackground = MaterialTheme.colorScheme.surfaceVariant,
        quoteBarColor = MaterialTheme.colorScheme.onSurface,
        codeBlockBackground = MaterialTheme.colorScheme.surfaceVariant,
        codeBlockContentColor = MaterialTheme.colorScheme.onSurface,
        thematicBreakColor = MaterialTheme.colorScheme.outlineVariant,
        tableBorderColor = MaterialTheme.colorScheme.outlineVariant,
        tableHeaderBackground = MaterialTheme.colorScheme.surfaceVariant,
        imagePlaceholderBackground = MaterialTheme.colorScheme.surfaceVariant,
        resourceErrorColor = MaterialTheme.colorScheme.onSurfaceVariant,
        codeHighlightPalette = CodeHighlightPalette(
            code = MaterialTheme.colorScheme.onSurface,
            keyword = MaterialTheme.colorScheme.onSurface,
            string = MaterialTheme.colorScheme.onSurfaceVariant,
            literal = MaterialTheme.colorScheme.onSurface,
            comment = MaterialTheme.colorScheme.onSurfaceVariant,
            metadata = MaterialTheme.colorScheme.onSurfaceVariant,
            multilineComment = MaterialTheme.colorScheme.onSurfaceVariant,
            punctuation = MaterialTheme.colorScheme.onSurface,
            mark = MaterialTheme.colorScheme.onSurface,
        ),
        codeBlockCornerRadius = 4.dp,
        resourceCornerRadius = 4.dp,
        blockActionCornerRadius = 2.dp,
    )
    val motionSpec = if (mode == SamplePlaybackMode.Static || !revealEnabled) {
        MarkdownMotionSpec.None
    } else {
        MarkdownMotionSpec()
    }

    StreamingFollowEffect(
        controller = runtime.followController,
        viewport = runtime.viewport,
        motionSpec = FollowMotionSpec(enabled = scrollMotionEnabled),
    )
    StreamingGeometryEffect(
        geometryState = runtime.geometryState,
        controller = runtime.followController,
        viewport = runtime.viewport,
    )
    StreamingTextSelectionFollowEffect(
        selectionState = runtime.textSelectionState,
        controller = runtime.followController,
    )

    suspend fun resetSession() {
        runtime.session.submit(MarkdownUpdate.Reset)
        runtime.resourceLifecycleState.cancelScope()
        runtime.clearPresentationState()
        runtime.followController.reset(enabled = followEnabled, initiallyAtEnd = true)
        runtime.scrollState.scrollTo(0)
        chunkIndex = 0
        accumulated = ""
    }

    fun startStreaming(fromBeginning: Boolean) {
        val previousJob = generationJob
        playbackState = SamplePlaybackState.Playing
        generationJob = scope.launch generation@{
            previousJob?.cancelAndJoin()
            if (fromBeginning) resetSession()
            val profile = speed.profile
            val chunks = streamGraphemeChunks(
                text = content,
                targetGraphemeCount = profile.graphemesPerChunk,
                flushAtNewline = profile.flushAtNewline,
            )
            while (chunkIndex < chunks.size && isActive) {
                val chunk = chunks[chunkIndex]
                accumulated += chunk
                runtime.session.submit(profile.update(accumulated, chunk))
                chunkIndex += 1
                if (chunkIndex < chunks.size) delay(profile.intervalMillis)
            }
            if (isActive && chunkIndex == chunks.size) {
                val sessionId = runtime.session.inputState.value.sessionId
                runtime.session.submit(MarkdownUpdate.Complete)
                runtime.session.awaitTerminal(sessionId)
                playbackState = SamplePlaybackState.Completed
            }
        }
    }

    fun showStaticDocument() {
        val previousJob = generationJob
        generationJob = scope.launch {
            previousJob?.cancelAndJoin()
            resetSession()
            runtime.session.submit(MarkdownUpdate.ReplaceSnapshot(content))
            val sessionId = runtime.session.inputState.value.sessionId
            runtime.session.submit(MarkdownUpdate.Complete)
            runtime.session.awaitTerminal(sessionId)
            chunkIndex = 1
            accumulated = content
            playbackState = SamplePlaybackState.Completed
        }
    }

    fun setMode(newMode: SamplePlaybackMode) {
        if (mode == newMode) return
        mode = newMode
        if (newMode == SamplePlaybackMode.Static) {
            showStaticDocument()
        } else {
            startStreaming(fromBeginning = true)
        }
    }

    LaunchedEffect(demo.demoId) {
        if (mode == SamplePlaybackMode.Streaming) {
            startStreaming(fromBeginning = true)
        } else {
            showStaticDocument()
        }
    }
    LaunchedEffect(followEnabled) {
        runtime.followController.setEnabled(
            enabled = followEnabled,
            isAtEnd = runtime.viewport.distanceToEndPx() <= 24f,
        )
    }

    Scaffold(
        modifier = Modifier.testTag("$SAMPLE_DETAIL_PREFIX${demo.demoId}"),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background,
                ),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag(SAMPLE_BACK_TAG)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.sample_back),
                        )
                    }
                },
                title = {
                    Column {
                        Text(
                            text = stringResource(demo.titleRes),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(
                                R.string.sample_character_count,
                                inputState.sourceLength,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { showSettings = true },
                        modifier = Modifier.testTag(SAMPLE_SETTINGS_TAG),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = stringResource(R.string.sample_options),
                        )
                    }
                },
            )
        },
        bottomBar = {
            SamplePlaybackBar(
                mode = mode,
                state = playbackState,
                onPlayPause = {
                    when (playbackState) {
                        SamplePlaybackState.Playing -> {
                            generationJob?.cancel()
                            playbackState = SamplePlaybackState.Paused
                        }
                        SamplePlaybackState.Paused -> startStreaming(fromBeginning = false)
                        SamplePlaybackState.Idle,
                        SamplePlaybackState.Completed,
                        -> if (mode == SamplePlaybackMode.Static) {
                            showStaticDocument()
                        } else {
                            startStreaming(fromBeginning = true)
                        }
                    }
                },
                onReplay = {
                    if (mode == SamplePlaybackMode.Static) showStaticDocument()
                    else startStreaming(fromBeginning = true)
                },
                onOptions = { showSettings = true },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(runtime.scrollState)
                    .markdownGeometryViewport(runtime.geometryState)
                    .testTag(SAMPLE_VIEWPORT_TAG)
                    .padding(horizontal = 24.dp, vertical = 18.dp),
            ) {
                Text(
                    text = stringResource(demo.summaryRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(28.dp))
                StreamingMarkdownDocument(
                    state = documentState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(SAMPLE_DOCUMENT_TAG),
                    motionSpec = motionSpec,
                    revealLedger = runtime.revealLedger,
                    textStyle = TextStyle(
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 17.sp,
                        lineHeight = 27.sp,
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    theme = markdownTheme,
                    interactionHandler = interactionHandler,
                    resourceRenderers = resourceRenderers,
                    resourceLifecycleState = runtime.resourceLifecycleState,
                    geometryState = runtime.geometryState,
                    textSelectionConfig = MarkdownTextSelectionConfig(enabled = true),
                    textSelectionState = runtime.textSelectionState,
                    onPresentationEvent = { event ->
                        if (
                            event.sessionId != documentState.sessionId ||
                            event.documentRevision != documentState.documentRevision
                        ) return@StreamingMarkdownDocument
                        when (event) {
                            is MarkdownPresentationEvent.DocumentPresented -> {
                                if (runtime.lastPresentedRevision != event.documentRevision) {
                                    runtime.lastPresentedRevision = event.documentRevision
                                    val changed = documentState.diff?.changes?.any {
                                        it !is BlockChange.Unchanged
                                    } == true
                                    if (changed) {
                                        runtime.presentationSequence += 1
                                        runtime.followController.onContentChanged(
                                            runtime.presentationSequence,
                                        )
                                    }
                                }
                                if (
                                    documentState.phase == StreamingSessionPhase.Completed &&
                                    runtime.completionNotifiedRevision != event.documentRevision
                                ) {
                                    runtime.completionNotifiedRevision = event.documentRevision
                                    runtime.followController.onGenerationComplete()
                                }
                            }
                            is MarkdownPresentationEvent.LayoutSizeChanged -> Unit
                        }
                    },
                )
                Spacer(Modifier.height(28.dp))
            }

            if (
                followState is StreamingFollowState.PausedByUser ||
                followState is StreamingFollowState.ReturningToLatest
            ) {
                OutlinedButton(
                    onClick = runtime.followController::returnToLatest,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(16.dp)
                        .testTag(SAMPLE_RETURN_TO_LATEST_TAG),
                    shape = RectangleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                ) {
                    Icon(Icons.Rounded.ArrowDownward, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.sample_return_to_latest))
                }
            }
        }
    }

    if (showSettings) {
        SampleSettingsSheet(
            mode = mode,
            speed = speed,
            revealEnabled = revealEnabled,
            followEnabled = followEnabled,
            scrollMotionEnabled = scrollMotionEnabled,
            onModeChange = ::setMode,
            onSpeedChange = { speed = it },
            onRevealChange = { revealEnabled = it },
            onFollowChange = { followEnabled = it },
            onScrollMotionChange = { scrollMotionEnabled = it },
            onDismiss = { showSettings = false },
        )
    }
}

@Composable
private fun SamplePlaybackBar(
    mode: SamplePlaybackMode,
    state: SamplePlaybackState,
    onPlayPause: () -> Unit,
    onReplay: () -> Unit,
    onOptions: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RectangleShape,
        modifier = Modifier.navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onPlayPause, modifier = Modifier.testTag(SAMPLE_PLAY_PAUSE_TAG)) {
                Icon(
                    imageVector = if (state == SamplePlaybackState.Playing) {
                        Icons.Rounded.Pause
                    } else {
                        Icons.Rounded.PlayArrow
                    },
                    contentDescription = stringResource(
                        if (state == SamplePlaybackState.Playing) R.string.sample_pause
                        else R.string.sample_play,
                    ),
                )
            }
            IconButton(onClick = onReplay, modifier = Modifier.testTag(SAMPLE_REPLAY_TAG)) {
                Icon(Icons.Rounded.Replay, contentDescription = stringResource(R.string.sample_replay))
            }
            Spacer(Modifier.width(8.dp))
            VerticalDivider(
                modifier = Modifier
                    .height(24.dp),
                color = MaterialTheme.colorScheme.outlineVariant,
            )
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(
                        if (mode == SamplePlaybackMode.Static) R.string.sample_mode_static
                        else R.string.sample_mode_streaming,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    text = playbackStateLabel(state),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onOptions) {
                Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.sample_options))
            }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun SampleSettingsSheet(
    mode: SamplePlaybackMode,
    speed: SampleReplaySpeed,
    revealEnabled: Boolean,
    followEnabled: Boolean,
    scrollMotionEnabled: Boolean,
    onModeChange: (SamplePlaybackMode) -> Unit,
    onSpeedChange: (SampleReplaySpeed) -> Unit,
    onRevealChange: (Boolean) -> Unit,
    onFollowChange: (Boolean) -> Unit,
    onScrollMotionChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 24.dp, bottom = 36.dp),
        ) {
            Text(stringResource(R.string.sample_playback_settings), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(24.dp))
            Text(stringResource(R.string.sample_mode), style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SampleModeButton(
                    selected = mode == SamplePlaybackMode.Static,
                    label = stringResource(R.string.sample_mode_static),
                    onClick = { onModeChange(SamplePlaybackMode.Static) },
                )
                SampleModeButton(
                    selected = mode == SamplePlaybackMode.Streaming,
                    label = stringResource(R.string.sample_mode_streaming),
                    onClick = { onModeChange(SamplePlaybackMode.Streaming) },
                )
            }
            Spacer(Modifier.height(24.dp))
            Text(stringResource(R.string.sample_speed), style = MaterialTheme.typography.labelMedium)
            SampleReplaySpeed.entries.forEach { value ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSpeedChange(value) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = speed == value, onClick = { onSpeedChange(value) })
                    Text(speedLabel(value), style = MaterialTheme.typography.bodyMedium)
                }
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SampleSettingSwitch(
                label = stringResource(R.string.sample_reveal),
                checked = revealEnabled,
                onCheckedChange = onRevealChange,
            )
            SampleSettingSwitch(
                label = stringResource(R.string.sample_follow),
                checked = followEnabled,
                onCheckedChange = onFollowChange,
            )
            SampleSettingSwitch(
                label = stringResource(R.string.sample_scroll_motion),
                checked = scrollMotionEnabled,
                onCheckedChange = onScrollMotionChange,
            )
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.sample_done))
            }
        }
    }
}

@Composable
private fun SampleModeButton(selected: Boolean, label: String, onClick: () -> Unit) {
    if (selected) {
        Button(onClick = onClick, shape = RectangleShape) { Text(label) }
    } else {
        OutlinedButton(onClick = onClick, shape = RectangleShape) { Text(label) }
    }
}

@Composable
private fun SampleSettingSwitch(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun playbackStateLabel(state: SamplePlaybackState): String = stringResource(
    when (state) {
        SamplePlaybackState.Idle -> R.string.sample_state_ready
        SamplePlaybackState.Playing -> R.string.sample_state_playing
        SamplePlaybackState.Paused -> R.string.sample_state_paused
        SamplePlaybackState.Completed -> R.string.sample_state_complete
    },
)

@Composable
private fun speedLabel(speed: SampleReplaySpeed): String = stringResource(
    when (speed) {
        SampleReplaySpeed.Slow -> R.string.sample_speed_slow
        SampleReplaySpeed.Normal -> R.string.sample_speed_normal
        SampleReplaySpeed.Fast -> R.string.sample_speed_fast
    },
)

private fun speedForProfile(profile: SampleReplayProfile): SampleReplaySpeed =
    SampleReplaySpeed.entries.minBy { candidate ->
        kotlin.math.abs(candidate.profile.intervalMillis - profile.intervalMillis)
    }

private fun readRawText(context: Context, rawResource: Int): String =
    context.resources.openRawResource(rawResource).bufferedReader().use { it.readText() }.trim()

internal const val SAMPLE_CATALOG_TAG = "sample-catalog"
internal const val SAMPLE_DEMO_ROW_PREFIX = "sample-demo-"
internal const val SAMPLE_DETAIL_PREFIX = "sample-detail-"
internal const val SAMPLE_BACK_TAG = "sample-back"
internal const val SAMPLE_SETTINGS_TAG = "sample-settings"
internal const val SAMPLE_VIEWPORT_TAG = "sample-viewport"
internal const val SAMPLE_DOCUMENT_TAG = "sample-document"
internal const val SAMPLE_PLAY_PAUSE_TAG = "sample-play-pause"
internal const val SAMPLE_REPLAY_TAG = "sample-replay"
internal const val SAMPLE_RETURN_TO_LATEST_TAG = "sample-return-to-latest"

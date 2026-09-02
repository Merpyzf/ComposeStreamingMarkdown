package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.zhijian.composestreamingmarkdown.core.BlockChange
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.MarkdownBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownBlockType
import com.zhijian.composestreamingmarkdown.core.MarkdownDocumentState
import com.zhijian.composestreamingmarkdown.core.InlineTextBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownListKind
import com.zhijian.composestreamingmarkdown.core.MarkdownPlainTextSerializer
import com.zhijian.composestreamingmarkdown.core.StreamingMarkdownSafetyPolicy
import com.zhijian.composestreamingmarkdown.core.TaskListState
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import com.zhijian.composestreamingmarkdown.core.firstSafetyViolation
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.toPersistentList

typealias MarkdownBlockRenderer = @Composable (MarkdownBlockRenderContext) -> Unit

enum class MarkdownBlockSelectionMode {
    /** Consecutive compatible text blocks share one native selection area. */
    AdjacentText,

    /** The block owns a native selection area that never crosses its outer boundary. */
    IndependentText,

    /** No native selection area is installed by the document renderer. */
    Excluded,
}

@ConsistentCopyVisibility
@Immutable
data class MarkdownBlockPresentation internal constructor(
    val block: MarkdownBlock,
    val textUpdate: TextContentUpdate,
)

/** Semantic list metadata resolved by a parent list and available to custom item renderers. */
@Immutable
data class MarkdownListItemPresentation(
    val listKind: MarkdownListKind,
    val itemIndex: Int,
    val actualNumber: Int?,
    val nestingDepth: Int,
    val taskState: TaskListState,
    val sourceMarker: String,
    val markerText: String,
    val sharedMarkerGutterWidth: Dp,
) {
    init {
        require(itemIndex >= 0) { "List item index must be non-negative" }
        require(nestingDepth >= 0) { "List nesting depth must be non-negative" }
        require(actualNumber == null || actualNumber >= 0) {
            "Ordered list number must be non-negative"
        }
        require(sourceMarker.isNotBlank()) { "List source marker must not be blank" }
        require(markerText.isNotBlank()) { "Visual list marker must not be blank" }
        require(sharedMarkerGutterWidth >= 0.dp) {
            "Shared list marker gutter must be non-negative"
        }
    }
}

@Stable
class MarkdownBlockRenderContext internal constructor(
    val presentation: MarkdownBlockPresentation,
    val modifier: Modifier,
    val revealLedger: RevealLedger,
    val frameClock: RevealFrameClock,
    internal val motionRuntime: MarkdownMotionRuntime,
    val revealBackend: TextRevealBackend,
    val motionSpec: MarkdownMotionSpec,
    private val sessionPhaseState: State<StreamingSessionPhase>,
    val textStyle: TextStyle,
    val theme: MarkdownTheme,
    val interactionHandler: MarkdownInteractionHandler,
    val resourceRenderers: MarkdownResourceRenderers,
    val resourceLifecycleState: MarkdownResourceLifecycleState,
    val sessionId: String,
    val codeHighlighterFactory: CodeHighlighterFactory,
    val codeHighlightCache: CodeHighlightCache,
    val observer: TextRenderObserver?,
    val geometryState: MarkdownGeometryState,
    internal val textSelectionState: MarkdownTextSelectionState,
    val listItemPresentation: MarkdownListItemPresentation?,
    val listDepth: Int,
    val geometryDepth: Int,
    val topLevelOrder: Int,
    val topLevelBlockId: BlockId,
    private val environment: MarkdownRenderEnvironment,
) {
    val block: MarkdownBlock
        get() = presentation.block

    /** Read lazily so only renderers whose behavior depends on completion observe phase changes. */
    val sessionPhase: StreamingSessionPhase
        get() = sessionPhaseState.value

    internal fun annotatedContent(
        block: InlineTextBlock,
        content: InlineContent = block.content,
    ): MarkdownAnnotatedContent = environment.annotatedContentCache.resolve(
        blockId = block.id,
        content = content,
        theme = theme,
        interactionHandler = interactionHandler,
    )

    /** Recursively renders one stable child without exposing registry internals. */
    @Composable
    fun RenderChild(
        child: MarkdownBlock,
        modifier: Modifier = Modifier,
        textStyle: TextStyle = this.textStyle,
        listItemPresentation: MarkdownListItemPresentation? = null,
        listDepth: Int = this.listDepth,
    ) {
        StableMarkdownBlock(
            block = child,
            modifier = modifier,
            textStyle = textStyle,
            listItemPresentation = listItemPresentation,
            listDepth = listDepth,
            geometryDepth = geometryDepth + 1,
            topLevelOrder = topLevelOrder,
            topLevelBlockId = topLevelBlockId,
            environment = environment,
        )
    }
}

@Stable
class BlockRendererRegistry private constructor(
    private val renderers: Map<MarkdownBlockType, MarkdownBlockRenderer>,
    private val selectionModes: Map<MarkdownBlockType, MarkdownBlockSelectionMode>,
    private val fallback: MarkdownBlockRenderer,
    private val fallbackSelectionMode: MarkdownBlockSelectionMode,
) {
    internal fun rendererFor(type: MarkdownBlockType): MarkdownBlockRenderer = renderers[type] ?: fallback

    internal fun selectionModeFor(type: MarkdownBlockType): MarkdownBlockSelectionMode =
        selectionModes[type] ?: fallbackSelectionMode

    class Builder {
        private val renderers = LinkedHashMap<MarkdownBlockType, MarkdownBlockRenderer>()
        private val selectionModes =
            LinkedHashMap<MarkdownBlockType, MarkdownBlockSelectionMode>()
        private var fallback: MarkdownBlockRenderer = DefaultFallbackRenderer
        private var fallbackSelectionMode: MarkdownBlockSelectionMode =
            MarkdownBlockSelectionMode.Excluded

        fun register(type: MarkdownBlockType, renderer: MarkdownBlockRenderer): Builder = apply {
            renderers[type] = renderer
            selectionModes[type] = MarkdownBlockSelectionMode.Excluded
        }

        fun register(
            type: MarkdownBlockType,
            selectionMode: MarkdownBlockSelectionMode,
            renderer: MarkdownBlockRenderer,
        ): Builder = apply {
            renderers[type] = renderer
            selectionModes[type] = selectionMode
        }

        fun fallback(renderer: MarkdownBlockRenderer): Builder = apply {
            fallback = renderer
            fallbackSelectionMode = MarkdownBlockSelectionMode.Excluded
        }

        fun fallback(
            selectionMode: MarkdownBlockSelectionMode,
            renderer: MarkdownBlockRenderer,
        ): Builder = apply {
            fallback = renderer
            fallbackSelectionMode = selectionMode
        }

        fun build(): BlockRendererRegistry = BlockRendererRegistry(
            renderers = renderers.toMap(),
            selectionModes = selectionModes.toMap(),
            fallback = fallback,
            fallbackSelectionMode = fallbackSelectionMode,
        )
    }

    companion object {
        fun default(): BlockRendererRegistry = Builder()
            .register(
                MarkdownBlockType.Paragraph,
                MarkdownBlockSelectionMode.AdjacentText,
                DefaultParagraphRenderer,
            )
            .register(
                MarkdownBlockType.Heading,
                MarkdownBlockSelectionMode.AdjacentText,
                DefaultHeadingRenderer,
            )
            .register(
                MarkdownBlockType.List,
                MarkdownBlockSelectionMode.IndependentText,
                DefaultListRenderer,
            )
            .register(MarkdownBlockType.ListItem, DefaultListItemRenderer)
            .register(
                MarkdownBlockType.BlockQuote,
                MarkdownBlockSelectionMode.IndependentText,
                DefaultBlockQuoteRenderer,
            )
            .register(
                MarkdownBlockType.CodeBlock,
                MarkdownBlockSelectionMode.IndependentText,
                DefaultCodeBlockRenderer,
            )
            .register(MarkdownBlockType.ThematicBreak, DefaultThematicBreakRenderer)
            .register(MarkdownBlockType.Table, DefaultTableRenderer)
            .register(MarkdownBlockType.TableRow, DefaultTableRowRenderer)
            .register(MarkdownBlockType.TableCell, DefaultTableCellRenderer)
            .register(MarkdownBlockType.Image, DefaultImageRenderer)
            .register(MarkdownBlockType.Math, DefaultMathBlockRenderer)
            .register(
                MarkdownBlockType.Unsupported,
                MarkdownBlockSelectionMode.AdjacentText,
                DefaultFallbackRenderer,
            )
            .build()
    }
}

sealed interface MarkdownPresentationEvent {
    val sessionId: String
    val documentRevision: Long

    data class DocumentPresented(
        override val sessionId: String,
        override val documentRevision: Long,
    ) : MarkdownPresentationEvent

    data class LayoutSizeChanged(
        override val sessionId: String,
        override val documentRevision: Long,
        val size: IntSize,
    ) : MarkdownPresentationEvent
}

/**
 * Renders a recursive immutable Markdown document. This component deliberately owns neither a
 * parent chat list nor scroll state; hosts connect presentation events to a follow controller.
 */
@Composable
fun StreamingMarkdownDocument(
    state: MarkdownDocumentState,
    modifier: Modifier = Modifier,
    motionSpec: MarkdownMotionSpec = MarkdownMotionSpec(),
    revealLedger: RevealLedger = rememberRevealLedger(),
    revealBackend: TextRevealBackend = DrawPhaseTextRevealBackend,
    rendererRegistry: BlockRendererRegistry = remember { BlockRendererRegistry.default() },
    textStyle: TextStyle = TextStyle.Default,
    theme: MarkdownTheme = MarkdownTheme(),
    interactionHandler: MarkdownInteractionHandler = MarkdownInteractionHandler.None,
    resourceRenderers: MarkdownResourceRenderers = MarkdownResourceRenderers.None,
    resourceLifecycleState: MarkdownResourceLifecycleState =
        rememberMarkdownResourceLifecycleState(),
    codeHighlighterFactory: CodeHighlighterFactory = DefaultCodeHighlighterFactory,
    codeHighlightCache: CodeHighlightCache = rememberCodeHighlightCache(),
    observer: TextRenderObserver? = null,
    geometryState: MarkdownGeometryState = rememberMarkdownGeometryState(),
    textSelectionConfig: MarkdownTextSelectionConfig = MarkdownTextSelectionConfig(),
    textSelectionState: MarkdownTextSelectionState = rememberMarkdownTextSelectionState(),
    safetyPolicy: StreamingMarkdownSafetyPolicy = StreamingMarkdownSafetyPolicy(),
    onPresentationEvent: ((MarkdownPresentationEvent) -> Unit)? = null,
    timeSource: RevealTimeSource = SystemRevealTimeSource,
) {
    val sessionRevealBackend = revealLedger.resolveBackend(
        sessionId = state.sessionId,
        candidate = revealBackend,
    )
    val presentedState = if (textSelectionConfig.enabled) {
        textSelectionState.stateForPresentation(state)
    } else {
        state
    }
    val rendererSafetyViolation = remember(presentedState.document, safetyPolicy) {
        presentedState.document.firstSafetyViolation(safetyPolicy)
    }
    if (rendererSafetyViolation != null) {
        val safeText = remember(presentedState.document, presentedState.source) {
            presentedState.source.takeIf {
                it.length == presentedState.document.sourceLength && it.isNotEmpty()
            } ?: MarkdownPlainTextSerializer.serialize(presentedState.document)
        }
        BasicText(text = safeText, modifier = modifier, style = textStyle)
        return
    }
    val motionRuntime = rememberMarkdownMotionRuntime(
        ledger = revealLedger,
        timeSource = timeSource,
        isSpecEnabled = motionSpec.enabled,
        isRevisionSuppressed = textSelectionState.isSelectionActive ||
            textSelectionState.suppressesTransientMotion(
                sessionId = presentedState.sessionId,
                documentRevision = presentedState.documentRevision,
            ),
    )
    val frameClock = motionRuntime.frameClock
    val blockChanges = remember(
        presentedState.sessionId,
        presentedState.documentRevision,
        presentedState.diff,
    ) {
        buildMap {
            presentedState.diff?.changes?.forEach { change ->
                if (change !is BlockChange.Unchanged) put(change.blockId, change)
            }
        }
    }
    val presentationIndex = remember(
        presentedState.sessionId,
        presentedState.documentRevision,
    ) {
        MarkdownPresentationIndex.create(presentedState.document)
    }
    val sessionPhaseState = rememberUpdatedState(presentedState.phase)
    val environment = remember(
        revealLedger,
        frameClock,
        motionRuntime,
        sessionRevealBackend,
        motionSpec,
        rendererRegistry,
        theme,
        interactionHandler,
        resourceRenderers,
        resourceLifecycleState,
        state.sessionId,
        codeHighlighterFactory,
        codeHighlightCache,
        observer,
        geometryState,
        textSelectionConfig,
        textSelectionState,
    ) {
        MarkdownRenderEnvironment(
            revealLedger = revealLedger,
            frameClock = frameClock,
            motionRuntime = motionRuntime,
            revealBackend = sessionRevealBackend,
            motionSpec = motionSpec,
            sessionPhaseState = sessionPhaseState,
            rendererRegistry = rendererRegistry,
            theme = theme,
            interactionHandler = interactionHandler,
            resourceRenderers = resourceRenderers,
            resourceLifecycleState = resourceLifecycleState,
            sessionId = presentedState.sessionId,
            codeHighlighterFactory = codeHighlighterFactory,
            codeHighlightCache = codeHighlightCache,
            observer = observer,
            geometryState = geometryState,
            textSelectionConfig = textSelectionConfig,
            textSelectionState = textSelectionState,
        )
    }
    // The lookup is intentionally not snapshot state. A changed block is already invalidated by
    // its immutable payload; subscribing every stable historical block to a revision-wide map
    // would recompose the entire document tail-to-head.
    environment.updateBlockChanges(
        changes = blockChanges,
        defaultUpdate = if (presentedState.diff == null) {
            TextContentUpdate.Initial
        } else {
            TextContentUpdate.Unchanged
        },
    )
    val geometryCauses = remember(presentedState.documentRevision, presentedState.diff) {
        buildMap {
            presentedState.diff?.changes?.forEach { change ->
                when (change) {
                    is BlockChange.AppendedText -> put(
                        change.blockId,
                        GeometryMutationCause.TextGrowth,
                    )

                    is BlockChange.Inserted,
                    is BlockChange.Replaced,
                    is BlockChange.Removed,
                    -> put(change.blockId, GeometryMutationCause.StructureRewrite)

                    is BlockChange.Unchanged -> Unit
                }
            }
        }
    }
    val latestPresentationCallback = rememberUpdatedState(onPresentationEvent)
    val latestDocumentState = rememberUpdatedState(presentedState)
    val reportLayoutSize = remember {
        { size: IntSize ->
            val current = latestDocumentState.value
            latestPresentationCallback.value?.invoke(
                MarkdownPresentationEvent.LayoutSizeChanged(
                    sessionId = current.sessionId,
                    documentRevision = current.documentRevision,
                    size = size,
                ),
            )
            Unit
        }
    }

    val activeCodeBlockIds = presentationIndex.codeBlockIds
    SideEffect {
        textSelectionState.bindLedger(revealLedger)
        textSelectionState.synchronizeIncoming(state, presentedState)
        codeHighlightCache.synchronize(presentedState.sessionId, activeCodeBlockIds)
        environment.annotatedContentCache.retain(presentationIndex.blockIds)
        // A sleeping frame clock has a cached timestamp. Sample the monotonic source directly so
        // an append after a long idle period cannot begin in an already-completed state.
        revealLedger.apply(
            state = presentedState,
            nowMillis = timeSource.nowMillis(),
            motionSpec = motionSpec,
            motionDurationScale = motionRuntime.durationScale,
        )
        geometryState.synchronizeDocument(
            sessionId = presentedState.sessionId,
            documentRevision = presentedState.documentRevision,
            phase = presentedState.phase,
            presentationIndex = presentationIndex,
            causes = geometryCauses,
        )
        resourceLifecycleState.synchronize(presentedState, presentationIndex)
    }
    LaunchedEffect(textSelectionConfig.enabled, state.sessionId) {
        if (!textSelectionConfig.enabled) textSelectionState.clearSelection()
    }
    DisposableEffect(resourceLifecycleState) {
        val attachment = resourceLifecycleState.attach()
        onDispose { resourceLifecycleState.detach(attachment) }
    }
    LaunchedEffect(presentedState.sessionId, presentedState.documentRevision) {
        withFrameNanos { }
        latestPresentationCallback.value?.invoke(
            MarkdownPresentationEvent.DocumentPresented(
                sessionId = presentedState.sessionId,
                documentRevision = presentedState.documentRevision,
            ),
        )
    }

    val renderGroups = if (textSelectionConfig.enabled) {
        remember(
            presentedState.document,
            rendererRegistry,
            sessionRevealBackend,
        ) {
            buildSelectionRenderGroups(
                blocks = presentedState.document.blocks,
                rendererRegistry = rendererRegistry,
                revealBackend = sessionRevealBackend,
                selectionEnabled = true,
            )
        }
    } else {
        emptyList()
    }
    val documentSelectionCoordinates = remember { MarkdownSelectionDocumentCoordinates() }
    val documentModifier = if (textSelectionConfig.enabled) {
        modifier
            .onGloballyPositioned(documentSelectionCoordinates::update)
            .clearSelectionOnTapOutsideActiveRegion(
                selectionState = textSelectionState,
                documentCoordinates = documentSelectionCoordinates,
            )
    } else {
        modifier
    }

    AnchorPreservingLayout(
        state = geometryState,
        modifier = documentModifier.onSizeChanged(reportLayoutSize),
    ) {
        // Block IDs are intentionally stable across Reset. The session key is the disposal
        // boundary that prevents image, math, table, scroll, and highlight presentation state
        // from leaking when a host reuses this composable without an intermediate empty frame.
        key(presentedState.sessionId) {
            Column(verticalArrangement = Arrangement.spacedBy(theme.blockSpacing)) {
                if (!textSelectionConfig.enabled) {
                    presentedState.document.blocks.forEachIndexed { index, block ->
                        StableMarkdownBlock(
                            block = block,
                            modifier = Modifier,
                            textStyle = textStyle,
                            listItemPresentation = null,
                            listDepth = 0,
                            geometryDepth = 0,
                            topLevelOrder = index,
                            topLevelBlockId = block.id,
                            environment = environment,
                        )
                    }
                } else renderGroups.forEach { group ->
                    key(group.key) {
                        StableMarkdownSelectionGroup(
                            group = group,
                            textStyle = textStyle,
                            blockSpacing = theme.blockSpacing,
                            selectionState = textSelectionState,
                            environment = environment,
                        )
                    }
                }
            }
        }
    }
}

private class MarkdownSelectionDocumentCoordinates {
    var coordinates: LayoutCoordinates? = null
        private set

    fun update(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
    }
}

private fun Modifier.clearSelectionOnTapOutsideActiveRegion(
    selectionState: MarkdownTextSelectionState,
    documentCoordinates: MarkdownSelectionDocumentCoordinates,
): Modifier = pointerInput(selectionState, documentCoordinates) {
    awaitEachGesture {
        val down = awaitFirstDown(
            requireUnconsumed = false,
            pass = PointerEventPass.Initial,
        )
        val coordinates = documentCoordinates.coordinates
            ?.takeIf(LayoutCoordinates::isAttached)
            ?: return@awaitEachGesture
        val regionKey = selectionState.outsideActiveRegionKey(
            documentCoordinates = coordinates,
            position = down.position,
        ) ?: return@awaitEachGesture
        val pointerId = down.id
        val downPosition = down.position
        var isTap = true

        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { change -> change.pressed } > 1) isTap = false
            val change = event.changes.firstOrNull { candidate -> candidate.id == pointerId }
            if (change == null) {
                isTap = false
                break
            }
            if ((change.position - downPosition).getDistance() > viewConfiguration.touchSlop) {
                isTap = false
            }
            if (change.changedToUpIgnoreConsumed()) {
                if (isTap) {
                    // Let descendants handle the up event before clearing removes the active
                    // SelectionContainer and recomposes neighboring link or action nodes.
                    awaitPointerEvent(PointerEventPass.Final)
                    selectionState.clearSelectionIfRegionRemainsActive(regionKey)
                }
                break
            }
            if (!change.pressed) break
        }
    }
}

@Stable
internal class MarkdownRenderEnvironment(
    val revealLedger: RevealLedger,
    val frameClock: RevealFrameClock,
    val motionRuntime: MarkdownMotionRuntime,
    val revealBackend: TextRevealBackend,
    val motionSpec: MarkdownMotionSpec,
    val sessionPhaseState: State<StreamingSessionPhase>,
    val rendererRegistry: BlockRendererRegistry,
    val theme: MarkdownTheme,
    val interactionHandler: MarkdownInteractionHandler,
    val resourceRenderers: MarkdownResourceRenderers,
    val resourceLifecycleState: MarkdownResourceLifecycleState,
    val sessionId: String,
    val codeHighlighterFactory: CodeHighlighterFactory,
    val codeHighlightCache: CodeHighlightCache,
    val observer: TextRenderObserver?,
    val geometryState: MarkdownGeometryState,
    val textSelectionConfig: MarkdownTextSelectionConfig,
    val textSelectionState: MarkdownTextSelectionState,
) {
    val annotatedContentCache = MarkdownAnnotatedContentCache()
    private var blockChanges: Map<BlockId, BlockChange> = emptyMap()
    private var defaultBlockUpdate: TextContentUpdate = TextContentUpdate.Initial

    fun updateBlockChanges(
        changes: Map<BlockId, BlockChange>,
        defaultUpdate: TextContentUpdate,
    ) {
        blockChanges = changes
        defaultBlockUpdate = defaultUpdate
    }

    fun updateFor(blockId: BlockId): TextContentUpdate = when (val change = blockChanges[blockId]) {
        is BlockChange.Inserted -> TextContentUpdate.Initial
        is BlockChange.AppendedText -> TextContentUpdate.Append(change.appendedRange)
        is BlockChange.Replaced,
        is BlockChange.Removed,
        -> TextContentUpdate.Replace

        is BlockChange.Unchanged -> error("Unchanged blocks are not effective changes")
        null -> defaultBlockUpdate
    }
}

@Composable
private fun StableMarkdownBlock(
    block: MarkdownBlock,
    modifier: Modifier,
    textStyle: TextStyle,
    listItemPresentation: MarkdownListItemPresentation?,
    listDepth: Int,
    geometryDepth: Int,
    topLevelOrder: Int,
    topLevelBlockId: BlockId,
    environment: MarkdownRenderEnvironment,
) {
    key(block.id.value) {
        val update = environment.updateFor(block.id)
        val density = LocalDensity.current
        val geometryModifier = modifier.markdownBlockGeometry(
            state = environment.geometryState,
            block = block,
            orderIndex = topLevelOrder,
            topLevelBlockId = topLevelBlockId,
            depth = geometryDepth,
            defaultCause = block.defaultGeometryCause(update),
            structureTranslationThresholdPx = with(density) { 1.dp.toPx() },
        )
        val animatedModifier = geometryModifier.structureSettle(
            blockId = block.id,
            ledger = environment.revealLedger,
            frameClock = environment.frameClock,
            spec = environment.motionSpec.structureSettle,
            geometryState = environment.geometryState,
        )
        val presentation = remember(block, update) {
            MarkdownBlockPresentation(block = block, textUpdate = update)
        }
        val context = remember(
            presentation,
            animatedModifier,
            textStyle,
            listItemPresentation,
            listDepth,
            geometryDepth,
            topLevelOrder,
            topLevelBlockId,
            environment,
        ) {
            MarkdownBlockRenderContext(
                presentation = presentation,
                modifier = animatedModifier,
                revealLedger = environment.revealLedger,
                frameClock = environment.frameClock,
                motionRuntime = environment.motionRuntime,
                revealBackend = environment.revealBackend,
                motionSpec = environment.motionSpec,
                sessionPhaseState = environment.sessionPhaseState,
                textStyle = textStyle,
                theme = environment.theme,
                interactionHandler = environment.interactionHandler,
                resourceRenderers = environment.resourceRenderers,
                resourceLifecycleState = environment.resourceLifecycleState,
                sessionId = environment.sessionId,
                codeHighlighterFactory = environment.codeHighlighterFactory,
                codeHighlightCache = environment.codeHighlightCache,
                observer = environment.observer,
                geometryState = environment.geometryState,
                textSelectionState = environment.textSelectionState,
                listItemPresentation = listItemPresentation,
                listDepth = listDepth,
                geometryDepth = geometryDepth,
                topLevelOrder = topLevelOrder,
                topLevelBlockId = topLevelBlockId,
                environment = environment,
            )
        }
        val renderer: @Composable () -> Unit = {
            environment.rendererRegistry.rendererFor(block.type).invoke(context)
        }
        if (
            environment.textSelectionConfig.enabled &&
            block.mustDisableSelectionInsideParent(environment.rendererRegistry)
        ) {
            DisableSelection(content = renderer)
        } else {
            renderer()
        }
    }
}

@Composable
private fun StableMarkdownSelectionGroup(
    group: MarkdownSelectionRenderGroup,
    textStyle: TextStyle,
    blockSpacing: Dp,
    selectionState: MarkdownTextSelectionState,
    environment: MarkdownRenderEnvironment,
) {
    val groupContent: @Composable (Modifier) -> Unit = { groupModifier ->
        if (group.blocks.size == 1) {
            val indexedBlock = group.blocks.single()
            StableMarkdownBlock(
                block = indexedBlock.block,
                modifier = groupModifier,
                textStyle = textStyle,
                listItemPresentation = null,
                listDepth = 0,
                geometryDepth = 0,
                topLevelOrder = indexedBlock.index,
                topLevelBlockId = indexedBlock.block.id,
                environment = environment,
            )
        } else {
            Column(
                modifier = groupModifier,
                verticalArrangement = Arrangement.spacedBy(blockSpacing),
            ) {
                group.blocks.forEach { indexedBlock ->
                    StableMarkdownBlock(
                        block = indexedBlock.block,
                        modifier = Modifier,
                        textStyle = textStyle,
                        listItemPresentation = null,
                        listDepth = 0,
                        geometryDepth = 0,
                        topLevelOrder = indexedBlock.index,
                        topLevelBlockId = indexedBlock.block.id,
                        environment = environment,
                    )
                }
            }
        }
    }
    when (group.selectionMode) {
        MarkdownBlockSelectionMode.Excluded -> groupContent(Modifier)
        MarkdownBlockSelectionMode.AdjacentText,
        MarkdownBlockSelectionMode.IndependentText,
        -> MarkdownSelectionRegion(
            regionKey = group.key,
            blocks = group.blocks,
            selectionState = selectionState,
            selectedTextSeparator = if (
                group.selectionMode == MarkdownBlockSelectionMode.AdjacentText
            ) {
                "\n\n"
            } else {
                "\n"
            },
            content = groupContent,
        )
    }
}

@Immutable
internal data class IndexedMarkdownBlock(
    val index: Int,
    val block: MarkdownBlock,
)

@Immutable
internal data class MarkdownSelectionRenderGroup(
    val key: String,
    val selectionMode: MarkdownBlockSelectionMode,
    val blocks: PersistentList<IndexedMarkdownBlock>,
)

internal fun buildSelectionRenderGroups(
    blocks: List<MarkdownBlock>,
    rendererRegistry: BlockRendererRegistry,
    revealBackend: TextRevealBackend,
    selectionEnabled: Boolean,
): List<MarkdownSelectionRenderGroup> {
    val groups = ArrayList<MarkdownSelectionRenderGroup>(blocks.size)
    var index = 0
    while (index < blocks.size) {
        val block = blocks[index]
        val mode = block.effectiveSelectionMode(
            rendererRegistry = rendererRegistry,
            revealBackend = revealBackend,
            enabled = selectionEnabled,
        )
        if (mode != MarkdownBlockSelectionMode.AdjacentText) {
            groups += MarkdownSelectionRenderGroup(
                key = "${mode.name}:${block.id.value}",
                selectionMode = mode,
                blocks = listOf(IndexedMarkdownBlock(index, block)).toPersistentList(),
            )
            index += 1
            continue
        }

        val start = index
        val adjacent = mutableListOf<IndexedMarkdownBlock>()
        while (index < blocks.size) {
            val candidate = blocks[index]
            if (
                candidate.effectiveSelectionMode(
                    rendererRegistry,
                    revealBackend,
                    selectionEnabled,
                ) != MarkdownBlockSelectionMode.AdjacentText
            ) {
                break
            }
            adjacent += IndexedMarkdownBlock(index, candidate)
            index += 1
        }
        groups += MarkdownSelectionRenderGroup(
            key = "AdjacentText:${blocks[start].id.value}",
            selectionMode = MarkdownBlockSelectionMode.AdjacentText,
            blocks = adjacent.toPersistentList(),
        )
    }
    return groups
}

private fun MarkdownBlock.effectiveSelectionMode(
    rendererRegistry: BlockRendererRegistry,
    revealBackend: TextRevealBackend,
    enabled: Boolean,
): MarkdownBlockSelectionMode {
    if (!enabled) return MarkdownBlockSelectionMode.Excluded
    val declared = rendererRegistry.selectionModeFor(type)
    if (declared == MarkdownBlockSelectionMode.Excluded) return declared
    if (this is InlineTextBlock && content.nodes.any { it.embeddedContent != null }) {
        return MarkdownBlockSelectionMode.Excluded
    }
    val requiresRevealBackend = type == MarkdownBlockType.Paragraph ||
        type == MarkdownBlockType.Heading ||
        type == MarkdownBlockType.List ||
        type == MarkdownBlockType.BlockQuote ||
        type == MarkdownBlockType.CodeBlock ||
        type == MarkdownBlockType.Unsupported
    return if (
        requiresRevealBackend &&
        revealBackend.textSelectionCapability != TextSelectionCapability.ComposeNative
    ) {
        MarkdownBlockSelectionMode.Excluded
    } else {
        declared
    }
}

private fun MarkdownBlock.mustDisableSelectionInsideParent(
    rendererRegistry: BlockRendererRegistry,
): Boolean = when {
    this is InlineTextBlock && content.nodes.any { it.embeddedContent != null } -> true
    type == MarkdownBlockType.ListItem -> false
    type == MarkdownBlockType.Table ||
        type == MarkdownBlockType.TableRow ||
        type == MarkdownBlockType.TableCell ||
        type == MarkdownBlockType.Image ||
        type == MarkdownBlockType.Math ||
        type == MarkdownBlockType.ThematicBreak -> true

    else -> rendererRegistry.selectionModeFor(type) == MarkdownBlockSelectionMode.Excluded
}

private fun Modifier.structureSettle(
    blockId: BlockId,
    ledger: RevealLedger,
    frameClock: RevealFrameClock,
    spec: StructureSettleMotionSpec,
    geometryState: MarkdownGeometryState,
): Modifier = drawWithCache {
    val paint = Paint()
    val layerBounds = Rect(0f, 0f, size.width, size.height)
    val configuredOffsetPx = spec.initialOffset.toPx()
    onDrawWithContent {
        val progress = ledger.structureProgressAt(blockId, frameClock.nowMillis)
        if (progress >= 1f) {
            drawContent()
        } else {
            val alpha = spec.initialAlpha + (1f - spec.initialAlpha) * progress
            paint.alpha = alpha
            drawContext.canvas.save()
            val offsetPx = if (geometryState.shouldSuppressStructureTranslation(blockId)) {
                0f
            } else {
                configuredOffsetPx
            }
            drawContext.canvas.translate(0f, offsetPx * (1f - progress))
            drawContext.canvas.saveLayer(layerBounds, paint)
            try {
                drawContent()
            } finally {
                drawContext.canvas.restore()
                drawContext.canvas.restore()
            }
        }
    }
}

private fun MarkdownBlock.defaultGeometryCause(update: TextContentUpdate): GeometryMutationCause =
    when {
        type == MarkdownBlockType.Table -> GeometryMutationCause.TableMetrics
        update is TextContentUpdate.Append -> GeometryMutationCause.TextGrowth
        update is TextContentUpdate.Replace -> GeometryMutationCause.StructureRewrite
        else -> GeometryMutationCause.EnvironmentChange
    }

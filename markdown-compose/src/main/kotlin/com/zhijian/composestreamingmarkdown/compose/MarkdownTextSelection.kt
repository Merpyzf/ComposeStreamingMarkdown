package com.zhijian.composestreamingmarkdown.compose

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.Selection
import android.text.Spannable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.TextView
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.SelectionState as FoundationSelectionState
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.viewinterop.AndroidView
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.MarkdownDocumentState
import com.zhijian.composestreamingmarkdown.core.MarkdownPlainTextSerializer
import com.zhijian.composestreamingmarkdown.core.MotionPlan
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import com.zhijian.composestreamingmarkdown.core.depthFirst
import kotlinx.coroutines.flow.distinctUntilChanged

/** Enables or disables native text selection for a streaming Markdown presentation. */
@Immutable
data class MarkdownTextSelectionConfig(
    val enabled: Boolean = true,
)

/** Immutable semantic and source snapshot captured from one presented document revision. */
@Immutable
data class MarkdownSelectionSnapshot(
    val sessionId: String,
    val documentRevision: Long,
    val phase: StreamingSessionPhase,
    val plainText: String,
    val markdownSource: String,
)

/** Payload emitted when the user asks the host to select beyond the current live region. */
@Immutable
data class MarkdownSelectMoreTextRequest(
    val selectedText: String,
    val snapshot: MarkdownSelectionSnapshot,
)

/** Initial selection applied when a host opens [MarkdownFullTextSelectionContent]. */
enum class MarkdownInitialSelection {
    None,
    FirstParagraph,
    All,
}

/**
 * Owns document-level selection continuity independently from individual Compose selection areas.
 *
 * A state instance is intended for one [StreamingMarkdownDocument]. It keeps one frozen presented
 * revision and one implicit latest incoming revision; it never pauses transport or parsing.
 */
@Stable
class MarkdownTextSelectionState internal constructor() {
    private var selectionActive by mutableStateOf(false)
    private var frozenState by mutableStateOf<MarkdownDocumentState?>(null)
    private var frozenSnapshot by mutableStateOf<MarkdownSelectionSnapshot?>(null)
    private var selectMoreCallback by
        mutableStateOf<((MarkdownSelectMoreTextRequest) -> Unit)?>(null)
    private var noMotionRevision by mutableStateOf<PresentationRevision?>(null)
    private var pendingActivation by mutableStateOf<PendingSelectionActivation?>(null)
    private val regionStates = LinkedHashMap<String, FoundationSelectionState>()
    private val selectedTextByRegion = LinkedHashMap<String, String>()
    private val blocksByRegion = LinkedHashMap<String, List<IndexedMarkdownBlock>>()
    private val coordinatesByRegion = LinkedHashMap<String, LayoutCoordinates>()
    private var activeRegionKey: String? = null
    private var latestState: MarkdownDocumentState? = null
    private var latestPresentedState: MarkdownDocumentState? = null
    private var revealLedger: RevealLedger? = null

    val isSelectionActive: Boolean
        get() = selectionActive

    val frozenDocumentRevision: Long?
        get() = frozenState?.documentRevision

    fun clearSelection() {
        regionStates.values.toList().forEach(FoundationSelectionState::clear)
        finishSelection()
    }

    internal val hasSelectMoreTextAction: Boolean
        get() = selectMoreCallback != null

    internal fun updateCallback(callback: ((MarkdownSelectMoreTextRequest) -> Unit)?) {
        selectMoreCallback = callback
    }

    internal fun bindLedger(ledger: RevealLedger) {
        revealLedger = ledger
    }

    internal fun synchronizeIncoming(
        state: MarkdownDocumentState,
        presentedState: MarkdownDocumentState = state,
    ) {
        val previousSession = latestState?.sessionId
        latestState = state
        latestPresentedState = presentedState
        if (previousSession != null && previousSession != state.sessionId) {
            regionStates.values.toList().forEach(FoundationSelectionState::clear)
            selectedTextByRegion.clear()
            coordinatesByRegion.clear()
            activeRegionKey = null
            selectionActive = false
            frozenState = null
            frozenSnapshot = null
            noMotionRevision = null
            pendingActivation = null
        }
    }

    internal fun stateForPresentation(incoming: MarkdownDocumentState): MarkdownDocumentState {
        val frozen = frozenState
        if (frozen != null && frozen.sessionId == incoming.sessionId) return frozen
        return if (
            noMotionRevision == PresentationRevision(incoming.sessionId, incoming.documentRevision)
        ) {
            incoming.copy(
                diff = null,
                motionPlan = MotionPlan.empty(incoming.documentRevision),
            )
        } else {
            incoming
        }
    }

    internal fun suppressesTransientMotion(
        sessionId: String,
        documentRevision: Long,
    ): Boolean = noMotionRevision == PresentationRevision(sessionId, documentRevision)

    internal fun registerRegion(
        regionKey: String,
        state: FoundationSelectionState,
    ): () -> Unit {
        regionStates[regionKey] = state
        return {
            if (regionStates[regionKey] === state) regionStates.remove(regionKey)
            blocksByRegion.remove(regionKey)
            coordinatesByRegion.remove(regionKey)
            selectedTextByRegion.remove(regionKey)
            if (activeRegionKey == regionKey) {
                activeRegionKey = null
            }
            if (pendingActivation?.regionKey == regionKey) pendingActivation = null
            if (
                selectionActive &&
                activeRegionKey == null &&
                pendingActivation == null &&
                selectedTextByRegion.isEmpty()
            ) {
                finishSelection()
            }
        }
    }

    internal fun updateRegionBlocks(
        regionKey: String,
        blocks: List<IndexedMarkdownBlock>,
    ) {
        blocksByRegion[regionKey] = blocks
    }

    internal fun updateRegionCoordinates(
        regionKey: String,
        coordinates: LayoutCoordinates,
    ) {
        coordinatesByRegion[regionKey] = coordinates
    }

    internal fun onRegionSelectionChanged(
        regionKey: String,
        selectedText: String,
    ) {
        if (selectedText.isNotEmpty()) {
            if (!selectionActive) {
                val presentedState = latestPresentedState ?: latestState ?: return
                frozenState = presentedState
                frozenSnapshot = presentedState.toSelectionSnapshot()
                noMotionRevision = null
                selectionActive = true
            }
            activeRegionKey = regionKey
            pendingActivation = null
            selectedTextByRegion[regionKey] = selectedText
            revealLedger?.settle(revealBlockIdsForRegion(regionKey))
            regionStates.forEach { (key, state) ->
                if (key != regionKey && selectedTextByRegion.remove(key) != null) state.clear()
            }
        } else {
            selectedTextByRegion.remove(regionKey)
            if (activeRegionKey == regionKey) activeRegionKey = null
            if (selectedTextByRegion.isEmpty() && pendingActivation == null) finishSelection()
        }
    }

    internal fun requestRegionActivation(
        regionKey: String,
        position: Offset,
    ) {
        if (selectionActive && activeRegionKey == regionKey) return
        pendingActivation = PendingSelectionActivation(regionKey, position)
        if (!selectionActive) return

        val previousActiveRegionKey = activeRegionKey
        activeRegionKey = null
        previousActiveRegionKey?.let { previousRegionKey ->
            selectedTextByRegion.remove(previousRegionKey)
            regionStates[previousRegionKey]?.clear()
        }
    }

    internal fun activationPosition(regionKey: String): Offset? =
        pendingActivation?.takeIf { it.regionKey == regionKey }?.position

    internal fun shouldInstallRegion(regionKey: String): Boolean =
        pendingActivation?.regionKey == regionKey ||
            selectionActive && activeRegionKey == regionKey

    internal fun completeRegionActivation(
        regionKey: String,
        selectedText: String,
    ) {
        if (pendingActivation?.regionKey != regionKey) return
        if (selectedText.isNotEmpty()) {
            onRegionSelectionChanged(regionKey, selectedText)
        } else {
            pendingActivation = null
            if (selectedTextByRegion.isEmpty()) finishSelection()
        }
    }

    internal fun outsideActiveRegionKey(
        documentCoordinates: LayoutCoordinates,
        position: Offset,
    ): String? {
        val regionKey = activeRegionKey ?: return null
        val regionCoordinates = coordinatesByRegion[regionKey]
            ?.takeIf(LayoutCoordinates::isAttached)
            ?: return null
        if (!documentCoordinates.isAttached) return null
        val localPosition = regionCoordinates.localPositionOf(documentCoordinates, position)
        val size = regionCoordinates.size
        return regionKey.takeUnless {
            localPosition.x in 0f..size.width.toFloat() &&
                localPosition.y in 0f..size.height.toFloat()
        }
    }

    internal fun clearSelectionIfRegionRemainsActive(regionKey: String) {
        if (
            selectionActive &&
            activeRegionKey == regionKey &&
            pendingActivation == null
        ) {
            clearSelection()
        }
    }

    internal fun selectAllInActiveRegion() {
        activeRegionKey?.let { regionKey -> regionStates[regionKey]?.selectAll() }
    }

    private fun revealBlockIdsForRegion(regionKey: String): Set<BlockId> {
        val regionRoots = blocksByRegion[regionKey].orEmpty()
            .asSequence()
            .map { indexed -> indexed.block.id }
            .toSet()
        if (regionRoots.isEmpty()) return emptySet()
        val presented = frozenState ?: latestPresentedState ?: return emptySet()
        return presented.document.blocks
            .asSequence()
            .filter { block -> block.id in regionRoots }
            .flatMap { block -> block.depthFirst() }
            .map { block -> block.id }
            .toSet()
    }

    internal fun requestSelectMore(regionKey: String) {
        val callback = selectMoreCallback ?: return
        val snapshot = frozenSnapshot ?: return
        val selectedText = selectedTextByRegion[regionKey].orEmpty()
        if (selectedText.isEmpty()) return
        callback(MarkdownSelectMoreTextRequest(selectedText, snapshot))
    }

    private fun finishSelection() {
        if (!selectionActive && frozenState == null) return
        val latest = latestState
        if (latest != null) {
            noMotionRevision = PresentationRevision(latest.sessionId, latest.documentRevision)
        }
        // Hidden revisions must become fully visible in one presentation. Clearing also prevents
        // adaptive-quality entries for removed blocks from surviving the frozen revision.
        revealLedger?.clear()
        selectedTextByRegion.clear()
        activeRegionKey = null
        selectionActive = false
        frozenState = null
        frozenSnapshot = null
        pendingActivation = null
    }

    private data class PresentationRevision(
        val sessionId: String,
        val documentRevision: Long,
    )

    private data class PendingSelectionActivation(
        val regionKey: String,
        val position: Offset,
    )
}

/**
 * Remembers selection continuity and an optional host callback for selecting a fixed full snapshot.
 */
@Composable
fun rememberMarkdownTextSelectionState(
    onSelectMoreText: ((MarkdownSelectMoreTextRequest) -> Unit)? = null,
): MarkdownTextSelectionState {
    val state = remember { MarkdownTextSelectionState() }
    SideEffect { state.updateCallback(onSelectMoreText) }
    return state
}

/**
 * Reusable host content for a BottomSheet, Dialog or screen that selects one fixed revision.
 */
@Composable
fun MarkdownFullTextSelectionContent(
    snapshot: MarkdownSelectionSnapshot,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = TextStyle.Default,
    initialSelection: MarkdownInitialSelection = MarkdownInitialSelection.FirstParagraph,
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    AndroidView(
        factory = { context -> MarkdownFullSelectionTextView(context) },
        modifier = modifier,
        update = { view ->
            view.bind(
                snapshot = snapshot,
                initialSelection = initialSelection,
                textStyle = textStyle,
                density = density,
                layoutDirection = layoutDirection,
            )
        },
    )
}

@Composable
internal fun MarkdownSelectionRegion(
    regionKey: String,
    blocks: List<IndexedMarkdownBlock>,
    selectionState: MarkdownTextSelectionState,
    selectedTextSeparator: String,
    modifier: Modifier = Modifier,
    content: @Composable (Modifier) -> Unit,
) {
    val foundationState = rememberSelectionState()
    val hitTestRegistry = remember(regionKey) { MarkdownSelectionHitTestRegistry() }
    val selectMoreLabel = stringResource(R.string.markdown_select_more_text_action)
    val regionModifier = if (selectionState.hasSelectMoreTextAction) {
        modifier.appendTextContextMenuComponents {
            separator()
            item(
                key = MarkdownSelectMoreMenuKey,
                label = selectMoreLabel,
            ) {
                selectionState.requestSelectMore(regionKey)
                close()
            }
        }
    } else {
        modifier
    }

    DisposableEffect(selectionState, regionKey, foundationState) {
        val unregister = selectionState.registerRegion(regionKey, foundationState)
        onDispose(unregister)
    }
    SideEffect { selectionState.updateRegionBlocks(regionKey, blocks) }
    LaunchedEffect(selectionState, regionKey, foundationState, selectedTextSeparator) {
        snapshotFlow { foundationState.selectedTexts.map { selected -> selected.text } }
            .distinctUntilChanged()
            .collect { selectedTexts ->
                val selectedText = selectedTexts
                    .filter(String::isNotEmpty)
                    .joinToString(selectedTextSeparator)
                selectionState.onRegionSelectionChanged(
                    regionKey = regionKey,
                    selectedText = selectedText,
                )
            }
    }

    val activationPosition = selectionState.activationPosition(regionKey)
    val installSelectionContainer = selectionState.shouldInstallRegion(regionKey)
    if (!installSelectionContainer) {
        content(
            modifier.activateSelectionOnLongPress { position ->
                selectionState.requestRegionActivation(regionKey, position)
            },
        )
        return
    }

    LaunchedEffect(foundationState, hitTestRegistry, regionKey, activationPosition) {
        val position = activationPosition ?: return@LaunchedEffect
        withFrameNanos { }
        val range = hitTestRegistry.wordRangeAt(position)
        if (range == null) {
            selectionState.completeRegionActivation(regionKey, selectedText = "")
            return@LaunchedEffect
        }
        foundationState.select(range)
        withFrameNanos { }
        val selectedText = foundationState.selectedTexts
            .map { selected -> selected.text }
            .filter(String::isNotEmpty)
            .joinToString(selectedTextSeparator)
        selectionState.completeRegionActivation(regionKey, selectedText)
    }

    SelectionContainer(
        state = foundationState,
        modifier = regionModifier,
    ) {
        CompositionLocalProvider(LocalMarkdownSelectionHitTestRegistry provides hitTestRegistry) {
            content(
                Modifier.onGloballyPositioned { coordinates ->
                    hitTestRegistry.updateRegionCoordinates(coordinates)
                    selectionState.updateRegionCoordinates(regionKey, coordinates)
                },
            )
        }
    }
}

private fun Modifier.activateSelectionOnLongPress(
    onLongPress: (Offset) -> Unit,
): Modifier = pointerInput(onLongPress) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
        longPress.consume()
        onLongPress(longPress.position)
    }
}

/** Pauses passive following when native text selection starts and leaves it paused when cleared. */
@Composable
fun StreamingTextSelectionFollowEffect(
    selectionState: MarkdownTextSelectionState,
    controller: StreamingFollowController,
) {
    LaunchedEffect(selectionState, controller) {
        snapshotFlow { selectionState.isSelectionActive }
            .distinctUntilChanged()
            .collect { isActive ->
                if (isActive) controller.onTextSelectionStart()
            }
    }
}

internal val LocalMarkdownSelectionHitTestRegistry =
    staticCompositionLocalOf<MarkdownSelectionHitTestRegistry?> { null }

internal class MarkdownSelectionHitTestRegistry {
    private var regionCoordinates: LayoutCoordinates? = null
    private val entries = LinkedHashMap<BlockId, Entry>()

    fun updateRegionCoordinates(coordinates: LayoutCoordinates) {
        regionCoordinates = coordinates
    }

    fun updateTextCoordinates(
        blockId: BlockId,
        coordinates: LayoutCoordinates,
    ) {
        entries.getOrPut(blockId, ::Entry).coordinates = coordinates
    }

    fun updateTextLayout(
        blockId: BlockId,
        layout: TextLayoutResult,
    ) {
        entries.getOrPut(blockId, ::Entry).layout = layout
    }

    fun remove(blockId: BlockId) {
        entries.remove(blockId)
    }

    fun wordRangeAt(position: Offset): TextRange? {
        val region = regionCoordinates?.takeIf(LayoutCoordinates::isAttached) ?: return null
        val measured = entries.values.mapNotNull { entry ->
            val coordinates = entry.coordinates?.takeIf(LayoutCoordinates::isAttached)
                ?: return@mapNotNull null
            val layout = entry.layout ?: return@mapNotNull null
            val origin = region.localPositionOf(coordinates, Offset.Zero)
            MeasuredEntry(coordinates, layout, origin)
        }.sortedWith(compareBy<MeasuredEntry>({ it.origin.y }, { it.origin.x }))

        var globalOffset = 0
        measured.forEach { entry ->
            val local = entry.coordinates.localPositionOf(region, position)
            val size = entry.coordinates.size
            if (local.x in 0f..size.width.toFloat() && local.y in 0f..size.height.toFloat()) {
                val textLength = entry.layout.layoutInput.text.length
                if (textLength == 0) return null
                val localOffset = entry.layout.getOffsetForPosition(local)
                    .coerceIn(0, textLength - 1)
                val word = entry.layout.getWordBoundary(localOffset)
                val start = word.min.coerceIn(0, textLength)
                val end = word.max.coerceIn(start, textLength)
                return if (start < end) {
                    TextRange(globalOffset + start, globalOffset + end)
                } else {
                    TextRange(globalOffset + localOffset, globalOffset + localOffset + 1)
                }
            }
            globalOffset += entry.layout.layoutInput.text.length
        }
        return null
    }

    private class Entry {
        var coordinates: LayoutCoordinates? = null
        var layout: TextLayoutResult? = null
    }

    private data class MeasuredEntry(
        val coordinates: LayoutCoordinates,
        val layout: TextLayoutResult,
        val origin: Offset,
    )
}

private fun MarkdownDocumentState.toSelectionSnapshot(): MarkdownSelectionSnapshot =
    MarkdownSelectionSnapshot(
        sessionId = sessionId,
        documentRevision = documentRevision,
        phase = phase,
        plainText = MarkdownPlainTextSerializer.serialize(document),
        markdownSource = source,
    )

private data object MarkdownSelectMoreMenuKey

/** Uniform full-document backend selected after the Compose implementation missed the 50K gate. */
private class MarkdownFullSelectionTextView(context: Context) : TextView(context) {
    private val defaultTextSizePx = textSize
    private val defaultTextColors = textColors
    private val defaultTypeface = typeface
    private val defaultLineSpacingExtra = lineSpacingExtra
    private val defaultLineSpacingMultiplier = lineSpacingMultiplier
    private var boundKey: FullSelectionBindingKey? = null

    init {
        setTextIsSelectable(true)
        setPadding(0, 0, 0, 0)
        includeFontPadding = false
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        configureParagraphLayout()
    }

    @SuppressLint("WrongConstant") // TextView accepts these legacy Layout constants on API 23-28.
    private fun configureParagraphLayout() {
        if (Build.VERSION.SDK_INT < 23) return
        breakStrategy = Layout.BREAK_STRATEGY_HIGH_QUALITY
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
    }

    fun bind(
        snapshot: MarkdownSelectionSnapshot,
        initialSelection: MarkdownInitialSelection,
        textStyle: TextStyle,
        density: androidx.compose.ui.unit.Density,
        layoutDirection: LayoutDirection,
    ) {
        applyTextStyle(textStyle, density)
        this.layoutDirection = when (layoutDirection) {
            LayoutDirection.Ltr -> View.LAYOUT_DIRECTION_LTR
            LayoutDirection.Rtl -> View.LAYOUT_DIRECTION_RTL
        }
        val nextKey = FullSelectionBindingKey(
            sessionId = snapshot.sessionId,
            documentRevision = snapshot.documentRevision,
            initialSelection = initialSelection,
        )
        if (boundKey == nextKey && text.toString() == snapshot.plainText) return
        boundKey = nextKey
        text = snapshot.plainText
        post {
            if (boundKey != nextKey || snapshot.plainText.isEmpty()) return@post
            when (initialSelection) {
                MarkdownInitialSelection.None -> Unit
                MarkdownInitialSelection.All -> selectRange(0, snapshot.plainText.length)
                MarkdownInitialSelection.FirstParagraph -> {
                    val paragraphEnd = snapshot.plainText.indexOf("\n\n")
                        .let { separator ->
                            if (separator < 0) snapshot.plainText.length else separator
                        }
                    if (paragraphEnd > 0) selectRange(0, paragraphEnd)
                }
            }
        }
    }

    private fun selectRange(start: Int, endExclusive: Int) {
        val selectable = text as? Spannable ?: return
        Selection.setSelection(selectable, start, endExclusive)
        requestFocus()
    }

    private fun applyTextStyle(
        style: TextStyle,
        density: androidx.compose.ui.unit.Density,
    ) {
        val fontSizePx = if (style.fontSize.isSpecified) {
            with(density) { style.fontSize.toPx() }
        } else {
            defaultTextSizePx
        }
        setTextSize(TypedValue.COMPLEX_UNIT_PX, fontSizePx)
        if (style.color != Color.Unspecified) {
            setTextColor(style.color.toArgb())
        } else {
            setTextColor(defaultTextColors)
        }
        typeface = createTypeface(style.fontWeight, style.fontStyle)
        val lineHeightPx = if (style.lineHeight.isSpecified) {
            with(density) { style.lineHeight.toPx() }
        } else {
            null
        }
        if (lineHeightPx == null) {
            setLineSpacing(defaultLineSpacingExtra, defaultLineSpacingMultiplier)
        } else {
            val naturalLineHeight = paint.fontMetricsInt.run { bottom - top }.toFloat()
            setLineSpacing((lineHeightPx - naturalLineHeight).coerceAtLeast(0f), 1f)
        }
        gravity = when (style.textAlign) {
            TextAlign.Center -> Gravity.CENTER_HORIZONTAL
            TextAlign.End, TextAlign.Right -> Gravity.END
            else -> Gravity.START
        } or Gravity.TOP
    }

    private fun createTypeface(weight: FontWeight?, style: FontStyle?): Typeface {
        val resolvedWeight = weight ?: FontWeight.Normal
        val italic = style == FontStyle.Italic
        return if (Build.VERSION.SDK_INT >= 28) {
            Typeface.create(defaultTypeface, resolvedWeight.weight, italic)
        } else {
            val legacyStyle = when {
                resolvedWeight >= FontWeight.SemiBold && italic -> Typeface.BOLD_ITALIC
                resolvedWeight >= FontWeight.SemiBold -> Typeface.BOLD
                italic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            Typeface.create(defaultTypeface, legacyStyle)
        }
    }

    private data class FullSelectionBindingKey(
        val sessionId: String,
        val documentRevision: Long,
        val initialSelection: MarkdownInitialSelection,
    )
}

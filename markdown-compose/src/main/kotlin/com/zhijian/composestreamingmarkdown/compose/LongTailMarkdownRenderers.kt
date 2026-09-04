package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.foundation.background
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.zhijian.composestreamingmarkdown.core.ImageBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownTableAlignment
import com.zhijian.composestreamingmarkdown.core.MathBlock
import com.zhijian.composestreamingmarkdown.core.TableBlock
import com.zhijian.composestreamingmarkdown.core.TableCellBlock
import com.zhijian.composestreamingmarkdown.core.TableRowBlock
import kotlin.math.roundToInt
import kotlin.math.max
import kotlin.math.min

internal val DefaultTableRenderer: MarkdownBlockRenderer = { context ->
    val table = context.block as TableBlock
    if (table.cellCount > DEFAULT_RENDERED_TABLE_CELL_LIMIT) {
        BasicText(
            text = table.sourceMarkdown,
            modifier = context.modifier.fillMaxWidth(),
            style = context.textStyle,
        )
    } else {
        val requestedRowMaterializationStrategy = LocalTableRowMaterializationStrategy.current
        val sessionStrategyResolver = LocalTableRowMaterializationSessionStrategyResolver.current
        val rowMaterializationStrategy = remember(
            context.sessionId,
            sessionStrategyResolver,
            requestedRowMaterializationStrategy,
        ) {
            sessionStrategyResolver.resolve(
                sessionId = context.sessionId,
                requested = requestedRowMaterializationStrategy,
            )
        }
        val rowMaterializationTelemetry = LocalTableRowMaterializationTelemetry.current
        SideEffect {
            rowMaterializationTelemetry?.recordDecision(
                requested = requestedRowMaterializationStrategy,
                effective = rowMaterializationStrategy,
            )
        }
        val rowWindowState = rememberTableVisibleRowWindowState(
            geometryState = context.geometryState,
            tableId = table.id,
            strategy = rowMaterializationStrategy,
            telemetry = rowMaterializationTelemetry,
        )
        Column(
            modifier = context.modifier
                .fillMaxWidth()
                .streamingHeightEnvelope(context.sessionId, table.id, context.sessionPhase),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MarkdownBlockAction(
                label = "复制",
                accessibilityLabel = "复制表格",
                theme = context.theme,
                textStyle = context.textStyle,
                modifier = Modifier
                    .align(Alignment.End)
                    .padding(end = context.theme.blockActionOuterSpacing),
                onClick = {
                    context.interactionHandler.onTableCopyRequested(
                        table.id,
                        MarkdownTableCopyPayload(
                            markdown = table.sourceMarkdown,
                            tsv = table.rows.joinToString("\n") { row ->
                                row.cells.joinToString("\t") { it.semanticText }
                            },
                        ),
                    )
                },
            )
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics {
                        collectionInfo = CollectionInfo(
                            rowCount = table.rows.size,
                            columnCount = table.columnCount,
                        )
                    },
            ) {
                val density = LocalDensity.current
                val textMeasurer = rememberTextMeasurer()
                val viewportWidth = constraints.maxWidth
                val layoutState = remember(
                    context.sessionId,
                    table.id,
                    context.textStyle,
                    context.theme,
                    context.interactionHandler,
                    viewportWidth,
                    density,
                    textMeasurer,
                ) {
                    StreamingTableLayoutState()
                }
                val layout = layoutState.resolve(
                    table = table,
                    phase = context.sessionPhase,
                    viewportWidthPx = viewportWidth,
                    density = density,
                    theme = context.theme,
                    textStyle = context.textStyle,
                    textMeasurer = textMeasurer,
                    annotatedContent = { cell -> context.annotatedContent(cell) },
                    telemetry = rowMaterializationTelemetry,
                    measurementStrategy = when (rowMaterializationStrategy) {
                        TableRowMaterializationStrategy.AllRows ->
                            TableCellMeasurementStrategy.IndividualReference

                        TableRowMaterializationStrategy.VisibleRows ->
                            if (rowMaterializationTelemetry == null) {
                                TableCellMeasurementStrategy.BatchedExact
                            } else {
                                TableCellMeasurementStrategy.BatchedExactVerifyAll
                            }
                    },
                )
                if (layout.didChangeWidths) {
                    SideEffect {
                        context.geometryState.expectMutation(
                            table.id,
                            GeometryMutationCause.TableMetrics,
                        )
                    }
                }
                val widthsPx = layout.widthsPx
                val materializedRows = rowWindowState.materializedWindow(layout.axisMetrics)
                val totalWidthPx = widthsPx.sum()
                val horizontalState = rememberGeometryLazyListState(
                    geometryState = context.geometryState,
                    sessionId = context.sessionId,
                    blockId = table.id,
                    itemCount = table.columnCount,
                )
                LazyRow(
                    state = horizontalState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .tableVisibleRowBounds(rowWindowState)
                        .semantics { isTraversalGroup = true },
                    userScrollEnabled = totalWidthPx > viewportWidth,
                ) {
                    items(
                        count = widthsPx.size,
                        key = { columnIndex -> "${table.id.value}:column:$columnIndex" },
                        contentType = { "markdown-table-column" },
                    ) { columnIndex ->
                        MarkdownTableColumn(
                            context = context,
                            table = table,
                            layout = layout,
                            materializedRows = materializedRows,
                            columnIndex = columnIndex,
                            telemetry = rowMaterializationTelemetry,
                            suppressHorizontalOnlyGeometry =
                                rowMaterializationStrategy ==
                                    TableRowMaterializationStrategy.VisibleRows,
                        )
                    }
                }
            }
        }
    }
}

internal val DefaultTableRowRenderer: MarkdownBlockRenderer = { context ->
    val row = context.block as TableRowBlock
    Row(modifier = context.modifier.fillMaxWidth()) {
        row.cells.forEach { cell ->
            context.RenderChild(cell, Modifier.weight(1f))
        }
    }
}

internal val DefaultTableCellRenderer: MarkdownBlockRenderer = { context ->
    val cell = context.block as TableCellBlock
    RenderInlineTextBlock(context, cell.content, context.textStyle)
}

internal val DefaultImageRenderer: MarkdownBlockRenderer = { context ->
    val block = context.block as ImageBlock
    val resources = context.resourceRenderers
    val allowed = resources.imagePolicy.allows(block.image.destination)
    val loader = resources.imageLoader
    if (!allowed || loader == null) {
        ImageFallbackContent(
            altText = block.image.altText,
            destination = block.image.destination,
            modifier = context.modifier
                .fillMaxWidth()
                .revealBlockEnterAlpha(block.id, context.revealLedger, context.frameClock),
            textStyle = context.textStyle,
        )
    } else {
        BoxWithConstraints(
            modifier = context.modifier
                .fillMaxWidth()
                .streamingHeightEnvelope(context.sessionId, block.id, context.sessionPhase)
                .revealBlockEnterAlpha(block.id, context.revealLedger, context.frameClock),
        ) {
            val density = LocalDensity.current
            val maxWidthPx = constraints.maxWidth
            val maxHeightPx = with(density) { context.theme.imageMaxHeight.roundToPx() }
            var loadState by remember(context.sessionId, block.id, block.contentVersion) {
                mutableStateOf<MarkdownImageLoadState>(MarkdownImageLoadState.Loading)
            }
            var pendingSuccess by remember(context.sessionId, block.id, block.contentVersion) {
                mutableStateOf<MarkdownImageLoadState.Success?>(null)
            }
            var deferredPresentationState by remember(context.sessionId, block.id, block.contentVersion) {
                mutableStateOf<MarkdownImageLoadState?>(null)
            }
            var hasCommittedSuccess by remember(context.sessionId, block.id, block.contentVersion) {
                mutableStateOf(false)
            }
            var retry by remember(context.sessionId, block.id, block.contentVersion) {
                mutableStateOf(0)
            }
            val stableRatio = (resources.imageGeometryPolicy as?
                MarkdownImageGeometryPolicy.StableFrame)?.aspectRatio
            var committedAspectRatio by remember(
                context.sessionId,
                block.id,
                block.contentVersion,
                stableRatio,
            ) {
                mutableStateOf(stableRatio ?: DefaultImagePlaceholderRatio)
            }
            val initialTargetHeightPx = min(
                (maxWidthPx / committedAspectRatio).roundToInt().coerceAtLeast(1),
                maxHeightPx.coerceAtLeast(1),
            )
            var requestedTargetHeightPx by remember(
                context.sessionId,
                block.id,
                block.contentVersion,
                stableRatio,
            ) {
                mutableIntStateOf(initialTargetHeightPx)
            }
            var hasRetargetedDecode by remember(
                context.sessionId,
                block.id,
                block.contentVersion,
                stableRatio,
            ) {
                mutableStateOf(false)
            }
            val isUserInteracting by context.geometryState.isUserInteracting.collectAsState()
            val isSelectionFrozen = context.textSelectionState.isSelectionActive
            val latestIsSelectionFrozen = rememberUpdatedState(isSelectionFrozen)
            val imageAlpha = remember(context.sessionId, block.id, block.contentVersion) {
                Animatable(0f)
            }
            var visualGeneration by remember(context.sessionId, block.id, block.contentVersion) {
                mutableIntStateOf(0)
            }
            var presentedGeneration by remember(context.sessionId, block.id, block.contentVersion) {
                mutableIntStateOf(0)
            }
            val owner = remember(
                context.resourceLifecycleState.scopeId,
                context.sessionId,
                block.id,
            ) {
                context.resourceLifecycleState.owner(
                    sessionId = context.sessionId,
                    blockId = block.id,
                    localId = ImageResourceLocalId,
                )
            }
            val requestId = remember(
                owner,
                block.contentVersion,
                retry,
                maxWidthPx,
                requestedTargetHeightPx,
            ) {
                context.resourceLifecycleState.nextRequestId(owner)
            }
            val request = remember(
                requestId,
                block.contentVersion,
                block.image,
                maxWidthPx,
                requestedTargetHeightPx,
            ) {
                MarkdownImageRequest(
                    requestId = requestId,
                    contentVersion = block.contentVersion,
                    image = block.image,
                    targetWidthPx = maxWidthPx.coerceAtLeast(1),
                    targetHeightPx = requestedTargetHeightPx.coerceAtLeast(1),
                    crossfadeMillis = 0,
                )
            }
            LaunchedEffect(requestId) {
                imageAlpha.snapTo(0f)
                visualGeneration = 0
                presentedGeneration = 0
            }
            LaunchedEffect(isSelectionFrozen, deferredPresentationState) {
                if (isSelectionFrozen) return@LaunchedEffect
                val deferred = deferredPresentationState ?: return@LaunchedEffect
                deferredPresentationState = null
                loadState = deferred
                if (deferred is MarkdownImageLoadState.Success) pendingSuccess = deferred
            }
            LaunchedEffect(
                pendingSuccess,
                isUserInteracting,
                isSelectionFrozen,
                resources.imageGeometryPolicy,
            ) {
                val success = pendingSuccess ?: return@LaunchedEffect
                if (isSelectionFrozen || isUserInteracting || hasCommittedSuccess) {
                    return@LaunchedEffect
                }
                val targetRatio = when (val policy = resources.imageGeometryPolicy) {
                    MarkdownImageGeometryPolicy.IntrinsicRatioOnce ->
                        success.aspectRatio ?: DefaultImagePlaceholderRatio

                    is MarkdownImageGeometryPolicy.StableFrame -> policy.aspectRatio
                }
                if (targetRatio != committedAspectRatio) {
                    context.geometryState.expectMutation(
                        block.id,
                        GeometryMutationCause.ImageIntrinsicSize,
                    )
                    committedAspectRatio = targetRatio
                }
                val finalTargetHeightPx = min(
                    (maxWidthPx / targetRatio).roundToInt().coerceAtLeast(1),
                    maxHeightPx.coerceAtLeast(1),
                )
                if (
                    !hasRetargetedDecode &&
                    success.needsLargerDecode(maxWidthPx, finalTargetHeightPx)
                ) {
                    hasRetargetedDecode = true
                    pendingSuccess = null
                    loadState = MarkdownImageLoadState.Loading
                    requestedTargetHeightPx = finalTargetHeightPx
                    return@LaunchedEffect
                }
                hasCommittedSuccess = true
                visualGeneration += 1
            }
            LaunchedEffect(
                visualGeneration,
                context.motionRuntime.epoch,
            ) {
                val generation = visualGeneration
                if (generation == 0 || !hasCommittedSuccess) return@LaunchedEffect
                context.motionRuntime.refreshSystemDurationScale()
                if (
                    !context.motionRuntime.isEnabled ||
                    presentedGeneration == generation
                ) {
                    presentedGeneration = generation
                    imageAlpha.snapTo(1f)
                    return@LaunchedEffect
                }
                presentedGeneration = generation
                imageAlpha.snapTo(0f)
                withFrameNanos { }
                imageAlpha.animateTo(
                    1f,
                    tween(
                        durationMillis = max(
                            1,
                            ImageCrossfadeMillis,
                        ),
                        easing = ProductEaseOut,
                    ),
                )
            }
            val targetHeightPx = min(
                (maxWidthPx / committedAspectRatio).roundToInt().coerceAtLeast(1),
                maxHeightPx.coerceAtLeast(1),
            )
            val shape = RoundedCornerShape(context.theme.resourceCornerRadius)
            val viewImageLabel = stringResource(R.string.markdown_image_view_action)
            val retryImageLabel = stringResource(R.string.markdown_image_retry_action)
            val dispatchImageClick = {
                context.interactionHandler.onImageClick(
                    MarkdownImageClickEvent(
                        blockId = block.id,
                        contentVersion = block.contentVersion,
                        image = block.image,
                        state = loadState.toImageClickState(),
                    ),
                )
            }
            val retryImage = {
                retry += 1
                loadState = MarkdownImageLoadState.Loading
                pendingSuccess = null
                deferredPresentationState = null
                hasCommittedSuccess = false
                hasRetargetedDecode = false
            }
            val canLoadResources = !context.sessionPhase.stopsPendingResources()
            val shouldKeepLoader = canLoadResources || hasCommittedSuccess
            val canDispatchImageClick = canLoadResources || hasCommittedSuccess
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(with(density) { targetHeightPx.toDp() })
                    .clip(shape)
                    .background(context.theme.imagePlaceholderBackground),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clearAndSetSemantics {
                            contentDescription = block.semanticText
                        }
                        .then(
                            if (canDispatchImageClick) {
                                Modifier.clickable(
                                    onClickLabel = viewImageLabel,
                                    role = Role.Button,
                                    onClick = dispatchImageClick,
                                )
                            } else {
                                Modifier
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (shouldKeepLoader) key(requestId) {
                        if (canLoadResources) {
                            RegisterMarkdownResourceRequest(
                                state = context.resourceLifecycleState,
                                requestId = requestId,
                                backend = loader,
                                cancel = loader::cancel,
                            )
                        }
                        loader.Render(
                            request = request,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    alpha = context.motionRuntime.visualAlpha(
                                        animatedAlpha = imageAlpha.value,
                                        settledAlpha = if (hasCommittedSuccess) 1f else 0f,
                                    )
                                },
                            contentDescription = null,
                            onStateChanged = { next ->
                                if (context.resourceLifecycleState.isCurrent(requestId)) {
                                    if (latestIsSelectionFrozen.value) {
                                        // Keep layout, error chrome and artifact state fixed while
                                        // the user owns a live text selection. Latest wins.
                                        deferredPresentationState = next
                                    } else {
                                        loadState = next
                                        if (next is MarkdownImageLoadState.Success) {
                                            pendingSuccess = next
                                        }
                                    }
                                } else {
                                    context.resourceLifecycleState.recordDiscardedResult(requestId)
                                }
                            },
                        )
                    }
                    if (loadState is MarkdownImageLoadState.Error) {
                        ImageFallbackContent(
                            altText = block.image.altText,
                            destination = block.image.destination,
                            modifier = Modifier
                                .padding(16.dp)
                                .graphicsLayer {
                                    alpha = if (hasCommittedSuccess) {
                                        context.motionRuntime.visualAlpha(
                                            animatedAlpha = 1f - imageAlpha.value,
                                            settledAlpha = 0f,
                                        )
                                    } else {
                                        1f
                                    }
                                },
                            textStyle = context.textStyle,
                        )
                    } else {
                        BasicText(
                            text = block.semanticText,
                            modifier = Modifier
                                .padding(16.dp)
                                .graphicsLayer {
                                    alpha = if (hasCommittedSuccess) {
                                        context.motionRuntime.visualAlpha(
                                            animatedAlpha = 1f - imageAlpha.value,
                                            settledAlpha = 0f,
                                        )
                                    } else {
                                        1f
                                    }
                                },
                            style = context.textStyle,
                        )
                    }
                }
                if (loadState is MarkdownImageLoadState.Error && canLoadResources) {
                    BasicText(
                        text = retryImageLabel,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(12.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(context.theme.codeBlockBackground)
                            .clickable(
                                onClickLabel = retryImageLabel,
                                role = Role.Button,
                                onClick = retryImage,
                            )
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        style = context.textStyle,
                    )
                }
            }
        }
    }
}

internal fun imageFallbackText(altText: String, destination: String): String =
    if (altText.isBlank()) destination else "$altText\n$destination"

@Composable
private fun ImageFallbackContent(
    altText: String,
    destination: String,
    modifier: Modifier,
    textStyle: androidx.compose.ui.text.TextStyle,
) {
    SelectionContainer(modifier = modifier) {
        Column {
            if (altText.isNotBlank()) {
                BasicText(text = altText, style = textStyle)
            }
            BasicText(text = destination, style = textStyle)
        }
    }
}

private fun MarkdownImageLoadState.Success.needsLargerDecode(
    targetWidthPx: Int,
    targetHeightPx: Int,
): Boolean {
    val width = decodedWidthPx ?: return false
    val height = decodedHeightPx ?: return false
    val imageRatio = aspectRatio ?: width.toFloat() / height
    val frameRatio = targetWidthPx.toFloat() / targetHeightPx
    val requiredWidth: Int
    val requiredHeight: Int
    if (imageRatio >= frameRatio) {
        requiredWidth = targetWidthPx
        requiredHeight = (targetWidthPx / imageRatio).roundToInt().coerceAtLeast(1)
    } else {
        requiredHeight = targetHeightPx
        requiredWidth = (targetHeightPx * imageRatio).roundToInt().coerceAtLeast(1)
    }
    return width + ImageDecodeTolerancePx < requiredWidth ||
        height + ImageDecodeTolerancePx < requiredHeight
}

private fun MarkdownImageLoadState.toImageClickState(): MarkdownImageClickState = when (this) {
    MarkdownImageLoadState.Loading -> MarkdownImageClickState.Loading
    is MarkdownImageLoadState.Success -> MarkdownImageClickState.Ready
    is MarkdownImageLoadState.Error -> MarkdownImageClickState.Error
}

internal val DefaultMathBlockRenderer: MarkdownBlockRenderer = { context ->
    val block = context.block as MathBlock
    RenderMathBlock(block, context)
}

internal fun calculateTableColumnWidthsPx(
    table: TableBlock,
    viewportWidthPx: Int,
    density: androidx.compose.ui.unit.Density,
    theme: MarkdownTheme,
    rows: List<TableRowBlock> = table.rows,
    textWidth: (TableCellBlock) -> Int,
): IntArray {
    require(rows.isNotEmpty()) { "Table width calculation requires at least one row" }
    val minPx = with(density) { theme.tableCellMinWidth.roundToPx() }
    val maxPx = with(density) { theme.tableCellMaxWidth.roundToPx() }
    val horizontalPaddingPx = with(density) {
        (theme.tableCellHorizontalPadding * 2).roundToPx()
    }
    val result = IntArray(table.columnCount) { column ->
        val contentWidth = rows.maxOf { row -> textWidth(row.cells[column]) }
        (contentWidth + horizontalPaddingPx).coerceIn(minPx, maxPx)
    }
    val missing = (viewportWidthPx - result.sum()).coerceAtLeast(0)
    if (missing > 0 && result.isNotEmpty()) {
        var undistributed = missing
        while (undistributed > 0) {
            val expandable = result.indices.filter { result[it] < maxPx }
            if (expandable.isEmpty()) break
            val share = (undistributed + expandable.size - 1) / expandable.size
            var addedThisPass = 0
            expandable.forEach { index ->
                val added = minOf(share, maxPx - result[index], undistributed - addedThisPass)
                result[index] += added
                addedThisPass += added
            }
            if (addedThisPass == 0) break
            undistributed -= addedThisPass
        }
    }
    return result
}

internal fun calculateTableRowHeightsPx(
    table: TableBlock,
    widthsPx: IntArray,
    density: androidx.compose.ui.unit.Density,
    theme: MarkdownTheme,
    textHeight: (TableCellBlock, availableWidthPx: Int) -> Int,
): IntArray {
    require(widthsPx.size == table.columnCount)
    val horizontalPaddingPx = with(density) {
        (theme.tableCellHorizontalPadding * 2).roundToPx()
    }
    val verticalPaddingPx = with(density) {
        (theme.tableCellVerticalPadding * 2).roundToPx()
    }
    return IntArray(table.rows.size) { rowIndex ->
        var rowHeightPx = 0
        table.rows[rowIndex].cells.forEachIndexed { columnIndex, cell ->
            rowHeightPx = maxOf(
                rowHeightPx,
                textHeight(
                    cell,
                    (widthsPx[columnIndex] - horizontalPaddingPx).coerceAtLeast(1),
                ) + verticalPaddingPx,
            )
        }
        rowHeightPx
    }
}

@Composable
private fun MarkdownTableColumn(
    context: MarkdownBlockRenderContext,
    table: TableBlock,
    layout: TableLayoutResolution,
    materializedRows: TableRowWindow,
    columnIndex: Int,
    telemetry: TableRowMaterializationTelemetry?,
    suppressHorizontalOnlyGeometry: Boolean,
) {
    val columnWidthPx = layout.widthsPx[columnIndex]
    Layout(
        content = {
            for (rowIndex in materializedRows.firstRow until materializedRows.endExclusive) {
                val row = table.rows[rowIndex]
                val cell = row.cells[columnIndex]
                key(cell.id) {
                    MarkdownLazyTableCell(
                        context = context,
                        tableId = table.id,
                        cell = cell,
                        row = row,
                        rowIndex = rowIndex,
                        columnIndex = columnIndex,
                        columnCount = table.columnCount,
                        alignment = table.alignments[columnIndex],
                        telemetry = telemetry,
                        suppressHorizontalOnlyGeometry = suppressHorizontalOnlyGeometry,
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val measuredWidth = columnWidthPx.coerceIn(constraints.minWidth, constraints.maxWidth)
        val measuredHeight = layout.axisMetrics.totalHeightPx.coerceIn(
            constraints.minHeight,
            constraints.maxHeight,
        )
        val placeables = measurables.mapIndexed { materializedIndex, measurable ->
            val rowIndex = materializedRows.firstRow + materializedIndex
            measurable.measure(
                Constraints.fixed(
                    width = measuredWidth,
                    height = layout.rowHeightsPx[rowIndex],
                ),
            ).also {
                telemetry?.recordCellLayout(rowIndex, columnIndex)
            }
        }
        layout(measuredWidth, measuredHeight) {
            placeables.forEachIndexed { materializedIndex, placeable ->
                val rowIndex = materializedRows.firstRow + materializedIndex
                placeable.placeRelative(0, layout.axisMetrics.rowStartPx(rowIndex))
            }
        }
    }
}

@Composable
private fun MarkdownLazyTableCell(
    context: MarkdownBlockRenderContext,
    tableId: com.zhijian.composestreamingmarkdown.core.BlockId,
    cell: TableCellBlock,
    row: TableRowBlock,
    rowIndex: Int,
    columnIndex: Int,
    columnCount: Int,
    alignment: MarkdownTableAlignment,
    telemetry: TableRowMaterializationTelemetry?,
    suppressHorizontalOnlyGeometry: Boolean,
) {
    val density = LocalDensity.current
    val borderWidthPx = with(density) { 0.5.dp.toPx() }
    val background = if (row.isHeader) {
        context.theme.tableHeaderBackground
    } else {
        context.theme.tableCellBackground
    }
    DisposableEffect(context.geometryState, telemetry, tableId, cell.id) {
        telemetry?.recordCellComposition(rowIndex, columnIndex)
        onDispose {
            telemetry?.recordCellDisposal(rowIndex, columnIndex)
            context.geometryState.detachTableCell(tableId, cell.id)
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(background)
                drawRect(
                    color = context.theme.tableBorderColor,
                    size = Size(size.width, size.height),
                    style = Stroke(width = borderWidthPx),
                )
            }
            .padding(
                horizontal = context.theme.tableCellHorizontalPadding,
                vertical = context.theme.tableCellVerticalPadding,
            )
            .semantics {
                collectionItemInfo = CollectionItemInfo(
                    rowIndex = rowIndex,
                    rowSpan = 1,
                    columnIndex = columnIndex,
                    columnSpan = 1,
                )
                traversalIndex = (rowIndex * columnCount + columnIndex).toFloat()
                if (row.isHeader) heading()
            },
        contentAlignment = alignment.toComposeAlignment(),
    ) {
        context.RenderChild(
            child = cell,
            modifier = Modifier.suppressHorizontalOnlyTableCellMovement(
                suppressHorizontalOnlyGeometry,
            ),
            textStyle = context.textStyle,
        )
    }
}

private fun MarkdownTableAlignment.toComposeAlignment(): Alignment = when (this) {
    MarkdownTableAlignment.Right -> Alignment.CenterEnd
    MarkdownTableAlignment.Center -> Alignment.Center
    MarkdownTableAlignment.Left,
    MarkdownTableAlignment.Unspecified,
    -> Alignment.CenterStart
}

private const val DEFAULT_RENDERED_TABLE_CELL_LIMIT = 500
private const val DefaultImagePlaceholderRatio = 16f / 9f
private const val ImageCrossfadeMillis = 160
private const val ImageDecodeTolerancePx = 1
private const val ImageResourceLocalId = "block-image"

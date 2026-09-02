package com.zhijian.composestreamingmarkdown.compose

import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.CodeBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import java.util.ArrayDeque
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet

/**
 * Compose-owned traversal index shared by rendering, geometry, and resource lifecycle work.
 *
 * Keeping this type inside the presentation module avoids exposing renderer optimizations through
 * the core model's public ABI while still building the recursive lookup only once per document.
 */
internal class MarkdownPresentationIndex private constructor(
    val blocksInDocumentOrder: PersistentList<MarkdownBlock>,
    val blockIds: PersistentSet<BlockId>,
    val codeBlockIds: PersistentSet<BlockId>,
    private val blocksById: PersistentMap<BlockId, MarkdownBlock>,
    private val orderById: PersistentMap<BlockId, Int>,
    private val topLevelById: PersistentMap<BlockId, BlockId>,
    private val topLevelOrderById: PersistentMap<BlockId, Int>,
) {
    operator fun contains(blockId: BlockId): Boolean = blockId in blockIds

    fun block(blockId: BlockId): MarkdownBlock? = blocksById[blockId]

    fun orderOf(blockId: BlockId): Int? = orderById[blockId]

    fun topLevelBlockIdOf(blockId: BlockId): BlockId? = topLevelById[blockId]

    fun topLevelOrderOf(blockId: BlockId): Int? = topLevelOrderById[blockId]

    companion object {
        fun create(document: MarkdownDocument): MarkdownPresentationIndex {
            data class Pending(
                val block: MarkdownBlock,
                val topLevelBlockId: BlockId,
                val topLevelOrder: Int,
            )

            val pending = ArrayDeque<Pending>()
            for (index in document.blocks.indices.reversed()) {
                val block = document.blocks[index]
                pending.addLast(Pending(block, block.id, index))
            }

            val ordered = ArrayList<MarkdownBlock>()
            val byId = LinkedHashMap<BlockId, MarkdownBlock>()
            val orderById = LinkedHashMap<BlockId, Int>()
            val topLevelById = LinkedHashMap<BlockId, BlockId>()
            val topLevelOrderById = LinkedHashMap<BlockId, Int>()
            val codeBlockIds = LinkedHashSet<BlockId>()

            while (pending.isNotEmpty()) {
                val current = pending.removeLast()
                val block = current.block
                ordered += block
                byId[block.id] = block
                orderById[block.id] = ordered.lastIndex
                topLevelById[block.id] = current.topLevelBlockId
                topLevelOrderById[block.id] = current.topLevelOrder
                if (block is CodeBlock) codeBlockIds += block.id

                for (index in block.childBlocks.indices.reversed()) {
                    pending.addLast(
                        Pending(
                            block = block.childBlocks[index],
                            topLevelBlockId = current.topLevelBlockId,
                            topLevelOrder = current.topLevelOrder,
                        ),
                    )
                }
            }

            return MarkdownPresentationIndex(
                blocksInDocumentOrder = ordered.toPersistentList(),
                blockIds = byId.keys.toPersistentSet(),
                codeBlockIds = codeBlockIds.toPersistentSet(),
                blocksById = byId.toPersistentMap(),
                orderById = orderById.toPersistentMap(),
                topLevelById = topLevelById.toPersistentMap(),
                topLevelOrderById = topLevelOrderById.toPersistentMap(),
            )
        }

        val Empty: MarkdownPresentationIndex = create(MarkdownDocument.Empty)
    }
}

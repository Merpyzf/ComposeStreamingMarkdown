package com.zhijian.composestreamingmarkdown.core

import java.security.MessageDigest
import java.util.ArrayDeque
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet

/**
 * Immutable traversal index built once with a [MarkdownDocument].
 *
 * Core diff and safety paths use this index without repeatedly walking a recursive document. It
 * remains internal so presentation-specific lookup policy does not become part of the public ABI.
 */
internal class MarkdownDocumentIndex private constructor(
    val blocksInDocumentOrder: PersistentList<MarkdownBlock>,
    val blockIds: PersistentSet<BlockId>,
    val codeBlockIds: PersistentSet<BlockId>,
    val inlineNodeCount: Int,
    val imageCount: Int,
    val maximumDepth: Int,
    private val blocksById: PersistentMap<BlockId, MarkdownBlock>,
    private val orderById: PersistentMap<BlockId, Int>,
    private val topLevelById: PersistentMap<BlockId, BlockId>,
    private val topLevelOrderById: PersistentMap<BlockId, Int>,
    private val depthsInDocumentOrder: IntArray,
) {
    val blockCount: Int
        get() = blocksInDocumentOrder.size

    operator fun contains(blockId: BlockId): Boolean = blockId in blockIds

    fun block(blockId: BlockId): MarkdownBlock? = blocksById[blockId]

    fun orderOf(blockId: BlockId): Int? = orderById[blockId]

    fun topLevelBlockIdOf(blockId: BlockId): BlockId? = topLevelById[blockId]

    fun topLevelOrderOf(blockId: BlockId): Int? = topLevelOrderById[blockId]

    /** Expensive diagnostic fingerprint; normal rendering and safety checks never read it. */
    val structuralFingerprint: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val digest = MessageDigest.getInstance("SHA-256")
        blocksInDocumentOrder.forEachIndexed { index, block ->
            digest.update(block.type.value.toByteArray(Charsets.UTF_8))
            digest.update(':'.code.toByte())
            digest.update(
                sizeBucket(block.sourceRange.length).toString().toByteArray(Charsets.UTF_8),
            )
            digest.update('@'.code.toByte())
            digest.update(
                sizeBucket(depthsInDocumentOrder[index]).toString().toByteArray(Charsets.UTF_8),
            )
            digest.update(';'.code.toByte())
        }
        digest.digest().toLowerHexString()
    }

    fun safetyStats(): MarkdownDocumentSafetyStats = MarkdownDocumentSafetyStats(
        blockCount = blockCount,
        inlineNodeCount = inlineNodeCount,
        imageCount = imageCount,
        maximumDepth = maximumDepth,
        structuralFingerprint = structuralFingerprint,
    )

    internal companion object {
        fun build(blocks: PersistentList<MarkdownBlock>): MarkdownDocumentIndex {
            data class Pending(
                val block: MarkdownBlock,
                val topLevelBlockId: BlockId,
                val topLevelOrder: Int,
                val depth: Int,
            )

            val pending = ArrayDeque<Pending>()
            for (index in blocks.indices.reversed()) {
                val block = blocks[index]
                pending.addLast(Pending(block, block.id, index, depth = 1))
            }

            val ordered = ArrayList<MarkdownBlock>()
            val byId = LinkedHashMap<BlockId, MarkdownBlock>()
            val orderById = LinkedHashMap<BlockId, Int>()
            val topLevelById = LinkedHashMap<BlockId, BlockId>()
            val topLevelOrderById = LinkedHashMap<BlockId, Int>()
            val codeBlockIds = LinkedHashSet<BlockId>()
            val depths = ArrayList<Int>()
            var inlineNodeCount = 0
            var imageCount = 0
            var maximumDepth = 0

            while (pending.isNotEmpty()) {
                val current = pending.removeLast()
                val block = current.block
                val order = ordered.size
                ordered += block
                byId[block.id] = block
                orderById[block.id] = order
                topLevelById[block.id] = current.topLevelBlockId
                topLevelOrderById[block.id] = current.topLevelOrder
                depths += current.depth
                maximumDepth = maxOf(maximumDepth, current.depth)

                if (block is CodeBlock) {
                    codeBlockIds += block.id
                }
                if (block is ImageBlock) imageCount += 1
                if (block is InlineTextBlock) {
                    inlineNodeCount += block.content.nodes.size
                }

                for (index in block.childBlocks.indices.reversed()) {
                    pending.addLast(
                        Pending(
                            block = block.childBlocks[index],
                            topLevelBlockId = current.topLevelBlockId,
                            topLevelOrder = current.topLevelOrder,
                            depth = current.depth + 1,
                        ),
                    )
                }
            }

            return MarkdownDocumentIndex(
                blocksInDocumentOrder = ordered.toPersistentList(),
                blockIds = byId.keys.toPersistentSet(),
                codeBlockIds = codeBlockIds.toPersistentSet(),
                inlineNodeCount = inlineNodeCount,
                imageCount = imageCount,
                maximumDepth = maximumDepth,
                blocksById = byId.toPersistentMap(),
                orderById = orderById.toPersistentMap(),
                topLevelById = topLevelById.toPersistentMap(),
                topLevelOrderById = topLevelOrderById.toPersistentMap(),
                depthsInDocumentOrder = depths.toIntArray(),
            )
        }
    }
}

private fun ByteArray.toLowerHexString(): String {
    val chars = CharArray(size * 2)
    forEachIndexed { index, value ->
        val unsigned = value.toInt() and 0xff
        chars[index * 2] = LowerHexDigits[unsigned ushr 4]
        chars[index * 2 + 1] = LowerHexDigits[unsigned and 0x0f]
    }
    return chars.concatToString()
}

private const val LowerHexDigits = "0123456789abcdef"

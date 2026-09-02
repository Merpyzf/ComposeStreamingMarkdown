package com.zhijian.composestreamingmarkdown.stability

import java.text.BreakIterator
import java.util.Locale
import kotlin.math.absoluteValue

class DeterministicMarkdownMutator {
    fun plansFor(case: StabilityCorpusCase, count: Int = 50): List<StreamingReplayPlan> {
        require(count in 1..50) { "A seed supports between 1 and 50 canonical variants" }
        val baseSeed = case.sourceSha256.take(16).toULong(16).toLong()
        val plans = ArrayList<StreamingReplayPlan>(count)
        var cursor = 0
        while (plans.size < count) {
            val mixed = mix64(baseSeed + cursor * GoldenRatio)
            val plan = StreamingReplayPlan(
                transport = ReplayTransport.entries[index(mixed, 0, ReplayTransport.entries.size)],
                chunking = ReplayChunking.entries[index(mixed, 8, ReplayChunking.entries.size)],
                cadenceMillis = SupportedCadences.elementAt(
                    index(mixed, 16, SupportedCadences.size),
                ),
                finalization = ReplayFinalization.entries[
                    index(mixed, 24, ReplayFinalization.entries.size)
                ],
                lifecycleSteps = listOf(
                    ReplayLifecycleStep.entries[
                        index(mixed, 32, ReplayLifecycleStep.entries.size)
                    ],
                ),
                seed = mixed,
                sourceMutation = ReplaySourceMutation.entries[
                    cursor % ReplaySourceMutation.entries.size
                ],
            )
            if (plans.none { it.id == plan.id }) plans += plan
            cursor += 1
        }
        return plans
    }

    fun mutateSource(source: String, plan: StreamingReplayPlan): String = when (plan.sourceMutation) {
        ReplaySourceMutation.Identity -> source
        ReplaySourceMutation.LfToCrlf -> source.replace("\n", "\r\n")
        ReplaySourceMutation.LfToCr -> source.replace("\n", "\r")
        ReplaySourceMutation.DeleteDelimiter -> source.removeFirstMarkdownDelimiter()
        ReplaySourceMutation.DuplicateDelimiter -> source.transformFirstMarkdownDelimiter { it + it }
        ReplaySourceMutation.EscapeDelimiter -> source.transformFirstMarkdownDelimiter { "\\$it" }
        ReplaySourceMutation.InsertBlankLine -> source.insertAtStableOffset("\n\n", plan.seed)
        ReplaySourceMutation.ChangeIndentation -> source.lineSequence().mapIndexed { index, line ->
            if (index % 3 == 1 && line.isNotBlank()) "  $line" else line
        }.joinToString("\n")

        ReplaySourceMutation.ExtendFence -> source.replaceFirst("```", "````")
        ReplaySourceMutation.ChangeListMarker -> source.replaceFirst(
            Regex("(?m)^(\\s*)[-+*](?=\\s)"),
            "$1+",
        )

        ReplaySourceMutation.Expand1K -> source.expandTo(1_024)
        ReplaySourceMutation.Expand10K -> source.expandTo(10_000)
        ReplaySourceMutation.Expand50K -> source.expandTo(50_000)
        ReplaySourceMutation.Expand64K -> source.expandTo(65_536)
    }

    fun chunks(source: String, plan: StreamingReplayPlan): List<String> {
        if (source.isEmpty()) return listOf("")
        val boundaries = when (plan.chunking) {
            ReplayChunking.Utf16Unit -> (1..source.length).toList()
            ReplayChunking.Fixed3 -> fixedBoundaries(source.length, 3)
            ReplayChunking.Fixed16 -> fixedBoundaries(source.length, 16)
            ReplayChunking.Fixed48 -> fixedBoundaries(source.length, 48)
            ReplayChunking.LocalizedGrapheme -> graphemeBoundaries(source)
            ReplayChunking.MarkdownDelimiter -> syntaxBoundaries(source)
            ReplayChunking.Newline -> newlineBoundaries(source)
            ReplayChunking.SurrogateAndCombiningBoundary -> unicodeStressBoundaries(source)
        }
        val normalized = (boundaries + source.length)
            .filter { it in 1..source.length }
            .distinct()
            .sorted()
        var start = 0
        return normalized.map { end ->
            source.substring(start, end).also { start = end }
        }
    }

    private fun fixedBoundaries(length: Int, size: Int): List<Int> =
        generateSequence(size) { it + size }.takeWhile { it < length }.toList()

    private fun graphemeBoundaries(source: String): List<Int> {
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(source)
        val boundaries = mutableListOf<Int>()
        var boundary = iterator.first()
        while (boundary != BreakIterator.DONE) {
            if (boundary > 0) boundaries += boundary
            boundary = iterator.next()
        }
        return boundaries
    }

    private fun syntaxBoundaries(source: String): List<Int> = buildList {
        source.forEachIndexed { index, char ->
            if (char in MarkdownDelimiters) {
                if (index > 0) add(index)
                add(index + 1)
            }
        }
        addAll(fixedBoundaries(source.length, 48))
    }

    private fun newlineBoundaries(source: String): List<Int> = buildList {
        source.forEachIndexed { index, char ->
            if (char == '\n' || char == '\r') add(index + 1)
        }
    }

    private fun unicodeStressBoundaries(source: String): List<Int> = buildList {
        source.forEachIndexed { index, char ->
            if (char.isHighSurrogate() || Character.getType(char) in CombiningTypes) {
                if (index > 0) add(index)
                add(index + 1)
            }
        }
        addAll(fixedBoundaries(source.length, 16))
    }

    private fun String.removeFirstMarkdownDelimiter(): String {
        val index = indexOfFirst { it in MarkdownDelimiters }
        return if (index < 0) this else removeRange(index, index + 1)
    }

    private fun String.transformFirstMarkdownDelimiter(transform: (String) -> String): String {
        val index = indexOfFirst { it in MarkdownDelimiters }
        return if (index < 0) this else replaceRange(index, index + 1, transform(this[index].toString()))
    }

    private fun String.insertAtStableOffset(value: String, seed: Long): String {
        if (isEmpty()) return value
        val offset = (seed.absoluteValue % (length + 1)).toInt()
        return replaceRange(offset, offset, value)
    }

    private fun String.expandTo(targetLength: Int): String {
        if (length >= targetLength) return safePrefix(targetLength)
        val unit = ifEmpty { "x" }
        return buildString(targetLength) {
            while (length < targetLength) append(unit)
        }.safePrefix(targetLength)
    }

    private fun String.safePrefix(targetLength: Int): String {
        var end = targetLength.coerceAtMost(length)
        if (end in 1 until length && this[end].isLowSurrogate() && this[end - 1].isHighSurrogate()) {
            end -= 1
        }
        return take(end).padEnd(targetLength.coerceAtMost(65_536), ' ')
    }

    private fun index(value: Long, shift: Int, size: Int): Int =
        ((value ushr shift) and 0x7fff).toInt() % size

    private fun mix64(input: Long): Long {
        var value = input
        value = (value xor (value ushr 30)) * -4658895280553007687L
        value = (value xor (value ushr 27)) * -7723592293110705685L
        return value xor (value ushr 31)
    }

    private companion object {
        const val GoldenRatio = -7046029254386353131L
        val MarkdownDelimiters = setOf('*', '_', '~', '`', '[', ']', '(', ')', '|', '$', '#')
        val CombiningTypes = setOf(
            Character.NON_SPACING_MARK.toInt(),
            Character.COMBINING_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt(),
        )
    }
}

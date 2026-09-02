package com.zhijian.composestreamingmarkdown.stability

import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StabilityLabTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `each seed creates fifty unique deterministic replay plans`() {
        val case = corpusCase("deterministic", "# 标题\n\ntext 👩‍💻")
        val mutator = DeterministicMarkdownMutator()

        val first = mutator.plansFor(case)
        val second = mutator.plansFor(case)

        assertEquals(50, first.size)
        assertEquals(50, first.map { it.id }.distinct().size)
        assertEquals(first, second)
        assertTrue(first.map { it.sourceMutation }.toSet().containsAll(ReplaySourceMutation.entries))
    }

    @Test
    fun `unicode stress chunks reconstruct the exact source`() {
        val source = "A👩‍💻e\u0301中文"
        val case = corpusCase("unicode", source)
        val base = DeterministicMarkdownMutator().plansFor(case).first()
        val plan = base.copy(
            chunking = ReplayChunking.SurrogateAndCombiningBoundary,
            sourceMutation = ReplaySourceMutation.Identity,
        )

        assertEquals(source, DeterministicMarkdownMutator().chunks(source, plan).joinToString(""))
    }

    @Test
    fun `corpus store round trips metadata without embedding markdown`() {
        val directory = temporaryFolder.newFolder("corpus").toPath()
        val case = corpusCase("round-trip", "[safe](https://example.com)")

        StabilityCorpusStore().write(directory, case)
        val loaded = StabilityCorpusStore().load(directory)

        assertEquals(listOf(case), loaded)
        val metadata = directory.resolve("round-trip.metadata.json").toFile().readText()
        assertFalse(metadata.contains(case.markdown))
    }

    @Test
    fun `simple supported case satisfies static streaming and dual parser invariants`() = runTest {
        val source = """
            ## Title

            - one
            - two

            > quote

            ```kotlin
            val x = 1
            ```
        """.trimIndent()
        val case = corpusCase("invariants", source, setOf(StabilityTag.CommonMark))
        val plan = DeterministicMarkdownMutator().plansFor(case).first().copy(
            transport = ReplayTransport.Append,
            chunking = ReplayChunking.Fixed16,
            finalization = ReplayFinalization.Complete,
            lifecycleSteps = listOf(ReplayLifecycleStep.None),
            sourceMutation = ReplaySourceMutation.Identity,
        )

        val failures = StabilityInvariantVerifier().verify(case, plan)
        assertTrue(failures.toString(), failures.isEmpty())
    }

    private fun corpusCase(
        id: String,
        markdown: String,
        tags: Set<StabilityTag> = setOf(StabilityTag.Ambiguous),
    ) = StabilityCorpusCase(
        id = id,
        sourceSha256 = markdown.sha256(),
        markdown = markdown,
        tags = tags,
        validity = StabilityCaseValidity.Valid,
        origin = StabilityCaseOrigin.CuratedBootstrap,
    )
}

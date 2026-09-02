package com.zhijian.composestreamingmarkdown.sample

import com.zhijian.composestreamingmarkdown.core.MarkdownUpdate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SampleCatalogTest {
    @Test
    fun `catalog contains eleven stable directly addressable demos`() {
        assertEquals(11, SampleCatalog.demos.size)
        assertEquals(11, SampleCatalog.demos.map(SampleDemo::demoId).distinct().size)
        assertEquals(SampleCategory.entries.toSet(), SampleCatalog.demos.map { it.category }.toSet())
        SampleCatalog.demos.forEach { demo ->
            assertEquals(demo, SampleCatalog.find(demo.demoId))
        }
    }

    @Test
    fun `long fixtures expand without cutting a source section`() {
        val seed = "# Section {{section}}\n\nParagraph."
        val expanded = expandFixture(seed, 50_000)

        assertTrue(expanded.length >= 50_000)
        assertTrue(expanded.startsWith("# Section 1"))
        assertTrue(expanded.endsWith("Paragraph."))
        assertTrue(expanded.contains("# Section 2"))
    }

    @Test
    fun `every replay speed reconstructs unicode source losslessly`() {
        val source = "# Title\n\n中文 👩🏽‍💻 e\u0301 and العربية"

        SampleReplaySpeed.entries.forEach { speed ->
            val chunks = streamGraphemeChunks(
                text = source,
                targetGraphemeCount = speed.profile.graphemesPerChunk,
                flushAtNewline = speed.profile.flushAtNewline,
            )
            assertEquals(source, chunks.joinToString(""))

            var accumulated = ""
            chunks.forEach { chunk ->
                accumulated += chunk
                assertTrue(speed.profile.update(accumulated, chunk) is MarkdownUpdate.Append)
            }
        }
    }

    @Test
    fun `external replay speed is case insensitive and rejects unknown values`() {
        assertEquals(SampleReplaySpeed.Normal, SampleReplaySpeed.fromExternalValue("normal"))
        assertEquals(SampleReplaySpeed.Normal, SampleReplaySpeed.fromExternalValue("NORMAL"))
        assertEquals(null, SampleReplaySpeed.fromExternalValue("standard"))
        assertEquals(null, SampleReplaySpeed.fromExternalValue(null))
    }
}

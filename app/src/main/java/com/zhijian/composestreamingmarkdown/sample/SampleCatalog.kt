package com.zhijian.composestreamingmarkdown.sample

import androidx.annotation.RawRes
import androidx.annotation.StringRes
import com.zhijian.composestreamingmarkdown.R

internal enum class SampleCategory(
    @param:StringRes val titleRes: Int,
) {
    Featured(R.string.sample_category_featured),
    Markdown(R.string.sample_category_markdown),
    LongDocuments(R.string.sample_category_long_documents),
}

internal data class SampleDemo(
    val demoId: String,
    val category: SampleCategory,
    @param:StringRes val titleRes: Int,
    @param:StringRes val summaryRes: Int,
    @param:RawRes val fixtureRes: Int,
    val minimumCharacters: Int = 0,
    val replayProfile: SampleReplayProfile = SampleReplaySpeed.Normal.profile,
)

internal object SampleCatalog {
    val demos = listOf(
        SampleDemo(
            demoId = "streaming-fundamentals",
            category = SampleCategory.Featured,
            titleRes = R.string.demo_streaming_title,
            summaryRes = R.string.demo_streaming_summary,
            fixtureRes = R.raw.sample_streaming_fundamentals,
            replayProfile = SampleReplaySpeed.Slow.profile,
        ),
        SampleDemo(
            demoId = "typography-theme",
            category = SampleCategory.Featured,
            titleRes = R.string.demo_typography_title,
            summaryRes = R.string.demo_typography_summary,
            fixtureRes = R.raw.sample_typography_theme,
        ),
        SampleDemo(
            demoId = "compatibility",
            category = SampleCategory.Featured,
            titleRes = R.string.demo_compatibility_title,
            summaryRes = R.string.demo_compatibility_summary,
            fixtureRes = R.raw.sample_compatibility,
        ),
        SampleDemo(
            demoId = "lists-quotes",
            category = SampleCategory.Markdown,
            titleRes = R.string.demo_lists_title,
            summaryRes = R.string.demo_lists_summary,
            fixtureRes = R.raw.sample_lists_quotes,
        ),
        SampleDemo(
            demoId = "code-blocks",
            category = SampleCategory.Markdown,
            titleRes = R.string.demo_code_title,
            summaryRes = R.string.demo_code_summary,
            fixtureRes = R.raw.sample_code_blocks,
        ),
        SampleDemo(
            demoId = "tables",
            category = SampleCategory.Markdown,
            titleRes = R.string.demo_tables_title,
            summaryRes = R.string.demo_tables_summary,
            fixtureRes = R.raw.sample_tables,
        ),
        SampleDemo(
            demoId = "math",
            category = SampleCategory.Markdown,
            titleRes = R.string.demo_math_title,
            summaryRes = R.string.demo_math_summary,
            fixtureRes = R.raw.sample_math,
        ),
        SampleDemo(
            demoId = "images",
            category = SampleCategory.Markdown,
            titleRes = R.string.demo_images_title,
            summaryRes = R.string.demo_images_summary,
            fixtureRes = R.raw.sample_images,
        ),
        SampleDemo(
            demoId = "selection-copy",
            category = SampleCategory.Markdown,
            titleRes = R.string.demo_selection_title,
            summaryRes = R.string.demo_selection_summary,
            fixtureRes = R.raw.sample_selection_copy,
        ),
        SampleDemo(
            demoId = "long-plain",
            category = SampleCategory.LongDocuments,
            titleRes = R.string.demo_long_plain_title,
            summaryRes = R.string.demo_long_plain_summary,
            fixtureRes = R.raw.sample_long_plain,
            minimumCharacters = 50_000,
            replayProfile = SampleReplaySpeed.Fast.profile,
        ),
        SampleDemo(
            demoId = "long-rich",
            category = SampleCategory.LongDocuments,
            titleRes = R.string.demo_long_rich_title,
            summaryRes = R.string.demo_long_rich_summary,
            fixtureRes = R.raw.sample_long_rich,
            minimumCharacters = 12_000,
            replayProfile = SampleReplaySpeed.Fast.profile,
        ),
    )

    private val byId = demos.associateBy(SampleDemo::demoId)

    fun find(demoId: String?): SampleDemo? = demoId?.let(byId::get)
}

internal fun expandFixture(seed: String, minimumCharacters: Int): String {
    if (minimumCharacters <= 0 || seed.length >= minimumCharacters) return seed
    return buildString(minimumCharacters + seed.length) {
        var section = 1
        while (length < minimumCharacters) {
            if (isNotEmpty()) append("\n\n")
            append(seed.replace("{{section}}", section.toString()))
            section += 1
        }
    }
}

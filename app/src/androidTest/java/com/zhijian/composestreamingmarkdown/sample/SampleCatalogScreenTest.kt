package com.zhijian.composestreamingmarkdown.sample

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.zhijian.composestreamingmarkdown.ui.theme.ComposeStreamingMarkdownTheme
import org.junit.Rule
import org.junit.Test

class SampleCatalogScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun catalogExposesEveryDemoAndSupportsBackNavigation() {
        composeRule.setContent {
            ComposeStreamingMarkdownTheme {
                SampleApp()
            }
        }

        SampleCatalog.demos.forEach { demo ->
            scrollToDemo(demo)
        }

        val firstDemo = SampleCatalog.demos.first()
        scrollToDemo(firstDemo)
        composeRule.onNodeWithTag("$SAMPLE_DEMO_ROW_PREFIX${firstDemo.demoId}")
            .performClick()
        composeRule.onNodeWithTag("$SAMPLE_DETAIL_PREFIX${firstDemo.demoId}").assertExists()
        composeRule.onNodeWithTag(SAMPLE_BACK_TAG).performClick()
        composeRule.onNodeWithTag(SAMPLE_CATALOG_TAG).assertExists()
    }

    private fun scrollToDemo(demo: SampleDemo) {
        val demoTag = "$SAMPLE_DEMO_ROW_PREFIX${demo.demoId}"
        composeRule.onNodeWithTag(SAMPLE_CATALOG_TAG)
            .performScrollToNode(hasTestTag(demoTag))
        composeRule.onNodeWithTag(demoTag).assertExists()
    }
}

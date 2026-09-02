package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.sp
import com.zhijian.composestreamingmarkdown.core.MarkdownListKind
import com.zhijian.composestreamingmarkdown.core.TaskListState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTypographyTest {
    @Test
    fun `heading derives font size line height and balanced break from scaled size`() {
        val theme = MarkdownTheme()
        val style = theme.headingStyle(
            base = TextStyle(fontSize = 17.sp, lineHeight = 26.sp),
            level = 1,
        )

        assertEquals(29.75f, style.fontSize.value, 0.0001f)
        assertEquals(37.1875f, style.lineHeight.value, 0.0001f)
        assertEquals(LineBreak.Heading, style.lineBreak)
    }

    @Test
    fun `all heading levels produce finite positive font size and line height`() {
        val theme = MarkdownTheme()

        (1..6).forEach { level ->
            val style = theme.headingStyle(TextStyle(fontSize = 17.sp), level)
            assertTrue(style.fontSize.value.isFinite() && style.fontSize.value > 0f)
            assertTrue(style.lineHeight.value.isFinite() && style.lineHeight.value > 0f)
            assertEquals(
                style.fontSize.value * theme.headingLineHeightMultiplier,
                style.lineHeight.value,
                0.0001f,
            )
        }
    }

    @Test
    fun `block actions optically match compact metadata`() {
        val theme = MarkdownTheme()
        val base = TextStyle(fontSize = 16.sp, lineHeight = 24.sp)
        val chrome = theme.blockChromeTextStyle(base)
        val action = theme.blockActionTextStyle(base)

        assertEquals(14f, chrome.fontSize.value, 0.0001f)
        assertEquals(21f, chrome.lineHeight.value, 0.0001f)
        assertEquals(chrome.fontSize.value, action.fontSize.value, 0.0001f)
        assertEquals(chrome.lineHeight.value, action.lineHeight.value, 0.0001f)
    }

    @Test
    fun `ordered markers are generated continuously from the list start`() {
        val theme = MarkdownTheme()

        assertEquals("9.", theme.marker(MarkdownListKind.Ordered, 9, 0, 0))
        assertEquals("10.", theme.marker(MarkdownListKind.Ordered, 9, 1, 0))
        assertEquals("100.", theme.marker(MarkdownListKind.Ordered, 99, 1, 0))
    }

    @Test
    fun `unordered markers cycle by nesting depth and task state has priority`() {
        val theme = MarkdownTheme()

        assertEquals("•", theme.marker(MarkdownListKind.Unordered, 1, 0, 0))
        assertEquals("◦", theme.marker(MarkdownListKind.Unordered, 1, 0, 1))
        assertEquals("▪", theme.marker(MarkdownListKind.Unordered, 1, 0, 2))
        assertEquals("•", theme.marker(MarkdownListKind.Unordered, 1, 0, 3))
        assertEquals(
            "☑",
            theme.marker(
                MarkdownListKind.Ordered,
                40,
                2,
                0,
                TaskListState.Checked,
            ),
        )
        assertEquals(
            "☐",
            theme.marker(
                MarkdownListKind.Unordered,
                1,
                0,
                2,
                TaskListState.Unchecked,
            ),
        )
    }

    @Test
    fun `list marker style is always strongly left to right`() {
        val body = TextStyle(textDirection = TextDirection.ContentOrRtl)

        assertEquals(TextDirection.Ltr, body.asListMarkerStyle().textDirection)
    }

    private fun MarkdownTheme.marker(
        kind: MarkdownListKind,
        start: Int,
        index: Int,
        depth: Int,
        taskState: TaskListState = TaskListState.NotTask,
    ): String = listMarkerText(
        listKind = kind,
        startNumber = start,
        itemIndex = index,
        nestingDepth = depth,
        taskState = taskState,
    )
}

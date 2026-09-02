package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle

@Composable
internal fun MarkdownBlockAction(
    label: String,
    accessibilityLabel: String,
    theme: MarkdownTheme,
    textStyle: TextStyle,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(theme.blockActionCornerRadius)
    BasicText(
        text = label,
        modifier = modifier
            .clip(shape)
            .background(theme.blockActionBackground)
            .clickable(
                role = Role.Button,
                onClick = onClick,
            )
            .padding(
                horizontal = theme.blockActionHorizontalPadding,
                vertical = theme.blockActionVerticalPadding,
            )
            .semantics {
                contentDescription = accessibilityLabel
            },
        style = theme.blockActionTextStyle(textStyle),
    )
}

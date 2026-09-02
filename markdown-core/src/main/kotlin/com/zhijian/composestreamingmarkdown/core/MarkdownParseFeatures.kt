package com.zhijian.composestreamingmarkdown.core

enum class MarkdownMathSyntax {
    Disabled,
    SwiftCompatible,
    LlmCompatible,
}

data class MarkdownParseFeatures(
    val tables: Boolean = true,
    val blockImages: Boolean = true,
    val math: MarkdownMathSyntax = MarkdownMathSyntax.LlmCompatible,
)

data class MarkdownParseLimits(
    val maxTableCells: Int = 2_000,
    val maxTableColumns: Int = 64,
    val maxMathExpressions: Int = 256,
    val maxMathExpressionLength: Int = 16_384,
) {
    init {
        require(maxTableCells > 0) { "maxTableCells must be positive" }
        require(maxTableColumns > 0) { "maxTableColumns must be positive" }
        require(maxMathExpressions > 0) { "maxMathExpressions must be positive" }
        require(maxMathExpressionLength > 0) { "maxMathExpressionLength must be positive" }
    }
}

package com.zhijian.composestreamingmarkdown.stability

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

data class StabilityCorpusCase(
    val id: String,
    val sourceSha256: String,
    val markdown: String,
    val tags: Set<StabilityTag>,
    val validity: StabilityCaseValidity,
    val origin: StabilityCaseOrigin,
) {
    init {
        require(id.matches(StableIdPattern)) { "Invalid corpus ID" }
        require(sourceSha256 == markdown.sha256()) { "Corpus SHA-256 does not match source" }
        require(tags.isNotEmpty()) { "A corpus case must declare at least one tag" }
    }
}

enum class StabilityTag {
    CommonMark,
    Gfm,
    Ambiguous,
    InvalidSyntax,
    StructureRewrite,
    Fence,
    LooseList,
    Quote,
    Table,
    Unicode,
    Cjk,
    Rtl,
    Combining,
    Emoji,
    LongLine,
    DeepNesting,
    DenseInline,
    Image,
    Link,
    Code,
    Math,
    CrossNested,
    Lifecycle,
}

enum class StabilityCaseValidity {
    Valid,
    IntentionallyMalformed,
    Mixed,
}

enum class StabilityCaseOrigin {
    CuratedBootstrap,
    MinimizedRegression,
}

data class StreamingReplayPlan(
    val transport: ReplayTransport,
    val chunking: ReplayChunking,
    val cadenceMillis: Int,
    val finalization: ReplayFinalization,
    val lifecycleSteps: List<ReplayLifecycleStep>,
    val seed: Long,
    val sourceMutation: ReplaySourceMutation = ReplaySourceMutation.Identity,
) {
    init {
        require(cadenceMillis in SupportedCadences) { "Unsupported replay cadence" }
    }

    val id: String
        get() = listOf(
            transport.name,
            chunking.name,
            cadenceMillis,
            finalization.name,
            lifecycleSteps.joinToString("+") { it.name },
            sourceMutation.name,
            seed,
        ).joinToString(":").sha256().take(16)
}

enum class ReplayTransport {
    Append,
    PrefixSnapshot,
    NonPrefixReplace,
}

enum class ReplayChunking {
    Utf16Unit,
    Fixed3,
    Fixed16,
    Fixed48,
    LocalizedGrapheme,
    MarkdownDelimiter,
    Newline,
    SurrogateAndCombiningBoundary,
}

enum class ReplayFinalization {
    Complete,
    Cancel,
    Reset,
    CompleteThenReset,
    SessionSwitch,
}

enum class ReplayLifecycleStep {
    None,
    ResetMidStream,
    CancelMidStream,
    SessionSwitchMidStream,
    SelectWhileStreaming,
    BackgroundAndResume,
}

enum class ReplaySourceMutation {
    Identity,
    LfToCrlf,
    LfToCr,
    DeleteDelimiter,
    DuplicateDelimiter,
    EscapeDelimiter,
    InsertBlankLine,
    ChangeIndentation,
    ExtendFence,
    ChangeListMarker,
    Expand1K,
    Expand10K,
    Expand50K,
    Expand64K,
}

data class StabilityVerificationFailure(
    val caseId: String,
    val replayPlanId: String,
    val category: StabilityFailureCategory,
    val parser: StabilityParserKind? = null,
    val structuralFingerprint: String? = null,
)

enum class StabilityFailureCategory {
    InvalidUtf16Range,
    DuplicateBlockId,
    SourceLengthMismatch,
    StreamStaticMismatch,
    PublicSubsetParserMismatch,
    UnsupportedFallbackMismatch,
    StaleRevision,
    CharacterLoss,
    ParserFailure,
    Timeout,
    WorkerCrash,
}

enum class StabilityParserKind {
    JetBrains,
    CommonMark,
}

internal val SupportedCadences = setOf(0, 8, 20, 64, 200)
private val StableIdPattern = Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}")

internal fun String.sha256(): String = MessageDigest.getInstance("SHA-256")
    .digest(toByteArray(StandardCharsets.UTF_8))
    .joinToString("") { byte -> "%02x".format(byte) }

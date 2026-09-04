# ComposeStreamingMarkdown

[简体中文](README.md)

A streaming Markdown renderer for Android Jetpack Compose. It lays out the final text as content arrives and reveals only the new ranges, avoiding the line-break and height changes caused by a typewriter effect.

- Static and streaming content use the same parsing and rendering APIs
- Paragraphs, lists, quotes, code, tables, images, and math are supported
- Stable content does not replay its animation when the tail grows
- Image loading, navigation, copy actions, and external URIs remain under host control

## Contents

- [Demos](#demos)
- [Markdown support](#markdown-support)
- [Installation](#installation)
- [Quick start](#quick-start)
- [Streaming input](#streaming-input)
- [Customization](#customization)
- [Modules](#modules)
- [Known limitations](#known-limitations)
- [Development](#development)
- [License](#license)

## Demos

Click a preview to play the recording. The Sample app was recorded on an OPPO Find X8s; the videos are H.264, 1080×2160, 30fps, with no audio.

### Long rich document

<p align="center">
  <a href="docs/media/demos/long-rich.mp4">
    <img src="docs/media/demos/posters/long-rich.jpg" width="360" alt="Streaming a long rich Markdown document">
  </a>
</p>

<table>
  <tr>
    <td width="50%">
      <h3>Streaming fundamentals</h3>
      <a href="docs/media/demos/streaming-fundamentals.mp4"><img src="docs/media/demos/posters/streaming-fundamentals.jpg" alt="Streaming Markdown fundamentals"></a>
    </td>
    <td width="50%">
      <h3>Typography and theme</h3>
      <a href="docs/media/demos/typography-theme.mp4"><img src="docs/media/demos/posters/typography-theme.jpg" alt="Markdown typography and theme"></a>
    </td>
  </tr>
  <tr>
    <td>
      <h3>Compatibility</h3>
      <a href="docs/media/demos/compatibility.mp4"><img src="docs/media/demos/posters/compatibility.jpg" alt="Unicode, CJK, and RTL compatibility"></a>
    </td>
    <td>
      <h3>Lists and quotes</h3>
      <a href="docs/media/demos/lists-quotes.mp4"><img src="docs/media/demos/posters/lists-quotes.jpg" alt="Markdown lists and quotes"></a>
    </td>
  </tr>
  <tr>
    <td>
      <h3>Code blocks</h3>
      <a href="docs/media/demos/code-blocks.mp4"><img src="docs/media/demos/posters/code-blocks.jpg" alt="Markdown code blocks"></a>
    </td>
    <td>
      <h3>Tables</h3>
      <a href="docs/media/demos/tables.mp4"><img src="docs/media/demos/posters/tables.jpg" alt="Markdown tables"></a>
    </td>
  </tr>
  <tr>
    <td>
      <h3>Math</h3>
      <a href="docs/media/demos/math.mp4"><img src="docs/media/demos/posters/math.jpg" alt="Markdown math"></a>
    </td>
    <td>
      <h3>Images</h3>
      <a href="docs/media/demos/images.mp4"><img src="docs/media/demos/posters/images.jpg" alt="Markdown images"></a>
    </td>
  </tr>
  <tr>
    <td>
      <h3>Selection and copy</h3>
      <a href="docs/media/demos/selection-copy.mp4"><img src="docs/media/demos/posters/selection-copy.jpg" alt="Markdown text selection and copy"></a>
    </td>
    <td>
      <h3>Long plain document</h3>
      <a href="docs/media/demos/long-plain.mp4"><img src="docs/media/demos/posters/long-plain.jpg" alt="Long plain Markdown document"></a>
    </td>
  </tr>
</table>

The recordings can be reproduced with [`scripts/record-sample-demos.sh`](scripts/record-sample-demos.sh).

## Markdown support

### Supported

- [x] H1–H6, paragraphs, soft and hard line breaks, and thematic breaks
- [x] Strong, emphasis, strikethrough, inline code, links, and automatic links
- [x] Ordered, unordered, nested, and read-only task lists
- [x] Quotes, fenced and indented code blocks, language labels, and code copy
- [x] GFM tables, alignment, horizontal scrolling, and Markdown/TSV copy
- [x] Block images, loading and error states, retry, and host click callbacks
- [x] `$...$`, `$$...$$`, `\(...\)`, and `\[...\]` math
- [x] Text selection, full-document snapshots, and reduced motion

### Not yet supported

- [ ] Raw HTML rendering
- [ ] Inline images
- [ ] Complete reference-definition presentation
- [ ] A built-in image viewer, save, or share flow
- [ ] Table editing and download

Unsupported or unsafe content falls back to readable text where possible.

## Installation

ComposeStreamingMarkdown is published through JitPack. Add the repository to `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven(url = "https://jitpack.io")
    }
}
```

Add the Compose renderer and one parser to your application module:

```kotlin
dependencies {
    implementation("com.github.Merpyzf.ComposeStreamingMarkdown:markdown-compose:0.1.1")
    implementation("com.github.Merpyzf.ComposeStreamingMarkdown:markdown-parser-jetbrains:0.1.1")
}
```

Image loading, math rendering, and the commonmark-java parser are optional:

```kotlin
dependencies {
    implementation("com.github.Merpyzf.ComposeStreamingMarkdown:markdown-image-coil:0.1.1")
    implementation("com.github.Merpyzf.ComposeStreamingMarkdown:markdown-math-katex:0.1.1")
    implementation("com.github.Merpyzf.ComposeStreamingMarkdown:markdown-parser-commonmark:0.1.1")
}
```

`markdown-core` and `markdown-parser-extensions` are brought in transitively and usually do not need to be declared directly.

The current release requires:

- Android `minSdk 26`
- Android `compileSdk 37`
- JDK 21 to build
- A consumer toolchain that can read Java 17 bytecode

You can also clone the repository to build the Sample app:

```bash
git clone https://github.com/Merpyzf/ComposeStreamingMarkdown.git
cd ComposeStreamingMarkdown
./gradlew :app:assembleDebug
```

## Quick start

Use one `StreamingMarkdownSession` for the lifetime of one Markdown document:

```kotlin
@Composable
fun MarkdownContent(markdown: String) {
    val scope = rememberCoroutineScope()
    val parserFactory = remember { JetBrainsMarkdownParserFactory() }
    val session = remember(parserFactory, scope) {
        StreamingMarkdownSession(
            parserFactory = parserFactory,
            parentScope = scope,
        )
    }
    val state by session.state.collectAsState()

    DisposableEffect(session) {
        onDispose(session::close)
    }

    LaunchedEffect(session, markdown) {
        session.submit(MarkdownUpdate.Reset)
        session.submit(MarkdownUpdate.ReplaceSnapshot(markdown))
        session.submit(MarkdownUpdate.Complete)
    }

    StreamingMarkdownDocument(state = state)
}
```

## Streaming input

Submit chunks in arrival order. The Session stores the complete source before it coalesces parser work, so accepted characters are not lost.

```kotlin
session.submit(MarkdownUpdate.Reset)
chunks.collect { chunk ->
    session.submit(MarkdownUpdate.Append(chunk))
}
session.submit(MarkdownUpdate.Complete)
```

Use `ReplaceSnapshot` for a complete source snapshot. `Reset`, `Complete`, and closing the Session control the document lifetime.

## Customization

`MarkdownTheme` controls typography and colors. `MarkdownInteractionHandler` returns links, images, and copy actions to the host app:

```kotlin
StreamingMarkdownDocument(
    state = state,
    theme = MarkdownTheme(
        linkColor = Color.Black,
        quoteBarColor = Color.Black.copy(alpha = 0.72f),
        codeBlockCornerRadius = 2.dp,
    ),
    interactionHandler = object : MarkdownInteractionHandler {
        override fun onLinkClick(link: MarkdownLink) {
            openTrustedDestination(link.destination)
        }
    },
)
```

## Modules

| Module | Purpose |
|---|---|
| `markdown-core` | Streaming input, immutable documents, diffing, and motion intent |
| `markdown-compose` | Compose rendering, themes, selection, reveal, and follow behavior |
| `markdown-parser-jetbrains` | The default JetBrains Markdown parser |
| `markdown-parser-commonmark` | An explicitly selected commonmark-java parser |
| `markdown-parser-extensions` | Pure Kotlin extensions such as math scanning |
| `markdown-image-coil` | Optional Coil image loading |
| `markdown-math-katex` | Offline KaTeX rendering from packaged assets |

The public API of `markdown-core` does not expose third-party ASTs, Android text objects, or Compose text objects.

## Known limitations

- Remote images are disabled by default. Hosts may choose an HTTPS host allowlist or explicitly allow HTTP/HTTPS images from any valid host and provide a private loader; both policies are revalidated for the initial request and every redirect.
- KaTeX runs only from packaged APK assets and does not use a CDN.
- JetBrains and commonmark parsers never switch automatically within a Session.
- Very long single paragraphs and large tables can be expensive to lay out and draw.
- High-refresh-rate performance depends on document structure and host layout; test with representative content.

See [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) for dependency licenses.

## Development

Use the repository Gradle Wrapper:

```bash
./gradlew :markdown-core:test
./gradlew :markdown-parser-jetbrains:test
./gradlew :markdown-parser-commonmark:test
./gradlew :markdown-parser-extensions:test
./gradlew :markdown-compose:testDebugUnitTest
./gradlew :markdown-image-coil:testDebugUnitTest
./gradlew :app:testDebugUnitTest :app:lintDebug
```

Performance conclusions should come from profileable builds on physical devices, not Debug frame rate.

## License

ComposeStreamingMarkdown is available under the [Apache License 2.0](LICENSE).

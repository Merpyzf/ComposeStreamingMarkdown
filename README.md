# ComposeStreamingMarkdown

[English](README.en.md)

面向 Android Jetpack Compose 的流式 Markdown 渲染库。它在文本持续到达时立即确定最终排版，只让新增内容渐显，避免打字机效果反复改变换行和页面高度。

- 静态文本和流式文本使用同一套解析与渲染 API
- 支持段落、列表、引用、代码、表格、图片和数学公式
- 已稳定的内容不会因为尾部追加而重新播放动画
- 图片加载、链接跳转、复制和外部导航由宿主应用控制

## 目录

- [演示](#演示)
- [Markdown 支持](#markdown-支持)
- [安装](#安装)
- [快速开始](#快速开始)
- [流式输入](#流式输入)
- [自定义](#自定义)
- [模块](#模块)
- [已知限制](#已知限制)
- [开发](#开发)
- [许可证](#许可证)

## 演示

点击预览图播放录屏。以下内容由 Sample 应用在 OPPO Find X8s 上录制，成片为 H.264、1080×2160、30fps、无音轨。

### 超长混合文档

<p align="center">
  <a href="docs/media/demos/long-rich.mp4">
    <img src="docs/media/demos/posters/long-rich.jpg" width="360" alt="超长混合 Markdown 文档流式渲染演示">
  </a>
</p>

<table>
  <tr>
    <td width="50%">
      <h3>流式基础</h3>
      <a href="docs/media/demos/streaming-fundamentals.mp4"><img src="docs/media/demos/posters/streaming-fundamentals.jpg" alt="流式 Markdown 基础演示"></a>
    </td>
    <td width="50%">
      <h3>字体与主题</h3>
      <a href="docs/media/demos/typography-theme.mp4"><img src="docs/media/demos/posters/typography-theme.jpg" alt="Markdown 字体与主题演示"></a>
    </td>
  </tr>
  <tr>
    <td>
      <h3>兼容性</h3>
      <a href="docs/media/demos/compatibility.mp4"><img src="docs/media/demos/posters/compatibility.jpg" alt="Unicode、CJK 与 RTL 兼容性演示"></a>
    </td>
    <td>
      <h3>列表与引用</h3>
      <a href="docs/media/demos/lists-quotes.mp4"><img src="docs/media/demos/posters/lists-quotes.jpg" alt="Markdown 列表与引用演示"></a>
    </td>
  </tr>
  <tr>
    <td>
      <h3>代码块</h3>
      <a href="docs/media/demos/code-blocks.mp4"><img src="docs/media/demos/posters/code-blocks.jpg" alt="Markdown 代码块演示"></a>
    </td>
    <td>
      <h3>表格</h3>
      <a href="docs/media/demos/tables.mp4"><img src="docs/media/demos/posters/tables.jpg" alt="Markdown 表格演示"></a>
    </td>
  </tr>
  <tr>
    <td>
      <h3>数学公式</h3>
      <a href="docs/media/demos/math.mp4"><img src="docs/media/demos/posters/math.jpg" alt="Markdown 数学公式演示"></a>
    </td>
    <td>
      <h3>图片</h3>
      <a href="docs/media/demos/images.mp4"><img src="docs/media/demos/posters/images.jpg" alt="Markdown 图片演示"></a>
    </td>
  </tr>
  <tr>
    <td>
      <h3>选择与复制</h3>
      <a href="docs/media/demos/selection-copy.mp4"><img src="docs/media/demos/posters/selection-copy.jpg" alt="Markdown 文本选择与复制演示"></a>
    </td>
    <td>
      <h3>超长纯文本文档</h3>
      <a href="docs/media/demos/long-plain.mp4"><img src="docs/media/demos/posters/long-plain.jpg" alt="超长纯文本 Markdown 文档演示"></a>
    </td>
  </tr>
</table>

## Markdown 支持

### 已支持

- [x] H1–H6、段落、软换行、硬换行和分割线
- [x] 粗体、斜体、删除线、行内代码、链接和自动链接
- [x] 有序列表、无序列表、嵌套列表和只读任务列表
- [x] 引用、围栏代码块、缩进代码块、语言标签和代码复制
- [x] GFM 表格、列对齐、横向滚动和 Markdown/TSV 复制
- [x] 块级图片、加载状态、失败重试和宿主点击回调
- [x] `$...$`、`$$...$$`、`\(...\)` 和 `\[...\]` 数学公式
- [x] 文本选择、全文快照和减少动态效果

### 暂不支持

- [ ] 原始 HTML 渲染
- [ ] 行内图片
- [ ] 完整的引用定义展示
- [ ] 内置图片查看器、保存和分享
- [ ] 表格编辑与下载

不支持或不安全的内容会尽量回退为可读文本。

## 安装

ComposeStreamingMarkdown 通过 JitPack 发布。先在 `settings.gradle.kts` 中添加仓库：

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven(url = "https://jitpack.io")
    }
}
```

然后在应用模块中添加 Compose 渲染器和一个解析器：

```kotlin
dependencies {
    implementation("com.github.Merpyzf.ComposeStreamingMarkdown:markdown-compose:0.1.1")
    implementation("com.github.Merpyzf.ComposeStreamingMarkdown:markdown-parser-jetbrains:0.1.1")
}
```

图片、数学公式和 commonmark-java 解析器可以按需添加：

```kotlin
dependencies {
    implementation("com.github.Merpyzf.ComposeStreamingMarkdown:markdown-image-coil:0.1.1")
    implementation("com.github.Merpyzf.ComposeStreamingMarkdown:markdown-math-katex:0.1.1")
    implementation("com.github.Merpyzf.ComposeStreamingMarkdown:markdown-parser-commonmark:0.1.1")
}
```

`markdown-core` 和 `markdown-parser-extensions` 会通过上述模块传递引入，通常不需要单独声明。

当前版本要求：

- Android `minSdk 26`
- Android `compileSdk 37`
- JDK 21 构建环境
- 消费端能够读取 Java 17 字节码

也可以克隆仓库并构建 Sample：

```bash
git clone https://github.com/Merpyzf/ComposeStreamingMarkdown.git
cd ComposeStreamingMarkdown
./gradlew :app:assembleDebug
```

## 快速开始

一个 `StreamingMarkdownSession` 对应一份 Markdown 文档的生命周期：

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

## 流式输入

增量文本按到达顺序提交。Session 会先保存完整源码，再合并可以被新版覆盖的解析工作，因此不会丢失已接收字符。

```kotlin
session.submit(MarkdownUpdate.Reset)
chunks.collect { chunk ->
    session.submit(MarkdownUpdate.Append(chunk))
}
session.submit(MarkdownUpdate.Complete)
```

除了 `Append`，还可以使用 `ReplaceSnapshot` 替换完整快照，并通过 `Reset`、`Complete` 或关闭 Session 管理文档生命周期。

## 自定义

`MarkdownTheme` 控制排版和颜色；链接、图片与复制操作通过 `MarkdownInteractionHandler` 交给宿主应用：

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

## 模块

| 模块 | 用途 |
|---|---|
| `markdown-core` | 流式输入、不可变文档、差异计算和动效意图 |
| `markdown-compose` | Compose 渲染、主题、选择、渐显和滚动跟随 |
| `markdown-parser-jetbrains` | 默认的 JetBrains Markdown 解析器 |
| `markdown-parser-commonmark` | 可显式选择的 commonmark-java 解析器 |
| `markdown-parser-extensions` | 数学扫描等纯 Kotlin 扩展 |
| `markdown-image-coil` | 可选的 Coil 图片加载 |
| `markdown-math-katex` | 从 APK 资源运行的离线 KaTeX 渲染 |

`markdown-core` 的公共 API 不暴露第三方 AST、Android 文本对象或 Compose 文本对象。

## 已知限制

- 远程图片默认关闭。宿主可以选择 HTTPS 域名白名单，或显式启用任意有效主机的 HTTP/HTTPS 图片，并提供私有加载器；两种策略都会在首次请求和每次重定向时重新校验地址。
- KaTeX 只从 APK 内资源运行，不使用 CDN。
- JetBrains 与 commonmark 解析器不会在同一个 Session 中自动切换。
- 超长单段落和大型表格可能带来明显的排版与绘制开销。
- 高刷新率设备上的流畅度取决于文档结构和宿主布局，接入时应使用真实内容测试。

依赖许可证见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。

## 开发

使用仓库中的 Gradle Wrapper：

```bash
./gradlew :markdown-core:test
./gradlew :markdown-parser-jetbrains:test
./gradlew :markdown-parser-commonmark:test
./gradlew :markdown-parser-extensions:test
./gradlew :markdown-compose:testDebugUnitTest
./gradlew :markdown-image-coil:testDebugUnitTest
./gradlew :app:testDebugUnitTest :app:lintDebug
```

涉及性能的结论应使用 profileable 构建和真机，不以 Debug 帧率代替。

## 许可证

ComposeStreamingMarkdown 使用 [Apache License 2.0](LICENSE)。

# Third-party notices

ComposeStreamingMarkdown 当前直接使用以下第三方库。各依赖仍受其原始许可证约束；本文件不替代依赖包内附带的许可证正文。

| 依赖 | 版本 | 用途 | 许可证 | 项目地址 |
|---|---:|---|---|---|
| JetBrains Markdown | 0.7.9 | GFM 解析与流式 stable/unstable AST | Apache License 2.0 | <https://github.com/JetBrains/markdown> |
| commonmark-java | 0.30.0 | 显式规范解析 fallback 与 GFM 扩展 | BSD 2-Clause | <https://github.com/commonmark/commonmark-java> |
| Highlights | 1.1.0 | 纯 Kotlin 代码语法高亮 | Apache License 2.0 | <https://github.com/SnipMeDev/Highlights> |
| Coil | 3.6.0 | 可选图片加载、Compose 展示、OkHttp 网络和 SVG 解码 | Apache License 2.0 | <https://github.com/coil-kt/coil> |
| OkHttp | 4.12.0 | Coil 可选网络图片适配器的传递依赖 | Apache License 2.0 | <https://github.com/square/okhttp> |
| kotlinx.serialization JSON | 1.9.0 | Sample 内请求与 SSE JSON Tree 解析 | Apache License 2.0 | <https://github.com/Kotlin/kotlinx.serialization> |
| KaTeX | 0.18.4 | 可选离线数学公式排版及字体 | MIT | <https://github.com/KaTeX/KaTeX> |
| AndroidX WebKit | 1.17.0 | 本地 KaTeX 资源加载与 WebView 安全适配 | Apache License 2.0 | <https://developer.android.com/jetpack/androidx/releases/webkit> |

commonmark-java 的直接扩展包括 `commonmark-ext-autolink`、`commonmark-ext-gfm-strikethrough`、`commonmark-ext-task-list-items` 与 `commonmark-ext-gfm-tables`，版本均为 0.30.0，并沿用该项目的 BSD 2-Clause 许可证。Autolink 扩展还会传递依赖 `org.nibor.autolink:autolink`；发布制品应保留 Gradle 解析得到的完整传递依赖许可证清单。

KaTeX 官方发布包的 MIT 许可证、来源和校验信息保存在
`markdown-math-katex/src/main/resources/third-party/katex/`。当前纳入的 0.18.4 tarball SHA-256 为
`0090b1ebccc77d1402ec95e85ee539e1da514d6cd6934156c00baf39dcb0e3aa`，APK 只打包其 `dist/katex.min.js`、`dist/katex.min.css` 与 `dist/fonts/*`。

Coil 的可选网络图片适配器会使用 OkHttp 及其运行时依赖。正式发布前仍应从最终 Gradle 依赖图生成完整许可证清单；本表只列仓库直接声明的组件。

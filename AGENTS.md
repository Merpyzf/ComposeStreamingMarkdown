# AGENTS.md — ComposeStreamingMarkdown

> 本文件适用于仓库根目录及其所有子目录。除非用户在当前任务中明确覆盖，否则应优先遵守这里的项目约束。

## 1. 项目使命

ComposeStreamingMarkdown 是一次三方库迁移工程：将本机
`/Users/wangke/WorkSpace/Xcode/SwiftStreamingMarkdown` 中基于 SwiftUI/UIKit 的流式 Markdown 渲染能力迁移到 Android Jetpack Compose。

迁移目标不是逐行翻译 Swift，而是在 Compose 技术栈中保持以下行为与体验一致，并建立可长期演进的库架构：

- Markdown 内容能够从静态文本和持续增长的流式文本中渲染；
- 更新中的文本具有与 Swift 版本一致的渐显节奏；
- 高频追加时，已稳定内容尽量不重新解析、不重新组装、不重组；
- Block、Inline、主题、交互和渲染后端均可持续扩展；
- 核心领域模型不被任何第三方 Markdown AST、Android `Spannable` 或 Compose `AnnotatedString` 绑死。

### 行为基准仓库

SwiftStreamingMarkdown 是当前迁移工作的行为基准和测试样本来源。默认只读：

- 未经用户明确要求，不修改 Swift 仓库；
- 不在 Swift 仓库创建提交、分支或生成文件；
- 需要确认行为时，以当前 Swift 源码和测试为准，不凭 README 或记忆猜测；
- Compose 可以采用不同实现，只要外部语义、视觉节奏和交互体验对齐；
- 若本文件描述与当前 Swift 源码不一致，应先报告差异，再决定是否更新迁移契约。

关键参考文件：

| 能力 | Swift 参考文件 |
|---|---|
| 静态与流式入口 | `/Users/wangke/WorkSpace/Xcode/SwiftStreamingMarkdown/Sources/MarkdownText/StreamedMarkdownView.swift` |
| 解析入口与流水线 | `/Users/wangke/WorkSpace/Xcode/SwiftStreamingMarkdown/Sources/MarkdownText/Parser/MarkdownParser.swift` |
| AST 解析与重写 | `/Users/wangke/WorkSpace/Xcode/SwiftStreamingMarkdown/Sources/MarkdownText/Parser/MarkdownParserImpl.swift` |
| 可渲染文档模型 | `/Users/wangke/WorkSpace/Xcode/SwiftStreamingMarkdown/Sources/MarkdownText/Models/RenderableDocument.swift` |
| Block 类型 | `/Users/wangke/WorkSpace/Xcode/SwiftStreamingMarkdown/Sources/MarkdownText/Models/MarkdownRenderable.swift` |
| Block 渲染分发 | `/Users/wangke/WorkSpace/Xcode/SwiftStreamingMarkdown/Sources/MarkdownText/UI/BlockView.swift` |
| Block 标识机制 | `/Users/wangke/WorkSpace/Xcode/SwiftStreamingMarkdown/Sources/MarkdownText/Models/Markup+ID.swift` |
| 段落更新与动画 | `/Users/wangke/WorkSpace/Xcode/SwiftStreamingMarkdown/Sources/MarkdownText/UI/Paragraph/UIKit/ParagraphUIView.swift` |
| 动画参数与插值 | `/Users/wangke/WorkSpace/Xcode/SwiftStreamingMarkdown/Sources/MarkdownText/UI/Paragraph/ParagraphAnimation.swift` |
| 分词辅助逻辑 | `/Users/wangke/WorkSpace/Xcode/SwiftStreamingMarkdown/Sources/MarkdownText/Utilities/NSAttributedString+.swift` |
| iOS 18 文本过渡 | `/Users/wangke/WorkSpace/Xcode/SwiftStreamingMarkdown/Sources/MarkdownText/TextTransition/FadeInTextTransition.swift` |

## 2. 当前仓库状态

当前仓库已经进入核心动效基建建设，不再是最小模板或单一 PoC 工程：

- 已建立纯 Kotlin `:markdown-core`、Android Compose `:markdown-compose` 与示例 `:app`；
- 包名与 namespace 为 `com.zhijian.composestreamingmarkdown`；
- `minSdk = 26`，`targetSdk = 36`，`compileSdk = 37`；
- 当前使用 AGP 9.3.2、Kotlin 2.3.21、Compose BOM 2026.08.00 / Foundation 1.12.0；
- `:markdown-core` 已承载流式输入、不可变文档、diff、语义动效意图、latest-only 解析调度和可配置呈现节拍；
- `:markdown-compose` 已承载 `RevealLedger`、Legacy/Exact Mask/TextView/DynamicLayout 可替换渐显后端、Block 注册表和宿主可复用的自动跟随状态机；
- `:app` 是正式基建的聊天场景示例，旧 `:app/poc` 只保留为历史行为证据；
- `:macrobenchmark` 已建立 Pixel 3a 1K/10K/50K Release-like 性能矩阵；
- `:markdown-parser-jetbrains` 已封装 JetBrains Markdown 0.7.9，是示例当前显式主解析器；
- `:markdown-parser-commonmark` 已封装 commonmark-java 0.30.0，是 50K 门禁触发后的显式 fallback；两者不得在同一流式 session 中自动切换；
- `:markdown-parser-extensions`、`:markdown-image-coil` 与 `:markdown-math-katex` 已分别承载纯 Kotlin 数学扫描、可选 Coil 资源加载和可选离线 KaTeX 服务；平台类型不得反向泄漏到 `markdown-core`；
- 长尾阶段验证事实见 `docs/migration/reports/markdown-long-tail-rendering-foundation.md`：表格、块级图片与四类数学定界符功能已成立，Pixel 3a 长尾设备测试 48/48、KaTeX 冷/热门禁通过；表格性能、10K parser 相对回归、精确行内基线、资源内存和 120Hz 仍未关闭，阶段保持 Verification；
- 资源生命周期阶段验证事实见 `docs/migration/reports/long-tail-resource-lifecycle-and-inline-baseline.md`：Scope/session/request/generation 精确取消、多 Slot 共享 renderer 隔离、图片实际 Frame 解码、KaTeX 20 次 Reset 内存和专用 InlineObject DrawPhase 的 1px baseline 已在 Pixel 3a/API 26 通过；120Hz 与既有独立性能债仍未关闭；
- 文本选择阶段验证事实见 `docs/migration/reports/text-selection-and-copy-foundation.md`：相邻普通文本与独立 List/Quote/Code 选区、固定 revision 全文快照、流式展示/资源冻结、latest-only 无动画恢复和系统 Copy 已在 Pixel 3a/API 26 通过；50K 全文组件统一使用只读 selectable TextView，Release-like 首次布局 P95 171.66ms；120Hz 与既有独立性能债仍未关闭；
- 几何稳定阶段验证事实见 `docs/migration/reports/streaming-content-geometry-stability.md`：外置 GeometryState、递归阅读锚点、确定性删除回退、表格列宽锁定、公式 fade-through、图片一次比例提交与 BlockId 局部滚动状态已成立；Pixel 3a/API 26 新路径及 1K/10K 非 DrawPhase 5% 相对门禁通过，120Hz 仍未关闭；
- `:markdown-compose` 已支持一期正式 Markdown Block/Inline、标题独立行高与平衡换行、语义化列表 marker/gutter、`MarkdownTheme`、链接/复制交互和 Highlights 代码高亮；
- `:markdown-compose` 已将 Block 入场、文本追加和尾部结构收敛建模为独立绝对时间线；默认 Adaptive 每个 Block 最多保留 5 个常规未完成追加批次，溢出批次从当前 alpha 用 80ms 连续结清；
- `:app` 已使用两个独立 Session/Ledger/List/Follow Slot 完成无空白重新生成交接；该机制是宿主能力，不属于 Markdown 领域模型；
- Pixel 3a 60Hz 基线已证明 Legacy draw 的范围重复绘制、Exact Mask 的精确合成、TextView 与 DynamicLayout 的单长段落方案都未通过最终性能门禁。
- OPPO Find X8s 真实 120Hz 二级门禁已形成失败结论：80ms／160ms Follow 视觉轨迹通过且无反向位移，但 20ms Motion 高频、10K 默认 DrawPhase、1K/10K integrated 和 500-cell 均超过 8.33ms 帧预算；不得写成 120Hz 生产验收通过。详细证据见 `docs/migration/reports/120hz-secondary-gate.md`。
- DynamicLayout 在 Pixel 3a / API 32 的六个 Swift 时间点达到像素一致，但 API 26 的中间 alpha 帧超过 `1/255` 门禁，因此不能成为统一默认后端；详细证据见 `docs/migration/reports/core-long-text-rendering-performance.md`。
- Parser/Renderer 当前验证事实见 `docs/migration/reports/markdown-parser-rendering-foundation.md`：JetBrains 1K/10K 解析与排版后回归通过但 50K 单不稳定段落 P95 失败，commonmark 50K 显式 fallback 通过；API 26 定向 parser/renderer/排版测试与 R8 runtime smoke 已通过。
- Swift 动效阶段验证事实见 `docs/migration/reports/swift-motion-visual-alignment.md`：Pixel 3a Compose 31/31、App 12/12，1K/10K 非 DrawPhase 回归小于 10%；motion-only 四组 P95 通过，但 200ms 与 20ms 场景聚合 P99 约 15.3ms，严格 500ms 设备尾债、API 26 新动效和 120Hz 尚未关闭。

### 构建基线约束

当前锁定的 `androidx.core:core-ktx:1.19.0` 和
`androidx.lifecycle:lifecycle-runtime-ktx:2.11.0` 要求至少使用 `compileSdk 37`，
因此项目已使用 Android 17 / API 37 编译。`targetSdk` 仍独立保持为 36，除非用户明确要求评估 Android 17 运行时行为并提升目标版本。

不要通过关闭 AAR 元数据校验、忽略错误或加入无解释的强制版本来降低这一基线。变更 SDK 或依赖版本前先核对本机 SDK、官方兼容要求和用户对目标版本的约束。

## 3. 当前阶段与范围

当前活动阶段为“120Hz 二级门禁失败后的性能收敛准备”。文本选择基础能力已完成 Pixel 3a/API 26 验证；OPPO Find X8s 证明 120Hz Follow 视觉轨迹一致，但 Motion 高频帧、默认 DrawPhase、1K/10K integrated 和 500-cell 未通过 8.33ms 帧预算。Session、Document、Diff、MotionIntent、RevealLedger、普通文本 DrawPhase 默认后端和 FollowController 状态语义保持稳定；下一轮只能进行无视觉损失的 presentation/layout/draw 优化，不得暂停输入和解析、修改 500ms／100ms／160ms 视觉参数或重新引入展示积压。

### 第一阶段必须完成

1. 普通段落、软/硬换行与 H1–H6；
2. 静态内容和流式内容共用同一条解析与渲染链路；
3. 流式输入支持持续追加、完整快照替换、完成、取消和重置；
4. 新段落整体渐显；
5. 已显示段落追加内容时，仅新增可见文本按 Swift 节奏渐显；
6. 动画可关闭，并尊重系统“减少动态效果”等可访问性设置；
7. 粗体、斜体、删除线、行内代码、链接和自动链接；
8. 有序、无序、嵌套与只读任务列表，引用和分割线；
9. fenced/indented code block、语言标签、复制和可替换高亮；
10. 不支持的 Markdown 结构仍有可读、可预测的降级结果；
11. 通过单元测试、Compose UI 测试和解析性能基线验证。

普通文本至少覆盖段落、软换行和硬换行。不要为了第一阶段手写正则 Markdown 解析器，也不要把原始字符串直接塞进一个不可扩展的 `Text` 后宣称迁移完成。

### 第一阶段历史非目标与当前边界

- 表格、块级图片和数学公式已在当前长尾阶段进入正式模型与可选 renderer；HTML、行内图片、自定义组件和引用标记的完整视觉实现仍延期；
- 超出当前一期节点集合的完整 GFM 兼容；
- 链接预览等复杂交互；文本选择、系统复制和宿主全文选择入口已在 ADR 0015 进入正式能力；
- 由库直接拥有聊天消息列表或强制宿主采用某一种滚动容器；
- iOS 与 Android 字体度量、换行位置的像素级一致。

这些是后续能力，不是可以忽略的架构边界。第一阶段的模型、注册表和渲染入口必须允许以后增加它们，而无需重写流式会话层。

### 做任务时先判断任务类型

- 用户要求评估、审查或方案时，只读分析，不顺带实现；
- 用户要求 PoC 时，只验证被点名的风险，不扩展为完整迁移；
- 用户要求实现某一阶段时，按该阶段验收条件完成并验证；
- 不因“顺手”修改 Swift 基准仓库、升级无关依赖或重构模板之外的无关代码。

## 4. Swift 行为迁移契约

### 流式输入

Swift 当前的 `AsyncStream<String>` 每次产出的是“截至当前时刻的完整 Markdown 源文本快照”，并非单独 token。Swift 版本随后重新解析该快照。

Compose 侧应同时支持两种输入，以避免把调用方绑定到一种协议：

- `Append(text)`：追加增量；
- `ReplaceSnapshot(text)`：替换为完整快照。

另外需要 `Complete`、`Reset`，并通过协程取消结束会话。增量在进入合并或丢帧策略前，必须先按顺序写入会话持有的规范源文本；不能因为 `conflate`、`collectLatest` 或背压而丢 token。完成事件必须刷新最后一版内容。

### Swift 渐显的准确含义

当前 Swift 效果不是“逐字修改字符串”的打字机动画：

- 新段落首次出现时，整个段落从透明到不透明，时长约 500ms；
- 已显示段落增长时，完整新文本先参与最终布局；
- 只有新增加的渲染后缀做透明度动画，旧文本保持完全可见；
- 新后缀按本地化单词和空白切分；
- 各片段的启动时间在约 100ms 窗口内错开；
- 每个片段使用约 500ms 的 cubic ease-out 渐显；
- 文本缩短、替换或 Markdown 结构重解释，不能简单按字符长度差播放“新增动画”。

Compose 默认实现应对齐这种“最终布局立即确定、绘制透明度逐步显现”的观感。不要用逐字符修改源字符串的方式替代，因为它会持续改变换行和布局。

高速流式输出额外遵循以下契约：

- 动画只表达内容到达时间；输入、解析、文档发布、最终排版、语义、Complete 和复制能力均不得等待动画；
- 不增加 16/32ms presentation cadence 之外的视觉发布节拍，不降低或改写宿主的 chunk 输入频率；
- 所有追加批次并行运行，不得建立逐字符、逐 token 或逐 revision 串行展示队列；
- BlockEnter 与 TextAppend 不互相取消。旧前缀 alpha 使用 BlockEnter 时间线，新后缀 alpha 为 BlockEnter 与追加范围 alpha 的乘积；
- Adaptive/Lightweight 只允许压缩旧批次的中间 alpha，不允许延迟、截断或隐藏最终文本；FullFidelity 保留完整 Swift 分组，仅用于显式高保真场景；
- 尾部结构重解释只绘制最终结构的 alpha/translation 收敛，不保留旧文本、不使用 `animateContentSize`，也不逐字重播；
- 高亮可以延后提交样式，但不能阻塞基础代码文本；过期高亮结果不得覆盖新 revision；
- Follow 只监听布局和底部锚点，不监听文本 alpha、高亮或结构动画帧。Reduce Motion 时文本、结构、高亮和滚动均立即完成。

## 5. 目标架构

目标数据流：

```text
Flow<MarkdownUpdate>
  -> StreamingMarkdownSession
  -> MarkdownParseStrategy / MarkdownParser
  -> immutable MarkdownDocument
  -> DocumentDiffer + MotionPlanner
  -> StateFlow<MarkdownDocumentState>
  -> MarkdownDocument composable
  -> BlockRendererRegistry
  -> ParagraphRenderer / future block renderers
  -> TextRevealBackend
```

### 推荐模块边界

当开始正式实现库能力时，优先建立以下边界。不要仅为了看起来“架构完整”一次性生成空模块；在对应能力进入实现时创建，并保持依赖单向流动。

| 模块 | 职责 | 不应依赖 |
|---|---|---|
| `:markdown-core` | 输入协议、会话、解析接口、领域模型、差异与 Reveal 计划 | Android UI、Compose、具体渲染对象 |
| `:markdown-compose` | Compose API、状态适配、主题、Block 注册表、文本动画后端 | `:app` |
| `:app` | 示例、手动验收场景、开发入口 | 不承载库的核心逻辑 |
| `:macrobenchmark` | Macrobenchmark、滚动与高频流式场景 | 不参与生产运行时 |

如果解析器可运行于纯 Kotlin/JVM，`:markdown-core` 应保持纯 Kotlin。不得为了省事让核心状态依赖 Android `Context`、生命周期类或 `ViewModel`。

### 各层职责

#### 5.1 输入与会话层

建立清晰的 `MarkdownUpdate`、`StreamingMarkdownSession` 和 `MarkdownDocumentState` 抽象：

- 串行化更新并维护唯一的规范源文本；
- 维护 `sessionId`、单调递增 `revision` 和完成状态；
- 在后台调度解析和差异计算；
- 支持 latest-wins，但只能丢弃已经被后续完整源文本覆盖的“解析请求”，不能丢弃尚未累积的增量；
- 会话必须可取消、可重置、可测试；
- 不使用 `GlobalScope`，不创建无法回收的孤儿协程；
- 库状态持有者使用普通 Kotlin 类型，宿主可选择放进 ViewModel，但库本身不强制 ViewModel。

#### 5.2 解析层

至少提供以下边界，实际命名可在实现时微调，但职责不可混合：

- `MarkdownParser`：源文本到解析结果；
- `MarkdownParseStrategy`：全量解析、稳定前缀/不稳定尾部等策略；
- `MarkdownAstTransformer`：处理流式未闭合语法或后续扩展；
- parser adapter：将第三方 AST 转换成内部领域模型。

规则：

- 第一阶段就使用真实 Markdown parser，不写正则拼凑版本；
- 第三方 parser 的 AST 不得出现在公共 API 或 Compose 层；
- 当前已建立 JetBrains 与 commonmark 两个正式 adapter。新增 parser 或调整默认前必须继续比较 AST、源码范围、未闭合语法、Android/R8、性能和许可证；
- 可参考现有 Compose Markdown 库的流式尾部设计，但不可让其类型成为本库架构中心；
- 保留“稳定前缀 + 不稳定尾部”的优化入口，第一版可以先全量解析，只要策略可替换且有性能数据支持；
- 对不完整 Markdown 的推测性重写必须独立于 parser，且可以开关和测试。

#### 5.3 内部文档模型

领域模型至少要表达：

- `MarkdownDocument`；
- 可扩展的 `MarkdownBlock`；
- `InlineContent` / inline node；
- 稳定 `BlockId`；
- `SourceRange`；
- 文档 `revision` 和 block `contentVersion`；
- 源文本范围到最终渲染文本范围的映射。

模型应深度不可变；不要在标记为稳定或不可变的类型里藏 `MutableList`、可变 AST、`Spannable` 或 `AnnotatedString.Builder`。没有变化的 block 应复用同一实例，使 Compose 能够跳过稳定内容。

统一约定文本 offset 的坐标系，并为 UTF-16、Unicode 扩展字素、emoji、组合字符、CJK、RTL 和 Markdown 标记被移除后的范围映射编写测试。不能默认“源码字符数 = 渲染字符数”。

#### 5.4 标识、差异与动画计划

`DocumentDiffer` 和 `MotionPlanner` 不属于 Composable：

- 区分 inserted、updated、unchanged、removed；
- 产出基于最终渲染文本 offset 的 `RevealRange`；
- 处理 append、snapshot replace、截断和结构重解释；
- 新增文本的判断不能只使用 `newLength - oldLength`；
- 稳定 ID 不使用随机 UUID、列表下标、完整内容 hash 或第三方 AST 路径；
- ID 应基于父级源位置锚点、源码起点和同起点序号，不包含节点类型、文本内容或结束位置；尾部 block 从 paragraph 重解释为 list/heading 时应保留身份并产生 Replace。

动画完成状态放在独立的 `RevealLedger` 中，不写回 Markdown 文档。它必须位于 lazy item 生命周期之外，避免 block 滚出屏幕后再次进入时重复播放。

#### 5.5 Compose 渲染层

提供“无状态底层 API + 便利状态 API”：

- 无状态 Composable 接收已准备好的文档状态和回调；
- 便利 API 可以 `remember` 会话并收集 `Flow`；
- 核心 API 不要求 Activity、Fragment 或 ViewModel；
- 解析、diff、分词和大对象转换不得发生在 Composable body 中；
- block 使用稳定 `key`，适用时提供 `contentType`；
- standalone 长文档可使用 `LazyColumn`，嵌入聊天气泡时允许由宿主选择 `Column`，库不强制嵌套滚动；
- Markdown Renderer 不持有聊天列表状态；`markdown-compose` 提供正式、可复用的 `StreamingFollowController`、viewport adapter 与 presentation event，是否启用仍由宿主决定；
- `MarkdownTheme`、`MarkdownAnimationSpec` 和交互回调必须与 parser 解耦；
- 使用 `BlockRendererRegistry` 扩展新 block，不在一个巨大 `when` 中永久堆叠所有功能；
- 未支持 block 要有稳定的 plain-text fallback，不能崩溃或静默丢内容。

只有在对象确实满足约束时才使用 Compose 的 `@Immutable` / `@Stable`。不要用注解掩盖可变状态。

#### 5.6 文本渐显后端

建立可替换的 `TextRevealBackend`，避免动画策略泄漏到段落领域模型。

当前默认和视觉 reference 是已经通过功能验证的 Legacy Compose draw-phase 方案；它仍有已知 `N + 1` 性能问题。在 Release 性能门禁通过前必须保留后端替换边界：

1. 每个内容 revision 只产生一个最终 `TextLayoutResult`；
2. 根据 `RevealRange` 取得对应绘制路径或范围；
3. 旧文本正常绘制，新范围在 draw phase 按 alpha 绘制；
4. 每帧只失效绘制层，不重跑 parser，不重建整棵文档，也尽量不触发 layout；
5. 语义、可访问性和最终文本始终保持完整。

当前还提供三种显式候选/兜底：Exact Mask draw-phase、Android `TextView` alpha span 和 Android `DynamicLayout` 增量长段落。不得把它们配置为按长度自动切换：

- Exact Mask 已将昂贵文本绘制从按范围增长收敛为按 tile 增长，但中间帧预乘边缘像素不等价；
- DynamicLayout 在 API 32 的基础样式和六时间点像素一致，能严格前缀原位追加、一次 draw，并只在高度变化时请求布局；API 26 视觉和 Pixel 3a integrated 性能仍未过门禁；
- TextView 的 50K 单长段落 layout 也未过门禁。

DynamicLayout 对未做像素对齐的 TextStyle 必须明确报不支持，不能静默近似。其薄 `TextRevealBackend` 适配器必须与接口保留在同一源码文件：当前 Kotlin/Compose 增量编译对跨文件 Composable override 存在已复现的 Release ABI 不一致风险；平台 View 实现仍应独立维护。

禁止的动画实现：

- 每个字符启动一个协程或一个 `Animatable`；
- 逐字符、逐 token 或逐 revision 串行等待前一批动画完成后再发布；
- 为改善观感而降低上游 chunk 输入频率，或额外加入 80–100ms 展示缓冲；
- 每帧重建整份 `AnnotatedString`；
- 用 `Crossfade` 替换整份文档；
- 逐字符更改源字符串来伪装渐显；
- 在每次增量时重新播放已经完成的 block；
- 在 lazy item 内保存唯一动画完成状态。

## 6. 性能与线程规则

- parser、AST 转换、diff 和复杂分词默认在主线程之外执行；
- UI 只接收不可变、可直接渲染的快照；
- 对高频输入做有界合并，队列不得无限增长；运行中的第三方 parser 若取消会破坏增量状态，应允许其完成但禁止过期结果发布，并只保留一个最新等待请求；
- 合并窗口、批量大小等参数必须由基准数据决定，不写死未经验证的“魔法值”；
- 已稳定 block 的对象引用、key 和渲染参数保持稳定，尾部增长不应导致所有历史 block 重组；
- 动画帧优先停留在 draw phase；不要通过每帧修改 composition state 驱动整段文本重组；
- 缓存以 source revision、样式和布局约束为键，避免无界缓存；
- 一个持续增长的超长段落仍会产生文本测量成本，必须单独测量，不能用“很多短 block”的结果代替；
- 不在主线程 sleep、busy loop、阻塞等待或同步执行大文档解析；
- 不以 Debug 构建的帧率作为最终性能结论。

性能验证至少覆盖：

- 1K、10K、50K 字符；
- 单个超长段落与多个 block；
- 1、3、16、48 字符的 chunk；
- 0、8、16、30、100、200ms 更新间隔；
- 流式更新同时滚动；
- block 离屏再进入；
- 60Hz 和高刷新率真机。

记录 source-to-render 的 P50/P95、解析耗时、文档转换耗时、内存与队列长度、稳定 block 重组次数、`frameDurationCpuMs` 和 `frameOverrunMs` 的 P95/P99。60Hz 一帧约 16.7ms，120Hz 一帧约 8.3ms；以持续无正向 frame overrun 为方向，不凭肉眼宣布“性能没问题”。

## 7. 测试策略

### 单元测试

- `StreamingMarkdownSession` 的 append、snapshot、complete、reset、cancel 和乱序保护；
- 高频输入合并后不丢字符，完成事件刷新最后状态；
- parser adapter 和内部 AST/领域模型转换；
- 稳定 block ID、结构重解释和 document diff；
- 源范围到渲染范围映射；
- Reveal 仅覆盖真正新增的可见文本；
- Unicode、emoji、组合字符、CJK、RTL、换行和空白分组；
- 动画关闭与 reduce-motion 分支。

### Compose UI / 截图测试

使用可控测试时钟验证 0、50、100、250、500、600ms 等关键时间点，而不是依赖真实等待。至少验证：

- 新段落整体渐显；
- 现有段落追加时旧内容始终完全可见；
- 新内容在最终布局位置渐显；
- 滚出屏幕后回来不重播；
- 快速连续 revision 不闪烁、不回退到旧状态；
- 动画关闭时首帧即为最终状态。

### 性能测试

正式性能结论使用 release/profileable 构建、真实设备和 Macrobenchmark。必要时使用 Compose composition tracing 定位异常重组。性能修复必须保留修改前后的场景、参数和数据。

### Swift 对齐样本

优先复用或等价移植 Swift 仓库中的 parser fixture、partial Markdown 测试和 snapshot 内容。不要只复制预期结果；先确认 Swift 当前生产入口是否真的启用了对应能力。例如，Swift 存在 speculative rewriter 测试，并不代表默认生产入口已经开启它。

## 8. 编码约束

### Kotlin 与协程

- 使用 Kotlin idiomatic 命名，布尔值以 `is`、`has`、`can` 等表达；
- 优先不可变 `data class`、sealed hierarchy 和明确的 value type；
- mutable state 封装在 owner 内，不跨层暴露；
- 协程 scope 必须由调用方或明确 owner 管理；
- 正确传播 `CancellationException`，不要用宽泛 `catch` 吞掉取消；
- dispatcher 应可注入或可由测试控制，不在领域逻辑中到处写死；
- 公共 API 写 KDoc，默认保持 `internal`，确认需要对外后再公开；
- 不为尚未出现的需求增加大量通用框架，但上述 parser、document、diff、renderer 和 animation 边界属于本迁移的明确需求。

### Compose

- state 向下、event 向上；
- 使用 `collectAsStateWithLifecycle` 的位置仅限 Android/lifecycle 适配层；
- 使用稳定不可变参数缩小重组范围；
- `remember` 的 key 必须完整反映影响结果的输入；
- expensive work 使用上游预计算、缓存或合适的 effect，不放在 composition 中；
- 副作用绑定明确生命周期，并在 key 变化时取消旧工作；
- 不因方便将完整源码字符串、parser、session 和动画时钟塞入一个 Composable。

### 依赖

- 新增依赖前说明用途、许可证、维护状态、Android/Compose 兼容性和替换边界；
- 版本统一放入 `gradle/libs.versions.toml`；
- 不使用动态版本；
- parser 与 renderer 依赖分离；
- 不直接复制第三方库大段实现来绕过依赖决策。

## 9. 工作方式

开始任何修改前：

1. 阅读用户当前请求，确认是评估、PoC 还是正式实现；
2. 检查 `git status`，保留用户已有修改；
3. 阅读将要修改的文件及相邻测试；
4. 若涉及行为对齐，读取对应 Swift 实现；
5. 对多步骤任务给出简短计划和可验证的完成条件。

修改时：

- 保持改动聚焦，所有变更都应能追溯到当前任务；
- 不顺带重构、不批量格式化无关文件；
- 不删除或覆盖不属于本次任务的内容；
- 不自动提交、推送、创建远端或修改 Git 历史，除非用户明确要求；
- 遇到架构选择时先用最小 PoC 和数据消除风险，再扩展实现；
- 发现 Swift 现状存在缺陷时记录为 parity decision，不盲目复制缺陷，也不静默改变行为。

完成时：

1. 运行与改动范围匹配的最小测试；
2. 再运行受影响模块的完整测试和 lint；
3. 报告修改内容、验证结果、尚存风险和未覆盖项；
4. 再次检查工作树，明确列出本次新增或修改的文件。

## 10. 构建与验证命令

始终使用仓库 Gradle Wrapper，不依赖全局 Gradle。文档改动无需运行 Android 构建；代码或构建配置改动至少执行对应命令。

当前 `:app` 模块的基础命令：

```bash
./gradlew :app:compileDebugKotlin
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
```

有可用设备或模拟器且涉及 UI 时：

```bash
./gradlew :app:connectedDebugAndroidTest
```

未来模块创建后，再按模块运行：

```bash
./gradlew :markdown-core:test
./gradlew :markdown-compose:testDebugUnitTest
./gradlew :markdown-parser-extensions:test
./gradlew :markdown-parser-jetbrains:test
./gradlew :markdown-parser-commonmark:test
./gradlew :markdown-image-coil:testDebugUnitTest
./gradlew :markdown-math-katex:connectedDebugAndroidTest
```

若构建环境缺少 API 37，应安装对应 Android SDK Platform；不要把“环境失败”误报成业务实现测试结果，也不要为适配单台机器降低项目 compileSdk。

## 11. 第一阶段完成定义

只有同时满足下列条件，第一阶段才算完成：

- 构建基线问题已用可解释、可维护的方式解决；
- 静态普通段落通过正式 parser 和内部文档模型渲染；
- append 与完整 snapshot 都能跑通同一流式链路；
- complete、cancel、reset 行为确定且有测试；
- 新 block 与追加后缀的渐显节奏符合 Swift 契约；
- 动画关闭和 reduce-motion 正常；
- 已完成 block 不因尾部更新大范围重组或重复动画；
- 不支持语法具备可读 fallback；
- 核心状态、diff、offset、Unicode 和动画时序有自动化测试；
- 至少建立一组可重复的高频流式性能基线；
- 示例 app 能清楚展示静态、慢速流、快速流、重置和关闭动画场景；
- 公共 API 未泄漏第三方 AST 或平台渲染类型。

## 12. 必须提前验证的决策

正式铺开实现前，优先完成三个小型验证，并记录结论：

1. **Parser PoC**：比较 JetBrains Markdown、commonmark-java 或其他候选的源码范围、未闭合语法、扩展性和 1K/10K/50K 文本性能；
2. **渐显 PoC**：比较 Compose draw-phase 分区绘制、带 alpha span 的 `AnnotatedString`、Android `TextView` 后端，验证视觉、语义、选择能力和帧稳定性；
3. **流式压力 PoC**：验证增量先累积、过期解析可取消、latest-wins 不丢字符，并测量稳定 block 的重组范围。

不要在这些风险尚未验证时大规模实现完整 Markdown block 集合。项目的首要质量标准是长期维护、性能、扩展性和交互一致性，而不是第一阶段的表面功能数量。

### 已验证的长尾渲染边界（2026-08-29）

- 表格、块级图片和数学公式必须先进入 `markdown-core` 的不可变类型化模型；Coil、WebView、Bitmap、KaTeX 和第三方 AST 不得泄漏到核心边界。
- 图片加载默认关闭。启用远程图片时必须显式选择 HTTPS host allowlist，或选择允许任意有效主机 HTTP/HTTPS 地址的 `HttpAndHttps` 策略；仓库提供的私有 Coil loader 会对初始请求和每次重定向复核策略，宿主注入的 loader 必须承担同样责任。任何策略均不得放行 `file:`、`content:`、`data:`、`javascript:`、无主机或非法 URL。
- 图片全屏查看、导航、缩放、保存和分享由宿主实现，库不得新增内置查看器或泄漏 Bitmap、Painter、Coil 和导航类型。图片区域只在用户点击时派发包含 BlockId、contentVersion、MarkdownImage 与 Loading/Ready/Error 的宿主事件；失败重试是独立操作，不得与查看回调合并。
- 数学扫描必须保留 UTF-16 source/layout/semantic 三套范围，跳过 code、转义定界符和链接目标；未闭合、非法或超限公式继续以原始 LaTeX 可读展示。
- KaTeX 只能从 APK 内 `WebViewAssetLoader` 资源运行，不得使用 CDN、JavaScript bridge、file/content URL 或外部网络；WebView 池最多两个，artifact cache 最多 128 项或 16MiB。
- 表格默认 renderer 最多处理 500 个 cell，超出时显示完整源码 fallback；自然宽高共用预布局缓存，横向按列惰性组合，可见 cell 的 Compose child 只测量一次。
- Pixel 3a 上新增表格、图片、公式、语义和 KaTeX 设备测试 48/48 通过；API 26 的长尾定向能力也通过。KaTeX 三轮冷启动为 616/927/841ms（P95 927ms），各轮预热 P95 为 70/71/81ms，达到 ≤1000ms / ≤100ms 门禁。
- 表格性能仍未通过：100-cell 首次呈现 P95 174.7ms（目标 100ms）、500-cell P95 290.2ms（目标 250ms），500-cell 横向滚动 frameOverrun P95/P99 为 13.6/18.6ms（目标 0/4ms）。行内公式 1px 基线和资源 Reset 内存已经在 ADR 0014 收敛；120Hz 和既有 DynamicLayout API 26 像素差异仍未关闭，不得写成已完成生产验收。

### 已验证的长尾资源生命周期与行内排版边界（2026-08-30）

- 每个 `StreamingMarkdownDocument` 使用独立 `MarkdownResourceScopeId`；具体资源由 Scope/session/BlockId/localId/generation 唯一标识。两个 Slot 可以共享宿主持有的 ImageLoader/KaTeX renderer，相同 BlockId 不得互相误取消。
- `MarkdownResourceLifecycleState` 位于 Block 和 lazy item 生命周期之外。Block 删除、资源替换、Reset/session 变化、Cancel/Failed 与 Document 离场只取消所属 Scope 请求；Complete 不取消，Reset 不关闭共享后端、不清全局 cache。
- 图片首个 decode target 必须来自实际占位 Frame；真实比例到达后只有已有 decode 不足时允许一次目标尺寸重载。Retry、替换和旧回调按完整 RequestId 隔离，不能覆盖当前 generation。
- KaTeX 活跃任务必须按完整 RequestId 管理；执行中 JavaScript 请求被取消时销毁槽并异步补建，禁止立即复用。`clearMemoryCache()` 与宿主最终 `close()` 分离，池仍 ≤2、cache 仍 ≤128 项/16MiB。
- `BasicText.inlineContent` 在 Pixel 3a 正式矩阵中出现约 2.14px 高公式行边界越界，因此不能作为当前默认行内公式路径。包含 inline object 的文本 Block 使用一份最终 `TextLayoutResult` 的专用 `InlineObjectDrawPhaseBackend`；普通文本仍使用默认 DrawPhase，RevealLedger、完整语义与非打字机契约不变。
- Pixel 3a Compose 48/48、App 13/13、KaTeX 7/7；API 26 富渲染定向 14/14、KaTeX baseline 与 minified R8 smoke 通过。真实行内公式覆盖 Latin/CJK、LTR/RTL、明暗主题和 fontScale 1.0/1.3/2.0，baseline ≤1px 且无行裁切。
- Pixel 3a KaTeX 冷启动 474ms、预热 P95 72ms；同一资源集 20 次生成→Reset 后额外 managed heap 320B，active/waiting=0、WebView=1、cache=4 项/161,828B。
- Thermal Status 0 同机对照 `561b397`：1K parse/source-to-render 中位 +2.9%/-3.7%，10K +1.1%/+4.3%，通过 5% 非 DrawPhase 门禁；120Hz 与既有 500-cell、50K parser/Complete、DrawPhase/motion-only、API 26 DynamicLayout 风险继续独立保留。

### 已验证的文本选择与复制边界（2026-08-30）

- 实时页面只把相邻 Paragraph、Heading、Unsupported 合并为跨 Block 选择区；List、BlockQuote、CodeBlock 各自独立。表格、图片、块公式、含 inline object 的文本和不支持原生选择的后端必须排除，自定义 renderer 默认排除。
- 每个选择区域必须持有独立 Foundation `SelectionState`。选择开始只冻结当前 presentation revision、资源呈现状态和布局；Session、parser、input revision、Complete 与最新文档继续推进。
- 隐藏 revision 不发送 `DocumentPresented`、不启动资源请求、不累积 Reveal。已经运行的图片/公式结果只保留当前 RequestId 的 latest-wins 待提交值，不得在选择期间改变可见几何。
- 清除选择时只切到唯一最新文档并提交仍有效的资源结果，使用无动画 diff 且不重播遗漏 Reveal；GeometryState 保持阅读锚点，Follow 保持 PausedByUser，禁止自动抢回底部。
- `markdown-core` 的语义序列化保留规范列表 marker、引用前缀、原始代码、表格 TSV、图片 alt/destination 和公式 LaTeX；全文 snapshot 必须同时携带同 revision 原始 Markdown source。
- 库只提供 `MarkdownFullTextSelectionContent`，宿主拥有 BottomSheet、Dialog、页面和导航。Pixel 3a 50K 对照中 Compose reference P95 255.01ms 未通过 250ms 门禁，统一 selectable TextView 路径 P95 171.66ms 通过；不得按长度运行时切换。
- Compose BOM 2026.08.00 / Foundation 1.12.0 是选择 API 的最低解析基线。Pixel 3a Compose 55/55、App 13/13；API 26 选择 7/7、排版/RTL/链接/复制 5/5、parser/highlight 1/1 与 minified R8 冷启动通过。
- 选择区域不得在普通流式期间常驻 `SelectionContainer`。低成本长按探测命中后，才安装当前区域容器并把触点映射为全局 `TextRange`；常驻候选的 10K source-to-render +10.2% 已被否决。
- 默认启用未选择路径的 1K/10K source-to-render 相对 `61a5094` 为 -0.4%/+1.7%；关闭选择的 1K/10K 为 +3.4%/-2.0%，均通过 5% 非 DrawPhase 门禁。120Hz 和既有独立性能债仍未关闭。

### 已验证的流式几何稳定边界（2026-08-29）

- 几何状态必须独立于 parser、RevealLedger、Composable 和 Lazy item 生命周期；`markdown-core` 不得依赖 GeometryState、ScrollState 或 Compose layout 类型。
- GeometryEvent 只允许由 Block 实际尺寸变化产生。普通 revision、同尺寸结构更新、Reveal alpha、图片淡入和公式 fade-through 帧不得触发几何事件、parser 或 diff。
- Paused/Disabled 使用稳定 BlockId 与可选 rendered offset 保持阅读锚点；UserInteracting 期间程序滚动必须为零，只能用 placement 反向偏移暂时抵消不可延迟的变化；Following 继续使用既有底部 Follow 时间线。
- 表格列宽在 header 与首个完整数据行后锁定，Complete 最多精确收敛一次；图片 `IntrinsicRatioOnce` 最多提交一次真实比例；数学 artifact 必须先提交精确尺寸和 baseline，再执行无明显双重字形的 fade-through。
- Pixel 3a 上 Paused 锚点 ≤1dp、UserInteracting 零程序滚动、同尺寸 revision 零 GeometryEvent 和资源延迟提交测试通过；API 26 新路径通过。Following 综合基准的几何补偿次数为 0，最终精确落底。
- 递归 GeometryState 已覆盖顶层与表格 row/cell 等嵌套节点；几何提交期间锁定阅读锚点，Block 身份失效时按“同顶层 Block 顶部 → 前一个稳定 Block → 文档顶部”回退。表格、代码块和块级公式的横向位置按 BlockId 保存在 Composable/Lazy item 生命周期之外。
- Thermal Status 0 的 Pixel 3a 最终复测中，1K parser/source-to-render 相对 `a78dbb5` 约 +4.0%/+1.8%，10K 约 -2.2%/-3.8%，均通过 5% 非 DrawPhase 门禁。Block 删除回退和嵌套表格 cell 锚点已通过 Pixel 3a，并在 API 26 定向测试 2/2 通过；120Hz 和既有 DrawPhase/API 26 DynamicLayout 风险仍未关闭，不得宣称最终生产验收完成。

### 已验证的流式结构终态稳定边界（2026-08-30）

- JetBrains Markdown 0.7.9 的 `StreamingMarkdownFile` 空行稳定边界不能直接作为 fenced code、缩进代码和 loose list 的规范结构边界；错误增量结构必须在不可变文档发布前处理，不能留到 Complete、GeometryState 或 MotionPlanner 修复。
- JetBrains adapter 在 fence、缩进代码、loose list、嵌套容器和终止检查点对活动尾窗执行同 flavor 规范校验；发现类型、身份、父子关系、源码起点或结构元数据不一致时，当前 revision 直接发布规范文档并原子重建 parser 尾窗，错误结构不得进入 UI 一帧。
- 已确认前缀使用不可变 Block 实例保留，活动 `StreamingMarkdownFile` 只维护仍可变尾部。局部规范结果必须完整重映射 source range、BlockId、UTF-16 inline/math range；无法证明窗口落在安全 Block 边界时回退完整规范检查。
- 结构逃逸审计以 mutation boundary 推导并包含一个稳定前序 root，禁止采用固定最后 N 个 root 的回看策略；一次大 Append 和会话合并 revision 也必须保持零丢字与嵌套关系正确。
- Complete/Cancel 仍由规范解析裁决，但已经闭合的结构不得到终止 revision 才首次纠正；该情况必须记录 `unexpectedTerminalCorrections` 并使回归测试失败。
- `DocumentDiffer` 允许 List 追加 Item、ListItem/BlockQuote 追加 child Block；删除、重排、类型、任务状态或列表起始序号变化仍是结构替换。闭合 fenced code 只更新源码范围，不得触发 StructureSettle 或历史 Reveal 重播。
- Pixel 3a 四份最终录屏共 4,032 帧：Complete 视口位移约 0px、Following 最大反向步长 0px、Paused 750 帧锚点位移 0px；1K/10K/50K 结构 parse＋transform P95 分别为 9.689–10.663ms、20.636–23.751ms、45.134–46.307ms。50K Complete 仍为 535–556ms，DrawPhase integrated 与 120Hz 风险未关闭，不得写成整体生产性能通过。

## 13. GitHub 任务延续协议

迁移支持 GitHub 管理和本地优先两种执行模式，具体模式由用户当前指令决定，二者不得同时维护重复状态：

- GitHub 管理模式下，GitHub Project `ComposeStreamingMarkdown Migration` 是活跃状态来源；
- 用户明确授权本地优先时，`docs/migration/progress.md` 是活跃状态唯一入口，使用本地分支、测试、ADR 和报告延续任务，不以 Issue / Project 状态作为编码门禁；
- 当前核心动效基建使用本地优先模式，不自动推送远端或创建 PR；既有 GitHub 治理资料保留，未来用户可明确切回。

GitHub 管理模式的任务开始前：

1. 用户必须提供唯一 GitHub Issue URL 或编号；
2. 阅读该 Issue、父级 Stage Gate、依赖和链接证据；
3. 确认 Issue 处于 Ready，且依赖已完成；
4. 使用 `issue-<编号>-<简短主题>` 创建分支；
5. 同一时间只执行一个 In Progress Issue。

权限边界：

- 用户维护 GitHub Project 和 Issue 状态，创建和合并 PR，并完成 Stage Gate 验收；
- 模型可以修改与验证代码、创建提交并推送功能分支；
- 模型不得自行创建或修改 Project、Issue 或 PR，不得合并 PR 或关闭 Issue；
- PR 描述使用 `Refs #N`，不要使用会在合并时自动关闭 Issue 的 `Closes` / `Fixes` / `Resolves`。

PR 内容语言规范：

- 除非用户在当前任务中明确指定其他语言，所有后续 PR 的标题、各级标题、正文、验收证据、风险与偏差、检查清单说明及后续事项统一使用简体中文；
- 代码标识符、命令、文件路径、API 与库名称、Issue/PR/commit/ADR 引用等不宜翻译的技术内容保留原文；
- 模型生成的 PR 标题、完整 PR 描述和 Completion Evidence 同样遵守该规范；即使仓库模板暂时使用英文占位文本，也必须将最终提交给用户的 PR 内容转换为中文；
- 本规范不要求追溯修改生效前已经创建的 PR，除非用户明确要求。

任务中断或完成时，遵守
`docs/migration/task-continuation.md` 的 Handoff 和 Completion Evidence 格式。阶段详情、Project 配置和证据模板分别位于 `docs/migration/`、`docs/migration/reports/`、`docs/migration/decisions/` 与 `docs/migration/stages/`。

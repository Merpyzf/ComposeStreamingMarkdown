# ADR 0009：Markdown 长尾渲染模型与安全资源后端

- Status：Accepted
- Date：2026-08-29
- Extends：[`0006-markdown-parser-rendering-foundation.md`](0006-markdown-parser-rendering-foundation.md)、[`0008-swift-motion-visual-alignment.md`](0008-swift-motion-visual-alignment.md)
- Evidence：[`markdown-long-tail-rendering-foundation.md`](../reports/markdown-long-tail-rendering-foundation.md)

## 背景

一期 Markdown 基础已经覆盖文本、标题、列表、引用、链接和代码，但真实流式内容还会持续生成表格、图片和数学公式。这些节点不能被当成富文本上的临时 span：表格需要稳定的递归节点和独立横向滚动；图片和公式是异步资源，不能阻塞最终文档、语义或自动跟随；公式还要求源码、布局占位和无障碍文本使用不同的坐标空间。

SwiftStreamingMarkdown 可作为视觉和能力参照，但其块级图片默认关闭、资源策略与平台渲染对象都不能直接复制到 Compose 公共边界。Compose 实现还必须处理重定向绕过、WebView 本地资源隔离、高频流式结构重解释和资源生命周期。

## 决策

1. 新增三个可独立依赖的模块：`:markdown-parser-extensions` 保存纯 Kotlin 数学扫描与规范化；`:markdown-image-coil` 封装可选 Coil 3.6.0 图片加载；`:markdown-math-katex` 封装可选离线 KaTeX 0.18.4。`markdown-compose` 本身不依赖 Coil、WebView 或 KaTeX。
2. `markdown-core` 增加类型化 Table/Row/Cell、Image 和 Math Block，以及 `InlineEmbeddedContent.Math`。Inline 同时保存 source、layout 和 semantic UTF-16 范围；布局使用 `U+FFFC`，语义始终保留原始 LaTeX。
3. 解析能力由 `MarkdownParseFeatures` 和 `MarkdownParseLimits` 明确控制。默认上限为 2,000 个 table cell、64 列、256 个公式和单公式 16,384 个 UTF-16 code unit。超限节点必须退化为包含完整源码的 `UnsupportedBlock`；commonmark 的内部 cell 上限异常也转换为整份源码 fallback，不向宿主抛出。
4. 两个 parser 共用状态机数学扫描器，支持 `$...$`、`$$...$$`、`\(...\)` 与 `\[...\]`。扫描跳过 fenced/inline code、转义定界符和 link destination，并对货币文本使用保守规则。无候选的 Append 会话只扫描后缀及一个字符边界，一旦发现候选即恢复完整状态机；Complete 始终完整扫描。未闭合公式始终保持字面文本；Complete 不等待或推测 KaTeX。
5. GFM 表格使用递归稳定 ID。新行追加只插入新 Row/Cell，最后一个 cell 的严格后缀可以继续使用 TextAppend；列数、对齐和 header 变化属于结构替换。默认 renderer 最多展示 500 个 cell，更大的类型化表格显示完整源码 fallback。
6. 表格列宽只依据真实 layout `AnnotatedString`，不使用可能故意不同的 semantic text 放大视觉宽度；宽度限制为 80–240dp。自然宽高共用一份记忆化预布局，仅在列宽确实导致换行时补测。横向轴使用列级 `LazyRow`，可见列中的 cell 使用共享行高、固定列宽并各自只测量一次；语义通过 row/column index 和 traversal index 保持行优先顺序。该实现降低离屏列的组合、绘制和内存，但不改变边框、对齐、富文本或 Reveal。
7. 图片只在段落除空白外仅有一个规范 Image 节点时提升为 `ImageBlock`；混排图片保持原顺序并显示 alt fallback。默认策略为 `Disabled`。远程内置策略只允许显式 allowlist 中的 HTTPS host；便利 Coil loader 通过 OkHttp network interceptor 对初始请求和每次重定向重新校验。宿主注入 loader 时必须自行保证相同的重定向约束。
8. 图片先用 16:9 占位，成功后最多按真实比例重新布局一次，最大高度 420dp；加载失败保留 alt、原因和重试。点击只回调宿主。图片资源节点在语义树中只暴露一次 alt。
9. KaTeX 资源固定来自官方 0.18.4 dist，并保存来源 SHA-256 与 MIT LICENSE。最多两个离屏 WebView 构成有界池：首张公式只等待一个槽，资源管线静默 1 秒后才在后台初始化并完整预热第二槽，避免 Chromium 预热与高速公式流争用主线程。槽只访问 `https://appassets.androidplatform.net/` 下的 APK 资源；禁用 file/content、外部网络、mixed content、窗口、下载和持久 DOM 存储，不安装 JavaScript bridge。LaTeX 通过 JSON 参数传递，使用 `trust=false`、`strict=error`、有限 expansion 和 size。
10. KaTeX 输出捕获为不可变 bitmap artifact，包含实测尺寸、DOM baseline 和无障碍文本。单 artifact 宽度不超过 2,048px、面积不超过 4MP；LRU cache 不超过 128 项或 16MiB。renderer process 崩溃后重建槽并只重试一次；Cancel、Reset 和 close 会取消活跃任务并销毁或回收槽位。
11. 资源首帧一律显示可读 fallback。图片使用 160ms、公式使用 120ms 交叉淡化；Reduce Motion 立即完成。文档发布、Complete、语义和 Follow final flush 都不等待资源。资源尺寸变化只产生布局 geometry event，不改变滚动所有权。
12. 行内公式暂时保留 `BasicText.inlineContent`＋DrawPhase 路径。完整语义和范围 Reveal 已通过设备功能测试，artifact baseline 也已从 DOM 实测；但 Compose placeholder 的 1px 视觉基线矩阵尚未完成，因此该选择仍处于 Verification。若精度门禁失败，必须实现专用 `InlineObjectDrawPhaseBackend`，不能改为常驻可见 WebView或取消行内公式。

## 选择依据

- 两种 parser 的静态、逐字符流式和 Complete 文档一致性测试通过；表格超限和数学超限均保留完整源码；
- Pixel 3a 上 Compose 33/33、App 12/12、KaTeX 功能与性能测试通过，覆盖表格、图片语义、公式 fallback/artifact 与现有滚动交互；
- API 26 上新增长尾测试、App 与 KaTeX 通过；全量 Compose 仅保留一项既有 DynamicLayout reference 像素差异，不归因给本 ADR；
- 人工检查确认表格横向区域、远程图片成功/失败、HTTP 拒绝、行内/块级公式和 PausedByUser 不抢滚动位置均可工作。
- Pixel 3a KaTeX 三轮冷启动为 616/927/841ms（P95 927ms），各轮 10 个不同预热公式的 P95 为 70/71/81ms，分别通过 ≤1000ms 与 ≤100ms。实现等待一个 browser frame 和最终尺寸安装后的一个 Android display interval；第二槽只在资源管线静默 1 秒后预热，避免后台扩容制造延迟尖峰。
- 表格 Release-like 基准已建立但未通过：100-cell source-to-present P95 174.7ms（目标 100ms），500-cell P95 290.2ms（目标 250ms）；500-cell 横向滚动 frameOverrun P95/P99 为 13.6/18.6ms（目标 0/4ms）。
- 普通 Markdown 1K/10K source-to-render P95 三轮中位为 42.73/48.45ms，均通过 ≤100ms；parser P95 中位为 1.764/2.054ms，其中 10K 相对旧基线上界 1.80ms 增加 14.1%，未通过 10% 相对回归门禁。

## 后果

### 正向

- 长尾节点进入正式不可变模型和 Renderer Registry，后续可以替换表格、图片或数学后端而不修改会话协议；
- 图片与公式失败不会制造空白帧，也不会阻塞正文显示；
- 默认关闭、HTTPS allowlist、重定向复核和离线 KaTeX 明确了不可信 Markdown 内容的安全边界；
- 表格行追加与 cell 后缀追加复用既有 diff、RevealLedger 和 StructureSettle，不新增动画队列；
- 可选模块避免基础 Compose 使用者被迫引入 Coil、OkHttp、WebView 和 KaTeX 资产。

### 成本与限制

- KaTeX dist 和字体会显著增加可选模块制品体积；
- 离屏 WebView 冷启动、bitmap 捕获和缓存占用需要独立性能门禁；
- `capturePicture()` 是为不可见 WebView 选择的兼容捕获路径，已封装在模块内部，但平台废弃状态要求持续保留替换后端边界；
- 当前行内 placeholder 的 1px baseline 精度尚未量化，不能宣称最终排版门禁通过；
- 100/500-cell 表格数据已经形成且门禁未通过；行内 baseline、资源 Reset 后内存和 120Hz 仍待验证。
- 10K parser 的绝对耗时仍很低，但相对旧基线约 0.25ms 的中位增量需作为独立性能债保留，不能用端到端 ≤100ms 掩盖。

## 被否决方案

- 把 Coil、KaTeX 或 WebView 类型放进 `markdown-core`：会破坏平台中立和可选依赖边界；
- 默认允许任意远程图片：不适用于不可信 Markdown 输入；
- 只校验首个图片 URL：可被 30x 重定向绕过 host allowlist；
- 使用 CDN 或把 LaTeX 拼接进 HTML：引入外部可用性、注入与内容安全风险；
- 每个公式常驻一个可见 WebView：实例、生命周期、滚动和无障碍成本无界；
- 等图片或公式完成后再发布文档：会制造展示积压并破坏高速流式原则；
- 让 Compose child 在测量阶段被重复 measure：违反 Compose 单次测量约束并放大大表格成本；当前独立 `TextMeasurer` 预布局不是 child measure，并由稳定输入缓存。

## 后续条件

- 下一轮针对表格建立二维可见区域渲染或等价绘制后端，使 100/500-cell 首次呈现和横向滚动达到已记录门禁；不得以隐藏内容、降低字体质量或减少测试输入通过。
- 补齐 KaTeX 池实例和 cache 峰值；三轮冷启动与预热门禁已经通过。
- 完成 fontScale 1.0/1.3/2.0、LTR/RTL、明暗主题的行内公式 1px baseline Gate；
- 若 BasicText Gate 失败，按既定边界实现并验证专用 Inline Object DrawPhase 后端；
- 收敛或明确接受 10K parser 的相对回归；不得为约 0.25ms 增量破坏数学范围、Complete 规范扫描或双 parser 等价性；
- 补齐 120Hz 二级门禁后，才可把本阶段从 Verification 提升为最终生产验收。

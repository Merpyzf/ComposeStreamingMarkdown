# ADR 0006：Markdown 解析与渲染基础架构

- Status：Accepted（架构与功能）；Verification（默认解析器 50K 性能）
- Date：2026-08-29
- Extends：[`0005-adaptive-reveal-performance.md`](0005-adaptive-reveal-performance.md)
- Evidence：[`markdown-parser-rendering-foundation.md`](../reports/markdown-parser-rendering-foundation.md)

## 背景

核心动效、流式会话和滚动所有权已经形成正式边界，但此前示例只使用临时普通段落 adapter，无法验证真实 Markdown 结构重解释、富文本渐显、稳定 Block 重组范围和代码高亮。

本阶段要求正式建设领域模型、解析会话、递归 diff、Compose Block/Inline 渲染与交互。`DrawPhaseTextRevealBackend` 继续作为默认后端，已知长文本绘制风险不阻塞解析和功能建设。

## 决策

1. `:markdown-core` 定义 `MarkdownParserFactory`、`MarkdownParserSession`、`MarkdownParseRequest` 和 `MarkdownSourceMutation`。第三方 AST、Compose `AnnotatedString` 与 Android 类型不得进入该边界。现有正式会话层已经使用 UUID 字符串作为跨输入、文档状态、渲染和缓存的统一身份，因此 parser request 沿用 `String` sessionId，而不新增一套与之并行的 `Long` 身份。
2. 正式文档模型覆盖 Paragraph、Heading、List/ListItem、BlockQuote、CodeBlock、ThematicBreak 与 Unsupported；Inline 使用可组合的 strong、emphasis、strikethrough、code 和 link 样式，分别保存源码 UTF-16 范围与渲染 UTF-16 范围。
3. 稳定 ID 使用“父级锚点＋源码起点＋同起点序号”，不包含节点类型、内容或结束位置。结构重解释因此保留身份并产生 `Replaced`，不会伪装成新增 Block。
4. `DocumentDiffer` 递归比较容器和文本叶节点。只有可见文本严格前缀增长且旧前缀样式、链接目标和结构完全一致时才产生 `AppendedText`。
5. `:markdown-parser-jetbrains` 使用 JetBrains Markdown 0.7.9 GFM flavor，是当前示例的显式主解析器。严格追加进入 `StreamingMarkdownFile`；Snapshot、Replace、Reset 或取消失效时重建；Complete 始终执行完整规范解析。
6. 调度保持一个运行中的解析和最多一个最新等待请求。持续输入不再反复取消第三方可变 parser；运行结果若已被更高 input revision 覆盖则不得发布，下一请求从 parser 已消费的源长度继续追加。
7. 流式尾部只允许一层未闭合粗体或斜体推测；转义、代码、词内下划线、链接与复杂嵌套保持字面内容。Complete 禁用推测并恢复规范 AST。
8. JetBrains 在 Pixel 3a 的单个 50K 不稳定长段落上未达到 100ms P95 门禁，因此按预设条件增加 `:markdown-parser-commonmark`。commonmark-java 0.30.0 adapter 使用同一协议和领域模型，提供相同受控尾部推测及稳定前缀 Block 缓存，但每次请求进行规范全量解析。
9. 两个 parser 均由宿主显式选择；禁止在一个流式 session 中按长度或掉帧自动切换。JetBrains 暂不因 commonmark 性能更好而被静默替换，默认选择的最终调整需单独决策。
10. `:markdown-compose` 使用 `MarkdownTheme`、`BlockRendererRegistry` 和 `MarkdownInteractionHandler`。Paragraph/Heading/Code 文本继续由 DrawPhase 渐显；List/Quote 是稳定递归容器；分割线只执行 Block enter；Unsupported 保留可读原文。
11. Inline 预编译为 `AnnotatedString` 和 `LinkAnnotation`，只在内容、主题或交互配置变化时重建。库只回调链接，不自行打开 URI；示例仅允许 HTTP/HTTPS。
12. `CodeHighlighter` 是可替换接口。默认实现封装 Highlights 1.1.0，未知语言不猜测；每个 Block 的异步结果按 contentVersion 与原始代码校验，旧结果不能覆盖新 revision，复制始终使用原始代码。

## 选择依据

### JetBrains 的优势与限制

- 能直接表达 stable children 与 unstable tail，稳定前缀 Block 可复用同一领域对象；
- 逐字符流式解析与 Complete 在覆盖样本中收敛为等价文档；
- 1K/10K parse＋transform 远低于门禁；
- 单个 50K 未闭合段落的 unstable tail 仍需要线性处理，Pixel 3a P95 超过 100ms。

### commonmark 的定位

- 0.30.0 对长输入的全量解析明显快于当前 JetBrains unstable-tail 路径，并支持 Android、SourceSpan 和所需扩展；
- 没有增量解析 API，因此通过稳定 Block 内容缓存避免重复领域转换，而不是伪装成增量 parser；
- 作为独立 module 和显式 factory 存在，不污染 core，也不在运行时自动切换；
- 许可证为 BSD-2-Clause，必须进入第三方依赖声明。

## 后果

### 正向

- Parser、领域模型、Compose 渲染、动效和宿主交互之间保持单向依赖；
- 真实 Markdown 结构重解释不会误触发后缀渐显；
- 稳定历史 Block 在尾部更新时可以跳过领域转换、Compose 重组和文本布局；
- 富文本、代码高亮和后续新 Block 可以沿注册表与类型化 Inline 扩展；
- 默认 DrawPhase 的视觉时间线、FollowController 和滚动动效没有被本阶段修改。

### 成本与限制

- 当前有两个 parser adapter，需要维护规范语义对齐测试与依赖许可；
- JetBrains 主解析器的 50K 单长段落性能门禁未通过；
- commonmark 是全量 parser，不具有 JetBrains 的 unstable-tail AST 能力；
- 表格、图片渲染、数学公式、HTML、自定义组件和文本选择仍未实现；图片/HTML/表格只保证可读 fallback；
- 120Hz 与复杂 Markdown 的大规模 Release 性能仍需后续阶段验证。

## 被否决方案

- 在 `markdown-core` 暴露 JetBrains 或 commonmark AST：破坏可替换边界；
- 用正则实现一期 Markdown：无法可靠处理嵌套 Inline、源码范围和结构重解释；
- 因 50K 指标直接在运行中切换 parser：会让文档身份、推测状态和性能行为不可复现；
- 为了避免富文本改造而让 DynamicLayout 静默忽略样式：会造成视觉与语义不一致；
- 由库直接打开不可信内容中的链接：越过宿主安全策略和交互所有权。

## 后续条件

- 若要调整默认 parser，必须比较两侧完整 GFM 语义、R8/API 26、内存、稳定前缀转换次数与真实流式样本，而不能只依据单个 50K 纯文本结果；
- Parser 默认决策完成前，两个 adapter 都保持显式选择，示例继续标明当前使用项；
- 后续表格、图片和自定义 Inline 必须扩展领域模型与 Renderer Registry，不能把第三方节点直接交给 Compose；
- 复杂 Markdown 性能验证继续把 parser/transform 与 DrawPhase 绘制风险分开判定。

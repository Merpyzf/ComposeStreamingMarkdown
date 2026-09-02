# Markdown 解析与渲染基础阶段验证报告

- Status：Verification（功能与 fallback 兼容通过；JetBrains 50K 解析门禁失败，默认选择待定）
- Date：2026-08-29
- Mode：Local-first
- Branch：`feature/markdown-parser-rendering-foundation`
- Baseline：`548cdeb`
- ADR：[`0006-markdown-parser-rendering-foundation.md`](../decisions/0006-markdown-parser-rendering-foundation.md)、[`0007-markdown-typography-and-list-layout.md`](../decisions/0007-markdown-typography-and-list-layout.md)

## 结论

本阶段已经从临时普通段落 adapter 迁移到正式 Markdown 架构：会话型 parser 协议、深度不可变 Block/Inline 模型、递归 diff、类型化富文本、正式 Block renderer、链接/复制交互和 Highlights 代码高亮均已接入同一流式链路。

功能结论为通过：Pixel 3a 上 `markdown-compose` 31 项与示例 App 11 项设备测试全部通过，完整最终语义、富文本渐显、稳定历史 Block、链接单次回调、代码复制、标题排版、列表方向与底部操作区均有自动化证据。API 26 上两个 parser、Highlights、富 Markdown Renderer 与排版定向测试通过；minified APK 实际运行并输出 `R8_SMOKE_OK`。

解析性能结论需要分开记录：

- JetBrains 0.7.9 在 1K/10K 场景明显通过门禁；
- 单个 50K 不稳定长段落 parse＋transform P95 为约 129–149ms，超过 100ms 目标；Complete 为约 184–215ms，仍满足 250ms；
- 触发预设 fallback 条件后新增 commonmark-java 0.30.0 adapter。最终 Pixel 3a 50K 确认矩阵的 parse＋transform P95 为 6.01–7.32ms，Complete 为 5.12–5.44ms，50,000 字符零丢失；
- 两个 adapter 都是显式选择，不在流式过程中自动切换。JetBrains 仍是示例当前主解析器，默认调整留给独立决策。

DrawPhase 继续是默认文本渐显后端。本阶段没有修改 500ms Swift easing、100ms 启动窗口、RevealLedger、FollowController 或滚动动效；已知长文本绘制风险继续独立记录。

## 已实现范围

### Core 与 parser

- `MarkdownParserFactory` / `MarkdownParserSession` / `MarkdownParseRequest`；
- Initial、Append(range)、Replace、Reparse 与 Complete 规范解析；
- Reset 销毁旧 parser session，过期结果不覆盖新 revision；
- Paragraph、H1–H6、List/ListItem、BlockQuote、CodeBlock、ThematicBreak、Unsupported；
- strong、emphasis、strikethrough、inline code、link、soft/hard break；
- 独立 SourceRange 与 rendered UTF-16 range；
- 基于父锚点、源码起点和同起点序号的稳定 BlockId；
- 容器与叶节点递归 diff；只有可见文本及样式严格前缀一致时产生 Append；
- 一层未闭合 strong/emphasis 推测，Complete 恢复规范字面内容；
- JetBrains stable children 对象缓存与 commonmark 稳定前缀内容缓存。

### Compose

- `MarkdownTheme`：标题比例及独立行高/平衡换行、语义列表 marker/gutter、引用、代码块、inline code、链接和分割线；
- `AnnotatedString` + `LinkAnnotation` 富文本，嵌套样式可组合；
- Paragraph/Heading 使用 DrawPhase；List/Quote 递归渲染；marker 与首个文本叶共同进入；
- 代码块支持语言标签、横向滚动、原始代码复制和 Highlights 后台高亮；
- 高亮 strict-append 期间保留旧前缀颜色，过期 contentVersion 结果不能覆盖当前代码；
- Unsupported 使用可读 fallback，不崩溃、不静默丢弃原文；
- `MarkdownInteractionHandler` 只派发链接和复制事件，URI 安全策略属于宿主。

### 排版与宿主操作区修复

本阶段后续视觉复核发现并修复了四项问题：

- H1 使用 17sp 正文的 1.75 倍字号时仍继承 26sp 固定正文行高，并在 Pixel 3a 气泡宽度下留下单独一个“础”；修复后标题行高为约 37.19sp，并使用 `LineBreak.Heading`，实际画面稳定为“流式 Markdown / 渲染基础”；
- 有序列表 marker 继承 `ContentOrRtl` 后显示为 `.1`；修复后 marker 固定 LTR，并由 `startNumber + itemIndex` 生成连续 `1. / 2. / 3.`；
- 无序、任务与嵌套列表不再显示原始 `-` 或重复累加 20dp padding，而是使用 `• / ◦ / ▪`、`☑ / ☐` 和共享最宽 gutter；普通嵌套层级增量为 32dp；
- “回到最新”从覆盖 LazyColumn 的浮层移动到独立底部操作区，Pixel 3a 自动化与人工截图均确认其边界不与 Markdown viewport 相交。

`ListItemBlock.sourceMarker` 继续保留 parser 原始信息，但不驱动视觉。仅 source marker 变化不会增加视觉 contentVersion；任务状态、列表类型和起始序号变化仍按结构替换处理。

## 未进入范围

- 表格、图片实际加载、数学公式、HTML 渲染、自定义组件；
- 文本选择、自定义上下文菜单和链接预览；
- parser 运行时自动切换；
- DrawPhase 长文本性能优化、FollowController 改动和 120Hz 最终视觉门禁。

## 自动化验证

### JVM / Compose 单元测试

- Core：Append、Snapshot、Complete、Cancel、Reset、revision、最新等待槽、过期结果保护、递归 diff 与 MotionIntent；
- JetBrains：所有一期节点、逐字素流式收敛、稳定前缀对象复用、不完整语法、转义、UTF-16/Unicode 范围；
- commonmark：一期规范语义、稳定 ID、稳定 Block 复用、受控尾部推测、50K 零丢字，以及与 JetBrains 的支持范围语义对齐；
- Compose：Highlights 范围、未知语言、缓存 strict append、旧异步结果保护、嵌套 AnnotatedString 与链接回调。
- 最终统一验证：Core、JetBrains、commonmark、Compose 与 App 单测，两模块 lint，Android 测试源码，Macrobenchmark 及 R8 构建全部通过。

### Pixel 3a / API 32

- `:markdown-compose:connectedDebugAndroidTest`：31/31；
- `:app:connectedDebugAndroidTest`：11/11；
- 富文本完整语义从首帧可访问；
- alpha 帧不增加 composition 或 text layout；
- 尾部 Block 更新时稳定历史 Block 不新增 composition/layout；
- 链接只回调一次，代码复制与原始代码完全一致；
- Unicode、CJK、emoji、组合字符和 RTL 无非法范围或崩溃。
- 320dp / 393dp / 600dp 与 fontScale 1.0 / 1.3 / 2.0 的标题无单字孤行、裁切或重叠；
- LTR/RTL、多位序号、三层嵌套、任务 marker、兄弟 gutter 对齐与 32dp 层级增量通过；
- 人工视觉复核确认 H1 两行平衡、列表 marker 规范且“回到最新”位于内容卡片之外。

### API 26 与 R8

- API 26 `MarkdownDependencyCompatibilityTest`：1/1；JetBrains、commonmark 与 Highlights 均实际执行；
- API 26 `MarkdownRichRenderingTest`：1/1；一期递归 Block、链接和代码复制通过；
- API 26 `MarkdownTypographyLayoutTest`：4/4；标题行分割、fontScale、LTR/RTL、一至三位序号、嵌套、任务列表及自定义 renderer 上下文通过；
- `:app:assembleR8Smoke`：通过 R8 shrink/optimize；
- 安装 minified APK 到 API 26 后启动仅属于 `r8Smoke` source set 的运行入口，两个 parser 与 Highlights 执行完成，UI 输出 `R8_SMOKE_OK`；
- `r8Smoke` 不改变普通 Debug、Release 或 Benchmark 的实现与选择，只作为防止“依赖被裁掉导致假通过”的可重复验证入口。

## Pixel 3a Release 解析数据

设备：Google Pixel 3a (`sargo`)，Android 12 / API 32，60Hz。每场景 3 次，`CompilationMode.Full()`，等待请求上限固定为 1。

| Parser / 场景 | parse＋transform P95 | Complete | source-to-render P95 | 字符 | 判定 |
|---|---:|---:|---:|---:|---|
| JetBrains / 1K single, chunk1/8ms | 1.80–1.85ms | 0.95–1.53ms | 45.79–47.16ms | 1000/1000 | 通过 |
| JetBrains / 10K multi, chunk16/16ms | 1.88–2.06ms | 7.78–14.96ms | 42.12–53.43ms | 10000/10000 | 通过 |
| JetBrains / 50K single, chunk48/8ms | **约 129–149ms** | 约 184–215ms | 仅诊断 | 50000/50000 | **P95 失败** |
| commonmark / 50K single, chunk48/8ms | **6.01–7.32ms** | 5.12–5.44ms | 53.91–87.65ms | 50000/50000 | 通过（显式备选） |

### 排版修改后的 1K/10K 回归

使用同一 Pixel 3a、相同 Macrobenchmark 场景各运行三次。标题和列表代码不进入纯段落样本，但该矩阵用于确认主题/模型整理没有污染 parser、diff、会话与展示主链路。

| 场景 | 修改前 parse P95 | 当前 parse P95 | 修改前 source-to-render P95 | 当前 source-to-render P95 | 判定 |
|---|---:|---:|---:|---:|---|
| 1K single, chunk1/8ms | 1.80–1.85ms | 1.64–1.90ms | 45.79–47.16ms | 42.31–44.75ms | 上界约 +2.5%，通过 10% 回归线 |
| 10K multi, chunk16/16ms | 1.88–2.06ms | 1.92–2.02ms | 42.12–53.43ms | 50.02–51.47ms | 未退化，且保持 ≤32ms / ≤100ms |

两场景最终字符分别为 1000/1000、10000/10000，最大等待请求均为 1。当前 DrawPhase 综合帧 overrun 仍未通过既有严格帧门禁；这是已记录的后端风险，本次排版回归不将其改写为通过，也没有改变默认后端。

JetBrains 的 50K 问题集中在单个持续增长且尚未稳定的段落。稳定多 Block 场景仍可复用 stable children；取消策略调整为“运行完成但过期不发布”后，50K P95 没有改善，证明主要成本不是重建领域模型，而是 unstable tail 本身。

commonmark 的结果不能被解释为“增量解析更快”：它每次进行全量规范解析，但 0.30.0 对此纯文本长段落的实现明显更快。其稳定前缀 Block 通过内容缓存复用，尾部仍全量转换。默认选择需要继续覆盖真实复杂 Markdown、R8/API 26 与内存，而不是只看这一场景。

## 风险与待验证项

1. JetBrains 主解析器没有通过 50K 单长段落解析门禁；当前阶段不能宣称其性能全面验收完成。
2. commonmark 没有增量 AST，会在复杂不稳定尾部上重复全量解析；需要真实流式 Markdown 样本验证。
3. commonmark 官方声明 Android 为 best-effort；API 26 与 R8 runtime smoke 已通过，但仍需更多系统版本和真实复杂输入覆盖。
4. Highlights 高亮已完成正确性测试，但大代码块后台耗时和缓存内存尚无独立 Macrobenchmark。
5. DrawPhase 的长段落 `N+1`/mask 绘制风险仍存在，未作为 parser 功能门禁否决项。
6. 120Hz 未验证。

## 实施偏差

- 方案示例将 `MarkdownParseRequest.sessionId` 写为 `Long`，但现有正式会话、文档状态、渲染事件和缓存已经统一使用 UUID `String`。实现选择复用同一身份类型，避免同时维护两个会话 ID；会话隔离、Reset 换代和过期结果校验语义没有变化。

## Gate 判定

| 门禁 | 结果 |
|---|---|
| 一期 Markdown 节点与 fallback | 通过 |
| 静态、流式、Complete 语义 | 通过 |
| UTF-16 / Unicode / CJK / RTL | 通过 |
| 结构重解释不伪装 Append | 通过 |
| 富文本渐显与稳定历史 Block | 通过 |
| 链接与代码复制 | 通过 |
| 高亮旧结果保护 | 通过 |
| JetBrains 1K ≤16ms、10K ≤32ms | 通过 |
| JetBrains 50K ≤100ms | **失败** |
| 50K Complete ≤250ms | 两侧通过 |
| commonmark 50K fallback | 通过 |
| API 26 / R8 fallback 兼容 | 通过定向 smoke；完整版本矩阵后续扩展 |
| 120Hz | 待验证 |

阶段应保持 `Verification`：架构和一期功能可以继续作为正式基础使用；parser 默认的最终选择及 fallback 兼容门禁仍需明确完成。

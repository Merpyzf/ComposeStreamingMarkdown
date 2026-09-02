# 本地迁移进度

> 本文件是当前本地工作的活跃状态唯一入口。只在开工、形成证据、作出结论和交接时更新，不记录百分比、命令流水或逐次对话。

## 执行模式

- Mode：Local-first formal library development
- Authorized：2026-09-01，用户要求实现 Motion/Table 正式门禁与独立默认化计划
- Remote：未推送、未创建或修改 GitHub Issue / Project / PR
- Branch：`codex/beta-performance-finalization`
- Baseline：`198cd59`
- Swift behavior baseline：`95bb755`
- Latest implementation：Motion Reference v2、Recorded active-band、VisibleRows、内部 presentation index、ABI 基线及 fail-closed 正式运行器；尚未提交
- Working tree：dirty（本阶段实现、测试和文档；未推送）

## 当前工作

- Stage：Motion/Table fixed60 正式裁决
- Status：Limited Beta NO-GO / 120Hz Gate Failed
- Goal：冻结 Motion Reference v2，以严格零像素和 exact FrameTimeline 分别裁决 Recorded active-band 与 VisibleRows 能否成为 60Hz Limited Beta 默认，并在两条线都通过严格 120Hz 后关闭 Motion/Table Stable-ready。
- Default reveal backend：`DrawPhaseTextRevealBackend`，本阶段保持不变。
- Primary parser：JetBrains Markdown 0.7.9，示例显式使用。
- Explicit fallback：commonmark-java 0.30.0；因 JetBrains 50K 单长段落未达 100ms P95 门禁而建立，不在 session 中自动切换。
- Current conclusion：实现、严格像素/功能回归和 fail-closed 证据基础设施已建立；Pixel 3a fixed60 已分别发现 Recorded integrated 退化与 VisibleRows 首次/帧/layout 失败，因此两条线路均 **不得默认化**。当前默认保持 DrawPhase / AllRows，既有正式结论仍为 `120Hz Gate Failed`。完整状态见 [`beta-performance-finalization.md`](reports/beta-performance-finalization.md)。

## 能力队列

| 能力 | 状态 | 当前证据 | 下一门禁 |
|---|---|---|---|
| 会话型解析协议 | Implemented / Verified | Initial、Append、Replace、Reparse、Complete；一个运行解析＋一个最新等待；零丢字、Reset 生命周期和过期结果保护单测 | 真实长会话内存与异常恢复矩阵 |
| 不可变 Markdown 模型 | Implemented / Verified | Block/Inline、SourceRange/rendered range、稳定 ID、contentVersion、递归 diff | 表格、图片、数学等后续节点 |
| JetBrains parser | Functional Passed / 50K single-tail Gate Failed | 节点、逐字素流式、Complete、stable children；1K/10K 通过 | 50K 单长段落与 Complete 性能或默认策略决策 |
| JetBrains 结构一致性保护 | Pixel 3a 60Hz Passed / Verification | 高风险检查点、局部规范尾窗、发布前 corrective rebuild、Complete 零意外纠正；1K/10K/50K 结构 P95 通过 | 50K Complete ≤250ms、120Hz |
| commonmark fallback | Functional / 50K / API 26 / R8 Passed | 支持语义对齐、尾部推测、稳定 Block 缓存；50K P95 6.01–7.32ms；API 26 和 minified runtime smoke | 真实复杂流式样本、内存 |
| Compose Block renderer | Implemented / Pixel + API 26 Verified | Paragraph、Heading、List/Task、Quote、Divider、Code、Fallback；标题平衡换行、语义 marker、RTL gutter；31/31 Pixel 设备测试、API 26 定向测试 | 更多自定义字体矩阵 |
| 富文本与链接 | Implemented / Verified | AnnotatedString、嵌套样式、LinkAnnotation；短按链接只回调一次、长按进入选择 | 链接预览后续扩展 |
| 代码高亮与复制 | Implemented / Verified | Highlights、语言别名、latest-wins、原始代码复制 | 大代码块性能与缓存上限 |
| 高速渐显调度 | Pixel 3a 60Hz Motion Gate Passed / Verification | 无打字机队列；BlockEnter/TextAppend 独立；Adaptive 最多 5 批；200/20ms motion-only P95/P99 通过；Complete 不延长绝对 deadline | 120Hz；integrated 同帧预算独立收敛 |
| 结构与高亮收敛 | Implemented / Functional Verified | 尾部 StructureSettle 160ms；高亮静止 120ms 后以 120ms 双层交叉淡化提交 | API 26 与大代码块内存/帧耗时 |
| 双 Slot 重新生成 | Implemented / Pixel Verified | 两个独立 Session/Ledger/List/Follow；旧内容保留到新文档首帧布局，单一语义 | 更多连续重新生成压力场景 |
| 流式几何稳定 | Functional + 1K/10K Performance Passed / Verification | 外置 GeometryState、递归阅读锚点、确定性删除回退、placement 补偿、Following/Paused/UserInteracting 集成；Pixel/API 26 新路径与 5% 非 DrawPhase 门禁通过 | 120Hz |
| DrawPhase 渐显 | Default Reference / Recorded Candidate / fixed60 NO-GO | Motion Reference v2 严格像素与功能通过；Recorded draw-only 有局部收益，但 1K/10K integrated 有效退化 | 修正 integrated 绘制退化后以新 source identity 重跑 fixed60 |
| GFM 表格 | AllRows Default / VisibleRows Candidate / fixed60 NO-GO | VisibleRows 横向帧显著改善，但首次 >250ms、P95>0，且新列 layout 130 超过窗口上限 91 | 消除重复 layout、收敛首次呈现后以新 source identity 重跑 fixed60 |
| 块级图片 | Lifecycle + Interaction + Geometry Verified | Scope/request 身份、精确取消、陈旧回调隔离、实际 Frame 解码、最多一次目标重载；三态宿主点击与独立重试保持 | 120Hz；更多宿主自定义 Loader 压力样本 |
| 数学公式 | Lifecycle + Inline Baseline Verified | 多会话 KaTeX 取消隔离、槽污染防护、有界 cache/池、20 次 Reset 内存；专用 InlineObject DrawPhase 在 Pixel/API 26 达到 1px baseline | 120Hz；更多字体与复杂富文本组合 |
| 文本选择与复制 | Pixel 3a + API 26 Passed / Verification | 分区 SelectionState、固定 snapshot、资源冻结、系统 Copy、50K TextView P95 171.66ms | 120Hz；更多系统文本菜单/OEM 样本 |
| 发布 Sample | 11-case Catalog / Verification | 双语能力目录、静态／流式共用 Session、黑白明暗主题、完整长内容入口与确定性录屏路由 | 11 条 README 录屏附件、完整尺寸与深色设备矩阵 |
| 输入安全与 Stability Lab | Foundation + Pixel/API 26 Replay Passed / Verification | 64K 原子拒绝、单节点 fallback、无正文诊断；20 个 bootstrap seed→1,000 隔离案例零失败；两设备三场景与 R8 runtime 通过，并修复两个真实缺陷 | 10K JVM、300/1,000 Android 与 120Hz |
| HTML/行内图片 | Deferred | 当前保持完整可读 fallback | 后续独立能力组 |
| 120Hz 二级门禁 | Formal Gate Failed | 既有 OPPO 报告证明 Motion 高频、默认 DrawPhase、integrated 与 500-cell 超过 8.33ms 帧预算；新候选尚无合格 fixed120 AB/BA 证据 | 停止 Mirror、完成系统扫描后先跑 OPPO；仅环境不合格时转 AOSP 类设备 |

## 已形成的设计结论

- `markdown-core` 只暴露 parser 协议和领域模型；JetBrains/commonmark AST、Compose 类型和 Android 类型均未泄漏。
- 现有正式会话层已经使用 UUID 字符串作为跨状态、渲染和缓存的统一身份；`MarkdownParseRequest` 沿用同一 `String` sessionId，未另建与其并行的 `Long` 身份。
- BlockId 固定使用父级锚点、源码起点和同起点序号，不包含节点类型、内容或结束位置。
- DocumentDiffer 递归处理容器；只有可见文本严格前缀且旧前缀样式、链接和结构一致时才输出 Append。
- parser session 在单一后台上下文工作。持续更新不取消并破坏第三方可变 parser；过期结果完成后丢弃，等待槽只保留最新请求。
- Complete 始终执行规范解析；推测只允许不稳定尾部一层 strong/emphasis，失效时以 Replace 发布。
- JetBrains stable children 与 commonmark 稳定前缀缓存均复用领域 Block；尾部 revision 不重新组合稳定历史 Block。
- `MarkdownTheme`、`MarkdownInteractionHandler`、`BlockRendererRegistry` 和 `CodeHighlighter` 互相独立，可继续扩展节点、视觉和宿主行为。
- 标题行高按缩放后字号独立计算并使用 `LineBreak.Heading`；不通过动态缩字制造流式字号跳变。
- `ListItemBlock.sourceMarker` 只保存 parser 元数据；视觉 marker、实际序号、嵌套深度与共享 gutter 由 `MarkdownListItemPresentation` 提供。仅 source marker 变化不触发视觉替换。
- “回到最新”位于独立底部操作区；首次拖动进入 `PausedByUser` 后才占位，并在返回流程中保持到重新 Following。
- 链接安全策略属于宿主；库不自行打开不可信内容中的 URI。
- parser 和 reveal backend 都不允许根据文本长度在流式 session 中自动切换。
- 动画只表达“内容何时到达”，不控制输入、解析、文档发布、最终排版或语义；禁止逐字符、逐 token 串行动画和额外视觉发布节拍。
- BlockEnter 与 TextAppend 使用独立绝对时间线；新 revision 第一帧完成最终布局，绘制 alpha 为 block 与 suffix 两条时间线的组合。
- 默认 Adaptive/Lightweight 每个 Block 最多保留 5 个常规未完成 revision 批次；溢出的最旧批次从当前 alpha 连续用 80ms 结清。FullFidelity 不限制批次，只用于显式 SwiftReference 等高保真场景。
- StructureSettle 只作用于 Append/Complete 触发的最终尾部结构重解释；Snapshot、缩短、普通替换、Reset 和 Cancel 不播放。
- Follow 只监听布局几何，不监听文本 alpha、高亮或结构动画帧；非零系统动画缩放同时调整滚动时长、速度和加速度，Reduce Motion 立即完成全部动效。
- “重新生成”是示例宿主的双 Slot 交接能力，不进入 Markdown 领域模型和 TextRevealBackend。
- `MarkdownGeometryState` 是 presentation 基建，不进入 `markdown-core`；它只记录实际尺寸变化，普通 revision、Reveal alpha 和资源淡入帧不得产生 GeometryEvent。
- Paused/Disabled 使用稳定 BlockId＋可选 rendered offset 保持阅读锚点；UserInteracting 期间只使用 placement 反向偏移，程序滚动必须为零；Following 继续完全由既有底部 Follow 时间线负责。
- 表格列宽在 header＋首个完整数据行后锁定，Complete 最多精确收敛一次；图片默认最多一次真实比例提交；数学 artifact 先提交几何、后执行无重影 fade-through。
- JetBrains 增量 parser 的空行稳定边界不能直接作为 fenced code、缩进代码和 loose list 的规范边界。高风险检查点必须在不可变文档发布前对活动尾窗做同 flavor 规范校验，发现差异时当前 revision 直接发布规范结果并重建尾窗。
- 结构校验只允许随检查点和活动尾窗增长，不得随累计 token 扫描完整文档；逃逸审计以 mutation boundary 加一个稳定前序 root 推导，禁止固定 root 数回看。
- Complete/Cancel 仍由规范解析裁决，但已经闭合的结构不得到 Complete 才首次纠正；该情况必须进入 `unexpectedTerminalCorrections` 并让回归测试失败。
- 长尾资源不进入 `markdown-core` 平台边界：数学扫描独立为纯 Kotlin 模块，Coil 与 KaTeX/WebView 分别位于可选 adapter 模块。
- 无数学候选的 Append 会话只扫描新增后缀和一个字符边界；发现候选后恢复完整状态机，Complete 始终完整扫描。该优化不改变源码、UTF-16 range 或最终语义。
- 表格 renderer 默认最多处理 500 cells；自然宽高共用预布局缓存，横向按列惰性组合，可见 cell 的 Compose child 只测量一次；更大表格保留类型化模型并显示完整源码 fallback。
- 图片默认禁止网络；便利 Coil loader 对初始 URL 和每次重定向复核 HTTPS host allowlist，宿主注入 loader 必须承担同样责任。
- 图片查看是宿主能力：库只在用户点击时同步派发 `MarkdownImageClickEvent`，不主动打开 URI、页面或 Dialog，也不传递解码对象。宿主可复用注入的 ImageLoader 获得缓存，但必须独立校验目标地址。
- Loading、Ready 和 Error 都可派发查看事件；Error 的“重试图片”是独立操作，不回调查看事件。策略禁用、URL 不允许或无 Loader 时只显示不可点击 fallback。
- KaTeX 只运行 APK 内 0.18.4 dist，WebView 池 ≤2、artifact cache ≤128 项/16MiB；首槽按需创建，第二槽仅在资源管线静默 1 秒后预热；公式失败、超限和未就绪都保留原始 LaTeX，文档发布不等待资源。
- 资源请求使用 Scope/session/Block/localId/generation 完整身份；LifecycleState 只取消本 presentation 的请求，不关闭共享 ImageLoader/KaTeX renderer，也不在 Reset 清空全局 cache。
- 图片首个 decode target 来自实际占位 Frame；只有真实比例后的目标尺寸无法被已有 decode 覆盖时允许一次重载。Retry 和替换必须创建新 generation，旧回调不得提交。
- BasicText inlineContent 在 Pixel 3a 的高公式矩阵出现约 2.14px 行边界越界，已按 ADR 0014 切换为仅接管 inline object Block 的专用 DrawPhase 后端；普通文本默认后端和 RevealLedger 保持不变。
- KaTeX 取消中的 JavaScript 槽必须销毁并补建，不能直接回池；Reset 保留有界 cache，`clearMemoryCache()` 与宿主最终 `close()` 分离。
- 文本选择冻结的是 presentation，不是 Session。选择期间 input/parser/Complete 和 latest state 必须继续推进；隐藏 revision 不发布 presentation、资源或 Reveal，清除时只展示最新 revision。
- 相邻 Paragraph/Heading/Unsupported 可以共享选择区；List、Quote、Code 独立；表格、图片、块公式、inline object 与不支持原生选择的后端必须排除。marker、语言标签和复制按钮不得进入选区。
- 每个选择区持有独立 Foundation `SelectionState`。异步图片/公式完成结果在选择期间只保留 current RequestId 的 latest-wins 值，不得改变可见资源状态和几何。
- 全文入口使用固定 revision 的语义 snapshot；库不拥有 Sheet、Dialog 或页面。50K 组件统一使用 selectable TextView，不按长度运行时切换。
- Stability Lab 只接收版本化人工语料和最小化回归；所有输入都必须可离线重放并通过人工审查。
- 默认 Session 源码上限为 65,536 UTF-16 code unit。全局超限原子拒绝并保留最后安全文档；单节点超限显示包含对应完整源码的 Unsupported fallback，不允许静默截断。
- Stability Worker 使用 256MiB 独立进程、每进程最多 50 案例和 3 秒 heartbeat 超时；OOM、StackOverflow、异常退出与无响应均为硬失败。
- 生产稳定性诊断只能输出阶段、类别、区间统计和结构 SHA-256 指纹，不得包含正文、URL、LaTeX、代码、异常原文或用户输入。
- Android Stability Replay 只存在于 Benchmark 变体，资源全部由本地可控后端驱动；回放必须复用正式 DrawPhase、Reveal、Geometry、Follow、Selection 和 ResourceLifecycle。

## 当前验证

### Motion/Table 正式门禁裁决

- 公共 API：Core 文档索引恢复为 internal；Compose 使用独立 internal presentation index；移除公开的有效变化与 presentation 抑制计数；Kotlin ABI dump/check 以 `198cd59` 固化基线。
- Motion Reference v2：统一 RevealFrameClock、duration scale、选择恢复与单调 epoch；Reduce Motion 直接最终态且资源请求不重启；Adaptive 溢出使用 80ms 单调 Hermite 接管，FullFidelity/Structure/Follow 时间线不变。
- Recorded active-band：稳定区只绘制一次，活跃 Path 记录到联合 band；alpha-only 帧不重新录制；完成、layout mismatch 与回退路径清理 retained layer。严格 ARGB 对比不容忍 `1/255`。
- VisibleRows：保留完整表格高度、LazyRow、Cell 与列宽锁定，只物化真实可见行和有方向的预取窗口；首帧未知 viewport 回退 AllRows，完整 CollectionInfo 与当前可见 Cell 语义保留。
- 正式运行器：拒绝 `automatic`，区分 fixed60/fixed120，记录 requested/active refresh、虚拟显示和切换次数；FrameTimeline 缺 slice、原始 overrun 或目标帧时 fail closed；callback cadence 仅为诊断；AB/BA 两批各五轮独立判定并冻结完整 dirty source identity。
- 功能证据：API 26、API 32 定向矩阵均 63/63，API 26 R8 runtime 为 `R8_SMOKE_OK`；三设备最终 Motion Reference v2 包绑定冻结后的完整 dirty source identity。
- fixed60 结果：Recorded 的 1K/10K integrated 未严格优于 Reference 且多轮超门禁；VisibleRows 首次 330.081ms、横向 overrun P95/P99 1.477/1.663ms，并出现新列 layout 130 > 91。两条线均 fail closed，不切默认。
- 状态文件：[`beta-performance-finalization.md`](reports/beta-performance-finalization.md)、[`0019-beta-performance-finalization.md`](decisions/0019-beta-performance-finalization.md)。

### 自动化

- Core、JetBrains、commonmark、Compose 与 App JVM 测试：通过；
- Pixel 3a `markdown-compose` 全量设备测试：57/57；
- Pixel 3a `:app:connectedDebugAndroidTest`：13/13；
- 富文本语义、alpha 帧 composition/layout、稳定历史 Block、链接、复制和 Unicode 范围：通过；
- Benchmark / Macrobenchmark 编译：通过；
- 最终全量 host 测试、两模块 lint、Android 测试源码编译、Macrobenchmark 编译与 `assembleR8Smoke`：通过；
- API 26：文本选择 7/7、排版/RTL/链接/复制 5/5、两个 parser＋Highlights smoke 1/1；
- R8：`assembleR8Smoke` 通过，API 26 实际启动显示 `R8_SMOKE_OK`；
- 120Hz：待验证。

### 长尾渲染阶段验证

- Host：Core、parser extensions、JetBrains、commonmark、Compose、Coil 与 App JVM 测试通过；逐字符长尾 Complete 等价和超限完整源码 fallback 通过；
- Pixel 3a：Compose 33/33、KaTeX 3/3、App 12/12，共 48/48；
- API 26：新增长尾 Compose 测试、KaTeX 2/2、App 12/12 通过；全量 Compose 32/33，唯一失败为既有 DynamicLayout 最终参考帧 7 个边缘像素最大 14/255；
- 人工检查：表格、HTTPS 图片成功/失败、HTTP 拦截、行内/块级公式、Follow 与 PausedByUser 行为成立；
- KaTeX 三轮性能：冷启动 616/927/841ms（P95 927ms），各轮 10 个不同预热公式 P95 70/71/81ms，达到 ≤1000ms / ≤100ms 门禁；
- 表格 Release-like：100-cell 首次呈现 P95 174.7ms（目标 ≤100ms）、500-cell P95 290.2ms（目标 ≤250ms）、500-cell 横向滚动 frameOverrun P95/P99 13.6/18.6ms（目标 ≤0/≤4ms），三项失败；
- 普通 Markdown 回归：1K parser/source-to-render P95 三轮中位 1.764/42.73ms，10K 为 2.054/48.45ms；两组展示均 ≤100ms、零丢字且最大等待请求为 1。10K parser 相对旧基线上界 1.80ms 增加 14.1%，10% 相对门禁失败；
- 工具说明：AGP 的 `connectedBenchmarkAndroidTest` 在设备枚举阶段触发 `path=null`，本轮使用同一 benchmark/app APK 通过 Android instrumentation 运行，保留 `CompilationMode.Full`、FrameTimingMetric 与 MemoryUsageMetric；
- 最终 host、四模块 lint、R8、benchmark 编译通过；最终代码的 R8 APK 在 Pixel 3a 冷启动 400ms、进程保持存活，目标进程日志无 runtime/WebView error；
- 该报告遗留的行内 baseline、资源 Reset 内存和 10K 5% 相对回归已由 ADR 0014 关闭；120Hz 仍待完成。

### Pixel 3a 解析门禁

| Parser / 场景 | parse＋transform P95 | Complete | 判定 |
|---|---:|---:|---|
| JetBrains 1K single | 1.80–1.85ms | 0.95–1.53ms | 通过（≤16ms） |
| JetBrains 10K multi | 1.88–2.06ms | 7.78–14.96ms | 通过（≤32ms） |
| JetBrains 50K single | 约 129–149ms | 约 184–215ms | P95 失败；Complete 通过 |
| commonmark 50K single | 6.01–7.32ms | 5.12–5.44ms | 显式 fallback 通过 |

### 排版修改后的回归

| 场景 | 当前 parse＋transform P95 | 当前 source-to-render P95 | 相对既有上界 |
|---|---:|---:|---|
| JetBrains 1K single | 1.64–1.90ms | 42.31–44.75ms | parse 约 +2.5%，展示更优；通过 10% 回归线 |
| JetBrains 10K multi | 1.92–2.02ms | 50.02–51.47ms | 均未超过既有上界；通过 |

Pixel 3a 人工视觉复核：H1 为两条平衡行；有序、嵌套和任务 marker 规范对齐；底部操作区不遮挡 Markdown。DrawPhase 帧风险仍按既有报告独立保留。

所有场景三轮最终 sourceLength 与目标一致，最大等待解析请求为 1，无解析失败；1K/10K/commonmark 50K 最终确认矩阵 3/3 通过。

### Swift 动效阶段真机数据

| 场景 | frameOverrun P95 / P99 | 判定 |
|---|---:|---|
| motion-only 200ms Swift | -12.12 / -1.79ms | 通过 |
| motion-only 150ms late retarget | -12.50 / -1.28ms | 通过 |
| motion-only 64ms continuous | -0.89 / -0.07ms | 通过 |
| motion-only 20ms high frequency | -12.16 / -11.44ms | 通过 |

200ms／20ms 旧 P99 异常已确认来自 Material Button 首次 ripple／shader；没有删除首轮样本，而是将冷启动与稳态动效拆开量测。两组修正后三轮均通过，四组均精确落底、无 inexact-distance 帧，最大活跃 Segment 为 9。独立冷启动 TTID 中位 760.8ms，不计入 Follow 轨迹。

| Integrated 场景 | parse＋transform P95 | source-to-render P95 | 相对 `c92534c` |
|---|---:|---:|---|
| 1K single / chunk1 / 8ms | 5.08ms | 46.66ms | 展示延迟通过；frame overrun P95/P99 1.80/14.97ms，帧门禁失败 |
| 10K multi / chunk16 / 16ms | 6.13ms（Recorded 对照） | 47.98ms（Recorded 对照） | Reference frame overrun P95/P99 16.64/20.49ms，帧门禁失败 |

两组 `maximumWaitingRequests = 1`、最终字符零丢失且 source-to-render ≤100ms。Reveal Ledger 已改用 vsync 时间戳和绝对 deadline：10K 计划尾债 458ms、设备观测 464ms；单 range 固定 500ms，FullFidelity stagger 总包络严格小于 600ms。完整证据：[`motion-release-acceptance-and-frame-stability.md`](reports/motion-release-acceptance-and-frame-stability.md)、[`0018-motion-release-acceptance-and-frame-stability.md`](decisions/0018-motion-release-acceptance-and-frame-stability.md)。

### 几何稳定性阶段验证

- Pixel 3a：Paused 阅读锚点位移 ≤1dp；UserInteracting 期间程序滚动为零，手势结束后补偿完整消费；同尺寸 content revision 不产生 GeometryEvent；图片与公式拖动期间延迟几何提交测试通过。
- API 26：新增表格、图片、公式与滚动补偿路径通过；唯一全量失败仍为既有 DynamicLayout 参考帧 7 个边缘像素、最大 14/255。
- Following Release-like：1K 每轮 21 个真实几何事件、10K 每轮 204–207 个，`geometryCompensationCount = 0`，最终距离底部为 0。
- Block 删除回退、前序 Block 删除补偿、嵌套表格 cell 锚点和按 BlockId 保存表格/代码块/块公式横向滚动状态已通过 Pixel 3a；新增两条锚点路径在 API 26 定向测试 2/2 通过。
- Thermal Status 0 最终复测，相对 `a78dbb5`：1K parser/source-to-render P95 中位 1.834/43.52ms，约 +4.0%/+1.8%；10K 为 2.008/46.62ms，约 -2.2%/-3.8%；两组均通过 5% 非 DrawPhase 门禁。
- 1K/10K frameOverrun P95/P99 约为 1.70/15.15ms 和 8.63/19.26ms；既有 DrawPhase 帧门禁仍失败，继续独立归因。
- 完整证据：[`streaming-content-geometry-stability.md`](reports/streaming-content-geometry-stability.md)、[`0010-streaming-content-geometry-stability.md`](decisions/0010-streaming-content-geometry-stability.md)。

### 流式表格稳定性阶段验证

- 双 parser 共享稳定器：表格首次规范确认后不可回退为 Paragraph；未闭合尾行只在换行、Complete 或 Cancel 时整行发布；严格前缀 Snapshot 按 Append 处理；
- Pixel 3a：Compose 41/41、App 12/12；API 26 本轮定向 7/7；host、lint、Benchmark/R8 通过；
- 最终录屏：Normal 64ms 连续两次、Slow 200ms、PausedByUser 200ms，共解码 1,455 帧；raw pipe 回退、已显示内容清空、表格消失/重复和网格/文字重影均为 0 帧；
- 轨迹：Slow 锁宽后 275 帧列边界固定为 337.5/599.5px；Following 连续 152 帧最大反向步长 0px；Paused 连续 169 帧 dx/dy 均为 0px；
- Thermal Status 0 的 Release-like 三轮：1K parser/source-to-render P95 中位 1.788/43.12ms，相对 `f7aa112` -2.5%/-0.9%；10K 为 2.085/32.55ms，相对基线 +3.8%/-30.2%；5% 非 DrawPhase 门禁通过；
- 1K/10K frameOverrun P95/P99 约为 0.93/14.83ms 和 5.40/15.04ms，既有 DrawPhase 风险继续独立保留；
- 完整证据：[`streaming-table-presentation-stability.md`](reports/streaming-table-presentation-stability.md)、[`0011-streaming-table-presentation-stability.md`](decisions/0011-streaming-table-presentation-stability.md)。

### 流式结构终态稳定性阶段验证

- Host：Core 40、parser extensions 16、JetBrains 31、commonmark 18、Compose 60、image-coil 2、App 24，共 191 项 JVM 测试通过；四模块 lint、Android test/Macrobenchmark 编译与 R8 smoke 通过；
- Pixel 3a：Compose 41/41、KaTeX 3/3、App 13/13；API 26 结构与兼容定向 2/2，minified R8 APK 显示 `R8_SMOKE_OK`；
- 差分矩阵覆盖 fenced/indented code、loose/nested list、列表内 quote/table/image/divider/code、Unicode/RTL、1/3/16/48 chunk、按换行切块、Snapshot、Complete、Cancel、Reset 与 revision 合并；
- Pixel 3a 四份最终录屏共 4,032 帧：Complete 前后视口相位位移约 0px，Following 116 帧最大反向步长 0px，Paused 750 帧 dx/dy 均为 0px；两次 Normal 都以 873 字符完成；
- Release-like 三轮结构 parse＋transform P95：1K 9.689–10.663ms、10K 20.636–23.751ms、50K 45.134–46.307ms，分别通过 ≤16/≤32/≤100ms；pending request ≤1、零丢字、`unexpectedTerminalCorrections = 0`；
- 50K Complete 仍为 535–556ms；10K integrated source-to-render 约 239–267ms，既有 DrawPhase 风险继续独立保留；
- 完整证据：[`streaming-structure-presentation-stability.md`](reports/streaming-structure-presentation-stability.md)、[`0012-streaming-structure-presentation-stability.md`](decisions/0012-streaming-structure-presentation-stability.md)。

### 图片宿主交互验证

- Host：Compose、image-coil 与 App JVM 测试通过；`markdown-compose`、App lint 和 `assembleR8Smoke` 通过，模块依赖未增加；
- Pixel 3a / API 32：图片交互相关富文本类 9/9，全量 Compose 43/43、App 13/13；
- 自动化覆盖 Loading、Ready、Error 精确单次事件、状态变化不主动上报、独立重试不派发查看事件、Disabled/无 Loader/策略拒绝不可点击、Reset 移除旧节点、alt 唯一语义和零 GeometryEvent；
- 人工链路：真实成功图点击只将示例状态更新为“已就绪”，失败图更新为“加载失败”，独立重试不改变宿主回调，Reset 恢复“等待点击”；全程未打开浏览器、Dialog 或全屏页；
- 决策证据：[`0013-host-owned-image-viewing.md`](decisions/0013-host-owned-image-viewing.md)。

### 长尾资源生命周期与行内基线验证

- Host：Compose/image-coil JVM、KaTeX Android test 源码、App、Macrobenchmark 编译通过；全量 test、lint、Debug assemble、R8 smoke 与 diff check 通过；
- Pixel 3a / API 32：Compose 48/48、App 13/13、KaTeX 7/7；API 26 富渲染定向 14/14、KaTeX 兼容/baseline 和 minified R8 runtime smoke 通过；
- Scope/session/request/generation 精确取消、两个 Slot 共享 renderer 隔离、陈旧图片/Retry/KaTeX 结果丢弃、Complete 保留与 Cancel fallback 均有自动化覆盖；
- 图片初始请求与实际 Frame 误差 ≤1px，仅在 decode 不足时发生一次目标尺寸重载；
- 真实 KaTeX 行内矩阵覆盖 Latin/CJK、LTR/RTL、明暗主题、fontScale 1.0/1.3/2.0、上下标/分数/积分/求和，baseline ≤1px 且内容位于行边界内；
- KaTeX 冷启动 474ms、预热 P95 72ms；20 次生成→Reset 后额外 managed heap 320B，active/waiting=0、WebView=1、cache=4 项/161,828B；
- Thermal Status 0 同机三轮相对 `561b397`：1K parse/source-to-render 中位 +2.9%/-3.7%，10K +1.1%/+4.3%，均通过 5% 门禁；managed heap 中位未增长；
- 完整证据：[`long-tail-resource-lifecycle-and-inline-baseline.md`](reports/long-tail-resource-lifecycle-and-inline-baseline.md)、[`0014-long-tail-resource-lifecycle-and-inline-baseline.md`](decisions/0014-long-tail-resource-lifecycle-and-inline-baseline.md)。

### 文本选择与复制基础能力验证

- Host：Core/Compose/App JVM、lint、Android test 源码、Macrobenchmark 与 `assembleR8Smoke` 全部通过；Compose BOM 2026.08.00 / Foundation 1.12.0 成为最低选择 API 基线。
- Pixel 3a / API 32：Compose 55/55、App 13/13；定向覆盖按触点长按命中、冻结、latest-only 恢复、排除节点、系统 Copy、50K 全文、异步图片几何冻结和链接短按/长按所有权。
- API 26：选择 7/7、排版/RTL/链接/复制 5/5、parser/highlight 1/1；minified R8 APK 冷启动成功并保持运行。
- 50K Release-like 三轮：Compose reference P95 255.01ms，超过 250ms；统一 selectable TextView P95 171.66ms，通过。语义 snapshot P95 ≤50ms，未发生 ANR/OOM。
- Thermal Status 0 同机三轮：关闭选择时 1K/10K source-to-render 相对 `61a5094` 为 +3.4%/-2.0%；默认启用但未选择的 1K/10K 为 -0.4%/+1.7%，通过 5% 非 DrawPhase 门禁。常驻 SelectionContainer 的 10K +10.2% 候选已被按需安装方案替代。
- Pixel 3a 固定链路录屏通过：代码正文长按命中实际单词，系统“复制/全选/选择更多文本”菜单可用，宿主全文弹层展示固定 revision 237；录屏 SHA-256 为 `130ff198a20bf6465a8ccb7a6edcd3a726a966955faac09d216c4db97fc8983a`。
- 完整证据：[`text-selection-and-copy-foundation.md`](reports/text-selection-and-copy-foundation.md)、[`0015-text-selection-and-copy-foundation.md`](decisions/0015-text-selection-and-copy-foundation.md)。
### 发布 Sample 验证

- 默认入口改为 11 个能力案例的极简目录，覆盖流式基础、排版、列表、代码、表格、公式、图片、选择、兼容回退、50K 简单长内容和 12K 复杂长内容；
- 每个案例拥有稳定 `demoId`、独立 Session、静态／流式模式、播放速度、渐显、连续跟随和滚动动效控制；
- 默认英文并提供完整简体中文界面与 fixture；主题统一为黑白灰明暗两套，不使用装饰性色；
- Sample 不包含远程生成、凭据输入、实时对话 transport 或对应构建依赖；远程网络仅保留在显式启用且受 HTTPS host allowlist 约束的图片案例。

### 确定性稳定性加固验证

- Core、两个 Parser 与 Compose 已接入默认 65,536 UTF-16 安全预算、类型化失败、O(n) 预检、显式栈遍历、完整源码 fallback 和无正文结构指纹；
- accepted corpus 当前是 20 个手工 bootstrap seed；每个派生 50 个计划，`:stability-lab:verifyQuick` 的 1,000 个 256MiB 隔离案例零失败；
- 回放发现 JetBrains loose list 内 fenced code 容器缩进错误，`9a9b9b7` 已修复并增加双 Parser 回归；
- Pixel 3a 跨结构回放发现 Quote 内 Table 因 intrinsic measurement 触发进程崩溃，`d497eaf` 已改为一次测量布局，定向 Compose 与正式回放通过；
- Pixel 3a 三条基础回放通过：跨结构场景最大帧间隔约 83.4ms；65,537 更新在 Parser 前失败且保留 65,536 安全文档；Complete→Reset 后图片/公式各取消一次、active request 为 0；
- API 26 同三条回放通过：跨结构完成，65K＋1 保留 65,536 安全文档，Reset 后图片/公式各取消一次且 active request 为 0；Pixel 3a/API 26 的 minified R8 runtime 均显示 `R8_SMOKE_OK`；
- 65K 边界场景 `frameOverrunMs P99` 约 401ms，继续作为 DrawPhase 超长文档性能债，不用安全拒绝正确性掩盖；
- 10,000 JVM、300/1,000 Android、120Hz 和完整发布分片仍未验证；
- 完整证据：[`deterministic-markdown-stability-hardening.md`](reports/deterministic-markdown-stability-hardening.md)、[`0017-deterministic-markdown-stability-hardening.md`](decisions/0017-deterministic-markdown-stability-hardening.md)。

## Gate 判定

- 已通过的历史基础能力：视觉契约、零丢字、latest-only 队列、稳定历史 Block、资源生命周期与选择回归。旧 60Hz/500-cell 数字仅保留为历史候选证据，不构成本轮默认化结论。
- 本轮已判定：Recorded active-band 与 VisibleRows 均未通过 fixed60 默认化门禁；失败即停止，因此没有补齐剩余 AB/BA 或默认路径复跑。
- 既有独立债继续保留：JetBrains 50K 单不稳定段落/Complete、API 26 DynamicLayout reference 像素差异与完整 stability 分片；不得用本阶段结果掩盖。
- **Limited Beta：NO-GO（两条候选均在 fixed60 命中停止条件）。**
- **Motion/Table Stable-ready：NO-GO（既有正式基线为 120Hz Gate Failed）。**

## 当前交接

- Current conclusion：候选实现、三设备 reference 与 API 26/API 32 功能回归完成，但 Recorded 和 VisibleRows 均在 Pixel fixed60 失败；默认继续为 DrawPhase / AllRows。
- Blockers for defaulting：Recorded integrated 绘制退化；VisibleRows 首次呈现、正向 P95 与新列重复 layout。Stable-ready 还要求修复后通过 fixed60、默认路径复跑及合格的 OPPO/AOSP fixed120 AB/BA。
- Exact next actions：
  1. Recorded 定位 integrated 中 layer 录制/回放与主线程调度退化，保留 draw-only 收益但不得牺牲 P99；
  2. VisibleRows 消除新列二次 layout，并把 500-cell 首次呈现收敛到 <=250ms；
  3. 各线路修复后独立冻结新 source identity，重跑同一 Pixel fixed60 AB/BA；仅通过线才切默认并复跑；
  4. 停止 AndroMeld Mirror、完成系统扫描；仅在 fixed60 通过后先跑 OPPO fixed120，环境不合格才转 AOSP 类设备；
  5. Motion/Table 之外继续独立关闭 50K parser 与完整 stability corpus。
- Reports：[`beta-performance-finalization.md`](reports/beta-performance-finalization.md)、[`0019-beta-performance-finalization.md`](decisions/0019-beta-performance-finalization.md)。

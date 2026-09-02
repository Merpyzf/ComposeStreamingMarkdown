# ADR 0015：文本选择与复制基础能力

- Status：Accepted
- Date：2026-08-30
- Extends：[`0006-markdown-parser-rendering-foundation.md`](0006-markdown-parser-rendering-foundation.md)、[`0010-streaming-content-geometry-stability.md`](0010-streaming-content-geometry-stability.md)
- Evidence：[`text-selection-and-copy-foundation.md`](../reports/text-selection-and-copy-foundation.md)

## 背景

Swift 基准通过 UIKit 文本视图自然获得局部选择，并提供独立的全文选择入口。Compose 版本已经把 Markdown 拆成稳定 Block、容器 chrome、表格、图片和公式等不同渲染路径，不能用一个覆盖全部页面的选择容器假设所有节点都属于同一段普通文本。尤其是表格、图片、块公式和包含行内对象的专用 DrawPhase 后端，如果强行进入原生拖动选区，会得到残缺文本、重复语义或错误的选择边界。

流式场景还增加了 revision 所有权问题：用户拖动选择时若 UI 持续替换文本，系统 selection offset、handle 和阅读位置都会失效；反过来暂停 Session 又会阻塞上游输入与 Complete，违背无损流式链路。选择必须冻结“展示”，不能冻结“输入与解析”。

## 决策

1. 采用两级选择。实时页面只选择可由 Compose 原生文本后端准确表达的区域；全文入口使用一个固定 revision 的语义快照，由宿主决定放入 BottomSheet、Dialog 或独立页面。
2. `BlockRendererRegistry` 为每类 Block 声明 `AdjacentText`、`IndependentText` 或 `Excluded`。连续 Paragraph、Heading、Unsupported 共享选区；List、BlockQuote、CodeBlock 各自独立；表格、图片、块公式和包含行内对象的文本排除。
3. 列表 marker、代码语言标签、复制按钮等 chrome 使用 `DisableSelection`。表格继续提供 Markdown/TSV 结构化复制，代码复制继续使用原始代码。自定义 renderer 默认 Excluded，必须显式声明才能进入选择。
4. `TextRevealBackend` 显式声明 `ComposeNative` 或 `Unsupported`。DrawPhase 与 ExactMask 支持原生选择；DynamicLayout、TextView alpha span 和自绘行内对象首版不支持。流式过程中不得为了选择偷偷切换后端。
5. 每个选择区域拥有独立 Foundation [`SelectionState`](https://developer.android.com/reference/kotlin/androidx/compose/foundation/text/selection/SelectionState)，但正常流式期间不常驻 `SelectionContainer`。区域只保留不改变布局的长按探测；真实长按后才安装当前区域容器，依据临时文本布局注册表把触点转换为容器全局 `TextRange`，再调用 `SelectionState.select()`。第一个非空选择出现时，`MarkdownTextSelectionState` 捕获当前 `MarkdownDocumentState`、固定语义快照和源码，并结清该区域的 Reveal；Session、parser、input revision 和 Complete 继续运行。
6. 选择期间仅展示冻结 revision，不发布隐藏 revision 的 presentation/layout/resource 事件，也不建立动效积压。已经运行的图片或公式请求可以继续，但完成结果只保留一个 latest-wins 待提交值，不得改变当前可见资源状态或几何；清除选择时仅提交仍属于当前 RequestId 的结果。随后只发布最新文档状态，使用无动画 diff、清理旧 Reveal 时间线，并通过 GeometryState 保持阅读锚点。
7. 选择开始是明确的阅读接管：`StreamingTextSelectionFollowEffect` 让 FollowController 进入 PausedByUser 并停止程序滚动。清除选区后不自动恢复 Follow，只有用户回到底部或点击“回到最新”才能恢复。
8. 在 `markdown-core` 提供平台无关的 `MarkdownPlainTextSerializer`。它保留规范列表 marker、引用前缀、代码原文、表格 TSV、图片 alt/destination 和公式 LaTeX；视觉 chrome 不进入结果。Snapshot 同时保存该 revision 的原始 Markdown source。
9. “选择更多文本”只在宿主提供回调时追加到 Compose 文本菜单。回调携带当前已选文本和固定 snapshot；库不持有 Sheet、Dialog、Activity 或导航。
10. 全文组件公共 API 与文本长度无关。Pixel 3a Release-like 对照中，单个 Compose `BasicText + SelectionContainer` 的 50K 首次布局 P95 为 255.01ms，超过 250ms 门禁；统一改用只读、可选择 Android TextView，P95 为 171.66ms。不得按长度运行时切换。
11. 升级到稳定 Compose BOM 2026.08.00 / Foundation 1.12.0，使用官方 `SelectionState` 观察与清除选区。宿主依赖解析结果必须为 Foundation 1.12+。

## 后果

### 正向

- 选择 offset 不再被高速 revision 更新破坏，输入、解析和 Complete 仍保持无损；
- 未发生选择时不承担 SelectionContainer 的持续布局成本；Pixel 3a 10K 默认启用 source-to-render 相对基线仅 +1.7%；
- 清除选择只显示最新文档，不产生隐藏 revision 的动画、资源请求或自动滚动尾债；
- 选择期间异步图片和公式结果不会移动 selection handle 或阅读位置，清除后仍能提交最新有效结果；
- 普通文本可获得系统选择、Copy 和 Select All，复杂节点保留结构化且完整的复制语义；
- marker、按钮、语言标签、图片和公式不会污染文本选区；
- 宿主可以完全控制全文 UI，同时复用库生成的固定 revision 快照；
- 后端能力显式化，后续新增自绘 renderer 时不会被默认误纳入原生选择。

### 成本与限制

- 实时页面不提供跨 List、Quote、Code、表格、图片和公式的单一拖动选区；需要完整复制时使用全文入口；
- 全文组件是 Android TextView 后备路径，与实时 Compose 富文本的视觉样式只保证基础 TextStyle 对齐，不渲染 Markdown chrome；
- 选择期间页面有意停留在固定 revision，清除后内容可能一次增长，但 GeometryState 保持阅读锚点且 Follow 继续暂停；
- Foundation 1.12.0 成为宿主最低解析版本；
- 120Hz 与既有 DrawPhase、500-cell、50K parser/Complete 性能债不属于本 ADR 的通过范围。

## 被否决方案

- 一个页面级 SelectionContainer 包裹全部 Markdown：复杂节点会产生残缺选区，Lazy/自绘内容也无法保证完整复制；
- 所有区域常驻 SelectionContainer：10K 默认启用 source-to-render 中位为 51.684ms，相对 `61a5094` +10.2%，超过 5% 门禁；
- 选择开始时暂停 Session 或 parser：会阻塞输入、Complete 和最终字符，违反无损流式契约；
- 选择期间继续替换可见 revision：系统 selection offset 与 handle 会漂移或失效；
- 清除选择后逐个补播隐藏 revision：会制造展示积压和与内容长度相关的动画尾债；
- 为支持选择自动切到 TextView/DynamicLayout：破坏后端稳定性和 Reveal 一致性；
- 接受 50K Compose 候选 255.01ms P95：超过已锁定 250ms 门禁；
- 按 50K 等长度阈值切换全文后端：设备行为不可预测，也增加两套复制差异；
- 由库直接创建全文 BottomSheet/页面：越过宿主导航和产品交互所有权。

## 验证

语义序列化、选择分区、流式冻结/恢复、Follow 接管、Pixel 3a/API 26 设备矩阵和 50K 后端对照见 [`text-selection-and-copy-foundation.md`](../reports/text-selection-and-copy-foundation.md)。Pixel 3a 60Hz 与 API 26 子门禁通过后，本能力可以合入；整体迁移在 120Hz 和既有独立性能债关闭前继续保持 `Verification`。

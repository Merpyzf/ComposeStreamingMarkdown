# ADR 0011：流式表格稳定呈现与未闭合尾行隔离

- Status：Accepted
- Date：2026-08-30
- Extends：[`0006-markdown-parser-rendering-foundation.md`](0006-markdown-parser-rendering-foundation.md)、[`0009-markdown-long-tail-rendering-foundation.md`](0009-markdown-long-tail-rendering-foundation.md)、[`0010-streaming-content-geometry-stability.md`](0010-streaming-content-geometry-stability.md)
- Evidence：[`streaming-table-presentation-stability.md`](../reports/streaming-table-presentation-stability.md)

## 背景

GFM 表格在流式输入中存在一个结构不稳定窗口：header、separator 和当前数据行尚未完整时，第三方 parser 可能让同一源码锚点在 `ParagraphBlock` 与 `TableBlock` 之间往返。直接发布每个 AST 会造成表格消失、raw pipe 文本回退、历史行重新渐显、列宽重算和视口跳动。MotionPlanner 无法可靠掩盖这个问题，因为根因是 presentation 文档的结构不连续，而不是动画参数。

SwiftStreamingMarkdown 的 `PartialTableScanner` / `PartialTableRewriter` 证明了一个有价值的设计思想：把尚未稳定的尾部与已确认表格隔离，避免不完整输入污染当前可见结构。Compose 侧采用这一思想，但不修改 JetBrains/commonmark 的 AST，也不把 parser 私有类型泄漏到领域模型。

## 决策

1. 在 `markdown-parser-extensions` 建立会话级 `StreamingTablePresentationStabilizer`，由 JetBrains 和 commonmark parser session 在转换为深度不可变 `MarkdownDocument` 后共同调用。
2. 解析终止语义使用 `MarkdownParseFinalization.None / Complete / Cancel`：
   - `Complete` 执行规范终态解析并正常规划动效；
   - `Cancel` 同样发布全部规范内容，但会话进入 Cancelled，Reveal 立即结清；
   - `Reset` 关闭旧 parser session，并清空稳定器及其 committed snapshot。
3. 表格第一次被规范 parser 确认为 `TableBlock` 后进入不可逆的 `CommittedTable`。在表格正式结束前，同一源码锚点不允许再发布 Paragraph；发生回退视为诊断错误，不在 MotionPlanner 中静默掩盖。
4. CommittedTable 的当前物理尾行在收到换行前不可见：不显示 pipe 源码、不建立推测 cell，也不进入语义、复制内容、列宽或几何计算。换行、Complete 或 Cancel 到达后，整行以规范结果一次提交。
5. 严格前缀增长的 `ReplaceSnapshot` 按 Append 处理；缩短、非前缀替换、session 变化和 Reset 清空旧提交状态。Complete 的静态规范结果拥有最终裁决权。
6. 稳定器只扫描新增后缀和行边界。隐藏期间复用上一份 Table、Row、Cell 实例；新行提交只插入新 Row/Cell，历史节点身份使用父级锚点、行源码起点和逻辑列号保持稳定。
7. Paragraph → Table 只允许一次 `DifferentType` 和一次 160ms `StructureSettle`。表格 chrome 不随新行重播，新行文本继续使用现有 500ms Reveal；Cancel 不留下半透明终态。
8. Header-only 可以使用 provisional width；首个完整数据行提交后，以 header＋首行锁定可见列宽。已锁定的流式表格在 Complete 时也不移动列边界；一次性静态完成的表格仍直接使用完整精确宽度。该选择优先保证生成过程和终止瞬间的视觉连续性。
9. 代码 span 中为 GFM 转义所需的 `\|` 只影响源码分隔，最终 cell 语义和视觉文本规范化为 `|`。普通 escaped pipe、空 cell、CJK、emoji 和 RTL 继续由 parser/inline 模型处理。

## 后果

### 正向

- 表格确认后不再退回 raw pipe，已显示内容和 alpha 不会因 parser 临时回退而清空；
- 未闭合行不会反复改变行高、列宽和底部锚点，换行后整行进入，不形成打字机式 cell 发布；
- 两种 parser 共享同一 presentation 契约，静态 Complete 仍与一次性规范解析语义等价；
- 稳定历史 Row/Cell 可以继续复用 Compose composition、测量缓存、RevealLedger 和横向滚动状态；
- 输入 revision 和字符计数保持即时前进，隐藏只作用于尚未稳定的可见尾行，不建立定时器或展示队列。

### 成本与限制

- 流式可见文档在尾行闭合前有意落后于规范源文本一行；宿主若需要逐字符展示表格 cell，应显式选择另一种 presentation 策略，而不能破坏默认稳定契约；
- 已锁定表格在 Complete 时不再追求全内容重新优化列宽，长内容在既有宽度内换行；静态文档不受此限制；
- stable snapshot 依赖 Block/Row/Cell 身份和 source range 规则，后续 parser adapter 修改身份算法时必须复跑状态机与录屏门禁；
- 该决策只解决流式结构连续性。500-cell 首次布局、横向滚动帧性能、DrawPhase 长文本帧超限和 120Hz 仍是独立门禁。

## 被否决方案

- 每个 token 直接发布第三方 parser AST：会重现 Paragraph/Table 往返和历史重建；
- 在 MotionPlanner 中忽略结构替换：错误文档仍会参与布局、语义和复制，动画层无法修复；
- 为未闭合行创建推测 cell：会让 cell 宽高和列边界随 token 抖动，并引入回滚规则；
- 降低上游 chunk 频率或增加展示节拍：会掩盖问题并形成用户可见积压；
- Complete 时强制重新优化已锁定列宽：终止瞬间会移动全部列边界，录屏证明该变化可见；
- fork 或修改第三方 AST：增加升级成本，并使两个 parser 难以保持同一行为。

## Swift 对齐

Compose 对齐 Swift“隔离未稳定表格尾部”的设计思想和整行提交观感，但增加了共享 parser 后处理、明确 Complete/Cancel 语义、稳定领域身份、列宽锁定、GeometryState 阅读锚点和自动化逐帧门禁。Swift 是视觉与问题拆分参考，不是实现模板。

## 验证

状态机、双 parser、Compose、Pixel 3a 录屏、逐帧轨迹与性能数据见 [`streaming-table-presentation-stability.md`](../reports/streaming-table-presentation-stability.md)。用户于 2026-08-30 明确确认表格表现没有问题，Pixel 3a 60Hz 表格视觉 Gate 已接受；整体长尾阶段仍因 120Hz 和独立性能风险保持 `Verification`。

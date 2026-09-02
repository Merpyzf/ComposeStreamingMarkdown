# ADR 0012：流式结构终态一致性保护

- Status：Accepted
- Date：2026-08-30
- Extends：[`0006-markdown-parser-rendering-foundation.md`](0006-markdown-parser-rendering-foundation.md)、[`0010-streaming-content-geometry-stability.md`](0010-streaming-content-geometry-stability.md)、[`0011-streaming-table-presentation-stability.md`](0011-streaming-table-presentation-stability.md)
- Evidence：[`streaming-structure-presentation-stability.md`](../reports/streaming-structure-presentation-stability.md)

## 背景

JetBrains Markdown 0.7.9 的 `StreamingMarkdownFile` 会把部分空行视为可固定边界，但 fenced code、缩进代码和宽松列表的 CommonMark 结构可能在该空行之后继续。直接发布增量 AST 会出现以下错误：代码块被拆分或临时变成 Paragraph、闭合围栏形成新的错误 CodeBlock、尾部正文被吞入代码块、列表后续段落或嵌套容器暂时逃逸到顶层。Complete 的完整解析最终能纠正结构，却会让已经显示的内容重新挂载并产生明显高度跳变。

这个问题不能由 GeometryState、StructureSettle 或自动跟随掩盖。错误结构一旦进入 presentation，就已经影响语义、布局、代码高亮、RevealLedger 和节点身份。正确边界必须建立在 parser adapter 内，并在发布不可变文档之前阻止错误结构出现。

## 决策

1. 在 `markdown-parser-jetbrains` 内增加会话级 `JetBrainsStructuralConsistencyGuard`。链路固定为：数学扫描 → JetBrains 增量解析 → 深度不可变领域文档 → 结构一致性保护 → 表格稳定器 → diff / motion。
2. Guard 增量扫描新增后缀，只在 fenced code、缩进代码、宽松列表、嵌套容器和终止事件的结构检查点执行规范对照；普通段落和逐 token 更新不增加全量规范解析。
3. 对照维度包括 Block 类型、稳定 ID、父子关系、源码起点及结构元数据；尾部长度和既有受控 Inline 推测不作为结构不一致。
4. 如果增量文档与规范文档不一致，当前 revision 直接发布规范结果，并原子重建活动 `StreamingMarkdownFile`。已知错误结构不得进入 UI 一帧，也不得在 MotionPlanner 中静默忽略。
5. Complete 和 Cancel 继续由现有规范解析拥有最终裁决权。已经闭合的结构若到终止 revision 才首次被纠正，计入 `unexpectedTerminalCorrections`，自动化测试必须失败。
6. 为避免检查点退化为 O(完整文档)，规范对照只解析仍可变的尾部窗口。已确认前缀使用不可变 Block 实例保留，活动 `StreamingMarkdownFile` 只维护尾部源码；局部规范结果通过 `JetBrainsCanonicalWindow` 重映射到完整 source range、BlockId 和 UTF-16 inline range。
7. 同一检查点通过后可以主动推进活动窗口，不必等待发生 correction。严格追加即使会话层合并了中间 revision，也允许从 parser 已知 source length 继续无损追加。
8. 尾部逃逸审计以 mutation boundary 推导范围，并额外包含前一个稳定根节点；禁止使用固定数量的 root lookback，避免一个大 chunk 隐藏深处的列表/引用子节点逃逸。
9. `DocumentDiffer` 对容器追加采用前缀语义：List 可追加 Item，ListItem 和 BlockQuote 可追加 child Block；删除、重排、类型、任务状态和列表起始序号变化仍属于结构替换。
10. Guard 只输出低基数诊断：检查、窗口检查、完整检查、纠正 rebuild、终止意外纠正、原因分类、耗时和活动尾窗长度。诊断不保留源码或 BlockId。

## 后果

### 正向

- fenced code 从打开到关闭保持同一身份，内部空行不再拆块，闭合围栏不进入可见内容，后续正文始终位于代码块外；
- 缩进代码和宽松列表不再因空行拆分，列表内 quote、table、image、divider 与 code 不会临时逃逸到顶层；
- Complete 不再负责修复已经显示的闭合结构，因此不会产生终止瞬间的大幅高度变化；
- 新列表项和新容器 child 只产生局部 Inserted，历史内容不重播 Reveal、不重复布局；
- 普通输入保持增量路径，结构性能随活动尾窗和检查点增长，而不是随累计 token 总数增长。

### 成本与限制

- JetBrains adapter 增加了检查点扫描、局部规范解析、range 重映射和活动窗口管理，后续升级 JetBrains 版本时必须复跑结构差分矩阵；
- 规范尾窗的起点必须落在顶层 Block 边界，无法安全切窗时会退回完整规范检查，不能以错误局部合并换性能；
- 50K Complete 仍需完整规范解析，Pixel 3a 实测约 535–556ms，尚未达到既有 250ms 目标；它不再造成错误 UI，但仍是独立终止延迟风险；
- DrawPhase 长文本 source-to-render 和 frame overrun 风险未被本决策解决；
- commonmark adapter 本身每次规范解析，本轮不增加相同 Guard，也不在运行中自动切换 parser。

## 被否决方案

- Complete 时统一纠正：会保留录屏中的终止跳动，并让错误语义和高亮短暂可见；
- 每个 token 全量规范解析：可以保证正确，但失去 JetBrains 增量 parser 的意义并在长文本上接近 O(n²)；
- 固定回看最后 N 个 Block：大 chunk 或深层嵌套可以越过固定窗口，正确性不可证明；
- 在 GeometryState 中抵消高度变化：只能隐藏位移，无法修复错误父子关系、语义和 Block 身份；
- 降低输入频率或延迟展示到 Complete：形成展示积压，与高速流式内容的即时发布原则冲突；
- 运行时切换 commonmark：会引入新的 session 身份、AST 和排版连续性风险。

## 验证

Host 差分矩阵、Pixel 3a/API 26 设备测试、1K/10K/50K 结构解析性能以及四份逐帧录屏证据见 [`streaming-structure-presentation-stability.md`](../reports/streaming-structure-presentation-stability.md)。Pixel 3a 60Hz 子门禁通过；120Hz 和既有 DrawPhase/50K Complete 风险关闭前，整体阶段保持 `Verification`。

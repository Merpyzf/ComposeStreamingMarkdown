# ADR 0014：长尾资源生命周期与行内公式精确排版

- Status：Accepted
- Date：2026-08-30
- Extends：[`0009-markdown-long-tail-rendering-foundation.md`](0009-markdown-long-tail-rendering-foundation.md)、[`0010-streaming-content-geometry-stability.md`](0010-streaming-content-geometry-stability.md)、[`0013-host-owned-image-viewing.md`](0013-host-owned-image-viewing.md)
- Evidence：[`long-tail-resource-lifecycle-and-inline-baseline.md`](../reports/long-tail-resource-lifecycle-and-inline-baseline.md)

## 背景

图片与 KaTeX 都是异步资源。仅依赖 Composable 离场和 `BlockId` 管理任务，无法区分两个共享 renderer 的会话，也无法证明 Reset、Cancel、Block 删除、内容替换或 Retry 后的旧结果不会覆盖当前内容。行内公式原先通过 `BasicText.inlineContent` 布局，基线虽然可以对齐，但 Pixel 3a 上高公式的可见顶部会越出所在行约 2.14px，未达到既定的 1px 行边界门禁。

这些问题不能通过关闭缓存、每次 Reset 销毁宿主 ImageLoader/KaTeX renderer、放宽行内基线或取消行内公式解决。资源所有权必须独立于 Composable 和共享后端，行内对象必须与最终文本排版、Reveal 和语义共用一套可验证的坐标。

## 决策

1. 每个 `StreamingMarkdownDocument` 使用独立 `MarkdownResourceScopeId`。资源所有者由 Scope、session、BlockId 和稳定 localId 组成；每次具体尝试再增加单调 generation。
2. `MarkdownResourceLifecycleState` 位于 Block/Lazy item 生命周期之外，按当前不可变文档同步活跃资源。Block 删除、版本替换、Reset/session 变化、Cancel/Failed 和 renderer 离场只取消所属 Scope 的请求，不关闭宿主共享后端或清空全局缓存。
3. Complete 不取消资源；Cancel/Failed 不为终态新识别节点启动请求，但已经提交的 artifact 可以继续显示。所有异步回调在提交前必须再次校验完整 RequestId。
4. 两个示例 Slot 分别持有 LifecycleState，同时继续共享同一个 Coil ImageLoader 和 KaTeX renderer。相同 BlockId 不再构成跨会话取消键。
5. 图片首个请求使用实际占位 Frame 的像素尺寸。真实比例到达后，只有已有解码不足以覆盖最终 Fit Frame 时才允许一次目标尺寸重载；Retry 创建新 generation，旧 Attempt 无权改变 UI。
6. KaTeX 活跃任务按完整 RequestId 管理。正在执行 JavaScript 的槽被取消后必须销毁并异步补建，不能立刻复用；Reset 保留有界 LRU，`clearMemoryCache()` 只清缓存，`close()` 才取消全部任务、清缓存并销毁槽。
7. 继续保留 `BasicText.inlineContent` 作为被验证候选，但它未通过正式行边界矩阵，因此包含 inline object 的文本 Block 改用专用 `InlineObjectDrawPhaseBackend`。
8. 专用后端只接管包含行内对象的 Block：使用一份最终 `TextLayoutResult` 和 placeholder ranges，文本继续复用 RevealLedger/DrawPhase，公式 bitmap 按父行基线原子绘制，完整语义只由父文本节点暴露。普通文本仍使用默认 `DrawPhaseTextRevealBackend`。
9. 资源诊断只输出活跃/等待请求、取消、陈旧结果、WebView 数量、补建次数和 cache 大小等低基数指标，不保留 URL、LaTeX、BlockId 或源码。

## 后果

### 正向

- Reset、Cancel、替换和 Block 删除都有可测试的精确取消边界；共享 renderer 的两个会话互不误取消；
- 旧图片、旧 Retry 和旧 KaTeX 结果不能覆盖新 generation；
- 图片按显示尺寸解码，避免直接以主题最大高度或原始大图尺寸请求；
- KaTeX 槽取消后不污染下一公式，缓存可以安全跨会话复用并由宿主显式释放；
- 行内公式在 Pixel 3a/API 26 的正式字体缩放、方向、主题和公式矩阵内达到 1px 基线与行边界门禁；
- 文本最终布局、完整语义和 Reveal 时序不等待图片或 KaTeX，也没有引入打字机展示队列。

### 成本与限制

- 包含行内对象的 Block 使用专用绘制后端，需长期维护其与默认 DrawPhase 的 Reveal、语义和富文本一致性；
- artifact 首次到达最多触发一次文本重排，这是精确 placeholder 尺寸替换所需的已声明成本；
- ImageLoader 和 KaTeX renderer 的最终 `close` 仍由宿主负责，LifecycleState 不能替宿主决定进程级资源所有权；
- 120Hz、500-cell 表格、50K parser/Complete 和普通 DrawPhase 长文本性能不属于本决策的通过范围。

## 被否决方案

- 只用 `BlockId` 取消：共享 renderer 中不同会话可能互相误取消；
- Reset 时关闭 ImageLoader 或 KaTeX renderer：会破坏宿主缓存和其他活跃 Scope；
- 只依赖协程/Composable 自动取消：自定义 loader 回调、Retry 和共享后端无法获得统一陈旧结果判定；
- 图片始终按 420dp 最大高度解码：会在实际 Frame 较小时浪费内存和解码成本；
- 放宽 1px 基线门禁或继续使用失败的 BasicText 路径：会接受高公式裁切/行间重叠风险；
- 把公式拆成多个 Text 或可见 WebView：会破坏一份最终文本布局、Reveal 连续性和单一语义；
- Reset 清空全局公式缓存：会丢失跨会话复用收益，且不属于 presentation Scope 权限。

## 验证

Host、Pixel 3a/API 26 设备矩阵、20 次生成→Reset 内存门禁、真实 KaTeX 冷/热性能、图片目标尺寸与陈旧回调、行内 1px baseline 以及同机 `561b397` 性能对照见 [`long-tail-resource-lifecycle-and-inline-baseline.md`](../reports/long-tail-resource-lifecycle-and-inline-baseline.md)。Pixel 3a 60Hz 子门禁通过；120Hz 和既有独立性能债关闭前，整体阶段保持 `Verification`。

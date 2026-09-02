# ADR 0010：流式长尾内容几何稳定与阅读锚点

- Status：Accepted
- Date：2026-08-29
- Extends：[`0003-swift-like-continuous-follow-motion.md`](0003-swift-like-continuous-follow-motion.md)、[`0008-swift-motion-visual-alignment.md`](0008-swift-motion-visual-alignment.md)、[`0009-markdown-long-tail-rendering-foundation.md`](0009-markdown-long-tail-rendering-foundation.md)
- Evidence：[`streaming-content-geometry-stability.md`](../reports/streaming-content-geometry-stability.md)

## 背景

表格从 pipe 文本重解释为规范结构、KaTeX artifact 替换 LaTeX fallback、图片从占位比例切换到真实比例时，文档高度和视口内 Block 位置都可能变化。单纯把这些变化交给 LazyColumn 和现有底部 Follow，只能保证“最终能看到最新内容”，不能保证用户阅读历史内容时的位置稳定，也不能避免结构动效、资源淡入和滚动补偿叠加后的双重位移。

SwiftStreamingMarkdown 的文本渐显提供了视觉节奏参考，但几何变化仍由具体 UIView/Sample 页面处理，没有库级阅读锚点、用户拖动期间的资源提交协议、表格流式列宽锁定或统一资源外框策略。Compose 侧因此选择对齐“最终内容立即可读、滚动低存在感”的体验，而不复制 Swift 的页面级局限。

## 决策

1. 在 `markdown-compose` 建立独立于 parser、Reveal 和 Lazy item 生命周期的 `MarkdownGeometryState`。它保存稳定 Block 几何、可选文本 rendered offset、当前阅读锚点和待消费补偿；不持有 Markdown 源码或网络资源。
2. `StreamingGeometryEffect` 只负责把 GeometryState、现有 `StreamingFollowController` 与 `ScrollViewportAdapter` 连接起来：
   - `Following` / `ReturningToLatest` 继续使用既有底部锚点和 160ms Follow 时间线；
   - `PausedByUser` / `Disabled` 对阅读锚点上方的高度变化执行等量滚动补偿，不恢复 Follow；
   - `UserInteracting` 期间只应用 placement 反向偏移，不执行程序滚动；手势结束后再消费补偿。
3. `AnchorPreservingLayout` 只在 placement layer 施加临时反向位移。测量尺寸始终是最终尺寸，下一帧 viewport 消费同等滚动距离后移除 layer 位移；补偿使用默认优先级，不能抢占用户输入。
4. GeometryEvent 只在 Block 实际尺寸变化时产生。普通 contentVersion、Reveal alpha、图片/公式淡入帧和同尺寸结构更新不得产生事件；相同 bounds/size 使用无分配快路径。
5. 长尾 Block 在流式会话中使用单调高度包络。结构重解释或资源替换不能立即缩小外框；Complete 或稳定结果允许一次精确收敛，并继续经过同一锚点协议。
6. 表格从完整 separator row 成立的同一 revision 起进入规范 `TableBlock`。列宽由 header 与首个完整数据行建立并在流式期间锁定；新增 cell 只更新分 cell 测量缓存，Complete 最多提交一次完整列宽收敛。横向滚动状态按 TableId 保存。
7. 数学 fallback 使用真实 `TextMeasurer`，artifact 使用 KaTeX 精确宽高和 baseline。几何先提交，视觉随后采用 120ms fade-through；fallback 与 artifact 不在同一时刻形成两层明显字形。行内公式最多进行一次精确 placeholder 重排。
8. 图片几何策略固定为 `IntrinsicRatioOnce` 和宿主可选的 `StableFrame`。默认 16:9 占位在成功后最多提交一次真实比例，Loading/Error/Retry 保持同一外框；用户拖动期间延迟成功几何提交，交叉淡化在外框稳定后开始。
9. 当 StructureSettle 同时需要超过 1dp 的几何补偿时，保留 `0.82 → 1` alpha，但关闭额外 2dp translation，避免与 placement/scroll 补偿叠加。

## 后果

### 正向

- 阅读位置所有权不再绑定某个 Sample 页面，ScrollState、LazyListState 和后续聊天列表适配器可以复用同一协议；
- 文本渐显、资源就绪和滚动补偿彼此独立，alpha 帧不会触发 parser、diff 或几何调度；
- 表格、公式和图片各自只允许确定次数的几何提交，避免高频 token 下持续重测和比例振荡；
- 稳定 BlockId、顶层归属、文档前序和 rendered offset 已支持顶层与嵌套叶节点使用同一阅读锚点协议，并为后续文本选择保留扩展点；
- 表格、代码块和块级公式的横向滚动位置由 GeometryState 按 BlockId 保存，不再依赖一次 Lazy item/Composable 生命周期。

### 成本与限制

- 递归锚点注册和布局提交期间的锚点锁定增加了状态管理复杂度；必须保证一个几何 mutation 只消费一次补偿，不能让顶层与叶节点重复补偿；
- Block 身份失效时按“同一顶层 Block 顶部 → 前一个稳定 Block → 文档顶部”回退。该顺序依赖稳定 BlockId 与文档前序，parser 身份规则不得随意变化；
- Pixel 3a 功能门禁、删除回退、嵌套表格锚点与 1K/10K 非 DrawPhase 5% 相对性能门禁通过；120Hz 尚未验证，因此阶段保持 Verification；
- 既有 DrawPhase 长文本 frame overrun 和 API 26 DynamicLayout 边缘像素差异继续独立存在，不能归因给 GeometryState，也不能被本决策掩盖。

## 被否决方案

- 对每次内容更新调用 `animateContentSize`：会把正常流式增长、资源重排和用户滚动混成不可控动画，并持续改变 viewport；
- 在用户拖动时立即提交图片/公式真实尺寸：会移动手指下内容，破坏滚动所有权；
- 资源就绪后只强制滚到底部：会抢夺历史阅读位置，并绕过 Paused/Disabled 状态；
- 表格每个 revision 重新计算全部列宽：历史 cell 会反复换行和重测；
- 同时交叉淡化旧结构和新结构：会保留两套布局并产生重影，语义和点击也更难保证唯一；
- 通过固定裁切图片或隐藏 LaTeX fallback 消除重排：会牺牲内容完整性和首帧可读性。

## Swift 对齐

Compose 继续对齐 Swift 的最终排版优先、500ms 文本渐显和低存在感滚动节奏。阅读锚点、用户拖动资源提交、表格列宽锁定、图片一次比例提交和公式 fade-through 是有意增强，用于补足 Swift 库和 Sample 没有形成正式基础能力的部分。

## 验证

功能、兼容性、性能数据和未关闭门禁见 [`streaming-content-geometry-stability.md`](../reports/streaming-content-geometry-stability.md)。

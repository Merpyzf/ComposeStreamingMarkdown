# Architecture Decision Records

此目录保存已提出或已接受的迁移技术决策。文件命名使用
`NNNN-short-title.md`，编号单调递增。

- Proposed：正在评估，不能作为最终实现依据；
- Accepted：已通过对应 Stage Gate 或 Issue 人工确认；
- Superseded：被后续 ADR 替代，保留历史但必须链接替代文件；
- Rejected：方案经过评估后未采用。

从 [`0000-template.md`](0000-template.md) 复制新 ADR。不要在 ADR 中维护任务状态。

当前决策：

- [`0001-core-motion-foundation.md`](0001-core-motion-foundation.md)：核心流式、动效与滚动边界；
- [`0002-streaming-cadence-and-textview-fallback.md`](0002-streaming-cadence-and-textview-fallback.md)：呈现节拍与 TextView 渐显兜底。
- [`0003-swift-like-continuous-follow-motion.md`](0003-swift-like-continuous-follow-motion.md)：Swift 式连续自动跟随、精确底部锚点与 60Hz 门禁。
- [`0004-exact-long-text-rendering-backend.md`](0004-exact-long-text-rendering-backend.md)：精确长文本候选、视觉零妥协门禁与保持默认后端的决策。
- [`0005-adaptive-reveal-performance.md`](0005-adaptive-reveal-performance.md)：确定性自适应渐显、无损输入调度与暂不切换默认后端的决策。
- [`0006-markdown-parser-rendering-foundation.md`](0006-markdown-parser-rendering-foundation.md)：正式 Markdown parser、不可变模型、递归渲染与显式 fallback 边界。
- [`0007-markdown-typography-and-list-layout.md`](0007-markdown-typography-and-list-layout.md)：标题平衡换行、语义化列表 marker、RTL gutter 与非遮挡底部操作区。
- [`0008-swift-motion-visual-alignment.md`](0008-swift-motion-visual-alignment.md)：高速流式输出无展示积压、连续渐显、有界批次与结构/高亮收敛。
- [`0009-markdown-long-tail-rendering-foundation.md`](0009-markdown-long-tail-rendering-foundation.md)：表格、块级图片、数学模型与可选安全资源后端。
- [`0010-streaming-content-geometry-stability.md`](0010-streaming-content-geometry-stability.md)：流式长尾内容的阅读锚点、几何补偿、稳定外框与资源收敛协议。
- [`0011-streaming-table-presentation-stability.md`](0011-streaming-table-presentation-stability.md)：表格提交后的不可逆结构、未闭合尾行隔离、终止规范化与流式列宽锁定。
- [`0012-streaming-structure-presentation-stability.md`](0012-streaming-structure-presentation-stability.md)：JetBrains 高风险尾部检查点、局部规范裁决、活动解析窗口与容器追加连续性。
- [`0013-host-owned-image-viewing.md`](0013-host-owned-image-viewing.md)：状态化图片点击事件、独立重试操作与宿主自定义图片查看边界。
- [`0014-long-tail-resource-lifecycle-and-inline-baseline.md`](0014-long-tail-resource-lifecycle-and-inline-baseline.md)：资源 Scope 生命周期、图片目标尺寸、KaTeX 槽隔离与行内公式精确基线。
- [`0015-text-selection-and-copy-foundation.md`](0015-text-selection-and-copy-foundation.md)：两级文本选择、流式 revision 冻结、语义全文快照与宿主全文容器边界。
- [`0017-deterministic-markdown-stability-hardening.md`](0017-deterministic-markdown-stability-hardening.md)：确定性隔离回放、生产输入预算与无正文诊断。
- [`0018-motion-release-acceptance-and-frame-stability.md`](0018-motion-release-acceptance-and-frame-stability.md)：Swift 动效规范冻结、Benchmark 归因、Recorded 候选否决与 120Hz 二级门禁。
- [`0019-beta-performance-finalization.md`](0019-beta-performance-finalization.md)：高频 revision、稳定历史 Block、DrawPhase 帧分配与 500-cell 表格收敛，以及 Limited Beta 发布边界。

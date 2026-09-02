# Migration Reports

此目录保存可复现的 PoC、性能和兼容性报告。每份报告必须绑定 GitHub Issue 或本地任务入口，并记录分支/提交、运行环境和预先声明的判定标准。

使用 [`experiment-template.md`](experiment-template.md) 创建报告。大型原始结果应放入 CI artifact 或独立附件，仓库只保存可审查摘要和必要的小型数据。

当前正式基建报告：

- [`core-motion-foundation-functional.md`](core-motion-foundation-functional.md)：核心会话、渐显与滚动功能证据；
- [`core-motion-foundation-performance.md`](core-motion-foundation-performance.md)：Pixel 3a 60Hz 性能基线与后端边界。
- [`core-follow-motion-performance.md`](core-follow-motion-performance.md)：连续自动跟随轨迹、精确锚点与独立 motion-only 门禁。
- [`core-long-text-rendering-performance.md`](core-long-text-rendering-performance.md)：Exact Mask 与 DynamicLayout 的视觉、兼容性、长文本性能和默认后端否决结论。
- [`core-adaptive-reveal-performance.md`](core-adaptive-reveal-performance.md)：自适应输入/渐显、Observer-off 1K/10K/50K 门禁、API 26 兼容性与默认后端否决结论。
- [`markdown-parser-rendering-foundation.md`](markdown-parser-rendering-foundation.md)：正式 Markdown 解析/渲染、标题与列表排版、兼容性及 parser 性能证据。
- [`swift-motion-visual-alignment.md`](swift-motion-visual-alignment.md)：Swift 基准增强动效、无打字机积压、结构/高亮收敛、双 Slot 与 Pixel 3a 60Hz 验证。
- [`markdown-long-tail-rendering-foundation.md`](markdown-long-tail-rendering-foundation.md)：GFM 表格、块级图片、数学公式、安全资源后端及兼容性验证。
- [`streaming-content-geometry-stability.md`](streaming-content-geometry-stability.md)：表格、公式、图片结构变化的阅读锚点、滚动所有权、兼容性与性能证据。
- [`streaming-table-presentation-stability.md`](streaming-table-presentation-stability.md)：双 parser 表格稳定器、Pixel 3a 全帧录屏、列宽/滚动轨迹与 1K/10K 性能门禁。
- [`streaming-structure-presentation-stability.md`](streaming-structure-presentation-stability.md)：JetBrains fenced code、缩进代码、宽松列表等终态一致性保护、活动尾窗性能与 Pixel 3a 全帧录屏。
- [`long-tail-resource-lifecycle-and-inline-baseline.md`](long-tail-resource-lifecycle-and-inline-baseline.md)：图片/KaTeX Scope 生命周期、陈旧结果隔离、目标尺寸解码、20 次 Reset 内存与行内公式 1px baseline 证据。
- [`text-selection-and-copy-foundation.md`](text-selection-and-copy-foundation.md)：两级选择、流式 revision 冻结、语义复制、Pixel/API 26 兼容与 50K 全文后端门禁。
- [`deterministic-markdown-stability-hardening.md`](deterministic-markdown-stability-hardening.md)：输入安全契约、隔离 Stability Lab、真实缺陷修复与 Pixel 3a Android 回放证据。

# ADR 0002：流式呈现节拍与 TextView 渐显兜底后端

- Status：Accepted
- Date：2026-08-28
- Supersedes：不替代 [`0001-core-motion-foundation.md`](0001-core-motion-foundation.md)，补充其性能决策
- Evidence：[`core-motion-foundation-performance.md`](../reports/core-motion-foundation-performance.md)

## 背景

核心动效基建的 Release-like Macrobenchmark 暴露出两个相互独立的问题：

1. draw-phase 后端需要对稳定区域和每个活跃 `RevealRange` 分别裁剪并绘制，单帧绘制次数约为 `N + 1`；10K 多 Block 场景观测到 111–119 次文本绘制，50K 单长段落未能在原始时限内完成。
2. 即使把渐显绘制降为单次，单个持续增长的超长段落仍会发生累计文本测量、Compose/Android View 布局和聊天列表高度重定向，不能仅靠替换 alpha 实现消除。

直接降低动画分组质量会破坏 Swift 对齐语义；无限制解析每个传输 chunk 又会让呈现频率与网络到包频率耦合。

## 决策

1. `StreamingMarkdownSession` 增加可配置的 `minimumParseIntervalMillis`，默认值为 16ms。每个 Append 仍先无损进入规范源文本；节拍窗口内只合并已被最新完整源覆盖的解析请求。
2. 调度器保持“一个运行任务 + 一个最新待处理 revision”的上限。`Complete`、`Cancel` 和 `Reset` 绕过普通节拍，强制终止当前 gate 并发布最后状态。
3. 保留 draw-phase 作为默认功能后端，但在性能门禁通过前不把它确认为唯一生产后端，也不自动按文本长度静默切换后端。
4. 新增 `AndroidTextViewAlphaSpanBackend` 作为正式可替换兜底：
   - 使用 `Editable` 严格前缀原位追加，替换和缩短时替换 buffer；
   - 使用非度量 `CharacterStyle` 更新 alpha，动画帧不替换文本、不请求重新布局；
   - 每帧只执行一次平台文本绘制；
   - 完整语义由 Compose 节点暴露，平台 View 从无障碍树隐藏，避免重复文本；
   - 动画时间与完成状态仍由 `RevealLedger` 持有，离屏重建不重播。
5. 50K TextView 场景采用 32ms 呈现节拍作为压力实验参数，而不是全局默认值。正式产品参数必须按设备、parser 和文档结构继续验证。
6. 当前不做自动后端选择。后续只有在 API 契约、可访问性、文本选择能力和 60/120Hz 数据齐全后，才决定默认后端或显式选择策略。

## 后果

### 正向

- 传输频率与解析/呈现频率解耦，规范源仍然不丢字符；终止事件具备确定的 final flush。
- TextView 兜底把已观测的 `N + 1` 文本绘制压缩为 1 次，并使 50K 单长段落场景能够完成。
- 两个后端共享 `MotionIntent`、`RevealLedger`、语义文本和终止语义，不会形成两套产品行为。

### 限制

- Pixel 3a 上 10K draw-phase 与 50K TextView 场景仍有显著正向 `frameOverrunMs`，本 ADR 不代表性能门禁通过。
- 32ms 节拍减少解析与 composition 次数，但增加 source-to-render 延迟；它不是单个超长段落布局成本的根治方案。
- TextView 与 Compose 的字体度量、选择、Inline 样式及后续可交互节点仍需兼容性验证。
- 尚无 120Hz 真机数据，不能批准最终后端选型。

## 后续验证

- 将持续增长的超长尾段落拆成可稳定复用的布局单元，或验证专用增量文本布局；
- 对滚动目标重定向、文本测量和 draw 分别采集 Trace；
- 在 120Hz 真机复跑 1K/10K/50K 矩阵；
- Parser 选型完成后，用真实 Markdown AST、Inline offset 映射和结构重解释重新跑同一门禁。

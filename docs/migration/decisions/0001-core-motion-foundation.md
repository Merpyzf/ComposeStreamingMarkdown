# ADR 0001：核心动效、流式会话与自动跟随边界

- Status：Accepted
- Date：2026-08-28
- Decision owner：用户批准的“ComposeStreamingMarkdown 核心动效基建评估与建设方案”
- Swift baseline：`95bb755`
- Compose baseline：`28bd239`

## 背景

SwiftStreamingMarkdown 已验证“最终文本先排版，只让新增范围渐显”的视觉方向，但其完整快照串行解析、View 生命周期动画状态和 Sample 自动滚动不满足高频流式内容的背压、用户接管、离屏恢复与 final flush 要求。现有 Compose PoC 又把单体文本、动画时间线和页面滚动混在 `:app/poc`，不能直接升级为库 API。

## 决策

1. 建立纯 Kotlin `:markdown-core`，承载 `MarkdownUpdate`、`StreamingMarkdownSession`、不可变 `MarkdownDocument`、稳定 `BlockId`、`SourceRange`、`DocumentDiffer` 和 `MotionPlanner`。
2. 流式会话先提交规范源文本，再向 latest-only scheduler 发送完整解析请求。调度上限为一个运行任务和一个最新待处理请求；旧结果必须经过 session/revision 校验。
3. Parser 通过 adapter 进入内部模型，第三方 AST 不泄漏。Parser 最终选型继续作为独立 PoC；示例普通段落 adapter 不构成生产选型。
4. `MotionPlanner` 只描述 BlockEnter 与 TextAppend 语义，不依赖 Compose 时钟或 easing。替换、缩短和结构重解释不伪装成追加。
5. 建立 Android Compose `:markdown-compose`。`RevealLedger` 在 lazy item 生命周期之外按绝对时间保存渐显；Complete 自然结束，Cancel、动画关闭或 duration scale 0 立即结清，离屏重入不重播。
6. draw-phase 是首选 `TextRevealBackend`：最终文本只布局一次，alpha 帧只触发绘制。后端接口保持可替换，Release 性能门禁前不否决 alpha-span 或 TextView fallback。
7. Markdown Renderer 不拥有聊天列表。自动跟随由可复用 `StreamingFollowController` 与 `ScrollViewportAdapter` 实现，并通过 document presentation/layout 事件协作。
8. 自动跟随使用五态状态机和 24dp/48dp 迟滞；用户纵向手势优先，暂停期间内容/尺寸变化不能恢复，Complete 只在 Following 执行最终布局后的 flush。

## 后果

### 正向

- 输入正确性、文档扩展、动效策略、具体绘制和滚动所有权可以分别测试与替换。
- 历史 Block 可复用同一实例和稳定 key，尾部更新无需重组整份文档。
- 语义树从首帧持有完整最终文本；透明度时间不进入 parser、diff、composition 或 layout。
- 宿主可以关闭跟随、使用 ScrollState/LazyListState，或完全不用聊天滚动能力。

### 成本与风险

- draw-phase 每个活跃 RevealRange 需要一次裁剪绘制，当前单帧最多约为 `N + 1` 次 `drawText`。
- 单个持续增长的超长段落仍需重新测量累计最终文本。
- LazyList 对未测量尾部只能估算距离，必须通过真机交互与 Macrobenchmark 验证目标重定向稳定性。
- 正式 Parser、复杂 Inline offset 映射和完整 Markdown Block 仍未完成。

## 被否决方案

- 逐字修改源字符串：会持续改变排版、语义和滚动高度。
- 在 Composable/lazy item 内保存唯一动画状态：离屏重入会重播或丢状态。
- 每个 token 启动一个 `animateScrollTo`：高频更新会反复取消和重启。
- 把自动滚动放入 Markdown 领域模型：会把通用渲染库绑定到聊天页面结构。
- 直接复制 Swift 的默认 AsyncStream 缓冲和全量串行快照解析：存在积压与累计工作量风险。

## 验证要求

- JVM：会话、diff、Unicode、Ledger、终止状态和 Follow 状态机。
- Compose UI：语义完整、alpha 帧不增加 composition/layout、历史 Block 不重组、离屏不重播。
- 交互：用户上滑立即接管、暂停时 anchor 稳定、手动到底恢复、Following final flush、Paused 不拉回。
- 性能：1K/10K/50K、单长段落/多 Block、多 chunk/interval、60Hz Pixel 3a 与至少一台 120Hz 真机。

## 后续决策

Pixel 3a 性能基线、流式呈现节拍与 TextView 兜底后端由
[`0002-streaming-cadence-and-textview-fallback.md`](0002-streaming-cadence-and-textview-fallback.md)
补充。本 ADR 的模块和所有权边界保持不变。

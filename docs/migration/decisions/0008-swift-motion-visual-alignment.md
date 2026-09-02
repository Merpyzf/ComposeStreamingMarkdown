# ADR 0008：Swift 基准增强动效与高速输出无积压原则

- Status：Accepted
- Date：2026-08-29
- Extends：[`0001-core-motion-foundation.md`](0001-core-motion-foundation.md)、[`0003-swift-like-continuous-follow-motion.md`](0003-swift-like-continuous-follow-motion.md)
- Evidence：[`swift-motion-visual-alignment.md`](../reports/swift-motion-visual-alignment.md)

## 背景

SwiftStreamingMarkdown 的体验核心并不是逐字修改字符串的打字机效果，而是“最新完整文本先完成最终排版，只有新增可见范围在绘制阶段渐显”。这能让高速流式输出立即可读，同时保留内容到达的时间感。

Compose 现有实现已经具备最终排版优先、DrawPhase 渐显和连续自动跟随，但仍有四类视觉断点：首次追加会提前清除 Block 入场；高频 revision 会持续累积未完成渐显范围；尾部 Markdown 结构重解释与代码高亮会瞬时切换；示例重新生成会先清空旧回答。系统非零动画缩放也只作用于文本，不完整作用于滚动。

## 决策

1. 动画只表达内容到达时间，不控制源文本、解析、文档发布、排版或语义的速度。禁止逐字符/逐 token 串行动画队列，也不增加 80–100ms 的视觉发布节拍；会话继续使用 16/32ms presentation cadence。
2. 同一 Block 的 `BlockEnter` 与 `TextAppend` 使用独立绝对时间线。首次追加不再清除 Block 入场；旧前缀视觉 alpha 为 `blockAlpha`，新增后缀为 `blockAlpha × rangeAlpha`。Block 入场采用 500ms UIKit ease-in-out，后缀继续采用 500ms Swift cubic easing 和不足 100ms 的分组启动窗口。
3. `FullFidelity` 保留所有 Swift 分组，仅用于显式高保真或 `SwiftReference`。默认 `Adaptive` 与 `Lightweight` 每个 Block 最多保留 5 个常规未完成 revision 批次；第 6 批到来时，最旧批次从当前 alpha 使用 80ms ease-out 连续结清。所有新批次立即开始，不等待旧批次。
4. 10K/30K 的单向分组降级继续与批次上限同时生效。压力策略只能压缩旧批次的中间 alpha，不能推迟、截断或隐藏最终文字；Complete 后视觉尾债不得随回答长度增长，最长仍由最后一次 500ms 渐显决定。
5. 新增 `MotionIntent.StructureSettle`。它只适用于严格 Append 或 Complete 导致的最终可见尾部结构重解释，且必须复用稳定 BlockId；Snapshot、缩短、非前缀替换、Reset 和 Cancel 不播放。最终结构、尺寸和语义首帧生效，Block 仅以 160ms、0.82 初始 alpha、2dp 位移进行 draw-only 收敛。
6. 代码高亮保持 latest-wins。Streaming 状态先等待固定 120ms 静止窗口，再在后台计算；Complete 绕过等待。新后缀立即使用基础代码色，已确认前缀颜色保留；同一代码版本的新样式使用两层各布局一次的 120ms layer 交叉淡化，旧层清除语义和交互，动画帧不重新布局。
7. 非零系统动画缩放作用于滚动时长、速度和加速度：时长乘以 scale，速度上限除以 scale，加速度上限除以 `scale²`。0.5×、1×、2× 保持相同归一化轨迹；scale 为 0 时文本、结构、高亮和滚动全部立即完成。
8. 自动跟随继续只监听内容几何和底部锚点，不监听 alpha、高亮或结构动画帧。Complete 的 final flush 只等待最终布局，不等待渐显完成；用户滚动所有权、暂停恢复和迟滞阈值不变。
9. 示例增加确定性 `SwiftReference`：每批 48 个本地化字素、200ms 间隔、不因换行提前切块、使用持续增长的 `ReplaceSnapshot` 并强制 `FullFidelity`。它只用于视觉对照，不限制真实上游输入速度。
10. 重新生成属于宿主能力，使用两个完全独立的 Slot。旧回答保留到新会话首个非空文档完成首帧布局；随后旧 Slot 以 140ms ease-out 退出。隐藏/退出 Slot 无语义、无手势，结束后 Reset 并释放文档、Ledger、列表和 Follow 状态。该机制不进入 Markdown 领域模型或 `TextRevealBackend`。
11. `DrawPhaseTextRevealBackend` 继续作为默认后端。本 ADR 不改变 parser 选择、Markdown 模型或现有滚动状态机。

## 选择依据

- RevealLedger 数值测试证明 0/64/128ms 连续追加不会重启 Block 入场，Adaptive 溢出在切换帧保持 alpha 连续且常规批次不超过 5；
- Pixel 3a Compose 设备测试覆盖渐显、滚动接管、final flush、结构/排版及语义；示例定向测试证明取消、Reset 与双 Slot 交接无空白和重复语义；
- 0.5×/1×/2× 的 Follow 单元模拟保持归一化轨迹；Reduce Motion 继续首帧结清；
- Pixel 3a motion-only 四组轨迹均最终精确落底，最大活跃 Segment 为 9，速度与加速度均低于既有上限；P95 通过，但两组冷迭代 P99 未通过，完整证据保留在验证报告中。

## 后果

### 正向

- 上游输出再快也不会被动画排队拖慢，完整文本、复制和可访问语义始终以最新 revision 为准；
- Block 首次出现与首批追加连续，不再产生“突然全亮再重新渐显”的断层；
- 高频 revision 的动画与绘制成本有确定性上界，且降级不会突然跳亮；
- 尾部结构和代码颜色变化具有低存在感收敛，同时不保留旧文档布局；
- 滚动、文本、结构和高亮对系统动画设置具有一致语义；
- 重新生成不再用空白帧换取状态重置。

### 成本与限制

- `FullFidelity` 故意不限制范围，只适合作为明确选择，不是高速流式场景的默认策略；
- StructureSettle 只解决最终尾部结构，不是通用内容替换动画；
- 高亮交叉淡化在 120ms 内同时保留两份文本布局，大代码块仍需独立性能基准；
- 双 Slot 在最长 140ms 交接窗口内同时持有两套宿主状态，之后必须及时 Reset；
- Pixel 3a 聚合 motion-only P99 尚未完全通过，120Hz 也未验证，因此阶段保持 Verification。

## 被否决方案

- 打字机式逐字符发布：会人为降低已经足够快的上游输出速度，并持续改变换行；
- 等上一批动画完成再显示下一批：视觉尾债随回答长度增长；
- 第 6 批直接全亮：会产生可见 alpha 跳变；
- 用 `animateContentSize` 处理 Markdown 结构变化：会改变布局轨迹并干扰自动跟随；
- 高频时降低上游 chunk 频率或 presentation cadence：掩盖性能问题并增加内容延迟；
- 在渲染后端内部实现重新生成：会把聊天宿主生命周期错误地耦合进 Markdown 库。

## 后续条件

- 需要单独定位 Pixel 3a 每组首次冷迭代造成的 motion-only P99 异常，门禁通过前不得宣称 60Hz 性能最终验收；
- 120Hz 真机必须补验 P95/P99 和 40/80/120/160ms 轨迹；
- 大代码块的双层高亮内存与帧耗时需要独立 benchmark；
- 后续 Markdown 节点只能复用 MotionIntent/RevealLedger/结构能力，不得重新引入串行动画队列。

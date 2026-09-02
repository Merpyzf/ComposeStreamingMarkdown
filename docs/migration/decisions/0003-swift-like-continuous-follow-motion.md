# ADR 0003：Swift 式连续自动跟随动效

- Status：Accepted（60Hz 功能与 motion-only 门禁通过；120Hz 最终视觉门禁待补）
- Date：2026-08-28
- Supersedes：补充 [`0001-core-motion-foundation.md`](0001-core-motion-foundation.md) 的滚动执行策略，不改变滚动所有权状态机
- Evidence：[`core-follow-motion-performance.md`](../reports/core-follow-motion-performance.md)

## 背景

旧实现已经具备 Following / UserInteracting / PausedByUser / ReturningToLatest / Disabled
状态和用户接管语义，但每次高度变化只会启动一次独立的 `animateToEnd`：动画期间到来的目标先标记
dirty，当前 160ms 结束后再开启下一轮。该策略会让高频新增距离被压入后一段动画，也无法为每一批高度增长保留自己的开始时间。

旧 LazyList 距离还会使用“平均可见 item 高度 × 未显示数量”估算远端尾部，异构 item、单个超高 assistant
和暂未测量的尾部都可能产生过大的单帧目标。它可以验证基本自动跟随，却不足以作为长期动效基础。

## 决策

1. 文本渐显与滚动动效继续分别配置。滚动使用分层 `FollowMotionSpec`：被动跟随默认 160ms，显式“回到最新”默认 220ms；系统 duration scale 为 0 时直接完成。
2. 被动跟随采用 `SwiftLikeSmoothEasing = 3t² - 2t³`。它保留 80ms 约 50%、160ms 完成的 Swift 节奏，同时让起止速度归零；不复制 Swift Demo 的线性速度突变。
3. 每次观测到的正向高度增量建立独立绝对时间 Segment。旧 Segment 不因新目标重启；同帧目标合并；最多保存 32 个活跃 Segment，溢出进入有界 backlog，不丢距离、不逐帧分配。
4. 所有 Segment 的计划位移先汇总，再经过全局 2 viewport/s 速度和 12 viewport/s² 加速度上限；内容缩短只结清多余计划，不播放反向动画。
5. `StreamingFollowEffect` 只维护一个按需运行的被动滚动任务，并通过 `MutatePriority.Default` 让用户输入自然取消。Stop、Return、Disable、Reset 与 Reduce Motion 都清理旧时间线。
6. `onContentChanged` 只维护未读语义；只有内容几何变化或 final flush 唤醒滚动。透明度帧和文本内容变化但高度不变不会启动空动画。
7. 新增 `ScrollEndAnchorState` 及 viewport/end-anchor Modifier。`ScrollViewportSnapshot` 明确返回距离、viewport 和 exactness；LazyList 优先使用宿主底部锚点，删除按 item 数量放大的平均高度估算。
8. 锚点未测量时，LazyList 每次最多保守推进一个 viewport 并重新测量。显式“回到最新”遇到 inexact 或超过 1.5 viewport 时先定位末尾附近，再执行最后 220ms 动画。
9. 60Hz motion-only 使用 `ScrollState` 隔离 parser、文本 layout、渐显和 Lazy 重新测量成本；Lazy/超高 item/锚点销毁则由 Compose UI 与综合流式 Macrobenchmark 覆盖。

## 后果

### 正向

- 高频 token 不会反复取消、重启或压缩已有滚动时间线；文本渐显和视口位移可自然并行。
- 精确底部锚点将产品目标与 Lazy item 数量、平均高度解耦，远距离与异构内容不再制造巨大估算跳动。
- 轨迹计算为固定数组和原始数值，活跃状态与总 token 数无关；遥测可以直接记录 Segment、速度、加速度、残差和 inexact 帧。
- Markdown Renderer 仍不拥有聊天列表，FollowController 的五态语义和宿主集成边界不变。

### 成本与限制

- LazyList 每个滚动帧仍有列表放置/测量成本；motion-only 通过不代表“文本增长 + Lazy + parser + reveal”综合性能通过。
- 160ms 是单个增量的时间规格。受全局速度/加速度限制时，大距离允许更晚收敛，以稳定性优先于强行赶到末帧。
- Pixel 3a 只完成 60Hz 功能与性能验收。120Hz 真机通过前，最终视觉门禁保持未完成。

## 被否决方案

- 每个 token 重启 `animateScrollTo`：会取消旧时间线并形成速度断点。
- 将后续目标压入当前动画的剩余时间：会在末段突然加速。
- 使用弹簧或 overshoot：不符合低存在感、无回弹的 Swift 观感基准。
- 未测量尾部直接乘平均 item 高度：异构列表会放大误差并导致单帧跳动。
- 使用 `PreventUserInput`：会抢占用户手势，违反滚动所有权协议。

## 验证结论

- JVM 轨迹：0/80/160ms、连续 Segment、单调性、速度/加速度、32 Segment、内容缩短和模拟 60/120Hz 均通过。
- Pixel 3a Compose UI：15/15 通过；覆盖活跃动画接管、暂停锚点、手动到底恢复、远距离预定位、关闭动效即时落底、final flush 等待精确锚点、横向手势、超高 Lazy item、1dp sentinel 精确距离及锚点离屏失效。
- Pixel 3a 60Hz motion-only：200/150/64/20ms cadence 的 P95 无正向 overrun，P99 均不超过 4ms；详见性能报告。
- Pixel 3a 10K 综合回归：滚动真实参与且最终残差为 0，相对旧 CPU/overrun P95/P99 最大退化 4.3%，满足 10% 回归门禁。
- 120Hz 真机仍是最终视觉门禁，不能由模拟时钟替代。

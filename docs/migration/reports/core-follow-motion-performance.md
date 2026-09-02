# Swift 式连续自动跟随动效报告

- Status：Pixel 3a 60Hz 功能与 motion-only 门禁通过；120Hz 最终视觉门禁待补
- Date：2026-08-28
- Mode：Local-first
- Branch：`feature/core-motion-foundation`
- Implementation baseline：`1693678` 之后的本地未提交变更
- ADR：[`0003-swift-like-continuous-follow-motion.md`](../decisions/0003-swift-like-continuous-follow-motion.md)

## 目标与边界

本报告验证滚动执行器自身，而不是重新宣称完整 Markdown 流式渲染性能通过：

- 160ms 低存在感跟随，80ms 约到达 50%，无 overshoot 和反向位移；
- 连续高度增长各自保留绝对开始时间，不重启旧 Segment；
- 速度不超过 2 viewport/s，加速度不超过 12 viewport/s²；
- Segment、backlog 和遥测内存不随总 token 数增长；
- 用户接管、暂停、恢复、final flush、Reduce Motion 和精确底部锚点不回归；
- motion-only 不混入 parser、Markdown text layout、Reveal backend 或 Lazy 异构 item 重新测量成本。

LazyList、超高 assistant、1px/1dp 尾部锚点和异构 item 继续由 Compose UI 与综合流式基准覆盖。首次 motion-only 使用 LazyColumn 的 20ms 数据被保留为分项诊断，不作为滚动执行器结论。

## 环境与判定阈值

| 项目 | 配置 |
|---|---|
| 设备 | Google Pixel 3a (`sargo`) |
| 系统 | Android 12 / API 32 |
| 显示 | 60Hz |
| Target | 非 debuggable `benchmark` build，`CompilationMode.Full()` |
| Motion-only viewport | 精确 `ScrollState`；动态几何、不含文本和 LazyList |
| 每组有效生成时长 | 约 4 秒，3 次迭代 |
| 性能门禁 | `frameOverrunMs P95 ≤ 0ms`，P99 ≤ 4ms |
| 轨迹门禁 | 最终距离 0；速度 ≤ 2 viewport/s；加速度 ≤ 12 viewport/s²；活跃 Segment ≤ 32 |

steady-state motion-only 在测量区外执行一次 4dp 预热，用于排除类加载和第一次 scroll mutation；该预热不用于掩盖启动成本，启动性能由独立启动基准负责。

## 60Hz motion-only 结果

| cadence / 用途 | CPU P50 / P95 / P99 (ms) | Overrun P50 / P95 / P99 (ms) | 最大活跃 Segment | 最大单帧滚动 (px) | 最大速度 / 加速度 | 最后目标到稳定 | 结论 |
|---|---:|---:|---:|---:|---:|---:|---|
| 200ms / Swift 对照 | 4.2 / 15.3 / 19.3 | -14.4 / -1.6 / 2.5 | 1–2 | 1.85 | 0.063 / 1.255 | 183–184ms | 通过 |
| 150ms / 动画末段增高 | 4.2 / 15.7 / 17.3 | -14.4 / -1.7 / -0.8 | 2 | 1.75 | 0.062 / 1.208 | 167–184ms | 通过 |
| 64ms / 持续重定向 | 4.8 / 17.3 / 21.4 | -13.9 / -1.2 / 2.8 | 3–4 | 4.06 | 0.138 / 2.014 | 150–184ms | 通过 |
| 20ms / 高频重定向 | 5.6 / 16.8 / 17.8 | -13.1 / -1.2 / 0.1 | 8–9 | 9.86 | 0.349 / 3.957 | 167ms | 通过 |

“最大速度 / 加速度”单位分别为 viewport/s 和 viewport/s²。四组均满足：

- `inexactDistanceFrames = 0`；
- `finalDistanceToEndPx = 0` 且 `finalDistanceExact = true`；
- 无 overshoot、无负向 `scrollBy`；
- 活跃 Segment 远低于 32 上限；
- 20ms 场景 200 次高度更新合并为 198–199 次 retarget，同帧事件被合并且没有丢失最终距离；
- 应用观测 managed heap 峰值约 5.2–6.2MB，没有随更新次数线性增长。

200ms 场景的收敛时间略高于 160ms，是最后目标后的安静帧确认与采样粒度，不代表单个小距离 Segment 被重启。轨迹单测在 0/80/160ms 仍分别验证 0%/约 50%/终点。

## 10K 综合流式回归

在 motion-only 通过后，使用同一 Pixel 3a 复跑既有 `10K / multi-block / chunk16 /
16ms / draw-phase / following` 场景，确认连续滚动不是通过脱离真实渲染获得的孤立结果：

| 指标 | 原综合基线 | 本次滚动升级 | 变化 | 10% 回归门禁 |
|---|---:|---:|---:|---|
| CPU P50 | 30.67ms | 31.0ms | +1.1% | 通过 |
| CPU P95 | 41.39ms | 41.3ms | -0.2% | 通过 |
| CPU P99 | 47.22ms | 46.8ms | -0.9% | 通过 |
| Overrun P50 | 25.70ms | 26.6ms | +3.5% | 通过 |
| Overrun P95 | 42.57ms | 44.4ms | +4.3% | 通过 |
| Overrun P99 | 50.48ms | 50.4ms | -0.2% | 通过 |

本次综合遥测记录 194 次 retarget、最大 4 个活跃 Segment、最大速度 1.046
viewport/s、最大加速度约 12 viewport/s²、`inexactDistanceFrames = 0`，并以
`finalDistanceToEndPx = 0` 完成 final flush。滚动升级没有使既有综合 CPU/overrun
P95/P99 退化超过 10%，但该场景本身仍明显不满足 60Hz 总帧预算；失败仍归属于已记录的
parser、文本 layout 与 draw-phase 重复绘制综合成本，不能因滚动分项通过而改写为性能通过。

## 分项诊断：为什么 motion-only 不使用 LazyColumn

首轮 20ms 实验使用“LazyColumn + 1,000dp 巨型 item 每次增高”，结果为 overrun P95/P99 `15.0/15.9ms`。改成精确 `ScrollState` 后，在相同 20ms 频率下先得到 `-1.2/15.5ms`；统一约 4 秒样本并排除首次 mutation 后最终为 `-1.1/0.3ms`。

这证明首轮主要混入两类非执行器成本：

1. 动态 Lazy item 的重新测量与放置；
2. 短样本中启动/结束单帧对 P99 的放大。

因此结论被严格限定为“连续滚动执行器通过 60Hz motion-only 门禁”。它不推翻既有综合性能报告中长文本、Lazy 高度增长和 Reveal backend 的失败结论。

## 功能与轨迹证据

- `PassiveFollowTimelineTest`：Swift smoothstep、80/160ms、0/80/150ms 多 Segment、速度/加速度、32 Segment、缩短、60/120Hz 模拟和 settle latency 定义；
- `StreamingFollowControllerTest`：内容事件不启动空动画、几何事件唤醒、final flush 不被 passive conflation 覆盖；
- `StreamingFollowEffectTest`：Pixel 3a 上的小距离轨迹、用户接管/暂停/恢复、关闭动效即时落底、final flush 等待精确锚点、横向手势、超高 Lazy item、1dp sentinel 精确锚点及离屏失效；
- 正式聊天示例：文本渐显、滚动动效、自动跟随三个开关独立，新增 48 字符/200ms Swift 对照场景并保留 64/20ms 高频场景。

## 尚未完成

- 120Hz 真机的 P95/P99 与 40/80/120/160ms 归一化轨迹；
- 综合流式回归已满足“相对旧基线不退化超过 10%”，但 parser/text layout/reveal/Lazy 总成本仍按原报告单独优化；
- 表格等横向交互加入正式 Renderer 后需复跑手势所有权；
- 不可测量尾部的保守推进虽有功能测试与遥测，仍需在真实超长聊天历史中补充 Release Trace。

在 120Hz 真机通过前，只能标记“60Hz 动效功能验收通过”，不能标记最终视觉门禁完成。

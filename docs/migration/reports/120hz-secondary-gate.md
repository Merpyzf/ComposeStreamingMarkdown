# 120Hz 二级门禁验证报告

- Status：Gate Failed（视觉轨迹通过；Motion 帧门禁与 Library 综合门禁失败）
- Date：2026-08-31
- Mode：Local-first / 快速收敛
- Branch：`codex/120hz-secondary-gate`
- Baseline：`b4c41a8`
- Test infrastructure：`427252b`
- Device：OPPO Find X8s（PKT110）、Android 16、1216×2640、120Hz
- ADR：[`0018-motion-release-acceptance-and-frame-stability.md`](../decisions/0018-motion-release-acceptance-and-frame-stability.md)

## 结论

本轮首次在真实 120Hz 设备上验证了 Follow 轨迹、默认 DrawPhase、1K/10K 综合流式链路和长尾稳定性。

最终判定分为三部分：

1. **Swift 式视觉轨迹通过**：固定 120Hz 下单次增长在 80ms 达到 51.6%，160ms 完成；自动刷新模式为 52.6%／160ms 完成。连续重定向全程单调，无反向位移和 overshoot，最终精确落底。
2. **120Hz Motion Gate 失败**：20ms 高频场景的系统帧耗时代理 P95 为 9ms，超过 8.33ms 帧预算；连续重定向出现一帧 16ms P99。Segment、速度、加速度和滚动正确性仍全部有界，失败项是帧稳定性而不是 Follow 状态机。
3. **120Hz Library Gate 失败**：10K DrawPhase draw-only 的帧耗时代理 P95/P99 为 13/17ms；1K 与 10K integrated 分别为 34/36ms 和 30/31ms。解析、零丢字、latest-only 队列和最终收敛仍通过，主要性能债继续位于高频 presentation、文本 layout 和默认 DrawPhase 多范围绘制的同帧叠加。

因此，本阶段已经得到明确的失败结论并完成测试收敛。不得将 120Hz 标记为生产通过，也不需要继续调整 500ms／100ms／160ms 视觉参数。下一轮应只处理无视觉损失的渲染与发布性能。

## 环境资格与已知限制

### 有效资格

- 物理屏支持并实际运行 120.00001Hz；测量期间最小、最大和最终刷新率均为 120.00001Hz；
- 所有有效场景 `highRefreshFrameFraction = 1.0`，刷新率切换次数为 0；
- AndroMeld Mirror 已停止，`virtualDisplayCount = 0`；
- 目标 Benchmark APK 使用 `speed` 编译，系统动画缩放为 1×，省电模式关闭；
- 结束后已恢复 `min_refresh_rate = null`、`peak_refresh_rate = 120.00001` 和原始 animator duration 设置。

### 用户批准的快速收敛例外

用户明确要求不再以 `Thermal Status = 0` 作为硬性前置条件。本轮接受 OPPO 派生 `shell_skin` 位于 37°C 阈值附近的 Thermal Status 1；结果只能用于失败判定，不能作为冷机性能上界。

ColorOS 还会在约 70 秒后通过 `o-stop(35)` 主动结束 Macrobenchmark instrumentation，并留下无法由 shell 清理的 `trace_processor_shell`。因此：

- 原计划的两批×五轮 Perfetto/FrameTimeline 聚合未能形成有效结果；
- 快速收敛改为每个场景一次独立前台 Benchmark Activity；
- 刷新率、轨迹、队列和库内指标来自同一正式 Benchmark Activity；
- 帧耗时使用 `dumpsys gfxinfo` 百分位作为 8.33ms 预算代理，不伪装成 FrameTimeline 的 `frameOverrunMs`；
- 由于多项代理数据已经明显超过预算，本轮可以判失败，但不能用于宣称通过或精确比较小于 1ms 的差异。

## 60Hz 配对控制

重启前的固定 60Hz 校准场景确认测试轨迹口径正常：

| 指标 | 结果 |
|---|---:|
| 活动刷新率 | 60Hz，零切换，零虚拟显示 |
| callback P50 | 约 16.61ms |
| 0/40/80/120/160ms 归一化位置 | 0 / 22.5% / 52.1% / 91.5% / 100% |
| frame duration CPU P95 / P99 | 6.98 / 9.19ms |
| frame overrun P95 / P99 | -4.56 / -3.18ms |

该控制组只用于确认轨迹采样方法，没有冒充原计划的两批五轮正式统计。

## 120Hz 轨迹与 Motion-only

### 单次增长

| 模式 | callback P50 / P95 / P99 | 0/40/80/120/160ms | 反向 / overshoot | 判定 |
|---|---:|---:|---:|---|
| Fixed120 | 8.306 / 8.337 / 8.407ms | 0 / 13.7% / 51.6% / 87.4% / 100% | 0 / 0px | 视觉轨迹通过 |
| Automatic | 8.308 / 8.432 / 8.824ms | 0 / 13.7% / 52.6% / 87.9% / 100% | 0 / 0px | 零售动态模式通过 |

固定 120Hz 的 80ms 位置满足 `50% ± 5%`，160ms 终点误差为 0；自动模式同样保持 120Hz，未发生模式切换。

### 连续重定向与 cadence

| 场景 | 活跃 Segment | 速度 / 加速度上限 | callback P50 / P95 / P99 | gfx P50 / P95 / P99 | 判定 |
|---|---:|---:|---:|---:|---|
| 0/80/150ms 连续重定向 | 3 | 0.211 viewport/s / 2.913 viewport/s² | 8.311 / 8.347 / 8.364ms | 5 / 7 / 16ms | P99 失败 |
| 200ms Swift 对照 | 1 | 0.053 / 1.768 | 8.309 / 16.621 / 16.633ms | 5 / 7 / 9ms | 帧间隔存在跳帧 |
| 20ms 高频 200 次 | 9 | 0.279 / 2.862 | 8.315 / 16.622 / 16.643ms | 5 / 9 / 10ms | P95 超过 8.33ms |

所有场景最终距底部 0px，反向位移和 overshoot 都为 0；最大 Segment 9，小于 32。Motion Gate 的失败不来自队列失控、速度超限或滚动所有权。

## Reveal 与综合链路

| 场景 | 关键功能指标 | callback P50 / P95 / P99 | gfx P50 / P95 / P99 | 判定 |
|---|---|---:|---:|---|
| 10K DrawPhase draw-only | 动画帧 composition/layout=0；draw pass=2 | 8.308 / 8.333 / 8.360ms | 10 / 13 / 17ms | 失败 |
| 1K single chunk1/8ms | source-to-render P95 50.33ms；queue=1；零丢字；range/pass=15 | 16.609 / 16.623 / 16.641ms | 24 / 34 / 36ms | 功能通过，帧失败 |
| 10K multi chunk16/16ms | source-to-render P95 34.68ms；queue=1；零丢字；range=36/pass=35 | 16.606 / 16.627 / 16.646ms | 24 / 30 / 31ms | 功能通过，帧失败 |

1K/10K 的 parser P95 分别为 1.79ms 和 2.53ms，Complete 分别为 2.06ms 和 11.72ms。两组 `source-to-render P95 ≤100ms`、`maximumWaitingRequests = 1`、最终源码长度准确，说明 Parser 与 latest-only 调度不是本轮否决项。

1K/10K 的最终视觉尾债分别为 465ms 和 461ms，计划尾债分别为 464ms 和 456ms，均低于既有 650ms 观测上限；Complete 没有等待或重启渐显。

## 长尾与稳定性抽样

| 场景 | 结果 | 判定 |
|---|---|---|
| 500-cell 首次布局 | source-to-presented 88.19ms；callback 最大约 57.94ms；gfx P99 31ms | 功能通过，长尾帧失败 |
| 交叉嵌套＋暂停阅读＋陈旧资源 | Completed；queue=1；最大帧间隔 16.63ms；无失败 | 通过 |
| 图片＋前缀 Snapshot＋Reset＋超时资源 | Idle；active resource=0；精确取消图片请求 2/2 | 通过 |

稳定性抽样没有 crash、ANR、OOM、非法 range 或陈旧 revision 覆盖。原计划 30 个 120Hz 回放未全部执行；既有离线回归仍由 Stability Lab 与 Pixel/API 26 门禁承担。

## Gate 判定

| 门禁 | 结果 |
|---|---|
| 设备实际 120Hz、零切换、零虚拟显示 | 通过 |
| 40/80/120/160ms 视觉轨迹 | 通过 |
| 单调、无 overshoot、最终 ≤1dp | 通过 |
| Segment、速度、加速度有界 | 通过 |
| 120Hz Motion 帧 P95/P99 | **失败** |
| 10K 默认 DrawPhase draw-only | **失败** |
| 1K/10K source-to-render、队列和零丢字 | 通过 |
| 1K/10K integrated 帧门禁 | **失败** |
| 长尾资源生命周期抽样 | 通过 |
| 500-cell 120Hz 帧稳定性 | **失败** |
| `120Hz Motion Gate` | **Gate Failed** |
| `120Hz Library Gate` | **Gate Failed** |

## 后续方向

1. 保持 500ms Reveal、100ms 分组窗口、160ms Follow 和“最终布局先行”不变；
2. 优先减少 integrated 场景中的 presentation 数、稳定尾部重复 layout 和 reference DrawPhase 的多范围重复绘制；
3. 将无视觉损失的 Recorded/display-list 方向继续用于隔离验证，但只有 integrated P95/P99 与内存同时改善时才能重新评估默认后端；
4. 500-cell 表格继续独立优化首次测量与横向滚动，不和普通文本后端混淆；
5. 在更接近 AOSP 的 120Hz 设备上补跑 Perfetto 两批五轮，以获得精确 `frameOverrunMs`；在此之前不影响本轮失败结论。

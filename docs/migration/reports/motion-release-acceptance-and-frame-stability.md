# 动效发布验收与帧稳定性报告

- Status：Superseded for 120Hz（Pixel 3a motion-only 通过；120Hz 失败结论见独立报告）
- Date：2026-08-31
- Mode：Local-first
- Branch：`feature/motion-release-acceptance`
- Baseline：`aa5d322`
- Swift behavior baseline：`95bb755`
- ADR：[`0018-motion-release-acceptance-and-frame-stability.md`](../decisions/0018-motion-release-acceptance-and-frame-stability.md)
- 120Hz evidence：[`120hz-secondary-gate.md`](120hz-secondary-gate.md)

## 结论

本轮没有修改任何产品视觉参数。Pixel 3a 之前在 200ms 与 20ms motion-only 场景出现的聚合 P99 异常，不来自 160ms Follow 时间线，而来自 Macrobenchmark 点击 Material Button 时首次创建 ripple／shader。将入口改为无 indication 的语义点击面，并把冷启动独立量测后，两组 P95/P99 都通过。

当前可以确认：Swift 式自动跟随本身已经达到 Pixel 3a 60Hz 发布门禁；Complete 不等待动画，Ledger 的绝对截止时间也没有被终止事件延长。尚未通过的是完整流式链路的帧稳定性，其中同时包含高频 parser 发布、文本重排、多范围 DrawPhase 和滚动。该问题不能再归因给 FollowController。

记录型 DrawPhase 候选在 10K draw-only 中表现优秀并保持像素完全一致，但在 10K integrated 中没有改善 P95，P99 和 RSS 反而退化，因此不替换默认后端。

## 本轮实现

- motion-only、text-rendering 和 integrated 启动控件移除 Material ripple／shader；
- 新增独立冷启动基准，避免隐藏真实启动成本；
- Benchmark 后端名称与产品实际默认实现对齐；
- RevealFrameClock 使用 Compose vsync 时间戳；
- RevealLedger 增加只读绝对尾债诊断；
- Complete 测试验证不会延长既有截止时间；
- FullFidelity 测试验证 500ms range＋不足 100ms stagger 的总包络小于 600ms；
- 新增 Append、BlockEnter 与 StructureSettle 同时存在时 alpha 不回退测试；
- 新增 Recorded DrawPhase 实验候选及 display-list record/replay 诊断；
- Pixel 3a 与 API 26 在 0/50/100/250/500/600ms 相对时间点逐像素对比 reference。

## Pixel 3a motion-only

设备：Pixel 3a、API 32、60Hz、thermal status 0、非 debuggable benchmark、`CompilationMode.Full()`、每场景三轮。

| 场景 | CPU P50 / P95 / P99 | Overrun P50 / P95 / P99 | 判定 |
|---|---:|---:|---|
| 200ms Swift 对照 | 4.16 / 6.67 / 16.71ms | -14.49 / -12.12 / -1.79ms | 通过 |
| 20ms 高频 200 次更新 | 4.92 / 6.24 / 7.00ms | -13.58 / -12.16 / -11.44ms | 通过 |

200ms 三轮各自 P99 为 -1.16、-1.20、-2.24ms；最大单帧 overrun 分别为 4.18、1.58、0.40ms。20ms 场景帧数中位 261，活跃时间线有界且最终精确落底。

修复前后不删除首轮样本。修复前首轮前三帧约为 113/99/101ms（200ms 场景）和 48/34/32ms（20ms 场景）；修复后这些启动尖峰消失，证明它们属于触发面初始化，而不是 Follow retarget。

### 冷启动独立数据

Motion benchmark surface 冷启动五轮：TTID 最小 748.6ms、中位 760.8ms、最大 764.1ms。该数据保留为 Sample/Compose 冷启动债，不计入 160ms Follow 轨迹。

## Complete 与多动效时间线

- `Complete` 在最终文档发布时直接检查 Ledger，不等待 Reveal；
- 10K integrated 实测 `finalRevealPlannedTailMillis = 458ms`，观测 settle 为 464ms；
- Follow final flush 为 110ms，最终 `distanceToEndPx = 0`；
- 单元测试证明 Complete 只让既有 deadline 随时间自然减少，不新增或重启动画；
- 单元测试证明 Append 后发生 StructureSettle 时，原 BlockEnter 绝对时间不重启，单帧 alpha 不回退；
- FullFidelity 多 range 的最晚截止时间严格小于 revision 到达后 600ms。

这里的 500ms 是每个 range 的固定持续时间。后 100ms 内启动的多个 range 并行执行，因此不存在随回答长度增长的动画队列。

## DrawPhase 对照

### 10K draw-only

测试入口修正后，当前 reference 与 Recorded 候选都通过 60Hz 帧门禁：

| 后端 | CPU P50 / P95 / P99 | Overrun P50 / P95 / P99 | Heap / RSS anon 中位（KiB） | 判定 |
|---|---:|---:|---:|---|
| Reference DrawPhase | 13.49 / 15.23 / 16.41ms | -3.34 / -1.64 / -1.40ms | 8,633 / 36,400 | 通过 |
| Recorded DrawPhase | 9.28 / 10.69 / 15.35ms | -6.18 / -4.76 / -2.33ms | 8,121 / 35,956 | 隔离场景通过 |

Recorded 候选 P95 CPU 比 reference 低约 29.8%，并在 Pixel 3a/API 26 的六个 Swift 检查点达到 `changedPixels = 0`。

### 10K integrated

| 后端 | CPU P50 / P95 / P99 | Overrun P50 / P95 / P99 | Heap / RSS anon 中位（KiB） | 判定 |
|---|---:|---:|---:|---|
| Reference DrawPhase | 18.21 / 29.69 / 35.10ms | 0.40 / 16.64 / 20.49ms | 55,940 / 89,240 | 帧门禁失败 |
| Recorded DrawPhase | 19.34 / 29.17 / 35.91ms | 2.42 / 16.35 / 23.88ms | 55,888 / 100,064 | 默认化否决 |

Recorded 的 P95 overrun 仅改善约 1.7%，P99 退化约 16.5%，RSS anon 增加约 12.1%。多 Block、多活跃 range 下 display-list 回放最多达到 35 次，隔离场景收益不能迁移到真实链路。

因此：`DrawPhaseTextRevealBackend` 继续为默认；Recorded 与 ExactMask 都不得自动启用。

## 高频 integrated 现状

| 场景 | source-to-render P95 | CPU P95 / P99 | Overrun P95 / P99 | 最大活跃 range | 判定 |
|---|---:|---:|---:|---:|---|
| 1K single / chunk1 / 8ms | 46.66ms | 20.45 / 32.36ms | 1.80 / 14.97ms | 19 | 展示延迟通过，帧门禁失败 |
| 10K multi / chunk16 / 16ms | 47.98ms（Recorded 对照） | 29.69 / 35.10ms（Reference） | 16.64 / 20.49ms（Reference） | 36 | 展示延迟通过，帧门禁失败 |

两组最大等待解析请求为 1，最终字符零丢失，Complete 尾债有界。1K 每帧最多绘制 19 个活跃 range；这是 Swift TextStorage 单次文字绘制与 Compose reference 多 Path 重绘之间的已知技术差异。

## API 26 与功能验证

- API 26：Recorded 与 reference 六个 Swift 检查点逐像素一致；
- Pixel 3a：同一视觉测试逐像素一致；
- Pixel 3a：`markdown-compose` 全量设备测试 57/57 通过；
- JVM：RevealLedger、Complete deadline、FullFidelity 包络和 StructureSettle 组合测试通过；
- alpha 帧不增加 composition 或 text layout；
- 系统 Reduce Motion、用户接管、PausedByUser 与 final flush 既有契约未改变。

## Gate 判定

| 门禁 | 结果 |
|---|---|
| 视觉曲线与时长冻结 | 通过 |
| 禁止打字机与展示积压 | 通过 |
| Pixel 3a 200ms motion-only P95/P99 | 通过 |
| Pixel 3a 20ms motion-only P95/P99 | 通过 |
| Complete 不阻塞且不延长 deadline | 通过 |
| 500ms range＋100ms stagger 绝对边界 | 通过（总包络 <600ms） |
| Pixel/API 26 Recorded 像素一致性 | 通过 |
| Recorded 作为默认后端 | 否决 |
| 1K/10K integrated 帧门禁 | 失败，独立性能债 |
| 120Hz 真机 | 待验证 |

## 后续

1. 保持当前视觉规范与默认 DrawPhase，不继续在动效曲线上试错；
2. 下一性能工作应针对高频 presentation 下的 parser/measure/draw 同帧预算和多 range 绘制，不修改 Follow；
3. 120Hz 真机补跑 motion-only 及 40/80/120/160ms 轨迹；
4. 在 Recorded 候选获得 integrated P99 和内存同时改善前，不考虑默认化。

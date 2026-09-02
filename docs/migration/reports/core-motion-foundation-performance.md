# 核心动效基建性能基线

- Status：60Hz 基线已形成；最终渐显后端性能门禁未通过
- Date：2026-08-28
- Mode：Local-first
- Branch：`feature/core-motion-foundation`
- Baseline：`28bd239`
- ADR：[`0002-streaming-cadence-and-textview-fallback.md`](../decisions/0002-streaming-cadence-and-textview-fallback.md)
- Follow motion supplement：[`core-follow-motion-performance.md`](core-follow-motion-performance.md)

## 结论

本轮已经建立可重复的 Release-like Macrobenchmark，并验证流式调度的队列上限、解析合并、文本绘制次数、帧耗时和内存。

结论不是“后端已选定”，而是：

1. latest-only 调度与 16/32ms 呈现节拍能无损累积源文本，压力场景的等待请求上限保持为 1，`Complete` 能发布 10K/50K 最终内容；
2. draw-phase 的功能语义成立，但活跃范围导致 `N + 1` 次文本裁剪绘制。10K 场景 P95 `frameOverrunMs` 为 42.57ms，不能作为当前生产后端通过性能验收；
3. TextView alpha-span 兜底把 50K 场景的单帧文本绘制降为 1 次并使场景完成，但 P95 `frameOverrunMs` 仍为 34.86ms。瓶颈已从范围重复绘制转向超长段落增量布局、内容高度变化和滚动联动；
4. Pixel 3a 只覆盖 60Hz，尚无 120Hz 数据。因此当前只接受“核心架构和功能链路可继续扩展”，不接受“最终后端性能选型完成”。

后续已将滚动执行器从 parser、文本布局和 Reveal 后端中隔离。200/150/64/20ms 四组
motion-only 场景均通过 Pixel 3a 60Hz 的 P95/P99 overrun 门禁；这说明滚动时间线本身不是当前
10K/50K 综合性能失败的主因。该补充不改变本报告对长段落布局和渐显后端的否决结论，详细数据见
[`core-follow-motion-performance.md`](core-follow-motion-performance.md)。

滚动升级后复跑同一 10K 综合场景，CPU P95/P99 为 `41.3/46.8ms`，overrun P95/P99 为
`44.4/50.4ms`；相对下表旧基线最大退化为 4.3%，满足本次“不超过 10%”回归门禁。该结果同时
记录 194 次滚动 retarget、最大 4 个 Segment、0 个 inexact-distance 帧和 0px 最终残差，因此
不是“滚动未生效”的假通过；但绝对帧性能依旧未通过 60Hz 门禁。

## 环境与方法

| 项目 | 配置 |
|---|---|
| 设备 | Google Pixel 3a (`sargo`) |
| 系统 | Android 12 / API 32，`user/release-keys` |
| 显示 | 60Hz |
| CPU | 8 cores；Benchmark context 报告 locked，最高 1,996,800,000Hz |
| 内存 | 3,765,854,208 bytes |
| Target | 非 debuggable `benchmark` build，Activity 可 profile |
| 编译 | 测试请求 `CompilationMode.Full()`；结果 context 记录为 `run-from-apk` |
| 指标 | `FrameTimingMetric`、`MemoryUsageMetric(Mode.Max)` 与应用内会话/渲染遥测 |
| 迭代 | 常规场景 3 次；50K TextView 场景 1 次 |

设备安装了调试/root 工具，因此本数据适合作为同机回归基线和方案否决证据，不应直接当作未改机零售设备的发布承诺。正式验收还需在干净设备与 120Hz 设备复跑。

判定遵循仓库约束：60Hz 单帧预算约 16.7ms，以持续无正向 `frameOverrunMs` 为方向；功能完成或肉眼可操作不能替代帧稳定性门禁。

## 场景矩阵

| 场景 | 后端 / parse 节拍 | CPU P50 / P95 / P99 (ms) | Overrun P50 / P95 / P99 (ms) | RSS anon max / heap max 中位数 (KB) | 结论 |
|---|---|---:|---:|---:|---|
| 1K，单 Block，chunk 1，8ms，跟随 | draw / 16ms | 16.03 / 20.82 / 23.60 | -1.41 / 2.40 / 4.94 | 110,084 / 59,495 | 可完成；P95 仍有正向 overrun |
| 1K，多 Block，chunk 3，30ms，跟随 | draw / 16ms | 16.80 / 21.02 / 32.27 | -0.83 / 3.01 / 16.79 | 67,688 / 29,986 | 可完成；尾部帧不稳定 |
| 1K，单 Block，chunk 48，100ms，不跟随 | draw / 16ms | 21.23 / 33.20 / 37.86 | 4.03 / 22.72 / 29.50 | 52,752 / 13,737 | 活跃范围集中，重复绘制成本明显 |
| 10K，多 Block，chunk 16，16ms，跟随 | draw / 16ms | 30.67 / 41.39 / 47.22 | 25.70 / 42.57 / 50.48 | 118,484 / 61,867 | 未通过 60Hz 门禁 |
| 50K，单 Block，chunk 48，8ms，跟随 | TextView / 32ms | 18.89 / 36.88 / 42.40 | 10.13 / 34.86 / 44.05 | 86,180 / 54,115 | 能完成且单次绘制；仍未通过门禁 |

50K draw-phase 原始场景在 68 秒完成时限内未结束，未产生可接受的 final telemetry。该测试以 `@Ignore` 保留为显式回归场景，日常矩阵改用 TextView 兜底完成 50K 正确性和压力采样；这不是隐藏失败，也不代表 draw-phase 已支持 50K 单段落。

## 调度与渲染遥测

新增遥测字段后复跑 10K draw-phase 三次和 50K TextView 一次：

| 指标 | 10K draw-phase | 50K TextView |
|---|---:|---:|
| 提交解析请求 | 626 / run | 1,043 |
| 开始解析 | 623–624 | 490 |
| 完成解析 | 616–622 | 418 |
| gate 前合并 | 2–3 | 553 |
| 过期解析结果 | 2–7 | 72 |
| 失败解析 | 0 | 0 |
| 最大等待请求 | 1 | 1 |
| source-to-render P50 | 46.67–47.07ms | 53.14ms |
| source-to-render P95 | 59.67–60.85ms | 82.55ms |
| composition | 541–551 | 417 |
| layout | 541–551 | 1,023 |
| draw | 4,677–4,771 | 1,036 |
| 单帧最大文本绘制 | 117 | 1 |
| 应用观测峰值 managed heap | 54.1–54.7MB | 54.5MB |
| 结果时渐显已结束 | 3/3 | 1/1 |
| 结果时距底部 | 0px | 0px |

50K 场景中 `started + coalescedBeforeStart = submitted`，规范源最终长度为 50,000 且 `Complete` 成功；72 个已开始但过期的结果被 revision/session 校验拒绝，没有覆盖新文档。队列没有随 token 数增长。最终矩阵在 `RevealLedger` 无活跃动画且 viewport 距底部为 0px 后才结束采样，因此数据包含 Complete 后的自然渐显收尾和 Following final flush。

## 技术判断

### 已通过

- 压力场景不丢字符，revision 单调，终止事件完成最后发布；
- 解析请求有界：一个运行任务、至多一个最新待处理请求；
- TextView 非度量 alpha span 在动画帧只绘制一次文本；
- 两个后端共用最终语义文本、`MotionIntent` 与 `RevealLedger`，后端替换没有改变产品动画契约；
- Macrobenchmark 覆盖 1K/10K/50K、单长段落/多 Block、1/3/16/48 字符 chunk、8/16/30/100ms 间隔及跟随滚动并发。

### 未通过或未覆盖

- draw-phase 的活跃范围绘制次数随范围数量增长；
- 10K draw-phase 与 50K TextView 均未满足 60Hz 稳定帧方向；
- 单个 50K 段落仍接近每次追加一次平台 layout，32ms 节拍不能根治累计测量；
- 当前是全局计数；稳定历史 Block 的“不重组、不重排”由 Compose UI 分 Block 测试证明，但尚未接入每 Block 的 Release Trace counter；
- 尚未测量 GPU fill、功耗、文本选择、复杂 Inline、真实 Markdown parser 或 120Hz；
- 远距离“回到最新”的预定位和高频高度变化目标重定向已通过功能测试；滚动执行器已有独立 60Hz motion-only Trace，但 Lazy/文本高度增长的综合 Trace 仍待继续分解。

## 下一性能检查点

1. 为 draw-phase 验证合并 alpha band、单层 mask 或其他不会按范围重复绘制整份 layout 的方案；
2. 为持续增长的长尾段落设计稳定布局分片，明确它与 Markdown inline、选择、语义和换行一致性的边界；
3. 在 Trace 中分别标记 parse、diff、text measure/layout、draw 和 scroll retarget，避免只看总帧时间猜测；
4. Parser 选型后用真实 Markdown 和结构重解释样本复跑；
5. 在干净 Pixel 3a 与至少一台 120Hz 真机复跑同一矩阵，再决定默认后端、自动选择或显式配置 API。

在这些检查点完成前，draw-phase 保持默认功能后端，TextView 保持显式兜底，二者都不得被文档宣称为“已通过生产性能验收”。

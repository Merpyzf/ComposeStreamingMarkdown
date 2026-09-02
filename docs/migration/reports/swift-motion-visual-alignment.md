# Swift 基准增强动效验证报告

- Status：Verification（功能门禁通过；Pixel 3a motion-only P95 通过，聚合 P99 部分失败；120Hz 待验证）
- Date：2026-08-29
- Mode：Local-first
- Branch：`feature/swift-motion-visual-alignment`
- Baseline：`c92534c`
- Swift behavior baseline：`95bb755`
- ADR：[`0008-swift-motion-visual-alignment.md`](../decisions/0008-swift-motion-visual-alignment.md)

## 结论

本轮已经把“最终排版上的流式渐显”固化为正式动效语义，而不是打字机效果。源文本接收、16/32ms 展示节拍、解析、文档发布、完整排版和语义都不等待动画；所有追加批次并行运行，Complete 立即发布最终规范文档，最大视觉尾债不随回答长度增长。

功能实现可以保留：Block 入场与后缀追加连续；默认 Adaptive 具有 5 个常规 revision 批次上限和 80ms 连续溢出结清；尾部结构重解释、代码高亮、系统动画缩放与双 Slot 重新生成均已接入既有正式边界。`DrawPhaseTextRevealBackend` 仍是默认后端，parser 与 FollowController 状态语义未改变。

Pixel 3a 60Hz 的轨迹和交互正确性通过。四组 motion-only 的 `frameOverrunMs P95` 均小于 0，最终距离均为 0 且锚点精确；但 200ms 与 20ms 场景的每组首次冷迭代出现高 CPU 帧，使聚合 P99 分别约为 15.26ms 和 15.28ms，超过 4ms 门禁。后两次迭代 P99 均无正 overrun，但不能据此删除失败样本。因此本阶段保持 Verification，不宣称 60Hz 性能最终通过。

## 已实现范围

### 无展示积压与连续渐显

- 输入与 animation ledger 完全解耦；没有逐字符/逐 token 动画队列；
- `BlockEnter` 保留原始 500ms UIKit ease-in-out 绝对时间；
- `TextAppend` 使用独立 500ms Swift cubic easing 与不足 100ms 的本地化分组窗口；
- 绘制时旧前缀使用 `blockAlpha`，新后缀使用 `blockAlpha × rangeAlpha`；
- `FullFidelity` 不压缩；默认 Adaptive/Lightweight 最多保留 5 个常规未完成 revision 批次；
- 溢出批次从当前 alpha 以 80ms ease-out 结清，切换帧数值连续；
- Cancel 立即结清，Reset 清空，Reduce Motion 首帧全亮。

### 结构与代码高亮

- `MotionIntent.StructureSettle` 只由严格 Append 或 Complete 的最终尾部结构替换产生；
- Snapshot、缩短、普通非前缀替换、Reset 和 Cancel 不产生结构动效；
- 最终结构第一帧生效，仅通过 160ms layer alpha/2dp translation 收敛；
- 结构替换会清除已失效 suffix range，但不会中断仍在运行的 Block 入场；
- Streaming 代码在静止 120ms 后才启动 latest-wins 高亮，Complete 立即启动；
- 新后缀先用基础代码色；同一代码版本的最终样式使用 120ms 双层交叉淡化；
- 旧层无语义和交互，动画帧只更新 layer alpha。

### 滚动与重新生成

- Follow 的 160ms segment、速度/加速度限制、用户接管、PausedByUser 和 final flush 语义保持不变；
- 非零系统 scale 同时缩放滚动时长、速度与加速度，单元模拟验证 0.5×/1×/2× 归一化轨迹一致；
- 自动跟随仍只由布局几何唤醒，不监听渐显、高亮或结构帧；
- SwiftReference 固定为 48 字素、200ms、无换行提前切块、ReplaceSnapshot、FullFidelity；
- 示例使用两个独立 Session/Ledger/List/Follow Slot。旧回答保留到新文档完成首帧布局，再以 140ms 退出；隐藏和退出 Slot 清除语义并禁用手势；
- 输入态只在头部独立收集，文档态只在对应 Slot 收集，transport revision 不会带动整棵聊天 Markdown 树重组；
- 离屏备用 Slot 使用非挂起式列表复位，页面销毁先取消宿主任务再关闭 Session，避免 Reset 卡住和最后 chunk/close 竞态。

## 自动化与设备验证

### JVM / 编译

- `:markdown-core:test`：通过；
- `:markdown-parser-jetbrains:test`、`:markdown-parser-commonmark:test`：通过；
- `:markdown-compose:testDebugUnitTest`、`:app:testDebugUnitTest`：通过；
- `:markdown-compose:lintDebug`、`:app:lintDebug`：通过；
- `:app:assembleR8Smoke`：通过；
- `:macrobenchmark:compileBenchmarkKotlin`：通过。

重点契约测试覆盖：

- 0/64/128ms 连续追加不重启 Block 入场；
- Overflow 切换前后 alpha 完全连续且单调，Adaptive 常规批次不超过 5；
- FullFidelity 不压缩；
- StructureSettle 不作用于 Snapshot、非尾部或普通文本替换；
- 结构收敛不清除尚未完成的 Block 入场；
- 高亮过期结果不能覆盖新版本，关闭动效时立即提交最终样式；
- Follow 的 0.5×/1×/2× 归一化轨迹一致；
- SwiftReference 按本地化字素切分、快照零丢字且不因换行提前切块。

### Pixel 3a / API 32

- `:markdown-compose:connectedDebugAndroidTest`：31/31 通过；
- `StreamingChatSampleScreenTest`：4/4 定向通过，覆盖完成、取消/Reset、回到最新和双 Slot 重新生成；
- `:app:connectedDebugAndroidTest`：12/12 通过；
- 设备热状态为 0，无热降频事件；
- 当前只有 Pixel 3a 60Hz 可用，API 26 与 120Hz 本轮未补跑。

设备测试在首次全量运行中发现并修复：未布局备用 Slot 的挂起式 `scrollToItem` 会阻塞全局 Reset；Activity 销毁时 Session close 可能与最后一次 chunk submit 竞争。修复后定向套件 4/4 通过。

## Pixel 3a motion-only 数据

配置：非 debuggable `benchmark` build、`CompilationMode.Full()`、每场景 3 次、精确 `ScrollState`、不包含 parser/text layout/reveal。门禁为 `frameOverrunMs P95 ≤ 0ms、P99 ≤ 4ms`。

| 场景 | CPU P50 / P95 / P99 (ms) | Overrun P50 / P95 / P99 (ms) | 最大 Segment | 最大单帧滚动 | 速度 / 加速度上限实测 | settle | 判定 |
|---|---:|---:|---:|---:|---:|---:|---|
| 200ms Swift | 4.24 / 12.23 / 32.28 | -14.41 / -4.01 / **15.26** | 2 | 1.85px | 0.063 / 1.255 | 184ms | P95 通过，P99 失败 |
| 150ms late retarget | 4.15 / 6.15 / 16.50 | -14.46 / -12.50 / -1.28 | 2 | 2.51px | 0.089 / 1.209 | 167–184ms | 通过 |
| 64ms continuous | 4.84 / 17.34 / 18.51 | -13.92 / -0.89 / -0.07 | 3 | 4.33px | 0.147 / 2.329 | 150–167ms | 通过 |
| 20ms high frequency | 5.53 / 17.16 / 32.04 | -13.06 / -1.12 / **15.28** | 9 | 10.14px | 0.358 / 3.731 | 167–184ms | P95 通过，P99 失败 |

速度和加速度单位分别为 viewport/s 与 viewport/s²。四组都满足：

- `finalDistanceToEndPx = 0`、`finalDistanceExact = true`；
- `inexactDistanceFrames = 0`；
- 活跃 Segment ≤9，低于 32；
- 最大速度远低于 2 viewport/s，最大加速度远低于 12 viewport/s²；
- 20ms 的 200 次更新合并为 198–199 次 retarget，没有丢失最终距离；
- 应用遥测 peak managed heap 约 5.25–6.21MB。

### P99 失败解释边界

两个失败场景的正 overrun 集中在每个测试方法的第一次冷迭代：

- 200ms：三次迭代 P99 约为 16.03ms、-11.09ms、-1.98ms；
- 20ms：三次迭代 P99 约为 16.55ms、-11.47ms、-12.01ms。

后两次稳定迭代明显通过，但正式聚合指标包含第一次，因此报告仍判定失败。热服务检查为 status 0，不能把异常简单归因为热降频。下一轮应使用 Perfetto 对比 `c92534c`，定位冷迭代中的主线程/渲染线程成本；在证据前不调整门禁，也不通过删除第一次迭代制造通过结果。

## Pixel 3a integrated 回归

配置：`DrawPhaseTextRevealBackend`、JetBrains parser、Adaptive 16/32ms presentation cadence、自动跟随开启，每场景 3 次。这里用 parser、diff 与 source-to-render 遥测判断本轮新增的非 DrawPhase 开销；综合帧指标同时包含既有 DrawPhase 绘制成本，不作为本轮动效调度的独立归因结论。

| 场景 | parse＋transform P95 | source-to-render P95 | Overrun P95 / P99 | 等待请求 | 最终长度 | Reveal / Follow 收敛 |
|---|---:|---:|---:|---:|---:|---:|
| 1K single / chunk1 / 8ms | 1.74–1.81ms | 43.06–45.76ms | 2.20 / 15.95ms | ≤1 | 1000/1000 | 471–520ms / 0ms |
| 10K multi / chunk16 / 16ms | 1.74–1.80ms | 43.93–51.67ms | 18.12 / 20.01ms | ≤1 | 10000/10000 | 449–473ms / 103–122ms |

对比 `c92534c` 排版后基线：

- 1K parse 基线为 1.64–1.90ms，source-to-render 为 42.31–44.75ms；本轮最差上界分别没有超过既有 parse 上界，展示上界约增加 2.3%；
- 10K parse 基线为 1.92–2.02ms，source-to-render 为 50.02–51.47ms；本轮 parse 更低，展示最差上界约增加 0.4%；
- 两组非 DrawPhase 开销均通过“不退化超过 10%”门禁；`maximumWaitingRequests = 1`、最终字符零丢失、解析失败为 0；
- Ledger 中每个追加范围仍是固定 500ms 绝对时间线，不存在随总字符数增长的串行尾债。设备侧完成观测以帧/轮询采样，1K 有一次记录为 520ms；这不代表输入或文档发布被阻塞，但严格的“观测值 ≤500ms”仍需在后续用可控帧时间戳单独量测；
- integrated 的正向 frame overrun 与当前默认 DrawPhase 的已知范围绘制压力一致，尤其 10K 多 Block 场景明显；本阶段不把它伪装为通过，也不以打字机队列或降低上游速度规避。

## 尚未关闭的门禁

1. Pixel 3a 200ms 与 20ms 聚合 motion-only P99 ≤4ms；
2. 以可控帧时间戳确认 Complete 后 500ms 名义尾债边界，排除设备轮询采样误差；
3. 120Hz P95/P99 与 40/80/120/160ms 轨迹；
4. API 26 的 StructureSettle、高亮交叉淡化与 Reduce Motion 定向复核；
5. 大代码块双层高亮的峰值内存和帧耗时。

## Gate 判定

| 门禁 | 结果 |
|---|---|
| 禁止打字机与动画展示积压 | 通过 |
| BlockEnter / TextAppend 连续性 | 通过 |
| Adaptive 5 批上限与 80ms 连续结清 | 通过 |
| StructureSettle 条件与 draw-only 时间线 | 通过 |
| 高亮 latest-wins 与 120ms 交叉淡化 | 通过 |
| 系统缩放与 Reduce Motion | JVM/Pixel 功能通过 |
| 双 Slot 无空白、单一语义与生命周期回收 | Pixel 定向通过 |
| Pixel 3a motion-only P95 | 通过 |
| Pixel 3a motion-only P99 | **部分失败** |
| 1K/10K integrated 非 DrawPhase 回归 | 通过 |
| Complete 后设备观测尾债 ≤500ms | **待精确量测（单次观测 520ms）** |
| 120Hz | 待验证 |

当前实现可保留并提交，但阶段必须保持 `Verification`。不得把后两次稳定迭代替代正式聚合结果，也不得因 P99 未关闭而退回打字机效果、降低上游输入速度或串行动画。

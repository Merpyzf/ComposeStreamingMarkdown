# 自适应渐显与长文本性能收敛报告

- Status：Verification / Gate Failed
- Date：2026-08-29
- Mode：Local-first
- Branch：`feature/adaptive-reveal-performance`
- Baseline：`a2c4fd9`
- Core implementation：`555184b`
- Compose implementation：`f167623`
- Performance harness：`c5e2ed2`
- ADR：[`0005-adaptive-reveal-performance.md`](../decisions/0005-adaptive-reveal-performance.md)

## 结论

本阶段完成了无损输入缓冲、自适应呈现节拍、显式文本变化协议、按 Block 单向渐显分级、DynamicLayout 可见行 Span 管理以及 Observer-off 正式性能路径。

结果并非“全面通过”：

1. 1K 严格帧门禁通过；
2. 10K 的 P99、响应和最终收敛通过，但 overrun P95 为 `+1.08ms`，严格门禁失败；
3. 50K 无崩溃、ANR、OOM 或丢字，source-to-render、最大帧间隔和渐显收敛通过；但滚动收敛和 RSS 增幅失败；
4. Pixel 3a 功能/视觉测试 26/26 通过；API 26 为 25/26，追加后 100ms 的边缘差达到 `14/255`，超过允许的 `4/255`；
5. Adaptive DynamicLayout 不得成为默认，`DrawPhaseTextRevealBackend` 保持当前默认视觉 reference；
6. 120Hz 未验证，不能宣称最终生产性能验收完成。

实现和证据保留在本地分支，未推送 GitHub。由于门禁失败，本轮不把新的“已验证默认能力”写入 AGENTS。

## 锁定契约

以下能力没有因性能优化而改变：

- 最终文字、Unicode、emoji、组合字符、CJK、RTL/Bidi；
- 字形边界、文本尺寸、换行和最终帧；
- 完整最终文本从首帧进入 Compose 语义树且不重复；
- 严格追加、Replace、Complete、Cancel、Reset 的确定行为；
- 用户滚动接管、暂停阅读和恢复跟随的状态语义；
- Swift 500ms easing；FullFidelity 的逐词分组与不足 100ms 启动窗口；
- 不按软换行拆分，不在流式过程中切换后端；
- 不根据实时掉帧升降质量。

允许的视觉妥协仅限 Adaptive/Lightweight 中未来后缀的分组粒度，以及 API 26 中间 alpha 帧预先声明的 `4/255` 边缘差；最终帧不允许差异。

## 实现摘要

### 无损输入与呈现调度

- `CanonicalSourceBuffer` 以 `StringBuilder` 持有规范源文本；Append 只写后缀。
- 调度通道只传 `ParseSignal`，开始解析时才创建不可变 source 快照。
- `StreamingInputState` 只携带 sessionId、revision、sourceLength 和 phase；transport 更新不再向渲染树发布完整 source。
- `MarkdownDocumentState` 只发布可渲染文档或终止/失败结果。
- parser、diff 和 MotionPlanner 在后台 dispatcher 执行；锁内只捕获前一文档、校验 revision 和发布结果。
- 一个解析运行、最多一个最新请求等待；Complete、Cancel、Reset 绕过节拍。
- 默认 Adaptive cadence：`<10K → 16ms`，`≥10K → 32ms`；`Fixed` 可显式覆盖。

核心测试中连续 1000 次 Append 在调度前只更新 inputState，不发布 render source；调度后只生成一次快照并发布完整 1000 字符。真机 integrated 数据中，1K 的 1001 次输入生成 519–524 个快照，50K 的 1043 次输入生成 546–570 个快照，字符均完整。

### 确定性渐显分级

`RevealPerformancePolicy` 提供：

| 模式 | 行为 |
|---|---|
| FullFidelity | 始终保留 Swift 逐词分组与启动窗口，不设范围上限 |
| Adaptive | 默认；按 32 range、10K、30K 阈值单向降级 |
| Lightweight | 从首个追加 revision 起将完整后缀作为一个范围 |

Adaptive 每个 Block 的状态为 Full → Batched → Extreme：

- 预计活跃范围超过 32 或 Block 达到 10K：未来 revision 使用一个完整后缀范围，最多 16 个批次；
- Block 达到 30K：最多 8 个批次；
- 超出上限时结清最旧批次；
- 已有 FullFidelity 动画自然结束，不在首次降级时突然变亮；
- 关闭动画、Reduce Motion 或结清当前动画不会恢复质量；只有 Block 移除/替换或 Reset 才清除降级状态。

单测覆盖 32/33、9999/10000、30000、16/8 批次上限、FullFidelity 无限范围、Lightweight 首批后缀以及 settle 后仍保持单向降级。

### 显式后端更新协议

`TextRevealBackend.Render` 改为接收 `TextRenderInput`：

- Initial；
- Append(range)；
- Replace；
- Unchanged。

DynamicLayout 和 TextView 不再执行 `startsWith()` 全文扫描。`MarkdownDocumentView` 根据 `DocumentDiff` 为稳定 Block 生成显式更新类型，第三方平台后端不参与 Markdown 语义判断。

### DynamicLayout 长文本路径

- EXACT 宽度直接使用约束，跳过 `Layout.getDesiredWidth()` 全文扫描；
- Append(range) 直接编辑现有 `SpannableStringBuilder`；
- 非追加、宽度、字体、密度、方向或样式变化才完整重建；
- Canvas clip 映射为可见行 offset，离屏范围不安装 Reveal Span；Ledger 绝对时间继续推进，重入不重播；
- 每个 Block 复用活跃 Span 列表和 visitor，动画帧不创建 List、Range 或 HashSet，也不扫描全局 Ledger；
- Span 结构只随 revision、质量或可见行变化，alpha 帧只修改现有 Span 的透明度；
- 基础已验证 TextStyle 可由 `AdaptiveTextRevealBackend` 固定选择 DynamicLayout，未支持样式固定回退 Compose reference；
- 该选择器仍是显式候选，默认后端未改变。

## 环境与方法

| 项目 | 配置 |
|---|---|
| 主设备 | Google Pixel 3a (`sargo`)，Android 12 / API 32，60Hz |
| 兼容设备 | API 26 arm64 Google APIs 模拟器 |
| 构建 | 非 debuggable `benchmark`，`CompilationMode.Full()` |
| 正式性能路径 | Observer off；每场景 3 次 |
| 诊断路径 | Observer on，独立采集 source/parse/diff/layout/reflow/draw/span/geometry |
| 1K/10K 门禁 | overrun P95 ≤ 0ms、P99 ≤ 4ms；source-to-render P95 ≤ 100ms |
| 50K 门禁 | 无崩溃/ANR/OOM/丢字；最大帧间隔 ≤ 250ms；source-to-render P95 ≤ 100ms；最终渐显和滚动 ≤ 550ms |
| 内存 | heap/RSS 不高于旧同场景 15%；Reset 后额外持有 ≤ 5MB |
| API 26 视觉 | 中间帧最大 `4/255`，字形边界不变；最终帧零差异 |

Observer-off 会关闭 `StreamingSessionDiagnostics` 和 `TextRenderObserver`。它仍保留低成本正确性、source-to-render、队列、最终状态、frame interval 和 FollowTelemetry。完整渲染计数必须从配对的 Observer-on 运行读取，不能把 off 路径中的零值解释为“没有绘制”。

## Pixel 3a 正式性能结果

### Observer-off 门禁矩阵

| 场景 | CPU P50/P95/P99 (ms) | Overrun P50/P95/P99 (ms) | source-to-render P95 最差 | 最大帧间隔 | 最终收敛最差 | 结论 |
|---|---:|---:|---:|---:|---:|---|
| 1K single，chunk1 / 8ms | 7.92 / 17.10 / 18.88 | -10.87 / **-0.97** / **0.60** | 52.58ms | 16.81ms | 494ms | 通过 |
| 10K multi，chunk16 / 16ms | 14.83 / 18.85 / 20.56 | -1.67 / **1.08** / **2.26** | 59.58ms | 16.81ms | 474ms | P95 失败 |
| 50K single，chunk48 / 8ms | 17.31 / 40.69 / 43.55 | 2.00 / 52.14 / 58.78 | 74.97ms | **50.29ms** | >2000ms | 稳定性部分通过，滚动失败 |

50K 的 frame P95/P99 只记录，不作为本轮通过条件；最大 CPU frame 为 59.39ms，采样到的最大 vsync 间隔为 50.29ms，均未接近 250ms 稳定性上限。

### 1K

- 三轮 source-to-render P95：`52.58 / 29.44 / 34.78ms`；
- sourceSnapshots：`524 / 524 / 519`，输入请求均为 1001；
- received/final sourceLength：每轮 `1000/1000`；
- 最终渐显：`477 / 475 / 494ms`；最终距底均为 0；
- heap/RSS anon 中位峰值：`19,072 / 48,736KB`。

严格 P95、P99、响应、队列、字符和最终收敛全部通过。

### 10K

- 三轮 source-to-render P95：`59.58 / 33.59 / 32.65ms`；
- sourceSnapshots：`619 / 621 / 617`，输入请求均为 626；
- received/final sourceLength：每轮 `10000/10000`；
- 最终渐显：`474 / 466 / 470ms`；最终跟随约 `134–136ms`，最终距底均为 0；
- heap/RSS anon 中位峰值：`48,036 / 78,388KB`。

P99、响应、队列、字符和最终收敛通过，但 P95 overrun 为 `+1.08ms`。门禁使用 `≤` 而非近似值，因此结论为失败。

### 50K

- 三轮 source-to-render P95：`73.14 / 74.78 / 74.97ms`；
- sourceSnapshots：`546 / 570 / 567`，输入请求均为 1043；
- received/final sourceLength：每轮 `50000/50000`；
- 最大等待解析请求为 1；无失败解析、崩溃、ANR、OOM 或丢字；
- 渐显收敛：`466 / 460 / 467ms`，通过 550ms；
- 跟随收敛：第一轮 2 秒后仍差 273px，第二/三轮为 `1537/1387ms`，失败；
- 最大帧间隔：`50.23 / 50.23 / 50.29ms`，通过 250ms；
- heap/RSS anon 中位峰值：`53,493 / 103,520KB`。

旧 DynamicLayout 50K 基线为 heap/RSS `58,046 / 89,132KB`。新 heap 约下降 7.8%，但 RSS 增加约 16.1%，超过 15% 门禁。三轮 RSS 变异较小（约 102,984–104,620KB），不能按单次噪声忽略。

50K 的失败与视觉降级无关：Reveal 在 467ms 内结束，主要未收敛项是持续高度增长后残留的滚动距离。既有 FollowController 受 2 viewport/s 和 12 viewport/s² 限制，本轮按锁定范围未修改其产品语义。

## Observer 开销

配对的完整遥测路径在 10K 的 CPU P95/P99 约为 `20.1/23.4ms`，Observer-off 最终值为 `18.85/20.56ms`，分别约增加 6.6% 和 13.8%；overrun P95/P99 从 `1.08/2.26ms` 增至约 `2.1/4.7ms`。

因此超过 5% 阈值，正式帧结论使用 Observer-off。Observer-on 仅用于确认：

- 10K adaptive 降级后的最大活跃范围可暂时达到 48（32 个自然结束的旧 Full range + 16 个新 Batch）；
- DynamicLayout 每帧一次文本绘制；
- alpha 帧不增加 composition/layout；
- Span 结构计数不随纯 alpha 帧增长；
- 可见行和 revision 变化才增删 Span。

## 视觉、语义与兼容性

### Pixel 3a / API 32

最终代码全量 `:markdown-compose:connectedDebugAndroidTest` 为 26/26 通过。覆盖：

- FullFidelity 0/50/100/250/500/600ms；
- Batched 后缀共用 500ms Swift easing，旧前缀始终全亮；
- Latin、CJK、emoji、组合字符、RTL 和多行；
- 完整语义、严格 Append、Replace、宽度和样式失效；
- alpha 帧不增加 composition/layout，Span 结构不随帧增长；
- 离屏重入、Reduce Motion、Cancel、Reset 和 50K 释放后额外 managed heap ≤ 5MB。

### API 26

API 26 全量结果为 25/26。静态、布局、严格追加、最终帧和内存生命周期通过；唯一失败是 DynamicLayout 与 Compose reference 的中间 alpha 像素：

- 追加后 50ms：7 个边缘像素，最大 `4/255`，恰好在允许范围；
- 追加后 100ms：7 个边缘像素，最大 `14/255`，超过 `4/255`；
- 初始和最终帧：零差异。

差异仍位于字形抗锯齿边缘，没有非法 UTF-16 range、缺字、尺寸或换行变化，但预先声明的视觉门禁明确失败。

## motion-only 回归

FollowController 未被本阶段修改。20ms 高频 motion-only 确认复测为：

- CPU P50/P95/P99：`5.49/17.05/18.50ms`；
- overrun P50/P95/P99：`-13.08/-1.13/-0.07ms`；
- 相对 `9fe482b` CPU P95/P99 `16.8/17.8ms` 约增加 1.5%/3.9%，低于 10%。

此前一次同代码执行出现异常首轮，合并 P99 CPU/overrun 达 `31.85/15.10ms`；立即确认复测未复现。报告保留该事实，不把 motion-only 描述为性能提升，只判断没有稳定复现的控制器回归。50K integrated 的 final-follow 失败仍需单独解决。

## 验证汇总

- `:markdown-core:test`：通过；
- `:markdown-compose:testDebugUnitTest`：通过；
- `:app:testDebugUnitTest`：通过；
- `:app:lintDebug`、`:markdown-compose:lintDebug`：通过；
- Benchmark / Macrobenchmark Kotlin 编译：通过；
- Pixel 3a Compose 设备测试：26/26；
- API 26 Compose 设备测试：25/26，严格视觉门禁失败；
- Pixel 3a 1K/10K/50K Observer-off：每场景 3 次；
- Pixel 3a 20ms motion-only：确认复测 3 次；
- 120Hz：未执行。

## Gate 判定

| 门禁 | 结果 |
|---|---|
| 1K P95 ≤ 0、P99 ≤ 4 | 通过 |
| 10K P95 ≤ 0、P99 ≤ 4 | **P95 失败** |
| 1K/10K source-to-render P95 ≤ 100ms | 通过 |
| 50K 无崩溃/ANR/OOM/丢字 | 通过 |
| 50K source-to-render P95 ≤ 100ms | 通过 |
| 50K 最大帧间隔 ≤ 250ms | 通过 |
| 50K Reveal + Follow ≤ 550ms | **Follow 失败** |
| heap/RSS 增幅 ≤ 15% | **50K RSS 失败** |
| Reset 额外持有 ≤ 5MB | 通过 |
| API 26 中间帧 ≤ 4/255 | **失败** |
| motion-only 稳定回归 ≤ 10% | 确认复测通过，保留首次异常记录 |
| 120Hz 二级门禁 | 未验证 |

按照锁定规则，任一严格门禁失败都不得切换默认。阶段结论为 `Verification / Gate Failed`。

## 后续建议

1. 先用 10K Observer-off Trace 定位剩余约 1.08ms P95，区分 Compose 多 Block composition、DynamicLayout reflow 和几何/滚动联动；
2. 单独设计 50K final flush：明确 550ms 产品目标与 2 viewport/s 速度上限冲突时，是采用近尾预定位、终止态专用收敛还是调整门禁；不能静默放宽；
3. 复核 DynamicLayout/Compose 在 API 26 的 alpha 舍入和抗锯齿顺序，保持最终帧零差异；
4. 对 50K RSS 做 heap dump/graphics/native 分类，确认增加来自 DynamicLayout buffer、Glyph cache、Compose retained state 还是 benchmark 进程缓存；
5. 120Hz 设备就绪后补验，不在当前报告中推断；
6. Parser 选型继续保持独立阶段，不能把本轮候选写成已通过的生产后端。

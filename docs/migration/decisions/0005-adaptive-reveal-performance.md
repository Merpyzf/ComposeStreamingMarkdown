# ADR 0005：采用确定性自适应渐显，默认后端暂不切换

- Status：Accepted（接受核心接口与自适应策略；拒绝当前候选成为默认）
- Date：2026-08-29
- Supersedes：替代 [`0002-streaming-cadence-and-textview-fallback.md`](0002-streaming-cadence-and-textview-fallback.md) 中固定 16ms 默认呈现节拍；不替代其 TextView 兜底结论
- Extends：延续 [`0004-exact-long-text-rendering-backend.md`](0004-exact-long-text-rendering-backend.md) 的候选后端与视觉门禁
- Evidence：[`core-adaptive-reveal-performance.md`](../reports/core-adaptive-reveal-performance.md)

## 背景

上一阶段证明 DynamicLayout 可以对严格前缀追加执行增量 reflow，并把动画帧收敛为一次文本绘制，但 1K/10K/50K integrated 场景、API 26 中间帧和长回答内存仍未全部过门禁。

本阶段允许有计划地降低超长 Block 的中间渐显粒度，但不允许改变最终文字、排版、Unicode/Bidi、语义、滚动所有权和终止状态正确性。降级必须由确定性阈值决定，不能依据实时掉帧来回切换，也不能在流式过程中更换渲染后端。

## 决策

1. `StreamingMarkdownSession` 使用内部 `CanonicalSourceBuffer` 无损累积输入。Append 只写后缀，调度信号只携带 revision、长度和终止信息；真正开始解析时才生成不可变 source 快照。
2. 新增不携带全文的 `StreamingInputState`。它发布已接收 revision、sourceLength 和会话阶段；`MarkdownDocumentState` 只发布可渲染文档或终止/失败结果，传输更新不再直接重组渲染树。
3. 默认呈现节拍改为 `StreamingPresentationCadencePolicy.Adaptive`：sourceLength 小于 10K 时为 16ms，达到 10K 后为 32ms。`Fixed` 保留给宿主；Complete、Cancel、Reset 绕过节拍。
4. `TextRevealBackend.Render` 接收 `TextRenderInput`，显式区分 Initial、Append(range)、Replace 和 Unchanged。平台后端不得重新扫描完整字符串判断严格前缀。
5. `MarkdownMotionSpec` 增加 `RevealPerformancePolicy`：
   - `FullFidelity` 始终保留 Swift 逐词分组和不足 100ms 的启动窗口；
   - `Adaptive` 为库默认；
   - `Lightweight` 从首个追加 revision 起按整批后缀渐显。
6. Adaptive 的 Block 质量只允许单向变化：Full → Batched → Extreme。达到 10K 或预计活跃逐词范围超过 32 后，未来 revision 使用单个后缀范围，最多保留 16 批；达到 30K 后最多保留 8 批。已有 Full 动画自然结束，超限只结清最旧批次。
7. Block 的降级等级保存在 `RevealLedger`，直到 Block 被移除/替换或 Reset。关闭动画、Cancel 或 Reduce Motion 只结清当前动画，不允许同一 Block 随后恢复更高质量。
8. DynamicLayout 固定宽度路径不扫描 desired width；严格追加使用显式 range；可见行之外不安装 Reveal Span；动画帧只更新现有 Span alpha。Span 结构只随 revision、质量模式或可见行变化。
9. `AdaptiveTextRevealBackend` 作为显式候选选择器：已验证的基础普通文本固定使用 DynamicLayout，未支持样式从 Block 首次渲染起固定使用 Compose reference。一次流式生命周期内不得切换。
10. 正式帧门禁使用关闭 Observer 的生产路径；完整 Observer 路径仅采集诊断证据。若观测开销超过 5%，不得用开启 Observer 的数据代表产品路径。
11. `StreamingMarkdownDocument` 的默认后端继续为 `DrawPhaseTextRevealBackend`。Adaptive DynamicLayout 只有在 1K/10K、50K、API 26 和内存门禁全部通过后才允许成为默认。

## 选择依据

### 已成立的能力

- 大量 Append 不再逐次复制或发布完整 source；1K chunk1 场景约 1001 次输入只生成约 519–524 个解析快照。
- Complete/Cancel 强制发布最终 source，50K 三轮 received/final sourceLength 均为 50,000，最大等待请求保持 1。
- 1K Observer-off 门禁通过：overrun P95/P99 为 `-0.97/0.60ms`，source-to-render P95 最差 `52.58ms`。
- Pixel 3a 设备测试 26/26 通过，包含 FullFidelity 时间点、批次渐显、语义、离屏、Reduce Motion、Reset 和 Span 结构稳定性。
- 50K 最大采样帧间隔约 `50.29ms`，没有崩溃、ANR、OOM 或丢字。

### 默认切换被否决的原因

- 10K Observer-off overrun P95 为 `+1.08ms`，超过必须不大于 0ms 的严格门禁；
- API 26 在追加后 100ms 的 7 个字形边缘像素最大相差 `14/255`，超过允许的 `4/255`；
- 50K 最终跟随收敛为 `>2000/1537/1387ms`，超过 550ms；
- 50K RSS anon 中位峰值约 103,520KB，相比旧 DynamicLayout 基线 89,132KB 增加约 16.1%，超过 15% 内存门禁；
- 120Hz 真机仍未验证。

任一否决条件成立都足以阻止默认切换，本阶段不继续降低视觉标准。

## 后果

### 正向

- 输入接受状态与可渲染文档状态分离，后续接入真实 parser 时可以合并过期 presentation 而不丢字符。
- 动效质量降级是可测试、可复现、按 Block 单向的产品策略，不依赖设备瞬时性能。
- Parser/diff 产出的显式变化类型直接进入后端，消除平台层全文前缀扫描。
- DynamicLayout 每帧分配和全局 Ledger 扫描已收敛，可见区域之外不会安装无效 Span。
- 默认视觉 reference 未被未通过兼容性和性能门禁的候选替换。

### 成本与限制

- 10K 仍差约 1.08ms 的 P95 overrun，严格门禁没有完成。
- 50K 渐显本身能在约 467ms 内结束，但 2 viewport/s 的既有滚动速度限制无法在 550ms 内清空长尾距离；下一轮需要单独决策产品收敛语义，不能在本轮偷改 FollowController。
- API 26 的 alpha span 与 Compose 路径裁剪在中间帧抗锯齿顺序上仍不同。
- Observer-off 基准无法同时提供每 Block 诊断计数，必须与独立完整遥测运行配对解释。
- Adaptive selector 仍是显式候选，不是默认公共行为。

## 被否决方案

- 根据实时 frame overrun 动态升降质量：不可复现且可能振荡；
- 超过 30K 后完全关闭渐显：超过本阶段允许的视觉妥协；
- 按软换行拆分段落：可能改变塑形、Bidi、换行和语义；
- 通过降低 transport 输入频率制造性能改善：会掩盖真实调度成本；
- 因 Pixel 3a 通过而忽略 API 26：违反 `minSdk = 26`；
- 因 50K 最终接近底部而放宽 550ms：会把未通过写成通过。

## 后续条件

默认切换需要新的证据同时满足：

- Pixel 3a 1K/10K Observer-off P95 ≤ 0ms、P99 ≤ 4ms；
- API 26 中间帧最大差 ≤ `4/255`，最终帧零差异；
- 50K 最大帧间隔 ≤ 250ms、source-to-render P95 ≤ 100ms、最终渐显和滚动 ≤ 550ms；
- heap/RSS 增幅不超过旧基线 15%，Reset 后额外持有 ≤ 5MB；
- 120Hz 真机 P95 无正向 overrun、P99 ≤ 2ms；
- 未支持样式和 Inline 能力保持显式边界。

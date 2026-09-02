# ADR 0018：动效发布验收与帧稳定性

- Status：Accepted（120Hz 二级门禁已验证失败，视觉规范继续冻结）
- Date：2026-08-31
- Extends：[`0008-swift-motion-visual-alignment.md`](0008-swift-motion-visual-alignment.md)
- Evidence：[`motion-release-acceptance-and-frame-stability.md`](../reports/motion-release-acceptance-and-frame-stability.md)、[`120hz-secondary-gate.md`](../reports/120hz-secondary-gate.md)

## 背景

Swift 对齐阶段已经固定 500ms Block 入场、500ms 后缀渐显、不足 100ms 的分组启动窗口和 160ms 自动跟随，但 Pixel 3a 的 200ms／20ms motion-only 聚合 P99 曾出现约 15ms 正 overrun。设备侧 Complete 还曾以轮询观测到 520ms，无法区分真实动画尾债和采样误差。

同时，历史 Benchmark 把 `draw-phase` 指向 ExactMask 候选，把真实 `DrawPhaseTextRevealBackend` 命名为 legacy，导致“默认后端”数据口径与产品实际配置不一致。发布前必须先修正归因和命名，再决定是否替换绘制实现。

## 决策

1. 冻结现有视觉契约。本阶段不修改 easing、500ms 时长、100ms 启动窗口、160ms Follow、输入频率或 16/32ms presentation cadence，也不引入打字机和展示队列。
2. motion-only 与 text-rendering Benchmark 的启动控件不使用 Material ripple／shader。页面冷启动由独立 `StartupTimingMetric` 记录，稳态测试不得把入口控件的首次着色成本归因给 Follow 或 Reveal。
3. Benchmark 后端使用无歧义名称：`draw-phase-reference`、`draw-phase-recorded`、`draw-phase-exact-mask`。无显式配置时必须选择产品实际默认的 reference DrawPhase；旧 wire name 只用于本地历史回放兼容。
4. Reveal 帧时间使用 Compose 提供的 vsync 时间戳，不在 frame callback 之后再次采样系统时钟。`RevealLedger` 提供只读 `remainingVisualTailMillis`，用于直接检查绝对截止时间；该诊断不得阻塞 Complete 或文档发布。
5. 每个 Reveal range 的时间固定为 500ms。FullFidelity 的 revision 总包络因不足 100ms 的 stagger 允许小于 600ms；它是并行时间线，不是串行尾债。
6. `RecordedDrawPhaseTextRevealBackend` 作为显式实验候选保留。它复用每个布局的文字 display list，稳定区域走原生 `BasicText` display list，动画范围按原 Path 和真实 alpha 回放；含 inline object 时回退 reference。
7. Recorded 候选不成为默认。虽然 Pixel 3a/API 26 六个 Swift 时间点像素完全一致，且 10K draw-only CPU 明显下降，但 10K integrated P99 更差、RSS 明显增加，不能用隔离场景收益覆盖综合链路退化。
8. ExactMask 候选继续因中间帧预乘 alpha 像素差异被否决。默认后端仍为 `DrawPhaseTextRevealBackend`。
9. Pixel 3a motion-only 60Hz 门禁可以关闭；OPPO Find X8s 的 120Hz 视觉轨迹通过，但 Motion 帧门禁与 Library integrated 门禁失败。不得把 parser/layout/DrawPhase 综合帧债重新归因给 FollowController，也不得通过修改视觉参数制造通过结果。

## 后果

### 正向

- motion-only P99 不再被测试控件冷初始化污染；
- Complete 尾债以绝对时间线量测，不依赖 16ms 轮询猜测；
- Benchmark 的“默认 DrawPhase”与产品真实配置一致；
- 记录型候选获得 Pixel/API 26 像素证据，但不会在综合收益不足时冒险默认化；
- 后续 120Hz 和长文本优化可以复用同一组可归因指标。

### 成本与限制

- 当前 reference DrawPhase 在 1K chunk1/8ms 和 10K multi-block/chunk16/16ms 综合场景仍有正 overrun；
- FullFidelity 每次 revision 的最晚 range 可在第 599ms 前完成，不能把“单 range 500ms”错误解释为“整个 revision 必须 500ms 内结束”；
- Recorded 候选增加一个需要维护的实验路径，但不得出现在默认配置和对外能力承诺中；
- 120Hz 真机已经确认视觉轨迹一致，但默认 DrawPhase 与 integrated 无法满足 8.33ms 帧预算；发布状态继续保持 Verification。

## 被否决方案

- 删除首轮样本制造 P99 通过：首轮必须保留；正确做法是把冷启动与稳态工作拆成两个测试。
- 为降低 overrun 调慢上游输入、增加动画队列或降低 presentation 频率：会损害内容即时性并改变已锁定产品体验。
- 直接把 Recorded 候选设为默认：综合 P99 与 RSS 没有通过门禁。
- 采用 ExactMask：中间帧像素与视觉 reference 不一致。
- 因 integrated 掉帧修改 Follow 曲线：motion-only 已证明 Follow 在 20ms 高频下通过，归因不成立。

## 验证

Pixel 3a 60Hz、API 26、Complete 绝对尾债、DrawPhase 对照和候选否决数据见 [`motion-release-acceptance-and-frame-stability.md`](../reports/motion-release-acceptance-and-frame-stability.md)。OPPO Find X8s 120Hz 轨迹、帧失败和 ColorOS 测试限制见 [`120hz-secondary-gate.md`](../reports/120hz-secondary-gate.md)。

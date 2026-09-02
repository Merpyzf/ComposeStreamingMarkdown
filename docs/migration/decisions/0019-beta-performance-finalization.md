# ADR 0019：Motion/Table 正式门禁与独立默认化

- Status：Proposed / Verification（不构成 Limited Beta Go）
- Date：2026-09-01
- Baseline：`198cd5943b172deaf7e17733344432b5faa82b76`
- Evidence：[`beta-performance-finalization.md`](../reports/beta-performance-finalization.md)

## 背景

既有正式结论仍是 [`120hz-secondary-gate.md`](../reports/120hz-secondary-gate.md)
记录的 **120Hz Gate Failed**。本地曾生成过一版 Beta ADR/报告，但它使用了不完整的
FrameTimeline、旧表格策略与后来撤销的 presentation 抑制，不能升级为发布结论。

本阶段只允许无视觉损失的两条独立候选：普通文本的 Active-band Recorded，以及 500-cell
表格的 VisibleRows。500ms 文本渐显、100ms 分组、Swift easing、160ms Follow、最终布局
先行、输入与 presentation cadence 均保持不变。

## 决策

1. `MarkdownDocumentIndex` 保持 core internal；Compose 使用独立 internal
   `MarkdownPresentationIndex`。以 Kotlin 2.2 内置 ABI validation 固定 `:markdown-core`
   公共 ABI，`checkKotlinAbi` 不允许新增签名。
2. Motion Reference v2 是 Android 唯一候选视觉参考。原始 ARGB 任意不等均失败，不再接受
   `1/255` 容差。API 26、API 32 与 OPPO 均保存规定时间点、APK 和完整 dirty source identity。
3. Recorded 与 VisibleRows 按 `sessionId` 冻结；运行中的 session 不迁移。默认仍分别是
   `DrawPhaseTextRevealBackend` 与 `AllRows`。
4. 文本与表格独立执行 fixed60 两批各五轮 AB/BA。某条线只有在正确性、零像素、帧、延迟、
   Follow、内存和专属诊断全部通过后，才可成为 Limited Beta 默认；默认切换后必须重跑同一矩阵。
5. OPPO fixed120 只有在 AndroMeld Mirror 停止、用户正常完成安装深度扫描后才执行。环境不合格
   可保留证据并转用可锁定 120Hz 的 AOSP 类设备；OPPO 的有效性能失败不得换机规避。
6. 表格只承诺完整 `CollectionInfo` 及已物化 Cell 的 `CollectionItemInfo` 与 row-major traversal。
   未物化 Cell 滚动进入窗口后才进入语义树；不新增虚拟语义，也不因 TalkBack 回退 AllRows。
7. Reference DrawPhase 与 AllRows 至少保留一个完整发布周期，并允许两条线独立回滚。

## 当前实现与门禁结果

- Motion Runtime、Adaptive Hermite 接管、Code/Image/Math/Highlight 定向收敛已实现并有可控时钟测试；
- Recorded active-band、1×1 display-list 清理、严格 mismatch fallback 与诊断计数已实现；
- VisibleRows、精确行 offset、视口预取、锚点退化、完整表格高度与表格遥测已实现；
- 正式 runner 会拒绝 automatic、虚拟显示、刷新率切换、缺失目标进程 actual/expected
  FrameTimeline、缺失 raw `frameOverrunMs`、source identity 变化及不完整轮次；
- callback cadence 只保留为诊断字段，不参与通过判断；短/空闲场景由 requested/active refresh 与
  exact FrameTimeline 裁决；
- Pixel 3a fixed60 的 Recorded 在 1K/10K integrated 路径均出现有效退化；VisibleRows 虽显著改善
  横向滚动，但首次呈现超过 250ms、overrun P95 仍为正，且新列 layout 超过物化窗口；
- 两条线均已按 fail-closed 规则停止默认化。默认仍为 DrawPhase / AllRows，也没有执行默认路径复跑；
- 本 ADR 未获得 fixed60/fixed120 通过证据，因此不得据此发布 Limited Beta 或 Stable-ready。

## 放行门禁

- fixed60：`frameOverrunMs P95 <= 0ms`、`P99 <= 4ms`；
- fixed120：`frameOverrunMs P95 <= 0ms`、`P99 <= 2ms`；
- 每轮 source-to-render P95 <=100ms、waiting <=1、零丢字、零失败、Complete 不等待动画、
  Follow 最终距底 <=1dp；
- Recorded：10K draw-only CPU P95 至少改善 20%、P99 不退化；1K/10K integrated P95/P99
  都严格优于 Reference；每 layout 非空录制 <=1，alpha-only composition/layout/record=0；
- VisibleRows：首次 P95 <=250ms 且相对 AllRows 不退化超过 10%；滚动必须覆盖首末列和顶部、
  中部、底部；新列 Cell layout 不超过实际 materialized row window；
- 每批五轮 Max heap/RSS P95 不超过 Reference 5%；20 次 Reset、离屏回入和完整滚动后的
  Last retained memory 增量 <=5MiB；
- 任一像素差、空白帧、stale layer、环境资格缺失、P99 或内存退化，只否决对应线路。

## 后果

本轮发布状态为 **120Hz Gate Failed / Limited Beta NO-GO**。两个候选实现与 Reference 均保留，
但只有修复各自失败项并从新 source identity 重跑 fixed60 后才可重新提名默认。即使 Motion/Table
以后达到 Stable-ready，50K parser 与 stability corpus 等独立债务仍需另外关闭，不能据此宣称
整个库 Stable。

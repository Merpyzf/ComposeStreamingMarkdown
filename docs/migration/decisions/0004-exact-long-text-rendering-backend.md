# ADR 0004：精确长文本渲染后端保持显式候选

- Status：Accepted（接受“不切换默认后端”的决策；性能 Gate 仍未通过）
- Date：2026-08-28
- Supersedes：补充 [`0002-streaming-cadence-and-textview-fallback.md`](0002-streaming-cadence-and-textview-fallback.md)，不替代其流式节拍决策
- Evidence：[`core-long-text-rendering-performance.md`](../reports/core-long-text-rendering-performance.md)

## 背景

既有纯 Compose draw-phase 后端具有正确的 Swift 渐显视觉和完整语义，但每个活跃 RevealRange 都会裁剪并重绘整份文本，单帧昂贵绘制约为 `N + 1`。TextView alpha-span 将绘制降为一次，却没有解决单个 50K 长段落持续追加的累计布局、高度变化和滚动联动成本。

本阶段在禁止 alpha 分档、软换行分片、降低更新频率和流中自动切换后端的前提下，评估：

1. 精确 `DstIn` draw-phase 合成；
2. `SpannableStringBuilder + DynamicLayout + non-metric alpha span` 增量后端。

默认后端只能在排版、语义、所有 Swift 时间点视觉一致和 60Hz 性能门禁同时通过后切换。

## 决策

1. `DrawPhaseTextRevealBackend` 继续作为当前默认与 test-only 视觉 reference。保留其已知性能失败事实，不把“继续默认”写成生产性能通过。
2. `ExactMaskDrawPhaseTextRevealBackend` 保留为显式候选。它缓存 Path/联合 Path/边界，稳定区绘制一次，活跃区按不超过 2048px 高 tile 绘制文本，再以每个范围真实 alpha 遮罩；不引入 alpha 档位或范围合并。
3. `AndroidDynamicLayoutTextRevealBackend` 保留为显式候选。严格前缀编辑同一缓冲区；替换、缩短、宽度、字体度量或方向变化才完整重建；动画帧只更新 non-metric alpha span 并执行一次 Layout draw。
4. DynamicLayout 完整语义由 Compose 父节点暴露，平台 View 从无障碍树隐藏。RevealLedger 继续位于 View/Composable 生命周期之外，离屏重入不重播。
5. DynamicLayout 只接受已经通过 Compose-reference 像素测试的 TextStyle 子集。未验证样式必须明确失败，不做 best-effort 静默映射。
6. 不增加按文本长度自动切换规则。Exact Mask、DynamicLayout 与 TextView 都只能由显式配置选择；一次流式会话中不得自行切换。
7. DynamicLayout 的薄 `TextRevealBackend` 适配器与接口保持在同一源码文件。当前 Kotlin/Compose 增量编译对跨文件 Composable override 存在 Release ABI 不一致风险；平台 View 实现仍在独立文件中。
8. Parser、MotionIntent、RevealLedger、MarkdownMotionSpec 和 StreamingFollowController 公共边界不因候选后端改变。

## 选择依据

### Exact Mask 被否决为默认

- 10K draw-only 将最大昂贵文本绘制从 64 降为 2；
- Pixel 3a P95/P99 overrun 仍为 `33.8/45.8ms`；
- 中间 alpha 帧的抗锯齿边缘与 reference 最大相差约 `15/255`，超过 `1/255` 门禁。

### DynamicLayout 被否决为默认

- Pixel 3a / API 32 静态与 0/50/100/250/500/600ms 像素一致；
- 10K layout-only 完整重建仅 1 次，平台 layout 约 199 次，内存低于 legacy；
- 最终 layout-only P95 overrun 仍为正值 `1.0ms`；
- API 26 的 50ms 中间帧有 7 个边缘像素差异，最大 `4/255`；
- 50K integrated P95/P99 overrun 为 `48.9/56.3ms`，未达到 60Hz 门禁。

因此不存在满足预设选择规则的候选。

## 后果

### 正向

- 视觉标准没有为了阶段完成而降低；默认行为不会因设备、文本长度或流式时序产生不可解释切换。
- 两种候选形成可继续优化的真实实现和可重复基准，而不是一次性 PoC。
- source/parse/diff/measure/reflow/draw/mask/geometry 已可分项归因，后续方案可以与同一输入直接比较。
- DynamicLayout 证明了严格前缀增量缓冲、真实高度事件和一次文本 draw 的可行边界。

### 成本与限制

- 当前默认后端仍保留 `N + 1` 长文本性能问题；一期性能 Gate 没有完成。
- DynamicLayout 的样式子集暂时很窄，复杂 Inline、选择和自定义字体不能使用该候选。
- API 26 与 API 32 的抗锯齿路径不同，平台 View 不能仅凭高版本截图批准为统一后端。
- 120Hz 数据缺失，任何候选都不能标记最终视觉门禁完成。

## 被否决方案

- alpha 档位量化或合并不同透明度范围：改变 Swift 渐显时间函数；
- 按软换行拆分 BasicText：可能改变字形塑形、Bidi、换行、选择和语义；
- 降低 token/呈现频率：掩盖而非解决文本布局成本；
- 流式过程中按长度自动切换：会产生排版跳变、动画状态迁移和难以复现的设备差异；
- 因 API 32 像素一致而忽略 API 26：违反当前 `minSdk = 26` 契约；
- 用主观录屏观感覆盖量化失败：不符合视觉零妥协门禁。

## 后续条件

只有新的候选同时满足以下条件，才可以提出替换默认后端的 ADR：

- API 26 与 Pixel 3a 六个 Swift 时间点满足字形边界和 `1/255` 视觉门禁；
- Pixel 3a integrated 场景 P95 ≤ 0ms、P99 ≤ 4ms；
- 1K/10K/50K source-to-render、队列、字符完整性和内存门禁通过；
- 120Hz 真机 P95 无正向 overrun、P99 ≤ 2ms；
- 未支持 TextStyle、Inline、选择或语义能力有明确边界，不静默降级。

# 长文本精确渲染后端性能报告

- Status：Verification；视觉与性能门禁未全部通过
- Date：2026-08-28
- Mode：Local-first
- Branch：`feature/long-text-rendering-foundation`
- Baseline：`9fe482b`
- Implementation：`6a9246a`
- Tests：`f67d738`
- ADR：[`0004-exact-long-text-rendering-backend.md`](../decisions/0004-exact-long-text-rendering-backend.md)

## 结论

本阶段建立了可归因的 draw-only、layout-only 与 integrated Release-like 基准，并实现两种保持原始渐显语义的候选后端。结论为：

1. `ExactMaskDrawPhaseTextRevealBackend` 将昂贵文本绘制从 `N + 1` 降到稳定区一次、每个活跃 tile 一次，但 `DstIn` 合成顺序在中间 alpha 帧产生最高约 `15/255` 的边界像素差异，违反视觉零妥协门禁；其 Pixel 3a draw-only P95 overrun 仍为 `33.8ms`。
2. `AndroidDynamicLayoutTextRevealBackend` 在 Pixel 3a / API 32 的静态画面及 0/50/100/250/500/600ms 六个 Swift 时间点均与 Compose reference 像素一致，并将 10K layout-only 的平台 layout 从约 625 次降为 199 次；但 API 26 的 50ms 中间帧仍有 7 个字形边缘像素差异，最大 `4/255`，不能视为跨版本视觉一致。
3. DynamicLayout 的 1K/10K/50K integrated 场景均未通过 Pixel 3a 60Hz 帧门禁。50K 单长段落 P95/P99 overrun 为 `48.9/56.3ms`，且劣于既有 TextView 50K 基线。
4. source-to-render、latest-only 队列和最终字符正确性通过：已测 integrated 场景 P95 均不超过 100ms，最大待处理解析请求为 1，最终字符零丢失。
5. 两种候选都不能成为默认后端。`DrawPhaseTextRevealBackend` 继续作为已验证视觉 reference 和当前默认；Exact Mask、DynamicLayout、TextView 都只保留为显式候选/对照，不按长度自动切换。

阶段因此保持 `Verification / Gate Failed`。这不是以旧后端性能可接受为结论，而是拒绝用视觉退化换取默认后端切换。

## 固定约束

本轮未改变以下产品契约：

- Swift easing、500ms 渐显时长和不足 100ms 的分组启动窗口；
- 最终文本先完成排版、旧前缀始终完全可见；
- 不量化或合并不同 RevealRange 的 alpha；
- 不按软换行拆分多个文本布局；
- 不降低流式输入频率来掩盖布局问题；
- 不在一次流式会话中自动切换后端；
- 不修改 parser 选型、Markdown 领域模型或 FollowController 状态语义。

## 环境与门禁

| 项目 | 配置 |
|---|---|
| 主设备 | Google Pixel 3a (`sargo`)，Android 12 / API 32，60Hz |
| 兼容设备 | API 26 arm64 Google APIs 模拟器 |
| 构建 | 非 debuggable `benchmark`，`CompilationMode.Full()` |
| 指标 | `FrameTimingMetric`、`MemoryUsageMetric(Mode.Max)`、固定名 Trace、结构化渲染遥测 |
| 60Hz 门禁 | `frameOverrunMs P95 ≤ 0ms`、P99 ≤ 4ms |
| 响应门禁 | source-to-render P95 ≤ 100ms；等待解析请求 ≤ 1；最终字符零丢失 |
| 内存门禁 | 同场景 heap/RSS 不高于旧基线 15%；Reset 后额外持有 ≤ 5MB |
| 视觉门禁 | 字形边界不变；中间帧最多允许 `1/255` 预乘舍入；最终帧完全一致 |

Pixel 3a 安装了调试/root 工具，因此数据适合作为同机候选否决与回归证据，不是零售设备发布承诺。120Hz 真机仍未就绪。

## 可归因观测

新增固定名称 Trace：

- `CSM/SourceUpdate`
- `CSM/Parse`
- `CSM/Diff`
- `CSM/TextMeasure`
- `CSM/TextReflow`
- `CSM/TextDraw`
- `CSM/RevealMask`

结构化样本按 Block 记录 composition、layout、draw、完整重建、增量 reflow、高度变化、活跃范围、文本绘制、遮罩、离屏面积、行数和基线。Trace 名称不携带 BlockId，避免高基数。基准分为：

- draw-only：布局固定，只播放渐显；
- layout-only：关闭渐显和滚动，持续严格前缀追加；
- integrated：保留 source、parse、diff、Compose、文本渐显和自动跟随完整链路。

## Draw-only：10K 固定布局

场景固定为 10K 文本、尾部 1K 渐显、每 16 字符一个范围，共约 63 个活跃范围。

| 后端 | CPU P50 / P95 / P99 (ms) | Overrun P50 / P95 / P99 (ms) | 最大昂贵文本绘制 | 关键遥测 | 结论 |
|---|---:|---:|---:|---|---|
| Legacy Draw reference | 8.1 / 74.9 / 155.3 | -6.8 / 77.6 / 143.7 | 64 | `N + 1` 随范围增长 | 视觉 reference；性能失败 |
| Exact Mask Draw | 17.6 / 43.4 / 59.6 | 0.8 / 33.8 / 45.8 | 2 | 63 mask；最大离屏面积 1,359,774px | 绘制次数收敛；视觉与性能失败 |
| DynamicLayout | 17.2 / 46.4 / 58.8 | 0.0 / 32.8 / 45.9 | 1 | 35–36 个真实动画帧；63 range | 单次 layout draw；性能失败 |

Exact Mask 使用缓存后的范围 Path、联合 Path 和边界；稳定区域只绘制一次，活跃区域按最多 2048px 高 tile 绘制一次文本，再对每个真实 alpha 做 `DstIn`。范围数量只增加轻量 mask pass，动画帧不重建 Path 或文本布局。该目标已经实现，但合成次序与 reference 的“先乘 alpha、再路径裁剪”在抗锯齿边缘不完全交换，因此被视觉门禁否决。

## Layout-only：10K 严格前缀追加

场景为 10K 单段落、chunk 16、间隔 16ms、关闭渐显和滚动。

| 指标 | Legacy Draw reference | DynamicLayout 最终复跑 |
|---|---:|---:|
| CPU P50 / P95 / P99 | 12.2 / 17.6 / 20.6ms | 13.3 / 18.6 / 22.5ms |
| Overrun P50 / P95 / P99 | -3.7 / 0.1 / 2.7ms | -3.0 / 1.0 / 3.6ms |
| composition | 625 | 622–624 |
| 平台/Compose layout | 625 | 199 |
| draw | 625 | 622–624 |
| 完整布局重建 | 625 个最终文本布局 | 1 |
| 增量 reflow | 不适用 | 621–623 |
| 后端真实高度变化 | 未分离 | 198 |
| presentation 高度事件 | 每次更新 | 199（初始 1 + 真实变化 198） |
| source-to-render P95 | 20.49ms | 19.40–30.19ms |
| managed heap 中位峰值 | 53,567KB | 38,379KB |
| RSS anon 中位峰值 | 96,388KB | 82,136KB |

DynamicLayout 达成了“严格前缀编辑同一缓冲区、完整重建仅发生在初始/非追加失效、高度不变只重绘”的实现目标，且显著降低 layout 和内存。但最终复跑的 overrun P95 仍为正值 `1.0ms`，按预先锁定标准判定失败，不用此前偶发的负 P95 轮次覆盖最终结果。

## Integrated：流式、渐显与跟随

| 场景 | CPU P50 / P95 / P99 (ms) | Overrun P50 / P95 / P99 (ms) | source-to-render P95 | 关键遥测 | 结论 |
|---|---:|---:|---:|---|---|
| 1K 单 Block，chunk1 / 8ms | 15.9 / 18.9 / 20.6 | -1.5 / 0.9 / 2.7 | 40.23ms | layout 22；draw 578；等待请求 1 | P95 失败 |
| 10K 多 Block，chunk16 / 16ms | 15.3 / 20.5 / 22.9 | -1.5 / 2.3 / 4.2 | 46.02ms | 最大活跃范围 169；最终距底 0 | P95/P99 失败 |
| 50K 单 Block，chunk48 / 8ms，32ms parse gate | 19.3 / 52.8 / 59.1 | 19.1 / 48.9 / 56.3 | 93.85ms | full rebuild 1；incremental 421；等待请求 1 | 明显失败 |

50K DynamicLayout 的 heap/RSS 峰值约 58,046/89,132KB，相对既有 TextView 50K 基线 54,115/86,180KB，分别约增加 7.3%/3.4%，仍在 15% 内存门禁内；但帧表现劣于 TextView 的 P95/P99 overrun `34.86/44.05ms`，因此不能因内存合格而切换默认。

Reset 设备测试会先预热，再装载 50K 缓冲、移除 Composable、触发释放并检查 GC 后额外 managed heap 不超过 5MB；该测试通过。后端会清理 buffer、DynamicLayout、span、Ledger/clock/observer 引用和计数器。

## 视觉、排版与语义

### Pixel 3a / API 32

DynamicLayout 与 Legacy Draw reference 已验证：

- Latin、CJK、emoji、组合字符、RTL、标点、长单词和多行；
- 宽度、行数、行起止 offset、首末基线、末行 ascent/descent/bottom；
- 0、50、100、250、500、600ms 六个 Swift 时间点；
- 严格前缀追加、替换、缩短、宽度变化和样式变化；
- 完整文本从首帧只由 Compose 父语义节点暴露，平台 View 不重复暴露；
- 动画帧只 draw，不增加 composition/layout；离屏状态由 RevealLedger 绝对时间恢复。

静态与六个时间点的截图比较均为字形边界不变、changed pixel 为 0、最大通道差不超过 `1/255`。

### API 26 兼容路径

API 26 deprecated DynamicLayout 构造路径的严格追加、geometry、静态像素、替换/宽度/样式失效均通过；但 50ms 中间帧存在 7 个字形抗锯齿边缘像素差异，最大通道差 `4/255`。差异来自 reference 的路径裁剪与 alpha span 的抗锯齿顺序，不是非法 offset 或缺字，但仍超过视觉门禁，因此 DynamicLayout 不得成为一期统一默认后端。

未做像素对齐的 TextStyle 能力不会静默降级。当前候选只接受已验证的基础颜色、字号、行高、简单换行、禁用断词和文本方向；font family/weight/style、letter spacing、装饰、阴影、brush、indent 等会明确抛出不支持错误，后续每扩展一项都必须先增加 Compose-reference 像素测试。

## 实现中发现并修复的问题

1. 空闲超过 500ms 后首次追加曾使用旧 composition 时钟注册 MotionIntent，导致新增内容直接完成。现改为在 revision 应用时读取最新单调时间，并增加回归测试。
2. Android View 后端此前只在已有动画帧中自刷新；Ledger 从空闲变为活跃时不会主动唤醒首帧。现通过 activity version 唤醒 View，随后由 View 自调度 draw 帧。
3. presentation geometry 回调身份变化会让相同高度在每次 revision 重复发布。现稳定回调并只发布真实尺寸变化；10K 最终结果为 198 次真实高度变化加 1 次初始事件。
4. 当前 Kotlin/Compose 增量编译会为跨文件 `@Composable` 接口实现生成与干净构建不同的 changed-mask ABI，minified Release 通过 `TextRevealBackend` 分派时触发 `AbstractMethodError`。DynamicLayout 的薄适配器现与接口共置；干净 Release 与只增量编译实现文件后的方法签名均已验证一致，Macrobenchmark 复跑通过。

## 滚动回归

最终代码补跑 Pixel 3a 20ms motion-only：

- CPU P50/P95/P99：`5.9/17.4/19.4ms`；
- overrun P50/P95/P99：`-12.9/-0.7/1.4ms`；
- 最终距离 0、exact distance、最大活跃 Segment 9、无 inexact frame；
- CPU P95/P99 相对 `9fe482b` 的 `16.8/17.8ms` 分别约增加 3.6%/9.0%，未超过 10%；
- overrun 仍满足 P95 ≤ 0、P99 ≤ 4ms 的绝对门禁。由于旧 P99 仅 0.1ms，直接计算相对百分比对设备噪声无稳定意义，报告不将其解释为新的通过依据。

FollowController 与 Motion Timeline 未被本阶段修改。该结果只证明滚动执行器绝对门禁未回归，不改变 integrated 文本场景失败结论。

## 最终选择

| 条件 | 结果 |
|---|---|
| Exact Draw 与 DynamicLayout 都通过 | 未满足 |
| 仅 DynamicLayout 通过且视觉一致 | 未满足 |
| 仅 Exact Draw 通过 | 未满足 |
| 候选存在排版、渐显或语义差异 | 两者均触发否决 |
| 两者都未通过时不自动切换、不降视觉标准 | 已执行 |

因此默认继续为 `DrawPhaseTextRevealBackend`。这表示“当前只有它满足既有视觉 reference”，不表示它已满足长文本性能。Exact Mask 和 DynamicLayout 保留为显式实验后端与后续优化基础；TextView 保留为既有显式兜底。

## 未完成与下一步

- Pixel 3a 60Hz integrated 性能门禁未通过；
- API 26 DynamicLayout 中间帧视觉门禁未通过；
- 120Hz 真机 P95/P99 与 40/80/120/160ms 轨迹未验证；
- 自定义字体、Inline Span、文本选择和真实 Markdown 结构尚未进入候选后端对齐范围；
- Trace 文件保存在本地 Macrobenchmark additional output，可由同名场景复现，未提交大型二进制产物。

按本阶段锁定顺序，Parser PoC 不能因为实现已完成而自动开始。下一检查点应继续寻找同时满足像素一致和帧门禁的精确绘制/长尾布局方案；若要在性能门禁未通过时转入 Parser，必须由用户明确调整阶段顺序，而不是在代码中降低标准。

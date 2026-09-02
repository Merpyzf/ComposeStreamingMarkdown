# 核心动效基建功能报告

- Status：功能门禁通过；性能后端选型未通过
- Date：2026-08-28
- Mode：Local-first
- Branch：`feature/core-motion-foundation`
- Baseline：`28bd239`
- ADR：[`0001-core-motion-foundation.md`](../decisions/0001-core-motion-foundation.md)、[`0002-streaming-cadence-and-textview-fallback.md`](../decisions/0002-streaming-cadence-and-textview-fallback.md)、[`0003-swift-like-continuous-follow-motion.md`](../decisions/0003-swift-like-continuous-follow-motion.md)
- Performance：[`core-motion-foundation-performance.md`](core-motion-foundation-performance.md)

## 目标与判定标准

本轮把已验证的视觉 PoC 重建为正式库边界，并验证：

- Append、Snapshot、Complete、Cancel、Reset 共用规范源与发布链路且不丢字符；
- inserted、strict append、replacement、shortening、结构重解释分类确定；
- 连续渐显保持已有范围开始时间，离屏/重组不重播；
- 透明度帧不触发额外 composition 和 text layout；
- 用户拖动可以接管，暂停后内容增长不改变阅读 anchor，手动到底可以恢复；
- 示例 App 使用正式 Session/Document/Renderer/FollowController，而不是复制 PoC 页面状态。

## 实现摘要

| 模块 | 结果 |
|---|---|
| `:markdown-core` | 不可变文档、UTF-16 source/rendered range、稳定 Block、diff、语义 MotionIntent、latest-only Session、可配置呈现节拍与调度指标 |
| `:markdown-compose` | MotionSpec、RevealLedger、可控绝对时间源、draw-phase/TextView 后端、RendererRegistry、presentation event、连续 Follow timeline、精确底部锚点与 Scroll/LazyList adapter |
| `:app` | 普通段落 sample adapter、稳定聊天消息、长回答生成、暂停/取消/重置、文本渐显/滚动动效/自动跟随独立开关和回到最新 |
| `:macrobenchmark` | Release-like 1K/10K/50K 综合场景，以及独立 200/150/64/20ms motion-only 场景 |

PoC 文件继续保留在 `:app/poc` 作为历史证据，没有移动或复制为生产接口。

## 已完成验证

| 验证 | 当前结果 |
|---|---|
| `:markdown-core:test` | 通过 |
| `:markdown-compose:testDebugUnitTest` | 通过 |
| `:app:testDebugUnitTest` | 通过 |
| `:app:compileDebugKotlin` | 通过 |
| `:markdown-compose:compileDebugAndroidTestKotlin` | 通过 |
| `:app:lintDebug` | 通过 |
| `:markdown-compose:lintDebug` | 通过 |
| Pixel 3a `:markdown-compose:connectedDebugAndroidTest` | 15/15 通过（完整套件） |
| Pixel 3a `:app:connectedDebugAndroidTest` | 9/9 通过，包含正式聊天完成、取消与重置 |
| Pixel 3a Macrobenchmark | 五场景基线完成；10K/50K 帧性能未通过 |

核心测试覆盖字符无损累积、节拍合并、旧结果保护、解析失败、终止状态、严格前缀与结构 diff、Unicode/CJK/emoji/组合字符/RTL 分组、Swift easing、500ms/100ms 时序、连续 revision、离屏绝对时间、Reduce Motion 和滚动所有权状态机。示例 parser 测试覆盖段落、软/硬换行、source range 与 append-only 稳定 ID。

Compose 真机测试确认：

- 完整最终文本从首帧进入语义树，alpha 帧不增加 composition 或 layout；
- 尾部 Block 更新时，稳定历史 Block 不重组、不重新布局；
- draw-phase 与 TextView 后端均不因替换/缩短、离屏时间或连续 revision 重播；
- 用户上滑后 anchor 在持续增长期间保持不变，第二次手动到底恢复跟随；
- 160ms 被动滚动中途收到新目标不会从头重启动画；
- 横向子内容拖动不会被误判为纵向阅读接管。
- 小距离跟随在 80ms 约到达一半、160ms 到达终点；连续高度增长保留各自时间线；精确锚点离屏后正确降级为保守距离。
- 超高 assistant 后的 1dp sentinel 能给出精确底部距离；sentinel 离屏时不会沿用陈旧坐标，也不会生成超过一个 viewport 的保守目标。
- 关闭滚动动效时首个几何更新直接落底，并与系统 Reduce Motion 共用即时完成路径。
- Complete 的 final flush 在底部锚点暂不精确时不会提前宣告稳定，待精确锚点恢复后再结清。
- 用户在被动动画运行中接管后，一个 vsync 内停止程序滚动；远距离“回到最新”先预定位，再完成最后一个 viewport 的动效。

## 尚未通过或待完成

- draw-phase 在 10K 多 Block 场景存在范围重复绘制，不能批准为最终性能后端；
- TextView 兜底虽使 50K 单段落完成且单帧只绘制一次文本，长段落 layout 仍未通过 60Hz 门禁；
- 120Hz 真机、干净未改机设备和滚动/布局分项 Trace；
- 正式 Markdown parser、复杂 Inline offset 映射和真实结构重解释压力样本。

## 当前风险

1. draw-phase 在最终 10K 压力矩阵观测到单帧最多 117 次文本绘制；不能用功能测试掩盖此成本。
2. TextView 后端把绘制降为 1 次，但 50K 场景仍接近每次追加一次 layout，说明单长段落必须建立新的稳定布局策略。
3. LazyList 未测量尾部只返回最多一个 viewport 的保守距离；功能轨迹已验证，Release Trace 仍需分离重新测量与滚动重定向成本。
4. 示例普通段落 adapter 仅为一期端到端宿主；禁止把它当作正式 Markdown parser 选型结论。
5. 当前实现可进入代码审查和后续架构扩展，但不得对外宣称已经完成生产性能验收。

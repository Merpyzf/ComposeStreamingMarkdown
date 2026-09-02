# 流式长尾内容几何稳定性验证报告

- Status：Verification（功能、删除回退、嵌套表格锚点与 1K/10K 非 DrawPhase 性能门禁通过；120Hz 未关闭）
- Date：2026-08-29
- Mode：Local-first
- Branch：`feature/streaming-content-geometry-stability`
- Baseline：`a78dbb5`
- ADR：[`0010-streaming-content-geometry-stability.md`](../decisions/0010-streaming-content-geometry-stability.md)

## 结论

本轮已把表格结构转换、数学 artifact、图片真实比例和普通文本增长统一接入正式几何协议。`MarkdownGeometryState` 位于 Composable/Lazy item 生命周期之外；`AnchorPreservingLayout` 在 placement 阶段抵消可见位移，`StreamingGeometryEffect` 再根据 Follow 状态决定使用底部跟随还是阅读锚点补偿。Reveal、16/32ms presentation cadence、FollowController 状态机和 DrawPhase 默认后端均未改变。

Pixel 3a 上，Paused/Disabled 阅读位置、UserInteracting 手势所有权、Block 删除回退和超高表格内部 cell 锚点的确定性测试通过；Following 综合基准中没有发生阅读补偿，最终精确落底。表格列宽锁定、公式精确尺寸/fade-through、图片一次比例提交和按 BlockId 保存横向滚动状态的功能测试通过。设备冷却到 Thermal Status 0 后的最终复测表明，1K/10K 的 parse 与 source-to-render 相对 `a78dbb5` 均处于 5% 非 DrawPhase 门禁内。阶段仍保持 Verification：120Hz 尚未关闭，既有 DrawPhase 帧超限也继续独立保留。

## 实现范围

### 几何状态与滚动所有权

- `MarkdownGeometryState` 保存递归 Block bounds、顶层归属、文档前序、contentVersion、revision、阅读锚点、文本 rendered offset、待消费补偿和结构 translation 抑制状态；
- `MarkdownGeometryEvent` 记录变化原因、旧/新尺寸、锚点位移、请求补偿和精确度；普通 revision 或 alpha 帧不发事件；
- 相同 bounds/size 直接走无分配快路径。1K 综合场景每轮只有 21 次真实高度事件，10K 为 204–207 次；
- Paused/Disabled 对锚点上方增长执行 signed scroll compensation；UserInteracting 只保留临时 placement offset，程序滚动为零；
- Following/ReturningToLatest 不执行阅读补偿，继续由现有底部锚点和连续 Follow Motion 处理；
- 几何提交期间锁定旧阅读锚点，避免递归布局回调的中间状态覆盖它；锚点身份失效后按“同一顶层 Block 顶部 → 前一个稳定 Block → 文档顶部”确定性回退；
- 表格 cell、row 等嵌套节点可以成为精确阅读锚点；嵌套节点失效但顶层容器仍存在时，不会重复执行顶层和叶节点两次补偿；
- StructureSettle 与超过 1dp 的几何补偿并发时关闭 2dp translation，只保留 alpha。

### 表格

- 完整 GFM separator row 成立的同一 revision 即产生规范 TableBlock，两种 parser 都有静态和流式回归测试；
- header-only 阶段允许 provisional width；首个完整 data row 后锁定 80–240dp 列宽；后续长 cell 在固定列宽内换行；
- Complete 对完整表格离屏计算并最多提交一次精确列宽；
- 测量缓存拆为按 Table/Row/Cell identity、contentVersion、主题和宽度的自然宽度/约束高度缓存；
- 横向 LazyListState 按 TableId 保存，流式高度使用单调包络；超高表格内部 cell 可作为阅读锚点，前序 row 增长时仍能保持当前 cell 的局部位置。

### 数学公式

- 删除 `latex.length × 0.58` 宽度估算，fallback 使用 `TextMeasurer`，KaTeX artifact 使用精确 width/height/baseline；
- artifact 先完成几何提交，两个 frame 后启动 120ms fade-through；alpha 在 graphics layer 读取，不触发 composition 或 text layout；
- fade-through 的 fallback/artifact 正 alpha 区间不重叠，避免双重字形；
- 行内 placeholder 使用 artifact 精确尺寸和 baseline，artifact 失败或超限继续显示完整 LaTeX；
- 用户拖动期间 artifact 结果等待交互结束再提交。

### 图片

- `IntrinsicRatioOnce` 默认保留真实比例并最多发生一次外框变化；`StableFrame` 允许宿主固定比例；
- 无尺寸元数据时使用 16:9，占位、错误和重试保持同一外框；
- 成功比例提交后才开始 160ms 外层淡入，内部 loader crossfade 关闭；
- 用户拖动期间缓存成功结果，手势结束后再提交比例；流式高度保持单调包络。

### Block 局部状态

- 表格列位置、代码块和块级公式的横向滚动位置由 `MarkdownGeometryState` 按稳定 BlockId 保存，不再绑定一次 Composable/Lazy item 实例；
- Block 暂时离屏或重组后恢复原位置，Block 真正移除或 Reset 时对应状态被清理，避免跨文档泄漏。

## 功能与兼容验证

### Pixel 3a / Android 12 / 60Hz

- `markdown-compose` 全量设备回归 40/40 通过；新增“Paused 锚点稳定”“手势期间零程序滚动”“同尺寸 revision 不发 GeometryEvent”“前序 Block 删除补偿”和“嵌套表格 cell 锚点”测试均通过；
- `markdown-math-katex` 3/3、App 12/12 通过；
- 图片 success/error/retry、公式 artifact defer、表格宽度锁定、parser canonical revision 和单一语义均有自动化覆盖；
- Paused 阅读锚点变化 ≤1dp；UserInteracting 期间 LazyList scroll offset 不变，手势结束后补偿被完整消费；
- 原有 Follow、return-to-latest、final flush、Reveal 六时间点契约继续通过。

### API 26

- 新增表格、图片、公式、滚动补偿路径通过；本轮新增的 Block 删除回退与嵌套表格锚点定向测试 2/2 通过；KaTeX 与 App 套件通过；
- 全量 Compose 唯一失败仍为既有 `AndroidDynamicLayoutTextRevealBackendTest` 最终参考帧 7 个边缘像素、最大 14/255；默认 DrawPhase 和本轮 Geometry 路径不涉及该后端；
- 不降低既有像素标准，阶段继续记录该独立风险。

### Host / 构建

- Core、两种 parser、Compose、Coil、KaTeX 与 App JVM 测试通过；
- 全量 lint 与 `:app:assembleRelease` / R8 链路通过；
- `git diff --check` 通过。

## Pixel 3a Release-like 性能

测试使用 `CompilationMode.Full`、FrameTimingMetric、MemoryUsageMetric 和 app 内结构化 telemetry。1K/10K 各三轮，完整连接 `MarkdownGeometryState`、viewport、`StreamingGeometryEffect` 与现有 FollowController。基线为提交 `a78dbb5` 的长尾报告三轮中位数。

| 场景 | 基线 parser / source-to-render P95 | 本轮三轮 | 本轮中位 | 相对基线 | 判定 |
|---|---:|---:|---:|---:|---|
| 1K single / c1 / 8ms | 1.764 / 42.73ms | parser 1.834 / 1.516 / 1.880ms；source 43.52 / 38.83 / 46.08ms | 1.834 / 43.52ms | +4.0% / +1.8% | 通过 |
| 10K multi / c16 / 16ms | 2.054 / 48.45ms | parser 1.933 / 2.068 / 2.008ms；source 46.62 / 44.43 / 48.55ms | 2.008 / 46.62ms | -2.2% / -3.8% | 通过 |

两组 `maximumWaitingRequests = 1`、最终源码长度准确、零解析失败、最终距底部为 0。Following 中 `geometryCompensationCount = 0`，说明几何层没有错误介入底部跟随。最终冷机复测时设备 Thermal Status 为 0；1K/10K frameOverrun P95/P99 分别约为 1.70/15.15ms 和 8.63/19.26ms，仍未通过既有 DrawPhase 帧门禁；该风险继续按文本绘制后端独立归因，不计入 GeometryState 的非 DrawPhase 5% 门禁。

## Gate 判定

通过：

- Paused/Disabled 阅读锚点 ≤1dp；
- UserInteracting 程序滚动为零，手指下内容不移动；
- Following 无阅读补偿、精确落底，现有滚动所有权语义不变；
- 前序 Block 删除时保持幸存阅读锚点；锚点身份失效时按同顶层、前一稳定 Block、文档顶部确定性回退；
- 超高表格内部 cell 锚点在前序 row 增长时保持局部位置，且不发生重复补偿；
- 表格 canonical revision、流式列宽锁定和 Complete 单次收敛；
- 数学精确尺寸/baseline 数据路径与无重影 fade-through；
- 图片成功最多一次外框变化，error/retry 外框稳定；
- 同尺寸内容更新与动画帧不产生 GeometryEvent；
- 1K/10K parser 与 source-to-render 相对 `a78dbb5` 的 5% 非 DrawPhase 门禁；
- Pixel 3a 新路径、API 26 新路径、lint 与 R8。

未关闭：

1. 120Hz 二级门禁；
2. 既有 DrawPhase frame overrun、JetBrains 50K 和 API 26 DynamicLayout 像素风险；
3. 长尾阶段原有的表格性能、行内公式 1px baseline 与资源 Reset 内存门禁。

因此本阶段结论是“几何稳定基础能力功能成立”，不能宣称最终生产性能与全部设备门禁通过。

## 当前交接

- 工作分支：`feature/streaming-content-geometry-stability`；
- 基线提交：`a78dbb5`；
- 当前工作树：实现、测试与文档尚未提交；
- 精确下一步：完成 120Hz 二级门禁；继续独立收敛 DrawPhase、表格性能、行内公式基线和资源 Reset 内存。

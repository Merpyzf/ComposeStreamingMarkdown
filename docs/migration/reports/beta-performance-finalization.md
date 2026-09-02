# Motion/Table 正式门禁实施报告

- Status：Implementation complete / Limited Beta NO-GO
- Date：2026-09-01
- HEAD：`198cd5943b172deaf7e17733344432b5faa82b76`
- Default text backend：`DrawPhaseTextRevealBackend`
- Default table strategy：`AllRows`
- Formal baseline：`120Hz Gate Failed`
- ADR：[`0019-beta-performance-finalization.md`](../decisions/0019-beta-performance-finalization.md)

## 结论

本轮已完成 Motion Reference v2、Active-band Recorded、VisibleRows 和正式 fail-closed runner 的
实现与功能回归。Pixel 3a fixed60 的正式执行在完成矩阵前即分别发现 Active-band 的 integrated
帧退化，以及 VisibleRows 的首次呈现、帧预算和新列 layout 门禁失败。按“任一失败即停止对应线路
默认化”的规则，两条线路本轮都判为 **Limited Beta NO-GO**，默认继续保持 DrawPhase / AllRows。

这不是完整 AB/BA 通过报告，也不构成 120Hz 新结论；未完成的轮次不补样、不聚合，也不复用此前
未跟踪 Beta 报告中的数字。正式基线继续是 `120Hz Gate Failed`。

## 已实现

### 公共边界与 Motion Reference v2

- core 的文档索引保持 internal；Compose 自有 presentation index 供 Geometry、资源生命周期和
  渲染缓存共享；`DocumentDiff` 与 Session metrics 未增加计划外公共字段；
- `:markdown-core` 启用 Kotlin 2.2 内置 ABI dump/check，并以 `198cd59` 建立基准；
- Motion Runtime 复用唯一 Reveal clock，统一处理 spec、系统 duration scale、选择恢复与单调 epoch；
- Code chrome、Image、Math、Highlight 在 Reduce Motion/scale=0/选择恢复时直接最终态，资源加载与
  视觉 effect 分离；
- reference 捕获固定文本 0/50/100/250/500/600ms、图片 0/80/160ms、Math/Highlight
  0/60/120ms；manifest 记录完整 tracked binary diff、untracked SHA、APK SHA、设备与测试参数；
- Recorded 与 reference 的候选截图使用原始 ARGB 严格比较，`changedPixels` 和最大通道差都必须为 0。

### Active-band Recorded

- 稳定区按 reference 绘制，活跃路径只录制向外整数对齐并带 1px 安全区的联合 band；
- alpha 保持 Float，并继续使用逐 Path clip + 外部 `saveLayer`；不使用量化或 ModulateAlpha；
- draw-cache rebuild 后仍由 draw-owned owner 持有 layer 身份；fully-visible、range=0、mismatch
  都会一次 1x1 空录制清理旧 display list；
- layout mismatch 与 reference 同样不绘制，禁止短暂提前全显后缀；
- inline object、非法 band 与当前 layout 固定回退 reference；正式 observer-on 诊断统计
  record/replay/clear、band/layout 面积、alpha-only composition/layout/record 与每 layout 录制数。

### VisibleRows

- `TableAxisMetrics` 使用前缀 offset 和无分配二分查找；列宽身份使用 `contentEquals`，不以可碰撞
  hash 作为正确性条件；
- 初始未知 viewport 回退 AllRows，之后仅在可见行边界跨越时更新窗口；纵向移动向前预取一个
  viewport，静止后收缩，上下至少保留一行；
- 每列只组合窗口内 keyed Cell，以精确像素 offset 放置并报告完整表格高度；
- Cell 离窗只清 placement/text-layout，阅读锚点先退化为同表 local-Y；Copy TSV、列宽锁定、
  Complete 稳定、500-cell 以上源码 fallback 均不变；
- benchmark 输出 requested/effective strategy、fallback、window peak、composition/layout 与实际
  首末行列；滚动脚本强制覆盖首末列及顶部、中部、底部。

### 正式运行器

- `scripts/performance/run_motion_table_gate.sh` 构建 non-debuggable benchmark APK，冻结完整 dirty
  source identity，执行 A：Reference→Candidate 与 B：Candidate→Reference 各五轮；
- 每次 instrumentation 只跑一轮，并立即拉取 app JSON、AndroidX benchmarkData 与 trace；
- fixed60 不再依赖设备必须支持 120Hz；automatic、API<31、虚拟显示、刷新率切换、热状态非 0、
  APK/source identity 不一致都会 fail closed；
- 目标进程 actual/expected FrameTimeline coverage、raw `frameOverrunMs`、Frame CPU、Max/Last memory
  缺一不可；observer-on 仅用于诊断，不参与帧通过结论；
- Choreographer callback cadence 继续写入证据，但短场景/空闲场景可能天然稀疏，因此不再作为
  通过条件；requested/active refresh 与 exact FrameTimeline 才是正式帧证据；
- validator 对两个批次分别判定，不允许聚合掩盖坏批次。

## 已完成验证

- `:markdown-core:check`、`:markdown-compose:testDebugUnitTest`、Android test 源码、App Benchmark、
  Macrobenchmark、Release/R8 与两模块 lint 通过；`checkKotlinAbi` 未发现新增公共签名；
- API 26 与 Pixel 3a/API 32 各执行 Motion Runtime、DrawPhase/Recorded 严格像素、表格/资源、选择、
  Follow/锚点和排版共 63 项设备测试，结果均为 63/63；API 26 minified runtime 显示
  `R8_SMOKE_OK`；
- API 26、API 32、OPPO 的最终 Motion Reference v2 包分别保存于
  `build/reports/motion-reference-v2/api26-emulator-final-v4`、
  `api32-pixel3a-final-v4`、`oppo-pkt110-final-v4`；每包包含 15 张规定检查点的 reference PNG、
  对应 SHA 与 manifest。DrawPhase/Recorded 严格像素对照由前述 API 26/API 32 设备测试覆盖，
  capture 包不声称保存第二套 candidate PNG；
- benchmark/macrobenchmark 编译通过；validator 标准库单测 15/15；Shell 语法和 diff check 通过。

## Pixel 3a fixed60 正式执行

### Active-band Recorded：NO-GO

证据目录为 `build/reports/motion-table-gate/pixel3a-fixed60-active-band-rc3`，source identity 为
`e3ba25091469b349bff111b56fd4d2841ddb096ae8216690382100490d90aa06`。前两轮有效样本已足以
否决候选，第三轮 Reference 又发生未完成，运行器按零失败规则停止；不将不完整 Batch A 冒充
五轮聚合。

| Batch A 样本 | Reference overrun P95/P99 | Recorded overrun P95/P99 | 判定 |
|---|---:|---:|---|
| round 1，1K integrated | 0.636 / 2.703ms | 18.388 / 20.463ms | Recorded 大幅退化并超门禁 |
| round 1，10K integrated | 3.244 / 5.429ms | 17.634 / 20.970ms | Recorded 大幅退化并超门禁 |
| round 2，1K integrated | 0.504 / 2.638ms | 1.959 / 4.007ms | P95/P99 均未严格优于 Reference |
| round 2，10K integrated | 3.290 / 6.392ms | 4.014 / 6.309ms | P95 未严格优于 Reference |

10K draw-only round 1 的 CPU P95 从 14.152ms 降至 10.324ms（改善约 27.1%），但 round 2
仅从 14.150ms 降至 11.540ms（约 18.5%），且 integrated 路径已经明确失败。局部 draw-only
收益不能覆盖生产 integrated 退化，因此不切 Recorded 默认。

### VisibleRows：NO-GO

证据目录为 `build/reports/motion-table-gate/pixel3a-fixed60-table-rc4`，source identity 为
`32db0f921dda5424bc42a9dc7c48cfc43225a8f4fbff3424e1732bf5b4689587`。Batch A round 1
在第四个 invocation 即命中新列 layout fail-closed，后续轮次按协议停止。

- 500-cell 首次呈现：AllRows 304.257ms，VisibleRows 330.081ms；候选超过 250ms 绝对门禁；
- 横向滚动：AllRows overrun P95/P99 为 21.172/21.882ms，VisibleRows 降至
  1.477/1.663ms；改善明显，但候选 P95 仍高于 0ms；
- 新进入 7 列、每列实际物化 13 行，允许的新增 layout 上限为 91；composition delta 为 91，
  但 layout delta 为 130，违反“新列 layout 不超过物化窗口”的正确性门禁；
- target-process FrameTimeline 在首次场景分别为 AllRows 46/46、VisibleRows 36/36，横向场景两者
  均为 314/315；原始 overrun 样本与 trace 均已即时拉取，失败不是 callback cadence 误判。

## 发布状态与后续边界

- 两条候选均未通过 fixed60，因此没有修改默认，也不执行“切默认后重跑”矩阵；
- AB/BA 没有完整跑满是 fail-closed 的预期结果，不得补样拼接成通过证据；
- OPPO 当前仍存在 AndroMeld Mirror 虚拟显示，且正式安装需用户完成 ColorOS 深度扫描，所以 OPPO
  fixed60/fixed120 均不得开始；
- Recorded 和 VisibleRows 保持显式候选；下一轮必须分别修正 integrated 绘制退化与 Cell 重复
  layout/首次呈现，再从新的冻结源码身份重跑 fixed60；
- 未获得两条线严格 120Hz 通过前，Motion/Table 不是 Stable-ready；
- 50K parser、stability corpus 等既有债务不属于本报告的关闭范围。

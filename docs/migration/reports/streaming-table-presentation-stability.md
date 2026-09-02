# 流式表格稳定呈现验证报告

- Status：Accepted on Pixel 3a 60Hz（用户于 2026-08-30 确认表格表现没有问题；120Hz 与独立性能风险未关闭）
- Date：2026-08-30
- Mode：Local-first
- Branch：`feature/streaming-table-presentation-stability`
- Baseline：`f7aa112`
- Implementation evidence：`cf67aaa`、`00f3b33`、`4b42570`、`57ee6d4`
- ADR：[`0011-streaming-table-presentation-stability.md`](../decisions/0011-streaming-table-presentation-stability.md)
- Before recording：`/Users/wangke/Desktop/Pixel 3a 2026-08-29 21.26.04.mp4`

## 结论

流式表格已经从“每个 parser revision 直接决定可见结构”改为“规范确认后提交、未闭合尾行隔离”的正式 presentation 协议。表格第一次成立后不再退回 Paragraph 或 raw pipe；当前数据行在换行、Complete 或 Cancel 前保持隐藏，随后整行一次进入。稳定历史 Row/Cell 保持身份、布局缓存和 Reveal 状态，首个完整数据行锁定列宽，Complete 不再移动可见列边界。

Pixel 3a 的四份最终录屏共解码并检查 1,455 帧。两次 Normal 64ms 连续录制、Slow 200ms 表格特写和 PausedByUser 录制均没有出现表格消失、raw pipe 回退、已显示内容变空、网格/文字重影或列宽漂移。机器轨迹复核得到：Slow 锁宽后的 275 帧两条列边界均为固定值；Following 连续 152 帧最大反向位移为 0px；Paused 连续 169 帧的阅读锚点 x/y 位移均为 0px。

冷机 Release-like 回归中，1K parser/source-to-render P95 中位相对几何阶段基线为 -2.5%/-0.9%，10K 为 +3.8%/-30.2%，均满足“不退化超过 5%”。既有 DrawPhase frame overrun 仍未通过严格帧门禁，500-cell 表格性能和 120Hz 也没有因本轮功能成立而被掩盖。

## 实现范围

### 会话与终止语义

- `MarkdownParseFinalization.None / Complete / Cancel` 替代单一 `isComplete`；Complete 与 Cancel 都强制发布规范终态，Cancel 通过正式会话 phase 抑制/结清动效；
- Reset 关闭旧 parser session 并清空稳定器；严格前缀 `ReplaceSnapshot` 兼容 Append，缩短和非前缀替换重建状态；
- JetBrains 与 commonmark 都在深度不可变文档边界调用共享稳定器，第三方 AST 未被修改或泄漏。

### CommittedTable 状态机

- Uncommitted 阶段保留 parser 原始可读结果，不把普通 pipe 文本误判为表格；
- 首次规范 `TableBlock` 进入 CommittedTable，保存表格锚点和最后确认快照；
- 未闭合物理尾行不进入可见文档、语义、复制内容、Reveal、列宽或 GeometryState；
- 换行、Complete、Cancel 提交整行；空行或后续规范 Block 关闭当前表格，下一张表重新进入独立周期；
- 隐藏期间只扫描新增后缀和行边界，并复用同一 Table/历史 Row/Cell 实例。

### Diff、Reveal 与布局

- Table/Row/Cell 身份由父级锚点、行源码起点和逻辑列号稳定生成；新行只产生 Row/Cell Inserted；
- Paragraph → Table 只发生一次结构替换；表格网格不重播，新行文字沿用 500ms Reveal；
- 代码 span 中的 GFM `\|` 规范化为可见 `|`，避免录屏中的错误反斜杠；
- Header-only 使用 provisional width；首个完整数据行以 Header＋首行锁宽，后续长内容在固定宽度内换行；
- Complete 保留已锁定流式宽度，消除终止帧全表列边界移动；静态完整表格仍使用全内容精确宽度；
- 横向滚动状态继续按 TableId 保留，FollowController、GeometryState、16/32ms cadence、DrawPhase 后端和 Reveal 参数均未改变。

## 自动化与构建验证

### Host

- parser extensions 16 项、JetBrains 16 项、commonmark 18 项测试全部通过；
- Compose JVM 与 App JVM 全量通过，包含尾行隐藏、双 parser 等价、Complete/Cancel/Reset、前缀 Snapshot、代码 pipe 规范化和列宽终态锁定；
- `markdown-compose` 与 App lint 通过；Benchmark APK 的 R8/minified 构建通过；
- `git diff --check` 在提交前通过。

### Pixel 3a / Android 12 / 60Hz

- `markdown-compose` 41/41、App 12/12 设备测试通过；
- Reveal 既有时间点、用户接管、PausedByUser、return-to-latest 和 final flush 回归通过；
- API 26 定向新增路径 7/7 通过；该结论只覆盖本轮表格稳定性路径，不替代既有 DynamicLayout 像素风险记录；
- 设备：Google Pixel 3a（sargo）、API 32、1080×2220、60Hz、竖屏、fontScale 1.0、系统动画缩放 1×。

## Pixel 3a 录屏验收

### 录制协议

- Release-like、不可调试 APK，无 debugger、性能浮层；文本渐显、自动跟随、滚动动效全部开启；
- 每次先 Reset，生成前按执行时钟保留 2 秒，Complete 后保留至少 1 秒；
- Normal 使用 64ms cadence，Slow/Paused 使用 200ms；20ms 高频继续由自动化覆盖；
- Android `screenrecord` 是可变帧率编码，静止尾部不会按墙钟一一产生编码帧，因此执行时序由同步脚本保证，帧数用于逐帧审计而非反推静止时长；
- 原始 MP4、脚本和完整帧序列位于被忽略的 `build/validation/table-stability/57ee6d4/`，仓库只保存关键帧与可审查摘要。

### 原始证据

| 录屏 | 时长 / 编码帧 / 大小 | SHA-256 |
|---|---:|---|
| Normal 64ms run 1 | 5.886967s / 152 / 5,242,372B | `c5e6bc0c02850a9aca6e21f0524b701f5ad567226b867fd8e5a0421db5994ac8` |
| Normal 64ms run 2 | 5.785700s / 149 / 5,127,516B | `0f50007978311a350e1ef712d65ad36e664dc6043608d0a3b6b15923a72e61c0` |
| Slow 200ms | 15.987144s / 575 / 10,689,875B | `77ff436a9823abc5df9ef06c5be0ed84994d1f1146b713c889259b66b50f9f0f` |
| PausedByUser 200ms | 15.819967s / 579 / 11,960,523B | `d375e9d0695e7d36210d9eb22313c5794246e591730ce7e61c36f85d4048d3aa` |

四个文件均完整解码，帧序列数量分别为 152、149、575、579。Normal 使用相同输入连续两次通过，满足重复录制收敛要求。

### 逐帧与轨迹结果

| 检查项 | 结果 | 判定 |
|---|---:|---|
| Slow 锁宽后列边界 | 275 帧；边界始终为 337.5px / 599.5px | 通过，误差 0px |
| Following 轨迹 | 152 个连续匹配帧；锚点 1680→882px；最大反向步长 0px | 通过 |
| Paused 阅读锚点 | 169 帧；dx=0px、dy=0px；最低模板分数 0.9999968 | 通过 |
| raw pipe 回退 | 表格提交后 0 帧 | 通过 |
| 已显示内容再次变空 | 0 帧 | 通过 |
| 表格消失/重复出现 | 0 帧 | 通过 |
| 网格或文字重影 | 0 帧 | 通过 |
| Complete 终态 | 与静态完整结构一致；列边界不移动 | 通过 |

轨迹原始摘要保存在本地 `audit-final.json`。逐帧检查不是只抽关键时刻：四份录屏的每个编码帧都已解码进入审计序列。

### 关键帧

首行作为整体进入，未闭合下一行没有污染表格：

![首行进入](evidence/streaming-table-stability/slow-row-entering.jpg)

同一列宽下首行完成：

![首行提交](evidence/streaming-table-stability/slow-first-row-committed.jpg)

Slow 完成帧，长文本、CJK、emoji、RTL 和表格后 Markdown 均已发布：

![Slow 完成](evidence/streaming-table-stability/slow-complete.jpg)

PausedByUser 在继续生成前后的阅读锚点保持一致：

![Paused 开始](evidence/streaming-table-stability/paused-anchor-start.jpg)

![Paused 完成](evidence/streaming-table-stability/paused-anchor-complete.jpg)

## Pixel 3a Release-like 性能

测试使用同一 Benchmark/App APK、AndroidJUnitRunner、`CompilationMode.Full`、FrameTimingMetric、MemoryUsageMetric 和 app 内结构化遥测。AGP 的 `connectedBenchmarkAndroidTest` 在设备路径解析触发 `path=null`，因此通过同一 instrumentation 直接运行；测试类、场景和三轮迭代未改变。每组开始时 Thermal Status 为 0。

基线为几何稳定提交 `f7aa112` 的冷机三轮中位：1K parser/source-to-render 为 1.834/43.52ms，10K 为 2.008/46.62ms。

| 场景 | 当前三轮 parser P95 | 当前三轮 source-to-render P95 | 当前中位 | 相对基线 | 判定 |
|---|---:|---:|---:|---:|---|
| 1K single / c1 / 8ms | 1.788 / 1.941 / 1.553ms | 45.99 / 43.12 / 39.55ms | 1.788 / 43.12ms | -2.5% / -0.9% | 通过 |
| 10K multi / c16 / 16ms | 2.071 / 2.085 / 2.141ms | 44.21 / 29.86 / 32.55ms | 2.085 / 32.55ms | +3.8% / -30.2% | 通过 |

所有轮次 `maximumWaitingRequests = 1`、最终 sourceLength 为 1,000/10,000、零解析失败、最终距离底部为 0，Following 中 `geometryCompensationCount = 0`。10K source-to-render 的下降包含调度噪声，只用于证明未退化，不宣称稳定器带来 30% 产品性能提升。

本轮综合 frameOverrun P95/P99 为：1K 约 0.93/14.83ms，10K 约 5.40/15.04ms。它们仍未满足既有 DrawPhase 严格帧门禁；该风险与 500-cell 表格首次布局/横向滚动性能继续独立跟踪，不计入稳定器的非 DrawPhase 5% 判定。

## Gate 判定

通过：

- 两种 parser 的逐字符/chunk、Complete、Cancel、Reset、Snapshot 和静态终态等价；
- 首次提交后同一锚点只保持 Table，raw pipe fallback 为零；
- 隐藏行只在换行、Complete 或 Cancel 时出现；
- 历史 Row/Cell 不删除、不重建、不重启 Reveal；
- 首行锁宽后列边界逐帧误差 0px；
- Following 无反向位移且最终落底；Paused 阅读锚点位移 0px；
- Pixel 3a 设备回归、API 26 定向路径、lint、R8；
- 1K/10K 非 DrawPhase 相对性能退化不超过 5%；
- 相同输入连续两次 Normal 录屏通过。

未关闭：

1. 120Hz 二级门禁；
2. 既有 500-cell 表格性能、DrawPhase frame overrun、JetBrains 50K、行内公式 baseline、资源 Reset 内存与 API 26 DynamicLayout 像素风险。

用户于 2026-08-30 明确确认表格表现没有问题，因此 Pixel 3a 60Hz 表格视觉子 Gate 已接受；整体长尾阶段仍不进入 Done。

## 当前交接

- 分支：`feature/streaming-table-presentation-stability`；
- 最新实现提交：`57ee6d4`；
- 本地原始证据：`build/validation/table-stability/57ee6d4/`（Git 忽略）；
- 下一步：继续 120Hz 与独立性能债，不再改动已通过的表格稳定状态机。

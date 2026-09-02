# 流式结构终态稳定性验证报告

- Status：Verification（Pixel 3a 60Hz 功能、结构性能与录屏门禁通过；120Hz、50K Complete 和既有 DrawPhase 风险未关闭）
- Date：2026-08-30
- Mode：Local-first
- Branch：`feature/streaming-structure-presentation-stability`
- Baseline：`703d60c`
- Implementation evidence：`de168e9`、`0a6850f`、`e7c3257`、`7624404`、`b292f71`、`837dca9`、`a27367e`、`836ce7b`
- ADR：[`0012-streaming-structure-presentation-stability.md`](../decisions/0012-streaming-structure-presentation-stability.md)
- Before recording：`/Users/wangke/Desktop/Pixel 3a 2026-08-30 01.19.21.mp4`

## 结论

录屏结尾跳动不是自动滚动动画本身的问题，而是 JetBrains 增量 AST 在 fenced code 内空行之后提前固定错误前缀，直到 Complete 才被完整规范解析纠正。错误代码块拆分、父子重挂和正文归属变化共同造成大幅高度突变，FollowController 只是平滑追踪了这次错误几何变化。

本轮已在 JetBrains adapter 的不可变文档边界增加结构一致性保护。它只在高风险检查点对活动尾窗执行同 flavor 规范解析；发现不一致时，当前 revision 直接发布规范结果并重建 parser 尾窗，错误结构不进入 UI 一帧。与此同时，List、ListItem 和 BlockQuote 的合法容器追加不再被 `DocumentDiffer` 判为整个容器替换。

Pixel 3a 的四份最终录屏共解码 4,032 帧。Slow 录屏中 Complete 首帧前后视口相位位移均接近 0px；Following 的 116 个连续观测帧没有反向位移；PausedByUser 的 750 个稳定观测帧 x/y 均为 0px。两次 Normal 使用相同输入并都以 873 字符完成，最终视口平均像素差 0.16，最大 7，仅来自屏幕录制压缩。

结构 parse＋transform 的 Pixel 3a 三轮 P95 为：1K 9.689–10.663ms、10K 20.636–23.751ms、50K 45.134–46.307ms，均通过 16/32/100ms 绝对门禁。50K Complete 完整规范解析仍为 535–556ms；10K integrated source-to-render 仍约 239–267ms，并伴随既有 DrawPhase 帧风险。本报告不把 parser 修复写成整体渲染性能通过。

## 根因与相似问题审计

### 原始 fenced code 失败链路

1. `StreamingMarkdownFile` 将 fenced code 内空行当作可稳定边界；
2. 代码正文被提前固定，后续内容在新的尾部 AST 中解析；
3. 闭合围栏到达时，旧代码暂时成为 Paragraph，围栏形成新 CodeBlock；
4. 围栏后的普通正文被错误归入新 CodeBlock；
5. Complete 的完整 parse 恢复正确树，触发 Block 类型、父子关系和页面高度同时变化。

### 同源风险矩阵

- 反引号/波浪线、3/4 位 fenced code、内部空行和未闭合围栏；
- 包含空行的缩进代码；
- ordered/unordered loose list、多 item、多段落和三层嵌套；
- 列表内 quote、table、image、thematic break、fenced/indented code；
- Setext、heading、quote、table、image、math、reference link 与 HTML fallback 终态；
- Unicode、CJK、emoji、组合字符、RTL；
- 1/3/16/48 字符 chunk、按换行切块、合并 revision、Snapshot、Complete、Cancel 和 Reset。

上述矩阵均要求最后一个已闭合非终态 revision 与 Complete 之间为 0 次 `DifferentType`、0 次 `ContainerStructureChanged`、0 次历史 `Removed + Inserted`。表格 CommittedTable 状态机保持原实现，并作为独立回归基线。

## 实现范围

### 结构检查点与规范裁决

- `JetBrainsStructuralConsistencyGuard` 增量识别 fence、缩进代码、loose list、嵌套容器及 terminal 检查点；
- 普通段落和无风险 token 不触发额外规范解析；
- 结构比较覆盖类型、稳定 ID、父子关系、源码起点、列表/代码/表格等元数据；
- correction 在发布前完成；Complete 若首次纠正已闭合结构会增加 `unexpectedTerminalCorrections` 并使测试失败；
- Replace、缩短、session 变化和 Reset 清空 Guard 状态，Cancel 继续发布完整规范终态但不播放动效。

### 活动尾窗与性能收敛

- 已验证前缀保存为不可变 Block 实例，活动 `StreamingMarkdownFile` 只持有仍可变后缀；
- 局部规范文档通过 `JetBrainsCanonicalWindow` 重映射完整 source range、BlockId、inline 和数学范围；
- 安全 checkpoint 后主动推进尾窗；50K 最终活动 parser 后缀约 339–425 字符；
- 一次大 Append 的逃逸审计由 mutation boundary 推导，并保留前一个稳定 root，不依赖固定 root 数；
- 会话合并中间 revision 后，Append 仍从 parser 已接收长度继续，不复制或丢失中间字符；
- 低基数诊断分离 math scan、AST conversion、Guard、table stabilizer、window/full check 和 terminal correction。

### Diff、Reveal 与 Compose

- List 允许保持 item ID 前缀并追加新 Item；ListItem/BlockQuote 允许保持 child ID 前缀并追加新 Block；
- 新内容只产生局部 Inserted/TextAppend，历史 marker、代码行和嵌套 Block 不重播；
- fenced code 的闭合围栏只更新 source range，不产生 StructureSettle；
- 稳定文本没有新布局结果时不重复发布 layout callback，避免把无变化 revision 误报成 GeometryEvent；
- RevealLedger、500ms alpha、代码高亮、GeometryState、FollowController 和滚动曲线均未修改。

## 自动化与构建验证

### Host

- `markdown-core` 40、parser extensions 16、JetBrains 31、commonmark 18、Compose 60、image-coil 2、App 24，共 191 项 JVM 测试，失败 0；
- JetBrains 新增 21 项 parser 和 10 项 Guard 测试，覆盖结构矩阵、conflated append、局部尾窗和大 chunk 逃逸；
- 四个受影响 Android 模块 lint、Android test 源码编译、Macrobenchmark 编译与 `:app:assembleR8Smoke` 通过；
- 最终 diff check 通过。

### 设备

- Pixel 3a / Android 12 / 60Hz：Compose 41/41、KaTeX 3/3、App 13/13，共 57/57；
- API 26 AVD：结构示例与依赖兼容定向测试 2/2；minified R8 APK 冷启动约 280ms 并显示 `R8_SMOKE_OK`；
- pending parser request 始终 ≤1，所有性能场景 received/final source length 一致，解析失败和字符丢失均为 0；
- `unexpectedTerminalCorrections = 0`。

## Pixel 3a 录屏验收

### 协议与原始证据

- Pixel 3a、60Hz、竖屏、fontScale 1.0、系统动画缩放 1×；Release-like APK，无 debugger 和性能浮层；
- 文本渐显、自动跟随和滚动动效开启；Normal 64ms、Slow/Paused 200ms；每次从 Reset 开始；
- 原始 MP4、完整帧序列、分析脚本和 `audit.json` 位于 Git 忽略目录 `build/validation/structure-stability/836ce7b/`；仓库只保存关键帧与结论。

| 录屏 | 时长 / 解码帧 / 大小 | SHA-256 |
|---|---:|---|
| Normal 64ms run 1 | 13.203s / 348 / 12,483,907B | `e75948316be38f7761bc5ba4afe23f930ddae1b430d88144b922160e376815a3` |
| Normal 64ms run 2 | 13.419s / 340 / 11,974,627B | `6385c19df8a8cf08be61095593244bd89624f0e21eb0c51dc290d5666817f155` |
| Slow 200ms | 42.025s / 1,424 / 23,246,119B | `fae4389c9acc4a8a9977609a2f7aa809203f1caf93f56bad66ce5dd602798d8a` |
| PausedByUser 200ms | 40.919s / 1,920 / 18,986,919B | `413f18dcca4986baf4780ea9fa3b81e9a12e78b2c3fea4fde5c9e2379c8c0904` |

四份录屏都完整到达 `生成完成 · 已接收 873 字符`。第一次因录制等待不足而在 757/823 字符提前结束的文件被废弃，不计入证据。

### 逐帧量化结果

| 检查项 | 结果 | 判定 |
|---|---:|---|
| Slow Complete 首帧 | 第 1,396 帧 | 可稳定识别 |
| Complete 前→首帧视口位移 | x=0.00065px，y=0.00012px | 通过，近似 0px |
| Complete 首帧→后 8 帧位移 | x=0.00001px，y=-0.00018px | 通过，近似 0px |
| Following 轨迹 | 116 帧；最低模板分数 0.99975；最大反向步长 0px | 通过 |
| Paused 阅读锚点 | 750 帧；dx=0px、dy=0px；最低模板分数 0.99987 | 通过 |
| 两次 Normal 最终视口 | MAE 0.160；P99/最大差 7/7 | 通过，仅录屏压缩差异 |
| 代码块消失/拆分/重挂 | 0 帧 | 通过 |
| 可见闭合围栏或正文误入代码块 | 0 帧 | 通过 |
| Complete 结构性高度突变 | 0px | 通过 |

围栏闭合前，同一代码块持续增长：

![围栏闭合前](evidence/streaming-structure-stability/fence-before-close.jpg)

围栏闭合后，代码块保持身份，后续正文位于容器外：

![围栏闭合后](evidence/streaming-structure-stability/fence-after-close.jpg)

Complete 前后视口与稳定内容位置不变：

![Complete 前](evidence/streaming-structure-stability/complete-before.jpg)

![Complete 后](evidence/streaming-structure-stability/complete-after.jpg)

PausedByUser 在持续生成和 Complete 前后的阅读锚点保持一致：

![Paused 锚点开始](evidence/streaming-structure-stability/paused-anchor-first.jpg)

![Paused 锚点结束](evidence/streaming-structure-stability/paused-anchor-final.jpg)

## Pixel 3a 结构性能

使用 Release-like/`CompilationMode.Full`、相同结构语料，每个场景三轮。这里的 parse＋transform 包含 JetBrains 增量解析、不可变转换、结构 Guard 与表格稳定器。

| 场景 | 三轮 streaming parse＋transform P95 | 门禁 | 判定 |
|---|---:|---:|---|
| 1K structural / chunk16 / 16ms | 9.689 / 10.663 / 9.886ms | ≤16ms | 通过 |
| 10K structural / chunk48 / 16ms | 23.751 / 21.372 / 20.636ms | ≤32ms | 通过 |
| 50K structural / chunk48 / 8ms | 45.134 / 45.608 / 46.307ms | ≤100ms | 通过 |

50K Complete 完整规范解析为 535–556ms，超过既有 ≤250ms 目标。10K integrated source-to-render P95 约 239–267ms，50K frame overrun 仍明显；诊断显示 parser 活动尾窗已经有界，剩余主要是既有 DrawPhase/Compose 长文本展示成本。本轮不以降低输入频率、延迟发布或错误结构换取更好数字。

## Gate 判定

通过：

- fenced/indented code、loose list 和嵌套容器在增量与 Complete 间结构一致；
- 已闭合结构的 Complete diff 为 0 次 DifferentType、ContainerStructureChanged 和历史 Removed＋Inserted；
- 当前 revision 发生不一致时在发布前纠正，终止意外纠正为 0；
- 新容器 child 局部追加，历史内容不重播或重挂；
- Pixel 3a/API 26 功能、R8、lint 和设备测试；
- 1K/10K/50K 结构 parse＋transform 绝对门禁；
- 两次 Normal、Slow、Paused 共 4,032 帧逐帧录屏门禁。

未关闭：

1. 50K Complete 完整解析 ≤250ms；
2. 10K/50K integrated DrawPhase source-to-render 和 frame overrun；
3. 120Hz 二级门禁；
4. 既有 500-cell、行内公式 baseline、资源 Reset 内存与 API 26 DynamicLayout 像素风险。

因此本子阶段可判定为“Pixel 3a 60Hz 结构终态稳定性通过”，整体迁移阶段继续保持 `Verification`，不宣称生产性能最终验收完成。

## 当前交接

- 分支：`feature/streaming-structure-presentation-stability`；
- 最新实现提交：`836ce7b`；
- 本地原始证据：`build/validation/structure-stability/836ce7b/`（Git 忽略）；
- 下一步：在 120Hz 真机复跑结构录屏与 motion 门禁，并将 50K Complete、DrawPhase 长文本帧成本继续作为独立性能任务处理。

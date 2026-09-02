# 文本选择与复制基础能力验证报告

- Status：Verification（Pixel 3a 60Hz、API 26 与 50K 全文后端门禁通过；120Hz 及既有独立性能债未关闭）
- Date：2026-08-30
- Mode：Local-first
- Branch：`feature/text-selection-and-copy-foundation`
- Baseline：`61a5094`
- Implementation：`f4a6f64`
- ADR：[`0015-text-selection-and-copy-foundation.md`](../decisions/0015-text-selection-and-copy-foundation.md)

## 结论

文本选择已经成为正式库能力，而不是示例页面外围的临时 `SelectionContainer`。实时页面按 Block 语义建立选择区域：连续 Paragraph、Heading 和 Unsupported 可以跨 Block 选择；List、BlockQuote、CodeBlock 分别独立；表格、图片、块公式和包含行内对象的专用 DrawPhase 文本不进入原生拖动选区。列表 marker、代码语言标签和复制按钮被明确排除。

选择开始会冻结当前展示 revision 和资源呈现状态，并将自动跟随切换为 PausedByUser。Session、输入 revision、parser 与 Complete 继续推进；隐藏 revision 不触发 DocumentPresented、资源请求或动效，已经运行的图片/公式请求若在选择期间完成，只保留一个 latest-wins 待提交结果。清除选择时只展示最新状态并提交仍有效的资源结果，不补播中间 revision 和 Reveal，阅读锚点保持，Follow 不自动恢复。

`markdown-core` 新增平台无关语义序列化，全文 snapshot 同时保存 plain text 与同 revision 的原始 Markdown source。库只提供固定 revision 的全文选择组件，宿主负责 Sheet、Dialog 或页面。Pixel 3a Release-like 三轮对照证明 Compose 原生 50K 候选 P95 为 255.01ms，超过 250ms；统一 TextView 路径为 171.66ms，通过门禁，因此公共 API 不变且不按长度动态切换。

## 能力边界

| 内容 | 实时选择 | 全文语义 |
|---|---|---|
| Paragraph / Heading / Unsupported | 相邻 Block 共用选区 | 语义文本 |
| List / Task List | 整个列表独立选区；marker 不进入 | 规范 marker 与嵌套缩进 |
| BlockQuote | 引用独立选区；侧线不进入 | 每行 `> ` 前缀 |
| CodeBlock | 代码独立选区；语言与按钮不进入 | 原始代码 |
| Table | Excluded；保留 Markdown/TSV 回调 | TSV |
| Image | Excluded；保留宿主点击回调 | alt，缺失时 destination |
| Inline / Block Math | Excluded | 原始 LaTeX |
| ThematicBreak | Excluded | 忽略 |
| 自定义 renderer | 默认 Excluded | 由对应领域 Block 决定 |

DrawPhase 与 ExactMask 声明 `ComposeNative`；DynamicLayout、TextView alpha span 和行内对象专用自绘路径声明 `Unsupported`。后端在流式期间保持固定，选择能力不会触发自动切换。

## 流式状态语义

1. 第一个 SelectionState 报告非空文本时，捕获当前 `MarkdownDocumentState` 和 `MarkdownSelectionSnapshot`；
2. RevealLedger 仅结清当前区域，避免半透明文字与系统选择背景叠加；
3. 可见文档保持冻结 revision，最新输入和解析状态继续推进；
4. 图片与公式完成结果在选择期间不改变可见资源状态和几何，只保留当前请求的最新有效结果；
5. “选择更多文本”回调只在宿主提供入口时出现，并始终携带冻结 snapshot；
6. Clear 后生成一次无动画 presentation，直接切到唯一最新 revision；
7. RevealLedger 不重播隐藏 revision；GeometryState 保持阅读锚点；Follow 保持 PausedByUser；
8. Reset 或 sessionId 变化立即清除 selection、snapshot、冻结状态和失效的资源提交；同 session 的 Complete/Cancel 不打断用户选择。

## 自动化与设备验证

### Host

- `markdown-core` 语义序列化覆盖普通文本、有序/无序/任务列表、嵌套缩进、引用、代码、表格 TSV、图片、公式、Unsupported、Unicode、CJK 和 RTL；
- `markdown-compose` 覆盖选择区域分组、后端能力、inline object 排除、冻结/恢复、固定 snapshot、“选择更多文本”单次回调、Reset 和 20/64/200ms cadence；
- RevealLedger 区域结清与 FollowController 选择接管测试通过；
- Compose BOM 2026.08.00 / Foundation 1.12.0 下 Core、Compose 与 App JVM、Android test 源码和 Macrobenchmark 编译通过。

### Pixel 3a / Android 12 / API 32 / 60Hz

- 文本选择定向 7/7：DrawPhase 长按按实际触点命中单词、展示 revision 冻结、Clear 后只显示最新、图片/块公式排除、系统 Copy 精确内容、50K snapshot/全文组件、异步图片几何冻结，以及链接短按/长按所有权均通过；
- 完整 Compose 55/55、示例 App 13/13；既有 Reveal、Geometry、Follow、资源和宿主交互无回归；
- 选择期间程序滚动停止，清除后 Follow 保持 PausedByUser 的状态机单测通过；
- 示例 App 使用宿主 `ModalBottomSheet` 展示固定 snapshot，库模块没有引入 Material Sheet、Dialog、Activity 或导航依赖。

### Pixel 3a 录屏验收

- 验收提交：`ac6bef6`；设备为 Pixel 3a、Android 12 / API 32、1080×2220、60Hz；
- 固定链路：普通阅读 → 长按代码正文 → 原生选区、拖拽手柄和系统文本菜单 → 点击“选择更多文本” → 宿主 `ModalBottomSheet` 展示固定 revision 237 的全文快照；
- 系统菜单在同一选区中同时保留“翻译”“复制”“全选”，并只在宿主提供回调时追加“选择更多文本”；代码语言标签与复制按钮未进入选区；
- 全文弹层出现后，背景 Markdown 保持原阅读位置；未观察到选区消失、重复语义、错误点击派发、视口跳动或崩溃；
- 原始录屏保存在未跟踪本地目录 `build/validation/text-selection/csm-text-selection-acceptance-scripted.mp4`，时长 9.096s，SHA-256：`130ff198a20bf6465a8ccb7a6edcd3a726a966955faac09d216c4db97fc8983a`；
- 逐帧联络图保存在同目录 `csm-text-selection-acceptance-scripted-contact-sheet.png`，SHA-256：`6481c8744c9e4c13eac496896a0cb93c0088ebd4e411fde6fe4022a5f1f82c77`。原始媒体不进入 Git，报告只固化设备、提交、哈希和验收结论。

### API 26 AVD

- 文本选择定向 7/7；按触点长按选择、排除节点、精确系统 Copy、资源冻结、链接手势和统一全文 TextView 在最低版本运行；
- 排版、RTL、链接与复制定向 5/5，两个 parser 与 Highlights smoke 1/1；
- 系统可选择 TextView 保留 Copy / Select All，RTL 方向由宿主 Compose LayoutDirection 映射；
- Foundation 1.12 与新增文本菜单 API 在 minSdk 26 编译和设备运行路径成立；
- `assembleR8Smoke` 通过，minified APK 在 API 26 冷启动成功且进程保持存活。

## 50K 全文选择后端门禁

相同 Pixel 3a、同一 Release-like APK、CompilationMode.Full、50,000 UTF-16 字符、三轮：

| 候选 | 三轮 first layout | P95 | ≤250ms | 决策 |
|---|---:|---:|---:|---|
| Compose `BasicText + SelectionContainer` | 182.13 / 183.86 / 255.01ms | 255.01ms | 失败 | 保留为 ignored benchmark reference |
| 只读 selectable TextView | 153.29 / 155.88 / 171.66ms | 171.66ms | 通过 | 统一默认 |

Compose 候选同时出现明显更高的首次布局长帧；选择 TextView 不是按长度或设备动态切换，而是全文组件的单一实现。实时 Markdown 页面仍使用 Compose SelectionState 与 DrawPhase，不受该后备决策影响。

50K 语义 snapshot 在 Pixel 设备测试中通过 P95 ≤50ms 断言；全文组件无 ANR/OOM。Debug instrumentation 的 UI 测量只作为 1,000ms watchdog，正式 250ms 判定只使用 Release-like Macrobenchmark。

## 性能回归说明

选择编排已避免两类无损开销：关闭选择时直接走原有 Block 渲染路径；选择未发生时不再为每个 revision 预先遍历整组 Block 构造 Reveal settle ID。所有正式对照均在同一 Pixel 3a、Thermal Status 0、Release-like APK 下运行三轮并取中位数。

| 场景 | `61a5094` parse / source-to-render P95 | 当前 parse / source-to-render P95 | 相对变化 | 判定 |
|---|---:|---:|---:|---|
| 1K，选择关闭 | 2.038 / 42.924ms | 2.021 / 44.388ms | -0.8% / +3.4% | 通过 5% 线 |
| 10K，选择关闭 | 2.722 / 46.911ms | 2.687 / 45.986ms | -1.3% / -2.0% | 通过 5% 线 |
| 1K，默认启用且未发生选择 | 2.038 / 42.924ms | 1.860 / 42.739ms | -8.7% / -0.4% | 通过 5% 线 |
| 10K，默认启用且未发生选择 | 2.722 / 46.911ms | 2.683 / 47.699ms | -1.4% / +1.7% | 通过 5% 线 |

最初的常驻 `SelectionContainer` 版本在 10K 默认启用场景得到 51.684ms 中位 source-to-render，相对基线 +10.2%，因此被否决。最终实现只保留低成本长按探测；用户真实长按后，才为当前区域安装 `SelectionContainer`，使用该区域临时布局注册表将触点映射为全局 `TextRange`，再交给官方 `SelectionState.select()`。这既保留按触点命中、系统 handles/toolbar 与跨 Block 选择，也使未发生选择的 10K 回到 +1.7%。普通 revision 不预先遍历区域构造 Reveal settle ID，也不向每个区域写 Compose snapshot state。现有 integrated `frameOverrun` P99 风险继续归因于 DrawPhase，不纳入本阶段非 DrawPhase 通过判定。

## Gate 判定

通过：

- 两级选择公共 API、Block/后端能力边界和自定义 renderer 默认 Excluded；
- 语义 plain text 与同 revision Markdown source；
- 流式冻结、latest-only 恢复、无动画积压和 Reset 清理；
- Follow 接管且清除后不自动恢复；
- Pixel 3a/API 26 选择兼容与全量 Pixel 回归；
- Pixel 3a 原生选区、系统菜单与宿主全文弹层录屏链路；
- 50K snapshot ≤50ms、TextView 首次布局 P95 ≤250ms；
- 库不持有全文容器、导航或系统页面。

未关闭：

1. 120Hz 二级门禁；
2. 既有 500-cell 表格性能；
3. JetBrains 50K 单长段落/Complete；
4. 普通 DrawPhase integrated 长文本与 motion-only 部分 P99；
5. API 26 DynamicLayout reference 中间帧像素差异。

因此文本选择与复制子阶段在 Pixel 3a/API 26 上功能成立；整体迁移继续保持 `Verification`，不宣称最终生产性能验收完成。

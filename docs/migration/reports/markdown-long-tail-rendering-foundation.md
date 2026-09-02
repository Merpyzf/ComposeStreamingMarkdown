# Markdown 长尾渲染基础验证报告

- Status：Verification（功能、KaTeX 与兼容门禁通过；表格性能、10K parser 相对回归和精确行内基线未通过/未关闭）
- Date：2026-08-29
- Mode：Local-first
- Branch：`feature/markdown-long-tail-rendering-foundation`
- Baseline：`46a0381`
- ADR：[`0009-markdown-long-tail-rendering-foundation.md`](../decisions/0009-markdown-long-tail-rendering-foundation.md)

## 结论

本轮已将 GFM 表格、独占段落图片和四类常见数学定界符接入正式 parser、不可变文档、递归 diff、Renderer Registry 和示例 App。`DrawPhaseTextRevealBackend`、16/32ms presentation cadence、Reveal 时间线与 FollowController 均未改变；资源首帧显示 fallback，文档和语义不会等待网络或 KaTeX，因此没有引入打字机效果或动画展示积压。

功能实现可以保留。Pixel 3a 上表格、图片、行内/块级数学、语义和资源生命周期测试全部通过；API 26 的新增长尾能力也通过。KaTeX 冷启动与预热门禁已经通过。普通 Markdown 的 1K/10K source-to-render 仍远低于 100ms，但 10K parser P95 三轮中位相对旧基线上界增加 14.1%，未满足“非 DrawPhase 开销不退化超过 10%”。阶段仍保持 Verification：行内公式 1px baseline 矩阵尚未关闭，100/500-cell 首次呈现与 500-cell 横向滚动已有正式数据但未达门禁，资源 Reset 内存和 120Hz 也尚未形成完整数据。

## 已实现范围

### 模型、解析与流式收敛

- 新增 Table/Row/Cell、Image、Math Block 与 inline math object；
- Inline 分离 source、layout 和 semantic UTF-16 range，公式布局为一个 `U+FFFC`，语义为完整原始 LaTeX；
- `MarkdownParseFeatures` 默认启用 table、block image 和 chat-compatible math；
- `MarkdownParseLimits` 默认限制 2,000 cells、64 columns、256 expressions 和 16,384-character expression；
- JetBrains 与 commonmark 都支持 GFM table、独占图片和 `$...$`、`$$...$$`、`\(...\)`、`\[...\]`；
- 数学状态机跳过 code、转义和 link destination，并避免把 `$5 and $10` 识别成公式；
- 无数学候选的严格 Append 会话只扫描新后缀和一个字符的定界符边界；一旦发现候选即回到完整状态机，Complete 始终执行完整扫描，避免普通文本每个 revision 重扫累计源码；
- 逐字符流式文档在 Complete 后与全新规范解析结果相等；
- 表格/公式超限均输出完整源码 fallback；commonmark 自身的 maxCells 异常不会向宿主泄漏；
- 新表格行只插入对应 Row/Cell，旧行不替换；cell 严格后缀可继续 TextAppend，结构变化使用 Replaced/StructureSettle。

### Compose 表格

- 80–240dp 列宽，仅真实 layout `AnnotatedString` 参与视觉宽度；semantic text 不会把公式占位等内容错误撑宽；
- viewport 有余量时在未达上限的列之间分配，超宽时建立表格自己的横向滚动；
- 自然宽高共用预布局缓存，只对实际换行 cell 补测；横向轴按列惰性组合，离屏列不进入当前 Compose 绘制树；
- 可见 cell 使用共享行高、固定列宽并只测量一次，row/column 与 traversal semantics 保持行优先阅读顺序；
- Header、对齐、边框、背景、padding 均进入 `MarkdownTheme`；
- 暴露 collection / collection item semantics；
- 复制只派发 `MarkdownTableCopyPayload(markdown, tsv)`；
- 默认最多渲染 500 cells，超过时显示完整源码。

### 图片

- 只有独占图片段落提升为 `ImageBlock`，图文混排保留 alt fallback 和原顺序；
- 默认 `MarkdownImagePolicy.Disabled`，不会产生网络请求；
- `HttpsAllowlist` 拒绝 HTTP、file、content、data、空 host 和未授权 host；
- 私有 Coil loader 使用独立 `ImageLoader`，支持平台静态图片与 SVG，不读写 Coil singleton；
- OkHttp network interceptor 会对重定向后的每次请求复核策略；宿主注入 loader 的重定向安全由宿主负责；
- 16:9 loading 占位，成功后最多按真实比例重排一次，最大高度 420dp；
- error 保留 alt 和重试，点击只回调宿主，语义树只暴露一次 alt。

### 数学与安全

- KaTeX 0.18.4 JS/CSS/fonts 全部保存在 APK，官方 tarball SHA-256 与 MIT LICENSE 已归档；
- 最多两个离屏 WebView，使用 `WebViewAssetLoader` 本地 HTTPS origin；
- 禁止 file/content、外部网络、mixed content、窗口和下载，不使用 JavaScript bridge；
- `trust=false`、`strict=error`、`maxExpand=1000`、`maxSize=10`，LaTeX 通过 JSON 参数传递；
- artifact 包含 bitmap、实测 DOM baseline、尺寸和无障碍文本；宽度上限 2,048px、面积上限 4MP；
- LRU cache 上限 128 项或 16MiB；renderer crash 最多重试一次；Cancel/Reset/close 清理活跃任务和槽位；
- fallback 首帧立即可读，artifact 到达后 120ms 淡入，Reduce Motion 立即完成；错误和超限均继续展示完整 LaTeX。

## 自动化验证

### Host

- Core、parser extensions、JetBrains、commonmark、Compose、Coil 与 App JVM 测试：通过；
- Android 测试源码：通过编译；
- commonmark/JetBrains 的逐字符长尾收敛和低阈值超限 fallback：通过；
- Coil 初始/重定向策略 interceptor：通过；
- 全模块 lint、benchmark 编译与 `assembleR8Smoke`：通过；最终代码的 R8 APK 在 Pixel 3a 冷启动 400ms，进程保持存活，目标进程日志未发现 runtime/WebView error。

### Pixel 3a / API 32 / 60Hz

| 套件 | 结果 |
|---|---:|
| `:markdown-compose:connectedDebugAndroidTest` | 33/33 |
| `:markdown-math-katex:connectedDebugAndroidTest` | 3/3 |
| `:app:connectedDebugAndroidTest` | 12/12 |
| 合计 | 48/48 |

KaTeX 测试会检查 bitmap 存在足够非透明像素、DOM baseline 位于 artifact 内、等价请求命中同一缓存对象，以及非法 LaTeX 返回 Failure 而不是错误 HTML。最终三轮 Pixel 3a 样本如下：

| 轮次 | 冷启动 | 10 个不同预热公式 P95 |
|---|---:|---:|
| 1 | 616ms | 70ms |
| 2 | 927ms | 71ms |
| 3 | 841ms | 81ms |

三轮冷启动 P95 为 927ms，预热最差 P95 为 81ms，分别通过 ≤1000ms 与 ≤100ms。实现等待一个 browser frame 和最终尺寸安装后的一个 Android display interval；首张公式只等待一个槽，第二槽在资源管线静默 1 秒后再初始化并完整预热。该策略消除了第二个半预热槽和后台 Chromium 争用导致的 104–115ms 尖峰，像素、baseline、错误回退和池上限不变。

### API 26 模拟器

- 新增长尾 Compose 测试、App 12/12 和 KaTeX 功能测试通过；Pixel 专属性能测试按设备型号跳过；
- 全量 Compose 为 32/33：唯一失败是既有 `AndroidDynamicLayoutTextRevealBackendTest` 的最终参考帧边缘差异，7 个像素最大偏差 14/255；默认 DrawPhase 与本轮新增 renderer 不涉及该路径；
- 不降低既有像素标准，也不把该失败归因给表格、图片或公式。

## 人工检查

Pixel 3a 示例确认：

- 表格 header、cell、边框和横向区域可读；
- allowlist HTTPS 图片加载成功并只发生一次比例重排；
- HTTP 图片被拒绝且保持 alt，允许 host 的失败请求显示重试；
- 行内 `E = mc²` 与块级积分公式从 LaTeX fallback 收敛到完整 KaTeX 图像，没有空白帧；
- 资源高度变化后 Following 继续落底；主动上滑进入 PausedByUser 后，图片/公式完成不会抢回阅读位置。

## Release-like 性能证据

新增 `LongTailBenchmarkActivity` 和三项 Macrobenchmark。由于当前 AGP 在 `connectedBenchmarkAndroidTest` 设备枚举阶段触发 `path=null`，本轮使用相同 benchmark/app APK 直接通过 Android instrumentation 执行；测试逻辑、`CompilationMode.Full`、FrameTimingMetric 和 MemoryUsageMetric 均未改变。

| 场景 | 三轮 source-to-present | P95 / 门禁 | frameOverrun P95 / P99 | managed heap median | 判定 |
|---|---:|---:|---:|---:|---|
| 100 cells / 10×10 | 143.4 / 174.7 / 148.6ms | 174.7 / ≤100ms | 58.6 / 113.7ms | 10.9MiB | 失败，P95 高 74.7ms |
| 500 cells / 50×10 | 274.6 / 290.2 / 273.6ms | 290.2 / ≤250ms | 59.2 / 153.6ms | 20.9MiB | 失败，P95 高 40.2ms |
| 500 cells 横向滚动 | 初始布局在测量区间外 | — | 13.6 / 18.6ms，目标 ≤0 / ≤4ms | 25.2MiB | 失败 |

无损优化过程把 500-cell 首次 P95 从 436.1ms 收敛到 290.2ms，并将 managed heap median 从约 32.0MiB 降到 20.9MiB。优化包括：移除 semantic text 重复视觉测量、列级惰性组合、宽高共用预布局缓存和纯文本 AnnotatedString 快路径。剩余 overrun 主要出现在首次生成大量 cell，以及快速横向手势令新列进入视口时；继续收敛需要二维可见区域渲染或专用表格绘制后端，不应继续在本阶段做局部参数妥协。

### 普通 Markdown 回归

在同一 Pixel 3a 上复跑 1K/10K `CompilationMode.Full` 场景，每个场景三轮。旧基线来自 `c92534c` 动效阶段：1K parser P95 1.74–1.81ms、source-to-render P95 43.06–45.76ms；10K parser P95 1.74–1.80ms、source-to-render P95 43.93–51.67ms。

| 场景 | 本轮 parser P95（三轮） | 本轮 source-to-render P95（三轮） | 相对旧基线上界 | 判定 |
|---|---:|---:|---:|---|
| 1K single / c1 / 8ms | 1.764 / 2.020 / 1.631ms | 51.08 / 42.73 / 41.49ms | parser 中位 -2.6%，最差 +11.6%；展示中位 -6.6%，最差 +11.6% | 绝对门禁通过；严格全轮 10% 相对门禁未完全关闭 |
| 10K multi / c16 / 16ms | 2.054 / 2.152 / 2.008ms | 53.02 / 45.22 / 48.45ms | parser 中位 +14.1%，最差 +19.5%；展示中位 -6.2%，最差 +2.6% | 展示通过；parser 相对门禁失败 |

两组 source-to-render P95 均小于 100ms，`maximumWaitingRequests = 1`，最终源码长度分别为 1,000/10,000，零丢字、零解析失败。数学候选快速路径已消除普通 Append 的累计全量数学扫描，剩余约 0.25ms 的 10K parser 中位增量不值得在本阶段用脆弱的模型或范围语义换取；作为独立性能债保留。

## 尚未关闭的门禁

1. `BasicText.inlineContent` 已通过功能、Reveal 和语义测试，但 fontScale 1.0/1.3/2.0、LTR/RTL、明暗主题的 1px baseline 数据尚未采集；
2. 100/500-cell 与横向滚动 Release-like 数据已形成，但三项表格性能门禁均未通过；
3. KaTeX 三轮冷启动与预热门禁通过；fallback 首帧、池实例峰值和 cache 峰值仍待补齐；
4. 图片目标尺寸解码与 Reset 后 painter/request 持有量没有独立内存 trace；
5. 1K/10K 专用矩阵已复跑：source-to-render 通过；1K 严格全轮相对门禁未完全关闭，10K parser 中位较旧基线上界高 14.1%，相对门禁失败；
6. 120Hz 二级门禁未执行。

因此本阶段只能声明“长尾功能基础成立”，不能声明“最终生产性能与排版精度验收完成”。

## 当前交接

- 工作分支：`feature/markdown-long-tail-rendering-foundation`；
- 基线：`46a0381`；
- 当前工作树：实现与文档尚未提交；
- 下一步：完成行内 baseline 截图比较与资源 Reset 内存；表格性能另开二维可见区域渲染/绘制后端任务，复用本报告固定基准；10K parser 的约 0.25ms 中位增量作为独立无损优化任务跟踪；
- 120Hz、HTML、行内图片、表格编辑/下载、图片查看器和文本选择继续延期。

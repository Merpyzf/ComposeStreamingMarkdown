# S1 文本渐显功能 PoC 报告

- Date：2026-08-28
- Issue：Local S1 PoC exception（本次用户指令）
- Stage：S1
- Commit：`25fa6ec`
- Swift reference：`95bb755a9b23a1aea8682b9ebc912cb72b176c95`
- Author：Codex

## 状态

- PoC：纯 Compose draw-phase 文本渐显
- 当前状态：功能门禁通过，性能门禁待开始
- 当前结论：Compose draw-phase 功能可行；尚不作最终性能选型
- Compose 分支：`poc/s1-text-reveal`
- Compose 构建基线：`7dd35b8`
- Compose PoC 实现：`4a258fb`
- Compose 功能证据：`25fa6ec`

本报告只覆盖功能可行性。帧稳定性、`frameOverrunMs`、CPU 帧耗时、60/120Hz 表现和长文本压力不在本轮结论范围内。

## 可证伪假设

纯 Compose `BasicText + TextLayoutResult + drawWithCache` 可以在语义和最终布局始终完整的前提下，仅通过 draw invalidation 对齐 Swift 的 500ms 整段渐显和“100ms 启动窗口 + 每组 500ms”的追加渐显行为。

只要任一验收阈值失败，本假设即不成立，并启动 alpha span 或 Android TextView fallback 的针对性 PoC；不以主观观感替代门禁。

## 候选方案

- Candidate A（本轮唯一候选）：纯 Compose draw-phase 范围裁剪与透明度绘制。
- Candidate B（条件候选）：alpha span；仅在 Candidate A 功能失败时启动。
- Candidate C（条件候选）：Android TextView 后端；仅在纯 Compose 路径无法满足功能、语义或稳定性时启动。

## 验证目标

验证 Compose 能否只在绘制阶段读取动画进度，同时满足以下要求：

1. 从首帧开始完成最终文本布局，并向语义树暴露一次完整文本；
2. 新段落以 500ms 整体渐显；
3. 前缀追加时，旧前缀保持完全可见，新后缀按本地化单词与间隔分组渐显；
4. 所有分组在不足 100ms 的窗口内依次开始，每组使用 500ms Swift ease-out；
5. 替换、缩短、非前缀更新和关闭动画时直接显示最终状态；
6. 动画进度变化不触发文本重组或重新布局；
7. Latin、CJK、emoji、组合字符、RTL 和多行文本不产生非法 UTF-16 范围或崩溃。

## 样本、环境与判定阈值

### 样本

- 更新类型：新段落、严格前缀追加、相同文本、替换、缩短、非前缀增长、关闭动画；
- 语言与边界：Latin、简体中文、emoji + skin tone、预组合/分解组合字符、阿拉伯语 RTL、多行换行；
- 时间点：0、50、100、250、500、600ms；
- 文本宽度：280–320dp，用于覆盖单行与换行。

### 环境

- Host：macOS，JDK 21；
- Primary device：Pixel 3a，Android 12 / API 32，1080×2220，60Hz；
- Supplementary device：OPPO PKT110，Android API 36，1216×2640，支持 60/90/120Hz；
- Build：Debug；
- Toolchain：Gradle 9.5.0、AGP 9.3.2、Kotlin 2.2.10、Compose BOM 2026.02.01。

原计划以 OPPO PKT110 作为主设备，但 ColorOS 的 USB 安装确认和 ADB 连接中断使自动化重复运行不稳定。用户于 2026-08-28 明确将主验收设备改为 Pixel 3a。OPPO 首轮完成了 4 个功能用例，自动时钟用例因帧对齐断言失败；后续完整结论以 Pixel 3a 两次 5/5 结果为准。Pixel 3a 只有 60Hz，因此 120Hz 稳定性仍属于下一性能检查点。

### 预先声明的功能阈值

| 指标 | 通过阈值 |
|---|---|
| 语义完整性 | 每个时间点只暴露一次完整最终文本 |
| 稳定前缀 | 0–600ms 前缀区域平均 RGB 差异不高于 0.5 |
| 重组范围 | 进度变化期间 renderer `SideEffect` 计数增量为 0 |
| 布局稳定性 | `onTextLayout` 计数增量为 0；宽、高、行数不变 |
| 绘制驱动 | 进度变化期间 draw 计数增加 |
| 渐显顺序 | 六个时间点的文本暗度单调不减；追加样本相邻检查点严格增加 |
| 完成状态 | 600ms 所有范围 alpha 为 1 |
| 动画关闭 | 0ms 与 600ms 像素完全一致 |
| Unicode 安全 | 所有范围是合法、连续的 UTF-16/字符边界；无崩溃 |
| 自动播放 | Compose 手动测试时钟下从 0ms 单调推进到 600ms |

性能阈值不在本报告中声明，防止把一次功能测试误作后端性能选型。

## Swift 参考行为

参考实现位于 Swift 仓库：

- `ParagraphAnimation.swift`：`fadeInDuration = 0.5`、单词启动窗口比例 `0.1`，以及 cubic ease-out 多项式；
- `NSAttributedString+.swift`：使用本地化按词枚举，并显式补入单词之间及首尾的空白和标点范围；
- `ParagraphView+iOS.swift`：新建段落视图时整体 alpha 从 0 动画到 1；
- `ParagraphUIView.swift`：可见段落更新时按新增尾部范围建立分组动画，并通过 display link 更新透明度。

需要保留一项行为差异记录：当前 Swift UIKit 代码只依据“新文本长度增加”计算尾部动画范围，没有验证旧文本是否真的是新文本前缀。迁移计划明确要求替换和非前缀更新不播放追加动画，因此 PoC 使用更严格的前缀判断。这是有意的安全修正；若未来要求逐 bug 对齐，需要单独决策。

## Compose 实验设计

### 规划层

`PocRevealPlanner` 只接收前后文本、动画开关和 Locale，输出不可变 `PocRevealPlan`：

- `WHOLE_PARAGRAPH`：新段落只有一个完整范围；
- `APPENDED_SUFFIX`：只处理严格前缀追加；
- `NONE`：空文本、关闭动画、相同文本、缩短、替换、非前缀更新或追加点落在组合字符内部。

范围使用 Kotlin/Android 字符串一致的 UTF-16 offset。追加分组使用 `BreakIterator.getWordInstance(locale)`，并把单词之间以及首尾的空白、标点和 emoji 保留为连续分组。追加起点还会通过字符边界迭代器校验，避免切开代理对或组合字符簇。

第 `i` 个分组的启动延迟为 `i × 100ms / groupCount`，因此首组从 0ms 开始，最后一组严格早于 100ms。每组持续 500ms，600ms 时全部完成。

### 绘制层

`DrawPhaseRevealText` 始终把完整最终字符串交给一次 `BasicText` 布局：

1. 通过 `onTextLayout` 保存最终 `TextLayoutResult`；
2. 通过 `getPathForRange()` 为每个渐显范围取得布局路径；
3. 在 `drawWithCache` 中缓存范围路径；
4. 稳定区域使用所有渐显路径的差集一次绘制；
5. 每个新增范围按自己的 alpha 裁剪后绘制；
6. 播放进度只在 draw 回调内读取，不参与 composition 或 layout。

实验类型全部为 `internal`，仅位于 `:app/poc/reveal`，没有建立正式库 API，也没有进入未来 `markdown-core` 边界。

### 示例入口

当前 `:app` 示例页提供：

- 新段落、追加后缀、替换、缩短；
- Latin、CJK、emoji、组合字符、RTL、多行样本；
- 动画开关；
- 0–600ms 手动滑块和自动播放。

## 自动化验证

### 方法

1. JVM 测试验证纯规划逻辑、边界和 Swift 数学参数；
2. Compose 真机测试把播放时间置于六个固定检查点，逐帧抓取节点图像；
3. 测试内独立记录 renderer composition、layout、draw 次数；
4. 对最终语义、布局证据、前缀像素和整图暗度作自动断言；
5. 六张关键帧写入设备应用外部文件目录，测试通过后再归档到仓库；
6. lint 作为代码与 Android 基线检查，不把版本升级提示当作本 PoC 失败。

### 已完成

| 验证项 | 结果 | 证据 |
|---|---|---|
| Debug Kotlin 编译 | 通过 | `:app:compileDebugKotlin` |
| JVM 规则测试 | 10/10 通过 | `PocRevealPlanTest` |
| Android 测试源码编译 | 通过 | `:app:compileDebugAndroidTestKotlin` |
| Android lint | 通过 | 0 errors，12 个既有基线/版本提示类 warnings |
| Compose 真机套件 | 5/5 通过 | Pixel 3a / Android 12 / API 32；其中 PoC 用例 4/4 |
| 关键帧证据用例 | 通过 | Pixel 3a 手动 instrumentation 复跑 1/1 |
| 设备覆盖 | 通过 | Pixel 3a 主验收；OPPO PKT110 补充验证 |

JVM 测试已覆盖：范围连续性、间隔保留、UTF-16 边界、500ms 时长、100ms 启动窗口、替换/缩短策略、动画关闭、Swift easing 数值及 Unicode 样本。

### 真机功能结果

| 验收项 | 结果 |
|---|---|
| 0/50/100/250/500/600ms 暗度递进 | 通过，相邻检查点严格增加 |
| 完整最终语义且不重复 | 通过 |
| 旧前缀全程完全可见 | 通过，前缀区域像素差异满足阈值 |
| 动画期间 renderer 不重组 | 通过，`SideEffect` 计数无增量 |
| 动画期间文本不重排 | 通过，首帧截图预热后 `onTextLayout` 无增量，宽/高/行数不变 |
| draw phase 持续刷新 | 通过，draw 计数增加 |
| 600ms 最终状态 | 通过，所有范围 alpha 为 1 |
| Unicode/CJK/emoji/组合字符/RTL/多行 | 通过，无非法范围、崩溃或缺字 |
| 关闭动画 | 通过，0ms 与 600ms 像素完全一致 |
| 自动播放测试时钟 | 通过，单调推进并在截止后的首个显示帧精确到 600ms |

测试过程中得到两项需要保留的方法学观察：

1. `animate` 协程从首个动画帧建立时间原点。OPPO 首轮在名义 600ms 采到 592ms，下一帧到达 600ms；这属于帧量化，不影响手动 600ms 时所有范围完全可见。最终测试要求截止采样位于一个 60Hz 帧内，并在下一帧精确完成，不以宽松误差替代完成断言。
2. `captureToImage()` 第一次执行可能触发一次截图夹具初始化测量。重组/重排计数因此以 0ms 首帧截图之后为基线，严格检查 50–600ms 的动画期增量。

### 关键帧证据

六张 PNG 均为 880×190，来自 Pixel 3a 上同一个追加文本节点：

| 时间 | 证据 | 观察 |
|---:|---|---|
| 0ms | [append-000ms.png](assets/s1-text-reveal/append-000ms.png) | 仅稳定前缀可见 |
| 50ms | [append-050ms.png](assets/s1-text-reveal/append-050ms.png) | 首批后缀分组开始显现 |
| 100ms | [append-100ms.png](assets/s1-text-reveal/append-100ms.png) | 全部分组均已启动 |
| 250ms | [append-250ms.png](assets/s1-text-reveal/append-250ms.png) | 后缀保持分组透明度差异 |
| 500ms | [append-500ms.png](assets/s1-text-reveal/append-500ms.png) | 首批分组完成，末组接近完成 |
| 600ms | [append-600ms.png](assets/s1-text-reveal/append-600ms.png) | 最终文本完整显示 |

## 当前风险与下一检查点

功能门禁通过后，以下问题仍是开放风险：

1. 高频 draw invalidation 的 `frameOverrunMs`、CPU/GPU 成本和内存表现尚未测量；
2. Pixel 3a 只覆盖 60Hz，120Hz 稳定性需要另一台适合自动化的高刷设备；
3. `ClipOp.Difference` 与范围路径在更多 GPU、字体和 Android 版本上的边缘质量仍需兼容性抽样；
4. 分组数量增长后，多次范围裁剪和整段重复绘制的 CPU/GPU 成本；
5. 选择高亮与未来 inline 多样式绘制如何和自定义 draw 后端协作。

真机功能通过只能得出“Compose draw-phase 功能可行”。之后必须建立独立性能检查点；在性能数据出来前，不进入最终后端选型，也不启动 alpha span 或 TextView fallback。

## 决策

Candidate A 通过功能 PoC，可以标记为“Compose draw-phase 功能可行”。下一检查点进入独立性能验证；在性能数据形成前，不将其升级为正式后端选型，也不启动 alpha span 或 TextView fallback。

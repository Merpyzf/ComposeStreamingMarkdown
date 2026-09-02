# ADR 0007：Markdown 标题排版与列表语义布局

- Status：Accepted
- Date：2026-08-29
- Extends：[`0006-markdown-parser-rendering-foundation.md`](0006-markdown-parser-rendering-foundation.md)
- Evidence：[`markdown-parser-rendering-foundation.md`](../reports/markdown-parser-rendering-foundation.md)

## 背景

正式 Markdown 链路接入后，Pixel 3a 示例暴露出四个可复现问题：H1 缩放字号后仍继承正文固定行高并产生单字孤行；有序列表 marker 在 `ContentOrRtl` 正文中显示为 `.1`；列表直接显示源码 marker 且嵌套缩进重复累加；“回到最新”浮层覆盖 Markdown 内容。

这些问题不是示例文案特例。标题、列表语义、RTL 和宿主滚动操作区都属于长期公共边界，需要在正式模型、主题和 renderer 中解决，同时保持 DrawPhase 渐显与滚动所有权状态机不变。

## 决策

1. `MarkdownTheme` 保留 H1–H6 比例，并新增独立标题行高与换行策略。默认行高为缩放后字号的 `1.25` 倍，换行使用 `LineBreak.Heading`；正文段落策略不受影响。
2. 标题不使用动态缩字。宽度、字体、密度或 fontScale 变化只触发正常重排，不生成新的 RevealIntent；alpha 帧仍只重绘。
3. `ListItemBlock` 将原始 marker 明确命名为 `sourceMarker`。它是 parser 元数据，不是视觉输出；JetBrains 与 commonmark adapter 都必须完整保存。
4. 列表视觉 marker 由父 `ListBlock` 统一生成：有序列表使用 `startNumber + itemIndex`，无序列表按深度循环 `• / ◦ / ▪`，任务状态优先显示 `☑ / ☐`。
5. `MarkdownListItemPresentation` 向默认及自定义 ListItem renderer 提供列表类型、item index、实际序号、嵌套深度、任务状态、source marker、最终 marker 和共享 gutter 宽度。第三方 parser 类型不进入该接口。
6. 同一 ListBlock 使用一个缓存的 `TextMeasurer` 计算最宽 marker，gutter 至少为 `24dp`；正文侧固定保留 `8dp` 间距。marker 测量只随列表结构、主题、字体、密度或方向相关输入变化，动画帧不重新测量。
7. 嵌套列表不再额外叠加固定 padding。普通 marker 的每层自然增量为 `24dp + 8dp = 32dp`；多位序号只扩展当前 ListBlock 的共享 gutter。
8. marker 文本方向固定为 LTR。父 Row 继续遵循页面布局方向，因此 RTL 只改变 gutter 所在侧，不反转数字与句点。
9. 仅 `sourceMarker` 变化不属于视觉结构变化，不增加 contentVersion，也不触发替换动画；列表类型、起始序号和任务状态变化仍产生结构替换。
10. 示例 App 将“回到最新”从 LazyColumn 浮层改为独立底部操作区。首次从 Following 开始拖动时不改变 viewport；进入 `PausedByUser` 后显示并锁存占位，经过后续 `UserInteracting` / `ReturningToLatest` 保持，回到 `Following` 或 `Disabled` 后移除。
11. 本决策不修改 `DrawPhaseTextRevealBackend` 默认值、500ms/100ms 渐显时间线、parser 选择、StreamingMarkdownSession、FollowController 阈值、final flush 或滚动轨迹。

## 选择依据

- Pixel 3a 上示例 H1 从“最后单独一字”收敛为两条视觉接近的行，标题基线、CJK/Latin 混排和正文间距稳定；
- 320dp、393dp、600dp 与 fontScale 1.0/1.3/2.0 的自动化布局检查均无单字尾行、裁切或行重叠；
- LTR/RTL、两位/三位序号、三层嵌套和任务列表测试确认 marker 语义、方向和正文起点；
- Pixel 3a 完整 Compose 31/31、App 11/11 通过，API 26 排版定向测试 4/4 通过；
- 1K/10K Release 回归中 parse P95 与 source-to-render P95 均未相对既有上界退化 10%。

## 后果

### 正向

- 标题字号、行高和换行策略成为可配置、可测试的主题能力；
- parser 源码信息与视觉语义分离，宿主切换 `-`、`*`、`+` 不会制造无意义动画；
- ListBlock 负责兄弟项对齐，自定义 renderer 仍可获得完整语义上下文；
- RTL、多位序号和嵌套缩进不再依赖源码字符串碰巧可用；
- 滚动操作区不再遮挡 Markdown，也不会在手势与返回动画中反复改变 viewport。

### 成本与限制

- 当前标题策略依赖 Compose/平台行分割能力；API 26 已定向通过，但更多字体仍需扩展矩阵；
- 每个 ListBlock 在结构或排版输入变化时需要测量 marker；超大列表后续可增加分层缓存，但不得在动画帧测量；
- 不同 ListBlock 独立计算 gutter，因此跨列表正文起点不承诺一致；
- 正文高质量换行、文本选择、表格、图片和数学公式不属于本决策。

## 被否决方案

- 为避免孤行动态缩小标题：流式期间会产生可见字号跳变；
- 直接绘制源码 marker：无法保证连续编号、任务优先级和主题一致性；
- 给每个嵌套层级再加固定 20dp padding：会与 marker gutter 重复累加；
- 依赖 `ContentOrRtl` 自动推断数字 marker：弱方向字符会导致句点反转；
- 继续使用覆盖式“回到最新”浮层：会遮挡代码、列表和正在阅读的尾部内容。

## 后续条件

- 新列表能力必须扩展 `MarkdownListItemPresentation` 或容器语义，禁止退回 source marker 驱动视觉；
- 自定义字体和大字号发布前应复跑现有宽度/fontScale/RTL 矩阵；
- DrawPhase 长文本帧风险和 parser 默认选择继续按既有门禁独立处理，不由本 ADR 改写。

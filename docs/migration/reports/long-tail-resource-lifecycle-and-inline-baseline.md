# 长尾资源生命周期与行内公式基线验证报告

- Status：Verification（Pixel 3a 60Hz 与 API 26 的本阶段功能、内存、基线和 5% 性能门禁通过；120Hz 及既有独立性能债未关闭）
- Date：2026-08-30
- Mode：Local-first
- Branch：`feature/long-tail-resource-lifecycle-and-layout-precision`
- Baseline：`561b397`
- Implementation evidence：`ec58f72`、`0c60c00`、`193cb93`、`beffafa`
- ADR：[`0014-long-tail-resource-lifecycle-and-inline-baseline.md`](../decisions/0014-long-tail-resource-lifecycle-and-inline-baseline.md)

## 结论

资源请求现在以 Scope＋session＋Block＋localId＋generation 唯一标识，并由外置 `MarkdownResourceLifecycleState` 与不可变文档同步。Reset、Cancel、Block 删除、版本替换、Retry 和 renderer 离场可以精确取消所属请求；两个 Slot 共享 Coil/KaTeX 后端时，相同 BlockId 不会互相误取消。异步结果在提交前重新校验完整 RequestId，陈旧图片、旧 Retry 和旧公式 artifact 均不能覆盖当前内容。

图片首个请求已改为使用真实占位 Frame 的像素尺寸，只有解码结果不足以覆盖真实比例后的最终 Fit Frame 时才允许一次重载。KaTeX 活跃任务不再以 BlockId 为键；取消正在执行 JavaScript 的请求会销毁槽并异步补建，缓存仍可跨 Reset 复用，宿主可以显式清缓存或最终关闭 renderer。

原 `BasicText.inlineContent` 候选在 Pixel 3a 上出现约 2.14px 的高公式顶部越界，因此按预案启用了专用 `InlineObjectDrawPhaseBackend`。新后端使用一份最终 TextLayoutResult、精确 placeholder 与父行 baseline 绘制公式，正式矩阵的 baseline 误差均不超过 1px，artifact 上下边界位于所在行内。普通文本默认 DrawPhase、500ms Reveal、FollowController 和 GeometryState 语义均未改变。

Pixel 3a 同机三轮性能对照中，1K parse/source-to-render 中位相对 `561b397` 为 +2.9%/-3.7%，10K 为 +1.1%/+4.3%，均通过 5% 门禁。两组最终字符零丢失、最大等待解析请求为 1；managed heap 中位数未增长。

## 实现范围

### 资源身份与 LifecycleState

- `MarkdownResourceScopeId`：一个 Markdown presentation 的独立边界；
- `MarkdownResourceOwner`：Scope、session、BlockId、稳定 localId；
- `MarkdownResourceRequestId`：Owner＋generation，generation 只在资源输入、样式、目标尺寸或 Retry 变化时增加；
- Block/inline object 移除、内容版本变化、Reset/session 变化、Cancel/Failed 和 Document 离场精确取消；
- Complete 保持请求；Cancel/Failed 不为新资源启动后端，已提交内容继续显示；
- 双 Slot 独立 LifecycleState，共享宿主持有的 ImageLoader/KaTeX renderer；
- 纯文本 revision 没有活跃资源时不遍历整棵文档构建 BlockId 集合。

### 图片

- `MarkdownImageRequest` 携带 RequestId、contentVersion、实际 target width/height；
- Coil 请求按完整 Request 稳定 remember，回调与 Retry 结果提交前检查 RequestId；
- 初次 decode target 与真实 16:9 占位 Frame 误差不超过 1px；
- 真实比例导致 Frame 变化且已有 decode 不足时只重载一次，第二次成功不再创建第三个请求；
- Success 增加可选 decoded width/height 诊断；不暴露 Bitmap、Painter 或 Coil 类型；
- 图片点击、独立重试、几何一次提交和宿主查看边界保持原契约。

### KaTeX

- active jobs、取消与陈旧结果校验全部使用完整 RequestId；
- 两个 Scope 使用相同 BlockId 时取消一个不会影响另一个；
- 被取消的执行中 WebView 槽销毁后补建，不会读取前次 JavaScript 结果；
- renderer process 崩溃仍最多重试一次；
- LRU 继续限制为 128 项/16MiB，WebView 上限保持 2；
- `clearMemoryCache()` 清空 cache 而不使已经返回的 artifact 失效；`close()` 才执行最终释放；
- 低基数 diagnostics 覆盖活跃/等待、WebView、补建、取消、陈旧结果和 cache。

### 行内公式

- 候选 BasicText 路径保留为历史对照，但未通过正式行边界 Gate；
- 专用后端只接管存在 inline object 的文本 Block；
- 一份 TextLayoutResult 同时决定换行、placeholder、父行 baseline 和 Reveal path；
- 文本和公式在 draw phase 合成，公式按其 rendered range 原子应用 Block/Append alpha；
- fallback→artifact fade-through 只更新绘制 alpha，artifact 首次到达最多重排一次；
- 父节点独占完整语义，bitmap/WebView 不重复暴露可访问性内容。

## 自动化与设备验证

### Host

- `markdown-compose` 与 `markdown-image-coil` JVM 回归通过；
- KaTeX Android test 源码、App Debug、Macrobenchmark 编译通过；
- 全量 `test`、`lint`、Debug assemble、R8 smoke 与最终 diff check 通过；
- 生命周期单测覆盖跨 Scope/session 隔离、Block 删除、Reset、Cancel、Complete、同 Owner generation 替换和 renderer 变更。

### Pixel 3a / Android 12 / API 32 / 60Hz

- Compose 48/48、App 13/13、KaTeX 7/7；
- 图片真实 Frame 与一次 retarget、陈旧回调、Cancel fallback 和稳定 inline math 不重启通过；
- 真实 KaTeX baseline 覆盖 Latin/CJK、LTR/RTL、明暗主题、fontScale 1.0/1.3/2.0、上下标/分数/积分/求和，误差 ≤1px 且无行裁切；
- KaTeX 冷启动 474ms；10 个预热公式为 61/58/71/62/57/61/61/61/72/55ms，P95 72ms，通过 ≤1000/≤100ms；
- 同一资源集预热后 20 次生成→Reset，managed heap 额外保留 320B，无单调增长；末态 active=0、waiting=0、WebView=1、cache=4 项/161,828B；
- cache 与 WebView 均低于 128 项/16MiB、2 实例上限。

### API 26 AVD

- Markdown 富渲染与本阶段生命周期/图片/baseline 定向矩阵 14/14；
- KaTeX 兼容与真实 baseline 用例通过；Pixel 专属性能/内存 2 项按设备条件跳过；
- LTR/RTL、fontScale、fallback/artifact 边界和取消路径通过；
- minified R8 APK 冷启动约 355ms，并显示 `R8_SMOKE_OK`。

## Pixel 3a 同机性能对照

当前提交与临时 detached `561b397` 工作区使用同一 Pixel 3a、Thermal Status 0、Release-like APK、相同 Macrobenchmark 语料与三轮采样。基线工作区仅补入测试模块的 Kotlin stdlib 解析约束，使 AGP 可以安装被测 APK；运行时代码未改变。该修复已正式记录在 `193cb93`。

| 场景 / 指标 | `561b397` 三轮 | 当前三轮 | 中位变化 | 门禁 |
|---|---:|---:|---:|---:|
| 1K parse＋transform P95 | 2.084 / 1.980 / 1.792ms | 2.038 / 1.970 / 2.204ms | +2.9% | 通过 ≤5% |
| 1K source-to-render P95 | 45.241 / 44.026 / 44.577ms | 42.741 / 43.335 / 42.924ms | -3.7% | 通过 ≤5% |
| 1K peak managed heap | 55.146 / 54.869 / 55.397MB | 50.734 / 55.392 / 55.004MB | -0.3% | 无增长 |
| 10K parse＋transform P95 | 2.693 / 2.569 / 2.744ms | 2.729 / 2.679 / 2.722ms | +1.1% | 通过 ≤5% |
| 10K source-to-render P95 | 48.689 / 41.782 / 44.961ms | 52.850 / 43.432 / 46.911ms | +4.3% | 通过 ≤5% |
| 10K peak managed heap | 55.181 / 54.718 / 55.132MB | 55.508 / 53.855 / 54.774MB | -0.7% | 无增长 |

两组 `maximumWaitingRequests = 1`、`receivedSourceLength == finalSourceLength`、解析失败为 0。纯文本热路径在无活跃资源时跳过生命周期 Block 集合扫描，是 5% 门禁能够稳定成立的必要边界。

## Gate 判定

通过：

- Scope/session/request/generation 身份和精确取消；
- 两个共享 renderer 会话互不误取消；
- Reset、Cancel、删除、替换、Retry 与 renderer 离场的陈旧结果保护；
- Complete 不取消，Cancel 终态新资源保持 fallback；
- 图片按真实 Frame 解码、最多一次最终尺寸重载；
- KaTeX 槽取消隔离、cache/池诊断、clear/close 语义；
- Pixel 3a 20 次生成→Reset 内存 ≤5MB；
- Pixel 3a/API 26 行内公式 baseline ≤1px 且无裁切；
- 1K/10K 非 DrawPhase 相对 `561b397` 退化 ≤5%；
- DrawPhase、Reveal、Geometry、Follow 和图片宿主回调既有契约。

未关闭：

1. 120Hz 二级门禁；
2. 500-cell 表格首次布局和横向滚动；
3. JetBrains 50K 单长段落/Complete；
4. 普通 DrawPhase integrated 长文本帧性能与 motion-only 部分 P99；
5. API 26 DynamicLayout reference 中间帧像素差异。

因此本子阶段可判定为“Pixel 3a 60Hz 长尾资源生命周期、内存和行内排版精度通过”，整体迁移继续保持 `Verification`，不宣称最终生产性能验收完成。

## 当前交接

- 分支：`feature/long-tail-resource-lifecycle-and-layout-precision`；
- 最新实现提交：`beffafa`；
- 默认文本后端：`DrawPhaseTextRevealBackend`，未改变；
- 下一步：在 120Hz 真机复跑 inline object、Reveal、资源 fade-through 与 Follow，并独立处理 500-cell、50K parser/Complete 和 DrawPhase 长文本性能债。

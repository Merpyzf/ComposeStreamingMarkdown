# ADR 0013：宿主持有图片查看体验

- Status：Accepted
- Date：2026-08-30
- Extends：[`0009-markdown-long-tail-rendering-foundation.md`](0009-markdown-long-tail-rendering-foundation.md)

## 背景

SwiftStreamingMarkdown 可以在库内打开图片查看器，但 Android 宿主可能使用 Activity、Dialog、Compose Navigation、自定义转场或已有媒体浏览组件。若 `markdown-compose` 直接持有全屏页面，会把导航、生命周期、图片缓存、安全策略和产品交互绑定到一种实现，也会迫使基础库依赖具体图片后端。

原有 Compose 回调只提供 `BlockId` 和 `MarkdownImage`，加载中与成功态无法区分；失败态又把整张图片点击同时定义为重试，宿主无法建立确定的查看交互。

## 决策

1. `markdown-compose` 不提供全屏图片页、Dialog、Activity、导航、缩放、保存或分享能力。Swift 的内置查看器不作为 Android 必须复制的能力。
2. `MarkdownInteractionHandler.onImageClick` 只接收 `MarkdownImageClickEvent`。事件包含当前 `BlockId`、`contentVersion`、原始 `MarkdownImage` 和 Loading/Ready/Error 状态。
3. 事件只由用户点击产生；Loader 状态变化不会主动通知宿主。每次点击同步派发一次，导航和异步工作由宿主管理。
4. 事件不包含 Bitmap、Painter、Coil request、重定向后的 URL 或导航类型。宿主可以复用自己注入的 `ImageLoader` 获得缓存，但资源所有权仍属于宿主。
5. Loading、Ready 和 Error 图片区域都允许派发查看事件。Error 的重试使用独立点击目标；一次重试不派发查看事件，一次查看点击也不发起重试。
6. 图片策略禁用、初始 URL 被拒绝或未配置 Loader 时，只保留可读 fallback，不建立可点击语义，也不派发事件。
7. 图片区域只暴露一次 alt 语义和“查看图片”动作；错误态额外暴露独立“重试图片”动作。默认资源提供英文和中文文本，不在 Kotlin 代码中硬编码文案。
8. 宿主收到事件后仍必须独立校验目标地址。库用于内嵌图片的 allowlist 不自动授权宿主打开外部页面。

## 后果

### 正向

- 基础库不依赖 Coil、Navigation、Activity、Dialog 或特定图片查看器；
- 不同产品可以自行决定加载中占位、错误页、全屏转场、缩放和分享体验；
- BlockId 与 contentVersion 允许宿主识别 Reset 或文档替换前的陈旧选择；
- 查看与重试成为两个可测试、无歧义的用户意图。

### 成本与限制

- 库不会提供开箱即用的全屏预览；宿主必须实现自己的页面和安全策略；
- 事件只携带原始 Markdown 地址，不保证重定向后的最终地址；
- 宿主若未复用相同 ImageLoader，查看页可能再次发起网络请求。

## 被否决方案

- 在 `markdown-compose` 内实现统一全屏 Dialog：会绑定产品导航、转场和生命周期；
- 在回调中传递 Bitmap、Painter 或 Coil 类型：会泄漏渲染后端并制造大对象所有权问题；
- 失败图片一次点击同时回调并重试：一个手势产生两个互相竞争的副作用；
- 只在 Ready 状态允许回调：无法满足宿主先打开加载页或自定义错误页的需求；
- Loader 状态变化自动发送交互回调：会把生命周期事件误建模为用户操作。

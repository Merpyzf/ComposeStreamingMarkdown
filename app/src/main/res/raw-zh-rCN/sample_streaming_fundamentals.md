# 流式渲染不是打字机

最终文本会立即参与排版。已经显示的内容始终完全可见，只有新增加的后缀从透明逐渐变为不透明。

> 解析器可以合并已经被新快照覆盖的请求，但任何已经接收的字符都不能丢失。

## 一条文档链路

1. `Append(text)` 接收增量文本。
2. `ReplaceSnapshot(text)` 接收完整源码快照。
3. `Complete` 发布一次规范终态解析。
4. `Reset` 开始新会话，不复用旧的渐显历史。

即使渐显仍在运行，完整内容也已经可以被辅助功能、选择与复制访问。自动跟随只观察布局变化，不监听每一帧透明度。

```kotlin
session.submit(MarkdownUpdate.Append("# 你好"))
session.submit(MarkdownUpdate.Append("\n\n持续增长的段落。"))
session.submit(MarkdownUpdate.Complete)
```

底部控制区可以暂停输入、精确重播、切换静态快照、调整速度、关闭渐显，或把滚动控制权交还给读者。

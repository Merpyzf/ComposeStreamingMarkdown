# 代码块

短片段使用 `val answer = 42`。围栏代码保留空白，提供语言标签，并通过渲染器暴露复制操作。

```kotlin
val session = StreamingMarkdownSession(
    parserFactory = JetBrainsMarkdownParserFactory(),
    parentScope = scope,
)

session.submit(MarkdownUpdate.Append("# 你好"))
session.submit(MarkdownUpdate.Complete)
```

未知语言安全回退为等宽纯文本：

```unknown
开始 示例
  键: 值
结束 示例
```

缩进代码同样能够识别：

    val first = 1
    val second = first + 1

~~~text
波浪线围栏可以包含 ``` 而不会提前闭合。
~~~

每个围栏闭合后的文本都会回到普通文档流。

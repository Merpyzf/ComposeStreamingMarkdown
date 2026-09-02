# Code blocks

Use `val answer = 42` for short inline fragments. Fenced blocks preserve whitespace, show a language label when one is provided, and expose copy through the renderer.

```kotlin
val session = StreamingMarkdownSession(
    parserFactory = JetBrainsMarkdownParserFactory(),
    parentScope = scope,
)

session.submit(MarkdownUpdate.Append("# Hello"))
session.submit(MarkdownUpdate.Complete)
```

An unknown language safely keeps plain monospaced text:

```unknown
BEGIN EXAMPLE
  key: value
END EXAMPLE
```

Indented code is also recognized:

    val first = 1
    val second = first + 1

~~~text
Tilde fences may contain backticks like ``` without closing early.
~~~

Text after every closing fence returns to the normal document flow.

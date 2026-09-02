# Streaming without a typewriter

The final text enters layout immediately. Existing content stays fully visible while only the new suffix moves from transparent to opaque.

> Parsing may coalesce superseded snapshots, but accepted characters are never discarded.

## One document pipeline

1. `Append(text)` accepts incremental text.
2. `ReplaceSnapshot(text)` accepts a complete source snapshot.
3. `Complete` publishes a canonical final parse.
4. `Reset` starts a new session without reusing reveal history.

Updates remain available to semantics, selection and copy even while their reveal animation is still running. Scroll following listens to layout, not to every alpha frame.

```kotlin
session.submit(MarkdownUpdate.Append("# Hello"))
session.submit(MarkdownUpdate.Append("\n\nA growing paragraph."))
session.submit(MarkdownUpdate.Complete)
```

The controls below can pause input, replay the exact fixture, switch to a static snapshot, change cadence, disable reveal or hand scrolling back to the reader.

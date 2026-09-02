# Selection and copy

Long-press this paragraph to begin native text selection. The fixed document revision remains available while selection is active, so a continuing stream cannot move the text under the selection handles.

Select across adjacent plain paragraphs. Inline **strong text**, *emphasis*, `code`, links and multilingual content such as 中文 or العربية retain their readable text representation.

> Independent quote, list and code regions preserve their own selection geometry while still contributing to a full-document snapshot.

- First selectable list item
- Second selectable list item

```kotlin
val copied = "Code blocks expose a dedicated copy action"
```

| Copy target | Format |
|---|---|
| Table action | Markdown |
| Alternate payload | TSV |

Selection temporarily pauses continuous follow. Clearing the selection does not force the reader back to the end; the explicit return action keeps scroll ownership predictable.

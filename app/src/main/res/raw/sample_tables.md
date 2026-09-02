# Tables

Tables preserve alignment and switch to horizontal scrolling when natural column width exceeds the viewport.

| Capability | Input | Result |
|:---|:---:|---:|
| Left alignment | plain text | stable |
| Center alignment | **strong** and *emphasis* | centered |
| Right alignment | `42` | 42 |
| Escaped pipe | a\|b | a\|b |
| Code pipe | `a\|b` | `a\|b` |
| Unicode | 中文 👨‍👩‍👧‍👦 | intact |
| RTL | مرحبا بالعالم | readable |
| Long cell | This intentionally longer sentence demonstrates bounded cells and horizontal overflow without hiding content. | visible |

The normal paragraph after the table must never be consumed as another row.

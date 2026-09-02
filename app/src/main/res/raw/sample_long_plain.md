# Reading section {{section}}

Long-form rendering is not only a parser exercise. It must preserve a stable reading position while paragraphs are appended, measured and revealed. This fixture uses ordinary headings and prose so the cost of a single growing document is visible without decorative components.

The first paragraph mixes scripts and punctuation: Compose, Markdown, 中文排版, 日本語の文章, 한국어 문장, العربية من اليمين إلى اليسار, and emoji such as 👩🏽‍💻. Unicode offsets are tracked in UTF-16 while visible grapheme boundaries remain intact.

The second paragraph is deliberately calm and repetitive. Good reading software depends on line length, consistent leading, predictable spacing and restrained contrast. No tinted card is needed to make a paragraph understandable. The document surface remains close to paper in light mode and close to ink in dark mode.

The third paragraph describes streaming behavior. New source can arrive in tiny fragments or complete snapshots. The canonical source accepts every character in order. Superseded parse requests may be skipped, but the next request always contains the full accepted source. Completion performs one final canonical parse.

The fourth paragraph describes ownership. A reader who scrolls away from the end takes control immediately. Later layout changes preserve a reading anchor. Returning to the latest content is an explicit action, never a surprise jump.

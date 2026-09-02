# Compatibility and readable fallback

Unicode stays intact: café, naïve, é, Å, 中文、かな、한국어, 👨‍👩‍👧‍👦 and 👍🏽.

Right-to-left text keeps its natural direction:

> العربية: مرحبا بالعالم — עברית: שלום עולם

Escaped punctuation remains literal: \*not emphasis\*, \[not a link\], and a backslash \\.

An unknown code language still renders as monospaced text:

```made-up-language
widget begin
  value = "readable"
widget end
```

Inline HTML is not treated as an Android view. It falls back predictably: <mark>highlight</mark> and <custom-element>content</custom-element>.

The parser also keeps incomplete streaming tails readable while more source is arriving, then converges on the canonical structure at completion.

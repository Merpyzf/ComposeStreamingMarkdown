# Images and policy

Remote loading is opt-in. This Sample allows one HTTPS host and verifies every request against that policy.

![A quiet workspace with a notebook and laptop](https://images.unsplash.com/photo-1516321318423-f06f85e504b3?auto=format&fit=crop&w=1200&q=80)

The image above keeps a stable placeholder while loading and commits its aspect ratio once.

An insecure source is blocked and remains readable:

![Blocked insecure image](http://example.com/insecure-image.png)

An allowed host may still fail. The renderer keeps alt text, error state and an explicit retry action:

![Missing image on an allowed host](https://images.unsplash.com/compose-streaming-markdown-missing.png)

Image viewing and navigation remain host-owned interactions; the library only reports the block, source and loading state when the user taps.

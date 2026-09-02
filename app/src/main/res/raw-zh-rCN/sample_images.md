# 图片与安全策略

远程图片默认关闭。这个 Sample 只允许一个 HTTPS 域名，并对每个请求执行策略检查。

![安静的桌面、笔记本与电脑](https://images.unsplash.com/photo-1516321318423-f06f85e504b3?auto=format&fit=crop&w=1200&q=80)

上方图片在加载时保持稳定占位，并且只提交一次宽高比。

不安全来源会被拦截，同时保持可读：

![被拦截的不安全图片](http://example.com/insecure-image.png)

允许域名下的资源仍可能失败。渲染器会保留替代文本、错误状态和明确的重试操作：

![允许域名下不存在的图片](https://images.unsplash.com/compose-streaming-markdown-missing.png)

全屏查看与导航仍由宿主负责；库只在点击时报告 Block、来源和加载状态。

# 复杂文档 · 章节 {{section}}

这个重复的综合章节混合多种 Markdown，并保持每个组件清晰可读。

## 行内语义

正文支持 **粗体**、*斜体*、~~删除线~~、`行内代码`、[链接](https://developer.android.com/)、软换行与硬换行。  
第二个视觉行不会改变外层 Block 身份。

> 流式内容先发布最终布局，只渐显新出现的范围。
>
> - 嵌套结构保持嵌套。
> - 稳定内容能够复用。

## 检查清单

- [x] 段落与 H1–H6
- [x] 有序、无序与嵌套列表
- [x] 引用、分割线与任务标记
- [x] 围栏与缩进代码
- [x] 表格、块级图片与数学公式
- [ ] 收敛文档中记录的高刷新率性能债

## 表格

| 层级 | 职责 | 状态 |
|:---|:---|---:|
| Core | 源码、解析、diff、动效意图 | 不可变 |
| Compose | 排版、绘制、交互 | 可替换 |
| 宿主 | 导航与滚动容器 | 显式 |

## 代码

```kotlin
session.submit(MarkdownUpdate.Append(chunk))
session.submit(MarkdownUpdate.Complete)
```

## 数学公式

行内公式 $E = mc^2$ 与正文基线对齐。

$$
\sum_{k=1}^{n} k = \frac{n(n+1)}{2}
$$

## 图片

![Sample 安全策略允许的远程图片](https://images.unsplash.com/photo-1516321318423-f06f85e504b3?auto=format&fit=crop&w=1000&q=75)

---

结尾段落验证前面的所有结构都在下一章节开始前正确闭合。

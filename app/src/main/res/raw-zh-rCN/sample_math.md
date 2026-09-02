# 数学公式

行内公式与正文基线对齐：$E = mc^2$、$a^2 + b^2 = c^2$，以及 \(\nabla \cdot \mathbf{E} = \rho / \varepsilon_0\)。

块级公式作为原子资源渲染：

$$
\int_{-\infty}^{\infty} e^{-x^2}\,dx = \sqrt{\pi}
$$

同时支持方括号定界符：

\[
f(x) = \sum_{n=0}^{\infty} \frac{f^{(n)}(a)}{n!}(x-a)^n
\]

代码仍然是代码：`$not_math$`。转义定界符保持可读：\$not math\$。

不合法或尚未闭合的公式会显示原始源码，而不是消失。KaTeX 资源打包在应用内，不需要远程脚本。

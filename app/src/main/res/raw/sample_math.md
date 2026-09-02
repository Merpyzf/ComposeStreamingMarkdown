# Mathematics

Inline math follows the surrounding baseline: $E = mc^2$, $a^2 + b^2 = c^2$, and \(\nabla \cdot \mathbf{E} = \rho / \varepsilon_0\).

Display math is treated as an atomic resource:

$$
\int_{-\infty}^{\infty} e^{-x^2}\,dx = \sqrt{\pi}
$$

Bracket delimiters are supported too:

\[
f(x) = \sum_{n=0}^{\infty} \frac{f^{(n)}(a)}{n!}(x-a)^n
\]

Code stays code: `$not_math$`. An escaped delimiter stays readable: \$not math\$.

Malformed or unfinished formulas fall back to their original source instead of disappearing. Rendering uses packaged KaTeX assets and does not require a remote script.

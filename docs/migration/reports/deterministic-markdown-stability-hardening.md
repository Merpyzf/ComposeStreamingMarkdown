# 确定性 Markdown 稳定性加固验证报告

- Status：Verification（安全契约、离线实验室、1,000 个确定性案例和 Pixel/API 26 基础回放通过；完整设备门禁未完成）
- Date：2026-08-31
- Mode：Local-first
- ADR：[`0017-deterministic-markdown-stability-hardening.md`](../decisions/0017-deterministic-markdown-stability-hardening.md)

## 结论

生产输入安全契约、离线 Stability Lab 和 Benchmark Android Replay 已建立。65,537 个 UTF-16 code unit 的更新会在进入 Parser 前原子拒绝，最后一个 65,536 安全文档保持不变；Reset 能恢复会话。单节点预算由两个 Parser converter 输出完整源码 fallback，Compose 对异常自定义文档也具有最终预算保护。

当前 accepted corpus 包含 20 个手工 bootstrap seed，每个固定派生 50 个变体。`verifyQuick` 在 256MiB 隔离 Worker 中执行 1,000 个案例，结果为 0 failure。语料来源、变异、重放、最小化和提升均为本地确定性流程。

## 生产安全契约

| 维度 | 默认上限 |
|---|---:|
| Source UTF-16 units | 65,536 |
| 单行 UTF-16 units | 16,384 |
| 容器深度 | 32 |
| Blocks | 4,096 |
| Inline nodes | 16,384 |
| 单代码块 UTF-16 units | 32,768 |
| 链接目标 UTF-16 units | 8,192 |
| 图片数 | 128 |

- Append 和 Snapshot 在 CanonicalSource 写入前检查全局上限；
- 超限 revision 进入 `Failed` 并暴露类型化 `LimitExceeded`，最后安全画面不被覆盖；
- Parser 预检覆盖源码、长行和明显容器深度攻击；
- Block/Inline、代码块、链接和图片预算在不可变模型转换与发布前复核；
- Compose renderer 在预算外自定义文档上显示安全纯文本 fallback。

## Stability Lab

命令为 `validate`、`mutate`、`verify`、`minimize` 和 `promote`。确定性变异覆盖 Append、前缀 Snapshot、非前缀 Replace、Complete、Cancel、Reset、1/3/16/48 字符与字素边界、surrogate/组合字符/delimiter/换行切块、0/8/20/64/200ms 节拍、LF/CRLF/CR 和结构变异。64K+1、128K 与 1M 只进入快速拒绝路径。

隔离执行器每个 Worker 最多执行 50 个案例，最大堆 256MiB，案例前后输出无正文 JSONL heartbeat；单案例 3 秒超时。当前快速结果：

```text
verifyQuick: cases=1000, failures=0
```

## 回放发现并修复的缺陷

1. JetBrains converter 在 loose list 内的 fenced code 保留容器缩进，导致静态／流式规范文本不一致；修正容器基准 offset 并增加双 Parser 回归。
2. Quote 内嵌 Table 时，引用 renderer 的 intrinsic measurement 触发 `SubcomposeLayout` 致命异常；改为一次测量的自定义 Layout，Pixel 3a 定向测试与正式回放通过。

## Android 回放

Pixel 3a / API 32 的跨结构嵌套、65,536 安全画面＋1、Complete→Reset 三场景得到预期 Completed、Failed 和 Idle 终态；Reset 后图片／公式各请求 1、各取消 1，active resources 为 0。API 26 AVD 的相同功能、生命周期与 R8 runtime 也通过。

65K 场景的 `frameOverrunMs P99` 约 401ms，Complete→Reset 的短样本约 245.55ms；这些回放只验证安全和生命周期，不满足帧性能门禁，也不覆盖 120Hz。

## 尚未关闭

- 10,000 JVM 夜间案例；
- 300/1,000 Android 分层与发布分片；
- 120Hz、1K/10K 相对性能与完整发布设备矩阵；
- 50K、500-cell、DrawPhase 与 motion-only 的既有独立性能债。

在这些证据完成前阶段保持 `Verification`。

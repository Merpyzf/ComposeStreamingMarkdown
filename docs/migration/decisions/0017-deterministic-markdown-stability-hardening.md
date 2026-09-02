# ADR 0017：确定性 Markdown 稳定性加固

- Status：Accepted（完整发布设备矩阵待验证）
- Date：2026-08-31
- Evidence：[`deterministic-markdown-stability-hardening.md`](../reports/deterministic-markdown-stability-hardening.md)

## 背景

固定展示样本无法覆盖未闭合语法、异常嵌套、Unicode 边界、终止事件和资源生命周期的组合。在线输入源会带来网络漂移、不可复现和审计困难，因此稳定性门禁必须完全离线、确定且可最小化。

生产侧同时需要统一输入预算，避免超长源码、长行、深层容器、高密度 Inline 或异常自定义文档在 Parser、递归转换或 Compose 组合前耗尽时间、栈和内存。

## 决策

1. `:stability-lab` 只接收版本化人工语料和最小化回归，不包含远程生成命令、网络客户端或凭据入口。
2. 每个种子派生 50 个确定性 Replay Plan。正确性由项目不变量、同 Parser 的静态／流式一致性，以及受支持无歧义子集的双 Parser 语义对比确定。
3. Parser 验证在最大堆 256MiB 的独立 Worker 中运行。每个 Worker 最多处理 50 个案例，父进程使用无正文 JSONL heartbeat 和 3 秒超时识别崩溃、OOM、StackOverflow、死循环和异常退出。
4. `StreamingMarkdownSafetyPolicy` 是 Session 与 ParseRequest 的正式契约。默认源码上限为 65,536 UTF-16 code unit，并限制行长、容器深度、Block、Inline、代码块、链接目标和图片数量。
5. 全局源码超限采用原子拒绝：不写入 CanonicalSource，Session 进入类型化 Failed，最后安全文档继续显示，Reset 后恢复。单节点超限采用包含完整源码的 `UnsupportedBlock`，不截断、不丢字。
6. Parser 前执行 O(n) 预检；安全统计、结构指纹和关键遍历使用显式栈与深度预算。Compose 收到异常自定义文档时退化为安全纯文本。
7. 生产诊断只记录阶段、失败类别、节点数量区间、深度区间、耗时区间和由结构类型序列生成的 SHA-256 指纹，不记录正文、URL、公式、代码、异常原文或用户输入。
8. Benchmark 变体提供正式 Android Replay Host，复用 DrawPhase、Reveal、Geometry、Follow、Selection 和资源生命周期，只以本地可控资源后端替代外部资源。
9. 确定性稳定性结果不能掩盖既有性能债。50K Complete、DrawPhase 长文本、500-cell 表格、motion P99 和 120Hz 继续单独判定。

## 后果

- CI 与发布门禁没有外部凭据、网络费用或服务漂移；
- 崩溃语料可以重放、最小化并长期固化；
- Parser、Diff、Motion、序列化和 Android 完整展示链路共享同一 `caseId` 与 replay plan；
- 原子拒绝会让超过 65,536 的会话进入 Failed，宿主必须通过 Reset 开始新会话；
- 20 个 bootstrap 种子只能证明当前基础设施和回归集，不能替代持续人工扩充与完整发布分片。

## 验证

输入安全契约、20 个 bootstrap seed 派生的 1,000 个确定性隔离案例、两个由组合回放暴露并修复的真实缺陷，以及 Pixel 3a/API 26 回放见对应报告。10,000 JVM 夜间矩阵、300/1,000 Android 分片、120Hz 与完整发布设备矩阵仍是 Verification 条件。

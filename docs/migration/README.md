# 迁移治理说明

本文档描述 ComposeStreamingMarkdown 的迁移阶段、事实来源和证据保存方式。项目支持 GitHub 管理与用户明确授权的本地优先两种执行模式；任一时刻只能有一个活跃状态入口。

## 三层事实模型

| 层级 | 唯一职责 | 不保存的内容 |
|---|---|---|
| GitHub Project 或 `progress.md` | 当前执行模式下的 Stage、Status、风险与下一步 | 技术正文与长篇实验数据 |
| GitHub Issue / PR | 任务契约、依赖、审查讨论和 Completion Evidence | 跨阶段长期设计知识 |
| 仓库文档 | ADR、可复现实验报告、阶段结项档案和协作方法 | 实时百分比、重复看板和逐次对话日志 |

当三者发生冲突时：

1. 活跃状态以当前模式的唯一入口为准：GitHub Project 或 [`progress.md`](progress.md)；
2. GitHub 模式以 Issue、本地模式以用户批准计划和进度文件确定范围与验收条件；
3. 已接受的技术决策以 ADR 为准；
4. 项目长期约束以根目录 `AGENTS.md` 为准；
5. 当前用户指令可以显式切换执行模式或覆盖以上内容。

当前核心动效基建使用本地优先模式。GitHub 治理资料继续保留，但不是本地工作的开工门禁，也不在两处同步实时状态。

## 风险优先六阶段

| Stage | 目标 | Gate 退出条件 |
|---|---|---|
| S0 治理与构建基线 | 接入远端、建立治理体系、修复构建、建立 CI | Project 可用，历史完整，基础编译、测试和 lint 可运行 |
| S1 高风险技术验证 | 验证 parser、渐显后端、流式背压和重组范围 | 三项方案都有数据、ADR 和人工确认 |
| S2 核心架构 | 建立 core/compose 边界、不可变模型、diff 与扩展接口 | 核心接口测试通过，第三方和平台类型不泄漏 |
| S3 一期端到端能力 | 普通段落、完整流式链路、Swift 对齐渐显 | 功能、Unicode、动画时序和离屏重入测试通过 |
| S4 质量加固与一期验收 | 真机性能、API 文档、兼容性与质量门禁 | 一期验收矩阵和稳定性能基线通过 |
| S5 完整能力滚动扩展 | Inline、复杂 Block、媒体、数学公式和交互 | 每项 Swift 能力均为已对齐或有意差异 |

只详细拆解当前阶段和下一阶段。当当前阶段进入 `Verification` 时，才把后续阶段拆成可执行 Issue，避免长期 Backlog 过早失真。

## 文档索引

- [`github-project-setup.md`](github-project-setup.md)：Project、字段、视图、标签和首批 Issue 的人工配置清单；
- [`task-continuation.md`](task-continuation.md)：任务开始、中断、交付与阶段验收协议；
- [`decisions/`](decisions/)：技术决策记录；
- [`reports/`](reports/)：PoC、性能和兼容性实验；
- [`stages/`](stages/)：已验收阶段的结项报告。

当前解析与渲染阶段的主要证据：

- [`decisions/0006-markdown-parser-rendering-foundation.md`](decisions/0006-markdown-parser-rendering-foundation.md)；
- [`reports/markdown-parser-rendering-foundation.md`](reports/markdown-parser-rendering-foundation.md)；
- [`decisions/0010-streaming-content-geometry-stability.md`](decisions/0010-streaming-content-geometry-stability.md)；
- [`reports/streaming-content-geometry-stability.md`](reports/streaming-content-geometry-stability.md)。

## 记录原则

必须记录：

- 可验证的结果和运行环境；
- PR、提交、测试、截图或性能数据链接；
- 重要技术决策及被否决方案；
- 与 Swift 行为契约的偏差；
- 未解决风险和已经创建的后续 Issue。

不记录：

- 自动化工具内部的推理过程；
- 每条终端命令和重复日志；
- 没有证据的主观完成百分比；
- 已经由 GitHub Project 表达的实时状态副本。

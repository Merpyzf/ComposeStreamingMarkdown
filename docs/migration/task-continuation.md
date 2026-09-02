# 任务延续协议

本协议确保任意后续模型无需依赖上一次聊天记录，也能从当前任务入口、仓库文档和 Git 分支恢复任务。

## 执行模式

- **GitHub 管理**：用户提供 Issue，Project / Issue 是活跃状态与任务契约；
- **本地优先**：用户明确授权后，以 `docs/migration/progress.md` 为唯一活跃入口，以本地分支、测试结果、ADR 和报告为证据；无需等待 Issue / Project 状态，也默认不推送远端。

开始工作前必须从 `AGENTS.md` 和 `progress.md` 确认当前模式。模式切换只更新一次活跃入口，不复制百分比或双份任务清单。

## 职责边界

| 参与者 | 可以执行 | 不应执行 |
|---|---|---|
| 用户 / 项目负责人 | 指定 Issue、维护 Project、创建和合并 PR、关闭 Issue、验收 Stage | 把未验证结果标记为 Done |
| 模型 | 读取 Issue、修改与验证代码、创建提交、推送功能分支、准备 PR 与 Issue 更新文本 | 创建或修改 Project/Issue/PR、合并 PR、关闭 Issue |

## 状态机

```text
Backlog -> Ready -> In Progress -> Verification -> Done
                         |               |
                         +-> Blocked <---+
```

- Ready：范围、验收条件、依赖和预期证据完整；
- In Progress：唯一正在执行的 Issue；
- Blocked：存在无法由当前执行者消除的外部阻塞；
- Verification：分支已推送，验证完成，等待 PR 和人工审查；
- Done：PR 已合并、证据完整、偏差已转为后续 Issue，并由用户关闭任务。

## GitHub 管理模式：开始任务

用户必须提供唯一 Issue URL 或编号。模型按顺序：

1. 阅读根目录 `AGENTS.md`；
2. 阅读目标 Issue、父级 Gate、依赖和关联 PR；
3. 阅读链接的 ADR、实验报告和上一任务 Completion Evidence；
4. 检查默认分支、工作树和远端状态；
5. 确认 Issue 为 Ready 且没有未完成依赖；
6. 创建 `issue-<编号>-<简短主题>` 分支；
7. 只实现 Issue 约定的交付物。

Issue 不满足开始条件时，模型只报告缺口，不自行扩大范围。

## 本地优先模式：开始与续接

1. 阅读根目录 `AGENTS.md` 和 `docs/migration/progress.md`；
2. 阅读进度文件链接的 ADR、报告和相邻测试；
3. 检查当前分支、基线提交和工作树，保留用户已有修改；
4. 按“精确下一步”继续，并在形成新证据、结论、阻塞或交接时更新进度；
5. 未经用户要求不提交、不推送、不创建远端任务。

本地交接必须记录当前结论、分支、基线或最新提交、工作树状态、已运行验证、未完成风险和精确下一步。未提交工作可以延续，但必须保持可编译或明确说明失败点。

## 中断交接

任务需要跨会话继续时，模型应推送可恢复的工作分支，并输出以下可复制内容：

```markdown
## Handoff

- Current conclusion:
- Completed:
- Branch:
- Latest commit:
- Verification performed:
- Working tree:
- Blocker or remaining work:
- Exact next action:
```

只有具备清晰恢复价值的中间状态才提交。允许在功能分支使用 WIP 提交，但合并前应整理为可审查历史或使用 squash；不得把无法编译且没有说明的状态作为交接点。

## 完成交付

代码与验证完成后，模型推送分支并提供：

1. PR 标题；
2. 完整 PR 描述；
3. Completion Evidence；
4. 建议 Project 状态；
5. 必须新建的后续 Issue。

Completion Evidence 使用固定结构：

```markdown
## Completion Evidence

- Outcome:
- Branch / commit:
- Pull request:
- Tests and checks:
- Performance or visual evidence:
- Swift parity result:
- Deviations:
- Follow-up issues:
- Recommended status: Verification
```

测试命令只需记录命令、结果和关键指标；完整原始日志应作为 CI artifact 或实验附件，不粘贴进 Issue。

## Stage Gate

Gate 进入人工验收前必须满足：

- 所有子 Issue 为 Done；
- 高风险结论都有 ADR 或实验报告；
- 阶段结项报告已合并；
- 未解决事项已创建后续 Issue；
- Gate Issue 的 Evidence 指向结项报告和关键 PR。

项目负责人通过评论 `Stage Sx accepted` 完成验收，然后关闭 Gate Issue。验收失败时保持 Verification，创建纠正任务并明确其阻塞关系。

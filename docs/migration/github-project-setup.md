# GitHub Project 人工配置清单

GitHub Project 和 Issue 状态由项目负责人维护。模型可以读取任务、创建代码分支、提交并推送，但不得自行创建或修改 Project、Issue 或 PR。

## 1. 创建 Project

在用户 `Merpyzf` 下创建公开 Project：

- 名称：`ComposeStreamingMarkdown Migration`
- 关联仓库：`Merpyzf/ComposeStreamingMarkdown`
- 可见性：Public

创建后，把 Project 的准确 URL 补充到根目录 `README.md` 和本目录 `README.md`。

## 2. 字段

| 字段 | 类型 | 选项 |
|---|---|---|
| Status | Single select | Backlog、Ready、In Progress、Blocked、Verification、Done |
| Stage | Single select | S0、S1、S2、S3、S4、S5 |
| Priority | Single select | P0、P1、P2、P3 |
| Risk | Single select | High、Medium、Low |
| Size | Single select | XS、S、M、L |
| Evidence | Text | PR、报告、测试或阶段证据链接 |

串行推进期间，`In Progress` 最多只能有一个 Issue。

## 3. 视图

### Current

- Layout：Board
- Filter：Status 为 Ready、In Progress、Blocked 或 Verification
- Group：Status
- Sort：Priority 升序，再按 Stage 升序

### Roadmap

- Layout：Table
- Group：Stage
- 显示：Status、Priority、Risk、Size、Evidence

### Risks

- Layout：Table
- Filter：Risk = High，或 Status = Blocked
- Group：Stage

### Accepted

- Layout：Table
- Filter：Status = Done
- 显示：Stage、Evidence、关联 PR

## 4. 自动化

- 自动把仓库中带 `migration` 标签的 Issue 加入 Project，初始状态设为 Backlog；
- Issue 被人工关闭后，将状态设为 Done；
- 不根据 PR 合并自动关闭 Issue；PR 统一使用 `Refs #N`；
- 不启用自动进入 Verification，验证状态由项目负责人明确设置。

## 5. 标签

创建以下仓库标签：

- `migration`
- `type:stage-gate`
- `type:task`
- `type:poc`
- `type:bug`
- `area:governance`
- `area:parser`
- `area:streaming`
- `area:document-model`
- `area:rendering`
- `area:animation`
- `area:quality`

Stage、Priority、Risk 和 Status 只使用 Project 字段，不再创建同义标签。

## 6. 首批 Gate 和子 Issue

先建立 S0、S1 Gate；S2 至 S5 只保留阶段骨架，不拆详细任务。

### S0 Gate：治理与构建基线

- `[S0] 线性接入远端并导入 Android 工程`
- `[S0] 提交迁移治理文档与 GitHub 模板`
- `[S0] 修复 compileSdk 与依赖基线`
- `[S0] 建立 CI 与 master 分支保护`
- `[S0] 生成阶段结项报告`

### S1 Gate：高风险技术验证

- `[S1 PoC] 选择 Markdown parser`
- `[S1 PoC] 选择文本渐显后端`
- `[S1 PoC] 验证流式背压与重组范围`
- `[S1] 固化技术选型 ADR 与阶段报告`

将每项工作设置为对应 Gate 的子 Issue，并使用 GitHub 原生依赖表达阻塞关系。所有任务从 Backlog 开始；只有验收条件明确、依赖已完成且准备立即执行的唯一任务进入 Ready。

## 7. 仓库规则

完成基础 CI 后，为 `master` 启用：

- 通过 Pull Request 合并；
- 合并前必须通过基础编译、单元测试和 lint；
- 禁止 force push；
- 保留管理员在紧急修复时的显式旁路能力，但必须补充 Issue 和证据。

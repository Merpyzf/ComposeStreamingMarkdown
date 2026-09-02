# S1 长文本持续生成截图证据

- Source device：Pixel 3a（`sargo`）
- Android：12 / API 32
- Display：1080×2220，60Hz
- Build：Debug
- Date：2026-08-28
- Test：`LongTextStreamingPocTest.manualReadingSuspendsFollowCountsNewChunksAndCanJumpBackToLatest`

## 文件

| 文件 | 尺寸 | SHA-256 | 含义 |
|---|---:|---|---|
| `generating-controls.png` | 1080×2099 | `13c097b8d3e98c848b96881778d4dd4e0c699478b8323b1dd1c366a637e6af1c` | 快速生成中的状态、进度、速度、渐显、自动跟随和控制按钮 |
| `reading-paused.png` | 1080×1111 | `ec597d282bc149e65e795c353341d4d9431ae7487973a007fe27157b79b405a3` | 用户停留在前文时，新增 3 个片段及“回到最新”按钮 |

截图由 Compose 真机测试直接捕获并以 PNG 写入应用外部文件目录，测试通过后原样拉取到仓库；未做裁切、拼接或后处理。

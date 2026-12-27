# Phosmesh 数据保护协议（回收与完整备份）

Rust 拥有删除影响、恢复规则、流式备份格式与安全边界，宿主执行实际文件同步，Android 仅执行受限资源原语与呈现不可变结果。所有最新验证结果、门禁范围及已知缺口见 [handoff.md](../handoff.md)；完整信封版本号（`v6`–`v15`）见 [架构边界](../../ARCHITECTURE.md)。

## 1. 回收规则与归档预算

`dian-core::GraphRecyclePlan` 为受检不可变图谱计划，不授权或执行文件删除：

- **局部移除**：包含目标分支、其后代、独有子画布及相连普通关联，保留其他位置对共享模块的引用。
- **全局移除**：收集目标 `Module` 的所有位置及相应结构，仅标明用户明确选择的正文目标；模块存在性、正文归档与路径保护由 `application` 结合文档快照准入。
- **防篡改重算与结构约束**：归档保留受检原图，解析时重新计算影响，不信任外部节点计数或拟写入结果；恢复合并被移除结构，拒绝任何占用身份覆盖；移动分支整棵换画布，跨画布关联、包含环或缺失外部端点直接拒绝。

`dian-application::GraphWorkspace::review_recycle` 生成绑定工作区与操作身份的受检归档：保留精确原图基线和受影响模块的路径/正文原字节（已缺失正文单独记录，不制造空文档）。core 图归档上限 **4 MiB**；工作区归档编码上限 **16 MiB**、正文合计 **8 MiB**；批量点回收上限 **4096** 点；超限整项拒绝。

## 2. 回收执行、恢复与冲突接替

- 回收事务复用共享 `.dian/pending.jsonl(.part)` 槽位、`.dian/completed/<operation>.jsonl`、`.dian/superseded/<operation>.jsonl` 与固定回收目录 `.dian/trash`（`MAX_TRASH_CATALOG_BYTES = 4 MiB`），通过 `TransactionRecord` 与 `recover_any` 统一路由文档、图与回收事务（基础移除/恢复为 `v6`/`v7`，跨版本几何迁移为 `v8`/`v9`，单点/新建点清理为 `v10`/`v11`，批量点回收为 `v12`/`v13`，多轨道图 schema 3 为 `v14`/`v15`）。
- 执行顺序：先耐久同步规范归档，再改图/正文，最后更新回收目录；仅在全资源读回及身份扫描通过后才持久化回执并清理 pending。恢复已删除文件仍须调用 `sync_absent` 同步父目录。
- 外部变更保留原始、拟写入与观察版本并阻断观察者发布；待处理回收冲突的整笔 `CompleteOriginal` / `RestoreBefore` 选择见 [recycle-resolution.md](recycle-resolution.md)，主动删除预览、回收列表（1024 项 / 32 MiB 上限）及恢复位置选择见 [recycle-actions.md](recycle-actions.md)，跨版本 `schema 1 → schema 2` 恢复几何选择见 [geometry-restoration.md](geometry-restoration.md)。

## 3. 完整备份格式（v1）与宿主工具

`dian-core::WorkspaceBackup` 采用 version 1 流式 JSON 档案，文件内容按小写十六进制字节编码并附 SHA-256 校验，涵盖 Markdown、`.dian` 元数据/回执/归档/pending 记录、非 UTF-8 文件、受控 `assets/`、其他普通文件及空目录。

- **拒绝边界**：未知版本、重复或大小写冲突路径、目录缺失或被文件替代、路径穿越、保留设备名、校验和不符、符号链接/套接字/悬空链接及超限均明确失败。
- **固定上限**：最多 **50,000** 条目、原始字节总计 **64 MiB**、目录深度 **32** 层（第 33 层拒绝）、编码档案 **192 MiB**（含尾随空白）。
- **宿主持久与不完整恢复标记**：导出目录与恢复目标目录均必须不存在，且不能导出到自身工作区或嵌套恢复到已有工作区。恢复先完整校验输入，再创建独占目录并持久化 `.dian/restore-incomplete`；HostFs 与 Android `ResourceWorkspace`（含已打开句柄）均拒绝包含该标记的工作区，全部写入读回核验通过后才清除并同步该标记。中断恢复仅支持保留现场并另选新目录重试，不在未完成目录上继续写入。

宿主 CLI 示例工具：

```bash
cargo run --locked -p dian-host-fs --example workspace_backup -- export /path/workspace /outside/new.phosmesh-backup
cargo run --locked -p dian-host-fs --example workspace_backup -- restore /outside/new.phosmesh-backup /new/workspace
```

## 4. 可移植流式执行边界

- `application::BackupCoordinator` 在导出前进行两次原始路径/字节扫描（配合宿主锁下的合作检查；不构成对非合作外部写入者的原子快照）；发现外部变化或超过 50,000 项 / 64 MiB 原字节时立即失败。
- `ChunkReader` 每次平台读取最多 **64 KiB**；最后一个逻辑块允许携带紧随预算后的检测字节，但不得继续读取后续块或其他资源。`ChunkWriter` 遵循标准 `Write` 短写约定，由 `write_all` 消费剩余字节，不维护可能失去进展的内部重试循环；刷新失败绝不生成校验回执。
- 恢复逐文件读回至原长度加 1 字节，发现文件增长立即在后续条目前失败。native 仅执行受检 DTO 转换与十六进制编解码，Android 通过 `BackupRuntime`、SAF 选择器与受检块传输执行原生资源操作，同时由 `BackupPreflight` 检查受控资产、外部视频引用与预算。

## 5. 验证入口

- 核心回收与恢复规则：`python3 scripts/quality.py mutate-recycle`
- 回收执行、冲突选择与主动操作：`python3 scripts/quality.py mutate-recycle-execution`
- 备份编解码、流式边界与原生传输：`python3 scripts/quality.py mutate-backup`
- Android 设备端备份与回收验收：`python3 scripts/quality.py device --phase backup` 及各 `recycle*` 阶段（最新运行证据见 [handoff.md](../handoff.md)）。

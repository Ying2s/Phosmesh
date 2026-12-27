# 当前能力与边界总览

本文件概括当前源码已落地的能力、验证体系及尚未实现/外部验收边界，不包含具体运行数字或历史日志；所有最新门禁结果、构建产物哈希及当前未重跑项以 [handoff.md](handoff.md) 和 `target/quality/` 为准。模块所有权与准确 Schema/预算数字见 [架构边界](../ARCHITECTURE.md)。

## 1. 当前已实现能力

- **工作区与 Markdown 一致性**：受检 `WorkspaceManifest`（v1）显式创建/打开、增量指纹扫描与“保留整份上次有效快照”发布、三方行级与文档级合并（保留注释/未知 front matter 语义）、不可变 `EditSession`（区分共同基线与替换守卫）、单槽共享 pending 事务与完成/前序归档回执（信封 v2/v3，核心日志 v1–v4）、损坏段落标记显式修复，以及进程重启后从私有 `0600` 缓存恢复未提交草稿。
- **图谱、双叙事与画布交互**：不可变 `GraphState`（schema 1 旧图 / schema 2 节点几何 / schema 3 多轨道时间线 / schema 4 线条几何 / schema 5 关联端点锚点 / schema 6 共享关系 / schema 7 语义预设）、父子防环与子画布独立性、单点/批点快速创建、三种节点形状与尺寸手柄、Minkowski 圆角包围盒与空间网格局部链式碰撞避让（`pinned` 节点不可推挤）、高连接度死区单次自动整理、可变高度多轨道时间线投影与同组拖动重排、全局动作撤销/重做历史与外部/颜色失效提示、只读卡片与详情正文预览。
- **[关系图谱](design/relationship-graph.md#普通关联浏览)** 支持跨画布查看同一模块的普通关联、按实例和方向筛选、切换中心与定位来源。画布聚焦突出当前实例的直接关联，可按屏外方向提示平移定位和回到原位。浏览沿用既有连线，不创建共享关系或副本。
- **[共享关系离线预览](protocols/graph-persistence.md#共享关系离线预览)** 宿主可在工作区副本上检查旧图迁移体积、关系和展示数量。Android 通过选线「名称」确认升级。支持共享改名、按现有实例引用、导图多选带入内部关系、移除展示、从图谱找回及显式删除关系后从回收站恢复。独立副本仅在离线预演中可用。[语义预设](protocols/graph-persistence.md#语义预设与多重关系)、两张画布往返及跨导图选区引用已提供模型接口，界面接入见 [AGY 任务](agy-ui.md)。
- **线工具**：连接模块、编辑普通关联的曲线控制点、创建和调整画布自由线。曲线与自由线从 schema 4 开始支持，schema 5 可固定关联线轮廓锚点。图谱升级与首笔线条操作独立提交。发散导图父子线沿用自动布局的曲线路径。[线工具规格](design/media-and-canvas.md#线工具)
- **永久删除画布**：首页顶层画布菜单在一次确认中显示画布、独占模块和共享模块数量；Rust 往共享事务槽写入恢复凭据，移除整棵画布及独占 Markdown，保留其他画布中的共享模块。[删除协议](protocols/recycle-actions.md#永久删除画布)
- **论文摘录原型与链接卡**：导入 PDF 后可翻页、框选摘图，并在 Android 12 及以上且 S SDK 扩展达到 13 时选择文字。窄窗口可一键加入画布，宽窗口可并排阅读和拖放。摘录通过来源链接回到 PDF 页码。支持粘贴模块链接和网址创建链接卡。[论文与链接](design/media-and-canvas.md#论文与链接)
- **数据保护与回收恢复**：局部/全局移除预览与影响确认、回收列表浏览与显式恢复位置选择（含跨版本 `schema 1 → schema 2` 几何迁移选择）、待处理回收冲突的整笔 `CompleteOriginal` / `RestoreBefore` 解决、受控与可移植流式完整工作区备份/新目录恢复（`.dian/restore-incomplete` 阻断）。
- **标签、链接、受控媒体与前台观测**：模块与稳定段落标签编辑、画布/全库交并集检索与彩色词云、多色描边高亮与定位临时展开、`phosmesh://module/...` 内部链接解析与预检、前台目录通知与 60 秒/切回前台补偿扫描、`assets/` 受控图片/语音与外部 SAF 视频引用、CommonMark 对齐的独立媒体解析及 fail-closed 孤儿媒体审查与清理。
- **Android 外壳与发布打包**：Material 3 Expressive 界面、横竖屏与折叠屏 `FoldSafeWorkspace` 自适应、自有 `DianDocumentsProvider` SAF 提供方（通过原生 `renameat2(RENAME_NOREPLACE)` 实现独占新建）、BoltFFI 4-ABI 原生打包、R8 代码压缩配合最小 JNI keep 规则及 ELF/DEX/隔离升级验证。

## 2. 验证体系与最新证据入口

项目通过单一任务图 [scripts/quality.py](../scripts/quality.py)（及离线封装 [scripts/offline_test.sh](../scripts/offline_test.sh)）组织验证：

- **开发与发布静态/构建门禁**：`dev`（6 项）、`check`（16 项）、`ci`（21 项，含 Rust ≥ 80% / Kotlin 模型 ≥ 75% 行覆盖率、`cargo-deny`、Compose 静态反例检测、4-ABI stripped ELF 与 R8 DEX JNI 校验）。
- **设备与升级验收**：`device` 覆盖 Redroid Android 15 的 26 个真实 SAF/UI/持久化/规模阶段并核验原有用户文件哈希不变；`release-upgrade` 在隔离容器中验证同签名 `versionCode` 覆盖升级与旧版恢复。
- **定向变异测试**：14 项 `mutate-*` 门禁分别覆盖写入、事务、工作区、编辑、冲突解决、图谱、几何、画布历史、核心回收、回收执行、备份、标签/媒体、草稿与独占发布原语。

> 任何改动后实际通过的门禁范围、未运行/待重跑项及当前交付 APK 校验值，请直接查看 [handoff.md](handoff.md) 顶部最新记录。

## 3. 未实现项与集成边界

- **尚待后续实现**：可重建的衍生 SQLite 检索投影（当前检索基于已准入内存快照）、无 pending 场景的损坏文件/损坏头部/非 UTF-8 文件/损坏事务日志修复、图元数据三方自动合并、跨图与 Markdown 的多文件原子事务、`.dian/superseded/` 与 `.dian/completed/` 归档容量清理与压缩策略。
- **平台与物理设备边界**：宿主与 SAF 执行器均采用合作锁且最终复读与重命名为两个系统调用，不构成对非合作外部写入者的原子 CAS 保证；未验证第三方 SAF 提供方在写前拒绝；Redroid 虚拟环境为软件渲染且 SELinux Disabled，真机多形态适配、相机/麦克风/外部视频 intent、SELinux Enforcing 与实体持续性能/功耗仍待真机验收（见 [physical-device-acceptance.md](engineering/physical-device-acceptance.md)）。

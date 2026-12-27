# Android 设备验收

## 1. 入口与前置条件

从项目根目录运行 `python3 scripts/quality.py device`、`just device` 或 `./scripts/offline_test.sh device`（支持通过 `--phase <阶段名>` 定向运行指定阶段，定向报告单独输出到 `target/quality/device-focused.json`，不替代完整设备验收）。[quality/device_run.py](../../quality/device_run.py) 是统一任务图的辅助模块，不是独立构建系统。

前置条件：恰好一台已连接的 Android 15 / API 35 设备（当前环境为保持数据的 Redroid 15，软件渲染 `1080×1920`、`420 dpi`；多设备时须显式设置 `ANDROID_SERIAL`）、ADB 及已校验的 Kotlin/Android 工具链。

任务按顺序校验四 ABI native 来源与产物哈希、构建生产 debug APK 及独立 instrumentation APK（`apps/android/device-check`，仅使用平台 API，禁止引入 AndroidX 覆盖目标应用类加载）、覆盖安装并执行受选阶段。生产应用不添加测试后门；探针通过系统目录选择器申请真实 SAF 权限，通过 `UiAutomation` 操作界面并注入真实触摸/缩放手势。

`ANDROID_SERIAL=emulator-5554 ./scripts/offline_test.sh study` 复用已通过打包校验的调试 APK，先核对两份 APK 与构建报告中的 SHA-256，再通过本机 ADB 运行论文、链接、备份和回收定向验收。宽窗口以 Redroid 的临时密度设置验证，结束时恢复原设置。命令使用本地 Cargo 缓存生成夹具，无需外网，结果在 `target/quality/study-device*.json`。

拖动、选区、投影、松手动画或提交交接发生变化时，运行 `./scripts/offline_test.sh drag-release` 或 `just drag-release`。独立门禁重新构建应用与探针，串行运行 `drag-release` 与 `canvas-gestures`，结果写入 `target/quality/drag-release.json` 和 `target/quality/drag-release-acceptance.json`。检查按住时未写入、松手期间每次截图中的卡片位置、最终落点和一步撤销。松手回到旧位置后再到达目标也判为失败。连续截图是采样，无法保证捕获每一帧。

## 2. 27 个验收阶段（`DEVICE_PHASES`）

| 分组 | 阶段名称 | 覆盖行为与边界 |
| --- | --- | --- |
| 拖动松手 | `drag-release` | 普通拖动、多选一个和多选两个节点，在半倍率下逐个跟踪卡片边缘，核对松手前后的连续性及整图撤销。 |
| 画布手势与工具 | `canvas-gestures`、`canvas-tools`、`canvas-controls`、`canvas-reopen` | 平移/缩放（含非有限变换守卫与尺寸手柄协调）、连续创建与双点有向连线、选线改名取消后原图字节不变、确认升级后保留旧边身份和几何、移除最后一处展示后保留关系并一步撤销恢复原图、候选高亮与取消、选中节点遮挡层级、三种形状与预设尺寸、只读正文预览、工具栏排序与持久化、横竖屏布局及重开恢复。 |
| 核心结构、时间线与恢复 | `structure`、`geometry`、`timeline`、`conflict`、`recovery` | 折叠计数、父子防环、普通关联、跨画布图谱筛选与定位、添加分支后聚焦视口的屏外提示、点击居中、双指缩放、原位恢复及退出前后节点边界与图文件比对、共享编辑、子画布入口隐藏/独立子画布、局部碰撞避让/锁定拖动/单次自动整理、时间线分组/断链重排与非法日期拒绝、冲突二次外变重确认、坏 UTF-8 保留与 Rust 未完成事务恢复。 |
| 回收与冲突解决 | `recycle`、`recycle-prefix`、`recycle-restore`、`recycle-choice`、`recycle-undo`、`recycle-resolved`、`recycle-active` | 局部/全局移除预览与确认、中断前缀恢复、跨画布与新路径恢复、版本 7 整笔冲突选择与过期拦截、撤销/重做与批量回收、回收列表坏记录保护。 |
| 备份、媒体、标签与规模 | `backup`、`media`、`tags`、`links`、`observation`、`permission`、`draft`、`creation`、`scale` | 完整备份/新目录恢复（含空目录、占用目标/坏版本拒绝）、受控图片/语音与外部视频引用及孤儿清理边界、标签/彩色词云/检索高亮、内部链接跳转、前台目录监听/外部图变更横幅、SAF 授权撤销/重授权、强杀进程草稿恢复与基线冲突、自有提供方空目录新建与中断恢复、10000 模块加载与 200 节点短时呈现/内存/后台 CPU 基线。 |
| 论文与链接 | `study` | 导入 PDF，连续摘录同页文字，框选图表，回读备份并跳转来源页，粘贴并打开模块链接卡，以及取消或确认永久删除画布。 |

## 3. 夹具隔离与报告规则

- **独占夹具**：Rust 示例 `crates/host-fs/examples/device_fixture.rs` 使用受检领域类型生成夹具，设备端目录一律为独占 `Acceptance-<UUID>`，台账记录在 `target/quality/device-fixtures.json`。
- **先读回再清理**：每阶段结束先停止应用，将夹具完整拉回为 `target/quality/device-artifacts/<Acceptance-UUID>.tar.gz`，解压读回核验通过后，才删除台账中由本次任务创建的对应目录。未清理遗留夹具时拒绝新一轮完整运行。
- **用户工作区不变量**：整个任务前后逐文件核对用户原有工作区的 SHA-256 哈希与符号链接目标，禁止清空应用数据或改动用户笔记。
- **报告与边界**：机器结论输出至 `target/quality/device.json` 与 `target/quality/device-acceptance.json`（失败时附带可见控件树与现场截图）。只有全量 27 阶段通过、用户工作区哈希一致且报告为 `passed`，才算设备验收通过；Redroid 短时测量与 SELinux Disabled 环境不能替代实体真机的持续性能与物理耗电验收（见 [physical-device-acceptance.md](physical-device-acceptance.md)）。

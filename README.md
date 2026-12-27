# Phosmesh（光脉）

**光脉是一款可以离线使用的 Android 笔记应用。** 你可以像贴便签一样把想法摆在画布上，用线标出它们之间的关系，也可以把事件按时间排开。

[免费下载 Android 安装包](https://github.com/Ying2s/Phosmesh/releases/latest) · [查看使用前须知](#使用前须知)

比如，读一本人物众多的小说时，你可以给每个人物建一张卡片，连线写上“师徒”或“同盟”，再把关键事件排成时间线。读到后面忘了两人怎么认识，点开关系图就能沿着线索回看笔记。

## 用光脉可以做什么？

- **随手记下想法**。在手机桌面用小组件写下灵感，或在其他应用里打开悬浮快记，稍后再整理到日记中。
- **画出笔记之间的关系**。拖动卡片整理布局，给连线起名字。同一条笔记可以放在多张画布上，不用反复复制。
- **用时间线梳理经过**。把不同人物或项目放在不同轨道上，上下对照同一时期发生的事。
- **从 PDF 摘录资料**。框选一张图或一段内容放到画布上，点摘录的来源链接就能回到原文所在页。
- **找回之前的记录**。笔记里可以放图片、录音和视频链接。给整篇笔记或其中一段加标签，之后就能跨画布查找。
- **把资料保存在自己手里**。笔记正文以 Markdown 文件保存在你选择的文件夹里。换手机前可以导出完整备份，在新设备上恢复。

## 下载与安装

支持 Android 8.0 及以上。打开[最新版本页面](https://github.com/Ying2s/Phosmesh/releases/latest)，展开 **Assets**，选择一个 APK 下载。

- 大多数近年的 Android 手机可以选文件名以 `-arm64-v8a.apk` 结尾的精简版。
- 不确定手机架构时，选文件名只有应用名和版本号的通用版，例如 `phosmesh-0.0.1.apk`。

> **光脉官方免费下载，无需付费激活。** 请勿利用信息差转售免费资源或冒充官方收费。反对转售是作者倡议，项目自有源码按 [MIT 许可证](LICENSE) 授权，允许在遵守许可条件的前提下出售副本。

## 使用前须知

第一次使用时，请选择一个空文件夹作为工作区。升级前请导出完整备份并另存一份，旧版可能无法读取升级后的图谱。外部视频只保存引用，换设备时请另行保留原文件并重新授权访问。

应用通过系统目录选择器获取工作区授权。录音使用麦克风，悬浮快记需要悬浮窗权限。应用清单显式移除网络权限。反馈问题时请使用虚构笔记复现，避免公开工作区、备份和包含私人内容的截图。

工作区和导出的备份应按明文资料保管。遇到可能泄露或损坏数据的问题，请参考[安全与隐私反馈](SECURITY.md)。

## 源码与许可

项目自有源码采用 [MIT 许可证](LICENSE)。第三方依赖和模型保留各自许可，包括随应用打包的中文 OCR 模型，详见[第三方组件与资源](THIRD_PARTY.md)。构建前请核对[工具链版本](quality/toolchain.toml)和[开发环境](docs/engineering/environment.md)。离线脚本需要提前准备依赖缓存。

## 设计理念

**简单使用时足够轻，深入使用时又有足够的空间。** 参见[光脉设计理念与新旧功能评审方法](docs/design/principles.md)。

## 项目目录

| 路径 | 内容 |
| --- | --- |
| `apps/android/` | Android 应用、数据桥接、纯 Kotlin 模型及设备探针 |
| `crates/` | Rust 领域规则、事务、宿主文件系统与 JNI |
| `scripts/`、`quality/` | 构建验证入口、门禁实现和工具链基线 |
| `docs/design/` | 画布、媒体和界面规范 |
| `docs/protocols/` | 数据格式、持久化、冲突处理和恢复 |
| `docs/engineering/` | 构建、发布、开发环境与设备验收 |

- [工程约定](AGENTS.md) · [架构与协议索引](ARCHITECTURE.md) · [当前能力](docs/status.md) · [需求交接](docs/agy-handoff.md) · [最新交接](docs/handoff.md)
- [质量门禁](quality/README.md) · [发布流程](docs/engineering/release-readiness.md) · [真机验收](docs/engineering/physical-device-acceptance.md)

## 验证与开发命令

统一任务入口为 `python3 scripts/quality.py <task>`（需 Python 3.11+），[Justfile](Justfile) 提供短命令；离线环境建议使用 `./scripts/offline_test.sh <command>`（清理代理、启用 `CARGO_NET_OFFLINE=true` 并保留标准 `~/.cargo` / `~/.gradle` 缓存）。

进度与工具日志输出到 `stderr`；机器可读 JSON 报告输出到 `stdout` 并原子保存于 `target/quality/<task>.json`。退出码：`0` 通过、`1` 失败、`2` 未完整实现。`dev` 通过仅代表宿主 Rust 基础就绪，不代表 Android 集成就绪。

从项目根目录执行：

```bash
just dev                       # 宿主所有权、格式、严格 Clippy、nextest 与文档测试（6 项）
just check                     # 完整开发门禁：Rust/Kotlin/FFI/4-ABI/Debug APK/Lint/Shell（16 项）
just ci                        # 发布级门禁：check + Rust/Kotlin 覆盖率 + cargo-deny + Compose 静态检查 + Release APK/ELF/DEX（21 项）
just device                    # Android 15 25 阶段设备验收与容量基线（支持 --phase <name> 定向运行）
just release                   # 构建并校验四 ABI 签名 Release APK
just release-upgrade           # 隔离容器内的同签名 Release 覆盖升级与旧版恢复验证（3 项）
just coverage                  # 独立 Rust 生产代码行覆盖率（要求 ≥ 80%）

# 定向 Rust 变异门禁（支持 --iterate 增量复测）：
just mutate-write              # 单文档写入与恢复协议
just mutate-transactions       # 协调器与宿主执行器恢复关键分支
just mutate-workspace          # 挂载、扫描发布、文档合并与资源边界
just mutate-editor             # 编辑基线、合并证据、提交与恢复解析
just mutate-resolution         # 冲突选择、归档引用与日志交接恢复
just mutate-graph              # 图操作、结构校验、持久化与共享事务路径
just mutate-geometry           # 几何 DTO、v8/v9 跨版本恢复与预算边界
just mutate-canvas             # 画布增量、只读预览与会话历史接线
just mutate-recycle            # 回收闭包与结构恢复核心规则
just mutate-recycle-execution  # 回收执行、冲突选择与主动操作
just mutate-backup             # 备份编解码、预算、流式执行与原生资源边界
just mutate-tags               # 标签、链接、检索与观察边界
just mutate-draft              # 未提交草稿序列化与恢复边界
just mutate-publication        # Android renameat2(RENAME_NOREPLACE) 独占发布原语

# 离线统一封装入口：
./scripts/offline_test.sh preflight
./scripts/offline_test.sh check
./scripts/offline_test.sh device --phase media
./scripts/offline_test.sh all   # 串行执行：git diff --check -> ci -> device -> APK SHA-256 回读 -> release-upgrade
```

## 工具链与虚拟设备环境

```bash
[ ! -f ~/.config/dian/env.sh ] || source ~/.config/dian/env.sh
java -version
kotlin --version
rustup target list --installed
```

Redroid Android 15 依赖支持 BinderFS 的 WSL2 内核与 systemd 服务（完整说明见 [环境与运维文档](docs/engineering/environment.md)；不得在活动会话中直接执行 `wsl --shutdown`）：

```bash
systemctl status docker dian-redroid
adb connect 127.0.0.1:5555
adb -s 127.0.0.1:5555 shell getprop sys.boot_completed
scrcpy -s 127.0.0.1:5555
```

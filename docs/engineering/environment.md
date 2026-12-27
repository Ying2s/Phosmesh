# 开发环境与本地运维参考

准确的语言、SDK、NDK、Kotlin CLI 与质量工具校验和基线统一维护在 [quality/toolchain.toml](../../quality/toolchain.toml)。本文件记录本机 WSL2 与 Android 15 Redroid 虚拟环境路径及运维约束。

## 1. 本机路径与存储布局

| 项目 | 位置 |
| --- | --- |
| 环境变量入口 | `~/.config/dian/env.sh`（已在 shell 配置加载） |
| Android SDK 逻辑路径 | `~/.local/share/android-sdk` |
| Android SDK 实际路径 | `$ANDROID_HOME`（NTFS 大小写敏感目录） |
| JDK | `/usr/lib/jvm/java-27-openjdk` |
| Kotlin CLI 缓存 | `~/.cache/JetBrains/Kotlin/cli`（工程内统一使用 `./kotlin` 包装器） |
| 质量工具 JAR 缓存 | `~/.local/share/dian/quality`（`ktfmt` / `detekt` / `jacoco`） |
| 本地验收签名目录 | `~/.local/share/phosmesh/signing`（目录 `0700`、密钥 `0600`，不进仓库） |
| 内核导出产物 | `%WSL_KERNEL_DIR%`（`bzImage`、`modules.vhdx`） |
| Redroid 配置与数据 | `/etc/dian-redroid/compose.yaml`、`/var/lib/dian-redroid/data` |
| Redroid systemd 服务 | `/etc/systemd/system/dian-redroid.service` |
| Docker 代理配置 | `/etc/systemd/system/docker.service.d/dian-proxy.conf` |

- 标准 Cargo（`~/.cargo`）与 Gradle（`~/.gradle`）缓存保持在默认位置；离线执行通过 `./scripts/offline_test.sh` 统一清理代理环境变量并设置 `CARGO_NET_OFFLINE=true`。
- 离线工具链就绪预检：`./scripts/offline_test.sh preflight`。

## 2. WSL2 BinderFS 内核与回退

- 当前内核基于 Microsoft 官方 tag `linux-msft-wsl-6.18.58.1` 构建，启用了 Binder/BinderFS（`uname -r` 为 `6.18.58.1-microsoft-standard-WSL2-dian`）。
- `.wslconfig` 配置了 `kernel`/`kernelModules` 并保留 `mirrored`、`autoProxy`、`dnsTunneling`；原配置备份位于 `%USERPROFILE%\.wslconfig.dian-backup-<timestamp>`。
- **操作禁忌**：严禁在活动会话中执行 `wsl --shutdown` 或调用历史关机/环境收尾脚本。

若新内核异常需要手动回退，在 Windows PowerShell 执行：

```powershell
Copy-Item "$env:USERPROFILE\.wslconfig.dian-backup-20261111-232142" "$env:USERPROFILE\.wslconfig" -Force
wsl --shutdown
wsl -d archlinux
```

## 3. Redroid Android 15 服务与限制

- 容器镜像按固定摘要运行（见 [quality/toolchain.toml](../../quality/toolchain.toml)），持久化 `/data`，软件渲染 `1080×1920` / `420 dpi`，ADB 仅绑定 `127.0.0.1:5555`。
- `dian-redroid.service` 以 BinderFS 注册状态作为 `ExecCondition`，Docker 与 Redroid 随 systemd 在后台启动，不自动弹窗；需要界面时按需运行 `scrcpy -s 127.0.0.1:5555`。
- **环境边界**：Redroid 运行时 `SELinux` 为 `Disabled` 且采用软件渲染；虚拟设备通过不代表物理真机下的 SELinux Enforcing、相机/麦克风硬件链路、多形态触控或持续功耗达标。

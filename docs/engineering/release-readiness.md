# 发布打包、R8/JNI ABI 与升级验证规范

本文件定义 Phosmesh Release 构建、原生 ELF/DEX 校验与隔离覆盖升级验证的工程约束。具体每次交付的 APK SHA-256、证书摘要与最新验证记录见 [handoff.md](../handoff.md) 及 `target/quality/release-apk.json`。

## 1. 隔离构建与四 ABI 原生校验

- Release 原生输出使用独立的 [boltffi.release.toml](../../boltffi.release.toml)（输出至 `target/release-verification/`），严禁将 debug 原生库当作 release 产物认证。
- 使用 `just release` 或 `./scripts/offline_test.sh release` 生成签名候选包。打包直接使用 Release 生成的绑定与原生库，结束后还原 Kotlin 工程原有的生成文件。产物路径、APK 和各 ABI 的字节数与 SHA-256 记录在 `target/quality/release-apk.json`。
- Rust Release 使用 Cargo 的 `opt-level=3` 和完整 LTO（`lto="fat"`），每个 crate 使用单个代码生成单元。该配置减少代码生成边界，编译并行度相应降低。[Cargo Release 配置](../../Cargo.toml)
- `release`、`ci` 与 `release-upgrade` 通过 `four-abi-release-apk-elf` 门禁验证四种 ABI，包括 `arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64`。[门禁实现](../../quality/release.py)
  - 保留原始未裁剪链接产物用于诊断后，对最终发行 `.so` 执行 NDK strip 并核验去符号状态。
  - 验证 ELF `PT_LOAD` 段对齐：64 位 ABI 要求 `16 KiB`（`16384` B），32 位 ABI 保留 `4 KiB`（`4096` B）。
  - 使用 `zipalign -P 16` 校验 APK `16 KiB` 页对齐，确认不可调试标志、应用 ID/版本号与包含的四 ABI 库逐字节一致。

## 2. R8 压缩与最终 DEX JNI 契约

- Release 由 Kotlin CLI 生成 Android 打包工程，启用 R8 代码优化和资源裁剪。原生 C 胶水层按精确 JVM 类名与方法签名反向查找宿主回调，项目 R8 规则保留以下入口。[R8 规则](../../apps/android/app/proguard-rules.pro)
  - `com.dian.generated.PlatformStorageCallbacks` 的 `free(long)`、`clone(long)`、`perform(long, long, byte[])`
  - `com.dian.generated.BoltFfiErrorBufferException.<init>(byte[])`
- [quality/jni_dex.py](../../quality/jni_dex.py) 对最终签名 APK 运行固定 SDK `dexdump`，双向核对最终 DEX 与生成 C 胶水源码及 Kotlin 声明（含反向调用签名、托管原生方法与独立 C 导出），确保 R8 未裁剪必需的 JNI 入口且未引入多余反射保留。

## 3. 验收签名密钥与隔离升级门禁

- **本地验收密钥隔离**：本地验收签名密钥与口令存放于用户私有目录 `~/.local/share/phosmesh/signing`（目录权限 `0700`，文件权限 `0600`），严禁进入 Git 仓库、构建产物或质量报告，也不等同于应用商店正式发布身份。
- GitHub Actions 将 PKCS#12 的 Base64 和口令分别保存在仅允许版本标签的 `android-signing` 环境 Secrets 中，名称为 `PHOSMESH_KEYSTORE_BASE64` 和 `PHOSMESH_ACCEPTANCE_PASSWORD`。签名步骤在临时目录恢复材料，退出时清理。更换密钥前核实升级兼容性并同步更新证书指纹。
- [Android Release](../../.github/workflows/android-signing.yml) 仅在推送新版本标签时触发，要求提交属于 main 历史且标签与 Android versionName 一致。发布操作见[配置步骤](#github-release)。
- **隔离覆盖升级（`release-upgrade`）**：通过 [quality/release_device.py](../../quality/release_device.py) 在独占隔离的 Android 15 容器中运行同签名原地升级验证（从冻结基线 APK 升级至当前 Release 候选包），核验：
  - 包 UID、已有工作区字节、私有草稿/状态与 SAF 目录持久授权完整保留；
  - 新版能从旧版备份完整恢复至新目录并核对文件与空目录；
  - 读写升级前中断创建遗留的受支持 manifest（如真机升级场景的“打开已有工作区”恢复路径）。
- 证据完整读回归档后停止该独占测试容器，绝不卸载、清空或改签用户现有设备安装。

## 4. 真机放行边界

`ci` 与 `release-upgrade` 仅认证优化签名包构建、R8/JNI ABI、静态覆盖率及虚拟容器同签名升级。真实 Android 设备上的 SELinux Enforcing 行为、硬件相机/麦克风/外部视频流、多形态折叠屏视觉布局及持续功耗需通过实体设备真机验收（见 [physical-device-acceptance.md](physical-device-acceptance.md) 与 [phone-tablet-self-check.md](phone-tablet-self-check.md)）。


## GitHub Release

1. 准备与 [toolchain.toml](../../quality/toolchain.toml) 中 `ffi.cli_sha256` 一致的 Linux x86_64 BoltFFI。在同一仓库建立名为 `ci-tools` 的工具预发布，附上下面的 gzip 文件和上游许可，保留文件名。若已有该标签，向现有版本添加附件。工具归档用于构建，不应附在应用发行版中。工具随附的第三方许可需在对外分发前核对。

   ```bash
   set -euo pipefail
   expected=$(python3 -c 'import tomllib; print(tomllib.load(open("quality/toolchain.toml","rb"))["ffi"]["cli_sha256"])')
   test "$(sha256sum "$(command -v boltffi)" | cut -d" " -f1)" = "$expected"
   gzip -n -3 -c "$(command -v boltffi)" > "boltffi-$expected.gz"
   ```

2. 在 Settings → Environments 中将 `android-signing` 限制为 tag 类型的 `[0-9]*.[0-9]*.[0-9]*`，配置本节所述的两个环境 Secrets，建议要求人工审批。签名别名为 `phosmesh-acceptance`，证书摘要由 [sign_release.py](../../quality/sign_release.py) 固定。构建作业只使用临时验收密钥，不能分发其中间产物。
3. 在应用清单设置版本名称并递增 versionCode，完成本地 `./scripts/offline_test.sh all` 和真机验收。云端执行 Rust 和 Kotlin 测试、四架构发布检查，不能替代本地设备测试。
4. 先推送 main，再推送与 versionName 完全一致的版本标签，例如 `git push origin main`、`git tag 0.0.2`、`git push origin refs/tags/0.0.2`。标签不加 v。普通分支推送和 ci-tools 标签不触发编译。只允许可信维护者推送版本标签，尤其要审核签名工作流变更。
5. 标签必须指向 main 历史中的提交。仅发布作业请求 contents 写权限，复核远端标签和附件摘要，在现有标签上发布通用 APK、ARM64 APK 和 SHA256SUMS。带连字符的版本标为预发布。已有完整发行版保留原附件。不要移动已发布的版本标签。下载 phosmesh-signed 后在解压目录执行 `sha256sum -c SHA256SUMS`，临时签名的 android-release-input 仅用于同次运行作业间传递。

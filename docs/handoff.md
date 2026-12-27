# 2026-12-27 项目首页与公开准备

- README.md 和本记录。首页补充画布与时间线示例、快记、摘录、标签、备份及官方下载说明。保留 MIT 许可说明、隐私提醒、应用选择器和版本标签触发规则。无运行时代码变更。
- 对照应用源码、docs/status.md 和 0.0.1 发布附件核对功能与文件名。检查当前分支、标签及五份 Actions 日志中的常见凭据格式。公开后需用未登录请求核对首页和下载入口。

# 2026-12-27 版本标签触发 Android 发布

- .github/workflows/android-signing.yml、apps/android/app/module.yaml、Cargo.toml、Cargo.lock、docs/engineering/release-readiness.md 和本记录。初始版本 0.0.1，保留原签名、应用标识、存储与 UI 选择器，versionCode 递增到 24。仅推送版本标签触发，校验 main 历史与清单后签名，在同一标签发布。旧记录涉及重置前的版本。
- actionlint、git diff --check、Python unittest discover -s quality、cargo tree --locked --offline --workspace --depth 0 和标签匹配及拒绝测试通过。远端首次标签构建、升级和真机验收需另行核验。

# 2026-12-27 自动发布 Android 发行版

- .github/workflows/android-signing.yml、docs/engineering/release-readiness.md 和本记录。main 原触发范围接入签名、双 APK 上传与版本发布，手动可关闭发布。保持 android-signing 环境、证书校验、签名作业只读、发布作业无密钥、应用与选择器不变。
- actionlint .github/workflows/android-signing.yml、git diff --check 和 python3 -m unittest discover -s quality（39 项）通过。Actions 52116373971 的 build、sign、release 全部通过，正式标签 v0.1.0 指向 8c6ab81。两个附件重新下载后 SHA256SUMS、版本及架构、权限、apksigner 单签名及固定证书、zipalign 16 KiB 检查通过。云端包未实机安装。

# 2026-12-27 Android CI 工具依赖

- .github/workflows/android-signing.yml 在安装 SDK 前单独下载、解压并核对 BoltFFI，下载失败时列出所需附件。私有仓库 ci-tools 预发布已补齐固定版本工具与上游 LICENSE。保留哈希校验、main 签名隔离及全部应用选择器。
- actionlint .github/workflows/android-signing.yml 与 git diff --check 通过。推送后需核验 Actions 构建。签名和草稿仍由手动流程触发。

# 2026-12-27 Android 0.1.0（23）发布与升级

- Cargo.toml、apps/android/app/module.yaml、.github/workflows/android-signing.yml、quality/{sign_release,test_sign_release}.py、README.md、docs/engineering/release-readiness.md 及本记录。Rust opt-level=3、fat LTO、单代码生成单元，保留 R8、JNI、UI 选择器、存储契约和原签名。仅手动 main 可调用签名，草稿需另选。
- 重启前记录为 fmt、Clippy、Rust 501、Kotlin 202 通过。恢复后 actionlint、Python unittest discover -s quality 39 项、./scripts/offline_test.sh release-upgrade 三关通过。Android 15 独立容器验证 1→23 和额外的 alpha.21 22→23。后者使用 target/quality/stable010/direct.py 与旧探针，旧探针检查名称沿用 alpha.18/19，实际版本通过设备读取。通用包 SHA-256 e50fd9f40e0b15c1e6877999edd91ad64b53f8ffbae7dbccae7b9779538c0def。签名脚本两个输出校验通过，交付通用包使用升级测试原件，ARM64 7e19ff6efd9bad4049b9fb7c7bf0d679882dbd0395cf706cf676be09f284b7ab。
- 上次 R8 期间 WSL 连续内存压力。恢复时构建 scope 限制 4500 MiB、交换 512 MiB、CPUQuota 350%，Java 2450 MiB/3 核。22 次 wsl.exe 探测成功。源码快照 652 项归档核对通过。未执行远程 Actions、独立快照重建、全量 all 或实体设备验收。需准备 ci-tools 和 main 签名环境。

# 2026-12-27 MIT 许可与免费获取说明

- README.md 增加反对利用信息差转售的作者倡议，标准 MIT 授权不变。仅更新文档和本交接记录，保留 UI 选择器、签名与数据边界。
- r5 源码包与 r4 逐文件核对，649 项中仅 README.md 内容变化，LICENSE 与项目一致。未重编 APK，快照独立构建仍待验证。

# 2026-12-27 光脉 alpha.21 签名包与源码预览 r4

- apps/android/app/module.yaml 升至 0.1.0-alpha.21（22），更新 docs/handoff.md。保留包名、签名身份、UI 选择器、图格式 7、事务及 FFI 边界。
- 源工作树 ./scripts/offline_test.sh preflight、./scripts/offline_test.sh all 和 git diff --check 通过。CI 21 项通过，Rust 500 项、Kotlin 202 项通过。Android 15 Redroid 调试包 27 组 233 项检查通过，工作区未变，安装包哈希已读回。签名通用包隔离升级 1 → 22 通过。
- 另用 alpha.20 原包隔离验证 21 → 22，目录授权、工作区重开及备份恢复通过。两次升级容器均已停止。ARM64 精简包与通用包签名相同，保留条目、原生库摘要、版本和架构检查通过。
- 实体手机和平板、功耗、第三方再分发要求仍待复核，未公开发布。源码快照移除内部记录与私有签名工作流，未单独重新构建。
- 本地补充验证为 PYTHONPATH=quality python3 target/quality/preopen/direct21.py 和 PYTHONPATH=quality python3 target/quality/preopen/arm21.py。旧探针文案沿用历史版本，以 previous-acceptance.json 的实际安装版本和哈希为准。

# 2026-12-27 开源前架构与性能复核

- crates/core/src/{document.rs,document_tags.rs,backup.rs,hex.rs,lib.rs} 和 crates/core/tests/document_contract.rs 分离段落标记校验与正文复制，共用定长小写十六进制编码。保留身份、指纹、备份字节、重复标记拒绝及孤立标签移除规则。
- Android app 的 CaptureQueue.kt、MainActivity.kt、MediaImagePipeline.kt 限制分享队列与文本大小，拒绝不合规图片及无进展读取。data 的 BackupBytes.kt、BackupFileTree.kt 避免整块重复复制。保留已有 UI 选择器、交互确认、Rust 事务、模型和 FFI 边界。
- quality/android.py、quality/release.py、quality/test_apk_permissions.py 和 quality/README.md 增加合并后应用权限检查。README.md、SECURITY.md 说明数据保护和私密反馈方式。
- apps/android/model 下的 AssociationRoutes.kt、AssociationRoutesTest.kt 改用显式 ID 比较器，避免内联 sortedBy 引入 Comparisons.kt。保持手动控制点、方向、输入顺序和展示层边界，未放宽覆盖率检查。
- 源工作树定向验证通过。通过 PYTHONPATH=quality 调用 android.kotlin_format()、android.kotlin_detekt()、release.kotlin_coverage()，202 项模型测试全部通过，80 个生产文件行覆盖率 86.63%。PYTHONPATH=quality python3 -m unittest quality/test_apk_permissions.py 两项通过。git diff --check 通过。
- 上轮 ci 中断，覆盖率已单独复验，完整 ci、发布构建、设备、升级和实机验收仍待完成。仅供源码预览。
- 已按 native-artifacts.json 校验恢复中断前的调试绑定与四架构库，原 alpha.20 APK 与留存副本一致。旧发布报告留在本地备份目录，未作为当前构建证据。

# 2026-12-27 首次公开源码预览审计

- Cargo.toml、Cargo.lock 更新 serde、serde_json 和 url 相关依赖，保留 float_roundtrip。README.md、LICENSE、LICENSES/、THIRD_PARTY.md、.gitattributes、docs/engineering/phone-tablet-self-check.md 补充许可、兼容说明、换行规则和报告路径。scripts/generate_ruler_ticks.py 生成 apps/android/app/res/raw/ruler_tick_normal.wav 和 ruler_tick_accent.wav。保留 Android 资源名、交互选择器、工作区协议、事务、FFI 和签名边界。
- 源工作树 cargo deny --locked check 通过，保留 syn 多版本警告。./scripts/offline_test.sh check 全部通过，含 500 项 Rust 测试、201 项 Kotlin 测试、四架构原生库、调试应用和设备探针构建、Lint。调试 APK 中两份字库和两段声音与源码逐字节相同。公开快照省略内部工作记录与私有签名流程。
- 尚未执行完整 ci、device、release-upgrade 或真机验收。旧安装包未包含本次修复。发布二进制前需复核依赖、模型分发要求及签名连续性。

- 本地另清理 docs/handoff.md、docs/agy-handoff.md 和 docs/agy-ui.md 的机器路径。未变更远端或推送历史。

# 2026-12-24 光脉 alpha.20 签名打包与隔离升级验收（接续完成）

- 接续 GPT 在 apps/android/app/module.yaml 升至 versionCode 21（0.1.0-alpha.20）后中断的 release 打包流程：先将中断遗留的 target/release-verification/phosmesh-native-staging-985avlg6 调试原生库与绑定按 target/quality/native-artifacts.json 校验哈希后完整还原。保留全部既有代码编辑、选择器、图格式 7、Rust 事务边界、品牌资源与本地验收签名身份，未向商店发布。
- 在最终 versionCode 21 工作树上依次通过 ./scripts/offline_test.sh preflight、./scripts/offline_test.sh release（target/quality/release.json 与 release-apk.json）、./scripts/offline_test.sh release-upgrade（target/quality/release-upgrade.json 与 release-upgrade-acceptance.json，隔离 Android 15 Redroid 容器基线 1 → 21 覆盖升级通过并停止容器），以及 PYTHONPATH=quality python3 target/quality/fix24/direct20.py（target/quality/fix24/previous-acceptance.json，沿用 probe18 独立探针对 alpha.19 原包 20 → 21 隔离覆盖升级，UID、SAF 授权、工作区与备份恢复通过并停止容器）。git diff --check 通过。
- 执行 PYTHONPATH=quality python3 target/quality/fix24/arm20.py 从已验证通用包筛选生成 ARM64 精简包，经 16 KiB zipalign 重签、签名证书与 alpha.19 比对、保留条目逐字节核对及 lib/arm64-v8a/libdian_native.so SHA-256 与 aapt2 清单校验通过。两包已复制到 Windows Downloads 并通过 PowerShell Get-FileHash 读回核对。
- 版本号从 20 升至 21 后未重跑全量 check（升版前一刻已在 target/quality/fix24/final.log 通过）、全量 ci 和全量 27 组 device；ARM64 实体手机安装、小屏大字号、不同厂商悬浮窗边界与功耗仍待实机验收。升级图格式后旧版应用无法打开工作区。

- phosmesh-0.1.0-alpha.20.apk  a973a8b3d43eb6ae92bcd11c15f99996fa5c469bdf296b0cadba437c99db48e8
- phosmesh-0.1.0-alpha.20-arm64-v8a.apk  97578de13db14dfdb85b5bf87b67257f4ebe626d7c9a4fcd9dbe484eeabcf189

# 2026-12-24 模块全局回收、连线删除与避让、桌宠自由落点和雷达加速

- crates/core/src/recycle.rs、application/src/recycle_transaction.rs、native/src/runtime/recycle.rs、core/tests/line_tools_contract.rs、host-fs/tests/recycle_store_contract.rs、docs/protocols/recycle-actions.md。全局回收包含端点关系及零展示定义，恢复防止关系身份冲突与缺失端点。保留原事务、旧档及显式局部移除；不按无位置自动清理旧正文。
- Android data 的 RecycleWire，model 的 AssociationRoutes、AssociationEndpoints、CanvasHitTest、LineGeometry、CanvasLineBox、CanvasBoxSelection、CanvasInteraction、CanvasInteractionTools、SharedRelations、WorkspaceTrash 和 AssociationRoutesTest、LineToolsTest、WorkspaceRecycleNavigationTest。app 的 AssociationToolbar、CanvasToolActions、ModuleDraft、NodeQuickDetails、GraphEdges、RelationLabelsOverlay、RecycleActionPanel、TrashPanel、FloatingDiary、FloatingPetPhysics、FloatingPetView、JoystickKinematics、ViewportRadar。保留「只删这个点」「从本画布移除」「确认移入回收站」，点删叶节点先预览全局范围，引用选择器可清理旧模块。按展示 ID 分开同一对端点的自动路径，手工曲线优先，空框只提供候选。雷达按短边四分之一且至少 128 px 计算，保留底边抬升。桌宠松手保留横纵位置，左右边缘收回。
- device-check 的 CanvasQuickChecks、CanvasLineChecks、SharedRelationChecks、CrossCanvasChecks、RecycleActionChecks。初轮 Detekt、编译、Lint 问题已修复，最终 ./scripts/offline_test.sh check 退出 0，Rust 500、Kotlin 201（target/quality/fix24/final.log）。质量脚本 verify_cached_study_apks、device_acceptance 使用相同应用和探针，Android 15 fix24-results.json 的 recycle-active 7、canvas-controls 20 通过，canvas-tools 初轮子节点定位超时，单独补跑 fix24-lines5.json 25 项通过，原有 22 文件未变。git diff --check 通过。独立 Redroid 的 pet.sh 检查自由位置、左右收起与拖出，RadarCheck.java 验证三种尺寸五方向阈值，均在最终可见性调整前的调试构建执行。视频在 Windows Downloads。
- 未跑全量 ci、全量设备、签名升级和实体机，未更新 alpha.19 安装包。旧局部回收残留需用户在引用已有中选择具体模块后确认删除。多选仍处理位置；手工曲线、密集障碍物无法保证完全无重叠。桌宠触感与不同厂商悬浮窗边界待实机复核。

# 2026-12-24 光脉 alpha.19 签名与升级验收

- apps/android/app/module.yaml 升至版本号 20，沿用 com.dian.app 与本地验收签名。保留现有选择器、图格式 7、Rust 事务和应用边界。未向商店发布。
- ./scripts/offline_test.sh all 成功，git diff --check、ci 21 项、Android 15 Redroid 全 27 组共 232 项、双包安装回读、release-upgrade 均通过。原有 22 文件未变。标准基线 1 → 20，额外直升首次因旧探针等待版本 1 标题而中止，随后使用 target/quality/alpha19/probe18 中独立的当前菜单适配探针（DianInstrumentation、UpgradeChecks、BackupChecks）和 direct.py 对 alpha.18 原包 19 → 20 隔离升级，UID、授权、工作区及备份恢复通过。见 target/quality/alpha19/all.log、previous-acceptance.json、arm.py 和标准报告。
- Windows Downloads 下通用版与 ARM64 版（筛选后对齐重签，保留项逐字节比对），Windows Get-FileHash 已核对。未测 ARM64 实机、商店签名及实体机功耗。升级图格式后旧应用无法打开工作区。

- phosmesh-0.1.0-alpha.19.apk  3508afd62e2bd121fb3730a3e2ff60eb0569962cca5c1601fef038ca6bc77abb
- phosmesh-0.1.0-alpha.19-arm64-v8a.apk  e1041a15f2319c607fc4556a5412d52e2ff37988ed75a1817598b8f7da1f5a66

# 2026-12-24 关系星图切换动效与实录

- apps/android/app/src/com/dian/app/RelationshipDialog.kt、RelationshipDiagram.kt、RelationshipMotion.kt。参考用户录屏的中心切换与高亮。旧星群仅绘制，按匹配的关系端点起飞，节点、标题和分类分时显示，选中高亮与单次光点，缩放围绕手势中心，按钮复位可打断，系统关闭动画时跳过过渡。保留点阵、主题、方向、隐性关系限制、「中心模块」「切换中心」「定位」「上一个中心」与原白板视口。未改数据协议、图布局算法、品牌、签名、版本或探针。
- Detekt 首次分层淡入改动超出单文件函数数上限，已将计算移入 StarFlight。最终 quality/android.py 的 kotlin_format、kotlin_detekt、android_ownership、android_build，quality/device_run.py 的 verify_cached_study_apks、device_acceptance(["structure"]) 及 git diff --check 通过。Android 15 Redroid 18 项，原有 22 文件未变。见 target/quality/star24-structure.json 与 target/quality/star24/{recheck,validated}.log。独立 Redroid 使用同哈希应用，示例 Starlight 的 graph.json 浏览前后 SHA-256 相同。录屏裁去系统栏并静音，target/quality/star24/光脉-星图动效实录-20261224.mp4 完整解码并核对 Windows 下载副本。
- 未跑完整 check、CI、全量设备、签名升级或实机。高密度节点、大字号、系统减弱动画与实体机帧率仍需专项验证。未发布新版。

# 2026-12-24 AGY 界面审计、关系操作与跨导图验收

- Android app 的 CanvasPanel.kt、CanvasToolActions.kt、ContextToolbarOverlay.kt、GroupPlacementBar.kt、LineBoardHandles.kt、RelationLabelCards.kt、RelationLabelsOverlay.kt 调整连线与落位工具栏、分组列表和手柄及折叠箭头避让。model 的 CanvasSwitch.kt、CanvasSwitchTest.kt 让弹窗和提交统一使用查看模式标识。FloatingDiary.kt、FloatingPetView.kt 移除窗口外触摸监听，熄屏取消长按并收回桌宠。HumanReadableErrors.kt 恢复循环、授权、未完成恢复和扫描拒绝提示。保留「知道了」「收起」「反转方向」「关联起点手柄」「取消引用」「返回画布视图」，未改 Rust、图协议、FFI、签名、品牌和质量阈值。
- device-check 的 CanvasLineChecks.kt、SharedRelationChecks.kt、CrossCanvasChecks.kt、StructureChecks.kt、UiDriverActions.kt、TimelinePart5Checks.kt 补语义升级取消、同向去重、反向保留、逐条选线、跨板取消及确认和精确撤销。节点边界单次取样，等视口稳定后验证空白松手和双指取消。时间线等待详情卡或雷达。独立 Redroid 的宽屏引用后位置 12→14、展示 3→6、共享关系仍为 3，撤销后图文件逐字节一致。预置悬浮权限和样式，快记指定同日父事件后 Markdown 仅一处 AGYmemo731。target/quality/agy24 下保存证据和光脉-AGY界面实拍-20261224.html，19 张原图含修复过程与最终调试界面，Windows 下载副本 Get-FileHash 一致。
- 早期 check 有 Detekt 长方法和中间 APK CRC 失败，未用坏包。中途 check 通过后又改了箭头避让和错误提示。./scripts/offline_test.sh check 的 agy24/verified.log 中 Rust 499、Kotlin 200、应用和探针构建通过，Lint 时进程中断，不能认作最终完整 check。单独重跑 quality/android.py 的 android_lint 和 shell_contracts 通过（recheck.log）。最终仅改探针后 quality/device_run.py 的 build_probe、verify_cached_study_apks，quality/android.py 的 kotlin_format、kotlin_detekt、shell_contracts 和 git diff --check 通过。
- Android 15 emulator-5554，首次中断遗留触点经 input touchscreen motionevent CANCEL 清除。quality/device_run.py 的 device_acceptance 分轮验证同一应用 eccf2d933b223955e62a884ddd09f81cacfdee2eb5069b849a9bb4f81ef1e85c。target/quality/agy24-device.json 通过 conflict 8、permission 5、canvas-controls 20、drag-release 5、creation 13，agy24-touch.json 通过 structure 18、canvas-gestures 13。前两份总体失败，余项修复探针后 agy24-focused.json 通过 canvas-tools 24、timeline 9。共 9 组 115 项，原有 22 文件未变。见 agy24/verified-phases.json，最终双包安装回读匹配 installed.sha256，前七组用改探针前版本。
- 未做全量设备、完整 CI、签名升级及实体机验证，未发布新包。待验高密度图谱、极窄窗口和系统大字、桌面组件、权限往返、熄屏功耗及跨午夜轮播。旧包不可打开已升级的图。

# 2026-12-23 时间线默认页修复、双画布与语义连线接口

- AGY 从 docs/agy-ui.md 接续，Windows 下载副本 Phosmesh-AGY-UI-20261223.md 已通过 Get-FileHash 复核。同步 ARCHITECTURE.md、docs/{agy-handoff,status}.md、docs/design/relationship-graph.md、docs/protocols/{graph-persistence,recycle-actions,geometry-restoration}.md。保留现有模块尺寸、品牌与本地签名，排除独立关系副本。
- Rust core 的 graph.rs、graph_edit.rs、point_creation.rs、relation_preview.rs、shared_relations.rs、recycle.rs 和 tests/{line_tools_contract,multitrack_contract}.rs，application 的 graph_store.rs、recycle.rs，native 的 runtime.rs、runtime/points.rs、tests/support/line_runtime.rs。明确确认升级到图格式 7，回收档案 8，原事务信封不变。类型独立于自由名称，同向同类型定位现有展示，普通连线仍复用同向边。保留图 1–6，不自动升级。
- Android model 的 CanvasSwitch、CanvasGroupMove、CanvasInteraction、RelationPresets、SharedRelations、Workspace、WorkspaceController、WorkspaceRecycle、WorkspaceLines、SelectedAssociation、PointCreation 与 CanvasSwitchTest，data 的 GeometryWire、PointWire、RelationWire、WireEncode。新增上一画布往返、跨导图引用预览和确认、标签及同向分组、预设选择。app 的 TimelineVisit、PhosmeshApp、CanvasPanel、TrackStreamPanel、GroupPlacementBar、AssociationToolbar、SharedRelationControls 仅接入会话状态、预览来源及格式兼容。device-check 的 TimelineMultitrackChecks 覆盖默认详情、回白板添加自由子事件、删父事件与撤销、退出重进。保留「时间线详情页」「返回画布视图」「设为默认打开详情页」「已设为默认打开详情页」「画布操作区」「只删这个点」。
- Detekt 首次 13 项，拆分后剩 1 项，再修正通过。最终 ./scripts/offline_test.sh check 16 项通过，Rust 499、Kotlin 200，零跳过。见 target/quality/dec23-check.log。质量脚本 verify_cached_study_apks 与 device_acceptance 在 Android 15 Redroid emulator-5554 使用最终调试包，timeline 9、structure 18、canvas-tools 22 项通过，原有 22 文件未变，双包哈希吻合。见 target/quality/dec23-final-acceptance.json。git diff --check 通过。
- 新预设、标签绘制、跨导图引用和往返还需要 AGY 接入口与端到端验证。时间线仅保留本次访问各轨道列表位置，日期联动和切换样式需继续。图谱重做、视觉减法、多选样式、平板、悬浮快记和动态桌宠由 AGY 接续。未跑完整 CI、全量设备、签名升级、实机或发布新版，alpha.18 未更新。勿让旧应用打开升级后的图。

# 2026-12-23 共享关系 alpha.18 验收与交付

- 接续 12 月 22 日暂停点，仅更新 docs/handoff.md。保留所有未提交修改、「记今天」「主线记录」「预览正文」「摘录内容」选择器、图格式 6、Rust 持久关系边界、签名及品牌资源。
- 项目根 CARGO_BUILD_JOBS=2 JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Dorg.gradle.daemon.idletimeout=10000" ./scripts/offline_test.sh all 退出 0。见 target/quality/offline-test-all-20261222-231530.log 和同目录 ci、device、device-acceptance、release-upgrade、release-upgrade-acceptance、release-apk JSON。git diff --check、CI 21 项（Rust 498、Kotlin 196，零跳过）、Android 15 Redroid 27 组含 creation 与 canvas-controls、应用和探针安装回读哈希、隔离升级 3 项均通过。原有 22 文件未变，版本 1 → 19，容器已停止。
- PYTHONPATH=quality python3 target/quality/r6-arm-draft.py 通过。通用包与升级候选哈希相同，证书与 alpha.17 一致。ARM64 从通用包筛选后重新对齐签名，验证版本、架构、保留内容及原生库。Windows Downloads 下 phosmesh-0.1.0-alpha.18.apk 和 phosmesh-0.1.0-alpha.18-arm64-v8a.apk 经 Get-FileHash 复核，SHA-256 分别为 d753b6fc3b141eab2746127990e3a9873c34390eed6137e3822fabcb9d2df758 和 1dc56e92e70047384d2087b2523cb9770cb8d563d65b3f9a25e1e309af5d9c79。
- 本地验收签名。未直接测试 alpha.17 升级、ARM64 实机、小屏、大字号及跨画布共享删除恢复全流程。时间线阅读、桌面组件与悬浮快记后续工作见 docs/agy-handoff.md。

# 2026-12-22 共享关系 alpha.18 验收暂停

- 工作树接续上次未入账的图格式 6、共享关系写入与回收、Android 命名与展示、版本 19。保留现有未提交及未跟踪文件。本次修改 docs/agy-handoff.md、docs/engineering/{device-acceptance,physical-device-acceptance}.md 与 apps/android/device-check/src/com/dian/devicecheck/{CreationChecks,QuickEditCardChecks}.kt。保留「记今天」「主线记录」「预览正文」「摘录内容」等选择器，未修改业务代码、签名身份或品牌资源。
- 修改探针前 ./scripts/offline_test.sh all 的 CI 21 项通过，见 target/quality/r6-ci-before-probe.json。Redroid emulator-5554 全量 27 组中 25 组通过，含共享关系升级、取消、改名、隐藏和撤销。原有 22 文件未变。r6-device-before.json 中 creation 仍期待同日重复创建，canvas-controls 等待预览按钮超时，未进入安装包回读和升级门禁。
- 创建探针改为验证同日唯一主节点、轨道、再次打开图和文档不变及无 pending。快捷编辑等待标题落盘和自动保存再重新定位预览。首次 Detekt 报类函数过多，拆出文件级辅助函数。修正后 kotlin_detekt、build_probe 和 device_acceptance 定向 creation、canvas-controls 通过，见 target/quality/r6-retest.json。
- 依用户要求在第二次 all 的 android-app-build 暂停，进程已停止，退出 143。target/quality/r6-ci-paused-1749.json 保留中断时 running 状态，日志 offline-test-all-20261222-174252.log。已通过 ownership-tests、ownership、rust-fmt、rust-clippy、rust-tests、rust-doc-compile-and-tests、rust-unused-dependencies、android-ownership、kotlin-format、kotlin-detekt、generated-ffi-four-abi、kotlin-behavior-tests，Rust 498、Kotlin 196、均零跳过。最终完整 CI、全量设备、安装包回读、release-upgrade 均未完成。
- 续跑先核对工作树，项目根执行 CARGO_BUILD_JOBS=2 JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Dorg.gradle.daemon.idletimeout=10000" ./scripts/offline_test.sh all。已有通用包仅为改探针前候选，未交付。最终升级验收后核对通用包哈希、版本及 alpha.17 证书，审查 target/quality/r6-arm-draft.py（未运行）后用 PYTHONPATH=quality 生成并核验 ARM64 包，复制两包到 Windows 下载目录并复核。实机、小屏、大字及跨画布共享删除恢复仍待验证。

# 2026-12-21 共享关系离线预演与跨画布导图引用

- Rust core 的 identity.rs、lib.rs、graph_delta.rs、relation_preview.rs、relation_preview/{group,history}.rs、tests/line_tools_contract.rs，application 的 graph_store.rs，host-fs 的 examples/relation_preview.rs、tests/graph_store_contract.rs，docs/design/relationship-graph.md、docs/protocols/graph-persistence.md、docs/status.md。保留 Android 选择器、FFI、图格式 1–5、回收格式和原事务槽。未修改 Android 或真实工作区。候选封装不被 GraphState 接受。
- 旧边按身份独立建立有向关系，跨画布展示不复制正文。预演导图选区内父子和普通关联、重复引用、共享改名、独立副本、移除最后展示、显式删除范围、撤销重做、子画布随实例移除和恢复。恢复拒绝缺失关系及身份占用，保留后续改名。预览按 GraphSession 精确原字节复核，检查工作区与待处理事务。
- 首个测试在尚无 RelationPreview 时编译失败。最终 CARGO_BUILD_JOBS=2 ./scripts/offline_test.sh dev 六项通过，Rust 495 项通过、零跳过。cargo build --locked --offline -p dian-host-fs --example relation_preview 通过。对 focus-final-{structure,canvas-gestures,canvas-tools} 归档内清单和图的临时副本各运行两次，格式 1、2、5 统计重复一致，清单和图哈希不变，无 pending。见 target/quality/relation-preview-copies.json。git diff --check 通过。
- 仅离线预演。未开放图写入、旧图提交、持久回收档案、顶层画布独占文档保护、迁移中断恢复或 Android 引用界面。时间线选区暂拒绝。后续需验证上述路径及备份兼容，再开放升级。未跑 check、ci、device、release-upgrade 或实机，未签发 APK。

# 2026-12-21 关系图谱画布聚焦、屏外提示和原位恢复

- 接续未入账的 Android model RelationFocus.kt、RelationFocusTest.kt，app RelationFocusBoard.kt、RelationFocusHints.kt、GraphBoard.kt、RelationshipDialog.kt，device-check StructureChecks.kt、RelationshipChecks.kt，以及 docs/status.md、docs/design/relationship-graph.md、docs/engineering/{device-acceptance,physical-device-acceptance}.md。新增修复涉及 app BoardViewport.kt、BoardViewportFocus.kt、CanvasSelectionFocus.kt。保留「更多」「关系图谱」「画布聚焦」「关联列表」「回到原位」「退出聚焦」「退出命中临时展开」等选择器。仅用可投影的当前实例指示方向，普通窗口上限四组，紧凑窗口两组。沿用编辑视口的倍率和中心，探索用临时视口。未改 Rust、数据层、图协议、撤销历史或品牌资源。
- 原 structure 在添加分支后退出聚焦失败，target/quality/focus-diagnostic.json 复现编辑节点向下偏移 175 px。先收起保存提示的对照中聚焦通过，但后续跨画布定位偏离中心。正式探针保留保存提示，加入双指缩放和位置诊断，仍严格比对原节点边界、图文件和待处理事务。浏览期间按画布窗口原点变化补偿平移，避免尺寸变化重复居中。离开画布时取消旧视口动画，避免取消目标画布的定位。两次 Detekt 长函数失败后中止的构建未计通过，拆分提示框和视口生命周期。Lint 首次报 SyntheticAccessor，将方向判断移入 RelationFocus。
- 最终 CARGO_BUILD_JOBS=2 JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Dorg.gradle.daemon.idletimeout=10000" ./scripts/offline_test.sh check 16 项通过，Rust 489、Kotlin 194。quality/device_run.py 的 device_acceptance 在 Android 15 Redroid emulator-5554 分组通过 structure 18、drag-release 5、canvas-gestures 13、canvas-tools 21。target/quality/focus-final-*.json 的应用、探针与构建报告哈希一致，原有 22 个文件未变更。已目检最终聚焦、屏外提示截图并核对 Windows 下载副本哈希。git diff --check 通过。
- 未运行全量 device、ci、release-upgrade 或实体机，未发新版。仍需小屏、大字、密集同向目标及实机性能验证。未实现共享关系身份与迁移、隐性关系保留及回收、关系命名等协议，时间线阅读和桌面快记后续事项见 docs/agy-handoff.md。

# 2026-12-20 只读跨画布普通关系图谱

- Android model 的 Workspace.kt、RelationExplorer.kt、RelationExplorerTest.kt，data 的 WireDecode.kt、RelationWire.kt，app 的 DialogRequest.kt、WorkspaceDialogs.kt、NodeToolbar.kt、NodeQuickDetails.kt、RelationshipDialog.kt、RelationshipDiagram.kt，device-check 的 StructureChecks.kt、RelationshipChecks.kt，docs/design/relationship-graph.md、docs/status.md 和 docs/engineering/device-acceptance.md。导图「更多 → 关系图谱」，查看模式及时间线从模块详情进入。显示一层普通关系，图中最多四条，完整列表可按当前位置和方向筛选、切换中心、回退、定位目标实例。保留建立普通关联、引用为子节点、调整父节点等选择器。沿用 Rust 输出和临时定位，不改存储、FFI、折叠状态或关系身份，未改多选及智能对齐外观。
- 两次组合设备进程在 canvas-tools 期间以 143 结束，原因未确认，未把中断报告计作通过。已按台账归档读回并清理两份测试目录。首张截图拍到菜单，补等待界面稳定及跨板定位居中验证。最终使用 quality/device_run.py 的 device_acceptance 分组在 Android 15 Redroid emulator-5554 执行 structure 17、drag-release 5、canvas-tools 21、canvas-gestures 13，target/quality/relations-{structure,drag-release,canvas-tools,canvas-gestures}.json 全通过，用户文件未变更。已检查图谱界面截图并核对 Windows 下载副本。
- 最终 CARGO_BUILD_JOBS=2 JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Dorg.gradle.daemon.idletimeout=10000" ./scripts/offline_test.sh check 全 16 项通过（Rust 489、Kotlin 191），应用和探针哈希与上述四份报告一致。git diff --check 通过。
- 本轮仅查看已有普通关联。关系命名、共享引用与副本、弱关联和最后一处展示移除后的保留机制仍需独立协议；屏外方向提示、实机大字及高密度性能待验。未跑完整 ci、全量 device、release-upgrade 或实体机，未签发新版。

# 2026-12-20 普通关联轮廓锚点与显式升级

- Rust core 的 graph.rs、graph_lines.rs、graph_delta.rs、graph_edit.rs、graph_view.rs、recycle.rs，application 的 graph_store.rs、canvas_delete.rs、recycle.rs，native 的 runtime.rs。图版本 5 单独保存关联两端方向，回收档案版本 6。沿用旧图精确字节保护和事务信封。打开旧图不升级，用户确认后先完成升级并读回，再提交锚点。旧应用无法读取升级后的工作区。锚点编辑可撤销，格式升级不可通过撤销回退。
- Android model 的 EdgeAnchors.kt、AssociationEndpoints.kt、AssociationPath.kt、AssociationRoutes.kt、LineTools.kt、SelectedAssociation.kt、Workspace.kt、WorkspaceLines.kt；data 的 GeometryWire.kt、LineWire.kt、WireEncode.kt；app 的 AssociationToolbar.kt、BoardReconnect.kt、GraphEdges.kt、LineToolPanel.kt。保留关联起点手柄、关联终点手柄、更换起点、更换终点、曲线与自由线选择器。轮廓松手固定方向，「更多 → 恢复自动锚点」清除角度。换接只重置被换接端，反转交换锚点。保持存储规则归 Rust，未修改智能对齐及多选外观。
- 测试涉及 core 的 line_tools_contract.rs、multitrack_contract.rs、host-fs 的 graph_store_contract.rs、native 的 support/line_runtime.rs、model 的 EdgeAnchorsTest.kt、device-check 的 CanvasLineChecks.kt。更新 ARCHITECTURE.md、docs/status.md、docs/protocols/{graph-persistence,geometry-restoration}.md、docs/design/media-and-canvas.md。
- 初轮 check 的旧未知版本用例把 5 视为非法，改为新上界加一，另测缺失映射和不合法锚点。补测升级各持久化边界的中断恢复及原生过期令牌、撤销。最终 CARGO_BUILD_JOBS=2 JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Dorg.gradle.daemon.idletimeout=10000" ./scripts/offline_test.sh check 全 16 项通过（Rust 489、Kotlin 188）。quality/device_run.py 的 device_acceptance 在 Android 15 Redroid emulator-5554 串行 canvas-tools 21、drag-release 5、canvas-gestures 13、structure 15 项通过。target/quality/anchor-canvas.json 的应用和探针哈希与最终构建一致，用户文件未变更。归档核对顶部 270° 与另一端自动、原曲线和自由线保留。git diff --check 通过。
- 未跑完整 ci、全量 device、release-upgrade 或实体机，未签发新版。版本 3 直升 5、不同形状、端点反转和换接的锚点规则有模型或核心测试，需补真机专项。跨画布共享关系、图谱、时间线阅读和桌宠细节仍待继续。

# 2026-12-20 普通关联局部绕行与图坐标精确读回

- Android model 的 AssociationRoutes.kt、AssociationEndpoints.kt、CanvasHitTest.kt、LineGeometry.kt、SpatialGrid.kt、AssociationRoutesTest.kt，app 的 GraphEdges.kt，device-check 的 CanvasQuickChecks.kt 和 RouteChecks.kt。普通关联按显示几何尝试有限范围的绕行，绘制、命中、换接手柄和控制点插入共享路径。保留手动曲线、原选择器、父子、自由线和时间链，未移动节点或写入自动控制点。超长、密集或无解时回退原直线。docs/design/relationship-graph.md 补充共享关系迁移设计，未启用新格式。
- 首次 check 的 Lint 报四处 SyntheticAccessor，已将几何方法移进使用类。target/quality/route-initial.json 的绕行点击通过后撤销原图比对失败，事务归档证实另一画布的坐标 98.15873718261719 读回为 98.1587371826172。crates/core/tests/graph_edit_contract.rs 的 undo_preserves_unrelated_fractional_coordinates 在修前精确位比较失败，Cargo.toml 为既有 serde_json 启用 float_roundtrip 后相同测试通过。未放宽原图比对，未改版本、存储格式、事务基线或 FFI。
- 最终 CARGO_BUILD_JOBS=2 JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Dorg.gradle.daemon.idletimeout=10000" ./scripts/offline_test.sh check 全 16 项通过（Rust 486，Kotlin 183）。quality/device_run.py 的 device_acceptance 在 Android 15 Redroid emulator-5554 串行 canvas-tools 20、drag-release 5、canvas-gestures 13、structure 15 通过。target/quality/route-canvas.json 已核对应用和探针哈希及用户文件未变更。git diff --check 通过。
- 最终包复跑了独立门禁的两个设备阶段。未跑完整 ci、全量 device、release-upgrade 或实机，未签发新版。仍需大图性能、屏外复杂遮挡和实机触控验证；手动轮廓锚点、关系协议迁移与图谱、时间线及桌宠待继续。

# 2026-12-20 多选拖动松手闪回修复与独立门禁

- app 的 BoardGroupDrag.kt、BoardGestures.kt、BoardDragMotion.kt、BoardViewport.kt、BoardProjection.kt。选区按住、回弹、等待保存沿用普通单拖的动效与提交跟踪，整组共享位移，先接管落点再清预览。保留碰撞拒绝、固定、双指取消、原图版本与一步撤销；不改 Rust、FFI、存储。智能对齐美术与「多选」文字按钮仅记录于 docs/design/visual-and-motion.md，未改外观。
- device-check 的 DragReleaseChecks.kt、CanvasGestureChecks.kt、DianInstrumentation.kt，Justfile、scripts/{quality.py,offline_test.sh}、quality/{device_run.py,test_device_selection.py,README.md}、docs/engineering/device-acceptance.md。拖动变更运行 ./scripts/offline_test.sh drag-release，完整 device 也含新增阶段。保留普通单拖快甩和停住松手原探针及阈值。
- 旧 alpha.17 Debug 配新探针，普通拖动通过，多选一个松手底边 1070 → 890 → 1071，连续五个样本回原位，target/quality/drag-release-red.json。修复后 JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Dorg.gradle.daemon.idletimeout=10000" ./scripts/offline_test.sh drag-release 全四项通过，Android 15 Redroid drag-release 5、canvas-gestures 13。原包和探针用 device_acceptance 复跑两组及 structure 15 通过，用户文件未变。报告 target/quality/drag-release{,-acceptance,-confirm}.json。局部 ktfmt、Detekt、质量脚本单测 36、bash -n scripts/offline_test.sh、git diff --check 通过。
- 截图不能覆盖每个显示帧。未跑完整 check、ci、device、release-upgrade 或实机，未重签。后续继续关系路径与协议、图谱、时间线及桌宠。

# 2026-12-20 普通关联端点拖动换接与 alpha.17 签名体验包

- Android app 的 BoardReconnect.kt、BoardGestures.kt、BoardViewport.kt、GraphBoard.kt、RulerFeedback.kt、AssociationToolbar.kt、module.yaml，model 的 AssociationEndpoints.kt、ShapeGeometry.kt、LineToolsTest.kt，device-check 的 CanvasLineChecks.kt。选中普通关联后沿实际路径显示空心起点和实心终点，更多菜单可关闭拖动。沿用更换起点、更换终点、曲线控制点、调整宽度和调整高度选择器。合法目标按节点形状高亮，空白、歧义、双指、同向重复或过期选择不提交，复用原关系和一次 Graph 撤销。未改 Rust、FFI、存储和结构边。
- 局部 Detekt 初检四处超限已拆分修正。JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Dorg.gradle.daemon.idletimeout=10000" ./scripts/offline_test.sh check 16 项通过，Rust 485、Kotlin 179。版本号在 Rust 测试期间递增为 18，Android 门禁和打包均在其后，Debug 版本已读回。quality/device_run.py 的 device_acceptance 在 Android 15 Redroid emulator-5554 串行 canvas-tools 19、canvas-gestures 13、canvas-controls 20 项通过，含拖动取消、开关、松手写入、撤销及缩放后调整大小。target/quality/endpoint-drag.json 已核对应用、探针哈希及用户文件未变更。git diff --check 通过。
- 同一环境 ./scripts/offline_test.sh release-upgrade 三项通过，通用包隔离升级版本 1 到 18。target/release-verification/phosmesh-0.1.0-alpha.17.apk SHA-256 aaca94647cb551b7fa813fb869335064ded1bb96836d86d222299c48d6052afa，精简 phosmesh-0.1.0-alpha.17-arm64-v8a.apk SHA-256 91c7e34b989406707af867cd1028e8277f29f1db9972741718f3679c00763ed2。ARM64 用 quality/release.py 的 sign_apk 对齐重签，核对保留条目、架构及版本。两包签名证书与 alpha.16 一致，Downloads 副本经 Windows 侧读回核对 SHA-256。
- 未跑完整 ci、全量 device、alpha.16 直接升级或 ARM64 实机。待体验小倍率和密集节点端点误触、超视口节点缩小和松手首帧。手动轮廓锚点、共享关系及图谱需持久化设计；其余批量编辑、时间线阅读和桌宠动效与轮播待继续。

# 2026-12-20 带曲线关联的起点换接、反转和恢复直线设备验收

- apps/android/device-check/src/com/dian/devicecheck/CanvasLineChecks.kt 在重开导图后沿用「连线」「更多」「更换起点」「反转方向」「恢复直线」「撤销」入口。逐次比对完整图，验证关系身份、单个相对控制点的保留和反转、恢复直线及无关数据不变。连续三次撤销逐次核对原始文件。只改平台探针与本交接记录，未改应用、Rust、FFI、存储或松手像素标准。
- 探针文件 ktfmt、Detekt、git diff --check 通过。调用 quality/device_run.py 的 build_probe 和 device_acceptance，使用已有 Debug 应用与新探针，Android 15 Redroid emulator-5554 的 canvas-tools 18 项通过。target/quality/curve-actions.json 已核对两个 APK 哈希及用户文件未变更。
- 本轮未复现松手首帧异常，原因未定。多控制点设备验证、拖动换接与轮廓锚点、共享关系协议和图谱仍待继续。未重跑 check、ci、完整 device、release-upgrade 或实机，未签发新版。

# 2026-12-20 普通关联菜单换接

- app 的 AssociationToolbar.kt、model 的 SelectedAssociation.kt 和 LineToolsTest.kt、device-check 的 CanvasQuickChecks.kt。选中普通关联后从「更多」更换起点或终点，以标题和实例 ID 区分可见节点。确认后按原图令牌提交单条 Graph 命令，沿用关系 ID、方向及相对控制点。保留反转方向、编辑曲线、断开连线与连续连线入口。未改 Rust、FFI、存储协议、父子和时间链或品牌资源。
- 局部 Detekt 提示函数长度与复杂度，已拆分。首轮构建因已弃用的 ListItem 接口失败，改用可单选的行。最终 JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Dorg.gradle.daemon.idletimeout=10000" ./scripts/offline_test.sh check 全 16 项通过（Rust 485、Kotlin 177）。模型覆盖曲线控制点保留、自连、缺失、重复和过期目标。quality/device_run.py 的 device_acceptance 在 Android 15 emulator-5554 的 canvas-tools 首轮通过换接取消、终点写入、身份与一步撤销，后续曲线控制点松手第 0 帧像素检查失败。同一应用和探针原样连续复跑两次，各 17 项全通过，三轮用户文件均未变更。报告 target/quality/association-reconnect{,-recheck,-confirm}.json。
- 首帧异常原因未定。起点实际写入、带曲线换接、曲线反转与恢复直线仍待设备专项复测。拖动换接与轮廓锚点、共享关系协议及图谱、其余批量编辑、时间线阅读和桌宠动效及轮播待继续。未跑全量 device、ci、release-upgrade 或实机，未签发新版。

# 2026-12-19 普通关联选线、方向反转与曲线操作

- Android model 的 SelectedAssociation.kt、LineToolsTest.kt，app 的 AssociationToolbar.kt、CanvasPanel.kt、CanvasToolActions.kt，device-check 的 CanvasQuickChecks.kt。选中普通关联或连续连线完成后提供收起、编辑曲线、反转方向及更多，保留断开连线、候选名称和原有曲线与自由线工具。方向反转按原图版本在一条 Graph 命令内复用同一关系身份，逆序转换相对控制点。已有反向关联时保留原图，恢复直线仅清除所选控制点。不改父子关系、时间链、查看模式、Rust、FFI 或存储格式。
- 前几轮构建或 Lint 客户端中断，清理本项目空闲 Gradle 进程后独立运行 JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Dorg.gradle.daemon.idletimeout=10000" ./scripts/offline_test.sh check，最终 16 项全部通过（Rust 485、Kotlin 176）。quality/device_run.py 的 device_acceptance 在 Android 15 emulator-5554 串行 canvas-tools 16、structure 15、canvas-gestures 13、canvas-controls 20 通过。target/quality/association-toolbar.json 的应用和探针哈希与最终构建一致。git diff --check 通过。
- 模型验证反转前后控制点投影、恢复直线、过期选择和反向重复保护。模拟器验证直线反转、身份不变、一步撤销、连续连线和重叠候选进入曲线工具。曲线反转与恢复直线仍待设备写入复测。关系命名、多重共享关系、样式、关联内容及图谱待协议迁移。其他批量编辑、时间线和桌宠待继续。未执行完整 ci、全量 device、release-upgrade 或签名发布。

# 2026-12-19 导图节点上下文工具栏和默认工具顺序

- app 的 NodeToolbar.kt、CanvasToolbarPhysics.kt，model 的 CanvasState.kt、CanvasToolsTest.kt，device-check 的 StructureChecks.kt。默认顺序优先新建、连线、多选、可用历史操作，保留已保存的自定义顺序、原工具选择器、重做和添加工具。导图无活动工具时选中节点，优先显示返回、编辑、子节点、调整和更多，复用原有升级、引用、关联和调整父节点对话框。保留底部详情和横向滚动工具，不接管连续连线、查看、多选或编辑，不改持久化协议、Rust 或 FFI。
- 局部 Detekt 提示工具栏函数过长，已将末尾工具移入工具列表函数。Kotlin 门禁前完成默认顺序和测试修改。JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=3" ./scripts/offline_test.sh check 全 16 项通过（Rust 485、Kotlin 173）。构建完成后 quality/device_run.py 的 device_acceptance 在 Android 15 emulator-5554 串行 structure 15、canvas-gestures 13、canvas-controls 20、canvas-tools 15 全通过，含新建子节点、引用、旧版几何升级取消和返回不写入。报告 target/quality/node-toolbar.json，应用和探针哈希已核对。git diff --check 通过。
- 未单独验证新入口完成写入、大字号、小屏及实体机。待继续选线上下文与关系协议、图谱、其他批量编辑、时间线阅读及桌宠动效和轮播。未跑完整 ci、全量 device 或 release-upgrade，未发布签名新版。

# 2026-12-19 导图批量固定与原倍率引用反馈

- model 的 SelectionPins.kt、CanvasGroupMove.kt、CanvasBoxSelectionTest.kt，app 的 DeleteToolControls.kt、GroupPlacementBar.kt，device-check 的 StructureChecks.kt。多选「更多」按实际影响数量固定或取消固定，绑定工作区、画布、版本、交互代次和选区，沿用单条 Layout 保留坐标。保留框选删除、移动、引用与撤销选择器，不改 Rust、存储、FFI 或碰撞间距。原倍率原测试点触发落点拒绝，工具栏持续显示原因，有效落点恢复虚影。
- JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=3" ./scripts/offline_test.sh check 16 项通过（Rust 485，Kotlin 172）。Kotlin 门禁开始前完成产品代码，后续仅调整探针第二落点，未重跑整轮。最终六个文件 ktfmt、Detekt、git diff --check 通过。quality/device_run.py 的 build_probe 与 device_acceptance 在 Android 15 emulator-5554 验证，target/quality/selection-pins.json 的 structure 14 项通过，含原倍率拒绝后重新预览、取消、批量固定和撤销、50% 引用。
- Lint 期间 selection-canvas.json 控件进程退出、工具组曲线手柄松手首帧像素失败。构建后 selection-serial.json 手势 13 和工具 15 通过，控件快捷编辑预览等待摘录超时，单跑 selection-controls.json 控件 20 通过。三份最终设备报告的应用与探针哈希一致，未改阈值。上述间歇问题原因未确认。未跑 ci、全量 device、release-upgrade 或签名发布。待补实体机、大字、取消固定设备验证、其余批量编辑与上下文工具栏、关系协议和图谱、时间线、桌宠动效和轮播。

# 2026-12-19 导图多选共享引用

- model 的 CanvasGroupMove.kt、CanvasBoxSelection.kt、CanvasBoxSelectionTest.kt，app 的 GroupPlacementBar.kt，device-check 的 StructureChecks.kt。保留移动、删除所选、单模块引用入口及 Rust、FFI 和存储协议。导图多选引用只为选中位置建立独立顶层展示，沿用模块和尺寸，原位置参与避让。放置时锁定选区，取消不写入，按预览和版本确认，一次 Graph 提交。
- JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=3" ./scripts/offline_test.sh check 通过 16 项（Rust 485、Kotlin 171）。检查期间完成模型调整，Kotlin 各门禁在模型定稿后运行。首轮设备预览超时，改为缩放后等待界面稳定，又纠正旧单引用用例误加的等待。最终探针单独通过 ktfmt、Detekt 和 quality/device_run.py 的 build_probe，device_acceptance 在 Android 15 emulator-5554 上 structure 12 项通过，含取消、模块身份与一步撤销，报告 target/quality/group-reference.json。
- 最后探针修改后未重跑整轮 check。原缩放下首次点按超时原因未确认，待补原倍率、小屏和实机复测。未跑 ci、全量 device 或 release-upgrade，未签发新版。批量编辑、其余上下文工具栏、关系协议与图谱、时间线阅读及桌宠动效与轮播仍待完成。

# 2026-12-19 导图分支展开预览与已有布局保护

- Android model 的 BranchPreview.kt、CanvasState.kt、CanvasInteraction.kt、WorkspaceRecycle.kt、LoadedCanvasInteraction.kt、CanvasInteractionTest.kt，app 的 BranchGhosts.kt、GraphBoard.kt、BoardGestures.kt、MindmapBranchControls.kt、DetailInspector.kt、AppNavigation.kt、RadarGuideState.kt，device-check 的 StructureChecks.kt。沿用展开分支、收起分支及原有编辑入口，未改 Rust、存储、FFI 或品牌。已有节点及固定节点作为障碍，优先平移新显示子分支，再尝试局部避让；达到预算或无法安全放下则不提交。虚影按原图令牌确认，展开和移动共用一条 Graph 命令。
- 首轮修正 Kotlin 返回表达式与文件函数数超限。打包曾因内存不足失败，释放本项目空闲 Gradle 进程后降低并发。结构组原先要求屏外子节点立即展开，截图确认实际显示虚影和「再点展开」，按裁剪状态增加只读、返回取消及二次确认检查。最终 JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=3" ./scripts/offline_test.sh check 全部 16 项通过（Rust 485、Kotlin 170），用该构建与探针串行调用 quality/device_run.py 的 device_acceptance，Android 15 emulator-5554 的 structure 11、canvas-gestures 13、canvas-controls 20、canvas-tools 15 全通过，报告 target/quality/branch-canvas-final.json。git diff --check 通过。
- 画布箭头与节点双击按视口判断，详情页和折叠工具入口仅按避让需要判断预览。仍需大图性能、小屏大字号及实体机验证。其余上下文工具栏、批量引用与编辑、共享关系协议迁移和图谱、时间线阅读、桌宠动效与轮播仍待完成。未跑完整 ci、全量 device 或 release-upgrade，未发布新版签名包。

# 2026-12-19 导图智能对齐

- Android model 的 DragAlignment.kt、CanvasBoxSelectionTest.kt 和 app 的 BoardAlignment.kt、BoardGestures.kt、BoardGroupDrag.kt、BoardViewport.kt、GraphBoard.kt、RulerFeedback.kt。导图直接拖动按原始位移处理单点和整组选区的中心及同侧边缘，候选间隔上限 144 dp，慢速吸附范围 5 dp，100 至 800 dp/s 逐渐减弱。取消、松手、双指变换清除辅助线。导图菜单「外观与体验 → 触感反馈 → 智能对齐」默认开启。保留原有文字与无障碍选择器、碰撞与提交路径、时间线及查看模式限制，未修改 Rust、持久化协议、品牌或设备探针。
- 首轮中心线预期误写成顶边，改为明确测试中心优先。最终 ./scripts/offline_test.sh check 全部 16 项通过（Rust 485、Kotlin 168）。随后用该次调试包和探针串行运行 quality/device_run.py 的 device_acceptance，Android 15 emulator-5554 的 canvas-gestures 13、canvas-controls 20、canvas-tools 15 均通过，报告 target/quality/alignment-canvas-serial.json。
- 算法测试覆盖速度、缩放、距离、整组选区、固定及时间线排除。设备组为现有回归，待实机校准辅助线观感、开关重启恢复、小屏大字号与密集画布性能。长距离点选放置仍以点选位置为准。其余待办沿用下方交接，未执行完整 ci、全设备、release-upgrade 或签名交付。

# 2026-12-19 查看模式、导图多选与折叠分支移动

- 模型目录 com/dian/model 下 CanvasViewing.kt、WorkspaceController.kt、WorkspaceNavigation.kt、WorkspaceConstrainedMount.kt、CanvasState.kt、PointCreation.kt、WorkspaceLayout.kt、CanvasInteraction.kt、CanvasBoxSelection.kt、CanvasGroupMove.kt、WorkspaceModules.kt、WorkspaceRecycle.kt 和测试 CanvasBoxSelectionTest.kt。查看状态按工作区和画布区分，提交前保护结构，保留正文编辑。导图选区直接拖动或点选虚影确认，使用原有单次 Layout 命令，折叠后代遇固定分支停止。未修改 Rust、数据层及存储协议。
- 应用目录 com/dian/app 下 MainActivity.kt、CanvasViewingBar.kt、CanvasBlurDrawer.kt、CanvasPanel.kt、CanvasToolbarPhysics.kt、CanvasToolActions.kt、BoardGestures.kt、BoardGroupDrag.kt、GroupPlacementBar.kt、DeleteToolControls.kt、GraphBoard.kt、RadarGuideState.kt、NodeQuickDetails.kt、DetailInspector.kt、LineBoardHandles.kt、MindmapBranchControls.kt。保留原有工具和框选删除、调整宽度及高度、曲线控制点和自由线手柄选择器，拖动开始即选中曲线手柄。未改品牌与全局动画。
- 最终 ./scripts/offline_test.sh check 通过（Rust 485、Kotlin 166）。用该构建的应用与探针运行 quality/device_run.py 的 device_acceptance，Android 15 emulator-5554 串行 canvas-controls 20、canvas-gestures 13、canvas-tools 15 均通过，报告 target/quality/viewing-canvas-serial.json。此前并发构建期间工具组出现启动进程退出及曲线手柄释放首帧像素不一致，原因未确定。构建结束后工具组单独和三组串行复测均通过。未改探针及阈值。
- 待补新增流程的设备验收，包括按画布退出重进、正文草稿、多选长距预览、固定分支、超屏 480 dp 手柄、小屏大字。当前多选移动限导图，冲突落点拒绝。待完成其余上下文工具栏、批量引用与编辑、智能吸附、展开预览、关系协议迁移和图谱、时间线与悬浮桌宠细节。未执行完整 ci、全设备门禁、release-upgrade 或版本签名交付。

# 2026-12-19 大模块尺寸、关系高亮与快记入口（部分实现）

- apps/android/app 下 GraphNode.kt、GraphNodeMedia.kt、BoardResize.kt、GraphEdges.kt 保持节点世界尺寸，隐藏零后代提示，突出选线两端和框内关系。模拟器 1080px / 420dpi 坐标复算，原 480dp 卡片受限至 411.43dp，右柄中心 387.43dp 小于命中下限 432dp，缩放 0.5、1、1.5 均偏离。尚无设备拖动证据。
- CanvasBlurDrawer.kt、BlurDrawerOverlay.kt、ThemePreferences.kt、FloatingDiary.kt、drawable/diary_{tab,peak}.xml、{layout,xml,xml-v31}/diary_widget.xml 改一级入口、授权提示、短条贴边、桌宠两步唤醒和小组件缩放。保留调整宽度/高度、WRITE_NOW、原草稿和 Rust 协议、品牌资源。
- 首轮 ./scripts/offline_test.sh check 三项 Detekt 失败，提取条件后重跑通过（Rust 485、Kotlin 163）。未跑 ci、device、release-upgrade，未发包。
- 继续按 agy-handoff.md 实现工具栏、查看、多选、分支、吸附、共享关系协议与图谱、时间线、桌宠动效和轮播。实测小屏大字、出屏手柄反向缩小和撤销、双轨视频、组件冷暖启动和草稿、悬浮权限及功耗。

# 2026-12-19 新对话开工范围与最终工具决议

**从[新对话开工交接](agy-handoff.md)开始。** 第 21–26 问及配套默认值已确认。桌面小组件、悬浮快记和连线图谱优化纳入本轮。用户明确本轮不修改应用图标、相关品牌动效或彩蛋，原有定稿与试样仅留档。

- 更新 docs/agy-handoff.md、docs/design/canvas-interaction.md、docs/design/relationship-graph.md、docs/handoff.md。保留程序、界面选择器、存储协议及品牌资源，未进行应用开发。
- git diff --check、六项决议与交接链接检查、Windows 下载副本哈希比对通过。应用构建、设备验收与签名交付由下一开发对话按最终改动执行。

# 2026-12-19 品牌图标 M1-A 定稿与程序生成夜访彩蛋

- 更新 [docs/design/visual-and-motion.md](design/visual-and-motion.md)、[docs/agy-handoff.md](agy-handoff.md) 与 [docs/handoff.md](handoff.md)，正式确认品牌图标重构采用 **M1-A「穹光入穴 · 45° 建筑半色调」**（不采纳「潮汐」候选），并登记「洞穹守夜」程序生成点阵彩蛋方向。在 `target/design/` 生成 M1-A 纯圆点矢量 SVG / 1024×1024 PNG、四方案多尺寸与安全区对比板、M1 重构动效试映页，以及 100% 程序生成的 SDF 法线弯折六角点阵彩蛋 `phosmesh-easter-egg.html`（复刻 `phosmesh-motion.mp4` 前半段风格，复用 `apps/android/app/res/raw/dot_font_16.bin` 原生 16×16 字形，支持 16:9 宽屏、9:16 手机竖屏、萤火拖动与点击涟漪短句）及静帧 PNG，同步交付至 Windows 下载目录 `Phosmesh-M1-Refactor-2026-12-19`。保留全部应用源码、`ic_phosmesh.xml`、界面选择器、Rust、FFI、存储与签名边界。
- `git diff --check` 通过；`rsvg-convert` 矢量栅格化及 Edge 无头渲染对比板、16:9 宽屏彩蛋、带 `我在呢` 短句画面与 9:16 手机竖屏彩蛋均完成人工目视核对；Windows PowerShell `System.Drawing.Image` 与 `Get-FileHash` 验证全部交付文件可读、尺寸正确且与 `target/design/` 原件 SHA-256 一致。
- 尚未将 M1-A 矢量资源接入 `apps/android/app/res/drawable/ic_phosmesh.xml` 或拆分为 Android Adaptive Icon 前景/背景层，尚未将「洞穹守夜」彩蛋移植至 Jetpack Compose，未运行应用构建、CI 或真机性能/功耗门禁。

# 2026-12-19 Codex 与 AGY 综合需求交接

**接手请先读 [光脉需求交接](agy-handoff.md)。** 当前基线为 alpha.16。优先排查大尺寸模块调整时误拖画布。用户已确认多选复用仅共享正文、折叠才带动子树、展开保护周围布局。分组不做，内置 AI 与手写后置。图谱、桌宠和品牌试样与应用实现分开验收。早期记录中的待确认项请对照综合交接和后续决议。

- 新增 docs/agy-handoff.md，在 AGENTS.md、README.md 与 docs/handoff.md 建立入口。保留此前记录、应用选择器、源代码、存储和签名边界。Windows 交付副本含阅读页、需求 Markdown 和六个本机试样文件。
- git diff --check、交接正文链接及内容检查、试样副本哈希比对和 Windows 文件回读通过。仅整理资料，未运行应用构建或设备门禁。尚未提交到 Git，其他克隆不能直接取得本机未提交的改动和 target 下的生成物。

# 2026-12-19 Windows 与 WSL 成品交付

- 更新项目 AGENTS.md、docs/handoff.md 和 Windows、WSL 两侧的 Codex 与 AGY 用户指引。将潮汐原图复制到 Windows 下载目录 Phosmesh-Tide.png，保留项目原件、应用图标及代码边界。
- Windows System.Drawing 读取 1254 × 1254 PNG，Get-FileHash 与原图 SHA-256 一致。用户指引回读、git diff --check 通过。未启动新的智能体会话验证自动加载，未改应用代码。

# 2026-12-19 光脉点阵动效试样

- 在 target/design/ 生成独立试样 phosmesh-motion.html、phosmesh-motion.mp4 和静帧 phosmesh-night.jpg，更新 docs/handoff.md。使用现有标志、点阵字库及雷达表情，新增连笔字标与猫和萤火剪影。保留应用资源、选择器和存储边界。
- 本机 Edge 模拟验证五段切换、暂停、重播、进度、速度、辉光、纯点阵、指针定位和顺序播放，检查窄屏布局。FFprobe 确认 H.264、1152×648、30 fps、936 帧，FFmpeg 解码抽帧核对，git diff --check 通过。未集成 APK，未做手机性能或功耗验收。

# 2026-12-19 分支虚影与雷达分步提示

- 更新 docs/design/canvas-interaction.md、docs/design/visual-and-motion.md、docs/design/principles.md 和 docs/handoff.md。明确简单分支直接展开、复杂分支原位预览再确认，沿用雷达提示、已有布局保护、无障碍和事务边界。
- git diff --check 与文档关键规则检查通过。仅更新设计，未修改应用代码或运行设备验收。分流条件与提示可读性待实机校准。

# 2026-12-19 展开分支时保护已有布局

- 更新 docs/design/canvas-interaction.md、docs/handoff.md。展开避让仅调整新显示且允许移动的节点，保留已有节点位置、普通拖动规则、界面选择器与存储边界。
- git diff --check 与展开规则文本检查通过。仅更新设计，未实现或执行设备验收。

# 2026-12-19 折叠分支拖动范围

- 更新 docs/design/canvas-interaction.md、docs/handoff.md。明确展开单独移动、折叠整支随动、固定子树停止跟随及多选去重。保留查看模式、时间线排序、自动避让和现有界面选择器、存储边界。
- git diff --check 与拖动规则文本检查通过。仅更新设计，尚未修改程序或执行手势、重载及撤销验收。

# 2026-12-19 多选移动与共享引用

- 更新 docs/design/canvas-interaction.md 和 docs/handoff.md。记录直接拖动、待放置、统一动效、父子跟随与共享引用的设计目标，保留单节点手势、雷达导航、模块身份和存储边界。
- git diff --check 与多选设计规则文本检查通过。仅更新设计，未改应用或执行设备验收。分支内固定节点的处理待确认。

# 2026-12-18 小屏多选与放置

- 更新 docs/design/canvas-interaction.md、docs/handoff.md，记录独立多选与小屏放置验收场景。保留现有删除框选、雷达手势、选择器和存储边界。
- git diff --check 与多选、查看模式和手势规则文本检查通过。仅更新设计，未修改程序或执行设备验收。雷达如何参与放置待确认。

# 2026-12-18 画布查看模式

- 更新 docs/design/canvas-interaction.md 和 docs/handoff.md，区分查看模式与浏览移动工具，保留现有选择器、正文草稿、单节点锁定和事务恢复边界。
- git diff --check 与查看模式规则文本检查通过。仅更新设计，未修改应用代码或执行设备验收；跨次打开是否记忆查看模式待确认。

# 2026-12-18 大模块调整大小误拖画布与端点换接

- **待复现，未修复。** 用户反馈模块放大到较大尺寸后，使用「调整大小」拖动时，模块大小不变，画布反而平移。尚不确定临界尺寸、画布缩放比例及起手时手柄是否可见。分别检查手柄出屏和可见手柄命中失败，核对 ResizeHandles.kt、BoardResize.hit 与 BoardGestures.kt 的坐标及手势分配。
- 更新 docs/design/canvas-interaction.md 与 docs/handoff.md。补充大模块回归场景及端点换接设计目标，保留「调整宽度」「调整高度」选择器、图谱和存储边界。换接防误触方式待确认。
- git diff --check 与文档关键项检查通过。仅记录问题和设计，未改应用代码，未执行构建或设备复测。

# 2026-12-18 关联线路径与避让

- 更新 docs/design/canvas-interaction.md、docs/handoff.md，明确局部避让、手动路径保护、交叉显示和按需整理。保留现有连线选择器、控制点限制、图谱及存储边界。
- git diff --check 和路径规则文本检查通过。仅更新设计规范，未修改应用或运行构建、设备验收。密集画布的绕行预算与交叉可读性待实测。

# 2026-12-18 连线按需关联内容

- 更新 docs/design/principles.md、docs/design/canvas-interaction.md 与 docs/handoff.md。记录初次使用与深入编辑的评审标准，明确普通连线不自动建模块，解除关联保留原文。保留现有交互选择器、图谱协议和 FFI 边界。
- git diff --check 与设计文档关键规则检查通过。仅更新设计文档，未实现关系内容引用或运行应用验收。

# 2026-12-18 跨画布关系与方向提示

- 更新 docs/design/canvas-interaction.md、docs/handoff.md，新增 docs/design/relationship-graph.md、docs/design/relationship-draft.md。独立预览位于 target/release-verification/relationship-preview.html。保留应用选择器、同画布连线协议和 Rust 存储边界。
- git diff --check、文档本地链接与样表列数检查通过。Edge 无头浏览器模拟 360 像素宽度，验证屏外方向分组、缺失位置排除、选择定位与返回、增添 1,000 个远处目标时最多四处提示、列表分页及视图切换。
- 设计与浏览器示例未接入 Android。未执行应用构建、设备或性能验收。跨画布关系身份、迁移、最后引用删除与 AI 草案接入仍需定案。

# 2026-12-18 多条关系与名称推荐

- 更新 docs/design/canvas-interaction.md 和 docs/handoff.md。记录关系聚合、白板内主要关系与自由输入和历史推荐，保留现有界面选择器、同画布关联和存储边界。
- git diff --check 和设计目标、现有连线规则文本检查通过。仅变更文档，未运行应用验收。跨白板复用方式待确认。

# 2026-12-18 连线预设与名称显示

- 更新 docs/design/canvas-interaction.md 和 docs/handoff.md。记录六种内置预设、连续连线和按需显示名称的设计目标，保留现有有向连线、父子关系、交互选择器和存储边界。
- git diff --check 与预设表、既有连线规则文本检查通过。未修改程序或运行应用验收。同一对节点如何承载多种关系仍待确认。

# 2026-12-18 产品设计理念

- 新增 docs/design/principles.md，更新 README.md、docs/design/visual-and-motion.md、docs/design/canvas-interaction.md 和 docs/handoff.md。明确新功能与旧版优化共用的评审方法，保留现有连线交互、选择器、数据与 FFI 边界。
- git diff --check、设计原则原文与本地链接检查通过。仅更新文档，未运行应用构建与设备验收。连线交互细节待问答确认。

# 2026-12-18 光脉 alpha.16 视频笔记与时间线

- 修改 crates/core/src/preview.rs、crates/core/tests/video_note.rs，apps/android 下 app/module.yaml、app 的 AppMediaCallbacks.kt、AppMediaHost.kt、GraphNode.kt、GraphNodeMedia.kt、MediaInspectorControls.kt、NodeQuickDetails.kt、TrackStreamMedia.kt、VideoSession.kt、VideoOrigin.kt，data 的 QuickEditWire.kt，model 的 CanvasState.kt、PointCreation.kt、StudyCards.kt、WorkspaceModules.kt、QuickEditAndCardTierTest.kt、TimelineMultitrackLayoutTest.kt，以及 docs/handoff.md。保留“记下时间点”“加入当前画布”、原 Markdown 视频描述引用、Rust 图校验及 FFI 边界。时间线子节点不再提交独立轨道，视频可按来源挂载或显式选轨，预览提取原时间戳供内部播放器定位。
- ./scripts/offline_test.sh check 通过。发布首次遭遇内存不足，其后构建中断，按报告核对并复原暂存的生成文件，限制 JVM 内存和并行度后 ./scripts/offline_test.sh release-upgrade 通过。target/release-verification 中 alpha.16 通用版与 ARM64 版签名一致，ARM64 版通过签名、16 KiB 对齐及保留条目内容比对。未跑完整 ci、device 或 ARM64 真机视频定位。
- target/release-verification/phosmesh-wave.html 为独立交互预览，未集成到 APK。Edge 本地模拟验证简洁入口、唤醒、拖动、转向、表情、点阵短句、频率和晚安时间边界。跨应用触控、功耗与手机流畅度未验收。

# 2026-12-18 光脉 alpha.15 实机体验包

- 修改 apps/android/app/module.yaml、apps/android/app/src/com/dian/app/CaptureQueue.kt，新增同目录 CaptureFeedback.kt，更新 docs/handoff.md。快记新增放弃确认、图片读取提示与失效主节点重选，保留“写下此刻”“记入日记”、工作区与编辑基线保护、FFI 和存储边界。
- ./scripts/offline_test.sh ci 前 20 项通过，末项 Gradle 内存不足，整轮失败。停止构建守护进程后 JAVA_TOOL_OPTIONS='-XX:ActiveProcessorCount=3' ./scripts/offline_test.sh release-upgrade 全部通过，含四架构签名与隔离旧版升级。附加 alpha.14 验收首次遇到旧版标题不兼容，改用 backup 与 launch 探针，15 → 16 覆盖升级保留 UID 和 44 个文件摘要。backup 探针会释放夹具授权，两版重启均提示重新授权，此附加测试未验证授权保留。
- target/release-verification/phosmesh-0.1.0-alpha.15.apk 与同名 -arm64-v8a.apk 均通过 apksigner 验签、旧版证书比对及 zipalign -c -P 16 4。ARM64 包仅移除其他架构库并重新签名，其余非签名条目逐项一致。未跑完整 device、ARM64 真机安装、悬浮快记与视频专项体验。

# 2026-12-18 日记与阅读改动验收

- 修改 Android app 下 CaptureQueue.kt、FloatingDiary.kt、TextDocumentReader.kt、PaperViewport.kt、VideoSession.kt，model 下 StudyCards.kt、Workspace.kt，data 下 WireEncode.kt，新增 WireGraphEncode.kt，更新 docs/handoff.md。拆分分享图片加载、阅读表单与命令编码，拖动悬浮按钮时取消点击，末页增加取整余量。保留 PDF 页码、搜索、选区提示和快记入口，沿用原命令字段、编辑基线和 FFI 边界。
- ./scripts/offline_test.sh check 与 ./scripts/offline_test.sh study 通过。Redroid 默认屏宽覆盖 study、links、backup、recycle-active，宽屏复测 study，混合 PDF 离线识别定位末页通过。
- 未跑完整 device、ci、release-upgrade。悬浮按钮、桌面组件、分享与视频仍需专项设备验收，产品规格中的灵感池等范围未在本轮验收。

# 2026-12-17 雷达长按圆盘

- 修改 apps/android/app/src/com/dian/app/ 下的 RadialArcMenu.kt、ViewportRadar.kt 和 docs/handoff.md。展开后长按显示雷达同色刻度盘，顶部单项预览，回中心取消。保留“视角雷达与快捷入口”、双向旋转无障碍动作、原菜单文本和摇杆。未修改数据、模型、FFI 与存储。
- python3 scripts/quality.py check 通过。临时 Kotlin 测试覆盖 1 至 5 项正反整圈。Android 15 Redroid 手势验证切项、中心取消和整圈松手进入详情。首次 timeline 探针中断，换用本次构建的探针和新夹具后单独运行 device_run.instrument('timeline', folder) 通过。
- 未跑完整 device、ci 或发布验收。实体机单手操作、触感和不同屏宽仍待验证。

# 2026-12-15 Android Actions 签名

- 新增 .github/workflows/android-signing.yml，更新 quality/README.md、docs/engineering/release-readiness.md 和 docs/handoff.md。保留界面选择器、FFI 边界与原签名身份。
- 本地运行签名步骤并确认临时目录清理。[云端手动验签通过](https://github.com/Ying2s/Phosmesh/actions/runs/49559212270)，既有 APK 摘要及证书指纹匹配。源码编译和构建工件传递未验证，上游 BoltFFI 同版本二进制摘要与项目锁定值不同。

# 2026-12-15 私有预发布

清理旧交接、界面验收草稿与阶段审计。保留模块边界、选择器和签名身份。

- README.md 移除阶段审计链接，删除 docs/agy-handoff.md、docs/agy-ui-acceptance.md、docs/engineering/performance-audit.md，精简 docs/handoff.md。
- ./scripts/offline_test.sh release 通过，四架构 APK 的签名证书与本地旧包一致。未执行完整 CI、升级和真机验收。
- APK SHA-256 为 a4316f62ddae757f7c426a99cb2ea5acdead7be62c6adf41d271289edb6ecaa2。

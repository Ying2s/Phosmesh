# 第三阶段 Android 接入

实现边界：Rust core/application 拥有业务与事务规则，Kotlin 执行 Android 资源、不可变 UI 状态、
手势和力导向。`crates/native` 只做受检 DTO/回调转换；JNI 和生成绑定不能在其他模块手写。
本文件记录已落实的接入；实际检查范围见 [设备验收](device-acceptance.md)。

application 的 `ResourceWorkspace<I: ResourceIo>` 将 Rust 日志策略连接到平台原语：
受限工作区内的 read/create/replace/sync/sync_absent/remove/list。Kotlin 不解析业务日志。
资源集成测试覆盖11个持久化回调边界；设备 recovery 阶段使用正式 Rust 事务恢复。

当前支持经过验证的 Dian DocumentsProvider，系统 SAF 目录选择器提供真实授权路径。
它管理应用目录中的 Markdown/.dian 文件，执行真实文件及父目录同步和字节保护替换，
不申请全部文件访问。其他提供方在写入前明确拒绝，不假设其同步/rename能力。
非合作外部编辑器仍有最终复读与rename之间的窗口；没有宣称原子CAS或多文件原子提交。

固定 BoltFFI 提交 `2e6320a6d92cb591d22b908477f3a47da7ebc9bc`；生成绑定与四 ABI 原生库
位于忽略目录。生成物保存源码/产物哈希，统一门禁验证后复用。native 不依赖 host-fs。
导出的 WorkspaceRuntime 串行化运行时命令，携带schema、操作ID和已展示视图token。
GraphWorkspace保留原图保护版本，重新扫描Markdown不能更新图基线绕过外部冲突。

core源文本保留编辑器修改标题/颜色/正文，保留未知front matter与注释。
模块创建先保存Markdown，再以原图会话添加位置；第二笔失败保留可从全库访问的未引用模块，
界面明确报告部分完成。不会静默再生成身份重试或把两笔事务当成原子提交。
详情从原快照路径读取并核对模块身份；外部冲突显示保留的版本，选择绑定实际查看的保护版本。
冲突预览独立滚动，决策按钮保持可见；查看后外部再次变化须再次确认。

Kotlin职责：model（纯模型/布局，禁止生成FFI）、data（NativeBridge唯一手写绑定消费者与资源原语）、
app（画布、详情、引用/关联、子图、导航与生命周期）。native-bindings为生成模块，
device-check为独立instrumentation应用，使用平台API且不打包AndroidX，不是生产测试后门。
`LocalCollisionSolver`、单次`AutoArrange`与`TimelineLayout`仅使用Rust可见图与受检几何提案，
`pinned`节点保持固定，所有布局/拖动结果均通过持久化批量事务提交，每帧坐标不经过FFI。
进入详情、后台或隐藏画布时取消自动布局任务；长按拖动默认固定，显式解锁后可参与避让与自动整理。
全库使用`LazyColumn`及标题筛选，支持全工作区搜索与详情跳转。

构建统一通过 [scripts/quality.py](../../scripts/quality.py) / [Justfile](../../Justfile)，`./kotlin` 固定基线维护在 [quality/toolchain.toml](../../quality/toolchain.toml)。
`check` / `ci` / `device` / `release-upgrade` 门禁定义见 [quality/README.md](../../quality/README.md) 与 [device-acceptance.md](device-acceptance.md)；
当前模块完整所有权见 [ARCHITECTURE.md](../../ARCHITECTURE.md)，最新运行证据与待完成真机验收见 [handoff.md](../handoff.md)。

# 光脉｜AGY 界面开发交接

在项目当前工作树上操作。先读 AGENTS.md、ARCHITECTURE.md、quality/README.md、docs/handoff.md 首条及本文。执行 git status --short，包含未跟踪文件。以当前源码为准，保留其他人未提交的改动。与 docs/agy-handoff.md 旧方案冲突时按本文执行。

## 分工与产品决定

AGY 负责 apps/android/app 内的 Compose、界面状态、手势、绘制、资源、悬浮窗和生命周期。Codex 负责 Rust、数据协议、Android model、验收探针和集成验证。不要改 crates、data、model、native-bindings、device-check、签名、版本或质量规则。不得回退已有时间线修复。不另造存储、控制器或本地关系表。需要新业务接口时列出缺口，先完成独立界面。

- 保留当前模块尺寸上下限，不扩大不缩小。多选只跨导图引用，移动限原画布。关系只引用，取消独立副本及其入口。
- 图标、Logo、启动、品牌动画、全局动效及彩蛋继续冻结。悬浮桌宠属于本次范围。沿用现有色板、网格、点阵和无障碍语义。
- 下面列出模型接口和待做的界面。接口存在不表示界面已接好。按选中对象显示一条工具栏，不常驻堆叠面板。视觉细节由 AGY 决定。

## 1. 优先解决画布看不见关联名称

从 GraphEdges.kt、AssociationToolbar.kt、SharedRelationControls.kt、LineToolPanel.kt 和 LineBoardHandles.kt 开始。扩展函数从 com.dian.model 导入。

- 对 scene.relations 和 scene.sharedRelations 做 remember 缓存。scene.associationDisplays() 按展示边 ID 索引，display.label 优先用自由名称，其次用预设名，普通未命名线保持干净。不要在绘制循环逐条扫描目录。scene.associationGroups() 按有序实例对分组，反向线单独处理。不同画布同名不合并。
- 标签跟随实际绘制路径，覆盖自动绕行、手动曲线和锚点。避开箭头、模块与手柄。缩远显示主线和额外数量，放大显示名称，选中时优先完整可读。改名、撤销、切换画布后及时刷新。点数量展开或收起，提供可访问的逐条选择入口。长按设主线和固定展开按画布、实例对与边 ID 记录展示偏好，边失效时回退。绘制和点击必须选中同一条边。不要为了排开线条改写曲线。
- 连线工具 CONNECT 下调用 controller.selectRelationPreset(scene.token, preset)。普通关联传 null。其余传 RelationPreset(PresetKind.DIRECTED / BIDIRECTIONAL / SUBORDINATE / OPPOSED / WEAK)，自定义传 RelationPreset(PresetKind.CUSTOM, 输入.trim())。当前项读 screen.interaction.relationPreset。拒绝空白自定义值。类型与自由名称分离，从属不改父子树，弱关联和隐性展示分开。双向只画双箭头，底层只有一条有序关系。继续沿用原点选起终点流程，重复点击定位已有边，换类型可新增。此接口设置后续创建类型，不修改已有关系。
- 图格式 3–6 使用非普通类型前，明确告知整个工作区将升级到格式 7、旧应用不能打开、升级本身不可撤销。用户确认后才用原 token 和 confirmUpgrade=true 调用同一接口。格式 1、2 先走已有几何和多轨道升级，格式 7 直接选。取消不能写入。单纯命名沿用原有名称弹窗与升级路径。创建后保留连续连线，不强开键盘。
- 真正的关系删除必须经过影响预览和回收。保留「名称」「编辑曲线」「反转方向」「更换起点」「更换终点」「恢复自动锚点」「从本画布移除」「删除关系」等原有适用入口。

## 2. 重做关系图谱和工具栏

- RelationshipDialog.kt、RelationshipDiagram.kt、RelationFocusBoard.kt、RelationFocusHints.kt。默认一层，突出中心、方向、名称、来源和当前展示位置。保留切换中心、回溯、筛选、定位和完整列表。RelationExplorer.neighbors 返回的 neighbor.link.relation 可索引 scene.sharedRelations 获取类型。无展示的关系从 scene.availableRelations(center) 找回，不能仅靠邻居列表。按类型筛选留在图谱内。
- 聚焦不改布局、不自动缩小。边缘提示常规至多四组，紧凑至多两组。无本地位置不猜方向。保留「关系图谱」「画布聚焦」「关联列表」「回到原位」「退出聚焦」「共享关系」。
- CanvasToolbar.kt、NodeToolbar.kt、AssociationToolbar.kt、DeleteToolControls.kt、GroupPlacementBar.kt、CanvasViewingBar.kt。常态为菜单、新建、连线、多选、撤销。节点为返回、编辑、子节点、调整、更多。线为返回、名称、线型、方向、更多。多选为取消、移动、引用、删除、更多。查看为退出查看、搜索、更多。保留自定义、重做、批量固定和原有辅助功能入口。多选突出选中数量、内部关系、可用操作和预览状态。保持现有框选中心规则、撤销与碰撞行为。
- 做全局视觉减法，减少重复按钮、空提示、正文拥挤和技术错误直出。保持风险、授权和冲突信息可读，保留探针使用的可访问文本。小屏和大字号实测溢出及遮挡。

## 3. 两张画布切换与跨导图引用

- screen.previousCanvas 返回上一张仍存在的画布。存在时显示名称并调用 controller.switchPreviousCanvas(scene.token)。手机提供一步往返，平板可用双标签或侧栏，按可用宽度与折叠区域适配。当前单活动画布，禁止模拟双写。复用原视口仓库。草稿、冲突、回收和放置中不抢切换。
- 多选「引用」区分当前导图和其他导图。当前调用 prepareGroupReference()。跨板从 scene.canvases 选另一张导图，调用 controller.referenceSelectionTo(scene.token, destinationId)，不要先 navigate。要求共享关系格式 6 或 7。旧图说明升级前提，时间线说明缺少日期和轨道，目标查看模式明确提示。
- 保留 GroupPlacementGhost 的 placement.sourceNodes 和原确认路径。到目标后平移缩放、点落点、看虚影、确认。取消调用 cancelGroupMove()，不留引用。来源不搬走。提交复用 confirmGroupReference(placement)，禁止复制正文和选区外连线。

## 4. 时间线双向快速切换

CanvasPanel.kt、TrackStreamPanel.kt、TrackStreamDock.kt、TimelineVisit.kt、ViewportRadar.kt。白板和详情均给出可发现的一步切换。白板进入详情优先当前轨道和日期，详情定位模块回白板沿用 onFocusInCanvas，普通关闭用 onCloseToCanvas。保留原倍率、选中项与轨道阅读位置。优化长正文、子事件和媒体间距。

默认页偏好只在进入画布时读取。LocalTimelineVisit 在页面切换层之上保存本次打开的模式和各轨道列表位置。禁止在删除、确认、撤销、编辑返回、令牌刷新后重新应用默认值。保留「时间线详情页」「返回画布视图」「设为默认打开详情页」「已设为默认打开详情页」「画布操作区」。

## 5. 悬浮快记、桌宠与桌面组件

- FloatingDiary.kt、ThemePreferences.kt、MainActivity.kt、CaptureFeedback.kt、CaptureQueue.kt、DiaryWidget.kt。参考 target/release-verification/phosmesh-wave.html 的独立试样。悬浮默认关闭，开关与样式分开。简洁版贴边短条一点快记，桌宠版首次唤醒再点快记，拖动不误触，长按关闭。权限拒绝、撤销、往返和重新开启要有明确反馈。
- 桌宠实现沿边水波、停顿探头回转、拖动轻微滞后、靠近手指点阵放大及视线跟随。复用点阵文字和表情，支持关闭轮播和调节间隔、停留。试用范围分别为 5–60 秒和 1–4 秒。「晚安」退出普通轮播，本地 23 点后每晚最多一次，不唤屏不打断。
- 缓存路径和字形，熄屏、不可见、移除后停止动画和定时器，遵从减弱动画。简洁版不运行桌宠图形循环。不监听全局触摸或剪贴板。桌面组件复用 WRITE_NOW，独立于悬浮权限。窄尺寸、冷热启动、分享照片、跨午夜、轨道失效、旧草稿均需覆盖。一次点按只产生一次记录请求。

## 验收与回交

从项目根目录执行 ./scripts/offline_test.sh check。与 Codex 错开构建、设备、签名任务。围绕以下场景提供截图或录像、实际执行命令与失败项，保留原选择器。由 Codex 汇总回写 docs/handoff.md 和执行最终集成门禁。

1. 同一对模块建两种关系，重复同类型不新增，改名后缩放、拖动和撤销，分别选线，移除一条后另一条仍在。旧图取消升级时图文件不变。
2. A 选父子和一条内部关系，B 取消一次再确认一次，一步撤销。往返 A/B 后各自视口不串，外部连线没有带入。
3. 勾默认详情，返回白板，新增自由子事件，删除父事件并撤销，全程留在白板。退出重进按偏好进详情。切轨、旋转、编辑和搜索返回检查读位。
4. 手机、窄窗、大字、平板各检查工具栏、图谱、悬浮和快记。测不到的设备列为待测。界面接入前不得宣称完整功能通过。

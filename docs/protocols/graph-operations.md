# 不可变图谱操作

不变量：模块 ID 引用共享正文，Occurrence ID 标识独立画布位置；位置、固定、折叠和子画布入口状态
属于实例。父子关系和子画布包含关系禁止成环；普通关联线允许成环。
任何操作失败都保留原 `GraphState`，不能发布部分布局或用重复 ID 覆盖已有事实。

## 状态与操作

`GraphState::new(graph)` 先执行完整结构校验，拒绝未知版本、键/身份不一致、缺失引用、
无效叙事字段、非有限坐标以及父子/包含环路。`graph()` 提供不可变查看；状态没有可变访问器。
原始 `Graph` 仍是可构造的 DTO；直接使用它的旧读取接口时仍需调用校验。

`state.apply(edit)` 在私有副本上应用操作，随后完整校验，成功才返回新状态。
已有状态和其他已返回状态不会改变。操作不执行文件 I/O，不构成持久化回执。

| `GraphEdit` | 领域结果 |
| --- | --- |
| `CreateCanvas(Canvas)` | 创建根画布，或通过 `owner: Some(OccurrenceId)` 创建该实例独有的子画布；已有身份不能被替换 |
| `AddOccurrence(Occurrence)` | 添加模块引用与画布位置，可指定同画布父节点；不复制或改写模块正文 |
| `AddRelationship(Relationship)` | 建立同画布、不同实例之间的关联；端点必须存在，关联身份不能重复 |
| `Reparent { occurrence, parent }` | 指定或解除父节点；拒绝跨画布父节点与环路，时间线不能拥有父节点 |
| `UpdateLayout(Vec<NodeLayout>)` | 批量更新坐标和固定状态；重复目标、缺失节点或非有限坐标使整批失败 |
| `SetCollapsed` | 设置实例折叠状态，可展开恢复；不删除后代或共享内容 |
| `SetSubcanvasHidden` | 设置实例子画布入口显示状态；不改变包含结构和后代查询 |

同一模块可被多个位置引用，各位置分别拥有自己的子画布和展示状态。
一个实例最多拥有一个子画布；隐藏入口与折叠不会让其后代从 `descendant_canvases` 消失。
根画布、子画布身份及实例身份由调用方提供受检 ID，碰撞返回类型化 `Duplicate`，不自动替换身份。

布局批次仅更新列出的节点，空批次明确表示不改变状态。新坐标必须有限，允许负坐标。
局部编辑也会复核整个候选图，不以局部合法代替全图合法。时间线实例的日期、分段、轨道及同组顺序由 `graph_narrative` 与 `GraphEdit`（如 `SetEventDate`、`ReorderTimelineGroup` 等）单独维护，展示折叠或隐藏操作不会改变这些叙事事实。

## 所有权与集成边界

全部图谱事实和图操作由 Rust `dian-core` 拥有；Kotlin 负责展示、手势、局部碰撞避让提案与批量提交布局。
`GraphState` 已接入宿主图元数据文件、事务协调、FFI 与 Android 界面，见 [图持久化](graph-persistence.md) 与 [ARCHITECTURE.md](../../ARCHITECTURE.md)。
它既不创建 Markdown 模块，也不检查对应 Markdown 是否存在；挂载与创建流程依据模块快照复核引用。

回收/恢复协议与会话撤销/重做历史已接入，见 [data-protection.md](data-protection.md) 与 [ARCHITECTURE.md](../../ARCHITECTURE.md)；图元数据三方自动合并仍未实现。
不得将核心 `apply` 成功视为已经保存到工作区或具备进程重启恢复；每次编辑克隆并校验完整图。
图文件使用独立受检的格式与恢复协议；原始 Graph DTO 直接读取仍需完整结构校验。

最新实测结果见 [handoff.md](../handoff.md)。

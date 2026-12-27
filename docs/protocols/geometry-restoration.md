# 几何版本与跨版本回收恢复

schema 1 图没有 occurrence 几何字段。schema 2–6 中每个 occurrence 都必须有经过 Rust 校验的 `shape`、`width`、`height`（`96.0–480.0`，圆形 `width == height`，`|coord| ≤ 1,000,000.0`）。尺寸不合法、圆形不等宽高或坐标越界时，整个候选失败。Android 新建工作区显式选择带几何的图格式，旧图由用户确认迁移。

## 恢复选择和证据

`GraphRecyclePlan::restore_into_with_geometry` 只允许为从旧档案恢复到 schema 2 及以上图的节点转换几何。选择必须精确覆盖本次恢复的 occurrence：缺失、额外或同版本中的额外选择都失败。高版本档案不能降级恢复到 schema 1。转换保持旧左上角、身份、父子关系和 pin，不修改当前图中的其他节点，也不修改档案。

application 把选择序列编码为 intent 的 `geometry` 字符串，内部是带 occurrence 和受校验 `NodeGeometry` 的 JSON 数组。这与 `graph_before`、`archive` 等原始证据字符串遵循同一保留策略；仍使用字节预算和严格解析，重复身份不采用最后一项覆盖。最多 **4 MiB** 几何证据，事务总体预算保持原值。

| 事务 envelope | 内容 |
| --- | --- |
| `v6` / `v7` | 原有移除或恢复 / 冲突接替；禁止几何证据，缺省字段写出与旧格式一致 |
| `v8` / `v9` | 从旧档案恢复到 `schema 2` / 冲突接替；必须有显式几何证据，保留相同 `intent`、`origin` 与精确前驱指纹 |
| `v10`–`v15` | 扩展单点/创建点（`v10`/`v11`）、批量点（`v12`/`v13`）及多轨道及线条几何与共享关系 `schema 3–7`（`v14`/`v15`）回收与冲突接替（完整总表见 [ARCHITECTURE.md](../../ARCHITECTURE.md)） |

版本与证据不匹配、显式 `null`、重复几何身份和畸形尺寸均拒绝。恢复效果仍从 intent 重算，不接受外部传入的成功状态或效果列表。共享 pending、归档、图、正文守卫、catalog、收据与观察者隔离继续使用既有协议，前驱链上限（`64`）不变。

## native 与 Android

- native 的 `upgrade_geometry` 命令携带完整 occurrence/geometry 选择，通过当前显示令牌绑定旧图守卫；不另开 JNI 写入通道。
- `preview_restoration` 可携带显式 `geometry` 数组。审查令牌固定全部选择和守卫，提交时只换操作身份。回收列表包含原档案的 `graph_schema`。
- Android `model`/`data` 保留场景版本与可空的 `NodeInfo.geometry`；schema 1 不允许几何字段，schema 2+ 不允许缺失或未知形状。新建、缩放、迁移和恢复均有对应请求编码。
- 纯 Kotlin `ShapeGeometry` 提供中心、带容差命中和朝目标的形状边界交点。圆形透明角落不命中，胶囊支持横向/纵向；同中心目标返回无交点，非有限输入明确失败。Rust 继续拥有持久尺寸范围，Kotlin 只计算显示或提案。

## 验证与边界

- 宿主与原生契约覆盖耐久中断点、档案字节保留、未恢复节点尺寸保留、缺失/重复选择及版本降级拒绝、冲突接替及跨版本回收选择（[RestoreOptions.kt](../../apps/android/app/src/com/dian/app/RestoreOptions.kt) 已接入恢复几何迁移选择）。
- 定向变异入口：`python3 scripts/quality.py mutate-geometry`；设备验收阶段：`device --phase geometry`、`device --phase recycle-restore`。最新实跑结果见 [handoff.md](../handoff.md)。

# Carbon（碳）

Carbon 是 Minecraft 1.21.1 的客户端物品渲染优化模组，适用于 NeoForge 21.1.x，使用 Java 21，采用 MIT 许可证。

![Carbon](branding/mod-cover.svg)

## 渲染与兼容性

Carbon 缓存物品模型几何，将相同模型的绘制合并为 GPU 实例。掉落物支持两种运行模式：

- 开启 `fullDroppedItemBatching`（默认开启）时，在 `ClientLevel.entitiesForRendering()` 处高优先级接管符合合批条件的掉落物，绕过上游实体数量限制、视锥剔除和遮挡剔除，跨帧复用静止场景与 GPU 阴影、发光队伍轮廓、附魔光效，且不注入 EntityCulling 或 Chloride。关闭该开关时，掉落物先经过游戏和其他模组的筛选，再按实际提交姿态合批。
- 开启 `dedicatedItemPhysics`（默认开启）时，对 [ItemPhysic Lite](https://modrinth.com/mod/itemphysic-lite)、[ItemPhysic](https://modrinth.com/mod/itemphysic) 和 [Physics Mod](https://modrinth.com/mod/physicsmod) 使用按需加载的专用入口接管，跳过原有 CPU 变换、方块查询与副本循环，在 GPU 上按原模组规则还原渲染效果。关闭该开关时退回非破坏性姿态捕获，且不会用原版浮动覆盖物理模组外观。
- 命名掉落物、燃烧中掉落物、三叉戟、望远镜、拾取飞行动画及自定义渲染实体自动保留原生路径。Carbon 不提供独立物理模拟，不修改实体运动、碰撞和拾取。

通用路径在 `ItemRenderer.renderModelLists` 处接收最终矩阵、法线、光照和叠加参数，适用于手持、展示及其他标准物品渲染。需要排序的半透明材质、特殊附魔投影、自定义顶点消费者等无法安全合批的情况保留原有绘制。

## 配置

在游戏内的模组配置界面或 `config/carbon-client.toml` 中调整。

```toml
enabled = true
optimizeDroppedItems = true
fullDroppedItemBatching = true
dedicatedItemPhysics = true
optimizeGuiItems = false
genericDroppedItems = []
cacheUpdateBudgetMs = 2.0
```

- `enabled` 控制全部实例化优化。
- `optimizeDroppedItems` 控制掉落物专用批次。关闭后仍可在标准模型提交时进行通用实例化。
- `fullDroppedItemBatching` 控制全量渲染开关（默认开启）。开启后高优先级接管符合合批条件的掉落物并跨帧复用 GPU 场景；关闭后遵守上游数量限制、视锥与遮挡剔除。
- `dedicatedItemPhysics` 控制专用物理化开关（默认开启）。开启后对 ItemPhysic Lite、ItemPhysic 与 Physics Mod 采用专用入口接管并在 GPU 还原效果；关闭后退回通用姿态捕获。
- `optimizeGuiItems` 默认关闭。开启后保持单个物品的绘制顺序、裁剪和光照边界。光影环境和自定义缓冲源保留原有 GUI 渲染。
- `genericDroppedItems` 用于需要逐副本执行物品渲染逻辑的物品。可填写物品 ID 或命名空间，例如 `["minecraft:stick", "examplemod:*"]`。其他物品仍可使用专用批次。
- `cacheUpdateBudgetMs` 限制每帧建立新掉落物模型缓存的时间。默认 2 毫秒，可设为 0–20 毫秒，0 表示不限时。预算用尽时未缓存的物品当帧走通用路径。单个复杂模型的创建可能超过预算。

使用 `/carbon stats` 查看本帧的实体数、姿态数、实例数、绘制次数、轮廓、阴影、场景复用和上传量。`/carbon enabled <bool>`、`/carbon full <bool>`、`/carbon physics <bool>` 可在游戏内实时切换对应开关。

如果个别物品的效果有差异，可先将 `optimizeDroppedItems` 设为 `false` 测试。确认通用路径能正确显示后，重新开启专用批次，把受影响的物品加入 `genericDroppedItems`。

从 1.21.1.11 升级时，旧版的 `physicalDroppedItems`、`skipVisibilityChecks` 和 `skipEntityCullingForBatchedItems` 将由配置系统清理。物理效果请在相应的物理模组中设置，可见性与数量限制由原有渲染流程决定。

## 光影兼容

Iris 接口集中在 `IrisCompatibility`。Carbon 使用 Iris 的顶点格式、材质标识和渲染目标构建独立的实例化程序。特殊通道在需要时保留原生提交。已在 Iris 1.8.14-beta.1、Sodium 0.8.13 和 Photon v1.4 上验证。

## 构建

使用 Java 21 运行 `gradlew.bat build`，输出 `build/libs/carbon-1.21.1.13.jar`。

[更新记录](CHANGELOG.md)

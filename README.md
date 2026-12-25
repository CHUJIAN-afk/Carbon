# Carbon（碳）

Carbon 是 Minecraft 1.21.1 的客户端物品渲染优化模组，适用于 NeoForge 21.1.x，使用 Java 21，采用 MIT 许可证。

![Carbon](branding/mod-cover.svg)

## 渲染与兼容性

Carbon 缓存物品模型几何，将相同模型的绘制合并为 GPU 实例。掉落物先经过游戏和其他模组的实体筛选，再按本帧实际提交的姿态合批。已经被遮挡剔除、超出数量限制或移出视野的物品不会从旧批次补画。

- 原版掉落物沿用调用方的平移、旋转、缩放和光照。按实际副本数量与散布规则，在 GPU 上展开堆叠副本。
- [ItemPhysic Lite](https://modrinth.com/mod/itemphysic-lite) 和 [ItemPhysic](https://modrinth.com/mod/itemphysic) 负责物理旋转和落地偏移。Carbon 在生成副本前读取已计算的姿态，同一 tick 内可复用稳定的落地姿态。
- [Physics Mod](https://modrinth.com/mod/physicsmod) 自行决定每个副本的位置和朝向。Carbon 收集它实际发出的地面物品绘制调用。
- 未启用物品物理效果时沿用原版或其他渲染器的姿态。Carbon 不提供独立物理模拟，不修改实体运动、碰撞和拾取。
- 发光轮廓复用物品本体的实例变换和当前队伍颜色。普通附魔光效、原版圆形阴影也可合批。原版每帧决定是否绘制阴影，同一 tick 内位置、强度和缓冲区位置未变的阴影可复用。光影包的阴影由 Iris 管理。

通用路径在 `ItemRenderer.renderModelLists` 处接收最终矩阵、法线、光照和叠加参数，适用于手持、展示及其他标准物品渲染。需要排序的半透明材质、特殊附魔投影、自定义顶点消费者等无法安全合批的情况保留原有绘制。

## 配置

在游戏内的模组配置界面或 `config/carbon-client.toml` 中调整。

```toml
enabled = true
optimizeDroppedItems = true
optimizeGuiItems = false
genericDroppedItems = []
cacheUpdateBudgetMs = 2.0
```

- `enabled` 控制全部实例化优化。
- `optimizeDroppedItems` 控制掉落物专用批次。关闭后仍可在标准模型提交时进行通用实例化。
- `optimizeGuiItems` 默认关闭。开启后保持单个物品的绘制顺序、裁剪和光照边界。光影环境和自定义缓冲源保留原有 GUI 渲染。
- `genericDroppedItems` 用于需要逐副本执行物品渲染逻辑的物品。可填写物品 ID 或命名空间，例如 `["minecraft:stick", "examplemod:*"]`。其他物品仍可使用专用批次。
- `cacheUpdateBudgetMs` 限制每帧建立新掉落物模型缓存的时间。默认 2 毫秒，可设为 0–20 毫秒，0 表示不限时。预算用尽时未缓存的物品当帧走通用路径。单个复杂模型的创建可能超过预算。

使用 `/carbon stats` 查看本帧的实体数、姿态数、实例数、绘制次数、轮廓、阴影、缓存复用和上传量。`/carbon enabled false` 关闭优化，`/carbon enabled true` 重新开启。

如果个别物品的效果有差异，可先将 `optimizeDroppedItems` 设为 `false` 测试。确认通用路径能正确显示后，重新开启专用批次，把受影响的物品加入 `genericDroppedItems`。

从 1.21.1.11 升级时，旧版的 `physicalDroppedItems`、`skipVisibilityChecks` 和 `skipEntityCullingForBatchedItems` 将由配置系统清理。物理效果请在相应的物理模组中设置，可见性与数量限制由原有渲染流程决定。

## 光影兼容

Iris 接口集中在 `IrisCompatibility`。Carbon 使用 Iris 的顶点格式、材质标识和渲染目标构建独立的实例化程序。特殊通道在需要时保留原生提交。已在 Iris 1.8.14-beta.1、Sodium 0.8.13 和 Photon v1.4 上验证。

## 构建

使用 Java 21 运行 `gradlew.bat build`，输出 `build/libs/carbon-1.21.1.12.jar`。

[更新记录](CHANGELOG.md)

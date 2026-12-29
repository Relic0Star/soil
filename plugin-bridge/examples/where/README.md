# SoilWhere 1.0.0 · 插件与 Forge 模组互通示例

这是服务端用的两个独立组件。安装 [Soil 插件兼容层](https://github.com/Relic0Star/soil/tree/develop/plugin-bridge) 0.1.4 后再加这两个文件。适用于 Minecraft 1.20.1、Forge 47.4.32、Java 17。它们不会随空服安装。

1. 先在测试副本停服。把 `soilwhere-mod.jar` 放进 `mods/`，把 `soilwhere-plugin.jar` 放进 `plugins/`。不要安装 `-dev.jar` 或 API JAR。
2. 开服后在控制台执行 `soilplugins channels`。应当能找到 `mod:soilwhere/v1/position` 和 `plugin:soilwhere/v1/current`。
3. 进服执行 `/soilwhere`。返回当前维度和自己的方块坐标，例如 `SoilWhere minecraft:overworld 12 64 -18`。命令不接收玩家名或坐标参数，不会传送或修改世界。
4. 在控制台执行 `soilplugins permission TestPlayer soilwhere.position`。将 `TestPlayer` 换成真实在线玩家名。默认允许在线玩家查自己的位置。

使用 Bukkit 版 LuckPerms 时，可为该存档选择 `soilplugins:bridge`。使用 Forge 版时，保留 `luckperms:permission_handler`。请按[处理器说明](https://github.com/Relic0Star/soil/blob/develop/plugin-bridge/INTEROP.md)配置，只选其一。

在非 OP 账号上先查看坐标，再在控制台执行以下命令，每条执行后都在游戏里再查一次。拒绝后应只收到 `SoilWhere denied`，撤销后按原有策略判定。

```text
lp user TestPlayer permission set soilwhere.position false
lp user TestPlayer permission unset soilwhere.position
```

## 两端如何通信

- 插件使用 `Soil.plugin(this)`。每个玩家同时只允许一个请求。发送给模组的 v1 请求为大端序 UUID 高 64 位、低 64 位和请求编号，共 24 字节。
- Forge 模组用 `Soil.mod("soilwhere")` 注册处理器。执行时先同步回调插件，只有插件仍持有这次请求时才会返回单字节 `1`。退出、停用或请求已经失效时，旧结果会丢弃。
- 模组查询 Forge 的 `PermissionAPI` 和 Soil 有效权限。允许时返回 UTF-8 文本，拒绝时返回空数组。插件交付前再次核对会话和权限。通道不存在或调用失败时显示 `SoilWhere unavailable`。
- 这些回调运行在服务端线程，示例没有等待 future，也没有把玩家、世界对象或插件类传到另一个类加载器。只安装信任的插件与模组。端点名和请求编号用于路由与防止旧回复串到新会话，无法隔离不受信任的 Java 代码。

## 从源码构建

完整仓库内的目录是 `plugin-bridge/examples/where/`。按[构建步骤](https://github.com/Relic0Star/soil/blob/develop/plugin-bridge/TESTING.md)执行默认 `build`，在 `plugin-bridge/build/` 中取两份 JAR。示例压缩包中另附 `src/` 供阅读。若自行接入，插件和模组各自以 `compileOnly` 方式依赖 `soil-plugin-api-1.20.1-0.1.4.jar`，不要打入自己的 JAR。

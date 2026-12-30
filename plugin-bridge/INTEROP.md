# Forge 权限、插件权限与双向调用

支持 Forge 47.4.32 和桥接 API v1。先[安装兼容层](README.md)，再按需要选择权限处理器。通信和读取原有 Forge 节点无需更换处理器。

本文对应 Soil 0.5.9 与兼容层 0.1.5。开发时请使用与目标服务端配套的 API，按[复测步骤](TESTING.md)验证权限变更、重连和通信。如果仍在维护 Soil 0.5.8，请参阅 [0.1.4 接口说明](https://github.com/Relic0Star/soil/blob/v0.5.8/plugin-bridge/INTEROP.md)。

## 服主如何接通权限

### 1. 确认实际需求

| 想做的事 | 做法 |
| --- | --- |
| 插件读取模组布尔权限 | 在服务端线程调用 `player.hasPermission("examplemod.build")`。模组必须向 Forge 注册这个无动态参数的布尔节点 |
| 模组读取插件权限 | 用 `Soil.mod("examplemod").hasPermission(playerId, "myplugin.build")`。声明在插件描述文件里的合格节点也会注册为 `soilplugins.bukkit.myplugin.build` |
| 使用插件权限控制模组已有的 Forge 布尔节点 | 将需要的存档切换到 `soilplugins:bridge`，再用 LuckPerms、Bukkit 附件或 Soil 权限源设置节点 |
| 已有 Forge 权限处理器必须保留 | 不改该存档设置。插件侧可读取它的结果，Forge 原生调用仍按它的策略处理。没有把两个 Forge 处理器自动串联 |
| 在 PlaceholderAPI 里显示权限 | 选装 [SoilPlaceholders](examples/placeholders/README.md)，指定要显示的节点后用 `%soil_build%` 等占位符。这个显示结果不能作为执行命令的授权凭据 |
| 插件和模组已有两个不同名字 | 按下面的映射文件将两端名称绑定。映射不会创建缺失的原生节点 |

### 2. 为该存档选择处理器

先停服并备份。默认世界文件为 `world/serverconfig/forge-server.toml`，其他存档按 `level-name` 换目录。在已存在的 `[server]` 段里修改该项，不要重复创建同名表。

```toml
[server]
permissionHandler = "soilplugins:bridge"
```

重启后查找 `Active Forge permission handler soilplugins:bridge`。安装器不会写入这个文件。回退时恢复备份中的处理器 ID，例如 Forge 原生的 `forge:default_handler`，然后再卸载桥接层。

### 3. 配置可选别名

停服后新建 UTF-8 文件 `config/soil-permissions.properties`。左侧为插件名下的节点，右侧为已注册的 Forge 节点。示例文件如下。

```properties
# 示例名称，请按实际插件和模组替换
myplugin.build=examplemod.build
myplugin.machine.use=examplemod.machine.activate
```

每行一对。两边同名时省略整行。名称用小写字母、数字、点、下划线或短横线，至少两个非空段，最长 192 个字符。桥接保留 `bukkit.*`、`soilplugins.*` 和 `soil.plugins`。文件上限为 256 KiB。重复、反向、链式或覆盖真实节点的别名会阻止初始化。目标不存在、不是布尔类型或需要动态上下文时，别名会拒绝访问并输出警告。没有为 `*` 自行实现额外授权，通配和组继承由所用权限插件解释。

### 4. 验收授权与撤权

使用在线的非 OP 账号执行一次允许、一次拒绝、一次撤销。下面的示例假设安装了 LuckPerms，且上面的 `examplemod.build` 真实存在。控制台命令不用前导斜杠。

```text
lp user TestPlayer permission set myplugin.build true
soilplugins permission TestPlayer examplemod.build
lp user TestPlayer permission set examplemod.build false
soilplugins permission TestPlayer myplugin.build
lp user TestPlayer permission unset examplemod.build
lp user TestPlayer permission unset myplugin.build
soilplugins permission TestPlayer myplugin.build
```

诊断输出中的 `effective` 是插件侧最终值，`explicit` 是附件、权限插件委托或显式权限源返回的三态结果，`forge` 是当前 Forge 处理器的结果。`target` 显示命中的原生节点，`handler` 是活动处理器。撤销授权会回到现有策略和节点默认值，未必为 `false`。不同上下文、组继承和 OP 身份都可能影响结果。

### 5. 查看已注册的权限

用 `soilplugins nodes` 列出第一页。`soilplugins nodes myplugin.` 按插件名或 Forge 节点前缀过滤，`soilplugins nodes * 2` 查看第二页。每页 12 条，控制台或具有 `soil.plugins` 权限的玩家可以查看。列表显示启动时的注册关系，不能代替某个玩家的实际权限判定。

| 标记 | 含义 |
| --- | --- |
| `NATIVE` | Forge 提供的普通布尔节点 |
| `MAPPED` | 通过配置建立了插件名称与原生节点的对应关系 |
| `EXPORTED` | 插件声明导出的 Forge 节点，查询默认值时检查声明者是否仍启用 |
| `UNRESOLVED` | 目标缺失、类型不符或需要动态参数，别名查询拒绝。修正配置或模组版本后重启 |

一个插件名可以同时有导出项和映射项。比如 `myplugin.build` 映射到 `examplemod.build` 且在插件中有声明，列表会显示两条路径。用 `soilplugins permission TestPlayer myplugin.build` 核对最终判定。若外部 Forge 权限处理器显式决定导出节点的值，它可以不调用默认解析器，请同时核对该处理器的规则。

### 6. 已有 Forge 版 LuckPerms 的服务器

此前在独立测试服验证过 [LuckPerms Forge 5.4.102](https://modrinth.com/plugin/luckperms/version/AudvOzqV)。将该版本放入 `mods/`，保留它的 `luckperms:permission_handler` 处理器。不要同时安装 Bukkit 版 LuckPerms。通过 `soilplugins nodes myplugin.` 找到实际导出名。下面的例子假设插件声明了 `myplugin.build`，没有同名原生节点或别名映射。

```text
lp user TestPlayer permission set soilplugins.bukkit.myplugin.build true
soilplugins permission TestPlayer myplugin.build
lp user TestPlayer permission set soilplugins.bukkit.myplugin.build false
soilplugins permission TestPlayer myplugin.build
lp user TestPlayer permission unset soilplugins.bukkit.myplugin.build
```

若已映射到原生节点，应管理映射目标 `examplemod.build`。Bukkit 版和 Forge 版使用独立的数据与加载流程，安装器不会迁移用户或合并授权。此前测试中的 Vault 在只安装 Forge 版时显示 SuperPerms，经 Bukkit 查询读到 Forge 结果。不要据此假定 Vault 经济或 Bukkit 版 LuckPerms API 已经可用。

### 7. 登记插件在运行时检查的节点

Forge 在启动阶段收集权限。兼容层同时读取插件描述文件与命令声明，内置部分 EssentialsX 和 CMILib 节点（例如 `essentials.heal.cooldown.bypass`）。如果某条动态权限没有出现在 `soilplugins nodes`，可在停服后新建 `config/soil-plugin-nodes.txt`，每行填写插件名和一个完整节点，中间留空格。

```text
# 使用插件描述文件中的 name
Essentials essentials.warps.market
```

插件名不区分大小写。节点使用小写字母、数字、下划线、短横线和点号，至少两段，最多 192 个字符。单个文件不超过 256 KiB。不接受通配符、同一插件的重复行、`bukkit.`、`soilplugins.` 前缀或 `soil.plugins`。格式错误会阻止初始化。仅已加载的声明者参与收集。清单只增加可查询的节点，不赋予玩家权限，也不会让插件凭空使用此权限。

重启后检查 `soilplugins nodes`。在使用 Forge 版 LuckPerms 的存档可测试 `lp user TestPlayer permission set soilplugins.bukkit.essentials.balance true`，再将值改为 `false`。同时运行 `soilplugins permission TestPlayer essentials.balance` 并用该账号执行 `/balance`。切勿给玩家批量授予全部导出节点。

## 权限判定细节

从 0.1.1 起，导出节点若同时有别名映射或同名的普通 Forge 布尔节点，其默认解析器也会检查该目标，缺失目标不会因插件默认权限或附件允许而放行。映射左侧不能覆盖 Forge 已注册的任何节点，包括整数和带动态参数的节点。

- 在 Soil 的显式查询中，任一来源拒绝都优先于允许。若有映射，两边名称都参与查询。`UNSET` 表示该来源没有决定。权限源抛错或递归查询同一节点时拒绝。
- 插件侧先检查显式拒绝。命中 Forge 节点时以选定 Forge 处理器的结果为准。没有 Forge 节点时才使用剩余显式允许或 Bukkit 默认权限。未切换处理器时，插件的一条允许不会覆盖 Forge 的拒绝。
- `soilplugins:bridge` 只用显式决定替代普通无上下文布尔节点的默认值。没有显式决定、带动态上下文的节点、整数等其他类型均由 Forge 的默认节点逻辑计算。仅调用 `hasPermissions(n)`、自建白名单或自建权限系统的模组没有经过 Forge PermissionAPI，桥接层不能自动接管。
- 导出节点来自启动时读取到的权限声明和命令的权限字段。运行时动态新增的插件权限请直接用 `Endpoint.hasPermission` 查询。插件已停用或玩家不在线时，桥接导出节点拒绝。其他 Forge 处理器可以自行解释注册节点。
- 同步查权在服务端线程进行。离线原生查询不加载 LuckPerms 用户，也不构造伪玩家。

### 0.1.5 的权限生命周期

- 后台任务用 `port.hasPermissionAsync(playerId, "myplugin.build")` 提交查询。服务端线程执行时按 UUID 查找当前玩家并读取当时的权限。执行时玩家离线则返回 `false`，排队期间已重连则查询新会话。如果操作只适用于原连接，请在提交操作前再次核对会话和权限。
- 权限插件更换或恢复 Bukkit 权限委托后，服务端线程在下一次查询时重新读取当前委托上的附件。普通 `PermissibleBase` 的默认值不算显式授权。插件停用时会清理它添加的附件，玩家离线后，在服务端线程上查询旧 `Player` 的 `hasPermission` 和 `isPermissionSet` 均返回 `false`，重连不会继承旧附件。
- 后台直接调用玩家的 `hasPermission` 时，涉及 Forge 节点或已注册 Soil 权限源会返回 `false`。其余情况只读取与当前委托匹配的附件快照或受支持的 LuckPerms 缓存。需要完整判定时请用上面的异步接口。
- `Endpoint.permissions` 返回的订阅关闭后，本次遍历中尚未调用的该订阅会被跳过。重新注册同一个回调会创建独立的订阅，下一次遍历才会使用。再次关闭旧订阅不会移除新订阅。

[离线回归](TESTING.md)使用可替换的 Bukkit 委托和模拟 Forge 处理器检查这些边界。实际权限插件的热重载、组继承和不同世界的上下文需另行验证。

## 开发者接入

可先运行 [SoilWhere 1.0.0](examples/where/README.md)。它以 [Bukkit 命令](examples/where/plugin/WherePlugin.java)发起请求，在 [Forge 接收端](examples/where/mod/src/example/where/mod/WhereMod.java)反向确认会话并查权，完全通过同一进程内的 API 往返。完整构建会同时生成两份示例 JAR，空服不会自动启用。

构建产物 `soil-plugin-api-1.20.1-0.1.5.jar` 只用于编译。模组和插件都使用同一个 `dev.soil.api.Soil`。**不要 shade 或将 API JAR 放入 `mods/`、`plugins/`、`soil-libs/`。** API 类由运行时模组提供。需要强依赖时，Forge 的 `mods.toml` 使用 `modId="soilplugins"`、`mandatory=true`、`ordering="AFTER"`、`side="SERVER"`。桥接模组不属于 Bukkit 插件，不能在 `plugin.yml` 的 `depend` 中写入它。

```groovy
dependencies {
    compileOnly files('libs/soil-plugin-api-1.20.1-0.1.5.jar')
}
```

### 模组接收，插件调用

以下片段放在 Forge 事件总线上的模组实例中。`examplemod` 必须是实际加载的模组 ID。这里用 UTF-8 文本演示，生产协议应校验长度、版本和字段，并在执行有副作用的操作前重新判断玩家权限。

```java
@SubscribeEvent
public void starting(ServerStartingEvent event) {
    Soil.Endpoint port = Soil.mod("examplemod");
    port.listen("hello", (sender, payload) -> {
        if (!sender.equals("plugin:myplugin")) throw new SecurityException("Unexpected sender");
        String name = new String(payload, StandardCharsets.UTF_8);
        return ("Hello " + name).getBytes(StandardCharsets.UTF_8);
    });
}
```

下面的 `JavaPlugin` 在 `onEnable` 建立端点，另开一个通道供模组回调。`onEnable` 可能早于另一个端点完成注册。跨端调用可以等到服务器加载完成后再发起，或者由调用方处理通道尚未注册的失败。

```java
private Soil.Endpoint port;

@Override public void onEnable() {
    port = Soil.plugin(this);
    port.listen("version", (sender, input) -> "v1".getBytes(StandardCharsets.UTF_8));
}

// 在命令或服务器启动完成后的任务中调用
void hello() {
    port.request("mod:examplemod/hello", "Soil".getBytes(StandardCharsets.UTF_8))
        .whenComplete((reply, error) -> {
            if (error != null) getLogger().warning(error.toString());
            else getLogger().info(new String(reply, StandardCharsets.UTF_8));
        });
}
```

模组持有本次启动的 `port` 时，可以反向调用 `port.request("plugin:myplugin/version", new byte[0])`。监听返回可关闭的 `Soil.Subscription`，可在服务端线程提前解除。停用插件或停服后旧端点失效，重新启用要取得新端点。

### 处理 Forge 原生数据

Bukkit 的 `Material` 无法表达所有 Forge 物品和方块。遇到[受保护的槽位或容器](README.md#混装服的物品方块与标签)时，可通过通道发送玩家 UUID、槽位或目标位置、预期注册名和所需操作，让模组在服务端线程复核当前会话、权限及目标后再处理。只回传双方约定的结果字段。不要把缺失的材料当成空气，也不要将登录快照整批写回或把实时世界对象交给后台线程。

权限映射只影响节点判定。原生放置可能不触发 Bukkit 的 `BlockPlaceEvent`，相关限制需要在 Forge 侧执行。数据包重载后应向已持有的 `Tag` 重新查询成员，旧的 `getValues()` 集合不会随之更新。

### 按注册名拦截玩家点击

从兼容层 0.1.5 开始，插件和模组可以在服务端线程向端点注册点击规则。下例用于 Bukkit 插件，禁止玩家右击指定模组方块。Forge 模组可在服务端启动时使用 `Soil.mod("example")` 取得端点，再注册相同的规则。

```java
private Soil.Subscription guard;

@Override public void onEnable() {
    var port = Soil.plugin(this);
    guard = port.denyBlockClicksWhen(click ->
        click.rightClick()
        && click.world().equals("minecraft:overworld")
        && click.block().equals("example:machine")
        && !port.hasPermission(click.player(), "example.use"));
}

@Override public void onDisable() {
    if (guard != null) guard.close();
}
```

规则收到 `Soil.BlockClick` 只读记录。它提供玩家 UUID、维度注册名、整数坐标、目标方块注册名、方块面、手持物品注册名、数量以及副手、右键和原生数据标志。方块面使用 `UP` 等大写方向名。空手记录为 `minecraft:air` 和数量 0。`nativeOnly()` 表示方块或物品无法无损映射到 Bukkit。记录里没有可变的世界对象、物品 NBT 或 Forge 能力对象。`nativeOnly()` 不检查方块实体内部数据或箱内物品，返回 `false` 也不能据此认定容器可安全覆盖。

- 返回 `true` 拒绝本次操作，返回 `false` 继续检查。规则报错时会记录来源并拒绝当次操作。规则无法解开 Forge 或其他规则的拒绝。
- 在同一服务端线程调用 `close()` 解除规则，停用插件或关闭服务也会移除其规则。回调应尽快返回，不能等待网络、磁盘或同线程任务完成。
- 只处理已加载方块上的玩家左键开始和右键使用。右键可能按主手和副手分别到达。Forge 在此前已经取消的动作不再分派。点击空气、自动化设备、爆炸、命令和其他直接改块没有经过这条接口。需要保护世界写入的模组还应在实际执行处检查权限。

### 发现通道和映射

0.1.1 新增两个服务端线程查询方法。启动完成后，两端拿到的都是不可变列表，不含插件实例、权限处理器对象或玩家信息。`channels()` 每次查询当前存在的通道。`permissionLinks()` 返回本次启动建立的关系。插件被禁用后，已注册权限仍可能出现在列表中，默认解析器会重新核验声明者。

```java
for (Soil.Channel route : port.channels()) {
    String address = route.address();
    boolean requiresRequest = route.deferred();
    // deferred 为 true 时只能使用 request。普通通道也可以用 request。
}
for (Soil.PermissionLink link : port.permissionLinks()) {
    if (link.kind() == Soil.PermissionKind.UNRESOLVED) {
        getLogger().warning(link.plugin() + " -> " + link.forge());
    }
}
```

通道可在查询后被关闭，应处理 `request` 的失败和取消。需要这两项接口的组件应声明最低桥接版本 0.1.1。原有 `listen`、`call`、`request` 和权限查询签名不变。

### 让模组返回区域计算结果

`listenAsync` 在服务端线程启动处理，返回 `CompletionStage<byte[]>`。可以用 [RegionScheduler.submitIndependent](../docs/API.md) 取快照、在区域工作线程处理脱离世界的数据，再由服务端线程验证目标并提交结果。计算函数不能持有 Bukkit 玩家、Forge 世界或可变容器。调用方统一使用 `request`。禁止在游戏线程等待 `get()` 或 `join()`。

完整可编译的配对代码包括 [插件](test/interop/Interaction.java)、[Forge 模组](test-mod/src/check/mod/ModWitness.java)、[两区域往返验证](test-region/src/check/region/RegionRoundTrip.java)和[公共接口](contract/dev/soil/api/Soil.java)。区域验证特意使用有时限的同步点来证明重叠，生产计算函数不要等待其他区域或主线程。

### 调用边界与故障处理

| 操作 | 语义 |
| --- | --- |
| `listen` 和 `call` | 仅服务端线程。同步调用返回复制后的字节。重复注册、同一通道递归和超过 16 层的调用被拒绝 |
| `listenAsync` | 只允许 `request` 调用。处理器应迅速返回，异步结果最多等待 30 秒。超时在服务端刻检查，迟到回复不再交付 |
| `request` 和 `hasPermissionAsync` | 任意线程提交，已接纳的操作在后续服务端刻执行。未注册、关闭或超限时可返回已经失败的 future，参数错误会直接抛异常。不要假设所有失败回调都在主线程 |
| `permissions` | 在服务端线程注册三态权限源。仅返回 `ALLOW`、`DENY` 或 `UNSET`，避免递归调用权限 API。关闭订阅即移除 |
| 容量 | 单条请求或回复最多 65,536 字节。待处理总数上限 1,024，队列预算 4 MiB。每个等待中的异步回复预留 64 KiB，最多 64 个 |
| 调度 | 每刻最多处理 64 项，项目间检查 2 毫秒预算。无法抢占执行中的慢回调。回复在后续服务端刻交付 |
| 失效 | 停用插件、关闭通道或停服会取消相关待处理结果。已由对方提交到其他执行器或区域调度器的工作不会自动撤销，接收方应管理其生命周期并在提交前重新验证 |

本地实验分支在同步处理器返回时再次核对发送端、接收端及通道登记。即使同一处理器立刻重新注册同名通道，旧调用也会收到 `CancellationException`，旧请求的 future 会被取消。处理权限查询时若发起插件已停用，旧异步查询同样取消。处理器已经写入的世界数据不会随请求取消而回滚。桥接层交付排队请求的成功、异常和取消结果时使用发送端的类加载器。调用者自己取消 future 或为已完成的 future 添加回调时，应自行处理执行线程与上下文。

消息只在同一服务端进程内传递。通道路径使用 `mod:模组id/通道` 或 `plugin:小写插件名/通道`，通道由小写字母、数字、点、下划线、短横线和斜杠构成，最长 96 个字符。请求和回复都复制字节。此 API 不使用 Java 反序列化，也不开放网络监听。`sender` 便于路由和检查约定，不能作为不可信代码的身份凭证。对手工上报的玩家 UUID、金额和目标坐标仍需业务校验。

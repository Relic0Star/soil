# 兼容层 0.1.1 实测记录

环境为专用服务端 Minecraft 1.20.1、Forge 47.4.32、RegionForge 0.5.6、Java 17。测试从空 Forge 目录创建独立本机副本。使用 [锁定版本的第三方插件](test/plugins.json)、[测试插件](test/) 和 [Forge 验证模组](test-mod/src/check/mod/ModWitness.java)。参阅[复测步骤](TESTING.md)和[构建摘要与分组结果](test-results.json)。

**结果是指定版本和功能的验证。** 本轮 13 次协议客户端测试中有 12 次通过。EssentialsX 组能执行部分命令，整组失败。另有一组只验证混合服启动、写盘和重启。没有验证几十人在线时的 TPS，也没有证明任意插件与任意模组可同时开启全部并行选项。

## 带客户端的真实服务端

每组都使用单独的 Java 进程和回环网络上的 1.20.1 协议客户端。成功组要求断言完成、无匹配的严重错误、兼容层关闭、全部维度保存、进程正常退出，且安装的 JAR 摘要保持不变。一个里程碑可能包括多个断言，也可能只是等候服务器进入某个状态，各组存在重复步骤。

| 组合 | 里程碑 | 实际验证 |
| --- | ---: | --- |
| Forge 默认处理器 | 60 | 保留 `forge:default_handler`，插件读取 Forge 节点 |
| Soil 处理器 | 60 | `soilplugins:bridge` 读取插件显式决定，双向授权与撤销，别名和缺失节点 |
| 外部处理器 | 60 | 测试模组的 `soilcheck:external` 保持选中。未对其他实际权限模组作兼容承诺 |
| 两区域异步往返 | 67 | 三次插件请求，模组并行计算，服务端线程核验并返回结果 |
| 常用插件首次登录 | 64 | Vault 1.7.3-b131 的 SuperPerms、PlaceholderAPI 2.11.6、Player 扩展 2.0.9、CustomJoinAndQuitMessages 1.8.0-b0 |
| 同一存档再次登录 | 64 | 重新启动，核实回访消息与占位符替换 |
| 常用插件加 LuckPerms Bukkit 5.5.103，写入组权限 | 93 | Vault 选中 LuckPerms。控制台实际授权、拒绝与撤销，核对插件名、原名及 Forge 查询，冲突时拒绝 |
| 上述版本重启，撤销组权限 | 86 | 重启后先核验组授权和别名拒绝，再解除继承并确认两侧恢复默认值 |
| 常用插件加 LuckPerms Forge 5.4.102，写入组权限 | 100 | 仅装 Forge 版，保留 `luckperms:permission_handler`。Vault 使用 SuperPerms。导出的插件权限可控制实际命令，个人拒绝能覆盖组允许 |
| 仅用 Forge 版 LuckPerms 的同一存档重启 | 93 | 进入后先验证授权与原生拒绝仍生效，移出组后再次验证，再删除测试组 |
| Bukkit 版 LuckPerms 和常用插件加 4 个 Forge 模组 | 78 | Clumps、FerriteCore、Jade、ModernFix 同时在场，保持额外模组保护，协议客户端可进服 |
| WorldEdit Bukkit 7.2.20 | 65 | 显式启用指定适配器。`//set` 和 `//undo` 后检查实际方块。再次编辑和撤销命名箱，朝向、名称、槽位与 7 颗钻石一致，附近无物品掉落 |
| WorldEdit 加 EssentialsX 2.20.1 | 68，**未通过** | `essentials:balance`、`essentials:ping`、`essentials:me` 收到预期回复，仍有下面 4 项日志问题 |

公共步骤还包括登录前拒绝第二个测试连接、同步与异步调度、命令补全和拦截、Bukkit 与 Paper 聊天修改和取消、物品 NBT、主副手放置、破坏、游戏模式和传送。测试同时用原版命令核对服务端状态，避免只从插件日志判断世界是否改变。

### EssentialsX 已知问题

原始插件检测到 Forge 后报告平台不受支持，反射查找 `MinecraftServer.getServer()` 失败，命令构建方法 `buildCommandMethod` 未解析，正常关服时还报告疑似 reload。游戏本身退出码为 0，回归脚本保留这些错误并返回非零。不要据此启用生产经济系统或直接迁移玩家数据。

## 区域计算和权限

[区域测试模组](test-region/src/check/region/RegionRoundTrip.java)在两处相距 512 格的方块上取得快照。三次调用都先向插件返回请求已提交，再收到数值 `106250325000`。测试同步点观测到两个不同工作线程同时执行，且其间服务端刻继续推进。六个任务提交成功，排队、跳过、错误和拒绝计数最终均为零。测试有意控制执行时序，只用于验证并发和线程边界。

权限验证使用在线非 OP 玩家。另测整数节点离线结果保持为 37，动态上下文由原节点解释。`soilplugins:bridge` 是按存档选择的可选处理器。生产服应单独复测每个敏感权限的默认值、组继承、拒绝、撤权和下线行为，参见[配置说明](INTEROP.md)。

### 导出节点和错误映射

在同一测试服复现了 0.1.0 的一个错误。若插件默认允许或附加了允许值，但其别名指向不存在的 Forge 节点，插件查询拒绝，模组读取导出节点却可能获得允许。0.1.1 让这条默认解析路径重新检查目标。测试还让插件声明的默认拒绝与原生允许冲突，分别核对同名、别名和导出节点。外部处理器显式覆盖节点值时仍尊重其独立语义。

管理员通过 `soilplugins nodes` 能看到原生、映射、导出和未解析记录。另测目录分页、按两端名称过滤、无权限调用与补全、端点快照不可修改和停用后的通道回收。两个方向均在实服调用过 `channels()`、`permissionLinks()` 和请求接口。

单独进行了 6 次预期失败的隔离启动。覆盖原生布尔、动态、整数节点的映射，以及保留名称、重复目标和链式映射，都在 Forge 完成启动前拒绝。配置文件在脚本退出后按字节比对一致。

## 模组与插件混合存档

同一测试世界启动两次，每次 19 个里程碑。Forge 模组包括 Balm、Clumps、Create、Farmer's Delight、FerriteCore、Jade、ModernFix、Waystones。插件为 LuckPerms、Vault、PlaceholderAPI、CustomJoinAndQuitMessages、WorldEdit，另有 Player 扩展和 4 个自测插件。模组锁定清单见 [mods.json](../test/integration/mods.json) 和 [create.json](../test/integration/create.json)。

第一轮放置 `create:andesite_casing`、朝北的 `farmersdelight:stove`、朝西的原版箱子及其 5 号槽中的 11 个 `create:andesite_alloy`。执行 `save-all flush` 并关服。第二轮直接读取存档，不再次放置。两次均通过方块和 NBT 检查，状态始终保留 `dimensions=unreviewed-mods`。没有使用模组客户端登录，也没有验证 WorldEdit 编辑模组方块。

## JVM 测试与安装

四组 JVM 测试分别通过 27 项插件检查、22 项调度与会话检查、22 项描述文件和生命周期检查、62 项通信与权限检查，共 133 项，另验证预期拒绝。覆盖队列容量、字节复制、异步返回、超时、重复订阅、递归、停用清理与撤销。安装器校验 16 份外部运行库，另测同版重复安装、缺失文件恢复和冲突拒绝。安装器不替用户接受 EULA。

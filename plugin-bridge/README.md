# Soil Plugin Bridge 0.1.5

> [下载 Soil 0.5.9 空服包](https://github.com/Relic0Star/soil/releases/download/v0.5.9/Soil-1.20.1-0.5.9-server.zip)。兼容层默认停用，包内没有插件。运行时请以[实服验证范围](VALIDATION.md)为准，八组[离线 Java 测试](TESTING.md#构建及快速检查)另覆盖 631 项。

适用于 **Minecraft 1.20.1、Forge 47.4.32、JDK 17 专用服**。从空 Forge 安装开始。模组照常放在 `mods/`，兼容的 Bukkit、Spigot 和 Paper 插件放在 `plugins/`。此模块可选，默认不修改原版服务端文件、Forge 权限处理器或 RegionForge 的并行审查策略。

**实验版，请在空服或存档副本验证后使用。** 现有实现覆盖一部分插件 API，仍有不支持的方法。不要仅凭启动成功判断领地、权限、经济、反作弊或物品保护是否生效。

- [EssentialsX、AuthMe 与 CMILib](COMMON.md) 给出六插件和八插件预设、手动部署、重启验收及已知限制。CMI 本体尚未实测。
- [0.1.5 离线实服报告](../docs/PLUGINS.html)展示插件组合、两份独立账号库的 24 客户端认证，以及两种权限方案下的 24 和 40 客户端负载。
- [通用插件记录](common-results.json)、[八模组混合存档](mixed-results.json)和[六组独立负载](../docs/results/v0.5.9/clients.json)分别保留版本、构建摘要和复核数据。
- [权限和双向通信](INTEROP.md)介绍配置、调用示例、线程和失效规则。
- [SoilWhere 示例](examples/where/README.md)包含能实际运行的命令插件和配套 Forge 模组，可用 `/soilwhere` 检查双向请求和撤权。
- [SoilPlaceholders](examples/placeholders/README.md)让服主把指定的模组或插件权限显示为 `%soil_build%` 等占位符。
- [SoilQuietStop](examples/quietstop/README.md) 给最后一批玩家离服后的权限更新留出处理时间，仅控制台可以启动或取消。
- [0.1.1 历史实测记录](VALIDATION.md#兼容层-011-历史实测记录)和[玩家负载图表](https://github.com/Relic0Star/soil/blob/v0.5.7/docs/PLAYERS.html)分别列出常用插件兼容情况与两台主机的 24 人、40 人测试。
- [构建和复测](TESTING.md)说明独立测试服、客户端回归和重启验证。
- [第三方依赖](NOTICE.md)列出来源、安装范围和版本锁定方式。

**从 0.1.0 升级。** 旧版在插件声明有默认允许或附件授权、同时映射目标缺失时，导出的 Forge 节点可能与插件侧判定不一致。0.1.1 让导出解析器复用原生目标和缺失目标的有效判定，并拒绝与整数或动态节点重名的别名。请更新完整桥接模块，停服备份后将旧桥接 JAR 和旧 `soil-libs/` 移出，再安装新版。

## 安装

[下载 Soil v0.5.9 空服包](https://github.com/Relic0Star/soil/releases/download/v0.5.9/Soil-1.20.1-0.5.9-server.zip)并解压到空目录。包内的 0.1.5 兼容层默认待启用，`plugins/` 为空。服主自行放入可信插件后运行 `start.bat` 或 `sh start.sh`。启动器只补齐运行库，再把桥接模组从 `soil-libs/bridge/` 移入 `mods/`。删除最后一个插件不会自动移除桥接模组。还原步骤见包内 `开服说明.txt`。已有 Forge 服请先停服并备份，勿覆盖旧目录。

### 从源码构建的安装工具

以下预设和独立安装器仅用于维护者自行构建的本地开发包。GitHub 空服包不含这些工具、插件或示例。

如需复现测试组合，从本地 `--plugins` 开发包的解压目录执行 `install-plugins.bat --common` 或 `sh install-plugins.sh --common`。`--essentials` 只装六插件组合。`--authme` 只为已放入的受支持 AuthMe 版本准备专用依赖和桥接层。无参安装保持空服。完整版本和升级说明见[常用插件安装指南](COMMON.md)。

若下载或安装中断，在原解压目录重新执行安装脚本。Java 无法下载 Mojang 服务端或映射文件时，安装器可改用系统 `curl` 请求相同的官方文件。两条路径均核验文件大小和 SHA-256。
脚本会确认两份启动参数和 Forge 服务端 JAR 是否齐备，再核对运行库。遇到文件校验失败，应保留原文件排查，另选新目录重装。

1. 准备 [Forge 1.20.1-47.4.32](https://files.minecraftforge.net/net/minecraftforge/forge/index_1.20.1.html) 的全新专用服，或按照[核心构建步骤](../docs/DEVELOPMENT.md)准备 Soil 开发服。先停服。升级时备份世界、配置、`mods/`、`plugins/` 和 `soil-libs/`。
2. 在源码根目录使用完整的 JDK 17 生成安装器。将环境变量 `SOIL_FORGE` 指向上一步准备好的专用服目录。Windows 下可执行以下命令。

```powershell
.\plugin-bridge\build.ps1 -Forge "$env:SOIL_FORGE"
java -jar plugin-bridge/build/soil-plugins-installer.jar "$env:SOIL_FORGE"
```

Linux 下使用同一个环境变量。

```sh
sh plugin-bridge/build.sh "$SOIL_FORGE"
java -jar plugin-bridge/build/soil-plugins-installer.jar "$SOIL_FORGE"
```

已有安装器时只需执行第二条命令。默认通过 HTTPS 获取锁定的运行依赖。离线目标可在服务端目录参数后再指定一份完整的 `plugin-bridge/downloads` 缓存。安装器会检查文件名和 SHA-256，遇到不一致的已有文件会中止。重新安装同一版可以补回缺失文件。升级前把旧版桥接模组和旧 `soil-libs/` 移到备份目录，勿将新旧版本混放。

3. 检查目录结构。下列文件名对应 0.1.5。`plugins/` 下直接放插件 JAR。不要把同一插件的 Forge 版和 Bukkit 版同时装入，也不要把 Bukkit API、开发包或任何 `test-*.jar` 装入正式服。

```text
mods/
  regionforge-1.20.1-0.5.9.jar     使用 Soil 区域调度时安装
  soil-plugins-1.20.1-0.1.5.jar    桥接模组
soil-libs/                          安装器管理的运行库
plugins/                            服主自行选择的可信插件
config/
  soil-permissions.properties       可选的一对一权限映射
  soil-plugin-nodes.txt             可选的运行时插件权限清单
```

4. 按原来的 Forge 或 Soil 方式启动。首次启动仍由服主阅读并接受 [Minecraft EULA](https://aka.ms/MinecraftEULA)。客户端不需要安装桥接模块，其他 Forge 模组的客户端要求照旧。测试脚本使用的离线模式只用于回环地址上的一次性副本。
5. 从服务端控制台执行 `soilplugins` 查看启用和失败的插件。玩家需要 `soil.plugins` 权限。执行 `soilplugins channels` 可查看端点、通道和队列，执行 `soilplugins nodes [前缀] [页码]` 检查映射及未解析的节点，执行 `soilplugins permission 玩家名 权限节点` 可检查当前在线玩家的权限来源。确认依赖和权限后再开放用户访问。插件和模组的增删都需要完整重启。

## 选择权限行为

不改设置时保留当前 Forge 处理器。Bukkit 可以查询注册过的无动态上下文布尔节点。插件描述文件、命令权限及附加清单里声明的合格权限会以 `soilplugins.bukkit.` 前缀注册到 Forge。若希望 LuckPerms、Bukkit 附件等还能控制普通模组已有的布尔权限，需要在停服后为该存档选择 `soilplugins:bridge`。请先看[冲突处理和配置示例](INTEROP.md)。一个存档同时只能选择一个 Forge 权限处理器。

0.1.5 在权限插件切换委托时，会在服务端线程重新读取当前附件。插件停用或玩家离线时会清理相关附件。后台任务应通过 `hasPermissionAsync` 查询，执行时按 UUID 检查当时在线的玩家。涉及原会话的操作还要复核玩家连接。详见[权限判定细节](INTEROP.md#权限判定细节)。

## 可选的 WorldEdit 支持

只为此前验证过的 [WorldEdit Bukkit 7.2.20](https://modrinth.com/plugin/worldedit/version/DfjpjdP5) 提供实验适配器。安装器不会安装 WorldEdit。将该版原始插件放入 `plugins/`，在服务端 `user_jvm_args.txt` 中另起一行加入以下开关，随后重启。

```text
-Dworldedit.bukkit.adapter=dev.soil.worldedit.SoilAdapter
```

检查日志是否出现 `Using dev.soil.worldedit.SoilAdapter as the Bukkit adapter`。只有插件名称、显式开关和原文件摘要全部匹配时，桥接层才向这个插件提供适配器。禁止在缺少适配器时绕过 WorldEdit 自己的编辑保护。

先在已加载的原版选区复测编辑和撤销。[复测步骤](TESTING.md#方块和物品回归)还会检查混合选区能否保留含模组齿轮的箱子。WorldEdit 使用独立的写入路径，拒绝某个方块时不会回滚已成功的其他编辑。请勿对含模组方块、Forge 能力数据、复杂实体或未加载区块的选区批量操作。跨服粘贴、实体复制、客户端假方块与自定义生物群系仍需另测。

## 兼容范围

| 部分 | 运行行为 |
| --- | --- |
| 加载和依赖 | 支持常见 `plugin.yml`、部分 `paper-plugin.yml`、启动顺序、显式类路径依赖和基础 Paper bootstrap。查找类时直接依赖优先，间接依赖按声明的共享关系可见。`join-classpath: false` 关闭这一条导入路径。Paper 的 bootstrap 和 server 共用加载器，其他允许共享的路径仍然有效。由服务端另行安装的插件私有库不向下游导出。拒绝自定义加载器、自动远程库解析和超出版本范围的插件。没有旧版材料字节码转换 |
| 命令和事件 | 包括权限检查、别名、补全、玩家命令改写和取消、登录前检查、进入退出、游戏模式、插件发起的传送、方块左右键，以及部分方块放置与破坏事件。没有覆盖所有原版、模组和插件操作 |
| 命令来源 | 插件命令接收玩家与本地控制台。原版或模组已注册的同名根命令保留，冲突时尝试 `插件前缀:命令`。RCON 和命令方块不会作为本地控制台代理 |
| 聊天 | Bukkit 与 Paper 可以改写消息内容或取消。原消息仍由 Minecraft 处理过滤和投递。Forge 事件未提供签名，Paper 侧拿到系统消息视图。支持限制玩家收件人和逐人渲染，具体限制见下文 |
| 世界和物品 | 支持部分世界、区块、方块状态和在线玩家背包接口。遇到 Bukkit 无法无损表示的原生数据时会限制读写，详见下文 |
| 服务和权限 | 覆盖服务注册、部分 Vault 对接、Bukkit 权限附件和[历史记录](COMMON.md)所列版本的 LuckPerms。Forge 布尔权限可以映射，整数和动态上下文由原处理器或原节点逻辑计算 |
| API 边界 | 没有完整 CraftBukkit、NMS 或 Paper 实现。依赖特定内部字段、协议、世界生成、GUI、跨版本反射或私有服务端补丁的插件可能失败 |

同步任务及 Paper 的全局、区域、实体调度回调都在 Forge 服务端线程执行。后台插件任务有独立工作池。需要区域并行时，让模组提交只处理脱离世界的数据的 [RegionScheduler 任务](../docs/API.md)，再通过[异步回复](INTEROP.md)交还结果。不要将实时世界对象传给工作线程。添加模组可能触发 `dimensions=unreviewed-mods` 等保护，执行 `regionforge compat` 检查。不要为提升显示的并发数批量信任未知模组。

同时包含两个描述文件时优先读取 `paper-plugin.yml`。如果其中声明自定义 `loader`、直接声明 `commands` 或缺少 `api-version`，当前实现会拒绝加载，不会再尝试另一个描述文件。

## 混装服的物品、方块与标签

- **物品。** 只接受注册名完全匹配的原版 Bukkit 材料。模组物品、带可序列化 Forge 能力的物品，以及含非空 `ForgeCaps`、`ForgeData`、嵌套模组物品或非有限数值（`NaN`、正负无穷）的 NBT 都留给 Forge。即使物品显示为原版砖块，也可能需要保留原生数据。这样可以避免通过文本 NBT 往返时把数字变成字符串。
- **背包。** 普通插件直接读取或覆盖这些槽位、整批读写涉及这些槽位时会收到 `UnsupportedOperationException`。查找和增减物品会跳过这些槽位，空位查询仍视其为已占用。批量写入先验证全部变更，遇到不能重建的物品时整批拒绝。认证用的只读登录快照会省略无法表示的物品，不能把该快照写回背包。
- **方块。** 在已加载区块可通过 `getBlockData().getAsString()` 读取带命名空间的状态。缺少对应材料时，`getType()` 可能抛出异常。普通 `setType`、`setBlockData` 允许原样写回，允许用明确的模组状态替换可写目标，但拒绝改变已有模组方块或模组方块实体。切换同一原版箱子的朝向可以保留方块实体。带有未展开战利品表的容器受保护，检查过程不会开箱或生成物品。若替换会丢失原生数据或容器内的原生物品，写入会抛出 `UnsupportedOperationException`，关闭物理更新也一样。
- **玩家点击。** `PlayerInteractEvent` 可接收左键开始与右键方块事件，包括手、方块面和右键相对命中点。可分别控制方块使用与物品使用，不能撤销 Forge 已作出的拒绝。若回调替换手持物或目标方块，当前操作停止，保留回调的更改。对无法无损转换的物品或方块，不构造 Bukkit 点击事件。插件和模组可通过 [Soil 点击规则](INTEROP.md#按注册名拦截玩家点击)按完整注册名拒绝这类玩家操作。
- **破坏事件。** 原版目标的 `BlockBreakEvent` 可修改经验和取消破坏。模组目标不会触发此事件，`setDropItems(false)` 也没有传回 Forge。自动拾取、改写掉落物或记录破坏的插件需要单独验证，避免重复发放。
- **放置事件。** 手持物品无法无损转换、放置前后含非原版方块，或缺少匹配的玩家右击记录时，由 Forge 处理放置，**不会触发 Bukkit 的 `BlockPlaceEvent` 或 `BlockMultiPlaceEvent`**。这也可能发生在放置原版方块时。仅靠这些事件的领地、防破坏或日志插件无法覆盖此类操作，应在 Forge 侧另行检查并实测。
- **标签。** 数据包重载后，服务端线程更新已读取的方块、物品、流体、实体类型和游戏事件标签。已持有的 `Tag` 会反映新成员，之前取得的 `getValues()` 集合仍是只读快照。已删除的标签在旧引用上返回空集合。枚举只包含 Bukkit 能表示的成员。

## 聊天收件人与显示内容

插件未改动聊天或仅读取收件人集合时，消息沿用原版广播。Bukkit 先筛选玩家，Paper 的 `viewers()` 可继续缩小范围。Bukkit 显式筛选后，即使只有发送者在线、筛选前后人数相同，控制台也不会自动收到副本。Paper 单独筛选时，仍需显式移除不应收到消息的控制台。

定向投递只接受这次广播中的原生玩家连接和获准的控制台。加入范围外的玩家或未知 `Audience` 会取消整条消息。投递前再次核对连接，等待期间掉线后用相同 UUID 重连的玩家收不到发往旧连接的定向内容。

- 可以用 Paper 的 [ChatRenderer](https://jd.papermc.io/paper/1.20.1/io/papermc/paper/chat/ChatRenderer.html) 为不同收件人生成不同的显示内容。Forge 事件本身没有提供玩家签名，Paper 侧拿到系统消息视图。实际投递仍走原版玩家聊天和过滤流程。收件人需要原版过滤且消息含过滤标记时，使用原版过滤后的正文，跳过该收件人的自定义显示内容。
- Bukkit 正文为 `null` 或超过 65,535 个 UTF-16 代码单元时，在进入 Paper 事件前取消。自定义 Bukkit 格式模板最多 4,096 个代码单元，格式化结果最多 16,384 个。改写后的正文、显示名或每份渲染结果的 JSON 各限 65,535 个代码单元，一条消息合计最多 1 MiB UTF-8 数据。
- 逐人渲染在投递前完成。渲染器抛出异常、返回 `null` 或结果超限时取消整条消息，不回退到公开广播。同类警告仅在首次发生时记录。自定义 `Audience`、第三方代理连接、完整签名接口或特定异步线程语义仍需单独验证。
- [复测步骤](TESTING.md#聊天收件人与重连)区分离线断言和实服检查。使用 EssentialsXChat 时，请另测昵称、颜色、前缀和禁言，并分别核对收件人、旁观者与控制台的实际输出。

## 异步区块与玩家传送

兼容层 0.1.5 延续了 0.1.4 对部分 Paper `World.getChunkAtAsync` 与 `Player.teleportAsync` 调用的支持。区块未就绪时先返回 future。请用后续回调接收结果，避免在服务端主线程上用 `join()` 或 `get()` 等待。已加载的区块可能立即完成。

- `generate=false` 请求会先查已加载的区块，再通过原版存储工作线程检查保存记录。只有坐标相符、状态为 `minecraft:full` 的现有区块才会申请加载。缺失或不完整时返回 `null`。同一时间有其他调用明确允许生成时，两者可以共享结果。紧急参数不保证插队。
- 同维度、同坐标、同类请求可共用一次加载。每个调用者持有自己的 future，取消一份不影响其他调用者。本功能至多接纳 128 份未结请求，每刻最多启动一次新加载和一次存储查询，各自至多两个同时进行。队列已满时请求会异常完成，等待上限为 600 刻。
- 异步传送会复制目标坐标，准备完成后在主线程触发一次传送事件。若监听器改写目标区块或维度，会先准备新地点。事件取消或玩家会话已改变时不会执行传送。准备完成后，普通加载票据保留 2 刻，传送票据保留 40 刻，随后交回原版。
- [实服记录](common-results.json)覆盖了区块共享、单独取消、目标改写、监听器取消、存档重启和未生成区块检查。不会授予异步线程直接读写世界的权限。其他实体类型、外部插件自带调度器及直接调用服务端内部类仍需单独验证。

## 运行维护

插件和模组都是拥有服务端进程权限的可信 Java 代码。类加载器隔离和端点名称不能阻止恶意插件。默认在加载未签名插件时跟踪常见 `Executors` 和 `Timer` 工厂创建的资源，停用时尝试回收，磁盘插件 JAR 保持原样。需要排查冲突时可设置 `-Dsoil.plugins.unmanagedExecutors=true`，这会让插件自行承担相关线程的退出。自建线程、签名包和不受支持的线程池仍由插件负责。

**关服时留意权限更新。** [0.1.1 的 40 人农场测试](VALIDATION.md)中，Forge 版 LuckPerms 曾在保存完成后报告工作线程超时。请先停止接入，待 `list` 确认无人后执行 `save-all flush`。若已选装 SoilQuietStop，确认保存完成后可用 `soilquietstop start`。等待期间可以 `soilquietstop cancel`，观察到新登录也会自动取消。它不会截获 `stop`，不替代备份和日志检查。

撤回兼容层前，先停服并完整备份。把曾改成 `soilplugins:bridge` 的存档权限配置恢复为此前的处理器，移出依赖桥接 API 的模组和 `plugins/`，移除可选 JVM 开关。保留插件数据备份，安装器不会自动恢复世界数据。

- **GitHub 空服包。** 将 `mods/soil-plugins-*.jar` 移回 `soil-libs/bridge/`，把已安装的 `soil-libs/authme/` 移到服外。保留其余 `soil-libs/` 文件，启动器仍会校验随包运行时。用 `--verify` 检查，再在副本上启动。
- **独立插件安装器。** 如果原来的 Forge 服务端没有使用 Soil 空服包的启动器，可把 `mods/soil-plugins-*.jar` 和 `soil-libs/` 一起移到服外。

重新开放前确认替代的登录验证、权限配置和存档读写均符合要求。

# Soil 常用插件安装与验收

适用环境为 Minecraft 1.20.1、Forge 47.4.32 和 64 位 Java 17。优先在全新目录试开，保留正版验证和本机监听。**预设仅提供公开的 CMILib 库。** 本地实验分支对 [CMI 9.7.6.5](CMI.md) 的验证使用独立空服。

本文面向 Soil 0.5.9 与兼容层 0.1.5。配置时请核对[混装服读写限制](README.md#混装服的物品方块与标签)、[聊天行为](README.md#聊天收件人与显示内容)和[权限判定](INTEROP.md#权限判定细节)。当前构建的记录见[匿名结果](common-results.json)，复现步骤见[实服测试说明](TESTING.md)。

## 使用 GitHub 空服包

[下载 v0.5.9 空服包](https://github.com/Relic0Star/soil/releases/download/v0.5.9/Soil-1.20.1-0.5.9-server.zip) 后将 `Soil-1.20.1-0.5.9-server.zip` 解压到空目录，按 `开服说明.txt` 完成首次启动。包内没有第三方插件，全新安装且 `plugins/` 为空时不会启用兼容层。添加插件前先停服、备份，把自己信任的原件和插件依赖放入 `plugins/`。查看下文版本和限制，尤其不要混装两种 LuckPerms。

使用 `start.bat --install` 或 `sh start.sh --install` 可在不开服时准备依赖和首次安装设置。首次检测到插件 JAR 时，启动器会补齐校验过的 16 个运行库，并将兼容模块移入 `mods/`。手动提供支持的 AuthMe 原件后，还会补齐它的私有运行库。`--verify` 只验证现有文件。启用后使用随包的启动脚本，核对 `soilplugins` 的结果。空服没有此命令。

### AuthMe 首次注册

公开空服包不会安装第三方插件。服主自行放入受支持的 AuthMe 5.7.0 或 6.1.0 Spigot Legacy 后，启动器会校验原件和依赖。仅在 `plugins/AuthMe/` 尚不存在时，安装或首次启动才会新建 `config.yml` 并写入下面的设置。这样在 SQLite 上新注册后，自动登录可以直接读取已写入的记录。身份认证、密码校验、数据写入和登录超时仍由 AuthMe 负责。

```yaml
DataSource:
    caching: false
```

**已有服务器和独立安装器用户**请先停服备份。如果使用 SQLite，在原来的 `DataSource` 段中检查 `caching`，需要采用本版受测设置时改为 `false`，保留其他字段。不要重复添加顶层段，也不要覆盖原数据库连接信息。已有数据目录即使缺少配置也不会被启动器改写。`--verify` 不会生成设置。其他数据库后端及其缓存开销没有在此版本测量。

在存档副本使用新账号并发注册，检查每个账号都完成注册和自动登录。重启后重新登录，再逐个核对背包、权限和余额。不要从测试目录复制离线模式、每地址注册数量或其他网络设置。[查看首次超时与对照方法](TESTING.md#注册后缓存可见性)。

## 从源码复现开发者测试组合

以下安装器、脚本和预设仅随维护者本地构建的 `--plugins` 开发包生成。GitHub 空服包不提供这些命令。需要复测时，请先按[构建说明](TESTING.md)准备独立测试目录。脚本校验文件名与 SHA-256，安装时不启动游戏，不修改 `eula.txt` 或 `server.properties`。

| 选项 | 安装结果 | 使用场景 |
|---|---|---|
| 无参数 | 桥接模组和运行库，`plugins/` 保持为空或保留已有插件 | 自选插件、使用 Forge 版 LuckPerms |
| `--essentials` | LuckPerms Bukkit 5.5.103、Vault 1.7.3、PlaceholderAPI 2.11.6、EssentialsX、EssentialsXSpawn、EssentialsXChat 各 2.21.2 | 需要基础指令、经济、出生点及聊天 |
| `--common` | 上述六个插件，另加 AuthMe 5.7.0、CMILib 1.6.1.6 和 AuthMe 私有依赖 | 在新服复现八插件组合 |
| `--authme` | 按 `plugins/` 中已有的受支持 AuthMe 原件安装其私有依赖 | 自选组合或单独部署 AuthMe |

从解压目录运行以下命令之一。首次安装需要联网，下载中断后可以重试相同命令。

```powershell
.\install-plugins.bat --common
```

```sh
sh install-plugins.sh --common
```

已有 **同版本 Forge 专用服** 时，先停服，单独使用安装器。在下例中，当前目录是测试服根目录，安装器也已放在这里。最后还可加一个包含所需锁定文件的缓存目录供离线安装使用。

```sh
java -jar soil-plugins-installer.jar --common .
```

- 两个预设仅接受所选清单的原件，检测到已有其他插件 JAR、摘要不符或 Forge 版 LuckPerms 会终止安装。请改用无参脚本，再单独加入可信插件。需要 AuthMe 时先放入一个受支持的 AuthMe 原件，再执行 `java -jar soil-plugins-installer.jar --authme .`。不要同时加载两个权限后端。
- 升级前完整备份世界、配置、权限与经济数据、认证数据库、`mods/`、`plugins/` 和 `soil-libs/`。停服后将旧桥接模组与旧 `soil-libs/` 备份至服务端目录以外。确认新桥接模组、运行库和认证依赖配套后才开服。不要把旧版插件和新版同名插件放在一起。
- 若安装器报告文件冲突，先检查原件和备份，勿关闭摘要检查。插件自身仍可能访问上游获取语言文件或检查版本。脚本不替插件接受使用条款。
- 阅读 [Minecraft EULA](https://aka.ms/MinecraftEULA) 并自行确认后，再用 `start.bat` 或 `sh start.sh` 启动。首次验证只允许测试玩家访问。停服时输入 `stop`，等世界和数据库写完再复制或备份。

## 服主验收顺序

1. 控制台执行 `soilplugins`。八插件组合应有 8 个插件启用，失败数为 0。核对 Vault 的经济与权限提供者、AuthMe 初始化和 CMILib 日志。EssentialsX 会输出一次针对 Forge 混合服的严重级别警告，详见下文。任何其他错误应逐项排查。
2. 用两个非 OP 测试账号分别验证注册、退出登录、重新登录和重连。为测试账号单独生成口令，不在控制台、公开日志或工单中复用。确认待登录玩家无法移动、向已登录玩家发言、执行 `/list` 或 `/essentials:balance`，并检查登录后原背包是否恢复。未认证时，命令列表只保留 AuthMe 本身登记并可用于认证的名称。登录后检查获准命令重新出现，执行 `/logout` 后再检查隐藏。列表和实际执行要分别验收。
3. 为测试账号逐项授予最低权限，分别测试 `/sethome`、`/home`、`/spawn`、`/warp`、`/msg`、`/tpa`、`/tpaccept`、`/back`、`/pay` 和 `/balance`。用两端余额、玩家位置、聊天收件人和实际物品状态交叉检查。`/heal` 和 `/feed` 可能共用冷却。
4. 验证 `/kit tools` 的授权与冷却，用 `/mute` 检查禁言。让收件人下线，执行 `/mail send` 留言。停服重启后核对原有物品、旧账号登录、家、传送点、权限和双方余额。让收件人执行 `/mail read` 与 `/mail clear`。再撤销测试权限，实际执行命令确认拒绝。任何需要的模组自定义菜单、容器、领地、跨服认证及自定义数据包都要另测。

混装服还应使用带 Forge 能力的原版物品、模组物品和装有这些物品的箱子复测登录、首次工具包、死亡、重连和重启。对照 Forge 侧保存的数据核对槽位、数量与能力值。认证只读快照会省略无法无损转换的物品。原生放置可能完全跳过 Bukkit 的 `BlockPlaceEvent`，请在 Forge 侧单独验证登录前限制和领地保护。

### 启用简体中文

首次启动完成后用 `stop` 停服，备份配置。打开下列文件修改已有字段，保留 YAML 缩进，不要重复创建同名字段。

| 配置文件 | 设置 | 验收方式 |
|---|---|---|
| `plugins/Essentials/config.yml` | 去掉 `#locale: en` 前面的 `#`，改为 `locale: zh` | 有 `essentials.ping` 权限的玩家执行 `/essentials:ping`，收到“啪！” |
| `plugins/AuthMe/config.yml` | 在 `settings:` 下将 `messagesLanguage` 改为 `zhcn` | 用测试账号注册、登出、重新登录，核对各步骤的中文提示 |
| `plugins/CMILib/config.yml` | 设置 `Language: CN` | 控制台执行 `cmil help` 与 `cmil reload`，检查中文帮助和重载结果 |

CMILib 需要对应语言文件。若首次启动允许自动下载，请确认 `plugins/CMILib/Translations/Locale_CN.yml` 和 `plugins/CMILib/Translations/Items/items_CN.yml` 已经就绪。修改后重启服务端。其他插件各自管理翻译。

此前在独立的八插件测试服中，测试玩家使用以上设置完成了两轮验证，包括重启后使用原账号登录。这两轮不计入下方的并发数据。

### 两种权限方案

使用预设中的 Bukkit 版 LuckPerms 时，控制台以 `lp user TestPlayer permission set essentials.balance true` 授权，改为 `false` 验证拒绝，用 `unset` 清除覆盖。通过 `soilplugins permission TestPlayer essentials.balance` 查看实时结果。需要让 Bukkit 权限影响已有 Forge 布尔节点时，在存档的 `serverconfig/forge-server.toml` 现有 `[server]` 段中选择 `permissionHandler = "soilplugins:bridge"` 并重启。

已有 Forge 版 LuckPerms 的存档应保留 `luckperms:permission_handler`。在此组合中使用 `lp user TestPlayer permission set soilplugins.bukkit.essentials.balance true`。`soilplugins nodes` 可检查导出的节点。若插件在运行时才声明权限，可用 `config/soil-plugin-nodes.txt` 逐行登记，例如 `Essentials essentials.warps.market`。声明本身不会授权，变更需完整重启。详见[权限和双向通信](INTEROP.md)。

## 0.1.5 实服记录与兼容边界

下表汇总[本版实测](VALIDATION.md)。建议在自己的存档副本中核对 EssentialsXChat 格式与定向消息、AuthMe 登录前后的限制、LuckPerms 撤权及重连后的权限。

| 组件 | 0.1.5 实服场景 | 仍需注意 |
|---|---|---|
| [EssentialsX 2.21.2](https://github.com/EssentialsX/Essentials/releases/tag/2.21.2) 与同版 Spawn、Chat | 经济余额和转账、家、传送点、出生点、双人传送与返回、私信、飞行、治疗清除药水效果、进食冷却、昵称、颜色、记分板前缀、工具包、游戏模式、步行速度、禁言、离线邮件及旧文本迁移 | [上游支持范围](https://www.essentialsx.net/downloads)不包括混合服。保留原平台识别和警告。部分自定义渲染和受限收件人组合仍有[边界](README.md#聊天收件人与显示内容)，不能安全呈现时会停止投递 |
| [EssentialsX 2.20.1](https://github.com/EssentialsX/Essentials/releases/tag/2.20.1) | 与 WorldEdit 的旧组合检查命令、别名执行、停服状态等 | 严格日志检查仍因一条上游平台警告返回非零。新服选用 2.21.2 |
| [AuthMe 5.7.0](https://github.com/AuthMe/AuthMeReloaded/releases/tag/5.7.0) | SQLite 注册、登录、改密、退出、重连和重启，未登录状态的原版移动、聊天、命令和物品限制 | 预设未带 ProtocolLib。AuthMe 自带的 `protectInventory` 会停用，Soil 单独处理原版背包内容和槽位数据包。不能据此推断其他模组的网络协议或自定义界面受保护 |
| [AuthMe 6.1.0 Spigot Legacy](https://github.com/AuthMe/AuthMeReloaded/blob/6.1.0/README.md) | 单独测试 Java 17 旧版构件的 SQLite 登录流程 | 上游为较旧游戏版本提供此构件。在 1.20.1 上仅作实验，未安装 PacketEvents，不随预设安装 |
| [CMILib 1.6.1.6](https://www.zrips.net/cmilib/) 和 [1.5.9.6](https://github.com/Zrips/CMILib/releases/tag/1.5.9.6) | 实际调用帮助、重载、权限拒绝和 PlaceholderAPI 注册。独立插件读取玩家句柄、连接、材料、物品 NBT、头颅纹理并发送屏幕提示 | 只验证了部分公开接口。本组未装 CMI 本体。另见[私有组合](CMI.md)，尚未验证旧库迁移和与其他管理插件共存 |

**0.1.5 混装实测。** 八插件预设与 Clumps 12.0.0.4、FerriteCore 6.0.1、Jade 11.13.4 和 ModernFix 5.29.0 同时启用。首次启动和重启均验证两名玩家的认证隔离、飞行权限、消息、传送与转账。其间一人用 `/changepassword` 更换测试口令，之后使用新口令重新登录、重连和跨重启登录。核心保留严格的维度保护。24 人响应数据来自独立的八插件空服，未加入这四个模组。

本版另设[八模组混合存档测试](TESTING.md#八模组混合存档)，使用五个第三方插件、四个测试插件和一个扩展，不登录玩家。请分别核对这项存档测试、`full-utility` 双人认证和 `common-24` 两份独立存档的结果。

AuthMe 的 5.7.0 与 6.1.0 Spigot Legacy 分别锁定 39 和 34 个专用依赖，独立放在 `soil-libs/authme/`。检测到认证插件或对应依赖目录后，缺少插件、重复提供者、依赖缺失、被更改或多出未知 JAR 时，服务端会在就绪前拒绝启动。若认证接口失效，玩家操作继续受限。卸载或更换认证方案前，应先隔离访问并完成数据备份和替代方案验证。单独移走 AuthMe JAR 会触发启动检查。同时移除插件和专用目录会解除此要求。

在新装 EssentialsX 后，第一次升级检查可能发生在 `userdata/` 创建之前。若随后收到了离线邮件，上游的[旧邮件迁移流程](https://github.com/EssentialsX/Essentials/blob/2.21.2/Essentials/src/main/java/com/earth2me/essentials/EssentialsUpgrade.java#L177-L212)可能在下次启动时将新版记录覆盖为空列表。Soil 对两个锁定版本都只让纯文本邮件列表进入该转换。新版记录原样保留，混合或无法识别的列表跳过转换并记录警告。已经丢失的邮件只能从备份恢复。

CMILib 和 EssentialsX 的专用适配只匹配指定版本和 SHA-256，在内存中生效，不改写原始插件 JAR。排查冲突时可以在 `user_jvm_args.txt` 中用 `-Dsoil.plugins.disableCmiAdapter=true` 关闭 CMILib 适配，或用 `-Dsoil.plugins.disableLegacyEssentials=true` 关闭 EssentialsX 2.20.1 的停服状态及命令别名适配。后者不影响邮件格式检查。这两个开关均不控制身份认证。

### 首次开服和关服

两个锁定版本均保留 EssentialsX 的版本检查。如果关服撤销了排队中的查询任务，正在等它返回的插件工作线程现在可以响应关服中断。

0.1.2 曾在 LuckPerms 首次获取翻译时触发线程池超时。世界已保存，但从 `stop` 到 Java 退出约用了 385 秒，严格日志检查失败。

0.1.3 对校验过的 LuckPerms Bukkit 5.5.103 原件延后提交自动翻译任务，等世界和插件就绪后交回原调度器执行。下载先写临时文件，完成后再逐个替换语言文件。下载期间关服会取消当前请求，未完成的批次不会推进刷新时间。手动翻译命令、权限数据保存和其他版本保持原流程。可用 `-Dsoil.plugins.disableLuckPermsTranslationsAdapter=true` 单独停用这项适配。

此前的独立测试服保留正版验证和默认翻译设置，预热了 LuckPerms 的依赖库。八插件首次启动时，保存后在 8 个临时文件仍待处理时关服，2.664 秒后正常退出。重启后完成 34 个语言文件的更新，再次重启复用了缓存。另一组六插件测试在 5 个临时文件仍待处理时关服，原有的两个语言文件和过期时间戳逐字节不变。这些是单次本机观察，网络、磁盘和停服时机不同，耗时也会不同。

请等 Java 自行退出再重启或复制存档。临时测试服可以在 `user_jvm_args.txt` 单独增加 `-Dluckperms.auto-install-translations=false` 关闭自动下载，复测后移除。管理员仍可使用 [`/lp translations install`](https://luckperms.net/wiki/Locale-and-Translations) 手动更新。

预设未提供 MaxMind 账户资料。AuthMe 缺少该配置时会提示停用 GeoIP 保护，第一次启动还可能报告缺少 `GeoLite2-Country.mmdb`。需要地域限制的服主应先自行配置并另行验证。

## 0.1.5 测试条件和记录

[当前离线报告](../docs/PLUGINS.html)列出实测组合、认证与指令耗时、移动和农场负载的窗口明细。下载 HTML 后可直接打开。

实服回归使用回环地址的临时空服、原版协议客户端和独立测试账号。测试脚本临时使用离线协议，暂停自动下载 LuckPerms 翻译包和 CMILib 语言文件，关闭 AuthMe 地理位置查询，并在结束时恢复服务端根配置。EssentialsX 的更新检查保持开启。未复测公网连接、正版聊天签名、跨服代理或带生产模组的长期负载。不要将测试副本中的网络、认证或注册数量设置复制到正式服。

### 两个独立存档的 24 人短测

每个存档分六批接入 24 个测试客户端，每批 4 人同时注册。A、B 两个存档各自使用全新账号库。重启时读取原来的 SQLite 账号、权限和余额。每轮检查 24 个账号、144 次移动、144 份广播投递和 432 次日常命令回复。首次注册后，还让每两人组成一对执行一次转账，重启后核对全部余额。

| 存档与阶段 | 认证 p50 / p95 / 最大值 | 命令 p50 / p95 / 最大值 | 最低 TPS | tick 工作耗时 p95 的最高值 |
|---|---|---|---:|---:|
| A 首次注册 | 133 / 154 / 154 ms | 3 / 5 / 7 ms | 20.00 | 5.02 ms |
| A 重启登录 | 61 / 98 / 98 ms | 3 / 8 / 10 ms | 20.00 | 5.56 ms |
| B 首次注册 | 114 / 128 / 128 ms | 4 / 11 / 12 ms | 20.00 | 7.95 ms |
| B 重启登录 | 81 / 112 / 112 ms | 5 / 13 / 15 ms | 20.00 | 7.13 ms |

JVM 可见 4 个处理器，最大堆 1850 MiB。两份副本都使用 SQLite，首启和重启时都确认了 `DataSource.caching` 处于关闭状态。[原缓存设置曾出现一次注册后超时](TESTING.md#注册后缓存可见性)。本机空服采用超平坦世界，视距和模拟距离均为 4。四轮各取六个最近 100 tick 的窗口，采样至少间隔 105 tick。24 个窗口中共有 0 个超过 100 ms 的 tick 间隔，最长间隔为 55.69 ms。命令包含 `/essentials:ping` 和 `/balance`，认证从客户端发出指令开始计时。不能用这些数字推算公网延迟、生产服容量或旧主机的长期 TPS。

0.1.2 修复了一个真实的并发注册问题。原先 4 个新账号同时注册时，曾连续两次出现其中 1 个账号超时。现在两个已锁定版本的 AuthMe 在允许接入前就完成注册服务初始化，账号验证和持久化继续由 AuthMe 处理。修复后两次 24 人注册和重启登录均完成，未重发失败指令。

详见[本版匿名结果与构建摘要](common-results.json)和[分版本复核步骤](TESTING.md#分版本复核测试记录)。[0.1.4 记录](https://github.com/Relic0Star/soil/blob/v0.5.8/plugin-bridge/common-results.json)仍保存在旧标签中。更早的 0.1.1 多人数据见[历史实测记录](VALIDATION.md#兼容层-011-历史实测记录)。

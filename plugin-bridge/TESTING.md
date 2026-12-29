# 构建与复测

> 当前源码为尚未发布的 Soil 0.5.9-dev O 与兼容层 0.1.5。下文列出复测方法，实际完成的实服项目见[开发进度](../docs/PROGRESS.md)。[常用插件历史摘要](common-results.json)和[离线报告](../docs/PLUGINS.html)对应已发布的 Soil 0.5.8 与兼容层 0.1.4。CMILib 用例只测公开库，CMI 本体尚未实测。

请在完整仓库根目录执行。使用 64 位 JDK 17、Node.js 22 或更高版本和 npm。首次获取依赖需要 HTTPS 连接。下例使用 PowerShell，Linux 可用 `sh plugin-bridge/build.sh /绝对路径/Forge` 构建兼容层。

## 定向实服记录

在仓库根目录执行 `node plugin-bridge/test/common-report.mjs --check-snapshot` 可离线复核[开发构建 O 的匿名摘要](../docs/results/v0.5.9-o-plugins.json)。该检查只涵盖 `bridge` 和 `full-utility` 的首次启动及重启，校验测试文件摘要、聊天接收者、区块请求计数和混装检查项。完整插件回归另行执行。

## 构建及快速检查

```powershell
$forge = 'D:/Forge-1.20.1'
java tools/Build.java - setup
java tools/Build.java $forge build
.\plugin-bridge\build.ps1 -Forge $forge
node plugin-bridge/test/installer.mjs
npm ci --prefix test/integration --ignore-scripts
```

只生成安装器时可以直接构建桥接模块。若存在 `build/regionforge-1.20.1-0.5.9-dev.jar`，构建时会额外生成区域往返测试模组。`-Target fixtures` 只编译插件材料，`-Target test` 再执行 JVM 测试，默认 `build` 还生成重映射后的运行文件和安装器。每次完整构建都要检查退出码与日志末尾的安装器摘要。构建缓存目录为 `plugin-bridge/downloads/`，输出位于 `plugin-bridge/build/`。

兼容层 0.1.5 的以下六组离线 Java 测试共 **371 项通过**。若要复跑这些检查和示例测试，可用 `.\plugin-bridge\build.ps1 -Forge $forge -Target test`。首次构建需先准备依赖。

- `BridgeTest`（93 项）使用真实 Bukkit、Spigot 和 Paper API 类检查插件回滚、只读遍历和显式筛选收件人、普通格式、空值、超长内容、渲染失败及后续正常消息。
- `ScheduleTest`（22 项）检查服务端线程、任务顺序、取消、玩家重新登录、异步回调和停用后的行为。
- `LifecycleTest`（45 项）检查依赖冲突、Paper bootstrap、加载器可见范围、线程池和元数据清理。
- `InterconnectTest`（82 项）检查通信、超时、撤权与端点失效。使用可替换的 Bukkit 委托和模拟 Forge 处理器验证附件清理、同名原生节点、异步查询时机、旧连接失效和权限源退订后再注册。
- `TranslationTest`（45 项）在本机模拟就绪前排队、停止时取消、重新启用、写入失败、完整更新和旧缓存保护。它不连接上游，也不依赖第三方插件。
- `ChunkRequestsTest`（84 项）模拟共享请求、取消、超时、存储读取失败和迟到回调，检查容量与票据回收。

以下示例和安装器检查另计。上述 371 项不包含真实 Minecraft 服务端、第三方权限插件热重载或多人负载。

- `RulesTest` 验证 SoilPlaceholders 的配置边界、按玩家隔离的实时查询、失效清理与异步拒绝。兼容层测试和构建需要锁定的 PlaceholderAPI 2.11.6，只在编译示例时添加到类路径。
- `QuietPeriodTest` 验证 SoilQuietStop 的两个等待条件、撤销、重复操作和停用清理。
- `test/installer.mjs` 在构建目录内创建临时安装布局，验证运行库、幂等安装、冲突处理与原文件保留。

## 发行空服验证

完整构建核心与兼容层后，`node plugin-bridge/test/server-setup.mjs $forge` 在新建目录运行离线验证。需准备完整测试缓存，包括支持的 AuthMe 原件和私有运行库。测试涵盖 EULA 拒绝、缺失依赖、重复安装、用户文件保护、待启用与已启用状态、缺少认证插件时拒绝启动，以及校验失败时保留原文件。测试不会启动游戏。单一 ZIP 的打包命令见[发布流程](../docs/DEVELOPMENT.md)。

另用新解压的包进行联网安装。未同意 EULA 时直接运行启动脚本应退出，不能创建世界。先运行 `--install` 和 `--verify`，`plugins/` 必须为空，`mods/` 只有核心。自行阅读并同意 EULA 后，仅在隔离的测试副本启动，保存关服并重启。检查 `regionforge status` 中的维度保护和区域线程。再手动提供原件，在另一轮启服前校验 16 个运行库和对应认证依赖，确认启动器不会添加第三方插件。

## 聊天收件人与重连

运行 `node plugin-bridge/test/viewer-proof-test.mjs` 可离线检查[投递记录的判定规则](test/viewer-proof.mjs)。它使用模拟记录，不会连接 Minecraft。

实服 `bridge` 用例先让发送者单独在线，分别清空并重建 Bukkit 收件人集合、显式筛选但保留所有玩家，检查控制台未收到副本。再加入旁观者，核对公开与定向消息、逐人渲染、取消和异常恢复。暂停一次定向渲染，让旁观者离开再以同一 UUID 重连，核对旧玩家的权限已失效、新连接未收到旧消息，随后公开消息只到达一次。还要核对超长内容和多余的系统消息副本。EssentialsXChat 的昵称、颜色和前缀另用 `essentials-chat` 等组合复测。

## 分版本复核测试记录

- 复核 0.1.4 的[匿名实服记录](common-results.json)时，请在 [Soil v0.5.8](https://github.com/Relic0Star/soil/releases/tag/v0.5.8) 对应的源码目录执行 `node plugin-bridge/test/common-report.mjs --check`，再用 `node tools/PluginReport.mjs --check` 复算[离线报告](../docs/PLUGINS.html)。`node plugin-bridge/test/common-report.mjs --check --build` 还要求本地具有同一版本的构建产物。
- 复核 0.1.1 的示例记录时，可在当前源码目录执行 `node plugin-bridge/test/bundle.mjs --check --historical`。此时示例摘要取自 [0.1.1 的存档](test-results.json)。

当前源码的 `common-report.mjs --check`、`bundle.mjs --check` 和 `PluginReport.mjs --check` 默认要求 0.1.5 的摘要。仓内仍保留 0.1.4 的数据，直接运行会因版本或构建摘要不匹配而失败。请勿将旧记录改写为新版结果。

## 0.1.5 常用插件复测

单独复现八插件组合时，在已完成构建、安装协议客户端依赖的仓库根目录执行以下操作。`$forge` 必须是配套的空 Forge 专用服，测试目录必须从未使用。

```powershell
node plugin-bridge/test/prepare.mjs $forge .work/check-full full-stack
# 阅读并同意 Minecraft EULA 后，仅在这份测试目录中自行确认
node plugin-bridge/test/common.mjs .work/check-full full-stack
```

| 测试名 | 内容 |
|---|---|
| `essentials`、`essentials-chat`、`essentials-forge` | 分别检查基础命令、聊天格式与记分板、Forge 版 LuckPerms 对插件节点的授权和撤权 |
| `essentials-play` | 用默认新手工具包、授权、冷却及重启存档核对物品数量。另测游戏模式、行走速度、禁言与离线邮件 |
| `authme`、`authme-legacy` | 分开测试 AuthMe 5.7.0 与 6.1.0 Spigot Legacy 的注册、重连、登录状态和 SQLite 重启读取 |
| `cmilib`、`cmilib-1596` | 分开使用 1.6.1.6 和 1.5.9.6 运行独立 API 消费插件 |
| `common-stack`、`full-stack` | 七插件组合和加入 EssentialsXChat 的八插件预设 |
| `full-forge` | 在 Forge 版 LuckPerms 下让一个已登录玩家与一个待登录玩家共存，验证注册与登录简写、飞行权限隔离及解锁后转账、私信、传送与聊天 |
| `full-utility` | 使用八插件预设、Bukkit 版 LuckPerms 和锁定的 Clumps、FerriteCore、Jade、ModernFix。首启及重启都要看到四个模组处于严格的维度保护范围，并完成双人认证隔离、权限、传送与转账检查。首次登录后更改测试口令，退出登录、重连和重启后均使用新口令 |
| `authme-negative` | 用 `authme` 准备新目录。缺少或重复插件、删减或更改依赖以及额外依赖分别触发一次失败，逐次检查指定原因并恢复原件 |
| `common-24`、`common-24-repeat` | 分别用 `full-stack` 准备新目录。每个新数据库执行 24 个独立账号注册和重启后登录，每次都验证背包、余额、移动、聊天与命令 |

最后两行中的测试仅在准备时换用表内指定的名称。其余组合的准备和运行使用相同测试名。每次都需要新目录。不要复制任何现实账号、口令、数据库或世界。

### 工具包与离线邮件

`essentials-play` 用两名非 OP 测试玩家，核对初次加入时的工具、无权限领取、授权领取、冷却和重启后的真实物品数量。测试还从服务端读取 `playerGameType` 与 `abilities.walkSpeed`，并用第二名玩家检查禁言和解除禁言时的实际消息投递。

收件人离线后，发件人用 `/mail send` 发送一封邮件。首次停服后，脚本确认收件人的 `userdata` 中存在插件自行保存的新版邮件，并只给另一名测试玩家写入一条旧格式文本。重启后两人分别执行 `/mail read`。再次停服后，脚本确认旧文本已迁移，并验证收件人用 `/mail clear` 删除的邮件没有重新出现。

### 简体中文附加检查

按 [简体中文设置](COMMON.md#启用简体中文) 另建八插件测试服。为排除系统语言影响，测试 JVM 保留 `-Duser.language=en`。在插件自行取得简体中文语言文件后，将 CMILib 的 `LanguageDownload` 设为 `false`，使用已有文件。首次加入的非 OP 测试玩家先确认 `/list` 受限，随后注册并检查中文注册和登录提示。授予 `essentials.ping`，检查 `/essentials:ping` 的回复。执行 `/logout` 后，同一命令应再次被拦截。使用 `/l` 登录并再次检查回复。

控制台执行 `cmil help` 和 `cmil reload`，分别检查中文子命令说明与重载回执。正常保存并重启，改用已注册账号登录，重复普通指令、登出与重新登录测试。此项使用 CMILib 动态下载的语言文件，单独记录，不纳入固定摘要或主矩阵。

### 翻译刷新中断和恢复

用 LuckPerms Bukkit 5.5.103 原件，保留 `auto-install-translations` 默认值。删除测试数据前先备份，优先使用新建目录。等服务端就绪且 `plugins/LuckPerms/translations/repository/` 中出现 `.soil-translations-*.part`，执行 `save-all flush`，收到确认后执行 `stop`。检查进程退出、旧缓存和时间戳，并确认没有遗留的临时文件。重新启动同一份存档，等自动更新完成，核对语言文件和状态文件，再启动一次确认缓存命中。可用 `-Dsoil.plugins.disableLuckPermsTranslationsAdapter=true` 做上游行为对照。该选项只停用适配，不关闭翻译。

### 关服时的版本查询

EssentialsX 的[版本检查](https://github.com/EssentialsX/Essentials/blob/2.21.2/Essentials/src/main/java/com/earth2me/essentials/updatecheck/UpdateChecker.java)会等待另一个异步任务返回。如果服务端在这个任务执行前关闭，调度器会撤销排队任务。原来的等待不会响应中断，导致工作池退出超时。两个锁定版本现在保留上游查询、结果与异常，在工作池关闭时允许中断等待。

`LifecycleTest` 让一个永远没有返回值的请求占用真实调度器，检查停用与关闭后没有残留工作线程、伪造结果或超时日志。另测正常结果和失败原因。常用插件及基础回归都将异步任务关服超时列为失败条件。

复测快速关服时，另解压一份新空服，按 [COMMON.md](COMMON.md) 安装 `--common`。保留正版验证和插件默认配置。可给该副本临时添加 `-Dluckperms.auto-install-translations=false`，单独排除首次翻译下载的影响。启动后在确认八插件启用并出现版本查询提示时执行 `stop`，检查插件工作池、世界保存和进程正常退出，复核 `plugins/Essentials/config.yml` 中 `update-check` 仍为 `true`。移除 JVM 参数，再用默认设置复测。

### 同时注册的修复

旧构建中，4 个新账号同时发送注册命令时，连续两次出现 3 个成功、1 个超时。失败账号不同，控制台都出现 `InjectorException` 和重复创建 `PasswordRegisterExecutor` 的记录。AuthMe 在[异步注册流程](https://github.com/AuthMe/AuthMeReloaded/blob/5.7.0/src/main/java/fr/xephi/authme/process/register/AsyncRegister.java)首次取用注册服务时发生竞争。

在已锁定的两个构件中，桥接层在 AuthMe 启用后、开放玩家登录前，由服务器线程通过插件自己的依赖注入器一次性取得四个注册服务。实际认证、账号写入和异步任务仍由 AuthMe 执行，测试不重新发送失败的注册指令，也不把同批账号的注册串行化。此适配依赖两个已核对版本的内部字段，升级 AuthMe 之前需重新验证。

### Paper 区块与传送回归

完整实服复测在同一个 `bridge` 目录依次执行 `first` 与 `returning`。首次会在未加载的新区块写入绿宝石方块。重启后调用 `getChunkAtAsync` 并关闭生成，检查相同坐标、相同方块。两次均验证未知坐标返回空、共享请求取消隔离、事件重定向仅触发一次和取消传送。关服后再核对实际区块文件。普通区块和传送票据均需释放。请检查各测试副本中的读盘、失败与超时计数。只有汇总新一轮完整记录时才会更新 `common-results.json`。

### 完整实服复测

```powershell
node plugin-bridge/test/common-suite.mjs --prepare .work/compat-015 $forge
# 所有副本仍为 eula=false。自行阅读并同意 EULA 后，分别确认后再运行
node plugin-bridge/test/common-suite.mjs --run .work/compat-015
# 结果保留在各副本的 test-results/ 目录中
```

准备阶段会建立 27 个独立副本并占用数 GiB。首次运行需要可访问上游公开文件。可在 `$forge` 后提供已校验的完整缓存，包含插件和 AuthMe 对应私有依赖。基础桥接库由构建阶段下载到 `plugin-bridge/downloads/`。缓存完整时还可执行 `node plugin-bridge/test/installer.mjs --authme`，离线检查两个版本的认证依赖、两个安装预设、重复安装、混装冲突和原件保护。

`node plugin-bridge/test/common-report.mjs --inspect .work/compat-015` 还会与仓内的已发布摘要逐项比较，要求版本和构建匹配。现有 0.1.4 摘要不能用来验收 0.1.5。复查本地测试时先查看每个脚本的退出状态和各副本的 `test-results/`。仅在完整复测并审核后，维护者才在独立副本用 `--record` 更新摘要，再用 `node tools/PluginReport.mjs --write` 生成报告，最后复核两者。两条写入命令都会覆盖对应文件。

测试服务端只在回环地址临时使用离线协议。两轮之间沿用同一存档和数据库。测试 Java 进程临时传入 `-Dluckperms.auto-install-translations=false`，避免为每个新副本重复请求整套翻译包。此参数不写入交付包。AuthMe 测试副本关闭地理位置查询，多客户端副本只为本地同地址的测试账号调整注册数量。CMILib 测试副本采用英文并关闭自动语言下载与更新。常用插件组保留并按完整文本逐次核对 EssentialsX 对混合平台的警告，额外异常仍会失败。旧 `extras` 控制组保留严格的非零退出，并检查只有该已知警告、游戏正常关闭且命令与别名检查通过。

`common-24` 使用 4 个 JVM 可见处理器、最高 1850 MiB 堆、超平坦世界、视距与模拟距离 4。每批 4 个协议客户端，先完成 24 个账号的登录，再用 12 对独立账号转账。每轮各有六次采样，每次间隔至少 105 个游戏 tick，记录最近 100 和 1200 tick 窗口。长窗口含登录阶段且可能相互重叠。每个客户端在每个采样周期移动一次、接收一次广播、查询一次余额并执行两次 `/essentials:ping`。响应耗时从客户端发出指令到收到对应消息，认证时间不含建连和分批等待。匿名结果中的耗时按数值排序，p95 取第 `ceil(0.95 × 样本数)` 项。测试没有模拟持续区块生成、大型机器、生产存档或真实网络抖动。

## 实服测试

```powershell
node plugin-bridge/test/prepare.mjs $forge .work/soil-regional regional
```

准备脚本会调用主项目的安装校验、创建新的回环地址测试服、安装桥接层和对应测试材料，并保留 `eula=false`。只有阅读并同意 [Minecraft EULA](https://aka.ms/MinecraftEULA) 后，才在准备运行的这份测试副本内确认。不要复制正式服的配置、用户或存档。不要把测试材料放入对外开放的服务器。

```powershell
node plugin-bridge/test/integration.mjs .work/soil-regional regional first
```

每次使用不同的运行名。测试脚本要求隔离标记和回环地址，临时使用随机端口、离线测试身份和合成世界。测试退出时恢复原来的 `server.properties`、存档权限配置、映射和 OP 列表。世界、玩家数据和插件数据保留以验证重启和再次登录。运行被操作系统强行终止时应废弃这份测试副本。测试结果在隔离目录的 `test-results/`，不要原样公开服务端日志和玩家信息。

| 准备组合 | 运行模式 | 重点 |
| --- | --- | --- |
| `default` | `default` | Forge 原有默认权限处理器 |
| `bridge` | `bridge` | `soilplugins:bridge`、声明节点、显式授权、撤权、映射、定向聊天与重连、区块和传送 |
| `external` | `external` | 额外 Forge 模组提供的独立测试处理器，验证原选择得到保留 |
| `regional` | `regional` | 一次请求触发两条独立区域时钟，记录并发、主线程进刻与结果返回。最少两条区域工作线程 |
| `common` | `common` | Vault、PlaceholderAPI、Player 扩展和进退服插件。换运行名再测一次以验证回访 |
| `luckperms` | `luckperms` | 以上插件加 LuckPerms，核对原名和别名的双向允许与拒绝 |
| `forgeperms` | `forgeperms` | 使用 Forge 版 LuckPerms 5.4.102 和它的权限处理器，Vault 选择 SuperPerms，不装 Bukkit 版 LuckPerms |
| `guard` | `luckperms` | 以上插件加 Clumps、FerriteCore、Jade 和 ModernFix |
| `worldedit` | `worldedit` | 加载指定 WorldEdit 适配器，修改、撤销、检查 NBT 和掉落物 |
| `extras` | `extras` | 额外加入 EssentialsX 2.20.1。严格检查保留平台警告，当前应以非零状态退出 |
| `mixed` | `test/mixed.mjs` | 需模组客户端的服务端组合。仅测试两轮独立启动、存档和重启，不模拟客户端登录 |

例如使用 8 个真实模组和 5 个常用插件验证存档。准备后同样要在该副本内确认 EULA。

```powershell
node plugin-bridge/test/prepare.mjs $forge .work/soil-mixed mixed
node plugin-bridge/test/mixed.mjs .work/soil-mixed first
```

选择第三方插件组合时，准备脚本只获取 [固定清单](test/plugins.json) 中该组合所需的文件。`type` 为 `forge` 的测试依赖放入 `mods/`，Player 扩展放在 PlaceholderAPI 扩展目录。默认使用 curl 通过 HTTPS 下载，也可将现成插件缓存目录作为 `prepare.mjs` 第四个参数传入，文件名与摘要须完全一致。模组由主项目的 [prepare.mjs](../test/integration/prepare.mjs) 管理。脚本不下载服务端游戏本体，也不将测试插件打入安装器。

### 权限组和重启

以下示例使用 **Forge 版 LuckPerms**。先按前面的步骤准备目录并只在测试副本确认 EULA。两轮必须使用同一测试目录和不同的运行名。也可以将 `forgeperms` 都换成 `luckperms`，并选择另一个独立目录，以验证 Bukkit 版。不要将两个版本装在同一目录。

```powershell
node plugin-bridge/test/prepare.mjs $forge .work/soil-lp-forge forgeperms
# 阅读 EULA 并在这份测试服确认后再运行
node plugin-bridge/test/integration.mjs .work/soil-lp-forge forgeperms store group-store
node plugin-bridge/test/integration.mjs .work/soil-lp-forge forgeperms restore group-restore
```

第一轮建立仅供验证的权限组，让非 OP 玩家继承测试插件命令的允许和原生节点的拒绝，测试个人拒绝及撤销。第二轮在任何授权操作之前核对上次保留的状态，再移除权限组并验证恢复默认值。如果第一轮中断，请重建这套一次性副本。

### 不装测试插件的组合验收

仅安装 [SoilWhere](examples/where/README.md)、[SoilPlaceholders](examples/placeholders/README.md)、[SoilQuietStop](examples/quietstop/README.md)、PlaceholderAPI 以及一种 LuckPerms。没有专用的验证模组或测试插件。两份测试服分别确认 EULA，使用独立目录，不能复用先前的世界或权限数据。

```powershell
node plugin-bridge/test/prepare.mjs $forge .work/samples-f forgeperms-bundle
node plugin-bridge/test/prepare.mjs $forge .work/samples-b luckperms-bundle
# 服主在两份隔离副本确认 EULA 后分别运行
node plugin-bridge/test/bundle.mjs .work/samples-f forgeperms
node plugin-bridge/test/bundle.mjs .work/samples-b luckperms
# 两组结果分别保存在各自的 test-results/examples.json
```

每个进程使用一个非 OP 协议客户端，检查 `/soilwhere`、占位符、原生节点与别名的权限诊断。三个阶段依次为初始允许、个人明确拒绝、撤销个人拒绝。检查玩家不能触发关服，在玩家退出并保存后从控制台启动一次空服等待。每次成功后只在本地 `test-results/examples.json` 写入摘要。`bundle.mjs --check` 读取仓内摘要，不会检查这两个本地目录。参见[分版本复核测试记录](#分版本复核测试记录)。

### 权限占位符

```powershell
node plugin-bridge/test/prepare.mjs $forge .work/soil-display-f forgeperms-display
node plugin-bridge/test/prepare.mjs $forge .work/soil-display-b luckperms-display
# 分别确认两台隔离服的 EULA，再依次运行
node plugin-bridge/test/integration.mjs .work/soil-display-f forgeperms fstore group-store
node plugin-bridge/test/integration.mjs .work/soil-display-f forgeperms fread group-restore
node plugin-bridge/test/integration.mjs .work/soil-display-b luckperms bstore group-store
node plugin-bridge/test/integration.mjs .work/soil-display-b luckperms bread group-restore
node plugin-bridge/test/concurrent-proof.mjs --display .work/soil-display-f/test-results/plugin-fstore.json .work/soil-display-f/test-results/plugin-fread.json .work/soil-display-b/test-results/plugin-bstore.json .work/soil-display-b/test-results/plugin-bread.json
```

这两套组合会额外安装 [SoilPlaceholders](examples/placeholders/README.md) 并配置 4 个显示名。每个阶段通过 `papi parse` 同时读插件命令权限、映射别名、原生节点、无效映射和未列出的占位符。停服时还要求确认扩展已注销。主流程会保留存档和组数据供下一次启动核实，重复测试须创建新目录。

### 24 客户端权限隔离与双向请求

下面准备 2 份新测试服，分别只安装一个版本的 LuckPerms。`-where` 组合额外安装 [SoilWhere 示例](examples/where/README.md)。它的命令会等待一次跨端请求，模组在处理时反向确认玩家本次请求仍有效，检查权限，然后返回坐标或拒绝。执行测试前按本页开头构建全部文件并安装客户端依赖。

```powershell
node plugin-bridge/test/prepare.mjs $forge .work/soil-where-f forgeperms-where
node plugin-bridge/test/prepare.mjs $forge .work/soil-where-b luckperms-where
# 阅读并同意 EULA 后，在这两个独立的测试目录中分别确认
node plugin-bridge/test/concurrent.mjs .work/soil-where-f forgeperms forge24 24 6
node plugin-bridge/test/concurrent.mjs .work/soil-where-b luckperms bukkit24 24 6
```

参数为测试服目录、权限模式、新运行名、同时在线数和采样窗口数。常规人数须为 2 至 24 之间的偶数，窗口数为 0 至 12。`--walk`、`--farm` 和 `--farm-stop` 支持最多 40 人且窗口数至少为 1。进程只接受带一次性标记、仅回环监听、未留 OP 的测试服。脚本会暂时切换离线身份，修改本轮存档和权限映射，使用后按字节恢复根配置与映射。运行中断后弃用该目录。两个模式须分别运行，避免竞争同一批资源。

- 每批最多 6 个客户端。24 人分布在 6 个相距 320 格的地点，每人站在不同的方块上。核对插件附件、原生节点、别名、个人拒绝和撤销，检查玩家退出重连之后的状态。
- 每轮测量发出 3 批权限或坐标命令、1 批异步聊天查权、1 批在线人数查询。至少间隔 105 刻读取一次 `regionforge health`，只取最近 100 刻作为该次短窗口。总经历刻数、实际取样刻数和包含进入阶段的长窗口分开计算。
- 退出后检查玩家人数、通道积压、保存标记和安装 JAR 摘要。命令回复按玩家逐个核对。异步聊天查权只统计每批的结果总数和允许数。原始日志和插件用户库留在一次性测试目录，不随报告发布。
- 如要排查启动和进服阶段，使用不同运行名并加 `24 0 --phases`。此模式在进服、传送、授权、重连和保存后采样，要求 1,200 刻累计窗口尚未滚动。读取点本身会加入额外控制台操作，不能混作稳定阶段的样本。

两台主机的 24 人、40 人、分阶段、集中重连和额外关服记录均可离线复核。第二条命令用新生成的两份原始摘要重新核验并输出可公开的字段，不包含玩家名或路径。实际耗时随环境变化。

```powershell
node plugin-bridge/test/concurrent-proof.mjs
node plugin-bridge/test/concurrent-proof.mjs .work/soil-where-f/test-results/soil-load-forge24/summary.json .work/soil-where-b/test-results/soil-load-bukkit24/summary.json
```

### 40 人移动和农场

仍用 `forgeperms-where` 和 `luckperms-where` 两种组合。为了比较工作负载，给每条命令准备独立空目录，先核对权限版本和存档为空，再在这一份测试目录确认 EULA。下面示例中的 `walk-f` 和 `farm-f` 都用 `forgeperms-where`，`walk-b` 和 `farm-b` 都用 `luckperms-where`。

```powershell
node plugin-bridge/test/concurrent.mjs .work/walk-f forgeperms walkf 40 12 --walk
node plugin-bridge/test/concurrent.mjs .work/walk-b luckperms walkb 40 12 --walk
node plugin-bridge/test/concurrent.mjs .work/farm-f forgeperms farmf 40 12 --farm
node plugin-bridge/test/concurrent.mjs .work/farm-b luckperms farmb 40 12 --farm
node plugin-bridge/test/concurrent-proof.mjs --walk .work/walk-f/test-results/soil-load-walkf/summary.json .work/walk-b/test-results/soil-load-walkb/summary.json
node plugin-bridge/test/concurrent-proof.mjs --farm .work/farm-f/test-results/soil-load-farmf/summary.json .work/farm-b/test-results/soil-load-farmb/summary.json
```

每组 40 人先分批进服，经过 20 人退出重连，再进行 12 轮移动、命令和权限查询。40 人同时在线，共 60 次连接。每轮分两段移动 16 格，发送 40 个位置包，每包相距 0.4 格，间隔至少 100 毫秒。每轮结束后，要求模组回传每个人的准确方块坐标。每个玩家往返 192 格，合计 19,200 个移动包、480 次跨区块位置确认。测试范围局限在已加载的 10 处地点。移动期间的额外传送、任何移动过快或异常移动警告均令测试失败。

集中传送时，客户端收到每个传送请求后先确认其序号。等所有客户端到齐，再用游戏时间确认服务端已前进至少两刻，最后发送静止坐标。只依赖固定毫秒延迟时，多处新区块可能还在同一刻内加载，客户端可能过早回报远处坐标。脚本保留原版检查，不调整移动速度限制。

`--farm` 额外开放动物实体，仍关闭自然刷新。每处建一圈围栏，放 24 头带 AI 的牛，另设 4 组输入箱、向下漏斗和输出箱。每个输入箱开局放 320 个铁锭。采样前后用服务端命令统计牛，结束时先用红石锁定漏斗再核对三处物品总数。每个输出箱必须实际收到物品，每条线路都要守恒。命令见 [farm.mjs](test/farm.mjs)。用 `node plugin-bridge/test/farm-test.mjs` 离线回放两种合法输出及 12 种异常结果，覆盖少物品、多物品、品种变化、错误坐标、漏斗未锁定和数量缺失。

在完整源码中执行 `node tools/PlayerReport.mjs --check`，可核对[玩家负载图表](../docs/PLAYERS.html)与测试汇总是否一致。生成新图表使用 `--write`。图表把 Windows 与 Linux 的记录分开，不会从单次读数推算服务器容量。

### 普通关服与空服等待

E5 首次 Forge 版农场测试中，玩家已经退出，世界保存成功，LuckPerms 在普通关服时仍报告工作线程超时。严格检查日志，即使 JVM 返回 0 也应判为失败。此后常规并发脚本在保存后继续运行至少 60 刻和 3 秒，再查在线人数和通信积压，最后请求普通关服。该等待不计入性能采样。

[SoilQuietStop](examples/quietstop/README.md) 是独立选装的控制台插件。先用单人回归验证玩家拒绝、非空服拒绝、重复启动、主动撤销和新登录取消。另建两份带 SoilWhere 的独立测试服，复测 40 人退出。`--farm-stop` 仅依靠插件等待和派发一次普通关服，脚本不会事先再等 3 秒。成功必须同时满足全部农场核对、关闭计时、服务端正常退出和错误日志检查。

```powershell
node plugin-bridge/test/prepare.mjs $forge .work/quiet forgeperms-stop
node plugin-bridge/test/prepare.mjs $forge .work/quiet-f forgeperms-farm-stop
node plugin-bridge/test/prepare.mjs $forge .work/quiet-b luckperms-farm-stop
# 分别确认三份隔离服的 EULA，再逐个运行
node plugin-bridge/test/integration.mjs .work/quiet forgeperms stop1 normal
node plugin-bridge/test/concurrent-proof.mjs --quiet .work/quiet/test-results/plugin-stop1.json
node plugin-bridge/test/concurrent.mjs .work/quiet-f forgeperms stopf 40 12 --farm-stop
node plugin-bridge/test/concurrent.mjs .work/quiet-b luckperms stopb 40 12 --farm-stop
node plugin-bridge/test/concurrent-proof.mjs --farm-stop .work/quiet-f/test-results/soil-load-stopf/summary.json .work/quiet-b/test-results/soil-load-stopb/summary.json
```
### 集中重连和拒绝登录

`--burst=N` 让每轮所有客户端一起发起连接。N 的范围是 0 至 16，表示每刻最多完成的附加等待任务数。脚本会暂时改写并恢复 `config/regionforge.properties`。它会先登录 24 人，再让 12 人重连，然后进行 4 轮 24 人完整重连。检查每次登录、退出、权限变化和坐标回复是否对应同一次会话。每次启动均使用新存档名，保留原始结果供本地核查。额外的计时命令会引入负载。

```powershell
node plugin-bridge/test/concurrent.mjs .work/soil-where-f forgeperms f0a 24 0 --burst=0
node plugin-bridge/test/concurrent.mjs .work/soil-where-f forgeperms f1a 24 0 --burst=1
node plugin-bridge/test/concurrent-proof.mjs --burst .work/soil-where-f/test-results/soil-load-f0a/summary.json
node plugin-bridge/test/integration.mjs .work/soil-bridge bridge reject1 paced-denial
node plugin-bridge/test/concurrent-proof.mjs --denial .work/soil-bridge/test-results/plugin-reject1.json
```

完整对照按 Forge 版 0、1、1、0 和 Bukkit 版 1、0、0、1 的顺序依次运行。换用 Bukkit 版时使用 `.work/soil-where-b luckperms`。每轮换一个名称。脚本中的 `readyMs` 从本批发起连接开始，直到全部客户端收到位置、区块、进服消息及预期的权限检查结果。跨批等待、传送和保存单列，不能把 `readyMs` 当作单刻耗时。

最后一条命令用单独准备的 `bridge` 测试服，对一个允许进入的账号和一个由插件在登录前拒绝的账号启用分批。要求客户端收到指定拒绝原因，拒绝的账号从未进入游戏，且两个任务最终均离开队列。一个等待任务完成并不表示已经通过权限检查。

### 拒绝错误的映射

单独准备 `bridge` 组合，确认 EULA 后停服运行下列测试。脚本会在临时配置下故意触发 6 次启动失败，测试目录中会留下相应的失败日志。不接受任何对外地址。此时 Minecraft 可能先输出 `Done`，而 Forge 还没完成权限初始化。断言必须看到对应错误和关闭记录，同时不允许出现插件就绪、服务端已启动的测试标记或玩家进入记录。

```powershell
node plugin-bridge/test/mappings.mjs .work/soil-bridge rejected1
```

## 结果判读

检查进程退出码、`reason`、`errors`、`bad` 和正常保存标记。即使游戏正常退出，未通过的测试断言或第三方插件报错也会令联测失败。用例中的里程碑数量包含等待条件和显式记录的断言，不等同于 API 覆盖率。`regional` 中的同步点仅用于观测工作线程重叠，不代表真实负载性能。`guard` 和 `mixed` 均保持第三方模组审查限制。

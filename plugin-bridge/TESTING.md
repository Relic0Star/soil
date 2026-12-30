# Soil 0.5.9 与兼容层 0.1.5 复测

> 本页说明如何从空 Forge 服复测兼容层。离线断言、实服验证和客户端负载分别记录，实测数据见[验证说明](VALIDATION.md)。[公开空服包](https://github.com/Relic0Star/soil/releases/download/v0.5.9/Soil-1.20.1-0.5.9-server.zip)不含第三方插件。CMILib 用例只测公开库，CMI 本体尚未实测。

请在完整仓库根目录执行。使用 64 位 JDK 17、Node.js 22 或更高版本和 npm。首次获取依赖需要 HTTPS 连接。将环境变量 `SOIL_FORGE` 指向全新的 Forge 1.20.1-47.4.32 专用服目录。下例使用 PowerShell，Linux 可用 `sh plugin-bridge/build.sh "$SOIL_FORGE"` 构建兼容层。

## 早期开发构建 O 的定向记录

在仓库根目录执行 `node plugin-bridge/test/common-report.mjs --check-snapshot` 可离线复核[开发构建 O 的匿名摘要](../docs/results/v0.5.9-o-plugins.json)。该检查只涵盖 `bridge` 和 `full-utility` 的首次启动及重启，校验测试文件摘要、聊天接收者、区块请求计数和混装检查项。完整插件回归另行执行。

## 构建及快速检查

```powershell
$forge = (Resolve-Path -LiteralPath $env:SOIL_FORGE).Path
java tools/Build.java - setup
java tools/Build.java $forge build
.\plugin-bridge\build.ps1 -Forge $forge
node plugin-bridge/test/installer.mjs
npm ci --prefix test/integration --ignore-scripts
```

只生成安装器时可以直接构建桥接模块。若存在 `build/regionforge-1.20.1-0.5.9-dev.jar`，构建时会额外生成区域往返测试模组。`-Target fixtures` 只编译插件材料，`-Target test` 再执行 JVM 测试，默认 `build` 还生成重映射后的运行文件和安装器。每次完整构建都要检查退出码与日志末尾的安装器摘要。构建缓存目录为 `plugin-bridge/downloads/`，输出位于 `plugin-bridge/build/`。

已发布的兼容层 0.1.5 有 631 项离线 Java 检查。本地实验分支的八组检查共 **792 项**。可用 `.\plugin-bridge\build.ps1 -Forge $forge -Target test` 复跑这些检查和示例测试。首次构建需先准备依赖。

- `BridgeTest`（180 项）使用真实 Bukkit、Spigot 和 Paper API 类，检查插件回滚、同名命令与别名恢复、聊天、标签、物品槽位、方块状态、关窗时的玩家会话和离线或重连后的延迟命令刷新。额外核对单箱与双箱视图、槽位映射、按 `countSlots()` 遍历、递归关闭、旧视图和跨线程访问。Forge 侧的真实能力与存档另用实服核对。
- `ScheduleTest`（48 项）检查服务端线程、任务顺序、取消、玩家重新登录、异步回调、停用期间的拒绝和执行器失效。停服状态机覆盖双重时间门槛、撤销、超时、计数回绕和最后一次队列检查。取消已经开始的同步任务不能中断服务端线程。
- `LifecycleTest`（108 项）检查分阶段依赖排序、循环依赖隔离、私有库、构造器和 Paper bootstrap 失败清理、停用回调中的重新启用请求，更新查询占满工作池时其他插件的调度，以及 CMILib 物品语言文件的下载失败处理。
- `InterconnectTest`（97 项）检查通信、超时、撤权与端点失效。覆盖回调内注销并重新注册同一通道、停用期间的权限查询、类加载器上下文恢复、停服前拒绝新请求以及取消后恢复收发。
- `TranslationTest`（45 项）在本机模拟就绪前排队、停止时取消、重新启用、写入失败、完整更新和旧缓存保护。它不连接上游，也不依赖第三方插件。
- `EventRegistrationTest`（39 项）检查监听器注册与注销、继承、共享事件列表、错误参数、缺少可选事件类及注册中途失败后的回滚。
- `InteractionTest`（191 项）检查手、方块面、命中点、取消与单项拒绝、模组点击规则、重入、方块集合键、跨世界位置拒绝及停用后的行为。
- `ChunkRequestsTest`（84 项）模拟共享请求、取消、超时、存储读取失败和迟到回调，检查容量与票据回收。

另有两组示例测试通过，安装器单独检查。上述 792 项不包含真实 Minecraft 服务端、第三方权限插件热重载或多人负载。

- `RulesTest`（36 项）验证 SoilPlaceholders 的配置边界、按玩家隔离的实时查询、失效清理与异步拒绝。兼容层测试和构建需要锁定的 PlaceholderAPI 2.11.6，只在编译示例时添加到类路径。
- `QuietPeriodTest`（189 项）验证 SoilQuietStop 的两个等待条件、撤销、重复操作和停用清理。
- `test/installer.mjs` 在构建目录内创建临时安装布局，验证运行库、幂等安装、冲突处理与原文件保留。

## 发行空服验证

完整构建核心与兼容层后，`node plugin-bridge/test/server-setup.mjs $forge` 在新建目录运行离线验证。需准备完整测试缓存，包括支持的 AuthMe 原件和私有运行库。测试涵盖 EULA 拒绝、缺失依赖、重复安装、用户文件保护、待启用与已启用状态、缺少认证插件时拒绝启动，以及校验失败时保留原文件。测试不会启动游戏。单一 ZIP 的打包命令见[发布流程](../docs/DEVELOPMENT.md)。

另用新解压的包进行联网安装。未同意 EULA 时直接运行启动脚本应退出，不能创建世界。先运行 `--install` 和 `--verify`，`plugins/` 必须为空，`mods/` 只有核心。自行阅读并同意 EULA 后，仅在隔离的测试副本启动，保存关服并重启。检查 `regionforge status` 中的维度保护和区域线程。再手动提供原件，在另一轮启服前校验 16 个运行库和对应认证依赖，确认启动器不会添加第三方插件。

## 聊天收件人与重连

运行 `node plugin-bridge/test/viewer-proof-test.mjs` 可离线检查[投递记录的判定规则](test/viewer-proof.mjs)。它使用模拟记录，不会连接 Minecraft。

实服 `bridge` 用例要求 SoilInterop 仅通过中间的 SoilSpigot 加载 SoilWelcome 的类型。点击检查从真实客户端发包，验证挖掘、放置、回调换手和替换方块的最终状态。测试还会检查模组物品和方块的拒绝规则、Forge 已拒绝的操作不能被插件重新放行，以及旁观者尝试打开两个箱子时的实际窗口包。用 `node plugin-bridge/test/interaction-proof-test.mjs` 可检查异常记录能否被识别。

聊天用例先让发送者单独在线，分别清空并重建 Bukkit 收件人集合、显式筛选但保留所有玩家，检查控制台未收到副本。再加入旁观者，核对公开与定向消息、逐人渲染、取消和异常恢复。暂停一次定向渲染，让旁观者离开再以同一 UUID 重连，核对旧玩家的权限已失效、新连接未收到旧消息，随后公开消息只到达一次。还要核对超长内容和多余的系统消息副本。EssentialsXChat 的昵称、颜色和前缀另用 `essentials-chat` 等组合复测。

## 方块和物品回归

本地实验分支的 `bridge` 用例在第一次启动时用插件改写纸的显示名与模型，检查 `HideFlags` 的短整数类型、显式零值和空描述列表。脚本将修改后的物品复制到 29 号槽，停服后读取玩家存档，并在第二次登录后、清空背包前再次核对标签类型。

两轮分别核对两条原生关窗路径。旁观者先被拒绝打开指定单箱，再打开允许的单箱。插件调用 `closeInventory()`，客户端仅收到一次匹配窗口编号的关闭包，监听器在命令返回前完成。随后客户端打开并主动关闭另一个双箱，核对两端物品、标题优先级和两半中心位置。两次回调内部再次调用关窗，日志必须依次出现且仅出现一次 `WITNESS native chest close 27` 和 `WITNESS native chest close 54`。原有发布摘要的检查点计数保持不变，新增证据见本次运行产生的 `savedPaper`、`clickWindows` 和服务端日志。

先运行 `node plugin-bridge/test/registry-proof-test.mjs`。这项 Node.js 离线检查使用模拟记录，要求判定脚本能拒绝缺失或乱序的步骤、错误的能力值、槽位或数量，以及被改成字符串或空值的非有限数值。实服回归另用两个新目录。

```powershell
node plugin-bridge/test/prepare.mjs $forge .work/soil-bridge bridge
node plugin-bridge/test/prepare.mjs $forge .work/soil-worldedit worldedit
# 阅读并同意 Minecraft EULA 后，在两个隔离副本内分别确认
node plugin-bridge/test/integration.mjs .work/soil-bridge bridge first
node plugin-bridge/test/integration.mjs .work/soil-bridge bridge returning
node plugin-bridge/test/integration.mjs .work/soil-worldedit worldedit first
```

- `bridge` 首启把测试标签从石头改成泥土并重载数据包，重启后反向操作。核对旧 `Tag` 引用、新查询和枚举能看到新成员，先前取得的集合保持不变。模组方块保留完整注册名，不能冒充原版材料。
- 对照 Forge 侧和停服后的玩家二进制 NBT，核对 6 号槽羽毛的 `NaN` 与负无穷、7 号槽砖块的能力值 913、8 号槽齿轮的数量和自定义数据。重启后先验证原值，再继续操作。另查原生方块原样写回、普通箱子替换、带齿轮箱子改朝向及拒绝清空、附加能力物品的保护。未开启的战利品容器允许原地改朝向，拒绝替换。核对 `LootTable` 和种子仍在，未提前生成 `Items`。
- 用带测试能力的原版花岗岩放置方块。测试监听器若收到该位置的 `BlockPlaceEvent` 就会取消并报错。预期由 Forge 完成放置，Bukkit 不触发该事件。**不能把此项当作领地或登录保护生效的证据。**
- `worldedit` 单独检查原版箱子替换与撤销，要求朝西、名称、7 颗钻石均恢复且无额外掉落。混合选区中，相邻空气应改为玻璃，含 8 个 `soilcheck:gear` 的朝北箱子应拒绝替换，槽位和自定义数据保持原样。核对日志中的 `SOIL_CHEST_UNDO` 与 `SOIL_EDIT_MIXED_KEPT`，停服后逐格解码整个选区。朝北箱子的 4 号槽必须保留 8 个齿轮及原标签，中间一格必须为玻璃，朝上的桶须保留战利品表和种子，且没有生成 `Items`。一次选区编辑可能只成功一部分。

## 分版本复核测试记录

- 复核 0.1.4 的[匿名实服记录](https://github.com/Relic0Star/soil/blob/v0.5.8/plugin-bridge/common-results.json)时，请在 [Soil v0.5.8](https://github.com/Relic0Star/soil/tree/v0.5.8) 源码目录执行 `node plugin-bridge/test/common-report.mjs --check`，再用 `node tools/PluginReport.mjs --check` 复算[离线报告](https://github.com/Relic0Star/soil/blob/v0.5.8/docs/PLUGINS.html)。`common-report.mjs --check --build` 还要求本地具有对应版本的构建产物。
- 复核 [Soil v0.5.7 的 0.1.1 示例记录](https://github.com/Relic0Star/soil/blob/v0.5.7/plugin-bridge/test-results.json)时，可在当前源码目录执行 `node plugin-bridge/test/bundle.mjs --check --historical`。

0.1.5 的 `common-report.mjs --check`、`bundle.mjs --check` 和 `PluginReport.mjs --check` 默认验证 0.1.5 的摘要。请使用同一版本、同一构建的实测记录。旧版本的通过数和响应时间不能沿用。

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

### 控制台安全停服与认证诊断（本地实验分支）

先按本页开头构建并准备锁定缓存。以下两个目录须为独立的新测试副本，运行前需在各自副本确认 Minecraft EULA。测试只监听回环地址，临时设置离线协议，结束时还原 `server.properties`。不要在正式存档上运行。

```powershell
node plugin-bridge/test/prepare.mjs $forge .work/safe-bridge bridge plugin-bridge/downloads
node plugin-bridge/test/prepare.mjs $forge .work/safe-forge forgeperms plugin-bridge/downloads
# 分别确认两个测试副本的 EULA 后再继续
node plugin-bridge/test/safe-stop.mjs .work/safe-bridge
node plugin-bridge/test/safe-stop.mjs .work/safe-forge forgeperms
node plugin-bridge/test/auth-diagnostics-test.mjs
```

`safe-stop.mjs` 的成功路径只使用内置 `soilsafestop`。脚本验证玩家、OP、`execute` 和插件控制台代发均被拒绝，覆盖有人时拒绝启动、重复启动、手动撤销、被拒绝的登录、未握手连接与正常进服。另一个测试让异步预登录监听器暂时等待，客户端先断开，确认服务端在监听器返回前仍拒绝启动停服。每次接受启动前都会修改测试规则，进入等待后立即从 `level.dat` 读取新值，不用额外的保存命令。最后一次要求等待至少 60 刻和 3 秒，原生停服只发生一次，进程正常退出。第二组还校验 Forge 版 LuckPerms 5.4.102 的文件哈希、权限处理器及玩家退出前的授权与撤权。结果写入各自的 `test-results/safe-stop.json`。这项功能测试不能证明所有第三方工作线程都会正常退出。

普通单人及双人认证测试失败时，`common.mjs` 只在认证阶段写入首次失败的 `test-results/auth-failure.json`。检查 `flow`、`stage`、`client`、`restart`、总耗时和阶段耗时，结合注册与登录成功提示是否出现、会话状态及消息、位置和槽位计数区分故障位置。诊断不包含口令、指令、聊天正文、玩家名称、地址或异常原文。文件已存在时不覆盖，其他写入错误仅尝试输出相同的脱敏字段。测试不会重试认证指令、延长超时或放宽通过条件。缓存可见性对照只能说明一种可能的执行顺序，不能单独确定真实超时的原因。

### 对照保存后立即停服和空服等待

`common.mjs` 默认在确认空服和保存成功后直接执行 `stop`。若要排查工作线程退出超时，用相同版本的模组和插件另建一份隔离服，在第二份使用 `--settle-before-stop`。这个选项只适用于上表的 12 组普通功能测试，拒绝与启动失败试验和多人负载组合使用。

```powershell
node plugin-bridge/test/prepare.mjs $forge .work/lp-direct full-forge
node plugin-bridge/test/prepare.mjs $forge .work/lp-settled full-forge
# 阅读并同意 EULA 后，分别在两份隔离服中确认。两次运行独立保留退出码和日志。
node plugin-bridge/test/common.mjs .work/lp-direct full-forge
$direct = $LASTEXITCODE
$direct | Set-Content -LiteralPath .work/lp-direct.exitcode
node plugin-bridge/test/common.mjs .work/lp-settled full-forge --settle-before-stop
$settled = $LASTEXITCODE
$settled | Set-Content -LiteralPath .work/lp-settled.exitcode
if ($direct -ne 0 -or $settled -ne 0) { throw "direct=$direct settled=$settled" }
```

对照组在首次启动和重启后都执行 `save-all flush`，等待游戏时间前进至少 60 刻且实际经过至少 3 秒，再检查 `list` 和 `soilplugins channels`。在线人数、待处理请求、延迟回复和排队字节数都必须为零。时钟不前进、查询超时或发现停服错误均判失败。测试失败时仍会尝试关闭隔离服。

对照成功时，`test-results/common.json` 另带 `settled` 数组，分别记录两轮的刻数、耗时及空服和队列检查。该记录不参与默认发行验收。直接停服失败时保留原始失败结果，不能用对照组的成功覆盖。此参数只影响测试进程，不改变服务端的关服命令，也不能保证第三方工作线程已全部退出。

### 工具包与离线邮件

`essentials-play` 用两名非 OP 测试玩家，核对初次加入时的工具、无权限领取、授权领取、冷却和重启后的真实物品数量。测试还从服务端读取 `playerGameType` 与 `abilities.walkSpeed`，并用第二名玩家检查禁言和解除禁言时的实际消息投递。

收件人离线后，发件人用 `/mail send` 发送一封邮件。首次停服后，脚本确认收件人的 `userdata` 中存在插件自行保存的新版邮件，并只给另一名测试玩家写入一条旧格式文本。重启后两人分别执行 `/mail read`。再次停服后，脚本确认旧文本已迁移，并验证收件人用 `/mail clear` 删除的邮件没有重新出现。

### 简体中文附加检查

按 [简体中文设置](COMMON.md#启用简体中文) 另建八插件测试服。为排除系统语言影响，测试 JVM 保留 `-Duser.language=en`。在插件自行取得简体中文语言文件后，将 CMILib 的 `LanguageDownload` 设为 `false`，使用已有文件。首次加入的非 OP 测试玩家先确认 `/list` 受限，随后注册并检查中文注册和登录提示。授予 `essentials.ping`，检查 `/essentials:ping` 的回复。执行 `/logout` 后，同一命令应再次被拦截。使用 `/l` 登录并再次检查回复。

控制台执行 `cmil help` 和 `cmil reload`，分别检查中文子命令说明与重载回执。正常保存并重启，改用已注册账号登录，重复普通指令、登出与重新登录测试。此项使用 CMILib 动态下载的语言文件，单独记录，不纳入固定摘要或主矩阵。

### CMILib 物品语言文件

在 1.5.9.6 和 1.6.1.6 的已锁定原件上，即使配置了 `LanguageDownload: false`，仍可能出现独立的物品翻译请求。适配器只处理上游的 `items_CN.yml`、`items_ES.yml`、`items_RU.yml` 三个固定地址。连接超时为 1 秒，单次读取超时为 1.5 秒，响应上限为 2 MiB。只有收到完整的非空 HTTP 200 响应后才把输入流交回下载器。请求缓慢时可能无法取得翻译，上述时间并非整次请求的总时限。

`LifecycleTest` 使用本地模拟连接复测超时、部分响应、中途断流、空内容、长度不符、已知和未知长度超限及正常返回。检查响应失败时已有文件未被截断，目录没有多余文件，其他地址仍使用原始流。实服分别运行 `cmilib`、`cmilib-1596` 和 `full-stack`，检查首启、重启及工作池退出。外网不可用时不得把下载错误当成翻译已安装。磁盘写入失败、上游提供的语义错误和无长度响应在正常结束前已缺少数据的情况无法由此检查保证。

### 翻译刷新中断和恢复

用 LuckPerms Bukkit 5.5.103 原件，保留 `auto-install-translations` 默认值。删除测试数据前先备份，优先使用新建目录。等服务端就绪且 `plugins/LuckPerms/translations/repository/` 中出现 `.soil-translations-*.part`，执行 `save-all flush`，收到确认后执行 `stop`。检查进程退出、旧缓存和时间戳，并确认没有遗留的临时文件。重新启动同一份存档，等自动更新完成，核对语言文件和状态文件，再启动一次确认缓存命中。可用 `-Dsoil.plugins.disableLuckPermsTranslationsAdapter=true` 做上游行为对照。该选项只停用适配，不关闭翻译。

### 关服时的版本查询

EssentialsX 的[版本检查](https://github.com/EssentialsX/Essentials/blob/2.21.2/Essentials/src/main/java/com/earth2me/essentials/updatecheck/UpdateChecker.java)会等待另一个异步任务返回。如果服务端在这个任务执行前关闭，调度器会撤销排队任务。原来的等待不会响应中断，导致工作池退出超时。两个锁定版本现在保留上游查询、结果与异常，在工作池关闭时允许中断等待。

`LifecycleTest` 让一个永远没有返回值的请求占用真实调度器，检查停用与关闭后没有残留工作线程、伪造结果或超时日志。另测正常结果和失败原因。常用插件及基础回归都将异步任务关服超时列为失败条件。

本地实验分支还模拟了更新等待与网络读取同时占满异步工作池的情形。只有在 Soil 插件工作线程执行已适配的等待时，调度器才将该池的核心线程数临时增加 1。重叠等待共享这一个额外名额，最后一次等待结束或失败时还原。测试要求另一个插件的任务在更新结果返回前完成，并检查重叠等待、结果、异常及容量恢复。它不依赖外网，也不能保证其他慢请求不会占满线程池。

复测快速关服时，在本地构建的 `--plugins` 开发包中按 [COMMON.md](COMMON.md) 安装 `--common`。保留正版验证和插件默认配置。可给该副本临时添加 `-Dluckperms.auto-install-translations=false`，单独排除首次翻译下载的影响。启动后在确认八插件启用并出现版本查询提示时执行 `stop`，检查插件工作池、世界保存和进程正常退出，复核 `plugins/Essentials/config.yml` 中 `update-check` 仍为 `true`。移除 JVM 参数，再用默认设置复测。

### 同时注册的修复

旧构建中，4 个新账号同时发送注册命令时，连续两次出现 3 个成功、1 个超时。失败账号不同，控制台都出现 `InjectorException` 和重复创建 `PasswordRegisterExecutor` 的记录。AuthMe 在[异步注册流程](https://github.com/AuthMe/AuthMeReloaded/blob/5.7.0/src/main/java/fr/xephi/authme/process/register/AsyncRegister.java)首次取用注册服务时发生竞争。

在已锁定的两个构件中，桥接层在 AuthMe 启用后、开放玩家登录前，由服务器线程通过插件自己的依赖注入器一次性取得四个注册服务。实际认证、账号写入和异步任务仍由 AuthMe 执行，测试不重新发送失败的注册指令，也不把同批账号的注册串行化。此适配依赖两个已核对版本的内部字段，升级 AuthMe 之前需重新验证。

### 注册后缓存可见性

本版另有一次首启超时。每批四个客户端同时注册，第三批有一名客户端在 30 秒后被 AuthMe 断开。停服后核对 SQLite 的记录总数和去重计数均为 12，超时账号已落盘。其余同批账号登录成功，没有出现前述依赖注入错误。使用原缓存设置的另一个独立副本和一次全新复测均通过，说明这次超时并非每次都能重现。

两个锁定版本会在写入后异步刷新缓存。先前读到的“无记录”在刷新完成前可能仍然可见。用以下命令对锁定的本地 JAR 做[内存对照](test/cache-visibility/CacheProof.java)，可以复现这一时间差。测试不运行服务端，不连接数据库，使用合成记录。先按上文准备两个版本的 AuthMe、Spigot API 和干净的 Forge 运行库。

```powershell
node plugin-bridge/test/cache-visibility/check.mjs $forge
```

每版取 12 条记录，暂停刷新时，直接读取全部可见，缓存读取均仍为空。放行刷新后两种读法均可见。这个实验验证了缓存行为，不能证明现场只有这一个因素，也不能用来估算正常运行时的失败概率。

`authme`、`authme-legacy` 和两个 `common-24` 场景使用[空服启动器的首次安装设置](COMMON.md#authme-首次注册)，即 SQLite 加 `DataSource.caching: false`。首启和重启都验证插件保留该值，并记录 `authme-sqlite-cache-off`。保留原注册批次、超时和认证检查，不重发失败指令。其他组合保留插件原有缓存设置，验证已有配置下的常用操作。离线启动器测试还确认校验模式不创建配置，安装模式不覆盖已有文件，也不重建已有数据目录中缺失的配置。

### Paper 区块与传送回归

完整实服复测在同一个 `bridge` 目录依次执行 `first` 与 `returning`。首次会在未加载的新区块写入绿宝石方块。重启后调用 `getChunkAtAsync` 并关闭生成，检查相同坐标、相同方块。两次均验证未知坐标返回空、共享请求取消隔离、事件重定向仅触发一次和取消传送。关服后再核对实际区块文件。普通区块和传送票据均需释放。请检查各测试副本中的读盘、失败与超时计数。只有汇总新一轮完整记录时才会更新 `common-results.json`。

### 完整插件实服复测

```powershell
node plugin-bridge/test/common-suite.mjs --prepare .work/compat-015 $forge
# 所有副本仍为 eula=false。自行阅读并同意 EULA 后，分别确认后再运行
node plugin-bridge/test/common-suite.mjs --run .work/compat-015
# 结果保留在各副本的 test-results/ 目录中
```

准备阶段会建立 27 个独立副本并占用数 GiB。首次运行需要可访问上游公开文件。可在 `$forge` 后提供已校验的完整缓存，包含插件和 AuthMe 对应私有依赖。基础桥接库由构建阶段下载到 `plugin-bridge/downloads/`。缓存完整时还可执行 `node plugin-bridge/test/installer.mjs --authme`，离线检查两个版本的认证依赖、两个安装预设、重复安装、混装冲突和原件保护。

先核对各脚本的退出状态、日志和每个副本的 `test-results/`。记录常用插件结果前，须按[核心复测流程](../docs/DEVELOPMENT.md)准备同一构建的 `docs/results/v0.5.9/index.json` 和完整的 147 个核心用例。只有整套复测完成且内容经审核后，维护者才在独立工作副本内按顺序运行以下命令。`--record` 会重写 `plugin-bridge/common-results.json`。

```powershell
node tools/Results.mjs --check
node plugin-bridge/test/common-report.mjs --record .work/compat-015
node plugin-bridge/test/common-report.mjs --check --build
node plugin-bridge/test/common-report.mjs --inspect .work/compat-015
```

只复核已生成的匿名摘要时，用 `node plugin-bridge/test/common-report.mjs --check`，无需启动游戏。`--check --build` 还会比对本地构建文件。`--inspect` 需要同一构建的既有摘要和全部本地副本，会单独检查计时数据，再比对其余内容。下文的六组多人短测和独立的 `mixed` 都不计入这 27 个副本。两份专项报告都绑定 `common-results.json` 的原始文件摘要，重新生成或改动该文件后需要重新核验关联结果。

测试服务端只在回环地址临时使用离线协议。两轮之间沿用同一存档和数据库。测试 Java 进程临时传入 `-Dluckperms.auto-install-translations=false`，避免为每个新副本重复请求整套翻译包。此参数不写入交付包。AuthMe 测试副本关闭地理位置查询，多客户端副本只为本地同地址的测试账号调整注册数量。CMILib 测试副本采用英文并关闭自动语言下载与更新。常用插件组保留并按完整文本逐次核对 EssentialsX 对混合平台的警告，额外异常仍会失败。旧 `extras` 控制组保留严格的非零退出，并检查只有该已知警告、游戏正常关闭且命令与别名检查通过。

`common-24` 使用 4 个 JVM 可见处理器、最高 1850 MiB 堆、超平坦世界、视距与模拟距离 4。每批 4 个协议客户端，先完成 24 个账号的登录，再用 12 对独立账号转账。每轮各有六次采样，每次间隔至少 105 个游戏 tick，记录最近 100 和 1200 tick 窗口。长窗口含登录阶段且可能相互重叠。每个客户端在每个采样周期移动一次、接收一次广播、查询一次余额并执行两次 `/essentials:ping`。响应耗时从客户端发出指令到收到对应消息，认证时间不含建连和分批等待。匿名结果中的耗时按数值排序，p95 取第 `ceil(0.95 × 样本数)` 项。测试没有模拟持续区块生成、大型机器、生产存档或真实网络抖动。

## 0.5.9 双权限后端多人短测

这六组使用 [SoilWhere](examples/where/README.md) 和协议客户端，分别测 Forge 版 LuckPerms 5.4.102（`forgeperms`）与 Bukkit 版 LuckPerms 5.5.103（`luckperms`）。每个副本只装其中一种。这里的 24 人常规负载与上文带认证、转账的 `common-24` 分开统计。旧版 `concurrent-proof.mjs` 的历史记录不能替代这六组。

### 准备六个空服

先完成本页的构建和 `npm ci`。开始多人实测前，必须已有同一构建的 0.5.9 / 0.1.5 常用插件摘要。若仓内摘要尚未更新或与本地构建不符，请先完成[完整插件实服复测](#完整插件实服复测)。运行器在启动 JVM 前就会读取 `common-results.json` 比对 JAR。下面的第一条命令应通过，再继续准备。

```powershell
node plugin-bridge/test/common-report.mjs --check --build
$loads = '.work/clients-059'
node plugin-bridge/test/prepare.mjs $forge "$loads/steady-f" forgeperms-where
node plugin-bridge/test/prepare.mjs $forge "$loads/steady-b" luckperms-where
node plugin-bridge/test/prepare.mjs $forge "$loads/walk-f" forgeperms-where
node plugin-bridge/test/prepare.mjs $forge "$loads/walk-b" luckperms-where
node plugin-bridge/test/prepare.mjs $forge "$loads/farm-f" forgeperms-where
node plugin-bridge/test/prepare.mjs $forge "$loads/farm-b" luckperms-where
```

每个目标目录都须事先不存在。六份副本直接放在同一个父目录下，目录名自选。保留准备脚本生成的 `.regionforge-test-only`、回环地址和 `online-mode=true`，不要另加插件、OP 或旧存档。自行阅读并同意 [Minecraft EULA](https://aka.ms/MinecraftEULA) 后，手动打开这六个副本各自的 `eula.txt`，分别把 `eula=false` 改为 `eula=true`。准备脚本不会代为同意。

### 依次启服并测量

在同一个 PowerShell 会话逐条执行，确认上一个进程成功退出再运行下一条。准备组合带 `-where`，运行时只传权限后端名。第三个参数为运行标签，只能用 1 至 20 个小写字母、数字或连字符。常规负载不加开关，移动和农场各用自己的开关。

```powershell
node plugin-bridge/test/concurrent.mjs "$loads/steady-f" forgeperms steadyf 24 6
node plugin-bridge/test/concurrent.mjs "$loads/steady-b" luckperms steadyb 24 6
node plugin-bridge/test/concurrent.mjs "$loads/walk-f" forgeperms walkf 40 12 --walk
node plugin-bridge/test/concurrent.mjs "$loads/walk-b" luckperms walkb 40 12 --walk
node plugin-bridge/test/concurrent.mjs "$loads/farm-f" forgeperms farmf 40 12 --farm
node plugin-bridge/test/concurrent.mjs "$loads/farm-b" luckperms farmb 40 12 --farm
```

运行器自动启动和关闭本地 JVM，临时用回环地址、随机端口和离线协议。JVM 可见 6 个处理器，最大堆 2800 MiB，视距和模拟距离均为 4。每组核对权限允许、个人拒绝与撤销，再让一半账号断开重连。异步聊天查权按批核对允许数和拒绝数，坐标回复按会话逐条核对。最后检查退出、队列排空、保存和正常关服。每个后端的预期负载如下。

| 场景 | 同时在线 / 连接次数 | 地点 / 100 tick 窗口 | 附加核对 |
| --- | --- | --- | --- |
| `steady` | 24 / 36 | 6 / 6 | 852 次命令回复，其中 240 次为坐标查询回复 |
| `walk` | 40 / 60 | 10 / 12 | 每人移动 192 格，合计 19,200 个移动包、480 次跨区块坐标确认，零纠正 |
| `farm` | 40 / 60 | 10 / 12 | 同样移动，另核对 240 头牛、40 条漏斗线路、12,800 个铁锭守恒且每条线路都有转移 |

每轮间隔至少 105 tick，取最近 100 tick。六组共 60 个短窗口。经历的总 tick 数另计，含进服阶段的 1200 tick 滚动窗口不并入短窗口。工作耗时 p95 取各窗口中最高的 p95，不能当作全程 p95。最慢命令批次统计的是一批中最后一份回复的耗时。短测无法推算生产服人数上限。

### 本地核验、记录和离线复核

每个副本只保留一次完整测量。成功后，`test-results/soil-load-<标签>/` 中应有 `summary.json`、`server.log` 和 `receipt.json`。失败后请保留原始材料排查，在汇总父目录外归档失败副本，用新空服重测。不要只复制摘要或在同一副本累计多份结果。

先用一份摘要核验单组，或用两份摘要核验同一负载的两种后端。例如下列两条命令都不会启服，但需要原目录、部署文件和本地构建。

```powershell
node plugin-bridge/test/concurrent-current.mjs "$loads/steady-f/test-results/soil-load-steadyf/summary.json"
node plugin-bridge/test/concurrent-current.mjs "$loads/walk-f/test-results/soil-load-walkf/summary.json" "$loads/walk-b/test-results/soil-load-walkb/summary.json"
```

本地核验会读取首次登录前的 Forge、Minecraft 和 RegionForge 启动记录，确认游戏版本、模组保护、区域线程数与机器设置。专用服有时不打印模组列表，核心版本由已安装的 JAR 文件名与 SHA-256 核对。

发布记录时，`--record` 接收父目录。它要求恰好六个带隔离标记的一级子目录，每个只有一个 `test-results/soil-load-*/`。脚本会逐份重查日志、收据、运行器与安装文件摘要、登录和权限顺序、移动或农场行为及采样，再检查每个场景各有两个不同后端。请在没有同名输出文件的工作副本执行。

```powershell
node plugin-bridge/test/concurrent-current.mjs --record $loads
node plugin-bridge/test/concurrent-current.mjs --check
```

只新建 `docs/results/v0.5.9/clients.json`，已有文件时拒绝覆盖。公开内容限于版本和摘要、六行匿名汇总及每个短窗口的 `tps`、`workP95`、`intervalMax` 和 `intervalOver100`。不要公开原始日志、测试账号、权限库、世界或 JAR。

已有完整公开结果时，直接运行上面的 `--check` 即可。它会先复核常用插件报告，再从源码清单、运行器和公开摘要核对构建、组合及计数，重算窗口统计。无需 JAR、私有副本或游戏进程，无法重放原日志或验证每次客户端响应。以下三条脚本用合成记录检查判定规则，即使没有实测报告也能运行。

```powershell
node plugin-bridge/test/concurrent-current-test.mjs
node plugin-bridge/test/concurrent-current-report-test.mjs
node plugin-bridge/test/farm-test.mjs
```

核心、常用插件和多人结果齐备后，维护者才用 `--write` 重写 `docs/PLUGINS.html`。只核对已有图表时执行第二条。

```powershell
node tools/PluginReport.mjs --write
node tools/PluginReport.mjs --check
```

## 实服测试

```powershell
node plugin-bridge/test/prepare.mjs $forge .work/soil-regional regional
```

准备脚本会调用主项目的安装校验、创建新的回环地址测试服、安装桥接层和对应测试材料，并保留 `eula=false`。只有阅读并同意 [Minecraft EULA](https://aka.ms/MinecraftEULA) 后，才在准备运行的这份测试副本内确认。不要复制正式服的配置、用户或存档。不要把测试材料放入对外开放的服务器。

```powershell
node plugin-bridge/test/integration.mjs .work/soil-regional regional first
```

`integration.mjs` 每次使用不同的运行名。该脚本要求隔离标记和回环地址，临时使用随机端口、离线测试身份和合成世界。测试退出时恢复原来的 `server.properties`、存档权限配置、映射和 OP 列表。世界、玩家数据和插件数据保留以验证重启和再次登录。运行被操作系统强行终止时应废弃这份测试副本。测试结果在隔离目录的 `test-results/`，不要原样公开服务端日志和玩家信息。

| 准备组合 | 运行模式 | 重点 |
| --- | --- | --- |
| `default` | `default` | Forge 原有默认权限处理器 |
| `bridge` | `bridge` | `soilplugins:bridge`、声明节点、授权与撤权、映射、定向聊天与重连、区块和传送、标签重载、原生物品和方块保护 |
| `external` | `external` | 额外 Forge 模组提供的独立测试处理器，验证原选择得到保留 |
| `regional` | `regional` | 一次请求触发两条独立区域时钟，记录并发、主线程进刻与结果返回。最少两条区域工作线程 |
| `common` | `common` | Vault、PlaceholderAPI、Player 扩展和进退服插件。换运行名再测一次以验证回访 |
| `luckperms` | `luckperms` | 以上插件加 LuckPerms，核对原名和别名的双向允许与拒绝 |
| `forgeperms` | `forgeperms` | 使用 Forge 版 LuckPerms 5.4.102 和它的权限处理器，Vault 选择 SuperPerms，不装 Bukkit 版 LuckPerms |
| `guard` | `luckperms` | 以上插件加 Clumps、FerriteCore、Jade 和 ModernFix |
| `worldedit` | `worldedit` | 指定 WorldEdit 适配器，核对原版箱子撤销、掉落物和混合选区中含模组物品的箱子 |
| `extras` | `extras` | 额外加入 EssentialsX 2.20.1。严格检查保留平台警告，当前应以非零状态退出 |
| `mixed` | `test/mixed.mjs` | 独立的八模组存档复测，使用两个 JVM 依次打开同一世界，零客户端登录 |

### 八模组混合存档

`mixed` 使用[基础模组清单](../test/integration/mods.json)和 [Create 清单](../test/integration/create.json)中合计 8 个真实 Forge 模组、5 个第三方插件（LuckPerms Bukkit、Vault、PlaceholderAPI、CustomJoinAndQuitMessages、WorldEdit）、4 个测试插件及 1 个 Player 扩展。另有 Soil 核心、兼容层和验证模组。预期启用 9 个插件，扩展不单独计数。该组合不运行 AuthMe，也没有玩家登录。四模组双人认证见 `full-utility`，独立八插件服的 24 客户端短测见 `common-24` 和 `common-24-repeat`。

```powershell
node plugin-bridge/test/mixed-proof-test.mjs
```

这条命令只用合成数据检查判定规则。若要复现实服，先按本页开头构建核心、兼容层和测试材料，安装 `test/integration` 的 npm 依赖。再用下列命令准备一个独立的新目录。`mixed` 会选择核心的 `create` 组合，按大小和 SHA-512 校验模组，缓存放在 `.work/mod-cache/`。可选的第四个参数只指定插件缓存目录。

```powershell
node plugin-bridge/test/prepare.mjs $forge .work/soil-mixed mixed
```

保留 `.regionforge-test-only`、`server-ip=127.0.0.1` 和 `online-mode=true`。自行阅读并同意 [Minecraft EULA](https://aka.ms/MinecraftEULA) 后，只在 `.work/soil-mixed/eula.txt` 手动把 `eula=false` 改为 `eula=true`。`first` 是整次双启动测试的标签，限 1 至 32 个小写字母、数字或连字符。首次运行前，该标签的世界、首次停服副本和日志均应不存在。

```powershell
node plugin-bridge/test/mixed.mjs .work/soil-mixed first
```

只执行一次 `mixed.mjs`，由脚本依次启动和关闭两个 JVM，使用同一个世界 `rf-mixed-first`，保持在线验证且不连接客户端。两次均要核对模组和插件清单、WorldEdit 适配器、双向调用、命令、`dimensions=unreviewed-mods`、保存顺序与正常退出。首次放置 `create:andesite_casing`、朝北的 `farmersdelight:stove` 和朝西的原版箱子，箱子 5 号槽有 11 个 `create:andesite_alloy`。重启后不重新放置。两次都应看到 `SOIL_MIXED_STATE_OK`，并在停服后解码 Anvil 区块，核对方块朝向、箱内物品和数量。

保持目录原样，保留两次日志 `test-results/mixed-first-0.log`、`test-results/mixed-first-1.log`、本地摘要 `test-results/mixed-first.json`、最终世界和首次停服副本 `rf-mixed-first-first-stop/`。首轮副本只含复核需要的 `level.dat` 与 `region/r.0.0.mca`。

可以先运行独立的 `mixed.mjs`。汇总时才需要同一构建的 `plugin-bridge/common-results.json`、`docs/results/v0.5.9/index.json` 和 `docs/results/v0.5.9/create.json`。这里的 `create.json` 是核心实测结果，模组下载清单另在 `test/integration/create.json`。先完成[完整插件实服复测](#完整插件实服复测)，在没有同名输出的工作副本依次执行。`--record <dir> <tag>` 必须沿用上面的目录和标签。

```powershell
node tools/Results.mjs --check
node plugin-bridge/test/common-report.mjs --check
node plugin-bridge/test/mixed-proof.mjs --record .work/soil-mixed first
node plugin-bridge/test/mixed-proof.mjs --check
```

`--record` 重新读取两份停服存档、日志、已部署 JAR 和本地摘要，核对核心索引中的全部 147 个用例 ID、Create 用例摘要及核心与插件的构建摘要。它只新建匿名 `plugin-bridge/mixed-results.json`，拒绝覆盖已有文件。已有公开结果时，单独执行最后一条 `--check` 即可离线复核。它会校验公开摘要和关联记录，不会重读本地日志、JAR 或测试世界，也不能证明模组客户端能正常进服。不要发布原始测试材料。

### 测试依赖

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

## 0.1.1 历史专项复测

从权限占位符到集中重连的各项复核均使用 [Soil v0.5.7 的源码和构建产物](https://github.com/Relic0Star/soil/tree/v0.5.7)。请在该标签的独立目录中按[对应构建说明](https://github.com/Relic0Star/soil/blob/v0.5.7/plugin-bridge/TESTING.md)准备环境。`concurrent-proof.mjs` 校验的是 0.5.7 核心和 0.1.1 兼容层的文件名与摘要，不能用它验收 0.5.9。这些负载测试与0.1.5 八插件服的 `common-24` 分开记录。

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

在 v0.5.7 源码中执行 `node tools/PlayerReport.mjs --check`，可核对[历史玩家负载图表](https://github.com/Relic0Star/soil/blob/v0.5.7/docs/PLAYERS.html)与测试汇总是否一致。生成新图表使用 `--write`。图表把 Windows 与 Linux 的记录分开，不会从单次读数推算服务器容量。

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

## 拒绝错误的映射

单独准备 `bridge` 组合，确认 EULA 后停服运行下列测试。脚本会在临时配置下故意触发 6 次启动失败，测试目录中会留下相应的失败日志。不接受任何对外地址。此时 Minecraft 可能先输出 `Done`，而 Forge 还没完成权限初始化。断言必须看到对应错误和关闭记录，同时不允许出现插件就绪、服务端已启动的测试标记或玩家进入记录。

```powershell
node plugin-bridge/test/mappings.mjs .work/soil-bridge rejected1
```

## 结果判读

检查进程退出码、`reason`、`errors`、`bad` 和正常保存标记。即使游戏正常退出，未通过的测试断言或第三方插件报错也会令联测失败。用例中的里程碑数量包含等待条件和显式记录的断言，不等同于 API 覆盖率。`regional` 中的同步点仅用于观测工作线程重叠，不代表真实负载性能。`guard` 和 `mixed` 均保持第三方模组审查限制。

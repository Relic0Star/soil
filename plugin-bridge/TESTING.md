# 构建与复测

请在完整仓库根目录执行。使用 64 位 JDK 17、Node.js 20 或更高版本和 npm。首次获取依赖需要 HTTPS 连接。下例使用 PowerShell，Linux 可用 `sh plugin-bridge/build.sh /绝对路径/Forge` 构建兼容层。

## 构建及快速检查

```powershell
$forge = 'D:/Forge-1.20.1'
java tools/Build.java - setup
java tools/Build.java $forge build
.\plugin-bridge\build.ps1 -Forge $forge
node plugin-bridge/test/installer.mjs
npm ci --prefix test/integration --ignore-scripts
```

只生成安装器时可以直接构建桥接模块。若存在 `build/regionforge-1.20.1-0.5.7-dev.jar`，构建时会额外生成区域往返测试模组。`-Target fixtures` 只编译插件材料，`-Target test` 再执行 JVM 测试，默认 `build` 还生成重映射后的运行文件和安装器。每次完整构建都要检查退出码与日志末尾的安装器摘要。构建缓存目录为 `plugin-bridge/downloads/`，输出位于 `plugin-bridge/build/`。

- `BridgeTest` 使用真实 API 类和隔离运行环境，包含故意在启用时抛错的测试插件，验证单个插件的失败能够回滚。
- `ScheduleTest` 检查服务端线程、任务顺序、取消、玩家重新登录、异步回调和停用后的行为。
- `LifecycleTest` 检查依赖冲突、Paper bootstrap、加载器可见范围、线程池和元数据清理。
- `InterconnectTest` 检查来源地址、复制、队列、延迟回复、超时、撤权和端点失效。
- `RulesTest` 验证 SoilPlaceholders 的配置边界、按玩家隔离的实时查询、失效清理与异步拒绝。兼容层测试和构建需要锁定的 PlaceholderAPI 2.11.6，只在编译示例时添加到类路径。
- `QuietPeriodTest` 验证 SoilQuietStop 的两个等待条件、撤销、重复操作和停用清理。
- `test/installer.mjs` 在构建目录内创建临时安装布局，验证运行库、幂等安装、冲突处理与原文件保留。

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
| `bridge` | `bridge` | `soilplugins:bridge`、声明节点、显式授权、撤权和映射 |
| `external` | `external` | 额外 Forge 模组提供的独立测试处理器，验证原选择得到保留 |
| `regional` | `regional` | 一次请求触发两条独立区域时钟，记录并发、主线程进刻与结果返回。最少两条区域工作线程 |
| `common` | `common` | Vault、PlaceholderAPI、Player 扩展和进退服插件。换运行名再测一次以验证回访 |
| `luckperms` | `luckperms` | 以上插件加 LuckPerms，核对原名和别名的双向允许与拒绝 |
| `forgeperms` | `forgeperms` | 使用 Forge 版 LuckPerms 5.4.102 和它的权限处理器，Vault 选择 SuperPerms，不装 Bukkit 版 LuckPerms |
| `guard` | `luckperms` | 以上插件加 Clumps、FerriteCore、Jade 和 ModernFix |
| `worldedit` | `worldedit` | 加载指定 WorldEdit 适配器，修改、撤销、检查 NBT 和掉落物 |
| `extras` | `extras` | 额外加入 EssentialsX。保留所有异常行，当前应以非零状态退出 |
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
node plugin-bridge/test/bundle.mjs --check
```

每个进程使用一个非 OP 协议客户端，检查 `/soilwhere`、占位符、原生节点与别名的权限诊断。三个阶段依次为初始允许、个人明确拒绝、撤销个人拒绝。检查玩家不能触发关服，在玩家退出并保存后从控制台启动一次空服等待。每次成功后只在本地 `test-results/examples.json` 写入摘要，`--check` 用于核对随源码提供的两份脱敏结果，无须另装客户端依赖。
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

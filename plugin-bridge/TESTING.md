# Soil 0.5.9 与兼容层 0.1.5 复测

> 本页说明如何从空 Forge 服复测兼容层。离线断言、实服验证和客户端负载分别记录，实测数据见[验证说明](VALIDATION.md)。[公开空服包](https://github.com/Relic0Star/soil/releases/download/v0.5.9/Soil-1.20.1-0.5.9-server.zip)不含第三方插件。本页的 CMILib 用例只测公开库。[CMI 本体的独立测试](CMI.md)使用自行提供的原件。

请在完整仓库根目录执行。使用 64 位 JDK 17、Node.js 22 或更高版本和 npm。首次获取依赖需要 HTTPS 连接。将环境变量 `SOIL_FORGE` 指向全新的 Forge 1.20.1-47.4.32 专用服目录。下例使用 PowerShell，Linux 可用 `sh plugin-bridge/build.sh "$SOIL_FORGE"` 构建兼容层。

## 早期开发构建 O 的定向记录

在仓库根目录执行 `node plugin-bridge/test/common-report.mjs --check-snapshot` 可离线复核[开发构建 O 的匿名摘要](../docs/results/v0.5.9-o-plugins.json)。该检查只涵盖 `bridge` 和 `full-utility` 的首次启动及重启，校验测试文件摘要、聊天接收者、区块请求计数和混装检查项。完整插件回归另行执行。

## 构建及快速检查

`InterconnectTest` 分别让异步处理器和返回对象的 `whenComplete` 直接抛出 `Throwable`。每组在同一次 `beginTick()` 之后分发异常请求和正常请求，再核对原始异常、正常回复和空队列。检查期间不得先推进到下一刻，否则自动回收可能掩盖残留的回复名额。

另用合成的 `InternalError` 覆盖同步处理、异步入口和回调登记。检查请求结束、原错误上抛、类加载器恢复、迟到回复失效以及同名通道替换。权限源在查询中停用或重启声明插件时，旧查询必须被拒绝。

`ScheduleTest` 在同步回调和异步工作线程启动时分别抛出合成错误。中断后下一轮只恢复未尝试且仍有效的同批任务，已取消、已停用和投递失败的任务不得复活。

```powershell
$forge = (Resolve-Path -LiteralPath $env:SOIL_FORGE).Path
java tools/Build.java - setup
java tools/Build.java $forge build
.\plugin-bridge\build.ps1 -Forge $forge
node plugin-bridge/test/installer.mjs
npm ci --prefix test/integration --ignore-scripts
```

只生成安装器时可以直接构建桥接模块。若存在 `build/regionforge-1.20.1-0.5.9-dev.jar`，构建时会额外生成区域往返测试模组。`-Target fixtures` 只编译插件材料，`-Target test` 再执行 JVM 测试，默认 `build` 还生成重映射后的运行文件和安装器。每次完整构建都要检查退出码与日志末尾的安装器摘要。构建缓存目录为 `plugin-bridge/downloads/`，输出位于 `plugin-bridge/build/`。

已发布的兼容层 0.1.5 有 631 项离线 Java 检查。上一轮命令兼容版的八组离线检查共 1,843 项。下列分项数字对应那一轮。本批新增的回归以本次构建的实际计数为准。可用 `.\plugin-bridge\build.ps1 -Forge $forge -Target test` 复跑这些检查和示例测试。首次构建需先准备依赖。

- `BridgeTest`（317 项）使用真实 Bukkit、Spigot 和 Paper API 类，检查插件回滚、同名命令与别名恢复、聊天、标签、物品槽位、方块状态、关窗时的玩家会话和离线或重连后的延迟命令刷新，还验证旧对象不能重新订阅或添加权限附件。额外核对单箱与双箱视图、槽位映射、按 `countSlots()` 遍历、递归关闭、旧视图和跨线程访问。Forge 侧的真实能力与存档另用实服核对。
- `ScheduleTest`检查服务端线程、任务顺序、取消、玩家重新登录、异步回调、停用期间的拒绝和执行器失效。停服状态机覆盖双重时间门槛、撤销、超时、计数回绕和最后一次队列检查。取消已经开始的同步任务不能中断服务端线程。
- `LifecycleTest`（164 项）检查分阶段依赖排序、循环依赖隔离、私有库、构造器和 Paper bootstrap 失败清理、热停用时关窗结算和保存、停用回调中的重新启用请求，更新查询占满工作池时其他插件的调度，以及 CMILib 物品语言文件的下载失败处理。权限用例核对跨插件服务归属、默认授权和撤销、停用后的订阅清理、异常隔离、回调重入和过期异步注册。
- `InterconnectTest`（97 项）检查通信、超时、撤权与端点失效。覆盖回调内注销并重新注册同一通道、停用期间的权限查询、类加载器上下文恢复、停服前拒绝新请求以及取消后恢复收发。
- `TranslationTest`（45 项）在本机模拟就绪前排队、停止时取消、重新启用、写入失败、完整更新和旧缓存保护。它不连接上游，也不依赖第三方插件。
- `EventRegistrationTest`（39 项）检查监听器注册与注销、继承、共享事件列表、错误参数、缺少可选事件类及注册中途失败后的回滚。
- `InteractionTest`（1,049 项）检查手、方块面、命中点、取消与单项拒绝、模组点击规则、重入、方块集合键、跨世界位置拒绝及停用后的行为。其调用的 `PickupTest` 和 `HandActionsTest` 还核对两代拾取监听、取消与撤回、异常、拾取延迟、同账号重连、过期物品引用、丢弃、换手与选槽交叉重入、空手写入和非法堆叠。诊断检查覆盖监听失败、取消后撤回、权限与命令补全、排除插件主动派发及只读查询。 `CommandTreeTest` 和 `CommandBindingTest` 检查根命令的删除限制、递归刷新、权限快照、注销、同名重注册、判权期间换绑、补全与旧会话。
- `ChunkRequestsTest`（84 项）模拟共享请求、取消、超时、存储读取失败和迟到回调，检查容量与票据回收。

`MenuTest` 和 `MenuMessageTest` 由 `BridgeTest` 调用，覆盖打开取消、批量修改、切换、注销后重注册、离线重连、旧窗口回复和队列回收。`InteractionTest` 增加原生放置与破坏规则、未知放置结果、异常和递归检查。原生菜单检查覆盖打开、点击、拖动、同箱玩家与视图失效。`HopperTest`、`BucketTest`、`EntityUseTest`、`PickupTest` 和 `HandActionsTest` 都由 `InteractionTest` 调用。用多个模拟会话验证监听器注销后的同玩家重入拦截与其他玩家直通。切换世界、重生和重连后，旧事件不得到达后续监听器，新操作必须正常派发。另查插件停用期间的方块规则和监听器、漏斗活动端点与无关搬运。`LifecycleTest` 还核对派发途中同一监听器注销并重启插件。对比时分别记录八组实际输出，勿用旧版项数判断新版是否通过。示例测试和安装器单独检查。离线项数不包含真实 Minecraft 服务端、第三方权限插件热重载或多人负载。

`BridgeTest` 在开窗、点击、拖动回调中分别检查普通取消和窗口失效，还检查嵌套关闭、重生后旧视图不能取得背包、读取拖动光标时取消、替换光标或抛错。`InteractionTest` 验证移动目标改写、异常和越界值，以及切换世界、重生、重连后能再次正常移动。非归档汇总还须核对首次保存与重启加载的玩家文件摘要相同，摘要不进入公开报告。

- `RulesTest`（36 项）验证 SoilPlaceholders 的配置边界、按玩家隔离的实时查询、失效清理与异步拒绝。兼容层测试和构建需要锁定的 PlaceholderAPI 2.11.6，只在编译示例时添加到类路径。
- `QuietPeriodTest`（189 项）验证 SoilQuietStop 的两个等待条件、撤销、重复操作和停用清理。
- `test/installer.mjs` 在构建目录内创建临时安装布局，验证运行库、幂等安装、冲突处理与原文件保留。

### 停用、重启和退出时的回调归属

- `ScheduleTest` 在实体任务的退休回调和同步任务内分别重启同一插件。旧回调不能给下一轮登记任务，也不能按 ID、插件或任务句柄取消新 `onEnable` 登记的任务。检查 Bukkit、Paper 全局与异步调度以及 `callSyncMethod` 的返回值。当前轮仍可主动取消，停用时仍会清理待处理任务。
- 同步任务重启插件后，再从旧回调调用 `getMainThreadExecutor`，要求在取得执行器时就拒绝。若意外拿到执行器，测试会把它交给另一条线程提交任务，复现回调上下文丢失后的越轮执行。两次新 `onEnable` 取得的执行器均应在服务端线程上成功执行。
- `InterconnectTest` 复查权限源在回调内撤销自己或撤销先前授权、另一有效来源继续授权、拒绝优先、请求方重新启用以及玩家在判权回调中退出重连。同步和排队请求分别核对。
- `LifecycleTest` 检查重启前已在运行的异步任务，`InterconnectTest` 检查处理器替换通道后抛错时直接请求与排队请求的失效。通道仍有效时，普通异常保留原始原因。通道已替换时，普通异常按取消处理。致命错误继续上抛。
- 实服 `bridge` 运行中的 `SessionExit` 在玩家退出清理期间按 UUID、准确名称和在线列表查找玩家，检查退休回调只发生一次。重连时不得沿用旧会话对象。保留首次和返回两轮的服务端日志，遇到超时、错误或存档失败时分开报告。

## 发行空服验证

完整构建核心与兼容层后，`node plugin-bridge/test/server-setup.mjs $forge` 在新建目录运行离线验证。需准备完整测试缓存，包括支持的 AuthMe 原件和私有运行库。测试涵盖 EULA 拒绝、缺失依赖、重复安装、用户文件保护、待启用与已启用状态、缺少认证插件时拒绝启动，以及校验失败时保留原文件。测试不会启动游戏。单一 ZIP 的打包命令见[发布流程](../docs/DEVELOPMENT.md)。

另用新解压的包进行联网安装。未同意 EULA 时直接运行启动脚本应退出，不能创建世界。先运行 `--install` 和 `--verify`，`plugins/` 必须为空，`mods/` 只有核心。自行阅读并同意 EULA 后，仅在隔离的测试副本启动，保存关服并重启。检查 `regionforge status` 中的维度保护和区域线程。再手动提供原件，在另一轮启服前校验 16 个运行库和对应认证依赖，确认启动器不会添加第三方插件。

## 聊天收件人与重连

`BridgeTest` 在登录回调内触发同步退出和延迟拒绝，模拟登录通过后尚未触发 Join 就退出，并尝试同一账号的递归登录。候选玩家不得触发 Quit，旧附件和延迟命令刷新不得影响下一次登录，正式加入和退出只产生一次 Quit。

运行 `node plugin-bridge/test/viewer-proof-test.mjs` 可离线检查[投递记录的判定规则](test/viewer-proof.mjs)。它使用模拟记录，不会连接 Minecraft。

实服 `bridge` 用例要求 SoilInterop 仅通过中间的 SoilSpigot 加载 SoilWelcome 的类型。点击检查从真实客户端发包，验证挖掘、放置、回调换手和替换方块的最终状态。测试还会检查模组物品和方块的拒绝规则、Forge 已拒绝的操作不能被插件重新放行，以及旁观者尝试打开两个箱子时的实际窗口包。用 `node plugin-bridge/test/interaction-proof-test.mjs` 可检查异常记录能否被识别。

聊天用例先让发送者单独在线，分别清空并重建 Bukkit 收件人集合、显式筛选但保留所有玩家，检查控制台未收到副本。再加入旁观者，核对公开与定向消息、逐人渲染、取消和异常恢复。暂停一次定向渲染，让旁观者离开再以同一 UUID 重连，核对旧玩家的权限已失效、新连接未收到旧消息，随后公开消息只到达一次。还要核对超长内容和多余的系统消息副本。EssentialsXChat 的昵称、颜色和前缀另用 `essentials-chat` 等组合复测。

## 方块和物品回归

本地实验分支的 `bridge` 用例在第一次启动时用插件改写纸的显示名与模型，检查 `HideFlags` 的短整数类型、显式零值和空描述列表。脚本将修改后的物品复制到 29 号槽，停服后读取玩家存档，并在第二次登录后、清空背包前再次核对标签类型。

两轮分别核对两条原生关窗路径。旁观者先被拒绝打开指定单箱，再打开允许的单箱。插件调用 `closeInventory()`，客户端仅收到一次匹配窗口编号的关闭包，监听器在命令返回前完成。随后客户端打开并主动关闭另一个双箱，核对两端物品、标题优先级和两半中心位置。两次回调内部再次调用关窗，日志必须依次出现且仅出现一次 `WITNESS native chest close 27` 和 `WITNESS native chest close 54`。原有发布摘要的检查点计数保持不变，新增证据见本次运行产生的 `savedPaper`、`clickWindows` 和服务端日志。

本轮 `bridge` 两次启动各写入下列独立证据，保留历史检查点的含义。每项都要求实服动作与客户端或世界状态相符。停服后再次核对日志，排除晚到或重复事件。

| 结果字段 | 验收条件 |
| --- | --- |
| `guiProof` | 取消打开不发窗口。主动点击和拖动先拒绝再放行。原生监听器第一次看到两格落位时，各有 3 枚碎片，光标为空。重开后 6 枚仍在上栏。空键 NBT、模组物品和 Forge 能力保持原值，取消的副手交换有槽位纠正。另用仅单件附加 Forge 能力的物品验证 Shift、半取、丢弃、放一件、双击以及单槽和多槽拖动。加入窗口外右键后八次拒绝的总量仍为 63 加 2。只在 64 件时附能力的幻翼膜不能用创造模式中键复制，普通紫水晶碎片可以复制到 64 件 |
| `guiProof` 中的 `menuseed` | 先向第 27 格写入一把无自定义标签的钻石剑并立即清空，原生默认耐久标签不得造成误拒。随后该格铜锭仅在第二次构造时获得 Forge 能力，整批拒绝后第 1 格仍有原来的 6 枚紫水晶碎片。让插件读取物品数量时触发原生 `split(2)`，源槽不发通知。过期合并必须被拒绝，菜单和背包分别保留 4、2 枚。探针核对原栈身份后重新合并，再验证静默取走整栈及写光标时从背包转移，最后恢复原栈并继续拖动测试 |
| `soilinterop native` 中的开窗写入 | 在未打开的 9 格插件菜单中放入一把钻石剑。Forge 的 `PlayerContainerEvent.Open` 监听器核对原生耐久标签，通过临时通道让插件清空第 9 格，返回时核对原生槽和 Bukkit 上栏均为空。两次启动均要求出现一次 `SOIL_MENU_OPEN_CLEAR` |
| `nativeChestProof` | 普通单箱、双陷阱箱、木桶、漏斗、发射器和投掷器均先拒绝开窗，再开窗并拒绝一次 Shift 转移，拒绝时只允许一次整窗纠正，状态号按 32768 回绕并加一。重试恰好转移 3 颗钻石，预测正确时不发纠正包、状态号保持不变。单箱还依次取消数字键 9、Q、Ctrl+Q 和创造模式中键复制。逐次核对 Bukkit 操作、快捷栏编号、窗口状态号和整窗校正，箱内保留 3 颗钻石，背包、光标和地面均为空。后 3 种容器朝向空气，前后检查周围无供电。发射器和投掷器的协议类型相同，Bukkit 类型必须不同。单槽拖动按点击处理。两格拖动先拒绝再放行，最终箱内和玩家背包各 3 颗、光标为空。副手交换经过取消、过期重发、允许三步，前两步先修菜单再修副手，最后一步只发副手校正。注销点击和拖动监听后，在全新单箱中用旧状态号操作应由原版完成转移并同步 |
| `nativeViewersProof` | 两个协议客户端打开同一箱子，开窗、取消、退出和重试时观察者人数依次为 1、2、2、2、1、1。第一人最终收到 3 颗钻石，第二人没有收到物品。按每个连接自己的窗口号检查，无额外掉落 |
| `hopperPickupProof` | 两组各 3 件掉落物同时处于吸取范围。先确认同一世界刻内两个不同实体都收到取消。下一轮首个回调上锁并注销监听后，漏斗仍空，两组各 3 件。移除第二组后取消、重试，再验证已有 63 件且其余槽已满时，地面 2 件只吸入 1 件。核对实体身份、拾取延迟、归属和清场 |
| `hopperMoveProof` | 漏斗推至木桶、从单箱拉取各检查取消、改物品、仅改标签和允许。前 3 步保留原物，允许后恰有 1 件到达目标。随后把刚才的单箱接成双箱。上下漏斗都接触左半，推入必须先到右半 0 格，拉出必须先取右半钻石、保留左半绿宝石。两个方向都先取消再放行。另在受控夹具中缓存双箱处理器，依次模拟右半暂缺和同位置重建，各试推 1 次。原钻石留在上漏斗，新旧右半均空，左半、下漏斗与两处红石锁保持不变。恢复前须有唯一的 `SOIL_HOPPER_STALE_PAIR_OK` 和同步 `stale pair quiet`，不得有内部搬运异常。同一只受电下漏斗在无冲突时直接吸入一颗绿宝石，原物归还后完整存档数据和更新时间不变。上漏斗推送回调中临时注销最后一个搬运监听，再次直调须被拒绝。核验唯一且依次出现的 `SOIL_HOPPER_CONTROL_PULL_MOVED` 和 `SOIL_HOPPER_NESTED_PULL_BLOCKED`。随后按原顺序取消和放行，清空并拆回单箱，全程核对 31 条有序记录、22 个状态快照且无额外掉落 |
| `bucketProof` | 主手水桶与副手岩浆桶共 12 次取放。核对手、方块面、目标格和回包序号。明确取消 4 次，叠加改结果或换手共阻止 8 次。被阻止时先修复目标方块，再确认序号，背包与原生数据一致。允许的 4 次最终改变方块和对应手槽 |
| `menuCloseProof` | 在 Forge 掉落回调内分别关闭从槽位和光标丢出物品的窗口。同一库存三次打开，剩余数量依次为 3、2、0。场上恰有两份指定掉落物，背包没有额外物品。高优先级 Forge 监听器重复关窗仍只结算一次。另一次丢出海晶砂时插件应读到空槽，同步补入 1 枚后，重开仍有 1 枚且地上只有原先那 1 枚。关窗中停用窗口所属插件，保存的上栏两格应为 0 和 3，重启插件后地上恰有一枚鹦鹉螺壳 |
| `reentryProof` | Forge 在打开期间取走 5 枚回响碎片、放入玩家背包并关窗。重开后上栏为空。拾取下栏时，模组只关窗且不取消事件，原槽必须仍有 5 枚，两个光标都为空，客户端收到背包纠正。原生槽位监听器在广播期间移入钻石后，插件合并石头不能覆盖钻石，关窗重开核对三格内容 |
| `sharedMenuProof` | 两名观察者打开同一库存。对方修改上栏后，旧点击和未完成的拖动均被拒绝。分别核对两个窗口的光标、增量、关窗回调和最终库存 |
| `blockChangeProof` | 只保护门的上半格即可撤销整扇门。生存模式中拒绝后仍有两扇门，允许后剩一扇。同格多次写入时检查原方块状态恢复。另核对模组方块破坏和带能力物品放置 |
| `blockCallbackProof` | 破坏回调换入的安山岩保留。回调换手使原放置回滚，直接写待放置格被拒绝。副手原生栈同物同量、标签变化时仍应回滚。只改主手时副手正常消耗一件，保留新标签 |
| `breakDropsProof` | 同一位置连续进行禁止掉落、正常采集、取消破坏、取消后重试。圆石数依次为 0、1、0、1，工具损伤为 1、2、2、3，只有第一次产生一个 7 点经验球。每次都查实际目标方块和物品 NBT |
| `pickupProof` | 核对两代拾取事件的 11 次有序回调。分别取消和重试，整组入包时同步发 1 枚金粒，至少 8 刻后仍只有这 1 枚奖励。部分入包时 8 枚碎片先收下 3 枚，满包时至少 8 刻没有重复事件，腾格后收回同一实体剩余的 5 枚 |
| `forgePickupProof` | Forge 在普通拾取前分别移远物品、替换物品栈、取消操作或把玩家原地切为旁观模式。核对实体 UUID、位置、件数和延迟。玩家背包为空，在旁观模式用例中两代 Bukkit 拾取事件均为零次 |
| `forgePickupProof.partial` | 35 格已满，另 1 格有 63 颗海洋之心。地面有 2 颗，只有构造单件栈才会附加能力。验证原生合并后为 64＋1，剩余物品 UUID 不变，两代拾取回调均为零 |
| `sleepProof` | 两人在线，睡眠比例为 100%。两人清醒且都被忽略时不跳夜。恢复正常计数后，只有一人真实入睡超过 100 刻仍为夜间。忽略另一名清醒玩家后才到次日。复核重生点、时间、天气规则和场地恢复。使用一次性测试账号，入睡可能留下原版统计或进度 |
| `respawnProof` | 第二名玩家真实死亡并从原连接请求重生。重生回调内设置忽略睡眠并立即回读，下一刻复核并清除。检查玩家引用、重生包、正生命值和位置恢复 |
| `sessionExitProof` | 退出前设置睡眠标记。Forge 低优先级退出回调仍能看到原生玩家，此时 Bukkit 按 UUID、名字和在线列表均不得重新取得该玩家。重连时必须创建新引用，旧引用不能修改新连接 |
| `permissionSessionProof` | 在 `bridge` 用例中，先于 Soil 的登录监听器读取原生布尔默认值。重生交接中、重生结束后和同账号重连后，原生旧对象均不得取得新对象的导出或原生布尔授权。普通假玩家的默认允许能被临时权限源拒绝，撤销后恢复。使用在线玩家资料的假玩家对默认允许节点也会被拒绝。用未加入世界的假玩家在权限回调内临时更换 UUID，检查原授权失效，并在同一次回调链内恢复。另查按 UUID 的离线结果、动态上下文及整数节点 37。 |
| `pickupProof.pairs` | 同时解冻两件物品，第一次回调传送玩家 8 格，另一次切为旁观。每组只收到第一个回调。观察至少 8 刻后，背包仍空，原位置保留两件带标签的物品 |
| `dropProof` | 连续五次尝试丢弃带标签的兔子脚。检查单件与整叠的允许、取消、回调换槽、客户端纠正和预览失效。最后背包为空，地面分别为 1 件和 4 件 |
| `swapProof` | 七次 F 键操作覆盖取消、正常交换、回调改写、临时换槽、重试和空手双向交换。检查 21 条有序回调记录、取消后主副手的纠正包和原生物品标签 |
| `swapProof.windowSwap` | 保持 9 格箱形窗口打开，发送直接换手动作。插件将目标副手改为 2 根羽毛。关窗前检查主手的窗口槽 36 和副手的直接更新包（窗口编号 -2、槽 40），上栏和光标仍空 |
| `forgeHandsProof` | Forge 取消换手时不触发 Bukkit。Forge 改写主手目标后插件改写副手目标，检查最终两栈和标签。Forge 取消丢弃并明确退还单件，重试只掉一件。模组原有的 17 颗末影珍珠整栈原生换手，不拆栈、不替换对象 |
| `heldProof` | 同槽请求不触发事件。检查取消时客户端恢复槽 0，允许后选中槽 2。插件将槽 5 的请求改为槽 8，旧包不得覆盖，再次请求槽 5 才生效。卸载监听器后正常换到空槽，复核四个带标签物品、客户端回包和清场结果 |
| `heldForgeProof` | 物品停止使用时，模组先改到槽 8 并发包，再静默改到槽 7，最后不改槽。第二次操作的唯一监听器在回调中注销。客户端与原生状态都应依次为 8、0、7、0、2、0，纠正包只有 8 和 7 |
| `commandTreeProof` | 临时隐藏 `list` 后仍能执行原版命令。卸载监听器后恢复。核对两份实际客户端命令树的根、节点和重定向 |
| `commandPermissionProof` | 普通玩家临时取得 `soil.secret`，监听器在发送列表时撤销附件。第一份且唯一一份包中应同时去掉普通名称和插件前缀名称。Bukkit 代执行和原生客户端均不能再用这条命令，公开别名和 `/list` 保持可用 |
| `commandSourceProof` | 模组保存重生后有效的命令解析结果，再让同一玩家退出和重连。旧连接不能通过根检查，原解析结果不能交给新会话执行，预处理应取消。新连接仍可用，改写照常生效 |
| `commandRefreshProof` | 登录时移除唯一监听器，仍收到普通权限树。在隔离服短暂授予测试账号 OP，回调内立即撤销。首次改变权限只发送重建后的普通树。连续改变两次时两份过期树都丢弃，4 刻后主动刷新恢复。复核管理命令拒绝和 `ops.json` 还原 |
| `respawnProof.commands` | 没有监听器时，登录只发一份包含公开命令、别名与命名空间名称的完整树。重生时按临时监听器要求只去掉 `list`。同一账号重连后只收到一份完整树，旧玩家对象不接收刷新。另查 `cloneCommandProof`，在 Forge 死亡克隆回调内，原玩家已移除且双方均不能通过插件命令根检查。原对象的预处理事件须取消，不能触发改写，并验证主动要求旧对象发送命令树也不会多收到一份 |
| `dimensionCommandProof` | 同一玩家在主世界与下界之间往返。每程先确认客户端换维度和 `PlayerChangedWorldEvent`，再按目标世界过滤唯一一份命令列表。下界隐藏 `list`，回程恢复。两边都执行公开插件命令并复核坐标。第二组在监听器中用 Bukkit API 传送，旧树作废，通过 Forge 的 `ITeleporter` 回到原落点。两组对应的客户端命令列表必须完全一致 |
| `moveProof` | 客户端依次测试取消、改写目标、回调中原地转向后取消、同位姿传送后再改目标。普通取消和改写须到达末位监听器，传送后旧事件停止派发。四次移动、各自起点、初始化和复位共 10 个阶段。每阶段只允许一个绝对位置包，核对连续的传送序号、坐标、角度以及确认后的回声，另由同连接命令核对服务端位姿 |
| `experienceProof` | 直接设置进度、等级和总经验，对照 Bukkit 读取、原生 NBT 与客户端包。每个有效步骤只收到一个包，非有限值、越界进度、负等级和负经验均拒绝且不发包，最后恢复原值 |
| `entityUseProof` | 四个目标共 25 个交互包，逐条核对 86 条 Bukkit 记录和 3 条 Forge 记录。普通框主手放入钻石、保留余量旋转、发光框副手放入绿宝石各增加一次 `guard`，要求普通交互放行后由 Paper 的 `PlayerItemFrameChangeEvent` 取消。普通框放入前主手有 3 颗带标签的钻石，放行后手中 2 颗、框内 1 颗。旋转事件仍应看到框内的 1 颗，转动后才清理手中余量。核对写入前的展示框状态，以及 `PLACE` 的手中物品和 `ROTATE` 的框内原物品。发光框放入后仅保留展示框变更监听，空副手旋转一次取消、一次放行。前一次的回调还要用主手直接请求旋转同一个框，须有唯一的 `SOIL_FRAME_NESTED_BLOCKED` 记录。第一座盔甲架用命中点 `(0, 1.75, 0)` 穿脱铁头盔，并验证锁槽不触发换装。第二座只监听换装，创造模式从 2 个雕刻南瓜复制 1 个，生存模式从 2 个拆出 1 个。三次 Forge `PASS` 取消、四次普通或精准事件取消、四次展示框变更取消、四次换装取消、一次锁槽、九次放行。从生成目标至首次操作记录装备和发物更新，清理前再核对原生物品和标签字段数。逐包比对插件和客户端实体编号、双手、选槽、元数据或装备、服务端物品与回调顺序。现场恢复后才删除本轮归属记录 |
| `eventProof` | 启动时读取 `soilplugins events json`，22 个类型的派发数均应为零。退出后比对文本和 JSON，每轮共 66 行，逐项核对类型、次数、结束刻和结果。实体普通交互派发 9 次、取消 3 次，精准交互派发 7 次、取消 1 次，盔甲架换装派发 9 次、取消 4 次，展示框变更派发 8 次、取消 4 次。装桶派发 7 次，倒桶 5 次，均显式取消 2 次。漏斗可在后续刻重试，不固定总次数。拾取的未取消次数为 3，搬运至少 8 次，两者最终监听数与失败数均为零。快捷栏丢弃派发 7 次、取消 2 次，换手派发 9 次、取消 1 次，选槽派发 9 次、取消 1 次，命令树派发 12 次。Forge 的提前取消与超限物品不计入 Bukkit 换手次数 |

先运行 `node plugin-bridge/test/registry-proof-test.mjs`。这项 Node.js 离线检查使用模拟记录，要求判定脚本能拒绝缺失或乱序的步骤、错误的能力值、槽位或数量，以及被改成字符串或空值的非有限数值。实服回归另用两个新目录。

```powershell
node plugin-bridge/test/prepare.mjs $forge .work/soil-bridge bridge
node plugin-bridge/test/prepare.mjs $forge .work/soil-worldedit worldedit
# 阅读并同意 Minecraft EULA 后，在两个隔离副本内分别确认
node plugin-bridge/test/integration.mjs .work/soil-bridge bridge first
node plugin-bridge/test/integration.mjs .work/soil-bridge bridge returning
node plugin-bridge/test/integration.mjs .work/soil-worldedit worldedit first
```

- 仅使用全新的一次性隔离目录。`returning` 需要同一目录内成功的 `plugin-first.json`，`restart` 对应 `plugin-initial.json`。校验安装清单和首轮停服后的测试玩家存档摘要。首轮失败或存档改变时保留现场，在另一个新目录重跑。回归会清空专用测试玩家的背包并改写测试坐标。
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
| `essentials`、`essentials-chat`、`essentials-forge` | 分别检查基础命令、聊天格式与记分板、Forge 版 LuckPerms 对插件节点的授权和撤权。`essentials` 用 `commands-initial.json` 与 `commands-restart.json` 验证 12 个余额命令名称随权限撤销而消失、重新授权后恢复，12 个 ping 名称不变。用 `experience-*.json` 检查 17 → 27 → 22 点经验、重启时仍为 22 点及清零操作，逐步核对原生数据与客户端包 |
| `essentials-play` | 用默认新手工具包、授权、冷却及重启存档核对物品数量。另测游戏模式、行走速度、禁言、离线邮件和挂机禁拾取。仅在重启测试中临时开启 `disable-item-pickup-while-afk`，结束后按原始字节恢复配置。用 `afk-pickup.json` 核对挂机至少 12 刻期间 3 枚碎片留在地上，解除后一次入包，清理后背包与之前一致。重启阶段的 `commands-restart.json` 检查两人的 10 个邮件名称，以及分别可见 8 个与 0 个工具包名称 |
| `authme`、`authme-legacy` | 分开测试 AuthMe 5.7.0 与 6.1.0 Spigot Legacy 的注册、重连、登录状态和 SQLite 重启读取。带认证的功能组合还检查 `held-initial.json` 和 `held-restart.json`。登录前发出选槽 4 的请求，服务端必须保持槽 0 且不派发选槽事件。登录后客户端应收到槽 0，随后 0 → 4 → 0 的两次切换应分别派发并生效 |
| `cmilib`、`cmilib-1596` | 分开使用 1.6.1.6 和 1.5.9.6 运行独立 API 消费插件。菜单禁拾取时，检查事件设置的延迟至少 20 刻，实体上仍有正延迟。关窗后同一物品入包一次。菜单内校验 CMILib 取消直接 Q、Ctrl+Q 与 F，核对客户端主副手纠正包。另查菜单图标清理不误删原生栈、普通栈和副手物品 |
| `common-stack`、`full-stack` | 七插件组合和加入 EssentialsXChat 的八插件预设 |
| `full-forge` | 在 Forge 版 LuckPerms 下让一个已登录玩家与一个待登录玩家共存，验证注册与登录简写、飞行权限隔离及解锁后转账、私信、传送与聊天 |
| `full-utility` | 使用八插件预设、Bukkit 版 LuckPerms 和锁定的 Clumps、FerriteCore、Jade、ModernFix。首启及重启都要看到四个模组处于严格的维度保护范围，并完成双人认证隔离、权限、传送与转账检查。首次登录后更改测试口令，退出登录、重连和重启后均使用新口令 |
| `authme-negative` | 用 `authme` 准备新目录。缺少或重复插件、删减或更改依赖以及额外依赖分别触发一次失败，逐次检查指定原因并恢复原件 |
| `common-24`、`common-24-repeat` | 分别用 `full-stack` 准备新目录。每个新数据库执行 24 个独立账号注册和重启后登录，每次都验证背包、余额、移动、聊天与命令 |

最后两行中的测试仅在准备时换用表内指定的名称。其余组合的准备和运行使用相同测试名。每次都需要新目录。不要复制任何现实账号、口令、数据库或世界。

### 只装 AuthMe 的命令列表对照

这两个独立用例只从指定的本地缓存取锁定的 AuthMe 和私有运行库，沿用空 Forge、回环地址及新目录检查。它们不加入原有多插件验收矩阵。使用与本次构建匹配的缓存，每个目录单独确认 Minecraft EULA。

```powershell
node plugin-bridge/test/prepare.mjs $forge .work/auth-only authme-only plugin-bridge/downloads
node plugin-bridge/test/prepare.mjs $forge .work/auth-legacy-only authme-legacy-only plugin-bridge/downloads
# 阅读并同意 Minecraft EULA 后，在各自测试副本中确认
node plugin-bridge/test/common.mjs .work/auth-only authme-only
node plugin-bridge/test/common.mjs .work/auth-legacy-only authme-legacy-only
```

两轮启动均要求仅启用一个插件，`PlayerCommandSendEvent` 的监听、派发、取消和失败计数均为零。首轮检查首次进入、注册、退出和重新登录，重启后验证旧账号登录。每个阶段恰好收到一份命令列表，另发原生 `/list` 核实执行是否获准。记录存入 `test-results/authme-only-initial.json` 和 `authme-only-restart.json`，只含阶段、计数和布尔结果。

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

`safe-stop.mjs` 的成功路径只使用内置 `soilsafestop`。脚本验证玩家、OP、`execute` 和插件控制台代发均被拒绝，覆盖有人时拒绝启动、重复启动、手动撤销、被拒绝的登录、未握手连接与正常进服。另一个测试让异步预登录监听器暂时等待，客户端先断开，确认服务端在监听器返回前仍拒绝启动停服。每次接受启动前都会修改测试规则，进入等待后立即从 `level.dat` 读取新值，不用额外的保存命令。最后一次启动等待后，让一个真实的 Bukkit 异步任务保持运行。从任务进入起再经过至少 65 刻且满 3.1 秒，状态仍须为 `waiting`，快照为 `running`，类型为 `BUKKIT`，且任务编号须与测试插件取得的句柄一致。释放工作线程后，它直接提交的下一刻同步回调必须在停服前执行一次。核对回调、停服、停用和运行时关闭的顺序与唯一性，要求进程正常退出。第二组还校验 Forge 版 LuckPerms 5.4.102 的文件哈希、权限处理器及玩家退出前的授权与撤权。结果写入各自的 `test-results/safe-stop.json`。这项功能测试不能证明所有第三方工作线程都会正常退出。

桥接层构建中的 `ScheduleTest` 还会占住一个测试工作线程，分别验证已提交的 Bukkit 工作、已到期的 Paper 任务、未来定时器、周期任务取消和返回主线程的回调。另用会抛异常的线程工厂验证提交失败后任务不会留在队列中，重建线程后也不会执行。另验证停服确认期间拒绝新任务、保留到期定时器、撤销后只恢复一次、取消后不再恢复。多个定时器重挂失败时，保留首个拒绝信息并优先传播严重错误。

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

### 常用插件的菜单

在各自独立的测试目录运行现有 `cmilib`、`cmilib-1596`、`essentials-play` 组合。前两组用公开 CMILib 创建锁定按钮，检查物品标签、点击回调、取消、客户端纠正和关闭后的释放。等待点击附带的清理任务结束后，向 15、16、17 号槽各放 3 个石头，分别带原生数据及菜单标记、仅带菜单标记、无标记。关闭回调应仍能看到 16 号槽的标记，清理后只有该槽为空。副手持有 2 个带独立标签的石头，清理后仍要保留原数量与标签。普通插件整包读取、读取 15 号槽和直接调用 CMILib 扫描入口都应被拒绝。启动和重启分别保存 `test-results/gui-initial.json` 与 `test-results/gui-restart.json`。这些用例不包含 CMI 本体。

`essentials-play` 先验证未授权不能打开 `/disposal`。授权后把 4 块玻璃从下栏移到上栏，客户端故意省略预测的槽位变化，服务端必须自行同步。再检查重开为空、无额外掉落、背包恢复和撤权后拒绝，独立证据为 `test-results/disposal-gui.json`。

### CMILib 物品语言文件

在 1.5.9.6 和 1.6.1.6 的已锁定原件上，即使配置了 `LanguageDownload: false`，仍可能出现独立的物品翻译请求。适配器只处理上游的 `items_CN.yml`、`items_ES.yml`、`items_RU.yml` 三个固定地址。连接超时为 1 秒，单次读取超时为 1.5 秒，响应上限为 2 MiB。只有收到完整的非空 HTTP 200 响应后才把输入流交回下载器。请求缓慢时可能无法取得翻译，上述时间并非整次请求的总时限。

`LifecycleTest` 使用本地模拟连接复测超时、部分响应、中途断流、空内容、长度不符、已知和未知长度超限及正常返回。检查响应失败时已有文件未被截断，目录没有多余文件，其他地址仍使用原始流。实服分别运行 `cmilib`、`cmilib-1596` 和 `full-stack`，检查首启、重启及工作池退出。外网不可用时不得把下载错误当成翻译已安装。磁盘写入失败、上游提供的语义错误和无长度响应在正常结束前已缺少数据的情况无法由此检查保证。

### 翻译刷新中断和恢复

用 LuckPerms Bukkit 5.5.103 原件，保留 `auto-install-translations` 默认值。删除测试数据前先备份，优先使用新建目录。等服务端就绪且 `plugins/LuckPerms/translations/repository/` 中出现 `.soil-translations-*.part`，执行 `save-all flush`，收到确认后执行 `stop`。检查进程退出、旧缓存和时间戳，并确认没有遗留的临时文件。重新启动同一份存档，等自动更新完成，核对语言文件和状态文件，再启动一次确认缓存命中。可用 `-Dsoil.plugins.disableLuckPermsTranslationsAdapter=true` 做上游行为对照。该选项只停用适配，不关闭翻译。

### 关服时的版本查询

EssentialsX 的[版本检查](https://github.com/EssentialsX/Essentials/blob/2.21.2/Essentials/src/main/java/com/earth2me/essentials/updatecheck/UpdateChecker.java)会等待另一个异步任务返回。如果服务端在这个任务执行前关闭，调度器会撤销排队任务。原来的等待不会响应中断，导致工作池退出超时。两个锁定版本现在保留上游查询、结果与异常，在工作池关闭时允许中断等待。

`LifecycleTest` 让一个永远没有返回值的请求占用真实调度器，检查停用与关闭后没有残留工作线程、伪造结果或超时日志。另测正常结果和失败原因。常用插件及基础回归都将异步任务关服超时列为失败条件。

本地实验分支还模拟了更新等待与网络读取同时占满异步工作池的情形。只有在 Soil 插件工作线程执行已适配的等待时，调度器才将该池的核心线程数临时增加 1。重叠等待共享这一个额外名额，最后一次等待结束或失败时还原。测试要求另一个插件的任务在更新结果返回前完成，并检查重叠等待、结果、异常及容量恢复。模拟首次补线程失败时还会检查原始异常、已排队的任务、上游查询和下一次补偿。Bukkit 与 Paper 入口分别检查工作线程不会继承提交者的线程局部变量。测试不依赖外网，也不能保证其他慢请求不会占满线程池。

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

`authme` 与 `authme-legacy` 在 `test-results/auth-commands-initial.json` 和 `auth-commands-restart.json` 中记录各阶段的命令包序号和固定名称计数。检查每次连接的第一包，以及注册、授权、登出、重新认证、重连和重启后的变化。锁定时 `login` 和 `register` 连同常用别名、带前缀名称共 10 个，`logout`、原版 `trigger` 和 EssentialsX 的 `ping`、`balance` 均不可见。解除锁定后恢复 `logout` 和 `trigger`，授权后 `ping`、`balance` 各有 12 个名称。这里的计数只覆盖指定命令，不包含玩家输入和口令。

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
node plugin-bridge/test/integration.mjs .work/soil-regional regional returning
```

本地实验分支在 `regional` 结果中增加 `menuPreview`。第一次区域回复延迟到关窗且重开同一库存之后才释放，旧请求必须取消一次，新窗口仍为 1 枚碎片。新请求只能交付一次，更新为 42 枚。测试根据插件记录、区域任务记录和客户端收到的真实窗口包共同判断。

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
| `worldedit` | `worldedit` | 指定 WorldEdit 适配器。`slashCommandProof` 先检查 `//set glass` 被取消、`//set stone` 改写为 `/list`、普通 `/list` 通过，原选区两格均未改动。再执行正常编辑，核对原版箱子撤销、掉落物和混合选区中含模组物品的箱子 |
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

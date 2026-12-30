# RegionForge 0.5.9 运维说明

本文对应 Soil 0.5.9 和可选兼容层 0.1.5。实测范围见[开发交接](PROGRESS.md)和[验证记录](VALIDATION.md)。[E5 实测](SERVER-TESTING.md)及[离线图表](E5.html)记录的是早期开发构建，不能据此承诺本版本在 60 人负载下的表现。0.5.8 的记录见[旧版实测](SERVER-TESTING-058.md)。

## 第一次开服

使用 64 位 Java 17。Windows 脚本依次检查 `JAVA17_HOME`、`JAVA_HOME`、Minecraft 运行环境、常见安装目录及 PATH。Linux 依次使用 `JAVA17_HOME`、`JAVA_HOME`、PATH。内存参数在 `user_jvm_args.txt`，默认初始 1 GiB、最大 4 GiB。

| 操作 | Windows | Linux |
| --- | --- | --- |
| 下载或补齐运行库 | `start.bat --install` | `sh start.sh --install` |
| 只校验运行库 | `start.bat --verify` | `sh start.sh --verify` |
| 正常启动 | `start.bat` | `sh start.sh` |
| 跳过 RegionForge 注入 | `start-forge-only.bat` | `sh start.sh --forge-only` |

便携包使用随附的运行库清单和安装工具。网络中断后可重试，下载缓存位于 `.regionforge/`。安装与校验不会启动世界。首次开服请阅读 [Minecraft EULA](https://aka.ms/MinecraftEULA)，同意后自行把本目录的 `eula.txt` 改为 `eula=true`。交付包不保留测试服的同意状态。

出厂使用普通生存世界，绑定 `127.0.0.1:25565`，`online-mode=true`。需要其他电脑连接时，先停服，在 `server.properties` 中把 `server-ip` 改为所需网卡的本机地址，留空会监听所有可用接口。请按使用场景限制网络访问并配置白名单。默认关闭 RCON、查询和局域网广播，启动器不会为你开放系统端口。

## 模式怎样选

关闭时先阻止新任务进入独立时钟，再取消待处理任务。模组收到结束通知后仍可查询状态。若此时发起另一条模式切换命令，该命令返回 0 并提示本次没有更改。等原命令返回后才可再次切换。`regionforge status` 的 `changingMode` 表示正在切换，`modeRejected` 是本次开服内拒绝嵌套切换的次数。

控制台直接输入下列命令，游戏里加前导斜杠。查看运行情况需要权限等级 2，切换模式和操作目的地队列需要等级 4。切换不修改磁盘配置，重启后以配置文件为准。

| 命令 | 行为 |
| --- | --- |
| `regionforge nearby` | 查看命令所在区块及原版刷怪距离检查通过的人数。管理台可用 `execute positioned 8 100 8 run regionforge nearby` 指定位置。不会加载目标区块。结果不包含光照、生物密度等其他生成限制 |
| `regionforge cpu` | 查看 JVM 可用逻辑处理器数、区域线程上限和两个时间窗内的实际平均占核 |
| `regionforge status` | 查看保护原因、分项计数和最近最多 100 个服务端 Tick 的耗时分位数 |
| `regionforge health` | 分别查看最近 100 和 1,200 个完整开刻间隔、实际 TPS 和事件内耗时。刚开服时使用已有样本，尚无完整间隔时显示 collecting |
| `regionforge regions` | 分别列出最近 60 秒有直接世界更新的区域，以及活动中或最近结束的独立时钟。每类最多列 8 条 |
| `regionforge auto` | 重新应用启动配置与模组审查结果。不会绕过保护或启用磁盘中禁用的开关 |
| `regionforge safe` | 暂停维度、实体、方块回调、机器并行和内置的熔炉、营火与物品任务，并恢复原版实体跟踪、同步数据查询和生物选目标逻辑。恢复原版区块发送顺序和压缩参数。可保留区块解码、计划刻准备、跟随玩家或普通实体的任务及模组主动提交的方块实体和纯数据任务 |
| `regionforge off` | 关闭并行派发，使尚未提交的独立时钟任务失效。已在解码的缓冲区可完成，普通区域 API 仍可串行运行 |
| `stop` | 正常保存和停服。确认日志包含全部维度已保存。若有独立模组任务拒绝退出，会记录警告并禁止其提交 |

`off` 不能撤销 JVM 已经应用的 Mixin。若启动阶段发生冲突，停服后使用 `sh start.sh --forge-only` 或 `start-forge-only.bat`。此方式在启动时设置 `-Dregionforge.bypass=true`，不注册 RegionForge 注入、命令或线程池。Forge 仍能识别模组元数据，并照常加载其他模组。

## 集体传送前怎样准备区块

有活动坐标时，提前几秒执行下列命令。需要权限等级 4。坐标为绝对方块坐标 X、Z，用命令来源的当前维度。下例中的第一个目标在主世界，第二个目标在下界。请分别在相应维度检查结果。

```text
regionforge prepare add 640 -320
execute in minecraft:the_nether run regionforge prepare add 80 -40
regionforge prepare status
regionforge prepare check 640 -320
execute in minecraft:the_nether run regionforge prepare check 80 -40
```

收到 `QUEUED` 后还要等 `ready=true`。每个目标都就绪后，再用原来的传送命令或插件传送玩家。准备过程可能生成新区块并启动附近的实体与方块更新，不能保证落脚安全。先检查坐标、地面和目标维度。传送前临时准备也要等待加载，建议在倒计时期间完成。

- 每个维度内按区块去重。整服同时保留至多 16 个目标，含等待和正在释放的目标。每 4 刻最多启动一个，并发加载最多 2 个。目标区块需要完整处于世界边界内。
- 加载超时为 600 刻，就绪后最多保留 1,200 刻。20 TPS 时分别约 30 秒和 60 秒。若出现 `FULL`、`failed` 或 `timedOut`，请检查目标，分批处理，重新确认就绪。
- 传送完成后执行 `regionforge prepare clear`，它会清理全服所有维度的准备队列。排队项立即取消，已持有的票据保留 40 刻，再逐刻释放。待 `draining=0` 后确认 `releaseErrors=0`。多个管理员共用此队列，清理前请相互确认。
- `regionforge off` 和关服会立即撤销本功能的票据。既有玩家加载、模组票据和原版 `forceload` 记录不受影响。原版卸载与存盘仍需时间。

## 批量传送、随机刻与存盘

下表六项在 `config/regionforge.properties` 中都默认为 `true`，旧配置缺少的项也取默认值。修改后重启。它们只在 `auto` 模式、仅安装 Forge 和区域核心时可用。进入 `safe` 或 `off`、加载插件兼容层或其他模组后均不启用，信任名单不能解除此限制。请在存档副本上逐项调整，先记下诊断值，再比较同一进程中操作前后的差值。切换模式不会清零累计次数。

| 开关 | 控制台命令 | 怎么判断 |
| --- | --- | --- |
| `arrival-holds` | `regionforge arrivals` | `candidates` 为本刻候选数，`held` 为当前持票数，`accepted` 和 `released` 为累计成功次数 |
| `random-tick-index` | `regionforge randomindex` | 同时需要 `parallel-random-ticks=true`。看 `indexHits`、`indexProbes` 和 `mismatches` |
| `uniform-section-writes` | `regionforge packing` | `active` 表示允许检查单一状态段，`uniform` 是确认单一的次数，`mixed` 是未通过该检查的次数 |
| `mixed-section-writes` | `regionforge packing` | `encoding` 表示允许优化普通编码。看 `converted` 和 `compacted` 各自的增量 |
| `parallel-region-flush` | `regionforge writes` | `writeBatches` 和 `chunksWritten` 统计并行批次及批内条目，`writePeak` 为同时工作的写入通道峰值 |
| `paced-autosave` | `regionforge autosave` | `saveScans`、`saveChecks`、`saveWrites` 分别统计快照、检查和写入，`savePending` 是当前待查坐标数 |

### 诊断区块段编码

两项编码开关相互独立。要完全恢复原版编码，请同时将两项设为 `false`。只关闭单一状态检查时，`active=false` 与 `encoding=true` 可以同时出现。`uniform` 和 `mixed` 不再增长，另两个计数仍可能增长。只关闭 `mixed-section-writes` 时，`mixed` 仍可增长。

- 主线程只处理原版方块状态容器和注册表。能确认整段只有一种状态时只写调色板。调色板中残留未使用的其他状态也会转入普通编码。
- `converted` 记录临时编号转换次数。4,096 格的原编号均在 0 至 255 时，按原版遍历顺序首次遇到每个编号才调用原转换器，其后复用结果。条件不符时原样交给原版转换。
- `compacted` 记录 4 位打包次数。输出恰好为 4,096 格、每格 4 位时写为 256 个长整数，其他位宽沿用原版。转换和打包分别判断，同一段可能命中两项，不能相加计算区块数。生物群系、网络压缩和存档格式保持不变。

### 传送与随机刻

同一刻至少 4 个不同的合格目的地区块才触发自动持票。目标必须在当前有效维度的世界边界内，已由 `prepare` 准备就绪的目标不重复持票。最多保留 16 个，满 60 刻后每刻释放一个。进入 `safe` 或 `off` 会清理自动票据，手动准备队列按上节规则处理。注册出错时会尝试撤销可能已加入的票据，失败项不计入成功次数。无错误时应满足 `held = accepted - released`。`failed` 或 `releaseErrors` 增长后，本次运行停用自动持票。

随机刻索引在主线程检查原版区块段。`randomTickSpeed` 为 1 至 512 时，只有全部抽样位置都确定不触发方块或流体随机刻，才可按原版推进位置种子并跳过整轮查询。主线程单点改动只增加可能触发更新的标记，其他线程改动使索引页失效。索引失效或有任一位置无法确认时，从原种子走原版流程。前 256 次命中和此后命中总数为 1,024 整数倍时复核，发现差异即停用索引。

### 同步写盘与提前存盘

区域文件并行写入要求 `server.properties` 中的 `sync-chunk-writes=true`、至少两个有效工作线程和同批至少两个区域文件。`active=true` 只说明当前允许尝试并行。删除、共享同一份 NBT 或坐标不符的条目仍按原版处理。每批最多 32 项，同一文件始终串行。通道数包含原 I/O 线程，最多为工作线程数与 4 中的较小值。提交异常时，每条通道只能被认领一次，全部完成后按原提交顺序通知结果。`writeInline` 统计由原 I/O 线程接手的额外通道，关停期间也可能增长，无需手动重放。除关闭线程池时的正常拒绝外，提交、写入或结果通知出错会计入 `writeErrors` 并停用后续并行写入。

主线程按每 6,000 刻一个周期检查主世界可见区块。在第 400 刻开始首轮检查。第 1,650 和 4,800 刻若上一轮已结束，就再取一次快照。超过 65,536 个区块坐标时跳过该轮，每刻最多检查 48 个。首轮每刻最多写 3 次，后两轮最多 2 次。预算分别为 1.5 和 0.9 毫秒，已经开始的单次原生写入可能超过预算。第 5,950 刻起丢弃未处理的坐标，保留原版定时存盘。`save-off` 期间暂停提前写入并丢弃待查坐标。`savePeak` 是每刻提前写入的峰值。`middleScans` 增长而 `middleWrites` 不变可能只是中段检查时区块已干净。`saveErrors` 增长后本次运行停止提前存盘。

若出现票据或存盘错误，或 `mismatches` 增长，保留日志和备份，在隔离副本用 `regionforge safe` 缩小范围。正常关服用 `stop` 并等待全部维度保存。强制存盘的耗时独立于活动阶段的 TPS，需单独计时。不要为压低耗时关闭看门狗或强制结束正在写盘的进程。

## 单独测量一次活动

先执行 `regionforge health mark`，记下返回的数字。活动结束后执行 `regionforge health since <数字>`，用实际值替换尖括号及其中的文字。响应涵盖标记后已完成的开刻间隔。长时间观察时，把每次返回的新 `cursor` 用于下一次查询，减少重复计数。

历史最多保留 1,200 个完整间隔。建议每 5 到 10 秒取一次。尚未完成一个间隔、标记过期或跨过缺口时，命令会报错。重启后必须重新标记。记录时保留 `samples`、`intervalMax`、`intervalOver100` 和 `workMax`，以便区分平均 TPS 与单次卡顿。命令在本服权限等级 2 即可使用，不清空其他管理员的记录。

## 集中进服时怎样排查

0.5.7 修复了同时新建登录连接时，多个网络线程访问同一个原版随机数源而导致断线的问题。只在登录监听器构造时同步那一次取值。正常启动就会应用这个修复。使用 `--forge-only` 跳过全部注入时，修复也会跳过。它与下方可选的分批放行是两项独立改动。

先保留默认值 `login-approvals-per-tick=0`，在控制台执行 `regionforge logins` 和 `regionforge health`。前者报告这次启动以来的等待情况，后者用于查看最近 100 刻和 1,200 刻的实际停顿。若首批同时进服会产生较长的单刻，可以停服备份，在 `config/regionforge.properties` 的原有配置项上改为 `1` 或 `2`，重启后用相同的一批玩家比较。每次只改一项。玩家等候时间可能变长，区块生成、传送和存盘造成的卡顿也可能仍在。

| 输出 | 含义 |
| --- | --- |
| `rate`、`capacity` | 每刻最多完成多少个额外等待任务和队列上限。配置范围 0 至 16，0 表示关闭。上限取 128 与 `40 × rate` 中的较小值 |
| `pending`、`peak` | 当前排队数和历史最高排队数 |
| `queued`、`released` | 累计排队数和已完成等待的连接数。其他 Forge 处理器以及插件仍可拒绝登录 |
| `departed`、`stopped` | 等待时已断开或任务已结束的数量，以及停服时清理的数量 |
| `overflow`、`errors` | 满队列时跳过额外等待的数量，以及连接状态检查失败次数。后者也会完成等待并消耗本刻名额 |

队列在 Forge 协商阶段插入一个等待任务，服务端线程每刻开始时按入队顺序完成。已离开的连接不占本刻名额。队满时新连接继续按常规流程协商。即使关闭分批，所有原有登录检查仍然生效。此功能不能替代白名单、人数限制或网络限流。`rate` 不限制每刻最终进入世界的玩家数，慢速协商可能在稍后同一刻完成。

`enabled=false` 时不会启用分批。运行中的 `safe`、`auto` 和 `off` 只改变并行调度策略，分批参数要重启才会生效。需要回退时改回 `0` 并重启。

## 插件权限与计划关服

[玩家负载图表](PLAYERS.html)分开显示短窗口和进服阶段的数据。测得 20 TPS 仍可能出现单次长刻。先用 `regionforge health` 确认发生在登录、集体传送、稳定活动还是保存阶段，再决定是否调整。切换权限方案时，先备份存档和插件数据，逐条验证普通玩家的允许与拒绝。两种 LuckPerms 版本不能同时安装。具体选择见[互通说明](../plugin-bridge/INTEROP.md)。

如有大量玩家刚刚退出，检查控制台中是否有待处理的权限或命令列表更新。E5 历史记录中的一次 Forge 版 LuckPerms 测试在世界保存后又等了 60 秒，并报告工作线程超时。关服前停止新连接，等待玩家退出，用 `list`、`soilplugins channels` 确认在线人数与桥接消息均已清空，执行 `save-all flush` 并等到保存完成。后一个诊断命令仅适用于安装了插件兼容层的服务端，无法查询第三方插件自身的任务队列。

选装 [SoilQuietStop](../plugin-bridge/examples/quietstop/README.md) 后，可在控制台执行 `soilquietstop start`，让空服继续运行至少 60 刻和 3 秒，再请求普通关服。等待中可执行 `soilquietstop status` 或 `soilquietstop cancel`。新预登录或加入会取消请求，端口依然开放。未安装该插件时可手动留出等待时间，确认人数后执行普通 `stop`。务必检查保存日志、线程错误与进程状态。
## 怎样看占用了多少个逻辑核

在有玩家活动时执行 `regionforge cpu`。首行的 `visible` 是 JVM 可见的逻辑处理器数，可能受启动参数或容器限制。`regionLimit` 是区域线程池上限。两者都不表示实际占用。

每行用累计 CPU 时间之差除以实际流逝时间。1.000 表示在该窗口内平均使用了一个逻辑核的时间。线程可被系统调度到不同核心。这个数字不能指出使用了哪颗核心，也不能表示瞬时峰值或可容纳的人数。

| 字段 | 读法 |
| --- | --- |
| `jvmCores` | 整个 JVM，包含下列线程以及垃圾回收、编译、网络和其他模组线程。不要再与各项相加 |
| `mainCores` | 服务端主线程。接近 1 时，先检查开刻间隔、主线程任务和耗时分位数 |
| `regionCores` | 全部区域工作线程合计。例如 4 条线程合计 0.160，表示平均使用 0.160 核 |
| `clockCores`、`dimensionCores`、`decodeCores` | 独立时钟、次维度和区块解码线程各自合计 |
| `targetSeconds`、`elapsedMs`、`samples` | 目标秒数、实际覆盖毫秒数、完整采样间隔数 |

采样在服务端开刻时进行，最多每秒一次，无需开放远程 JMX。目标窗口是 5 秒和 60 秒。历史充足时取覆盖目标时长的最短一段，卡顿可能延长间隔。刚启动时先显示已有历史，尚无完整间隔时显示 `collecting`。切换模式后旧样本仍在窗口中，比较时请先让同一负载稳定运行超过对应时长。

单项计数器不可用、缺失或回退时，该项显示 `na`。操作系统的 CPU 计时精度和三位小数的舍入会使轻负载短窗显示 0.000。请结合长窗及 `regionforge status` 中的任务增量判断线程是否执行过更新。

## 怎样阅读状态

**先看当前许可，再看实际工作量。** 两次查询之间的计数差代表这一段时间做过的工作。历史峰值从本次进程启动起累计，切换模式不会归零。

| 字段 | 解释 |
| --- | --- |
| `dimensions`、`worldPeak`、`workerTicks` | 维度调度决策、同时在执行的维度峰值和次维度更新总数。主世界保留在服务器主线程 |
| `fastTracking`、`trackingEmpty`、`trackingMounted` | 允许实体跟踪优化、跳过空乘客枚举的次数、仍按原版枚举乘客的次数。超出视距上限时不进入这两项计数 |
| `adaptiveDispatch` | 当前是否允许按耗时选择实体执行方式。未开启时仍按配置阈值分派符合条件的批次 |
| `serialSamples`、`parallelSamples` | 串行、并行各自参与比较的真实批次数。每一批只执行一次 |
| `serialChoices`、`parallelChoices` | 比较结束后选择各执行方式的累计次数，包括重新采样的结果 |
| `serialRuns`、`parallelRuns` | 选定后按该决策实际执行的批次数，不含采样和未达门槛的批次 |
| `preparedCounts`、`preparedHealthy`、`preparedChecked` | 是否启用解码线程预统计、校验健康状态、首批已经逐项核对的命中数。校验不一致会停用至重启 |
| `preparedPeak`、`preparedOffered` | 同时处理有候选数据的解码任务峰值、成功提交或复用频数表的次数。峰值不是 CPU 占用 |
| `preparedMatches`、`preparedMisses`、`preparedUsed`、`preparedErrors` | 逐字确认命中、查表未命中、实际采用和预统计异常的次数。已采用次数包含在 `paletteFast` 中 |
| `heightHealthy`、`heightAirChecked`、`heightAir` | 空地形区块核对是否通过、已按原版核对数量、只创建所需零高度数组的次数。首批 128 个候选有一处不一致就停用，重启前不再尝试 |
| `storedHeights`、`heightSkips`、`heightRequests` | 读取已有高度图后跳过空集合扫描的开关、累计跳过的区块数、仍需原版补全高度图的次数 |
| `paletteCounts`、`paletteHealthy`、`paletteChecked` | 区块段计数合并是否启用、校验是否正常、已对照的区块段数。前 128 段使用原表校验，差异会关闭优化至重启 |
| `paletteFast`、`paletteKeys`、`paletteFallback` | 合并的区块段数、写回原表的不同编号总数、出现较大编号等情况转为原表的次数。单一方块的区块段不参与 |
| `drySections`、`dryChecked`、`dryHealthy` | 是否启用无流体区块段筛选、已比对范围数和核对状态。前 128 次逐格读取确认，出现差异时停用至重启 |
| `dryVolumes`、`dryRegional`、`dryBlocks`、`dryFallback` | 确认为空的范围数、其中区域线程处理的次数、跳过的方块位置数和回到原流程的次数。与空表后处理分别统计 |
| `borderSearch` | 跨区块查找当前是否可用。移动和脚下支撑各自受原有开关与健康状态约束 |
| `movementBorder`、`supportBorder` | 移动和支撑查找涉及多个区块的命中次数。已计入对应的 `movementFast` 和 `supportFast`，不可重复相加 |
| `movementBorderVerified`、`supportBorderVerified` | 两项各自与原版核对的次数，最多 128 次。单区块查找有自己的计数。核对期间仍采用原结果 |
| `movementBorderHealthy`、`supportBorderHealthy` | 对应的边界查询是否保持一致。发现差异后停用该项跨区块查找，重启前切换模式也不会恢复 |
| `movementLookup`、`movementVerified`、`movementHealthy` | 移动时的方块查找是否启用、已比对的候选数及核对状态。前 128 次使用原结果，发现差异立即停用至重启 |
| `movementFast`、`movementRegional`、`movementEmpty`、`movementFallback` | 简化查找次数、其中由区域线程完成的次数、其中没有方块碰撞的次数，以及不能确定时使用原查找的次数 |
| `watchDelta`、`watchStayed`、`watchShifted` | 是否启用增量更新、累计跳过整片视野检查的原区块内移动次数、累计按视野变化更新的相邻区块移动次数 |
| `watchChanged`、`watchSkipped` | 累计交给原逻辑处理的进出视野区块数和略过的无变化区块数。均为服务端检查数，不能当作网络发包数 |
| `supportLookup`、`supportVerified`、`supportHealthy` | 是否开启脚下支撑查找、已与原查找逐项比对的次数和核对状态。前 128 次候选均返回原结果。任一次不一致时立即停用，直到重启 |
| `supportFast`、`supportRegional`、`supportFallback` | 累计走简化查找的次数、其中在区域线程的次数和因边界或方块形状回到原查找的次数 |
| `fluidFinish`、`dryFinishes`、`regionalDry` | 是否允许缩短空流体表处理、累计命中次数和其中在区域线程上的次数。仍会检测流体和施加水流 |
| `walkNeighbours`、`walkHealthy`、`walkVerified` | 步行查路预筛是否允许、比对是否一致及已比对数量。每次开服先核对 128 次可优化的检查，发现差异后保留原版并关闭预筛，直到重启 |
| `walkFast`、`walkRegional`、`walkFallback` | 实际走快速检查的次数、其中由区域线程完成的次数，以及因边界或不支持的状态等退回原版的次数 |
| `spawnFilter`、`spawnBuilds` | 刷怪玩家预筛是否获准启用、所有维度累计的索引构建次数。人数或执行线程不符合条件时仍使用原版查找 |
| `spawnAny`、`spawnLists` | 已筛选的存在性查询和列表查询数。前者遇到首位符合条件的玩家就能返回 |
| `spawnExcluded` | 从候选列表排除的总人数，包含原版可能提前返回而根本不会访问的玩家。不能据此推算实际节省的比较次数 |
| `trackingAbsent` | 超出视距且确认该连接没有配对，因而省下的解绑检查次数。记录尚未建立、可能存在配对或哈希冲突时仍交给原版 |
| `liveGuard` | `open` 表示相关模组条件允许，`partial` 表示只允许部分实时更新。两者仍需通过配置、负载和对象类型检查 |
| `regionforge compat` | 先显示实际模组集合和注入状态，再逐项列出尚未审查的模组 ID。`clear` 表示当前项通过模组审查，实际运行情况还要查看状态和计数变化 |
| `regionforge player 玩家名` | 查看当前连接的维度、区块、区域与累计区域步数。`routeVersion` 在换区块或重新绑定时增加 |
| `residentCount` / `residentSteps` | 正在维护的常驻任务数和累计发布步数，含玩家定时器与营火。不能换算成整服 TPS |
| `residentStale` / `residentErrors` | 已丢弃的迟到结果和执行异常。跨区后旧结果被丢弃是预期行为，异常持续增加需排查 |
| `campfireActive` / `campfireSteps` | 营火计时登记数和已应用进度。`campfireWaits` 记录未等到下一步的真实访问次数 |
| `entityPeak`、`animalTicks`、`villagerTicks`、`itemTicks`、`fallingTicks`、`orbTicks` | 同一维度内实体分组的并发峰值与各类实际回调次数。`ownerActors` 计数回到维度线程的整次访问 |
| `poiOwnerCalls`、`poiDistanceHits` | 村庄兴趣点操作交回维度线程的次数，以及在旧版回退路径中复用距离结果的次数 |
| `poiSettledReads`、`poiPendingReads` | 由工作线程直接读取已稳定的距离图、因距离图仍有待处理更新而交回维度线程的次数。正在更新的查询同时计入 `poiOwnerCalls` |
| `ownerBatching` | 区域回调是否配置为分批唤醒。该字段显示启动配置，实际并行还受运行模式、负载和模组保护限制 |
| `ownerCalls`、`ownerRounds`、`ownerBatchPeak` | 实体阶段交给世界线程的请求数、独占处理的轮次及单轮最多处理的请求数。两个状态快照之间的请求增量除以轮次增量，可得每轮平均请求数。没有新轮次时不计算。峰值从开服起累计 |
| `leaseChunkHits`、`leaseChunkMisses` | 在同一次对象回调且未发生交接时复用完整区块、需要返回可见区块表检查的次数。关闭该功能时两个计数不再增加。未命中不代表需要读磁盘 |
| `callbackPeak`、`blockCallbacks`、`fluidCallbacks`、`circuitCallbacks` | 计划刻回调的分组并发峰值与真实重力方块、水流、红石回调次数。`blockTicks`、`fluidTicks` 单独统计队列准备 |
| `randomPeak`、`cropTicks`、`soilTicks`、`grassTicks` | 植被随机刻分组峰值和回调次数，生长概率及事件结果仍由游戏与 Forge 决定 |
| `hopperTicks`、`hopperTransfers`、`hopperBuffered` | 实体机器阶段中的漏斗更新、成功执行的搬运周期，以及在屏障处交回世界线程的通知。一次周期可同时输出并吸入，计数不等于物品数 |
| `trackingBuilds`、`trackingVisits`、`trackingSkips` | 实体跟踪表的重建次数、玩家移动时的访问次数、排除的远处检查次数。计数增长只证明路径被使用，需用同负载下的响应时间判断收益 |
| `blockEntityClocks`、`blockJobs` | 是否接受绑定到方块实体的纯计算，以及未完成数量。它们不会把机器本身的更新移到工作线程 |
| `blockJobCommits`、`blockJobRetired`、`blockJobRejected`、`blockJobErrors` | 回调完成、失效或取消、容量拒绝、异常次数。拆换机器时旧任务应失效 |
| `blockPages`、`blockPageLive`、`blockPageReused` | 方块状态缓存开关、有效页数、有效页中有过命中的页数。后两项随淘汰、方块变动及模式切换减少 |
| `blockPageLimit`、`blockPageExpanded` | 配置的页数上限与扩大容量是否正在生效。切换到 safe 或 off 时，旧页清空，上限仍表示配置值 |
| `blockPageCreated`、`blockPageEvicted`、`blockPageLimited` | 累计建页、轮转淘汰有效页、当刻额度耗尽次数。频繁写入的区块段可能没有收益 |
| `centerFirst`、`orderedTransfers`、`orderedChunks` | 落点优先是否生效、已重排的远距传送人次、访问目标区块的次数。实际发包还取决于区块可用性 |
| `entityClocks`、`entityJobs` | 普通实体时钟的实际开关与尚未完成的任务数。仅统计模组显式提交给普通实体的工作 |
| `entityJobMoves`、`entityJobCommits`、`entityJobRetired` | 累计交接、成功提交和已取消或失效的任务。一次实体移动可交接多个任务 |
| `entityJobRejected`、`entityJobErrors` | 因容量受限而拒绝的请求及计算或提交异常。检查调用模组的取消、重试和回调耗时 |
| `poiRetryDraws` | 村民搜索工作站时在当前区域取得重试随机数的累计次数。与工作站是否成功认领无关 |
| `fastPacketCompression`、`fastPackets`、`fastPacketBytes` | 快速压缩策略、选中包数、压缩前原始字节数。仅原版网络编码器，额外模组或 safe、off 会关闭。设置 `fast-packet-compression=true` 后重启启用，默认关闭。请单独监测出口带宽 |
| `smallSectionQueries`、`sectionQueries` | 小范围实体查询的启用状态和累计查询数。范围过大时自动回退。设置 `small-section-queries=false` 后重启可单独关闭 |
| `goalPlayerFilter`、`goalQueries`、`goalExcluded` | 原版生物寻找玩家时的预筛开关、已预筛查询数和排除的玩家人次。后两项均为累计值，排除数量不等于节省的毫秒数 |
| `playerSimulations`、`playerSimulated`、`playerSimErrors` | 玩家多步模拟的待完成数、成功提交数、计算异常数。纯计算抛错会终止该任务 |
| `playerDelivered`、`playerCallbackErrors` | 主线程实际开始的玩家回调数，以及其中抛出异常的次数。已取消且没有开始执行的回调不计入 |
| `machineTicks`、`joinedMachineTicks` | 机器步骤总数，以及其中本阶段内汇合的部分。差值是已应用的独立烹饪步骤 |
| `cookSteps`、`cookWaits`、`cookInvalidations` | 烹饪进度已应用、尚无新进度、状态变化后放弃旧结果的次数。长时间等待会减慢该炉进度 |
| `mergeScans`、`mergedItems`、`mergeMoved`、`mergeFallback` | 参与独立搜索的掉落物、合并中被移除的物品实体、移动后被跳过的源、回到原版扫描的次数 |
| `entityDataIndex`、`indexedEntries` | 前者是开关的实际状态。后者统计运行期间首次加入索引的项，含已卸载实体，不能当作缓存命中数或并行任务数 |
| `clockSteps`、`clockPeak`、`clockPending`、`clockConflicts` | 独立计算步数、同时执行的单元峰值、未完成的任务数，以及因邻接互斥登记等待的次数。同一段等待只计一次，不能与旧版定时重试计数直接比较。一个熔炉任务可推进多个炉子 |
| `clockYielding`、`clockYieldWindows`、`clockYieldExpired` | 当前优先等待的单元数、累计开启次数、累计超时次数。两个邻区反复交替占用时，短暂推迟新工作，给中间单元一次执行机会。仅在反复转交时安排单次超时，单个邻区阻塞不会触发 |
| `clockParked`、`clockTurns`、`clockHandoffs` | 当前等待邻区的单元数、已获准但尚未开始的单元数，以及累计从等待转入可执行的次数。迁移、停用和移除会撤销等待 |
| `chunkDecodes`、`decodePeak`、`decodeInline` | 工作线程解码数、并发峰值、背压时在原 I/O 队列解码的次数 |
| `meanMSPT`、`p50`、`p95`、`p99`、`max` | 主循环最近耗时，单位为毫秒。不同维度可能同时运行，维度耗时不能相加当作整服耗时 |

`regionforge regions` 中的 `root=[x,z]` 表示当阶段连通分组的一个代表单元，`cellChunks` 表示单元边长。区块坐标除以边长后向负无穷取整即为单元坐标。分组会随活动区域合并、拆分，线程名也会变化。`lastMS` 包含该组等待世界操作的时间。单元相邻或任务量不足时，串行执行通常更合适。

## 配置

使用 UTF-8 编辑 `config/regionforge.properties` 后重启。支持文件开头的 BOM。若文件包含空字节，或设置名中夹有 BOM，服务端保留原文件并停用并行功能，修复文件后重启。漏填的键取下列默认值。布尔项只接受 `true` 或 `false`。无效的已知值会记录错误并使用禁用配置，避免因拼写错误放开并发。

| 键 | 默认值 | 作用 |
| --- | --- | --- |
| `enabled` | true | 总开关 |
| `login-approvals-per-tick` | 0 | Forge 登录协商的额外等待任务，每刻放行 0 至 16 个，0 关闭。参阅上面的集中进服排查 |
| `fast-tracking` | true | 只在自动模式且仅装 Forge、RegionForge 时生效。跳过超出视距的范围计算和无乘客时的遍历。保持原有网络线程与可见性判定。加入其他模组即停用，信任名单无法覆盖此限制 |
| `workers` | 0 | 0 取 JVM 可见处理器数的一半，限制在 1 至 8。可手工设 1 至 32。设 1 关闭区域并行与独立时钟，维度池仍由下面的开关控制 |
| `parallel-dimensions` | auto | `auto` 或 `off`，仅控制维度循环 |
| `dimension-workers` | 2 | 次维度工作线程数，范围 1 至 8 |
| `cell-chunks` | 4 | 基础区域边长，范围 1 至 64 个区块。实体最小边长 8，植被与计划刻回调最小边长 4 |
| `trusted-mods` | 空 | 经服主审查的精确模组 ID，逗号分隔。包含内嵌依赖 ID，不支持通配符 |
| `parallel-chunk-reads` | true | 在最多 4 条工作线程上解压和解析独立内存中的区块数据。外置区块文件沿用原读取流程 |
| `arrival-holds` | true | 为同刻成批到达的目的地区块短暂持票，手动准备队列单独管理 |
| `random-tick-index` | true | 依赖 `parallel-random-ticks`，仅跳过已确认无需随机更新的查询 |
| `uniform-section-writes` | true | 对已确认单一状态的方块段省去编号数组 |
| `mixed-section-writes` | true | 在普通方块段编码中分别优化临时编号转换和 4 位打包 |
| `parallel-region-flush` | true | 同步写盘时允许不同区域文件并行写入，单文件顺序不变 |
| `paced-autosave` | true | 在主世界分批提前检查并保存可写区块，保留原版定时存盘 |
| `scheduled-ticks` | true | 允许计划刻队列准备，同时作为下方计划刻回调的前置开关 |
| `min-queue-size` / `min-batch` | 8 / 256 | 单队列和总批次的准备门槛，范围分别为 1 至 65536、2 至 65536 |
| `parallel-scheduled-callbacks` / `min-callbacks` | true / 64 | 只处理整批均属已支持类别的水流、重力方块或电路。混入其他类别的整批保持原版执行 |
| `parallel-circuits` | true | 允许中继器、侦测器、红石灯对应的计划刻。比较器、活塞、红石粉的连锁通知仍在世界线程 |
| `parallel-random-ticks` / `min-random-ticks` | true / 16 | 原版仍决定区块、坐标、速度和天气。只聚合连续的草方块、菌丝、耕地、小麦、胡萝卜、马铃薯、甜菜和下界疣回调 |
| `entity-ticks` / `min-entities` | true / 8 | 允许符合条件的成年牛、羊、猪、鸡、物品实体、沙砾类下落实体和经验球。Clumps 已加载时跳过经验球。区域更新中，地面行走的声音和 STEP 事件可共用一次世界线程交接。关闭实体并行时沿用原路径 |
| `settled-poi-reads` | true | 仅在区域工作线程持有当前世界的读锁、距离图无待处理项时读取原版距离。图更新、兴趣点票据、区段加载继续由维度线程处理。关闭后恢复上一版带版本校验的区域查询 |
| `spawn-player-filter` | true | 限空 Forge 加 RegionForge、auto 模式、当前维度的 4 至 64 名原版玩家。进入或离开时清空索引，水平任一轴移动超过 8 格时重建。保留原版顺序、旁观者判断和严格小于 128 格的水平距离条件 |
| `local-mob-cap-scan` | true | 自动模式下仅在干净 Forge 服的维度所属线程上按索引遍历原版已有的玩家列表。每次仍读取实时生物数量。前 128 次同原版核对，发现差异则在本次运行中停用。`regionforge status` 的 `capVerified`、`capHealthy`、`capAllowed` 和 `capDenied` 分别表示已比对次数、一致性和此后允许、拒绝的查询次数。`capWorker` 为其中在维度工作线程上的查询次数。查询次数与实际刷怪数量分开统计。 |
| `reuse-spawn-tables` | true | 自动模式下只在空 Forge 加 RegionForge 时启用。Forge 事件仍会派发。只有事件后的刷怪候选及顺序未变时才能复用现有权重表。`tableVerified` 表示已核对次数，`tableHealthy` 表示是否一致。`tableNonempty` 是 `tableReused` 中非空表的次数。 |
| `adaptive-entity-batches` | false | 限空 Forge 加 RegionForge。先遵守 `min-entities` 和全部兼容限制。按负载分组各比较 16 对真实批次，至少赢 10 对且并行每单位权重的耗时中位数低 5% 以上才继续并行。600 刻后重新比较，退出自动模式后清空选择 |
| `prepare-section-counts` | true | 需要自动模式、无额外模组、并行区块读取和区块段计数。解码线程只读取内存中的 NBT。缓存最多 2,048 段，每段最多存 410 个原始长整数和 64 个计数槽。退出自动模式后丢弃缓存。队列满时直接按原流程读入，不在 I/O 线程追加预统计 |
| `skip-stored-heightmaps` | true | 仅无额外模组的自动模式。原版校验并恢复高度数组后，如果没有缺失项，就跳过空扫描。缺失项仍交给原版计算。尚未生成地形且所有区块段均为空气的原版 ProtoChunk 在核对后只创建需要的空数组 |
| `section-palette-counts` | true | 仅无额外模组的自动模式。按首次出现顺序合并区块段内编号 0 至 63 的重复计数，保留原有方块、流体与随机刻判定 |
| `dry-section-filter` | true | 无额外模组的自动模式下，确认扫描范围内各区块段都没有流体时，省去逐格查找。保留 Forge 未加载判断、有流体时的处理和每次查询时的重新检查 |
| `chunk-border-search` | true | 扩展已启用的移动和脚下支撑查找。带外层的搜索范围最多覆盖 2×2 个已加载区块。缺区块、处于世界高度边界或遇到不确定的形状时使用原逻辑 |
| `movement-block-search` | true | 没有其他模组的自动模式下，缩小移动时的方块形状查找范围。与脚下支撑方块搜索分别控制 |
| `chunk-watch-delta` | true | 仅自动模式和无其他模组时，减少原区块及相邻区块移动时的无变化检查。任一水平方向跨两个或更多区块时不做增量处理 |
| `supporting-block-search` | true | 仅自动模式和无其他模组时，对已加载区块的普通满方块缩小查找范围。保留移动、碰撞处理与第二次查找 |
| `empty-fluid-finish` | true | 只在空 Forge 加 RegionForge 时，跳过流体表为空的两次遍历。接触水或岩浆时执行原处理 |
| `walk-neighbour-filter` | true | 仅空 Forge 加 RegionForge。缩减步行寻路同一区块段内的重复相邻检查，保留原版水、火及危险方块处理 |
| `owner-batching` | true | 允许在没有排队写入时连续处理最多 16 个对象。写锁释放后再通知等待的区域线程。关闭后每个对象重新获取读锁，逐个通知已完成的请求。两种模式都由世界线程按队列顺序执行互斥操作 |
| `lease-chunk-cache` | true | 同一个工作回调中最多记录四个已完整加载的区块对象。调用维度线程前和回调结束时清空有效位。不保存未命中、方块状态或跨刻结果 |
| `idle-villagers` | true | 仅限清醒、成年、空闲或休息日程且无床位、职业站点等绑定的无业村民或傻子。交易、危险状态、已就业等按串行处理 |
| `machine-ticks` / `min-machines` | true / 96 | 允许机器更新。门槛仅影响阶段内汇合的批次，独立熔炉不要求凑齐 96 台 |
| `hopper-transfers` | true | 仅接管两端为关闭的原版木桶、没有待生成战利品、物品无标签且属于原版的漏斗。其他运输路径保持原版行为 |
| `independent-tasks` | true | 启用独立时钟和跨刻 API。不会让整个区块脱离服务器主循环 |
| `entity-data-index` | true | 仅限自动模式和无第三方模组的专用服。原版在锁内查找成功后可索引低编号数据项。命中时校验访问器身份并读取实时值，存在写锁、条目缺失或访问器不符时回退。所有写入和网络同步仍由原版处理 |
| `tracking-window` | true | 仅对只装 RegionForge、启用快速跟踪且至少有 64 个跟踪项的地图使用。保留现有观察者和所有玩家，实体越过 8 格缓冲边界时重建 |
| `expanded-block-cache` | false | 扩大方块缓存上限至 2,048 页。仅在方块缓存启用时生效，重启后应用 |
| `block-page-cache` | true | 仅限无额外模组的 auto 模式。主线程累计 512 次未缓存读取后可为原版方块调色板建页，每刻最多 16 页，默认最多 512 页，每页 4096 个引用。区块段内容写入或替换时整页失效 |
| `center-first-transfers` | true | 远距移动前后视野完全分离时，优先访问离目标最近的区块。保持区块集合、视距和原卸载流程。额外模组或 safe、off 关闭 |
| `fast-packet-compression` | false | 在带宽充裕时可单独比较大包的传输时间与流量。额外模组或 safe、off 关闭 |
| `small-section-queries` | true | 只装 RegionForge 时可直接查询至多 24 个区块段。额外模组或 safe、off 关闭 |
| `block-entity-clocks` | true | 接受绑定到原方块实体实例的定时和纯计算请求。上限 512 项。严格保护不影响显式提交，关闭后不影响机器原有更新 |
| `entity-clocks` | true | 允许跟随普通实体的纯数据计算和定时回调，最多 512 个未完成任务。传入玩家时仍由玩家时钟控制。关闭后不影响原版生物更新 |
| `goal-player-filter` | true | 只安装 RegionForge 且同维度至少有 4 名玩家时，对部分原版生物的观察、诱饵和攻击目标查询预筛范围。加入任何其他模组、切换 safe 或 off 均恢复原版判断 |
| `player-clocks` | true | 为在线玩家维护跟随当前连接的区域定时器。关闭后 `afterPlayer` 和 `simulatePlayer` 均返回 `STOPPED` |
| `independent-campfires` | true | 对点燃的普通和灵魂营火计算稳定烹饪进度。配方、掉落、冷却与写盘由世界线程处理 |
| `compatibility-profile` | strict | 可选择 `utility`。只在下表列出的精确模组组合通过文件校验时启用熔炉和营火时钟 |
| `reviewed-mods.<功能>` | 空 | 每一项只影响指定功能，逗号分隔精确模组 ID，仍需检查其他保护条件 |
| `independent-furnaces` | true | 在独立时钟计算已点燃的原版熔炉、高炉和烟熏炉的稳定区间。关闭后可用机器批处理，换料、燃料及产出仍由世界线程负责 |
| `independent-item-merges` / `min-merge-items` | true / 8 | 参与区域实体更新的静止落地物品可在后续刻搜索候选。低于门槛则由世界线程扫描。门槛范围为 2 至 4096 |

其余批量门槛为 2 至 65536。区域、独立时钟、解码和维度各有线程池。`workers` 不是整个 JVM 的线程上限。CPU 已饱和或仅有一个活跃地点时，增加线程可能更慢。

## 按功能检查模组

### 启动前只读清点

在源码根目录用 JDK 17 运行下列命令，将示例目录换成计划开服的 `mods` 目录。

```powershell
java tools/ForgeInventory.java "D:/Forge-1.20.1/mods"
```

[ForgeInventory](../tools/ForgeInventory.java) 只读检查目录顶层的 JAR 元数据，不加载模组类，不解包到磁盘，也不修改配置。优先检查 `unreadable`、`duplicateIds` 和 `requiredNotSeen`。`requiredWithNestedCandidate` 表示在一层已声明的 JarJar 内嵌依赖中找到了同名候选，版本和依赖关系仍由 Forge 解析。`hints` 中的 Mixin 资源只说明文件存在。退出码 `0` 表示清点时没有不可读的 JAR，`1` 表示有文件无法读取，`2` 表示参数或目录有问题。清点结果不授予任何并行权限。

### 启动后核对注入与保护

Soil 按 Forge 实际发现的模组 ID 选择注入。基础组合为 `minecraft`、`forge`、`regionforge`。发现额外 ID 时，启动日志应包含 `bootMixins=MODDED vanillaHooksSkipped=22`，即从 77 个服务端 Mixin 中保留 55 个。基础组合跳过模组寻路保护，加载 76 个。若启动时还拿不到完整清单，`UNKNOWN` 会保留注入，运行期再按实际模组和已生效的接口判断。修改模组后要重启。

`regionforge compat` 的 `forgeModSet`、`pageHook`、`trackingHook` 和 `vanillaOptimizations` 分别显示模组组合、方块页接口、追踪接口和基础组合专用优化是否满足启动条件。额外模组存在时，最后一项应为 `false`。独立的线程保护和其他功能仍按下表逐项判断。

显式放行 `entities` 后，携带非原版物品的掉落物仍由世界所属线程处理。普通掉落物接触模组流体或方块时，流体扫描、眼部浸没判断、模组流体移动、碰撞形状、着地响应和自定义摩擦回调会交还所属线程。已纳入检查的动物会把模组流体游动和呼吸、装备更换与卸下、卡墙判断及已覆盖的自定义寻路回调交回所属线程。区域落沙仍可并行移动，涉及模组的起沙支撑、落点上下文和可替换性判断则保留所属线程。移动中替换物品、提前到期或临时挂载乘客时，会重新检查堆叠资格并将过期事件及乘客更新留在所属线程。初次启用前，请在副本里实测物品寿命、合并和回调的实际效果。

| 启动提示 | 实际行为 |
| --- | --- |
| `Item movement hooks unavailable` | 其他模组可能接管了掉落物的调用点。掉落物留在世界所属线程，其他符合条件的实体仍可并行。见[竞争注入实测](results/v0.5.9/drop-conflict.json) |
| `Path hooks incomplete` | 模组环境下，使用寻路的动物与村民退回所属线程。掉落物等不依赖此条件 |
| `Gravity hooks unavailable` 或 `Landing hooks unavailable` | 分别让计划刻起沙或下落实体退回所属线程 |
| `Custom I/O read task detected` 或 `Custom region storage read detected` | 保留改写后的原读取任务，停用并行解码和依赖它的预处理。见[三组读档验证](results/v0.5.9/reads-modified.json) |
| `Fluid hook unavailable`、`Passenger hook unavailable`、`Collision hook unavailable`、`Movement hooks incomplete` 或 `Living travel hooks incomplete` | 无法确认通用调用点已完整接入，实体批次退回顺序执行。独立任务及其他功能仍按各自的保护条件判断 |

用 `regionforge status` 核对 `actorHooks`、`dropHooks` 和 `pathHooks`。通用条件 `actorHooks=false` 时实体批次会退回串行。`dropHooks=false` 单独限制掉落物，`pathHooks=false` 单独限制依赖寻路的生物。三者均为 `true` 也只说明调用点满足要求，请同时查看 `entities`、`animalTicks` 和 `itemTicks` 的变化。放宽信任名单无法补回缺少的调用点。保留启动日志，对照模组清单逐批排查。

兼容层遇到无法无损映射的物品会保留原槽。查找、计数和自动分配空位会跳过这些槽位，直接读取、覆盖或整组清空可能得到 `UnsupportedOperationException`。不要把插件查不到物品当作空槽。涉及 Forge 原生物品的放置可能只触发 Forge 事件，服主应分别验证领地限制、容器与物品保护。详情见[兼容层说明](../plugin-bridge/README.md)。

自定义计划刻队列保留原顺序和处理方式。区块读取遇到自定义待写映射时交回原版读取。遇到自定义流、外置流或不支持的编码时，解码工作留在原 I/O 线程。类型检查无法识别所有直接改写原版类的模组。若怀疑区块读取冲突，可在存档副本中设置 `parallel-chunk-reads=false` 后重启复测。

默认严格配置下，第三方模组只要有一个未通过某项审查，该项就保持关闭。`trusted-mods` 会影响全部八项，建议始终留空。单项审查只适合已检查相应回调线程、共享变量及存档行为的组合。只有包含内嵌依赖在内的全部 ID 都通过该项审查时才会放行。

| 功能后缀 | 控制范围 |
|---|---|
| `dimensions` | 不同维度的实时更新 |
| `entities` | 已支持的原版实体和依赖实体更新的掉落物搜索 |
| `scheduled` | 原版计划刻中的受支持方块、流体及电路回调 |
| `random` | 作物、草方块和耕地的随机刻 |
| `machines` | 原版机器计数批处理 |
| `hoppers` | 木桶间漏斗转移，需同时通过 `machines` |
| `furnaces` | 熔炉、高炉和烟熏炉的独立进度 |
| `campfires` | 两种营火的独立进度 |

例如 `reviewed-mods.campfires` 只授予营火进度这一项。`machine-ticks=false` 或 `safe` 会关闭所有内置机器时钟。独立任务总开关和线程数量仍然有效。留空审查名单不会影响玩家定时器，因为工作线程只拿到区域键和整数计数，世界操作仍由主线程执行。

如需复测三模组组合，在独立副本中设置 `compatibility-profile=utility`，保留所有名单为空，停服后重启。该选项只校验以下四个实际文件，三个顶层 JAR 内含一份依赖。

| 模组 | 对应版本 |
|---|---|
| Clumps | 12.0.0.4 |
| FerriteCore | 6.0.1 Forge |
| ModernFix | 5.29.0+mc1.20.1 |
| MixinExtras | 0.4.1，内嵌在 ModernFix |

启动时校验实际模组 ID 集合和四份 SHA-256。`compatProfile=utility` 表示精确命中，`mismatch` 表示本次不采用该组合的放行规则。额外安装 Jade、移除依赖、替换为其他版本或无法读取文件都会导致匹配失败。其他显式审查项仍会生效。这个选项不下载模组，也不会放开实体、红石、维度或物品转移。校验只确认文件身份，模组配置和数据包仍需用目标世界的副本验证。

## 加模组与排错

在当前 `MODDED` 模式下，`SpawnTableMixin` 已在启动阶段跳过。旧版或启动清单不可用时，ModernFix 5.29.0 可能提示 `@Redirect conflict. Skipping regionforge.mixins.json:SpawnTableMixin`。请核对跳过的是 Soil 的可选注入，并确认服务端出现 `Done`。若出现 `InjectionError`、启动失败或跳过其他注入点，请保留日志并继续排查。开发版 0.5.0 和 0.5.1 在此组合下存在启动冲突，请升级到 0.5.2 或更新版本。

1. 先停服备份世界、配置与模组列表。在副本中装上目标模组与依赖，保留空的 `trusted-mods`，验证登录、装置、传送、保存和重启。
2. `unreviewed-mods` 是正常保护。先检查日志列出的模组 ID。若要放开直接世界更新，需确认这些模组可处理不同区域、不同维度上的并发 Forge 回调。不要照抄测试服的名单，升级任何模组后重新验证。
3. `command-blocks`、`scoreboard-teams`、`scoreboard-criteria` 会限制维度和直接世界回调。非 dummy 目标可能在更新中改写共享记分板。仅有计数器的机器处理和分离数据工作仍可运行。`profiling`、`profiling-or-lifecycle` 代表分析器或生命周期保护。
4. 若 `errors`、`decodeErrors`、`modErrors`、`clockErrors` 增加，保存 `logs/latest.log` 与崩溃报告，先用 `safe` 或 `off` 缩小范围。`clockRejected` 增加表示入口停用或容量不足。`clockConflicts` 增加通常只是相邻区域在等待。
5. 出现区块访问越界、注入冲突或机器行为异常时，停止使用出问题的副本，改用旁路启动复现。发生异常的实时更新不会自动重放，以免重复掉落、扣料或写入。不要启用自动删除报错实体来掩盖问题。
6. 比较性能时固定模组、地图、在线人数和模拟距离。用相同工作量比较每刻耗时、慢刻和实际产出。传送时生成地形、首次编译和存盘都可能造成尖峰。详见[验证记录](VALIDATION.md)。

原版事件、共享世界与即时写入仍有限制。跨维度同步取区块、任意线程假设、长时间阻塞的事件处理器以及大规模跨区连锁装置都需要单独验证。

## 观察服务端是否掉速

控制台运行 `regionforge health`。每行覆盖最近 100 或 1,200 个完整间隔。满速时约为 5 秒和 60 秒，掉速后实际覆盖时间会延长。开服初期以 `samples` 的实有数量为准。只读历史，不会强制加载区块。

- `tps` 为样本数除以两端的单调时钟时间，按 20 封顶。游戏内部每次 START 记录开刻时间，到下一次 START 才确认该样本。
- `intervalMs`、`intervalP95`、`intervalMax` 分别为相邻两次开刻间隔的均值、95 分位数与最大值。包含两次开刻间的等待与排队。超过 100 毫秒的次数见 `intervalOver100`。
- `workMs`、`workP95`、`workMax` 只计算本模组收到 Forge START 到 END 事件的时间。超过 50 毫秒的次数见 `workOver50`。为兼容旧脚本，同一数值也通过旧字段 `workOver56` 返回。测量边界与原版 JMX 略有差异，不能直接替换报告中的 JMX 列。
- `gaps` 记录缺少 END、重复 END 或时钟异常的次数。遇到不连续数据时重新积累历史，避免拼接两段不连续数据。该命令在 safe 和 off 模式仍可使用。
- 平均间隔高于 50 毫秒时，哪怕事件内 P95 较低，服务器也可能落后于目标。两种时长之差含有正常等待，无法单独给出具体瓶颈。请同时比对客户端反馈、CPU 采样、存档和垃圾回收时间线。

## 方块页缓存与淘汰

在仅安装 RegionForge 的自动模式下，`block-page-cache=true` 允许缓存经常读取的方块状态。默认 `protect-hot-pages=true` 会给近期命中过的页面一次保留机会。淘汰游标提前 96 个槽位清除旧的使用标记，只有随后再次命中的页才受保护。标记只改变淘汰次序，读取内容仍受原有失效机制保护。O 在新建页时复用本次解码的方块状态。已淘汰的页由主线程在下次未命中时清理引用，旧页上的迟到结果不会写入新页。

- `regionforge status` 中的 `blockPageProtected` 表示当前策略是否生效，`blockPageSaved` 是自开服以来跳过淘汰的次数。不能把它当作命中率。
- 默认最多保留 512 页。可设置 `expanded-block-cache=true` 后重启，以 2,048 页做对照。使用压缩对象指针时，满载的引用数组从约 8 MiB 增至约 32 MiB。未压缩时约为 16 MiB 和 64 MiB，另有数组头、管理对象及尚未回收的旧页。该开关不会预先分配所有页面。
- 页面上限与每刻额度分开计算。每次留用或新建都占一个探测名额，每刻最多 16 个名额。连续留用 12 次后，下一次探测允许换入新页。用完名额会继续按原版解码。
- 如果需要对照，单独把 `protect-hot-pages` 改为 `false` 并重启。该设置保留缓存，按原次序淘汰。停用缓存、切到 safe 或 off、加入额外模组时，两种缓存策略一同停用。

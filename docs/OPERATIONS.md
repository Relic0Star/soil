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

关闭时先阻止新任务进入独立时钟，再取消待处理任务。模式切换时可以查询仍挂载的引擎。停服卸载引擎后，查询和模式命令直接返回 0，不再增加拒绝计数。若在引擎仍可用时发起嵌套模式切换，该命令返回 0 并提示本次没有更改。等原命令返回后才可再次切换。`regionforge status` 的 `changingMode` 表示正在切换，`modeRejected` 累计引擎运行期间因嵌套切换、并行维度批次或关闭引擎而拒绝的请求。

已经选定并行维度批次时，从同步时钟和 Forge 维度前置事件开始，直到工作线程全部返回，主线程上的模组回调也不能切换 `auto`、`safe` 或 `off`。被拒的命令返回 0，原模式不变，系统不会排队重试。模组可以等维度后置事件或下一个安全的服务端时机再发命令。

普通任务取快照时若成功切到 `off`，尚未派发的这一批仍可串行完成。用 `regionforge status` 比较操作前后的增量。`modCommitted` 统计正常完成的提交，`modGroups` 统计派发到区域池的普通任务分组，分组数不代表同时使用的线程数。

控制台直接输入下列命令，游戏里加前导斜杠。查看运行情况需要权限等级 2，切换模式和操作目的地队列需要等级 4。切换不修改磁盘配置，重启后以配置文件为准。

| 命令 | 行为 |
| --- | --- |
| `regionforge nearby` | 查看命令所在区块及原版刷怪距离检查通过的人数。管理台可用 `execute positioned 8 100 8 run regionforge nearby` 指定位置。不会加载目标区块。结果不包含光照、生物密度等其他生成限制 |
| `regionforge cpu` | 查看 JVM 可用逻辑处理器数、区域线程上限和两个时间窗内的实际平均占核 |
| `regionforge status` | 查看保护原因、分项计数和最近最多 100 个服务端 Tick 的耗时分位数 |
| `regionforge health` | 分别查看最近 100 和 1,200 个完整开刻间隔、实际 TPS 和事件内耗时。刚开服时使用已有样本，尚无完整间隔时显示 collecting |
| `regionforge regions` | 分别列出最近 60 秒有直接世界更新的区域，以及活动中或最近结束的独立时钟。每类最多列 8 条 |
| `regionforge handoffs` | 查看区域线程交回世界线程的录制状态与保留条数。默认关闭，按需短时开启 |
| `regionforge compat` | 查看启动时的模组审核结果。用 `detail`、`explain`、`conflicts` 和 `report` 核对当前限制及回退范围 |
| `regionforge compat activity` | 查看一次采样中的实际执行位置和回调交回次数。默认不采集，控制采样需要权限等级 4 |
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

实验构建 s229b 在正常停服时先停用游戏调度，只有原本允许并行写盘且仍健康的写入池会留到世界关闭。仅接受本服主线程在原存档目录发起的原版持久化同步。`Final save begin` 和 `Final save end` 记录同一个池在交接前后的累计值，`chunksWritten` 差值表示新认领的条目数。它不含原版单独处理的写入，也不能证明全部数据已落盘。请同时核对全维度保存日志、进程退出状态和重启后的存档。

如需回退，停服前执行 `regionforge safe` 可临时关闭这条路径，其他依赖自动模式的优化也会停用。只关闭并行写盘可在 `config/regionforge.properties` 设置 `parallel-region-flush=false` 后重启。保留 `sync-chunk-writes=true`。

主线程按每 6,000 刻一个周期检查主世界可见区块。在第 400 刻开始首轮检查。第 1,650 和 4,800 刻若上一轮已结束，就再取一次快照。超过 65,536 个区块坐标时跳过该轮，每刻最多检查 48 个。首轮每刻最多写 3 次，后两轮最多 2 次。预算分别为 1.5 和 0.9 毫秒，已经开始的单次原生写入可能超过预算。第 5,950 刻起丢弃未处理的坐标，保留原版定时存盘。`save-off` 期间暂停提前写入并丢弃待查坐标。`savePeak` 是每刻提前写入的峰值。`middleScans` 增长而 `middleWrites` 不变可能只是中段检查时区块已干净。`saveErrors` 增长后本次运行停止提前存盘。

开发分支的 `regionforge status` 会分别显示运行中主线程调用 `saveEverything` 的两组耗时。计时覆盖玩家和区块保存，包含命令和原版定时保存。按实际 `flush` 参数分类。可在隔离副本中分别执行 `save-all` 和 `save-all flush`，每次比较执行前后的同一组计数。

| 字段 | 含义 |
| --- | --- |
| `saveNonFlushCount`、`saveNonFlushLastUs`、`saveNonFlushPeakUs` | 未要求强制刷盘的正常返回次数、最近耗时和峰值，单位为微秒 |
| `saveFlushCount`、`saveFlushLastUs`、`saveFlushPeakUs` | 要求强制刷盘时的对应数值 |
| `saveFlushChunkUs`、`saveNonFlushChunkUs` | 最近一次从进入区块保存到整个方法返回的微秒数，包含模组回调和等待。计数大于零时，`-1` 表示无法可靠区分阶段 |
| `saveTimingDropped` | 无法可靠配对的开始记录或无效耗时。遇到嵌套保存会舍弃本刻余下样本，在下一刻恢复 |

同组的 `LastUs` 减去有效的 `ChunkUs`，可估算进入区块保存前的耗时，包括玩家列表保存。不要把整个区块阶段归因于磁盘写入。若计数为零，所有耗时字段均为初始值。

这些计数在重启后归零。计时与分批存盘、并行写入开关相互独立。计数增加只说明方法正常返回，落盘情况仍需通过日志和重启核对。停服时引擎退出后的保存、直接保存单个世界及后台 I/O 均不单独计入。若其他模组接管保存路径，命令后计数可能不增加。`saveTimingDropped` 与分批存盘的 `saveErrors` 含义不同。

若出现票据或存盘错误，或 `mismatches` 增长，保留日志和备份，在隔离副本用 `regionforge safe` 缩小范围。正常关服用 `stop` 并等待全部维度保存。强制存盘的耗时独立于活动阶段的 TPS，需单独计时。不要为压低耗时关闭看门狗或强制结束正在写盘的进程。

## 单独测量一次活动

先执行 `regionforge health mark`，记下返回的数字。活动结束后执行 `regionforge health since <数字>`，用实际值替换尖括号及其中的文字。响应涵盖标记后已完成的开刻间隔。长时间观察时，把每次返回的新 `cursor` 用于下一次查询，减少重复计数。

历史最多保留 1,200 个完整间隔。建议每 5 到 10 秒取一次。尚未完成一个间隔、标记过期或跨过缺口时，命令会报错。重启后必须重新标记。记录时保留 `samples`、`intervalMax`、`intervalOver100` 和 `workMax`，以便区分平均 TPS 与单次卡顿。命令在本服权限等级 2 即可使用，不清空其他管理员的记录。

## 排查模组兼容限制

使用权限等级 2 的命令源。以下操作只读取诊断信息，不会修改信任列表、启用插件或切换调度模式。

```text
regionforge compat
regionforge compat detail
regionforge compat explain entities
regionforge compat conflicts
regionforge compat report 1
```

原命令仍按启动审核列出八项保护。对于审核已通过、运行时仍没有并行的情况，先看 `detail [页码]`。用 `explain <功能> [页码]` 只看这一项及其直接阻止模组。功能名为 `dimensions`、`entities`、`scheduled`、`random`、`machines`、`hoppers`、`furnaces` 和 `campfires`。若漏斗显示 `requires-machines`，还要检查 `explain machines`。

- `blocked` 表示当前受限。`mod-review` 表示缺少该项审核，`mode-safe` 等表示运行模式限制，`scoreboard-teams` 等来自运行时检查。`randomTickSpeed=0` 表示当前维度的游戏规则关闭了随机刻。机器数量、实体类型、空间隔离和批量阈值仍会影响实际调度。
- `limited` 表示该功能可用，但部分路径已回退。例如 `hook=drop` 时掉落物留在世界线程，符合条件的动物仍可并行。`eligible` 表示符合本次检查的前提。结合 `regionforge status` 的计数增量和 `regionforge regions` 确认实际执行情况。
- `conflicts` 只报告缺失的运行时保护标记、对应的 Soil 注入和回退范围。它无法指认哪个模组导致冲突。若出现 `read-worker` 或 `read-storage`，沿用原读取路径，单独看 `parallelReads`。该回退与八项审核相互独立。

去除控制台日志前缀后，`report [页码]` 每行返回一个 JSON 对象。第一页含以下四种记录，其中冲突和模组记录只在有数据时出现。每页最多 8 个模组，后续页仅含摘要和模组。按 `nextPage` 读取，0 表示结束。每次命令单独取样。

| 记录类型 | 关键字段 |
| --- | --- |
| `compat` | `schema=1`、模式、审核预设、命令源维度、`dimensionGuard`、`liveGuard`、`randomTickSpeed`、冲突数和分页信息 |
| `compat_feature` | `reviewClear` 仅反映审核。另看 `state`、`reasons`、`limitations`、`blockedCount` 和最多 12 个 `blockedBy` 样例 |
| `compat_conflict` | `hook`、`mixin`、`affected`、`fallback` |
| `compat_mod` | 模组 ID、版本、文件校验状态 `binary`、显式单项配置 `reviewed`、旧版全局信任 `legacyTrusted` 和直接阻止的功能 `blocked` |

`compat detail`、`compat explain scheduled` 和 `compat report 1` 的 `scheduled` 行另列 `unpreparedQueueGuard`。它只反映当前引擎是否允许跟踪未参与准备的原版计划刻队首。临时切到 `off` 后，并行回调的 `state` 可以是 `blocked`，队首跟踪仍为 `open`。实际取出还要核对归属、原版队列、配额和到期时间。待保存标记查下节活动记录，写盘结果另查存档。

单工作线程下，`single-worker` 仍会阻止区域回调和并行准备。在符合基础模组与配置要求的环境中，队首跟踪仍可显示 `open`，由所属线程核对已取出的任务。`workers=1` 不会单独关闭维度调度。

队首跟踪未放行时显示一个原因。`enabled=false` 和 `scheduled-ticks=false` 分别对应配置禁用引擎和关闭计划刻处理。`non-stock-mod-set` 表示模组集合不符合基础环境要求，单项审核通过也不会消除这一限制。`preparation-disabled` 表示准备流程已因异常停用。其余审核和运行状态分别以 `mod-review`、`runtime-guard` 兜底。旧版本缺少此字段时按未知处理。

`dimensionGuard` 沿用引擎保存的最近一次维度决策。切换模式或修改计分板后，等下一刻再核对维度状态。原命令的 `vanillaOptimizations` 和 JSON 摘要的 `vanillaEligibleAtStartup` 只说明启动时是否满足原版专用优化的模组和注入前提。切换到 `safe` 或 `off` 后，这个启动结果仍然保留。具体功能的运行状态请看 `regionforge status`。

严格模式下 `binary=unchecked`。精确组合预设区分 `match`、`different`、`unreadable`、`missing` 和 `extra`。缺少的预设成员也计入分页，版本留空。单个文件匹配不会自动放行。命令复用启动时的审核结果，不读取 JAR 内容。

## 核对一次操作在哪个线程执行

先用 `regionforge compat report 1` 确认八项审核，再在存档副本上采样。只读命令需要权限等级 2，`start`、`stop` 和 `clear` 需要等级 4。以下命令的第二步和第三步之间执行一次待测操作，例如解锁一排漏斗。

```text
regionforge compat explain hoppers
regionforge compat activity start
regionforge compat activity stop
regionforge compat activity show 1
regionforge compat activity json 1
```

- 每次 `start` 都替换上一窗口。`stop` 冻结已有计数，不等待运行中的任务。稍后结束的任务不会写入下一窗口。`clear` 清空快照，采集中执行会重新起算。重启不保留记录。
- 观测覆盖整个服务端。第一页的 `eligibleNow` 按查询时命令源所在维度 `gateDimension` 计算，即使已停录也可能随运行模式、游戏规则等改变。没有计数的功能可能未被触发。要验证实际并行度，同时看 `regionforge regions` 和 `regionforge status` 的批次、峰值和变化量。
- 先停录再翻页。去掉控制台前缀后，`json` 每行是一个 JSON 对象。每页由 `compat_activity` 开头，含 `schema=1`、`startedMs`（Unix 毫秒）、`elapsedMs`、`entries`、`dropped` 和 `nextPage`，0 表示末页。第一页另有八行 `compat_activity_feature`，每页最多八行 `compat_operation`。
- 按 `feature`、`operation`、`route`、`reason`、`subject` 聚合，最多 256 组。满后仍统计已有组，无法接纳的新组按事件累计到 `dropped`。非零时无法据此推算精确比例。`subject` 是已知的方块、流体、物品、实体、方块实体或维度注册名，留空表示无法确定。它不能指认注入回调或注册监听器的模组。采样不会存储坐标、玩家信息或物品内容。

| `route` | 应如何理解 |
| --- | --- |
| `REGION` | 已在区域内执行的更新或分发。请用交回计数继续查看其中哪些步骤要求独占访问 |
| `DIMENSION` | 该次世界更新由维度工作线程承担 |
| `CLOCK_APPLIED` | 世界线程验证并采用了独立时钟的一步计算结果 |
| `OWNER` | 世界归属线程执行。它可以是服务端主线程或该世界的维度线程 |
| `HANDOFF` | 从区域交回的调用。行内 `nanos` 包含排队、执行和等待返回的累计纳秒，`failures` 只统计交回抛出的异常。需要逐条线程名、时间和原因时用 `regionforge handoffs` |
| `UNEXPECTED` | 已埋点的操作缺少预期线程归属。保留日志和复现步骤，先在副本中排查 |

各行统计不同事件。同一台漏斗的一次更新可能同时计入机器调用和搬运，单次 `move` 也可能同时输出和吸入。各列不能直接相加当作物品数、TPS 或并行率。`original` 仅表示原路径，具体限制应结合 `compat explain` 判断。

排查计划刻时，在 `scheduled` 下分别看 `queue-block` 和 `queue-fluid`。这两类记录用 `subject` 标出维度，正常归属为 `OWNER`。查看具体方块或流体的回调次数用 `dispatch-block` 和 `dispatch-fluid`。活动记录默认关闭。

| 阶段 | `reason` 与计数单位 |
| --- | --- |
| 选择队列 | `custom-container`、`custom-heap`、`custom-order`、`shared-source` 分别表示自定义容器、非标准堆、比较器变化和重复来源。每个放弃准备的批次记首个原因 |
| 装入前复核 | `source-replaced`、`source-size-changed`、`source-head-changed` 分别表示堆对象、长度或队首对象变化。整批丢弃副本，原版继续取出任务，每批记首个差异 |
| 恢复与保存 | 按队列记录。`untouched` 表示未观察到消费或插入，`heap-replaced` 表示原引用已失效，`detached-container` 表示区块已不持有该容器，`chunk-unavailable` 表示无法确认已加载的原版区块。后两种情况均跳过标记 |
| 待保存状态 | `already-dirty` 表示区块已有待保存改动，`marked-dirty` 表示本次设置了待保存标志。实际写盘仍由原生保存流程完成 |

这些行只覆盖走到相应检查的路径。没有记录时也可能是批量门槛、运行模式或保护条件提前阻止了准备。出现装入前差异时，保留活动快照、模组版本和触发步骤，在副本中复现。

## 查看最近的线程交回

例如，排查一个有模组方块的养殖场时，先运行 `regionforge handoffs start 256`，让生物在目标方块上移动，再执行以下命令。

```text
regionforge handoffs stop
regionforge handoffs show
regionforge handoffs show 32 json
```

查询需要权限等级 2，开始、停止和清空需要等级 4。记录全服共享，仅存内存。`start N` 开始一轮新录制，丢弃旧记录，保留最近 1 至 1,024 条。`stop` 冻结当时已发布的记录，未返回的调用不会补入。`clear` 清空记录，保留当前录制开关。重启后恢复关闭。诊断不更改 `auto`、`safe`、`off` 或模组保护。高频场景请短时间开启，停止后再批量查询。

`show` 默认列出最近 10 条，每页可指定 1 至 32 条。按事件发布序号从新到旧排列。若首行的 `nextBefore` 非零，例如 225，运行 `regionforge handoffs show 32 json before 225` 继续读更早的记录。纯文本可去掉 `json`。持续录制时旧记录会被覆盖，完整导出前请先停止。

去除控制台日志前缀后，JSON 模式每行一个对象。第一行是 `type=handoffs`、`schema=1` 的摘要，后续各行为 `type=handoff` 的事件。

- `recording` 和 `capacity` 表示录制状态和容量。`total` 为本轮已分配的序号数，等于本次可读的 `retained`、已覆盖的 `overwritten` 和并发发布期间本次读不到的 `unavailable` 之和。`returned` 仅指当前页。
- `sequence` 在每轮内递增。`timestampMs` 是提交时的 Unix 毫秒时间。`dimension`、`phase`、`region` 和 `cellChunks` 标识维度、阶段、区域组根单元 [X, Z] 和单元边长（区块数）。根单元可能代表一整组相邻单元。
- `sourceThread` / `sourceId` 与 `targetThread` / `targetId` 是实际执行线程名及 JVM 线程 ID。世界线程也可能是维度工作线程。`operation` 标识操作，例如 `ENTITY_FRICTION`、`PATH_BLOCK`、`BREATHING` 或 `FALLING_SPAWN`。`reason` 标识触发分支，例如独占访问 `EXCLUSIVE_ACCESS`、非原版方块检查 `NON_STOCK_BLOCK`、扩展模组组合 `EXTENDED_MOD_SET`。`outcome` 为 `SUCCESS` 或 `FAILURE`，不记录异常内容。
- `queueUs` 从区域线程准备交回计到世界线程进入回调，包含提交和等待。`executionUs` 只计回调。本地实验分支在文本和 JSON 中增加 `resumeUs`，表示回调结束到区域线程恢复期间的耗时，包括唤醒、调度和重新取得读锁。`totalUs` 为三段之和。各项均使用同一单调时钟，单位为微秒。
- 导入旧的 `schema=1` 记录时，若缺少 `resumeUs`，可用 `totalUs - queueUs - executionUs` 估算，并容许转换时的浮点误差。仅凭这一项升高无法区分唤醒延迟和锁竞争。新字段复用已有计时点，录制仍默认关闭。

攀爬与跳跃可按 `CLIMB_CHECK`（梯子判断）、`SCAFFOLD_CHECK`（脚手架判断）、`JUMP_FACTOR`（方块跳跃系数）和 `JUMP_EVENT`（Forge 跳跃事件）筛选。同一跳跃可能读取脚下和支撑方块两次系数。

这里只记录区域线程实际提交给世界线程的同步调用。直接串行执行、留在区域内完成的操作，以及因模组改写存储读取而沿用原读取路径，都不会产生交回事件。空记录时请一并检查 `regionforge status`、`regionforge regions`、`regionforge compat detail`、`regionforge compat conflicts` 和启动日志。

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
| `walkFast`、`walkRegional`、`walkVertical`、`walkFallback` | 快速检查总数、其中由区域线程完成的次数、其中跨同一区块两个垂直区段的次数，以及因边界或不支持的状态等退回原版的次数。区域线程与跨段两项计数可以重叠 |
| `spawnFilter`、`spawnBuilds` | 刷怪玩家预筛是否获准启用、所有维度累计的索引构建次数。人数或执行线程不符合条件时仍使用原版查找 |
| `spawnAny`、`spawnLists` | 已筛选的存在性查询和列表查询数。前者遇到首位符合条件的玩家就能返回 |
| `spawnExcluded` | 从候选列表排除的总人数，包含原版可能提前返回而根本不会访问的玩家。不能据此推算实际节省的比较次数 |
| `trackingAbsent` | 超出视距且确认该连接没有配对，因而省下的解绑检查次数。记录尚未建立、可能存在配对或哈希冲突时仍交给原版 |
| `liveGuard` | `open` 表示相关模组条件允许，`partial` 表示只允许部分实时更新。两者仍需通过配置、负载和对象类型检查 |
| `regionforge compat` | 先显示实际模组集合和注入状态，再逐项列出尚未审查的模组 ID。`clear` 表示当前项通过模组审查，实际运行情况还要查看状态和计数变化 |
| `regionforge player 玩家名` | `playerClock=active` 显示当前会话最近一次有效绑定。没有有效时钟或重生交接尚未完成时显示 `playerClock=unbound`。同一单元内换区块时，`playerChunkX` 或 `playerChunkZ` 可随 `routeVersion` 一起变化，单元坐标保持不变 |
| `residentCount` / `residentSteps` | 正在维护的常驻任务数和累计发布步数，含玩家定时器与营火。不能换算成整服 TPS |
| `residentStale` / `residentErrors` | 已丢弃的迟到结果和执行异常。跨区后旧结果被丢弃是预期行为，异常持续增加需排查 |
| `campfireActive` / `campfireSteps` | 待挂接和活动中的营火计时总数，以及已应用进度。创建租约或挂接时钟失败会归还本次名额。`campfireWaits` 记录未等到下一步的真实访问次数 |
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
| `blockJobCommits`、`blockJobRetired`、`blockJobRejected`、`blockJobErrors` | 回调完成、失效或取消、拒绝、异常次数。包含模组主动登记的库存规划。拆换机器、数量或标签改变时，旧计划应失效。单个库存超过 256 槽、保留证据超过 256 KiB 或读库存时递归登记也会计入拒绝 |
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
| `playerSessions`、`playerTimers`、`playerRejected` | 当前维护的玩家会话数、待处理的玩家任务总数和因容量不足拒绝的累计次数。在线会话可以暂未绑定时钟。`playerTimers` 已包含 `playerSimulations` |
| `playerMoves`、`playerSuspends` | 已有玩家时钟迁往另一单元的累计次数，以及因区块不可用或查询期间位置发生变化而暂停的累计次数。同一单元内换区块不增加 `playerMoves`。`playerTicks` 是会话时钟的累计步数，不能换算成整服 TPS |
| `playerSimulations`、`playerSimulated`、`playerSimErrors` | 玩家多步模拟的待完成数、成功提交数、计算异常数。纯计算抛错会终止该任务 |
| `playerDelivered`、`playerCallbackErrors` | 主线程实际开始的玩家回调数，以及其中抛出异常的次数。已取消且没有开始执行的回调不计入 |
| `machineTicks`、`joinedMachineTicks` | 机器步骤总数，以及其中本阶段内汇合的部分。差值是已应用的独立烹饪步骤 |
| `cookSteps`、`cookWaits`、`cookInvalidations` | 烹饪进度已应用、尚无新进度、状态变化后放弃旧结果的次数。长时间等待会减慢该炉进度 |
| `mergeScans`、`mergedItems`、`mergeMoved`、`mergeFallback` | 参与独立搜索的掉落物、合并中被移除的物品实体、移动后被跳过的源、回到原版扫描的次数 |
| `entityDataIndex`、`indexedEntries` | 前者是开关的实际状态。后者统计运行期间首次加入索引的项，含已卸载实体，不能当作缓存命中数或并行任务数 |
| `clockSteps`、`clockPeak`、`clockPending`、`clockConflicts` | 独立计算步数、同时执行的单元峰值、未完成的任务数，以及因邻接互斥登记等待的次数。同一段等待只计一次，不能与旧版定时重试计数直接比较。一个熔炉任务可推进多个炉子 |
| `clockBusy`、`clockDraining` | 正在占用工作线程的单元数，以及其中仍在执行停用前计算的单元数。执行 `off` 后这两个值可能暂时非零。重启时钟后同位置的新任务须等待旧计算退出，可在 `regionforge regions` 查看 `cellDraining` |
| `clockQuota`、`clockLastLimit` | 下一轮常规接收与完成各自的数量上限，以及最近有任务或取消信号时实际采用的上限。初始均为 512。主线程繁忙时每类最多 128 项，软目标从 2 毫秒缩短到 0.5 毫秒。提前让出时，实际处理量可低于上限 |
| `clockYielding`、`clockYieldWindows`、`clockYieldExpired` | 当前优先等待的单元数、累计开启次数、累计超时次数。同一单元在两个邻区之间反复转交时，短暂推迟邻区新工作。一次窗口的目标时长为 50 毫秒。超时不会自动续期，同一等待者再次发生实际转交后才可重试。单个邻区长期阻塞不会触发轮询 |
| `clockParked`、`clockTurns`、`clockHandoffs` | 当前等待邻区的单元数、已获准但尚未开始的单元数，以及累计从等待转入可执行的次数。停用时撤销等待。迁移或移除最后一项任务也会撤销等待。同格仍有就绪任务时保留原排队位置 |
| `chunkDecodes`、`decodePeak`、`decodeInline` | 工人解码数、并发峰值、调用方同步解码数。队列满、工人启动失败、池已关闭或两个通知执行器都拒绝任务时，同步次数可能增加 |
| `decodeQueued`、`decodeErrors` | 当前等待解码的缓冲数、读取或可选准备失败的次数。队列为空时仍可能有结果等待通知 |
| `meanMSPT`、`p50`、`p95`、`p99`、`max` | 主循环最近耗时，单位为毫秒。不同维度可能同时运行，维度耗时不能相加当作整服耗时 |

`regionforge regions` 中的 `root=[x,z]` 表示当阶段连通分组的一个代表单元，`cellChunks` 表示单元边长。区块坐标除以边长后向负无穷取整即为单元坐标。分组会随活动区域合并、拆分，线程名也会变化。`lastMS` 包含该组等待世界操作的时间。单元相邻或任务量不足时，串行执行通常更合适。

同一单元内的熔炉可共享一次调度。中途撤料或更换方块实体时，只要还有有效的烹饪窗口，同组其他熔炉就应继续推进。最后一个仍需推进的窗口被撤销时，调度器会取消剩余步骤。最长窗口自然结束时，保留已经完成的最后一步。以实际库存、配方记录和 `cookSteps` 判断出货，`clockSteps` 统计的是计算步骤。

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
| `walk-neighbour-filter` | true | 仅空 Forge 加 RegionForge。缩减步行寻路在同一已加载区块内的重复相邻检查，可跨上下两个区段。水平跨区块、世界高度越界、水、火及未支持的状态保留原版处理 |
| `owner-batching` | true | 允许在没有排队写入时连续处理最多 16 个对象。写锁释放后再通知等待的区域线程。关闭后每个对象重新获取读锁，逐个通知已完成的请求。两种模式都由世界线程按队列顺序执行互斥操作 |
| `lease-chunk-cache` | true | 同一个工作回调中最多记录四个已完整加载的区块对象。调用维度线程前和回调结束时清空有效位。不保存未命中、方块状态或跨刻结果 |
| `idle-villagers` | true | 仅限清醒、成年、空闲或休息日程且无床位、职业站点等绑定的无业村民或傻子。交易、危险状态、已就业等按串行处理 |
| `machine-ticks` / `min-machines` | true / 96 | 允许机器更新。仅在无额外模组时批处理真实机器更新。门槛不影响独立烹饪时钟 |
| `hopper-transfers` | true | 仅在无额外模组时接管两端为关闭的原版木桶、没有待生成战利品、物品无标签且属于原版的漏斗。其他路径由世界线程执行 |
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
| `independent-furnaces` | true | 在独立时钟计算已点燃的原版熔炉、高炉和烟熏炉的稳定区间。换料、燃料及产出由世界线程负责，关闭后只在无额外模组时可用机器批处理 |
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
| `machines` | 原版机器计数批处理，另要求无额外模组 |
| `hoppers` | 木桶间漏斗转移，需同时通过 `machines` 且无额外模组 |
| `furnaces` | 熔炉、高炉和烟熏炉的独立进度 |
| `campfires` | 两种营火的独立进度 |

混装服上的原版方块实体也可能有模组注入的更新回调，漏斗冷却期间同样会执行。无普通标签的物品仍可附带 Forge 能力。因此即使 `reviewClear=true`，混装服上的真实机器更新和物品搬运也分别受 `forge-ticker-owner`、`forge-inventory-owner` 限制。全局或逐项信任均不能解除这两项限制。此时 `machines=false`、`parallelHoppers=false`，可用 `activity` 的 `OWNER` 行核对正常搬运。

熔炉和营火的独立计时仍按各自审核项控制。熔炉只采用原更新中已通过燃烧判断的普通配方，不额外调用配方匹配或组装。每步核对配方实例、产物、库存和炉子状态，条件变化时沿用原更新。自定义配方、带标签或模组产物不进入这一计时窗口。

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
- `gaps` 记录缺少 END、重复 END 或时钟异常的次数。遇到不连续数据时重新积累历史，避免拼接两段不连续数据。该命令在 safe 和 off 模式仍可使用。 正在处理开刻回调、切换模式或执行并行维度批次时，重入的 START 和 END 不参与计时。重入的 START 也不会额外处理任务或放行登录队列。
- 平均间隔高于 50 毫秒时，哪怕事件内 P95 较低，服务器也可能落后于目标。两种时长之差含有正常等待，无法单独给出具体瓶颈。请同时比对客户端反馈、CPU 采样、存档和垃圾回收时间线。

## 方块页缓存与淘汰

在仅安装 RegionForge 的自动模式下，`block-page-cache=true` 允许缓存经常读取的方块状态。默认 `protect-hot-pages=true` 会给近期命中过的页面一次保留机会。淘汰游标提前 96 个槽位清除旧的使用标记，只有随后再次命中的页才受保护。标记只改变淘汰次序，读取内容仍受原有失效机制保护。O 在新建页时复用本次解码的方块状态。已淘汰的页由主线程在下次未命中时清理引用，旧页上的迟到结果不会写入新页。

- `regionforge status` 中的 `blockPageProtected` 表示当前策略是否生效，`blockPageSaved` 是自开服以来跳过淘汰的次数。不能把它当作命中率。
- 默认最多保留 512 页。可设置 `expanded-block-cache=true` 后重启，以 2,048 页做对照。使用压缩对象指针时，满载的引用数组从约 8 MiB 增至约 32 MiB。未压缩时约为 16 MiB 和 64 MiB，另有数组头、管理对象及尚未回收的旧页。该开关不会预先分配所有页面。
- 页面上限与每刻额度分开计算。每次留用或新建都占一个探测名额，每刻最多 16 个名额。连续留用 12 次后，下一次探测允许换入新页。用完名额会继续按原版解码。
- 如果需要对照，单独把 `protect-hot-pages` 改为 `false` 并重启。该设置保留缓存，按原次序淘汰。停用缓存、切到 safe 或 off、加入额外模组时，两种缓存策略一同停用。

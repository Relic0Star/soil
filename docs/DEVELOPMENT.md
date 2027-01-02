# 构建和复现 Soil 0.5.9

本版本在 Minecraft 1.20.1、Forge 47.4.32 和 Java 17 上验证。完整计划包含 44 个隔离目录下的 147 组核心场景、5 组附加验证、一次掉落物竞争注入测试、三个读取兼容验证目录、27 个插件测试目录、独立的模组与插件混装测试，以及两种权限方案的 6 个多人负载副本。构建摘要和实测范围见[开发交接](PROGRESS.md)。

`node tools/Results.mjs --check-snapshot` 固定读取 `docs/results/v0.5.9-o.json`，只接受前缀 `r59o`。它核对核心、探针和安装工具的摘要，以及 15 组存储、3 组方块页和 7 组 Forge 兼容场景，共 25 组。O 的核心 SHA-256 为 `e1e076f8fc9cf55c9d229307d57594aab89bf37321360195a2da07bea356a234`。此历史摘要与当前发行测试分开保存。快照检查不启动服务端，也不生成正式发布索引。

玩家与权限历史记录在 `plugin-bridge/test-results.json`。用 `node tools/PlayerReport.mjs --check` 复核[玩家负载图表](PLAYERS.html)，`--write` 重新生成页面。记录只适用于原有构建。复现步骤见[插件实服测试](../plugin-bridge/TESTING.md)。

## 从空 Forge 服务端编译

使用完整的 JDK 17，须包括 `java`、`javac` 和 `jar`。命令均从源码根目录执行。示例中的 `D:/Forge-1.20.1` 指全新安装的 Forge 1.20.1-47.4.32 目录，包含完整的 `libraries`。也可使用预装发行目录作为只读库来源。测试不需要原有服务器的模组、配置或地图。

```powershell
java -version
java tools/Build.java - test
java tools/Build.java - setup
java tools/Build.java "D:/Forge-1.20.1" fixture
```

没有运行库时，可把生成的 `build/regionforge-setup.jar` 与 `server/` 下的启动模板复制到新目录，在该目录执行 `java -jar regionforge-setup.jar --install`。安装步骤不会代替服主接受 EULA。安装器使用 `libraries.tsv` 中锁定的官方服务端映射文件。Forge 47.4.32 的安装流程在离线模式下仍会尝试重新读取版本清单。Soil 在核对映射的大小和 SHA-256 后，从已核验的官方安装器读取安装参数，在临时 JAR 中只放一份 `install_profile.json`，给 `DOWNLOAD_MOJMAPS` 传入 `--skipIfExists`。这个参数本身只检查是否存在。子进程结束后还会复查同一份映射，再核对 `runtime.tsv` 中的运行库。不会修改官方安装器或在发布包内分发映射。切换 Forge 版本时必须重新核对安装参数、锁定文件及启动结果。

下载较大的 Mojang 服务端和映射文件时，先请求首个缺失分片。如果连接已经失败，后面的分片不再逐个排队重试。Java 下载失败时，只对这两个官方地址尝试系统自带的 `curl`。Linux 使用 `/usr/bin/curl`，Windows 使用系统目录中的 `System32\curl.exe`。不从当前目录或用户的 PATH 查找程序。备用下载保持 HTTPS 校验，不跟随重定向，文件大小和 SHA-256 必须同时匹配原清单才能替换目标。系统没有 curl 时仍可正常使用 Java 下载。网络故障后可重新运行安装脚本，查找 `Retrying verified HTTPS download` 了解是否使用了备用路径。


`java tools/Build.java - test` 包含安装参数生成、重复和缺失处理器、错误文件内容、分片中断、续传和错误地址拒绝等离线检查。真实安装还应分别测试首次联网下载、安装中断后重试，以及安装完成时直接核验。Windows、Linux 安装脚本都检查 `win_args.txt`、`unix_args.txt` 与对应版本的 Forge 服务端 JAR。只剩参数文件时，应再次进入 Forge 安装步骤。


| 操作 | 结果 |
| --- | --- |
| `- test` | 不依赖游戏文件。检查区域连通性、同优先级顺序和配额、线程池饱和、所有者交接、相邻互斥、取消与关闭、空间搜索参考结果和烹饪边界 |
| `- setup` | 生成带下载与校验清单的独立启动工具 |
| `<安装目录> prepare` | 在 `build/` 创建本地映射及命名环境 |
| `<安装目录> build` | 生成 `regionforge-1.20.1-0.5.9-dev.jar` 和可直接放入 Forge 服务端的 `regionforge-1.20.1-0.5.9.jar` |
| `<安装目录> fixture` | 额外编译 `regionforgeprobe.jar`。该模组注册测试方块、观察 Forge 事件并提供测试命令，只允许放进隔离测试服 |

构建使用本地 ForgeAutoRenamingTool、srgutils、Forge 补丁、服务端 SRG 类及官方映射。合并补丁时优先采用 Forge 已覆盖的类。Java 17 编译完成后，对项目类进行反向重映射。Mixin 目标固定为此版本的 SRG 名称并设置 `remap=false`。更改游戏或加载器版本时要重新核对描述符、字段、线程假设和全部回归用例。游戏类和映射文件仅供本地构建，不能打入项目源码包。

## 独立测试环境

使用 Node.js 22 或更高版本。客户端与存档审计使用锁定版本的 `minecraft-protocol` 和 `prismarine-nbt`。测试套件不会打开生产服，所有安装必须带有 `.regionforge-test-only` 标记。请为多个独立运行库和存档预留足够的磁盘空间。完整套件会进行多次 Java 启动、重启及真实地形生成。下表列出完整核心套件的 44 个目录。只做定向复测时，可按下文对应关系仅准备所需目录。

```powershell
npm ci --prefix test/integration --ignore-scripts
$base = "D:/Forge-1.20.1"
$profiles = [ordered]@{
  "clean" = "baseline"
  "v2-main" = "auto"
  "v2-launch" = "auto"
  "v2-api" = "api"
  "v2-noentity" = "noentity"
  "v2-nosections" = "nosections"
  "v2-nopage" = "nopages"
  "v2-pagefifo" = "pagefifo"
  "v2-pagebig" = "pagebig"
  "v2-noprepare" = "noprepare"
  "v2-directread" = "directread"
  "v2-native" = "native-storage"
  "v2-uniform" = "uniform-only"
  "v2-mixed" = "mixed-only"
  "v2-noheights" = "noheights"
  "v2-nocount" = "nocount"
  "v2-nodry" = "nodry"
  "v2-noborder" = "noborder"
  "v2-nosweep" = "nosweep"
  "v2-nodelta" = "nodelta"
  "v2-nosupport" = "nosupport"
  "v2-nofluid" = "nofluid"
  "v2-nowalk" = "nowalk"
  "v2-nospawn" = "nospawn"
  "v2-nocap" = "nocap"
  "v2-capsserial" = "capsserial"
  "v2-notables" = "notables"
  "v2-noview" = "noview"
  "v2-immediate" = "immediate"
  "packet-on" = "packets"
  "packet-guard" = "packet-guard"
  "packet-off" = "stock-packets"
  "v2-noblock" = "noblock"
  "v2-machine" = "machine-create"
  "packet-base" = "baseline"
  "v2-probe" = "probe"
  "v2-mods" = "mods"
  "v2-trusted" = "trusted"
  "v2-create" = "create"
  "v2-heavy" = "create-trusted"
  "v2-utility" = "utility"
  "v2-strict" = "utility-strict"
  "v2-extra" = "utility-extra"
  "v2-scope" = "scoped"
}
foreach ($name in $profiles.Keys) {
  node test/integration/prepare.mjs $base ".work/$name" $profiles[$name]
  if ($LASTEXITCODE) { throw "Test preparation failed for $name" }
}
```

`prepare.mjs` 仅在新目录创建环境，按清单复制指定运行库和模板，保留 `eula=false`。请先阅读 [Minecraft EULA](https://aka.ms/MinecraftEULA)，同意后在自己准备运行的测试目录中设置 `eula=true`。套件不会更改这一选择。

`clean` 不带模组。`v2-main` 和 `v2-launch` 只装本项目，后者单独保留正式启动配置。`v2-api` 和 `v2-probe` 加入同一测试模组，前者保持默认保护，后者只信任测试模组，并显式设置 4 条区域线程和 4 个实体的最低门槛。需要其他模组的目录按方案使用 `mods.json` 或同时使用 `create.json`，固定下载来源、版本、大小及摘要。`trusted` 变体只用在这些可丢弃的测试世界，不构成通用兼容名单。

## 执行回归

`WorkerScopeTest` 在四个实际工作线程上同时绑定不同的任务，通过 `OwnerGate` 交回独占操作，并检查每个线程只读到自己的上下文。另用单线程池检查工作线程复用、同池内联嵌套、回调抛错、相同线程名和非工作线程拒绝绑定。上下文仅通过线程自身的字段访问。主线程、解码线程和独立时钟不绑定这类实时世界任务。

`LivePhase` 只在 `OwnerGate` 的工作线程分支绑定上下文。主调线程代行的任务继续走本地分支。禁止把上下文传给其他线程或保存在世界对象中。

`EngineTest.failedDispatch` 和 `firstWorkerRace` 分别验证启动失败、解码结果发布被拒绝和首个工人尚在创建时的第二笔提交。独立的调用者可以同时占用不同空位。所有空位都在创建中，或创建线程通过 `InheritableThreadLocal.childValue` 重入同一池时，屏障在各自的协调回调后执行溢出的分组，解码则在调用方只读一次并跳过可选准备。线程构造期间不持有工厂的记账锁。恢复路径不得重复认领已经开始的工作。`HandoffTraceTest.sharedHistory` 要求两个世界在四条可用工作线程上保留真实交接。

解码结果的正常通知由调用方提供的执行器负责。若它拒绝通知，备用线程在通知完成前占用原名额。每池最多允许解码线程数三倍的任务占用名额。正常通知提交成功后即可归还名额。两个执行器都拒绝时，当前线程完成通知，通知期间同池的新读取同步处理。关闭时先排空解码工人，再关闭备用执行器。不要依赖 `close()` 等待任意插件监听器完成。

`DecodeAdmissionTest` 验证工人异常退出、外部补位和跨线程转交读取。执行器先尝试占用独立空位，所有解码工人完成启动后才能排队。在同池工人或构造回调中重入的读取由当前线程完成，跳过可选准备。在这些回调中调用同池的 `close()` 会抛出 `IllegalStateException`，应由外部线程关闭。此约束不检测任意跨线程等待环。

`CoordinatorTest` 让调用者或工人持有首个异常的监视器，验证服务循环仍能继续。批次只记录首错和后续异常的顺序，汇合后由调用者追加受抑制的异常。`ClockLaunchTest` 另在工作采样结束后暂停交接，验证已经到期的单元会登记在获准邻区之后。计时样本仍只反映本轮工作，交接耗时不计入下一轮的等待。

主测试还会执行 `ClockLaunchTest`。它在独立的测试时钟中替换线程工厂，模拟工厂返回空值或抛错，验证同址重试、迁移、取消和相邻单元交接。失败的登记不能留下可执行的副本，重试后只执行新任务。线程启动失败前若取消已生效，任务结果仍为 `CANCELLED`。原始启动错误会向上抛出，`clockErrors` 增加一次，`clockSkipped` 不增加。线程创建测试还会在提交者上设置 `InheritableThreadLocal`，检查时钟线程不会触发继承回调。 工厂直接抛出受检异常时，继续核对登记回滚、原始原因和重试结果。

`ClockDrainTest` 使用真实的独立时钟和合成的严重错误，核对每轮接收与完成预算、回调重入、取消、关停后重新启用、错误通知和剩余队列顺序。测试中的等待只在驱动程序内执行。框架不会在服务端线程等待独立时钟提交结果。同批捕获里先取消、再关闭并重开时钟时，已取消任务返回 `CANCELLED`，其余旧任务返回 `STOPPED`。下一轮只允许新任务提交一次。

同一批计算连续阻塞时，取消仍在计算的第一项不能提前归还名额。第一项退出、第二项仍受阻时，所属线程下一次收取结果应只通知一次取消，并能立即复用该名额。第二项解除阻塞后只提交一次。

完整套件计划运行 147 组。对照用例修改配置前会在已标记测试目录中保存原始字节及两份摘要。若中断后仍有 `.test-policy.pending.json`，请先确认该测试服已经停止，再运行 `node tools/RestoreTestPolicy.mjs <该测试目录>`。当前内容不匹配时保留备份并拒绝覆盖。启动前还会核验玩家名单文件的格式，损坏时应从已知良好的测试备份恢复。工具不会自动清空名单。

若子进程遭信号中止、启动失败、JVM 无法分配本机内存或返回 Windows 异常状态，套件停止启动下一组并保留通过记录。先归档未完成用例的测试世界、日志和残留结果，再用同一前缀继续。续跑核对构建、探针、用例参数和结果摘要。普通断言失败仍会运行其余用例。用 `node tools/CheckSuite.mjs` 可在 build 下用模拟子进程验证中断和续跑，不启动游戏。`modes` 和 `modes-create` 通过任务结束回调再次执行 `regionforge auto`，核对关闭期间仍可查看状态、嵌套切换失败、旧任务不写回，并确认恢复后新任务各自只提交一次。另用测试模组让主线程暂缓轮询，取消已进入第一步的任务，并确认同一个桶上的对照任务仍能推进四步。

`palette` 在 16 个区块内写入跨越负高度的石柱、每段 80 种不同方块、含水半砖和熔岩。保存并重新启动 Java 进程，核对块状态及原有计数流程。纯 Forge、仅关闭计数优化、额外模组保护三组也要逐点核对。

`prepared-off` 单独关闭预统计，`prepared-direct` 关闭并行区块读取。两者的计数均由区块加载者处理。七组都读取两次停服后的存档，比较 64 份高度图摘要。额外运行 `tools/PreparedCheck.java` 可用本地构建的命名版游戏 JAR、开发 JAR 和 Forge 库验证解码器。该程序用 1,024 组不同内容和 1,024 组修改后的输入核对回调顺序，再注入不一致的存储读数，确认后续停用。

高度图测试只修改本轮新建并已停服的测试世界。16 个区块中，8 个保留完整高度图，4 个各去掉一项，4 个去掉全部四项。原文件另存于测试结果中。重启后逐点核对方块，主动标记这些区块有更改，再次保存关服后对比 64 份高度数组。同时从存档中抽取处于结构起点阶段的空气区块，检查两种世界生成高度图中的每个字都为零。另用 `heightmaps-off` 只关闭高度图优化。

用 `tools/SectionCountCheck.java` 可单独复现临时表的 1,794 组校验。类路径包含构建出的服务端模组和本地 Forge 安装的 fastutil 8.5.9。用 JDK 17 的 `java -cp "<模组路径>;<fastutil 路径>" tools/SectionCountCheck.java` 运行，Linux 将分隔符改为冒号。可选参数 `--timings` 只测临时表，不作为进服耗时。

`drybox` 在正负坐标分别放置固定生物，先观察干燥状态，再原位加水。用结构空位阻止上层水流入下层，分别验证加水前后的水源和脚下方块。每轮核对 16 个着火目标和 32 个未着火对照，检查跨段和跨区块边界、含水半砖、灭火和摔落距离。每次从原方法取得上下界，保留上限不包含在扫描内的语义，不跨刻保存干燥判断。

`borders` 在四个正负坐标组合各保留四个区块。召唤和定位都明确写出小数坐标，避免整数 X、Z 被命令解释为方块中心。每轮对 68 头牛逐头核对区块交界处的着地点和停稳位置。四个交点各只留一个不同方向的支撑方块，再移除最后一个。另测从四个方向撞向相邻区块的石墙和落到交点附近的单个栅栏。每次清场后按服务端游戏时间等待至少 22 刻，避免仍在死亡动画中的实体推开下一批。自动模式还切换到安全、关闭和恢复，核验各阶段计数与实际落点。

`sweep` 在正负坐标的四处场地各生成 20 头牛。其中 64 头带水平初速度，分别撞向四个方向的石墙。另有 16 头落到区块交界、下半砖、栅栏和活板门上。用每头牛独有的标签检查坐标与在地状态，再过 350 毫秒复核。一次移动可能产生多次形状查找，命中次数不能换算成实体数。

`watch` 让两个真实协议客户端分别在正负坐标活动。先预加载两处 13×13 区域。每个客户端核对起始 109 个区块，再逐步比对视野中心以及加载和卸载包的坐标和顺序。参考值由两个独立构造的可见集合求差得到。测试覆盖同一区块内平移、垂直跨段、八个方向相邻移动、跨两个区块回退、同进程切换模式和额外模组保护。

`support` 在相隔较远的四处放置 52 头牛，核对普通方块、四方交界、区块边缘、下半砖和栅栏的着地高度。移走部分实体脚下的方块后再次核对。检查启动比对、同进程模式切换和额外模组保护。

`fluids` 在四处放置 40 头牛。每轮检查干地、水、含水台阶、岩浆和从干地进入水中的状态变化。核对火焰剩余时间与摔落距离，另有空 Forge、额外模组和手动关闭的对照。

`walkers` 用 4 个协议客户端在四个独立围栏引导牛群。普通地面和区块边界旁的篝火、含水台阶、浆果丛、木栅栏分别验证区域线程查路及退回原版处理的情况。核对原版空服、额外模组和手动关闭三项对照，要求每处都有牛抵达玩家 3.5 格以内。

以下两组分别把脚下高度设到区段底部和顶部。每次启动先完成 128 次原版比对，两个 `auto` 轮次均须有 `walkVertical` 增量，`safe` 和 `off` 均须为零。目标筛选按 X、Z、Y 顺序短路读取，沿用原有立方体边界、候选次序与精确判定。

```powershell
node test/integration/walkers.mjs .work/v2-main low1 auto --feet=96
node test/integration/walkers.mjs .work/v2-main high1 auto --feet=111
```

`dispatch-2` 和 `dispatch-4` 在四个围栏各放 128 只动物。分别用 2、4 个工作线程检查采样、选择、安全模式、关闭和恢复。读取每只动物的繁殖冷却值，要求每段减少量等于经过的游戏刻。额外检查手动关闭采样的固定调度和加载未信任模组时的保护路径。停服后核对分区、持久化实体类型和 512 个 UUID。

`spawning` 用 4 个客户端分别移动到两个区块中心、127.9999 格内和恰好 128 格处。与关闭优化、加载测试模组的原版查找结果对照。每组核对 13 轮，检查旁观、重连、跨维度和降至 3 人时的回退，同时要求世界更新和查询命令都实际经过各自的筛选路径。

`cpu` 和 `cpu-guard` 在四处各放 100 只牛，检查短窗与长窗的跨度、各线程占核和工作计数。自动模式下依次切换 auto、safe、off 和 auto。另测保护模式。轻负载时个别短窗允许为零，持续并行工作期间必须能读到区域 CPU 时间。

`viewers` 使用 4 个协议客户端，分区放置 108 个盔甲架。每轮逐一核对每个玩家看到的 36 个实体，检查旧配对移除、重复生成、模式切换和断线重连。另设空 Forge、关闭跟踪窗口和未信任模组三个对照。

`steps`、`steps-immediate` 和 `steps-guard` 在 4 处使用真实的 Forge 生物更新，主动调用原版脚步方法。12 只可发声的牛各触发 16 对效果和 2 次单项效果，4 只静音牛各触发 17 次 STEP。先在没有脚步的窗口测量静止牛的交接。含模组的区域线程每次动物更新都把呼吸和装备检查分别交还给世界线程。用同一窗口的 `ownerCalls` 增量减去两倍的 `animalTicks` 增量后，再按原门槛检查脚步与环境声。脚步至少需要 284 次交接，允许最多 16 次额外环境声，拆开每对效果则至少需要 476 次。批处理轮数和峰值仍按交接总数核验。另测空气、无效果、事件取消、safe、off 和重新开启。未信任的探针必须留在世界线程。逐次唤醒对照单独关闭 `owner-batching`。两个并行版本均核对请求总数与独占轮次。

O 在 `BlockPageMixin` 中让新建页复用本次原版解码结果。只有所有者能为原版方块容器建页，并在冷读时清理已淘汰的引用。读取前固定当前页数组，写入造成的失效不会让迟到的结果填入新页。页未就绪、额度用尽或所有者检查失败时沿用原版读取。比较 `regionforge status` 中的 `blockPageCreated`、`blockPageEvicted` 和 `blockPageLimited` 时保留相同的加载路线与写入条件。

`pages-expanded` 以 2,048 页上限重复相同的 640 段扫描，要求有效页数实际超过 512，校验调色板变更、模式切换、重载、重启后再次写入。核心测试 `ExpandedPageTest` 使用 1,024 个区块段的循环访问、两次环绕和延迟写入旧页，另核对每刻探测预算。

`pages-pressure` 和 `pages-fifo` 先彻底清空缓存，再读两个远端区块段。每批对照一个列中的 16 个区块段，同时对比两处热区内的每个方块。40 批扫描 640 段，检查旧页被淘汰、延迟淘汰计数、写入失效和重启。两个用例只改变 `protect-hot-pages`。两者都保留 512 页上限。

`pages`、`pages-guard`、`pages-off` 和 `pages-base` 验证两个远处区块段在反复改动、调色板扩容、液体反应、卸载及重启后的结果。可另用 `node test/integration/crossover.mjs .work/v2-main triala auto 4 --block-pages` 单独测量缓存，第二次换用未使用过的名称与参数 `2` 反转顺序。脚本关闭实体并行，在同一进程轮换 8 个采样窗口，结束后恢复配置。

`blockjobs`、`blockjobs-create` 和 `blockjobs-disabled` 验证木桶与 Create 电机的实例绑定、任务撤销、替换失效、重开存档及独立关闭。`packets`、`packets-guard`、`packets-off` 和 `packets-base` 各检查两条本机协议连接的实际消息文本、目的地区块坐标及压缩策略计数。

`sections`、`sections-base`、`sections-guard` 和 `sections-off` 对照小范围实体查询的结果、顺序、提前停止及重启。最后一组只装 RegionForge，设置 `small-section-queries=false`。

`moving`、`moving-guard` 和 `moving-disabled` 分别检查已信任、默认保护、关闭普通实体时钟三种条件。前两组让一项实体计算暂停，连续迁移三次。强制保存前后相隔至少三个游戏刻，最终目标均须显示 `queued=1`、`ticks=cellSamples=cellBusyMS=0`，且没有占用工作线程。释放旧计算后只在最后位置提交一次。`v2-noentity` 使用相同的探针，设置 `entity-clocks=false`。`goals`、`goals-guard` 和 `goals-base` 分别用四名协议客户端对照生物的诱饵和攻击选择。

`sim-guard` 在未信任探针的条件下，检查 `safe`、工作线程抛错、`off`、重新启用与主线程提交。`residents` 使用两个回环协议客户端，测量跨区、跨维度、重连、模式切换、营火换料与重启。`utility` 和 `strict-three` 使用相同的三个模组，后者保持严格保护。`additional` 多装一个 Jade 验证组合不匹配，`feature-only` 单独允许探针环境中的营火时钟。需要核心或探针的目录应分别使用同一份生产 JAR 和同一份探针。保持空 Forge 对照目录的 `mods/` 为空。

### 存储、方块页与 Forge 模组定向复测

`packing`、`arrivals`、`tick-index`、`autosave` 各有三种配置，加上三项独立的编码对照，共 15 项，每项启动两次。后缀指套件的用例名。

| 用例 | 目录 | 对照条件 |
| --- | --- | --- |
| 四项无后缀 | `v2-main` | 仅区域核心，默认自动模式 |
| 四项 `-off` | `v2-native` | `native-storage` 同时关闭[运维表](OPERATIONS.md#批量传送随机刻与存盘)中的六项开关 |
| 四项 `-guard` | `v2-probe` | 即使已信任测试探针，额外模组仍触发保护 |
| `packing-base` | `clean` | 空 Forge，提供存档对照 |
| `packing-uniform` | `v2-uniform` | `uniform-only` 开启单一状态检查，关闭混合编码 |
| `packing-mixed` | `v2-mixed` | `mixed-only` 关闭单一状态检查，开启混合编码 |

每个编码用例检查 348 个位置，覆盖带属性的单一状态、首尾不同、残留未用编号和 81 项调色板。每次 `save-all flush` 并正常停服后，读取 4 个区块各 24 段，比较 96 段的调色板顺序、属性和长整数数组。两次摘要都须匹配 `tools/storage-cases.mjs` 固定的空 Forge 结果。自动模式和两个单项模式还依次切换 `safe`、`off`、`auto`，分别核对 `active` 与 `encoding`。

- 开启单一状态检查时要求 `uniform > 0` 且 `mixed >= 12`。开启混合编码时要求 `converted >= 12` 且 `compacted >= 8`。从进程启动时就关闭或受到保护的一组计数应为零。模式切换过程中使用累计值。
- `SectionEncoding.remap` 在更改数组或调用原转换器之前验证全部 4,096 个编号，按首次出现的顺序建表。4 位打包独立判断。仅对主线程上的原版方块状态容器、对应策略和注册表生效，保持原版线程检测。见 `SectionEncodingTest`。
- `arrivals` 核对四个目标的持票、主动准备去重、到期释放、模式切换和重启清理。`ArrivalHoldsTest` 另查申请中途出错后的回滚与计数。`FlushGroupTest` 在辅助线程开始写入后关闭写入池，再注入一次 `IOException`。已领取的两项各执行一次，所属邮箱按原顺序通知，仅失败项收到该异常，关池后不能领取下一批。工厂在入队前后抛错时，还要核对写入只被领取一次，完成通知按输入顺序送达，某一条通知失败不会截断其余通知。实际磁盘故障、异常断电和恢复仍需另行验证。 单线程 `ForkJoinPool` 无法创建补偿线程时，邮箱仍须等到所有写入结束，恢复中断标记，再按顺序通知两项结果。
- `tick-index` 每轮核对 24 次更新、方块和流体回调、抽样复查计数以及 `mismatches=0`。`autosave` 检查暂停、每刻上限和 64 个落盘位置。其取样早于第 1,650 刻，中段及后段预算另见 `SavePacerTest`。

使用新前缀 `r59t`，先按上表准备 15 组存储复测的 6 个目录，再增加 `v2-nopage`，用于关闭方块页缓存的对照。`pages` 和 `pages-pressure` 复用 `v2-main`。新增 7 组 Forge 场景使用下表中的目录，其中 `auto` 也复用 `v2-main`。总共需要 13 个独立目录，对应 25 组定向计划。

| Forge 场景 | 目录 | 核对内容 |
| --- | --- | --- |
| `create` | `v2-create` | Create、配套依赖和通用模组组合 |
| `additional` | `v2-extra` | 额外加入 Jade 后，精确组合应失配 |
| `auto` | `v2-main` | 仅带区域核心的自动模式对照 |
| `mods` | `v2-mods` | 通用模组组合的默认保护 |
| `feature-only` | `v2-scope` | 只为探针放行营火时钟 |
| `strict-three` | `v2-strict` | 三模组组合使用严格保护 |
| `utility` | `v2-utility` | 三模组和内嵌依赖按清单精确匹配 |

```powershell
node test/integration/suite.mjs .work r59t packing packing-off packing-guard packing-base packing-uniform packing-mixed arrivals arrivals-off arrivals-guard tick-index tick-index-off tick-index-guard autosave autosave-off autosave-guard
node test/integration/storage-cases-test.mjs .work r59t
node test/integration/suite.mjs .work r59t pages pages-pressure pages-off
node test/integration/suite.mjs .work r59t create additional auto mods feature-only strict-three utility
node tools/Results.mjs --partial .work r59t
```

### Forge 兼容矩阵

使用本次构建的核心、安装工具和探针。按上文准备 10 个专用测试目录并单独确认 EULA。目录和 `prepare.mjs` 模式的对应关系如下。

| 目录 | 准备模式 | 主要检查 |
| --- | --- | --- |
| `v2-main` | `auto` | 无第三方模组的对照 |
| `v2-probe`、`v2-immediate`、`v2-api` | `probe`、`immediate`、`api` | 批量交回、立即交回、未审核探针 |
| `v2-scope` | `scoped` | 只允许探针的营火时钟 |
| `v2-utility`、`v2-strict`、`v2-extra` | `utility`、`utility-strict`、`utility-extra` | 精确组合、相同 JAR 的严格保护、额外加入 Jade |
| `v2-mods`、`v2-create` | `mods`、`create` | 七模组组合及加入机械动力的组合 |

```powershell
node test/integration/forge-matrix.test.mjs
node test/integration/suite.mjs .work f59a --forge-matrix
```

第一条离线检查矩阵定义、模组清单、续跑校验及交回分页进度。第二条使用独立编号，先核对第三方 JAR 集合和 SHA-512，再串行运行 30 项测试。它复用常规套件的 14 个用例，加上 10 组诊断、3 组攀爬跳跃和 3 组交回记录检查。结果写入 `.work/suite-f59a/forge-matrix.json`，包含启动次数、制品、各项结果及 5 份存档审计的 SHA-256。续跑会重新比对当前制品、结果摘要和审计数据。失败时先看同目录的日志。核心、探针、脚本或配置改变后请使用新编号。常规发行清单仍为 147 项。

攀爬测试在四个远区放置模组梯子和跳台，让 16 只牛在真实 Forge 更新内调用原版攀爬和跳跃方法。检查速度钳制、两次跳跃系数读取、Forge 跳跃事件、回调线程以及与冻结快照的逐类计数。前四轮使用支撑方块的系数 1.25，末轮验证脚下系数 0.75 优先且仍读取支撑方块。未审核探针、`safe` 和 `off` 均应保持串行。该用例不会授予真实整合包任何额外权限。

侧边梯子的两项补充测试使用新的世界名，仅为各自的新世界写入 Forge 测试设置。两组脚下都为空气，身体东侧接触梯子。只有开启完整碰撞箱检查的第二组应命中相邻梯子并限制下降速度。两组都必须在世界线程执行完整的 Forge 梯子判断。

```powershell
node test/integration/climbing.mjs .work/v2-probe side1 probe --side
node test/integration/climbing.mjs .work/v2-probe side2 probe --side-full
```

另运行 `node test/integration/compat-controls.mjs .work gates1` 核对六个启动条件。它只接受带有测试标记、制品与本次构建一致的 `v2-main` 和 `v2-api` 副本，复用测试配置日志，逐组恢复原文件。六项分别检查单工作线程、精确组合缺项、只审核漏斗时的机器依赖、关闭全部实时功能、配置禁用引擎，以及计分板计分条件。关闭计划刻总开关后，即使计划刻回调子开关仍为默认值，其他实时功能也全部关闭时，空服的 `status` 和 `compat report` 都应报告 `liveGuard=off`。

`reports` 按阶段保留两维度及计分板切换前后的 15 份报告。每份先检查八项保护的顺序和数量，再建立索引。另核对 `scheduled` 的 `unpreparedQueueGuard`，计分板限制并行回调时，原版队首跟踪资格不变。增删非虚拟计分项后，等上次维度调度结果和当前保护原因同时更新。此时维度、实体、计划刻、随机刻和漏斗受限，机器、熔炉和营火状态保持不变。

额外的冲突测试单独运行。完成[掉落物竞争](../test/drop-compat/README.md)和[读取回调](../test/read-compat/README.md)的实服步骤后，使用各自的测试目录核对诊断与实际回退。先完成读取测试的两次启动，再执行以下命令，以免占用其测试结果目录。

```powershell
node test/integration/compat-report.mjs $dropServer dropdiag1 drop-conflict
node test/integration/compat-report.mjs "$readSuite/control" readdiag1 read-control
node test/integration/compat-report.mjs "$readSuite/supplier" readdiag2 read-supplier
node test/integration/compat-report.mjs "$readSuite/storage" readdiag3 read-storage
```

### 操作归属和 Forge 库存回归

这些用例使用上表中的隔离目录、相同构建及锁定的测试模组。一次只开一个服务端。每次重跑换新编号。所有带探针的脚本仅用于标记为 `.regionforge-test-only` 的测试副本。先按上文核对 Java 17、服务端安装、依赖和 EULA，勿从生产服复制世界或信任名单。

```powershell
node --test test/integration/compat-activity.test.mjs test/integration/forge-logistics.test.mjs test/integration/create-inventory.test.mjs
node test/integration/compat-activity.mjs .work/v2-main a1 auto
node test/integration/compat-activity.mjs .work/v2-probe a2 probe
node test/integration/compat-activity.mjs .work/v2-api a3 guard
node test/integration/compat-activity.mjs .work/v2-create a4 create
node test/integration/compat-activity.mjs .work/v2-create a5 clocks
node test/integration/activity-cost.mjs .work/v2-main time1 auto
node test/integration/activity-cost.mjs .work/v2-probe time2 probe
node test/integration/suite.mjs .work a6 plants plants-guard circuits circuits-guard hoppers hoppers-guard
node tools/Results.mjs --partial .work a6
node test/integration/stock-hoppers.mjs .work/v2-main h1
node test/integration/forge-inventory.mjs .work/v2-probe i1 probe
node test/integration/forge-inventory.mjs .work/v2-api i2 guard
node test/integration/forge-inventory.mjs .work/v2-immediate i3 immediate
node test/integration/inventory-plan.mjs .work/v2-api plan1
node test/integration/inventory-guard.mjs .work/v2-api guard1
node test/integration/forge-recipes.mjs .work/v2-api r1 strict
node test/integration/forge-recipes.mjs .work/v2-api r2 machines
node test/integration/forge-recipes.mjs .work/v2-api r3 furnaces
```

- `compat-activity` 校验开关、冻结、清空、分页、跨维度读取及八项计数。每组 128 条漏斗链应完成 512 次成功搬运。`clocks` 只在锁定的 Create 测试组合上临时审核熔炉与营火计时，验证这两类计时有实际应用，其余六项仍受限。脚本退出时还原配置。作物、电路和攀爬场景另核对实际方块、分发位置和交回原因。
- `activity-cost` 在 4 个远区放置 128 头无 AI 牛和 256 个漏斗，预热后按关、开、开、关、开、关、关、开的顺序采集 8 个约 6 秒的独立窗口。通过 `health mark` 和 `health since` 记录每个窗口的刻数、工作时间和 TPS。只比较同一启动中的两种采样状态，不能用来推算在线人数或与旧版比较。
- 漏斗需要两组对照。混装探针会注册 Forge 物品能力回调，1,584 次成功搬运必须留在世界线程。`stock-hoppers` 使用无探针的空 Forge 加核心，核对四个远区的 144 条链、24 个比较器、冷却间隔、红石锁定、并行峰值和两次停服后的 432 个容器。旧发布制品的验收仍按原核心与探针哈希对核验。
- `forge-inventory` 检查无普通标签的物品能力序列化、分面处理器的模拟和真实提交、拒绝插入及提取、冷却回调归属和二次启动。
- `inventory-plan` 在 4 个远区的 36 个木桶上登记 40 个计划，要求 8 个提交、28 个失效、4 个取消。两个竞争计划只允许一个提交。两次启动分别核对全部槽位及 108 个反序列化后的物品能力，详见[接入示例](API.md#使用-forge-物品能力规划一次整理)。
- `inventory-guard` 检查关闭后零查询、非主线程拒绝、能力缺失、处理器更换、校验中取消、限额变化、385 与 129 的计数差、256 槽及 256 KiB 边界和异常恢复。测试会故意让三个回调抛出受控异常，当前任务必须异常结束，后续任务仍须提交。
- `forge-recipes` 临时切换三组实验配置，退出时还原。对 32 台炉子的自定义配方、仅实现 `Recipe` 的包装、普通配方、原地清空产物和同一管理器内移除配方逐项检查。要求每次活动刻只匹配、组装各一次，失效后的首个世界刻不能沿用旧进度。中断后先检查测试配置备份和日志，再恢复测试目录。

#### 模组库存与跨区块管道

另建一个 `machine-create` 隔离测试目录。先按[锁定清单](../test/integration/inventory-mods.json)补齐测试模组，再按自己的 EULA 决定启动。准备脚本只接受带标记、未运行的严格测试副本，先校验本地核心、探针及原有 8 个模组。新增文件优先读 `.work/mod-cache`，缺失时只访问清单中的 Modrinth CDN 地址。全部长度和 SHA-512 通过后才写入测试目录。不要把这些第三方文件、探针或测试世界放入发行包。

```powershell
node test/integration/prepare.mjs $base .work/v2-inventory machine-create
node test/integration/inventory-pack.mjs prepare .work/v2-inventory
node test/integration/inventory-pack.mjs check .work/v2-inventory
node test/integration/inventory-plan.mjs .work/v2-inventory mixplan1 --industrial
node test/integration/inventory-guard.mjs .work/v2-inventory mixguard1 --industrial
node test/integration/mod-inventory.mjs .work/v2-inventory store1
node test/integration/inventory-remainder.mjs .work/v2-inventory rem1
node test/integration/pipe-transfer.mjs .work/v2-inventory pipe1
```

`inventory-plan`、`inventory-guard` 和下文的 `energy-plan` 在混装复测时需要 `--industrial`。省略这个参数时仍只接受核心和探针。添加参数后要求全部 16 个锁定文件、空信任列表和严格配置，分三页核对 21 个额外模组 ID 及八项保护。两种环境使用相同的竞争、取消、回调异常和数据断言，混装模式还会在异常恢复后复查保护状态。

另做一份只加载同一组第三方模组的 Forge 对照。仍需在自己的测试目录中单独确认 EULA。比较命令检查两组第三方 JAR 的摘要和两次停服后的物品明细。

```powershell
node test/integration/prepare.mjs $base .work/v2-pipebase baseline
node test/integration/inventory-pack.mjs prepare-baseline .work/v2-pipebase
node test/integration/pipe-transfer.mjs .work/v2-pipebase pipe1 baseline
node test/integration/pipe-transfer.mjs compare .work/v2-pipebase/test-results/rf-pipetransfer-pipe1.json .work/v2-inventory/test-results/rf-pipetransfer-pipe1.json
```

新增 Sophisticated Storage、Pipez、Mekanism、AE2、Refined Storage 和必需前置 Sophisticated Core、GuideME。Pipez 1.2.26 在 Modrinth 标记为 alpha。另加的 Sophisticated Backpacks 仅供对照。移除它时，Storage 1.5.34 的配方进度引用了 33 个缺失的背包物品，纯 Forge 混装服与加载核心和探针的混装服报告了相同错误。保留 `lab.mjs` 对 ERROR 的失败判定。

- `mod-inventory` 通过实际方块的上表面物品能力检查 Storage 木桶、Mekanism 基础储物箱、AE2 陨石箱、Refined Storage 接口、Create 物品保险库和农夫乐事木篮。4 个远区每种各放一对，一边允许提交，另一边在提交前改写。要求 24 次提交和 24 次失效。分别在首次写入后、4 个区块卸载重载后、整服重启后读取 48 个容器共 504 件带标签物品。第二次启动只读取，不重复写入。
- `pipe-transfer` 用 4 条真实 Pipez 物品管道跨区块搬运。先让接收端的原版木桶满载至少 40 刻，检查 36 件带标签货物都留在源桶，再原位换成 Storage 木桶，让原管道自行识别并送达。确认两端共 8 个区块卸载重载后仍保持连接，重启后沿用原连接再送 36 件。停服后从区块文件核对端口、槽位、标签和掉落物。

- `inventory-remainder` 在 4 个远区各放置农夫乐事木篮、AE2 陨石箱、单个 Create 保险库和 Sophisticated Storage 木桶。第一槽预存 62 件。前三类从第二槽取出 4 件同标签物品，模拟和实际插入都应退回 2 件，并将真实余量放回第二槽。木桶会自动合并同类物品，4 件由主线程单独持有。锁定版本对第一槽模拟插入时返回 2 件且库存不变，实际插入时分配到两槽，余量为 0。重载和重启后各检查 16 个容器、共 1,056 件物品。

三项测试在有 Soil 的副本中都会分页读取 `regionforge compat report`，逐一核对 21 个额外模组 ID 的八项保护，包含探针和嵌套模组。运行 `node --test test/integration/inventory-pack.test.mjs` 可离线检查名单、分页、区块重载和货物对照的判定逻辑。

#### 玩家、能源及存档验证

以下用例各自使用新标签，同一测试目录内逐个执行。先按前文构建核心和探针、准备隔离副本并确认 EULA。`v2-api` 是默认保护加探针，`v2-strict` 是三个锁定的服务端模组且无探针，`v2-inventory` 是已通过清单检查的 16 模组加探针。既有同名世界、日志或结果文件时换一个标签。

```sh
node --test test/integration/teleport.test.mjs test/integration/lab.test.mjs test/integration/shutdown-phases.test.mjs
node test/integration/player-reentry.mjs .work/v2-api player1
node test/integration/session-rejoin.mjs .work/v2-strict join1
node test/integration/container-reopen.mjs .work/v2-strict menu1
node test/integration/save-timings.mjs .work/v2-strict save1
node test/integration/energy-plan.mjs .work/v2-api energy1
node test/integration/energy-plan.mjs .work/v2-inventory mixenergy1 --industrial
node test/integration/real-energy.mjs .work/v2-inventory charge1
```

共用 `lab.mjs` 的用例须在最后一批 `save-all flush` 中看到 `Saved the game`。发送 `stop` 后，先核对 `Stopping server`，再核对全维度保存完成。Soil 的工作线程停止记录可以早于 `Stopping server`，但必须出现在发送 `stop` 之后。独立任务未能停止的警告、进程收到信号、非零退出或停服耗时达到 85 秒均判失败。以进程退出时刻计算耗时，等输出流关闭后再检查末尾日志。正常停服和重启读回不能证明断电后可恢复。

每次启动在控制台记录旁独占创建 `<记录名>.log.exit.json`。`finalFlushMs` 计量用例结束后最后一批 `save-all flush` 从发出到完整回执的毫秒数，未确认时为 `null`。`stopMs` 以单调时钟记录发送 `stop` 到子进程退出，缺少任一端时为 `null`。`timedOut` 同时检查截止定时器和退出耗时。`exitCode` 与 `signal` 分开记录，启动失败时可能都为空。即使有退出回执，日志写入失败、退出异常、存档核验失败的轮次也不能计为通过。

若控制台出现 `Final save begin`，须在全维度保存完成后、`All worker threads stopped` 之前看到 `Final save end`。两个标记上的写入统计均为同一个池的累计值，差值只代表本阶段认领的批次和条目。`writeErrors` 必须持续为零。旧版和未接手写入池的场景仍按原有停服规则判断。

停服超时时，可用 `node test/integration/shutdown-phases.mjs .work/v2-main/test-results/rf-smallqueues-sample1.log` 离线读取一次启动的完整控制台记录。最后一批 `save-all flush` 必须在唯一的 `>>> stop` 前收到服务端保存提示及同号 `RF_END_n_DONE` 回执。停服指令后重复出现保存成功或批次回执也会拒绝解析。JSON 的 `stopToSavedSeconds` 从服务端打印 `Stopping server` 算到全维度保存完成。每个 `secondsToNextMarker` 从该维度的区块保存提示算到下一维度提示或全维度保存完成。间隔按日志整秒计算，包含等待和其他工作，不能用作磁盘写入耗时或进程退出耗时。缺少原版维度、时间字段非法、停服起点早于指令、重复标记、混合世界、末批保存至停服期间跨午夜或时钟倒退会拒绝解析。解析成功仍需按上述规则判定停服结果。

- `player-reentry` 用一名回环客户端登记同一脉冲到期的两个计时任务。首个回调同步调用分发入口，顺序必须是 `enter,return,second`，两者各提交一次。带着一项计时和一项模拟退出，两者均须返回 `STALE`，会话、计时、模拟和常驻时钟归零。
- `session-rejoin` 验证主世界到下界、退出、原地重新登录和返回主世界。检查客户端背包更新、服务端在线实例和停服后的玩家文件，带标签的 7 个绿宝石必须保持不变。`container-reopen` 以生存模式打开木桶，快速移动 7 张带标签的纸，关闭、保存并重新打开。停服后分别核对木桶、玩家背包和掉落物。
- 这些客户端用例一次只连接一名原版协议客户端，临时离线配置仅绑定回环地址，结束后恢复测试模板。它们不能证明完整 Forge 客户端握手或模组菜单可以使用。验收模组菜单需要另用与服务端匹配的 Forge 客户端登录无探针副本，核对打开、取放、重连及重启后的双端数量。
- `save-timings` 在两次启动中分别执行 `save-all`、`save-all flush` 和 `regionforge status`。逐项验证耗时、区块保存阶段、峰值及重启归零，再读取停服后的两个带标签槽位。严格组合中分批存盘和并行写入仍须关闭。字段解释见[运行手册](OPERATIONS.md#批量传送随机刻与存盘)。
- `energy-plan` 验证 21 种结果，涵盖能力消失、更换包装、旧提供者仍有效、读取中关停再开启、跨能力重入、取消和异常恢复。四项读数中任一变化都会中止后续读取。另检查非主线程调用在查询能力前即被拒绝。捕获、复核、提交各注入一次受控异常，要求 `blockJobErrors=3`、`errors=0`，完成后无后续能力调用。
- `real-energy` 在四个远区各放一台空 Mekanism 粉碎机和一个独立的 Refined Storage 控制器。每台同时登记两个供电计划，要求一个提交、一个失效，合计接收 12,400 FE。第二次启动只读。每次停服后从区块 NBT 核对粉碎机的焦耳数，并从 `data/refinedstorage_networks.dat` 核对控制器的坐标与余额。完整混装组合逐页复核八项保护。

以上用例验证的是指定组合的功能和存档。要单独核对正常开服路径，可以另建一份 `auto` 隔离副本，只放入通过同一组 SHA-512 校验的 16 个模组和对应核心。保持默认严格配置、普通生存地形、视距和模拟距离 10、正版验证和回环地址。用原启动脚本开服后执行 `forge mods`、`regionforge compat report 1` 至 `3`、`regionforge status`、`regionforge health`。确认 20 个额外模组 ID 均受八项保护。放置物品和模组方块，用原版熔炉烧炼一件铁矿石，正常保存并停止。重启同一世界后先核对原物品和产物，避免重新投料掩盖丢失。

#### 工业模组断电、堵塞和恢复

沿用前述 `v2-inventory` 和 `v2-pipebase`。Create 两组使用下节的 `base-create` 和 `v2-create`，只装原有 8 个锁定模组，后者另加核心。另按[供电对照探针](../test/power-control/README.md)准备无 Soil 的 `v2-powerbase`。每次重跑换新编号。以下脚本均需独立测试目录和已确认的 EULA。探针只在带测试标记的专用世界执行供电命令。

```powershell
node --test test/integration/pipe-partial.test.mjs test/integration/create-production.test.mjs
node test/integration/pipe-partial.mjs .work/v2-pipebase pp1 baseline
node test/integration/pipe-partial.mjs .work/v2-inventory pp1 strict
node test/integration/pipe-partial.mjs compare .work/v2-pipebase/test-results/rf-pipepartial-pp1.json .work/v2-inventory/test-results/rf-pipepartial-pp1.json
node test/integration/ae-network.mjs .work/v2-pipebase ae1 baseline
node test/integration/ae-network.mjs .work/v2-inventory ae1 strict
node test/integration/ae-network.mjs compare .work/v2-pipebase/test-results/rf-aenetwork-ae1.json .work/v2-inventory/test-results/rf-aenetwork-ae1.json
node test/integration/create-production.mjs .work/base-create cp1 baseline
node test/integration/create-production.mjs .work/v2-create cp1 strict
node test/integration/create-production.mjs compare .work/base-create/test-results/rf-createproduction-cp1.json .work/v2-create/test-results/rf-createproduction-cp1.json
node test/integration/mekanism-machine.mjs .work/v2-powerbase mek1 baseline
node test/integration/mekanism-machine.mjs .work/v2-inventory mek1 strict
node test/integration/mekanism-machine.mjs compare .work/v2-powerbase/test-results/rf-mekmachine-mek1.json .work/v2-inventory/test-results/rf-mekmachine-mek1.json
node test/integration/crusher-pipe.mjs .work/v2-powerbase mix1 baseline
node test/integration/crusher-pipe.mjs .work/v2-inventory mix1 strict
node test/integration/crusher-pipe.mjs compare .work/v2-powerbase/test-results/rf-mekmachine-mix1.json .work/v2-inventory/test-results/rf-mekmachine-mix1.json
node test/integration/storage-network.mjs .work/v2-powerbase rs1 baseline
node test/integration/storage-network.mjs .work/v2-inventory rs1 strict
node test/integration/storage-network.mjs compare .work/v2-powerbase/test-results/rf-network-rs1.json .work/v2-inventory/test-results/rf-network-rs1.json
node test/integration/power-audit-test.mjs machines .work/v2-powerbase/test-results/rf-mekmachine-mek1.json .work/v2-inventory/test-results/rf-mekmachine-mek1.json
node test/integration/power-audit-test.mjs crusher-pipe .work/v2-powerbase/test-results/rf-mekmachine-mix1.json .work/v2-inventory/test-results/rf-mekmachine-mix1.json
node test/integration/power-audit-test.mjs networks .work/v2-powerbase/test-results/rf-network-rs1.json .work/v2-inventory/test-results/rf-network-rs1.json
```

| 场景 | 验收内容 |
| --- | --- |
| Pipez | 4 条管道只能先送达 8 件，28 件留在源端。重启后移除填充物，沿用原接收端送齐 36 件。检查整条线路的分次搬运，未推断单次插入调用返回的余量 |
| AE2 | 4 组接口和驱动器断电后先送出 8 件，另有 22 件留在 1k 单元。重启复电后送齐 30 件，核对完整标签和空单元 |
| Create | 4 台磨石加工第二份原料时拆下齿轮。检查停转、区块重载、重启、恢复转速与剩余加工时间，最终收到 8 份砂砾 |
| Mekanism | 4 台粉碎机由测试探针经 Forge Energy 供电。每台停在 50 刻和 10 FE。等 4 个旧方块实体均已移除且对应区块均已卸载，再恢复区块票并检查新实例。重启补电后每台产出 4 份沙子，剩余 210 FE |
| Mekanism 与 Pipez | 从上方投入砂岩，4 条管道从西面取出成品并跨区块送往木桶。每桶预放 63 份沙子，其余 26 格填满圆石。第一批每桶只接收 1 份，粉碎机内仍保留 1 份。重启后只移除圆石，确认原管道在补电前先取走留存成品。补电后每桶共 67 份，扣除预放的部分后共交付 16 份 |
| Refined Storage | 4 组普通控制器、线缆、输入器和外部存储。耗尽电量后第二批保持原位，补电后累计送达 72 件。重启后原线路先送出 16 件，断线时余下 20 件在输入端停留至少 45 刻。测试玩家逐条放回线缆后利用余电累计送达 108 件 |

前三项分别对照纯 Forge 和 Soil 的两次停服存档。后三项使用相同的供电命令类，分别检查无 Soil 的供电对照与 Soil 严格保护组。两种粉碎机场景共用命令和世界名称前缀，必须使用不同编号。存档核对包括 36 段管道的方向、物品数量和掉落实体。网络选择的槽位和实际消耗的电量可以不同，每组都要独立满足物品与供电约束。上述场景不覆盖自动合成、大型管网或多模组争用同一库存。

#### 物流与机械动力的存档对照

为每组组合各准备三个**全新**目录，第三方 JAR 必须与 `mods.json` 或 `mods.json` 加 `create.json` 的 SHA-512 完全一致。以 `create` 为例，用 `prepare.mjs` 的 `create` 模式另建 `.work/base-create` 和 `.work/scope-create`。在未启动过的 `base-create` 中只把 Soil 核心移出 `mods/`，留下锁定的第三方模组。另一个目录保留核心，在该测试副本的 `config/regionforge.properties` 中写入下列内容。保留 `v2-create` 作为默认严格保护对照。测试名单仅用于验证审核已通过时仍能保护真实回调，不能作为生产服建议。

```properties
workers=4
min-machines=8
trusted-mods=
compatibility-profile=strict
reviewed-mods.machines=balm,clumps,create,farmersdelight,ferritecore,flywheel,jade,kuma_api,mixinextras,modernfix,ponder,waystones
reviewed-mods.hoppers=balm,clumps,create,farmersdelight,ferritecore,flywheel,jade,kuma_api,mixinextras,modernfix,ponder,waystones
```

```powershell
node test/integration/forge-logistics.mjs .work/base-create b8 baseline
node test/integration/forge-logistics.mjs .work/v2-create t8 strict
node test/integration/forge-logistics.mjs .work/scope-create s8 scoped
node test/integration/forge-logistics.mjs compare .work/base-create/test-results/rf-logistics-b8.json .work/v2-create/test-results/rf-logistics-t8.json
node test/integration/forge-logistics.mjs compare .work/base-create/test-results/rf-logistics-b8.json .work/scope-create/test-results/rf-logistics-s8.json
node test/integration/create-inventory.mjs .work/base-create b8 baseline
node test/integration/create-inventory.mjs .work/v2-create t8 strict
node test/integration/create-inventory.mjs .work/scope-create s8 scoped
node test/integration/create-inventory.mjs compare .work/base-create/test-results/rf-createinventory-b8.json .work/v2-create/test-results/rf-createinventory-t8.json
node test/integration/create-inventory.mjs compare .work/base-create/test-results/rf-createinventory-b8.json .work/scope-create/test-results/rf-createinventory-s8.json
```

七模组组用 `mods` 模式准备 `base-mods` 和 `scope-mods`，两条单项名单均去掉 `create`、`flywheel`、`ponder`。将前五条物流命令的目录后缀 `-create` 换成 `-mods` 后执行。每个对照均启动两次，停服后再读取 Anvil。农夫乐事测试覆盖跨区块篮子、烹饪锅、相同物品的不同嵌套标签、满箱阻塞和排空，每阶段检查 8 个区块的 132 个容器。机械动力另核对仓库锁定、重启及放行后的 20 个容器和 44 件物品。比较时检查两阶段的完整库存摘要、相同第三方制品、审核状态和机器计数。

### 自定义读取回调

[读取兼容测试](../test/read-compat/README.md)在三个副本中分别只观察写入、改写读取任务、改写区域存储读取。每个副本首启和重启均要求只写一次。对照组保留并行解码，两种读取修改均要保留模组返回值、只执行一次且不进入解码线程。运行 `node test/read-compat/check.mjs record <组目录>` 保存匿名摘要。完整核心索引生成后，用 `node test/read-compat/check.mjs check` 离线核对。

### 线程交回诊断

按上文准备三个隔离测试服，使用未占用的测试编号。这个定向脚本单独运行，不改动原有回归清单或发布记录。

```powershell
node test/integration/handoffs.mjs .work/v2-probe trace1 probe
node test/integration/handoffs.mjs .work/v2-immediate trace2 immediate
node test/integration/handoffs.mjs .work/v2-api trace3 guard
```

两种唤醒方式都要对齐实体窗口的 `ownerCalls` 增量，按 4 个区域核对线程、装备、呼吸、脚步和时间字段。`probe` 还会在主世界和下界同时更新生物，核对每个维度实际接手的世界线程。未受信任探针应保持串行，交回数为零。脚本还检查默认关闭、覆盖计数、冻结、分页、清空及模式切换。用[运维命令](OPERATIONS.md#查看最近的线程交回)可手动复查。

### 实体回调与落沙检查

在 `live` 与 `serial` 两个独立副本中各启动两次。前者允许探针使用区域线程，后者保持串行。四个流体池里的苹果每刻各触发一次 `FluidType.setItemMovement`。探针在移动中把苹果寿命缩至当前年龄加一，再通过 Forge 的 `ItemExpireEvent` 取消销毁并延长寿命。每次基础更新和物品更新各检查一次流体推力、摔落系数和灭火属性。32 堆地面苹果都应触发自定义摩擦回调。单独放置的模组物品每刻应收到一次 `onEntityItemUpdate`。

另在每刻移动中点燃一只苹果，分别核对灭火音效和火焰免疫计时的两次判断。方块探针覆盖带实体上下文的碰撞形状、落地响应及速度系数，流体探针检查眼部查询和类型提供器。每个围栏原有生物中选一只猪、一只羊，分别放进自定义液体和放到模组垫块上。每刻四只猪各触发一次自定义游动和两次灭火查询，四只羊各触发一次摩擦查询。动物总数、物品计数、区块归属和停服存档仍使用原校验。

呼吸检查同时采样浸没和干燥动物。让四只羊在眼睛高度接触动态方块，核对窒息和碰撞形状的查询线程。对同一批动物装备和卸下模组物品，检查装备事件与属性回调。每轮还在四个围栏执行 24 个寻路样本，比较自定义方块和流体查询的调用顺序、返回值、游标和所属线程。在普通空服上不织入模组寻路保护。

在 `physics` 和 `physics-guard` 内，784 个落点中有 16 个是可替换的自定义方块。记录起沙、下方支撑判断、放置上下文构造和实际替换，核对后两次调用是否使用同一上下文并保留不同返回值。首启与重启停服后直接读区块文件，复核沉降材料和 16 处探针位置。

每逢合并检查，两个流体池临时换入模组物品，核对最大堆叠数的查询线程、原栈恢复和原版合并方法的进入与返回次数。计时段结束后，另在液体回调中临时挂载一个乘客，确认其首次 tick 也在世界所属线程，随后移除。首次启动和重启都使用 [同一组计数判据](../test/integration/drop-proof.mjs)。区域组还要在生物回调重叠期间测得真实掉落物更新，串行对照的区域更新数应为零。

运行 `node test/mixin-policy/check.mjs $base build/regionforge-1.20.1-0.5.9.jar` 可在不启动游戏的情况下检查[九个 Mixin 的 11 组保护](../test/mixin-policy/README.md)。609 组正反例包含漏掉同一方法中第二次调用、错误的调用方签名、重复注入和无效处理方法。此步骤只检查回退决策，实际线程归属要在实服核验。

额外的[竞争注入测试](../test/drop-compat/README.md)独立于 147 个标准场景和 5 项附加验证。该测试以更高优先级接管摩擦调用，检查掉落物能否退到世界所属线程，同时保留动物并行。按链接完成编译、准备、两次启动和存档复核。使用同一批新二进制更新发布记录时，先备份旧的 `docs/results/v0.5.9/drop-conflict.json`，再用通过审计的 `test-results/rf-live-<编号>-drop-compat.json` 替换。只保留这份匿名摘要。发布检查会验证三份 JAR 的记录、核心和探针与全套测试的一致性、回调数、并发峰值和存档实体总数。

### 完整核心回归与采集

`test/integration/cases.mjs` 定义完整矩阵。套件按顺序运行，每次只有一个服务器进程。每种场景使用新的世界名。`.work/suite-r59t/` 保留逐项日志及成功标记。重新执行同一前缀会核对产品、探针和已有结果的摘要，跳过已通过的用例。失败用例保留现场，修复后可用新前缀重跑特定名称。产品或探针改变后应整套重跑。从定向测试继续时只准备尚未创建的目录，保留已通过的记录。

```powershell
node test/integration/suite.mjs .work r59t
node tools/Results.mjs --partial .work r59t
```

确认完整计划的 147 项全部通过，并按下文的实体跟踪与关闭读取优化步骤刷新另外五份结果，再执行正式采集。`--collect` 会改写摘要、索引和图表，须事先保留旧记录。以下命令要求所有结果与同一套二进制匹配。

```powershell
node tools/Results.mjs --collect .work r59t
node tools/Results.mjs --check
node test/integration/storage-cases-test.mjs
node test/integration/step-proof-test.mjs
node test/integration/report.mjs
```

只重跑部分用例时，可以为对应项指定单独的前缀。

```powershell
node test/integration/suite.mjs .work verify2 live serial isolate cook
node test/integration/suite.mjs .work verify3 circuits circuits-guard hoppers hoppers-guard
node test/integration/suite.mjs .work verify4 flight
node tools/Results.mjs --collect .work r59t flight=verify4
```

最后一行演示如何仅替换 `flight` 的测试前缀。若有多个重跑用例，可追加多个 `用例名=前缀` 参数。所有摘要必须对应同一套生产和探针二进制。运行中可用 `node tools/Results.mjs --partial .work r59t` 核对已完成部分，该命令不会发布报告。

单个脚本也可独立运行。示例使用不同的世界名，不会覆盖套件世界。

```powershell
node test/integration/live.mjs .work/v2-probe inspect1 probe
node test/integration/audit.mjs .work/v2-probe rf-live-inspect1 live
node test/integration/verify.mjs .work/v2-main auto inspect2 --chunks
node test/integration/audit.mjs .work/v2-main rf-verify-inspect2 remote
node test/integration/players.mjs .work/v2-main inspect3 auto --terrain --same-world --mixed --rounds=10 --mobs-per-dimension=64 --samples=5
node test/integration/audit.mjs .work/v2-main rf-clients-inspect3 regional
node test/integration/benchmark.mjs .work/v2-main auto inspect4 5 --dense
node test/integration/audit.mjs .work/v2-main rf-bench-inspect4 machines
node test/integration/live.mjs .work/v2-main inspect5 auto --animals=160 --samples=3 --record-cpu
node test/integration/crossover.mjs .work/v2-main inspect6 auto 4
node test/integration/audit.mjs .work/v2-main rf-crossover-inspect6 crossover
```

`players.mjs` 为无账号的协议测试客户端单独创建仅绑定 `127.0.0.1` 的临时离线配置，测试三名客户端登录、收包、传送、存盘和退出，不能用于对外开服。正式模板和启动脚本测试保留正版验证。`audit.mjs` 只读已经停服的测试存档，解析 Anvil 区域文件中的区块与实体 NBT，核对数量、跨区块坐标、UUID 及物品。`launch.mjs` 在独立普通地形目录测试启动、存盘、重启和旁路入口。

`--record-cpu` 需要带 Java Flight Recorder 的 JDK 17。首轮服务器退出后，`tools/FlightCheck.java` 读取本机 JFR，统计各区域线程的执行样本、生物调用链和非零 CPU 负载。为避免暴露本机环境，请只分享统计摘要。

`crossover.mjs` 专用于标有 `.regionforge-test-only` 的空白实验目录。它暂时将区域线程设为 2 或 4，关闭实体以外的并行模块，同时固定关闭跟踪、实体元数据索引、生物选目标预筛、区块段查询、落点优先和快速压缩。完成后恢复原配置。每组预热两次，随后在原进程和原存档中切换 `off` 与 `auto`，分别以 01101001、10010110 为窗口顺序，1 表示并行。每个窗口都记录 Forge 的整服平均时间、最近一百刻的分位数、区域工作量与动物数量。

`tools/Results.mjs --collect` 要求完整结果及相符的构建摘要。它会重新扫描所有熔炉压力测试存档，逐台核对物品和进度。仅收录机器可读摘要，不收录整个控制台、世界、第三方二进制或个人目录。完整采集后，`--check` 可以用对应版本的结果重算并核验离线图表和验证记录的测量表。测量说明见 [VALIDATION.md](VALIDATION.md)。

## 0.5.9 普通地形和存档检查

[实服记录](SERVER-TESTING.md)和[离线图表](E5.html)对应 `docs/results/v0.5.9/travel.json` 中截至开发构建 J 的 32 轮历史数据，包含多个对照构建。此处没有 O 的 60 人性能结论。历史数据的摘要独立于后续核心集成索引。离线复核使用以下命令。

```sh
node tools/FieldResults.mjs --check
node test/integration/storage-proof-test.mjs
node test/integration/experiment-proof-test.mjs
node test/integration/field-proof-test.mjs
node test/integration/crowd-terrain-test.mjs
```

`FieldResults.mjs --inspect <目录>` 重新读取原始记录、独立停服盘点和适用的区域文件扫描结果，与公开摘要逐项核对。`--collect <目录>` 仅用于重建这份历史记录，还需要原 J 核心。O 的新测量请另用新标签和独立目录保存。公开文件不含原始世界、完整日志、测试账号或网络地址。

## 目的地和玩家移动复测

新测量使用仅有本轮核心的隔离目录。保留测试标记和已自行确认的 EULA，核心摘要须与本地构建一致。开始前模板须为 `online-mode=true`、`enable-rcon=false`、`server-ip=127.0.0.1` 和 `server-port=25565`，插件及管理员列表为空。脚本仅在回环地址测试临时离线客户端，结束后恢复模板。每次用新标签。先在 4/4 视距和模拟距离下做短测，再按机器容量安排 6/6 长测。

```sh
node test/integration/destinations.mjs .work/v2-main prepcheck
node test/integration/server-crowd.mjs .work/v2-main ocheck4 auto prepare 8 4 soak normal4
node test/integration/server-crowd.mjs .work/v2-main oworld6 auto prepare 60 120 soak normal6
```

`destinations.mjs` 用两次启动检查负坐标、世界边界、队列上限、模式切换和原版常加载票据。`prepare` 模式逐一确认加载状态，清理临时票据后搭建农场。分别记录活动窗口、退出、强制存盘和停服时间，停服后核对存档。多人脚本只提取 `uniform` 和 `mixed` 两个编码计数，混合编码须另用上面的独立用例验证。

### 三模组严格保护下的 40 客户端复测

单独新建 `utility-strict` 目录，使用已锁定的 Clumps、FerriteCore 和 ModernFix，保留 4 个工作线程、空信任列表和严格配置。Forge 还会列出内嵌的 MixinExtras。按上文准备 Forge 基座、模组缓存和测试依赖，先运行第一条命令，阅读并同意 EULA 后仅在新目录确认，再执行其余命令。每次更换标签，保留世界和日志供停服复核。

```sh
node test/integration/prepare.mjs "$base" .work/strict-crowd utility-strict
node test/integration/strict-crowd.mjs .work/strict-crowd forge40-4-a normal4
node test/integration/crowd-audit-test.mjs .work/strict-crowd forge40-4-a
node test/integration/strict-crowd-proof.mjs .work/strict-crowd forge40-4-a normal4
```

6/6 复测同时换用 `forge40-6-a` 与 `normal6`。脚本固定使用普通地形、预备目的地、40 个回环客户端和 60 个连续移动窗口。启动和停服时核对核心与模组，负载前后核对八项保护及触发的四个模组 ID，各阶段及每个窗口检查受保护路径的计数。记录中的 `mode=strict-three` 表示测试组合，实际服务端模式为 `serverMode=auto`。这组数据单独报告。原 `server-crowd.mjs` 仍只接受单核心，三模组结果不能用于替代单核心对照或代表 16 模组整包的在线容量。

[0.5.8 的 40 人短测和 60 人长测](SERVER-TESTING-058.md)由 `TravelResults.mjs` 和 [TRAVEL.html](TRAVEL.html) 保留。`travel-proof-test.mjs` 默认读取 0.5.9 的历史数据。

```sh
node tools/TravelResults.mjs --check
node test/integration/travel-proof-test.mjs
node test/integration/travel-health-test.mjs
node test/integration/disconnect-test.mjs
node plugin-bridge/test/farm-test.mjs
```

历史文件 `docs/results/v0.5.8/travel.json` 保留指标、逐窗口数据和校验值。`--check` 核对历史核心摘要、场景、时间顺序、连续覆盖、停服盘点计数及重算的统计值，并逐字比对生成的[离线图表](TRAVEL.html)。公开数据无法替代对原始存档的独立检查。`--collect <目录>` 仅用于同时持有 12 份指定标签的原始记录、匹配的停服盘点证据和构建文件时再生成摘要。完整日志、客户端身份和存档留在本地。用 `node test/integration/crowd-audit-test.mjs <停服测试根目录> <标签>` 对实际存档重算，再验证篡改后的记录会被拒绝。

## 独立的实体跟踪回归

从 0.5.4 起，单个玩家的实体跟踪更新省去了可取消的入口回调。四个调用点先做保守的水平视距检查。位掩码只用于确认该玩家尚未配对，哈希碰撞会交给原有代码复查。水平距离恰好等于视距、缺少连接或位置数据异常时都进入原逻辑。视距检查关闭或有其他模组时直接执行原方法。调用点的注入为可选，遇到优先级更高的改写时让出。

四组实体跟踪与下节的区域读取合计 5 组附加验证，单独执行。空 Forge 和自动模式复用 `clean` 与 `v2-main`。另外创建两个新目录。下列配置只适用于刚准备好、尚未启动的测试副本，`utility-strict` 会装入 Clumps、FerriteCore 和 ModernFix 并保留空信任名单。

```powershell
node test/integration/prepare.mjs $base .work/v2-trackoff auto
node test/integration/prepare.mjs $base .work/v2-trackguard utility-strict
Set-Content -LiteralPath .work/v2-trackoff/config/regionforge.properties -Value 'fast-tracking=false','entity-data-index=false' -Encoding ascii
```

按前文流程确认新目录的 EULA，确保所用编号在对应目录中未出现过，再逐项运行。

```powershell
node test/integration/tracking.mjs .work/clean track1 baseline
node test/integration/tracking.mjs .work/v2-main track2 auto
node test/integration/tracking.mjs .work/v2-trackoff track3 disabled
node test/integration/tracking.mjs .work/v2-trackguard track4 guard
```

客户端用坐标和实际收到的生成、移除包验证可见性，另比较牛的生命值、发光标记和客户端收到的实体元数据。自动模式还覆盖切换 `safe`、`off`、`auto` 后的连续更新。脚本使用本地临时端口，结束后恢复原 `server.properties`。核对各目录中的 `test-results/rf-tracking-<编号>.json`，按上面的顺序分别存为 `docs/results/v0.5.9/tracking/` 下的 `baseline.json`、`auto.json`、`disabled.json` 和 `guard.json`。

## 区域读取回归

`village` 和 `village-guard` 除了工作站绑定与重启，还让同一个村民在远处独立的堆肥桶上连续完成 24 次申请与释放。记录刚创建的区段、占用区段及相距两段的位置，确认距离结果、票据和回调线程均与原版一致。新测试覆盖图变化后的首次读取与同一次回调内的后续读取。两组都要求 `graphErrors=0`。

用 `node test/integration/prepare.mjs $base .work/v2-offread probe` 新建测试目录，按前文流程确认副本的 EULA 后执行下面的命令。只追加一次设置。

```powershell
Add-Content -LiteralPath .work/v2-offread/config/regionforge.properties -Value 'settled-poi-reads=false','lease-chunk-cache=false' -Encoding ascii
node test/integration/village.mjs .work/v2-offread t27-off probe --owner-reads --uncached
```

关闭读取优化时仍要求区域线程执行该测试，两个读取路径的新增计数应保持为零。复测后使用该目录下的 `test-results/rf-village-t27-off.json` 更新 `docs/results/v0.5.9/reads-disabled.json`。独立的实体跟踪复测结果分别保存在 `docs/results/v0.5.9/tracking/` 下，以模式命名。

## 复测区域分组

先运行 `java tools/Build.java - test`。在同一台空闲机器上，使用支持按线程统计分配量的 JDK 17。将同一份 `tools/MeasurePlan.java` 分别指向待比较版本的 `build/test-classes`。不要把两个版本放在同一个类路径中。

~~~powershell
java -XX:ActiveProcessorCount=2 -Xms192m -Xmx256m -cp build/test-classes tools/MeasurePlan.java
~~~

七种分布覆盖八处聚居区、分段连续输入、单个单元、短队列、较多实体、对角线和随机分散。固定种子生成输入，预热一遍全部场景。第二遍每种分布另预热 12 轮，取 17 轮的中位数。请先比较输入数、分组数、权重及结果摘要，再比较每次构建耗时和分配字节。建议每个版本独立启动五次，交替先后顺序。本工具只测分组，不启动游戏，也不推算 TPS。

### 0.4.7 与 0.4.8 的分组开销

在同一台本地机器上，两版各启动 5 个独立的 Java 进程。每对进程轮换先后顺序。下表取 5 个进程的中位数，时间单位为纳秒，分配量单位为字节，均按一次完整分组计算。两个版本的成员数、组数、总权重和结果摘要逐项相同。[原始样本与源码摘要](results/planner-047-048.json)可用于复核。这些数值不含实体更新、网络收发或存档时间。

| 输入分布 | 0.4.7 耗时 | 0.4.8 耗时 | 0.4.7 分配量 | 0.4.8 分配量 |
|---|---:|---:|---:|---:|
| village | 4856.5 | 3082.3 | 22744 | 7840 |
| split | 4002.5 | 2646.8 | 16656 | 6792 |
| cluster | 2610.5 | 1635 | 10080 | 5184 |
| line | 449.3 | 279.6 | 3160 | 1032 |
| dense | 16581 | 9432 | 62488 | 25768 |
| diagonal | 48656.1 | 19981.9 | 135344 | 36552 |
| random | 42657.6 | 27445.9 | 138064 | 49288 |

## 复测普通任务队列

在两份源码中各执行 `java tools/Build.java - test`，为两个版本分别生成 `build/test-classes`。把同一份 [MeasureMailbox.java](../tools/MeasureMailbox.java) 放进两个版本的 `tools/`，在两个目录中分别执行以下命令。

```sh
javac -proc:none -encoding UTF-8 -cp build/test-classes -d build/test-classes tools/MeasureMailbox.java
java -XX:ActiveProcessorCount=2 -Xms160m -Xmx160m -cp build/test-classes MeasureMailbox
```

两版各启动 8 个新 JVM，每对交替先后顺序。每个 JVM 运行两遍 6 种场景，取第二遍。每种场景预热 5 轮，再取 15 轮的中位数。下表展示 8 个 JVM 的中位数。末列统计 0.5.3 每批耗时更低的配对数。具体数值、顺序、输入指纹和源码摘要保存在[原始记录](results/mailbox-052-053.json)中。

| 场景 | 0.5.2 ns/批 | 0.5.3 ns/批 | 0.5.2 字节/批 | 0.5.3 字节/批 | 耗时更低 |
|---|---:|---:|---:|---:|---:|
| 单任务，允许并行 | 501.7 | 73.9 | 1136 | 208 | 8 / 8 |
| 16 个任务，指定串行 | 2357.5 | 579.5 | 5984 | 1672 | 8 / 8 |
| 128 个任务，指定串行 | 11857.1 | 4531.6 | 45496 | 12872 | 8 / 8 |
| 32 个任务，一个工作线程 | 3063.7 | 1149.2 | 11400 | 3272 | 8 / 8 |
| 32 个任务在同一单元 | 1899.8 | 1260.7 | 5424 | 3272 | 8 / 8 |
| 16 个分区任务，两个工作线程 | 14421 | 14521 | 6288 | 5664 | 2 / 8 |

计时包含入队、取快照、调度、计算、提交和完成通知。任务复用固定坐标，每批验证写入次序和结果，不加载世界。分配量只统计处理批次的线程。同一单元的场景会触发相邻单元检查，分散到不同区域的场景仍要构建区域计划。并行场景包含线程唤醒和等待开销，机器负载会影响结果。此处数据不能预测实服 TPS。

## 独立任务的取消、退让和交付

先按上文运行 `java tools/Build.java - test`。调度测试与游戏实例分开运行，保持 JDK、堆大小和处理器参数一致。使用同一份 `ClockCancelProbe.java` 在旧源码和候选源码各编译一次，两份结果分别保存为 `prior.jsonl` 和 `current.jsonl`。下面的命令在候选源码根目录执行，PowerShell 重定向请使用 UTF-8。

```powershell
javac --release 17 -encoding UTF-8 -cp build/test-classes -d build/test-classes test/clock/ClockCancelProbe.java test/clock/ClockRaceProbe.java test/clock/ClockReturnProbe.java test/clock/ClockPressureProbe.java test/clock/ClockStepsProbe.java test/clock/ClockBusyProbe.java
java -XX:ActiveProcessorCount=4 -cp build/test-classes dev.regionforge.core.ClockRaceProbe
java -XX:ActiveProcessorCount=4 -cp build/test-classes dev.regionforge.core.ClockReturnProbe
java -XX:ActiveProcessorCount=2 -Xms256m -Xmx256m -cp build/test-classes dev.regionforge.core.ClockCancelProbe > current.jsonl
node test/clock/check.mjs --self-test
node test/clock/check.mjs prior.jsonl current.jsonl
java -XX:ActiveProcessorCount=2 -Xms256m -Xmx256m -cp build/test-classes dev.regionforge.core.ClockPressureProbe > pressure.jsonl
node test/clock/check-pressure.mjs --self-test
node test/clock/check-pressure.mjs pressure.jsonl
java -XX:ActiveProcessorCount=2 -Xms256m -Xmx256m -cp build/test-classes dev.regionforge.core.ClockStepsProbe
java -XX:ActiveProcessorCount=2 -Xms256m -Xmx256m -cp build/test-classes dev.regionforge.core.ClockBusyProbe > busy.jsonl
```

- 取消对照使用固定上限 512。保持工作线程阻塞，分别在 1、256、8,192 个单元撤销 8,192 项，另在 8,192 个单元只撤销一项。单独记录调用方取消时间、主线程首次处理时间和全部处理时间。
- 竞态测试覆盖同批未开始的任务、正在运行的任务、被相邻单元挡住的任务以及停用后重新启用。返回测试让同批第二项再次阻塞，确认第一项返回后可立即交付取消并重用名额。
- 压力对照在同一构建中交替运行固定上限和自适应上限。每组热身 5 轮，统计 15 轮。分别检查捕获和提交的回调数、计算结果、每轮总耗时、批次数及各批耗时。拆成更多批可以减少一次停顿，也会增加排空积压所需的刻数。此测试不测游戏 TPS。
- 分配测试要求 JDK 支持按线程统计分配量。每单元分别排入 128 和 256 项，预热 12 次，测量连续 40 个脉冲。只统计工作线程分配，不包含主线程和取消方。
- `ClockBusyProbe` 将每次处理都标记为繁忙，分别对 8,192 个未加载任务与混合队列检查通知、线程和排空轮数。每轮记录捕获和交付的单批峰值，任一峰值超过 128 即失败。前 5 轮为预热，后 15 轮参与统计。

在已准备的 `v2-probe` 隔离服上执行 `node test/integration/furnace-admission.mjs .work/v2-probe cook1`。24 个耗时的主线程捕获排在熔炉前面。真实熔炉在等待接收期间必须继续原版烧炼，已过期的进度不能再次应用。检查恢复区域计时后只产出一份铁锭。另用常规套件的 `furnaces` 验证已接收但被阻塞的区域仍遵循独立时钟。

### 区域任务的失效与计时对照（实验性）

先按前文生成隔离副本，检查 EULA、探针和本机监听地址。每个命令使用新标签，不要并发启动共享同一目录或端口的实例。测试脚本负责停服和重启。

```powershell
node test/integration/blockjobs.mjs .work/v2-api binding1 lifecycle
node test/integration/blockjobs.mjs .work/v2-api cross1 crossclock
node test/integration/block-evict.mjs .work/v2-api evict1
node test/integration/flush-admission.mjs .work/v2-api flush1
node test/integration/entities.mjs .work/v2-probe identity1 uuid
node test/integration/entities.mjs .work/v2-probe rejoin1 rejoin
node test/integration/entities.mjs .work/v2-api rejoin2 rejoin
node test/integration/residents.mjs .work/v2-probe login1 snapshot
node test/integration/residents.mjs .work/v2-api login2 snapshot
node test/integration/player-respawn.mjs .work/v2-probe respawn1
node test/integration/player-respawn.mjs .work/v2-api respawn2
node test/integration/forge-actor.mjs .work/v2-probe actor1
node test/integration/forge-actor.mjs .work/v2-api actor2
node test/integration/suite.mjs .work routing1 residents isolate
node test/integration/chicken-clock.mjs .work/clean vanilla1 baseline
node test/integration/chicken-clock.mjs .work/v2-main auto1 auto
node test/integration/chicken-clock.mjs .work/v2-api guarded1 guard
node test/integration/chicken-clock.mjs .work/v2-api shadow1 shadow
```

- `lifecycle` 分别对同一个木桶实例执行移除后原位挂回及 Forge 卸载回调。第二种情况不真正驱逐区块。两个旧任务都应返回 `STALE`，新任务各提交一次。两次停服后直接读存档，每个木桶都只保留 3 颗绿宝石。
- `block-evict` 要求新建的 `v2-api` 只包含匹配本次构建的核心和探针。两次启动分别用 `regionforge compat report 1` 核对探针触发的八项严格保护。在 `safe` 下阻塞一个单元的第二步，检查原单元、相邻单元、远区和下界同坐标单元分别完成 1、0、4、5 步。取消前两项后，等待和预留必须清空，旧步骤返回不得提交。
- 同一次 `block-evict` 先强制保存并通过原生存储队列读回空木桶，再向第 2 号槽写入 7 颗绿宝石，启动长定时器并撤票。分别记录停止实体刻、原区块卸载事件和两次相隔至少 4 刻的完整区块缓存未命中。重新加票前再次通过原生队列读回 7 颗绿宝石及更新的 `LastUpdate`。读取异步完成，回调只处理位置和返回的 NBT。该读回可能命中存储缓存，不能证明断电后可恢复。
- 撤票前另让旧木桶的 `late` 步骤停在工作线程。原区块卸载后，旧定时器与这项任务均须在所属线程返回一次 `STALE`。重新加票时，加载事件只记录对象身份，等完整区块可用后再查现有映射。核对区块、木桶、方块与流体计划刻容器及其底层堆都已换实例。对旧实例重新提交应返回 `UNLOADED`。
- 保持旧步骤阻塞，在新木桶上提交同单元任务，再提交相邻单元任务。旧步骤仍须占用单元，邻区应已排队但尚未执行。释放后只丢弃一次旧结果，先让邻区执行 1 步，再让同址新任务执行 3 步，共交接 2 次。两次正常停服后解码四个木桶，分别应有 10、1、4、5 颗绿宝石，重启不重放任务。探针保留比较身份所需的旧引用，不能用这个用例证明垃圾回收或无探针的小队列补存。
- `flush-admission` 只运行一次隔离服。控制台探针 `rfprobe flush` 在 `test-results` 下创建私有区域文件，使用单独的队列和写入池。特殊区块坐标、自定义回执、两项共享回执、第三项复用第一项回执，以及第 32 项为特殊坐标时，均须在打开文件前退回。第 33 项为特殊坐标时，前 32 项正常写入并在所属线程按顺序应答，尾项保留且不得落盘。另有两项跨区域对照。关闭并重新打开存储后核对全部 34 份 NBT。探针构造了异常输入，不能证明实际模组会产生它们，也不模拟断电。
- `crossclock` 需要至少两个工作线程和 `cell-chunks=4`。在 `safe` 下阻塞主世界任务的第二步，同维相邻单元必须排队，下界同坐标的任务应在解除阻塞前完成 5 步。保持原任务阻塞，连续两次从 `off` 切回 `safe`，分别在原位登记 `interim` 和 `rebound`。原任务、邻区任务、关闭时提交的任务和 `interim` 各收到一次 `STOPPED`。
- 每次关闭后要求 `clockBusy=1`、`clockDraining=1`。两次原位登记均应显示 `cellDraining=true`，新任务步数、运行时间和采样数均为零。释放旧步骤后只丢弃一次旧结果，`rebound` 完成 3 步，与下界任务各提交一次。忙碌、等待、预约和旧轮计数全部清零。两次停服后分别核对主世界两个木桶和下界木桶，绿宝石数量依次为 3、0、5，重启不重放。
- `ResidentTest` 另用一条和两条工作线程复测停用与重绑。原单元 A 仍在计算时重绑 A，并让 B 等待。B 获准后才登记同时邻接 A、B 的 C。要求 A 和 C 都在等待，最终按 B、A、C 执行，旧结果失效，等待和预约清空。双线程组用异维度任务占住另一条线程。单工作线程用例只验证核心调度器，单工作线程服务器依然关闭独立任务。
- `ResidentTest.dormantMigration` 阻塞源计算，依次核对迁入空单元、同格任务先完成、超期后交给邻区和再次迁移。旧计算返回前，目标不重复计轮或申请空的排队名额。返回后只在最后的位置发布一次有效结果。`dormantReservation` 用两个工作线程验证已排队任务被取消时，原名额能交给后续邻区。`quickMigration` 分别用一个和两个工作线程在迁移后立即放行源计算，核对目标只计一轮、旧结果被丢弃，且没有提前进入下一步。`earlierMigration` 在测试中拉开三个迁入截止时间，让已进入调度器的旧唤醒与取消并发，检查最早期限、旧回调失效和就绪任务抢先执行。`dormantMigration` 和 `quickMigration` 均覆盖带取消凭据与不带凭据的任务。
- `cancelDormantMigration` 同时阻塞源单元和目标的邻区。目标单元还有一项就绪工作，在等待邻区时取消迁入者。要求迁入者提前解绑，同格任务保留排队位置，在邻区释放后只执行一次。旧结果不得发布，`CANCELLED` 通知须由所属线程送达。
- `uuid` 仅在隔离服中暂时改变盔甲架 UUID，保留原查找索引。检查旧提交失效、身份不符时拒绝捕获、恢复后新任务生效，并在重启后核对标签。`residents` 检查连接关闭与在线名单更新之间的回调、旧计算返回前的同账号重连和下界进度。
- `snapshot` 只接受核心与探针匹配的隔离服。回环玩家 `RFSlow` 的连接关闭后，探针在网络清理前于所属线程核对在线名单、实体登记及区块。普通和独立快照各有一个已捕获结果应返回 `STALE`，新提交的两个请求应在调用捕获函数前返回 `UNLOADED`。若结果抢先在玩家在线时完成，探针记录并重新登记预检，最多观察 40 个游戏刻。同账号重新连接后，两项新任务应各写入一次，停服后玩家文件只能保留这两个标签。此用例直接调用测试服队列的交付方法，不用于测量时延或吞吐量。
- 同一 `snapshot` 用例还在新会话的计时和模拟回调中分别直接抛出 `Throwable`。两项应各失败一次，随后一项正常提醒应送达客户端。`playerCallbackErrors` 为 2，`playerDelivered` 为 3，未完成的计时与模拟均为零。
- `player-respawn` 使用回环客户端死亡并发送重生请求。死亡时两个旧任务均应返回 `STALE`。在 Forge 重生事件中给新实例登记玩家和实体的延迟与模拟任务，主动调用一次分发入口，连接交接前不得回调。交接后四个任务和两项对照都应在所属线程各提交一次，退出后核对计数和存档中的六个标签。
- `forge-actor` 让 Forge 的 `FakePlayer` 进入世界实体索引，全程不登录。登记前两种 UUID 快照均应返回 `UNLOADED`，登记后各提交一次。四个接收玩家实例的入口均应返回 `UNLOADED`。移除后核对索引、队列和玩家存档。这组测试不覆盖模组主动加入在线名单的假玩家。
- `rejoin` 在主线程的一次提交中移除盔甲架，确认索引已清空，再用同一个实例、UUID 和区块重新登记。普通快照、独立快照、延时任务和分步模拟都必须在移除前绑定。四个旧任务应各返回一次 `STALE`，四个新任务各写入一个标签。另有一个负责切换登记的控制任务。重启后只应保留新标签，不得再触发回调。配合 `moving`、`moving-guard` 和 `moving-disabled` 检查正常迁移、严格保护和单项关闭。
- `moving` 和 `moving-guard` 用盔甲架做三次跨单元迁移。让源步骤保持阻塞，分别在 `save-all flush` 前后用 `regionforge regions` 查看最后的目标单元。两次观察至少相隔 3 个世界刻。目标应有一个绑定，完成轮次、耗时样本和正在执行的时长均为零。释放后核对最终提交的位置和重启后的实体标签。
- 前三组鸡群对照核对移动、移除、幼鸡与骑乘标记、产蛋时刻、蛋的 UUID 和倒计时重置范围。`shadow` 只让区域工作线程推进副本，按鸡的年龄与剩余时间变化推算有效更新次数。远区应先完成 6 步，被阻塞区域完成 6 步时原实体应已更新更多次。差异证明两个时钟不能互换。探针不接管产蛋、随机数和写盘。

在 `java tools/Build.java - test` 后，可以用 `java -Xmx1350m -XX:ActiveProcessorCount=1 -ea -cp build/test-classes dev.regionforge.core.EngineTest` 检查较小的 JVM 可见处理器数。更换数值重复运行可检查自动选值和不同线程交错。该选项不限制物理 CPU 亲和性，结果不能用于推算在线人数。

### 独立时钟与熔炉产物边界（实验性）

已接收的熔炉窗口若在 200 步内达到配方终点，且完成后燃料仍有余量，区域线程会在最后一次计数之后再发一次到期信号。世界线程每次访问最多消费一步，复核窗口、库存和配方后，由原版 Forge 刻处理产物。区域线程不碰实际库存。燃料耗尽、尚未接收或已失效的窗口仍走原有回退路径。世界线程阻塞时，实际写回也会等待。

用同一源码构建核心与测试探针，在空白 `v2-probe` 副本上分别使用新标签运行以下检查。

- `node test/integration/furnace-boundary.mjs <v2-probe目录> <新标签>` 在 A 区发布进度 199 后暂停其工作线程。至少连续观察 500 毫秒，要求 A 的燃料、进度和库存不变，远处 B 先产出。释放 A 后，核对两次成功烧炼的线程归属、物品数量、配方记录及重启存档。
- 使用另一个新标签并在命令末尾加 `--withdraw`，在释放前从 A 取走矿石。旧窗口必须失效一次，随后只有 B 产出，重启后 A 无矿石、铁锭或配方记录。
- 使用 `--checkpoint` 时，只在隔离服临时关闭自动保存。A 初始化为 197 的当刻先执行 `save-all flush`，清除放置方块时的待保存标记。A 保持在 199、B 已产出时再次强制保存，并在同一游戏刻通过原版区块存储队列发起异步读回。核对两个区块的保存时间、配方使用次数、燃料和槽位，再释放区域线程并恢复自动保存。只读回第二次保存的内容，不能据此判断断电恢复能力。
- 使用 `--rebind` 在同一刻移除 A 再挂回同一个熔炉实例，保留输入对象不变。新一轮实际方块实体刻要按原版完成一次烧炼，旧任务恢复后不得再提交。
- 上述四组都要等时钟队列和运行数归零，再连续取样 6 次。普通场景和 `--checkpoint` 要求两区分别推进 2 步和 11 步，提交 2 项、跳过 0 项。`--withdraw` 与 `--rebind` 要求分别推进 1 步和 11 步，提交 1 项、跳过 1 项。四组的 `cookSteps` 增量均为 11。另核对撤料或重绑日志、实际产出和重启存档，单个跳过计数不能说明取消原因。
- `node test/integration/furnaces.mjs <v2-probe目录> <新标签>` 在同一主世界放置三座普通熔炉。暂停 `[-6,-6]` 的时钟并检查相邻的 `[-5,-6]` 等待，远处 `[6,6]` 的进度在两段观测中都要增加。联合核对 `regions` 的忙碌、等待、样本数和原生燃料、库存、烧炼进度。释放后核对两座停滞熔炉恢复、配方重载及重启后的成品。暂停钩子仅存在于隔离测试探针，不能装入发行服。
- 在干净 Forge 和通用版副本中分别执行 `node test/integration/furnace-resave.mjs .work/clean save1 baseline` 和 `node test/integration/furnace-resave.mjs .work/v2-main save2 auto`。同一份铁矿石在烧炼期间连续强制保存两次，中间不改方块或库存。第一次停服后直接读取区块，通用版进度不得早于第二次取样。重启后应延续该进度，最终只产出一个铁锭。纯 Forge 对照记录实际读数。测试框架在停服前还会保存，因此这项检查只证明停服后的持久性。区域时钟只在所属线程实际应用新进度后标记区块待保存，等待时不额外标记，也不发送比较器更新。
- `node test/integration/furnace-resave.mjs .work/v2-probe save3 probe` 对同一座熔炉执行上述流程。两次保存都在配方进行中，至少相隔 16 个已应用的区域步骤。每次 `save-all flush` 返回后，在同一游戏刻通过服务端区块存储队列发起读取，收到完整结果才继续。保存刻、进度、燃料、矿石和配方记录须与当刻快照一致。要复现漏标待保存状态，请以这个单炉用例为准。双炉初始化后的保存可能被其他区块改动覆盖。这里没有模拟断电。

### 营火四槽与区域迁移（实验性）

营火的区域时钟只推进槽位计数。世界线程每次最多应用一步。最早完成的槽位到达最后一个计数，或本轮已经应用 600 步时，世界线程需等到下一个区域脉冲，再复核槽位并交给原版处理一次。工作线程提前积累的脉冲不会让世界线程跳过中间步骤。熄灭、换料或计时失效时照常回退。

运行 `node test/integration/campfire-boundary.mjs <v2-probe目录> <新标签>`。A、B 各放入四种不同食材，保留配方的 600 刻总时长，测试时从接近完成的进度开始。在 A 两槽同时达到 599 后暂停该区域，要求至少连续观察 500 毫秒，B 的四份产物先出现。逐项比对原版烹饪调用栈、所属线程、刻末实物、两次停服后的物品 UUID 与存档计数。

- 不加参数时，A 恢复后应产出四份食物。两处合计绑定 6 次、应用 19 步，最后一次原版出物不计入区域步数。
- 另用新标签加 `--adjacent`。A 暂停时，在相邻单元 C 的木桶上登记三步任务。两次观察时，C 都应在等待，完成轮次与样本数均为零，木桶为空。期间远处营火 B 的工作线程须推进烹饪进度，四份产物全部出现。释放 A 后，由所属线程向木桶提交一次。两次停服后，木桶中都只有 3 颗绿宝石，重启后没有重复提交。
- 另用新标签加 `--withdraw`，在暂停期间只取走 A 中达到 599 的两份输入。剩余两槽应继续烹饪，最终两处合计六份产物。
- 另用新标签加 `--extinguish`，在同一个方块实体上熄灭 A，验证逐刻冷却，释放后再点燃。重新计算剩余步数，核对没有重复掉落。
- 分别用新标签加 `--rebind` 和 `--unload`。前者在同一刻移除再挂回同一个营火，后者在区块仍加载时单独调用 Forge 的 `onChunkUnloaded`。保留四个输入对象及进度。两条路径都要求旧计时失效一次，下一刻由原版完成前两槽，剩余两槽等区域恢复后完成。后者不覆盖真实区块卸载和再次加载。

用 `node test/integration/campfire-eviction.mjs <v2-probe目录> <新标签>` 验证撤销强加载后的失效处理。A 区的工作线程暂停，B 区完成两份食物后保存并撤销 A 的强加载。确认 A 在相隔至少五刻的两次检查中均不可用，方块任务和迟到的区域任务都返回 `STALE`。首次停服后核对 A 的输入和进度，重启后才重新加载 A，让两份食物自然完成。两次读盘都检查方块、物品和旧任务的写入标记，并核对 B 的物品 UUID。该用例不测量底层区块对象被回收的时间。

另用新标签在撤票命令末尾加 `--reload`。保持旧区域任务暂停，在同一进程重新加载 A，等新营火计时绑定后再释放。旧任务必须返回 `STALE`，不能把方块写入重新加载的区块。两处营火本次都在首次停服前完成，重启后核对四份产物的 UUID 和零新增烹饪步数。 释放前先读游戏刻和两槽进度，随后每次先读进度再读游戏刻。两槽的累计进度增量都不能超过经过的游戏刻。最慢槽从 532 推进到 600，至少需要 68 个游戏刻。轮询只能检查采样点，不能排除采样间隔内先停后突进。

用 `node test/integration/suite.mjs <含v2-probe的目录> <新标签> isolate residents` 检查另一组交错情况。`isolate` 在一个区域阻塞且实体已迁移时强制保存，检查保存计数、相邻区域互斥和过期结果。`residents` 在首次停服后读取营火存档，用经过的游戏刻限制重启后的进度变化，再从恢复的进度自然烧完，不改写计数。两个用例都只在专用测试目录执行。

`ResidentTest.overdueHandoff` 只用一个工作线程。A 超过 50 毫秒后把执行权交给邻区 B，B 占用该线程时 A 就应登记等待。分别检查正常恢复、关闭 A 和同时放行 B、C 后撤销 C。最后一种情况要求 A 继续等 B，C 的计算从未开始，最终没有残余等待或预留。

最终校验异常的回归单独编译。三个最小类型只用于隔离测试，不能放入产品或游戏类路径。下例在 PowerShell 中使用系统类路径分隔符。

```powershell
$out = 'build/target-jobs-test'
$files = (Get-ChildItem test/target-jobs -Filter '*.java').FullName
javac -proc:none --release 17 -encoding UTF-8 -cp build/test-classes -d $out src/main/java/dev/regionforge/runtime/TargetJobs.java $files
java -ea -cp ($out + [IO.Path]::PathSeparator + 'build/test-classes') dev.regionforge.runtime.TargetJobsFatalTest
```

测试首先在查询目标期间清空时钟。旧请求必须返回 `STOPPED`，且未进入工作线程。合成错误只由测试驱动捕获。失败任务必须先从登记表移除，只通知一次，随后仍向外抛出原错误。其他任务可在下一轮正常完成。随后分别在目标查询、提交前校验和提交时直接抛出 `Throwable`，核对三个原始异常、一次正常提交与零残留。

最后一个用例让任务在末次定位时取消，后一任务提交时抛出 `InternalError`，第三个任务在下一轮正常提交。每个完成监听器都要读到已经更新的计数，最终退役、错误与成功各一次。

### 玩家任务登记与同单元换区块（实验性）

先用 JDK 17 在源码根目录编译核心测试类，再单独编译实际的 `PlayerRegions` 和 `test/player-regions` 下的测试驱动与替身。这个步骤不需要 Forge。使用本目录的 `EntityStateAccess` 替身，不要混入生产 Mixin、游戏类或 `test/target-jobs` 的同名类型。以下命令使用 PowerShell。

```powershell
java tools/Build.java - test
if ($LASTEXITCODE -ne 0) { throw '核心测试失败' }
$out = 'build/player-regions-test'
$files = (Get-ChildItem test/player-regions -File -Filter '*.java').FullName
javac -proc:none --release 17 -encoding UTF-8 -cp build/test-classes -d $out src/main/java/dev/regionforge/runtime/PlayerRegions.java $files
if ($LASTEXITCODE -ne 0) { throw '玩家测试编译失败' }
$cp = $out + [IO.Path]::PathSeparator + 'build/test-classes'
foreach ($cpu in 1, 5) {
    java -Xmx512m "-XX:ActiveProcessorCount=$cpu" -ea -cp $cp dev.regionforge.runtime.PlayerAdmissionTest
    if ($LASTEXITCODE -ne 0) { throw "玩家测试失败，ActiveProcessorCount=$cpu" }
}
```

两次运行各应输出 51 条 `PASS`，覆盖同一组用例。驱动固定使用两条时钟工作线程，改变的是 JVM 可见处理器数。首次绑定遇到线程工厂拒绝时，在线会话仍在，时钟和待处理任务均为零。恢复工厂后，同一玩家可以重新登记并且每项任务只提交一次。另检查嵌套登记竞争最后一个名额、停用后重新开启、同账号换连接、重生交接及末次校验期间换区块或世界。另在断线检查回调内关闭监听器、更换同账号玩家或更换连接，确认旧任务不会操作替换后的会话。`disconnect-dead` 验证玩家在断线检查期间死亡时，已完成计算的任务以 `STALE` 退役。即使同一玩家和连接随后复活，也只有重新登记的任务能提交。原会话失效后不得提交旧结果，暂缓的有效任务恢复后只提交一次，清理后不得残留常驻任务。替身不验证实际 Mixin 注入或网络时序。

实服对照另用本次构建的核心和探针。按前文准备一次性 `v2-probe` 回环副本，确认 EULA 和锁定的 Node.js 依赖，使用 4 条工作线程、每单元边长 4 个区块。每次换新标签。

```powershell
node test/integration/residents.mjs .work/v2-probe hop1 hop
```

`hop` 用一个回环客户端，在主世界单元 `[-6,-6]` 的时钟暂停时登记一项四步提醒和一项四步模拟，再从区块 `[-24,-24]` 传送到 `[-23,-24]`。要求 `routeVersion` 增加 1，`playerTicks`、`playerMoves`、`residentMoves` 和 `playerSuspends` 不变，期间没有提前交付。释放后要求玩家时钟至少推进 4 步，两项均在所属线程提交一次，客户端收到两条标有新区块坐标的消息。核对日志至最终保存和停服，不得重复交付。该用例只启动一次，不检查重启、跨单元迁移或玩家本身的更新频率。

## 复测时钟分配量

先运行 `java tools/Build.java - test` 编译核心测试类。使用支持按线程统计分配量的 64 位 JDK 17，在源码根目录执行以下命令。

```powershell
java -XX:ActiveProcessorCount=2 -cp build/test-classes tools/ClockAllocation.java 4096
```

工具只启动核心调度器，没有游戏进程。每次命令独立启动一个 JVM，预热 40 轮后计算 100 轮的每轮字节数和每次推进字节数，并核对推进次数。比较其他版本时，将同一份工具复制到其源码目录、重新编译该版本核心类、保持 JDK 和参数一致。不同虚拟机的对象布局可能影响读数。

## 排查出生区生成异常

本机协议客户端收到传送后立即确认，等 125 毫秒再发静止位置。新传送、收到 `respawn` 或断线都会取消旧位置和旧到达通知。旧版测试在同刻反复回发位置，可能引起大量速度纠正，空 Forge 上也能复现。联机集成测试、可见性和多维度测试都会检查速度与移动纠正记录。

启动用例在独立的本机测试目录使用普通生存地形。首次生成和读档都向控制台查询同一个 64 位种子。为避免数值精度损失，测试脚本和结果文件将种子保存为十进制字符串。脚本结束时还原测试前的配置。交付服务端仍自行生成世界种子。

## 实现边界

- `BootMixins` 读取 Forge 启动清单。基础 ID 为 `minecraft`、`forge`、`regionforge`。出现额外 ID 时，77 个服务端 Mixin 中有 22 个无需注入，保留 55 个。基础组合跳过 `ActorPathMixin`，保留 76 个。清单暂不可用时沿用原注入计划。启动后还要复核实际模组集合及方块页、追踪接口。`trusted-mods` 和单项审查不会重新开启这些仅限基础组合的优化。
- `LevelTicksMixin` 先检查 `LevelTicks`、外层 `PriorityQueue` 和待执行的 `ArrayDeque` 是否为原版类型，并核对外层比较器身份。`TickPreparation` 仅接受原版 `LevelChunkTicks`、精确的 `PriorityQueue` 和 `ScheduledTick.DRAIN_ORDER`。遇到自定义队列或比较器时保留原队列。`ReadMixin` 提交前和进入 I/O 邮箱后分别核对待写表，只有精确的 `LinkedHashMap` 才走优化路径。已有待写记录的坐标交回原版读取。
- `RegionReadGuard` 只允许原版区域文件、编码 1 至 3、精确的 `ByteArrayInputStream` 和 `DataInputStream` 组合。真正返回的流还要与打开时标记的实例一致。自定义流、外置数据及未知编码不会交给解码池。详见[只读模组清点与启动检查](OPERATIONS.md#按功能检查模组)。

- `SpawnTableMixin` 在 Forge 已经派发 `LevelEvent.PotentialSpawns`、处理取消分支后，才检查是否需要重建候选表。仅当原表类型和条目类型均为原版，长度、顺序、每一项的对象身份完全相同，才可返回原表。前 128 次另外构建新表，核对总权重与条目。不保留跨事件缓存，不消耗额外的随机数。发生不一致即停用。
- `tables-off` 单独关闭候选表复用，同时保留本地数量判断。带测试模组的 `caps-guard` 通过 `rfspawntables` 验证 5 次真实 Forge 事件，包括不改动、增加、移除、同权替换和取消。检查访问次数、返回顺序和原列表是否保持原样。

- `caps`、`caps-serial`、`caps-off`、`caps-guard` 在四个真实协议连接下开启夜间自然刷怪，检查正常刷怪、切换 safe 和 off、旁观、跨维度移动和重新登录。并行维度测试要求玩家进入下界后观察到至少 128 次工作线程查询。关闭维度并行后，相同场景的工作线程查询数须为零。只在 auto 模式且无额外模组时启用索引遍历。测试同时核对真实刷怪、128 次原版校验、前后两次 auto 命中以及停用期间计数冻结。`CapScanTest` 用独立迭代器逐次比较 49,152 个允许或拒绝的决定及其访问顺序。
- `LocalCapMixin` 位于全局数量检查之后，只在对应维度的所属线程读取原版当前刷怪轮次中已生成的 Guava 不可变列表。调用已有的玩家计数规则，不提高生物上限，也不缓存刷怪决定。缺少缓存、列表类型不匹配、维度归属不匹配或第三方模组存在时调用原方法。

- `BarrierPool` 记录本线程在当前线程池中的角色。工作线程、协调线程或独占回调内部再次同步调用同一个池时，就地按序处理嵌套任务。首次异常会保留到批次结束，已接收的后续任务仍按序执行一次，其他异常可从 getSuppressed() 读取。持有同一所有者写锁时，跨池嵌套操作也留在所有者线程。其他线程池仍独立调度。禁止在自己的活动批次里关闭线程池。`CoordinatorTest` 占满两个工作线程，分别检查协调回调、两种独占回调模式、异常传播及后续复用。
- `BarrierPool.close()` 停止接收新的外层批次。已接收的批次连同其嵌套调用、空批次协调回调和队列满时由提交线程执行的任务都要完成。每个外部关闭者都等到执行器终止，并保留自己的中断标记。登记与归还只在最外层各同步一次，执行回调和等待期间不持有生命周期锁。不要在批次回调里等待另一个线程关闭本池。回调若长期阻塞，外部关闭也会等待。
- 外层批次在派发前读取一次任务数。任务数不超过线程数时，每个工作线程直接领取一个任务。任务更多时，首个任务仍按线程分配，其余任务共用一个计数器。批次执行期间，调用方需保持任务列表不变。
- `CoordinatorTest` 用两个等待交接的工作线程模拟所属线程首次处理请求时抛出异常，并让后续任务再次抛错。只有所有已接收任务都执行一次、工作线程退出本轮、首个错误保留且附带后续工作线程的异常、调用线程中断标记恢复，测试才会通过。连续多次调度服务出错时只记录第一次服务错误，防止积累重复异常。
- `RegionPlan` 只把哈希值用于选择表槽。命中后仍核对完整有符号坐标。合并时按单元数选择代表，累加任务数和 64 位权重。封存时重新查找最终根节点，按输入顺序填充各组，再按权重稳定排序。`RegionPackingTest` 对 605 组输入使用独立集合模型逐项核对，包含迟到的连接单元、边界整数与相同权重。


- `CpuUsage` 由服务端主线程保留最近 61 个采样点。进程与各线程分别读取累计 CPU 时间。每个 `WorkerThreads` 只登记本池的存活线程，在退出前加入最后一次读数。采样和注销共用同一把锁，任务执行不持锁。单项读数出现回退或缺失时不跨过缺口计算均值。
- `TrackingFrame` 在移动玩家触发跟踪更新时，按原顺序保存跟踪项和坐标。用连接身份哈希的两组六位索引在 64 位记录里置位。两位中只要有一位缺失，就能确定该连接没有配对。发生冲突时只会保留额外候选。构建时依据原版配对集合重建记录。在任何模式下增加配对都会补记，删除时保留位。尚未建立记录时视为可能配对，超出范围仍交回原版解绑。实体集合变化和非玩家坐标超出缓冲距离都会使表失效，当前迭代剩余部分也立即恢复逐项检查。自动模式下仍须满足模组保护、所有者线程及跟踪项数量要求。
- `simulatePlayer` 将初始值和纯函数交给常驻时钟。最后一个接受步骤在同一临界区内解除绑定，主线程延迟不会多算一步。未加载时暂停并保留已接受的进度，旧步骤完成后才允许再次进入同一个计算函数。`PlayerRegions` 在提交时再次核对会话，并处理取消、抛错和断开连接。

- `IndependentRegions.Resident` 发布带代号、步数和不可变值的完整快照。接管和发布共用同一把短锁，计算在锁外执行。旧的计算尚未返回时，同一个任务不会开启第二次计算。即便先从 A 迁往 B 再返回 A，也以代号区分两次归属。关闭、卸载和停用使原代号失效。常驻任务与一次性任务各限 8,192 个。
- `PlayerRegions` 由服务端主线程维护玩家对象与时钟的对应关系。工作线程只计算整数步数。登录、传送、区块卸载、掉线和换实例在主线程处理，投递前再次检查对象与区块。`CampfireClocks` 以四个槽位的纯数字进度为工作状态，每次真实 ticker 最多应用一步，原版负责成品和存档。区域线程无权写入存档。
- `Compatibility` 区分八类功能。`ModReview` 仅在选择 `utility` 时读取文件，匹配内嵌依赖与顶层模组的摘要。默认 `strict` 和不匹配的 `mismatch` 均保留独立审查列表和旧版全局列表的显式选择。

- `DimensionTicks` 保留服务器主线程负责主世界，次维度在时间门开启后分别取得世界与区块线程归属。越界传送请求在维度汇合后处理。Forge 的维度前后事件、玩家列表、主网络循环和保存保持原有服务器线程归属。
- `RegionPlan` 根据本阶段实际工作划分单元，用并查集合并八邻接单元。同组保留输入顺序，阶段结束后重建拓扑。`LivePhase` 用按世界、时间、阶段和区域分开的随机流，`OwnerGate` 在工作线程请求世界写入前释放读锁。维度线程在等待期间只处理该阶段需要的独占操作，结束后恢复原随机源。
- `ActorEntityMixin` 在 Forge 47.4.32 的 `m_20073_` 调用 `m_20074_` 后检查当前实体的流体表。保留清表、接触检测、水流、入水和离水处理。流体表为空时，后续两个遍历的结果分别是将摔落距离乘以 1 和保留火焰，返回值为假。仅在原版服务端世界、表为空、摔落距离有限时提前返回。无跨刻缓存。移植到其他 Forge 版本时，需重新核对调用点、剩余逻辑和返回值。
- `SupportingBlockMixin` 在检查交界处的方块时，先用 `getChunkNow` 查看搜索框和外层涉及的每个区块，区域线程需持有当前世界的读租约。缺任一区块就交回原逻辑。通过校验后，若只有外层跨界，内层沿用单区块访问。若内层跨界，则用本次调用内的四个槽位定位区块。移动查找保持先 X 再 Y 再 Z 的碰撞列表顺序，支撑查找沿用距离与等距规则。额外模组、关闭相应主开关或关闭边界选项均可阻止这条路径。
- `WalkNeighbourMixin` 只替换步行节点类型计算内对相邻方块的调用。仅限本维度所有者或持有同一世界读租约的区域线程、原版导航视图和普通已加载区块。检测范围是 3×3×3 中排除中间竖列后的 24 格。只在同一已加载区块、合法世界高度内直接读取方块状态。跨垂直区段时分别取上下两个区段，按原次序读取。在一次遍历中按对象身份复用最多 3 个已证明无风险的普通状态。水、火标签在每次查路时重新判断。前 128 次可跳过的检查仍调用原版并比较结果及坐标。在所有比对完成前继续调用原版。若出现差异，使用原版结果并关闭本次启动的优化。
- `DispatchTuner` 仅接收已通过白名单、最少实体数和区域互斥检查的批次。每个维度最多 192 类，按实体总数、区域数、最重组占比和生物构成分类。前 32 批按并行、串行、串行、并行轮转，统计实际耗时除以调度权重。相邻配对至少 10 对并行较快，且并行中位开销至少低 5%，才采用并行。每类从选定起满 600 刻、间隔超过 200 刻、游戏时间倒退或退出自动模式会重新采样。保留累计计数，不持久化选择。异常原样上抛，不切换路径重试。
- `ActorTicks` 调用原版实体访问器，包含 Forge 的实际实体回调。玩家、骑乘、伤害状态、非原版子类等构成串行边界。存在大量必须回到世界线程的村民时整批串行。村庄距离图有待传播的更新时必须交回维度线程。只有原版 `hasWork()` 为假时才允许在同一读锁内调用只读的 `getLevel`。关闭快速路径时退回单个工作组内的带版本缓存，票据或区段载入改变时失效。
- `OwnerGate` 只在分组内部复用读锁，每批最多 16 次回调。队列状态仅用来决定是否提前释放，互斥性始终由公平读写锁保证。区域线程在释放读锁前将请求入队。世界线程拿到写锁后按入队顺序执行，以每个请求为单位保存返回值或异常。默认先释放写锁再通知本轮等待者。区域线程在获取读锁后才返回调用点。异常和中断不会使其他请求丢失。
- `ReadLease` 仅记录当前访问期间已完成加载的 `LevelChunk`。用四个槽位和完整的区块键区分负坐标与碰撞，坐标相同但维度不同的访问在读表前即被拒绝。把回调交给世界线程前清空有效位，即使回调抛错也不再使用原结果。回调结束时再次清空。
- `ScheduledCallbacks` 只处理已完成原版排序、配额与去重的已审查整批回调。`willTickThisTick` 读取此阶段尚未开始的任务集合。`RandomTicks` 保留原版抽样，遇到不支持的方块或流体先排空候选，再执行其他回调。
- `MachineBatch` 在执行原始 ticker 前验证对象及分组。`HopperTransfer` 只放行原版木桶之间的漏斗。可能影响比较器的库存变化即时回到维度线程。确认两格内相应方向均无敏感邻居的通知，按原始 ticker 顺序在阶段结束时交还。
- `PoiRetryMixin` 在 `AcquirePoi$JitteredLinearRetry.markAttempt` 实际取值时选择当前作用域的随机源。重试对象可能早在串行阶段就已保存世界随机源，不能只切换 `Level.random`。原版重试延迟和上限仍由游戏计算。更新映射后要核对目标和描述符，重跑 `village`、`village-guard` 及关闭读取优化的对照。测试探针通过真实重试对象与计数源验证线程，避免依靠偶发崩溃检测。
- `EntityRegions` 在主线程登记实体实例与 UUID，把无副作用的步骤交给常驻区域时钟。每刻重新检查目标并跟随迁移。回调可能取消邻近任务、切换模式或提交新任务，所以需要在每个提交前重新检查。
- `PlayerQueries` 只在无其他模组的自动模式中，从三个具体的原版 AI 目标入口预筛过远玩家。用生物脚下坐标检查保守边界，用原调用提供的坐标决定先后，保留相同距离下的列表顺序。无限范围、非原版玩家实例或不满足保护条件时使用原有判断。
- 相邻互斥由正在计算或已获准的单元维护等待列表，每个列表最多有八个直接邻居。调度锁保护登记、转交、迁移和清理。释放后只检查自己的等待列表。可运行的单元在唤醒入队前先预留执行权，避免超时单元立刻开始下一轮。只在等待的单元不会阻塞其他位置。用 `java -XX:ActiveProcessorCount=4 -cp build/test-classes tools/ClockContention.java` 复测 8 个受阻邻居和 40 步远区任务。
- `IndependentRegions` 对分离数据使用独立的 50 毫秒目标周期，同一单元及相邻单元不会重叠。`FurnaceClocks` 发布稳定燃烧区间的整数进度，符合配方和燃料条件时还会发出到期信号。真实 ticker 每次最多采纳一步，原版负责出货。`DropMerges` 计算候选索引，提交前重新检查实例、区块和距离，再调用原版物品合并逻辑。 掉落物请求仅弱引用原实例。同 UUID 对象替换、任一方离开原区块，或读取已加载区块时收到 `CancellationException`、`CompletionException`，都要放弃对应候选。只在区块查询处处理这两类异常，保留原版扫描和合并回调的错误。
- `TickPreparation` 和 `ChunkReads` 分别处理队列副本和已脱离文件句柄的压缩数据。外部 `.mcc`、待写入数据、异常队列及无法分离的工作留在原有路径。
- `TrackingFrame.Cursor` 只缓存当前已选中的一行。观察者历史在同一帧中只增加，失效时余下的行必须全部交给原版。复测时覆盖连续调用 `hasNext()`、直接调用 `next()`、选中后失效和跨区传送。
- `RegionScheduler` 的普通和独立任务具有不同的汇合与提交语义。`CallbackIsolationTest` 对照任务读取、计算和提交时的受检异常、直接抛出的 `Throwable`、断言与类链接错误，并检查普通任务的虚拟机错误仍向外传播。详细约定及示例见 [API.md](API.md)。

## 打包和核验

### GitHub 单一服务端附件

先用同一份核心完成 147 组核心回归、5 组附加验证、[竞争注入测试](../test/drop-compat/README.md)与[读取回调测试](#自定义读取回调)，采集并核对完整报告。以下命令从仓库根目录执行，插件测试和混装测试各使用新目录。请勿用历史快照替代当前构建的记录。

```powershell
.\plugin-bridge\build.ps1 -Forge $base
node plugin-bridge/test/installer.mjs
node plugin-bridge/test/registry-proof-test.mjs
node plugin-bridge/test/mixed-proof-test.mjs
node plugin-bridge/test/concurrent-current-test.mjs
node plugin-bridge/test/concurrent-current-report-test.mjs
node plugin-bridge/test/common-suite.mjs --prepare .work/compat-059 $base
node plugin-bridge/test/prepare.mjs $base .work/mixed-059 mixed
```

阅读并同意 Minecraft EULA 后，仅在新测试目录中自行确认。按[兼容层测试](../plugin-bridge/TESTING.md)运行 27 组测试与独立混装服。

桥接层的 `ScheduleTest` 会在恢复暂停的定时器和创建更新查询的临时工人时注入启动错误，包括直接抛出的受检异常。恢复时逐个处理定时器，失败项取消，保留其余项的处理机会。临时工人启动失败后，核心线程数和最大线程数都应还原。另用普通 `stop` 和控制台 `soilsafestop start` 分开验收。插件停用后的迟到提交仍须拒绝，普通停服出现的插件异常要单列。

```powershell
node plugin-bridge/test/common-suite.mjs --run .work/compat-059
node plugin-bridge/test/mixed.mjs .work/mixed-059 release
```

复现同一构建时，使用 `common-report.mjs --inspect` 比对本地实测。更新构建时，先核对各目录原始结果并备份旧摘要。`common-report.mjs --record` 改写插件摘要。`mixed-proof.mjs --record` 要求 `plugin-bridge/mixed-results.json` 尚不存在，并重新读取两份停服存档。

```powershell
node plugin-bridge/test/common-report.mjs --record .work/compat-059
node plugin-bridge/test/common-report.mjs --inspect .work/compat-059
node plugin-bridge/test/mixed-proof.mjs --record .work/mixed-059 release
node plugin-bridge/test/mixed-proof.mjs --check
```

随后按[兼容层测试](../plugin-bridge/TESTING.md)在 `.work/clients-059` 下另建六份副本。分别用 Forge 和 Bukkit 两种权限方案跑满员 24 人、40 人移动、40 人农场三种场景。每次只启动一份，等待前一份完成存盘、退出并通过核验。不要把两份 24 人认证服当作这六份副本。生成新报告前先保留旧的 `docs/results/v0.5.9/clients.json`，然后移出目标位置。记录程序拒绝覆盖已有文件，且要求通用插件报告已经更新。

```powershell
node plugin-bridge/test/concurrent-current.mjs --record .work/clients-059
node plugin-bridge/test/concurrent-current.mjs --check
node tools/PluginReport.mjs --write
node tools/PluginReport.mjs --check
```

从标签源码复现时，可保留仓库中已发布的报告，先按本文开头构建核心、安装器和测试探针，再用同一份 Forge 构建兼容层。示例中的 `--authme-source` 指向前面准备好的 `r-authme` 测试副本。也可传入平铺缓存目录，其中须有 `AuthMe-5.7.0.jar` 和 [39 个专用依赖](../plugin-bridge/runtime-resources/META-INF/soil-profiles/authme-5.7.0.lock)。省略此参数时从 `plugin-bridge/downloads/` 读取。空服安装器测试逐个核对这 40 个文件的 SHA-256，仅把它们写入临时测试目录。打包程序不会收到该路径。

发布检查会逐字节比对实测 JAR。当前构建使用 Windows 和 Microsoft JDK 17.0.15。请把 `JAVA17_HOME`、`JAVA_HOME` 和 `PATH` 中的 Java 工具指向同一份 JDK。`Build.jar` 按输入目录顺序写入，各目录内按区分大小写的相对路径排序，路径分隔符统一为 `/`，ZIP 时间固定为本地 2025-01-01 00:00。版本不同的编译器或重映射工具仍可能生成不同的字节。全部核验通过后，用新输出目录生成公开附件。

```powershell
node plugin-bridge/test/common-report.mjs --check --build
node tools/VerifyServerTest.mjs
node tools/PluginReportTest.mjs
java tools/CheckServerTest.java --jars
node tools/VerifyServer.mjs --pack $base dist-v0.5.9-server --authme-source .work/compat-059/r-authme
node tools/VerifyServer.mjs --check dist-v0.5.9-server
java tools/CheckServerTest.java dist-v0.5.9-server
```

`VerifyServer` 对照发布索引、模组和插件实测记录、构建摘要与安装程序。`CheckServer.java` 按正式源码目录和明列的生成类检查四个 JAR，核验类名、嵌套类、关键接口与资源清单。验证时要在对应版本的源码根目录运行，不能只复制验证程序。打包前还会运行 `server-setup.mjs` 验证空服安装器，随后调用 `Release.java --server-only`，只写出 `Soil-1.20.1-0.5.9-server.zip`。插件目录保持为空，初始 `eula=false`。核心、暂存的兼容模块、运行时及启动器须与本次测试记录一致。`CheckServer` 独立检查输出目录、ZIP 清单、初始配置、内部 JAR、运行库清单与摘要。目录中出现多余附件、插件或安装预设都会导致失败。接着测试 ZIP 中实际分发的启动脚本。选择一个尚不存在的输出目录，测试时保持默认监听地址并留出游戏端口。

```powershell
node test/integration/release-server.mjs --prepare dist-v0.5.9-server .work/release-059
```

准备阶段核对 ZIP 并解压副本，确认普通和旁路启动在未接受协议时均会退出，且不会安装依赖或创建世界。请阅读 [Minecraft EULA](https://aka.ms/MinecraftEULA)，同意后仅把 `.work/release-059/Soil-1.20.1/eula.txt` 中的 `eula=false` 改为 `eula=true`，再执行下列命令。保持 ZIP 和其他文件不变。

```powershell
node test/integration/release-server.mjs --run dist-v0.5.9-server .work/release-059
```

这一步联网安装并离线校验 Forge，核对 96 个 JAR 和兼容层停用状态。普通入口和 Forge 旁路入口各自执行首次启动、存盘、正常关闭和重启。核验结束后将测试副本的 EULA 恢复为未确认，保留必要的本地日志。GitHub Release 仅上传核验过的原始空服 ZIP。解压的测试服和下面的开发包只留在本地。

### 本地核心与源码归档

```powershell
java tools/Release.java "D:/Forge-1.20.1" dist-v0.5.9
java tools/CheckRelease.java dist-v0.5.9
```

发布工具拒绝覆盖已有输出目录。它只复制允许的项目文件和本机预装目录所需的运行库。便携 ZIP 不含 Minecraft 运行库，源码 ZIP 不含构建产物。检查工具核对 ZIP 条目、防止混入测试资料、验证摘要和启动配置，并确认未接受 EULA 时不会进入游戏。

源码 ZIP 包含 `plugin-bridge/` 的兼容层源码、依赖清单和测试用例。打包过程跳过桥接构建缓存和测试服。空服 ZIP 默认只装核心，按需单独[构建和安装兼容层](../plugin-bridge/README.md)。

### 本地插件兼容开发包

如需同时构建带安装器和示例的开发包，先按本版记录构建核心和[可选插件模块](../plugin-bridge/TESTING.md)，再换一个全新输出目录。该选项会核对核心、兼容层安装器、示例和开发 API 与 `plugin-bridge/common-results.json` 的 SHA-256。自改版请独立复测，避免使用另一份程序的测试记录。

```powershell
java tools/Release.java "D:/Forge-1.20.1" dist-v0.5.9-plugins --plugins
java tools/CheckRelease.java dist-v0.5.9-plugins
```

额外生成 `Soil-1.20.1-0.5.9-plugins-0.1.5.zip`、独立的兼容层安装器和仅供编译的 API。另有可单独解压的 `SoilWhere-1.0.0.zip`，收录一对[插件与 Forge 模组示例](../plugin-bridge/examples/where/README.md)及其源码。`SoilPlaceholders-1.0.0.zip` 单独提供[权限占位符插件](../plugin-bridge/examples/placeholders/README.md)、测试和源码，使用时另装 PlaceholderAPI。`SoilQuietStop-1.0.0.zip` 含[空服关服命令](../plugin-bridge/examples/quietstop/README.md)、测试和源码。这三份示例均为单独选装。两种空服包都可
离线阅读权限、通信、版本实测和示例说明。源码及原始摘要等未装入空服的链接指向公开仓库。安装器版空服另增加两份安装脚本、一份说明和安装器。检查程序逐项比较它和原空服包，确保不夹带外部插件、测试模组、运行库、已接受的 EULA 或预先选择的权限处理器。解压后运行 `install-plugins.bat` 或 `sh install-plugins.sh`，校验通过后再按开服说明启动。

`node plugin-bridge/test/common-report.mjs --check --build` 复核 0.1.5 的常用插件记录及本次构建文件。`node tools/PluginReport.mjs --check` 复算[离线插件报告](PLUGINS.html)。协议测试、安装器冲突检查、24 个认证客户端和重启的复现步骤见[兼容层测试](../plugin-bridge/TESTING.md)。

`node plugin-bridge/test/concurrent-proof.mjs` 复核两台主机的并发权限与调用记录。`node tools/PlayerReport.mjs --check` 重新计算 24 种视图，并对比 `docs/PLAYERS.html`。更新实测数据后用 `--write` 生成新文件，再运行复核。请保留失败记录和对应的程序摘要。
维护安装清单使用 `tools/Lock.mjs`，正常编译和开服无须刷新上游清单。不要把 `build/`、`.work/` 或测试服中接受过的 EULA 文件加入发行包。

## 计划刻队列的顺序

本地实验分支把每个合格的原版区块队列副本作为一个计算任务。相邻区块也能并行准备，实际的方块与流体回调仍遵循原有区域互斥及保护策略。多个容器共用同一底层堆时整批回退。统计中的 `groups` 在这个阶段按独立队列计数，其他阶段仍按各自分组计数。不能直接把累计值当成并行度。

在已准备的空白 `v2-main` 隔离目录中运行 `node test/integration/adjacent-queues.mjs <v2-main目录> <新标签>`。仅安装核心，标签使用小写字母、数字和连字符。该用例分别在 `off` 和 `safe` 下首启并重启。一次放置 4,096 个有支撑的沙块，覆盖相邻的 16 个区块。`safe` 要求只出现一批准备任务、16 个独立队列，且本批将 `regionPeak` 从低于 2 提升到至少 2。若此前已有其他任务达到该峰值，则本轮不能证明重叠。两种模式都核对并行回调计数没有增加，停服后读取所有沙块、底座和待处理计划刻。此检查只验证调度和存档，不能用来推算 TPS。

随后独立计数水流与红石灯。一个跨四个区块的水池从顶层 900 个水源向下流动，另四个区块内的 1,024 盏红石灯同时断电。`safe` 需实际准备流体刻和灯的延时方块刻。每次停服后检查所有灯已熄灭，逐格对照首次 `off` 存档中 2,700 格水的水位，并核对方块与流体待执行队列均为空。最终状态一致不能单独证明所有回调的先后顺序一致。

需要观察事件顺序时，在空白 `v2-api` 副本上运行 `node test/integration/queue-order.mjs <v2-api目录> <新标签>`。此用例另需同一份源码构建的测试探针。一次放置跨四个相邻区块的 1,024 个悬空沙块，在 `off` 与 `safe` 下分别记录 Forge 的落沙实体加入事件。测试探针只在启动观察的线程上保存前 1,024 个位置，另计事件总数和线程错误。验收要求所有位置恰好出现一次，两种模式的完整位置序列一致，停服后核对落地点。这项对照只覆盖本场景的实体加入顺序。

同一脚本还会执行 `rfreplace quota`。在两个与世界无关的 `LevelChunkTicks` 中分别排入 3 和 4 条到期任务。后四条的排序键相同。用原生 `LevelTicks.tick` 连续三轮分别取 3、1、3 条。第一轮必须保留第二个容器的队首对象，随后逐轮检查数量、去重索引和实际执行顺序。`off` 使用原生堆，`safe` 的对照只在这个独立容器内直接装入准备副本。它验证部分取出的语义，不修改真实世界的队列或配额，也不能证明真实区块标脏或实际并行。

`safe` 的落沙计数完成后，脚本强制保存并在独立活动窗口中执行 `rfreplace ownership`。它只在带测试标记的专用副本中运行。探针对方块和流体各用三个脱离世界的原生容器，每个 128 项，分别模拟中间堆被替换、长度变化、等长换队首。另测自定义容器、堆、比较器、共享堆、部分取出、恢复前换堆和未消费队列。两类各要求十种决定各一次，逐页检查 `OWNER`、主世界和零丢弃。已加载的真实区块只读核对，容器、堆和干净状态必须保持原样。

混装复测使用本页库存测试准备的全新 `v2-inventory`，执行 `node test/integration/queue-order.mjs .work/v2-inventory mixorder1 --industrial`。要求核心、探针和全部 16 个锁定模组，保持严格配置和空信任列表。每个世界启动时核对 21 个额外模组 ID 和八项保护，完成该模式的观测后切回 `auto` 再核对一次。无此参数时仍只接受 `v2-api` 的两个文件。堆替换由探针构造，混装通过也不能据此认定某个模组会主动替换堆。

所有者保留原队列直到恢复完成。工作线程只接收独立的 `PreparedQueue.Work` 和截止时刻，原队列不会被传给线程池。所有工作返回后，所有者在装入首个副本前复核整批的堆引用、长度和队首引用。任一不符就放弃整批副本，仍由原版取出。该检查无法识别三者均未变的内部改写，也不允许其他线程并发写入游戏队列。

恢复时跳过已被替换的堆，未发生消费和插入的队列接回原对象。按计划取完到期事件时，直接接回剩余堆。如果其他转换器减少可用名额、提前检查迭代器或插入元素，则从原堆的副本重新取出已经消耗的数量。不要把剩余的到期项逐个重新插入堆，那会改变相同优先级对象的次序。

`EngineTest.queues()` 比较 2,000 组带有相同键值的队列。除总数外，还核对每次取出的对象身份与遍历顺序，并用完全相同的比较键单独测试迭代器删除。

若在入队与执行之间存盘，原版区块可能仍保留已经执行的计划刻，尤其是回调没有改动方块时。并行准备路径在恢复所有堆后，由世界所属线程核对原版区块、坐标及队列身份。如果队列长度改变，或准备期间通过队列成功插入过任务，就标记对应区块需要保存。这样也能覆盖取出后补入等量任务的情况。已标记的区块无需重复操作。不会加载区块或主动刷盘，下一次原生存盘可能需要写入更多区块。

只装 Minecraft、Forge 和 RegionForge 时，若引擎与计划刻功能已启用、准备流程健康且计划刻保护允许，世界所属线程还会记录未参与准备的原版队列的到期队首。原版按配额取出计划刻后，只有同一队列的队首对象发生变化，且通过上述区块归属检查，才标记区块待保存。记录按区块队列分配，单个队列也适用。该路径不改变并行准备阈值、回调线程或原版取出次序，不覆盖第三方模组环境及绕过队列接口的外部写入。

单工作线程仍能核对原版队首。`workers=1` 不允许并行准备、替换堆或派发区域回调。`auto` 可能仍按维度调度，所属线程必须匹配当前维度和计划刻队列。服主临时执行 `regionforge off` 后，只允许主线程在维度未并行时做这项维护。单工作线程和临时关闭的维护路径在模式切换、停服期间跳过。上述条件仍要求引擎和计划刻功能在配置中启用且满足基础模组集合及保护条件。纯 Forge 对照组不经过此路径。

在独立的新建 `v2-main` 目录上运行 `node test/integration/small-queues.mjs <目录> <新标签> auto`，再分别使用 `safe` 和 `off`。这三组各有两片 64 格封闭水面，均不进入并行准备。`auto` 检查区域线程处理 128 次回调，`safe` 和 `off` 检查世界所属线程处理相同数量。后两种模式还分别追加 `--single` 和 `--mixed` 复测。单区块组检查 64 个受支撑的沙块。混合组由所属线程执行 292 次水流回调，包含小队列的 4 条。`safe` 准备两个大队列共 288 条，`off` 的准备批次增量必须为零。每组在同一刻更换底座并强制保存，等待至少 20 刻，正常停服后读取存档，再重启复查。两次停服均要求区块时间晚于检查点、计划刻队列为空、方块状态正确。重启后的活动记录只覆盖开启观测后的时段。纯 Forge 的 `clean` 目录可使用 `baseline` 对照，保留旧计划刻会触发同一存档断言。

小队列脚本还核对活动窗口中的 `marked-dirty`。双区块组各记 2 次，单区块记 1 次，混合组记 3 次，均为主世界的 `OWNER`。重启后的观测窗口要求没有队列决定。待保存标志与停服后的磁盘内容分开验收。

在 `v2-main` 上用新标签运行 `node test/integration/small-queues.mjs <目录> <新标签> auto --mixed --one-worker --reticket`，再分别运行 `safe --single --one-worker --reticket` 和 `off --one-worker --reticket`。脚本使用测试策略日志临时写入 `workers=1` 并恢复原配置。首次分别要求 292 次水流、64 次受支撑沙块、128 次水流回调，全部由所属线程执行。三次启动的准备、区域派发增量和区域回调峰值均为零。两次重启均先确认目标区块未进入实体刻，再重新加票，并核对无回放、区块时间没有倒退和两类存档队列为空。

另用新标签执行 `auto --end --one-worker --reticket`。三轮均要求末地的 `level-clock` 只走维度工作线程，水池和加载票都在末地，读取 `DIM1`。首次要求 128 次水流回调走所属线程，两个末地区块标记待保存。再启动两次，要求无新增回调、队列为空。活动报告的查询维度仍为主世界，操作汇总覆盖全服，回调行本身没有坐标。

同一脚本的 `auto --future --one-worker --reticket` 使用相邻两区块，每个区块都保留一处封闭熔岩。先稳定光照，在同一检查点触发水流和熔岩，水流执行后撤票。首次停服应仅剩两条熔岩任务，逐条核对坐标、优先级和 `LastUpdate + t`。第一次重启时，先核实尚无计划刻活动并在同刻保存，以免刚加载时已有的脏标记掩盖漏存。随后应有两次熔岩派发和两个新标记，第二次重启为零。全服计数不能证明每个位置实际执行的精确时刻。

在 `prepare.mjs` 的 `probe` 副本上执行 `node test/integration/modes.mjs <v2-probe目录> <新标签> probe`。除既有的取消、嵌套切换外，探针在同一次维度批次的主世界前置事件、实体更新和后置事件中分别请求 `safe`、`off` 和 `auto`。要求前两次返回 0，后置返回 1，拒绝计数增加 2，随后控制台三种模式都可切换。前置阶段尚未设置维度线程归属，不能把这个阶段误判为正在并行访问世界。

同一脚本在 `probe`、`guard` 和 `create` 三种模式下都检查普通任务。每轮先切到 `auto`，再由独立任务的提交回调投递两个远区任务并再次调用开刻入口。要求内层返回时完成数为 0。第一轮在首个快照中切到 `off`，两项都应在主线程计算，`modGroups` 增量为 0。第二轮保持 `auto`，两项都应离开主线程计算，分组增量为 2。两轮都要求主线程按区块 X 为 −24、24 的顺序提交，`modCommitted` 各增加 2，`gaps` 不增加。此用例不测两个计算是否在时间上重叠。

在新建的 `v2-main` 上运行 `node test/integration/queue-checkpoint.mjs <v2-main目录> <新标签> safe`。让受支撑的沙块和封闭水面分别占用四个互不重叠的区块，等两边稳定，再更换底座并在同一刻执行 `save-all flush`。随后核对实际启用的模式、两批八个队列、1,024 个方块刻和 900 个流体刻，不再编辑这些区块。停服和重启后分别核对区块保存时间、空队列和全部方块，重启不得重放。可在只装 Forge 的副本改用 `baseline` 复现原生行为，旧快照会触发相同断言。

除纯 Forge 对照外，`small-queues.mjs` 在首次更换底座的 `save-all flush` 前后各读取一次 `regionforge writes`，结果保存在 `writes.before` 和 `writes.after`。要求启用状态稳定、写入错误为零、累计计数不回退，未启用时计数不变。`auto` 是否实际启用取决于运行环境。批次数和条目数只统计进入该写入路径的工作，不能据此推断停服阶段的写入量。

在无探针的 `v2-main` 复测撤票时，给 `small-queues.mjs` 的各个候选组合在末尾追加 `--reticket`，例如 `node test/integration/small-queues.mjs .work/v2-main ticket1 safe --mixed --reticket`。首次运行在正常停服前撤票，要求检查点之后、最终刷盘截止刻前已有存档更新。重启后先开始活动记录，确认未加票且目标不处于实体刻状态，再重新加票，检查没有旧任务重放。此步骤只能确认实体刻状态，不能替代卸载事件和对象身份检查。

等量替换需要单独准备 `v2-api`，执行 `node test/integration/queue-checkpoint.mjs <v2-api目录> <新标签> safe --replace`。强制保存完成后，探针核对四个沙块区块当前均无待保存的改动。原版从容器取出每个沙块计划刻后，探针通过同一容器重新登记同一位置、延迟 240 刻的任务。队列长度仍为每区块 256。首次停服后逐项检查位置和新截止刻，重启后再核实去重索引里只有未来任务，水面所在的另四个区块仍无待处理计划刻。

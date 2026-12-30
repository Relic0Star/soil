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

`ClockDrainTest` 使用真实的独立时钟和合成的严重错误，核对每轮接收与完成预算、回调重入、取消、关停后重新启用、错误通知和剩余队列顺序。测试中的等待只在驱动程序内执行。框架不会在服务端线程等待独立时钟提交结果。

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

`moving`、`moving-guard` 和 `moving-disabled` 分别检查已信任、默认保护、关闭普通实体时钟三种条件。`v2-noentity` 使用相同的探针，设置 `entity-clocks=false`。`goals`、`goals-guard` 和 `goals-base` 分别用四名协议客户端对照生物的诱饵和攻击选择。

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
- `arrivals` 核对四个目标的持票、主动准备去重、到期释放、模式切换和重启清理。`ArrivalHoldsTest` 另查申请中途出错后的回滚与计数。`FlushGroupTest` 覆盖提交故障和通道只写一次，结果按原顺序通知。异步底层写入失败后的重试和关服行为仍需专门验证。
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

### 自定义读取回调

[读取兼容测试](../test/read-compat/README.md)在三个副本中分别只观察写入、改写读取任务、改写区域存储读取。每个副本首启和重启均要求只写一次。对照组保留并行解码，两种读取修改均要保留模组返回值、只执行一次且不进入解码线程。运行 `node test/read-compat/check.mjs record <组目录>` 保存匿名摘要。完整核心索引生成后，用 `node test/read-compat/check.mjs check` 离线核对。

### 实体回调与落沙检查

在 `live` 与 `serial` 两个独立副本中各启动两次。前者允许探针使用区域线程，后者保持串行。四个流体池里的苹果每刻各触发一次 `FluidType.setItemMovement`。探针在移动中把苹果寿命缩至当前年龄加一，再通过 Forge 的 `ItemExpireEvent` 取消销毁并延长寿命。每次基础更新和物品更新各检查一次流体推力、摔落系数和灭火属性。32 堆地面苹果都应触发自定义摩擦回调。单独放置的模组物品每刻应收到一次 `onEntityItemUpdate`。

另在每刻移动中点燃一只苹果，分别核对灭火音效和火焰免疫计时的两次判断。方块探针覆盖带实体上下文的碰撞形状、落地响应及速度系数，流体探针检查眼部查询和类型提供器。每个围栏原有生物中选一只猪、一只羊，分别放进自定义液体和放到模组垫块上。每刻四只猪各触发一次自定义游动和两次灭火查询，四只羊各触发一次摩擦查询。动物总数、物品计数、区块归属和停服存档仍使用原校验。

呼吸检查同时采样浸没和干燥动物。让四只羊在眼睛高度接触动态方块，核对窒息和碰撞形状的查询线程。对同一批动物装备和卸下模组物品，检查装备事件与属性回调。每轮还在四个围栏执行 24 个寻路样本，比较自定义方块和流体查询的调用顺序、返回值、游标和所属线程。在普通空服上不织入模组寻路保护。

在 `physics` 和 `physics-guard` 内，784 个落点中有 16 个是可替换的自定义方块。记录起沙、下方支撑判断、放置上下文构造和实际替换，核对后两次调用是否使用同一上下文并保留不同返回值。首启与重启停服后直接读区块文件，复核沉降材料和 16 处探针位置。

每逢合并检查，两个流体池临时换入模组物品，核对最大堆叠数的查询线程、原栈恢复和原版合并方法的进入与返回次数。计时段结束后，另在液体回调中临时挂载一个乘客，确认其首次 tick 也在世界所属线程，随后移除。首次启动和重启都使用 [同一组计数判据](../test/integration/drop-proof.mjs)。区域组还要在生物回调重叠期间测得真实掉落物更新，串行对照的区域更新数应为零。

运行 `node test/mixin-policy/check.mjs $base build/regionforge-1.20.1-0.5.9.jar` 可在不启动游戏的情况下检查[九类调用点](../test/mixin-policy/README.md)。255 组正反例包含漏掉同一方法中第二次调用、错误的调用方签名和重复注入。此步骤只检查回退决策，实际线程归属要在实服核验。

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

## 复测时钟分配量

先运行 `java tools/Build.java - test` 编译核心测试类。使用支持按线程统计分配量的 64 位 JDK 17，在源码根目录执行以下命令。

```powershell
java -XX:ActiveProcessorCount=2 -cp build/test-classes tools/ClockAllocation.java 4096
```

工具只启动核心调度器，没有游戏进程。每次命令独立启动一个 JVM，预热 40 轮后计算 100 轮的每轮字节数和每次推进字节数，并核对推进次数。比较其他版本时，将同一份工具复制到其源码目录、重新编译该版本核心类、保持 JDK 和参数一致。不同虚拟机的对象布局可能影响读数。

## 排查出生区生成异常

本机协议客户端收到传送后立即确认，等 125 毫秒再发静止位置。新传送或断线会取消旧位置。旧版测试在同刻反复回发位置，可能引起大量速度纠正，空 Forge 上也能复现。联机集成测试、可见性和多维度测试都会检查速度与移动纠正记录。

启动用例在独立的本机测试目录使用普通生存地形。首次生成和读档都向控制台查询同一个 64 位种子。为避免数值精度损失，测试脚本和结果文件将种子保存为十进制字符串。脚本结束时还原测试前的配置。交付服务端仍自行生成世界种子。

## 实现边界

- `BootMixins` 读取 Forge 启动清单。基础 ID 为 `minecraft`、`forge`、`regionforge`。出现额外 ID 时，77 个服务端 Mixin 中有 22 个无需注入，保留 55 个。基础组合跳过 `ActorPathMixin`，保留 76 个。清单暂不可用时沿用原注入计划。启动后还要复核实际模组集合及方块页、追踪接口。`trusted-mods` 和单项审查不会重新开启这些仅限基础组合的优化。
- `LevelTicksMixin` 先检查 `LevelTicks`、外层 `PriorityQueue` 和待执行的 `ArrayDeque` 是否为原版类型，并核对外层比较器身份。`TickPreparation` 仅接受原版 `LevelChunkTicks`、精确的 `PriorityQueue` 和 `ScheduledTick.DRAIN_ORDER`。遇到自定义队列或比较器时保留原队列。`ReadMixin` 提交前和进入 I/O 邮箱后分别核对待写表，只有精确的 `LinkedHashMap` 才走优化路径。已有待写记录的坐标交回原版读取。
- `RegionReadGuard` 只允许原版区域文件、编码 1 至 3、精确的 `ByteArrayInputStream` 和 `DataInputStream` 组合。真正返回的流还要与打开时标记的实例一致。自定义流、外置数据及未知编码不会交给解码池。详见[只读模组清点与启动检查](OPERATIONS.md#按功能检查模组)。

- `SpawnTableMixin` 在 Forge 已经派发 `LevelEvent.PotentialSpawns`、处理取消分支后，才检查是否需要重建候选表。仅当原表类型和条目类型均为原版，长度、顺序、每一项的对象身份完全相同，才可返回原表。前 128 次另外构建新表，核对总权重与条目。不保留跨事件缓存，不消耗额外的随机数。发生不一致即停用。
- `tables-off` 单独关闭候选表复用，同时保留本地数量判断。带测试模组的 `caps-guard` 通过 `rfspawntables` 验证 5 次真实 Forge 事件，包括不改动、增加、移除、同权替换和取消。检查访问次数、返回顺序和原列表是否保持原样。

- `caps`、`caps-serial`、`caps-off`、`caps-guard` 在四个真实协议连接下开启夜间自然刷怪，检查正常刷怪、切换 safe 和 off、旁观、跨维度移动和重新登录。并行维度测试要求玩家进入下界后观察到至少 128 次工作线程查询。关闭维度并行后，相同场景的工作线程查询数须为零。只在 auto 模式且无额外模组时启用索引遍历。测试同时核对真实刷怪、128 次原版校验、前后两次 auto 命中以及停用期间计数冻结。`CapScanTest` 用独立迭代器逐次比较 49,152 个允许或拒绝的决定及其访问顺序。
- `LocalCapMixin` 位于全局数量检查之后，只在对应维度的所属线程读取原版当前刷怪轮次中已生成的 Guava 不可变列表。调用已有的玩家计数规则，不提高生物上限，也不缓存刷怪决定。缺少缓存、列表类型不匹配、维度归属不匹配或第三方模组存在时调用原方法。

- `BarrierPool` 记录本线程在当前线程池中的角色。工作线程、协调线程或独占回调内部再次同步调用同一个池时，就地按序处理嵌套任务。首次异常会保留到批次结束，已接收的后续任务仍按序执行一次，其他异常可从 getSuppressed() 读取。其他线程池仍独立调度。禁止在自己的活动批次里关闭线程池。`CoordinatorTest` 占满两个工作线程，分别检查协调回调、两种独占回调模式、异常传播及后续复用。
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
- `WalkNeighbourMixin` 只替换步行节点类型计算内对相邻方块的调用。仅限本维度所有者或持有同一世界读租约的区域线程、原版导航视图和普通已加载区块。检测范围是 3×3×3 中排除中间竖列后的 24 格。同一区块段内才直接读取方块状态，仅在这一次遍历中按对象身份复用最多 3 个已证明无风险的普通状态。水、火标签在每次查路时重新判断。前 128 次可跳过的检查仍调用原版并比较结果及坐标。在所有比对完成前继续调用原版。若出现差异，使用原版结果并关闭本次启动的优化。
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
- `IndependentRegions` 对分离数据使用独立的 50 毫秒目标周期，同一单元及相邻单元不会重叠。`FurnaceClocks` 只发布稳定燃烧区间的整数进度，真实 ticker 每次最多采纳一步。`DropMerges` 计算候选索引，提交前重新检查实例、区块和距离，再调用原版物品合并逻辑。
- `TickPreparation` 和 `ChunkReads` 分别处理队列副本和已脱离文件句柄的压缩数据。外部 `.mcc`、待写入数据、异常队列及无法分离的工作留在原有路径。
- `TrackingFrame.Cursor` 只缓存当前已选中的一行。观察者历史在同一帧中只增加，失效时余下的行必须全部交给原版。复测时覆盖连续调用 `hasNext()`、直接调用 `next()`、选中后失效和跨区传送。
- `RegionScheduler` 的普通和独立任务具有不同的汇合与提交语义。`CallbackIsolationTest` 对照任务读取、计算和提交时的断言与类链接错误，并检查普通任务的虚拟机错误仍向外传播。详细约定及示例见 [API.md](API.md)。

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

所有者保留原队列直到恢复完成。工作线程只接收独立的 `PreparedQueue.Work` 和截止时刻，原队列不会被传给线程池。按计划取完到期事件时，直接接回剩余堆。如果其他转换器减少可用名额、提前检查迭代器或插入元素，则从原堆的副本重新取出已经消耗的数量。不要把剩余的到期项逐个重新插入堆，那会改变相同优先级对象的次序。

`EngineTest.queues()` 比较 2,000 组带有相同键值的队列。除总数外，还核对每次取出的对象身份与遍历顺序，并用完全相同的比较键单独测试迭代器删除。

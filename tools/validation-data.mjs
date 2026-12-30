import assert from 'node:assert/strict';
import {storageProof} from './report-model.mjs';

const count=n=>n.toLocaleString('en-US');
const millis=n=>(Math.round(n*1000+1e-8)/1000).toFixed(3);
function median(samples) {
    const sorted=samples.map(x=>x.ms).sort((a,b)=>a-b);
    return (sorted[Math.floor((sorted.length-1)/2)]+sorted[Math.floor(sorted.length/2)])/2;
}

export function validationData(model,data,legacyReads){
    const {tests,audited,scenarios,flight,flightAnimals}=model;
    const choices=n=>data['dispatch-'+n].runs[0].phases.filter(p=>p.policy==='auto').map(p=>p.parallelChoices?'并行':'串行').join('、');
    const live=data.live.runs[0].first, serial=data.serial.runs[0].first;
    const dropTotal=field=>data.live.runs.reduce((n,run)=>n+run.first[field],0);
    const h=data['heavy-live'].runs[0].first, long=data.long;
    const waves=data.topology.runs;
    const [residents,restarted]=data.residents.runs;
    const utility=data.utility.runs[0];
    const lines=[
        '## 本次实测',
        '',
        '**'+tests.length+' 组通过**，其中 '+audited+' 组另读停服存档。生产模组 SHA-256 为 `'+model.sha+'`。',
        '',
        '### 区块写入、传送与随机刻',
        '',
        ...storageProof(data).map(([title,headline,detail])=>'- **'+title+'**　'+headline+'。'+detail),
        '',
        '这 15 组重启测试与 E5 的长测分别统计。区块段写入和分批存盘测试各自读取停服存档，未重复计入上方单独运行存档审计的组数。',
        '',
        '### 玩家计时、营火与模组边界',
        '',
        '- 两个协议客户端进入同一主世界。人为阻塞一个区域的时钟后，该区玩家定时器推进 '+residents.slowDelta+' 刻，远区推进 '+residents.fastDelta+' 刻。远区客户端收到 '+residents.confirmedSwaps+' 次换手确认。跨区、跨维度、取消、掉线重连及切换模式均检查回调归属与重复执行。',
        '- 四处共 400 只牛，按 auto、safe、off、auto 切换。末次测量跨度 '+data.cpu.runs[0].phases.at(-1).windows[1].elapsedMs+' 毫秒，JVM 平均 '+data.cpu.runs[0].phases.at(-1).windows[1].jvmCores+' 个逻辑核，区域线程合计 '+data.cpu.runs[0].phases.at(-1).windows[1].regionCores+' 核。长窗包含之前的模式，独立复测时占用会变化。未批准探针时也可读到 CPU 数据。',
        '- 启用调度采样后，在 4 个围栏放入 512 只动物。两次自动模式各比较 16 对真实批次，2 线程分别选择'+choices(2)+'，4 线程分别选择'+choices(4)+'。在自动、安全、关闭、恢复、配置禁用及额外模组保护下，逐一核对每只动物的繁殖冷却变化量和经过的游戏刻，重启读档并核对全部 UUID。每批只执行一次，选择会随机器和负载变化。',
        '- 分别在测试模组和加入 Create 的环境执行 3 轮关闭。合计 '+[data.modes,data['modes-create']].flatMap(x=>x.runs[0].rounds).reduce((n,p)=>n+p.refused,0)+' 次完成回调能读取状态，但不能在关闭中再次开启时钟。关闭后没有残留任务，恢复后两种任务各自只写回一次。',
        '- 区块段计数测试在重启前后各核对 600 个位置和 64 份高度图，其中 20 份在停服期间移除并由原版重建。七组保存结果的高度数组摘要一致。解码线程预统计在重启后供加载方复用 '+data.palette.runs[1].preparedUsed+' 次，参与处理的并发任务峰值为 '+data.palette.runs[1].preparedPeak+'。自动模式同时读回并核对了 '+data.palette.runs[1].airMaps+' 份空区块高度图。自动模式重启时完成 '+data.palette.runs[1].paletteFast+' 个区块段的计数合并，'+data.palette.runs[1].paletteFallback+' 次使用原表。禁用、额外模组保护及纯 Forge 对照均复核方块和流体状态。',
        '- 无流体区块段测试每轮固定 48 头牛。检查脚下放水、上一区块段放水、跨区块和含水半砖。前 128 次候选逐格检查。两轮自动模式共有 '+data.drybox.runs[0].rounds.reduce((n,p)=>n+p.dryRegional,0)+' 次区域线程命中。加入水后观察到 '+data.drybox.runs[0].rounds.reduce((n,p)=>n+p.wetFallback,0)+' 次原流程查找。安全、关闭、配置禁用和额外模组对照均未启用。',
        '- 区块交界测试每轮有 68 头牛，逐头核对着地和停稳位置。移走四角中三个支撑方块后仍能站稳，撤去最后一个后下降一格。另核对四向撞墙和栅栏。自动模式下跨区块移动查找命中 '+data.borders.runs[0].rounds.reduce((n,p)=>n+p.movementBorder,0)+' 次，支撑查找命中 '+data.borders.runs[0].rounds.reduce((n,p)=>n+p.supportBorder,0)+' 次，两项各自先与原版比对 128 次。',
        '- 移动碰撞每轮核对 80 头牛，比较刚着地和停稳后的坐标，误差不超过 0.003 格。前 128 次候选使用原结果，同时按顺序比较每个碰撞形状的方框。两轮自动模式在区域线程命中 '+data.sweep.runs[0].rounds.reduce((n,p)=>n+p.movementRegional,0)+' 次，另有 '+data.sweep.runs[0].rounds.reduce((n,p)=>n+p.movementFallback,0)+' 次按原方法查找。安全、关闭、配置禁用和额外模组对照均未启用。',
        '- 视野测试使用两个客户端，分别在正负坐标活动。每轮移动 20 次，核对 '+data.watch.runs[0].rounds[0].packets+' 个加载和卸载包的坐标与先后顺序。两轮自动模式累计跳过 '+data.watch.runs[0].rounds.reduce((n,p)=>n+p.watchSkipped,0)+' 次无变化的区块检查。安全、关闭、手动禁用及额外模组对照没有跳过检查。该计数不代表节省了相同数量的网络包。',
        '- 脚下支撑方块测试每轮检查 52 头牛。自动模式启动后先核对 '+data.support.runs[0].rounds[0].checked+' 次原查找结果。两轮自动模式有 '+data.support.runs[0].rounds.reduce((n,p)=>n+p.supportRegional,0)+' 次查找在区域线程完成，'+data.support.runs[0].rounds.reduce((n,p)=>n+p.supportFallback,0)+' 次不适用的查找回到原流程。半砖、栅栏和移走脚下方块后的高度与空服相同。安全、关闭、手动禁用和额外模组对照均无命中。',
        '- 同一区域内，取消正在执行第一步的方块实体模拟。两组测试均延迟主线程轮询，已取消任务只进入一次计算且没有写回。同一方块实体的对照任务各自推进 4 步，主线程恢复后仅提交 1 次。',
        '- 每轮检查四处共 40 头牛的着火状态，并核对干地、入水和含水台阶上的摔落距离。岩浆仍会点燃牛。自动模式两轮有 '+data.fluids.runs[0].rounds.reduce((n,p)=>n+p.regionalDry,0)+' 次区域线程空表处理。安全模式、关闭、手动禁用和额外模组均无命中，原版空服通过同样的行为检查。',
        '- 4 个持小麦的协议客户端分别引导 8 只牛。普通地面和带障碍的区块边界上，四处均有牛抵达玩家附近。前 128 次可优化的检查逐次比对原版类型和最终游标，随后区域线程完成 '+data.walkers.runs[0].rounds.reduce((n,p)=>n+p.walkRegional,0)+' 次快速检查。另测安全与关闭模式、手动关闭、额外模组和空 Forge。',
        '- 4 个客户端在两个营地间移动。自动、手动关闭和未批准模组三组各核对 13 轮，覆盖正负方向 128 格边界、旁观者、离线重连、进入下界以及切换模式。自动组触发 '+data.spawning.runs[0].builds+' 次候选索引构建，两项对照均为 0。候选数变化不能直接折算为 TPS 提升。',
        '- 4 个客户端观察三处共 108 个盔甲架，跨区、切换模式并让一名玩家重连。每组 6 轮，逐人检查 36 个可见对象的实际身份、重复生成和旧配对清除。自动模式检测到 '+data.viewers.runs[0].rounds.reduce((a,p)=>a+p.absent,0)+' 次无需解绑的远处检查。另与空 Forge、关闭跟踪窗口、未批准测试模组对照。',
        '- 在四个远区的 16 只牛上调用原版脚步方法，逐一检查声音和 STEP 事件的次数、顺序及线程。未触发脚步时，'+data.steps.runs[0].idle.animalTicks+' 次动物更新共交接 '+data.steps.runs[0].idle.handoffs+' 次。首轮脚步测试共交接 '+data.steps.runs[0].cases[0].handoffs+' 次，其中呼吸与装备检查 '+(2*data.steps.runs[0].cases[0].animalTicks)+' 次，脚步与环境声 '+data.steps.runs[0].cases[0].stepAndAmbient+' 次。全部请求分 '+data.steps.runs[0].cases[0].rounds+' 轮独占处理，单轮最多 '+data.steps.runs[0].cases[0].peak+' 个请求。逐次唤醒对照同样核对声音和事件。包含 4 只静音牛，另测单项触发、无效果、空气、取消事件和切换模式。未信任测试模组时没有区域线程参与。交接计数包含偶发的环境音，不能当作整服性能提升比例。',
        '- 轮换 auto、safe、off、auto，在两个独立区块段替换 '+data.pages.runs[0].phases.reduce((n,p)=>n+p.mutations,0)+' 个方块。每次写后核对差异和一致性，另测熔岩反应、含水台阶、卸载重载和重启。空 Forge、手动关闭、加入 Create 等模组后分别复测。',
        '- 严格保护下绑定木桶和 Create 创造马达。在一个区域阻塞时，远区和下界仍完成 '+data['blockjobs-create'].runs[0].heldCommits+' 个提交。原坐标换机使旧任务失效。核对卸载、取消、回调异常、拒绝非主线程登记和模式切换。重启后再次验证传动轴转速和两维度木桶库存。未接管 Create 自身更新。',
        '- 预加载目的地，服务端视距 4。两名协议客户端分别核对每次远距离移动的 109 个目标区块坐标及原区卸载顺序。启用落点优先时中心从第 55 个提前至第 1 个。这里测的是顺序，不含客户端显示时间。',
        '- 网络压缩默认关闭。单独启用后，两条真实协议连接往返传送，穿插验证 '+data.packets.runs[0].verified.reduce((s,n)=>s+n,0)+' 条长短消息。切换 safe 和 off 后不再使用快速档。另测空 Forge、手动关闭和未审查探针。没有测量公网带宽。',
        '- 在三个坐标轴的正负两侧放置 8 个盔甲架。小范围查询、提前停止、大范围回退、移出再移回、删除和重建均逐项核对。两次启动共检查 '+data.sections.runs.reduce((s,r)=>s+r.results.length,0)+' 组结果，另在空 Forge、默认保护和关闭优化后复测。计数只代表执行次数。',
        '- 4 名协议客户端分布在近处和远处。交换手持物、位置和游戏模式后，牛跟随小麦，僵尸选择生存玩家。主测试核对 '+data.goals.runs[0].choices.length+' 次选择，自动模式提前排除 '+data.goals.runs[0].proof.reduce((n,p)=>n+p.excluded,0)+' 个候选人次。safe、off 和未信任探针下计数不增长，空 Forge 另作行为对照。',
        '- 普通实体在旧计算被阻塞时连续迁移 '+data.moving.runs[0].heldMoves+' 次。等待期间远区完成 '+data.moving.runs[0].heldCommits+' 项任务。完成位移后，旧计算失效并从已发布状态继续。核对同 UUID 替换、跨维度换实例、卸载、512 项取消、超额拒绝、故意抛错和重启不重放。未信任探针时复测相同生命周期，关闭实体时钟时两项请求均返回 STOPPED。',
        '- 随玩家移动的模拟成功提交 '+residents.simulated+' 次，共核对 '+residents.simulationSteps+' 个有效步骤。未信任探针时，另有 '+data['sim-guard'].runs[0].commits.length+' 项成功提交。探针在工作线程触发 '+data['sim-guard'].runs[0].controlledErrors+' 次计算异常，在主线程触发 '+data['sim-guard'].runs[0].callbackErrors+' 次回调异常，后续任务仍可成功提交。',
        '- 邻区阻塞时，相邻单元登记等待。额外观察 '+data.isolate.runs[0].held.stableTicks+' 刻，冲突和唤醒次数均未增加。释放后连同新产生的等待共唤醒 '+(data.isolate.runs[0].after.clockHandoffs-data.isolate.runs[0].held.clockHandoffs)+' 次，任务成功提交，停止后等待和预留数量都为零。',
        '- 两处营火的进度分别从 '+residents.before[0]+'、'+residents.before[1]+' 变为 '+residents.after[0]+'、'+residents.after[1]+'。阻塞期间执行保存，换料和重启后读取到 '+restarted.reopened.join('、')+'。用测试指令把两份配方推进至末段后，分别掉落一个成品。独立时钟不接管玩家物理、网络或全部世界逻辑。',
        '- 以空的全局信任名单测试 Clumps、FerriteCore、ModernFix 和内嵌的 MixinExtras。开启精确匹配的可选配置后，熔炉推进 '+utility.cookSteps+' 步，营火推进 '+utility.campfireSteps+' 步。默认严格配置和额外加入 Jade 的测试均保持保护。另用探针验证只批准营火时其余七项仍受保护。',
        '',
        '### 同一世界的并发证据',
        '',
        '- 探针在 '+live.animals+' 只动物的 '+live.elapsed+' 个游戏刻中记录了 '+count(live.events)+' 次 `LivingTickEvent`。同时进入回调的峰值为 '+live.overlap+'，串行对照为 '+serial.overlap+'。未发现重复、漏刻、同区冲突或错误归属。',
        '- 首次启动及重启后，自动模式合计触发 '+count(dropTotal('modItemTicks'))+' 次模组物品回调、'+count(dropTotal('frictionCalls'))+' 次自定义地面摩擦回调、'+count(dropTotal('fluidCalls'))+' 次流体移动及 '+count(dropTotal('expires'))+' 次同刻过期事件。流体的推力、摔落系数及灭火属性合计查询 '+count(dropTotal('falls')+dropTotal('pushes')+dropTotal('extinguishes'))+' 次。移动中点火 '+count(dropTotal('ignitions'))+' 次，另核对 '+count(dropTotal('fireChecks'))+' 次灭火判断。自定义垫块触发 '+count(dropTotal('shapes'))+' 次带物品上下文的碰撞形状查询和 '+count(dropTotal('contacts'))+' 次落地响应。猪在模组流体中游动 '+count(dropTotal('wades'))+' 次，羊触发 '+count(dropTotal('animalFriction'))+' 次模组地面摩擦。临时换栈并还原 '+count(dropTotal('restores'))+' 次，原版合并函数进入和返回各 '+count(dropTotal('mergeHeads'))+' 次。以上回调和计时段后临时挂载的乘客更新均在世界所属线程执行。同期区域线程执行了 '+count(dropTotal('regionalDropTicks'))+' 次原版掉落物更新，串行对照为零。测试模组仅在隔离目录中放行。',
        '- 一只牛进入两个远区之间的空单元，再离开。三个阶段的并发峰值为 '+waves[0].phases.map(p=>p.overlap).join(' → ')+'。重启前后另做 '+waves.reduce((s,r)=>s+r.switches,0)+' 次连续切换，逐刻核对 '+count(waves.reduce((s,r)=>s+r.continuous.events,0))+' 次动物更新，最终读回 '+data.topology.anvil.unique+' 个不同的 UUID。',
        '- 只装 RegionForge 的另一轮测试放入 '+flightAnimals+' 只动物。JFR 在 '+flight.qualified+' 条有 CPU 活动的区域线程上采到 '+count(flight.livingSamples)+' 个同时包含 `ActorTicks.visit`、`ServerLevel.tickNonPassenger` 与生物代码的调用栈。'+flight.windowsWithSeveralWorkers+' 个 50 毫秒窗口采到了多条线程。落入同一时间窗不能证明两个样本在同一纳秒执行，直接重叠由上面的事件探针测量。',
        '- 开启八个第三方模组并显式信任测试组合后，区域线程累计执行 '+count(h.animalTicks)+' 次动物更新，实体处理峰值为 '+h.entityPeak+'。三客户端长测另在普通地形轮换 '+long.rounds+' 轮，停服后读到 '+count(long.anvil.unique)+' 个不同的目标实体 UUID，报告的运行错误为 '+long.errors+'。',
        '',
        '| 区域线程 | 执行栈样本 | 包含实体访问器 | 进入原版实体更新 | 进入生物代码 | 非零 CPU 采样 |',
        '| --- | ---: | ---: | ---: | ---: | ---: |'
    ];
    for(const w of flight.workers) {
        assert.ok(w.executionSamples>=w.visits&&w.visits>=w.tickNonPassenger&&w.tickNonPassenger>=w.livingTicks);
        lines.push('| '+[w.thread,w.executionSamples,w.visits,w.tickNonPassenger,w.livingTicks,w.positiveCpuSamples].join(' | ')+' |');
    }
    const village=data.village.runs[0];
    lines.push('','### 村民寻找工作站时的随机数归属','',
        '在世界线程上构造四个原版重试对象，让它们跨过工作线程更新、safe、恢复 auto 和就业。观测到 '+count(village.final.retryWorkers)+' 次区域线程调用、'+count(village.final.retrySerial)+' 次世界线程调用。区域线程误用先前保存的随机源 '+village.final.retryUnsafe+' 次。世界线程仍按原路径取值，另有创建四个对象时的四次初始化。重启后再次核对。');
    const current=data.village.runs[0].graph;
    const reference=legacyReads.runs[0].graph;
    const protectedRun=data['village-guard'].runs[0].graph;
    const rate=x=>(x.leaseChunkHits+x.leaseChunkMisses>0?
        (100*x.leaseChunkHits/(x.leaseChunkHits+x.leaseChunkMisses)).toFixed(1)+'%':'—');
    lines.push('','### 村庄查询与区块复用','',
        '| 读取方式 | 站点操作轮次 | 区域线程执行轮次 | 错误 | 已稳定的距离读取 | 待更新回退 | 兴趣点交回次数 | 区块复用率 |',
        '| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |');
    for(const [title,q] of [['启用两项优化',current],['关闭两项优化',reference],['默认模组保护',protectedRun]]){
        lines.push('| '+[title,q.graphRounds,q.graphWorkers,q.graphErrors,count(q.poiSettledReads),
          count(q.poiPendingReads),count(q.poiOwnerCalls),rate(q)].join(' | ')+' |');
    }
    lines.push('','每轮在独立的工作站上先申请再释放票据，核对本区段和相隔两个区段的距离。读取计数取完成第 24 轮后第一次状态查询的累计值，包含之前的村民活动。各次启动的 AI 路径和总回调数会变化，不能用这些次数直接推算 TPS 增幅。关闭两项优化后仍启用实体并行。保护模式下，工作由维度线程执行。');
    lines.push('','### 整服每刻耗时中位数','','| 场景 | 每侧窗口数 | 空 Forge / ms | RegionForge / ms | 耗时变化 |',
        '| --- | ---: | ---: | ---: | ---: |');
    for (const s of scenarios) {
        const a=median(s.baseline),b=median(s.current),change=(b/a-1)*100;
        lines.push('| '+[s.label,s.current.length,millis(a),millis(b),(change>0?'+':'')+change.toFixed(1)+'%'].join(' | ')+' |');
    }
    lines.push('','### 单独测量同世界实体更新','','四次独立开服，每次在同一 JVM、同一个世界内用 512 只动物交替测试串行和仅实体并行。固定 JVM 可见处理器数为 8。关闭维度、机器、计划刻、随机刻、区块解码与独立时钟。两种模式各预热一次，再以相反的起始次序采样，每侧 4 个窗口。分批唤醒与逐次唤醒使用不同进程。每次切换后至少经过 112 刻再读数，表中为整服每刻耗时中位数。这里的串行侧加载了处于关闭模式的 RegionForge，和上表的空 Forge 基线分开统计。','',
        '| 区域线程 / 唤醒 | 串行 / ms | 仅实体并行 / ms | 耗时变化 | 区域动物更新 | 请求 / 独占轮次 |',
        '| --- | ---: | ---: | ---: | ---: | ---: |');
    for(const {workers,batched,samples} of model.crossover){
        const off=samples.filter(s=>!s.enabled),on=samples.filter(s=>s.enabled);
        const a=median(off),b=median(on),rate=(b/a-1)*100;
        lines.push('| '+[workers+' 条 / '+(batched?'分批':'逐次'),millis(a),millis(b),(rate>0?'+':'')+rate.toFixed(1)+'%',count(on.reduce((s,x)=>s+x.ticks,0)),
            count(on.reduce((s,x)=>s+x.ownerCalls,0))+' / '+count(on.reduce((s,x)=>s+x.rounds,0))].join(' | ')+' |');
    }
    lines.push('','### 停服后逐台读取熔炉','','| 负载 | 运行方式 | 铁矿石 | 铁锭 | 累计烹饪步数 |',
        '| ---: | --- | ---: | ---: | ---: |');
    for(const load of ['heat','dense'])for(const mode of ['baseline','auto']){
        const r=data[load+'-'+mode].anvil;
        lines.push('| '+[count(r.furnaces),mode==='auto'?'RegionForge':'空 Forge',count(r.ore),count(r.ingots),count(r.steps)].join(' | ')+' |');
    }
    lines.push('','每台炉初始装入 64 份原料。脚本逐台检查原料与铁锭的总和、剩余燃料及烧炼进度，表内为各组存档合计。不同批次的放置、停服时刻略有差异，铁锭数量用于核对存档，不能单独用来推算固定时间内的产率。');
    return lines.join('\n');
}

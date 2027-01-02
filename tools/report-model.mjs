import assert from 'node:assert/strict';

const storageNames={packing:'区块段写入',arrivals:'批量传送','tick-index':'随机刻索引',autosave:'分批存盘'};
export function storageProof(results){
    const [pack,restart]=results.packing.runs;
    const [travel,fresh]=results.arrivals.runs;
    const actions=results['tick-index'].runs;
    const [running,paused]=results.autosave.runs;
    const sum=key=>actions.reduce((n,r)=>n+r[key],0).toLocaleString('en-US');
    return [
        [storageNames.packing,'每次核对 '+pack.verified+' 个位置和 '+restart.disk.sections+' 个区块段',
            '两次停服后分别读取调色板和方块数据。自动、单独启用两项编码、全部禁用及模组保护的结果均与空 Forge 一致。重启后重排 '+restart.counters.converted+' 段，按四位编码写入 '+restart.counters.compacted+' 段。'],
        [storageNames.arrivals,'同一刻到达 '+travel.first.held+' 个远区',
            '检查相同区块、分散到达和手动预加载。切到安全模式后剩余 '+travel.safe.held+' 个临时票据。持票停服后重启，残留 '+fresh.fresh.held+' 个，手动强制加载仍保留。'],
        [storageNames['tick-index'],sum('updates')+' 次更新，'+sum('indexProbes')+' 次原版对照',
            '检查红石矿石熄灭、熔岩源和重启读档。两轮索引命中 '+sum('indexHits')+' 次，比对差异 '+sum('mismatches')+' 次。另测关闭配置与额外模组保护。'],
        [storageNames.autosave,'每轮复查 '+running.verified+' 个区块',
            '首轮提前写入 '+running.after.saveWrites+' 次，单刻最多 '+running.after.savePeak+' 次。重启后执行 save-off，观察期提前写入 '+paused.after.saveWrites+' 次。恢复并强制存盘后核对方块和箱内绿宝石数量。']
    ];
}

// Keep the offline view small. Full summaries and inventory digests live in docs/results.
export function reportModel(meta,results) {
    const scenarios=[];
    const stats=(name,label,title,detail,path,read,processors=6)=>{
        const a=results[path+'-baseline'], b=results[path+'-auto'];
        const get=r=>read(r).map(({ms,elapsed,tick,tps})=>({ms,elapsed,tick,tps}));
        const baseline=get(a), current=get(b);
        assert.ok(baseline.length>=3&&baseline.length===current.length,name);
        assert.ok([...baseline,...current].every(s=>s.ms>0&&s.elapsed>=105));
        const item={name,label,title,detail,processors,baseline,current};
        if(['heat','dense'].includes(path)&&name!=='idle'){
            const last=read(b).at(-1);
            item.cooks={steps:last.cookSteps,waits:last.cookWaits,errors:last.clockErrors,rejected:last.cookRejected};
            if(['three','dense'].includes(name))item.stock=[a.anvil.ingots,b.anvil.ingots];
        }
        scenarios.push(item);
    };
    stats('animals','同世界 · 512 只动物','四个远区的动物 AI',
        '主世界四个围栏，各有 128 只动物。每次采样后清点数量，停服后检查实体 UUID、区块坐标和 64 个苹果。未安装探针。',
        'animals',r=>r.runs[0].times,8);
    stats('mixed','同世界 · 三名玩家','三名协议客户端与 192 个 AI 实体',
        '普通地形，同一主世界三个远区。每区有牛、羊、村民和鸡各 16 只。客户端轮换位置 10 轮，期间保存和重载，结束后采样。','mix',r=>r.tickSamples);
    stats('worlds','跨维度 · 三名玩家','三个维度中的传送与实体更新',
        '主世界、下界和末地各有 64 个 AI 实体。三名协议客户端跨维度轮换 10 轮，再测量稳定阶段。此处的并行收益可能来自不同维度。','worlds',r=>r.tickSamples);
    stats('idle','对照 · 空载','强制加载相同位置，尚未放置机器',
        '三个维度各保留四个加载点，无在线玩家。仅反映本机空载时的调度开销，样本量较小。','heat',r=>r.phases[0].samples);
    for(const [id,profile,i] of [['one','heat',1],['three','heat',2],['many','dense',1],['dense','dense',2]]){
        const base=results[profile+'-baseline'].phases[i], test=results[profile+'-auto'].phases[i];
        assert.equal(base.name,test.name);
        assert.equal(base.count,test.count);
        const count=base.count.toLocaleString('en-US');
        stats(id,(i===1?'同世界':'跨维度')+' · '+count+' 台炉',count+' 台燃烧中的原版熔炉',
            (i===1?'四组熔炉位于主世界，另外两个维度保留加载点。':'主世界、下界和末地各有四组熔炉。')+
            '停服后逐台核对原料、产物、燃料和烹饪进度。独立时钟可能让部分炉子等待，耗时变化不能直接换算成产量变化。',
            profile,r=>r.phases[i].samples);
    }
    const live=results.live.runs[0].first,serial=results.serial.runs[0].first;
    const fluids=results.physics.runs[0],garden=results.plants.runs[0],route=results.hoppers.runs[0];
    const circuits=results.circuits.runs[0],village=results.village.runs[0];
    const stalled=results.isolate.runs[0],burn=results.cook.runs[0].held,heavy=results['create-trusted'].runs[0];
    const topology=results.topology.runs;
    const [resident,reloaded]=results.residents.runs;
    const scoped=results.utility.runs[0];
    const storage=storageProof(results);
    const proof=[
        ...storage,
        ['逻辑核占用','400 只牛，5 秒和 60 秒两种窗口','按实际时长核算 JVM、主线程、区域、独立时钟、维度与解码的 CPU 时间。核对 safe、off、重新开启以及未审查模组。'],
        ['跨区实体可见性','4 名玩家，108 个盔甲架','每轮核对四名玩家看到的全部实体。切换模式时跨区，随后一人掉线重连。对照空 Forge、单独关闭跟踪窗口和未审查模组。'],
        ['实体调度采样','每轮 512 只动物','2 和 4 个区域线程各自比较 16 对批次。核对每只动物繁殖冷却与游戏刻的差值。逐批次只走一条执行路径，另测关闭和模组保护。'],
        ['模式切换','2 组，共 '+[results.modes,results['modes-create']].flatMap(x=>x.runs[0].rounds).reduce((n,p)=>n+p.refused,0)+' 次嵌套切换被拒绝','任务结束回调可以查询状态。切换期间不能重开时钟。恢复后新任务均恰好提交一次。'],
        ['区块段计数','重启前后各 600 个坐标和 64 份高度图，'+results.palette.runs[1].paletteFast+' 段合并计数，其中 '+results.palette.runs[1].preparedUsed+' 段采用解码线程的结果','检查负高度、80 种有色方块、含水半砖和熔岩。大编号回到原表，保留首见顺序。'],
        ['无流体区块段','48 头牛，'+results.drybox.runs[0].rounds.reduce((n,p)=>n+p.dryBlocks,0)+' 个干燥位置','在干燥区域放入水和含水半砖。验证流体刚出现、碰撞箱跨段或跨区块时的灭火和摔落距离。'],
        ['区块交界处的碰撞','68 头牛，'+results.borders.runs[0].rounds.reduce((n,p)=>n+p.movementBorder,0)+' 次跨区块移动查找','核对交界处着地、单角支撑、移除最后一块支撑、四向撞墙和栅栏。与空服、禁用选项及额外模组保护组对照。'],
        ['移动碰撞','80 头牛，'+results.sweep.runs[0].rounds.reduce((n,p)=>n+p.movementRegional,0)+' 次区域查找','四个方向撞墙，另测区块交界、半砖、栅栏和活板门。逐头比对落点、是否着地和停稳后的坐标。'],
        ['视野区块更新','2 名客户端，'+results.watch.runs[0].rounds.reduce((n,p)=>n+p.packets,0)+' 个区块包','按坐标和先后顺序核对加载与卸载，覆盖八个方向、原区块内移动、垂直移动与跨两格回退。'],
        ['脚下支撑方块','4 处，'+results.support.runs[0].rounds.reduce((n,p)=>n+p.supportRegional,0)+' 次区域线程查找','每轮核对 52 头牛的落地状态和高度，覆盖方块交界、区块边界、半砖、栅栏和移走脚下方块。'],
        ['实体与流体','4 处，'+results.fluids.runs[0].rounds.reduce((n,p)=>n+p.regionalDry,0)+' 次区域线程空表处理','每轮为 40 头牛核对干地、水、含水台阶和岩浆。让着火的牛入水，核对灭火和摔落距离重置。'],
        ['步行寻路','4 群牛，'+results.walkers.runs[0].rounds.reduce((n,p)=>n+p.walkRegional,0)+' 次区域线程快速检查','先对照 128 次原版结果和最终坐标。用小麦引导牛群穿过区块边界，并检查额外模组、手动关闭和空 Forge。'],
        ['刷怪玩家筛选',results.spawning.runs[0].rounds.length+' 轮，两个相距较远的区块','4 个协议客户端反复穿过 128 格边界，检查旁观、负坐标、重连和跨维度。关闭开关或加载测试模组后核对同样的人数。'],
        ['脚步声与游戏事件','16 只牛，'+results.steps.runs[0].cases[0].handoffs+' 次总交接，脚步与环境声 '+results.steps.runs[0].cases[0].stepAndAmbient+' 次','先测静止状态的呼吸和装备检查，再逐一核对四个远区的脚步声与 STEP 的顺序、数量和执行线程。首轮共 '+results.steps.runs[0].cases[0].rounds+' 轮独占处理。检查静音、单项触发、空气、事件取消、模式切换和未批准的模组。另用每次单独唤醒复核。'],
        ['方块状态缓存',results.pages.runs[0].phases.reduce((n,p)=>n+p.mutations,0)+' 次方块替换','逐次比较两个 4096 格区块段。检查水和岩浆、含水台阶、区块卸载、重启及保护模式。另与空 Forge 和手动关闭对照。'],
        ['绑定 Forge 机器的任务','阻塞期间完成 '+results['blockjobs-create'].runs[0].heldCommits+' 个远区任务','同坐标更换 Create 马达，旧结果失效。重启后复查马达、传动轴和两维度木桶。另测取消、卸载、关闭和异常。'],
        ['网络压缩与区块顺序','2 条连接，'+results.packets.runs[0].verified.reduce((s,n)=>s+n,0)+' 条消息','同一连接切换 auto、safe 和 off，交替传输长短消息并跨区往返。逐个核对 109 个目标区块及原区卸载顺序。中心区块从第 55 个提前到首个。'],
        ['小范围实体查询','8 个盔甲架，'+results.sections.runs.reduce((n,r)=>n+r.results.length,0)+' 次结果核对','让查询框跨越三个坐标零点。检查返回顺序、限制数量、移动和移除，在保存重启后复测，并对照空 Forge、保护模式和手动关闭。'],
        ['原版生物选目标','4 名玩家，'+results.goals.runs[0].choices.length+' 次选择','牛跟随持小麦的玩家，僵尸选择生存玩家。交换左右位置，切换 auto、safe 和 off，并与空 Forge、未信任探针比较。'],
        ['随实体移动的任务',results.moving.runs[0].heldMoves+' 次迁移，'+results.moving.runs[0].commits.length+' 次提交','阻塞旧计算，原区往返后转到远区。另检查同 UUID 替换、卸载、跨维度换实体、512 个取消与重启。'],
        ['玩家多步计算',resident.simulated+' 次提交，'+resident.simulationSteps+' 步','校验计算顺序、接收玩家和主线程归属。另在默认保护下测试纯函数出错、取消和恢复。'],
        ['玩家跨区交接','慢区 '+resident.slowDelta+' 刻，远区 '+resident.fastDelta+' 刻','两个本地协议客户端。远端完成 '+resident.confirmedSwaps+' 次换手。验证跨维度迁移、掉线重连、取消和旧任务失效。计数指区域定时器。'],
        ['营火与存档',resident.before[0]+' → '+resident.after[0]+' 与 '+resident.before[1]+' → '+resident.after[1],'阻塞期间执行保存，重启后继续烹饪。'+(reloaded.exactlyTwoItems?'两处共掉落两件成品。':'未确认输出。')],
        ['按功能保护','8 项分别判断','指定三模组组合中，熔炉和营火分别推进 '+scoped.cookSteps+'、'+scoped.campfireSteps+' 步。加入额外模组后自动收紧保护。'],
        ['动物更新',live.overlap+' 路同时进入',live.animals+' 只动物 × '+live.elapsed+' 刻，'+live.events.toLocaleString('en-US')+' 次 Forge 回调。串行对照峰值 '+serial.overlap+'，重复、漏刻、同区冲突均为零。'],
        ['掉落物与 Forge',live.regionalDropTicks.toLocaleString('en-US')+' 次区域线程更新','首轮触发 '+live.modItemTicks+' 次模组物品回调、'+live.frictionCalls+' 次摩擦回调和 '+live.fluidCalls+' 次流体移动回调，随后 '+live.expires+' 次过期事件均成功延长寿命。首次和重启都核对了临时换栈、流体属性、合并入口及乘客更新，未发现错线程。'],
        ['区域合并与拆分',topology[0].phases.map(p=>p.overlap).join(' → ')+' 路回调','一只牛进入中间单元，两个远区合并为一组。它离开后并行恢复。重启前后另做 '+topology.reduce((s,r)=>s+r.switches,0)+' 次连续切换，逐刻核对 33 只牛。'],
        ['物理与世界写入',fluids.sourcePeak+' 路水源事件',fluids.sourceEvents.toLocaleString('en-US')+' 次水源事件，'+fluids.spawned+' 个重力方块全部落地。实体生成均在世界线程执行。'],
        ['作物生长',garden.overlap+' 路生长事件',garden.post.toLocaleString('en-US')+' 次实际生长。'+garden.mature+' 株成熟，Forge 拒绝生长的 '+garden.blocked+' 株保持初始状态。'],
        ['漏斗运输',route.moved.overlap+' 路物品事件','144 条木桶运输线，输出间隔为 8 刻。锁定后停运，解锁并重启后保留 '+route.final.output.toLocaleString('en-US')+' 个金粒。'],
        ['红石电路',circuits.last.circuitCallbacks.toLocaleString('en-US')+' 次真实回调','252 条线路，三个维度。逐刻检查通电、断电、侦测器短脉冲和再次通电，时序错误为零。'],
        ['村民工作站',village.final.sites+' 个独立站点','空闲阶段观察到 '+village.idle.idleWorkers+' 次工作线程更新。认领、拆除、重新就业和重启后检查工作站票据与线程。'],
        ['区域阻塞','持续 '+stalled.held.elapsed+' 刻','本地仍为 '+stalled.held.local+' 堆，远处完成 '+stalled.held.steps+' 步并合并为 '+stalled.held.remote+' 堆。相邻单元连续 '+stalled.held.stableTicks+' 刻未重试，获准后完成提交。'],
        ['独立熔炉','进度 '+burn.slow.progress+' 与 '+burn.fast.progress,'受阻单元内的炉子等待时，远区仍能烹饪。换料、重载与两次重启后检验全部输出。'],
        ['Forge 模组','8 个第三方模组','显式信任的隔离测试包含 '+(heavy.modChecks.includes('create_motor_shaft_and_reversed_gear')?'Create 传动和反向齿轮、':'')+'农夫乐事烹饪与传送板。默认保护另有对照。']
    ];
    const crossover=['only-2','only-4','immediate-4','immediate-2'].map(id=>{
        const {workers,batched,samples}=results[id].runs[0];
        return {workers,batched,samples};
    });
    const names={...storageNames,palette:'区块段计数',drybox:'无流体区块段',borders:'区块交界处的碰撞',sweep:'移动碰撞',watch:'视野区块更新',support:'脚下支撑方块',modes:'模式切换',fluids:'实体与流体',walkers:'步行寻路',spawning:'刷怪玩家筛选',cpu:'逻辑核占用',viewers:'跨区实体可见性',steps:'脚步声与游戏事件',pages:'方块状态缓存',blockjobs:'方块实体任务',packets:'网络压缩与区块顺序',sections:'小范围实体查询',goals:'原版生物选目标',entities:'随实体移动的任务',residents:'玩家和营火时钟',compatibility:'分项模组兼容',verify:'空服与模组',live:'实体与掉落物',topology:'动态合并与拆分',crossover:'仅实体并行',isolation:'阻塞隔离',furnaces:'独立熔炉',physics:'水流与重力',
        plants:'植被随机刻',hoppers:'漏斗与比较器',circuits:'红石时序',village:'工作站',launch:'启动脚本',players:'协议客户端',benchmark:'性能采样'};
    const tests=meta.cases.map(t=>({id:t.id,group:t.id.startsWith("dispatch-")?"实体调度采样":names[t.script],mode:t.mode,audit:Boolean(t.audit)}));
    for(const t of tests)assert.ok(t.group,'Unlabelled test case '+t.id);
    return {version:meta.version,forge:meta.forge,game:meta.game,sha:meta.modSha256,scenarios,proof,tests,
        flight:results.flight.flight,flightAnimals:results.flight.runs[0].expected,crossover,
        audited:tests.filter(t=>t.audit).length,stress:{mobs:results.long.aiMobs,rounds:results.long.rounds}};
}

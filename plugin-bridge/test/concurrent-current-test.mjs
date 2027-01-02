// Synthetic only. No server, local build, historical summaries or external packages.
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {readFileSync} from 'node:fs';
import {currentInventory,verifyCurrent,verifyPair,verifyReceipt} from './concurrent-current.mjs';

const sha=s=>createHash('sha256').update(s).digest('hex');
const names=['regionforge-1.20.1-0.5.9.jar','soil-plugins-1.20.1-0.1.5.jar','soil-runtime-1.20.1-0.1.5.jar',
    'test-soilcheck.jar','soilwhere-mod.jar','soilwhere-plugin.jar','test-bukkit.jar','test-spigot.jar','test-paper.jar','test-interop.jar'];
const build=Object.fromEntries(names.map(name=>[name,sha('synthetic '+name)]));
const common={minecraft:'1.20.1',forge:'47.4.32',java:17,regionForge:'0.5.9',pluginBridge:'0.1.5',sha256:build};
const health=window=>({window,samples:window,gaps:0,tps:20,intervalMs:50,intervalP95:51,intervalMax:54,
    intervalOver100:0,workMs:8,workP95:11,workMax:17,workOver56:0});

function fixture(mode,kind) {
    const forge=mode==='forgeperms',moving=kind!=='steady',count=moving?40:24,half=count/2,windows=moving?12:6;
    const label='sim-'+mode,prefix='sp'+sha(label).slice(0,6);
    const handler=forge?'luckperms:permission_handler':'soilplugins:bridge';
    const expected=currentInventory(common,mode,build);
    assert.equal(Object.keys(expected).length,31);
    assert.ok(expected[forge?'mods/LuckPerms-Forge-5.4.102.jar':'plugins/LuckPerms-Bukkit-5.5.103.jar']);
    const all='async '+count+'/'+count;
    const raw={mode,handler,count,sessions:count+half,windows,ticks:windows*105,areas:count/4,
        events:['entered '+count,'attachment isolation','deny '+half+' soilcheck.granted','deny '+half+' soilwhere.position',
            'async '+half+'/'+count,'unset '+half+' soilcheck.granted','unset '+half+' soilwhere.position','quit '+half,
            'entered '+half,all,'fresh sessions',...Array(windows).fill(all),'quit '+count,'all disconnected, queues empty'],
        commands:[],health:[],locationReplies:count*(windows+4),locationDenials:half,drained:true,emptyAfterQuit:true,
        code:0,errors:[],sha256:structuredClone(expected)};
    const sequence='soilhello soilwhere soilinterop soilinterop soilinterop soilwhere soilinterop soilwhere soilinterop soilhello soilwhere soilinterop'+
        ' soilinterop soilinterop soilwhere soilhello'.repeat(windows);
    raw.commands=sequence.split(' ').map((command,i)=>({clients:i===3?half:count,command,lastReplyMs:4}));
    if(moving)raw.movement={stepPackets:19200,blocksPerPlayer:192,confirmedCrossings:480,corrections:0};
    const lines=['java version 17','[main/INFO]: [RegionForge] bootMixins=MODDED vanillaHooksSkipped=22',
        'Forge mod loading, version 47.4.32, for MC 1.20.1 with MCP 20230612.114412',
        'MinecraftForge v47.4.32 Initialized','Starting minecraft server version 1.20.1','Done (1s)',
        '[RegionForge] compatProfile=strict furnacePolicy=false campfirePolicy=false',
        '[RegionForge] RegionForge enabled=true dimensions=unreviewed-mods regions=true workers=3 cellChunks=4 machines=false',
        'WITNESS mod-to-plugin plugin:ready primary=true','Active Forge permission handler '+handler,'SoilWhere 1.0.0',
        'Soil plugins 0.1.5 | enabled='+(forge?8:9)+' failed=0'];
    const users=Array.from({length:count},(_,i)=>prefix+String(i).padStart(2,'0'));
    const join=name=>lines.push('WITNESS pre-login '+name,'WITNESS login '+name);
    const quit=name=>lines.push('WITNESS quit '+name);
    const grants=allowed=>users.forEach((_,i)=>lines.push('WITNESS permission worker-to-owner grant='+(i<allowed)));
    const even=users.filter((_,i)=>i%2===0);
    users.forEach(join);
    for(const node of ['soilcheck.granted','soilwhere.position'])
        for(const name of even)lines.push('Set '+node+' to false for '+name+' in global');
    grants(half);
    for(const node of ['soilcheck.granted','soilwhere.position'])
        for(const name of even)lines.push('Unset '+node+' for '+name+' in global');
    even.forEach(quit);even.forEach(join);grants(count);
    const census=Array.from({length:10},(_,i)=>'pen'+i+' has 24 [soilfarm]');
    if(kind==='farm')lines.push('Summoned new Cow\n'.repeat(240),...census);
    lines.push('The time is 1000');
    for(let i=1;i<=windows;i++){
        grants(count);
        lines.push('The time is '+(1000+105*i));
        const rows=[health(100),health(1200)];
        raw.health.push({elapsed:105,rows});
        for(const row of rows)lines.push('health '+Object.entries(row).map(p=>p.join('=')).join(' ')+' workOver50=0');
    }
    if(kind==='farm'){
        raw.farm={areas:10,cows:240,hoppers:40,itemsBefore:12800,itemsAfter:12800,transferred:Array(40).fill(64)};
        lines.push(...census);
        const stack='{id: "minecraft:iron_ingot", Count: 64b}';
        for(let i=0;i<40;i++){
            const area=Math.floor(i/4),x=320*(area%3)+3*(i%4),z=320*Math.floor(area/3)+5;
            lines.push('SOIL_LOCKED_'+i+'_OK');
            for(const [j,n] of [1,0,4].entries())lines.push(x+', '+(j-60)+', '+z+' has the following block data: ['+Array(n).fill(stack).join(', ')+']');
        }
    }
    const queue='pending=0/1024 deferred=0/64 bytes=0/4194304',online=n=>'There are '+n+' of a max of '+count+' players online';
    lines.push(queue,'mod:soilwhere/v1/position','plugin:soilwhere/v1/current',online(count),
        'logins rate=0 capacity=0 pending=0 peak=0 queued=0 released=0 departed=0 overflow=0 stopped=0 errors=0');
    users.forEach(quit);
    lines.push(online(0),queue,'Saved the game',online(0),queue,'Soil plugin runtime closed','All dimensions are saved');
    return {raw,label,expected,log:lines.join('\n')};
}
const check=({raw,label,expected,log})=>verifyCurrent(raw,log,label,expected);
let rejected=0;
async function reject(source,changes){
    for(const change of changes) {
        const copy=structuredClone(source);
        change(copy);
        await assert.rejects(check(copy),assert.AssertionError);
        rejected++;
    }
}
const runs=[];
for(const mode of ['forgeperms','luckperms']){
    const test=fixture(mode,'walk'),result=await check(test);
    runs.push(result);
    assert.equal(result.commandReplies,2380);
    assert.equal(result.positionReplies,640);
    assert.equal(result.asyncPermissionReplies,560);
    assert.equal(result.asyncPermissionDenials,20);
    assert.equal(result.sessions,60);
    assert.equal(result.stepPackets,19200);
    assert.equal(result.confirmedCrossings,480);
    assert.equal(result.sampledTicks,1200);
    assert.doesNotMatch(JSON.stringify(result),/sim-|\.jar|server\.log|sp[a-f0-9]{6}|sha256|WITNESS/);
    await reject(test,[
        s=>s.raw.sha256['mods/test-soilcheck.jar']=sha('stale'),s=>s.raw.sha256['plugins/extra.jar']=sha('extra'),
        s=>delete s.raw.sha256['plugins/soilwhere-plugin.jar'],s=>s.raw.sha256['plugins/Vault.jar']=sha('replaced'),
        s=>s.raw.errors.push('error'),s=>s.raw.code=1,s=>s.raw.reason='aborted',s=>s.raw.world='private',
        s=>s.raw.commands[3].clients++,s=>s.raw.commands[0].command='other',s=>s.raw.commands[2].user='private',
        s=>s.raw.commands[0].lastReplyMs=300000,s=>s.raw.commands[0].lastReplyMs=0,
        s=>s.log=s.log.replace('workOver50=0','workOver50=9'),
        s=>s.raw.sha256['mods/'+names[0]]=sha('stale core'),
        s=>s.log=s.log.replace('47.4.32','47.4.31'),
        s=>s.log=s.log.replace('server version 1.20.1','server version 1.20.10'),
        s=>s.log=s.log.replace('v47.4.32 Initialized','v47.4.32 failed'),
        s=>s.log=s.log.replace('compatProfile=strict','compatProfile=relaxed'),
        s=>s.log=s.log.replace('RegionForge enabled=true','RegionForge enabled=false'),
        s=>s.log=s.log.replace('vanillaHooksSkipped=22','vanillaHooksSkipped=0')+'\n[RegionForge] bootMixins=MODDED vanillaHooksSkipped=22',
        s=>{s.raw.health[1].rows[1].samples=102;s.log=s.log.replace(/(health window=1200 samples=1200[\s\S]+?health window=1200 samples=)1200/,'$1102')},
        s=>{const lines=s.log.split('\n'),lp=lines.filter(line=>/^(Set|Unset) /.test(line));s.log=lines.filter(line=>!lp.includes(line)).concat(lp).join('\n')},
        s=>{let i=0;const after=[];s.log=s.log.split('\n').filter(line=>{
            if(line.includes('worker-to-owner grant=') && ++i>120){after.push(line);return false;}
            return true;
        }).concat(after).join('\n')},
        s=>s.raw.locationDenials--,s=>s.raw.events.shift(),s=>s.raw.drained=false,s=>s.raw.movement.corrections++,
        s=>s.raw.health[0].rows[0].workP95++,s=>s.raw.health[1].rows[1].samples--,s=>s.label='different',
        s=>s.log=s.log.replace(/WITNESS login (\w+39)\n/,'').replace(/(WITNESS quit \w+00\n)/,'$1WITNESS login sp'+sha(s.label).slice(0,6)+'39\n'),
        ...['SoilWhere 1.0.0','WITNESS login','WITNESS quit','grant=false','Set soilwhere.position','The time is 1105',
            'health window=100','Saved the game','All dimensions are saved','released=0'].map(x=>s=>s.log=s.log.replace(x,'removed')),
        s=>s.log+='\n[Server thread/ERROR] test',s=>s.log+='\nTimed out waiting for the LuckPerms worker thread pool'
    ]);
}
verifyPair(runs);
verifyPair([runs[0]]);
assert.throws(()=>verifyPair([runs[0],runs[0]]),assert.AssertionError);
const steady=await check(fixture('luckperms','steady'));
assert.equal(steady.clients,24);
assert.equal(steady.sampledTicks,600);
assert.throws(()=>verifyPair([runs[0],steady]),assert.AssertionError);
const farm=fixture('forgeperms','farm');
assert.equal((await check(farm)).transferred,2560);
await reject(farm,[s=>s.raw.farm.transferred[0]++,s=>s.log=s.log.replace('SOIL_LOCKED_7_OK','unlocked'),
    s=>s.log=s.log.replace('Count: 64b','Count: 63b'),s=>s.log=s.log.replace('pen9 has 24','pen9 has 23'),
    s=>{delete s.raw.farm;s.log=s.log.split('\n').filter(line=>!line.includes('SOIL_LOCKED_')).join('\n')}]);
// Completion order within an async permission batch is deliberately unconstrained.
const shuffled=fixture('luckperms','walk');
shuffled.log=shuffled.log.replace('grant=true','grant=swap').replace('grant=false','grant=true').replace('grant=swap','grant=false');
assert.equal((await check(shuffled)).asyncPermissionReplies,560);
const summary=JSON.stringify(farm.raw),local={version:1,kind:'farm',
    runnerSha256:sha(readFileSync(new URL('concurrent.mjs',import.meta.url))),summarySha256:sha(summary),logSha256:sha(farm.log)};
verifyReceipt(local,summary,farm.log,'farm');
for(const change of [{version:2},{kind:'walk'},{runnerSha256:sha('old')},{summarySha256:sha('changed')},
    {logSha256:sha('other')},{private:'unwanted'}])
    assert.throws(()=>verifyReceipt({...local,...change},summary,farm.log,'farm'),assert.AssertionError);
const edited=structuredClone(farm.raw);
edited.commands[2].lastReplyMs++;
assert.throws(()=>verifyReceipt(local,JSON.stringify(edited),farm.log,'farm'),assert.AssertionError);
for(const wrong of [{regionForge:'0.5.7'},{pluginBridge:'0.1.4'},{sha256:{...build,'test-paper.jar':sha('stale')}}])
    assert.throws(()=>currentInventory({...common,...wrong},'forgeperms',build),assert.AssertionError);
console.log('PASS synthetic 24-client and 40-client checks, both backends, farm replay and',rejected,'invalid local records rejected');

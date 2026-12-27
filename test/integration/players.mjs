// Local, disposable protocol test. Uses minecraft-protocol 1.68.0 as a vanilla client.
// Never connects outside loopback. The delivery server keeps online-mode=true.
import {followTeleports} from './teleport.mjs';
import fs from 'node:fs';
import crypto from 'node:crypto';
import path from 'node:path';
import net from 'node:net';
import {spawn} from 'node:child_process';
import {createRequire} from 'node:module';
import {fileURLToPath} from 'node:url';
import {setTimeout as delay} from 'node:timers/promises';
import assert from 'node:assert/strict';

const mc=createRequire(import.meta.url)('minecraft-protocol');
const dir=path.dirname(fileURLToPath(import.meta.url));
const [serverArg,profile='p1',mode='auto']=process.argv.slice(2);
const terrain=process.argv.includes('--terrain');
const regional=process.argv.includes('--same-world');
const mixed=process.argv.includes('--mixed');
const sampleCount=Number(process.argv.find(s=>s.startsWith('--samples='))?.split('=')[1]??0);
assert.ok(Number.isInteger(sampleCount)&&sampleCount>=0&&sampleCount<=50);
const tickSamples=[];
const rounds=Number(process.argv.find(s=>s.startsWith('--rounds='))?.split('=')[1]??5);
const population=Number(process.argv.find(s=>s.startsWith('--mobs-per-dimension='))?.split('=')[1]??24);
assert.ok(Number.isInteger(rounds)&&rounds>=5&&rounds<=200);
assert.ok(Number.isInteger(population)&&population>=4&&population<=144);
if(!serverArg||!/^[a-z0-9-]+$/.test(profile)||!['auto','baseline','safe'].includes(mode))throw Error('Pass a test server path, profile and mode');
const root=fs.realpathSync(serverArg);
const file=x=>path.join(root,x);
if(!fs.existsSync(file('.regionforge-test-only'))||!/^eula=true\s*$/mi.test(fs.readFileSync(file('eula.txt'),'utf8')))
    throw Error('Requires a separate test install with accepted EULA');
const world='rf-clients-'+profile;
if(fs.existsSync(file(world)))throw Error('Test world exists, change profile');
const mods=fs.readdirSync(file('mods')).filter(f=>f.endsWith('.jar'));
if(mode==='baseline')assert.equal(mods.length,0);
else assert.ok(mods.length===1&&mods[0].startsWith('regionforge-'));
const host='127.0.0.1';
const port=await new Promise((res,rej)=>{
    const socket=net.createServer();
    socket.on('error',rej);
    socket.listen(0,host,()=>{const p=socket.address().port;socket.close(()=>res(p))});
});
let props=fs.readFileSync(path.join(dir,'server.properties'),'utf8')
    .replace('server-port=0','server-port='+port).replace('level-name=world','level-name='+world)
    .replace('spawn-npcs=false','spawn-npcs=true')
    .replace('online-mode=true','online-mode=false').replace('enforce-secure-profile=true','enforce-secure-profile=false');
if(terrain)props=props.replace(/^level-type=.+$/m,'level-type=minecraft\\:normal').replace(/^generator-settings=.+$/m,'')
    .replace('generate-structures=false','generate-structures=true');
assert.ok(/^server-ip=127\.0\.0\.1$/m.test(props));
assert.ok(/^spawn-npcs=true$/m.test(props)&&/^spawn-animals=true$/m.test(props));
const safeProps=fs.existsSync(file('server.properties'))?fs.readFileSync(file('server.properties')):null;
fs.writeFileSync(file('server.properties'),props+'\ngamemode=creative\nallow-flight=true\n');
fs.mkdirSync(file('defaultconfigs'),{recursive:true});
fs.writeFileSync(file('defaultconfigs/forge-server.toml'),'[server]\nadvertiseDedicatedServerToLan=false\n');
const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'):'java';
const args='@libraries/net/minecraftforge/forge/1.20.1-47.4.32/'+(process.platform==='win32'?'win_args.txt':'unix_args.txt');
fs.mkdirSync(file('test-results'),{recursive:true});
const log=fs.createWriteStream(file('test-results/'+world+'.log'));
const server=spawn(java,['-Dfile.encoding=UTF-8','-Dterminal.jline=false','-Dterminal.ansi=false','-Dforge.disableUpdateChecker=true',
    '-XX:ActiveProcessorCount=6','-Xms512M','-Xmx2304M',args,'nogui'],{cwd:root,windowsHide:true,stdio:'pipe'});
const clients=[],stats=[],errors=[];
let output='',ended=false,closing=false,seq=0;
const done=new Promise(resolve=>{
    server.once('exit',c=>{ended=true;resolve(c)});
    server.once('error',e=>{ended=true;errors.push(e.message);resolve(-1)});
});
for(const stream of [server.stderr,server.stdout]){
    stream.setEncoding('utf8');
    stream.on('data',s=>{output+=s;log.write(s)});
}
async function until(condition,description,ms=40000){
    const end=Date.now()+ms;
    while(!condition()){
        if(ended||errors.length||Date.now()>end)throw Error(description+' '+errors.join(' / ')+'\n'+output.slice(-2200));
        await delay(50);
    }
}
function send(line){log.write('>>> '+line+'\n');server.stdin.write(line+'\n')}
async function batch(commands){
    const prev=output.length,token='RF_CLIENT_'+(++seq)+'_OK';
    send([...commands,'say '+token].join('\n'));
    await until(()=>output.includes('[Server] '+token,prev),'command barrier '+token);
    return output.slice(prev);
}
async function join(username){
    const state={username,login:false,positions:0,respawns:0,chunks:0,worlds:[],keepalives:0};
    const bot=mc.createClient({host,port,username,auth:'offline',version:'1.20.1',checkTimeoutInterval:65000});
    clients.push(bot);stats.push(state);
    bot.on('error',e=>{if(!closing)errors.push(username+': '+e.message)});
    bot.on('end',why=>{if(!closing)errors.push(username+' lost connection '+why)});
    bot.on('kick_disconnect',p=>errors.push(username+' disconnect: '+JSON.stringify(p.reason)));
    bot.on('login',p=>{state.login=true;state.worlds.push(p.worldName)});
    bot.on('respawn',p=>{state.respawns++;state.worlds.push(p.worldName)});
    bot.on('map_chunk',()=>state.chunks++);
    bot.on('keep_alive',()=>state.keepalives++);
    followTeleports(bot,p=>{state.positions++;});
    await until(()=>state.login&&state.positions&&state.chunks,username+' did not enter play');
    console.log('joined',username,state.worlds[0]);
}

const names=['RFNorth','RFSouth','RFEast'];
const dims=regional?['northwest','central','southeast']:['overworld','the_nether','the_end'];
const dimension=d=>regional?'overworld':d;
// Remain outside the End dragon fight arena. The origin and walls of
// another dimension are never used to select or count a tagged mob.
const base=d=>regional?({northwest:-512,central:32,southeast:512})[d]:d==='the_end'?1024:32;
const center=d=>(base(d)+15.5)+' 89 '+(base(d)+15.5);
const census=[];
async function countAnimals(stage){
    const q=await batch(dims.flatMap((d,i)=>[
        'execute in minecraft:'+dimension(d)+' positioned '+center(d)+' store result score pop'+i+' rf_count if entity @e[tag=rf_ai,distance=..32]',
        'execute if score pop'+i+' rf_count matches '+population+' run say RF_POP_'+i+'_OK',
        'scoreboard players get pop'+i+' rf_count'
    ]));
    assert.ok(dims.every((d,i)=>q.includes('[Server] RF_POP_'+i+'_OK')),stage+'\n'+q.slice(-1600));
    census.push({stage,perDimension:dims.map(()=>population)});
}
try {
    await until(()=>output.includes('Done ('),'startup',120000);
    await batch(['scoreboard objectives add rf_count dummy','gamerule doMobSpawning false','gamerule doWeatherCycle false','gamerule maxEntityCramming 0',
        'gamerule randomTickSpeed '+(terrain?3:0),'gamerule doDaylightCycle false','gamerule doMobLoot false',
        ...dims.map(d=>'execute in minecraft:'+dimension(d)+' run forceload add '+base(d)+' '+base(d)+' '+(base(d)+31)+' '+(base(d)+31)),
        ...(mode==='safe'?['regionforge safe']:[])]);
    for(const name of names)await join(name);
    let ready=false;
    for(let attempt=0;attempt<120&&!ready;attempt++){
        const out=await batch(dims.map((d,i)=>'execute in minecraft:'+dimension(d)+' if loaded '+base(d)+' 89 '+base(d)+
            ' if loaded '+(base(d)+31)+' 89 '+(base(d)+31)+' run say RF_ARENA_'+i+'_OK'));
        ready=dims.every((_,i)=>out.includes('[Server] RF_ARENA_'+i+'_OK'));
        if(!ready)await delay(250);
    }
    assert.ok(ready,'Test arena did not load');
    // Fully enclose the test area before clearing terrain. In ordinary Nether
    // terrain this keeps falling gravel and lava outside the measurement.
    const arena=await batch(dims.flatMap(d=>{
        const b=base(d),prefix='execute in minecraft:'+dimension(d)+' run fill ';
        return [prefix+[b,88,b,b+31,96,b+31].join(' ')+' minecraft:bedrock hollow',
            prefix+[b+1,88,b+1,b+30,88,b+30].join(' ')+' minecraft:stone'];
    }));
    assert.equal((arena.match(/Successfully filled/g)||[]).length,6,'Failed to prepare all test arenas');
    for(let round=0;round<rounds;round++){
        const order=names.map((_,i)=>dims[(i+round)%3]);
        await batch(names.map((n,i)=>'execute in minecraft:'+dimension(order[i])+' run tp '+n+' '+center(order[i])));
        await delay(900);
        const state=await batch(names.map((n,i)=>'execute in minecraft:'+dimension(order[i])+' positioned '+center(order[i])+' if entity @a[name='+n+',distance=..8] run say RF_HERE_'+n));
        for(const n of names)assert.ok(state.includes('[Server] RF_HERE_'+n),n+' not in expected dimension');
        if(round===0){
            const summons=[];
            for(const d of dims)for(let i=0;i<population;i++){
                const type=['cow','sheep',regional&&!mixed?'pig':'villager','chicken'][i%4];
                summons.push('execute in minecraft:'+dimension(d)+' run summon minecraft:'+type+' '+(base(d)+3+(i%12)*2)+' 89 '+(base(d)+3+Math.floor(i/12)*2)+' {Invulnerable:1b,PersistenceRequired:1b,Tags:["rf_ai"]}');
            }
            const report=await batch(summons);
            assert.equal((report.match(/Summoned new /g)||[]).length,3*population);
        }
        if(round%5===1)await batch(['save-all flush']);
        if(round===2){
            const from=output.length;
            await batch(['reload']);
            await until(()=>output.includes('Loaded ',from)&&output.includes(' advancements',from),'resource reload');
        }
        await delay(1500);
        await countAnimals('round-'+(round+1));
        console.log('round',round+1,order.join(','));
    }
    await delay(4500);
    if(sampleCount>0){
        const gameTime=async()=>Number((await batch(['time query gametime'])).match(/The time is (\d+)/)?.[1]);
        let last=await gameTime();
        assert.ok(Number.isFinite(last));
        for(let k=0;k<sampleCount;k++){
            let now=last;
            for(let poll=0;poll<40&&now-last<105;poll++){
                await delay(Math.max(100,(105-(now-last))*50));
                now=await gameTime();
            }
            assert.ok(now-last>=105);
            const q=await batch(['forge tps',...(mode==='baseline'?[]:['regionforge status'])]);
            const match=q.match(/Overall: Mean tick time: ([\d.]+) ms. Mean TPS: ([\d.]+)/);
            assert.ok(match);
            tickSamples.push({tick:now,elapsed:now-last,ms:Number(match[1]),tps:Number(match[2])});
            await countAnimals('sample-'+(k+1));
            last=now;
            console.log('sample',k+1,tickSamples.at(-1).ms,'ms');
        }
    }
    const summary=await batch(['list','forge tps',...(mode==='baseline'?[]:['regionforge status']),'save-all flush']);
    assert.match(summary,/There are 3 of a max of 4 players online/);
    if(mode==='auto')assert.match(summary,/dimensions=parallel/);
    if(mode==='safe')assert.match(summary,/dimensions=off/);
    for(const status of stats){
        assert.ok(status.chunks>=10&&(regional?status.positions>=rounds:status.respawns>=rounds-1)&&status.keepalives>0,JSON.stringify(status));
        for(const d of dims)assert.ok(status.worlds.includes('minecraft:'+dimension(d)));
    }
    assert.equal(errors.length,0);
    closing=true;
    clients.forEach(c=>c.end('test complete'));
    await until(()=>names.every(n=>output.includes(n+' left the game')),'disconnect');
    send('stop');
    assert.equal(await Promise.race([done,delay(30000,null,{ref:false})]),0);
    assert.equal((output.match(/moved too quickly|moved wrongly|was kicked for floating/g)||[]).length,0,'movement corrections');
    assert.doesNotMatch(output,/Encountered an unexpected exception|Exception ticking world|Exception ticking player|Failed to start the minecraft server|Watchdog detected|ConcurrentModificationException|RegionForge: synchronous cross-dimension/);
    const field=n=>Number(summary.match(new RegExp('\\b'+n+'=(\\d+)'))?.[1]??0);
    const result={mode,profile,regional,mixed,vanillaClients:stats,aiMobs:population*3,census,rounds,terrain:terrain?'normal':'flat',
        sha256:Object.fromEntries(mods.map(m=>[m,crypto.createHash('sha256').update(fs.readFileSync(file('mods/'+m))).digest('hex')])),
        worldBatches:field('worldBatches'),worldPeak:field('worldPeak'),workerTicks:field('workerTicks'),
        animalTicks:field('animalTicks'),entityBatches:field('entityBatches'),entityPeak:field('entityPeak'),ownerCalls:field('ownerCalls'),ownerActors:field('ownerActors'),
        villagerTicks:field('villagerTicks'),poiOwnerCalls:field('poiOwnerCalls'),poiDistanceHits:field('poiDistanceHits'),
        randomBatches:field('randomBatches'),randomPeak:field('randomPeak'),cropTicks:field('cropTicks'),grassTicks:field('grassTicks'),
        errors:field('errors')+field('decodeErrors')+field('clockErrors'),enclosed:true,invulnerable:true,reload:true,save:true,stopped:true,tickSamples};
    assert.equal(result.errors,0);
    const observedTicks=tickSamples.reduce((sum,s)=>sum+s.elapsed,0)+rounds*24;
    if(mode==='auto'&&regional)assert.ok(result.animalTicks>population*observedTicks&&result.entityPeak>=2,'No sustained same-world actor overlap');
    if(mode==='auto'&&regional&&mixed)assert.ok(result.villagerTicks>Math.floor(population/4)*observedTicks&&result.poiOwnerCalls>0,'No sustained idle villagers or POI handoffs');
    if(mode==='safe'||mode==='baseline')assert.equal(result.animalTicks,0);
    if(mode==='auto')assert.ok(result.worldBatches>0&&result.worldPeak>1&&result.workerTicks===2*result.worldBatches);
    fs.writeFileSync(file('test-results/'+world+'.json'),JSON.stringify(result,null,2)+'\n');
    console.log('PASS',JSON.stringify(result));
} finally {
    closing=true;
    for(const bot of clients)if(!bot.ended)bot.end('shutdown');
    if(!ended){
        send('stop');
        await Promise.race([done,delay(15000,null,{ref:false})]);
        if(!ended){server.kill();await done}
    }
    // No offline server properties left behind in the disposable fixture.
    if(safeProps)fs.writeFileSync(file('server.properties'),safeProps);
    else fs.copyFileSync(path.join(dir,'server.properties'),file('server.properties'));
    log.end();
}

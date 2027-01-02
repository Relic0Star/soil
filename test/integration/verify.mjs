// Standalone real-server regression suite. Use only in an isolated test install.
// No third-party packages. Never writes eula.txt or a production world.
import fs from 'node:fs';
import crypto from 'node:crypto';
import path from 'node:path';
import {spawn} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import assert from 'node:assert/strict';
import {setTimeout as delay} from 'node:timers/promises';

const dir = path.dirname(fileURLToPath(import.meta.url));
const [serverArg, mode='auto', profile='main'] = process.argv.slice(2);
const readStress = process.argv.includes('--chunks');
const guardCommands = process.argv.includes('--command-blocks');
if (!serverArg || !['baseline','auto','safe','mods','trusted','off','api','create','create-trusted'].includes(mode) || !/^[a-z0-9-]+$/.test(profile))
    throw Error('node test/integration/verify.mjs <test install> baseline|auto|safe|mods|trusted|off|api|create|create-trusted [profile]');
const modded = ['mods','trusted','create','create-trusted'].includes(mode), parallel = (mode==='auto'||mode==='trusted'||mode==='create-trusted')&&!guardCommands;
const root = fs.realpathSync(serverArg);
const file = x => path.join(root, x);
const world = 'rf-verify-' + profile;
if (!/^eula=true\s*$/mi.test(fs.readFileSync(file('eula.txt'),'utf8'))) throw Error('A test setup with an accepted EULA is required.');
if (!fs.existsSync(file('.regionforge-test-only'))) throw Error('Missing .regionforge-test-only marker. Refusing to modify this installation.');
if (fs.existsSync(file(world))) throw Error('Test world already exists. Choose another profile.');
const mods = fs.readdirSync(file('mods')).filter(x=>x.endsWith('.jar'));
if (mode === 'baseline') assert.equal(mods.length,0);
else {
    assert.ok(mods.some(m=>/^regionforge-.*\.jar$/.test(m)));
    if (mode==='api') assert.ok(mods.length===2 && mods.includes('regionforgeprobe.jar'));
    else if (!modded) assert.equal(mods.length,1);
}
const props = fs.readFileSync(path.join(dir,'server.properties'),'utf8').replace('level-name=world','level-name='+world);
fs.writeFileSync(file('server.properties'),props+'\nenable-command-block='+guardCommands+'\n');
fs.mkdirSync(file('defaultconfigs'),{recursive:true});
fs.writeFileSync(file('defaultconfigs/forge-server.toml'),'[server]\nadvertiseDedicatedServerToLan = false\n');
const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java') : 'java';
const jargs = 'libraries/net/minecraftforge/forge/1.20.1-47.4.32/' + (process.platform==='win32'?'win_args.txt':'unix_args.txt');
const result = {mode,profile,mods,world,runs:[]};
result.sha256=Object.fromEntries(mods.map(m=>[m,crypto.createHash('sha256').update(fs.readFileSync(file('mods/'+m))).digest('hex')]));
const dest = path.join(root, 'test-results');
fs.mkdirSync(dest,{recursive:true});
const tag = mode+'-'+profile;
const positions = [[-256,-256],[256,-256],[-256,256],[256,256]].map(([x,z])=>({dim:'overworld',x,z}));
const worlds = [positions[0], {dim:'the_nether',x:32,z:32},{dim:'the_end',x:32,z:32}];
const machines = [
    ['furnace','iron_ore','iron_ingot',200],['blast_furnace','iron_ore','iron_ingot',100],
    ['smoker','porkchop','cooked_porkchop',100],['hopper','apple','apple',200]
];
const loads = [...positions,...worlds.slice(1),{dim:'the_end',x:96,z:0}];
const inDim = (d,c) => 'execute in minecraft:'+d.dim+' run '+c;
const point = (d,a,y,b) => (d.x+a)+' '+y+' '+(d.z+b);
const box = (d,a,y,b,c,Y,e) => point(d,a,y,b)+' '+point(d,c,Y,e);
const when = (d,cond,word) => 'execute in minecraft:'+d.dim+' if '+cond+' run say '+word;

async function session(restart) {
    const record = {restart};
    const log = fs.createWriteStream(path.join(dest,tag+(restart?'-restart':'')+'.log'));
    const start = Date.now();
    const child = spawn(java,['-Dfile.encoding=UTF-8','-Dterminal.jline=false','-Dterminal.ansi=false',
        '-Dforge.disableUpdateChecker=true','-XX:ActiveProcessorCount=6','-Xms512M','-Xmx2304M','@'+jargs,'nogui'],
        {cwd:root,stdio:'pipe',windowsHide:true});
    let output = '', ended = false, seq = 0;
    const finished = new Promise(resolve => {
        child.once('error', e => {ended=true;resolve({error:e.message})});
        child.once('exit', (code,signal) => {ended=true;resolve({code,signal})});
    });
    for (const stream of [child.stdout,child.stderr]) {
        stream.setEncoding('utf8');
        stream.on('data', s => {output+=s;log.write(s)});
    }
    const wait = async (word, from=0, ms=30000) => {
        const end=Date.now()+ms;
        while(!output.includes(word,from)){
            if(ended || Date.now()>end) throw Error('No '+word+' from server.\n'+output.slice(-2600));
            await delay(30);
        }
    };
    const send = commands => {
        if(ended) throw Error('Server exited');
        if(!Array.isArray(commands)) commands=[commands];
        log.write(commands.map(c=>'>>> '+c+'\n').join(''));
        child.stdin.write(commands.join('\n')+'\n');
    };
    async function batch(commands) {
        const sent=output.length, end='RF_BARRIER_'+(++seq)+'_OK';
        send([...commands,'say '+end]);
        await wait(end,sent,60000);
        return output.slice(sent);
    }
    async function expect(commands,tokens,attempts=1) {
        let missing=tokens, out='';
        for(let n=0; n<attempts;n++) {
            out=await batch(commands);
            missing=tokens.filter(t=>!out.includes('[Server] '+t));
            if(!missing.length) return;
            await delay(300);
        }
        throw Error('Unmet conditions '+missing.join(',')+'\n'+out.slice(-1800));
    }
    async function stats() {
        const out=await batch(['forge tps',...(mode==='baseline'?[]:['regionforge status'])]);
        const read = name => Number(out.match(new RegExp('\\b'+name+'=(\\d+)'))?.[1]??0);
        const status = {
            dimensions:out.match(/dimensions=([\w-]+)/)?.[1]??'vanilla',
            liveGuard:out.match(/liveGuard=([\w-]+)/)?.[1]??'vanilla',
            regionBatches:read('regionBatches'),regions:read('groups'),regionPeak:read('regionPeak'),
            blocks:read('blockTicks'),fluids:read('fluidTicks'),errors:read('errors'),
            machineBatches:read('machineBatches'),machineTicks:read('machineTicks'),
            callbackBatches:read('callbackBatches'),callbackGroups:read('callbackGroups'),callbackPeak:read('callbackPeak'),
            blockCallbacks:read('blockCallbacks'),fluidCallbacks:read('fluidCallbacks'),callbackOwnerCalls:read('callbackOwnerCalls'),
            animalTicks:read('animalTicks'),itemTicks:read('itemTicks'),entityPeak:read('entityPeak'),
            randomBatches:read('randomBatches'),hopperTransfers:read('hopperTransfers'),circuitCallbacks:read('circuitCallbacks'),
            fallingTicks:read('fallingTicks'),orbTicks:read('orbTicks'),cookSteps:read('cookSteps'),
            cookFrames:read('cookFrames'),cookWaits:read('cookWaits'),cookInvalidations:read('cookInvalidations'),cookRejected:read('cookRejected'),
            clockSteps:read('clockSteps'),clockErrors:read('clockErrors'),clockPending:read('clockPending'),
            worldBatches:read('worldBatches'),worldPeak:read('worldPeak'),workerTicks:read('workerTicks'),
            portals:read('portals'),levelTicks:out.match(/levelTicks=\{([^}]*)\}/)?.[1]??'',
            modPending:read('modPending'),modGroups:read('modGroups'),modCommitted:read('modCommitted'),
            modSkipped:read('modSkipped'),modErrors:read('modErrors'),
            parallelReads:out.includes('parallelReads=true'),chunkDecodes:read('chunkDecodes'),
            decodePeak:read('decodePeak'),decodeInline:read('decodeInline'),decodeErrors:read('decodeErrors'),
            meanMs:Number(out.match(/Overall: Mean tick time: ([\d.]+)/)?.[1]??0)
        };
        return status;
    }
    try {
        await wait('Done (',0,120000);
        record.readyMs=Date.now()-start;
        if(mode!=='baseline') {
            const extra=mods.length>1;
            const expected=extra?'MODDED':'STANDARD',skipped=extra?22:0;
            const boot=[...output.matchAll(/bootMixins=(\w+) vanillaHooksSkipped=(\d+)\b/g)];
            assert.deepEqual(boot.map(m=>[m[1],Number(m[2])]),[[expected,skipped]]);
            const hooks=await batch(['regionforge compat']);
            const live=hooks.match(/forgeModSet=(\w+) pageHook=(\w+) trackingHook=(\w+) vanillaOptimizations=(\w+)/);
            assert.ok(live,'Missing transformed class checks');
            assert.deepEqual(live.slice(1),[extra?'extended':'base',...Array(3).fill(String(!extra))]);
            record.boot={plan:boot[0][1],skipped:Number(boot[0][2]),page:live[2]==='true',tracking:live[3]==='true'};
        }
        const info=await batch(['forge mods','gamerule doMobSpawning false','gamerule doWeatherCycle false',
            'gamerule randomTickSpeed 0','gamerule doDaylightCycle false','gamerule doEntityDrops false',
            'gamerule doTileDrops false','gamerule doFireTick false','gamerule sendCommandFeedback true',
            ...(['safe','off'].includes(mode)?['regionforge '+mode]:[])]);
        assert.match(info,/forge \(47\.4\.32\)/);
        if(mode!=='baseline')assert.match(info,/regionforge \(0\.5\.9\)/);
        if(modded) {
            for(const id of ['farmersdelight','clumps','ferritecore','jade','modernfix','waystones','balm'])assert.ok(info.includes(' : '+id+' ('),id+' was not loaded');
            if(mode.startsWith('create'))assert.ok(info.includes(' : create ('),'Create missing');
        }
        if(!restart) await batch(loads.map(d=>inDim(d,'forceload add '+d.x+' '+d.z)));
        const loadIds=loads.map((_,i)=>'RF_LOADED_'+i+'_OK');
        await expect(loads.map((d,i)=>when(d,'loaded '+point(d,5,74,5),loadIds[i])), loadIds, 130);
        console.log(mode,profile,restart?'restart':'start','loaded all test chunks');
        if(!restart) {
            await batch(['scoreboard objectives add rf_result dummy',
                ...positions.map(d=>inDim(d,'fill '+box(d,0,70,0,15,75,15)+' minecraft:glass hollow')),
                ...worlds.flatMap((d,i)=>[
                    inDim(d,'fill '+box(d,0,79,0,4,79,4)+' minecraft:stone'),
                    inDim(d,'setblock '+point(d,1,80,1)+' minecraft:furnace{CookTimeTotal:200,Items:[{Slot:0b,id:"minecraft:iron_ore",Count:2b},{Slot:1b,id:"minecraft:coal",Count:1b}]}'),
                    inDim(d,'summon minecraft:item '+point(d,3,81,3)+' {PickupDelay:32767s,Item:{id:"minecraft:apple",Count:1b},Tags:["rf_actor_'+i+'"]}')
                ])
            ]);
            if(modded) {
                await batch(['setblock -251 80 -251 farmersdelight:stove[lit=true]',
                    'setblock -251 81 -251 farmersdelight:cooking_pot{Inventory:{Size:9,Items:[{Slot:0,id:"farmersdelight:rice",Count:1b},{Slot:7,id:"minecraft:bowl",Count:1b}]}}',
                    'setblock -250 80 -251 farmersdelight:wooden_basket','setblock -249 80 -251 waystones:warp_plate',
                    'summon minecraft:experience_orb -251 83 -251 {Value:2s}','summon minecraft:experience_orb -251 83 -251 {Value:4s}']);
            }
            if(mode.startsWith('create')){
                await batch(['setblock -254 95 -245 create:creative_motor[facing=east]',
                    'setblock -253 95 -245 create:shaft[axis=x]',
                    'setblock -252 95 -245 create:shaft[axis=x]',
                    'setblock -251 95 -245 create:shaft[axis=x]',
                    'setblock -250 95 -245 create:cogwheel[axis=x]',
                    'setblock -250 96 -245 create:cogwheel[axis=x]']);
            }
            await batch(['fill '+box(positions[3],3,85,3,10,85,10)+' minecraft:barrel',
                ...positions.map((d,i)=>{
                    const [type,input,,duration]=machines[i];
                    const contents=type==='hopper' ? '{TransferCooldown:200,Items:[{Slot:0b,id:"minecraft:apple",Count:1b}]}' :
                        '{CookTimeTotal:'+duration+',Items:[{Slot:0b,id:"minecraft:'+input+'",Count:1b},{Slot:1b,id:"minecraft:coal",Count:1b}]}';
                    return 'fill '+box(d,3,86,3,10,86,10)+' minecraft:'+type+contents;
                })]);
            await batch(positions.map(d=>inDim(d,'fill '+box(d,1,74,1,14,74,14)+' minecraft:sand')));
            await delay(1450);
            for (const [block,y,key] of [['sand',71,'s'],['water',71,'w']]) {
                if(block==='water') {
                    await batch(positions.map(d=>inDim(d,'fill '+box(d,1,74,1,14,74,14)+' minecraft:water')));
                    await delay(2300);
                }
                const words=positions.map((_,i)=>'RF_'+key+i+'_196_OK');
                const jobs=positions.flatMap((d,i)=>[
                    'execute store result score '+key+i+' rf_result run fill '+box(d,1,y,1,14,y,14)+' minecraft:air replace minecraft:'+block,
                    'execute if score '+key+i+' rf_result matches 196 run say '+words[i]
                ]);
                await expect(jobs,words);
                record[block]=196*positions.length;
            }
            await batch(['setblock -248 79 -248 minecraft:stone','setblock -248 80 -248 minecraft:end_portal',
                'summon minecraft:item -247.5 81.2 -247.5 {PickupDelay:32767s,Item:{id:"minecraft:diamond",Count:1b},Tags:["rf_traveler"]}']);
            await expect(['execute in minecraft:the_end positioned 100 50 0 if entity @e[tag=rf_traveler,distance=..16,limit=1] run say RF_PORTAL_OK',
                'execute as @e[tag=rf_traveler] at @s run data get entity @s Pos'],['RF_PORTAL_OK'],32);
            record.endPortal=true;
        }
        const words=worlds.map((_,i)=>'RF_FURNACE_'+i+'_OK');
        const checks=worlds.map((d,i)=>when(d,'data block '+point(d,1,80,1)+' Items[{Slot:2b,id:"minecraft:iron_ingot"}]',words[i]));
        for(const [i,d] of worlds.entries()){
            const id='RF_ACTOR_'+i+'_OK';
            words.push(id);checks.push('execute in minecraft:'+d.dim+' positioned '+point(d,3,81,3)+' if entity @e[tag=rf_actor_'+i+',distance=..12,limit=1] run say '+id);
        }
        if(modded) {
            words.push('RF_COOKING_POT_OK','RF_BASKET_OK','RF_WARP_OK');
            checks.push('execute if data block -251 81 -251 Inventory.Items[{id:"farmersdelight:cooked_rice"}] run say RF_COOKING_POT_OK',
                        'execute if block -250 80 -251 farmersdelight:wooden_basket run say RF_BASKET_OK',
                        'execute if block -249 80 -251 waystones:warp_plate run say RF_WARP_OK',
                        'data get block -251 81 -251');
        }
        await batch(worlds.map(d=>inDim(d,'data get block '+point(d,1,80,1))));
        await expect(checks,words,70);
        // Validate every inventory, not just one representative machine in each cluster.
        const counters = ['scoreboard players set completed rf_result 0'];
        for(const [i,d] of positions.entries())for(let x=3;x<=10;x++)for(let z=3;z<=10;z++){
            const [type,,resultItem]=machines[i];
            counters.push('execute if data block '+point(d,x,type==='hopper'?85:86,z)+
                ' Items[{id:"minecraft:'+resultItem+'",Count:1b}] run scoreboard players add completed rf_result 1');
        }
        counters.push('execute if score completed rf_result matches 256 run say RF_ALL_MACHINES_OK');
        await expect(counters,['RF_ALL_MACHINES_OK'],8);
        record.machineOutputs=256;
        record.furnaces=3;
        record.entities=3;
        if(modded)record.modChecks=['cooked_rice','wooden_basket','warp_plate'];
        if(mode.startsWith('create')){
            await expect(['data get block -254 95 -245','data get block -251 95 -245','data get block -250 96 -245',
                'execute store result score rf_motor rf_result run data get block -254 95 -245 Speed 1',
                'execute store result score rf_shaft rf_result run data get block -251 95 -245 Speed 1',
                'execute store result score rf_gear rf_result run data get block -250 96 -245 Speed 1',
                'scoreboard players operation rf_gear rf_result += rf_shaft rf_result',
                'execute if score rf_motor rf_result = rf_shaft rf_result unless score rf_motor rf_result matches 0 if score rf_gear rf_result matches 0 run say RF_DRIVE_OK'],
                ['RF_DRIVE_OK'],12);
            record.modChecks.push('create_motor_shaft_and_reversed_gear');
        }
        if(restart) {
            const words=['s','w'].flatMap(k=>positions.map((_,i)=>'RF_PERSIST_'+k+i+'_OK'));
            await expect(['s','w'].flatMap(k=>positions.map((_,i)=>'execute if score '+k+i+' rf_result matches 196 run say RF_PERSIST_'+k+i+'_OK')),words);
            record.persisted=true;
        }
        if(readStress){
            // These areas are unforced before shutdown. On restart their first
            // access happens after ServerStartedEvent, not during spawn preloading.
            const regions=[[-4096,-4096],[-4096,4096],[4096,-4096],[4096,4096]];
            const chunks=regions.flatMap(([x,z])=>Array.from({length:16},(_,i)=>[x+16*(i%4)+4,z+16*Math.floor(i/4)+4]));
            const force=action=>regions.map(([x,z])=>'forceload '+action+' '+x+' '+z+' '+(x+63)+' '+(z+63));
            await batch(force('add'));
            const flags=chunks.map((_,i)=>'RF_REMOTE_'+i+'_OK');
            await expect(chunks.map(([x,z],i)=>'execute if loaded '+x+' 87 '+z+' run say '+flags[i]),flags,200);
            const values=chunks.map((_,i)=>'minecraft:barrel{Items:[{Slot:0b,id:"minecraft:emerald",Count:'+(i+1)+'b}]}');
            if(!restart) {
                await batch(chunks.flatMap(([x,z],i)=>[
                    'setblock '+x+' 87 '+z+' '+values[i],
                    'summon minecraft:item '+x+' 89 '+z+' {NoGravity:1b,Age:-32768s,PickupDelay:32767s,Item:{id:"minecraft:apple",Count:1b},Tags:["rf_remote_'+i+'"]}'
                ]));
            }
            const words=chunks.map((_,i)=>'RF_REMOTE_DATA_'+i+'_OK');
            await expect(chunks.map(([x,z],i)=>'execute positioned '+x+' 89 '+z+' if block '+x+' 87 '+z+' '+values[i]+
                ' if entity @e[type=minecraft:item,tag=rf_remote_'+i+',distance=..4] run say '+words[i]),words,40);
            await batch(['save-all flush',...force('remove')]);
            record.remoteInventories=chunks.length;
            record.remoteEntities=chunks.length;
        }
        if(mode==='api') {
            record.api=[];
            for(const variant of ['auto','off','safe']){
                const from=output.length;
                await batch(['regionforge '+variant,'rfprobe']);
                await wait('RF_API_PASS',from,10000);
                const messages=output.slice(from);
                const line=messages.split(/\r?\n/).find(line=>line.includes('RF_API_PASS'));
                assert.match(line,/commits=5 unloaded=1 cancelled=1 stale=1 isolatedError=1/);
                if(variant==='off')assert.match(line,/threads=\[Server thread\]/);
                else assert.match(line,/threads=\[RegionForge-Region-/);
                record.api.push({variant,threads:line.split('threads=')[1]});
            }
            await batch(['regionforge auto']);
            const markers=positions.map((_,i)=>'RF_PROBE_GOLD_'+i+'_OK');
            await expect(positions.map((d,i)=>when(d,'block '+point(d,14,113,14)+' minecraft:gold_block',markers[i])),markers);
        }
        await batch(['save-all flush']);
        const s=await stats();
        record.stats=s;
        assert.equal(s.decodeErrors,0);
        assert.equal(s.clockErrors,0);
        if(!parallel){
            assert.equal(s.callbackBatches,0);
            assert.equal(s.randomBatches+s.hopperTransfers+s.circuitCallbacks,0);
            assert.notEqual(s.liveGuard,'open');
            assert.equal(s.animalTicks+s.itemTicks+s.fallingTicks+s.orbTicks,0);
        }
        if(readStress && restart && !['baseline','off'].includes(mode)){
            assert.ok(s.parallelReads && s.chunkDecodes>=64,'No detached chunk decodes '+JSON.stringify(s));
        }
        console.log(JSON.stringify(s));
        if(parallel){
            assert.equal(s.dimensions,'parallel');
            assert.equal(s.liveGuard,'open');
            assert.ok(s.worldBatches>0&&s.workerTicks===s.worldBatches*2&&s.worldPeak>=2);
            const ticks=Array.from(s.levelTicks.matchAll(/=(\d+)/g),m=>Number(m[1]));
            assert.deepEqual(ticks,[s.worldBatches,s.worldBatches,s.worldBatches]);
            if(!restart){
                assert.ok(s.portals>=1,'Portal not handed off');
                assert.ok(s.machineTicks>=256,'No direct block entity work on region threads');
                assert.ok(s.blockCallbacks>=784&&s.fluidCallbacks>=784&&s.callbackPeak>=2&&s.callbackOwnerCalls>0,
                    'No real water/gravity callbacks on region workers');
                assert.ok(s.fallingTicks>=784&&s.entityPeak>=2,'No actual falling block entity ticks on region threads');
                assert.ok(s.cookSteps>100&&s.cookFrames>=3&&s.cookRejected===0,'Independent furnace clocks did not run');
            }
        }
        if(mode==='mods'||mode==='create')assert.equal(s.dimensions,'unreviewed-mods');
        if(mode==='api'){
            assert.equal(s.dimensions,'unreviewed-mods');
            assert.equal(s.modPending,0);
            assert.equal(s.modCommitted,15);
            assert.equal(s.modSkipped,9);
            assert.equal(s.modErrors,3); // one intentionally failing compute per variant
            assert.equal(s.modGroups,8);
            assert.doesNotMatch(output,/RF_API_FAILED/);
        }
        if(guardCommands){
            assert.equal(s.dimensions,'command-blocks');
            assert.equal(s.worldBatches,0);
            if(!restart)assert.ok(s.machineTicks>0);
        }else if(!parallel)assert.equal(s.machineTicks,0);
        if(mode==='safe'||mode==='off') {
            assert.ok(s.worldBatches<12,'Dimension tick count grew while disabled');
            assert.equal(s.dimensions,mode==='off'?'disabled':'off');
        }
        if(mode==='off'||mode==='baseline')assert.equal(s.regionBatches,0);
        if(!restart&&!['baseline','off'].includes(mode)){
            assert.ok(s.blocks>0&&s.fluids>0&&s.regionBatches>=2&&s.regions>=4,'No scheduled work delegated');
            assert.equal(s.errors,0);
        }
        if(!restart&&parallel){
            record.guardTransitions=[];
            for(const [cmd,expected] of [
                ['scoreboard objectives add rf_health health','scoreboard-criteria'],
                ['scoreboard objectives remove rf_health','parallel'],
                ['team add rf_team','scoreboard-teams'],
                ['team remove rf_team','parallel']
            ]){
                await batch([cmd]);await delay(260);
                const check=await stats();
                assert.equal(check.dimensions,expected);
                record.guardTransitions.push(check.dimensions);
            }
            const off=await batch(['regionforge off']);
            assert.match(off,/enabled=false/);
            await delay(450);
            const after=await stats();
            assert.equal(after.dimensions,'disabled');
            await batch(['regionforge auto']);
            await delay(450);
            const again=await stats();
            record.offStats=after;
            record.resumedStats=again;
            assert.ok(again.worldBatches>after.worldBatches);
            record.switching=true;
        }
        send('stop');
        await wait('All dimensions are saved',output.length,45000);
        const exit=await Promise.race([finished,delay(45000,null,{ref:false})]);
        assert.equal(exit?.code,0,'Abnormal stop');
        assert.doesNotMatch(output,/Encountered an unexpected exception|Exception ticking world|Failed to start the minecraft server|Mixin apply failed|Preparing crash report|Watchdog detected|ConcurrentModificationException|RegionForge: synchronous cross-dimension/);
        if(mode!=='baseline')assert.match(output,/All worker threads stopped/);
        record.stopped=true;
    } finally {
        if(!ended) {
            send('stop');
            await Promise.race([finished,delay(16000,null,{ref:false})]);
            if(!ended)child.kill();
        }
        log.end();
        result.runs.push(record);
        fs.writeFileSync(path.join(dest,tag+'.json'),JSON.stringify(result,null,2)+'\n');
    }
}
await session(false);
await session(true);
console.log('PASS',tag);

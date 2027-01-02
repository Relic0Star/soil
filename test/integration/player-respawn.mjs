// node test/integration/player-respawn.mjs <v2-api or v2-probe fixture> <fresh tag>
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {createRequire} from 'node:module';
import {gunzipSync} from 'node:zlib';
import {planningFixture} from './inventory-pack.mjs';
import {lab,nums} from './lab.mjs';
import {followTeleports} from './teleport.mjs';

const [folder,tag,...extra]=process.argv.slice(2);
assert.ok(folder && /^[a-z0-9-]{1,24}$/.test(tag??'') && !extra.length);
const {root,verifyFiles}=planningFixture([folder,tag]);
const mc=createRequire(import.meta.url)('minecraft-protocol');
const name='RFRespawn',world='minecraft:overworld',where='regionforge player '+name;
const armed='RF_RESPAWN_ARMED owner=true',done='RF_RESPAWN_DONE';
const event='RF_RESPAWN_EVENT owner=true replaced=true listed=true registered=true alive=true loaded=true '+
    'shared=true accepting=true listenerOld=true oldRemoved=true';
const during='RF_RESPAWN_DURING owner=true listenerOld=true',end='RF_RESPAWN_END owner=true listenerNew=true';
const markers=text=>text.split(/\r?\n/).filter(s=>s.startsWith('RF_RESPAWN_'));
const idle=['playerTimers','playerSimulations','clockPending','modPending','entityJobs','entityJobCommits',
    'playerCallbackErrors','playerSimErrors','playerRejected','clockErrors','residentErrors','residentRejected','entityJobErrors'];
function sample(out){
    const s=nums(out);
    return Object.fromEntries(['playerSessions','residentCount','playerDelivered','playerSimulated','playerRetired',
        ...idle].map(k=>[k,s[k]]));
}

let transcript,uuid;
async function exercise({batch,until,text,port,delay}){
    transcript=text;
    await batch(['gamerule doImmediateRespawn false','forceload add 8 8']);
    await until('execute if loaded 8 80 8 run say RF_SPAWN_READY',s=>s.includes('[Server] RF_SPAWN_READY'));
    await batch('fill 6 79 6 10 79 10 stone');
    const bot=mc.createClient({host:'127.0.0.1',port,username:name,version:'1.20.1',auth:'offline',hideErrors:true});
    const wire=[],errors=[];
    let closing=false,ended=false,chunks=0,position,respawn,healed=false;
    bot.on('error',()=>{if(!closing)errors.push('client error')});
    bot.on('kick_disconnect',()=>errors.push('kicked'));
    bot.on('end',()=>{ended=true;if(!closing)errors.push('unexpected disconnect')});
    bot.on('login',p=>wire.push('login '+p.worldName));
    bot.on('map_chunk',()=>chunks++);
    bot.on('death_combat_event',()=>wire.push('death'));
    bot.on('respawn',p=>{
        wire.push('respawn');
        respawn={world:p.worldName,gameMode:p.gamemode};
        position=undefined;
    });
    bot.on('update_health',p=>{if(respawn && p.health>0)healed=true});
    followTeleports(bot,p=>{position=[p.x,p.y,p.z]});
    async function waitFor(test,label){
        const deadline=Date.now()+30000;
        while(!test()){
            assert.deepEqual(errors,[]);
            if(text().includes('RF_RESPAWN_FAIL '))throw Error('Respawn probe failed before '+label);
            if(Date.now()>deadline)throw Error('Missing '+label);
            await delay(20);
        }
        assert.deepEqual(errors,[]);
    }
    // Vanilla adds 0.1 to Y for a forced spawn in air. The initial /tp uses Y=80.
    const arrived=()=>position?.[0]===8.5 && Math.floor(position[1])===80 && position[2]===8.5;
    const active=out=>out.includes('playerClock=active') && out.includes('playerWorld='+world+' ')
        && nums(out).playerChunkX===0 && nums(out).playerChunkZ===0 && nums(out).playerTicks>0;
    try{
        await waitFor(()=>position && chunks,'login and initial chunk');
        uuid=bot.uuid;
        assert.match(uuid,/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/);
        await batch(['spawnpoint '+name+' 8 80 8','tp '+name+' 8.5 80 8.5']);
        await waitFor(arrived,'initial teleport');
        const initial=await until([where,'regionforge status'],active);
        const guard=initial.match(/\bliveGuard=([\w-]+)/)?.[1];
        assert.deepEqual(wire,['login '+world]);
        assert.deepEqual(markers(text()),[]);
        const before=sample(initial);
        assert.deepEqual([before.playerSessions,before.residentCount,before.playerDelivered,before.playerRetired],[1,1,0,0]);
        for(const key of idle)assert.equal(before[key],0,key);

        const arm=await batch(['rfrespawnprobe arm','regionforge status']);
        assert.deepEqual(markers(arm),[armed]);
        assert.deepEqual([nums(arm).playerTimers,nums(arm).playerSimulations],[2,1]);
        await batch('kill '+name);
        // Hold the death screen until both old handles have settled on the owner.
        await waitFor(()=>wire.includes('death') && markers(text()).filter(s=>s.startsWith('RF_RESPAWN_RESULT role=old ')).length>=2,
            'death and old task retirement');
        const dead=sample(await batch('regionforge status'));
        assert.deepEqual(wire,['login '+world,'death']);
        assert.equal(markers(text()).length,3,'unexpected work before the respawn packet');
        bot.write('client_command',{actionId:'perform_respawn'});
        await waitFor(()=>respawn && healed && arrived() && text().includes(done),'live replacement and probe results');
        const current=await until([where,'regionforge status','tag '+name+' list'],active);
        assert.equal(bot.uuid,uuid);
        assert.deepEqual(wire,['login '+world,'death','respawn']);
        assert.deepEqual(respawn,{world,gameMode:1});
        const tags=(current.match(/\bok_\w+\b/g)??[]).sort();
        closing=true;
        bot.end('session complete');
        await waitFor(()=>ended,'client logout');
        const left=await until(['list','regionforge status'],s=>s.includes('There are 0 of a max of 4 players online')
            && nums(s).playerSessions===0 && nums(s).residentCount===0);
        await batch('forceload remove 8 8');
        assert.deepEqual(errors,[]);
        return {guard,wire,respawn,healed,positioned:arrived(),dead,live:sample(current),logout:sample(left),tags};
    }finally{
        if(!ended && !closing){closing=true;bot.end('shutdown')}
    }
}

function privateFile(name){
    const file=path.join(root,name),st=fs.lstatSync(file);
    assert.ok(st.isFile() && st.nlink===1 && fs.realpathSync(file)===file,name);
    return file;
}
verifyFiles();
const original=fs.readFileSync(privateFile('server.properties')),agreement=fs.readFileSync(privateFile('eula.txt'));
if(fs.existsSync(path.join(root,'ops.json')))assert.deepEqual(JSON.parse(fs.readFileSync(privateFile('ops.json'),'utf8')),[]);
for(const key of ['server-ip=127.0.0.1','online-mode=true','enable-query=false','enable-rcon=false'])
    assert.ok(original.toString().split(/\r?\n/).includes(key),key);
let run;
try{
    run=lab(root,'respawn-'+tag,'respawn','residents',{clients:true});
    verifyFiles(run.results.sha256);
    await run.session(exercise);
}finally{
    fs.writeFileSync(privateFile('server.properties'),original);
    assert.deepEqual(fs.readFileSync(privateFile('server.properties')),original);
    assert.deepEqual(fs.readFileSync(privateFile('eula.txt')),agreement);
}
verifyFiles();

// Inspect the entire stopped session. A rejected event submission can finish
// synchronously, before the listener is rebound and the end-of-tick controls run.
const rows=markers(transcript()),proof=run.results.runs[0],outcomes={},writes=[];
const phases=[],early=[];
for(const line of rows){
    const result=/^RF_RESPAWN_RESULT role=(old|event|end) api=(afterPlayer|simulatePlayer|afterEntity|simulateEntity) outcome=([A-Z_]+) owner=true$/.exec(line);
    const write=/^RF_RESPAWN_WRITE role=(old|event|end) api=(afterPlayer|simulatePlayer|afterEntity|simulateEntity) owner=true target=true$/.exec(line);
    if(!result && !write){phases.push(line);continue}
    const [,role,api,outcome]=result??write,key=role+'_'+api;
    assert.ok(phases.includes({old:armed,event,end}[role]),'task observed before its phase: '+key);
    assert.ok(!Object.hasOwn(outcomes,key),'duplicate result or late write for '+key);
    if(role==='event' && !phases.includes(during))early.push(key);
    if(write)writes.push(key);
    else outcomes[key]=outcome;
}
const old=['old_afterPlayer','old_simulatePlayer'],controls=['end_afterPlayer','end_simulatePlayer'];
const atEvent=['event_afterPlayer','event_simulatePlayer','event_afterEntity','event_simulateEntity'];
assert.deepEqual(phases,[armed,event,during,end,done]);
assert.equal(rows.at(-1),done);
assert.deepEqual(Object.keys(outcomes).sort(),[...old,...controls,...atEvent].sort());
const nbt=createRequire(import.meta.url)('prismarine-nbt');
const file=privateFile(path.join(run.results.world,'playerdata',uuid+'.dat'));
const saved=nbt.simplify(nbt.parseUncompressed(gunzipSync(fs.readFileSync(file),{maxOutputLength:16*1024*1024}),'big'));
assert.equal(saved.UUID.map(n=>(n>>>0).toString(16).padStart(8,'0')).join(''),uuid.replaceAll('-',''));
assert.deepEqual(saved.Tags.sort(),proof.tags);
Object.assign(proof,{outcomes,writes,early,savedTags:saved.Tags});
console.log('RESPAWN_EVIDENCE '+JSON.stringify(proof));
assert.equal(proof.guard,run.results.policy?.includes('trusted-mods=regionforgeprobe')?'open':'unreviewed-mods');
for(const key of old)assert.equal(outcomes[key],'STALE',key);
for(const key of controls)assert.equal(outcomes[key],'COMMITTED',key);
const committed=Object.keys(outcomes).filter(k=>outcomes[k]==='COMMITTED').sort();
assert.deepEqual([...writes].sort(),committed);
assert.deepEqual(proof.tags,committed.map(k=>'ok_'+k));
for(const [s,online] of [[proof.dead,0],[proof.live,1],[proof.logout,0]]){
    for(const key of idle)assert.equal(s[key],0,key);
    assert.deepEqual([s.playerSessions,s.residentCount,s.playerRetired],[online,online,2]);
    const delivered=s===proof.dead?[]:committed;
    assert.deepEqual([s.playerDelivered,s.playerSimulated],[delivered.length,delivered.filter(k=>k.includes('_simulate')).length]);
}
for(const key of atEvent)assert.equal(outcomes[key],'COMMITTED',key);
assert.deepEqual(early,[],'event work completed before listener handoff');
run.save();

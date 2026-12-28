// Multiple protocol clients, independent attachments, permission decisions and re-login.
// Use only an isolated, marked installation from prepare.mjs <forgeperms-where|luckperms-where>.
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import net from 'node:net';
import {spawn} from 'node:child_process';
import {createRequire} from 'node:module';
import {setTimeout as delay} from 'node:timers/promises';
import {followTeleports} from '../../test/integration/teleport.mjs';
import {parseHealth} from '../../test/integration/tick-health.mjs';
const mc=createRequire(new URL('../../test/integration/package.json',import.meta.url))('minecraft-protocol');

const [folder,mode,label,countArg='24',samplesArg='6',extra]=process.argv.slice(2);
assert.ok(process.argv.length<=8&&(extra===undefined||extra==='--phases'));
const count=Number(countArg),windows=Number(samplesArg);
assert.ok(['luckperms','forgeperms'].includes(mode)&&/^[a-z0-9-]{1,20}$/.test(label||''));
assert.ok(Number.isSafeInteger(count)&&count>=2&&count<=24&&count%2===0);
assert.ok(Number.isSafeInteger(windows)&&windows>=0&&windows<=12);
const diagnostic=extra==='--phases';
if (diagnostic) assert.equal(windows,0,'Timing checkpoints are separate from the steady run');
const base=fs.realpathSync(folder),file=s=>path.join(base,s),read=s=>fs.readFileSync(file(s),'utf8');
for (const name of ['.regionforge-test-only','eula.txt','server.properties']) assert.ok(fs.lstatSync(file(name)).isFile());
for (const name of ['config','test-results','mods','plugins','soil-libs']) {
    const info=fs.lstatSync(file(name),{throwIfNoEntry:false});
    if (info) assert.ok(info.isDirectory(),name+' must not be a link');
}
const hash=b=>crypto.createHash('sha256').update(b).digest('hex');
assert.equal(read('.regionforge-test-only').trim(),'Disposable test server.');
assert.match(read('eula.txt'),/^eula=true\s*$/m);
const original=read('server.properties');
assert.match(original,/^server-ip=127\.0\.0\.1\r?$/m);
assert.match(original,/^online-mode=true\r?$/m);
assert.ok(fs.lstatSync(file('server.properties')).isFile()&&fs.lstatSync(file('server.properties')).nlink===1);
const checkFiles=['server.properties','config/soil-permissions.properties'];
const saved=checkFiles.map(n=>{
    const s=fs.lstatSync(file(n),{throwIfNoEntry:false});
    if (!s) return null;
    assert(s.isFile()&&s.nlink===1);
    return fs.readFileSync(file(n));
});
const world='soil-load-'+label,report=file('test-results/'+world);
assert.ok(!fs.existsSync(file(world))&&!fs.existsSync(report),'choose another run name');
const forge=mode==='forgeperms',handler=forge?'luckperms:permission_handler':'soilplugins:bridge';
const inventory=()=>Object.fromEntries(['mods','plugins','plugins/PlaceholderAPI/expansions','soil-libs'].flatMap(dir=>
    fs.readdirSync(file(dir)).filter(n=>n.endsWith('.jar')).sort().map(n=>[dir+'/'+n,hash(fs.readFileSync(file(dir+'/'+n)))])));
const sha256=inventory(),reference=JSON.parse(fs.readFileSync(new URL('../test-results.json',import.meta.url),'utf8')).sha256;
for (const name of ['mods/test-soilcheck.jar','plugins/test-interop.jar','mods/regionforge-1.20.1-0.5.6.jar',
    'soil-libs/soil-runtime-1.20.1-0.1.1.jar','mods/soil-plugins-1.20.1-0.1.1.jar']) {
    assert.ok(sha256[name]);assert.equal(sha256[name],reference[path.basename(name)]);
}
for (const name of ['mods/soilwhere-mod.jar','plugins/soilwhere-plugin.jar']) {
    const local=hash(fs.readFileSync(new URL('../build/'+path.basename(name),import.meta.url)));
    assert.equal(sha256[name],local);
    if (reference[path.basename(name)]) assert.equal(local,reference[path.basename(name)]);
}
const packages=JSON.parse(fs.readFileSync(new URL('plugins.json',import.meta.url),'utf8'));
const permissionJar=forge?'mods/LuckPerms-Forge-5.4.102.jar':'plugins/LuckPerms-Bukkit-5.5.103.jar';
assert.equal(Object.keys(sha256).filter(k=>/\/LuckPerms-/.test(k)).length,1);
assert.equal(sha256[permissionJar],packages.find(p=>p.name===path.basename(permissionJar)).sha256);
const playerPrefix='sp'+hash(label).slice(0,6);
if (fs.existsSync(file('ops.json'))) assert.deepEqual(JSON.parse(read('ops.json')),[],'test players must not have OP');
const port=await new Promise((ok,fail)=>{
    const s=net.createServer();
    s.once('error',fail);
    s.listen(0,'127.0.0.1',()=>{const p=s.address().port;s.close(()=>ok(p))});
});
const template=fs.readFileSync(new URL('../../test/integration/server.properties',import.meta.url),'utf8');
const props=template.replace('level-name=world','level-name='+world).replace('server-port=0','server-port='+port)
    .replace('online-mode=true','online-mode=false').replace('enforce-secure-profile=true','enforce-secure-profile=false')
    .replace('max-players=4','max-players='+count).replace('spawn-animals=true','spawn-animals=false');
for (const k of ['server-ip=127.0.0.1','server-port='+port,'online-mode=false','level-name='+world,'max-players='+count,
    'view-distance=4','simulation-distance=4','enable-query=false','enable-rcon=false'])
    assert.ok(props.replaceAll('\r','').split('\n').includes(k));
fs.mkdirSync(report,{recursive:true});
const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'):'java';
const logs=fs.openSync(path.join(report,'server.log'),'wx');
let output='',stopped=false,exitCode,child,exit,seq=0;
const events=[],errors=[],sessions=[],current=[],health=[],commands=[],phases=[];
let drained=false,emptyAfterQuit=false,locationReplies=0,locationDenials=0;
function plain(value) {
    if (typeof value==='string') return value;
    if (Array.isArray(value)) return value.map(plain).join('');
    return value?(value.text||value.translate||'')+plain(value.with)+plain(value.extra):'';
}
async function until(fn,what,timeout=30000) {
    const end=Date.now()+timeout;
    while (!fn()) {
        if (errors.length||stopped||Date.now()>end) throw Error(what+' '+errors.join(', ').slice(-180));
        await delay(20);
    }
}
function say(cmd) { assert.ok(!stopped);child.stdin.write(cmd+'\n'); }
async function barrier(...actions) {
    const mark='SOIL_SYNC_'+(++seq)+'_END',from=output.length;
    for (const cmd of actions) say(cmd);
    say('say '+mark);
    await until(()=>output.indexOf('[Server] '+mark,from)!==-1,'server barrier '+seq);
    return output.slice(from);
}
// Separate diagnostic pass. Consecutive cumulative counters locate long
// intervals without adding another mod or attributing them to a subsystem.
async function checkpoint(stage) {
    const text=await barrier('regionforge health');
    const rows=parseHealth(text);
    const {samples,intervalOver100,intervalMax}=rows[1];
    assert.ok(samples<1200,'Cumulative window rolled, cannot attribute stall counts');
    const before=phases.at(-1)?.rows[1];
    assert.ok(samples>(before?.samples??0));
    const newStalls=intervalOver100-(before?.intervalOver100??0);
    assert.ok(newStalls>=0);
    phases.push({stage,rows});
    console.log(stage,samples,'recorded ticks, new intervals >100ms',newStalls,'max so far',intervalMax);
}
function make(i) {
    const name=playerPrefix+String(i).padStart(2,'0');
    const state={name,i,messages:[],moves:0,chunks:0,keepalives:0,leaving:false,ended:false};
    const client=mc.createClient({host:'127.0.0.1',port,username:name,version:'1.20.1',auth:'offline',hideErrors:true,checkTimeoutInterval:65000});
    state.client=client;sessions.push(state);current[i]=state;
    client.on('error',e=>{if(!state.leaving)errors.push(name+' '+e.message)});
    client.on('end',reason=>{state.ended=true;if(!state.leaving)errors.push(name+' disconnected '+reason)});
    client.on('kick_disconnect',p=>{if (!state.leaving) errors.push(name+' kicked '+JSON.stringify(p.reason))});
    client.on('map_chunk',()=>state.chunks++);
    client.on('keep_alive',()=>state.keepalives++);
    client.on('system_chat',p=>{
        let text;
        try { text=plain(JSON.parse(p.content)); } catch { text=p.content; }
        if (!p.isActionBar) state.messages.push(text);
    });
    followTeleports(client,p=>{state.moves++;state.position=p});
    return state;
}
async function login(ids) {
    for (let start=0;start<ids.length;start+=6) {
        const incoming=ids.slice(start,start+6).map(make);
        await until(()=>incoming.every(s=>s.moves&&s.chunks&&s.messages.includes('WITNESS join '+s.name)&&
            s.messages.includes('WITNESS alias=true direct=true unresolved=false')),'join batch '+start,65000);
        if(diagnostic) await checkpoint((sessions.length>count?'rejoin-':'join-')+sessions.length);
    }
    events.push('entered '+ids.length);
}
async function logout(group) {
    const from=output.length;
    for (const s of group) {s.leaving=true;s.client.end('complete')}
    await until(()=>group.every(s=>s.ended&&output.indexOf('WITNESS quit '+s.name,from)!==-1),'logout '+group.length);
    events.push('quit '+group.length);
}
// Pace the entire wave within vanilla's shared chat and command limit.
let nextBatch=0;
async function pace() {
    const now=Date.now(),slot=Math.max(now-4*1200,nextBatch);
    if(slot>now) await delay(slot-now);
    nextBatch=slot+1200;
}
async function wave(group,command,expect) {
    await pace();
    const old=group.map(s=>s.messages.length),start=performance.now();
    for (const s of group) s.client.chat('/'+command(s));
    try {
        await until(()=>group.every((s,i)=>s.messages.slice(old[i]).includes(expect(s))),'reply '+command(group[0]));
    } catch(e) {
        const i=group.findIndex((s,i)=>!s.messages.slice(old[i]).includes(expect(s)));
        if(i>=0) console.error('Client',group[i].i,'expected',expect(group[i]),'got',group[i].messages.slice(old[i]).slice(-4));
        throw e;
    }
    for (let i=0;i<group.length;i++) {
        const s=group[i],own=s.messages.slice(old[i]);
        assert.equal(own.filter(msg=>msg===expect(s)).length,1,'one reply per request');
        if (command(s)==='soilwhere') assert.deepEqual(own.filter(msg=>msg.startsWith('SoilWhere ')),[expect(s)]);
        assert.ok(!own.some(msg=>msg.startsWith('Hello '+playerPrefix)&&!msg.startsWith('Hello '+s.name+' ')));
    }
    commands.push({clients:group.length,command:command(group[0]).split(' ')[0],lastReplyMs:Math.round(performance.now()-start)});
}
const granted=forge?'WITNESS plugin=false,false,true forge=false,true,true limit=37':
    'WITNESS plugin=true,false,true forge=true,false,true limit=37';
const revoked='WITNESS plugin=false,true,false forge=false,true,false limit=37';
const alias=v=>'WITNESS mapped='+v+' direct='+v+' forge='+v;
const changes=new Set();
async function assign(group,deny,node='soilcheck.granted') {
    const from=output.length;
    for(const s of group) {
        if (deny) changes.add('lp user '+s.name+' permission unset '+node);
        say('lp user '+s.name+' permission '+(deny?'set '+node+' false':'unset '+node));
    }
    const needle=(deny?'Set '+node+' to false for ':'Unset '+node+' for ');
    await until(()=>group.every(s=>output.indexOf(needle+s.name+' ',from)!==-1),'permission batch '+deny);
    if (!deny) for(const s of group) changes.delete('lp user '+s.name+' permission unset '+node);
    events.push((deny?'deny ':'unset ')+group.length+' '+node);
}

async function spread(group) {
    // Four users per group, six possible areas separated by 320 blocks on the same flat world.
    const moves=group.map(s=>s.moves),targets=group.map(s=>{
        const area=Math.floor(s.i/4);
        return [320*(area%3)+2*(s.i%2)+0.5,-60,320*Math.floor(area/3)+2*(Math.floor(s.i/2)%2)+0.5];
    });
    for (let i=0;i<group.length;i++) group[i].requestPosition=targets[i].map(Math.floor).join(' ');
    await barrier(...group.map((s,i)=>'tp '+s.name+' '+targets[i].join(' ')));
    await until(()=>group.every((s,i)=>s.moves>moves[i]&&Math.abs(s.position.x-targets[i][0])<0.01&&
        Math.abs(s.position.z-targets[i][2])<0.01),'independent areas');
    await delay(900);
}
async function where(restricted=false) {
    await wave(current,()=> 'soilwhere',s=>restricted && s.i%2===0?'SoilWhere denied':
        'SoilWhere minecraft:overworld '+s.requestPosition);
}
async function tick() {
    const text=await barrier('time query gametime');
    const value=Number(text.match(/The time is (\d+)/)?.[1]);
    assert(Number.isSafeInteger(value));
    return value;
}
async function asyncWave(value) {
    await pace();
    const start=output.length;
    for(const state of current) state.client.chat('soil-chat-permission');
    await until(()=>(output.slice(start).match(/WITNESS permission worker-to-owner grant=(?:true|false)/g)||[]).length>=count,
        'all permission futures');
    const seen=[...output.slice(start).matchAll(/WITNESS permission worker-to-owner grant=(true|false)/g)];
    assert.equal(seen.length,count);
    assert.equal(seen.filter(m=>m[1]==='true').length,value);
    events.push('async '+value+'/'+count);
}
async function run() {
    fs.mkdirSync(file(world));
    fs.mkdirSync(file(world+'/serverconfig'));
    fs.writeFileSync(file(world+'/serverconfig/forge-server.toml'),'[server]\npermissionHandler = "'+handler+'"\n',{flag:'wx'});
    fs.writeFileSync(file('server.properties'),props);
    fs.writeFileSync(file('config/soil-permissions.properties'),'soil.mapped=soilcheck.granted\nsoil.missing=soilcheck.unknown\n');
    child=spawn(java,['-XX:ActiveProcessorCount=6','-Xms512m','-Xmx2800m','-Dfile.encoding=UTF-8','-Duser.language=en',
        '-Dforge.disableUpdateChecker=true','@libraries/net/minecraftforge/forge/1.20.1-47.4.32/'+
        (process.platform==='win32'?'win_args.txt':'unix_args.txt'),'nogui'],{cwd:base,windowsHide:true,stdio:['pipe','pipe','pipe']});
    exit=new Promise(resolve=>child.once('close',code=>{exitCode=code;stopped=true;resolve()}));
    child.on('error',e=>errors.push('start '+e.message));
    child.stdin.on('error',e=>errors.push('stdin '+e.message));
    for (const stream of [child.stdout,child.stderr]) {
        stream.setEncoding('utf8');
        stream.on('data',s=>{output+=s;fs.writeSync(logs,s)});
    }
    await until(()=>output.includes('WITNESS mod-to-plugin plugin:ready primary=true')&&
        output.includes('Active Forge permission handler '+handler)&&
        output.includes('Soil plugins 0.1.1 | enabled='+(forge?8:9)+' failed=0')&&output.includes('SoilWhere 1.0.0'),
        'Forge and plugins ready',160000);
    await barrier('gamerule doMobSpawning false','gamerule doWeatherCycle false');
    if(diagnostic) { await delay(1200);await checkpoint('ready'); }
    await login(Array.from({length:count},(_,i)=>i));
    await spread(current);
    if(diagnostic) await checkpoint('spread');
    const even=current.filter(s=>s.i%2===0);
    const hello=tag=>wave(current,s=>'soilhello '+tag+s.i,s=>'Hello '+s.name+' '+tag+s.i+' online='+count);
    await hello('initial');
    await where();
    await wave(current,()=> 'soilinterop',()=>granted);
    await wave(even,()=> 'soilinterop revoke',()=>revoked);
    await wave(current,()=> 'soilinterop',s=>s.i%2?granted:revoked);
    events.push('attachment isolation');
    if(diagnostic) await checkpoint('first-commands');
    await assign(even,true);
    await assign(even,true,'soilwhere.position');
    await where(true);
    await wave(current,()=> 'soilinterop alias',s=>alias(s.i%2===1));
    await asyncWave(count/2);
    await delay(1200);
    await assign(even,false);
    await assign(even,false,'soilwhere.position');
    await where();
    await wave(current,()=> 'soilinterop alias',()=>alias(true));
    if(diagnostic) await checkpoint('permission-changes');
    await logout(even);
    await delay(900);
    if(diagnostic) await checkpoint('logout');
    await login(even.map(s=>s.i));
    await spread(current.filter(s=>s.i%2===0));
    await hello('again');
    await where();
    await wave(current,()=> 'soilinterop',()=>granted);
    await asyncWave(count);
    events.push('fresh sessions');
    if(diagnostic) await checkpoint('repeat-commands');
    let previous=await tick();
    const started=previous;
    for (let i=0;i<windows;i++) {
        const start=Date.now();
        await wave(current,()=> 'soilinterop alias',()=>alias(true));
        await asyncWave(count);
        await delay(1400);
        await wave(current,()=> 'soilinterop',()=>granted);
        await delay(1300);
        await where();
        await hello('cycle'+i+'x');
        let now=await tick();
        while(now-previous<105) {
            if (Date.now()-start>90000) throw Error('slow tick window');
            await delay(Math.max(75,Math.min(5000,(105-(now-previous))*50)));
            now=await tick();
        }
        const rows=parseHealth(await barrier('regionforge health'),100);
        health.push({elapsed:now-previous,rows});
        previous=now;
        console.log('Window',i+1,'TPS',rows[0].tps,'work p95',rows[0].workP95);
    }
    const status=await barrier('soilplugins channels','list');
    assert.match(status,/pending=0\/1024 deferred=0\/64 bytes=0\/4194304/);
    assert.ok(status.includes('mod:soilwhere/v1/position')&&status.includes('plugin:soilwhere/v1/current'));
    assert.ok(status.includes('There are '+count+' of a max of '+count+' players online'));
    drained=true;
    if (windows>=4) assert.ok(current.every(s=>s.keepalives>0),'all clients still receiving keepalives');
    assert.ok(current.every(s=>s.chunks>0&&!s.ended));
    await logout(current);
    const empty=await barrier('list','soilplugins channels','save-all flush');
    assert.ok(empty.includes('There are 0 of a max of '+count+' players online'));
    assert.match(empty,/pending=0\/1024 deferred=0\/64 bytes=0\/4194304/);
    assert.ok(empty.includes('Saved the game'));
    emptyAfterQuit=true;
    assert.equal(changes.size,0);
    // Check for late duplicates and cross-delivery even after a completed wave.
    for (const s of sessions) {
        const replies=s.messages.filter(msg=>msg.startsWith('SoilWhere '));
        const denied=s.i%2===0&&current[s.i]!==s;
        assert.equal(replies.length,s.i%2===1?windows+4:denied?3:windows+1);
        const rejections=replies.filter(msg=>msg==='SoilWhere denied').length;
        assert.equal(rejections,denied?1:0);
        locationReplies+=replies.length;
        locationDenials+=rejections;
        assert.ok(replies.every(msg=>msg==='SoilWhere denied'||msg==='SoilWhere minecraft:overworld '+s.requestPosition));
    }
    assert.equal(sessions.length,count+count/2);
    assert.equal(output.split('WITNESS pre-login '+playerPrefix).length-1,sessions.length);
    assert.equal(output.split('WITNESS login '+playerPrefix).length-1,sessions.length);
    assert.equal(output.split('WITNESS quit '+playerPrefix).length-1,sessions.length);
    assert.equal(output.split('WITNESS permission worker-to-owner grant=').length-1,count*(windows+2));
    events.push('all disconnected, queues empty');
    if(diagnostic) await checkpoint('quit-and-save');
    return previous-started;
}
let failure,ticks;
try { ticks=await run(); }
catch(e) { failure=e; }
finally {
    for(const s of current) if(s&&!s.leaving){s.leaving=true;s.client.end('cleanup')}
    if(child&&!stopped) {
        for(const command of changes) say(command);
        if(changes.size) await delay(1200);
        if(!stopped) say('stop');
        const timeout=setTimeout(()=>{errors.push('shutdown timeout');child.kill()},95000);
        await exit;
        clearTimeout(timeout);
    }
    fs.closeSync(logs);
    for(let i=0;i<checkFiles.length;i++) {
        const name=file(checkFiles[i]);
        if(saved[i]===null){ if(fs.existsSync(name))fs.unlinkSync(name); }
        else fs.writeFileSync(name,saved[i]);
    }
}
if(exitCode!==0||!output.includes('Soil plugin runtime closed')||!output.includes('All dimensions are saved'))
    errors.push('incomplete shutdown');
if(output.split(/\r?\n/).some(line=>/^SEVERE:|^Exception in thread|^Caused by:|\/ERROR\]|^java\..*(Error|Exception):/.test(line)))
    errors.push('unexpected server errors');
assert.deepEqual(inventory(),sha256);
if(fs.existsSync(file('ops.json'))) assert.deepEqual(JSON.parse(read('ops.json')),[]);
assert.equal(read('server.properties'),original);
for (let i=0;i<checkFiles.length;i++) assert.deepEqual(fs.existsSync(file(checkFiles[i]))?
    fs.readFileSync(file(checkFiles[i])):null,saved[i]);
const summary={mode,handler,count,sessions:sessions.length,windows,ticks,areas:Math.ceil(count/4),events,commands,health,
    locationReplies,locationDenials,drained,emptyAfterQuit,code:exitCode,errors,sha256,reason:failure?.message,
    ...(diagnostic?{phases}:{})};
fs.writeFileSync(path.join(report,'summary.json'),JSON.stringify(summary,null,2)+'\n',{flag:'wx'});
if(failure)throw failure;
assert.deepEqual(errors,[]);
console.log('PASS',mode,count,'simultaneous players,',sessions.length,'connections,',ticks,'elapsed ticks,',health.length*100,'sampled ticks');

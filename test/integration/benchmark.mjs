// Stock Forge versus RegionForge. Use separate, marked test installs; never production.
// Node >=20. Each sample follows a non-overlapping 105+ game tick interval.
import fs from 'node:fs';
import crypto from 'node:crypto';
import path from 'node:path';
import {spawn} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {setTimeout as delay} from 'node:timers/promises';
import assert from 'node:assert/strict';

const [dir,mode,profile='b1',windowsArg='5']=process.argv.slice(2);
if (!dir||!['baseline','auto','serial','safe','machines','worlds'].includes(mode)||!/^[a-z0-9-]+$/.test(profile))throw Error('Pass test directory, mode, profile and number of windows');
const windows=Number(windowsArg);
const height=process.argv.includes('--dense')?24:4;
const perGroup=12*12*height;
assert.ok(Number.isInteger(windows)&&windows>=1&&windows<=20);
const root=fs.realpathSync(dir),file=x=>path.join(root,x);
if(!fs.existsSync(file('.regionforge-test-only'))||!/^eula=true\s*$/mi.test(fs.readFileSync(file('eula.txt'),'utf8')))throw Error('Test directory with accepted EULA required');
const world='rf-bench-'+profile;
if(fs.existsSync(file(world)))throw Error('Use a fresh profile');
const mods=fs.readdirSync(file('mods')).filter(x=>x.endsWith('.jar'));
if(mode==='baseline')assert.equal(mods.length,0);
else assert.ok(mods.length===1&&mods[0].startsWith('regionforge-'));
const here=path.dirname(fileURLToPath(import.meta.url));
fs.writeFileSync(file('server.properties'),fs.readFileSync(path.join(here,'server.properties'),'utf8').replace('level-name=world','level-name='+world));
fs.mkdirSync(file('defaultconfigs'),{recursive:true});
fs.writeFileSync(file('defaultconfigs/forge-server.toml'),'[server]\nadvertiseDedicatedServerToLan=false\n');
const settings=file('config/regionforge.properties');
const prev=fs.existsSync(settings)?fs.readFileSync(settings):null;
if(['machines','worlds'].includes(mode)){
    fs.mkdirSync(file('config'),{recursive:true});
    fs.writeFileSync(settings,mode==='machines'?'parallel-dimensions=off\n':'machine-ticks=false\n');
}
const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'):'java';
const args='@libraries/net/minecraftforge/forge/1.20.1-47.4.32/'+(process.platform==='win32'?'win_args.txt':'unix_args.txt');
const outdir=file('test-results');
fs.mkdirSync(outdir,{recursive:true});
const tag='bench-'+mode+'-'+profile;
const result={mode,profile,mods,logicalProcessors:6,heapMiB:2304,windows,dimensions:3,groupsPerDimension:4,machinesPerGroup:perGroup,phases:[]};
result.sha256=Object.fromEntries(mods.map(m=>[m,crypto.createHash('sha256').update(fs.readFileSync(file('mods/'+m))).digest('hex')]));
const log=fs.createWriteStream(path.join(outdir,tag+'.log'));
const processHandle=spawn(java,['-Dfile.encoding=UTF-8','-Dterminal.jline=false','-Dterminal.ansi=false','-Dforge.disableUpdateChecker=true',
    '-XX:ActiveProcessorCount=6','-Xms768M','-Xmx2304M',args,'nogui'],{cwd:root,windowsHide:true,stdio:'pipe'});
let output='',ended=false,seq=0;
const done=new Promise(resolve=>{
    processHandle.once('exit',c=>{ended=true;resolve(c)});
    processHandle.once('error',e=>{ended=true;output+=e.message;resolve(-1)});
});
for(const stream of [processHandle.stdout,processHandle.stderr]){
    stream.setEncoding('utf8');
    stream.on('data',s=>{output+=s;log.write(s)});
}
async function waitFor(token,from=0,ms=60000){
    const end=Date.now()+ms;
    while(!output.includes(token,from)){
        if(ended||Date.now()>end)throw Error('Waiting for '+token+'\n'+output.slice(-2000));
        await delay(40);
    }
}
function send(line){log.write('>>> '+line+'\n');processHandle.stdin.write(line+'\n')}
async function batch(commands){
    const prev=output.length,token='RF_BENCH_'+(++seq)+'_OK';
    send([...commands,'say '+token].join('\n'));
    await waitFor('[Server] '+token,prev);
    return output.slice(prev);
}
const dims=['overworld','the_nether','the_end'];
const areas=dims.flatMap(dim=>[[-192,-192],[192,-192],[-192,192],[192,192]].map(([x,z])=>({dim,x,z})));
const command=(a,s)=>'execute in minecraft:'+a.dim+' run '+s;
const parseTime=s=>Number(s.match(/The time is (\d+)/)?.[1]);
async function now(){
    const t=parseTime(await batch(['time query gametime']));
    assert.ok(Number.isFinite(t),'Game time missing');
    return t;
}
async function advance(until){
    for(let i=0;i<150;i++){
        const t=await now();
        if(t>=until)return t;
        await delay(Math.max(75,Math.min(5000,(until-t)*50)));
    }
    throw Error('No world progress');
}
const persist=()=>fs.writeFileSync(path.join(outdir,tag+'.json'),JSON.stringify(result,null,2)+'\n');
async function phase(name,count,n){
    const data={name,count,samples:[]};
    result.phases.push(data);
    let t=await advance((await now())+(count?185:105));
    for(let i=0;i<n;i++){
        const next=await advance(t+105);
        const s=await batch(['forge tps',...(mode==='baseline'?[]:['regionforge status'])]);
        const match=s.match(/Overall: Mean tick time: ([\d.]+) ms. Mean TPS: ([\d.]+)/);
        assert.ok(match,s);
        const perDim=Object.fromEntries(Array.from(s.matchAll(/Dim minecraft:(\w+) .*?Mean tick time: ([\d.]+) ms/g),m=>[m[1],Number(m[2])]));
        const sample={tick:next,elapsed:next-t,ms:Number(match[1]),tps:Number(match[2]),perDim,
            machineTicks:Number(s.match(/machineTicks=(\d+)/)?.[1]??0),worldBatches:Number(s.match(/worldBatches=(\d+)/)?.[1]??0)};
        for(const name of ['cookSteps','cookWaits','cookFrames','cookInvalidations','cookRejected','clockPeak','clockErrors','joinedMachineTicks','errors'])
            sample[name]=Number(s.match(new RegExp('\\b'+name+'=(\\d+)'))?.[1]??0);
        assert.equal(sample.clockErrors+sample.errors,0);
        data.samples.push(sample);
        console.log(tag,name,i+1,JSON.stringify(sample));persist();
        t=next;
    }
    let sorted=data.samples.map(x=>x.ms).sort((a,b)=>a-b);
    data.medianMs=(sorted[Math.floor((n-1)/2)]+sorted[Math.floor(n/2)])/2;
    data.meanMs=sorted.reduce((a,b)=>a+b,0)/n;
    persist();
}
async function furnaces(areas){
    for(const a of areas){
        const s=await batch([command(a,'fill '+(a.x+2)+' 94 '+(a.z+2)+' '+(a.x+13)+' '+(93+height)+' '+(a.z+13)+
            ' minecraft:furnace{CookTimeTotal:200,Items:[{Slot:0b,id:"minecraft:iron_ore",Count:64b},{Slot:1b,id:"minecraft:coal",Count:64b}]}')]);
        assert.ok(s.includes('Successfully filled '+perGroup+' block'),'Furnace placement failed: '+s.slice(-500));
    }
}
try{
    await waitFor('Done (',0,120000);
    await batch(['gamerule doMobSpawning false','gamerule doDaylightCycle false','gamerule randomTickSpeed 0',
        'gamerule doFireTick false','gamerule doWeatherCycle false','gamerule doTileDrops false','forge mods',
        ...(mode==='serial'?['regionforge off']:mode==='safe'?['regionforge safe']:[]),
        ...areas.map(a=>command(a,'forceload add '+a.x+' '+a.z))]);
    let loaded=false;
    for(let i=0;i<120&&!loaded;i++){
        const s=await batch(areas.map((a,i)=>command(a,'execute if loaded '+a.x+' 94 '+a.z+' run say RF_READY_'+i+'_OK')));
        loaded=areas.every((a,i)=>s.includes('[Server] RF_READY_'+i+'_OK'));
        if(!loaded)await delay(500);
    }
    assert.ok(loaded,'Chunks did not reach ticking status');
    await phase('idle',0,Math.min(3,windows));
    await furnaces(areas.slice(0,4));
    await phase('overworld',perGroup*4,windows);
    await furnaces(areas.slice(4));
    await phase('balanced',perGroup*12,windows);
    const checks=await batch(areas.map((a,i)=>command(a,'execute if data block '+(a.x+2)+' 94 '+(a.z+2)+
        ' Items[{Slot:2b,id:"minecraft:iron_ingot"}] run say RF_SMELT_'+i+'_OK')));
    assert.ok(areas.every((a,i)=>checks.includes('[Server] RF_SMELT_'+i+'_OK')),'Idle or failed machine group');
    const last=result.phases.at(-1).samples.at(-1);
    if(mode==='auto')assert.ok(last.machineTicks>0&&last.worldBatches>0);
    if(mode==='serial'||mode==='safe')assert.equal(last.machineTicks,0);
    if(mode==='machines')assert.ok(last.machineTicks>0&&last.worldBatches===0);
    if(mode==='worlds')assert.ok(last.machineTicks===0&&last.worldBatches>0);
    await batch(['save-all flush']);
    send('stop');
    assert.equal(await Promise.race([done,delay(60000,null,{ref:false})]),0);
    assert.doesNotMatch(output,/Encountered an unexpected exception|Failed to start the minecraft server|Watchdog detected|ConcurrentModificationException|Exception ticking world|Mixin apply failed/);
    result.passed=true;persist();
    console.log('PASS',tag,result.phases.map(p=>[p.name,p.medianMs]));
} finally{
    if(!ended){
        send('stop');
        await Promise.race([done,delay(20000,null,{ref:false})]);
        if(!ended){processHandle.kill();await done;}
    }
    if(['machines','worlds'].includes(mode)){
        if(prev)fs.writeFileSync(settings,prev);else fs.unlinkSync(settings);
    }
    log.end();
}

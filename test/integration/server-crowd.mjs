// Run only against an isolated extraction of the public server ZIP.
// The operator supplies the marker and EULA consent. No plugin or probe required.
// Each trial uses a new world and a loopback-only ephemeral port.
import fs from 'node:fs';
import path from 'node:path';
import net from 'node:net';
import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import {createRequire} from 'node:module';
import {setTimeout as delay} from 'node:timers/promises';
import {createHash} from 'node:crypto';
import {followTeleports} from './teleport.mjs';
import {parseHealth} from './tick-health.mjs';
import {startFarm} from '../../plugin-bridge/test/farm.mjs';
const mc=createRequire(import.meta.url)('minecraft-protocol');
const [directory,label,mode='auto',route='cold',rawCount='40',rawWindows='12',extra]=process.argv.slice(2);
assert(directory&&label&&['cold','pace','warm'].includes(route)&&extra===undefined,
    'server-crowd.mjs <test-server> <new-label> [auto|off|safe] [cold|pace|warm] [players] [windows]');
const count=Number(rawCount),windows=Number(rawWindows);
assert(/^[a-z][a-z0-9-]{0,23}$/.test(label)&&['auto','off','safe'].includes(mode));
assert(Number.isInteger(count)&&count%4===0&&count>=4&&count<=40);
assert(Number.isInteger(windows)&&windows>=4&&windows<=20);
const root=fs.realpathSync(directory),file=name=>path.join(root,name);
const read=n=>{const f=file(n);assert.equal(fs.realpathSync(f),f);assert.equal(fs.lstatSync(f).nlink,1);return fs.readFileSync(f,'utf8')};
assert.equal(read('.regionforge-test-only').trim(),'Disposable test server.');
const agreement=read('eula.txt'),orig=read('server.properties');
assert(/^eula=true\s*$/m.test(agreement),'The isolated test installation needs EULA consent');
for(const key of ['online-mode=true','enable-rcon=false','server-ip=127.0.0.1','server-port=25565'])
    assert(orig.split(/\r?\n/).includes(key));
const world='rf-crowd-'+label;
assert(!fs.existsSync(file(world)));
if(fs.existsSync(file('ops.json')))assert.deepEqual(JSON.parse(read('ops.json')),[]);
for(const dir of ['mods','soil-libs','plugins'])assert.equal(fs.realpathSync(file(dir)),file(dir));
assert.deepEqual(fs.readdirSync(file('plugins')),[]);
const mod='regionforge-1.20.1-0.5.7.jar';
assert.deepEqual(fs.readdirSync(file('mods')),[mod]);
const sha=x=>createHash('sha256').update(x).digest('hex');
const core=sha(fs.readFileSync(file('mods/'+mod)));
assert.equal(core,'994511f07eba7faf51edb3ee4687bb4936e33b1264178292ab0c33b08b49c65f');
const port=await new Promise((ok,no)=>{
 const s=net.createServer();s.once('error',no);
 s.listen(0,'127.0.0.1',()=>{const n=s.address().port;s.close(()=>ok(n))});
});
const props=fs.readFileSync(new URL('server.properties',import.meta.url),'utf8').replace('server-port=0','server-port='+port)
 .replace('online-mode=true','online-mode=false').replace('enforce-secure-profile=true','enforce-secure-profile=false')
 .replace('max-players=4','max-players='+count).replace('level-name=world','level-name='+world);
for(const key of ['server-ip=127.0.0.1','online-mode=false','enable-rcon=false','enable-query=false','level-name='+world,
 'server-port='+port,'max-players='+count,'view-distance=4','simulation-distance=4'])assert(props.split(/\r?\n/).includes(key));
const output=file('test-results');
fs.mkdirSync(output,{recursive:true});
assert.equal(fs.realpathSync(output),output);
const receipt=path.join(output,world+'.json');
assert(!fs.existsSync(receipt),'Use a new label');
const log=fs.openSync(path.join(output,world+'.log'),'wx'),bots=[],errors=[],rows=[],phases=[],loginMs=[];
let data='',seq=0,ended=false,child,done,saved=false,closed=false,exitCode=-1,stopMs,stats,failed;
const startAt=Date.now();
for(const signal of ['SIGINT','SIGTERM'])process.once(signal,()=>errors.push(signal));
function send(cmd){assert(!ended);child.stdin.write(cmd+'\n')}
async function until(fn,msg,ms=80000){
 const deadline=Date.now()+ms;
 while(!fn()){if(ended||errors.length||Date.now()>deadline)throw Error(msg+' '+errors.slice(0,2).join(' '));await delay(35)}
}
async function barrier(...lines){
 const from=data.length,suffix='SOIL_SYNC_'+(++seq)+'_END';
 for(const line of lines)send(line);
 send('say '+suffix);
 await until(()=>data.indexOf('[Server] '+suffix,from)>=0,'console barrier '+seq);
 return data.slice(from);
}
async function ticks(){
 const now=Number((await barrier('time query gametime')).match(/The time is (\d+)/)?.[1]);
 assert(Number.isSafeInteger(now));return now;
}
const numberFields=s=>Object.fromEntries([...s.matchAll(/\b(\w+)=(-?[0-9.]+)(?=[\s,]|$)/g)].map(m=>[m[1],Number(m[2])]));
async function sample(stage,minimum=1){
 const raw=await barrier('regionforge health','regionforge cpu','regionforge status','list');
 const tick=parseHealth(raw,minimum);
 const cpu=numberFields(raw.match(/cpu targetSeconds=5 [^\r\n]*/)?.[0]||'');
 const m=numberFields(raw),players=Number(raw.match(/There are (\d+) of a max of/)?.[1]);
 assert.equal(players,stage==='boot'?0:count);
 assert(raw.includes('RegionForge enabled='+(mode!=='off')),'server rejected mode '+mode);
 const note={stage,elapsed:Date.now()-startAt,players,tick,cpu};
 for(const k of ['regionPeak','entityPeak','hopperPeak','entityTicks','hopperTicks','hopperTransfers','errors','workers'])if(k in m)note[k]=m[k];
 assert.equal(note.errors,0);
 console.log(stage,'players',players,'TPS',tick[0].tps,'p95',tick[0].workP95,'ms, >100ms',tick[0].intervalOver100,'CPU',cpu.jvmCores,cpu.regionCores,'peak',m.entityPeak,m.hopperPeak);
 return note;
}
function join(i){
 const state={name:'Sc'+sha(label).slice(0,7)+String(i).padStart(2,'0'),i,chunks:0,moves:0,keep:0,closed:false};
 const client=mc.createClient({host:'127.0.0.1',port,version:'1.20.1',username:state.name,auth:'offline',hideErrors:true,checkTimeoutInterval:70000});
 state.client=client;bots.push(state);
 client.on('map_chunk',()=>state.chunks++);
 client.on('keep_alive',()=>state.keep++);
 client.on('end',()=>{state.closed=true;if(!closed)errors.push('lost client '+i)});
 client.on('error',e=>{if(!closed)errors.push('client '+i+' '+e.message.slice(0,80))});
 client.on('kick_disconnect',()=>{if(!closed)errors.push('kicked '+i)});
 followTeleports(client,p=>{state.moves++;state.pos=p},{echo:false});
 return state;
}
async function run(){
 assert.equal(read('server.properties'),orig);
 fs.writeFileSync(file('server.properties'),props);
 const windowsHost=process.platform==='win32';
 child=spawn(windowsHost?'cmd.exe':'sh',windowsHost?['/d','/c','start.bat']:['start.sh'],{
  cwd:root,windowsHide:true,stdio:'pipe',env:{...process.env,LC_ALL:'C.UTF-8',REGIONFORGE_NOPAUSE:'1'}
 });
 child.stdin.on('error',()=>{});
 done=new Promise(r=>{child.once('close',c=>{exitCode=c;ended=true;r()});child.once('error',()=>{ended=true;r()})});
 for(const stream of [child.stdout,child.stderr]){
  stream.setEncoding('utf8');stream.on('data',chunk=>{data+=chunk;fs.writeSync(log,chunk)});
 }
 await until(()=>data.includes('Done (')&&data.includes('For help'),'start',240000);
 assert(data.includes('Bridge inactive.')&&!data.includes('Soil plugins 0.1.3 |'));
 await barrier('gamerule doMobSpawning false','gamerule doWeatherCycle false','weather clear','time set day','regionforge '+mode);
 await delay(1900);
 phases.push(await sample('boot'));
 for(let base=0;base<count;base+=4){
  const t=Date.now(),group=Array.from({length:4},(_,i)=>join(i+base));
  await until(()=>group.every(s=>s.moves>0&&s.chunks>0),'login batch '+base);
  loginMs.push(Date.now()-t);
 }
 phases.push(await sample('login'));
 const targets=bots.map(({i})=>[320*(Math.floor(i/4)%3)+2*(i%2)+0.5,-60,320*Math.floor(i/12)+2*(Math.floor(i/2)%2)+0.5]);
 // Only the new flat test world gets temporary chunk tickets.
 const travel=route;
 const destinations=targets.filter((_,i)=>i%4===0).map(([x,y,z])=>[Math.floor(x),Math.floor(z)]);
 const verifyLoaded=destinations.map(([x,z],i)=>'execute if loaded '+x+' -60 '+z+' run say SOIL_READY_'+i+'_OK');
 const timeline=[];
 const capture=async tag=>{
  const line=await barrier('regionforge health','time query gametime');
  const metrics=parseHealth(line),game=Number(line.match(/The time is (\d+)/)?.[1]);
  timeline.push({tag,game,ms:Date.now()-startAt,interval:metrics[0].intervalMax,work:metrics[0].workMax,stalls:metrics[1].intervalOver100});
 };
 await capture('start');
 if(travel==='warm'){
  for(const [x,z] of destinations){
   await barrier('forceload add '+x+' '+z);
   await delay(100);
  }
  const deadline=Date.now()+100000;
  for(;;){
   const obs=await barrier(...verifyLoaded);
   if(destinations.every((_,i)=>obs.includes('[Server] SOIL_READY_'+i+'_OK')))break;
   assert(Date.now()<deadline,'destination readiness');await delay(250);
  }
  await delay(5700);
  await capture('prefetched');
 }
 // Each client must acknowledge a new absolute target. Wait for a server
 // tick barrier before echoing coordinates so travel under load stays valid.
 const old=bots.map(b=>b.moves);
 const beforeSpread=Date.now();
 for(let base=0;base<count;base+=travel==='pace'?4:count){
  const wave=bots.slice(base,base+(travel==='pace'?4:count));
  await barrier(...wave.map(s=>'tp '+s.name+' '+targets[s.i].join(' ')));
  if(travel==='pace'){
   await until(()=>wave.every(s=>s.moves>old[s.i]&&Math.abs(s.pos.x-targets[s.i][0])<.01&&Math.abs(s.pos.z-targets[s.i][2])<.01),'paced arrival');
   await capture('wave-'+base);
  }
 }
 await until(()=>bots.every((s,i)=>s.moves>old[i]&&Math.abs(s.pos.x-targets[i][0])<.01&&Math.abs(s.pos.z-targets[i][2])<.01),'spread');
 const spreadMs=Date.now()-beforeSpread;
 await capture('arrived');
 if(travel==='warm')await barrier(...destinations.map(([x,z])=>'forceload remove '+x+' '+z));
 console.log('TRAVEL',travel,spreadMs,'ms',timeline.at(-1).stalls-timeline[0].stalls,'new stalls','peak',timeline.at(-1).interval);
 const t0=await ticks();
 const nextTickDeadline=Date.now()+60000;
 while((await ticks())<t0+3){
  assert(Date.now()<nextTickDeadline,'tick stalled after teleport');
  await delay(140);
 }
 for(const s of bots){
  const {x,y,z,flags}=s.pos;assert(!(flags&7));s.client.write('position',{x,y,z,onGround:true});
 }
 await delay(1400);
 phases.push(await sample('spread'));
 const finish=await startFarm(count,barrier);
 await delay(6200);
 phases.push(await sample('farm',100));
 const start=bots.map(s=>({x:s.pos.x,y:s.pos.y,z:s.pos.z,moves:s.moves}));
 let previous=await ticks(),positions=0;
 for(let round=0;round<windows;round++){
  for(let k=1;k<=40;k++){
   await delay(100);
   for(const s of bots){
    const {x,y,z}=start[s.i],nx=x-.4*(round%2?40-k:k);
    s.client.write('position',{x:nx,y,z,onGround:true});s.target=[nx,y,z];
   }
  }
  await delay(290);
  // Check the actual server position instead of counting packets sent.
  const checked=await barrier(...bots.map(s=>'execute positioned '+s.target.join(' ')+' if entity @a[name='+s.name+',distance=..0.2] run say RF_MOVED_'+s.i+'_OK'));
  for(const s of bots){
   assert(checked.includes('[Server] RF_MOVED_'+s.i+'_OK'),'movement '+s.i);
   assert.equal(s.moves,start[s.i].moves,'unexpected teleport correction');
   positions++;
  }
  let now=await ticks();
  const deadline=Date.now()+70000;
  while(now-previous<105){assert(Date.now()<deadline);await delay(Math.min(1200,Math.max(90,(105+previous-now)*50)));now=await ticks()}
  const mark=await sample('walk-'+(round+1),100);mark.elapsedTicks=now-previous;rows.push(mark);previous=now;
 }
 assert(bots.every(b=>b.keep>0&&!b.closed&&b.chunks>0));
 const farm=await finish();
 assert.equal(farm.itemsBefore,farm.itemsAfter);
 stats={travel,timeline,spreadMs,positions,steps:positions*40,keepMin:Math.min(...bots.map(b=>b.keep)),chunksMin:Math.min(...bots.map(b=>b.chunks)),farm};
 closed=true;
 for(const b of bots)b.client.end('done');
 await until(()=>bots.every(s=>s.closed),'disconnect');
 await delay(1700);
 assert((await barrier('list')).includes('There are 0 of a max of'));
 // A synchronous disk flush is reported separately from the full-server windows.
 const flushAt=Date.now();
 const s=await barrier('save-all flush');
 stats.flushMs=Date.now()-flushAt;
 console.log('FLUSH',stats.flushMs);
 assert(s.includes('Saved the game'));
}
try{await run()}catch(e){failed=e.message;console.error('FAILED',failed)}
finally{
 closed=true;
 for(const b of bots)if(!b.closed)b.client.end('finish');
 const stop=Date.now();
 if(child&&!ended)send('stop');
 if(done)await done;
 stopMs=Date.now()-stop;
 fs.closeSync(log);
 fs.writeFileSync(file('server.properties'),orig);
 assert.equal(read('eula.txt'),agreement);assert.equal(read('server.properties'),orig);
 assert.deepEqual(fs.readdirSync(file('plugins')),[]);
}
saved=data.includes('All dimensions are saved');
const logErrors=data.split(/\r?\n/).filter(l=>/\/ERROR\]|^Exception in thread|^Caused by:|^java\..*(Error|Exception):/.test(l)).length;
const result={core,label,mode,route,count,windows,loginMs,phases,rows,stats,errors,failed,exitCode,stopMs,saved,logErrors};
fs.writeFileSync(receipt,JSON.stringify(result,null,2)+'\n',{flag:'wx'});
assert.equal(exitCode,0);assert(!failed&&saved&&logErrors===0&&!errors.length);assert.equal(rows.length,windows);
console.log('PASS',count,mode,windows,'stops',stopMs,'farm',stats.farm.areas,stats.farm.cows,stats.farm.itemsAfter);

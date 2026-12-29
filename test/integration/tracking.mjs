// Verify actual client visibility packets with an empty, mounted, and nested passenger graph.
import {followTeleports} from './teleport.mjs';
import fs from 'node:fs';
import {parseHealth} from './tick-health.mjs';
import crypto from 'node:crypto';
import path from 'node:path';
import net from 'node:net';
import {spawn} from 'node:child_process';
import {createRequire} from 'node:module';
import {setTimeout as delay} from 'node:timers/promises';
import assert from 'node:assert/strict';
const mc=createRequire(import.meta.url)('minecraft-protocol');
const [directory,tag,mode]=process.argv.slice(2);
assert.match(tag,/^[a-z0-9-]{2,32}$/);
assert.ok(['baseline','auto','guard','disabled'].includes(mode));
const root=fs.realpathSync(directory),file=x=>path.join(root,x);
assert.ok(fs.existsSync(file('.regionforge-test-only')));
assert.match(fs.readFileSync(file('eula.txt'),'utf8'),/^eula=true\s*$/mi);
const mods=fs.readdirSync(file('mods')).filter(f=>f.endsWith('.jar'));
if(mode==='baseline')assert.equal(mods.length,0);
else assert.ok(mods.some(x=>/^regionforge-1\.20\.1-0\.5\.8\.jar$/.test(x)));
const world='rf-tracking-'+tag;
assert.ok(!fs.existsSync(file(world)));
const host='127.0.0.1';
const port=await new Promise((ok,no)=>{
  const s=net.createServer();s.once('error',no);s.listen(0,host,()=>{const p=s.address().port;s.close(()=>ok(p))});
});
const original=fs.readFileSync(file('server.properties'));
const properties=fs.readFileSync(new URL('server.properties',import.meta.url),'utf8')
   .replace('server-port=0','server-port='+port).replace('level-name=world','level-name='+world)
   .replace('online-mode=true','online-mode=false').replace('enforce-secure-profile=true','enforce-secure-profile=false')
   .replace('view-distance=4','view-distance=10');
assert.match(properties,/^server-ip=127\.0\.0\.1$/m);
fs.mkdirSync(file('test-results'),{recursive:true});
const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'):'java';
const args='@libraries/net/minecraftforge/forge/1.20.1-47.4.32/'+(process.platform==='win32'?'win_args.txt':'unix_args.txt');
fs.writeFileSync(file('server.properties'),properties+'\ngamemode=creative\nallow-flight=true\n');
const server=spawn(java,['-Xms512m','-Xmx1920m','-XX:ActiveProcessorCount=5','-Dterminal.jline=false','-Dterminal.ansi=false',
   '-Dforge.disableUpdateChecker=true','-Dfile.encoding=UTF-8','-Duser.language=en','-Duser.country=US',args,'nogui'],{cwd:root,windowsHide:true,stdio:'pipe'});
let output='',ended=false,closing=false,seq=0,bot,error,code;
const done=new Promise(resolve=>{
   server.once('exit',n=>{ended=true;resolve(n)});
   server.once('error',e=>{error=e;ended=true;resolve(-1)});
});
for(const stream of [server.stdout,server.stderr]){
  stream.setEncoding('utf8');stream.on('data',s=>{output+=s});
}
async function until(predicate,why,ms=30000){
 const end=Date.now()+ms;
 while(!predicate()){
   if(error)throw error;
   if(ended||Date.now()>end)throw Error(why+' '+JSON.stringify([...visible.entries()])+'\n'+output.slice(-1100));
   await delay(30);
 }
}
async function batch(...commands){
   const before=output.length,token='RF_TRACK_'+(++seq)+'_END';
   server.stdin.write([...commands,'say '+token].join('\n')+'\n');
   await until(()=>output.includes('[Server] '+token,before),'console barrier');
   const text=output.slice(before);
   assert.doesNotMatch(text,/Unknown or incomplete|Incorrect argument|Exception executing command|unexpected error occurred/i);
   return text;
}
const visible=new Map(),byId=new Map(),observations=[];
let teleports=0, mutableId;
const received=new Map(), changes=[];
async function metadata(label,health,glowing) {
   received.clear();
   const player='@e[tag=mutable,limit=1]';
   const command='data merge entity '+player+' {Health:'+health+'f,Glowing:'+(glowing?'1b':'0b')+'}';
   const raw=await batch(command);
   assert.match(raw,/Modified entity data/);
   await until(()=>received.get(9)===health && received.has(0) && !!(received.get(0)&64)===glowing,'metadata '+label,5000);
   const observed=await batch('data get entity '+player+' Health');
   assert.ok(observed.includes('data: '+health+'f'),observed.slice(-320));
   changes.push({label,health,glowing});
}
const uid=id=>'00000000-0000-0000-0000-'+id.toString(16).padStart(12,'0');
const item=(name,id,passengers='')=>'{UUID:[I;0,0,0,'+id+'],NoGravity:1b,Age:-32768s,PickupDelay:32767s,Invulnerable:1b,Tags:["'+name+'"],Item:{id:"minecraft:stone",Count:1b}'+passengers+'}';
const top='{id:"minecraft:armor_stand",UUID:[I;0,0,0,104],NoGravity:1b,Invulnerable:1b,Tags:["top"]}';
const middle=item('middle',103,',Passengers:['+top+']').replace('{UUID:', '{id:"minecraft:item",UUID:');
async function move(x){
 const n=teleports;
 await batch('tp RFViewer '+x+' 172 0');
 await until(()=>teleports>n,'no teleport received');
 // Trigger the same player-movement path as ordinary client updates.
 bot.write('position_look',{x:x+.01,y:172,z:0,yaw:-90,pitch:0,onGround:true});
 await delay(300);
}
async function expect(label,...ids){
 const expected=ids.slice().sort().join(',');
 const actual=()=>[...visible.keys()].sort().join(',');
 await until(()=>actual()===expected,label+' expected '+expected,5000);
 await delay(100);assert.equal(actual(),expected,label);
 observations.push([label,expected]);
}
async function stats(){
 const raw=await batch('regionforge status','regionforge health');
 const indexed=raw.match(/entityDataIndex=(true|false) indexedEntries=([0-9]+)/);
 assert.ok(indexed,'missing data index status');
 const active=raw.match(/fastTracking=(true|false)/)?.[1];
 const data={dataIndex:indexed[1]==='true',entries:Number(indexed[2]),active:active==='true',empty:Number(raw.match(/trackingEmpty=(\d+)/)?.[1]),mounted:Number(raw.match(/trackingMounted=(\d+)/)?.[1])};
 for(const name of ['Builds','Visits','Skips']){
    data[name.toLowerCase()]=Number(raw.match(new RegExp('tracking'+name+'=([0-9]+)'))?.[1]);
 }
 assert.ok(active&&Object.values(data).every(n=>typeof n==='boolean'||Number.isFinite(n)));data.health=parseHealth(raw);return data;
}
let initial,final;
try{
 await until(()=>output.includes('Done ('),'starting server',140000);
 await batch('gamerule doMobSpawning false','gamerule doDaylightCycle false','forceload add -112 -16 144 16');
 for(let k=0;k<100;k++){
    if((await batch('execute if loaded 113 172 0 run say TRACK_READY')).includes('[Server] TRACK_READY'))break;
    await delay(150);
 }
 await batch('fill -112 171 -4 40 171 4 minecraft:stone');
 bot=mc.createClient({host,port,version:'1.20.1',username:'RFViewer',auth:'offline',hideErrors:true});
 bot.on('error',e=>{if(!closing)error=e});
 bot.on('end',e=>{if(!closing)error=Error('client closed '+e)});
 followTeleports(bot,p=>{teleports++;});
 bot.on('entity_metadata',p=>{
    if(p.entityId===mutableId)for(const row of p.metadata)received.set(row.key,row.value);
 });
 bot.on('spawn_entity',p=>{
    if(p.objectUUID===uid(106))mutableId=p.entityId;
    for(const id of [101,102,103,104,105])if(p.objectUUID===uid(id)){
       visible.set(id,p.entityId);byId.set(p.entityId,id);
    }
 });
 bot.on('entity_destroy',p=>{for(const n of p.entityIds)if(byId.has(n)){visible.delete(byId.get(n));byId.delete(n)}});
 await until(()=>teleports>0,'login');
 await move(0);
 if(mode!=='baseline'){
   initial=await stats();
   const hint=mode==='disabled'?'disabled requires fast-tracking=false and entity-data-index=false':
     'Unexpected tracking policy for '+mode+' (check the fixture configuration and installed mods)';
   assert.equal(initial.active,mode==='auto',hint);
   assert.equal(initial.dataIndex,mode==='auto',hint);
 }
 await batch('summon minecraft:cow 5 172 3 {UUID:[I;0,0,0,106],NoAI:1b,NoGravity:1b,Tags:["mutable"]}');
 await until(()=>mutableId!==undefined,'cow spawn');
 await metadata('initial',7.5,true);
 await metadata('updated',6.5,false);
 await batch('forceload add -544 0 -480 15');
 for(let k=0;k<100;k++){
    if((await batch('execute if loaded -509 172 0 run say TRACK_DISTANT')).includes('[Server] TRACK_DISTANT'))break;
    await delay(150);
 }
 for(let k=0;k<4;k++){
    const created=await batch(...Array.from({length:20},(_,i)=>'summon minecraft:armor_stand '+(-535+i*2)+' 172 '+(k*2)+' {Marker:1b,Silent:1b,NoGravity:1b,Invulnerable:1b}'));
    assert.equal((created.match(/Summoned new/g)||[]).length,20);
 }
 const made=await batch('summon minecraft:item 112 172 0 '+item('empty',101),
     'summon minecraft:item 112 172 3 '+item('root',102,',Passengers:['+middle+']'));
 assert.equal((made.match(/Summoned new/g)||[]).length,2,made.slice(-600));
 // At 112 blocks an ordinary item is out of range (96). A nested armor stand extends the entire stack.
 await move(1);await expect('extended',102,103,104);
 await move(32);await expect('near',101,102,103,104);
 await move(0);await expect('far',102,103,104);
 await move(-96);await expect('outside view');
 await move(0);await expect('re-enter view',102,103,104);
 await batch('ride @e[tag=top,limit=1] dismount');
 await move(2);await expect('passenger removed',104);
 await move(30);await expect('approach',101,102,103,104);
 await batch('ride @e[tag=top,limit=1] mount @e[tag=middle,limit=1]');
 await move(0);await expect('remount',102,103,104);
 await batch('tp @e[tag=empty,limit=1] -512 172 0');
 await move(32);await expect('entity moved away',102,103,104);
 await batch('tp @e[tag=empty,limit=1] 16 172 0');
 await move(31);await expect('entity returned',101,102,103,104);
 await move(-96);await expect('old pairs removed');
 await batch('kill @e[tag=empty]','summon minecraft:item -72 172 0 '+item('newcomer',105));
 await move(-95);await expect('new tracker',105);
 await batch('kill @e[tag=newcomer]','summon minecraft:item 112 172 0 '+item('empty',101));
 await move(32);await expect('replacement tracker',101,102,103,104);
 await move(0);await expect('outside range again',102,103,104);
 if(mode!=='baseline'){
   final=await stats();
   assert.equal(final.dataIndex,mode==='auto');
   if(mode==='auto')assert.ok(final.entries>initial.entries);
   else assert.equal(final.entries,0);
   if(mode==='auto'){
     assert.ok(initial.active&&final.empty>initial.empty&&final.mounted>initial.mounted);
     assert.ok(final.builds>0&&final.visits>=8&&final.skips>=80,JSON.stringify(final));
     for(const option of ['safe','off','auto']){
       await batch('regionforge '+option);
       const a=await stats();
       assert.equal(a.dataIndex,option==='auto');
       await metadata(option+' on',4.5,true);
       await metadata(option+' off',2.5,false);
       await move(32);await expect(option+' near',101,102,103,104);
       await move(0);await expect(option+' far',102,103,104);
       const b=await stats();assert.equal(a.active,option==='auto');
       assert.equal(b.visits>a.visits,option==='auto');assert.equal(b.skips>a.skips,option==='auto');
       assert.equal(b.empty>a.empty,option==='auto');assert.equal(b.mounted>a.mounted,option==='auto');
     }
   }else assert.ok(!initial.active&&!final.active&&final.empty===0&&final.mounted===0&&final.visits===0&&final.builds===0&&final.skips===0);
 }
 assert.ok(!error);
 await batch('forceload remove all','save-all flush');
}finally{
 closing=true;
 if(bot)bot.end('tracking test done');
 if(!ended)server.stdin.write('stop\n');
 code=await Promise.race([done,delay(100000,-1,{ref:false})]);
 if(!ended){server.kill();await done}
 fs.writeFileSync(file('test-results/'+world+'.log'),output);
 fs.writeFileSync(file('server.properties'),original);
}
assert.equal((output.match(/moved too quickly|moved wrongly|was kicked for floating/g)||[]).length,0,'movement corrections');
assert.equal(code,0);assert.match(output,/All dimensions are saved/);
const sha256=Object.fromEntries(mods.map(jar=>[jar,crypto.createHash('sha256').update(fs.readFileSync(file('mods/'+jar))).digest('hex')]));
const result={sha256,mode,observations,changes,initial,final,passed:true};
fs.writeFileSync(file('test-results/'+world+'.json'),JSON.stringify(result,null,2)+'\n');
console.log('PASS',tag,mode,observations.length,'visibility checks',changes.length,'health/glow checks',final||'');

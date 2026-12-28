import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';

const [dir,profile,mode='guard']=process.argv.slice(2);
assert.ok(['probe','guard','disabled'].includes(mode));
const {session,save,results}=lab(dir,profile,mode,'entities');
assert.ok(results.mods.includes('regionforgeprobe.jar'));
const at=[[-380,-380],[388,388],[-380,388],[388,-380]];
const where=([x,z])=>x+' 90 '+z;
const target=id=>'@e[type=armor_stand,tag='+id+',limit=1]';
const summon=(id,i)=>'summon armor_stand '+where(at[i])+' {NoGravity:1b,Invulnerable:1b,Tags:["'+id+'"]}';
const add=(tag,id,n)=>'rfentity add '+target(tag)+' '+id+' '+n;
const result=(id,v='COMMITTED')=>'RF_ENTITY_RESULT_'+id+'_'+v+'_owner=true';
const status='regionforge status';
const allReady=at.map((p,i)=>'execute if loaded '+where(p)+' run say RF_E_LOADED_'+i);
const reload=['execute if entity @e[tag=ok_stall,tag=mover,x=-380,y=90,z=388,distance=..2] run say RF_RELOAD_MOVE',
  'execute if entity @e[tag=replacement,tag=ok_rebound,tag=!ok_obsolete] run say RF_RELOAD_ID',
  'execute in minecraft:the_nether if entity @e[tag=dimension,tag=ok_newworld,tag=!ok_oldworld] run say RF_RELOAD_DIM'];
const checked=s=>['MOVE','ID','DIM'].every(k=>s.includes('[Server] RF_RELOAD_'+k));
await session(async ({batch,until,wait,text})=>{
   const start=text().length;
   await batch([...at.map(([x,z])=>'forceload add '+x+' '+z),'execute in minecraft:the_nether run forceload add 388 388']);
   await until(allReady,s=>(s.match(/\[Server\] RF_E_LOADED_/g)||[]).length===4);
   await until('execute in minecraft:the_nether if loaded 388 90 388 run say RF_E_WARM',s=>s.includes('[Server] RF_E_WARM'));
   const initial=await batch([status,'regionforge compat']);
   if(mode!=='probe')assert.match(initial,/feature=entities blockedBy=regionforgeprobe/);
   const placed=await batch([summon('mover',0),summon('distant',1),summon('original',2),summon('dimension',3)]);
   assert.equal((placed.match(/Summoned new /g)||[]).length,4);
   if(mode==='disabled'){
     assert.match(initial,/entityClocks=false/);assert.match(initial,/playerClocks=true/);
     await batch([add('mover','disabled',5),add('distant','timerdisabled',4)]);
     for(const id of ['disabled','timerdisabled'])await wait(result(id,'STOPPED'),start,4000);
     const s=nums(await batch(status));
     assert.equal(s.entityJobs+s.entityJobCommits+s.entityJobErrors+s.entityJobMoves,0);
     return {independentOff:true,stopped:2};
   }
   assert.match(initial,/entityClocks=true/);
   if(mode==='guard')await batch('regionforge safe');
   await batch(add('mover','stall',18));
   await wait('RF_ENTITY_HELD',start,5000);
   let held;
   try{
      await batch([add('distant','far',8),add('distant','timerchain',4)]);
      await wait(result('nested'),start,4500);
      await wait(result('far'),start,4500);
      for(const [i,index]of [1,0,2].entries()){
         await batch('tp '+target('mover')+' '+where(at[index]));
         await until(status,s=>nums(s).entityJobMoves>=i+1,4000);
      }
      await batch('save-all flush');
      held=nums(await batch(status));
      assert.equal(held.entityJobs,1);
      assert.equal(held.entityJobCommits,3);
      assert.equal(held.entityJobMoves,3);
      assert.ok(!text().includes('RF_ENTITY_COMMIT_stall_',start));
   }finally{await batch('rfentity release')}
   await wait(result('stall'),start,5000);
   assert.ok(text().includes('RF_ENTITY_COMMIT_stall_18_-24_24',start));
   assert.ok(nums(await batch(status)).residentStale>=1);
   await batch([add('original','obsolete',120),'rfentity replace '+target('original')]);
   await wait('RF_ENTITY_REPLACED',start,5000);
   await wait(result('obsolete','STALE'),start,5000);
   await wait(result('retired','UNLOADED'),start,5000);
   await batch([add('replacement','rebound',6),add('mover','cancelled',240),'rfentity cancel cancelled']);
   await wait(result('cancelled','CANCELLED'),start,5000);
   await wait(result('rebound'),start,5000);
   await batch(['execute in minecraft:the_nether run fill 385 87 385 391 93 391 air',add('dimension','oldworld',180),
       'execute as '+target('dimension')+' in minecraft:the_nether run tp @s 388 90 388']);
   await wait(result('oldworld','STALE'),start,5000);
   await batch('execute in minecraft:the_nether run '+add('dimension','newworld',7));
   await wait(result('newworld'),start,5000);
   await batch([add('mover','badstep',8),add('mover','badcommit',3),add('mover','badclass',3)]);
   await wait(result('badstep','THREW'),start,5000);
   await wait(result('badcommit','THREW'),start,5000);
   await wait(result('badclass','THREW'),start,5000);
   await batch([add('mover','switch',300),'regionforge off',add('mover','whileoff',8),'regionforge auto']);
   for(const id of ['switch','whileoff'])await wait(result(id,'STOPPED'),start,5000);
   await batch('rfentity capacity '+target('mover'));
   await wait('RF_ENTITY_CAPACITY_512_CANCELLED_1_OVERLOADED',start,8000);
   await batch([add('mover','recovery',4),add('distant','unload',2400),'forceload remove 388 388']);
   await wait(result('recovery'),start,5000);
   await wait(result('unload','STALE'),start,40000);
   await until(reload,checked,6000);
   const final=nums(await batch(status));
   assert.equal(final.entityJobs,0);
   assert.equal(final.entityJobCommits,7);
   assert.equal(final.entityJobRejected,1);
   assert.equal(final.entityJobErrors,3);
   assert.equal(final.entityJobRetired,516);
   const log=text().slice(start);
   const outcomes=Object.fromEntries([...log.matchAll(/RF_ENTITY_RESULT_([a-z]+)_([A-Z]+)_owner=true/g)].map(m=>[m[1],m[2]]));
   const commits=[...log.matchAll(/RF_ENTITY_COMMIT_([a-z]+)_(\d+)_(-?\d+)_(-?\d+)/g)].map(m=>[m[1],...m.slice(2).map(Number)]);
   assert.equal(commits.length,7);
   assert.equal(new Set(commits.map(v=>v[0])).size,7);
   assert.equal(Object.keys(outcomes).length,17);
   assert.equal((log.match(/RF_ENTITY_RESULT_/g)||[]).length,17);
   assert.ok(!log.includes('_owner=false'));
   console.log('routing proof',JSON.stringify({outcomes,commits}));
   return {heldMoves:held.entityJobMoves,heldCommits:held.entityJobCommits,staleReturns:final.residentStale,
      outcomes,commits,rejected:final.entityJobRejected,retired:final.entityJobRetired,errors:final.entityJobErrors};
});
if(mode!=='disabled')await session(async ({until,batch})=>{
    await until(reload,checked,40000);
    const info=nums(await batch(status));
    assert.equal(info.entityJobs+info.entityJobCommits+info.entityJobErrors,0);
    return {reopened:true,replayed:0};
});
save();

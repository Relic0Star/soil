// Only the shadow mode runs detached timers. The original chickens remain authoritative.
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {lab,nums} from './lab.mjs';
import {openTestSave} from './anvil.mjs';
import {checkFixture} from './forge-matrix.mjs';
import {preflight} from './test-policy.mjs';

const [dir,tag,mode,...extra]=process.argv.slice(2);
assert.ok(dir && /^[a-z0-9-]{1,30}$/.test(tag??'') && ['baseline','auto','guard','shadow'].includes(mode) && !extra.length,
    'node test/integration/chicken-clock.mjs <clean|v2-main|v2-api> <fresh tag> baseline|auto|guard|shadow');
const root=fs.realpathSync(dir), guard=mode==='guard'||mode==='shadow', core='regionforge-1.20.1-0.5.9.jar', probe='regionforgeprobe.jar';
const jars=guard?[core,probe]:mode==='baseline'?[]:[core];
const hashes=Object.fromEntries(jars.map(j=>[j,createHash('sha256')
    .update(fs.readFileSync(new URL('../../build/'+j,import.meta.url))).digest('hex')]));
function check(){
    preflight(root);
    assert.deepEqual(checkFixture(root,guard?'v2-api':'v2-main',core,probe),hashes);
}
function file(name){
    const p=path.join(root,name),st=fs.lstatSync(p);
    assert.ok(st.isFile() && st.nlink===1 && fs.realpathSync(p)===p,name);
    return p;
}
file('.regionforge-test-only');
check();
const props=fs.readFileSync(file('server.properties')),eula=fs.readFileSync(file('eula.txt'));
assert.match(eula.toString(),/^eula=true\s*$/mi);
assert.ok(!fs.lstatSync(path.join(root,'test-results','rf-chicken-clock-'+tag+'-1.log'),{throwIfNoEntry:false}));

const pens=[[-384,-384],[384,-384],[-384,384],[384,384]];
const spot=(i,x=8.5,z=8.5)=>[pens[i][0]+x,79,pens[i][1]+z];
const age=60000,due=60,destination=spot(1);
// Keep a run of at least eight eligible adults even when the juvenile splits the reload order.
const birds=[...Array.from({length:12},(_,i)=>['adult'+i,spot(i%3,3.5+3*Math.floor(i/3),3.5),4000+i]),
    ['mover',spot(0),5000],['young',spot(3,3.5),2],['jockey',spot(3,12.5),2],
    ['removed',spot(3),due],['layer',spot(2),due]
].map(([name,pos,delay],i)=>({name,pos,delay,uuid:[0,0,0,i+1]}));
const summon=({name,pos,delay,uuid})=>'summon minecraft:chicken '+pos.join(' ')+
    ' {NoAI:1b,PersistenceRequired:1b,Tags:["rf_chicken","'+name+'"],UUID:[I;'+uuid.join(',')+'],Age:'+
    (name==='young'?-24000:age)+',IsChickenJockey:'+(name==='jockey'?1:0)+'b,EggLayTime:'+delay+'}';
const time='time query gametime';
const ticks=out=>[...out.matchAll(/The time is (\d+)/g)].map(m=>Number(m[1]));
const watched=['mover','young','jockey'];
async function sample(until){
    const commands=watched.flatMap(name=>['Age','EggLayTime'].map(key=>
        'data get entity @e[type=chicken,tag='+name+',limit=1] '+key));
    let values;
    const out=await until([time,...commands,time],s=>{
        const t=ticks(s);
        values=[...s.matchAll(/has the following entity data: (-?\d+)/g)].map(m=>Number(m[1]));
        return t.length===2 && t[0]===t[1] && values.length===6 && values[0]<age && values[2]>-24000 && values[4]<age;
    });
    const [moving,left,young,babyTimer,jockey,riderTimer]=values;
    assert.deepEqual([left,babyTimer,riderTimer],[5000-(age-moving),2,2]);
    return {tick:ticks(out)[0],moving,left,young,jockey};
}

async function compareClocks({batch,until,text,wait}){
    const start=text().length,ok=id=>'RF_ENTITY_RESULT_egg'+id+'_COMMITTED_owner=true';
    const add=(index,id)=>'rfentity add @e[type=chicken,tag=adult'+index+',limit=1] egg'+id+' 6';
    await batch('rfclock arm');
    try{
        await wait('RF_CLOCK_HELD',start,5000);
        const from=ticks(await batch([add(0,'held'),add(1,'free'),time]))[0];
        await wait(ok('free'),start,5000);
        const control=await until([time,'rfclock report'],s=>ticks(s)[0]-from>=16,5000);
        assert.match(control,/held=true wrongOwner=false outcomes=\{\}/);
        assert.ok(!text().includes('RF_EGG_eggheld_',start));
    }finally{await batch('rfclock release')}
    await wait(ok('held'),start,5000);
    await until('rfclock report',s=>s.includes('held=false wrongOwner=false outcomes={slow=COMMITTED}'),5000);
    const log=text().slice(start);
    assert.deepEqual(log.match(/RF_ENTITY_RESULT_egg\S+/g),[ok('free'),ok('held')]);
    const samples=[...log.matchAll(/RF_EGG_egg(\w+)_steps=(\d+) visits=(\d+)/g)]
        .map(([,cell,steps,visits])=>({cell,steps:+steps,visits:+visits}));
    assert.deepEqual(samples.map(s=>[s.cell,s.steps]),[['free',6],['held',6]]);
    assert.ok(samples[1].visits>samples[1].steps,'held clock unexpectedly tracked every entity visit');
    return samples;
}

async function exercise(context){
    const {n,batch,until}=context;
    if(!n)await batch(pens.map(([x,z])=>'forceload add '+x+' '+z));
    await until(pens.map(([x,z],i)=>'execute if loaded '+x+' 79 '+z+' run say RF_PEN_'+i),
        s=>pens.every((_,i)=>s.includes('[Server] RF_PEN_'+i)));
    if(!n){
        await batch(pens.map(([x,z])=>'fill '+[x,78,z,x+15,78,z+15].join(' ')+' stone'));
        const placed=await batch([...birds.slice(0,-1).map(summon),'kill @e[type=chicken,tag=removed]']);
        assert.equal((placed.match(/Summoned new /g)||[]).length,birds.length-1);
    }
    const first=await sample(until);
    const shadow=!n&&mode==='shadow'?await compareClocks(context):undefined;
    if(!n)assert.match(await batch(['tp @e[type=chicken,tag=mover] '+destination.join(' '),summon(birds.at(-1))]),/Summoned new /);
    const egg='execute positioned '+spot(2).join(' ')+' if entity @e[type=item,distance=..6,nbt={Item:{id:"minecraft:egg",Count:1b}}]'+
        ' unless entity @e[tag=removed] run say RF_ONE_EGG';
    await until([time,egg],s=>ticks(s)[0]-first.tick>=22 && s.includes('[Server] RF_ONE_EGG'));
    const last=await sample(until),dt=last.tick-first.tick;
    assert.deepEqual([first.moving-last.moving,first.left-last.left,last.young-first.young,first.jockey-last.jockey],
        [dt,dt,dt,dt]);
    if(mode==='baseline')return {first,last};
    const [head,...rows]=(await batch('regionforge compat report 1')).split(/\r?\n/).filter(s=>s.includes('{"type":"compat'))
        .map(s=>JSON.parse(s.slice(s.indexOf('{"type":"compat'))));
    assert.deepEqual([head.mode,head.profile,head.liveGuard,head.entries],['auto','strict',guard?'unreviewed-mods':'open',guard?1:0]);
    if(guard){
        const mod=rows.find(r=>r.type==='compat_mod');
        assert.deepEqual([mod.id,mod.legacyTrusted,mod.reviewed,mod.blocked.length],['regionforgeprobe',false,[],8]);
    }
    const stats=nums(await batch('regionforge status'));
    for(const key of ['errors','clockErrors','decodeErrors','modErrors'])assert.equal(stats[key],0,key);
    assert.ok(guard?stats.animalTicks===0:stats.animalTicks>0);
    return {first,last,liveGuard:head.liveGuard,animalTicks:stats.animalTicks,shadow};
}

function audit(world,previous){
    const chickens=[],eggs=[];
    for(const chunk of openTestSave(root,world).entityChunks())for(const e of chunk.Entities){
        if(e.id==='minecraft:chicken' && e.Tags?.includes('rf_chicken'))chickens.push(e);
        else if(e.id==='minecraft:item' && e.Item?.id==='minecraft:egg')eggs.push(e);
        else continue;
        assert.deepEqual(chunk.Position,[Math.floor(e.Pos[0]/16),Math.floor(e.Pos[2]/16)]);
    }
    assert.equal(chickens.length,birds.length-1);
    assert.equal(eggs.length,1);
    const [egg]=eggs;
    assert.deepEqual(egg.Item,{id:'minecraft:egg',Count:1});
    assert.ok(egg.UUID.length===4 && egg.UUID.every(Number.isInteger) && egg.Age>=0);
    assert.ok(Math.hypot(...egg.Pos.map((v,i)=>v-spot(2)[i]))<=6);
    const saved={};
    for(const {name,pos,delay,uuid} of birds){
        const matches=chickens.filter(e=>e.Tags.includes(name));
        assert.equal(matches.length,name==='removed'?0:1,name);
        if(name==='removed')continue;
        const [e]=matches;
        assert.deepEqual(e.UUID,uuid,name);
        assert.deepEqual(e.Pos,name==='mover'?destination:pos,name);
        assert.equal(e.IsChickenJockey,name==='jockey'?1:0,name);
        const elapsed=name==='young'?e.Age+24000:age-e.Age;
        assert.ok(elapsed>(previous?.saved[name].elapsed??0) && (name==='young'?e.Age<0:e.Age>0),name);
        if(name==='layer'){
            // The egg starts at age zero on the laying tick and ticks alongside its parent.
            assert.equal(elapsed-egg.Age,due);
        }else assert.equal(e.EggLayTime,['young','jockey'].includes(name)?delay:delay-elapsed,name);
        saved[name]={elapsed,left:e.EggLayTime};
    }
    const reset=saved.layer.left+egg.Age;
    assert.ok(reset>=6000 && reset<=11999);
    if(previous){
        assert.deepEqual(egg.UUID,previous.eggUUID);
        assert.equal(reset,previous.reset);
        assert.ok(egg.Age>previous.eggAge);
    }
    return {saved,eggUUID:egg.UUID,eggPos:egg.Pos,eggAge:egg.Age,eggs:egg.Item.Count,reset};
}

let fixture;
try{
    fixture=lab(root,tag,mode,'chicken-clock');
    const {session,results}=fixture;
    assert.deepEqual(results.sha256,hashes);
    for(let n=0;n<2;n++){
        await session(exercise);
        check();
        results.runs[n].audit=audit(results.world,results.runs[n-1]?.audit);
    }
}finally{
    fs.writeFileSync(file('server.properties'),props);
    assert.deepEqual(fs.readFileSync(file('server.properties')),props);
    assert.deepEqual(fs.readFileSync(file('eula.txt')),eula);
}
fixture.save();

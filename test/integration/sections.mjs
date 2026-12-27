// Test the real selector and its early-stop behavior at both sign boundaries.
import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';
const [dir,profile,mode='auto']=process.argv.slice(2);
assert.ok(['baseline','auto','disabled','guard'].includes(mode));
const {session,save}=lab(dir,profile,mode,'sections');
const points=[];
for(const x of [-4,4])for(const z of [4,-4])for(const y of [4,-4])
    points.push({x,y,z,id:points.length});
const ids=points.map(({id})=>id);
const mark=n=>'rf_box_'+n;
const selector=(range,limit='')=>'@e[type=armor_stand,tag=rf_boxes,x='+(-range)+',y='+(-range)+',z='+(-range)+',dx='+(2*range-1)+',dy='+(2*range-1)+',dz='+(2*range-1)+limit+']';
const unit=id=>'@e[type=armor_stand,tag='+mark(id)+',limit=1]';
const spawn=({x,y,z,id})=>'summon armor_stand '+[x,y,z].join(' ')+
    ' {Tags:["rf_boxes","'+mark(id)+'"],Invulnerable:1b,NoGravity:1b,Silent:1b}';
async function verify({n,batch,until,delay}){
    const results=[];
    const check=async (range,expected,limit='')=>{
        const reply=await batch('execute as '+selector(range,limit)+' run data get entity @s Tags');
        const found=Array.from(reply.matchAll(/rf_box_(\d+)/g),m=>Number(m[1]));
        assert.deepEqual(found,expected,'selector order or target count');
        results.push(found);
    };
    const status=async()=>mode==='baseline'?null:await batch('regionforge status');
    if(!n)await batch('forceload add -16 -16 63 15');
    await until(points.map(p=>'execute if loaded '+[p.x,p.y,p.z].join(' ')+' run say RF_BOX_OK_'+p.id),
      s=>(s.match(/\[Server\] RF_BOX_OK_/g)||[]).length===8);
    if(!n)await batch([...points].reverse().map(spawn));
    await delay(350);
    const modes=mode==='auto'?['auto','safe','off','auto']:[mode];
    const proof=[];
    for(const state of modes){
        if(mode==='auto')await batch('regionforge '+state);
        const before=await status();
        if(before)assert.ok(before.includes('smallSectionQueries='+(state==='auto')));
        await check(7,ids);
        await check(7,[0],',limit=1');
        await check(7,[0,1,2],',limit=3');
        await check(32,ids);
        await check(2,[]);
        const after=await status();
        if(after){
            const queries=nums(after).sectionQueries-nums(before).sectionQueries;
            if(state==='auto')assert.ok(queries>=4,'missing small-box lookups');
            else assert.equal(queries,0);
            proof.push([state,queries]);
        }
    }
    await batch('tp '+unit(2)+' 52 5 3');
    await check(7,ids.filter(i=>i!==2));
    await batch('tp '+unit(2)+' -4 4 -4');
    await check(7,ids);
    await batch('kill '+unit(6));
    await delay(350);
    await check(7,ids.filter(i=>i!==6));
    await batch(spawn(points[6]));
    await check(7,ids);
    return {points:ids.length,results,proof};
}
await session(verify);
await session(verify);
save();

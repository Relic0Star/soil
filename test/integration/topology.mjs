// Rebuild the set of occupied 8-chunk cells while a Forge listener is active.
// One travelling cow joins the two outer pens by occupying the middle cell.
// No changes to the mod, no force-serial command and no world restart between phases.
import {lab,nums} from './lab.mjs';
import assert from 'node:assert/strict';

const [dir,profile,mode]=process.argv.slice(2);
assert.equal(mode,'probe');
const {session,save,results}=lab(dir,profile,mode,'topology');
const pens=[-240,-112,16],size=16;
const key='@e[type=minecraft:cow,tag=rf_bridge,limit=1]';
const place=middle=>'tp '+key+' '+(pens[middle?1:0]+12.5)+' 79 44.5';
const load=pens.map((x,i)=>'execute if loaded '+x+' 78 32 run say RF_CONNECT_'+i+'_OK');
const check=r=>{
    assert.equal(r.animals,2*size+1);
    assert.equal(r.unique,r.animals);
    assert.ok(r.elapsed>=4);
    assert.equal(r.events,r.animals*r.elapsed);
    assert.equal(r.duplicates+r.gaps+r.wrongOwner+r.localCollisions,0);
};
async function run({n,batch,until,delay}){
    if(!n)await batch(pens.map(x=>'forceload add '+x+' 32'));
    await until(load,out=>(out.match(/RF_CONNECT_\d_OK/g)||[]).length===3);
    if(!n){
        const cmds=pens.map(x=>'fill '+x+' 78 32 '+(x+15)+' 84 47 minecraft:stone hollow');
        for(const x of [pens[0],pens[2]])for(let i=0;i<size;i++){
            cmds.push('summon cow '+(x+2.5+2.5*(i%4))+' 79 '+(34.5+2.5*Math.floor(i/4))+
                ' {Invulnerable:1b,PersistenceRequired:1b,Tags:["rf_live"]}');
        }
        cmds.push('summon cow -227.5 79 44.5 {Invulnerable:1b,PersistenceRequired:1b,Tags:["rf_live","rf_bridge"]}');
        assert.equal(((await batch(cmds)).match(/Summoned new /g)||[]).length,2*size+1);
    }
    await until(['rflive report'],s=>nums(s).animals===2*size+1);
    const phases=[];
    for(const middle of [false,true,false]){
        const start=nums(await batch([place(middle),'rflive start','regionforge status']));
        await delay(850);
        const out=await batch(['rflive stop','regionforge status']);
        const end=nums(out);
        check(end);
        assert.equal(end.errors+end.clockErrors,0);
        const groups=end.entityGroups-start.entityGroups, ticks=end.animalTicks-start.animalTicks;
        if(middle) {
            assert.match(out,/threads=\[Server thread\]/);
            assert.equal(end.overlap,1);
            assert.equal(groups+ticks,0);
        }else {
            assert.match(out,/threads=\[RegionForge-Region-\d+, RegionForge-Region-\d+/);
            assert.equal(end.overlap,2);
            assert.equal(groups,2*end.elapsed);
            assert.equal(ticks,end.events);
        }
        const record={middle,groups,workerTicks:ticks,elapsed:end.elapsed,events:end.events,overlap:end.overlap};
        phases.push(record);
        console.log('phase',JSON.stringify(record));
    }
    // A single uninterrupted listener spans every move, including both sides
    // of every split and merge. Verify each entity on every individual tick.
    await batch('rflive start');
    const switches=n?8:24;
    for(let i=0;i<switches;i++){
        await batch(place(i%2===0));
        await delay(125);
    }
    const result=await batch('rflive stop');
    const summary=nums(result);
    check(summary);
    assert.ok(summary.sectionMoves>=switches);
    assert.ok(result.includes('Server thread')&&result.includes('RegionForge-Region-'));
    assert.equal(summary.overlap,2);
    console.log('switches',switches,JSON.stringify(summary));
    return {phases,switches,continuous:summary};
}
await session(run);
await session(run);
save();

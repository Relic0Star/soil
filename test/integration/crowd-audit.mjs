// Compare the stopped world's persisted entities and inventories with the
// live console counts. Never open player profiles or write back to the world.
import assert from 'node:assert/strict';
import {openTestSave} from './anvil.mjs';

function itemTotal(block,expected){
    assert.equal(block.id,'minecraft:'+expected);
    const slots=new Set(),limit=expected==='hopper'?5:27;
    let sum=0;
    for(const {Slot,id,Count} of block.Items){
        assert.equal(id,'minecraft:iron_ingot');
        assert.ok(Number.isInteger(Slot)&&Slot>=0&&Slot<limit&&!slots.has(Slot),'invalid inventory slot');
        assert.ok(Number.isInteger(Count)&&Count>=1&&Count<=64);
        slots.add(Slot);
        sum+=Count;
    }
    return sum;
}
export function inspectCrowdSave(root,r){
    assert.match(r.label,/^[a-z][a-z0-9-]{0,23}$/);
    assert.equal(r.exitCode,0);
    assert.equal(r.saved,true);
    assert.equal(r.failed,undefined);
    assert.equal(r.logErrors,0);
    assert.deepEqual(r.errors,[]);
    const {count,windows,stats}=r,{farm,layout}=stats;
    assert.ok(Number.isInteger(count)&&count%4===0&&count>=4&&count<=60);
    assert.ok(['chests','barrels','soak'].includes(layout));
    assert.ok(Number.isInteger(windows)&&windows>=4&&windows<=(layout==='soak'?120:20));
    assert.equal(r.rows.length,windows);
    assert.equal(stats.positions,count*windows);
    assert.equal(stats.steps,stats.positions*40);
    const save=openTestSave(root,'rf-crowd-'+r.label);
    const areas=count/4,barrels=layout!=='chests',chains=barrels?8:4;
    const normal=r.terrain==='normal';
    if(normal){
        assert.ok(r.view===4||r.view===6);
        assert.equal(r.floor,300);
        assert.equal(layout,'soak');
        assert.equal(stats.travel,'prepare');
    } else {
        assert.ok(r.terrain===undefined||r.terrain==='flat');
        assert.ok(r.floor===undefined||r.floor===-60);
        assert.ok(r.view===undefined||r.view===4);
    }
    const floor=normal?300:-60;
    const bottom=barrels?floor+5:floor,capacity=layout==='soak'?1728:320;
    const container=barrels?'barrel':'chest';
    assert.equal(farm.areas,areas);
    assert.equal(farm.cows,areas*24);
    assert.equal(farm.hoppers,areas*chains);
    assert.equal(farm.transferred.length,farm.hoppers);
    assert.equal(farm.itemsBefore,capacity*farm.hoppers);
    const ids=new Set(),pens=Array(areas).fill(0);
    for(const chunk of save.entityChunks())for(const entity of chunk.Entities){
        assert.ok(entity.id!=='minecraft:item'||entity.Item?.id!=='minecraft:iron_ingot','loose iron');
        const tags=(entity.Tags??[]).filter(t=>t.startsWith('soil_cows_'));
        if(!tags.length)continue;
        assert.equal(tags.length,1);
        assert.match(tags[0],/^soil_cows_\d+$/);
        const index=Number(tags[0].slice(10));
        assert.ok(index>=0&&index<areas);
        assert.equal(entity.id,'minecraft:cow');
        assert.ok(entity.Health>0&&!entity.NoAI&&entity.PersistenceRequired);
        assert.equal(entity.UUID.length,4);
        const [x,y,z]=entity.Pos,dx=x-320*(index%3),dz=z-320*Math.floor(index/3);
        assert.ok(dx>=-7&&dx<7&&dz>=9&&dz<19&&y>=floor&&y<floor+3,'escaped cow');
        assert.deepEqual(chunk.Position,[Math.floor(x/16),Math.floor(z/16)]);
        const uuid=JSON.stringify(entity.UUID);
        assert.ok(!ids.has(uuid),'duplicate cow');
        ids.add(uuid);
        pens[index]++;
    }
    assert.deepEqual(pens,Array(areas).fill(24));
    const blocks=new Map();
    function inventory(x,y,z,type){
        const cx=Math.floor(x/16),cz=Math.floor(z/16),key=cx+','+cz;
        if(!blocks.has(key)){
            const chunk=save.read('','region',cx,cz);
            assert.ok(chunk&&chunk.xPos===cx&&chunk.zPos===cz,'missing or misplaced chunk');
            blocks.set(key,chunk.block_entities);
        }
        const matches=blocks.get(key).filter(b=>b.x===x&&b.y===y&&b.z===z);
        assert.equal(matches.length,1,'missing or duplicate inventory');
        return itemTotal(matches[0],type);
    }
    let items=0;
    for(let i=0;i<areas;i++)for(let k=0;k<chains;k++){
        const x=320*(i%3)+3*(barrels?k-4:k),z=320*Math.floor(i/3)+5;
        const out=inventory(x,bottom,z,container);
        const middle=inventory(x,bottom+1,z,'hopper');
        const source=inventory(x,bottom+2,z,container);
        assert.ok(out>0);
        assert.equal(out,farm.transferred[i*chains+k],'output changed after lock');
        assert.equal(out+middle+source,capacity,'per-chain item count');
        items+=out+middle+source;
    }
    assert.equal(items,farm.itemsBefore);
    assert.equal(items,farm.itemsAfter);
    return {files:save.fileCount,cows:ids.size,chains:areas*chains,items};
}

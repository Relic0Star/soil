// Independent verification after a clean stop. The workload never creates
// external oversized chunks, so any unexpected storage format is a failure.
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {openTestSave} from './anvil.mjs';

export function occupied(data){
    if(!data.length)return [];
    assert.ok(data.length>=8192&&data.length%4096===0,'truncated region');
    const used=new Uint8Array(data.length/4096);
    used[0]=used[1]=1;
    const indexes=[];
    for(let slot=0;slot<1024;slot++){
        const first=data.readUIntBE(4*slot,3),length=data[4*slot+3];
        if(!first){assert.equal(length,0);continue}
        assert.ok(length>0&&first+length<=used.length,'invalid region extent');
        for(let s=first;s<first+length;s++){
            assert.equal(used[s],0,'overlapping Anvil sectors');
            used[s]=1;
        }
        const start=first*4096,size=data.readUInt32BE(start);
        assert.ok(size>1&&size+4<=length*4096,'truncated payload');
        assert.ok([1,2,3].includes(data[start+4]),'unexpected compression');
        indexes.push(slot);
    }
    return indexes;
}
const signed=x=>Number.isInteger(x)&&x>=-2147483648&&x<=2147483647;
export function checkPalette(value,biomes){
    const total=biomes?64:4096;
    const {palette,data}=value;
    assert.ok(Array.isArray(palette)&&palette.length>0&&palette.length<=total);
    for(const entry of palette){
        const name=biomes?entry:entry?.Name;
        assert.ok(typeof name==='string'&&name.length>0,'invalid palette entry');
    }
    if(palette.length===1){assert.equal(data,undefined);return}
    const bits=Math.max(biomes?1:4,Math.ceil(Math.log2(palette.length)));
    const per=Math.floor(64/bits),mask=(1<<bits)-1;
    assert.ok(Array.isArray(data)&&data.length===Math.ceil(total/per),'invalid packed length');
    let remaining=total;
    for(const word of data){
        assert.ok(Array.isArray(word)&&word.length===2&&signed(word[0])&&signed(word[1]));
        const hi=word[0],lo=word[1],take=Math.min(per,remaining);
        if(palette.length!==mask+1){
            for(let k=0;k<take;k++){
                const shift=k*bits;
                let v=shift>=32?hi>>>(shift-32):lo>>>shift;
                if(shift<32&&shift+bits>32)v|=hi<<(32-shift);
                assert.ok((v&mask)<palette.length,'palette index out of bounds');
            }
        }
        remaining-=take;
    }
    assert.equal(remaining,0);
}
export function inspectRegions(root,world){
    const save=openTestSave(root,world),digest=createHash('sha256');
    let regions=0,chunks=0,full=0,sections=0,biomes=0,blockEntities=0;
    for(const {dimension,rx,rz,data} of save.regionFiles()){
        regions++;
        digest.update([dimension,rx,rz,data.length].join(',')+'\n').update(data);
        for(const index of occupied(data)){
            const x=32*rx+(index&31),z=32*rz+(index>>5);
            const chunk=save.read(dimension,'region',x,z);
            assert.ok(chunk&&chunk.xPos===x&&chunk.zPos===z,'misplaced terrain record');
            assert.equal(chunk.DataVersion,3465);
            assert.match(chunk.Status,/^minecraft:[a-z_]+$/);
            chunks++;
            const levels=new Set();
            for(const section of chunk.sections){
                assert.ok(Number.isInteger(section.Y)&&!levels.has(section.Y),'duplicate section');
                levels.add(section.Y);
                if(section.block_states){checkPalette(section.block_states,false);sections++}
                if(section.biomes){checkPalette(section.biomes,true);biomes++}
            }
            if(chunk.Status==='minecraft:full'){
                full++;
                const height=dimension===''?24:16;
                const base=dimension===''?-4:0;
                for(let y=base;y<base+height;y++){
                    const s=chunk.sections.find(s=>s.Y===y);
                    assert.ok(s?.block_states&&s.biomes,'missing full chunk section');
                }
            }
            const placed=new Set();
            for(const b of chunk.block_entities){
                assert.ok(Number.isInteger(b.x)&&Number.isInteger(b.y)&&Number.isInteger(b.z));
                assert.ok(Math.floor(b.x/16)===x&&Math.floor(b.z/16)===z,'misplaced block entity');
                const key=[b.x,b.y,b.z].join(',');
                assert.ok(!placed.has(key),'duplicate block entity');
                placed.add(key);
                blockEntities++;
            }
        }
    }
    assert.ok(full>0&&regions>0);
    return {regions,chunks,full,sections,biomes,blockEntities,digest:digest.digest('hex')};
}

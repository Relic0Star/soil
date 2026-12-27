// Synthetic data only. This module is called between two lab sessions;
// never open a live region or take an arbitrary world from the command line.
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import zlib from 'node:zlib';
import {createRequire} from 'node:module';

const nbt=createRequire(import.meta.url)('prismarine-nbt');
const types=['MOTION_BLOCKING','MOTION_BLOCKING_NO_LEAVES','OCEAN_FLOOR','WORLD_SURFACE'];
const digest=b=>crypto.createHash('sha256').update(b).digest('hex');

// For each of the four sites keep two chunks intact, omit one heightmap
// from a third chunk, and omit all four maps from the last. Keep originals.
export function auditHeights(folder,results,sites) {
    const root=fs.realpathSync(folder),{world,runs}=results;
    assert.match(world,/^rf-palette-[a-z0-9-]+$/);
    assert.ok(fs.existsSync(path.join(root,'.regionforge-test-only')));
    assert.ok(runs.length===1||runs.length===2);
    const first=runs.length===1;
    const actual=[];
    let airMaps=0;
    for(const [site,[x,z]] of sites.entries()){
        const name='r.'+Math.floor(x/512)+'.'+Math.floor(z/512)+'.mca';
        const file=path.join(root,world,'region',name);
        assert.equal(fs.realpathSync(file),file);
        const stat=fs.lstatSync(file);
        assert.ok(stat.isFile()&&stat.nlink===1);
        const original=fs.readFileSync(file);
        const edited=Buffer.from(original);
        for(let i=0;i<4;i++){
            const cx=(x>>4)+(i&1),cz=(z>>4)+(i>>1);
            const offset=4*((cx&31)+(cz&31)*32);
            const start=original.readUIntBE(offset,3)*4096,capacity=original[offset+3]*4096;
            const len=original.readUInt32BE(start);
            assert.ok(start>=8192&&len>=2&&4+len<=capacity&&start+capacity<=original.length);
            assert.equal(original[start+4],2);
            const raw=zlib.inflateSync(original.subarray(start+5,start+4+len));
            const chunk=nbt.parseUncompressed(raw,'big');
            const tag=chunk.value;
            assert.deepEqual([tag.xPos.value,tag.zPos.value,tag.Status.value],[cx,cz,'minecraft:full']);
            const maps=tag.Heightmaps.value;
            assert.deepEqual(Object.keys(maps).sort(),types);
            for(const key of types){
                assert.equal(maps[key].type,'longArray');
                assert.equal(maps[key].value.length,37);
                actual.push(digest(nbt.writeUncompressed({name:key,...maps[key]},'big')));
            }
            if(!first || i>1)continue;
            assert.deepEqual(nbt.writeUncompressed(chunk,'big'),raw);
            for(const key of i===0?[types[site]]:types)delete maps[key];
            const compressed=zlib.deflateSync(nbt.writeUncompressed(chunk,'big'));
            assert.ok(compressed.length+5<=capacity);
            edited.writeUInt32BE(compressed.length+1,start);
            compressed.copy(edited,start+5);
            const parsed=nbt.parseUncompressed(zlib.inflateSync(edited.subarray(start+5,start+5+compressed.length)),'big');
            assert.deepEqual(parsed,chunk);
        }
        if(!first){
            // Read the saved protochunks independently. Empty structure-
            // starts sections must have zero words in both WG maps.
            for(let offset=0;offset<4096;offset+=4){
                const start=original.readUIntBE(offset,3)*4096;
                if(!start||original[start+4]!==2)continue;
                const size=original.readUInt32BE(start);
                const raw=zlib.inflateSync(original.subarray(start+5,start+4+size));
                const chunk=nbt.simplify(nbt.parseUncompressed(raw,'big'));
                if(chunk.Status!=='minecraft:structure_starts'||!Object.keys(chunk.Heightmaps||{}).length)continue;
                assert.ok(chunk.sections.every(s=>!s.block_states?.palette?.some(b=>b.Name!=='minecraft:air')));
                assert.deepEqual(Object.keys(chunk.Heightmaps).sort(),['OCEAN_FLOOR_WG','WORLD_SURFACE_WG']);
                for(const heights of Object.values(chunk.Heightmaps)){
                    assert.equal(heights.length,37);
                    assert.ok(heights.every(v=>v.toString()==='0'));
                    airMaps++;
                }
            }
        }
        if(first){
            fs.writeFileSync(path.join(root,'test-results',world+'-before-'+name),original,{flag:'wx'});
            assert.ok(fs.readFileSync(file).equals(original));
            fs.writeFileSync(file,edited);
        }
    }
    assert.equal(actual.length,64);
    const hash=digest(actual.join(' '));
    if(!first){
        assert.ok(airMaps>=256);
        runs[1].airMaps=airMaps;
    }
    if(!first)assert.equal(hash,runs[0].heightDigest,'heightmaps differ after restore');
    Object.assign(runs.at(-1),{heightDigest:hash,heightMaps:actual.length});
}

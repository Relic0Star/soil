// Common read-only Anvil decoder for already stopped, marked test saves.
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';

const nbt=createRequire(import.meta.url)('prismarine-nbt');
export function openTestSave(root,world){
    assert.equal(fs.realpathSync(root),root);
    assert.match(world,/^(?:rf-[a-z0-9-]+|world)$/);
    if(world==='world')assert.ok(fs.existsSync(path.join(root,'mods','test-soilcheck.jar')));
    const base=path.join(root,world);
    function regular(file){
        assert.equal(fs.realpathSync(file),file);
        const stat=fs.lstatSync(file);
        assert.ok(stat.isFile()&&stat.nlink===1);
        return file;
    }
    const marker=regular(path.join(root,'.regionforge-test-only'));
    assert.equal(fs.readFileSync(marker,'utf8').trim(),'Disposable test server.');
    regular(path.join(base,'level.dat'));
    const files=new Map();
    function read(dimension,folder,cx,cz){
        assert.ok(['','DIM-1','DIM1'].includes(dimension)&&['entities','region'].includes(folder));
        assert.ok(Number.isSafeInteger(cx)&&Number.isSafeInteger(cz));
        const rx=Math.floor(cx/32),rz=Math.floor(cz/32);
        const key=path.join(base,dimension,folder,'r.'+rx+'.'+rz+'.mca');
        if(!files.has(key)){
            if(!fs.existsSync(key))return;
            files.set(key,fs.readFileSync(regular(key)));
        }
        const data=files.get(key);
        if(!data.length)return;
        assert.ok(data.length>=8192&&data.length%4096===0,'truncated region');
        const offset=4*((cx&31)+(cz&31)*32);
        const begin=data.readUIntBE(offset,3)*4096,sectors=data[offset+3];
        if(!begin){assert.equal(sectors,0);return}
        assert.ok(begin>=8192&&sectors>0&&begin+sectors*4096<=data.length,'invalid chunk offset');
        const size=data.readUInt32BE(begin);
        assert.ok(size>=1&&size+4<=sectors*4096);
        const format=data[begin+4],payload=data.subarray(begin+5,begin+4+size);
        const limit={maxOutputLength:16*1024*1024};
        const bytes=format===2?zlib.inflateSync(payload,limit):format===1?zlib.gunzipSync(payload,limit):format===3?payload:null;
        assert.ok(bytes,'Unexpected external or unsupported chunk format');
        return nbt.simplify(nbt.parseUncompressed(bytes,'big'));
    }
    // Inspect every populated overworld entity chunk, including escaped
    // animals and duplicate entities beyond the expected test pens.
    function* entityChunks(){
        const dir=path.join(base,'entities');
        assert.equal(fs.realpathSync(dir),dir);
        for(const name of fs.readdirSync(dir)){
            const match=name.match(/^r\.(-?\d+)\.(-?\d+)\.mca$/);
            assert.ok(match,'Unexpected entity storage');
            for(let i=0;i<1024;i++){
                const x=32*Number(match[1])+(i&31),z=32*Number(match[2])+(i>>5);
                const chunk=read('','entities',x,z);
                if(chunk){assert.deepEqual(chunk.Position,[x,z]);yield chunk}
            }
        }
    }
    return {read,entityChunks,get fileCount(){return files.size}};
}

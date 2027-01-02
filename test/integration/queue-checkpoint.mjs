// Save a pending wave, then let it drain without another edit to the tested chunks.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {createHash} from 'node:crypto';
import {lab,nums} from './lab.mjs';
import {preflight} from './test-policy.mjs';
import {openTestSave} from './anvil.mjs';
import {savedBlock} from './saved-block.mjs';
import {checkFixture} from './forge-matrix.mjs';

const [dir,tag,mode='safe',option,...more]=process.argv.slice(2), replace=option==='--replace';
assert.ok(dir && ['baseline','safe','off'].includes(mode) && /^[a-z0-9-]{1,30}$/.test(tag??'') && !more.length
    && (option===undefined || (replace && mode==='safe')),
    'node test/integration/queue-checkpoint.mjs <v2-main or clean or v2-api> <fresh profile> [safe|off|baseline] [--replace]');
const root=fs.realpathSync(dir), core='regionforge-1.20.1-0.5.9.jar';
const jars=replace ? [core,'regionforgeprobe.jar'] : mode==='baseline' ? [] : [core];
const hashes=Object.fromEntries(jars.map(jar=>[jar,createHash('sha256')
    .update(fs.readFileSync(new URL('../../build/'+jar,import.meta.url))).digest('hex')]));
function check(){
    preflight(root);
    assert.deepEqual(checkFixture(root,replace?'v2-api':'v2-main',core,jars[1]),hashes);
}
function input(name){
    const file=path.join(root,name),stat=fs.lstatSync(file);
    assert.ok(stat.isFile() && stat.nlink===1 && fs.realpathSync(file)===file,name);
    return file;
}
input('.regionforge-test-only');
check();
const original=fs.readFileSync(input('server.properties')),agreement=fs.readFileSync(input('eula.txt'));
assert.match(agreement.toString(),/^eula=true\s*$/mi);
const time='time query gametime', read=s=>[...s.matchAll(/The time is (\d+)/g)].map(m=>Number(m[1]));
// A dirty block queue must never cause the fluid test's chunks to be saved, or vice versa.
const chunks=[32,33].flatMap(z=>[[32,z,'block'],[33,z,'block'],[36,z,'fluid'],[37,z,'fluid']]);
const ready=chunks.map(([x,z],i)=>'execute if loaded '+x*16+' 71 '+z*16+' run say RF_READY_'+i+'_OK');
async function exercise({n,batch,until,text}){
    const safe=mode==='safe',guard=safe?'off':'disabled';
    async function status(command='status'){
        if(mode==='baseline')return null;
        const out=await batch(['regionforge '+command,'regionforge compat detail']);
        assert.ok(out.includes(' mode='+mode+' dimension=minecraft:overworld '),'Unexpected RegionForge mode');
        assert.ok(out.includes('RegionForge enabled='+safe+' dimensions='+guard+' regions='+safe+' '));
        assert.ok(out.includes('liveGuard='+guard+' scheduledCallbacks=false '));
        const stats=nums(out);
        assert.equal(stats.errors,0);
        return stats;
    }
    await status(mode);
    if(!n)await batch(['forceload add 512 512 543 543','forceload add 576 512 607 543']);
    await until(ready,s=>chunks.every((_,i)=>s.includes('[Server] RF_READY_'+i+'_OK')));
    if(n){
        const [loaded]=read(await batch(time));
        await until(time,s=>read(s)[0]>=loaded+20);
        const stats=await status();
        if(safe)assert.deepEqual([stats.blockTicks,stats.fluidTicks],[0,0],'replayed saved ticks');
        if(!replace)return {loaded};
        const match=(await batch('rfreplace check')).match(/RF_REPLACE_LOADED tick=(\d+) count=1024 deadlines=(\[[0-9, ]+\])/);
        assert.ok(match,'replacement wave missing after restart');
        const deadlines=JSON.parse(match[2]);
        assert.equal(deadlines.length,4);
        return {loaded,examined:Number(match[1]),deadlines};
    }
    assert.match(await batch('fill 512 70 512 543 70 543 stone'),/Successfully filled 1024 block/);
    assert.match(await batch('fill 576 79 512 607 81 543 glass outline'),/Successfully filled 2172 block/);
    assert.match(await batch('fill 512 71 512 543 71 543 sand'),/Successfully filled 1024 block/);
    assert.match(await batch('fill 577 80 513 606 80 542 water'),/Successfully filled 900 block/);
    const [seed]=read(await batch(time));
    await until(time,s=>read(s)[0]>=seed+50);
    const before=await status();
    const checkpoint=await batch([time,'fill 512 70 512 543 70 543 andesite','fill 577 79 513 606 79 542 white_stained_glass',
        'save-all flush',...(replace ? ['rfreplace arm'] : []),time]);
    assert.match(checkpoint,/Successfully filled 1024 block/);
    assert.match(checkpoint,/Successfully filled 900 block/);
    assert.match(checkpoint,/Saved the game/);
    const [at,after]=read(checkpoint);
    assert.ok(Number.isSafeInteger(at)&&at===after,'checkpoint split across world ticks');
    const [end]=read(await until(time,s=>read(s)[0]>=at+20));
    if(replace){
        assert.ok(checkpoint.includes('RF_REPLACE_ARMED tick='+at+' count=1024'),'queues were not clean at the checkpoint');
        assert.ok(text().includes('RF_REPLACE_DONE count=1024 deadline='+(at+242)),'missed replacement wave');
    }
    const stats=await status();
    if(stats){
        assert.equal(stats.blockTicks-before.blockTicks,safe?1024:0);
        assert.equal(stats.fluidTicks-before.fluidTicks,safe?900:0);
        assert.equal(stats.regionBatches-before.regionBatches,safe?2:0);
        assert.equal(stats.groups-before.groups,safe?chunks.length:0);
        assert.equal(stats.callbackBatches-before.callbackBatches,0);
    }
    return {at,end,prepared:stats?[stats.blockTicks-before.blockTicks,stats.fluidTicks-before.fluidTicks]:null};
}

function audit(world){
    const disk=openTestSave(root,world);
    return chunks.map(([x,z,domain])=>{
        const c=disk.read('','region',x,z);
        assert.deepEqual([c.xPos,c.zPos],[x,z]);
        for(let i=x*16;i<x*16+16;i++)for(let j=z*16;j<z*16+16;j++){
            if(domain==='block'){
                assert.equal(savedBlock(c,i,70,j).Name,'minecraft:andesite');
                assert.equal(savedBlock(c,i,71,j).Name,'minecraft:sand');
                continue;
            }
            assert.equal(savedBlock(c,i,81,j).Name,'minecraft:glass');
            if(i>576&&i<607&&j>512&&j<543){
                assert.equal(savedBlock(c,i,79,j).Name,'minecraft:white_stained_glass');
                const w=savedBlock(c,i,80,j);
                assert.equal(w.Name,'minecraft:water');
                assert.equal(w.Properties.level,'0');
            }else{
                assert.equal(savedBlock(c,i,79,j).Name,'minecraft:glass');
                assert.equal(savedBlock(c,i,80,j).Name,'minecraft:glass');
            }
        }
        const last=c.LastUpdate[0]*2**32+(c.LastUpdate[1]>>>0);
        const saved={domain,x,z,last,blocks:c.block_ticks.length,fluids:c.fluid_ticks.length};
        if(replace && domain==='block'){
            const positions=new Set();
            let min=Infinity,max=-Infinity;
            for(const t of c.block_ticks){
                assert.ok(t.i==='minecraft:sand' && t.y===71 && t.x>>4===x && t.z>>4===z && t.p===0 && Number.isInteger(t.t));
                positions.add(t.x+','+t.z);
                min=Math.min(min,t.t);
                max=Math.max(max,t.t);
            }
            assert.equal(positions.size,256);
            Object.assign(saved,{min,max});
        }
        return saved;
    });
}

try{
    const {session,results,save}=lab(root,tag,mode,replace?'queuereplace':'queuecheckpoint');
    assert.deepEqual(results.sha256,hashes);
    for(let n=0;n<2;n++){
        await session(exercise);
        check();
        const data=results.runs[n];
        data.chunks=audit(results.world);
        console.log('CHECKPOINT_EVIDENCE '+JSON.stringify(data));
        for(const c of data.chunks){
            const replacement=replace && c.domain==='block';
            if(replacement){
                assert.ok(c.min>0 && c.max<=240 && c.min===c.max,'inconsistent replacement delays');
                if(!n)assert.equal(c.last+c.min,results.runs[0].at+242,'old deadline retained after equal-size replacement');
                else{
                    const first=results.runs[0].chunks.find(q=>q.x===c.x && q.z===c.z);
                    const due=data.deadlines[c.x-32+2*(c.z-32)];
                    assert.ok(first.last+first.min<=due && due<=data.examined+first.min,'deadline shifted on load');
                    if(c.last===first.last)assert.equal(c.min,first.min);
                    else assert.ok(c.last>first.last && c.last+c.min===due,'deadline shifted on second save');
                }
            }
            assert.ok(c.last>results.runs[0].at && c.blocks===(replacement?256:0) && c.fluids===0,
                'consumed ticks persisted in the checkpoint: '+c.domain+' chunk '+c.x+','+c.z);
        }
    }
    save();
}finally{
    fs.writeFileSync(input('server.properties'),original);
    assert.deepEqual(fs.readFileSync(input('server.properties')),original);
    assert.deepEqual(fs.readFileSync(input('eula.txt')),agreement);
}

// node test/integration/save-timings.mjs <utility-strict fixture> <fresh label>
// Exercise both native save commands before the lab's own final flush and stop.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {openTestSave} from './anvil.mjs';
import {checkStrictSample,readStrictGates,strictPack} from './crowd-guards.mjs';
import {lab,nums} from './lab.mjs';
import {savedBlock} from './saved-block.mjs';

const [directory,label,...extra]=process.argv.slice(2);
assert.ok(directory&&label&&!extra.length&&/^[a-z0-9][a-z0-9-]{0,23}$/.test(label),
    'save-timings.mjs <utility-strict fixture> <fresh label>');
const root=fs.realpathSync(directory),file=name=>path.join(root,name);
const pack=strictPack(root),world='rf-save-timings-'+label;
function privateFile(name){
    const f=file(name),stat=fs.lstatSync(f);
    assert.ok(stat.isFile()&&stat.nlink===1&&fs.realpathSync(f)===f,name);
    return f;
}
const original=fs.readFileSync(privateFile('server.properties')),agreement=fs.readFileSync(privateFile('eula.txt'));
assert.match(agreement.toString(),/^eula=true\s*$/mi);
for(const key of ['server-ip=127.0.0.1','online-mode=true','enable-rcon=false','enable-query=false'])
    assert.ok(original.toString().split(/\r?\n/).includes(key),key);
if(fs.existsSync(file('test-results')))assert.ok(fs.lstatSync(file('test-results')).isDirectory());
for(const name of [world,...['.log','-1.log','.json'].map(s=>'test-results/'+world+s)])
    assert.ok(!fs.lstatSync(file(name),{throwIfNoEntry:false}),'Use a fresh label');

const pos='6 80 6',barrel='minecraft:barrel';
const items=[0,26].map((Slot,i)=>({Slot,id:'minecraft:paper',Count:7+i,tag:{soilSave:{label,lot:i+1}}}));
const contents=items.map(s=>'{Slot:'+s.Slot+'b,id:"'+s.id+'",Count:'+s.Count+'b,tag:'+JSON.stringify(s.tag)+'}');
const block=barrel+'{Items:['+contents.join(',')+']}';
const check='execute if block '+pos+' '+block+' unless data block '+pos+' Items[2] run say RF_SAVE_EXACT';

function sample(output){
    const stats=nums(output);
    checkStrictSample(stats);
    assert.equal(stats.saveTimingDropped,0);
    const timing={saveTimingDropped:stats.saveTimingDropped};
    for(const kind of ['saveNonFlush','saveFlush'])for(const suffix of ['Count','LastUs','PeakUs','ChunkUs']){
        const key=kind+suffix;
        assert.ok(Number.isSafeInteger(stats[key])&&stats[key]>=0,key);
        timing[key]=stats[key];
    }
    return timing;
}

async function exercise({batch,until,n}){
    const gates=readStrictGates(await batch('regionforge compat report 1'));
    if(!n)await batch('forceload add 6 6');
    await until('execute if loaded '+pos+' run say RF_SAVE_READY',s=>s.includes('[Server] RF_SAVE_READY'));
    // The second boot must read the original inventory before any save or replacement.
    if(!n)await batch('setblock '+pos+' '+block);
    assert.match(await batch(check),/\[Server\] RF_SAVE_EXACT/);
    const before=sample(await batch('regionforge status'));
    assert.ok(Object.values(before).every(v=>v===0),'Expected fresh per-server save timings');
    async function measure(command,kind,previous){
        const out=await batch([command,'regionforge status']);
        assert.match(out,/Saved the game/);
        const current=sample(out),last=current[kind+'LastUs'],chunks=current[kind+'ChunkUs'];
        assert.ok(last>0,command+' duration');
        assert.ok(chunks>0&&chunks<=last,command+' chunk stage');
        assert.deepEqual(current,{...previous,[kind+'Count']:previous[kind+'Count']+1,
            [kind+'LastUs']:last,[kind+'PeakUs']:Math.max(previous[kind+'PeakUs'],last),[kind+'ChunkUs']:chunks});
        return current;
    }
    const normal=await measure('save-all','saveNonFlush',before);
    const flush=await measure('save-all flush','saveFlush',normal);
    assert.match(await batch(check),/\[Server\] RF_SAVE_EXACT/);
    const storage=await batch(['regionforge writes','regionforge autosave']);
    assert.match(storage,/\bflush active=false /);
    assert.match(storage,/\bautosave active=false paused=false /);
    const counters=nums(storage);
    for(const key of ['writeBatches','chunksWritten','writeErrors','saveScans','saveWrites','saveErrors'])
        assert.equal(counters[key],0,key);
    assert.deepEqual(readStrictGates(await batch('regionforge compat report 1')),gates);
    if(n)await batch('forceload remove 6 6');
    return {restart:!!n,before,normal,flush,storage:counters,blocked:gates.features.map(f=>f.feature)};
}

let run;
try{
    run=lab(root,label,'utility-strict','save-timings');
    assert.deepEqual(run.results.sha256,pack.sha256);
    for(let i=0;i<2;i++){
        await run.session(exercise);
        assert.deepEqual(strictPack(root),pack);
        const chunk=openTestSave(root,world).read('','region',0,0);
        assert.equal(savedBlock(chunk,6,80,6).Name,barrel);
        const found=chunk.block_entities.filter(b=>b.x===6&&b.y===80&&b.z===6);
        assert.equal(found.length,1);
        assert.equal(found[0].id,barrel);
        assert.deepEqual(found[0].Items,items);
        run.results.runs[i].savedBarrel=found[0].Items;
    }
}finally{
    fs.writeFileSync(privateFile('server.properties'),original);
    assert.deepEqual(fs.readFileSync(privateFile('server.properties')),original);
    assert.deepEqual(fs.readFileSync(privateFile('eula.txt')),agreement);
}
run.save();

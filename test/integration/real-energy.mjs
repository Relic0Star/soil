// node test/integration/real-energy.mjs <strict inventory fixture> <fresh profile>
// Empty crushers and disconnected controllers have no consumers. Only the first boot supplies FE.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {createRequire} from 'node:module';
import {gunzipSync} from 'node:zlib';
import {openTestSave} from './anvil.mjs';
import {cells} from './forge-logistics.mjs';
import {planningFixture} from './inventory-pack.mjs';
import {lab,nums} from './lab.mjs';
import {savedBlock} from './saved-block.mjs';

const [folder,name,...rest]=process.argv.slice(2);
assert.ok(folder&&!rest.length&&/^[a-z0-9-]{1,30}$/.test(name??''));
const {root,profile,mode,verifyFiles,review}=planningFixture([folder,name,'--industrial']);
const nbt=createRequire(import.meta.url)('prismarine-nbt');
const blocks=['mekanism:crusher','refinedstorage:controller'];
const samples=cells.flatMap(({x,z,id})=>blocks.map((block,i)=>({
    block,pos:[x+4+6*i,80,z+8],key:'block='+block+' lane='+id,fe:1200+200*id+100*i
})));
const status='regionforge status',time='time query gametime';
const tick=out=>Number(out.match(/The time is (\d+)/)?.[1]);
function rows(log,kind){
    const prefix='RF_REAL_ENERGY_'+kind+' ';
    return log.split(/\r?\n/).filter(line=>line.includes(prefix)).map(line=>line.slice(line.indexOf(prefix)+prefix.length));
}

function inspect(log,n){
    const commits=rows(log,'COMMIT'),results=rows(log,'RESULT');
    assert.equal(commits.length,n?0:samples.length);
    assert.equal(results.length,2*commits.length);
    if(n)return [];
    return samples.map(({key,fe})=>{
        const attempts=[0,1].map(i=>key+' attempt='+i);
        const winner=attempts.findIndex(a=>results.includes(a+' outcome=COMMITTED owner=true error=null'));
        assert.notEqual(winner,-1,key);
        assert.ok(results.includes(attempts[1-winner]+' outcome=STALE owner=true error=null'),key);
        const actual=commits.find(line=>line.startsWith(attempts[winner]+' '));
        assert.equal(actual,attempts[winner]+' planned='+fe+' accepted='+fe+' before=0 after='+fe,key);
        return {key,...nums(actual)};
    });
}

async function exercise({batch,until,text,n}){
    const initial=await batch([status,'regionforge compat']);
    const policy=await review(batch,initial);
    assert.match(initial,/\bmachines=false\b/);
    if(!n)await batch(cells.map(({x,z})=>'forceload add '+x+' '+z));
    await until(cells.map(({x,z,id})=>'execute if loaded '+x+' 80 '+z+' run say RF_FE_READY_'+id),
        out=>cells.every(c=>out.includes('[Server] RF_FE_READY_'+c.id)));
    if(!n)await batch(samples.map(s=>'setblock '+s.pos.join(' ')+' '+s.block));
    // Let the installed mods finish placing or restoring their own block entities.
    const start=tick(await batch(time));
    await until(time,out=>tick(out)-start>=20);
    if(!n){
        await batch('rfrealenergy start');
        await until(status,out=>nums(out).blockJobs===0&&rows(text(),'RESULT').length>=2*samples.length,20000);
    }
    const checks=rows(await batch('rfrealenergy verify'),'CHECK');
    assert.equal(checks.length,samples.length);
    const balances=samples.map(({key,fe},i)=>{
        const {stored,capacity}=nums(checks[i]);
        assert.equal(checks[i],key+' stored='+fe+' capacity='+capacity);
        assert.ok(Number.isSafeInteger(capacity)&&capacity>=fe);
        return {key,stored,capacity};
    });
    const {blockJobs,blockJobCommits,blockJobRetired,blockJobRejected,blockJobErrors,errors,joinedMachineTicks,hopperTransfers}
        =nums(await batch(status));
    const count=n?0:samples.length;
    assert.deepEqual([blockJobs,blockJobCommits,blockJobRetired,blockJobRejected,blockJobErrors,errors,joinedMachineTicks,hopperTransfers],
        [0,count,count,0,0,0,0,0]);
    return {reopened:!!n,...policy,blockJobCommits,blockJobRetired,errors,commits:inspect(text(),n),balances};
}

// Refined Storage keeps the actual balance in world data, outside the chunk.
function networks(world){
    const file=path.join(root,world,'data','refinedstorage_networks.dat');
    const stat=fs.lstatSync(file);
    assert.ok(stat.isFile()&&stat.nlink===1&&fs.realpathSync(file)===file);
    const bytes=gunzipSync(fs.readFileSync(file),{maxOutputLength:1024*1024});
    const rows=nbt.simplify(nbt.parseUncompressed(bytes,'big')).data.Networks;
    assert.equal(rows.length,cells.length);
    const accounts=new Map();
    for(const {Type,Pos:[high,low],Data} of rows){
        assert.equal(Type,0);
        assert.deepEqual(Data.Tasks,[]);
        const bits=(BigInt(high)<<32n)|BigInt(low>>>0);
        const pos=[BigInt.asIntN(26,bits>>38n),BigInt.asIntN(12,bits),BigInt.asIntN(26,bits>>12n)].join(',');
        assert.ok(!accounts.has(pos),'duplicate controller '+pos);
        accounts.set(pos,Data.Energy);
    }
    return accounts;
}

function audit(world){
    const save=openTestSave(root,world);
    const accounts=networks(world);
    return samples.map(({pos,block,fe})=>{
        const [x,y,z]=pos,chunk=save.read('','region',x>>4,z>>4);
        assert.equal(savedBlock(chunk,x,y,z).Name,block);
        const found=chunk.block_entities.filter(b=>b.x===x&&b.y===y&&b.z===z);
        assert.equal(found.length,1,pos.join(' '));
        const [entity]=found;
        assert.equal(entity.id,block);
        // The locked Mekanism build stores 2.5 J/FE. Verify the disk representation independently.
        if(block==='mekanism:crusher'){
            assert.deepEqual(entity.EnergyContainers,[{Container:0,stored:String(fe*2.5)}]);
            assert.equal(entity.progress,0);
            return {block,pos,energy:entity.EnergyContainers};
        }
        const energy=accounts.get(pos.join(','));
        assert.equal(energy,fe,'saved controller FE at '+pos.join(','));
        return {block,pos,energy};
    });
}

verifyFiles();
const props=path.join(root,'server.properties'),logs=path.join(root,'test-results');
function regular(){const stat=fs.lstatSync(props);assert.ok(stat.isFile()&&stat.nlink===1)}
regular();
if(fs.existsSync(logs))assert.ok(fs.lstatSync(logs).isDirectory());
for(const suffix of ['.log','-1.log','.json'])
    assert.ok(!fs.existsSync(path.join(logs,'rf-realenergy-'+profile+suffix)),'Use a fresh profile');
const original=fs.readFileSync(props);
try{
    const {session,save,results}=lab(root,profile,mode,'realenergy');
    for(let n=0;n<2;n++){
        verifyFiles(results.sha256);
        await session(exercise);
        results.runs[n].audit=audit(results.world);
    }
    verifyFiles(results.sha256);
    const [first,second]=results.runs;
    assert.deepEqual(second.balances,first.balances);
    assert.deepEqual(second.audit,first.audit);
    save();
}finally{
    regular();
    fs.writeFileSync(props,original);
}

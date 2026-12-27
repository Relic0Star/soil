// Read-only independent check of already stopped test saves. Reads Anvil
// directly so console feedback is not the sole source of correctness evidence.
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import zlib from 'node:zlib';
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';

const nbt=createRequire(import.meta.url)('prismarine-nbt');
const [arg,world,mode]=process.argv.slice(2);
if(!arg||!/^rf-(?:clients|verify|live|isolation|bench|topology|crossover)-[a-z0-9-]+$/.test(world)||!['clients','regional','live','isolation','remote','machines','topology','crossover','inspect'].includes(mode))
    throw Error('node audit.mjs <marked server> <test world> clients|regional|live|isolation|remote|machines|topology|crossover|inspect');
const root=fs.realpathSync(arg), file=(...name)=>path.join(root,world,...name);
assert.ok(fs.existsSync(path.join(root,'.regionforge-test-only')));
assert.ok(fs.existsSync(file('level.dat')));
const summary={world,mode,dimensions:{}};
const readFiles=new Map();
function read(dimension,folder,cx,cz){
    const rx=Math.floor(cx/32),rz=Math.floor(cz/32);
    const key=file(dimension,folder,'r.'+rx+'.'+rz+'.mca');
    if(!fs.existsSync(key))return;
    if(!readFiles.has(key))readFiles.set(key,fs.readFileSync(key));
    const data=readFiles.get(key);
    if(!data.length)return;
    const offset=4*((cx&31)+(cz&31)*32);
    const begin=data.readUIntBE(offset,3)*4096, sectors=data[offset+3];
    if(!begin)return;
    const size=data.readUInt32BE(begin);
    assert.ok(begin>=8192&&size>=1&&size+4<=sectors*4096&&begin+4+size<=data.length);
    const format=data[begin+4],payload=data.subarray(begin+5,begin+4+size);
    const bytes=format===2?zlib.inflateSync(payload):format===1?zlib.gunzipSync(payload):format===3?payload:null;
    assert.ok(bytes,'Unexpected external or unsupported chunk format');
    return nbt.simplify(nbt.parseUncompressed(bytes,'big'));
}
function inspectArena(){
    for(const [key,dim] of [['overworld',''],['nether','DIM-1'],['end','DIM1']]){
        let entities=[],blocks=new Set();
        const first=dim==='DIM1'&&mode==='clients'?64:2;
        for(let x=first;x<=first+1;x++)for(let z=first;z<=first+1;z++){
            const items=read(dim,'entities',x,z)?.Entities??[];
            entities.push(...items.filter(e=>e.Tags?.includes('rf_ai')));
            const chunk=read(dim,'region',x,z);
            const section=chunk?.sections?.find(s=>s.Y===5);
            for(const block of section?.block_states?.palette??[])blocks.add(block.Name);
        }
        const types=Object.fromEntries(['cow','sheep','villager','chicken'].map(t=>[t,entities.filter(e=>e.id==='minecraft:'+t).length]));
        const living=entities.filter(e=>e.Health>0).length;
        const ai=entities.filter(e=>!e.NoAI).length;
        const ids=new Set(entities.map(e=>JSON.stringify(e.UUID)));
        summary.dimensions[key]={living,ai,unique:ids.size,types};
        if(mode==='clients'){
            assert.equal(living,64,key);
            assert.equal(ai,64,key);
            assert.equal(ids.size,64,key);
            for(const count of Object.values(types))assert.equal(count,16,key);
        }else{
            const injured=entities.filter(e=>e.Health<4||e.Fire>0).map(e=>[e.id,e.Health,e.Fire]);
            console.log(key,types,living,ai,[...blocks],injured.slice(0,8));
        }
    }
}
function inspectRemote(){
    let index=0;
    const ids=new Set(),tags=new Set(),counts=[];
    for(const [sx,sz] of [[-4096,-4096],[-4096,4096],[4096,-4096],[4096,4096]]){
        for(let i=0;i<16;i++,index++){
            const x=sx+16*(i%4)+4, z=sz+16*Math.floor(i/4)+4;
            const chunk=read('','region',x>>4,z>>4);
            assert.equal(chunk.xPos,x>>4);
            assert.equal(chunk.zPos,z>>4);
            const containers=chunk.block_entities.filter(e=>e.id==='minecraft:barrel'&&e.x===x&&e.y===87&&e.z===z);
            assert.equal(containers.length,1);
            const items=containers[0].Items;
            assert.equal(items.length,1);
            assert.equal(items[0].id,'minecraft:emerald');
            assert.equal(items[0].Count,index+1);
            counts.push(items[0].Count);
            const actors=read('','entities',x>>4,z>>4)?.Entities??[];
            const tag='rf_remote_'+index;
            const matches=actors.filter(a=>a.Tags?.includes(tag));
            assert.equal(matches.length,1,'Missing/duplicate '+tag);
            assert.equal(matches[0].Item.id,'minecraft:apple');
            assert.equal(matches[0].Item.Count,1);
            ids.add(JSON.stringify(matches[0].UUID));
            tags.add(tag);
        }
    }
    assert.equal(ids.size,64);
    summary.dimensions.overworld={barrels:counts.length,emeralds:counts.reduce((a,b)=>a+b,0),
        inventoryDigest:crypto.createHash('sha256').update(Buffer.from(counts)).digest('hex'),items:ids.size,tags:tags.size};
}
function inspectRegions(){
    const report=JSON.parse(fs.readFileSync(path.join(root,'test-results',world+'.json'),'utf8'));
    const locations=mode==='regional'?[[-512,-512],[32,32],[512,512]]:[[-384,-384],[384,-384],[-384,384],[384,384]];
    const tag=mode==='regional'?'rf_ai':mode==='isolation'?'rf_clock':'rf_live';
    const wanted=mode==='regional'?report.aiMobs/3:mode==='live'?report.runs[0].expected/4:mode==='crossover'?report.runs[0].animals/4:0;
    const ids=new Set();
    let apples=0;
    for(const [x,z] of locations){
        const living=[],items=[];
        for(let cx=x>>4;cx<=(x+31)>>4;cx++)for(let cz=z>>4;cz<=(z+31)>>4;cz++){
            const records=read('','entities',cx,cz)?.Entities??[];
            for(const entity of records){
                const tags=entity.Tags??[];
                if(!tags.includes(tag)&&!(mode==='live'&&tags.includes('rf_item')))continue;
                const id=JSON.stringify(entity.UUID);
                assert.ok(id&&!ids.has(id),'Missing or duplicated entity UUID');
                ids.add(id);
                assert.equal(Math.floor(entity.Pos[0]/16),cx);
                assert.equal(Math.floor(entity.Pos[2]/16),cz);
                if(entity.id==='minecraft:item'){
                    assert.equal(entity.Item.id,'minecraft:apple');
                    assert.ok(entity.Item.Count>0&&entity.Item.Count<=64);
                    items.push(entity.Item.Count);
                    apples+=entity.Item.Count;
                } else {
                    assert.ok(entity.Health>0&&!entity.NoAI);
                    living.push(entity.id);
                }
            }
        }
        assert.equal(living.length,wanted);
        if(['regional','crossover'].includes(mode)&&wanted%4===0)for(const type of ['cow','sheep',report.mixed?'villager':'pig','chicken'])
            assert.equal(living.filter(id=>id==='minecraft:'+type).length,wanted/4);
        if(['live','isolation'].includes(mode)){
            assert.equal(items.length,mode==='isolation'&&x<0&&z<0?9:8);
            assert.equal(items.reduce((v,n)=>v+n,0),16);
        }
        summary.dimensions[x+','+z]={living:living.length,items:items.length};
    }
    if(['live','isolation'].includes(mode))assert.equal(apples,64);
    if(mode==='crossover')assert.equal(ids.size,512);
    summary.unique=ids.size;
    summary.apples=apples;
}
function inspectMachines(){
    assert.ok(world.startsWith('rf-bench-'));
    const profile=world.slice('rf-bench-'.length);
    const dir=path.join(root,'test-results');
    const matches=fs.readdirSync(dir).filter(s=>s.startsWith('bench-')&&s.endsWith('-'+profile+'.json'));
    assert.equal(matches.length,1,'A unique benchmark summary is required');
    const report=JSON.parse(fs.readFileSync(path.join(dir,matches[0]),'utf8'));
    assert.ok(report.passed&&report.profile===profile);
    const height=report.machinesPerGroup/144;
    assert.ok(height===4||height===24);
    let furnaces=0,ingots=0,ore=0,steps=0;
    for(const [key,dim] of [['overworld',''],['nether','DIM-1'],['end','DIM1']]){
        const groups=[];
        for(const [x,z] of [[-192,-192],[192,-192],[-192,192],[192,192]]){
            const chunk=read(dim,'region',x>>4,z>>4);
            const seen=new Set();
            let min=Infinity,max=0,output=0;
            for(const e of chunk.block_entities){
                if(e.id!=='minecraft:furnace'||e.x<x+2||e.x>x+13||e.z<z+2||e.z>z+13||e.y<94||e.y>=94+height)continue;
                const pos=[e.x,e.y,e.z].join(',');
                assert.ok(!seen.has(pos),'Duplicated furnace '+pos);
                seen.add(pos);
                const slot=e.Items.slice().sort((a,b)=>a.Slot-b.Slot);
                assert.deepEqual(slot.map(s=>[s.Slot,s.id]),[[0,'minecraft:iron_ore'],[1,'minecraft:coal'],[2,'minecraft:iron_ingot']]);
                const [input,fuel,result]=slot.map(s=>s.Count);
                assert.ok(result>0&&input>0&&input+result===64&&fuel>0&&fuel<64,'Invalid inventory '+pos);
                assert.ok(e.CookTimeTotal===200&&e.CookTime>=0&&e.CookTime<200&&e.BurnTime>=0&&e.BurnTime<=1600);
                const made=result*200+e.CookTime;
                assert.equal(made,(64-fuel)*1600-e.BurnTime+1,'Fuel and progress disagree '+pos);
                min=Math.min(min,made);max=Math.max(max,made);
                output+=result;
                ingots+=result;ore+=input;steps+=made;furnaces++;
            }
            assert.equal(seen.size,report.machinesPerGroup,key+' '+x+','+z);
            groups.push({x,z,count:seen.size,output,minSteps:min,maxSteps:max});
        }
        summary.dimensions[key]=groups;
    }
    assert.equal(furnaces,report.phases.at(-1).count);
    assert.equal(ore+ingots,64*furnaces);
    Object.assign(summary,{furnaces,ingots,ore,steps});
}
function inspectTopology(){
    const ids=new Set();
    for(const [x,expected] of [[-240,17],[-112,0],[16,16]]){
        const chunk=x>>4;
        const cows=(read('','entities',chunk,2)?.Entities??[]).filter(e=>e.Tags?.includes('rf_live'));
        assert.equal(cows.length,expected);
        const bridge=cows.filter(e=>e.Tags.includes('rf_bridge')).length;
        assert.equal(bridge,x===-240?1:0);
        for(const e of cows){
            assert.equal(e.id,'minecraft:cow');
            assert.ok(e.Health>0&&!e.NoAI&&Array.isArray(e.UUID));
            assert.equal(Math.floor(e.Pos[0]/16),chunk);
            assert.equal(Math.floor(e.Pos[2]/16),2);
            ids.add(JSON.stringify(e.UUID));
        }
        summary.dimensions[x+',32']={living:cows.length,bridge};
    }
    assert.equal(ids.size,33);
    summary.unique=ids.size;
}
if(mode==='topology')inspectTopology();
else if(mode==='machines')inspectMachines();
else if(mode==='remote')inspectRemote();
else if(['regional','live','isolation','crossover'].includes(mode))inspectRegions();
else inspectArena();
if(mode!=='inspect'){
    summary.files=readFiles.size;
    summary.passed=true;
    fs.writeFileSync(path.join(root,'test-results',world+'-anvil.json'),JSON.stringify(summary,null,2)+'\n');
    console.log('PASS',world,summary.files,'region/entity files',JSON.stringify(summary.dimensions));
}

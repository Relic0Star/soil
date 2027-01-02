// Generate the same sections on a clean Forge server and in each engine
// policy. Compare the actual persisted palette order and packed longs after
// both a first save and a second load, mutation and save.
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import {lab,nums} from './lab.mjs';
import {openTestSave} from './anvil.mjs';

const [folder,profile,mode='auto']=process.argv.slice(2);
assert.ok(['auto','disabled','baseline','guard','uniform','mixed'].includes(mode));
const single=mode==='auto'||mode==='uniform';
const encode=mode==='auto'||mode==='mixed';
const root=fs.realpathSync(folder);
const {session,results,save}=lab(root,profile,mode,'packing');
if(mode!=='baseline'){
    assert.ok(results.mods.includes('regionforge-1.20.1-0.5.9.jar'));
    assert.equal(results.mods.length>1,mode==='guard');
    if(['disabled','uniform','mixed'].includes(mode)){
        assert.ok(results.policy.includes('uniform-section-writes='+single));
        assert.ok(results.policy.includes('mixed-section-writes='+encode));
    }
}else assert.deepEqual(results.mods,[]);
const sites=[[-384,-384],[384,-384],[-384,384],[384,384]];
const place=[],check=[];
const colors='white orange magenta light_blue yellow lime pink gray light_gray cyan purple blue brown green red black'.split(' ');
const variants=['wool','terracotta','concrete','stained_glass','glazed_terracotta'].flatMap(type=>colors.map(c=>c+'_'+type));
for(const [x,z] of sites){
    // Complete stone, a property-bearing uniform section, one different
    // first cell, one different last cell and a palette spanning seven bits.
    for(const [y,id] of [[32,'stone'],[48,'oak_log[axis=x]'],[64,'gold_block'],[80,'dirt']]){
        place.push('fill '+[x,y,z,x+15,y+15,z+15,id].join(' '));
        check.push([x+7,y+7,z+7,id]);
    }
    for(const row of [[x,64,z,'iron_block'],[x+15,95,z+15,'diamond_block']]){
        place.push('setblock '+row.join(' '));check.push(row);
    }
    for(const [i,id] of variants.entries()){
        const row=[x+i%16,100,z+Math.floor(i/16),id];
        place.push('setblock '+row.join(' '));
        check.push(row);
    }
    // An unused entry in a palette is a conservative fallback.
    for(const id of ['magenta_concrete','air'])place.push('setblock '+[x+4,123,z+4,id].join(' '));
    check.push([x+4,123,z+4,'air']);
}
const verify=[];
for(let i=0;i<check.length;i+=10)verify.push('execute '+
    check.slice(i,i+10).map(v=>'if block '+v.join(' ')).join(' ')+' run say SOIL_SECTION_'+i+'_OK');
function disk(){
    const {read}=openTestSave(root,results.world);
    const sections=[];
    for(const [x,z] of sites){
        const chunk=read('','region',x>>4,z>>4);
        assert.equal(chunk.Status,'minecraft:full');
        assert.deepEqual([chunk.xPos,chunk.zPos],[x>>4,z>>4]);
        const saved=chunk.sections.filter(v=>v.block_states).sort((a,b)=>a.Y-b.Y);
        assert.deepEqual(saved.map(v=>v.Y),Array.from({length:24},(_,i)=>i-4));
        for(const {Y,block_states:state} of saved){
            const {palette,data}=state;
            assert.ok(Array.isArray(palette)&&palette.length>0);
            if(palette.length===1)assert.equal(data,undefined);
            else assert.ok(Array.isArray(data)&&data.length>0);
            if(Y===2)assert.deepEqual(palette,[{Name:'minecraft:stone'}]);
            if(Y===3)assert.deepEqual(palette,[{Name:'minecraft:oak_log',Properties:{axis:'x'}}]);
            if(Y===4||Y===5)assert.equal(palette.length,2);
            if(Y===6)assert.equal(palette.length,81);
            if(Y===7)assert.deepEqual(palette,[{Name:'minecraft:air'}]);
            sections.push([x,z,Y,palette.map(({Name,Properties})=>[Name,Object.entries(Properties??{}).sort()]),data??null]);
        }
    }
    assert.equal(sections.length,96);
    return {sections:sections.length,sha256:crypto.createHash('sha256').update(JSON.stringify(sections)).digest('hex')};
}
for(let pass=0;pass<2;pass++){
    await session(async({batch,until,n})=>{
        const tickets=what=>sites.map(([x,z])=>'forceload '+what+' '+x+' '+z);
        await batch(tickets('add'));
        const queries=sites.map(([x,z],i)=>'execute if loaded '+x+' 80 '+z+' run say LOADED_'+i+'_OK');
        await until(queries,s=>sites.every((_,i)=>s.includes('[Server] LOADED_'+i+'_OK')));
        const state=async active=>{
            const text=await batch('regionforge packing');
            assert.ok(text.includes('packing active='+(single&&active)+' '),'unexpected uniform encoding mode');
            assert.ok(text.includes('encoding='+(encode&&active)+' '),'unexpected mixed encoding mode');
            const {uniform,mixed,converted,compacted}=nums(text);
            assert.ok(Number.isSafeInteger(converted)&&Number.isSafeInteger(compacted));
            assert.ok(Number.isSafeInteger(uniform)&&Number.isSafeInteger(mixed));
            return {uniform,mixed,converted,compacted};
        };
        if(single||encode)for(const step of ['safe','off','auto']){
            await batch('regionforge '+step);
            await state(step==='auto');
        }
        if(!n)for(let i=0;i<place.length;i+=32)await batch(place.slice(i,i+32));
        else for(const [x,z] of sites)await batch(['stone','air'].map(id=>'setblock '+[x+5,217,z+4,id].join(' ')));
        const reply=await batch(verify);
        for(let i=0;i<verify.length;i++)assert.ok(reply.includes('[Server] SOIL_SECTION_'+(i*10)+'_OK'),'block check '+i);
        const log=await batch('save-all flush');
        assert.ok(log.includes('Saved the game'));
        const counters=mode==='baseline'?undefined:await state(true);
        if(counters){
            if(single)assert.ok(counters.uniform>0&&counters.mixed>=12,JSON.stringify(counters));
            else assert.equal(counters.uniform+counters.mixed,0);
            if(encode)assert.ok(counters.converted>=12&&counters.compacted>=8,JSON.stringify(counters));
            else assert.equal(counters.converted+counters.compacted,0);
        }
        await batch(tickets('remove'));
        return {restart:!!n,verified:check.length,counters};
    });
    const row=results.runs.at(-1);
    row.disk=disk();
    console.log('packing',mode,pass,JSON.stringify(row));
}
assert.equal(results.runs[0].disk.sha256,results.runs[1].disk.sha256);
save();

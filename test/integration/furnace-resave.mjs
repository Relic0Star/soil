// Read Anvil only after stop. The probe uses the server's I/O queue while the world is live.
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {openTestSave} from './anvil.mjs';
import {checkFixture} from './forge-matrix.mjs';
import {lab,nums} from './lab.mjs';
import {savedBlock} from './saved-block.mjs';
import {preflight} from './test-policy.mjs';

const [dir,tag,mode,...extra]=process.argv.slice(2);
assert.ok(dir && /^[a-z0-9-]{1,30}$/.test(tag??'') && ['baseline','auto','probe'].includes(mode) && !extra.length,
    'node test/integration/furnace-resave.mjs <clean|v2-main|v2-probe> <new tag> baseline|auto|probe');
const root=fs.realpathSync(dir), core='regionforge-1.20.1-0.5.9.jar', helper='regionforgeprobe.jar';
const probe=mode==='probe', auto=mode!=='baseline', jars=probe?[core,helper]:auto?[core]:[];
const expected=Object.fromEntries(jars.map(jar=>[jar,createHash('sha256')
    .update(fs.readFileSync(new URL('../../build/'+jar,import.meta.url))).digest('hex')]));
function check(){
    preflight(root);
    assert.deepEqual(checkFixture(root,probe?'v2-probe':'v2-main',core,helper),expected);
}
function file(name){
    const p=path.join(root,name),s=fs.lstatSync(p);
    assert.ok(s.isFile() && s.nlink===1 && fs.realpathSync(p)===p,name);
    return p;
}
file('.regionforge-test-only');
check();
const props=fs.readFileSync(file('server.properties')), eula=fs.readFileSync(file('eula.txt'));
const where='386 80 386', inspect='data get block '+where, time='time query gametime';
const loaded='execute if loaded '+where+' run say RF_OVEN_READY';
const progress=s=>Number(s.match(/\bCookTime: (\d+)s?\b/)?.[1]);
async function checkpoint({batch,wait,text},previous){
    const from=text().length;
    const out=await batch([time,inspect,...(auto?['regionforge status']:[]),'save-all flush',...(probe?['rfpulse resave']:[]),time]);
    const times=[...out.matchAll(/The time is (\d+)/g)].map(m=>Number(m[1]));
    assert.ok(times.length===2 && times[0]===times[1] && out.includes('Saved the game'));
    const cook=progress(out), lit=Number(out.match(/\bBurnTime: (\d+)s?\b/)?.[1]);
    assert.ok(cook>=5 && cook<180 && cook+lit===1601);
    assert.match(out,/Slot: 0b, id: "minecraft:iron_ore", Count: 1b/);
    const stats=nums(out);
    if(auto)assert.deepEqual([stats.clockErrors,stats.cookRejected],[0,0]);
    const snapshot={tick:times[0],cook,lit,steps:stats.cookSteps};
    if(previous){
        const advanced=cook-previous.cook;
        assert.ok(advanced>=16 && snapshot.tick-previous.tick>=advanced);
        if(auto)assert.ok(snapshot.steps>=previous.steps+16,'regional cooking did not advance');
        if(probe)assert.equal(snapshot.steps-previous.steps,advanced,'mixed native and regional steps');
    }
    if(probe){
        console.log('RF_RESAVE_SAMPLE',JSON.stringify(snapshot));
        await wait(' RF_READ_DONE',from,4000);
        const rows=text().slice(from).match(/^RF_RESAVE_CHECK .* RF_READ_DONE/gm)??[];
        assert.equal(rows.length,1);
        assert.ok(rows[0].startsWith('RF_RESAVE_CHECK tick='+snapshot.tick+' oven='),rows[0]);
        const b=JSON.parse(rows[0].match(/ oven=(.+) RF_READ_DONE$/)[1]);
        assert.deepEqual([b.id,b.x,b.y,b.z,b.last,b.CookTime,b.BurnTime,b.CookTimeTotal],
            ['minecraft:furnace',386,80,386,snapshot.tick,cook,lit,200]);
        assert.deepEqual(b.Items,[{Slot:0,id:'minecraft:iron_ore',Count:1}]);
        assert.deepEqual(b.RecipesUsed,{});
        snapshot.stored=b;
    }
    return snapshot;
}
async function exercise(context){
    const {batch,until,n}=context;
    if(!n)await batch('forceload add 386 386');
    await until(loaded,s=>s.includes('RF_OVEN_READY'));
    if(n){
        const reopened=progress(await batch(inspect));
        assert.ok(reopened>=fixture.results.runs[0].disk.cook && reopened<200,'progress lost at restart');
        await until(inspect,s=>s.includes('minecraft:iron_ingot'),20000);
        return {reopened};
    }
    try{
        await batch('save-off');
        await batch('setblock '+where+' minecraft:furnace{CookTimeTotal:200,Items:[{Slot:0b,id:"minecraft:iron_ore",Count:1b},{Slot:1b,id:"minecraft:coal",Count:1b}]}');
        await until(inspect,s=>progress(s)>=5);
        const first=await checkpoint(context);
        await until(inspect,s=>progress(s)>=first.cook+16);
        const second=await checkpoint(context,first);
        return {first,second};
    }finally{ await batch('save-on'); }
}
function saved(world,n){
    const c=openTestSave(root,world).read('','region',24,24);
    assert.equal(savedBlock(c,386,80,386).Name,'minecraft:furnace');
    assert.equal(c.block_entities.length,1);
    const [b]=c.block_entities;
    assert.deepEqual([b.id,b.x,b.y,b.z,b.CookTimeTotal],['minecraft:furnace',386,80,386,200]);
    assert.deepEqual(b.Items,[{Slot:n?2:0,id:n?'minecraft:iron_ingot':'minecraft:iron_ore',Count:1}]);
    assert.deepEqual(b.RecipesUsed,n?{'minecraft:iron_ingot_from_smelting_iron_ore':1}:{});
    if(n)assert.equal(b.CookTime,0);
    else assert.equal(b.CookTime+b.BurnTime,1601);
    return {tick:c.LastUpdate[0]*2**32+(c.LastUpdate[1]>>>0),cook:b.CookTime,lit:b.BurnTime};
}
let fixture;
try{
    fixture=lab(root,tag,mode,'furnace-resave');
    for(let n=0;n<2;n++){
        await fixture.session(exercise);
        check();
        const row=fixture.results.runs[n];
        row.disk=saved(fixture.results.world,n);
        if(n)continue;
        const {first,second,disk}=row;
        console.log('RF_RESAVE',JSON.stringify(row));
        assert.ok(disk.tick>=first.tick && disk.cook>=first.cook);
        // The Forge-only run characterizes vanilla saves. Applied regional steps must survive stop.
        if(auto)assert.ok(disk.tick>=second.tick && disk.cook>=second.cook,'normal stop lost applied steps');
    }
}finally{
    fs.writeFileSync(file('server.properties'),props);
    assert.deepEqual(fs.readFileSync(file('server.properties')),props);
    assert.deepEqual(fs.readFileSync(file('eula.txt')),eula);
}
fixture.save();

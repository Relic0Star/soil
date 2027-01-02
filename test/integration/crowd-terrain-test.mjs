import assert from 'node:assert/strict';
import fs from 'node:fs';
import {startFarm} from '../../plugin-bridge/test/farm.mjs';
import {crowdTerrain,createPlatforms,terrainProperties} from './crowd-terrain.mjs';

const fixture=fs.readFileSync(new URL('server.properties',import.meta.url),'utf8').replaceAll('\r\n','\n');
const plan=(type='normal4',route='prepare',layout='soak',mode='auto',current=true)=>
    crowdTerrain(type,route,layout,mode,current);
const flat=plan('flat','cold','chests'),normal=plan(),heavy=plan('normal6','prepare','soak','off');
assert.deepEqual(flat,{terrain:'flat',view:4,floor:-60});
assert.deepEqual(normal,{terrain:'normal',view:4,floor:300});
assert.deepEqual(heavy,{terrain:'normal',view:6,floor:300});
assert.equal(terrainProperties(fixture,flat),fixture);
const text=terrainProperties(fixture,heavy);
for(const key of ['view-distance=6','simulation-distance=6','level-type=minecraft\\:normal',
    'server-ip=127.0.0.1','server-port=0','sync-chunk-writes=true','online-mode=true',
    'generate-structures=true','spawn-npcs=true','level-seed=84570031'])assert.ok(text.split('\n').includes(key),key);
assert.ok(!text.includes('generator-settings='));
for(const args of [['other'],['normal4','cold'],['normal6','warm'],['normal4','prepare','barrels'],
    ['normal6','prepare','soak','safe'],['normal4','prepare','soak','auto',false]]){
    assert.throws(()=>plan(...args),assert.AssertionError);
}
for(const key of ['view-distance=4','simulation-distance=4','generate-structures=false','level-type=minecraft\\:flat']){
    assert.throws(()=>terrainProperties(fixture.replace(key,'unknown'),normal),assert.AssertionError);
}
const sites=[[0,0],[320,640]];
const calls=[];
function responses(...commands){
    calls.push(commands);
    return commands.map(c=>c.match(/ run say (SOIL_PLATFORM_\S+)$/)?.[1])
        .filter(Boolean).map(v=>'[Server] '+v).join('\n');
}
await createPlatforms(sites,responses);
assert.equal(calls.length,3);
assert.deepEqual(calls[0],['fill -16 300 -1 12 308 20 minecraft:air','fill -16 299 -1 12 299 20 minecraft:stone']);
assert.equal(calls[1][1],'fill 304 299 639 332 299 660 minecraft:stone');
assert.equal(new Set(calls[2]).size,10);
for(const bad of [()=>'',()=>'position is not loaded',(...args)=>responses(...args).replace('SOIL_PLATFORM_1_0_OK','SOIL_PLATFORM_0_0_OK')]){
    await assert.rejects(createPlatforms(sites,bad),assert.AssertionError);
}
const stop=new Error('inspected');
for(const floor of [-60,300]){
    let setup;
    await assert.rejects(startFarm(8,(...lines)=>{setup=lines;throw stop},'soak',floor),e=>e===stop);
    assert.ok(setup.some(s=>s.startsWith('summon minecraft:cow -5.5 '+floor+' 10.5 ')));
    assert.ok(setup.includes('setblock -12 '+(floor+6)+' 5 minecraft:hopper[facing=down]'));
    assert.equal(setup.filter(s=>s.includes('minecraft:hopper[')).length,16);
}
await assert.rejects(startFarm(8,()=>{throw stop},'soak',301),assert.AssertionError);
console.log('PASS flat and normal terrain, view 4/6, unique floor confirmations and two farm elevations');

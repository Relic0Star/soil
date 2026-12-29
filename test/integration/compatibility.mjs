// Verify independent, fail-closed compatibility decisions against real Forge JARs.
import {lab,nums} from './lab.mjs';
import assert from 'node:assert/strict';
const [root,tag,mode]=process.argv.slice(2);
assert.ok(['utility','utility-strict','utility-extra','scoped'].includes(mode));
const {session,save,results}=lab(root,tag,mode,'features');
const furnace=mode==='utility',campfire=furnace||mode==='scoped';
const expected=mode==='utility'?'utility':mode==='utility-extra'?'mismatch':'strict';
const inspect=['regionforge compat','regionforge status'];
const on=(out,name,value)=>assert.ok(new RegExp('\\b'+name+'='+value+'\\b').test(out),
    'Expected '+name+'='+value+'\n'+out.split(/\r?\n/).filter(l=>l.includes(name+'=')).join('\n'));
const review=out=>{
    for(const flag of ['machines','entities','fastTracking','parallelHoppers','scheduledCallbacks','randomTicks','independentMerges'])
        on(out,flag,false);
    on(out,'dimensions','unreviewed-mods');
    on(out,'liveGuard','unreviewed-mods');
    on(out,'compatProfile',expected);
    on(out,'forgeModSet','extended');
    for(const hook of ['pageHook','trackingHook','vanillaOptimizations'])on(out,hook,false);
    on(out,'independentFurnaces',furnace);
    on(out,'campfireClocks',campfire);
    on(out,'playerClocks',true);
    const checks=Object.fromEntries([...out.matchAll(/feature=(\w+) blockedBy=(\S+)/g)].map(m=>[m[1],m[2]]));
    assert.equal(Object.keys(checks).length,8);
    for(const [key,value] of Object.entries(checks)) {
        const clear=(key==='campfires'&&campfire)||(key==='furnaces'&&furnace);
        assert.equal(value==='clear',clear,key+' '+value);
        if(mode==='utility-extra')assert.deepEqual(value.split(',').sort(),
            ['clumps','ferritecore','jade','mixinextras','modernfix']);
    }
    return checks;
};
const load='execute if loaded 388 80 388 run say RF_FEATURE_READY';
const oven='388 80 388',fire='390 80 388';
const query=['data get block '+oven,'data get block '+fire+' CookingTimes[0]','regionforge status'];
const read=out=>{
    const m=out.match(/CookTime: (\d+)/),f=out.match(/has the following block data: (\d+)/);
    assert.ok(m&&f,out.slice(0,480));
    return {oven:Number(m[1]),fire:Number(f[1]),stats:nums(out)};
};
await session(async({batch,until,text})=>{
    assert.match(text(),/bootMixins=MODDED vanillaHooksSkipped=22\b/);
    const checks=review(await batch(inspect));
    await batch('forceload add 384 384');
    await until(load,s=>s.includes('[Server] RF_FEATURE_READY'));
    await batch(['fill 384 79 384 399 79 399 minecraft:stone',
      'setblock '+oven+' minecraft:furnace{CookTimeTotal:200,Items:[{Slot:0b,id:"minecraft:iron_ore",Count:1b},{Slot:1b,id:"minecraft:coal",Count:1b}]}',
      'setblock '+fire+' minecraft:campfire[lit=true]{CookingTimes:[I;1,0,0,0],CookingTotalTimes:[I;600,0,0,0],Items:[{Slot:0b,Count:1b,id:"minecraft:beef"}]}']);
    const mid=read(await until(query,out=>read(out).oven>=20&&read(out).fire>=20));
    assert.equal(mid.stats.cookSteps>0,furnace);
    assert.equal(mid.stats.campfireSteps>0,campfire);
    assert.equal(mid.stats.joinedMachineTicks,0);
    assert.equal(mid.stats.hopperTicks,0);
    const safe=await batch(['regionforge safe',...inspect]);
    on(safe,'independentFurnaces',false);
    on(safe,'campfireClocks',false);
    const plain=read(await until(query,out=>read(out).oven>=mid.oven+6));
    assert.ok(plain.fire>mid.fire);
    assert.equal(plain.stats.campfireActive,0);
    const off=await batch('regionforge off');
    on(off,'playerClocks',false);
    on(off,'campfireClocks',false);
    await batch('regionforge auto');
    review(await batch(inspect));
    const last=read(await until(query,s=>read(s).oven>=plain.oven+10));
    assert.equal(last.stats.cookSteps>plain.stats.cookSteps,furnace);
    assert.equal(last.stats.campfireSteps>plain.stats.campfireSteps,campfire);
    assert.equal(last.stats.clockErrors+last.stats.residentErrors,0);
    console.log('PASS scoped activation, strict guards and safe/off/auto',mode,last.stats.cookSteps,last.stats.campfireSteps);
    return {checks,profile:expected,furnace,campfire,oven:last.oven,fire:last.fire,cookSteps:last.stats.cookSteps,
       campfireSteps:last.stats.campfireSteps,liveTicks:last.stats.animalTicks,joined:last.stats.joinedMachineTicks};
});
await session(async({batch,until,text})=>{
    assert.match(text(),/bootMixins=MODDED vanillaHooksSkipped=22\b/);
    review(await batch(inspect));
    await until(load,s=>s.includes('[Server] RF_FEATURE_READY'));
    const first=read(await batch(query));
    assert.ok(first.oven>=results.runs[0].oven&&first.fire>=results.runs[0].fire);
    await batch(['data merge block '+oven+' {CookTime:184s}','data merge block '+fire+' {CookingTimes:[I;582,0,0,0]}']);
    const out=await until(['data get block '+oven,'data get block '+fire+' Items',
       'execute if entity @e[type=item,nbt={Item:{id:"minecraft:cooked_beef",Count:1b}}] run say RF_COOKED',
       'regionforge status'],s=>s.includes('[Server] RF_COOKED')&&s.includes('minecraft:iron_ingot'),6500);
    assert.match(out,/block data: \[\]/);
    assert.doesNotMatch(out,/minecraft:iron_ore/);
    assert.match(out,/Slot: 2b, id: "minecraft:iron_ingot"|id: "minecraft:iron_ingot".*Slot: 2b/);
    const c=nums(out);
    assert.equal(c.clockErrors+c.residentErrors,0);
    return {oven:first.oven,fire:first.fire,ironIngot:true,cookedBeef:true};
});
save();

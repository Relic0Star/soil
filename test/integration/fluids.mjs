// Use the same fire and fall checks in stock Forge, the guarded and disabled
// configurations, and both sides of two in-process mode changes.
import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';
const [root,profile,mode='auto']=process.argv.slice(2);
assert.ok(['auto','guard','disabled','baseline'].includes(mode));
const {session,save}=lab(root,profile,mode,'fluids');
await session(async ({batch,until})=>{
    const pens=[[-384,-384],[384,-384],[-384,384],[384,384]];
    const at=(x,z,y=101)=>[x,y,z].join(' ');
    const status=async()=>mode==='baseline'?'':await batch('regionforge status');
    const rounds=[];
    await batch(['gamerule doMobLoot false','gamerule mobGriefing false','weather clear',
        'scoreboard objectives add flame dummy','scoreboard objectives add fall dummy',
        ...pens.map(([x,z])=>'forceload add '+x+' '+z+' '+(x+31)+' '+(z+31))]);
    const loaded=pens.flatMap(([x,z])=>[0,31].map(i=>'execute if loaded '+at(x+i,z+i)+' run say RF_ROOM'));
    await until(loaded,s=>(s.match(/RF_ROOM/g)||[]).length===8);
    const terrain=[],herd=[],sample=[];
    for(const [x,z] of pens){
        terrain.push('fill '+at(x,z,100)+' '+at(x+31,z+31,100)+' stone',
                     'fill '+at(x,z)+' '+at(x+31,z+31,105)+' air');
        for(const [dx,block] of [[8,'water'],[13,'water'],[18,'oak_slab[type=bottom,waterlogged=true]'],[23,'lava']]){
            terrain.push('fill '+at(x+dx-1,z+19)+' '+at(x+dx+1,z+21)+' stone',
                         'setblock '+at(x+dx,z+20)+' '+block);
        }
        const cow=(tag,dx,dz,y,nbt)=>'summon cow '+at(x+dx+0.5,z+dz+0.5,y)+
            ' {NoAI:1b,NoGravity:1b,PersistenceRequired:1b,Tags:["rf_fluids","'+tag+'"],'+nbt+'}';
        for(let i=0;i<6;i++)herd.push(cow('air',4+i*3,5,101,'Age:18000'));
        for(const [tag,dx,y] of [['dry',3,101],['wet',13,101],['slab',18,101.5],['hot',23,101]]){
            sample.push(cow(tag,dx,20,y,tag==='hot'?'Invulnerable:1b':'Fire:300s,FallDistance:6.0f'));
        }
    }
    await batch(terrain);
    // A wet animal must extinguish and reset its fall distance. The same
    // burning animal on dry ground must retain both before being moved.
    const checks=(moved)=>[
        'execute as @e[tag=rf_fluids] store result score @s flame run data get entity @s Fire',
        'execute as @e[tag=rf_fluids] store result score @s fall run data get entity @s FallDistance 100',
        'execute as @e[tag=air] if score @s flame matches ..0 run say AIR_OK',
        'execute as @e[tag=dry] '+(moved?'if score @s flame matches ..0 if score @s fall matches 0':
            'if score @s flame matches 1..299 if score @s fall matches 600')+' run say DRY_OK',
        'execute as @e[tag=wet] if score @s flame matches ..0 if score @s fall matches 0 run say WET_OK',
        'execute as @e[tag=slab] if score @s flame matches ..0 if score @s fall matches 0 run say SLAB_OK',
        'execute as @e[tag=hot] if score @s flame matches 1.. run say HOT_OK'];
    const inspect=async moved=>{
        const values={};
        await until(checks(moved),s=>['AIR','DRY','WET','SLAB','HOT'].every(tag=>{
            const n=s.split('] '+tag+'_OK').length-1;
            values[tag]=n;
            return n===(tag==='AIR'?24:4);
        }),6000);
        return values;
    };
    for(const policy of (mode==='auto'?['auto','safe','off','auto']:['auto'])){
        if(mode==='auto')await batch('regionforge '+policy);
        const on=mode==='auto'&&policy==='auto';
        const start=await status(),a=nums(start);
        if(mode!=='baseline')assert.ok(start.includes('fluidFinish='+on+' '));
        await batch([...herd,...sample]);
        const before=await inspect(false);
        await batch('execute as @e[tag=dry] at @s run tp @s ~5 ~ ~');
        const after=await inspect(true);
        const row={policy,before,after};
        if(mode!=='baseline'){
            const end=await status(),b=nums(end);
            assert.ok(end.includes('fluidFinish='+on+' '));
            for(const name of ['dryFinishes','regionalDry','animalTicks']){
                row[name]=b[name]-a[name];
                assert.ok(Number.isSafeInteger(row[name])&&row[name]>=0,name);
            }
            assert.ok(row.regionalDry<=row.dryFinishes);
            assert.equal(row.animalTicks>0,policy==='auto'&&mode!=='guard');
            if(on)assert.ok(row.regionalDry>=24);
            else assert.equal(row.dryFinishes,0);
            assert.equal(b.errors+b.clockErrors+b.decodeErrors,0);
        }
        rounds.push(row);
        console.log('fluids',JSON.stringify(row));
        await batch('kill @e[tag=rf_fluids]');
        await until('execute unless entity @e[tag=rf_fluids] run say RF_CLEAR',s=>s.includes('[Server] RF_CLEAR'));
    }
    return {rounds};
});
save();

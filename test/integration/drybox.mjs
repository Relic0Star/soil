// Introduce fluids into previously dry sections without moving the targets.
// Include water just across each exclusive upper bound and in a second chunk.
import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';
const [root,profile,mode='auto']=process.argv.slice(2);
assert.ok(['auto','guard','disabled','baseline'].includes(mode));
const {session,save}=lab(root,profile,mode,'drybox');
await session(async ({batch,until})=>{
    const pens=[[-384,-384],[384,-384],[-384,384],[384,384]];
    const at=(x,y,z)=>[x,y,z].join(' ');
    const status=async()=>mode==='baseline'?'':await batch('regionforge status');
    await batch(['weather clear','gamerule doMobLoot false','gamerule mobGriefing false',
        'scoreboard objectives add flame dummy','scoreboard objectives add fall dummy',
        ...pens.map(([x,z])=>'forceload add '+x+' '+z+' '+(x+31)+' '+(z+15))]);
    const loaded=pens.flatMap(([x,z])=>[0,16].map(i=>'execute if loaded '+at(x+i,96,z)+' run say RF_READY'));
    await until(loaded,s=>(s.match(/\[Server\] RF_READY/g)||[]).length===8);
    const floors=[],herd=[],targets=[],add=[],remove=[];
    // Keep the foot cell fluid-free. If water from y=96 could fall to y=95,
    // a scan missing the upper section would pass, and the next policy
    // could start with a wet animal. A structure void has no collision.
    const verifyTop = async wet => {
        const queries=pens.map(([x,z])=>'execute if block '+at(x+24,95,z+7)+' minecraft:structure_void if block '+
            at(x+24,96,z+7)+(wet?' minecraft:water[level=0]':' minecraft:air')+' run say RF_TOP_CELL');
        const actual=(await batch(queries)).split('[Server] RF_TOP_CELL').length-1;
        assert.equal(actual,pens.length,'upper-section sources must be isolated');
        return actual;
    };
    for(const [x,z] of pens){
        floors.push('fill '+at(x,94,z)+' '+at(x+31,94,z+15)+' stone',
                    'fill '+at(x,95,z)+' '+at(x+31,103,z+15)+' air');
        floors.push('setblock '+at(x+24,95,z+7)+' minecraft:structure_void');
        for(const dx of [2,5,8,11])for(const dz of [3,11]){
            herd.push('summon cow '+at(x+dx+.5,95,z+dz+.5)+
                ' {NoAI:1b,NoGravity:1b,PersistenceRequired:1b,Age:18000,Tags:["rf_dry","control"]}');
        }
        for(const [tag,dx,offset,dy,block] of [
            ['feet',20,.5,95,'water'],['top',24,.5,96,'water'],
            ['edge',16,0,95,'water'],['slab',28,.5,95,'oak_slab[type=bottom,waterlogged=true]']]){
            const source=at(x+dx,dy,z+7);
            floors.push('fill '+at(x+dx-1,dy,z+6)+' '+at(x+dx+1,dy,z+8)+' stone','setblock '+source+' air');
            targets.push('summon cow '+at(x+dx+offset,tag==='slab'?95.5:95,z+7.5)+
                ' {NoAI:1b,NoGravity:1b,PersistenceRequired:1b,Fire:500s,FallDistance:7.0f,Tags:["rf_dry","'+tag+'"]}');
            add.push('setblock '+source+' '+block);
            remove.push('setblock '+source+' air');
        }
    }
    await batch(floors);
    const check=async wet=>{
        const tags=['feet','top','edge','slab'];
        const flags=wet?'if score @s flame matches ..0 if score @s fall matches 0':'if score @s flame matches 1..499 if score @s fall matches 700';
        const query=['execute as @e[tag=rf_dry] store result score @s flame run data get entity @s Fire',
            'execute as @e[tag=rf_dry] store result score @s fall run data get entity @s FallDistance 100',
            ...tags.map(tag=>'execute as @e[tag='+tag+'] '+flags+' run say RF_DRY_'+tag),
            'execute as @e[tag=control] if score @s flame matches ..0 run say RF_DRY_control'];
        const sizes={};
        await until(query,s=>[...tags,'control'].every(tag=>{
            sizes[tag]=s.split('] RF_DRY_'+tag).length-1;
            return sizes[tag]===(tag==='control'?32:4);
        }),6500);
        return sizes;
    };
    const rounds=[];
    for(const policy of mode==='auto'?['auto','safe','off','auto']:['auto']){
        if(mode==='auto')await batch('regionforge '+policy);
        const on=mode==='auto'&&policy==='auto';
        const start=await status(),a=nums(start);
        if(mode!=='baseline')assert.ok(start.includes('drySections='+on+' '));
        const topDry=await verifyTop(false);
        await batch([...herd,...targets]);
        const before=await check(false);
        if(on)await until('regionforge status',s=>nums(s).dryRegional-a.dryRegional>=32,8000);
        const middle=nums(await status());
        await batch(add);
        const after=await check(true);
        const topWet=await verifyTop(true);
        const row={policy,before,after,topDry,topWet};
        if(mode!=='baseline'){
            const end=await status(),b=nums(end);
            assert.ok(end.includes('drySections='+on+' ')&&end.includes('dryHealthy=true '));
            row.checked=b.dryChecked;
            for(const key of ['dryVolumes','dryRegional','dryFallback','dryBlocks','animalTicks']){
                row[key]=b[key]-a[key];assert.ok(Number.isSafeInteger(row[key])&&row[key]>=0,key);
            }
            row.wetFallback=b.dryFallback-middle.dryFallback;
            assert.ok(row.dryRegional<=row.dryVolumes&&row.dryBlocks>=row.dryVolumes&&row.dryBlocks<=row.dryVolumes*36);
            assert.equal(row.animalTicks>0,policy==='auto'&&mode!=='guard');
            if(on)assert.ok(row.checked===128&&row.wetFallback>=16);
            else assert.equal(row.dryVolumes+row.dryFallback+row.checked-a.dryChecked,0);
            assert.equal(b.errors+b.decodeErrors+b.clockErrors,0);
        }
        rounds.push(row);
        console.log('drybox',JSON.stringify(row));
        await batch('kill @e[tag=rf_dry]');
        await until('execute unless entity @e[tag=rf_dry] run say RF_CLEAR',s=>s.includes('[Server] RF_CLEAR'));
        await batch(remove);
    }
    return {rounds};
});
save();

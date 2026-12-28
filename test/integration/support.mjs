// Four distant pens. One chunk has only full cubes. The next includes
// partial and overheight shapes. Check the contact height before and after
// removing a block directly below a stationary animal.
import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';
const [root,profile,mode='auto']=process.argv.slice(2);
assert.ok(['auto','guard','disabled','baseline'].includes(mode));
const {session,save}=lab(root,profile,mode,'support');
await session(async ({batch,until})=>{
    const pens=[[-384,-384],[384,-384],[-384,384],[384,384]];
    const at=(x,y,z)=>[x,y,z].join(' ');
    const status=async()=>mode==='baseline'?'':await batch('regionforge status');
    await batch(['gamerule doMobLoot false','gamerule mobGriefing false','weather clear',
        'scoreboard objectives add height dummy',
        ...pens.map(([x,z])=>'forceload add '+x+' '+z+' '+(x+31)+' '+(z+15))]);
    const loaded=pens.flatMap(([x,z])=>[0,16].map(i=>'execute if loaded '+at(x+i,96,z)+' run say RF_ROOM'));
    await until(loaded,s=>(s.match(/RF_ROOM/g)||[]).length===8);
    const platforms=[],animals=[],drop=[],restore=[];
    for(const [x,z] of pens){
        platforms.push('fill '+at(x,95,z)+' '+at(x+31,96,z+15)+' stone',
            'fill '+at(x,97,z)+' '+at(x+31,104,z+15)+' air',
            'fill '+at(x+1,96,z+1)+' '+at(x+14,96,z+6)+' grass_block',
            'setblock '+at(x+20,97,z+8)+' oak_slab[type=bottom]',
            'setblock '+at(x+25,97,z+8)+' oak_fence');
        // NoAI suppresses travel and gravity too. Keep AI active and set
        // only the base walking speed to zero so the animal actually lands.
        const cow=(tag,dx,dz)=>'summon cow '+at((x+dx).toFixed(3),99,(z+dz).toFixed(3))+
            ' {Attributes:[{Name:"minecraft:generic.movement_speed",Base:0.0d}],PersistenceRequired:1b,Age:18000,Tags:["rf_support","'+tag+'"]}';
        for(const dx of [2.5,5.5,8.5,11.5])for(const dz of [2.5,5.5])animals.push(cow('plain',dx,dz));
        animals.push(cow('equal',4,10),cow('drop',10.5,10.5),cow('edge',16,8),
                     cow('slab',20.5,8.5),cow('fence',25.5,8.5));
        drop.push('setblock '+at(x+10,96,z+10)+' air');
        restore.push('setblock '+at(x+10,96,z+10)+' stone');
    }
    await batch(platforms);
    const inspect=async lowered=>{
        const want={plain:97000,equal:97000,drop:lowered?96000:97000,edge:97000,slab:97500,fence:98500};
        const expected=Object.keys(want);
        const commands=['execute as @e[tag=rf_support] store result score @s height run data get entity @s Pos[1] 1000',
            ...expected.map(k=>'execute as @e[tag='+k+',nbt={OnGround:1b}] if score @s height matches '+want[k]+' run say RF_OK_'+k)];
        const observed={};
        await until(commands,s=>expected.every(k=>{
            const n=s.split('] RF_OK_'+k).length-1;
            observed[k]=n;
            return n===(k==='plain'?32:4);
        }),9000);
        return {observed,height:want};
    };
    const rounds=[];
    for(const policy of mode==='auto'?['auto','safe','off','auto']:['auto']){
        if(mode==='auto')await batch('regionforge '+policy);
        const enabled=mode==='auto'&&policy==='auto';
        const raw=await status(),a=nums(raw);
        if(mode!=='baseline')assert.ok(raw.includes('supportLookup='+enabled+' '));
        await batch(animals);
        const before=await inspect(false);
        await batch(drop);
        const after=await inspect(true);
        const row={policy,before,after};
        if(mode!=='baseline'){
            const end=enabled?await until('regionforge status',s=>
                nums(s).supportRegional-a.supportRegional>=32&&nums(s).supportFallback>a.supportFallback,8000):await status();
            const b=nums(end);
            assert.ok(end.includes('supportLookup='+enabled+' ')&&end.includes('supportHealthy=true '));
            row.checked=b.supportVerified;
            for(const key of ['supportFast','supportRegional','supportFallback','animalTicks']){
                row[key]=b[key]-a[key];
                assert.ok(Number.isSafeInteger(row[key])&&row[key]>=0,key);
            }
            assert.equal(b.errors+b.decodeErrors+b.clockErrors,0);
            assert.equal(row.animalTicks>0,policy==='auto'&&mode!=='guard');
            assert.ok(row.supportRegional<=row.supportFast);
            if(enabled)assert.equal(row.checked,128);
            else assert.equal(row.supportFast+row.supportFallback+row.checked-a.supportVerified,0);
        }
        console.log('support',JSON.stringify(row));
        rounds.push(row);
        await batch('kill @e[tag=rf_support]');
        await until('execute unless entity @e[tag=rf_support] run say RF_CLEAR',s=>s.includes('[Server] RF_CLEAR'));
        await batch(restore);
    }
    return {rounds};
});
save();

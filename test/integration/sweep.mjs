// Run real Entity.move calls. Match each individual landing and lateral
// stop, including exact edge contacts and non-cubic fallback shapes.
import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';
const [root,profile,mode='auto']=process.argv.slice(2);
assert.ok(['auto','guard','disabled','baseline'].includes(mode));
const {session,save}=lab(root,profile,mode,'sweep');
await session(async ({batch,until,delay})=>{
    const pens=[[-384,-384],[384,-384],[-384,384],[384,384]];
    const at=(x,y,z)=>[x,y,z].join(' ');
    const status=async()=>mode==='baseline'?'':await batch('regionforge status');
    await batch(['gamerule doMobLoot false','gamerule mobGriefing false','weather clear',
        ...pens.map(([x,z])=>'forceload add '+x+' '+z+' '+(x+31)+' '+(z+31))]);
    const loaded=pens.flatMap(([x,z])=>[0,16].flatMap(i=>[0,16].map(j=>'execute if loaded '+at(x+i,96,z+j)+' run say RF_ROOM')));
    await until(loaded,s=>(s.match(/\[Server\] RF_ROOM/g)||[]).length===16);
    const platforms=[],animals=[],checks=[],counts={};
    for(const [x,z] of pens){
        platforms.push('fill '+at(x,95,z)+' '+at(x+31,96,z+31)+' stone',
            'fill '+at(x,97,z)+' '+at(x+31,104,z+31)+' air',
            'fill '+at(x+1,96,z+1)+' '+at(x+14,96,z+13)+' grass_block',
            'fill '+at(x+6,97,z+1)+' '+at(x+6,101,z+14)+' stone',
            'fill '+at(x+1,97,z+22)+' '+at(x+14,101,z+22)+' stone',
            'setblock '+at(x+20,97,z+8)+' oak_slab[type=bottom]',
            'setblock '+at(x+25,97,z+8)+' oak_fence',
            'setblock '+at(x+20,97,z+12)+' oak_trapdoor[half=bottom,open=false]');
        const cow=(tag,dx,dz,sx,sz,tx,tz,ty=97)=>{
            const id='sw'+animals.length;
            counts[tag]=(counts[tag]||0)+1;
            animals.push('summon cow '+at((x+dx).toFixed(3),99,(z+dz).toFixed(3))+
                ' {Motion:['+sx+'d,0.0d,'+sz+'d],Attributes:[{Name:"minecraft:generic.movement_speed",Base:0.0d}],PersistenceRequired:1b,Age:18000,Tags:["rf_sweep","'+id+'"]}');
            checks.push('execute positioned '+at((x+tx).toFixed(3),ty,(z+tz).toFixed(3))+' if entity @e[tag='+id+',nbt={OnGround:1b},distance=..0.003] run say RF_STOP_'+id);
        };
        for(const side of [2.5,5.5,8.5,11.5]){
            cow('east',4.875,side,1.05,0,5.55,side);
            cow('west',8.125,side,-1.05,0,7.45,side);
            cow('south',side,20.875,0,1.05,side,21.55);
            cow('north',side,24.125,0,-1.05,side,23.45);
        }
        cow('seam',16,8,0,0,16,8);
        cow('slab',20.5,8.5,0,0,20.5,8.5,97.5);
        cow('fence',25.5,8.5,0,0,25.5,8.5,98.5);
        cow('trapdoor',20.5,12.5,0,0,20.5,12.5,97.1875);
    }
    assert.equal(animals.length,80);
    await batch(platforms);
    const inspect=async()=>{
        const matched=await until(checks,s=>new Set(Array.from(s.matchAll(/\] RF_STOP_sw(\d+)/g),m=>m[1])).size===checks.length,12000);
        return [...matched.matchAll(/\] RF_STOP_sw(\d+)/g)].map(m=>Number(m[1])).sort((a,b)=>a-b);
    };
    const rounds=[];
    for(const policy of mode==='auto'?['auto','safe','off','auto']:['auto']){
        if(mode==='auto')await batch('regionforge '+policy);
        const enabled=mode==='auto'&&policy==='auto';
        const raw=await status(),a=nums(raw);
        if(mode!=='baseline')assert.ok(raw.includes('movementLookup='+enabled+' '));
        await batch(animals);
        const first=await inspect();
        assert.deepEqual(first,Array.from({length:80},(_,i)=>i));
        await delay(350);
        assert.deepEqual(await inspect(),first);
        const row={policy,contacts:first.length,repeat:first.length};
        if(mode!=='baseline'){
            const end=enabled?await until('regionforge status',s=>
                nums(s).movementRegional-a.movementRegional>=64&&nums(s).movementFallback>a.movementFallback,8000):await status();
            const b=nums(end);
            assert.ok(end.includes('movementLookup='+enabled+' ')&&end.includes('movementHealthy=true '));
            row.verified=b.movementVerified;
            for(const key of ['movementFast','movementRegional','movementFallback','movementEmpty','animalTicks']){
                row[key]=b[key]-a[key];
                assert.ok(Number.isSafeInteger(row[key])&&row[key]>=0,key);
            }
            assert.equal(b.errors+b.decodeErrors+b.clockErrors,0);
            assert.ok(row.movementRegional<=row.movementFast&&row.movementEmpty<=row.movementFast);
            assert.equal(row.animalTicks>0,policy==='auto'&&mode!=='guard');
            if(enabled)assert.equal(row.verified,128);
            else assert.equal(row.movementFast+row.movementFallback+row.verified-a.movementVerified,0);
        }
        console.log('sweep',JSON.stringify(row));
        rounds.push(row);
        await batch('kill @e[tag=rf_sweep]');
        await until('execute unless entity @e[tag=rf_sweep] run say RF_CLEAR',s=>s.includes('[Server] RF_CLEAR'));
    }
    return {pens:pens.length,counts,rounds};
});
save();

// Use decimals for entity coordinates. Brigadier centers integer X/Z inputs
// on a block, which would move the cow half a block away from the seam.
import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';
const [root,profile,mode='auto']=process.argv.slice(2);
assert.ok(['auto','guard','disabled','baseline'].includes(mode));
const {session,save}=lab(root,profile,mode,'borders');
await session(async ({batch,until,delay})=>{
    const pens=[[-384,-384],[384,-384],[-384,384],[384,384]];
    const at=(x,y,z)=>[x,y,z].join(' ');
    const loc=(x,y,z)=>at(x.toFixed(3),y,z.toFixed(3));
    const status=async()=>mode==='baseline'?'':await batch('regionforge status');
    await batch(['gamerule doMobLoot false','gamerule mobGriefing false','weather clear',
        ...pens.map(([x,z])=>'forceload add '+[x-16,z-16,x+15,z+15].join(' '))]);
    const loaded=pens.flatMap(([x,z])=>[-16,0].flatMap(i=>[-16,0].map(j=>
        'execute if loaded '+at(x+i,96,z+j)+' run say RF_ROOM')));
    await until(loaded,s=>(s.match(/\[Server\] RF_ROOM/g)||[]).length===16);
    const pads=[],all=[],centres=[],trim=[],drop=[],restore=[],fences=[],walls=[],drives=[];
    for(const [i,[x,z]] of pens.entries()){
        pads.push('fill '+at(x-16,95,z-16)+' '+at(x+15,96,z+15)+' stone',
            'fill '+at(x-16,97,z-16)+' '+at(x+15,104,z+15)+' air');
        const add=(u,v)=>{
            const id='br'+all.length;
            const cow={id,x:u,z:v,spawn:'summon cow '+loc(u,100,v)+
                ' {Attributes:[{Name:"minecraft:generic.movement_speed",Base:0.0d}],PersistenceRequired:1b,Age:18000,Tags:["rf_border","'+id+'"]}'};
            all.push(cow);
            if(u===x&&v===z)centres.push(cow);
        };
        for(let d=-12;d<=12;d+=3){
            add(x+d,z);
            if(d!==0)add(x,z+d);
        }
        // Start just across a seam and drive directly into a wall in the
        // next chunk. The two orthogonal coordinates straddle its corner.
        const dx=[1,-1,0,0][i],dz=[0,0,1,-1][i],id='br'+(100+i);
        walls.push('fill '+at(x-(dx===1?0:1),97,z-(dz===1?0:1))+' '+
            at(x-(dx===-1?1:0),101,z-(dz===-1?1:0))+' stone');
        drives.push({id,x:x-.45*dx,z:z-.45*dz,
            spawn:'summon cow '+loc(x-.875*dx,99,z-.875*dz)+
                ' {Motion:['+1.05*dx+'d,0.0d,'+1.05*dz+'d],Attributes:[{Name:"minecraft:generic.movement_speed",Base:0.0d}],PersistenceRequired:1b,Age:18000,Tags:["rf_border","'+id+'"]}'});
        // Leave a different one of the four quadrants intact in each pen.
        for(let q=0;q<4;q++){
            const u=x-1+(q&1),v=z-1+(q>>1);
            (q===i?drop:trim).push('setblock '+at(u,96,v)+' air');
            restore.push('setblock '+at(u,96,v)+' stone');
            if(q===i)fences.push('setblock '+at(u,97,v)+' oak_fence');
        }
    }
    assert.equal(all.length,68);assert.equal(centres.length,4);
    const inspect=async(group,height)=>{
        const checks=group.map(({x,z,id})=>'execute positioned '+loc(x,height,z)+
            ' if entity @e[tag='+id+',nbt={OnGround:1b},distance=..0.003] run say RF_BORDER_'+id);
        const hits=s=>new Set(Array.from(s.matchAll(/\] RF_BORDER_(br\d+)/g),m=>m[1]));
        const match=await until(checks,s=>hits(s).size===checks.length,12000);
        assert.deepEqual(hits(match),new Set(group.map(c=>c.id)));
        return checks.length;
    };
    const game=s=>Number(s.match(/The time is (\d+)/)?.[1]);
    const clear=async()=>{
        // The selector stops matching on death. The dying body can still
        // push its replacement until the death animation has completed.
        await batch('kill @e[tag=rf_border]');
        await until('execute unless entity @e[tag=rf_border] run say RF_CLEAR',s=>s.includes('[Server] RF_CLEAR'));
        const start=game(await batch('time query gametime'));
        assert.ok(Number.isSafeInteger(start));
        await until('time query gametime',s=>game(s)-start>=22,10000);
    };
    const rounds=[];
    for(const policy of mode==='auto'?['auto','safe','off','auto']:['auto']){
        if(mode==='auto')await batch('regionforge '+policy);
        const enabled=mode==='auto'&&policy==='auto';
        await batch(pads);
        const before=await status(),a=nums(before);
        if(mode!=='baseline')assert.ok(before.includes('borderSearch='+enabled+' '));
        await batch(all.map(c=>c.spawn));
        const row={policy,landed:await inspect(all,97)};
        await delay(320);
        row.repeat=await inspect(all,97);
        if(enabled)await until('regionforge status',s=>
            nums(s).movementBorder-a.movementBorder>=64&&nums(s).supportBorder-a.supportBorder>=32,10000);
        await batch(trim);
        await delay(350);
        row.oneCorner=await inspect(centres,97);
        await batch(drop);
        row.fell=await inspect(centres,96);
        await clear();
        await batch([...restore,...walls,...drives.map(c=>c.spawn)]);
        row.wall=await inspect(drives,97);
        await delay(300);
        assert.equal(await inspect(drives,97),row.wall);
        await clear();
        await batch(pads);
        const preFence=nums(await status());
        await batch([...fences,...centres.map(c=>c.spawn)]);
        row.fence=await inspect(centres,98.5);
        await delay(300);
        assert.equal(await inspect(centres,98.5),row.fence);
        if(mode!=='baseline'){
            const end=await status(),b=nums(end);
            assert.ok(end.includes('borderSearch='+enabled+' ')&&end.includes('movementBorderHealthy=true')&&
                end.includes('supportBorderHealthy=true')&&end.includes('movementHealthy=true ')&&end.includes('supportHealthy=true '));
            assert.equal(b.errors+b.decodeErrors+b.clockErrors,0);
            for(const key of ['movement','support']){
                const border=key+'Border',checked=border+'Verified';
                row[border]=b[border]-a[border];
                row[checked]=b[checked];
                row[key+'FenceFallback']=b[key+'Fallback']-preFence[key+'Fallback'];
                assert.equal(row[checked],mode==='auto'?128:0);
                assert.ok(Number.isSafeInteger(row[border])&&row[border]>=0&&row[border]<=b[key+'Fast']-a[key+'Fast']);
                assert.ok(Number.isSafeInteger(row[key+'FenceFallback'])&&row[key+'FenceFallback']>=0);
                if(enabled){
                    assert.ok(row[border]>=(key==='movement'?64:32));
                    assert.ok(row[key+'FenceFallback']>0);
                }else assert.equal(row[border],0);
            }
            row.animalTicks=b.animalTicks-a.animalTicks;
            assert.equal(row.animalTicks>0,policy==='auto'&&mode!=='guard');
        }
        console.log('borders',JSON.stringify(row));
        rounds.push(row);
        await clear();
    }
    return {pens:pens.length,rounds};
});
save();

// Loopback clients lure ordinary cattle across section boundaries and
// past uncommon blocks. Check actual arrivals and the stock shadow checks.
import {followTeleports} from './teleport.mjs';
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {lab,nums} from './lab.mjs';
const mc=createRequire(import.meta.url)('minecraft-protocol');
const [root,profile,mode='auto',height,...extra]=process.argv.slice(2);
assert.ok(['auto','guard','disabled','baseline'].includes(mode));
// Place flat lanes on either side of a section boundary for vertical scans.
assert.ok(extra.length===0 && (height===undefined || ['--feet=96','--feet=111'].includes(height)),
    'Optional height must be --feet=96 or --feet=111');
const feet=height===undefined?101:Number(height.slice('--feet='.length));
const {session,save}=lab(root,profile,mode,'walkers',{clients:true});
await session(async ({port,batch,until,delay})=>{
    const users=['RFOne','RFTwo','RFThree','RFFour'],clients=[],errors=[],rounds=[];
    let closing=false;
    const pens=[[-384,-384],[384,-384],[-384,384],[384,384]];
    const at=(x,z,y=feet)=>[x,y,z].join(' ');
    const status=async()=>mode==='baseline'?'':await batch('regionforge status');
    try{
        await batch(['gamerule doMobLoot false','gamerule mobGriefing false',...pens.map(([x,z])=>
              'forceload add '+x+' '+z+' '+(x+31)+' '+(z+31))]);
        const ready=pens.flatMap(([x,z])=>[0,31].map(i=>'execute if loaded '+at(x+i,z+i)+' run say RF_ROOM'));
        await until(ready,s=>(s.match(/RF_ROOM/g)||[]).length===8);
        await batch(pens.flatMap(([x,z])=>['fill '+at(x,z,feet-1)+' '+at(x+31,z+31,feet-1)+' grass_block',
             'fill '+at(x+1,z+1)+' '+at(x+30,z+30,feet+3)+' air',
             'fill '+at(x+1,z+3)+' '+at(x+29,z+3)+' oak_fence',
             'fill '+at(x+1,z+13)+' '+at(x+29,z+13)+' oak_fence']));
        for(const username of users){
            const bot=mc.createClient({host:'127.0.0.1',port,username,version:'1.20.1',auth:'offline',hideErrors:true});
            const row={bot,tp:0,chunks:0};clients.push(row);
            bot.on('error',e=>{if(!closing)errors.push(e.message)});
            bot.on('end',()=>{if(!closing)errors.push('disconnected '+username)});
            bot.on('map_chunk',()=>row.chunks++);
            followTeleports(bot,p=>{row.tp++;});
            const end=Date.now()+20000;
            while(!(row.tp&&row.chunks)){
                if(Date.now()>end||errors.length)throw Error(username+' login '+JSON.stringify(errors));
                await delay(60);
            }
        }
        await batch(users.map(u=>'item replace entity '+u+' weapon.mainhand with wheat'));
        const modes=mode==='auto'?['auto','safe','off','auto']:['auto','auto'];
        for(const [round,policy] of modes.entries()){
            if(mode==='auto')await batch('regionforge '+policy);
            const on=mode==='auto' && policy==='auto';
            const edge=round%2===1;
            const base=edge?11:3, goal=base+8.5;
            const start=await status(),a=nums(start);
            if(mode!=='baseline'){
                assert.ok(start.includes('walkNeighbours='+on+' '));
                assert.ok(start.includes('walkHealthy=true '));
            }
            const terrain=[];
            for(const [i,[x,z]] of pens.entries()){
                terrain.push('fill '+at(x+2,z+5,feet-1)+' '+at(x+27,z+11,feet-1)+' grass_block',
                    'fill '+at(x+2,z+5)+' '+at(x+27,z+11,feet+2)+' air',
                     'tp '+users[i]+' '+at(x+goal,z+8.5));
                if(edge){
                    // Recess the waterlogged slab. Surface water would flood
                    // the entire lane and push both the cattle and the bait.
                    terrain.push('setblock '+at(x+base+4,z+6)+' campfire[lit=true]',
                        'setblock '+at(x+base+4,z+10,feet-1)+' oak_slab[type=top,waterlogged=true]',
                        'setblock '+at(x+base+6,z+6)+' sweet_berry_bush',
                        'setblock '+at(x+base+6,z+10)+' oak_fence');
                }
            }
            await batch(terrain);
            const mobs=pens.flatMap(([x,z],i)=>Array.from({length:8},(_,j)=>
                'summon cow '+at(x+base+.5+j%2,z+7+(j>>1))+
                    ' {Tags:["rf_walk","herd'+i+'"],Invulnerable:1b,PersistenceRequired:1b}'));
            assert.equal(((await batch(mobs)).match(/Summoned new /g)||[]).length,32);
            const goals=pens.map(([x,z],i)=>'execute positioned '+at(x+goal,z+8.5)+
                ' if entity @e[tag=herd'+i+',distance=..3.5] run say RF_GOAL_'+i);
            try {
                await until(goals,s=>pens.every((_,i)=>s.includes('[Server] RF_GOAL_'+i)),18000);
            } catch (error) {
                await batch(['execute as @a run data get entity @s Pos','execute as @e[tag=rf_walk] run data get entity @s Pos']);
                throw error;
            }
            const end=await status(),b=nums(end);
            const row={policy,edge,arrivals:4};
            if(mode!=='baseline'){
                assert.ok(end.includes('walkHealthy=true '));
                for(const k of ['walkVerified','walkFast','walkRegional','walkFallback','walkVertical','animalTicks']){
                    row[k]=b[k]-a[k];assert.ok(Number.isSafeInteger(row[k])&&row[k]>=0,k);
                }
                assert.ok(row.walkRegional<=row.walkFast);
                assert.ok(row.walkVertical<=row.walkFast);
                assert.equal(row.animalTicks>0,policy==='auto'&&mode!=='guard');
                if(on){
                    assert.equal(b.walkVerified,128);
                    assert.ok(row.walkFast>=row.walkRegional && row.walkRegional>0);
                    if(height)assert.ok(row.walkVertical>0,'No two-section fast scan at Y='+feet);
                    if(edge)assert.ok(row.walkFallback>0);
                }else assert.equal(row.walkVerified+row.walkFast+row.walkRegional+row.walkFallback,0);
            }
            assert.deepEqual(errors,[]);
            console.log('herds',round,JSON.stringify(row));
            rounds.push(row);
            await batch('kill @e[tag=rf_walk]');
            await until('execute unless entity @e[tag=rf_walk] run say RF_CLEAR',s=>s.includes('[Server] RF_CLEAR'));
        }
        assert.ok(clients.every(c=>c.chunks>0&&c.tp>1));
        return {players:clients.length,rounds,errors:errors.length,...(height?{feet}:{})};
    }finally{closing=true;for(const c of clients)c.bot.end('done')}
});
save();

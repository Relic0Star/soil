// Real vanilla protocol, four players, one command to move all of them in
// the same tick. The control force-load survives a stop with live arrival holds.
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {lab,nums} from './lab.mjs';
import {followTeleports} from './teleport.mjs';

const mc=createRequire(import.meta.url)('minecraft-protocol');
const [dir,profile,mode='auto',extra]=process.argv.slice(2);
assert.ok(dir&&profile&&!extra&&['auto','disabled','guard'].includes(mode));
const {session,results,save}=lab(dir,profile,mode,'arrivals',{clients:true});
const active=mode==='auto';
assert.ok(results.mods.includes('regionforge-1.20.1-0.5.9.jar'));
assert.equal(results.mods.length>1,mode==='guard');
if(mode==='disabled')assert.ok(results.policy.includes('arrival-holds=false'));
const command='regionforge arrivals';
function state(text,enabled=active) {
    const line=text.match(/arrivals candidates=[^\r\n]+/g)?.at(-1);
    assert.ok(line?.includes('active='+enabled),line??text.slice(-360));
    const x=nums(line);
    assert.equal(x.limit,16);assert.equal(x.holdTicks,60);
    assert.equal(x.failed+x.releaseErrors,0);
    assert.equal(x.held,x.accepted-x.released);
    assert.ok(x.held<=x.limit&&x.candidates<4);
    return x;
}
async function verifyForced(batch){
    const text=await batch(['execute store result score total count run forceload query',
        'execute store success score marked count run forceload query 16 16',
        'scoreboard players get total count','scoreboard players get marked count']);
    assert.ok(text.includes('total has 1 [count]')&&text.includes('marked has 1 [count]'),text.slice(-500));
}
await session(async ({batch,until,port})=>{
    await batch(['scoreboard objectives add count dummy','forceload add 16 16']);
    await verifyForced(batch);
    const users=[],errors=[];
    let closing=false;
    try {
        for(let i=0;i<4;i++){
            const name='SoilTrip'+i;
            const client=mc.createClient({host:'127.0.0.1',port,username:name,version:'1.20.1',auth:'offline',
                hideErrors:true,checkTimeoutInterval:60000});
            const user={name,client,moves:0};
            users.push(user);
            followTeleports(client,pos=>{
                // /tp with relative coordinates sends deltas on those axes.
                user.moves++;
                user.x=(pos.flags&1?user.x:0)+pos.x;
                user.z=(pos.flags&4?user.z:0)+pos.z;
            },{echo:false});
            client.on('error',err=>{if(!closing)errors.push(err.message)});
            client.on('end',()=>{user.done=true;if(!closing)errors.push('unexpected disconnect')});
        }
        await until('list',s=>users.every(u=>u.moves>0)&&s.includes('There are 4 of a max of 4'));
        await batch('tp @a 0.5 -60 0.5');
        assert.equal(state(await batch(command)).accepted,0,'four players in one chunk');
        const anchors=[-271,-143,145,273];
        for(const [i,u] of users.entries()){
            await batch('tp '+u.name+' '+(anchors[i]+.5)+' -60 -31.5');
            await until(command,s=>state(s).candidates===0);
        }
        assert.equal(state(await batch(command)).accepted,0,'distinct ticks');
        // Establish every absolute origin before sending a relative command.
        await until('list',()=>users.every((u,i)=>u.x===anchors[i]+.5&&u.z===-31.5));
        let shift=0;
        const travel=async (amount,enabled=active)=>{
            const before=users.map(u=>u.moves);
            const line=await batch(['execute as @a at @s run tp @s ~ ~ ~'+amount,command]);
            shift+=amount;
            const value=state(line,enabled);
            await until('list',()=>users.every((u,i)=>u.moves>before[i]&&u.z===-31.5+shift&&u.x===anchors[i]+.5));
            const evidence=await batch(users.map((u,i)=>'execute positioned '+(anchors[i]+.5)+' -60 '+(-31.5+shift)
                +' if entity @a[name='+u.name+',distance=..0.1] run say SOIL_SITE_'+i+'_OK'));
            for(let i=0;i<users.length;i++)assert.ok(evidence.includes('[Server] SOIL_SITE_'+i+'_OK'));
            assert.deepEqual(errors,[]);
            return value;
        };
        const first=await travel(128);
        assert.equal(first.held,active?4:0);
        assert.equal(first.bursts,active?1:0);
        const safe=state(await batch(['regionforge safe',command]),false);
        assert.equal(safe.held,0);
        assert.equal(safe.released,first.held);
        assert.equal((await travel(-128,false)).accepted,first.held);
        await batch('regionforge auto');
        const add=await batch(anchors.map(x=>'regionforge prepare add '+x+' 96'));
        assert.equal((add.match(/prepare QUEUED/g)||[]).length,4);
        await until('regionforge prepare status',s=>nums(s).ready===4);
        const prepared=await travel(128);
        assert.equal(prepared.accepted,first.held,'manual preparations must not get duplicate holds');
        await batch('regionforge prepare clear');
        await until('regionforge prepare status',s=>nums(s).draining===0);
        const next=await travel(-128);
        assert.equal(next.held,first.held);
        const end=state(await until(command,s=>state(s).held===0));
        assert.equal(end.released,first.held*2);
        const final=await travel(128);
        assert.equal(final.held,first.held);
        const off=state(await batch(['regionforge off',command]),false);
        assert.equal(off.held,0);assert.equal(off.released,first.held*3);
        await batch('regionforge auto');
        const stopping=await travel(-128);
        assert.equal(stopping.held,first.held);
        await verifyForced(batch);
        assert.deepEqual(errors,[]);
        return {first,safe,prepared,next,end,off,stopping};
    } finally {
        closing=true;
        for(const u of users)if(!u.done)u.client.end('done');
        await until('list',s=>s.includes('There are 0 of a max of 4'));
    }
});
await session(async ({batch})=>{
    const fresh=state(await batch(command));
    assert.equal(fresh.held+fresh.bursts+fresh.accepted+fresh.released,0);
    await verifyForced(batch);
    await batch('forceload remove 16 16');
    assert.match(await batch('forceload query'),/No force loaded chunks|No chunks are marked for force loading/i);
    return {fresh};
});
save();

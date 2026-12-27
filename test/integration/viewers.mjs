// Keep the map stable across mode changes. Pair an observer for the first
// time while filtering is disabled, then leave view under the fast path.
import {followTeleports} from './teleport.mjs';
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {lab,nums} from './lab.mjs';
const mc=createRequire(import.meta.url)('minecraft-protocol');
const [dir,profile,mode='auto']=process.argv.slice(2);
assert.ok(['auto','guard','baseline','disabled'].includes(mode));
const {session,save}=lab(dir,profile,mode,'viewers',{clients:true});
const pens=[-512,0,512],count=36;
const uid=id=>'00000000-0000-0000-0000-'+id.toString(16).padStart(12,'0');
const byUuid=new Map(Array.from({length:count*pens.length},(_,i)=>[uid(901+i),i]));
const expected=location=>Array.from({length:count},(_,j)=>location*count+j);
await session(async({port,batch,until,delay})=>{
    const clients=[],errors=[],rounds=[];
    let stopping=false;
    const wait=async(predicate,msg)=>{
        const end=Date.now()+18000;
        while(!predicate()){
            assert.deepEqual(errors,[]);
            if(Date.now()>end)throw Error(msg+' expected visibility, got '+JSON.stringify(clients.map(c=>[c.home,c.seen.size,c.enter,c.exit])));
            await delay(30);
        }
    };
    const connect=async id=>{
        const username='RFCheck'+id;
        const bot=mc.createClient({host:'127.0.0.1',port,username,version:'1.20.1',auth:'offline',hideErrors:true});
        const user={bot,username,seen:new Map(),enter:0,exit:0,positions:0,closed:false};
        clients[id]=user;
        bot.on('error',e=>{if(!stopping&&!user.retiring)errors.push(e.message)});
        bot.on('end',()=>{user.closed=true;if(!stopping&&!user.retiring)errors.push('disconnected')});
        followTeleports(bot,p=>{user.positions++;});
        bot.on('spawn_entity',p=>{
            const n=byUuid.get(p.objectUUID);
            if(n===undefined)return;
            if([...user.seen.values()].includes(n)||user.seen.has(p.entityId))errors.push('duplicate spawn '+n);
            user.seen.set(p.entityId,n);user.enter++;
        });
        bot.on('entity_destroy',p=>{for(const n of p.entityIds)if(user.seen.delete(n))user.exit++});
        await wait(()=>user.positions>0,'login');
    };
    const status=async()=>mode==='baseline'?0:nums(await batch('regionforge status')).trackingAbsent;
    try{
        const setup=pens.map(x=>'forceload add '+(x-16)+' -16 '+(x+31)+' 31');
        await batch(setup);
        await until(pens.flatMap(x=>[0,15].map(n=>'execute if loaded '+(x+n)+' 105 '+n+' run say RF_MAP_READY')),
            s=>(s.match(/RF_MAP_READY/g)||[]).length===6);
        for(const [i,x] of pens.entries()){
            const commands=['fill '+(x-2)+' 105 -2 '+(x+15)+' 105 15 stone'];
            for(let j=0;j<count;j++){
                const id=901+i*count+j;
                commands.push('summon armor_stand '+[x+1+2*(j%6),106,1+2*Math.floor(j/6)].join(' ')+
                    ' {NoGravity:1b,Marker:1b,Invulnerable:1b,UUID:[I;0,0,0,'+id+']}');
            }
            assert.equal(((await batch(commands)).match(/Summoned new/g)||[]).length,count);
        }
        for(let i=0;i<4;i++)await connect(i);
        for(const [round,[policy,locations]] of [
            ['auto',[0,1,2,0]],['safe',[2,0,1,2]],['auto',[1,1,0,0]],
            ['off',[0,2,2,1]],['auto',[2,1,0,2]],['auto',[1,0,2,1]]
        ].entries()){
            if(round===5){
                const prev=clients[1];prev.retiring=true;prev.bot.end('reconnect');
                await wait(()=>prev.closed,'disconnect');
                await until('execute unless entity @a[name=RFCheck1] run say RF_GONE',s=>s.includes('[Server] RF_GONE'));
                await connect(1);
            }
            if(mode!=='baseline')await batch('regionforge '+policy);
            const before=await status(),positions=clients.map(c=>c.positions);
            await batch(clients.map((c,i)=>{
                c.home=locations[i];return 'tp '+c.username+' '+(pens[c.home]+.5)+' 106 0.5';
            }));
            const atHome=c=>c.seen.size===count&&[...c.seen.values()].every(n=>Math.floor(n/count)===c.home);
            await wait(()=>clients.every((c,i)=>c.positions>positions[i]&&atHome(c)),'round '+round);
            for(let n=0;n<6;n++){
                for(const c of clients)c.bot.write('position',{x:pens[c.home]+.52+n*.035,y:106,z:.5,onGround:true});
                await delay(60);
            }
            assert.deepEqual(errors,[]);
            for(const c of clients){
                assert.deepEqual([...c.seen.values()].sort((a,b)=>a-b),expected(c.home));
                assert.equal(c.enter-c.exit,count);
            }
            const absent=await status()-before;
            if(mode==='auto'&&policy==='auto')assert.ok(absent>0,'missing rejection of absent viewers');
            else assert.equal(absent,0);
            rounds.push({policy,locations,visible:clients.map(c=>c.seen.size),absent});
            console.log('round',round,policy,'pairs checked',clients.length*count,'absent',absent);
        }
        return {rounds,reconnected:1,errors:errors.length};
    }finally{stopping=true;for(const c of clients)c.bot.end('done')}
});
save();

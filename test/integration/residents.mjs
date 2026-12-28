// Two protocol clients, a controlled stall on one real region clock, and a
// save/reload. Never connect to an existing game or use a public listener.
import {followTeleports} from './teleport.mjs';
import {lab,nums} from './lab.mjs';
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {setTimeout as delay} from 'node:timers/promises';
const mc=createRequire(import.meta.url)('minecraft-protocol');
const [root,tag,mode='probe']=process.argv.slice(2);
assert.ok(['guard','probe'].includes(mode));
const guarded=mode==='guard';
const committedSteps=text=>[...text.matchAll(/RF_SIM_COMMIT_([a-z0-9]+)_([0-9]+)/g)].map(m=>[m[1],Number(m[2])]);
const {session,save,results}=lab(root,tag,mode,'residents',{clients:true});
assert.ok(results.mods.includes('regionforgeprobe.jar'));
const slow='-380 80 -380',fast='388 80 388';
const sites=[slow,fast];
const loaded=sites.map((pos,i)=>'execute if loaded '+pos+' run say RF_CAMP_READY_'+i);
const state=sites.map(pos=>'data get block '+pos+' CookingTimes[0]');
const fire=(pos,food='beef',ticks=600)=>'setblock '+pos+' minecraft:campfire[lit=true]{CookingTimes:[I;1,0,0,0],CookingTotalTimes:[I;'+ticks+
  ',0,0,0],Items:[{Slot:0b,Count:1b,id:"minecraft:'+food+'"}]}';
const values=out=>{
   const entries=[...out.matchAll(/has the following block data: (\d+)\s*$/gm)].map(m=>Number(m[1]));
   assert.equal(entries.length,2,'missing campfire counters\n'+out.slice(-680));
   return entries;
};
const okLoad=out=>[0,1].every(i=>out.includes('[Server] RF_CAMP_READY_'+i));
const completed=(id,outcome='COMMITTED')=>'RF_ALARM_RESULT_'+id+'_'+outcome+'_owner=true';
const serverLines=(s,word)=>s.split(/\r?\n/).filter(l=>l.includes(word)).length;
const untilClient=async(test,why,ms=7000)=>{
    const end=Date.now()+ms;
    while(!test()){
        if(Date.now()>end)throw Error(why);
        await delay(20);
    }
};
const checkHealth=out=>{
    const s=nums(out);
    for(const k of ['residentErrors','residentRejected','clockErrors','campfireRejected'])assert.equal(s[k],0,k);
    return s;
};

await session(async ({batch,until,text,wait,port})=>{
    const clients=[],errors=[];
    async function join(name) {
        const bot=mc.createClient({host:'127.0.0.1',port,version:'1.20.1',username:name,auth:'offline',hideErrors:true});
        const c={bot,name,messages:[],tp:0,chunks:0,closing:false,ended:false,hands:[]};
        clients.push(c);
        bot.on('error',e=>{if(!c.closing)errors.push(e.message)});
        bot.on('end',()=>{c.ended=true;if(!c.closing)errors.push('unexpected disconnect '+name)});
        bot.on('map_chunk',()=>c.chunks++);
        bot.on('set_slot',p=>{
            if(p.windowId===0&&p.slot===45&&p.item?.present)c.hands.push([p.item.itemId,p.item.itemCount]);
        });
        followTeleports(bot,p=>{c.tp++;});
        bot.on('system_chat',packet=>{
            const message=JSON.stringify(packet.content);
            if(message.includes('RF_ALARM_'))c.messages.push(message);
        });
        await untilClient(()=>c.tp&&c.chunks,'failed to join '+name,30000);
        return c;
    }
    async function move(c,x,z,dim='overworld') {
        const before=c.tp;
        await batch('execute in minecraft:'+dim+' run tp '+c.name+' '+x+' 80 '+z);
        await untilClient(()=>c.tp>before,'teleport missing for '+c.name,12000);
        const actual=await until('regionforge player '+c.name,s=>s.includes('playerWorld=minecraft:'+dim+' ')
            && nums(s).playerChunkX===Math.floor(x/16)&&nums(s).playerChunkZ===Math.floor(z/16),12000);
        return nums(actual);
    }
    async function player(c) {
        return nums(await until('regionforge player '+c.name,s=>s.includes('playerClock=active')));
    }
    const listen=(c,id)=>untilClient(()=>c.messages.some(q=>q.includes('RF_ALARM_'+id+'_')),'missing alarm packet '+id);
    let held=false;
    try {
        await batch(['forceload add -384 -384','forceload add 384 384','execute in minecraft:the_nether run forceload add 384 384']);
        await until(loaded,okLoad);
        await until('execute in minecraft:the_nether if loaded 388 80 388 run say RF_NETHER_READY',
            out=>out.includes('[Server] RF_NETHER_READY'));
        await batch(['fill -384 79 -384 -369 79 -369 stone','fill 384 79 384 399 79 399 stone',
            'execute in minecraft:the_nether run fill 384 78 384 399 84 399 air',
            'execute in minecraft:the_nether run fill 384 79 384 399 79 399 stone']);
        const a=await join('RFSlow'),b=await join('RFFast');
        const here=await move(a,-376.5,-376.5),there=await move(b,391.5,391.5);
        assert.notEqual(here.playerCellX,there.playerCellX);
        if(guarded){
            const start=text().length;
            const initial=await batch(['regionforge status','regionforge compat']);
            assert.match(initial,/liveGuard=unreviewed-mods/);
            assert.match(initial,/feature=entities blockedBy=regionforgeprobe/);
            assert.match(initial,/campfireClocks=false/);
            assert.match(initial,/playerClocks=true/);
            await batch(['regionforge safe','rfalarm add RFSlow simsafe 14','rfalarm add RFFast simerror 12',
                'rfalarm add RFFast simlink 5','rfalarm add RFSlow alarmcheck 4']);
            await wait(completed('simlink','THREW'),start,5000);
            await wait(completed('alarmcheck','THREW'),start,5000);
            await wait(completed('simerror','THREW'),start,5000);
            await wait(completed('simsafe'),start,5000);
            await listen(a,'simsafe');
            await batch(['rfalarm add RFFast simshutdown 80','regionforge off','rfalarm add RFFast simdisabled 6']);
            for(const id of ['simshutdown','simdisabled'])await wait(completed(id,'STOPPED'),start,4000);
            const off=nums(await batch('regionforge status'));
            assert.equal(off.residentCount+off.playerSessions+off.playerSimulations,0);
            await batch('regionforge auto');
            await until('regionforge status',s=>nums(s).playerSessions===2);
            await batch('rfalarm add RFFast simrecovery 12');
            await wait(completed('simrecovery'),start,5000);
            await listen(b,'simrecovery');
            await batch(['rfentity add RFSlow playerapi 5','rfentity add RFFast timerplayer 6']);
            for(const id of ['playerapi','timerplayer'])await wait('RF_ENTITY_RESULT_'+id+'_COMMITTED_owner=true',start,5000);
            const state=await batch('regionforge status'),end=nums(state);
            assert.match(state,/liveGuard=unreviewed-mods/);
            assert.equal(end.playerSimulated,3);
            assert.equal(end.entityJobs+end.entityJobCommits,0);
            assert.equal(end.residentErrors,1);
            assert.equal(end.playerSimErrors,1);
            assert.equal(end.playerCallbackErrors,2);
            assert.equal(end.clockErrors+end.playerTimers+end.playerRejected+end.playerSimulations,0);
            assert.equal(end.campfireSteps+end.cookSteps+end.animalTicks,0);
            assert.deepEqual(committedSteps(text()),[['simsafe',14],['simrecovery',12]]);
            assert.deepEqual(clients.map(c=>c.messages.length),[1,1]);
            assert.deepEqual(errors,[]);
            console.log('PASS unreviewed mod simulation, safe, worker exception, stop, restart and no world parallelism');
            return {guarded:true,delegated:2,commits:committedSteps(text()),controlledErrors:end.playerSimErrors,callbackErrors:end.playerCallbackErrors,
                residentsOff:off.residentCount,worldSteps:end.campfireSteps+end.cookSteps+end.animalTicks};
        }
        await batch(['item replace entity RFFast weapon.mainhand with minecraft:gold_ingot 3',
            'item replace entity RFFast weapon.offhand with minecraft:stone 2']);
        await untilClient(()=>b.hands.at(-1)?.[1]===2,'initial offhand not acknowledged');
        await batch(sites.map(p=>fire(p)));
        await until('regionforge status',out=>nums(out).campfireSteps>=16 && nums(out).campfireActive===2);
        const from=text().length;
        await batch('rfclock arm');
        held=true;
        await wait('RF_CLOCK_HELD',from,5000);
        await delay(160); // consume any publication made before the stall
        const before=values(await batch(state)),p1=await player(a),p2=await player(b);
        await batch(['rfalarm add RFSlow follow 8','rfalarm add RFFast far 12','rfalarm add RFFast cancelled 9',
            'rfalarm add RFSlow simfollow 8','rfalarm add RFFast simfar 12',
            'rfalarm add RFFast simcancel 40','rfalarm cancel simcancel',
            'rfalarm cancel cancelled','rfalarm add RFFast failone 5','rfalarm add RFFast chainone 6']);
        for(let k=1;k<=6;k++){
            const j=b.hands.length;
            b.bot.write('block_dig',{status:6,location:{x:0,y:0,z:0},face:0,sequence:k});
            await untilClient(()=>b.hands.length>j,'missing swap during regional stall',2200);
            assert.equal(b.hands[j][1],k%2?3:2);
            assert.notEqual(b.hands[j-1][0],b.hands[j][0]);
        }
        const inv=await batch('execute if entity @a[name=RFFast,nbt={Inventory:[{Slot:0b,id:"minecraft:gold_ingot",Count:3b},{Slot:-106b,id:"minecraft:stone",Count:2b}]}] run say RF_HANDS_OK');
        assert.match(inv,/\[Server\] RF_HANDS_OK/);
        for(const args of [['far'],['simfar'],['simcancel','CANCELLED'],['chainone'],['nested'],['cancelled','CANCELLED'],['failone','THREW']])
            await wait(completed(...args),from,4000);
        await listen(b,'far');
        await listen(b,'simfar');
        await listen(b,'nested');
        const after=values(await batch(state)),q1=await player(a),q2=await player(b);
        assert.equal(q1.playerTicks,p1.playerTicks,'blocked player clock advanced');
        assert.ok(q2.playerTicks-p2.playerTicks>=12,'far clock stalled');
        assert.equal(after[0],before[0],'blocked fire advanced');
        assert.ok(after[1]-before[1]>=9,'far fire stalled');
        assert.ok(!text().includes(completed('follow'),from),'early follow');
        assert.ok(!text().includes(completed('simfollow'),from),'early simulation');
        const migration=await move(a,393.5,393.5);
        assert.ok(migration.routeVersion>q1.routeVersion&&migration.playerTicks>=q1.playerTicks);
        await wait(completed('follow'),from,5000);
        await listen(a,'follow');
        await wait(completed('simfollow'),from,5000);
        await listen(a,'simfollow');
        assert.ok(a.messages.some(q=>q.includes('RF_ALARM_simfollow_minecraft:overworld_24_24')));
        assert.ok(a.messages.some(q=>q.includes('RF_ALARM_follow_minecraft:overworld_24_24')));
        assert.equal(values(await batch(state))[0],before[0],'source advanced before release');
        assert.match(await batch('save-all flush'),/Saved the game/);
        assert.equal(values(await batch(state))[0],before[0],'saving consumed a speculative step');
        // Old cooked-slot data is now stale. A released worker must not
        // overwrite a replacement in the same block entity.
        await batch('data merge block '+slow+' {CookingTimes:[I;42,0,0,0],Items:[{Slot:0b,Count:1b,id:"minecraft:porkchop"}]}');
        await batch('rfclock release');
        held=false;
        await until(state,out=>values(out)[0]>=48,7000);
        assert.match(await batch('data get block '+slow+' Items'),/minecraft:porkchop/);
        const crossStart=await player(a);
        await batch(['rfalarm add RFSlow crossdim 32','rfalarm add RFSlow simcross 32']);
        const dst=await move(a,390.5,390.5,'the_nether');
        await wait(completed('crossdim'),from,6500);
        await listen(a,'crossdim');
        await wait(completed('simcross'),from,6500);
        await listen(a,'simcross');
        assert.ok(a.messages.some(q=>q.includes('RF_ALARM_simcross_minecraft:the_nether_24_24')));
        assert.ok(dst.routeVersion>crossStart.routeVersion);
        assert.ok(a.messages.some(q=>q.includes('RF_ALARM_crossdim_minecraft:the_nether_24_24')));
        await move(a,-376.5,-376.5);
        await batch(['rfalarm add RFFast oldsession 80','rfalarm add RFFast simstale 80','rfentity add RFFast abandoned 80']);
        b.closing=true;b.bot.end('test disconnect');
        await wait(completed('oldsession','STALE'),from,6000);
        await wait(completed('simstale','STALE'),from,6000);
        await wait('RF_ENTITY_RESULT_abandoned_STALE_owner=true',from,6000);
        const back=await join('RFFast');
        await batch(['rfalarm add RFFast restored 6','rfalarm add RFFast simrestored 6']);
        await wait(completed('restored'),from,5000);
        await listen(back,'restored');
        await wait(completed('simrestored'),from,5000);
        await listen(back,'simrestored');
        assert.ok(!back.messages.some(q=>q.includes('oldsession')||q.includes('simstale')));
        await batch(['rfalarm add RFSlow uncommitted 80','rfalarm add RFSlow simoff 80','regionforge off']);
        await wait(completed('uncommitted','STOPPED'),from,3000);
        await wait(completed('simoff','STOPPED'),from,3000);
        const off=nums(await batch('regionforge status'));
        assert.equal(off.playerSimulations,0);
        assert.equal(off.residentCount,0);
        assert.equal(off.campfireActive,0);
        await batch('regionforge auto');
        await until('regionforge status',out=>nums(out).playerSessions===2&&nums(out).campfireActive===2);
        await batch('save-all flush');
        const saved=values(await batch(state));
        const end=checkHealth(await batch('regionforge status'));
        assert.ok(end.playerMoves>=3&&end.playerTimers===0&&end.campfireInvalid>=1);
        assert.equal(end.playerSimulations+end.playerSimErrors,0);
        assert.equal(end.playerCallbackErrors,1);
        assert.equal(end.playerSimulated,4);
        const computations=committedSteps(text());
        assert.deepEqual(computations,[['simfar',12],['simfollow',8],['simcross',32],['simrestored',6]]);
        for(const id of ['simfollow','simfar','simcross','simrestored','follow','far','nested','chainone','crossdim','restored'])
            assert.equal(serverLines(text(),completed(id)),1,'duplicate '+id);
        for(const id of ['simoff','simstale','simcancel','cancelled','oldsession','uncommitted','failone'])
            assert.ok(clients.every(c=>!c.messages.some(q=>q.includes('RF_ALARM_'+id+'_'))),'leaked packet '+id);
        assert.deepEqual(errors,[]);
        console.log('PASS player transfer, active stall, cross-dimension, cancellation, disconnect and replay guard',
           JSON.stringify({before,after,slow:q1.playerTicks-p1.playerTicks,fast:q2.playerTicks-p2.playerTicks,saved}));
        return {before,after,slowDelta:q1.playerTicks-p1.playerTicks,fastDelta:q2.playerTicks-p2.playerTicks,
            confirmedSwaps:6,savedWhileBlocked:true,simulated:end.playerSimulated,computations,simulationSteps:computations.reduce((n,entry)=>n+entry[1],0),
            moves:end.playerMoves,retired:end.playerRetired,invalid:end.campfireInvalid,steps:end.campfireSteps,
            delivered:end.playerDelivered,callbackErrors:end.playerCallbackErrors,packets:clients.map(c=>c.messages.length),saved};
    } finally {
        if(held)await batch('rfclock release');
        for(const c of clients)if(!c.ended){c.closing=true;c.bot.end('shutdown')}
    }
});

if(!guarded)await session(async({batch,until})=>{
    await until(loaded,okLoad);
    const reopened=values(await batch(state));
    const saved=results.runs[0].saved;
    assert.ok(reopened.every((n,i)=>n>=saved[i]&&n<600),'progress lost or double-applied on restart');
    assert.match(await batch('data get block '+slow+' Items'),/minecraft:porkchop/);
    assert.match(await batch('data get block '+fast+' Items'),/minecraft:beef/);
    const current=checkHealth(await until('regionforge status',s=>nums(s).campfireSteps>=6));
    assert.equal(current.playerTimers,0);
    assert.equal(current.playerSessions,0);
    await batch(sites.map(p=>'data merge block '+p+' {CookingTimes:[I;582,0,0,0]}'));
    const confirm=['execute if entity @e[type=item,nbt={Item:{id:"minecraft:cooked_beef",Count:1b}}] run say RF_BEEF',
      'execute if entity @e[type=item,nbt={Item:{id:"minecraft:cooked_porkchop",Count:1b}}] run say RF_PORK'];
    await until(confirm,s=>s.includes('[Server] RF_BEEF')&&s.includes('[Server] RF_PORK'),6000);
    const count=await batch(['scoreboard objectives add deliveries dummy',
       'execute store result score items deliveries run execute if entity @e[type=item]',
       'execute if score items deliveries matches 2 run say RF_EXACT_OUTPUT']);
    assert.match(count,/\[Server\] RF_EXACT_OUTPUT/);
    for(const pos of sites)assert.match(await batch('data get block '+pos+' Items'),/block data: \[\]/);
    const after=checkHealth(await batch('regionforge status'));
    assert.equal(after.campfireActive,0);
    console.log('PASS saved counters, two restored recipes and exactly two output items',reopened);
    return {reopened,steps:after.campfireSteps,exactlyTwoItems:true,errors:after.residentErrors};
});
save();

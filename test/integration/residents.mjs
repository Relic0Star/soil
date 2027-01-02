// Two protocol clients, a controlled stall on one real region clock, and a
// save/reload. Never connect to an existing game or use a public listener.
import {followTeleports} from './teleport.mjs';
import {lab,nums} from './lab.mjs';
import {openTestSave} from './anvil.mjs';
import {realpathSync,readFileSync,writeFileSync,lstatSync} from 'node:fs';
import {join as joinPath} from 'node:path';
import {gunzipSync} from 'node:zlib';
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {setTimeout as delay} from 'node:timers/promises';
const mc=createRequire(import.meta.url)('minecraft-protocol');
const [root,tag,mode='probe',...extra]=process.argv.slice(2);
assert.ok(root && tag && !extra.length && ['guard','probe','snapshot','hop'].includes(mode),
    'node test/integration/residents.mjs <fixture> <fresh tag> [probe|guard|snapshot|hop]');
const guarded=mode==='guard',snapshot=mode==='snapshot';
if(snapshot)assert.match(tag??'',/^[a-z0-9-]{1,24}$/);
let snapshotPlayer,hopTrace;
const hopIds=['hop','simhop'];
const hopMarkers=hopIds.map(id=>'RF_ALARM_'+id+'_minecraft:overworld_-23_-24');
const committedSteps=text=>[...text.matchAll(/RF_SIM_COMMIT_([a-z0-9]+)_([0-9]+)/g)].map(m=>[m[1],Number(m[2])]);
async function firstSession(run){
    const props=joinPath(realpathSync(root),'server.properties');
    function regular(){
        const st=lstatSync(props);
        assert.ok(st.isFile()&&st.nlink===1);
    }
    let original,check;
    if(snapshot){
        const {planningFixture}=await import('./inventory-pack.mjs');
        check=planningFixture([root,tag]).verifyFiles;
        check();
        regular();
        original=readFileSync(props);
    }
    try{
        const test=lab(root,snapshot?'snap-'+tag:tag,mode,'residents',{clients:true});
        assert.ok(test.results.mods.includes('regionforgeprobe.jar'));
        if(snapshot)check(test.results.sha256);
        await test.session(run);
        if(snapshot)check();
        return test;
    }finally{
        if(snapshot){
            regular();
            writeFileSync(props,original);
            assert.deepEqual(readFileSync(props),original);
        }
    }
}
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

const {session,save,results}=await firstSession(async ({batch,until,text,wait,port})=>{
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
        if(snapshot){
            const a=await join('RFSlow');
            await move(a,-376.5,-376.5);
            const from=text().length;
            a.closing=true;
            await batch('rfsnapshot close RFSlow');
            const markers=()=>text().slice(from).match(/^RF_SNAPSHOT_\S+/gm)??[];
            await untilClient(()=>markers().some(s=>s.startsWith('RF_SNAPSHOT_FAIL_')||s==='RF_SNAPSHOT_DONE_close'),
                'snapshot disconnect did not complete');
            const closed=markers(),seen=closed.length;
            while(closed[0]==='RF_SNAPSHOT_CAPTURE_clockold'&&closed[1]==='RF_SNAPSHOT_RETRY')closed.splice(0,2);
            const retries=(seen-closed.length)/2;
            assert.ok(retries<40);
            assert.deepEqual(closed,['CAPTURE_clockold','CAPTURE_mailold','CLOSED','RESULT_close_COMMITTED',
                'RESULT_mailold_STALE','RESULT_clockold_STALE','RESULT_clockgap_UNLOADED','RESULT_mailgap_UNLOADED',
                'DONE_close'].map(x=>'RF_SNAPSHOT_'+x));
            await until('regionforge status',s=>a.ended&&nums(s).playerSessions===0);
            const back=await join('RFSlow');
            assert.match(back.bot.uuid,/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/);
            assert.equal(back.bot.uuid,a.bot.uuid);
            await player(back);
            assert.doesNotMatch(await batch('tag RFSlow list'),/\bok_(?:clock|mail)\w+/);
            await batch('rfsnapshot fresh RFSlow');
            await wait('RF_SNAPSHOT_DONE_fresh',from,6000);
            const expected=['mailfresh','clockfresh'].flatMap(id=>['CAPTURE_'+id,'WRITE_'+id,'RESULT_'+id+'_COMMITTED']);
            const after=checkHealth(await until('regionforge status',s=>nums(s).modPending===0&&nums(s).clockPending===0));
            assert.deepEqual([after.modErrors,after.modRejected,after.clockRejected],[0,0,0]);
            const fresh=markers().slice(seen);
            assert.deepEqual([...fresh].sort(),[...expected,'DONE_fresh'].map(s=>'RF_SNAPSHOT_'+s).sort());
            assert.equal(fresh.at(-1),'RF_SNAPSHOT_DONE_fresh');
            const live=await batch('tag RFSlow list');
            assert.deepEqual((live.match(/\bok_(?:clock|mail)\w+/g)??[]).sort(),['ok_clockfresh','ok_mailfresh']);
            // Direct JVM throwables must not strand the reconnected player's other timers.
            await batch(['rfalarm add RFSlow direct 2','rfalarm add RFSlow simdirect 2']);
            for(const id of ['direct','simdirect']){
                await wait(completed(id,'THREW'),from,5000);
                assert.equal(serverLines(text(),'RF_DIRECT_THROW_'+id),1);
                assert.equal(serverLines(text(),'RF_ALARM_RESULT_'+id+'_'),1);
            }
            const recovery=text().length;
            await batch('rfalarm add RFSlow recovered 4');
            await wait(completed('recovered'),recovery,5000);
            await listen(back,'recovered');
            assert.equal(serverLines(text(),'RF_ALARM_RESULT_recovered_'),1);
            const end=checkHealth(await batch('regionforge status'));
            assert.deepEqual([end.playerCallbackErrors,end.playerDelivered,end.playerSimErrors,end.playerSimulated,
                end.playerTimers,end.playerSimulations],[2,3,0,0,0,0]);
            assert.deepEqual(errors,[]);
            snapshotPlayer=back.bot.uuid;
            return {closed,fresh,retries,callbackFailures:end.playerCallbackErrors};
        }
        if(mode==='hop'){
            // Both chunks belong to cell (-6,-6). Hold its clock across registration and teleport.
            const setup=checkHealth(await batch('regionforge status'));
            assert.deepEqual([setup.workers,setup.cellChunks],[4,4],'hop requires four workers and four chunks per cell');
            await batch('forceload add -368 -384');
            await until('execute if loaded -361 80 -377 run say RF_HOP_READY',out=>out.includes('[Server] RF_HOP_READY'));
            await batch('fill -368 79 -384 -353 79 -369 stone');
            const a=await join('RFSlow');
            await move(a,-376.5,-376.5);
            const from=text().length;
            hopTrace=()=>text().slice(from);
            await batch('rfclock arm');
            held=true;
            await wait('RF_CLOCK_HELD',from,5000);
            async function sample(x,pending,done){
                const out=await batch(['regionforge player RFSlow','regionforge status']);
                assert.match(out,/playerClock=active .*playerWorld=minecraft:overworld /);
                const s=checkHealth(out);
                assert.deepEqual([s.playerChunkX,s.playerChunkZ,s.playerCellX,s.playerCellZ],[x,-24,-6,-6]);
                assert.deepEqual([s.playerSessions,s.residentCount,s.playerTimers,s.playerSimulations,
                    s.playerDelivered,s.playerSimulated],[1,1+pending,2*pending,pending,2*done,done]);
                assert.deepEqual([s.playerRejected,s.playerRetired,s.playerCallbackErrors,s.playerSimErrors],[0,0,0,0]);
                const fields=['playerChunkX','playerChunkZ','playerCellX','playerCellZ','routeVersion','playerTicks',
                    'playerMoves','residentMoves','playerSuspends','playerTimers','playerSimulations','playerDelivered','playerSimulated'];
                for(const key of fields)assert.ok(Number.isSafeInteger(s[key]),key);
                return Object.fromEntries(fields.map(key=>[key,s[key]]));
            }
            const before=await sample(-24,0,0);
            await batch(['rfalarm add RFSlow hop 4','rfalarm add RFSlow simhop 4']);
            const armed=await sample(-24,1,0);
            assert.deepEqual(armed,{...before,playerTimers:2,playerSimulations:1});
            await move(a,-360.5,-376.5);
            const moved=await sample(-23,1,0);
            assert.deepEqual(moved,{...armed,playerChunkX:-23,routeVersion:armed.routeVersion+1});
            assert.doesNotMatch(hopTrace(),/RF_(?:ALARM_(?:RESULT_)?(?:sim)?hop|SIM_COMMIT_simhop)_/);
            assert.deepEqual(a.messages,[]);
            await batch('rfclock release');
            held=false;
            for(const id of hopIds){
                await wait(completed(id),from,5000);
                await listen(a,id);
            }
            const after=await sample(-23,0,1);
            assert.ok(after.playerTicks>=moved.playerTicks+4);
            assert.deepEqual(after,{...moved,playerTicks:after.playerTicks,playerTimers:0,playerSimulations:0,
                playerDelivered:2,playerSimulated:1});
            assert.equal(a.messages.length,2);
            assert.deepEqual(a.messages.map(m=>m.match(/RF_ALARM_(?:sim)?hop_minecraft:overworld_-?\d+_-?\d+/)?.[0]).sort(),hopMarkers);
            assert.deepEqual(errors,[]);
            return {before,armed,moved,after,packets:a.messages.length};
        }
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
        // Leave the old session's final step in the Overworld while the new one runs in the Nether.
        const rejoin=text().length;
        let staleBeforeRelease;
        try {
            await batch('rfentity add RFFast stall 3');
            await wait('RF_ENTITY_HELD',rejoin,5000);
            await move(b,391.5,391.5,'the_nether');
            await batch(['rfalarm add RFFast oldsession 80','rfalarm add RFFast simstale 80']);
            b.closing=true;b.bot.end('test disconnect');
            await wait(completed('oldsession','STALE'),rejoin,6000);
            await wait(completed('simstale','STALE'),rejoin,6000);
            await wait('RF_ENTITY_RESULT_stall_STALE_owner=true',rejoin,6000);
            const back=await join('RFFast');
            await batch(['rfalarm add RFFast restored 6','rfalarm add RFFast simrestored 6']);
            for(const id of ['restored','simrestored']){
                await wait(completed(id),rejoin,5000);
                await listen(back,id);
                assert.equal(back.messages.filter(q=>q.includes('RF_ALARM_'+id+'_minecraft:the_nether_24_24')).length,1);
            }
            assert.deepEqual(committedSteps(text().slice(rejoin)),[['simrestored',6]]);
            staleBeforeRelease=checkHealth(await batch('regionforge status')).residentStale;
            assert.ok(!text().includes('RF_ENTITY_RESUMED',rejoin));
        } finally {
            await batch('rfentity release');
        }
        await wait('RF_ENTITY_RESUMED',rejoin,5000);
        const staleAfterRelease=nums(await until('regionforge status',s=>nums(s).residentStale>staleBeforeRelease,5000)).residentStale;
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
        for(const marker of ['RF_ENTITY_RESUMED','RF_ENTITY_RESULT_stall_','RF_ALARM_RESULT_oldsession_','RF_ALARM_RESULT_simstale_'])
            assert.equal(serverLines(text(),marker),1,'duplicate '+marker);
        assert.ok(!text().includes('RF_ENTITY_COMMIT_stall_'));
        for(const id of ['simoff','simstale','simcancel','cancelled','oldsession','uncommitted','failone'])
            assert.ok(clients.every(c=>!c.messages.some(q=>q.includes('RF_ALARM_'+id+'_'))),'leaked packet '+id);
        assert.deepEqual(errors,[]);
        // Hold RFSlow's cell so both alarms become due on the same pulse.
        const gap=text().length;
        await batch('rfclock arm');
        held=true;
        await wait('RF_CLOCK_HELD',gap,5000);
        const where='regionforge player RFSlow';
        const armed=await batch([where,'rfalarm add RFSlow gapclose 1','rfalarm add RFSlow gapwrite 1',where,'regionforge status']);
        const ticks=[...armed.matchAll(/\bplayerTicks=(\d+)/g)].map(m=>m[1]);
        assert.equal(ticks.length,2);
        assert.equal(ticks[0],ticks[1],'clock advanced during alarm registration');
        assert.equal(nums(armed).playerTimers,2);
        a.closing=true;
        await batch('rfclock release');
        held=false;
        await wait('RF_ALARM_RESULT_gapwrite_',gap,5000);
        const closed=checkHealth(await until('regionforge status',s=>a.ended&&nums(s).playerSessions===1,5000));
        const trace=text().slice(gap);
        const closure=trace.match(/RF_(?:ALARM_RESULT_gap\w+_owner|GAP_BEFORE_CLEANUP)=\w+/g);
        assert.deepEqual(closure,
            [completed('gapclose'),'RF_GAP_BEFORE_CLEANUP=true',completed('gapwrite','STALE')]);
        assert.doesNotMatch(trace,/RF_ALARM_gapwrite_/);
        assert.deepEqual([closed.playerDelivered-end.playerDelivered,closed.playerRetired-end.playerRetired,closed.playerTimers],[1,1,0]);
        assert.deepEqual(errors,[]);
        console.log('PASS player transfer, active stall, cross-dimension, cancellation, disconnect and replay guard',
           JSON.stringify({before,after,slow:q1.playerTicks-p1.playerTicks,fast:q2.playerTicks-p2.playerTicks,saved}));
        return {before,after,slowDelta:q1.playerTicks-p1.playerTicks,fastDelta:q2.playerTicks-p2.playerTicks,
            staleBeforeRelease,staleAfterRelease,closure,confirmedSwaps:6,savedWhileBlocked:true,
            simulated:end.playerSimulated,computations,simulationSteps:computations.reduce((n,entry)=>n+entry[1],0),
            moves:end.playerMoves,retired:end.playerRetired,invalid:end.campfireInvalid,steps:end.campfireSteps,
            delivered:end.playerDelivered,callbackErrors:end.playerCallbackErrors,packets:clients.map(c=>c.messages.length),saved};
    } finally {
        if(held)await batch('rfclock release');
        for(const c of clients)if(!c.ended){c.closing=true;c.bot.end('shutdown')}
    }
});

// Include the final flush and shutdown so late writes or duplicate outcomes cannot escape the check.
if(mode==='hop'){
    const trace=hopTrace();
    const writes=(trace.match(/RF_ALARM_(?:sim)?hop_\S+/g)??[]).sort();
    const outcomes=(trace.match(/RF_ALARM_RESULT_(?:sim)?hop_\S+/g)??[]).sort();
    const commits=committedSteps(trace);
    assert.deepEqual(writes,hopMarkers);
    assert.deepEqual(outcomes,hopIds.map(id=>completed(id)).sort());
    assert.deepEqual(commits,[['simhop',4]]);
    Object.assign(results.runs[0],{writes,outcomes,commits});
}

function stoppedFires(finished){
    const disk=openTestSave(realpathSync(root),results.world);
    const drops=[...disk.entityChunks()].flatMap(c=>c.Entities).filter(e=>e.id==='minecraft:item');
    assert.equal(drops.length,finished ? 2 : 0);
    return sites.map((site,i)=>{
        const [x,y,z]=site.split(' ').map(Number), food=i ? 'beef' : 'porkchop';
        const c=disk.read('','region',x>>4,z>>4);
        const fires=c.block_entities.filter(b=>b.x===x && b.y===y && b.z===z);
        assert.equal(fires.length,1);
        const fire=fires[0], progress=fire.CookingTimes[0];
        assert.equal(fire.id,'minecraft:campfire');
        assert.equal(fire.CookingTotalTimes[0],600);
        assert.deepEqual(fire.Items,finished ? [] : [{Slot:0,id:'minecraft:'+food,Count:1}]);
        if(finished){
            assert.equal(progress,600);
            assert.ok(drops.some(e=>e.Item.id==='minecraft:cooked_'+food && e.Item.Count===1
                && Math.hypot(e.Pos[0]-x,e.Pos[1]-y,e.Pos[2]-z)<=8),'missing cooked item at '+site);
        }else assert.ok(progress>=results.runs[0].saved[i] && progress<600);
        return {progress,tick:c.LastUpdate[0]*2**32+(c.LastUpdate[1]>>>0)};
    });
}

if(mode==='probe')results.runs[0].stopped=stoppedFires(false);
if(mode==='probe')await session(async({batch,until})=>{
    await until(loaded,okLoad);
    const out=await batch([...state,'time query gametime']);
    const reopened=values(out),tick=Number(out.match(/The time is (\d+)/)?.[1]);
    for(const [i,{progress,tick:last}] of results.runs[0].stopped.entries())
        assert.ok(reopened[i]>=progress && reopened[i]<600 && reopened[i]-progress<=tick-last,
            'restart progress outside the elapsed game ticks');
    assert.match(await batch('data get block '+slow+' Items'),/minecraft:porkchop/);
    assert.match(await batch('data get block '+fast+' Items'),/minecraft:beef/);
    const current=checkHealth(await until('regionforge status',s=>nums(s).campfireSteps>=6));
    assert.equal(current.playerTimers,0);
    assert.equal(current.playerSessions,0);
    // Let the saved recipes run to completion without overwriting the restored counters.
    const confirm=['execute positioned '+fast+' if entity @e[type=item,distance=..8,nbt={Item:{id:"minecraft:cooked_beef",Count:1b}}] run say RF_BEEF',
      'execute positioned '+slow+' if entity @e[type=item,distance=..8,nbt={Item:{id:"minecraft:cooked_porkchop",Count:1b}}] run say RF_PORK'];
    await until(confirm,s=>s.includes('[Server] RF_BEEF')&&s.includes('[Server] RF_PORK'));
    const completed=values(await batch(state));
    assert.deepEqual(completed,[600,600]);
    const count=await batch(['scoreboard objectives add deliveries dummy',
       'execute store result score items deliveries run execute if entity @e[type=item]',
       'execute if score items deliveries matches 2 run say RF_EXACT_OUTPUT']);
    assert.match(count,/\[Server\] RF_EXACT_OUTPUT/);
    for(const pos of sites)assert.match(await batch('data get block '+pos+' Items'),/block data: \[\]/);
    const after=checkHealth(await until('regionforge status',s=>nums(s).campfireActive===0,2000));
    assert.equal(after.campfireActive,0);
    // Each loaded fire may take one vanilla visit before admission and one at completion.
    assert.ok(after.campfireSteps>=reopened.reduce((n,v)=>n+Math.max(0,598-v),0),'missing regional cooking steps');
    console.log('PASS saved counters, two restored recipes and exactly two output items',reopened);
    return {reopened,tick,completed,steps:after.campfireSteps,exactlyTwoItems:true,errors:after.residentErrors};
});
if(mode==='probe')results.runs[1].stopped=stoppedFires(true);
if(snapshot){
    const nbt=createRequire(import.meta.url)('prismarine-nbt');
    const file=joinPath(realpathSync(root),results.world,'playerdata',snapshotPlayer+'.dat');
    assert.equal(realpathSync(file),file);
    const p=nbt.simplify(nbt.parseUncompressed(gunzipSync(readFileSync(file),{maxOutputLength:16*1024*1024}),'big'));
    assert.equal(p.UUID.map(n=>(n>>>0).toString(16).padStart(8,'0')).join(''),snapshotPlayer.replaceAll('-',''));
    assert.deepEqual(p.Tags.sort(),['ok_clockfresh','ok_mailfresh']);
    results.runs[0].savedTags=p.Tags;
}
save();

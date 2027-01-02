// One loopback player, two alarms due on the same regional pulse.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {createRequire} from 'node:module';
import {checkFixture} from './forge-matrix.mjs';
import {lab,nums} from './lab.mjs';
import {followTeleports} from './teleport.mjs';
import {preflight} from './test-policy.mjs';

const [root,profile,...extra]=process.argv.slice(2);
assert.ok(root && /^[a-z0-9-]{1,30}$/.test(profile??'') && !extra.length,
    'node test/integration/player-reentry.mjs <v2-probe or v2-api> <fresh profile>');
const mc=createRequire(import.meta.url)('minecraft-protocol');
preflight(root);
const core='regionforge-1.20.1-0.5.9.jar',probe='regionforgeprobe.jar';
const inventory=()=>checkFixture(root,'v2-probe',core,probe);
const jars=inventory();
assert.deepEqual(Object.keys(jars).sort(),[core,probe]);

async function exercise({port,batch,until,wait,text}){
    const username='RFReentry',where='regionforge player '+username;
    const bot=mc.createClient({host:'127.0.0.1',port,username,version:'1.20.1',auth:'offline',hideErrors:true});
    const errors=[];
    let position,chunks=0,closing=false;
    bot.on('error',e=>{if(!closing)errors.push(e.message)});
    bot.on('end',()=>{if(!closing)errors.push('unexpected disconnect')});
    bot.on('map_chunk',()=>chunks++);
    followTeleports(bot,p=>{position=p});
    try{
        await until('list',s=>{
            assert.deepEqual(errors,[]);
            return s.includes(username) && position && chunks;
        },30000);
        await batch('tp '+username+' -376.5 80 -376.5');
        await until(where,s=>position.x===-376.5 && position.z===-376.5
            && nums(s).playerChunkX===-24 && nums(s).playerChunkZ===-24);
        // ClockProbe holds this exact cell. Neither registration can straddle a pulse.
        const from=text().length;
        await batch('rfclock arm');
        try{
            await wait('RF_CLOCK_HELD',from,5000);
            const armed=await batch([where,'rfplayerreentry',where,'regionforge status']);
            assert.match(armed,/RF_PLAYER_REENTRY_ARMED/);
            const ticks=[...armed.matchAll(/\bplayerTicks=(\d+)/g)].map(m=>+m[1]);
            assert.equal(ticks.length,2);
            assert.equal(ticks[0],ticks[1],'clock advanced during registration');
            assert.equal(nums(armed).playerTimers,2);
        }finally{
            await batch('rfclock release');
        }
        await wait('RF_PLAYER_REENTRY_DONE ',from,10000);
        const status=nums(await batch('regionforge status'));
        const records=[...text().slice(from).matchAll(/RF_PLAYER_REENTRY_DONE trace=(\S*) outcomes=(\S+)/g)];
        assert.equal(records.length,1);
        const [,trace,outcomes]=records[0];
        assert.equal(outcomes,'COMMITTED,COMMITTED');
        assert.equal(trace,'enter,return,second','second player alarm ran inside the first callback');
        const {playerSessions,playerDelivered,playerTimers,playerCallbackErrors,playerRejected}=status;
        assert.deepEqual([playerSessions,playerDelivered,playerTimers,playerCallbackErrors,playerRejected],[1,2,0,0,0]);
        assert.deepEqual(errors,[]);
        // Disconnect with both kinds of job pending. No action may reach a later session.
        const left=text().length;
        const armed=nums(await batch(['rfalarm add '+username+' departing 600',
            'rfalarm add '+username+' simdeparting 600','regionforge status']));
        assert.deepEqual([armed.playerTimers,armed.playerSimulations],[2,1]);
        closing=true;
        bot.end('session complete');
        for(const id of ['departing','simdeparting'])
            await wait('RF_ALARM_RESULT_'+id+'_STALE_owner=true',left,10000);
        const after=nums(await batch('regionforge status'));
        assert.deepEqual([after.playerSessions,after.playerTimers,after.playerSimulations,after.residentCount,
            after.playerDelivered,after.playerRetired,after.playerCallbackErrors],[0,0,0,0,2,2,0]);
        assert.doesNotMatch(text().slice(left),/RF_ALARM_(?:sim)?departing_/);
        return {trace,outcomes,playerDelivered,playerTimers,playerCallbackErrors,retiredOnLogout:after.playerRetired};
    }finally{
        if(!closing){closing=true;bot.end('shutdown')}
    }
}

const props=path.join(fs.realpathSync(root),'server.properties');
function regular(){
    const stat=fs.lstatSync(props);
    assert.ok(stat.isFile()&&stat.nlink===1);
}
regular();
const original=fs.readFileSync(props);
try{
    const {session,save,results}=lab(root,profile,'probe','player-reentry',{clients:true});
    assert.deepEqual(results.sha256,jars);
    await session(exercise);
    assert.deepEqual(inventory(),jars);
    save();
}finally{
    regular();
    fs.writeFileSync(props,original);
}

// Controlled, loopback-only tests of the vanilla AI goals at actual player positions.
import {followTeleports} from './teleport.mjs';
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {lab,nums} from './lab.mjs';
const mc=createRequire(import.meta.url)('minecraft-protocol');

const [root,profile,mode='auto']=process.argv.slice(2);
assert.ok(['baseline','auto','guard'].includes(mode));
const {session,save}=lab(root,profile,mode,'goals',{clients:true});
await session(async ({port,batch,until,delay})=>{
    const users=['RFNear','RFDistant','RFNorth','RFSouth'],clients=[];
    const errors=[],choices=[];
    let closing=false;
    const status='regionforge status';
    const marker=(mob,key)=>'execute as @e[tag='+mob+',limit=1] on target if entity @s[name='+key+'] run say RF_GOAL_'+key;
    const place=(name,x,z=0)=>'tp '+name+' '+x+' 101 '+z;
    const hand=(name,item)=>'item replace entity '+name+' weapon.mainhand with '+item;
    const cow='summon cow 0.5 101 0.5 {Tags:["testcow"],PersistenceRequired:1b}';
    const enemy='summon zombie 0.5 101 0.5 {Tags:["testmob"],PersistenceRequired:1b}';
    const cleanup=async mob=>{await batch('kill @e[tag='+mob+']');await delay(1250)};
    async function choose(positive,round) {
        const who=positive?'RFNear':'RFDistant';
        const far=positive?'RFDistant':'RFNear';
        await batch([place(who,positive?8:-8),place(far,positive?-7:7),hand(who,'wheat'),hand(far,'stone'),cow]);
        const box='execute positioned '+(positive?'8':'-8')+' 101 0 if entity @e[tag=testcow,distance=..3.5] run say RF_COW_OK';
        await until(box,s=>s.includes('[Server] RF_COW_OK'),12000);
        choices.push([round,'wheat',who]);
        await cleanup('testcow');
        await batch([place(who,positive?7:-7),place(far,positive?-4:4),
            'gamemode spectator '+far,'gamemode survival '+who,'effect give '+who+' resistance 120 4 true',enemy]);
        await until(marker('testmob',who),s=>s.includes('['+who+'] RF_GOAL_'+who),12000);
        choices.push([round,'combat',who]);
        await cleanup('testmob');
        await batch(['gamemode creative '+far,'gamemode creative '+who]);
    }
    try{
        await batch(['difficulty normal','time set midnight','gamerule doMobLoot false','gamerule mobGriefing false',
            'forceload add -32 -32 31 31','forceload add 384 384','forceload add -384 -384']);
        await until(['execute if loaded -32 100 -32 run say RF_LEFT','execute if loaded 31 100 31 run say RF_RIGHT',
            'execute if loaded 384 100 384 run say RF_EAST','execute if loaded -384 100 -384 run say RF_WEST'],
            s=>['LEFT','RIGHT','EAST','WEST'].every(k=>s.includes('[Server] RF_'+k)));
        await batch(['fill -31 100 -31 30 100 30 smooth_stone','fill 384 100 384 399 100 399 stone',
            'fill -384 100 -384 -369 100 -369 stone']);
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
        await batch([place('RFNorth',389,389),place('RFSouth',-379,-379),hand('RFNorth','wheat'),hand('RFSouth','wheat')]);
        const proof=[];
        const modes=mode==='auto'?['auto','safe','off','auto']:[mode,mode];
        for(const [i,option] of modes.entries()){
            if(mode==='auto')await batch('regionforge '+option);
            const raw=mode==='baseline'?'':await batch(status);
            const start=nums(raw);
            if(mode!=='baseline')assert.ok(raw.includes('goalPlayerFilter='+(option==='auto')));
            await choose(i%2===0,i);
            if(mode!=='baseline'){
                const end=nums(await batch(status)), searches=end.goalQueries-start.goalQueries,excluded=end.goalExcluded-start.goalExcluded;
                assert.ok(Number.isSafeInteger(searches)&&Number.isSafeInteger(excluded));
                if(option==='auto')assert.ok(searches>0&&excluded>=2,'far players were not filtered by stock AI');
                else assert.equal(searches+excluded,0);
                proof.push({option,searches,excluded});
            }
        }
        assert.deepEqual(errors,[]);
        assert.ok(clients.every(x=>x.chunks>0&&x.tp>1));
        await batch('forceload remove all');
        return {players:clients.length,choices,proof};
    } finally {
        closing=true;
        for(const c of clients)c.bot.end('test completed');
    }
});
save();

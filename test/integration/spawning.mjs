// Exercise both spawn visitors in an unmodified game loop. The command
// calls the list visitor. The tick loop calls the short-circuit visitor.
import {followTeleports} from './teleport.mjs';
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {lab,nums} from './lab.mjs';
const mc=createRequire(import.meta.url)('minecraft-protocol');
const [dir,profile,mode='auto']=process.argv.slice(2);
assert.ok(['auto','guard','disabled'].includes(mode));
const {session,save}=lab(dir,profile,mode,'spawning',{clients:true});
await session(async({port,batch,delay,until})=>{
    const clients=[],errors=[],rounds=[];
    let stopping=false;
    const wait=async predicate=>{
        const end=Date.now()+18000;
        while(!predicate()){
            assert.deepEqual(errors,[]);
            if(Date.now()>end)throw Error('login, disconnect or teleport timeout');
            await delay(30);
        }
    };
    const connect=async id=>{
        const username='RFSpawn'+id;
        const bot=mc.createClient({host:'127.0.0.1',port,username,version:'1.20.1',auth:'offline',hideErrors:true});
        const c={bot,username,positions:0,closed:false};
        clients[id]=c;
        bot.on('error',e=>{if(!stopping&&!c.retiring)errors.push(e.message)});
        bot.on('end',()=>{c.closed=true;if(!stopping&&!c.retiring)errors.push('disconnected')});
        followTeleports(bot,p=>{c.positions++;});
        await wait(()=>c.positions>0);
    };
    const teleport=async(id,xyz,dimension='overworld')=>{
        const c=clients[id],before=c.positions;
        await batch('execute in minecraft:'+dimension+' run tp '+c.username+' '+xyz);
        await wait(()=>c.positions>before);
    };
    const inspect=async(label,policy,expected,full=true)=>{
        const on=mode==='auto'&&policy==='auto';
        const status=async()=>{
            const output=await batch('regionforge status');
            assert.ok(output.includes('spawnFilter='+on+' '));
            return nums(output);
        };
        // Let the distance manager consume the move, then require the very
        // first query to be correct. Do not retry a wrong answer.
        await delay(250);
        const before=await status();
        const out=await batch(['execute positioned 8 106 8 run regionforge nearby',
            'execute positioned -504 106 -248 run regionforge nearby']);
        const results=Array.from(out.matchAll(/spawnChunk=(-?\d+,-?\d+) spawnNearby=(\d+)/g));
        assert.deepEqual(results.map(m=>m[1]),['0,0','-32,-16']);
        const counts=results.map(m=>Number(m[2]));
        assert.deepEqual(counts,expected,label);
        await delay(120);
        const after=await status();
        const row={label,policy,counts};
        for(const name of ['spawnAny','spawnLists','spawnExcluded']){
            const n=after[name]-before[name];
            assert.ok(Number.isSafeInteger(n)&&n>=0,name);
            if(on&&full)assert.ok(n>=(name==='spawnLists'?2:1),name+' inactive for '+label);
            else assert.equal(n,0,name+' active for '+label);
            row[name]=n;
        }
        assert.deepEqual(errors,[]);
        console.log(label,counts,row.spawnAny,row.spawnLists,row.spawnExcluded);
        rounds.push(row);
    };
    try{
        for(let i=0;i<4;i++)await connect(i);
        await teleport(0,'8.0 106 8.0');
        await teleport(1,'135.9999 106 8.0');
        await teleport(2,'9.0 197 8.0');
        await teleport(3,'-504.0 106 -248.0');
        await inspect('inside','auto',[3,1]);
        await teleport(1,'136.0 106 8.0');
        await inspect('edge','auto',[2,1]);
        await batch('gamemode spectator RFSpawn2');
        await inspect('spectator','auto',[1,1]);
        await teleport(1,'-119.9999 106 8.0');
        await inspect('negative','auto',[2,1]);
        await teleport(1,'-120.0 106 8.0');
        await inspect('west-edge','auto',[1,1]);
        await teleport(1,'-504.0 106 -248.0');
        await inspect('far','auto',[1,2]);
        await batch('regionforge safe');
        await teleport(1,'9.0 106 8.0');
        await inspect('serial','safe',[2,1]);
        await batch('regionforge off');
        await teleport(1,'-504.0 106 -248.0');
        await inspect('off','off',[1,2]);
        await batch('regionforge auto');
        await inspect('resume','auto',[1,2]);
        const prev=clients[1];prev.retiring=true;prev.bot.end('reconnect');
        await wait(()=>prev.closed);
        await until('execute unless entity @a[name=RFSpawn1] run say RF_GONE',s=>s.includes('[Server] RF_GONE'));
        await inspect('three','auto',[1,1],false);
        await connect(1);
        await teleport(1,'9.0 106 8.0');
        await inspect('rejoin','auto',[2,1]);
        await teleport(1,'8.0 106 8.0','the_nether');
        await inspect('nether','auto',[1,1],false);
        await teleport(1,'-504.0 106 -248.0');
        await batch('gamemode creative RFSpawn2');
        await inspect('return','auto',[2,2]);
        const builds=nums(await batch('regionforge status')).spawnBuilds;
        if(mode==='auto')assert.ok(builds>=4);
        else assert.equal(builds,0);
        return {rounds,builds,errors:errors.length};
    }finally{stopping=true;for(const c of clients)c.bot.end('done')}
});
save();

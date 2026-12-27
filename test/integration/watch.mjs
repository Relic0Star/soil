// Exercise the actual ordered stream of chunk additions AND removals. Two
// disjoint, fully preloaded windows isolate movement from generation timing.
import {followTeleports} from './teleport.mjs';
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {lab,nums} from './lab.mjs';
const mc=createRequire(import.meta.url)('minecraft-protocol');
const [root,profile,mode='auto']=process.argv.slice(2);
assert.ok(['auto','guard','disabled','baseline'].includes(mode));
const {session,save}=lab(root,profile,mode,'watch',{clients:true});
function visible(x,z) {
    const a=Math.max(0,Math.abs(x)-1), b=Math.max(0,Math.abs(z)-1);
    return Math.max(0,Math.max(a,b)-1)**2+Math.min(a,b)**2<16;
}
function windowAt(x,z) {
    const keys=new Set();
    for(let u=x-5;u<=x+5;u++)for(let v=z-5;v<=z+5;v++)if(visible(u-x,v-z))keys.add(u+','+v);
    assert.equal(keys.size,109);
    return keys;
}
function difference(was,now) {
    // Reference uses explicit set membership and an independent numeric sort.
    const changes=[];
    for(const k of was)if(!now.has(k))changes.push(['-',...k.split(',').map(Number)]);
    for(const k of now)if(!was.has(k))changes.push(['+',...k.split(',').map(Number)]);
    return changes.sort((a,b)=>a[1]-b[1]||a[2]-b[2]).map(([op,x,z])=>op+x+','+z);
}
const steps=[[0,0,101,5],[0,0,121,5]];
for(let a=-1;a<=1;a++)for(let b=-1;b<=1;b++)if(a||b){
    steps.push([a,b,101,8]);
    if(a===-1&&!b)steps.push([1,0,101,8],[-1,0,101,8]); // two-chunk fallback
    steps.push([0,0,101,8]);
}
assert.equal(steps.length,20);
await session(async ({port,batch,until,delay})=>{
    const players=[],errors=[],rounds=[];
    let closing=false,sequence=0;
    const wait=async pred=>{
        const end=Date.now()+20000;
        for(;;){
            assert.deepEqual(errors,[]);
            if(pred())return;
            if(Date.now()>end)throw Error('watch timeout '+JSON.stringify(players.map(p=>[p.pos,p.events.length,p.seen,p.center])));
            await delay(20);
        }
    };
    try{
        for(const c of [-32,32]){
            const lo=(c-6)*16,hi=(c+7)*16-1;
            await batch('forceload add '+lo+' '+lo+' '+hi+' '+hi);
            const warm=[];
            for(let a=-6;a<=6;a++)for(let b=-6;b<=6;b++)warm.push('execute if loaded '+((c+a)*16)+' 100 '+((c+b)*16)+' run say RF_WARM_'+warm.length);
            await until(warm,s=>(s.match(/\[Server\] RF_WARM_\d+/g)||[]).length===warm.length);
        }
        const move=async([a,b,y,d],initial=false)=>{
            const stamp='RF_WATCH_'+(++sequence), commands=[];
            for(const p of players){
                p.events=[];p.pos=null;
                const x=p.home+a,z=p.home+b;
                p.target=[16*x+d+.5,y,16*z+d+.5];
                p.next=windowAt(x,z);
                p.expected=difference(p.window,p.next);
                commands.push('tp '+p.name+' '+p.target.join(' '));
            }
            await batch(commands);
            await wait(()=>players.every(p=>p.pos&&p.target.every((v,i)=>p.pos[i]===v)&&p.events.length>=p.expected.length));
            await batch('tellraw @a '+JSON.stringify({text:stamp}));
            await wait(()=>players.every(p=>p.seen===stamp));
            for(const p of players){
                if(initial)assert.deepEqual([...p.events].sort(),[...p.expected].sort(),'initial watch');
                else assert.deepEqual(p.events,p.expected,'ordered watch stream '+p.name+' '+stamp);
                assert.deepEqual(p.center,[p.home+a,p.home+b],'client view center');
                p.window=p.next;
            }
            return players.reduce((n,p)=>n+p.events.length,0);
        };
        for(const home of [-32,32]){
            const name='RFWatch'+players.length;
            const bot=mc.createClient({host:'127.0.0.1',port,username:name,version:'1.20.1',auth:'offline',hideErrors:true});
            const p={name,bot,home,events:[],window:new Set()};
            players.push(p);
            bot.on('error',e=>{if(!closing)errors.push(e.message)});
            bot.on('end',()=>{if(!closing)errors.push('client disconnected')});
            bot.on('login',()=>bot.write('settings',{locale:'en_us',viewDistance:6,chatFlags:0,chatColors:true,skinParts:127,mainHand:1,enableTextFiltering:false,enableServerListing:false}));
            followTeleports(bot,q=>{p.pos=[q.x,q.y,q.z];});
            bot.on('update_view_position',q=>{p.center=[q.chunkX,q.chunkZ]});
            bot.on('map_chunk',q=>{
                if(!Buffer.isBuffer(q.chunkData)||!q.chunkData.length)errors.push('empty chunk');
                if(Math.abs(q.x)>20||Math.abs(q.z)>20)p.events.push('+'+q.x+','+q.z);
            });
            bot.on('unload_chunk',q=>{
                if(Math.abs(q.chunkX)>20||Math.abs(q.chunkZ)>20)p.events.push('-'+q.chunkX+','+q.chunkZ);
            });
            bot.on('system_chat',q=>{
                const part=JSON.parse(q.content),msg=typeof part==='string'?part:part.text;
                if(msg?.startsWith('RF_WATCH_'))p.seen=msg;
            });
            await wait(()=>p.pos&&p.center);
        }
        const initial=await move([0,0,101,8],true);
        for(const policy of (mode==='auto'?['auto','safe','off','auto']:['auto'])){
            if(mode==='auto')await batch('regionforge '+policy);
            const active=policy==='auto'&&mode==='auto';
            const inspect=async()=>{
                if(mode==='baseline')return {watchStayed:0,watchShifted:0,watchChanged:0,watchSkipped:0};
                const raw=await batch('regionforge status');
                assert.ok(raw.includes('watchDelta='+active));
                return nums(raw);
            };
            const first=await inspect();
            let packets=0;
            for(const step of steps)packets+=await move(step);
            const last=await inspect(),p={policy,steps:steps.length,packets};
            for(const key of ['watchStayed','watchShifted','watchChanged','watchSkipped'])p[key]=last[key]-first[key];
            assert.equal(packets,1072);
            assert.equal(p.watchShifted,active?32:0);
            assert.equal(p.watchChanged,active?896:0);
            assert.ok(active?p.watchStayed>=4:p.watchStayed===0);
            assert.equal(p.watchSkipped,p.watchStayed*121+(active?3520:0));
            rounds.push(p);
        }
        assert.deepEqual(errors,[]);
        return {players:players.length,initial,rounds};
    }finally{
        closing=true;
        for(const p of players)p.bot.end('test completed');
    }
});
save();

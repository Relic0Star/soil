// Two real protocol connections. Confirm large and small payloads byte-for-byte
// across a mode change on the same connection, and decode the destination chunks.
import {followTeleports} from './teleport.mjs';
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {lab,nums} from './lab.mjs';
const mc=createRequire(import.meta.url)('minecraft-protocol');
const [root,profile,mode='auto']=process.argv.slice(2);
assert.ok(['auto','guard','disabled','baseline'].includes(mode));
const offsets=[];
for(let x=-5;x<=5;x++)for(let z=-5;z<=5;z++){
    const a=Math.max(0,Math.abs(x)-1),b=Math.max(0,Math.abs(z)-1);
    if(Math.max(0,Math.max(a,b)-1)**2+Math.min(a,b)**2<16)offsets.push([x,z]);
}
assert.equal(offsets.length,109);
const ring=([x,z])=>Math.max(Math.abs(x),Math.abs(z));
const distance=([x,z])=>x*x+z*z;
const sorted=offsets.slice().sort((a,b)=>ring(a)-ring(b)||distance(a)-distance(b));
const {session,save}=lab(root,profile,mode,'packets',{clients:true});
await session(async ({port,batch,until,delay})=>{
    const clients=[],errors=[],proof=[];
    let closing=false;
    const wait=async cond=>{
        const end=Date.now()+30000;
        for(;;){
            assert.deepEqual(errors,[]);
            if(cond())return;
            if(Date.now()>end)throw Error('client packet timeout '+JSON.stringify(clients.map(c=>[c.chunks,c.positions.slice(-4),c.arrivals.slice(-4),c.receipts.length,c.flags])));
            await delay(40);
        }
    };
    const options=mode==='auto'?['auto','safe','off','auto']:[mode,mode];
    try{
        await batch(['gamerule doMobSpawning false','gamerule doDaylightCycle false',
            'forceload add -592 -592 -417 -417','forceload add 432 432 607 607']);
        await until(['execute if loaded 512 100 512 run say EAST_OK','execute if loaded -512 100 -512 run say WEST_OK'],
            s=>s.includes('[Server] EAST_OK')&&s.includes('[Server] WEST_OK'));
        for(const c of [-32,32]) {
            const required=offsets.map(([x,z],n)=>'execute if loaded '+((c+x)*16)+' 100 '+((c+z)*16)+' run say RF_WARM_'+n);
            await until(required,s=>(s.match(/\[Server\] RF_WARM_\d+/g)||[]).length===109);
        }
        await delay(450);
        for(const id of [0,1]){
            const username='RFCodec'+id;
            const bot=mc.createClient({host:'127.0.0.1',port,username,version:'1.20.1',auth:'offline',hideErrors:true});
            const row={bot,username,chunks:0,receipts:[],arrivals:[],positions:[],loaded:[],gone:[]};
            clients.push(row);
            bot.on('error',e=>{if(!closing)errors.push(e.message)});
            bot.on('end',()=>{if(!closing)errors.push('early disconnect')});
            bot.on('map_chunk',p=>{
                if(!Buffer.isBuffer(p.chunkData)||!p.chunkData.length)errors.push('invalid chunk');
                row.chunks++;
                if(Math.abs(p.x)>20&&Math.abs(p.z)>20)row.loaded.push([p.x,p.z]);
                if(p.x===p.z&&Math.abs(p.x)===32)row.arrivals.push(p.x);
            });
            bot.on('unload_chunk',p=>{
                if(Math.abs(p.chunkX)>20&&Math.abs(p.chunkZ)>20)row.gone.push([p.chunkX,p.chunkZ]);
            });
            bot.on('system_chat',p=>{
                try{
                    const component=JSON.parse(p.content);
                    const value=typeof component==='string'?component:component.text;
                    if(value?.startsWith('RF_CODEC_'))row.receipts.push(value);
                }catch(e){errors.push('malformed text')}
            });
            bot.on('login',()=>bot.write('settings',{locale:'en_us',viewDistance:6,chatFlags:0,chatColors:true,skinParts:127,mainHand:1,enableTextFiltering:false,enableServerListing:false}));
            followTeleports(bot,p=>{row.positions.push(p.x);row.flags=p.flags;});
            await wait(()=>row.positions.length&&row.chunks);
        }
        const expected=[];
        for(const [order,option] of options.entries()){
            if(mode==='auto')await batch('regionforge '+option);
            const inspect=async()=>{
                if(mode==='baseline')return {fastPackets:0,fastPacketBytes:0,orderedTransfers:0,orderedChunks:0};
                const raw=await batch('regionforge status');
                assert.ok(raw.includes('fastPacketCompression='+(option==='auto')));
                assert.ok(raw.includes('centerFirst='+(option==='auto')));
                return nums(raw);
            };
            const start=await inspect();
            const chunk=order%2?-32:32;
            const x=chunk*16+0.5;
            for(const c of clients){c.arrivals=[];c.positions=[];c.loaded=[];c.gone=[]}
            await batch(['fill '+(x-.5)+' 100 '+(x-.5)+' '+(x+6.5)+' 100 '+(x+6.5)+' stone',
                ...clients.map(c=>'tp '+c.username+' '+x+' 101 '+x)]);
            await wait(()=>clients.every(c=>c.arrivals.includes(chunk)&&c.positions.includes(x)&&c.loaded.length>=109));
            const active=option==='auto';
            const received=(active?sorted:offsets).map(([a,b])=>[a+chunk,b+chunk]);
            const unloaded=order?offsets.map(([a,b])=>[a-chunk,b-chunk]):[];
            for(const c of clients){
               assert.deepEqual(c.loaded,received,'destination chunk set/order');
               assert.deepEqual(c.gone,unloaded,'source unwatch order');
            }
            const messages=[12000,512,17408,24].map((len,i)=>'RF_CODEC_'+order+'_'+i+'_'+('aG317-Z'.repeat(Math.ceil(len/7))).slice(0,len));
            expected.push(...messages);
            await batch(messages.map(text=>'tellraw @a '+JSON.stringify({text})));
            await wait(()=>clients.every(c=>c.receipts.length>=expected.length));
            for(const c of clients)assert.deepEqual(c.receipts,expected);
            const end=await inspect();
            const packets=end.fastPackets-start.fastPackets,bytes=end.fastPacketBytes-start.fastPacketBytes;
            if(option==='auto')assert.ok(packets>=4&&bytes>=2*(12000+17408),'fast compression was not observed');
            else assert.deepEqual([packets,bytes],[0,0]);
            const transfers=end.orderedTransfers-start.orderedTransfers,visits=end.orderedChunks-start.orderedChunks;
            assert.deepEqual([transfers,visits],active?[2,218]:[0,0]);
            const counts=clients.map(c=>[c.loaded.length,c.gone.length,c.loaded.findIndex(([u,v])=>u===chunk&&v===chunk)+1]);
            proof.push({option,chunk,packets,bytes,transfers,visits,counts});
        }
        assert.deepEqual(errors,[]);
        return {players:2,verified:clients.map(c=>c.receipts.length),chunks:clients.map(c=>c.chunks),proof};
    }finally{
        closing=true;
        for(const c of clients)c.bot.end('test completed');
    }
});
save();

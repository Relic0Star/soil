// node test/integration/session-rejoin.mjs <utility-strict fixture> <fresh label>
// One loopback player, two consecutive connections, no probe or policy changes.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {createRequire} from 'node:module';
import {gunzipSync} from 'node:zlib';
import {lab,nums} from './lab.mjs';
import {followTeleports} from './teleport.mjs';
import {checkStrictSample,readStrictGates,strictPack} from './crowd-guards.mjs';

const require=createRequire(import.meta.url),mc=require('minecraft-protocol'),nbt=require('prismarine-nbt');
const [directory,label,...extra]=process.argv.slice(2);
assert.ok(directory&&label&&!extra.length,'session-rejoin.mjs <utility-strict fixture> <fresh label>');
assert.match(label,/^[a-z][a-z0-9-]{0,23}$/);
const root=fs.realpathSync(directory),file=name=>path.join(root,name);
const pack=strictPack(root),profile='rejoin-'+label,world='rf-residents-'+profile;
function privateFile(name){
    const f=file(name),stat=fs.lstatSync(f);
    assert.ok(stat.isFile()&&stat.nlink===1&&fs.realpathSync(f)===f,'Expected a private test file: '+name);
    return f;
}
const properties=privateFile('server.properties'),original=fs.readFileSync(properties);
const agreement=fs.readFileSync(privateFile('eula.txt'));
assert.match(agreement.toString(),/^eula=true\s*$/m);
for(const key of ['server-ip=127.0.0.1','online-mode=true','enable-rcon=false','enable-query=false'])
    assert.ok(original.toString().split(/\r?\n/).includes(key),key);
if(fs.existsSync(file('ops.json')))assert.deepEqual(JSON.parse(fs.readFileSync(privateFile('ops.json'),'utf8')),[]);
if(fs.existsSync(file('test-results')))assert.ok(fs.lstatSync(file('test-results')).isDirectory());
for(const name of [world,'test-results/'+world+'.log','test-results/'+world+'.json'])
    assert.ok(!fs.lstatSync(file(name),{throwIfNoEntry:false}),'Use a fresh label');

const name='RFRejoin',overworld='minecraft:overworld',nether='minecraft:the_nether';
const pos=[391.5,80,391.5],target=pos.join(' ');
const item={Slot:0,id:'minecraft:emerald',Count:7,tag:{soilSession:label}};
const tag=JSON.stringify(item.tag);
let uuid;
async function exercise({batch,until,port,delay}){
    const gates=readStrictGates(await batch('regionforge compat report 1'));
    const clients=[],errors=[],routes=[];
    async function waitFor(test,why){
        const end=Date.now()+30000;
        while(!test()){
            assert.deepEqual(errors,[]);
            if(Date.now()>end)throw Error(why);
            await delay(25);
        }
        assert.deepEqual(errors,[]);
    }
    async function join(dimension){
        const bot=mc.createClient({host:'127.0.0.1',port,username:name,version:'1.20.1',auth:'offline',hideErrors:true});
        const c={bot,worlds:[],chunks:0,positions:0,closing:false,ended:false};
        clients.push(c);
        bot.on('error',e=>{if(!c.closing)errors.push(e.message)});
        bot.on('kick_disconnect',p=>errors.push(JSON.stringify(p.reason)));
        bot.on('end',why=>{c.ended=true;if(!c.closing)errors.push('Unexpected disconnect '+why)});
        bot.on('login',p=>c.worlds.push(p.worldName));
        bot.on('respawn',p=>c.worlds.push(p.worldName));
        bot.on('map_chunk',()=>c.chunks++);
        bot.on('window_items',p=>{if(p.windowId===0)c.slot=p.items[36]});
        bot.on('set_slot',p=>{if(p.windowId===0&&p.slot===36)c.slot=p.item});
        followTeleports(bot,p=>{c.positions++;c.pos=[p.x,p.y,p.z]});
        await waitFor(()=>c.worlds.length&&c.positions&&c.chunks,'Missing login, teleport or chunk');
        assert.deepEqual(c.worlds,[dimension]);
        assert.match(bot.uuid,/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/);
        uuid??=bot.uuid;
        assert.equal(bot.uuid,uuid);
        return c;
    }
    async function logout(c){
        assert.deepEqual(errors,[]);
        c.closing=true;
        c.bot.end('session complete');
        await waitFor(()=>c.ended,'Client did not close');
        await until(['list','regionforge status'],s=>/There are 0 of a max of 4 players online/.test(s)
            &&nums(s).playerSessions===0&&nums(s).residentCount===0);
    }
    async function visit(c,dimension,move=true){
        if(move){
            const before=c.positions;
            await batch('execute in '+dimension+' run tp '+name+' '+target);
            await waitFor(()=>c.positions>before&&c.worlds.at(-1)===dimension,'Missing teleport to '+dimension);
        }
        assert.deepEqual(c.pos,pos);
        await waitFor(()=>c.slot?.present&&c.slot.itemCount===item.Count,'Missing hotbar update');
        assert.deepEqual(nbt.simplify(c.slot.nbtData),item.tag);
        const condition='execute in '+dimension+' positioned '+target+' if entity @a[name='+name+
            ',distance=..0.01,nbt={SelectedItemSlot:0,Inventory:[{Slot:0b,id:"'+item.id+'",Count:'+item.Count+
            'b,tag:'+tag+'}]}] unless data entity '+name+' Inventory[1] run say RF_REJOIN_ITEM';
        const out=await until([condition,'regionforge player '+name,'regionforge status'],s=>{
            const r=nums(s);
            return s.includes('[Server] RF_REJOIN_ITEM')&&s.includes('playerClock=active')
                &&s.includes('playerWorld='+dimension+' ')&&r.playerChunkX===24&&r.playerChunkZ===24
                &&r.playerTicks>0&&r.playerSessions===1;
        });
        const {playerTicks,routeVersion}=nums(out);
        routes.push({dimension,playerTicks,routeVersion,itemId:c.slot.itemId});
    }
    try{
        for(const dim of [overworld,nether]){
            const inDim='execute in '+dim+' ';
            await batch(inDim+'run forceload add 384 384');
            await until(inDim+'if loaded 391 80 391 run say RF_REJOIN_READY',s=>s.includes('[Server] RF_REJOIN_READY'));
            assert.match(await batch(inDim+'run fill 389 79 389 393 83 393 minecraft:bedrock hollow'),/Successfully filled/);
        }
        const first=await join(overworld);
        await batch('item replace entity '+name+' hotbar.0 with '+item.id+tag+' '+item.Count);
        await visit(first,overworld);
        await visit(first,nether);
        await logout(first);
        const second=await join(nether);
        // Inspect the restored dimension, location and inventory before any new command can set them.
        await visit(second,nether,false);
        await visit(second,overworld);
        await logout(second);
        assert.deepEqual(clients.map(c=>c.worlds),[[overworld,nether],[nether,overworld]]);
        for(const i of [1,3]){
            assert.ok(routes[i].routeVersion>routes[i-1].routeVersion);
            assert.ok(routes[i].playerTicks>=routes[i-1].playerTicks);
        }
        assert.ok(Number.isInteger(routes[0].itemId)&&routes.every(r=>r.itemId===routes[0].itemId));
        await batch([overworld,nether].map(dim=>'execute in '+dim+' run forceload remove 384 384'));
        assert.deepEqual(readStrictGates(await batch('regionforge compat report 1')),gates);
        const stats=nums(await batch('regionforge status'));
        for(const key of ['clockErrors','residentErrors','residentRejected','playerRejected','playerCallbackErrors',
            'playerSimErrors','playerTimers','playerSimulations','playerSessions','residentCount'])assert.equal(stats[key],0,key);
        assert.ok(stats.playerMoves>=2);
        assert.deepEqual(errors,[]);
        return {gates,protectedCounters:checkStrictSample(stats),routes,playerMoves:stats.playerMoves,
            connections:clients.map(({worlds,chunks,positions})=>({worlds,chunks,positions}))};
    }finally{
        for(const c of clients)if(!c.ended&&!c.closing){c.closing=true;c.bot.end('shutdown')}
    }
}

let run;
try{
    // The residents harness supplies a private port, temporary offline properties and graceful stop.
    run=lab(root,profile,'utility-strict','residents',{clients:true});
    assert.deepEqual(run.results.sha256,pack.sha256);
    await run.session(exercise);
}finally{
    fs.writeFileSync(privateFile('server.properties'),original);
    assert.deepEqual(fs.readFileSync(properties),original);
    assert.deepEqual(fs.readFileSync(privateFile('eula.txt')),agreement);
}
assert.deepEqual(strictPack(root),pack);
const data=fs.readFileSync(privateFile(world+'/playerdata/'+uuid+'.dat'));
const saved=nbt.simplify(nbt.parseUncompressed(gunzipSync(data,{maxOutputLength:16*1024*1024}),'big'));
assert.equal(saved.UUID.map(n=>(n>>>0).toString(16).padStart(8,'0')).join(''),uuid.replaceAll('-',''));
assert.equal(saved.Dimension,overworld);
assert.deepEqual(saved.Pos,pos);
assert.equal(saved.SelectedItemSlot,0);
assert.deepEqual(saved.Inventory,[item]);
run.results.persisted={dimension:saved.Dimension,pos:saved.Pos,item};
run.save();

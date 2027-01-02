// One vanilla 1.20.1 client on the three locked server-side mods. No probe or Forge handshake.
// node test/integration/container-reopen.mjs <utility-strict fixture> <fresh label>
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {createRequire} from 'node:module';
import {gunzipSync} from 'node:zlib';
import {openTestSave} from './anvil.mjs';
import {strictPack,readStrictGates} from './crowd-guards.mjs';
import {lab} from './lab.mjs';
import {followTeleports} from './teleport.mjs';

const require=createRequire(import.meta.url),mc=require('minecraft-protocol'),nbt=require('prismarine-nbt');
const [directory,label,...extra]=process.argv.slice(2);
assert.ok(directory&&label&&!extra.length&&/^[a-z0-9][a-z0-9-]{0,23}$/.test(label),'Pass a fixture and a fresh label');
const root=fs.realpathSync(directory),file=name=>path.join(root,name);
const {sha256}=strictPack(root),profile='menu-'+label,world='rf-viewers-'+profile;
for(const name of ['server.properties','eula.txt']){
    const st=fs.lstatSync(file(name));
    assert.ok(st.isFile()&&st.nlink===1);
}
const original=fs.readFileSync(file('server.properties'));
for(const key of ['online-mode=true','server-ip=127.0.0.1','enable-rcon=false'])
    assert.ok(original.toString().split(/\r?\n/).includes(key),key);
if(fs.existsSync(file('ops.json')))assert.deepEqual(JSON.parse(fs.readFileSync(file('ops.json'))),[]);
if(fs.existsSync(file('plugins')))assert.deepEqual(fs.readdirSync(file('plugins')),[]);
if(fs.existsSync(file('test-results')))assert.ok(fs.lstatSync(file('test-results')).isDirectory());
for(const suffix of ['.log','.json'])assert.ok(!fs.existsSync(file('test-results/'+world+suffix)),'Use a fresh label');

const username='RFMenu',location={x:6,y:80,z:6},pos='6 80 6';
let playerId;
const tag={shipment:'soil-menu',lot:17},stack={Slot:0,id:'minecraft:paper',Count:7,tag};
const expected='{Slot:0b,id:"minecraft:paper",Count:7b,tag:'+JSON.stringify(tag)+'}';
async function exercise({batch,until,port,delay}){
    const gates=readStrictGates(await batch('regionforge compat report 1'));
    await batch('forceload add 6 6');
    await until('execute if loaded '+pos+' run say RF_MENU_READY',s=>s.includes('[Server] RF_MENU_READY'));
    await batch(['fill 5 79 5 7 79 9 stone','setblock '+pos+' minecraft:barrel']);
    const bot=mc.createClient({host:'127.0.0.1',port,username,auth:'offline',version:'1.20.1',hideErrors:true});
    const opened=[],contents=[],changes=[],errors=[];
    let closing=false,position,chunks=0;
    bot.on('error',e=>errors.push(e.message));
    bot.on('end',reason=>{if(!closing)errors.push('disconnect '+reason)});
    bot.on('kick_disconnect',p=>errors.push(JSON.stringify(p.reason)));
    bot.on('map_chunk',()=>chunks++);
    bot.on('open_window',p=>opened.push(p.windowId));
    bot.on('window_items',p=>{if(p.windowId>0)contents.push(p)});
    bot.on('set_slot',p=>{if(p.windowId>0)changes.push(p)});
    followTeleports(bot,p=>{position=p});
    async function received(test,what){
        const end=Date.now()+20000;
        while(!test()){
            assert.deepEqual(errors,[]);
            assert.ok(Date.now()<end,'Missing '+what);
            await delay(20);
        }
    }
    async function open(sequence){
        bot.write('block_place',{hand:0,location,direction:1,cursorX:0.5,cursorY:1,cursorZ:0.5,insideBlock:false,sequence});
        await received(()=>opened.length>=sequence&&contents.some(p=>p.windowId===opened[sequence-1]),'barrel contents');
        const menu=contents.find(p=>p.windowId===opened[sequence-1]);
        assert.equal(menu.items.length,63);
        assert.equal(menu.carriedItem.present,false);
        return menu;
    }
    async function verify(open){
        const check='execute if block '+pos+' minecraft:barrel[open='+open+'] if data block '+pos+' Items['+expected+']'+
            ' unless data block '+pos+' Items[1] if entity @a[name='+username+'] unless data entity '+username+' Inventory[0]'+
            ' unless entity @e[type=minecraft:item,nbt={Item:{id:"minecraft:paper"}}] run say RF_MENU_EXACT';
        await until(check,s=>s.includes('[Server] RF_MENU_EXACT'),8000);
    }
    try {
        await received(()=>position&&chunks,'login and terrain');
        await batch(['gamemode survival '+username,'tp '+username+' 6.5 80 8.5 180 25']);
        await received(()=>position.x===6.5&&position.y===80&&position.z===8.5,'barrel teleport');
        const first=await open(1);
        assert.ok(first.items.every(item=>!item.present));
        // Hotbar 0 follows 27 barrel and 27 main inventory slots in the open menu.
        await batch('item replace entity '+username+' hotbar.0 with minecraft:paper'+JSON.stringify(tag)+' 7');
        const update=()=>changes.find(p=>p.windowId===first.windowId&&p.slot===54&&p.item.present);
        await received(update,'hotbar slot sync');
        const {windowId,stateId,item}=update();
        assert.ok(stateId>first.stateId);
        assert.equal(item.itemCount,stack.Count);
        assert.deepEqual(nbt.simplify(item.nbtData),tag);
        const empty={present:false};
        bot.write('window_click',{windowId,stateId,slot:54,mouseButton:0,mode:1,
            changedSlots:[{location:0,item},{location:54,item:empty}],cursorItem:empty});
        await verify(true);
        bot.write('close_window',{windowId});
        await verify(false);
        assert.match(await batch('save-all flush'),/Saved the game/);
        const second=await open(2);
        assert.notEqual(second.windowId,windowId);
        assert.deepEqual(second.items[0],item);
        assert.ok(second.items.slice(1).every(s=>!s.present));
        await verify(true);
        bot.write('close_window',{windowId:second.windowId});
        await verify(false);
        assert.deepEqual(readStrictGates(await batch('regionforge compat report 1')),gates);
        assert.equal(opened.length,2);
        assert.deepEqual(errors,[]);
        assert.match(bot.uuid,/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/);
        playerId=bot.uuid;
        return {clients:1,opened,slotUpdate:{slot:54,stateId},quickMove:{from:54,to:0},saved:true,
            playerItems:0,droppedPaper:0,blockedFeatures:gates.features.map(f=>f.feature)};
    } finally {
        closing=true;
        bot.end('menu check complete');
        await until('execute unless entity @a run say RF_MENU_LEFT',s=>s.includes('[Server] RF_MENU_LEFT'),10000);
    }
}

try {
    const {session,results,save}=lab(root,profile,'utility-strict','viewers',{clients:true});
    assert.deepEqual(results.sha256,sha256);
    await session(exercise);
    const disk=openTestSave(root,world);
    const barrels=disk.read('','region',0,0).block_entities.filter(b=>b.x===location.x&&b.y===location.y&&b.z===location.z);
    assert.equal(barrels.length,1);
    assert.equal(barrels[0].id,'minecraft:barrel');
    assert.deepEqual(barrels[0].Items,[stack]);
    const playerFile=file(world+'/playerdata/'+playerId+'.dat');
    const st=fs.lstatSync(playerFile);
    assert.ok(st.isFile()&&st.nlink===1&&fs.realpathSync(playerFile)===playerFile);
    const body=gunzipSync(fs.readFileSync(playerFile),{maxOutputLength:16*1024*1024});
    const player=nbt.simplify(nbt.parseUncompressed(body,'big'));
    assert.deepEqual(player.Inventory,[]);
    results.runs[0].savedPlayerItems=player.Inventory.length;
    for(const chunk of disk.entityChunks())
        assert.ok(chunk.Entities.every(e=>e.id!=='minecraft:item'||e.Item?.id!==stack.id),'Dropped paper in save');
    results.runs[0].savedBarrel=barrels[0].Items;
    assert.deepEqual(strictPack(root).sha256,sha256);
    save();
} finally {
    fs.writeFileSync(file('server.properties'),original);
}

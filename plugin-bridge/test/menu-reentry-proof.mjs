import assert from 'node:assert/strict';

const empty={present:false};
const callbacks=['open 1','aborted','open 2','reopened','pickup 49','close 1','done'];
const hooks=['GRANITE_REJECTED','OPEN_CLOSED','REOPENED','STACK_CLOSED','SETTLED'];
const bukkit=log=>[...log.matchAll(/^INFO: WITNESS reentry ([^\r\n]+)\r?$/gm)].map(m=>m[1]);
const forge=log=>[...log.matchAll(/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[SoilCheck\/\]: SOIL_REENTRY_(\w+)\r?$/gm)].map(m=>m[1]);
const none='unless data entity SoilTester Inventory[0]';
const marker='if data entity SoilTester Inventory[{Slot:13b,id:"minecraft:echo_shard",Count:5b}] '+
    'unless data entity SoilTester Inventory[1]';
const noDrops='unless entity @e[type=minecraft:item,nbt={Item:{id:"minecraft:echo_shard"}}]';

function verifyClosures(proof,log) {
    assert.deepEqual(bukkit(log),callbacks);
    assert.deepEqual(forge(log),hooks);
    const {windows}=proof;
    assert.equal(windows.length,2);
    assert.ok(windows.every(id=>Number.isInteger(id)&&id>0&&id<=100)&&windows[0]!==windows[1]);
    assert.deepEqual(proof,{windows,serverCloses:windows,callbacks,hooks,initial:[44,5],
        reopened:[49,5],restored:[13,5],cursor:0,drops:0,remaining:0});
}

// The first native window is visible on the wire but never becomes an active
// Bukkit view. Only the second one may dispatch InventoryCloseEvent.
async function exerciseClosures({bot,say,send,until,chat,plain,log}) {
    const opened=[],closed=[],contents=[],slots=[];
    const handlers={
        open_window:p=>opened.push(p),close_window:p=>closed.push(p.windowId),
        window_items:p=>contents.push(p),set_slot:p=>slots.push(p)
    };
    const wait=(fn,label)=>until(fn,'menu reentry '+label,10000,false);
    async function stages(n,m) {
        // The plugin and mod use separate log streams. Compare within each.
        await wait(()=>bukkit(log()).length>=n&&forge(log()).length>=m,callbacks[n-1]+' / '+hooks[m-1]);
        assert.deepEqual(bukkit(log()),callbacks.slice(0,n));
        assert.deepEqual(forge(log()),hooks.slice(0,m));
    }
    async function fence(label,inventory=marker,mode='survival') {
        const text='reentry proof '+label;
        say('execute if entity @a[name=SoilTester,gamemode='+mode+'] '+inventory+' '+noDrops+
            ' run tellraw SoilTester '+JSON.stringify({text}));
        await wait(()=>chat.some(p=>!p.overlay&&p.text===text),label+' inventory, mode and drops');
    }
    function initial(index) {
        assert.equal(opened.length,index+1);
        const {windowId,windowTitle,inventoryType}=opened[index];
        assert.equal(inventoryType,4); // generic_9x5
        assert.equal(plain(JSON.parse(windowTitle)),'Soil Reentry');
        const p=contents.find(p=>p.windowId===windowId);
        assert.ok(p&&p.items.length===81,'missing 45 + 36 slot menu');
        assert.deepEqual(p.carriedItem,empty);
        return p;
    }
    function only(packet,raw,stack) {
        assert.deepEqual(packet.items,Array.from({length:packet.items.length},(_,i)=>i===raw?stack:empty));
        assert.deepEqual(packet.carriedItem,empty);
        return [raw,packet.items[raw].itemCount];
    }
    for(const [event,fn] of Object.entries(handlers))bot.on(event,fn);
    try {
        say('gamemode survival SoilTester');
        await fence('ready',none);
        await send('soilhello reentryopen');
        await stages(2,2);
        await fence('aborted');
        const first=initial(0),stack=first.items[44];
        assert.ok(stack.present&&stack.itemCount===5);
        const origin=only(first,44,stack);
        assert.deepEqual(closed,[first.windowId]);

        await send('soilhello reentryagain');
        await stages(4,3);
        await fence('reopened');
        const second=initial(1),{windowId}=second;
        assert.notEqual(windowId,first.windowId);
        assert.deepEqual(closed,[first.windowId]);
        const reopened=only(second,49,stack);
        // Player slot 13 is four slots into the main inventory after the top.
        const revision=slots.findLast(p=>p.windowId===windowId)?.stateId??second.stateId;
        const from=contents.length,slotStart=slots.length;
        bot.write('window_click',{windowId,stateId:revision,slot:49,mode:0,mouseButton:0,
            changedSlots:[{location:49,item:empty}],cursorItem:stack});
        await stages(6,5);
        await fence('settled');
        assert.deepEqual(closed,[first.windowId,windowId]);
        // The correction must target the player's own inventory after the old
        // window closed, before cleanup can create any unrelated updates.
        const repairs=contents.slice(from);
        assert.ok(repairs.length>0,'missing post-pickup inventory correction');
        for(const p of repairs) {
            assert.equal(p.windowId,0);
            assert.equal(p.items.length,46);
            only(p,13,stack);
        }
        for(const p of slots.slice(slotStart))if(p.windowId===-1)assert.deepEqual(p.item,empty);
        const repaired=repairs.at(-1);
        await send('soilhello reentrydone');
        await stages(7,5);
        say('gamemode creative SoilTester');
        await fence('clean',none,'creative');
        const proof={windows:opened.map(p=>p.windowId),serverCloses:closed,callbacks:bukkit(log()),hooks:forge(log()),
            initial:origin,reopened,restored:only(repaired,13,stack),cursor:repaired.carriedItem.present?1:0,
            drops:0,remaining:0};
        verifyClosures(proof,log());
        return proof;
    } finally {
        for(const [event,fn] of Object.entries(handlers))bot.removeListener(event,fn);
    }
}

const broadcastStages=['open 1','ready 1','shift 36','merged','close 1','open 2','ready 2','close 2','done'];
const broadcastHooks=['ARMED','MOVED','CLOSE_1','REOPENED','CLOSE_2'];
const broadcastEvents=log=>[...log.matchAll(/^INFO: WITNESS broadcast ([^\r\n]+)\r?$/gm)].map(m=>m[1]);
const broadcastNative=log=>[...log.matchAll(/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[SoilCheck\/\]: SOIL_BROADCAST_(\w+)\r?$/gm)].map(m=>m[1]);

export function verifyMenuReentry(proof,log) {
    const {broadcast,...original}=proof;
    verifyClosures(original,log);
    assert.deepEqual(broadcastEvents(log),broadcastStages);
    assert.deepEqual(broadcastNative(log),broadcastHooks);
    const {windows,states}=broadcast;
    assert.equal(windows.length,2);
    assert.ok(windows.every(id=>Number.isInteger(id)&&id>0&&id<=100)&&windows[0]!==windows[1]);
    assert.equal(states.length,3);
    assert.ok(states.every(n=>Number.isInteger(n)&&n>=0&&n<=32767)&&new Set(states).size===3);
    assert.deepEqual(broadcast,{windows,states,serverCloses:[],callbacks:broadcastStages,hooks:broadcastHooks,
        seeded:[[36,7],[37,1]],shifted:[[0,7],[1,1]],merged:[[0,64],[1,1],[2,3]],
        reopened:[[0,64],[1,1],[2,3]],cursor:0,playerItems:0,drops:0});
}

export async function exerciseMenuReentry(options) {
    const original=await exerciseClosures(options);
    const broadcast=await exerciseBroadcast(options);
    const proof={...original,broadcast};
    verifyMenuReentry(proof,options.log());
    return proof;
}

// Shift-click predicts only the stone transfer. The client must learn about
// both ends of the separate diamond transfer from authoritative server packets.
async function exerciseBroadcast({bot,say,send,until,chat,plain,log}) {
    const opens=[],closed=[],updates=[];
    const handlers={
        open_window:p=>opens.push(p),close_window:p=>closed.push(p.windowId),
        window_items:p=>{if(p.windowId>0)updates.push(p)},
        set_slot:p=>{if(p.windowId>0||p.windowId===-1)updates.push(p)}
    };
    const seed='if data entity SoilTester Inventory[{Slot:9b,id:"minecraft:stone",Count:7b}] '+
        'if data entity SoilTester Inventory[{Slot:10b,id:"minecraft:diamond",Count:1b}] '+
        'unless data entity SoilTester Inventory[2]';
    const drops=['stone','diamond'].map(id=>
        'unless entity @e[type=minecraft:item,distance=..5,nbt={Item:{id:"minecraft:'+id+'"}}]').join(' ');
    const wait=(fn,label)=>until(fn,'menu broadcast '+label,10000,false);
    async function fence(label,inventory=none,mode='survival') {
        const text='broadcast proof '+label;
        say('execute at SoilTester if entity @a[name=SoilTester,gamemode='+mode+'] '+inventory+' '+drops+
            ' run tellraw SoilTester '+JSON.stringify({text}));
        await wait(()=>chat.some(p=>!p.overlay&&p.text===text),label+' inventory, mode and drops');
    }
    async function stages(n,m) {
        await wait(()=>broadcastEvents(log()).length>=n&&broadcastNative(log()).length>=m,broadcastStages[n-1]);
        assert.deepEqual(broadcastEvents(log()),broadcastStages.slice(0,n));
        assert.deepEqual(broadcastNative(log()),broadcastHooks.slice(0,m));
    }
    async function open(index) {
        await send('soilhello reentryopen');
        await stages(index===0?2:7,index===0?1:4);
        await fence('opened '+index,index===0?seed:none);
        assert.equal(opens.length,index+1);
        const {windowId,windowTitle,inventoryType}=opens[index];
        assert.equal(inventoryType,3); // generic_9x4
        assert.equal(plain(JSON.parse(windowTitle)),'Soil Broadcast');
        const first=updates.find(p=>p.windowId===windowId&&p.items);
        assert.ok(first&&first.items.length===72,'missing 36 + 36 slot menu');
        assert.deepEqual(first.carriedItem,empty);
        return first;
    }
    const counts=items=>items.flatMap((item,i)=>item.present?[[i,item.itemCount]]:[]);
    const layout=entries=>Array.from({length:72},(_,i)=>entries[i]??empty);
    function readback(id,start,predicted,expected) {
        let items=predicted.slice();
        for(const p of updates.slice(start)) {
            if(p.windowId===-1) {
                assert.equal(p.slot,-1);
                assert.deepEqual(p.item,empty);
                continue;
            }
            assert.equal(p.windowId,id);
            if(p.items) {
                assert.deepEqual(p.carriedItem,empty);
                items=p.items.slice();
            } else {
                assert.ok(Number.isInteger(p.slot)&&p.slot>=0&&p.slot<72);
                items[p.slot]=p.item;
            }
        }
        assert.deepEqual(items,expected,'wrong player or top inventory after broadcast');
        return items;
    }
    for(const [name,fn] of Object.entries(handlers))bot.on(name,fn);
    try {
        say('gamemode survival SoilTester');
        await fence('ready');
        say('item replace entity SoilTester inventory.0 with minecraft:stone 7');
        say('item replace entity SoilTester inventory.1 with minecraft:diamond 1');
        await fence('seeded',seed);
        const first=await open(0),{windowId}=first;
        const stone=first.items[36],diamond=first.items[37];
        assert.ok(stone.present&&stone.itemCount===7&&diamond.present&&diamond.itemCount===1);
        assert.notEqual(stone.itemId,diamond.itemId);
        assert.deepEqual(first.items,layout({36:stone,37:diamond}));
        const state=()=>updates.findLast(p=>p.windowId===windowId).stateId;
        const states=[state()];
        let start=updates.length;
        bot.write('window_click',{windowId,stateId:states[0],slot:36,mode:1,mouseButton:0,
            changedSlots:[{location:0,item:stone},{location:36,item:empty}],cursorItem:empty});
        await stages(3,2);
        await fence('shifted');
        const shifted=readback(windowId,start,layout({0:stone,37:diamond}),layout({0:stone,1:diamond}));
        states.push(state());
        start=updates.length;
        await send('soilhello reentryagain');
        await stages(4,2);
        await fence('merged');
        const merged=readback(windowId,start,shifted,
            layout({0:{...stone,itemCount:64},1:diamond,2:{...stone,itemCount:3}}));
        states.push(state());
        bot.write('close_window',{windowId});
        await stages(5,3);
        const second=await open(1);
        assert.notEqual(second.windowId,windowId);
        assert.deepEqual(second.items,merged,'reopened menu lost a stack or changed its identity');
        bot.write('close_window',{windowId:second.windowId});
        await stages(8,5);
        await send('soilhello reentrydone');
        await stages(9,5);
        say('gamemode creative SoilTester');
        await fence('clean',none,'creative');
        return {windows:opens.map(p=>p.windowId),states,serverCloses:closed,
            callbacks:broadcastEvents(log()),hooks:broadcastNative(log()),seeded:counts(first.items),
            shifted:counts(shifted),merged:counts(merged),reopened:counts(second.items),
            cursor:second.carriedItem.present?1:0,playerItems:counts(second.items.slice(36)).length,drops:0};
    } finally {
        for(const [name,fn] of Object.entries(handlers))bot.removeListener(name,fn);
    }
}

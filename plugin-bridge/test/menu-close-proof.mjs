import assert from 'node:assert/strict';

const empty={present:false};
const closedEvents=log=>[...log.matchAll(/^INFO: WITNESS toss close (\d+)\r?$/gm)].map(m=>Number(m[1]));
const tossed=log=>[...log.matchAll(/SOIL_TOSS_CLOSED (slot|cursor)\r?$/gm)].map(m=>m[1]);
const drops='@e[type=minecraft:item,tag=soil_toss]';

function verifyToss(proof,log) {
    const {windows}=proof;
    assert.equal(windows.length,3);
    assert.equal(new Set(windows).size,3);
    assert.deepEqual(closedEvents(log),[1,2,3]);
    assert.deepEqual(tossed(log),['slot','cursor']);
    assert.deepEqual(proof,{windows,serverCloses:windows.slice(0,2),callbacks:[1,2,3],
        remaining:[3,2,0],dropped:{emerald:1,amethyst_shard:2},entities:2,playerItems:0});
}

// Forge's ItemTossEvent listener closes this window before the drop enters the world.
// Reopen the same top twice. Packet, close-event and world views must all agree.
async function exerciseToss({bot,say,send,until,chat,plain,log}) {
    const windows=[],serverCloses=[],contents=[];
    const handlers={
        open_window:p=>{
            assert.equal(p.inventoryType,0);
            assert.equal(plain(JSON.parse(p.windowTitle)),'Soil Toss');
            windows.push(p.windowId);
        },
        close_window:p=>serverCloses.push(p.windowId),
        window_items:p=>{if(p.windowId>0)contents.push(p)}
    };
    const wait=(test,label)=>until(test,'toss '+label,10000,false);
    async function fence(label,condition='',mode='survival') {
        const text='toss proof '+label;
        say('execute if entity @a[name=SoilTester,gamemode='+mode+'] unless data entity SoilTester Inventory[0] '+
            condition+' run tellraw SoilTester '+JSON.stringify({text}));
        await wait(()=>chat.some(p=>!p.overlay&&p.text===text),label);
    }
    async function open(n) {
        await send('soilhello toss');
        const find=()=>contents.find(p=>p.windowId===windows[n-1]);
        await wait(find,'open '+n);
        assert.equal(windows.length,n);
        const menu=find();
        assert.equal(menu.items.length,45);
        assert.deepEqual(menu.carriedItem,empty);
        assert.ok(menu.items.slice(2).every(s=>!s.present));
        return menu;
    }
    function click({windowId,stateId},slot,mode,changedSlots,cursorItem) {
        bot.write('window_click',{windowId,stateId,slot,mode,mouseButton:0,changedSlots,cursorItem});
    }
    for(const [name,fn] of Object.entries(handlers)) bot.on(name,fn);
    try {
        say('gamemode survival SoilTester');
        await fence('ready','unless entity '+drops);
        const first=await open(1);
        assert.equal(first.items[0].itemCount,1);
        assert.equal(first.items[1].itemCount,2);
        click(first,0,4,[{location:0,item:empty}],empty);
        await wait(()=>serverCloses.length>=1 && tossed(log()).length>=1,'slot close');
        const one='if entity @e[type=minecraft:item,tag=soil_toss,nbt={Item:{id:"minecraft:emerald",Count:1b}}]';
        const two='if entity @e[type=minecraft:item,tag=soil_toss,nbt={Item:{id:"minecraft:amethyst_shard",Count:2b}}]';
        await fence('slot',one);
        const second=await open(2);
        assert.deepEqual(second.items,[empty,...first.items.slice(1)]);
        // Two consecutive actions in a single round trip must keep the same state ID.
        click(second,1,0,[{location:1,item:empty}],second.items[1]);
        click(second,-999,0,[],empty);
        await wait(()=>serverCloses.length>=2 && tossed(log()).length>=2,'cursor close');
        await fence('cursor',one+' '+two);
        const last=await open(3);
        assert.ok(last.items.every(s=>!s.present));
        bot.write('close_window',{windowId:last.windowId});
        await wait(()=>closedEvents(log()).length>=3,'empty close');
        say('execute as '+drops+' run tellraw SoilTester {"text":"toss entity"}');
        await fence('counted',one+' '+two);
        const entities=chat.filter(p=>!p.overlay&&p.text==='toss entity').length;
        say('kill '+drops);
        say('gamemode creative SoilTester');
        await fence('restored','unless entity '+drops,'creative');
        const remaining=[first,second,last].map(p=>p.items.reduce((n,s)=>n+(s.present?s.itemCount:0),0));
        const proof={windows,serverCloses,callbacks:closedEvents(log()),remaining,entities,
            dropped:{emerald:first.items[0].itemCount,amethyst_shard:second.items[1].itemCount},playerItems:0};
        verifyToss(proof,log());
        return proof;
    } finally {
        for(const [name,fn] of Object.entries(handlers)) bot.removeListener(name,fn);
    }
}

const refillStages=['open 1','drop 0','balance 0','added 1','close 1','open 2','close 2','done'];
const nativeStages=['DEBITED 0','VISIBLE 1'];
const refillEvents=log=>[...log.matchAll(/^INFO: WITNESS refill ([^\r\n]+)\r?$/gm)].map(m=>m[1]);
const nativeEvents=log=>[...log.matchAll(/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[SoilCheck\/\]: SOIL_REFILL_([^\r\n]+)\r?$/gm)].map(m=>m[1]);
const recloseEvents=log=>({
    plugin:[...log.matchAll(/^INFO: WITNESS reclose ([^\r\n]+)\r?$/gm)].map(m=>m[1]),
    forge:[...log.matchAll(/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[SoilCheck\/\]: SOIL_RECLOSE_RETURNED ([^\r\n]+)\r?$/gm)].map(m=>m[1])
});
const hotStages=['open','drop','saved 0 3','disabled','enabled','restored','closed'];
const hotForgeStages=['DEBITED','RETURNED','CLOSED'];
const hotEvents=log=>[...log.matchAll(/^INFO: WITNESS hotclose ([^\r\n]+)\r?$/gm)].map(m=>m[1]);
const hotForgeEvents=log=>[...log.matchAll(/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[SoilCheck\/\]: SOIL_HOTCLOSE_([^\r\n]+)\r?$/gm)].map(m=>m[1]);

function verifyHotClose(proof,log) {
    const {windows}=proof;
    assert.equal(windows.length,2);
    assert.ok(windows.every(id=>Number.isInteger(id)&&id>0&&id<=100)&&windows[0]!==windows[1]);
    assert.deepEqual(hotEvents(log),hotStages);
    assert.deepEqual(hotForgeEvents(log),hotForgeStages);
    assert.equal([...log.matchAll(/^INFO: WITNESS paper global\r?$/gm)].length,1);
    assert.deepEqual(proof,{windows,serverCloses:[windows[0]],callbacks:hotStages,native:hotForgeStages,
        top:[[1,3],[0,3]],ground:1,playerItems:0,cursor:0});
}

export function verifyMenuClose(proof,log) {
    const {refill,reclose,hotClose,...original}=proof;
    verifyToss(original,log);
    verifyHotClose(hotClose,log);
    assert.deepEqual(reclose,{plugin:['slot','cursor'],forge:['slot','cursor']});
    assert.deepEqual(recloseEvents(log),reclose);
    assert.deepEqual(refillEvents(log),refillStages);
    assert.deepEqual(nativeEvents(log),nativeStages);
    const {windows,states}=refill;
    assert.equal(windows.length,2);
    assert.ok(windows.every(id=>Number.isInteger(id)&&id>0&&id<=100)&&windows[0]!==windows[1]);
    assert.equal(states.length,2);
    assert.ok(states.every(n=>Number.isInteger(n)&&n>=0&&n<=32767)&&states[0]!==states[1]);
    assert.deepEqual(refill,{windows,states,serverCloses:[],callbacks:refillStages,native:nativeStages,
        top:[1,1,1],ground:1,playerItems:0,cursor:0});
}

// Keep the original native-close sequence isolated from a second toss that
// leaves the menu open and synchronously adds one unit back to the same slot.
export async function exerciseMenuClose(options) {
    const original=await exerciseToss(options);
    const reclose=recloseEvents(options.log());
    assert.deepEqual(reclose,{plugin:['slot','cursor'],forge:['slot','cursor']});
    const refill=await exerciseRefill(options);
    const hotClose=await exerciseHotClose(options);
    const proof={...original,refill,reclose,hotClose};
    verifyMenuClose(proof,options.log());
    return proof;
}

// Q debits slot zero. A HIGH Forge Close listener stops the owning plugin
// before LOWEST observes the native contents. Reopen from its onDisable copy.
async function exerciseHotClose({bot,say,send,until,chat,plain,log}) {
    const opened=[],closed=[],contents=[];
    const handlers={
        open_window:p=>opened.push(p),close_window:p=>closed.push(p.windowId),
        window_items:p=>{if(p.windowId>0)contents.push(p)}
    };
    const tagged='@e[type=minecraft:item,tag=soil_hotclose]';
    const shells='@e[type=minecraft:item,nbt={Item:{id:"minecraft:nautilus_shell"}}]';
    const hides='@e[type=minecraft:item,nbt={Item:{id:"minecraft:rabbit_hide"}}]';
    const one='if entity @e[type=minecraft:item,tag=soil_hotclose,nbt={Item:{id:"minecraft:nautilus_shell",Count:1b}}]';
    const none='unless entity '+tagged+' unless entity '+shells;
    const wait=(fn,label)=>until(fn,'hot close '+label,10000,false);
    async function fence(label,condition=one,mode='survival') {
        const text='hot close proof '+label;
        say('execute if entity @a[name=SoilTester,gamemode='+mode+'] unless data entity SoilTester Inventory[0] '+
            'unless entity '+hides+' '+condition+' run tellraw SoilTester '+JSON.stringify({text}));
        await wait(()=>chat.some(p=>!p.overlay&&p.text===text),label+' inventory and drops');
    }
    async function stages(n) {
        await wait(()=>hotEvents(log()).length>=n,hotStages[n-1]);
        assert.deepEqual(hotEvents(log()),hotStages.slice(0,n));
    }
    async function open(index) {
        await send('soilhello hotclose');
        await stages(index===0?1:6);
        await fence('open '+index,index===0?none:one);
        assert.equal(opened.length,index+1);
        const {windowId,windowTitle,inventoryType}=opened[index];
        assert.equal(inventoryType,0);
        assert.equal(plain(JSON.parse(windowTitle)),'Soil Hot Close');
        const p=contents.find(p=>p.windowId===windowId);
        assert.ok(p&&p.items.length===45);
        assert.deepEqual(p.carriedItem,empty);
        assert.ok(p.items[1].present&&p.items[1].itemCount===3&&p.items.slice(2).every(s=>!s.present));
        return p;
    }
    for(const [name,fn] of Object.entries(handlers))bot.on(name,fn);
    try {
        say('gamemode survival SoilTester');
        await fence('ready',none);
        const first=await open(0);
        assert.ok(first.items[0].present&&first.items[0].itemCount===1);
        bot.write('window_click',{windowId:first.windowId,stateId:first.stateId,slot:0,mode:4,mouseButton:0,
            changedSlots:[{location:0,item:empty}],cursorItem:empty});
        await stages(5);
        await wait(()=>hotForgeEvents(log()).length>=3&&closed.length>=1,'Forge close return');
        assert.deepEqual(hotForgeEvents(log()),hotForgeStages);
        assert.deepEqual(closed,[first.windowId]);
        const second=await open(1);
        assert.deepEqual(second.items,[empty,...first.items.slice(1)]);
        bot.write('close_window',{windowId:second.windowId});
        await stages(7);
        say('execute as '+shells+' run tellraw SoilTester {"text":"hot close shell entity"}');
        await fence('counted');
        const ground=chat.filter(p=>!p.overlay&&p.text==='hot close shell entity').length;
        assert.equal(ground,1);
        say('kill '+tagged);
        say('gamemode creative SoilTester');
        await fence('restored',none,'creative');
        return {windows:opened.map(p=>p.windowId),serverCloses:closed,callbacks:hotEvents(log()),native:hotForgeEvents(log()),
            top:[first,second].map(p=>p.items.slice(0,2).map(s=>s.present?s.itemCount:0)),ground,playerItems:0,cursor:0};
    } finally {
        for(const [name,fn] of Object.entries(handlers))bot.removeListener(name,fn);
    }
}

async function exerciseRefill({bot,say,send,until,chat,plain,log}) {
    const opened=[],closed=[],updates=[];
    const handlers={
        open_window:p=>opened.push(p),close_window:p=>closed.push(p.windowId),
        window_items:p=>{if(p.windowId>0)updates.push(p)}
    };
    const tagged='@e[type=minecraft:item,tag=soil_refill]';
    const crystals='@e[type=minecraft:item,nbt={Item:{id:"minecraft:prismarine_crystals"}}]';
    const one='if entity @e[type=minecraft:item,tag=soil_refill,nbt={Item:{id:"minecraft:prismarine_crystals",Count:1b}}]';
    const none='unless entity '+tagged+' unless entity '+crystals;
    const wait=(fn,label)=>until(fn,'refill '+label,10000,false);
    async function fence(label,condition=one,mode='survival') {
        const text='refill proof '+label;
        say('execute if entity @a[name=SoilTester,gamemode='+mode+'] unless data entity SoilTester Inventory[0] '+
            condition+' run tellraw SoilTester '+JSON.stringify({text}));
        await wait(()=>chat.some(p=>!p.overlay&&p.text===text),label+' inventory and drops');
    }
    async function stages(n) {
        await wait(()=>refillEvents(log()).length>=n,refillStages[n-1]);
        assert.deepEqual(refillEvents(log()),refillStages.slice(0,n));
    }
    async function open(index) {
        await send('soilhello refill');
        await stages(index===0?1:6);
        await fence('open '+index,index===0?none:one);
        assert.equal(opened.length,index+1);
        const {windowId,windowTitle,inventoryType}=opened[index];
        assert.equal(inventoryType,0);
        assert.equal(plain(JSON.parse(windowTitle)),'Soil Refill');
        const p=updates.find(p=>p.windowId===windowId);
        assert.ok(p&&p.items.length===45);
        assert.deepEqual(p.carriedItem,empty);
        assert.ok(p.items[0].present&&p.items[0].itemCount===1&&p.items.slice(1).every(s=>!s.present));
        return p;
    }
    for(const [name,fn] of Object.entries(handlers))bot.on(name,fn);
    try {
        say('gamemode survival SoilTester');
        await fence('ready',none);
        const first=await open(0);
        const from=updates.length;
        const {windowId,stateId}=first;
        bot.write('window_click',{windowId,stateId,slot:0,mode:4,mouseButton:0,
            changedSlots:[{location:0,item:empty}],cursorItem:empty});
        await stages(4);
        await wait(()=>nativeEvents(log()).length>=2,'native synchronous readback');
        await fence('after Q');
        assert.deepEqual(nativeEvents(log()),nativeStages);
        const repair=updates.slice(from).find(p=>p.windowId===windowId&&p.stateId!==stateId);
        assert.ok(repair,'missing correction for the predicted empty slot');
        assert.deepEqual(repair.items,first.items);
        assert.deepEqual(repair.carriedItem,empty);
        bot.write('close_window',{windowId});
        await stages(5);
        const second=await open(1);
        assert.deepEqual(second.items,first.items);
        bot.write('close_window',{windowId:second.windowId});
        await stages(7);
        await send('soilhello refilldone');
        await stages(8);
        // Count all crystal entities, including any untagged duplicate.
        say('execute as '+crystals+' run tellraw SoilTester {"text":"refill crystal entity"}');
        await fence('counted');
        const ground=chat.filter(p=>!p.overlay&&p.text==='refill crystal entity').length;
        assert.equal(ground,1);
        say('kill '+tagged);
        say('gamemode creative SoilTester');
        await fence('restored',none,'creative');
        return {windows:opened.map(p=>p.windowId),states:[stateId,repair.stateId],serverCloses:closed,
            callbacks:refillEvents(log()),native:nativeEvents(log()),top:[first,repair,second].map(p=>p.items[0].itemCount),
            ground,playerItems:0,cursor:0};
    } finally {
        for(const [name,fn] of Object.entries(handlers))bot.removeListener(name,fn);
    }
}

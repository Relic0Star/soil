import assert from 'node:assert/strict';

const stages=['open cancelled','open 1','click cancelled','shift allowed','pickup allowed',
    'drag cancelled','drag allowed','close 1','open 2','close 2','reset'];
const events=log=>[...log.matchAll(/^INFO: WITNESS gui ([^\r\n]+)\r?$/gm)].map(m=>m[1]);
const dragCommits=log=>(log.match(/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[SoilCheck\/\]: SOIL_MENU_DRAG_COMMITTED\r?$/gm)??[]).length;
const empty={present:false};
const noItems='unless data entity SoilTester Inventory[0]';
const noDrops='unless entity @e[type=minecraft:item,nbt={Item:{id:"minecraft:amethyst_shard"}}]';
const noHearts='unless entity @e[type=minecraft:item,nbt={Item:{id:"minecraft:heart_of_the_sea"}}]';
const noMembranes='unless entity @e[type=minecraft:item,nbt={Item:{id:"minecraft:phantom_membrane"}}]';
const twoHearts='if data entity SoilTester Inventory[{Slot:9b,id:"minecraft:heart_of_the_sea",Count:2b}] '+
    'unless data entity SoilTester Inventory[1]';
const fixtures=[
    {raw:27,id:'minecraft:paper',count:4},
    {raw:28,id:'soilcheck:gear',count:3},
    {raw:29,id:'minecraft:granite',count:3}
];
const fixtureMessages=['WITNESS menu fixtures installed','WITNESS menu fixtures intact'];
// These are main inventory slots 9..11, immediately below the 27-slot top.
// The empty compound key cannot be expressed by the command SNBT parser.
const fixtureInventory=fixtures.map(({raw,id,count})=>
    'if data entity SoilTester Inventory[{Slot:'+(raw-18)+'b,id:"'+id+'",Count:'+count+'b}]'
).join(' ')+' if data entity SoilTester Inventory[{Slot:11b,ForgeCaps:{"soilcheck:probe":{value:17}}}]'+
    ' unless data entity SoilTester Inventory[3] unless data entity SoilTester Inventory[{Slot:-106b}]';
const validState=n=>Number.isInteger(n)&&n>=0&&n<=32767;

// Recheck the whole log after shutdown to catch late or duplicate callbacks.
export function verifyGui(proof,log) {
    assert.deepEqual(events(log),stages);
    assert.equal(dragCommits(log),1,'expected one committed drag from the native container listener');
    const {opened,slotStates,corrections,nativeFixtures,splitRepairs,cloneRepair}=proof;
    assert.deepEqual([...log.matchAll(/^INFO: WITNESS split ([^\r\n]+)\r?$/gm)].map(m=>m[1]),['pickup','returned 63+2']);
    assert.equal([...log.matchAll(/^INFO: WITNESS clone control 64\r?$/gm)].length,1);
    assert.equal(splitRepairs.length,8);
    for(const [before,after] of [cloneRepair,...splitRepairs])assert.ok(validState(before)&&validState(after)&&before!==after);
    assert.equal(opened.length,2);
    assert.ok(opened.every(id=>Number.isInteger(id)&&id>0)&&opened[0]!==opened[1]);
    assert.equal(slotStates.length,2);
    assert.ok(slotStates.every(Number.isInteger)&&slotStates[0]!==slotStates[1]);
    assert.equal(corrections.length,2);
    assert.ok(corrections.every(kind=>kind==='window_items'||kind==='set_slot'));
    const {denied,offhand}=nativeFixtures;
    assert.equal(denied.length,fixtures.length);
    for(const [i,{before,after}] of denied.entries()) {
        assert.ok(validState(before)&&validState(after)&&before!==after);
        if(i>0)assert.equal(before,denied[i-1].after);
        assert.deepEqual(denied[i],{...fixtures[i],before,after});
    }
    assert.ok(validState(offhand.after)&&offhand.after!==offhand.before);
    assert.deepEqual(nativeFixtures,{messages:fixtureMessages,denied,cleared:[27,28,29],emptyKey:1,nativeEdit:[3,0],
        offhand:{...fixtures[2],button:40,before:denied.at(-1).after,after:offhand.after,
            repairs:[{windowId:-2,slot:40,item:empty}]}});
    const [accepted]=proof.acceptedStates;
    assert.ok(validState(accepted));
    assert.deepEqual(proof,{opened,closed:[opened[0]],slotStates,corrections,nativeFixtures,splitRepairs,cloneRepair,events:stages,
        acceptedStates:[accepted,accepted,accepted],dragCommits:1,initial:6,hotbar:8,reopened:[3,3],playerItems:0,droppedShards:0});
}

// Use the same paced commands and protocol connection as the bridge suite.
// These observations have their own receipt and never increment the legacy marks.
export async function exerciseGui({bot,say,send,until,chat,plain,log}) {
    const opened=[],closed=[],updates=[],offhandUpdates=[];
    const listeners={
        open_window:p=>opened.push(p),
        close_window:p=>closed.push(p.windowId),
        window_items:p=>{if(p.windowId>0)updates.push(p)},
        set_slot:p=>{
            if(p.windowId>0||p.windowId===-1)updates.push(p);
            if(p.windowId===-2&&p.slot===40)offhandUpdates.push(p);
        }
    };
    const wait=(test,what)=>until(test,'GUI '+what,10000,false);
    async function witness(stage) {
        const n=stages.indexOf(stage)+1;
        await wait(()=>events(log()).length>=n,stage);
        assert.deepEqual(events(log()),stages.slice(0,n));
    }
    // A tellraw sent after the listener ran fences outgoing inventory packets.
    // Check native player NBT as well as Bukkit events and client predictions.
    async function fence(label,inventory=noItems,mode='survival') {
        const text='gui proof '+label;
        say('execute if entity @a[name=SoilTester,gamemode='+mode+'] '+inventory+' '+noDrops+
            ' run tellraw SoilTester '+JSON.stringify({text}));
        await wait(()=>chat.some(p=>!p.overlay&&p.text===text),label+' inventory and packet fence');
    }
    async function open(n) {
        await send('soilhello gui');
        await witness('open '+n);
        await wait(()=>opened.length>=n&&updates.some(p=>p.items&&p.windowId===opened[n-1].windowId),
            'window '+n+' contents');
        assert.equal(opened.length,n);
        const {windowId,inventoryType,windowTitle}=opened[n-1];
        assert.ok(Number.isInteger(windowId)&&windowId>0);
        assert.equal(inventoryType,2); // generic_9x3
        assert.equal(plain(JSON.parse(windowTitle)),'Soil GUI');
        const menu=updates.find(p=>p.items&&p.windowId===windowId);
        assert.equal(menu.items.length,63);
        assert.deepEqual(menu.carriedItem,empty);
        return menu;
    }
    for(const [name,fn] of Object.entries(listeners))bot.on(name,fn);
    try {
        say('gamemode survival SoilTester');
        await fence('ready');
        await send('soilhello guicancel');
        await witness('open cancelled');
        await fence('open cancelled');
        assert.deepEqual(opened,[]);
        assert.deepEqual(closed,[]);
        assert.ok(!updates.some(p=>p.windowId>0),'cancelled GUI sent contents');

        const first=await open(1),{windowId}=first,stack=first.items[0];
        assert.ok(stack.present&&Number.isInteger(stack.itemId));
        assert.equal(stack.itemCount,6);
        assert.ok(first.items.slice(1).every(s=>!s.present));
        const half={...stack,itemCount:3};
        const state=(id=windowId)=>updates.findLast(p=>p.windowId===id).stateId;

        // A server-side change must reach the open menu at raw slot 27.
        // Remove this unrelated probe before making any player predictions.
        async function slotUpdate(material) {
            const start=updates.length;
            say('item replace entity SoilTester inventory.0 with minecraft:'+material);
            const update=()=>updates.slice(start).find(p=>p.windowId===windowId&&p.slot===27);
            await wait(update,'set_slot '+material);
            return update();
        }
        const added=await slotUpdate('flint');
        assert.ok(added.item.present&&added.item.itemCount===1&&added.item.itemId!==stack.itemId);
        const removed=await slotUpdate('air');
        assert.deepEqual(removed.item,empty);
        await fence('slot restored');

        // Send what a vanilla client predicts, including changed slots even when
        // a plugin will deny the action. A stale state ID can force a spurious
        // full sync, so take the current menu revision for every packet.
        function click(slot,mouseButton,mode,changes,cursorItem,id=windowId) {
            const stateId=state(id);
            assert.ok(Number.isInteger(stateId));
            bot.write('window_click',{windowId:id,stateId,slot,mouseButton,mode,
                changedSlots:changes.map(([location,item])=>({location,item})),cursorItem});
        }
        // The mod owns the original stacks and compares their full saved NBT,
        // including Forge capabilities that a vanilla client cannot inspect.
        // Both fixture commands explicitly send a fresh complete menu.
        async function fixtureCommand(command,install) {
            const start=updates.length,from=chat.length;
            const message=fixtureMessages[install?0:1];
            await send('soilinterop '+command);
            await wait(()=>chat.slice(from).some(p=>!p.overlay&&p.text===message),message);
            await fence(command,install?fixtureInventory:noItems);
            const snapshot=updates.slice(start).findLast(p=>p.windowId===windowId&&p.items);
            assert.ok(snapshot,command+' did not refresh the menu');
            assert.equal(snapshot.items.length,63);
            assert.deepEqual(snapshot.carriedItem,empty);
            assert.deepEqual(events(log()),stages.slice(0,2));
            return snapshot.items;
        }
        const seeded=await fixtureCommand('menuseed',true);
        const original=first.items.slice();
        assert.ok(seeded[5].present && seeded[5].itemCount===3 && seeded[5].itemId!==stack.itemId);
        original[5]=seeded[5];
        for(const {raw,count} of fixtures) {
            const item=seeded[raw];
            assert.ok(item.present&&Number.isInteger(item.itemId));
            assert.equal(item.itemCount,count);
            original[raw]=item;
        }
        assert.equal(new Set([stack,...fixtures.map(({raw})=>original[raw])].map(s=>s.itemId)).size,4);
        assert.deepEqual(seeded,original);
        const key=original[27].nbtData?.value?.custom?.value?.[''];
        assert.equal(key?.type,'int');
        assert.equal(key.value,1);
        async function rejectNative({raw,id},swap=false) {
            const start=updates.length,before=state();
            const label=swap?'native offhand':'native shift '+raw;
            // Shift targets the first free upper slot. The offhand isn't part
            // of this menu, so a swap predicts only the lower slot's removal.
            if(swap)click(raw,40,2,[[raw,empty]],empty);
            else click(raw,0,1,[[1,original[raw]],[raw,empty]],empty);
            await wait(()=>updates.slice(start).some(p=>p.windowId===windowId&&p.items&&p.stateId!==before),
                label+' repair '+id);
            await fence(label,fixtureInventory);
            for(const p of updates.slice(start)) {
                if(p.windowId===-1) {
                    assert.equal(p.slot,-1);
                    assert.deepEqual(p.item,empty);
                    continue;
                }
                assert.equal(p.windowId,windowId);
                if(p.items) {
                    assert.deepEqual(p.items,original,label+' changed the menu for '+id);
                    assert.deepEqual(p.carriedItem,empty);
                } else assert.deepEqual(p.item,original[p.slot],label+' changed slot '+p.slot);
            }
            assert.deepEqual(events(log()),stages.slice(0,2),label+' reached a Bukkit listener');
            return {raw,id,count:original[raw].itemCount,before,after:state()};
        }
        const denied=[];
        for(const fixture of fixtures)denied.push(await rejectNative(fixture));
        const handStart=offhandUpdates.length;
        const swap=await rejectNative(fixtures[2],true);
        const repairs=offhandUpdates.slice(handStart).map(({windowId,slot,item})=>({windowId,slot,item}));
        assert.deepEqual(repairs,[{windowId:-2,slot:40,item:empty}],'missing empty offhand correction');
        const offhand={...swap,button:40,repairs};
        const cleared=await fixtureCommand('menuclear',false);
        assert.deepEqual(cleared,first.items);
        const messages=chat.filter(p=>p.text.startsWith('WITNESS menu fixtures '));
        assert.deepEqual(messages,fixtureMessages.map(text=>({text,overlay:false})));
        const nativeFixtures={messages:messages.map(p=>p.text),denied,offhand,
            nativeEdit:[seeded[5].itemCount,cleared[5].present?cleared[5].itemCount:0],
            cleared:fixtures.map(f=>f.raw).filter(raw=>cleared[raw].present===false),emptyKey:key.value};

        function correction(start,slots,cursor) {
            // Both full refreshes and targeted repairs are valid. In either
            // case require fresh authoritative values for every predicted edit.
            const received=new Map();
            let carried,full=false;
            for(const p of updates.slice(start)) {
                if(p.windowId===-1&&p.slot===-1)carried=p.item;
                if(p.windowId!==windowId)continue;
                if(p.items) {
                    assert.equal(p.items.length,63);
                    p.items.forEach((item,i)=>received.set(i,item));
                    carried=p.carriedItem;
                    full=true;
                } else received.set(p.slot,p.item);
            }
            assert.deepEqual(carried,cursor,'client cursor was not corrected');
            for(const [slot,item] of slots)
                assert.deepEqual(received.get(slot),item,'missing correction for slot '+slot);
            for(const [slot,item] of received)
                assert.deepEqual(item,slots.get(slot)??empty,'unexpected item in corrected slot '+slot);
            return full?'window_items':'set_slot';
        }
        const start=updates.length;
        click(0,0,0,[[0,empty]],stack);
        await witness('click cancelled');
        await fence('click cancelled');
        const clickRepair=correction(start,new Map([[0,stack]]),empty);

        // Correct predictions must leave the menu revision usable by the next
        // input, including when both clicks were queued with the same state ID.
        const acceptedStates=[state()];
        function unchanged(start,action) {
            const before=acceptedStates.at(-1);
            for(const p of updates.slice(start))if(p.windowId===windowId)
                assert.equal(p.stateId,before,action+' unexpectedly advanced the menu state');
            assert.equal(state(),before,action+' changed the menu state');
            acceptedStates.push(state());
        }
        // Vanilla quick-move fills the empty player's hotbar in reverse order.
        const shiftStart=updates.length;
        click(0,0,1,[[0,empty],[62,stack]],empty);
        await witness('shift allowed');
        await fence('shift allowed','if data entity SoilTester Inventory[{Slot:8b,id:"minecraft:amethyst_shard",Count:6b}] '+
            'unless data entity SoilTester Inventory[1]');
        unchanged(shiftStart,'shift');
        const pickupStart=updates.length;
        click(62,0,0,[[62,empty]],stack);
        await witness('pickup allowed');
        await fence('pickup allowed');
        unchanged(pickupStart,'pickup');

        function drag() {
            click(-999,0,5,[],stack);
            for(const slot of [1,2])click(slot,1,5,[],stack);
            click(-999,2,5,[[1,half],[2,half]],empty);
        }
        const dragStart=updates.length;
        drag();
        await witness('drag cancelled');
        await fence('drag cancelled');
        const dragRepair=correction(dragStart,new Map([[1,empty],[2,empty]]),stack);
        assert.equal(dragCommits(log()),0,'native listener saw a write before the allowed drag');
        const commitStart=log().length;
        drag();
        await witness('drag allowed');
        await fence('drag allowed');
        await wait(()=>dragCommits(log().slice(commitStart))>0,'native listener saw both slots and the empty cursor');
        assert.equal(dragCommits(log()),1);

        await send('soilhello guiclose');
        await witness('close 1');
        await fence('plugin close');
        assert.deepEqual(closed,[windowId]);
        const second=await open(2);
        assert.notEqual(second.windowId,windowId);
        assert.deepEqual(second.items,Array.from({length:63},(_,i)=>i===1||i===2?half:empty));
        // Only a single heart acquires the test mod's serializable capability. A
        // failed split must leave the first merge and the source untouched.
        const id=second.windowId,splitStart=updates.length,splitLog=log().length,splitRepairs=[];
        const snapshot=from=>updates.slice(from).findLast(p=>p.windowId===id&&p.items);
        await send('soilhello guisplit');
        await wait(()=>snapshot(splitStart)?.items[27].itemCount===2,'count-dependent capability fixture');
        await fence('split setup',twoHearts+' '+noHearts);
        const setup=snapshot(splitStart),two=setup.items[27],one={...two,itemCount:1};
        assert.ok(two.present&&two.itemId!==stack.itemId&&two.itemCount===2);
        const membrane=setup.items[26];
        assert.ok(membrane.present&&membrane.itemCount===2&&![stack.itemId,two.itemId].includes(membrane.itemId));
        const expected=second.items.slice();
        expected[0]={...two,itemCount:63};
        expected[26]=membrane;
        expected[27]=two;
        assert.deepEqual(setup.items,expected);
        assert.deepEqual(setup.carriedItem,empty);
        async function rejectCount(label,action,cursor,inventory,mode='survival') {
            const from=updates.length,before=state(id);
            click(...action,id);
            await wait(()=>snapshot(from)&&snapshot(from).stateId!==before,label+' correction');
            await fence(label,inventory+' '+noHearts+' '+noMembranes,mode);
            for(const p of updates.slice(from)) {
                if(p.windowId===-1)assert.deepEqual(p.item,cursor,label+' changed cursor');
                if(p.windowId!==id)continue;
                if(p.items) {
                    assert.deepEqual(p.items,expected,label+' changed slots');
                    assert.deepEqual(p.carriedItem,cursor,label+' changed cursor');
                } else assert.deepEqual(p.item,expected[p.slot],label+' changed slot '+p.slot);
            }
            return [before,snapshot(from).stateId];
        }
        async function rejectSplit(...args) {
            splitRepairs.push(await rejectCount(...args));
        }
        // A full membrane stack alone acquires a capability. Prove creative
        // middle-click is enabled by also cloning an ordinary stack in this window.
        say('gamemode creative SoilTester');
        await fence('clone ready',twoHearts+' '+noHearts+' '+noMembranes,'creative');
        const cloneRepair=await rejectCount('clone membrane',[26,2,3,[],{...membrane,itemCount:64}],empty,twoHearts,'creative');
        const controlStart=updates.length;
        click(1,2,3,[],{...stack,itemCount:64},id);
        await send('soilhello guiclone');
        await wait(()=>log().slice(splitLog).includes('WITNESS clone control 64'),'ordinary creative clone');
        await fence('clone cleared',twoHearts+' '+noHearts+' '+noMembranes,'creative');
        assert.deepEqual(snapshot(controlStart)?.items,expected);
        assert.deepEqual(snapshot(controlStart)?.carriedItem,empty);
        say('gamemode survival SoilTester');
        await fence('split ready',twoHearts+' '+noHearts+' '+noMembranes);
        await rejectSplit('split shift',[27,0,1,[[0,{...two,itemCount:64}],[3,one],[27,empty]],empty],empty,twoHearts);
        await rejectSplit('split half',[27,1,0,[[27,one]],one],empty,twoHearts);
        await rejectSplit('split drop',[0,0,4,[[0,{...two,itemCount:62}]],empty],empty,twoHearts);
        click(27,0,0,[[27,empty]],two,id);
        await wait(()=>log().slice(splitLog).includes('WITNESS split pickup'),'regular pickup of two');
        await fence('split pickup',noItems+' '+noHearts);
        expected[27]=empty;
        await rejectSplit('split right',[3,1,0,[[3,one]],one],two,noItems);
        await rejectSplit('split outside right',[-999,1,0,[],one],two,noItems);
        // Collecting 62 into the cursor would leave one unrepresentable item in the top.
        await rejectSplit('split double',[3,0,6,[[0,one]],{...two,itemCount:64}],two,noItems);
        click(-999,4,5,[],two,id);
        click(3,5,5,[],two,id);
        await rejectSplit('split single drag',[-999,6,5,[[3,one]],one],two,noItems);
        click(-999,0,5,[],two,id);
        for (const slot of [3,4]) click(slot,1,5,[],two,id);
        await rejectSplit('split drag',[-999,2,5,[[3,one],[4,one]],empty],two,noItems);
        bot.write('close_window',{windowId:second.windowId});
        await witness('close 2');
        await fence('client close',noItems+' '+noHearts+' '+noMembranes);
        assert.doesNotMatch(log().slice(splitLog),/Plugin menu transaction failed/);
        await send('soilhello guireset');
        await witness('reset');
        say('gamemode creative SoilTester');
        await fence('restored',noItems,'creative');
        const proof={opened:opened.map(p=>p.windowId),closed,slotStates:[added.stateId,removed.stateId],
            corrections:[clickRepair,dragRepair],nativeFixtures,splitRepairs,cloneRepair,acceptedStates,events:events(log()),dragCommits:dragCommits(log()),
            initial:stack.itemCount,hotbar:8,
            reopened:second.items.slice(1,3).map(s=>s.itemCount),playerItems:0,droppedShards:0};
        verifyGui(proof,log());
        return proof;
    } finally {
        for(const [name,fn] of Object.entries(listeners))bot.removeListener(name,fn);
    }
}

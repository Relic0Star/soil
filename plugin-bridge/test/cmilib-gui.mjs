import assert from 'node:assert/strict';

const versions=['1.6.1.6','1.5.9.6'];
const stages=['open','left 13','cancelled 13','settled','close','verified'];
// ServerboundPlayerActionPacket.Action ordinals in 1.20.1, in test order.
const handActions=[[4,'drop 1'],[3,'drop 5'],[6,'swap 2 5']];
const empty={present:false};
// Three storage stacks. Only the middle one can be removed by Bukkit.
const native='if data entity SoilAmber Inventory[{Slot:15b,id:"minecraft:stone",Count:3b,'+
    'tag:{ForgeData:{soilcheck:17},CMIGUIIcon:"LIProtection"}}] ';
const visible='if data entity SoilAmber Inventory[{Slot:16b,id:"minecraft:stone",Count:3b,'+
    'tag:{CMIGUIIcon:"LIProtection"}}] ';
const plainStone='if data entity SoilAmber Inventory[{Slot:17b,id:"minecraft:stone",Count:3b}] '+
    'unless data entity SoilAmber Inventory[{Slot:17b}].tag ';
// A distinct count and tag prevent a scan of the offhand alone from matching slot 16.
const offhand='if data entity SoilAmber Inventory[{Slot:-106b,id:"minecraft:stone",Count:2b,'+
    'tag:{CMIGUIIcon:"LIProtection",SoilOffhand:"control"}}] ';
const emptyInventory='unless data entity SoilAmber Inventory[0] ';
const flint='{id:"minecraft:flint",Count:1b,tag:{SoilPickup:"cmilib"}}';
const drop='@e[type=minecraft:item,tag=SoilCmiPickup,limit=1]';
const noDrop='unless entity '+drop+' ';
const held='if entity @e[type=minecraft:item,tag=SoilCmiPickup,nbt={PickupDelay:32767s,Item:'+flint+'}] ';
const hands=held+offhand+'if entity @a[name=SoilAmber,nbt={SelectedItemSlot:0}] '+
    'if data entity SoilAmber Inventory[{Slot:0b,id:"minecraft:granite",Count:5b,'+
    'tag:{SoilMainhand:"drop"}}] unless data entity SoilAmber Inventory[2] ';
// Only consume complete logger lines while stdout and stderr are still streaming.
const events=log=>[...log.matchAll(/^INFO: WITNESS cmilib gui ([^\r\n]*)\r?\n/gm)].map(m=>m[1]);
const pickups=log=>[...log.matchAll(/^INFO: WITNESS cmilib pickup ([^\r\n]*)\r?\n/gm)].map(m=>m[1]);
const handEvents=log=>[...log.matchAll(/^INFO: WITNESS cmilib hand ([^\r\n]*)\r?\n/gm)].map(m=>m[1]);
const expectedHands=version=>handActions.map(([,action])=>version+' '+action);
const expected=version=>stages.map(stage=>version+' '+stage);

// Call again with the complete shutdown log to reject late or repeated callbacks.
export function verifyCmiGui(proof,log) {
    const {version,windowId,stateId,correction,pickup:{eventDelay,nativeDelay},handRepairs}=proof;
    assert.ok(versions.includes(version));
    assert.ok(Number.isInteger(windowId)&&windowId>0&&windowId<=100);
    assert.ok(Number.isInteger(stateId)&&stateId>=0&&stateId<=32767);
    assert.ok(correction==='window_items'||correction==='set_slot');
    assert.deepEqual(events(log+'\n'),expected(version));
    assert.ok(Number.isInteger(eventDelay)&&eventDelay>=20&&eventDelay<=32767);
    assert.ok(Number.isInteger(nativeDelay)&&nativeDelay>0&&nativeDelay<=eventDelay);
    assert.deepEqual(pickups(log+'\n'),[version+' blocked '+eventDelay,version+' allowed']);
    assert.deepEqual(handEvents(log+'\n'),expectedHands(version));
    assert.equal(handRepairs.length,handActions.length);
    for(const [i,[status,action]] of handActions.entries()) {
        const {main}=handRepairs[i];
        assert.ok(['window_items','set_slot','inventory_slot'].includes(main));
        assert.deepEqual(handRepairs[i],{status,action,main,...(status===6?{offhand:{windowId:-2,slot:40,count:2}}:{})});
    }
    assert.deepEqual(proof,{version,windowId,stateId,correction,events:stages,retainedSlots:[15,17],
        retainedOffhand:{slot:-106,count:2},pickup:{eventDelay,nativeDelay,collected:1},handRepairs});
}

export async function exerciseCmiGui({c,version,reply,wait,say,plain,output}) {
    assert.ok(versions.includes(version));
    assert.equal(c.name,'SoilAmber');
    assert.deepEqual(events(output()),[]);
    assert.deepEqual(pickups(output()),[]);
    assert.deepEqual(handEvents(output()),[]);
    const {bot}=c,opened=[],closed=[],updates=[];
    const listeners={
        open_window:p=>opened.push(p),
        close_window:p=>closed.push(p.windowId),
        window_items:p=>{if(p.windowId>0)updates.push(p)},
        set_slot:p=>{if(p.windowId>0||p.windowId===-1||p.windowId===-2)updates.push(p)}
    };
    async function witness(count) {
        await wait(()=>events(output()).length>=count,'CMILib GUI '+stages[count-1]);
        assert.deepEqual(events(output()),expected(version).slice(0,count));
    }
    // Complete a later server command before inspecting client corrections.
    // Also check the native player inventory and dropped items independently.
    async function fence(stage,inventory=emptyInventory) {
        const start=c.text.length,text='SoilCmiGui '+stage;
        say('execute if entity @a[name=SoilAmber,gamemode=survival] '+inventory+
            'unless entity @e[type=minecraft:item,nbt={Item:{id:"minecraft:granite"}}] '+
            'unless entity @e[type=minecraft:item,nbt={Item:{id:"minecraft:stone"}}] run tellraw SoilAmber '+
            JSON.stringify({text}));
        await wait(()=>c.text.slice(start).includes(text),'CMILib GUI native inventory '+stage);
    }
    for(const [name,listener] of Object.entries(listeners))bot.on(name,listener);
    try {
        await fence('ready',emptyInventory+noDrop);
        await reply(c,'soilcmiprobe gui',/^SoilLibraryOK gui$/,'CMILib GUI open');
        await witness(1);
        await fence('opened');
        assert.equal(opened.length,1);
        const {windowId,inventoryType,windowTitle}=opened[0];
        assert.ok(Number.isInteger(windowId)&&windowId>0);
        assert.equal(inventoryType,2); // generic_9x3
        assert.equal(plain(JSON.parse(windowTitle)),'Soil CMILib');
        const first=updates.find(p=>p.windowId===windowId&&p.items);
        assert.ok(first,'missing CMILib window contents');
        const stack=first.items[13];
        assert.ok(stack?.present&&stack.itemId===1&&stack.itemCount===3,'three stone in slot 13');
        const contents=Array.from({length:63},(_,slot)=>slot===13?stack:empty);
        assert.deepEqual(first.items,contents);
        assert.deepEqual(first.carriedItem,empty);
        assert.deepEqual(closed,[]);

        // Predict a normal pickup with the latest revision. A stale revision could
        // force a full resync even without CMILib cancelling the action.
        const stateId=updates.findLast(p=>p.windowId===windowId).stateId;
        assert.ok(Number.isInteger(stateId));
        const start=updates.length;
        bot.write('window_click',{windowId,stateId,slot:13,mouseButton:0,mode:0,
            changedSlots:[{location:13,item:empty}],cursorItem:stack});
        await witness(4);
        await fence('clicked');
        let slot,cursor,full=false;
        for(const p of updates.slice(start)) {
            if(p.windowId===-1&&p.slot===-1)cursor=p.item;
            if(p.windowId!==windowId)continue;
            if(p.items) {
                assert.deepEqual(p.items,contents);
                slot=p.items[13];
                cursor=p.carriedItem;
                full=true;
            } else {
                assert.deepEqual(p.item,contents[p.slot],'unexpected GUI slot '+p.slot);
                if(p.slot===13)slot=p.item;
            }
        }
        assert.deepEqual(slot,stack,'missing locked button correction');
        assert.deepEqual(cursor,empty,'missing empty cursor correction');
        assert.deepEqual(closed,[],'CMILib closed on click');

        say('execute at SoilAmber run summon minecraft:item ~ ~ ~ {Tags:["SoilCmiPickup"],'+
            'PickupDelay:0s,Motion:[0.0d,0.0d,0.0d],Item:'+flint+'}');
        await wait(()=>pickups(output()).length>0,'CMILib blocked item pickup');
        const blocked=pickups(output())[0];
        const eventDelay=Number(/ blocked (\d+)$/.exec(blocked)?.[1]);
        assert.deepEqual(pickups(output()),[version+' blocked '+eventDelay]);
        assert.ok(eventDelay>=20&&eventDelay<=32767);
        // Read the live native delay before suspending its countdown. Console
        // commands run in order, and the following fence drains both chat packets.
        const from=c.text.length,prefix='SoilCmiGui pickup delay ';
        say('tellraw SoilAmber '+JSON.stringify([{text:prefix},{nbt:'PickupDelay',entity:drop}]));
        say('data merge entity '+drop+' {PickupDelay:32767s}');
        await fence('held',emptyInventory+held);
        const readings=c.text.slice(from).filter(line=>line.startsWith(prefix));
        assert.equal(readings.length,1,'native pickup delay response');
        const nativeDelay=Number(/^(\d+)s?$/.exec(readings[0].slice(prefix.length))?.[1]);
        assert.ok(nativeDelay>0&&nativeDelay<=eventDelay,'missing native pickup delay');

        // A 3-row chest exposes hotbar slot 0 at raw 54. The offhand is outside
        // this window and needs its own direct inventory correction on F.
        const seed=updates.length;
        say('item replace entity SoilAmber weapon.mainhand with minecraft:granite{SoilMainhand:"drop"} 5');
        say('item replace entity SoilAmber weapon.offhand with minecraft:stone{CMIGUIIcon:"LIProtection",SoilOffhand:"control"} 2');
        const seeded=()=>updates.slice(seed).findLast(p=>p.windowId===windowId&&(p.items||p.slot===54));
        await wait(seeded,'CMILib menu main hand update');
        await fence('hands',hands);
        const initial=seeded(),mainStack=initial.items?.[54]??initial.item;
        assert.ok(mainStack?.present&&mainStack.itemId===2&&mainStack.itemCount===5);
        assert.equal(mainStack.nbtData?.value?.SoilMainhand?.value,'drop');
        const handContents=contents.slice(),handRepairs=[];
        handContents[54]=mainStack;
        for(const [i,[status,action]] of handActions.entries()) {
            const before=updates.length;
            bot.write('block_dig',{status,location:{x:0,y:0,z:0},face:0,sequence:i+1});
            await wait(()=>handEvents(output()).length>i,'CMILib cancelled '+action);
            await fence(action,hands);
            assert.deepEqual(handEvents(output()),expectedHands(version).slice(0,i+1));
            assert.deepEqual(closed,[],'CMILib closed on '+action);
            let main,offhandRepair;
            for(const p of updates.slice(before)) {
                if(p.windowId===windowId) {
                    if(p.items) {
                        assert.deepEqual(p.items,handContents);
                        assert.deepEqual(p.carriedItem,empty);
                        main='window_items';
                    } else {
                        assert.deepEqual(p.item,handContents[p.slot]);
                        if(p.slot===54)main='set_slot';
                    }
                } else if(p.windowId===-2&&p.slot===0) {
                    assert.deepEqual(p.item,mainStack);
                    main='inventory_slot';
                } else if(p.windowId===-2&&p.slot===40) {
                    assert.ok(p.item?.present&&p.item.itemId===1&&p.item.itemCount===2);
                    assert.equal(p.item.nbtData?.value?.CMIGUIIcon?.value,'LIProtection');
                    assert.equal(p.item.nbtData?.value?.SoilOffhand?.value,'control');
                    offhandRepair={windowId:p.windowId,slot:p.slot,count:p.item.itemCount};
                } else if(p.windowId===-1)assert.deepEqual(p.item,empty);
            }
            assert.ok(main,'missing main hand correction for '+action);
            const repair={status,action,main};
            if(status===6) {
                assert.ok(offhandRepair,'missing offhand correction for swap');
                repair.offhand=offhandRepair;
            }
            handRepairs.push(repair);
        }
        say('item replace entity SoilAmber weapon.mainhand with minecraft:air');
        say('item replace entity SoilAmber inventory.6 with minecraft:stone{ForgeData:{soilcheck:17},CMIGUIIcon:"LIProtection"} 3');
        say('item replace entity SoilAmber inventory.7 with minecraft:stone{CMIGUIIcon:"LIProtection"} 3');
        say('item replace entity SoilAmber inventory.8 with minecraft:stone 3');
        await fence('mixed',held+native+visible+plainStone+offhand+'unless data entity SoilAmber Inventory[4] ');
        bot.write('close_window',{windowId});
        await witness(5);
        await reply(c,'soilcmiprobe guicheck',/^SoilLibraryOK guicheck$/,'CMILib GUI cleanup');
        await witness(6);
        await fence('closed',held+native+plainStone+offhand+'unless data entity SoilAmber Inventory[{Slot:16b}] '+
            'unless data entity SoilAmber Inventory[3] ');
        say('item replace entity SoilAmber inventory.6 with minecraft:air');
        say('item replace entity SoilAmber inventory.8 with minecraft:air');
        say('item replace entity SoilAmber weapon.offhand with minecraft:air');
        await fence('cleared',emptyInventory+held);
        say('data merge entity '+drop+' {PickupDelay:0s}');
        await wait(()=>pickups(output()).length>=2,'CMILib allowed item pickup after close');
        assert.deepEqual(pickups(output()),[blocked,version+' allowed']);
        await fence('collected',noDrop+'if data entity SoilAmber Inventory['+flint+'] '+
            'unless data entity SoilAmber Inventory[1] ');
        say('clear SoilAmber minecraft:flint{SoilPickup:"cmilib"} 1');
        await fence('pickup cleared',emptyInventory+noDrop);
        assert.equal(opened.length,1);
        assert.deepEqual(closed,[],'unexpected server close after client close');
        const proof={version,windowId,stateId,correction:full?'window_items':'set_slot',events:[...stages],
            retainedSlots:[15,17],retainedOffhand:{slot:-106,count:2},pickup:{eventDelay,nativeDelay,collected:1},
            handRepairs};
        verifyCmiGui(proof,output());
        return proof;
    } finally {
        for(const [name,listener] of Object.entries(listeners))bot.removeListener(name,listener);
    }
}

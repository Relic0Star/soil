import assert from 'node:assert/strict';

const empty={present:false};
const opening=/Opening disposal menu\.\.\.$/i;
const denied=/You do not have access to that command\.$/i;

// Keep the standalone receipt free of player names, chat and kit metadata.
export function verifyDisposalGui(proof) {
    const {opened,slotStates}=proof;
    assert.equal(opened.length,2);
    assert.ok(opened.every(id=>Number.isInteger(id)&&id>0&&id<=100)&&opened[0]!==opened[1]);
    assert.equal(slotStates.length,2);
    assert.ok(slotStates.every(id=>Number.isInteger(id)&&id>=0&&id<=32767)&&slotStates[0]!==slotStates[1]);
    assert.deepEqual(proof,{version:'2.21.2',opened,slotStates,title:'Disposal',topSize:36,
        quickMove:{from:62,to:0,item:'minecraft:glass',count:4},reopenedEmpty:true,
        playerRestored:true,droppedGlass:0,deniedBefore:true,deniedAfter:true});
}

export async function exerciseDisposal({sender,reply,consoleReply,wait,say,grant}) {
    const {bot,name}=sender,opened=[],closed=[],updates=[];
    const listeners={
        open_window:p=>opened.push(p),
        close_window:p=>closed.push(p.windowId),
        window_items:p=>{if(p.windowId>0)updates.push(p)},
        set_slot:p=>{if(p.windowId>0||p.windowId===-1&&p.slot===-1)updates.push(p)}
    };
    async function fence(stage) {
        const start=sender.text.length,text='SoilDisposal '+stage;
        say('execute if entity @a[name='+name+',gamemode=survival] '+
            'unless entity @a[nbt={Inventory:[{id:"minecraft:glass"}]}] '+
            'unless entity @e[type=minecraft:item,nbt={Item:{id:"minecraft:glass"}}] '+
            'run tellraw '+name+' '+JSON.stringify({text}));
        await wait(()=>sender.text.slice(start).includes(text),'disposal inventory and drops '+stage);
    }
    async function reject(stage,count) {
        const start=sender.text.length;
        await reply(sender,'disposal',denied,'disposal denied '+stage);
        await fence(stage);
        assert.ok(!sender.text.slice(start).some(line=>opening.test(line)));
        assert.equal(opened.length,count,'denied disposal opened a window');
        assert.deepEqual(closed,[]);
    }
    async function open(n) {
        await reply(sender,'disposal',opening,'disposal opened '+n);
        await wait(()=>opened.length>=n&&updates.some(p=>p.items&&p.windowId===opened[n-1].windowId),
            'disposal window contents '+n);
        assert.equal(opened.length,n);
        assert.deepEqual(closed,[]);
        const {windowId,inventoryType,windowTitle}=opened[n-1];
        assert.ok(Number.isInteger(windowId)&&windowId>0);
        assert.equal(inventoryType,3); // generic_9x4
        const title=JSON.parse(windowTitle);
        assert.equal(typeof title==='string'?title:title.text,'Disposal');
        const menu=updates.find(p=>p.windowId===windowId&&p.items);
        assert.equal(menu.items.length,72);
        assert.deepEqual(menu.items.slice(0,36),Array(36).fill(empty));
        assert.deepEqual(menu.carriedItem,empty);
        return menu;
    }
    for(const [event,listener] of Object.entries(listeners))bot.on(event,listener);
    try {
        await reject('before grant',0);
        assert.deepEqual(updates,[]);
        let proof;
        try {
            await grant(sender,'disposal');
            const first=await open(1),{windowId}=first;
            // Last main-inventory slot is native 35, raw 62 in a four-row chest.
            // Check both sides before inserting a disposable stack over an empty slot.
            assert.deepEqual(first.items[62],empty);
            const start=updates.length;
            await consoleReply('execute unless data entity '+name+' Inventory[{Slot:35b}] run item replace entity '+
                name+' inventory.26 with minecraft:glass 4','Replaced a slot on '+name);
            const added=()=>updates.slice(start).find(p=>p.windowId===windowId&&p.slot===62);
            await wait(added,'disposal glass slot update');
            const stack=added().item;
            assert.ok(stack.present&&stack.itemId===166&&stack.itemCount===4);
            const stateId=updates.findLast(p=>p.windowId===windowId).stateId;
            const beforeClick=updates.length;
            // Predict the normal shift-click locally, but omit its two changed
            // slots on the wire so the server must independently supply both.
            const expected=first.items.slice();
            expected[0]=stack;
            bot.write('window_click',{windowId,stateId,slot:62,mouseButton:0,mode:1,
                changedSlots:[],cursorItem:empty});
            const replies=()=>updates.slice(beforeClick).filter(p=>p.windowId===windowId);
            await wait(()=>[0,62].every(slot=>replies().some(p=>p.items||p.slot===slot)),
                'disposal source and destination updates');
            await fence('moved');
            for(const p of updates.slice(beforeClick)) {
                if(p.windowId===-1)assert.deepEqual(p.item,empty,'disposal cursor changed');
                else if(p.windowId===windowId) {
                    if(p.items) {
                        assert.deepEqual(p.items,expected);
                        assert.deepEqual(p.carriedItem,empty);
                    } else assert.deepEqual(p.item,expected[p.slot],'disposal slot '+p.slot);
                }
            }
            const afterState=replies().at(-1).stateId;
            bot.write('close_window',{windowId});
            const second=await open(2);
            assert.notEqual(second.windowId,windowId);
            assert.deepEqual(second.items,first.items,'disposal retained contents or changed the player inventory');
            bot.write('close_window',{windowId:second.windowId});
            proof={version:'2.21.2',opened:opened.map(p=>p.windowId),slotStates:[stateId,afterState],
                title:'Disposal',topSize:36,quickMove:{from:62,to:0,item:'minecraft:glass',count:stack.itemCount},
                reopenedEmpty:true,playerRestored:true,droppedGlass:0,deniedBefore:true};
        } finally {
            await consoleReply('lp user '+name+' permission unset essentials.disposal',
                'Unset essentials.disposal for '+name.toLowerCase()+' in context global.');
        }
        await reject('after unset',2);
        proof.deniedAfter=true;
        verifyDisposalGui(proof);
        return proof;
    } finally {
        for(const [event,listener] of Object.entries(listeners))bot.removeListener(event,listener);
    }
}

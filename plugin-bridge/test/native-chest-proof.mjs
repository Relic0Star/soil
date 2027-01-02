import assert from 'node:assert/strict';

const cases=[
    {kind:'chest',title:'Soil Chest',size:27,slot:0},
    {kind:'trapped',title:'Soil Trap',size:54,slot:27},
    {kind:'barrel',title:'Soil Barrel',size:27,slot:0},
    // 1.20.1 MenuType.HOPPER and GENERIC_3x3. Both ejectors use DispenserMenu.
    {kind:'hopper',title:'Soil Hopper',size:5,slot:0,menu:15},
    {kind:'dispenser',title:'Soil Dispenser',size:9,slot:0,menu:6},
    {kind:'dropper',title:'Soil Dropper',size:9,slot:0,menu:6}
];
const devices={hopper:'hopper[facing=east,enabled=true]',dispenser:'dispenser[facing=east,triggered=false]',
    dropper:'dropper[facing=east,triggered=false]'};
const phases=['ready','open denied','open allowed','click denied','click allowed','close','verified'];
const keys=[
    {key:'NUMBER_KEY',mode:2,button:8},
    {key:'DROP',mode:4,button:0},
    {key:'CONTROL_DROP',mode:4,button:1},
    {key:'MIDDLE',mode:3,button:2}
];
const chestPhases=[...phases.slice(0,3),...keys.map(k=>k.key+' denied'),...phases.slice(3)];
const expected=cases.flatMap(({kind})=>(kind==='chest'?chestPhases:phases).map(phase=>kind+' '+phase));
const dragEvents=['ready','open allowed','pickup','single denied','drag denied','drag allowed','close','verified']
    .map(phase=>'drag '+phase);
const handEvents=['ready','open allowed','swap denied','swap allowed','close','verified'].map(s=>'offhand '+s);
const allEvents=[...expected,...dragEvents,...handEvents];
const diamond='id:"minecraft:diamond",Count:3b,tag:{soil_native_f:71s,CustomModelData:761}';
const emerald='id:"minecraft:emerald",Count:2b,tag:{soil_native_f:72s,CustomModelData:762}';
const events=log=>[...log.matchAll(/^INFO: WITNESS nativechest ([^\r\n]*)\r?\n/gm)].map(m=>m[1]);
const controls=log=>[...log.matchAll(/^INFO: CONTROL nativechest ([^\r\n]*)\r?\n/gm)].map(m=>m[1]);
const controlEvents=['before click=0 drag=0','after click=0 drag=0'];
const left='8 70 12',right='9 70 12',floor='8 69 10',stand='8.5 70 10.5';
const empty={present:false};
const noItems='unless data entity SoilTester Inventory[0]';
const moved='if data entity SoilTester Inventory[{Slot:8b,id:"minecraft:diamond",Count:3b}] '+
    'unless data entity SoilTester Inventory[1]';
const vacant='if block '+left+' air if block '+right+' air';
// Face east into air. Guard both the device and the block above it against power,
// and keep the hopper input empty throughout the manual transfer.
const isolated=[right,'7 70 12','8 69 12','8 70 11','8 70 13','8 71 12','7 71 12','9 71 12',
    '8 71 11','8 71 13','8 72 12'].map(pos=>'if block '+pos+' air').join(' ');
const pristine='if block '+left+' air if block '+floor+' air if block 8 70 10 air if block 8 71 10 air '+isolated;
// Include the entire fall to the superflat ground, even if a failed transfer drops a stack.
const area='x=5,y=-64,z=8,dx=7,dy=140,dz=7';
const noDrops='unless entity @e[type=minecraft:item,'+area+']';
const validState=n=>Number.isInteger(n)&&n>=0&&n<=32767;
const validRepair=kind=>kind==='window_items'||kind==='set_slot';

export function verifyNativeChest(proof,log) {
    assert.deepEqual(events(log+'\n'),allEvents);
    const {offhand,control,shortcuts,...original}=proof;
    const {windows,drag}=original;
    assert.equal(windows.length,cases.length);
    assert.equal(new Set(windows.map(w=>w.id)).size,cases.length);
    for (const [i,{id,states}] of windows.entries()) {
        assert.ok(Number.isInteger(id)&&id>0&&id<=100);
        assert.ok(Array.isArray(states)&&states.every(validState));
        const next=(states[0]+1)&32767;
        assert.deepEqual(states,[states[0],next,next]);
        assert.deepEqual(windows[i],{...cases[i],id,states,repair:'window_items',packets:[['menu'],[]],deniedWindows:0,
            top:[3,3,0],hotbar8:[0,0,3],cursor:0,drops:0});
    }
    assert.ok(Array.isArray(shortcuts)&&shortcuts.length===keys.length);
    let state=shortcuts[0].before;
    assert.ok(validState(state));
    for (const [index,key] of keys.entries()) {
        const after=(state+1)&32767;
        assert.deepEqual(shortcuts[index],{...key,before:state,after,packets:['menu']});
        state=after;
    }
    assert.equal(windows[0].states[0],state);
    const {id,states,repairs}=drag;
    assert.ok(Number.isInteger(id)&&id>0&&id<=100&&!windows.some(w=>w.id===id));
    assert.ok(states.length===5&&states.every(validState)&&states[1]!==states[2]&&states[2]!==states[3]);
    assert.ok(repairs.length===2&&repairs.every(validRepair));
    assert.deepEqual(drag,{id,title:'Soil Drag',events:dragEvents,raw:[1,27],repairs,
        previousClose:windows.at(-1).id,interrupted:true,
        states:[states[0],states[0],states[2],states[3],states[3]],
        top:[6,0,0,0,3],player9:[0,0,0,0,3],cursor:[0,6,6,6,0],drops:0});
    assert.deepEqual(original,{events:expected,windows,serverCloses:[],restored:true,drag});
    assert.ok(![...windows,drag].some(w=>w.id===offhand.id));
    verifyOffhand(offhand);
    assert.deepEqual(controls(log+'\n'),controlEvents);
    assert.ok(log.indexOf('INFO: WITNESS nativechest offhand verified')<log.indexOf('INFO: CONTROL nativechest before'),
        'listener-free control must follow native listener removal');
    assert.ok(Number.isInteger(control.id)&&control.id>0&&control.id<=100);
    assert.ok(![...windows,drag,offhand].some(w=>w.id===control.id),'control reused a corrected menu');
    const before=control.states[0];
    assert.ok(validState(before));
    assert.deepEqual(control,{id:control.id,title:'Soil Vanilla',listeners:controlEvents,
        states:[before,(before+1)&32767],sent:(before-1)&32767,packets:['menu'],
        top:[3,0],hotbar8:[0,3],cursor:0,drops:0});
}

function verifyOffhand(proof) {
    const {id,initial,states}=proof;
    assert.ok(Number.isInteger(id)&&id>0&&id<=100);
    assert.ok(states.length===4&&states.every(validState)&&new Set(states.slice(0,3)).size===3);
    for (let i=1;i<=2;i++) assert.equal(states[i],(states[i-1]+1)&32767,'one native state advance per repair');
    const [top,hand]=initial;
    assert.notEqual(top.itemId,hand.itemId);
    for (const [i,item] of initial.entries()) {
        assert.ok(item.present&&Number.isInteger(item.itemId)&&item.itemId>0);
        assert.equal(item.itemCount,3-i);
        assert.deepEqual(item.nbtData.value.soil_native_f,{type:'short',value:71+i});
        assert.deepEqual(item.nbtData.value.CustomModelData,{type:'int',value:761+i});
    }
    assert.deepEqual(proof,{id,title:'Soil Offhand',events:handEvents,initial:[top,hand],button:40,
        states:[states[0],states[1],states[2],states[2]],sent:[states[0],states[0],states[2]],
        corrections:[hand,hand,top].map(item=>({windowId:-2,stateId:0,slot:40,item})),
        packets:[['menu','offhand'],['menu','offhand'],['offhand']],
        top:[3,3,3,2],hand:[2,2,2,3],cursor:0,drops:0});
}

// Container slot zero in the western (LEFT) half is raw slot 27. Use the
// eastern half to open the double chest, so the transfer must cross halves.
function seed(say,{kind,title},count=3) {
    if (devices[kind]) {
        say('execute '+isolated+' run setblock '+left+' '+devices[kind]+'{CustomName:\''+JSON.stringify(title)+
            '\',Items:[{Slot:0b,id:"minecraft:diamond",Count:'+count+'b}]} keep');
        return;
    }
    const double=kind==='trapped';
    if (double) {
        say('setblock '+left+' trapped_chest[facing=north,type=left] keep');
        say('setblock '+right+' trapped_chest[facing=north,type=right] keep');
    } else say('setblock '+left+' '+kind+'[facing=north] keep');
    say('data merge block '+(double?right:left)+' {CustomName:\''+JSON.stringify(title)+'\'}');
    say('item replace block '+left+' container.0 with minecraft:diamond '+count);
}

function contents(kind,open,transferred) {
    const blocks=devices[kind] ? 'if block '+left+' '+devices[kind]+' '+isolated : kind==='trapped'
        ? 'if block '+left+' trapped_chest[facing=north,type=left] if block '+right+
            ' trapped_chest[facing=north,type=right] unless data block '+right+' Items[0]'
        : 'if block '+left+' '+(kind==='barrel'?'barrel[open='+open+']':'chest[type=single]')+
            ' if block '+right+' air';
    const stack=transferred?'unless data block '+left+' Items[0]':
        'if data block '+left+' Items[{Slot:0b,id:"minecraft:diamond",Count:3b}] unless data block '+left+' Items[1]';
    return blocks+' '+stack+' '+(transferred?moved:noItems);
}

export async function exerciseNativeChest({bot,say,send,until,chat,positions,plain,nextSequence,log}) {
    const prior=positions.at(-1);
    assert.ok(prior&&!(prior.flags&7),'expected an absolute starting position');
    const home=[prior.x,prior.y,prior.z].map(v=>v.toFixed(8)).join(' ');
    const wait=(fn,what)=>until(fn,'native chest '+what,10000,false);
    const opened=[],closed=[],updates=[],windows=[],direct=[],wire=[],playerHand=[],shortcuts=[];
    const cleanup={requested:false,ack:null,restored:false};
    let held,evidence,watchShift=false;
    const handlers={
        open_window:p=>opened.push(p),
        close_window:p=>closed.push(p.windowId),
        window_items:p=>{
            if (p.windowId>0) { updates.push(p);wire.push('menu'); }
            if (watchShift && p.windowId===0) wire.push('inventory');
            if (p.windowId===0) playerHand.push(held=p.items[45]);
        },
        set_slot:p=>{
            if (p.windowId>0||p.windowId===-1) { updates.push(p);wire.push('slot'); }
            if (watchShift && (p.windowId===0 || p.windowId===-2 && p.slot!==40)) wire.push('inventory-slot');
            if (p.windowId===0&&p.slot===45) playerHand.push(held=p.item);
            if (p.windowId===-2&&p.slot===40) {
                held=p.item;
                wire.push('offhand');
                direct.push({windowId:p.windowId,stateId:p.stateId,slot:p.slot,item:p.item});
            }
        }
    };
    async function teleport(pos) {
        const start=positions.length,[x,y,z]=pos.split(' ').map(Number);
        say('tp SoilTester '+pos);
        await wait(()=>positions.slice(start).some(p=>Math.hypot(p.x-x,p.y-y,p.z-z)<0.001),'arrival '+pos);
    }
    async function fence(label,conditions,pos=stand) {
        // A later system message drains earlier window packets, including a
        // possible open immediately followed by a close on a denied attempt.
        const start=chat.length,text='native chest proof '+label;
        say('execute positioned '+pos+' if entity @a[name=SoilTester,distance=..0.05,gamemode=creative] '+
            conditions+' '+noDrops+' run tellraw SoilTester '+JSON.stringify({text}));
        await wait(()=>chat.slice(start).some(p=>!p.overlay&&p.text===text),label+' inventory and packet fence');
        // Only failure cleanup deliberately closes a still-open menu.
        if (!(armed&&label==='restored')) assert.deepEqual(closed,[],label+' unexpected server close');
    }
    async function witness(kind,phase) {
        const label=kind+' '+phase,n=allEvents.indexOf(label)+1;
        await wait(()=>events(log()).length>=n,label);
        assert.deepEqual(events(log()),allEvents.slice(0,n));
    }
    function use(kind) {
        bot.write('block_place',{hand:0,location:{x:kind==='trapped'?9:8,y:70,z:12},direction:1,
            cursorX:0.5,cursorY:1,cursorZ:0.5,insideBlock:false,sequence:nextSequence()});
    }
    const blockType=kind=>devices[kind]??(kind==='trapped'?'trapped_chest':kind==='barrel'?'barrel':'chest');
    function removeBlocks(kind) {
        for (const pos of kind==='trapped'?[left,right]:[left]) {
            say('execute if block '+pos+' '+blockType(kind)+' unless data block '+pos+' LootTable '+
                'unless data block '+pos+' Items[0] run setblock '+pos+' air');
        }
    }
    // Only remove a single recognized stack in its expected slot. An unknown
    // stack stays in place and the restoration fence reports the mismatch.
    function take(slot,name,item) {
        const player=!name.startsWith('container.');
        const owner=player?'entity SoilTester':'block '+left;
        const path=owner+(player?' Inventory':' Items');
        const untagged=typeof item==='number';
        const stack=untagged?'id:"minecraft:diamond",Count:'+item+'b':item;
        const block=player?'':'if block '+left+' '+blockType(current)+' unless data block '+left+' LootTable ';
        const noTags=untagged?'unless data '+path+'[0].tag ':'';
        say('execute '+block+'if data '+path+'[{Slot:'+slot+'b,'+stack+'}] unless data '+path+'[1] '+noTags+
            'unless data '+path+'[0].ForgeCaps run item replace '+owner+' '+name+' with minecraft:air');
    }
    // Inspect every correction, including any transient disagreement before
    // the packet fence. Denied drags must also restore the predicted cursor.
    function readback(id,from,items,cursor=empty,required=[]) {
        const seen=new Set();
        let full=false,carried=false;
        for (const p of updates.slice(from)) {
            if (p.windowId===-1) {
                assert.equal(p.slot,-1);
                assert.deepEqual(p.item,cursor);
                carried=true;
                continue;
            }
            assert.equal(p.windowId,id);
            if (p.items) {
                assert.deepEqual(p.items,items);
                assert.deepEqual(p.carriedItem,cursor);
                full=true;
            } else {
                assert.deepEqual(p.item,items[p.slot]);
                seen.add(p.slot);
            }
        }
        if (full) return 'window_items';
        if (required.length&&required.every(slot=>seen.has(slot))&&(!cursor.present||carried)) return 'set_slot';
    }
    let current,armed=false,drag,offhand,control,controlInstalled=false;
    const controlTag='soil_stale_'+Date.now().toString(36);
    const controlItem='id:"minecraft:diamond",Count:3b,tag:{soil_native_control:"'+controlTag+'"}';
    async function exerciseDrag() {
        const title='Soil Drag',raw=[1,27],repairs=[];
        const chest='if block '+left+' chest[type=single] if block '+right+' air ';
        const seeded=chest+'if data block '+left+' Items[{Slot:0b,id:"minecraft:diamond",Count:6b}] '+
            'unless data block '+left+' Items[1] '+noItems;
        const vacantSlots=chest+'unless data block '+left+' Items[0] '+noItems;
        const split=chest+'if data block '+left+' Items[{Slot:1b,id:"minecraft:diamond",Count:3b}] '+
            'unless data block '+left+' Items[1] if data entity SoilTester Inventory[{Slot:9b,id:"minecraft:diamond",Count:3b}] '+
            'unless data entity SoilTester Inventory[1]';
        current='drag';
        seed(say,{kind:'chest',title},6);
        await fence('drag seeded',seeded);
        armed=true;
        await send('soilhello nativechest setup drag');
        await witness('drag','ready');
        const start=updates.length;
        use(current);
        await witness('drag','open allowed');
        await fence('drag opened',seeded);
        assert.equal(opened.length,windows.length+1);
        const {windowId:id,inventoryType,windowTitle}=opened.at(-1);
        assert.equal(inventoryType,2);
        assert.equal(plain(JSON.parse(windowTitle)),title);
        const stack=updates.slice(start).find(p=>p.windowId===id&&p.items)?.items[0];
        assert.ok(stack?.present&&stack.itemCount===6&&Number.isInteger(stack.itemId));
        const half={...stack,itemCount:stack.itemCount/2},cleared=Array(63).fill(empty);
        const distributed=cleared.map((item,i)=>raw.includes(i)?half:item);
        assert.equal(readback(id,start,[stack,...cleared.slice(1)]),'window_items');
        const state=()=>updates.findLast(p=>p.windowId===id).stateId;
        const states=[state()];
        function click(slot,mouseButton,mode,changedSlots,cursorItem) {
            bot.write('window_click',{windowId:id,stateId:state(),slot,mouseButton,mode,changedSlots,cursorItem});
        }
        function distribute(slots) {
            click(-999,0,5,[],stack);
            for (const slot of slots) click(slot,1,5,[],stack);
            const item=slots.length===1?stack:half;
            click(-999,2,5,slots.map(location=>({location,item})),empty);
        }
        // A late acknowledgement from the previous menu must not close this chest.
        const previousClose=windows.at(-1).id;
        bot.write('close_window',{windowId:previousClose});
        const pickup=updates.length;
        click(0,0,0,[{location:0,item:empty}],stack);
        await witness('drag','pickup');
        await fence('drag pickup',vacantSlots);
        readback(id,pickup,cleared,stack);
        states.push(state());

        // An ordinary press while dragging only resets vanilla's gesture.
        // It must not publish or perform a second PICKUP.
        click(-999,0,5,[],stack);
        click(1,1,5,[],stack);
        click(1,0,0,[],stack);
        await fence('drag interrupted',vacantSlots);
        await witness('drag','pickup');

        // Both rejected gestures predict an empty cursor. Each correction
        // must restore all six and advance the state used by the next input.
        for (const [phase,slots] of [['single denied',[1]],['drag denied',raw]]) {
            const from=updates.length;
            distribute(slots);
            await witness('drag',phase);
            await fence('drag '+phase,vacantSlots);
            const repair=readback(id,from,cleared,stack,slots);
            assert.ok(repair,phase+' missing slot or cursor correction');
            assert.notEqual(state(),states.at(-1),phase+' reused the previous window state');
            states.push(state());
            repairs.push(repair);
        }
        const allowed=updates.length;
        distribute(raw);
        await witness('drag','drag allowed');
        await fence('drag distributed',split);
        readback(id,allowed,distributed);
        states.push(state());
        bot.write('close_window',{windowId:id});
        await witness('drag','close');
        await fence('drag closed',split);
        await send('soilhello nativechest verify');
        await witness('drag','verified');
        armed=false;
        await fence('drag verified',split);
        // Raw 27 is native inventory slot 9. Empty both destinations before
        // removing the container so a hidden extra stack cannot be discarded.
        take(9,'inventory.0',3);
        take(1,'container.1',3);
        await fence('drag emptied',vacantSlots);
        removeBlocks(current);
        await fence('drag cleared',vacant+' '+noItems);
        current=undefined;
        const count=stack.itemCount;
        return {id,title,events:events(log()).slice(expected.length),raw,repairs,states,previousClose,interrupted:true,
            top:[count,0,0,0,half.itemCount],player9:[0,0,0,0,half.itemCount],cursor:[0,count,count,count,0],drops:0};
    }

    async function exerciseOffhand() {
        evidence={steps:[],cleanup};
        const title='Soil Offhand',chest='if block '+left+' chest[type=single] if block '+right+' air ';
        const contents=(top,hand)=>chest+'if data block '+left+' Items[{Slot:0b,'+top+'}] '+
            'unless data block '+left+' Items[1] if data entity SoilTester Inventory[{Slot:-106b,'+hand+'}] '+
            'unless data entity SoilTester Inventory[1]';
        const original=contents(diamond,emerald),swapped=contents(emerald,diamond);
        current='offhand';
        say('setblock '+left+' chest[facing=north]{CustomName:\''+JSON.stringify(title)+
            '\',Items:[{Slot:0b,'+diamond+'}]} keep');
        say('item replace entity SoilTester weapon.offhand with minecraft:emerald{soil_native_f:72s,CustomModelData:762} 2');
        await fence('offhand seeded',original);
        await wait(()=>held?.present&&held.itemCount===2,'offhand seed packet');
        const hand=held;
        armed=true;
        await send('soilhello nativechest setup offhand');
        await witness('offhand','ready');
        const start=updates.length;
        use(current);
        await witness('offhand','open allowed');
        await fence('offhand open',original);
        assert.equal(opened.length,windows.length+2);
        const {windowId:id,inventoryType,windowTitle}=opened.at(-1);
        assert.equal(inventoryType,2);
        assert.equal(plain(JSON.parse(windowTitle)),title);
        const top=updates.slice(start).find(p=>p.windowId===id&&p.items)?.items[0];
        assert.ok(top?.present&&top.itemCount===3&&top.itemId!==hand.itemId);
        const layout=item=>[item,...Array(62).fill(empty)];
        assert.equal(readback(id,start,layout(top)),'window_items');
        const state=()=>updates.findLast(p=>p.windowId===id).stateId;
        const states=[state()],sent=[],topCounts=[top.itemCount],first=direct.length,packets=[];
        const summary=item=>item?.present?{itemId:item.itemId,count:item.itemCount}:null;
        const checkHand=(from,item)=>{
            for (const update of playerHand.slice(from)) assert.deepEqual(update,item,'player window overwrote offhand');
            assert.deepEqual(held,item,'last client offhand');
        };
        assert.deepEqual(held,hand,'offhand changed while opening the chest');
        evidence.windowId=id;
        evidence.initial={top:summary(top),hand:summary(hand)};
        // F over a slot is a SWAP click. The offhand is outside this window,
        // so a full menu repair alone cannot correct the client's prediction.
        for (const stage of ['denied','stale','allowed']) {
            const allow=stage==='allowed',from=updates.length,before=direct.length,wireStart=wire.length;
            const stateId=stage==='stale'?states[0]:state(),handStart=playerHand.length;
            const step={stage,sent:stateId,before:state(),witness:false,native:false,menu:false};
            evidence.steps.push(step);
            try {
                sent.push(stateId);
                bot.write('window_click',{windowId:id,stateId,mode:2,mouseButton:40,slot:0,
                    changedSlots:[{location:0,item:hand}],cursorItem:empty});
                // The console and client have separate input queues. A stale click has no
                // new callback, so wait for its first response before sending the fence.
                const phase=allow?'swap allowed':'swap denied';
                if (stage==='stale') await wait(()=>updates.length>from||direct.length>before,'stale click response');
                else {
                    await witness('offhand',phase);
                    step.witness=true;
                }
                await fence('offhand '+stage,allow?swapped:original);
                step.native=true;
                await witness('offhand',phase);
                step.witness=true;
                const repair=readback(id,from,layout(allow?hand:top));
                if (!allow) {
                    assert.equal(repair,'window_items',stage+' missing full menu repair');
                    const frames=updates.slice(from).filter(p=>p.items);
                    assert.equal(frames.length,1,stage+' duplicate menu repair');
                    topCounts.push(frames[0].items[0].itemCount);
                    assert.notEqual(state(),states.at(-1));
                    assert.equal(state(),(states.at(-1)+1)&32767,'one native state advance per repair');
                    step.menu=true;
                } else topCounts.push(hand.itemCount);
                packets.push(wire.slice(wireStart));
                if (direct.length===before) {
                    assert.deepEqual(packets.at(-1),allow?[]:['menu'],stage+' unexpected packets before missing offhand');
                    if (!allow) checkHand(handStart,hand);
                }
                assert.ok(direct.length>before,'native chest offhand '+stage+' -2/40 missing after packet fence');
                assert.deepEqual(packets.at(-1),allow?['offhand']:['menu','offhand'],stage+' offhand packet order');
                assert.deepEqual(direct.slice(before),[{windowId:-2,stateId:0,slot:40,item:allow?top:hand}]);
                checkHand(handStart,allow?top:hand);
                states.push(state());
            } finally {
                // Keep only the observed protocol facts. Never serialize the player's inventory.
                step.after=state();
                step.wire=wire.slice(wireStart);
                step.direct=direct.slice(before).map(({windowId,stateId,slot,item})=>
                    ({windowId,stateId,slot,item:summary(item)}));
                step.playerHand=playerHand.slice(handStart).map(summary);
                step.held=summary(held);
            }
        }
        const closingHand=playerHand.length;
        bot.write('close_window',{windowId:id});
        await witness('offhand','close');
        await fence('offhand closed',swapped);
        await send('soilhello nativechest verify');
        await witness('offhand','verified');
        armed=false;
        await fence('offhand verified',swapped);
        checkHand(closingHand,top);
        const corrections=direct.slice(first);
        take(-106,'weapon.offhand',diamond);
        take(0,'container.0',emerald);
        await fence('offhand emptied',chest+'unless data block '+left+' Items[0] '+noItems);
        removeBlocks(current);
        await fence('offhand cleared',vacant+' '+noItems);
        current=undefined;
        return {id,title,events:events(log()).slice(expected.length+dragEvents.length),button:40,
            states,sent,initial:[top,hand],corrections,packets,top:topCounts,
            hand:[hand.itemCount,...corrections.map(p=>p.item.itemCount)],cursor:0,drops:0};
    }

    async function exerciseControl() {
        const title='Soil Vanilla',chest='if block '+left+' chest[type=single] if block '+right+' air ';
        const count=item=>item?.present?item.itemCount:0;
        const observed=evidence.control={listeners:[]};
        const seeded=chest+'if data block '+left+' Items[{Slot:0b,'+controlItem+'}] '+
            'unless data block '+left+' Items[1] '+noItems;
        const moved=chest+'unless data block '+left+' Items[0] if data entity SoilTester Inventory[{Slot:8b,'+
            controlItem+'}] unless data entity SoilTester Inventory[1]';
        async function listeners(phase,index) {
            const from=log().length;
            await send('soilhello nativechest control'+phase);
            await wait(()=>controls(log().slice(from)).length>0,'control '+phase+' listener counts');
            assert.deepEqual(controls(log()),controlEvents.slice(0,index));
            assert.deepEqual(events(log()),allEvents,'unexpected native chest callback during control');
            observed.listeners=controls(log());
        }
        await listeners('before',1);
        current='control';
        say('setblock '+left+' chest[facing=north]{CustomName:\''+JSON.stringify(title)+
            '\',Items:[{Slot:0b,'+controlItem+'}]} keep');
        await fence('control seeded',seeded);
        controlInstalled=true;
        const start=updates.length,opening=opened.length;
        armed=true;
        use(current);
        await wait(()=>opened.length>opening&&updates.length>start,'control fresh menu');
        await fence('control opened',seeded);
        assert.equal(opened.length,opening+1);
        const {windowId:id,inventoryType,windowTitle}=opened.at(-1);
        assert.ok(!opened.slice(0,-1).some(w=>w.windowId===id),'control must use a fresh window');
        assert.equal(inventoryType,2);
        assert.equal(plain(JSON.parse(windowTitle)),title);
        const initial=updates[start],stack=initial.items?.[0];
        assert.equal(updates.length,start+1,'control was already corrected');
        assert.ok(stack?.present&&stack.itemCount===3);
        assert.equal(stack.nbtData?.value?.soil_native_control?.value,controlTag);
        const layout=slot=>Array.from({length:63},(_,i)=>i===slot?stack:empty);
        assert.equal(readback(id,start,layout(0)),'window_items');
        const before=initial.stateId,sent=(before-1)&32767,from=updates.length,wireStart=wire.length;
        assert.ok(validState(before)&&sent!==before);
        Object.assign(observed,{id,before,sent});
        // A fresh menu without click listeners follows vanilla: apply the stale shift
        // once, then send the authoritative full menu instead of vetoing the transfer.
        bot.write('window_click',{windowId:id,stateId:sent,slot:0,mode:1,mouseButton:0,
            changedSlots:[{location:0,item:empty},{location:62,item:stack}],cursorItem:empty});
        await wait(()=>updates.length>from,'control stale shift correction');
        const repair=updates[from];
        Object.assign(observed,{after:repair.stateId,packets:wire.slice(wireStart),
            top:count(repair.items?.[0]),hotbar8:count(repair.items?.[62])});
        await fence('control transferred',moved);
        assert.equal(readback(id,from,layout(62)),'window_items');
        assert.equal(repair.stateId,(before+1)&32767,'control should advance exactly once');
        bot.write('close_window',{windowId:id});
        await listeners('after',2);
        armed=false;
        await fence('control closed',moved);
        const packets=observed.packets=wire.slice(wireStart);
        assert.deepEqual(packets,['menu'],'control must have exactly one full correction');
        take(8,'hotbar.8',controlItem);
        await fence('control emptied',chest+'unless data block '+left+' Items[0] '+noItems);
        removeBlocks(current);
        await fence('control cleared',vacant+' '+noItems);
        current=undefined;
        return {id,title,listeners:controls(log()),states:[before,repair.stateId],sent,packets,
            top:[count(stack),count(repair.items[0])],hotbar8:[count(initial.items[62]),count(repair.items[62])],
            cursor:count(repair.carriedItem),drops:0};
    }

    async function restore() {
        async function attempt(action) {
            try { await action(); }
            catch (error) { failures.push(error); }
        }
        if (armed) await attempt(async()=>{
            cleanup.requested=true;
            const from=log().length;
            await send('soilhello nativechest '+(current==='control'?'controlcleanup':'cleanup'));
            let reply;
            await wait(()=>reply=/^INFO: CLEANUP nativechest ([^\r\n]+)\r?\n/m.exec(log().slice(from)),
                'listener removal and window close acknowledgement');
            if (current!=='control' && reply[1]==='inactive') {
                const seen=events(log());
                assert.ok(!seen.includes(current+' ready')||seen.includes(current+' close'),
                    'native chest session disappeared before window close');
            } else assert.equal(reply[1],current+' stopped and closed');
            cleanup.ack=reply[1];
        });
        // An unacknowledged session may still access the menu. Leave its contents in place.
        if (current && (!armed || cleanup.ack)) await attempt(()=>{
            if (current==='control') {
                if (!controlInstalled) return;
                take(0,'container.0',controlItem);
                take(8,'hotbar.8',controlItem);
                const drops='@e[type=minecraft:item,'+area+',nbt={Item:{'+controlItem+'}}]';
                say('execute if entity '+drops+' run kill '+drops);
            } else if (current==='offhand') {
                for (const item of [diamond,emerald]) {
                    take(0,'container.0',item);
                    take(-106,'weapon.offhand',item);
                    const drops='@e[type=minecraft:item,'+area+',nbt={Item:{'+item+'}}]';
                    say('execute if entity '+drops+' run kill '+drops);
                }
            } else if (current==='drag') {
                take(0,'container.0',6);
                take(1,'container.1',3);
                take(9,'inventory.0',3);
                take(0,'hotbar.0',6); // cleanup can return the carried stack
            } else {
                take(0,'container.0',3);
                take(8,'hotbar.8',3);
            }
            removeBlocks(current);
        });
        await attempt(async()=>{
            await teleport(home);
            say('execute if block '+floor+' bedrock run setblock '+floor+' air');
        });
        await attempt(async()=>{
            await fence('restored',pristine+' '+noItems,home);
            cleanup.restored=true;
        });
    }

    await fence('pristine',pristine+' '+noItems,home);
    for (const [name,fn] of Object.entries(handlers)) bot.on(name,fn);
    const failures=[];
    try {
        say('setblock '+floor+' bedrock keep');
        await teleport(stand);
        await fence('arrived','if block '+floor+' bedrock '+vacant+' '+noItems);
        for (const fixture of cases) {
            const {kind,title,size,slot}=fixture,index=windows.length;
            current=kind;
            seed(say,fixture);
            await fence(kind+' seeded',contents(kind,false,false));
            armed=true;
            await send('soilhello nativechest setup '+kind);
            await witness(kind,'ready');
            const start=updates.length;
            use(kind);
            await witness(kind,'open denied');
            await fence(kind+' denied',contents(kind,false,false));
            const deniedWindows=opened.length-index;
            assert.equal(deniedWindows,0,kind+' denied window was sent');
            assert.ok(!updates.slice(start).some(p=>p.windowId>0),kind+' sent denied contents');

            use(kind);
            await witness(kind,'open allowed');
            await fence(kind+' open',contents(kind,true,false));
            assert.equal(opened.length,index+1);
            const {windowId:id,inventoryType,windowTitle}=opened[index];
            assert.equal(inventoryType,fixture.menu??(size/9-1),kind+' protocol menu');
            assert.equal(plain(JSON.parse(windowTitle)),title);
            const first=updates.slice(start).find(p=>p.windowId===id&&p.items);
            assert.ok(first,kind+' missing window contents');
            const stack=first.items[slot],last=size+35;
            assert.ok(stack?.present&&stack.itemCount===3&&Number.isInteger(stack.itemId));
            const initial=Array.from({length:size+36},(_,i)=>i===slot?stack:empty);
            assert.equal(readback(id,start,initial),'window_items');
            const state=()=>updates.findLast(p=>p.windowId===id).stateId;
            if (kind==='chest') for (const key of keys) {
                const {mode,button}=key;
                const before=state(),from=updates.length,packetStart=wire.length;
                // Predict the vanilla client result. The server must replace it with the original contents.
                const predicted=key.key==='DROP'?{...stack,itemCount:2}:empty;
                const changedSlots=mode===3?[]:[{location:slot,item:predicted}];
                if (mode===2) changedSlots.push({location:last,item:stack});
                bot.write('window_click',{windowId:id,stateId:before,slot,mode,mouseButton:button,
                    changedSlots,cursorItem:mode===3?{...stack,itemCount:64}:empty});
                await witness(kind,key.key+' denied');
                await fence(key.key+' denied',contents(kind,true,false));
                assert.equal(readback(id,from,initial),'window_items');
                const packets=wire.slice(packetStart);
                assert.deepEqual(packets,['menu'],key.key+' correction');
                shortcuts.push({...key,before,after:state(),packets});
            }
            function shift() {
                bot.write('window_click',{windowId:id,stateId:state(),slot,mode:1,mouseButton:0,
                    changedSlots:[{location:slot,item:empty},{location:last,item:stack}],cursorItem:empty});
            }
            const before=state(),denied=updates.length,deniedStart=wire.length;
            watchShift=true;
            shift();
            await witness(kind,'click denied');
            await fence(kind+' rejected',contents(kind,true,false));
            const repair=readback(id,denied,initial);
            const after=state(),deniedPackets=wire.slice(deniedStart);
            assert.equal(repair,'window_items',kind+' denied Shift must restore the full window');
            assert.deepEqual(deniedPackets,['menu'],kind+' denied Shift correction');
            assert.equal(after,(before+1)&32767,kind+' denied Shift must advance the state once');
            const allowedStart=wire.length;
            shift();
            await witness(kind,'click allowed');
            await fence(kind+' transferred',contents(kind,true,true));
            const accepted=state(),allowedPackets=wire.slice(allowedStart);
            watchShift=false;
            assert.deepEqual(allowedPackets,[],kind+' correctly predicted Shift must need no correction');
            assert.equal(accepted,after,kind+' correctly predicted Shift must preserve the state');
            bot.write('close_window',{windowId:id});
            await witness(kind,'close');
            await fence(kind+' closed',contents(kind,false,true));
            await send('soilhello nativechest verify');
            await witness(kind,'verified');
            armed=false;
            await fence(kind+' verified',contents(kind,false,true));
            assert.equal(opened.length,index+1);
            take(8,'hotbar.8',3);
            removeBlocks(kind);
            await fence(kind+' cleared',vacant+' '+noItems);
            current=undefined;
            windows.push({...fixture,id,states:[before,after,accepted],packets:[deniedPackets,allowedPackets],repair,deniedWindows,
                top:[stack.itemCount,stack.itemCount,0],hotbar8:[0,0,stack.itemCount],cursor:0,drops:0});
        }
        drag=await exerciseDrag();
        offhand=await exerciseOffhand();
        control=await exerciseControl();
    } catch (error) {
        failures.push(error);
    } finally {
        try { await restore(); }
        catch (error) { failures.push(error); }
        finally { for (const [name,fn] of Object.entries(handlers)) bot.removeListener(name,fn); }
    }
    try {
        if (failures.length>1) throw new AggregateError(failures,
            'Native chest probe failed ('+failures[0]+'), then restoration failed ('+failures.slice(1).join(' / ')+')',
            {cause:failures[0]});
        if (failures.length) throw failures[0];
        assert.equal(opened.length,windows.length+3);
        const proof={events:events(log()).slice(0,expected.length),windows,shortcuts,serverCloses:closed,
            restored:true,drag,offhand,control};
        verifyNativeChest(proof,log());
        return proof;
    } catch (error) {
        if (evidence) error.nativeChestEvidence=evidence;
        throw error;
    }
}

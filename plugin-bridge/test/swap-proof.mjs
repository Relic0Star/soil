import assert from 'node:assert/strict';

// Decision, original slot zero and offhand, then their native contents after F.
const steps=[
    ['cancel','flint5','feather3','flint5','feather3'],
    ['allow','flint5','feather3','feather3','flint5'],
    ['edit','feather3','flint5','flint4','feather3'],
    ['switch','flint4','feather3','flint4','feather3'],
    ['allow','flint4','feather3','feather3','flint4'],
    ['allow','empty','flint4','flint4','empty'],
    ['allow','flint4','empty','empty','flint4']
];
const states=steps.map(([decision,,,first,off])=>[decision==='switch'?1:0,first,off]);
const expected=steps.flatMap(([decision,first,off],i)=>[
    (i+1)+' before '+first+' '+off+' to '+off+' '+first,
    (i+1)+' monitor '+decision+' '+(decision==='edit'?'flint4':off)+' '+first,
    (i+1)+' after '+states[i].join(' ')
]);
const events=log=>[...log.matchAll(/^INFO: WITNESS hand swap ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);
const windowStages=['open empty flint4','before feather3 flint4 to flint4 feather3',
    'monitor edit flint4 feather2','after flint4 feather2','close flint4 feather2'];
const windowEvents=log=>[...log.matchAll(/^INFO: WITNESS window swap ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);
const stand='29.5 64 25.5',support='29 63 25';
const pristine='if block '+support+' air if block 29 64 25 air if block 29 65 25 air ';
const area='type=minecraft:item,x=29.5,y=64,z=25.5,distance=..4';
const noDrops='unless entity @e['+area+'] ';
const flint='{soil_swap:91s,CustomModelData:731}',feather='{soil_swap:92s,CustomModelData:732}';
const stacks={
    flint5:'id:"minecraft:flint",Count:5b,tag:'+flint,
    flint4:'id:"minecraft:flint",Count:4b,tag:'+flint,
    feather2:'id:"minecraft:feather",Count:2b,tag:'+feather,
    feather3:'id:"minecraft:feather",Count:3b,tag:'+feather
};
const here=(pos,mode,selected)=>'positioned '+pos+' if entity @a[name=SoilTester,distance=..0.05,gamemode='+
    mode+',nbt={SelectedItemSlot:'+selected+'}] ';
function inventory(first,off) {
    const occupied=[[0,first],[-106,off]].filter(([,name])=>name!=='empty');
    return occupied.map(([slot,name])=>'if data entity SoilTester Inventory[{Slot:'+slot+'b,'+stacks[name]+'}] ').join('')+
        'unless data entity SoilTester Inventory['+occupied.length+'] ';
}
const state=(selected,first,off)=>here(stand,'survival',selected)+inventory(first,off)+noDrops;

export function verifySwap(proof,log) {
    assert.doesNotMatch(log,/AssertionError: Hand swap probe /);
    assert.deepEqual(events(log+'\n'),expected);
    assert.deepEqual(proof.events,expected);
    assert.deepEqual(proof.states,states);
    assert.equal(proof.selection,1,'listener hotbar selection was overwritten');
    assert.equal(proof.initial.length,2);
    assert.notEqual(proof.initial[0].itemId,proof.initial[1].itemId);
    for (const [i,item] of proof.initial.entries()) {
        assert.ok(item.present && Number.isInteger(item.itemId) && item.itemId>0);
        assert.equal(item.itemCount,i===0?5:3);
        assert.deepEqual(item.nbtData.value.soil_swap,{type:'short',value:91+i});
        assert.deepEqual(item.nbtData.value.CustomModelData,{type:'int',value:731+i});
    }
    assert.deepEqual(proof.repairs,proof.initial.map((item,i)=>({windowId:-2,slot:i===0?0:40,item})));
    const win=proof.windowSwap;
    assert.deepEqual(windowEvents(log+'\n'),windowStages);
    assert.ok(Number.isInteger(win.windowId) && win.windowId>0 && win.windowId<=100);
    assert.deepEqual(win.events,windowStages);
    assert.deepEqual(win.serverCloses,[]);
    assert.deepEqual(win.main,{...proof.initial[0],itemCount:4});
    assert.deepEqual(win.offhand,{windowId:-2,slot:40,item:{...proof.initial[1],itemCount:2}});
    assert.equal(win.top,0);
    assert.deepEqual(win.cursor,{present:false});
    assert.equal(proof.restored,true);
}

export async function exerciseSwap({bot,say,chat,until,positions,nextSequence,log}) {
    const wait=(fn,label)=>until(fn,'hand swap '+label,10000,false);
    const previous=positions.at(-1);
    assert.ok(previous && !(previous.flags&7),'absolute swap origin');
    const origin=[previous.x,previous.y,previous.z].map(n=>n.toFixed(8)).join(' ');
    const clean=here(origin,'creative',0)+inventory('empty','empty')+pristine+noDrops;
    const proof={events:[],states:[],initial:[],repairs:[],selection:null,restored:false};
    const client=[],direct=[],selections=[];
    const opened=[],serverCloses=[],updates=[];
    let closeSent=false;
    const handlers={
        open_window:p=>opened.push(p),
        close_window:p=>serverCloses.push(p.windowId),
        window_items:p=>{
            if (p.windowId===0) { client[0]=p.items[36];client[1]=p.items[45]; }
            if (p.windowId>0) updates.push(p);
        },
        set_slot:p=>{
            if (p.windowId>0 || p.windowId===-1 && opened.length) updates.push(p);
            const slot=p.windowId===-2 ? p.slot : p.windowId===0 ? ({36:0,45:40})[p.slot] : undefined;
            if (slot!==0 && slot!==40) return;
            client[slot===0?0:1]=p.item;
            if (p.windowId===-2) direct.push({windowId:p.windowId,slot:p.slot,item:p.item});
        },
        held_item_slot:p=>selections.push(p.slot)
    };
    async function fence(label,condition,retry=false) {
        const start=chat.length,text='SoilSwap '+label;
        const command='execute '+condition+'run tellraw SoilTester '+JSON.stringify({text});
        // A held_item_slot packet and console queries can reach different tick queues.
        let next=0;
        await wait(()=>{
            if (chat.slice(start).some(m=>!m.overlay && m.text===text)) return true;
            if (Date.now()>=next) { say(command);next=retry?Date.now()+150:Infinity; }
            return false;
        },label);
    }
    async function move(pos) {
        const start=positions.length,[x,y,z]=pos.split(' ').map(Number);
        say('tp SoilTester '+pos);
        await wait(()=>positions.slice(start).some(p=>!(p.flags&7) && Math.hypot(p.x-x,p.y-y,p.z-z)<0.01),
            'arrival '+pos);
    }
    async function closeWindow() {
        if (!opened.length || closeSent || serverCloses.length) return;
        closeSent=true;
        bot.write('close_window',{windowId:opened[0].windowId});
        await wait(()=>windowEvents(log()).some(line=>line.startsWith('close ')),'window close callback');
    }
    async function exerciseWindowSwap(wire) {
        await wait(()=>opened.length && updates.some(p=>p.items) && windowEvents(log()).length,'window open');
        const {windowId,inventoryType,windowTitle}=opened[0];
        assert.equal(inventoryType,0); // generic_9x1
        assert.match(windowTitle,/Soil Window Swap/);
        const initial=updates.find(p=>p.items);
        assert.equal(initial.windowId,windowId);
        assert.deepEqual(initial.items,Array(45).fill(wire.empty));
        assert.deepEqual(initial.carriedItem,wire.empty);
        assert.deepEqual(windowEvents(log()),windowStages.slice(0,1));
        await fence('window opened',state(0,'empty','flint4'));

        // The 9-slot chest exposes hotbar zero at raw 36 and has no offhand slot.
        function mainSince(start) {
            const frame=updates.slice(start).findLast(p=>p.windowId===windowId && (p.items || p.slot===36));
            return frame?.items?.[36] ?? frame?.item;
        }
        const seed=updates.length;
        say('item replace entity SoilTester hotbar.0 with minecraft:feather'+feather+' 3');
        await wait(()=>mainSince(seed)?.present,'window main hand seed');
        await fence('window seeded',state(0,'feather3','flint4'));
        assert.deepEqual(mainSince(seed),wire.feather3);
        assert.equal(opened.length,1);
        assert.deepEqual(serverCloses,[]);

        // Exercise the F action itself. A window_click with button 40 has a different repair path.
        const start=updates.length,from=direct.length;
        bot.write('block_dig',{status:6,location:{x:0,y:0,z:0},face:0,sequence:nextSequence()});
        await wait(()=>windowEvents(log()).length>=4,'window swap callbacks');
        assert.deepEqual(windowEvents(log()),windowStages.slice(0,4));
        await wait(()=>mainSince(start)?.present,'window swapped main hand');
        await fence('window swapped',state(0,'flint4','feather2'));
        assert.equal(opened.length,1);
        assert.deepEqual(serverCloses,[]);
        const main=mainSince(start);
        assert.deepEqual(main,wire.flint4);
        let cursor=initial.carriedItem;
        for (const p of updates) {
            if (p.windowId===-1) {
                assert.equal(p.slot,-1);
                cursor=p.item;
            } else {
                assert.equal(p.windowId,windowId);
                if (p.items) {
                    assert.equal(p.items.length,45);
                    assert.ok(p.items.every((s,i)=>i===36 || !s.present),'unexpected item in window');
                    cursor=p.carriedItem;
                } else if (p.slot!==36) assert.deepEqual(p.item,wire.empty);
            }
            assert.deepEqual(cursor,wire.empty);
        }
        // Capture before close. A later inventory refresh cannot satisfy this check.
        const offhand=direct.slice(from).findLast(p=>p.slot===40);
        await closeWindow();
        await fence('window closed',state(0,'flint4','feather2'));
        assert.ok(offhand,'window swap missing -2/40 for edited feather2 before close');
        assert.deepEqual(offhand.item,{...wire.feather3,itemCount:2});
        return {windowId,events:windowEvents(log()),serverCloses:[...serverCloses],main,offhand,
            top:initial.items.slice(0,9).filter(item=>item.present).length,cursor};
    }
    await fence('pristine',clean);
    for (const [name,fn] of Object.entries(handlers)) bot.on(name,fn);
    try {
        say('setblock '+support+' bedrock keep');
        await move(stand);
        say('gamemode survival SoilTester');
        say('item replace entity SoilTester hotbar.0 with minecraft:flint'+flint+' 5');
        say('item replace entity SoilTester weapon.offhand with minecraft:feather'+feather+' 3');
        await fence('ready',state(0,'flint5','feather3'));
        await wait(()=>client[0]?.itemCount===5 && client[1]?.itemCount===3,'initial client hands');
        proof.initial=client.slice();
        const wire={flint5:proof.initial[0],feather3:proof.initial[1],
            flint4:{...proof.initial[0],itemCount:4},empty:{present:false}};
        for (const [i,[decision,first,off]] of steps.entries()) {
            const step=i+1;
            if (step===5) {
                bot.write('held_item_slot',{slotId:0});
                await fence('reselected',state(0,first,off),true);
            }
            if (step===6) {
                say('item replace entity SoilTester hotbar.0 with minecraft:air');
                await fence('empty main hand',state(0,first,off));
            }
            const from=direct.length,selectedFrom=selections.length;
            bot.write('block_dig',{status:6,location:{x:0,y:0,z:0},face:0,sequence:nextSequence()});
            await wait(()=>events(log()).length>=step*3,'callbacks '+step);
            proof.events=events(log());
            assert.deepEqual(proof.events,expected.slice(0,step*3));
            await fence('state '+step,state(...states[i]));
            const wanted=states[i].slice(1).map(name=>wire[name]);
            await wait(()=>wanted.every((item,j)=>item.present===client[j]?.present &&
                item.itemCount===client[j]?.itemCount),'client hands '+step);
            assert.deepEqual(client,wanted,'client tags after hand swap '+step);
            const [,,selected,slot0,offhand]=proof.events.at(-1).split(' ');
            proof.states.push([Number(selected),slot0,offhand]);
            if (decision==='cancel') {
                // An unchanged server snapshot cannot by itself undo the client's predicted swap.
                for (const slot of [0,40]) {
                    const repair=direct.slice(from).findLast(p=>p.slot===slot);
                    assert.ok(repair,'missing direct correction for slot '+slot);
                    assert.deepEqual(repair.item,proof.initial[slot===0?0:1]);
                    proof.repairs.push(repair);
                }
            }
            if (decision==='switch') {
                proof.selection=selections.slice(selectedFrom).at(-1);
                assert.equal(proof.selection,1);
            }
        }
        proof.windowSwap=await exerciseWindowSwap(wire);
    } finally {
        if (opened.length && !closeSent && !serverCloses.length)
            bot.write('close_window',{windowId:opened[0].windowId});
        for (const [name,fn] of Object.entries(handlers)) bot.removeListener(name,fn);
        // The pristine fence established that all three slots and the support were empty.
        for (const [slot,name] of [[0,'hotbar.0'],[1,'hotbar.1'],[-106,'weapon.offhand']])
            say('execute if data entity SoilTester Inventory[{Slot:'+slot+'b}] run item replace entity SoilTester '+name+' with minecraft:air');
        for (const tag of [flint,feather]) {
            const drops='@e['+area+',nbt={Item:{tag:'+tag+'}}]';
            say('execute if entity '+drops+' run kill '+drops);
        }
        bot.write('held_item_slot',{slotId:0});
        say('gamemode creative SoilTester');
        try { await move(origin); }
        finally { say('execute if block '+support+' bedrock run setblock '+support+' air'); }
    }
    await fence('restored',clean,true);
    proof.restored=true;
    verifySwap(proof,log());
    return proof;
}

import assert from 'node:assert/strict';

// The Bukkit monitor calls the mod synchronously. This single native trace
// proves the order even when the process pipes deliver the two logs separately.
const native=['CANCEL','KEPT','EDIT','BUKKIT_SWAP','SWAPPED','BUKKIT_DROP1','CANCEL_TOSS','REFUNDED',
    'BUKKIT_DROP2','ALLOW_TOSS','DROPPED','PEARLS_READY','PEARLS_SWAP','PEARLS_KEPT'];
const bukkit=['swap before 2 5','swap monitor 2 4','swap after 2 4',
    'drop1 before 2 1','drop1 monitor allow','drop1 after 2 4',
    'drop2 before 2 1','drop2 monitor allow','drop2 after 1 4'];
const forgeEvents=log=>[...log.matchAll(/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[SoilCheck\/\]: SOIL_FORGE_HANDS_(\w+)\r?\n/gm)].map(m=>m[1]);
const pluginEvents=log=>[...log.matchAll(/^INFO: WITNESS forge hands ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);
const stand='22.5 64 30.5',support='22 63 30';
const pristine='if block '+support+' air if block 22 64 30 air if block 22 65 30 air ';
const area='type=minecraft:item,x=22.5,y=64,z=30.5,distance=..4';
const nearby='@e['+area+']',tagged='@e['+area+',tag=soil_forge_hands]';
const here=(pos,mode)=>'positioned '+pos+' if entity @a[name=SoilTester,distance=..0.05,gamemode='+mode+
    ',nbt={SelectedItemSlot:0}] ';
const tag=(marker,model)=>'{soil_forge_hands:'+marker+'s,CustomModelData:'+model+'}';
const gold=(n,model)=>'id:"minecraft:gold_nugget",Count:'+n+'b,tag:'+tag(101,model);
const copper=(n,model)=>'id:"minecraft:copper_ingot",Count:'+n+'b,tag:'+tag(102,model);
const ground='@e['+area+',tag=soil_forge_hands,nbt={PickupDelay:32767s,NoGravity:1b,Item:{'+copper(1,813)+'}}]';
const pearls=slot=>'if data entity SoilTester Inventory[{Slot:'+slot+'b,id:"minecraft:ender_pearl",Count:17b,tag:'+
    tag(103,815)+'}] unless data entity SoilTester Inventory[1] unless entity '+nearby+' ';
const initial=[gold(5,811),copper(3,812)],edited=[copper(2,813),gold(4,814)];
const inventory=([main,off])=>'if data entity SoilTester Inventory[{Slot:0b,'+main+'}] '+
    'if data entity SoilTester Inventory[{Slot:-106b,'+off+'}] unless data entity SoilTester Inventory[2] ';
const steps=[
    {status:6,forge:2,plugin:0,hands:initial},
    {status:6,forge:5,plugin:3,hands:edited},
    {status:4,forge:8,plugin:6,hands:edited},
    {status:4,forge:11,plugin:9,hands:[copper(1,813),gold(4,814)]}
];
function expectedHands([main,off]) {
    const change=(item,itemCount,model)=>({...item,itemCount,nbtData:{...item.nbtData,
        value:{...item.nbtData.value,CustomModelData:{type:'int',value:model}}}});
    const swapped=[change(off,2,813),change(main,4,814)];
    return [[main,off],swapped,swapped,[{...swapped[0],itemCount:1},swapped[1]]];
}

export function verifyForgeHands(proof,log) {
    assert.doesNotMatch(log,/AssertionError: Forge hand |Forge hand (?:monitor|check) failed/);
    assert.deepEqual(forgeEvents(log+'\n'),native);
    assert.deepEqual(pluginEvents(log+'\n'),bukkit);
    assert.deepEqual(proof.forge,native);
    assert.deepEqual(proof.bukkit,bukkit);
    assert.equal(proof.initial.length,2);
    assert.notEqual(proof.initial[0].itemId,proof.initial[1].itemId);
    for (const [i,item] of proof.initial.entries()) {
        assert.ok(item.present && Number.isInteger(item.itemId) && item.itemId>0);
        assert.equal(item.itemCount,i===0?5:3);
        assert.deepEqual(item.nbtData.value.soil_forge_hands,{type:'short',value:101+i});
        assert.deepEqual(item.nbtData.value.CustomModelData,{type:'int',value:811+i});
    }
    const wanted=expectedHands(proof.initial);
    assert.deepEqual(proof.hands,wanted);
    assert.deepEqual(proof.entities,[0,0,0,1]);
    assert.equal(proof.updates.length,4);
    for (const [step,updates] of proof.updates.entries()) {
        for (const {windowId,slot,item} of updates) {
            assert.ok((windowId===0 || windowId===-2) && (slot===0 || slot===40));
            assert.deepEqual(item,wanted[step][slot===0?0:1],'incorrect hand update at step '+(step+1));
        }
        // The first F needs both direct corrections. An accepted F must send
        // both edited stacks. The Forge refund reverses a predicted Q debit.
        assert.deepEqual(updates.filter(p=>p.windowId===-2).map(p=>p.slot),step===0?[0,40]:[]);
        if (step===1) assert.ok([0,40].every(slot=>updates.some(p=>p.slot===slot)));
        if (step===2) assert.ok(updates.some(p=>p.slot===0),'missing refund correction');
    }
    const {before,after,updates}=proof.overflow;
    const stack=before[0],empty={present:false};
    assert.ok(stack.present && Number.isInteger(stack.itemId) && stack.itemId>0 && stack.itemCount===17);
    assert.deepEqual(stack.nbtData.value.soil_forge_hands,{type:'short',value:103});
    assert.deepEqual(stack.nbtData.value.CustomModelData,{type:'int',value:815});
    assert.deepEqual(before,[stack,empty]);
    assert.deepEqual(after,[empty,stack]);
    assert.ok([0,40].every(slot=>updates.some(p=>p.slot===slot)));
    for (const update of updates) {
        assert.equal(update.windowId,0,'unexpected direct correction for native pearl swap');
        assert.ok(update.slot===0 || update.slot===40);
        assert.deepEqual(update.item,update.slot===0?empty:stack);
    }
    assert.equal(proof.restored,true);
}

export async function exerciseForgeHands({bot,say,send,chat,until,positions,nextSequence,log}) {
    const wait=(fn,label)=>until(fn,'Forge hands '+label,10000,false);
    const start=positions.at(-1);
    assert.ok(start && !(start.flags&7),'absolute Forge hands origin');
    const origin=[start.x,start.y,start.z].map(n=>n.toFixed(8)).join(' ');
    const clean=here(origin,'creative')+'unless data entity SoilTester Inventory[0] '+pristine+'unless entity '+nearby+' ';
    const player=here(stand,'survival');
    const proof={forge:[],bukkit:[],initial:[],hands:[],updates:[],entities:[],restored:false};
    const client=[],updates=[];
    function update(windowId,slot,item) {
        if (slot!==0 && slot!==40) return;
        client[slot===0?0:1]=item;
        updates.push({windowId,slot,item});
    }
    const handlers={
        window_items:p=>{if (p.windowId===0) { update(0,0,p.items[36]);update(0,40,p.items[45]); }},
        set_slot:p=>{
            if (p.windowId===-2) update(-2,p.slot,p.item);
            if (p.windowId===0) update(0,({36:0,45:40})[p.slot],p.item);
        }
    };
    const tell=label=>'tellraw SoilTester '+JSON.stringify({text:'SoilForgeHands '+label});
    const lines=from=>chat.slice(from).filter(m=>!m.overlay).map(m=>m.text);
    async function fence(label,condition) {
        const from=chat.length;
        say('execute '+condition+'run '+tell(label));
        await wait(()=>lines(from).includes('SoilForgeHands '+label),label);
    }
    async function move(pos) {
        const from=positions.length,[x,y,z]=pos.split(' ').map(Number);
        say('tp SoilTester '+pos);
        await wait(()=>positions.slice(from).some(p=>!(p.flags&7) && Math.hypot(p.x-x,p.y-y,p.z-z)<0.01),'arrival '+pos);
    }
    function clearHands() {
        say('execute if entity '+tagged+' run kill '+tagged);
        for (const [kind,marker] of [['gold_nugget',101],['copper_ingot',102],['ender_pearl',103]]) {
            const id='minecraft:'+kind,filter='{soil_forge_hands:'+marker+'s}';
            say('execute if data entity SoilTester Inventory[{id:"'+id+'",tag:'+filter+'}] run clear SoilTester '+id+filter);
        }
    }
    await fence('pristine',clean);
    for (const [name,fn] of Object.entries(handlers)) bot.on(name,fn);
    try {
        say('setblock '+support+' bedrock keep');
        await move(stand);
        say('gamemode survival SoilTester');
        say('item replace entity SoilTester hotbar.0 with minecraft:gold_nugget'+tag(101,811)+' 5');
        say('item replace entity SoilTester weapon.offhand with minecraft:copper_ingot'+tag(102,812)+' 3');
        await fence('ready',player+inventory(initial)+'unless entity '+nearby+' ');
        await wait(()=>client[0]?.itemCount===5 && client[1]?.itemCount===3,'initial hands');
        proof.initial=client.slice();
        const wanted=expectedHands(proof.initial);
        for (const [i,{status,forge,plugin,hands}] of steps.entries()) {
            const from=updates.length;
            // minecraft-protocol sends raw actions without a client inventory.
            // Apply the vanilla local prediction before observing any replies.
            if (status===6) client.reverse();
            else client[0]={...client[0],itemCount:client[0].itemCount-1};
            bot.write('block_dig',{status,location:{x:0,y:0,z:0},face:0,sequence:nextSequence()});
            await wait(()=>forgeEvents(log()).length>=forge && pluginEvents(log()).length>=plugin,'callbacks '+(i+1));
            proof.forge=forgeEvents(log());
            proof.bukkit=pluginEvents(log());
            assert.deepEqual(proof.forge,native.slice(0,forge));
            assert.deepEqual(proof.bukkit,bukkit.slice(0,plugin));
            const first=chat.length;
            say('execute as '+nearby+' run '+tell('entity '+i));
            await fence('state '+i,player+inventory(hands)+(i===3?'if entity '+ground+' ':'unless entity '+nearby+' '));
            const count=lines(first).filter(text=>text==='SoilForgeHands entity '+i).length;
            assert.equal(count,i===3?1:0,'extra or missing ground item');
            await wait(()=>wanted[i].every((item,j)=>client[j]?.itemCount===item.itemCount),'client hands '+(i+1));
            assert.deepEqual(client,wanted[i]);
            proof.entities.push(count);
            proof.hands.push(client.slice());
            proof.updates.push(updates.slice(from));
        }
        clearHands();
        await fence('empty',player+'unless data entity SoilTester Inventory[0] unless entity '+nearby+' ');
        await send('soilhello handoverflow');
        await wait(()=>forgeEvents(log()).length>=12 && client[0]?.itemCount===17 && !client[1]?.present,'pearl setup');
        await fence('pearls ready',player+pearls(0));
        const before=client.slice(),from=updates.length;
        client.reverse();
        bot.write('block_dig',{status:6,location:{x:0,y:0,z:0},face:0,sequence:nextSequence()});
        await wait(()=>forgeEvents(log()).length>=native.length &&
            [0,40].every(slot=>updates.slice(from).some(p=>p.slot===slot)),'native pearl swap');
        await fence('pearls swapped',player+pearls(-106));
        proof.forge=forgeEvents(log());
        proof.bukkit=pluginEvents(log());
        proof.overflow={before,after:client.slice(),updates:updates.slice(from)};
    } finally {
        for (const [name,fn] of Object.entries(handlers)) bot.removeListener(name,fn);
        clearHands();
        say('gamemode creative SoilTester');
        try { await move(origin); }
        finally { say('execute if block '+support+' bedrock run setblock '+support+' air'); }
    }
    await fence('restored',clean);
    proof.restored=true;
    verifyForgeHands(proof,log());
    return proof;
}

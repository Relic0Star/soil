import assert from 'node:assert/strict';

const native=['USING_1','STOP_8','AFTER_8','USING_2','STOP_7','AFTER_7','USING_3','STOP_0','AFTER_2'];
const bukkit=['armed','0 2','8 0','0 2','paused','resumed','7 0','0 2','detached'];
const forgeEvents=log=>[...log.matchAll(/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[SoilCheck\/\]: SOIL_HELD_FORGE_(\w+)\r?\n/gm)].map(m=>m[1]);
const pluginEvents=log=>[...log.matchAll(/^INFO: WITNESS forge held ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);
const tag='{soil_held_forge:113s}',gear='soilcheck:gear'+tag;
const stack='id:"soilcheck:gear",Count:1b,tag:'+tag;
const state=(slot,empty=false)=>'if entity @a[name=SoilTester,gamemode=creative,nbt={SelectedItemSlot:'+slot+'}] '+
    (empty ? 'unless data entity SoilTester Inventory[0] ' :
        'if data entity SoilTester Inventory[{Slot:0b,'+stack+'}] unless data entity SoilTester Inventory[1] ');

export function verifyHeldForge(proof,log) {
    assert.doesNotMatch(log,/AssertionError: Forge held item|Forge hand check failed/);
    assert.deepEqual(forgeEvents(log+'\n'),native);
    assert.deepEqual(pluginEvents(log+'\n'),bukkit);
    assert.deepEqual(proof.forge,native);
    assert.deepEqual(proof.bukkit,bukkit);
    assert.deepEqual(proof.requests,[2,0,2,0,2,0]);
    assert.deepEqual(proof.replies,[8,7],'one correction each for notified and silent Forge selections');
    assert.deepEqual(proof.client,[8,0,7,0,2,0]);
    assert.deepEqual(proof.server,[8,0,7,0,2,0]);
    assert.equal(proof.restored,true);
}

export async function exerciseHeldForge({bot,say,send,chat,until,nextSequence,log}) {
    const proof={forge:[],bukkit:[],requests:[],replies:[],client:[],server:[],restored:false};
    const wait=(fn,label)=>until(fn,'Forge held item '+label,10000,false);
    let selected=0;
    const onSlot=packet=>{ selected=packet.slot;proof.replies.push(selected); };
    function select(slotId) {
        // The raw protocol client does not apply the local hotbar prediction.
        selected=slotId;
        proof.requests.push(slotId);
        bot.write('held_item_slot',{slotId});
    }
    async function fence(label,condition,retry=false) {
        const from=chat.length,text='SoilHeldForge '+label;
        const command='execute '+condition+'run tellraw SoilTester '+JSON.stringify({text});
        let next=0;
        await wait(()=>{
            if (chat.slice(from).some(m=>!m.overlay && m.text===text)) return true;
            if (Date.now()>=next) { say(command);next=retry ? Date.now()+150 : Infinity; }
            return false;
        },label);
    }
    async function observed(mod,plugin) {
        await wait(()=>forgeEvents(log()).length>=mod && pluginEvents(log()).length>=plugin,'callbacks '+mod+'/'+plugin);
        proof.forge=forgeEvents(log());
        proof.bukkit=pluginEvents(log());
        assert.deepEqual(proof.forge,native.slice(0,mod));
        assert.deepEqual(proof.bukkit,bukkit.slice(0,plugin));
    }
    async function selectedAt(label,slot,empty=false) {
        // The tellraw follows the selection updates on the same connection.
        await fence(label,state(slot,empty),true);
        proof.server.push(slot);
        proof.client.push(selected);
        assert.equal(selected,slot,label+' client selection');
    }
    await fence('pristine',state(0,true));
    bot.on('held_item_slot',onSlot);
    try {
        say('item replace entity SoilTester hotbar.0 with '+gear+' 1');
        await fence('ready',state(0));
        await send('soilhello heldforge');
        await observed(0,1);
        for (const [i,slot] of [8,7,2].entries()) {
            bot.write('use_item',{hand:0,sequence:nextSequence()});
            // Wait for an actual tick of continued use before changing the slot.
            await observed(3*i+1,proof.bukkit.length);
            select(2);
            await observed(3*i+3,proof.bukkit.length+(i===0 ? 1 : 2));
            await selectedAt('stopped '+i,slot);
            if (slot===7) {
                // Only rearm after both the server and the client saw slot 7
                // with the last listener removed during the preceding event.
                assert.deepEqual(proof.replies,[8,7]);
                await send('soilhello heldforge');
                await observed(3*i+3,proof.bukkit.length+1);
            }
            if (i<2) {
                select(0);
                await observed(3*i+3,proof.bukkit.length+1);
                await selectedAt('reselected '+i,0);
            }
        }
    } finally {
        try {
            select(0);
            say('execute if data entity SoilTester Inventory[{'+stack+'}] run clear SoilTester '+gear);
            await selectedAt('restored',0,true);
            proof.restored=true;
        } finally { bot.removeListener('held_item_slot',onSlot); }
    }
    verifyHeldForge(proof,log());
    return proof;
}

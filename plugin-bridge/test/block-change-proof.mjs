import assert from 'node:assert/strict';

const stages=['granite allow','door 5 deny','door 5 repeated deny','door 6 allow','door 6 Bukkit',
    'probe 5 deny','probe 6 allow'];
const checks=['READY','DOORS','DOOR_DENIED','REPEAT_READY','REPEAT_DENIED','REPEAT_CLEARED',
    'DOOR_ALLOWED','PROBES','BREAK_DENIED','BREAK_ALLOWED','RESTORED'];
const events=log=>[...log.matchAll(/^INFO: WITNESS change ([^\r\n]+)\r?$/gm)].map(m=>m[1]);
const markers=log=>[...log.matchAll(/\[minecraft\/MinecraftServer\]: (?:\[Not Secure\] )?\[Server\] SOIL_CHANGE_(\w+)\r?$/gm)].map(m=>m[1]);

// The plugin and server logs travel over separate pipes. Check both sequences
// independently, including any extra callbacks arriving after the client left.
export function verifyBlockChanges(proof,log) {
    assert.deepEqual(events(log),stages);
    assert.deepEqual(markers(log),checks);
    assert.deepEqual(proof,{events:stages,checks});
}

export async function exerciseBlockChanges({bot,say,useTop,nextSequence,until,log}) {
    const wait=(test,what)=>until(test,'block changes '+what,10000,false);
    async function witness(stage) {
        const count=stages.indexOf(stage)+1;
        await wait(()=>events(log()).length>=count,stage);
        assert.deepEqual(events(log()),stages.slice(0,count));
    }
    const column=(x,lower='minecraft:air',upper='minecraft:air')=>
        'if block '+x+' 64 -2 '+lower+' if block '+x+' 65 -2 '+upper;
    const air5=column(5),air6=column(6);
    const replaceable5=column(5,'minecraft:light[level=7,waterlogged=false]','minecraft:structure_void');
    const probe5=column(5,'soilcheck:probe_block'),probe6=column(6,'soilcheck:probe_block');
    const oak6=column(6,'minecraft:oak_door[half=lower]','minecraft:oak_door[half=upper]');
    async function fence(label,first,second,selected,doors,mode='creative') {
        // Console checks run after the packet handler returns. A denied action
        // counts only if the authoritative world and inventory also agree.
        say('execute if entity @a[name=SoilTester,gamemode='+mode+',nbt={SelectedItemSlot:'+selected+'}] '+
            'if block 9 64 -1 minecraft:granite if block 5 63 -2 minecraft:stone if block 6 63 -2 minecraft:stone '+
            'if data entity SoilTester Inventory[{Slot:0b,id:"minecraft:granite",Count:3b}] '+
            (doors?'if data entity SoilTester Inventory[{Slot:4b,id:"minecraft:oak_door",Count:'+doors+'b}] ':
                'unless data entity SoilTester Inventory[{Slot:4b}] ')+
            first+' '+second+' run say SOIL_CHANGE_'+label);
        await wait(()=>markers(log()).includes(label),label);
    }
    function dig(x) {
        bot.write('block_dig',{status:0,location:{x,y:64,z:-2},face:3,sequence:nextSequence()});
    }

    // The previous native click placed granite. Keep that capability-bearing
    // stack untouched and borrow a verified empty hotbar slot for the doors.
    await witness('granite allow');
    await fence('READY',air5,air6,0,0);
    try {
        // Survival makes rollback observable in the stack count as well as both halves of the door.
        say('gamemode survival SoilTester');
        say('item replace entity SoilTester hotbar.4 with minecraft:oak_door 2');
        await fence('DOORS',air5,air6,0,2,'survival');
        bot.write('held_item_slot',{slotId:4});
        useTop(5,-2);
        await witness('door 5 deny');
        await fence('DOOR_DENIED',air5,air6,4,2,'survival');

        // Both blocks are replaceable on the existing stone platform. DoubleHighBlockItem
        // clears the upper position before DoorBlock writes the upper half there again.
        say('setblock 5 64 -2 minecraft:light[level=7,waterlogged=false]');
        say('setblock 5 65 -2 minecraft:structure_void');
        await fence('REPEAT_READY',replaceable5,air6,4,2,'survival');
        useTop(5,-2);
        await witness('door 5 repeated deny');
        await fence('REPEAT_DENIED',replaceable5,air6,4,2,'survival');
        say('fill 5 64 -2 5 65 -2 minecraft:air');
        await fence('REPEAT_CLEARED',air5,air6,4,2,'survival');

        useTop(6,-2);
        await witness('door 6 Bukkit');
        await fence('DOOR_ALLOWED',air5,oak6,4,1,'survival');

        say('gamemode creative SoilTester');
        say('fill 6 64 -2 6 65 -2 minecraft:air');
        say('fill 5 64 -2 6 64 -2 soilcheck:probe_block');
        await fence('PROBES',probe5,probe6,4,1);
        bot.write('held_item_slot',{slotId:0});
        dig(5);
        await witness('probe 5 deny');
        await fence('BREAK_DENIED',probe5,probe6,0,1);
        dig(6);
        await witness('probe 6 allow');
        await fence('BREAK_ALLOWED',probe5,air6,0,1);
    } finally {
        say('execute if entity @a[name=SoilTester,gamemode=survival] run gamemode creative SoilTester');
        say('fill 5 64 -2 6 65 -2 minecraft:air');
        say('item replace entity SoilTester hotbar.4 with minecraft:air');
        bot.write('held_item_slot',{slotId:0});
    }
    await fence('RESTORED',air5,air6,0,0);
    const proof={events:events(log()),checks:markers(log())};
    verifyBlockChanges(proof,log());
    return proof;
}

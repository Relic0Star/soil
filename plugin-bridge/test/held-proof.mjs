import assert from 'node:assert/strict';

const steps=[
    {from:0,to:2,after:0,decision:'cancel'},
    {from:0,to:2,after:2,decision:'allow',repeat:true},
    {from:2,to:5,after:8,decision:'override'},
    {from:8,to:5,after:5,decision:'allow',repeat:true}
];
const expected=['armed',...steps.flatMap(({from,to,after,decision},i)=>[
    (i+1)+' before '+from+' '+to,
    (i+1)+' monitor '+(decision==='override'?after:from)+' '+(decision==='cancel'?'cancel':'allow'),
    (i+1)+' after '+after
]),'detached'];
const events=log=>[...log.matchAll(/^INFO: WITNESS held ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);
const fixtures=[[0,'paper'],[2,'feather'],[5,'flint'],[8,'bone']].map(([slot,kind])=>{
    const tag='{soil_held:'+(100+slot)+'s,CustomModelData:'+(810+slot)+'}';
    const id='minecraft:'+kind,count=slot+2;
    return {slot,id,tag,count,stack:'id:"'+id+'",Count:'+count+'b,tag:'+tag};
});
const bag=fixtures.map(f=>'if data entity SoilTester Inventory[{Slot:'+f.slot+'b,'+f.stack+'}] ').join('')+
    'unless data entity SoilTester Inventory[4] ';
function state(slot,empty=false) {
    const held=empty ? null : fixtures.find(f=>f.slot===slot);
    return 'if entity @a[name=SoilTester,gamemode=creative,nbt={SelectedItemSlot:'+slot+
        (held?',SelectedItem:{'+held.stack+'}':'')+'}] '+(empty?'unless data entity SoilTester Inventory[0] ':bag);
}

export function verifyHeld(proof,log) {
    assert.deepEqual(events(log+'\n'),expected);
    assert.deepEqual(proof.events,expected);
    assert.deepEqual(proof.requests,[2,0,2,5,8,5,7,0]);
    assert.deepEqual(proof.selected,[0,2,8,5,7,0]);
    assert.equal(proof.replies.length,steps.length);
    for (const [i,{after,decision}] of steps.entries()) {
        const replies=proof.replies[i];
        assert.deepEqual(replies,decision==='allow'?[]:[after],'selection correction at step '+(i+1));
    }
    assert.equal(proof.restored,true);
}

export async function exerciseHeld({bot,say,send,chat,until,log}) {
    const proof={events:[],requests:[],selected:[],replies:[],restored:false};
    const wait=(fn,label)=>until(fn,'held item '+label,10000,false);
    const replies=[],onSlot=p=>replies.push(p.slot);
    function select(slotId) {
        proof.requests.push(slotId);
        bot.write('held_item_slot',{slotId});
    }
    async function fence(label,condition,retry=false) {
        const start=chat.length,text='SoilHeld '+label;
        const command='execute '+condition+'run tellraw SoilTester '+JSON.stringify({text});
        // A console query can run before a play packet sent on the other connection.
        let next=0;
        await wait(()=>{
            if (chat.slice(start).some(m=>!m.overlay && m.text===text)) return true;
            if (Date.now()>=next) { say(command);next=retry?Date.now()+150:Infinity; }
            return false;
        },label);
    }
    async function observed(count) {
        await wait(()=>events(log()).length>=count,expected[count-1]);
        proof.events=events(log());
        assert.deepEqual(proof.events,expected.slice(0,count));
    }

    await fence('pristine',state(0,true));
    bot.on('held_item_slot',onSlot);
    try {
        for (const {slot,id,tag,count} of fixtures)
            say('item replace entity SoilTester hotbar.'+slot+' with '+id+tag+' '+count);
        await fence('ready',state(0));
        await send('soilhello held');
        await observed(1);
        for (const [i,{from,to,after,repeat}] of steps.entries()) {
            const start=replies.length;
            // The following real selection on the same connection fences this no-op.
            // Neither a repeated slot nor a plugin setter may dispatch another event.
            if (repeat) select(from);
            select(to);
            await observed(i===3 ? expected.length : 1+(i+1)*3);
            await fence('selection '+(i+1),state(after));
            proof.selected.push(after);
            proof.replies.push(replies.slice(start));
        }
        // The listener removed itself. An empty hotbar slot must now select normally.
        select(7);
        await fence('without listeners',state(7),true);
        proof.selected.push(7);
        assert.deepEqual(events(log()),expected);
    } finally {
        bot.removeListener('held_item_slot',onSlot);
        select(0);
        for (const {id,tag} of fixtures)
            say('execute if data entity SoilTester Inventory[{id:"'+id+'",tag:'+tag+'}] run clear SoilTester '+id+tag);
    }
    await fence('restored',state(0,true),true);
    proof.selected.push(0);
    proof.restored=true;
    verifyHeld(proof,log());
    return proof;
}

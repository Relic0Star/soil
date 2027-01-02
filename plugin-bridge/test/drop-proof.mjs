import assert from 'node:assert/strict';

// status, amount before the event, offered amount, decision, amount left in slot 0
const actions=[
    [4,5,1,'cancel',5],
    [4,5,1,'allow',4],
    [3,4,4,'cancel',4],
    [3,4,4,'switch',4],
    [3,4,4,'allow',0]
];
const expected=actions.flatMap(([,before,amount,decision,left],i)=>[
    (i+1)+' before '+before+' '+amount,(i+1)+' monitor '+decision,(i+1)+' retired '+left
]);
const events=log=>[...log.matchAll(/^INFO: WITNESS hotbar drop ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);
const stand='29.5 64 25.5',support='29 63 25',catchFloor='28 60 26 30 60 33';
const area='type=minecraft:item,x=29.5,y=64,z=25.5,distance=..12';
const nearby='@e['+area+']';
const kind='minecraft:rabbit_foot',tag='{soil_drop:71s,CustomModelData:243}';
const item='id:"'+kind+'",tag:'+tag;
const tagged='@e['+area+',nbt={Item:{'+item+'}}]';
const ground=(count,frozen)=>'@e['+area+',nbt={'+(frozen?'PickupDelay:32767s,':'')+
    'Item:{'+item+',Count:'+count+'b}}]';
const pristine='if block '+support+' air if block 29 64 25 air if block 29 65 25 air '+
    Array.from({length:24},(_,i)=>'if block '+(28+i%3)+' 60 '+(26+Math.floor(i/3))+' air ').join('');
const here=(pos,mode,slot)=>'positioned '+pos+' if entity @a[name=SoilTester,distance=..0.05,gamemode='+
    mode+',nbt={SelectedItemSlot:'+slot+'}] ';
const inventory=count=>count ? 'if data entity SoilTester Inventory[{Slot:0b,'+item+',Count:'+count+
    'b}] unless data entity SoilTester Inventory[1] ' : 'unless data entity SoilTester Inventory[0] ';

export function verifyDrop(proof,log) {
    assert.deepEqual(events(log+'\n'),expected);
    assert.deepEqual(proof.events,expected);
    assert.deepEqual(proof.states,[
        {selected:0,slot0:5,ground:[]},{selected:0,slot0:4,ground:[1]},
        {selected:0,slot0:4,ground:[1]},{selected:1,slot0:4,ground:[1]},
        {selected:0,slot0:0,ground:[1,4]}
    ]);
    assert.deepEqual(proof.repairs.map(r=>[r.step,r.count]),[[1,5],[3,4],[4,4]]);
    for (const repair of proof.repairs) assert.ok(['window_items','set_slot'].includes(repair.packet));
    assert.equal(proof.restored,true);
}

export async function exerciseDrop({bot,say,chat,until,positions,nextSequence,log}) {
    const wait=(fn,label)=>until(fn,'hotbar drop '+label,10000,false);
    const previous=positions.at(-1);
    assert.ok(previous && !(previous.flags&7),'absolute drop origin');
    const origin=[previous.x,previous.y,previous.z].map(n=>n.toFixed(8)).join(' ');
    // Position-only teleports carry relative rotations. Keep the original view for the next fixture.
    const rotation=positions.reduce(([yaw,pitch],p)=>[(p.flags&8 ? yaw : 0)+p.yaw,
        (p.flags&16 ? pitch : 0)+p.pitch],[0,0]).map(n=>n.toFixed(6)).join(' ');
    const proof={events:[],states:[],repairs:[],restored:false};
    const updates=[],selections=[];
    const handlers={
        window_items:p=>{if (p.windowId===0) updates.push({packet:'window_items',item:p.items[36]});},
        set_slot:p=>{
            if (p.windowId===0 && p.slot===36 || p.windowId===-2 && p.slot===0)
                updates.push({packet:'set_slot',item:p.item});
        },
        held_item_slot:p=>selections.push(p.slot)
    };
    const tell=label=>'tellraw SoilTester '+JSON.stringify({text:'SoilDrop '+label});
    const lines=from=>chat.slice(from).filter(m=>!m.overlay).map(m=>m.text);
    async function fence(label,condition) {
        const from=chat.length;
        say('execute '+condition+'run '+tell(label));
        await wait(()=>lines(from).includes('SoilDrop '+label),label);
    }
    async function move(pos,angles) {
        const from=positions.length;
        say('tp SoilTester '+pos+' '+angles);
        const [x,y,z]=pos.split(' ').map(Number);
        await wait(()=>positions.slice(from).some(p=>!(p.flags&7) && Math.hypot(p.x-x,p.y-y,p.z-z)<0.01),
            'arrival '+pos);
    }
    async function reselect() {
        const from=chat.length;
        bot.write('held_item_slot',{slotId:0});
        // Console commands and play packets enter via separate queues.
        let next=0;
        await wait(()=>{
            if (lines(from).includes('SoilDrop reselected')) return true;
            if (Date.now()>=next) {
                say('execute '+here(stand,'survival',0)+inventory(4)+'run '+tell('reselected'));
                next=Date.now()+150;
            }
            return false;
        },'restore original hotbar selection');
    }
    const clean=here(origin,'creative',0)+pristine+inventory(0)+'unless entity '+nearby+' ';
    await fence('pristine',clean);
    for (const [name,fn] of Object.entries(handlers)) bot.on(name,fn);
    try {
        // Face south into a lower catch area. Even if the console is slow the item
        // travels out of pickup range before its natural throw delay expires.
        say('setblock '+support+' bedrock keep');
        say('fill '+catchFloor+' bedrock keep');
        await move(stand,'0 0');
        say('gamemode survival SoilTester');
        say('item replace entity SoilTester hotbar.0 with '+kind+tag+' 5');
        await fence('ready',here(stand,'survival',0)+inventory(5)+'unless entity '+nearby+' ');
        await wait(()=>updates.at(-1)?.item?.itemCount===5,'initial client stack');
        const original=updates.at(-1).item;
        assert.ok(original.present && Number.isInteger(original.itemId));
        assert.equal(original.nbtData?.value?.soil_drop?.type,'short');
        assert.equal(original.nbtData.value.soil_drop.value,71);
        assert.equal(original.nbtData.value.CustomModelData.value,243);
        const dropped=[];
        for (const [i,[status,,amount,decision,left]] of actions.entries()) {
            const step=i+1;
            if (step===5) await reselect();
            const from=updates.length,selectedFrom=selections.length;
            bot.write('block_dig',{status,location:{x:0,y:0,z:0},face:0,sequence:nextSequence()});
            await wait(()=>events(log()).length>=step*3,'callbacks '+step);
            proof.events=events(log());
            assert.deepEqual(proof.events,expected.slice(0,step*3));
            if (decision==='allow') {
                say('execute as '+ground(amount,false)+' run data merge entity @s '+
                    '{PickupDelay:32767s,NoGravity:1b,Motion:[0.0d,0.0d,0.0d]}');
                dropped.push(amount);
            }
            const selected=decision==='switch' ? 1 : 0;
            const start=chat.length;
            say('execute as '+nearby+' run '+tell('entity '+step));
            const drops=dropped.map(count=>'if entity '+ground(count,true)+' ').join('');
            await fence('state '+step,here(stand,'survival',selected)+inventory(left)+
                (drops || 'unless entity '+nearby+' '));
            const entities=lines(start).filter(t=>t==='SoilDrop entity '+step).length;
            assert.equal(entities,dropped.length,'extra or missing drop at step '+step);
            assert.equal(left+dropped.reduce((a,b)=>a+b,0),5);
            proof.states.push({selected,slot0:left,ground:[...dropped]});
            if (decision!=='allow') {
                // An unchanged server inventory alone cannot repair the client's predicted debit.
                const repair=updates.slice(from).at(-1);
                assert.ok(repair,'no new hotbar correction for step '+step);
                assert.deepEqual(repair.item,{...original,itemCount:left});
                proof.repairs.push({step,count:repair.item.itemCount,packet:repair.packet});
            }
            if (selected===1) assert.equal(selections.slice(selectedFrom).at(-1),1,'callback selection was lost');
        }
    } finally {
        for (const [name,fn] of Object.entries(handlers)) bot.removeListener(name,fn);
        say('execute if entity '+tagged+' run kill '+tagged);
        say('execute if data entity SoilTester Inventory[{'+item+'}] run clear SoilTester '+kind+tag);
        bot.write('held_item_slot',{slotId:0});
        say('gamemode creative SoilTester');
        try { await move(origin,rotation); }
        finally {
            say('execute if block '+support+' bedrock run setblock '+support+' air');
            say('fill '+catchFloor+' air replace bedrock');
        }
    }
    await fence('restored',clean);
    proof.restored=true;
    verifyDrop(proof,log());
    return proof;
}

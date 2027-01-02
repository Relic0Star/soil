import assert from 'node:assert/strict';

const stages=['click 20','replaced target','click 21','replaced hand','click 22','protected pending cell',
    'native click 19','native click 23'];
const checks=['EMPTY','READY','REPLACED','HELD','ROLLED_BACK','COMMITTED',
    'OFFHAND_READY','OFFHAND_ROLLED_BACK','OFFHAND_COMMITTED','RESTORED'];
const swaps=['OFFHAND','MAIN'];
const events=log=>[...log.matchAll(/^INFO: WITNESS callback ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);
const native=log=>[...log.matchAll(/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[SoilCheck\/\]: SOIL_CALLBACK_SWAPPED_(\w+)\r?\n/gm)].map(m=>m[1]);
const markers=log=>[...log.matchAll(/\[minecraft\/MinecraftServer\]: (?:\[Not Secure\] )?\[Server\] SOIL_CALLBACK_(\w+)\r?\n/g)].map(m=>m[1]);

export function verifyBlockCallbacks(proof,log) {
    assert.deepEqual(events(log+'\n'),stages);
    assert.deepEqual(native(log+'\n'),swaps);
    assert.deepEqual(markers(log+'\n'),checks);
    assert.deepEqual(proof,{events:stages,swaps,checks});
}

export async function exerciseBlockCallbacks({bot,say,until,positions,log}) {
    const wait=(test,what)=>until(test,'block callback '+what,10000,false);
    const prior=positions.at(-1);
    assert.ok(prior && !(prior.flags&7),'expected an absolute starting position');
    const home=[prior.x,prior.y,prior.z];
    const pad=[21.5,64,18.5];
    const coords=point=>point.map(v=>v.toFixed(8)).join(' ');
    async function teleport(point) {
        const start=positions.length;
        say('tp SoilTester '+coords(point));
        await wait(()=>positions.slice(start).some(p=>[p.x,p.y,p.z].every((v,i)=>Math.abs(v-point[i])<0.001)),
            'teleport acknowledgement');
    }
    const targets=(first,second='air',third='air',last='air')=>['air',first,second,third,last].map((id,i)=>
        'if block '+(19+i)+' 64 16 minecraft:'+id).join(' ');
    const emptyFloor=[19,20,21,22,23].map(x=>'if block '+x+' 63 16 air').join(' ')+' if block 21 63 18 air';
    async function fence(label,blocks,item,count,offhand) {
        const pos=label==='EMPTY'||label==='RESTORED'?home:pad;
        const player=item?'survival,nbt={SelectedItemSlot:0,SelectedItem:{id:"minecraft:'+item+'",Count:'+count+'b}}':'creative';
        const off=offhand?'if data entity SoilTester Inventory[{Slot:-106b,id:"minecraft:glass",Count:'+
            offhand.count+'b,tag:{ForgeData:{soilcheck:'+offhand.tag+'}}}] ':'';
        // Inspect the native world and every occupied player slot after Forge has finished the action.
        say('execute positioned '+coords(pos)+' if entity @a[name=SoilTester,distance=..0.05,gamemode='+player+'] '+
            off+'unless data entity SoilTester Inventory['+(offhand?2:item?1:0)+'] '+blocks+
            ' positioned 21.5 64 16.5 unless entity @e[type=minecraft:item,distance=..5] run say SOIL_CALLBACK_'+label);
        await wait(()=>markers(log()).includes(label),label);
    }
    async function witness(n) {
        await wait(()=>events(log()).length>=n,stages[n-1]);
        assert.deepEqual(events(log()),stages.slice(0,n));
    }
    function place(x,sequence,hand=0) {
        bot.write('block_place',{hand,location:{x,y:63,z:16},direction:1,cursorX:0.5,cursorY:1,cursorZ:0.5,
            insideBlock:false,sequence});
    }
    async function placeOffhand(x,sequence,n) {
        place(x,sequence,1);
        await witness(6+n);
        await wait(()=>native(log()).length>=n,'swap '+swaps[n-1]);
        assert.deepEqual(native(log()),swaps.slice(0,n));
    }
    await fence('EMPTY',targets('air')+' '+emptyFloor);
    try {
        say('fill 19 63 16 23 63 16 stone');
        say('setblock 21 63 18 stone');
        say('setblock 20 64 16 stone');
        await teleport(pad);
        await fence('READY',targets('stone'));
        bot.write('block_dig',{status:0,location:{x:20,y:64,z:16},face:3,sequence:1});
        await witness(2);
        await fence('REPLACED',targets('andesite'));
        say('gamemode survival SoilTester');
        say('item replace entity SoilTester weapon.mainhand with minecraft:glass 2');
        await fence('HELD',targets('andesite'),'glass',2);
        place(21,2);
        await witness(4);
        await fence('ROLLED_BACK',targets('andesite'),'bricks',2);
        place(22,3);
        await witness(6);
        const placed=targets('andesite','air','bricks');
        await fence('COMMITTED',placed,'bricks',1);
        say('item replace entity SoilTester weapon.offhand with minecraft:glass{ForgeData:{soilcheck:17}} 2');
        await fence('OFFHAND_READY',placed,'bricks',1,{count:2,tag:17});
        await placeOffhand(19,4,1);
        await fence('OFFHAND_ROLLED_BACK',placed,'bricks',1,{count:2,tag:31});
        // Reuse the replacement without refilling. A main-hand edit must not veto this use.
        await placeOffhand(23,5,2);
        await fence('OFFHAND_COMMITTED',targets('andesite','air','bricks','glass'),'diamond',3,{count:1,tag:31});
    } finally {
        say('execute if entity @a[name=SoilTester,gamemode=survival] run gamemode creative SoilTester');
        say('item replace entity SoilTester weapon.mainhand with minecraft:air');
        say('item replace entity SoilTester weapon.offhand with minecraft:air');
        try { await teleport(home); }
        finally {
            say('fill 19 63 16 23 64 16 air');
            say('setblock 21 63 18 air');
        }
    }
    await fence('RESTORED',targets('air')+' '+emptyFloor);
    const proof={events:events(log()),swaps:native(log()),checks:markers(log())};
    verifyBlockCallbacks(proof,log());
    return proof;
}

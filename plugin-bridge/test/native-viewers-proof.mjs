import assert from 'node:assert/strict';

const stages=['ready','tester open 1','audience open 2','tester denied 2','audience close 2',
    'tester allowed 1','tester close 1','verified'];
const events=log=>[...log.matchAll(/^INFO: WITNESS nativeviewers ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);
const empty={present:false},title='Soil Viewers',at='8 70 12';
const floors=['8 69 10','8 69 14'];
const pristine=[...floors,at,'8 71 12','8 70 10','8 71 10','8 70 14','8 71 14']
    .map(pos=>'if block '+pos+' air').join(' ');
const marker='tag:{soil_viewers:1b}';
const dropped='@e[type=minecraft:item,nbt={Item:{id:"minecraft:diamond",'+marker+'}}]';
const clean='unless data entity SoilTester Inventory[{'+marker+'}] unless data entity SoilAudience Inventory[0]';
const chest='if block '+at+' chest[type=single] ';
const cleared=chest+'unless data block '+at+' Items[0] ';
const playerSlot=raw=>(raw-27+9)%36;
const validState=n=>Number.isInteger(n)&&n>=0&&n<=32767;

export function verifyNativeViewers(proof,log) {
    assert.deepEqual(events(log+'\n'),stages);
    const {tester,audience}=proof;
    // Window numbers belong to individual connections and may be equal.
    for (const {id,states} of [tester,audience]) {
        assert.ok(Number.isInteger(id)&&id>0&&id<=100);
        assert.ok(states.every(validState));
    }
    assert.ok(tester.states.length===2&&tester.states[0]!==tester.states[1]);
    assert.equal(audience.states.length,1);
    assert.ok(Number.isInteger(tester.raw)&&tester.raw>=27&&tester.raw<63);
    assert.deepEqual(proof,{events:stages,viewers:[1,2,2,2,1,1],top:[3,3,0],drops:0,restored:true,
        tester:{id:tester.id,states:tester.states,raw:tester.raw,slot:playerSlot(tester.raw),received:3,serverCloses:[]},
        audience:{id:audience.id,states:audience.states,received:0,serverCloses:[]}});
}

// Run after sleep's first use packet on the audience connection. The tester's
// subsequent block callback fixture uses sequences 1..5 on its own connection.
export async function exerciseNativeViewers({bot,peer,say,send,until,plain,log:allLog}) {
    const start=allLog().length,log=()=>allLog().slice(start);
    const run='soil_viewers_'+Date.now().toString(36);
    const tag='{soil_viewers:1b,soil_viewers_run:"'+run+'"}';
    const diamonds='id:"minecraft:diamond",Count:3b,tag:'+tag;
    const original='if data block '+at+' Items[{Slot:0b,'+diamonds+'}] ';
    const seeded=chest+original+'unless data block '+at+' Items[1] '+clean;
    const wait=(fn,what)=>until(fn,'native viewers '+what,12000,false);
    const detach=[];
    function watch(client,name,stand,sequence) {
        const opens=[],updates=[],closes=[],positions=[],messages=[];
        const handlers={
            open_window:p=>opens.push(p),
            close_window:p=>closes.push(p.windowId),
            window_items:p=>{if (p.windowId>0) updates.push(p)},
            set_slot:p=>{if (p.windowId>0||p.windowId===-1) updates.push(p)},
            position:p=>positions.push(p),
            system_chat:p=>{
                if (p.isActionBar) return;
                try { messages.push(plain(JSON.parse(p.content))); }
                catch { messages.push(p.content); }
            }
        };
        for (const [event,handler] of Object.entries(handlers)) {
            client.on(event,handler);
            detach.push(()=>client.removeListener(event,handler));
        }
        return {client,name,stand,sequence,opens,updates,closes,positions,messages};
    }
    const a=watch(bot,'SoilTester',[8.5,70,10.5],0),b=watch(peer,'SoilAudience',[8.5,70,14.5],2);
    const both=[a,b];
    async function field(v,key) {
        const from=log().length,reply=v.name+' has the following entity data: ';
        say('data get entity '+v.name+' '+key);
        let found;
        await wait(()=>{
            const text=log().slice(from).replace(/§.|\x1b\[[0-9;]*m/g,'');
            return found=/^([^\r\n]+)\r?\n/.exec(text.split(reply)[1]??'');
        },v.name+' '+key);
        return found[1];
    }
    async function snapshot(v) {
        // Do not serialize the player's inventory into a receipt. The returning
        // test account carries opaque Forge data, non-finite tags and unmarked diamonds.
        return {inventory:await field(v,'Inventory'),selection:await field(v,'SelectedItemSlot'),
            rotation:await field(v,'Rotation')};
    }
    const coords=point=>point.map(n=>n.toFixed(9)).join(' ');
    const atPlayers=key=>both.map(v=>'positioned '+coords(v[key])+' if entity @a[name='+v.name+
        ',gamemode=creative,distance=..0.05]').join(' ');
    async function move(v,key) {
        const start=v.positions.length,[x,y,z]=v[key];
        say('tp '+v.name+' '+coords(v[key]));
        await wait(()=>v.positions.slice(start).some(p=>!(p.flags&7)&&Math.hypot(p.x-x,p.y-y,p.z-z)<0.001),
            v.name+' '+key);
    }
    async function fence(label,conditions,key='stand') {
        const text='SoilNativeViewers '+label;
        const from=both.map(v=>v.messages.length);
        say('execute '+atPlayers(key)+' '+conditions+' unless entity '+dropped+
            ' positioned 8.5 70 12.5 unless entity @e[type=minecraft:item,distance=..5] run tellraw @a '+
            JSON.stringify({text}));
        await wait(()=>both.every((v,i)=>v.messages.slice(from[i]).includes(text)),
            label==='restored'?'restored (unrecognized items or unconfirmed session retained for inspection)':
                label+' both clients and native data');
    }
    async function witness(n) {
        await wait(()=>events(log()).length>=n,stages[n-1]);
        assert.deepEqual(events(log()),stages.slice(0,n));
    }
    async function open(v,n) {
        v.client.write('block_place',{hand:0,location:{x:8,y:70,z:12},direction:1,
            cursorX:0.5,cursorY:1,cursorZ:0.5,insideBlock:false,sequence:v.sequence});
        await witness(n);
        await fence(stages[n-1],seeded);
        assert.equal(v.opens.length,1);
        const {windowId,inventoryType,windowTitle}=v.opens[0];
        assert.equal(inventoryType,2);
        assert.equal(plain(JSON.parse(windowTitle)),title);
        assert.equal(v.updates.length,1);
        const [initial]=v.updates;
        assert.equal(initial.windowId,windowId);
        assert.equal(initial.items.length,63);
        assert.deepEqual(initial.carriedItem,empty);
        assert.deepEqual(initial.items.slice(1,27),Array(26).fill(empty));
        return initial;
    }
    const failures=[];
    let started=false,installed=false,armed=false,raw;
    async function attempt(action) {
        try { await action(); }
        catch (error) { failures.push(error); }
    }
    async function restore() {
        if (armed) await attempt(async()=>{
            const from=log().length;
            await send('soilhello nativeviewers cleanup');
            let result;
            await wait(()=>result=/^INFO: CLEANUP nativeviewers (stopped and closed|inactive)\r?\n/m.exec(log().slice(from)),
                'listener removal and window close acknowledgement');
            if (result[1]==='inactive') {
                const seen=events(log());
                assert.ok(!seen.includes('ready')||seen.includes('tester close 1'),
                    'lost native viewers session before both windows closed');
            }
            armed=false;
        });
        // Never clear the returning player's ordinary diamonds or move an
        // opaque stack through Bukkit. Only our reserved tag is disposable.
        if (!armed && failures.length) {
            const ours='@e[type=minecraft:item,x=5,y=-64,z=8,dx=7,dy=140,dz=8,'+
                'nbt={Item:{id:"minecraft:diamond",tag:'+tag+'}}]';
            for (const v of both) say('execute if data entity '+v.name+' Inventory[{tag:'+tag+'}] run clear '+
                v.name+' minecraft:diamond'+tag);
            say('execute if entity '+ours+' run kill '+ours);
            const marked='Items[{id:"minecraft:diamond",tag:'+tag+'}]';
            say('execute '+chest+'if data block '+at+' '+marked+' run data remove block '+at+' '+marked);
        }
        if (!armed && installed) say('execute '+cleared+'run setblock '+at+' air');
        for (const v of both) await attempt(()=>move(v,'home'));
        for (const floor of floors) say('execute if block '+floor+' bedrock run setblock '+floor+' air');
        await attempt(()=>fence('restored',pristine+' '+clean,'home'));
        for (const v of both) await attempt(async()=>{
            assert.deepEqual(await snapshot(v),v.before,v.name+' was not restored');
        });
    }
    try {
        for (const v of both) {
            const pos=await field(v,'Pos');
            v.home=pos.slice(1,-1).split(',').map(s=>Number(s.trim().replace(/d$/i,'')));
            assert.ok(v.home.length===3&&v.home.every(Number.isFinite),v.name+' origin');
            v.before=await snapshot(v);
        }
        await fence('pristine',pristine+' '+clean,'home');
        started=true;
        for (const floor of floors) say('setblock '+floor+' bedrock keep');
        say('setblock '+at+' minecraft:chest[facing=north,type=single]{CustomName:\''+JSON.stringify(title)+
            '\',Items:[{Slot:0b,'+diamonds+'}]} keep');
        await fence('installed',seeded,'home');
        installed=true;
        for (const v of both) await move(v,'stand');
        await fence('seeded',seeded);
        armed=true;
        await send('soilhello nativeviewers setup');
        await witness(1);
        const first=await open(a,2);
        assert.equal(b.opens.length,0);
        const second=await open(b,3);
        const stack=first.items[0];
        assert.ok(stack.present&&stack.itemCount===3&&Number.isInteger(stack.itemId));
        const flags=stack.nbtData?.value;
        assert.equal(flags?.soil_viewers?.type,'byte');
        assert.equal(flags.soil_viewers.value,1);
        assert.equal(flags.soil_viewers_run?.value,run);
        assert.deepEqual(second.items[0],stack);
        assert.ok(second.items.slice(1).every(s=>!s.present));
        // Vanilla fills the lower inventory in reverse menu order. A tagged
        // stack cannot merge with an ordinary diamond from the previous save.
        raw=first.items.findLastIndex((s,i)=>i>=27&&!s.present);
        assert.ok(raw>=27,'expected an empty destination in the tester inventory');
        const slot=playerSlot(raw);
        const target='if data entity SoilTester Inventory[{Slot:'+slot+'b,'+diamonds+'}]';
        const transferred=cleared+target+' unless data entity SoilAudience Inventory[0]';
        function shift(stateId) {
            bot.write('window_click',{windowId:first.windowId,stateId,slot:0,mode:1,mouseButton:0,
                changedSlots:[{location:0,item:empty},{location:raw,item:stack}],cursorItem:empty});
        }
        shift(first.stateId);
        await witness(4);
        await fence('denied',seeded);
        assert.equal(a.updates.length,2);
        const repair=a.updates[1];
        assert.equal(repair.windowId,first.windowId);
        assert.notEqual(repair.stateId,first.stateId);
        assert.deepEqual(repair.items,first.items);
        assert.deepEqual(repair.carriedItem,empty);
        assert.equal(b.updates.length,1,'observer received a change from a cancelled transfer');
        assert.equal(await field(a,'Inventory'),a.before.inventory,'cancelled transfer changed tester inventory');

        peer.write('close_window',{windowId:second.windowId});
        await witness(5);
        await fence('audience closed',seeded);
        shift(repair.stateId);
        await witness(6);
        await fence('allowed',transferred);
        bot.write('close_window',{windowId:first.windowId});
        await witness(7);
        await fence('tester closed',transferred);
        await send('soilhello nativeviewers verify');
        await witness(8);
        armed=false;
        await fence('verified',transferred);
        const destination=slot<9?'hotbar.'+slot:'inventory.'+(slot-9);
        say('execute '+target+' run item replace entity SoilTester '+destination+' with minecraft:air');
        await fence('empty',cleared+clean);
    } catch (error) {
        failures.push(error);
    } finally {
        if (started) await attempt(restore);
        for (const remove of detach) remove();
    }
    if (failures.length>1) throw new AggregateError(failures,'Native viewers failures ('+failures.join(' / ')+')',
        {cause:failures[0]});
    if (failures.length) throw failures[0];
    for (const v of both) assert.equal(v.opens.length,1,v.name+' duplicate window');
    const receipt=v=>({id:v.opens[0].windowId,states:v.updates.map(p=>p.stateId),serverCloses:v.closes});
    const callbacks=events(log());
    const proof={events:callbacks,viewers:callbacks.slice(1,-1).map(s=>Number(s.at(-1))),
        top:[a.updates[0].items[0].itemCount,a.updates[1].items[0].itemCount,0],drops:0,restored:true,
        tester:{...receipt(a),raw,slot:playerSlot(raw),received:3},audience:{...receipt(b),received:0}};
    verifyNativeViewers(proof,log());
    return proof;
}
